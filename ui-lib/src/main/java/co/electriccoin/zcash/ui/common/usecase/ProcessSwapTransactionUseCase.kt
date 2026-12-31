package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.spackle.Twig
import co.electriccoin.zcash.ui.common.datasource.PaymentSubmissionAdmission
import co.electriccoin.zcash.ui.common.datasource.SwapTransactionProposal
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.repository.SwapFundingReservation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import co.electriccoin.zcash.ui.common.model.SubmitResult
import co.electriccoin.zcash.ui.common.repository.MetadataRepository
import co.electriccoin.zcash.ui.common.repository.SwapRepository
import kotlinx.coroutines.yield

class ProcessSwapTransactionUseCase(
    private val metadataRepository: MetadataRepository,
    private val swapRepository: SwapRepository,
    private val walletWriteAccess: WalletWriteAccess = WalletWriteAccess(),
) {
    internal var notifications = CoroutineScope(Dispatchers.IO + SupervisorJob())

    suspend fun submitReviewedFunding(
        proposal: SwapTransactionProposal,
        account: WalletAccount,
        permits: () -> Boolean,
        submit: suspend (PaymentSubmissionAdmission) -> SubmitResult,
    ): SubmitResult {
        val version = walletWriteAccess.token()
        val reservation = SwapFundingReservation(proposal, account, version, UUID.randomUUID().toString())
        val enteredSdk = AtomicBoolean(false)
        val missingAnchor = AtomicBoolean(false)
        val attempted = ConcurrentHashMap.newKeySet<String>()
        val checkFunding = {
            check(permits() && walletWriteAccess.permits(version)) { "The reviewed swap funding expired." }
        }
        checkFunding()
        try {
            val recorded = withContext(NonCancellable) { metadataRepository.reserveSwapFunding(reservation) }
            if (!recorded) throw SwapReservationRefusedException()
            currentCoroutineContext().ensureActive()
            checkFunding()
            val result = submit(PaymentSubmissionAdmission(
                beforeCreation = {
                    checkFunding()
                    check(enteredSdk.compareAndSet(false, true))
                },
                onMissingAnchor = { missingAnchor.set(true) },
                beforeFirstSubmission = checkFunding,
                onBroadcastAttempt = { attempted.add(it) },
                submitDeadline = proposal.quote.deadline,
            ))
            val handedOff = attempted.toSet()
            if (handedOff.isNotEmpty()) {
                notifications.launch {
                    walletWriteAccess.withDepositNotification(version) {
                        withTimeoutOrNull(DEPOSIT_NOTIFICATION_BUDGET) {
                            submitDepositTransactions(proposal, result, handedOff)
                        }
                    }
                }
            }
            return result
        } finally {
            if (!enteredSdk.get() || (missingAnchor.get() && attempted.isEmpty())) {
                // A cancelled write can have reached disk. Update only this exact reservation.
                withContext(NonCancellable) { metadataRepository.markSwapFundingNotSubmitted(reservation) }
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun submitDepositTransactions(
        transactionProposal: SwapTransactionProposal,
        result: SubmitResult,
        broadcastAttempts: Set<String>,
    ) {
        suspend fun submit(txId: String, transactionProposal: SwapTransactionProposal) {
            try {
                swapRepository.submitDepositTransaction(
                    txId = txId,
                    transactionProposal = transactionProposal
                )
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                Twig.warn { "Unable to notify the swap provider of the deposit" }
            }
        }

        result.txIds
            .filter { it.isNotEmpty() && it in broadcastAttempts }
            .forEach {
                submit(it, transactionProposal)
                yield()
            }
    }
}

internal class SwapReservationRefusedException :
    IllegalStateException("The swap is already tracked or tracking could not be saved.")

private val DEPOSIT_NOTIFICATION_BUDGET = 8.seconds
