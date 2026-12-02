package org.universalcgm.core.model

import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class BasalDriftTest {
    private val zone = ZoneOffset.UTC
    private val day0 = Instant.parse("2026-11-20T00:00:00Z")
    private val now = day0.plus(Duration.ofDays(7))

    private fun cgm(at: Instant, mgDl: Double) = Measurement(
        id = UUID.randomUUID(), measuredAt = at, measuredAtOffset = null, receivedAt = at, valueMgDl = mgDl,
        sourceType = MeasurementSource.CGM, sourceDriverId = "test", sessionRef = null,
        qualityStatus = QualityStatus.UNVERIFIED, trend = null, note = null,
    )

    /** CGM every 5 min over the 7 days; [mgDl] gets the local hour + minute of the day. */
    private fun series(mgDl: (hour: Int, minute: Int) -> Double): List<Measurement> {
        val out = mutableListOf<Measurement>()
        var t = day0
        while (t <= now) {
            val z = t.atZone(zone)
            out += cgm(t, mgDl(z.hour, z.minute))
            t = t.plusSeconds(300)
        }
        return out
    }

    /** 20 U of Lantus at 21:00 every day. */
    private fun basal(units: (day: Int) -> Double = { 20.0 }) = (0 until 7).map {
        InsulinDose(UUID.randomUUID(), day0.plus(Duration.ofDays(it.toLong())).plus(Duration.ofHours(21)), "lantus", units(it))
    }

    /** Breakfast, lunch and dinner with their boluses — the daytime is never quiet. */
    private val mealsAndBoluses: Pair<List<CarbMeal>, List<InsulinDose>> = (0 until 7).flatMap { d ->
        listOf(8, 13, 18).map { h -> day0.plus(Duration.ofDays(d.toLong())).plus(Duration.ofHours(h.toLong())) }
    }.let { times ->
        times.map { CarbMeal(UUID.randomUUID(), it, 50.0, CarbKind.MEDIUM) } to
            times.map { InsulinDose(UUID.randomUUID(), it.minusSeconds(900), "aspart", 5.0) }
    }

    private fun analyze(
        cgm: List<Measurement>,
        meals: List<CarbMeal> = mealsAndBoluses.first,
        doses: List<InsulinDose> = mealsAndBoluses.second + basal(),
        workouts: List<Workout> = emptyList(),
    ) = BasalDrift.analyze(cgm, meals, doses, workouts, zone = zone, now = now)

    private fun BasalDrift.Result.night() = blocks.first { it.segment.startHour == 0 }

    private val BasalDrift.Result.suggestion get() = BasalDrift.suggest(this, basal(), isfMgDl = 50.0, now = now)

    @Test
    fun `a steady night rise means too little basal`() {
        // +8 mg/dL per hour from midnight, flat otherwise.
        val r = analyze(series { h, m -> if (h < 6) 100.0 + 8.0 * (h + m / 60.0) else 100.0 })
        val night = r.night()
        assertEquals(BasalDrift.Verdict.TOO_WEAK, night.verdict)
        assertEquals(8.0, night.medianSlopeMgDlPerHour!!, 0.5)
        assertTrue(night.days >= BasalDrift.MIN_DAYS)
        // 8/50 × 24 = 3.8 U, capped at 10 % of 20 U.
        val s = assertIs<BasalDrift.Suggestion.Change>(r.suggestion)
        assertEquals(2.0, s.deltaUnits)
        assertEquals(20.0, s.currentDailyUnits)
    }

    @Test
    fun `flat quiet stretches mean the basal is right`() {
        val r = analyze(series { _, _ -> 110.0 })
        assertEquals(BasalDrift.Verdict.OK, r.night().verdict)
        assertIs<BasalDrift.Suggestion.Fine>(r.suggestion)
    }

    @Test
    fun `falling at night and rising in the evening is the shape, not the amount`() {
        val r = analyze(
            series { h, m ->
                when {
                    h < 6 -> 160.0 - 8.0 * (h + m / 60.0)
                    h >= 18 -> 100.0 + 8.0 * (h - 18 + m / 60.0)
                    else -> 110.0
                }
            },
            // No dinner: the evening is quiet too.
            meals = mealsAndBoluses.first.filter { it.eatenAt.atZone(zone).hour != 18 },
            doses = mealsAndBoluses.second.filter { it.injectedAt.atZone(zone).hour != 17 } + basal(),
        )
        assertEquals(BasalDrift.Verdict.TOO_STRONG, r.night().verdict)
        assertEquals(BasalDrift.Verdict.TOO_WEAK, r.blocks.first { it.segment.startHour == 18 }.verdict)
        assertIs<BasalDrift.Suggestion.Uneven>(r.suggestion)
    }

    @Test
    fun `lows inside quiet nights mean too much basal`() {
        val r = analyze(series { h, m -> if (h in 2..3) 100.0 - 20.0 * (h - 2 + m / 60.0) else 100.0 })
        assertEquals(BasalDrift.Verdict.TOO_STRONG, r.night().verdict)
        assertTrue(r.night().lowDays >= BasalDrift.MIN_LOW_DAYS)
        val s = assertIs<BasalDrift.Suggestion.Change>(r.suggestion)
        assertTrue(s.deltaUnits < 0)
    }

    @Test
    fun `a night snack or a workout is not counted as basal`() {
        val rising = series { h, m -> if (h < 6) 100.0 + 8.0 * (h + m / 60.0) else 100.0 }
        val snacks = (0 until 7).map {
            CarbMeal(UUID.randomUUID(), day0.plus(Duration.ofDays(it.toLong())).plus(Duration.ofMinutes(30)), 15.0, CarbKind.SLOW)
        }
        assertEquals(BasalDrift.Verdict.NOT_ENOUGH_DATA, analyze(rising, meals = mealsAndBoluses.first + snacks).night().verdict)

        val workouts = (0 until 7).map { Workout(WorkoutType.CARDIO, day0.plus(Duration.ofDays(it.toLong())).minus(Duration.ofHours(1))) }
        assertEquals(BasalDrift.Verdict.NOT_ENOUGH_DATA, analyze(rising, workouts = workouts).night().verdict)
    }

    @Test
    fun `days before the last basal change are ignored`() {
        // 16 U for the first 4 days, then 20 U: only the days on 20 U (after settling) count.
        val r = analyze(
            series { _, _ -> 110.0 },
            doses = mealsAndBoluses.second + basal { if (it < 4) 16.0 else 20.0 },
        )
        assertEquals(day0.plus(Duration.ofDays(4 + BasalDrift.SETTLE_DAYS)), r.usedFrom)
        assertEquals(BasalDrift.Verdict.NOT_ENOUGH_DATA, r.night().verdict)
    }

    @Test
    fun `only settled blocks bend the other models`() {
        val r = analyze(series { h, m -> if (h < 6) 100.0 + 8.0 * (h + m / 60.0) else 100.0 })
        val rate = r.rate()
        assertEquals(8.0, rate.mgDlPerHourAt(Instant.parse("2026-11-30T03:00:00Z")), 0.5)
        // The daytime is never quiet: no verdict there, so no drift either.
        assertEquals(0.0, rate.mgDlPerHourAt(Instant.parse("2026-11-30T14:00:00Z")))
        // 02:00 → 04:00 at 8 mg/dL/h.
        assertEquals(16.0, rate.accumulated(Instant.parse("2026-11-30T02:00:00Z"), Instant.parse("2026-11-30T04:00:00Z")), 1.0)
    }

    @Test
    fun `the sensitivity estimate takes the basal drift out`() {
        // A 2 U correction at 01:00 that "dropped" 60 mg/dL while a weak basal lifted
        // glucose by 8 mg/dL/h: the insulin really did 60 + 32 = 92 mg/dL.
        val at = Instant.parse("2026-11-26T01:00:00Z")
        val dose = InsulinDose(UUID.randomUUID(), at, "aspart", 2.0)
        val glucose = listOf(cgm(at, 200.0), cgm(at.plus(Duration.ofHours(4)), 140.0))
        val rate = BasalDriftRate { 8.0 }
        val plain = InsulinSensitivityEstimator.estimate(listOf(dose), emptyList(), glucose, now)
        val fixed = InsulinSensitivityEstimator.estimate(listOf(dose), emptyList(), glucose, now, drift = rate)
        assertEquals(30.0 / ACTED_4H, plain.rawMedianIsfMgDl!!, 0.01)
        assertEquals(46.0 / ACTED_4H, fixed.rawMedianIsfMgDl!!, 0.01)
    }

    @Test
    fun `the prediction carries the basal drift`() {
        val coeffs = GlucoseCoefficients(carbRatio = 10.0, isfMgDl = 50.0)
        val flat = GlucosePredictor.predict(120.0, 0.0, emptyList(), emptyList(), coeffs, 120)
        val drifting = GlucosePredictor.predict(120.0, 0.0, emptyList(), emptyList(), coeffs, 120, BasalDriftRate { 8.0 }, now)
        assertEquals(120.0, flat.last().mgDl, 0.01)
        assertEquals(136.0, drifting.last().mgDl, 0.01)
    }

    @Test
    fun `an empty diary proves nothing`() {
        // The same rising nights, but nothing recorded: maybe snacks, maybe not.
        val r = analyze(series { h, m -> if (h < 6) 100.0 + 8.0 * (h + m / 60.0) else 100.0 }, meals = emptyList(), doses = emptyList())
        assertEquals(BasalDrift.Verdict.NOT_ENOUGH_DATA, r.night().verdict)
        assertTrue(r.unloggedPieces > 0)
        assertEquals(BasalDriftRate.NONE, r.rate())
    }

    @Test
    fun `impossible legacy values are not analysed`() {
        val ok = cgm(now, 100.0)
        val legacy = cgm(now, -9.0) // −0.5 mmol/L, stored before the driver rejected it
        assertTrue(ok.usableForAnalysis)
        assertTrue(!legacy.usableForAnalysis)
    }
}
