package co.electriccoin.zcash.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import org.koin.compose.koinInject

class WalletActionOrigin(val entryId: String, val generation: Long, val permits: () -> Boolean)

@Composable
fun rememberWalletActionOrigin(entry: NavBackStackEntry): WalletActionOrigin {
    val access = koinInject<AppAccessSession>()
    val wallet = koinInject<WalletWriteAccess>()
    val visit = rememberScreenVisit(entry)
    val currentGrant by access.grant.collectAsStateWithLifecycle()
    val grant = currentGrant
    val currentGeneration by wallet.version.collectAsStateWithLifecycle()
    val generation = currentGeneration
    return remember(entry.id, visit, grant, generation, access, wallet) {
        WalletActionOrigin(entry.id, generation) {
            visit?.isCurrent() == true && access.permits(grant) && wallet.permits(generation)
        }
    }
}
