package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.provider.KeystoneSDKException
import co.electriccoin.zcash.ui.common.provider.KeystoneSDKProvider
import com.keystone.module.DecodeResult
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class KeystoneDecoderSessionTest {
    @Test
    fun decoderMustResetSuccessfullyBeforeTheNextVisitCanDecode() = runTest {
        val provider = mockk<KeystoneSDKProvider>()
        val parser = ParseKeystonePCZTUseCase(mockk(), mockk(), provider)
        every { provider.decodeQR("previous") } returns DecodeResult(50, null)
        every { provider.decodeQR("current") } returns DecodeResult(25, null)
        every { provider.resetQRDecoder() } throws KeystoneSDKException(IllegalStateException("fixture"))

        assertEquals(50, parser("previous", "visit-1").progress)
        assertFailsWith<InvalidKeystonePCZTQRException> { parser("current", "visit-2") }
        verify(exactly = 0) { provider.decodeQR("current") }

        every { provider.resetQRDecoder() } returns Unit
        assertEquals(25, parser("current", "visit-2").progress)
        verifyOrder {
            provider.decodeQR("previous")
            provider.resetQRDecoder()
            provider.resetQRDecoder()
            provider.decodeQR("current")
        }
    }
}
