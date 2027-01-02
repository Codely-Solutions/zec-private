package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.model.GiftReceiptAccount
import co.electriccoin.zcash.ui.common.model.GiftDestination
import cash.z.ecc.android.sdk.model.UnifiedAddressRequest
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider

/**
 * The address a redeemed gift card is swept to: the selected account's Orchard-only unified address.
 */
class GetGiftCardDestinationAddressUseCase(
    private val accountDataSource: AccountDataSource,
    private val synchronizerProvider: SynchronizerProvider,
    private val access: AppAccessSession,
) {
    fun prepare(displayed: WalletAccount): (suspend () -> GiftDestination)? {
        val grant = access.capture()
        val revision = accountDataSource.selectionRevision
        val selected = accountDataSource.allAccounts.value?.singleOrNull { it.isSelected }
        if (grant == null || selected?.sdkAccount?.accountUuid != displayed.sdkAccount.accountUuid) return null
        val current = { grant() && revision == accountDataSource.selectionRevision }
        return {
            check(current())
            val owner = checkNotNull(accountDataSource.confirmSelection(displayed))
            val permits = { current() && owner.canOperate() }
            check(permits())
            val engine = synchronizerProvider.getSynchronizer()
            check(permits() && synchronizerProvider.isCurrentSynchronizer(engine))
            val address = engine.getCustomUnifiedAddress(displayed.sdkAccount, UnifiedAddressRequest.Orchard)
            check(permits())
            GiftDestination(address, GiftReceiptAccount(displayed.name, !displayed.isSpendable), permits)
        }
    }
}
