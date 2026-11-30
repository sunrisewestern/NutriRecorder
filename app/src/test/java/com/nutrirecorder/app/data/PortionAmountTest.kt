package com.nutrirecorder.app.data

import com.nutrirecorder.app.ai.EstimatedItem
import com.nutrirecorder.app.ai.NutritionAi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PortionAmountTest {
    private fun kinds(p: PortionAmount) = p.units.map { it.kind }

    @Test fun gramsLabelScalesTheWeight() {
        val p = PortionAmount("150 g", 150.0)
        assertEquals(listOf(AmountUnit.Kind.GRAMS), kinds(p))
        assertEquals(150.0, p.units.first().base, 1e-9)
        assertEquals("150 g", p.labelFor(1.0))
        assertEquals("200 g", p.labelFor(200.0 / 150.0))
        assertEquals(200.0, p.gramsFor(200.0 / 150.0)!!, 1e-9)
    }

    @Test fun aiGramsLabelKeepsItsNote() {
        val p = PortionAmount("150 g (AI estimate)", 150.0)
        assertEquals("75 g (AI estimate)", p.labelFor(0.5))
    }

    @Test fun servingsLabelCountsServingsAndGrams() {
        val p = PortionAmount("1 × slice (30 g)", 30.0)
        assertEquals(listOf(AmountUnit.Kind.COUNT, AmountUnit.Kind.GRAMS), kinds(p))
        assertEquals("slice", p.units[0].chip)
        assertEquals("2 × slice (60 g)", p.labelFor(2.0))
        assertEquals(60.0, p.gramsFor(2.0)!!, 1e-9)
    }

    @Test fun mealServingsPluralise() {
        val p = PortionAmount("1 serving", null)
        assertEquals(listOf(AmountUnit.Kind.COUNT), kinds(p))
        assertEquals("2 servings", p.labelFor(2.0))
        assertEquals("1 serving", PortionAmount("2 servings", null).labelFor(0.5))
        assertNull(p.gramsFor(2.0))
    }

    @Test fun otherUnitsAndDecimalCommas() {
        assertEquals("375 ml", PortionAmount("250 ml", null).labelFor(1.5))
        assertEquals(1.5, PortionAmount("1,5 cups", null).units.first().base, 1e-9)
    }

    @Test fun noAmountFallsBackToAPortionMultiplier() {
        val p = PortionAmount("", null)
        assertEquals(listOf(AmountUnit.Kind.PORTION), kinds(p))
        assertEquals("× 2", p.labelFor(2.0))
        assertEquals("bowl × 0.5", PortionAmount("bowl", null).labelFor(0.5))
        assertEquals("AI estimate", PortionAmount("AI estimate", null).labelFor(1.0))
        // A weight without a numeric label still lets it be typed in grams.
        assertEquals("100 g", PortionAmount("AI estimate", 50.0).labelFor(2.0))
    }

    @Test fun photoAdjustPromptSendsTheCurrentItems() {
        val items = listOf(EstimatedItem("rice", 150.0, Nutrients(195.0, 4.0, 42.0, 0.4)))
        val prompt = NutritionAi.photoPrompt("the rice was 200 g", items)
        assertTrue("\"name\":\"rice\"" in prompt)
        assertTrue("\"grams\":150" in prompt)
        assertTrue("The person's request (follow it; trust it over the photo): the rice was 200 g" in prompt)
        assertTrue("complete updated list" in prompt)
        val first = NutritionAi.photoPrompt("ate half")
        assertTrue("Estimate every distinct food" in first)
        assertTrue("ate half" in first)
        assertFalse("current items" in first)
    }
}
