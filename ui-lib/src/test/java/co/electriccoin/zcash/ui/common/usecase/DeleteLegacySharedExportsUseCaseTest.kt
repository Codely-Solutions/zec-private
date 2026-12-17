package co.electriccoin.zcash.ui.common.usecase

import android.content.Context
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlin.test.Test
import kotlin.test.assertEquals

class DeleteLegacySharedExportsUseCaseTest {
    @get:Rule val directory = TemporaryFolder()

    @Test
    fun resetToleratesScheduledCleanupWinningAfterEnumeration() {
        val folder = directory.newFolder("tax_exports", "tax-" + java.util.UUID.randomUUID())
        val enumerated = folder.toPath()
        check(folder.delete())
        DeleteLegacySharedExportsUseCase(mockk()).removeStagedTaxReport(enumerated)
    }

    @Test
    fun resetRemovesStagedTaxReportsAndKeepsUnrelatedFiles() = runTest {
        val context = mockk<Context> { every { cacheDir } returns directory.root }
        val parent = directory.newFolder("tax_exports")
        val name = "Ledger_Transaction_History_2025.csv"
        val staged = parent.resolve("tax-" + java.util.UUID.randomUUID()).apply { mkdir() }
        val unrelated = parent.resolve("tax-other").apply { mkdir() }
        staged.resolve(name).writeText("synthetic")
        staged.resolve("keep.csv").writeText("keep")
        unrelated.resolve(name).writeText("keep")
        DeleteLegacySharedExportsUseCase(context)()
        assertEquals(listOf("keep.csv"), staged.list()?.toList())
        assertEquals(listOf(name), unrelated.list()?.toList())
    }

    @Test
    fun resetRemovesCurrentAndLegacyQrFilesAndPreservesUnrelatedFiles() = runTest {
        val context = mockk<Context> { every { cacheDir } returns directory.root }
        val cache = directory.newFolder(CACHE_SUBDIR)
        listOf(
            "zcash_address_qr_123.png",
            "zip_321_request_qr_handoff-123.png",
            "swap_deposit_address_handoff-456.png",
            "zodl_viewing_key_qr_handoff-789.png",
            "unrelated_handoff-456.png",
        ).forEach { cache.resolve(it).writeText("synthetic") }

        DeleteLegacySharedExportsUseCase(context)()

        assertEquals(listOf("unrelated_handoff-456.png"), cache.list()?.toList())
    }
}
