package co.electriccoin.zcash.ui.screen.addressbook

import androidx.lifecycle.ViewModelStore
import co.electriccoin.zcash.ui.common.model.AddressBookContact
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import co.electriccoin.zcash.ui.common.usecase.AccountIconFixtures
import co.electriccoin.zcash.ui.common.usecase.EditAccountFixtures
import co.electriccoin.zcash.ui.common.usecase.GetABContactsUseCase
import co.electriccoin.zcash.ui.common.usecase.GetWalletAccountsUseCase
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class SelectABRecipientVMTest {
    @Test
    fun pickerRechecksTheDisplayedContactWithAndWithoutWalletRows() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val store = ViewModelStore()
        try {
            val saved = EnhancedABContact(AddressBookContact("Ada", "old", Instant.fromEpochSeconds(1), null), null)
            val contacts = MutableStateFlow<List<EnhancedABContact>?>(listOf(saved))
            val payer = EditAccountFixtures.zodl()
            val target = EditAccountFixtures.viewOnly()
            val wallets = MutableStateFlow<List<WalletAccount>?>(listOf(payer, target))
            val vm = SelectABRecipientVM(
                mockk<GetABContactsUseCase> { every { observe(true) } returns contacts },
                mockk<GetWalletAccountsUseCase> { every { observe() } returns wallets },
                AccountIconFixtures.useCase(),
            )
            store.put("picker", vm)
            val chosen = mutableListOf<String>()
            val actions = PickerActions(chosen::add, {}, {}, {})
            val subscription = backgroundScope.launch(dispatcher) { vm.state.collect {} }
            val mixed = vm.render(vm.state.first { it.contacts != null }, actions)
            val (wallet, old) = mixed.items.filterIsInstance<AddressBookItem.Contact>()
            wallet.state.onClick()
            old.state.onClick()
            wallets.value = listOf(target)
            wallet.state.onClick()
            wallets.value = listOf(payer)
            wallet.state.onClick()
            val replacement = saved.copy(contact = saved.contact.copy(address = "new"))
            contacts.value = listOf(replacement)
            val updated = vm.state.first { it.contacts == listOf(replacement) && it.accounts?.size == 1 }
            val fresh = vm.render(updated, actions).items.single() as AddressBookItem.Contact
            old.state.onClick()
            fresh.state.onClick()
            contacts.value = null
            assertTrue(vm.render(vm.state.first { it.contacts == null }, actions).isLoading)
            fresh.state.onClick()
            assertEquals(listOf(target.unifiedAddress, "old", "new"), chosen)
            subscription.cancel()
        } finally {
            store.clear()
            Dispatchers.resetMain()
        }
    }
}
