package org.universalcgm.core.database

import android.content.Context
import android.util.Base64
import java.security.SecureRandom

/**
 * Random per-install salt for [org.universalcgm.core.model.Pseudonymizer], kept in
 * app-private SharedPreferences (excluded from backup). [rotate] unlinks all old pseudonyms.
 */
class InstallSaltStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("install_salt", Context.MODE_PRIVATE)

    @Volatile
    private var cached: ByteArray? = null

    @Synchronized
    fun salt(): ByteArray {
        cached?.let { return it }
        val stored = prefs.getString(KEY, null)?.let { Base64.decode(it, Base64.NO_WRAP) }
        return (stored ?: generateAndStore()).also { cached = it }
    }

    @Synchronized
    fun rotate() {
        cached = generateAndStore()
    }

    private fun generateAndStore(): ByteArray {
        val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        prefs.edit().putString(KEY, Base64.encodeToString(bytes, Base64.NO_WRAP)).apply()
        return bytes
    }

    private companion object {
        const val KEY = "salt_v1"
    }
}
