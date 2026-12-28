package co.electriccoin.zcash.ui.screen.home

import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import co.electriccoin.zcash.ui.design.component.LocalZashiCircularProgressIndicatorColors
import co.electriccoin.zcash.ui.design.component.ZashiCircularProgressIndicatorByPercent
import co.electriccoin.zcash.ui.design.component.ZashiCircularProgressIndicatorDefaults

// Active scans can reach the end of the SDK estimate before the last blocks are scanned.
private const val ROUND_TO_COMPLETE = 99.95f

internal fun Float.activeScanPercent(): Float? = takeIf { it >= 0f && it < ROUND_TO_COMPLETE }

@Composable
internal fun WalletScanIndicator(percent: Float?) {
    if (percent != null) {
        ZashiCircularProgressIndicatorByPercent(modifier = Modifier.size(20.dp), progressPercent = percent)
    } else {
        val colors =
            LocalZashiCircularProgressIndicatorColors.current
                ?: ZashiCircularProgressIndicatorDefaults.colors()
        CircularProgressIndicator(
            modifier = Modifier.size(20.dp),
            color = colors.progressColor,
            trackColor = colors.trackColor,
            strokeWidth = 3.dp,
        )
    }
}
