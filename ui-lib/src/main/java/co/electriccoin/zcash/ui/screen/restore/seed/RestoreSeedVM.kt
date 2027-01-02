package co.electriccoin.zcash.ui.screen.restore.seed

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.bip39.Mnemonics
import cash.z.ecc.android.sdk.model.SeedPhrase
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.compose.FieldPaste
import co.electriccoin.zcash.ui.common.usecase.ClearClipboardUseCase
import co.electriccoin.zcash.ui.common.usecase.ReadClipboardTextUseCase
import co.electriccoin.zcash.ui.common.usecase.ValidateSeedUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.ButtonStyle
import co.electriccoin.zcash.ui.design.component.IconButtonState
import co.electriccoin.zcash.ui.design.component.SeedTextFieldState
import co.electriccoin.zcash.ui.design.component.SeedWordInnerTextFieldState
import co.electriccoin.zcash.ui.design.component.SeedWordTextFieldState
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.restore.height.RestoreHeight
import co.electriccoin.zcash.ui.screen.restore.info.SeedInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class RestoreSeedVM(
    private val navigationRouter: NavigationRouter,
    private val validateSeed: ValidateSeedUseCase,
    private val readClipboardText: ReadClipboardTextUseCase,
    private val clearClipboard: ClearClipboardUseCase
) : ViewModel() {
    internal val fieldPaste = FieldPaste()
    internal val restoreSession = RestoreSession()
    internal val covered = androidx.compose.runtime.mutableStateOf(false)

    init {
        addCloseable(AutoCloseable { restoreSession.clear() })
    }

    private data class RejectedPaste(val count: Int, val fields: Int)
    private val pasteError = MutableStateFlow<RejectedPaste?>(null)

    private val suggestions =
        flow {
            val result = withContext(Dispatchers.IO) { Mnemonics.getCachedWords(Locale.ENGLISH.language).sorted() }
            emit(result)
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = null
        )

    private val grid = RecoveryFields(::onValueChange)
    private val seedWords = MutableStateFlow(grid.reset(SeedPhrase.SEED_PHRASE_SIZE))

    private fun selectLength(size: Int) {
        val fields = seedWords.value
        if (covered.value || size == fields.size || size !in fields.availableLengths()) return
        restoreSession.clear()
        fieldPaste.onRead(null)
        seedWords.value = grid.reset(size, fields)
    }

    // Check the fields and the phrase together so a prior edit cannot supply the Next button.
    val state: StateFlow<RestoreSeedState?> =
        combine(seedWords, suggestions, pasteError) { fields, dictionary, paste ->
            val rejected = paste != null
            val retry = paste?.count == fields.size && paste.fields != fields.size
            val words = fields.map { it.innerState.value.trim() }
            val complete = words.none { it.isBlank() }
            val accepted = !rejected && complete && validateSeed(words) != null
            val valid = words.map { word ->
                when {
                    accepted || dictionary == null || word.isBlank() -> true
                    complete -> dictionary.binarySearch(word) >= 0
                    else -> dictionary.hasPrefix(word)
                }
            }
            createState(fields, valid, accepted).copy(
                isPasteError = rejected && !retry,
                pasteAgain = retry,
                suggestedLength = paste?.takeIf { it.count != it.fields }?.count
                    ?.takeIf { it != fields.size && it in fields.availableLengths() },
                isPhraseError = complete && !accepted && !rejected && dictionary != null,
            )
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
            initialValue = null
        )

    val suggestionsState =
        combine(state, suggestions) { current, dictionary ->
            RestoreSeedSuggestionsState(
                isVisible = current?.nextButton == null && dictionary != null,
                suggestions = dictionary.orEmpty()
            )
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
            initialValue = null
        )

    private fun createState(
        words: List<SeedWordTextFieldState>,
        seedValidations: List<Boolean>,
        accepted: Boolean
    ) = RestoreSeedState(
        seed =
            SeedTextFieldState(
                values =
                    words
                        .mapIndexed { index, word ->
                            word.copy(isError = !seedValidations[index])
                        }
            ),
        onBack = {
            restoreSession.clear()
            navigationRouter.back()
        },
        onSelectLength = { if (words === seedWords.value) selectLength(it) },
        pasteButton =
            ButtonState(
                text = stringRes(R.string.restore_seed_paste),
                style = ButtonStyle.SECONDARY,
                onClick = grid.pasteAction(::onPasteClicked)
            ),
        dialogButton =
            IconButtonState(
                icon = R.drawable.ic_help,
                onClick = { navigationRouter.forward(SeedInfo) }
            ),
        nextButton =
            ButtonState(
                text = stringRes(R.string.general_next),
                onClick = { onNextClicked(words) },
            ).takeIf { accepted }
    )

    internal fun coverDraft() {
        fieldPaste.onRead(null)
        covered.value = seedWords.value.any { it.innerState.value.isNotEmpty() }
    }

    internal fun discardDraft() {
        covered.value = false
        fieldPaste.onRead(null)
        restoreSession.clear()
        pasteError.value = null
        seedWords.value = grid.reset(seedWords.value.size)
    }

    private fun onNextClicked(expected: List<SeedWordTextFieldState>) {
        viewModelScope.launch {
            if (covered.value || pasteError.value != null || expected !== seedWords.value) return@launch
            val seed = validateSeed(seedWords.value.map { it.innerState.value.trim() }) ?: return@launch
            navigationRouter.forward(RestoreHeight(restoreSession.start(seed)))
        }
    }

    private fun onValueChange(
        index: Int,
        state: SeedWordInnerTextFieldState
    ) {
        if (covered.value) return
        val pasted = fieldPaste.take(state.value)
        if (state.value.trim().any { it.isWhitespace() }) {
            if (pasteSeed(state.value)) pasted?.let { clearClipboard(it) }
        } else {
            updateSeedWord(index, state)
        }
    }

    private fun onPasteClicked() {
        if (covered.value) return
        fieldPaste.onRead(null)
        val paste = readClipboardText()
        if (pasteSeed(paste?.text.orEmpty())) paste?.owner?.let { clearClipboard(it) }
    }

    private fun pasteSeed(text: String): Boolean {
        val words = text.trim().split(Regex("[\\s\\p{Z}]+")).map { it.lowercase(Locale.ROOT) }
        val seed = words.takeIf { it.size == seedWords.value.size }?.let(validateSeed::invoke)
        if (seed == null) restoreSession.clear() else prefillSeed(seed)
        pasteError.value = if (seed == null) RejectedPaste(words.size, seedWords.value.size) else null
        return seed != null
    }

    private fun updateSeedWord(
        index: Int,
        newState: SeedWordInnerTextFieldState
    ) {
        val value = newState.value.trim().lowercase(Locale.ROOT)
        val changed = seedWords.value[index].innerState.value != value
        if (changed) restoreSession.clear()
        seedWords.update {
            val newSeedWords = it.toMutableList()
            newSeedWords[index] = newSeedWords[index].copy(innerState = newState.copy(value = value))
            newSeedWords.toList()
        }
        if (changed) pasteError.value = null
    }

    private fun prefillSeed(seed: SeedPhrase) {
        if (seedWords.value.map { it.innerState.value } != seed.split) restoreSession.clear()
        seedWords.update {
            val newSeedWords = it.toMutableList()
            seed.split.forEachIndexed { index, word ->
                val oldState = newSeedWords[index]
                newSeedWords[index] = oldState.copy(innerState = oldState.innerState.copy(value = word))
            }
            newSeedWords.toList()
        }
    }

}

// Keep edits on the input dispatcher. A prefix occupies a contiguous range in the sorted dictionary.
private fun List<String>.hasPrefix(prefix: String) =
    binarySearch { if (it.startsWith(prefix)) 0 else it.compareTo(prefix) } >= 0

// Ignore queued field edits and paste events from a discarded grid, even if its replacement has the same size.
private class RecoveryFields(private val edit: (Int, SeedWordInnerTextFieldState) -> Unit) {
    private var owner = Any()

    fun reset(size: Int, draft: List<SeedWordTextFieldState> = emptyList()): List<SeedWordTextFieldState> {
        val token = Any()
        owner = token
        return List(size) { index ->
            SeedWordTextFieldState(
                innerState = draft.getOrNull(index)?.innerState ?: SeedWordInnerTextFieldState(""),
                onValueChange = { if (owner === token) edit(index, it) },
                isError = false,
            )
        }
    }

    fun pasteAction(paste: () -> Unit): () -> Unit {
        val token = owner
        return { if (owner === token) paste() }
    }
}
