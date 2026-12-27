package co.electriccoin.zcash.ui.common.model

import cash.z.ecc.android.sdk.model.BlockHeight

/**
 * Represents all kind of Synchronizer errors
 */
sealed interface SynchronizerError {
    val cause: Throwable?

    class Critical(
        override val cause: Throwable?
    ) : SynchronizerError

    class Processor(
        override val cause: Throwable?
    ) : SynchronizerError

    class Submission(
        override val cause: Throwable?
    ) : SynchronizerError

    class Setup(
        override val cause: Throwable?
    ) : SynchronizerError

    class Chain(
        val x: BlockHeight,
        val y: BlockHeight
    ) : SynchronizerError {
        override val cause: Throwable? = null
    }
}
