package co.electriccoin.zcash.ui.common.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.AndroidClipboard
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import co.electriccoin.zcash.ui.common.usecase.markWalletCopySensitive

@Composable
internal fun walletClipboard(): Clipboard {
    val system = LocalClipboard.current
    return remember(system) { if (system is AndroidClipboard) WalletClipboard(system) else system }
}

// Selection and text-field copy/cut bypass the wallet's explicit Copy buttons.
private class WalletClipboard(private val system: AndroidClipboard) : AndroidClipboard by system {
    override suspend fun setClipEntry(clipEntry: ClipEntry?) {
        clipEntry?.clipData?.description?.markWalletCopySensitive()
        system.setClipEntry(clipEntry)
    }
}
