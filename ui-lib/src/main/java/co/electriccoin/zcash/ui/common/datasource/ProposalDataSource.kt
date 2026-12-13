package co.electriccoin.zcash.ui.common.datasource

import co.electriccoin.zcash.ui.common.model.zcash.DonationPolicy
import cash.z.ecc.android.sdk.SdkSynchronizer
import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.exception.PcztException
import cash.z.ecc.android.sdk.exception.TransactionEncoderException
import cash.z.ecc.android.sdk.ext.convertZecToZatoshi
import cash.z.ecc.android.sdk.model.CreatedTransaction
import cash.z.ecc.android.sdk.model.Memo
import cash.z.ecc.android.sdk.model.Pczt
import cash.z.ecc.android.sdk.model.Proposal
import cash.z.ecc.android.sdk.model.TransactionSubmitResult
import cash.z.ecc.android.sdk.model.UnifiedSpendingKey
import cash.z.ecc.android.sdk.model.WalletAddress
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.android.sdk.model.ZecSend
import cash.z.ecc.android.sdk.model.proposeSend
import cash.z.ecc.android.sdk.type.AddressType
import co.electriccoin.lightwallet.client.model.LightWalletEndpoint
import co.electriccoin.zcash.spackle.Twig
import co.electriccoin.zcash.ui.common.model.NetworkDimension
import co.electriccoin.zcash.ui.common.model.SubmitResult
import co.electriccoin.zcash.ui.common.model.SwapQuote
import co.electriccoin.zcash.ui.common.model.VersionInfo
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.zip321MemoTextOrNull
import co.electriccoin.zcash.ui.common.model.requireSpendable
import co.electriccoin.zcash.ui.common.model.zcash.getTotalFeesUsd
import co.electriccoin.zcash.ui.common.model.zcash.getTotalFeesZatoshi
import co.electriccoin.zcash.ui.common.provider.LightWalletEndpointProvider
import co.electriccoin.zcash.ui.common.provider.WalletServerSelectionProvider
import co.electriccoin.zcash.ui.common.provider.WalletTransportAccess
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.runCatchingRecoverable
import co.electriccoin.zcash.ui.common.provider.whileSubmitting
import java.math.BigDecimal
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.zecdev.zip321.ZIP321
import org.zecdev.zip321.parser.ParserContext

interface ProposalDataSource {
    @Throws(TransactionProposalNotCreatedException::class, InsufficientFundsException::class)
    suspend fun createProposal(account: WalletAccount, send: ZecSend): RegularTransactionProposal

    @Throws(TransactionProposalNotCreatedException::class, InsufficientFundsException::class)
    suspend fun createZip321Proposal(account: WalletAccount, zip321Uri: String): Zip321TransactionProposal

    @Throws(TransactionProposalNotCreatedException::class, InsufficientFundsException::class)
    suspend fun createExactInputProposal(
        account: WalletAccount,
        send: ZecSend,
        quote: SwapQuote,
    ): ExactInputSwapTransactionProposal

    @Throws(TransactionProposalNotCreatedException::class, InsufficientFundsException::class)
    suspend fun createExactOutputProposal(
        account: WalletAccount,
        send: ZecSend,
        quote: SwapQuote,
    ): ExactOutputSwapTransactionProposal

    @Throws(TransactionProposalNotCreatedException::class, InsufficientFundsException::class)
    suspend fun createShieldProposal(approval: ShieldingApproval): ShieldTransactionProposal

    /**
     * Propagates the SDK's [PcztException.MultiStepProposalUnsupportedException] untouched: whether a
     * multi-step rejection means "TEX is unsupported on Keystone" depends on what the proposal was
     * for, which only the caller knows (see
     * [co.electriccoin.zcash.ui.common.repository.KeystoneProposalRepository.createPCZTFromProposal]).
     */
    @Throws(
        PcztException.CreatePcztFromProposalException::class,
        PcztException.MultiStepProposalUnsupportedException::class
    )
    suspend fun createPcztFromProposal(
        account: WalletAccount,
        proposal: Proposal,
        beforeCreation: () -> Unit = {},
    ): Pczt

    @Throws(PcztException.AddProofsToPcztException::class)
    suspend fun addProofsToPczt(pczt: Pczt, beforeProofs: () -> Unit): Pczt

    /** Checks ownership before SDK creation and enters the funding gate once before any broadcast. */
    suspend fun submitTransaction(
        pcztWithProofs: Pczt,
        pcztWithSignatures: Pczt,
        beforeCreation: () -> Unit = {},
        beforeFirstSubmission: () -> Unit = {},
    ): SubmitResult

    /** Checks ownership before SDK creation and enters the funding gate once before any broadcast. */
    suspend fun submitTransaction(
        proposal: Proposal,
        usk: UnifiedSpendingKey,
        beforeCreation: () -> Unit = {},
        beforeFirstSubmission: () -> Unit = {},
    ): SubmitResult

    @Throws(PcztException.RedactPcztForSignerException::class)
    suspend fun redactPcztForSigner(pczt: Pczt): Pczt
}

class TransactionProposalNotCreatedException(
    cause: Exception
) : Exception(cause)

class InsufficientFundsException(
    cause: Throwable? = null
) : Exception(cause)

class TexUnsupportedOnKSException : Exception("TEX addresses are unsupported on Keystone")

class UnsupportedZip321PaymentCountException : Exception("ZIP321 requests must contain exactly one payment")

/**
 * Every proposal it creates is for an account that can spend: a view-only account is refused with
 * [co.electriccoin.zcash.ui.common.model.AccountOperationUnsupportedException] before the SDK is
 * asked, whichever flow got this far.
 */
@Suppress("TooManyFunctions")
class ProposalDataSourceImpl(
    private val synchronizerProvider: SynchronizerProvider,
    private val lightWalletEndpointProvider: LightWalletEndpointProvider,
    private val walletServerSelectionProvider: WalletServerSelectionProvider,
    private val walletTransport: WalletTransportAccess = WalletTransportAccess(),
) : ProposalDataSource {
    override suspend fun createProposal(account: WalletAccount, send: ZecSend): RegularTransactionProposal =
        withContext(Dispatchers.IO) {
            account.requireSpendable()
            getOrThrow { synchronizer ->
                RegularTransactionProposal(
                    destination = send.destination,
                    amount = send.amount,
                    memo = send.memo,
                    proposal = synchronizer.proposeSend(account = account.sdkAccount, send = send).also { proposal ->
                        if (send.destination.address == DonationPolicy.recipient()) {
                            DonationPolicy.requireShielded(proposal, send)
                        }
                    },
                )
            }
        }

    override suspend fun createZip321Proposal(account: WalletAccount, zip321Uri: String): Zip321TransactionProposal =
        withContext(Dispatchers.IO) {
            account.requireSpendable()
            getOrThrow { synchronizer ->
                val payment =
                    when (
                        val request =
                            ZIP321
                                .request(
                                    uriString = zip321Uri,
                                    context =
                                        when (VersionInfo.NETWORK_DIMENSION) {
                                            NetworkDimension.MAINNET -> ParserContext.MAINNET
                                            NetworkDimension.TESTNET -> ParserContext.TESTNET
                                        },
                                    validatingRecipients = null
                                )
                    ) {
                        is ZIP321.ParserResult.Request -> {
                            // Review shows one payment; the SDK fulfills the entire URI.
                            if (request.paymentRequest.payments.size != 1) {
                                throw UnsupportedZip321PaymentCountException()
                            }
                            request.paymentRequest.payments.single()
                        }

                        else -> throw TransactionProposalNotCreatedException(
                            IllegalArgumentException("Invalid ZIP321 URI"),
                        )
                    }

                if (payment.nonNegativeAmount == null) {
                    throw TransactionProposalNotCreatedException(IllegalArgumentException("Null amount"))
                }

                val destination =
                    synchronizer
                        .validateAddress(payment.recipientAddress.value)
                        .toWalletAddress(payment.recipientAddress.value)

                Zip321TransactionProposal(
                    destination = destination,
                    amount =
                        payment.nonNegativeAmount
                            ?.toZecValueString()
                            ?.toBigDecimal()
                            .convertZecToZatoshi(),
                    memo = Memo(payment.memo?.data?.zip321MemoTextOrNull().orEmpty()),
                    proposal = synchronizer.proposeFulfillingPaymentUri(account = account.sdkAccount, uri = zip321Uri),
                    binaryMemoByteCount = payment.memo?.data?.takeIf { it.zip321MemoTextOrNull() == null }?.size,
                ).also { reviewed ->
                    if (reviewed.destination.address == DonationPolicy.recipient()) {
                        DonationPolicy.requireShielded(
                            reviewed.proposal, ZecSend(reviewed.destination, reviewed.amount, reviewed.memo, null)
                        )
                    }
                }
            }
        }

    override suspend fun createExactInputProposal(
        account: WalletAccount,
        send: ZecSend,
        quote: SwapQuote,
    ): ExactInputSwapTransactionProposal =
        withContext(Dispatchers.IO) {
            account.requireSpendable()
            getOrThrow { synchronizer ->
                ExactInputSwapTransactionProposal(
                    destination = send.destination,
                    amount = send.amount,
                    memo = send.memo,
                    proposal = synchronizer.proposeSend(account.sdkAccount, send),
                    quote = quote,
                    fundingAccount = account,
                )
            }
        }

    override suspend fun createExactOutputProposal(
        account: WalletAccount,
        send: ZecSend,
        quote: SwapQuote,
    ): ExactOutputSwapTransactionProposal =
        withContext(Dispatchers.IO) {
            account.requireSpendable()
            getOrThrow { synchronizer ->
                ExactOutputSwapTransactionProposal(
                    destination = send.destination,
                    amount = send.amount,
                    memo = send.memo,
                    proposal = synchronizer.proposeSend(account.sdkAccount, send),
                    quote = quote,
                    fundingAccount = account,
                )
            }
        }

    override suspend fun createShieldProposal(approval: ShieldingApproval): ShieldTransactionProposal =
        withContext(Dispatchers.IO) {
            val account = approval.account
            account.requireSpendable()
            getOrThrow { synchronizer ->
                approval.requireReadyToPropose()
                val newProposal =
                    synchronizer.proposeShielding(
                        account = account.sdkAccount,
                        shieldingThreshold = Zatoshi(DEFAULT_SHIELDING_THRESHOLD),
                        // Using empty string for memo to clear the default memo prefix value defined in the SDK
                        memo = "",
                        // Using null will select whichever of the account's trans. receivers has funds to shield
                        transparentReceiver = null
                    )

                newProposal
                    ?.let { ShieldTransactionProposal(proposal = it) }
                    ?: throw NullPointerException("transparent balance is zero or below `shieldingThreshold`")
            }
        }

    override suspend fun createPcztFromProposal(
        account: WalletAccount,
        proposal: Proposal,
        beforeCreation: () -> Unit,
    ): Pczt =
        withContext(Dispatchers.IO) {
            account.requireSpendable()
            walletTransport.whileOperating {
                val synchronizer = requireActiveSynchronizer()
                currentCoroutineContext().ensureActive()
                beforeCreation()
                synchronizer.createPcztFromProposal(
                    accountUuid = account.sdkAccount.accountUuid,
                    proposal = proposal,
                )
            }
        }

    override suspend fun addProofsToPczt(pczt: Pczt, beforeProofs: () -> Unit): Pczt =
        withContext(Dispatchers.IO) {
            walletTransport.whileSubmitting {
                val synchronizer = requireActiveSynchronizer()
                currentCoroutineContext().ensureActive()
                beforeProofs()
                synchronizer.addProofsToPczt(pczt)
            }
        }

    override suspend fun submitTransaction(
        pcztWithProofs: Pczt,
        pcztWithSignatures: Pczt,
        beforeCreation: () -> Unit,
        beforeFirstSubmission: () -> Unit,
    ): SubmitResult =
        submitTransactionInternal(MULTI_SUBMIT_PCZT_TAG, beforeCreation, beforeFirstSubmission) {
            it.broadcaster.createTransactionFromPczt(
                pcztWithProofs = pcztWithProofs,
                pcztWithSignatures = pcztWithSignatures,
            )
        }

    override suspend fun submitTransaction(
        proposal: Proposal,
        usk: UnifiedSpendingKey,
        beforeCreation: () -> Unit,
        beforeFirstSubmission: () -> Unit,
    ): SubmitResult =
        submitTransactionInternal(MULTI_SUBMIT_TAG, beforeCreation, beforeFirstSubmission) {
            it.broadcaster.createProposedTransactions(
                proposal = proposal,
                usk = usk,
            )
        }

    override suspend fun redactPcztForSigner(pczt: Pczt): Pczt =
        withContext(Dispatchers.IO) {
            walletTransport.whileOperating { requireActiveSynchronizer().redactPcztForSigner(pczt) }
        }

    private suspend fun submitTransactionInternal(
        logTag: String,
        beforeCreation: () -> Unit,
        beforeFirstSubmission: () -> Unit,
        block: suspend (Synchronizer) -> List<CreatedTransaction>
    ): SubmitResult =
        withContext(Dispatchers.IO) {
            walletTransport.whileSubmitting { lease ->
                val synchronizer = requireActiveSynchronizer()
                requireSubmissionEndpoints()
                beforeCreation()
                val transactions = runCatchingRecoverable { block(synchronizer) }
                    .getOrElse { return@whileSubmitting emptyList<CreatedTransaction>().uncertainSdkSubmission() }

                if (transactions.isEmpty()) {
                    return@whileSubmitting SubmitResult.Failure(
                        txIds = emptyList(),
                        code = MULTI_SUBMIT_EMPTY_TRANSACTION_CODE,
                        description = MULTI_SUBMIT_EMPTY_TRANSACTION_DESCRIPTION
                    )
                }

                val result = runCatchingRecoverable {
                    val endpoints = requireSubmissionEndpoints()
                    Twig.info {
                        "$logTag Created ${transactions.size} transaction(s); " +
                            "submitting to ${endpoints.size} endpoint(s)."
                    }
                    submitCreatedTransactions(
                        synchronizer = synchronizer,
                        transactions = transactions,
                        endpoints = endpoints,
                        logTag = logTag,
                        beforeFirstSubmission = beforeFirstSubmission,
                        lease = lease
                    ).toSubmitResult()
                }.getOrElse { return@whileSubmitting transactions.uncertainSdkSubmission() }
                if (synchronizer is SdkSynchronizer) {
                    runCatchingRecoverable {
                        synchronizer.refreshTransactions()
                        synchronizer.refreshAllBalances()
                    }.onFailure {
                        Twig.warn { "Unable to refresh wallet after submission (${it::class.simpleName})" }
                    }
                }
                if (result is SubmitResult.NonResubmittableError) transactions.uncertainSdkSubmission() else result
            }
        }

    private suspend fun submitCreatedTransactions(
        synchronizer: Synchronizer,
        transactions: List<CreatedTransaction>,
        endpoints: List<LightWalletEndpoint>,
        logTag: String,
        beforeFirstSubmission: () -> Unit,
        lease: WalletTransportAccess.Lease,
    ): List<TransactionSubmitResult> {
        val broadcasts = currentCoroutineContext()[SwapFundingBroadcasts]
        return MultiEndpointTransactionSubmitter(
            beforeFirstSubmission = beforeFirstSubmission,
            onDrained = lease.retainUntilDrain(),
            submit = { transaction, endpoint ->
                val broadcaster = synchronizer.broadcaster
                broadcasts?.record(TransactionSubmitResult.NotAttempted(transaction.txId).txIdString())
                broadcaster.submit(transaction, endpoint)
            }
        ).submitTransactions(
            transactions = transactions,
            endpoints = endpoints,
            logTag = logTag
        )
    }

    /**
     * Resolves which endpoints a created transaction is broadcast to. In automatic server-selection
     * mode this returns every bundled endpoint: broadcasting to all of them trades a small amount of
     * privacy (the transaction is sent to each bundled server, not just one) for higher reliability
     * and faster confirmation. Manual mode honors the user's explicit choice and submits only through
     * the selected endpoint.
     */
    private suspend fun requireSubmissionEndpoints(): List<LightWalletEndpoint> {
        val knownEndpoints = lightWalletEndpointProvider.getEndpoints()
        val selection = checkNotNull(walletServerSelectionProvider.getServerSelection())
        val isAutomatic =
            resolveIsServerSelectionAutomatic(
                isAutomaticPreference = selection.isAutomatic,
                currentEndpoint = selection.endpoint,
                knownEndpoints = knownEndpoints
            )
        val endpoints = if (isAutomatic) knownEndpoints else listOf(selection.endpoint)
        check(endpoints.isNotEmpty()) { "No wallet servers are available for this transaction." }
        return endpoints
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun <T : Any> getOrThrow(block: suspend (Synchronizer) -> T): T =
        try {
            walletTransport.whileOperating { block(requireActiveSynchronizer()) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: TransactionEncoderException.InsufficientFundsException) {
            throw InsufficientFundsException(e)
        } catch (e: TransactionProposalNotCreatedException) {
            throw e
        } catch (e: UnsupportedZip321PaymentCountException) {
            throw e
        } catch (e: Exception) {
            throw TransactionProposalNotCreatedException(e)
        }

    private suspend fun requireActiveSynchronizer(): Synchronizer =
        checkNotNull(walletTransport.current(synchronizerProvider)) {
            "The wallet is connecting to the selected server. Try again when it is ready."
        }

    private suspend fun AddressType.toWalletAddress(value: String) =
        when (this) {
            AddressType.Unified -> WalletAddress.Unified.new(value)
            AddressType.Shielded -> WalletAddress.Sapling.new(value)
            AddressType.Transparent -> WalletAddress.Transparent.new(value)
            AddressType.Tex -> WalletAddress.Tex.new(value)
            is AddressType.Invalid -> error("Invalid address type")
        }
}

/** Records the transaction IDs actually handed to a broadcaster for one reviewed swap. */
internal class SwapFundingBroadcasts : AbstractCoroutineContextElement(Key) {
    private val attempted = ConcurrentHashMap.newKeySet<String>()

    fun record(txId: String) {
        if (txId.isNotEmpty()) attempted.add(txId)
    }

    operator fun contains(txId: String): Boolean = txId in attempted

    companion object Key : CoroutineContext.Key<SwapFundingBroadcasts>
}

private fun List<CreatedTransaction>.uncertainSdkSubmission() = SubmitResult.GrpcFailure(
    txIds = map { TransactionSubmitResult.NotAttempted(it.txId).txIdString() },
    reason = SubmitResult.GrpcFailure.Reason.SDK_STATE_UNCERTAIN,
)

internal fun List<TransactionSubmitResult>.toSubmitResult(): SubmitResult {
    if (isEmpty()) {
        return SubmitResult.Failure(
            txIds = emptyList(),
            code = MULTI_SUBMIT_EMPTY_TRANSACTION_CODE,
            description = MULTI_SUBMIT_EMPTY_TRANSACTION_DESCRIPTION
        )
    }

    val successCount = count { it is TransactionSubmitResult.Success }
    val txIds = map { it.txIdString() }
    val failures = filterIsInstance<TransactionSubmitResult.Failure>()
    val hasNotAttempted = any { it is TransactionSubmitResult.NotAttempted }
    val hasTimeoutFailure =
        failures.any { it.grpcError && it.description == MULTI_SUBMIT_TIMEOUT_DESCRIPTION }
    val grpcFailureReason =
        if (hasTimeoutFailure) {
            SubmitResult.GrpcFailure.Reason.TIMEOUT
        } else {
            null
        }
    val grpcFailureDescription =
        if (hasTimeoutFailure) {
            MULTI_SUBMIT_TIMEOUT_DESCRIPTION
        } else {
            null
        }

    val firstNonGrpcFailure = failures.firstOrNull { !it.grpcError }

    return when {
        successCount == txIds.size -> {
            SubmitResult.Success(txIds = txIds)
        }

        hasNotAttempted -> {
            // The SDK can only retry a transaction after submit() registered an endpoint for it.
            // Keeping an untouched leg pending would promise a retry that cannot happen.
            SubmitResult.Partial(txIds = txIds, statuses = map { it.statusDescription() })
        }

        else -> {
            // Every non-accepted transaction was attempted, so its SDK retry plan remains active.
            // This includes server rejections: reporting a terminal partial failure would invite a
            // manual retry while background resubmission can still broadcast the same transaction.
            firstNonGrpcFailure?.let { failure ->
                Twig.warn { "Transaction submission remains pending after rejected code: ${failure.code}" }
            }
            SubmitResult.GrpcFailure(
                txIds = txIds,
                description = grpcFailureDescription,
                reason = grpcFailureReason
            )
        }
    }
}

private fun TransactionSubmitResult.statusDescription() =
    when (this) {
        is TransactionSubmitResult.Success -> {
            "success"
        }

        is TransactionSubmitResult.Failure -> {
            if (grpcError) {
                if (description == MULTI_SUBMIT_TIMEOUT_DESCRIPTION) {
                    MULTI_SUBMIT_TIMEOUT_DESCRIPTION
                } else {
                    MULTI_SUBMIT_GRPC_FAILURE_STATUS
                }
            } else {
                // Code only: the server-provided description must not flow into the partial-failure
                // support email. Matches the iOS Broadcaster integration, which redacts the rejection
                // message to "rejected code: <code>" so a privately configured server cannot leak.
                "$MULTI_SUBMIT_REJECTED_STATUS_PREFIX$code"
            }
        }

        is TransactionSubmitResult.NotAttempted -> {
            "notAttempted"
        }
    }

sealed interface TransactionProposal {
    val proposal: Proposal
}

sealed interface SendTransactionProposal : TransactionProposal {
    val destination: WalletAddress
    val amount: Zatoshi
    val memo: Memo
}

sealed interface SwapTransactionProposal : SendTransactionProposal {
    val quote: SwapQuote
    val fundingAccount: WalletAccount

    val totalFees: Zatoshi
        get() = quote.getTotalFeesZatoshi(proposal)

    val totalFeesUsd: BigDecimal
        get() = quote.getTotalFeesUsd(proposal)
}

class ShieldingApproval(
    val account: WalletAccount,
    private val hasShieldableBalance: () -> Boolean = { true },
    private val canStartProposal: () -> Boolean = { true },
    private val remainsCurrent: () -> Boolean,
) {
    fun isCurrent(): Boolean = remainsCurrent()

    fun requireCurrent() {
        check(isCurrent()) { "The shielding account changed. Review the current balance before shielding." }
    }

    fun isReadyToPropose() = isCurrent() && hasShieldableBalance() && canStartProposal()

    fun requireReadyToPropose() {
        check(isReadyToPropose()) { "Shielding requires the current account and an available transparent balance." }
    }
}

data class ShieldTransactionProposal(
    override val proposal: Proposal,
    val approval: ShieldingApproval? = null,
) : TransactionProposal

fun TransactionProposal.requireCurrentShieldingApproval() {
    if (this is ShieldTransactionProposal) checkNotNull(approval).requireCurrent()
}

data class RegularTransactionProposal(
    override val destination: WalletAddress,
    override val amount: Zatoshi,
    override val memo: Memo,
    override val proposal: Proposal,
    val isDonation: Boolean = false,
) : SendTransactionProposal

data class Zip321TransactionProposal(
    override val destination: WalletAddress,
    override val amount: Zatoshi,
    override val memo: Memo,
    override val proposal: Proposal,
    val binaryMemoByteCount: Int? = null,
) : SendTransactionProposal

data class ExactInputSwapTransactionProposal(
    override val destination: WalletAddress,
    override val amount: Zatoshi,
    override val memo: Memo,
    override val proposal: Proposal,
    override val quote: SwapQuote,
    override val fundingAccount: WalletAccount,
) : SwapTransactionProposal

data class ExactOutputSwapTransactionProposal(
    override val destination: WalletAddress,
    override val amount: Zatoshi,
    override val memo: Memo,
    override val proposal: Proposal,
    override val quote: SwapQuote,
    override val fundingAccount: WalletAccount,
) : SwapTransactionProposal

/**
 * IMMEDIATE-mode migration send-max: an ordinary send proposal (see
 * [cash.z.ecc.android.sdk.OrchardMigrationSdk.proposeImmediateMigration]) sweeping all spendable
 * Orchard funds into this account's own Ironwood receiver. There is no destination/memo to
 * validate, only an already-built [proposal].
 *
 * Both account types adopt it into the same shared submit pipeline every other send uses (see
 * `MigrationReviewVM.onConfirmImmediate`): a Keystone account routes it through the external-signer
 * QR flow, a software-key (Zashi) account through [ZashiProposalRepository.submit]. Either way the
 * generic Transaction Progress screen renders its sending/success states.
 */
data class MigrationSweepTransactionProposal(
    override val proposal: Proposal,
) : TransactionProposal

private const val DEFAULT_SHIELDING_THRESHOLD = 100000L
private const val MULTI_SUBMIT_TAG = "[MultiSubmit]"
private const val MULTI_SUBMIT_PCZT_TAG = "[MultiSubmit/PCZT]"
private const val MULTI_SUBMIT_EMPTY_TRANSACTION_CODE = -1
private const val MULTI_SUBMIT_EMPTY_TRANSACTION_DESCRIPTION = "No transactions created"
private const val MULTI_SUBMIT_GRPC_FAILURE_STATUS = "grpcFailure"
private const val MULTI_SUBMIT_REJECTED_STATUS_PREFIX = "rejected code: "
