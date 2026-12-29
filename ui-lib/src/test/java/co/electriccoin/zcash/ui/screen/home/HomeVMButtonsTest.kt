package co.electriccoin.zcash.ui.screen.home

import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.model.Account
import cash.z.ecc.android.sdk.model.AccountUuid
import cash.z.ecc.android.sdk.model.PercentDecimal
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.android.sdk.model.Zip32AccountIndex
import co.electriccoin.lightwallet.client.model.ResponseException
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.datasource.WalletSnapshotDataSource
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.SynchronizerError
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccount
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.WalletRestoringState
import co.electriccoin.zcash.ui.common.model.WalletSnapshot
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.provider.ShieldFundsInfoProvider
import co.electriccoin.zcash.ui.common.repository.HomeMessageData
import co.electriccoin.zcash.ui.common.usecase.GetHomeMessageUseCase
import co.electriccoin.zcash.ui.common.usecase.GetSelectedWalletAccountUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToNearPayUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToSendUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToSwapUseCase
import co.electriccoin.zcash.ui.common.usecase.ShieldFundsFromMessageUseCase
import co.electriccoin.zcash.ui.common.usecase.ShieldFundsUseCase
import co.electriccoin.zcash.ui.common.usecase.withDisconnectGrace
import co.electriccoin.zcash.ui.design.component.BigIconButtonState
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import co.electriccoin.zcash.ui.screen.error.SyncErrorArgs
import co.electriccoin.zcash.ui.screen.home.shieldfunds.ShieldFundsInfo
import co.electriccoin.zcash.ui.screen.home.shieldfunds.ShieldFundsMessageState
import co.electriccoin.zcash.ui.screen.home.shieldfunds.ShieldVisit
import co.electriccoin.zcash.ui.screen.keepopen.KeepOpenArgs
import co.electriccoin.zcash.ui.screen.keepopen.KeepOpenFlow
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain

/**
 * Home offers Receive, Send, Pay and Swap for an account that can spend, and only Receive and Swap
 * for a view-only account: Send and Pay are left out, not disabled.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HomeVMButtonsTest {
    private val sdkAccount = Account.new(AccountUuid.new(ByteArray(16) { it.toByte() }))

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private val snapshot = MutableStateFlow<WalletSnapshot?>(null)

    @Test
    fun persistentSyncErrorOpensOnceAndDefersTheRestorePromptUntilRecovery() = runTest {
        val cause = mockk<ResponseException> {
            every { code } returns 503
            every { this@mockk.cause } returns null
        }
        val failure = HomeMessageData.Error(SynchronizerError.Processor(cause))
        val interrupted = WalletSnapshot(
            isChainTipFresh = true,
            status = Synchronizer.Status.SYNCING,
            progress = PercentDecimal(0.5f),
            synchronizerError = failure.synchronizerError,
            isSpendable = false,
            restoringState = WalletRestoringState.RESTORING,
        )
        snapshot.value = interrupted
        val messages = MutableStateFlow<HomeMessageData?>(failure)
        val restore = MutableStateFlow(true)
        val navigation = mockk<NavigationRouter>(relaxed = true)
        val errors = NavigateToErrorUseCase(navigation)
        val vm = vm(
            MutableStateFlow(zodl()),
            navigation = navigation,
            messages = messages.withDisconnectGrace(),
            restore = restore,
            errors = errors,
        )
        fun observeHome() = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.uiLifecyclePipeline.collect { }
        }
        val first = observeHome()
        advanceTimeBy(1_100)
        snapshot.value = interrupted.copy(status = Synchronizer.Status.DISCONNECTED)
        messages.value = HomeMessageData.Disconnected
        advanceTimeBy(500)
        snapshot.value = interrupted
        messages.value = failure
        advanceTimeBy(1_100)
        restore.value = false
        restore.value = true
        first.cancel()
        advanceTimeBy(2_000)
        observeHome()
        verify(exactly = 1) { navigation.forward(ofType<SyncErrorArgs>()) }
        verify(exactly = 0) { navigation.forward(KeepOpenArgs(KeepOpenFlow.RESTORE)) }
        messages.value = null
        snapshot.value = interrupted.copy(synchronizerError = null)
        runCurrent()
        verify(exactly = 1) { navigation.forward(KeepOpenArgs(KeepOpenFlow.RESTORE)) }
        snapshot.value = interrupted
        messages.value = failure
        advanceTimeBy(1_100)
        verify(exactly = 2) { navigation.forward(ofType<SyncErrorArgs>()) }
    }

    @Test
    fun recoveryFinishingWhileAwayDoesNotReopenTheKeepScreenOnPrompt() = runTest {
        val navigation = mockk<NavigationRouter>(relaxed = true)
        val restore = MutableStateFlow(true)
        snapshot.value = WalletSnapshot(
            isChainTipFresh = true,
            status = Synchronizer.Status.DISCONNECTED,
            progress = PercentDecimal(0.5f),
            synchronizerError = SynchronizerError.Processor(IllegalStateException()),
            isSpendable = false,
            restoringState = WalletRestoringState.RESTORING,
        )
        val model = vm(MutableStateFlow(zodl()), navigation = navigation, restore = restore)
        fun visit() = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            model.uiLifecyclePipeline.collect { }
        }
        val first = visit()
        runCurrent()
        first.cancel()
        advanceTimeBy(15_000)
        restore.value = false
        snapshot.value = snapshot.value?.copy(
            status = Synchronizer.Status.SYNCED, synchronizerError = null, blocksRemaining = 0,
        )
        visit()
        runCurrent()
        verify(exactly = 0) { navigation.forward(KeepOpenArgs(KeepOpenFlow.RESTORE)) }
    }

    @Test
    fun homeWaitsForScanHeightBeforeAllowingPrompts() = runTest {
        val vm = vm(MutableStateFlow(zodl()))
        collect(vm)
        val synced = WalletSnapshot(
            isChainTipFresh = true,
            status = Synchronizer.Status.SYNCED,
            progress = PercentDecimal(1f),
            synchronizerError = null,
            isSpendable = false,
            restoringState = WalletRestoringState.RESTORING,
        )
        fun checkSnapshot(value: WalletSnapshot, complete: Boolean) {
            snapshot.value = value
            runCurrent()
            assertEquals(complete, assertNotNull(vm.state.value).isSyncComplete)
        }
        checkSnapshot(synced, false)
        checkSnapshot(synced.copy(blocksRemaining = 20), false)
        checkSnapshot(synced.copy(blocksRemaining = 0, isChainTipFresh = false), false)
        checkSnapshot(synced.copy(blocksRemaining = 0), true)
        checkSnapshot(synced.copy(blocksRemaining = 1), false)
        checkSnapshot(synced.copy(status = Synchronizer.Status.SYNCING, blocksRemaining = 0), false)
    }

    @Test
    fun spendableAccountsGetAllFourButtons() =
        runTest {
            listOf(zodl(), keystone(), ledger()).forEach { account ->
                val vm = vm(MutableStateFlow(account))
                collect(vm)

                val state = assertNotNull(vm.state.value)
                assertEquals(
                    listOf(R.string.tabs_receive, R.string.tabs_send, R.string.crosspay_pay, R.string.swapAndPay_swap),
                    state.buttons().map { it.text.resourceId() }
                )
            }
        }

    @Test
    fun aViewOnlyAccountGetsOnlyReceiveAndSwap() =
        runTest {
            val vm = vm(MutableStateFlow(viewOnly()))
            collect(vm)

            val state = assertNotNull(vm.state.value)
            assertNull(state.secondButton)
            assertNull(state.thirdButton)
            assertEquals(
                listOf(R.string.tabs_receive, R.string.swapAndPay_swap),
                state.buttons().map { it.text.resourceId() }
            )
        }

    @Test
    fun switchingAccountsAddsAndRemovesSendAndPay() =
        runTest {
            val selected = MutableStateFlow<WalletAccount?>(zodl())
            val vm = vm(selected)
            collect(vm)
            assertEquals(4, assertNotNull(vm.state.value).buttons().size)

            selected.value = viewOnly()
            runCurrent()
            assertEquals(2, assertNotNull(vm.state.value).buttons().size)

            selected.value = zodl()
            runCurrent()
            assertEquals(4, assertNotNull(vm.state.value).buttons().size)
        }

    @Test
    fun theSwapButtonStillOpensSwapForAViewOnlyAccount() =
        runTest {
            val navigateToSwap = mockk<NavigateToSwapUseCase>(relaxed = true)
            val vm = vm(MutableStateFlow(viewOnly()), navigateToSwap = navigateToSwap)
            collect(vm)

            assertNotNull(vm.state.value).fourthButton.onClick()
            runCurrent()

            verify(exactly = 1) { navigateToSwap() }
        }

    @Test
    fun aSpendableAccountIsAssumedUntilTheSelectedAccountLoads() =
        runTest {
            val vm = vm(MutableStateFlow(null))
            collect(vm)

            assertEquals(4, assertNotNull(vm.state.value).buttons().size)
        }

    @Test
    fun returningAfterAccountSelectionDoesNotReplayThePreviousBalance() = runTest {
        val amount = Zatoshi(200_000)
        val selected = MutableStateFlow<WalletAccount?>(zodl().copy(transparentBalance = amount))
        val vm = vm(selected, homeMessage = HomeMessageData.ShieldFunds(amount, sdkAccount.accountUuid))
        val visit = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect {} }
        runCurrent()
        assertIs<ShieldFundsMessageState>(assertNotNull(vm.state.value).message)
        visit.cancel()
        advanceTimeBy(6_000)
        selected.value = viewOnly()
        runCurrent()
        assertNull(vm.state.value)
        collect(vm)
        runCurrent()
        val current = assertNotNull(vm.state.value)
        assertNull(current.message)
        assertEquals(2, current.buttons().size)
    }

    @Test
    fun shieldAmountDisappearsBeforeTheDelayedMessageIsReplaced() = runTest {
        val amount = Zatoshi(200_000)
        val original = zodl().copy(transparentBalance = amount)
        val selected = MutableStateFlow<WalletAccount?>(original)
        val vm = vm(
            selectedAccount = selected,
            homeMessage = HomeMessageData.ShieldFunds(amount, sdkAccount.accountUuid),
        )
        collect(vm)
        runCurrent()
        assertIs<ShieldFundsMessageState>(assertNotNull(vm.state.value).message)
        selected.value = original.copy(sdkAccount = Account.new(AccountUuid.new(ByteArray(16) { 7 })))
        runCurrent()
        assertNull(assertNotNull(vm.state.value).message)
        selected.value = original.copy(transparentBalance = Zatoshi(300_000))
        runCurrent()
        assertNull(assertNotNull(vm.state.value).message)
    }

    @Test
    fun staleShieldBannerBodyOpensHelpAndOnlyTheButtonCanShield() = runTest {
        val navigation = mockk<NavigationRouter>(relaxed = true)
        val shield = mockk<ShieldFundsUseCase>(relaxed = true)
        val preferences = mockk<ShieldFundsInfoProvider> {
            every { observe() } returns flowOf(true)
            coEvery { get() } returns false
        }
        val vm = vm(
            selectedAccount = MutableStateFlow(zodl().copy(transparentBalance = Zatoshi(200_000))),
            homeMessage = HomeMessageData.ShieldFunds(Zatoshi(200_000), sdkAccount.accountUuid),
            shieldFundsInfo = preferences,
            navigation = navigation,
            shieldFundsFromMessage = ShieldFundsFromMessageUseCase(shield, navigation, preferences),
        )
        vm.shieldVisit.value = ShieldVisit { true }
        collect(vm)
        runCurrent()

        val banner = assertIs<ShieldFundsMessageState>(assertNotNull(vm.state.value).message)
        assertNotNull(banner.onClick).invoke()
        runCurrent()
        verify(exactly = 1) { navigation.forward(ShieldFundsInfo) }
        coVerify(exactly = 0) { preferences.get() }
        verify(exactly = 0) { shield(any(), any(), any()) }

        banner.onButtonClick()
        runCurrent()
        coVerify(exactly = 1) { preferences.get() }
        verify(exactly = 1) { shield(any(), false, any()) }
    }

    @Test
    fun shieldRequiresTheSameAccountBalanceAndActiveVisit() {
        val amount = Zatoshi(200_000)
        val original = zodl().copy(transparentBalance = amount)
        val other = original.copy(sdkAccount = Account.new(AccountUuid.new(ByteArray(16) { 7 })))
        val owner = sdkAccount.accountUuid
        var current = true
        val visit = ShieldVisit { current }

        assertEquals(false, ShieldVisit(syncing = true) { true }.matches(original, owner, amount))
        assertEquals(true, visit.matches(original, owner, amount))
        assertEquals(false, visit.matches(other, owner, amount))
        assertEquals(false, visit.matches(original, owner, Zatoshi(300_000)))
        assertEquals(false, visit.matches(zodl(), owner, amount))
        val dust = Zatoshi(10_000)
        assertEquals(false, visit.matches(original.copy(transparentBalance = dust), owner, dust))
        current = false
        assertEquals(false, visit.matches(original, owner, amount))
    }

    @Test
    fun leavingDuringPreferenceReadCannotStartShieldingOrOpenHelp() = runTest {
        val shield = mockk<ShieldFundsUseCase>()
        val navigation = mockk<NavigationRouter>()
        for (enabled in listOf(false, true)) {
            var active = true
            val preferences = mockk<ShieldFundsInfoProvider> {
                coEvery { get() } answers {
                    active = false
                    enabled
                }
            }
            val fromMessage = ShieldFundsFromMessageUseCase(shield, navigation, preferences)
            fromMessage(HomeMessageData.ShieldFunds(Zatoshi(200_000), sdkAccount.accountUuid), ShieldVisit { active })
            coVerify(exactly = 1) { preferences.get() }
        }
        verify(exactly = 0) { shield(any(), any(), any()) }
        verify(exactly = 0) { navigation.forward(ShieldFundsInfo) }
    }

    private fun HomeState.buttons(): List<BigIconButtonState> =
        listOfNotNull(firstButton, secondButton, thirdButton, fourthButton)

    private fun StringResource.resourceId(): Int? = (this as? StringResource.ByResource)?.resource

    private fun vm(
        selectedAccount: MutableStateFlow<WalletAccount?>,
        navigateToSwap: NavigateToSwapUseCase = mockk(relaxed = true),
        homeMessage: HomeMessageData? = null,
        messages: Flow<HomeMessageData?> = MutableStateFlow(homeMessage),
        restore: MutableStateFlow<Boolean> = MutableStateFlow(false),
        errors: NavigateToErrorUseCase = mockk(relaxed = true),
        shieldFundsInfo: ShieldFundsInfoProvider = mockk { every { observe() } returns flowOf(false) },
        navigation: NavigationRouter = mockk(relaxed = true),
        shieldFundsFromMessage: ShieldFundsFromMessageUseCase = mockk(relaxed = true),
    ) = HomeVM(
        getHomeMessage =
            mockk<GetHomeMessageUseCase> {
                every { observe() } returns messages
            },
        shieldFundsInfoProvider = shieldFundsInfo,
        isRestoreSuccessDialogVisible = mockk { every { observe() } returns restore },
        navigationRouter = navigation,
        shieldFundsFromMessage = shieldFundsFromMessage,
        navigateToError = errors,
        navigateToReceive = mockk(relaxed = true),
        navigateToSend = mockk<NavigateToSendUseCase>(relaxed = true),
        navigateToNearPay = mockk<NavigateToNearPayUseCase>(relaxed = true),
        navigateToSwap = navigateToSwap,
        navigateToVoting = mockk(relaxed = true),
        votingHomeHooks = mockk(relaxed = true),
        migrationHomeMessageSource = mockk(relaxed = true),
        homeMessageMapper = HomeMessageMapper(),
        walletSnapshotDataSource =
            mockk<WalletSnapshotDataSource> {
                every { observe() } returns snapshot
            },
        getSelectedWalletAccount =
            mockk<GetSelectedWalletAccountUseCase> {
                every { observe() } returns selectedAccount
            },
    )

    private fun TestScope.collect(vm: HomeVM) {
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect { } }
    }

    private fun zodl() =
        ZodlAccount(
            sdkAccount = sdkAccount,
            unifiedAddress = "u",
            transparentAddress = "t",
            saplingAddress = "s",
            orchardBalance = null,
            saplingBalance = null,
            ironwoodBalance = null,
            transparentBalance = null,
            isSelected = true,
        )

    private fun keystone() =
        KeystoneAccount(
            sdkAccount = sdkAccount,
            unifiedAddress = "u",
            transparentAddress = "t",
            orchardBalance = null,
            ironwoodBalance = null,
            transparentBalance = null,
            isSelected = true,
        )

    private fun ledger() =
        LedgerAccount(
            sdkAccount = sdkAccount,
            unifiedAddress = "u",
            transparentAddress = "t",
            orchardBalance = null,
            ironwoodBalance = null,
            transparentBalance = null,
            isSelected = true,
            deviceIdentity = null,
            zip32AccountIndex = Zip32AccountIndex.new(0L),
        )

    private fun viewOnly() =
        ViewOnlyAccount(
            sdkAccount = sdkAccount,
            unifiedAddress = "u",
            transparentAddress = "t",
            orchardBalance = null,
            saplingBalance = null,
            ironwoodBalance = null,
            transparentBalance = null,
            isSelected = true,
            name = stringRes("Savings"),
            customName = "Savings",
            icon = 0,
        )
}
