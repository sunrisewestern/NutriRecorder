package com.nutrirecorder.app.food

import com.nutrirecorder.app.ai.EstimatedItem
import com.nutrirecorder.app.data.EntrySource
import com.nutrirecorder.app.data.FoodEntity
import com.nutrirecorder.app.data.FoodSource
import com.nutrirecorder.app.data.MealEntity
import com.nutrirecorder.app.data.MealItemEntity
import com.nutrirecorder.app.data.MealWithItems
import com.nutrirecorder.app.data.Nutrients
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FoodMatchTest {
    private val oatmeal = FoodEntity(id = 1, name = "燕麦粥", nutrients = Nutrients(kcal = 80.0, protein = 3.0, carbs = 14.0, fat = 1.5))
    private val eggs = FoodEntity(id = 2, name = "Eggs", nutrients = Nutrients(kcal = 150.0, protein = 12.0, carbs = 1.0, fat = 10.0))
    private val acai = FoodEntity(id = 3, name = "Açaí Bowl", nutrients = Nutrients(kcal = 110.0))
    private val bar = FoodEntity(id = 4, name = "Protein bar", per100g = false, nutrients = Nutrients(kcal = 210.0))
    private val rice = FoodEntity(id = 5, name = "Rice", nutrients = Nutrients(kcal = 130.0))
    private val bowl = MealWithItems(
        MealEntity(id = 9, name = "Lunch bowl", servings = 2.0),
        listOf(
            MealItemEntity(mealId = 9, position = 0, name = "Rice", grams = 300.0, nutrients = Nutrients(kcal = 390.0)),
            MealItemEntity(mealId = 9, position = 1, name = "Chicken", grams = 200.0, nutrients = Nutrients(kcal = 330.0)),
        ),
    )
    private val foods = listOf(oatmeal, eggs, acai, bar, rice)

    @Test fun sameNameIsExactWhateverTheSpellingDetails() {
        val found = FoodMatcher.mine(listOf("acai bowl"), foods, emptyList())
        assertEquals(listOf("food:3"), found.map { it.key })
        assertTrue(found.single().exact)
    }

    @Test fun sharedWordsAreOfferedButNotExact() {
        val found = FoodMatcher.mine(listOf("scrambled eggs", "eggs, scrambled"), foods, emptyList())
        assertEquals(listOf("food:2"), found.map { it.key })
        assertFalse(found.single().exact)
        // Chinese by pairs of characters: 燕麦 offers 燕麦粥.
        assertEquals(listOf("food:1"), FoodMatcher.mine(listOf("燕麦"), foods, emptyList()).map { it.key })
        assertTrue(FoodMatcher.mine(listOf("beef stew", "stew, beef"), foods, emptyList()).isEmpty())
        // One shared word of two each is a different food.
        assertTrue(FoodMatcher.mine(listOf("lunch bowl"), foods, emptyList()).isEmpty())
    }

    @Test fun theEnglishNameFindsEnglishFoods() {
        // The AI's own name is Chinese; its English name matches a food saved in English.
        val found = FoodMatcher.mine(listOf("米饭", "rice, white, cooked"), foods, emptyList())
        assertEquals(listOf("food:5"), found.map { it.key })
        assertFalse(found.single().exact)
        assertTrue(FoodMatcher.mine(listOf("米饭", "rice"), foods, emptyList()).single().exact)
    }

    @Test fun mealsAreMatchedToo() {
        val found = FoodMatcher.mine(listOf("lunch bowl"), foods, listOf(bowl))
        assertEquals(listOf("meal:9"), found.map { it.key })
        assertEquals(found.single(), FoodMatcher.autoPick(found))
    }

    @Test fun onlyASingleExactMatchIsPickedForThePerson() {
        val twin = MealWithItems(MealEntity(id = 10, name = "Eggs"), emptyList())
        val both = FoodMatcher.mine(listOf("eggs"), foods, listOf(twin))
        assertEquals(2, both.size)
        assertNull(FoodMatcher.autoPick(both))
        assertNull(FoodMatcher.autoPick(FoodMatcher.mine(listOf("scrambled eggs"), foods, emptyList())))
    }

    @Test fun pickingKeepsTheWeightAndGoingBackKeepsItToo() {
        val ai = EstimatedItem("燕麦粥", 250.0, Nutrients(kcal = 300.0, protein = 10.0), confidence = "medium", searchName = "oatmeal")
        val picked = ai.using(FoodMatch.Mine(oatmeal, exact = true))
        assertEquals(250.0, picked.grams)
        assertEquals(200.0, picked.nutrients.kcal, 0.001)
        assertEquals(ai, picked.pick?.ai)
        assertEquals("medium", picked.confidence)

        // Back to the AI at a new weight: its values scaled to it.
        val back = picked.copy(grams = 300.0).using(null)
        assertNull(back.pick)
        assertEquals(300.0, back.grams)
        assertEquals(360.0, back.nutrients.kcal, 0.001)

        // Another food after the first: the AI item stays the one to go back to.
        assertEquals(ai, picked.using(FoodMatch.Mine(eggs)).pick?.ai)
    }

    @Test fun aServingFoodDoesNotLoseTheWeight() {
        val ai = EstimatedItem("protein bar", 60.0, Nutrients(kcal = 220.0))
        val serving = ai.using(FoodMatch.Mine(bar))
        assertNull(serving.grams)
        assertEquals(60.0, serving.matchGrams)
        // Swapping to a food by weight uses the AI's 60 g, and undoing gives the AI's item back.
        assertEquals(60.0, serving.using(FoodMatch.Mine(rice)).grams)
        assertEquals(ai, serving.using(null))
    }

    @Test fun undoingDoesNotInventAWeight() {
        val ai = EstimatedItem("soup", null, Nutrients(kcal = 450.0))
        val picked = ai.using(FoodMatch.Mine(rice))
        assertEquals(100.0, picked.grams)
        assertEquals(ai, picked.using(null))
    }

    @Test fun howItIsMadeIsNotWhatItIs() {
        val milk = FoodEntity(id = 20, name = "Low fat milk", nutrients = Nutrients(kcal = 42.0))
        val friedRice = FoodEntity(id = 21, name = "Fried rice", nutrients = Nutrients(kcal = 160.0))
        assertTrue(FoodMatcher.mine(listOf("low fat yogurt"), listOf(milk), emptyList()).isEmpty())
        assertTrue(FoodMatcher.mine(listOf("iced coffee with milk"), listOf(FoodEntity(name = "Iced tea with milk", nutrients = Nutrients())), emptyList()).isEmpty())
        val offered = FoodMatcher.mine(listOf("rice"), listOf(friedRice), emptyList()).single()
        assertFalse(offered.exact)
        // Other scripts are words too.
        assertEquals(setOf("김치", "찌개"), FoodMatcher.tokens("김치 찌개"))
    }

    @Test fun portions() {
        // A meal by weight: 500 g makes 2 servings, so 125 g is half a serving.
        val half = FoodMatch.Meal(bowl).portion(125.0)
        assertEquals(180.0, half.nutrients.kcal, 0.001)
        assertEquals("0.5 servings", half.label)
        assertEquals(360.0, FoodMatch.Meal(bowl).portion(null).nutrients.kcal, 0.001)
        // A food with servings only: one serving, weight unknown.
        val one = FoodMatch.Mine(bar).portion(80.0)
        assertEquals(210.0, one.nutrients.kcal, 0.001)
        assertNull(one.grams)
        // Per 100 g without a weight: 100 g.
        assertEquals(80.0, FoodMatch.Mine(oatmeal).portion(null).nutrients.kcal, 0.001)
    }

    @Test fun pickedItemsAreLoggedAsTheirFoodOrMeal() {
        val ai = EstimatedItem("chicken rice", 250.0, Nutrients(kcal = 400.0))
        val meal = ai.using(FoodMatch.Meal(bowl))
        val mealEntry = meal.pick!!.newEntry(meal, null, "p.jpg")
        assertEquals(EntrySource.MEAL, mealEntry.source)
        assertEquals(9L, mealEntry.refId)
        assertEquals("1 serving", mealEntry.amountLabel)
        assertEquals("p.jpg", mealEntry.photoPath)

        val food = ai.using(FoodMatch.Mine(rice))
        val foodEntry = food.pick!!.newEntry(food, null, null)
        assertEquals(EntrySource.FOOD, foodEntry.source)
        assertEquals(5L, foodEntry.refId)
        assertEquals(325.0, foodEntry.nutrients.kcal, 0.001)

        // A database food is linked to its saved copy.
        val hit = FoodHit(FoodSource.USDA, "123", "Rice, white, cooked", "", Nutrients(kcal = 130.0))
        val fromDb = ai.using(FoodMatch.Database(hit))
        val stored = hit.toEntity().copy(id = 42)
        assertEquals(42L, fromDb.pick!!.newEntry(fromDb, stored, null).refId)
        assertEquals("USDA", FoodMatch.Database(hit).sourceLabel)
    }
}
