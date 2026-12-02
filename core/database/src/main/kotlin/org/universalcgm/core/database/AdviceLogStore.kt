package org.universalcgm.core.database

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.universalcgm.core.model.AdviceLog
import org.universalcgm.core.model.AdviceLogEntry
import java.io.File
import java.time.Duration
import java.time.Instant

/**
 * The forecast & advice log ([AdviceLog]) — an append-only file in app-private storage
 * (owner request 2026-12-02). A plain file, not Room: a log needs no queries or migrations.
 * Entries older than [AdviceLog.KEEP_DAYS] are dropped once a day.
 */
class AdviceLogStore(private val file: File) {
    constructor(context: android.content.Context) : this(File(context.applicationContext.filesDir, "advice-log.tsv"))

    private val lock = Mutex()
    private var prunedAt: Instant? = null
    private val _version = MutableStateFlow(0)

    /** Bumps on every write — observers re-read [all]. */
    val version: StateFlow<Int> = _version.asStateFlow()

    suspend fun append(entry: AdviceLogEntry) = withContext(Dispatchers.IO) {
        lock.withLock {
            file.appendText(AdviceLog.encode(entry) + "\n")
            if (prunedAt?.let { Duration.between(it, entry.at) < Duration.ofDays(1) } != true) {
                prune(entry.at)
                prunedAt = entry.at
            }
        }
        _version.value++
    }

    suspend fun all(): List<AdviceLogEntry> = withContext(Dispatchers.IO) {
        lock.withLock { read() }
    }

    suspend fun deleteAll() = withContext(Dispatchers.IO) {
        lock.withLock { file.delete() }
        _version.value++
    }

    private fun read(): List<AdviceLogEntry> =
        if (!file.exists()) emptyList() else file.readLines().mapNotNull(AdviceLog::decode)

    private fun prune(now: Instant) {
        val keepFrom = now.minus(Duration.ofDays(AdviceLog.KEEP_DAYS))
        val all = read()
        val kept = all.filter { it.at >= keepFrom }
        if (kept.size < all.size) file.writeText(kept.joinToString("") { AdviceLog.encode(it) + "\n" })
    }
}
