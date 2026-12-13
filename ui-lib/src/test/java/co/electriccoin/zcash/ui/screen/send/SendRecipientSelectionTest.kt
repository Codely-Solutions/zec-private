package co.electriccoin.zcash.ui.screen.send

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavBackStackEntry
import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.type.AddressType
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.AddressBookContact
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.repository.AddressBookRepository
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import co.electriccoin.zcash.ui.common.usecase.GetABContactsUseCase
import co.electriccoin.zcash.ui.common.usecase.GetWalletAccountsUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToSelectRecipientUseCase
import co.electriccoin.zcash.ui.common.usecase.ObserveAccountIconUseCase
import co.electriccoin.zcash.ui.common.usecase.ObserveContactByAddressUseCase
import co.electriccoin.zcash.ui.common.usecase.PrefillSendData
import co.electriccoin.zcash.ui.common.usecase.PrefillSendUseCase
import co.electriccoin.zcash.ui.common.usecase.PreparePaymentReviewUseCase
import co.electriccoin.zcash.ui.common.usecase.ValidateAddressUseCase
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.stringResByAddress
import co.electriccoin.zcash.ui.screen.addressbook.ADDRESS_MAX_LENGTH
import co.electriccoin.zcash.ui.screen.addressbook.AddressBookItem
import co.electriccoin.zcash.ui.screen.addressbook.SelectABRecipientArgs
import co.electriccoin.zcash.ui.screen.addressbook.SelectABRecipientVM
import co.electriccoin.zcash.ui.screen.contact.AddZashiABContactArgs
import co.electriccoin.zcash.ui.screen.send.model.RecipientAddressState
import co.electriccoin.zcash.ui.screen.send.model.SendAddressBookState.Mode
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class SendRecipientSelectionTest {
    @BeforeTest
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun contactAndWalletRowsReturnOnlyToTheOwningSendForm() = runTest {
        val contact = EnhancedABContact(
            AddressBookContact("Saved recipient", "synthetic-contact", Instant.fromEpochSeconds(0), chain = null),
            blockchain = null,
        )
        val ownAddress = "synthetic-selected-account"
        val oldAddress = "synthetic-old-wallet-recipient"
        val newAddress = "synthetic-new-wallet-recipient-".repeat(8)
        val accounts = MutableStateFlow<List<WalletAccount>?>(
            listOf(account("Sending wallet", ownAddress, selected = true), account("Old wallet", oldAddress))
        )
        val accountDataSource = mockk<AccountDataSource> { every { allAccounts } returns accounts }
        val addressBook = mockk<AddressBookRepository> {
            every { contacts } returns flowOf(listOf(contact))
            every { observeContactByAddress(any()) } answers {
                val address = firstArg<String>()
                flowOf(contact.takeIf { it.address == address })
            }
        }
        val synchronizer = mockk<Synchronizer> {
            coEvery { validateAddress(contact.address) } returns AddressType.Transparent
            coEvery { validateAddress(newAddress) } returns AddressType.Unified
        }
        val synchronizerProvider = mockk<SynchronizerProvider> {
            coEvery { getSynchronizer() } returns synchronizer
        }
        val navigator = TestNavigator()
        val router = navigator.router
        val getWalletAccounts = GetWalletAccountsUseCase(accountDataSource)
        val prefill = PrefillSendUseCase()
        var allowed = true
        val paymentReview = mockk<PreparePaymentReviewUseCase> {
            every { captureWalletOwner() } returns { allowed }
        }
        val send = SendViewModel(
            sendEntryId = "fixture-send",
            exchangeRateRepository = mockk(relaxed = true),
            observeContactByAddress = ObserveContactByAddressUseCase(addressBook),
            createProposal = mockk(),
            observeWalletAccounts = getWalletAccounts,
            navigateToSelectRecipient = NavigateToSelectRecipientUseCase(router),
            navigationRouter = router,
            savedStateHandle = SavedStateHandle(),
            validateAddress = ValidateAddressUseCase(synchronizerProvider),
        )
        val originalRoute = SelectABRecipientArgs("fixture-send")
        val restoredRoute = Json.decodeFromString(
            SelectABRecipientArgs.serializer(), Json.encodeToString(SelectABRecipientArgs.serializer(), originalRoute)
        )
        val picker = SelectABRecipientVM(
            args = restoredRoute,
            entryId = "picker",
            getAddressBookContacts = GetABContactsUseCase(addressBook),
            getWalletAccountsUseCase = getWalletAccounts,
            prefillSend = prefill,
            preparePaymentReview = paymentReview,
            navigationRouter = router,
            observeAccountIcon = mockk<ObserveAccountIconUseCase> {
                every { observeAll() } returns flowOf(emptyMap())
                every { iconOf(any(), any<WalletAccount>()) } returns imageRes("W")
            },
        )

        try {
            send.sendAddressBookState.value.onButtonClick()
            navigator.entry = "covered-send"
            navigator.entry = "fixture-send"
            runCurrent()
            assertEquals(emptyList(), navigator.actions)

            send.sendAddressBookState.value.onButtonClick()
            runCurrent()
            assertEquals(listOf(restoredRoute), (navigator.actions.single() as NavigationCommand.Forward).routes)

            val initial = picker.state.first { !it.isLoading }.items.filterIsInstance<AddressBookItem.Contact>()
            assertEquals(listOf(stringRes("Old wallet"), stringRes(contact.name)), initial.map { it.state.name })
            navigator.entry = "covered-picker"
            initial.last().state.onClick()
            runCurrent()
            assertEquals(1, navigator.actions.size)
            assertNull(withTimeoutOrNull(1) { prefill.observe("fixture-send", null).first() })

            navigator.entry = "picker"
            val pickerState = picker.state.value
            initial.last().state.onClick()
            pickerState.manualButton.onClick()
            pickerState.scanButton.onClick()
            pickerState.onBack()
            navigator.entry = "covered-picker"
            navigator.entry = "picker"
            runCurrent()
            assertEquals(1, navigator.actions.size)
            assertNull(withTimeoutOrNull(1) { prefill.observe("fixture-send", null).first() })

            initial.last().state.onClick()
            allowed = false
            runCurrent()
            assertEquals(1, navigator.actions.size)
            assertNull(withTimeoutOrNull(1) { prefill.observe("fixture-send", null).first() })

            allowed = true
            initial.last().state.onClick()
            runCurrent()
            assertNull(withTimeoutOrNull(1) { prefill.observe("other-send", null).first() })
            val pickedContact = prefill.observe("fixture-send", null).first() as PrefillSendData.RecipientOnly
            send.validateRecipient(pickedContact.address)
            val contactRecipient = send.recipientAddressState.first { it.type != null }
            assertEquals(RecipientAddressState.new(contact.address, AddressType.Transparent), contactRecipient)
            assertEquals(NavigationCommand.Back, navigator.actions.last())

            navigator.entry = "fixture-send"
            send.sendAddressBookState.value.onButtonClick()
            runCurrent()
            navigator.entry = "picker"
            accounts.value = listOf(
                account("Old wallet", oldAddress, selected = true),
                account("New wallet", newAddress),
            )
            val updated = picker.state.first { state ->
                state.items.filterIsInstance<AddressBookItem.Contact>().any { it.state.name == stringRes("New wallet") }
            }.items.filterIsInstance<AddressBookItem.Contact>()
            assertEquals(listOf(stringRes("New wallet"), stringRes(contact.name)), updated.map { it.state.name })
            assertEquals(stringResByAddress(newAddress.take(ADDRESS_MAX_LENGTH) + "..."), updated.first().state.address)
            updated.first().state.onClick()
            runCurrent()
            assertNull(withTimeoutOrNull(1) { prefill.observe("other-send", null).first() })
            val pickedWallet = prefill.observe("fixture-send", null).first() as PrefillSendData.RecipientOnly
            send.validateRecipient(pickedWallet.address)
            val walletRecipient = send.recipientAddressState.first { it.type != null }
            assertEquals(RecipientAddressState.new(newAddress, AddressType.Unified), walletRecipient)
            assertEquals(2, navigator.actions.count { it == NavigationCommand.Back })
            assertEquals(2, navigator.actions.filterIsInstance<NavigationCommand.Forward>().size)
            verify(exactly = 0) { router.back() }
            coVerify(exactly = 1) { synchronizer.validateAddress(contact.address) }
            coVerify(exactly = 1) { synchronizer.validateAddress(newAddress) }
            coVerify(exactly = 0) { synchronizer.validateAddress(oldAddress) }
        } finally {
            picker.viewModelScope.cancel()
            send.viewModelScope.cancel()
        }
    }

    @Test
    fun addContactBelongsToTheCurrentRecipientAndVerifiedContacts() = runTest {
        val contacts = MutableStateFlow<List<EnhancedABContact>?>(emptyList())
        val addressBook = mockk<AddressBookRepository> { every { this@mockk.contacts } returns contacts }
        val accounts = mockk<GetWalletAccountsUseCase> {
            every { observe() } returns MutableStateFlow<List<WalletAccount>?>(listOf(account("Wallet", "own-address")))
        }
        val navigator = TestNavigator()
        val send = SendViewModel(
            sendEntryId = "fixture-send",
            exchangeRateRepository = mockk(relaxed = true),
            observeContactByAddress = ObserveContactByAddressUseCase(addressBook),
            createProposal = mockk(),
            observeWalletAccounts = accounts,
            navigateToSelectRecipient = NavigateToSelectRecipientUseCase(navigator.router),
            navigationRouter = navigator.router,
            savedStateHandle = SavedStateHandle(),
            validateAddress = mockk(),
        )
        backgroundScope.launch { send.sendAddressBookState.collect {} }
        try {
            send.onRecipientAddressChanged(RecipientAddressState.new("first-address", AddressType.Unified))
            runCurrent()
            val first = send.sendAddressBookState.value
            assertEquals(Mode.ADD_TO_ADDRESS_BOOK, first.mode)

            send.onRecipientAddressChanged(RecipientAddressState.new("second-address", AddressType.Unified))
            first.onButtonClick()
            runCurrent()
            assertEquals(emptyList<NavigationCommand>(), navigator.actions)

            val second = send.sendAddressBookState.value
            assertEquals(Mode.ADD_TO_ADDRESS_BOOK, second.mode)
            contacts.value = null
            runCurrent()
            assertEquals(Mode.PICK_FROM_ADDRESS_BOOK, send.sendAddressBookState.value.mode)
            second.onButtonClick()
            runCurrent()
            assertEquals(emptyList<NavigationCommand>(), navigator.actions)

            contacts.value = emptyList()
            runCurrent()
            send.sendAddressBookState.value.onButtonClick()
            navigator.entry = "covered-send"
            navigator.entry = "fixture-send"
            runCurrent()
            assertEquals(emptyList(), navigator.actions)

            send.sendAddressBookState.value.onButtonClick()
            runCurrent()
            val addSecondAddress = NavigationCommand.Forward(listOf(AddZashiABContactArgs("second-address")))
            assertEquals(listOf<NavigationCommand>(addSecondAddress), navigator.actions)
        } finally {
            send.viewModelScope.cancel()
        }
    }

    private class TestNavigator {
        private val visit = MutableStateFlow<ActiveNavigationEntry?>(ActiveNavigationEntry("fixture-send", null))
        var entry: String
            get() = checkNotNull(visit.value).id
            set(value) {
                val current = checkNotNull(visit.value)
                if (value != current.id) {
                    visit.value = current.copy(id = value, foregroundActivation = current.foregroundActivation + 1)
                }
            }
        val actions = mutableListOf<NavigationCommand>()
        val router = mockk<NavigationRouter>(relaxed = true) {
            every { activeEntry } returns visit
            every { custom(any()) } answers {
                val active = mockk<NavBackStackEntry> { every { id } returns entry }
                val command = firstArg<(NavBackStackEntry?) -> NavigationCommand?>()(active)
                    as? NavigationCommand.ForEntry
                if (command != null) {
                    val action = if (command.isStillAllowed()) command.buildCommand() else null
                    action?.let(actions::add)
                    command.acknowledge(action != null)
                }
            }
        }
    }

    private fun account(label: String, address: String, selected: Boolean = false): WalletAccount = mockk {
        every { name } returns stringRes(label)
        every { unifiedAddress } returns address
        every { isSelected } returns selected
    }
}
