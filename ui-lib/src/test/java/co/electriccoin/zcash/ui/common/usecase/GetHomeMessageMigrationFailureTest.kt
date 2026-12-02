package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.model.PercentDecimal
import co.electriccoin.zcash.ui.common.model.SynchronizerError
import co.electriccoin.zcash.ui.common.model.WalletRestoringState
import co.electriccoin.zcash.ui.common.model.WalletSnapshot
import co.electriccoin.zcash.ui.common.provider.EngineFailure
import co.electriccoin.zcash.ui.common.repository.HomeMessageCacheRepositoryImpl
import co.electriccoin.zcash.ui.common.repository.HomeMessageData
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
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
    ) = GetHomeMessageUseCase(
        walletBackupMessageUseCase = mockk { every { observe() } returns backup },
        crashReportingStorageProvider = mockk { every { observe() } returns flowOf(false) },
        walletSnapshotDataSource = mockk { every { observe() } returns snapshots },
        exchangeRateRepository = mockk { every { state } returns MutableStateFlow(ExchangeRateState.OptedOut) },
        accountDataSource = mockk { every { selectedAccount } returns flowOf(null) },
        messageAvailabilityDataSource = mockk(relaxUnitFun = true),
        cache = HomeMessageCacheRepositoryImpl(mockk()),
        isTorEnabledStorageProvider = mockk { every { observe() } returns flowOf(false) },
        migrationHomeMessageSource = mockk { every { observe() } returns flowOf(null) },
        votingHomeMessageSource = mockk {
            every { observeIsCoinholderPollingMessageVisible() } returns flowOf(false)
        },
        synchronizerProvider = mockk {
            every { error } returns errors
            every { engineFailureChanges } returns failures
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
        val useCase = useCase(snapshots, MutableStateFlow(null), failures)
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
        val observed = EngineFailure(mockk<Synchronizer>(), failure)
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
        val useCase = useCase(snapshots, errors, failures, backup)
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
}
