package com.nutrirecorder.app.ui

import com.nutrirecorder.app.data.FoodEntity
import com.nutrirecorder.app.data.MealWithItems

/** How My foods and My meals are ordered. */
enum class LibrarySortKey(val label: String, val defaultDescending: Boolean) {
    /** Favourites first, then most recently logged (the database order). */
    RECENT("Recently used", true),
    NAME("Name", false),
    CREATED("Date created", true),
    UPDATED("Date edited", true),
}

data class LibrarySort(val key: LibrarySortKey = LibrarySortKey.RECENT, val descending: Boolean = key.defaultDescending) {
    /** Picking the current key again reverses it (except Recently used, which has one direction). */
    fun pick(k: LibrarySortKey): LibrarySort = when {
        k != key -> LibrarySort(k)
        k == LibrarySortKey.RECENT -> this
        else -> copy(descending = !descending)
    }

    val directionLabel: String
        get() = when (key) {
            LibrarySortKey.RECENT -> ""
            LibrarySortKey.NAME -> if (descending) "Z–A" else "A–Z"
            else -> if (descending) "newest first" else "oldest first"
        }

    val label: String get() = listOf(key.label, directionLabel).filter { it.isNotBlank() }.joinToString(", ")

    /** Fits beside the filter box. */
    val shortLabel: String
        get() = when (key) {
            LibrarySortKey.RECENT -> "Recent"
            LibrarySortKey.NAME -> directionLabel
            LibrarySortKey.CREATED -> if (descending) "Created ↓" else "Created ↑"
            LibrarySortKey.UPDATED -> if (descending) "Edited ↓" else "Edited ↑"
        }

    fun encode(): String = "${key.name}:${if (descending) "desc" else "asc"}"

    companion object {
        fun decode(s: String?): LibrarySort {
            val parts = s?.split(':') ?: return LibrarySort()
            val key = LibrarySortKey.entries.firstOrNull { it.name == parts.getOrNull(0) } ?: return LibrarySort()
            return LibrarySort(key, parts.getOrNull(1)?.let { it == "desc" } ?: key.defaultDescending)
        }
    }
}

/** Foods saved before edit times were kept have updatedAt 0: their creation time stands in. */
private fun editedAt(updatedAt: Long, createdAt: Long) = if (updatedAt > 0) updatedAt else createdAt

private fun <T> List<T>.sortLibrary(
    sort: LibrarySort, name: (T) -> String, created: (T) -> Long, edited: (T) -> Long, id: (T) -> Long, brand: (T) -> String = { "" },
): List<T> {
    val byId = compareBy(id)
    val cmp: Comparator<T> = when (sort.key) {
        LibrarySortKey.RECENT -> return this
        LibrarySortKey.NAME -> compareBy(String.CASE_INSENSITIVE_ORDER, name).then(compareBy(String.CASE_INSENSITIVE_ORDER, brand)).then(byId)
        LibrarySortKey.CREATED -> compareBy(created).then(byId)
        LibrarySortKey.UPDATED -> compareBy(edited).then(byId)
    }
    return sortedWith(if (sort.descending) cmp.reversed() else cmp)
}

fun List<FoodEntity>.sortedFoods(sort: LibrarySort): List<FoodEntity> =
    sortLibrary(sort, { it.name.trim() }, { it.createdAt }, { editedAt(it.updatedAt, it.createdAt) }, { it.id }, { it.brand.trim() })

fun List<MealWithItems>.sortedMeals(sort: LibrarySort): List<MealWithItems> =
    sortLibrary(sort, { it.meal.name.trim() }, { it.meal.createdAt }, { editedAt(it.meal.updatedAt, it.meal.createdAt) }, { it.meal.id })
