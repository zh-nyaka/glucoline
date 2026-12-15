package org.universalcgm.features.health

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.universalcgm.core.database.ActivePlanStore
import org.universalcgm.core.database.CarbMealRepository
import org.universalcgm.core.database.InsulinDoseRepository
import org.universalcgm.core.model.ActivePlan
import org.universalcgm.core.model.BolusStrategy
import org.universalcgm.core.model.CarbMeal
import org.universalcgm.core.model.InsulinDose
import org.universalcgm.core.model.InsulinProfile
import org.universalcgm.core.model.MyFood
import org.universalcgm.core.model.formatAmount
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** Notifications at a plan's later moments (owner request 2026-12-01); the app implements it. */
interface PlanReminders {
    fun schedule(id: Int, at: Instant, title: String, text: String)
    fun cancel(id: Int)
    fun cancelAll()
}

/**
 * Carries out a dish's strategy (owner request 2026-12-01: «укол сейчас, потом ещё укол
 * через n минут»). [start] records the first shot and the meal at its planned time and
 * schedules a reminder for the meal and for every later shot; [give] records a later shot
 * with the units actually given (re-counted on the fresh forecast by the screen).
 */
class MealPlanRunner(
    private val store: ActivePlanStore?,
    private val reminders: PlanReminders?,
    private val doseRepo: InsulinDoseRepository?,
    private val mealRepo: CarbMealRepository?,
    private val scope: CoroutineScope,
    private val clock: Clock,
    /** The forecast & advice log (owner request 2026-12-02); null = not logged. */
    private val adviceLog: org.universalcgm.core.database.AdviceLogStore? = null,
) {
    private val _plan = MutableStateFlow(store?.load()?.takeUnless { it.finished(clock.instant()) })
    val plan: StateFlow<ActivePlan?> = _plan.asStateFlow()

    /** Shots due within this window of «now» count as given on start. */
    private val NOW_WINDOW: Duration = Duration.ofMinutes(1)

    fun start(food: MyFood, strategy: BolusStrategy.Plan, insulin: InsulinProfile, english: Boolean) =
        start(food.name, strategy, insulin, english, eatAt = null) { at -> listOf(food.toMeal(at)) }

    /**
     * A plan for any meal — a dish, or the calculator's meal of several parts (owner request
     * 2026-12-01). [meals] makes the meal records for the planned meal time.
     *
     * [eatAt] (owner request 2026-12-15: «записать и еду и инсулин с нужным интервалом»):
     * when set, the whole plan anchors on it — the meal lands at [eatAt], the first shot
     * back by the wait, later shots at their offsets from the first. Null = anchored on
     * "now" (the pre-existing behaviour).
     */
    fun start(
        title: String,
        strategy: BolusStrategy.Plan,
        insulin: InsulinProfile,
        english: Boolean,
        eatAt: Instant? = null,
        meals: (Instant) -> List<CarbMeal>,
    ) {
        val now = clock.instant()
        // The plan's anchor: either now or shifted so the MEAL lands at eatAt.
        val base = eatAt?.let { it.minusSeconds(strategy.mealOffsetMinutes * 60L) } ?: now
        reminders?.cancelAll()
        val records = meals(base.plusSeconds(strategy.mealOffsetMinutes * 60L))
        var plan = ActivePlan.from(title, records.sumOf { it.carbsGrams }, insulin.id, strategy, base)
        plan.steps.forEachIndexed { i, s ->
            // A shot whose time already arrived (or is in the past — eatAt in the past):
            // recorded immediately with its planned units.
            if (s.at <= now.plus(NOW_WINDOW)) {
                plan = plan.withStep(i, s.copy(givenUnits = s.plannedUnits))
                // The RECORD time: the shot's own planned time, not "now" — so a past
                // eatAt writes the dose at when it should have been given.
                record(insulin.id, s.at, s.plannedUnits)
            }
        }
        scope.launch { records.forEach { mealRepo?.save(it) } }
        // The plan's own forecast — with its shots and the meal — checked later against the CGM.
        strategy.curve.firstOrNull()?.let { start ->
            val entry = org.universalcgm.core.model.AdviceLogEntry(
                at = now,
                source = org.universalcgm.core.model.AdviceLogEntry.Source.MEAL_PLAN,
                glucoseMgDl = start.mgDl,
                predicted = org.universalcgm.core.model.AdviceLog.pick(strategy.curve),
                advice = title,
                units = strategy.totalUnits,
                shots = strategy.shots.map { it.offsetMinutes to it.units },
                mealOffsetMinutes = strategy.mealOffsetMinutes,
                carbsGrams = records.sumOf { it.carbsGrams },
            )
            scope.launch { adviceLog?.append(entry) }
        }
        reminders?.let { scheduleAll(plan, it, english, now) }
        update(plan)
    }

    fun give(index: Int, units: Double) {
        val plan = _plan.value ?: return
        val step = plan.steps.getOrNull(index)?.takeIf { it.pending } ?: return
        if (units > 0) record(plan.insulinId, clock.instant(), units)
        reminders?.cancel(STEP_ID + index)
        update(plan.withStep(index, step.copy(givenUnits = units, skipped = units <= 0)))
    }

    fun skip(index: Int) = give(index, 0.0)

    fun cancel() {
        reminders?.cancelAll()
        update(null)
    }

    /** Drops a plan that ran out (all steps done, or hours past the last one). */
    fun refresh() {
        _plan.value?.takeIf { it.finished(clock.instant()) }?.let { cancel() }
    }

    private fun update(plan: ActivePlan?) {
        val live = plan?.takeUnless { it.finished(clock.instant()) }
        if (plan != null && live == null) reminders?.cancelAll()
        _plan.value = live
        store?.save(live)
    }

    private fun record(insulinId: String, at: Instant, units: Double) {
        scope.launch { doseRepo?.save(InsulinDose(UUID.randomUUID(), at, insulinId, units)) }
    }

    companion object {
        const val MEAL_ID = 1
        const val STEP_ID = 10

        /**
         * Reminders for everything still ahead in [plan]: the meal and each pending shot.
         * Also called on app start — AlarmManager forgets its alarms on a reboot.
         */
        fun scheduleAll(plan: ActivePlan, reminders: PlanReminders, english: Boolean, now: Instant) {
            if (plan.mealAt > now) {
                reminders.schedule(
                    MEAL_ID, plan.mealAt,
                    if (english) "Time to eat" else "Пора есть",
                    if (english) "«${plan.foodName}» — the bolus has had its head start." else "«${plan.foodName}» — укол уже начал работать.",
                )
            }
            plan.steps.forEachIndexed { i, s ->
                if (s.pending && s.at > now) {
                    reminders.schedule(
                        STEP_ID + i, s.at,
                        if (english) "Next shot: ≈${formatAmount(s.plannedUnits)} U" else "Ещё укол: ≈${formatAmount(s.plannedUnits)} ЕД",
                        if (english) "«${plan.foodName}». Open the calculator — the dose is re-counted on your current glucose."
                        else "«${plan.foodName}». Открой калькулятор — доза пересчитается по текущей глюкозе.",
                    )
                }
            }
        }
    }
}
