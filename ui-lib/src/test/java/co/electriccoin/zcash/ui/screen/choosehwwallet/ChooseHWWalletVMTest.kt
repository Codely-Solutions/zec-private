package co.electriccoin.zcash.ui.screen.choosehwwallet

import androidx.navigation.NavBackStackEntry
import cash.z.ecc.android.sdk.model.Account
import cash.z.ecc.android.sdk.model.AccountUuid
import cash.z.ecc.android.sdk.model.Zip32AccountIndex
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.CustomNavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.NavigationRouterImpl
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.ledger.LedgerNavigator
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.usecase.GetWalletAccountsUseCase
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.connectkeystone.connect.ConnectKeystoneArgs
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The picker offers a vendor's card only while that vendor is unconnected, and each card routes to
 * that vendor's own connect flow.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChooseHWWalletVMTest {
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
    fun restoredPickerDoesNotOfferVendorsBeforeHydration() {
        val accounts = MutableStateFlow<List<WalletAccount>?>(null)
        val vm = vm(accounts)
        assertTrue(vm.state.value.isLoading)
        assertTrue(vm.state.value.cards.isEmpty())

        accounts.value = listOf(keystoneAccount())
        assertFalse(vm.state.value.isLoading)
        assertEquals(listOf(ChooseHWWalletTag.LEDGER_CARD), vm.state.value.cards.map { it.testTag })
    }

    @Test
    fun showsBothCardsWhenNoHWWalletIsConnected() {
        val vm = vm(accounts = emptyList())

        assertEquals(
            listOf(ChooseHWWalletTag.KEYSTONE_CARD, ChooseHWWalletTag.LEDGER_CARD),
            vm.state.value.cards
                .map { it.testTag }
        )
    }

    @Test
    fun hidesTheKeystoneCardOnceAKeystoneAccountExists() {
        val vm = vm(accounts = listOf(keystoneAccount()))

        assertEquals(
            listOf(ChooseHWWalletTag.LEDGER_CARD),
            vm.state.value.cards
                .map { it.testTag }
        )
    }

    @Test
    fun hidesTheLedgerCardOnceALedgerAccountExists() {
        val vm = vm(accounts = listOf(ledgerAccount()))

        assertEquals(
            listOf(ChooseHWWalletTag.KEYSTONE_CARD),
            vm.state.value.cards
                .map { it.testTag }
        )
    }

    @Test
    fun showsNoCardsOnceBothVendorsAreConnected() {
        val vm = vm(accounts = listOf(keystoneAccount(), ledgerAccount()))

        assertEquals(emptyList(), vm.state.value.cards)
    }

    @Test
    fun theHeaderAndEachPhotoCardFollowTheConnectHardwareWalletFrame() {
        val state = vm(accounts = emptyList()).state.value

        assertEquals(stringRes(R.string.chooseHWWallet_title), state.title)
        assertEquals(stringRes(R.string.chooseHWWallet_subtitle), state.subtitle)
        assertEquals(
            listOf(imageRes(R.drawable.img_hw_wallet_keystone), imageRes(R.drawable.img_hw_wallet_ledger)),
            state.cards.map { it.image }
        )
        assertEquals(
            listOf(stringRes(R.string.accounts_keystone), stringRes(R.string.accounts_ledger)),
            state.cards.map { it.contentDescription }
        )
    }

    @Test
    fun eachCardRoutesToItsVendorConnectFlow() {
        val navigationRouter = mockk<NavigationRouter>(relaxed = true)
        val ledgerNavigator = mockk<LedgerNavigator>(relaxed = true)
        val vm = vm(accounts = emptyList(), navigationRouter = navigationRouter, ledgerNavigator = ledgerNavigator)

        vm.state.value.cards
            .first { it.testTag == ChooseHWWalletTag.KEYSTONE_CARD }
            .onClick()
        vm.state.value.cards
            .first { it.testTag == ChooseHWWalletTag.LEDGER_CARD }
            .onClick()

        verify(exactly = 1) { navigationRouter.forward(ConnectKeystoneArgs) }
        coVerify(exactly = 1) { ledgerNavigator.forwardToConnect(null, any()) }
    }

    @Test
    fun staleKeystoneAndLedgerCardsCannotOpenTheConnectionFlow() {
        val accounts = MutableStateFlow<List<WalletAccount>?>(emptyList())
        val router = mockk<NavigationRouter>(relaxed = true)
        val ledger = mockk<LedgerNavigator>(relaxed = true)
        val cached = vm(accounts, router, ledger).state.value.cards
        accounts.value = listOf(keystoneAccount(), ledgerAccount())
        cached.forEach { it.onClick() }

        verify(exactly = 0) { router.forward(any()) }
        coVerify(exactly = 0) { ledger.forwardToConnect(any(), any()) }
    }

    @Test
    fun queuedConnectionRechecksVendorAtDelivery() = runTest {
        val accounts = MutableStateFlow<List<WalletAccount>?>(emptyList())
        val router = NavigationRouterImpl()
        val owner = router.registerEntryObserver()
        owner.update(ActiveNavigationEntry("picker", null))
        val entry = mockk<NavBackStackEntry> { every { id } returns "picker" }
        val commands = mutableListOf<CustomNavigationCommand>()
        backgroundScope.launch { router.observePipeline().collect { commands += it as CustomNavigationCommand } }
        val vm = vm(accounts, router, sourceEntryId = "picker")
        vm.state.value.cards.first().onClick()
        runCurrent()
        accounts.value = listOf(keystoneAccount())
        assertEquals(null, commands.single().block(entry))
        owner.close()
    }

    private fun vm(
        accounts: List<WalletAccount>?,
        navigationRouter: NavigationRouter = mockk(relaxed = true),
        ledgerNavigator: LedgerNavigator = mockk(relaxed = true),
    ): ChooseHWWalletVM = vm(MutableStateFlow(accounts), navigationRouter, ledgerNavigator)

    private fun vm(
        accounts: MutableStateFlow<List<WalletAccount>?>,
        navigationRouter: NavigationRouter = mockk(relaxed = true),
        ledgerNavigator: LedgerNavigator = mockk(relaxed = true),
        sourceEntryId: String? = null,
    ): ChooseHWWalletVM {
        val getWalletAccounts =
            mockk<GetWalletAccountsUseCase> {
                every { observe() } returns accounts
            }
        return ChooseHWWalletVM(
            getWalletAccounts = getWalletAccounts,
            navigationRouter = navigationRouter,
            ledgerNavigator = ledgerNavigator,
            sourceEntryId = sourceEntryId,
        )
    }

    private fun keystoneAccount() =
        KeystoneAccount(
            sdkAccount = sdkAccount,
            unifiedAddress = "u",
            transparentAddress = "t",
            orchardBalance = null,
            ironwoodBalance = null,
            transparentBalance = null,
            isSelected = false,
        )

    private fun ledgerAccount() =
        LedgerAccount(
            sdkAccount = sdkAccount,
            unifiedAddress = "u",
            transparentAddress = "t",
            orchardBalance = null,
            ironwoodBalance = null,
            transparentBalance = null,
            isSelected = false,
            deviceIdentity = null,
            zip32AccountIndex = Zip32AccountIndex.new(0L),
        )
}
