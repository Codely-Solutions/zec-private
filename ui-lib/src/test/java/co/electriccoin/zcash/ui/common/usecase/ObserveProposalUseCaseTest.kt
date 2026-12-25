package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.TransactionProposal
import co.electriccoin.zcash.ui.common.ledger.LedgerProposalPipeline
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.SubmitResult
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccount
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.repository.KeystoneProposalRepository
import co.electriccoin.zcash.ui.common.repository.SubmitProposalState
import co.electriccoin.zcash.ui.common.repository.ZashiProposalRepository
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Keystone vs Zashi submission routing (MOB-1145): a Keystone-signed submission surfaces the
 * Keystone repository's submit state - including a resubmittable pending result and a partial result
 * (whose support data must be preserved) - while a Zashi submission uses the Zashi repository.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ObserveProposalUseCaseTest {
    private val zashiSuccess = SubmitProposalState.Result(SubmitResult.Success(txIds = listOf("z")))

    @Test
    fun keystoneAccountObservesKeystonePendingResult() =
        runTest {
            val keystonePending =
                SubmitProposalState.Result(
                    SubmitResult.GrpcFailure(txIds = listOf("ks"), reason = SubmitResult.GrpcFailure.Reason.TIMEOUT)
                )

            val useCase = useCase(account = mockk<KeystoneAccount>(), keystone = keystonePending, zashi = zashiSuccess)

            assertEquals(keystonePending, useCase.observeProgress().first().second)
        }

    @Test
    fun keystoneAccountObservesKeystonePartialResult() =
        runTest {
            val keystonePartial =
                SubmitProposalState.Result(
                    SubmitResult.Partial(txIds = listOf("a", "b"), statuses = listOf("success", "notAttempted"))
                )

            val useCase = useCase(account = mockk<KeystoneAccount>(), keystone = keystonePartial, zashi = zashiSuccess)

            assertEquals(keystonePartial, useCase.observeProgress().first().second)
        }

    @Test
    fun zashiAccountObservesZashiResult() =
        runTest {
            val keystonePending = SubmitProposalState.Result(SubmitResult.GrpcFailure(txIds = listOf("ks")))

            val useCase = useCase(account = mockk<ZodlAccount>(), keystone = keystonePending, zashi = zashiSuccess)

            assertEquals(zashiSuccess, useCase.observeProgress().first().second)
        }

    @Test
    fun switchesCannotPairAProposalWithAnotherBackendResult() = runTest {
        val selection = MutableStateFlow<WalletAccount?>(null)
        val software = mockk<TransactionProposal>()
        val hardware = mockk<TransactionProposal>()
        val pending = SubmitProposalState.Submitting
        val useCase = useCase(mockk<ZodlAccount>(), pending, zashiSuccess, selection, software, hardware)
        val seen = mutableListOf<Pair<TransactionProposal?, SubmitProposalState?>>()
        val published = mutableListOf<TransactionProposal?>()
        backgroundScope.launch { useCase.observeProgress().collect { seen.add(it) } }
        backgroundScope.launch { useCase.observeNullable().collect { published.add(it) } }
        runCurrent()
        assertEquals(0, seen.size)
        selection.value = mockk<ZodlAccount>()
        runCurrent()
        selection.value = mockk<KeystoneAccount>()
        runCurrent()
        selection.value = null
        runCurrent()
        selection.value = mockk<ViewOnlyAccount>()
        runCurrent()
        assertEquals(listOf(software to zashiSuccess, hardware to pending, null to null, null to null), seen)
        assertEquals(listOf(software, hardware, null, null), published)
    }

    private fun useCase(
        account: WalletAccount,
        keystone: SubmitProposalState?,
        zashi: SubmitProposalState?,
        selection: kotlinx.coroutines.flow.Flow<WalletAccount?> = flowOf(account),
        software: TransactionProposal = mockk(),
        hardware: TransactionProposal = mockk(),
    ) = ObserveProposalUseCase(
        keystoneProposalRepository = mockk<KeystoneProposalRepository> {
            every { transactionProposal } returns MutableStateFlow<TransactionProposal?>(hardware)
            every { submitState } returns MutableStateFlow(keystone)
        },
        ledgerProposalPipeline = mockk<LedgerProposalPipeline>(),
        zashiProposalRepository = mockk<ZashiProposalRepository> {
            every { transactionProposal } returns MutableStateFlow<TransactionProposal?>(software)
            every { submitState } returns MutableStateFlow(zashi)
        },
        accountDataSource = mockk<AccountDataSource> { every { selectedAccount } returns selection }
    )
}
