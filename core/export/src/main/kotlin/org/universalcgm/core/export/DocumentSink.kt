package org.universalcgm.core.export

import java.io.OutputStream

/**
 * Writes to a destination the user picked via the Storage Access Framework. [target] is the
 * document URI string returned by ACTION_CREATE_DOCUMENT; the app never chooses a location itself.
 */
fun interface DocumentSink {
    suspend fun write(target: String, content: (OutputStream) -> Unit)
}
