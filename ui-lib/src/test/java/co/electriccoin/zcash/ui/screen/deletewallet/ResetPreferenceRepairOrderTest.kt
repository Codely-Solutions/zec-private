package co.electriccoin.zcash.ui.screen.deletewallet

import android.content.Context
import co.electriccoin.zcash.preference.EncryptedPreferenceProvider
import co.electriccoin.zcash.preference.StandardPreferenceProvider
import co.electriccoin.zcash.ui.common.provider.SdkPreferencesRestartRequiredException
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ResetPreferenceRepairOrderTest {
    @get:Rule val directory = TemporaryFolder()

    @Test
    fun coldResetKeepsTheMarkerUntilSdkRepairAndQuarantineCleanupFinish() = runTest {
        val context = mockk<Context> { every { noBackupFilesDir } returns directory.root }
        val marker = ResetProgressStore(context, directorySync = {})
        marker.store(ResetStage.CLEAR_PREFERENCES)
        val sdk = mockk<ResetWalletSdkDataUseCase>(relaxed = true)
        val encrypted = mockk<EncryptedPreferenceProvider> {
            coEvery { clearForWalletReset() } returns true
            coEvery { purgeQuarantine() } returns true
        }
        val standard = mockk<StandardPreferenceProvider> {
            coEvery { this@mockk() } returns mockk { coEvery { clearPreferences() } returns true }
        }
        val reset = ResetZashiUseCase(
            resetWalletSdkData = sdk,
            standardPreferenceProvider = standard,
            encryptedPreferenceProvider = encrypted,
            homeMessageCacheRepository = mockk(relaxed = true),
            biometricRepository = mockk(),
            addressBookRepository = mockk(relaxed = true),
            metadataRepository = mockk(relaxed = true),
            migrationAppHooks = mockk(relaxed = true),
            giftCardRepository = mockk(relaxed = true),
            progressStore = marker,
            deleteSharedQRImages = mockk(relaxed = true),
            deleteLegacySharedExports = mockk(relaxed = true),
        )
        coEvery { sdk.confirmSdkPreferencesAfterClear() } throws SdkPreferencesRestartRequiredException()

        assertFailsWith<SdkPreferencesRestartRequiredException> { reset(keepFiles = true) }
        assertEquals(ResetStage.CLEAR_PREFERENCES, marker.getStage())
        assertTrue(reset.failedAttempt.value?.requiresRestart == true)
        coVerify(exactly = 0) { encrypted.purgeQuarantine() }

        coEvery { sdk.confirmSdkPreferencesAfterClear() } coAnswers { assertTrue(marker.isPending.value) }
        reset(keepFiles = true)

        coVerifyOrder {
            encrypted.clearForWalletReset()
            sdk.confirmSdkPreferencesAfterClear()
            encrypted.purgeQuarantine()
        }
        coVerify(exactly = 0) { sdk() }
        assertFalse(marker.isPending.value)
    }
}
