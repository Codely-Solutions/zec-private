package co.electriccoin.zcash.ui.common.datasource

import co.electriccoin.zcash.ui.common.model.SHIELDING_THRESHOLD_ZATOSHI
import co.electriccoin.zcash.ui.common.model.zcash.DonationPolicy
import cash.z.ecc.android.sdk.SdkSynchronizer
import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.exception.PcztException
import cash.z.ecc.android.sdk.exception.TransactionEncoderException
import cash.z.ecc.android.sdk.ext.convertZecToZatoshi
import cash.z.ecc.android.sdk.model.CreatedTransaction
import cash.z.ecc.android.sdk.model.Memo
import cash.z.ecc.android.sdk.model.MemoContent
import cash.z.ecc.android.sdk.model.RecipientAddress
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import kotlinx.coroutines.CancellationException
import cash.z.ecc.android.sdk.model.Pczt
import cash.z.ecc.android.sdk.model.Proposal
import cash.z.ecc.android.sdk.model.TransactionSubmitResult
import cash.z.ecc.android.sdk.model.WalletAddress
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.android.sdk.model.ZecSend
import cash.z.ecc.android.sdk.model.proposeSend
import cash.z.wallet.sdk.internal.ffi.ProposalOuterClass
import cash.z.wallet.sdk.internal.ffi.ProposalOuterClass.ValuePool
import cash.z.ecc.sdk.model.WalletRelay
import co.electriccoin.lightwallet.client.model.LightWalletEndpoint
import co.electriccoin.zcash.spackle.Twig
import co.electriccoin.zcash.ui.common.model.NetworkDimension
import co.electriccoin.zcash.ui.common.model.SubmitResult
import co.electriccoin.zcash.ui.common.model.SwapQuote
import co.electriccoin.zcash.ui.common.model.VersionInfo
import co.electriccoin.zcash.ui.common.model.paymentRecipient
import co.electriccoin.zcash.ui.common.model.plainPqPayment
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.requireSpendable
import co.electriccoin.zcash.ui.common.model.zcash.getTotalFeesUsd
import co.electriccoin.zcash.ui.common.model.zcash.getTotalFeesZatoshi
import co.electriccoin.zcash.ui.common.provider.IsServerSelectionAutomaticProvider
import co.electriccoin.zcash.ui.common.provider.LightWalletEndpointProvider
import co.electriccoin.zcash.ui.common.provider.PersistableWalletProvider
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.WalletTransportAccess
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import java.math.BigDecimal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds
import org.zecdev.zip321.ZIP321
import org.zecdev.zip321.parser.ParserContext

interface ProposalDataSource : TransactionSubmissionDataSource {
    suspend fun createShieldedMax(account: ZodlAccount, draft: PaymentDraft.ShieldedMax): RegularTransactionProposal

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
    suspend fun createShieldProposal(account: WalletAccount): ShieldTransactionProposal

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
    suspend fun createPcztFromProposal(account: WalletAccount, proposal: Proposal): Pczt

    @Throws(PcztException.AddProofsToPcztException::class)
    suspend fun addProofsToPczt(pczt: Pczt): Pczt

    @Throws(PcztException.RedactPcztForSignerException::class)
    suspend fun redactPcztForSigner(pczt: Pczt): Pczt
}

interface TransactionSubmissionDataSource {
    suspend fun submitApprovedTransaction(
        payment: ApprovedSdkPayment,
        admission: PaymentSubmissionAdmission,
    ): SubmitResult
}

sealed interface ApprovedSdkPayment {
    data class Software(val proposal: Proposal, val signer: PaymentSigner) : ApprovedSdkPayment

    data class Hardware(val proofs: Pczt, val signatures: Pczt) : ApprovedSdkPayment
}

class PaymentSubmissionAdmission(
    val beforeCreation: () -> Unit,
    val beforeFirstSubmission: () -> Unit,
    val onBroadcastAttempt: (String) -> Unit = {},
    val submitDeadline: kotlin.time.Instant? = null,
    val onMissingAnchor: () -> Unit = {},
) {
    internal fun guardedBy(guard: () -> Unit) = PaymentSubmissionAdmission(
        beforeCreation = {
            guard()
            beforeCreation()
        },
        beforeFirstSubmission = {
            guard()
            beforeFirstSubmission()
        },
        onBroadcastAttempt = onBroadcastAttempt,
        submitDeadline = submitDeadline,
        onMissingAnchor = onMissingAnchor,
    )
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
    private val isServerSelectionAutomaticProvider: IsServerSelectionAutomaticProvider,
    private val persistableWalletProvider: PersistableWalletProvider,
    private val walletTransport: WalletTransportAccess = WalletTransportAccess(),
    private val walletWriteAccess: WalletWriteAccess = WalletWriteAccess(),
) : ProposalDataSource {
    override suspend fun createShieldedMax(
        account: ZodlAccount,
        draft: PaymentDraft.ShieldedMax,
    ): RegularTransactionProposal = withContext(Dispatchers.IO) {
        val available = checkNotNull(account.requireSpendable().spendableShieldedBalance)
        require(available.value > 0 && draft.address != DonationPolicy.recipient())
        getOrThrow { sdk ->
            val recipient = RecipientAddress.new(draft.address, sdk.network)
            val memo = draft.memo.takeIf { it.isNotEmpty() }?.let { MemoContent.fromString(it) }
            val proposal = sdk.proposeSendMax(account.sdkAccount, recipient, memo, draft.sizeBound)
                .requireCompatibleSaplingInputs()
            currentCoroutineContext().ensureActive()
            val amount = proposal.totalPaymentAmount()
            proposal.requireShieldedMax(available, amount)
            val checked = sdk.paymentRecipient(draft.address, account, amount, memo != null)
            RegularTransactionProposal(checked, amount, Memo(draft.memo), proposal, isShieldedMax = true)
        }
    }

    override suspend fun createProposal(account: WalletAccount, send: ZecSend): RegularTransactionProposal =
        withContext(Dispatchers.IO) {
            account.requireSpendable()
            getOrThrow { synchronizer ->
                val checked = synchronizer.paymentRecipient(
                    send.destination.address, account, send.amount, send.memo.value.isNotEmpty()
                )
                RegularTransactionProposal(
                    destination = checked,
                    amount = send.amount,
                    memo = send.memo,
                    proposal = synchronizer.proposeSend(account = account.sdkAccount, send = send).also { proposal ->
                        proposal.requireCompatibleSaplingInputs()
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
                synchronizer.plainPqPayment(zip321Uri)?.let { request ->
                    val amount = request.zatoshi
                    val destination = synchronizer.paymentRecipient(request.address, account, amount, hasMemo = false)
                    require(destination is WalletAddress.TPQ && destination.address != DonationPolicy.recipient())
                    val send = ZecSend(destination = destination, amount = amount, memo = Memo(""), proposal = null)
                    return@getOrThrow Zip321TransactionProposal(
                        destination, amount, send.memo,
                        synchronizer.proposeSend(account = account.sdkAccount, send = send)
                            .requireCompatibleSaplingInputs()
                    )
                }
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

                val amount = payment.nonNegativeAmount?.toZecValueString()?.toBigDecimal().convertZecToZatoshi()
                val destination = synchronizer.paymentRecipient(
                    payment.recipientAddress.value, account, amount, payment.memo != null
                )

                Zip321TransactionProposal(
                    destination = destination,
                    amount = amount,
                    memo = Memo(payment.memo?.data?.decodeToString(throwOnInvalidSequence = true) ?: ""),
                    proposal = synchronizer.proposeFulfillingPaymentUri(account = account.sdkAccount, uri = zip321Uri)
                        .requireCompatibleSaplingInputs(),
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
                    proposal = synchronizer.proposeSend(account.sdkAccount, send).requireCompatibleSaplingInputs(),
                    quote = quote,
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
                    proposal = synchronizer.proposeSend(account.sdkAccount, send).requireCompatibleSaplingInputs(),
                    quote = quote,
                )
            }
        }

    override suspend fun createShieldProposal(account: WalletAccount): ShieldTransactionProposal =
        withContext(Dispatchers.IO) {
            account.requireSpendable()
            getOrThrow { synchronizer ->
                val newProposal =
                    synchronizer.proposeShielding(
                        account = account.sdkAccount,
                        shieldingThreshold = Zatoshi(SHIELDING_THRESHOLD_ZATOSHI),
                        // Using empty string for memo to clear the default memo prefix value defined in the SDK
                        memo = "",
                        // Using null will select whichever of the account's trans. receivers has funds to shield
                        transparentReceiver = null
                    )

                newProposal
                    ?.let { ShieldTransactionProposal(proposal = it.requireCompatibleSaplingInputs()) }
                    ?: throw NullPointerException("transparent balance is zero or below `shieldingThreshold`")
            }
        }

    override suspend fun createPcztFromProposal(account: WalletAccount, proposal: Proposal): Pczt =
        withContext(Dispatchers.IO) {
            account.requireSpendable()
            synchronizerProvider.getSynchronizer().createPcztFromProposal(
                accountUuid = account.sdkAccount.accountUuid,
                proposal = proposal
            )
        }

    override suspend fun addProofsToPczt(pczt: Pczt): Pczt =
        withContext(Dispatchers.IO) {
            synchronizerProvider
                .getSynchronizer()
                .addProofsToPczt(pczt)
        }

    override suspend fun submitApprovedTransaction(
        payment: ApprovedSdkPayment,
        admission: PaymentSubmissionAdmission,
    ): SubmitResult =
        when (payment) {
            is ApprovedSdkPayment.Software -> submitTransactionInternal(MULTI_SUBMIT_TAG, admission) { sync, admit ->
                try {
                    payment.signer.create(sync.broadcaster, payment.proposal, admission.submitDeadline, admit)
                } catch (error: TransactionEncoderException.AnchorNotFoundException) {
                    // Native creation resolves every anchor before storing any transaction in the proposal.
                    admission.onMissingAnchor()
                    throw error
                }
            }

            is ApprovedSdkPayment.Hardware ->
                submitTransactionInternal(MULTI_SUBMIT_PCZT_TAG, admission) { sync, admit ->
                    admit()
                    sync.broadcaster.createTransactionFromPczt(
                        pcztWithProofs = payment.proofs,
                        pcztWithSignatures = payment.signatures,
                        submitDeadline = admission.submitDeadline,
                    )
                }
        }

    override suspend fun redactPcztForSigner(pczt: Pczt): Pczt =
        withContext(Dispatchers.IO) {
            synchronizerProvider
                .getSynchronizer()
                .redactPcztForSigner(pczt)
        }

    @Suppress("CyclomaticComplexMethod", "TooGenericExceptionCaught")
    private suspend fun submitTransactionInternal(
        logTag: String,
        admission: PaymentSubmissionAdmission,
        block: suspend (Synchronizer, () -> Unit) -> List<CreatedTransaction>
    ): SubmitResult =
        withContext(Dispatchers.IO) {
            walletTransport.whileOperating { lease ->
                val synchronizer = checkNotNull(withTimeoutOrNull(SUBMISSION_SYNC_TIMEOUT) {
                    walletTransport.awaitWalletEngine { synchronizerProvider.getSynchronizer() }
                }) { "Wallet synchronizer is unavailable" }
                check(getSubmissionEndpoints().isNotEmpty()) { "No submission endpoint is available" }
                check(synchronizerProvider.isCurrentSynchronizer(synchronizer))
                currentCoroutineContext().ensureActive()
                var entered = false
                val context = currentCoroutineContext()
                val transactions = submissionAttempt {
                    block(synchronizer) {
                        context.ensureActive()
                        check(synchronizerProvider.isCurrentSynchronizer(synchronizer))
                        admission.beforeCreation()
                        entered = true
                    }
                }.getOrElse {
                    if (!entered || it is TransactionEncoderException.AnchorNotFoundException) {
                        throw it
                    }
                    return@whileOperating emptyList<CreatedTransaction>().uncertainSdkSubmission()
                }

                if (transactions.isEmpty()) {
                    return@whileOperating SubmitResult.Failure(
                        txIds = emptyList(),
                        code = MULTI_SUBMIT_EMPTY_TRANSACTION_CODE,
                        description = MULTI_SUBMIT_EMPTY_TRANSACTION_DESCRIPTION
                    )
                }

                val result = submissionAttempt {
                    val endpoints = getSubmissionEndpoints()
                    check(endpoints.isNotEmpty())
                    submitCreatedTransactions(
                        synchronizer = synchronizer,
                        transactions = transactions,
                        endpoints = endpoints,
                        logTag = logTag,
                        beforeFirstSubmission = {
                            check(synchronizerProvider.isCurrentSynchronizer(synchronizer))
                            admission.beforeFirstSubmission()
                        },
                        lease = lease,
                        onBroadcastAttempt = admission.onBroadcastAttempt,
                    ).toSubmitResult()
                }.getOrElse {
                    // Created transactions can remain pending until expiry even when access was revoked
                    // before broadcast. Refresh Activity and balances only on the owning engine.
                    val uncertain = transactions.uncertainSdkSubmission()
                    if (!synchronizerProvider.isCurrentSynchronizer(synchronizer)) return@whileOperating uncertain
                    uncertain
                }

                if (synchronizer is SdkSynchronizer) {
                    submissionAttempt {
                        synchronizer.refreshTransactions()
                        synchronizer.refreshAllBalances()
                    }.onFailure {
                        Twig.warn { "Could not refresh wallet after submission" }
                    }
                }

                result
            }
        }

    private suspend fun submitCreatedTransactions(
        synchronizer: Synchronizer,
        transactions: List<CreatedTransaction>,
        endpoints: List<LightWalletEndpoint>,
        logTag: String,
        beforeFirstSubmission: () -> Unit,
        lease: WalletTransportAccess.Lease,
        onBroadcastAttempt: (String) -> Unit,
    ): List<TransactionSubmitResult> =
        MultiEndpointTransactionSubmitter(
            onDrained = lease.retainUntilDrain(),
            beforeFirstSubmission = beforeFirstSubmission,
            submit = { transaction, endpoint ->
                val broadcaster = synchronizer.broadcaster
                currentCoroutineContext().ensureActive()
                onBroadcastAttempt(TransactionSubmitResult.NotAttempted(transaction.txId).txIdString())
                broadcaster.submit(transaction, endpoint)
            }
        ).submitTransactions(
            transactions = transactions,
            endpoints = endpoints,
            logTag = logTag
        )

    /**
     * Resolves which endpoints a created transaction is broadcast to. In automatic server-selection
     * mode this returns every bundled endpoint: broadcasting to all of them trades a small amount of
     * privacy (the transaction is sent to each bundled server, not just one) for higher reliability
     * and faster confirmation. Manual mode honors the user's explicit choice and submits only through
     * the selected endpoint.
     */
    internal suspend fun getSubmissionEndpoints(): List<LightWalletEndpoint> {
        val knownEndpoints = lightWalletEndpointProvider.getEndpoints()
        // Read the pair under the same lock as manual selection. Release it before any network I/O.
        val selection = walletWriteAccess.write(walletWriteAccess.token()) {
            persistableWalletProvider.requirePersistableWallet().endpoint to isServerSelectionAutomaticProvider.get()
        }
        val (currentEndpoint, automatic) = checkNotNull(selection) { "Wallet unavailable during server selection" }
        if (!WalletRelay.canValidate(currentEndpoint)) return emptyList()
        val isAutomatic =
            resolveIsServerSelectionAutomatic(
                isAutomaticPreference = automatic,
                currentEndpoint = currentEndpoint,
                knownEndpoints = knownEndpoints
            )
        return if (isAutomatic) knownEndpoints else listOf(currentEndpoint)
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend inline fun <T : Any> getOrThrow(block: (Synchronizer) -> T): T =
        try {
            val synchronizer = synchronizerProvider.getSynchronizer()
            block(synchronizer)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: TransactionEncoderException.InsufficientFundsException) {
            throw InsufficientFundsException(e)
        } catch (e: TransactionProposalNotCreatedException) {
            throw e
        } catch (e: UnsupportedZip321PaymentCountException) {
            throw e
        } catch (e: Exception) {
            throw TransactionProposalNotCreatedException(e)
        }
}

// An SDK operation can be cancelled while its caller is still active. Keep the result of an
// accepted broadcast across a failed refresh, and never infer that creation was rolled back.
@Suppress("TooGenericExceptionCaught")
private suspend inline fun <T> submissionAttempt(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (error: Exception) {
        currentCoroutineContext().ensureActive()
        Result.failure(error)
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
            // Report this attempt only. Slipstream can still submit a stored leg after a restart.
            SubmitResult.Partial(txIds = txIds, statuses = map { it.statusDescription() })
        }

        else -> {
            // A single endpoint cannot decide the outcome. Progress and history observe the
            // SDK's aggregate rejection verdict, which can change after a late acceptance.
            firstNonGrpcFailure?.let { failure ->
                Twig.warn { "Transaction submission received code: ${failure.code}" }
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

// Payment outputs alone determine recipient visibility. Inputs and change belong to the sender.
internal fun Proposal.hasTransparentPayment(): Boolean =
    ProposalOuterClass.Proposal.parseFrom(toByteArray()).stepsList.any { step ->
        step.paymentOutputPoolsList.any { it.valuePool == ValuePool.Transparent }
    }

sealed class SwapTransactionProposal : SendTransactionProposal {
    abstract val quote: SwapQuote

    // The quote refreshes every second. Decode the immutable SDK proposal only once per payment.
    internal val paysTransparent by lazy { proposal.hasTransparentPayment() }

    val totalFees: Zatoshi
        get() = quote.getTotalFeesZatoshi(proposal)

    val totalFeesUsd: BigDecimal
        get() = quote.getTotalFeesUsd(proposal)
}

data class ShieldTransactionProposal(
    override val proposal: Proposal,
) : TransactionProposal

data class RegularTransactionProposal(
    override val destination: WalletAddress,
    override val amount: Zatoshi,
    override val memo: Memo,
    override val proposal: Proposal,
    val isDonation: Boolean = false,
    val isShieldedMax: Boolean = false,
) : SendTransactionProposal

data class Zip321TransactionProposal(
    override val destination: WalletAddress,
    override val amount: Zatoshi,
    override val memo: Memo,
    override val proposal: Proposal
) : SendTransactionProposal

data class ExactInputSwapTransactionProposal(
    override val destination: WalletAddress,
    override val amount: Zatoshi,
    override val memo: Memo,
    override val proposal: Proposal,
    override val quote: SwapQuote,
) : SwapTransactionProposal()

data class ExactOutputSwapTransactionProposal(
    override val destination: WalletAddress,
    override val amount: Zatoshi,
    override val memo: Memo,
    override val proposal: Proposal,
    override val quote: SwapQuote,
) : SwapTransactionProposal()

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
    val amount: Zatoshi,
    override val proposal: Proposal,
) : TransactionProposal

private val SUBMISSION_SYNC_TIMEOUT = 8.seconds
private const val MULTI_SUBMIT_TAG = "[MultiSubmit]"
private const val MULTI_SUBMIT_PCZT_TAG = "[MultiSubmit/PCZT]"
private const val MULTI_SUBMIT_EMPTY_TRANSACTION_CODE = -1
private const val MULTI_SUBMIT_EMPTY_TRANSACTION_DESCRIPTION = "No transactions created"
private const val MULTI_SUBMIT_GRPC_FAILURE_STATUS = "grpcFailure"
private const val MULTI_SUBMIT_REJECTED_STATUS_PREFIX = "rejected code: "

// ZIP 219 applies to each transaction, including change, even if net Sapling value decreases.
private fun Proposal.requireCompatibleSaplingInputs(): Proposal {
    val decoded = ProposalOuterClass.Proposal.parseFrom(toByteArray())
    for (step in decoded.stepsList) {
        val paysSapling = step.paymentOutputPoolsList.any { it.valuePool == ValuePool.Sapling }
        val returnsSapling = step.balance.proposedChangeList.any { it.valuePool == ValuePool.Sapling }
        if (paysSapling || returnsSapling) {
            require(step.inputsCount > 0 && step.inputsList.all {
                it.hasReceivedOutput() && it.receivedOutput.valuePool == ValuePool.Sapling
            }) { "Sapling outputs require Sapling inputs only" }
        }
    }
    return this
}

// Never expand a tap to include a later deposit or substitute public coins for shielded funds.
internal fun Proposal.requireShieldedMax(available: Zatoshi, amount: Zatoshi) {
    require(amount.value > 0 && amount + totalFeeRequired() == available)
    val steps = ProposalOuterClass.Proposal.parseFrom(toByteArray()).stepsList
    require(steps.sumOf { it.paymentOutputPoolsCount } == 1)
    val inputs = steps.flatMap { it.inputsList }.filter { it.hasReceivedOutput() }
    require(inputs.isNotEmpty() && inputs.all {
        when (it.receivedOutput.valuePool) {
            ValuePool.Sapling, ValuePool.Orchard, ValuePool.Ironwood -> true
            else -> false
        }
    })
    require(inputs.fold(0L) { sum, input -> Math.addExact(sum, input.receivedOutput.value) } == available.value)
}
