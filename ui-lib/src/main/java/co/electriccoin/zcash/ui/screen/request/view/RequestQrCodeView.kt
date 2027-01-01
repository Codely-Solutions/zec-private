package co.electriccoin.zcash.ui.screen.request.view

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment.Companion.CenterHorizontally
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import cash.z.ecc.android.sdk.model.WalletAddress
import co.electriccoin.zcash.receive.AddressQrText
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.component.QrState
import co.electriccoin.zcash.ui.design.component.ZashiBadge
import co.electriccoin.zcash.ui.design.component.ZashiBadgeColors
import co.electriccoin.zcash.ui.design.component.ZashiQr
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.theme.colors.ZashiColors
import co.electriccoin.zcash.ui.design.theme.typography.ZashiTypography
import co.electriccoin.zcash.ui.design.util.getValue
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.qrcode.ViewOnlyReceiverNotice
import co.electriccoin.zcash.ui.screen.request.model.RequestState

@Composable
internal fun RequestQrCodeView(
    state: RequestState.QrCode,
    modifier: Modifier = Modifier
) {
    Column(
        horizontalAlignment = CenterHorizontally,
        modifier =
            Modifier
                .fillMaxSize()
                .then(modifier)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = ZcashTheme.dimens.spacingLarge),
    ) {
        Spacer(Modifier.height(ZcashTheme.dimens.spacingTiny))

        state.receiverNotice?.let { ViewOnlyReceiverNotice(it.getValue()) }
        when (state.walletAddress) {
            is WalletAddress.Transparent -> {
                ZashiBadge(
                    text = stringResource(id = R.string.component_lowPrivacy),
                    leadingIconVector = painterResource(id = R.drawable.ic_alert_circle),
                    colors =
                        ZashiBadgeColors(
                            border = ZashiColors.Utility.WarningYellow.utilityOrange200,
                            text = ZashiColors.Utility.WarningYellow.utilityOrange700,
                            container = ZashiColors.Utility.WarningYellow.utilityOrange50,
                        )
                )
            }

            is WalletAddress.Unified, is WalletAddress.Sapling -> {
                ZashiBadge(
                    text = stringResource(id = R.string.request_shielded_payment),
                    leadingIconVector = painterResource(id = R.drawable.ic_solid_check),
                    colors =
                        ZashiBadgeColors(
                            border = ZashiColors.Utility.Purple.utilityPurple200,
                            text = ZashiColors.Utility.Purple.utilityPurple700,
                            container = ZashiColors.Utility.Purple.utilityPurple50,
                        )
                )
            }

            else -> {
                error("Unsupported address type")
            }
        }

        Spacer(modifier = Modifier.height(ZcashTheme.dimens.spacingTiny))

        RequestQrCodeZecAmountView(
            state = state,
            modifier = Modifier.padding(horizontal = ZcashTheme.dimens.spacingSmall)
        )

        Spacer(modifier = Modifier.height(ZcashTheme.dimens.spacingSmall))

        Text(
            text = stringResource(R.string.request_receiving_account, state.accountName.getValue()),
            style = ZashiTypography.textSm,
            fontWeight = FontWeight.SemiBold,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            color = ZashiColors.Text.textPrimary,
        )
        Spacer(Modifier.height(ZcashTheme.dimens.spacingSmall))
        if (state.request.qrCodeState.memo.isNotBlank()) {
            Text(
                text = stringResource(R.string.request_memo_disclosure),
                style = ZashiTypography.textSm,
                color = ZashiColors.Text.textSecondary,
            )
            Spacer(Modifier.height(ZcashTheme.dimens.spacingSmall))
        }
        RequestPaymentQr(
            state.toQrState(
                contentDescription = stringRes(R.string.request_qr_code_content_description),
                centerImage = state.icon,
            )
        )

        Spacer(Modifier.height(ZcashTheme.dimens.spacingSmall))
        // Keep Copy payment link as the only copy action so the amount and memo travel together.
        AddressQrText(
            address = state.walletAddress.address,
            abbreviate = true,
            style = ZashiTypography.textSm.copy(color = ZashiColors.Text.textSecondary),
            onCopy = null,
            showLabel = stringResource(R.string.qr_address_show),
            hideLabel = stringResource(R.string.qr_address_shorten),
            copyLabel = null,
        )
        TextButton(onClick = state.onCopyPaymentLink) {
            val label = if (state.request.qrCodeState.memo.isNotBlank()) {
                R.string.request_copy_payment_link_memo
            } else {
                R.string.request_copy_payment_link
            }
            Text(stringResource(label))
        }
        Spacer(modifier = Modifier.height(ZcashTheme.dimens.spacingDefault))
    }
}

private const val HEIGHT_DIVISOR = 3

@Composable
internal fun RequestPaymentQr(state: QrState, modifier: Modifier = Modifier) {
    // Generate at the available width. Shrinking the finished bitmap can erase narrow modules.
    BoxWithConstraints {
        val inset = 16.dp
        val width = (maxWidth - inset * 2).coerceAtLeast(1.dp)
        val heightLimit = (LocalConfiguration.current.screenHeightDp.dp / HEIGHT_DIVISOR).coerceAtLeast(240.dp)
        ZashiQr(
            state = state,
            modifier = modifier,
            qrSize = minOf(width, heightLimit),
            contentPadding = PaddingValues(inset),
        )
    }
}

@Composable
private fun RequestQrCodeZecAmountView(
    state: RequestState.QrCode,
    modifier: Modifier = Modifier
) {
    val zecText =
        buildAnnotatedString {
            withStyle(style = SpanStyle(color = ZashiColors.Text.textPrimary)) {
                append(state.request.qrCodeState.zecAmount)
            }
            append("\u2009") // Add an extra thin space between the texts
            withStyle(style = SpanStyle(color = ZashiColors.Text.textQuaternary)) {
                append(state.zcashCurrency.localizedName(LocalContext.current))
            }
        }

    AutoSizingText(
        text = zecText,
        style =
            ZashiTypography.header1.copy(
                fontWeight = FontWeight.SemiBold
            ),
        modifier = modifier
    )
}
