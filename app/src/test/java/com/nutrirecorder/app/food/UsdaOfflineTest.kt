package com.nutrirecorder.app.food

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class UsdaOfflineTest {
    @Test fun parsesFullLine() {
        val f = UsdaOffline.parseLine("173944\tS\tBananas, raw\t89\t1.09\t22.84\t0.33\t2.6\t12.23\t1\t225\t1 cup, mashed")!!
        assertEquals(173944L, f.fdcId)
        assertEquals("Bananas, raw", f.name)
        assertEquals(89.0, f.nutrients.kcal, 0.0)
        assertEquals(22.84, f.nutrients.carbs, 0.0)
        assertEquals(2.6, f.nutrients.fiber!!, 0.0)
        assertEquals(1.0, f.nutrients.sodiumMg!!, 0.0)
        assertEquals(225.0, f.servingGrams!!, 0.0)
        assertEquals("1 cup, mashed", f.servingLabel)
    }

    @Test fun optionalValuesMayBeEmpty() {
        val f = UsdaOffline.parseLine("167629\tS\tMelon, banana (Navajo)\t21\t0.84\t4.06\t0.2\t\t\t\t\t")!!
        assertNull(f.nutrients.fiber)
        assertNull(f.nutrients.sugar)
        assertNull(f.servingGrams)
        assertEquals("", f.servingLabel)
    }

    @Test fun skipsHeaderAndBrokenLines() {
        assertNull(UsdaOffline.parseLine("#usda-fdc v1"))
        assertNull(UsdaOffline.parseLine(""))
        assertNull(UsdaOffline.parseLine("x\tS\tName\t1\t1\t1\t1\t\t\t\t\t"))
        assertNull(UsdaOffline.parseLine("1\tS\tName\t\t1\t1\t1\t\t\t\t\t")) // no kcal
        assertNull(UsdaOffline.parseLine("1\tS\tName\t10\t1"))
    }

    @Test fun ftsQueryUsesPrefixesAndDropsPunctuation() {
        assertEquals("chick* bre*", UsdaOffline.ftsQuery("Chick, bre"))
        assertEquals("greek* yogurt*", UsdaOffline.ftsQuery("  greek \"yogurt\" "))
        assertEquals("crème* brûlée*", UsdaOffline.ftsQuery("Crème-brûlée"))
        assertNull(UsdaOffline.ftsQuery("a"))
        assertNull(UsdaOffline.ftsQuery("*()\""))
    }

    @Test fun bundledAssetParsesCompletely() {
        val file = File("src/main/assets/${UsdaOffline.ASSET}")
        assertTrue("asset missing at ${file.absolutePath}", file.exists())
        val rows = file.inputStream().use { UsdaOffline.parse(it) }
        assertTrue("only ${rows.size} rows", rows.size > 13_000)
        assertEquals(rows.size, rows.map { it.fdcId }.toSet().size)
        assertTrue(rows.all { it.nutrients.kcal in 0.0..950.0 && it.nutrients.protein <= 100 && it.nutrients.fat <= 100 })
        val banana = rows.firstOrNull { it.name == "Bananas, raw" }
        assertNotNull(banana)
        assertEquals(89.0, banana!!.nutrients.kcal, 0.5)
        assertEquals(setOf("S", "F", "W"), rows.map { it.dataset }.toSet())
    }
}
