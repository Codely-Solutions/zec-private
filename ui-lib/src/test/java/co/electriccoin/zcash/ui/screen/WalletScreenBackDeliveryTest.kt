package co.electriccoin.zcash.ui.screen

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.screen.redeemgift.paste.PasteGiftCardLinkScreen
import co.electriccoin.zcash.ui.screen.redeemgift.paste.PasteGiftCardLinkState
import co.electriccoin.zcash.ui.screen.redeemgift.paste.PasteGiftCardLinkVM
import co.electriccoin.zcash.ui.screen.scan.thirdparty.AndroidThirdPartyScan
import co.electriccoin.zcash.ui.screen.scan.thirdparty.ThirdPartyScanState
import co.electriccoin.zcash.ui.screen.scan.thirdparty.ThirdPartyScanViewModel
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.koin.compose.KoinIsolatedContext
import org.koin.core.KoinApplication
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h780dp")
class WalletScreenBackDeliveryTest {
    private var context: KoinApplication? = null
    private val actions = mutableListOf<String>()
    private val displayedBack: () -> Unit = { actions += "displayed" }
    private val nextBack: () -> Unit = { actions += "new visit" }

    @get:Rule(order = 0)
    val closeContext = object : ExternalResource() {
        override fun after() {
            context?.close()
        }
    }

    @get:Rule(order = 1)
    val compose = createComposeRule()

    @Test
    fun systemBackUsesDisplayedGiftPasteAction() {
        val initial = PasteGiftCardLinkState.preview.copy(onBack = displayedBack)
        val states = CollectedState(MutableStateFlow(initial))
        val paste = mockk<PasteGiftCardLinkVM>(relaxUnitFun = true) {
            every { state } returns states
        }
        val koin = koinApplication { modules(module { viewModel { paste } }) }
        assertBackAcrossFrame(koin, states, initial.copy(onBack = nextBack)) {
            PasteGiftCardLinkScreen("gift-paste")
        }
    }

    @Test
    fun systemBackUsesDisplayedWarningAction() {
        val initial = ThirdPartyScanState(onScanClick = {}, onBack = displayedBack)
        val states = CollectedState(MutableStateFlow(initial))
        val warning = mockk<ThirdPartyScanViewModel>(relaxUnitFun = true) {
            every { state } returns states
        }
        val koin = koinApplication { modules(module { viewModel { warning } }) }
        assertBackAcrossFrame(koin, states, initial.copy(onBack = nextBack)) {
            AndroidThirdPartyScan("qr-warning", walletRoutesAllowed = true)
        }
    }

    private fun <T> assertBackAcrossFrame(
        koin: KoinApplication,
        states: CollectedState<T>,
        replacement: T,
        screen: @Composable () -> Unit,
    ) {
        context = koin
        lateinit var back: OnBackPressedDispatcher
        compose.setContent {
            KoinIsolatedContext(koin) {
                ZcashTheme {
                    back = requireNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
                    screen()
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false

        compose.runOnUiThread { states.set(replacement) }
        compose.waitUntil { states.delivered.get() === replacement }
        compose.runOnUiThread { back.onBackPressed() }
        assertEquals(listOf("displayed"), actions)

        compose.mainClock.autoAdvance = true
        compose.runOnIdle { back.onBackPressed() }
        assertEquals(listOf("displayed", "new visit"), actions)
    }

    @OptIn(ExperimentalForInheritanceCoroutinesApi::class)
    private class CollectedState<T>(private val source: MutableStateFlow<T>) : StateFlow<T> by source {
        val delivered = AtomicReference<T>()

        fun set(value: T) {
            source.value = value
        }

        override suspend fun collect(collector: FlowCollector<T>): Nothing =
            source.collect { value ->
                collector.emit(value)
                delivered.set(value)
            }
    }
}
