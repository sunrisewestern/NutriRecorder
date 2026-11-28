package com.nutrirecorder.app.ui

import com.nutrirecorder.app.data.MealSlot
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class OverlayTest {
    @Test fun foodEditorRoundTripsWithPipeInBarcode() {
        val o = Overlay.FoodEditor(null, "ABC|123", LocalDate.of(2026, 11, 27), MealSlot.LUNCH, label = true)
        assertEquals(o, Overlay.decode(o.encode()))
    }

    @Test fun plainFoodEditorRoundTrips() {
        val o = Overlay.FoodEditor(42L, null)
        assertEquals(o, Overlay.decode(o.encode()))
    }
}
