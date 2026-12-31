package co.electriccoin.zcash.receive

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp

@Composable
fun AddressQrText(
    address: String,
    abbreviate: Boolean,
    style: TextStyle,
    onCopy: ((String) -> Unit)?,
    showLabel: String,
    hideLabel: String,
    copyLabel: String?,
    modifier: Modifier = Modifier,
) {
    val compact = if (abbreviate) compactAddress(address) else address
    val canExpand = compact != address
    var expanded by remember(address) { mutableStateOf(false) }
    val action = if (expanded) hideLabel else showLabel
    val copy = onCopy?.let { action -> { action(address) } }
    val reveal = remember { BringIntoViewRequester() }
    LaunchedEffect(expanded) {
        if (expanded) reveal.bringIntoView()
    }
    val gestures = if (canExpand) {
        Modifier.combinedClickable(
            indication = null,
            interactionSource = remember { MutableInteractionSource() },
            onClickLabel = action,
            onClick = { expanded = !expanded },
            onLongClickLabel = copyLabel,
            onLongClick = copy,
        )
    } else if (copy == null) {
        Modifier
    } else {
        Modifier.pointerInput(address, onCopy) { detectTapGestures(onLongPress = { copy() }) }
            .semantics(mergeDescendants = true) {
                onLongClick(copyLabel) {
                    copy()
                    true
                }
            }
    }
    Column(
        modifier = modifier.bringIntoViewRequester(reveal).then(gestures),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BasicText(
            text = if (expanded) address else compact,
            style = style.copy(fontFamily = FontFamily.Monospace, textAlign = TextAlign.Center),
        )
        if (canExpand) {
            BasicText(
                text = action,
                style = style.copy(textDecoration = TextDecoration.Underline),
                modifier = Modifier.padding(vertical = 8.dp),
            )
        }
    }
}
