package co.electriccoin.zcash.ui.screen.viewingkey

import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.usecase.SubmitViewOnlyKeyResult
import co.electriccoin.zcash.ui.common.usecase.SubmitViewOnlyKeyUseCase
import co.electriccoin.zcash.ui.common.usecase.ViewOnlyKeyCheckException
import co.electriccoin.zcash.ui.screen.connecthw.HWWalletEnrollment
import co.electriccoin.zcash.ui.screen.connecthw.date.HWDateArgs
import co.electriccoin.zcash.ui.screen.error.ErrorArgs
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import co.electriccoin.zcash.ui.screen.scan.ImageToQrCodeResult
import co.electriccoin.zcash.ui.screen.scan.ScanValidationState
import co.electriccoin.zcash.ui.screen.viewingkey.alreadyimported.AlreadyImportedVKArgs
import co.electriccoin.zcash.ui.screen.viewingkey.scan.ScanVKVM
import io.mockk.coEvery
import io.mockk.every
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.flowOf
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
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * The scanner takes the first importable key and replaces itself with the birthday date screen; a
 * code that is not one opens the invalid-code sheet, which pauses further results until it is
 * closed. A key the SDK fails to read stops the scanner and opens the general error screen on the
 * paste screen.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ScanVKVMTest {
    private val navigationRouter = mockk<NavigationRouter>(relaxed = true)

    private val results = mutableMapOf<String, SubmitViewOnlyKeyResult>()

    private val submit =
        mockk<SubmitViewOnlyKeyUseCase> {
            coEvery { deliverReviewedKey(any(), any(), any()) } coAnswers {
                if (firstArg<String>() == UNREADABLE) throw ViewOnlyKeyCheckException()
                if (secondArg<() -> Boolean>()()) {
                    thirdArg<suspend (SubmitViewOnlyKeyResult, () -> Unit) -> Unit>()(results.getValue(firstArg())) {}
                }
            }
        }

    private val navigateToError = mockk<NavigateToErrorUseCase>(relaxed = true)

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
        results[KEY] = SubmitViewOnlyKeyResult.Accepted
        results[OTHER_KEY] = SubmitViewOnlyKeyResult.Accepted
        results[HELD_KEY] = SubmitViewOnlyKeyResult.AlreadyImported
        results[GARBAGE] = SubmitViewOnlyKeyResult.Invalid
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun theFirstImportableKeyReplacesTheScannerWithTheBirthdayDate() =
        runTest {
            val vm = vm()
            collect(vm)

            vm.onScanned(KEY)
            vm.onScanned(OTHER_KEY)
            runCurrent()

            verify(exactly = 1) { navigationRouter.replace(HWDateArgs(HWWalletEnrollment.ViewOnly)) }
            coVerify(exactly = 1) { submit.deliverReviewedKey(any(), any(), any()) }
            assertEquals(ScanValidationState.VALID, vm.state.value.validation)
        }

    @Test
    fun aKeyTheWalletHoldsReplacesTheScannerWithTheAlreadyImportedSheet() =
        runTest {
            val vm = vm()
            collect(vm)

            vm.onScanned(HELD_KEY)
            runCurrent()

            verify(exactly = 1) { navigationRouter.replace(AlreadyImportedVKArgs) }
        }

    @Test
    fun anInvalidCodeOpensTheSheetAndPausesScanningUntilScanAgain() =
        runTest {
            val vm = vm()
            collect(vm)

            vm.onScanned(GARBAGE)
            runCurrent()
            val sheet = assertNotNull(vm.invalidQrSheet.value)

            assertNull(vm.onScanned(KEY))
            runCurrent()
            verify(exactly = 0) { navigationRouter.replace(any()) }

            sheet.primaryAction.onClick()
            runCurrent()
            assertNull(vm.invalidQrSheet.value)

            vm.onScanned(KEY)
            runCurrent()
            verify(exactly = 1) { navigationRouter.replace(HWDateArgs(HWWalletEnrollment.ViewOnly)) }
        }

    @Test
    fun aKeyTheSdkCannotReadReturnsToThePasteScreenWithTheErrorScreenNotTheSheet() =
        runTest {
            val vm = vm()
            collect(vm)

            vm.onScanned(UNREADABLE)
            runCurrent()

            assertNull(vm.invalidQrSheet.value)
            verify(exactly = 1) { navigationRouter.back() }
            verify(exactly = 1) {
                navigateToError(match { assertIs<ErrorArgs.General>(it).exception is ViewOnlyKeyCheckException }, any())
            }

            vm.onScanned(KEY)
            runCurrent()
            verify(exactly = 0) { navigationRouter.replace(any()) }
            coVerify(exactly = 1) { submit.deliverReviewedKey(any(), any(), any()) }
        }

    @Test
    fun pasteInsteadHidesTheSheetThenReturnsToThePasteScreen() =
        runTest {
            val vm = vm()
            collect(vm)
            vm.onScanned(GARBAGE)
            runCurrent()

            assertNotNull(assertNotNull(vm.invalidQrSheet.value).secondaryAction).onClick()
            runCurrent()
            assertNull(vm.invalidQrSheet.value)
            verify(exactly = 0) { navigationRouter.back() }
            assertNull(vm.onScanned(KEY))
            assertNull(vm.onImageScanned(ImageToQrCodeResult.SingleCode(OTHER_KEY)))
            coVerify(exactly = 1) { submit.deliverReviewedKey(GARBAGE, any(), any()) }

            advanceTimeBy(HIDE_DELAY_MS)
            runCurrent()
            verify(exactly = 1) { navigationRouter.back() }
        }

    @Test
    fun imagesWithoutExactlyOneCodeReportItInline() =
        runTest {
            val vm = vm()
            collect(vm)

            vm.onImageScanned(ImageToQrCodeResult.MultipleCodes)
            runCurrent()
            assertEquals(ScanValidationState.SEVERAL_CODES_FOUND, vm.state.value.validation)

            vm.onImageScanned(ImageToQrCodeResult.NoCode)
            runCurrent()
            assertEquals(ScanValidationState.INVALID_IMAGE, vm.state.value.validation)
        }

    @Test
    fun anImageWithAKeyIsHandledLikeAScan() =
        runTest {
            val vm = vm()
            collect(vm)

            vm.onImageScanned(ImageToQrCodeResult.SingleCode(KEY))
            runCurrent()

            verify(exactly = 1) { navigationRouter.replace(HWDateArgs(HWWalletEnrollment.ViewOnly)) }
        }

    @Test
    fun backLeavesTheScanner() =
        runTest {
            val vm = vm()
            collect(vm)

            vm.state.value.onBack()
            runCurrent()

            verify(exactly = 1) { navigationRouter.back() }
        }

    @Test
    fun backDuringTheCheckCancelsItSoNothingNavigatesLater() =
        runTest {
            val gate = CompletableDeferred<SubmitViewOnlyKeyResult>()
            coEvery { submit.deliverReviewedKey(HELD_KEY, any(), any()) } coAnswers {
                thirdArg<suspend (SubmitViewOnlyKeyResult, () -> Unit) -> Unit>()(gate.await()) {}
            }
            val vm = vm()
            collect(vm)
            vm.onScanned(HELD_KEY)
            runCurrent()

            vm.state.value.onBack()
            gate.complete(SubmitViewOnlyKeyResult.Accepted)
            runCurrent()

            verify(exactly = 1) { navigationRouter.back() }
            verify(exactly = 0) { navigationRouter.replace(any()) }
            verify(exactly = 0) { navigateToError(any(), any()) }
        }

    @Test
    fun explicitBackCancelsTheDelayedPastePop() = runTest {
        val vm = vm()
        collect(vm)
        vm.onScanned(GARBAGE)
        runCurrent()
        assertNotNull(assertNotNull(vm.invalidQrSheet.value).secondaryAction).onClick()
        runCurrent()

        vm.state.value.onBack()
        runCurrent()
        advanceTimeBy(HIDE_DELAY_MS)
        runCurrent()

        verify(exactly = 1) { navigationRouter.back() }
        verify(exactly = 0) { navigationRouter.replace(any()) }
    }

    @Test
    fun anExpiredGalleryOrCameraPermitAdmitsNoKeyAndLeavesFreshRetryAvailable() = runTest {
        val vm = vm()
        collect(vm)
        assertNull(vm.onImageScanned(ImageToQrCodeResult.SingleCode(KEY)) { false })
        assertNull(vm.onScanned(KEY) { false })
        coVerify(exactly = 0) { submit.deliverReviewedKey(any(), any(), any()) }
        vm.onScanned(KEY)
        runCurrent()
        verify(exactly = 1) { navigationRouter.replace(HWDateArgs(HWWalletEnrollment.ViewOnly)) }
    }

    @Test
    fun aGalleryResultRetiresARevokedCameraCheck() = runTest {
        verifyGallerySupersedesCamera(cameraRevoked = true)
    }

    @Test
    fun aGalleryResultTakesPriorityOverCameraWorkStartedDuringDecoding() = runTest {
        verifyGallerySupersedesCamera(cameraRevoked = false)
    }

    private fun TestScope.verifyGallerySupersedesCamera(cameraRevoked: Boolean) {
        val waiting = CompletableDeferred<Unit>()
        var cameraOwnsInput = true
        var cameraExited = false
        coEvery { submit.deliverReviewedKey(HELD_KEY, any(), any()) } coAnswers {
            try {
                waiting.await()
                error("Superseded camera work was expected to be cancelled")
            } finally {
                cameraExited = true
            }
        }
        val vm = vm()
        collect(vm)
        vm.onScanned(HELD_KEY) { cameraOwnsInput }
        runCurrent()
        cameraOwnsInput = !cameraRevoked

        assertNotNull(vm.onImageScanned(ImageToQrCodeResult.SingleCode(KEY)) { true })
        runCurrent()

        assertEquals(true, cameraExited)
        coVerify(exactly = 1) { submit.deliverReviewedKey(KEY, any(), any()) }
        verify(exactly = 1) { navigationRouter.replace(HWDateArgs(HWWalletEnrollment.ViewOnly)) }
        verify(exactly = 0) { navigationRouter.replace(AlreadyImportedVKArgs) }
    }

    private fun vm() =
        ScanVKVM(
            submitViewOnlyKey = submit,
            navigationRouter = navigationRouter,
            navigateToError = navigateToError,
            appAccess = mockk<AppAccessSession> {
                every { captureCurrentGrant() } returns { true }
                every { grantChanges() } returns flowOf(Unit)
            },
        )

    private fun TestScope.collect(vm: ScanVKVM) {
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect { } }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.invalidQrSheet.collect { } }
        runCurrent()
    }

    private companion object {
        const val KEY = "uview1scannedfixture"
        const val OTHER_KEY = "uview1otherfixture"
        const val HELD_KEY = "uview1heldfixture"
        const val GARBAGE = "https://example.com"
        const val UNREADABLE = "uview1unreadablefixture"
        const val HIDE_DELAY_MS = 351L
    }
}
