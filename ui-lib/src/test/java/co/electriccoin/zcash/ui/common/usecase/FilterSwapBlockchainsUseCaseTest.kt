package co.electriccoin.zcash.ui.common.usecase

import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import co.electriccoin.zcash.ui.common.model.SwapBlockchain
import co.electriccoin.zcash.ui.common.provider.BlockchainProviderImpl
import co.electriccoin.zcash.ui.common.provider.SimpleSwapAssetProviderImpl
import co.electriccoin.zcash.ui.common.provider.TokenIconProviderImpl
import co.electriccoin.zcash.ui.common.provider.TokenNameProviderImpl
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.screen.swap.picker.SwapAssetPickerView
import co.electriccoin.zcash.ui.screen.swap.picker.SwapBlockchainPickerArgs
import co.electriccoin.zcash.ui.screen.swap.picker.SwapBlockchainPickerVM
import io.mockk.mockk
import io.mockk.verify
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FilterSwapBlockchainsUseCaseTest {
    @get:Rule val compose = createComposeRule()
    private val context = RuntimeEnvironment.getApplication()
    private val assets = SimpleSwapAssetProviderImpl(
        TokenIconProviderImpl(context), TokenNameProviderImpl(), BlockchainProviderImpl(context)
    )
    private val networks = FilterSwapBlockchainsUseCase(context, assets)

    @Test
    fun contactNetworksAreAvailableOfflineOncePerChainWithoutNativeZec() {
        val expected = assets.getCuratedSwapAssets().map { it.chainTicker }.toSortedSet() - "zec"
        assertEquals(expected.toList(), networks("").map { it.chainTicker })
        assertEquals(listOf("eth"), networks("  EtH  ").map { it.chainTicker })
        assertEquals(listOf("bch", "btc"), networks("Bitcoin").map { it.chainTicker })
        assertTrue(networks("no such network").isEmpty())
    }

    @Test
    fun filteringAndChoosingANetworkReturnsItToTheOpeningRequest() {
        val args = SwapBlockchainPickerArgs()
        val router = mockk<NavigateToSelectSwapBlockchainUseCase>(relaxed = true)
        val picker = SwapBlockchainPickerVM(args, router, networks)
        compose.setContent {
            ZcashTheme { SwapAssetPickerView(picker.state.collectAsState().value) }
        }
        compose.onNode(hasSetTextAction()).performTextInput("bch")
        compose.onNodeWithText("Bitcoin Cash").performClick()
        verify(exactly = 1) { router.onSelected(match<SwapBlockchain> { it.chainTicker == "bch" }, args) }
    }
}
