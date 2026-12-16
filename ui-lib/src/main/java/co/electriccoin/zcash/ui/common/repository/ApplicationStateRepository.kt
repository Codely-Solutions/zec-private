package co.electriccoin.zcash.ui.common.repository

import androidx.lifecycle.Lifecycle
import cash.z.ecc.android.sdk.Synchronizer
import androidx.lifecycle.LifecycleEventObserver
import co.electriccoin.zcash.global.WalletMigrationSyncGate
import co.electriccoin.zcash.global.WalletSdkTransportGate
import co.electriccoin.zcash.ui.common.provider.ApplicationStateProvider
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.WalletTransportAccess
import co.electriccoin.zcash.ui.screen.deletewallet.ResetProgressStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

interface ApplicationStateRepository {
    fun init()
}

class ApplicationStateRepositoryImpl(
    private val appLifecycle: Lifecycle,
    private val applicationStateProvider: ApplicationStateProvider,
    private val synchronizerProvider: SynchronizerProvider,
    private val migrationSyncGate: WalletMigrationSyncGate,
    private val resetProgressStore: ResetProgressStore,
    private val transportGate: WalletSdkTransportGate,
    private val walletTransport: WalletTransportAccess,
) : ApplicationStateRepository {
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    override fun init() {
        observeApplicationLifecycle()
        notifySynchronizerOnApplicationState()
    }

    private fun observeApplicationLifecycle() {
        appLifecycle.addObserver(
            LifecycleEventObserver { _, event ->
                applicationStateProvider.onApplicationLifecycleChanged(event)
            }
        )
    }

    private fun notifySynchronizerOnApplicationState() {
        scope.launch {
            relaySynchronizerLifecycle(
                synchronizerProvider.synchronizer,
                applicationStateProvider.isInForeground,
                migrationSyncGate.isBlocked,
                resetProgressStore.isPending,
                transportGate.inputSuspension,
                walletTransport,
                canResume = { engine, retry ->
                    applicationStateProvider.isInForeground.first() &&
                        synchronizerProvider.canStartForeground(engine, retry) &&
                        !migrationSyncGate.isBlocked.value && !resetProgressStore.isPending.value &&
                        !transportGate.inputSuspended
                },
            )
        }
    }
}

internal fun SynchronizerProvider.canStartForeground(engine: Synchronizer, retry: Boolean): Boolean =
    isCurrentEngine(engine) && (!retry || currentEngineFailure == null)

internal suspend fun relaySynchronizerLifecycle(
    synchronizers: Flow<Synchronizer?>,
    applicationForeground: Flow<Boolean>,
    migrationBlocked: Flow<Boolean>,
    resetPending: Flow<Boolean>,
    transportSuspended: Flow<Boolean> = flowOf(false),
    walletTransport: WalletTransportAccess,
    canResume: suspend (Synchronizer, Boolean) -> Boolean = { _, _ -> true },
) {
    combine(synchronizers, applicationForeground, migrationBlocked, resetPending, transportSuspended) {
        sync, foreground, migration, reset, suspended ->
        sync to (foreground && !migration && !reset && !suspended)
    }.distinctUntilChanged()
        .collectLatest { (synchronizer, runInForeground) ->
            synchronizer ?: return@collectLatest
            if (!runInForeground) {
                synchronizer.onBackground()
            } else if (synchronizer.startIfAdmitted(walletTransport, canResume, retry = false) &&
                synchronizer.startupStalled()
            ) {
                synchronizer.startIfAdmitted(walletTransport, canResume, retry = true)
            }
        }
}

private suspend fun Synchronizer.startIfAdmitted(
    access: WalletTransportAccess,
    canResume: suspend (Synchronizer, Boolean) -> Boolean,
    retry: Boolean,
): Boolean =
    access.withStableEndpoint {
        val permitted = !access.isRetired(this) && canResume(this, retry)
        if (permitted) onForeground()
        permitted
    } == true

// Slipstream queues stop and start independently while preparing. A late stop can leave the
// first scan frozen. Reassert foreground once, only while the same foreground admission lasts.
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
private suspend fun Synchronizer.startupStalled(): Boolean =
    withTimeoutOrNull(90.seconds) {
        combine(status, fullyScannedHeight) { state, height -> state to height }
            .distinctUntilChanged()
            .mapLatest { (state, height) ->
                if (state != Synchronizer.Status.INITIALIZING && state != Synchronizer.Status.SYNCING) {
                    return@mapLatest false
                }
                delay(30.seconds)
                fullyScannedHeight.value == height && status.first() == state
            }.firstOrNull()
    } == true
