package co.electriccoin.zcash.ui.screen.common

import androidx.compose.foundation.layout.fillMaxWidth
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
internal fun MemoByteCounter(used: Int) {
    val limit = Memo.MAX_MEMO_LENGTH_BYTES
    val overLimit = used > limit
    Text(
        text = stringResource(if (overLimit) R.string.memo_over_limit else R.string.memo_bytes_used, used, limit),
        color = if (overLimit) ZashiColors.Inputs.Filled.required else ZashiColors.Inputs.Default.hint,
        textAlign = TextAlign.End,
        style = ZashiTypography.textSm,
        modifier = Modifier.fillMaxWidth().padding(top = ZcashTheme.dimens.spacingTiny)
    )
}
