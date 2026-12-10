package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.MigrationNextAction
import cash.z.ecc.android.sdk.MigrationTransferState
import cash.z.ecc.android.sdk.MigrationTransferStates
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import co.electriccoin.zcash.ui.common.provider.IsMigrationTorEnabledStorageProvider
import co.electriccoin.zcash.ui.common.provider.PendingMigrationTorFailureStorageProvider
import co.electriccoin.zcash.work.MigrationScheduler
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration

class RetryMigrationTorUseCaseTest {
    private val owner = MigrationWriteOwner("account-a", 7, 4)
    private val sdk = mockk<OrchardMigrationSdk>()
    private val writes = mockk<MigrationWalletWrites>()
    private val pending = mockk<PendingMigrationTorFailureStorageProvider>()
    private val tor = mockk<IsMigrationTorEnabledStorageProvider>()
    private val scheduler = mockk<MigrationScheduler>(relaxed = true)
    private val retry = RetryMigrationTorUseCase(writes, pending, tor, scheduler)

    private val preparation = MigrationTransferState(
        id = 7,
        isTransfer = false,
        isSent = false,
        isProved = true,
        scheduledHeight = 128,
        anchorBoundaryHeight = null,
        ready = true,
        action = MigrationNextAction.BROADCAST,
        prepLayer = 1,
        prepIndex = 2,
    )

    init {
        every { writes.currentAccount(owner) } returns mockk()
        coEvery { writes.mutate<MigrationTransferState, Boolean>(owner, any(), any()) } coAnswers {
            secondArg<suspend (OrchardMigrationSdk) -> MigrationTransferState?>()(sdk)?.let {
                thirdArg<suspend (OrchardMigrationSdk, MigrationTransferState) -> Boolean>()(sdk, it)
            }
        }
        coEvery { pending.get(owner.accountKey) } returns true
        coEvery { sdk.getMigrationTransferStates() } returns MigrationTransferStates(
            transfers = listOf(preparation),
            tipHeight = 128L,
        )
    }

    @Test
    fun retriesTheDisplayedPreparationWithoutChangingTheRoute() = runTest {
        coEvery { tor.get(owner.accountKey) } returns true

        assertTrue(retry.invoke(owner, preparation) { true })

        coVerify(exactly = 1) { scheduler.scheduleAndAwait(owner.accountKey, Duration.ZERO) }
        coVerify(exactly = 0) { pending.store(any(), any()) }
        coVerify(exactly = 0) { tor.store(any()) }
        coVerify(exactly = 0) { sdk.nextStep() }
    }

    @Test
    fun replacedPlanAndExpiredApprovalLeaveTheWorkerUntouched() = runTest {
        val earlier = preparation.copy(scheduledHeight = 127)
        assertFalse(retry.invoke(owner, earlier) { true })
        assertFalse(retry.invoke(owner, preparation) { false })

        coVerify(exactly = 0) { scheduler.scheduleAndAwait(any(), any()) }
    }

    @Test
    fun changedTorModeDoesNotScheduleABroadcast() = runTest {
        coEvery { tor.get(owner.accountKey) } returns false

        assertFalse(retry.invoke(owner, preparation) { true })

        coVerify(exactly = 0) { scheduler.scheduleAndAwait(any(), any()) }
    }
}
