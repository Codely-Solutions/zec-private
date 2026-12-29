package co.electriccoin.zcash.ui.common.provider

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal inline fun <T> runCatchingRecoverable(block: () -> T): Result<T> =
    runCatching(block).onFailure { e -> if (e is Error || e is CancellationException) throw e }

/** A worker may interrupt a request while its caller is still active. Preserve caller cancellation. */
@Suppress("TooGenericExceptionCaught")
internal suspend inline fun <T> runCatchingWhileActive(block: () -> T): Result<T> {
    val result: Result<T> = try {
        Result.success(block())
    } catch (failure: Exception) {
        Result.failure(failure)
    }
    currentCoroutineContext().ensureActive()
    return result
}
