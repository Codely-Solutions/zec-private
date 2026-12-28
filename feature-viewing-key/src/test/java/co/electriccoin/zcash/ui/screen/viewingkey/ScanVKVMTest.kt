package co.electriccoin.zcash.ui.screen.viewingkey

import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.usecase.SubmitViewOnlyKeyResult
import co.electriccoin.zcash.ui.common.usecase.SubmitViewOnlyKeyUseCase
import co.electriccoin.zcash.ui.common.usecase.ViewOnlyKeyCheckException
import co.electriccoin.zcash.ui.screen.connecthw.HWWalletEnrollment
import co.electriccoin.zcash.ui.screen.connecthw.date.HWDateArgs
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import co.electriccoin.zcash.ui.screen.scan.ImageToQrCodeResult
import co.electriccoin.zcash.ui.screen.scan.ScanValidationState
import co.electriccoin.zcash.ui.screen.viewingkey.alreadyimported.AlreadyImportedVKArgs
import co.electriccoin.zcash.ui.screen.viewingkey.scan.ScanVKVM
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain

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
            coEvery { this@mockk.invoke(any(), any(), any()) } answers {
                if (firstArg<String>() == UNREADABLE) throw ViewOnlyKeyCheckException()
                results.getValue(firstArg())
            }
        }

    private val navigateToError = mockk<NavigateToErrorUseCase>(relaxed = true)

    @BeforeTest
    fun setUp() {
        navigationRouter.collectImportCommands()
        Dispatchers.setMain(StandardTestDispatcher())
        results[KEY] = SubmitViewOnlyKeyResult.Accepted("test")
        results[OTHER_KEY] = SubmitViewOnlyKeyResult.Accepted("test")
        results[HELD_KEY] = SubmitViewOnlyKeyResult.AlreadyImported
        results[GARBAGE] = SubmitViewOnlyKeyResult.Invalid
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun restoredImageTakesPriorityOverStationaryInvalidFrames() = runTest {
        val vm = vm()
        collect(vm)
        val camera = vm.gallery.cameraPermission()
        requireNotNull(vm.gallery.begin({ true }) { _, _ -> error("old Activity") })
        vm.onScanned(GARBAGE, camera)
        vm.onScanned(GARBAGE)
        runCurrent()
        assertNull(vm.invalidQrSheet.value)
        val restored = requireNotNull(vm.gallery.restore { image, _ -> vm.onImageScanned(image) })
        restored(ImageToQrCodeResult.SingleCode(KEY))
        runCurrent()
        assertEquals(ScanValidationState.VALID, vm.state.value.validation)
        assertEquals(false, vm.gallery.pending)
        coVerify(exactly = 1) { submit.invoke(KEY, any(), any()) }
    }

    @Test
    fun theFirstImportableKeyReplacesTheScannerWithTheBirthdayDate() =
        runTest {
            val vm = vm()
            collect(vm)

            vm.onScanned(KEY)
            vm.onScanned(OTHER_KEY)
            runCurrent()

            verify(exactly = 1) { navigationRouter.replace(HWDateArgs(HWWalletEnrollment.ViewOnly("test"))) }
            coVerify(exactly = 1) { submit.invoke(any(), any(), any()) }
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

            vm.onScanned(KEY)
            runCurrent()
            verify(exactly = 0) { navigationRouter.replace(any()) }

            sheet.primaryAction.onClick()
            runCurrent()
            assertNull(vm.invalidQrSheet.value)

            vm.onScanned(KEY)
            runCurrent()
            verify(exactly = 1) { navigationRouter.replace(HWDateArgs(HWWalletEnrollment.ViewOnly("test"))) }
        }

    @Test
    fun aKeyTheSdkCannotReadReturnsToThePasteScreenWithTheErrorScreenNotTheSheet() =
        runTest {
            val vm = vm()
            collect(vm)

            coEvery { navigateToError.replaceFromScan(any(), any(), any()) } returns true
            vm.onScanned(UNREADABLE)
            runCurrent()

            assertNull(vm.invalidQrSheet.value)
            verify(exactly = 0) { navigationRouter.back() }
            coVerify(exactly = 1) {
                navigateToError.replaceFromScan(any(), any(), match { it.exception is ViewOnlyKeyCheckException })
            }

            vm.onScanned(KEY)
            runCurrent()
            verify(exactly = 0) { navigationRouter.replace(any()) }
            coVerify(exactly = 1) { submit.invoke(any(), any(), any()) }
        }

    @Test
    fun pasteInsteadHidesTheSheetThenReturnsToThePasteScreen() =
        runTest {
            val vm = vm()
            collect(vm)
            vm.onScanned(GARBAGE)
            runCurrent()

            val queue = mutableListOf<() -> Unit>()
            navigationRouter.collectImportCommands(queue = queue)
            assertNotNull(assertNotNull(vm.invalidQrSheet.value).secondaryAction).onClick()
            runCurrent()
            assertNull(vm.invalidQrSheet.value)
            verify(exactly = 0) { navigationRouter.back() }

            assertFalse(vm.canPickImage)
            vm.onScanned(KEY)
            advanceTimeBy(HIDE_DELAY_MS)
            runCurrent()
            vm.onScanned(UNREADABLE)
            runCurrent()
            coVerify(exactly = 1) { submit.invoke(any(), any(), any()) }
            queue.single().invoke()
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

            verify(exactly = 1) { navigationRouter.replace(HWDateArgs(HWWalletEnrollment.ViewOnly("test"))) }
        }

    @Test
    fun expiredVisitCannotNavigateAfterValidation() =
        runTest {
            var current = true
            navigationRouter.collectImportCommands { current }
            val gate = CompletableDeferred<SubmitViewOnlyKeyResult>()
            coEvery { submit.invoke(KEY, any(), any()) } coAnswers { gate.await() }
            val vm = vm()
            collect(vm)
            vm.onScanned(KEY)
            runCurrent()
            current = false
            gate.complete(SubmitViewOnlyKeyResult.Accepted("test"))
            runCurrent()
            verify(exactly = 0) { navigationRouter.replace(any()) }
            kotlin.test.assertTrue(vm.canPickImage)
        }

    @Test
    fun queuedCameraFrameCannotUseANewVisit() =
        runTest {
            var current = true
            navigationRouter.collectImportCommands { current }
            val gate = CompletableDeferred<SubmitViewOnlyKeyResult>()
            coEvery { submit.invoke(GARBAGE, any(), any()) } coAnswers { gate.await() }
            val vm = vm()
            collect(vm)
            vm.onScanned(GARBAGE)
            runCurrent()
            vm.onScanned(KEY)
            runCurrent()
            current = false
            navigationRouter.collectImportCommands()
            gate.complete(SubmitViewOnlyKeyResult.Accepted("old"))
            runCurrent()
            coVerify(exactly = 0) { submit.invoke(KEY, any(), any()) }
            vm.onScanned(KEY)
            runCurrent()
            verify(exactly = 1) { navigationRouter.replace(HWDateArgs(HWWalletEnrollment.ViewOnly("test"))) }
        }

    @Test
    fun droppedErrorAllowsANewScan() =
        runTest {
            val vm = vm()
            collect(vm)
            coEvery { navigateToError.replaceFromScan(any(), any(), any()) } returns false
            vm.onScanned(UNREADABLE)
            runCurrent()
            vm.onScanned(KEY)
            runCurrent()
            verify(exactly = 1) { navigationRouter.replace(HWDateArgs(HWWalletEnrollment.ViewOnly("test"))) }
        }

    @Test
    fun droppedBackAllowsANewScan() =
        runTest {
            val vm = vm()
            collect(vm)
            val queue = mutableListOf<() -> Unit>()
            navigationRouter.collectImportCommands(queue = queue)
            vm.state.value.onBack()
            vm.onScanned(KEY)
            runCurrent()
            coVerify(exactly = 0) { submit.invoke(any(), any(), any()) }
            advanceTimeBy(2_001)
            queue.single().invoke()
            verify(exactly = 0) { navigationRouter.back() }
            navigationRouter.collectImportCommands()
            vm.onScanned(KEY)
            runCurrent()
            verify(exactly = 1) { navigationRouter.replace(HWDateArgs(HWWalletEnrollment.ViewOnly("test"))) }
        }

    @Test
    fun lateFrameAndBackCannotUseAnotherScreen() = runTest {
        val vm = vm()
        collect(vm)
        navigationRouter.collectImportCommands(entryId = "another-screen")
        vm.onScanned(KEY)
        runCurrent()
        vm.state.value.onBack()
        coVerify(exactly = 0) { submit.invoke(any(), any(), any()) }
        verify(exactly = 0) { navigationRouter.back() }
    }

    @Test
    fun backLeavesTheScanner() =
        runTest {
            val vm = vm()
            collect(vm)

            vm.state.value.onBack()

            verify(exactly = 1) { navigationRouter.back() }
        }

    @Test
    fun backDuringTheCheckCancelsItSoNothingNavigatesLater() =
        runTest {
            val gate = CompletableDeferred<SubmitViewOnlyKeyResult>()
            coEvery { submit.invoke(HELD_KEY, any(), any()) } coAnswers { gate.await() }
            val vm = vm()
            collect(vm)
            vm.onScanned(HELD_KEY)
            runCurrent()

            vm.state.value.onBack()
            gate.complete(SubmitViewOnlyKeyResult.Accepted("test"))
            runCurrent()

            verify(exactly = 1) { navigationRouter.back() }
            verify(exactly = 0) { navigationRouter.replace(any()) }
            verify(exactly = 0) { navigateToError(any(), any()) }
        }

    private fun vm() =
        ScanVKVM(
            entryId = "import-source",
            submitViewOnlyKey = submit,
            navigationRouter = navigationRouter,
            navigateToError = navigateToError,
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
