package co.electriccoin.zcash.ui.common.repository

import cash.z.ecc.android.sdk.MigrationSchedule
import cash.z.ecc.android.sdk.NoteSplitProposal
import kotlinx.coroutines.flow.MutableStateFlow

/** Keeps the approved plan in memory through each Keystone signing round. */
interface PendingMigrationScheduleRepository {
    fun set(accountKeyId: String, schedule: MigrationSchedule, split: NoteSplitProposal? = null)

    fun reviewedSplit(accountKeyId: String, schedule: MigrationSchedule): NoteSplitProposal?

    /** Only the owning account sees the plan. Reading never retires a signing round. */
    fun peek(accountKeyId: String): MigrationSchedule?

    fun clearIfCurrent(accountKeyId: String, schedule: MigrationSchedule): Boolean

    fun clear()
}

// Called under the wallet write lock. Only retries of the same approved plan can reuse signatures.
internal fun PendingMigrationScheduleRepository.approveKeystonePlan(
    key: String,
    schedule: MigrationSchedule,
    split: NoteSplitProposal?,
    rounds: PendingKeystoneMigrationPcztsRepository,
) {
    if (peek(key) !== schedule || reviewedSplit(key, schedule) !== split) rounds.clear()
    set(key, schedule, split)
}

class PendingMigrationScheduleRepositoryImpl : PendingMigrationScheduleRepository {
    private class Pending(val key: String, val schedule: MigrationSchedule, val split: NoteSplitProposal?)

    private val pending = MutableStateFlow<Pending?>(null)

    override fun set(accountKeyId: String, schedule: MigrationSchedule, split: NoteSplitProposal?) {
        pending.value = Pending(accountKeyId, schedule, split)
    }

    override fun reviewedSplit(accountKeyId: String, schedule: MigrationSchedule): NoteSplitProposal? =
        pending.value?.takeIf { it.key == accountKeyId && it.schedule === schedule }?.split

    override fun peek(accountKeyId: String): MigrationSchedule? {
        val current = pending.value ?: return null
        return if (current.key == accountKeyId) current.schedule else null
    }

    override fun clearIfCurrent(accountKeyId: String, schedule: MigrationSchedule): Boolean {
        val current = pending.value ?: return false
        return current.key == accountKeyId && current.schedule === schedule && pending.compareAndSet(current, null)
    }

    override fun clear() {
        pending.value = null
    }
}
