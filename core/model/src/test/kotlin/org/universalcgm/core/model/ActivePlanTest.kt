package org.universalcgm.core.model

import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ActivePlanTest {
    private val now = Instant.parse("2026-12-01T12:00:00Z")
    private val strategy = BolusStrategy.Plan(
        shots = listOf(BolusStrategy.Shot(90, 2.0), BolusStrategy.Shot(0, 3.0)),
        mealOffsetMinutes = 20,
        curve = emptyList(),
        score = BolusStrategy.Score(0.0, 100.0, 160.0, 100, 10.0, 10.0),
    )

    @Test
    fun `steps follow the strategy and the next one moves on`() {
        val plan = ActivePlan.from("Овсянка", 50.0, "aspart", strategy, now)
        assertEquals(now.plusSeconds(20 * 60), plan.mealAt)
        assertEquals(listOf(3.0, 2.0), plan.steps.map { it.plannedUnits })
        assertEquals(0, plan.nextIndex)
        val after = plan.withStep(0, plan.steps[0].copy(givenUnits = 3.0))
        assertEquals(1, after.nextIndex)
        assertTrue(!after.finished(now))
        assertTrue(after.finished(now.plus(Duration.ofHours(5))))
        val done = after.withStep(1, after.steps[1].copy(skipped = true))
        // All shots done, but the meal reminder (20 min) is still ahead.
        assertTrue(!done.finished(now))
        assertTrue(done.finished(now.plus(Duration.ofMinutes(30))))
    }

    @Test
    fun `survives being stored`() {
        val plan = ActivePlan.from("Плов | домашний", 70.0, "fiasp", strategy, now)
            .let { it.withStep(0, it.steps[0].copy(givenUnits = 2.5)) }
        assertEquals(plan, ActivePlan.decode(plan.encode()))
        assertNull(ActivePlan.decode("garbage"))
        assertNull(ActivePlan.decode(null))
    }
}
