package co.electriccoin.zcash.migration

import co.electriccoin.zcash.work.MigrationDriveOnce
import cash.z.ecc.android.sdk.MigrationState
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import cash.z.ecc.android.sdk.model.Account
import cash.z.ecc.android.sdk.model.AccountUuid
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.usecase.GetOrchardMigrationSdkUseCase
import co.electriccoin.zcash.ui.common.usecase.OnMigrationSyncCompletedUseCase
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MigrationWalletSyncTest {
    private fun row(id: Int, selected: Boolean = false, spendable: Boolean = true) = mockk<WalletAccount> {
        every { sdkAccount } returns Account.new(AccountUuid.new(ByteArray(16) { id.toByte() }))
        every { isSelected } returns selected
        every { isSpendable } returns spendable
    }

    private val selected = row(1, selected = true)
    private val owner = row(2)
    private val rows = listOf(selected, row(3, spendable = false), owner)
    private val selectedKey = selected.sdkAccount.accountUuid.toStorageKeyId()
    private val ownerKey = owner.sdkAccount.accountUuid.toStorageKeyId()
    private val source = mockk<AccountDataSource> {
        every { allAccounts } returns MutableStateFlow(listOf(selected))
        every { membership } returns MutableStateFlow(
            co.electriccoin.zcash.ui.common.model.AccountMembership(
                rows.map { it.sdkAccount.accountUuid }, false, false,
                listOf(selected.sdkAccount.accountUuid, owner.sdkAccount.accountUuid),
            )
        )
        coEvery { getAllAccounts() } returns rows
    }
    private val sdk = mockk<GetOrchardMigrationSdkUseCase>()
    private val drive = mockk<MigrationDriveOnce>()
    private val gate = MigrationGateImpl(sdk, mockk(), source, drive)

    @Test
    fun dailySyncYieldsToAnotherAccountUntilItsPlanCompletes() = runTest {
        val blocked = MutableStateFlow(false)
        val inactive = mockk<OrchardMigrationSdk> {
            every { isSyncBlocked() } returns blocked
            coEvery { getMigrationStateUnreconciled() } returns MigrationState.Complete
        }
        val active = mockk<OrchardMigrationSdk> {
            coEvery { getMigrationStateUnreconciled() } returns MigrationState.InProgress(mockk(relaxed = true))
        }
        coEvery { sdk.invoke() } returns inactive
        coEvery { sdk.fromHydratedAccounts(selectedKey) } returns inactive
        coEvery { sdk.fromHydratedAccounts(ownerKey) } returns active
        assertTrue(gate.isMigrationActive())
        assertFalse(gate.isRestartAvailable())
        coEvery { sdk.fromHydratedAccounts(ownerKey) } returns inactive
        var ran = false
        coEvery { drive.runDailySync(any()) } returns Unit
        gate.runDailySyncIfIdle { ran = true }
        assertFalse(ran)
        coEvery { drive.runDailySync(any()) } coAnswers { firstArg<suspend () -> Unit>()() }
        blocked.value = true
        gate.runDailySyncIfIdle { ran = true }
        assertFalse(ran)
        blocked.value = false
        gate.runDailySyncIfIdle { ran = true }
        assertTrue(ran)
    }

    @Test
    fun dailyCheckBoundsStartupAndDistinguishesCancellationFromUnavailableState() = runTest {
        coEvery { source.getAllAccounts() } coAnswers { awaitCancellation() }
        assertTrue(gate.isMigrationActive())
        coEvery { source.getAllAccounts() } throws java.io.IOException()
        assertTrue(gate.isMigrationActive())
        coEvery { source.getAllAccounts() } throws CancellationException()
        assertFailsWith<CancellationException> { gate.isMigrationActive() }
    }

    @Test
    fun syncedWalletPassIncludesAllSpendableAccountsOnce() = runTest {
        val reconcile = mockk<OnMigrationSyncCompletedUseCase>(relaxUnitFun = true)
        val hook = MigrationSyncedHookImpl(reconcile, source)
        hook.onSynced { true }
        hook.onSynced { false }
        coVerify(exactly = 1) { reconcile(listOf(selectedKey, ownerKey), any()) }
        every { source.membership } returns MutableStateFlow(null)
        hook.onSynced { true }
        coVerify(exactly = 1) { reconcile(emptyList(), any()) }
        coVerify(exactly = 2) { reconcile(any(), any()) }
    }
}
