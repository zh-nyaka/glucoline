package org.universalcgm.core.database

import android.content.Context

/**
 * The app language (owner request 2026-11-26: «в настройках хочу 2 языка — русский и
 * английский»). Plain SharedPreferences — MainActivity reads it synchronously in
 * attachBaseContext before any resource resolution.
 */
class LanguageStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("app_prefs", Context.MODE_PRIVATE)

    /** "ru" or "en"; "ru" is the default (the app's base language). */
    fun language(): String = prefs.getString(KEY, "ru") ?: "ru"

    fun setLanguage(tag: String) {
        require(tag == "ru" || tag == "en") { "only ru/en are supported" }
        prefs.edit().putString(KEY, tag).apply()
    }

    private companion object {
        const val FILE = "app_prefs"
        const val KEY = "language"
    }
}

/** Static reader for MainActivity.attachBaseContext (no instance, no Application). */
fun currentLanguage(context: Context): String =
    context.applicationContext.getSharedPreferences("app_prefs", Context.MODE_PRIVATE).getString("language", "ru") ?: "ru"

/** True when the app language is English — call from composables/ViewModels. */
fun isEnglish(context: android.content.Context): Boolean = currentLanguage(context) == "en"
