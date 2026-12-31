package co.electriccoin.zcash.ui.screen.viewingkey

import androidx.navigation.NavBackStackEntry
import cash.z.ecc.android.sdk.model.UnifiedFullViewingKeyComponents
import cash.z.ecc.android.sdk.model.ZcashNetwork
import co.electriccoin.zcash.ui.CustomNavigationCommand
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationOrigin
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.NavigationRouterImpl
import co.electriccoin.zcash.ui.common.model.VersionInfo
import co.electriccoin.zcash.ui.common.repository.PendingViewOnlyImport
import co.electriccoin.zcash.ui.common.repository.ViewOnlyPendingImportRepositoryImpl
import co.electriccoin.zcash.ui.common.usecase.ClearClipboardUseCase
import co.electriccoin.zcash.ui.common.usecase.PasteOwner
import co.electriccoin.zcash.ui.common.usecase.SubmitViewOnlyKeyResult
import co.electriccoin.zcash.ui.common.usecase.SubmitViewOnlyKeyUseCase
import co.electriccoin.zcash.ui.common.usecase.UfvkDescriber
import co.electriccoin.zcash.ui.common.usecase.ValidateUfvkUseCase
import co.electriccoin.zcash.ui.common.usecase.ViewOnlyKeyCheckException
import co.electriccoin.zcash.ui.screen.connecthw.HWWalletEnrollment
import co.electriccoin.zcash.ui.screen.connecthw.date.HWDateArgs
import co.electriccoin.zcash.ui.screen.error.ErrorDialog
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import co.electriccoin.zcash.ui.screen.viewingkey.alreadyimported.AlreadyImportedVKArgs
import co.electriccoin.zcash.ui.screen.viewingkey.importvk.ImportVKVM
import co.electriccoin.zcash.ui.screen.viewingkey.scan.ScanVKArgs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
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
 * The paste screen enables Continue for any text, submits it once, and routes by the outcome: an
 * importable key to the birthday date, a key the wallet holds to the "already imported" sheet, anything else
 * to the invalid-key sheet. A key the SDK fails to read opens the general error screen instead, and
 * Continue can be tried again. A pasted key is cleared on Continue, Scan or Back, and
 * the key never shows up in the state's text.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ImportVKVMTest {
    private val navigationRouter = mockk<NavigationRouter>(relaxed = true)

    private val clearClipboard = mockk<ClearClipboardUseCase>(relaxed = true)

    private val repository = ViewOnlyPendingImportRepositoryImpl()

    private val navigateToError = mockk<NavigateToErrorUseCase>(relaxed = true)

    private var result: SubmitViewOnlyKeyResult = SubmitViewOnlyKeyResult.Accepted("test")

    private val submit =
        mockk<SubmitViewOnlyKeyUseCase> { coEvery { this@mockk.invoke(any(), any(), any()) } answers { result } }

    @BeforeTest
    fun setUp() {
        navigationRouter.collectImportCommands()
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

            coVerify(exactly = 1) { submit.invoke(TYPED, any(), any()) }
            verify(exactly = 1) { navigationRouter.forward(HWDateArgs(HWWalletEnrollment.ViewOnly("test"))) }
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
            val allowed = io.mockk.slot<() -> Boolean>()
            verify(exactly = 1) {
                navigateToError.queueFromVisit(
                    any(), "import-source", capture(allowed), match { it.exception is ViewOnlyKeyCheckException }
                )
            }
            assertTrue(allowed.captured())
            type(vm, "replacement")
            assertFalse(allowed.captured())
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
            verify(exactly = 0) { navigateToError.queueFromVisit(any(), any(), any(), any()) }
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
            coEvery { submit.invoke(any(), any(), any()) } coAnswers { gate.await() }
            val vm = vm()
            collect(vm)
            type(vm, TYPED)

            vm.state.value.continueButton
                .onClick()
            runCurrent()
            assertTrue(vm.state.value.continueButton.isLoading)
            vm.state.value.continueButton
                .onClick()
            gate.complete(SubmitViewOnlyKeyResult.Accepted("test"))
            runCurrent()

            coVerify(exactly = 1) { submit.invoke(any(), any(), any()) }
        }

    @Test
    fun backDuringTheCheckCancelsItSoNothingNavigatesLater() =
        runTest {
            val gate = CompletableDeferred<SubmitViewOnlyKeyResult>()
            coEvery { submit.invoke(any(), any(), any()) } coAnswers { gate.await() }
            repository.set(PendingViewOnlyImport(ufvk = "uview1pending", name = ""))
            val vm = vm()
            collect(vm)
            type(vm, TYPED)
            vm.state.value.continueButton
                .onClick()
            runCurrent()

            vm.state.value.onBack()
            gate.complete(SubmitViewOnlyKeyResult.Accepted("test"))
            runCurrent()

            verify(exactly = 1) { navigationRouter.back() }
            verify(exactly = 0) { navigationRouter.forward(any()) }
            assertNull(repository.get())
        }

    @Test
    fun backRevokesQueuedBirthdayAndEditingRevokesDelayedBack() = runTest {
        val queue = mutableListOf<() -> Unit>()
        navigationRouter.collectImportCommands(queue = queue)
        val vm = vm()
        collect(vm)
        type(vm, TYPED)
        vm.state.value.continueButton.onClick()
        runCurrent()
        vm.state.value.onBack()
        queue.removeFirst().invoke()
        verify(exactly = 0) { navigationRouter.forward(any()) }
        type(vm, "replacement")
        queue.removeFirst().invoke()
        verify(exactly = 0) { navigationRouter.back() }
        vm.state.value.onBack()
        queue.single().invoke()
        verify(exactly = 1) { navigationRouter.back() }
    }

    @Test
    fun busyNavigatorDeliversOnlyTheLatestActionWhileClosingTheKeyboard() = runTest {
        val router = NavigationRouterImpl()
        val entry = mockk<NavBackStackEntry> { every { id } returns "import-source" }
        router.origins.bindOrigin { NavigationOrigin(entry.id) { true } }
        val delivered = mutableListOf<NavigationCommand>()
        backgroundScope.launch {
            router.observePipeline().collect { command ->
                val pending = (command as CustomNavigationCommand).block(entry) as? NavigationCommand.FromEntry
                delay(500)
                pending?.resolve(entry)?.let(delivered::add)
            }
        }
        val vm = ImportVKVM(entry.id, submit, clearClipboard, repository, router, NavigateToErrorUseCase(router))
        collect(vm)
        type(vm, TYPED)
        vm.state.value.continueButton.onClick()
        runCurrent()
        vm.state.value.onBack()
        runCurrent()
        vm.state.value.onBack()
        advanceTimeBy(1_600)
        assertEquals(listOf<NavigationCommand>(NavigationCommand.Back), delivered)
        delivered.clear()
        val owner = mockk<PasteOwner> { every { matchesText(TYPED) } returns true }
        vm.fieldPaste.onRead(owner)
        type(vm, TYPED)
        vm.state.value.scanButton.onClick()
        runCurrent()
        verify(exactly = 0) { clearClipboard(owner) }
        vm.state.value.scanButton.onClick()
        advanceTimeBy(1_100)
        verify(exactly = 1) { clearClipboard(owner) }
        assertEquals(listOf(ScanVKArgs), assertIs<NavigationCommand.Forward>(delivered.single()).routes)

        coEvery { submit.invoke(any(), any(), any()) } throws ViewOnlyKeyCheckException()
        for (start in listOf(vm.state.value.scanButton.onClick, vm.state.value.continueButton.onClick)) {
            delivered.clear()
            start()
            runCurrent()
            vm.state.value.continueButton.onClick()
            advanceTimeBy(1_100)
            assertIs<ErrorDialog>(assertIs<NavigationCommand.Forward>(delivered.single()).routes.single())
        }
        delivered.clear()
        vm.state.value.scanButton.onClick()
        runCurrent()
        vm.state.value.continueButton.onClick()
        runCurrent()
        type(vm, "replacement")
        advanceTimeBy(1_100)
        assertTrue(delivered.isEmpty())
    }

    @Test
    fun replacedImportCannotClearTheNewKeyOrNavigate() = runTest {
        val vm = vm()
        collect(vm)
        type(vm, TYPED)
        navigationRouter.collectImportCommands(entryId = "replacement")
        repository.set(PendingViewOnlyImport(ufvk = "uview1pending", name = ""))
        vm.state.value.scanButton.onClick()
        vm.state.value.continueButton.onClick()
        vm.state.value.onBack()
        runCurrent()
        assertNotNull(repository.get())
        coVerify(exactly = 0) { submit.invoke(any(), any(), any()) }
        verify(exactly = 0) { navigationRouter.back() }
        verify(exactly = 0) { navigationRouter.forward(any()) }
    }

    @Test
    fun droppedBackLeavesPasteAvailableForRetry() =
        runTest {
            val vm = vm()
            collect(vm)
            vm.state.value.onBack()
            type(vm, TYPED)
            vm.state.value.continueButton.onClick()
            runCurrent()
            verify(exactly = 1) { navigationRouter.forward(HWDateArgs(HWWalletEnrollment.ViewOnly("test"))) }
        }

    @Test
    fun editingTheKeyDuringLookupDiscardsTheOldResult() =
        runTest {
            val gate = CompletableDeferred<SubmitViewOnlyKeyResult>()
            coEvery { submit.invoke(any(), any(), any()) } coAnswers { gate.await() }
            val vm = vm()
            collect(vm)
            type(vm, TYPED)
            vm.state.value.continueButton.onClick()
            runCurrent()
            type(vm, "replacement")
            gate.complete(SubmitViewOnlyKeyResult.Accepted("test"))
            runCurrent()
            verify(exactly = 0) { navigationRouter.forward(any()) }
        }

    @Test
    fun aPastedKeyIsWipedFromTheClipboardOnContinue() =
        runTest {
            val vm = vm()
            collect(vm)
            val owner = mockk<PasteOwner> { every { matchesText(TYPED) } returns true }
            vm.fieldPaste.onRead(owner)
            type(vm, TYPED)

            vm.state.value.continueButton
                .onClick()
            runCurrent()

            verify(exactly = 1) { clearClipboard(owner) }
        }

    @Test
    fun aPastedKeyIsWipedFromTheClipboardOnBack() =
        runTest {
            val vm = vm()
            collect(vm)
            val owner = mockk<PasteOwner> { every { matchesText(TYPED) } returns true }
            vm.fieldPaste.onRead(owner)
            type(vm, TYPED)

            vm.state.value.onBack()

            verify(exactly = 1) { clearClipboard(owner) }
        }

    @Test
    fun unrelatedPasteSurvivesBackButRejectedViewingKeysAreStillCleared() = runTest {
        val vm = vm()
        collect(vm)
        val unrelated = "You view 1 item"
        vm.fieldPaste.onRead(mockk<PasteOwner> { every { matchesText(unrelated) } returns true })
        type(vm, unrelated)
        vm.state.value.onBack()
        verify(exactly = 0) { clearClipboard(any()) }

        val other = this@ImportVKVMTest.vm()
        collect(other)
        val key = " UVI\u200BEWTEST1fixture"
        val owner = mockk<PasteOwner> { every { matchesText(key) } returns true }
        other.fieldPaste.onRead(owner)
        type(other, key)
        other.state.value.onBack()
        verify(exactly = 1) { clearClipboard(owner) }
    }

    @Test
    fun aLargeKeyboardEditDoesNotImplyAPaste() = runTest {
        val vm = vm()
        collect(vm)
        type(vm, TYPED)
        vm.state.value.onBack()
        verify(exactly = 0) { clearClipboard(any()) }
    }

    @Test
    fun aTypedKeyLeavesTheClipboardAlone() =
        runTest {
            val vm = vm()
            collect(vm)
            TYPED.forEachIndexed { index, _ -> type(vm, TYPED.substring(0, index + 1)) }

            vm.state.value.continueButton
                .onClick()
            runCurrent()
            vm.state.value.onBack()

            verify(exactly = 0) { clearClipboard(any()) }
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

            verify(exactly = 1) { navigationRouter.forward(ScanVKArgs) }
        }

    private fun TestScope.type(
        vm: ImportVKVM,
        text: String,
    ) {
        vm.state.value.field
            .onValueChange(text)
        runCurrent()
    }

    private fun vm(submitViewOnlyKey: SubmitViewOnlyKeyUseCase = submit) =
        ImportVKVM(
            entryId = "import-source",
            submitViewOnlyKey = submitViewOnlyKey,
            clearClipboard = clearClipboard,
            pendingImportRepository = repository,
            navigationRouter = navigationRouter,
            navigateToError = navigateToError,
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
