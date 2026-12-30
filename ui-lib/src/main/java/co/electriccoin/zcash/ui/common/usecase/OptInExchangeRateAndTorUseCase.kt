package co.electriccoin.zcash.ui.common.usecase

import android.content.Context
import android.widget.Toast
import co.electriccoin.zcash.global.WalletSdkTransportGate
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.datasource.GiftCardDataSource
import co.electriccoin.zcash.ui.common.datasource.GiftWalletRestartRequiredException
import co.electriccoin.zcash.ui.common.provider.IsTorEnabledStorageProvider
import co.electriccoin.zcash.ui.common.provider.WalletTransportAccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

class OptInExchangeRateAndTorUseCase(
    private val navigationRouter: NavigationRouter,
    private val isTorEnabledStorageProvider: IsTorEnabledStorageProvider,
    private val transport: WalletTransportAccess,
    private val gate: WalletSdkTransportGate,
    private val gifts: GiftCardDataSource,
    private val context: Context,
) {
    suspend operator fun invoke(optIn: Boolean) {
        val saved = try {
            transport.changeModeIfIdle {
                if (!gifts.permitsModeChange()) return@changeModeIfIdle false
                val owner = currentCoroutineContext()
                owner.ensureActive()
                withContext(NonCancellable) {
                    gate.saveMode(optIn) {
                        if (!isTorEnabledStorageProvider.storeIfAllowed(optIn) { owner.isActive }) {
                            owner.ensureActive()
                            error("Tor choice was not committed")
                        }
                    }
                }
                true
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: GiftWalletRestartRequiredException) {
            Toast.makeText(context, R.string.tor_protection_gift_restart, Toast.LENGTH_LONG).show()
            return
        } catch (_: Exception) {
            Toast.makeText(context, R.string.tor_protection_save_failed, Toast.LENGTH_LONG).show()
            return
        }
        currentCoroutineContext().ensureActive()
        if (!saved) {
            Toast.makeText(context, R.string.tor_protection_wallet_busy, Toast.LENGTH_LONG).show()
        } else if (!gate.restartRequired.value) {
            navigationRouter.back()
        }
    }
}
