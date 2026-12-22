package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.common.repository.SwapQuoteData
import co.electriccoin.zcash.ui.common.repository.SwapRepository
import co.electriccoin.zcash.ui.screen.swap.mismatch.toMismatchArgs
import co.electriccoin.zcash.ui.screen.swap.quote.SwapQuoteArgs

class NavigateToSwapQuoteIfAvailableUseCase(
    private val swapRepository: SwapRepository,
    private val navigationRouter: NavigationRouter
) {
    suspend operator fun invoke(hideBottomSheet: suspend () -> Unit) {
        val value = swapRepository.peekReview() ?: return
        val origin = navigationRouter.origins?.captureOrigin(SwapQuoteArgs::class) ?: return
        hideBottomSheet()
        if (origin.isCurrent()) {
            swapRepository.deliverReview(navigationRouter, value, origin.entryId, origin.isCurrent)
        }
    }
}

/** Resolve on the navigation collector. A dropped command leaves the quote ready for dismissal or retry. */
internal fun SwapRepository.deliverReview(
    router: NavigationRouter,
    result: SwapQuoteData,
    entryId: String?,
    permits: () -> Boolean,
) {
    router.custom { current ->
        val origin = router.origins?.captureOrigin(SwapQuoteArgs::class)
        val expected = entryId ?: current?.id
        if (origin == null || origin.entryId != current?.id || expected != origin.entryId) {
            null
        } else {
            NavigationCommand.FromEntry { active ->
                if (active?.id == origin.entryId && origin.isCurrent() && permits()) takeReview(result) else null
            }
        }
    }
}

private fun SwapRepository.takeReview(result: SwapQuoteData): NavigationCommand? = synchronized(this) {
    if (consumeReview(result) !== result) return@synchronized null
    val mismatch = (result as? SwapQuoteData.Error)?.toMismatchArgs()
    if (mismatch != null) clearQuote()
    NavigationCommand.Forward(listOf(mismatch ?: SwapQuoteArgs))
}
