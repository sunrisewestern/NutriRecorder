package com.nutrirecorder.app.ai

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WeeklyPromptTest {
    @Test fun dailyPromptCarriesTheWeekOnlyWhenGiven() {
        val with = NutritionAi.dailyPrompt("Thu", "2090 kcal", "", "", "me", "", "Counted days so far: 360 kcal under.")
        assertTrue(with.contains("## This week (weekly budget)"))
        assertTrue(with.contains("360 kcal under"))
        assertTrue(with.contains("don't add it again"))
        assertFalse(NutritionAi.dailyPrompt("Thu", "2000 kcal", "", "", "me", "").contains("weekly budget"))
    }

    @Test fun profilePromptsCarryRecentWeeksOnlyWhenGiven() {
        val history = "Week from Mon 2 Nov: 7 days, 14,300 of 14,000 kcal"
        assertTrue(NutritionAi.targetPrompt("me", "", "", "", history).contains("## My weekly budget and recent weeks"))
        assertTrue(NutritionAi.weekdayPrompt("me", "", "2000 kcal", "", history).contains(history))
        assertFalse(NutritionAi.targetPrompt("me", "", "", "").contains("weekly budget"))
        assertFalse(NutritionAi.weekdayPrompt("me", "", "2000 kcal", "").contains("weekly budget"))
    }
}
