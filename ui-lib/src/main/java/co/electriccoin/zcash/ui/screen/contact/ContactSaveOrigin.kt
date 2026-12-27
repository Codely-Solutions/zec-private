package co.electriccoin.zcash.ui.screen.contact

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.rememberWalletActionOrigin

class ContactSaveOrigin internal constructor(val entryId: String, internal val permits: () -> Boolean)

@Composable
internal fun rememberContactSaveOrigin(entry: NavBackStackEntry): ContactSaveOrigin {
    val owner = rememberWalletActionOrigin(entry)
    return remember(owner) { ContactSaveOrigin(owner.entryId, owner.permits) }
}

internal fun ABContactState.bindSave(origin: ContactSaveOrigin, save: () -> Unit) = copy(
    positiveButton = positiveButton.bindContactAction(origin, save),
)

internal fun ButtonState.bindContactAction(origin: ContactSaveOrigin, action: () -> Unit) = copy(
    isEnabled = isEnabled && origin.permits(),
    onClick = { if (origin.permits()) action() },
)
