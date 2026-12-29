package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.datasource.PaymentDraftOwner
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.screen.swap.quote.SwapQuoteArgs
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal suspend fun RequestSwapQuoteUseCase.afterRefundWarning(
    router: NavigationRouter,
    expected: WalletAccount,
    confirm: suspend () -> Boolean,
    request: suspend () -> Unit,
) {
    val owner = captureWarningOwner() ?: return
    if (owner.account != expected) return
    withContext(owner) {
        if (confirm() && owner.awaitReturn(router)) request()
    }
}

// The warning emits its answer before popping. Start only after the initiating entry resumes.
internal suspend fun PaymentDraftOwner.awaitReturn(router: NavigationRouter): Boolean {
    val expected = entryId ?: return permits()
    return withTimeoutOrNull(RETURN_TIMEOUT_MS) {
        while (permits()) {
            val origin = router.origins?.captureOrigin(SwapQuoteArgs::class)
            if (origin?.entryId == expected && origin.isCurrent()) return@withTimeoutOrNull true
            delay(RETURN_POLL_MS)
        }
        false
    } == true
}

private const val RETURN_TIMEOUT_MS = 2_000L
private const val RETURN_POLL_MS = 25L
