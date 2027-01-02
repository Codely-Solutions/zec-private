package co.electriccoin.zcash.ui.common.provider

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import co.electriccoin.zcash.work.MigrationWorkerHeartbeat
import co.electriccoin.zcash.ui.MainActivity
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.ACCOUNT_ID_OFFSET_MASK
import co.electriccoin.zcash.ui.common.model.accountIdOffset
import co.electriccoin.zcash.ui.common.model.canRetireLegacyReminder
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.model.migrationReminderTag

/** Account tags distinguish concurrent migrations even when their numeric notification IDs collide. */
class MigrationNotifier(
    private val context: Context,
    private val accounts: AccountDataSource,
) {
    private enum class Delivery { PROGRESS, SPLIT, STEP_DUE }

    // Step reminders use their own request code and open normal recovery on warm launches.
    private fun activityIntent(account: String, stepDue: Boolean): PendingIntent {
        val requestBase = if (stepDue) REQUEST_CODE_TRANSFER_READY_BASE else REQUEST_CODE_MIGRATION_BASE
        val intent = Intent(context, MainActivity::class.java).apply {
            action = migrationReminderTag(account)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(if (stepDue) EXTRA_RUN_STEP else EXTRA_OPEN_MIGRATION, true)
            putExtra(EXTRA_ACCOUNT_KEY_ID, account)
        }
        return PendingIntent.getActivity(
            context,
            requestBase + accountIdOffset(account),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun post(
        account: String,
        text: String,
        @androidx.annotation.StringRes title: Int = R.string.migration_notification_title,
        delivery: Delivery = Delivery.PROGRESS,
    ) {
        val stepDue = delivery == Delivery.STEP_DUE
        val id = if (stepDue) stepDueNotificationId(account) else progressNotificationId(account)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_alert_circle)
            .setContentTitle(context.getString(title))
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(activityIntent(account, stepDue))
            .setAutoCancel(true)
            // Split broadcasts can arrive a second apart. Update their count quietly after the first alert.
            .setOnlyAlertOnce(delivery == Delivery.SPLIT)
            .build()
        val manager = NotificationManagerCompat.from(context)
        retireLegacy(manager, account, id)
        manager.notify(migrationReminderTag(account), id, notification)
    }

    private fun retire(account: String, id: Int) {
        val manager = NotificationManagerCompat.from(context)
        retireLegacy(manager, account, id)
        manager.cancel(migrationReminderTag(account), id)
    }

    private fun retireLegacy(manager: NotificationManagerCompat, account: String, id: Int) {
        // A pre-upgrade progress alert can outlive its worker heartbeat.
        val known = accounts.membership.value?.ids?.map { it.toStorageKeyId() } ?: return
        val active = MigrationWorkerHeartbeat.accountKeyIds(context)
        if (canRetireLegacyReminder(account, known, active)) manager.cancel(id)
    }

    private fun stepDueNotificationId(accountKeyId: String): Int =
        NOTIFICATION_ID_STEP_DUE_BASE + accountIdOffset(accountKeyId)

    private fun progressNotificationId(accountKeyId: String): Int =
        NOTIFICATION_ID_PROGRESS_BASE + accountIdOffset(accountKeyId)

    // Android preserves channel importance by ID. Keep the high-importance ID across upgrades.
    fun createChannel() {
        val channel =
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.migration_notification_channelName),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.migration_notification_channelDescription)
            }
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(channel)
        manager.deleteNotificationChannel(LEGACY_DEFAULT_IMPORTANCE_CHANNEL_ID)
    }

    fun notifyNoteSplitProgress(accountKeyId: String, completedSplits: Int, totalSplits: Int) {
        val text = if (totalSplits > 0) {
            context.getString(R.string.migration_notification_noteSplitProgress, completedSplits, totalSplits)
        } else {
            context.getString(R.string.migration_notification_noteSplitPreparing)
        }
        post(accountKeyId, text, delivery = Delivery.SPLIT)
    }

    fun notifyTransferSent(accountKeyId: String, completed: Int, total: Int) =
        post(accountKeyId, context.getString(R.string.migration_notification_transferSent, completed, total))

    fun notifyRescheduleRequired(accountKeyId: String, transferIndex: Int, total: Int) {
        val text = if (total > 0 && transferIndex > 0) {
            context.getString(R.string.migration_notification_rescheduleWithCounts, transferIndex, total)
        } else {
            context.getString(R.string.migration_notification_rescheduleGeneric)
        }
        post(accountKeyId, text)
    }

    fun notifyManualConfirmationRequired(accountKeyId: String, transferIndex: Int, total: Int) {
        val text = if (total > 0 && transferIndex > 0) {
            context.getString(R.string.migration_notification_manualConfirmationWithCounts, transferIndex, total)
        } else {
            context.getString(R.string.migration_notification_manualConfirmationGeneric)
        }
        post(accountKeyId, text, R.string.migration_notification_actionRequiredTitle)
    }

    fun notifyMigrationTorFailure(accountKeyId: String) =
        post(
            accountKeyId,
            context.getString(R.string.migration_notification_torFailureText),
            R.string.migration_notification_torFailureTitle,
        )

    fun notifyMigrationStepDue(accountKeyId: String) =
        post(
            accountKeyId,
            context.getString(R.string.migration_notification_stepDueText),
            delivery = Delivery.STEP_DUE,
        )

    fun cancelStepDue(accountKeyId: String) = retire(accountKeyId, stepDueNotificationId(accountKeyId))

    fun notifyMigrationPlanInvalid(accountKeyId: String) =
        post(accountKeyId, context.getString(R.string.migration_notification_planInvalidText))

    fun notifyTransferExpired(accountKeyId: String) =
        post(accountKeyId, context.getString(R.string.migration_notification_transferExpiredText))

    /** Only after all wallet workers and foreground migration operations have drained. */
    internal fun cancelWalletAlerts() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.activeNotifications.filter {
            isMigrationAlert(it.notification.channelId, it.id)
        }.forEach { manager.cancel(it.tag, it.id) }
    }

    /** Progress and step reminders are dismissed independently. */
    fun cancel(accountKeyId: String) = retire(accountKeyId, progressNotificationId(accountKeyId))

    fun notifyMigrationComplete(accountKeyId: String) =
        post(
            accountKeyId,
            context.getString(R.string.migration_notification_completeText),
            R.string.migration_notification_completeTitle,
        )

    companion object {
        const val CHANNEL_ID = "migration_channel_high"

        internal fun isMigrationAlert(channel: String?, id: Int): Boolean =
            channel in setOf(CHANNEL_ID, LEGACY_DEFAULT_IMPORTANCE_CHANNEL_ID) &&
                (id - NOTIFICATION_ID_PROGRESS_BASE in ACCOUNT_OFFSETS ||
                    id - NOTIFICATION_ID_STEP_DUE_BASE in ACCOUNT_OFFSETS)

        private val ACCOUNT_OFFSETS = 0..ACCOUNT_ID_OFFSET_MASK

        // The original channel, registered at IMPORTANCE_DEFAULT (no heads-up on API 26+) —
        // superseded by CHANNEL_ID; createChannel() deletes it on every app start so it doesn't
        // linger as a dead entry in Settings > App notifications on upgrading installs.
        private const val LEGACY_DEFAULT_IMPORTANCE_CHANNEL_ID = "migration_channel"

        const val EXTRA_OPEN_MIGRATION = "co.electriccoin.zcash.migration.open_progress"
        const val EXTRA_RUN_STEP = "co.electriccoin.zcash.migration.run_step"

        /**
         * The storage-key id ([co.electriccoin.zcash.ui.common.model.toStorageKeyId]) of the
         * account this notification belongs to. `handleIntent` selects that account before
         * navigating, so tapping a Keystone account's migration notification while the Zodl
         * account is selected lands on the RIGHT account's migration screens.
         */
        const val EXTRA_ACCOUNT_KEY_ID = "co.electriccoin.zcash.migration.account_key_id"

        // Notification-id namespace (NotificationManager ids). Independent of the PendingIntent
        // request-code namespace below — sharing the same numeric base value across the two namespaces
        // does not collide. Per-account via `+ accountIdOffset(...)` (range 0..0xFFFF).
        private const val NOTIFICATION_ID_PROGRESS_BASE = 0x10_0000
        private const val NOTIFICATION_ID_STEP_DUE_BASE = 0x40_0000

        // PendingIntent request-code namespace. The two bases are spaced 0x10_0000 apart — far more than
        // accountIdOffset's 0..0xFFFF range — so per-account request-code ranges can never overlap.
        private const val REQUEST_CODE_MIGRATION_BASE = 0x10_0000
        private const val REQUEST_CODE_TRANSFER_READY_BASE = 0x20_0000
    }
}
