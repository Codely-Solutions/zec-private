package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.model.ZecSend
import cash.z.ecc.sdk.extension.floor
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.common.datasource.InsufficientFundsException
import co.electriccoin.zcash.ui.common.datasource.PaymentDraft
import co.electriccoin.zcash.ui.common.datasource.TexUnsupportedOnKSException
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.screen.insufficientfunds.InsufficientFundsArgs
import co.electriccoin.zcash.ui.screen.texunsupported.TEXUnsupportedArgs

class CreateProposalUseCase(
    private val review: PreparePaymentReviewUseCase,
    private val navigationRouter: NavigationRouter,
) {
    internal suspend operator fun invoke(zecSend: ZecSend, floor: Boolean, origin: PaymentReviewOrigin) {
        require(!floor || zecSend.amount == zecSend.amount.floor()) { "Review the rounded payment amount" }
        open(PaymentDraft.Send(zecSend), origin)
    }

    internal suspend fun open(draft: PaymentDraft, origin: PaymentReviewOrigin) {
        try {
            review.open(origin, draft) { route, _ ->
                NavigationCommand.Forward(listOf(route))
            }
        } catch (_: TexUnsupportedOnKSException) {
            navigationRouter.navigateFromVisit(origin.entryId, origin.isCurrent) {
                NavigationCommand.Forward(listOf(TEXUnsupportedArgs(isLedger = origin.account is LedgerAccount)))
            }
        } catch (_: InsufficientFundsException) {
            navigationRouter.navigateFromVisit(origin.entryId, origin.isCurrent) {
                NavigationCommand.Forward(listOf(InsufficientFundsArgs))
            }
        }
    }
}
