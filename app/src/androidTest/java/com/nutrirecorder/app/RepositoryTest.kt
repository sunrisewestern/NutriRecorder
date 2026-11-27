package com.nutrirecorder.app

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nutrirecorder.app.data.EntrySource
import com.nutrirecorder.app.data.FoodEntity
import com.nutrirecorder.app.data.FoodSource
import com.nutrirecorder.app.data.MealEntity
import com.nutrirecorder.app.data.MealItemEntity
import com.nutrirecorder.app.data.MealSlot
import com.nutrirecorder.app.data.NewEntry
import com.nutrirecorder.app.data.NutriDatabase
import com.nutrirecorder.app.data.NutriRepository
import com.nutrirecorder.app.data.Nutrients
import com.nutrirecorder.app.data.TargetEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Repository on an in-memory database (never the app's real one). */
@RunWith(AndroidJUnit4::class)
class RepositoryTest {
    private lateinit var db: NutriDatabase
    private lateinit var repo: NutriRepository
    private var changes = 0
    private val zone = ZoneId.of("Europe/Berlin")

    @Before fun setUp() {
        db = NutriDatabase.inMemory(ApplicationProvider.getApplicationContext())
        repo = NutriRepository(db, zone = { zone }, onDiaryChanged = { changes++ })
    }

    @After fun tearDown() = db.close()

    @Test fun logUpdateDeleteKeepHealthConnectBookkeeping() = runBlocking {
        val past = LocalDate.now(zone).minusDays(3)
        val id = repo.log(past, MealSlot.LUNCH, listOf(NewEntry("Soup", Nutrients(200.0, 8.0, 20.0, 9.0)))).single()
        var e = db.entryDao().byId(id)!!
        assertEquals(past, Instant.ofEpochMilli(e.loggedAt).atZone(zone).toLocalDate()) // time inside the diary day
        assertTrue(e.needsHcWrite)
        assertEquals(1, changes)

        // Pretend it was synced, then edit: version goes up, client id stays.
        db.entryDao().markHcSynced(id, e.version)
        e = db.entryDao().byId(id)!!
        val clientId = e.hcClientId
        repo.update(e.copy(slot = MealSlot.DINNER, nutrients = e.nutrients.copy(kcal = 250.0)))
        val edited = db.entryDao().byId(id)!!
        assertTrue(edited.needsHcWrite)
        assertEquals(clientId, edited.hcClientId)
        assertEquals(19, Instant.ofEpochMilli(edited.loggedAt).atZone(zone).hour) // moved to dinner time

        // Deleting a synced entry queues a Health Connect delete.
        repo.delete(edited)
        assertNull(db.entryDao().byId(id))
        assertEquals(listOf(clientId), db.outboxDao().pending(10).map { it.clientRecordId })
    }

    @Test fun deletingUnsyncedEntryStillQueuesHealthConnectDelete() = runBlocking {
        // A sync could be writing the entry at this moment, so the delete is always queued.
        val id = repo.log(LocalDate.now(zone), MealSlot.SNACK, listOf(NewEntry("Apple", Nutrients(95.0)))).single()
        val e = db.entryDao().byId(id)!!
        repo.delete(e)
        assertEquals(listOf(e.hcClientId), db.outboxDao().pending(10).map { it.clientRecordId })
    }

    @Test fun deletingStaleCopyUsesCurrentRow() = runBlocking {
        val id = repo.log(LocalDate.now(zone), MealSlot.SNACK, listOf(NewEntry("Apple", Nutrients(95.0)))).single()
        val stale = db.entryDao().byId(id)!!
        db.entryDao().markHcSynced(id, stale.version) // synced in the background after the UI read it
        repo.delete(stale)
        assertNull(db.entryDao().byId(id))
        assertEquals(1, db.outboxDao().pending(10).size)
    }

    @Test fun onlineFoodIsStoredOnce() = runBlocking {
        val off = FoodEntity(name = "Yogurt", source = FoodSource.OFF, sourceId = "931", nutrients = Nutrients(86.0))
        val a = repo.remember(off)
        val b = repo.remember(off.copy(name = "Yogurt again"))
        assertEquals(a.id, b.id)
        assertEquals(a.id, repo.foodByBarcode("931")!!.id)
    }

    @Test fun mealSaveReplacesItemsAndKeepsId() = runBlocking {
        val id = repo.saveMeal(MealEntity(name = "Bowl"), listOf(MealItemEntity(mealId = 0, position = 0, name = "Rice", nutrients = Nutrients(200.0))))
        val again = repo.saveMeal(
            repo.meal(id)!!.meal.copy(name = "Big bowl", servings = 2.0),
            listOf(
                MealItemEntity(mealId = 0, position = 0, name = "Rice", nutrients = Nutrients(300.0)),
                MealItemEntity(mealId = 0, position = 1, name = "Beans", nutrients = Nutrients(100.0)),
            ),
        )
        assertEquals(id, again)
        val m = repo.meal(id)!!
        assertEquals("Big bowl", m.meal.name)
        assertEquals(listOf("Rice", "Beans"), m.items.map { it.name })
        assertEquals(200.0, m.perServing.kcal, 0.0)
        assertEquals(1, repo.observeMeals().first().size)
    }

    @Test fun entriesBecomeAMeal() = runBlocking {
        val day = LocalDate.now(zone)
        repo.log(day, MealSlot.BREAKFAST, listOf(NewEntry("Eggs", Nutrients(150.0), source = EntrySource.QUICK), NewEntry("Toast", Nutrients(120.0))))
        val id = repo.saveEntriesAsMeal("My breakfast", db.entryDao().forDay(day.toEpochDay()))
        assertEquals(270.0, repo.meal(id)!!.total.kcal, 0.0)
    }

    @Test fun targetsKeepHistory() = runBlocking {
        val today = LocalDate.now(zone)
        repo.setTargets(TargetEntity(0, 2000.0, 120.0, 220.0, 70.0), from = today.minusDays(10))
        repo.setTargets(TargetEntity(0, 2400.0, 160.0, 260.0, 75.0), from = today)
        assertEquals(2000.0, repo.targetFor(today.minusDays(1))!!.kcal, 0.0)
        assertEquals(2400.0, repo.targetFor(today)!!.kcal, 0.0)
        assertNotEquals(null, repo.targetFor(today.minusDays(10)))
        assertNull(repo.targetFor(today.minusDays(11)))
    }
}
