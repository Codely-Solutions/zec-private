package co.electriccoin.zcash.ui.common.provider

import cash.z.ecc.android.sdk.model.AccountUuid
import co.electriccoin.zcash.preference.EncryptedPreferenceProvider
import co.electriccoin.zcash.preference.api.PreferenceProvider
import co.electriccoin.zcash.preference.model.entry.PreferenceKey
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SelectedAccountUUIDProviderTest {
    private val account = AccountUuid.new(ByteArray(16) { it.toByte() })
    private val preferences = GuardedPreference()
    private val provider = SelectedAccountUUIDProviderImpl(
        mockk<EncryptedPreferenceProvider> { coEvery { this@mockk.invoke() } returns preferences }
    )

    @Test
    fun expiredOwnerIsRefusedAtPreferenceAdmissionWithoutChangingRevision() = runTest {
        val waiting = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        preferences.onWrite = { canCommit ->
            waiting.complete(Unit)
            release.await()
            canCommit()
        }
        var current = true
        val result = async { provider.setUUIDIfAllowed(account) { current } }
        waiting.await()
        current = false
        release.complete(Unit)

        assertNull(result.await())
        assertEquals(0L, provider.revision)
        assertFalse(provider.selectionWritePending)
    }

    @Test
    fun admittedFailureCompletesItsRevisionAndTheRetryReturnsItsOwnRevision() = runTest {
        var failWrite = true
        preferences.onWrite = { canCommit ->
            assertTrue(canCommit())
            assertTrue(provider.selectionWritePending)
            if (failWrite) throw IOException()
            true
        }

        assertFailsWith<IOException> { provider.setUUIDIfAllowed(account) { true } }
        assertEquals(2L, provider.revision)
        assertFalse(provider.selectionWritePending)
        failWrite = false
        assertEquals(4L, provider.setUUIDIfAllowed(account) { true })
        assertFalse(provider.selectionWritePending)
    }

    @Test
    fun deletingAnOldSelectionPreservesTheNewSelectionAndItsRevision() = runTest {
        val other = AccountUuid.new(ByteArray(16) { (it + 1).toByte() })
        provider.setUUID(other)
        val revision = provider.revision
        provider.clearIfSelected(account)
        assertEquals(other, provider.getUUID())
        assertEquals(revision, provider.revision)

        provider.clearIfSelected(other)
        assertNull(provider.getUUID())
        assertEquals(revision + 2, provider.revision)
    }

    @Test
    fun switchingDuringDeletionCannotBeOverwrittenByCleanup() = runTest {
        val other = AccountUuid.new(ByteArray(16) { (it + 1).toByte() })
        provider.setUUID(account)
        val read = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        preferences.onRead = {
            read.complete(Unit)
            resume.await()
        }
        val cleanup = async { provider.clearIfSelected(account) }
        read.await()
        val switch = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { provider.setUUID(other) }
        assertFalse(switch.isCompleted)
        resume.complete(Unit)
        cleanup.await()
        switch.await()
        assertEquals(other, provider.getUUID())
        assertFalse(provider.selectionWritePending)
    }

    private class GuardedPreference : PreferenceProvider by mockk<PreferenceProvider>() {
        private var stored: String? = null
        var onRead: suspend () -> Unit = {}

        override suspend fun getString(key: PreferenceKey) = stored.also { onRead() }

        override suspend fun putString(key: PreferenceKey, value: String?) {
            stored = value
        }

        lateinit var onWrite: suspend (() -> Boolean) -> Boolean

        override suspend fun putStringWithRollbackIfAllowed(
            key: PreferenceKey,
            value: String?,
            canCommit: () -> Boolean,
        ) = onWrite(canCommit)
    }
}
