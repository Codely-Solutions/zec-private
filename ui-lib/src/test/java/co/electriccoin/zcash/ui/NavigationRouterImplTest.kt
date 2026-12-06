package co.electriccoin.zcash.ui

import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.VKType
import co.electriccoin.zcash.ui.screen.exportvk.ExportVKArgs
import co.electriccoin.zcash.ui.screen.exportvk.detail.VKDetailArgs
import co.electriccoin.zcash.ui.screen.redeemgift.ScanGiftCardArgs
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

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
            val detail = VKDetailArgs(VKType.FULL, "full-review")

            router.replaceFrom(ExportVKArgs::class, detail)
            advanceUntilIdle()

            assertEquals(
                listOf(NavigationCommand.ReplaceFrom(ExportVKArgs::class, listOf(detail))),
                commands
            )
        }

    @Test
    fun replaceFromWithDifferentRoutesIsNotDebounced() =
        runTest(dispatcher) {
            val router = NavigationRouterImpl()
            val commands = collectedCommands(router)
            val full = VKDetailArgs(VKType.FULL, "full-review")
            val incoming = VKDetailArgs(VKType.INCOMING, "incoming-review")

            router.replaceFrom(ExportVKArgs::class, full)
            runCurrent()
            router.replaceFrom(ExportVKArgs::class, incoming)
            runCurrent()
            router.replaceFrom(ExportVKArgs::class, incoming)
            runCurrent()

            assertEquals(
                listOf(
                    NavigationCommand.ReplaceFrom(ExportVKArgs::class, listOf(full)),
                    NavigationCommand.ReplaceFrom(ExportVKArgs::class, listOf(incoming)),
                ),
                commands
            )
        }

    @Test
    fun scopedBackWaitsForABusyReceiverAndAcknowledgesItsOriginalEntry() = runTest(dispatcher) {
        val router = NavigationRouterImpl()
        val oldEntry = mockk<NavBackStackEntry> { every { id } returns "birthday-picker" }
        val busy = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        backgroundScope.launch {
            router.observePipeline().collect { command ->
                when (command) {
                    is NavigationCommand.Forward -> {
                        busy.complete(Unit)
                        release.await()
                    }
                    is CustomNavigationCommand -> {
                        val scoped = assertIs<NavigationCommand.ForEntry>(command.block(oldEntry))
                        assertTrue(scoped.isStillAllowed())
                        assertEquals(NavigationCommand.Back, scoped.buildCommand())
                        scoped.acknowledge(true)
                    }
                    else -> error("Unexpected navigation")
                }
            }
        }
        runCurrent()
        router.forward(TestMigrationProgress)
        busy.await()
        val back = async { router.commitFrom(oldEntry.id) { NavigationCommand.Back } }
        runCurrent()
        assertFalse(back.isCompleted)

        release.complete(Unit)
        assertTrue(back.await())
    }

    @Test
    fun lockedWalletDropsOldCallbacksButRetainsAnExplicitLaunchRequest() =
        runTest(dispatcher) {
            val session = AppAccessSession()
            val launchNavigation = LaunchNavigationRequests()
            val router = NavigationRouterImpl()
            val requestedProgress = NavigationCommand.ReplaceAll(listOf(TestMigrationProgress))
            val delivered = mutableListOf<NavigationCommand>()
            val authorized = { session.permits(session.grant.value) }

            router.forward(ExportVKArgs)
            runCurrent()
            val notice = launchNavigation.beginMigrationProgress("owner")
            val pending = "owner"
            assertEquals(pending, launchNavigation.migrationNoticeToSave?.ownerKey)
            assertEquals(pending, launchNavigation.pendingMigrationLookup?.ownerKey)
            launchNavigation.deliver(walletReady = true, hasAppAccess = { true }) { command, _ ->
                delivered.add(command)
            }
            assertTrue(delivered.isEmpty())

            launchNavigation.finishMigrationProgress(notice, requestedProgress)
            assertEquals(null, launchNavigation.pendingMigrationLookup)
            assertEquals(pending, launchNavigation.migrationNoticeToSave?.ownerKey)
            launchNavigation.deliver(walletReady = true, hasAppAccess = authorized) { command, _ ->
                delivered.add(command)
            }
            assertTrue(delivered.isEmpty())

            session.unlock()
            val genericCallbacks = collectedCommands(router)
            launchNavigation.deliver(walletReady = false, hasAppAccess = authorized) { command, _ ->
                delivered.add(command)
            }
            assertTrue(delivered.isEmpty())
            repeat(2) {
                launchNavigation.deliver(walletReady = true, hasAppAccess = authorized) { command, _ ->
                    delivered.add(command)
                }
            }

            assertEquals(listOf<NavigationCommand>(requestedProgress), delivered)
            assertTrue(genericCallbacks.isEmpty())
        }

    @Test
    fun interruptedExplicitLaunchIsSavedUntilConfirmedDelivery() = runTest(dispatcher) {
        val requests = LaunchNavigationRequests()
        val delivered = mutableListOf<NavigationCommand>()
        val waitingForKeyboard = CompletableDeferred<Unit>()
        requests.requestGiftScan()
        val previous = launch {
            requests.deliver(walletReady = true, hasAppAccess = { true }) { command, isCurrent ->
                waitingForKeyboard.await()
                isCurrent() && delivered.add(command)
            }
        }
        runCurrent()
        assertEquals(listOf("GIFT_SCAN"), requests.saveExternalScans())
        previous.cancelAndJoin()
        assertTrue(delivered.isEmpty())
        requests.deliver(walletReady = true, hasAppAccess = { true }) { _, _ -> false }
        assertEquals(listOf("GIFT_SCAN"), requests.saveExternalScans())

        repeat(2) {
            requests.deliver(walletReady = true, hasAppAccess = { true }) { command, isCurrent ->
                isCurrent() && delivered.add(command)
            }
        }
        val expected: List<NavigationCommand> =
            listOf(NavigationCommand.Forward(listOf(ScanGiftCardArgs(isFromExternalLink = true))))
        assertEquals(expected, delivered)
        assertTrue(requests.saveExternalScans().isEmpty())
    }

    @Test
    fun replacingTheGraphObserverRevokesCallbacksFromItsPredecessor() {
        val router = NavigationRouterImpl()
        val first = router.registerEntryObserver()
        first.update(ActiveNavigationEntry("old", null))
        val oldActivation = router.activeEntry.value?.routeActivation
        val replacement = router.registerEntryObserver()
        val newEntry = ActiveNavigationEntry("new", null)
        replacement.update(newEntry)
        val active = router.activeEntry.value
        first.update(ActiveNavigationEntry("late", null))
        first.close()
        assertEquals(newEntry.id, active?.id)
        assertNotEquals(oldActivation, active?.routeActivation)
        assertEquals(active, router.activeEntry.value)
        replacement.close()
        assertEquals(null, router.activeEntry.value)
    }

    @Test
    fun configurationChangeKeepsTheRouteVisitAndRequiresFreshForegroundOwnership() {
        val router = NavigationRouterImpl()
        val original = ActiveNavigationEntry("ledger", null)
        val first = router.registerEntryObserver()
        first.update(original)
        val before = requireNotNull(router.activeEntry.value)
        first.closeForConfigurationChange()
        assertEquals(null, router.activeEntry.value)
        assertTrue(router.retainsVisit(before))
        val recreated = router.registerEntryObserver()
        recreated.update(original.copy(hostResumed = false))
        recreated.update(original)
        val after = router.activeEntry.value
        assertEquals(before.routeActivation, after?.routeActivation)
        assertNotEquals(before.foregroundActivation, after?.foregroundActivation)
        assertNotEquals(before.hostActivation, after?.hostActivation)
        assertTrue(router.retainsVisit(before))

        recreated.close()
        assertFalse(router.retainsVisit(before))
        val replaced = router.registerEntryObserver()
        replaced.update(original)
        assertNotEquals(before.routeActivation, router.activeEntry.value?.routeActivation)
        assertFalse(router.retainsVisit(before))
        replaced.close()
    }

    @Test
    fun resumedHostIdentitySurvivesNavigationAndExpiresBeforeAnotherVisit() {
        val router = NavigationRouterImpl()
        val observer = router.registerEntryObserver()
        val entry = ActiveNavigationEntry("progress", null)
        observer.update(entry)
        val hostVisit = router.activeEntry.value?.hostActivation
        observer.update(entry.copy(id = "sending"))
        observer.update(entry.copy(id = "tor-dialog"))
        assertEquals(hostVisit, router.activeEntry.value?.hostActivation)
        observer.update(entry.copy(id = "tor-dialog", hostResumed = false))
        observer.update(entry.copy(id = "sending"))
        assertNotEquals(hostVisit, router.activeEntry.value?.hostActivation)
        observer.close()
    }

    @Test
    fun queuedMigrationReplacementCommitsBeforeAnEarlierExternalScanner() = runTest(dispatcher) {
        val requests = LaunchNavigationRequests()
        val delivered = mutableListOf<NavigationCommand>()
        requests.requestGiftScan()
        val migration = requests.beginMigrationProgress("owner")
        requests.deliver(walletReady = true, hasAppAccess = { true }) { command, _ ->
            delivered.add(command)
        }
        assertTrue(delivered.isEmpty())

        val replacement = NavigationCommand.ReplaceAll(listOf(TestMigrationProgress))
        val scanner = NavigationCommand.Forward(listOf(ScanGiftCardArgs(isFromExternalLink = true)))
        requests.finishMigrationProgress(migration, replacement)
        requests.deliver(walletReady = true, hasAppAccess = { true }) { command, _ ->
            delivered.add(command)
        }
        assertEquals(listOf<NavigationCommand>(replacement, scanner), delivered)
    }

    @Test
    fun resolvedMigrationNoticeKeepsItsOriginalAuthorityUntilDelivery() = runTest(dispatcher) {
        val requests = LaunchNavigationRequests()
        val notice = requests.beginMigrationProgress("owner")
        val replacement = NavigationCommand.ReplaceAll(listOf(TestMigrationProgress))
        var originalEntryIsCurrent = true
        requests.finishMigrationProgress(notice, replacement) { originalEntryIsCurrent }
        val entered = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val delivery = launch {
            requests.deliver(walletReady = true, hasAppAccess = { true }) { _, isCurrent ->
                entered.complete(Unit)
                resume.await()
                assertTrue(!isCurrent())
                false
            }
        }
        entered.await()
        originalEntryIsCurrent = false
        resume.complete(Unit)
        delivery.join()

        requests.deliver(walletReady = true, hasAppAccess = { true }) { _, _ ->
            error("Superseded notice reached navigation")
        }
        assertTrue(requests.changes.value.isEmpty())
    }

    private fun TestScope.collectedCommands(router: NavigationRouter): List<BaseNavigationCommand> {
        val commands = mutableListOf<BaseNavigationCommand>()
        backgroundScope.launch { router.observePipeline().collect { commands += it } }
        runCurrent()
        return commands
    }

    private data object TestMigrationProgress
}
