package co.electriccoin.zcash.ui.screen.migration.setup

import co.electriccoin.zcash.ui.common.provider.MigrationUpgradeNoticeStorageProvider
import cash.z.ecc.android.sdk.MigrationAvailability
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.migration.MigrationGateInfo
import co.electriccoin.zcash.ui.common.repository.ExchangeRateRepository
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.common.usecase.GetMigrationGateInfoUseCase
import co.electriccoin.zcash.ui.common.usecase.GetMigrationPrivacyOrReviewDestinationUseCase
import co.electriccoin.zcash.ui.common.usecase.GetOrchardBalanceUseCase
import co.electriccoin.zcash.ui.common.usecase.GetSelectedWalletAccountUseCase
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import co.electriccoin.zcash.ui.NavigationOrigin
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.usecase.MigrationWriteOwner
import co.electriccoin.zcash.ui.common.usecase.MigrationWalletWrites
import co.electriccoin.zcash.ui.common.model.migration.MigrationMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The setup screen waits for the SDK's gate, and follows it while the wallet has no chain tip yet. */
@OptIn(ExperimentalCoroutinesApi::class)
class MigrationSetupVMGateTest {
    private val scheduler = TestCoroutineScheduler()
    private val spendable =
        mockk<WalletAccount>(relaxed = true) {
            every { isSpendable } returns true
        }
    private val open = MigrationGateInfo.OPEN
    private val unsynced =
        MigrationGateInfo(
            MigrationAvailability.PausedUntilNetworkUpgrade(2_000L),
            estimatedActivation = null,
            isWalletTipUnknown = true,
        )

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher(scheduler))
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun MigrationSetupVM.currentGate() = state.value.content?.gate

    private val owner = MigrationWriteOwner("fixture", 1, 2)
    private val router = mockk<NavigationRouter>(relaxed = true)
    private val route = mockk<GetMigrationPrivacyOrReviewDestinationUseCase>(relaxed = true)
    private val selected = MutableStateFlow<WalletAccount?>(spendable)
    private val notice = mockk<MigrationUpgradeNoticeStorageProvider>(relaxed = true)
    private var current = true
    private val writes = mockk<MigrationWalletWrites> {
        every { captureSelected() } returns owner
        every { currentAccount(owner) } answers { if (current) spendable else null }
        coEvery { capturePermit(owner) } returns { current }
        coEvery { updateForOwner(owner, any()) } coAnswers { current && secondArg<suspend () -> Boolean>()() }
    }

    private fun vm(gateInfo: suspend () -> MigrationGateInfo) =
        MigrationSetupVM(
            getSelectedWalletAccount =
                mockk<GetSelectedWalletAccountUseCase> {
                    coEvery { this@mockk() } returns spendable
                    every { observe() } returns selected
                },
            getOrchardBalance =
                mockk<GetOrchardBalanceUseCase> {
                    coEvery { this@mockk() } returns Zatoshi(100_000_000L)
                },
            exchangeRateRepository =
                mockk<ExchangeRateRepository>(relaxed = true) {
                    every { state } returns MutableStateFlow(ExchangeRateState.OptIn)
                },
            navigationRouter = router,
            writes = writes,
            entryId = "setup",
            errorStateMapper =
                ErrorMapperUseCase(sendEmail = mockk(relaxed = true), viewOnlyContent = mockk(relaxed = true)),
            getMigrationPrivacyOrReviewDestination = route,
            getMigrationGateInfo =
                mockk<GetMigrationGateInfoUseCase> {
                    coEvery { this@mockk() } coAnswers { gateInfo() }
                },
            migrationUpgradeNotice = notice,
        )

    @Test
    fun switchDuringPrivacyLookupCannotForwardTheEarlierBalance() =
        runTest(UnconfinedTestDispatcher(scheduler)) {
            every { router.origins?.captureVisit("setup") } returns NavigationOrigin("setup") { true }
            val answer = CompletableDeferred<Any>()
            coEvery { route(MigrationMode.IMMEDIATE, owner.accountKey) } coAnswers { answer.await() }
            val vm = vm { open }
            io.mockk.coVerify(exactly = 1) { notice.clear(owner.accountKey) }
            backgroundScope.launch(UnconfinedTestDispatcher(scheduler)) { vm.state.collect { } }
            assertNotNull(vm.state.value.content).onModeChange(MigrationMode.IMMEDIATE)
            assertNotNull(vm.state.value.content).onConfirm()
            io.mockk.coVerify(exactly = 1) { route(MigrationMode.IMMEDIATE, owner.accountKey) }
            current = false
            selected.value = null
            assertNull(vm.state.value.content)
            assertNotNull(vm.state.value.error)
            answer.complete(Any())
            io.mockk.verify(exactly = 0) { router.custom(any()) }
        }

    @Test
    fun theScreenIsLoadingUntilTheGateHasAnswered() =
        runTest(UnconfinedTestDispatcher(scheduler)) {
            val answer = CompletableDeferred<MigrationGateInfo>()
            val vm = vm { answer.await() }
            backgroundScope.launch(UnconfinedTestDispatcher(scheduler)) { vm.state.collect { } }

            assertNull(vm.state.value.content)
            assertTrue(vm.state.value.isLoading)

            answer.complete(open)

            assertNotNull(vm.state.value.content)
            assertEquals(MigrationSetupGate.Open, vm.currentGate())
            assertEquals(false, vm.state.value.isLoading)
        }

    @Test
    fun anUnsyncedWalletIsAskedAgainUntilItHasAChainTip() =
        runTest(UnconfinedTestDispatcher(scheduler)) {
            val answers = ArrayDeque(listOf(unsynced, unsynced, open))
            val vm = vm { if (answers.size > 1) answers.removeFirst() else answers.first() }
            backgroundScope.launch(UnconfinedTestDispatcher(scheduler)) { vm.state.collect { } }

            assertIs<MigrationSetupGate.ScheduledPaused>(vm.currentGate())

            advanceTimeBy(7_000L)

            assertEquals(MigrationSetupGate.Open, vm.currentGate())
        }
}
