package org.universalcgm.sensorlab

import android.app.Application
import android.content.ClipData
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.universalcgm.core.export.FileSharer
import org.universalcgm.core.export.SharedFile
import java.io.File

/**
 * Writes the files to `cache/share/` and opens the system share sheet. The MIME type is the
 * wildcard on purpose: the Bluetooth share target does not list `text/csv`, and with a concrete
 * type it would be missing from the sheet (owner request 2026-12-02: «включая блютуз»).
 */
class AndroidFileSharer(private val app: Application) : FileSharer {
    override suspend fun share(files: List<SharedFile>) {
        val uris = withContext(Dispatchers.IO) {
            val dir = File(app.cacheDir, "share").apply { deleteRecursively(); mkdirs() }
            files.map { f ->
                val file = File(dir, f.name)
                file.outputStream().use(f.content)
                FileProvider.getUriForFile(app, "${app.packageName}.share", file)
            }
        }
        val send = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "*/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            // ClipData carries the read grant through the chooser to the picked app.
            clipData = ClipData.newUri(app.contentResolver, files.first().name, uris.first()).apply {
                uris.drop(1).forEach { addItem(ClipData.Item(it)) }
            }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        app.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
