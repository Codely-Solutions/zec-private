package co.electriccoin.zcash.ui.screen.restore.tor

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.CheckboxState
import co.electriccoin.zcash.ui.design.component.Spacer
import co.electriccoin.zcash.ui.design.component.ZashiButton
import co.electriccoin.zcash.ui.design.component.ZashiButtonDefaults
import co.electriccoin.zcash.ui.design.component.ZashiFrostedSheetHeader
import co.electriccoin.zcash.ui.design.component.ZashiScreenModalBottomSheet
import co.electriccoin.zcash.ui.design.component.rememberZashiFrostState
import co.electriccoin.zcash.ui.design.component.rememberScreenModalBottomSheetState
import co.electriccoin.zcash.ui.design.component.zashiFrostSource
import co.electriccoin.zcash.ui.design.newcomponent.PreviewScreens
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.theme.colors.ZashiColors
import co.electriccoin.zcash.ui.design.theme.dimensions.ZashiDimensions
import co.electriccoin.zcash.ui.design.theme.typography.ZashiTypography
import co.electriccoin.zcash.ui.design.util.getValue
import co.electriccoin.zcash.ui.design.util.stringRes

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun rememberRestoreTorSheetState(canDismiss: () -> Boolean): SheetState {
    val liveCanDismiss by rememberUpdatedState(canDismiss)
    return rememberScreenModalBottomSheetState(
        confirmValueChange = { value -> value != SheetValue.Hidden || liveCanDismiss() },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RestoreTorView(
    state: RestoreTorState?,
    canDismiss: () -> Boolean = { state?.primary?.isLoading != true },
    sheet: SheetState = rememberRestoreTorSheetState(canDismiss),
    reopenRequest: Long = 0,
) {
    LaunchedEffect(reopenRequest) {
        if (reopenRequest > 0 && sheet.targetValue == SheetValue.Hidden) sheet.show()
    }
    val dismissalEnabled = state?.primary?.isLoading != true
    ZashiScreenModalBottomSheet(
        state = state,
        sheetState = sheet,
        sheetGesturesEnabled = dismissalEnabled,
        properties = ModalBottomSheetProperties(
            shouldDismissOnBackPress = dismissalEnabled,
            shouldDismissOnClickOutside = dismissalEnabled,
        ),
        dragHandle = null,
        content = { state, contentPadding ->
            val startRestore = {
                if (sheet.currentValue == SheetValue.Expanded && sheet.targetValue == SheetValue.Expanded) {
                    state.primary.onClick()
                }
            }
            Content(
                modifier = Modifier.weight(1f, false),
                state = state.copy(primary = state.primary.copy(onClick = startRestore)),
                contentPadding = contentPadding
            )
        }
    )
}

@Composable
private fun Content(
    state: RestoreTorState,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier
) {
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
                stringResource(R.string.torSettingsSheet_msg),
                style = ZashiTypography.textSm,
                color = ZashiColors.Text.textTertiary
            )
            Spacer(24.dp)
            Switch(state.checkbox, isEnabled = !state.primary.isLoading)
            Spacer(36.dp)
            ZashiButton(
                modifier = Modifier.fillMaxWidth(),
                defaultPrimaryColors = ZashiButtonDefaults.tertiaryColors(),
                state = state.secondary,
            )
            Spacer(8.dp)
            ZashiButton(
                modifier = Modifier.fillMaxWidth().testTag(RestoreTorTags.RESTORE_BTN),
                state = state.primary
            )
        }

        ZashiFrostedSheetHeader(
            hazeState = hazeState,
            modifier = Modifier.align(Alignment.TopCenter),
            onHeightChanged = { headerHeight = it },
            title = {
                Column(
                    modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp)
                ) {
                    Image(
                        painter = painterResource(R.drawable.ic_restore_tor_info),
                        contentDescription = null
                    )
                    Spacer(12.dp)
                    Text(
                        stringResource(R.string.torSettingsSheet_title),
                        style = ZashiTypography.header6,
                        color = ZashiColors.Text.textPrimary,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        )
    }
}

@Suppress("MagicNumber")
@Composable
private fun Switch(state: CheckboxState, isEnabled: Boolean) {
    val borderColor by animateColorAsState(
        if (state.isChecked) {
            ZashiColors.Utility.Gray.utilityGray900
        } else {
            ZashiColors.Surfaces.strokeSecondary
        }
    )

    val shape = RoundedCornerShape(ZashiDimensions.Radius.radiusXl)
    Surface(
        modifier = Modifier.clip(shape).toggleable(
            value = state.isChecked,
            enabled = isEnabled,
            role = Role.Switch,
            onValueChange = { state.onClick() },
        ),
        border = BorderStroke(1.dp, borderColor),
        shape = shape,
    ) {
        Row(
            modifier = Modifier.padding(20.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = state.title.getValue(),
                    style = ZashiTypography.textMd,
                    color = ZashiColors.Text.textPrimary,
                    fontWeight = FontWeight.SemiBold
                )
                state.subtitle?.let {
                    Spacer(2.dp)
                    Text(
                        text = it.getValue(),
                        style = ZashiTypography.textXs,
                        color = ZashiColors.Text.textTertiary
                    )
                }
            }
            Spacer(22.dp)
            val switchColor by animateColorAsState(
                if (state.isChecked) {
                    ZashiColors.Accents.green
                } else {
                    ZashiColors.Utility.Gray.utilityGray200
                }
            )
            val offset by animateDpAsState(if (state.isChecked) 21.dp else 0.dp)
            Surface(
                modifier =
                    Modifier
                        .width(64.dp)
                        .height(28.dp),
                color = switchColor,
                shape = CircleShape,
            ) {
                Box(
                    modifier = Modifier.padding(2.dp)
                ) {
                    Box(
                        modifier =
                            Modifier
                                .offset(x = offset)
                                .width(39.dp)
                                .height(24.dp)
                                .clip(CircleShape)
                                .background(ZashiColors.Surfaces.bgPrimary)
                    )
                }
            }
        }
    }
}

@PreviewScreens
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Preview() =
    ZcashTheme {
        var isChecked by remember { mutableStateOf(true) }

        RestoreTorView(
            state =
                RestoreTorState(
                    checkbox =
                        CheckboxState(
                            title = stringRes(stringResource(R.string.torSettingsSheet_title)),
                            subtitle = stringRes(stringResource(R.string.torSettingsSheet_desc)),
                            isChecked = isChecked,
                            onClick = { isChecked = !isChecked }
                        ),
                    secondary = ButtonState(stringRes(co.electriccoin.zcash.ui.design.R.string.general_cancel)),
                    primary = ButtonState(stringRes(R.string.root_existingWallet_restore)),
                    onBack = { }
                )
        )
    }
