package co.electriccoin.zcash.ui.screen.hotfix.enhancement

import cash.z.ecc.android.sdk.Synchronizer
import co.electriccoin.zcash.ui.NavigationOrigin
import co.electriccoin.zcash.ui.NavigationRouterImpl
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.WalletTransportAccess
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.usecase.FixEnhancementUseCase
import co.electriccoin.zcash.ui.design.util.stringRes
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain

@OptIn(ExperimentalCoroutinesApi::class)
class EnhancementHotfixVMTest {
    private val engine = mockk<Synchronizer>(relaxed = true)
    private val active = MutableStateFlow<Synchronizer?>(engine)
    private val provider = mockk<SynchronizerProvider> {
        every { synchronizer } returns active
        every { isCurrentSynchronizer(any()) } answers { firstArg<Synchronizer>() === active.value }
    }
    private val transport = WalletTransportAccess()
    private val access = AppAccessSession().apply { unlock() }
    private val accounts = mockk<co.electriccoin.zcash.ui.common.datasource.AccountDataSource>()
    private val fix = FixEnhancementUseCase(provider, access, WalletWriteAccess(), transport, accounts)
    private val router by lazy { NavigationRouterImpl() }
    private var current = true
    private val id = "ab".repeat(32)

    @BeforeTest
    fun setup() {
        Dispatchers.setMain(StandardTestDispatcher())
        router.origins.bindOrigin { NavigationOrigin("refresh") { current } }
    }

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun receiptRefreshRechecksTheSelectedAccountAndWalletGeneration() = runTest {
        val account = co.electriccoin.zcash.ui.common.usecase.EditAccountFixtures.zodl()
        val owner = co.electriccoin.zcash.ui.common.repository.TransactionNoteOwner(account.sdkAccount.accountUuid, 0L)
        every { accounts.allAccounts } returns MutableStateFlow(listOf(account))
        var selected = false
        io.mockk.coEvery { accounts.confirmSelection(account) } returns
            co.electriccoin.zcash.ui.common.datasource.ConfirmedAccountSelection { selected }
        kotlin.test.assertFailsWith<IllegalStateException> { fix.refreshReceipt(id, owner) { true } }
        selected = true
        kotlin.test.assertFailsWith<IllegalStateException> { fix.refreshReceipt(id, owner.copy(token = 1L)) { true } }
        verify(exactly = 0) { engine.enhanceTransaction(any()) }
        fix.refreshReceipt(id, owner) { true }
        verify(exactly = 1) { engine.enhanceTransaction(any()) }
    }

    @Test
    fun invalidEditedAndRepeatedRequestsNeverReachTheServerTwice() = runTest {
        val vm = EnhancementHotfixVM("refresh", router, fix)
        fun state() = vm.state.value
        for (bad in listOf("abcd", "g".repeat(64), id + "0")) {
            state().address.onValueChange(bad)
            assertFalse(state().button.isEnabled)
            assertEquals(stringRes(R.string.private_tx_invalid), state().info)
            state().button.onClick()
        }
        state().address.onValueChange(id)
        val stale = state().button
        state().address.onValueChange("  " + id.uppercase() + "  ")
        stale.onClick()
        runCurrent()
        verify(exactly = 0) { engine.enhanceTransaction(any()) }
        val button = state().button
        button.onClick()
        button.onClick()
        runCurrent()
        button.onClick()
        runCurrent()
        assertFalse(state().button.isEnabled)
        assertEquals(stringRes(R.string.private_tx_requested), state().info)
        verify(exactly = 1) { engine.enhanceTransaction(any()) }
    }

    @Test
    fun backSuppressesRequestsUntilTheNavigatorRefusesTheExit() = runTest {
        val vm = EnhancementHotfixVM("refresh", router, fix)
        vm.state.value.address.onValueChange(id)
        vm.state.value.onBack()
        vm.state.value.button.onClick()
        runCurrent()
        verify(exactly = 0) { engine.enhanceTransaction(any()) }
        advanceTimeBy(2_001)
        vm.state.value.button.onClick()
        runCurrent()
        verify(exactly = 1) { engine.enhanceTransaction(any()) }
    }

    @Test
    fun missingEngineDoesNotWaitForAReplacementAndFailuresAreSanitized() = runTest {
        active.value = null
        val vm = EnhancementHotfixVM("refresh", router, fix)
        vm.state.value.address.onValueChange(id)
        vm.state.value.button.onClick()
        runCurrent()
        assertEquals(stringRes(R.string.private_tx_failed), vm.state.value.info)
        coVerify(exactly = 0) { provider.getSynchronizer() }
        active.value = engine
        every { engine.enhanceTransaction(any()) } throws IllegalStateException(id)
        vm.state.value.button.onClick()
        runCurrent()
        assertEquals(stringRes(R.string.private_tx_failed), vm.state.value.info)
        assertTrue(vm.state.value.button.isEnabled)
        verify(exactly = 1) { engine.enhanceTransaction(any()) }
    }

    @Test
    fun transportWaitCannotOutliveTheEngineGrantOrVisit() = runTest {
        val replacement = mockk<Synchronizer>(relaxed = true)
        for (change in listOf<() -> Unit>(
            { active.value = replacement },
            { access.lock(); access.unlock() },
            { current = false },
        )) {
            val gate = CompletableDeferred<Unit>()
            launch { transport.changeModeIfIdle { gate.await(); true } }
            runCurrent()
            val vm = EnhancementHotfixVM("refresh", router, fix)
            vm.state.value.address.onValueChange(id)
            vm.state.value.button.onClick()
            runCurrent()
            assertTrue(vm.state.value.button.isLoading)
            change()
            gate.complete(Unit)
            runCurrent()
            assertFalse(vm.state.value.button.isLoading)
            active.value = engine
        }
        verify(exactly = 0) { engine.enhanceTransaction(any()) }
        verify(exactly = 0) { replacement.enhanceTransaction(any()) }
    }
}
