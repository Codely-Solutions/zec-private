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
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.model.near.NearSwapAsset
import co.electriccoin.zcash.ui.common.repository.SwapRepository
import co.electriccoin.zcash.ui.common.repository.MetadataRepository
import co.electriccoin.zcash.ui.screen.swap.picker.SwapAssetPickerArgs
import co.electriccoin.zcash.ui.screen.swap.picker.SwapAssetPickerDataState
import co.electriccoin.zcash.ui.screen.swap.picker.SwapAssetPickerVM
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import io.mockk.every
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

    @Test
    fun onlyTheCurrentTokenAndNetworkCanReturnToTheCaller() {
        fun usdc(chain: String): NearSwapAsset {
            val item = assets.get("USDC", chain)
            return NearSwapAsset("USDC", item.tokenName, item.tokenIcon, null, "usdc-$chain", 6, item.blockchain)
        }
        val solana = usdc("sol")
        val ethereum = usdc("eth")
        val catalog = MutableStateFlow(SwapAssetTestFixture.assetsData(listOf(ethereum, solana)))
        val swaps = mockk<SwapRepository> { every { this@mockk.assets } returns catalog }
        val metadata = mockk<MetadataRepository> { every { observeLastUsedAssetHistory() } returns flowOf(emptySet()) }
        val router = mockk<NavigateToSwapAssetPickerUseCase>(relaxed = true)
        val args = SwapAssetPickerArgs(null)
        val picker = SwapAssetPickerVM(
            args, GetCuratedSwapAssetsUseCase(swaps, assets), metadata, router, FilterSwapAssetsUseCase(context), swaps
        )
        compose.setContent {
            ZcashTheme { SwapAssetPickerView(picker.state.collectAsState().value) }
        }
        fun rows() = (checkNotNull(picker.state.value).data as SwapAssetPickerDataState.Success).items
        val previous = compose.runOnIdle { checkNotNull(rows().first().onClick) }
        compose.onNode(hasSetTextAction()).performTextInput("USDC solana")
        compose.onNodeWithText("Ethereum").assertDoesNotExist()
        compose.runOnIdle { previous() }
        verify(exactly = 0) { router.onSelected(any(), any()) }
        val current = compose.runOnIdle { checkNotNull(rows().single().onClick) }
        compose.onNodeWithText("Solana").performClick()
        verify(exactly = 1) { router.onSelected(solana, args) }
        compose.runOnIdle {
            catalog.value = SwapAssetTestFixture.assetsData(listOf(ethereum, solana.copy(decimals = 8)))
            current()
        }
        verify(exactly = 1) { router.onSelected(any(), any()) }
    }
}
