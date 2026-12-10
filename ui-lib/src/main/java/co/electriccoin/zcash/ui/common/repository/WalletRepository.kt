package co.electriccoin.zcash.ui.common.repository

import android.app.Application
import androidx.annotation.RestrictTo
import androidx.annotation.VisibleForTesting
import cash.z.ecc.android.sdk.WalletInitMode
import cash.z.ecc.android.sdk.model.BlockHeight
import cash.z.ecc.android.sdk.model.FastestServersResult
import cash.z.ecc.android.sdk.model.PersistableWallet
import cash.z.ecc.android.sdk.model.SeedPhrase
import cash.z.ecc.android.sdk.model.ZcashNetwork
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import cash.z.ecc.sdk.type.fromResources
import co.electriccoin.zcash.preference.StandardPreferenceProvider
import co.electriccoin.zcash.spackle.Twig
import co.electriccoin.zcash.global.WalletSdkTransportGate
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.AccountSelectionAvailability
import co.electriccoin.zcash.ui.common.datasource.AccountSelectionReadState
import co.electriccoin.zcash.ui.common.datasource.RestoreTimestampDataSource
import co.electriccoin.zcash.ui.common.model.FastestServersState
import co.electriccoin.zcash.ui.common.model.OnboardingState
import co.electriccoin.zcash.ui.common.model.WalletRestoringState
import co.electriccoin.zcash.ui.common.provider.AddressBookStorageProvider
import co.electriccoin.zcash.ui.common.provider.IsIronwoodAnnouncementShownStorageProvider
import co.electriccoin.zcash.ui.common.provider.IsTorEnabledStorageProvider
import co.electriccoin.zcash.ui.common.provider.LightWalletEndpointProvider
import co.electriccoin.zcash.ui.common.provider.replacementForRetiredEndpoint
import co.electriccoin.zcash.ui.common.provider.PersistableWalletProvider
import co.electriccoin.zcash.ui.common.provider.StoredWalletAvailability
import co.electriccoin.zcash.ui.common.provider.StoredWalletAvailabilityRead
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.WalletBackupFlagStorageProvider
import co.electriccoin.zcash.ui.common.provider.WalletRestoringStateProvider
import co.electriccoin.zcash.ui.common.provider.WalletTransportAccess
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.provider.hasInactiveSdkWalletData
import co.electriccoin.zcash.ui.common.provider.recoverableReads
import co.electriccoin.zcash.ui.common.provider.runCatchingRecoverable
import co.electriccoin.zcash.ui.screen.deletewallet.ResetProgressStore
import co.electriccoin.zcash.ui.common.viewmodel.SecretState
import co.electriccoin.zcash.ui.preference.StandardPreferenceKeys
import co.electriccoin.zcash.ui.preference.observeStoredOnboardingState
import co.electriccoin.zcash.ui.preference.readStoredOnboardingState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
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
import kotlinx.coroutines.withContext

// Setup actions share this repository and its initialization lock.
@Suppress("TooManyFunctions")
interface WalletRepository {
    val walletInitialization: StateFlow<WalletInitializationState>

    val secretState: StateFlow<SecretState>

    val isIronwoodAnnouncementShown: StateFlow<Boolean?>

    val fastestEndpoints: StateFlow<FastestServersState>

    val walletRestoringState: StateFlow<WalletRestoringState>

    fun createNewWallet(canStart: () -> Boolean = { true })

    fun continueWalletSetup(canStart: () -> Boolean = { true })

    fun retryWalletInitialization()

    fun bindWalletInitializationRetry(canStart: () -> Boolean): () -> Unit =
        { if (canStart()) retryWalletInitialization() }

    suspend fun retryWalletRead(canRetry: () -> Boolean = { true })

    fun canResetUnavailableWallet(): Boolean = false

    suspend fun markIronwoodAnnouncementShown()

    fun restoreWallet(
        network: ZcashNetwork,
        seedPhrase: SeedPhrase,
        birthday: BlockHeight,
        enableTor: Boolean = false,
        canStart: () -> Boolean = { true },
    ): Deferred<Unit>

    fun abandonUnwrittenRestore(
        network: ZcashNetwork,
        seedPhrase: SeedPhrase,
        birthday: BlockHeight,
        enableTor: Boolean,
    ) = Unit

    fun init()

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
    private val isTorEnabledStorageProvider: IsTorEnabledStorageProvider,
    private val resetProgressStore: ResetProgressStore,
    private val transportGate: WalletSdkTransportGate? = null,
    accountDataSource: AccountDataSource? = null,
    private val walletWriteAccess: WalletWriteAccess,
    private val walletTransport: WalletTransportAccess,
    private val addressBookStorageProvider: AddressBookStorageProvider,
) : WalletRepository {
    /**
     * Scope the repository's `stateIn`-shared flows run on. Captured by those flows at
     * construction time, so unlike [scope] it is never reassigned for tests — only exposed so
     * test teardown can cancel it too.
     */
    @VisibleForTesting
    internal val sharingScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    /** Serializes startup checks with wallet creation and restore. */
    private val walletMutation = Mutex()

    private val initialization = MutableStateFlow(WalletInitializationState.IDLE)

    // Keep the accepted operation across failures, including failures after the wallet was stored.
    private val initializationLock = Any()
    private var acceptedInitialization: WalletInitializationOperation? = null
    private var activeInitialization: CompletableDeferred<Unit>? = null

    /**
     * Scope the repository's fire-and-forget jobs run on. A test seam: unit tests replace it
     * with a test dispatcher before invoking any method.
     */
    @set:RestrictTo(RestrictTo.Scope.TESTS)
    @VisibleForTesting
    internal var scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val refreshFastestServersRequest = MutableSharedFlow<Unit>()

    // Android can publish a preference value before the disk write finishes.
    private val onboardingStateBeforeCommit = MutableStateFlow<Pair<Long, OnboardingState>?>(null)
    private val storedByCurrentSetup = MutableStateFlow<Long?>(null)

    init {
        sharingScope.launch {
            walletWriteAccess.setupVersion.collect {
                synchronized(initializationLock) { retirePreviousSetup() }
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val onboardingState = combine(
        persistableWalletProvider.readGeneration,
        walletWriteAccess.resetCompletions,
        ::Pair,
    ).flatMapLatest { (generation, completedReset) ->
        flow { emitAll(standardPreferenceProvider().observeStoredOnboardingState()) }
            .recoverableReads().map { Triple(generation, completedReset, it.getOrNull()) }
    }.combine(
        combine(onboardingStateBeforeCommit, walletWriteAccess.setupVersion, ::Pair)
    ) { (generation, completedReset, state), _ ->
        Triple(generation, completedReset, uncommittedOnboardingState() ?: state)
    }

    private val transportChanges = transportGate?.readiness ?: flowOf(null)

    private val accountAvailability = accountDataSource?.accountSelectionReadState
        ?: flowOf(AccountSelectionAvailability(null, AccountSelectionReadState.VERIFIED))

    private val onboardingWithWallet =
        combine(
            onboardingState,
            persistableWalletProvider.availabilityRead,
            transportChanges,
            accountAvailability,
            walletWriteAccess.resetCompletions,
        ) { (onboardingGeneration, observedReset, state), wallet, transport, account, completedReset ->
            val generation = if (wallet.generation != null || account.generation != null || transportGate != null) {
                persistableWalletProvider.readGeneration.value
            } else {
                null
            }
            val walletAvailability = when {
                observedReset != completedReset ||
                    onboardingGeneration != persistableWalletProvider.readGeneration.value ->
                    StoredWalletAvailability.CHECKING
                wallet.generation != null && wallet.generation != generation -> StoredWalletAvailability.CHECKING
                state == null -> StoredWalletAvailability.UNAVAILABLE
                wallet.availability == StoredWalletAvailability.ABSENT && hasWalletWithoutRecord(state) ->
                    StoredWalletAvailability.UNAVAILABLE
                wallet.availability != StoredWalletAvailability.PRESENT -> wallet.availability
                transportGate != null && (transport == null || transport.generation != generation) ->
                    StoredWalletAvailability.CHECKING
                transport?.verified == false -> StoredWalletAvailability.UNAVAILABLE
                account.generation != null && account.generation != generation -> StoredWalletAvailability.CHECKING
                account.state == AccountSelectionReadState.UNAVAILABLE -> StoredWalletAvailability.UNAVAILABLE
                account.state == AccountSelectionReadState.CHECKING -> StoredWalletAvailability.CHECKING
                else -> StoredWalletAvailability.PRESENT
            }
            Triple(state, StoredWalletAvailabilityRead(generation, walletAvailability), observedReset)
        }.stateIn(
            sharingScope,
            SharingStarted.Eagerly,
            Triple(OnboardingState.NONE, StoredWalletAvailabilityRead(null, StoredWalletAvailability.CHECKING), 0L)
        )

    override val walletInitialization =
        combine(initialization, onboardingWithWallet) { operation, (state, read) ->
            when {
                operation != WalletInitializationState.IDLE -> operation
                read.availability == StoredWalletAvailability.CHECKING ||
                    read.availability == StoredWalletAvailability.UNAVAILABLE -> WalletInitializationState.CHECKING
                read.availability == StoredWalletAvailability.PRESENT && state != OnboardingState.READY ->
                    WalletInitializationState.INCOMPLETE
                else -> WalletInitializationState.IDLE
            }
        }.stateIn(sharingScope, SharingStarted.Eagerly, WalletInitializationState.CHECKING)

    /**
     * Recovery preserves the SDK wallet when the encrypted record is unreadable or previous
     * setup or database data still exists. Confirmed Reset owns deletion.
     */
    override val secretState: StateFlow<SecretState> =
        combine(
            configurationRepository.configurationFlow,
            onboardingWithWallet,
            storedByCurrentSetup,
            walletWriteAccess.setupVersion,
        ) { config, (onboardingState, read), _, _ ->
            val availability = read.availability
            when (availability) {
                StoredWalletAvailability.CHECKING -> SecretState.LOADING
                StoredWalletAvailability.UNAVAILABLE -> SecretState.UNAVAILABLE
                else -> resolveSecretState(
                    isConfigurationLoaded = config != null,
                    onboardingState = onboardingState,
                    hasWallet = availability == StoredWalletAvailability.PRESENT,
                    storedByCurrentSetup = storedByCurrentSetup.value == walletWriteAccess.setupVersion.value,
                )
            }
        }.stateIn(
            scope = sharingScope,
            started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
            initialValue = SecretState.LOADING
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

                synchronizerProvider
                    .synchronizer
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

    override suspend fun retryWalletRead(canRetry: () -> Boolean) {
        val restarted = walletWriteAccess.withWalletReadRetry(walletWriteAccess.token()) {
            if (!canRetry()) return@withWalletReadRetry false
            persistableWalletProvider.retryRead()
            true
        }
        if (restarted == true) init()
    }

    override fun canResetUnavailableWallet(): Boolean {
        val (_, read, observedReset) = onboardingWithWallet.value
        return read.availability == StoredWalletAvailability.UNAVAILABLE &&
            read.generation == persistableWalletProvider.readGeneration.value &&
            observedReset == walletWriteAccess.resetCompletions.value && !resetProgressStore.isPending.value
    }

    @Suppress("TooGenericExceptionCaught")
    override fun init() {
        scope.launch {
            try {
                walletMutation.withLock {
                    if (resetProgressStore.isPending.value) return@withLock
                    val version = persistableWalletProvider.writeVersion
                    val wallet = persistableWalletProvider.getPersistableWallet()
                    migrateDecommissionedEndpointIfNeeded(wallet, version)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Twig.error { "Startup wallet consistency checks failed: ${e::class.simpleName}" }
            }
        }
    }

    private suspend fun migrateDecommissionedEndpointIfNeeded(wallet: PersistableWallet?, version: Long) {
        if (wallet == null) return
        val endpoint = lightWalletEndpointProvider.replacementForRetiredEndpoint(wallet.endpoint) ?: return
        walletTransport.switchWhenIdle {
            walletWriteAccess.withSdkRecovery(version) {
                val current = persistableWalletProvider.getPersistableWallet()?.takeIf {
                    it.endpoint == wallet.endpoint
                } ?: return@withSdkRecovery
                currentCoroutineContext().ensureActive()
                withContext(NonCancellable) {
                    // The SDK input already maps this retired host to the same effective endpoint.
                    persistableWalletProvider.storeIfCurrent(current, current.copy(endpoint = endpoint), version)
                }
            }
        }
    }

    private fun hasWalletWithoutRecord(onboarding: OnboardingState): Boolean =
        onboarding != OnboardingState.NONE || runCatchingRecoverable {
            hasInactiveSdkWalletData(application, ZcashNetwork.fromResources(application))
        }.getOrDefault(true)

    override fun createNewWallet(canStart: () -> Boolean) {
        var candidate: PersistableWallet? = null
        initializeWallet(WalletInitializationRequest.Create, canStart) { stored, _ ->
            val accepted = candidate
            if (stored != null && (accepted == null || !stored.hasSameIdentityAs(accepted))) {
                throw WalletInitializationConflictException()
            }
            val zcashNetwork = ZcashNetwork.fromResources(application)
            val newWallet =
                stored ?: accepted ?: PersistableWallet.new(
                    application = application,
                    zcashNetwork = zcashNetwork,
                    endpoint = lightWalletEndpointProvider.getDefaultEndpoint(),
                    walletInitMode = WalletInitMode.NewWallet,
                )
            if (candidate == null) candidate = newWallet
            val mode = transportGate?.let { isTorEnabledStorageProvider.getStoredMode() == true }
            mode?.let { transportGate.requireWalletMode(it) }
            try {
                commitSeed(newWallet, stored)
                walletRestoringStateProvider.store(WalletRestoringState.INITIATING)
                persistOnboardingStateInternal(OnboardingState.READY, setupVersion)
            } finally {
                mode?.let { transportGate.recordCommittedMode(it) }
            }
        }
    }

    override fun continueWalletSetup(canStart: () -> Boolean) {
        initializeWallet(WalletInitializationRequest.Continue, canStart) { stored, version ->
            if (stored == null) throw WalletInitializationConflictException()
            if (readOnboardingState() == OnboardingState.CLEARING_STALE_DATA) {
                finishLegacyWalletRecovery(stored, version, setupVersion)
            } else {
                finishExistingWalletInitialization(stored, version, setupVersion)
            }
        }
    }

    override fun retryWalletInitialization() {
        synchronized(initializationLock) {
            retirePreviousSetup()
            retryAcceptedSetup(acceptedInitialization)
        }
    }

    override fun bindWalletInitializationRetry(canStart: () -> Boolean): () -> Unit =
        synchronized(initializationLock) {
            val accepted = acceptedInitialization
            val failedAttempt = accepted?.attempt
            fun retry() {
                synchronized(initializationLock) {
                    if (accepted?.attempt == failedAttempt && canStart()) retryAcceptedSetup(accepted)
                }
            }
            ::retry
        }

    private fun retryAcceptedSetup(accepted: WalletInitializationOperation?) {
        if (accepted == null || accepted !== acceptedInitialization) return
        if (activeInitialization == null && accepted.setupVersion == walletWriteAccess.setupAdmissionVersion) {
            startWalletInitialization(accepted)
        }
    }

    override suspend fun markIronwoodAnnouncementShown() {
        isIronwoodAnnouncementShownStorageProvider.store(true)
    }

    private suspend fun persistOnboardingStateInternal(onboardingState: OnboardingState, setupVersion: Long) {
        onboardingStateBeforeCommit.value = setupVersion to readOnboardingState()
        StandardPreferenceKeys.ONBOARDING_STATE.putValue(
            preferenceProvider = standardPreferenceProvider(),
            newValue = onboardingState.toNumber()
        )
        onboardingStateBeforeCommit.value = null
    }

    private suspend fun readOnboardingState(): OnboardingState =
        uncommittedOnboardingState()
            ?: standardPreferenceProvider().readStoredOnboardingState()
            ?: throw WalletInitializationConflictException()

    private fun uncommittedOnboardingState(): OnboardingState? =
        onboardingStateBeforeCommit.value?.takeIf { it.first == walletWriteAccess.setupVersion.value }?.second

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
        enableTor: Boolean,
        canStart: () -> Boolean,
    ): Deferred<Unit> {
        val request = WalletInitializationRequest.Restore(network, seedPhrase, birthday, enableTor)
        var candidate: PersistableWallet? = null
        return initializeWallet(request, canStart) { stored, _ ->
            if (stored != null && (candidate == null || !request.matches(stored))) {
                throw WalletInitializationConflictException()
            }
            // Commit the accepted setting before the wallet can start a synchronizer.
            isTorEnabledStorageProvider.store(request.enableTor)
            transportGate?.requireWalletMode(request.enableTor)
            try {
                val restoredWallet =
                    stored ?: candidate ?: PersistableWallet(
                        network = network,
                        birthday = birthday,
                        endpoint = lightWalletEndpointProvider.getDefaultEndpoint(),
                        seedPhrase = seedPhrase,
                        walletInitMode = WalletInitMode.RestoreWallet,
                    )
                if (candidate == null) candidate = restoredWallet
                commitSeed(restoredWallet, stored)
                walletRestoringStateProvider.store(WalletRestoringState.RESTORING)
                walletBackupFlagStorageProvider.store(true)
                restoreTimestampDataSource.getOrCreate()
                persistOnboardingStateInternal(OnboardingState.READY, setupVersion)
            } finally {
                transportGate?.recordCommittedMode(request.enableTor)
            }
        }
    }

    override fun abandonUnwrittenRestore(
        network: ZcashNetwork,
        seedPhrase: SeedPhrase,
        birthday: BlockHeight,
        enableTor: Boolean,
    ) = synchronized(initializationLock) {
        retirePreviousSetup()
        val accepted = acceptedInitialization
        val failed = activeInitialization == null && initialization.value == WalletInitializationState.FAILED
        val request = WalletInitializationRequest.Restore(network, seedPhrase, birthday, enableTor)
        val sameUnwrittenRestore = accepted?.let { it.request == request && !it.seedWriteEntered } == true
        if (failed && sameUnwrittenRestore) {
            acceptedInitialization = null
            initialization.value = WalletInitializationState.IDLE
        }
    }

    private suspend fun finishExistingWalletInitialization(
        wallet: PersistableWallet,
        version: Long,
        setupVersion: Long,
    ) {
        val setup = walletWriteAccess.withSdkRecovery(version) {
            val current = persistableWalletProvider.getPersistableWallet()?.takeIf {
                it.network == wallet.network && it.seedPhrase == wallet.seedPhrase
            } ?: return@withSdkRecovery null
            val initialSetup = persistableWalletProvider.getSetupMode()
            // Older interrupted records have no setup kind. Preserve their existing backup preference.
            val replacement = if (current.walletInitMode == WalletInitMode.ExistingWallet && initialSetup == null) {
                current.copy(
                    birthday = current.birthday ?: current.network.saplingActivationHeight,
                    walletInitMode = WalletInitMode.RestoreWallet,
                )
            } else {
                current
            }
            if (!persistableWalletProvider.storeIfCurrent(current, replacement, version)) return@withSdkRecovery null
            initialSetup ?: WalletInitMode.ExistingWallet
        } ?: throw WalletInitializationConflictException()
        if (setup == WalletInitMode.NewWallet) {
            walletRestoringStateProvider.store(WalletRestoringState.INITIATING)
        } else {
            walletRestoringStateProvider.store(WalletRestoringState.RESTORING)
            if (setup == WalletInitMode.RestoreWallet) walletBackupFlagStorageProvider.store(true)
            restoreTimestampDataSource.getOrCreate()
        }
        persistOnboardingStateInternal(OnboardingState.READY, setupVersion)
    }

    private suspend fun finishLegacyWalletRecovery(wallet: PersistableWallet, version: Long, setupVersion: Long) {
        // The legacy marker was written only after a READY wallet lost its stored record.
        val restored = walletWriteAccess.write(version) {
            if (persistableWalletProvider.getPersistableWallet() != wallet) {
                false
            } else {
                persistOnboardingStateInternal(OnboardingState.READY, setupVersion)
                true
            }
        }
        if (restored != true) throw WalletInitializationConflictException()
    }

    private fun initializeWallet(
        request: WalletInitializationRequest,
        canStart: () -> Boolean,
        operation: suspend WalletInitializationOperation.(PersistableWallet?, Long) -> Unit
    ): Deferred<Unit> =
        synchronized(initializationLock) {
            val setupVersion = walletWriteAccess.setupAdmissionVersion
            retirePreviousSetup()
            val accepted = acceptedInitialization
            val matchesAccepted = accepted == null || accepted.request == request
            if (setupVersion == null || !canStart() || !matchesAccepted) {
                CompletableDeferred<Unit>().apply { completeExceptionally(WalletInitializationConflictException()) }
            } else {
                activeInitialization ?: startWalletInitialization(
                    accepted ?: WalletInitializationOperation(setupVersion, request, operation)
                )
            }
        }

    private fun retirePreviousSetup() {
        val accepted = acceptedInitialization ?: return
        if (accepted.setupVersion != walletWriteAccess.setupVersion.value) {
            val previous = activeInitialization
            acceptedInitialization = null
            activeInitialization = null
            initialization.value = WalletInitializationState.IDLE
            previous?.completeExceptionally(WalletInitializationConflictException())
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun startWalletInitialization(accepted: WalletInitializationOperation): Deferred<Unit> {
        val result = CompletableDeferred<Unit>()
        accepted.attempt += 1
        acceptedInitialization = accepted
        activeInitialization = result
        initialization.value = WalletInitializationState.RUNNING
        var failure: Exception? = null
        scope.launch {
            try {
                walletMutation.withLock {
                    walletWriteAccess.withWalletSetup(accepted.setupVersion) { initializeAcceptedWallet(accepted) }
                        ?: throw WalletInitializationConflictException()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: WalletInitializationConflictException) {
                failure = e
            } catch (_: Exception) {
                // SDK and storage errors can contain sensitive material.
                Twig.error { "Wallet initialization failed; the accepted operation can be retried" }
                failure = IllegalStateException("Wallet initialization failed")
            }
        }.invokeOnCompletion { cause ->
            val error = failure ?: cause?.let { IllegalStateException("Wallet initialization was interrupted") }
            synchronized(initializationLock) {
                retirePreviousSetup()
                if (activeInitialization === result) {
                    val canRetry = error != null && error !is WalletInitializationConflictException
                    if (!canRetry) acceptedInitialization = null
                    activeInitialization = null
                    initialization.value =
                        if (canRetry) WalletInitializationState.FAILED else WalletInitializationState.IDLE
                }
                if (error == null) result.complete(Unit) else result.completeExceptionally(error)
            }
        }
        return result
    }

    private suspend fun initializeAcceptedWallet(accepted: WalletInitializationOperation) {
        val version = persistableWalletProvider.writeVersion
        val stored = persistableWalletProvider.getPersistableWallet()
        val onboarding = readOnboardingState()
        val request = accepted.request
        val interruptedRecovery = onboarding == OnboardingState.CLEARING_STALE_DATA &&
            request != WalletInitializationRequest.Continue
        if (resetProgressStore.isPending.value || hasMissingWalletRecord(stored, onboarding) || interruptedRecovery) {
            throw WalletInitializationConflictException()
        }
        if (onboarding != OnboardingState.READY || stored == null) {
            val startsFresh = stored == null && request != WalletInitializationRequest.Continue
            val continuesStored = stored != null && request == WalletInitializationRequest.Continue &&
                onboarding != OnboardingState.CLEARING_STALE_DATA
            if (startsFresh || continuesStored) addressBookStorageProvider.quarantineUnboundLegacyFile()
            accepted.operation(accepted, stored, version)
        } else if (request is WalletInitializationRequest.Restore && !request.matches(stored)) {
            throw WalletInitializationConflictException()
        }
    }

    private fun hasMissingWalletRecord(stored: PersistableWallet?, onboarding: OnboardingState): Boolean =
        stored == null && hasWalletWithoutRecord(onboarding)

    private inner class WalletInitializationOperation(
        val setupVersion: Long,
        val request: WalletInitializationRequest,
        val operation: suspend WalletInitializationOperation.(PersistableWallet?, Long) -> Unit,
    ) {
        var attempt = 0
        var seedWriteEntered = false
            private set
        private var seedWriteAcknowledged = false

        suspend fun commitSeed(wallet: PersistableWallet, stored: PersistableWallet?) {
            // A write that fails to acknowledge can still leave a wallet on disk or in memory.
            seedWriteEntered = true
            storedByCurrentSetup.value = setupVersion
            if (stored == null) {
                persistableWalletProvider.store(wallet)
            } else if (!seedWriteAcknowledged) {
                persistableWalletProvider.recommitSetup(stored)
            }
            seedWriteAcknowledged = true
        }
    }

    private sealed interface WalletInitializationRequest {
        data object Create : WalletInitializationRequest

        data object Continue : WalletInitializationRequest

        data class Restore(
            val network: ZcashNetwork,
            val seedPhrase: SeedPhrase,
            val birthday: BlockHeight,
            val enableTor: Boolean
        ) : WalletInitializationRequest {
            fun matches(wallet: PersistableWallet): Boolean =
                network == wallet.network && seedPhrase == wallet.seedPhrase && birthday == wallet.birthday

            override fun toString() = "Restore"
        }
    }
}

private fun PersistableWallet.hasSameIdentityAs(other: PersistableWallet): Boolean =
    network == other.network && seedPhrase == other.seedPhrase && birthday == other.birthday

class WalletInitializationConflictException :
    IllegalStateException("A different wallet setup already owns initialization")

enum class WalletInitializationState {
    CHECKING,
    IDLE,
    INCOMPLETE,
    RUNNING,
    FAILED
}

/**
 * READY requires both the plain onboarding flag and a stored wallet, because the two live in
 * separate preference files and can diverge when the encrypted store is recreated after provable
 * corruption (MOB-1836).
 *
 * A stored wallet from an earlier setup must pass app-access authentication before onboarding
 * continues. A wallet stored by the current setup retains the first-run onboarding grant.
 */
internal fun resolveSecretState(
    isConfigurationLoaded: Boolean,
    onboardingState: OnboardingState?,
    hasWallet: Boolean,
    storedByCurrentSetup: Boolean = false,
): SecretState =
    when {
        onboardingState == null -> SecretState.UNAVAILABLE
        !isConfigurationLoaded -> SecretState.LOADING
        onboardingState == OnboardingState.READY && hasWallet -> SecretState.READY
        onboardingState != OnboardingState.NONE && !hasWallet -> SecretState.UNAVAILABLE
        hasWallet -> if (storedByCurrentSetup) SecretState.SETTING_UP else SecretState.INCOMPLETE
        else -> SecretState.NONE
    }
