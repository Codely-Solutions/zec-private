package co.electriccoin.zcash.ui.common.repository

import co.electriccoin.zcash.ui.common.model.SwapQuoteStatus
import java.util.concurrent.CopyOnWriteArrayList

/** Deliver committed reports under the metadata write lock. Keep no history after observers leave. */
class SwapSettlements internal constructor() {
    private val listeners = CopyOnWriteArrayList<(TrackedSwap, SwapQuoteStatus) -> Unit>()

    internal fun listen(owner: TrackedSwap, accept: (SwapQuoteStatus) -> Unit): () -> Unit {
        val listener: (TrackedSwap, SwapQuoteStatus) -> Unit = { source, report ->
            if (owner.matches(source) && owner.current()) accept(report)
        }
        listeners.add(listener)
        return { listeners.remove(listener) }
    }

    internal fun publish(source: TrackedSwap, report: SwapQuoteStatus) {
        listeners.forEach { it(source, report) }
    }

    private fun TrackedSwap.matches(other: TrackedSwap): Boolean =
        this === other || (version == other.version &&
            saved.depositAddress == other.saved.depositAddress &&
            account.sdkAccount.accountUuid == other.account.sdkAccount.accountUuid)
}
