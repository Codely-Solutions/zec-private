package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.SendTransactionProposal
import co.electriccoin.zcash.ui.common.ledger.LedgerProposalPipeline
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.repository.KeystoneProposalRepository
import co.electriccoin.zcash.ui.common.repository.ProposalStateSource
import co.electriccoin.zcash.ui.common.repository.ZashiProposalRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

class ObserveProposalUseCase(
    private val keystoneProposalRepository: KeystoneProposalRepository,
    private val ledgerProposalPipeline: LedgerProposalPipeline,
    private val zashiProposalRepository: ZashiProposalRepository,
    private val accountDataSource: AccountDataSource,
) {
    // Wait for initial wallet loading, but revoke the previous source if selection disappears.
    private val source: Flow<ProposalStateSource?> =
        accountDataSource.selectedAccount.dropWhile { it == null }.map { account ->
            when (account) {
                is KeystoneAccount -> keystoneProposalRepository
                is LedgerAccount -> ledgerProposalPipeline
                is ZodlAccount -> zashiProposalRepository
                is ViewOnlyAccount, null -> null
            }
        }

    operator fun invoke() = observeNullable().filterNotNull()

    fun filterSend() = this().filterIsInstance<SendTransactionProposal>()

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeNullable() = source.flatMapLatest { it?.transactionProposal ?: flowOf(null) }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeProgress() =
        source.flatMapLatest { current ->
            if (current == null) flowOf(null to null)
            else combine(current.transactionProposal, current.submitState, ::Pair)
        }
}
