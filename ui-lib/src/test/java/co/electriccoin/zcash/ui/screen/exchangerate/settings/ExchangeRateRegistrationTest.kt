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
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
    @Test
    fun bothScreensResolveAndAndroidPreferencesRoundTripTheSameChoice() {
        val boundary = module {
            single<Application> { RuntimeEnvironment.getApplication() }
            single<Context> { get<Application>() }
            single<GiftCardDataSource> { mockk { every { permitsModeChange() } returns true } }
        }
        val graph = koinApplication {
            modules(coreModule, metadataModule, providerModule, useCaseModule, viewModelModule, boundary)
        }
        try {
            graph.koin.get<ExchangeRateSettingsVM>().viewModelScope.cancel()
            graph.koin.get<ExchangeRateOptInVM>().viewModelScope.cancel()
            val save = graph.koin.get<OptInExchangeRateUseCase>()
            val enabled = graph.koin.get<IsExchangeRateEnabledStorageProvider>()
            val currency = graph.koin.get<PreferredFiatProvider>()
            runBlocking {
                withTimeout(10_000L) {
                    save(true, FiatCurrency.USD)
                    assertEquals(true, enabled.get())
                    assertEquals(FiatCurrency.USD, currency.get())
                    save(false)
                    assertEquals(false, enabled.get())
                    assertEquals(FiatCurrency.USD, currency.get())
                }
            }
        } finally {
            graph.close()
        }
    }
}
