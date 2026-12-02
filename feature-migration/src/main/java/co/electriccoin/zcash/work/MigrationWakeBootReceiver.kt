package co.electriccoin.zcash.work

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import co.electriccoin.zcash.migration.migrationLog

class MigrationWakeBootReceiver : BroadcastReceiver() {
    @Suppress("TooGenericExceptionCaught") // WorkManager remains available when the optional alarm cannot rearm.
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        try {
            restoreMigrationFallbackAfterBoot(context)
        } catch (e: Exception) {
            migrationLog("Could not restore migration fallback reminders (${e.javaClass.simpleName}).")
        }
    }
}
