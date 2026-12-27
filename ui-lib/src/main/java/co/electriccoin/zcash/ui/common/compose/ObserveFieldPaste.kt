package co.electriccoin.zcash.ui.common.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.AndroidClipboard
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import co.electriccoin.zcash.ui.common.usecase.PasteOwner
import co.electriccoin.zcash.ui.design.component.PendingFieldPaste

/** Match one field edit to a clip requested by Compose. Never infer a paste from typed or IME text. */
class FieldPaste {
    private var pending: PasteOwner? = null

    fun onRead(owner: PasteOwner?) {
        pending = owner
    }

    internal fun matches(value: String) = pending?.matchesText(value) == true

    fun take(value: String): PasteOwner? {
        val owner = pending
        pending = null
        return owner?.takeIf { it.matchesText(value) }
    }
}

@Composable
fun ObserveFieldPaste(paste: FieldPaste, content: @Composable () -> Unit) {
    val clipboard = LocalClipboard.current
    val field = remember(paste, clipboard) {
        if (clipboard is AndroidClipboard) FieldClipboard(clipboard, paste) else clipboard
    }
    DisposableEffect(field) { onDispose { paste.onRead(null) } }
    CompositionLocalProvider(LocalClipboard provides field, content = content)
}

internal class FieldClipboard(
    private val delegate: AndroidClipboard,
    private val paste: FieldPaste,
) : AndroidClipboard by delegate, PendingFieldPaste {
    override fun matchesPendingPaste(value: String) = paste.matches(value)

    override suspend fun getClipEntry(): ClipEntry? = delegate.getClipEntry().also { entry ->
        paste.onRead(entry?.clipData?.let { PasteOwner.fromClip(it) })
    }
}
