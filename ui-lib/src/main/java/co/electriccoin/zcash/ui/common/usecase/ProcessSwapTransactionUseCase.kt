package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.spackle.Twig
import co.electriccoin.zcash.ui.common.datasource.SwapFundingBroadcasts
import co.electriccoin.zcash.ui.common.datasource.SwapTransactionProposal
import co.electriccoin.zcash.ui.common.model.SubmitResult
import co.electriccoin.zcash.ui.common.model.SwapStatus
import co.electriccoin.zcash.ui.common.model.near.NearSwapQuote
import co.electriccoin.zcash.ui.common.model.near.reviewedIdentity
import co.electriccoin.zcash.ui.common.provider.SwapDepositNotificationOwner
import co.electriccoin.zcash.ui.common.provider.SwapRequestAdmission
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.provider.runCatchingRecoverable
import co.electriccoin.zcash.ui.common.repository.MetadataRepository
import co.electriccoin.zcash.ui.common.repository.SwapRepository
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.lang.ref.WeakReference
import java.time.Instant
import java.util.concurrent.atomic.AtomicReference

class ProcessSwapTransactionUseCase(
    private val metadataRepository: MetadataRepository,
    private val swapRepository: SwapRepository,
    private val walletWriteAccess: WalletWriteAccess = WalletWriteAccess(),
    // private val ephemeralAddressRepository: EphemeralAddressRepository,
) {
    private val fundingMutex = Mutex()
    // Keep successful reservations in memory for the lifetime of the funding pipeline.
    private val reservedReferences = mutableMapOf<String, FundingReservation>()

    private suspend fun reserveFunding(
        transactionProposal: SwapTransactionProposal,
        walletWriteToken: Long,
        broadcasts: SwapFundingBroadcasts,
        validateFunding: () -> Unit,
    ): Instant = fundingMutex.withLock {
        validateFunding()
        val reference = transactionProposal.destination.address
        val fundingAccount = transactionProposal.fundingAccount
        check(
            reference !in reservedReferences &&
                metadataRepository.getSwapMetadata(reference, fundingAccount, walletWriteToken) == null
        ) {
            "This swap is already tracked. Check its status before funding."
        }
        validateFunding()
        val createdAt = Instant.now()
        writeFundingReservation(transactionProposal, walletWriteToken, createdAt)
        reservedReferences[reference] = FundingReservation(
            WeakReference(transactionProposal), walletWriteToken, broadcasts,
        )
        val selectedSwapAsset = transactionProposal.quote.destinationAsset
        metadataRepository.addSwapAssetToHistory(
            tokenTicker = selectedSwapAsset.tokenTicker,
            chainTicker = selectedSwapAsset.chainTicker,
            account = fundingAccount,
            walletWriteToken = walletWriteToken,
        )
        createdAt
    }

    suspend fun submitReservedFunding(
        proposal: SwapTransactionProposal,
        validateFunding: () -> Unit,
        submit: suspend (enterSdk: () -> Unit, enterEndpoint: () -> Unit) -> SubmitResult,
    ): SubmitResult {
        val generation = walletWriteAccess.token()
        val validate = {
            check(walletWriteAccess.permits(generation)) { "The wallet changed before swap funding" }
            validateFunding()
        }
        val broadcasts = SwapFundingBroadcasts()
        val createdAt = reserveFunding(proposal, generation, broadcasts, validate)
        val admission = AtomicReference(FundingAdmission.RESERVED)
        try {
            validate()
            return withContext(broadcasts) {
                submit(
                    {
                        validate()
                        check(admission.compareAndSet(FundingAdmission.RESERVED, FundingAdmission.SDK_ENTERED))
                    },
                    {
                        validate()
                        check(admission.compareAndSet(FundingAdmission.SDK_ENTERED, FundingAdmission.ENDPOINT_ENTERED))
                    },
                )
            }
        } finally {
            if (admission.getAndSet(FundingAdmission.CLOSED) == FundingAdmission.RESERVED) {
                // After SDK entry a signed transaction can be stored for SDK background submission.
                recordUnsubmittedFundingSafely(proposal, generation, createdAt)
            }
        }
    }

    private enum class FundingAdmission { RESERVED, SDK_ENTERED, ENDPOINT_ENTERED, CLOSED }
    private data class FundingReservation(
        val proposal: WeakReference<SwapTransactionProposal>,
        val generation: Long,
        val broadcasts: SwapFundingBroadcasts,
    )

    private suspend fun writeFundingReservation(
        proposal: SwapTransactionProposal,
        generation: Long,
        createdAt: Instant,
    ) {
        var acknowledged = false
        try {
            // Finish the write before inspecting it if the caller loses its acknowledgement.
            withContext(NonCancellable) { writePendingTracking(proposal, generation, createdAt) }
            currentCoroutineContext().ensureActive()
            acknowledged = true
        } finally {
            if (!acknowledged) recordUnsubmittedFundingSafely(proposal, generation, createdAt)
        }
    }

    private suspend fun recordUnsubmittedFundingSafely(
        proposal: SwapTransactionProposal,
        generation: Long,
        createdAt: Instant,
    ): Unit = withContext(NonCancellable) {
        val identity = proposal.quote.reviewedIdentity() ?: return@withContext
        repeat(OUTCOME_WRITE_ATTEMPTS) {
            val saved = runCatchingRecoverable {
                // Apply the outcome to the exact write without needing a separate synced read.
                metadataRepository.markSwapFundingNotSubmitted(
                    depositAddress = proposal.destination.address,
                    createdAt = createdAt,
                    reviewedIdentity = identity,
                    account = proposal.fundingAccount,
                    walletWriteToken = generation,
                )
            }.getOrDefault(false)
            if (saved) return@withContext
        }
        Twig.warn { "Unable to confirm the unsubmitted swap funding outcome was saved" }
    }

    suspend operator fun invoke(transactionProposal: SwapTransactionProposal, result: SubmitResult) {
        val reservation = fundingMutex.withLock {
            reservedReferences[transactionProposal.destination.address]
                ?.takeIf { it.proposal.get() === transactionProposal }
        } ?: return
        submitDepositTransactions(transactionProposal, result, reservation)
    }

    // private suspend fun invalidateEphemeralAddress(result: SubmitResult) {
    //     when (result) {
    //         is SubmitResult.Failure,
    //         is SubmitResult.GrpcFailure,
    //         is SubmitResult.Success -> ephemeralAddressRepository.invalidate()
    //
    //         is SubmitResult.Partial -> {
    //             // do nothing
    //         }
    //     }
    // }

    private suspend fun writePendingTracking(
        transactionProposal: SwapTransactionProposal,
        walletWriteToken: Long,
        reservationCreatedAt: Instant,
    ) {
        check(metadataRepository.markTxAsSwap(
            depositAddress = transactionProposal.destination.address,
            provider = transactionProposal.quote.provider,
            totalFees = transactionProposal.totalFees,
            totalFeesUsd = transactionProposal.totalFeesUsd,
            amountOutFormatted = transactionProposal.quote.amountOutFormatted,
            origin = transactionProposal.quote.originAsset,
            destination = transactionProposal.quote.destinationAsset,
            mode = transactionProposal.quote.mode,
            status = SwapStatus.PENDING,
            reviewedIdentity = transactionProposal.quote.reviewedIdentity(),
            signedQuoteEvidence = (transactionProposal.quote as? NearSwapQuote)?.response?.signedEvidence,
            account = transactionProposal.fundingAccount,
            walletWriteToken = walletWriteToken,
            reservationCreatedAt = reservationCreatedAt,
        )) { "Unable to save swap tracking before funding" }
    }

    private suspend fun submitDepositTransactions(
        transactionProposal: SwapTransactionProposal,
        result: SubmitResult,
        reservation: FundingReservation,
    ) {
        val owner = SwapDepositNotificationOwner(walletWriteAccess, reservation.generation)
        result.txIds
            .filter { it in reservation.broadcasts }
            .distinct()
            .forEach { txId ->
                if (!owner.permits()) return
                runCatchingRecoverable {
                    withContext(SwapRequestAdmission(depositOwner = owner)) {
                        swapRepository.submitDepositTransaction(txId, transactionProposal)
                    }
                }.onFailure {
                    Twig.warn { "Unable to notify swap provider of deposit" }
                }
                yield()
            }
    }
}

private const val OUTCOME_WRITE_ATTEMPTS = 3
