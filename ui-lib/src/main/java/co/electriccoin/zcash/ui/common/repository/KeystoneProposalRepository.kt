package co.electriccoin.zcash.ui.common.repository

import co.electriccoin.zcash.ui.common.datasource.prepareOwnedShield
import co.electriccoin.zcash.ui.common.datasource.ShieldTransactionProposal
import cash.z.ecc.android.sdk.exception.PcztException
import cash.z.ecc.android.sdk.model.Pczt
import cash.z.ecc.android.sdk.model.Proposal
import cash.z.ecc.android.sdk.model.WalletAddress
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.android.sdk.model.ZecSend
import co.electriccoin.zcash.spackle.Twig
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.ExactInputSwapTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.ExactOutputSwapTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.InsufficientFundsException
import co.electriccoin.zcash.ui.common.datasource.MigrationSweepTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.PaymentDraft
import co.electriccoin.zcash.ui.common.datasource.PaymentDraftOwner
import co.electriccoin.zcash.ui.common.datasource.preparePayment
import co.electriccoin.zcash.ui.common.datasource.publishOwnedPayment
import co.electriccoin.zcash.ui.common.datasource.requireOwnedPaymentSlot
import co.electriccoin.zcash.ui.common.datasource.PaymentSubmissionAdmission
import co.electriccoin.zcash.ui.common.datasource.ProposalDataSource
import co.electriccoin.zcash.ui.common.datasource.SendTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.TexUnsupportedOnKSException
import co.electriccoin.zcash.ui.common.datasource.TransactionProposal
import co.electriccoin.zcash.ui.common.datasource.SwapTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.TransactionProposalNotCreatedException
import co.electriccoin.zcash.ui.common.datasource.Zip321TransactionProposal
import co.electriccoin.zcash.ui.common.model.KeystoneFirmwarePolicy
import co.electriccoin.zcash.ui.common.model.KeystoneFirmwareVersion
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.SubmitResult
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.model.SwapQuote
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZecSwapComposition
import co.electriccoin.zcash.ui.common.model.readKeystoneFwStamp
import co.electriccoin.zcash.ui.common.provider.KeystoneSDKException
import co.electriccoin.zcash.ui.common.provider.KeystoneSDKProvider
import com.sparrowwallet.hummingbird.UR
import com.sparrowwallet.hummingbird.UREncoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

@Suppress("TooManyFunctions")
interface KeystoneProposalRepository : HardwarePaymentApprovalRepository, ProposalStateSource {
    @Throws(TransactionProposalNotCreatedException::class, InsufficientFundsException::class)
    suspend fun createProposal(zecSend: ZecSend)

    @Throws(TransactionProposalNotCreatedException::class, InsufficientFundsException::class)
    suspend fun createExactInputSwapProposal(zecSend: ZecSend, quote: SwapQuote): ExactInputSwapTransactionProposal

    @Throws(TransactionProposalNotCreatedException::class, InsufficientFundsException::class)
    suspend fun createExactOutputSwapProposal(zecSend: ZecSend, quote: SwapQuote): ExactOutputSwapTransactionProposal

    @Throws(TransactionProposalNotCreatedException::class, InsufficientFundsException::class)
    suspend fun createZip321Proposal(zip321Uri: String): Zip321TransactionProposal

    /**
     * Adopts an already-built migration send-max [Proposal] (see
     * [cash.z.ecc.android.sdk.OrchardMigrationSdk.proposeImmediateMigration]) so [createPCZTFromProposal]
     * can build a Keystone PCZT from it exactly as it would from any other proposal.
     */
    fun setMigrationSweepProposal(proposal: Proposal, amount: Zatoshi)

    /**
     * The SDK rejects any multi-step proposal for PCZT generation. That rejection is surfaced as
     * [TexUnsupportedOnKSException] only when the current proposal actually pays a TEX (ZIP-320)
     * address — the one flow where a multi-step proposal is the expected shape. For every other
     * proposal (shielding, migration sweeps), the raw
     * [PcztException.MultiStepProposalUnsupportedException] propagates so a TEX-specific error can
     * never be shown for a failure unrelated to TEX.
     */
    @Throws(
        PcztException.CreatePcztFromProposalException::class,
        PcztException.MultiStepProposalUnsupportedException::class,
        TexUnsupportedOnKSException::class
    )
    suspend fun createPCZTFromProposal()

    @Throws(IllegalStateException::class)
    suspend fun createPCZTEncoder(approval: HardwarePaymentApproval? = null): UREncoder

    /**
     * Parses a Keystone-signed PCZT and enforces the firmware minimum-version gate (MOB-1510).
     * Firmware >= 2.4.6 stamps its raw internal version into the signed PCZT's proprietary
     * fields; this normalizes that stamp to display numbering and refuses signatures from
     * firmware below [KeystoneFirmwareVersion.MINIMUM_SUPPORTED] (or too old to stamp a version
     * at all) before they can reach submission.
     */
    @Throws(ParsePCZTException::class)
    suspend fun parsePCZT(
        ur: UR,
        approval: HardwarePaymentApproval? = null,
        permits: () -> Boolean = { true },
    )

    suspend fun submit(): SubmitResult

    fun discardUnsigned(id: String, legacy: PreparedHardwarePayment?)

    fun clear()

    suspend fun getTransactionProposal(): TransactionProposal

    fun getProposalPCZT(): Pczt?
}

class ParsePCZTException : Exception()

/**
 * The scanned signed PCZT came from Keystone firmware below
 * [KeystoneFirmwareVersion.MINIMUM_SUPPORTED]. [detected] is `null` when the firmware is too old
 * to stamp its version at all.
 */
class KeystoneFirmwareBelowMinimumException(
    val detected: KeystoneFirmwareVersion?
) : Exception(
        "Keystone firmware ${detected ?: "unstamped"} is below minimum supported " +
            "${KeystoneFirmwareVersion.MINIMUM_SUPPORTED}"
    )

sealed interface SubmitProposalState {
    data object Submitting : SubmitProposalState

    data class Result(
        val submitResult: SubmitResult
    ) : SubmitProposalState
}

@Suppress("TooManyFunctions")
class KeystoneProposalRepositoryImpl(
    private val accountDataSource: AccountDataSource,
    private val proposalDataSource: ProposalDataSource,
    private val keystoneSDKProvider: KeystoneSDKProvider,
    appAccess: AppAccessSession? = null,
    walletWrites: WalletWriteAccess? = null,
) : KeystoneProposalRepository {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    override val transactionProposal = MutableStateFlow<TransactionProposal?>(null)

    override val submitState = MutableStateFlow<SubmitProposalState?>(null)
    override val hardwarePayments = HardwarePaymentApprovals(scope, proposalDataSource, appAccess, walletWrites) {
        transactionProposal.value
    }

    private var pcztWithSignatures: Pczt? = null


    override suspend fun createProposal(zecSend: ZecSend) {
        createProposalInternal {
            proposalDataSource.createProposal(
                account = accountDataSource.getSelectedAccount(),
                send = zecSend
            )
        }
    }

    override suspend fun createExactInputSwapProposal(
        zecSend: ZecSend,
        quote: SwapQuote,
    ): ExactInputSwapTransactionProposal =
        createProposalInternal {
            proposalDataSource.createExactInputProposal(
                account = accountDataSource.getSelectedAccount(),
                send = zecSend,
                quote = quote
            )
        }

    override suspend fun createExactOutputSwapProposal(
        zecSend: ZecSend,
        quote: SwapQuote,
    ): ExactOutputSwapTransactionProposal =
        createProposalInternal {
            proposalDataSource.createExactOutputProposal(
                account = accountDataSource.getSelectedAccount(),
                send = zecSend,
                quote = quote
            )
        }

    override suspend fun createZip321Proposal(zip321Uri: String): Zip321TransactionProposal =
        createProposalInternal {
            proposalDataSource.createZip321Proposal(
                account = accountDataSource.getSelectedAccount(),
                zip321Uri = zip321Uri
            )
        }

    override suspend fun prepareShield(owner: PaymentDraftOwner): ShieldTransactionProposal =
        hardwarePayments.shielding.run {
            transactionProposal.prepareOwnedShield(
                owner, proposalDataSource, ::createReviewPczt, ::installPczt, ::clear
            )
        }

    override fun setMigrationSweepProposal(proposal: Proposal, amount: Zatoshi) {
        replaceProposal(MigrationSweepTransactionProposal(amount, proposal))
    }

    override suspend fun preparePayment(draft: PaymentDraft, owner: PaymentDraftOwner): SendTransactionProposal {
        val previous = transactionProposal.value
        val prepared = proposalDataSource.preparePayment(owner, draft)
        transactionProposal.requireOwnedPaymentSlot(owner, previous)
        val pczt = createReviewPczt(prepared, owner.account)
        transactionProposal.publishOwnedPayment(owner, previous, prepared) {
            installPczt(prepared, owner.account, pczt)
        }
        return prepared
    }

    override suspend fun createPCZTFromProposal() {
        val proposed = getTransactionProposal()
        val account = accountDataSource.getSelectedAccount()
        val pczt = createReviewPczt(proposed, account)
        synchronized(transactionProposal) {
            check(transactionProposal.value === proposed) { "The prepared transaction changed." }
            installPczt(proposed, account, pczt)
        }
    }

    private suspend fun createReviewPczt(proposal: TransactionProposal, account: WalletAccount): Pczt =
        try {
            proposalDataSource.createPcztFromProposal(account, proposal.proposal)
        } catch (error: PcztException.MultiStepProposalUnsupportedException) {
            if (proposal.paysTexAddress()) throw TexUnsupportedOnKSException() else throw error
        }

    private fun installPczt(proposal: TransactionProposal, account: WalletAccount, result: Pczt) {
        hardwarePayments.prepare(proposal, account, result)
        pcztWithSignatures = null
    }

    private fun TransactionProposal.paysTexAddress(): Boolean =
        this is SendTransactionProposal && destination is WalletAddress.Tex

    @Suppress("UseCheckOrError")
    override suspend fun createPCZTEncoder(approval: HardwarePaymentApproval?): UREncoder =
        withContext(Dispatchers.IO) {
            if (approval != null) {
                check(hardwarePayments.find(approval.id) === approval) { "The hardware payment approval expired." }
            }
            val pczt = checkNotNull(approval?.proposalPczt ?: getProposalPCZT()) { "Proposal not created" }
            val redactedPczt = proposalDataSource.redactPcztForSigner(pczt.clonePczt())
            try {
                keystoneSDKProvider.generatePczt(pczt = redactedPczt.toByteArray())
            } catch (e: KeystoneSDKException) {
                throw IllegalStateException("Failed to generate PCZT encoder", e)
            }
        }

    override suspend fun parsePCZT(
        ur: UR,
        approval: HardwarePaymentApproval?,
        permits: () -> Boolean,
    ) =
        withContext(Dispatchers.IO) {
            val parsed =
                try {
                    keystoneSDKProvider.parsePczt(ur)
                } catch (_: Exception) {
                    throw ParsePCZTException()
                }

            val stamp = parsed.readKeystoneFwStamp()
            val detected = stamp?.let(KeystoneFirmwareVersion::fromStamp)
            val outcome = KeystoneFirmwarePolicy.evaluate(detected, KeystoneFirmwareVersion.MINIMUM_SUPPORTED)
            val logMessage = {
                "Keystone firmware on signed PCZT: raw stamp ${stamp ?: "absent"}, normalized " +
                    "${detected ?: "unknown"} (required ${KeystoneFirmwareVersion.MINIMUM_SUPPORTED}) -> $outcome"
            }
            if (outcome != KeystoneFirmwarePolicy.Outcome.OK) {
                Twig.warn(logMessage)
                throw KeystoneFirmwareBelowMinimumException(detected)
            } else {
                Twig.info(logMessage)
            }

            if (approval == null) {
                pcztWithSignatures = Pczt(parsed)
            } else {
                check(permits() && hardwarePayments.acceptSignature(approval, Pczt(parsed))) {
                    "The hardware payment approval expired."
                }
            }
        }

    @Suppress("UseCheckOrError", "ThrowingExceptionsWithoutMessageOrCause", "TooGenericExceptionCaught")
    override suspend fun submit(): SubmitResult =
        scope
            .async {
                val transactionProposal = transactionProposal.value
                val pcztWithSignatures = pcztWithSignatures

                if (transactionProposal == null || pcztWithSignatures == null) {
                    val cause = IllegalStateException("Transaction proposal is null")
                    submitState.update { SubmitProposalState.Result(SubmitResult.Error(cause)) }
                    throw cause
                } else {
                    submitState.update { SubmitProposalState.Submitting }
                    try {
                        val prepared = checkNotNull(hardwarePayments.preparedPayment()) {
                            "The payment has no signing preparation."
                        }
                        val pcztWithProofs = prepared.awaitProofs()
                        check(prepared.proposal === transactionProposal &&
                            hardwarePayments.preparedPayment() === prepared) {
                            "The prepared payment changed."
                        }
                        if (transactionProposal is SwapTransactionProposal) {
                            ZecSwapComposition.validate(transactionProposal.quote)
                        }
                        val result =
                            proposalDataSource.submitTransaction(
                                pcztWithProofs = pcztWithProofs,
                                pcztWithSignatures = pcztWithSignatures
                            )
                        submitState.update { SubmitProposalState.Result(result) }
                        result
                    } catch (e: Exception) {
                        val result = SubmitResult.Error(e)
                        submitState.update { SubmitProposalState.Result(result) }
                        throw e
                    }
                }
            }.await()

    @Suppress("TooGenericExceptionCaught")
    override suspend fun submitHardwarePayment(
        approval: HardwarePaymentApproval,
        admission: PaymentSubmissionAdmission,
    ): SubmitResult {
        check(hardwarePayments.hasSignature(approval)) { "The approved payment has no signature." }
        submitState.value = SubmitProposalState.Submitting
        return try {
            hardwarePayments.submit(approval, admission).also {
                if (transactionProposal.value === approval.proposal) submitState.value = SubmitProposalState.Result(it)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (transactionProposal.value === approval.proposal) {
                submitState.value = SubmitProposalState.Result(SubmitResult.Error(error))
            }
            throw error
        } finally {
            hardwarePayments.finish(approval)
        }
    }

    override suspend fun getTransactionProposal(): TransactionProposal = transactionProposal.filterNotNull().first()

    override fun getProposalPCZT(): Pczt? = hardwarePayments.preparedPayment()?.pczt

    override fun discardUnsigned(id: String, legacy: PreparedHardwarePayment?) {
        synchronized(transactionProposal) {
            synchronized(hardwarePayments) {
                val matches = id.isNotEmpty() || (legacy != null && hardwarePayments.preparedPayment() === legacy)
                if (matches && pcztWithSignatures == null && hardwarePayments.unsignedApprovalId == id) {
                    clearCurrent()
                }
            }
        }
    }

    override fun clear(expected: TransactionProposal) = synchronized(transactionProposal) {
        if (transactionProposal.value === expected) clearCurrent()
    }

    override fun clear() = synchronized(transactionProposal) { clearCurrent() }

    private fun clearCurrent() {
        hardwarePayments.clear()
        transactionProposal.update { null }
        submitState.update { null }
        pcztWithSignatures = null
    }

    private fun replaceProposal(replacement: TransactionProposal?) = synchronized(transactionProposal) {
        hardwarePayments.clear()
        transactionProposal.value = replacement
    }

    private inline fun <T : TransactionProposal> createProposalInternal(block: () -> T): T {
        val proposal =
            try {
                block()
            } catch (e: TransactionProposalNotCreatedException) {
                Twig.error(e) { "Unable to create proposal" }
                replaceProposal(null)
                throw e
            } catch (e: InsufficientFundsException) {
                Twig.error(e) { "Insufficient funds" }
                replaceProposal(null)
                throw e
            }
        replaceProposal(proposal)
        return proposal
    }
}
