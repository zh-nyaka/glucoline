package org.universalcgm.core.database

import android.content.Context
import org.universalcgm.core.model.ActivePlan

/**
 * The meal strategy being carried out (owner request 2026-12-01), at most one at a time.
 * Plain prefs: it lives for a few hours and must survive the app being closed — the
 * reminder brings the user back to it.
 */
class ActivePlanStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("active_plan", Context.MODE_PRIVATE)

    fun load(): ActivePlan? = ActivePlan.decode(prefs.getString(KEY, null))

    fun save(plan: ActivePlan?) = prefs.edit().apply {
        if (plan == null) remove(KEY) else putString(KEY, plan.encode())
    }.apply()

    private companion object {
        const val KEY = "plan"
    }
}
