package co.electriccoin.zcash.ui.design.component

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.theme.typography.ZashiTypography
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.StringResource.Companion.NUMBER_FORMAT_LOCALE
import co.electriccoin.zcash.ui.design.util.getString
import co.electriccoin.zcash.ui.design.util.getValue
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.stringResByDynamicNumber
import co.electriccoin.zcash.ui.design.util.stringResByNumber
import java.math.BigDecimal
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.text.ParseException

/**
 * The single-line number field for amounts and other numbers. The keyboard is asked not to learn
 * from what is typed, by [WithoutPersonalizedLearning].
 */
@Suppress("LongParameterList")
@Composable
fun ZashiNumberTextField(
    state: NumberTextFieldState,
    modifier: Modifier = Modifier,
    innerModifier: Modifier = ZashiTextFieldDefaults.innerModifier,
    textStyle: TextStyle = ZashiNumberTextFieldDefaults.textStyle,
    placeholder: @Composable (() -> Unit)? = { ZashiNumberTextFieldDefaults.Placeholder() },
    prefix: @Composable (() -> Unit)? = null,
    suffix: @Composable (() -> Unit)? = null,
    leadingIcon: @Composable (() -> Unit)? = null,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
    shape: Shape = ZashiTextFieldDefaults.shape,
    contentPadding: PaddingValues =
        ZashiTextFieldDefaults.contentPadding(
            leadingIcon = leadingIcon,
            suffix = suffix,
            trailingIcon = null,
            prefix = prefix
        ),
    colors: ZashiTextFieldColors = ZashiTextFieldDefaults.defaultColors()
) {
    val textFieldState = createTextFieldState(state)
    ZashiTextField(
        state = textFieldState,
        modifier = modifier,
        innerModifier = innerModifier,
        textStyle = textStyle,
        placeholder = placeholder,
        leadingIcon = leadingIcon,
        trailingIcon = null,
        prefix = prefix,
        suffix = suffix,
        visualTransformation = visualTransformation,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        singleLine = true,
        maxLines = 1,
        minLines = 1,
        interactionSource = interactionSource,
        shape = shape,
        contentPadding = contentPadding,
        colors = colors,
    )
}

@Composable
private fun createTextFieldState(state: NumberTextFieldState): EnhancedTextFieldState {
    val context = LocalContext.current
    val text = state.innerState.innerTextFieldState.value.getValue()
    val selection =
        when (val selection = state.innerState.innerTextFieldState.selection) {
            is TextSelection.ByTextRange -> {
                TextSelection.ByTextRange(
                    TextRange(
                        selection.range.start.coerceAtMost(text.length),
                        selection.range.end.coerceAtMost(text.length)
                    )
                )
            }

            TextSelection.End -> {
                selection
            }

            TextSelection.Start -> {
                selection
            }
        }

    val textFieldState =
        EnhancedTextFieldState(
            innerState =
                state.innerState.innerTextFieldState.copy(
                    value = stringRes(text),
                    selection = selection
                ),
            isEnabled = state.isEnabled,
            error = state.explicitError ?: state.defaultNumberError.takeIf { state.innerState.isError },
            onValueChange = { innerState ->
                state.onValueChange(
                    state.innerState.edited(text, innerState.value.getString(context), innerState.selection)
                )
            }
        )
    return textFieldState
}

data class NumberTextFieldState(
    val innerState: NumberTextFieldInnerState = NumberTextFieldInnerState(),
    val isEnabled: Boolean = true,
    val explicitError: StringResource? = null,
    val defaultNumberError: StringResource = stringRes(""),
    val onValueChange: (NumberTextFieldInnerState) -> Unit,
) {
    val isError = explicitError != null || innerState.isError
}

data class NumberTextFieldInnerState(
    val innerTextFieldState: InnerTextFieldState =
        InnerTextFieldState(
            value = stringRes(value = ""),
            selection = TextSelection.Start
        ),
    val amount: BigDecimal? = null,
    val lastValidAmount: BigDecimal? = null,
) {
    val isError = amount == null && !innerTextFieldState.value.isEmpty()

    internal fun edited(displayed: String, input: String, selection: TextSelection): NumberTextFieldInnerState {
        // A rounded preview can represent a more precise amount. Padding and cursor moves preserve it.
        val trimmed = input.trim(' ', '\u00A0', '\u202F')
        if (trimmed == displayed) return copy(innerTextFieldState = innerTextFieldState.copy(selection = selection))
        val normalized = ZashiNumberTextFieldParser.normalizeInput(trimmed)
        val parsed = ZashiNumberTextFieldParser.toBigDecimalOrNull(normalized)
        return copy(
            innerTextFieldState = innerTextFieldState.copy(value = stringRes(normalized), selection = selection),
            amount = parsed,
            lastValidAmount = parsed ?: lastValidAmount,
        )
    }

    companion object {
        fun fromAmount(amount: BigDecimal) =
            NumberTextFieldInnerState(
                innerTextFieldState =
                    InnerTextFieldState(
                        value = stringResByNumber(amount, includeGroupingSeparator = false),
                        selection = TextSelection.Start
                    ),
                amount = amount,
                lastValidAmount = amount
            )
    }
}

object ZashiNumberTextFieldDefaults {
    val textStyle
        @Composable get() = ZashiTypography.textMd.copy(fontWeight = FontWeight.Medium)

    @Composable
    fun Placeholder(
        modifier: Modifier = Modifier,
        style: TextStyle = ZashiTypography.textMd,
        fontWeight: FontWeight = FontWeight.Normal,
        textAlign: TextAlign = TextAlign.Start,
        contentAlignment: Alignment = Alignment.CenterStart,
        text: String = stringResByDynamicNumber(0).getValue()
    ) {
        ZashiAutoSizeText(
            text = text,
            modifier = modifier,
            style = style,
            fontWeight = fontWeight,
            textAlign = textAlign,
            maxLines = 1,
            contentAlignment = contentAlignment
        )
    }
}

object ZashiNumberTextFieldParser {
    /**
     * A single comma or period is decimal. For pasted amounts, validate every grouping before
     * removing separators. Leave malformed input visible and unparseable so it can be corrected.
     */
    @Suppress("ReturnCount")
    fun normalizeInput(input: String): String {
        val symbols = DecimalFormatSymbols(NUMBER_FORMAT_LOCALE)
        val decimalSeparator = symbols.decimalSeparator
        val separators = setOf(decimalSeparator, symbols.groupingSeparator)

        val cleaned = normalizeSpaces(input, separators)
        if (' ' in cleaned) return cleaned
        val lastSeparatorIndex = cleaned.indexOfLast { it in separators }
        if (lastSeparatorIndex < 0) return cleaned

        if (lastSeparatorIndex == cleaned.lastIndex) {
            // Trailing separator: only the decimal point when the rest isn't already a decimal.
            val normalizedHead = normalizeInput(cleaned.trimEnd { it in separators })
            return if (normalizedHead.contains(decimalSeparator)) {
                normalizedHead
            } else {
                "$normalizedHead$decimalSeparator"
            }
        }

        val marks = cleaned.filter { it in separators }
        val repeated = marks.length > 1 && marks.all { it == marks.first() }
        val whole = if (repeated) cleaned else cleaned.take(lastSeparatorIndex)
        if (marks.length > 1) {
            val decimal = cleaned[lastSeparatorIndex]
            if (!repeated && decimal in whole) return cleaned
            if (!validGroups(whole.split(marks.first()))) return cleaned
        }
        val integer = whole.filterNot { it in separators }
        return if (repeated) integer else "$integer$decimalSeparator" + cleaned.substring(lastSeparatorIndex + 1)
    }

    private fun normalizeSpaces(input: String, separators: Set<Char>): String {
        val spaced = input.replace('\u00A0', ' ').replace('\u202F', ' ').trim(' ')
        return if (' ' in spaced) {
            val whole = spaced.takeWhile { it !in separators }
            val suffix = spaced.drop(whole.length)
            if (!validGroups(whole.split(' ')) || ' ' in suffix || suffix.count { it in separators } > 1) {
                return spaced
            }
            whole.replace(" ", "") + suffix
        } else {
            spaced
        }
    }

    @Suppress("MagicNumber")
    private fun validGroups(groups: List<String>): Boolean {
        val leading = groups.first()
        val middle = groups.drop(1).dropLast(1)
        val western = leading.length in 1..3 && middle.all { it.length == 3 }
        val indian = leading.length in 1..2 && middle.all { it.length == 2 }
        return leading.isNotEmpty() && leading.first() in '1'..'9' &&
            groups.last().length == 3 && (western || indian)
    }

    /**
     * Convert user's [input] to a number of type [BigDecimal]. The decimal separator is derived from the
     * forced number locale ([StringResource.NUMBER_FORMAT_LOCALE]).
     *
     * This function first validates the input format, then uses DecimalFormat with isParseBigDecimal=true
     * to parse the string. According to Java documentation, when isParseBigDecimal is true, parse() should
     * always return BigDecimal directly, making type conversion unnecessary in most cases.
     *
     * @param input The normalized string to parse (should be already processed by normalizeInput)
     * @return [BigDecimal] if [input] is a valid number representation, null otherwise
     */
    @Suppress("ReturnCount")
    fun toBigDecimalOrNull(input: String): BigDecimal? {
        val symbols = DecimalFormatSymbols(NUMBER_FORMAT_LOCALE)
        if (!isValidNumericWithOptionalDecimalSeparator(input = input, symbols = symbols)) return null
        val pattern = (DecimalFormat.getInstance(NUMBER_FORMAT_LOCALE) as? DecimalFormat)?.toPattern()

        val decimalFormat =
            if (pattern != null) {
                DecimalFormat(pattern, symbols).apply { this.isParseBigDecimal = true }
            } else {
                DecimalFormat().apply {
                    this.decimalFormatSymbols = symbols
                    this.isParseBigDecimal = true
                }
            }

        return try {
            when (val parsedNumber = decimalFormat.parse(input)) {
                null -> null

                is BigDecimal -> parsedNumber

                // The following branches should rarely/never execute when isParseBigDecimal=true,
                // but are kept as defensive fallbacks. Using string conversion to avoid precision loss.
                is Double -> BigDecimal.valueOf(parsedNumber)

                is Float -> BigDecimal(parsedNumber.toString())

                else -> BigDecimal(parsedNumber.toString())
            }
        } catch (_: ParseException) {
            return null
        } catch (_: NumberFormatException) {
            return null
        }
    }

    /**
     * Validates if the input string represents a valid numeric format with an optional decimal separator.
     *
     * Valid patterns:
     * - Integer: "123"
     * - Decimal: "123.456" or "123,456" (depending on locale)
     * - Trailing separator: "123." or "123,"
     * - Leading separator: ".123" or ",123"
     * - Zero: "0"
     *
     * Invalid patterns:
     * - Empty: ""
     * - Only separator: "." or ","
     * - Multiple separators: "12.34.56"
     * - Non-numeric: "abc", "12a34"
     *
     * @param input The string to validate (should be already normalized via normalizeInput)
     * @param symbols The decimal format symbols containing the decimal separator for the locale
     * @return true if the input is a valid numeric format, false otherwise
     */
    private fun isValidNumericWithOptionalDecimalSeparator(
        input: String,
        symbols: DecimalFormatSymbols
    ): Boolean {
        if (input.isEmpty()) return false

        // Escape the decimal separator for use in regex
        // We need to escape all regex metacharacters: . ^ $ * + ? { } [ ] \ | ( )
        val decimalSeparator = Regex.escape(symbols.decimalSeparator.toString())

        // Pattern breakdown:
        // ^(?:\d+SEPARATOR?\d*|SEPARATOR\d+)$
        // - First alternative: digits, optional separator, optional digits (e.g., "123", "123.", "123.45")
        // - Second alternative: separator followed by digits (e.g., ".45")
        val regex = Regex("^(?:\\d+$decimalSeparator?\\d*|$decimalSeparator\\d+)$")

        return regex.matches(input)
    }
}

@Composable
@Preview
private fun Preview() =
    ZcashTheme {
        BlankSurface {
            Column(modifier = Modifier.fillMaxSize()) {
                ZashiNumberTextField(
                    state = NumberTextFieldState {},
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
