package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.model.FiatCurrency
import co.electriccoin.zcash.preference.StandardPreferenceProvider
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.provider.LEGACY_RATE_ENABLED
import co.electriccoin.zcash.ui.common.provider.PREFERRED_FIAT
import co.electriccoin.zcash.ui.common.provider.RATE_ENABLED
import co.electriccoin.zcash.ui.common.provider.WalletTransportAccess
import co.electriccoin.zcash.ui.common.provider.runCatchingWhileActive
import co.electriccoin.zcash.ui.design.util.stringRes
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive

class OptInExchangeRateUseCase(
    private val navigationRouter: NavigationRouter,
    private val preferences: StandardPreferenceProvider,
    private val showError: ShowErrorUseCase,
    private val transport: WalletTransportAccess,
) {
    suspend operator fun invoke(optIn: Boolean, fiatCurrency: FiatCurrency? = null) {
        val owner = currentCoroutineContext()
        val selection = buildMap {
            put(LEGACY_RATE_ENABLED, null)
            put(RATE_ENABLED, optIn.toString())
            if (fiatCurrency != null) put(PREFERRED_FIAT, fiatCurrency.code)
        }
        // WalletCoordinator replaces the sync engine when conversion consent changes.
        val saved = runCatchingWhileActive {
            transport.changeEngineIfIdle {
                preferences().putStringsWithRollbackIfAllowed(selection) { owner.isActive }
            }
        }
        when (saved.getOrNull()) {
            true -> navigationRouter.back()
            false -> showError(stringRes(R.string.tor_protection_wallet_busy))
            null -> showError(stringRes(R.string.currency_conversion_save_failed))
        }
    }
}
