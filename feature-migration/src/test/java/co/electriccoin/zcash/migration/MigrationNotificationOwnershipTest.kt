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
import co.electriccoin.zcash.ui.screen.home.HomeArgs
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
        coEvery { selectAccount(account) } answers {
            accounts.value = listOf(walletAccount(other, false), walletAccount(owner, true))
        }
    }
    private val liveDriver = mockk<MigrationLiveDriver>(relaxed = true)
    private val drive = mockk<MigrationDriveOnce>()
    private val notifier = mockk<MigrationNotifier>(relaxed = true)
    private val hooks = MigrationAppHooksImpl(
        checkMigrationRecovery = recovery,
        debugStartMigrationE2E = mockk(),
        accountDataSource = source,
        migrationNotifier = notifier,
        context = mockk<Context> { every { packageName } returns APP_PACKAGE },
        migrationLiveDriver = liveDriver,
        migrationDriveOnce = drive,
        resetProgress = mockk<ResetProgressStore> { every { isPending } returns resetPending },
        walletWriteAccess = walletAccess,
        pendingSchedule = mockk(relaxed = true),
        pendingSignatures = mockk(relaxed = true),
        pendingTorDecision = mockk(relaxed = true),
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
    fun notificationWaitsForWalletAccessAndConfirmedAccountSelection() = runTest {
        assertTrue(hooks.handleIntent(notice(owner.accountUuid.toStorageKeyId()), this))
        var visible = false
        val opened = mutableListOf<NavigationCommand.ReplaceAll>()
        val navigate: suspend (NavigationCommand.ReplaceAll, () -> Boolean) -> Boolean = { command, allowed ->
            if (allowed()) opened.add(command) else false
        }
        hooks.presentNotification({ visible }, navigate)
        coVerify(exactly = 0) { source.selectAccount(account) }
        assertTrue(opened.isEmpty())

        visible = true
        hooks.presentNotification({ visible }, navigate)
        coVerify(exactly = 1) { source.selectAccount(account) }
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
        assertEquals(listOf(NavigationCommand.ReplaceAll(listOf(HomeArgs, expected))), opened)
    }

    @Test
    fun resetAndRemovedAccountsRetireQueuedNotices() = runTest {
        assertFalse(hooks.handleIntent(notice("invalid"), this))
        assertTrue(hooks.handleIntent(notice(owner.accountUuid.toStorageKeyId()), this))
        walletAccess.beginReset()
        hooks.presentNotification({ true }) { _, _ -> error("Retired notification opened") }
        coVerify(exactly = 0) { source.selectAccount(account) }
        assertTrue(hooks.handleIntent(notice(other.accountUuid.toStorageKeyId()), this))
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
        assertEquals(listOf(NavigationCommand.ReplaceAll(listOf(HomeArgs, expected))), opened)

        assertTrue(hooks.handleIntent(notice(other.accountUuid.toStorageKeyId()), this))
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
