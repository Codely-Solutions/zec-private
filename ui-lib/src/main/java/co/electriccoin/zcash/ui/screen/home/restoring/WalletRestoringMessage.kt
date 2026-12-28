package co.electriccoin.zcash.ui.screen.home.restoring

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.component.BlankSurface
import co.electriccoin.zcash.ui.design.newcomponent.PreviewScreens
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.theme.balances.LocalBalancesAvailable
import co.electriccoin.zcash.ui.screen.home.HomeMessageState
import co.electriccoin.zcash.ui.screen.home.HomeMessageWrapper
import co.electriccoin.zcash.ui.screen.home.WalletScanIndicator
import co.electriccoin.zcash.ui.screen.home.activeScanPercent

@Suppress("ModifierNaming")
@Composable
fun WalletRestoringMessage(
    contentPadding: PaddingValues,
    state: WalletRestoringMessageState,
    innerModifier: Modifier = Modifier,
) {
    val percent = state.progress.activeScanPercent()
    HomeMessageWrapper(
        innerModifier = innerModifier,
        contentPadding = contentPadding,
        onClick = state.onClick,
        start = { WalletScanIndicator(percent) },
        title = {
            Text(
                text =
                    if (percent == null) {
                        stringResource(R.string.walletStatus_restoringWallet)
                    } else {
                        stringResource(R.string.smartBanner_content_restore_title, percent)
                    },
            )
        },
        subtitle = {
            Text(
                text =
                    if (LocalBalancesAvailable.current && state.isSpendable) {
                        stringResource(R.string.private_restore_funds_available)
                    } else {
                        stringResource(R.string.smartBanner_content_restore_info)
                    },
            )
        },
        end = null
    )
}

class WalletRestoringMessageState(
    val isSpendable: Boolean,
    val progress: Float,
    val onClick: () -> Unit
) : HomeMessageState

@PreviewScreens
@Composable
private fun Preview() =
    ZcashTheme {
        val progress by animateFloatAsState(50f, label = "progress", animationSpec = tween(10000))

        BlankSurface {
            WalletRestoringMessage(
                contentPadding = PaddingValues(16.dp),
                state =
                    WalletRestoringMessageState(
                        isSpendable = false,
                        progress = progress,
                        onClick = {}
                    )
            )
        }
    }
