package co.electriccoin.zcash.ui.common.provider

import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.utils.io.readBuffer
import kotlinx.io.readByteArray

/** Use inside a prepared request so Ktor does not save the entire body before this limit applies. */
internal suspend fun HttpResponse.readBoundedBytes(maxBytes: Int): ByteArray {
    require(maxBytes > 0)
    val bytes = bodyAsChannel().readBuffer(maxBytes.toLong() + 1L).readByteArray()
    require(bytes.size <= maxBytes)
    return bytes
}
