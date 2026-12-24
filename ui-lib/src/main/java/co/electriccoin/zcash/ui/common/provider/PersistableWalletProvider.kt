package co.electriccoin.zcash.ui.common.provider

import cash.z.ecc.android.sdk.WalletInitMode
import cash.z.ecc.android.sdk.model.PersistableWallet
import cash.z.ecc.sdk.model.WalletRelay
import co.electriccoin.zcash.preference.EncryptedPreferenceProvider
import co.electriccoin.zcash.preference.StandardPreferenceProvider
import co.electriccoin.zcash.preference.api.PreferenceProvider
import co.electriccoin.zcash.preference.model.entry.PreferenceDefault
import co.electriccoin.zcash.preference.model.entry.PreferenceKey
import co.electriccoin.zcash.ui.common.model.OnboardingState
import co.electriccoin.zcash.ui.preference.observeStoredOnboardingState
import co.electriccoin.zcash.ui.screen.deletewallet.ResetProgressStore
import co.electriccoin.lightwallet.client.model.LightWalletEndpoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import org.json.JSONObject

enum class EndpointChange { MAINTENANCE, SWITCH, MANUAL, AUTOMATIC }

interface PersistableWalletProvider {
    val persistableWallet: Flow<PersistableWallet?>
    val sdkWallet: Flow<PersistableWallet?> get() = persistableWallet
    val sdkWalletReads: Flow<WalletSdkRead>
        get() = sdkWallet.map { WalletSdkRead(readGeneration.value, it) }
    val availabilityRead: Flow<StoredWalletAvailabilityRead>
        get() = persistableWallet.map { wallet ->
            val availability = if (wallet == null) StoredWalletAvailability.ABSENT else StoredWalletAvailability.PRESENT
            StoredWalletAvailabilityRead(null, availability)
        }
    val readGeneration: StateFlow<Long> get() = initialWalletReadGeneration
    val writeVersion: Long get() = 0

    fun retryRead() = Unit

    suspend fun store(persistableWallet: PersistableWallet)
    suspend fun storeRestore(wallet: PersistableWallet, enableTor: Boolean) {
        error("Atomic restore unavailable")
    }
    suspend fun getSetupMode(): WalletInitMode? = null
    suspend fun storeForRecovery(wallet: PersistableWallet, setupMode: WalletInitMode?) = store(wallet)

    suspend fun <T> onMigrationRoute(endpoint: LightWalletEndpoint, generation: Long, send: suspend () -> T): T =
        error("Migration transport unavailable")

    suspend fun storeIfCurrent(
        expected: PersistableWallet,
        replacement: PersistableWallet,
        version: Long,
        change: EndpointChange = EndpointChange.MAINTENANCE,
        canCommit: () -> Boolean = { true },
    ): Boolean = false

    suspend fun getPersistableWallet(): PersistableWallet?

    suspend fun requirePersistableWallet(): PersistableWallet
}

private val initialWalletReadGeneration = MutableStateFlow(0L).asStateFlow()

data class WalletSdkRead(val generation: Long, val wallet: PersistableWallet?, val expectedTor: Boolean? = null)

data class StoredWalletAvailabilityRead(val generation: Long?, val availability: StoredWalletAvailability)

enum class StoredWalletAvailability {
    CHECKING,
    PRESENT,
    ABSENT,
    UNAVAILABLE,
}

class PersistableWalletProviderImpl(
    preferenceHolder: EncryptedPreferenceProvider,
    private val walletWriteAccess: WalletWriteAccess = WalletWriteAccess(),
    resetProgressStore: ResetProgressStore? = null,
    private val standardPreferences: StandardPreferenceProvider,
    private val transport: WalletTransportAccess = WalletTransportAccess(),
) : PersistableWalletProvider {
    private val storage = PersistableWalletStorageProviderImpl(preferenceHolder)
    private val readsSuppressed = resetProgressStore?.isSdkInputSuppressed
    private val readRequests = MutableStateFlow(0L)
    override val readGeneration = readRequests.asStateFlow()
    override val writeVersion get() = walletWriteAccess.token()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val records = combine(readsSuppressed ?: flowOf(false), readRequests, ::Pair)
        .flatMapLatest { (suppressed, generation) ->
            val read = if (suppressed) flowOf(Result.success(null)) else {
                storage.observe().map { Result.success(it) }.catch { failure ->
                    if (failure !is Exception || failure is CancellationException) throw failure
                    emit(Result.failure(failure))
                }
            }
            read.map { generation to it }
        }
        .buffer(0)

    override val availabilityRead = combine(records, readRequests) { (generation, result), _ ->
        val availability = when {
            generation != readRequests.value -> StoredWalletAvailability.CHECKING
            result.isFailure -> StoredWalletAvailability.UNAVAILABLE
            result.getOrNull() != null -> StoredWalletAvailability.PRESENT
            else -> StoredWalletAvailability.ABSENT
        }
        StoredWalletAvailabilityRead(generation, availability)
    }.distinctUntilChanged()

    override val persistableWallet: Flow<PersistableWallet?> =
        combine(records, walletWriteAccess.setupPublicationPending) { (generation, read), publishing ->
            read.takeIf { generation == readRequests.value && !publishing }
        }.filterNotNull().map { read ->
            read.getOrNull()?.wallet?.normalizedSeed()
        }.distinctUntilChanged()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val readyOnboarding = combine(readRequests, walletWriteAccess.resetCompletions, ::Pair)
        .flatMapLatest { (generation, reset) ->
            flow { emitAll(standardPreferences().observeStoredOnboardingState()) }.catch { failure ->
                if (failure !is Exception || failure is CancellationException) throw failure
                emit(null)
            }.map { state -> Triple(generation, reset, state == OnboardingState.READY) }
        }

    override val sdkWalletReads = combine(
        records, readyOnboarding, walletWriteAccess.setupPublicationPending, walletWriteAccess.onboardingCommitPending,
    ) { (recordGeneration, record), (stateGeneration, reset, ready), storingRecord, storingReady ->
        val current = stateGeneration == readRequests.value && recordGeneration == stateGeneration &&
            reset == walletWriteAccess.resetCompletions.value
        val wallet =
            record.getOrNull()?.wallet?.takeIf { current && ready && !storingRecord && !storingReady }?.normalizedSeed()
        WalletSdkRead(recordGeneration, wallet, record.getOrNull()?.tor)
    }.buffer(0).distinctUntilChanged { earlier, later ->
        earlier.generation == later.generation && earlier.expectedTor == later.expectedTor &&
            sameSdkWalletInput(earlier.wallet, later.wallet)
    }

    override val sdkWallet = sdkWalletReads.map { it.wallet }.distinctUntilChanged(::sameSdkWalletInput)

    override fun retryRead() {
        readRequests.update { it + 1 }
    }

    override suspend fun store(persistableWallet: PersistableWallet) {
        walletWriteAccess.replaceWallet {
            storage.store(WalletRecord(persistableWallet, persistableWallet.walletInitMode.pendingMode()))
        }
    }

    override suspend fun storeRestore(wallet: PersistableWallet, enableTor: Boolean) {
        require(wallet.walletInitMode == WalletInitMode.RestoreWallet)
        walletWriteAccess.replaceWallet {
            storage.storeRestore(WalletRecord(wallet, WalletInitMode.RestoreWallet), enableTor)
        }
    }

    override suspend fun getSetupMode() = storage.get()?.setupMode

    override suspend fun storeForRecovery(wallet: PersistableWallet, setupMode: WalletInitMode?) {
        walletWriteAccess.replaceWallet { storage.store(WalletRecord(wallet, setupMode)) }
    }

    override suspend fun <T> onMigrationRoute(
        endpoint: LightWalletEndpoint,
        generation: Long,
        send: suspend () -> T,
    ): T = transport.whileOperating {
        check(WalletRelay.canValidate(endpoint)) { "Migration route unavailable" }
        check(getPersistableWallet()?.endpoint == endpoint && readGeneration.value == generation) {
            "Migration route changed"
        }
        send()
    }

    override suspend fun storeIfCurrent(
        expected: PersistableWallet,
        replacement: PersistableWallet,
        version: Long,
        change: EndpointChange,
        canCommit: () -> Boolean,
    ): Boolean = walletWriteAccess.write(version) {
        // Note splits also enter transport admission while holding wallet write access.
        transport.changeEndpointIfIdle {
            val current = storage.get()
            if (current == null || !sameSdkWalletInput(current.wallet, expected)) return@changeEndpointIfIdle false
            if (change == EndpointChange.SWITCH && WalletRelay.isRelay(current.wallet.endpoint)) {
                return@changeEndpointIfIdle false
            }
            val mergedWallet = replacement.copy(walletInitMode = current.wallet.walletInitMode)
            storage.storeIfAllowed(current.copy(wallet = mergedWallet), change) {
                walletWriteAccess.permits(version) && canCommit()
            }
        }
    } ?: false

    override suspend fun getPersistableWallet() =
        if (readsSuppressed?.value == true) null else storage.get()?.wallet

    internal suspend fun markProvisioned(
        expected: PersistableWallet,
        generation: Long,
        isCurrentEngine: () -> Boolean,
    ) {
        walletWriteAccess.withSdkRecovery(generation) {
            walletWriteAccess.write(generation) {
                val record = storage.get() ?: return@write
                val current = record.wallet
                if (current == expected && current.walletInitMode == expected.walletInitMode && isCurrentEngine()) {
                    val completed = record.copy(wallet = current.copy(walletInitMode = WalletInitMode.ExistingWallet))
                    storage.storeIfAllowed(completed) {
                        walletWriteAccess.permits(generation) && isCurrentEngine()
                    }
                }
            }
        }
    }

    override suspend fun requirePersistableWallet() = checkNotNull(getPersistableWallet())
}

private interface PersistableWalletStorageProvider : NullableStorageProvider<WalletRecord>

private class PersistableWalletStorageProviderImpl(
    override val preferenceHolder: EncryptedPreferenceProvider,
) : BaseNullableStorageProvider<WalletRecord>(),
    PersistableWalletStorageProvider {
    override val default = PersistableWalletPreferenceDefault(PreferenceKey("persistable_wallet"))

    suspend fun storeRestore(record: WalletRecord, enableTor: Boolean) {
        preferenceHolder().putStringsWithRollback(
            mapOf(default.key to record.encode(), TorPreference.key to enableTor.toString())
        )
    }

    suspend fun storeIfAllowed(
        record: WalletRecord,
        change: EndpointChange = EndpointChange.MAINTENANCE,
        canCommit: () -> Boolean,
    ): Boolean {
        val preferences = preferenceHolder()
        // All selection writes hold WalletWriteAccess. A same-endpoint manual pin changes only the mode.
        if (change == EndpointChange.SWITCH && preferences.getString(serverSelectionKey) == "false") return false
        return if (change == EndpointChange.AUTOMATIC || change == EndpointChange.MANUAL) {
            val values = mapOf(
                default.key to record.encode(),
                serverSelectionKey to (change == EndpointChange.AUTOMATIC).toString(),
            )
            preferences.putStringsWithRollbackIfAllowed(values, canCommit)
        } else {
            preferences.putStringWithRollbackIfAllowed(default.key, record.encode(), canCommit)
        }
    }
}

private class PersistableWalletPreferenceDefault(
    override val key: PreferenceKey
) : PreferenceDefault<WalletRecord?> {
    override suspend fun getValue(preferenceProvider: PreferenceProvider) =
        preferenceProvider.getString(key)?.let { stored ->
            runCatchingRecoverable {
                val payload = JSONObject(stored)
                val mode = payload.setupMode(WALLET_PROVISIONING) ?: WalletInitMode.ExistingWallet
                val saved = PersistableWallet.from(payload)
                WalletRecord(
                    saved.copy(walletInitMode = mode, endpoint = WalletRelay.resolve(saved.endpoint)),
                    payload.setupMode(WALLET_SETUP),
                    preferenceProvider.getString(TorPreference.key) == "true",
                )
            }.getOrElse {
                // Parse errors can include decrypted wallet fields.
                throw IllegalStateException("Could not read the stored wallet record")
            }
        }

    override suspend fun putValue(
        preferenceProvider: PreferenceProvider,
        newValue: WalletRecord?
    ) = preferenceProvider.putStringWithRollback(key, newValue?.encode())
}

private const val WALLET_SETUP = "app_wallet_setup"
private const val WALLET_PROVISIONING = "app_wallet_provisioning"

private data class WalletRecord(
    val wallet: PersistableWallet,
    val setupMode: WalletInitMode?,
    val tor: Boolean = false,
) {
    fun encode(): String = wallet.copy(endpoint = WalletRelay.forStorage(wallet.endpoint)).toJson().apply {
        put(WALLET_PROVISIONING, wallet.walletInitMode.setupValue())
        put(WALLET_SETUP, setupMode.setupValue())
    }.toString()
}

private fun JSONObject.setupMode(field: String): WalletInitMode? = when (opt(field)) {
    "new" -> WalletInitMode.NewWallet
    "restore" -> WalletInitMode.RestoreWallet
    null -> null
    else -> error("Unsupported stored wallet setup mode")
}

private fun WalletInitMode.pendingMode(): WalletInitMode? = takeUnless { it == WalletInitMode.ExistingWallet }

private fun WalletInitMode?.setupValue(): String? = when (this) {
    WalletInitMode.NewWallet -> "new"
    WalletInitMode.RestoreWallet -> "restore"
    WalletInitMode.ExistingWallet, null -> null
}

private fun PersistableWallet.normalizedSeed(): PersistableWallet =
    copy(seedPhrase = seedPhrase.copy(split = seedPhrase.split.map { it.trim() }))

internal fun sameSdkWalletInput(first: PersistableWallet?, second: PersistableWallet?): Boolean =
    if (first == null || second == null) {
        first == second
    } else {
        // Retiring a completed mode only changes the next cold start. Keep its live SDK engine.
        first.network == second.network && first.seedPhrase == second.seedPhrase &&
            first.birthday == second.birthday && first.endpoint == second.endpoint
    }
