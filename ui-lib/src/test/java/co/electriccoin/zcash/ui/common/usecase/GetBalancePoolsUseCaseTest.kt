package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.model.Account
import cash.z.ecc.android.sdk.model.AccountBalance
import cash.z.ecc.android.sdk.model.AccountUuid
import cash.z.ecc.android.sdk.model.TPQBalance
import cash.z.ecc.android.sdk.model.WalletBalance
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.provider.PersistableWalletProvider
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * MOB-1723 regression: [co.electriccoin.zcash.ui.common.provider.retainWhileWalletExists] must be
 * scoped per selected account (via `flatMapLatest`), not span the whole account x balances combine —
 * otherwise switching to an account whose entry is missing from the balances map resurrects the
 * PREVIOUS account's retained balances instead of correctly reporting "not loaded yet".
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GetBalancePoolsUseCaseTest {
    private val accountAUuid = AccountUuid.new(ByteArray(16) { it.toByte() })
    private val accountBUuid = AccountUuid.new(ByteArray(16) { (it + 1).toByte() })

    private fun zeroBalance() = WalletBalance(Zatoshi(0), Zatoshi(0), Zatoshi(0))

    private fun account(uuid: AccountUuid): ZodlAccount =
        ZodlAccount(
            sdkAccount = Account.new(uuid),
            unifiedAddress = "unified-$uuid",
            transparentAddress = "transparent-$uuid",
            saplingAddress = "sapling-$uuid",
            orchardBalance = null,
            saplingBalance = null,
            ironwoodBalance = null,
            transparentBalance = null,
            isSelected = true,
        )

    @Test
    fun lockedAndUnsupportedPublicFundsStayOutOfPaymentLimits() {
        val locked = account(accountAUuid).copy(
            orchardBalance = zeroBalance().copy(locked = Zatoshi(10)),
            ironwoodBalance = zeroBalance(),
            saplingBalance = zeroBalance(),
            transparentBalance = Zatoshi(0),
            pqBalance = TPQBalance(Zatoshi(55), Zatoshi(2)),
        )
        assertEquals(Zatoshi(0), locked.spendableShieldedBalance)
        assertEquals(Zatoshi(0), locked.totalTransparentBalance)
        assertEquals(false, locked.canSpend(Zatoshi(1)))
        val onlyLocked = locked.copy(pqBalance = null)
        assertEquals(false, onlyLocked.isAllShielded)
        assertEquals(Zatoshi(10), onlyLocked.loadedBalances?.locked)
        assertEquals(Zatoshi(0), onlyLocked.paymentBalance)
        val enabled = locked.copy(supportsPq = true)
        assertEquals(Zatoshi(55), enabled.paymentBalance)
        assertEquals(true, enabled.canSpend(Zatoshi(55)))
        assertEquals(false, enabled.canSpend(Zatoshi(56)))
        assertEquals(false, enabled.isShieldingAvailable)
        assertEquals(false, enabled.isAllShielded)
    }

    private fun balancesFor(
        uuid: AccountUuid,
        available: Long,
        tpq: TPQBalance = TPQBalance.ZERO,
    ): Map<AccountUuid, AccountBalance> =
        mapOf(
            uuid to
                AccountBalance(
                    unshieldedLocked = Zatoshi(0),
                    sapling = zeroBalance(),
                    orchard = zeroBalance().copy(available = Zatoshi(available)),
                    ironwood = zeroBalance(),
                    unshielded = Zatoshi(0),
                    tpq = tpq,
                )
        )

    @Test
    fun switchingToAccountMissingFromBalancesMapEmitsNullNotThePreviousAccountsBalances() =
        runTest {
            val selectedAccount = MutableStateFlow<WalletAccount?>(account(accountAUuid))
            val walletBalances =
                MutableStateFlow<Map<AccountUuid, AccountBalance>?>(
                    balancesFor(accountAUuid, 500_000L, TPQBalance(Zatoshi(300L), Zatoshi(20L)))
                )
            val synchronizer = mockk<Synchronizer> { every { this@mockk.walletBalances } returns walletBalances }
            val synchronizerProvider =
                mockk<SynchronizerProvider> { every { this@mockk.synchronizer } returns MutableStateFlow(synchronizer) }
            val accountDataSource =
                mockk<AccountDataSource> { every { this@mockk.selectedAccount } returns selectedAccount }
            val persistableWalletProvider =
                mockk<PersistableWalletProvider> {
                    every { persistableWallet } returns MutableStateFlow(mockk(relaxed = true))
                }

            val useCase =
                GetBalancePoolsUseCase(
                    synchronizerProvider = synchronizerProvider,
                    accountDataSource = accountDataSource,
                    persistableWalletProvider = persistableWalletProvider,
                )

            val emissions = mutableListOf<BalancePools?>()
            val job = launch { useCase.observe().collect { emissions += it } }
            advanceUntilIdle()

            assertEquals(Zatoshi(500_000L), emissions.last()?.orchard, "account A's balance should be visible")

            val first = checkNotNull(emissions.last())
            assertEquals(accountAUuid, first.owner)
            assertEquals(Zatoshi(500_320L), first.total)
            assertEquals(Zatoshi(500_000L), first.standardTotal)
            assertEquals(Zatoshi(0), first.transparent)
            assertEquals(Zatoshi(320L), first.pqTransparent)

            val original = checkNotNull(walletBalances.value).getValue(accountAUuid)
            walletBalances.value = mapOf(
                accountAUuid to original.copy(
                    orchard = original.orchard.copy(locked = Zatoshi(11)),
                    sapling = original.sapling.copy(locked = Zatoshi(12)),
                    ironwood = original.ironwood.copy(locked = Zatoshi(13)),
                    unshielded = Zatoshi(100),
                    unshieldedLocked = Zatoshi(14)
                )
            )
            advanceUntilIdle()
            assertEquals(Zatoshi(50), emissions.last()?.locked)
            assertEquals(Zatoshi(500_456), emissions.last()?.total)
            assertEquals(false, emissions.last()?.viewOnly)
            walletBalances.value = mapOf(accountAUuid to original.copy(unshieldedLocked = null))
            advanceUntilIdle()
            assertEquals(Zatoshi(0), emissions.last()?.locked)
            selectedAccount.value = mockk<WalletAccount> {
                every { sdkAccount } returns Account.new(accountAUuid)
                every { isSpendable } returns false
            }
            advanceUntilIdle()
            assertEquals(true, emissions.last()?.viewOnly)
            selectedAccount.value = account(accountBUuid)
            advanceUntilIdle()

            assertNull(
                emissions.last(),
                "switching to account B, missing from the balances map, must emit null, not account A's balance",
            )

            walletBalances.value = balancesFor(accountBUuid, 100L)
            advanceUntilIdle()
            assertEquals(accountBUuid, emissions.last()?.owner)
            assertEquals(Zatoshi(100L), emissions.last()?.total)
            assertEquals(Zatoshi(0), emissions.last()?.locked)
            assertEquals(false, emissions.last()?.viewOnly)
            assertEquals(Zatoshi(0), emissions.last()?.pqTransparent)
            job.cancelAndJoin()
        }
}
