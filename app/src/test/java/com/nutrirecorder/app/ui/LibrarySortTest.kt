package com.nutrirecorder.app.ui

import com.nutrirecorder.app.data.FoodEntity
import com.nutrirecorder.app.data.MealEntity
import com.nutrirecorder.app.data.MealWithItems
import com.nutrirecorder.app.data.Nutrients
import org.junit.Assert.assertEquals
import org.junit.Test

class LibrarySortTest {
    private fun food(id: Long, name: String, created: Long, updated: Long) =
        FoodEntity(id = id, name = name, nutrients = Nutrients(), createdAt = created, updatedAt = updated)

    // Database order (Recently used) is b, a, c, old.
    private val foods = listOf(
        food(2, "banana", created = 200, updated = 500),
        food(1, "Apple", created = 100, updated = 100),
        food(3, "cherry", created = 300, updated = 300),
        food(4, "Date", created = 50, updated = 0), // saved before edit times were kept
    )

    private fun names(sort: LibrarySort) = foods.sortedFoods(sort).map { it.name }

    @Test fun recentKeepsTheDatabaseOrder() {
        assertEquals(listOf("banana", "Apple", "cherry", "Date"), names(LibrarySort()))
    }

    @Test fun nameIgnoresCaseAndReverses() {
        assertEquals(listOf("Apple", "banana", "cherry", "Date"), names(LibrarySort(LibrarySortKey.NAME)))
        assertEquals(listOf("Date", "cherry", "banana", "Apple"), names(LibrarySort(LibrarySortKey.NAME).pick(LibrarySortKey.NAME)))
    }

    @Test fun nameComesBeforeBrand() {
        val list = listOf(
            FoodEntity(id = 1, name = "Milk chocolate", nutrients = Nutrients()),
            FoodEntity(id = 2, name = "Milk", brand = "Whole Foods", nutrients = Nutrients()),
            FoodEntity(id = 3, name = "Milk", brand = "Asda", nutrients = Nutrients()),
        )
        assertEquals(listOf(3L, 2L, 1L), list.sortedFoods(LibrarySort(LibrarySortKey.NAME)).map { it.id })
    }

    @Test fun createdAndEditedStartWithTheNewest() {
        assertEquals(listOf("cherry", "banana", "Apple", "Date"), names(LibrarySort(LibrarySortKey.CREATED)))
        // Date has no edit time: its creation time stands in.
        assertEquals(listOf("banana", "cherry", "Apple", "Date"), names(LibrarySort(LibrarySortKey.UPDATED)))
        assertEquals(listOf("Date", "Apple", "cherry", "banana"), names(LibrarySort(LibrarySortKey.UPDATED, descending = false)))
    }

    @Test fun mealsSortTheSameWay() {
        val meals = listOf(
            MealWithItems(MealEntity(id = 1, name = "Lunch box", createdAt = 10, updatedAt = 90), emptyList()),
            MealWithItems(MealEntity(id = 2, name = "breakfast bowl", createdAt = 20, updatedAt = 30), emptyList()),
        )
        assertEquals(listOf("breakfast bowl", "Lunch box"), meals.sortedMeals(LibrarySort(LibrarySortKey.NAME)).map { it.meal.name })
        assertEquals(listOf("Lunch box", "breakfast bowl"), meals.sortedMeals(LibrarySort(LibrarySortKey.UPDATED)).map { it.meal.name })
    }

    @Test fun pickingAndStoring() {
        val s = LibrarySort().pick(LibrarySortKey.CREATED)
        assertEquals(LibrarySort(LibrarySortKey.CREATED, descending = true), s)
        assertEquals(LibrarySort(LibrarySortKey.CREATED, descending = false), s.pick(LibrarySortKey.CREATED))
        assertEquals(LibrarySort(), LibrarySort().pick(LibrarySortKey.RECENT))
        assertEquals(s, LibrarySort.decode(s.encode()))
        assertEquals(LibrarySort(), LibrarySort.decode("nonsense"))
        assertEquals(LibrarySort(), LibrarySort.decode(null))
    }
}
