package co.electriccoin.zcash.ui

import co.electriccoin.zcash.ui.common.model.VKType
import co.electriccoin.zcash.ui.screen.error.ErrorArgs
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import co.electriccoin.zcash.ui.screen.receive.info.dismissReuseNotice
import co.electriccoin.zcash.ui.screen.exportvk.ExportVKArgs
import co.electriccoin.zcash.ui.screen.exportvk.detail.VKDetailArgs
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain

/**
 * The `replaceFrom` command the Full Viewing Key consent sheet relies on (MOB-1883): it reaches the pipeline
 * carrying both the route to pop back to and the routes to push in their original order, and the router's
 * half-second backoff only swallows a command identical to the one still in flight.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NavigationRouterImplTest {
    private lateinit var dispatcher: TestDispatcher

    @BeforeTest
    fun setUp() {
        dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun replaceFromEmitsTheCommandWithTheRouteAndTheRoutesInOrder() =
        runTest(dispatcher) {
            val router = NavigationRouterImpl()
            val commands = collectedCommands(router)

            router.replaceFrom(ExportVKArgs::class, VKDetailArgs(VKType.FULL))
            advanceUntilIdle()

            assertEquals(
                listOf(NavigationCommand.ReplaceFrom(ExportVKArgs::class, listOf(VKDetailArgs(VKType.FULL)))),
                commands
            )
        }

    @Test
    fun replaceFromWithDifferentRoutesIsNotDebounced() =
        runTest(dispatcher) {
            val router = NavigationRouterImpl()
            val commands = collectedCommands(router)

            router.replaceFrom(ExportVKArgs::class, VKDetailArgs(VKType.FULL))
            runCurrent()
            router.replaceFrom(ExportVKArgs::class, VKDetailArgs(VKType.INCOMING))
            runCurrent()
            router.replaceFrom(ExportVKArgs::class, VKDetailArgs(VKType.INCOMING))
            runCurrent()

            assertEquals(
                listOf(
                    NavigationCommand.ReplaceFrom(ExportVKArgs::class, listOf(VKDetailArgs(VKType.FULL))),
                    NavigationCommand.ReplaceFrom(ExportVKArgs::class, listOf(VKDetailArgs(VKType.INCOMING)))
                ),
                commands
            )
        }

    @Test
    fun releasesCapturedScreensAfterBackoffWithoutExpiringANewerRepeat() =
        runTest(dispatcher) {
            val pipeline = NavigationPipeline()
            val command = CustomNavigationCommand { NavigationCommand.Back }
            val delivered = mutableListOf<BaseNavigationCommand>()
            backgroundScope.launch { pipeline.observe().collect { delivered += it } }
            runCurrent()

            pipeline.offer(command)
            advanceTimeBy(200)
            pipeline.offer(NavigationCommand.Back)
            // A caller outside Main cannot replace the command ahead of its dispatched timer.
            assertSame(command, pipeline.lastNavCommand)
            advanceTimeBy(200)
            assertSame(NavigationCommand.Back, pipeline.lastNavCommand)
            pipeline.offer(command)
            advanceTimeBy(350)
            assertSame(command, pipeline.lastNavCommand)
            pipeline.offer(command)
            runCurrent()
            assertEquals(listOf(command, NavigationCommand.Back, command), delivered)

            advanceTimeBy(151)
            assertNull(pipeline.lastNavCommand)
            pipeline.offer(command)
            runCurrent()
            assertEquals(4, delivered.size)
        }

    @Test
    fun dismissingReuseNoticeAllowsImmediateBackFromTheRateSheet() = runTest(dispatcher) {
        val router = NavigationRouterImpl()
        val commands = collectedCommands(router)
        val notice = io.mockk.mockk<androidx.navigation.NavBackStackEntry>()
        val rates = io.mockk.mockk<androidx.navigation.NavBackStackEntry>()
        io.mockk.every { notice.id } returns "notice"
        io.mockk.every { rates.id } returns "rates"
        router.dismissReuseNotice(notice.id)
        runCurrent()
        val close = commands.single() as CustomNavigationCommand
        val admitted = close.block(notice) as NavigationCommand.FromEntry
        assertSame(NavigationCommand.Back, admitted.resolve(notice))
        assertNull(close.block(rates))
        assertNull(admitted.resolve(rates))
        router.back()
        runCurrent()
        assertSame(NavigationCommand.Back, commands[1])
    }

    @Test
    fun enrollmentResultWaitsThroughLockAndScannerAndReturnsOnlyToItsEntry() = runTest(dispatcher) {
        val router = NavigationRouterImpl()
        val visits = router.origins.enrollmentVisits
        val commands = mutableListOf<BaseNavigationCommand>()
        val entry = io.mockk.mockk<androidx.navigation.NavBackStackEntry>()
        io.mockk.every { entry.id } returns "enroll"
        for ((index, replace) in listOf(false, true).withIndex()) {
            visits.value = NavigationOrigin("enroll") { true }
            val result = EnrollmentReturn(router)
            visits.value = null
            val completion = launch { result.show("result", replace) }
            runCurrent()
            visits.value = NavigationOrigin("scanner") { true }
            runCurrent()
            assertEquals(index, commands.size)
            visits.value = NavigationOrigin("enroll") { true }
            runCurrent()
            // After unlocking the entry can resume before the host starts collecting commands.
            if (index == 0) {
                backgroundScope.launch { router.observePipeline().collect { commands += it } }
                runCurrent()
            }
            assertEquals(index + 1, commands.size)
            val delivery = (commands.last() as CustomNavigationCommand).block(entry) as NavigationCommand.FromEntry
            val expected = if (replace) NavigationCommand.ReplaceAll(listOf("result"))
                else NavigationCommand.Forward(listOf("result"))
            assertEquals(expected, delivery.resolve(entry))
            completion.join()
        }
    }

    @Test
    fun returnAfterRemovalRechecksTheEntryWhileTheKeyboardCloses() = runTest(dispatcher) {
        val router = NavigationRouterImpl()
        val visits = router.origins.enrollmentVisits
        val commands = collectedCommands(router)
        val entry = io.mockk.mockk<androidx.navigation.NavBackStackEntry>()
        io.mockk.every { entry.id } returns "remove"
        val back = NavigationCommand.BackTo(co.electriccoin.zcash.ui.screen.accountlist.AccountListArgs::class)
        visits.value = NavigationOrigin("remove") { true }
        val pending = launch { router.finishAccountRemoval("remove", back) }
        runCurrent()
        val first = (commands.single() as CustomNavigationCommand).block(entry) as NavigationCommand.FromEntry
        visits.value = NavigationOrigin("scanner") { true }
        assertNull(first.resolve(entry))
        advanceTimeBy(2500)
        assertEquals(1, commands.size)
        visits.value = NavigationOrigin("remove") { true }
        runCurrent()
        val second = (commands.last() as CustomNavigationCommand).block(entry) as NavigationCommand.FromEntry
        assertEquals(back, second.resolve(entry))
        pending.join()
        assertEquals(2, commands.size)
    }

    @Test
    fun removalFailureWaitsForUnlockWithoutReplacingAnotherScreensError() = runTest(dispatcher) {
        val router = NavigationRouterImpl()
        val errors = NavigateToErrorUseCase(router)
        val failure = ErrorArgs.General(IllegalStateException("Removal failed"))
        val visits = router.origins.enrollmentVisits
        visits.value = null
        val pending = launch { errors.removalFailed("remove", failure) }
        runCurrent()
        visits.value = NavigationOrigin("scanner") { true }
        val commands = collectedCommands(router)
        val other = ErrorArgs.General(IllegalStateException("Scan failed"))
        errors(other)
        runCurrent()
        val scan = (commands.single() as NavigationCommand.Forward).routes.single()
        assertSame(other, errors.take(scan))
        visits.value = NavigationOrigin("remove") { true }
        runCurrent()
        assertEquals(2, commands.size)
        val entry = io.mockk.mockk<androidx.navigation.NavBackStackEntry>()
        io.mockk.every { entry.id } returns "remove"
        val result = (commands.last() as CustomNavigationCommand).block(entry) as NavigationCommand.FromEntry
        val route = (result.resolve(entry) as NavigationCommand.Forward).routes.single()
        assertSame(failure, errors.take(route))
        assertNull(errors.take(route))
        pending.join()
    }

    private fun TestScope.collectedCommands(router: NavigationRouter): List<BaseNavigationCommand> {
        val commands = mutableListOf<BaseNavigationCommand>()
        backgroundScope.launch { router.observePipeline().collect { commands += it } }
        runCurrent()
        return commands
    }
}
