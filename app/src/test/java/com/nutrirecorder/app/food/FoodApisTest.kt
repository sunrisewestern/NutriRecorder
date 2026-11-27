package com.nutrirecorder.app.food

import com.nutrirecorder.app.data.FoodSource
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class FoodApisTest {
    private fun j(s: String) = JSONObject(s)

    @Test fun offEnergyFallsBackToKilojoules() {
        val n = OffParser.nutrients(j("""{"energy_100g": 418.4, "proteins_100g": 10, "carbohydrates_100g": "5,5", "fat_100g": 1}"""))!!
        assertEquals(100.0, n.kcal, 0.01)
        assertEquals(5.5, n.carbs, 0.001)
    }

    @Test fun offPrefersKcalAndConvertsSaltToSodium() {
        val n = OffParser.nutrients(j("""{"energy-kcal_100g": 539, "energy_100g": 2228, "proteins_100g": 6.3, "fat_100g": 30.9, "carbohydrates_100g": 57.5, "salt_100g": 0.1}"""))!!
        assertEquals(539.0, n.kcal, 0.01)
        assertEquals(40.0, n.sodiumMg!!, 0.01) // 0.1 g salt = 40 mg sodium
        assertNull(n.fiber)
    }

    @Test fun offSodiumGramsBecomeMilligrams() {
        val n = OffParser.nutrients(j("""{"energy-kcal_100g": 100, "sodium_100g": 0.043, "salt_100g": 0.1075}"""))!!
        assertEquals(43.0, n.sodiumMg!!, 0.01)
    }

    @Test fun offWithoutNutritionIsSkipped() {
        assertNull(OffParser.nutrients(j("""{"nova-group": 4}""")))
        assertNull(OffParser.product(j("""{"code": "1", "product_name": "x"}""")))
    }

    @Test fun offSearchFlowParsesHitsAndProducts() {
        val codes = OffParser.searchCodes(j("""{"hits":[{"code":"931","product_name":"Greek Yogurt"},{"code":"301"},{"code":"931"}]}"""))
        assertEquals(listOf("931", "301"), codes)
        val products = OffParser.products(
            j("""{"products":[{"code":"931","product_name":"Greek Yogurt","brands":"Chobani, Other","serving_quantity":"153","serving_size":"153 g","nutriments":{"energy-kcal_100g":86}}]}"""),
        )
        assertEquals(1, products.size)
        val p = products[0]
        assertEquals(FoodSource.OFF, p.source)
        assertEquals("Chobani", p.brand)
        assertEquals(153.0, p.servingGrams!!, 0.0)
    }

    @Test fun offBrandsArrayDropsLanguagePrefix() {
        assertEquals("Chobani", OffParser.brands(org.json.JSONArray("""["xx:Chobani"]""")))
    }

    @Test fun offBarcodeNotFound() {
        assertNull(OffParser.barcodeResult(j("""{"status":0,"status_verbose":"product not found"}""")))
        assertNotNull(OffParser.barcodeResult(j("""{"status":1,"product":{"code":"3017624010701","product_name":"Nutella","nutriments":{"energy-kcal_100g":539}}}""")))
    }

    @Test fun usdaFoundationUsesAtwaterEnergyAndClampsNegativeCarbs() {
        val hit = UsdaParser.food(
            j(
                """{"fdcId":2727569,"description":"Chicken, breast, meat and skin, raw","dataType":"Foundation",
                "foodNutrients":[{"nutrientId":1093,"unitName":"MG","value":48.1},{"nutrientId":1004,"value":4.78},
                {"nutrientId":1003,"value":21.4},{"nutrientId":1005,"value":-0.428},{"nutrientId":2047,"value":127},{"nutrientId":2048,"value":133}]}""",
            ),
        )!!
        assertEquals(133.0, hit.per100.kcal, 0.0) // specific Atwater preferred over general
        assertEquals(0.0, hit.per100.carbs, 0.0)
        assertEquals(48.1, hit.per100.sodiumMg!!, 0.0)
        assertEquals("2727569", hit.sourceId)
    }

    @Test fun usdaPrefersEnergy1008AndReadsServing() {
        val hit = UsdaParser.food(
            j(
                """{"fdcId":1,"description":"GREEK YOGURT, PLAIN","brandOwner":"Acme","servingSize":170,"servingSizeUnit":"g","householdServingFullText":"1 container",
                "foodNutrients":[{"nutrientId":1008,"value":59},{"nutrientId":2048,"value":61},{"nutrientId":1003,"value":10.2}]}""",
            ),
        )!!
        assertEquals(59.0, hit.per100.kcal, 0.0)
        assertEquals("Greek yogurt, plain", hit.name)
        assertEquals("Acme", hit.brand)
        assertEquals(170.0, hit.servingGrams!!, 0.0)
        assertEquals("1 container", hit.servingLabel)
    }

    @Test fun usdaIgnoresNonGramServings() {
        val hit = UsdaParser.food(j("""{"fdcId":2,"description":"Bread","servingSize":1,"servingSizeUnit":"slice","foodNutrients":[{"nutrientId":1008,"value":250}]}"""))!!
        assertNull(hit.servingGrams)
    }
}
