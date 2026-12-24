package co.electriccoin.zcash.ui.common.repository

import android.app.Application
import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.WalletInitMode
import cash.z.ecc.android.sdk.model.FastestServersResult
import cash.z.ecc.android.sdk.model.PersistableWallet
import cash.z.ecc.android.sdk.fixture.WalletFixture
import cash.z.ecc.android.sdk.model.SeedPhrase
import cash.z.ecc.android.sdk.model.ZcashNetwork
import co.electriccoin.lightwallet.client.model.LightWalletEndpoint
import co.electriccoin.zcash.configuration.model.map.Configuration
import co.electriccoin.zcash.global.WalletSdkTransportGate
import co.electriccoin.zcash.global.WalletSdkTransportRead
import co.electriccoin.zcash.preference.StandardPreferenceProvider
import co.electriccoin.zcash.preference.api.PreferenceProvider
import co.electriccoin.zcash.preference.model.entry.PreferenceKey
import co.electriccoin.zcash.ui.common.datasource.RestoreTimestampDataSource
import co.electriccoin.zcash.ui.common.model.OnboardingState
import co.electriccoin.zcash.ui.common.model.WalletRestoringState
import co.electriccoin.zcash.ui.common.provider.AddressBookStorageProvider
import co.electriccoin.zcash.ui.common.provider.IsIronwoodAnnouncementShownStorageProvider
import co.electriccoin.zcash.ui.common.provider.LightWalletEndpointProvider
import co.electriccoin.zcash.ui.common.provider.PersistableWalletProvider
import co.electriccoin.zcash.ui.common.provider.StoredWalletAvailability
import co.electriccoin.zcash.ui.common.provider.StoredWalletAvailabilityRead
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.WalletBackupFlagStorageProvider
import co.electriccoin.zcash.ui.common.provider.WalletRestoringStateProvider
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.viewmodel.SecretState
import co.electriccoin.zcash.ui.preference.StandardPreferenceKeys
import co.electriccoin.zcash.ui.screen.deletewallet.ResetProgressStore
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Regression coverage for MOB-1836: the onboarding flag ([OnboardingState]) and the stored wallet
 * live in separate preference files and can diverge when the encrypted store is recreated after
 * provable corruption. [resolveSecretState] and [WalletRepositoryImpl.init] keep a wallet-less app
 * out of READY and preserve its SDK data for explicit recovery.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WalletRepositoryImplTest {
    internal val scopes = mutableListOf<CoroutineScope>()

    @BeforeTest
    fun setUp() {
        mockkObject(PersistableWallet.Companion)
        coEvery { PersistableWallet.new(any(), any(), any(), any()) } returns mockk(relaxed = true)

        mockkObject(Synchronizer.Companion)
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
        val (repository, _) = newRepository(OnboardingState.NONE, null, engines = engines)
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
        val (repository, _) = newRepository(OnboardingState.NONE, null, engines = engines)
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
        assertEquals(SecretState.SETTING_UP, resolveSecretState(true, OnboardingState.NONE, true, true))
        assertEquals(SecretState.LOADING, resolveSecretState(false, OnboardingState.READY, true))
    }

    @Test
    fun missingStoredWalletRequiresRecovery() =
        runTest {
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
    fun incompleteOnboardingWaitsForTheWalletRecordRead() = runTest {
        val reads = MutableStateFlow(StoredWalletAvailabilityRead(null, StoredWalletAvailability.CHECKING))
        val walletProvider = mockk<PersistableWalletProvider> {
            every { readGeneration } returns MutableStateFlow(0L)
            every { availabilityRead } returns reads
        }
        val (repository, _) = newRepository(
            OnboardingState.NONE, null, persistableWalletProviderOverride = walletProvider,
        )
        backgroundScope.launch { repository.secretState.collect {} }
        runCurrent()
        assertEquals(SecretState.LOADING, repository.secretState.value)

        reads.value = StoredWalletAvailabilityRead(null, StoredWalletAvailability.PRESENT)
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
    fun continueAfterRepositoryRecreationPreservesTheStoredWallet() =
        runTest {
            val storedWallet = fixtureWallet()
            val (repository, harness) = newRepository(OnboardingState.NONE, storedWallet)
            repository.useTestScope(testScheduler)

            assertEquals(SecretState.INCOMPLETE, repository.secretState.first { it != SecretState.LOADING })
            repository.continueWalletSetup()
            advanceUntilIdle()

            val recovered = harness.walletProvider.requirePersistableWallet()
            assertTrue(recovered.seedPhrase == storedWallet.seedPhrase)
            assertEquals(storedWallet.network, recovered.network)
            assertEquals(WalletInitMode.RestoreWallet, recovered.walletInitMode)
            io.mockk.verify(exactly = 0) { harness.contacts.quarantineUnboundLegacyFile() }
            assertEquals(listOf("wallet", "restoring=RESTORING", "onboarding=3"), harness.events)
            coVerify(exactly = 0) { PersistableWallet.new(any(), any(), any(), any()) }
            coVerify(exactly = 0) { harness.backupProvider.store(any()) }
        }

    @Test
    fun invalidOnboardingWithAStoredWalletRequiresExplicitContinue() = runTest {
        val wallet = fixtureWallet()
        val (repository, harness) = newRepository(
            OnboardingState.NONE, wallet, storedOnboarding = "invalid",
        )
        repository.useTestScope(testScheduler)
        assertEquals(SecretState.INCOMPLETE, repository.secretState.first { it != SecretState.LOADING })

        repository.createNewWallet()
        advanceUntilIdle()
        assertEquals(emptyList(), harness.events)

        repository.continueWalletSetup()
        advanceUntilIdle()
        assertEquals(wallet.seedPhrase, harness.walletProvider.requirePersistableWallet().seedPhrase)
        assertEquals("3", harness.fakePrefs.getString(StandardPreferenceKeys.ONBOARDING_STATE.key))
        coVerify(exactly = 0) { Synchronizer.erase(any(), any(), any()) }
    }

    @Test
    fun continueInterruptedNewSetupDoesNotMarkTheSeedBackedUp() = runTest {
        val wallet = fixtureWallet()
        val (repository, harness) = newRepository(OnboardingState.NONE, wallet, setupMode = WalletInitMode.NewWallet)
        repository.useTestScope(testScheduler)

        repository.continueWalletSetup()
        advanceUntilIdle()

        assertEquals(wallet.seedPhrase, harness.walletProvider.requirePersistableWallet().seedPhrase)
        assertEquals(wallet.birthday, harness.walletProvider.requirePersistableWallet().birthday)
        assertEquals(listOf("wallet", "restoring=INITIATING", "onboarding=3"), harness.events)
        coVerify(exactly = 0) { harness.backupProvider.store(any()) }
    }

    @Test
    fun continueInterruptedRestorePreservesItsBackupAcknowledgement() = runTest {
        val wallet = fixtureWallet()
        val (repository, harness) =
            newRepository(OnboardingState.NONE, wallet, setupMode = WalletInitMode.RestoreWallet)
        repository.useTestScope(testScheduler)

        repository.continueWalletSetup()
        advanceUntilIdle()

        assertEquals(wallet.seedPhrase, harness.walletProvider.requirePersistableWallet().seedPhrase)
        assertEquals(wallet.birthday, harness.walletProvider.requirePersistableWallet().birthday)
        assertEquals(listOf("wallet", "restoring=RESTORING", "onboarding=3"), harness.events)
        coVerify(exactly = 1) { harness.backupProvider.store(true) }
    }

    @Test
    fun restoreAfterRepositoryRecreationRequiresExplicitContinue() =
        runTest {
            val storedWallet = fixtureWallet()
            val (repository, harness) = newRepository(OnboardingState.NONE, storedWallet)
            repository.useTestScope(testScheduler)

            repository.restoreWallet(
                ZcashNetwork.Mainnet,
                storedWallet.seedPhrase,
                WalletFixture.Alice.getBirthday(ZcashNetwork.Mainnet)
            )
            advanceUntilIdle()

            val recovered = harness.walletProvider.requirePersistableWallet()
            assertTrue(recovered.seedPhrase == storedWallet.seedPhrase)
            assertEquals(ZcashNetwork.Testnet, recovered.network)
            assertEquals(emptyList(), harness.events)
            repository.continueWalletSetup()
            advanceUntilIdle()
            assertEquals(listOf("wallet", "restoring=RESTORING", "onboarding=3"), harness.events)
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
            assertEquals(WalletInitializationState.FAILED, repository.walletInitialization.value)

            coEvery { harness.restoringProvider.store(any()) } returns Unit
            repository.continueWalletSetup()
            advanceUntilIdle()
            assertTrue(harness.walletProvider.requirePersistableWallet().seedPhrase == storedWallet.seedPhrase)
            assertEquals(WalletInitializationState.IDLE, repository.walletInitialization.value)
            coVerify(exactly = 0) { PersistableWallet.new(any(), any(), any(), any()) }
            coVerify(exactly = 0) { harness.backupProvider.store(any()) }
        }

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

            assertEquals(WalletInitializationState.FAILED, repository.walletInitialization.value)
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
            assertEquals(WalletInitializationState.IDLE, repository.walletInitialization.value)
            assertEquals("3", harness.fakePrefs.getString(StandardPreferenceKeys.ONBOARDING_STATE.key))
            coVerify(exactly = 1) { PersistableWallet.new(any(), any(), any(), any()) }
            assertEquals(listOf("wallet", "restoring=INITIATING", "onboarding=3"), harness.events)
        }

    @Test
    fun failedRestoreBeforeFirstWriteDoesNotReplaceLaterCreate() = runTest {
        val (repository, harness) = newRepository(OnboardingState.NONE, null)
        repository.useTestScope(testScheduler)
        every { harness.contacts.quarantineUnboundLegacyFile() } throws IOException("directory sync")
        repository.restoreFixture()
        advanceUntilIdle()
        assertEquals(WalletInitializationState.FAILED, repository.walletInitialization.value)
        assertEquals(null, harness.walletProvider.getPersistableWallet())

        every { harness.contacts.quarantineUnboundLegacyFile() } returns Unit
        repository.createNewWallet()
        advanceUntilIdle()
        assertEquals(WalletInitializationState.IDLE, repository.walletInitialization.value)
        coVerify(exactly = 1) { PersistableWallet.new(any(), any(), any(), any()) }
        coVerify(exactly = 0) { harness.backupProvider.store(true) }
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
            assertEquals(WalletInitializationState.FAILED, repository.walletInitialization.value)
            assertEquals("0", harness.fakePrefs.getString(StandardPreferenceKeys.ONBOARDING_STATE.key))
            coVerify(exactly = 0) { harness.backupProvider.store(any()) }

            walletProvider.failWrites = false
            repository.createNewWallet()
            advanceUntilIdle()

            assertEquals(accepted, walletProvider.requirePersistableWallet())
            assertEquals(WalletInitializationState.IDLE, repository.walletInitialization.value)
            assertEquals("3", harness.fakePrefs.getString(StandardPreferenceKeys.ONBOARDING_STATE.key))
            coVerify(exactly = 0) { PersistableWallet.new(any(), any(), any(), any()) }
            coVerify(exactly = 1) { harness.backupProvider.store(true) }
        }

    @Test
    fun partialRestoreRejectsAnotherIdentityAndUsesTheLatestTorChoiceForTheSameWallet() = runTest {
        val (repository, harness) = newRepository(OnboardingState.NONE, null, setupMode = WalletInitMode.RestoreWallet)
        repository.useTestScope(testScheduler)
        val provider = harness.walletProvider as FakePersistableWalletProvider
        val wallet = fixtureWallet()
        val birthday = checkNotNull(wallet.birthday)
        coEvery { harness.restoringProvider.store(any()) } throws IOException("after wallet storage")
        repository.restoreWallet(wallet.network, wallet.seedPhrase, birthday, false)
        advanceUntilIdle()
        assertEquals(WalletInitializationState.FAILED, repository.walletInitialization.value)
        assertEquals(listOf(false), provider.torChoices)

        coEvery { harness.restoringProvider.store(any()) } returns Unit
        val changed = cash.z.ecc.android.sdk.model.BlockHeight.new(birthday.value + 1L)
        repository.restoreWallet(wallet.network, wallet.seedPhrase, changed, true)
        advanceUntilIdle()
        assertEquals(WalletInitializationState.FAILED, repository.walletInitialization.value)
        assertEquals(listOf(false), provider.torChoices)
        repository.restoreWallet(wallet.network, wallet.seedPhrase, birthday, true)
        advanceUntilIdle()
        assertEquals(listOf(false, true), provider.torChoices)
        assertEquals(WalletInitializationState.IDLE, repository.walletInitialization.value)
    }

    @Test
    fun failedMetadataWriteRetriesTheAcceptedWallet() =
        runTest {
            val (repository, harness) = newRepository(OnboardingState.NONE, null)
            repository.useTestScope(testScheduler)
            coEvery { harness.restoringProvider.store(any()) } throws IllegalStateException("test failure")

            repository.createNewWallet()
            advanceUntilIdle()
            assertEquals(WalletInitializationState.FAILED, repository.walletInitialization.value)
            val accepted = harness.walletProvider.getPersistableWallet()

            coEvery { harness.restoringProvider.store(any()) } returns Unit
            repository.restoreFixture()
            advanceUntilIdle()

            assertEquals(accepted, harness.walletProvider.getPersistableWallet())
            assertEquals("3", harness.fakePrefs.getString(StandardPreferenceKeys.ONBOARDING_STATE.key))
            assertEquals(WalletInitializationState.IDLE, repository.walletInitialization.value)
            coVerify(exactly = 1) { PersistableWallet.new(any(), any(), any(), any()) }
            coVerify { harness.restoringProvider.store(WalletRestoringState.INITIATING) }
            coVerify(exactly = 0) { harness.restoringProvider.store(WalletRestoringState.RESTORING) }
        }

    @Test
    fun failedRestoreMetadataRetriesTheAcceptedRestoreAfterCompetingCreate() =
        runTest {
            val (repository, harness) = newRepository(OnboardingState.NONE, null)
            repository.useTestScope(testScheduler)
            coEvery { harness.restoringProvider.store(any()) } throws IllegalStateException("test failure")
            repository.restoreFixture()
            advanceUntilIdle()
            val acceptedSeed = harness.walletProvider.requirePersistableWallet().seedPhrase

            coEvery { harness.restoringProvider.store(any()) } returns Unit
            repository.createNewWallet()
            advanceUntilIdle()

            assertTrue(harness.walletProvider.requirePersistableWallet().seedPhrase == acceptedSeed)
            assertEquals(WalletInitializationState.IDLE, repository.walletInitialization.value)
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
            assertEquals(WalletInitializationState.FAILED, repository.walletInitialization.value)
            assertEquals(emptyList(), harness.events)

            repository.useTestScope(testScheduler)
            repository.createNewWallet()
            advanceUntilIdle()
            assertEquals(1, harness.events.count { it == "wallet" })
            assertEquals(WalletInitializationState.IDLE, repository.walletInitialization.value)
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
            assertEquals(WalletInitializationState.FAILED, repository.walletInitialization.value)

            coEvery { harness.restoringProvider.store(any()) } returns Unit
            repository.useTestScope(testScheduler)
            repository.createNewWallet()
            advanceUntilIdle()
            assertEquals(accepted, harness.walletProvider.getPersistableWallet())
            assertEquals(WalletInitializationState.IDLE, repository.walletInitialization.value)
            coVerify(exactly = 1) { PersistableWallet.new(any(), any(), any(), any()) }
        }

    @Test
    fun incompleteRecoveryPreventsReplacementWhenThePriorWalletIsMissing() = runTest {
        val (repository, harness) = newRepository(OnboardingState.READY, null)
        repository.useTestScope(testScheduler)
        repository.init()
        repeat(3) { repository.createNewWallet() }
        advanceUntilIdle()

        assertEquals(WalletInitializationState.FAILED, repository.walletInitialization.value)
        assertEquals(SecretState.UNAVAILABLE, repository.secretState.first { it != SecretState.LOADING })
        assertEquals(emptyList(), harness.events)
        coVerify(exactly = 0) { PersistableWallet.new(any(), any(), any(), any()) }
        coVerify(exactly = 0) { Synchronizer.erase(any(), any(), any()) }
    }

    @Test
    fun initPreservesOnboardingAndSdkDataWhenTheWalletRecordIsMissing() =
        runTest {
            val (repository, harness) = newRepository(onboardingState = OnboardingState.READY, initialWallet = null)
            repository.useTestScope(testScheduler)

            repository.init()
            advanceUntilIdle()

            assertEquals("3", harness.fakePrefs.getString(StandardPreferenceKeys.ONBOARDING_STATE.key))
            assertEquals(emptyList(), harness.events)
            coVerify(exactly = 0) { Synchronizer.erase(any(), any(), any()) }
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
    fun initPreservesAnAccountDuringRecordPublication() =
        runTest {
            val (repository, harness) =
                newRepository(
                    onboardingState = OnboardingState.READY,
                    initialWallet = null,
                    persistableWalletProviderOverride =
                        WalletStoredAfterFirstReadProvider(mockk(relaxed = true)),
                )
            repository.useTestScope(testScheduler)

            repository.init()
            advanceUntilIdle()

            assertEquals("3", harness.fakePrefs.getString(StandardPreferenceKeys.ONBOARDING_STATE.key))
            assertEquals(emptyList(), harness.events)
            coVerify(exactly = 0) { Synchronizer.erase(any(), any(), any()) }
        }

    @Test
    fun initNeitherResetsOnboardingNorErasesWhenTheWalletReadFails() =
        runTest {
            val failingWalletProvider =
                mockk<PersistableWalletProvider> {
                    every { readGeneration } returns MutableStateFlow(0L)
                    every { persistableWallet } returns MutableSharedFlow()
                    every { availabilityRead } returns
                        flowOf(StoredWalletAvailabilityRead(null, StoredWalletAvailability.UNAVAILABLE))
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
            coVerify(exactly = 0) { Synchronizer.erase(any(), any(), any()) }
        }

    @Test
    fun readableWalletWithUnavailableTorChoiceCanRetryOrEnterAuthenticatedRecovery() = runTest {
        val generation = MutableStateFlow(0L)
        val wallet = mockk<PersistableWallet>(relaxed = true)
        val walletProvider = mockk<PersistableWalletProvider> {
            every { readGeneration } returns generation
            every { availabilityRead } returns generation.map {
                StoredWalletAvailabilityRead(it, StoredWalletAvailability.PRESENT)
            }
            every { retryRead() } answers { generation.value++ }
            coEvery { getPersistableWallet() } returns wallet
        }
        val readiness = MutableStateFlow<WalletSdkTransportRead?>(null)
        val gate = mockk<WalletSdkTransportGate> { every { this@mockk.readiness } returns readiness }
        val (repository, _) = newRepository(
            onboardingState = OnboardingState.READY,
            initialWallet = wallet,
            persistableWalletProviderOverride = walletProvider,
            transportGate = gate,
        )
        repository.useTestScope(testScheduler)

        readiness.value = WalletSdkTransportRead(0L, verified = false)
        assertEquals(SecretState.UNAVAILABLE, repository.secretState.first { it != SecretState.LOADING })
        assertTrue(repository.canResetUnavailableWallet())

        repository.retryWalletRead { true }
        assertEquals(1L, generation.value)
        assertFalse(repository.canResetUnavailableWallet())
        readiness.value = WalletSdkTransportRead(1L, verified = true, choice = false)
        assertEquals(SecretState.READY, repository.secretState.first { it == SecretState.READY })
        assertFalse(repository.canResetUnavailableWallet())
        coVerify(exactly = 0) { Synchronizer.erase(any(), any(), any()) }
    }

    /**
     * Replaces the repository's production scope with one driven by the test's scheduler, and
     * registers both for cancellation in [tearDown] so no test leaves a live scope behind.
     */
    private fun WalletRepositoryImpl.useTestScope(scheduler: TestCoroutineScheduler) {
        scope = CoroutineScope(StandardTestDispatcher(scheduler)).also { scopes += it }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
private suspend fun WalletRepositoryImplTest.newRepository(
    onboardingState: OnboardingState,
    initialWallet: PersistableWallet?,
    persistableWalletProviderOverride: PersistableWalletProvider? = null,
    engines: MutableStateFlow<Synchronizer?> = MutableStateFlow(null),
    setupMode: WalletInitMode? = null,
    storedOnboarding: String = onboardingState.toNumber().toString(),
    transportGate: WalletSdkTransportGate? = null,
): Pair<WalletRepositoryImpl, TestHarness> {
    val events = mutableListOf<String>()

    coEvery { Synchronizer.erase(any(), any(), any()) } coAnswers {
        events += "erase"
        true
    }

    val configurationRepository =
        mockk<ConfigurationRepository> {
            every { configurationFlow } returns MutableStateFlow<Configuration?>(mockk())
        }

    val sdkFixtureRoot = File("synthetic-sdk-fixture")
    val application = mockk<Application>(relaxed = true) {
        every { noBackupFilesDir } returns sdkFixtureRoot
        every { dataDir } returns sdkFixtureRoot
        every { getDatabasePath(any()) } answers { File(sdkFixtureRoot, firstArg<String>()) }
    }

    val lightWalletEndpointProvider =
        mockk<LightWalletEndpointProvider> {
            every { getDefaultEndpoint() } returns LightWalletEndpoint("zec.rocks", 443, true)
            every { getDecommissionedHosts() } returns emptySet()
            every { getEndpoints() } returns listOf(LightWalletEndpoint("zec.rocks", 443, true))
        }

    val persistableWalletProvider =
        persistableWalletProviderOverride ?: FakePersistableWalletProvider(initialWallet, events, setupMode)

    val synchronizerProvider =
        mockk<SynchronizerProvider>(relaxed = true) {
            every { synchronizer } returns engines
        }

    val fakePrefs = RecordingPreferenceProvider(events)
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

    val resetProgress = ResetProgressStore(application, directorySync = {})
    val contacts = mockk<AddressBookStorageProvider>(relaxed = true)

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
            resetProgressStore = resetProgress,
            walletWriteAccess = WalletWriteAccess(resetProgress),
            addressBookStorageProvider = contacts,
            transportGate = transportGate,
        )

    scopes += repository.scope
    scopes += repository.sharingScope

    return repository to TestHarness(
        events, fakePrefs, persistableWalletProvider, walletRestoringStateProvider,
        walletBackupFlagStorageProvider, contacts,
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
    private val events: MutableList<String>,
    private val setupMode: WalletInitMode?,
) : PersistableWalletProvider {
    private val walletFlow = MutableStateFlow(initial)
    var failWrites = false
    val torChoices = mutableListOf<Boolean>()

    override suspend fun storeRestore(wallet: PersistableWallet, enableTor: Boolean) {
        store(wallet)
        torChoices += enableTor
    }

    override suspend fun getSetupMode() = setupMode

    override val persistableWallet: Flow<PersistableWallet?> = walletFlow

    override suspend fun store(persistableWallet: PersistableWallet) {
        walletFlow.value = persistableWallet
        // Android may update its memory cache even when commit reports a disk failure.
        if (failWrites) throw IOException("Synthetic persistence failure")
        events += "wallet"
    }

    override suspend fun getPersistableWallet(): PersistableWallet? = walletFlow.value

    override suspend fun requirePersistableWallet(): PersistableWallet = checkNotNull(walletFlow.value)
}

/**
 * Reports no wallet on the first read and a stored wallet on every read after it, which is the
 * shape of a wallet record published while startup is reading. Startup must preserve the SDK.
 */
private class WalletStoredAfterFirstReadProvider(
    private val storedLater: PersistableWallet
) : PersistableWalletProvider {
    private val walletFlow = MutableStateFlow<PersistableWallet?>(null)

    override val persistableWallet: Flow<PersistableWallet?> = walletFlow

    override suspend fun store(persistableWallet: PersistableWallet) {
        walletFlow.value = persistableWallet
    }

    override suspend fun getPersistableWallet(): PersistableWallet? =
        walletFlow.value.also { walletFlow.value = storedLater }

    override suspend fun requirePersistableWallet(): PersistableWallet = checkNotNull(walletFlow.value)
}

/**
 * A hand-written [PreferenceProvider] stand-in, not a MockK proxy: [PreferenceProvider]'s methods
 * take the [PreferenceKey] value class, and MockK's reflection-based call recorder throws on that
 * combination for suspend members. [observe] re-emits after every [putString] the way the real
 * `AndroidPreferenceProvider` re-emits on every preference change, so
 * `StandardPreferenceKeys.ONBOARDING_STATE.observe(...)` reacts to writes made through this fake.
 */
private class RecordingPreferenceProvider(
    private val events: MutableList<String>
) : PreferenceProvider {
    private val values = mutableMapOf<String, String?>()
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

    override suspend fun getString(key: PreferenceKey): String? = values[key.key]

    override suspend fun getStringSet(key: PreferenceKey): Set<String>? = null

    override fun observe(key: PreferenceKey): Flow<String?> = changes.map { getString(key) }

    override suspend fun remove(key: PreferenceKey) {
        values.remove(key.key)
    }

    override suspend fun clearPreferences(): Boolean {
        values.clear()
        return true
    }
}

private fun fixtureWallet() = PersistableWallet(
    network = ZcashNetwork.Testnet,
    birthday = WalletFixture.Alice.getBirthday(ZcashNetwork.Testnet),
    endpoint = LightWalletEndpoint("zec.rocks", 443, true),
    seedPhrase = SeedPhrase.new(WalletFixture.Alice.seedPhrase),
    walletInitMode = WalletInitMode.ExistingWallet,
)

private fun WalletRepositoryImpl.restoreFixture() =
    restoreWallet(
        ZcashNetwork.Testnet,
        SeedPhrase.new(WalletFixture.Alice.seedPhrase),
        WalletFixture.Alice.getBirthday(ZcashNetwork.Testnet)
    )

private data class TestHarness(
    val events: List<String>,
    val fakePrefs: RecordingPreferenceProvider,
    val walletProvider: PersistableWalletProvider,
    val restoringProvider: WalletRestoringStateProvider,
    val backupProvider: WalletBackupFlagStorageProvider,
    val contacts: AddressBookStorageProvider,
)
