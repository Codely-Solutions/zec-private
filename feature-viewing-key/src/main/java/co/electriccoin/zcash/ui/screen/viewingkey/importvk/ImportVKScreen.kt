package co.electriccoin.zcash.ui.screen.viewingkey.importvk

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.AndroidClipboard
import androidx.compose.ui.platform.LocalClipboard
import co.electriccoin.zcash.ui.common.usecase.PasteOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.electriccoin.zcash.ui.common.compose.SecureScreen
import co.electriccoin.zcash.ui.design.component.ZashiConfirmationBottomSheet
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel

@Composable
internal fun ImportVKScreen() {
    SecureScreen()
    val vm = koinViewModel<ImportVKVM>()
    val state by vm.state.collectAsStateWithLifecycle()
    val invalidKeySheet by vm.invalidKeySheet.collectAsStateWithLifecycle()
    BackHandler { state.onBack() }
    val clipboard = LocalClipboard.current
    val fieldClipboard = remember(vm, clipboard) {
        if (clipboard is AndroidClipboard) ImportClipboard(clipboard, vm::onClipRead) else clipboard
    }
    CompositionLocalProvider(LocalClipboard provides fieldClipboard) { ImportVKView(state) }
    ZashiConfirmationBottomSheet(invalidKeySheet)
}

/**
 * The screen that takes the full viewing key to import, pasted or typed. Like every route of the
 * flow it carries no key: routes are saved into the instance state, so the key lives only in
 * [co.electriccoin.zcash.ui.common.repository.ViewOnlyPendingImportRepository] and the view models.
 */
@Serializable
data object ImportVKArgs


// Observe only reads requested by the field. An IME can insert arbitrary text without reading a clip here.
internal class ImportClipboard(
    private val delegate: AndroidClipboard,
    private val onRead: (PasteOwner?) -> Unit,
) : AndroidClipboard by delegate {
    override suspend fun getClipEntry(): ClipEntry? = delegate.getClipEntry().also { entry ->
        onRead(entry?.clipData?.let { PasteOwner.fromClip(it) })
    }
}
