package co.electriccoin.zcash.ui.screen.tor.settings

import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.component.BlankSurface
import co.electriccoin.zcash.ui.design.component.ZashiBaseSettingsOptIn
import co.electriccoin.zcash.ui.design.component.ZashiButton
import co.electriccoin.zcash.ui.design.component.ZashiButtonDefaults
import co.electriccoin.zcash.ui.design.newcomponent.PreviewScreens
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.theme.colors.ZashiColors
import co.electriccoin.zcash.ui.design.theme.typography.ZashiTypography
import co.electriccoin.zcash.ui.screen.exchangerate.settings.Option

@Composable
internal fun TorRestartRequiredView(onOpenSettings: () -> Boolean) {
    var failed by remember { mutableStateOf(false) }
    BlankSurface(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = stringResource(R.string.tor_protection_restart_title),
                style = ZashiTypography.header6,
                color = ZashiColors.Text.textPrimary,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = stringResource(
                    if (failed) R.string.tor_protection_manual_restart else R.string.tor_protection_restart_message
                ),
                style = ZashiTypography.textSm,
                color = ZashiColors.Text.textPrimary,
            )
            Spacer(Modifier.height(24.dp))
            ZashiButton(
                text = stringResource(R.string.tor_protection_open_android_settings),
                modifier = Modifier.fillMaxWidth(),
                onClick = { failed = !onOpenSettings() },
                colors = ZashiButtonDefaults.primaryColors(),
            )
        }
    }
}

@Composable
fun TorSettingsView(state: TorSettingsState) {
    var isOptInSelected by remember(state.isOptedIn) { mutableStateOf(state.isOptedIn) }

    val selected = state.saving ?: isOptInSelected
    ZashiBaseSettingsOptIn(
        header = stringResource(R.string.torSetup_title),
        image = R.drawable.ic_tor_settings,
        onDismiss = state.onDismiss,
        info = null,
        content = {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.tor_settings_subtitle),
                style = ZashiTypography.textSm,
                color = ZashiColors.Text.textTertiary,
            )
            Spacer(modifier = Modifier.height(24.dp))
            Column(Modifier.selectableGroup()) {
                Option(
                    modifier = Modifier.fillMaxWidth(),
                    isChecked = selected == true,
                    enabled = state.saving == null,
                    title = stringResource(R.string.torSetup_ccSheet_enable),
                    subtitle = stringResource(R.string.torSetup_enableDesc),
                    onClick = { isOptInSelected = true }
                )
                Spacer(modifier = Modifier.height(12.dp))
                Option(
                    modifier = Modifier.fillMaxWidth(),
                    isChecked = selected == false,
                    enabled = state.saving == null,
                    title = stringResource(R.string.currencyConversion_learnMoreOptionDisable),
                    subtitle = stringResource(R.string.tor_conversion_exception),
                    onClick = { isOptInSelected = false }
                )
            }
        },
        footer = {
            ZashiButton(
                text = stringResource(
                    if (state.saving != null) R.string.choose_server_saving else R.string.currencyConversion_saveBtn
                ),
                modifier = Modifier.fillMaxWidth(),
                onClick = { isOptInSelected?.let(state.onSaveClick) },
                enabled = state.saving == null && isOptInSelected != null && isOptInSelected != state.isOptedIn,
                colors = ZashiButtonDefaults.primaryColors(),
                hapticFeedbackType = HapticFeedbackType.Confirm
            )
        },
    )
}

@PreviewScreens
@Composable
private fun SettingsExchangeRateOptInPreview() =
    ZcashTheme {
        BlankSurface {
            TorSettingsView(
                state =
                    TorSettingsState(
                        isOptedIn = true,
                        onSaveClick = {},
                        onDismiss = {}
                    )
            )
        }
    }
