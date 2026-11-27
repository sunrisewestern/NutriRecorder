package com.nutrirecorder.app

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nutrirecorder.app.backup.BackupKind
import com.nutrirecorder.app.backup.BackupManager
import com.nutrirecorder.app.data.FoodEntity
import com.nutrirecorder.app.data.FoodSource
import com.nutrirecorder.app.data.MealEntity
import com.nutrirecorder.app.data.MealItemEntity
import com.nutrirecorder.app.data.MealSlot
import com.nutrirecorder.app.data.NewEntry
import com.nutrirecorder.app.data.NutriDatabase
import com.nutrirecorder.app.data.Nutrients
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate

/** Data backup → change things → restore, on an in-memory database (never the app's real one). */
@RunWith(AndroidJUnit4::class)
class BackupRestoreTest {
    private val app = ApplicationProvider.getApplicationContext<NutriApp>()
    private lateinit var db: NutriDatabase
    private var autoSyncBefore = false
    private val file = File(app.cacheDir, "backup-test.zip")

    @Before fun setUp() {
        db = NutriDatabase.inMemory(app)
        app.useDatabaseForTests(db)
        // Keep the test away from Health Connect; put the setting back afterwards.
        autoSyncBefore = app.prefs.hcAutoSync
        app.prefs.hcAutoSync = false
    }

    @After fun tearDown() {
        app.prefs.hcAutoSync = autoSyncBefore
        file.delete()
        db.close()
    }

    @Test fun dataRestoreReplacesDiaryAndKeepsHealthConnectInStep() = runBlocking {
        val repo = app.repository
        val day = LocalDate.now().minusDays(1)
        val ids = repo.log(day, MealSlot.LUNCH, listOf(NewEntry("Soup", Nutrients(200.0, 8.0, 20.0, 9.0)), NewEntry("Bread", Nutrients(150.0, 5.0, 28.0, 2.0))))
        ids.forEach { id -> db.entryDao().byId(id)!!.let { db.entryDao().markHcSynced(it.id, it.version) } }
        repo.saveFood(FoodEntity(name = "Oats", source = FoodSource.CUSTOM, nutrients = Nutrients(370.0, 13.0, 59.0, 7.0)))
        repo.saveMeal(MealEntity(name = "Bowl", servings = 2.0), listOf(MealItemEntity(mealId = 0, position = 0, name = "Rice", nutrients = Nutrients(400.0, 8.0, 88.0, 1.0))))
        val original = ids.map { db.entryDao().byId(it)!! }

        val manager = BackupManager(app)
        val manifest = manager.create(BackupKind.DATA, file, password = null)
        assertEquals(2, manifest.counts["diary entries"])

        // After the backup: one entry is edited, one deleted, one added.
        repo.update(original[0].copy(name = "Soup (edited)"))
        repo.delete(original[1])
        val extra = repo.log(day, MealSlot.SNACK, listOf(NewEntry("Cookie", Nutrients(90.0, 1.0, 12.0, 4.0)))).single()
        val extraClientId = db.entryDao().byId(extra)!!.hcClientId
        val editedVersion = db.entryDao().byId(original[0].id)!!.version

        val opened = manager.open(file, null)
        try { manager.restore(opened) } finally { opened.cleanup() }

        val restored = db.entryDao().forDay(day.toEpochDay())
        assertEquals(listOf("Soup", "Bread"), restored.map { it.name })
        assertEquals(original.map { it.hcClientId }, restored.map { it.hcClientId })
        assertTrue(restored.all { it.needsHcWrite })
        // Above the version this phone already used, so Health Connect accepts the write.
        assertTrue(restored.first { it.id == original[0].id }.version > editedVersion)
        assertNull(db.entryDao().byId(extra))
        val pending = db.outboxDao().pending(10).map { it.clientRecordId }
        assertEquals(listOf(extraClientId), pending) // the cookie is removed from Health Connect; soup and bread aren't

        assertEquals(listOf("Oats"), db.backupDao().allFoods().map { it.name })
        assertEquals(2.0, db.backupDao().allMeals().single().servings, 0.0)
        assertEquals(listOf("Rice"), db.backupDao().allMealItems().map { it.name })
    }
}
