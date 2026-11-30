package org.universalcgm.sensorlab

import android.nfc.NdefMessage
import android.nfc.Tag
import android.nfc.tech.Ndef

/**
 * READ-ONLY dump of a discovered tag for the Ottai probe: tech list, UID and the NDEF
 * records. Prefers the message the NFC stack cached at discovery (zero connection);
 * a connected read is the fallback. Nothing is ever written. Runs on the NFC thread.
 */
internal object OttaiTagReader {
    class Result(val text: String, val mac: String?, val records: Int, val techs: String, val uid: String)

    fun read(tag: Tag, maxChars: Int): Result {
        val techs = tag.techList.joinToString("+")
        val uid = tag.id?.let(OttaiNdefDump::hex) ?: "-"
        val dump = StringBuilder()
        dump.appendLine("techs: $techs")
        dump.appendLine("uid: $uid")
        var mac: String? = null
        var records = 0
        val ndef = Ndef.get(tag)
        if (ndef == null) {
            dump.appendLine("NDEF: no NDEF tech")
        } else {
            try {
                dump.appendLine("NDEF type=${ndef.type} max=${ndef.maxSize}B writable=${ndef.isWritable}")
                val msg = readMessage(ndef, dump)
                if (msg == null || msg.records.isEmpty()) {
                    dump.appendLine("NDEF: empty")
                } else {
                    records = msg.records.size
                    mac = OttaiNdefDump.dumpRecords(msg, dump)
                }
            } catch (e: Exception) {
                dump.appendLine("NDEF error: ${e.javaClass.simpleName}")
            }
        }
        return Result(dump.toString().take(maxChars), mac, records, techs, uid)
    }

    private fun readMessage(ndef: Ndef, dump: StringBuilder): NdefMessage? {
        // Zero-connection path: the message cached by the NFC stack at discovery.
        val cached = try {
            ndef.cachedNdefMessage
        } catch (_: Exception) {
            null
        }
        if (cached != null && cached.records.isNotEmpty()) return cached
        return try {
            ndef.connect()
            ndef.ndefMessage.also { ndef.close() }
        } catch (e: Exception) {
            dump.appendLine("connected read failed: ${e.javaClass.simpleName}")
            cached
        }
    }
}
