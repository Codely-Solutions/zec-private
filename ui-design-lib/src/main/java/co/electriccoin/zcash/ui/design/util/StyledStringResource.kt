package co.electriccoin.zcash.ui.design.util

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import java.util.Formattable
import java.util.FormattableFlags
import java.util.Formatter

sealed interface StyledStringResource {
    data class ByStringResource(
        val resource: StringResource,
        val style: StyledStringStyle,
    ) : StyledStringResource

    data class ByResource(
        @param:StringRes val resource: Int,
        val style: StyledStringStyle,
        val args: List<Any>
    ) : StyledStringResource

    operator fun plus(
        other: StyledStringResource
    ): StyledStringResource = CompositeStyledStringResource(listOf(this, other))
}

private data class CompositeStyledStringResource(
    val resources: List<StyledStringResource>
) : StyledStringResource

@Stable
fun styledStringResource(
    value: String,
    style: StyledStringStyle = StyledStringStyle(),
): StyledStringResource =
    stringRes(value).withStyle(style)

infix fun StringResource.withStyle(style: StyledStringStyle = StyledStringStyle()): StyledStringResource =
    StyledStringResource.ByStringResource(resource = this, style = style)

@Stable
fun styledStringResource(
    @StringRes resource: Int,
    style: StyledStringStyle,
    vararg args: Any
): StyledStringResource =
    StyledStringResource.ByResource(
        resource = resource,
        style = style,
        args = args.toList()
    )

@Stable
fun styledStringResource(
    @StringRes resource: Int,
    color: StringResourceColor,
    fontWeight: FontWeight?,
    font: StyledStringFont?,
    vararg args: Any
): StyledStringResource =
    StyledStringResource.ByResource(
        resource = resource,
        style =
            StyledStringStyle(
                color = color,
                fontWeight = fontWeight,
                font = font
            ),
        args = args.toList()
    )

@Stable
fun styledStringResource(
    @StringRes resource: Int,
    fontWeight: FontWeight?,
    vararg args: Any
): StyledStringResource =
    StyledStringResource.ByResource(
        resource = resource,
        style =
            StyledStringStyle(
                color = StringResourceColor.PRIMARY,
                fontWeight = fontWeight
            ),
        args = args.toList()
    )

@Stable
fun styledStringResource(
    @StringRes resource: Int,
    color: StringResourceColor,
    vararg args: Any
): StyledStringResource =
    StyledStringResource.ByResource(
        resource = resource,
        style =
            StyledStringStyle(
                color = color,
                fontWeight = null
            ),
        args = args.toList()
    )

@Stable
fun styledStringResource(
    @StringRes resource: Int,
    vararg args: Any
): StyledStringResource =
    StyledStringResource.ByResource(
        resource = resource,
        style = StyledStringStyle(),
        args = args.toList()
    )

@Suppress("SpreadOperator")
@Composable
fun StyledStringResource.getValue() =
    when (this) {
        is StyledStringResource.ByStringResource -> {
            buildAnnotatedString {
                withStyle(style = style.toSpanStyle()) {
                    append(resource.getValue())
                }
            }
        }

        is StyledStringResource.ByResource -> {
            val argsStrings =
                args.map { arg ->
                    when (arg) {
                        is StringResource -> {
                            arg.getValue()
                        }

                        is StyledStringResource -> {
                            when (arg) {
                                is StyledStringResource.ByResource -> {
                                    stringRes(
                                        arg.resource,
                                        *arg.args.map { if (it is StringResource) it.getValue() else it }.toTypedArray()
                                    ).getValue()
                                }

                                is StyledStringResource.ByStringResource -> {
                                    arg.resource.getValue()
                                }

                                is CompositeStyledStringResource -> {
                                    arg.convertComposite()
                                }
                            }
                        }

                        else -> {
                            arg
                        }
                    }
                }

            val formatted = argsStrings.mapIndexed { index, value ->
                val argumentStyle = when (val arg = args[index]) {
                    is StyledStringResource.ByResource -> arg.style
                    is StyledStringResource.ByStringResource -> arg.style
                    else -> null
                }
                if (argumentStyle == null) value else StyledArgument(value.toString(), argumentStyle.toSpanStyle())
            }
            val fullString = stringRes(resource, *formatted.toTypedArray()).getValue()
            val base = style.toSpanStyle()
            buildAnnotatedString {
                withStyle(base) { append(fullString) }
                formatted.filterIsInstance<StyledArgument>().forEach { it.applyTo(this) }
            }
        }

        is CompositeStyledStringResource -> {
            convertComposite()
        }
    }

@Composable
private fun CompositeStyledStringResource.convertComposite(): AnnotatedString =
    buildAnnotatedString {
        resources.forEach {
            val value: AnnotatedString = it.getValue()
            append(value)
        }
    }

// Capture each localized placeholder as Formatter writes it. Searching the finished text
// cannot distinguish equal amounts, repeated placeholders or a value inside another value.
internal class StyledArgument(private val text: String, private val style: SpanStyle) : Formattable {
    private val ranges = mutableListOf<IntRange>()

    override fun formatTo(formatter: Formatter, flags: Int, width: Int, precision: Int) {
        val start = formatter.toString().length
        if (flags == 0 && width < 0 && precision < 0) {
            formatter.out().append(text)
        } else {
            val pattern = buildString {
                append('%')
                if (flags and FormattableFlags.LEFT_JUSTIFY != 0) append('-')
                if (width >= 0) append(width)
                if (precision >= 0) append('.').append(precision)
                append(if (flags and FormattableFlags.UPPERCASE != 0) 'S' else 's')
            }
            formatter.format(pattern, text)
        }
        ranges.add(start until formatter.toString().length)
    }

    fun applyTo(builder: AnnotatedString.Builder) {
        for (range in ranges) {
            if (!range.isEmpty()) builder.addStyle(style, range.first, range.last + 1)
        }
    }

    override fun toString() = text
}
