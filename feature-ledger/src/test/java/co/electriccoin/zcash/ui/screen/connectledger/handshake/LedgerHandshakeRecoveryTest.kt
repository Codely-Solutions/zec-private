package co.electriccoin.zcash.ui.screen.connectledger.handshake

import androidx.navigation.NavBackStackEntry
import cash.z.ecc.android.sdk.model.AccountUuid
import co.electriccoin.zcash.ledger.R
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.LedgerPairingTimedOutException
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.repository.LedgerRepairTarget
import co.electriccoin.zcash.ui.common.repository.LedgerRepairTargetRepository
import co.electriccoin.zcash.ui.common.repository.LedgerRepairTargetRepositoryImpl
import co.electriccoin.zcash.ui.common.usecase.PairLedgerDeviceResult
import co.electriccoin.zcash.ui.common.usecase.PairLedgerDeviceUseCase
import co.electriccoin.zcash.ui.common.usecase.SelectWalletAccountUseCase
import co.electriccoin.zcash.ui.screen.connectledger.connected.LedgerConnectedArgs
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class LedgerHandshakeRecoveryTest : LedgerHandshakeVMFixture() {
    @Test
    fun completedRepairResumesItsDeliveryWithoutAnotherDevicePairing() = runTest(dispatcher) {
        val entry = ActiveNavigationEntry("handshake", null)
        val active = MutableStateFlow<ActiveNavigationEntry?>(entry)
        val commands = mutableListOf<NavigationCommand.ForEntry>()
        val router = mockk<NavigationRouter>(relaxed = true) {
            every { activeEntry } returns active
            every { pendingNavigation } returns null
            every { custom(any()) } answers {
                commands += assertIs<NavigationCommand.ForEntry>(
                    firstArg<(NavBackStackEntry?) -> NavigationCommand?>()(null)
                )
            }
        }
        val pair = mockk<PairLedgerDeviceUseCase> {
            coEvery { this@mockk.invoke(any(), any(), any()) } returns
                PairLedgerDeviceResult.Rebound(mockk(relaxed = true))
        }
        val vm = vm(pairLedgerDevice = pair, navigationRouter = router, sourceEntryId = entry.id)
        collect(vm)
        runCurrent()

        val completion = commands.single()
        active.value = entry.copy(hostResumed = false, foregroundActivation = 1)
        runCurrent()
        active.value = entry.copy(foregroundActivation = 2)
        runCurrent()

        assertFalse(vm.state.value.isConnecting)
        assertFalse(vm.state.value.showApprovalCallout)
        assertEquals(R.string.ledger_handshake_completed_title, vm.state.value.title.resourceId())
        assertEquals(R.string.ledger_connect_continue, vm.state.value.primaryButton.text.resourceId())
        assertTrue(completion.isStillAllowed())
        assertEquals(NavigationCommand.Replace(listOf(LedgerConnectedArgs)), completion.buildCommand())
        coVerify(exactly = 1) { pair.invoke(device, account, any()) }
    }

    @Test
    fun interruptedDeviceApprovalOffersOnlyAnExplicitRetryForItsOriginalIntent() = runTest(dispatcher) {
        val entry = ActiveNavigationEntry("handshake", null, foregroundActivation = 1)
        val active = MutableStateFlow<ActiveNavigationEntry?>(entry)
        val awaited = CompletableDeferred<Unit>()
        val enterRetry = CompletableDeferred<Unit>()
        val target = mockk<LedgerRepairTarget>()
        val targets = MutableStateFlow<LedgerRepairTarget?>(target)
        val repairTarget = mockk<LedgerRepairTargetRepository> {
            every { repairTarget } returns targets
        }
        val router = mockk<NavigationRouter>(relaxed = true) {
            every { activeEntry } returns active
            every { pendingNavigation } returns null
        }
        val pair = mockk<PairLedgerDeviceUseCase> {
            coEvery { this@mockk.invoke(any(), any(), any()) } coAnswers {
                awaited.complete(Unit)
                enterRetry.await()
                PairLedgerDeviceResult.Interrupted { targets.value === target }
            }
        }
        val vm = vm(
            pairLedgerDevice = pair,
            navigationRouter = router,
            sourceEntryId = entry.id,
            repairTargetRepository = repairTarget,
        )
        collect(vm)
        runCurrent()
        awaited.await()
        active.value = entry.copy(foregroundActivation = 3)
        enterRetry.complete(Unit)
        runCurrent()

        coVerify(exactly = 1) { pair.invoke(device, account, any()) }
        val retry = vm.state.value.primaryButton
        assertEquals(R.string.ledger_handshake_retry, retry.text.resourceId())
        assertEquals(
            R.string.ledger_error_tryAgain,
            assertNotNull(vm.state.value.errorSheet?.primary).text.resourceId(),
        )
        retry.onClick()
        runCurrent()
        coVerify(exactly = 2) { pair.invoke(device, account, any()) }

        val formerRetry = vm.state.value.primaryButton
        val formerSheetRetry = assertNotNull(vm.state.value.errorSheet?.primary)
        targets.value = null
        runCurrent()
        assertFalse(vm.state.value.primaryButton.isEnabled)
        assertNull(assertNotNull(vm.state.value.errorSheet).primary)
        formerRetry.onClick()
        runCurrent()
        formerSheetRetry.onClick()
        runCurrent()
        coVerify(exactly = 2) { pair.invoke(device, account, any()) }
        assertFalse(vm.state.value.primaryButton.isEnabled)
    }

    @Test
    fun queuedRetryCannotStartPairingForAReplacementTarget() = runTest(dispatcher) {
        var originalTarget = true
        val pair = mockk<PairLedgerDeviceUseCase> {
            coEvery { this@mockk.invoke(any(), any(), any()) } answers {
                PairLedgerDeviceResult.Interrupted { originalTarget }
            }
        }
        val vm = vm(pairLedgerDevice = pair)
        collect(vm)
        runCurrent()

        assertTrue(vm.state.value.primaryButton.isEnabled)
        vm.state.value.primaryButton.onClick()
        originalTarget = false
        runCurrent()

        assertFalse(vm.state.value.primaryButton.isEnabled)
        coVerify(exactly = 1) { pair.invoke(device, account, any()) }
    }

    @Test
    fun aSecondRetryCannotAdoptAReplacementAfterWrongDeviceOrTimeout() = runTest(dispatcher) {
        for (wrongDevice in listOf(true, false)) {
            val uuid = AccountUuid.new(ByteArray(16) { 1 })
            val targets = LedgerRepairTargetRepositoryImpl().apply { set(uuid, account, enrollment.owner) }
            val original = targets.current()
            var attempts = 0
            val pair = mockk<PairLedgerDeviceUseCase> {
                coEvery { this@mockk.invoke(any(), any(), any()) } answers {
                    when {
                        ++attempts == 1 -> PairLedgerDeviceResult.Interrupted { targets.current() === original }
                        wrongDevice -> PairLedgerDeviceResult.WrongLedger
                        else -> throw LedgerPairingTimedOutException()
                    }
                }
            }
            val vm = vm(pairLedgerDevice = pair, repairTargetRepository = targets)
            collect(vm)
            runCurrent()

            val firstRetry = vm.state.value.primaryButton
            firstRetry.onClick()
            runCurrent()
            val secondRetry = vm.state.value.primaryButton
            assertTrue(secondRetry.isEnabled)
            firstRetry.onClick()
            runCurrent()
            assertEquals(2, attempts)

            targets.set(uuid, account, enrollment.owner)
            runCurrent()
            assertFalse(vm.state.value.primaryButton.isEnabled)
            secondRetry.onClick()
            runCurrent()
            coVerify(exactly = 2) { pair.invoke(device, account, any()) }
            vm.triggerOnCleared()
        }
    }

    @Test
    fun generalErrorReturnRetainsOnlyTheAdmittedPairingIntent() = runTest(dispatcher) {
        val entry = ActiveNavigationEntry("ledger-handshake", null, routeActivation = 1L)
        val active = MutableStateFlow<ActiveNavigationEntry?>(entry)
        val router = mockk<NavigationRouter>(relaxed = true) {
            every { activeEntry } returns active
            every { pendingNavigation } returns null
        }
        val uuid = AccountUuid.new(ByteArray(16) { 1 })
        val targets = LedgerRepairTargetRepositoryImpl().apply { set(uuid, account, enrollment.owner) }
        val original = targets.current()
        var calls = 0
        val pair = mockk<PairLedgerDeviceUseCase> {
            coEvery { this@mockk.invoke(any(), any(), any()) } answers {
                when (++calls) {
                    1 -> PairLedgerDeviceResult.Interrupted { targets.current() === original }
                    2 -> error("Test synchronizer unavailable")
                    else -> PairLedgerDeviceResult.WrongLedger
                }
            }
        }
        val vm = vm(
            pairLedgerDevice = pair,
            navigationRouter = router,
            sourceEntryId = entry.id,
            repairTargetRepository = targets,
            navigateToError = NavigateToErrorUseCase(router),
        )
        collect(vm)
        runCurrent()
        vm.state.value.primaryButton.onClick()
        runCurrent()
        verify(exactly = 1) { router.custom(any()) }
        active.value = ActiveNavigationEntry("general-error", null, routeActivation = 2L)
        runCurrent()
        active.value = entry.copy(routeActivation = 3L)
        runCurrent()
        val retry = vm.state.value.primaryButton
        assertTrue(retry.isEnabled)
        retry.onClick()
        runCurrent()
        targets.set(uuid, account, enrollment.owner)
        retry.onClick()
        runCurrent()
        coVerify(exactly = 3) { pair.invoke(device, account, any()) }
        vm.triggerOnCleared()
    }

    @Test
    fun revokedCompletionOffersBackAndCannotDeliverTheOldApproval() = runTest(dispatcher) {
        val grant = MutableStateFlow(1)
        every { appAccess.grantChanges() } returns grant.map { Unit }
        every { appAccess.captureCurrentGrant() } answers {
            val original = grant.value
            val stillAuthorized = { grant.value == original }
            stillAuthorized
        }
        val pair = mockk<PairLedgerDeviceUseCase> {
            coEvery { this@mockk.invoke(any(), any(), any()) } returns PairLedgerDeviceResult.Rebound(mockk())
        }
        val entry = ActiveNavigationEntry("handshake", null)
        val active = MutableStateFlow<ActiveNavigationEntry?>(entry)
        val commands = mutableListOf<NavigationCommand.ForEntry>()
        val backstack = mockk<NavBackStackEntry> { every { id } returns entry.id }
        val router = mockk<NavigationRouter>(relaxed = true) {
            every { activeEntry } returns active
            every { pendingNavigation } returns null
            every { custom(any()) } answers {
                val current = backstack.takeIf { active.value?.id == entry.id }
                val build = firstArg<(NavBackStackEntry?) -> NavigationCommand?>()
                val command = assertIs<NavigationCommand.ForEntry>(build(current))
                commands += command
                command.acknowledge(command.isStillAllowed())
            }
        }
        val vm = vm(pairLedgerDevice = pair, navigationRouter = router, sourceEntryId = entry.id)
        collect(vm)
        runCurrent()
        val originalContinue = vm.state.value.primaryButton
        assertEquals(R.string.ledger_connect_continue, originalContinue.text.resourceId())
        val originalCompletion = commands.single()
        assertEquals(entry.id, originalCompletion.sourceEntryId)
        assertTrue(originalCompletion.isStillAllowed())
        grant.value++
        runCurrent()
        val unavailable = vm.state.value
        assertEquals(R.string.ledger_handshake_unavailable_title, unavailable.title.resourceId())
        assertFalse(unavailable.showApprovalCallout)
        assertEquals(R.string.ledger_handshake_recovery_back, unavailable.primaryButton.text.resourceId())
        assertFalse(originalCompletion.isStillAllowed())

        originalContinue.onClick()
        active.value = ActiveNavigationEntry("other", null, foregroundActivation = 2)
        unavailable.primaryButton.onClick()
        runCurrent()
        assertEquals(listOf(originalCompletion), commands)

        active.value = entry.copy(foregroundActivation = 3)
        runCurrent()
        unavailable.primaryButton.onClick()
        runCurrent()
        assertEquals(2, commands.size)
        assertEquals(entry.id, commands.last().sourceEntryId)
        assertEquals(NavigationCommand.Back, commands.last().buildCommand())
        coVerify(exactly = 1) { pair.invoke(device, account, any()) }
        vm.triggerOnCleared()
    }

    @Test
    fun selectingAnExistingAccountKeepsTheOriginalGrantAndForegroundVisit() = runTest(dispatcher) {
        for (relock in listOf(false, true)) {
            val entry = ActiveNavigationEntry("handshake", null, foregroundActivation = 1)
            val active = MutableStateFlow<ActiveNavigationEntry?>(entry)
            var grant = Any()
            every { appAccess.captureCurrentGrant() } answers {
                val original = grant
                val stillCurrent = { original === grant }
                stillCurrent
            }
            val router = mockk<NavigationRouter>(relaxed = true) {
                every { activeEntry } returns active
                every { pendingNavigation } returns null
            }
            val existing = mockk<WalletAccount>(relaxed = true)
            val pair = mockk<PairLedgerDeviceUseCase> {
                coEvery { this@mockk.invoke(any(), any(), any()) } returns PairLedgerDeviceResult.AlreadyAdded(existing)
            }
            val shouldCommit = CompletableDeferred<() -> Boolean>()
            val release = CompletableDeferred<Unit>()
            val select = mockk<SelectWalletAccountUseCase> {
                coEvery { selectIfAllowed(existing, any()) } coAnswers {
                    val canCommit = secondArg<() -> Boolean>()
                    shouldCommit.complete(canCommit)
                    release.await()
                    canCommit()
                }
            }
            val vm = vm(pair, select, navigationRouter = router, sourceEntryId = entry.id)
            collect(vm)
            runCurrent()

            assertNotNull(assertNotNull(vm.state.value.errorSheet).primary).onClick()
            runCurrent()
            val allowed = shouldCommit.await()
            assertTrue(allowed())
            if (relock) grant = Any() else active.value = entry.copy(foregroundActivation = 3)
            release.complete(Unit)
            runCurrent()

            assertFalse(allowed())
            verify(exactly = 0) { router.custom(any()) }
            vm.triggerOnCleared()
        }
    }
}
