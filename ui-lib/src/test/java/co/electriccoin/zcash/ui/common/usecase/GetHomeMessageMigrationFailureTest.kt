package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.model.PercentDecimal
import co.electriccoin.zcash.ui.common.datasource.WalletEngineSnapshot
import co.electriccoin.zcash.ui.common.datasource.WalletSnapshotDataSource
import co.electriccoin.zcash.ui.common.datasource.WalletSnapshotDataSourceImpl
import co.electriccoin.zcash.ui.common.model.SynchronizerError
import co.electriccoin.zcash.ui.common.model.WalletRestoringState
import co.electriccoin.zcash.ui.common.model.WalletSnapshot
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.provider.EngineFailure
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.repository.HomeMessageCacheRepositoryImpl
import co.electriccoin.zcash.ui.common.repository.HomeMessageData
import co.electriccoin.zcash.ui.common.repository.ReceiveTransaction
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class GetHomeMessageMigrationFailureTest {
    private fun useCase(
        snapshots: StateFlow<WalletSnapshot?>,
        errors: StateFlow<SynchronizerError?>,
        failures: StateFlow<EngineFailure?> = MutableStateFlow(null),
        backup: Flow<WalletBackupData> = flowOf(WalletBackupData.Unavailable),
        engine: Synchronizer = mockk(),
        actualSnapshots: WalletSnapshotDataSource? = null,
        actualSynchronizers: SynchronizerProvider? = null,
        actualBackup: WalletBackupMessageUseCase? = null,
        showTorOptIn: Boolean = false,
    ) = GetHomeMessageUseCase(
        walletBackupMessageUseCase = actualBackup ?: mockk { every { observe() } returns backup },
        crashReportingStorageProvider = mockk { every { observe() } returns flowOf(false) },
        walletSnapshotDataSource = actualSnapshots ?: mockk {
            every { observeCurrentEngine() } returns snapshots.map { it?.let { WalletEngineSnapshot(engine, it) } }
        },
        exchangeRateRepository = mockk { every { state } returns MutableStateFlow(ExchangeRateState.OptedOut) },
        accountDataSource = mockk { every { selectedAccount } returns flowOf(null) },
        messageAvailabilityDataSource = mockk(relaxUnitFun = true),
        cache = HomeMessageCacheRepositoryImpl(mockk()),
        isTorEnabledStorageProvider = mockk {
            every { observe() } returns flowOf(false.takeUnless { showTorOptIn })
        },
        migrationHomeMessageSource = mockk { every { observe() } returns flowOf(null) },
        votingHomeMessageSource = mockk {
            every { observeIsCoinholderPollingMessageVisible() } returns flowOf(false)
        },
        synchronizerProvider = actualSynchronizers ?: mockk {
            every { error } returns errors
            every { engineFailureChanges } returns failures
            every { isCurrentEngine(engine) } returns true
        },
    )

    @Test
    fun migrationReadFailureOffersHelpWhileStartingAndDisconnected() = runTest {
        val snapshots = MutableStateFlow<WalletSnapshot?>(null)
        val errors = MutableStateFlow<SynchronizerError?>(null)
        val useCase = useCase(snapshots, errors)
        val messages = mutableListOf<HomeMessageData?>()
        backgroundScope.launch { useCase.observe().collect { messages += it } }
        runCurrent()

        val failure = SynchronizerError.MigrationStateUnavailable
        errors.value = failure
        advanceTimeBy(1001)
        assertEquals(HomeMessageData.Error(failure), messages.last())

        snapshots.value = WalletSnapshot(
            status = Synchronizer.Status.DISCONNECTED,
            progress = PercentDecimal(0f),
            synchronizerError = failure,
            isSpendable = false,
            restoringState = WalletRestoringState.INITIATING,
        )
        advanceTimeBy(1001)
        assertEquals(HomeMessageData.Error(failure), messages.last())

        errors.value = null
        advanceTimeBy(1001)
        assertEquals(HomeMessageData.Disconnected, messages.last())
    }

    @Test
    fun homeUsesTheCompleteLatestEngineFailureDespiteAnOlderWalletSnapshot() = runTest {
        val snapshots = MutableStateFlow<WalletSnapshot?>(null)
        val engine = mockk<Synchronizer>()
        val stale = SynchronizerError.Processor(IllegalStateException("old fixture"))
        val latest = SynchronizerError.Processor(IllegalStateException("current fixture"))
        val observed = EngineFailure(engine, latest)
        val failures = MutableStateFlow<EngineFailure?>(observed)
        val useCase = useCase(snapshots, MutableStateFlow(null), failures, engine = engine)
        val messages = mutableListOf<HomeMessageData?>()
        backgroundScope.launch { useCase.observe().collect { messages += it } }
        runCurrent()

        snapshots.value = WalletSnapshot(
            status = Synchronizer.Status.SYNCED,
            progress = PercentDecimal(1f),
            synchronizerError = stale,
            isSpendable = true,
            restoringState = WalletRestoringState.INITIATING,
        )
        advanceTimeBy(1001)
        assertEquals(HomeMessageData.Error(latest, observed.episode), messages.last())

        val replacement = EngineFailure(engine, latest)
        failures.value = replacement
        advanceTimeBy(1001)
        assertEquals(HomeMessageData.Error(latest, replacement.episode), messages.last())
    }

    @Test
    fun inactiveAndMissingSnapshotsClearTheStaleEngineBanner() = runTest {
        val failure = SynchronizerError.Processor(IllegalStateException("previous engine"))
        val engine = mockk<Synchronizer>()
        val observed = EngineFailure(engine, failure)
        val active = WalletSnapshot(
            status = Synchronizer.Status.SYNCED,
            progress = PercentDecimal(1f),
            synchronizerError = failure,
            isSpendable = true,
            restoringState = WalletRestoringState.INITIATING,
        )
        val snapshots = MutableStateFlow<WalletSnapshot?>(active)
        val errors = MutableStateFlow<SynchronizerError?>(null)
        val failures = MutableStateFlow<EngineFailure?>(observed)
        val backup = MutableStateFlow<WalletBackupData>(WalletBackupData.Unavailable)
        val useCase = useCase(snapshots, errors, failures, backup, engine)
        val messages = mutableListOf<HomeMessageData?>()
        backgroundScope.launch { useCase.observe().collect { messages += it } }

        for (status in listOf(Synchronizer.Status.STOPPED, Synchronizer.Status.INITIALIZING, null)) {
            snapshots.value = active
            failures.value = observed
            advanceTimeBy(1001)
            assertEquals(HomeMessageData.Error(failure, observed.episode), messages.last())

            snapshots.value = status?.let { active.copy(status = it) }
            failures.value = null
            advanceTimeBy(1001)
            assertNull(messages.last())
        }

        errors.value = SynchronizerError.MigrationStateUnavailable
        advanceTimeBy(1001)
        assertEquals(HomeMessageData.Error(SynchronizerError.MigrationStateUnavailable), messages.last())
        backup.value = WalletBackupData.Available(WalletBackupLockoutDuration.TWO_DAYS)
        advanceTimeBy(1001)
        assertEquals(HomeMessageData.Backup, messages.last())
    }

    @Test
    fun thePresentationSnapshotStaysRetainedWhileHomeClearsTheWithdrawnEngine() = runTest {
        val previous = engine(Synchronizer.Status.DISCONNECTED)
        val progress = MutableStateFlow(PercentDecimal(0f))
        val replacement = engine(Synchronizer.Status.SYNCING, progress)
        val engines = MutableStateFlow<Synchronizer?>(previous)
        val errors = MutableStateFlow<SynchronizerError?>(null)
        val failures = MutableStateFlow<EngineFailure?>(null)
        val provider = mockk<SynchronizerProvider> {
            every { synchronizer } returns engines
            every { error } returns errors
            every { engineFailureChanges } returns failures
            every { isCurrentEngine(any()) } answers { firstArg<Synchronizer>() === engines.value }
        }
        val source = WalletSnapshotDataSourceImpl(
            synchronizerProvider = provider,
            walletRestoringStateProvider = mockk {
                every { observe() } returns flowOf(WalletRestoringState.RESTORING)
            },
            persistableWalletProvider = mockk {
                every { persistableWallet } returns flowOf(mockk())
            },
            scope = backgroundScope,
        )
        val messages = mutableListOf<HomeMessageData?>()
        val useCase = useCase(source.observe(), errors, actualSnapshots = source, actualSynchronizers = provider)
        backgroundScope.launch { useCase.observe().collect { messages += it } }
        runCurrent()
        assertEquals(HomeMessageData.Disconnected, messages.last())

        engines.value = null
        runCurrent()
        assertEquals(Synchronizer.Status.DISCONNECTED, source.observe().value?.status)
        assertNull(messages.last())

        engines.value = replacement
        val stale = SynchronizerError.Processor(IllegalStateException("withdrawn fixture"))
        failures.value = EngineFailure(previous, stale)
        repeat(4) { step ->
            progress.value = PercentDecimal(step * 0.1f)
            advanceTimeBy(100)
            runCurrent()
            assertEquals(HomeMessageData.Restoring(false, progress.value.decimal * 100f), messages.last())
        }
    }

    @Test
    fun unavailableBackupPreferencesDoNotInterruptMigrationHelpAndRetryWhenReadable() = runTest {
        val backupReadable = MutableStateFlow(false)
        var attempts = 0
        val backup = WalletBackupMessageUseCaseImpl(
            walletBackupFlagStorageProvider = mockk {
                every { observe() } returns flow {
                    attempts++
                    if (!backupReadable.value) throw IOException("fixture unavailable")
                    emit(false)
                }
            },
            walletBackupRemindMeCountStorageProvider = mockk { every { observe() } returns flowOf(0) },
            walletBackupRemindMeTimestampStorageProvider = mockk { every { observe() } returns flowOf(null) },
            accountDataSource = mockk { every { selectedAccount } returns flowOf(mockk<ZodlAccount>()) },
            transactionRepository = mockk {
                every { transactions } returns flowOf(listOf(mockk<ReceiveTransaction.Success>()))
            },
        )
        val migrationUnavailable = SynchronizerError.MigrationStateUnavailable
        val errors = MutableStateFlow<SynchronizerError?>(migrationUnavailable)
        val messages = mutableListOf<HomeMessageData?>()
        val useCase = useCase(MutableStateFlow(null), errors, actualBackup = backup)
        backgroundScope.launch { useCase.observe().collect { messages += it } }
        runCurrent()

        assertEquals(1, attempts)
        assertEquals(HomeMessageData.Error(migrationUnavailable), messages.last())
        backupReadable.value = true
        advanceTimeBy(30_001)
        assertEquals(2, attempts)
        assertEquals(HomeMessageData.Backup, messages.last())
    }

    @Test
    fun clearingMigrationHelpDoesNotWaitForAnEligibleOptionalCue() = runTest {
        val unavailable = SynchronizerError.MigrationStateUnavailable
        val snapshots = MutableStateFlow<WalletSnapshot?>(
            WalletSnapshot(
                status = Synchronizer.Status.SYNCED,
                progress = PercentDecimal(1f),
                synchronizerError = null,
                isSpendable = true,
                restoringState = WalletRestoringState.INITIATING,
            ),
        )
        val errors = MutableStateFlow<SynchronizerError?>(unavailable)
        val useCase = useCase(snapshots, errors, showTorOptIn = true)
        val messages = mutableListOf<HomeMessageData?>()
        backgroundScope.launch { useCase.observe().collect { messages += it } }
        runCurrent()
        assertEquals(HomeMessageData.Error(unavailable), messages.last())

        errors.value = null
        runCurrent()
        assertNull(messages.last())
    }

    private fun engine(
        state: Synchronizer.Status,
        progressUpdates: StateFlow<PercentDecimal> = MutableStateFlow(PercentDecimal(1f)),
    ): Synchronizer = mockk {
        every { status } returns MutableStateFlow(state)
        every { progress } returns progressUpdates
        every { networkHeight } returns MutableStateFlow(null)
        every { fullyScannedHeight } returns MutableStateFlow(null)
        every { areFundsSpendable } returns MutableStateFlow(false)
    }
}
