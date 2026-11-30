package org.universalcgm.drivers.libre2

import android.nfc.Tag
import android.nfc.TagLostException
import android.nfc.tech.NfcV
import org.universalcgm.core.model.DiagnosticCategory
import org.universalcgm.core.model.DiagnosticEvent
import org.universalcgm.core.model.DiagnosticSeverity
import org.universalcgm.core.model.DiagnosticSink
import java.io.IOException
import java.time.Clock

/**
 * The Libre "patch info" read for the diagnostics NFC controller: exactly one allowlisted
 * command ([NfcCommandPolicy.READ_PATCH_INFO]) over the tag's NfcV channel, closed
 * afterwards, plus the pseudonym-safe diagnostic logging of the result. The controller
 * calls [read] on the NFC binder thread and [log] on the main scope.
 */
internal class NfcPatchInfo(
    private val clock: Clock,
    private val sink: DiagnosticSink,
) {
    /** Runs on the NFC binder thread. Exactly one allowlisted command; the tag is closed afterwards. */
    fun read(tag: Tag): PatchInfoResult {
        val nfcV = NfcV.get(tag) ?: return PatchInfoResult.Failed("no_nfcv")
        return try {
            nfcV.connect()
            val guarded = GuardedNfcTransport(raw = { nfcV.transceive(it) })
            PatchInfoResult.parse(guarded.send(NfcCommandPolicy.READ_PATCH_INFO.toByteArray()))
        } catch (_: TagLostException) {
            PatchInfoResult.Failed("tag_lost")
        } catch (e: NfcCommandDeniedException) {
            PatchInfoResult.Failed("denied_" + e.reason)
        } catch (_: IOException) {
            PatchInfoResult.Failed("io")
        } finally {
            try {
                nfcV.close()
            } catch (_: IOException) {
                // already gone
            }
        }
    }

    /** Logs the parsed patch info (unit bytes are sensitive — pseudonymized keys). */
    fun log(result: PatchInfoResult) {
        val (severity, details, sensitive) = when (result) {
            is PatchInfoResult.Ok -> Triple(
                DiagnosticSeverity.INFO,
                mapOf(
                    "product_code" to result.info.productCodeHex,
                    "family" to result.info.family.name,
                    "generation" to result.info.generation.toString(),
                    "security_gen" to (result.info.securityGeneration?.toString() ?: "?"),
                    "region" to result.info.region.name,
                    "unit_bytes" to result.info.unitBytesHex,
                ),
                setOf("unit_bytes"),
            )
            is PatchInfoResult.Unexpected -> Triple(
                DiagnosticSeverity.WARNING,
                mapOf("length" to result.length.toString(), "error_flag" to result.errorFlag.toString()),
                emptySet(),
            )
            is PatchInfoResult.Failed -> Triple(DiagnosticSeverity.WARNING, mapOf("error" to result.kind), emptySet())
        }
        sink.record(DiagnosticEvent(clock.instant(), DiagnosticCategory.NFC, severity, "nfc.patch_info", details, sensitive))
    }
}
