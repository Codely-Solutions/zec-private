package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.global.WalletSdkTransportGate
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.captureWalletScreenAction
import co.electriccoin.zcash.ui.stageResultFrom
import co.electriccoin.zcash.ui.walletScreenActionChanges
import co.electriccoin.zcash.ui.common.datasource.GiftCardDataSource
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.IsTorEnabledStorageProvider
import co.electriccoin.zcash.ui.common.provider.WalletTransportAccess
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.provider.runCatchingRecoverable
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext

class OptInExchangeRateAndTorUseCase(
    private val navigationRouter: NavigationRouter,
    private val isTorEnabledStorageProvider: IsTorEnabledStorageProvider,
    private val appAccessSession: AppAccessSession,
    private val walletWriteAccess: WalletWriteAccess,
    private val transportGate: WalletSdkTransportGate = WalletSdkTransportGate(),
    private val walletTransport: WalletTransportAccess = WalletTransportAccess(),
    private val giftCards: GiftCardDataSource? = null,
) {
    internal fun captureSave(sourceEntryId: String?): (() -> Boolean)? {
        val access = navigationRouter.captureWalletScreenAction(sourceEntryId, appAccessSession) ?: return null
        val generation = walletWriteAccess.token()
        val permits = { access() && walletWriteAccess.permits(generation) }
        return permits.takeIf { it() }
    }

    internal fun actionChanges(sourceEntryId: String?) = merge(
        navigationRouter.walletScreenActionChanges(sourceEntryId, appAccessSession),
        walletWriteAccess.admissionChanges,
    )

    suspend operator fun invoke(optIn: Boolean, sourceEntryId: String? = null, originalSave: (() -> Boolean)? = null) {
        val canSave = originalSave ?: captureSave(sourceEntryId) ?: return
        if (!canSave()) return
        val caller = currentCoroutineContext().job
        val generation = walletWriteAccess.token()
        val saved = walletTransport.ifIdleSwitch {
            if (giftCards?.canChangeTorMode() == false) throw TorChangeWalletBusyException()
            walletWriteAccess.withSdkRecovery(generation) {
                walletWriteAccess.write(generation) {
                    canSave() && commitChoice(optIn, canSave)
                }
            } == true
        } ?: throw TorChangeWalletBusyException()
        if (saved) {
            navigationRouter.stageResultFrom(sourceEntryId, { !caller.isCancelled && canSave() }) {
                NavigationCommand.Back
            }
        }
    }

    private suspend fun commitChoice(optIn: Boolean, canSave: () -> Boolean): Boolean {
        val caller = currentCoroutineContext()
        return withContext(NonCancellable) {
            transportGate.whileSavingChoice {
                val committed = runCatchingRecoverable {
                    isTorEnabledStorageProvider.storeIfAllowed(optIn) { caller.isActive && canSave() }
                }.getOrElse { error("Could not save the Tor protection setting") }
                if (committed) transportGate.recordCommittedMode(optIn)
                committed && !transportGate.restartRequired.value
            }
        }
    }
}

internal class TorChangeWalletBusyException : IllegalStateException("A wallet operation is still running")
