package co.electriccoin.zcash.ui.common.provider

import co.electriccoin.zcash.ui.common.model.near.ErrorDto
import co.electriccoin.zcash.ui.common.model.near.NearTokenDto
import co.electriccoin.zcash.ui.common.model.near.QuoteRequest
import co.electriccoin.zcash.ui.common.model.near.QuoteResponseDto
import co.electriccoin.zcash.ui.common.model.near.SubmitDepositTransactionRequest
import co.electriccoin.zcash.ui.common.model.near.SwapStatusResponseDto
import co.electriccoin.zcash.ui.common.model.near.verifiedNearQuoteEvidence
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.ResponseException
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.HttpResponse
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toKotlinInstant
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

typealias GetNearSupportedTokensResponse = List<NearTokenDto>

internal class SwapRequestAdmission(
    val depositOwner: SwapDepositNotificationOwner? = null,
    val quoteParent: Job? = null,
    private val canSend: () -> Boolean = { true },
) : AbstractCoroutineContextElement(Key) {
    private val directAttemptEntered = AtomicBoolean(false)

    val allowsRetries get() = depositOwner != null || quoteParent != null

    fun permits() = (depositOwner?.permits() != false) && canSend()

    fun beginDirectAttempt(): Boolean = permits() && (allowsRetries || directAttemptEntered.compareAndSet(false, true))

    object Key : CoroutineContext.Key<SwapRequestAdmission>
}

internal class SwapDepositNotificationOwner(private val wallet: WalletWriteAccess, private val generation: Long) {
    fun permits() = wallet.permits(generation)

    suspend fun sendWhileCurrent(
        drain: suspend () -> Unit = {},
        send: suspend () -> Unit,
    ) = wallet.withDepositNotification(generation) {
        // The native Tor call can outlive a cancelled Ktor waiter. Keep its client drain in the wallet fence.
        finishAfter(drain) {
            val sent = withTimeoutOrNull(DEPOSIT_NOTIFICATION_TIMEOUT) {
                send()
                true
            }
            check(sent == true) { "Swap deposit notification timed out" }
        }
    }
}

private val DEPOSIT_NOTIFICATION_TIMEOUT = 8.seconds

interface NearApiProvider {
    @Throws(ResponseException::class, ResponseWithNearErrorException::class)
    suspend fun getSupportedTokens(): GetNearSupportedTokensResponse

    @Throws(ResponseException::class, ResponseWithNearErrorException::class)
    suspend fun requestQuote(request: QuoteRequest): QuoteResponseDto

    @Throws(ResponseException::class, ResponseWithNearErrorException::class)
    suspend fun submitDepositTransaction(request: SubmitDepositTransactionRequest)

    @Throws(ResponseException::class, ResponseWithNearErrorException::class)
    suspend fun checkSwapStatus(depositAddress: String): SwapStatusResponseDto
}
class ResponseWithNearErrorException(
    val error: ErrorDto,
    override val cause: ResponseException
) : ResponseException(
        response = cause.response,
        cachedResponseText = "Code: ${cause.response.status}, message: ${error.message}"
    )

class KtorNearApiProvider(
    private val httpClientProvider: HttpClientProvider,
    private val diagnostics: QuoteRequestDiagnostics = QuoteRequestDiagnostics()
) : NearApiProvider {
    override suspend fun getSupportedTokens(): GetNearSupportedTokensResponse =
        execute {
            get("https://1click.chaindefuser.com/v0/tokens").body()
        }

    override suspend fun requestQuote(request: QuoteRequest): QuoteResponseDto =
        execute {
            if (currentCoroutineContext()[SwapRequestAdmission.Key]?.permits() == false) {
                throw CancellationException("Swap quote request is no longer active")
            }
            val response = diagnostics.trace(QuoteRequestStage.HTTP_REQUEST) {
                post("https://1click.chaindefuser.com/v0/quote") {
                    contentType(ContentType.Application.Json)
                    setBody(request)
                }
            }
            diagnostics.trace(QuoteRequestStage.RESPONSE_DECODE) {
                val quote = response.body<QuoteResponseDto>()
                quote.copy(
                    signedEvidence = verifiedNearQuoteEvidence(response.bodyAsText()),
                    observedAtProvider = response.freshProviderTime(),
                )
            }
        }

    override suspend fun submitDepositTransaction(request: SubmitDepositTransactionRequest) {
        val admission = checkNotNull(currentCoroutineContext()[SwapRequestAdmission.Key]) {
            "Swap deposit notification is no longer active"
        }
        val owner = checkNotNull(admission.depositOwner) { "Swap deposit notification is no longer active" }
        check(admission.permits()) { "Swap deposit notification is no longer active" }
        var drained = false
        withNearClient(needsClose = { !drained }) {
            val sent = owner.sendWhileCurrent(drain = {
                drained = true
                closeNearClient(this)
            }) {
                check(admission.permits()) { "Swap deposit notification is no longer active" }
                translateNearResponse {
                    post("https://1click.chaindefuser.com/v0/deposit/submit") {
                        contentType(ContentType.Application.Json)
                        setBody(request)
                    }
                }
            }
            check(sent) { "Swap deposit notification is no longer active" }
        }
    }

    override suspend fun checkSwapStatus(depositAddress: String): SwapStatusResponseDto =
        execute {
            val context = currentCoroutineContext()
            check(context[SwapRequestAdmission.Key]?.permits() != false &&
                context[TorOnlyRequest.Key]?.canRequest?.invoke() != false) {
                "Swap status request is no longer active"
            }
            val response = get("https://1click.chaindefuser.com/v0/status") {
                contentType(ContentType.Application.Json)
                header(HttpHeaders.CacheControl, "no-cache")
                parameter("depositAddress", depositAddress)
            }
            response.body<SwapStatusResponseDto>().copy(observedAtProvider = response.freshProviderTime())
        }

    @Throws(ResponseException::class)
    private suspend inline fun <T> execute(crossinline block: suspend HttpClient.() -> T): T =
        withNearClient { translateNearResponse { block() } }

    private suspend inline fun <T> withNearClient(
        crossinline needsClose: () -> Boolean = { true },
        crossinline block: suspend HttpClient.() -> T,
    ): T = withContext(Dispatchers.IO) {
        val client = diagnostics.trace(QuoteRequestStage.CLIENT_CREATE) { httpClientProvider.create() }
        finishAfter({ if (needsClose()) closeNearClient(client) }) { block(client) }
    }

    private suspend fun closeNearClient(client: HttpClient) {
        diagnostics.trace(QuoteRequestStage.CLIENT_CLOSE) { client.close() }
    }

    private suspend inline fun <T> translateNearResponse(block: () -> T): T =
        try {
            block()
        } catch (e: ResponseException) {
            val error: ErrorDto? = runCatching { e.response.body<ErrorDto?>() }.getOrNull()
            if (error != null) throw ResponseWithNearErrorException(error = error, cause = e)
            throw e
        }
}

// Cleanup preserves the primary failure; a close-only failure must still reach the caller.
@Suppress("TooGenericExceptionCaught", "ThrowingExceptionFromFinally")
private suspend inline fun <T> finishAfter(finish: suspend () -> Unit, block: () -> T): T {
    var failure: Throwable? = null
    try {
        return block()
    } catch (e: Throwable) {
        failure = e
        throw e
    } finally {
        try {
            finish()
        } catch (finishFailure: Throwable) {
            val primaryFailure = failure ?: throw finishFailure
            if (primaryFailure !== finishFailure) primaryFailure.addSuppressed(finishFailure)
        }
    }
}

private fun HttpResponse.freshProviderTime(): kotlin.time.Instant? {
    val age = headers[HttpHeaders.Age]
    val date = headers[HttpHeaders.Date]
    if ((age != null && age.toLongOrNull() != 0L) || date == null) return null
    return runCatching {
        ZonedDateTime.parse(date, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toKotlinInstant()
    }.getOrNull()
}
