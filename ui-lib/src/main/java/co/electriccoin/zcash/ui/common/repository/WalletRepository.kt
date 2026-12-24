package co.electriccoin.zcash.ui.common.repository

import android.app.Application
import androidx.annotation.RestrictTo
import androidx.annotation.VisibleForTesting
import cash.z.ecc.android.sdk.WalletInitMode
import cash.z.ecc.android.sdk.model.BlockHeight
import cash.z.ecc.android.sdk.model.FastestServersResult
import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.model.PersistableWallet
import cash.z.ecc.android.sdk.model.SeedPhrase
import cash.z.ecc.android.sdk.model.ZcashNetwork
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import cash.z.ecc.sdk.type.fromResources
import cash.z.ecc.sdk.model.WalletRelay
import co.electriccoin.lightwallet.client.model.LightWalletEndpoint
import co.electriccoin.zcash.preference.StandardPreferenceProvider
import co.electriccoin.zcash.spackle.Twig
import co.electriccoin.zcash.ui.common.datasource.RestoreTimestampDataSource
import co.electriccoin.zcash.ui.common.model.FastestServersState
import co.electriccoin.zcash.ui.common.model.OnboardingState
import co.electriccoin.zcash.ui.common.model.WalletRestoringState
import co.electriccoin.zcash.ui.common.provider.AddressBookStorageProvider
import co.electriccoin.zcash.ui.common.provider.IsIronwoodAnnouncementShownStorageProvider
import co.electriccoin.zcash.ui.common.provider.LightWalletEndpointProvider
import co.electriccoin.zcash.ui.common.provider.EndpointChange
import co.electriccoin.zcash.ui.common.provider.PersistableWalletProvider
import co.electriccoin.zcash.ui.common.provider.StoredWalletAvailability
import co.electriccoin.zcash.ui.common.provider.StoredWalletAvailabilityRead
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.provider.hasInactiveSdkWalletData
import co.electriccoin.zcash.ui.screen.deletewallet.ResetProgressStore
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.WalletBackupFlagStorageProvider
import co.electriccoin.zcash.ui.common.provider.WalletRestoringStateProvider
import co.electriccoin.zcash.global.WalletSdkTransportGate
import co.electriccoin.zcash.ui.common.viewmodel.SecretState
import co.electriccoin.zcash.ui.preference.StandardPreferenceKeys
import co.electriccoin.zcash.ui.preference.observeStoredOnboardingState
import co.electriccoin.zcash.ui.preference.readStoredOnboardingState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

interface WalletRepository {
    val walletInitialization: StateFlow<WalletInitializationState>

    val secretState: StateFlow<SecretState>

    val isIronwoodAnnouncementShown: StateFlow<Boolean?>

    val fastestEndpoints: StateFlow<FastestServersState>

    val walletRestoringState: StateFlow<WalletRestoringState>

    fun createNewWallet()
    fun continueWalletSetup() = Unit

    suspend fun markIronwoodAnnouncementShown()

    fun restoreWallet(
        network: ZcashNetwork,
        seedPhrase: SeedPhrase,
        birthday: BlockHeight,
        enableTor: Boolean? = null,
    )

    val endpointVersion: Long
    suspend fun updateWalletEndpoint(endpoint: LightWalletEndpoint, automatic: Boolean, version: Long): Boolean

    suspend fun switchWalletEndpoint(
        expected: PersistableWallet,
        version: Long,
        endpoint: LightWalletEndpoint,
        canCommit: () -> Boolean,
    ): Boolean

    fun init()

    fun canResetUnavailableWallet(): Boolean = false

    suspend fun retryWalletRead(canRetry: () -> Boolean) = Unit

    fun refreshFastestServers()
}

// Initialization admission and interrupted-setup recovery share the same wallet mutation boundary.
@Suppress("TooManyFunctions")
class WalletRepositoryImpl(
    configurationRepository: ConfigurationRepository,
    private val application: Application,
    private val lightWalletEndpointProvider: LightWalletEndpointProvider,
    private val persistableWalletProvider: PersistableWalletProvider,
    private val synchronizerProvider: SynchronizerProvider,
    private val standardPreferenceProvider: StandardPreferenceProvider,
    private val restoreTimestampDataSource: RestoreTimestampDataSource,
    private val walletRestoringStateProvider: WalletRestoringStateProvider,
    private val walletBackupFlagStorageProvider: WalletBackupFlagStorageProvider,
    private val isIronwoodAnnouncementShownStorageProvider: IsIronwoodAnnouncementShownStorageProvider,
    private val resetProgressStore: ResetProgressStore,
    private val walletWriteAccess: WalletWriteAccess,
    private val addressBookStorageProvider: AddressBookStorageProvider,
    private val transportGate: WalletSdkTransportGate? = null,
) : WalletRepository {
    /**
     * Scope the repository's `stateIn`-shared flows run on. Captured by those flows at
     * construction time, so unlike [scope] it is never reassigned for tests — only exposed so
     * test teardown can cancel it too.
     */
    @VisibleForTesting
    internal val sharingScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    // Serializes startup repair and initialization against their original wallet.
    private val walletMutation = Mutex()

    private val initialization = MutableStateFlow(WalletInitializationState.IDLE)
    private val recordWrittenBySetup = MutableStateFlow<Long?>(null)
    private val onboardingBeforeCommit = MutableStateFlow<Pair<Long, OnboardingState>?>(null)
    override val walletInitialization = initialization.asStateFlow()

    // Retry an earlier operation only when a matching partial record is present.
    private var acceptedInitialization: (suspend (PersistableWallet?) -> Unit)? = null
    private var acceptedSetupVersion: Long? = null
    private var acceptedContinue = false

    /**
     * Scope the repository's fire-and-forget jobs run on. A test seam: unit tests replace it
     * with a test dispatcher before invoking any method.
     */
    @set:RestrictTo(RestrictTo.Scope.TESTS)
    @VisibleForTesting
    internal var scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val refreshFastestServersRequest = MutableSharedFlow<Unit>()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val onboardingState = combine(
        persistableWalletProvider.readGeneration, walletWriteAccess.resetCompletions, ::Pair,
    ).flatMapLatest { (generation, completedReset) ->
        flow { emitAll(standardPreferenceProvider().observeStoredOnboardingState()) }
            .map { Result.success(it) }
            .catch { failure ->
                if (failure !is Exception || failure is CancellationException) throw failure
                emit(Result.failure(failure))
            }.map { Triple(generation, completedReset, it) }
    }

    private val walletWithTransport = combine(
        persistableWalletProvider.availabilityRead,
        transportGate?.readiness ?: flowOf(null),
    ) { read, transport ->
        val current = persistableWalletProvider.readGeneration.value
        val availability = when {
            transportGate == null || read.availability != StoredWalletAvailability.PRESENT -> read.availability
            transport?.generation != current -> StoredWalletAvailability.CHECKING
            !transport.verified -> StoredWalletAvailability.UNAVAILABLE
            else -> StoredWalletAvailability.PRESENT
        }
        read.copy(availability = availability)
    }

    private val onboardingWithWallet = combine(
        onboardingState, walletWithTransport, onboardingBeforeCommit,
        walletWriteAccess.resetCompletions, walletWriteAccess.setupVersion,
    ) { (generation, observedReset, state), read, pending, completedReset, setupVersion ->
        val onboarding = pending?.takeIf { it.first == setupVersion }?.second ?: state.getOrNull()
        val canRepairMetadata = state.isSuccess && read.availability == StoredWalletAvailability.PRESENT
        val currentRead = persistableWalletProvider.readGeneration.value
        val observedWallet = read.generation ?: currentRead
        val availability = when {
            generation != currentRead || observedWallet != currentRead || observedReset != completedReset ->
                StoredWalletAvailability.CHECKING
            onboarding == null ->
                if (canRepairMetadata) StoredWalletAvailability.PRESENT else StoredWalletAvailability.UNAVAILABLE
            read.availability == StoredWalletAvailability.ABSENT && hasWalletWithoutRecord(onboarding) ->
                StoredWalletAvailability.UNAVAILABLE
            else -> read.availability
        }
        (onboarding ?: OnboardingState.NEEDS_WARN) to StoredWalletAvailabilityRead(generation, availability)
    }.stateIn(
            sharingScope,
            SharingStarted.Eagerly,
            OnboardingState.NONE to StoredWalletAvailabilityRead(null, StoredWalletAvailability.CHECKING),
        )

    override val secretState: StateFlow<SecretState> =
        combine(
            configurationRepository.configurationFlow,
            onboardingWithWallet,
            recordWrittenBySetup,
            walletWriteAccess.setupVersion,
        ) { config, (onboarding, read), recordOwner, setupVersion ->
            when (read.availability) {
                StoredWalletAvailability.CHECKING -> SecretState.LOADING
                StoredWalletAvailability.UNAVAILABLE -> SecretState.UNAVAILABLE
                else -> resolveSecretState(
                    isConfigurationLoaded = config != null,
                    onboardingState = onboarding,
                    hasWallet = read.availability == StoredWalletAvailability.PRESENT,
                    storedByCurrentSetup = recordOwner == setupVersion,
                )
            }
        }.stateIn(
            scope = sharingScope,
            started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
            initialValue = SecretState.LOADING,
        )


    override val isIronwoodAnnouncementShown: StateFlow<Boolean?> =
        isIronwoodAnnouncementShownStorageProvider
            .observe()
            .stateIn(
                scope = sharingScope,
                started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
                initialValue = null
            )

    private var previousFastestEndpoints: FastestServersState? = null

    @Suppress("ComplexCondition", "ReturnCount")
    @OptIn(ExperimentalCoroutinesApi::class)
    override val fastestEndpoints =
        refreshFastestServersRequest
            .onStart { emit(Unit) }
            .flatMapLatest {
                var synchronizerEmitted = false

                benchmarkEngines(synchronizerProvider.synchronizer, persistableWalletProvider.persistableWallet)
                    .mapLatest { synchronizer ->
                        val previousState = previousFastestEndpoints
                        val reuse = synchronizerEmitted && previousState?.hasCompletedResult == true &&
                            !previousState.servers.isNullOrEmpty()

                        if (synchronizer != null) {
                            synchronizerEmitted = true
                        }

                        synchronizer.takeUnless { reuse } to (synchronizer != null)
                    }
            }.flatMapLatest { (synchronizer, isAvailable) ->
                synchronizer
                    ?.getFastestServers(lightWalletEndpointProvider.getEndpoints())
                    ?.map {
                        when (it) {
                            FastestServersResult.Measuring -> {
                                FastestServersState(servers = previousFastestEndpoints?.servers, isLoading = true)
                            }

                            is FastestServersResult.Validating -> {
                                FastestServersState(servers = it.servers, isLoading = true)
                            }

                            is FastestServersResult.Done -> {
                                FastestServersState(servers = it.servers, isLoading = false)
                            }
                        }
                    } ?: flowOf(
                    previousFastestEndpoints?.copy(isLoading = false, isAvailable = isAvailable)
                        ?: FastestServersState(servers = null, isLoading = false, isAvailable = isAvailable)
                )
            }.onEach {
                previousFastestEndpoints = it
            }.stateIn(
                scope = sharingScope,
                started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
                initialValue = FastestServersState(servers = null, isLoading = true, isAvailable = false)
            )

    override val walletRestoringState: StateFlow<WalletRestoringState> =
        walletRestoringStateProvider
            .observe()
            .stateIn(
                scope = sharingScope,
                started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
                initialValue = WalletRestoringState.NONE
            )

    @Suppress("TooGenericExceptionCaught")
    override fun canResetUnavailableWallet(): Boolean {
        val (_, read) = onboardingWithWallet.value
        return read.availability == StoredWalletAvailability.UNAVAILABLE &&
            read.generation == persistableWalletProvider.readGeneration.value && !resetProgressStore.isPending.value
    }

    override suspend fun retryWalletRead(canRetry: () -> Boolean) {
        val restarted = walletWriteAccess.withWalletReadRetry(walletWriteAccess.token()) {
            if (!canRetry()) return@withWalletReadRetry false
            persistableWalletProvider.retryRead()
            true
        }
        if (restarted == true) init()
    }

    @Suppress("TooGenericExceptionCaught")
    override fun init() {
        scope.launch {
            try {
                walletMutation.withLock {
                    if (resetProgressStore.isPending.value) return@withLock
                    val version = persistableWalletProvider.writeVersion
                    val wallet = persistableWalletProvider.getPersistableWallet()
                    if (!resetProgressStore.isPending.value) migrateDecommissionedEndpointIfNeeded(wallet, version)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Twig.error { "Startup wallet consistency check failed: ${e.javaClass.simpleName}" }
            }
        }
    }

    private suspend fun migrateDecommissionedEndpointIfNeeded(wallet: PersistableWallet?, version: Long) {
        if (wallet == null) return
        if (wallet.endpoint.host in lightWalletEndpointProvider.getDecommissionedHosts()) {
            persistableWalletProvider.storeIfCurrent(
                wallet, wallet.copy(endpoint = lightWalletEndpointProvider.getDefaultEndpoint()), version,
            )
        }
    }

    private fun hasWalletWithoutRecord(onboarding: OnboardingState): Boolean =
        onboarding != OnboardingState.NONE || hasInactiveSdkWalletData(
            application, ZcashNetwork.fromResources(application),
        )


    override suspend fun switchWalletEndpoint(
        expected: PersistableWallet,
        version: Long,
        endpoint: LightWalletEndpoint,
        canCommit: () -> Boolean,
    ): Boolean = expected.endpoint != endpoint &&
        persistableWalletProvider.storeIfCurrent(
            expected, expected.copy(endpoint = endpoint), version, EndpointChange.SWITCH, canCommit,
        )

    override val endpointVersion: Long get() = persistableWalletProvider.writeVersion

    override suspend fun updateWalletEndpoint(
        endpoint: LightWalletEndpoint,
        automatic: Boolean,
        version: Long,
    ): Boolean {
        val selected = persistableWalletProvider.getPersistableWallet() ?: return false
        return persistableWalletProvider.storeIfCurrent(
            selected, selected.copy(endpoint = endpoint), version,
            if (automatic) EndpointChange.AUTOMATIC else EndpointChange.MANUAL,
        )
    }

    private suspend fun persistWalletInternal(persistableWallet: PersistableWallet) {
        recordWrittenBySetup.value = walletWriteAccess.setupAdmissionVersion
        persistableWalletProvider.store(persistableWallet)
    }

    override fun createNewWallet() {
        var candidate: PersistableWallet? = null
        initializeWallet { stored ->
            requireMatchingSetup(stored, candidate)
            addressBookStorageProvider.quarantineUnboundLegacyFile()
            val zcashNetwork = ZcashNetwork.fromResources(application)
            val newWallet =
                candidate ?: PersistableWallet.new(
                    application = application,
                    zcashNetwork = zcashNetwork,
                    endpoint = lightWalletEndpointProvider.getDefaultEndpoint(),
                    walletInitMode = WalletInitMode.NewWallet,
                )
            candidate = newWallet
            persistWalletInternal(newWallet)
            walletRestoringStateProvider.store(WalletRestoringState.INITIATING)
            persistOnboardingStateInternal(OnboardingState.READY)
        }
    }

    override fun continueWalletSetup() {
        initializeWallet(continuing = true) { stored ->
            if (stored == null) throw WalletSetupConflictException()
            finishExistingWalletInitialization(stored)
        }
    }

    override suspend fun markIronwoodAnnouncementShown() {
        isIronwoodAnnouncementShownStorageProvider.store(true)
    }

    private suspend fun persistOnboardingStateInternal(onboardingState: OnboardingState) {
        val version = walletWriteAccess.setupAdmissionVersion
        checkNotNull(version)
        val preferences = standardPreferenceProvider()
        val previous = onboardingBeforeCommit.value?.takeIf { it.first == version }?.second
            ?: preferences.readStoredOnboardingState() ?: OnboardingState.NEEDS_WARN
        onboardingBeforeCommit.value = version to previous
        walletWriteAccess.commitOnboarding {
            check(preferences.putStringWithRollbackIfAllowed(
                StandardPreferenceKeys.ONBOARDING_STATE.key, onboardingState.toNumber().toString(),
            ) { walletWriteAccess.setupAdmissionVersion == version }) { "Wallet setup state was not committed" }
        }
        onboardingBeforeCommit.value = null
    }

    override fun refreshFastestServers() {
        scope.launch {
            if (fastestEndpoints.value.canRefresh) {
                refreshFastestServersRequest.emit(Unit)
            }
        }
    }

    override fun restoreWallet(
        network: ZcashNetwork,
        seedPhrase: SeedPhrase,
        birthday: BlockHeight,
        enableTor: Boolean?,
    ) {
        var candidate: PersistableWallet? = null
        initializeWallet(explicitRestore = enableTor != null) { stored ->
            if (stored != null && enableTor != null) {
                check(stored.network == network && stored.birthday == birthday && stored.seedPhrase == seedPhrase)
                check(persistableWalletProvider.getSetupMode() == WalletInitMode.RestoreWallet)
                candidate = stored.copy(walletInitMode = WalletInitMode.RestoreWallet)
            }
            requireMatchingSetup(stored, candidate)
            addressBookStorageProvider.quarantineUnboundLegacyFile()
            val restoredWallet =
                candidate ?: PersistableWallet(
                    network = network,
                    birthday = birthday,
                    endpoint = lightWalletEndpointProvider.getDefaultEndpoint(),
                    seedPhrase = seedPhrase,
                    walletInitMode = WalletInitMode.RestoreWallet,
                )
            candidate = restoredWallet
            if (enableTor == null) {
                persistWalletInternal(restoredWallet)
            } else {
                recordWrittenBySetup.value = walletWriteAccess.setupAdmissionVersion
                persistableWalletProvider.storeRestore(restoredWallet, enableTor)
            }
            walletRestoringStateProvider.store(WalletRestoringState.RESTORING)
            walletBackupFlagStorageProvider.store(true)
            restoreTimestampDataSource.getOrCreate()
            persistOnboardingStateInternal(OnboardingState.READY)
        }
    }

    private suspend fun finishExistingWalletInitialization(wallet: PersistableWallet) {
        val setupMode = persistableWalletProvider.getSetupMode()
        val mode = setupMode ?: WalletInitMode.RestoreWallet
        recordWrittenBySetup.value = walletWriteAccess.setupAdmissionVersion
        val birthday = if (mode == WalletInitMode.RestoreWallet) {
            wallet.birthday ?: wallet.network.saplingActivationHeight
        } else wallet.birthday
        persistableWalletProvider.storeForRecovery(wallet.copy(walletInitMode = mode, birthday = birthday), setupMode)
        if (mode == WalletInitMode.NewWallet) {
            walletRestoringStateProvider.store(WalletRestoringState.INITIATING)
        } else {
            walletRestoringStateProvider.store(WalletRestoringState.RESTORING)
            if (setupMode == WalletInitMode.RestoreWallet) walletBackupFlagStorageProvider.store(true)
            restoreTimestampDataSource.getOrCreate()
        }
        persistOnboardingStateInternal(OnboardingState.READY)
    }

    @Suppress("TooGenericExceptionCaught")
    private fun initializeWallet(
        continuing: Boolean = false,
        explicitRestore: Boolean = false,
        operation: suspend (PersistableWallet?) -> Unit,
    ) {
        val setupVersion = walletWriteAccess.setupAdmissionVersion ?: return
        val previous = initialization.value
        if (previous == WalletInitializationState.RUNNING ||
            !initialization.compareAndSet(previous, WalletInitializationState.RUNNING)
        ) return

        val previousOperation = acceptedInitialization?.takeIf {
            acceptedSetupVersion == setupVersion && acceptedContinue == continuing
        }
        var failed = false
        scope.launch {
            try {
                walletWriteAccess.withWalletSetup(setupVersion) {
                    walletMutation.withLock {
                        runAcceptedSetup(continuing) { stored ->
                            if (explicitRestore && stored != null) {
                                checkNotNull(previousOperation)
                                operation(stored)
                                return@runAcceptedSetup
                            }
                            val accepted = if (stored == null) operation else previousOperation ?: operation
                            acceptedInitialization = accepted
                            acceptedSetupVersion = setupVersion
                            acceptedContinue = continuing
                            accepted(stored)
                        }
                    }
                }
                acceptedInitialization = null
                acceptedSetupVersion = null
            } catch (e: CancellationException) {
                throw e
            } catch (_: WalletSetupConflictException) {
                acceptedInitialization = null
                acceptedSetupVersion = null
            } catch (_: Exception) {
                // SDK/storage exceptions can contain sensitive material; expose only a generic failure.
                Twig.error { "Wallet initialization failed; the accepted operation can be retried" }
                failed = true
            }
        }.invokeOnCompletion {
            // Also releases admission when the scope was cancelled before the coroutine started.
            initialization.value =
                if (failed || it != null) WalletInitializationState.FAILED else WalletInitializationState.IDLE
        }
    }

    private suspend fun runAcceptedSetup(continuing: Boolean, accepted: suspend (PersistableWallet?) -> Unit) {
        val stored = persistableWalletProvider.getPersistableWallet()
        val onboarding = standardPreferenceProvider().readStoredOnboardingState()
        val needsRecovery = if (onboarding == null) {
            !continuing || stored == null
        } else {
            stored == null && hasWalletWithoutRecord(onboarding)
        }
        check(!resetProgressStore.isPending.value && !needsRecovery) { "Wallet recovery must finish before setup" }
        val pendingReady = onboardingBeforeCommit.value?.first == walletWriteAccess.setupVersion.value
        if (onboarding != OnboardingState.READY || stored == null || pendingReady) accepted(stored)
    }
}

private fun PersistableWallet.hasSameSetupIdentity(other: PersistableWallet): Boolean =
    this == other || (network == other.network && seedPhrase == other.seedPhrase && birthday == other.birthday)

private fun requireMatchingSetup(stored: PersistableWallet?, accepted: PersistableWallet?) {
    if (stored != null && accepted?.hasSameSetupIdentity(stored) != true) throw WalletSetupConflictException()
}

private class WalletSetupConflictException : IllegalStateException("Continue the stored wallet setup")

enum class WalletInitializationState {
    IDLE,
    RUNNING,
    FAILED
}

/**
 * READY requires both the plain onboarding flag and a stored wallet, because the two live in
 * separate preference files and can diverge when the encrypted store is recreated after provable
 * corruption (MOB-1836).
 *
 * Setup can keep its original in-process grant after storing a wallet. A new grant over a partial
 * record requires authentication, and a missing record from an earlier setup requires recovery.
 */
internal fun resolveSecretState(
    isConfigurationLoaded: Boolean,
    onboardingState: OnboardingState,
    hasWallet: Boolean,
    storedByCurrentSetup: Boolean = false,
): SecretState =
    when {
        !isConfigurationLoaded -> SecretState.LOADING
        onboardingState == OnboardingState.READY && hasWallet -> SecretState.READY
        hasWallet -> if (storedByCurrentSetup) SecretState.SETTING_UP else SecretState.INCOMPLETE
        onboardingState != OnboardingState.NONE -> SecretState.UNAVAILABLE
        else -> SecretState.NONE
    }

internal fun benchmarkEngines(engines: Flow<Synchronizer?>, wallets: Flow<PersistableWallet?>): Flow<Synchronizer?> =
    combine(engines, wallets) { engine, wallet ->
        engine.takeUnless { wallet != null && WalletRelay.isRelay(wallet.endpoint) }
    }.distinctUntilChanged()
