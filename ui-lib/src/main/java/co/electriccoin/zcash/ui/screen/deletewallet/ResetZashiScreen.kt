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
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.awaitForegroundAfterAuthentication
import co.electriccoin.zcash.ui.isForegroundAtEntry
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import co.electriccoin.zcash.ui.screen.error.SeedRecoveryResetArgs
import co.electriccoin.zcash.ui.screen.error.UnavailableErrorView
import co.electriccoin.zcash.ui.stageResultFrom
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.ApplicationStateProvider
import co.electriccoin.zcash.ui.screen.common.LceRenderer
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import org.koin.compose.koinInject
import org.koin.androidx.compose.koinViewModel

@Composable
internal fun ResetZashiScreen(sourceEntryId: String? = null, seedReset: SeedRecoveryResetArgs? = null) {
    val errors = if (seedReset != null) koinInject<NavigateToErrorUseCase>() else null
    if (seedReset != null && errors?.seedResetOwner(seedReset) == null) {
        UnavailableErrorView(sourceEntryId)
        return
    }
    val vm = koinViewModel<ResetZashiVM>()
    val state by vm.state.collectAsStateWithLifecycle()
    LceRenderer(state) {
        val confirmation = if (sourceEntryId == null) it else {
            val access = koinInject<AppAccessSession>()
            val grant by access.grant.collectAsStateWithLifecycle()
            val appState = koinInject<ApplicationStateProvider>()
            val foreground by appState.isInForeground.collectAsStateWithLifecycle(initialValue = false)
            if (seedReset == null) {
                vm.bindSettings(it, sourceEntryId, access, grant, appState.isInForeground) { foreground }
            } else {
                val owner = checkNotNull(errors)
                val router = koinInject<NavigationRouter>()
                val canAct = {
                    access.permits(grant) && foreground && router.isForegroundAtEntry(sourceEntryId)
                }
                val hasOriginalOwner = {
                    access.permits(grant) && owner.seedResetOwner(seedReset)?.ownsWallet?.invoke() == true
                }
                vm.bindRecovery(
                    it,
                    canReview = { canAct() && hasOriginalOwner() },
                    awaitHost = {
                        router.awaitForegroundAfterAuthentication(
                            sourceEntryId, appState.isInForeground, access.grantChanges(), hasOriginalOwner,
                        )
                    },
                    onBack = { router.stageResultFrom(sourceEntryId, canAct) { owner.leaveSeedReset(seedReset) } },
                )
            }
        }
        BackHandler { confirmation.onBack() }
        ResetZashiView(confirmation)
    }
}

@Composable
internal fun ResetFromWalletRecovery(
    canReview: () -> Boolean,
    awaitHost: suspend () -> Boolean,
    onBack: () -> Unit,
) {
    val owner = remember {
        object : ViewModelStoreOwner {
            override val viewModelStore = ViewModelStore()
        }
    }
    DisposableEffect(owner) {
        onDispose { owner.viewModelStore.clear() }
    }
    val vm = koinViewModel<ResetZashiVM>(viewModelStoreOwner = owner)
    val state by vm.state.collectAsStateWithLifecycle()
    LceRenderer(state) {
        val recovery = vm.bindRecovery(it, canReview, awaitHost, onBack)
        BackHandler { recovery.onBack() }
        ResetZashiView(recovery)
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
