package co.electriccoin.zcash.ui.screen.common

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import cash.z.ecc.android.sdk.model.Memo
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.theme.colors.ZashiColors
import co.electriccoin.zcash.ui.design.theme.typography.ZashiTypography

@Composable
internal fun MemoByteCounter(used: Int, focused: Boolean) {
    val limit = Memo.MAX_MEMO_LENGTH_BYTES
    val overLimit = used > limit
    val counter = remember { BringIntoViewRequester() }
    val keyboardHeight = WindowInsets.ime.getBottom(LocalDensity.current)
    LaunchedEffect(focused, keyboardHeight, overLimit) {
        if (focused && keyboardHeight > 0) {
            withFrameNanos { }
            counter.bringIntoView()
        }
    }
    Text(
        text = stringResource(if (overLimit) R.string.memo_over_limit else R.string.memo_bytes_used, used, limit),
        color = if (overLimit) ZashiColors.Inputs.Filled.required else ZashiColors.Inputs.Default.hint,
        textAlign = TextAlign.End,
        style = ZashiTypography.textSm,
        modifier = Modifier.fillMaxWidth()
            .bringIntoViewRequester(counter)
            .padding(top = ZcashTheme.dimens.spacingTiny)
    )
}
