package co.electriccoin.zcash.ui.screen.receive

import androidx.compose.ui.graphics.Color
import cash.z.ecc.android.sdk.model.AccountUuid
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.NavigationTargets
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.metadata.MetadataV3
import co.electriccoin.zcash.ui.common.usecase.AccountIconFixtures
import co.electriccoin.zcash.ui.common.usecase.AccountIconFixtures.PICKED
import co.electriccoin.zcash.ui.common.usecase.CopyToClipboardUseCase
import co.electriccoin.zcash.ui.common.usecase.EditAccountFixtures
import co.electriccoin.zcash.ui.common.usecase.NavigateToRequestZecUseCase
import co.electriccoin.zcash.ui.common.usecase.ObserveSelectedWalletAccountUseCase
import co.electriccoin.zcash.ui.common.viewonly.ViewOnlyContent
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.screen.receive.ReceiveAddressState.ColorMode
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The receive screen's address rows: a view-only account shows its coloured icon, the view-only
 * titles and the hardware-wallet style on its shielded address, while the Zodl account keeps the
 * ZEC icon even once it has a colour.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReceiveVMTest {
    private val allMetadata = MutableStateFlow<Map<AccountUuid, MetadataV3>>(emptyMap())

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun anOrchardOnlyViewingAccountHasNoTransparentReceiveAction() = runTest {
        val items = items(EditAccountFixtures.viewOnly().copy(transparentAddress = null))

        assertEquals(1, items.size)
        assertEquals(VIEW_ONLY_SHIELDED, items.single().title)
    }

    @Test
    fun aViewOnlyAccountReceivesWithItsColoredIconAndViewOnlyTitles() =
        runTest {
            allMetadata.value = mapOf(EditAccountFixtures.viewOnlyUuid to AccountIconFixtures.metadata(Color(PICKED)))

            val items = items(EditAccountFixtures.viewOnly())

            assertEquals(List(2) { AccountIconFixtures.viewOnlyIcon(Color(PICKED)) }, items.map { it.icon })
            assertEquals(listOf(VIEW_ONLY_SHIELDED, VIEW_ONLY_TRANSPARENT), items.map { it.title })
        }

    @Test
    fun theViewOnlyShieldedAddressUsesTheHardwareWalletStyleAndInfoIcon() =
        runTest {
            val (shielded, transparent) = items(EditAccountFixtures.viewOnly())

            assertEquals(ColorMode.HW_WALLET, shielded.colorMode)
            assertEquals(R.drawable.ic_receive_ks_shielded_info, shielded.infoIconButton.icon)
            assertEquals(ColorMode.DEFAULT, transparent.colorMode)
            assertEquals(R.drawable.ic_receive_zcash_info, transparent.infoIconButton.icon)
        }

    @Test
    fun theZodlAccountKeepsTheZecIconEvenWithAColor() =
        runTest {
            allMetadata.value = mapOf(EditAccountFixtures.zodlUuid to AccountIconFixtures.metadata(Color(PICKED)))

            val items = items(EditAccountFixtures.zodl())

            assertEquals(List(2) { imageRes(R.drawable.ic_zec_round_full) }, items.map { it.icon })
            assertEquals(ColorMode.ZASHI, items.first().colorMode)
        }

    @Test
    fun receiveActionsStayWithTheDisplayedAccountAndAddress() = runTest {
        val account = EditAccountFixtures.zodl().copy(unifiedAddress = "original")
        val selected = MutableStateFlow<WalletAccount?>(account)
        val clipboard = mockk<CopyToClipboardUseCase>(relaxed = true)
        val nav = mockk<NavigationRouter>(relaxed = true)
        val request = mockk<NavigateToRequestZecUseCase>(relaxed = true)
        val vm = receive(selected, clipboard, nav, request)
        val (original, transparent) = assertNotNull(vm.state.value.items)
        original.onCopyClicked()
        original.onQrClicked()
        transparent.onRequestClicked()
        verify(exactly = 1) { clipboard("original") }
        verify(exactly = 1) { nav.forward("${NavigationTargets.QR_CODE}/${ReceiveAddressType.Unified.ordinal}") }
        verify(exactly = 1) { request(ReceiveAddressType.Transparent.ordinal) }

        selected.value = account.copy(unifiedAddress = "rotated")
        original.onCopyClicked()
        val rotated = assertNotNull(vm.state.value.items).first()
        rotated.onCopyClicked()
        selected.value = EditAccountFixtures.viewOnly().copy(unifiedAddress = "rotated")
        rotated.onCopyClicked()
        selected.value = null
        assertTrue(vm.state.value.isLoading)
        rotated.onCopyClicked()
        verify(exactly = 1) { clipboard("original") }
        verify(exactly = 1) { clipboard("rotated") }
    }

    private fun TestScope.items(account: WalletAccount): List<ReceiveAddressState> =
        assertNotNull(receive(MutableStateFlow(account)).state.value.items)

    private fun TestScope.receive(
        selected: MutableStateFlow<WalletAccount?>,
        clipboard: CopyToClipboardUseCase = mockk(relaxed = true),
        nav: NavigationRouter = mockk(relaxed = true),
        request: NavigateToRequestZecUseCase = mockk(relaxed = true),
    ): ReceiveVM {
        val vm =
            ReceiveVM(
                observeSelectedWalletAccount =
                    mockk<ObserveSelectedWalletAccountUseCase> {
                        every { this@mockk.invoke() } returns selected
                    },
                copyToClipboard = clipboard,
                navigationRouter = nav,
                navigateToRequestZec = request,
                viewOnlyContent =
                    mockk<ViewOnlyContent> {
                        every { receiveShieldedTitle } returns VIEW_ONLY_SHIELDED
                        every { receiveTransparentTitle } returns VIEW_ONLY_TRANSPARENT
                    },
                observeAccountIcon = AccountIconFixtures.useCase(allMetadata),
            )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect { } }
        return vm
    }
}

/**
 * Resource-backed texts: mockk cannot return the inline `StringResource.ByString` from a mocked
 * interface property.
 */
private val VIEW_ONLY_SHIELDED = StringResource.ByResource(resource = 1, args = emptyList())

private val VIEW_ONLY_TRANSPARENT = StringResource.ByResource(resource = 2, args = emptyList())
