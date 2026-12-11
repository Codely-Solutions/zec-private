package co.electriccoin.zcash.ui.screen.contact

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.captureForegroundAction
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.design.component.ButtonState
import org.koin.compose.koinInject

@Composable
internal fun rememberContactSaveOrigin(entryId: String): () -> Boolean {
    val navigation = koinInject<NavigationRouter>()
    val appAccess = koinInject<AppAccessSession>()
    val wallet = koinInject<WalletWriteAccess>()
    val displayedEntry by navigation.activeEntry.collectAsStateWithLifecycle()
    val displayedGrant by appAccess.grant.collectAsStateWithLifecycle()
    val displayedWallet by wallet.version.collectAsStateWithLifecycle()
    val entry = displayedEntry
    val grant = displayedGrant
    val generation = displayedWallet
    return remember(entryId, entry, grant, generation, appAccess, wallet, navigation) {
        val ownsEntry = navigation.captureForegroundAction(entryId, entry) ?: { false }
        return@remember { ownsEntry() && appAccess.permits(grant) && wallet.permits(generation) }
    }
}

internal fun ButtonState.bindContactAction(permits: () -> Boolean, action: () -> Unit) = copy(
    isEnabled = isEnabled && permits(),
    onClick = { if (permits()) action() },
)
