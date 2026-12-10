package co.electriccoin.zcash.ui.screen.deletewallet

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.ApplicationStateProvider
import co.electriccoin.zcash.ui.design.util.LocalNavController
import co.electriccoin.zcash.ui.screen.common.LceRenderer
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject

@Composable
internal fun ResetZashiScreen(entry: NavBackStackEntry) {
    val vm = koinViewModel<ResetZashiVM>()
    val navigation = LocalNavController.current
    val appState = koinInject<ApplicationStateProvider>()
    val access = koinInject<AppAccessSession>()
    val grant by access.grant.collectAsStateWithLifecycle()
    val originalGrant = grant
    val foreground by appState.isInForeground.collectAsStateWithLifecycle(initialValue = false)
    val ownsEntry = { access.permits(originalGrant) && navigation.currentBackStackEntry?.id == entry.id }
    ResetConfirmation(
        vm = vm,
        canReview = { ownsEntry() && foreground && entry.lifecycle.currentState == Lifecycle.State.RESUMED },
        awaitHost = { awaitWalletRecoveryHost(entry.lifecycle, appState, ownsEntry) },
        onBack = { if (ownsEntry()) navigation.popBackStack() },
    )
}

@Composable
internal fun ResumeWalletReset(permits: () -> Boolean) {
    val vm = koinViewModel<ResetZashiVM>()
    ResetConfirmation(vm, permits, awaitHost = { permits() }, onBack = {})
}

@Composable
internal fun ResetFromWalletRecovery(canReview: () -> Boolean, awaitHost: suspend () -> Boolean, onBack: () -> Unit) {
    val owner = remember {
        object : ViewModelStoreOwner {
            override val viewModelStore = ViewModelStore()
        }
    }
    DisposableEffect(owner) { onDispose { owner.viewModelStore.clear() } }
    ResetConfirmation(koinViewModel(viewModelStoreOwner = owner), canReview, awaitHost, onBack)
}

@Composable
private fun ResetConfirmation(
    vm: ResetZashiVM,
    canReview: () -> Boolean,
    awaitHost: suspend () -> Boolean,
    onBack: () -> Unit,
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val failure by vm.pendingFailure.collectAsStateWithLifecycle()
    val pendingError = failure?.takeIf { state.content?.isPending == true && !it.requiresRestart }
        ?.let { vm.pendingError(it, canReview, awaitHost) }
    LceRenderer(state.copy(error = pendingError ?: state.error)) {
        val confirmation = vm.bindRecovery(it, canReview, awaitHost, onBack)
        BackHandler { confirmation.onBack() }
        ResetZashiView(confirmation)
    }
}

internal suspend fun awaitWalletRecoveryHost(
    lifecycle: Lifecycle,
    appState: ApplicationStateProvider,
    permits: () -> Boolean,
): Boolean = combine(lifecycle.currentStateFlow, appState.isInForeground) { state, foreground ->
    val liveHost = foreground && state != Lifecycle.State.DESTROYED
    if (liveHost && permits()) true.takeIf { state.isAtLeast(Lifecycle.State.RESUMED) } else false
}.filterNotNull().first()

@Serializable
data object ResetZashiArgs
