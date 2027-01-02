package co.electriccoin.zcash.ui.screen.qrcode

import androidx.navigation.NavBackStackEntry
import cash.z.ecc.android.sdk.model.Account
import cash.z.ecc.android.sdk.model.WalletAddress
import co.electriccoin.zcash.ui.BaseNavigationCommand
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccount
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.usecase.CopyToClipboardUseCase
import co.electriccoin.zcash.ui.common.usecase.ShareQRUseCase
import co.electriccoin.zcash.ui.common.viewonly.ViewOnlyContent
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.receive.ReceiveAddressType
import co.electriccoin.zcash.ui.util.CURRENCY_TICKER
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlin.reflect.KClass
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain

/**
 * The address QR screen: it shows the selected account's address of the requested type, shares that address
 * as a QR with the ZEC share texts and the centre icon matching the address kind, copies it to the clipboard,
 * titles a Keystone account's QR as Keystone and a view-only account's addresses with the view-only copy,
 * and offers a way back when the account lacks the requested address.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class QrCodeVMTest {
    private lateinit var dispatcher: TestDispatcher

    @BeforeTest
    fun setUp() {
        dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun unifiedAddressSharesAShieldedQrWithTheZecTexts() =
        runTest(dispatcher) {
            val shareQR = mockk<ShareQRUseCase>(relaxed = true)
            val vm = startedVm(addressType = ReceiveAddressType.Unified, shareQR = shareQR)

            val state = assertIs<QrCodeState.Prepared>(vm.state.value)
            assertIs<WalletAddress.Unified>(state.walletAddress)
            assertEquals(UNIFIED, state.walletAddress.address)

            state.onQrCodeShare(UNIFIED)
            advanceUntilIdle()

            coVerify(exactly = 1) {
                shareQR(
                    qrData = UNIFIED,
                    shareText = stringRes(R.string.qr_code_share_chooser_text, CURRENCY_TICKER),
                    sharePickerText = stringRes(R.string.qr_code_share_chooser_title, CURRENCY_TICKER),
                    filenamePrefix = "zcash_address_qr_",
                    centerIcon = R.drawable.ic_zec_qr_shielded,
                    isAllowed = any(),
                )
            }
        }

    @Test
    fun transparentAddressSharesWithTheTransparentIcon() =
        runTest(dispatcher) {
            val shareQR = mockk<ShareQRUseCase>(relaxed = true)
            val vm = startedVm(addressType = ReceiveAddressType.Transparent, shareQR = shareQR)

            val state = assertIs<QrCodeState.Prepared>(vm.state.value)
            assertIs<WalletAddress.Transparent>(state.walletAddress)

            state.onQrCodeShare(TRANSPARENT)
            advanceUntilIdle()

            coVerify(exactly = 1) {
                shareQR(
                    qrData = TRANSPARENT,
                    shareText = any(),
                    sharePickerText = any(),
                    filenamePrefix = any(),
                    centerIcon = R.drawable.ic_zec_qr_transparent,
                    isAllowed = any(),
                )
            }
        }

    @Test
    fun copyPutsTheAddressOnTheClipboard() =
        runTest(dispatcher) {
            val copyToClipboard = mockk<CopyToClipboardUseCase>(relaxed = true)
            val vm = startedVm(copyToClipboard = copyToClipboard)

            assertIs<QrCodeState.Prepared>(vm.state.value).onAddressCopy(UNIFIED)

            verify(exactly = 1) { copyToClipboard(UNIFIED) }
        }

    @Test
    fun keystoneAccountMarksTheQrAsKeystone() =
        runTest(dispatcher) {
            val zodl = startedVm(account = zashiAccount())
            val keystone = startedVm(account = keystoneAccount())

            assertEquals(
                stringRes(R.string.accounts_zashi_shieldedAddress),
                assertIs<QrCodeState.Prepared>(zodl.state.value).title
            )
            assertEquals(
                stringRes(R.string.accounts_keystone_shieldedAddress),
                assertIs<QrCodeState.Prepared>(keystone.state.value).title
            )
        }

    @Test
    fun hardwareQrKeepsTheReceiverNameForBothAddressTypes() = runTest(dispatcher) {
        val ledger = LedgerAccount(
            sdkAccount = mockk<Account>(relaxed = true),
            unifiedAddress = UNIFIED,
            transparentAddress = TRANSPARENT,
            orchardBalance = null,
            ironwoodBalance = null,
            transparentBalance = null,
            isSelected = true,
            deviceIdentity = null,
            zip32AccountIndex = null,
        )
        fun title(account: WalletAccount, type: ReceiveAddressType) =
            assertIs<QrCodeState.Prepared>(startedVm(account = account, addressType = type).state.value).title

        assertEquals(stringRes(R.string.accounts_ledger_shieldedAddress), title(ledger, ReceiveAddressType.Unified))
        assertEquals(
            stringRes(R.string.accounts_ledger_transparentAddress),
            title(ledger, ReceiveAddressType.Transparent)
        )
        assertEquals(
            stringRes(R.string.accounts_keystone_transparentAddress),
            title(keystoneAccount(), ReceiveAddressType.Transparent)
        )
    }

    @Test
    fun aViewOnlyAccountTitlesItsAddressesWithTheViewOnlyCopy() =
        runTest(dispatcher) {
            val viewOnlyContent =
                mockk<ViewOnlyContent> {
                    every { receiveShieldedTitle } returns VIEW_ONLY_SHIELDED
                    every { receiveNotice } returns stringRes("View only")
                    every { receiveTransparentTitle } returns VIEW_ONLY_TRANSPARENT
                }
            val original = viewOnlyAccount()
            val selection = MutableStateFlow<List<WalletAccount>?>(listOf(original))
            val shielded =
                startedVm(
                    selection = selection,
                    account = original,
                    addressType = ReceiveAddressType.Unified,
                    viewOnlyContent = viewOnlyContent
                )
            val transparent =
                startedVm(
                    account = viewOnlyAccount(),
                    addressType = ReceiveAddressType.Transparent,
                    viewOnlyContent = viewOnlyContent
                )

            fun notice(name: String) = stringRes(R.string.receive_named_notice, stringRes(name), stringRes("View only"))
            assertEquals(notice("Savings"), assertIs<QrCodeState.Prepared>(shielded.state.value).receiverNotice)
            assertEquals(notice("Savings"), assertIs<QrCodeState.Prepared>(transparent.state.value).receiverNotice)
            selection.value = listOf(original.copy(name = stringRes("Travel"), customName = "Travel"))
            advanceUntilIdle()
            assertEquals(notice("Travel"), assertIs<QrCodeState.Prepared>(shielded.state.value).receiverNotice)
            assertEquals(VIEW_ONLY_SHIELDED, assertIs<QrCodeState.Prepared>(shielded.state.value).title)
            assertEquals(VIEW_ONLY_TRANSPARENT, assertIs<QrCodeState.Prepared>(transparent.state.value).title)
        }

    @Test
    fun missingSaplingAddressDoesNotSubstituteAnotherReceiver() =
        runTest(dispatcher) {
            val vm = startedVm(account = keystoneAccount(), addressType = ReceiveAddressType.Sapling)

            assertIs<QrCodeState.Unavailable>(vm.state.value)
        }

    @Test
    fun backWhileUnavailableIsLimitedToTheDisplayedVisit() =
        runTest(dispatcher) {
            val router = FakeNavigationRouter()
            val vm = startedVm(account = keystoneAccount(), addressType = ReceiveAddressType.Sapling, router = router)
            val entry = mockk<NavBackStackEntry> { every { id } returns "address-qr" }
            val next = mockk<NavBackStackEntry> { every { id } returns "another-screen" }
            val visit = ScreenVisit()
            assertIs<QrCodeState.Unavailable>(vm.state.value)

            vm.onBack(entry.id, null)
            assertNull(router.pending)
            vm.onBack(entry.id, visit)
            val command = assertIs<NavigationCommand.FromEntry>(router.pending?.invoke(entry))
            assertEquals(NavigationCommand.Back, command.resolve(entry))
            assertNull(command.resolve(next))
            visit.end()
            assertNull(command.resolve(entry))
            router.pending = null
            vm.onBack(entry.id, visit)
            assertNull(router.pending)
            assertEquals(0, router.backCount)
        }

    @Test
    fun retainedQrCannotCopyOrShareAfterAccountOrVisitChanges() = runTest(dispatcher) {
        val selection = MutableStateFlow<List<WalletAccount>?>(listOf(zashiAccount()))
        val copy = mockk<CopyToClipboardUseCase>(relaxed = true)
        val share = mockk<ShareQRUseCase>(relaxed = true)
        val vm = startedVm(copyToClipboard = copy, shareQR = share, selection = selection)
        val old = assertIs<QrCodeState.Prepared>(vm.state.value)
        old.onAddressCopy("different")
        old.onQrCodeShare(UNIFIED)
        advanceUntilIdle()
        val guard = io.mockk.slot<() -> Boolean>()
        coVerify(exactly = 1) { share(UNIFIED, any(), any(), any(), any(), capture(guard)) }
        kotlin.test.assertTrue(guard.captured())
        val original = requireNotNull(selection.value).single() as ZodlAccount
        selection.value = listOf(original.copy(transparentBalance = cash.z.ecc.android.sdk.model.Zatoshi(42)))
        kotlin.test.assertTrue(guard.captured())
        advanceUntilIdle()
        kotlin.test.assertTrue(guard.captured())
        vm.visit.value?.end()
        kotlin.test.assertFalse(guard.captured())
        vm.visit.value = ScreenVisit()
        advanceUntilIdle()
        val renewed = assertIs<QrCodeState.Prepared>(vm.state.value)
        selection.value = listOf(original.copy(unifiedAddress = "rotated"))
        renewed.onAddressCopy(UNIFIED)
        advanceUntilIdle()
        selection.value = listOf(original)
        advanceUntilIdle()
        renewed.onQrCodeShare(UNIFIED)
        advanceUntilIdle()
        selection.value = null
        renewed.onAddressCopy(UNIFIED)
        renewed.onQrCodeShare(UNIFIED)
        advanceUntilIdle()
        assertIs<QrCodeState.Loading>(vm.state.value)
        verify(exactly = 0) { copy(any()) }
        coVerify(exactly = 1) { share(any(), any(), any(), any(), any(), any()) }
    }

    private fun zashiAccount() =
        ZodlAccount(
            sdkAccount = mockk<Account>(relaxed = true),
            unifiedAddress = UNIFIED,
            transparentAddress = TRANSPARENT,
            saplingAddress = "sapling",
            orchardBalance = null,
            saplingBalance = null,
            ironwoodBalance = null,
            transparentBalance = null,
            isSelected = true,
        )

    private fun keystoneAccount() =
        KeystoneAccount(
            sdkAccount = mockk<Account>(relaxed = true),
            unifiedAddress = UNIFIED,
            transparentAddress = TRANSPARENT,
            orchardBalance = null,
            ironwoodBalance = null,
            transparentBalance = null,
            isSelected = true,
        )

    private fun viewOnlyAccount() =
        ViewOnlyAccount(
            sdkAccount = mockk<Account>(relaxed = true),
            unifiedAddress = UNIFIED,
            transparentAddress = TRANSPARENT,
            orchardBalance = null,
            saplingBalance = null,
            ironwoodBalance = null,
            transparentBalance = null,
            isSelected = true,
            name = stringRes("Savings"),
            customName = "Savings",
            icon = 0,
        )

    private fun TestScope.startedVm(
        account: WalletAccount = zashiAccount(),
        addressType: ReceiveAddressType = ReceiveAddressType.Unified,
        copyToClipboard: CopyToClipboardUseCase = mockk(relaxed = true),
        shareQR: ShareQRUseCase = mockk(relaxed = true),
        router: FakeNavigationRouter = FakeNavigationRouter(),
        viewOnlyContent: ViewOnlyContent = mockk(relaxed = true),
        selection: MutableStateFlow<List<WalletAccount>?> = MutableStateFlow(listOf(account)),
    ): QrCodeVM {
        val accounts = mockk<AccountDataSource> {
            every { allAccounts } returns selection
            every { selectionRevision } returns 0L
        }
        val vm =
            QrCodeVM(
                accounts = accounts,
                access = AppAccessSession().apply { unlock() },
                wallet = WalletWriteAccess(),
                addressTypeOrdinal = addressType.ordinal,
                copyToClipboard = copyToClipboard,
                navigationRouter = router,
                shareQR = shareQR,
                viewOnlyContent = viewOnlyContent,
            )
        vm.visit.value = ScreenVisit()
        backgroundScope.launch { vm.state.collect { } }
        advanceUntilIdle()
        return vm
    }
}

private const val UNIFIED = "u1unifiedaddress"

private const val TRANSPARENT = "t1transparentaddress"

/**
 * Resource-backed texts: mockk cannot return the inline `StringResource.ByString` from a mocked
 * interface property.
 */
private val VIEW_ONLY_SHIELDED = StringResource.ByResource(resource = 11, args = emptyList())

private val VIEW_ONLY_TRANSPARENT = StringResource.ByResource(resource = 12, args = emptyList())

private class FakeNavigationRouter : NavigationRouter {
    var backCount = 0
        private set
    var pending: ((NavBackStackEntry?) -> NavigationCommand?)? = null
    val forwardedRoutes = mutableListOf<Any>()
    val replacedRoutes = mutableListOf<Any>()

    override fun forward(vararg routes: Any) {
        forwardedRoutes.addAll(routes)
    }

    override fun replace(vararg routes: Any) {
        replacedRoutes.addAll(routes)
    }

    override fun replaceAll(vararg routes: Any) = Unit

    override fun replaceFrom(route: KClass<*>, vararg routes: Any) = Unit

    override fun back() {
        backCount++
    }

    override fun backTo(route: KClass<*>) = Unit

    override fun custom(block: (NavBackStackEntry?) -> NavigationCommand?) {
        pending = block
    }

    override fun backToRoot() = Unit

    override fun observePipeline(): Flow<BaseNavigationCommand> = emptyFlow()
}
