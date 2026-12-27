package co.electriccoin.zcash.ui.screen.signkeystonetransaction

import androidx.navigation.NavBackStackEntry
import cash.z.ecc.android.sdk.model.Pczt
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.common.datasource.PaymentDraftOwner
import co.electriccoin.zcash.ui.common.datasource.ProposalDataSource
import co.electriccoin.zcash.ui.common.datasource.ShieldTransactionProposal
import co.electriccoin.zcash.ui.common.repository.KeystoneProposalRepository
import co.electriccoin.zcash.ui.common.repository.KeystoneProposalRepositoryImpl
import co.electriccoin.zcash.ui.common.usecase.EditAccountFixtures
import co.electriccoin.zcash.ui.common.usecase.ObserveProposalUseCase
import co.electriccoin.zcash.ui.common.usecase.ObserveSelectedWalletAccountUseCase
import co.electriccoin.zcash.ui.design.R
import com.sparrowwallet.hummingbird.UREncoder
import io.mockk.Called
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain

@OptIn(ExperimentalCoroutinesApi::class)
class SignKeystoneTransactionVMTest {
    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun aKeystoneAccountSignsWithItsOwnIcon() =
        runTest {
            val vm = signer()
            assertEquals(
                R.drawable.ic_item_keystone,
                vm.state
                    .filterNotNull()
                    .first()
                    .accountInfo.icon
            )
        }

    @Test
    fun failedPreparationStopsWaitingAndCannotOpenTheScanner() =
        runTest {
            val router = mockk<NavigationRouter>(relaxed = true)
            val pending = CompletableDeferred<UREncoder>()
            val vm = signer(router, create = { pending.await() })
            val waiting = vm.state.filterNotNull().first()
            assertFalse(waiting.positiveButton.isEnabled)
            waiting.positiveButton.onClick()
            pending.completeExceptionally(IllegalStateException("Cannot encode"))
            runCurrent()
            assertTrue(vm.encodingFailed.value)
            waiting.positiveButton.onClick()
            verify { router wasNot Called }
        }

    @Test
    fun laterFrameFailureRetiresTheDisplayedCodeAndItsScanAction() =
        runTest {
            val router = mockk<NavigationRouter>(relaxed = true)
            val encoder = mockk<UREncoder> {
                every { nextPart() } returns "first" andThenThrows IllegalStateException("Cannot continue")
            }
            val vm = signer(router, create = { encoder })
            val ready = vm.state.filterNotNull().first { it.qrData == "first" }
            assertTrue(ready.positiveButton.isEnabled)
            ready.generateNextQrCode()
            assertTrue(vm.encodingFailed.value)
            ready.positiveButton.onClick()
            verify { router wasNot Called }
        }

    @Test
    fun backFromFailedShieldEncodingReleasesOnlyTheOriginalUnsignedApproval() =
        runTest {
            val router = mockk<NavigationRouter>()
            val pending = slot<(NavBackStackEntry?) -> NavigationCommand?>()
            every { router.custom(capture(pending)) } returns Unit
            val entry = mockk<NavBackStackEntry> { every { id } returns "sign" }
            val account = EditAccountFixtures.keystone(isSelected = true)
            val source = mockk<ProposalDataSource>()
            val shield = ShieldTransactionProposal(proposal = mockk())
            coEvery { source.createShieldProposal(account) } returns shield
            coEvery { source.createPcztFromProposal(account, shield.proposal) } returns Pczt(byteArrayOf(1))
            coEvery { source.addProofsToPczt(any()) } returns Pczt(byteArrayOf(2))
            coEvery { source.redactPcztForSigner(any()) } throws IllegalStateException("Encoding failed")
            val repo = KeystoneProposalRepositoryImpl(mockk(), source, mockk())
            val owner = PaymentDraftOwner(account, null) { true }
            suspend fun failedSign(): NavigationCommand.FromEntry {
                repo.prepareShield(owner)
                val approved = repo.hardwarePayments.approve(shield, account, null) { true }
                val vm = signer(router, keystone = repo, id = approved.id)
                vm.onVisit(ScreenVisit())
                vm.encodingFailed.first { it }
                vm.closeUnavailable()
                return assertIs<NavigationCommand.FromEntry>(pending.captured(entry))
            }

            val close = failedSign()
            assertSame(shield, repo.transactionProposal.value)
            assertEquals(NavigationCommand.Back, close.resolve(entry))
            assertNull(repo.transactionProposal.value)
            assertNull(repo.hardwarePayments.preparedPayment())

            val stale = failedSign()
            val replacement = repo.hardwarePayments.approve(shield, account, null) { true }
            stale.resolve(entry)
            assertSame(replacement, repo.hardwarePayments.find(replacement.id))
            assertTrue(repo.hardwarePayments.acceptSignature(replacement, Pczt(byteArrayOf(3))))
            repo.discardUnsigned(replacement.id)
            assertTrue(repo.hardwarePayments.hasSignature(replacement))
        }

    @Test
    fun losingAccessDuringBoundPreparationNeverPublishesTheCode() =
        runTest {
            val repo = mockk<KeystoneProposalRepository>()
            val approved = mockk<co.electriccoin.zcash.ui.common.repository.HardwarePaymentApproval>()
            val ready = CompletableDeferred<UREncoder>()
            val encoder = mockk<UREncoder>()
            every { repo.hardwarePayments.find("owner") } returns approved
            every { approved.reviewedQuote } returns null
            coEvery { repo.createPCZTEncoder(approved) } coAnswers { ready.await() }
            val vm = signer(keystone = repo, id = "owner")
            runCurrent()
            every { repo.hardwarePayments.find("owner") } returns null
            ready.complete(encoder)
            runCurrent()
            assertTrue(vm.refusedSigning.value)
            verify { encoder wasNot Called }
        }

    private fun signer(
        router: NavigationRouter = mockk(),
        create: suspend () -> UREncoder = { mockk { every { nextPart() } returns "synthetic" } },
        keystone: KeystoneProposalRepository? = null,
        id: String = "approved",
    ): SignKeystoneTransactionVM {
        val repo = keystone ?: mockk<KeystoneProposalRepository>(relaxed = true).also {
            val approval = mockk<co.electriccoin.zcash.ui.common.repository.HardwarePaymentApproval> {
                every { reviewedQuote } returns null
            }
            every { it.hardwarePayments.find(id) } returns approval
            coEvery { it.createPCZTEncoder(approval) } coAnswers { create() }
        }
        return SignKeystoneTransactionVM(
            keystone = repo,
            approvalId = id,
            entryId = "sign",
            observeSelectedWalletAccount =
                mockk<ObserveSelectedWalletAccountUseCase> {
                    every { require() } returns flowOf(EditAccountFixtures.keystone(isSelected = true))
                },
            observeProposalUseCase =
                mockk<ObserveProposalUseCase> {
                    every { this@mockk() } returns flowOf(ShieldTransactionProposal(proposal = mockk()))
                },
            navigationRouter = router,
        )
    }

    @Test
    fun delayedRejectionCannotDismissTheNextVisit() = runTest {
        val router = mockk<NavigationRouter>(relaxed = true)
        val vm = signer(router)
        val visit = ScreenVisit()
        vm.onVisit(visit)
        vm.state.filterNotNull().first().onBack()
        vm.bottomSheetState.filterNotNull().first().negativeButton.onClick()
        runCurrent()
        visit.end()
        vm.onVisit(ScreenVisit())
        testScheduler.advanceTimeBy(351L)
        runCurrent()
        verify { router wasNot Called }
    }
}
