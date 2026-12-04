package co.electriccoin.zcash.ui.screen.viewingkey

import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.repository.BiometricsCancelledException
import co.electriccoin.zcash.ui.common.repository.BiometricsFailureException
import co.electriccoin.zcash.ui.common.usecase.GetViewOnlyAccountUseCase
import co.electriccoin.zcash.ui.common.usecase.RemoveViewOnlyAccountUseCase
import co.electriccoin.zcash.ui.common.usecase.ViewOnlyAccountFixtures
import co.electriccoin.zcash.ui.screen.accountlist.AccountListArgs
import co.electriccoin.zcash.ui.screen.error.ErrorArgs
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import co.electriccoin.zcash.ui.screen.viewingkey.remove.RemoveVKAccountArgs
import co.electriccoin.zcash.ui.screen.viewingkey.remove.RemoveVKAccountVM
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The removal sheet removes the account once however often Remove Account is tapped, stays up and
 * ignores back while removing, hides before it returns to the account list, survives a dismissed or
 * failed authentication unchanged, shows the error screen for any other failure, and goes straight
 * back for an id that names no view-only account.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RemoveVKAccountVMTest {
    private val currentEntry = MutableStateFlow<ActiveNavigationEntry?>(null)
    private val navigationRouter = mockk<NavigationRouter>(relaxed = true) {
        every { activeEntry } returns currentEntry
        every { pendingNavigation } returns null
    }

    private val navigateToError = mockk<NavigateToErrorUseCase>(relaxed = true)

    private val removeViewOnlyAccount =
        mockk<RemoveViewOnlyAccountUseCase> {
            coEvery { this@mockk.invoke(any(), any()) } returns true
        }

    private val accounts =
        MutableStateFlow<List<WalletAccount>?>(
            listOf(ViewOnlyAccountFixtures.zodl(), ViewOnlyAccountFixtures.viewOnly(isSelected = true))
        )

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun theSheetOpensReadyToRemove() =
        runTest {
            val vm = vm()
            collect(vm)

            val state = assertNotNull(vm.state.value)
            assertTrue(state.removeButton.isEnabled)
            assertFalse(state.removeButton.isLoading)
            assertTrue(state.cancelButton.isEnabled)
            assertTrue(state.isDismissable)
        }

    @Test
    fun retainedRemovalStaysDismissableUntilAccountsAreKnown() = runTest {
        val ready = accounts.value
        accounts.value = null
        val vm = vm()
        collect(vm)

        val waiting = assertNotNull(vm.state.value)
        assertFalse(waiting.removeButton.isEnabled)
        assertTrue(waiting.isDismissable)
        waiting.removeButton.onClick()
        runCurrent()
        waiting.onBack()
        runCurrent()
        verify(exactly = 1) { navigationRouter.back() }

        accounts.value = ready
        runCurrent()
        waiting.removeButton.onClick()
        runCurrent()
        coVerify(exactly = 0) { removeViewOnlyAccount(any(), any()) }
    }

    @Test
    fun removingHidesTheSheetBeforeItReturnsToTheAccountList() =
        runTest {
            val vm = vm()
            collect(vm)

            assertNotNull(vm.state.value).removeButton.onClick()
            runCurrent()

            coVerify(exactly = 1) { removeViewOnlyAccount(ViewOnlyAccountFixtures.viewOnlyKeyId, any()) }
            assertNull(vm.state.value)
            verify(exactly = 0) { navigationRouter.backTo(any()) }

            advanceTimeBy(SHEET_HIDE_DELAY_MS + 1)

            verify(exactly = 1) { navigationRouter.backTo(AccountListArgs::class) }
        }

    @Test
    fun aDoubleTapRemovesOnceAndTheSheetStaysUpMeanwhile() =
        runTest {
            val removed = CompletableDeferred<Boolean>()
            coEvery { removeViewOnlyAccount(any(), any()) } coAnswers { removed.await() }
            val vm = vm()
            collect(vm)

            val remove = assertNotNull(vm.state.value).removeButton
            remove.onClick()
            runCurrent()
            remove.onClick()
            runCurrent()

            val removing = assertNotNull(vm.state.value)
            assertTrue(removing.removeButton.isLoading)
            assertFalse(removing.removeButton.isEnabled)
            assertFalse(removing.cancelButton.isEnabled)
            assertFalse(removing.isDismissable)

            removing.onBack()
            removing.cancelButton.onClick()
            verify(exactly = 0) { navigationRouter.back() }

            removed.complete(true)
            advanceTimeBy(SHEET_HIDE_DELAY_MS + 1)

            coVerify(exactly = 1) { removeViewOnlyAccount(any(), any()) }
            verify(exactly = 1) { navigationRouter.backTo(AccountListArgs::class) }
            verify(exactly = 0) { navigationRouter.back() }
        }

    @Test
    fun aDismissedAuthenticationLeavesTheSheetAsItWas() =
        runTest {
            coEvery { removeViewOnlyAccount(any(), any()) } throws BiometricsCancelledException()
            val vm = vm()
            collect(vm)

            assertNotNull(vm.state.value).removeButton.onClick()
            advanceTimeBy(SHEET_HIDE_DELAY_MS + 1)

            val state = assertNotNull(vm.state.value)
            assertTrue(state.removeButton.isEnabled)
            assertTrue(state.isDismissable)
            verify(exactly = 0) { navigationRouter.backTo(any()) }
            verify(exactly = 0) { navigateToError(any(), any()) }
        }

    @Test
    fun aFailedAuthenticationLeavesTheSheetAsItWas() =
        runTest {
            coEvery { removeViewOnlyAccount(any(), any()) } throws BiometricsFailureException()
            val vm = vm()
            collect(vm)

            assertNotNull(vm.state.value).removeButton.onClick()
            advanceTimeBy(SHEET_HIDE_DELAY_MS + 1)

            assertTrue(assertNotNull(vm.state.value).removeButton.isEnabled)
            verify(exactly = 0) { navigationRouter.backTo(any()) }
            verify(exactly = 0) { navigateToError(any(), any()) }
        }

    @Test
    fun anyOtherFailureShowsTheErrorScreen() =
        runTest {
            val failure = IllegalStateException("deletion failed")
            coEvery { removeViewOnlyAccount(any(), any()) } throws failure
            val vm = vm()
            collect(vm)

            assertNotNull(vm.state.value).removeButton.onClick()
            advanceTimeBy(SHEET_HIDE_DELAY_MS + 1)

            verify(exactly = 1) { navigateToError(ErrorArgs.General(failure), any()) }
            assertTrue(assertNotNull(vm.state.value).removeButton.isEnabled)
            verify(exactly = 0) { navigationRouter.backTo(any()) }
        }

    @Test
    fun cancelClosesTheSheet() =
        runTest {
            val vm = vm()
            collect(vm)

            assertNotNull(vm.state.value).cancelButton.onClick()
            runCurrent()

            verify(exactly = 1) { navigationRouter.back() }
            coVerify(exactly = 0) { removeViewOnlyAccount(any(), any()) }
        }

    @Test
    fun cancelCanBeRetriedAfterTheOwningEntryDeclinesThePop() = runTest {
        val original = ActiveNavigationEntry(id = "remove", route = "Remove")
        currentEntry.value = original
        val source = mockk<NavBackStackEntry> { every { id } returns original.id }
        val staged = mutableListOf<(NavBackStackEntry?) -> NavigationCommand?>()
        every { navigationRouter.custom(capture(staged)) } answers {}
        val vm = vm(sourceEntryId = original.id)
        collect(vm)
        val actions = assertNotNull(vm.state.value)
        actions.cancelButton.onClick()
        actions.onBack()
        runCurrent()
        val first = assertIs<NavigationCommand.ForEntry>(staged.single()(source))
        currentEntry.value = original.copy(hostResumed = false, foregroundActivation = 1)
        assertFalse(first.isStillAllowed())
        first.acknowledge(false)
        runCurrent()

        currentEntry.value = original.copy(foregroundActivation = 2)
        actions.cancelButton.onClick()
        runCurrent()
        assertEquals(2, staged.size)
        val retry = assertIs<NavigationCommand.ForEntry>(staged.last()(source))
        assertTrue(retry.isStillAllowed())
        assertEquals(NavigationCommand.Back, retry.buildCommand())
        retry.acknowledge(true)
        runCurrent()
        actions.onBack()
        runCurrent()
        assertEquals(2, staged.size)
    }

    @Test
    fun aMissingAccountGoesBack() =
        runTest {
            accounts.value = listOf(ViewOnlyAccountFixtures.zodl())

            collect(vm())

            verify(exactly = 1) { navigationRouter.back() }
        }

    @Test
    fun theZodlAccountIsNeverOfferedForRemoval() =
        runTest {
            collect(vm(accountKeyId = ViewOnlyAccountFixtures.zodlKeyId))

            verify(exactly = 1) { navigationRouter.back() }
        }

    @Test
    fun aCoveredRemovalVisitCannotResumeOnTheSameEntryAfterCredentials() = runTest {
        val original = ActiveNavigationEntry(id = "remove", route = "Remove")
        currentEntry.value = original
        val entered = CompletableDeferred<Unit>()
        val credentialReturned = CompletableDeferred<Unit>()
        coEvery { removeViewOnlyAccount(any(), any()) } coAnswers {
            entered.complete(Unit)
            credentialReturned.await()
            secondArg<() -> Boolean>()()
        }
        val vm = vm(sourceEntryId = original.id)
        collect(vm)
        assertNotNull(vm.state.value).removeButton.onClick()
        entered.await()

        currentEntry.value = ActiveNavigationEntry(id = "other", route = "Other", routeActivation = 1)
        currentEntry.value = original.copy(routeActivation = 2)
        credentialReturned.complete(Unit)
        advanceTimeBy(SHEET_HIDE_DELAY_MS + 1)

        assertTrue(assertNotNull(vm.state.value).removeButton.isEnabled)
        verify(exactly = 0) { navigationRouter.backTo(any()) }
        verify(exactly = 0) { navigateToError(any(), any()) }
    }

    @Test
    fun completedRemovalStaysClosedWhileItsReturnWaitsForTheOriginalSheet() = runTest {
        val original = ActiveNavigationEntry(id = "remove", route = "Remove")
        currentEntry.value = original
        val returnCommand = slot<(NavBackStackEntry?) -> NavigationCommand?>()
        every { navigationRouter.custom(capture(returnCommand)) } answers {}
        val vm = vm(sourceEntryId = original.id)
        collect(vm)
        assertNotNull(vm.state.value).removeButton.onClick()
        runCurrent()
        assertNull(vm.state.value)

        currentEntry.value = ActiveNavigationEntry(id = "other", route = "Other", routeActivation = 1)
        advanceTimeBy(SHEET_HIDE_DELAY_MS + 1)
        currentEntry.value = original.copy(routeActivation = 2)

        assertNull(vm.state.value)
        val command = assertIs<NavigationCommand.ForEntry>(returnCommand.captured(null))
        assertEquals(original.id, command.sourceEntryId)
        assertEquals(NavigationCommand.BackTo(AccountListArgs::class), command.buildCommand())
        verify(exactly = 0) { navigationRouter.backTo(any()) }
        coVerify(exactly = 1) { removeViewOnlyAccount(any(), any()) }
    }

    @Test
    fun aRestoredMissingAccountQueuesBackFromItsOwnCoveredSheet() = runTest {
        currentEntry.value = ActiveNavigationEntry(id = "other", route = "Other")
        accounts.value = listOf(ViewOnlyAccountFixtures.zodl())
        val queued = slot<(NavBackStackEntry?) -> NavigationCommand?>()
        every { navigationRouter.custom(capture(queued)) } answers {}
        val vm = vm(sourceEntryId = "remove")
        collect(vm)

        assertNull(vm.state.value)
        val command = assertIs<NavigationCommand.ForEntry>(queued.captured(null))
        assertEquals("remove", command.sourceEntryId)
        assertEquals(NavigationCommand.Back, command.buildCommand())
        verify(exactly = 0) { navigationRouter.back() }
        coVerify(exactly = 0) { removeViewOnlyAccount(any(), any()) }
    }

    @Test
    fun aLateMissingAccountPreservesTheReturnAfterACompletedRemoval() = runTest {
        val original = ActiveNavigationEntry(id = "remove", route = "Remove")
        currentEntry.value = original
        val staged = mutableListOf<(NavBackStackEntry?) -> NavigationCommand?>()
        every { navigationRouter.custom(capture(staged)) } answers {}
        val vm = vm(sourceEntryId = original.id)
        collect(vm)
        val remove = assertNotNull(vm.state.value)
        remove.removeButton.onClick()
        runCurrent()

        currentEntry.value = ActiveNavigationEntry(id = "other", route = "Other", routeActivation = 1)
        advanceTimeBy(SHEET_HIDE_DELAY_MS + 1)
        accounts.value = listOf(ViewOnlyAccountFixtures.zodl())
        runCurrent()
        remove.onBack()
        runCurrent()

        assertNull(vm.state.value)
        val command = assertIs<NavigationCommand.ForEntry>(staged.single()(null))
        assertEquals(original.id, command.sourceEntryId)
        assertEquals(NavigationCommand.BackTo(AccountListArgs::class), command.buildCommand())
    }

    @Test
    fun accountLossDuringAnUnsuccessfulRemovalClosesAfterTheAttemptSettles() = runTest {
        val original = ActiveNavigationEntry(id = "remove", route = "Remove")
        currentEntry.value = original
        val completed = CompletableDeferred<Boolean>()
        coEvery { removeViewOnlyAccount(any(), any()) } coAnswers { completed.await() }
        val staged = mutableListOf<(NavBackStackEntry?) -> NavigationCommand?>()
        every { navigationRouter.custom(capture(staged)) } answers {}
        val vm = vm(sourceEntryId = original.id)
        collect(vm)
        assertNotNull(vm.state.value).removeButton.onClick()
        runCurrent()

        accounts.value = listOf(ViewOnlyAccountFixtures.zodl())
        runCurrent()
        assertTrue(staged.isEmpty())
        completed.complete(false)
        runCurrent()

        assertNull(vm.state.value)
        val command = assertIs<NavigationCommand.ForEntry>(staged.single()(null))
        assertEquals(original.id, command.sourceEntryId)
        assertEquals(NavigationCommand.Back, command.buildCommand())
    }

    @Test
    fun aDelayedRemovalErrorCannotOpenAfterLeavingItsVisit() = runTest {
        val original = ActiveNavigationEntry(id = "remove", route = "Remove")
        currentEntry.value = original
        coEvery { removeViewOnlyAccount(any(), any()) } throws IllegalStateException("Deletion unavailable")
        val queued = slot<(NavBackStackEntry?) -> NavigationCommand?>()
        every { navigationRouter.custom(capture(queued)) } answers {}
        val vm = vm(sourceEntryId = original.id, errorNavigation = NavigateToErrorUseCase(navigationRouter))
        collect(vm)
        assertNotNull(vm.state.value).removeButton.onClick()
        runCurrent()

        val command = assertIs<NavigationCommand.ForEntry>(queued.captured(null))
        assertEquals(original.id, command.sourceEntryId)
        assertTrue(command.isStillAllowed())
        currentEntry.value = original.copy(routeActivation = 1)
        assertFalse(command.isStillAllowed())
        verify(exactly = 0) { navigationRouter.forward(any()) }
    }

    private fun vm(
        accountKeyId: String = ViewOnlyAccountFixtures.viewOnlyKeyId,
        sourceEntryId: String? = null,
        errorNavigation: NavigateToErrorUseCase = navigateToError,
    ) =
        RemoveVKAccountVM(
            args = RemoveVKAccountArgs(accountKeyId),
            getViewOnlyAccount = GetViewOnlyAccountUseCase(ViewOnlyAccountFixtures.getWalletAccounts(accounts)),
            removeViewOnlyAccount = removeViewOnlyAccount,
            navigateToError = errorNavigation,
            navigationRouter = navigationRouter,
            sourceEntryId = sourceEntryId,
        )

    private fun TestScope.collect(vm: RemoveVKAccountVM) {
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect { } }
        runCurrent()
    }

    private companion object {
        const val SHEET_HIDE_DELAY_MS = 350L
    }
}
