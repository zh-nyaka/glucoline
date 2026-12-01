package org.universalcgm.features.health

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.universalcgm.core.database.CarbMealRepository
import org.universalcgm.core.database.InsulinDoseRepository
import org.universalcgm.core.model.BolusStrategy
import org.universalcgm.core.model.CarbMeal
import org.universalcgm.core.model.InsulinCatalog
import org.universalcgm.core.model.InsulinDose
import org.universalcgm.core.model.MyFood
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MealPlanRunnerTest {
    private val t0 = Instant.parse("2026-12-01T12:00:00Z")
    private val doses = mutableListOf<InsulinDose>()
    private val meals = mutableListOf<CarbMeal>()
    private val scheduled = mutableMapOf<Int, Instant>()

    private val doseRepo = object : InsulinDoseRepository {
        override fun observeAll(): Flow<List<InsulinDose>> = flowOf(doses)
        override suspend fun save(dose: InsulinDose) { doses += dose }
        override suspend fun delete(id: UUID) = false
        override suspend fun deleteAll() = doses.clear()
    }
    private val mealRepo = object : CarbMealRepository {
        override fun observeAll(): Flow<List<CarbMeal>> = flowOf(meals)
        override suspend fun save(meal: CarbMeal) { meals += meal }
        override suspend fun delete(id: UUID) = false
        override suspend fun deleteAll() = meals.clear()
    }
    private val reminders = object : PlanReminders {
        override fun schedule(id: Int, at: Instant, title: String, text: String) { scheduled[id] = at }
        override fun cancel(id: Int) { scheduled.remove(id) }
        override fun cancelAll() = scheduled.clear()
    }

    private val strategy = BolusStrategy.Plan(
        shots = listOf(BolusStrategy.Shot(0, 3.0), BolusStrategy.Shot(110, 2.0)),
        mealOffsetMinutes = 20,
        curve = emptyList(),
        score = BolusStrategy.Score(0.0, 100.0, 160.0, 100, 10.0, 10.0),
    )

    private fun runner(at: Instant = t0) =
        MealPlanRunner(null, reminders, doseRepo, mealRepo, CoroutineScope(Dispatchers.Unconfined), Clock.fixed(at, ZoneOffset.UTC))

    @Test
    fun `start records the first shot and the meal, reminds about the rest`() {
        val r = runner()
        r.start(MyFood(name = "Овсянка", carbsGrams = 50.0), strategy, InsulinCatalog.byId("fiasp")!!, english = false)
        assertEquals(listOf(3.0), doses.map { it.units })
        assertEquals("fiasp", doses.single().profileId)
        assertEquals(t0.plusSeconds(20 * 60), meals.single().eatenAt)
        assertEquals("Овсянка", meals.single().foodName)
        assertEquals(
            mapOf(MealPlanRunner.MEAL_ID to t0.plusSeconds(20 * 60), MealPlanRunner.STEP_ID + 1 to t0.plusSeconds(110 * 60)),
            scheduled,
        )
        assertEquals(1, r.plan.value!!.nextIndex)
    }

    @Test
    fun `the re-counted second shot is what gets recorded`() {
        val r = runner()
        r.start(MyFood(name = "Овсянка", carbsGrams = 50.0), strategy, InsulinCatalog.byId("aspart")!!, english = false)
        r.give(1, 1.5)
        assertEquals(listOf(3.0, 1.5), doses.map { it.units })
        assertTrue(MealPlanRunner.STEP_ID + 1 !in scheduled)
        // Still before the meal time: the plan stays until its meal reminder has fired.
        assertEquals(1.5, r.plan.value!!.steps[1].givenUnits)
    }

    @Test
    fun `cancel drops the plan and every reminder`() {
        val r = runner()
        r.start(MyFood(name = "Плов", carbsGrams = 70.0), strategy, InsulinCatalog.byId("aspart")!!, english = true)
        r.cancel()
        assertNull(r.plan.value)
        assertTrue(scheduled.isEmpty())
    }
}
