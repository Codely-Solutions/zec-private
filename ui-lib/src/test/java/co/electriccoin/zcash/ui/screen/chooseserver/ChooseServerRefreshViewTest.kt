package co.electriccoin.zcash.ui.screen.chooseserver

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import co.electriccoin.lightwallet.client.model.LightWalletEndpoint
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.component.EndpointTextFieldInnerState
import co.electriccoin.zcash.ui.common.component.EndpointTextFieldState
import co.electriccoin.zcash.ui.design.component.InnerTextFieldState
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.RadioButtonState
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.stringRes
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h850dp")
class ChooseServerRefreshViewTest {
    @get:Rule
    val compose = createComposeRule()

    private val refreshLabel get() = RuntimeEnvironment.getApplication().getString(R.string.serverSetup_refresh)

    @Test
    fun malformedCustomServerShowsHowToCorrectTheAddress() {
        val initial = emptyBenchmark(manual = true) {}
        val field = EndpointTextFieldState(
            innerState = EndpointTextFieldInnerState(
                innerTextFieldState = InnerTextFieldState(value = stringRes("example.com:")),
            ),
            defaultEndpointError = stringRes(R.string.server_address_format),
            onValueChange = {},
        )
        val custom = ServerState.Custom(
            key = "custom",
            radioButtonState = RadioButtonState(stringRes("custom"), isChecked = true, onClick = {}),
            newServerTextFieldState = field,
            badge = null,
            isExpanded = true,
        )
        val state = initial.copy(
            fastest = initial.fastest.copy(visible = false),
            other = initial.other.copy(servers = listOf(custom)),
            saveButton = initial.saveButton.copy(isEnabled = false),
        )
        compose.setContent { ZcashTheme { ChooseServerView(state) } }
        val message = RuntimeEnvironment.getApplication().getString(R.string.server_address_format)
        compose.onNodeWithText(message).assertIsDisplayed()
        compose.onNodeWithText("Save").assertIsNotEnabled()
    }

    @Test
    fun emptyManualBenchmarkCanBeRefreshed() {
        var refreshes = 0
        compose.setContent { ZcashTheme { ChooseServerView(emptyBenchmark(manual = true) { refreshes++ }) } }

        compose.onNodeWithText(refreshLabel).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, refreshes) }
    }

    @Test
    fun relayCanBeChosenWithoutOpeningManualServers() {
        var clicks = 0
        val state = emptyBenchmark(manual = false) {}
        val title = RuntimeEnvironment.getApplication().getString(R.string.choose_server_relay)
        val modes = state.connectionMode.copy(
            relay = RadioButtonState(
                text = stringRes(R.string.choose_server_relay),
                isChecked = false,
                subtitle = stringRes(R.string.choose_server_relay_detail),
                onClick = { clicks++ },
            ),
        )
        val selected = androidx.compose.runtime.mutableStateOf(false)
        compose.setContent {
            val button = if (selected.value) {
                ButtonState(stringRes(R.string.choose_server_saved), isEnabled = false)
            } else {
                state.saveButton
            }
            ZcashTheme { ChooseServerView(state.copy(connectionMode = modes, saveButton = button)) }
        }
        val notice = RuntimeEnvironment.getApplication().getString(R.string.choose_server_multi_server_info)
        compose.onNodeWithText(notice).assertIsDisplayed()
        compose.onNodeWithText("Save").assertIsDisplayed()
        compose.onNodeWithText(title).assertIsDisplayed().performClick()
        compose.onNodeWithText(refreshLabel).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(1, clicks)
            selected.value = true
        }
        val saved = RuntimeEnvironment.getApplication().getString(R.string.choose_server_saved)
        compose.onNodeWithText(saved).assertIsDisplayed().assertIsNotEnabled()
    }

    @Test
    fun refusedGatewayDoesNotShowAnActiveBadge() {
        val marker = LightWalletEndpoint("ohttp.zec-private.invalid", 443, true)
        val ordinary = LightWalletEndpoint("test.invalid", 443, true)
        assertEquals(null, activeServerBadge(marker, marker))
        assertEquals(null, activeServerBadge(ordinary, marker))
        kotlin.test.assertNotNull(activeServerBadge(ordinary, ordinary))
    }

    @Test
    fun protectedManualRouteHidesDirectBenchmarkControls() {
        val state = emptyBenchmark(manual = true) {}
        val relay = state.copy(fastest = state.fastest.copy(visible = false))
        compose.setContent { ZcashTheme { ChooseServerView(relay) } }
        compose.onNodeWithText(refreshLabel).assertDoesNotExist()
        compose.onNodeWithText("Fastest servers").assertDoesNotExist()
    }

    @Test
    fun automaticModeKeepsManualRefreshHidden() {
        compose.setContent { ZcashTheme { ChooseServerView(emptyBenchmark(manual = false) {}) } }

        compose.onNodeWithText(refreshLabel).assertDoesNotExist()
    }

    @Test
    fun emptyRunningBenchmarkDisablesRefresh() {
        compose.setContent { ZcashTheme { ChooseServerView(emptyBenchmark(manual = true, loading = true) {}) } }

        compose.onNodeWithText(refreshLabel).assertIsDisplayed().assertIsNotEnabled()
    }

    @Test
    fun emptyUnavailableBenchmarkDisablesRefresh() {
        compose.setContent { ZcashTheme { ChooseServerView(emptyBenchmark(manual = true, available = false) {}) } }

        compose.onNodeWithText(refreshLabel).assertIsDisplayed().assertIsNotEnabled()
    }

    private fun emptyBenchmark(
        manual: Boolean,
        loading: Boolean = false,
        available: Boolean = true,
        onRefresh: () -> Unit,
    ) =
        ChooseServerState(
            connectionMode = ServerConnectionModeState(
                automatic = RadioButtonState(stringRes("Automatic"), isChecked = !manual, onClick = {}),
                manual = RadioButtonState(stringRes("Manual"), isChecked = manual, onClick = {}),
            ),
            fastest = ServerListState.Fastest(
                title = stringRes("Fastest servers"),
                servers = emptyList(),
                retryButton = ButtonState(
                    stringRes(R.string.serverSetup_refresh),
                    isEnabled = available,
                    onClick = onRefresh,
                ),
                isLoading = loading,
            ),
            other = ServerListState.Other(stringRes("Other servers"), emptyList()),
            saveButton = ButtonState(stringRes("Save"), onClick = {}),
            dialogState = null,
            onBack = {},
        )
}
