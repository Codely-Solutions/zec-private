package co.electriccoin.zcash.ui.screen.common

import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import co.electriccoin.zcash.ui.design.R
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.util.stringRes

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun <T : Any> WalletInfoWhileLoading(
    state: T?,
    onBack: () -> Unit,
    content: @Composable (T) -> Unit,
) {
    if (state == null) {
        ZodlInfoBottomSheetView(
            onBack = onBack,
            primaryButton = ButtonState(text = stringRes(R.string.general_close), onClick = onBack),
        ) {
            CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally).size(24.dp))
        }
    } else {
        content(state)
    }
}
