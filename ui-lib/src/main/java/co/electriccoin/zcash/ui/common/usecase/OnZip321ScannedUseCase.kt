package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.deliverFromVisit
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
    internal enum class Delivery {
        SCANNER_CLOSED,
        OVERLAY_OPENED,
        REFUSED,
    }

    internal suspend operator fun invoke(
        zip321: Zip321ParseUriValidation.Valid,
        scanArgs: ScanArgs,
        origin: PaymentReviewOrigin?,
    ): Delivery {
        if (origin?.isCurrent?.invoke() == false || (scanArgs.flow == SEND && scanArgs.sendEntryId == null)) {
            return Delivery.REFUSED
        }
        return if (!zip321.isSingle) {
            showUnsupportedCount(origin)
        } else {
            routeSinglePayment(zip321, scanArgs, origin)
        }
    }

    private suspend fun routeSinglePayment(
        zip321: Zip321ParseUriValidation.Valid,
        scanArgs: ScanArgs,
        origin: PaymentReviewOrigin?,
    ): Delivery = when (scanArgs.flow) {
        ADDRESS_BOOK -> {
            navigationRouter.replace(AddZashiABContactArgs(zip321.recipient))
            Delivery.SCANNER_CLOSED
        }
        SEND -> if (scanArgs.isScanZip321Enabled) {
            origin?.let { openReview(zip321, it, scanArgs) } ?: Delivery.REFUSED
        } else {
            // A restored Send again route can still disable automatic review. Replace the whole draft.
            origin?.let { editRequest(zip321, it, scanArgs, null) } ?: Delivery.REFUSED
        }
        HOMEPAGE -> origin?.let { openReview(zip321, it, scanArgs) } ?: Delivery.REFUSED
    }

    private suspend fun showUnsupportedCount(origin: PaymentReviewOrigin?): Delivery {
        val failure = ErrorArgs.General(UnsupportedZip321PaymentCountException())
        return if (origin == null) {
            navigateToError(failure)
            Delivery.OVERLAY_OPENED
        } else {
            navigateToError.deliverFromScan(origin.entryId, origin.isCurrent, failure).delivery(Delivery.OVERLAY_OPENED)
        }
    }

    private fun Boolean.delivery(whenDelivered: Delivery = Delivery.SCANNER_CLOSED): Delivery =
        if (this) whenDelivered else Delivery.REFUSED

    @Suppress("TooGenericExceptionCaught")
    private suspend fun openReview(
        request: Zip321ParseUriValidation.Valid,
        origin: PaymentReviewOrigin,
        scanArgs: ScanArgs,
    ): Delivery {
        val fromHome = scanArgs.flow == HOMEPAGE
        val token = if (fromHome) java.util.UUID.randomUUID().toString() else null
        val entry = origin.entryId
        val permits = origin.isCurrent
        return try {
            review.open(origin, PaymentDraft.Zip321(request.zip321Uri)) { route, proposal ->
                val prefill = prefillSend.request(
                    scanArgs.sendEntryId, token,
                    PrefillSendData.All(
                        amount = proposal.amount,
                        address = proposal.destination.address,
                        fee = null,
                        memos = proposal.memo.value.takeIf { it.isNotEmpty() }?.let { listOf(it) },
                    )
                )
                review.attachPrefill(route, prefill)
                NavigationCommand.Replace(if (fromHome) listOf(Send(prefillToken = token), route) else listOf(route))
            }.delivery()
        } catch (_: TexUnsupportedOnKSException) {
            navigationRouter.deliverFromVisit(entry, permits) {
                NavigationCommand.Forward(listOf(TEXUnsupportedArgs(isLedger = origin.account is LedgerAccount)))
            }.delivery(Delivery.OVERLAY_OPENED)
        } catch (_: InsufficientFundsException) {
            navigationRouter.deliverFromVisit(entry, permits) {
                NavigationCommand.Replace(listOf(InsufficientFundsArgs))
            }.delivery()
        } catch (_: TransactionProposalNotCreatedException) {
            editRequest(request, origin, scanArgs, token)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            navigateToError.deliverFromScan(entry, permits, ErrorArgs.General(error))
                .delivery(Delivery.OVERLAY_OPENED)
        }
    }

    private suspend fun editRequest(
        request: Zip321ParseUriValidation.Valid,
        origin: PaymentReviewOrigin,
        args: ScanArgs,
        token: String?,
    ): Delivery {
        val draft = try {
            request.editableDraft()
        } catch (_: java.nio.charset.CharacterCodingException) {
            return Delivery.REFUSED
        }
        return navigationRouter.deliverFromVisit(origin.entryId, origin.isCurrent) {
            prefillSend.request(args.sendEntryId, token, draft)
            if (args.flow == HOMEPAGE) NavigationCommand.Replace(listOf(Send(prefillToken = token)))
            else NavigationCommand.Back
        }.delivery()
    }
}
