package co.electriccoin.zcash.ui.screen.restore.seed

import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.bip39.Mnemonics
import cash.z.ecc.android.sdk.model.SeedPhrase
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.usecase.ClearClipboardUseCase
import co.electriccoin.zcash.ui.common.usecase.ClipboardPaste
import co.electriccoin.zcash.ui.common.usecase.PasteOwner
import co.electriccoin.zcash.ui.common.usecase.ReadClipboardTextUseCase
import co.electriccoin.zcash.ui.common.usecase.ValidateSeedUseCase
import co.electriccoin.zcash.ui.design.component.SeedWordInnerTextFieldState
import co.electriccoin.zcash.ui.design.component.TextSelection
import co.electriccoin.zcash.ui.screen.restore.height.RestoreHeight
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class RestoreSeedPasteTest {
    private fun paste(text: String) = ClipboardPaste(text, PasteOwner(1L, text))

    private val viewModels = mutableListOf<RestoreSeedVM>()
    private val readClipboard = mockk<ReadClipboardTextUseCase>()
    private val clearClipboard = mockk<ClearClipboardUseCase>(relaxed = true)
    private val words = List(24) { "fixture" }
    private val phrase = mockk<SeedPhrase>()
    private val validate = mockk<ValidateSeedUseCase>()
    private val navigation = mockk<NavigationRouter>(relaxed = true)

    init {
        every { phrase.split } returns words
        every { validate(any()) } answers { if (firstArg<List<String>>() == words) phrase else null }
    }

    @BeforeTest
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun pausingWithAPartialDraftPreventsStalePasteAndEdits() = runVmTest {
        val vm = vm()
        val initial = vm.state.first { it != null }!!
        vm.coverDraft()
        assertEquals(false, vm.covered.value)
        val field = initial.seed.values.first()
        field.onValueChange(SeedWordInnerTextFieldState("manual"))
        vm.coverDraft()
        assertEquals(true, vm.covered.value)
        initial.pasteButton!!.onClick()
        field.onValueChange(SeedWordInnerTextFieldState("changed"))
        verify(exactly = 0) { readClipboard() }
        val draft = vm.state.first { it?.seed?.values?.first()?.innerState?.value?.isNotEmpty() == true }
        assertEquals("manual", draft?.seed?.values?.first()?.innerState?.value)
        vm.discardDraft()
        assertEquals(false, vm.covered.value)
    }

    @Test
    fun wholePhraseFieldPasteWorksInRelease() = runVmTest {
        val vm = vm()
        val initial = vm.state.first { it != null }!!
        initial.seed.values.first().onValueChange(SeedWordInnerTextFieldState(words.joinToString(" ")))
        val changed = vm.state.first { it?.seed?.values?.first()?.innerState?.value?.isNotBlank() == true }!!
        assertEquals(words, changed.seed.values.map { it.innerState.value })
        verify(exactly = 0) { readClipboard() }
    }

    @Test
    fun fieldPasteClearsOnlyTheValidatedWholePhraseFromTheObservedClip() = runVmTest {
        val vm = vm()
        val field = vm.state.first { it != null }!!.seed.values.first()
        val value = words.joinToString(" ")
        val owner = PasteOwner(11L, value)
        vm.fieldPaste.onRead(PasteOwner(10L, "invalid input"))
        field.onValueChange(SeedWordInnerTextFieldState("invalid input"))
        vm.fieldPaste.onRead(owner)
        field.onValueChange(SeedWordInnerTextFieldState("manual"))
        field.onValueChange(SeedWordInnerTextFieldState(value))
        verify(exactly = 0) { clearClipboard(any()) }

        vm.fieldPaste.onRead(owner)
        field.onValueChange(SeedWordInnerTextFieldState(value))
        field.onValueChange(SeedWordInnerTextFieldState(value))
        verify(exactly = 1) { clearClipboard(owner) }
        verify(exactly = 0) { readClipboard() }
    }

    @Test
    fun explicitPasteNormalizesWhitespaceAndCaseThenClearsUnchangedClip() = runVmTest {
        val pasted = " \n" + words.joinToString("\t\n\u00a0") { it.uppercase() } + " \r\n"
        every { readClipboard() } returns paste(pasted)
        val vm = vm()
        vm.state.first { it != null }!!.pasteButton!!.onClick()
        val changed = vm.state.first { it?.nextButton != null }!!
        assertEquals(words, changed.seed.values.map { it.innerState.value })
        assertFalse(changed.isPasteError)
        verify(exactly = 1) { clearClipboard(any()) }
    }

    @Test
    fun unidentifiedClipIsPreserved() = runVmTest {
        every { readClipboard() } returns ClipboardPaste(words.joinToString(" "), null)
        val vm = vm()
        vm.state.first { it != null }!!.pasteButton!!.onClick()
        vm.state.first { it?.nextButton != null }
        verify(exactly = 0) { clearClipboard(any()) }
    }

    @Test
    fun invalidPasteKeepsManualWordsAndClipboard() = runVmTest {
        every { readClipboard() } returns paste(List(24) { "invalid" }.joinToString(" "))
        val vm = vm()
        vm.state.first { it != null }!!.seed.values.first().onValueChange(SeedWordInnerTextFieldState("manual"))
        vm.state.first { it?.seed?.values?.first()?.innerState?.value == "manual" }!!.pasteButton!!.onClick()
        val rejected = vm.state.first { it?.isPasteError == true }!!
        assertEquals("manual", rejected.seed.values.first().innerState.value)
        verify(exactly = 0) { clearClipboard(any()) }
    }

    @Test
    fun supportedBip39ShortPhraseCannotFillTwentyFourFields() = runVmTest {
        val shortPhrase = Mnemonics.MnemonicCode(ByteArray(16)).words.map { it.concatToString() }
        every { readClipboard() } returns paste(shortPhrase.joinToString(" "))
        val vm = vm(ValidateSeedUseCase())
        vm.state.first { it != null }!!.pasteButton!!.onClick()
        val rejected = vm.state.first { it?.isPasteError == true }!!
        assertTrue(rejected.seed.values.all { it.innerState.value.isEmpty() })
        verify(exactly = 0) { clearClipboard(any()) }
    }

    @Test
    fun rejectedShortPasteNeedsANewPasteAfterSelectingTwelve() = runVmTest {
        val phrase = Mnemonics.MnemonicCode(ByteArray(16)).words.map { it.concatToString() }
        every { readClipboard() } returns paste(phrase.joinToString(" "))
        val vm = vm(ValidateSeedUseCase())
        backgroundScope.launch { vm.state.collect {} }
        vm.state.first { it != null }!!.seed.values.first().onValueChange(SeedWordInnerTextFieldState("manual"))
        vm.state.first { it?.seed?.values?.first()?.innerState?.value == "manual" }!!.pasteButton!!.onClick()
        val rejected = vm.state.first { it?.isPasteError == true }!!
        assertEquals(12, rejected.suggestedLength)
        rejected.onSelectLength(12)
        val short = vm.state.first { it?.seed?.values?.size == 12 }!!
        assertFalse(short.isPasteError)
        assertTrue(short.pasteAgain)
        assertNull(short.suggestedLength)
        assertEquals("manual", short.seed.values.first().innerState.value)
        assertNull(short.nextButton)
        verify(exactly = 1) { readClipboard() }
        verify(exactly = 0) { clearClipboard(any()) }
        checkNotNull(short.pasteButton).onClick()
        val accepted = vm.state.first { it?.nextButton != null }!!
        assertFalse(accepted.pasteAgain)
        assertTrue(accepted.seed.values.map { it.innerState.value } == phrase)
    }

    @Test
    fun invalidPhraseAtCorrectLengthIsNeverRecommendedAfterResizing() = runVmTest {
        every { readClipboard() } returns paste(List(12) { "invalidword" }.joinToString(" "))
        val vm = vm(ValidateSeedUseCase())
        backgroundScope.launch { vm.state.collect {} }
        vm.state.first { it != null }!!.onSelectLength(12)
        vm.state.first { it?.seed?.values?.size == 12 }!!.pasteButton!!.onClick()
        val rejected = vm.state.first { it?.isPasteError == true }!!
        rejected.onSelectLength(24)
        val resized = vm.state.first { it?.seed?.values?.size == 24 }!!
        assertNull(resized.suggestedLength)
        assertFalse(resized.pasteAgain)
        assertNull(resized.nextButton)
        verify(exactly = 1) { readClipboard() }
        verify(exactly = 0) { clearClipboard(any()) }
    }

    @Test
    fun manualDraftCanChangeLengthWithoutLosingAnyWords() = runVmTest {
        val vm = vm(ValidateSeedUseCase())
        backgroundScope.launch { vm.state.collect {} }
        val initial = vm.state.first { it != null }!!
        initial.seed.values.first().onValueChange(SeedWordInnerTextFieldState("manual"))
        advanceUntilIdle()
        val edited = checkNotNull(vm.state.value)
        assertEquals("manual", edited.seed.values.first().innerState.value)
        edited.onSelectLength(12)
        advanceUntilIdle()
        val shorter = checkNotNull(vm.state.value)
        assertEquals(12, shorter.seed.values.size)
        assertEquals("manual", shorter.seed.values.first().innerState.value)
        edited.onSelectLength(18)
        edited.seed.values.last().onValueChange(SeedWordInnerTextFieldState("obsolete"))
        checkNotNull(edited.pasteButton).onClick()
        advanceUntilIdle()
        verify(exactly = 0) { readClipboard() }
        assertEquals(12, vm.state.value?.seed?.values?.size)
        shorter.onSelectLength(24)
        advanceUntilIdle()
        val expanded = checkNotNull(vm.state.value)
        assertEquals("manual", expanded.seed.values.first().innerState.value)
        expanded.seed.values[12].onValueChange(SeedWordInnerTextFieldState("extra"))
        advanceUntilIdle()
        val sparse = checkNotNull(vm.state.value)
        assertEquals(listOf(18, 24), sparse.seed.values.availableLengths())
        sparse.onSelectLength(12)
        advanceUntilIdle()
        assertEquals("extra", vm.state.value?.seed?.values?.get(12)?.innerState?.value)
        vm.coverDraft()
        sparse.onSelectLength(18)
        advanceUntilIdle()
        assertEquals(24, vm.state.value?.seed?.values?.size)
    }

    @Test
    fun explicitLengthControlsPasteValidationAndNeverTruncatesADraft() = runVmTest {
        val vm = vm(ValidateSeedUseCase())
        for ((index, size) in listOf(12, 18, 24).withIndex()) {
            val previous = vm.state.first { state ->
                state != null && state.seed.values.all { it.innerState.value.isEmpty() }
            }!!
            previous.onSelectLength(size)
            val grid = vm.state.first { it?.seed?.values?.size == size }!!
            previous.seed.values.last().onValueChange(SeedWordInnerTextFieldState("obsolete"))
            val phrase = Mnemonics.MnemonicCode(ByteArray(size * 4 / 3)).words.map { it.concatToString() }
            every { readClipboard() } returns paste(phrase.joinToString(" "))
            val pasteAction = checkNotNull(grid.pasteButton)
            pasteAction.onClick()
            val accepted = vm.state.first { it?.nextButton != null }!!
            assertTrue(accepted.seed.values.map { it.innerState.value } == phrase)
            if (size > 12) accepted.onSelectLength(12)
            val next = checkNotNull(accepted.nextButton)
            next.onClick()
            advanceUntilIdle()
            verify(exactly = index + 1) { navigation.forward(any()) }
            vm.discardDraft()
            pasteAction.onClick()
            verify(exactly = index + 1) { readClipboard() }
            next.onClick()
            advanceUntilIdle()
            verify(exactly = index + 1) { navigation.forward(any()) }
        }
    }

    @Test
    fun deniedClipboardReadLeavesFieldsUntouched() = runVmTest {
        every { readClipboard() } returns null
        val vm = vm()
        vm.state.first { it != null }!!.pasteButton!!.onClick()
        val rejected = vm.state.first { it?.isPasteError == true }!!
        assertTrue(rejected.seed.values.all { it.innerState.value.isEmpty() })
        verify(exactly = 0) { clearClipboard(any()) }
    }

    @Test
    fun aRetainedContinueActionCannotAcceptThePriorPhraseAfterInvalidPaste() = runVmTest {
        every { readClipboard() } returns paste(words.joinToString(" "))
        val vm = vm()
        vm.state.first { it != null }!!.pasteButton!!.onClick()
        val accepted = vm.state.first { it?.nextButton != null }!!
        every { readClipboard() } returns paste("invalid clipboard content")
        accepted.pasteButton!!.onClick()
        vm.state.first { it?.isPasteError == true }

        accepted.nextButton!!.onClick()
        advanceUntilIdle()

        verify(exactly = 0) { navigation.forward(any()) }
    }

    @Test
    fun individualWordsUseTheSameCaseRulesAsAPastedPhrase() = runVmTest {
        val vm = vm()
        val fields = vm.state.first { it != null }!!.seed.values
        fields.forEach { it.onValueChange(SeedWordInnerTextFieldState("  FIXTURE ")) }
        assertTrue(vm.state.first { it?.nextButton != null }!!.seed.values.all { it.innerState.value == "fixture" })
    }

    @Test
    fun failedReplacementRevokesSessionAndSelectionCannotReenableTheOldPhrase() = runVmTest {
        val route = slot<RestoreHeight>()
        every { navigation.forward(capture(route)) } returns Unit
        every { readClipboard() } returns paste(words.joinToString(" "))
        val vm = vm()
        vm.state.first { it != null }!!.pasteButton!!.onClick()
        val ready = vm.state.first { it?.nextButton != null }!!
        ready.nextButton!!.onClick()
        advanceUntilIdle()
        val session = route.captured.sessionId
        val field = ready.seed.values.first()
        field.onValueChange(SeedWordInnerTextFieldState("not a valid replacement"))
        assertNull(vm.restoreSession.resolve(session))
        val rejected = vm.state.first { it?.isPasteError == true }!!
        field.onValueChange(field.innerState.copy(selection = TextSelection.End))
        val moved = vm.state.first { it?.seed?.values?.first()?.innerState?.selection == TextSelection.End }!!
        assertTrue(moved.isPasteError)
        assertNull(moved.nextButton)
        ready.nextButton.onClick()
        advanceUntilIdle()
        verify(exactly = 1) { navigation.forward(any()) }
        rejected.pasteButton!!.onClick()
        vm.state.first { it?.nextButton != null }
        assertNull(vm.restoreSession.resolve(session))
    }

    @Test
    fun selectionOnlyChangesPreserveTheAcceptedRestoreSession() = runVmTest {
        val route = slot<RestoreHeight>()
        every { navigation.forward(capture(route)) } returns Unit
        every { readClipboard() } returns paste(words.joinToString(" "))
        val vm = vm()
        vm.state.first { it != null }!!.pasteButton!!.onClick()
        val ready = vm.state.first { it?.nextButton != null }!!
        ready.nextButton!!.onClick()
        advanceUntilIdle()
        val session = route.captured.sessionId

        val word = ready.seed.values.first()
        word.onValueChange(word.innerState.copy(selection = TextSelection.End))
        assertSame(phrase, vm.restoreSession.resolve(session))

        word.onValueChange(word.innerState.copy(value = "different"))
        assertNull(vm.restoreSession.resolve(session))
    }

    @Test
    fun actualBip39ChecksumIsRequired() = runVmTest {
        // Generate a public test vector in memory; assertions never print phrase contents.
        val generated = Mnemonics.MnemonicCode(ByteArray(32)).words.map { it.concatToString() }
        every { readClipboard() } returns paste(generated.joinToString(" "))
        val vm = vm(ValidateSeedUseCase())
        vm.state.first { it != null }!!.pasteButton!!.onClick()
        val accepted = vm.state.first { it?.nextButton != null }!!
        assertTrue(accepted.seed.values.map { it.innerState.value } == generated)
        val first = accepted.seed.values.first()
        first.onValueChange(SeedWordInnerTextFieldState(generated.first().take(2)))
        val incomplete = vm.state.first { it?.seed?.values?.first()?.isError == true }!!
        assertTrue(incomplete.isPhraseError)
        assertNull(incomplete.nextButton)
        first.onValueChange(first.innerState)
        assertFalse(vm.state.first { it?.nextButton != null }!!.seed.values.first().isError)
        val last = accepted.seed.values.last()
        last.onValueChange(SeedWordInnerTextFieldState(generated.first()))
        val invalid = vm.state.first { it?.isPhraseError == true }!!
        assertNull(invalid.nextButton)
        assertTrue(invalid.seed.values.none { it.isError })
        assertFalse(invalid.isPasteError)
        last.onValueChange(SeedWordInnerTextFieldState(""))
        assertFalse(vm.state.first { it?.seed?.values?.last()?.innerState?.value == "" }!!.isPhraseError)
        last.onValueChange(last.innerState)
        assertFalse(vm.state.first { it?.nextButton != null }!!.isPhraseError)
        every { readClipboard() } returns paste(List(24) { generated.first() }.joinToString(" "))
        accepted.pasteButton!!.onClick()
        val rejected = vm.state.first { it?.isPasteError == true }!!
        assertTrue(rejected.seed.values.map { it.innerState.value } == generated)
        assertNull(rejected.nextButton)
        assertFalse(rejected.isPhraseError)
    }

    private fun runVmTest(block: suspend TestScope.() -> Unit) = runTest {
        try {
            block()
        } finally {
            val jobs = viewModels.mapNotNull { it.viewModelScope.coroutineContext[Job] }
            jobs.forEach { it.cancel() }
            jobs.joinAll()
            viewModels.clear()
        }
    }

    private fun vm(validation: ValidateSeedUseCase = validate) = RestoreSeedVM(
        navigationRouter = navigation,
        validateSeed = validation,
        readClipboardText = readClipboard,
        clearClipboard = clearClipboard
    ).also { viewModels += it }
}
