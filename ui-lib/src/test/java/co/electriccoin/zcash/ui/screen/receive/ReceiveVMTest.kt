package co.electriccoin.zcash.ui.screen.receive

import androidx.compose.ui.graphics.Color
import cash.z.ecc.android.sdk.model.AccountUuid
import co.electriccoin.zcash.receive.ReceiveAction
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.NavigationTargets
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.metadata.MetadataV3
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.usecase.AccountIconFixtures
import co.electriccoin.zcash.ui.common.usecase.AccountIconFixtures.PICKED
import co.electriccoin.zcash.ui.common.usecase.CopyToClipboardUseCase
import co.electriccoin.zcash.ui.common.usecase.EditAccountFixtures
import co.electriccoin.zcash.ui.common.usecase.NavigateToRequestZecUseCase
import co.electriccoin.zcash.ui.common.usecase.ObserveSelectedWalletAccountUseCase
import co.electriccoin.zcash.ui.common.viewonly.ViewOnlyContent
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.imageRes
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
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
import kotlin.test.assertIs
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
        val state = ready(receiveVm(flowOf(EditAccountFixtures.viewOnly().copy(transparentAddress = null))))

        assertTrue(state.addresses.rows().single().isShielded)
        assertEquals(VIEW_ONLY_SHIELDED, state.shieldedTitle)
    }

    @Test
    fun aViewOnlyAccountReceivesWithItsColoredIconAndViewOnlyTitles() =
        runTest {
            allMetadata.value = mapOf(EditAccountFixtures.viewOnlyUuid to AccountIconFixtures.metadata(Color(PICKED)))

            val state = ready(receiveVm(flowOf(EditAccountFixtures.viewOnly())))

            assertEquals(AccountIconFixtures.viewOnlyIcon(Color(PICKED)), state.icon)
            assertEquals(VIEW_ONLY_SHIELDED, state.shieldedTitle)
            assertEquals(VIEW_ONLY_TRANSPARENT, state.transparentTitle)
            assertFalse(state.isSoftwareAccount)
        }

    @Test
    fun theZodlAccountKeepsTheZecIconEvenWithAColor() =
        runTest {
            allMetadata.value = mapOf(EditAccountFixtures.zodlUuid to AccountIconFixtures.metadata(Color(PICKED)))

            val state = ready(receiveVm(flowOf(EditAccountFixtures.zodl())))

            assertEquals(imageRes(R.drawable.ic_zec_round_full), state.icon)
            assertTrue(state.isSoftwareAccount)
        }

    @Test
    fun rowActionsUseTheFullAddressAndExistingReceiverRoutes() = runTest {
        val account = EditAccountFixtures.zodl().copy(
            unifiedAddress = "original-shielded-address",
            transparentAddress = "original-transparent-address",
        )
        val clipboard = mockk<CopyToClipboardUseCase>(relaxed = true)
        val navigation = mockk<NavigationRouter>(relaxed = true)
        val request = mockk<NavigateToRequestZecUseCase>(relaxed = true)
        val vm = receiveVm(flowOf(account), clipboard = clipboard, navigation = navigation, request = request)
        val state = ready(vm)
        val (shielded, transparent) = state.addresses.rows()

        state.onAction(shielded, ReceiveAction.COPY)
        state.onAction(transparent, ReceiveAction.COPY)
        state.onAction(shielded, ReceiveAction.QR)
        state.onAction(transparent, ReceiveAction.EXPAND)
        val expanded = ready(vm)
        expanded.onAction(expanded.addresses.rows().last(), ReceiveAction.REQUEST)

        verify(exactly = 1) { clipboard(account.unifiedAddress) }
        verify(exactly = 0) { clipboard(transparent.address) }
        verify(exactly = 1) { navigation.forward("${NavigationTargets.QR_CODE}/${ReceiveAddressType.Unified.ordinal}") }
        verify(exactly = 1) { request(ReceiveAddressType.Transparent.ordinal) }
        assertTrue(expanded.addresses.rows().last().isExpanded)
    }

    @Test
    fun rotatedRowsAndReplacedAccessCannotNavigateOrCopy() = runTest {
        val original = EditAccountFixtures.zodl().copy(unifiedAddress = "original-address")
        val selected = MutableStateFlow<WalletAccount?>(original)
        val clipboard = mockk<CopyToClipboardUseCase>(relaxed = true)
        val navigation = mockk<NavigationRouter>(relaxed = true)
        val request = mockk<NavigateToRequestZecUseCase>(relaxed = true)
        val access = AppAccessSession().apply { unlock() }
        val vm = receiveVm(selected, clipboard = clipboard, navigation = navigation, request = request, access = access)
        val originalState = ready(vm)
        val originalRow = originalState.addresses.rows().first()

        selected.value = original.copy(unifiedAddress = "rotated-address")
        val rotatedState = ready(vm)
        val rotatedRow = rotatedState.addresses.rows().first()
        originalState.onAction(originalRow, ReceiveAction.QR)
        originalState.onAction(rotatedRow, ReceiveAction.COPY)

        selected.value = EditAccountFixtures.viewOnly().copy(unifiedAddress = rotatedRow.address)
        assertEquals(rotatedRow.address, ready(vm).addresses.rows().first().address)
        rotatedState.onAction(rotatedRow, ReceiveAction.QR)

        selected.value = original.copy(unifiedAddress = rotatedRow.address)
        access.lock()
        assertIs<ReceiveState.Loading>(vm.state.value)
        rotatedState.onAction(rotatedRow, ReceiveAction.COPY)
        access.unlock()
        rotatedState.onAction(rotatedRow, ReceiveAction.REQUEST)

        verify(exactly = 0) { clipboard(any()) }
        verify(exactly = 0) { navigation.forward(any<String>()) }
        verify(exactly = 0) { request(any()) }
    }

    @Test
    fun addressCopyRequiresTheForegroundReceiveEntry() = runTest {
        val entry = ActiveNavigationEntry("receive", null)
        val route = MutableStateFlow<ActiveNavigationEntry?>(entry)
        val router = mockk<NavigationRouter>(relaxed = true) {
            every { activeEntry } returns route
            every { pendingNavigation } returns null
        }
        val clipboard = mockk<CopyToClipboardUseCase>(relaxed = true)
        val account = EditAccountFixtures.zodl()
        val vm = receiveVm(flowOf(account), clipboard = clipboard, navigation = router, entryId = entry.id)
        val screen = ready(vm)
        val row = screen.addresses.rows().first()

        screen.onAction(row, ReceiveAction.COPY)
        route.value = entry.copy(hostResumed = false)
        screen.onAction(row, ReceiveAction.COPY)
        route.value = ActiveNavigationEntry("qr", null)
        screen.onAction(row, ReceiveAction.COPY)
        route.value = entry.copy(routeActivation = 2, foregroundActivation = 2)
        screen.onAction(row, ReceiveAction.COPY)
        screen.onAction(row, ReceiveAction.QR)
        verify(exactly = 1) { clipboard(row.address) }
        verify(exactly = 0) { router.custom(any()) }

        runCurrent()
        ready(vm).onAction(row, ReceiveAction.COPY)
        ready(vm).onAction(row, ReceiveAction.QR)
        verify(exactly = 2) { clipboard(row.address) }
        verify(exactly = 1) { router.custom(any()) }
    }

    @Test
    fun backWhileWaitingForTheAddressBelongsToTheDisplayedVisit() = runTest {
        val entry = ActiveNavigationEntry("receive", null, foregroundActivation = 1)
        val route = MutableStateFlow<ActiveNavigationEntry?>(entry)
        val router = mockk<NavigationRouter>(relaxed = true) { every { activeEntry } returns route }
        val vm = receiveVm(flowOf(null), navigation = router, entryId = entry.id)
        val first = assertIs<ReceiveState.Loading>(vm.state.value)

        route.value = entry.copy(foregroundActivation = 2)
        runCurrent()
        first.onBack()
        runCurrent()
        verify(exactly = 0) { router.custom(any()) }

        assertIs<ReceiveState.Loading>(vm.state.value).onBack()
        runCurrent()
        verify(exactly = 1) { router.custom(any()) }
    }

    @Test
    fun aResetCannotReplayOrCopyThePreviousWalletAddress() = runTest {
        val prior = EditAccountFixtures.zodl().copy(unifiedAddress = "original-address")
        val next = prior.copy(unifiedAddress = "new-address")
        val selected = MutableStateFlow<WalletAccount?>(prior)
        val ownership = WalletWriteAccess()
        val clipboard = mockk<CopyToClipboardUseCase>(relaxed = true)
        val vm = receiveVm(selected, ownership, clipboard)
        val previous = ready(vm)
        val previousRow = previous.addresses.rows().first()
        previous.onAction(previousRow, ReceiveAction.COPY)

        ownership.beginReset()
        selected.value = null
        assertIs<ReceiveState.Loading>(vm.state.value)
        previous.onAction(previousRow, ReceiveAction.COPY)

        ownership.finishReset()
        ownership.replaceWallet {}
        assertIs<ReceiveState.Loading>(vm.state.value)
        selected.value = next
        previous.onAction(previousRow, ReceiveAction.COPY)
        val current = ready(vm)
        current.onAction(current.addresses.rows().first(), ReceiveAction.COPY)
        verify(exactly = 1) { clipboard("original-address") }
        verify(exactly = 1) { clipboard("new-address") }
    }

    private fun ready(vm: ReceiveVM): ReceiveState.Ready = assertIs<ReceiveState.Ready>(vm.state.value)

    private fun TestScope.receiveVm(
        selected: Flow<WalletAccount?>,
        ownership: WalletWriteAccess = WalletWriteAccess(),
        clipboard: CopyToClipboardUseCase = mockk(relaxed = true),
        navigation: NavigationRouter = mockk(relaxed = true),
        request: NavigateToRequestZecUseCase = mockk(relaxed = true),
        access: AppAccessSession = AppAccessSession().apply { unlock() },
        entryId: String? = null,
    ): ReceiveVM {
        val vm =
            ReceiveVM(
                observeSelectedWalletAccount =
                    mockk<ObserveSelectedWalletAccountUseCase> {
                        every { this@mockk() } returns selected
                    },
                copyToClipboard = clipboard,
                navigationRouter = navigation,
                navigateToRequestZec = request,
                viewOnlyContent =
                    mockk<ViewOnlyContent> {
                        every { receiveShieldedTitle } returns VIEW_ONLY_SHIELDED
                        every { receiveTransparentTitle } returns VIEW_ONLY_TRANSPARENT
                    },
                observeAccountIcon = AccountIconFixtures.useCase(allMetadata),
                appAccessSession = access,
                walletWriteAccess = ownership,
                sourceEntryId = entryId,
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
