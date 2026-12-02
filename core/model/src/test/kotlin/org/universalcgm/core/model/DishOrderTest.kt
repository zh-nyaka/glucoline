package org.universalcgm.core.model

import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DishOrderTest {
    private val now = Instant.parse("2026-12-02T10:00:00Z")
    private fun food(name: String) = MyFood(name = name, carbsGrams = 30.0)
    private fun ate(f: MyFood, daysAgo: Long) = f.toMeal(now.minus(Duration.ofDays(daysAgo)))

    @Test
    fun `the usual dishes come first`() {
        val oat = food("Овсянка")
        val buckwheat = food("Гречка")
        val apple = food("Яблоко")
        val meals = listOf(ate(oat, 1), ate(buckwheat, 2), ate(buckwheat, 3), ate(apple, 40), ate(apple, 41), ate(apple, 42))
        // Buckwheat twice this month; oat once; apple often, but over a month ago.
        assertEquals(listOf(buckwheat, oat, apple), DishOrder.sort(listOf(apple, oat, buckwheat), { it }, meals, now))
    }

    @Test
    fun `never eaten — by name`() {
        val b = food("борщ")
        val a = food("Аладьи")
        assertEquals(listOf(a, b), DishOrder.sort(listOf(b, a), { it }, emptyList(), now))
    }

    @Test
    fun `search by words, any case, ё as е`() {
        val f = food("Творог с мёдом")
        assertTrue(DishOrder.matches(f, "медом"))
        assertTrue(DishOrder.matches(f, "ТВОР мёд"))
        assertTrue(DishOrder.matches(f, " "))
        assertFalse(DishOrder.matches(f, "творог сыр"))
    }
}
