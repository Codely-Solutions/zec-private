package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.MigrationState
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import co.electriccoin.zcash.ui.common.provider.LastNetworkActivityStorageProvider
import co.electriccoin.zcash.ui.common.provider.MigrationNotifier
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.work.MigrationDriveOnce
import co.electriccoin.zcash.work.MigrationScheduler
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertFalse

class OnMigrationSyncCompletedUseCaseTest {
    private fun useCase(
        sdk: OrchardMigrationSdk,
        lastNetworkActivity: LastNetworkActivityStorageProvider = mockk(relaxed = true),
        migrationNotifier: MigrationNotifier = mockk(relaxed = true),
        migrationScheduler: MigrationScheduler = mockk(relaxed = true),
        wallet: WalletWriteAccess = WalletWriteAccess(),
        resetPending: () -> Boolean = { false },
    ) = OnMigrationSyncCompletedUseCase(
        getOrchardMigrationSdk =
            mockk<GetOrchardMigrationSdkUseCase> {
                coEvery { fromHydratedAccounts(any()) } returns sdk
            },
        lastNetworkActivity = lastNetworkActivity,
        migrationNotifier = migrationNotifier,
        migrationScheduler = migrationScheduler,
        context = mockk(relaxed = true),
        walletWriteAccess = wallet,
        drive = mockk {
            every { isResetPending() } answers { resetPending() }
            coEvery { withIdleDrive<Any?>(any()) } coAnswers { firstArg<suspend () -> Any?>().invoke() }
        },
    )

    @Test
    fun oneDriveAdmissionCoversAllAccountsAndFailedWritesDoNotBlockLocalRecovery() = runTest {
        var held = false
        var admissions = 0
        val drive = mockk<MigrationDriveOnce> {
            every { isResetPending() } returns false
            coEvery { withIdleDrive<Any?>(any()) } coAnswers {
                held = true
                admissions++
                try {
                    firstArg<suspend () -> Any?>().invoke()
                } finally {
                    held = false
                }
            }
        }
        val activity = mockk<LastNetworkActivityStorageProvider>(relaxUnitFun = true)
        coEvery { activity.stampNow() } throws java.io.IOException()
        val sdk = mockk<OrchardMigrationSdk> {
            coEvery { getMigrationStateUnreconciled() } returns MigrationState.InProgress(mockk(relaxed = true))
            coEvery { finalizeReadyTransfers() } returns 0
            coEvery { reconcileInvalidations() } returns true
        }
        val lookup = mockk<GetOrchardMigrationSdkUseCase> {
            coEvery { fromHydratedAccounts("unavailable") } throws java.io.IOException()
            coEvery { fromHydratedAccounts("owner") } coAnswers {
                kotlin.test.assertTrue(held)
                sdk
            }
        }
        val scheduler = mockk<MigrationScheduler>(relaxed = true)
        val hook = OnMigrationSyncCompletedUseCase(
            lookup, activity, mockk(relaxed = true), scheduler, mockk(), drive, WalletWriteAccess(),
        )
        hook(listOf("unavailable", "owner"))
        kotlin.test.assertEquals(1, admissions)
        assertFalse(held)
        coVerify(exactly = 1) { activity.stampNow() }
        verify(exactly = 1) { scheduler.cancel("owner") }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun resetDrainsTheFirstNativeReadAndRetiresTheRestOfTheHook() = runTest {
        val entered = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val sdk = mockk<OrchardMigrationSdk> {
            coEvery { getMigrationStateUnreconciled() } coAnswers {
                entered.complete(Unit)
                finish.await()
                MigrationState.InProgress(mockk(relaxed = true))
            }
        }
        val wallet = WalletWriteAccess()
        var pending = false
        val hook = useCase(sdk, wallet = wallet, resetPending = { pending })
        val reconciling = launch { hook(listOf("synthetic-owner")) }
        entered.await()
        pending = true
        val resetting = launch { wallet.beginReset() }
        runCurrent()
        assertFalse(resetting.isCompleted)
        finish.complete(Unit)
        reconciling.join()
        resetting.join()
        coVerify(exactly = 0) { sdk.finalizeReadyTransfers() }
        coVerify(exactly = 0) { sdk.reconcileInvalidations() }
    }

    @Test
    fun unknownPlansPreserveTheGapButKnownIdlePlansNeedNoDiskWrite() = runTest {
        val activity = mockk<LastNetworkActivityStorageProvider>(relaxUnitFun = true)
        val sdk = mockk<OrchardMigrationSdk>()
        coEvery { sdk.getMigrationStateUnreconciled() } returns MigrationState.Complete
        val hook = useCase(sdk, lastNetworkActivity = activity)
        hook(listOf("idle"))
        coVerify(exactly = 0) { activity.stampNow() }
        hook(emptyList())
        coEvery { sdk.getMigrationStateUnreconciled() } throws java.io.IOException()
        hook(listOf("first", "second"))
        hook(emptyList()) { false }
        verify(exactly = 3) { activity.rememberSync() }
        coVerify(exactly = 2) { activity.stampNow() }
        coVerify(exactly = 0) { sdk.finalizeReadyTransfers() }
    }

    @Test
    fun syncStampsBeforeFinalizingAndReconciling() =
        runTest {
            val sdk =
                mockk<OrchardMigrationSdk>(relaxed = true) {
                    coEvery { getMigrationStateUnreconciled() } returnsMany listOf(
                        MigrationState.InProgress(mockk(relaxed = true)), MigrationState.Complete,
                    )
                    coEvery { finalizeReadyTransfers() } returns 0
                    coEvery { reconcileInvalidations() } returns false
                }
            val lastNetworkActivity = mockk<LastNetworkActivityStorageProvider>(relaxed = true)
            val migrationNotifier = mockk<MigrationNotifier>(relaxed = true)
            val migrationScheduler = mockk<MigrationScheduler>(relaxed = true)

            useCase(
                sdk = sdk,
                lastNetworkActivity = lastNetworkActivity,
                migrationNotifier = migrationNotifier,
                migrationScheduler = migrationScheduler,
            ).invoke(listOf("account-key-1"))

            coVerifyOrder {
                lastNetworkActivity.stampNow()
                sdk.finalizeReadyTransfers()
                sdk.reconcileInvalidations()
            }
            coVerify(exactly = 0) { migrationNotifier.notifyMigrationPlanInvalid(any()) }
            verify(exactly = 0) { migrationScheduler.cancel(any()) }
        }

    @Test
    fun invalidationPathNotifiesCancelsBothLanesAndStillStamps() =
        runTest {
            val sdk =
                mockk<OrchardMigrationSdk>(relaxed = true) {
                    coEvery { getMigrationStateUnreconciled() } returns MigrationState.InProgress(mockk(relaxed = true))
                    coEvery { finalizeReadyTransfers() } returns 0
                    coEvery { reconcileInvalidations() } returns true
                }
            val lastNetworkActivity = mockk<LastNetworkActivityStorageProvider>(relaxed = true)
            val migrationNotifier = mockk<MigrationNotifier>(relaxed = true)
            val migrationScheduler = mockk<MigrationScheduler>(relaxed = true)

            useCase(
                sdk = sdk,
                lastNetworkActivity = lastNetworkActivity,
                migrationNotifier = migrationNotifier,
                migrationScheduler = migrationScheduler,
            ).invoke(listOf("account-key-2"))

            coVerify(exactly = 1) { migrationNotifier.notifyMigrationPlanInvalid("account-key-2") }
            verify(exactly = 1) { migrationScheduler.cancel("account-key-2") }
            coVerify(exactly = 1) { lastNetworkActivity.stampNow() }
        }
}
