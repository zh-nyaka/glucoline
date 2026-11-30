package org.universalcgm.sensorlab

import android.nfc.NdefMessage
import android.nfc.NdefRecord
import java.nio.charset.StandardCharsets

/**
 * Pure NDEF-dump formatting for the Ottai probe: turns the sensor tag's records into a
 * human-readable + hex dump and extracts a MAC candidate (a bare 6-byte payload, or a
 * MAC-looking text inside a text/URI record). No Android state, no side effects — the
 * coordinator owns the reader-mode session and calls into here from the NFC thread.
 */
internal object OttaiNdefDump {
    private val macRegex = Regex("(?:[0-9A-Fa-f]{2}[:\\- ]){5}[0-9A-Fa-f]{2}")

    /** Human-readable + hex dump of every record; returns a MAC candidate if any. */
    fun dumpRecords(msg: NdefMessage, out: StringBuilder): String? {
        var mac: String? = null
        out.appendLine("records: ${msg.records.size}")
        for ((i, r) in msg.records.withIndex()) {
            val type = r.type?.toString(StandardCharsets.ISO_8859_1) ?: ""
            out.appendLine("[$i] tnf=${r.tnf} type=\"$type\" len=${r.payload?.size ?: 0}")
            val payload = r.payload
            if (payload != null) {
                out.appendLine("[$i] hex: ${hex(payload)}")
                decodeText(r)?.let { text ->
                    out.appendLine("[$i] text: $text")
                    if (mac == null) mac = extractMac(text)
                }
                if (mac == null && payload.size == 6) {
                    // A bare 6-byte payload is a plausible raw MAC.
                    val candidate = payload.joinToString(":") { "%02X".format(it) }
                    out.appendLine("[$i] mac?: $candidate")
                    mac = candidate
                }
            }
        }
        return mac
    }

    private fun decodeText(r: NdefRecord): String? {
        val p = r.payload ?: return null
        if (p.isEmpty()) return null
        if (r.tnf == NdefRecord.TNF_WELL_KNOWN && r.type.contentEquals("T".toByteArray())) {
            val status = p[0].toInt() and 0xFF
            val langLen = status and 0x3F
            val charset = if (status and 0x80 != 0) StandardCharsets.UTF_16 else StandardCharsets.UTF_8
            if (p.size <= 1 + langLen) return null
            return String(p, 1 + langLen, p.size - 1 - langLen, charset)
        }
        if (r.tnf == NdefRecord.TNF_WELL_KNOWN && r.type.contentEquals("U".toByteArray())) {
            return String(p, 1, p.size - 1, StandardCharsets.UTF_8)
        }
        if (r.tnf == NdefRecord.TNF_MIME_MEDIA || r.tnf == NdefRecord.TNF_ABSOLUTE_URI) {
            val s = p.toString(StandardCharsets.ISO_8859_1)
            return if (s.chars().allMatch { it in 32..126 }) s else null
        }
        return null
    }

    private fun extractMac(text: String): String? =
        macRegex.find(text)?.value?.replace(Regex("[:\\- ]"), ":")

    /** Lowercase hex — one place for the stdlib opt-in. */
    @OptIn(kotlin.ExperimentalStdlibApi::class)
    fun hex(bytes: ByteArray): String = bytes.toHexString()
}
