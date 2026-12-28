package co.electriccoin.zcash.ui.screen.swap.ab

import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.AddressBookContact
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import co.electriccoin.zcash.ui.common.usecase.GetABContactsUseCase
import co.electriccoin.zcash.ui.common.usecase.GetABSwapContactsUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToScanGenericAddressUseCase
import co.electriccoin.zcash.ui.common.usecase.PickerVisit
import co.electriccoin.zcash.ui.common.usecase.ScanResult
import co.electriccoin.zcash.ui.screen.addressbook.AddressBookItem
import co.electriccoin.zcash.ui.screen.addressbook.AddressBookVM
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain

@OptIn(ExperimentalCoroutinesApi::class)
class SelectSwapABRecipientVMTest {
    private val visit = PickerVisit("picker") { true }
    private val navigation = mockk<NavigationRouter>(relaxed = true)
    private val scan = mockk<NavigateToScanGenericAddressUseCase>()

    @BeforeTest
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun scannedContactReplacesScannerAndPreservesNetwork() = runTest {
        val address = "1BoatSLRHtKNngkdXEeobR76b53LETtpyT"
        val route = slot<(ScanResult) -> Any>()
        coEvery { scan.openContact(capture(route)) } returns Unit
        val vm = viewModel()

        vm.render(emptyList(), visit).scanButton.onClick()
        runCurrent()

        assertEquals(
            AddSwapABContactArgs(address = address, network = "btc"),
            route.captured(ScanResult(address, null))
        )
        verify(exactly = 0) { navigation.replace(any()) }
        verify(exactly = 0) { navigation.forward(ofType<AddSwapABContactArgs>()) }
    }

    @Test
    fun scannedPaymentRequestKeepsRequiredFieldsForValidation() = runTest {
        val raw = "zcash:decoded-address?memo=public-test-memo"
        val route = slot<(ScanResult) -> Any>()
        coEvery { scan.openContact(capture(route)) } returns Unit
        val vm = viewModel()

        vm.render(emptyList(), visit).scanButton.onClick()
        runCurrent()

        assertEquals(
            AddSwapABContactArgs(address = raw, network = "btc"),
            route.captured(ScanResult("decoded-address", null, rawInput = raw))
        )
    }

    @Test
    fun manualEntryPushesContactFormAndPreservesPicker() {
        val vm = viewModel()

        val commands = mutableListOf<(NavBackStackEntry?) -> NavigationCommand?>()
        every { navigation.custom(capture(commands)) } returns Unit
        val entry = mockk<NavBackStackEntry> { every { id } returns "picker" }
        var live = true
        val old = vm.render(emptyList(), PickerVisit("picker") { live })
        old.manualButton.onClick()
        val pending = assertIs<NavigationCommand.FromEntry>(commands.single()(entry))
        live = false
        old.manualButton.onClick()
        assertEquals(1, commands.size)
        assertNull(pending.resolve(entry))
        vm.render(emptyList(), visit).manualButton.onClick()
        val fresh = assertIs<NavigationCommand.FromEntry>(commands.last()(entry))
        assertEquals(
            NavigationCommand.Forward(listOf(AddSwapABContactArgs(address = null, network = "btc"))),
            fresh.resolve(entry),
        )
        verify(exactly = 0) { navigation.replace(ofType<AddSwapABContactArgs>()) }
    }

    @Test
    fun cancelledScanLeavesNavigationToScannerOwner() = runTest {
        coEvery { scan.openContact(any()) } returns Unit
        val vm = viewModel()

        vm.render(emptyList(), visit).scanButton.onClick()
        runCurrent()

        verify(exactly = 0) { navigation.replace(any()) }
        verify(exactly = 0) { navigation.forward(any()) }
    }

    @Test
    fun addressBookChecksAddEditAndBackAtDelivery() = runTest {
        val source = MutableStateFlow<List<EnhancedABContact>?>(emptyList())
        val contacts = mockk<GetABContactsUseCase> {
            every { observe(false) } returns source
        }
        val vm = AddressBookVM(contacts, navigation, scan)
        val entry = mockk<NavBackStackEntry> { every { id } returns "picker" }
        val other = mockk<NavBackStackEntry> { every { id } returns "covered" }
        val command = slot<(NavBackStackEntry?) -> NavigationCommand?>()
        every { navigation.custom(capture(command)) } returns Unit
        val contact = AddressBookContact("Alice", "test", Instant.fromEpochMilliseconds(0), null)
        val rows = listOf(EnhancedABContact(contact, null))
        source.value = rows
        backgroundScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { vm.contacts.collect {} }
        vm.contacts.first { it == rows }
        var live = true
        val old = vm.render(rows, PickerVisit("picker") { live })
        val edit = (old.items.single() as AddressBookItem.Contact).state.onClick
        val actions = listOf(old.manualButton.onClick, edit, old.onBack)
        val queued = actions.map { click ->
            click()
            assertNull(command.captured(other))
            assertIs<NavigationCommand.FromEntry>(command.captured(entry))
        }
        source.value = emptyList()
        vm.contacts.first { it?.isEmpty() == true }
        assertNull(queued[1].resolve(entry))
        live = false
        queued.forEach { assertNull(it.resolve(entry)) }
        actions.forEach { it() }
        verify(exactly = 3) { navigation.custom(any()) }
        vm.render(rows, visit).onBack()
        val fresh = assertIs<NavigationCommand.FromEntry>(command.captured(entry))
        assertEquals(NavigationCommand.Back, fresh.resolve(entry))
    }

    private fun viewModel(): SelectSwapABRecipientVM {
        val contacts = mockk<GetABSwapContactsUseCase> {
            every { observe() } returns MutableStateFlow<List<EnhancedABContact>?>(emptyList())
        }
        return SelectSwapABRecipientVM(
            getAddressBookSwapContacts = contacts,
            args = SelectABSwapRecipientArgs(network = "btc"),
            navigateToSelectSwapRecipient = mockk(relaxed = true),
            navigationRouter = navigation,
            navigateToScanAddress = scan,
        )
    }
}
