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
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.text.AnnotatedString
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
import co.electriccoin.zcash.ui.design.util.getString
import co.electriccoin.zcash.ui.design.util.stringResByNumber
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

        val conversion = (state.exchangeRateState as? ExchangeRateState.Data)?.currencyConversion
        val amount = state.request.amountState
        val estimate = amount.roundedFiatEstimate(conversion)
        if (estimate != null && conversion != null) {
            val code = conversion.fiatCurrency.code
            val value = stringResByNumber(estimate).getString(LocalContext.current)
            Text(
                text = if (estimate.signum() == 0) {
                    stringResource(R.string.request_fiat_under_cent, code)
                } else {
                    stringResource(R.string.request_fiat_rounded, value, code)
                },
                modifier = Modifier.padding(horizontal = ZcashTheme.dimens.screenHorizontalSpacingRegular)
                    .heightIn(min = 48.dp).wrapContentHeight(),
                style = ZashiTypography.textSm,
                color = ZashiColors.Text.textSecondary,
            )
        } else {
            InvalidAmountView(amount, amount.isBelowMinimum(conversion), amount.exceedsLimit(conversion))
        }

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

        state.onStartZecAmount?.let { startZecAmount ->
            TextButton(onClick = startZecAmount) {
                Text(stringResource(R.string.request_start_new_zec_amount))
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
                    append(state.request.amountState.amount)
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

        val conversion = state.exchangeRateState.currencyConversion
        if (conversion == null) {
            Text(
                text = stringResource(R.string.request_fiat_rate_unavailable),
                style = ZashiTypography.textMd,
                color = ZashiColors.Text.textTertiary,
            )
            return@Column
        }

        if (state.request.amountState.exceedsLimit(conversion)) return@Column
        val ticker = state.zcashCurrency.localizedName(context)
        val confirmedAmount = state.request.amountState.validZecAmount(conversion)
        val zecText = buildAnnotatedString {
            withStyle(style = SpanStyle(color = ZashiColors.Text.textPrimary)) {
                append(confirmedAmount?.formatRequestZec(context) ?: "—")
            }
            withStyle(style = SpanStyle(color = ZashiColors.Text.textQuaternary)) {
                append(" $ticker")
            }
        }
        RequestConversion(zecText, ticker, onFiatPreferenceSwitch)
    }
}

@Composable
private fun RequestAmountWithMainZecView(
    state: RequestState.Amount,
    onFiatPreferenceSwitch: () -> Unit,
    modifier: Modifier = Modifier,
) {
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

        val rate = state.exchangeRateState.currencyConversion
        if (rate == null) {
            Text(
                text = stringResource(R.string.request_fiat_rate_unavailable),
                style = ZashiTypography.textMd,
                color = ZashiColors.Text.textTertiary,
            )
            return@Column
        }
        if (state.request.amountState.exceedsLimit(rate)) return@Column
        val currency = state.exchangeRateState.expectedCurrency
        val fiatText = buildAnnotatedString {
            withStyle(style = SpanStyle(color = ZashiColors.Text.textQuaternary)) {
                append(currency.symbol)
                append(" ")
            }
            withStyle(style = SpanStyle(color = ZashiColors.Text.textPrimary)) {
                append(state.request.amountState.toFiatString(LocalContext.current, rate))
            }
        }
        RequestConversion(fiatText, currency.code, onFiatPreferenceSwitch)
    }
}

@Composable
private fun RequestConversion(text: AnnotatedString, currency: String, onSwitch: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        AutoSizingText(
            text = text,
            modifier = Modifier.weight(1f, fill = false),
            style = ZashiTypography.textLg.copy(fontWeight = FontWeight.Medium)
        )
        IconButton(onClick = onSwitch) {
            Image(
                painter = painterResource(id = R.drawable.ic_switch),
                contentDescription = stringResource(R.string.request_switch_currency, currency),
            )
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
    exceedsLimit: Boolean,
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
        if (exceedsLimit || isBelowMinimum) {
            Image(
                painter = painterResource(id = R.drawable.ic_alert_outline),
                contentDescription = null
            )

            Spacer(modifier = Modifier.width(8.dp))

            Text(
                text = stringResource(
                    id = when {
                        amountState.isValid == false && '.' !in amountState.amount -> R.string.request_length_limit
                        amountState.isValid == false -> R.string.request_decimal_limit
                        exceedsLimit -> R.string.request_supply_limit
                        amountState.currency == RequestCurrency.FIAT -> R.string.request_fiat_below_minimum
                        else -> R.string.zecKeyboard_invalid
                    },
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
