package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.commitFrom
import co.electriccoin.zcash.ui.isAtEntry
import co.electriccoin.zcash.ui.common.datasource.PaymentDraft
import co.electriccoin.zcash.ui.common.datasource.Zip321TransactionProposal
import co.electriccoin.zcash.ui.common.datasource.InsufficientFundsException
import co.electriccoin.zcash.ui.common.datasource.TexUnsupportedOnKSException
import co.electriccoin.zcash.ui.common.datasource.TransactionProposalNotCreatedException
import co.electriccoin.zcash.ui.common.datasource.UnsupportedZip321PaymentCountException
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.UneditableZip321MemoException
import co.electriccoin.zcash.ui.common.model.zip321MemoTextOrNull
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
    private val navigateToErrorUseCase: NavigateToErrorUseCase
) {
    enum class Delivery {
        SCANNER_CLOSED,
        OVERLAY_OPENED,
        REFUSED,
    }

    private fun Boolean.delivery(whenCommitted: Delivery = Delivery.SCANNER_CLOSED) =
        if (this) whenCommitted else Delivery.REFUSED

    /** Identifies the navigation outcome acknowledged for this particular scan. */
    suspend operator fun invoke(
        zip321: Zip321ParseUriValidation.Valid,
        scanArgs: ScanArgs,
        sourceEntryId: String? = null,
        canDeliver: () -> Boolean = { true },
    ): Delivery =
        when {
            !navigationRouter.isAtEntry(sourceEntryId) || !canDeliver() -> Delivery.REFUSED
            zip321.payment.payments.size != 1 -> showError(
                sourceEntryId,
                ErrorArgs.General(UnsupportedZip321PaymentCountException()),
                isStillAllowed = canDeliver,
            ).delivery(Delivery.OVERLAY_OPENED)
            else -> when (scanArgs.flow) {
                ADDRESS_BOOK -> navigationRouter.commitFrom(sourceEntryId, isStillAllowed = canDeliver) {
                    val address = zip321.payment.payments.single().recipientAddress.value
                    NavigationCommand.Replace(listOf(AddZashiABContactArgs(address)))
                }.delivery()
                SEND -> if (scanArgs.isScanZip321Enabled) {
                    prepareFlow(zip321, scanArgs, sourceEntryId, canDeliver)
                } else {
                    sendAddressOnly(zip321, scanArgs.sendEntryId, sourceEntryId, canDeliver)
                }
                HOMEPAGE -> prepareFlow(zip321, scanArgs, sourceEntryId, canDeliver)
            }
        }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun prepareFlow(
        zip321: Zip321ParseUriValidation.Valid,
        scanArgs: ScanArgs,
        sourceEntryId: String?,
        canDeliver: () -> Boolean,
    ): Delivery {
        val fromHome = scanArgs.flow == HOMEPAGE
        val owner = review.capture(sourceEntryId, isCurrentDraft = canDeliver) ?: return Delivery.REFUSED
        val walletPermit = owner.permitsWallet
        return try {
            review.open(owner, PaymentDraft.Zip321(zip321.zip321Uri)) { route, prepared ->
                val proposal = prepared as Zip321TransactionProposal
                val send = if (proposal.binaryMemoByteCount == null) {
                    stageEditableDraft(
                        PrefillSendData.All(
                            amount = proposal.amount,
                            address = proposal.destination.address,
                            fee = null,
                            memos = proposal.memo.value.takeIf { it.isNotEmpty() }?.let { listOf(it) },
                        ),
                        scanArgs,
                        walletPermit,
                    )
                } else {
                    null
                }
                NavigationCommand.Replace(listOfNotNull(send, route))
            }.delivery()
        } catch (_: TexUnsupportedOnKSException) {
            navigationRouter.commitFrom(sourceEntryId, owner.permits) {
                NavigationCommand.Forward(listOf(TEXUnsupportedArgs(isLedger = owner.account is LedgerAccount)))
            }.delivery(Delivery.OVERLAY_OPENED)
        } catch (_: InsufficientFundsException) {
            navigationRouter.commitFrom(sourceEntryId, owner.permits) {
                NavigationCommand.Replace(listOf(InsufficientFundsArgs))
            }.delivery()
        } catch (_: TransactionProposalNotCreatedException) {
            editUnpreparedPayment(zip321, scanArgs, sourceEntryId, owner.permits, walletPermit)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            showError(
                sourceEntryId, ErrorArgs.General(error), replaceScanner = !fromHome, isStillAllowed = owner.permits,
            ).delivery(if (fromHome) Delivery.OVERLAY_OPENED else Delivery.SCANNER_CLOSED)
        }
    }

    private suspend fun editUnpreparedPayment(
        zip321: Zip321ParseUriValidation.Valid,
        scanArgs: ScanArgs,
        sourceEntryId: String?,
        isStillAllowed: () -> Boolean,
        walletPermit: () -> Boolean,
    ): Delivery {
        if (!isStillAllowed()) return Delivery.REFUSED
        return rejectUneditableMemo(zip321, sourceEntryId, isStillAllowed)
            ?: navigationRouter.commitFrom(sourceEntryId, { isStillAllowed() && walletPermit() }) {
                val send = stageEditableDraft(zip321.payment.toEditableSendDraft(), scanArgs, walletPermit)
                if (send == null) NavigationCommand.Back else NavigationCommand.Replace(listOf(send))
            }.delivery()
    }

    private fun stageEditableDraft(
        draft: PrefillSendData.All,
        scanArgs: ScanArgs,
        walletPermit: () -> Boolean,
    ): Send? {
        if (scanArgs.flow == HOMEPAGE) return Send(prefillToken = prefillSend.forNewSend(draft, walletPermit))
        scanArgs.sendEntryId?.let { prefillSend.forExistingSend(it, draft, walletPermit) }
        return null
    }

    private suspend fun sendAddressOnly(
        zip321: Zip321ParseUriValidation.Valid,
        sendEntryId: String?,
        sourceEntryId: String?,
        canDeliver: () -> Boolean,
    ): Delivery {
        val walletPermit = review.captureWalletOwner()
        val memoRejection = rejectUneditableMemo(zip321, sourceEntryId, canDeliver)
        return when {
            memoRejection != null -> memoRejection
            sendEntryId == null || walletPermit == null -> Delivery.REFUSED
            else -> navigationRouter.commitFrom(sourceEntryId, { canDeliver() && walletPermit() }) {
                val address = zip321.payment.payments.single().recipientAddress.value
                prefillSend.forExistingSend(sendEntryId, PrefillSendData.RecipientOnly(address), walletPermit)
                NavigationCommand.Back
            }.delivery()
        }
    }

    private suspend fun rejectUneditableMemo(
        zip321: Zip321ParseUriValidation.Valid,
        sourceEntryId: String?,
        isStillAllowed: () -> Boolean,
    ): Delivery? {
        val memo = zip321.payment.payments.single().memo
        if (memo == null || memo.data.zip321MemoTextOrNull() != null) return null
        return showError(
            sourceEntryId, ErrorArgs.General(UneditableZip321MemoException()), isStillAllowed = isStillAllowed,
        ).delivery(Delivery.OVERLAY_OPENED)
    }

    private suspend fun showError(
        sourceEntryId: String?,
        args: ErrorArgs,
        replaceScanner: Boolean = false,
        isStillAllowed: () -> Boolean = { true },
    ): Boolean = navigationRouter.commitFrom(sourceEntryId, isStillAllowed) {
        val routes = listOf(navigateToErrorUseCase.stage(args))
        if (replaceScanner) NavigationCommand.Replace(routes) else NavigationCommand.Forward(routes)
    }
}
