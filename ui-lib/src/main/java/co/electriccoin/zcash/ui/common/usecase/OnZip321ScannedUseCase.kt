package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.deliverFromVisit
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.common.datasource.InsufficientFundsException
import co.electriccoin.zcash.ui.common.datasource.PaymentDraft
import co.electriccoin.zcash.ui.common.datasource.TexUnsupportedOnKSException
import co.electriccoin.zcash.ui.common.datasource.TransactionProposalNotCreatedException
import co.electriccoin.zcash.ui.common.datasource.UnsupportedZip321PaymentCountException
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.usecase.Zip321ParseUriValidationUseCase.Zip321ParseUriValidation
import co.electriccoin.zcash.ui.screen.contact.AddZashiABContactArgs
import co.electriccoin.zcash.ui.screen.error.ErrorArgs
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import co.electriccoin.zcash.ui.screen.insufficientfunds.InsufficientFundsArgs
import co.electriccoin.zcash.ui.screen.scan.ScanArgs
import co.electriccoin.zcash.ui.screen.scan.ScanFlow.ADDRESS_BOOK
import co.electriccoin.zcash.ui.screen.scan.ScanFlow.HOMEPAGE
import co.electriccoin.zcash.ui.screen.scan.ScanFlow.SEND
import co.electriccoin.zcash.ui.screen.send.Send
import co.electriccoin.zcash.ui.screen.texunsupported.TEXUnsupportedArgs
import kotlinx.coroutines.CancellationException

class OnZip321ScannedUseCase(
    private val review: PreparePaymentReviewUseCase,
    private val navigationRouter: NavigationRouter,
    private val prefillSend: PrefillSendUseCase,
    private val navigateToError: NavigateToErrorUseCase,
) {
    internal suspend operator fun invoke(
        zip321: Zip321ParseUriValidation.Valid,
        scanArgs: ScanArgs,
        origin: PaymentReviewOrigin?,
    ): Boolean {
        if (zip321.payment.payments.size != 1) {
            val failure = ErrorArgs.General(UnsupportedZip321PaymentCountException())
            return if (origin == null) {
                navigateToError(failure)
                true
            } else {
                navigateToError.deliverFromScan(origin.entryId, origin.isCurrent, failure)
            }
        }
        return when (scanArgs.flow) {
            ADDRESS_BOOK -> {
                navigationRouter.replace(AddZashiABContactArgs(zip321.recipient()))
                true
            }
            SEND -> if (scanArgs.isScanZip321Enabled) {
                origin?.let { openReview(zip321, it, fromHome = false) } == true
            } else {
                prefillSend.request(PrefillSendData.FromAddressScan(address = zip321.recipient()))
                navigationRouter.back()
                true
            }
            HOMEPAGE -> origin?.let { openReview(zip321, it, fromHome = true) } == true
        }
    }

    private fun Zip321ParseUriValidation.Valid.recipient() = payment.payments.single().recipientAddress.value

    @Suppress("TooGenericExceptionCaught")
    private suspend fun openReview(
        request: Zip321ParseUriValidation.Valid,
        origin: PaymentReviewOrigin,
        fromHome: Boolean,
    ): Boolean {
        val entry = origin.entryId
        val permits = origin.isCurrent
        return try {
            review.open(origin, PaymentDraft.Zip321(request.zip321Uri)) { route, proposal ->
                val prefill = prefillSend.request(
                    PrefillSendData.All(
                        amount = proposal.amount,
                        address = proposal.destination.address,
                        fee = null,
                        memos = proposal.memo.value.takeIf { it.isNotEmpty() }?.let { listOf(it) },
                    )
                )
                review.attachPrefill(route, prefill)
                NavigationCommand.Replace(if (fromHome) listOf(Send(), route) else listOf(route))
            }
        } catch (_: TexUnsupportedOnKSException) {
            navigationRouter.deliverFromVisit(entry, permits) {
                NavigationCommand.Forward(listOf(TEXUnsupportedArgs(isLedger = origin.account is LedgerAccount)))
            }
        } catch (_: InsufficientFundsException) {
            navigationRouter.navigateFromVisit(entry, permits) {
                NavigationCommand.Replace(listOf(InsufficientFundsArgs))
            }
            false
        } catch (_: TransactionProposalNotCreatedException) {
            navigationRouter.navigateFromVisit(entry, permits) {
                prefillSend.requestFromZip321(request.payment)
                if (fromHome) NavigationCommand.Replace(listOf(Send())) else NavigationCommand.Back
            }
            false
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            navigateToError.deliverFromScan(entry, permits, ErrorArgs.General(error))
        }
    }
}
