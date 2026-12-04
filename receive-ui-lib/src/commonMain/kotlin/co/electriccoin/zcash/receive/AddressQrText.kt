package co.electriccoin.zcash.receive

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign

@Composable
fun AddressQrText(
    address: String,
    abbreviate: Boolean,
    style: TextStyle,
    onCopy: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    BasicText(
        text = if (expanded || !abbreviate) address else compactAddress(address),
        style = style.copy(fontFamily = FontFamily.Monospace, textAlign = TextAlign.Center),
        maxLines = if (expanded) Int.MAX_VALUE else 2,
        modifier =
            modifier
                .animateContentSize()
                .combinedClickable(
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() },
                    onClick = { expanded = !expanded },
                    onLongClick = { onCopy(address) },
                ),
    )
}
