package co.electriccoin.zcash.ui.common.usecase

import androidx.navigation.NavBackStackEntry
import cash.z.ecc.android.sdk.model.Proposal
import cash.z.ecc.android.sdk.model.WalletAddress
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
import co.electriccoin.zcash.ui.common.datasource.SwapTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.TransactionProposal
import co.electriccoin.zcash.ui.common.ledger.LedgerNavigator
import co.electriccoin.zcash.ui.common.ledger.LedgerProposalPipeline
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.SubmitResult
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.repository.BiometricRepository
import co.electriccoin.zcash.ui.common.repository.BiometricsCancelledException
import co.electriccoin.zcash.ui.common.repository.BiometricsFailureException
import co.electriccoin.zcash.ui.common.repository.KeystoneProposalRepository
import co.electriccoin.zcash.ui.common.repository.MetadataRepository
import co.electriccoin.zcash.ui.common.repository.TransactionSwapMetadata
import co.electriccoin.zcash.ui.common.repository.SwapRepository
import co.electriccoin.zcash.ui.common.repository.ZashiProposalRepository
import co.electriccoin.zcash.ui.screen.signkeystonetransaction.SignKeystoneTransactionArgs
import co.electriccoin.zcash.ui.screen.transactionprogress.TransactionProgressArgs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test

/**
 * [SubmitProposalUseCase] is gated by a biometric prompt and then branches on account type:
 * - a failed/cancelled biometric does nothing;
 * - Keystone accounts navigate to the PCZT signing flow (no clear, no submit here);
 * - Zashi accounts clear swap state, submit the proposal off-thread, then navigate to progress.
 *
 * Swap proposals additionally record the destination asset in history, and a successful Zashi submit
 * of a swap proposal kicks off [ProcessSwapTransactionUseCase]. The off-thread submit always clears
 * the send prefill (even when it throws).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SubmitProposalUseCaseTest {
    @Test
    fun biometricsFailureDoesNothing() =
        runTest {
            val fx = useCase()
            coEvery { fx.biometricRepository.requestBiometrics(any()) } throws BiometricsFailureException()

            fx.useCase()

            coVerify(exactly = 0) { fx.accountDataSource.getSelectedAccount() }
            coVerify(exactly = 0) { fx.zashiProposalRepository.submit() }
            verify(exactly = 0) { fx.navigationRouter.replace(*anyVararg()) }
        }

    @Test
    fun biometricsCancellationDoesNothing() =
        runTest {
            val fx = useCase()
            coEvery { fx.biometricRepository.requestBiometrics(any()) } throws BiometricsCancelledException()

            fx.useCase()

            coVerify(exactly = 0) { fx.accountDataSource.getSelectedAccount() }
            verify(exactly = 0) { fx.navigationRouter.replace(*anyVararg()) }
        }

    @Test
    fun keystoneSwapProposalAddsHistoryAndNavigatesToSignKeystone() =
        runTest {
            val fx = useCase()
            fx.givenKeystone(swapProposal(tokenTicker = "eth", chainTicker = "eth"))

            fx.useCase()

            verify(exactly = 1) { fx.metadataRepository.addSwapAssetToHistory("eth", "eth") }
            verify(exactly = 1) { fx.navigationRouter.replace(SignKeystoneTransactionArgs) }
            coVerifyOrder {
                fx.processSwapTransaction.persistBeforeFunding(any())
                fx.navigationRouter.replace(SignKeystoneTransactionArgs)
            }
            // Keystone defers submission to the PCZT flow — nothing is cleared, submitted, processed,
            // or prefill-cleared on this path.
            verify(exactly = 0) { fx.swapRepository.clear() }
            coVerify(exactly = 0) { fx.zashiProposalRepository.submit() }
            coVerify(exactly = 0) { fx.keystoneProposalRepository.submit() }
            coVerify(exactly = 0) { fx.processSwapTransaction(any(), any()) }
            verify(exactly = 0) { fx.prefillSend.clear() }
        }

    @Test
    fun keystoneNonSwapProposalNavigatesWithoutTouchingHistory() =
        runTest {
            val fx = useCase()
            fx.givenKeystone(mockk<TransactionProposal>())

            fx.useCase()

            verify(exactly = 0) { fx.metadataRepository.addSwapAssetToHistory(any(), any()) }
            verify(exactly = 1) { fx.navigationRouter.replace(SignKeystoneTransactionArgs) }
            coVerify(exactly = 0) { fx.keystoneProposalRepository.submit() }
        }

    @Test
    fun ledgerProposalOpensTheSignSheetWithoutSubmittingOrClearingSwapState() =
        runTest {
            val fx = useCase()
            fx.givenLedger(mockk<TransactionProposal>())

            fx.useCase()

            verify(exactly = 1) { fx.ledgerNavigator.forwardToSign() }
            verify(exactly = 0) { fx.swapRepository.clear() }
            verify(exactly = 0) { fx.prefillSend.clear() }
            verify(exactly = 0) { fx.navigationRouter.replace(*anyVararg()) }
        }

    @Test
    fun zashiSwapProposalAddsHistoryClearsSubmitsProcessesAndNavigates() =
        runTest {
            val fx = useCase()
            val proposal = swapProposal(tokenTicker = "eth", chainTicker = "eth")
            val submitResult = mockk<SubmitResult>(relaxed = true)
            fx.givenZashi(proposal, submitResult)

            fx.useCase()

            verify(exactly = 1) { fx.metadataRepository.addSwapAssetToHistory("eth", "eth") }
            verify(exactly = 1) { fx.swapRepository.clear() }
            coVerify(exactly = 1) { fx.zashiProposalRepository.submit() }
            coVerify(exactly = 1) { fx.processSwapTransaction(proposal, submitResult) }
            verify(exactly = 1) { fx.navigationRouter.replace(TransactionProgressArgs) }
            verify(exactly = 1) { fx.prefillSend.clear() }
            // Swap state is cleared before submitting, and navigation happens after submit is kicked off.
            coVerifyOrder {
                fx.processSwapTransaction.persistBeforeFunding(proposal)
                fx.swapRepository.clear()
                fx.zashiProposalRepository.submit()
                fx.navigationRouter.replace(TransactionProgressArgs)
            }
        }

    @Test
    fun zashiNonSwapProposalSubmitsWithoutProcessingSwap() =
        runTest {
            val fx = useCase()
            fx.givenZashi(mockk<TransactionProposal>())

            fx.useCase()

            verify(exactly = 0) { fx.metadataRepository.addSwapAssetToHistory(any(), any()) }
            verify(exactly = 1) { fx.swapRepository.clear() }
            coVerify(exactly = 1) { fx.zashiProposalRepository.submit() }
            coVerify(exactly = 0) { fx.processSwapTransaction(any(), any()) }
            verify(exactly = 1) { fx.navigationRouter.replace(TransactionProgressArgs) }
            verify(exactly = 1) { fx.prefillSend.clear() }
        }

    @Test
    fun approvedSwapCannotStartASecondSubmission() = runTest {
        val fx = useCase()
        fx.givenZashi(swapProposal("eth", "eth"))
        fx.useCase()
        fx.useCase()
        coVerify(exactly = 1) { fx.processSwapTransaction.persistBeforeFunding(any()) }
        coVerify(exactly = 1) { fx.zashiProposalRepository.submit() }
    }

    @Test
    fun existingSwapBlocksPaymentUntilStatusIsReviewed() = runTest {
        val fx = useCase()
        fx.givenZashi(swapProposal("eth", "eth"))
        coEvery { fx.metadataRepository.getSwapMetadata(any()) } returns mockk<TransactionSwapMetadata>()
        fx.useCase()
        coVerify(exactly = 0) { fx.processSwapTransaction.persistBeforeFunding(any()) }
        coVerify(exactly = 0) { fx.zashiProposalRepository.submit() }
    }

    @Test
    fun zashiSubmitFailureStillClearsPrefillAndStillNavigates() =
        runTest {
            val fx = useCase()
            coEvery { fx.accountDataSource.getSelectedAccount() } returns spendable<ZodlAccount>()
            coEvery { fx.zashiProposalRepository.getTransactionProposal() } returns
                swapProposal(tokenTicker = "eth", chainTicker = "eth")
            coEvery { fx.zashiProposalRepository.submit() } throws RuntimeException("boom")

            fx.useCase()

            // The submit failure is swallowed: no swap processing, but the prefill is still cleared
            // (finally) and navigation to progress happens regardless of the async outcome.
            coVerify(exactly = 0) { fx.processSwapTransaction(any(), any()) }
            verify(exactly = 1) { fx.prefillSend.clear() }
            verify(exactly = 1) { fx.navigationRouter.replace(TransactionProgressArgs) }
        }

    @Test
    fun failedKeystonePreparationReleasesTheOriginalSweepOnly() = runTest {
        val fx = useCase()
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
        val fx = useCase()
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
        val fx = useCase()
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
        val fx = useCase()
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

    private suspend fun swapProposal(
        tokenTicker: String,
        chainTicker: String
    ): SwapTransactionProposal {
        val address = WalletAddress.Unified.new("deposit-address")
        return mockk {
            every { destination } returns address
            every { quote } returns
                mockk {
                    every { destinationAsset } returns
                        SwapAssetTestFixture.asset(tokenTicker = tokenTicker, chainTicker = chainTicker)
                }
        }
    }

    private fun Fixtures.givenKeystone(proposal: TransactionProposal) {
        coEvery { accountDataSource.getSelectedAccount() } returns spendable<KeystoneAccount>()
        coEvery { keystoneProposalRepository.getTransactionProposal() } returns proposal
    }

    private fun Fixtures.givenLedger(proposal: TransactionProposal) {
        coEvery { accountDataSource.getSelectedAccount() } returns spendable<LedgerAccount>()
        coEvery { ledgerProposalPipeline.getTransactionProposal() } returns proposal
    }

    private fun Fixtures.givenZashi(
        proposal: TransactionProposal,
        submitResult: SubmitResult = mockk(relaxed = true)
    ) {
        coEvery { accountDataSource.getSelectedAccount() } returns spendable<ZodlAccount>()
        coEvery { zashiProposalRepository.getTransactionProposal() } returns proposal
        coEvery { zashiProposalRepository.submit() } returns submitResult
    }

    /** Builds the use case with the off-thread submit scope pinned to the test scheduler. */
    private fun TestScope.useCase(): Fixtures {
        val fx = Fixtures()
        // The use case launches submission on its own scope; run it eagerly on the test scheduler.
        fx.useCase.scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        return fx
    }

    private class Fixtures {
        val navigationRouter = mockk<NavigationRouter>(relaxed = true)
        val accountDataSource = mockk<AccountDataSource>(relaxed = true)
        val zashiProposalRepository = mockk<ZashiProposalRepository>(relaxed = true)
        val keystoneProposalRepository = mockk<KeystoneProposalRepository>(relaxed = true)
        val ledgerProposalPipeline = mockk<LedgerProposalPipeline>(relaxed = true)
        val ledgerNavigator = mockk<LedgerNavigator>(relaxed = true)
        val biometricRepository = mockk<BiometricRepository>(relaxed = true)
        val swapRepository = mockk<SwapRepository>(relaxed = true)
        val metadataRepository = mockk<MetadataRepository>(relaxed = true)
        val processSwapTransaction = mockk<ProcessSwapTransactionUseCase>(relaxed = true)
        init {
            coEvery { metadataRepository.getSwapMetadata(any()) } returns null
        }
        val prefillSend = mockk<PrefillSendUseCase>(relaxed = true)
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
                metadataRepository = metadataRepository,
                processSwapTransaction = processSwapTransaction,
                prefillSend = prefillSend,
                navigateToError = mockk(relaxed = true),
                appAccess = AppAccessSession().apply { unlock() },
            )
    }

    private inline fun <reified T : WalletAccount> spendable(): T = mockk<T> { every { isSpendable } returns true }
}
