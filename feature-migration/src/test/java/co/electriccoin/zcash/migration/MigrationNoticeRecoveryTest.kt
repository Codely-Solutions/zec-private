package co.electriccoin.zcash.migration

import android.app.Application
import android.content.Intent
import cash.z.ecc.android.sdk.model.Account
import cash.z.ecc.android.sdk.model.AccountUuid
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.LaunchNavigationRequests
import co.electriccoin.zcash.ui.MainActivity
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.provider.MigrationNotifier
import co.electriccoin.zcash.ui.common.provider.PendingMigrationTorFailureStorageProvider
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.screen.deletewallet.ResetProgressStore
import co.electriccoin.zcash.ui.screen.migration.progress.MigrationProgressArgs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@OptIn(ExperimentalCoroutinesApi::class)
class MigrationNoticeRecoveryTest {
    @Test
    fun warmAndRestoredNoticesOfferRetryForCurrentOwnersFlagAfterUnlock() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val ownerUuid = AccountUuid.new(ByteArray(16) { 1 })
        val otherUuid = AccountUuid.new(ByteArray(16) { 2 })
        val owner = ownerUuid.toStorageKeyId()
        val other = otherUuid.toStorageKeyId()
        val known = mockk<WalletAccount> {
            every { sdkAccount } returns Account.new(ownerUuid)
            every { isSelected } returns true
        }
        val unselected = mockk<WalletAccount> {
            every { sdkAccount } returns Account.new(otherUuid)
            every { isSelected } returns false
        }
        val accounts = mockk<AccountDataSource> {
            coEvery { getAllAccounts() } returns listOf(known, unselected)
        }
        val marker = mockk<PendingMigrationTorFailureStorageProvider> {
            coEvery { this@mockk.get(owner) } returns true
            coEvery { this@mockk.get(other) } returns true
        }
        val grants = MutableSharedFlow<() -> Boolean>(replay = 1)
        val navigation = spyk(LaunchNavigationRequests())
        val reset = mockk<ResetProgressStore> { every { isPending } returns MutableStateFlow(false) }
        val hooks = MigrationAppHooksImpl(
            mockk(), mockk(), navigation, accounts, mockk(), context, reset,
            mockk(), mockk(), mockk(), mockk(), mockk(relaxed = true), WalletWriteAccess(reset),
            appAccess = mockk<AppAccessSession> { every { authorizedGrants() } returns grants },
            navigationRouter = mockk<NavigationRouter> {
                every { activeEntry } returns MutableStateFlow(ActiveNavigationEntry("home", null))
            },
            pendingTorFailure = marker,
        )
        val notice = Intent(context, MainActivity::class.java).apply {
            putExtra(MigrationNotifier.EXTRA_OPEN_MIGRATION, true)
            putExtra(MigrationNotifier.EXTRA_ACCOUNT_KEY_ID, owner)
        }

        assertTrue(hooks.handleIntent(notice, this))
        runCurrent()
        coVerify(exactly = 0) { marker.get(any<String>()) }
        grants.emit { true }
        runCurrent()
        val retry = NavigationCommand.ReplaceAll(listOf(MigrationProgressArgs(owner, offerRetry = true)))
        verify(exactly = 1) { navigation.finishMigrationProgress(any(), retry, any()) }

        hooks.restoreNotificationProgress(owner, this)
        runCurrent()
        verify(exactly = 2) { navigation.finishMigrationProgress(any(), retry, any()) }

        hooks.restoreNotificationProgress(other, this)
        runCurrent()
        val otherStatus = NavigationCommand.ReplaceAll(listOf(MigrationProgressArgs(other)))
        verify(exactly = 1) { navigation.finishMigrationProgress(any(), otherStatus, any()) }

        coEvery { marker.get(owner) } returns false
        hooks.restoreNotificationProgress(owner, this)
        runCurrent()
        val status = NavigationCommand.ReplaceAll(listOf(MigrationProgressArgs(owner)))
        verify(exactly = 1) { navigation.finishMigrationProgress(any(), status, any()) }

        coEvery { marker.get(owner) } throws IOException("fixture unavailable")
        hooks.restoreNotificationProgress(owner, this)
        runCurrent()
        verify(exactly = 2) { navigation.finishMigrationProgress(any(), status, any()) }
        coVerify(exactly = 0) { accounts.selectAccount(any<WalletAccount>()) }
        coVerify(exactly = 0) { marker.store(any<String>(), any()) }
    }
}
