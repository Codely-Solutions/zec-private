package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.model.AccountUuid
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.provider.PersistableWalletProvider
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.rawWalletBalances
import co.electriccoin.zcash.ui.common.provider.retainWhileWalletExists
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/** Owned balances include locked shielded notes. Keep PQ transparent coins separate from shielding inputs. */
class GetBalancePoolsUseCase(
    private val synchronizerProvider: SynchronizerProvider,
    private val accountDataSource: AccountDataSource,
    private val persistableWalletProvider: PersistableWalletProvider,
) {
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observe(): Flow<BalancePools?> =
        accountDataSource.selectedAccount
            .map { it?.let { selected -> selected.sdkAccount.accountUuid to selected.isSpendable } }
            .distinctUntilChanged()
            .flatMapLatest { selection ->
                val account = selection?.first
                if (account == null) {
                    flowOf(null)
                } else {
                    synchronizerProvider
                        .rawWalletBalances()
                        .map { balances ->
                            balances?.get(account)?.let { balance ->
                                val orchard = balance.orchard.total + balance.orchard.locked
                                val sapling = balance.sapling.total + balance.sapling.locked
                                val ironwood = balance.ironwood.total + balance.ironwood.locked
                                val transparent = balance.unshielded
                                val publicLock = balance.unshieldedLocked?.takeIf { it <= transparent } ?: Zatoshi(0)
                                BalancePools(
                                    owner = account,
                                    viewOnly = !selection.second,
                                    locked = publicLock + balance.orchard.locked +
                                        balance.sapling.locked + balance.ironwood.locked,
                                    pqTransparent = balance.tpq.total,
                                    orchard = orchard,
                                    sapling = sapling,
                                    transparent = transparent,
                                    ironwood = ironwood,
                                )
                            }
                        }.retainWhileWalletExists(persistableWalletProvider)
                }
            }
}

data class BalancePools(
    val owner: AccountUuid,
    val pqTransparent: Zatoshi,
    val orchard: Zatoshi,
    val sapling: Zatoshi,
    val transparent: Zatoshi,
    val ironwood: Zatoshi,
    val viewOnly: Boolean = false,
    val locked: Zatoshi = Zatoshi(0),
) {
    val standardTotal = orchard + sapling + transparent + ironwood
    val total = standardTotal + pqTransparent
}
