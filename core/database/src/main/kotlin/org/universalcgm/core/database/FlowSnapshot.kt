package org.universalcgm.core.database

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One-shot read of a repository list for the estimators: the first emission within
 * [timeoutMs], or an empty list on a cold/slow database. Blocks the calling thread.
 */
fun <T> Flow<List<T>>.snapshotBlocking(timeoutMs: Long): List<T> =
    runBlocking { withTimeoutOrNull(timeoutMs) { firstOrNull() } } ?: emptyList()
