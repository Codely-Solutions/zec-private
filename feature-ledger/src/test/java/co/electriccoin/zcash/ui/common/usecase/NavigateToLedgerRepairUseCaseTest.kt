package co.electriccoin.zcash.ui.common.usecase

import androidx.navigation.NavBackStackEntry
import cash.z.ecc.android.sdk.model.AccountUuid
import cash.z.ecc.android.sdk.model.Zip32AccountIndex
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.repository.LedgerRepairTargetRepositoryImpl
import co.electriccoin.zcash.ui.screen.connectledger.connect.LedgerConnectArgs
import co.electriccoin.zcash.ui.common.repository.HardwarePaymentApproval
import co.electriccoin.zcash.ui.common.repository.LedgerProposalRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class NavigateToLedgerRepairUseCaseTest {
    @Test
    fun unavailableSdkKeepsTheSigningSessionAndAllowsRetry() = runTest {
        val account = mockk<LedgerAccount>()
        val accounts = mockk<AccountDataSource> {
            coEvery { confirmSelection(account) } throws IllegalStateException("SDK closed")
        }
        val targets = LedgerRepairTargetRepositoryImpl()
        val ledger = mockk<LedgerProposalRepository>(relaxed = true)
        val approval = mockk<HardwarePaymentApproval>()
        every { approval.id } returns "owner"
        every { approval.account } returns account
        val router = mockk<NavigationRouter>()
        val repair = NavigateToLedgerRepairUseCase(accounts, targets, ledger, router)
        repair("sheet", approval) { true }
        assertNull(targets.get())
        verify(exactly = 0) { ledger.stopApprovedSigning("owner") }
        coEvery { accounts.confirmSelection(account) } returns mockk()
        every { router.custom(any()) } returns Unit
        repair("sheet", approval) { true }
        verify(exactly = 1) { router.custom(any()) }
    }

    @Test
    fun repairRequiresTheOriginalEntryVisitAndConfirmedAccountAtDelivery() = runTest {
        val accountUuid = AccountUuid.new(ByteArray(16) { it.toByte() })
        val account = mockk<LedgerAccount> {
            every { sdkAccount.accountUuid } returns accountUuid
            every { zip32AccountIndex } returns Zip32AccountIndex.new(4)
        }
        val targets = LedgerRepairTargetRepositoryImpl()
        val ledger = mockk<LedgerProposalRepository>(relaxed = true)
        val approval = mockk<HardwarePaymentApproval>()
        every { approval.id } returns "owner"
        every { approval.account } returns account
        val router = mockk<NavigationRouter>()
        val command = slot<(NavBackStackEntry?) -> NavigationCommand?>()
        every { router.custom(capture(command)) } returns Unit
        var selected = true
        val accounts = mockk<AccountDataSource> {
            coEvery { confirmSelection(account) } returns mockk { every { canOperate() } answers { selected } }
        }
        val repair = NavigateToLedgerRepairUseCase(accounts, targets, ledger, router)
        val entry = mockk<NavBackStackEntry> { every { id } returns "sheet" }
        val other = mockk<NavBackStackEntry> { every { id } returns "replacement" }
        var active = true
        repair("sheet", approval) { active }
        assertNull(command.captured(other))
        val pending = assertIs<NavigationCommand.FromEntry>(command.captured(entry))
        active = false
        assertNull(pending.resolve(entry))
        assertNull(targets.get())
        verify(exactly = 0) { ledger.stopApprovedSigning("owner") }

        repair("sheet", approval) { true }
        val next = assertIs<NavigationCommand.FromEntry>(command.captured(entry))
        selected = false
        assertNull(next.resolve(entry))
        assertNull(targets.get())
        selected = true
        repair("sheet", approval) { true }
        val fresh = assertIs<NavigationCommand.FromEntry>(command.captured(entry))
        every { ledger.hardwarePayments.cancelLedgerApproval("owner", forRepair = true) } returns false
        assertNull(fresh.resolve(entry))
        assertNull(targets.get())
        verify(exactly = 0) { ledger.stopApprovedSigning(any()) }

        every { ledger.hardwarePayments.cancelLedgerApproval("owner", forRepair = true) } returns true
        repair("sheet", approval) { true }
        val retry = assertIs<NavigationCommand.FromEntry>(command.captured(entry))
        assertEquals(NavigationCommand.Replace(listOf(LedgerConnectArgs)), retry.resolve(entry))
        assertEquals(accountUuid, targets.get())
        assertEquals(Zip32AccountIndex.new(4), targets.getZip32AccountIndex())
        verify(exactly = 1) { ledger.stopApprovedSigning("owner") }

        every { account.zip32AccountIndex } returns null
        repair("sheet", approval) { true }
        assertIs<NavigationCommand.FromEntry>(command.captured(entry)).resolve(entry)
        assertEquals(accountUuid, targets.get())
        assertNull(targets.getZip32AccountIndex())
    }
}
