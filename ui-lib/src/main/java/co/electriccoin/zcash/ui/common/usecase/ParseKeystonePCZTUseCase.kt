package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.spackle.Twig
import co.electriccoin.zcash.ui.common.provider.KeystoneSDKException
import co.electriccoin.zcash.ui.common.provider.KeystoneSDKProvider
import co.electriccoin.zcash.ui.common.repository.KeystoneProposalRepository
import com.keystone.module.DecodeResult
import com.sparrowwallet.hummingbird.UR
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class ParseKeystonePCZTUseCase(
    private val submitKSProposal: SubmitKSProposalUseCase,
    private val keystoneProposalRepository: KeystoneProposalRepository,
    keystoneSDKProvider: KeystoneSDKProvider,
) : BaseKeystoneScanner(keystoneSDKProvider) {
    internal fun isCurrent(approvalId: String): Boolean =
        keystoneProposalRepository.hardwarePayments.find(approvalId) != null

    internal suspend fun scanApproved(
        result: String,
        approvalId: String,
        entryId: String,
        permits: () -> Boolean,
    ): ParseKeystoneQrResult {
        val approved = checkNotNull(keystoneProposalRepository.hardwarePayments.find(approvalId)) {
            "The hardware payment approval expired."
        }
        return scan(result, entryId) { ur ->
            check(permits()) { "The scanner is no longer active." }
            keystoneProposalRepository.parsePCZT(ur, approved, permits)
            check(submitKSProposal.submitApproved(approved, entryId, permits)) {
                "The reviewed payment could not be started."
            }
        }
    }

    suspend operator fun invoke(
        result: String,
        scanSessionId: String? = null
    ): ParseKeystoneQrResult = scan(result, scanSessionId, accept = ::onSuccess)

    private suspend fun onSuccess(ur: UR) {
        keystoneProposalRepository.parsePCZT(ur)
        submitKSProposal()
    }
}

open class BaseKeystoneScanner protected constructor(
    protected val keystoneSDKProvider: KeystoneSDKProvider,
) {
    private val mutex = Mutex()

    private var activeScanSessionId: String? = null
    private var latestResult: ParseKeystoneQrResult? = null

    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    protected suspend fun scan(
        result: String,
        scanSessionId: String?,
        permits: () -> Boolean = { true },
        accept: suspend (UR) -> Unit,
    ): ParseKeystoneQrResult =
        withSemaphore {
            if (!permits()) return@withSemaphore ParseKeystoneQrResult(0, false)
            resetDecoderForNewSession(scanSessionId)
            val latest = latestResult
            if (latest != null && latest.isFinished) {
                latest
            } else {
                val decodedResult = decodeResult(result)
                val ur = decodedResult.ur

                Twig.info { "=========> progress ur: ${decodedResult.progress}" }

                val new =
                    if (ur != null) {
                        try {
                            accept(ur)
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

    private fun resetDecoderForNewSession(scanSessionId: String?) {
        val requestedSessionId = scanSessionId ?: DEFAULT_SCAN_SESSION_ID
        val previousSessionId = activeScanSessionId
        if (previousSessionId == requestedSessionId) {
            return
        }

        activeScanSessionId = requestedSessionId
        latestResult = null
        if (previousSessionId == null) {
            return
        }
        try {
            keystoneSDKProvider.resetQRDecoder()
        } catch (resetException: KeystoneSDKException) {
            Twig.warn(resetException) { "Failed to reset QR decoder for new scan session" }
        }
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
