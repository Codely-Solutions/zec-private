package co.electriccoin.zcash.ui.common.repository

import cash.z.ecc.android.sdk.MigrationSchedule
import cash.z.ecc.android.sdk.NoteSplitProposal
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Transient, in-memory handoff of a not-yet-signed [MigrationSchedule] between the Confirm
 * Transfer Plan screen and the Keystone sign/scan screens — a Keystone account can't sign
 * in-process, so the schedule built in MigrationReviewVM has to survive the navigation to those
 * screens without round-tripping through nav args. Not persisted: if the process dies mid-flow,
 * the user re-enters from Confirm Transfer Plan and a fresh schedule is proposed.
 *
 * The schedule is stored together with the [accountKeyId] of the account that set it. [get]
 * returns `null` and clears the stored value when the caller's key id does not match the stored
 * one, preventing an account switch mid-flow from feeding one account's data into another
 * account's Keystone sign/scan path.
 */
interface PendingMigrationScheduleRepository {
    fun set(accountKeyId: String, schedule: MigrationSchedule, split: NoteSplitProposal? = null)

    fun reviewedSplit(accountKeyId: String, schedule: MigrationSchedule): NoteSplitProposal?

    /**
     * Reads the stored schedule. Clears the stored value **only** when the stored account key id
     * differs from [accountKeyId] — a matching read intentionally leaves the value in place.
     * Returns `null` in both the "nothing stored" and the "cleared due to mismatch" cases.
     *
     * The value is left in place on a match because the Keystone sign/scan flow re-reads the same
     * schedule across multiple rounds of a single multi-round signing session (see
     * `MigrationKeystoneScanVM.onScanned`, `MigrationKeystoneSignVM.buildBatch`, and
     * `MigrationScheduledVM.finalizeIfPendingKeystoneBatch`) — clearing on every matching read
     * would wipe it out after round 1 and bounce the user back to Confirm Transfer Plan mid-batch.
     * Callers are responsible for calling [clear] explicitly once the schedule is fully consumed
     * (see `MigrationKeystoneSignVM.onReject` and `MigrationScheduledVM`'s post-broadcast cleanup).
     *
     * **Do NOT call this inside a reactive context** (e.g. inside a `combine`, `map`, or `flow`
     * block): on an account-mismatch emission the clearing side-effect would permanently destroy
     * the schedule while the correct account emission is still pending. Use [peek] inside reactive
     * contexts instead.
     */
    fun get(accountKeyId: String): MigrationSchedule?

    /**
     * Non-mutating read: returns the stored schedule if the stored account key id matches
     * [accountKeyId], else `null`. **Never clears or mutates the stored value** — safe to call
     * inside reactive contexts such as `combine` or `map` where the same block may be re-evaluated
     * on multiple emissions.
     */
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

    override fun get(accountKeyId: String): MigrationSchedule? {
        val current = pending.value ?: return null
        return if (current.key == accountKeyId) {
            // Intentionally not cleared here — see the [get] KDoc: multi-round Keystone sign/scan
            // re-reads this value across several rounds before an explicit [clear] call.
            current.schedule
        } else {
            pending.compareAndSet(current, null)
            null
        }
    }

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
