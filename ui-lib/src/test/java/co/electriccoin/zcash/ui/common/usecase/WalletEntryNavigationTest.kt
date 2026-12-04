package co.electriccoin.zcash.ui.common.usecase

import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.repository.ExchangeRateRepository
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import co.electriccoin.zcash.ui.screen.receive.ReceiveAddressType
import co.electriccoin.zcash.ui.screen.receive.ReceiveArgs
import co.electriccoin.zcash.ui.screen.request.RequestArgs
import co.electriccoin.zcash.ui.screen.send.Send
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class WalletEntryNavigationTest {
    private val entry = "home"
    private val current = mockk<NavBackStackEntry> { every { id } returns entry }
    private val selected = MutableStateFlow<List<WalletAccount>?>(null)
    private val commands = mutableListOf<NavigationCommand>()
    private val router = mockk<NavigationRouter> {
        every { custom(any()) } answers {
            val command = firstArg<(NavBackStackEntry?) -> NavigationCommand?>()(current) as? NavigationCommand.ForEntry
            if (command != null) {
                command.buildCommand()?.let { commands += it }
                command.acknowledge(true)
            }
        }
    }
    private val accounts = mockk<AccountDataSource> {
        every { allAccounts } returns selected
    }
    private val rates = mockk<ExchangeRateRepository> {
        every { state } returns MutableStateFlow(ExchangeRateState.OptedOut)
    }

    @Test
    fun delayedReceiveAndRequestKeepTheirOriginalVisit() = runTest {
        val receive = NavigateToReceiveUseCase(router, accounts)
        val request = NavigateToRequestShieldedUseCase(accounts, NavigateToRequestZecUseCase(router, rates))
        val address = CompletableDeferred<String>()
        val permissions = mutableListOf<() -> Boolean>()
        coEvery { accounts.requestNextShieldedAddress(canRotate = any()) } coAnswers {
            permissions += thirdArg<() -> Boolean>()
            address.await()
        }
        var allowed = true
        val pendingReceive = async { receive(entry) { allowed } }
        val pendingRequest = async { request(sourceEntryId = entry) { allowed } }
        runCurrent()
        assertTrue(commands.isEmpty())
        assertEquals(2, permissions.size)
        assertTrue(permissions.all { it() })
        allowed = false
        assertTrue(permissions.none { it() })
        address.complete("synthetic")
        pendingReceive.await()
        pendingRequest.await()
        assertTrue(commands.isEmpty())

        allowed = true
        receive(entry) { allowed }
        request(sourceEntryId = entry) { allowed }
        val expected = listOf<NavigationCommand>(
            NavigationCommand.Forward(listOf(ReceiveArgs)),
            NavigationCommand.Forward(listOf(RequestArgs(ReceiveAddressType.Unified.ordinal))),
        )
        assertEquals(expected, commands)
    }

    @Test
    fun delayedSendEligibilityCannotOpenOnAChangedAccount() = runTest {
        val original = EditAccountFixtures.zodl()
        val other = EditAccountFixtures.keystone(isSelected = true)
        selected.value = listOf(original)
        val result = CompletableDeferred<WalletAccount>()
        coEvery { accounts.getSelectedAccount() } coAnswers { result.await() }
        val send = NavigateToSendUseCase(router, rates, RejectIfSelectedAccountCannotSpendUseCase(
            accounts, NavigateToErrorUseCase(router),
        ), accounts)
        val pending = async { send(entry) }
        runCurrent()
        selected.value = listOf(other)
        result.complete(original)
        pending.await()
        assertTrue(commands.isEmpty())

        coEvery { accounts.getSelectedAccount() } returns other
        send(entry)
        assertEquals(listOf<NavigationCommand>(NavigationCommand.Forward(listOf(Send()))), commands)
    }
}
