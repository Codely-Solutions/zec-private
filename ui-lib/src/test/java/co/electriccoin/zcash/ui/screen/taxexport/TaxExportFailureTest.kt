package co.electriccoin.zcash.ui.screen.taxexport

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.model.AccountUuid
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.ConfirmedAccountSelection
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.repository.TransactionRepository
import co.electriccoin.zcash.ui.common.usecase.ExportTaxUseCase
import co.electriccoin.zcash.ui.common.usecase.GetSelectedWalletAccountUseCase
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.setMain
import kotlin.test.Test
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class TaxExportFailureTest {
    @Test
    fun unavailableHistoryLeavesDownloadRetryableWithoutOpeningChooser() = runBlocking {
        val uuid = AccountUuid.new(ByteArray(16) { it.toByte() })
        val selected = mockk<ZodlAccount> { every { sdkAccount.accountUuid } returns uuid }
        val accounts = mockk<AccountDataSource> {
            every { selectedAccount } returns flowOf(selected)
            coEvery { confirmSelection(selected) } returns ConfirmedAccountSelection { true }
        }
        val history = mockk<TransactionRepository> {
            coEvery { getTaxTransactions(uuid) } throws IllegalStateException()
        }
        val context = mockk<Context>()
        val export = ExportTaxUseCase(history, accounts, mockk(), context, WalletWriteAccess(), mockk())
        Dispatchers.setMain(Dispatchers.Default)
        val vm = TaxExportViewModel(
            GetSelectedWalletAccountUseCase(accounts), SavedStateHandle(), export, mockk(relaxed = true)
        )
        try {
            repeat(2) {
                val state = vm.createState(selected, vm.progress.value, "tax") { { true } }
                assertTrue(state.exportButton.isEnabled)
                state.exportButton.onClick()
                val failed = withTimeout(10_000L) {
                    val value = vm.progress.first { it == TaxExportViewModel.Progress.FAILED }
                    // The failure is visible just before the request job finishes.
                    vm.viewModelScope.coroutineContext.job.children.toList().joinAll()
                    value
                }
                assertTrue(vm.createState(selected, failed, "tax") { { true } }.failed)
            }
            coVerify(exactly = 2) { history.getTaxTransactions(uuid) }
            verify(exactly = 0) { context.startActivity(any()) }
            Unit
        } finally {
            vm.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }
}
