package co.electriccoin.zcash.ui.screen.scan

import android.content.Context
import androidx.compose.material3.SnackbarHostState
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.util.SettingsUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal fun openScannerSettings(context: Context, scope: CoroutineScope, snackbar: SnackbarHostState) {
    if (!SettingsUtil.openAppSettings(context)) {
        scope.launch { snackbar.showSnackbar(context.getString(R.string.scan_settings_open_failed)) }
    }
}
