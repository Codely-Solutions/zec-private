package co.electriccoin.zcash.ui.common.provider

import android.content.Context
import co.electriccoin.zcash.preference.AndroidPreferenceProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class SdkEncryptedPreferenceRecoveryProviderTest {
    @Test
    fun repairWithoutAKeyChangeAllowsResetToContinue() = runTest {
        val context = mockk<Context>()
        mockkObject(AndroidPreferenceProvider)
        try {
            coEvery { AndroidPreferenceProvider.ensureEncryptedReadable(context, any(), any()) } returns Unit

            SdkEncryptedPreferenceRecoveryProviderImpl(context).ensureReadable()

            coVerify(exactly = 1) { AndroidPreferenceProvider.ensureEncryptedReadable(context, any(), any()) }
        } finally {
            unmockkObject(AndroidPreferenceProvider)
        }
    }

    @Test
    fun aKeyChangeBlocksEverySameProcessRetryEvenIfRepairReturns() = runTest {
        val context = mockk<Context>()
        mockkObject(AndroidPreferenceProvider)
        try {
            coEvery { AndroidPreferenceProvider.ensureEncryptedReadable(context, any(), any()) } coAnswers {
                thirdArg<() -> Unit>().invoke()
            }
            val provider = SdkEncryptedPreferenceRecoveryProviderImpl(context)

            repeat(2) { assertFailsWith<SdkPreferencesRestartRequiredException> { provider.ensureReadable() } }

            coVerify(exactly = 1) { AndroidPreferenceProvider.ensureEncryptedReadable(context, any(), any()) }
        } finally {
            unmockkObject(AndroidPreferenceProvider)
        }
    }

    @Test
    fun aRepairFailureAfterAKeyChangeStillRequiresRestart() = runTest {
        val context = mockk<Context>()
        mockkObject(AndroidPreferenceProvider)
        try {
            coEvery { AndroidPreferenceProvider.ensureEncryptedReadable(context, any(), any()) } coAnswers {
                thirdArg<() -> Unit>().invoke()
                throw SecurityException("Synthetic failure after a key change")
            }

            val error = assertFailsWith<SdkPreferencesRestartRequiredException> {
                SdkEncryptedPreferenceRecoveryProviderImpl(context).ensureReadable()
            }

            assertEquals("Synthetic failure after a key change", error.cause?.message)
        } finally {
            unmockkObject(AndroidPreferenceProvider)
        }
    }
}
