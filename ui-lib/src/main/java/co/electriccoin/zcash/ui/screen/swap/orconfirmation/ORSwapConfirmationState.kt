package co.electriccoin.zcash.ui.screen.swap.orconfirmation

import co.electriccoin.zcash.ui.design.component.BigIconButtonState
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.IconButtonState
import co.electriccoin.zcash.ui.design.util.ImageResource
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.StyledStringResource
import co.electriccoin.zcash.ui.screen.swap.quote.SwapQuoteInfoItem

data class ORSwapConfirmationState(
    val info: IconButtonState,
    val bigIcon: ImageResource,
    val smallIcon: ImageResource,
    val amount: StringResource,
    val amountFiat: StringResource,
    val onAmountClick: () -> Unit,
    val qr: String,
    val address: StyledStringResource,
    val copyButton: BigIconButtonState,
    val shareButton: BigIconButtonState,
    val footer: StyledStringResource,
    val primaryButton: ButtonState,
    val onBack: () -> Unit,
    val minimumDeposit: SwapQuoteInfoItem? = null,
    val fundingEnabled: Boolean = true,
    val expiryMessage: StringResource? = null,
    val expiredBackButton: ButtonState? = null,
    internal val onExpiredBack: ((String, () -> Boolean) -> Unit)? = null,
    internal val onShareFundingQr: ((() -> Boolean) -> Unit)? = null,
)

internal fun ORSwapConfirmationState.withFundingPermission(
    entryId: String,
    isCurrent: () -> Boolean,
): ORSwapConfirmationState = copy(
    onBack = { if (isCurrent()) onBack() },
    primaryButton = primaryButton.copy(onClick = { if (isCurrent()) primaryButton.onClick() }),
    info = info.copy(onClick = { if (isCurrent()) info.onClick() }),
    onAmountClick = { if (isCurrent()) onAmountClick() },
    copyButton = copyButton.copy(onClick = { if (isCurrent()) copyButton.onClick() }),
    shareButton = shareButton.copy(onClick = { if (isCurrent()) onShareFundingQr?.invoke(isCurrent) }),
    expiredBackButton = expiredBackButton?.copy(onClick = { onExpiredBack?.invoke(entryId, isCurrent) }),
)
