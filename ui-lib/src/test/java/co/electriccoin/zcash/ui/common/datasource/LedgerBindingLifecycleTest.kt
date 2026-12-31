package co.electriccoin.zcash.ui.common.datasource

import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.exception.InitializeException
import cash.z.ecc.android.sdk.ledger.LedgerAccountPairing
import cash.z.ecc.android.sdk.model.Account
import cash.z.ecc.android.sdk.model.AccountUuid
import cash.z.ecc.android.sdk.model.Zip32AccountIndex
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.provider.LedgerAccountBindingProvider
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.viewonly.ViewOnlyContent
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class LedgerBindingLifecycleTest {
    private val accountUuid = AccountUuid.new(ByteArray(16) { it.toByte() })
    private val account = Account.new(accountUuid)

    private val viewOnlyContent = mockk<ViewOnlyContent>(relaxed = true)

    @Test
    fun bothVendorsRejectASecondImportEvenBeforeTheirFirstReceiverLoads() = runBlocking {
        val synchronizer = mockk<Synchronizer> {
            every { accountsFlow } returns MutableStateFlow(emptyList())
            coEvery { getAccounts() } returns listOf(
                mockk<Account> { every { keySource } returns "Keystone" },
                mockk<Account> { every { keySource } returns "ledger" },
            )
        }
        val source = dataSource(synchronizer, mockk())
        assertFailsWith<IllegalStateException> { source.importKeystoneAccount("unused", "00", 0L, null) }
        assertFailsWith<IllegalStateException> { source.importLedgerAccount(mockk(), null) }
        coVerify(exactly = 0) { synchronizer.importAccountByUfvk(any()) }
    }

    @Test
    fun overlapOrReusedAccountIdCannotBindOrDeleteAnExistingAccount() = runBlocking {
        val engine = mockk<Synchronizer>(relaxed = true) {
            every { accountsFlow } returns MutableStateFlow(listOf(account))
            every { walletBalances } returns MutableStateFlow(null)
            coEvery { getAccounts() } returns listOf(account)
            coEvery { findAccountSharingKeyComponents(any()) } returns mockk()
            coEvery { importAccountByUfvk(any()) } returns account
        }
        val bindings = mockk<LedgerAccountBindingProvider>(relaxed = true)
        val source = dataSource(engine, bindings)
        suspend fun rejectBoth() {
            assertFailsWith<InitializeException.ImportAccountCollisionException> {
                source.importLedgerAccount(mockk(relaxed = true), null)
            }
            assertFailsWith<InitializeException.ImportAccountCollisionException> {
                source.importKeystoneAccount("uview1synthetic", "00".repeat(32), 0L, null)
            }
        }
        rejectBoth()
        coVerify(exactly = 0) { engine.importAccountByUfvk(any()) }
        coEvery { engine.findAccountSharingKeyComponents(any()) } returns null
        rejectBoth()
        coVerify(exactly = 2) { engine.importAccountByUfvk(any()) }
        coVerify(exactly = 0) { bindings.save(any(), any(), any()) }
        coVerify(exactly = 0) { engine.deleteAccount(any()) }
    }

    @Test
    fun aBindingThatCannotBeStoredRollsBackTheImportInsteadOfKeepingAnUnsignableAccount() =
        runBlocking {
            val importedUuid = AccountUuid.new(ByteArray(16) { (it + 1).toByte() })
            val imported =
                mockk<Account> {
                    every { accountUuid } returns importedUuid
                }
            val synchronizer =
                mockk<Synchronizer>(relaxed = true) {
                    every { accountsFlow } returns MutableStateFlow(listOf(account))
                    every { walletBalances } returns MutableStateFlow(null)
                    coEvery { getAccounts() } returns listOf(account)
                    coEvery { findAccountSharingKeyComponents(any()) } returns null
                    coEvery { importAccountByUfvk(any()) } returns imported
                    coEvery { deleteAccount(importedUuid) } returns true
                }
            val bindingFailure = RuntimeException("keystore unavailable")
            val ledgerAccountBindingProvider =
                mockk<LedgerAccountBindingProvider> {
                    every { observe(any()) } returns MutableStateFlow(null)
                    coEvery { save(any(), any(), any()) } throws bindingFailure
                }
            val dataSource = dataSource(synchronizer, ledgerAccountBindingProvider)

            val thrown =
                assertFailsWith<RuntimeException> {
                    dataSource.importLedgerAccount(pairing = mockk(relaxed = true), birthday = null)
                }

            assertEquals(bindingFailure.message, thrown.message)
            coVerify(exactly = 1) { synchronizer.deleteAccount(importedUuid) }
        }

    @Test
    fun anImportCancelledWhileStoringTheBindingStillRollsBackToTheEnd() =
        runBlocking {
            val importedUuid = AccountUuid.new(ByteArray(16) { (it + 1).toByte() })
            val imported =
                mockk<Account> {
                    every { accountUuid } returns importedUuid
                }
            var isRolledBack = false
            val synchronizer =
                mockk<Synchronizer>(relaxed = true) {
                    every { accountsFlow } returns MutableStateFlow(listOf(account))
                    every { walletBalances } returns MutableStateFlow(null)
                    coEvery { getAccounts() } returns listOf(account)
                    coEvery { findAccountSharingKeyComponents(any()) } returns null
                    coEvery { importAccountByUfvk(any()) } returns imported
                    coEvery { deleteAccount(importedUuid) } coAnswers {
                        delay(1)
                        isRolledBack = true
                        true
                    }
                }
            val saving = CompletableDeferred<Unit>()
            val ledgerAccountBindingProvider =
                mockk<LedgerAccountBindingProvider> {
                    every { observe(any()) } returns MutableStateFlow(null)
                    coEvery { save(any(), any(), any()) } coAnswers {
                        saving.complete(Unit)
                        awaitCancellation()
                    }
                }
            val dataSource = dataSource(synchronizer, ledgerAccountBindingProvider)

            val import = launch { dataSource.importLedgerAccount(pairing = mockk(relaxed = true), birthday = null) }
            saving.await()
            import.cancel()
            import.join()

            assertTrue(isRolledBack)
        }

    @Test
    fun aRollbackThatAlsoFailsStillReportsTheOriginalBindingFailure() =
        runBlocking {
            val importedUuid = AccountUuid.new(ByteArray(16) { (it + 1).toByte() })
            val imported =
                mockk<Account> {
                    every { accountUuid } returns importedUuid
                }
            val synchronizer =
                mockk<Synchronizer>(relaxed = true) {
                    every { accountsFlow } returns MutableStateFlow(listOf(account))
                    every { walletBalances } returns MutableStateFlow(null)
                    coEvery { getAccounts() } returns listOf(account)
                    coEvery { findAccountSharingKeyComponents(any()) } returns null
                    coEvery { importAccountByUfvk(any()) } returns imported
                    coEvery { deleteAccount(importedUuid) } throws RuntimeException("delete failed too")
                }
            val bindingFailure = RuntimeException("keystore unavailable")
            val ledgerAccountBindingProvider =
                mockk<LedgerAccountBindingProvider> {
                    every { observe(any()) } returns MutableStateFlow(null)
                    coEvery { save(any(), any(), any()) } throws bindingFailure
                }
            val dataSource = dataSource(synchronizer, ledgerAccountBindingProvider)

            val thrown =
                assertFailsWith<RuntimeException> {
                    dataSource.importLedgerAccount(pairing = mockk(relaxed = true), birthday = null)
                }

            assertEquals(bindingFailure.message, thrown.message)
        }

    @Test
    fun aSuccessfulImportStoresTheBindingForTheNewAccount() =
        runBlocking {
            val importedUuid = AccountUuid.new(ByteArray(16) { (it + 1).toByte() })
            val imported = mockk<Account> { every { accountUuid } returns importedUuid }
            val synchronizer =
                mockk<Synchronizer>(relaxed = true) {
                    every { accountsFlow } returns MutableStateFlow(listOf(account))
                    every { walletBalances } returns MutableStateFlow(null)
                    coEvery { getAccounts() } returns listOf(account)
                    coEvery { findAccountSharingKeyComponents(any()) } returns null
                    coEvery { importAccountByUfvk(any()) } returns imported
                }
            val ledgerAccountBindingProvider =
                mockk<LedgerAccountBindingProvider>(relaxed = true) {
                    every { observe(any()) } returns MutableStateFlow(null)
                }
            val pairing =
                mockk<LedgerAccountPairing>(relaxed = true) {
                    every { binding } returns
                        mockk(relaxed = true) {
                            every { deviceIdentity } returns mockk { every { encoding } returns "tpk0-deadbeef" }
                            every { zip32AccountIndex } returns Zip32AccountIndex.new(4L)
                        }
                }

            dataSource(synchronizer, ledgerAccountBindingProvider)
                .importLedgerAccount(pairing = pairing, birthday = null)

            coVerify(exactly = 1) {
                ledgerAccountBindingProvider.save(importedUuid, "tpk0-deadbeef", 4L)
            }
            coVerify(exactly = 0) { synchronizer.deleteAccount(any()) }
        }

    @Test
    fun deletingALedgerAccountAlsoDropsItsStoredBinding() =
        runBlocking {
            val synchronizer =
                mockk<Synchronizer>(relaxed = true) {
                    every { accountsFlow } returns MutableStateFlow(listOf(account))
                    coEvery { getAccounts() } returns listOf(account)
                    every { walletBalances } returns MutableStateFlow(null)
                    coEvery { deleteAccount(any()) } returns true
                }
            val ledgerAccountBindingProvider =
                mockk<LedgerAccountBindingProvider>(relaxed = true) {
                    every { observe(any()) } returns MutableStateFlow(null)
                }
            val ledger = ledgerAccount()

            dataSource(synchronizer, ledgerAccountBindingProvider).deleteAccount(ledger)

            coVerify(exactly = 1) { ledgerAccountBindingProvider.clear(accountUuid) }
        }

    @Test
    fun aBindingThatCannotBeClearedDoesNotFailAnAlreadyCompletedDeletion() =
        runBlocking {
            val synchronizer =
                mockk<Synchronizer>(relaxed = true) {
                    every { accountsFlow } returns MutableStateFlow(listOf(account))
                    coEvery { getAccounts() } returns listOf(account)
                    every { walletBalances } returns MutableStateFlow(null)
                    coEvery { deleteAccount(any()) } returns true
                }
            val ledgerAccountBindingProvider =
                mockk<LedgerAccountBindingProvider>(relaxed = true) {
                    every { observe(any()) } returns MutableStateFlow(null)
                    coEvery { clear(any()) } throws RuntimeException("keystore unavailable")
                }

            dataSource(synchronizer, ledgerAccountBindingProvider).deleteAccount(ledgerAccount())

            coVerify(exactly = 1) { synchronizer.deleteAccount(accountUuid) }
        }

    @Test
    fun deletingASoftwareAccountNeverTouchesTheLedgerBindingStore() =
        runBlocking {
            val synchronizer =
                mockk<Synchronizer>(relaxed = true) {
                    every { accountsFlow } returns MutableStateFlow(listOf(account))
                    coEvery { getAccounts() } returns listOf(account)
                    every { walletBalances } returns MutableStateFlow(null)
                    coEvery { deleteAccount(any()) } returns true
                }
            val ledgerAccountBindingProvider =
                mockk<LedgerAccountBindingProvider>(relaxed = true) {
                    every { observe(any()) } returns MutableStateFlow(null)
                }
            val zashi =
                ZodlAccount(
                    sdkAccount = account,
                    unifiedAddress = "u",
                    transparentAddress = "t",
                    saplingAddress = "s",
                    orchardBalance = null,
                    saplingBalance = null,
                    ironwoodBalance = null,
                    transparentBalance = null,
                    isSelected = false,
                )

            dataSource(synchronizer, ledgerAccountBindingProvider).deleteAccount(zashi)

            coVerify(exactly = 0) { ledgerAccountBindingProvider.clear(any()) }
        }

    private fun ledgerAccount() =
        LedgerAccount(
            sdkAccount = account,
            unifiedAddress = "u",
            transparentAddress = "t",
            orchardBalance = null,
            ironwoodBalance = null,
            transparentBalance = null,
            isSelected = false,
            deviceIdentity = "tpk0-deadbeef",
            zip32AccountIndex = Zip32AccountIndex.new(0L),
        )

    private fun dataSource(
        synchronizer: Synchronizer,
        ledgerAccountBindingProvider: LedgerAccountBindingProvider,
    ): AccountDataSourceImpl {
        val synchronizerProvider =
            mockk<SynchronizerProvider> {
                every { this@mockk.synchronizer } returns MutableStateFlow(synchronizer)
                coEvery { getSynchronizer() } returns synchronizer
                every { isCurrentSynchronizer(synchronizer) } returns true
            }
        return AccountDataSourceImpl(
            synchronizerProvider = synchronizerProvider,
            selectedAccountUUIDProvider =
                mockk {
                    every { uuid } returns MutableStateFlow(null)
                    coEvery { getUUID() } returns null
                },
            persistableWalletProvider =
                mockk {
                    every { persistableWallet } returns MutableStateFlow(mockk(relaxed = true))
                },
            ledgerAccountBindingProvider = ledgerAccountBindingProvider,
            viewOnlyContent = viewOnlyContent,
            context = mockk(relaxed = true),
        )
    }
}
