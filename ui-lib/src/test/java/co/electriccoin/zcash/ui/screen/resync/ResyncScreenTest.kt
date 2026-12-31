package co.electriccoin.zcash.ui.screen.resync

import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.model.BlockHeight
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.provider.PersistableWalletProvider
import co.electriccoin.zcash.ui.common.usecase.ConfirmResyncUseCase
import co.electriccoin.zcash.ui.common.usecase.GetResyncDataFromHeightUseCase
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.screen.common.EstimatedBlockHeightView
import co.electriccoin.zcash.ui.screen.resync.estimation.ResyncEstimationArgs
import co.electriccoin.zcash.ui.screen.resync.estimation.ResyncEstimationVM
import co.electriccoin.zcash.ui.screen.resync.confirm.ResyncConfirmVM
import co.electriccoin.zcash.ui.screen.resync.confirm.ResyncConfirmView
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.YearMonth
import kotlin.test.Test

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w392dp-h850dp")
class ResyncScreenTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun checkpointMonthIsLabeledAsAnEstimate() {
        val date = mockk<GetResyncDataFromHeightUseCase>()
        coEvery { date(any()) } returns YearMonth.of(2026, 10)
        val vm = ResyncEstimationVM(
            ResyncEstimationArgs("fixture", 3535130L), mockk(), mockk(), date, mockk(), mockk()
        )
        try {
            compose.setContent {
                ZcashTheme { vm.state.collectAsState().value.content?.let { EstimatedBlockHeightView(it) } }
            }
            compose.onNodeWithText("estimated scan starts", substring = true).assertIsDisplayed()
        } finally {
            vm.viewModelScope.cancel()
        }
    }

    @Test
    fun storedBirthdayIsPresentedAsARequestAndCannotChangeDuringRewind() {
        val height = BlockHeight.new(2500000L)
        val wallet = mockk<PersistableWalletProvider>()
        coEvery { wallet.requirePersistableWallet() } returns mockk { every { birthday } returns height }
        val date = mockk<GetResyncDataFromHeightUseCase>()
        coEvery { date(height) } returns YearMonth.of(2025, 1)
        val rewind = mockk<ConfirmResyncUseCase>()
        coEvery { rewind(height) } coAnswers { awaitCancellation() }
        val vm = ResyncConfirmVM(wallet, mockk(), rewind, date, mockk())
        val app = RuntimeEnvironment.getApplication()
        try {
            compose.setContent {
                ZcashTheme { vm.state.collectAsState().value.content?.let { ResyncConfirmView(it) } }
            }
            compose.onNodeWithText("different starting block", substring = true).assertIsDisplayed()
            compose.onNodeWithText(app.getString(co.electriccoin.zcash.ui.design.R.string.general_confirm))
                .performClick()
            compose.onNodeWithText(app.getString(R.string.resyncWallet_change)).assertIsNotEnabled()
            coVerify(exactly = 1) { rewind(height) }
        } finally {
            vm.viewModelScope.cancel()
        }
    }
}
