package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.type.AddressType
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.IsTorEnabledStorageProvider
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.WalletTransportAccess
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

class FixEphemeralAddressUseCase(
    private val synchronizers: SynchronizerProvider,
    private val accounts: AccountDataSource,
    private val getSwapStatus: GetSwapStatusUseCase,
    private val tor: IsTorEnabledStorageProvider,
    private val access: AppAccessSession,
    private val writes: WalletWriteAccess,
    private val transport: WalletTransportAccess,
) {
    suspend operator fun invoke(address: String, current: () -> Boolean): Boolean {
        val grant = checkNotNull(access.capture())
        val token = writes.token()
        val engine = checkNotNull(synchronizers.synchronizer.value)
        val account = checkNotNull(accounts.allAccounts.value?.singleOrNull { it.isSelected })
        val revision = accounts.selectionRevision
        val selection = checkNotNull(accounts.confirmSelection(account))
        suspend fun requireCurrent() {
            check(tor.get() == true)
            currentCoroutineContext().ensureActive()
            check(current() && grant() && writes.permits(token) && synchronizers.isCurrentSynchronizer(engine))
            check(accounts.selectionRevision == revision && selection.canOperate())
        }
        return transport.whileOperating {
            requireCurrent()
            val target = when (engine.validateAddress(address)) {
                AddressType.Transparent -> address
                is AddressType.Invalid -> {
                    requireCurrent()
                    val resolved = checkNotNull(getSwapStatus(address).recipientAddress)
                    check(engine.validateAddress(resolved) == AddressType.Transparent)
                    resolved
                }
                else -> error("Transparent address required")
            }
            requireCurrent()
            engine.fetchUtxosByAddress(account.sdkAccount.accountUuid, target).also { requireCurrent() }
        }
    }
}
