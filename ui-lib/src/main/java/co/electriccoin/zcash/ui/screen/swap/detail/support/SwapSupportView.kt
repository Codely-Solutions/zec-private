package co.electriccoin.zcash.ui.screen.swap.detail.support

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import co.electriccoin.zcash.ui.design.component.ButtonStyle
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.Spacer
import co.electriccoin.zcash.ui.design.component.ZashiButton
import co.electriccoin.zcash.ui.design.component.ZashiScreenModalBottomSheet
import co.electriccoin.zcash.ui.design.newcomponent.PreviewScreens
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.theme.balances.LocalBalancesAvailable
import co.electriccoin.zcash.ui.design.theme.colors.ZashiColors
import co.electriccoin.zcash.ui.design.theme.typography.ZashiTypography
import co.electriccoin.zcash.ui.design.util.getValue
import co.electriccoin.zcash.ui.design.util.stringRes

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SwapSupportView(state: SwapSupportState?) {
    ZashiScreenModalBottomSheet(
        state = state,
        content = { state, contentPadding ->
            Content(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .weight(1f, false),
                state = state,
                contentPadding = contentPadding
            )
        }
    )
}

@Composable
private fun Content(
    state: SwapSupportState,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier
) {
    Column(
        modifier =
            modifier
                .verticalScroll(rememberScrollState())
                .padding(
                    start = 24.dp,
                    end = 24.dp,
                    bottom = contentPadding.calculateBottomPadding()
                ),
        horizontalAlignment = Alignment.Start
    ) {
        Text(
            text = state.title.getValue(),
            style = ZashiTypography.header6,
            fontWeight = FontWeight.SemiBold,
            color = ZashiColors.Text.textPrimary,
            textAlign = TextAlign.Start
        )
        Spacer(12.dp)
        val visible = LocalBalancesAvailable.current
        val instructions = if (visible) R.string.swap_help_paste else R.string.swap_help_hidden
        Text(
            text = stringRes(instructions).getValue() + " " + state.message.getValue(),
            style = ZashiTypography.textSm,
            color = ZashiColors.Text.textTertiary,
            textAlign = TextAlign.Start
        )
        if (state.failed) {
            Spacer(8.dp)
            Text(
                text = stringRes(R.string.private_swap_report_failed).getValue(),
                style = ZashiTypography.textSm,
                color = ZashiColors.Text.textPrimary,
            )
        }
        Spacer(20.dp)
        val enabled = state.reportIssueButton.isEnabled
        if (visible) {
            ZashiButton(
                modifier = Modifier.fillMaxWidth(),
                state = ButtonState(
                    text = stringRes(R.string.swap_help_copy),
                    style = ButtonStyle.SECONDARY,
                    isEnabled = enabled,
                    onClick = state.copyAddress,
                ),
            )
            Spacer(8.dp)
        }
        ZashiButton(
            modifier = Modifier.fillMaxWidth(),
            state = ButtonState(
                text = stringRes(R.string.swap_help_open),
                isEnabled = enabled,
                onClick = state.openSupport,
            ),
        )
        if (visible) {
            Spacer(12.dp)
            Text(
                text = stringRes(R.string.swap_help_export).getValue(),
                style = ZashiTypography.textSm,
                color = ZashiColors.Text.textTertiary,
            )
            ZashiButton(
                modifier = Modifier.fillMaxWidth(),
                state = state.reportIssueButton.copy(style = ButtonStyle.TERTIARY, isLoading = false),
            )
        }
    }
}

@PreviewScreens
@Composable
private fun Preview() =
    ZcashTheme {
        Content(
            swapHelpPreviewState(),
            PaddingValues(horizontal = 0.dp, vertical = 16.dp)
        )
    }

private fun swapHelpPreviewState() =
    SwapSupportState(
        title = stringRes(R.string.reportSwap_title),
        message = stringRes(R.string.reportSwap_msg),
        reportIssueButton = ButtonState(text = stringRes(R.string.reportSwap_report), onClick = {}),
        failed = false,
        copyAddress = {},
        openSupport = {},
        onBack = {},
    )
