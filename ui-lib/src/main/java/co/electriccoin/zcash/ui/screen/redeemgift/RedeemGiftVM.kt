package co.electriccoin.zcash.ui.screen.redeemgift

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.captureWalletScreenAction
import co.electriccoin.zcash.ui.commitFrom
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.GiftCardFailure
import co.electriccoin.zcash.ui.common.model.GiftCardPhase
import co.electriccoin.zcash.ui.common.model.GiftCardSession
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.repository.GiftCardRepository
import co.electriccoin.zcash.ui.common.usecase.GetGiftCardDestinationAddressUseCase
import co.electriccoin.zcash.ui.common.usecase.GetSelectedWalletAccountUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.ButtonStyle
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.transactionprogress.TransactionProgressState.Background.ERROR
import co.electriccoin.zcash.ui.util.CURRENCY_TICKER
import co.electriccoin.zcash.ui.walletScreenActionChanges
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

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
    private val sourceEntryId: String?,
    private val appAccess: AppAccessSession,
    private val walletAccess: WalletWriteAccess,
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

    val state: StateFlow<RedeemGiftState?> =
        combine(
            session,
            getSelectedWalletAccount.observe(),
            merge(
                navigationRouter.walletScreenActionChanges(sourceEntryId, appAccess),
                walletAccess.admissionChanges,
            ),
        ) { session, account, _ ->
            val screenOwner = navigationRouter.captureWalletScreenAction(sourceEntryId, appAccess)
            val generation = walletAccess.token()
            val actions = ScreenActions { screenOwner?.invoke() == true && walletAccess.permits(generation) }
            createState(session, account, actions)
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
            initialValue = null
        )

    private inner class ScreenActions(private val canAct: () -> Boolean) {
        fun redeem(account: WalletAccount) {
            if (canAct()) giftCardRepository.redeem(args.linkId, getDestinationAddress(account))
        }

        fun retry() {
            if (canAct()) giftCardRepository.checkAgain(args.linkId)
        }

        fun back() = leave(NavigationCommand.Back)

        fun done() = leave(NavigationCommand.BackToRoot)

        private fun leave(destination: NavigationCommand) {
            if (!canAct()) return
            viewModelScope.launch {
                navigationRouter.commitFrom(sourceEntryId, isStillAllowed = canAct) {
                    giftCardRepository.dismiss(args.linkId)
                    destination
                }
            }
        }
    }

    private fun createState(
        session: GiftCardSession,
        account: WalletAccount?,
        actions: ScreenActions,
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
                    onRedeem = { account?.let(actions::redeem) },
                    onBack = actions::back
                )
            }

            is GiftCardPhase.Pending -> {
                RedeemGiftState.pending(
                    amount = phase.pending,
                    isRechecking = phase.isRechecking,
                    onCheckAgain = actions::retry,
                    onClose = actions::back
                )
            }

            is GiftCardPhase.Empty -> {
                RedeemGiftState.empty(
                    isDust = phase.isDust,
                    isRechecking = phase.isRechecking,
                    onCheckAgain = actions::retry,
                    onClose = actions::back
                )
            }

            GiftCardPhase.Redeeming -> {
                RedeemGiftState.redeeming()
            }

            is GiftCardPhase.Redeemed -> {
                RedeemGiftState.redeemed(received = phase.redemption.received, onDone = actions::done)
            }

            is GiftCardPhase.Failed -> {
                failureStatus(phase.failure, actions)
            }
        }

    private fun failureStatus(failure: GiftCardFailure, actions: ScreenActions): RedeemGiftState =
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

            GiftCardFailure.REDEEM_FAILED -> {
                retryableStatus(R.string.redeemGift_failure_title, R.string.redeemGift_failure_subtitle, actions)
            }
        }

    private fun errorStatus(
        title: Int,
        subtitle: Int,
        actions: ScreenActions,
    ) = RedeemGiftState.status(
        background = ERROR,
        image = imageRes(R.drawable.ic_cloud_eyes),
        title = stringRes(title),
        subtitle = stringRes(subtitle),
        primaryButton = closeButton(actions::back, ButtonStyle.PRIMARY),
        secondaryButton = null,
        onBack = actions::back,
    )

    private fun retryableStatus(
        title: Int,
        subtitle: Int,
        actions: ScreenActions,
    ) = RedeemGiftState.status(
        background = ERROR,
        image = imageRes(R.drawable.ic_skull),
        title = stringRes(title),
        subtitle = stringRes(subtitle),
        primaryButton = retryButton(actions::retry),
        secondaryButton = closeButton(actions::back),
        onBack = actions::back,
    )

    private fun retryButton(onClick: () -> Unit) =
        ButtonState(
            text = stringRes(R.string.redeemGift_retry),
            style = ButtonStyle.PRIMARY,
            onClick = onClick
        )

    private fun closeButton(onClick: () -> Unit, style: ButtonStyle = ButtonStyle.SECONDARY) =
        ButtonState(
            text = stringRes(R.string.general_close),
            style = style,
            onClick = onClick
        )
}
