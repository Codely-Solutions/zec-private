package co.electriccoin.zcash.work

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import co.electriccoin.zcash.ui.screen.deletewallet.ResetProgressStore
import co.electriccoin.zcash.ui.screen.deletewallet.ResetStage
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MigrationWakeBootReceiverTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val now = 1_000_000L
    private val request = UUID(0L, 1L)

    @Test
    fun bootReceiverKeepsRegistrationOnlyWhileAnExpectedWakeIsOutstanding() {
        val component = ComponentName(context, MigrationWakeBootReceiver::class.java)
        val manager = context.packageManager
        val receiver = MigrationWakeBootReceiver()
        val alarms = MigrationDueAlarmScheduler(context)
        try {
            MigrationWorkerHeartbeat.stampScheduled(context, "owner", request, 0, System.currentTimeMillis())
            alarms.updateBootRegistration(enabled = true)
            assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, manager.getComponentEnabledSetting(component))

            MigrationWorkerHeartbeat.stampRun(context, "owner", request, 0)
            receiver.onReceive(context, Intent("example.migration.UNRELATED"))
            assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, manager.getComponentEnabledSetting(component))

            receiver.onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
            assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, manager.getComponentEnabledSetting(component))
        } finally {
            alarms.cancel("owner")
            MigrationWorkerHeartbeat.clear(context, "owner")
            alarms.updateBootRegistration(enabled = false)
        }
    }

    @Test
    fun bootRestoresOnlyOutstandingOwnersAtTheOriginalLateDeadline() {
        val alarms = mockk<MigrationDueAlarmScheduler>(relaxUnitFun = true)
        MigrationWorkerHeartbeat.stampScheduled(context, "future", request, 0, now + 60_000L)
        MigrationWorkerHeartbeat.stampScheduled(context, "overdue", request, 1, now - 180_000L)
        MigrationWorkerHeartbeat.stampRun(context, "overdue", request, 0)
        MigrationWorkerHeartbeat.stampScheduled(context, "covered", request, 1, now)
        MigrationWorkerHeartbeat.stampRun(context, "covered", request, 2)
        MigrationWorkerHeartbeat.stampScheduled(context, "another-request", request, 0, now)
        MigrationWorkerHeartbeat.stampRun(context, "another-request", UUID(0L, 2L), 4)
        MigrationWorkerHeartbeat.stampScheduled(context, "retired", request, 0, now)
        MigrationAccountRetirement.begin("retired")
        MigrationAccountRetirement.markRemoved("retired")
        try {
            restoreMigrationFallbackAfterBoot(context, alarms) { now }

            verify(exactly = 1) { alarms.schedule("future", 3.minutes) }
            verify(exactly = 1) { alarms.schedule("overdue", Duration.ZERO) }
            verify(exactly = 1) { alarms.schedule("another-request", 2.minutes) }
            verify(exactly = 0) { alarms.schedule("covered", any()) }
            verify(exactly = 0) { alarms.schedule("retired", any()) }
            verify(exactly = 1) { alarms.updateBootRegistration(true) }
        } finally {
            MigrationAccountRetirement.restore("retired")
        }
    }

    @Test
    fun bootReadsLegacyStampsAndLeavesADurableResetAlone() = runTest {
        val alarms = mockk<MigrationDueAlarmScheduler>(relaxUnitFun = true)
        context.getSharedPreferences("migration_worker_heartbeat", Context.MODE_PRIVATE).edit()
            .putLong("next_wake_at_legacy", now)
            .putLong("last_run_at_legacy", now - 30_001L)
            .apply()
        val reset = ResetProgressStore(context, mockk(relaxed = true))
        reset.store(ResetStage.ERASE_SDK)
        try {
            restoreMigrationFallbackAfterBoot(context, alarms) { now }
            verify(exactly = 0) { alarms.schedule(any(), any()) }
            verify(exactly = 0) { alarms.updateBootRegistration(any()) }
        } finally {
            reset.store(null)
        }

        restoreMigrationFallbackAfterBoot(context, alarms) { now }
        verify(exactly = 1) { alarms.schedule("legacy", 2.minutes) }
        MigrationWorkerHeartbeat.clear(context, "legacy")
        restoreMigrationFallbackAfterBoot(context, alarms) { now }
        verify(exactly = 1) { alarms.updateBootRegistration(false) }
    }
}
