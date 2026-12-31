package co.electriccoin.zcash.ui.common.datasource

import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.model.Account
import cash.z.ecc.android.sdk.model.AccountBalance
import cash.z.ecc.android.sdk.model.AccountUuid
import cash.z.ecc.android.sdk.model.TPQBalance
import cash.z.ecc.android.sdk.model.UnifiedAddressRequest
import cash.z.ecc.android.sdk.model.WalletBalance
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.android.sdk.model.Zip32AccountIndex
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.LedgerAccountBindingData
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.model.ownedTotal
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.provider.LedgerAccountBindingProvider
import co.electriccoin.zcash.ui.common.provider.PersistableWalletProvider
import co.electriccoin.zcash.ui.common.provider.SelectedAccountUUIDProvider
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.usecase.EditAccountFixtures
import co.electriccoin.zcash.ui.common.usecase.IsAccountNameTakenUseCase
import co.electriccoin.zcash.ui.common.viewonly.ViewOnlyContent
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/**
 * MOB-1723: a null balances snapshot from the synchronizer must propagate as null through every
 * account's balance fields — never suppressed (a fresh wallet's accounts stay invisible) and never
 * defaulted to zero (a truth claim the wallet hasn't made yet).
 */
class AccountDataSourceImplTest : AccountSourceFixture() {
    private fun zeroBalance() = WalletBalance(Zatoshi(0), Zatoshi(0), Zatoshi(0))

    private fun accountBalance(
        available: Long,
        unshielded: Long,
    ): Map<AccountUuid, AccountBalance> =
        mapOf(
            accountUuid to
                AccountBalance(
                    unshieldedLocked = Zatoshi(0),
                    sapling = zeroBalance(),
                    orchard = zeroBalance().copy(available = Zatoshi(available)),
                    ironwood = zeroBalance(),
                    unshielded = Zatoshi(unshielded),
                )
        )

    @Test
    fun hardwareSelectionRechecksOwnershipEvenBeforeTheNewAccountIsListed() = runBlocking {
        val selected = MutableStateFlow<AccountUuid?>(null)
        val source = dataSource(MutableStateFlow(null), sdkRows = emptyList(), selected = selected)
        assertEquals(false, source.selectImportedAccount(account) { false })
        assertEquals(null, selected.value)
        assertEquals(true, source.selectImportedAccount(account) { true })
        assertEquals(accountUuid, selected.value)
    }

    @Test
    fun ownerRechecksObserveEngineLossAndPreferenceChangesWithoutNewKeyMaterial() = runBlocking {
        val engines = MutableStateFlow<Synchronizer?>(null)
        val versions = MutableStateFlow(0L)
        val source = dataSource(MutableStateFlow(null), engines = engines, versions = versions)
        var received = 0
        withTimeout(5000L) {
            source.selectionChecks.take(3).collect {
                when (++received) {
                    1 -> engines.value = null
                    2 -> versions.value++
                }
            }
        }
        assertEquals(3, received)
    }

    @Test
    fun publicOnlyWalletKeepsPendingFundsOutOfThePaymentLimit() = runBlocking {
        val snapshot = accountBalance(0L, 0L).mapValues {
            it.value.copy(tpq = TPQBalance(spendable = Zatoshi(55), pending = Zatoshi(2)))
        }
        val source = dataSource(MutableStateFlow(snapshot))
        val wallet = withTimeout(5_000) { source.allAccounts.filterNotNull().first().single() }
        assertEquals(Zatoshi(57), wallet.ownedTotal())
        assertEquals(Zatoshi(55), wallet.paymentBalance)
        assertEquals(Zatoshi(0), wallet.spendableShieldedBalance)
        assertEquals(false, wallet.isShieldingAvailable)
    }

    @Test
    fun replacementAndUnavailableSnapshotsDoNotAccumulatePreviousBalances() = runBlocking {
        val walletBalances = MutableStateFlow<Map<AccountUuid, AccountBalance>?>(null)
        val source = dataSource(walletBalances)
        val observed = source.allAccounts.filterNotNull()
        val states = listOf(
            accountBalance(available = 100L, unshielded = 5L) to 105L,
            accountBalance(available = 40L, unshielded = 0L) to 40L,
            null to null,
            accountBalance(available = 40L, unshielded = 0L) to 40L,
            accountBalance(available = 47L, unshielded = 0L) to 47L,
        )

        for ((snapshot, expected) in states) {
            walletBalances.value = snapshot
            val account = withTimeout(5_000) {
                observed.first { accounts -> accounts.single().totalBalance?.value == expected }.single()
            }
            assertEquals(expected, account.totalBalance?.value)
        }
    }

    @Test
    fun nullBalancesMapEmitsAccountWithNullBalancesRatherThanNoEmissionOrZeros() =
        runBlocking {
            val walletBalances = MutableStateFlow<Map<AccountUuid, AccountBalance>?>(null)
            val dataSource = dataSource(walletBalances)

            val accounts = withTimeout(5_000) { dataSource.allAccounts.filterNotNull().first() }

            assertEquals(1, accounts.size)
            val zashiAccount = accounts.single() as ZodlAccount
            assertNull(zashiAccount.unifiedBalance)
            assertNull(zashiAccount.transparentBalance)
            assertNull(zashiAccount.saplingBalance)
            assertNull(zashiAccount.ironwoodBalance)
            assertNull(zashiAccount.totalBalance)
            assertNull(zashiAccount.totalShieldedBalance)
            assertNull(zashiAccount.totalTransparentBalance)
            assertNull(zashiAccount.spendableShieldedBalance)
            assertNull(zashiAccount.pendingShieldedBalance)
            assertNull(zashiAccount.loadedBalances)
            assertNull(zashiAccount.isShieldingAvailable)
            assertNull(zashiAccount.isAllShielded)
            assertNull(zashiAccount.canSpend(Zatoshi(0)))
        }

    @Test
    fun realBalancesSnapshotPopulatesRealValues() =
        runBlocking {
            val walletBalances =
                MutableStateFlow<Map<AccountUuid, AccountBalance>?>(
                    accountBalance(available = 500_000L, unshielded = 250_000L)
                )
            val dataSource = dataSource(walletBalances)

            val accounts = withTimeout(5_000) { dataSource.allAccounts.filterNotNull().first() }

            assertEquals(1, accounts.size)
            val zashiAccount = accounts.single() as ZodlAccount
            val unifiedBalance = zashiAccount.unifiedBalance
            assertNotNull(unifiedBalance)
            assertEquals(Zatoshi(500_000L), unifiedBalance.available)
            assertEquals(Zatoshi(250_000L), zashiAccount.transparentBalance)
            assertEquals(Zatoshi(0), zashiAccount.saplingBalance?.available)
            assertEquals(Zatoshi(0), zashiAccount.ironwoodBalance?.available)
            assertEquals(Zatoshi(750_000L), zashiAccount.totalBalance)
            assertEquals(Zatoshi(500_000L), zashiAccount.spendableShieldedBalance)
        }

    @Test
    fun emptyAccountListDoesNotDependOnEncryptedSelection() = runBlocking {
        val selected = MutableStateFlow<AccountUuid?>(null)
        val source = dataSource(MutableStateFlow(null), sdkRows = emptyList(), selected = selected)
        assertTrue(withTimeout(5000L) { source.allAccounts.filterNotNull().first() }.isEmpty())
        assertEquals(0, selected.subscriptionCount.value)
    }

    @Test
    fun failedAccountReadDeniesSelectionWithoutSwallowingCancellation() = runBlocking<Unit> {
        val engines = MutableStateFlow<Synchronizer?>(null)
        val source = dataSource(MutableStateFlow(null), engines = engines)
        val visible = withTimeout(5000L) { source.allAccounts.filterNotNull().first().single() }
        val engine = checkNotNull(engines.value)
        assertTrue(source.isCommittedSelection(visible))
        coEvery { engine.getAccounts() } throws IllegalStateException()
        assertFalse(source.isCommittedSelection(visible))
        coEvery { engine.getAccounts() } throws kotlinx.coroutines.CancellationException("retired")
        kotlin.test.assertFailsWith<kotlinx.coroutines.CancellationException> {
            source.isCommittedSelection(visible)
        }
    }

    @Test
    fun pendingOrCommittedImportCannotAuthorizeThePreviousVisibleAccount() = runBlocking {
        val committed = MutableStateFlow<AccountUuid?>(accountUuid)
        val versions = MutableStateFlow(0L)
        val engines = MutableStateFlow<Synchronizer?>(null)
        val source = dataSource(MutableStateFlow(null), engines = engines, versions = versions, committed = committed)
        val visible = withTimeout(5000L) { source.allAccounts.filterNotNull().first().single() }
        val permit = assertNotNull(source.confirmSelection(visible))
        versions.value = 1L
        assertFalse(permit.canOperate())
        assertNull(source.confirmSelection(visible))
        val imported = Account.new(AccountUuid.new(ByteArray(16) { 7 }))
        val engine = checkNotNull(engines.value)
        coEvery { engine.getAccounts() } returns listOf(account, imported)
        committed.value = imported.accountUuid
        versions.value = 2L
        assertTrue(visible.isSelected)
        assertNull(source.confirmSelection(visible))
        assertFalse(source.isCommittedSelection(visible))
    }

    @Test
    fun removalRetiresTheReceiverBeforeReplacementAddressesFinish() = runBlocking {
        val removedId = AccountUuid.new(ByteArray(16) { 7 })
        val removed = mockk<Account> {
            every { accountUuid } returns removedId
            every { keySource } returns "ledger"
            every { ufvk } returns null
            every { hdAccountIndex } returns null
        }
        val roster = MutableStateFlow(listOf(account, removed))
        val selected = MutableStateFlow<AccountUuid?>(removedId)
        val blocked = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val source = dataSource(
            MutableStateFlow(null),
            selected = selected,
            roster = roster,
            addressRequests = java.util.concurrent.CopyOnWriteArrayList(),
            beforeAddress = {
                if (it > 2) {
                    blocked.complete(Unit)
                    resume.await()
                }
            },
        )
        try {
            withTimeout(5000L) {
                val previous = source.getSelectedAccount()
                assertEquals(removedId, previous.sdkAccount.accountUuid)
                val owner = assertNotNull(source.confirmSelection(previous))
                roster.value = listOf(account)
                blocked.await()
                val remaining = source.allAccounts.filterNotNull().first { it.size == 1 }.single()
                assertTrue(remaining.isSelected)
                assertEquals(accountUuid, remaining.sdkAccount.accountUuid)
                assertFalse(owner.canOperate())
                assertFalse(source.isCommittedSelection(previous))
                assertTrue(source.isCommittedSelection(remaining))
                kotlinx.coroutines.test.runTest {
                    assertFailsWith<FreshShieldedAddressUnavailableException> { source.requestNextShieldedAddress() }
                }
                resume.complete(Unit)
                source.selectedAccount.filterNotNull().first { it.unifiedAddress == "unified-address-3" }
            }
        } finally {
            resume.complete(Unit)
        }
        Unit
    }

    private fun viewOnlyMember(label: String) = mockk<Account> {
        every { accountUuid } returns AccountUuid.new(ByteArray(16) { 9 })
        every { keySource } returns "view_only"
        every { accountName } returns label
        every { ufvk } returns null
        every { hdAccountIndex } returns null
    }

    @Test
    fun retainedAddressFollowsNameAndBalanceWhileReceiverRefreshStalls() = runBlocking {
        val roster = MutableStateFlow(listOf(viewOnlyMember("Travel")))
        fun funds(value: Long) = accountBalance(value, 0L).mapKeys { roster.value.single().accountUuid }
        val balances = MutableStateFlow<Map<AccountUuid, AccountBalance>?>(funds(500L))
        val resume = CompletableDeferred<Unit>()
        val source = dataSource(
            balances,
            roster = roster,
            beforeAddress = { if (it > 1) resume.await() },
        )
        try {
            withTimeout(5000L) {
                val prior = source.getSelectedAccount()
                roster.value = listOf(viewOnlyMember("Savings"))
                val renamed = source.selectedAccount.first { (it as? ViewOnlyAccount)?.customName == "Savings" }
                assertEquals(prior.unifiedAddress, assertNotNull(renamed).unifiedAddress)
                assertEquals(Zatoshi(500L), renamed.unifiedBalance?.available)
                balances.value = funds(20L)
                source.selectedAccount.first { it?.unifiedBalance?.available == Zatoshi(20L) }
                balances.value = null
                source.selectedAccount.first { it != null && it.unifiedBalance == null }
                assertFalse(IsAccountNameTakenUseCase(source, EditAccountFixtures.context)("Travel"))
            }
        } finally {
            resume.complete(Unit)
        }
    }

    @Test
    fun duplicateCheckIncludesAnUnresolvedViewOnlyNameWithoutWaitingForItsAddress() = runBlocking {
        val loading = viewOnlyMember("Savings")
        val resume = CompletableDeferred<Unit>()
        val source = dataSource(
            MutableStateFlow(null),
            sdkRows = listOf(account, loading),
            beforeReceiver = { if (it.accountUuid == loading.accountUuid) resume.await() },
            addressRequests = java.util.concurrent.CopyOnWriteArrayList(),
        )
        try {
            withTimeout(5000L) {
                val taken = IsAccountNameTakenUseCase(source, EditAccountFixtures.context)
                assertTrue(taken(" savings "))
                assertFalse(taken("Savings", excludingAccountKeyId = loading.accountUuid.toStorageKeyId()))
                assertFalse(taken("Travel"))
                assertNull(source.completeAccounts.first())
            }
        } finally {
            resume.complete(Unit)
        }
    }

    @Test
    fun coldStartKeepsReadyWalletsSelectableWhileTheSavedAccountIsLoading() = runBlocking {
        val loading = mockk<Account> {
            every { accountUuid } returns AccountUuid.new(ByteArray(16) { 7 })
            every { keySource } returns "keystone"
            every { ufvk } returns null
            every { hdAccountIndex } returns null
        }
        val resume = CompletableDeferred<Unit>()
        val source = dataSource(
            MutableStateFlow(null),
            sdkRows = listOf(account, loading),
            selected = MutableStateFlow(loading.accountUuid),
            beforeReceiver = { if (it.accountUuid == loading.accountUuid) resume.await() },
            addressRequests = java.util.concurrent.CopyOnWriteArrayList(),
        )
        try {
            withTimeout(5000L) {
                val ready = source.allAccounts.filterNotNull().first().single()
                assertEquals(accountUuid, ready.sdkAccount.accountUuid)
                assertFalse(ready.isSelected)
                assertFalse(source.isCommittedSelection(ready))
                val hardware = source.membership.filterNotNull().first()
                assertEquals(listOf(accountUuid, loading.accountUuid), hardware.ids)
                assertEquals(hardware.ids, hardware.spendableIds)
                assertTrue(IsAccountNameTakenUseCase(source, EditAccountFixtures.context)("Keystone"))
                assertFalse(hardware.canConnectKeystone)
                assertTrue(hardware.canConnectLedger)
                assertTrue(source.getLedgerAccounts().isEmpty())
                assertNull(source.completeAccounts.first())
                val own = source.resolvedRows(accountUuid.toStorageKeyId()).first()
                assertEquals(accountUuid, own.single().sdkAccount.accountUuid)
                assertTrue(source.resolvedRows("removed").first().isEmpty())
                val pending = async(start = CoroutineStart.UNDISPATCHED) {
                    source.resolvedRows(loading.accountUuid.toStorageKeyId()).first()
                }
                assertFalse(pending.isCompleted)
                resume.complete(Unit)
                assertTrue(pending.await().any { it.sdkAccount.accountUuid == loading.accountUuid })
                val active = source.getAllAccounts().single { it.isSelected }
                assertEquals(loading.accountUuid, active.sdkAccount.accountUuid)
            }
        } finally {
            resume.complete(Unit)
        }
    }

    @Test
    fun pendingImportKeepsExistingAccountsAvailableWithoutFakingACompleteList() = runBlocking {
        val imported = Account.new(AccountUuid.new(ByteArray(16) { 7 }))
        val roster = MutableStateFlow(listOf(account))
        val selected = MutableStateFlow<AccountUuid?>(accountUuid)
        val resume = CompletableDeferred<Unit>()
        val source = dataSource(
            MutableStateFlow(null),
            selected = selected,
            roster = roster,
            addressRequests = java.util.concurrent.CopyOnWriteArrayList(),
            beforeAddress = { if (it > 1) resume.await() },
        )
        try {
            withTimeout(5000L) {
                assertEquals(accountUuid, source.getAllAccounts().single().sdkAccount.accountUuid)
                roster.value = listOf(account, imported)
                source.completeAccounts.first { it == null }
                val complete = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { source.getAllAccounts() }
                val rows = source.allAccounts.filterNotNull()
                assertEquals(accountUuid, rows.first().single { it.isSelected }.sdkAccount.accountUuid)
                selected.value = imported.accountUuid
                rows.first { !it.single().isSelected }
                selected.value = accountUuid
                rows.first { it.single().isSelected }
                assertFalse(complete.isCompleted)
                resume.complete(Unit)
                assertEquals(2, complete.await().size)
            }
        } finally {
            resume.complete(Unit)
        }
    }

    @Test
    fun onePreferenceObserverSelectsAcrossSoftwareAndLedgerTogether() = runBlocking {
        val hardware = AccountUuid.new(ByteArray(16) { 7 })
        val ledger = mockk<Account> {
            every { accountUuid } returns hardware
            every { keySource } returns "ledger"
            every { ufvk } returns null
            every { hdAccountIndex } returns null
        }
        val resumeLedger = CompletableDeferred<Unit>()
        val selected = MutableStateFlow<AccountUuid?>(null)
        val source = dataSource(
            MutableStateFlow(null),
            beforeReceiver = { if (it.accountUuid == hardware) resumeLedger.await() },
            sdkRows = listOf(account, ledger),
            selected = selected,
            addressRequests = java.util.concurrent.CopyOnWriteArrayList(),
        )
        withTimeout(5000L) {
            val rows = source.allAccounts.filterNotNull()
            rows.first { it.size == 1 }
            val pairing = async(start = CoroutineStart.UNDISPATCHED) { source.getLedgerAccounts() }
            assertFalse(pairing.isCompleted)
            resumeLedger.complete(Unit)
            assertEquals(hardware, pairing.await().single().sdkAccount.accountUuid)
            val software = rows.first { it.size == 2 }.single { it.isSelected }
            assertEquals(accountUuid, software.sdkAccount.accountUuid)
            assertEquals(1, selected.subscriptionCount.value)
            selected.value = hardware
            val paired = rows.first { list -> list.single { it.isSelected } is LedgerAccount }
            assertTrue(source.isCommittedSelection(paired.single { it.isSelected }))
            assertFalse(source.isCommittedSelection(software))
            selected.value = AccountUuid.new(ByteArray(16) { 9 })
            rows.first { list -> list.single { it.isSelected } is ZodlAccount }
            assertTrue(source.isCommittedSelection(software))
        }
    }

    @Test
    fun ledgerKeySourceMapsToLedgerAccountCarryingItsStoredBinding() =
        runBlocking {
            val ledgerAccount =
                mockk<Account> {
                    every { accountUuid } returns this@AccountDataSourceImplTest.accountUuid
                    every { keySource } returns "ledger"
                    every { ufvk } returns null
                    every { hdAccountIndex } returns null
                }
            val dataSource =
                dataSource(
                    walletBalances =
                        MutableStateFlow(accountBalance(available = 100L, unshielded = 0L)),
                    sdkAccount = ledgerAccount,
                    ledgerBinding =
                        LedgerAccountBindingData(
                            deviceIdentityEncoding = "tpk0-deadbeef",
                            zip32AccountIndex = Zip32AccountIndex.new(3L),
                        ),
                )

            val accounts = withTimeout(5_000) { dataSource.allAccounts.filterNotNull().first() }

            val account = accounts.single() as LedgerAccount
            assertEquals("tpk0-deadbeef", account.deviceIdentity)
            assertEquals(Zip32AccountIndex.new(3L), account.hdAccountIndex)
            assertNull(account.saplingAddress)
            assertNull(account.saplingBalance)
            assertEquals(Zatoshi(100L), account.spendableShieldedBalance)
        }

    @Test
    fun ledgerAccountWithoutStoredBindingStillDisplaysButHasNoIndex() =
        runBlocking {
            val ledgerAccount =
                mockk<Account> {
                    every { accountUuid } returns this@AccountDataSourceImplTest.accountUuid
                    every { keySource } returns "ledger"
                    every { ufvk } returns null
                    every { hdAccountIndex } returns null
                }
            val dataSource =
                dataSource(
                    walletBalances = MutableStateFlow(null),
                    sdkAccount = ledgerAccount,
                    ledgerBinding = null,
                )

            val accounts = withTimeout(5_000) { dataSource.allAccounts.filterNotNull().first() }

            val account = accounts.single() as LedgerAccount
            assertNull(account.deviceIdentity)
            assertNull(account.zip32AccountIndex)
            assertNull(account.hdAccountIndex)
            assertFalse(account.isBound)
        }
}

class AccountAddressRotationTest : AccountSourceFixture() {
    @Test
    fun receiveCanReadTheRotatedAddressAsSoonAsTheRequestReturns() = runBlocking {
        val source = dataSource(MutableStateFlow(null))
        withTimeout(5000L) {
            assertEquals("unified-address-1", source.getSelectedAccount().unifiedAddress)
            // Read inline on reply, without an extra dispatcher hop for account publication.
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Unconfined) {
                val rotated = source.requestNextShieldedAddress()
                assertEquals("unified-address-2", rotated)
                assertEquals(rotated, source.allAccounts.value?.single()?.unifiedAddress)
            }
        }
    }

    @Test
    fun receiveWaitsForItsOwnRotationBehindAnIncomingQuote() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val proceed = CompletableDeferred<Unit>()
        val source = dataSource(MutableStateFlow(null), beforeAddress = {
            if (it == 2) {
                started.complete(Unit)
                proceed.await()
            }
        })
        withTimeout(5000L) {
            source.getSelectedAccount()
            val quote = async { source.requestNextShieldedAddress(requireFresh = true) }
            started.await()
            val receive = async(kotlinx.coroutines.Dispatchers.Unconfined) {
                val address = source.requestNextShieldedAddress()
                assertEquals("unified-address-3", address)
                assertEquals(address, source.allAccounts.value?.single()?.unifiedAddress)
            }
            proceed.complete(Unit)
            assertEquals("unified-address-2", quote.await())
            receive.await()
        }
    }

    @Test
    fun repeatedAddressIsUnavailableForBothReceiveAndQuotesUntilTheSdkRotates() = runBlocking {
        val source = dataSource(MutableStateFlow(null), addressAt = { if (it <= 3) "same" else "next" })
        withTimeout(5000L) {
            assertEquals("same", source.getSelectedAccount().unifiedAddress)
            for (fresh in listOf(false, true)) {
                assertFailsWith<FreshShieldedAddressUnavailableException> {
                    source.requestNextShieldedAddress(fresh)
                }
            }
            assertEquals("next", source.requestNextShieldedAddress())
        }
    }

    @Test
    fun stalledDerivationBoundsQueuedRequestsAndDiscardsLateWork() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val source = dataSource(MutableStateFlow(null), beforeAddress = {
            if (it == 2) {
                entered.complete(Unit)
                resume.await()
            }
        })
        withTimeout(5000L) { source.getSelectedAccount() }
        val first = launch { source.requestNextShieldedAddress() }
        try {
            withTimeout(5000L) { entered.await() }
            first.cancelAndJoin()
            kotlinx.coroutines.test.runTest {
                assertFailsWith<FreshShieldedAddressUnavailableException> {
                    source.requestNextShieldedAddress(requireFresh = true)
                }
                assertFailsWith<FreshShieldedAddressUnavailableException> { source.requestNextShieldedAddress() }
            }
        } finally {
            resume.complete(Unit)
        }
        assertEquals("unified-address-3", withTimeout(5000L) { source.requestNextShieldedAddress(true) })
    }

    @Test
    fun detachedWalletRejectsBothRequestsWithoutHoldingUpTheNextAddress() = runBlocking {
        val engines = MutableStateFlow<Synchronizer?>(null)
        val roster = MutableStateFlow(listOf(account))
        val source = dataSource(MutableStateFlow(null), roster = roster, engines = engines)
        withTimeout(5000L) {
            val engine = checkNotNull(engines.value)
            val wallet = source.getSelectedAccount()
            engines.value = null
            roster.subscriptionCount.first { it == 0 }
            assertEquals(wallet.unifiedAddress, source.getSelectedAccount().unifiedAddress)
            for (fresh in listOf(false, true)) {
                val failure = assertFailsWith<kotlinx.coroutines.CancellationException> {
                    source.requestNextShieldedAddress(fresh)
                }
                assertEquals("Wallet reconnecting", failure.message)
            }
            engines.value = engine
            source.allAccounts.filterNotNull().first { it.single().unifiedAddress == "unified-address-2" }
            assertEquals("unified-address-3", source.requestNextShieldedAddress())
        }
    }

    @Test
    fun resetDuringInitialAddressDerivationKeepsTheRetiringRowHidden() = runBlocking {
        val engines = MutableStateFlow<Synchronizer?>(null)
        val roster = MutableStateFlow(listOf(account))
        val retiring = MutableStateFlow(false)
        val started = CompletableDeferred<Unit>()
        val source = dataSource(
            MutableStateFlow(null),
            engines = engines,
            roster = roster,
            retiring = retiring,
            beforeAddress = {
                if (it == 1) {
                    retiring.value = true
                    started.complete(Unit)
                }
            },
        )
        withTimeout(5000L) {
            started.await()
            assertNull(kotlinx.coroutines.withTimeoutOrNull(300L) { source.getSelectedAccount() })
            val engine = checkNotNull(engines.value)
            engines.value = null
            roster.subscriptionCount.first { it == 0 }
            retiring.value = false
            engines.value = engine
            assertEquals("unified-address-2", source.getSelectedAccount().unifiedAddress)
        }
    }

    @Test
    fun resetDuringDerivationCannotPublishOrReturnARetiringEnginesAddress() = runBlocking {
        val retiring = MutableStateFlow(false)
        val requests = mutableListOf<UnifiedAddressRequest>()
        val source = dataSource(
            MutableStateFlow(null),
            retiring = retiring,
            addressRequests = requests,
            beforeAddress = { if (it == 2) retiring.value = true },
        )
        withTimeout(5000L) {
            val wallet = source.getSelectedAccount()
            assertEquals("unified-address-1", wallet.unifiedAddress)
            assertFailsWith<kotlinx.coroutines.CancellationException> { source.requestNextShieldedAddress(true) }
            assertFailsWith<kotlinx.coroutines.CancellationException> { source.requestNextShieldedAddress(false) }
            assertEquals(2, requests.size)
            assertEquals(wallet.unifiedAddress, source.getSelectedAccount().unifiedAddress)
        }
    }

    @Test
    fun reselectionDuringDerivationCannotPublishAnOldAddress() = runBlocking {
        val revisions = MutableStateFlow(0L)
        val source = dataSource(MutableStateFlow(null), versions = revisions, beforeAddress = {
            if (it == 2) revisions.value += 2
        })
        withTimeout(5000L) {
            source.getSelectedAccount()
            assertFailsWith<kotlinx.coroutines.CancellationException> { source.requestNextShieldedAddress(true) }
            assertEquals("unified-address-1", source.getSelectedAccount().unifiedAddress)
            assertEquals("unified-address-3", source.requestNextShieldedAddress(true))
        }
    }

    @Test
    fun expiredQuoteCannotRotateAnAddress() = runBlocking {
        val requests = mutableListOf<UnifiedAddressRequest>()
        val source = dataSource(MutableStateFlow(null), addressRequests = requests)
        val wallet = withTimeout(5_000) { source.allAccounts.filterNotNull().first().single() }
        val owner = PaymentDraftOwner(wallet, "quote") { false }
        assertFailsWith<kotlinx.coroutines.CancellationException> {
            kotlinx.coroutines.withContext(owner) { source.requestNextShieldedAddress(requireFresh = true) }
        }
        assertEquals(listOf<UnifiedAddressRequest>(UnifiedAddressRequest.Orchard), requests)
    }

    @Test
    fun softwareWalletIssuesOrchardAddressesAndKeepsLegacySaplingAccess() = runBlocking {
        val requests = mutableListOf<UnifiedAddressRequest>()
        val source = dataSource(MutableStateFlow(null), addressRequests = requests)
        val wallet = withTimeout(5_000) { source.allAccounts.filterNotNull().first().single() }
        assertEquals("sapling-address", wallet.saplingAddress)
        assertEquals("unified-address-1", wallet.unifiedAddress)
        assertEquals("unified-address-2", source.requestNextShieldedAddress(requireFresh = true))
        withTimeout(5_000) {
            source.allAccounts.filterNotNull().first { it.single().unifiedAddress == "unified-address-2" }
        }
        assertEquals(List<UnifiedAddressRequest>(2) { UnifiedAddressRequest.Orchard }, requests)
    }
}

abstract class AccountSourceFixture {
    protected val accountUuid = AccountUuid.new(ByteArray(16) { it.toByte() })
    protected val account = Account.new(accountUuid)

    private val viewOnlyContent = mockk<ViewOnlyContent>(relaxed = true)

    protected fun dataSource(
        walletBalances: MutableStateFlow<Map<AccountUuid, AccountBalance>?>,
        sdkAccount: Account = account,
        sdkRows: List<Account> = listOf(sdkAccount),
        selected: MutableStateFlow<AccountUuid?> = MutableStateFlow(null),
        ledgerBinding: LedgerAccountBindingData? = null,
        addressRequests: MutableList<UnifiedAddressRequest> = mutableListOf(),
        beforeAddress: suspend (Int) -> Unit = {},
        addressAt: (Int) -> String = { "unified-address-$it" },
        beforeReceiver: suspend (Account) -> Unit = {},
        engines: MutableStateFlow<Synchronizer?> = MutableStateFlow(null),
        versions: MutableStateFlow<Long> = MutableStateFlow(0L),
        committed: MutableStateFlow<AccountUuid?> = selected,
        roster: MutableStateFlow<List<Account>> = MutableStateFlow(sdkRows),
        retiring: MutableStateFlow<Boolean> = MutableStateFlow(false),
    ): AccountDataSourceImpl {
        val synchronizer =
            mockk<Synchronizer> {
                every { accountsFlow } returns roster
                coEvery { getAccounts() } answers { roster.value }
                every { this@mockk.walletBalances } returns walletBalances
                every { supportsTPQSpending } returns true
                coEvery { getCustomUnifiedAddress(any(), capture(addressRequests)) } coAnswers {
                    beforeReceiver(firstArg())
                    beforeAddress(addressRequests.size)
                    addressAt(addressRequests.size)
                }
                coEvery { getTransparentAddress(any()) } returns "transparent-address"
                coEvery { getSaplingAddress(any()) } returns "sapling-address"
            }
        engines.value = synchronizer
        val synchronizerProvider =
            mockk<SynchronizerProvider> {
                every { this@mockk.synchronizer } returns engines
                every { isCurrentSynchronizer(any()) } answers {
                    !retiring.value && firstArg<Synchronizer>() === engines.value
                }
            }
        val selectedAccountUUIDProvider =
            mockk<SelectedAccountUUIDProvider> {
                every { uuid } returns selected
                coEvery { getUUID() } answers { committed.value }
                every { selectionWritePending } answers { versions.value % 2L != 0L }
                coEvery { setUUIDIfAllowed(any(), any()) } answers {
                    if (secondArg<() -> Boolean>().invoke()) {
                        selected.value = firstArg()
                        versions.value
                    } else {
                        null
                    }
                }
                every { revisions } returns versions
                every { revision } answers { versions.value }
            }
        val persistableWalletProvider =
            mockk<PersistableWalletProvider> {
                every { persistableWallet } returns MutableStateFlow(mockk(relaxed = true))
            }
        val ledgerAccountBindingProvider =
            mockk<LedgerAccountBindingProvider> {
                every { observe(any()) } returns MutableStateFlow(ledgerBinding)
            }
        return AccountDataSourceImpl(
            synchronizerProvider = synchronizerProvider,
            selectedAccountUUIDProvider = selectedAccountUUIDProvider,
            persistableWalletProvider = persistableWalletProvider,
            ledgerAccountBindingProvider = ledgerAccountBindingProvider,
            viewOnlyContent = viewOnlyContent,
            context = mockk(relaxed = true),
        )
    }
}
