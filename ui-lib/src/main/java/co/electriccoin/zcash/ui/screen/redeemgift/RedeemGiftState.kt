package co.electriccoin.zcash.ui.screen.redeemgift

import androidx.compose.runtime.Immutable
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.GIFT_CARD_MEMO_SEPARATOR
import co.electriccoin.zcash.ui.common.model.GiftReceiptAccount
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.CheckboxState
import co.electriccoin.zcash.ui.design.component.ButtonStyle
import co.electriccoin.zcash.ui.design.util.ImageResource
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.StringResourceColor
import co.electriccoin.zcash.ui.design.util.StyledStringResource
import co.electriccoin.zcash.ui.design.util.StyledStringStyle
import co.electriccoin.zcash.ui.design.util.TickerLocation
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.design.util.loadingImageRes
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.withStyle
import co.electriccoin.zcash.ui.screen.transactionprogress.TransactionProgressState
import co.electriccoin.zcash.ui.util.CURRENCY_TICKER

@Immutable
sealed interface RedeemGiftState {
    val onBack: () -> Unit

    /**
     * The error screens, drawn with the transaction progress layout.
     */
    @Immutable
    data class Status(
        val progress: TransactionProgressState
    ) : RedeemGiftState {
        override val onBack: () -> Unit
            get() = progress.onBack
    }

    /**
     * The checking, pending, empty, redeeming and redeemed screens, drawn with the gift card status layout.
     */
    @Immutable
    data class CardStatus(
        val status: GiftCardStatusState
    ) : RedeemGiftState {
        override val onBack: () -> Unit
            get() = status.onBack
    }

    /**
     * The card holds funds that can be redeemed now.
     *
     * @param amount what the user receives: the card's spendable funds minus the network fee, with a muted ticker.
     * @param message the note written into the link by the card's sender, shown as the redeem memo will read, under
     * [messageLabel]; `null` when the card has none, which hides both.
     * @param disclaimer where the funds go and that [amount] is already net of the network fee.
     */
    @Immutable
    data class Ready(
        val title: StringResource,
        val image: ImageResource.ByDrawable,
        val heading: StringResource,
        val amount: StyledStringResource,
        val messageLabel: StringResource,
        val message: StringResource?,
        val disclaimer: StringResource,
        val confirmation: CheckboxState?,
        val redeemButton: ButtonState,
        override val onBack: () -> Unit,
    ) : RedeemGiftState

    @Suppress("TooManyFunctions")
    companion object {
        /**
         * The amount of a [Ready] card: [value] without a ticker, followed by the network's muted [ticker] (ZEC, or TAZ
         * on testnet).
         */
        fun amount(
            value: Zatoshi,
            ticker: StringResource
        ): StyledStringResource =
            stringRes(value, TickerLocation.HIDDEN).withStyle() +
                (stringRes(" ") + ticker).withStyle(StyledStringStyle(color = StringResourceColor.QUARTERNARY))

        val preview: RedeemGiftState = previewReady(message = "Welcome to Zcash Summit")

        val previewNoMessage: RedeemGiftState = previewReady(message = null)

        val previewChecking: RedeemGiftState = checking(onBack = {})

        val previewPending: RedeemGiftState =
            pending(
                amount = Zatoshi(PREVIEW_AMOUNT),
                isRechecking = false,
                onCheckAgain = {},
                onClose = {}
            )

        val previewEmpty: RedeemGiftState = empty(isDust = false, isRechecking = false, onCheckAgain = {}, onClose = {})

        val previewEmptyDust: RedeemGiftState =
            empty(isDust = true, isRechecking = false, onCheckAgain = {}, onClose = {})

        val previewRedeeming: RedeemGiftState = redeeming()

        val previewSuccess: RedeemGiftState =
            redeemed(
                received = Zatoshi(PREVIEW_AMOUNT),
                account = GiftReceiptAccount(stringRes("Savings"), viewOnly = false),
                onDone = {},
                onCopyId = {},
            )

        /**
         * A card that can be redeemed now. [message] is the sender's note and [walletName] the wallet the funds go to;
         * `null` picks the copy without a wallet name. [ticker] is the network's currency ticker.
         */
        @Suppress("LongParameterList")
        fun ready(
            redeemable: Zatoshi,
            ticker: StringResource,
            message: String?,
            walletName: StringResource?,
            viewOnlyDisclaimer: StringResource?,
            confirmed: Boolean = false,
            onConfirm: () -> Unit = {},
            onRedeem: () -> Unit,
            onBack: () -> Unit,
        ) = Ready(
            title = stringRes(R.string.redeemGift_title),
            image = ImageResource.ByDrawable(R.drawable.ic_gift_closed),
            heading = stringRes(R.string.redeemGift_ready_title),
            amount = amount(redeemable, ticker),
            messageLabel = stringRes(R.string.redeemGift_ready_messageLabel),
            message = message?.let { stringRes(R.string.redeemGift_memo) + GIFT_CARD_MEMO_SEPARATOR + it },
            disclaimer =
                when {
                    walletName == null -> stringRes(R.string.redeemGift_ready_disclaimer_noWallet)
                    viewOnlyDisclaimer != null -> viewOnlyDisclaimer
                    else -> stringRes(R.string.redeemGift_ready_disclaimer, walletName)
                },
            confirmation = viewOnlyDisclaimer?.takeIf { walletName != null }?.let {
                CheckboxState(stringRes(R.string.redeemGift_confirm_viewing), confirmed, onClick = onConfirm)
            },
            redeemButton =
                ButtonState(
                    text = stringRes(R.string.redeemGift_redeem),
                    style = ButtonStyle.PRIMARY,
                    hapticFeedbackType = HapticFeedbackType.Confirm,
                    isEnabled = walletName != null && (viewOnlyDisclaimer == null || confirmed),
                    onClick = onRedeem
                ),
            onBack = onBack
        )

        /** The card is being checked. There is no close button; back leaves with [onBack]. */
        fun checking(onBack: () -> Unit) =
            cardStatus(
                background = null,
                image = loadingImageRes(),
                title = stringRes(R.string.redeemGift_checking_title),
                subtitle = stringRes(R.string.redeemGift_checking_subtitle),
                primaryButton = null,
                secondaryButton = null,
                onBack = onBack,
                isWaiting = true,
            )

        /** The card is being redeemed. It cannot be left until the redemption ends, so back does nothing. */
        fun redeeming() =
            cardStatus(
                background = null,
                image = loadingImageRes(),
                title = stringRes(R.string.redeemGift_redeeming_title),
                subtitle = stringRes(R.string.redeemGift_redeeming_subtitle),
                primaryButton = null,
                secondaryButton = null,
                onBack = {},
                isWaiting = true,
            )

        /**
         * The card is funded, but [amount] still needs confirmations. While [isRechecking], check again shows progress.
         */
        fun pending(
            amount: Zatoshi,
            isRechecking: Boolean,
            onCheckAgain: () -> Unit,
            onClose: () -> Unit,
            refreshFailed: Boolean = false,
        ) = checkAgainStatus(
            background = GiftCardStatusState.Background.PENDING,
            image = imageRes(R.drawable.ic_gift_preparing),
            title = stringRes(if (refreshFailed) R.string.gift_refresh_failed else R.string.redeemGift_pending_title),
            subtitle = stringRes(
                if (refreshFailed) R.string.gift_pending_stale else R.string.redeemGift_pending_subtitle,
                stringRes(amount)
            ),
            isRechecking = isRechecking,
            onCheckAgain = onCheckAgain,
            onClose = onClose,
            isWaiting = !refreshFailed,
        )

        /**
         * Nothing to redeem. A card that [isDust] holds too little to cover the network fee, so checking it again
         * cannot help and only Close is offered; otherwise Check again checks it quietly, with progress while
         * [isRechecking].
         */
        fun empty(
            isDust: Boolean,
            isRechecking: Boolean,
            onCheckAgain: () -> Unit,
            onClose: () -> Unit,
            refreshFailed: Boolean = false,
        ) = if (isDust) {
            cardStatus(
                background = GiftCardStatusState.Background.EMPTY,
                image = imageRes(R.drawable.ic_gift_empty),
                title = stringRes(R.string.redeemGift_empty_title),
                subtitle = stringRes(R.string.redeemGift_empty_subtitle_dust),
                primaryButton = closeButton(onClose),
                secondaryButton = null,
                onBack = onClose,
            )
        } else {
            checkAgainStatus(
                background = GiftCardStatusState.Background.EMPTY,
                image = imageRes(R.drawable.ic_gift_empty),
                title = stringRes(if (refreshFailed) R.string.gift_refresh_failed else R.string.redeemGift_empty_title),
                subtitle = stringRes(
                    if (refreshFailed) R.string.gift_empty_stale else R.string.redeemGift_empty_subtitle
                ),
                isRechecking = isRechecking,
                onCheckAgain = onCheckAgain,
                onClose = onClose,
            )
        }

        private fun receiptText(received: Zatoshi?, account: GiftReceiptAccount): StringResource {
            val name =
                if (account.viewOnly) stringRes(R.string.redeemGift_viewingAccount, account.name) else account.name
            return received?.let { stringRes(R.string.redeemGift_success_subtitle, stringRes(it), name) }
                ?: stringRes(R.string.redeemGift_success_subtitle_noAmount, name)
        }

        /**
         * The card was redeemed; [received] is `null` when the amount is not known.
         */
        fun redeemed(
            received: Zatoshi?,
            account: GiftReceiptAccount,
            onDone: () -> Unit,
            onCopyId: () -> Unit,
        ) = cardStatus(
            background = GiftCardStatusState.Background.SUCCESS,
            image = imageRes(R.drawable.ic_gift_open),
            title = stringRes(R.string.redeemGift_success_title),
            subtitle = receiptText(received, account),
            primaryButton =
                ButtonState(
                    text = stringRes(R.string.general_close),
                    style = ButtonStyle.PRIMARY,
                    onClick = onDone
                ),
            secondaryButton = ButtonState(
                text = stringRes(R.string.redeemGift_copy_id),
                style = ButtonStyle.SECONDARY,
                onClick = onCopyId,
            ),
            onBack = onDone,
        )

        fun destinationUnavailable(onCheck: () -> Unit, onClose: () -> Unit) = status(
            background = TransactionProgressState.Background.ERROR,
            image = imageRes(R.drawable.ic_cloud_eyes),
            title = stringRes(R.string.redeemGift_destination_title),
            subtitle = stringRes(R.string.redeemGift_destination_subtitle),
            primaryButton = ButtonState(
                text = stringRes(R.string.redeemGift_checkAgain),
                style = ButtonStyle.PRIMARY,
                onClick = onCheck
            ),
            secondaryButton = ButtonState(
                text = stringRes(R.string.general_close),
                style = ButtonStyle.SECONDARY,
                onClick = onClose
            ),
            onBack = onClose
        )

        @Suppress("LongParameterList")
        fun status(
            background: TransactionProgressState.Background?,
            image: ImageResource,
            title: StringResource,
            subtitle: StringResource,
            primaryButton: ButtonState?,
            secondaryButton: ButtonState?,
            onBack: () -> Unit,
            showAppBar: Boolean = true,
        ): RedeemGiftState =
            Status(
                TransactionProgressState(
                    background = background,
                    image = image,
                    title = title,
                    subtitle = subtitle.withStyle(),
                    middleButton = null,
                    primaryButton = primaryButton,
                    secondaryButton = secondaryButton,
                    onBack = onBack,
                    showAppBar = showAppBar,
                )
            )

        @Suppress("LongParameterList")
        private fun cardStatus(
            background: GiftCardStatusState.Background?,
            image: ImageResource,
            title: StringResource,
            subtitle: StringResource,
            primaryButton: ButtonState?,
            secondaryButton: ButtonState?,
            onBack: () -> Unit,
            isWaiting: Boolean = false,
        ): RedeemGiftState =
            CardStatus(
                GiftCardStatusState(
                    background = background,
                    image = image,
                    title = title,
                    subtitle = subtitle.withStyle(),
                    primaryButton = primaryButton,
                    secondaryButton = secondaryButton,
                    onBack = onBack,
                    isWaiting = isWaiting,
                )
            )

        @Suppress("LongParameterList")
        private fun checkAgainStatus(
            background: GiftCardStatusState.Background,
            image: ImageResource,
            title: StringResource,
            subtitle: StringResource,
            isRechecking: Boolean,
            onCheckAgain: () -> Unit,
            onClose: () -> Unit,
            isWaiting: Boolean = false,
        ) = cardStatus(
            background = background,
            image = image,
            title = title,
            subtitle = subtitle,
            primaryButton = closeButton(onClose),
            secondaryButton =
                ButtonState(
                    text = stringRes(R.string.redeemGift_checkAgain),
                    style = ButtonStyle.SECONDARY,
                    isEnabled = !isRechecking,
                    isLoading = isRechecking,
                    onClick = onCheckAgain
                ),
            onBack = onClose,
            isWaiting = isWaiting,
        )

        private fun closeButton(onClose: () -> Unit) =
            ButtonState(
                text = stringRes(R.string.general_close),
                style = ButtonStyle.PRIMARY,
                onClick = onClose
            )

        private fun previewReady(message: String?) =
            ready(
                redeemable = Zatoshi(PREVIEW_AMOUNT),
                ticker = stringRes(CURRENCY_TICKER),
                message = message,
                walletName = stringRes("ZEC Private"),
                viewOnlyDisclaimer = null,
                onRedeem = {},
                onBack = {}
            )

        private const val PREVIEW_AMOUNT = 10_000_000L
    }
}
