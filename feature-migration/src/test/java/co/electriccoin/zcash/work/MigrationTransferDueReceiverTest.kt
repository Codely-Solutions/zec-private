package co.electriccoin.zcash.work

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import co.electriccoin.zcash.ui.common.provider.MigrationNotifier
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import kotlin.test.Test

class MigrationTransferDueReceiverTest {
    @get:Rule
    val storage = TemporaryFolder()

    @Test
    fun staleAlarmsStayQuietAfterResetAndTheMatchingLateAlarmStillNotifies() {
        val owner = "fixture-owner"
        val marker = storage.newFile("wallet-reset-progress")
        marker.writeText("ERASE_SDK")
        val now = System.currentTimeMillis()
        var scheduledAt = now - 300_000L
        var activeWake: String? = "old"
        val prefs = mockk<SharedPreferences> {
            every { getLong("next_wake_at_$owner", -1L) } answers { scheduledAt }
            every { getLong("last_run_at_$owner", -1L) } returns -1L
            every { getString("wake_id_$owner", null) } answers { activeWake }
        }
        val context = mockk<Context> {
            every { noBackupFilesDir } returns storage.root
            every { getSharedPreferences("migration_worker_heartbeat", Context.MODE_PRIVATE) } returns prefs
        }
        fun intent(wake: String?) = mockk<Intent> {
            every { getStringExtra(MigrationDueAlarmScheduler.EXTRA_ACCOUNT_KEY_ID) } returns owner
            every { getStringExtra(MigrationDueAlarmScheduler.EXTRA_WAKE_ID) } returns wake
        }
        val notifier = mockk<MigrationNotifier>(relaxed = true)
        startKoin { modules(module { single { notifier } }) }
        try {
            val receiver = MigrationTransferDueReceiver()
            receiver.onReceive(context, intent("old"))
            verify(exactly = 0) { notifier.notifyMigrationStepDue(any()) }
            java.nio.file.Files.delete(marker.toPath())
            activeWake = "new"
            scheduledAt = now + 300_000L

            receiver.onReceive(context, intent("old"))
            receiver.onReceive(context, intent(null))
            receiver.onReceive(context, intent("new"))
            verify(exactly = 0) { notifier.notifyMigrationStepDue(any()) }

            scheduledAt = now - 300_000L
            receiver.onReceive(context, intent("old"))
            verify(exactly = 0) { notifier.notifyMigrationStepDue(any()) }
            receiver.onReceive(context, intent("new"))
            verify(exactly = 1) { notifier.notifyMigrationStepDue(owner) }

            activeWake = null
            receiver.onReceive(context, intent(null))
            verify(exactly = 2) { notifier.notifyMigrationStepDue(owner) }
        } finally {
            stopKoin()
        }
    }
}
