package co.electriccoin.zcash.ui.screen.advancedsettings

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.electriccoin.zcash.di.koinActivityViewModel
import co.electriccoin.zcash.ui.common.viewmodel.AuthenticationViewModel
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel

@Composable
internal fun AdvancedSettingsScreen() {
    val viewModel = koinViewModel<AdvancedSettingsVM>()
    val state = viewModel.state.collectAsStateWithLifecycle().value
    BackHandler { viewModel.onBack() }
    val auth = koinActivityViewModel<AuthenticationViewModel>()
    AdvancedSettings(
        state = state,
        shortLock = auth.shortLock.collectAsStateWithLifecycle().value,
        onShortLock = auth::setShortLock,
        saveFailed = auth.lockSaveFailed.collectAsStateWithLifecycle().value,
    )
}

@Serializable
data object AdvancedSettingsArgs
