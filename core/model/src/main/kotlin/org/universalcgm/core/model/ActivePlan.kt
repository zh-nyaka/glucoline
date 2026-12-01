package org.universalcgm.core.model

import java.time.Duration
import java.time.Instant

/**
 * A meal strategy being carried out (owner request 2026-12-01: «на любимую еду строил
 * стратегию — укол сейчас, потом ещё укол через n минут»). Started from a dish card: the
 * first shot and the meal are recorded right away, the later shots wait for their time —
 * a reminder fires, and the dose is re-counted on the fresh forecast before it is given.
 */
data class ActivePlan(
    val foodName: String,
    val startedAt: Instant,
    /** When to eat (the strategy's wait after the first shot). */
    val mealAt: Instant,
    val carbsGrams: Double,
    /** The insulin the plan is given with ([InsulinProfile.id]). */
    val insulinId: String,
    val steps: List<Step>,
) {
    data class Step(
        val at: Instant,
        /** The planned units; the given ones may differ after the re-count. */
        val plannedUnits: Double,
        /** Units actually given; null = not yet (or skipped when [skipped]). */
        val givenUnits: Double? = null,
        val skipped: Boolean = false,
    ) {
        val pending: Boolean get() = givenUnits == null && !skipped
    }

    /** Index of the first step still to do, or null. */
    val nextIndex: Int? get() = steps.indexOfFirst { it.pending }.takeIf { it >= 0 }

    /**
     * Over: every step done or skipped and the meal time reached (its reminder still has to
     * fire), or the last moment is [STALE_AFTER] in the past.
     */
    fun finished(now: Instant): Boolean =
        (nextIndex == null && now >= mealAt) || now > maxOf(steps.last().at, mealAt).plus(STALE_AFTER)

    fun withStep(index: Int, step: Step): ActivePlan = copy(steps = steps.toMutableList().also { it[index] = step })

    /** One line per field, then one per step — kept in plain prefs, read back by [decode]. */
    fun encode(): String = buildList {
        add(FORMAT)
        add(foodName.replace('\n', ' '))
        add(startedAt.toEpochMilli().toString())
        add(mealAt.toEpochMilli().toString())
        add(carbsGrams.toString())
        add(insulinId)
        steps.forEach { add("${it.at.toEpochMilli()}|${it.plannedUnits}|${it.givenUnits ?: ""}|${it.skipped}") }
    }.joinToString("\n")

    companion object {
        val STALE_AFTER: Duration = Duration.ofHours(3)
        private const val FORMAT = "plan1"

        /** Null for anything that isn't a plan this version wrote. */
        fun decode(text: String?): ActivePlan? = runCatching {
            val lines = text?.split('\n') ?: return null
            if (lines.size < 6 || lines[0] != FORMAT) return null
            ActivePlan(
                foodName = lines[1],
                startedAt = Instant.ofEpochMilli(lines[2].toLong()),
                mealAt = Instant.ofEpochMilli(lines[3].toLong()),
                carbsGrams = lines[4].toDouble(),
                insulinId = lines[5],
                steps = lines.drop(6).filter { it.isNotBlank() }.map { l ->
                    val f = l.split('|')
                    Step(Instant.ofEpochMilli(f[0].toLong()), f[1].toDouble(), f[2].toDoubleOrNull(), f[3].toBoolean())
                },
            ).takeIf { it.steps.isNotEmpty() }
        }.getOrNull()

        /** The plan for a strategy starting [now]: shot offsets and the meal wait from [plan]. */
        fun from(
            foodName: String,
            carbsGrams: Double,
            insulinId: String,
            plan: BolusStrategy.Plan,
            now: Instant,
        ): ActivePlan = ActivePlan(
            foodName = foodName,
            startedAt = now,
            mealAt = now.plusSeconds(plan.mealOffsetMinutes * 60L),
            carbsGrams = carbsGrams,
            insulinId = insulinId,
            steps = plan.shots.filter { it.units > 0 }.sortedBy { it.offsetMinutes }
                .map { Step(now.plusSeconds(it.offsetMinutes * 60L), it.units) },
        )
    }
}
