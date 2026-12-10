package co.electriccoin.zcash.ui.screen.deletewallet

import android.app.Application
import android.content.Context
import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.WalletInitMode
import cash.z.ecc.android.sdk.fixture.WalletFixture
import cash.z.ecc.android.sdk.model.BlockHeight
import cash.z.ecc.android.sdk.model.PersistableWallet
import cash.z.ecc.android.sdk.model.SeedPhrase
import cash.z.ecc.android.sdk.model.ZcashNetwork
import co.electriccoin.lightwallet.client.model.LightWalletEndpoint
import co.electriccoin.zcash.preference.AndroidPreferenceProvider
import co.electriccoin.zcash.preference.EncryptedPreferenceProvider
import co.electriccoin.zcash.preference.api.PreferenceProvider
import co.electriccoin.zcash.preference.StandardPreferenceProvider
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.AddressBookDataSourceImpl
import co.electriccoin.zcash.ui.common.datasource.MetadataDataSourceImpl
import co.electriccoin.zcash.ui.common.model.AddressBook
import co.electriccoin.zcash.ui.common.model.AddressBookContact
import co.electriccoin.zcash.ui.common.model.OnboardingState
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.WalletRestoringState
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.provider.AddressBookKeyStorageProvider
import co.electriccoin.zcash.ui.common.provider.AddressBookProviderImpl
import co.electriccoin.zcash.ui.common.provider.AddressBookStorageProviderImpl
import co.electriccoin.zcash.ui.common.provider.DirectorySync
import co.electriccoin.zcash.ui.common.provider.LightWalletEndpointProvider
import co.electriccoin.zcash.ui.common.provider.MetadataKeyStorageProvider
import co.electriccoin.zcash.ui.common.provider.MetadataProviderImpl
import co.electriccoin.zcash.ui.common.provider.MetadataStorageProviderImpl
import co.electriccoin.zcash.ui.common.provider.PersistableWalletProvider
import co.electriccoin.zcash.ui.common.provider.PersistableWalletProviderImpl
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.WalletRestoringStateProvider
import co.electriccoin.zcash.ui.common.provider.WalletTransportAccess
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.provider.seedRecoveryFixture
import co.electriccoin.zcash.ui.common.repository.AddressBookRepository
import co.electriccoin.zcash.ui.common.repository.AddressBookRepositoryImpl
import co.electriccoin.zcash.ui.common.repository.GiftCardRepository
import co.electriccoin.zcash.ui.common.repository.MetadataRepository
import co.electriccoin.zcash.ui.common.repository.MetadataRepositoryImpl
import co.electriccoin.zcash.ui.common.repository.WalletInitializationConflictException
import co.electriccoin.zcash.ui.common.repository.WalletInitializationState
import co.electriccoin.zcash.ui.common.repository.WalletRepositoryImpl
import co.electriccoin.zcash.ui.common.serialization.ADDRESS_BOOK_ENCRYPTION_KEY_SIZE
import co.electriccoin.zcash.ui.common.serialization.addressbook.AddressBookEncryptorImpl
import co.electriccoin.zcash.ui.common.serialization.addressbook.AddressBookKey
import co.electriccoin.zcash.ui.common.serialization.addressbook.AddressBookSerializer
import co.electriccoin.zcash.ui.common.serialization.metadata.MetadataEncryptorImpl
import co.electriccoin.zcash.ui.common.serialization.metadata.MetadataKey
import co.electriccoin.zcash.ui.common.serialization.metadata.MetadataSerializer
import co.electriccoin.zcash.ui.common.usecase.EditAccountFixtures
import co.electriccoin.zcash.ui.common.usecase.RecoverFromSeedMismatchUseCase
import co.electriccoin.zcash.ui.preference.StandardPreferenceKeys
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.util.SecretBytes
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.time.Duration.Companion.seconds

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ResetWalletWriteOwnershipTest {
    @get:Rule val directory = TemporaryFolder()

    @Test
    fun resetClosesAdmissionAndDrainsTheRetainedBroadcastBeforeSdkWithdrawal() = runBlocking {
        val fixture = Fixture()
        val preparation = CompletableDeferred<Unit>()
        coEvery { fixture.giftRepository.quiesceForWalletReset() } coAnswers { preparation.complete(Unit) }
        val release = fixture.transport.whileOperating { it.retainUntilDrain() }
        val operation = launch { fixture.reset()(keepFiles = true) }
        try {
            withTimeout(10.seconds) { preparation.await() }
            assertTrue(fixture.progress.isPending.value)
            assertNull(fixture.transport.withStableEndpoint { error("Pending Reset must close admission") })
            assertFalse(fixture.progress.isSdkInputSuppressed.value)
            coVerify(exactly = 0) { fixture.sdkData() }
        } finally {
            release()
        }
        withTimeout(10.seconds) { operation.join() }
        coVerify(exactly = 1) { fixture.sdkData() }
        assertFalse(fixture.progress.isPending.value)
    }

    @Test
    fun resetDoesNotWaitForAnEngineThatNeverBecameAvailable() = runBlocking {
        val fixture = Fixture()
        fixture.walletProvider.store(originalWallet())
        val started = CompletableDeferred<Unit>()
        val engines = MutableStateFlow<Synchronizer?>(null)
        val provider = mockk<SynchronizerProvider> {
            every { synchronizer } returns engines
            coEvery { getSynchronizer() } coAnswers {
                started.complete(Unit)
                engines.filterNotNull().first()
            }
        }
        val operation = async { fixture.transport.whileOperating { fixture.transport.current(provider) } }
        try {
            withTimeout(10.seconds) { started.await() }
            withTimeout(10.seconds) { fixture.reset()(keepFiles = true) }
            assertNull(withTimeout(10.seconds) { operation.await() })
            assertNull(engines.value)
            coVerify(exactly = 1) { fixture.sdkData() }
            assertFalse(fixture.progress.isPending.value)
        } finally {
            operation.cancelAndJoin()
        }
    }

    @Test
    fun walletEditsCannotRecreateDeletedFilesDuringOrAfterReset() = runBlocking {
        val fixture = Fixture()
        val key = fixture.metadataKey
        val storage = fixture.metadataStorage
        val account = EditAccountFixtures.zodl()
        val owner = account.sdkAccount.accountUuid
        val metadata = fixture.metadataRepository(account)
        val contacts = fixture.contactRepository()
        val contactFile = fixture.contactStorage.getStorageTarget(fixture.contactKey)
        contacts.saveContact("Before reset", "original-recipient", null)
        assertTrue(metadata.createOrUpdateTxNote("original-tx", "before reset", owner, 0))
        assertTrue(contactFile.isFile)
        assertEquals(1, storage.getStorageFiles(key).size)
        val sdkEraseEntered = CompletableDeferred<Unit>()
        val finishSdkErase = CompletableDeferred<Unit>()
        coEvery { fixture.sdkData() } coAnswers {
            sdkEraseEntered.complete(Unit)
            finishSdkErase.await()
        }
        val reset = fixture.reset(metadata, contacts)
        val operation = launch { reset(keepFiles = false) }
        try {
            withTimeout(10.seconds) { sdkEraseEntered.await() }
            assertEquals(ResetStage.ERASE_SDK, fixture.progress.getStage())
            assertTrue(storage.getStorageFiles(key).isEmpty())
            assertFalse(contactFile.exists())
            assertFalse(metadata.createOrUpdateTxNote("late-tx", "during reset", owner, 0))
            assertFailsWith<IllegalStateException> { contacts.saveContact("During reset", "late-recipient", null) }
        } finally {
            finishSdkErase.complete(Unit)
        }
        operation.join()

        assertNull(fixture.progress.getStage())
        assertFalse(metadata.createOrUpdateTxNote("late-tx", "after reset", owner, 0))
        assertFailsWith<IllegalStateException> { contacts.saveContact("After reset", "late-recipient", null) }
        assertTrue(storage.getStorageFiles(key).isEmpty())
        assertFalse(contactFile.exists())
    }

    @Test
    fun aSurvivingMetadataObserverRereadsDiskAfterSameAccountSetup() = runBlocking {
        val fixture = Fixture()
        val original = originalWallet()
        fixture.walletProvider.store(original)
        val account = EditAccountFixtures.zodl()
        val accounts = MutableStateFlow<List<WalletAccount>?>(listOf(account))
        val metadata = fixture.metadataRepository(account, accounts)
        val uuid = account.sdkAccount.accountUuid
        val collector = launch { metadata.metadata.collect {} }
        try {
            assertTrue(metadata.createOrUpdateTxNote("tx", "before reset", uuid, fixture.walletProvider.writeVersion))
            val saved = withTimeout(10.seconds) {
                metadata.metadata.first { it[uuid]?.accountMetadata?.annotations?.isNotEmpty() == true }.getValue(uuid)
            }

            fixture.reset(metadata)(keepFiles = false)
            accounts.value = null
            withTimeout(10.seconds) { metadata.metadata.first { it.isEmpty() } }

            val recovered = saved.copy(
                accountMetadata = saved.accountMetadata.copy(
                    annotations = saved.accountMetadata.annotations.map { it.copy(content = "after restore") },
                ),
            )
            val key = fixture.metadataKey
            val file = fixture.metadataStorage.getOrCreateStorageFile(key)
            fixture.metadataProvider.writeMetadataToFile(file, recovered, key)
            fixture.walletProvider.store(original)
            accounts.value = listOf(account)

            val refreshed = withTimeout(10.seconds) { metadata.metadata.first { uuid in it }.getValue(uuid) }
            assertEquals("after restore", refreshed.accountMetadata.annotations.single().content)
        } finally {
            collector.cancelAndJoin()
        }
    }

    @Test
    fun resetDrainsThePendingSdkReopenAndAllowsAnExplicitRestore() = runBlocking {
        val fixture = Fixture()
        val original = originalWallet()
        fixture.walletProvider.store(original)
        val erase = PausedRecovery(fixture.walletProvider, fixture.writeAccess)
        val recovery = launch { erase.recover(fixture.writeAccess.token()) }
        val replacement = original.copy(endpoint = LightWalletEndpoint("restored.example.invalid", 443, true))
        val doReset = fixture.reset()
        try {
            withTimeout(10.seconds) { erase.started.await() }
            val reset = launch(start = CoroutineStart.UNDISPATCHED) { doReset(keepFiles = true) }
            withTimeout(10.seconds) { fixture.progress.isPending.first { it } }
            assertFalse(reset.isCompleted)
            assertFalse(fixture.progress.isSdkInputSuppressed.value)
            coVerify(exactly = 0) { fixture.sdkData() }
            erase.finish.complete(Unit)
            withTimeout(10.seconds) { reset.join() }
        } finally {
            erase.finish.complete(Unit)
        }
        recovery.join()

        assertNull(fixture.progress.getStage())
        assertNull(fixture.walletProvider.getPersistableWallet())
        fixture.walletProvider.store(replacement)
        assertEquals(replacement.endpoint, fixture.walletProvider.requirePersistableWallet().endpoint)
    }

    @Test
    fun recoveryCannotOverwriteAnEndpointChangedDuringTheSameWalletGeneration() = runBlocking {
        val fixture = Fixture()
        val provider = fixture.walletProvider
        provider.store(originalWallet())
        val original = provider.requirePersistableWallet()
        val version = provider.writeVersion
        val replacement = original.copy(endpoint = LightWalletEndpoint("updated.example.invalid", 443, true))
        val erase = PausedRecovery(provider, fixture.writeAccess)
        val recovery = launch { erase.recover(version) }
        try {
            withTimeout(10.seconds) { erase.started.await() }
            val prepared = provider.requirePersistableWallet()
            assertEquals(original.walletInitMode, prepared.walletInitMode)
            assertTrue(provider.storeIfCurrent(prepared, replacement.copy(
                birthday = prepared.birthday, walletInitMode = prepared.walletInitMode
            ), version))
            assertEquals(version, provider.writeVersion)
            assertEquals(replacement.endpoint, provider.requirePersistableWallet().endpoint)
        } finally {
            erase.finish.complete(Unit)
        }
        recovery.join()

        assertEquals(replacement.endpoint, provider.requirePersistableWallet().endpoint)
    }

    @Test
    fun aContactEditAwaitingAnAccountDoesNotBlockReset() = runBlocking {
        val fixture = Fixture()
        fixture.walletProvider.store(originalWallet())
        val lookupStarted = CompletableDeferred<Unit>()
        val resetCompleted = CompletableDeferred<Unit>()
        val contacts = fixture.contactRepository {
            lookupStarted.complete(Unit)
            awaitCancellation()
        }
        val writer = launch { contacts.saveContact("Pending edit", "synthetic-recipient", null) }
        try {
            withTimeout(10.seconds) { lookupStarted.await() }
            launch {
                fixture.reset(contacts = contacts)(keepFiles = false)
                resetCompleted.complete(Unit)
            }
            withTimeout(10.seconds) { resetCompleted.await() }
            assertTrue(writer.isActive)
            assertNull(fixture.progress.getStage())
            assertNull(fixture.walletProvider.getPersistableWallet())
            assertFalse(fixture.contactStorage.getStorageTarget(fixture.contactKey).exists())
        } finally {
            writer.cancelAndJoin()
        }
    }

    @Test
    fun failedPreparationKeepsResetPendingUntilRetryAndExplicitWalletSetupReopensWrites() = runBlocking {
        val fixture = Fixture()
        val original = originalWallet()
        fixture.walletProvider.store(original)
        val oldVersion = fixture.walletProvider.writeVersion
        coEvery { fixture.giftRepository.quiesceForWalletReset() } throws IOException("Synthetic preparation failure")

        assertFailsWith<IOException> { fixture.reset()(keepFiles = false) }
        assertEquals(ResetStage.DELETE_LOCAL_FILES, fixture.progress.getStage())
        coVerify(exactly = 0) { fixture.sdkData() }
        assertFailsWith<IllegalStateException> { fixture.walletProvider.store(original) }
        assertFalse(fixture.walletProvider.storeIfCurrent(original, original, oldVersion))

        coEvery { fixture.giftRepository.quiesceForWalletReset() } returns Unit
        fixture.reset()(keepFiles = true)

        assertNull(fixture.progress.getStage())
        assertNull(fixture.walletProvider.getPersistableWallet())
        assertNull(fixture.writeAccess.write(fixture.walletProvider.writeVersion) { true })
        fixture.walletProvider.store(original)
        assertTrue(fixture.walletProvider.storeIfCurrent(original, original, fixture.walletProvider.writeVersion))
        assertFalse(fixture.walletProvider.storeIfCurrent(original, original, oldVersion))
    }

    @Test
    fun resetDrainsSetupMetadataBeforeErasingAndRetiresTheOldRestore() = runBlocking {
        val fixture = Fixture()
        val provisioning = CompletableDeferred<Unit>()
        val continueSetup = CompletableDeferred<Unit>()
        coEvery { fixture.restoring.store(WalletRestoringState.RESTORING) } coAnswers {
            provisioning.complete(Unit)
            continueSetup.await()
        }
        val repository = fixture.walletRepository()
        val wallet = originalWallet()
        try {
            val restore = repository.restoreWallet(wallet.network, wallet.seedPhrase, checkNotNull(wallet.birthday))
            withTimeout(10.seconds) { provisioning.await() }
            val setupVersion = fixture.writeAccess.setupVersion.value
            val reset = launch { fixture.reset()(keepFiles = false) }
            withTimeout(10.seconds) { fixture.writeAccess.setupVersion.first { it != setupVersion } }
            coVerify(exactly = 0) { fixture.sdkData() }
            continueSetup.complete(Unit)
            withTimeout(10.seconds) { reset.join() }

            assertFailsWith<WalletInitializationConflictException> { restore.await() }
            assertNull(fixture.walletProvider.getPersistableWallet())
            assertEquals(OnboardingState.NONE, fixture.onboardingState())
            repository.retryWalletInitialization()
            val newBirthday = BlockHeight.new(1_000_000L)
            withTimeout(10.seconds) {
                repository.restoreWallet(wallet.network, wallet.seedPhrase, newBirthday).await()
            }
            assertEquals(newBirthday, fixture.walletProvider.requirePersistableWallet().birthday)
        } finally {
            continueSetup.complete(Unit)
            repository.scope.cancel()
            repository.sharingScope.cancel()
        }
    }

    @Test
    fun setupQueuedBeforeResetCannotRestoreItsSeedAfterResetCompletes() = runBlocking {
        val fixture = Fixture()
        val dispatcher = StandardTestDispatcher()
        val repository = fixture.walletRepository(CoroutineScope(dispatcher))
        val wallet = originalWallet()
        try {
            val stale = repository.restoreWallet(wallet.network, wallet.seedPhrase, checkNotNull(wallet.birthday))
            fixture.reset()(keepFiles = false)
            dispatcher.scheduler.runCurrent()
            assertFailsWith<WalletInitializationConflictException> { stale.await() }
            assertNull(fixture.walletProvider.getPersistableWallet())
            assertEquals(OnboardingState.NONE, fixture.onboardingState())
        } finally {
            repository.scope.cancel()
            repository.sharingScope.cancel()
        }
    }

    @Test
    fun setupRequestedDuringErasureIsRejectedBeforeItCanQueue() = runBlocking {
        val fixture = Fixture()
        val dispatcher = StandardTestDispatcher()
        val repository = fixture.walletRepository(CoroutineScope(dispatcher))
        val erasing = CompletableDeferred<Unit>()
        val continueErasing = CompletableDeferred<Unit>()
        coEvery { fixture.sdkData() } coAnswers {
            erasing.complete(Unit)
            continueErasing.await()
        }
        val reset = launch { fixture.reset()(keepFiles = false) }
        try {
            withTimeout(10.seconds) { erasing.await() }
            val wallet = originalWallet()
            val stale = repository.restoreWallet(wallet.network, wallet.seedPhrase, checkNotNull(wallet.birthday))
            assertTrue(stale.isCompleted)
            assertFailsWith<WalletInitializationConflictException> { stale.await() }
            continueErasing.complete(Unit)
            withTimeout(10.seconds) { reset.join() }
            dispatcher.scheduler.runCurrent()
            assertNull(fixture.walletProvider.getPersistableWallet())
            assertEquals(OnboardingState.NONE, fixture.onboardingState())
        } finally {
            continueErasing.complete(Unit)
            repository.scope.cancel()
            repository.sharingScope.cancel()
        }
    }

    @Test
    fun retryAfterProvisioningKeepsTheAcknowledgedRestoreRecord() = runBlocking {
        val fixture = Fixture()
        val repository = fixture.walletRepository()
        val wallet = originalWallet()
        val birthday = checkNotNull(wallet.birthday)
        coEvery { fixture.restoring.store(WalletRestoringState.RESTORING) } throws IOException("Interrupted setup")
        try {
            val failure = assertFailsWith<IllegalStateException> {
                withTimeout(10.seconds) {
                    repository.restoreWallet(wallet.network, wallet.seedPhrase, birthday).await()
                }
            }
            assertEquals("Wallet initialization failed", failure.message)
            withTimeout(10.seconds) {
                repository.walletInitialization.first { it == WalletInitializationState.FAILED }
            }
            val provider = fixture.walletProvider
            val accepted = provider.requirePersistableWallet()
            val version = provider.writeVersion
            provider.markProvisioned(accepted, version, stillUsesEngine = { true }, onCommitted = {})
            assertEquals(WalletInitMode.ExistingWallet, provider.requirePersistableWallet().walletInitMode)
            assertEquals(WalletInitMode.RestoreWallet, provider.getSetupMode())

            coEvery { fixture.restoring.store(WalletRestoringState.RESTORING) } returns Unit
            repository.restoreWallet(wallet.network, wallet.seedPhrase, birthday).await()

            assertEquals(version, provider.writeVersion)
            assertEquals(WalletInitMode.RestoreWallet, provider.getSetupMode())
            assertEquals(OnboardingState.READY, fixture.onboardingState())
        } finally {
            repository.scope.cancel()
            repository.sharingScope.cancel()
        }
    }

    @Test
    fun contactObserverFromAnEarlierWalletCannotMigrateLegacyFileAfterRestore() = runBlocking {
        val fixture = Fixture()
        val first = originalWallet()
        fixture.walletProvider.store(first)
        val oldObserver = fixture.contactSource.observe(fixture.contactKey)
        fixture.reset(contacts = fixture.contactRepository())(keepFiles = false)
        fixture.walletProvider.store(first)

        val timestamp = Instant.fromEpochMilliseconds(123)
        val book = AddressBook(
            lastUpdated = timestamp,
            contacts = listOf(AddressBookContact("Legacy contact", "legacy-recipient", timestamp, null)),
        )
        val legacy = fixture.contactStorage.getLegacyUnencryptedStorageTarget()
        legacy.outputStream().use { fixture.contactSerializer.serializeAddressBook(it, book) }
        assertNull(withTimeoutOrNull(1.seconds) { oldObserver.filterNotNull().first() })
        assertTrue(legacy.isFile)
        assertFalse(fixture.contactStorage.getStorageTarget(fixture.contactKey).exists())

        val restored = withTimeout(10.seconds) {
            fixture.contactSource.observe(fixture.contactKey).filterNotNull().first()
        }
        assertEquals(book, restored)
        assertFalse(legacy.exists())
    }

    private fun originalWallet() = PersistableWallet(
        network = ZcashNetwork.Testnet,
        birthday = WalletFixture.Alice.getBirthday(ZcashNetwork.Testnet),
        endpoint = LightWalletEndpoint("original.example.invalid", 443, true),
        seedPhrase = SeedPhrase.new(WalletFixture.Alice.seedPhrase),
        walletInitMode = WalletInitMode.ExistingWallet,
    )

    private class PausedRecovery(provider: PersistableWalletProvider, access: WalletWriteAccess) {
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val recover = RecoverFromSeedMismatchUseCase(provider, seedRecoveryFixture {
            started.complete(Unit)
            finish.await()
            true
        }, access)
    }

    private inner class Fixture {
        private val files = directory.newFolder("files")
        val context = mockk<Context> {
            every { filesDir } returns files
            every { noBackupFilesDir } returns directory.root
        }
        val sync = DirectorySync {}
        val progress = ResetProgressStore(context, sync)
        val writeAccess = WalletWriteAccess(progress)
        val transport = WalletTransportAccess(resetProgress = progress)
        private val androidPreferences = AndroidPreferenceProvider(
            RuntimeEnvironment.getApplication().getSharedPreferences("reset-ownership", Context.MODE_PRIVATE),
            Dispatchers.Unconfined,
        )
        private val encryptedProvider = mockk<EncryptedPreferenceProvider> {
            coEvery { this@mockk.invoke() } returns androidPreferences
            coEvery { clearForWalletReset() } coAnswers { androidPreferences.clearPreferences() }
            coEvery { purgeQuarantine() } returns true
        }
        private val prefs: PreferenceProvider = AndroidPreferenceProvider(
            RuntimeEnvironment.getApplication().getSharedPreferences("reset-ownership-standard", Context.MODE_PRIVATE),
            Dispatchers.Unconfined,
        )
        private val standardProvider = mockk<StandardPreferenceProvider> {
            coEvery { this@mockk.invoke() } returns prefs
        }
        val walletProvider = PersistableWalletProviderImpl(
            encryptedProvider, LightWalletEndpointProvider(RuntimeEnvironment.getApplication()),
            writeAccess, progress, standardProvider
        )
        val restoring = mockk<WalletRestoringStateProvider>(relaxed = true)
        val metadataKey = MetadataKey(listOf(SecretBytes.copyFrom(ByteArray(32) { 1 }, InsecureSecretKeyAccess.get())))
        val metadataStorage = MetadataStorageProviderImpl(context, sync)
        val metadataProvider = MetadataProviderImpl(MetadataEncryptorImpl(MetadataSerializer()), sync)
        val contactStorage = AddressBookStorageProviderImpl(context, sync)
        val contactKey = AddressBookKey(
            SecretBytes.copyFrom(ByteArray(ADDRESS_BOOK_ENCRYPTION_KEY_SIZE) { 1 }, InsecureSecretKeyAccess.get())
        )
        val contactSerializer = AddressBookSerializer()
        val contactSource = AddressBookDataSourceImpl(
            contactStorage,
            AddressBookProviderImpl(AddressBookEncryptorImpl(contactSerializer), contactSerializer, sync),
            sync,
            writeAccess,
        )
        val giftRepository = mockk<GiftCardRepository>(relaxed = true)
        val sdkData = mockk<ResetWalletSdkDataUseCase>(relaxUnitFun = true)

        suspend fun onboardingState() =
            OnboardingState.fromNumber(StandardPreferenceKeys.ONBOARDING_STATE.getValue(prefs))

        fun walletRepository(scopeOverride: CoroutineScope? = null): WalletRepositoryImpl {
            val repository = WalletRepositoryImpl(
                configurationRepository = mockk { every { configurationFlow } returns MutableStateFlow(null) },
                application = mockk<Application> {
                    every { filesDir } returns files
                    every { dataDir } returns directory.root
                    every { noBackupFilesDir } returns directory.root
                    every { getDatabasePath(any()) } answers { File(directory.root, firstArg<String>()) }
                    every { resources.getBoolean(any()) } returns true
                },
                lightWalletEndpointProvider = mockk {
                    every { getDefaultEndpoint() } returns originalWallet().endpoint
                },
                persistableWalletProvider = walletProvider,
                synchronizerProvider = mockk(relaxed = true),
                standardPreferenceProvider = standardProvider,
                restoreTimestampDataSource = mockk(relaxed = true),
                walletRestoringStateProvider = restoring,
                walletBackupFlagStorageProvider = mockk(relaxed = true),
                isIronwoodAnnouncementShownStorageProvider = mockk { every { observe() } returns flowOf(null) },
                isTorEnabledStorageProvider = mockk(relaxed = true),
                resetProgressStore = progress,
                walletWriteAccess = writeAccess,
                walletTransport = WalletTransportAccess(),
                addressBookStorageProvider = mockk(relaxed = true),
            )
            if (scopeOverride != null) {
                repository.scope.cancel()
                repository.scope = scopeOverride
            }
            return repository
        }

        fun metadataRepository(
            account: WalletAccount,
            accounts: MutableStateFlow<List<WalletAccount>?> = MutableStateFlow(listOf(account)),
        ) = MetadataRepositoryImpl(
            accountDataSource = mockk<AccountDataSource> {
                every { selectedAccount } returns MutableStateFlow<WalletAccount?>(account)
                every { allAccounts } returns accounts
                coEvery { getSelectedAccount() } returns account
            },
            metadataDataSource = MetadataDataSourceImpl(
                metadataStorage, metadataProvider, mockk(), walletWriteAccess = writeAccess,
            ),
            metadataKeyStorageProvider = mockk<MetadataKeyStorageProvider> {
                coEvery { get(account.sdkAccount.accountUuid) } returns metadataKey
            },
            persistableWalletProvider = walletProvider,
            simpleSwapAssetProvider = mockk(),
            walletWriteAccess = writeAccess,
        )

        fun contactRepository(lookup: (suspend () -> ZodlAccount)? = null): AddressBookRepository {
            val account = EditAccountFixtures.zodl()
            return AddressBookRepositoryImpl(
                addressBookDataSource = contactSource,
                addressBookKeyStorageProvider = mockk<AddressBookKeyStorageProvider> {
                    coEvery { getAddressBookKey() } returns contactKey
                },
                accountDataSource = mockk<AccountDataSource> {
                    every { zashiAccount } returns flowOf(account)
                    coEvery { getZashiAccount() } coAnswers { lookup?.invoke() ?: account }
                },
                persistableWalletProvider = walletProvider,
                blockchainProvider = mockk(),
                walletWriteAccess = writeAccess,
            )
        }

        fun reset(
            metadata: MetadataRepository = mockk(relaxed = true),
            contacts: AddressBookRepository = mockk(relaxed = true),
        ) = ResetZashiUseCase(
            resetWalletSdkData = sdkData,
            standardPreferenceProvider = standardProvider,
            encryptedPreferenceProvider = encryptedProvider,
            homeMessageCacheRepository = mockk(relaxed = true),
            biometricRepository = mockk(relaxed = true),
            addressBookRepository = contacts,
            metadataRepository = metadata,
            migrationAppHooks = mockk(relaxed = true),
            giftCardRepository = giftRepository,
            progressStore = progress,
            deleteSharedQRImages = mockk(relaxed = true),
            deleteLegacySharedExports = mockk(relaxed = true),
            walletWriteAccess = writeAccess,
            walletTransport = transport,
        )
    }
}
