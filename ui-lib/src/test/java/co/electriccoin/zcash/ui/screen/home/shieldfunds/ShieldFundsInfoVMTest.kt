package co.electriccoin.zcash.ui.screen.home.shieldfunds

import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.provider.ShieldFundsInfoProvider
import co.electriccoin.zcash.ui.common.usecase.EditAccountFixtures
import co.electriccoin.zcash.ui.common.usecase.GetSelectedWalletAccountUseCase
import co.electriccoin.zcash.ui.common.usecase.ShieldFundsUseCase
import co.electriccoin.zcash.ui.design.util.stringRes
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ShieldFundsInfoVMTest {
    @Test
    fun unknownBalanceHasItsOwnLabelAndOnlyEligibleBalanceEnablesShielding() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val wallet = EditAccountFixtures.zodl()
            val selected = MutableStateFlow<WalletAccount?>(wallet)
            val accounts = mockk<AccountDataSource> { every { selectedAccount } returns selected }
            val info = mockk<ShieldFundsInfoProvider> {
                every { observe() } returns MutableStateFlow(true)
                coEvery { flip() } throws IOException("unwritable fixture preference")
            }
            val eligible = wallet.copy(transparentBalance = Zatoshi(200_000))
            val shield = mockk<ShieldFundsUseCase> {
                every { confirm(eligible, true, "shield-info", any(), any(), any()) } returns {}
            }
            val vm = ShieldFundsInfoVM(GetSelectedWalletAccountUseCase(accounts), info, mockk(), shield, "shield-info")
            val collecting = backgroundScope.launch(dispatcher) { vm.state.collect {} }

            try {
                val unavailable = stringRes(R.string.shield_balance_unavailable)
                val before = assertNotNull(vm.state.value)
                assertEquals(unavailable, before.subtitle)
                assertFalse(before.primaryButton.isEnabled)

                selected.value = wallet.copy(transparentBalance = Zatoshi(0))
                val empty = assertNotNull(vm.state.value)
                assertNotEquals(unavailable, empty.subtitle)
                assertFalse(empty.primaryButton.isEnabled)

                selected.value = eligible
                assertTrue(assertNotNull(vm.state.value).primaryButton.isEnabled)
                assertNotNull(vm.state.value?.checkbox).onClick()
                coVerify(exactly = 1) { info.flip() }
                assertFalse(assertNotNull(vm.state.value?.checkbox).isChecked)
            } finally {
                collecting.cancelAndJoin()
                vm.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun unreadableOptOutLeavesShieldingConfirmationAndCloseAvailable() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val wallet = EditAccountFixtures.zodl().copy(transparentBalance = Zatoshi(200_000))
            val accounts = mockk<AccountDataSource> {
                every { selectedAccount } returns MutableStateFlow(wallet)
            }
            val info = mockk<ShieldFundsInfoProvider> {
                every { observe() } returns flow { throw IOException("unreadable fixture preference") }
            }
            var confirms = 0
            val shield = mockk<ShieldFundsUseCase> {
                every { confirm(wallet, true, "shield-info", any(), any(), any()) } returns { confirms++ }
            }
            val vm = ShieldFundsInfoVM(GetSelectedWalletAccountUseCase(accounts), info, mockk(), shield, "shield-info")
            val collecting = backgroundScope.launch(dispatcher) { vm.state.collect {} }
            try {
                val visible = assertNotNull(vm.state.value)
                assertNull(visible.checkbox)
                assertTrue(visible.primaryButton.isEnabled)
                assertTrue(visible.secondaryButton.isEnabled)
                assertEquals(0, confirms)
                visible.primaryButton.onClick()
                assertEquals(1, confirms)
            } finally {
                collecting.cancelAndJoin()
                vm.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            }
        } finally {
            Dispatchers.resetMain()
        }
    }
}
