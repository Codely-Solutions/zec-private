package co.electriccoin.zcash.ui.screen.chooseserver

import cash.z.ecc.sdk.model.WalletRelay
import co.electriccoin.lightwallet.client.model.LightWalletEndpoint
import co.electriccoin.zcash.ui.common.component.EndpointTextFieldInnerState
import co.electriccoin.zcash.ui.common.model.FastestServersState
import co.electriccoin.zcash.ui.common.usecase.PersistServerSelectionUseCase
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ChooseServerRouteTest {
    private val relay = LightWalletEndpoint("ohttp.zec-private.invalid", 443, true)
    private val bundled = LightWalletEndpoint("wallet.example", 443, true)
    private val persist = mockk<PersistServerSelectionUseCase>(relaxed = true)

    @BeforeTest
    fun setup() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        mockkObject(WalletRelay)
    }

    @AfterTest
    fun cleanup() {
        unmockkObject(WalletRelay)
        Dispatchers.resetMain()
    }

    @Test
    fun selectingRelayRequiresSaveAndPinsOnlyThatEndpoint() = runTest {
        every { WalletRelay.available() } returns relay
        val vm = wallet(bundled, automatic = true)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect {} }
        val initial = assertNotNull(vm.state.value)
        assertTrue(initial.connectionMode.automatic.isChecked)
        assertNotNull(initial.connectionMode.relay).onClick()
        val selected = assertNotNull(vm.state.value)
        assertTrue(assertNotNull(selected.connectionMode.relay).isChecked)
        assertFalse(selected.connectionMode.isManualSelected)
        assertFalse(selected.connectionMode.automatic.isChecked)
        assertEquals(1, selected.other.servers.filterIsInstance<ServerState.Default>().size)
        coVerify(exactly = 0) { persist.persistManual(any()) }
        assertTrue(selected.saveButton.isEnabled)
        selected.saveButton.onClick()
        coVerify(exactly = 1) { persist.persistManual(relay) }
        coVerify(exactly = 0) { persist.persistAutomatic() }
    }

    @Test
    fun unavailableRelayRemainsVisibleAndRequiresExplicitReplacement() = runTest {
        every { WalletRelay.available() } returns null
        val vm = wallet(relay, automatic = false)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect {} }
        val state = assertNotNull(vm.state.value)
        val option = assertNotNull(state.connectionMode.relay)
        assertTrue(option.isChecked)
        assertFalse(option.isEnabled)
        assertFalse(state.fastest.visible)
        state.connectionMode.manual.onClick()
        val manual = assertNotNull(vm.state.value)
        assertTrue(manual.connectionMode.isManualSelected)
        assertFalse(manual.saveButton.isEnabled)
        manual.other.servers.filterIsInstance<ServerState.Default>().single().radioButtonState.onClick()
        val save = assertNotNull(vm.state.value).saveButton
        assertTrue(save.isEnabled)
        save.onClick()
        coVerify(exactly = 1) { persist.persistManual(bundled) }
    }

    @Test
    fun automaticToCustomRequiresAValidNonRelayAddressEvenForRetainedSaveClicks() = runTest {
        every { WalletRelay.available() } returns relay
        val vm = wallet(bundled, automatic = true)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect {} }
        fun state() = assertNotNull(vm.state.value)
        fun custom() = state().other.servers.filterIsInstance<ServerState.Custom>().single()
        state().connectionMode.manual.onClick()
        val retained = state().saveButton
        assertTrue(retained.isEnabled)
        custom().radioButtonState.onClick()
        assertFalse(state().saveButton.isEnabled)
        retained.onClick()
        custom().newServerTextFieldState.onValueChange(EndpointTextFieldInnerState.fromEndpoint(relay))
        assertFalse(state().saveButton.isEnabled)
        assertNotNull(custom().newServerTextFieldState.explicitError)
        state().connectionMode.manual.onClick()
        assertTrue(custom().radioButtonState.isChecked)
        assertFalse(state().saveButton.isEnabled)
        retained.onClick()
        coVerify(exactly = 0) { persist.persistManual(any()) }
        val customHost = LightWalletEndpoint("custom.example", 443, true)
        custom().newServerTextFieldState.onValueChange(EndpointTextFieldInnerState.fromEndpoint(customHost))
        state().connectionMode.manual.onClick()
        assertTrue(custom().radioButtonState.isChecked)
        assertTrue(state().saveButton.isEnabled)
        state().saveButton.onClick()
        coVerify(exactly = 1) { persist.persistManual(customHost) }
    }

    private fun wallet(endpoint: LightWalletEndpoint, automatic: Boolean) =
        ChooseServerVM(
            application = mockk(relaxed = true),
            observeFastestServers = mockk {
                every { this@mockk() } returns MutableStateFlow(FastestServersState(null, false))
            },
            getSelectedEndpoint = mockk { every { observe() } returns flowOf(endpoint) },
            isServerAutomatic = mockk { every { observe() } returns flowOf(automatic) },
            lightWalletEndpointProvider = mockk {
                every { getManualEndpoints() } answers { listOfNotNull(WalletRelay.available(), bundled) }
                every { getDefaultEndpoint() } returns bundled
            },
            refreshFastestServersUseCase = mockk(),
            persistServerSelection = persist,
            navigationRouter = mockk(),
            getAutomaticEndpoint = mockk(),
        )
}
