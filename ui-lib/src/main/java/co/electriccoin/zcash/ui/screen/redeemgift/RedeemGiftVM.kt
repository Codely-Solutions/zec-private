package co.electriccoin.zcash.ui.screen.redeemgift

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.GiftCardFailure
import co.electriccoin.zcash.ui.common.model.GiftCardPhase
import co.electriccoin.zcash.ui.common.model.GiftCardSession
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.repository.GiftCardRepository
import co.electriccoin.zcash.ui.common.usecase.CopyToClipboardUseCase
import co.electriccoin.zcash.ui.common.usecase.GetGiftCardDestinationAddressUseCase
import co.electriccoin.zcash.ui.common.usecase.GetSelectedWalletAccountUseCase
import co.electriccoin.zcash.ui.common.viewonly.ViewOnlyContent
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.ButtonStyle
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.transactionprogress.TransactionProgressState.Background.ERROR
import co.electriccoin.zcash.ui.util.CURRENCY_TICKER
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn

/**
 * The gift card redeem screen. The redemption itself is a session of [GiftCardRepository], which runs it
 * independently of this screen: this view model only shows the session and forwards the user's intents. Leaving the
 * screen with back or close ends the session (except while the card is being redeemed, when back does nothing);
 * the screen merely going away does not.
 *
 * The session counts as observed for as long as this view model lives, not only while the screen is visible: the
 * phone being locked or the app going to the background with the screen still on the back stack keeps the card open,
 * and a pending card keeps being checked again in the background meanwhile. Only once the view model is cleared
 * (the screen left, or the back stack reset) does the repository's idle policy take over.
 */
class RedeemGiftVM(
    private val args: RedeemGiftArgs,
    private val giftCardRepository: GiftCardRepository,
    private val getDestinationAddress: GetGiftCardDestinationAddressUseCase,
    private val navigationRouter: NavigationRouter,
    getSelectedWalletAccount: GetSelectedWalletAccountUseCase,
    private val viewOnlyContent: ViewOnlyContent,
    private val copyToClipboard: CopyToClipboardUseCase,
) : ViewModel() {
    /**
     * The session, collected eagerly in [viewModelScope] so that it stays observed for this view model's whole
     * lifetime, independently of whether the UI collects [state]. Its collection ends with [viewModelScope] when the
     * view model is cleared.
     */
    private val session: SharedFlow<GiftCardSession> =
        giftCardRepository
            .observeSession(args.linkId)
            .shareIn(scope = viewModelScope, started = SharingStarted.Eagerly, replay = 1)

    private val origin = MutableStateFlow<GiftScreenOrigin?>(null)

    internal fun display(origin: GiftScreenOrigin) {
        this.origin.value = origin
    }

    private var displayed: Actions? = null
    private val confirmed = MutableStateFlow<Actions?>(null)

    val state: StateFlow<RedeemGiftState?> =
        combine(
            session,
            getSelectedWalletAccount.observe().distinctUntilChangedBy {
                Triple(it?.sdkAccount?.accountUuid, it?.name, it?.isSpendable)
            },
            origin,
        ) { session, account, origin ->
            // Each visit, new card phase or destination needs its own confirmation.
            confirmed.value = null
            Triple(session, account, Actions(origin).also { displayed = it })
        }.combine(confirmed) { (session, account, actions), approval ->
            createState(session, account, actions, approval === actions)
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
            initialValue = null
        )

    private inner class Actions(private val origin: GiftScreenOrigin?) {
        private fun current() =
            displayed === this && origin === this@RedeemGiftVM.origin.value && origin?.permits?.invoke() == true

        fun confirm(accepted: Boolean) {
            if (current()) confirmed.value = if (accepted) this else null
        }

        fun redeem(account: WalletAccount?, reviewed: GiftCardPhase.Ready) {
            if (account == null || !current()) return
            if (account.isSpendable || confirmed.value === this) {
                val destination = getDestinationAddress.prepare(account) ?: return
                giftCardRepository.redeem(args.linkId, reviewed, destination)
            }
        }

        fun copyReceipt(receipt: GiftCardPhase.Redeemed) {
            if (origin == null || this@RedeemGiftVM.origin.value !== origin || !origin.permits()) return
            if (session.replayCache.lastOrNull()?.phase !== receipt) return
            copyToClipboard(receipt.redemption.txId)
        }

        fun retry() {
            if (origin?.permits?.invoke() == true) giftCardRepository.checkAgain(args.linkId)
        }

        fun back() = leave(NavigationCommand.Back)

        fun done() = leave(NavigationCommand.BackToRoot)

        private fun leave(destination: NavigationCommand) {
            val displayed = origin?.takeIf { it.permits() } ?: return
            val permits = {
                displayed.permits() && session.replayCache.lastOrNull()?.phase != GiftCardPhase.Redeeming
            }
            navigationRouter.navigateFromGiftVisit(viewModelScope, displayed.entryId, permits) {
                giftCardRepository.dismiss(args.linkId)
                destination
            }
        }
    }

    private fun createState(
        session: GiftCardSession,
        account: WalletAccount?,
        actions: Actions,
        approved: Boolean,
    ): RedeemGiftState =
        when (val phase = session.phase) {
            GiftCardPhase.Checking -> {
                RedeemGiftState.checking(onBack = actions::back)
            }

            is GiftCardPhase.Ready -> {
                RedeemGiftState.ready(
                    redeemable = phase.redeemable,
                    ticker = stringRes(CURRENCY_TICKER),
                    message = session.summary?.message?.takeIf { it.isNotBlank() },
                    walletName = account?.name,
                    viewOnlyDisclaimer =
                        account?.takeUnless { it.isSpendable }?.let { viewOnlyContent.giftDestination(it.name) },
                    confirmed = approved,
                    onConfirm = { actions.confirm(!approved) },
                    onRedeem = { actions.redeem(account, phase) },
                    onBack = actions::back
                )
            }

            is GiftCardPhase.Pending -> {
                RedeemGiftState.pending(
                    amount = phase.pending,
                    isRechecking = phase.isRechecking,
                    refreshFailed = phase.refreshFailed,
                    onCheckAgain = actions::retry,
                    onClose = actions::back
                )
            }

            is GiftCardPhase.Empty -> {
                RedeemGiftState.empty(
                    isDust = phase.isDust,
                    isRechecking = phase.isRechecking,
                    refreshFailed = phase.refreshFailed,
                    onCheckAgain = actions::retry,
                    onClose = actions::back
                )
            }

            GiftCardPhase.Redeeming -> {
                RedeemGiftState.redeeming()
            }

            is GiftCardPhase.Redeemed -> {
                RedeemGiftState.redeemed(
                    received = phase.redemption.received,
                    account = phase.account,
                    onDone = actions::done,
                    onCopyId = { actions.copyReceipt(phase) },
                )
            }

            is GiftCardPhase.Failed -> {
                failureStatus(phase.failure, actions)
            }
        }

    private fun failureStatus(failure: GiftCardFailure, actions: Actions): RedeemGiftState =
        when (failure) {
            GiftCardFailure.INVALID_LINK -> {
                errorStatus(R.string.redeemGift_invalid_title, R.string.redeemGift_invalid_subtitle, actions)
            }

            GiftCardFailure.WRONG_NETWORK -> {
                errorStatus(R.string.redeemGift_wrongNetwork_title, R.string.redeemGift_wrongNetwork_subtitle, actions)
            }

            GiftCardFailure.LINK_UNAVAILABLE -> {
                errorStatus(
                    R.string.redeemGift_linkUnavailable_title,
                    R.string.redeemGift_linkUnavailable_subtitle,
                    actions,
                )
            }

            GiftCardFailure.NOT_AVAILABLE -> {
                errorStatus(R.string.redeemGift_notAvailable_title, R.string.redeemGift_notAvailable_subtitle, actions)
            }

            GiftCardFailure.CHECK_FAILED -> {
                retryableStatus(
                    R.string.redeemGift_checkFailed_title,
                    R.string.redeemGift_checkFailed_subtitle,
                    actions,
                )
            }

            GiftCardFailure.DESTINATION_UNAVAILABLE ->
                RedeemGiftState.destinationUnavailable(actions::retry, actions::back)

            GiftCardFailure.REDEEM_FAILED -> {
                retryableStatus(R.string.redeemGift_failure_title, R.string.redeemGift_failure_subtitle, actions)
            }
        }

    private fun errorStatus(
        title: Int,
        subtitle: Int,
        actions: Actions,
    ) = RedeemGiftState.status(
        background = ERROR,
        image = imageRes(R.drawable.ic_cloud_eyes),
        title = stringRes(title),
        subtitle = stringRes(subtitle),
        primaryButton = closeButton(actions, ButtonStyle.PRIMARY),
        secondaryButton = null,
        onBack = actions::back,
    )

    private fun retryableStatus(
        title: Int,
        subtitle: Int,
        actions: Actions,
    ) = RedeemGiftState.status(
        background = ERROR,
        image = imageRes(R.drawable.ic_skull),
        title = stringRes(title),
        subtitle = stringRes(subtitle),
        primaryButton = retryButton(R.string.redeemGift_retry, actions),
        secondaryButton = closeButton(actions),
        onBack = actions::back,
    )

    private fun retryButton(
        text: Int,
        actions: Actions,
        style: ButtonStyle = ButtonStyle.PRIMARY,
    ) = ButtonState(
        text = stringRes(text),
        style = style,
        onClick = actions::retry
    )

    private fun closeButton(actions: Actions, style: ButtonStyle = ButtonStyle.SECONDARY) =
        ButtonState(
            text = stringRes(R.string.general_close),
            style = style,
            onClick = actions::back
        )
}
