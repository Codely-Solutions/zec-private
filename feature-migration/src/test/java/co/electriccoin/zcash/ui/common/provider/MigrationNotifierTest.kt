package co.electriccoin.zcash.ui.common.provider

import android.app.Notification
import android.app.NotificationManager
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.accountIdOffset
import co.electriccoin.zcash.ui.common.model.migrationReminderTag
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MigrationNotifierTest {
    @Test
    fun accountAndStepStayDistinctWhenNotificationIdsCollide() {
        val context = RuntimeEnvironment.getApplication()
        val manager = checkNotNull(context.getSystemService(NotificationManager::class.java))
        val accounts = mockk<AccountDataSource> { every { membership } returns MutableStateFlow(null) }
        val alerts = MigrationNotifier(context, accounts)
        alerts.createChannel()
        val first = "Aa"
        val second = "BB"
        assertEquals(accountIdOffset(first), accountIdOffset(second))
        alerts.notifyNoteSplitProgress(first, 1, 2)
        alerts.notifyMigrationTorFailure(second)
        alerts.notifyMigrationStepDue(first)
        val active = manager.activeNotifications
        assertEquals(3, active.size)
        for (entry in active) {
            val notification = entry.notification
            val intent = shadowOf(notification.contentIntent).savedIntent
            val owner = intent.getStringExtra(MigrationNotifier.EXTRA_ACCOUNT_KEY_ID)
            assertEquals(entry.tag, migrationReminderTag(checkNotNull(owner)))
            assertEquals(entry.tag, intent.action)
            val step = intent.getBooleanExtra(MigrationNotifier.EXTRA_RUN_STEP, false)
            assertEquals(!step, intent.getBooleanExtra(MigrationNotifier.EXTRA_OPEN_MIGRATION, false))
            assertEquals(MigrationNotifier.CHANNEL_ID, notification.channelId)
            assertTrue(notification.flags and Notification.FLAG_AUTO_CANCEL != 0)
            assertEquals(owner == first && !step, notification.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
            val expected = when {
                step -> context.getString(R.string.migration_notification_stepDueText)
                owner == second -> context.getString(R.string.migration_notification_torFailureText)
                else -> context.getString(R.string.migration_notification_noteSplitProgress, 1, 2)
            }
            assertEquals(expected, notification.extras.getString(Notification.EXTRA_TEXT))
        }
        alerts.cancelStepDue(first)
        assertEquals(2, manager.activeNotifications.size)
        alerts.cancel(first)
        assertEquals(migrationReminderTag(second), manager.activeNotifications.single().tag)
        fun expectProgress(expected: String) {
            val current = manager.activeNotifications.single()
            assertEquals(migrationReminderTag(second), current.tag)
            assertEquals(expected, current.notification.extras.getString(Notification.EXTRA_TEXT))
        }
        alerts.notifyTransferSent(second, 1, 3)
        expectProgress(context.getString(R.string.migration_notification_transferSent, 1, 3))
        alerts.notifyRescheduleRequired(second, 2, 3)
        expectProgress(context.getString(R.string.migration_notification_rescheduleWithCounts, 2, 3))
        alerts.notifyManualConfirmationRequired(second, 0, 0)
        expectProgress(context.getString(R.string.migration_notification_manualConfirmationGeneric))
        alerts.notifyMigrationPlanInvalid(second)
        expectProgress(context.getString(R.string.migration_notification_planInvalidText))
        alerts.notifyTransferExpired(second)
        expectProgress(context.getString(R.string.migration_notification_transferExpiredText))
        alerts.notifyMigrationComplete(second)
        val done = manager.activeNotifications.single().notification
        assertEquals(
            context.getString(R.string.migration_notification_completeTitle),
            done.extras.getString(Notification.EXTRA_TITLE)
        )
        assertFalse(done.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
        alerts.cancelWalletAlerts()
        assertTrue(manager.activeNotifications.isEmpty())
    }
}
