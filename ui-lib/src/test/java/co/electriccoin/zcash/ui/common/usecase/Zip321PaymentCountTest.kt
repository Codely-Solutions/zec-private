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
        val validate = ValidateAddressUseCase(mockk {
            coEvery { getSynchronizer() } returns sdk
            io.mockk.every { isCurrentSynchronizer(sdk) } returns true
            io.mockk.every { isAwaitingReplacement(sdk) } returns false
        })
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
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun stalledOrInterruptedValidationCanRetryButInvalidAddressesStayInvalid() = kotlinx.coroutines.test.runTest {
        val sdk = mockk<Synchronizer>()
        val provider = mockk<co.electriccoin.zcash.ui.common.provider.SynchronizerProvider>()
        val check = ValidateAddressUseCase(provider)
        coEvery { provider.getSynchronizer() } coAnswers { kotlinx.coroutines.awaitCancellation() }
        kotlin.test.assertTrue(check("recipient").checkUnavailable)
        kotlin.test.assertTrue(testScheduler.currentTime in 1L..10000L)
        coEvery { provider.getSynchronizer() } returns sdk
        coEvery { sdk.validateAddress(any()) } throws kotlinx.coroutines.CancellationException()
        kotlin.test.assertTrue(check("recipient").checkUnavailable)
        io.mockk.every { provider.isCurrentSynchronizer(sdk) } returns true
        io.mockk.every { provider.isAwaitingReplacement(sdk) } returns false
        coEvery { sdk.validateAddress(any()) } returns AddressType.Invalid()
        val invalid = check("invalid")
        assertIs<AddressType.Invalid>(invalid.type)
        kotlin.test.assertFalse(invalid.checkUnavailable)
        coEvery { sdk.validateAddress(any()) } returns AddressType.Shielded
        kotlin.test.assertEquals(AddressType.Shielded, check("recipient").type)
        io.mockk.every { provider.isAwaitingReplacement(sdk) } returns true
        kotlin.test.assertTrue(check("recipient").checkUnavailable)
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
    fun pasteAcceptsOnlyOneLiteralPaymentLink() {
        val uri = "zcash:$RECIPIENT?amount=0.00000057"
        fun clip(text: String) = android.content.ClipData.newPlainText("", text)
        kotlin.test.assertEquals(uri, clip(" $uri ").paymentLinkText())
        kotlin.test.assertNull(clip("other").paymentLinkText())
        kotlin.test.assertNull(clip("$uri\n$uri").paymentLinkText())
        kotlin.test.assertNull(clip("zcash:" + "x".repeat(4096)).paymentLinkText())
        val multiple = clip(uri).apply { addItem(android.content.ClipData.Item(uri)) }
        kotlin.test.assertNull(multiple.paymentLinkText())
        val indirect = android.content.ClipData.newRawUri("", android.net.Uri.parse(uri))
        kotlin.test.assertNull(indirect.paymentLinkText())
    }

    @Test
    fun shieldedRequestSurvivesSensitiveTextClipboardAndParsing() = runBlocking {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)!!
        // Public SDK fixture from the unfunded API tests.
        val recipient = "u1l9f0l4348negsncgr9pxd9d3qaxagmqv3lnexcplmufpq7muffvfaue6ksevfvd7wrz7" +
            "xrvn95rc5zjtn7ugkmgh5rnxswmcj30y0pw52pn0zjvy38rn2esfgve64rj5pcmazxgpyuj"
        val memo = "Café + 2 & 3"
        val link = Zip321BuildUriUseCase()(recipient, java.math.BigDecimal("0.00000057"), memo)
        val sdk = mockk<Synchronizer>()
        coEvery { sdk.validateAddress(recipient) } returns AddressType.Unified
        val parse = Zip321ParseUriValidationUseCase(mockk { coEvery { getSynchronizer() } returns sdk })
        try {
            coEvery { sdk.canReceiveMemo(recipient) } returns false
            assertIs<Zip321ParseUriValidation.Invalid>(parse("zcash:$recipient?memo=YWJj"))
            assertIs<Zip321ParseUriValidation.Invalid>(parse(link))
            coEvery { sdk.canReceiveMemo(recipient) } returns true
            assertIs<Zip321ParseUriValidation.Invalid>(parse("zcash:$recipient?amount=1&memo=_w"))
            val open = assertIs<Zip321ParseUriValidation.Valid>(parse("zcash:$recipient?memo=YWJj"))
            kotlin.test.assertNull(open.editableDraft().amount)
            kotlin.test.assertEquals(listOf("abc"), open.editableDraft().memos)
            val zero = assertIs<Zip321ParseUriValidation.Valid>(parse("zcash:$recipient?amount=0&memo=YWJj"))
            kotlin.test.assertEquals(0L, zero.editableDraft().amount?.value)
            CopyToClipboardUseCase(context)(link)
            val extras = clipboard.primaryClipDescription?.extras
            kotlin.test.assertTrue(extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true)
            val pasted = requireNotNull(ReadClipboardTextUseCase(context).paymentLink())
            kotlin.test.assertEquals(link, pasted)
            val draft = assertIs<Zip321ParseUriValidation.Valid>(parse(pasted)).editableDraft()
            kotlin.test.assertEquals(recipient, draft.address)
            kotlin.test.assertEquals(57L, draft.amount?.value)
            kotlin.test.assertEquals(listOf(memo), draft.memos)
        } finally {
            clipboard.clearPrimaryClip()
        }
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
        kotlin.test.assertEquals(57L, result.editableDraft().amount?.value)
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
