@file:Suppress("TooManyFunctions")

package co.electriccoin.zcash.ui.screen.restore.seed

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement.spacedBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.appbar.ZashiTopAppBarTags
import co.electriccoin.zcash.ui.design.LocalKeyboardManager
import co.electriccoin.zcash.ui.design.component.BlankBgScaffold
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.ChipButtonState
import co.electriccoin.zcash.ui.design.component.IconButtonState
import co.electriccoin.zcash.ui.design.component.SeedTextFieldHandle
import co.electriccoin.zcash.ui.design.component.SeedTextFieldState
import co.electriccoin.zcash.ui.design.component.SeedWordInnerTextFieldState
import co.electriccoin.zcash.ui.design.component.SeedWordTextFieldState
import co.electriccoin.zcash.ui.design.component.SegmentedControlItem
import co.electriccoin.zcash.ui.design.component.ZodlTabLayout
import co.electriccoin.zcash.ui.design.component.TextSelection
import co.electriccoin.zcash.ui.design.component.ZashiButton
import co.electriccoin.zcash.ui.design.component.ZashiChipButton
import co.electriccoin.zcash.ui.design.component.ZashiIconButton
import co.electriccoin.zcash.ui.design.component.ZashiSeedTextField
import co.electriccoin.zcash.ui.design.component.ZashiSmallTopAppBar
import co.electriccoin.zcash.ui.design.component.ZashiTopAppBarBackNavigation
import co.electriccoin.zcash.ui.design.component.rememberSeedTextFieldHandle
import co.electriccoin.zcash.ui.design.component.rememberZashiFrostState
import co.electriccoin.zcash.ui.design.component.zashiFrostSource
import co.electriccoin.zcash.ui.design.component.zashiFrostedFooter
import co.electriccoin.zcash.ui.design.component.zashiFrostedHeader
import co.electriccoin.zcash.ui.design.newcomponent.PreviewScreens
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.theme.colors.ZashiColors
import co.electriccoin.zcash.ui.design.theme.typography.ZashiTypography
import co.electriccoin.zcash.ui.design.util.scaffoldPadding
import co.electriccoin.zcash.ui.design.util.stringRes
import java.util.Locale

@Composable
fun RestoreSeedView(
    state: RestoreSeedState,
    suggestionsState: RestoreSeedSuggestionsState
) {
    // A different grid owns its focus requesters, keyboard handlers and suggestions.
    key(state.seed.values.size) { RecoveryGrid(state, suggestionsState) }
}

@Composable
private fun RecoveryGrid(state: RestoreSeedState, suggestionsState: RestoreSeedSuggestionsState) {
    val handle = rememberSeedTextFieldHandle(state.seed)

    val focusManager = LocalFocusManager.current
    var wasKeyboardOpen by remember { mutableStateOf(false) }
    val keyboardManager = LocalKeyboardManager.current
    val isKeyboardOpen = keyboardManager.isOpen
    LaunchedEffect(isKeyboardOpen) {
        if (wasKeyboardOpen && !isKeyboardOpen) {
            focusManager.clearFocus(true)
        }
        wasKeyboardOpen = isKeyboardOpen
    }

    val hazeState = rememberZashiFrostState()

    BlankBgScaffold(
        topBar = {
            AppBar(
                state = state,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .zashiFrostedHeader(hazeState)
            )
        },
        bottomBar = {
            BottomBar(
                state = state,
                suggestionsState = suggestionsState,
                handle = handle,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .zashiFrostedFooter(hazeState)
                        .navigationBarsPadding()
                        .imePadding()
            )
        },
        content = { padding ->
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .zashiFrostSource(hazeState)
            ) {
                Content(
                    state = state,
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .scaffoldPadding(padding),
                    handle = handle
                )
            }
        }
    )
}

@Composable
fun CoveredRecoveryWords(state: RestoreSeedState, onShow: () -> Unit) {
    BlankBgScaffold(topBar = { AppBar(state) }) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).scaffoldPadding(padding)
        ) {
            Text(
                text = stringResource(R.string.restore_hidden_title),
                style = ZashiTypography.header6,
                color = ZashiColors.Text.textPrimary,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.restore_hidden_detail),
                style = ZashiTypography.textSm,
                color = ZashiColors.Text.textPrimary,
            )
            Spacer(Modifier.height(20.dp))
            ZashiButton(
                state = ButtonState(text = stringRes(R.string.restore_show_words), onClick = onShow),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun Content(
    state: RestoreSeedState,
    handle: SeedTextFieldHandle,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
    ) {
        Text(
            text = stringResource(R.string.restore_subtitle),
            style = ZashiTypography.header6,
            color = ZashiColors.Text.textPrimary,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.height(8.dp))
        val empty = state.seed.values.all { it.innerState.value.isEmpty() }
        Text(
            text = if (empty) {
                stringResource(R.string.restoreWallet_info)
            } else {
                stringResource(R.string.private_restore_selected, state.seed.values.size)
            },
            style = ZashiTypography.textSm,
            color = ZashiColors.Text.textPrimary
        )
        Spacer(Modifier.height(20.dp))
        val lengths = state.seed.values.availableLengths()
        if (lengths.size > 1) {
            ZodlTabLayout(
                items = lengths.map { count ->
                    SegmentedControlItem(
                        text = stringRes(stringResource(R.string.private_restore_count, count)),
                        isSelected = count == state.seed.values.size,
                        onClick = { state.onSelectLength(count) },
                    )
                },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(16.dp))
        }
        state.pasteButton?.let {
            ZashiButton(
                state = it,
                modifier = Modifier.fillMaxWidth().testTag(RestoreSeedTag.PASTE)
            )
            Spacer(Modifier.height(16.dp))
        }
        if (state.isPasteError || state.pasteAgain) {
            Text(
                text = when {
                    state.pasteAgain -> stringResource(R.string.restore_seed_paste_again)
                    state.suggestedLength != null ->
                        stringResource(R.string.restore_seed_paste_length, state.suggestedLength)
                    else -> stringResource(R.string.restore_seed_paste_error, state.seed.values.size)
                },
                color = ZashiColors.Text.textError,
                style = ZashiTypography.textSm,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
            Spacer(Modifier.height(12.dp))
        }
        ZashiSeedTextField(
            state = state.seed,
            handle = handle,
            wordModifier = { Modifier.testTag(RestoreSeedTag.SEED_WORD_TEXT_FIELD) }
        )
    }
}

@Composable
private fun AppBar(
    state: RestoreSeedState,
    modifier: Modifier = Modifier
) {
    ZashiSmallTopAppBar(
        title = stringResource(R.string.root_existingWallet_restore),
        modifier = modifier,
        navigationAction = {
            ZashiTopAppBarBackNavigation(
                onBack = state.onBack,
                modifier = Modifier.testTag(ZashiTopAppBarTags.BACK)
            )
        },
        regularActions = {
            ZashiIconButton(state.dialogButton, modifier = Modifier.size(40.dp))
            Spacer(Modifier.width(20.dp))
        },
        colors =
            ZcashTheme.colors.topAppBarColors.copyColors(
                containerColor = Color.Transparent
            ),
    )
}

@Suppress("ComplexCondition", "CyclomaticComplexMethod")
@Composable
private fun BottomBar(
    state: RestoreSeedState,
    suggestionsState: RestoreSeedSuggestionsState,
    handle: SeedTextFieldHandle,
    modifier: Modifier = Modifier,
) {
    val suggestions by remember(suggestionsState, handle) {
        derivedStateOf { getFilteredSuggestions(suggestionsState, handle) }
    }
    var previousIndex by remember { mutableIntStateOf(handle.selectedIndex) }

    LaunchedEffect(handle.selectedIndex, handle.selectedText) {
        if (
            suggestions.size == 1 &&
            previousIndex == handle.selectedIndex &&
            suggestions.contains(handle.selectedText)
        ) {
            val nextIndex =
                state.seed.values
                    .withIndex()
                    .indexOfFirst { (index, field) ->
                        index > handle.selectedIndex && (field.innerState.value.isBlank() || field.isError)
                    }

            handle.setSelectedIndex(nextIndex)
        }
        previousIndex = handle.selectedIndex
    }

    if (state.nextButton != null) {
        ZashiButton(
            state = state.nextButton,
            modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        )
    } else if (suggestionsState.isVisible &&
        handle.selectedIndex >= 0 &&
        !handle.selectedText.isNullOrEmpty() &&
        !(suggestions.size == 1 && suggestions.contains(handle.selectedText))
    ) {
        if (suggestions.isEmpty()) {
            Warn(
                modifier = modifier,
                message = stringResource(R.string.restore_seed_check_word, handle.selectedIndex + 1)
            )
        } else {
            Surface(
                modifier.padding(top = 8.dp),
                color = Color.Transparent
            ) {
                LazyRow(
                    modifier =
                        Modifier
                            .testTag(RestoreSeedTag.AUTOCOMPLETE_LAYOUT)
                            .fillMaxWidth(),
                    contentPadding = PaddingValues(ZcashTheme.dimens.spacingSmall),
                    horizontalArrangement = spacedBy(6.dp)
                ) {
                    items(suggestions) {
                        ZashiChipButton(
                            state =
                                ChipButtonState(
                                    text = stringRes(it),
                                    onClick = {
                                        val selectedIndex = handle.selectedIndex
                                        if (selectedIndex >= 0) {
                                            state.seed.values[selectedIndex].onValueChange(
                                                SeedWordInnerTextFieldState(value = it, selection = TextSelection.End)
                                            )

                                            val nextIndex =
                                                state.seed.values
                                                    .withIndex()
                                                    .indexOfFirst { (index, field) ->
                                                        index > selectedIndex &&
                                                            (field.innerState.value.isBlank() || field.isError)
                                                    }

                                            if (nextIndex != -1) {
                                                handle.setSelectedIndex(nextIndex)
                                            }
                                        }
                                    }
                                ),
                            modifier = Modifier.testTag(RestoreSeedTag.AUTOCOMPLETE_ITEM)
                        )
                    }
                }
            }
        }
    } else if (state.isPhraseError) {
        val firstError = state.seed.values.indexOfFirst { it.isError }
        Warn(
            modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
            message = if (firstError >= 0) {
                stringResource(R.string.restore_seed_check_word, firstError + 1)
            } else {
                stringResource(R.string.restore_seed_check_order)
            }
        )
    }
}

@Composable
private fun Warn(
    modifier: Modifier = Modifier,
    message: String,
) {
    Box(
        modifier = modifier.padding(horizontal = 16.dp, vertical = 4.dp)
    ) {
        Surface(
            shape = RoundedCornerShape(size = ZcashTheme.dimens.tinyRippleEffectCorner),
            color = ZcashTheme.colors.primaryColor,
            border =
                BorderStroke(
                    width = ZcashTheme.dimens.chipStroke,
                    color = ZcashTheme.colors.layoutStrokeSecondary
                ),
            shadowElevation = ZcashTheme.dimens.chipShadowElevation
        ) {
            Text(
                color = ZcashTheme.colors.textPrimary,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(ZcashTheme.dimens.spacingSmall),
                textAlign = TextAlign.Center,
                text = message
            )
        }
    }
}

private fun getFilteredSuggestions(
    suggestionsState: RestoreSeedSuggestionsState,
    handle: SeedTextFieldHandle,
): List<String> {
    val trimmed =
        handle.selectedText
            ?.lowercase(Locale.US)
            ?.trim()
            .orEmpty()
    if (trimmed.isBlank()) return suggestionsState.suggestions
    return suggestionsState.suggestions.filter { it.startsWith(trimmed) }
}

@PreviewScreens
@Composable
private fun Preview() =
    ZcashTheme {
        RestoreSeedView(
            state =
                RestoreSeedState(
                    seed =
                        SeedTextFieldState(
                            values =
                                (1..24).map {
                                    SeedWordTextFieldState(
                                        innerState =
                                            SeedWordInnerTextFieldState(
                                                value = "asd",
                                                selection = TextSelection.Start
                                            ),
                                        onValueChange = { },
                                        isError = false
                                    )
                                }
                        ),
                    onBack = {},
                    dialogButton = IconButtonState(R.drawable.ic_help) {},
                    nextButton =
                        ButtonState(
                            text = stringRes("Next"),
                            onClick = {}
                        )
                ),
            suggestionsState =
                RestoreSeedSuggestionsState(
                    isVisible = true,
                    suggestions = listOf("Word 1", "Word 2"),
                )
        )
    }
