package co.electriccoin.zcash.ui.screen.redeemgift.paste

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import co.electriccoin.zcash.ui.common.compose.assertNoAutofill
import co.electriccoin.zcash.ui.common.compose.FieldPaste
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.screen.redeemgift.GiftScreenOrigin
import io.mockk.every
import io.mockk.mockk
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.koin.compose.KoinIsolatedContext
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h780dp")
class PasteGiftCardLinkScreenBackTest {
    private val actions = mutableListOf<String>()
    private val states = MutableStateFlow(PasteGiftCardLinkState.preview.copy(onBack = { actions += "displayed" }))
    private val delivered = AtomicReference<PasteGiftCardLinkState>()

    @OptIn(ExperimentalForInheritanceCoroutinesApi::class)
    private val observedStates = object : StateFlow<PasteGiftCardLinkState> by states {
        override suspend fun collect(collector: FlowCollector<PasteGiftCardLinkState>): Nothing =
            states.collect { value ->
                collector.emit(value)
                delivered.set(value)
            }
    }
    private val pasteVm = mockk<PasteGiftCardLinkVM>(relaxUnitFun = true) {
        every { state } returns observedStates
        every { fieldPaste } returns FieldPaste()
    }
    private val context = koinApplication {
        modules(module { viewModel { pasteVm } })
    }

    @get:Rule(order = 0)
    val closeContext = object : ExternalResource() {
        override fun after() {
            context.close()
        }
    }

    @get:Rule(order = 1)
    val compose = createComposeRule()

    @Test
    fun linkStartsMaskedAndHidesAgainAfterPauseOrClear() {
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this)
        }
        val entry = mutableStateOf(PasteGiftCardLinkState.preview)
        compose.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                ZcashTheme { PasteGiftCardLinkView(entry.value) }
            }
        }
        fun masked() {
            val config = compose.onNode(hasSetTextAction()).fetchSemanticsNode().config
            config.assertNoAutofill()
            assertTrue(config.contains(SemanticsProperties.Password))
            assertFalse(config.contains(SemanticsActions.CopyText))
            val displayed = config[SemanticsProperties.EditableText].text
            assertTrue(displayed.isNotEmpty() && displayed.all { it == '•' })
        }
        compose.onNodeWithText("Show link").assertDoesNotExist()
        compose.runOnIdle { entry.value = PasteGiftCardLinkState.previewPasted }
        masked()
        compose.onNodeWithText("Show link").performClick()
        compose.onNodeWithText("Hide link").assertExists()
        val field = compose.onNode(hasSetTextAction())
        field.fetchSemanticsNode().config.assertNoAutofill()
        assertTrue(field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text.contains("zgift1preview"))
        val hide = compose.onNodeWithText("Hide link").fetchSemanticsNode().config[SemanticsActions.OnClick]
        compose.runOnIdle {
            requireNotNull(hide.action).invoke()
            requireNotNull(hide.action).invoke()
        }
        masked()
        compose.onNodeWithText("Show link").performClick()
        compose.runOnIdle {
            owner.lifecycle.currentState = Lifecycle.State.STARTED
            owner.lifecycle.currentState = Lifecycle.State.RESUMED
        }
        masked()
        compose.onNodeWithText("Show link").performClick()
        compose.runOnIdle { entry.value = PasteGiftCardLinkState.preview }
        compose.onNodeWithText("Hide link").assertDoesNotExist()
        compose.runOnIdle { entry.value = PasteGiftCardLinkState.previewInvalid }
        masked()
        compose.onNodeWithText("Show link").performClick()
        compose.onNodeWithText("Hide link").assertExists()
        compose.runOnIdle {
            owner.lifecycle.currentState = Lifecycle.State.STARTED
            owner.lifecycle.currentState = Lifecycle.State.RESUMED
        }
        masked()
        compose.onNodeWithText("Show link").performClick()
        compose.runOnIdle { entry.value = PasteGiftCardLinkState.previewPasted }
        masked()
        compose.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.DESTROYED }
    }

    @Test
    fun systemBackUsesTheComposedActionUntilTheNextVisitIsDisplayed() {
        lateinit var back: OnBackPressedDispatcher
        compose.setContent {
            KoinIsolatedContext(context) {
                ZcashTheme {
                    back = requireNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
                    PasteGiftCardLinkScreen(GiftScreenOrigin("gift-paste") { true })
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false

        val replacement = states.value.copy(onBack = { actions += "new visit" })
        compose.runOnUiThread { states.value = replacement }
        compose.waitUntil { delivered.get() === replacement }
        compose.runOnUiThread { back.onBackPressed() }
        assertEquals(listOf("displayed"), actions)

        compose.mainClock.autoAdvance = true
        compose.runOnIdle { back.onBackPressed() }
        assertEquals(listOf("displayed", "new visit"), actions)
    }
}
