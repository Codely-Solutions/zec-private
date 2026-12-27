package cash.z.ecc.sdk.extension

import cash.z.ecc.android.sdk.model.Zatoshi

val Zatoshi.Companion.ZERO: Zatoshi
    get() = Zatoshi(0)

@Suppress("MagicNumber")
const val FIAT_ZATOSHI_INCREMENT = 5_000L

fun Zatoshi.floor(): Zatoshi = Zatoshi(value - value % FIAT_ZATOSHI_INCREMENT)
