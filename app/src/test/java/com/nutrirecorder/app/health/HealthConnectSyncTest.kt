package com.nutrirecorder.app.health

import com.nutrirecorder.app.data.DayTotal
import com.nutrirecorder.app.data.EntryDao
import com.nutrirecorder.app.data.HcOutboxDao
import com.nutrirecorder.app.data.HcPendingDelete
import com.nutrirecorder.app.data.LogEntryEntity
import com.nutrirecorder.app.data.MealSlot
import com.nutrirecorder.app.data.Nutrients
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

/** In-memory fakes of the two DAOs the sync uses. */
private class FakeEntries : EntryDao {
    val rows = mutableMapOf<Long, LogEntryEntity>()
    override fun observeDay(day: Long): Flow<List<LogEntryEntity>> = flowOf(rows.values.filter { it.epochDay == day })
    override suspend fun forDay(day: Long) = rows.values.filter { it.epochDay == day }
    override suspend fun between(from: Long, to: Long) = rows.values.filter { it.epochDay in from..to }
    override suspend fun byId(id: Long) = rows[id]
    override suspend fun insert(e: LogEntryEntity): Long { val id = (rows.keys.maxOrNull() ?: 0) + 1; rows[id] = e.copy(id = id); return id }
    override suspend fun insertAll(e: List<LogEntryEntity>) = e.map { insert(it) }
    override suspend fun update(e: LogEntryEntity) { rows[e.id] = e }
    override suspend fun delete(e: LogEntryEntity) { rows.remove(e.id) }
    override fun observeTotals(from: Long, to: Long): Flow<List<DayTotal>> = flowOf(emptyList())
    override suspend fun totals(from: Long, to: Long): List<DayTotal> = emptyList()
    override suspend fun needingHcWrite(limit: Int) = rows.values.filter { it.version > it.hcSyncedVersion }.sortedBy { it.id }.take(limit)
    override fun observeUnsyncedCount(): Flow<Int> = flowOf(0)
    override suspend fun markHcSynced(id: Long, version: Long) { rows[id]?.let { if (it.version == version) rows[id] = it.copy(hcSyncedVersion = version) } }
    override suspend fun countWithPhoto(path: String) = rows.values.count { it.photoPath == path }
    override suspend fun photoPaths(): List<String> = rows.values.mapNotNull { it.photoPath }.distinct()
}

private class FakeOutbox : HcOutboxDao {
    val pending = linkedMapOf<String, HcPendingDelete>()
    override suspend fun queue(d: HcPendingDelete) { pending[d.clientRecordId] = d }
    override suspend fun pending(limit: Int) = pending.values.take(limit)
    override suspend fun clear(ids: List<String>) { ids.forEach { pending.remove(it) } }
    override fun observeCount(): Flow<Int> = flowOf(pending.size)
}

private class FakeSink(var allowed: Boolean = true, var failUpserts: Boolean = false) : NutritionSink {
    val upserted = mutableListOf<LogEntryEntity>()
    val deleted = mutableListOf<String>()
    var duringUpsert: (() -> Unit)? = null
    override suspend fun canWrite() = allowed
    override suspend fun upsert(entries: List<LogEntryEntity>) {
        if (failUpserts) throw IllegalStateException("HC down")
        upserted += entries
        duringUpsert?.invoke(); duringUpsert = null
    }
    override suspend fun delete(clientRecordIds: List<String>) { deleted += clientRecordIds }
}

class HealthConnectSyncTest {
    private fun entry(id: Long, version: Long = 10, synced: Long = 0) = LogEntryEntity(
        id = id, epochDay = 20000, slot = MealSlot.LUNCH, loggedAt = 0, zoneOffsetSec = 0, name = "e$id",
        nutrients = Nutrients(100.0), hcClientId = "uuid-$id", version = version, hcSyncedVersion = synced,
    )

    @Test fun writesDirtyEntriesAndClearsDeletes() = runBlocking {
        val entries = FakeEntries().apply { rows[1] = entry(1); rows[2] = entry(2, version = 5, synced = 5) }
        val outbox = FakeOutbox().apply { pending["gone"] = HcPendingDelete("gone") }
        val sink = FakeSink()
        val r = HealthConnectSync(entries, outbox, sink).run()
        assertNull(r.error)
        assertEquals(1, r.written)
        assertEquals(1, r.deleted)
        assertEquals(listOf("uuid-1"), sink.upserted.map { it.hcClientId })
        assertEquals(listOf("gone"), sink.deleted)
        assertTrue(outbox.pending.isEmpty())
        assertEquals(10L, entries.rows[1]!!.hcSyncedVersion)
    }

    @Test fun editDuringWriteStaysDirtyAndIsWrittenAgain() = runBlocking {
        val entries = FakeEntries().apply { rows[1] = entry(1) }
        val sink = FakeSink()
        // The user edits the entry while the first write is in flight.
        sink.duringUpsert = { entries.rows[1] = entries.rows[1]!!.copy(version = 11, name = "edited") }
        HealthConnectSync(entries, FakeOutbox(), sink).run()
        assertEquals(listOf("e1", "edited"), sink.upserted.map { it.name })
        assertEquals(11L, entries.rows[1]!!.hcSyncedVersion)
    }

    @Test fun failureKeepsEverythingQueued() = runBlocking {
        val entries = FakeEntries().apply { rows[1] = entry(1) }
        val sink = FakeSink(failUpserts = true)
        val r = HealthConnectSync(entries, FakeOutbox(), sink).run()
        assertNotNull(r.error)
        assertEquals(0L, entries.rows[1]!!.hcSyncedVersion)
    }

    @Test fun withoutPermissionNothingHappens() = runBlocking {
        val entries = FakeEntries().apply { rows[1] = entry(1) }
        val outbox = FakeOutbox().apply { pending["x"] = HcPendingDelete("x") }
        val r = HealthConnectSync(entries, outbox, FakeSink(allowed = false)).run()
        assertNotNull(r.error)
        assertEquals(1, outbox.pending.size)
    }

    @Test fun manyEntriesAreBatched() = runBlocking {
        val entries = FakeEntries().apply { (1L..250L).forEach { rows[it] = entry(it) } }
        val sink = FakeSink()
        val r = HealthConnectSync(entries, FakeOutbox(), sink).run()
        assertEquals(250, r.written)
        assertEquals(250, sink.upserted.distinctBy { it.id }.size)
    }

    @Test fun nutritionRecordMapping() {
        val e = entry(1, version = 42).copy(
            loggedAt = Instant.parse("2026-11-26T12:30:00Z").toEpochMilli(),
            zoneOffsetSec = -5 * 3600,
            slot = MealSlot.DINNER,
            nutrients = Nutrients(650.0, 40.0, 70.0, 20.0, fiber = 8.0, sugar = null, sodiumMg = 900.0),
        )
        val r = HealthConnectManager.toRecord(e)
        assertEquals("uuid-1", r.metadata.clientRecordId)
        assertEquals(42L, r.metadata.clientRecordVersion)
        assertEquals(ZoneOffset.ofHours(-5), r.startZoneOffset)
        assertEquals(650.0, r.energy!!.inKilocalories, 0.01)
        assertEquals(0.9, r.sodium!!.inGrams, 0.0001)
        assertNull(r.sugar)
        assertEquals(androidx.health.connect.client.records.MealType.MEAL_TYPE_DINNER, r.mealType)
        assertTrue(r.endTime.isAfter(r.startTime))
    }
}
