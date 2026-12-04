package co.electriccoin.zcash.receive

import kotlin.test.Test
import kotlin.test.assertEquals

class ReceiveAddressesTest {
    @Test
    fun preservesPayloadsAndExpandsOnlyTheSelectedReceiver() {
        val addresses = ReceiveAddresses("test-shielded-address", "test-transparent-address")

        assertEquals(
            listOf(ReceiveAddressRow(ReceiveReceiver.SHIELDED, addresses.shielded, true),
                ReceiveAddressRow(ReceiveReceiver.TRANSPARENT, addresses.transparent.orEmpty(), false)),
            addresses.rows(),
        )
        assertEquals(
            listOf(false, true),
            addresses.copy(selection = ReceiveReceiver.TRANSPARENT).rows().map { it.isExpanded },
        )
    }

    @Test
    fun expandsShieldedWhenThereIsNoTransparentReceiver() {
        val addresses = ReceiveAddresses("test-shielded-address", null, ReceiveReceiver.TRANSPARENT)

        assertEquals(ReceiveAddressRow(ReceiveReceiver.SHIELDED, addresses.shielded, true), addresses.rows().single())
    }

    @Test
    fun onlyShortensAddressesLongerThanTwentyCharactersForPresentation() {
        assertEquals("0123456789abcdefghij", compactAddress("0123456789abcdefghij"))
        assertEquals("0123456789...abcdefghij", compactAddress("0123456789xabcdefghij"))
    }
}
