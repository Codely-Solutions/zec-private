package co.electriccoin.zcash.ui.screen.send.model

import android.content.Context
import androidx.compose.runtime.saveable.mapSaver
import co.electriccoin.zcash.ui.common.wallet.fiatFor
import co.electriccoin.zcash.ui.common.wallet.lowerFiatEstimate
import cash.z.ecc.android.sdk.ext.convertZatoshiToZec
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.common.wallet.zatoshiFor
import cash.z.ecc.sdk.extension.floor
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import co.electriccoin.zcash.ui.common.wallet.usableConversion
import co.electriccoin.zcash.ui.design.component.ZashiNumberTextFieldParser
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.TickerLocation
import co.electriccoin.zcash.ui.design.util.getString
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.stringResByNumber

internal const val MAX_DRAFT_FIELD_CHARS = 4096

sealed interface AmountState {
    val value: StringResource
    val fiatValue: StringResource
    val lastFieldChangedByUser: AmountField
    val fiatCode: String?

    data class Valid(
        override val value: StringResource,
        override val fiatValue: StringResource,
        override val lastFieldChangedByUser: AmountField,
        val zatoshi: Zatoshi,
        val rounded: Boolean = false,
        override val fiatCode: String? = null,
    ) : AmountState

    data class Invalid(
        override val value: StringResource,
        override val fiatValue: StringResource,
        override val lastFieldChangedByUser: AmountField,
        override val fiatCode: String? = null,
    ) : AmountState

    companion object {
        private const val ZEC_DECIMALS = 8

        @Suppress("LongParameterList", "ReturnCount")
        fun newFromZec(
            value: String,
            fiatValue: String,
            isTransparentOrTextRecipient: Boolean,
            exchangeRateState: ExchangeRateState,
            lastFieldChangedByUser: AmountField = AmountField.ZEC,
            previousCode: String? = null,
        ): AmountState {
            if (value.length > MAX_DRAFT_FIELD_CHARS) {
                return Invalid(stringRes(value), stringRes(""), AmountField.ZEC)
            }
            val normalized = ZashiNumberTextFieldParser.normalizeInput(value)
            val expected = (exchangeRateState as? ExchangeRateState.Data)?.expectedCurrency?.code
            val fiatEdit = lastFieldChangedByUser == AmountField.FIAT
            val keepFiat = fiatEdit && normalized.isNotBlank()
            val retainedFiat = previousCode.retainInput(expected, keepFiat, fiatValue)

            fun invalid() = Invalid(
                stringRes(normalized), stringRes(retainedFiat), lastFieldChangedByUser,
                previousCode.takeIf { retainedFiat.isNotEmpty() },
            )
            val zecAmount = ZashiNumberTextFieldParser.toBigDecimalOrNull(normalized) ?: return invalid()
            val zatoshi = try {
                Zatoshi(zecAmount.movePointRight(ZEC_DECIMALS).longValueExact())
            } catch (_: ArithmeticException) {
                return invalid()
            } catch (_: IllegalArgumentException) {
                return invalid()
            }

            val currencyConversion = exchangeRateState.usableConversion()

            // Note that the zero funds sending is supported for sending a memo-only shielded transaction
            return when {
                (zatoshi.value == 0L && isTransparentOrTextRecipient) -> {
                    invalid()
                }

                else -> {
                    Valid(
                        value = stringRes(normalized),
                        zatoshi = zatoshi,
                        fiatValue =
                            if (currencyConversion == null) {
                                stringRes(retainedFiat)
                            } else {
                                stringResByNumber(
                                    currencyConversion.fiatFor(zatoshi.convertZatoshiToZec()),
                                    maxDecimals = 2,
                                    includeGroupingSeparator = false
                                )
                            },
                        lastFieldChangedByUser = lastFieldChangedByUser,
                        fiatCode = if (fiatEdit) expected ?: previousCode else null,
                    )
                }
            }
        }

        fun newFromFiat(
            fiatValue: String,
            isTransparentOrTextRecipient: Boolean,
            exchangeRateState: ExchangeRateState,
            roundForSend: Boolean = true,
        ): AmountState {
            if (fiatValue.length > MAX_DRAFT_FIELD_CHARS) {
                return Invalid(stringRes(""), stringRes(fiatValue), AmountField.FIAT)
            }
            val normalized = ZashiNumberTextFieldParser.normalizeInput(fiatValue)
            val fiatAmount = ZashiNumberTextFieldParser.toBigDecimalOrNull(normalized)
            val conversion = exchangeRateState.usableConversion()
            val code = (exchangeRateState as? ExchangeRateState.Data)?.expectedCurrency?.code
            val converted = fiatAmount?.let { conversion?.zatoshiFor(it) }
            val zatoshi = if (roundForSend) converted?.floor() else converted
            val invalidZero = zatoshi?.value == 0L && (isTransparentOrTextRecipient || fiatAmount?.signum() == 1)

            // A later recipient or rate change must not revive a previous ZEC amount.
            return if (zatoshi == null || invalidZero) {
                Invalid(
                    value = stringRes(""),
                    fiatValue = stringRes(normalized),
                    lastFieldChangedByUser = AmountField.FIAT,
                    fiatCode = code,
                )
            } else {
                Valid(
                    value = stringRes(zatoshi, TickerLocation.HIDDEN),
                    rounded = converted != zatoshi,
                    zatoshi = zatoshi,
                    fiatValue = stringRes(normalized),
                    lastFieldChangedByUser = AmountField.FIAT,
                    fiatCode = code,
                )
            }
        }

        private const val TYPE_VALID = "valid" // $NON-NLS
        private const val TYPE_INVALID = "invalid" // $NON-NLS
        private const val KEY_TYPE = "type" // $NON-NLS
        private const val KEY_VALUE = "value" // $NON-NLS
        private const val KEY_FIAT_CODE = "fiat_code"
        private const val KEY_FIAT_VALUE = "fiat_value" // $NON-NLS
        private const val KEY_ROUNDED = "rounded"
        private const val KEY_ZATOSHI = "zatoshi" // $NON-NLS
        private const val KEY_LAST_FIELD_CHANGED_BY_USER = "last_field_changed_by_user" // $NON-NLS

        internal fun getSaver(context: Context) =
            run {
                mapSaver(
                    save = { it.toSaverMap(context) },
                    restore = {
                        if (it.isEmpty()) {
                            null
                        } else {
                            val amountString = (it[KEY_VALUE] as String)
                            val fiatAmountString = (it[KEY_FIAT_VALUE] as String)
                            val type = (it[KEY_TYPE] as String)
                            val lastFieldChangedByUser =
                                AmountField.valueOf(it[KEY_LAST_FIELD_CHANGED_BY_USER] as String)
                            val restoredFiat =
                                stringRes(if (lastFieldChangedByUser == AmountField.FIAT) fiatAmountString else "")
                            when (type) {
                                TYPE_VALID -> {
                                    Valid(
                                        value = stringRes(amountString),
                                        fiatValue = restoredFiat,
                                        zatoshi = Zatoshi(it[KEY_ZATOSHI] as Long),
                                        rounded = it[KEY_ROUNDED] == true,
                                        lastFieldChangedByUser = lastFieldChangedByUser,
                                        fiatCode = it[KEY_FIAT_CODE] as? String,
                                    )
                                }

                                TYPE_INVALID -> {
                                    Invalid(
                                        value = lastFieldChangedByUser.invalidZecValue(amountString),
                                        fiatValue = restoredFiat,
                                        lastFieldChangedByUser = lastFieldChangedByUser,
                                        fiatCode = it[KEY_FIAT_CODE] as? String,
                                    )
                                }

                                else -> {
                                    null
                                }
                            }
                        }
                    }
                )
            }

        private fun AmountState.toSaverMap(context: Context): HashMap<String, Any> {
            val zec = value.getString(context)
            val fiat = fiatValue.getString(context)
            if (zec.length > MAX_DRAFT_FIELD_CHARS || fiat.length > MAX_DRAFT_FIELD_CHARS) {
                // Restore a blank, invalid form. A missing saved state could bring back a prefill.
                return Invalid(stringRes(""), stringRes(""), AmountField.ZEC).toSaverMap(context)
            }
            val saverMap = HashMap<String, Any>()
            when (this) {
                is Valid -> {
                    saverMap[KEY_TYPE] = TYPE_VALID
                    saverMap[KEY_ZATOSHI] = this.zatoshi.value
                    saverMap[KEY_ROUNDED] = rounded
                }

                is Invalid -> {
                    saverMap[KEY_TYPE] = TYPE_INVALID
                }
            }
            fiatCode?.let { saverMap[KEY_FIAT_CODE] = it }
            saverMap[KEY_VALUE] = zec
            saverMap[KEY_FIAT_VALUE] = fiat
            saverMap[KEY_LAST_FIELD_CHANGED_BY_USER] = this.lastFieldChangedByUser.name

            return saverMap
        }
    }
}

enum class AmountField { ZEC, FIAT }

internal fun AmountState.Valid.roundedFiatEstimate(context: Context, rate: ExchangeRateState): StringResource? {
    val conversion = rate.usableConversion()?.takeIf { it.fiatCurrency.code == fiatCode } ?: return null
    val entered = ZashiNumberTextFieldParser.toBigDecimalOrNull(fiatValue.getString(context))
    return entered?.let { conversion.lowerFiatEstimate(zatoshi.convertZatoshiToZec(), it) }?.let { estimate ->
        if (estimate.signum() == 0) {
            stringRes(co.electriccoin.zcash.ui.R.string.send_fiat_under_cent, conversion.fiatCurrency.code)
        } else {
            stringRes(
                co.electriccoin.zcash.ui.R.string.send_fiat_rounded,
                stringResByNumber(estimate),
                conversion.fiatCurrency.code
            )
        }
    }
}

internal fun AmountState.hasInvalidFiatInput(rate: ExchangeRateState.Data): Boolean {
    val editable = rate.usableConversion() != null
    val fiatEdit = lastFieldChangedByUser == AmountField.FIAT && !fiatValue.isEmpty()
    return editable && this is AmountState.Invalid && fiatEdit
}

internal fun AmountField.invalidZecValue(saved: String) = stringRes(if (this == AmountField.FIAT) "" else saved)

/** Recalculate only in the currency the user actually entered. */
internal fun AmountState.refreshFiat(
    context: Context,
    publicRecipient: Boolean,
    rate: ExchangeRateState,
    roundForSend: Boolean = true,
): AmountState {
    val expected = (rate as? ExchangeRateState.Data)?.expectedCurrency?.code
    val input = if (expected != null && expected != fiatCode) "" else fiatValue.getString(context)
    return when {
        expected == null -> AmountState.Invalid(stringRes(""), stringRes(input), AmountField.FIAT, fiatCode)
        else -> AmountState.newFromFiat(input, publicRecipient, rate, roundForSend)
    }
}

private fun String?.retainInput(expected: String?, keep: Boolean, input: String): String {
    val sameCurrency = this != null && (expected == null || this == expected)
    return if (keep && sameCurrency) input else ""
}

/** Keep the approved ZEC amount fixed while refreshing the editable fiat estimate. */
internal fun AmountState.refreshSend(
    context: Context,
    publicRecipient: Boolean,
    rate: ExchangeRateState,
): AmountState {
    val zec = value.getString(context)
    val fiat = fiatValue.getString(context)
    if (lastFieldChangedByUser == AmountField.FIAT && fiat.isNotBlank()) {
        val refreshed = refreshFiat(context, publicRecipient, rate)
        val matches = this is AmountState.Valid && refreshed is AmountState.Valid && zatoshi == refreshed.zatoshi
        if (zec.isBlank() || matches) return refreshed
    }
    val next = AmountState.newFromZec(zec, fiat, publicRecipient, rate, lastFieldChangedByUser, fiatCode)
    return next.retainRounding(this, rate)
}

private fun AmountState.retainRounding(original: AmountState, rate: ExchangeRateState): AmountState {
    val wasRounded = original is AmountState.Valid && original.rounded
    val retained = !fiatValue.isEmpty() && rate.usableConversion() == null
    return if (wasRounded && this is AmountState.Valid && retained) {
        copy(rounded = true)
    } else this
}
