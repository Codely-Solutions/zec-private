package co.electriccoin.zcash.ui.screen.request.view

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.theme.colors.ZashiColors
import co.electriccoin.zcash.ui.design.theme.typography.ZashiTypography
import co.electriccoin.zcash.ui.design.util.StringResource.Companion.NUMBER_FORMAT_LOCALE
import co.electriccoin.zcash.ui.screen.request.model.AmountState
import co.electriccoin.zcash.ui.screen.request.model.OnAmount
import co.electriccoin.zcash.ui.screen.request.model.RequestCurrency
import co.electriccoin.zcash.ui.screen.request.model.RequestState
import co.electriccoin.zcash.ui.screen.request.model.formatRequestZec
import java.text.DecimalFormatSymbols

@Composable
internal fun RequestAmountView(
    state: RequestState.Amount,
    modifier: Modifier = Modifier
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier =
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .then(modifier),
    ) {
        Spacer(Modifier.height(ZcashTheme.dimens.spacingDefault))

        InvalidAmountView(state.request.amountState, state.isBelowMinimum)

        Spacer(modifier = Modifier.height(ZcashTheme.dimens.spacingDefault))

        when (state.exchangeRateState) {
            is ExchangeRateState.Data -> {
                if (state.request.amountState.currency == RequestCurrency.ZEC) {
                    RequestAmountWithMainZecView(
                        state = state,
                        onFiatPreferenceSwitch = { state.onSwitch(RequestCurrency.FIAT) },
                        modifier = Modifier.padding(horizontal = ZcashTheme.dimens.screenHorizontalSpacingRegular)
                    )
                } else {
                    RequestAmountWithMainFiatView(
                        state = state,
                        onFiatPreferenceSwitch = { state.onSwitch(RequestCurrency.ZEC) },
                        modifier = Modifier.padding(horizontal = ZcashTheme.dimens.screenHorizontalSpacingRegular)
                    )
                }
            }

            else -> {
                RequestAmountNoFiatView(
                    state = state,
                    modifier = Modifier.padding(horizontal = ZcashTheme.dimens.screenHorizontalSpacingRegular)
                )
            }
        }

        Spacer(modifier = Modifier.height(ZcashTheme.dimens.spacingDefault))

        Spacer(modifier = Modifier.weight(1f))

        RequestAmountKeyboardView(state = state)

        Spacer(modifier = Modifier.height(ZcashTheme.dimens.spacingLarge))
    }
}

@Composable
private fun RequestAmountWithMainFiatView(
    state: RequestState.Amount,
    onFiatPreferenceSwitch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
    ) {
        state.exchangeRateState as ExchangeRateState.Data
        val fiatText =
            buildAnnotatedString {
                withStyle(style = SpanStyle(color = ZashiColors.Text.textQuaternary)) {
                    append(state.exchangeRateState.expectedCurrency.symbol)
                }
                append("\u2009") // Add an extra thin space between the texts
                withStyle(style = SpanStyle(color = ZashiColors.Text.textPrimary)) {
                    append(
                        state.request.amountState.amount
                    )
                }
            }

        AutoSizingText(
            text = fiatText,
            style =
                ZashiTypography.header1.copy(
                    fontWeight = FontWeight.SemiBold
                )
        )

        Spacer(modifier = Modifier.height(12.dp))

        if (state.conversion == null) {
            RequestRateUnavailable(state.exchangeRateState)
            state.onStartZecAmount?.let { startZecAmount ->
                TextButton(onClick = startZecAmount) {
                    Text(stringResource(R.string.request_start_new_zec_amount))
                }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val zecText =
                    buildAnnotatedString {
                        withStyle(style = SpanStyle(color = ZashiColors.Text.textPrimary)) {
                            append(state.zecAmount?.formatRequestZec(context) ?: "\u2014")
                        }
                        append(" ")
                        withStyle(style = SpanStyle(color = ZashiColors.Text.textQuaternary)) {
                            append(state.zcashCurrency.localizedName(context))
                        }
                    }

                Text(
                    text = zecText,
                    style = ZashiTypography.textLg,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1
                )

                Spacer(modifier = Modifier.width(10.dp))

                Image(
                    painter = painterResource(id = R.drawable.ic_switch),
                    contentDescription = stringResource(
                        R.string.amount_switch_to_asset,
                        state.zcashCurrency.localizedName(context),
                    ),
                    modifier = Modifier.clickable(role = Role.Button, onClick = onFiatPreferenceSwitch),
                )
            }
        }
    }
}

@Composable
private fun RequestRateUnavailable(rate: ExchangeRateState.Data) {
    val message = when {
        rate.isLoading -> R.string.request_amount_rate_loading
        rate.isStale -> R.string.request_amount_rate_stale
        else -> R.string.request_amount_rate_unavailable
    }
    Text(
        text = stringResource(message),
        style = ZashiTypography.textMd,
        color = ZashiColors.Text.textTertiary
    )
    if (rate.isRefreshEnabled && !rate.isLoading) {
        TextButton(onClick = rate.onRefresh) {
            Text(stringResource(R.string.currencyConversion_refreshAction))
        }
    }
}

@Composable
private fun RequestAmountWithMainZecView(
    state: RequestState.Amount,
    onFiatPreferenceSwitch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val conversion = state.conversion
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
    ) {
        state.exchangeRateState as ExchangeRateState.Data
        val zecText =
            buildAnnotatedString {
                withStyle(style = SpanStyle(color = ZashiColors.Text.textPrimary)) {
                    append(state.request.amountState.amount)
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
                )
        )

        Spacer(modifier = Modifier.height(12.dp))

        Row(
            verticalAlignment = Alignment.CenterVertically
        ) {
            val fiatText =
                buildAnnotatedString {
                    withStyle(style = SpanStyle(color = ZashiColors.Text.textQuaternary)) {
                        append(state.exchangeRateState.expectedCurrency.symbol)
                    }
                    append(" ") // Add an extra space between the texts
                    withStyle(style = SpanStyle(color = ZashiColors.Text.textPrimary)) {
                        append(
                            if (conversion != null) {
                                state.request.amountState.toFiatString(
                                    LocalContext.current,
                                    conversion
                                )
                            } else {
                                stringResource(id = R.string.request_amount_empty)
                            }
                        )
                    }
                }

            Text(
                text = fiatText,
                style = ZashiTypography.textLg,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )

            Spacer(modifier = Modifier.width(10.dp))

            if (conversion != null) {
                Image(
                    painter = painterResource(id = R.drawable.ic_switch),
                    contentDescription = stringResource(R.string.amount_switch_to_fiat),
                    modifier = Modifier.clickable(role = Role.Button, onClick = onFiatPreferenceSwitch),
                )
            }
        }
    }
}

@Composable
private fun RequestAmountNoFiatView(
    state: RequestState.Amount,
    modifier: Modifier = Modifier,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
    ) {
        val fiatText =
            buildAnnotatedString {
                withStyle(style = SpanStyle(color = ZashiColors.Text.textPrimary)) {
                    append(state.request.amountState.amount)
                }
                append("\u2009") // Add an extra thin space between the texts
                withStyle(style = SpanStyle(color = ZashiColors.Text.textQuaternary)) {
                    append(state.zcashCurrency.localizedName(LocalContext.current))
                }
            }

        AutoSizingText(
            text = fiatText,
            style =
                ZashiTypography.header1.copy(
                    fontWeight = FontWeight.SemiBold
                )
        )
    }
}

private const val KEYBOARD_ZERO = 0
private const val KEYBOARD_ONE = 1
private const val KEYBOARD_TWO = 2
private const val KEYBOARD_THREE = 3
private const val KEYBOARD_FOUR = 4
private const val KEYBOARD_FIVE = 5
private const val KEYBOARD_SIX = 6
private const val KEYBOARD_SEVEN = 7
private const val KEYBOARD_EIGHT = 8
private const val KEYBOARD_NINE = 9

@Composable
private fun RequestAmountKeyboardView(
    state: RequestState.Amount,
    modifier: Modifier = Modifier
) {
    val locale = NUMBER_FORMAT_LOCALE
    Row(
        horizontalArrangement = Arrangement.SpaceEvenly,
        modifier =
            modifier
                .wrapContentHeight()
                .fillMaxWidth()
                .padding(horizontal = 8.dp)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            RequestAmountKeyboardTextButton(
                text = stringResource(id = R.string.request_amount_keyboard_one),
                onClick = { state.onAmount(OnAmount.Number(KEYBOARD_ONE)) }
            )
            RequestAmountKeyboardTextButton(
                text = stringResource(id = R.string.request_amount_keyboard_four),
                onClick = { state.onAmount(OnAmount.Number(KEYBOARD_FOUR)) }
            )
            RequestAmountKeyboardTextButton(
                text = stringResource(id = R.string.request_amount_keyboard_seven),
                onClick = { state.onAmount(OnAmount.Number(KEYBOARD_SEVEN)) }
            )
            RequestAmountKeyboardTextButton(
                text = DecimalFormatSymbols(locale).decimalSeparator.toString(),
                onClick = {
                    state.onAmount(OnAmount.Separator(DecimalFormatSymbols(locale).decimalSeparator.toString()))
                }
            )
        }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            RequestAmountKeyboardTextButton(
                text = stringResource(id = R.string.request_amount_keyboard_two),
                onClick = { state.onAmount(OnAmount.Number(KEYBOARD_TWO)) }
            )
            RequestAmountKeyboardTextButton(
                text = stringResource(id = R.string.request_amount_keyboard_five),
                onClick = { state.onAmount(OnAmount.Number(KEYBOARD_FIVE)) }
            )
            RequestAmountKeyboardTextButton(
                text = stringResource(id = R.string.request_amount_keyboard_eight),
                onClick = { state.onAmount(OnAmount.Number(KEYBOARD_EIGHT)) }
            )
            RequestAmountKeyboardTextButton(
                text = stringResource(id = R.string.request_amount_keyboard_zero),
                onClick = { state.onAmount(OnAmount.Number(KEYBOARD_ZERO)) }
            )
        }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            RequestAmountKeyboardTextButton(
                text = stringResource(id = R.string.request_amount_keyboard_three),
                onClick = { state.onAmount(OnAmount.Number(KEYBOARD_THREE)) }
            )
            RequestAmountKeyboardTextButton(
                text = stringResource(id = R.string.request_amount_keyboard_six),
                onClick = { state.onAmount(OnAmount.Number(KEYBOARD_SIX)) }
            )
            RequestAmountKeyboardTextButton(
                text = stringResource(id = R.string.request_amount_keyboard_nine),
                onClick = { state.onAmount(OnAmount.Number(KEYBOARD_NINE)) }
            )
            RequestAmountKeyboardIconButton(
                painter = painterResource(id = R.drawable.ic_delete),
                contentDescription = stringResource(id = R.string.general_delete),
                onClick = { state.onAmount(OnAmount.Delete) }
            )
        }
    }
}

@Composable
private fun RequestAmountKeyboardTextButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Text(
        text = text,
        style = ZashiTypography.header4,
        fontWeight = FontWeight.SemiBold,
        color = ZashiColors.Text.textPrimary,
        modifier =
            modifier
                .wrapContentHeight()
                .clip(RoundedCornerShape(ZcashTheme.dimens.regularRippleEffectCorner))
                .clickable { onClick() }
                .padding(horizontal = 42.dp, vertical = 10.dp)
    )
}

@Composable
private fun RequestAmountKeyboardIconButton(
    painter: Painter,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Image(
        painter = painter,
        contentDescription = contentDescription,
        colorFilter = ColorFilter.tint(ZashiColors.Btns.Ghost.btnGhostFg),
        modifier =
            modifier
                .clip(RoundedCornerShape(ZcashTheme.dimens.regularRippleEffectCorner))
                .clickable { onClick() }
                .padding(horizontal = 32.dp, vertical = 10.dp)
    )
}

@Composable
private fun InvalidAmountView(
    amountState: AmountState,
    isBelowMinimum: Boolean,
    modifier: Modifier = Modifier
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = ZcashTheme.dimens.screenHorizontalSpacingRegular)
                .heightIn(min = 48.dp)
    ) {
        if (amountState.isValid == false || isBelowMinimum) {
            Image(
                painter = painterResource(id = R.drawable.ic_alert_outline),
                contentDescription = null
            )

            Spacer(modifier = Modifier.width(8.dp))

            Text(
                text = stringResource(
                    id = when {
                        !isBelowMinimum -> R.string.zecKeyboard_invalid
                        amountState.currency == RequestCurrency.FIAT -> R.string.request_amount_fiat_minimum
                        else -> R.string.request_amount_minimum
                    }
                ),
                color = ZashiColors.Utility.WarningYellow.utilityOrange700,
                style = ZashiTypography.textSm,
                fontWeight = FontWeight.Medium,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.wrapContentWidth()
            )
        }
    }
}
