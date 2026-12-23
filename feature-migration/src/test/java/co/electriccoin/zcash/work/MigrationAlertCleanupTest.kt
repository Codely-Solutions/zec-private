package co.electriccoin.zcash.work

import co.electriccoin.zcash.ui.common.provider.MigrationNotifier
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MigrationAlertCleanupTest {
    @Test
    fun resetRetiresOnlyMigrationIdsAcrossChannelGenerations() {
        for (channel in listOf("migration_channel", MigrationNotifier.CHANNEL_ID)) {
            for (base in listOf(0x10_0000, 0x40_0000)) {
                assertTrue(MigrationNotifier.isMigrationAlert(channel, base))
                assertTrue(MigrationNotifier.isMigrationAlert(channel, base + 0xFFFF))
                assertFalse(MigrationNotifier.isMigrationAlert(channel, base - 1))
                assertFalse(MigrationNotifier.isMigrationAlert(channel, base + 0x10000))
                assertFalse(MigrationNotifier.isMigrationAlert("other", base))
            }
        }
    }
}
