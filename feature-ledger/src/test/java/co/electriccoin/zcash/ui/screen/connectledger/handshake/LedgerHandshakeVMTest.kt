package co.electriccoin.zcash.ui.screen.connectledger.handshake

import android.app.Application
import androidx.navigation.NavBackStackEntry
import cash.z.ecc.android.sdk.exception.LedgerException
import cash.z.ecc.android.sdk.ledger.LedgerBluetoothDevice
import cash.z.ecc.android.sdk.ledger.LedgerDeviceModel
import cash.z.ecc.android.sdk.model.Zip32AccountIndex
import co.electriccoin.zcash.ledger.R
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.LedgerPairingTimedOutException
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.repository.LedgerSelectedDeviceRepository
import co.electriccoin.zcash.ui.common.repository.LedgerRepairTargetRepository
import co.electriccoin.zcash.ui.common.repository.LedgerRepairTargetRepositoryImpl
import co.electriccoin.zcash.ui.common.usecase.LedgerEnrollmentFixture
import co.electriccoin.zcash.ui.common.usecase.PairLedgerDeviceResult
import co.electriccoin.zcash.ui.common.usecase.PairLedgerDeviceUseCase
import co.electriccoin.zcash.ui.common.usecase.SelectWalletAccountUseCase
import co.electriccoin.zcash.ui.design.component.ButtonStyle
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.screen.connecthw.HWWalletEnrollment
import co.electriccoin.zcash.ui.screen.connecthw.neworactive.HWNewOrActiveArgs
import co.electriccoin.zcash.ui.screen.connectledger.connected.LedgerConnectedArgs
import co.electriccoin.zcash.ui.screen.error.ErrorArgs
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import java.io.IOException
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
 * The handshake screen asks the device the scan screen bonded with for its account as soon as it
 * opens, hands a fresh pairing on to the New/Active question and a re-bound account on to
 * Connected, and maps failures to sheets in which a lost link reads as a disconnect during setup:
 * the phone bonded with the device on the scan screen already.
 *
 * Every [LedgerException] subclass has an internal constructor in the SDK, so the tests stub
 * instances rather than building them.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LedgerHandshakeVMTest : LedgerHandshakeVMFixture() {
    @Test
    fun theHandshakeStartsOnItsOwnAndAFreshPairingReplacesTheScreenWithNewOrActive() =
        runTest(dispatcher) {
            val navigationRouter = mockk<NavigationRouter>(relaxed = true)
            val pairLedgerDevice =
                mockk<PairLedgerDeviceUseCase> {
                    coEvery { this@mockk.invoke(any(), any(), any()) } returns PairLedgerDeviceResult.Paired
                }
            val vm = vm(pairLedgerDevice = pairLedgerDevice, navigationRouter = navigationRouter)
            collect(vm)
            runCurrent()

            coVerify(exactly = 1) { pairLedgerDevice.invoke(device, account, any()) }
            verify(exactly = 1) { navigationRouter.replace(HWNewOrActiveArgs(HWWalletEnrollment.Ledger)) }
            verify(exactly = 0) { navigationRouter.forward(HWNewOrActiveArgs(HWWalletEnrollment.Ledger)) }
        }

    @Test
    fun losingTheOriginatingWalletStopsPairingAndOffersBack() = runTest(dispatcher) {
        val pending = CompletableDeferred<PairLedgerDeviceResult>()
        val pairing = mockk<PairLedgerDeviceUseCase> {
            coEvery { this@mockk.invoke(any(), any(), any()) } coAnswers { pending.await() }
        }
        val router = mockk<NavigationRouter>(relaxed = true)
        val vm = vm(pairLedgerDevice = pairing, navigationRouter = router)
        collect(vm)
        runCurrent()

        enrollment.replaceWallet()
        pending.complete(PairLedgerDeviceResult.Paired)
        runCurrent()

        assertFalse(vm.state.value.isConnecting)
        assertNotNull(vm.state.value.errorSheet)
        verify(exactly = 0) { router.replace(*anyVararg()) }
        vm.state.value.onBack()
        runCurrent()
        verify(exactly = 1) { router.back() }
    }

    @Test
    fun whileTheHandshakeRunsThePageWaitsBehindADisabledConnect() =
        runTest(dispatcher) {
            val pending = CompletableDeferred<PairLedgerDeviceResult>()
            val pairLedgerDevice =
                mockk<PairLedgerDeviceUseCase> {
                    coEvery { this@mockk.invoke(any(), any(), any()) } coAnswers { pending.await() }
                }
            val vm = vm(pairLedgerDevice = pairLedgerDevice)
            collect(vm)
            runCurrent()

            val state = vm.state.value
            assertTrue(state.isConnecting)
            assertEquals(R.string.ledger_handshake_title, state.title.resourceId())
            assertEquals(R.string.ledger_handshake_message, state.message.resourceId())
            assertEquals(R.string.ledger_scan_select_cta, state.primaryButton.text.resourceId())
            assertFalse(state.primaryButton.isEnabled)
            assertNull(state.errorSheet)
        }

    @Test
    fun aMissingDeviceFallsBackToTheWalletRootWithoutTalkingToAnyDevice() =
        runTest(dispatcher) {
            val navigationRouter = mockk<NavigationRouter>(relaxed = true)
            val pairLedgerDevice = mockk<PairLedgerDeviceUseCase>(relaxed = true)
            val vm =
                vm(
                    pairLedgerDevice = pairLedgerDevice,
                    navigationRouter = navigationRouter,
                    selectedDevice = null,
                )
            collect(vm)
            runCurrent()

            verify(exactly = 1) { navigationRouter.backToRoot() }
            coVerify(exactly = 0) { pairLedgerDevice.invoke(any(), any(), any()) }
        }

    /**
     * The device and the account chosen with it are set together, so a device without an account
     * means the flow lost its state; nothing is asked of the device.
     */
    @Test
    fun aDeviceWithoutItsChosenAccountFallsBackToTheWalletRoot() =
        runTest(dispatcher) {
            val navigationRouter = mockk<NavigationRouter>(relaxed = true)
            val pairLedgerDevice = mockk<PairLedgerDeviceUseCase>(relaxed = true)
            val vm =
                LedgerHandshakeVM(
                    application = mockk<Application>(relaxed = true),
                    pairLedgerDevice = pairLedgerDevice,
                    walletEnrollment = enrollment.access,
                    appAccess = appAccess,
                    repairTargetRepository = LedgerRepairTargetRepositoryImpl(),
                    selectWalletAccount = mockk(relaxed = true),
                    ledgerSelectedDeviceRepository =
                        mockk<LedgerSelectedDeviceRepository>(relaxed = true) {
                            every { get() } returns device
                            every { getZip32AccountIndex() } returns null
                        },
                    navigateToError = mockk(relaxed = true),
                    navigationRouter = navigationRouter,
                )
            collect(vm)
            runCurrent()

            verify(exactly = 1) { navigationRouter.backToRoot() }
            coVerify(exactly = 0) { pairLedgerDevice.invoke(any(), any(), any()) }
        }

    /**
     * Every failure also leaves an enabled page button behind the sheet, Retry or the sheet's own
     * action, so dismissing the sheet never strands the user on a dead page.
     */
    @Test
    fun handshakeFailuresMapToTheirSheetsAndLeaveAnEnabledPageButton() =
        runTest(dispatcher) {
            mapOf(
                mockk<LedgerException.WrongApp>(relaxed = true) {
                    every { statusWord } returns WRONG_APP_STATUS
                } to R.string.ledger_error_locked_title,
                mockk<LedgerException.WrongApp>(relaxed = true) {
                    every { statusWord } returns null
                } to R.string.ledger_error_disconnected_title,
                mockk<LedgerException.DeviceRefused>(relaxed = true) {
                    every { isTransient } returns true
                } to R.string.ledger_error_locked_title,
                mockk<LedgerException.DeviceRefused>(relaxed = true) {
                    every { isTransient } returns false
                } to R.string.ledger_error_unknown_title,
                mockk<LedgerException.UserRejected>(relaxed = true) to R.string.ledger_error_importRejected_title,
                mockk<LedgerException.AppTooOld>(relaxed = true) to R.string.ledger_error_appTooOld_title,
                mockk<LedgerException.DerivationBudgetExhausted>(relaxed = true) to
                    R.string.ledger_error_restartApp_title,
                mockk<LedgerException.Disconnected>(relaxed = true) to R.string.ledger_error_disconnected_title,
                mockk<LedgerException.ConnectionFailed>(relaxed = true) to R.string.ledger_error_disconnected_title,
                mockk<LedgerException.DeviceNotFound>(relaxed = true) to R.string.ledger_error_disconnected_title,
                mockk<LedgerException.Timeout>(relaxed = true) to R.string.ledger_error_disconnected_title,
                mockk<LedgerException.PairingRefused>(relaxed = true) to R.string.ledger_error_pairingFailed_title,
                LedgerPairingTimedOutException() to R.string.ledger_error_disconnected_title,
                mockk<LedgerException.BluetoothDisabled>(relaxed = true) to R.string.ledger_error_bluetoothOff_title,
                mockk<LedgerException.BluetoothUnauthorized>(relaxed = true) to
                    R.string.ledger_error_permissions_title,
                mockk<LedgerException.CapsMismatch>(relaxed = true) to R.string.ledger_error_unknown_title,
                mockk<LedgerException.AppNotInstalled>(relaxed = true) to R.string.ledger_error_appNotInstalled_title,
                mockk<LedgerException.AppOpenRejected>(relaxed = true) to R.string.ledger_error_openAppRejected_title,
                mockk<LedgerException.DeviceMismatch>(relaxed = true) to R.string.ledger_error_unknown_title,
                mockk<LedgerException.MalformedReply>(relaxed = true) to R.string.ledger_error_unknown_title,
                mockk<LedgerException.Internal>(relaxed = true) to R.string.ledger_error_unknown_title,
                mockk<LedgerException.InvalidInput>(relaxed = true) to R.string.ledger_error_unknown_title,
                mockk<LedgerException.BluetoothUnavailable>(relaxed = true) {
                    every { scanErrorCode } returns 1
                } to R.string.ledger_error_noDevices_title,
            ).forEach { (exception, expectedTitle) ->
                val vm = failingWith(exception)
                val label = exception.javaClass.simpleName

                val sheet = assertNotNull(vm.state.value.errorSheet, label)
                assertEquals(expectedTitle, sheet.title.resourceId(), label)
                assertFalse(vm.state.value.isConnecting, label)
                val button = vm.state.value.primaryButton
                assertTrue(button.isEnabled, label)
                val sheetAction = assertNotNull(sheet.primary, label).text.resourceId()
                assertTrue(
                    button.text.resourceId() in setOf(R.string.ledger_handshake_retry, sheetAction),
                    label
                )
            }
        }

    @Test
    fun aDeviceThatRefusesForGoodReadsAsSomethingWentWrongWithRetry() =
        runTest(dispatcher) {
            val vm =
                failingWith(
                    mockk<LedgerException.DeviceRefused>(relaxed = true) {
                        every { isTransient } returns false
                    }
                )

            val sheet = assertNotNull(vm.state.value.errorSheet)
            assertEquals(R.string.ledger_error_unknown_title, sheet.title.resourceId())
            assertEquals(R.string.ledger_error_unknown_message, sheet.message.resourceId())
            val button = vm.state.value.primaryButton
            assertEquals(R.string.ledger_handshake_retry, button.text.resourceId())
            assertTrue(button.isEnabled)
        }

    @Test
    fun aLostConnectionReadsAsADisconnectDuringSetupRatherThanAFailedPairing() =
        runTest(dispatcher) {
            val vm = failingWith(mockk<LedgerException.ConnectionFailed>(relaxed = true))

            val sheet = assertNotNull(vm.state.value.errorSheet)
            assertEquals(R.string.ledger_error_disconnected_title, sheet.title.resourceId())
            assertEquals(R.string.ledger_error_disconnected_message, sheet.message.resourceId())
        }

    @Test
    fun aHandshakeThatTimedOutReadsAsADisconnectDuringSetupWithTryAgainAndRetry() =
        runTest(dispatcher) {
            val vm = failingWith(LedgerPairingTimedOutException())

            val sheet = assertNotNull(vm.state.value.errorSheet)
            assertEquals(R.string.ledger_error_disconnected_title, sheet.title.resourceId())
            assertEquals(R.string.ledger_error_disconnected_message, sheet.message.resourceId())
            assertEquals(R.string.ledger_error_tryAgain, assertNotNull(sheet.primary).text.resourceId())
            assertEquals(
                R.string.ledger_handshake_retry,
                vm.state.value.primaryButton.text
                    .resourceId()
            )
        }

    @Test
    fun anIssueThatCannotBeRetriedOffersNoTryAgainAnywhere() =
        runTest(dispatcher) {
            val vm = failingWith(mockk<LedgerException.TransactionNotSignable>(relaxed = true))

            val sheet = assertNotNull(vm.state.value.errorSheet)
            assertNull(sheet.primary)
            assertNull(sheet.secondary)
            assertEquals(
                R.string.ledger_scan_select_cta,
                vm.state.value.primaryButton.text
                    .resourceId()
            )
            assertFalse(vm.state.value.primaryButton.isEnabled)
        }

    @Test
    fun aReboundAccountReplacesTheScreenWithConnected() =
        runTest(dispatcher) {
            val navigationRouter = mockk<NavigationRouter>(relaxed = true)
            val pairLedgerDevice =
                mockk<PairLedgerDeviceUseCase> {
                    coEvery { this@mockk.invoke(any(), any(), any()) } returns
                        PairLedgerDeviceResult.Rebound(mockk(relaxed = true))
                }
            val vm = vm(pairLedgerDevice = pairLedgerDevice, navigationRouter = navigationRouter)
            collect(vm)
            runCurrent()

            verify(exactly = 1) { navigationRouter.replace(LedgerConnectedArgs) }
            verify(exactly = 0) { navigationRouter.replace(HWNewOrActiveArgs(HWWalletEnrollment.Ledger)) }
            assertNull(vm.state.value.errorSheet)
        }

    @Test
    fun theWrongLedgerShowsItsIssueWithTryAgainAndGoesNowhere() =
        runTest(dispatcher) {
            val navigationRouter = mockk<NavigationRouter>(relaxed = true)
            val pairLedgerDevice =
                mockk<PairLedgerDeviceUseCase> {
                    coEvery { this@mockk.invoke(any(), any(), any()) } returns PairLedgerDeviceResult.WrongLedger
                }
            val vm = vm(pairLedgerDevice = pairLedgerDevice, navigationRouter = navigationRouter)
            collect(vm)
            runCurrent()

            val sheet = assertNotNull(vm.state.value.errorSheet)
            assertEquals(R.string.ledger_sign_error_wrongDevice_title, sheet.title.resourceId())
            assertEquals(R.string.ledger_sign_error_wrongDevice_message, sheet.message.resourceId())
            assertEquals(
                R.string.ledger_handshake_retry,
                vm.state.value.primaryButton.text
                    .resourceId()
            )
            assertFalse(vm.state.value.isConnecting)
            verify(exactly = 0) { navigationRouter.replace(*anyVararg()) }
        }

    @Test
    fun tryAgainRunsTheHandshakeAgainOnTheSameDevice() =
        runTest(dispatcher) {
            val navigationRouter = mockk<NavigationRouter>(relaxed = true)
            var attempts = 0
            val pairLedgerDevice =
                mockk<PairLedgerDeviceUseCase> {
                    coEvery { this@mockk.invoke(any(), any(), any()) } coAnswers {
                        attempts++
                        if (attempts == 1) {
                            throw mockk<LedgerException.WrongApp>(relaxed = true)
                        }
                        PairLedgerDeviceResult.Paired
                    }
                }
            val vm = vm(pairLedgerDevice = pairLedgerDevice, navigationRouter = navigationRouter)
            collect(vm)
            runCurrent()

            val sheet = assertNotNull(vm.state.value.errorSheet)
            assertEquals(R.string.ledger_error_tryAgain, assertNotNull(sheet.primary).text.resourceId())
            assertNotNull(sheet.primary).onClick()
            runCurrent()

            coVerify(exactly = 2) { pairLedgerDevice.invoke(device, account, any()) }
            verify(exactly = 1) { navigationRouter.replace(HWNewOrActiveArgs(HWWalletEnrollment.Ledger)) }
        }

    @Test
    fun dismissingTheSheetLeavesTheHeaderAndAnEnabledRetry() =
        runTest(dispatcher) {
            val vm = failingWith(mockk<LedgerException.UserRejected>(relaxed = true))

            assertNotNull(vm.state.value.errorSheet).onBack()
            runCurrent()

            assertNull(vm.state.value.errorSheet)
            assertFalse(vm.state.value.isConnecting)
            val button = vm.state.value.primaryButton
            assertEquals(R.string.ledger_handshake_retry, button.text.resourceId())
            assertTrue(button.isEnabled)
            assertEquals(
                R.string.ledger_handshake_title,
                vm.state.value.title
                    .resourceId()
            )
        }

    @Test
    fun anAccountAlreadyInTheWalletShowsTheAlreadyAddedSheet() =
        runTest(dispatcher) {
            val pairLedgerDevice =
                mockk<PairLedgerDeviceUseCase> {
                    coEvery { this@mockk.invoke(any(), any(), any()) } returns
                        PairLedgerDeviceResult.AlreadyAdded(mockk(relaxed = true))
                }
            val vm = vm(pairLedgerDevice = pairLedgerDevice)
            collect(vm)
            runCurrent()

            val sheet = assertNotNull(vm.state.value.errorSheet)
            assertEquals(R.string.ledger_error_alreadyAdded_title, sheet.title.resourceId())
            assertEquals(ButtonStyle.SECONDARY, assertNotNull(sheet.secondary).style)

            assertNotNull(sheet.secondary).onClick()
            runCurrent()

            assertNull(vm.state.value.errorSheet)
            assertEquals(
                R.string.ledger_error_alreadyAdded_primary,
                vm.state.value.primaryButton.text
                    .resourceId()
            )
        }

    @Test
    fun goToAccountSelectsTheExistingAccountAndUnwindsToTheRoot() =
        runTest(dispatcher) {
            val existing = mockk<WalletAccount>(relaxed = true)
            val selectWalletAccount = mockk<SelectWalletAccountUseCase> {
                coEvery { selectIfAllowed(existing, any()) } coAnswers { secondArg<() -> Boolean>()() }
            }
            val navigationRouter = mockk<NavigationRouter>(relaxed = true)
            val pairLedgerDevice =
                mockk<PairLedgerDeviceUseCase> {
                    coEvery { this@mockk.invoke(any(), any(), any()) } returns
                        PairLedgerDeviceResult.AlreadyAdded(existing)
                }
            val vm =
                vm(
                    pairLedgerDevice = pairLedgerDevice,
                    selectWalletAccount = selectWalletAccount,
                    navigationRouter = navigationRouter,
                )
            collect(vm)
            runCurrent()

            assertNotNull(
                vm.state.value.errorSheet
                    ?.primary
            ).onClick()
            runCurrent()

            coVerify(exactly = 1) { selectWalletAccount.selectIfAllowed(existing, any()) }
            verify(exactly = 0) { navigationRouter.back() }
            verify(exactly = 1) { navigationRouter.backToRoot() }
        }

    @Test
    fun accountSelectionWaitingForWalletWriteStopsOnBack() = runTest(dispatcher) {
        val entry = ActiveNavigationEntry("handshake", null)
        val active = MutableStateFlow<ActiveNavigationEntry?>(entry)
        val router = mockk<NavigationRouter>(relaxed = true) { every { activeEntry } returns active }
        val existing = mockk<WalletAccount>(relaxed = true)
        val select = mockk<SelectWalletAccountUseCase>(relaxed = true)
        val pair = mockk<PairLedgerDeviceUseCase> {
            coEvery { this@mockk.invoke(any(), any(), any()) } returns PairLedgerDeviceResult.AlreadyAdded(existing)
        }
        val vm = vm(pair, select, navigationRouter = router, sourceEntryId = entry.id)
        collect(vm)
        runCurrent()

        val releaseWrite = CompletableDeferred<Unit>()
        backgroundScope.launch { enrollment.access.write(enrollment.owner) { releaseWrite.await() } }
        runCurrent()
        assertNotNull(vm.state.value.errorSheet?.primary).onClick()
        runCurrent()
        coVerify(exactly = 0) { select.selectIfAllowed(any(), any()) }

        vm.state.value.onBack()
        runCurrent()
        active.value = ActiveNavigationEntry("picker", null)
        releaseWrite.complete(Unit)
        runCurrent()
        coVerify(exactly = 0) { select.selectIfAllowed(any(), any()) }
    }

    @Test
    fun accountSelectionRechecksOwnershipWhenDeferredPersistenceStarts() = runTest(dispatcher) {
        val entry = ActiveNavigationEntry("handshake", null)
        val active = MutableStateFlow<ActiveNavigationEntry?>(entry)
        val router = mockk<NavigationRouter>(relaxed = true) { every { activeEntry } returns active }
        val existing = mockk<WalletAccount>(relaxed = true)
        val pair = mockk<PairLedgerDeviceUseCase> {
            coEvery { this@mockk.invoke(any(), any(), any()) } returns PairLedgerDeviceResult.AlreadyAdded(existing)
        }
        val releaseWrite = CompletableDeferred<Unit>()
        val select = mockk<SelectWalletAccountUseCase> {
            coEvery { selectIfAllowed(existing, any()) } coAnswers {
                val canCommit = secondArg<() -> Boolean>()
                assertTrue(canCommit())
                releaseWrite.await()
                assertFalse(canCommit())
                false
            }
        }
        val vm = vm(pair, select, navigationRouter = router, sourceEntryId = entry.id)
        collect(vm)
        runCurrent()

        assertNotNull(vm.state.value.errorSheet?.primary).onClick()
        runCurrent()
        coVerify(exactly = 1) { select.selectIfAllowed(existing, any()) }
        active.value = entry.copy(hostResumed = false)
        releaseWrite.complete(Unit)
        runCurrent()
        active.value = entry
        runCurrent()

        assertNotNull(vm.state.value.errorSheet?.primary)
        verify(exactly = 0) { router.backToRoot() }
    }

    @Test
    fun accountSelectionWriteFailureReportsErrorAndKeepsRetry() = runTest(dispatcher) {
        val existing = mockk<WalletAccount>(relaxed = true)
        val failure = IOException("Synthetic account write failure")
        val pair = mockk<PairLedgerDeviceUseCase> {
            coEvery { this@mockk.invoke(any(), any(), any()) } returns PairLedgerDeviceResult.AlreadyAdded(existing)
        }
        val select = mockk<SelectWalletAccountUseCase> {
            coEvery { selectIfAllowed(existing, any()) } throws failure andThen true
        }
        val router = mockk<NavigationRouter>(relaxed = true)
        val error = mockk<NavigateToErrorUseCase>(relaxed = true)
        val vm = vm(pair, select, navigationRouter = router, navigateToError = error)
        collect(vm)
        runCurrent()

        assertNotNull(vm.state.value.errorSheet?.primary).onClick()
        runCurrent()
        verify(exactly = 1) { error.invoke(ErrorArgs.General(failure), any()) }
        verify(exactly = 0) { router.backToRoot() }

        assertNotNull(vm.state.value.errorSheet?.primary).onClick()
        runCurrent()
        coVerify(exactly = 2) { select.selectIfAllowed(existing, any()) }
        verify(exactly = 1) { router.backToRoot() }
    }

    @Test
    fun cancellingTheAlreadyAddedSheetRevokesItsQueuedSelection() = runTest(dispatcher) {
        val existing = mockk<WalletAccount>(relaxed = true)
        val router = mockk<NavigationRouter>(relaxed = true)
        val pair = mockk<PairLedgerDeviceUseCase> {
            coEvery { this@mockk.invoke(any(), any(), any()) } returns PairLedgerDeviceResult.AlreadyAdded(existing)
        }
        val finishWrite = CompletableDeferred<Unit>()
        val select = mockk<SelectWalletAccountUseCase> {
            coEvery { selectIfAllowed(existing, any()) } coAnswers {
                val canCommit = secondArg<() -> Boolean>()
                assertTrue(canCommit())
                withContext(NonCancellable) {
                    finishWrite.await()
                    assertFalse(canCommit())
                    false
                }
            }
        }
        val vm = vm(pair, select, navigationRouter = router)
        collect(vm)
        runCurrent()

        val sheet = assertNotNull(vm.state.value.errorSheet)
        assertNotNull(sheet.primary).onClick()
        runCurrent()
        coVerify(exactly = 1) { select.selectIfAllowed(existing, any()) }
        assertNotNull(sheet.secondary).onClick()
        finishWrite.complete(Unit)
        runCurrent()

        assertNull(vm.state.value.errorSheet)
        assertTrue(vm.state.value.primaryButton.isEnabled)
        verify(exactly = 0) { router.backToRoot() }
    }

    @Test
    fun pausedHostKeepsTheFailureForTheOriginalActionUntilThatActionIsDismissed() = runTest(dispatcher) {
        val entry = ActiveNavigationEntry("handshake", null)
        val active = MutableStateFlow<ActiveNavigationEntry?>(entry)
        val commands = mutableListOf<NavigationCommand>()
        val router = mockk<NavigationRouter>(relaxed = true) {
            every { activeEntry } returns active
            every { pendingNavigation } returns null
            every { custom(any()) } answers {
                firstArg<(NavBackStackEntry?) -> NavigationCommand?>()(null)?.let(commands::add)
            }
        }
        val existing = mockk<WalletAccount>(relaxed = true)
        val pair = mockk<PairLedgerDeviceUseCase> {
            coEvery { this@mockk.invoke(any(), any(), any()) } returns PairLedgerDeviceResult.AlreadyAdded(existing)
        }
        val finishWrite = CompletableDeferred<Unit>()
        val select = mockk<SelectWalletAccountUseCase> {
            coEvery { selectIfAllowed(existing, any()) } coAnswers {
                assertTrue(secondArg<() -> Boolean>()())
                finishWrite.await()
                throw IOException("Synthetic failed commit after pause")
            }
        }
        val error = NavigateToErrorUseCase(router)
        val vm = vm(pair, select, navigationRouter = router, navigateToError = error, sourceEntryId = entry.id)
        collect(vm)
        runCurrent()

        val sheet = assertNotNull(vm.state.value.errorSheet)
        assertNotNull(sheet.primary).onClick()
        runCurrent()
        active.value = entry.copy(hostResumed = false)
        finishWrite.complete(Unit)
        runCurrent()

        val pending = assertIs<NavigationCommand.ForEntry>(commands.single())
        assertEquals(entry.id, pending.sourceEntryId)
        active.value = entry
        assertTrue(pending.isStillAllowed())
        sheet.onBack()
        runCurrent()
        assertFalse(pending.isStillAllowed())
    }

    @Test
    fun deniedPermissionsShowThePermissionsSheetAndGrantingThemRestartsTheHandshake() =
        runTest(dispatcher) {
            val pending = CompletableDeferred<PairLedgerDeviceResult>()
            val pairLedgerDevice =
                mockk<PairLedgerDeviceUseCase> {
                    coEvery { this@mockk.invoke(any(), any(), any()) } coAnswers { pending.await() }
                }
            val vm = vm(pairLedgerDevice = pairLedgerDevice)
            collect(vm)
            runCurrent()

            vm.onPermissionsDenied(false)
            runCurrent()
            val sheet = assertNotNull(vm.state.value.errorSheet)
            assertEquals(R.string.ledger_error_permissions_title, sheet.title.resourceId())
            assertEquals(R.string.ledger_error_permissions_cta, assertNotNull(sheet.primary).text.resourceId())
            assertFalse(vm.state.value.isConnecting)

            vm.onPermissionsGranted()
            runCurrent()

            assertTrue(vm.state.value.isConnecting)
            assertNull(vm.state.value.errorSheet)
            coVerify(exactly = 2) { pairLedgerDevice.invoke(device, account, any()) }
        }

    @Test
    fun retryPairsTheSameDeviceAgainAndWaitsBehindADisabledConnect() =
        runTest(dispatcher) {
            val pending = CompletableDeferred<PairLedgerDeviceResult>()
            var attempts = 0
            val pairLedgerDevice =
                mockk<PairLedgerDeviceUseCase> {
                    coEvery { this@mockk.invoke(any(), any(), any()) } coAnswers {
                        attempts++
                        if (attempts == 1) {
                            throw mockk<LedgerException.UserRejected>(relaxed = true)
                        }
                        pending.await()
                    }
                }
            val vm = vm(pairLedgerDevice = pairLedgerDevice)
            collect(vm)
            runCurrent()
            assertNotNull(vm.state.value.errorSheet).onBack()
            runCurrent()

            vm.state.value.primaryButton
                .onClick()
            runCurrent()

            coVerify(exactly = 2) { pairLedgerDevice.invoke(device, account, any()) }
            assertTrue(vm.state.value.isConnecting)
            assertNull(vm.state.value.errorSheet)
            assertEquals(
                R.string.ledger_scan_select_cta,
                vm.state.value.primaryButton.text
                    .resourceId()
            )
            assertFalse(vm.state.value.primaryButton.isEnabled)
        }
}

@OptIn(ExperimentalCoroutinesApi::class)
class LedgerHandshakeLifecycleVMTest : LedgerHandshakeVMFixture() {
    @Test
    fun aResumeWhileTheHandshakeRunsDoesNotStartASecondOne() =
        runTest(dispatcher) {
            val pending = CompletableDeferred<PairLedgerDeviceResult>()
            val pairLedgerDevice =
                mockk<PairLedgerDeviceUseCase> {
                    coEvery { this@mockk.invoke(any(), any(), any()) } coAnswers { pending.await() }
                }
            val vm = vm(pairLedgerDevice = pairLedgerDevice)
            collect(vm)
            runCurrent()

            vm.onPermissionsGranted()
            runCurrent()

            coVerify(exactly = 1) { pairLedgerDevice.invoke(device, account, any()) }
        }

    @Test
    fun aRestartWhileTheHandshakeRunsLeavesItAloneEvenWithoutASelectedDevice() =
        runTest(dispatcher) {
            val pending = CompletableDeferred<PairLedgerDeviceResult>()
            val navigationRouter = mockk<NavigationRouter>(relaxed = true)
            val pairLedgerDevice =
                mockk<PairLedgerDeviceUseCase> {
                    coEvery { this@mockk.invoke(any(), any(), any()) } coAnswers { pending.await() }
                }
            val ledgerSelectedDeviceRepository =
                mockk<LedgerSelectedDeviceRepository>(relaxed = true) {
                    every { get() } returnsMany listOf(device, null)
                    every { getZip32AccountIndex() } returnsMany listOf(account, null)
                }
            val vm =
                LedgerHandshakeVM(
                    application = mockk<Application>(relaxed = true),
                    pairLedgerDevice = pairLedgerDevice,
                    walletEnrollment = enrollment.access,
                    appAccess = appAccess,
                    repairTargetRepository = LedgerRepairTargetRepositoryImpl(),
                    selectWalletAccount = mockk(relaxed = true),
                    ledgerSelectedDeviceRepository = ledgerSelectedDeviceRepository,
                    navigateToError = mockk(relaxed = true),
                    navigationRouter = navigationRouter,
                )
            collect(vm)
            runCurrent()

            vm.onBluetoothEnabled()
            runCurrent()

            verify(exactly = 0) { navigationRouter.backToRoot() }
            coVerify(exactly = 1) { pairLedgerDevice.invoke(device, account, any()) }
            assertTrue(vm.state.value.isConnecting)
        }

    @Test
    fun bluetoothOffAsksTheSystemToTurnItOnAndRetriesOnceItIs() =
        runTest(dispatcher) {
            val entry = ActiveNavigationEntry("handshake", null)
            val active = MutableStateFlow<ActiveNavigationEntry?>(entry)
            val router = mockk<NavigationRouter>(relaxed = true) { every { activeEntry } returns active }
            var attempts = 0
            val pairLedgerDevice =
                mockk<PairLedgerDeviceUseCase> {
                    coEvery { this@mockk.invoke(any(), any(), any()) } coAnswers {
                        attempts++
                        if (attempts == 1) {
                            throw mockk<LedgerException.BluetoothDisabled>(relaxed = true)
                        }
                        CompletableDeferred<PairLedgerDeviceResult>().await()
                    }
                }
            val vm = vm(pairLedgerDevice = pairLedgerDevice, navigationRouter = router, sourceEntryId = entry.id)
            collect(vm)
            runCurrent()

            val sheet = assertNotNull(vm.state.value.errorSheet)
            assertEquals(R.string.ledger_error_bluetoothOff_title, sheet.title.resourceId())
            assertNotNull(sheet.primary).onClick()
            runCurrent()
            assertNull(vm.state.value.errorSheet)
            assertEquals(1, vm.state.value.enableBluetoothRequest?.sequence)

            active.value = entry.copy(hostResumed = false)
            vm.onBluetoothEnableDeclined()
            runCurrent()
            assertNull(vm.state.value.errorSheet)
            active.value = entry
            runCurrent()
            assertNotNull(vm.state.value.errorSheet)

            assertNotNull(vm.state.value.errorSheet?.primary).onClick()
            active.value = entry.copy(hostResumed = false)
            vm.onBluetoothEnabled()
            runCurrent()
            coVerify(exactly = 1) { pairLedgerDevice.invoke(device, account, any()) }
            active.value = entry
            runCurrent()
            assertTrue(vm.state.value.isConnecting)
            coVerify(exactly = 2) { pairLedgerDevice.invoke(device, account, any()) }
        }

    @Suppress("TooGenericExceptionThrown")
    @Test
    fun aNonLedgerFailureGoesToTheGeneralErrorScreenAndLeavesARetryBehind() =
        runTest(dispatcher) {
            val navigateToError = mockk<NavigateToErrorUseCase>(relaxed = true)
            val failure = IllegalStateException("boom")
            val pairLedgerDevice =
                mockk<PairLedgerDeviceUseCase> {
                    coEvery { this@mockk.invoke(any(), any(), any()) } throws failure
                }
            val vm = vm(pairLedgerDevice = pairLedgerDevice, navigateToError = navigateToError)
            collect(vm)
            runCurrent()

            verify(exactly = 1) { navigateToError.invoke(ErrorArgs.General(failure), any()) }
            assertNull(vm.state.value.errorSheet)
            assertTrue(vm.state.value.primaryButton.isEnabled)
        }

    @Test
    fun backReturnsToTheOpenTheAppScreen() =
        runTest(dispatcher) {
            val navigationRouter = mockk<NavigationRouter>(relaxed = true)
            val vm = failingWith(mockk<LedgerException.UserRejected>(relaxed = true), navigationRouter)

            vm.state.value.onBack()
            runCurrent()

            verify(exactly = 1) { navigationRouter.back() }
        }

    @Test
    fun backCancelsARunningHandshake() =
        runTest(dispatcher) {
            var isCancelled = false
            val navigationRouter = mockk<NavigationRouter>(relaxed = true)
            val pairLedgerDevice =
                mockk<PairLedgerDeviceUseCase> {
                    coEvery { this@mockk.invoke(any(), any(), any()) } coAnswers {
                        try {
                            awaitCancellation()
                        } finally {
                            isCancelled = true
                        }
                    }
                }
            val vm = vm(pairLedgerDevice = pairLedgerDevice, navigationRouter = navigationRouter)
            collect(vm)
            runCurrent()
            assertFalse(isCancelled)

            vm.state.value.onBack()
            runCurrent()

            assertTrue(isCancelled)
            verify(exactly = 1) { navigationRouter.back() }
        }

    /**
     * The device can still answer while the screen is on its way out: a pairing that completes
     * after back must not replace the open-the-app screen the user returned to.
     */
    @Test
    fun aPairingThatCompletesAfterBackDoesNotNavigate() =
        runTest(dispatcher) {
            val navigationRouter = mockk<NavigationRouter>(relaxed = true)
            val pending = CompletableDeferred<PairLedgerDeviceResult>()
            val pairLedgerDevice =
                mockk<PairLedgerDeviceUseCase> {
                    coEvery { this@mockk.invoke(any(), any(), any()) } coAnswers {
                        withContext(NonCancellable) { pending.await() }
                    }
                }
            val vm = vm(pairLedgerDevice = pairLedgerDevice, navigationRouter = navigationRouter)
            collect(vm)
            runCurrent()

            vm.state.value.onBack()
            runCurrent()
            pending.complete(PairLedgerDeviceResult.Paired)
            runCurrent()

            verify(exactly = 1) { navigationRouter.back() }
            verify(exactly = 0) { navigationRouter.replace(*anyVararg()) }
            verify(exactly = 0) { navigationRouter.forward(*anyVararg()) }
            assertNull(vm.state.value.errorSheet)
        }

    @Test
    fun aBindingFailureThatCompletesAfterBackDoesNotShowAnError() = runTest(dispatcher) {
        val router = mockk<NavigationRouter>(relaxed = true)
        val navigateToError = mockk<NavigateToErrorUseCase>(relaxed = true)
        val pending = CompletableDeferred<Unit>()
        val pairLedgerDevice = mockk<PairLedgerDeviceUseCase> {
            coEvery { this@mockk.invoke(any(), any(), any()) } coAnswers {
                withContext(NonCancellable) {
                    pending.await()
                    throw IOException("Binding write failed")
                }
            }
        }
        val vm = vm(pairLedgerDevice = pairLedgerDevice, navigationRouter = router, navigateToError = navigateToError)
        collect(vm)
        runCurrent()
        assertTrue(vm.state.value.isConnecting)

        vm.state.value.onBack()
        pending.complete(Unit)
        runCurrent()

        verify(exactly = 1) { router.back() }
        verify(exactly = 0) { navigateToError.invoke(any(), any()) }
        assertNull(vm.state.value.errorSheet)
    }

    @Test
    fun leavingTheScreenCancelsARunningHandshake() =
        runTest(dispatcher) {
            var isCancelled = false
            val pairLedgerDevice =
                mockk<PairLedgerDeviceUseCase> {
                    coEvery { this@mockk.invoke(any(), any(), any()) } coAnswers {
                        try {
                            awaitCancellation()
                        } finally {
                            isCancelled = true
                        }
                    }
                }
            val vm = vm(pairLedgerDevice = pairLedgerDevice)
            collect(vm)
            runCurrent()
            assertFalse(isCancelled)

            vm.triggerOnCleared()
            runCurrent()

            assertTrue(isCancelled)
        }
}

@OptIn(ExperimentalCoroutinesApi::class)
abstract class LedgerHandshakeVMFixture {
    internal val enrollment = LedgerEnrollmentFixture()
    protected val appAccess = mockk<AppAccessSession> {
        every { captureCurrentGrant() } returns { true }
        every { grantChanges() } returns flowOf(Unit)
    }
    protected val dispatcher = StandardTestDispatcher()

    protected val device =
        LedgerBluetoothDevice(
            model = LedgerDeviceModel.NANO_X,
            name = "Ledger Device",
            identifier = "AA",
            rssi = -40,
        )

    protected val account = Zip32AccountIndex.new(3)

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    protected fun TestScope.failingWith(
        exception: Exception,
        navigationRouter: NavigationRouter = mockk(relaxed = true),
    ): LedgerHandshakeVM {
        val pairLedgerDevice =
            mockk<PairLedgerDeviceUseCase> {
                coEvery { this@mockk.invoke(any(), any(), any()) } throws exception
            }
        val vm = vm(pairLedgerDevice = pairLedgerDevice, navigationRouter = navigationRouter)
        collect(vm)
        runCurrent()
        return vm
    }

    protected fun StringResource.resourceId(): Int = (this as StringResource.ByResource).resource

    /**
     * `onCleared` is protected on `ViewModel`, and the test needs the real disposal path rather
     * than a stand-in for it.
     */
    protected fun LedgerHandshakeVM.triggerOnCleared() {
        LedgerHandshakeVM::class.java
            .getDeclaredMethod("onCleared")
            .apply { isAccessible = true }
            .invoke(this)
    }

    protected fun TestScope.collect(vm: LedgerHandshakeVM) {
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect { } }
    }

    protected fun vm(
        pairLedgerDevice: PairLedgerDeviceUseCase = mockk(relaxed = true),
        selectWalletAccount: SelectWalletAccountUseCase = mockk(relaxed = true),
        navigateToError: NavigateToErrorUseCase = mockk(relaxed = true),
        navigationRouter: NavigationRouter = mockk(relaxed = true),
        selectedDevice: LedgerBluetoothDevice? = device,
        sourceEntryId: String? = null,
        repairTargetRepository: LedgerRepairTargetRepository = LedgerRepairTargetRepositoryImpl(),
    ) = LedgerHandshakeVM(
        application = mockk<Application>(relaxed = true),
        pairLedgerDevice = pairLedgerDevice,
        walletEnrollment = enrollment.access,
        appAccess = appAccess,
        repairTargetRepository = repairTargetRepository,
        selectWalletAccount = selectWalletAccount,
        ledgerSelectedDeviceRepository =
            mockk<LedgerSelectedDeviceRepository>(relaxed = true) {
                every { get() } returns selectedDevice
                every { getZip32AccountIndex() } returns account.takeIf { selectedDevice != null }
            },
        navigateToError = navigateToError,
        navigationRouter = navigationRouter,
        sourceEntryId = sourceEntryId,
    )
}

private const val WRONG_APP_STATUS = 0x6E00
