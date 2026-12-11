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
import org.junit.Assert.assertFalse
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

    @Test fun aBarcodeFindsOneFoodAndAProductGetsItsOwnCodeBack() = runBlocking {
        val off = repo.remember(FoodEntity(name = "Yogurt", source = FoodSource.OFF, sourceId = "931", nutrients = Nutrients(86.0)))
        val mine = repo.saveFood(FoodEntity(name = "My yogurt", nutrients = Nutrients(90.0)))
        assertTrue(repo.setBarcode(mine, "931"))
        assertEquals(mine, repo.foodByBarcode("931")!!.id)
        assertNull(repo.food(off.id)!!.barcode)

        // Freed again: looking the product up online gives it back its own code.
        repo.deleteFood(repo.food(mine)!!)
        assertEquals(off.id, repo.remember(off.copy(id = 0, barcode = null)).id)
        assertEquals(off.id, repo.foodByBarcode("931")!!.id)
        assertFalse(repo.setBarcode(mine, "931")) // deleted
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

    @Test fun deleteAllAndRestoreBringsEntriesBackForHealthConnect() = runBlocking {
        val day = LocalDate.now(zone).minusDays(1)
        val ids = repo.log(day, MealSlot.LUNCH, listOf(NewEntry("A", Nutrients(100.0, 1.0, 1.0, 1.0)), NewEntry("B", Nutrients(200.0, 2.0, 2.0, 2.0))))
        ids.forEach { id -> db.entryDao().byId(id)!!.let { db.entryDao().markHcSynced(it.id, it.version) } }
        val before = ids.map { db.entryDao().byId(it)!! }

        val removed = repo.deleteAll(before)
        assertEquals(2, removed.size)
        assertTrue(db.entryDao().forDay(day.toEpochDay()).isEmpty())
        assertEquals(2, db.outboxDao().pending(10).size)

        repo.restore(removed)
        val back = db.entryDao().forDay(day.toEpochDay())
        assertEquals(listOf("A", "B"), back.map { it.name })
        assertEquals(before.map { it.id }, back.map { it.id })
        assertEquals(before.map { it.hcClientId }, back.map { it.hcClientId })
        assertTrue(back.all { it.needsHcWrite }) // written again even if the delete already reached Health Connect
        assertTrue(db.outboxDao().pending(10).isEmpty())
    }

    @Test fun moveAndUndoMove() = runBlocking {
        val day = LocalDate.now(zone).minusDays(2)
        val id = repo.log(day, MealSlot.BREAKFAST, listOf(NewEntry("Eggs", Nutrients(150.0, 12.0, 1.0, 10.0)))).single()
        val original = db.entryDao().byId(id)!!
        db.entryDao().markHcSynced(id, original.version)

        val target = day.plusDays(1)
        val before = repo.move(listOf(original), target, MealSlot.LUNCH)
        val moved = db.entryDao().byId(id)!!
        assertEquals(target.toEpochDay(), moved.epochDay)
        assertEquals(MealSlot.LUNCH, moved.slot)
        assertEquals(target, Instant.ofEpochMilli(moved.loggedAt).atZone(zone).toLocalDate())
        assertTrue(moved.needsHcWrite)

        repo.restorePlacement(before)
        val back = db.entryDao().byId(id)!!
        assertEquals(original.epochDay, back.epochDay)
        assertEquals(original.slot, back.slot)
        assertEquals(original.loggedAt, back.loggedAt)
        assertTrue(back.version > moved.version)

        // Moving to where it already is changes nothing.
        assertTrue(repo.move(listOf(back), day, null).isEmpty())
    }

    @Test fun copyKeepsEachSlotWhenNoneGiven() = runBlocking {
        val from = LocalDate.now(zone).minusDays(1)
        repo.log(from, MealSlot.BREAKFAST, listOf(NewEntry("Oats", Nutrients(300.0, 10.0, 50.0, 5.0))))
        repo.log(from, MealSlot.DINNER, listOf(NewEntry("Pasta", Nutrients(600.0, 20.0, 90.0, 15.0))))
        val list = db.entryDao().forDay(from.toEpochDay())
        val to = LocalDate.now(zone)

        val ids = repo.copy(list, to, null)
        assertEquals(2, ids.size)
        val copied = db.entryDao().forDay(to.toEpochDay()).associate { it.name to it.slot }
        assertEquals(MealSlot.BREAKFAST, copied["Oats"])
        assertEquals(MealSlot.DINNER, copied["Pasta"])

        repo.copy(list, to, MealSlot.SNACK)
        assertEquals(2, db.entryDao().forDay(to.toEpochDay()).count { it.slot == MealSlot.SNACK })
        assertEquals(2, db.entryDao().forDay(from.toEpochDay()).size) // originals untouched
    }

    @Test fun weekdayPlanIsVersionedAndCarriedOver() = runBlocking {
        val today = LocalDate.now(zone)
        repo.setTargets(TargetEntity(0, 2400.0, 160.0, 270.0, 75.0), from = today.minusDays(10))
        val plan = com.nutrirecorder.app.data.WeekdayPlan().with(java.time.DayOfWeek.SUNDAY, com.nutrirecorder.app.data.DayAdjust(kcal = 600.0, carbs = 130.0))
        assertTrue(repo.setWeekdayPlan(plan, from = today))
        val all = repo.observeTargets().first()
        assertEquals(2, all.size)
        assertTrue(all.first().weekdayPlan.isEmpty) // earlier days keep the plan they had
        assertEquals(plan.days, all.last().weekdayPlan.days)

        // New base targets keep the weekday plan.
        repo.setTargets(TargetEntity(0, 2200.0, 150.0, 240.0, 70.0), from = today.plusDays(1))
        assertEquals(plan.days, repo.observeTargets().first().last().weekdayPlan.days)

        val nextSunday = today.plusDays(((java.time.DayOfWeek.SUNDAY.value - today.dayOfWeek.value + 7) % 7 + 7).toLong())
        assertEquals(2800.0, repo.resolvedTarget(nextSunday)!!.kcal, 0.0)

        repo.setDayTarget(com.nutrirecorder.app.data.DayTargetEntity(nextSunday.toEpochDay(), 2900.0, 150.0, 400.0, 70.0))
        assertEquals(2900.0, repo.resolvedTarget(nextSunday)!!.kcal, 0.0)
        repo.clearDayTarget(nextSunday)
        assertEquals(2800.0, repo.resolvedTarget(nextSunday)!!.kcal, 0.0)
    }
}
