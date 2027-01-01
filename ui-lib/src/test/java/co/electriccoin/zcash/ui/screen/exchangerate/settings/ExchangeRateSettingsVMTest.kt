package co.electriccoin.zcash.ui.screen.exchangerate.settings

import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.model.FiatCurrency
import co.electriccoin.zcash.ui.common.usecase.OptInExchangeRateUseCase
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ExchangeRateSettingsVMTest {
    @Test
    fun staleSaveCannotEnableRatesAfterSwitchingBackToDisabled() = verifyChoices(false)

    @Test
    fun unsetConversionCanBeDeclinedWithoutEnablingPricesFirst() = verifyChoices(null)

    private fun verifyChoices(original: Boolean?) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        var owner: kotlinx.coroutines.CoroutineScope? = null
        try {
            val save = mockk<OptInExchangeRateUseCase>(relaxed = true)
            val vm = ExchangeRateSettingsVM(
                mockk(),
                save,
                mockk { coEvery { get() } returns original },
                mockk { coEvery { get() } returns FiatCurrency.USD },
                mockk(),
            )
            owner = vm.viewModelScope
            backgroundScope.launch { vm.state.collect() }
            runCurrent()
            val first = requireNotNull(vm.state.value)
            assertFalse(first.saveButton.isEnabled)
            if (original == null) {
                first.isOptedOut.onClick()
                runCurrent()
                val optedOut = requireNotNull(vm.state.value)
                assertTrue(optedOut.saveButton.isEnabled)
                assertFalse(first.isOptedOut.isChecked)
                assertFalse(first.isOptedIn.isChecked)
                optedOut.saveButton.onClick()
                runCurrent()
                coVerify(exactly = 1) { save(false, FiatCurrency.USD) }
                coVerify(exactly = 0) { save(true, any()) }
                return@runTest
            }
            first.isOptedIn.onClick()
            runCurrent()
            val enabled = requireNotNull(vm.state.value)
            assertTrue(enabled.saveButton.isEnabled)
            enabled.isOptedOut.onClick()
            enabled.saveButton.onClick()
            runCurrent()
            coVerify(exactly = 0) { save(any(), any()) }
            val disabled = requireNotNull(vm.state.value)
            assertFalse(disabled.saveButton.isEnabled)
            disabled.isOptedIn.onClick()
            runCurrent()
            requireNotNull(vm.state.value).saveButton.onClick()
            runCurrent()
            coVerify(exactly = 1) { save(true, FiatCurrency.USD) }
        } finally {
            owner?.cancel()
            runCurrent()
            Dispatchers.resetMain()
        }
    }
}
