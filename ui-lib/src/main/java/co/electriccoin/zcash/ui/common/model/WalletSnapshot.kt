package co.electriccoin.zcash.ui.common.model

import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.model.PercentDecimal
import kotlinx.coroutines.CancellationException

// TODO [#292]: Should be moved to SDK-EXT-UI module.
// TODO [#292]: https://github.com/Electric-Coin-Company/zashi-android/issues/292
data class WalletSnapshot(
    val status: Synchronizer.Status,
    val progress: PercentDecimal,
    val synchronizerError: SynchronizerError?,
    val isSpendable: Boolean,
    val restoringState: WalletRestoringState,
    val isChainTipFresh: Boolean,
    val blocksRemaining: Long = -1L,
    /** Target time (ZIP 208/218, so 25 s per block from NU7) of the blocks not yet scanned; -1 if unknown. */
    val behindSeconds: Long = -1L,
) {
    val visibleSyncError: SynchronizerError?
        get() = synchronizerError?.takeUnless { it is SynchronizerError.Processor && it.cause is CancellationException }

    val isFullySynced: Boolean
        get() = isChainTipFresh && status == Synchronizer.Status.SYNCED && blocksRemaining == 0L
}
