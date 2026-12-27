package co.electriccoin.zcash.ui.common.provider

import co.electriccoin.zcash.preference.EncryptedPreferenceProvider
import co.electriccoin.zcash.preference.api.PreferenceProvider
import co.electriccoin.zcash.preference.model.entry.PreferenceKey
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WalletBackupReminderStoreTest {
    private val reminderKey = PreferenceKey("wallet_backup_reminder")
    private val now = Instant.ofEpochMilli(500)
    private val legacyTime = Instant.ofEpochMilli(10)
    private val snapshot = MutableStateFlow<String?>(null)
    private val preferences = mockk<PreferenceProvider>()
    private val store = WalletBackupReminderStore(
        mockk<EncryptedPreferenceProvider> { coEvery { this@mockk() } returns preferences },
        mockk { coEvery { get() } returns 2 },
        mockk { coEvery { get() } returns legacyTime },
    )

    init {
        coEvery { preferences.getString(BACKUP_FLAG) } returns null
        every { preferences.observe(reminderKey) } returns snapshot
        coEvery { preferences.getString(reminderKey) } coAnswers { snapshot.value }
    }

    @Test
    fun confirmedBackupCannotScheduleAnIneffectiveReminderFromARestoredScreen() = runTest {
        coEvery { preferences.getString(BACKUP_FLAG) } returns "true"
        assertFalse(store.postpone(false, now) { true })
        coVerify(exactly = 0) { preferences.putStringsWithRollbackIfAllowed(any(), any()) }
    }

    @Test
    fun confirmationUsesTheExistingFlagAndRechecksApprovalAtCommit() = runTest {
        val flag = PreferenceKey("wallet_backup_flag")
        coEvery { preferences.putStringWithRollbackIfAllowed(flag, "true", any()) } coAnswers {
            thirdArg<() -> Boolean>()()
        }
        assertFalse(store.confirm { false })
        assertTrue(store.confirm { true })
        coVerify(exactly = 2) { preferences.putStringWithRollbackIfAllowed(flag, "true", any()) }
    }

    @Test
    fun writesOneAcknowledgedReminderWithConsentAndKeepsLegacyLockout() = runTest {
        assertEquals(WalletBackupReminder(2, legacyTime), store.observe().first())
        val expected = mapOf(reminderKey to "3:500", WALLET_BACKUP_CONSENT_KEY to "true")
        coEvery { preferences.putStringsWithRollbackIfAllowed(expected, any()) } coAnswers {
            val permits = secondArg<() -> Boolean>()
            permits().also { if (it) snapshot.value = expected.getValue(reminderKey) }
        }

        assertFalse(store.postpone(saveConsent = true, now) { false })
        assertEquals(WalletBackupReminder(2, legacyTime), store.observe().first())
        assertTrue(store.postpone(saveConsent = true, now) { true })
        assertEquals(WalletBackupReminder(3, now), store.observe().first())
        coVerify(exactly = 2) { preferences.putStringsWithRollbackIfAllowed(expected, any()) }
    }
}
