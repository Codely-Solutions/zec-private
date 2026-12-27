package co.electriccoin.zcash.ui.screen.balances.spendable

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.SheetState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.compose.BalancePrivacyIcon
import co.electriccoin.zcash.ui.common.compose.ZashiTooltipBox
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.IconButtonState
import co.electriccoin.zcash.ui.design.component.LottieProgress
import co.electriccoin.zcash.ui.design.component.Spacer
import co.electriccoin.zcash.ui.design.component.ZashiAutoSizeText
import co.electriccoin.zcash.ui.design.component.ZashiButton
import co.electriccoin.zcash.ui.design.component.ZashiCard
import co.electriccoin.zcash.ui.design.component.ZashiFrostedSheetHeader
import co.electriccoin.zcash.ui.design.component.ZashiIconButton
import co.electriccoin.zcash.ui.design.component.ZashiScreenModalBottomSheet
import co.electriccoin.zcash.ui.design.component.rememberScreenModalBottomSheetState
import co.electriccoin.zcash.ui.design.component.rememberZashiFrostState
import co.electriccoin.zcash.ui.design.component.zashiFrostSource
import co.electriccoin.zcash.ui.design.newcomponent.PreviewScreens
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.theme.colors.ZashiColors
import co.electriccoin.zcash.ui.design.theme.typography.ZashiTypography
import co.electriccoin.zcash.ui.design.util.Compose
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.ImageResource
import co.electriccoin.zcash.ui.design.util.getValue
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.design.util.loadingImageRes
import co.electriccoin.zcash.ui.design.theme.balances.LocalBalancesAvailable
import co.electriccoin.zcash.ui.design.util.orHiddenString
import co.electriccoin.zcash.ui.design.util.stringRes
import kotlinx.coroutines.launch
import kotlin.math.ceil

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpendableBalanceView(
    state: SpendableBalanceState?,
    sheetState: SheetState = rememberScreenModalBottomSheetState(),
) {
    ZashiScreenModalBottomSheet(
        state = state,
        sheetState = sheetState,
        dragHandle = null,
        content = { state, contentPadding ->
            BottomSheetContent(state, contentPadding, modifier = Modifier.weight(1f, false))
        },
    )
}

@Composable
fun BottomSheetContent(
    state: SpendableBalanceState,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier
) {
    val visible = LocalBalancesAvailable.current
    val hazeState = rememberZashiFrostState()
    var headerHeight by remember { mutableStateOf(0.dp) }
    Box(modifier = modifier) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .zashiFrostSource(hazeState)
                    .verticalScroll(rememberScrollState())
                    .padding(
                        start = 24.dp,
                        end = 24.dp,
                        top = headerHeight,
                        bottom = contentPadding.calculateBottomPadding()
                    )
        ) {
            Text(
                text = if (visible) state.message.getValue() else stringResource(R.string.private_balance_hidden),
                color = ZashiColors.Text.textTertiary,
                style = ZashiTypography.textMd
            )
            val rows = if (visible) state.rows else emptyList()
            if (rows.isNotEmpty()) Spacer(32.dp)
            rows.forEachIndexed { index, state ->
                if (index != 0) {
                    Spacer(12.dp)
                }
                BalanceActionRow(state)
            }
            state.shieldButton?.takeIf { visible }?.let {
                Spacer(32.dp)
                BalanceShieldButton(it)
            }
            Spacer(36.dp)
            ZashiButton(
                modifier = Modifier.fillMaxWidth(),
                state = if (visible) state.positive else ButtonState(
                    text = stringRes(co.electriccoin.zcash.ui.design.R.string.general_ok),
                    onClick = state.onBack,
                )
            )
        }

        ZashiFrostedSheetHeader(
            hazeState = hazeState,
            modifier = Modifier.align(Alignment.TopCenter),
            onHeightChanged = { headerHeight = it },
            title = {
                Text(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 24.dp, end = 24.dp, bottom = 12.dp),
                    text = state.title.getValue(),
                    color = ZashiColors.Text.textPrimary,
                    style = ZashiTypography.textXl,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center
                )
            }
        )
    }
}

@Composable
private fun BalanceActionRow(state: SpendableBalanceRowState) {
    Row(
        verticalAlignment = Alignment.CenterVertically
    ) {
        BalanceRowLabel(state, Modifier.weight(1f))
        Spacer(12.dp)
        if (state.info == null) {
            BalanceRowIcon(state.icon)
            Spacer(8.dp)
        }
        SelectionContainer {
            Text(
                text =
                    state.value orHiddenString
                        stringRes(co.electriccoin.zcash.ui.design.R.string.general_hideBalancesMost),
                color =
                    if (state.icon is ImageResource.Loading) {
                        ZashiColors.Text.textTertiary
                    } else {
                        ZashiColors.Text.textPrimary
                    },
                style = ZashiTypography.textSm,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
private fun BalanceRowLabel(state: SpendableBalanceRowState, modifier: Modifier) {
    val label = state.title.getValue()
    val info = state.info
    val style = ZashiTypography.textSm
    if (info == null) {
        Text(modifier = modifier, text = label, color = ZashiColors.Text.textTertiary, style = style)
    } else {
        val measurer = rememberTextMeasurer()
        val density = LocalDensity.current
        BoxWithConstraints(modifier) {
            val available = (constraints.maxWidth - with(density) { 48.dp.roundToPx() }).coerceAtLeast(1)
            val measured = measurer.measure(label, style, constraints = Constraints(maxWidth = available))
            // Text's paragraph box fills the wrapping width; keep the help beside its visible lines.
            val labelWidth = ceil((0 until measured.lineCount).maxOf {
                measured.getLineRight(it) - measured.getLineLeft(it)
            }).toInt().coerceIn(1, available)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    modifier = Modifier.width(with(density) { labelWidth.toDp() }),
                    text = label,
                    color = ZashiColors.Text.textTertiary,
                    style = style
                )
                BalanceRowInfo(info)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BalanceRowInfo(info: StringResource) {
    val tooltip = rememberTooltipState(isPersistent = true)
    val scope = rememberCoroutineScope()
    ZashiTooltipBox(
        state = tooltip,
        tooltip = { PlainTooltip { Text(info.getValue(), style = ZashiTypography.textSm) } },
        anchor = {
            ZashiIconButton(
                state = IconButtonState(
                    icon = co.electriccoin.zcash.ui.design.R.drawable.ic_info,
                    contentDescription = stringRes(R.string.private_balance_transparent_help_label),
                    onClick = { scope.launch { tooltip.show() } }
                ),
                iconSize = 20.dp,
                iconTint = ZashiColors.Text.textTertiary
            )
        }
    )
}

@Composable
private fun BalanceRowIcon(icon: ImageResource) {
    when (icon) {
        is ImageResource.ByDrawable -> BalancePrivacyIcon(icon.resource, Modifier.size(20.dp))
        is ImageResource.Layered -> icon.Compose(modifier = Modifier.size(20.dp))
        ImageResource.Loading -> LottieProgress(modifier = Modifier.size(20.dp))
        is ImageResource.DisplayString -> Unit
    }
}

@Composable
private fun BalanceShieldButton(state: SpendableBalanceShieldButtonState) {
    ZashiCard(
        modifier = Modifier.fillMaxWidth(),
        contentPadding =
            PaddingValues(
                horizontal = 20.dp,
                vertical = 12.dp
            ),
        borderColor = ZashiColors.Surfaces.strokeSecondary
    ) {
        Row {
            Column(
                modifier = Modifier.weight(1f),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ZashiAutoSizeText(
                        text = stringResource(R.string.smartBanner_help_shield_transparent),
                        color = ZashiColors.Text.textPrimary,
                        style = ZashiTypography.textMd,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1
                    )
                    Spacer(4.dp)
                    BalancePrivacyIcon(R.drawable.ic_transparent_small)
                }
                Spacer(4.dp)
                ZashiAutoSizeText(
                    text =
                        stringRes(state.amount)
                            orHiddenString
                            stringRes(co.electriccoin.zcash.ui.design.R.string.general_hideBalancesMost),
                    color = ZashiColors.Text.textPrimary,
                    style = ZashiTypography.textXl,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            }
            Spacer(8.dp)
            ZashiButton(
                state =
                    ButtonState(
                        text = stringRes(R.string.smartBanner_content_shield_button),
                        isEnabled = state.isEnabled,
                        onClick = state.onShieldClick,
                        hapticFeedbackType = HapticFeedbackType.Confirm
                    )
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@PreviewScreens
@Composable
private fun Preview() =
    ZcashTheme {
        SpendableBalanceView(
            state =
                SpendableBalanceState(
                    title = stringRes("Title"),
                    message = stringRes("Subtitle"),
                    positive =
                        ButtonState(
                            text = stringRes("Positive")
                        ),
                    onBack = {},
                    rows =
                        listOf(
                            SpendableBalanceRowState(
                                title = stringRes("Row"),
                                icon = loadingImageRes(),
                                value = stringRes("Value")
                            ),
                            SpendableBalanceRowState(
                                title = stringRes("Row"),
                                icon = imageRes(R.drawable.ic_balance_shield),
                                value = stringRes("Value")
                            )
                        ),
                    shieldButton =
                        SpendableBalanceShieldButtonState(
                            amount = Zatoshi(10000),
                            onShieldClick = {}
                        )
                )
        )
    }
