package co.electriccoin.zcash.ui.common.provider

import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.fixture.AccountFixture
import cash.z.ecc.android.sdk.ledger.LedgerAccountPairing
import cash.z.ecc.android.sdk.model.BlockHeight
import co.electriccoin.zcash.preference.StandardPreferenceProvider
import co.electriccoin.zcash.preference.api.PreferenceProvider
import co.electriccoin.zcash.preference.model.entry.PreferenceKey
import co.electriccoin.zcash.ui.common.model.migration.MigrationBroadcastRecovery
import co.electriccoin.zcash.ui.common.model.migration.MigrationRecoveryTransfer
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.ConfirmedAccountSelection
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccount
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MigrationTorPreferenceAccountScopingTest {
    /**
     * Build a minimal [WalletAccount] stub whose sdkAccount.accountUuid is stable and
     * distinct from other accounts. We use [AccountFixture.new] with an explicit UUID so that
     * [co.electriccoin.zcash.ui.common.model.toStorageKeyId] returns different hex strings for
     * accountA vs accountB.
     */
    private fun account(uuid: UUID): WalletAccount =
        mockk(relaxed = true) {
            every { sdkAccount } returns AccountFixture.new(accountUuid = uuid)
        }

    @Test
    fun torEnabledFlagIsIsolatedPerAccount() =
        runTest {
            val uuidA = UUID.fromString("00000000-0000-0000-0000-000000000001")
            val uuidB = UUID.fromString("00000000-0000-0000-0000-000000000002")
            val accountA = account(uuidA)
            val accountB = account(uuidB)

            val selected = MutableStateFlow<WalletAccount?>(accountA)
            val accountDataSource = FakeAccountDataSource(selected)
            val prefs = InMemoryPreferenceProvider()
            val holder = mockk<StandardPreferenceProvider> { coEvery { this@mockk() } returns prefs }

            val provider = IsMigrationTorEnabledStorageProviderImpl(holder, accountDataSource)

            // default is true for both accounts
            assertTrue(provider.get())

            // write false while account A is selected
            provider.store(false)
            assertEquals(false, provider.get())

            // switch to account B — unaffected, still default true
            selected.value = accountB
            assertTrue(provider.get())

            // switch back to A — still false
            selected.value = accountA
            assertEquals(false, provider.get())
        }

    @Test
    fun pendingTorFailureFlagIsIsolatedPerAccount() =
        runTest {
            val uuidA = UUID.fromString("00000000-0000-0000-0000-000000000001")
            val uuidB = UUID.fromString("00000000-0000-0000-0000-000000000002")
            val accountA = account(uuidA)
            val accountB = account(uuidB)

            val selected = MutableStateFlow<WalletAccount?>(accountA)
            val accountDataSource = FakeAccountDataSource(selected)
            val prefs = InMemoryPreferenceProvider()
            val holder = mockk<StandardPreferenceProvider> { coEvery { this@mockk() } returns prefs }

            val provider = PendingMigrationTorFailureStorageProviderImpl(holder, accountDataSource)

            assertEquals(false, provider.get()) // default false
            provider.store(true) // account A failed
            assertEquals(true, provider.get())

            selected.value = accountB
            assertEquals(false, provider.get()) // account B unaffected
        }

    @Test
    fun torEnabledGetByAccountKeyIdIgnoresSelectedAccount() =
        runTest {
            val uuidA = UUID.fromString("00000000-0000-0000-0000-000000000001")
            val uuidB = UUID.fromString("00000000-0000-0000-0000-000000000002")
            val accountA = account(uuidA)
            val accountB = account(uuidB)

            val selected = MutableStateFlow<WalletAccount?>(accountA)
            val accountDataSource = FakeAccountDataSource(selected)
            val prefs = InMemoryPreferenceProvider()
            val holder = mockk<StandardPreferenceProvider> { coEvery { this@mockk() } returns prefs }

            val provider = IsMigrationTorEnabledStorageProviderImpl(holder, accountDataSource)
            val keyA = accountA.sdkAccount.accountUuid.toStorageKeyId()

            // write false while A is selected
            provider.store(false)

            // switch selected to B
            selected.value = accountB

            // explicit-account get still reads A's value
            assertEquals(false, provider.get(keyA))

            // unknown key returns the default (true)
            assertTrue(provider.get("ffffffffffffffff"))
        }

    @Test
    fun aNewProviderReadsLegacyAndTypedRecoveryFromOnlyThePersistedAccountsKey() = runTest {
        val account = account(UUID.fromString("00000000-0000-0000-0000-000000000003"))
        val key = account.sdkAccount.accountUuid.toStorageKeyId()
        val prefs = InMemoryPreferenceProvider()
        val holder = mockk<StandardPreferenceProvider> { coEvery { this@mockk() } returns prefs }
        val datasource = FakeAccountDataSource(MutableStateFlow<WalletAccount?>(account))
        val record = MigrationBroadcastRecovery(MigrationRecoveryTransfer(7L, 101L, false), "attempt", true)
        val preferenceKey = PreferenceKey("pending_migration_tor_failure_" + key)
        prefs.putString(preferenceKey, "true")
        val first = PendingMigrationTorFailureStorageProviderImpl(holder, datasource)

        assertEquals(MigrationBroadcastRecovery.legacy, first.readRecovery(key))
        first.writeRecovery(key, record)
        val reopened = PendingMigrationTorFailureStorageProviderImpl(holder, datasource)
        assertEquals(record, reopened.readRecovery(key))
        assertEquals(null, reopened.readRecovery("00000000000000000000000000001234"))
        reopened.writeRecovery(key, null)
        assertEquals(null, first.readRecovery(key))
    }

    @Test
    fun retirementAndSuccessorWritesKeepTheExactPredecessorAfterReopening() = runTest {
        val owner = "0000000000000000000000000000000a"
        val other = "0000000000000000000000000000000b"
        val prefs = InMemoryPreferenceProvider()
        val predecessor = MigrationBroadcastRecovery(MigrationRecoveryTransfer(7, 101, true), "predecessor", true)
        val successor = MigrationBroadcastRecovery(MigrationRecoveryTransfer(8, 108, true), "successor", true)
        val first = migrationRecoveryStorage(prefs)
        first.writeRecovery(owner, predecessor)
        first.writeRecovery(other, predecessor)
        first.retireRecovery(owner)

        val reopened = migrationRecoveryStorage(prefs)
        assertEquals(null, reopened.readRecovery(owner))
        assertEquals(setOf(predecessor.transfer), reopened.retiredTransfers(owner))
        assertEquals(emptySet(), reopened.retiredTransfers(other))
        reopened.writeRecovery(owner, successor)
        assertEquals(successor, migrationRecoveryStorage(prefs).readRecovery(owner))
        reopened.writeRecovery(owner, null)
        val saved = prefs.getString(PreferenceKey("pending_migration_tor_failure_" + owner))
        assertTrue(saved.orEmpty().contains("predecessor"))
        assertEquals(predecessor, reopened.readRecovery(other))
        reopened.eraseAccountRecovery(owner)
        assertEquals(emptySet(), first.retiredTransfers(owner))
        assertEquals(predecessor, first.readRecovery(other))
    }

    @Test
    fun accountErasureRemovesAStoredLegacyFalseValue() = runTest {
        val owner = "0000000000000000000000000000000a"
        val prefs = InMemoryPreferenceProvider()
        val key = PreferenceKey("pending_migration_tor_failure_" + owner)
        prefs.putString(key, "false")
        val provider = migrationRecoveryStorage(prefs)

        assertEquals(null, provider.readRecovery(owner))
        assertTrue(prefs.hasKey(key))
        provider.eraseAccountRecovery(owner)
        assertFalse(prefs.hasKey(key))
    }

    @Test
    fun pendingTorFailureStoreByAccountKeyIdTargetsThatAccount() =
        runTest {
            val uuidA = UUID.fromString("00000000-0000-0000-0000-000000000001")
            val uuidB = UUID.fromString("00000000-0000-0000-0000-000000000002")
            val accountA = account(uuidA)
            val accountB = account(uuidB)

            val selected = MutableStateFlow<WalletAccount?>(accountA)
            val accountDataSource = FakeAccountDataSource(selected)
            val prefs = InMemoryPreferenceProvider()
            val holder = mockk<StandardPreferenceProvider> { coEvery { this@mockk() } returns prefs }

            val provider = PendingMigrationTorFailureStorageProviderImpl(holder, accountDataSource)
            val keyA = accountA.sdkAccount.accountUuid.toStorageKeyId()

            // B selected, but store for A explicitly
            selected.value = accountB
            provider.store(keyA, true)

            // A has the value
            assertEquals(true, provider.get(keyA))

            // selected B has the default (false)
            assertFalse(provider.get())
        }
}

// ---------------------------------------------------------------------------
// Test doubles
// ---------------------------------------------------------------------------

private class InMemoryPreferenceProvider : PreferenceProvider {
    private val map = mutableMapOf<String, String?>()

    override suspend fun hasKey(key: PreferenceKey) = map.containsKey(key.key)

    override suspend fun putString(key: PreferenceKey, value: String?) {
        if (value == null) map.remove(key.key) else map[key.key] = value
    }

    override suspend fun putStringSet(key: PreferenceKey, value: Set<String>?) = Unit

    override suspend fun putLong(key: PreferenceKey, value: Long?) {
        map[key.key] = value?.toString()
    }

    override suspend fun getLong(key: PreferenceKey): Long? = map[key.key]?.toLongOrNull()

    override suspend fun getString(key: PreferenceKey): String? = map[key.key]

    override suspend fun getStringSet(key: PreferenceKey): Set<String>? = null

    override fun observe(key: PreferenceKey): Flow<String?> = flow { emit(getString(key)) }

    override suspend fun remove(key: PreferenceKey) {
        map.remove(key.key)
    }

    override suspend fun clearPreferences(): Boolean {
        map.clear()
        return true
    }
}

internal fun migrationRecoveryStorage(
    prefs: PreferenceProvider = InMemoryPreferenceProvider(),
): PendingMigrationTorFailureStorageProviderImpl =
    PendingMigrationTorFailureStorageProviderImpl(
        mockk<StandardPreferenceProvider> { coEvery { this@mockk() } returns prefs },
        mockk<AccountDataSource>(),
    )

private class FakeAccountDataSource(
    private val selected: MutableStateFlow<WalletAccount?>
) : AccountDataSource {
    override val allAccounts: StateFlow<List<WalletAccount>?> = MutableStateFlow(null)
    override val selectedAccount: Flow<WalletAccount?> = selected
    override val zashiAccount: Flow<ZodlAccount?> = flowOf(null)

    override suspend fun getAllAccounts(): List<WalletAccount> = listOfNotNull(selected.value)

    override suspend fun getSelectedAccount(): WalletAccount = selected.value!!

    override suspend fun confirmSelection(account: WalletAccount): ConfirmedAccountSelection? = error("Not used")

    override suspend fun getZashiAccount(): ZodlAccount = error("unsupported")

    override suspend fun selectAccount(account: cash.z.ecc.android.sdk.model.Account) = error("unsupported")

    override suspend fun selectAccount(account: WalletAccount) = error("unsupported")

    override suspend fun selectAccountIfAllowed(account: WalletAccount, canCommit: () -> Boolean): Boolean =
        error("unsupported")

    override suspend fun importKeystoneAccount(
        synchronizer: cash.z.ecc.android.sdk.Synchronizer,
        ufvk: String,
        seedFingerprint: String,
        index: Long,
        birthday: BlockHeight?
    ): cash.z.ecc.android.sdk.model.Account = error("unsupported")

    override suspend fun importViewOnlyAccount(
        synchronizer: cash.z.ecc.android.sdk.Synchronizer,
        ufvk: String,
        name: String,
        birthday: BlockHeight?
    ): cash.z.ecc.android.sdk.model.Account = error("unsupported")

    override suspend fun importLedgerAccount(
        synchronizer: Synchronizer,
        pairing: LedgerAccountPairing,
        birthday: BlockHeight?
    ): cash.z.ecc.android.sdk.model.Account = error("unsupported")

    override suspend fun requestNextShieldedAddress(
        requireFresh: Boolean,
        account: WalletAccount?,
        canRotate: (() -> Boolean)?,
    ): String =
        error("unsupported")

    override suspend fun deleteAccountIfAuthorized(account: WalletAccount, beforeDelete: () -> Boolean): Boolean =
        error("unsupported")

    override suspend fun renameAccountIfAuthorized(
        account: ViewOnlyAccount,
        name: String,
        walletGeneration: Long,
        permits: () -> Boolean,
    ): Boolean = error("unsupported")
}
