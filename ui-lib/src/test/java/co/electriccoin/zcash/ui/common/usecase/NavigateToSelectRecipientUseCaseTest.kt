package co.electriccoin.zcash.ui.common.usecase

import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.screen.addressbook.SelectABRecipientArgs
import co.electriccoin.zcash.ui.screen.contact.AddZashiABContactArgs
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class NavigateToSelectRecipientUseCaseTest {
    @Test
    fun bothActionsRequireTheOriginalEntryAndCurrentRecipientAtDelivery() {
        val router = mockk<NavigationRouter>()
        val callback = slot<(NavBackStackEntry?) -> NavigationCommand?>()
        every { router.custom(capture(callback)) } returns Unit
        val entry = mockk<NavBackStackEntry> { every { id } returns "send" }
        val other = mockk<NavBackStackEntry> { every { id } returns "other" }
        for (address in listOf(null, "recipient")) {
            var current = true
            NavigateToSelectRecipientUseCase(router)("send", { current }, address)
            assertNull(callback.captured.invoke(other))
            val command = callback.captured.invoke(entry) as NavigationCommand.FromEntry
            val expected = if (address == null) SelectABRecipientArgs else AddZashiABContactArgs(address)
            assertEquals(NavigationCommand.Forward(listOf(expected)), command.resolve(entry))
            assertNull(command.resolve(other))
            current = false
            assertNull(command.resolve(entry))
            assertNull(callback.captured.invoke(entry))
        }
    }
}
