package co.electriccoin.zcash.ui.screen.migration.progress

import cash.z.ecc.android.sdk.MigrationNextAction
import cash.z.ecc.android.sdk.MigrationTransferState
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.MutableLce
import co.electriccoin.zcash.ui.common.provider.IsMigrationTorEnabledStorageProvider
import co.electriccoin.zcash.ui.common.provider.PendingMigrationTorFailureStorageProvider
import co.electriccoin.zcash.ui.common.usecase.MigrationWalletWrites
import co.electriccoin.zcash.ui.common.usecase.MigrationWriteOwner
import co.electriccoin.zcash.ui.common.usecase.RetryMigrationTorUseCase
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class MigrationTorRecoveryTest {
    @Test
    fun retryBelongsToTheDisplayedVisitAndAccount() = runTest {
        val pending = mockk<PendingMigrationTorFailureStorageProvider> { every { observe() } returns flowOf(true) }
        val tor = mockk<IsMigrationTorEnabledStorageProvider> { every { observe() } returns flowOf(true) }
        val owner = MigrationWriteOwner("account-a", 1, 2)
        val writes = mockk<MigrationWalletWrites> {
            every { captureSelected() } returns owner
            every { currentAccount(owner) } returns mockk()
        }
        val access = mockk<AppAccessSession> { every { capture() } returns { true } }
        val retry = mockk<RetryMigrationTorUseCase>()
        val row = mockk<MigrationTransferState> {
            every { action } returns MigrationNextAction.BROADCAST
            every { isProved } returns true
            every { isSent } returns false
        }
        coEvery { retry.invoke(owner, row, any()) } returns true
        val recovery = MigrationTorRecovery(pending, tor, writes, access, retry)
        val state = MutableLce<Unit>(this)
        fun button(key: String) = recovery.action(key, listOf(row), true, recovery.foreground.value, state)

        recovery.onResumed(true)
        assertNull(button("account-b"))
        val old = assertNotNull(button(owner.accountKey))
        recovery.onResumed(false)
        recovery.onResumed(true)
        old.onClick()
        testScheduler.runCurrent()
        coVerify(exactly = 0) { retry.invoke(any(), any(), any()) }

        assertNotNull(button(owner.accountKey)).onClick()
        testScheduler.runCurrent()
        coVerify(exactly = 1) { retry.invoke(owner, row, any()) }
    }
}
