package co.electriccoin.zcash.ui.common.repository

import android.app.Application
import android.content.res.Resources
import androidx.biometric.BiometricManager
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.WalletInitMode
import cash.z.ecc.android.sdk.model.BlockHeight
import cash.z.ecc.android.sdk.model.FastestServersResult
import cash.z.ecc.android.sdk.model.PersistableWallet
import cash.z.ecc.android.sdk.fixture.WalletFixture
import cash.z.ecc.android.sdk.model.SeedPhrase
import cash.z.ecc.android.sdk.model.ZcashNetwork
import cash.z.ecc.sdk.type.fromResources
import co.electriccoin.lightwallet.client.model.LightWalletEndpoint
import co.electriccoin.zcash.configuration.model.map.Configuration
import co.electriccoin.zcash.global.WalletSdkTransportGate
import co.electriccoin.zcash.preference.EncryptedPreferenceProvider
import co.electriccoin.zcash.preference.StandardPreferenceProvider
import co.electriccoin.zcash.preference.api.PreferenceProvider
import co.electriccoin.zcash.preference.model.entry.PreferenceKey
import co.electriccoin.zcash.spackle.AndroidApiVersion
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.AccountSelectionAvailability
import co.electriccoin.zcash.ui.common.datasource.AccountSelectionReadState
import co.electriccoin.zcash.ui.common.datasource.RestoreTimestampDataSource
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.OnboardingState
import co.electriccoin.zcash.ui.common.model.WalletRestoringState
import co.electriccoin.zcash.ui.common.provider.GetMonotonicTimeProvider
import co.electriccoin.zcash.ui.common.provider.GetVersionInfoProvider
import co.electriccoin.zcash.ui.common.provider.AddressBookStorageProvider
import co.electriccoin.zcash.ui.common.provider.IsIronwoodAnnouncementShownStorageProvider
import co.electriccoin.zcash.ui.common.provider.IsTorEnabledStorageProvider
import co.electriccoin.zcash.ui.common.provider.IsTorEnabledStorageProviderImpl
import co.electriccoin.zcash.ui.common.provider.LightWalletEndpointProvider
import co.electriccoin.zcash.ui.common.provider.PersistableWalletProvider
import co.electriccoin.zcash.ui.common.provider.StoredWalletAvailability
import co.electriccoin.zcash.ui.common.provider.StoredWalletAvailabilityRead
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.WalletBackupFlagStorageProvider
import co.electriccoin.zcash.ui.common.provider.WalletRestoringStateProvider
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.provider.WalletTransportAccess
import co.electriccoin.zcash.ui.common.provider.hasInactiveSdkWalletData
import co.electriccoin.zcash.ui.common.usecase.IsTorEnabledUseCase
import co.electriccoin.zcash.ui.common.usecase.RestoreWalletUseCase
import co.electriccoin.zcash.ui.common.viewmodel.AuthenticationUIState
import co.electriccoin.zcash.ui.common.viewmodel.AuthenticationViewModel
import co.electriccoin.zcash.ui.common.viewmodel.SecretState
import co.electriccoin.zcash.ui.common.viewmodel.WalletViewModel
import co.electriccoin.zcash.ui.fixture.VersionInfoFixture
import co.electriccoin.zcash.ui.preference.StandardPreferenceKeys
import com.zodl.slipstream.SlipstreamSynchronizer
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.setMain
import java.io.IOException
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import co.electriccoin.zcash.ui.screen.deletewallet.ResetProgressStore
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Regression coverage for MOB-1836: the onboarding flag ([OnboardingState]) and the stored wallet
 * live in separate preference files and can diverge when the encrypted store is recreated after
 * provable corruption. [resolveSecretState] and [WalletRepositoryImpl.init]'s self-heal must keep
 * a wallet-less app from ever presenting [SecretState.READY].
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Suppress("LargeClass") // Keep interrupted setup transitions with the shared persistence/reconstruction fixture.
class WalletRepositoryImplTest {
    private val scopes = mutableListOf<CoroutineScope>()

    @get:Rule val directory = TemporaryFolder()

    @BeforeTest
    fun setUp() {
        mockkObject(PersistableWallet.Companion)
        coEvery { PersistableWallet.new(any(), any(), any(), any()) } returns mockk(relaxed = true)

        mockkObject(Synchronizer.Companion)
        mockkObject(SlipstreamSynchronizer.Companion)
    }

    @Test
    fun emptyBenchmarkCanRetryAndWithdrawsReadinessWhenItsEngineCloses() = runTest {
        val engines = MutableStateFlow<Synchronizer?>(null)
        val result = MutableStateFlow<FastestServersResult>(FastestServersResult.Measuring)
        val empty = mockk<FastestServersResult.Done> { every { servers } returns emptyList() }
        val starts = AtomicInteger()
        val engine = mockk<Synchronizer> {
            coEvery { getFastestServers(any()) } coAnswers {
                if (starts.getAndIncrement() == 0) result else flowOf(FastestServersResult.Measuring)
            }
        }
        val replacement = mockk<Synchronizer> {
            coEvery { getFastestServers(any()) } returns flowOf(empty)
        }
        val provider = mockk<SynchronizerProvider>(relaxed = true) { every { synchronizer } returns engines }
        val (repository, _) = newRepository(OnboardingState.NONE, null, synchronizerOverride = provider)
        repository.useTestScope(testScheduler)
        backgroundScope.launch { repository.fastestEndpoints.collect {} }
        val unavailable = repository.fastestEndpoints.first { !it.isAvailable && !it.isLoading }
        assertFalse(unavailable.canRefresh)

        engines.value = engine
        assertFalse(repository.fastestEndpoints.first { it.isAvailable && it.isLoading }.canRefresh)
        result.value = empty
        assertEquals(emptyList(), repository.fastestEndpoints.first { it.canRefresh }.servers)
        repository.refreshFastestServers()
        repository.fastestEndpoints.first { it.isAvailable && it.isLoading }
        assertEquals(2, starts.get())

        engines.value = null
        assertFalse(repository.fastestEndpoints.first { !it.isAvailable && !it.isLoading }.canRefresh)
        repository.refreshFastestServers()
        runCurrent()
        assertEquals(2, starts.get())
        engines.value = replacement
        assertEquals(emptyList(), repository.fastestEndpoints.first { it.canRefresh }.servers)
        coVerify(exactly = 1) { replacement.getFastestServers(any()) }
    }

    @Test
    fun anEngineReplacementKeepsACompletedNonemptyRanking() = runTest {
        val endpoint = LightWalletEndpoint("benchmark.example.invalid", 443, true)
        val completed = mockk<FastestServersResult.Done> { every { servers } returns listOf(endpoint) }
        val engine = mockk<Synchronizer> {
            coEvery { getFastestServers(any()) } returns flowOf(completed)
        }
        val replacement = mockk<Synchronizer>()
        val engines = MutableStateFlow<Synchronizer?>(engine)
        val provider = mockk<SynchronizerProvider>(relaxed = true) { every { synchronizer } returns engines }
        val (repository, _) = newRepository(OnboardingState.NONE, null, synchronizerOverride = provider)
        backgroundScope.launch { repository.fastestEndpoints.collect {} }
        assertEquals(listOf(endpoint), repository.fastestEndpoints.first { it.canRefresh }.servers)

        engines.value = null
        val unavailable = repository.fastestEndpoints.first { !it.isAvailable }
        assertFalse(unavailable.canRefresh)
        assertEquals(listOf(endpoint), unavailable.servers)

        engines.value = replacement
        assertEquals(listOf(endpoint), repository.fastestEndpoints.first { it.canRefresh }.servers)
        coVerify(exactly = 0) { replacement.getFastestServers(any()) }
    }

    @AfterTest
    fun tearDown() {
        scopes.forEach { it.cancel() }
        scopes.clear()
        Dispatchers.resetMain()
        unmockkAll()
    }

    @Test
    fun `resolveSecretState combines the onboarding flag and wallet presence`() {
        assertEquals(SecretState.READY, resolveSecretState(true, OnboardingState.READY, true))
        assertEquals(SecretState.UNAVAILABLE, resolveSecretState(true, OnboardingState.READY, false))
        assertEquals(SecretState.NONE, resolveSecretState(true, OnboardingState.NONE, false))
        assertEquals(SecretState.INCOMPLETE, resolveSecretState(true, OnboardingState.NONE, true))
        assertEquals(SecretState.INCOMPLETE, resolveSecretState(true, OnboardingState.NEEDS_WARN, true))
        assertEquals(SecretState.INCOMPLETE, resolveSecretState(true, OnboardingState.NEEDS_BACKUP, true))
        assertEquals(
            SecretState.SETTING_UP,
            resolveSecretState(true, OnboardingState.NONE, true, storedByCurrentSetup = true)
        )
        assertEquals(SecretState.LOADING, resolveSecretState(false, OnboardingState.READY, true))
    }

    @Test
    fun priorReadyWalletWithAnEmptyStoreShowsRecovery() = runTest {
        val (repository, _) = newRepository(onboardingState = OnboardingState.READY, initialWallet = null)

        assertEquals(SecretState.UNAVAILABLE, repository.secretState.first { it != SecretState.LOADING })
    }

    @Test
    fun secretStateFlowResolvesReadyWhenWalletIsPresent() =
        runTest {
            val (repository, _) =
                newRepository(onboardingState = OnboardingState.READY, initialWallet = mockk(relaxed = true))

            assertEquals(SecretState.READY, repository.secretState.first { it != SecretState.LOADING })
        }

    @Test
    fun secretStateWaitsForEncryptedWalletPresenceBeforeGrantingFirstRunAccess() =
        runTest {
            val loaded = CompletableDeferred<PersistableWallet?>()
            val neverEmittingWalletProvider =
                mockk<PersistableWalletProvider> {
                    every { readGeneration } returns MutableStateFlow(0L)
                    every { availabilityRead } returns flow {
                        loaded.await()
                        emit(StoredWalletAvailabilityRead(null, StoredWalletAvailability.PRESENT))
                    }
                }

            val (repository, _) =
                newRepository(
                    onboardingState = OnboardingState.NONE,
                    initialWallet = null,
                    persistableWalletProviderOverride = neverEmittingWalletProvider,
                )

            assertEquals(SecretState.LOADING, repository.secretState.value)
            loaded.complete(fixtureWallet())
            assertEquals(SecretState.INCOMPLETE, repository.secretState.first { it != SecretState.LOADING })
        }

    @Test
    fun createNewWalletStoresWalletBeforeMarkingOnboardingReady() =
        runTest {
            val (repository, harness) = newRepository(onboardingState = OnboardingState.NONE, initialWallet = null)
            repository.useTestScope(testScheduler)

            repository.createNewWallet()
            advanceUntilIdle()

            assertEquals(listOf("wallet", "restoring=INITIATING", "onboarding=3"), harness.events)
        }

    @Test
    fun repeatedCreateTriggersKeepTheFirstAcceptedWallet() =
        runTest {
            val (repository, harness) = newRepository(onboardingState = OnboardingState.NONE, initialWallet = null)
            repository.useTestScope(testScheduler)

            repeat(3) { repository.createNewWallet() }
            advanceUntilIdle()

            assertEquals(1, harness.events.count { it == "wallet" })
            coVerify(exactly = 1) { PersistableWallet.new(any(), any(), any(), any()) }
        }

    @Test
    fun repositoryRecreationOffersContinueAndPreservesTheStoredWallet() =
        runTest {
            Dispatchers.setMain(StandardTestDispatcher(testScheduler))
            val (previous, previousHarness) = newRepository(OnboardingState.NONE, null)
            previous.useTestScope(testScheduler)
            coEvery { previousHarness.restoringProvider.store(any()) } throws
                IOException("Interrupted after wallet write")
            assertFailsWith<IllegalStateException> { previous.restoreFixture().await() }
            val storedWallet = previousHarness.walletProvider.requirePersistableWallet()
            val (repository, harness) = newRepository(OnboardingState.NONE, storedWallet)
            repository.useTestScope(testScheduler)
            val viewModel = WalletViewModel(mockk { every { synchronizer } returns MutableStateFlow(null) }, repository)
            scopes += viewModel.viewModelScope
            assertEquals(
                WalletInitializationState.INCOMPLETE,
                viewModel.walletInitialization.first { it != WalletInitializationState.CHECKING }
            )

            viewModel.createNewWallet()
            advanceUntilIdle()
            assertTrue(harness.events.isEmpty())
            assertEquals("0", harness.fakePrefs.getString(StandardPreferenceKeys.ONBOARDING_STATE.key))

            repeat(3) { viewModel.continueWalletSetup() }
            advanceUntilIdle()

            val recovered = harness.walletProvider.requirePersistableWallet()
            assertTrue(recovered.seedPhrase == storedWallet.seedPhrase)
            assertEquals(storedWallet.network, recovered.network)
            assertEquals(WalletInitMode.RestoreWallet, recovered.walletInitMode)
            assertEquals(listOf("wallet", "restoring=RESTORING", "onboarding=3"), harness.events)
            coVerify(exactly = 0) { PersistableWallet.new(any(), any(), any(), any()) }
            coVerify(exactly = 1) { harness.backupProvider.store(true) }
        }

    @Test
    fun walletSetupRemainsCheckingUntilEncryptedWalletIsRead() =
        runTest {
            val walletLoaded = CompletableDeferred<PersistableWallet?>()
            val provider = mockk<PersistableWalletProvider> {
                every { readGeneration } returns MutableStateFlow(0L)
                every { availabilityRead } returns flow {
                    walletLoaded.await()
                    emit(StoredWalletAvailabilityRead(null, StoredWalletAvailability.PRESENT))
                }
            }
            val (repository, _) = newRepository(OnboardingState.NONE, null, provider)
            assertEquals(WalletInitializationState.CHECKING, repository.walletInitialization.value)
            walletLoaded.complete(fixtureWallet())
            assertEquals(
                WalletInitializationState.INCOMPLETE,
                repository.walletInitialization.first { it != WalletInitializationState.CHECKING }
            )
        }

    @Test
    fun repositoryRecreationRejectsConflictingRestoreAndKeepsExistingWallet() =
        runTest {
            val storedWallet = fixtureWallet()
            val (repository, harness) = newRepository(OnboardingState.NONE, storedWallet)
            repository.useTestScope(testScheduler)

            assertFailsWith<WalletInitializationConflictException> {
                repository.restoreWallet(
                    ZcashNetwork.Mainnet,
                    storedWallet.seedPhrase,
                    WalletFixture.Alice.getBirthday(ZcashNetwork.Mainnet)
                ).await()
            }
            assertEquals(emptyList(), harness.events)
            assertFailsWith<WalletInitializationConflictException> { repository.restoreFixture().await() }
            assertTrue(harness.events.isEmpty())
            repository.continueWalletSetup()
            advanceUntilIdle()

            val recovered = harness.walletProvider.requirePersistableWallet()
            assertTrue(recovered.seedPhrase == storedWallet.seedPhrase)
            assertEquals(ZcashNetwork.Testnet, recovered.network)
            coVerify(exactly = 0) { harness.backupProvider.store(any()) }
            coVerify(exactly = 0) { PersistableWallet.new(any(), any(), any(), any()) }
        }

    @Test
    fun failedExistingWalletRecoveryRetriesWithoutGeneratingAnotherWallet() =
        runTest {
            val storedWallet = fixtureWallet()
            val (repository, harness) = newRepository(OnboardingState.NONE, storedWallet)
            repository.useTestScope(testScheduler)
            coEvery { harness.restoringProvider.store(any()) } throws IllegalStateException("test failure")
            repository.continueWalletSetup()
            advanceUntilIdle()
            repository.walletInitialization.first { it == WalletInitializationState.FAILED }

            coEvery { harness.restoringProvider.store(any()) } returns Unit
            repository.retryWalletInitialization()
            advanceUntilIdle()
            assertTrue(harness.walletProvider.requirePersistableWallet().seedPhrase == storedWallet.seedPhrase)
            repository.walletInitialization.first { it == WalletInitializationState.IDLE }
            coVerify(exactly = 0) { PersistableWallet.new(any(), any(), any(), any()) }
            coVerify(exactly = 0) { harness.backupProvider.store(any()) }
        }

    private fun fixtureWallet() = PersistableWallet(
        network = ZcashNetwork.Testnet,
        birthday = WalletFixture.Alice.getBirthday(ZcashNetwork.Testnet),
        endpoint = LightWalletEndpoint("zec.rocks", 443, true),
        seedPhrase = SeedPhrase.new(WalletFixture.Alice.seedPhrase),
        walletInitMode = WalletInitMode.ExistingWallet,
    )

    @Test
    fun competingCreateAndRestoreKeepTheFirstAcceptedOperation() =
        runTest {
            val (repository, harness) = newRepository(OnboardingState.NONE, null)
            repository.useTestScope(testScheduler)

            repository.createNewWallet()
            repository.restoreFixture()
            advanceUntilIdle()
            repository.restoreFixture()
            advanceUntilIdle()

            assertEquals(listOf("wallet", "restoring=INITIATING", "onboarding=3"), harness.events)
            coVerify(exactly = 1) { PersistableWallet.new(any(), any(), any(), any()) }
        }

    @Test
    fun repeatedRestoreTriggersDoNotQueueAnotherWallet() =
        runTest {
            val (repository, harness) = newRepository(OnboardingState.NONE, null)
            repository.useTestScope(testScheduler)

            repository.restoreFixture()
            repository.createNewWallet()
            repository.restoreFixture()
            advanceUntilIdle()

            assertEquals(listOf("wallet", "restoring=RESTORING", "onboarding=3"), harness.events)
            coVerify(exactly = 0) { PersistableWallet.new(any(), any(), any(), any()) }
        }

    @Test
    fun failedSeedWriteBlocksReadinessAndRetriesTheAcceptedWallet() =
        runTest {
            val (repository, harness) = newRepository(OnboardingState.NONE, null)
            repository.useTestScope(testScheduler)
            val walletProvider = harness.walletProvider as FakePersistableWalletProvider
            walletProvider.failWrites = true

            repository.createNewWallet()
            advanceUntilIdle()

            repository.walletInitialization.first { it == WalletInitializationState.FAILED }
            assertEquals(SecretState.SETTING_UP, repository.secretState.first { it != SecretState.LOADING })
            assertEquals("0", harness.fakePrefs.getString(StandardPreferenceKeys.ONBOARDING_STATE.key))
            coVerify(exactly = 0) { harness.restoringProvider.store(any()) }
            val accepted = walletProvider.requirePersistableWallet()

            // A new process has no failed in-memory write and must remain in onboarding.
            val (restarted, _) = newRepository(OnboardingState.NONE, null)
            assertEquals(SecretState.NONE, restarted.secretState.first { it != SecretState.LOADING })

            walletProvider.failWrites = false
            repository.createNewWallet()
            advanceUntilIdle()

            assertEquals(accepted, walletProvider.requirePersistableWallet())
            repository.walletInitialization.first { it == WalletInitializationState.IDLE }
            assertEquals("3", harness.fakePrefs.getString(StandardPreferenceKeys.ONBOARDING_STATE.key))
            coVerify(exactly = 1) { PersistableWallet.new(any(), any(), any(), any()) }
            assertEquals(listOf("wallet", "restoring=INITIATING", "onboarding=3"), harness.events)
        }

    @Test
    fun failedRestoreSeedWritePreservesTheAcceptedRestoreForRetry() =
        runTest {
            val (repository, harness) = newRepository(OnboardingState.NONE, null)
            repository.useTestScope(testScheduler)
            val walletProvider = harness.walletProvider as FakePersistableWalletProvider
            walletProvider.failWrites = true

            repository.restoreFixture()
            advanceUntilIdle()
            val accepted = walletProvider.requirePersistableWallet()
            repository.walletInitialization.first { it == WalletInitializationState.FAILED }
            repository.abandonUnwrittenRestore(
                accepted.network, accepted.seedPhrase, checkNotNull(accepted.birthday), false,
            )
            assertEquals(WalletInitializationState.FAILED, repository.walletInitialization.value)
            assertEquals("0", harness.fakePrefs.getString(StandardPreferenceKeys.ONBOARDING_STATE.key))
            coVerify(exactly = 0) { harness.backupProvider.store(any()) }

            walletProvider.failWrites = false
            repository.retryWalletInitialization()
            advanceUntilIdle()

            assertEquals(accepted, walletProvider.requirePersistableWallet())
            repository.walletInitialization.first { it == WalletInitializationState.IDLE }
            assertEquals("3", harness.fakePrefs.getString(StandardPreferenceKeys.ONBOARDING_STATE.key))
            coVerify(exactly = 0) { PersistableWallet.new(any(), any(), any(), any()) }
            coVerify(exactly = 1) { harness.backupProvider.store(true) }
        }

    @Test
    fun freshSetupWaitsForLegacyIsolationBeforePublishingAnyWallet() = runTest {
        for (restore in listOf(false, true)) {
            val contacts = mockk<AddressBookStorageProvider> {
                every { quarantineUnboundLegacyFile() } throws IOException("Synthetic legacy contact sync failure")
            }
            val tor = mockk<IsTorEnabledStorageProvider>(relaxed = true)
            val (repository, harness) = newRepository(
                OnboardingState.NONE, null, torPreference = tor, addressBookStorage = contacts,
            )
            repository.useTestScope(testScheduler)
            if (restore) repository.restoreFixture(enableTor = true) else repository.createNewWallet()
            advanceUntilIdle()

            assertNull(harness.walletProvider.getPersistableWallet())
            repository.walletInitialization.first { it == WalletInitializationState.FAILED }
            coVerify(exactly = 0) { tor.store(any()) }

            every { contacts.quarantineUnboundLegacyFile() } returns Unit
            repository.retryWalletInitialization()
            advanceUntilIdle()

            assertNotNull(harness.walletProvider.getPersistableWallet())
            repository.walletInitialization.first { it == WalletInitializationState.IDLE }
            verify(exactly = 2) { contacts.quarantineUnboundLegacyFile() }
        }
    }

    @Test
    fun cancelingAFailedRestoreBeforeAnySeedWriteLetsTheUserChangeTheRequest() = runTest {
        val contacts = mockk<AddressBookStorageProvider> {
            every { quarantineUnboundLegacyFile() } throws IOException("Synthetic pre-write setup failure")
        }
        val (repository, harness) = newRepository(OnboardingState.NONE, null, addressBookStorage = contacts)
        repository.useTestScope(testScheduler)
        val network = ZcashNetwork.Testnet
        val seed = SeedPhrase.new(WalletFixture.Alice.seedPhrase)
        val birthday = WalletFixture.Alice.getBirthday(network)

        assertFailsWith<IllegalStateException> {
            repository.restoreWallet(network, seed, birthday, enableTor = true).await()
        }
        repository.abandonUnwrittenRestore(network, seed, birthday, false)
        assertFailsWith<WalletInitializationConflictException> {
            repository.restoreWallet(network, seed, birthday, enableTor = false).await()
        }

        repository.abandonUnwrittenRestore(network, seed, birthday, true)
        assertNull(harness.walletProvider.getPersistableWallet())
        every { contacts.quarantineUnboundLegacyFile() } returns Unit
        val corrected = BlockHeight.new(birthday.value + 1)
        repository.restoreWallet(network, seed, corrected, false).await()

        assertEquals(corrected, harness.walletProvider.requirePersistableWallet().birthday)
    }

    @Test
    fun continuingAnIncompleteWalletDoesNotClaimAnUnboundLegacyBook() = runTest {
        val contacts = mockk<AddressBookStorageProvider>(relaxUnitFun = true)
        val (repository, harness) = newRepository(OnboardingState.NONE, fixtureWallet(), addressBookStorage = contacts)
        repository.useTestScope(testScheduler)
        repository.continueWalletSetup()
        advanceUntilIdle()

        assertEquals("3", harness.fakePrefs.getString(StandardPreferenceKeys.ONBOARDING_STATE.key))
        verify(exactly = 1) { contacts.quarantineUnboundLegacyFile() }
    }

    @Test
    fun reopeningAReadyWalletLeavesItsLegacyContactMigrationAvailable() = runTest {
        val contacts = mockk<AddressBookStorageProvider>()
        val (repository, _) = newRepository(OnboardingState.READY, fixtureWallet(), addressBookStorage = contacts)
        repository.useTestScope(testScheduler)
        repository.init()
        advanceUntilIdle()

        assertEquals(SecretState.READY, repository.secretState.first { it != SecretState.LOADING })
        verify(exactly = 0) { contacts.quarantineUnboundLegacyFile() }
    }

    @Test
    fun failedMetadataWriteRetriesTheAcceptedWallet() =
        runTest {
            val (repository, harness) = newRepository(OnboardingState.NONE, null)
            repository.useTestScope(testScheduler)
            coEvery { harness.restoringProvider.store(any()) } throws IllegalStateException("test failure")

            repository.createNewWallet()
            advanceUntilIdle()
            repository.walletInitialization.first { it == WalletInitializationState.FAILED }
            val accepted = harness.walletProvider.getPersistableWallet()

            coEvery { harness.restoringProvider.store(any()) } returns Unit
            repository.retryWalletInitialization()
            advanceUntilIdle()

            assertEquals(accepted, harness.walletProvider.getPersistableWallet())
            assertEquals("3", harness.fakePrefs.getString(StandardPreferenceKeys.ONBOARDING_STATE.key))
            repository.walletInitialization.first { it == WalletInitializationState.IDLE }
            coVerify(exactly = 1) { PersistableWallet.new(any(), any(), any(), any()) }
            coVerify { harness.restoringProvider.store(WalletRestoringState.INITIATING) }
            coVerify(exactly = 0) { harness.restoringProvider.store(WalletRestoringState.RESTORING) }
        }

    @Test
    fun displayedSetupRetryIsBoundToItsGrantAndFailedAttempt() = runTest {
        val (repository, harness) = newRepository(OnboardingState.NONE, null)
        repository.useTestScope(testScheduler)
        coEvery { harness.restoringProvider.store(any()) } throws IOException("Interrupted setup")
        assertFailsWith<IllegalStateException> { repository.restoreFixture().await() }
        val access = AppAccessSession()
        access.unlock()
        val original = checkNotNull(access.grant.value)
        val firstRetry = repository.bindWalletInitializationRetry { access.permits(original) }
        firstRetry()
        advanceUntilIdle()
        coVerify(exactly = 2) { harness.restoringProvider.store(WalletRestoringState.RESTORING) }

        val previousGrantRetry = repository.bindWalletInitializationRetry { access.permits(original) }
        firstRetry()
        access.lock()
        access.unlock()
        previousGrantRetry()
        advanceUntilIdle()
        coVerify(exactly = 2) { harness.restoringProvider.store(WalletRestoringState.RESTORING) }

        val current = checkNotNull(access.grant.value)
        coEvery { harness.restoringProvider.store(any()) } returns Unit
        repository.bindWalletInitializationRetry { access.permits(current) }()
        advanceUntilIdle()
        coVerify(exactly = 3) { harness.restoringProvider.store(WalletRestoringState.RESTORING) }
        assertEquals("3", harness.fakePrefs.getString(StandardPreferenceKeys.ONBOARDING_STATE.key))
    }

    @Test
    fun readyPublishedBeforeFailedCommitDoesNotRouteOrSuppressRestoreRetry() =
        runTest {
            val (repository, harness) = newRepository(OnboardingState.NONE, null)
            repository.useTestScope(testScheduler)
            val key = StandardPreferenceKeys.ONBOARDING_STATE.key
            val ready = OnboardingState.READY.toNumber().toString()
            val none = OnboardingState.NONE.toNumber().toString()
            val readyPublished = CompletableDeferred<Unit>()
            val failCommit = CompletableDeferred<Unit>()
            harness.fakePrefs.beforeStringCommit = { writtenKey, value ->
                if (writtenKey == key && value == ready) {
                    readyPublished.complete(Unit)
                    failCommit.await()
                    throw IOException("Cannot persist onboarding")
                }
            }

            val restore = repository.restoreFixture()
            readyPublished.await()
            assertEquals(ready, harness.fakePrefs.getString(key))
            assertEquals(none, harness.fakePrefs.committedString(key))
            assertEquals(SecretState.SETTING_UP, repository.secretState.first { it != SecretState.LOADING })
            failCommit.complete(Unit)
            assertFailsWith<IllegalStateException> { restore.await() }
            repository.walletInitialization.first { it == WalletInitializationState.FAILED }
            assertEquals(SecretState.SETTING_UP, repository.secretState.first { it != SecretState.LOADING })

            val stored = harness.walletProvider.requirePersistableWallet()
            val committedState =
                OnboardingState.fromNumber(checkNotNull(harness.fakePrefs.committedString(key)).toInt())
            val (interrupted, interruptedHarness) = newRepository(committedState, stored)
            assertEquals(SecretState.INCOMPLETE, interrupted.secretState.first { it != SecretState.LOADING })
            interrupted.walletInitialization.first { it == WalletInitializationState.INCOMPLETE }
            assertEquals(stored, interruptedHarness.walletProvider.requirePersistableWallet())

            harness.fakePrefs.beforeStringCommit = { _, _ -> }
            repository.restoreFixture().await()
            repository.walletInitialization.first { it == WalletInitializationState.IDLE }
            assertEquals(
                listOf("onboarding=$ready", "onboarding=$ready"),
                harness.events.filter { it.startsWith("onboarding=") }
            )
            assertEquals(ready, harness.fakePrefs.committedString(key))
            repository.secretState.first { it == SecretState.READY }

            val recoveredState =
                OnboardingState.fromNumber(checkNotNull(harness.fakePrefs.committedString(key)).toInt())
            val (recovered, _) = newRepository(recoveredState, stored)
            assertEquals(SecretState.READY, recovered.secretState.first { it != SecretState.LOADING })
        }

    @Test
    fun coldInterruptedRestoreRequiresAppAccessBeforeContinue() = runTest {
        val (original, originalHarness) = newRepository(OnboardingState.NONE, null)
        original.useTestScope(testScheduler)
        val onboardingKey = StandardPreferenceKeys.ONBOARDING_STATE.key
        originalHarness.fakePrefs.beforeStringCommit = { key, _ ->
            if (key == onboardingKey) throw IOException("Cannot persist onboarding")
        }
        assertFailsWith<IllegalStateException> { original.restoreFixture().await() }
        val durableOnboarding = OnboardingState.fromNumber(
            checkNotNull(originalHarness.fakePrefs.committedString(onboardingKey)).toInt()
        )
        assertEquals(OnboardingState.NONE, durableOnboarding)
        val stored = originalHarness.walletProvider.requirePersistableWallet()
        original.scope.cancel()
        original.sharingScope.cancel()

        val (reopened, harness) = newRepository(durableOnboarding, stored)
        reopened.useTestScope(testScheduler)
        val (wallet, auth, access) = appAccessViewModels(reopened, harness, testScheduler)
        wallet.walletInitialization.first { it == WalletInitializationState.INCOMPLETE }
        auth.appAccessAuthenticationResultState.first { it == AuthenticationUIState.Required }
        auth.setWelcomeAnimationDisplayed()
        advanceUntilIdle()
        assertNull(access.grant.value)

        auth.appAccessAuthentication.value = AuthenticationUIState.Successful
        val authenticatedGrant = access.grant.first { it != null }
        wallet.continueWalletSetup()
        wallet.secretState.first { it == SecretState.READY }

        assertEquals(stored.seedPhrase, harness.walletProvider.requirePersistableWallet().seedPhrase)
        assertEquals(AuthenticationUIState.Successful, auth.appAccessAuthenticationResultState.value)
        assertTrue(access.permits(authenticatedGrant))
    }

    @Test
    fun firstRunCreationKeepsTheOnboardingGrantThroughReady() = runTest {
        val (repository, harness) = newRepository(OnboardingState.NONE, null)
        repository.useTestScope(testScheduler)
        val (wallet, auth, access) = appAccessViewModels(repository, harness, testScheduler)
        coEvery { PersistableWallet.new(any(), any(), any(), any()) } returns fixtureWallet()
        auth.appAccessAuthenticationResultState.first { it == AuthenticationUIState.NotRequired }
        auth.setWelcomeAnimationDisplayed()
        val onboardingGrant = access.grant.first { it != null }

        harness.fakePrefs.beforeStringCommit = { key, _ ->
            if (key == StandardPreferenceKeys.ONBOARDING_STATE.key) throw IOException("Interrupted setup")
        }
        wallet.createNewWallet()
        advanceUntilIdle()
        wallet.walletInitialization.first { it == WalletInitializationState.FAILED }
        wallet.secretState.first { it == SecretState.SETTING_UP }
        assertTrue(access.permits(onboardingGrant))

        harness.fakePrefs.beforeStringCommit = { _, _ -> }
        wallet.retryWalletInitialization()
        wallet.secretState.first { it == SecretState.READY }
        assertTrue(access.permits(onboardingGrant))
    }

    @Test
    fun missingInstalledWalletStaysInRecoveryAfterRetryAndReopen() = runTest {
        val key = StandardPreferenceKeys.ONBOARDING_STATE.key
        for (priorState in listOf(OnboardingState.READY, OnboardingState.CLEARING_STALE_DATA)) {
            val (repository, harness) = newRepository(priorState, null)
            repository.useTestScope(testScheduler)
            repository.init()
            repository.retryWalletRead()
            repository.createNewWallet()
            advanceUntilIdle()
            repository.continueWalletSetup()
            advanceUntilIdle()
            assertFailsWith<WalletInitializationConflictException> { repository.restoreFixture().await() }

            assertEquals(SecretState.UNAVAILABLE, repository.secretState.first { it != SecretState.LOADING })
            assertEquals(priorState.toNumber().toString(), harness.fakePrefs.committedString(key))
            assertTrue(harness.events.isEmpty())

            val (reopened, reopenedHarness) = newRepository(priorState, null)
            reopened.useTestScope(testScheduler)
            reopened.init()
            advanceUntilIdle()
            assertEquals(SecretState.UNAVAILABLE, reopened.secretState.first { it != SecretState.LOADING })
            assertEquals(priorState.toNumber().toString(), reopenedHarness.fakePrefs.committedString(key))
            assertTrue(reopenedHarness.events.isEmpty())
        }
        coVerify(exactly = 0) { PersistableWallet.new(any(), any(), any(), any()) }
        coVerify(exactly = 0) { Synchronizer.erase(any(), any(), any()) }
        coVerify(exactly = 0) { SlipstreamSynchronizer.erase(any(), any(), any()) }
    }

    @Test
    fun invalidOnboardingMetadataPreservesTheWalletAndRetryReadsTheCorrectedValue() = runTest {
        val wallet = fixtureWallet()
        val generation = MutableStateFlow(0L)
        val reads = MutableStateFlow(StoredWalletAvailabilityRead(0L, StoredWalletAvailability.PRESENT))
        val provider = mockk<PersistableWalletProvider> {
            every { readGeneration } returns generation
            every { availabilityRead } returns reads
            every { writeVersion } returns 0L
            every { retryRead() } answers {
                generation.value++
                reads.value = StoredWalletAvailabilityRead(generation.value, StoredWalletAvailability.PRESENT)
            }
            coEvery { getPersistableWallet() } returns wallet
        }
        val (repository, harness) = newRepository(OnboardingState.READY, wallet, provider, storedOnboarding = "99")
        repository.useTestScope(testScheduler)
        val key = StandardPreferenceKeys.ONBOARDING_STATE.key

        assertEquals(SecretState.UNAVAILABLE, repository.secretState.first { it != SecretState.LOADING })
        assertTrue(repository.canResetUnavailableWallet())
        assertFailsWith<WalletInitializationConflictException> { repository.restoreFixture().await() }
        assertTrue(harness.events.isEmpty())
        assertEquals("99", harness.fakePrefs.committedString(key))

        harness.fakePrefs.seed(key, OnboardingState.READY.toNumber().toString())
        assertEquals(SecretState.UNAVAILABLE, repository.secretState.value)
        repository.retryWalletRead()
        assertEquals(SecretState.READY, repository.secretState.first { it == SecretState.READY })
        assertFalse(repository.canResetUnavailableWallet())
        assertEquals(wallet, provider.getPersistableWallet())
        coVerify(exactly = 0) { Synchronizer.erase(any(), any(), any()) }
        coVerify(exactly = 0) { SlipstreamSynchronizer.erase(any(), any(), any()) }
    }

    @Test
    fun successfulResetReopensOnboardingAfterAThrownPreferenceRead() = runTest {
        val writes = WalletWriteAccess()
        val (repository, harness) = newRepository(
            OnboardingState.NONE,
            null,
            walletWriteAccess = writes,
            onboardingReadFails = true,
        )
        assertEquals(SecretState.UNAVAILABLE, repository.secretState.first { it != SecretState.LOADING })

        writes.beginReset()
        assertTrue(harness.fakePrefs.clearPreferences())
        writes.finishReset()

        assertEquals(SecretState.NONE, repository.secretState.first { it == SecretState.NONE })
    }

    @Test
    fun walletlessLegacyInstallRetainsNativeSidecar() = verifyWalletlessRemnant(
        "co.electricoin.zcash", "zcash_sdk_testnet_data.sqlite3-wal"
    )

    @Test
    fun walletlessLegacyInstallRetainsSubmitPlanBackup() = verifyWalletlessRemnant(
        "shared_prefs", "com.zodl.slipstream.submit_plan_0_zcash_sdk.xml.bak"
    )

    @Test
    fun walletlessInstallRetainsPendingTransactionSidecar() = verifyWalletlessRemnant(
        "co.electricoin.zcash", "zcash_sdk_testnet_pending_transactions.sqlite3-wal"
    )

    private fun verifyWalletlessRemnant(folder: String, filename: String) = runTest {
        val remnant = File(directory.newFolder(folder), filename)
        remnant.writeText("retained synthetic wallet state")
        val writes = WalletWriteAccess()
        val (repository, harness) = newRepository(OnboardingState.NONE, null, walletWriteAccess = writes)
        repository.useTestScope(testScheduler)
        repository.init()
        val installedNetwork = ZcashNetwork.fromResources(harness.application)
        assertEquals(ZcashNetwork.Testnet, installedNetwork, filename)
        assertTrue(hasInactiveSdkWalletData(harness.application, installedNetwork), filename)
        assertEquals(SecretState.UNAVAILABLE, repository.secretState.first { it != SecretState.LOADING }, filename)
        assertFailsWith<WalletInitializationConflictException> { repository.restoreFixture(true).await() }
        assertTrue(harness.events.isEmpty())
        assertEquals("retained synthetic wallet state", remnant.readText())

        writes.beginReset()
        check(remnant.delete())
        writes.finishReset()
        assertEquals(SecretState.NONE, repository.secretState.first { it == SecretState.NONE }, filename)
    }

    @Test
    fun recoveryResetWaitsForTheCurrentWalletReadGeneration() = runTest {
        val generation = MutableStateFlow(0L)
        val reads = MutableStateFlow(StoredWalletAvailabilityRead(0L, StoredWalletAvailability.UNAVAILABLE))
        val wallet = fixtureWallet()
        val provider = mockk<PersistableWalletProvider> {
            every { readGeneration } returns generation
            every { writeVersion } returns 0L
            every { availabilityRead } returns reads
            every { retryRead() } answers { generation.value++ }
            coEvery { getPersistableWallet() } returns wallet
        }
        val (repository, _) = newRepository(OnboardingState.READY, null, provider)
        repository.useTestScope(testScheduler)
        assertEquals(SecretState.UNAVAILABLE, repository.secretState.first { it != SecretState.LOADING })
        assertTrue(repository.canResetUnavailableWallet())

        repository.retryWalletRead()
        assertFalse(repository.canResetUnavailableWallet())
        reads.value = StoredWalletAvailabilityRead(1L, StoredWalletAvailability.PRESENT)
        assertEquals(SecretState.READY, repository.secretState.first { it == SecretState.READY })
        assertFalse(repository.canResetUnavailableWallet())
    }

    @Test
    fun recoveredLegacyWalletContinuesWithoutReclassifyingItsRecord() = runTest {
        val existingWallet = fixtureWallet().copy(walletInitMode = WalletInitMode.ExistingWallet, birthday = null)
        val contacts = mockk<AddressBookStorageProvider>(relaxUnitFun = true)
        val (repository, harness) = newRepository(
            OnboardingState.CLEARING_STALE_DATA, existingWallet, addressBookStorage = contacts,
        )
        repository.useTestScope(testScheduler)
        repository.init()
        advanceUntilIdle()
        assertEquals(SecretState.INCOMPLETE, repository.secretState.first { it != SecretState.LOADING })
        assertFailsWith<WalletInitializationConflictException> { repository.restoreFixture().await() }
        repository.continueWalletSetup()
        assertEquals(SecretState.READY, repository.secretState.first { it == SecretState.READY })
        assertEquals(existingWallet, harness.walletProvider.getPersistableWallet())
        assertEquals(listOf("onboarding=3"), harness.events)
        verify(exactly = 0) { contacts.quarantineUnboundLegacyFile() }
    }

    private fun appAccessViewModels(
        repository: WalletRepositoryImpl,
        harness: TestHarness,
        scheduler: TestCoroutineScheduler
    ): Triple<WalletViewModel, AuthenticationViewModel, AppAccessSession> {
        Dispatchers.setMain(StandardTestDispatcher(scheduler))
        mockkObject(AndroidApiVersion)
        every { AndroidApiVersion.isExactlyO } returns false
        every { AndroidApiVersion.isAtLeastR } returns true
        val wallet = WalletViewModel(mockk<SynchronizerProvider> {
            every { synchronizer } returns MutableStateFlow(null)
        }, repository)
        scopes += wallet.viewModelScope
        val preferences = mockk<StandardPreferenceProvider>()
        coEvery { preferences() } returns harness.fakePrefs
        val access = AppAccessSession()
        val auth = AuthenticationViewModel(
            application = mockk<Application>(relaxed = true),
            biometricManager = mockk<BiometricManager>(),
            getMonotonicTime = mockk<GetMonotonicTimeProvider>(),
            getVersionInfo = mockk<GetVersionInfoProvider>().also { provider ->
                every { provider() } returns VersionInfoFixture.new(isRunningUnderTestService = false)
            },
            standardPreferenceProvider = preferences,
            walletViewModel = wallet,
            appAccessSession = access,
            resetProgressStore = mockk { every { isPending } returns MutableStateFlow(false) },
        )
        scopes += auth.viewModelScope
        return Triple(wallet, auth, access)
    }

    @Test
    fun cancellationAfterReadyPublicationKeepsOnboardingPendingUntilRetry() =
        runTest {
            val (repository, harness) = newRepository(OnboardingState.NONE, null)
            repository.useTestScope(testScheduler)
            val key = StandardPreferenceKeys.ONBOARDING_STATE.key
            val ready = OnboardingState.READY.toNumber().toString()
            val none = OnboardingState.NONE.toNumber().toString()
            val readyPublished = CompletableDeferred<Unit>()
            harness.fakePrefs.beforeStringCommit = { writtenKey, value ->
                if (writtenKey == key && value == ready) {
                    readyPublished.complete(Unit)
                    CompletableDeferred<Unit>().await()
                }
            }

            val restore = repository.restoreFixture()
            readyPublished.await()
            val stored = harness.walletProvider.requirePersistableWallet()
            repository.scope.cancel()
            assertFailsWith<IllegalStateException> { restore.await() }
            repository.walletInitialization.first { it == WalletInitializationState.FAILED }
            assertEquals(ready, harness.fakePrefs.getString(key))
            assertEquals(none, harness.fakePrefs.committedString(key))
            assertEquals(SecretState.SETTING_UP, repository.secretState.first { it != SecretState.LOADING })

            harness.fakePrefs.beforeStringCommit = { _, _ -> }
            repository.useTestScope(testScheduler)
            repository.retryWalletInitialization()
            repository.walletInitialization.first { it == WalletInitializationState.IDLE }
            assertEquals(stored, harness.walletProvider.requirePersistableWallet())
            assertEquals(ready, harness.fakePrefs.committedString(key))
            repository.secretState.first { it == SecretState.READY }
        }

    @Test
    fun failedRestoreMetadataRetriesTheAcceptedRestore() =
        runTest {
            val (repository, harness) = newRepository(OnboardingState.NONE, null)
            repository.useTestScope(testScheduler)
            coEvery { harness.restoringProvider.store(any()) } throws IllegalStateException("test failure")
            repository.restoreFixture()
            advanceUntilIdle()
            val acceptedSeed = harness.walletProvider.requirePersistableWallet().seedPhrase

            coEvery { harness.restoringProvider.store(any()) } returns Unit
            repository.retryWalletInitialization()
            advanceUntilIdle()

            assertTrue(harness.walletProvider.requirePersistableWallet().seedPhrase == acceptedSeed)
            repository.walletInitialization.first { it == WalletInitializationState.IDLE }
            coVerify(exactly = 1) { harness.backupProvider.store(true) }
            coVerify(exactly = 0) { PersistableWallet.new(any(), any(), any(), any()) }
        }

    @Test
    fun cancellationBeforeLaunchReleasesAdmissionForRetry() =
        runTest {
            val (repository, harness) = newRepository(OnboardingState.NONE, null)
            repository.useTestScope(testScheduler)
            repository.scope.cancel()

            repository.createNewWallet()
            advanceUntilIdle()
            repository.walletInitialization.first { it == WalletInitializationState.FAILED }
            assertEquals(emptyList(), harness.events)

            repository.useTestScope(testScheduler)
            repository.createNewWallet()
            advanceUntilIdle()
            assertEquals(1, harness.events.count { it == "wallet" })
            repository.walletInitialization.first { it == WalletInitializationState.IDLE }
        }

    @Test
    fun cancellationAfterWalletWriteRetriesWithoutGeneratingAReplacement() =
        runTest {
            val (repository, harness) = newRepository(OnboardingState.NONE, null)
            val metadataStarted = CompletableDeferred<Unit>()
            coEvery { harness.restoringProvider.store(any()) } coAnswers {
                metadataStarted.complete(Unit)
                CompletableDeferred<Unit>().await()
            }
            repository.useTestScope(testScheduler)
            repository.createNewWallet()
            runCurrent()
            metadataStarted.await()
            val accepted = harness.walletProvider.getPersistableWallet()

            repository.scope.cancel()
            advanceUntilIdle()
            repository.walletInitialization.first { it == WalletInitializationState.FAILED }

            coEvery { harness.restoringProvider.store(any()) } returns Unit
            repository.useTestScope(testScheduler)
            repository.createNewWallet()
            advanceUntilIdle()
            assertEquals(accepted, harness.walletProvider.getPersistableWallet())
            repository.walletInitialization.first { it == WalletInitializationState.IDLE }
            coVerify(exactly = 1) { PersistableWallet.new(any(), any(), any(), any()) }
        }

    @Test
    fun conflictingRestoreIsRejectedAndTheOriginalRequestCanBeRetried() =
        runTest {
            val (repository, harness) = newRepository(OnboardingState.NONE, null)
            repository.useTestScope(testScheduler)
            val resources = mockk<Resources> {
                every { getBoolean(any()) } returns true
            }
            val context = mockk<Application> {
                every { this@mockk.resources } returns resources
            }
            val restore = RestoreWalletUseCase(repository, context)
            val seed = SeedPhrase.new(WalletFixture.Alice.seedPhrase)
            val original = WalletFixture.Alice.getBirthday(ZcashNetwork.Testnet)
            val corrected = BlockHeight.new(original.value + 1)

            coEvery { harness.restoringProvider.store(any()) } throws IOException("Synthetic setup failure")
            assertFailsWith<IllegalStateException> { restore(seed, false, original) }
            coEvery { harness.restoringProvider.store(any()) } returns Unit

            assertFailsWith<WalletInitializationConflictException> { restore(seed, false, corrected) }
            assertFailsWith<WalletInitializationConflictException> { restore(seed, true, original) }
            repository.walletInitialization.first { it == WalletInitializationState.FAILED }
            assertEquals(original, harness.walletProvider.requirePersistableWallet().birthday)

            restore(seed, false, original)
            repository.walletInitialization.first { it == WalletInitializationState.IDLE }
            assertEquals(original, harness.walletProvider.requirePersistableWallet().birthday)
        }

    private fun WalletRepositoryImpl.restoreFixture(enableTor: Boolean = false) =
        restoreWallet(
            ZcashNetwork.Testnet,
            SeedPhrase.new(WalletFixture.Alice.seedPhrase),
            WalletFixture.Alice.getBirthday(ZcashNetwork.Testnet),
            enableTor = enableTor
        )

    @Test
    fun startupLeavesWalletlessErasureToAPendingReset() = runTest {
        val (repository, harness) = newRepository(OnboardingState.READY, null, resetPending = true)
        repository.useTestScope(testScheduler)
        repository.init()
        advanceUntilIdle()

        assertEquals(emptyList<String>(), harness.events)
        coVerify(exactly = 0) { SlipstreamSynchronizer.erase(any(), any(), any()) }
    }

    @Test
    fun initKeepsOnboardingWhenWalletIsPresent() =
        runTest {
            val (repository, harness) =
                newRepository(onboardingState = OnboardingState.READY, initialWallet = mockk(relaxed = true))
            repository.useTestScope(testScheduler)

            repository.init()
            advanceUntilIdle()

            assertEquals("3", harness.fakePrefs.getString(StandardPreferenceKeys.ONBOARDING_STATE.key))
            coVerify(exactly = 0) { Synchronizer.erase(any(), any(), any()) }
        }

    @Test
    fun initSkipsRepairAndEraseWhenFlagIsNotReady() =
        runTest {
            val (repository, harness) = newRepository(onboardingState = OnboardingState.NONE, initialWallet = null)
            repository.useTestScope(testScheduler)

            repository.init()
            advanceUntilIdle()

            assertEquals(emptyList<String>(), harness.events)
            coVerify(exactly = 0) { Synchronizer.erase(any(), any(), any()) }
        }

    @Test
    fun initNeitherResetsOnboardingNorErasesWhenTheWalletReadFails() =
        runTest {
            val failingWalletProvider =
                mockk<PersistableWalletProvider> {
                    every { readGeneration } returns MutableStateFlow(0L)
                    every { availabilityRead } returns
                        flowOf(StoredWalletAvailabilityRead(null, StoredWalletAvailability.UNAVAILABLE))
                    every { writeVersion } returns 0L
                }
            coEvery { failingWalletProvider.getPersistableWallet() } throws
                IllegalStateException("encrypted preferences unreadable")

            val (repository, harness) =
                newRepository(
                    onboardingState = OnboardingState.READY,
                    initialWallet = null,
                    persistableWalletProviderOverride = failingWalletProvider,
                )
            repository.useTestScope(testScheduler)

            repository.init()
            advanceUntilIdle()

            assertEquals(emptyList<String>(), harness.events)
            assertEquals("3", harness.fakePrefs.getString(StandardPreferenceKeys.ONBOARDING_STATE.key))
            assertEquals(SecretState.UNAVAILABLE, repository.secretState.first { it != SecretState.LOADING })
            assertEquals(WalletInitializationState.CHECKING, repository.walletInitialization.value)
            coVerify(exactly = 0) { Synchronizer.erase(any(), any(), any()) }
        }

    @Test
    fun storedWalletWithUnreadableTransportShowsRecoveryInsteadOfSetup() = runTest {
        val transportGate = WalletSdkTransportGate()
        backgroundScope.launch {
            transportGate.transportInput(
                flow { error("Synthetic unreadable Tor setting") },
                MutableStateFlow(0L),
            ).collect()
        }
        runCurrent()
        val (repository, harness) = newRepository(OnboardingState.READY, fixtureWallet(), transportGate = transportGate)

        assertEquals(SecretState.UNAVAILABLE, repository.secretState.first { it == SecretState.UNAVAILABLE })
        assertEquals(WalletInitializationState.CHECKING, repository.walletInitialization.value)
        assertTrue(harness.events.isEmpty())
    }

    @Test
    fun previousTransportFailureStaysOutOfAPendingRetryWithAReadableWallet() = runTest {
        val gate = WalletSdkTransportGate()
        val wallet = fixtureWallet()
        val generation = MutableStateFlow(0L)
        val torRead = CompletableDeferred<Boolean>()
        backgroundScope.launch {
            gate.walletInput(gate.walletDecisions(generation.map {
                co.electriccoin.zcash.ui.common.provider.WalletSdkRead(it, wallet)
            }, generation), generation).collect()
        }
        backgroundScope.launch {
            gate.transportInput(
                flow {
                    check(generation.value != 0L) { "Synthetic unavailable previous Tor read" }
                    emit(torRead.await())
                },
                generation,
            ).collect()
        }
        val storage = mockk<PersistableWalletProvider> {
            every { readGeneration } returns generation
            every { availabilityRead } returns generation.map {
                StoredWalletAvailabilityRead(it, StoredWalletAvailability.PRESENT)
            }
        }
        val (repository, _) = newRepository(OnboardingState.READY, wallet, storage, transportGate = gate)
        assertEquals(SecretState.UNAVAILABLE, repository.secretState.first { it == SecretState.UNAVAILABLE })

        generation.value = 1L
        assertEquals(SecretState.LOADING, repository.secretState.first { it == SecretState.LOADING })
        torRead.complete(true)
        assertEquals(SecretState.READY, repository.secretState.first { it == SecretState.READY })
    }

    @Test
    fun unreadableAccountSelectionUsesAuthenticatedWalletRecovery() = runTest {
        val read = MutableStateFlow(AccountSelectionAvailability(null, AccountSelectionReadState.UNAVAILABLE))
        val accounts = mockk<AccountDataSource> {
            every { accountSelectionReadState } returns read
        }
        val (repository, harness) = newRepository(OnboardingState.READY, fixtureWallet(), accountDataSource = accounts)

        assertEquals(SecretState.UNAVAILABLE, repository.secretState.first { it == SecretState.UNAVAILABLE })
        assertEquals(WalletInitializationState.CHECKING, repository.walletInitialization.value)
        assertTrue(harness.events.isEmpty())

        read.value = AccountSelectionAvailability(null, AccountSelectionReadState.CHECKING)
        assertEquals(SecretState.LOADING, repository.secretState.first { it == SecretState.LOADING })

        read.value = AccountSelectionAvailability(null, AccountSelectionReadState.VERIFIED)
        assertEquals(SecretState.READY, repository.secretState.first { it == SecretState.READY })
    }

    @Test
    fun retryFromUnreadableToAnEmptyReplacementPreservesTheInstalledWallet() = runTest {
        val walletAvailability = MutableStateFlow(StoredWalletAvailability.UNAVAILABLE)
        val walletProvider = mockk<PersistableWalletProvider> {
            every { readGeneration } returns MutableStateFlow(0L)
            every { availabilityRead } returns walletAvailability.map {
                StoredWalletAvailabilityRead(null, it)
            }
            every { writeVersion } returns 0L
            every { retryRead() } answers { walletAvailability.value = StoredWalletAvailability.ABSENT }
            coEvery { getPersistableWallet() } coAnswers {
                check(walletAvailability.value == StoredWalletAvailability.ABSENT) { "Synthetic unreadable wallet" }
                null
            }
        }
        val (repository, harness) = newRepository(OnboardingState.READY, null, walletProvider)
        repository.useTestScope(testScheduler)
        repository.init()
        advanceUntilIdle()
        assertEquals(SecretState.UNAVAILABLE, repository.secretState.first { it != SecretState.LOADING })
        assertTrue(harness.events.isEmpty())

        repository.retryWalletRead()
        advanceUntilIdle()

        assertEquals(SecretState.UNAVAILABLE, repository.secretState.value)
        assertEquals(WalletInitializationState.CHECKING, repository.walletInitialization.value)
        assertEquals("3", harness.fakePrefs.committedString(StandardPreferenceKeys.ONBOARDING_STATE.key))
        assertTrue(harness.events.isEmpty())
        coVerify(exactly = 0) { SlipstreamSynchronizer.erase(any(), any(), any()) }
    }

    @Test
    fun authenticatedRetryKeepsTheReadGenerationUntilSdkRecoveryFinishes() = runTest {
        val access = WalletWriteAccess()
        val (repository, harness) = newRepository(OnboardingState.READY, fixtureWallet(), walletWriteAccess = access)
        repository.useTestScope(testScheduler)
        val wallet = harness.walletProvider as FakePersistableWalletProvider
        val release = CompletableDeferred<Unit>()
        val erase = launch { access.withSdkRecovery(access.token()) { release.await() } }
        runCurrent()
        var stillAllowed = true
        val retry = launch { repository.retryWalletRead { stillAllowed } }
        runCurrent()
        assertEquals(0, wallet.readRetries)

        stillAllowed = false
        release.complete(Unit)
        erase.join()
        retry.join()
        assertEquals(0, wallet.readRetries)

        repository.retryWalletRead()
        assertEquals(1, wallet.readRetries)
    }

    @Test
    fun authenticatedReadCanRecoverAfterResetWithoutReopeningOldWalletWrites() = runTest {
        val access = WalletWriteAccess()
        val availability = MutableStateFlow(StoredWalletAvailability.UNAVAILABLE)
        val provider = mockk<PersistableWalletProvider> {
            every { readGeneration } returns MutableStateFlow(0L)
            every { availabilityRead } returns availability.map { StoredWalletAvailabilityRead(null, it) }
            every { writeVersion } answers { access.token() }
            every { retryRead() } answers { availability.value = StoredWalletAvailability.ABSENT }
            coEvery { getPersistableWallet() } returns null
        }
        val (repository, harness) = newRepository(OnboardingState.NONE, null, provider, walletWriteAccess = access)
        repository.useTestScope(testScheduler)
        val retired = access.token()
        access.beginReset()
        repository.retryWalletRead()
        access.finishReset()

        assertEquals(SecretState.UNAVAILABLE, repository.secretState.first { it == SecretState.UNAVAILABLE })
        repository.retryWalletRead { false }
        verify(exactly = 0) { provider.retryRead() }
        repository.retryWalletRead()

        assertEquals(SecretState.NONE, repository.secretState.first { it == SecretState.NONE })
        verify(exactly = 1) { provider.retryRead() }
        assertNull(access.write(retired) { error("Retired write was admitted") })
        assertNull(access.write(access.token()) { error("Reset reopened writes before setup") })
        assertTrue(harness.events.isEmpty())
    }

    @Test
    fun startupEndpointMigrationWaitsUntilAnAdmittedWalletOperationFinishes() = runTest {
        val transport = WalletTransportAccess()
        val ready = mockk<Synchronizer>()
        val decorated = mockk<Synchronizer>()
        val engines = mockk<SynchronizerProvider> {
            every { coordinatorEngine } returns ready
            every { synchronizer } returns MutableStateFlow<Synchronizer?>(decorated)
        }
        val old = LightWalletEndpoint("retired.example", 443, true)
        val wallet = fixtureWallet().copy(endpoint = old)
        val (repository, harness) = newRepository(
            OnboardingState.READY, wallet, decommissionedHosts = setOf(old.host), walletTransport = transport,
            synchronizerOverride = engines,
        )
        repository.useTestScope(testScheduler)
        val release = CompletableDeferred<Unit>()
        val ongoing = launch { transport.whileOperating { release.await() } }
        runCurrent()
        repository.init()
        runCurrent()
        assertEquals(wallet, harness.walletProvider.requirePersistableWallet())
        assertTrue(harness.events.isEmpty())

        val provisioning = wallet.copy(walletInitMode = WalletInitMode.RestoreWallet)
        assertTrue(harness.walletProvider.storeIfCurrent(wallet, provisioning, harness.walletProvider.writeVersion))
        release.complete(Unit)
        ongoing.join()
        advanceUntilIdle()
        assertEquals(provisioning.copy(endpoint = LightWalletEndpoint("zec.rocks", 443, true)),
                     harness.walletProvider.requirePersistableWallet())
        assertFalse(transport.isRetired(ready))
        assertFalse(transport.isRetired(decorated))
    }

    @Test
    fun uncheckedRestoreDisablesTorAfterInterruptedSetup() =
        runTest {
            val torPreferences = RecordingPreferenceProvider(mutableListOf())
            val encrypted = mockk<EncryptedPreferenceProvider>()
            coEvery { encrypted() } returns torPreferences
            val firstTor = IsTorEnabledStorageProviderImpl(encrypted)
            val (first, firstHarness) = newRepository(OnboardingState.NONE, null, torPreference = firstTor)
            first.useTestScope(testScheduler)
            val firstWalletStore = firstHarness.walletProvider as FakePersistableWalletProvider
            firstWalletStore.failWritesBeforePublishing = true

            assertNull(firstTor.get())
            assertFailsWith<IllegalStateException> { first.restoreFixture(enableTor = true).await() }
            assertEquals(true, firstTor.get())
            assertNull(firstWalletStore.getPersistableWallet())
            val key = StandardPreferenceKeys.ONBOARDING_STATE.key
            assertEquals(OnboardingState.NONE.toNumber().toString(), firstHarness.fakePrefs.committedString(key))

            val restartedPreferences = torPreferences.reopen()
            coEvery { encrypted() } returns restartedPreferences
            val restartedTor = IsTorEnabledStorageProviderImpl(encrypted)
            val (restarted, restartedHarness) = newRepository(OnboardingState.NONE, null, torPreference = restartedTor)
            restarted.useTestScope(testScheduler)
            assertEquals(true, IsTorEnabledUseCase(restartedTor).observe().first())
            restartedPreferences.beforeStringCommit = { _, _ -> throw IOException("Cannot persist Tor setting") }
            assertFailsWith<IllegalStateException> { restarted.restoreFixture(enableTor = false).await() }
            restarted.walletInitialization.first { it == WalletInitializationState.FAILED }
            assertEquals(false, restartedTor.get())
            assertNull(restartedHarness.walletProvider.getPersistableWallet())
            assertEquals(SecretState.NONE, restarted.secretState.first { it != SecretState.LOADING })

            restartedPreferences.beforeStringCommit = { _, _ -> }
            restarted.restoreFixture(enableTor = false).await()

            val restored = restartedHarness.walletProvider.requirePersistableWallet()
            assertTrue(restored.seedPhrase == fixtureWallet().seedPhrase)
            restarted.secretState.first { it == SecretState.READY }
            coEvery { encrypted() } returns restartedPreferences.reopen()
            val reopenedTor = IsTorEnabledStorageProviderImpl(encrypted)
            assertEquals(false, reopenedTor.get())
            assertEquals(false, IsTorEnabledUseCase(reopenedTor).observe().first())
        }

    @Test
    fun failedTorCommitBlocksRestoreUntilTheAcceptedChoiceIsRetried() =
        runTest {
            val torPreferences = RecordingPreferenceProvider(mutableListOf())
            val encrypted = mockk<EncryptedPreferenceProvider>()
            coEvery { encrypted() } returns torPreferences
            val tor = IsTorEnabledStorageProviderImpl(encrypted)
            val (repository, harness) = newRepository(OnboardingState.NONE, null, torPreference = tor)
            repository.useTestScope(testScheduler)
            torPreferences.beforeStringCommit = { _, _ -> throw IOException("Cannot persist Tor setting") }

            assertFailsWith<IllegalStateException> { repository.restoreFixture(enableTor = true).await() }
            repository.walletInitialization.first { it == WalletInitializationState.FAILED }
            assertTrue(harness.events.isEmpty())
            assertNull(harness.walletProvider.getPersistableWallet())
            assertEquals(SecretState.NONE, repository.secretState.first { it != SecretState.LOADING })
            assertFailsWith<WalletInitializationConflictException> {
                repository.restoreFixture(enableTor = false).await()
            }

            torPreferences.beforeStringCommit = { _, _ -> }
            repository.restoreFixture(enableTor = true).await()
            repository.secretState.first { it == SecretState.READY }
            coEvery { encrypted() } returns torPreferences.reopen()
            assertEquals(true, IsTorEnabledUseCase(IsTorEnabledStorageProviderImpl(encrypted)).observe().first())
        }

    /**
     * Replaces the repository's production scope with one driven by the test's scheduler, and
     * registers both for cancellation in [tearDown] so no test leaves a live scope behind.
     */
    private fun WalletRepositoryImpl.useTestScope(scheduler: TestCoroutineScheduler) {
        scope = CoroutineScope(StandardTestDispatcher(scheduler)).also { scopes += it }
    }

    private suspend fun newRepository(
        onboardingState: OnboardingState,
        initialWallet: PersistableWallet?,
        persistableWalletProviderOverride: PersistableWalletProvider? = null,
        torPreference: IsTorEnabledStorageProvider = mockk(relaxed = true),
        resetPending: Boolean = false,
        transportGate: WalletSdkTransportGate? = null,
        accountDataSource: AccountDataSource? = null,
        decommissionedHosts: Set<String> = emptySet(),
        walletWriteAccess: WalletWriteAccess = WalletWriteAccess(),
        walletTransport: WalletTransportAccess = WalletTransportAccess(),
        synchronizerOverride: SynchronizerProvider? = null,
        storedOnboarding: String? = onboardingState.toNumber().toString(),
        onboardingReadFails: Boolean = false,
        addressBookStorage: AddressBookStorageProvider = mockk(relaxed = true),
    ): Pair<WalletRepositoryImpl, TestHarness> {
        val events = mutableListOf<String>()

        coEvery { SlipstreamSynchronizer.erase(any(), any(), any()) } coAnswers {
            events += "eraseSlipstream"
            true
        }
        coEvery { Synchronizer.erase(any(), any(), any()) } coAnswers {
            events += "erase"
            true
        }

        val configurationRepository =
            mockk<ConfigurationRepository> {
                every { configurationFlow } returns MutableStateFlow<Configuration?>(mockk())
            }

        val application = mockk<Application>(relaxed = true) {
            every { noBackupFilesDir } returns directory.root
            every { dataDir } returns directory.root
            every { filesDir } returns File(directory.root, "files")
            every { getDatabasePath(any()) } answers { File(directory.root, firstArg<String>()) }
            every { resources.getBoolean(any()) } returns true
        }

        val lightWalletEndpointProvider =
            mockk<LightWalletEndpointProvider> {
                every { getDefaultEndpoint() } returns LightWalletEndpoint("zec.rocks", 443, true)
                every { getDecommissionedHosts() } returns decommissionedHosts
                every { getEndpoints() } returns listOf(LightWalletEndpoint("benchmark.example.invalid", 443, true))
            }

        val persistableWalletProvider =
            persistableWalletProviderOverride ?: FakePersistableWalletProvider(initialWallet, events)

        val synchronizerProvider = synchronizerOverride ?:
            mockk<SynchronizerProvider>(relaxed = true) {
                every { synchronizer } returns MutableStateFlow<Synchronizer?>(null)
                every { coordinatorEngine } returns null
            }

        val fakePrefs = RecordingPreferenceProvider(events, onboardingReadFails)
        fakePrefs.seed(StandardPreferenceKeys.ONBOARDING_STATE.key, storedOnboarding)
        val standardPreferenceProvider = mockk<StandardPreferenceProvider>()
        coEvery { standardPreferenceProvider() } returns fakePrefs

        val restoreTimestampDataSource = mockk<RestoreTimestampDataSource>(relaxed = true)
        val walletBackupFlagStorageProvider = mockk<WalletBackupFlagStorageProvider>(relaxed = true)

        val walletRestoringStateProvider = mockk<WalletRestoringStateProvider>(relaxed = true)
        coEvery { walletRestoringStateProvider.store(any()) } coAnswers {
            events += "restoring=${firstArg<WalletRestoringState>()}"
        }

        val isIronwoodAnnouncementShownStorageProvider =
            mockk<IsIronwoodAnnouncementShownStorageProvider> {
                every { observe() } returns flowOf(null)
            }

        val repository =
            WalletRepositoryImpl(
                configurationRepository = configurationRepository,
                application = application,
                lightWalletEndpointProvider = lightWalletEndpointProvider,
                persistableWalletProvider = persistableWalletProvider,
                synchronizerProvider = synchronizerProvider,
                standardPreferenceProvider = standardPreferenceProvider,
                restoreTimestampDataSource = restoreTimestampDataSource,
                walletRestoringStateProvider = walletRestoringStateProvider,
                walletBackupFlagStorageProvider = walletBackupFlagStorageProvider,
                isIronwoodAnnouncementShownStorageProvider = isIronwoodAnnouncementShownStorageProvider,
                isTorEnabledStorageProvider = torPreference,
                resetProgressStore = mockk { every { isPending } returns MutableStateFlow(resetPending) },
                transportGate = transportGate,
                accountDataSource = accountDataSource,
                walletWriteAccess = walletWriteAccess,
                walletTransport = walletTransport,
                addressBookStorageProvider = addressBookStorage,
            )

        scopes += repository.scope
        scopes += repository.sharingScope

        return repository to TestHarness(
            events, fakePrefs, persistableWalletProvider, walletRestoringStateProvider,
            walletBackupFlagStorageProvider, application
        )
    }

    private data class TestHarness(
        val events: List<String>,
        val fakePrefs: RecordingPreferenceProvider,
        val walletProvider: PersistableWalletProvider,
        val restoringProvider: WalletRestoringStateProvider,
        val backupProvider: WalletBackupFlagStorageProvider,
        val application: Application,
    )
}

/**
 * A hand-written [PersistableWalletProvider] stand-in: MockK cannot mock a suspend member whose
 * parameter is the [PersistableWallet] value class in this codebase's setup, so [store] is
 * implemented directly, backed by a [MutableStateFlow] the way the real
 * `PersistableWalletProviderImpl` observes its storage provider.
 */
private class FakePersistableWalletProvider(
    initial: PersistableWallet?,
    private val events: MutableList<String>
) : PersistableWalletProvider {
    private val walletFlow = MutableStateFlow(initial)
    private var setupMode = initial?.walletInitMode?.takeUnless { it == WalletInitMode.ExistingWallet }
    private val writeAccess = WalletWriteAccess()
    var failWrites = false
    var failWritesBeforePublishing = false
    var readRetries = 0
        private set

    override val persistableWallet: Flow<PersistableWallet?> = walletFlow
    override val writeVersion get() = writeAccess.token()

    override fun retryRead() {
        readRetries++
    }

    override suspend fun store(persistableWallet: PersistableWallet) =
        writeAccess.replaceWallet {
            write(persistableWallet)
            setupMode = persistableWallet.walletInitMode.takeUnless { it == WalletInitMode.ExistingWallet }
        }

    override suspend fun storeIfCurrent(
        expected: PersistableWallet,
        replacement: PersistableWallet,
        version: Long,
    ): Boolean = writeAccess.write(version) {
        val wallet = walletFlow.value
        if (wallet?.copy(walletInitMode = expected.walletInitMode) != expected) {
            false
        } else {
            write(replacement)
            true
        }
    } ?: false

    override suspend fun getPersistableWallet(requireSdkAdmission: Boolean): PersistableWallet? = walletFlow.value

    override suspend fun getSetupMode(): WalletInitMode? = setupMode

    override suspend fun requirePersistableWallet(): PersistableWallet = checkNotNull(walletFlow.value)

    private fun write(wallet: PersistableWallet) {
        if (failWritesBeforePublishing) throw IOException("Cannot persist wallet")
        walletFlow.value = wallet
        // Android may update its memory cache even when commit reports a disk failure.
        if (failWrites) throw IOException("Synthetic persistence failure")
        events += "wallet"
    }
}

/**
 * A hand-written [PreferenceProvider] stand-in, not a MockK proxy: [PreferenceProvider]'s methods
 * take the [PreferenceKey] value class, and MockK's reflection-based call recorder throws on that
 * combination for suspend members. [observe] re-emits after every [putString] the way the real
 * `AndroidPreferenceProvider` re-emits on every preference change, so
 * `StandardPreferenceKeys.ONBOARDING_STATE.observe(...)` reacts to writes made through this fake.
 */
private class RecordingPreferenceProvider(
    private val events: MutableList<String>,
    private var onboardingReadFails: Boolean = false,
) : PreferenceProvider {
    private val values = mutableMapOf<String, String?>()
    private val committedValues = mutableMapOf<String, String?>()
    var beforeStringCommit: suspend (PreferenceKey, String?) -> Unit = { _, _ -> }
    private val changes =
        MutableSharedFlow<Unit>(replay = 1).apply {
            tryEmit(Unit)
        }

    /**
     * Sets [key]'s stored value directly, without recording it as an event or notifying
     * [observe] collectors — test setup, not an action under test.
     */
    fun seed(
        key: PreferenceKey,
        value: String?
    ) {
        values[key.key] = value
        committedValues[key.key] = value
    }

    fun committedString(key: PreferenceKey): String? = committedValues[key.key]

    fun reopen(): RecordingPreferenceProvider =
        RecordingPreferenceProvider(mutableListOf()).also { reopened ->
            committedValues.forEach { (key, value) -> reopened.seed(PreferenceKey(key), value) }
        }

    override suspend fun hasKey(key: PreferenceKey) = values.containsKey(key.key)

    override suspend fun putString(
        key: PreferenceKey,
        value: String?
    ) {
        values[key.key] = value
        if (key == StandardPreferenceKeys.ONBOARDING_STATE.key) {
            events += "onboarding=$value"
        }
        changes.emit(Unit)
        beforeStringCommit(key, value)
        committedValues[key.key] = value
    }

    override suspend fun putStringSet(
        key: PreferenceKey,
        value: Set<String>?
    ) = Unit

    override suspend fun putLong(
        key: PreferenceKey,
        value: Long?
    ) = Unit

    override suspend fun getLong(key: PreferenceKey): Long? = null

    override suspend fun getString(key: PreferenceKey): String? {
        if (onboardingReadFails && key == StandardPreferenceKeys.ONBOARDING_STATE.key) {
            throw ClassCastException("Unexpected preference value type")
        }
        return values[key.key]
    }

    override suspend fun getStringSet(key: PreferenceKey): Set<String>? = null

    override fun observe(key: PreferenceKey): Flow<String?> = changes.map { getString(key) }

    override suspend fun remove(key: PreferenceKey) {
        values.remove(key.key)
        committedValues.remove(key.key)
    }

    override suspend fun clearPreferences(): Boolean {
        values.clear()
        committedValues.clear()
        onboardingReadFails = false
        return true
    }
}
