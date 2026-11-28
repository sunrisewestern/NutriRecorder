package com.nutrirecorder.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NutritionAiTest {
    @Test fun parsesFencedJsonWithProseAndStringNumbers() {
        val text = """
            Here is my estimate:
            ```json
            {"items":[{"name":"rice","grams":"200 g","kcal":"260","protein_g":5,"carbs_g":"56","fat_g":0.6,"confidence":"High"},
                      {"name":"curry {chicken}","grams":"150-250","protein_g":30,"carbs_g":10,"fat_g":15}],
             "notes":"Assumed one tablespoon of oil."}
            ```
            Enjoy!
        """.trimIndent()
        val e = NutritionAi.parsePhoto(text)
        assertEquals(2, e.items.size)
        assertEquals(200.0, e.items[0].grams!!, 0.0)
        assertEquals(260.0, e.items[0].nutrients.kcal, 0.0)
        assertEquals("high", e.items[0].confidence)
        // range → midpoint; missing kcal → from macros (30*4 + 10*4 + 15*9 = 295)
        assertEquals(200.0, e.items[1].grams!!, 0.0)
        assertEquals(295.0, e.items[1].nutrients.kcal, 0.0)
        assertEquals("curry {chicken}", e.items[1].name)
        assertEquals("Assumed one tablespoon of oil.", e.notes)
    }

    @Test fun acceptsBareArray() {
        val e = NutritionAi.parsePhoto("""[{"name":"apple","grams":180,"kcal":94,"protein_g":0.5,"carbs_g":25,"fat_g":0.3}]""")
        assertEquals(1, e.items.size)
        assertEquals("apple", e.items[0].name)
    }

    @Test fun emptyItemsKeepNotes() {
        val e = NutritionAi.parsePhoto("""{"items":[],"notes":"This is a cat."}""")
        assertTrue(e.items.isEmpty())
        assertEquals("This is a cat.", e.notes)
    }

    @Test(expected = LlmException::class)
    fun garbageThrowsReadableError() {
        NutritionAi.parsePhoto("I can't see any food, sorry.")
    }

    @Test fun negativeValuesAreSanitized() {
        val e = NutritionAi.parsePhoto("""{"items":[{"name":"x","kcal":-5,"protein_g":-1,"carbs_g":2,"fat_g":1}]}""")
        assertEquals(0.0, e.items[0].nutrients.kcal, 0.0)
        assertEquals(0.0, e.items[0].nutrients.protein, 0.0)
    }

    @Test fun parsesTargetsAfterMarkdown() {
        val text = """
            ## Reasoning
            You train 4×/week, so protein is set at **2 g/kg** {not lower}.

            ```json
            {"kcal": 2450, "protein_g": "160", "carbs_g": 280, "fat_g": 75, "fiber_g": 34}
            ```
        """.trimIndent()
        val t = NutritionAi.parseTargets(text)
        assertEquals(2450.0, t.kcal, 0.0)
        assertEquals(160.0, t.protein, 0.0)
        assertEquals(34.0, t.fiber!!, 0.0)
        assertTrue(t.rationale.startsWith("## Reasoning"))
        assertFalse(t.rationale.contains("```"))
        assertFalse(t.rationale.contains("\"kcal\""))
    }

    @Test fun targetsWithoutFiber() {
        val t = NutritionAi.parseTargets("""Fine. {"kcal": 2000, "protein_g": 120, "carbs_g": 220, "fat_g": 70}""")
        assertNull(t.fiber)
        assertEquals("Fine.", t.rationale)
    }

    @Test(expected = LlmException::class)
    fun implausibleTargetsRejected() {
        NutritionAi.parseTargets("""{"kcal": 120, "protein_g": 10}""")
    }

    @Test fun numberParsing() {
        assertEquals(12.0, AiJson.number("12")!!, 0.0)
        assertEquals(12.5, AiJson.number("~12,5 g")!!, 0.0)
        assertEquals(225.0, AiJson.number("200 to 250")!!, 0.0)
        assertNull(AiJson.number("none"))
        assertNull(AiJson.number(null))
    }

    @Test fun parsesFoodFromDescription() {
        val text = """{"name":"Greek yogurt 2%","brand":"Fage","per":"serving","serving_label":"1 pot","serving_grams":"170 g",
            "kcal":124,"protein_g":17,"carbs_g":6.6,"fat_g":3.4,"fiber_g":0,"sugar_g":6,"sodium_mg":61,"notes":"From the label."}"""
        val f = NutritionAi.parseFood(text, per100gRequested = true)
        assertEquals("Greek yogurt 2%", f.name)
        assertEquals("Fage", f.brand)
        assertFalse(f.per100g) // the answer's own basis wins over the request
        assertEquals("1 pot", f.servingLabel)
        assertEquals(170.0, f.servingGrams!!, 0.0)
        assertEquals(124.0, f.nutrients.kcal, 0.0)
        assertEquals(61.0, f.nutrients.sodiumMg!!, 0.0)
    }

    @Test fun foodWithoutBasisUsesTheRequestedOneAndMacrosForCalories() {
        val f = NutritionAi.parseFood("""Sure: {"name":"Oats","protein_g":13,"carbs_g":60,"fat_g":7}""", per100gRequested = true)
        assertTrue(f.per100g)
        assertEquals(13 * 4 + 60 * 4 + 7 * 9.0, f.nutrients.kcal, 0.0)
    }

    @Test(expected = LlmException::class)
    fun foodWithoutValuesIsAnError() {
        NutritionAi.parseFood("I don't know that food.", per100gRequested = true)
    }

    @Test fun parsesMealIngredients() {
        val text = """```json
            {"name":"Burrito bowl","servings":2,"items":[
              {"name":"rice","grams":300,"kcal":390,"protein_g":7,"carbs_g":85,"fat_g":1},
              {"name":"chicken","grams":200,"kcal":330,"protein_g":62,"carbs_g":0,"fat_g":7}],
             "notes":"Two portions."}
            ```"""
        val m = NutritionAi.parseMeal(text)
        assertEquals("Burrito bowl", m.name)
        assertEquals(2.0, m.servings, 0.0)
        assertEquals(2, m.items.size)
        assertEquals(720.0, m.items.sumOf { it.nutrients.kcal }, 0.0)
        assertEquals("Two portions.", m.notes)
    }

    @Test(expected = LlmException::class)
    fun mealWithoutItemsIsAnError() {
        NutritionAi.parseMeal("""{"name":"x","items":[]}""")
    }

    // ---- Foods and meals from a photo ----

    @Test fun photoPromptsAskAboutTheAttachedPhotoAndKeepNotes() {
        val food = NutritionAi.foodPrompt("", per100g = false, photo = true)
        assertTrue("attached photo" in food)
        assertTrue("portion shown in the photo" in food)
        assertFalse("Notes from the person" in food)
        assertTrue("Notes from the person (trust these over the photo): homemade" in NutritionAi.foodPrompt("homemade", per100g = true, photo = true))
        val meal = NutritionAi.mealPrompt("large plate", null, photo = true)
        assertTrue("attached photo" in meal)
        assertTrue("large plate" in meal)
        // Text requests are unchanged.
        assertTrue(NutritionAi.foodPrompt("oats", per100g = true).startsWith("Fill in the nutrition for this food: oats"))
    }

    // ---- Nutrition label photos ----

    @Test fun labelConvertsKilojoulesAndSaltAndKeepsNameEmpty() {
        val s = NutritionAi.parseLabel(
            """```json
            {"name":"","brand":"","per":"100g","serving_label":"1 bar","serving_grams":"40 g","energy_kj":1700,
             "protein_g":"8 g","carbs_g":60,"fat_g":15,"sugar_g":20,"salt_g":0.3,"notes":"Used the per 100 g column."}
            ```""",
        )
        assertEquals("", s.name)
        assertTrue(s.per100g)
        assertEquals("1 bar", s.servingLabel)
        assertEquals(40.0, s.servingGrams!!, 0.0)
        assertEquals(1700 / 4.184, s.nutrients.kcal, 0.01)
        assertEquals(8.0, s.nutrients.protein, 0.0)
        assertEquals(120.0, s.nutrients.sodiumMg!!, 0.001)
        assertNull(s.nutrients.fiber)
        assertEquals("Used the per 100 g column.", s.notes)
    }

    @Test fun labelPerServingWithPrintedKcalWins() {
        val s = NutritionAi.parseLabel(
            """{"name":"Granola","brand":"Acme","per":"serving","serving_label":"2/3 cup","serving_grams":55,"kcal":230,
               "energy_kj":999,"protein_g":5,"carbs_g":37,"fat_g":8,"fiber_g":4,"sodium_mg":160,"salt_g":9}""",
        )
        assertEquals("Granola", s.name)
        assertEquals("Acme", s.brand)
        assertFalse(s.per100g)
        assertEquals(230.0, s.nutrients.kcal, 0.0)
        assertEquals(160.0, s.nutrients.sodiumMg!!, 0.0)
        assertEquals(4.0, s.nutrients.fiber!!, 0.0)
    }

    @Test fun labelErrorExplainsWhatThePhotoShows() {
        val e = runCatching { NutritionAi.parseLabel("""{"error":"a photo of a cat"}""") }.exceptionOrNull()
        assertTrue(e is LlmException)
        assertTrue(e!!.message!!.contains("a photo of a cat"))
    }

    @Test fun labelZeroKcalAndSodiumPlaceholdersUseKilojoulesAndSalt() {
        val s = NutritionAi.parseLabel("""{"per":"100g","kcal":0,"energy_kj":837,"sodium_mg":0,"salt_g":1.2,"protein_g":5,"carbs_g":30,"fat_g":2}""")
        assertEquals(837 / 4.184, s.nutrients.kcal, 0.01)
        assertEquals(480.0, s.nutrients.sodiumMg!!, 0.001)
    }

    @Test fun labelErrorWinsOverNullValues() {
        val e = runCatching { NutritionAi.parseLabel("""{"error":"label too blurry","kcal":null,"protein_g":null}""") }.exceptionOrNull()
        assertTrue(e!!.message!!.contains("label too blurry"))
    }

    @Test(expected = LlmException::class)
    fun labelWithoutJsonIsAnError() {
        NutritionAi.parseLabel("I can't see a label here.")
    }
}
