package org.universalcgm.core.export

import java.io.OutputStream

/** One file handed to [FileSharer]; [content] writes its bytes. */
class SharedFile(val name: String, val content: (OutputStream) -> Unit)

/**
 * Hands finished files to the system share sheet (owner request 2026-12-02): Bluetooth,
 * messengers, mail, cloud drives — whatever the phone offers. The files live in app-private
 * cache until shared; the app itself never sends anything anywhere.
 */
fun interface FileSharer {
    suspend fun share(files: List<SharedFile>)
}
