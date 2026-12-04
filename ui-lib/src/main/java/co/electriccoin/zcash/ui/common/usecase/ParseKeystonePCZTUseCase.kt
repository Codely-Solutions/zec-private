package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.spackle.Twig
import co.electriccoin.zcash.ui.common.provider.KeystoneSDKException
import co.electriccoin.zcash.ui.common.provider.KeystoneSDKProvider
import co.electriccoin.zcash.ui.common.repository.KeystoneProposalRepository
import com.keystone.module.DecodeResult
import com.sparrowwallet.hummingbird.UR
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class ParseKeystonePCZTUseCase(
    private val submitKSProposal: SubmitKSProposalUseCase,
    private val keystoneProposalRepository: KeystoneProposalRepository,
    keystoneSDKProvider: KeystoneSDKProvider,
) : BaseKeystoneScanner(keystoneSDKProvider) {
    override suspend fun onSuccess(ur: UR, scanSessionId: String?) =
        submit(ur, checkNotNull(scanSessionId), admission = null)

    internal suspend fun scanFrom(result: String, preparationId: String, admission: KeystoneScanAdmission) =
        invoke(result, admission.decoderSessionId, permitsFrame = admission.permits) { ur ->
            submit(ur, preparationId, admission)
        }

    private suspend fun submit(ur: UR, preparationId: String, admission: KeystoneScanAdmission?) {
        val permits = admission?.permits ?: { true }
        keystoneProposalRepository.acceptPCZT(ur, preparationId, permits) { proposal, reviewedQuote ->
            submitKSProposal(proposal, preparationId, admission?.sourceEntryId, reviewedQuote)
            admission?.afterSubmission?.invoke()
        }
    }
}

internal class KeystoneScanAdmission(
    val sourceEntryId: String,
    val decoderSessionId: String,
    val permits: () -> Boolean,
    val afterSubmission: () -> Unit,
)

abstract class BaseKeystoneScanner(
    protected val keystoneSDKProvider: KeystoneSDKProvider,
) {
    private val mutex = Mutex()

    private var activeScanSessionId: String? = null
    private var latestResult: ParseKeystoneQrResult? = null
    private var decoderNeedsReset = false

    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    suspend operator fun invoke(
        result: String,
        scanSessionId: String? = null,
        permitsFrame: () -> Boolean = { true },
        handleComplete: (suspend (UR) -> Unit)? = null,
    ): ParseKeystoneQrResult =
        withSemaphore {
            if (!permitsFrame()) throw CancellationException("The scanner visit ended before decoding.")
            resetDecoderForNewSession(scanSessionId)
            val latest = latestResult
            if (latest != null && latest.isFinished) {
                latest
            } else {
                val decodedResult = decodeResult(result)
                if (!permitsFrame()) throw CancellationException("The scanner visit ended during decoding.")
                val ur = decodedResult.ur

                Twig.info { "=========> progress ur: ${decodedResult.progress}" }

                val new =
                    if (ur != null) {
                        try {
                            handleComplete?.invoke(ur) ?: onSuccess(ur, scanSessionId)
                            ParseKeystoneQrResult(
                                progress = decodedResult.progress,
                                isFinished = true
                            )
                        } catch (e: Exception) {
                            Twig.warn(e) { "Keystone scan onSuccess(ur) failed, resetting decoder" }
                            @Suppress("TooGenericExceptionCaught", "SwallowedException")
                            try {
                                keystoneSDKProvider.resetQRDecoder()
                            } catch (resetException: KeystoneSDKException) {
                                decoderNeedsReset = true
                                Twig.warn(resetException) { "Failed to reset QR decoder" }
                            }
                            latestResult =
                                ParseKeystoneQrResult(
                                    progress = 0,
                                    isFinished = false
                                )
                            throw e
                        }
                    } else {
                        ParseKeystoneQrResult(
                            progress = decodedResult.progress,
                            isFinished = false
                        )
                    }
                latestResult = new
                new
            }
        }

    protected abstract suspend fun onSuccess(ur: UR, scanSessionId: String?)

    private fun resetDecoderForNewSession(scanSessionId: String?) {
        val requestedSessionId = scanSessionId ?: DEFAULT_SCAN_SESSION_ID
        val previousSessionId = activeScanSessionId
        if (previousSessionId == requestedSessionId && !decoderNeedsReset) return
        if (previousSessionId != null) {
            try {
                keystoneSDKProvider.resetQRDecoder()
            } catch (resetException: KeystoneSDKException) {
                decoderNeedsReset = true
                Twig.warn(resetException) { "Failed to reset QR decoder for scan session" }
                throw InvalidKeystonePCZTQRException()
            }
        }
        activeScanSessionId = requestedSessionId
        decoderNeedsReset = false
        latestResult = null
    }

    private fun decodeResult(result: String): DecodeResult =
        try {
            keystoneSDKProvider.decodeQR(result)
        } catch (_: KeystoneSDKException) {
            throw InvalidKeystonePCZTQRException()
        }

    private suspend fun <T> withSemaphore(block: suspend () -> T) =
        mutex.withLock {
            withContext(Dispatchers.Default) {
                block()
            }
        }

    private companion object {
        const val DEFAULT_SCAN_SESSION_ID = "default"
    }
}

class InvalidKeystonePCZTQRException : Exception()

data class ParseKeystoneQrResult(
    val progress: Int,
    val isFinished: Boolean
)
