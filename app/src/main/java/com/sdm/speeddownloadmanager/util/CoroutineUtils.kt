package com.sdm.speeddownloadmanager.util

import kotlinx.coroutines.CancellationException

/**
 * Coroutine-safe counterpart to Kotlin's [runCatching] that always rethrows
 * [CancellationException] so structured concurrency cancellation is never swallowed.
 */
inline fun <T> runSuspendCatching(block: () -> T): Result<T> {
    return try {
        Result.success(block())
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }
}
