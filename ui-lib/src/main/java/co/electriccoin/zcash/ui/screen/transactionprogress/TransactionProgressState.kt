package co.electriccoin.zcash.ui.screen.transactionprogress

import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.util.ImageResource
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.StyledStringResource
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.withStyle

data class TransactionProgressState(
    val background: Background?,
    val image: ImageResource,
    val title: StringResource,
    val subtitle: StyledStringResource,
    val middleButton: ButtonState?,
    val primaryButton: ButtonState?,
    val secondaryButton: ButtonState?,
    val onBack: () -> Unit,
    val transactionIds: List<StringResource>? = null,
    val showAppBar: Boolean = false,
) {
    enum class Background { SUCCESS, PENDING, ERROR }
}

internal fun pendingPaymentProgress(
    title: StringResource,
    subtitle: StyledStringResource,
    openActivity: () -> Unit,
    detail: ButtonState? = null,
) = TransactionProgressState(
    onBack = openActivity,
    background = TransactionProgressState.Background.PENDING,
    title = title,
    subtitle = subtitle,
    middleButton = detail,
    secondaryButton = null,
    primaryButton = openActivityButton(openActivity),
    image = imageRes(listOf(R.drawable.ic_fist_punch, R.drawable.ic_face_star).random())
)

private fun openActivityButton(openActivity: () -> Unit) =
    ButtonState(text = stringRes(R.string.private_progress_open_activity), onClick = openActivity)

internal fun unavailablePaymentProgress(openActivity: () -> Unit) = TransactionProgressState(
    onBack = openActivity,
    background = null,
    title = stringRes(R.string.private_progress_unavailable_title),
    subtitle = stringRes(R.string.private_progress_unavailable_message).withStyle(),
    middleButton = null,
    secondaryButton = null,
    primaryButton = openActivityButton(openActivity),
    image = imageRes(R.drawable.ic_swap_quote_error),
    transactionIds = emptyList(),
    showAppBar = true,
)
