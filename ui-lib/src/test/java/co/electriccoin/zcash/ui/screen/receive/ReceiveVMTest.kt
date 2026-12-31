package co.electriccoin.zcash.ui.screen.receive

import androidx.compose.ui.graphics.Color
import androidx.navigation.NavBackStackEntry
import cash.z.ecc.android.sdk.model.AccountUuid
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.NavigationTargets
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.metadata.MetadataV3
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.repository.ExchangeRateRepository
import co.electriccoin.zcash.ui.common.usecase.AccountIconFixtures
import co.electriccoin.zcash.ui.common.usecase.AccountIconFixtures.PICKED
import co.electriccoin.zcash.ui.common.usecase.CopyToClipboardUseCase
import co.electriccoin.zcash.ui.common.usecase.EditAccountFixtures
import co.electriccoin.zcash.ui.common.usecase.NavigateToRequestZecUseCase
import co.electriccoin.zcash.ui.common.viewonly.ViewOnlyContent
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.receive.ReceiveAddressState.ColorMode
import co.electriccoin.zcash.ui.screen.receive.info.ShieldedAddressInfoArgs
import co.electriccoin.zcash.ui.screen.request.RequestArgs
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain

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
        val account = EditAccountFixtures.viewOnly().copy(transparentAddress = null)
        val state = receive(MutableStateFlow(account)).states(ENTRY_ID, ScreenVisit()).first { !it.isLoading }
        assertEquals(
            stringRes(R.string.receive_named_notice, account.name, stringRes("View only")),
            state.receiverNotice,
        )
        val items = assertNotNull(state.items)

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
    fun publicAddressChoiceDoesNotFollowReentryRelockOrAnAccountSwitch() = runTest {
        val original = EditAccountFixtures.zodl()
        val selected = MutableStateFlow<WalletAccount?>(original)
        val access = AppAccessSession().apply { unlock() }
        val clipboard = mockk<CopyToClipboardUseCase>(relaxed = true)
        var version = 0L
        val vm = receive(selected, clipboard, grant = access, revision = { version })
        val visit = ScreenVisit()
        suspend fun rows(entry: String = ENTRY_ID) =
            assertNotNull(vm.states(entry, visit).first { !it.isLoading }.items)
        val transparent = rows()[1]
        transparent.onClick()
        assertTrue(rows()[1].isExpanded)
        assertTrue(rows("new-entry")[0].isExpanded)
        version++
        selected.value = EditAccountFixtures.viewOnly()
        assertTrue(rows()[0].isExpanded)
        version++
        selected.value = original
        transparent.onClick()
        transparent.onCopyClicked()
        verify(exactly = 0) { clipboard(any()) }
        assertTrue(rows()[0].isExpanded)
        rows()[1].onClick()
        assertTrue(rows()[1].isExpanded)
        access.lock()
        access.unlock()
        assertTrue(rows()[0].isExpanded)
    }

    @Test
    fun receiveActionsStayWithTheDisplayedAccountAndAddress() = runTest {
        val account = EditAccountFixtures.zodl().copy(unifiedAddress = "original")
        val selected = MutableStateFlow<WalletAccount?>(account)
        val clipboard = mockk<CopyToClipboardUseCase>(relaxed = true)
        val nav = mockk<NavigationRouter>(relaxed = true)
        val pending = pendingNavigation(nav)
        val vm = receive(selected, clipboard, nav)
        val states = vm.states(ENTRY_ID, ScreenVisit()).stateIn(
            backgroundScope,
            SharingStarted.Eagerly,
            vm.loading(ENTRY_ID, null),
        )
        val (original, transparent) = assertNotNull(states.first { !it.isLoading }.items)
        original.onCopyClicked()
        original.onQrClicked()
        val qr = assertIs<NavigationCommand.FromEntry>(pending.captured(entry))
        val qrRoute = "${NavigationTargets.QR_CODE}/${ReceiveAddressType.Unified.ordinal}"
        assertEquals(NavigationCommand.Forward(listOf(qrRoute)), qr.resolve(entry))
        transparent.onRequestClicked()
        val request = assertIs<NavigationCommand.FromEntry>(pending.captured(entry))
        val transparentRequest = RequestArgs(ReceiveAddressType.Transparent.ordinal)
        assertEquals(NavigationCommand.Forward(listOf(transparentRequest)), request.resolve(entry))
        verify(exactly = 1) { clipboard("original") }

        selected.value = account.copy(unifiedAddress = "rotated")
        original.onCopyClicked()
        val rotatedState = states.first { displayed ->
            displayed.items?.firstOrNull()?.let { row -> row !== original } == true
        }
        val rotated = assertNotNull(rotatedState.items).first()
        assertNull(qr.resolve(entry))
        rotated.onCopyClicked()
        selected.value = EditAccountFixtures.viewOnly().copy(unifiedAddress = "rotated")
        rotated.onCopyClicked()
        selected.value = null
        assertTrue(states.first { it.isLoading }.isLoading)
        rotated.onCopyClicked()
        verify(exactly = 1) { clipboard("original") }
        verify(exactly = 1) { clipboard("rotated") }
    }

    @Test
    fun displayedActionsStopAtPauseAndHelpResolvesOnlyForTheOriginalEntry() = runTest {
        val clipboard = mockk<CopyToClipboardUseCase>(relaxed = true)
        val nav = mockk<NavigationRouter>(relaxed = true)
        val pending = pendingNavigation(nav)
        val vm = receive(MutableStateFlow(EditAccountFixtures.zodl()), clipboard, nav)
        val visit = ScreenVisit()
        val screen = vm.states(ENTRY_ID, visit).first { !it.isLoading }
        val row = assertNotNull(screen.items).first()
        row.infoIconButton.onClick()
        val help = assertIs<NavigationCommand.FromEntry>(pending.captured(entry))
        assertEquals(NavigationCommand.Forward(listOf(ShieldedAddressInfoArgs)), help.resolve(entry))
        assertNull(help.resolve(mockk { every { id } returns "other" }))

        visit.end()
        row.onCopyClicked()
        row.onQrClicked()
        row.onRequestClicked()
        row.infoIconButton.onClick()
        screen.onBack()
        assertNull(help.resolve(entry))
        verify(exactly = 0) { clipboard(any()) }
        verify(exactly = 1) { nav.custom(any()) }

        vm.loading(ENTRY_ID, ScreenVisit()).onBack()
        val back = assertIs<NavigationCommand.FromEntry>(pending.captured(entry))
        assertEquals(NavigationCommand.Back, back.resolve(entry))
    }

    @Test
    fun relockAndResetRevokeTheDisplayedAddressActions() = runTest {
        val clipboard = mockk<CopyToClipboardUseCase>(relaxed = true)
        val nav = mockk<NavigationRouter>(relaxed = true)
        val pending = pendingNavigation(nav)
        val grant = AppAccessSession().apply { unlock() }
        val wallet = WalletWriteAccess()
        val vm = receive(MutableStateFlow(EditAccountFixtures.zodl()), clipboard, nav, grant, wallet)
        val visit = ScreenVisit()
        val row = assertNotNull(vm.states(ENTRY_ID, visit).first { !it.isLoading }.items).first()
        row.onQrClicked()
        val qr = assertIs<NavigationCommand.FromEntry>(pending.captured(entry))
        grant.lock()
        grant.unlock()
        row.onCopyClicked()
        assertNull(qr.resolve(entry))

        val fresh = assertNotNull(vm.states(ENTRY_ID, visit).first { !it.isLoading }.items).first()
        wallet.beginReset()
        fresh.onCopyClicked()
        fresh.onRequestClicked()
        fresh.infoIconButton.onClick()
        verify(exactly = 0) { clipboard(any()) }
        verify(exactly = 1) { nav.custom(any()) }
    }

    private val entry = mockk<NavBackStackEntry> { every { id } returns ENTRY_ID }

    private fun pendingNavigation(nav: NavigationRouter) = slot<(NavBackStackEntry?) -> NavigationCommand?>().also {
        every { nav.custom(capture(it)) } returns Unit
    }

    private suspend fun items(account: WalletAccount): List<ReceiveAddressState> =
        assertNotNull(receive(MutableStateFlow(account)).states(ENTRY_ID, ScreenVisit()).first { !it.isLoading }.items)

    private fun receive(
        selected: MutableStateFlow<WalletAccount?>,
        clipboard: CopyToClipboardUseCase = mockk(relaxed = true),
        nav: NavigationRouter = mockk(relaxed = true),
        grant: AppAccessSession = AppAccessSession().apply { unlock() },
        wallet: WalletWriteAccess = WalletWriteAccess(),
        revision: () -> Long = { 0L },
    ): ReceiveVM {
        val exchange = mockk<ExchangeRateRepository> {
            every { state } returns MutableStateFlow<ExchangeRateState>(ExchangeRateState.OptedOut)
        }
        return ReceiveVM(
                accounts = mockk<AccountDataSource> {
                    every { selectedAccount } returns selected
                    every { allAccounts.value } answers { listOfNotNull(selected.value) }
                    every { selectionRevision } answers { revision() }
                },
                copyToClipboard = clipboard,
                navigationRouter = nav,
                navigateToRequestZec = NavigateToRequestZecUseCase(nav, exchange),
                viewOnlyContent =
                    mockk<ViewOnlyContent> {
                        every { receiveShieldedTitle } returns VIEW_ONLY_SHIELDED
                        every { receiveNotice } returns stringRes("View only")
                        every { receiveTransparentTitle } returns VIEW_ONLY_TRANSPARENT
                    },
                observeAccountIcon = AccountIconFixtures.useCase(allMetadata),
                appAccess = grant,
                walletAccess = wallet,
            )
    }
}

/**
 * Resource-backed texts: mockk cannot return the inline `StringResource.ByString` from a mocked
 * interface property.
 */
private const val ENTRY_ID = "receive"

private val VIEW_ONLY_SHIELDED = StringResource.ByResource(resource = 1, args = emptyList())

private val VIEW_ONLY_TRANSPARENT = StringResource.ByResource(resource = 2, args = emptyList())
