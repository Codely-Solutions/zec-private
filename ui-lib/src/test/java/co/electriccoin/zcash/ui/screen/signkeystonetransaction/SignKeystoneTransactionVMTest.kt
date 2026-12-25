package co.electriccoin.zcash.ui.screen.signkeystonetransaction

import co.electriccoin.zcash.ui.common.datasource.ShieldTransactionProposal
import co.electriccoin.zcash.ui.common.usecase.EditAccountFixtures
import co.electriccoin.zcash.ui.common.usecase.ObserveProposalUseCase
import co.electriccoin.zcash.ui.common.usecase.ObserveSelectedWalletAccountUseCase
import co.electriccoin.zcash.ui.design.R
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.usecase.CreateKeystoneProposalPCZTEncoderUseCase
import com.sparrowwallet.hummingbird.UREncoder
import io.mockk.Called
import io.mockk.coEvery
import io.mockk.every
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runCurrent
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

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
            val vm = signer(router, mockk { coEvery { this@mockk() } coAnswers { pending.await() } })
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
            val vm = signer(router, mockk { coEvery { this@mockk() } returns encoder })
            val ready = vm.state.filterNotNull().first { it.qrData == "first" }
            assertTrue(ready.positiveButton.isEnabled)
            ready.generateNextQrCode()
            assertTrue(vm.encodingFailed.value)
            ready.positiveButton.onClick()
            verify { router wasNot Called }
        }

    private fun signer(
        router: NavigationRouter = mockk(),
        create: CreateKeystoneProposalPCZTEncoderUseCase = mockk(relaxed = true),
    ) =
        SignKeystoneTransactionVM(
            observeSelectedWalletAccount =
                mockk<ObserveSelectedWalletAccountUseCase> {
                    every { require() } returns flowOf(EditAccountFixtures.keystone(isSelected = true))
                },
            observeProposalUseCase =
                mockk<ObserveProposalUseCase> {
                    every { this@mockk() } returns flowOf(ShieldTransactionProposal(proposal = mockk()))
                },
            navigationRouter = router,
            createKeystoneProposalPCZTEncoder = create,
            cancelKeystoneProposalFlow = mockk(),
            sharePCZT = mockk(),
        )
}
