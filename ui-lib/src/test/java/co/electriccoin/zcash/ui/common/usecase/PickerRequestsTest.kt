package co.electriccoin.zcash.ui.common.usecase

import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.NavigationOrigin
import co.electriccoin.zcash.ui.NavigationCommand
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

internal fun pickerTestOrigins() = co.electriccoin.zcash.ui.NavigationOrigins().apply {
    bindOrigin { NavigationOrigin("caller") { true } }
}

internal fun resolvePickerCommand(block: (NavBackStackEntry?) -> NavigationCommand?): List<Any> {
    val entry = mockk<NavBackStackEntry>()
    every { entry.id } returns "caller"
    val command = block(entry) as NavigationCommand.FromEntry
    return (command.resolve(entry) as NavigationCommand.Forward).routes
}

class PickerRequestsTest {
    @Test
    fun droppedOpenExpiresAndLateNavigationIsRejected() = runTest {
        val router = mockk<NavigationRouter>()
        every { router.origins } returns pickerTestOrigins()
        val pending = io.mockk.slot<(NavBackStackEntry?) -> NavigationCommand?>()
        every { router.custom(capture(pending)) } returns Unit
        val requests = PickerRequests<String>(router)
        assertEquals(null, requests.open("id", "picker"))
        val entry = mockk<NavBackStackEntry>()
        every { entry.id } returns "caller"
        assertEquals(null, pending.captured(entry))
        requests.attach("id") { error("expired") }
        requests.finish("id", "obsolete")
    }

    @Test
    fun missingOriginRejectsSecondOpen() = runTest {
        val router = mockk<NavigationRouter>()
        every { router.origins } returns null
        assertEquals(null, PickerRequests<String>(router).open("id", "picker"))
        verify(exactly = 0) { router.custom(any()) }
    }

    @Test
    fun staleCallbacksAndUnsuccessfulPopsCannotDeliverAChoice() = runTest {
        val router = mockk<NavigationRouter>(relaxed = true)
        val requests = PickerRequests<String>(router)
        every { router.origins } returns pickerTestOrigins()
        every { router.custom(any()) } answers { resolvePickerCommand(firstArg()) }
        val result = async(start = CoroutineStart.UNDISPATCHED) { requests.open("id", "picker") }
        var active = true
        var pops = 0
        val stale = PickerVisit("picker") { active }.guard { requests.finish("id", "old") }
        val detach = requests.attach("id") { error("detached") }
        requests.attach("id") { ++pops == 2 }
        detach()
        active = false
        stale()
        requests.finish("other", null)
        assertEquals(0, pops)
        requests.finish("id", "refused")
        assertTrue(result.isActive)
        requests.finish("id", "accepted")
        requests.finish("id", null)
        assertEquals("accepted", result.await())
        assertEquals(2, pops)
        verify(exactly = 0) { router.back() }
    }

    @Test
    fun restoredOrphanClosesOnlyWhenItIsOnTop() {
        val controller = mockk<NavController>()
        val entry = mockk<NavBackStackEntry>()
        every { controller.currentBackStackEntry } returnsMany listOf(null, entry)
        every { controller.popBackStack() } returns true
        assertFalse(controller.dismissOrphan(entry))
        assertTrue(controller.dismissOrphan(entry))
        verify(exactly = 1) { controller.popBackStack() }
    }

    @Test
    fun restoredOrCancelledRequestCannotPop() = runTest {
        val router = mockk<NavigationRouter>(relaxed = true)
        val requests = PickerRequests<String>(router)
        every { router.origins } returns pickerTestOrigins()
        every { router.custom(any()) } answers { resolvePickerCommand(firstArg()) }
        val result = async(start = CoroutineStart.UNDISPATCHED) { requests.open("id", "picker") }
        result.cancel()
        result.join()
        requests.attach("id") { error("no caller") }
        requests.finish("id", "obsolete")
    }

    @Test
    fun returnRequiresOriginalTopAndActualCallerAfterPop() {
        val controller = mockk<NavController>()
        val entry = mockk<NavBackStackEntry>()
        val owner = mockk<NavBackStackEntry>()
        val other = mockk<NavBackStackEntry>()
        var top = other
        every { controller.currentBackStackEntry } answers { top }
        every { controller.previousBackStackEntry } returns owner
        assertFalse(controller.returnFromPicker(entry, owner))
        top = entry
        assertFalse(controller.returnFromPicker(entry, other))
        verify(exactly = 0) { controller.popBackStack() }
        every { controller.popBackStack() } answers { top = other; true }
        assertFalse(controller.returnFromPicker(entry, owner))
        top = entry
        every { controller.popBackStack() } answers { top = owner; true }
        assertTrue(controller.returnFromPicker(entry, owner))
    }
}
