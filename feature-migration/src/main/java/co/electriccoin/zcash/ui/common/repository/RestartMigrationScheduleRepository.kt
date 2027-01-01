package co.electriccoin.zcash.ui.common.repository

import cash.z.ecc.android.sdk.MigrationSchedule
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import java.util.UUID

/** Only the recovery route that requested a replacement can review its one-use SDK proposal. */
interface RestartMigrationScheduleRepository {
    fun set(accountKeyId: String, schedule: MigrationSchedule): String

    fun consume(accountKeyId: String, restartId: String): MigrationSchedule?

    fun clear(accountKeyId: String)
}

class RestartMigrationScheduleRepositoryImpl(
    private val writes: WalletWriteAccess,
) : RestartMigrationScheduleRepository {
    private class Pending(val account: String, val generation: Long, val schedule: MigrationSchedule) {
        val id = UUID.randomUUID().toString()
    }

    private val pending = MutableStateFlow<Pending?>(null)

    override fun set(accountKeyId: String, schedule: MigrationSchedule): String {
        val next = Pending(accountKeyId, writes.token(), schedule)
        check(writes.permits(next.generation))
        pending.value = next
        return next.id
    }

    override fun consume(accountKeyId: String, restartId: String): MigrationSchedule? {
        val current = pending.getAndUpdate { it?.takeUnless { plan -> plan.id == restartId } } ?: return null
        return current.schedule.takeIf {
            current.id == restartId && current.account == accountKeyId && writes.permits(current.generation)
        }
    }

    override fun clear(accountKeyId: String) {
        pending.update { it?.takeUnless { plan -> plan.account == accountKeyId } }
    }
}
