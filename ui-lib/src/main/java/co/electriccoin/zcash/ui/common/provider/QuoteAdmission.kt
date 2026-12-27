package co.electriccoin.zcash.ui.common.provider

import io.ktor.client.plugins.api.SendingRequest
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.util.AttributeKey
import io.ktor.util.Attributes
import co.electriccoin.zcash.global.WalletSdkTransportGate
import java.io.IOException
import okhttp3.Interceptor
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Follow a quote or status lookup across dispatcher changes, client creation and Ktor retries. */
internal class QuoteAdmission(val permits: () -> Boolean) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<QuoteAdmission> {
        val attribute = AttributeKey<QuoteAdmission>("QuoteAdmission")
    }

    fun requireCurrent() = check(permits()) { "Swap request no longer current" }
}

internal fun Attributes.quoteAllowed() = getOrNull(QuoteAdmission.attribute)?.permits() != false

internal fun walletAdmission(requireAccess: () -> Unit) = createClientPlugin("WalletModeAdmission") {
    on(SendingRequest) { request, _ ->
        requireAccess()
        request.attributes.getOrNull(QuoteAdmission.attribute)?.requireCurrent()
    }
}

/** OkHttp connects after Ktor admission and may make more than one network attempt. */
internal fun walletNetworkAdmission(gate: WalletSdkTransportGate, quote: QuoteAdmission?) = Interceptor { chain ->
    if (!gate.available || quote?.permits() == false) throw IOException("Wallet request unavailable")
    chain.proceed(chain.request())
}
