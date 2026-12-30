package co.electriccoin.zcash.ui.screen.swap

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import co.electriccoin.zcash.ui.design.component.Spacer
import co.electriccoin.zcash.ui.design.component.ZashiInfoText
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.getValue

@Composable
internal fun ColumnScope.QuoteFooter(error: SwapErrorFooterState?, info: StringResource?) {
    if (error != null) {
        SwapErrorFooter(error)
        Spacer(36.dp)
    } else if (info != null) {
        ZashiInfoText(
            text = info.getValue(),
            textModifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
        )
        Spacer(28.dp)
    } else {
        Spacer(4.dp)
    }
}
