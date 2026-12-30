package co.electriccoin.zcash.ui.common.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import co.electriccoin.zcash.ui.common.extension.WalletContent

// Modal sheets have their own window outside the activity's autofill boundary.
@Composable
internal fun PrivateSheetField(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val current = rememberUpdatedState(content)
    AndroidView(
        modifier = modifier,
        factory = { context ->
            WalletContent(context).apply {
                contentView.setContent { current.value() }
            }
        }
    )
}
