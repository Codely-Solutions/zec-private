package co.electriccoin.zcash.ui.screen.balances.spendable

import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.LoadedAccountBalances
import co.electriccoin.zcash.ui.common.model.SHIELDING_THRESHOLD_ZATOSHI
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.usecase.ShieldFundsUseCase
import co.electriccoin.zcash.ui.design.util.stringRes
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Shielding is a spend, so the spendable-balance sheet offers it only to an account with spend authority: a view-only
 * account with transparent funds sees neither the shield button nor the shielding paragraph, and gets the plain "OK".
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SpendableBalanceVMTest {
    private val mainDispatcher = UnconfinedTestDispatcher()

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun spendableAccountIsOfferedShielding() =
        runTest {
            val state = stateFor(account(isSpendable = true))

            val shieldButton = assertNotNull(state.shieldButton)
            assertEquals(TRANSPARENT, shieldButton.amount)
            assertEquals(
                stringRes(R.string.balances_infoShielding, co.electriccoin.zcash.ui.util.CURRENCY_TICKER),
                state.message,
            )
            assertEquals(stringRes(co.electriccoin.zcash.ui.design.R.string.balances_dismiss), state.positive.text)
        }

    @Test
    fun syncingKeepsTheAmountVisibleAndDisablesShielding() =
        runTest {
            val state = stateFor(account(isSpendable = true), syncing = true)
            val button = assertNotNull(state.shieldButton)
            assertEquals(TRANSPARENT, button.amount)
            assertEquals(false, button.isEnabled)
            assertEquals(stringRes(co.electriccoin.zcash.ui.R.string.private_shield_after_sync), state.message)
        }

    @Test
    fun viewOnlyAccountIsNotOfferedShielding() =
        runTest {
            val state = stateFor(account(isSpendable = false))

            assertNull(state.shieldButton)
            assertEquals(stringRes(R.string.balance_spending_unavailable), state.message)
            assertEquals(emptyList(), state.rows)
            assertEquals(stringRes(co.electriccoin.zcash.ui.design.R.string.general_ok), state.positive.text)
        }

    @Test
    fun sdkPendingBalanceIsShownWithoutRecoveredTransactionHistory() =
        runTest {
            val balances = BALANCES.copy(
                totalBalance = Zatoshi(1_200_000),
                totalShieldedBalance = Zatoshi(1_200_000),
                pendingShieldedBalance = Zatoshi(200_000),
                isShieldingAvailable = false,
                totalTransparentBalance = Zatoshi(0),
                shieldableBalance = Zatoshi(0)
            )
            val state = stateFor(account(isSpendable = true, balances = balances))
            assertEquals(stringRes(R.string.private_balance_pending_confirmations), state.message)
            assertEquals(2, state.rows.size)
            assertEquals(stringRes(R.string.balances_pending), state.rows[1].title)
            assertEquals(stringRes(Zatoshi(200_000)), state.rows[1].value)
        }

    @Test
    fun unavailableShieldedBalanceDoesNotInferSyncingOrPendingCause() =
        runTest {
            val balances = BALANCES.copy(
                totalBalance = Zatoshi(1_200_000),
                totalShieldedBalance = Zatoshi(1_200_000),
                isShieldingAvailable = false,
                totalTransparentBalance = Zatoshi(0),
                shieldableBalance = Zatoshi(0)
            )
            val state = stateFor(account(isSpendable = true, balances = balances))
            assertEquals(stringRes(R.string.private_balance_not_yet_spendable), state.message)
            assertEquals(2, state.rows.size)
            assertEquals(stringRes(R.string.private_balance_unavailable_row), state.rows[1].title)
            assertEquals(stringRes(Zatoshi(200_000)), state.rows[1].value)
        }

    @Test
    fun unshieldableTransparentRemainderIsDescribedAsUnshielded() =
        runTest {
            val balances = BALANCES.copy(
                isAllShielded = true,
                totalBalance = Zatoshi(1_000_001),
                totalTransparentBalance = Zatoshi(1),
                shieldableBalance = Zatoshi(1),
                isShieldingAvailable = false
            )
            val state = stateFor(account(isSpendable = true, balances = balances))
            assertEquals(stringRes(R.string.private_balance_transparent_remainder), state.message)
            assertEquals(2, state.rows.size)
            assertEquals(stringRes(R.string.private_balance_transparent_row), state.rows[1].title)
            assertEquals(stringRes(Zatoshi(1)), state.rows[1].value)
            assertEquals(
                stringRes(R.string.private_balance_transparent_help, stringRes(Zatoshi(SHIELDING_THRESHOLD_ZATOSHI))),
                state.rows[1].info
            )
        }

    @Test
    fun transparentLockDoesNotOverlapTheAmountOfferedForShielding() = runTest {
        val balances = BALANCES.copy(
            transparentLocked = Zatoshi(100_000),
            shieldableBalance = Zatoshi(400_000)
        )
        val state = stateFor(account(true, balances))
        assertEquals(stringRes(Zatoshi(400_000)), state.rows[1].value)
        assertEquals(stringRes(R.string.balance_transparent_locked), state.rows[2].title)
        assertEquals(stringRes(Zatoshi(100_000)), state.rows[2].value)
        assertEquals(Zatoshi(400_000), state.shieldButton?.amount)
        val allLocked = balances.copy(
            transparentLocked = TRANSPARENT, shieldableBalance = Zatoshi(0), isShieldingAvailable = false
        )
        val blocked = stateFor(account(true, allLocked))
        assertEquals(2, blocked.rows.size)
        assertEquals(stringRes(TRANSPARENT), blocked.rows.last().value)
        assertNull(blocked.shieldButton)
    }

    @Test
    fun lockedNotesAreListedSeparately() = runTest {
        val state = stateFor(account(true, BALANCES.copy(locked = Zatoshi(13))))
        val row = state.rows.single { it.title == stringRes(R.string.private_locked_funds) }
        assertEquals(stringRes(Zatoshi(13)), row.value)
    }

    @Test
    fun pendingOnlyPublicBalanceExplainsTheEntireUnavailableAmount() = runTest {
        val zero = Zatoshi(0)
        val balances = BALANCES.copy(
            totalBalance = zero,
            totalShieldedBalance = zero,
            spendableShieldedBalance = zero,
            totalTransparentBalance = zero,
            shieldableBalance = zero,
            isShieldingAvailable = false,
            pqTotal = Zatoshi(100_000_000),
        )
        val state = stateFor(account(true, balances))
        val row = state.rows.single { it.title == stringRes(R.string.private_pq_unavailable) }
        assertEquals(stringRes(balances.pqTotal), row.value)
        assertEquals(stringRes(R.string.private_pq_unavailable_help), row.info)
        assertEquals(null, state.shieldButton)
    }

    @Test
    fun publicCoinsAreShownSeparatelyAndNeverAddedToTheShieldingOffer() = runTest {
        val balances = BALANCES.copy(spendablePq = Zatoshi(5), pqTotal = Zatoshi(9))
        val state = stateFor(account(true, balances))
        assertEquals(stringRes(Zatoshi(5)), state.rows[1].value)
        assertEquals(stringRes(Zatoshi(4)), state.rows[2].value)
        assertEquals(TRANSPARENT, state.shieldButton?.amount)
    }

    @Test
    fun clearedAccountRemovesTheOpenBalanceSheetContents() = runTest {
        val selected = MutableStateFlow<WalletAccount?>(account(isSpendable = true))
        val vm = SpendableBalanceVM(
            accountDataSource = mockk { every { selectedAccount } returns selected },
            navigationRouter = mockk(relaxed = true),
            shieldFunds = mockk(relaxed = true),
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect {} }
        assertNotNull(vm.state.value)
        selected.value = null
        assertNull(vm.state.value)
    }

    private fun TestScope.stateFor(account: WalletAccount, syncing: Boolean = false): SpendableBalanceState {
        val accountDataSource =
            mockk<AccountDataSource> {
                every { selectedAccount } returns MutableStateFlow(account)
                every { allAccounts } returns MutableStateFlow(listOf(account))
            }
        val vm =
            SpendableBalanceVM(
                accountDataSource = accountDataSource,
                navigationRouter = mockk<NavigationRouter>(relaxed = true),
                shieldFunds = mockk<ShieldFundsUseCase>(relaxed = true)
            )
        vm.shieldVisit.value = co.electriccoin.zcash.ui.screen.home.shieldfunds.ShieldVisit(syncing) { true }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect {} }
        return checkNotNull(vm.state.value)
    }

    private fun account(isSpendable: Boolean, balances: LoadedAccountBalances = BALANCES): WalletAccount =
        mockk(relaxed = true) {
            every { isSelected } returns true
            every { this@mockk.isSpendable } returns isSpendable
            every { loadedBalances } returns balances
        }

    private companion object {
        val TRANSPARENT = Zatoshi(500_000)
        val SHIELDED = Zatoshi(1_000_000)

        /** Fully synced shielded funds plus shieldable transparent funds, so only the account decides the offer. */
        val BALANCES =
            LoadedAccountBalances(
                isAllShielded = false,
                totalBalance = SHIELDED + TRANSPARENT,
                totalShieldedBalance = SHIELDED,
                totalTransparentBalance = TRANSPARENT,
                spendableShieldedBalance = SHIELDED,
                pendingShieldedBalance = Zatoshi(0),
                isShieldingAvailable = true,
                shieldableBalance = TRANSPARENT,
            )
    }
}
