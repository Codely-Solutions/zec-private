package co.electriccoin.zcash.ui.screen.deletewallet

import android.content.Context
import android.content.SharedPreferences
import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.WalletInitMode
import cash.z.ecc.android.sdk.model.Account
import cash.z.ecc.android.sdk.model.Zip32AccountIndex
import cash.z.ecc.android.sdk.model.PersistableWallet
import cash.z.ecc.android.sdk.model.SeedPhrase
import cash.z.ecc.android.sdk.model.ZcashNetwork
import co.electriccoin.lightwallet.client.model.LightWalletEndpoint
import co.electriccoin.zcash.global.WalletSdkTransportGate
import co.electriccoin.zcash.global.hideResetWallet
import co.electriccoin.zcash.global.keepProvisionedEngine
import co.electriccoin.zcash.preference.AndroidPreferenceProvider
import co.electriccoin.zcash.preference.EncryptedPreferenceProvider
import co.electriccoin.zcash.preference.StandardPreferenceProvider
import co.electriccoin.zcash.preference.api.PreferenceProvider
import co.electriccoin.zcash.preference.model.entry.PreferenceKey
import co.electriccoin.zcash.ui.common.model.OnboardingState
import co.electriccoin.zcash.ui.common.provider.DirectorySync
import co.electriccoin.zcash.ui.common.provider.LightWalletEndpointProvider
import co.electriccoin.zcash.ui.common.provider.IsTorEnabledStorageProviderImpl
import co.electriccoin.zcash.ui.common.provider.PersistableWalletProviderImpl
import co.electriccoin.zcash.ui.common.provider.StoredWalletAvailability
import co.electriccoin.zcash.ui.common.provider.StoredWalletDecodeException
import co.electriccoin.zcash.ui.common.provider.WalletProvisioning
import co.electriccoin.zcash.ui.common.provider.WalletServerSelection
import co.electriccoin.zcash.ui.common.provider.WalletTransportAccess
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.preference.StandardPreferenceKeys
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WalletSdkInputCommitTest {
    @get:Rule val directory = TemporaryFolder()

    private val candidate = PersistableWallet(
        network = ZcashNetwork.Mainnet,
        endpoint = LightWalletEndpoint("fixture.invalid", 443, true),
        birthday = null,
        seedPhrase = SeedPhrase(List(SeedPhrase.SEED_PHRASE_SIZE) { "abandon" }),
        walletInitMode = WalletInitMode.NewWallet
    )

    @Test
    fun aFailedSeedCommitPublishesOnlyAfterAnAcknowledgedRetry() = runTest {
        val storage = CommitFixture()
        val walletProvider = provider(storage)
        val sdkWallets = observeSdkInput(walletProvider)

        assertFailsWith<IOException> { walletProvider.store(candidate) }
        assertUncommitted(walletProvider, sdkWallets, storage)

        storage.failCommit = false
        walletProvider.store(candidate)
        runCurrent()

        assertEquals(listOf(null, candidate.seedPhrase), sdkWallets.map { it?.seedPhrase })
        assertEquals(candidate.seedPhrase, walletProvider.getPersistableWallet()?.seedPhrase)
        val cold = provider(CommitFixture(storage.durable)).sdkWalletReads.first().wallet
        assertEquals(candidate.seedPhrase, cold?.seedPhrase)
        assertEquals(WalletInitMode.NewWallet, cold?.walletInitMode)
    }

    @Test
    fun sdkWalletInputWaitsForTheCommittedSetupGeneration() = runTest {
        val cached = MutableStateFlow<String?>(null)
        val visibleInStorage = CompletableDeferred<Unit>()
        val allowCommit = CompletableDeferred<Unit>()
        val storageKey = PreferenceKey("persistable_wallet")
        val backing = mockk<PreferenceProvider> {
            every { observe(storageKey) } returns cached
            coEvery { getString(storageKey) } answers { cached.value }
            coEvery { putStringWithRollback(storageKey, any()) } coAnswers {
                cached.value = secondArg()
                visibleInStorage.complete(Unit)
                allowCommit.await()
            }
        }
        val encrypted = mockk<EncryptedPreferenceProvider> {
            coEvery { this@mockk.invoke() } returns backing
        }
        val access = WalletWriteAccess()
        val walletProvider = PersistableWalletProviderImpl(encrypted, endpointProvider(), access)
        val openings = mutableListOf<Long>()
        backgroundScope.launch {
            walletProvider.sdkWalletReads.collect { if (it.wallet != null) openings += access.token() }
        }
        runCurrent()
        val original = access.token()
        val store = launch { walletProvider.store(candidate) }
        visibleInStorage.await()
        runCurrent()
        assertTrue(openings.isEmpty())
        assertEquals(original, access.token())

        allowCommit.complete(Unit)
        store.join()
        runCurrent()
        assertEquals(listOf(original + 1), openings)
        walletProvider.recommitSetup(candidate)
        runCurrent()
        assertEquals(listOf(original + 1), openings)
        assertEquals(original + 1, access.token())
    }

    @Test
    fun aCancelledFailedCommitPublishesNoSeed() = runTest {
        val storage = CommitFixture()
        val walletProvider = provider(storage)
        val sdkWallets = observeSdkInput(walletProvider)
        val initialWrite = launch {
            try {
                walletProvider.store(candidate)
            } catch (_: IOException) {
                // The failed commit is allowed to surface while cancellation is propagating.
            }
        }
        storage.onCommit = {
            storage.onCommit = null
            initialWrite.cancel()
        }

        runCurrent()

        assertTrue(initialWrite.isCancelled)
        assertUncommitted(walletProvider, sdkWallets, storage)
    }

    @Test
    fun malformedWalletRecordLeavesOnlyASanitizedDecodeError() = runTest {
        val marker = "synthetic-sensitive-field"
        val serialized = "{\"seedPhrase\": \"" + marker
        val storage = CommitFixture(serialized)

        val error = assertFailsWith<StoredWalletDecodeException> { provider(storage).getPersistableWallet() }

        assertTrue(marker !in error.stackTraceToString())
        assertNull(error.cause)
        assertEquals(serialized, storage.durable)
    }

    @Test
    fun unreadableRecordWithholdsSdkInputUntilTheUserRetries() = runTest {
        val storage = CommitFixture("{synthetic-unreadable}")
        val walletProvider = provider(storage)
        val availability = mutableListOf<StoredWalletAvailability>()
        val sdkInputs = mutableListOf<PersistableWallet?>()
        backgroundScope.launch { walletProvider.availability.collect { availability += it } }
        backgroundScope.launch { walletProvider.persistableWallet.collect { sdkInputs += it } }
        runCurrent()

        assertEquals(listOf(StoredWalletAvailability.UNAVAILABLE), availability)
        assertEquals(listOf<PersistableWallet?>(null), sdkInputs)
        assertEquals("{synthetic-unreadable}", storage.durable)

        storage.replaceFixtureBytes(candidate.toJson().toString())
        walletProvider.retryRead()
        runCurrent()

        assertEquals(
            listOf(StoredWalletAvailability.UNAVAILABLE, StoredWalletAvailability.PRESENT),
            availability.filterNot { it == StoredWalletAvailability.CHECKING },
        )
        assertEquals(listOf(null, candidate.seedPhrase), sdkInputs.map { it?.seedPhrase })
    }

    @Test
    fun coldPendingResetSkipsUnreadableWalletHydration() = runTest {
        val context = mockk<Context> { every { noBackupFilesDir } returns directory.root }
        ResetProgressStore(context, DirectorySync {}).store(ResetStage.ERASE_SDK)
        val pending = ResetProgressStore(context, DirectorySync {})
        val storage = CommitFixture("{synthetic-unreadable}")
        val walletProvider = provider(storage, pending)

        assertTrue(pending.isPending.value)
        assertNull(walletProvider.persistableWallet.first())
        assertNull(walletProvider.getPersistableWallet())
        assertEquals("{synthetic-unreadable}", storage.durable)
    }

    @Test
    fun completedResetRereadsAFailedTorChoiceBeforeAdmittingTheReplacementWallet() = runTest {
        val context = mockk<Context> { every { noBackupFilesDir } returns directory.root }
        val reset = ResetProgressStore(context, DirectorySync {})
        val access = WalletWriteAccess(reset)
        val storage = CommitFixture().apply { failCommit = false }
        val wallets = provider(storage, reset, access = access)
        wallets.store(candidate)
        val key = PreferenceKey("is_tor_Enabled")
        var storedTor: String? = "bad mode"
        val raw = mockk<PreferenceProvider> {
            every { observe(key) } returns flow { emit(storedTor) }
            coEvery { getString(key) } answers { storedTor }
        }
        val encrypted = mockk<EncryptedPreferenceProvider> { coEvery { this@mockk.invoke() } returns raw }
        val tor = IsTorEnabledStorageProviderImpl(encrypted)
        val transport = WalletSdkTransportGate()
        val generation = wallets.readGeneration
        val inputs = mutableListOf<PersistableWallet?>()
        backgroundScope.launch { transport.transportInput(tor.observe(), generation).collect {} }
        backgroundScope.launch {
            val current = transport.walletDecisions(wallets.sdkWalletReads.hideResetWallet(reset), generation)
            reset.trackWalletInput(transport.walletInput(current, generation)).collect { inputs += it }
        }
        runCurrent()
        assertEquals(false, transport.readiness.value?.verified)
        assertNull(inputs.last())

        val oldGeneration = generation.value
        reset.store(ResetStage.CLEAR_PREFERENCES)
        access.beginReset()
        storage.replaceFixtureBytes(null)
        storedTor = null
        runCurrent()
        assertEquals(oldGeneration, generation.value)
        assertNull(inputs.last())

        reset.store(null)
        access.finishReset()
        val restored = candidate.copy(walletInitMode = WalletInitMode.RestoreWallet)
        wallets.store(restored)
        runCurrent()

        assertEquals(oldGeneration + 1, generation.value)
        assertEquals(true, transport.readiness.value?.verified)
        assertEquals(WalletInitMode.RestoreWallet, inputs.last()?.walletInitMode)
    }

    @Test
    fun recoveredSdkInputUsesExplicitRestoreModeForTheCurrentWallet() = runTest {
        val storage = CommitFixture().apply { failCommit = false }
        val walletProvider = provider(storage)
        val sdkWallets = observeSdkInput(walletProvider)
        walletProvider.store(candidate)
        runCurrent()
        assertEquals(WalletInitMode.NewWallet, sdkWallets.last()?.walletInitMode)

        val original = walletProvider.requirePersistableWallet()
        val restored = original.copy(
            birthday = original.network.saplingActivationHeight,
            walletInitMode = WalletInitMode.RestoreWallet,
        )
        assertTrue(walletProvider.storeIfCurrent(original, restored, walletProvider.writeVersion))
        walletProvider.retryRead()
        // Another SDK model construction can replace the pinned SDK's process-global mode.
        candidate.copy(walletInitMode = WalletInitMode.ExistingWallet)
        runCurrent()
        assertEquals(WalletInitMode.RestoreWallet, sdkWallets.last()?.walletInitMode)
        val cold = provider(CommitFixture(storage.durable)).sdkWalletReads.first().wallet
        assertEquals(WalletInitMode.RestoreWallet, cold?.walletInitMode)
        assertEquals(restored.birthday, cold?.birthday)

        val newWallet = candidate.copy(
            endpoint = LightWalletEndpoint("different.fixture.invalid", 443, true),
            seedPhrase = SeedPhrase(List(SeedPhrase.SEED_PHRASE_SIZE) { "ability" }),
            walletInitMode = WalletInitMode.NewWallet,
        )
        walletProvider.store(newWallet)
        runCurrent()
        assertEquals(newWallet.endpoint, sdkWallets.last()?.endpoint)
        assertEquals(WalletInitMode.NewWallet, sdkWallets.last()?.walletInitMode)
    }

    @Test
    fun resetClosingAdmissionDuringAQueuedEndpointWritePreservesTheOriginalRecord() = runTest {
        val storage = CommitFixture().apply { failCommit = false }
        val access = WalletWriteAccess()
        val walletProvider = provider(storage, access = access)
        walletProvider.store(candidate)
        val replacement = LightWalletEndpoint("other.fixture.invalid", 443, true)
        var acknowledged = false
        storage.onStage = { launch(start = CoroutineStart.UNDISPATCHED) { access.beginReset() } }

        assertFalse(walletProvider.storeServerSelection(
            WalletServerSelection(replacement, isAutomatic = true),
            walletProvider.writeVersion,
        ) { acknowledged = true })
        assertFalse(acknowledged)
        assertEquals(candidate.endpoint, provider(CommitFixture(storage.durable)).getPersistableWallet()?.endpoint)
    }

    @Test
    fun onlyTheExpectedNativeAccountCompletesProvisioningForFutureReads() = runTest {
        val storage = CommitFixture().apply { failCommit = false }
        val walletProvider = provider(storage)
        val sdkWallets = observeSdkInput(walletProvider)
        walletProvider.store(candidate)
        runCurrent()
        val transport = WalletSdkTransportGate()
        val walletTransport = WalletTransportAccess(transport)
        val provisioning = WalletProvisioning(walletProvider, transport, walletTransport)
        val engine = mockk<Synchronizer> { every { network } returns candidate.network }
        val wrongAccount = mockk<Account> {
            every { hdAccountIndex } returns Zip32AccountIndex.new(0)
            every { keySource } returns "zashi"
            every { ufvk } returns "different-test-key"
        }
        val account = mockk<Account> {
            every { hdAccountIndex } returns Zip32AccountIndex.new(0)
            every { keySource } returns "zashi"
            every { ufvk } returns "matching-test-key"
        }
        fun coldStore() = provider(CommitFixture(storage.durable))
        provisioning.confirm(engine, listOf(account), null, { true }) { error("unidentified account source") }
        provisioning.confirm(engine, listOf(wrongAccount), "zashi", { true }) { "matching-test-key" }
        assertEquals(WalletInitMode.NewWallet, coldStore().sdkWalletReads.first().wallet?.walletInitMode)

        var current = true
        provisioning.confirm(engine, listOf(account), "zashi", { current }) {
            current = false
            "matching-test-key"
        }
        assertEquals(WalletInitMode.NewWallet, coldStore().sdkWalletReads.first().wallet?.walletInitMode)

        current = true
        storage.onStage = { current = false }
        provisioning.confirm(engine, listOf(account), "zashi", { current }) { "matching-test-key" }
        storage.onStage = null
        assertFalse(walletTransport.isRetired(engine))
        assertEquals(WalletInitMode.NewWallet, coldStore().sdkWalletReads.first().wallet?.walletInitMode)

        storage.failCommit = true
        assertFailsWith<IOException> {
            provisioning.confirm(engine, listOf(account), "zashi", { true }) { "matching-test-key" }
        }
        assertFalse(walletTransport.isRetired(engine))
        assertEquals(WalletInitMode.NewWallet, coldStore().sdkWalletReads.first().wallet?.walletInitMode)
        storage.failCommit = false

        val release = CompletableDeferred<Unit>()
        val active = launch { walletTransport.whileOperating { release.await() } }
        runCurrent()
        val confirmation = launch {
            provisioning.confirm(engine, listOf(account), "zashi", { true }) { "matching-test-key" }
        }
        runCurrent()
        assertFalse(confirmation.isCompleted)
        assertEquals(WalletInitMode.NewWallet, sdkWallets.last()?.walletInitMode)
        release.complete(Unit)
        active.join()
        confirmation.join()
        runCurrent()
        assertFalse(walletTransport.isRetired(engine))
        assertEquals(
            listOf(null, WalletInitMode.NewWallet, WalletInitMode.ExistingWallet),
            sdkWallets.map { it?.walletInitMode },
        )
        assertEquals(WalletInitMode.ExistingWallet, coldStore().sdkWalletReads.first().wallet?.walletInitMode)
        assertEquals(WalletInitMode.NewWallet, coldStore().getSetupMode())
        val staleUpdate = candidate.copy(endpoint = LightWalletEndpoint("other.fixture.invalid", 443, true))
        assertFalse(walletProvider.storeIfCurrent(candidate, staleUpdate, walletProvider.writeVersion))
        assertEquals(candidate.endpoint, coldStore().sdkWalletReads.first().wallet?.endpoint)
    }

    @Test
    fun provisioningChangesTheNextOpenWithoutReplacingTheCurrentScan() = runTest {
        val existing = candidate.copy(walletInitMode = WalletInitMode.ExistingWallet)
        val restored = candidate.copy(walletInitMode = WalletInitMode.RestoreWallet)
        val moved = existing.copy(endpoint = LightWalletEndpoint("changed.fixture.invalid", 443, true))
        val observed = mutableListOf<PersistableWallet?>()
        kotlinx.coroutines.flow.flowOf(candidate, existing, restored, existing, moved, null, existing)
            .keepProvisionedEngine()
            .collect { observed += it }
        assertEquals(listOf(candidate, restored, moved, null, existing), observed)
    }

    @Test
    fun legacyIncompleteWalletWaitsForTheAcknowledgedRestoreAtTheSameBirthday() = runTest {
        val legacy = candidate.copy(
            birthday = candidate.network.saplingActivationHeight,
            walletInitMode = WalletInitMode.ExistingWallet,
        )
        val storage = CommitFixture(legacy.toJson().toString()).apply { failCommit = false }
        val onboarding = MutableStateFlow(OnboardingState.NONE.toNumber().toString())
        val raw = mockk<PreferenceProvider> {
            every { observe(StandardPreferenceKeys.ONBOARDING_STATE.key) } returns onboarding
            coEvery { getString(StandardPreferenceKeys.ONBOARDING_STATE.key) } answers { onboarding.value }
        }
        val prefs = mockk<StandardPreferenceProvider> { coEvery { this@mockk.invoke() } returns raw }
        val walletProvider = provider(storage, standardPreferences = prefs)
        val opens = mutableListOf<WalletInitMode?>()
        backgroundScope.launch { walletProvider.sdkWalletReads.collect { opens += it.wallet?.walletInitMode } }
        runCurrent()
        assertEquals(StoredWalletAvailability.PRESENT, walletProvider.availability.first())
        assertEquals(legacy.birthday, walletProvider.requirePersistableWallet().birthday)
        assertEquals(listOf<WalletInitMode?>(null), opens)
        val restore = legacy.copy(walletInitMode = WalletInitMode.RestoreWallet)
        assertTrue(walletProvider.storeIfCurrent(legacy, restore, walletProvider.writeVersion))
        runCurrent()
        assertEquals(listOf<WalletInitMode?>(null, WalletInitMode.RestoreWallet), opens)
    }

    @Test
    fun invalidOnboardingMetadataClosesNativeAdmissionForLegacyAndCurrentWallets() = runTest {
        for (mode in listOf(WalletInitMode.ExistingWallet, WalletInitMode.NewWallet)) {
            val wallet = candidate.copy(walletInitMode = mode)
            val legacyRecord = wallet.takeIf { mode == WalletInitMode.ExistingWallet }?.toJson()?.toString()
            val storage = CommitFixture(legacyRecord).apply { failCommit = false }
            val onboarding = MutableStateFlow("99")
            val raw = mockk<PreferenceProvider> {
                every { observe(StandardPreferenceKeys.ONBOARDING_STATE.key) } returns onboarding
                coEvery { getString(StandardPreferenceKeys.ONBOARDING_STATE.key) } answers { onboarding.value }
            }
            val prefs = mockk<StandardPreferenceProvider> { coEvery { this@mockk.invoke() } returns raw }
            val wallets = provider(storage, standardPreferences = prefs)
            if (legacyRecord == null) wallets.store(wallet)
            val sdkWallets = mutableListOf<PersistableWallet?>()
            backgroundScope.launch { wallets.sdkWalletReads.collect { sdkWallets += it.wallet } }
            runCurrent()
            assertEquals(listOf<PersistableWallet?>(null), sdkWallets)
            assertNull(wallets.getPersistableWallet(requireSdkAdmission = true))
            assertEquals(wallet.seedPhrase, wallets.requirePersistableWallet().seedPhrase)

            onboarding.value = OnboardingState.READY.toNumber().toString()
            runCurrent()
            assertEquals(mode, sdkWallets.last()?.walletInitMode)
            assertEquals(wallet.seedPhrase, wallets.getPersistableWallet(requireSdkAdmission = true)?.seedPhrase)
            onboarding.value = "not an ordinal"
            runCurrent()
            assertNull(sdkWallets.last())
            assertNull(wallets.getPersistableWallet(requireSdkAdmission = true))
            assertEquals(wallet.seedPhrase, wallets.requirePersistableWallet().seedPhrase)
        }
    }

    @Test
    fun retiredEndpointNormalizationKeepsManualRoutingAndCompletesTheSameProvisioning() = runTest {
        val retired = candidate.copy(endpoint = LightWalletEndpoint("eu2.zec.stardust.rest", 443, true))
        val storage = CommitFixture().apply { failCommit = false }
        val wallets = provider(storage)
        wallets.store(retired)
        val generation = wallets.writeVersion
        val selection = WalletServerSelection(candidate.endpoint, isAutomatic = false)
        assertEquals(retired, wallets.getPersistableWallet())
        assertEquals(selection, wallets.getServerSelection())
        assertEquals(selection, wallets.serverSelection.first())
        val engine = mockk<Synchronizer> { every { network } returns candidate.network }
        val account = mockk<Account> {
            every { hdAccountIndex } returns Zip32AccountIndex.new(0)
            every { keySource } returns "zashi"
            every { ufvk } returns "matching-test-key"
        }
        val transport = WalletSdkTransportGate()
        val walletTransport = WalletTransportAccess(transport)
        val provisioning = WalletProvisioning(wallets, transport, walletTransport)
        val derived = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val confirmation = launch {
            provisioning.confirm(engine, listOf(account), "zashi", { true }) {
                assertEquals(retired, it)
                derived.complete(Unit)
                resume.await()
                "matching-test-key"
            }
        }

        derived.await()
        assertTrue(wallets.storeIfCurrent(retired, candidate, generation))
        assertEquals(selection, wallets.getServerSelection())
        assertFalse(walletTransport.isRetired(engine))
        resume.complete(Unit)
        confirmation.join()

        val cold = provider(CommitFixture(storage.durable))
        assertEquals(candidate.copy(walletInitMode = WalletInitMode.ExistingWallet), cold.getPersistableWallet())
        assertEquals(WalletInitMode.NewWallet, cold.getSetupMode())
        assertEquals(selection, cold.getServerSelection())
        assertFalse(walletTransport.isRetired(engine))
    }

    private suspend fun TestScope.assertUncommitted(
        walletProvider: PersistableWalletProviderImpl,
        sdkWallets: List<PersistableWallet?>,
        storage: CommitFixture,
    ) {
        runCurrent()
        assertEquals(listOf<PersistableWallet?>(null), sdkWallets)
        assertNull(walletProvider.getPersistableWallet())
        assertNull(provider(CommitFixture(storage.durable)).getPersistableWallet())
    }

    private fun TestScope.observeSdkInput(walletProvider: PersistableWalletProviderImpl): List<PersistableWallet?> {
        val context = mockk<Context> { every { noBackupFilesDir } returns directory.root }
        val resetProgress = ResetProgressStore(context, DirectorySync {})
        val sdkWallets = mutableListOf<PersistableWallet?>()
        backgroundScope.launch {
            walletProvider.persistableWallet.hideResetWallet(resetProgress).collect { sdkWallets += it }
        }
        runCurrent()
        assertEquals(listOf<PersistableWallet?>(null), sdkWallets)
        return sdkWallets
    }

    private fun TestScope.provider(
        storage: CommitFixture,
        resetProgressStore: ResetProgressStore? = null,
        standardPreferences: StandardPreferenceProvider? = null,
        access: WalletWriteAccess = WalletWriteAccess(resetProgressStore),
    ): PersistableWalletProviderImpl {
        val android = AndroidPreferenceProvider(storage.preferences, StandardTestDispatcher(testScheduler))
        val encryptedHolder = mockk<EncryptedPreferenceProvider> { coEvery { this@mockk.invoke() } returns android }
        return PersistableWalletProviderImpl(
            encryptedHolder, endpointProvider(), walletWriteAccess = access, resetProgressStore = resetProgressStore,
            standardPreferences = standardPreferences,
        )
    }

    private fun endpointProvider() = mockk<LightWalletEndpointProvider> {
        every { getDefaultEndpoint() } returns candidate.endpoint
        every { getDecommissionedHosts() } returns setOf("eu2.zec.stardust.rest", "jp.zec.stardust.rest")
    }

    /** Like SharedPreferences, publishes the new in-memory value even on a failed disk commit. */
    private class CommitFixture(initial: String? = null) {
        var durable = initial
            private set
        var failCommit = true
        var onCommit: (() -> Unit)? = null
        var onStage: (() -> Unit)? = null
        private var cached = initial
        private var staged = initial
        private val listeners = mutableSetOf<SharedPreferences.OnSharedPreferenceChangeListener>()

        fun replaceFixtureBytes(value: String?) {
            cached = value
            durable = value
        }

        val preferences = mockk<SharedPreferences> {
            every { getString(any(), null) } answers { cached }
            every { getString("is_server_selection_automatic", null) } returns null
            every { registerOnSharedPreferenceChangeListener(any()) } answers { listeners.add(firstArg()) }
            every { unregisterOnSharedPreferenceChangeListener(any()) } answers { listeners.remove(firstArg()) }
        }

        init {
            val editor = mockk<SharedPreferences.Editor> {
                every { putString(any(), any()) } answers {
                    staged = secondArg()
                    onStage?.invoke()
                    this@mockk
                }
                every { commit() } answers {
                    cached = staged
                    onCommit?.invoke()
                    listeners.forEach { it.onSharedPreferenceChanged(preferences, "persistable_wallet") }
                    if (!failCommit) durable = staged
                    !failCommit
                }
            }
            every { preferences.edit() } returns editor
        }
    }
}
