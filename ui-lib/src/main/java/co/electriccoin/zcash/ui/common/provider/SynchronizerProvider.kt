package co.electriccoin.zcash.ui.common.provider

import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.WalletCoordinator
import cash.z.ecc.android.sdk.model.BlockHeight
import cash.z.ecc.android.sdk.model.AccountBalance
import cash.z.ecc.android.sdk.model.AccountUuid
import co.electriccoin.zcash.global.WalletMigrationSyncGate
import co.electriccoin.zcash.spackle.Twig
import co.electriccoin.zcash.ui.common.migration.MigrationSyncedHook
import co.electriccoin.zcash.ui.common.model.SynchronizerError
import co.electriccoin.zcash.ui.common.model.isRetryableSyncFailure
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference
import java.time.Instant
import kotlin.time.Duration.Companion.seconds

interface SynchronizerProvider {
    val error: StateFlow<SynchronizerError?>

    val synchronizer: StateFlow<Synchronizer?>

    /** The SDK instance before asynchronous app-side decoration. */
    val coordinatorEngine: Synchronizer? get() = synchronizer.value

    val isSeedMismatch: StateFlow<Boolean>

    fun isCurrentEngine(engine: Synchronizer): Boolean = synchronizer.value === engine

    val currentEngineFailure: EngineFailure? get() = null
    val engineFailureChanges: Flow<EngineFailure?> get() = error.map { currentEngineFailure }
    val migrationStateUnavailable: Boolean get() = error.value == SynchronizerError.MigrationStateUnavailable

    /** True after wallet-global activity for this engine's observed synced state was recorded. */
    fun hasRecordedSync(engine: Synchronizer): Boolean = false

    /**
     * Get synchronizer and wait for it to be ready.
     */
    suspend fun getSynchronizer(): Synchronizer

    /**
     * Returns null if there is no persistable wallet, otherwise waits for the loaded synchronizer.
     */
    suspend fun getSynchronizerOrNull(): Synchronizer?

    suspend fun getVotingWalletDbPath(): String

    fun resetSynchronizer()

    /** Claims the observed callback while the caller holds the exclusive transport turn. */
    fun resetSynchronizerForFailure(observed: EngineFailure): Boolean = false
}

data class EngineFailure(
    val engine: Synchronizer,
    val failure: SynchronizerError,
    val episode: Any = Any(),
)

@Suppress("TooManyFunctions") // Keeps SDK ownership and callback admission inside the provider.
@OptIn(ExperimentalCoroutinesApi::class)
class SynchronizerProviderImpl(
    private val walletCoordinator: WalletCoordinator,
    private val persistableWalletProvider: PersistableWalletProvider,
    // Lazy on purpose: the hook's implementation resolves (via AccountDataSource) back to
    // SynchronizerProvider — eager constructor injection forms a Koin resolution cycle that
    // crashes startup with a StackOverflowError (caught on-emulator 2026-07-28). Resolved at
    // first hook fire instead, when the graph is fully built.
    private val migrationSyncedHook: Lazy<MigrationSyncedHook>,
    private val migrationSyncGate: WalletMigrationSyncGate,
    private val lastNetworkActivity: LastNetworkActivityStorageProvider,
    private val walletWriteAccess: WalletWriteAccess,
    private val transportAccess: WalletTransportAccess,
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.Default + SupervisorJob()),
    provisioning: WalletProvisioning? = null,
) : SynchronizerProvider {
    private val engineError = MutableStateFlow<EngineFailure?>(null)
    override val error = combine(engineError, migrationSyncGate.error) { engine, migration ->
        migration ?: engine?.takeIf { isCurrentEngine(it.engine) }?.failure
    }.stateIn(scope, SharingStarted.Eagerly, null)

    override val isSeedMismatch: StateFlow<Boolean> = walletCoordinator.isSeedMismatch

    override val migrationStateUnavailable: Boolean
        get() = migrationSyncGate.error.value == SynchronizerError.MigrationStateUnavailable

    @Volatile
    private var rebuildingEngine: WeakReference<Synchronizer>? = null

    override val coordinatorEngine get() = walletCoordinator.synchronizer.value

    override fun isCurrentEngine(engine: Synchronizer): Boolean =
        coordinatorEngine === engine && rebuildingEngine?.get() !== engine

    override val currentEngineFailure: EngineFailure?
        get() = engineError.value?.takeIf { isCurrentEngine(it.engine) }

    override val engineFailureChanges = combine(engineError, walletCoordinator.synchronizer) { _, _ ->
        currentEngineFailure
    }.distinctUntilChanged()

    @Volatile
    private var recordedSync: SyncObservation? = null

    override fun hasRecordedSync(engine: Synchronizer): Boolean {
        val observed = recordedSync ?: return false
        return observed.engine === engine && ownsObservation(observed) &&
            observed.networkHeight == engine.networkHeight.value &&
            observed.scannedHeight == engine.fullyScannedHeight.value
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override val synchronizer: StateFlow<Synchronizer?> =
        walletCoordinator
            .synchronizer
            .flatMapLatest { synchronizer ->
                channelFlow {
                    synchronizer?.let(::initializeErrorHandling)

                    send(synchronizer)
                    awaitClose {
                        synchronizer?.onProcessorErrorHandler = null
                        synchronizer?.onProcessorErrorResolved = null
                        synchronizer?.onSetupErrorHandler = null
                        synchronizer?.onChainErrorHandler = null
                        synchronizer?.let { engineError.clearFailureFrom(it) }
                    }
                }
            }.stateIn(
                scope = scope,
                started = SharingStarted.Lazily,
                initialValue = walletCoordinator.synchronizer.value
            )

    init {
        if (provisioning != null) {
            scope.launch(Dispatchers.IO) {
                synchronizer.flatMapLatest { engine ->
                    engine?.accountsFlow?.filterNotNull()?.map { engine to it } ?: emptyFlow()
                }.collectLatest { (engine, accounts) ->
                    repeat(2) { attempt ->
                        val confirmation = runCatchingRecoverable {
                            provisioning.confirm(engine, accounts, walletCoordinator.keySource, isCurrentEngine = {
                                isCurrentEngine(engine)
                            })
                        }
                        if (confirmation.isSuccess) return@collectLatest
                        if (attempt == 0) delay(1.seconds)
                    }
                    Twig.warn { "Wallet provisioning confirmation is still pending" }
                }
            }
        }
        val pendingReconciliation = Channel<SyncObservation>(Channel.CONFLATED)
        scope.launch {
            for (observation in pendingReconciliation) {
                if (ownsObservation(observation)) {
                    runCatchingRecoverable {
                        migrationSyncedHook.value.onSynced { ownsObservation(observation) }
                    }.onFailure {
                        Twig.warn { "Migration sync hook failed (${it.javaClass.simpleName})" }
                    }
                }
            }
        }
        scope.launch {
            var previousStatus: Pair<Synchronizer, Synchronizer.Status>? = null
            walletCoordinator.synchronizer
                .flatMapLatest { engine ->
                    if (engine == null) {
                        emptyFlow()
                    } else {
                        val wallet = walletWriteAccess.token()
                        combine(
                            engine.status, engine.networkHeight, engine.fullyScannedHeight,
                        ) { status, tip, scanned -> status to SyncObservation(engine, tip, scanned, wallet) }
                    }
                }
                .distinctUntilChanged()
                .collect { (status, observation) ->
                    recordedSync = null
                    val engine = observation.engine
                    val updatedStatus = engine to status
                    val reachedSynced = previousStatus != updatedStatus && status == Synchronizer.Status.SYNCED
                    previousStatus = updatedStatus
                    if (status == Synchronizer.Status.SYNCED && isObservationEngineCurrent(observation)) {
                        recordSyncedObservation(observation)
                        if (reachedSynced && ownsObservation(observation)) pendingReconciliation.trySend(observation)
                    }
                }
        }
    }

    private fun ownsObservation(observation: SyncObservation): Boolean =
        walletWriteAccess.permits(observation.wallet) && isObservationEngineCurrent(observation)

    private fun isObservationEngineCurrent(observation: SyncObservation): Boolean =
        isCurrentEngine(observation.engine) && !transportAccess.isRetired(observation.engine)

    private suspend fun recordSyncedObservation(observation: SyncObservation) {
        val outcome = runCatchingRecoverable {
            lastNetworkActivity.stampWalletSync(walletWriteAccess, observation.wallet, observation.observedAt) {
                isObservationEngineCurrent(observation)
            }
        }.onFailure {
            Twig.warn { "Wallet network activity unavailable (${it.javaClass.simpleName})" }
        }
        val observedLocally = outcome.isFailure &&
            lastNetworkActivity.latestObserved?.isBefore(observation.observedAt) == false
        if ((outcome.getOrNull() == true || observedLocally) && ownsObservation(observation)) {
            recordedSync = observation
        }
    }

    override suspend fun getSynchronizer(): Synchronizer =
        withContext(Dispatchers.IO) {
            synchronizer
                .filterNotNull()
                .first { isCurrentEngine(it) }
        }

    override suspend fun getSynchronizerOrNull(): Synchronizer? =
        withContext(Dispatchers.IO) {
            if (persistableWalletProvider.getPersistableWallet() == null) {
                null
            } else {
                getSynchronizer()
            }
        }

    override suspend fun getVotingWalletDbPath(): String =
        getSynchronizer().getWalletDbPathForVoting()

    override fun resetSynchronizer() = restartCoordinator(coordinatorEngine)

    private fun restartCoordinator(previous: Synchronizer?) {
        rebuildingEngine = previous?.let(::WeakReference)
        previous?.let { engineError.clearFailureFrom(it) }
        walletCoordinator.resetSynchronizer()
    }

    override fun resetSynchronizerForFailure(observed: EngineFailure): Boolean {
        val engine = observed.engine
        if (currentEngineFailure !== observed || !engineError.compareAndSet(observed, null) ||
            !isCurrentEngine(engine)
        ) return false
        transportAccess.retire(engine)
        restartCoordinator(engine)
        return true
    }

    private fun initializeErrorHandling(synchronizer: Synchronizer) {
        val origin = WeakReference(synchronizer)
        // Update retry authority in the SDK callback. UI collection may be scheduled later.
        fun recordFailure(failure: SynchronizerError) {
            engineError.update { previous ->
                if (isCurrentEngine(synchronizer)) {
                    val retryable = failure.isRetryableSyncFailure()
                    val episode = previous?.takeIf {
                        it.engine === synchronizer && it.failure.isRetryableSyncFailure() == retryable
                    }?.episode ?: Any()
                    EngineFailure(synchronizer, failure, episode)
                } else {
                    previous
                }
            }
        }
        synchronizer.onProcessorErrorHandler = { error ->
            Twig.error { "Wallet processor failed" }
            recordFailure(SynchronizerError.Processor(error, origin))
            true
        }
        synchronizer.onProcessorErrorResolved = {
            Twig.error { "WALLET - Processor error resolved" }
            engineError.clearFailureFrom(synchronizer)
        }
        synchronizer.onSetupErrorHandler = { error ->
            Twig.error { "Wallet synchronizer setup failed" }
            recordFailure(SynchronizerError.Setup(error, origin))
            false
        }
        synchronizer.onChainErrorHandler = { x, y ->
            Twig.error { "WALLET - Error Chain: $x, $y" }
            recordFailure(SynchronizerError.Chain(x, y))
        }

    }
}

private fun MutableStateFlow<EngineFailure?>.clearFailureFrom(engine: Synchronizer) =
    update { failure -> failure?.takeUnless { it.engine === engine } }

/**
 * MOB-1723: retains the last non-null value of UI-facing wallet-derived state across the gap in
 * which an automatic server switch (or any other rebuild) tears down and reconstructs the
 * Synchronizer, so screens do not collapse to a loading state mid-rebuild. Clears to null as soon
 * as the wallet is removed, so a deleted wallet's state is never shown. This retains plain data
 * only — never the Synchronizer instance itself, whose close() cancels its coroutineScope and
 * disposes its clients, making a retained instance a dead object with silently-frozen flows.
 *
 * MOB-1664 is the balance-flash precedent this generalizes: [Synchronizer.walletBalances] resets
 * to `null` on every rebuild, which used to flash balance displays to 0.000 for the few seconds a
 * new instance takes to re-establish itself.
 *
 * The retained value lives in this operator's [kotlinx.coroutines.flow.scan] accumulator, which is
 * per-collection: under [kotlinx.coroutines.flow.stateIn] it must be paired with
 * [kotlinx.coroutines.flow.SharingStarted.Eagerly], never `WhileSubscribed` — a `WhileSubscribed`
 * restart tears down that collection and starts a fresh one, discarding the retained value and
 * re-emitting the seed null.
 */
internal fun <T : Any> Flow<T?>.retainWhileWalletExists(
    persistableWalletProvider: PersistableWalletProvider
): Flow<T?> =
    combine(
        this,
        persistableWalletProvider.persistableWallet.map { it != null }.distinctUntilChanged(),
    ) { current, hasWallet ->
        current to hasWallet
    }.scan(null as T?) { retained, (current, hasWallet) ->
        resolveRetained(retained = retained, current = current, hasWallet = hasWallet)
    }

internal fun <T : Any> resolveRetained(
    retained: T?,
    current: T?,
    hasWallet: Boolean,
): T? =
    when {
        !hasWallet -> null
        current != null -> current
        else -> retained
    }

/**
 * The raw per-instance wallet balances, keyed by account. Null while the synchronizer is absent or
 * has not loaded a balance snapshot yet. Retention is the caller's choice — this is the shared seam
 * every balance-observing use case reads from instead of copying its own
 * `synchronizer.flatMapLatest { it?.walletBalances ?: flowOf(null) }`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun SynchronizerProvider.rawWalletBalances(): Flow<Map<AccountUuid, AccountBalance>?> =
    synchronizer.flatMapLatest { it?.walletBalances ?: flowOf(null) }


private data class SyncObservation(
    val engine: Synchronizer,
    val networkHeight: BlockHeight?,
    val scannedHeight: BlockHeight?,
    val wallet: Long,
) {
    val observedAt: Instant = Instant.now()
}
