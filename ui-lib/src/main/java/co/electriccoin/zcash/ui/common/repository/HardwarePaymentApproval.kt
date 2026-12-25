package co.electriccoin.zcash.ui.common.repository

import co.electriccoin.zcash.ui.common.datasource.PaymentDraftOwner
import co.electriccoin.zcash.ui.common.datasource.ShieldTransactionProposal
import cash.z.ecc.android.sdk.model.Pczt
import co.electriccoin.zcash.ui.common.datasource.ApprovedSdkPayment
import co.electriccoin.zcash.ui.common.datasource.PaymentSubmissionAdmission
import co.electriccoin.zcash.ui.common.datasource.ProposalDataSource
import co.electriccoin.zcash.ui.common.datasource.TransactionProposal
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.SubmitResult
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import co.electriccoin.zcash.ui.common.model.WalletAccount
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async

class PreparedHardwarePayment(
    val proposal: TransactionProposal,
    val account: WalletAccount,
    val pczt: Pczt,
    internal val proofs: Deferred<Pczt>,
    internal val permits: () -> Boolean,
) {
    suspend fun awaitProofs(): Pczt = proofs.await()
}

/** A device approval remains distinct even when a checked preparation is reused. */
class HardwarePaymentApproval internal constructor(
    val prepared: PreparedHardwarePayment,
    val reviewedQuote: SwapQuoteData.Success?,
    private val permitsWallet: () -> Boolean,
) {
    val id: String = UUID.randomUUID().toString()
    val proposal get() = prepared.proposal
    val account get() = prepared.account
    val proposalPczt get() = prepared.pczt
    internal var signature: Pczt? = null
    internal var submitted = false
    internal var discardPrefill: () -> Unit = {}

    fun quoteAllowsSigning(): Boolean = reviewedQuote?.canFund() != false

    fun retirePrefillAfterHandoff() {
        discardPrefill()
        discardPrefill = {}
    }

    internal fun permits(current: TransactionProposal?): Boolean = current === proposal && permitsWallet()
}

/** Automatic server selection must wait even before a private proposal is published. */
class ShieldPreparation {
    private val gate = Mutex()
    val isBusy get() = gate.isLocked

    suspend fun run(block: suspend () -> ShieldTransactionProposal): ShieldTransactionProposal =
        gate.withLock { block() }
}

/** Owns one preparation, its proof and the exact approval that accepted a signature. */
class HardwarePaymentApprovals(
    private val scope: CoroutineScope,
    private val proposals: ProposalDataSource,
    private val appAccess: AppAccessSession? = null,
    private val walletWriteAccess: WalletWriteAccess? = null,
    private val current: () -> TransactionProposal?,
) {
    val shielding = ShieldPreparation()

    private var prepared: PreparedHardwarePayment? = null
    private var approval: HardwarePaymentApproval? = null

    init {
        if (appAccess != null || walletWriteAccess != null) {
            val grantChanges = appAccess?.grantChanges() ?: flowOf(Unit)
            val walletChanges = walletWriteAccess?.admissionChanges ?: flowOf(Unit)
            scope.launch {
                combine(grantChanges, walletChanges) { _, _ -> Unit }.collect {
                    synchronized(this@HardwarePaymentApprovals) {
                        if (prepared?.permits?.invoke() == false) clear()
                    }
                }
            }
        }
    }

    @Synchronized
    fun prepare(proposal: TransactionProposal, account: WalletAccount, pczt: Pczt) {
        check(current() === proposal) { "The prepared payment changed." }
        prepared?.proofs?.cancel()
        approval = null
        val grant = appAccess?.capture()
        val generation = walletWriteAccess?.token()
        val permits = {
            (appAccess == null || grant?.invoke() == true) &&
                (generation == null || walletWriteAccess.permits(generation))
        }
        check(permits()) { "The wallet changed before signing preparation." }
        val proof = scope.async {
            check(permits()) { "The wallet changed before proof preparation." }
            proposals.addProofsToPczt(Pczt(pczt.toByteArray().copyOf()))
        }
        prepared = PreparedHardwarePayment(proposal, account, pczt, proof, permits)
    }

    @Synchronized
    fun approve(
        expected: TransactionProposal,
        account: WalletAccount,
        quote: SwapQuoteData.Success?,
        permits: () -> Boolean,
    ): HardwarePaymentApproval {
        val artifact = checkNotNull(preparedPayment()) { "The payment has no signing preparation." }
        check(artifact.proposal === expected && current() === expected &&
            artifact.account.sdkAccount.accountUuid == account.sdkAccount.accountUuid && permits()) {
            "The reviewed payment changed before signing."
        }
        return HardwarePaymentApproval(artifact, quote, permits).also { approval = it }
    }

    @Synchronized
    fun preparedPayment(): PreparedHardwarePayment? =
        prepared?.takeIf { current() === it.proposal && it.permits() }

    @Synchronized
    fun find(id: String): HardwarePaymentApproval? =
        approval?.takeIf { it.id == id && it.prepared.permits() && it.permits(current()) }

    // Empty identifies an unbound preparation. A signed or submitted approval cannot be discarded here.
    internal val unsignedApprovalId: String?
        @Synchronized get() {
            val active = approval ?: return if (prepared != null) "" else null
            return active.id.takeIf { active.signature == null && !active.submitted }
        }

    @Synchronized
    fun acceptSignature(expected: HardwarePaymentApproval, signature: Pczt): Boolean {
        if (find(expected.id) !== expected || expected.signature != null || expected.submitted) return false
        expected.signature = signature
        return true
    }

    @Synchronized
    fun releaseSignature(expected: HardwarePaymentApproval) {
        if (approval === expected && !expected.submitted) expected.signature = null
    }

    @Synchronized
    fun hasSignature(expected: HardwarePaymentApproval): Boolean =
        find(expected.id) === expected && expected.signature != null && !expected.submitted

    suspend fun submit(expected: HardwarePaymentApproval, admission: PaymentSubmissionAdmission): SubmitResult {
        val signed = synchronized(this) {
            if (!hasSignature(expected)) throw CancellationException("The hardware payment is no longer signed.")
            expected.submitted = true
            checkNotNull(expected.signature)
        }
        val proofs = expected.prepared.awaitProofs()
        val checkApproval = {
            check(find(expected.id) === expected) { "The hardware payment approval expired." }
        }
        return proposals.submitApprovedTransaction(
            ApprovedSdkPayment.Hardware(proofs, signed),
            PaymentSubmissionAdmission(
                beforeCreation = {
                    checkApproval()
                    admission.beforeCreation()
                },
                beforeFirstSubmission = {
                    checkApproval()
                    admission.beforeFirstSubmission()
                },
                onBroadcastAttempt = admission.onBroadcastAttempt,
            )
        )
    }

    @Synchronized
    fun finish(expected: HardwarePaymentApproval) {
        if (approval === expected) clear(expected.proposal)
    }

    @Synchronized
    fun clear(expected: TransactionProposal? = null) {
        if (expected != null && prepared?.proposal !== expected) return
        approval = null
        prepared?.proofs?.cancel()
        prepared = null
    }

}

interface HardwarePaymentApprovalRepository : OwnedPaymentDraftRepository {
    suspend fun prepareShield(owner: PaymentDraftOwner): ShieldTransactionProposal

    val hardwarePayments: HardwarePaymentApprovals

    suspend fun submitHardwarePayment(
        approval: HardwarePaymentApproval,
        admission: PaymentSubmissionAdmission,
    ): SubmitResult
}
