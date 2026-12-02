package org.universalcgm.core.model

import java.time.Duration
import java.time.Instant

/**
 * «Моя еда» when there are many dishes (owner request 2026-12-02: «сделай удобно если моей
 * еды много»): the usual ones first, and a name search.
 */
object DishOrder {
    const val WINDOW_DAYS = 30L
    /** Up to this many dishes are shown as they are; more get a search and the top few. */
    const val SHOWN = 6

    /** Most eaten in the last [WINDOW_DAYS] first, then the most recently eaten, then by name. */
    fun <T> sort(items: List<T>, food: (T) -> MyFood, meals: List<CarbMeal>, now: Instant): List<T> {
        val since = now.minus(Duration.ofDays(WINDOW_DAYS))
        val stats = items.associateWith { item ->
            val eaten = meals.filter { food(item).matches(it) && it.eatenAt <= now }
            eaten.count { it.eatenAt >= since } to (eaten.maxOfOrNull { it.eatenAt } ?: Instant.MIN)
        }
        return items.sortedWith(
            compareByDescending<T> { stats.getValue(it).first }
                .thenByDescending { stats.getValue(it).second }
                .thenBy { food(it).name.lowercase() },
        )
    }

    /** Every word of [query] is somewhere in the name; case and ё/е don't matter. */
    fun matches(food: MyFood, query: String): Boolean {
        val name = normalize(food.name)
        return normalize(query).split(' ').filter { it.isNotEmpty() }.all { it in name }
    }

    private fun normalize(s: String) = s.lowercase().replace('ё', 'е').trim()
}
