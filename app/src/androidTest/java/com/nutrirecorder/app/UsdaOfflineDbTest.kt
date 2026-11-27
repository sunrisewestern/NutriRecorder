package com.nutrirecorder.app

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nutrirecorder.app.food.UsdaOffline
import com.nutrirecorder.app.food.UsdaReferenceDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The bundled USDA asset loaded into an in-memory database and searched with FTS. */
@RunWith(AndroidJUnit4::class)
class UsdaOfflineDbTest {
    private lateinit var db: UsdaReferenceDatabase
    private lateinit var offline: UsdaOffline
    private var version: String? = null

    @Before fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, UsdaReferenceDatabase::class.java).build()
        offline = UsdaOffline(db, { ctx.assets.open(UsdaOffline.ASSET) }, { version }, { version = it })
    }

    @After fun tearDown() = db.close()

    @Test fun loadsOnceAndFindsFoodsByWordPrefix() = runBlocking {
        offline.ensureLoaded()
        val count = db.dao().count()
        assertTrue("loaded $count", count > 13_000)
        offline.ensureLoaded()
        assertEquals(count, db.dao().count())

        val banana = offline.search("banana raw")
        assertTrue(banana.isNotEmpty())
        assertTrue(banana.take(3).any { it.name.equals("Bananas, raw", true) || it.name.equals("Banana, raw", true) })
        assertTrue(banana.all { it.name.contains("banana", true) && it.name.contains("raw", true) })

        val chicken = offline.search("chick brea")
        assertTrue(chicken.isNotEmpty())
        assertTrue(chicken.all { it.name.contains("chick", true) && it.name.contains("brea", true) })
        assertTrue(version?.startsWith("#usda-fdc") == true)
    }

    @Test fun emptyOrPunctuationQueryReturnsNothing() = runBlocking {
        assertTrue(offline.search("").isEmpty())
        assertTrue(offline.search("\"*").isEmpty())
        assertTrue(offline.search("zzqxw").isEmpty())
    }
}
