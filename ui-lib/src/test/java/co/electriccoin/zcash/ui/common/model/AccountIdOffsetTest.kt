package co.electriccoin.zcash.ui.common.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class AccountIdOffsetTest {
    @Test
    fun collidingLegacyOffsetsHaveIndependentReminderIdentities() {
        val first = "00000000000040008000000000000000"
        val second = "00000000000040008000000000002662"
        assertEquals(accountIdOffset(first), accountIdOffset(second))
        assertTrue(!canRetireLegacyReminder(first, listOf(first, second), emptyList()))
        assertTrue(!canRetireLegacyReminder(first, listOf(first), listOf(second)))
        assertTrue(!canRetireLegacyReminder(first, emptyList(), emptyList()))
        assertTrue(canRetireLegacyReminder(first, listOf(first), emptyList()))
        assertTrue(canRetireLegacyReminder(first, listOf("other"), emptyList()))
        assertTrue(!canRetireLegacyReminder(first, listOf(second), emptyList()))
        assertNotEquals(migrationReminderTag(first), migrationReminderTag(second))
        assertEquals(migrationReminderTag(first), migrationReminderTag(first))
        assertTrue(first !in migrationReminderTag(first))
    }

    @Test
    fun offsetIsWithinSixteenBitRange() {
        val offset = accountIdOffset("a1b2c3d4")
        assertTrue(offset in 0..0xFFFF, "offset $offset out of range")
    }

    @Test
    fun offsetIsDeterministicForSameId() {
        assertEquals(accountIdOffset("deadbeef"), accountIdOffset("deadbeef"))
    }

    @Test
    fun offsetDiffersForTwoRepresentativeAccounts() {
        // Two representative account key ids (Zashi vs Keystone).
        assertNotEquals(accountIdOffset("0011223344556677"), accountIdOffset("8899aabbccddeeff"))
    }
}
