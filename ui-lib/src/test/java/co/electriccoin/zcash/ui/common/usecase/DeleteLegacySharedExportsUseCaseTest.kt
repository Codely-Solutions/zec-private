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
    fun resetStillRemovesTheRetiredSigningExportOnly() = runTest {
        val context = mockk<Context> { every { cacheDir } returns directory.root }
        val folder = directory.newFolder("pczt_exports")
        folder.resolve("pczt").writeText("synthetic")
        folder.resolve("keep").writeText("keep")

        DeleteLegacySharedExportsUseCase(context)()

        assertEquals(listOf("keep"), folder.list()?.toList())
    }

    @Test
    fun resetRemovesOnlyStagedDiagnosticCopies() = runTest {
        val context = mockk<Context> { every { cacheDir } returns directory.root }
        val folder = directory.newFolder("diagnostic_exports")
        val name = java.util.UUID.randomUUID().toString() + "_wallet.db"
        val other = folder.resolve(java.util.UUID.randomUUID().toString() + "_folder")
        check(other.mkdir())
        other.resolve(name).writeText("nested")
        directory.root.resolve(name).writeText("outside")
        folder.resolve(name).writeText("copy")
        folder.resolve("wallet.db").writeText("unrelated")
        val clear = DeleteLegacySharedExportsUseCase(context)
        clear()
        clear()
        assertEquals(setOf("wallet.db", other.name), folder.list()?.toSet())
        assertEquals("outside", directory.root.resolve(name).readText())
        assertEquals("nested", other.resolve(name).readText())
    }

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
        val current = "Transaction_History_2025_2b357fea.csv"
        staged.resolve(current).writeText("synthetic")
        staged.resolve("Incomplete_$current").writeText("synthetic")
        parent.resolve(current).writeText("keep")
        directory.root.resolve(current).writeText("keep")
        staged.resolve(name).writeText("synthetic")
        staged.resolve("keep.csv").writeText("keep")
        unrelated.resolve(name).writeText("keep")
        DeleteLegacySharedExportsUseCase(context)()
        assertEquals("keep", parent.resolve(current).readText())
        assertEquals("keep", directory.root.resolve(current).readText())
        assertEquals(listOf("keep.csv"), staged.list()?.toList())
        assertEquals(listOf(name), unrelated.list()?.toList())
    }

    @Test
    fun lateViewingKeyCleanupOnlyDeletesItsOwnImages() = runTest {
        val context = mockk<Context> { every { cacheDir } returns directory.root }
        val cache = directory.newFolder(CACHE_SUBDIR)
        val older = VK_QR_FILENAME_PREFIX + java.util.UUID.randomUUID() + "_"
        val newer = VK_QR_FILENAME_PREFIX + java.util.UUID.randomUUID() + "_"
        listOf(older, newer).forEach { cache.resolve(it + "handoff-123.png").writeText("synthetic") }
        DeleteSharedQRImagesUseCase(context)(older).join()
        assertEquals(listOf(newer + "handoff-123.png"), cache.list()?.toList())
        DeleteLegacySharedExportsUseCase(context)()
        assertEquals(emptyList<String>(), cache.list()?.toList())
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
