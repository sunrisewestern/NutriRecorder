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

    private companion object { const val DB = "migration-test.db" }
}
