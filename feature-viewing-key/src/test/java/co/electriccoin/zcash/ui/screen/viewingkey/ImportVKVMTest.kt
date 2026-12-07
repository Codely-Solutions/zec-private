package co.electriccoin.zcash.ui.screen.viewingkey

import cash.z.ecc.android.sdk.model.UnifiedFullViewingKeyComponents
import cash.z.ecc.android.sdk.model.ZcashNetwork
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.VersionInfo
import co.electriccoin.zcash.ui.common.repository.PendingViewOnlyImport
import co.electriccoin.zcash.ui.common.repository.ViewOnlyPendingImportRepositoryImpl
import co.electriccoin.zcash.ui.common.usecase.ClearClipboardUseCase
import co.electriccoin.zcash.ui.common.usecase.ClipboardTextIdentity
import co.electriccoin.zcash.ui.common.usecase.ClipboardTextSample
import co.electriccoin.zcash.ui.common.usecase.ReadClipboardTextUseCase
import co.electriccoin.zcash.ui.common.usecase.SubmitViewOnlyKeyResult
import co.electriccoin.zcash.ui.common.usecase.SubmitViewOnlyKeyUseCase
import co.electriccoin.zcash.ui.common.usecase.ViewOnlyAccountFixtures
import co.electriccoin.zcash.ui.common.usecase.UfvkDescriber
import co.electriccoin.zcash.ui.common.usecase.UfvkValidation
import co.electriccoin.zcash.ui.common.usecase.ValidateUfvkUseCase
import co.electriccoin.zcash.ui.common.usecase.ViewOnlyKeyCheckException
import co.electriccoin.zcash.ui.screen.connecthw.HWWalletEnrollment
import co.electriccoin.zcash.ui.screen.connecthw.date.HWDateArgs
import co.electriccoin.zcash.ui.screen.error.ErrorArgs
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import co.electriccoin.zcash.ui.screen.viewingkey.alreadyimported.AlreadyImportedVKArgs
import co.electriccoin.zcash.ui.screen.viewingkey.importvk.ImportVKVM
import co.electriccoin.zcash.ui.screen.viewingkey.scan.ScanVKArgs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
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
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The paste screen enables Continue for any text, submits it once, and routes by the outcome: an
 * importable key to the birthday date, a key the wallet holds to the "already imported" sheet, anything else
 * to the invalid-key sheet. A key the SDK fails to read opens the general error screen instead, and
 * Continue can be tried again. An explicitly pasted item is cleared if it still matches the
 * clipboard on Back or accepted Continue. The key is redacted from the state's string form.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ImportVKVMTest {
    private val navigationRouter = mockk<NavigationRouter>(relaxed = true)
    private val grant = MutableStateFlow(0)
    private val appAccess = mockk<AppAccessSession> {
        every { captureCurrentGrant() } answers {
            val original = grant.value
            val canAct: () -> Boolean = { grant.value == original }
            canAct
        }
        every { grantChanges() } returns grant.map { Unit }
    }

    private val clearClipboard = mockk<ClearClipboardUseCase>(relaxed = true)

    private val pastedOwner = mockk<ClipboardTextIdentity>()
    private var clipboard: ClipboardTextSample? = null
    private val readClipboardText = mockk<ReadClipboardTextUseCase> {
        every { this@mockk.invoke() } answers { clipboard }
    }

    private val repository = ViewOnlyPendingImportRepositoryImpl()

    private val navigateToError = mockk<NavigateToErrorUseCase>(relaxed = true)

    private var result = SubmitViewOnlyKeyResult.Accepted

    private val submit =
        mockk<SubmitViewOnlyKeyUseCase> {
            coEvery { deliverReviewedKey(any(), any(), any()) } coAnswers {
                if (secondArg<() -> Boolean>()()) {
                    thirdArg<suspend (SubmitViewOnlyKeyResult, () -> Unit) -> Unit>()(result) {}
                }
            }
        }

    private val cleanupValidation = mockk<ValidateUfvkUseCase> {
        coEvery { this@mockk.invoke(any(), any()) } answers {
            if (firstArg<String>() == TYPED) UfvkValidation.Valid(TYPED) else UfvkValidation.Invalid
        }
    }

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun continueIsEnabledOnlyWithText() =
        runTest {
            val vm = vm()
            collect(vm)

            assertFalse(vm.state.value.continueButton.isEnabled)
            vm.state.value.field
                .onValueChange("   ")
            runCurrent()
            assertFalse(vm.state.value.continueButton.isEnabled)
            vm.state.value.field
                .onValueChange(TYPED)
            runCurrent()
            assertTrue(vm.state.value.continueButton.isEnabled)
        }

    @Test
    fun anImportableKeyGoesOnToTheBirthdayDate() =
        runTest {
            val vm = vm()
            collect(vm)
            type(vm, TYPED)

            vm.state.value.continueButton
                .onClick()
            runCurrent()

            coVerify(exactly = 1) { submit.deliverReviewedKey(TYPED, any(), any()) }
            verify(exactly = 1) { navigationRouter.forward(HWDateArgs(HWWalletEnrollment.ViewOnly)) }
            assertNull(vm.invalidKeySheet.value)
        }

    @Test
    fun aKeyTheWalletHoldsOpensTheAlreadyImportedSheet() =
        runTest {
            result = SubmitViewOnlyKeyResult.AlreadyImported
            val vm = vm()
            collect(vm)
            type(vm, TYPED)

            vm.state.value.continueButton
                .onClick()
            runCurrent()

            verify(exactly = 1) { navigationRouter.forward(AlreadyImportedVKArgs) }
        }

    @Test
    fun anInvalidKeyOpensTheInvalidKeySheetAndEditClosesIt() =
        runTest {
            result = SubmitViewOnlyKeyResult.Invalid
            val vm = vm()
            collect(vm)
            type(vm, "garbage")

            vm.state.value.continueButton
                .onClick()
            runCurrent()

            val sheet = assertNotNull(vm.invalidKeySheet.value)
            verify(exactly = 0) { navigationRouter.forward(any()) }
            sheet.primaryAction.onClick()
            runCurrent()
            assertNull(vm.invalidKeySheet.value)
        }

    @Test
    fun aKeyTheSdkFailsToReadOpensTheErrorScreenNotTheInvalidKeySheet() =
        runTest {
            val vm = vm(submitWithDescriber { throw IllegalStateException("native failure") })
            collect(vm)
            type(vm, SDK_KEY)

            vm.state.value.continueButton
                .onClick()
            runCurrent()

            assertNull(vm.invalidKeySheet.value)
            verify(exactly = 1) {
                navigateToError(match { assertIs<ErrorArgs.General>(it).exception is ViewOnlyKeyCheckException }, any())
            }
            verify(exactly = 0) { navigationRouter.forward(any()) }
            assertNull(repository.get())
            assertTrue(vm.state.value.continueButton.isEnabled)
            assertFalse(vm.state.value.continueButton.isLoading)
        }

    @Test
    fun aKeyTheSdkReadsAsInvalidOpensTheInvalidKeySheetNotTheErrorScreen() =
        runTest {
            val vm = vm(submitWithDescriber { null })
            collect(vm)
            type(vm, SDK_KEY)

            vm.state.value.continueButton
                .onClick()
            runCurrent()

            assertNotNull(vm.invalidKeySheet.value)
            verify(exactly = 0) { navigateToError(any(), any()) }
            assertNull(repository.get())
            assertTrue(vm.state.value.continueButton.isEnabled)
            assertFalse(vm.state.value.continueButton.isLoading)
        }

    @Test
    fun scanInsteadHidesTheSheetBeforeOpeningTheScanner() =
        runTest {
            result = SubmitViewOnlyKeyResult.Invalid
            val vm = vm()
            collect(vm)
            type(vm, "garbage")
            vm.state.value.continueButton
                .onClick()
            runCurrent()

            assertNotNull(assertNotNull(vm.invalidKeySheet.value).secondaryAction).onClick()
            runCurrent()
            assertNull(vm.invalidKeySheet.value)
            verify(exactly = 0) { navigationRouter.forward(ScanVKArgs) }

            advanceTimeBy(HIDE_DELAY_MS)
            runCurrent()
            verify(exactly = 1) { navigationRouter.forward(ScanVKArgs) }
        }

    @Test
    fun aDoubleTapSubmitsOnce() =
        runTest {
            val gate = CompletableDeferred<SubmitViewOnlyKeyResult>()
            coEvery { submit.deliverReviewedKey(any(), any(), any()) } coAnswers {
                val completed = gate.await()
                if (secondArg<() -> Boolean>()()) {
                    thirdArg<suspend (SubmitViewOnlyKeyResult, () -> Unit) -> Unit>()(completed) {}
                }
            }
            val vm = vm()
            collect(vm)
            type(vm, TYPED)

            vm.state.value.continueButton
                .onClick()
            runCurrent()
            assertTrue(vm.state.value.continueButton.isLoading)
            vm.state.value.continueButton
                .onClick()
            gate.complete(SubmitViewOnlyKeyResult.Accepted)
            runCurrent()

            coVerify(exactly = 1) { submit.deliverReviewedKey(any(), any(), any()) }
        }

    @Test
    fun backDuringTheCheckCancelsItSoNothingNavigatesLater() =
        runTest {
            val gate = CompletableDeferred<SubmitViewOnlyKeyResult>()
            coEvery { submit.deliverReviewedKey(any(), any(), any()) } coAnswers {
                val completed = gate.await()
                if (secondArg<() -> Boolean>()()) {
                    thirdArg<suspend (SubmitViewOnlyKeyResult, () -> Unit) -> Unit>()(completed) {}
                }
            }
            repository.set(PendingViewOnlyImport(ufvk = "uview1pending", name = ""))
            val vm = vm()
            collect(vm)
            type(vm, TYPED)
            vm.state.value.continueButton
                .onClick()
            runCurrent()

            vm.state.value.onBack()
            gate.complete(SubmitViewOnlyKeyResult.Accepted)
            runCurrent()

            verify(exactly = 1) { navigationRouter.back() }
            verify(exactly = 0) { navigationRouter.forward(any()) }
            assertNull(repository.get())
        }

    @Test
    fun aPastedKeyIsWipedFromTheClipboardOnContinue() =
        runTest {
            val vm = vm()
            collect(vm)
            paste(vm)

            vm.state.value.continueButton
                .onClick()
            runCurrent()

            verify(exactly = 1) { clearClipboard.invoke(pastedOwner) }
        }

    @Test
    fun aPastedKeyIsWipedFromTheClipboardOnBack() =
        runTest {
            val vm = vm()
            collect(vm)
            paste(vm)

            vm.state.value.onBack()
            runCurrent()

            verify(exactly = 1) { clearClipboard.invoke(pastedOwner) }
        }

    @Test
    fun aPastedKeyIsWipedWhenItWasAlreadyImported() =
        runTest {
            result = SubmitViewOnlyKeyResult.AlreadyImported
            val vm = vm()
            collect(vm)
            paste(vm)

            vm.state.value.continueButton.onClick()
            runCurrent()

            verify(exactly = 1) { clearClipboard.invoke(pastedOwner) }
            verify(exactly = 1) { navigationRouter.forward(AlreadyImportedVKArgs) }
        }

    @Test
    fun cleanupHandOffKeepsTheOriginalPasteOwnerWithoutRereadingTheClipboard() =
        runTest {
            val first = vm()
            collect(first)
            paste(first)
            val replacementOwner = mockk<ClipboardTextIdentity>()
            clipboard = sample(replacementOwner)
            first.state.value.onBack()
            runCurrent()

            val second = vm()
            collect(second)
            paste(second)
            clipboard = sample(replacementOwner)
            second.state.value.continueButton.onClick()
            runCurrent()

            verify(exactly = 2) { clearClipboard.invoke(pastedOwner) }
            verify(exactly = 0) { clearClipboard.invoke(replacementOwner) }
            verify(exactly = 2) { readClipboardText.invoke() }
            verify(exactly = 1) { navigationRouter.forward(HWDateArgs(HWWalletEnrollment.ViewOnly)) }
        }

    @Test
    fun backKeepsMalformedClipboardText() = runTest {
        val vm = vm()
        collect(vm)
        paste(vm, value = "not a key")
        vm.state.value.onBack()
        runCurrent()

        verify(exactly = 0) { clearClipboard.invoke(any()) }
        verify(exactly = 1) { navigationRouter.back() }
    }

    @Test
    fun acceptingATypedReplacementKeepsTheMalformedOriginalClipboardItem() = runTest {
        val vm = vm()
        collect(vm)
        paste(vm, value = "not a key")
        type(vm, TYPED)
        vm.state.value.continueButton.onClick()
        runCurrent()

        verify(exactly = 0) { clearClipboard.invoke(any()) }
        verify(exactly = 1) { navigationRouter.forward(HWDateArgs(HWWalletEnrollment.ViewOnly)) }
    }

    @Test
    fun backCancelsDelayedScannerNavigationAndBlocksANewContinue() = runTest {
        result = SubmitViewOnlyKeyResult.Invalid
        val finish = CompletableDeferred<UfvkValidation>()
        val validation = mockk<ValidateUfvkUseCase> {
            coEvery { this@mockk.invoke(any(), any()) } coAnswers { finish.await() }
        }
        val vm = vm(validateUfvk = validation)
        collect(vm)
        paste(vm)
        vm.state.value.continueButton.onClick()
        runCurrent()
        assertNotNull(assertNotNull(vm.invalidKeySheet.value).secondaryAction).onClick()
        runCurrent()

        vm.state.value.onBack()
        runCurrent()
        vm.state.value.continueButton.onClick()
        advanceTimeBy(HIDE_DELAY_MS)
        runCurrent()
        verify(exactly = 0) { navigationRouter.forward(any()) }
        coVerify(exactly = 1) { submit.deliverReviewedKey(any(), any(), any()) }

        finish.complete(UfvkValidation.Invalid)
        runCurrent()
        verify(exactly = 1) { navigationRouter.back() }
        verify(exactly = 0) { clearClipboard.invoke(any()) }
    }

    @Test
    fun anUnavailableReadKeepsTheFieldAndAnUnownedPasteSkipsCleanup() =
        runTest {
            val vm = vm()
            collect(vm)
            vm.state.value.pasteButton.onClick()
            runCurrent()
            assertFalse(vm.state.value.continueButton.isEnabled)

            paste(vm, owner = null)
            vm.state.value.continueButton.onClick()
            runCurrent()

            verify(exactly = 0) { clearClipboard.invoke(any()) }
            verify(exactly = 1) { navigationRouter.forward(HWDateArgs(HWWalletEnrollment.ViewOnly)) }
        }

    @Test
    fun oneLongFieldEditLeavesTheClipboardAlone() =
        runTest {
            val vm = vm()
            collect(vm)
            clipboard = sample(pastedOwner)
            type(vm, TYPED)

            vm.state.value.continueButton
                .onClick()
            runCurrent()
            vm.state.value.onBack()

            verify(exactly = 0) { clearClipboard.invoke(any()) }
            verify(exactly = 0) { readClipboardText.invoke() }
        }

    @Test
    fun theStateNeverPrintsTheKey() =
        runTest {
            val vm = vm()
            collect(vm)
            type(vm, TYPED)

            assertFalse(
                vm.state.value
                    .toString()
                    .contains("uview")
            )
        }

    @Test
    fun clearingTheFlowsRootForgetsThePendingKey() =
        runTest {
            val vm = vm()
            repository.set(PendingViewOnlyImport(ufvk = TYPED, name = "Savings"))

            vm.triggerOnCleared()

            assertNull(repository.get())
        }

    @Test
    fun theQrButtonOpensTheScanner() =
        runTest {
            val vm = vm()
            collect(vm)

            vm.state.value.scanButton
                .onClick()
            runCurrent()

            verify(exactly = 1) { navigationRouter.forward(ScanVKArgs) }
        }

    @Test
    fun aSavedScanButtonCannotOpenTheCameraAfterANewAppGrant() = runTest {
        val vm = vm()
        collect(vm)
        val original = vm.state.value.scanButton
        grant.value++
        runCurrent()

        original.onClick()
        runCurrent()
        verify(exactly = 0) { navigationRouter.forward(ScanVKArgs) }
        vm.state.value.scanButton.onClick()
        runCurrent()
        verify(exactly = 1) { navigationRouter.forward(ScanVKArgs) }
    }

    @Test
    fun anExpiredContinueCannotClearTheClipboardOrOpenBirthday() = runTest {
        val gate = CompletableDeferred<SubmitViewOnlyKeyResult>()
        coEvery { submit.deliverReviewedKey(any(), any(), any()) } coAnswers {
            val completed = gate.await()
            if (secondArg<() -> Boolean>()()) {
                thirdArg<suspend (SubmitViewOnlyKeyResult, () -> Unit) -> Unit>()(completed) {}
            }
        }
        val vm = vm()
        collect(vm)
        paste(vm)
        vm.state.value.continueButton.onClick()
        runCurrent()
        assertTrue(vm.state.value.continueButton.isLoading)
        grant.value++
        gate.complete(SubmitViewOnlyKeyResult.Accepted)
        runCurrent()
        verify(exactly = 0) { clearClipboard.invoke(any()) }
        verify(exactly = 0) { navigationRouter.forward(any()) }

        vm.state.value.continueButton.onClick()
        runCurrent()
        verify(exactly = 1) { clearClipboard.invoke(pastedOwner) }
        verify(exactly = 1) { navigationRouter.forward(HWDateArgs(HWWalletEnrollment.ViewOnly)) }
    }

    private fun TestScope.type(
        vm: ImportVKVM,
        text: String,
    ) {
        vm.state.value.field
            .onValueChange(text)
        runCurrent()
    }

    private fun TestScope.paste(vm: ImportVKVM, owner: ClipboardTextIdentity? = pastedOwner, value: String = TYPED) {
        clipboard = sample(owner, value)
        vm.state.value.pasteButton.onClick()
        runCurrent()
    }

    private fun sample(owner: ClipboardTextIdentity?, value: String = TYPED): ClipboardTextSample = mockk {
        every { text } returns value
        every { ownership } returns owner
    }

    private fun vm(
        submitViewOnlyKey: SubmitViewOnlyKeyUseCase = submit,
        validateUfvk: ValidateUfvkUseCase = cleanupValidation,
    ) =
        ImportVKVM(
            submitViewOnlyKey = submitViewOnlyKey,
            validateUfvk = validateUfvk,
            readClipboardText = readClipboardText,
            clearClipboard = clearClipboard,
            pendingImportRepository = repository,
            navigationRouter = navigationRouter,
            navigateToError = navigateToError,
            appAccess = appAccess,
        )

    /**
     * The real submit and validation with only the SDK's reading of the key faked, so the test covers
     * how the describer's answer reaches the screen.
     */
    private fun submitWithDescriber(describe: () -> UnifiedFullViewingKeyComponents?) =
        SubmitViewOnlyKeyUseCase(
            validateUfvk =
                ValidateUfvkUseCase(
                    object : UfvkDescriber {
                        override suspend fun describe(
                            ufvk: String,
                            network: ZcashNetwork,
                        ): UnifiedFullViewingKeyComponents? = describe()
                    }
                ),
            synchronizerProvider = mockk(),
            pendingImportRepository = repository,
            walletEnrollment = ViewOnlyAccountFixtures.enrollmentAccess(),
        )

    /**
     * `onCleared` is protected on `ViewModel`, and the test needs the real disposal path rather
     * than a stand-in for it.
     */
    private fun ImportVKVM.triggerOnCleared() {
        ImportVKVM::class.java
            .getDeclaredMethod("onCleared")
            .apply { isAccessible = true }
            .invoke(this)
    }

    private fun TestScope.collect(vm: ImportVKVM) {
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect { } }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.invalidKeySheet.collect { } }
        runCurrent()
    }

    private companion object {
        const val TYPED = "uview1thisisafixturethatisnotarealkey"

        /** Text that passes the use case's pre-filter for the build's network, so the SDK is asked. */
        val SDK_KEY = ValidateUfvkUseCase.keyPrefixOf(VersionInfo.NETWORK) + "thisisafixturethatisnotarealkey"
        const val HIDE_DELAY_MS = 351L
    }
}
