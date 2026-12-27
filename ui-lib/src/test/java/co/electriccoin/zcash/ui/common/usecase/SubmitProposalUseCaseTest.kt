package co.electriccoin.zcash.ui.common.usecase

import androidx.navigation.NavBackStackEntry
import cash.z.ecc.android.sdk.model.Proposal
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.common.datasource.ConfirmedAccountSelection
import co.electriccoin.zcash.ui.common.datasource.MigrationSweepTransactionProposal
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import io.mockk.slot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull

import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.TransactionProposal
import co.electriccoin.zcash.ui.common.ledger.LedgerNavigator
import co.electriccoin.zcash.ui.common.ledger.LedgerProposalPipeline
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.repository.BiometricRepository
import co.electriccoin.zcash.ui.common.repository.KeystoneProposalRepository
import co.electriccoin.zcash.ui.common.repository.SwapRepository
import co.electriccoin.zcash.ui.common.repository.ZashiProposalRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import kotlin.test.Test

class SubmitProposalUseCaseTest {
    @Test
    fun failedKeystonePreparationReleasesTheOriginalSweepOnly() = runTest {
        val fx = Fixtures()
        val original = fx.sweep()
        val replacement = MigrationSweepTransactionProposal(Zatoshi(2), mockk())
        val published = MutableStateFlow<TransactionProposal?>(original)
        every { fx.keystoneProposalRepository.transactionProposal } returns published
        coEvery { fx.keystoneProposalRepository.createPCZTFromProposal() } coAnswers {
            published.value = replacement
            error("Signing could not start")
        }
        assertFailsWith<IllegalStateException> { fx.submitSweep(original) }
        verify { fx.keystoneProposalRepository.clear(refEq(original)) }
        verify(exactly = 0) { fx.keystoneProposalRepository.clear(refEq(replacement)) }
    }

    @Test
    fun expiredNavigationCannotReviveACancelledSweep() = runTest {
        val fx = Fixtures()
        val original = fx.sweep()
        val pending = slot<(NavBackStackEntry?) -> NavigationCommand?>()
        every { fx.navigationRouter.custom(capture(pending)) } returns Unit
        fx.submitSweep(original)
        verify { fx.keystoneProposalRepository.clear(refEq(original)) }
        val entry = mockk<NavBackStackEntry> { every { id } returns "review" }
        assertNull(pending.captured(entry))
    }

    @Test
    fun deliveredKeystoneSweepKeepsTheProposalForTheScanner() = runTest {
        val fx = Fixtures()
        val original = fx.sweep()
        val entry = mockk<NavBackStackEntry> { every { id } returns "review" }
        every { fx.navigationRouter.custom(any()) } answers {
            val action = firstArg<(NavBackStackEntry?) -> NavigationCommand?>()
            val delivery = assertIs<NavigationCommand.FromEntry>(action(entry))
            assertIs<NavigationCommand.Forward>(delivery.resolve(entry))
        }
        fx.submitSweep(original)
        verify(exactly = 0) { fx.keystoneProposalRepository.clear(any()) }
    }

    @Test
    fun declinedSoftwareHandoffReleasesItsProposal() = runTest {
        val fx = Fixtures()
        val original = fx.sweep()
        val entry = mockk<NavBackStackEntry> { every { id } returns "review" }
        every { fx.navigationRouter.custom(any()) } answers {
            val action = firstArg<(NavBackStackEntry?) -> NavigationCommand?>()
            assertNull(assertIs<NavigationCommand.FromEntry>(action(entry)).resolve(entry))
        }
        fx.submitSweep(original, EditAccountFixtures.zodl())
        verify { fx.zashiProposalRepository.clear(refEq(original)) }
    }

    private fun Fixtures.sweep(): MigrationSweepTransactionProposal {
        val original = MigrationSweepTransactionProposal(Zatoshi(1), mockk<Proposal>())
        every { keystoneProposalRepository.transactionProposal } returns MutableStateFlow(original)
        every { zashiProposalRepository.transactionProposal } returns MutableStateFlow(original)
        coEvery { accountDataSource.confirmSelection(any()) } returns ConfirmedAccountSelection { true }
        return original
    }

    private suspend fun Fixtures.submitSweep(
        sweep: MigrationSweepTransactionProposal,
        account: WalletAccount = EditAccountFixtures.keystone(),
    ) = useCase.submitMigrationSweep(sweep.proposal, sweep.amount, account, "review", { true }, { true })

    private class Fixtures {
        val navigationRouter = mockk<NavigationRouter>(relaxed = true)
        val accountDataSource = mockk<AccountDataSource>(relaxed = true)
        val zashiProposalRepository = mockk<ZashiProposalRepository>(relaxed = true)
        val keystoneProposalRepository = mockk<KeystoneProposalRepository>(relaxed = true)
        val ledgerProposalPipeline = mockk<LedgerProposalPipeline>(relaxed = true)
        val ledgerNavigator = mockk<LedgerNavigator>(relaxed = true)
        val biometricRepository = mockk<BiometricRepository>(relaxed = true)
        val swapRepository = mockk<SwapRepository>(relaxed = true)
        val useCase =
            SubmitProposalUseCase(
                navigationRouter = navigationRouter,
                accountDataSource = accountDataSource,
                zashiProposalRepository = zashiProposalRepository,
                keystoneProposalRepository = keystoneProposalRepository,
                ledgerProposalPipeline = ledgerProposalPipeline,
                ledgerNavigator = ledgerNavigator,
                biometricRepository = biometricRepository,
                swapRepository = swapRepository,
                appAccess = AppAccessSession().apply { unlock() },
            )
    }
}
