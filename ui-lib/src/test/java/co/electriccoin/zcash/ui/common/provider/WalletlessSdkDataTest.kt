package co.electriccoin.zcash.ui.common.provider

import android.content.Context
import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.model.ZcashNetwork
import com.zodl.slipstream.SlipstreamSynchronizer
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WalletlessSdkDataTest {
    @get:Rule
    val directory = TemporaryFolder()

    @Test
    fun backupOnlySlipstreamPlanStillCountsAsWalletData() {
        val context = fileContext()
        assertFalse(hasInactiveSdkWalletData(context, ZcashNetwork.Testnet))
        val plan = File(directory.newFolder("shared_prefs"), "com.zodl.slipstream.submit_plan_0_zcash_sdk.xml.bak")
        plan.writeText("synthetic plan")

        assertTrue(hasInactiveSdkWalletData(context, ZcashNetwork.Testnet))
        assertEquals("synthetic plan", plan.readText())
    }

    @Test
    fun failedActiveSdkErasureStopsBeforeClassicCleanup() = runTest {
        val context = fileContext()
        val network = ZcashNetwork.Testnet
        mockkObject(SlipstreamSynchronizer.Companion, Synchronizer.Companion)
        try {
            coEvery { SlipstreamSynchronizer.erase(context, network) } returns false
            coEvery { Synchronizer.erase(context, network) } returns false

            assertFailsWith<IllegalStateException> {
                eraseInactiveSdkData(context, network, DirectorySync {})
            }
            coVerify(exactly = 0) { Synchronizer.erase(context, network) }
        } finally {
            unmockkObject(SlipstreamSynchronizer.Companion, Synchronizer.Companion)
        }
    }

    private fun fileContext(): Context = mockk {
        every { dataDir } returns directory.root
        every { noBackupFilesDir } returns directory.root
        every { getDatabasePath(any()) } answers { File(directory.root, firstArg<String>()) }
    }
}
