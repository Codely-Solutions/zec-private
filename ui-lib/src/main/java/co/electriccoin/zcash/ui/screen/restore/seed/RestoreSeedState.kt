package co.electriccoin.zcash.ui.screen.restore.seed

import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.IconButtonState
import co.electriccoin.zcash.ui.design.component.SeedTextFieldState
import co.electriccoin.zcash.ui.design.component.SeedWordTextFieldState

private const val WORDS_12 = 12
private const val WORDS_18 = 18
private const val WORDS_24 = 24
private val recoveryLengths = listOf(WORDS_12, WORDS_18, WORDS_24)

internal fun List<SeedWordTextFieldState>.availableLengths(): List<Int> {
    val lastWord = indexOfLast { it.innerState.value.isNotEmpty() }
    return recoveryLengths.filter { it > lastWord }
}

data class RestoreSeedState(
    val seed: SeedTextFieldState,
    val onBack: () -> Unit,
    val dialogButton: IconButtonState,
    val nextButton: ButtonState?,
    val pasteButton: ButtonState? = null,
    val isPasteError: Boolean = false,
    val suggestedLength: Int? = null,
    val pasteAgain: Boolean = false,
    val isPhraseError: Boolean = false,
    val onSelectLength: (Int) -> Unit = {},
)

data class RestoreSeedSuggestionsState(
    val isVisible: Boolean,
    val suggestions: List<String>,
)
