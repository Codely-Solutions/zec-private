package co.electriccoin.zcash.ui.screen.contact

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.rememberScreenVisit
import org.koin.compose.koinInject

class ContactSaveOrigin internal constructor(val entryId: String, internal val permits: () -> Boolean)

@Composable
internal fun rememberContactSaveOrigin(entry: NavBackStackEntry): ContactSaveOrigin {
    val access = koinInject<AppAccessSession>()
    val wallet = koinInject<WalletWriteAccess>()
    val visit = rememberScreenVisit(entry)
    val currentGrant by access.grant.collectAsStateWithLifecycle()
    val grant = currentGrant
    val currentGeneration by wallet.version.collectAsStateWithLifecycle()
    val generation = currentGeneration
    return remember(entry.id, visit, grant, generation, access, wallet) {
        ContactSaveOrigin(entry.id) {
            visit?.isCurrent() == true && access.permits(grant) && wallet.permits(generation)
        }
    }
}

internal fun ABContactState.bindSave(origin: ContactSaveOrigin, save: () -> Unit) = copy(
    positiveButton = positiveButton.bindContactAction(origin, save),
)

internal fun ButtonState.bindContactAction(origin: ContactSaveOrigin, action: () -> Unit) = copy(
    isEnabled = isEnabled && origin.permits(),
    onClick = { if (origin.permits()) action() },
)
