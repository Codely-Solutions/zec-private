package co.electriccoin.zcash.ui.common.usecase

import android.content.Context
import cash.z.ecc.android.sdk.AttentionReason
import cash.z.ecc.android.sdk.MigrationNextAction
import cash.z.ecc.android.sdk.MigrationState
import cash.z.ecc.android.sdk.MigrationTransferState
import cash.z.ecc.android.sdk.MigrationTransferStates
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import cash.z.ecc.android.sdk.fixture.AccountFixture
import cash.z.ecc.android.sdk.model.PersistableWallet
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccount
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.provider.PendingMigrationTorFailureStorageProvider
import co.electriccoin.zcash.ui.common.provider.PersistableWalletProvider
import co.electriccoin.zcash.ui.screen.home.HomeArgs
import co.electriccoin.zcash.ui.screen.migration.complete.MigrationCompleteArgs
import co.electriccoin.zcash.ui.screen.migration.invalid.MigrationTransferInvalidArgs
import co.electriccoin.zcash.ui.screen.migration.progress.MigrationProgressArgs
import co.electriccoin.zcash.ui.screen.migration.sending.MigrationSendingArgs
import co.electriccoin.zcash.work.MigrationLiveDriver
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class CheckMigrationRecoveryUseCaseTest {
    // A single test account — mirrors the pattern used across the other migration VM/use-case
    // tests (e.g. MigrationKeystoneScanVMTest) so accountDataSource.getAllAccounts() has exactly
    // one account for the multi-account driver-start/worker-revival loop to iterate.
    private val testSdkAccount =
        AccountFixture.new(
            accountUuid = UUID.fromString("00000000-0000-0000-0000-000000000001")
        )
    private val testWalletAccount: WalletAccount =
        mockk(relaxed = true) {
            every { sdkAccount } returns testSdkAccount
            every { isSpendable } returns true
            every { isSelected } returns true
        }
    private val ownerKey = testSdkAccount.accountUuid.toStorageKeyId()

    /** A single not-yet-sent transfer, [action] controlling whether it reads as broadcast-ready. */
    private fun transferState(action: MigrationNextAction?) =
        MigrationTransferState(
            id = 1L,
            isTransfer = true,
            isSent = false,
            isProved = action == MigrationNextAction.BROADCAST,
            scheduledHeight = 100L,
            anchorBoundaryHeight = null,
            ready = action != null,
            action = action,
        )

    private fun useCase(
        sdk: OrchardMigrationSdk?,
        navigationRouter: NavigationRouter,
        pendingMigrationTorFailure: Boolean = false,
        torEnabled: Boolean = true,
        pendingMigrationTorFailureStorageProvider: PendingMigrationTorFailureStorageProvider =
            mockk(relaxed = true) {
                coEvery { this@mockk.get(any()) } returns pendingMigrationTorFailure
            },
        // Default: the worker is already RUNNING in tests so the reconciliation branch is a no-op,
        // keeping existing test behaviour unchanged. Override to test reconciliation explicitly.
        getWorkerRunState: suspend (String) -> MigrationWorkerRunState = { MigrationWorkerRunState.RUNNING },
        scheduleNow: suspend (String) -> Unit = {},
        migrationLiveDriver: MigrationLiveDriver = mockk(relaxed = true),
        isResetPending: () -> Boolean = { false },
        resetPending: MutableStateFlow<Boolean> = MutableStateFlow(false),
        walletRead: (suspend () -> PersistableWallet?)? = null,
        accounts: List<WalletAccount> = if (sdk != null) listOf(testWalletAccount) else emptyList(),
        visibleAccounts: MutableStateFlow<List<WalletAccount>?> = MutableStateFlow(accounts),
        getOrchardMigrationSdk: GetOrchardMigrationSdkUseCase =
            mockk<GetOrchardMigrationSdkUseCase> {
                if (sdk != null) {
                    coEvery { fromHydratedAccounts(any()) } returns sdk
                }
            },
    ) = RecoveryFixture(
        CheckMigrationRecoveryUseCase(
            getOrchardMigrationSdk = getOrchardMigrationSdk,
            persistableWalletProvider =
                mockk<PersistableWalletProvider>(relaxed = true) {
                    coEvery { getPersistableWallet() } coAnswers {
                        if (walletRead != null) walletRead() else if (sdk != null) mockk(relaxed = true) else null
                    }
                },
            pendingMigrationTorFailureStorageProvider = pendingMigrationTorFailureStorageProvider,
            accountDataSource =
                mockk<AccountDataSource>(relaxed = true) {
                    coEvery { getAllAccounts() } returns accounts
                    every { allAccounts } returns visibleAccounts
                },
            context = mockk<Context>(relaxed = true),
            migrationTor = mockk { coEvery { this@mockk.get(any<String>()) } returns torEnabled },
            getWorkerRunState = getWorkerRunState,
            scheduleNow = scheduleNow,
            migrationLiveDriver = migrationLiveDriver,
            isResetPending = isResetPending,
            resetPending = resetPending,
        ),
        navigationRouter,
    )

    private class RecoveryFixture(
        private val recovery: CheckMigrationRecoveryUseCase,
        private val router: NavigationRouter,
    ) {
        suspend operator fun invoke() = recovery({ true }) {
            router.replaceAll(HomeArgs, MigrationProgressArgs)
            true
        }

        suspend fun repairScheduledWork() = recovery.repairScheduledWork()

        suspend fun awaitIdle() = recovery.awaitIdle()
    }

    @Test
    fun failedWalletReadKeepsForegroundRecoveryQuietAndCanRetry() = runTest {
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true)
        val migrationSdk = mockk<GetOrchardMigrationSdkUseCase>(relaxed = true)
        coEvery { migrationSdk.fromHydratedAccounts(ownerKey) } returns sdk
        var unreadable = true
        val recovery = useCase(
            sdk = sdk,
            navigationRouter = mockk(relaxed = true),
            accounts = emptyList(),
            visibleAccounts = MutableStateFlow(listOf(testWalletAccount)),
            pendingMigrationTorFailure = true,
            getOrchardMigrationSdk = migrationSdk,
            walletRead = { if (unreadable) error("Unavailable wallet record") else mockk(relaxed = true) },
        )

        recovery()
        coVerify(exactly = 0) { migrationSdk.fromHydratedAccounts(ownerKey) }
        unreadable = false
        recovery()
        coVerify(exactly = 2) { migrationSdk.fromHydratedAccounts(ownerKey) }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun resetRetiresRecoveryWaitingForAccountHydration() = runTest {
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true)
        val lookup = mockk<GetOrchardMigrationSdkUseCase>(relaxed = true)
        val accounts = MutableStateFlow<List<WalletAccount>?>(null)
        val reset = MutableStateFlow(false)
        val recovery = useCase(
            sdk = sdk, navigationRouter = mockk(relaxed = true),
            visibleAccounts = accounts, isResetPending = { reset.value }, resetPending = reset,
            getOrchardMigrationSdk = lookup,
        )

        val recovering = async { recovery.repairScheduledWork() }
        runCurrent()
        assertFalse(recovering.isCompleted)
        reset.value = true
        recovering.await()
        recovery.awaitIdle()
        reset.value = false
        accounts.value = listOf(testWalletAccount)
        runCurrent()
        coVerify(exactly = 0) { lookup.fromHydratedAccounts(any()) }
    }

    @Test
    fun pendingResetSkipsForegroundWalletAndSdkReads() = runTest {
        val migrationSdk = mockk<GetOrchardMigrationSdkUseCase>()
        val recovery = useCase(
            sdk = null,
            navigationRouter = mockk(),
            isResetPending = { true },
            walletRead = { throw AssertionError("Reset must be allowed to withdraw the wallet") },
            getOrchardMigrationSdk = migrationSdk,
        )

        recovery()
        coVerify(exactly = 0) { migrationSdk.fromHydratedAccounts(any()) }
    }

    @Test
    fun canceledForegroundRecoveryImmediatelyRevivesMissingWorkerOnResume() = runTest {
        val entered = CompletableDeferred<Unit>()
        val scheduleNow = mockk<suspend (String) -> Unit>(relaxed = true)
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { getMigrationStateUnreconciled() } returns MigrationState.InProgress(mockk(relaxed = true))
        }
        var paused = false
        val recovery = useCase(
            sdk = sdk,
            navigationRouter = mockk(relaxed = true),
            getWorkerRunState = {
                if (!paused) {
                    entered.complete(Unit)
                    awaitCancellation()
                }
                MigrationWorkerRunState.ABSENT
            },
            scheduleNow = scheduleNow,
        )
        val first = launch { recovery() }
        entered.await()
        first.cancelAndJoin()
        paused = true

        recovery()
        recovery()

        coVerify(exactly = 1) { scheduleNow(testSdkAccount.accountUuid.toStorageKeyId()) }
    }

    @Test
    fun lockedStartupRepairsAllScheduledAccountsWithoutConsumingPresentation() = runTest {
        val second = AccountFixture.new(accountUuid = UUID(0L, 2L))
        val other = mockk<WalletAccount>(relaxed = true) {
            every { sdkAccount } returns second
            every { isSpendable } returns true
        }
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { getMigrationStateUnreconciled() } returns MigrationState.InProgress(mockk(relaxed = true))
            coEvery { getMigrationTransferStates() } returns MigrationTransferStates(
                transfers = listOf(transferState(MigrationNextAction.BROADCAST)),
                tipHeight = 100L,
            )
        }
        val router = mockk<NavigationRouter>(relaxed = true)
        val scheduled = mutableListOf<String>()
        val recovery = useCase(
            sdk = sdk,
            navigationRouter = router,
            pendingMigrationTorFailure = true,
            accounts = listOf(testWalletAccount, other),
            getWorkerRunState = { MigrationWorkerRunState.ABSENT },
            scheduleNow = { scheduled += it },
        )
        val expected = listOf(testSdkAccount.accountUuid.toStorageKeyId(), second.accountUuid.toStorageKeyId())

        recovery.repairScheduledWork()
        assertEquals(expected, scheduled)
        coVerify(exactly = 0) { router.replaceAll(*anyVararg()) }
        coVerify(exactly = 0) { sdk.getMigrationTransferStates() }

        recovery()
        assertEquals(expected, scheduled)
        coVerify(exactly = 1) { router.replaceAll(HomeArgs, MigrationProgressArgs) }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun resetDrainsAnAlreadyAdmittedForegroundRead() = runTest {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var resetPending = false
        val migrationSdk = mockk<GetOrchardMigrationSdkUseCase>()
        val recovery = useCase(
            sdk = null,
            navigationRouter = mockk(),
            isResetPending = { resetPending },
            walletRead = {
                entered.complete(Unit)
                release.await()
                mockk(relaxed = true)
            },
            getOrchardMigrationSdk = migrationSdk,
        )

        launch { recovery() }
        entered.await()
        resetPending = true
        val drained = async { recovery.awaitIdle() }
        runCurrent()
        assertFalse(drained.isCompleted)

        release.complete(Unit)
        drained.await()
        coVerify(exactly = 0) { migrationSdk.fromHydratedAccounts(any()) }
    }

    // ── Task 6: auto-navigation removal — only Tor-failure fires on app-open ─────────────

    @Test
    fun hasOverdueTransfers_doesNotAutoNavigateToMigrationProgress() =
        runTest {
            // After Task 6 the overdue branch no longer auto-navigates — user reaches Progress via
            // home banner only.
            val sdk =
                mockk<OrchardMigrationSdk>(relaxed = true) {
                    coEvery { hasOverdueTransfers() } returns true
                    coEvery { getMigrationState() } returns MigrationState.InProgress(mockk(relaxed = true))
                    coEvery { getMigrationStateUnreconciled() } returns MigrationState.InProgress(mockk(relaxed = true))
                }
            val router = mockk<NavigationRouter>(relaxed = true)

            useCase(sdk = sdk, navigationRouter = router, pendingMigrationTorFailure = false).invoke()

            coVerify(exactly = 0) { router.replaceAll(HomeArgs, MigrationProgressArgs) }
        }

    @Test
    fun pendingTorFailureOffersProgressWhenTheTrackedTransferIsReady() =
        runTest {
            // The Tor-failure branch is the ONE auto-navigation kept after Task 6 — but only when
            // the engine's next due transfer is actually broadcast-ready right now (see the
            // staleness tests below for why this is re-checked rather than trusted blindly).
            val sdk =
                mockk<OrchardMigrationSdk>(relaxed = true) {
                    coEvery { hasOverdueTransfers() } returns true
                    coEvery { getMigrationState() } returns MigrationState.InProgress(mockk(relaxed = true))
                    coEvery { getMigrationStateUnreconciled() } returns MigrationState.InProgress(mockk(relaxed = true))
                    coEvery { getMigrationTransferStates() } returns
                        MigrationTransferStates(
                            transfers = listOf(transferState(MigrationNextAction.BROADCAST)),
                            tipHeight = 100L,
                        )
                }
            val router = mockk<NavigationRouter>(relaxed = true)

            useCase(sdk = sdk, navigationRouter = router, pendingMigrationTorFailure = true).invoke()

            coVerify(exactly = 1) { router.replaceAll(HomeArgs, MigrationProgressArgs) }
        }

    @Test
    fun legacyTorFailureDoesNotPromptWhenMigrationNoLongerUsesTor() = runTest {
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { getMigrationTransferStates() } returns MigrationTransferStates(
                transfers = listOf(transferState(MigrationNextAction.BROADCAST)),
                tipHeight = 100L,
            )
        }
        val router = mockk<NavigationRouter>(relaxed = true)

        useCase(sdk, router, pendingMigrationTorFailure = true, torEnabled = false).invoke()

        coVerify(exactly = 0) { router.replaceAll(HomeArgs, MigrationProgressArgs) }
        coVerify(exactly = 0) { sdk.getMigrationTransferStates() }
    }

    @Test
    fun pendingTorFailureDoesNotAutoNavigateToAnyOtherScreen() =
        runTest {
            val sdk =
                mockk<OrchardMigrationSdk>(relaxed = true) {
                    coEvery { hasOverdueTransfers() } returns true
                    coEvery { getMigrationState() } returns MigrationState.InProgress(mockk(relaxed = true))
                    coEvery { getMigrationStateUnreconciled() } returns MigrationState.InProgress(mockk(relaxed = true))
                    coEvery { getMigrationTransferStates() } returns
                        MigrationTransferStates(
                            transfers = listOf(transferState(MigrationNextAction.BROADCAST)),
                            tipHeight = 100L,
                        )
                }
            val router = mockk<NavigationRouter>(relaxed = true)

            useCase(sdk = sdk, navigationRouter = router, pendingMigrationTorFailure = true).invoke()

            coVerify(exactly = 0) { router.replaceAll(HomeArgs, MigrationTransferInvalidArgs) }
            coVerify(exactly = 0) { router.replaceAll(HomeArgs, MigrationSendingArgs) }
            coVerify(exactly = 0) { router.replaceAll(HomeArgs, MigrationCompleteArgs()) }
        }

    @Test
    fun pendingTorFailureIsStale_whenNextTransferStillNeedsProof_clearsFlagInsteadOfNavigating() =
        runTest {
            // Regression: the flag only records THAT a background attempt once failed on Tor, not
            // what the engine's next due transfer needs NOW. Observed live: the flag survived from
            // an old Tor failure while the actual next-due transfer was stuck needing PROVE for an
            // unrelated reason (a stale anchor checkpoint) — navigating to Sending here just hits a
            // guaranteed AwaitingProof and shows a "Couldn't Send" sheet on every app open.
            val storageProvider =
                mockk<PendingMigrationTorFailureStorageProvider>(relaxed = true) {
                    coEvery { this@mockk.get(ownerKey) } returns true
                }
            val sdk =
                mockk<OrchardMigrationSdk>(relaxed = true) {
                    coEvery { hasOverdueTransfers() } returns true
                    coEvery { getMigrationState() } returns MigrationState.InProgress(mockk(relaxed = true))
                    coEvery { getMigrationStateUnreconciled() } returns MigrationState.InProgress(mockk(relaxed = true))
                    coEvery { getMigrationTransferStates() } returns
                        MigrationTransferStates(
                            transfers = listOf(transferState(MigrationNextAction.PROVE)),
                            tipHeight = 100L,
                        )
                }
            val router = mockk<NavigationRouter>(relaxed = true)

            useCase(
                sdk = sdk,
                navigationRouter = router,
                pendingMigrationTorFailureStorageProvider = storageProvider,
            ).invoke()

            coVerify(exactly = 0) { router.replaceAll(*anyVararg()) }
            coVerify(exactly = 1) { storageProvider.store(ownerKey, false) }
        }

    @Test
    fun pendingTorFailureIsStale_whenNothingIsDue_clearsFlagInsteadOfNavigating() =
        runTest {
            val storageProvider =
                mockk<PendingMigrationTorFailureStorageProvider>(relaxed = true) {
                    coEvery { this@mockk.get(ownerKey) } returns true
                }
            val sdk =
                mockk<OrchardMigrationSdk>(relaxed = true) {
                    coEvery { hasOverdueTransfers() } returns true
                    coEvery { getMigrationState() } returns MigrationState.InProgress(mockk(relaxed = true))
                    coEvery { getMigrationStateUnreconciled() } returns MigrationState.InProgress(mockk(relaxed = true))
                    coEvery { getMigrationTransferStates() } returns
                        MigrationTransferStates(transfers = emptyList(), tipHeight = 100L)
                }
            val router = mockk<NavigationRouter>(relaxed = true)

            useCase(
                sdk = sdk,
                navigationRouter = router,
                pendingMigrationTorFailureStorageProvider = storageProvider,
            ).invoke()

            coVerify(exactly = 0) { router.replaceAll(*anyVararg()) }
            coVerify(exactly = 1) { storageProvider.store(ownerKey, false) }
        }

    @Test
    fun switchingAccountsDuringTheSdkReadKeepsBothRecoveryFlags() = runTest {
        val secondAccount = AccountFixture.new(accountUuid = UUID(0L, 2L))
        val secondWallet = mockk<WalletAccount> {
            every { sdkAccount } returns secondAccount
            every { isSpendable } returns true
            every { isSelected } returns true
        }
        val visibleAccounts = MutableStateFlow<List<WalletAccount>?>(listOf(testWalletAccount))
        val entered = CompletableDeferred<Unit>()
        val read = CompletableDeferred<Unit>()
        val first = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { getMigrationTransferStates() } coAnswers {
                entered.complete(Unit)
                read.await()
                MigrationTransferStates(transfers = emptyList(), tipHeight = 100L)
            }
        }
        val secondKey = secondAccount.accountUuid.toStorageKeyId()
        val second = mockk<OrchardMigrationSdk> {
            coEvery { getMigrationTransferStates() } returns MigrationTransferStates(
                transfers = listOf(transferState(MigrationNextAction.BROADCAST)),
                tipHeight = 100L,
            )
        }
        val migrationSdk = mockk<GetOrchardMigrationSdkUseCase> {
            coEvery { fromHydratedAccounts(ownerKey) } returns first
            coEvery { fromHydratedAccounts(secondKey) } returns second
        }
        val flags = mockk<PendingMigrationTorFailureStorageProvider>(relaxed = true) {
            coEvery { this@mockk.get(ownerKey) } returns true
            coEvery { this@mockk.get(secondKey) } returns true
        }
        val router = mockk<NavigationRouter>(relaxed = true)
        val recovery = useCase(
            sdk = first,
            navigationRouter = router,
            visibleAccounts = visibleAccounts,
            accounts = emptyList(),
            pendingMigrationTorFailureStorageProvider = flags,
            getOrchardMigrationSdk = migrationSdk,
        )
        val formerAccount = launch { recovery() }
        entered.await()
        visibleAccounts.value = listOf(secondWallet)
        read.complete(Unit)
        formerAccount.join()

        coVerify(exactly = 0) { flags.get(secondKey) }
        coVerify(exactly = 0) { flags.store(any<String>(), any()) }
        coVerify(exactly = 0) { router.replaceAll(*anyVararg()) }
        recovery()
        coVerify(exactly = 1) { flags.get(secondKey) }
        coVerify(exactly = 1) { router.replaceAll(HomeArgs, MigrationProgressArgs) }
    }

    @Test
    fun unavailableTransferStateKeepsThePendingFlag() = runTest {
        val flags = mockk<PendingMigrationTorFailureStorageProvider>(relaxed = true) {
            coEvery { this@mockk.get(ownerKey) } returns true
        }
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true) {
            coEvery { getMigrationTransferStates() } returns null
        }
        val router = mockk<NavigationRouter>(relaxed = true)

        useCase(sdk, router, pendingMigrationTorFailureStorageProvider = flags).invoke()

        coVerify(exactly = 0) { flags.store(any<String>(), any()) }
        coVerify(exactly = 0) { router.replaceAll(*anyVararg()) }
    }

    @Test
    fun requiresAttention_doesNotAutoNavigate() =
        runTest {
            // After Task 6, RequiresAttention no longer auto-navigates to MigrationTransferInvalidArgs.
            val sdk =
                mockk<OrchardMigrationSdk>(relaxed = true) {
                    coEvery { getMigrationState() } returns
                        MigrationState.RequiresAttention(AttentionReason.TransferExpired)
                    coEvery { getMigrationStateUnreconciled() } returns
                        MigrationState.RequiresAttention(AttentionReason.TransferExpired)
                }
            val router = mockk<NavigationRouter>(relaxed = true)

            useCase(sdk = sdk, navigationRouter = router, pendingMigrationTorFailure = false).invoke()

            coVerify(exactly = 0) { router.replaceAll(HomeArgs, MigrationTransferInvalidArgs) }
            coVerify(exactly = 0) { router.replaceAll(*anyVararg()) }
        }

    @Test
    fun complete_doesNotAutoNavigateToCelebration() =
        runTest {
            // After Task 6, MigrationState.Complete no longer auto-routes to MigrationCompleteArgs.
            val sdk =
                mockk<OrchardMigrationSdk>(relaxed = true) {
                    coEvery { hasInvalidTransfers() } returns false
                    coEvery { hasOverdueTransfers() } returns false
                    coEvery { getMigrationState() } returns MigrationState.Complete
                    coEvery { getMigrationStateUnreconciled() } returns MigrationState.Complete
                }
            val router = mockk<NavigationRouter>(relaxed = true)

            useCase(
                sdk = sdk,
                navigationRouter = router,
                pendingMigrationTorFailure = false,
            ).invoke()

            coVerify(exactly = 0) { router.replaceAll(HomeArgs, MigrationCompleteArgs()) }
            coVerify(exactly = 0) { router.replaceAll(*anyVararg()) }
        }

    // ── NotStarted (nothing persisted app-side anymore) ──────────────────────────────────

    @Test
    fun notStartedLeavesEverythingAloneAndDoesNotNavigate() =
        runTest {
            // Nothing plan-shaped is persisted app-side anymore — a commit that never happened
            // simply leaves the engine NotStarted and there is nothing to reconcile or clear.
            val sdk =
                mockk<OrchardMigrationSdk>(relaxed = true) {
                    coEvery { hasInvalidTransfers() } returns false
                    coEvery { hasOverdueTransfers() } returns false
                    coEvery { getMigrationState() } returns MigrationState.NotStarted
                    coEvery { getMigrationStateUnreconciled() } returns MigrationState.NotStarted
                }
            val router = mockk<NavigationRouter>(relaxed = true)

            useCase(sdk = sdk, navigationRouter = router).invoke()

            coVerify(exactly = 0) { router.replaceAll(*anyVararg()) }
        }

    @Test
    fun noWalletAvailableDoesNothing() =
        runTest {
            val router = mockk<NavigationRouter>(relaxed = true)

            useCase(sdk = null, navigationRouter = router).invoke()

            coVerify(exactly = 0) { router.replaceAll(*anyVararg()) }
        }

    // ── Worker reconciliation + app-open acceleration ─────────────────────────────────────

    @Test
    fun workerReconciliation_planExistsAndWorkerRunning_doesNotSchedule() =
        runTest {
            var asked = false
            var scheduled = false
            val sdk =
                mockk<OrchardMigrationSdk>(relaxed = true) {
                    coEvery { getMigrationState() } returns MigrationState.InProgress(mockk(relaxed = true))
                    coEvery { getMigrationStateUnreconciled() } returns MigrationState.InProgress(mockk(relaxed = true))
                    coEvery { hasOverdueTransfers() } returns false
                }

            useCase(
                sdk = sdk,
                navigationRouter = mockk(relaxed = true),
                getWorkerRunState = {
                    asked = true
                    MigrationWorkerRunState.RUNNING
                },
                scheduleNow = { scheduled = true },
            ).invoke()

            // The check ran and, because the worker is already executing, nothing was scheduled —
            // a RUNNING worker is already doing the work this trigger wants.
            kotlin.test.assertTrue(asked)
            kotlin.test.assertFalse(scheduled)
        }

    @Test
    fun workerReconciliation_planExistsAndWorkerScheduledForLater_doesNotAccelerateViaScheduleNow() =
        runTest {
            // SCHEDULED no longer triggers scheduleNow directly — the live driver (started
            // unconditionally whenever engineInProgress) is the fast path now.
            var scheduled = false
            val sdk =
                mockk<OrchardMigrationSdk>(relaxed = true) {
                    coEvery { getMigrationState() } returns MigrationState.InProgress(mockk(relaxed = true))
                    coEvery { getMigrationStateUnreconciled() } returns MigrationState.InProgress(mockk(relaxed = true))
                    coEvery { hasOverdueTransfers() } returns false
                }

            useCase(
                sdk = sdk,
                navigationRouter = mockk(relaxed = true),
                getWorkerRunState = { MigrationWorkerRunState.SCHEDULED },
                scheduleNow = { scheduled = true },
            ).invoke()

            kotlin.test.assertFalse(
                scheduled,
                "SCHEDULED must not call scheduleNow anymore — the live driver covers acceleration",
            )
        }

    @Test
    fun workerReconciliation_planExists_alwaysStartsTheLiveDriver() =
        runTest {
            var startedAccountKeyId: String? = null
            val sdk =
                mockk<OrchardMigrationSdk>(relaxed = true) {
                    coEvery { getMigrationState() } returns MigrationState.InProgress(mockk(relaxed = true))
                    coEvery { getMigrationStateUnreconciled() } returns MigrationState.InProgress(mockk(relaxed = true))
                    coEvery { hasOverdueTransfers() } returns false
                }
            val liveDriver =
                mockk<MigrationLiveDriver> {
                    every { startIfNotRunning(any()) } answers { startedAccountKeyId = firstArg() }
                }

            useCase(
                sdk = sdk,
                navigationRouter = mockk(relaxed = true),
                getWorkerRunState = { MigrationWorkerRunState.RUNNING },
                migrationLiveDriver = liveDriver,
            ).invoke()

            kotlin.test.assertTrue(
                startedAccountKeyId != null,
                "an in-progress migration must always start (or no-op) the live driver",
            )
        }

    @Test
    fun workerReconciliation_planExistsAndWorkerAbsent_schedulesNow() =
        runTest {
            var scheduled = false
            val sdk =
                mockk<OrchardMigrationSdk>(relaxed = true) {
                    coEvery { getMigrationState() } returns MigrationState.InProgress(mockk(relaxed = true))
                    coEvery { getMigrationStateUnreconciled() } returns MigrationState.InProgress(mockk(relaxed = true))
                    coEvery { hasOverdueTransfers() } returns false
                }

            useCase(
                sdk = sdk,
                navigationRouter = mockk(relaxed = true),
                getWorkerRunState = { MigrationWorkerRunState.ABSENT },
                scheduleNow = { scheduled = true },
            ).invoke()

            // Revival: an absent worker chain (killed process, cleared WorkManager state) is
            // rescheduled immediately.
            kotlin.test.assertTrue(scheduled)
        }

    @Test
    fun viewOnlyAccountsAreNeverReconciled() =
        runTest {
            val viewOnlySdkAccount =
                AccountFixture.new(accountUuid = UUID.fromString("00000000-0000-0000-0000-000000000002"))
            val viewOnly =
                mockk<ViewOnlyAccount>(relaxed = true) {
                    every { sdkAccount } returns viewOnlySdkAccount
                    every { isSpendable } returns false
                }
            val sdk =
                mockk<OrchardMigrationSdk>(relaxed = true) {
                    coEvery { getMigrationState() } returns MigrationState.NotStarted
                    coEvery { getMigrationStateUnreconciled() } returns MigrationState.InProgress(mockk(relaxed = true))
                    coEvery { hasOverdueTransfers() } returns false
                }
            val getOrchardMigrationSdk =
                mockk<GetOrchardMigrationSdkUseCase> {
                    coEvery { fromHydratedAccounts(any()) } returns sdk
                }
            val startedAccountKeyIds = mutableListOf<String>()
            val scheduledAccountKeyIds = mutableListOf<String>()
            val liveDriver =
                mockk<MigrationLiveDriver> {
                    every { startIfNotRunning(any()) } answers { startedAccountKeyIds += firstArg<String>() }
                }

            useCase(
                sdk = sdk,
                navigationRouter = mockk(relaxed = true),
                getWorkerRunState = { MigrationWorkerRunState.ABSENT },
                scheduleNow = { scheduledAccountKeyIds += it },
                migrationLiveDriver = liveDriver,
                accounts = listOf(testWalletAccount, viewOnly),
                getOrchardMigrationSdk = getOrchardMigrationSdk,
            ).invoke()

            val spendableKeyId = testSdkAccount.accountUuid.toStorageKeyId()
            val viewOnlyKeyId = viewOnlySdkAccount.accountUuid.toStorageKeyId()
            coVerify(exactly = 0) { getOrchardMigrationSdk.fromHydratedAccounts(viewOnlyKeyId) }
            kotlin.test.assertEquals(listOf(spendableKeyId), startedAccountKeyIds)
            kotlin.test.assertEquals(listOf(spendableKeyId), scheduledAccountKeyIds)
        }
}
