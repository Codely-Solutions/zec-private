package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.AttentionReason
import cash.z.ecc.android.sdk.MigrationNextAction
import cash.z.ecc.android.sdk.MigrationState
import cash.z.ecc.android.sdk.MigrationTransferStates
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import cash.z.ecc.android.sdk.fixture.AccountFixture
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.provider.PendingMigrationTorFailureStorageProvider
import co.electriccoin.zcash.ui.screen.migration.complete.MigrationCompleteArgs
import co.electriccoin.zcash.ui.screen.migration.invalid.MigrationTransferInvalidArgs
import co.electriccoin.zcash.ui.screen.migration.progress.MigrationProgressArgs
import co.electriccoin.zcash.ui.screen.migration.sending.MigrationSendingArgs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.util.UUID
import kotlin.test.Test
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest

internal class CheckMigrationRecoveryUseCaseTest : MigrationRecoveryFixture() {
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

            coVerify(exactly = 0) { router.replaceAll(MigrationProgressArgs) }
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

            coVerify(exactly = 1) { router.replaceAll(MigrationProgressArgs) }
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

        coVerify(exactly = 0) { router.replaceAll(MigrationProgressArgs) }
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

            coVerify(exactly = 0) { router.replaceAll(MigrationTransferInvalidArgs) }
            coVerify(exactly = 0) { router.replaceAll(MigrationSendingArgs) }
            coVerify(exactly = 0) { router.replaceAll(MigrationCompleteArgs()) }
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
            coEvery { forRegisteredOwner(ownerKey) } returns first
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
        coVerify(exactly = 1) { router.replaceAll(MigrationProgressArgs) }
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

            coVerify(exactly = 0) { router.replaceAll(MigrationTransferInvalidArgs) }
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

            coVerify(exactly = 0) { router.replaceAll(MigrationCompleteArgs()) }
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
}
