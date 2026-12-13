package co.electriccoin.zcash.migration

import androidx.work.WorkManager
import cash.z.ecc.android.sdk.model.Account
import cash.z.ecc.android.sdk.model.AccountUuid
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.LaunchNavigationRequests
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.usecase.MigrationReplanAccess
import co.electriccoin.zcash.ui.screen.deletewallet.ResetProgressStore
import co.electriccoin.zcash.ui.screen.migration.progress.MigrationProgressArgs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.spyk
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

@OptIn(ExperimentalCoroutinesApi::class)
class MigrationNotificationLookupTest {
    @Test
    fun restoredNoticeWaitsForAnOriginalLiveGrantAndOpensStatusWithoutScheduling() = runTest {
        val uuid = AccountUuid.new(ByteArray(16))
        val ownerKey = uuid.toStorageKeyId()
        val target = mockk<WalletAccount> { every { sdkAccount } returns Account.new(uuid) }
        val accounts = mockk<AccountDataSource>(relaxed = true)
        val releaseLookup = CompletableDeferred<List<WalletAccount>>()
        coEvery { accounts.getAllAccounts() } coAnswers { releaseLookup.await() }
        val navigation = spyk(LaunchNavigationRequests())
        val reset = mockk<ResetProgressStore> { every { isPending } returns MutableStateFlow(false) }
        val grants = MutableSharedFlow<() -> Boolean>(replay = 1)
        var originalGrant = true
        val hooks = MigrationAppHooksImpl(
            mockk(), mockk(), navigation, accounts, mockk(), mockk(), reset,
            mockk(), mockk(), mockk(), mockk(), mockk(relaxed = true), WalletWriteAccess(reset),
            appAccess = notificationAccess(grants), navigationRouter = resumedRouter(),
        )
        mockkObject(WorkManager.Companion)
        try {
            hooks.restoreNotificationProgress(ownerKey, this)
            runCurrent()
            assertEquals(ownerKey, navigation.resolvingMigrationNotice?.ownerKey)
            coVerify(exactly = 0) { accounts.getAllAccounts() }

            grants.emit { originalGrant }
            runCurrent()
            coVerify(exactly = 1) { accounts.getAllAccounts() }
            originalGrant = false
            grants.emit { false }
            runCurrent()
            assertEquals(null, navigation.resolvingMigrationNotice)
            releaseLookup.complete(listOf(target))
            coVerify(exactly = 0) { accounts.selectAccount(target) }

            hooks.restoreNotificationProgress(ownerKey, this)
            grants.emit { true }
            runCurrent()
            coVerify(exactly = 0) { accounts.selectAccount(target) }
            val progress = NavigationCommand.ReplaceAll(listOf(MigrationProgressArgs(ownerKey)))
            verify(exactly = 1) { navigation.finishMigrationProgress(any(), progress, any()) }
            verify(exactly = 0) { WorkManager.getInstance(any()) }
        } finally {
            unmockkObject(WorkManager.Companion)
        }
    }

    @Test
    fun stalledAccountHydrationReleasesNotificationPriority() = runTest {
        val owner = AccountUuid.new(ByteArray(16)).toStorageKeyId()
        val accounts = mockk<AccountDataSource> { coEvery { getAllAccounts() } coAnswers { awaitCancellation() } }
        val navigation = LaunchNavigationRequests()
        val reset = mockk<ResetProgressStore> { every { isPending } returns MutableStateFlow(false) }
        val hooks = MigrationAppHooksImpl(
            mockk(), mockk(), navigation, accounts, mockk(), mockk(), reset,
            mockk(), mockk(), mockk(), mockk(), mockk(relaxed = true), WalletWriteAccess(reset),
            appAccess = notificationAccess(), navigationRouter = resumedRouter(),
        )
        hooks.restoreNotificationProgress(owner, this)
        runCurrent()
        assertEquals(owner, navigation.resolvingMigrationNotice?.ownerKey)

        advanceTimeBy(8_000)
        runCurrent()

        assertEquals(null, navigation.resolvingMigrationNotice)
        coVerify(exactly = 1) { accounts.getAllAccounts() }
    }

    @Test
    fun stalledRetiredPlanClassificationReleasesNotificationPriority() = runTest {
        val uuid = AccountUuid.new(ByteArray(16))
        val owner = uuid.toStorageKeyId()
        val account = mockk<WalletAccount> { every { sdkAccount } returns Account.new(uuid) }
        val accounts = mockk<AccountDataSource> { coEvery { getAllAccounts() } returns listOf(account) }
        val releaseSdk = CompletableDeferred<(() -> Boolean)?>()
        val replan = mockk<MigrationReplanAccess> {
            coEvery { capture(owner) } coAnswers { withContext(NonCancellable) { releaseSdk.await() } }
        }
        val navigation = spyk(LaunchNavigationRequests())
        val reset = mockk<ResetProgressStore> { every { isPending } returns MutableStateFlow(false) }
        val hooks = MigrationAppHooksImpl(
            mockk(), mockk(), navigation, accounts, mockk(), mockk(), reset,
            mockk(), mockk(), mockk(), mockk(), mockk(relaxed = true), WalletWriteAccess(reset),
            appAccess = notificationAccess(), navigationRouter = resumedRouter(), replanAccess = replan,
        )

        try {
            hooks.restoreNotificationProgress(owner, this, retiredPlan = true)
            runCurrent()
            assertEquals(owner, navigation.resolvingMigrationNotice?.ownerKey)
            coVerify(exactly = 1) { replan.capture(owner) }

            advanceTimeBy(8_000)
            runCurrent()

            assertEquals(null, navigation.resolvingMigrationNotice)
            assertFalse(releaseSdk.isCompleted)
        } finally {
            releaseSdk.complete { true }
        }
        runCurrent()
        verify(exactly = 0) {
            navigation.finishMigrationProgress(any(), any<NavigationCommand.ReplaceAll>(), any())
        }
    }

    private fun notificationAccess(grants: Flow<() -> Boolean> = flowOf({ true })) =
        mockk<AppAccessSession> {
            every { authorizedGrants() } returns grants
            every { grantChanges() } returns grants.map { Unit }
        }

    private fun resumedRouter(): NavigationRouter = mockk {
        every { activeEntry } returns MutableStateFlow(ActiveNavigationEntry("home", null))
    }
}
