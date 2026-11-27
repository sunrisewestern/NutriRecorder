package com.nutrirecorder.app.health

import com.nutrirecorder.app.data.EntryDao
import com.nutrirecorder.app.data.HcOutboxDao
import com.nutrirecorder.app.data.LogEntryEntity
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What the sync needs from Health Connect (an interface so tests can fake it). */
interface NutritionSink {
    suspend fun canWrite(): Boolean
    suspend fun upsert(entries: List<LogEntryEntity>)
    suspend fun delete(clientRecordIds: List<String>)
}

class HealthConnectSink(private val hc: HealthConnectManager) : NutritionSink {
    override suspend fun canWrite() = hc.isAvailable && HealthConnectManager.WRITE_NUTRITION in hc.grantedPermissions()
    override suspend fun upsert(entries: List<LogEntryEntity>) = hc.upsertNutrition(entries)
    override suspend fun delete(clientRecordIds: List<String>) = hc.deleteNutrition(clientRecordIds)
}

data class SyncOutcome(val written: Int, val deleted: Int, val error: String? = null)

/**
 * Pushes the diary to Health Connect. Works like an outbox: entries whose version is newer than
 * the last version written are upserted, and queued deletes are sent and then cleared. Anything
 * that fails stays queued for the next run, so edits and deletes made while sync was off or
 * Health Connect was unreachable are never lost.
 */
class HealthConnectSync(
    private val entries: EntryDao,
    private val outbox: HcOutboxDao,
    private val sink: NutritionSink,
) {
    private val mutex = Mutex()

    suspend fun run(): SyncOutcome = mutex.withLock {
        var written = 0
        var deleted = 0
        try {
            // Inside the try: the permission check is an IPC call that can fail while Health Connect restarts.
            if (!sink.canWrite()) return SyncOutcome(0, 0, "Health Connect write access isn't granted")
            for (round in 0 until MAX_ROUNDS) {
                val batch = outbox.pending(BATCH)
                if (batch.isEmpty()) break
                val ids = batch.map { it.clientRecordId }
                sink.delete(ids)
                outbox.clear(ids)
                deleted += ids.size
            }
            // An entry edited during a write keeps version > synced and is written again in a later
            // round; MAX_ROUNDS stops a loop if the same rows somehow keep coming back.
            for (round in 0 until MAX_ROUNDS) {
                val batch = entries.needingHcWrite(BATCH)
                if (batch.isEmpty()) break
                sink.upsert(batch)
                batch.forEach { entries.markHcSynced(it.id, it.version) }
                written += batch.size
            }
            SyncOutcome(written, deleted)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            SyncOutcome(written, deleted, e.message ?: e.javaClass.simpleName)
        }
    }

    companion object {
        const val BATCH = 100
        private const val MAX_ROUNDS = 200
    }
}
