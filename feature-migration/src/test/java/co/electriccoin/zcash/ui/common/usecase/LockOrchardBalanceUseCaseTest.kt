package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.OrchardMigrationSdk
import cash.z.ecc.android.sdk.model.Account
import cash.z.ecc.android.sdk.model.AccountUuid
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.ConfirmedAccountSelection
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.work.migrationReviewDrive
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LockOrchardBalanceUseCaseTest {
    @Test
    fun resetDrainsNativeLockEvenWhenTheCallerIsCancelled() = runTest {
        val account = syntheticLockAccount()
        val writes = WalletWriteAccess()
        val wallet = writes.token()
        val owner = account.sdkAccount.accountUuid.toStorageKeyId()
        val events = mutableListOf<String>()
        val enteredLock = CompletableDeferred<Unit>()
        val finishLock = CompletableDeferred<Unit>()
        val sdk = mockk<OrchardMigrationSdk> {
            coEvery { lockRemainingOrchardBalance() } coAnswers {
                events += "entered lock"
                enteredLock.complete(Unit)
                finishLock.await()
                events += "finished lock"
            }
        }
        val lock = lockFixture(account, writes) { sdk }
        val caller = launch { lock(owner, wallet, { true }) { true } }
        enteredLock.await()

        val reset = async(start = CoroutineStart.UNDISPATCHED) {
            writes.beginReset()
            events += "ready to erase"
        }
        try {
            caller.cancel()
            assertFalse(writes.permits(wallet))
            assertFalse(reset.isCompleted)
            assertEquals(listOf("entered lock"), events)
        } finally {
            finishLock.complete(Unit)
        }
        reset.await()
        caller.join()
        assertEquals(listOf("entered lock", "finished lock", "ready to erase"), events)

        writes.finishReset()
        writes.replaceWallet {}
        assertFalse(lock(owner, wallet, { true }) { true })
        coVerify(exactly = 1) { sdk.lockRemainingOrchardBalance() }
    }

    @Test
    fun ownershipIsCheckedWhenTheNativeLockBecomesAvailable() = runTest {
        val account = syntheticLockAccount()
        val writes = WalletWriteAccess()
        val owner = account.sdkAccount.accountUuid.toStorageKeyId()
        val accessingSdk = CompletableDeferred<Unit>()
        val sdkLookup = CompletableDeferred<OrchardMigrationSdk>()
        val lock = lockFixture(account, writes) {
            accessingSdk.complete(Unit)
            sdkLookup.await()
        }
        val sdk = mockk<OrchardMigrationSdk>(relaxed = true)
        var ownsVisit = true

        val pending = async { lock(owner, writes.token(), { ownsVisit }) { true } }
        accessingSdk.await()
        ownsVisit = false
        sdkLookup.complete(sdk)
        assertFalse(pending.await())
        coVerify(exactly = 0) { sdk.lockRemainingOrchardBalance() }

        ownsVisit = true
        assertTrue(lock(owner, writes.token(), { ownsVisit }) { true })
        coVerify(exactly = 1) { sdk.lockRemainingOrchardBalance() }
    }

    private fun syntheticLockAccount(): WalletAccount = mockk<ZodlAccount> {
        every { sdkAccount } returns Account.new(AccountUuid.new(ByteArray(16)))
    }
}

internal fun lockFixture(
    account: WalletAccount,
    writes: WalletWriteAccess,
    resolve: suspend (String) -> OrchardMigrationSdk?,
): LockOrchardBalanceUseCase {
    every { account.isSelected } returns true
    val accounts = mockk<AccountDataSource> {
        every { allAccounts } returns MutableStateFlow(listOf(account))
        coEvery { confirmSelection(account) } returns mockk<ConfirmedAccountSelection> {
            every { canOperate() } returns true
        }
    }
    return LockOrchardBalanceUseCase(
        accounts,
        fixtureSubmissionTransport(resolve),
        writes,
        migrationReviewDrive(mockk()),
    )
}
