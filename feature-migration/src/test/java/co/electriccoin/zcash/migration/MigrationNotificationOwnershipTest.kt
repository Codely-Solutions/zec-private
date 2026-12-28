package co.electriccoin.zcash.migration

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import cash.z.ecc.android.sdk.model.Account
import cash.z.ecc.android.sdk.model.AccountUuid
import co.electriccoin.zcash.ui.MainActivity
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.provider.MigrationNotifier
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.usecase.CheckMigrationRecoveryUseCase
import co.electriccoin.zcash.ui.screen.deletewallet.ResetProgressStore
import co.electriccoin.zcash.ui.screen.migration.progress.MigrationAccountProgressArgs
import co.electriccoin.zcash.work.MigrationDriveOnce
import co.electriccoin.zcash.work.MigrationLiveDriver
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class MigrationNotificationOwnershipTest {
    private val owner = Account.new(AccountUuid.new(ByteArray(16) { 1 }))
    private val other = Account.new(AccountUuid.new(ByteArray(16) { 2 }))
    private val account = walletAccount(owner, selected = false)
    private val accounts = MutableStateFlow<List<WalletAccount>?>(listOf(walletAccount(other, true), account))
    private val resetPending = MutableStateFlow(false)
    private val walletAccess = WalletWriteAccess()
    private val recovery = mockk<CheckMigrationRecoveryUseCase>()
    private val source = mockk<AccountDataSource> {
        every { allAccounts } returns accounts
        every { membership } answers {
            MutableStateFlow(accounts.value?.let { rows ->
                co.electriccoin.zcash.ui.common.model.AccountMembership(
                    rows.map { it.sdkAccount.accountUuid }, false, false
                )
            })
        }
        every { selectionChecks } returns kotlinx.coroutines.flow.flowOf(Unit)
        every { selectionRevision } returns 2L
        coEvery { confirmSelection(any()) } returns mockk { every { canOperate() } returns true }
        coEvery { selectAccountIfAllowed(account, any(), any()) } answers {
            if (!thirdArg<() -> Boolean>()()) return@answers null
            accounts.value = listOf(walletAccount(other, false), walletAccount(owner, true))
            2L
        }
    }
    private val liveDriver = mockk<MigrationLiveDriver>(relaxed = true)
    private val drive = mockk<MigrationDriveOnce>()
    private val notifier = mockk<MigrationNotifier>(relaxed = true)
    private val hooks = MigrationAppHooksImpl(
        checkMigrationRecovery = recovery,
        accountDataSource = source,
        migrationNotifier = notifier,
        context = mockk<Context> { every { packageName } returns APP_PACKAGE },
        migrationLiveDriver = liveDriver,
        migrationDriveOnce = drive,
        resetProgress = mockk<ResetProgressStore> { every { isPending } returns resetPending },
        walletWriteAccess = walletAccess,
        pendingSchedule = mockk(relaxed = true),
        pendingSignatures = mockk(relaxed = true),
    )

    @Test
    fun failedRemovalPreservesTheMigrationAndBusyDriveRefusesDeletion() = runTest {
        val key = owner.accountUuid.toStorageKeyId()
        var attempts = 0
        coEvery { drive.withExclusiveAccess<Boolean>(any()) } returns null
        assertFailsWith<IllegalStateException> { hooks.removeAccount(key) { attempts++ } }
        assertEquals(0, attempts)
        coEvery { drive.withExclusiveAccess<Boolean>(any()) } coAnswers {
            firstArg<suspend () -> Boolean>().invoke()
        }
        assertFailsWith<IllegalArgumentException> {
            hooks.removeAccount(key) {
                attempts++
                throw IllegalArgumentException("not deleted")
            }
        }
        assertEquals(1, attempts)
        verify(exactly = 0) { liveDriver.stop(any()) }
        verify(exactly = 0) { notifier.cancel(any()) }
        verify(exactly = 0) { notifier.cancelStepDue(any()) }
    }

    @Test
    fun resetDrainsAdmittedDeletionAndCleanupEvenIfTheScreenCloses() = runTest {
        val generation = walletAccess.token()
        val entered = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val caller = launch {
            walletAccess.commitAccountRemoval(generation, {
                entered.complete(Unit)
                finish.await()
                events.add("deleted")
            }) { events.add("retired") }
        }
        entered.await()
        caller.cancel()
        val reset = launch {
            walletAccess.beginReset()
            events.add("reset")
        }
        testScheduler.runCurrent()
        assertTrue(events.isEmpty())
        finish.complete(Unit)
        reset.join()
        assertEquals(listOf("deleted", "retired", "reset"), events)
        assertFailsWith<IllegalStateException> {
            walletAccess.commitAccountRemoval(generation, { events.add("stale") }) { events.add("unexpected") }
        }
        assertEquals(3, events.size)
    }

    @Test
    fun anIntentCannotResetAndStartAnAutomaticPlan() = runTest {
        val intent = notice(owner.accountUuid.toStorageKeyId())
        every { intent.getBooleanExtra(MigrationNotifier.EXTRA_OPEN_MIGRATION, false) } returns false
        every { intent.getBooleanExtra("co.electriccoin.zcash.debug.E2E_START_MIGRATION", false) } returns true

        assertFalse(hooks.handleIntent(intent, this, isRedelivery = false))
        verify(exactly = 0) { intent.getBooleanExtra("co.electriccoin.zcash.debug.E2E_START_MIGRATION", false) }
    }

    @Test
    fun recreatedLaunchCannotReopenAnOldAccountOrKickItsWorker() = runTest {
        val stale = notice(owner.accountUuid.toStorageKeyId())
        assertFalse(hooks.handleIntent(stale, this, isRedelivery = true))
        every { stale.getBooleanExtra(MigrationNotifier.EXTRA_RUN_STEP, false) } returns true
        assertFalse(hooks.handleIntent(stale, this, isRedelivery = true))
        verify(exactly = 0) { stale.getStringExtra(MigrationNotifier.EXTRA_ACCOUNT_KEY_ID) }
        hooks.presentNotification({ true }) { _, _ -> error("Replayed a migration notice") }
        coVerify(exactly = 0) { source.selectAccountIfAllowed(any(), any(), any()) }
    }

    @Test
    fun stepReminderRequestsNormalRecoveryAndWaitsForAuthenticatedProgress() = runTest {
        val key = owner.accountUuid.toStorageKeyId()
        val tap = notice(key)
        every { tap.getBooleanExtra(MigrationNotifier.EXTRA_RUN_STEP, false) } returns true
        every { tap.getBooleanExtra(MigrationNotifier.EXTRA_OPEN_MIGRATION, false) } returns false
        coEvery { recovery.repairScheduledWork() } returns Unit

        assertTrue(hooks.handleIntent(tap, this, isRedelivery = false))
        testScheduler.advanceUntilIdle()
        coVerify(exactly = 1) { recovery.repairScheduledWork() }
        coVerify(exactly = 0) { source.getAllAccounts() }
        hooks.presentNotification({ false }) { _, _ -> error("Locked") }
        coVerify(exactly = 0) { source.selectAccountIfAllowed(any(), any(), any()) }
        hooks.presentNotification({ true }) { _, _ -> error("Selection first") }
        val opened = mutableListOf<NavigationCommand.ReplaceAll>()
        hooks.presentNotification({ true }) { command, allowed -> allowed() && opened.add(command) }
        assertEquals(listOf(NavigationCommand.ReplaceAll(listOf(MigrationAccountProgressArgs(key)))), opened)
    }

    @Test
    fun notificationWaitsForWalletAccessAndConfirmedAccountSelection() = runTest {
        val fresh = notice(owner.accountUuid.toStorageKeyId())
        assertTrue(hooks.handleIntent(fresh, this, isRedelivery = false))
        var visible = false
        val opened = mutableListOf<NavigationCommand.ReplaceAll>()
        val navigate: suspend (NavigationCommand.ReplaceAll, () -> Boolean) -> Boolean = { command, allowed ->
            if (allowed()) opened.add(command) else false
        }
        hooks.presentNotification({ visible }, navigate)
        coVerify(exactly = 0) { source.selectAccountIfAllowed(account, any(), any()) }
        assertTrue(opened.isEmpty())

        visible = true
        val full = accounts.value
        val registered = source.membership
        every { source.membership } returns registered
        accounts.value = full?.take(1)
        hooks.presentNotification({ visible }, navigate)
        coVerify(exactly = 0) { source.selectAccountIfAllowed(account, any(), any()) }
        accounts.value = full
        hooks.presentNotification({ visible }, navigate)
        coVerify(exactly = 1) { source.selectAccountIfAllowed(account, any(), any()) }
        assertTrue(opened.isEmpty())

        hooks.presentNotification({ visible }) { _, allowed ->
            visible = false
            assertFalse(allowed())
            false
        }
        visible = true
        hooks.presentNotification({ visible }, navigate)
        hooks.presentNotification({ visible }, navigate)
        val expected = MigrationAccountProgressArgs(owner.accountUuid.toStorageKeyId())
        assertEquals(listOf(NavigationCommand.ReplaceAll(listOf(expected))), opened)
    }

    @Test
    fun aNewNotificationRevokesAnOlderSelectionWaitingForStorage() = runTest {
        val writing = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        var staleWrite = false
        coEvery { source.selectAccountIfAllowed(account, any(), any()) } coAnswers {
            writing.complete(Unit)
            resume.await()
            staleWrite = thirdArg<() -> Boolean>()()
            null
        }
        val first = notice(owner.accountUuid.toStorageKeyId())
        val latest = notice(other.accountUuid.toStorageKeyId())
        assertTrue(hooks.handleIntent(first, this, isRedelivery = false))
        val delivery = launch { hooks.presentNotification({ true }) { _, _ -> error("Premature navigation") } }
        writing.await()
        assertTrue(hooks.handleIntent(latest, this, isRedelivery = false))
        resume.complete(Unit)
        delivery.join()
        assertFalse(staleWrite)
        val opened = mutableListOf<NavigationCommand.ReplaceAll>()
        hooks.presentNotification({ true }) { command, allowed -> allowed() && opened.add(command) }
        val expected = MigrationAccountProgressArgs(other.accountUuid.toStorageKeyId())
        assertEquals(listOf(NavigationCommand.ReplaceAll(listOf(expected))), opened)
    }

    @Test
    fun pauseAfterAdmissionKeepsOnlyTheNotificationsOwnSelection() = runTest {
        for (manualChoice in listOf(false, true)) {
            accounts.value = listOf(walletAccount(other, true), account)
            val admitted = CompletableDeferred<Unit>()
            val receipt = CompletableDeferred<Long>()
            every { source.selectionRevision } returns 2L
            coEvery { source.selectAccountIfAllowed(account, any(), any()) } coAnswers {
                check(thirdArg<() -> Boolean>()())
                admitted.complete(Unit)
                receipt.await()
            }
            val tap = notice(owner.accountUuid.toStorageKeyId())
            assertTrue(hooks.handleIntent(tap, this, isRedelivery = false))
            val delivery = launch { hooks.presentNotification({ true }) { _, _ -> error("Premature delivery") } }
            admitted.await()
            delivery.cancel()
            every { source.selectionRevision } returns 4L
            accounts.value = listOf(walletAccount(owner, true), walletAccount(other, false))
            receipt.complete(4L)
            delivery.join()
            if (manualChoice) {
                every { source.selectionRevision } returns 6L
                accounts.value = listOf(walletAccount(other, true), account)
            }
            val opened = mutableListOf<NavigationCommand.ReplaceAll>()
            hooks.presentNotification({ true }) { command, allowed -> allowed() && opened.add(command) }
            assertEquals(if (manualChoice) 0 else 1, opened.size)
        }
        coVerify(exactly = 2) { source.selectAccountIfAllowed(any(), any(), any()) }
    }

    @Test
    fun manualSelectionWhileConfirmationWaitsRevokesTheNotification() = runTest {
        val checking = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        coEvery { source.confirmSelection(any()) } coAnswers {
            checking.complete(Unit)
            resume.await()
            null
        }
        val tap = notice(other.accountUuid.toStorageKeyId())
        assertTrue(hooks.handleIntent(tap, this, isRedelivery = false))
        val delivery = launch { hooks.presentNotification({ true }) { _, _ -> error("Selection changed") } }
        checking.await()
        every { source.selectionRevision } returns 4L
        accounts.value = listOf(walletAccount(other, false), walletAccount(owner, true))
        resume.complete(Unit)
        delivery.join()
        hooks.presentNotification({ true }) { _, _ -> error("Overrode manual choice") }
        coVerify(exactly = 0) { source.selectAccountIfAllowed(any(), any(), any()) }
    }

    @Test
    fun aNewTapWaitsForStoredSelectionEvenWhenTheOldRowsLookSelected() = runTest {
        val first = notice(owner.accountUuid.toStorageKeyId())
        val latest = notice(other.accountUuid.toStorageKeyId())
        val stale = accounts.value.orEmpty().first()
        coEvery { source.selectAccountIfAllowed(account, any(), any()) } returns 2L
        coEvery { source.confirmSelection(stale) } returns null
        assertTrue(hooks.handleIntent(first, this, isRedelivery = false))
        repeat(2) { hooks.presentNotification({ true }) { _, _ -> error("Rows are stale") } }
        coVerify(exactly = 1) { source.selectAccountIfAllowed(account, any(), any()) }

        every { source.selectionRevision } returns 3L
        assertTrue(hooks.handleIntent(latest, this, isRedelivery = false))
        every { source.selectionRevision } returns 4L
        hooks.presentNotification({ true }) { _, _ -> error("The old selection is no longer committed") }
        val unselected = walletAccount(other, false)
        accounts.value = listOf(walletAccount(owner, true), unselected)
        coEvery { source.selectAccountIfAllowed(unselected, any(), any()) } returns 4L
        hooks.presentNotification({ true }) { _, _ -> error("Wait for the second write") }
        coVerify(exactly = 1) { source.selectAccountIfAllowed(unselected, any(), any()) }
        accounts.value = listOf(walletAccount(other, true), account)
        val opened = mutableListOf<NavigationCommand.ReplaceAll>()
        hooks.presentNotification({ true }) { command, allowed -> allowed() && opened.add(command) }
        val expected = MigrationAccountProgressArgs(other.accountUuid.toStorageKeyId())
        assertEquals(listOf(NavigationCommand.ReplaceAll(listOf(expected))), opened)
    }

    @Test
    fun resetAndRemovedAccountsRetireQueuedNotices() = runTest {
        assertFalse(hooks.handleIntent(notice("invalid"), this, isRedelivery = false))
        val fresh = notice(owner.accountUuid.toStorageKeyId())
        assertTrue(hooks.handleIntent(fresh, this, isRedelivery = false))
        walletAccess.beginReset()
        hooks.presentNotification({ true }) { _, _ -> error("Retired notification opened") }
        coVerify(exactly = 0) { source.selectAccountIfAllowed(account, any(), any()) }
        val missing = notice(other.accountUuid.toStorageKeyId())
        assertTrue(hooks.handleIntent(missing, this, isRedelivery = false))
        accounts.value = listOf(account)
        hooks.presentNotification({ true }) { _, _ -> error("Missing account's notification opened") }
    }

    @Test
    fun resetCancelsAnAlreadyStartedScheduledRepairAndPreventsAnother() = runTest {
        val entered = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        coEvery { recovery.repairScheduledWork() } coAnswers {
            entered.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                cancelled.complete(Unit)
            }
        }
        val repair = launch { hooks.repairScheduledWork() }
        entered.await()
        resetPending.value = true
        repair.join()
        assertTrue(cancelled.isCompleted)
        hooks.repairScheduledWork()
        coVerify(exactly = 1) { recovery.repairScheduledWork() }
        coVerify(exactly = 0) { recovery(any(), any()) }
    }

    @Test
    fun automaticRecoveryRechecksHomeAndAccountAtProgressHandoff() = runTest {
        val ownerKey = owner.accountUuid.toStorageKeyId()
        accounts.value = listOf(walletAccount(owner, true))
        val opened = mutableListOf<NavigationCommand.ReplaceAll>()
        coEvery { recovery(any(), any()) } coAnswers {
            if (firstArg<() -> Boolean>()()) secondArg<suspend (String) -> Boolean>()(ownerKey)
        }
        var onOriginalHome = true

        hooks.checkRecovery({ onOriginalHome }) { _, canOpen ->
            accounts.value = listOf(walletAccount(other, true))
            assertFalse(canOpen())
            false
        }
        accounts.value = listOf(walletAccount(owner, true))
        hooks.checkRecovery({ onOriginalHome }) { _, canOpen ->
            onOriginalHome = false
            assertFalse(canOpen())
            false
        }
        onOriginalHome = true
        hooks.checkRecovery({ onOriginalHome }) { command, canOpen -> canOpen() && opened.add(command) }
        val expected = MigrationAccountProgressArgs(ownerKey)
        assertEquals(listOf(NavigationCommand.ReplaceAll(listOf(expected))), opened)

        val fresh = notice(other.accountUuid.toStorageKeyId())
        assertTrue(hooks.handleIntent(fresh, this, isRedelivery = false))
        hooks.checkRecovery({ true }) { _, _ -> error("Automatic recovery displaced the queued notification") }
    }

    private fun walletAccount(account: Account, selected: Boolean) = mockk<WalletAccount> {
        every { sdkAccount } returns account
        every { isSelected } returns selected
    }

    private fun notice(key: String) = mockk<Intent>(relaxed = true) {
        every { component } returns mockk<ComponentName> {
            every { packageName } returns APP_PACKAGE
            every { className } returns MainActivity::class.java.name
        }
        every { getBooleanExtra(MigrationNotifier.EXTRA_OPEN_MIGRATION, false) } returns true
        every { getStringExtra(MigrationNotifier.EXTRA_ACCOUNT_KEY_ID) } returns key
    }

    private companion object {
        const val APP_PACKAGE = "test.wallet"
    }
}
