package co.electriccoin.zcash.ui.common.repository

import co.electriccoin.zcash.ui.common.model.SwapQuoteStatus
import java.math.BigDecimal
import java.util.concurrent.CopyOnWriteArrayList

/** Deliver committed reports under the metadata write lock. Keep no history after observers leave. */
class SwapSettlements internal constructor() {
    private val listeners = CopyOnWriteArrayList<(TrackedSwap, SwapQuoteStatus, BigDecimal?) -> Unit>()

    internal fun listen(owner: TrackedSwap, accept: (SwapQuoteStatus, BigDecimal?) -> Unit): () -> Unit {
        val listener: (TrackedSwap, SwapQuoteStatus, BigDecimal?) -> Unit = { source, report, refund ->
            if (owner.matches(source) && owner.current()) accept(report, refund)
        }
        listeners.add(listener)
        return { listeners.remove(listener) }
    }

    internal fun publish(source: TrackedSwap, report: SwapQuoteStatus, refund: BigDecimal?) {
        listeners.forEach { it(source, report, refund) }
    }

    private fun TrackedSwap.matches(other: TrackedSwap): Boolean =
        this === other || (version == other.version &&
            saved.depositAddress == other.saved.depositAddress &&
            account.sdkAccount.accountUuid == other.account.sdkAccount.accountUuid)
}
