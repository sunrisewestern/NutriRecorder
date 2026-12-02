package com.nutrirecorder.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The calorie ring's "Macro split": protein and carbs 4 kcal/g, fat 9 kcal/g. */
class MacroSharesTest {
    @Test fun splitsByEnergyNotGrams() {
        // 82 g protein = 328, 130 g carbs = 520, 41 g fat = 369 → 1217 kcal from macros.
        val (p, c, f) = Nutrients(1240.0, 82.0, 130.0, 41.0).macroShares!!
        assertEquals(328.0 / 1217, p, 1e-9)
        assertEquals(520.0 / 1217, c, 1e-9)
        assertEquals(369.0 / 1217, f, 1e-9)
        assertEquals(1.0, p + c + f, 1e-9)
    }

    @Test fun fatOnlyFillsTheWholeSplit() {
        val (p, c, f) = Nutrients(90.0, fat = 10.0).macroShares!!
        assertEquals(0.0, p, 0.0)
        assertEquals(0.0, c, 0.0)
        assertEquals(1.0, f, 1e-9)
    }

    @Test fun caloriesWithoutMacrosHaveNoSplit() {
        assertNull(Nutrients(250.0).macroShares)
        assertNull(Nutrients.ZERO.macroShares)
        assertNull(Nutrients(100.0, protein = -5.0).macroShares)
    }
}
