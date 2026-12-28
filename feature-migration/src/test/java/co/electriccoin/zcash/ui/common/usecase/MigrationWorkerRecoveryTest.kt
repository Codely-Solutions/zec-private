package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.MigrationNextAction
import cash.z.ecc.android.sdk.MigrationState
import cash.z.ecc.android.sdk.MigrationTransferStates
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import cash.z.ecc.android.sdk.fixture.AccountFixture
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.AccountMembership
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccount
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.screen.migration.progress.MigrationProgressArgs
import co.electriccoin.zcash.work.MigrationLiveDriver
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

internal class MigrationWorkerRecoveryTest : MigrationRecoveryFixture() {
    @Test
    fun failedWalletReadKeepsForegroundRecoveryQuietAndCanRetry() = runTest {
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true)
        val migrationSdk = mockk<GetOrchardMigrationSdkUseCase>(relaxed = true)
        coEvery { migrationSdk.forRegisteredOwner(ownerKey) } returns sdk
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
        coVerify(exactly = 1) { migrationSdk.forRegisteredOwner(ownerKey) }
        coVerify(exactly = 1) { migrationSdk.fromHydratedAccounts(ownerKey) }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun workerRepairWaitsForTheFullRosterBeforeThrottling() = runTest {
        val lookup = mockk<GetOrchardMigrationSdkUseCase>(relaxed = true)
        val members = MutableStateFlow<AccountMembership?>(null)
        coEvery { lookup.forRegisteredOwner(ownerKey) } returns null
        val recovery = useCase(
            sdk = mockk(relaxed = true),
            navigationRouter = mockk(relaxed = true),
            getOrchardMigrationSdk = lookup,
            visibleAccounts = MutableStateFlow(listOf(mockk(relaxed = true))),
            members = members,
        )
        val repair = async { recovery.repairScheduledWork() }
        runCurrent()
        assertFalse(repair.isCompleted)
        members.value = roster(listOf(testWalletAccount))
        repair.await()
        recovery.repairScheduledWork()
        coVerify(exactly = 2) { lookup.forRegisteredOwner(ownerKey) }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun resetRetiresRecoveryWaitingForMembership() = runTest {
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true)
        val lookup = mockk<GetOrchardMigrationSdkUseCase>(relaxed = true)
        val members = MutableStateFlow<AccountMembership?>(null)
        val reset = MutableStateFlow(false)
        val recovery = useCase(
            sdk = sdk, navigationRouter = mockk(relaxed = true),
            members = members, isResetPending = { reset.value }, resetPending = reset,
            getOrchardMigrationSdk = lookup,
        )

        val recovering = async { recovery.repairScheduledWork() }
        runCurrent()
        assertFalse(recovering.isCompleted)
        reset.value = true
        recovering.await()
        recovery.awaitIdle()
        reset.value = false
        members.value = roster(listOf(testWalletAccount))
        runCurrent()
        coVerify(exactly = 0) { lookup.forRegisteredOwner(any()) }
    }

    @Test
    fun removalDuringWorkerLookupCannotReviveThePreviousAccount() = runTest {
        val members = MutableStateFlow<AccountMembership?>(roster(listOf(testWalletAccount)))
        val sdk = mockk<OrchardMigrationSdk> {
            coEvery { getMigrationStateUnreconciled() } returns MigrationState.InProgress(mockk(relaxed = true))
        }
        val scheduled = mutableListOf<String>()
        val recovery = useCase(
            sdk = sdk,
            navigationRouter = mockk(),
            members = members,
            getWorkerRunState = {
                members.value = roster(emptyList())
                MigrationWorkerRunState.ABSENT
            },
            scheduleNow = { scheduled += it },
        )
        recovery.repairScheduledWork()
        coVerify(exactly = 1) { sdk.getMigrationStateUnreconciled() }
        assertEquals(emptyList(), scheduled)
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
    fun failedAccountDoesNotBlockAnotherReminderOrThrottleRetry() = runTest {
        val second = AccountFixture.new(accountUuid = UUID(0L, 2L))
        val other = mockk<WalletAccount> {
            every { sdkAccount } returns second
            every { isSpendable } returns true
        }
        val sdk = mockk<OrchardMigrationSdk> {
            coEvery { getMigrationStateUnreconciled() } returns MigrationState.InProgress(mockk(relaxed = true))
        }
        val lookup = mockk<GetOrchardMigrationSdkUseCase> {
            coEvery { forRegisteredOwner(ownerKey) } throws java.io.IOException()
            coEvery { forRegisteredOwner(second.accountUuid.toStorageKeyId()) } returns sdk
        }
        val scheduled = mutableListOf<String>()
        val recovery = useCase(
            sdk = sdk,
            navigationRouter = mockk(),
            accounts = listOf(testWalletAccount, other),
            getOrchardMigrationSdk = lookup,
            getWorkerRunState = {
                if (it in scheduled) MigrationWorkerRunState.SCHEDULED else MigrationWorkerRunState.ABSENT
            },
            scheduleNow = { scheduled += it },
        )
        recovery.repairScheduledWork()
        assertEquals(listOf(second.accountUuid.toStorageKeyId()), scheduled)

        coEvery { lookup.forRegisteredOwner(ownerKey) } returns sdk
        recovery.repairScheduledWork()
        assertEquals(listOf(second.accountUuid.toStorageKeyId(), ownerKey), scheduled)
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
            visibleAccounts = MutableStateFlow(listOf(testWalletAccount)),
            members = MutableStateFlow(roster(listOf(testWalletAccount, other))),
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
        coVerify(exactly = 1) { router.replaceAll(MigrationProgressArgs) }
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
    fun liveDriverCoversAllWorkerStatesAndOnlyMissingWorkIsScheduled() = runTest {
        val sdk = mockk<OrchardMigrationSdk> {
            coEvery { getMigrationStateUnreconciled() } returns MigrationState.InProgress(mockk(relaxed = true))
        }
        for (state in MigrationWorkerRunState.entries) {
            val queried = mutableListOf<String>()
            val started = mutableListOf<String>()
            val scheduled = mutableListOf<String>()
            val driver = mockk<MigrationLiveDriver> {
                every { startIfNotRunning(any()) } answers { started += firstArg<String>() }
            }
            useCase(
                sdk = sdk,
                navigationRouter = mockk(),
                getWorkerRunState = { key -> state.also { queried += key } },
                scheduleNow = { scheduled += it },
                migrationLiveDriver = driver,
            ).invoke()

            assertEquals(listOf(ownerKey), queried, state.name)
            assertEquals(listOf(ownerKey), started, state.name)
            val expected = if (state == MigrationWorkerRunState.ABSENT) listOf(ownerKey) else emptyList()
            assertEquals(expected, scheduled, state.name)
        }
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
                    coEvery { forRegisteredOwner(any()) } returns sdk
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
            coVerify(exactly = 0) { getOrchardMigrationSdk.forRegisteredOwner(viewOnlyKeyId) }
            kotlin.test.assertEquals(listOf(spendableKeyId), startedAccountKeyIds)
            kotlin.test.assertEquals(listOf(spendableKeyId), scheduledAccountKeyIds)
        }
}
