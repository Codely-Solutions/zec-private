package co.electriccoin.zcash.ui.screen.send

import androidx.lifecycle.SavedStateHandle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import co.electriccoin.zcash.ui.screen.addressbook.returnRecipient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.type.AddressType
import co.electriccoin.zcash.ui.common.usecase.NavigateToSelectRecipientUseCase
import co.electriccoin.zcash.ui.common.usecase.PaymentReviewOrigin
import co.electriccoin.zcash.ui.screen.send.model.RecipientAddressState
import co.electriccoin.zcash.ui.screen.send.model.SendAddressBookState
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class SendRecipientActionTest {
    @Test
    fun pickerOnlyReturnsToItsOwnFormAfterASuccessfulPop() {
        val picker = mockk<NavBackStackEntry>()
        val owner = mockk<NavBackStackEntry>()
        val other = mockk<NavBackStackEntry>()
        val controller = mockk<NavController>()
        val delivered = mutableListOf<String>()
        var current = picker
        every { controller.currentBackStackEntry } answers { current }
        every { controller.previousBackStackEntry } returns owner
        every { controller.popBackStack() } returns false
        returnRecipient(controller, picker, other, "wrong") { delivered += it }
        verify(exactly = 0) { controller.popBackStack() }
        returnRecipient(controller, picker, owner, "failed") { delivered += it }
        every { controller.popBackStack() } answers {
            current = owner
            true
        }
        returnRecipient(controller, picker, owner, "selected") { delivered += it }
        returnRecipient(controller, picker, owner, "stale") { delivered += it }
        assertEquals(listOf("selected"), delivered)
    }

    @Test
    fun delayedLookupAndValidationCannotAddThePreviousAddress() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val navigate = mockk<NavigateToSelectRecipientUseCase>(relaxed = true)
        val full = CompletableDeferred<AddressType>()
        val scan = CompletableDeferred<AddressType>()
        val saved = SavedStateHandle()
        fun create(handle: SavedStateHandle) = SendViewModel(
            savedStateHandle = handle,
            exchangeRateRepository = mockk(relaxed = true),
            observeContactByAddress = mockk {
                every { this@mockk.invoke(any()) } returns flowOf(null)
                every { this@mockk.invoke("pending") } returns emptyFlow()
            },
            createProposal = mockk(),
            observeWalletAccounts = mockk { every { require() } returns flowOf(emptyList()) },
            navigateToSelectRecipient = navigate,
            validateAddress = mockk {
                coEvery { this@mockk.invoke(any()) } coAnswers { awaitCancellation() }
                coEvery { this@mockk.invoke("full") } coAnswers { full.await() }
                coEvery { this@mockk.invoke("scan") } coAnswers { scan.await() }
            }
        )
        val vm = create(saved)
        try {
            val route = Send("original", cash.z.ecc.sdk.model.AddressType.UNIFIED)
            vm.initializeRecipient(route)
            backgroundScope.launch { vm.sendAddressBookState.collect {} }
            runCurrent()
            val origin = PaymentReviewOrigin("send", mockk()) { true }
            val old = vm.bindAddressBook(vm.sendAddressBookState.value) { origin }
            assertEquals(SendAddressBookState.Mode.ADD_TO_ADDRESS_BOOK, old.mode)
            val delayed = async { vm.acceptPrefill("full", wholeDraft = true) }
            runCurrent()
            vm.onAmountOrMemoEdited()
            full.complete(AddressType.Unified)
            assertNull(delayed.await())
            val staleScan = async { vm.acceptPrefill("scan") }
            runCurrent()
            vm.editRecipient("pending")
            scan.complete(AddressType.Unified)
            assertNull(staleScan.await())
            assertNull(vm.acceptPrefill("scan", permits = { false }))
            vm.initializeRecipient(route)
            runCurrent()
            assertEquals("pending", vm.recipientAddressState.value.address)
            assertNull(vm.recipientAddressState.value.type)
            val restored = create(SavedStateHandle(saved.keys().associateWith { saved.get<String>(it) }))
            try {
                restored.initializeRecipient(route)
                assertEquals("pending", restored.recipientAddressState.value.address)
                assertNull(restored.recipientAddressState.value.type)
            } finally {
                restored.viewModelScope.cancel()
            }
            old.onButtonClick()
            verify(exactly = 0) { navigate(any(), any(), any()) }
            vm.onRecipientAddressChanged(RecipientAddressState.new("new", AddressType.Unified))
            runCurrent()
            old.onButtonClick()
            vm.bindAddressBook(vm.sendAddressBookState.value) { origin }.onButtonClick()
            verify(exactly = 1) { navigate("send", any(), "new") }
            verify(exactly = 0) { navigate(any(), any(), "original") }

            val oversized = "x".repeat(500_000)
            vm.editRecipient(oversized)
            assertEquals(oversized, vm.recipientAddressState.value.address)
            val reopened = create(SavedStateHandle(saved.keys().associateWith { saved.get<String>(it) }))
            try {
                reopened.initializeRecipient(route)
                assertEquals("", reopened.recipientAddressState.value.address)
            } finally {
                reopened.viewModelScope.cancel()
            }
        } finally {
            vm.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }
}
