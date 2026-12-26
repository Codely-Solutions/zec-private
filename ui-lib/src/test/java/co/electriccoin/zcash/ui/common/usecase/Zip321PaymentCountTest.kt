package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.type.AddressType
import co.electriccoin.zcash.ui.common.usecase.Zip321ParseUriValidationUseCase.Zip321ParseUriValidation
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertIs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Zip321PaymentCountTest {
    @Test
    fun unifiedPaymentPrivacyFollowsTheReceivers() = runBlocking {
        val sdk = mockk<Synchronizer>()
        val validate = ValidateAddressUseCase(mockk { coEvery { getSynchronizer() } returns sdk })
        coEvery { sdk.validateAddress(any()) } returns AddressType.Unified
        coEvery { sdk.isTPQAddress(any()) } returns false
        coEvery { sdk.canReceiveMemo("transparent-only") } returns false
        coEvery { sdk.canReceiveMemo("mixed") } returns true
        val public = validate("transparent-only")
        kotlin.test.assertEquals(AddressType.Unified, public.type)
        kotlin.test.assertFalse(public.isPqOnly)
        kotlin.test.assertEquals(AddressType.Transparent, public.paymentType)
        kotlin.test.assertEquals(AddressType.Unified, validate("mixed").paymentType)
    }

    @Test
    fun multiplePaymentsAreInvalidForEveryScanFlow() =
        runBlocking {
            assertIs<Zip321ParseUriValidation.Invalid>(
                validator()("zcash:$RECIPIENT?amount=0.001&address.1=$RECIPIENT&amount.1=0.002")
            )
            Unit
        }

    @Test
    fun generatedRequestPreservesTheExactPayment() = runBlocking {
        val uri = Zip321BuildUriUseCase()(RECIPIENT, java.math.BigDecimal("0.00000057"), "")
        val payment = assertIs<Zip321ParseUriValidation.Valid>(validator()(uri))
        kotlin.test.assertEquals(RECIPIENT, payment.recipient)
        kotlin.test.assertEquals("0.00000057", payment.amount?.toPlainString())
    }

    @Test
    fun shortAddressLinkPreservesTheRecipientAndPropagatesCancellation() = runBlocking {
        val address = "u1" + "x".repeat(90)
        val uri = "zcash:$address"
        val sdk = mockk<Synchronizer>()
        val parse = Zip321ParseUriValidationUseCase(mockk { coEvery { getSynchronizer() } returns sdk })
        coEvery { sdk.validateAddress(address) } returns AddressType.Unified
        kotlin.test.assertEquals(Zip321ParseUriValidation.SingleAddress(address), parse(uri))
        assertIs<Zip321ParseUriValidation.Invalid>(parse("$uri?req-unsupported=1"))
        coEvery { sdk.validateAddress(address) } returns AddressType.Invalid()
        assertIs<Zip321ParseUriValidation.Invalid>(parse(uri))
        coEvery { sdk.validateAddress(address) } throws kotlinx.coroutines.CancellationException("cancelled")
        kotlin.test.assertFailsWith<kotlinx.coroutines.CancellationException> { parse(uri) }
        Unit
    }

    @Test
    fun shortUnifiedRequestRequiresSdkConfirmationAndNeverDropsExtraFields() = runBlocking {
        val address = "u1" + "x".repeat(90)
        val uri = "zcash:$address?amount=0.00000057"
        val sdk = mockk<Synchronizer>()
        coEvery { sdk.validateAddress(address) } returns AddressType.Unified
        coEvery { sdk.isTPQAddress(address) } returns true
        val parse = Zip321ParseUriValidationUseCase(mockk { coEvery { getSynchronizer() } returns sdk })
        val result = assertIs<Zip321ParseUriValidation.Valid>(parse(uri))
        kotlin.test.assertEquals(address, result.recipient)
        kotlin.test.assertEquals(address, result.editableDraft().address)
        kotlin.test.assertEquals(57L, result.editableDraft().amount.value)
        kotlin.test.assertEquals("0.00000057", result.amount?.toPlainString())
        assertIs<Zip321ParseUriValidation.Invalid>(parse("$uri&req-extra=1"))
        coEvery { sdk.isTPQAddress(address) } returns false
        assertIs<Zip321ParseUriValidation.Invalid>(parse(uri))
        Unit
    }

    @Test
    fun onePaymentRemainsValid() =
        runBlocking {
            assertIs<Zip321ParseUriValidation.Valid>(validator()("zcash:$RECIPIENT?amount=0.001"))
            Unit
        }

    private fun validator(): Zip321ParseUriValidationUseCase {
        val synchronizer = mockk<Synchronizer>()
        coEvery { synchronizer.validateAddress(any()) } returns AddressType.Transparent
        return Zip321ParseUriValidationUseCase(
            mockk { coEvery { getSynchronizer() } returns synchronizer }
        )
    }

    private companion object {
        const val RECIPIENT = "t1Rv4exT7bqhZqi2j7xz8bUHDMxwosrjADU"
    }
}
