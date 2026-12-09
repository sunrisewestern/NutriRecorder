package com.nutrirecorder.app

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nutrirecorder.app.data.NutriDatabase
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The diary database upgrades in place: existing targets survive and get an empty weekday plan. */
@RunWith(AndroidJUnit4::class)
class MigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), NutriDatabase::class.java)

    @Test fun migrate1To2KeepsTargetsAndAddsDayTargets() {
        helper.createDatabase(DB, 1).use { db ->
            db.execSQL("INSERT INTO targets (effectiveFromDay, kcal, protein, carbs, fat, fiber, source, note, updatedAt) VALUES (20000, 2400, 160, 270, 75, 32, 'MANUAL', 'mine', 1)")
        }
        helper.runMigrationsAndValidate(DB, 2, true).use { db ->
            db.query("SELECT kcal, note, weekdays FROM targets").use { c ->
                c.moveToFirst()
                assertEquals(2400.0, c.getDouble(0), 0.0)
                assertEquals("mine", c.getString(1))
                assertEquals("", c.getString(2))
            }
            db.execSQL("INSERT INTO day_targets (epochDay, kcal, protein, carbs, fat, fiber, source, note, updatedAt) VALUES (20001, 2600, 160, 320, 75, NULL, 'AI', 'long run', 2)")
            db.query("SELECT COUNT(*) FROM day_targets").use { c -> c.moveToFirst(); assertEquals(1, c.getInt(0)) }
        }
    }

    @Test fun migrate3To4KeepsFoodsAndAddsAnEmptyEditTime() {
        helper.createDatabase(DB, 3).use { db ->
            db.execSQL(
                "INSERT INTO foods (name, brand, source, sourceId, per100g, servingGrams, servingLabel, favorite, useCount, lastUsedAt, createdAt, photoPath, kcal, protein, carbs, fat) " +
                    "VALUES ('Oats', '', 'CUSTOM', NULL, 1, NULL, '', 1, 3, 500, 1234, NULL, 370, 13, 59, 7)",
            )
        }
        helper.runMigrationsAndValidate(DB, 4, true).use { db ->
            db.query("SELECT name, favorite, createdAt, kcal, updatedAt FROM foods").use { c ->
                c.moveToFirst()
                assertEquals("Oats", c.getString(0))
                assertEquals(1, c.getInt(1))
                assertEquals(1234L, c.getLong(2))
                assertEquals(370.0, c.getDouble(3), 0.0)
                assertEquals(0L, c.getLong(4)) // sorting falls back to createdAt
            }
        }
    }

    @Test fun migrate4To5KeepsTargetsAndAddsDayStatus() {
        helper.createDatabase(DB, 4).use { db ->
            db.execSQL("INSERT INTO targets (effectiveFromDay, kcal, protein, carbs, fat, fiber, source, note, updatedAt, weekdays) VALUES (20000, 2400, 160, 270, 75, 32, 'MANUAL', '', 1, '')")
        }
        helper.runMigrationsAndValidate(DB, 5, true).use { db ->
            db.query("SELECT kcal FROM targets").use { c -> c.moveToFirst(); assertEquals(2400.0, c.getDouble(0), 0.0) }
            db.execSQL("INSERT INTO day_status (epochDay, status, updatedAt) VALUES (20001, 'LEFT_OUT', 2)")
            db.query("SELECT status FROM day_status").use { c -> c.moveToFirst(); assertEquals("LEFT_OUT", c.getString(0)) }
        }
    }

    @Test fun migrate5To6GivesDayTargetsNoWeeklyShare() {
        helper.createDatabase(DB, 5).use { db ->
            db.execSQL("INSERT INTO day_targets (epochDay, kcal, protein, carbs, fat, fiber, source, note, updatedAt) VALUES (20001, 2600, 160, 320, 75, NULL, 'AI', 'long run', 2)")
        }
        helper.runMigrationsAndValidate(DB, 6, true).use { db ->
            db.query("SELECT kcal, weeklyKcal FROM day_targets").use { c ->
                c.moveToFirst()
                assertEquals(2600.0, c.getDouble(0), 0.0)
                assertEquals(0.0, c.getDouble(1), 0.0)
            }
        }
    }

    @Test fun migrate6To7KeepsTheDiaryAndAddsBodyMeasurements() {
        helper.createDatabase(DB, 6).use { db ->
            db.execSQL("INSERT INTO targets (effectiveFromDay, kcal, protein, carbs, fat, fiber, source, note, updatedAt, weekdays) VALUES (20000, 2400, 160, 270, 75, 32, 'MANUAL', '', 1, '')")
        }
        helper.runMigrationsAndValidate(DB, 7, true).use { db ->
            db.query("SELECT kcal FROM targets").use { c -> c.moveToFirst(); assertEquals(2400.0, c.getDouble(0), 0.0) }
            db.execSQL("INSERT INTO body_measurements (id, source, measuredAt, epochDay, weightKg, bodyFatPct, muscleKg, leanKg) VALUES ('sh:1', 'SAMSUNG', 1, 20001, 80.5, 19.5, 35.1, NULL)")
            db.query("SELECT weightKg FROM body_measurements WHERE epochDay = 20001").use { c -> c.moveToFirst(); assertEquals(80.5, c.getDouble(0), 0.0) }
        }
    }

    private companion object { const val DB = "migration-test.db" }
}
