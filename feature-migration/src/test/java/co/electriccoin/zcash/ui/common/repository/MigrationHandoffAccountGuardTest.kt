package co.electriccoin.zcash.ui.common.repository

import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertNull
import kotlin.test.assertSame

class MigrationHandoffAccountGuardTest {
    @Test
    fun onlyTheOwnerCanReadThePlanAcrossRounds() {
        val repo = PendingMigrationScheduleRepositoryImpl()
        val schedule = mockk<cash.z.ecc.android.sdk.MigrationSchedule>()
        repo.set("accountA", schedule)
        assertSame(schedule, repo.peek("accountA"))
        assertNull(repo.peek("accountB"))
        assertSame(schedule, repo.peek("accountA"))
    }

    @Test
    fun splitIsBoundToTheReviewedScheduleAndAccount() {
        val repo = PendingMigrationScheduleRepositoryImpl()
        val plan = mockk<cash.z.ecc.android.sdk.MigrationSchedule>()
        val replacement = mockk<cash.z.ecc.android.sdk.MigrationSchedule>()
        val split = mockk<cash.z.ecc.android.sdk.NoteSplitProposal>()
        repo.set("accountA", plan, split)
        assertNull(repo.reviewedSplit("accountB", plan))
        assertNull(repo.reviewedSplit("accountA", replacement))
        assertSame(split, repo.reviewedSplit("accountA", plan))
        repo.set("accountA", replacement)
        assertNull(repo.reviewedSplit("accountA", plan))
        assertNull(repo.reviewedSplit("accountA", replacement))
    }

    @Test
    fun completedKeystoneRoundSurvivesRetryButNotReplanningTheSameAccount() {
        val plans = PendingMigrationScheduleRepositoryImpl()
        val rounds = PendingKeystoneMigrationPcztsRepositoryImpl()
        val plan = mockk<cash.z.ecc.android.sdk.MigrationSchedule>()
        val replacement = mockk<cash.z.ecc.android.sdk.MigrationSchedule>()
        val signed = PendingKeystoneMigrationPczts(
            requestId = byteArrayOf(1),
            splitUnsignedPczt = null,
            transferUnsignedPczts = listOf(1L to byteArrayOf(2)),
            roundIndex = 1,
            accumulatedTransferSigned = listOf(1L to byteArrayOf(3)),
        )
        plans.approveKeystonePlan("A", plan, null, rounds)
        rounds.set("A", signed)
        plans.approveKeystonePlan("A", plan, null, rounds)
        assertSame(signed, rounds.get("A"))
        plans.approveKeystonePlan("A", replacement, null, rounds)
        assertNull(rounds.get("A"))
        assertSame(replacement, plans.peek("A"))
    }

    @Test
    fun equivalentReplacementRetiresThePreviousScanAndCleanupAuthority() {
        val rounds = PendingKeystoneMigrationPcztsRepositoryImpl()
        val first = PendingKeystoneMigrationPczts(byteArrayOf(1), null, emptyList())
        val replacement = first.copy()
        rounds.set("A", first)
        rounds.set("A", replacement)
        kotlin.test.assertFalse(rounds.clearIfCurrent("A", first))
        assertSame(replacement, rounds.get("A"))
    }

    @Test
    fun restartScheduleConsumeReturnsNullForDifferentAccount() {
        val repo = RestartMigrationScheduleRepositoryImpl(WalletWriteAccess())
        val schedule = mockk<cash.z.ecc.android.sdk.MigrationSchedule>()
        val id = repo.set("accountA", schedule)
        assertNull(repo.consume("accountB", id))
        assertNull(repo.consume("accountA", id))
    }

    @Test
    fun oldReviewCannotTakeAReplacementForTheSameAccount() {
        val repo = RestartMigrationScheduleRepositoryImpl(WalletWriteAccess())
        val first = repo.set("A", mockk())
        val schedule = mockk<cash.z.ecc.android.sdk.MigrationSchedule>()
        val second = repo.set("A", schedule)
        assertNull(repo.consume("A", first))
        repo.clear("B")
        assertSame(schedule, repo.consume("A", second))
        assertNull(repo.consume("A", second))
        val cancelled = repo.set("A", schedule)
        repo.clear("A")
        assertNull(repo.consume("A", cancelled))
    }

    @Test
    fun restoredAccountCannotConsumeARestartScheduleFromThePriorWalletGeneration() = runTest {
        val writes = WalletWriteAccess()
        val repo = RestartMigrationScheduleRepositoryImpl(writes)
        val schedule = mockk<cash.z.ecc.android.sdk.MigrationSchedule>()
        val old = repo.set("accountA", schedule)
        writes.beginReset()
        writes.finishReset()
        writes.replaceWallet { }

        assertNull(repo.consume("accountA", old))
        val fresh = repo.set("accountA", schedule)
        assertSame(schedule, repo.consume("accountA", fresh))
    }

    @Test
    fun keystonePcztsReturnsNullForDifferentAccount() {
        val repo = PendingKeystoneMigrationPcztsRepositoryImpl()
        val pczts =
            PendingKeystoneMigrationPczts(
                requestId = byteArrayOf(1),
                splitUnsignedPczt = null,
                transferUnsignedPczts = emptyList(),
            )
        repo.set("accountA", pczts)
        assertNull(repo.get("accountB"))
        assertSame(pczts, repo.get("accountA"))
    }
}
