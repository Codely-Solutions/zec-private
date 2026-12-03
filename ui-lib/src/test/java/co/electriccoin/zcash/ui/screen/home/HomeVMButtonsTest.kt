package co.electriccoin.zcash.ui.screen.home

import androidx.lifecycle.viewModelScope
import androidx.navigation.NavBackStackEntry
import co.electriccoin.lightwallet.client.model.ResponseException
import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.model.Account
import cash.z.ecc.android.sdk.model.AccountUuid
import cash.z.ecc.android.sdk.model.Zip32AccountIndex
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.CustomNavigationCommand
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.NavigationRouterImpl
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.datasource.WalletSnapshotDataSource
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.SynchronizerError
import co.electriccoin.zcash.ui.common.repository.HomeMessageData
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccount
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.provider.EngineFailure
import co.electriccoin.zcash.ui.common.provider.ShieldFundsInfoProvider
import co.electriccoin.zcash.ui.common.usecase.GetHomeMessageUseCase
import co.electriccoin.zcash.ui.common.usecase.IsRestoreSuccessDialogVisibleUseCase
import co.electriccoin.zcash.ui.common.usecase.GetSelectedWalletAccountUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToNearPayUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToSendUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToSwapUseCase
import co.electriccoin.zcash.ui.common.usecase.ShieldFundsFromMessageUseCase
import co.electriccoin.zcash.ui.design.component.BigIconButtonState
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.error.ErrorArgs
import co.electriccoin.zcash.ui.screen.error.ErrorBottomSheet
import co.electriccoin.zcash.ui.screen.error.ErrorRoute
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import co.electriccoin.zcash.ui.screen.error.SyncErrorArgs
import co.electriccoin.zcash.ui.screen.home.error.WalletErrorMessageState
import co.electriccoin.zcash.ui.screen.home.shieldfunds.ShieldFundsMessageState
import co.electriccoin.zcash.ui.screen.keepopen.KeepOpenArgs
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import java.io.IOException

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
    fun persistentSyncErrorOpensOnlyOnceAndOnlyFromForegroundHome() = runTest {
        val messages = MutableStateFlow<HomeMessageData?>(null)
        val router = NavigationRouterImpl()
        val observer = router.registerEntryObserver()
        val home = ActiveNavigationEntry("home", null)
        val cover = ActiveNavigationEntry("sync-error", null)
        val opened = mutableListOf<Any>()
        val restoreVisible = MutableStateFlow(false)
        var authority: EngineFailure? = null
        var resolveAtDelivery = false
        val homeBackstack = mockk<NavBackStackEntry> { every { id } returns home.id }
        backgroundScope.launch {
            router.observePipeline().collect { command ->
                val current = homeBackstack.takeIf { router.activeEntry.value?.id == home.id }
                val owned = assertIs<CustomNavigationCommand>(command).block(current) as? NavigationCommand.ForEntry
                if (owned != null && owned.isStillAllowed()) {
                    if (resolveAtDelivery) authority = null
                    val forward = owned.buildCommand() as? NavigationCommand.Forward
                    if (forward != null) {
                        opened += forward.routes.single()
                        observer.update(cover)
                    }
                    owned.acknowledge(forward != null)
                }
            }
        }
        val engine = mockk<Synchronizer>()
        val error = mockk<ResponseException> { every { code } returns 503 }
        fun reportFailure() {
            val failure = SynchronizerError.Processor(error)
            authority = EngineFailure(engine, failure, authority?.episode ?: Any())
            messages.value = HomeMessageData.Error(failure)
        }
        val homeVM = vm(
            MutableStateFlow(null), messages = messages, router = router,
            sourceEntryId = home.id, currentFailure = { authority }, restoreVisible = restoreVisible,
        )
        try {
            val homeCollector = backgroundScope.launch { homeVM.uiLifecyclePipeline.collect {} }
            observer.update(home.copy(hostResumed = false))
            reportFailure()
            runCurrent()
            assertEquals(0, opened.size)

            authority = null // The banner still contains the old error.
            observer.update(home)
            runCurrent()
            assertEquals(0, opened.size)

            resolveAtDelivery = true
            reportFailure()
            runCurrent()
            assertEquals(0, opened.size)

            resolveAtDelivery = false
            reportFailure()
            runCurrent()
            assertEquals(1, opened.size)
            assertIs<SyncErrorArgs>(opened.single())
            repeat(3) {
                advanceTimeBy(1_100)
                reportFailure()
                runCurrent()
            }
            assertEquals(1, opened.size)

            messages.value = HomeMessageData.Disconnected
            runCurrent()
            observer.update(home)
            reportFailure()
            runCurrent()
            assertEquals(1, opened.size)

            homeCollector.cancel()
            observer.update(cover)
            advanceTimeBy(1_100)
            authority = null
            messages.value = null
            reportFailure()
            runCurrent()
            observer.update(home)
            backgroundScope.launch { homeVM.uiLifecyclePipeline.collect {} }
            runCurrent()
            assertEquals(2, opened.size)
            assertIs<SyncErrorArgs>(opened.last())

            restoreVisible.value = true
            runCurrent()
            assertEquals(2, opened.size)
            observer.update(home)
            runCurrent()
            assertEquals(3, opened.size)
            assertIs<KeepOpenArgs>(opened.last())
        } finally {
            observer.close()
            homeVM.viewModelScope.cancel()
        }
    }

    @Test
    fun tappingTheHomeErrorBannerUsesTheCurrentCallbackAtDelivery() = runTest {
        val messages = MutableStateFlow<HomeMessageData?>(null)
        val router = NavigationRouterImpl()
        val routeId = "home"
        val home = mockk<NavBackStackEntry> { every { id } returns routeId }
        val observer = router.registerEntryObserver().also { it.update(ActiveNavigationEntry(routeId, null)) }
        val navigateToError = NavigateToErrorUseCase(router)
        val opened = mutableListOf<ErrorRoute>()
        val engine = mockk<Synchronizer>()
        val sync = SynchronizerError.Processor(mockk<ResponseException> { every { code } returns 503 })
        val generic = SynchronizerError.Setup(null)
        var authority: EngineFailure? = EngineFailure(engine, sync)
        var migrationUnavailable = false
        var beforeEligibility: suspend () -> Unit = {}
        var atDelivery: () -> Unit = {}
        backgroundScope.launch {
            router.observePipeline().collect { command ->
                val scoped = (assertIs<CustomNavigationCommand>(command).block(home) as? NavigationCommand.ForEntry)
                    ?: return@collect
                beforeEligibility()
                if (scoped.isStillAllowed()) {
                    atDelivery()
                    val forward = scoped.buildCommand() as? NavigationCommand.Forward
                    if (forward != null) opened += assertIs<ErrorRoute>(forward.routes.single())
                    scoped.acknowledge(forward != null)
                }
            }
        }
        val homeVM = vm(
            MutableStateFlow(null), messages = messages, router = router,
            sourceEntryId = routeId, currentFailure = { authority },
            navigateToError = navigateToError, migrationUnavailable = { migrationUnavailable },
        )
        try {
            collect(homeVM)
            fun tapBanner(
                error: SynchronizerError,
                afterTap: SynchronizerError?,
                beforeTap: ((EngineFailure) -> EngineFailure)? = null,
            ) {
                val observed = authority?.copy(failure = error) ?: EngineFailure(engine, error)
                authority = observed
                messages.value = HomeMessageData.Error(error, observed.episode)
                runCurrent()
                val active = beforeTap?.invoke(observed) ?: observed
                authority = active
                atDelivery = { authority = afterTap?.let { active.copy(failure = it) } }
                assertIs<WalletErrorMessageState>(homeVM.state.value?.message).onClick()
                runCurrent()
            }

            tapBanner(sync, generic)
            tapBanner(generic, null)
            assertEquals(0, opened.size)

            tapBanner(generic, generic)
            assertIs<ErrorBottomSheet>(opened.single())
            val genericArgs = assertIs<ErrorArgs.SyncError>(navigateToError.argsFor(opened.single()))
            assertSame(generic, genericArgs.synchronizerError)

            val latest = SynchronizerError.Processor(mockk<ResponseException> { every { code } returns 502 })
            tapBanner(sync, latest)
            assertIs<SyncErrorArgs>(opened.last())
            assertSame(latest, assertIs<ErrorArgs.SyncError>(navigateToError.argsFor(opened.last())).synchronizerError)

            tapBanner(sync, latest) { EngineFailure(engine, latest) }
            assertEquals(2, opened.size)

            tapBanner(sync, latest) { it.copy(failure = latest) }
            assertEquals(3, opened.size)
            assertIs<SyncErrorArgs>(opened.last())
            assertSame(latest, assertIs<ErrorArgs.SyncError>(navigateToError.argsFor(opened.last())).synchronizerError)

            val displayed = checkNotNull(authority).copy(failure = sync)
            authority = displayed
            messages.value = HomeMessageData.Error(sync, displayed.episode)
            runCurrent()
            val deliver = CompletableDeferred<Unit>()
            beforeEligibility = { deliver.await() }
            atDelivery = {}
            assertIs<WalletErrorMessageState>(homeVM.state.value?.message).onClick()
            runCurrent()
            authority = displayed.copy(failure = latest)
            messages.value = HomeMessageData.Error(latest, displayed.episode)
            runCurrent()
            deliver.complete(Unit)
            runCurrent()
            beforeEligibility = {}
            assertEquals(4, opened.size)
            assertSame(latest, assertIs<ErrorArgs.SyncError>(navigateToError.argsFor(opened.last())).synchronizerError)

            authority = null
            messages.value = HomeMessageData.Error(SynchronizerError.MigrationStateUnavailable)
            runCurrent()
            migrationUnavailable = true
            atDelivery = { migrationUnavailable = false }
            assertIs<WalletErrorMessageState>(homeVM.state.value?.message).onClick()
            runCurrent()
            assertEquals(4, opened.size)

            migrationUnavailable = true
            atDelivery = {}
            assertIs<WalletErrorMessageState>(homeVM.state.value?.message).onClick()
            runCurrent()
            val migrationArgs = assertIs<ErrorArgs.SyncError>(navigateToError.argsFor(opened.last()))
            assertSame(SynchronizerError.MigrationStateUnavailable, migrationArgs.synchronizerError)
        } finally {
            observer.close()
            homeVM.viewModelScope.cancel()
        }
    }

    @Test
    fun migrationHelpDoesNotReadTheUnrelatedShieldingPreference() = runTest {
        val account = zodl()
        val messages = MutableStateFlow<HomeMessageData?>(null)
        var shieldReads = 0
        val taps = mutableListOf<String>()
        val shielding = mockk<ShieldFundsFromMessageUseCase> {
            every { action(account, null, explainerOnly = true) } returns { taps += "explain" }
            every { action(account, null, explainerOnly = false) } returns { taps += "shield" }
        }
        val home = vm(
            MutableStateFlow(account),
            messages = messages,
            shieldInfo = flow {
                shieldReads++
                throw IOException("unreadable fixture preference")
            },
            shielding = shielding,
        )
        try {
            collect(home)
            messages.value = HomeMessageData.Error(SynchronizerError.MigrationStateUnavailable)
            runCurrent()

            assertIs<WalletErrorMessageState>(home.state.value?.message)
            assertEquals(0, shieldReads)

            messages.value = HomeMessageData.ShieldFunds(Zatoshi(1L), account)
            runCurrent()
            val shield = assertIs<ShieldFundsMessageState>(home.state.value?.message)
            assertNotNull(shield.onClick).invoke()
            shield.onButtonClick()
            runCurrent()
            assertEquals(listOf("explain", "shield"), taps)
            assertEquals(1, shieldReads)

            messages.value = HomeMessageData.Error(SynchronizerError.MigrationStateUnavailable)
            runCurrent()
            assertIs<WalletErrorMessageState>(home.state.value?.message)
        } finally {
            home.viewModelScope.cancel()
        }
    }

    @Test
    fun migrationHelpDoesNotWaitForAShieldingReadThatCannotCancelImmediately() = runTest {
        val account = zodl()
        val messages = MutableStateFlow<HomeMessageData?>(null)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val home = vm(MutableStateFlow(account), messages = messages, shieldInfo = flow {
            entered.complete(Unit)
            withContext(NonCancellable) { release.await() }
            emit(true)
        })
        try {
            collect(home)
            messages.value = HomeMessageData.ShieldFunds(Zatoshi(1L), account)
            entered.await()
            runCurrent()
            assertIs<ShieldFundsMessageState>(home.state.value?.message)

            messages.value = HomeMessageData.Error(SynchronizerError.MigrationStateUnavailable)
            runCurrent()
            assertIs<WalletErrorMessageState>(home.state.value?.message)
            assertFalse(release.isCompleted)
        } finally {
            release.complete(Unit)
            home.viewModelScope.cancel()
        }
    }

    private fun HomeState.buttons(): List<BigIconButtonState> =
        listOfNotNull(firstButton, secondButton, thirdButton, fourthButton)

    private fun StringResource.resourceId(): Int? = (this as? StringResource.ByResource)?.resource

    private fun vm(
        selectedAccount: MutableStateFlow<WalletAccount?>,
        navigateToSwap: NavigateToSwapUseCase = mockk(relaxed = true),
        messages: Flow<HomeMessageData?> = flowOf(null),
        router: NavigationRouter = mockk(relaxed = true),
        sourceEntryId: String? = null,
        currentFailure: () -> EngineFailure? = { null },
        restoreVisible: Flow<Boolean> = flowOf(false),
        navigateToError: NavigateToErrorUseCase = NavigateToErrorUseCase(router),
        migrationUnavailable: () -> Boolean = { false },
        shieldInfo: Flow<Boolean> = flowOf(false),
        shielding: ShieldFundsFromMessageUseCase = mockk(relaxed = true),
    ) = HomeVM(
        getHomeMessage =
            mockk<GetHomeMessageUseCase> {
                every { observe() } returns messages
                every { currentEngineFailure } answers { currentFailure() }
                every { migrationStateUnavailable } answers { migrationUnavailable() }
            },
        shieldFundsInfoProvider =
            mockk<ShieldFundsInfoProvider> {
                every { observe() } returns shieldInfo
            },
        isRestoreSuccessDialogVisible = mockk<IsRestoreSuccessDialogVisibleUseCase> {
            every { observe() } returns restoreVisible
        },
        navigationRouter = router,
        shieldFundsFromMessage = shielding,
        navigateToError = navigateToError,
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
                every { observe() } returns MutableStateFlow(null)
            },
        getSelectedWalletAccount =
            mockk<GetSelectedWalletAccountUseCase> {
                every { observe() } returns selectedAccount
            },
        sourceEntryId = sourceEntryId,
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
