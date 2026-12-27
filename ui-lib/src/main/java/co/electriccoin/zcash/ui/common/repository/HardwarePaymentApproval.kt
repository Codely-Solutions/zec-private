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
import kotlinx.coroutines.flow.MutableStateFlow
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
    internal val reviewOwned: Boolean,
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
    private val slot: MutableStateFlow<TransactionProposal?>,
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
                    // Match publication order. Release a revoked unsigned slot before losing its owner.
                    synchronized(slot) {
                        synchronized(this@HardwarePaymentApprovals) {
                            if (prepared?.permits?.invoke() == false) {
                                val abandoned = prepared?.takeIf {
                                    (it.reviewOwned || approval != null) && unsignedApprovalId != null
                                }
                                clear()
                                if (abandoned != null && slot.value === abandoned.proposal) slot.value = null
                            }
                        }
                    }
                }
            }
        }
    }

    @Synchronized
    fun prepare(
        proposal: TransactionProposal,
        account: WalletAccount,
        pczt: Pczt,
        reviewOwned: Boolean = false,
    ) {
        check(slot.value === proposal) { "The prepared payment changed." }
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
            if (!permits()) throw CancellationException("The wallet changed before proof preparation.")
            proposals.addProofsToPczt(Pczt(pczt.toByteArray().copyOf()))
        }
        prepared = PreparedHardwarePayment(proposal, account, pczt, proof, reviewOwned, permits)
    }

    @Synchronized
    fun approve(
        expected: TransactionProposal,
        account: WalletAccount,
        quote: SwapQuoteData.Success?,
        permits: () -> Boolean,
    ): HardwarePaymentApproval {
        val artifact = checkNotNull(preparedPayment()) { "The payment has no signing preparation." }
        check(artifact.proposal === expected && slot.value === expected &&
            artifact.account.sdkAccount.accountUuid == account.sdkAccount.accountUuid && permits()) {
            "The reviewed payment changed before signing."
        }
        return HardwarePaymentApproval(artifact, quote, permits).also { approval = it }
    }

    @Synchronized
    fun preparedPayment(): PreparedHardwarePayment? =
        prepared?.takeIf { slot.value === it.proposal && it.permits() }

    @Synchronized
    fun find(id: String): HardwarePaymentApproval? =
        approval?.takeIf { it.id == id && it.prepared.permits() && it.permits(slot.value) }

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
        require(expected.quoteAllowsSigning()) { "The payment quote expired during proof preparation." }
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

    // Ledger opens above an existing review. Only shielding has no underlying review to retry.
    // Decide under the same monitor as acceptSignature so a late device response cannot lose its handoff.
    fun cancelLedgerApproval(id: String, forRepair: Boolean = false): Boolean = synchronized(slot) {
        synchronized(this) {
            val active = approval
            when {
                active == null || active.id != id -> !forRepair
                forRepair && (find(id) !== active || !active.quoteAllowsSigning()) -> false
                active.signature != null || active.submitted -> false
                else -> {
                    approval = null
                    if (active.proposal is ShieldTransactionProposal && slot.value === active.proposal) {
                        clear()
                        slot.value = null
                    }
                    true
                }
            }
        }
    }

    // Progress owns the result. Retire only this payment, even if locking revoked the approval.
    fun clear(finished: HardwarePaymentApproval? = null) = synchronized(slot) {
        synchronized(this) {
            if (finished == null || approval === finished || prepared == null) {
                approval = null
                prepared?.proofs?.cancel()
                prepared = null
                if (finished != null && slot.value === finished.proposal) slot.value = null
            }
        }
    }

}

interface HardwarePaymentApprovalRepository : OwnedPaymentDraftRepository {
    suspend fun prepareShield(owner: PaymentDraftOwner): ShieldTransactionProposal

    val hardwarePayments: HardwarePaymentApprovals

    suspend fun submitHardwarePayment(
        approval: HardwarePaymentApproval,
        admission: PaymentSubmissionAdmission,
    ): SubmitResult = hardwarePayments.submit(approval, admission)
}
