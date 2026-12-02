package co.electriccoin.zcash.ui.common.model

import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.model.BlockHeight
import co.electriccoin.lightwallet.client.model.ResponseException
import co.electriccoin.lightwallet.client.model.UninitializedTorClientException
import co.electriccoin.zcash.ui.design.util.getCausesAsSequence
import co.electriccoin.zcash.ui.common.viewmodel.STACKTRACE_LIMIT
import java.lang.ref.WeakReference

/**
 * Represents all kind of Synchronizer errors
 */
sealed interface SynchronizerError {
    val cause: Throwable?
    val origin: WeakReference<Synchronizer>? get() = null

    class Critical(
        override val cause: Throwable?
    ) : SynchronizerError

    class Processor(
        override val cause: Throwable?,
        override val origin: WeakReference<Synchronizer>? = null,
    ) : SynchronizerError

    class Submission(
        override val cause: Throwable?
    ) : SynchronizerError

    class Setup(
        override val cause: Throwable?,
        override val origin: WeakReference<Synchronizer>? = null,
    ) : SynchronizerError

    data object MigrationStateUnavailable : SynchronizerError {
        override val cause = null
    }

    class Chain(
        val x: BlockHeight,
        val y: BlockHeight
    ) : SynchronizerError {
        override val cause: Throwable? = null
    }

    fun getStackTrace(limit: Int? = STACKTRACE_LIMIT): String? =
        if (limit != null) {
            cause?.stackTraceToLimitedString(limit)
        } else {
            cause?.stackTraceToString()
        }
}

@Suppress("MagicNumber")
internal fun SynchronizerError.isRetryableSyncFailure(): Boolean =
    cause
        ?.getCausesAsSequence()
        .orEmpty()
        .any { e ->
            when {
                e is ResponseException && e.code in 500..599 -> true

                e is ResponseException &&
                    e.code == 3200 &&
                    (500..599)
                        .any { e.message.orEmpty().contains("$it", true) }
                -> true

                e is ResponseException &&
                    e.code == 3200 &&
                    e.message.orEmpty().contains("Tonic error: transport error", true)
                -> true

                e is UninitializedTorClientException -> true

                else -> false
            }
        }

private fun Throwable.stackTraceToLimitedString(limit: Int) =
    if (stackTraceToString().isNotEmpty()) {
        stackTraceToString().substring(0..(stackTraceToString().length - 1).coerceAtMost(limit))
    } else {
        null
    }
