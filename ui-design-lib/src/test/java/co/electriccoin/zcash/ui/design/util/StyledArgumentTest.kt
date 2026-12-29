package co.electriccoin.zcash.ui.design.util

import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals

class StyledArgumentTest {
    @Test
    fun emphasisFollowsLocalizedArgumentsEvenWhenAmountsOverlap() {
        val bold = SpanStyle(fontWeight = FontWeight.Bold)
        for (deposit in listOf("1 BTC", "11 BTC")) {
            val received = StyledArgument(deposit, bold)
            val short = StyledArgument("1 BTC", bold)
            val message = String.format(Locale.US, "1 BTC %2\$s / %1\$s / %2\$s", received, short)
            val result = buildAnnotatedString {
                append(message)
                received.applyTo(this)
                short.applyTo(this)
            }
            assertEquals("1 BTC 1 BTC / $deposit / 1 BTC", result.text)
            val spans = result.spanStyles.sortedBy { it.start }
            assertEquals(listOf(6, 14, 17 + deposit.length), spans.map { it.start })
            assertEquals(listOf("1 BTC", deposit, "1 BTC"), spans.map { message.substring(it.start, it.end) })
        }
    }
}
