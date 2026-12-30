package co.electriccoin.zcash.ui.screen.exchangerate.settings

import android.app.Application
import android.content.Context
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.model.FiatCurrency
import co.electriccoin.zcash.di.coreModule
import co.electriccoin.zcash.di.metadataModule
import co.electriccoin.zcash.di.providerModule
import co.electriccoin.zcash.di.useCaseModule
import co.electriccoin.zcash.di.viewModelModule
import co.electriccoin.zcash.ui.common.datasource.GiftCardDataSource
import co.electriccoin.zcash.ui.common.provider.IsExchangeRateEnabledStorageProvider
import co.electriccoin.zcash.ui.common.provider.PreferredFiatProvider
import co.electriccoin.zcash.ui.common.usecase.OptInExchangeRateUseCase
import co.electriccoin.zcash.ui.screen.exchangerate.optin.ExchangeRateOptInVM
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExchangeRateRegistrationTest {
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun bothScreensResolveAndAndroidPreferencesRoundTripTheSameChoice() = runTest {
        val boundary = module {
            single<Application> { RuntimeEnvironment.getApplication() }
            single<Context> { get<Application>() }
            single<GiftCardDataSource> { mockk { every { permitsModeChange() } returns true } }
        }
        val graph = koinApplication {
            modules(coreModule, metadataModule, providerModule, useCaseModule, viewModelModule, boundary)
        }
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val save = graph.koin.get<OptInExchangeRateUseCase>()
            val enabled = graph.koin.get<IsExchangeRateEnabledStorageProvider>()
            val currency = graph.koin.get<PreferredFiatProvider>()
            save(true, FiatCurrency.USD)
            assertEquals(true, enabled.get())
            assertEquals(FiatCurrency.USD, currency.get())
            val settings = graph.koin.get<ExchangeRateSettingsVM>()
            val intro = graph.koin.get<ExchangeRateOptInVM>()
            try {
                assertEquals(true, settings.state.filterNotNull().first().isOptedIn.isChecked)
                intro.state.filterNotNull().first()
            } finally {
                settings.viewModelScope.cancel()
                intro.viewModelScope.cancel()
                runCurrent()
            }
            save(false)
            assertEquals(false, enabled.get())
            assertEquals(FiatCurrency.USD, currency.get())
        } finally {
            graph.close()
            Dispatchers.resetMain()
        }
    }
}
