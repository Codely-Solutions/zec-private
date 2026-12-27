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
import co.electriccoin.zcash.ui.common.datasource.ProposalDataSource
import co.electriccoin.zcash.ui.common.datasource.SendTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.TexUnsupportedOnKSException
import co.electriccoin.zcash.ui.common.datasource.TransactionProposal
import co.electriccoin.zcash.ui.common.datasource.TransactionProposalNotCreatedException
import co.electriccoin.zcash.ui.common.datasource.Zip321TransactionProposal
import co.electriccoin.zcash.ui.common.model.KeystoneFirmwarePolicy
import co.electriccoin.zcash.ui.common.model.KeystoneFirmwareVersion
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.SubmitResult
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.model.SwapQuote
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.readKeystoneFwStamp
import co.electriccoin.zcash.ui.common.provider.KeystoneSDKException
import co.electriccoin.zcash.ui.common.provider.KeystoneSDKProvider
import com.sparrowwallet.hummingbird.UR
import com.sparrowwallet.hummingbird.UREncoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

@Suppress("TooManyFunctions")
interface KeystoneProposalRepository : HardwarePaymentApprovalRepository, MigrationSweepRepository {
    @Throws(TransactionProposalNotCreatedException::class, InsufficientFundsException::class)
    suspend fun createProposal(zecSend: ZecSend)

    @Throws(TransactionProposalNotCreatedException::class, InsufficientFundsException::class)
    suspend fun createExactInputSwapProposal(zecSend: ZecSend, quote: SwapQuote): ExactInputSwapTransactionProposal

    @Throws(TransactionProposalNotCreatedException::class, InsufficientFundsException::class)
    suspend fun createExactOutputSwapProposal(zecSend: ZecSend, quote: SwapQuote): ExactOutputSwapTransactionProposal

    @Throws(TransactionProposalNotCreatedException::class, InsufficientFundsException::class)
    suspend fun createZip321Proposal(zip321Uri: String): Zip321TransactionProposal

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
    suspend fun createPCZTEncoder(approval: HardwarePaymentApproval): UREncoder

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
        approval: HardwarePaymentApproval,
        permits: () -> Boolean,
    )

    fun discardUnsigned(id: String)

    fun clear()

    suspend fun getTransactionProposal(): TransactionProposal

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
    override val hardwarePayments =
        HardwarePaymentApprovals(scope, proposalDataSource, appAccess, walletWrites, transactionProposal)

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
            installPczt(prepared, owner.account, pczt, reviewOwned = true)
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

    private fun installPczt(
        proposal: TransactionProposal,
        account: WalletAccount,
        result: Pczt,
        reviewOwned: Boolean = false,
    ) {
        hardwarePayments.prepare(proposal, account, result, reviewOwned)
    }

    private fun TransactionProposal.paysTexAddress(): Boolean =
        this is SendTransactionProposal && destination is WalletAddress.Tex

    @Suppress("UseCheckOrError")
    override suspend fun createPCZTEncoder(approval: HardwarePaymentApproval): UREncoder =
        withContext(Dispatchers.IO) {
            check(hardwarePayments.find(approval.id) === approval) { "The hardware payment approval expired." }
            val pczt = approval.proposalPczt
            val redactedPczt = proposalDataSource.redactPcztForSigner(pczt.clonePczt())
            try {
                keystoneSDKProvider.generatePczt(pczt = redactedPczt.toByteArray())
            } catch (e: KeystoneSDKException) {
                throw IllegalStateException("Failed to generate PCZT encoder", e)
            }
        }

    override suspend fun parsePCZT(
        ur: UR,
        approval: HardwarePaymentApproval,
        permits: () -> Boolean,
    ) {
        val signature = withContext(Dispatchers.IO) {
            val parsed =
                try {
                    keystoneSDKProvider.parsePczt(ur)
                } catch (_: Exception) {
                    throw ParsePCZTException()
                }

            val stamp = parsed.readKeystoneFwStamp()
            val detected = stamp?.let(KeystoneFirmwareVersion::fromStamp)
            val outcome = KeystoneFirmwarePolicy.evaluate(detected, KeystoneFirmwareVersion.MINIMUM_SUPPORTED)
            if (outcome != KeystoneFirmwarePolicy.Outcome.OK) {
                throw KeystoneFirmwareBelowMinimumException(detected)
            }

            Pczt(parsed)
        }
        // Cancellation on return from IO must leave this approval available for a retry.
        check(permits() && hardwarePayments.acceptSignature(approval, signature)) {
            "The hardware payment approval expired."
        }
    }

    override suspend fun getTransactionProposal(): TransactionProposal = transactionProposal.filterNotNull().first()

    override fun discardUnsigned(id: String) {
        synchronized(transactionProposal) {
            synchronized(hardwarePayments) {
                if (id.isNotBlank() && hardwarePayments.unsignedApprovalId == id) {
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
                Twig.error { "Unable to create proposal" }
                replaceProposal(null)
                throw e
            } catch (e: InsufficientFundsException) {
                Twig.error { "Insufficient funds" }
                replaceProposal(null)
                throw e
            }
        replaceProposal(proposal)
        return proposal
    }
}
