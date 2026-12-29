package co.electriccoin.zcash.ui.screen.exportdata

import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Rule
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class PrivateDataExportTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun revokedConsentAndFailedHandoffRemoveCopiesButSuccessfulHandoffPreservesItsFile() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val wallet = WalletWriteAccess()
            val access = AppAccessSession().apply { unlock() }
            val folder = temp.newFolder()
            val source = temp.newFile().apply { writeText("synthetic") }
            var scheduled = false
            val export = PrivateDataExport(wallet, folder) { file ->
                assertFalse(file.exists())
                scheduled = true
            }
            val grant = checkNotNull(access.capture())
            var checks = 0
            val sent = export.share(wallet.token(), grant, { source }) { staged ->
                assertTrue(staged.exists())
                val launch = { error("stale handoff") }
                if (folder.listFiles().orEmpty().isNotEmpty()) {
                    access.lock()
                    access.unlock()
                    checks++
                }
                launch
            }
            assertFalse(sent)
            assertEquals(1, checks)
            assertTrue(scheduled)
            assertTrue(folder.listFiles().orEmpty().isEmpty())
            val active = checkNotNull(access.capture())
            assertFailsWith<IllegalStateException> {
                export.share(wallet.token(), active, { source }) { { error("no chooser") } }
            }
            assertTrue(folder.listFiles().orEmpty().isEmpty())
            assertTrue(export.share(wallet.token(), active, { source }) { file ->
                { assertEquals("synthetic", file.readText()) }
            })
            val original = folder.listFiles()!!.single()
            assertEquals("synthetic", original.readText())
            val other = folder.resolve("unrelated.db").apply { writeText("keep") }
            assertTrue(export.share(wallet.token(), active, { source }) { file ->
                { assertEquals("synthetic", file.readText()) }
            })
            assertFalse(original.exists())
            assertEquals("keep", other.readText())
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun resetDuringCleanupAdmissionPreventsCopyAndChooser() = runTest {
        val wallet = WalletWriteAccess()
        val folder = temp.newFolder()
        val original = temp.newFile().apply { writeText("synthetic") }
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val export = PrivateDataExport(wallet, folder) {
            entered.complete(Unit)
            check(release.await(5, TimeUnit.SECONDS))
        }
        val sharing = async { export.share(wallet.token(), { true }, { original }) { error("shared") } }
        try {
            entered.await()
            wallet.beginReset()
            wallet.finishReset()
            assertTrue(folder.listFiles().orEmpty().isEmpty())
        } finally {
            release.countDown()
        }
        assertFalse(sharing.await())
        assertTrue(folder.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun walletReplacementDoesNotReadOrStageTheNewDatabase() = runTest {
        val wallet = WalletWriteAccess()
        val old = wallet.token()
        wallet.replaceWallet { }
        val export = PrivateDataExport(wallet, temp.newFolder()) { error("scheduled") }
        assertFalse(export.share(old, { true }, { error("opened") }) { error("shared") })
    }
}
