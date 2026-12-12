package com.openzeekr.app.util

import kotlinx.coroutines.CancellationException

/** Like runCatching for a recoverable operation, while preserving coroutine cancellation. */
inline fun <T> catchingFailure(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (failure: Exception) {
    Result.failure(failure)
}
