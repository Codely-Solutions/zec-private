package co.electriccoin.zcash.ui.screen.redeemgift

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.deliverFromVisit
import co.electriccoin.zcash.ui.design.util.LocalNavController
import co.electriccoin.zcash.ui.rememberScreenVisit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import java.util.concurrent.atomic.AtomicReference

internal class GiftScreenOrigin(val entryId: String, val permits: () -> Boolean)

/** Release the pending link and its screen callbacks even when the router discards delivery. */
internal fun NavigationRouter.navigateFromGiftVisit(
    scope: CoroutineScope,
    entryId: String,
    permits: () -> Boolean,
    command: () -> NavigationCommand,
): Job {
    val pending = AtomicReference<GiftNavigation?>(GiftNavigation(permits, command))
    return scope.launch(start = CoroutineStart.UNDISPATCHED) {
        try {
            deliverFromVisit(entryId, { pending.get()?.permits?.invoke() == true }) {
                checkNotNull(pending.getAndSet(null)).command()
            }
        } finally {
            pending.set(null)
        }
    }
}

private class GiftNavigation(val permits: () -> Boolean, val command: () -> NavigationCommand)

@Composable
internal fun rememberGiftScreenOrigin(
    entry: NavBackStackEntry,
    visit: ScreenVisit? = rememberScreenVisit(entry),
): GiftScreenOrigin {
    val access = koinInject<AppAccessSession>()
    val grant = access.grant.collectAsStateWithLifecycle().value
    val navController = LocalNavController.current
    return remember(entry.id, visit, grant, navController, access) {
        GiftScreenOrigin(entry.id) {
            visit?.isCurrent() == true && access.permits(grant) && navController.currentBackStackEntry?.id == entry.id
        }
    }
}
