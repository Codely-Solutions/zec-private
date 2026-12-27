package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.TransactionProposal
import co.electriccoin.zcash.ui.common.ledger.LedgerProposalPipeline
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccount
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.repository.KeystoneProposalRepository
import co.electriccoin.zcash.ui.common.repository.ZashiProposalRepository
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ObserveProposalUseCaseTest {
    @Test
    fun switchingAccountsRevokesThePreviousProposal() = runTest {
        val selection = MutableStateFlow<WalletAccount?>(null)
        val software = mockk<TransactionProposal>()
        val hardware = mockk<TransactionProposal>()
        val useCase = ObserveProposalUseCase(
            keystoneProposalRepository = mockk<KeystoneProposalRepository> {
                every { transactionProposal } returns MutableStateFlow<TransactionProposal?>(hardware)
            },
            ledgerProposalPipeline = mockk<LedgerProposalPipeline>(),
            zashiProposalRepository = mockk<ZashiProposalRepository> {
                every { transactionProposal } returns MutableStateFlow<TransactionProposal?>(software)
            },
            accountDataSource = mockk<AccountDataSource> { every { selectedAccount } returns selection }
        )
        val published = mutableListOf<TransactionProposal?>()
        backgroundScope.launch { useCase.observeNullable().collect { published.add(it) } }
        runCurrent()
        assertEquals(0, published.size)
        selection.value = mockk<ZodlAccount>()
        runCurrent()
        selection.value = mockk<KeystoneAccount>()
        runCurrent()
        selection.value = null
        runCurrent()
        selection.value = mockk<ViewOnlyAccount>()
        runCurrent()
        assertEquals(listOf(software, hardware, null, null), published)
    }
}
