package co.electriccoin.zcash.ui.screen.scan

import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class PaymentScanActionsTest {
    private val pending = slot<(NavBackStackEntry?) -> NavigationCommand?>()
    private val router = mockk<NavigationRouter> { every { custom(capture(pending)) } just Runs }
    private val entry = mockk<NavBackStackEntry> { every { id } returns "send" }
    private val other = mockk<NavBackStackEntry> { every { id } returns "other" }
    private val access = AppAccessSession().apply { unlock() }
    private val visit = ScreenVisit()
    private val actions = PaymentScanActions(router, entry.id, visit, access, access.grant.value)

    @Test
    fun delayedOpenRequiresOriginalVisitAndEntry() {
        actions.open(false)
        assertNull(pending.captured(other))
        val delivery = assertIs<NavigationCommand.FromEntry>(pending.captured(entry))
        assertNull(delivery.resolve(other))
        assertEquals(
            NavigationCommand.Forward(listOf(ScanArgs(ScanFlow.SEND, false, entry.id))),
            delivery.resolve(entry)
        )
        visit.end()
        assertNull(delivery.resolve(entry))
        actions.back()
        verify(exactly = 1) { router.custom(any()) }
    }

    @Test
    fun unlockingAgainCannotReviveBackOrOpen() {
        actions.back()
        val delivery = assertIs<NavigationCommand.FromEntry>(pending.captured(entry))
        access.lock()
        access.unlock()
        assertNull(delivery.resolve(entry))
        actions.open(true)
        verify(exactly = 1) { router.custom(any()) }
        PaymentScanActions(router, entry.id, visit, access, access.grant.value).back()
        val fresh = assertIs<NavigationCommand.FromEntry>(pending.captured(entry))
        assertEquals(NavigationCommand.Back, fresh.resolve(entry))
    }
}
