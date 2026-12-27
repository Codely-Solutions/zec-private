package co.electriccoin.zcash.ui.common.compose

import androidx.annotation.DrawableRes
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import co.electriccoin.zcash.ui.design.theme.colors.ZashiColors

@Composable
internal fun BalancePrivacyIcon(@DrawableRes drawable: Int, modifier: Modifier = Modifier) {
    Icon(
        painter = painterResource(drawable),
        contentDescription = null,
        modifier = modifier,
        tint = ZashiColors.Text.textPrimary,
    )
}
