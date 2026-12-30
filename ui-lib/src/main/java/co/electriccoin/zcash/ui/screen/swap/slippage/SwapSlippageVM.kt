package co.electriccoin.zcash.ui.screen.swap.slippage

import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.ViewModel
import cash.z.ecc.android.sdk.model.FiatCurrency
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.SWAP_SLIPPAGE_RANGE
import co.electriccoin.zcash.ui.common.model.SwapMode.EXACT_INPUT
import co.electriccoin.zcash.ui.common.model.SwapMode.EXACT_OUTPUT
import co.electriccoin.zcash.ui.common.model.SwapMode.FLEX_INPUT
import co.electriccoin.zcash.ui.common.model.toSwapSlippageBpsOrNull
import co.electriccoin.zcash.ui.common.repository.DEFAULT_SLIPPAGE
import co.electriccoin.zcash.ui.common.usecase.NavigateToSlippageUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.ZashiDisclaimerState
import co.electriccoin.zcash.ui.design.util.StringResourceColor
import co.electriccoin.zcash.ui.design.util.StyledStringStyle
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.stringResByDynamicCurrencyNumber
import co.electriccoin.zcash.ui.design.util.stringResByNumber
import co.electriccoin.zcash.ui.design.util.styledStringResource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.math.BigDecimal
import java.math.MathContext

class SwapSlippageVM(
    private val args: SwapSlippageArgs,
    private val navigateToSlippage: NavigateToSlippageUseCase,
) : ViewModel() {
    internal val requests get() = navigateToSlippage.requests

    private val fiatAmount = args.fiatAmount?.toBigDecimal()

    private val selection = MutableStateFlow(createState(args.currentSlippage.toBigDecimal()))
    val state: StateFlow<SwapSlippageState> = selection.asStateFlow()

    private fun createState(amount: BigDecimal?) =
        SwapSlippageState(
            picker = SlippagePickerState(amount = amount, onAmountChange = ::onSlippageChanged),
            info = createSlippageInfoState(amount),
            warning = createWarning(amount),
            primary = ButtonState(
                text = stringRes(co.electriccoin.zcash.ui.design.R.string.general_confirm),
                isEnabled = amount?.toSwapSlippageBpsOrNull() != null,
                onClick = { onConfirmClick(amount) }
            ),
            onBack = ::onBack,
        )

    private fun createWarning(amount: BigDecimal?): ZashiDisclaimerState? {
        if (amount == null || amount >= DEFAULT_SLIPPAGE) return null
        val style = StyledStringStyle(color = StringResourceColor.WARNING, fontWeight = FontWeight.Bold)
        return ZashiDisclaimerState.warning(
            styledStringResource(
                R.string.swap_slippage_low_warning,
                StyledStringStyle(StringResourceColor.WARNING),
                styledStringResource(R.string.swap_slippage_low_warning_1, style, DEFAULT_SLIPPAGE),
                styledStringResource(R.string.swap_slippage_low_warning_2, style, DEFAULT_SLIPPAGE)
            )
        )
    }

    @Suppress("MagicNumber")
    private fun createSlippageInfoState(percent: BigDecimal?): SwapSlippageInfoState? {
        if (percent == null) return null
        val percentString = stringResByNumber(percent, minDecimals = 0) + stringRes("%")
        val result =
            when {
                percent > SWAP_SLIPPAGE_RANGE.endInclusive -> {
                    stringRes(R.string.swap_slippage_max_threshold)
                }

                percent.toSwapSlippageBpsOrNull() == null -> stringRes(R.string.private_swap_slippage_precision)

                fiatAmount == null -> {
                    when (args.mode) {
                        EXACT_INPUT,
                        FLEX_INPUT -> stringRes(R.string.swap_slippage_info, percentString)

                        EXACT_OUTPUT -> stringRes(R.string.pay_slippage_info, percentString)
                    }
                }

                else -> {
                    val slippageFiat =
                        fiatAmount.multiply(
                            percent.divide(BigDecimal(100), MathContext.DECIMAL128),
                            MathContext.DECIMAL128
                        )

                    val slippageFiatString = stringResByDynamicCurrencyNumber(slippageFiat, FiatCurrency.USD.symbol)
                    val infoString = percentString + stringRes(" (") + slippageFiatString + stringRes(")")
                    when (args.mode) {
                        EXACT_INPUT, FLEX_INPUT -> stringRes(R.string.swap_slippage_info, infoString)
                        EXACT_OUTPUT -> stringRes(R.string.pay_slippage_info, infoString)
                    }
                }
            }

        return SwapSlippageInfoState(
            title = result,
            additional = stringRes(R.string.swapAndPay_slippageWarn).takeIf { args.mode == EXACT_OUTPUT },
            mode =
                when {
                    percent <= BigDecimal("2") -> SwapSlippageInfoState.Mode.LOW
                    percent <= BigDecimal("3") -> SwapSlippageInfoState.Mode.MEDIUM
                    else -> SwapSlippageInfoState.Mode.HIGH
                }
        )
    }

    private fun onSlippageChanged(new: BigDecimal?) {
        selection.value = createState(new)
    }

    private fun onConfirmClick(amount: BigDecimal?) {
        if (amount == null || amount != state.value.picker.amount || amount.toSwapSlippageBpsOrNull() == null) return
        navigateToSlippage.onSelected(amount, args)
    }

    private fun onBack() {
        navigateToSlippage.onSelectionCancelled(args)
    }
}
