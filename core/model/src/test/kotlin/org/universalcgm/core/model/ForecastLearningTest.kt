package org.universalcgm.core.model

import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForecastLearningTest {
    private val t0 = Instant.parse("2026-11-20T00:00:00Z")
    private val days = 6L
    private val now = t0.plus(Duration.ofDays(days))
    private val aspart = InsulinCatalog.byId("aspart")!!
    private val nominal = GlucoseCoefficients(carbRatio = 10.0, isfMgDl = 40.0)

    /** A meal with its bolus every 6 h; [kind] alternates slow / medium. */
    private val meals = (0 until days * 4).map { i ->
        CarbMeal(UUID.randomUUID(), t0.plus(Duration.ofHours(6L * i + 3)), 40.0, if (i % 2 == 0L) CarbKind.SLOW else CarbKind.MEDIUM)
    }
    /**
     * The doses a body with [insulin] × the insulin effect and slow carbs × [slow] needs to
     * stay level (glucose must not run into the predictor's floor), and the CGM it shows.
     */
    private fun scenario(insulin: Double, slow: Double, insulinSpeed: Double = 1.0): Pair<List<Measurement>, List<InsulinDose>> {
        val doses = meals.map {
            val carbs = it.carbsGrams * if (it.kind == CarbKind.SLOW) slow else 1.0
            InsulinDose(UUID.randomUUID(), it.eatenAt, "aspart", carbs / nominal.carbRatio / insulin)
        }
        val truth = nominal.copy(isfMgDl = nominal.isfMgDl * insulin, carbRatio = nominal.carbRatio * insulin)
        val total = Duration.between(t0, now).toMinutes().toInt()
        val curve = GlucosePredictor.predict(
            140.0, 0.0,
            doses.map {
                InsulinEvent(Duration.between(t0, it.injectedAt).toMinutes().toDouble(), it.units, ForecastLearning.Factors(insulinSpeed = mapOf("aspart" to insulinSpeed)).profile(aspart))
            },
            meals.map {
                CarbEvent(Duration.between(t0, it.eatenAt).toMinutes().toDouble(), it.carbsGrams * if (it.kind == CarbKind.SLOW) slow else 1.0, CarbCurve.of(it.kind))
            },
            truth, total,
        )
        val cgm = curve.map {
            val at = t0.plusSeconds(it.minute * 60L)
            Measurement(UUID.randomUUID(), at, null, at, it.mgDl, MeasurementSource.CGM, "test", null, QualityStatus.UNVERIFIED, null, null)
        }
        return cgm to doses
    }

    private fun learn(insulin: Double, slow: Double, insulinSpeed: Double = 1.0) =
        scenario(insulin, slow, insulinSpeed).let { (cgm, doses) -> ForecastLearning.learn(cgm, meals, doses, nominal, BasalDriftRate.NONE, now) }

    @Test
    fun `a model that matches the body learns nothing`() {
        val r = learn(1.0, 1.0)
        assertTrue(r.factors.isIdentity, r.factors.toString())
        assertTrue(r.before.first().maeMgDl < 5.0, r.before.toString())
    }

    @Test
    fun `slow carbs that rise less are learned and applied`() {
        val r = learn(1.0, 0.5)
        assertTrue(r.factors.carb(CarbKind.SLOW) < 0.75, r.factors.toString())
        assertEquals(1.0, r.factors.carb(CarbKind.MEDIUM), 0.15)
        assertTrue(r.after.last().maeMgDl < r.before.last().maeMgDl)
    }

    @Test
    fun `stronger insulin is applied, weaker applied within the narrow bound`() {
        val stronger = learn(1.3, 1.0)
        assertTrue(stronger.factors.insulin > 1.1, stronger.factors.toString())

        val weaker = learn(0.7, 1.0)
        assertTrue(weaker.observed.insulin < 0.9, weaker.observed.toString())
        // Applied towards more insulin, but never past INSULIN_MIN.
        assertTrue(weaker.factors.insulin < 1.0, weaker.factors.toString())
        assertTrue(weaker.factors.insulin >= ForecastLearning.INSULIN_MIN, weaker.factors.toString())
    }

    @Test
    fun `carbs that rise more than the label are learned, capped`() {
        val r = learn(1.0, 1.6)
        assertTrue(r.factors.carb(CarbKind.SLOW) > 1.05, r.factors.toString())
        assertTrue(r.factors.carb(CarbKind.SLOW) <= ForecastLearning.CARB_MAX, r.factors.toString())
    }

    @Test
    fun `a mistyped dose that moved nothing does not grow the doses`() {
        val (cgm, doses) = scenario(1.0, 1.0)
        // 10 U «at night» that the body never got: the CGM stays where it was.
        val typo = InsulinDose(UUID.randomUUID(), t0.plus(Duration.ofHours(30)), "aspart", 10.0)
        val r = ForecastLearning.learn(cgm, meals, doses + typo, nominal, BasalDriftRate.NONE, now)
        assertTrue(r.factors.insulin >= 1.0, r.factors.toString())
    }

    @Test
    fun `an insulin acting slower than the reference curve is timed personally`() {
        // The body's aspart peaks and lasts 30 % longer than the catalog's.
        val r = learn(1.0, 1.0, insulinSpeed = 1.3)
        assertEquals(1.3, r.factors.insulinSpeed["aspart"] ?: 1.0, 0.16)
        assertTrue(r.after.last().maeMgDl < r.before.last().maeMgDl)
        // Applied to the profile: peak and duration stretched together.
        val personal = r.factors.profile(aspart)
        assertTrue(personal.peakMinutes > aspart.peakMinutes && personal.durationMinutes > aspart.durationMinutes)
    }
}
