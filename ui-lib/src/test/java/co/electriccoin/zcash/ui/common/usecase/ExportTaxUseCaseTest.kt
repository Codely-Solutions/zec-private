package co.electriccoin.zcash.ui.common.usecase

import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import cash.z.ecc.android.sdk.model.FirstClassByteArray
import cash.z.ecc.android.sdk.model.BlockHeight
import cash.z.ecc.android.sdk.model.TransactionId
import cash.z.ecc.android.sdk.model.TransactionOverview
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.android.sdk.model.ZcashNetwork
import cash.z.ecc.android.sdk.model.Zip318Kind
import cash.z.ecc.android.sdk.model.AccountUuid
import co.electriccoin.zcash.ui.common.datasource.ConfirmedAccountSelection
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.work.DeleteDiagnosticExportWorker
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.coVerify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertNotEquals
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.DistributionDimension
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.provider.GetVersionInfoProvider
import co.electriccoin.zcash.ui.common.repository.ReceiveTransaction
import co.electriccoin.zcash.ui.common.repository.SendTransaction
import co.electriccoin.zcash.ui.common.repository.ShieldTransaction
import co.electriccoin.zcash.ui.common.repository.Transaction
import co.electriccoin.zcash.ui.common.repository.TransactionRepository
import co.electriccoin.zcash.ui.common.repository.sentTransactionAmount
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.StringWriter
import java.time.Instant
import java.time.Year
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExportTaxUseCaseTest {
    private fun assertExportName(file: File, year: Int) {
        val id = checkNotNull(file.parentFile).name.removePrefix("tax-").substringBefore('-')
        assertEquals("Transaction_History_${year}_$id.csv", file.name)
    }

    @Test
    fun exportsExactReceiptsExternalPaymentsAndInternalFeesForTheSameUtcYear() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val year = Year.now(ZoneOffset.UTC).minusYears(1).value
        val uuid = AccountUuid.new(ByteArray(16) { it.toByte() })
        val selected = mockk<ZodlAccount> { every { sdkAccount.accountUuid } returns uuid }
        var current = true
        val accounts = mockk<AccountDataSource> {
            coEvery { confirmSelection(selected) } returns ConfirmedAccountSelection { current }
        }
        val history = mockk<TransactionRepository> {
            coEvery { getTaxTransactions(uuid) } returns transactions(year)
        }
        val versions = mockk<GetVersionInfoProvider>()
        every { versions.invoke() } returns mockk {
            every { network } returns ZcashNetwork.Mainnet
            every { distribution } returns DistributionDimension.FOSS
            every { isDebuggable } returns true
        }
        val export = ExportTaxUseCase(history, accounts, versions, context, WalletWriteAccess())
        val paths = mutableListOf<File>()
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        mockkStatic(FileProvider::class)
        mockkObject(DeleteDiagnosticExportWorker.Companion)
        try {
            every { DeleteDiagnosticExportWorker.scheduleTax(any(), any()) } returns Unit
            every { FileProvider.getUriForFile(context, any(), any()) } answers {
                paths += thirdArg<File>()
                Uri.parse("content://synthetic/tax.csv")
            }
            assertTrue(export(selected) { true })
            assertTrue(export(selected, year = year + 1) { true })
            val yearFile = paths.last()
            assertExportName(yearFile, year + 1)
            val exportedDates = yearFile.readLines().drop(1).map { it.substringBefore(',') }
            assertEquals(listOf("01/01/${year + 1} 00:00:00"), exportedDates)
            assertFailsWith<IllegalArgumentException> { export(selected, year = year + 2) { true } }
            assertNotEquals(paths[0], paths[1])
            assertTrue(paths[0].isFile)
            assertTrue(export(selected, year = year - 1) { true })
            assertExportName(paths.last(), year - 1)
            val prior = paths.last().readLines().drop(1).single()
            assertEquals("12/31/${year - 1} 23:59:59", prior.substringBefore(','))
            assertFalse(export(selected) { false })
            val external = transactions(year).filterIsInstance<SendTransaction.Success>()
                .first { it.overview.poolCrossingValue == null && it.fee != null }
            every { external.overview.raw } returns null
            coEvery { history.getTaxTransactions(uuid) } returns listOf(external)
            assertFailsWith<IncompleteHistory> { export(selected) { true } }
            assertFailsWith<EmptyExportYear> { export(selected, year = year - 1) { true } }
            assertEquals(3, paths.size)
            coEvery { history.getTaxTransactions(uuid) } returns listOf(external.copy(fee = null))
            assertFailsWith<MissingExportFee> { export(selected, allowIncomplete = true) { true } }
            coEvery { history.getTaxTransactions(uuid) } returns listOf(external.copy(timestamp = null))
            assertFailsWith<MissingExportDate> { export(selected, allowIncomplete = true) { true } }
            assertEquals(3, paths.size)
            coEvery { history.getTaxTransactions(uuid) } coAnswers {
                current = false
                emptyList()
            }
            assertFalse(export(selected) { true })
            assertEquals(3, paths.size)
            coVerify(exactly = 0) { history.getTransactions() }
            current = true
            coEvery { history.getTaxTransactions(uuid) } returns emptyList()
            assertFailsWith<EmptyExportYear> { export(selected) { true } }
            coEvery { history.getTaxTransactions(uuid) } returns transactions(year)
            assertFailsWith<EmptyExportYear> { export(selected, year = year - 2) { true } }
            assertEquals(3, paths.size)
            lateinit var revoked: File
            every { DeleteDiagnosticExportWorker.scheduleTax(any(), any()) } answers {
                revoked = secondArg()
                current = false
            }
            assertFalse(export(selected) { true })
            assertFalse(revoked.parentFile!!.exists())
            assertEquals(3, paths.size)
            current = true
            every { DeleteDiagnosticExportWorker.scheduleTax(any(), any()) } returns Unit
            coEvery { history.getTaxTransactions(uuid) } returns listOf(external)
            assertTrue(export(selected, allowIncomplete = true) { true })
            val partial = paths.last()
            val id = checkNotNull(partial.parentFile).name.removePrefix("tax-").substringBefore('-')
            assertEquals("Incomplete_Transaction_History_${year}_$id.csv", partial.name)
            coEvery { history.getTaxTransactions(uuid) } returns transactions(year)
            assertTrue(export(selected, allowIncomplete = true) { true })
            assertExportName(paths.last(), year)
            assertEquals(5, paths.size)
            coEvery { accounts.confirmSelection(selected) } returns null
            assertFalse(export(selected) { true })
            coVerify(exactly = 13) { history.getTaxTransactions(uuid) }
        } finally {
            unmockkObject(DeleteDiagnosticExportWorker.Companion)
            unmockkStatic(FileProvider::class)
            Dispatchers.resetMain()
        }
        val file = paths.first()
        repeat(5) {
            val chooser = shadowOf(context).nextStartedActivity
            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            val intent = checkNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
            assertEquals(Intent.ACTION_SEND, intent.action)
            assertEquals("text/csv", intent.type)
            assertFalse(intent.hasExtra(Intent.EXTRA_TEXT))
            assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, intent.flags)
            val uri = Uri.parse("content://synthetic/tax.csv")
            assertEquals(uri, intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
            assertEquals(uri, intent.clipData?.getItemAt(0)?.uri)
        }
        assertEquals(null, shadowOf(context).nextStartedActivity)
        assertExportName(file, year)
        val date = "01/01/$year 00:00:00"
        val rows = file.readLines().map { it.split(',') }
        assertEquals(
            listOf(
                listOf(
                    "Date", "Received Quantity", "Received Currency", "Sent Quantity", "Sent Currency",
                    "Fee Amount", "Fee Currency", "Tag",
                ),
                listOf(date, "1000.00000001", "ZEC", "", "", "", "", ""),
                listOf(date, "", "", "1000.00000002", "ZEC", "1000.00000001", "ZEC", ""),
                listOf(date, "", "", "", "", "0.00001", "ZEC", ""),
                listOf(date, "", "", "", "", "0.00002", "ZEC", ""),
                listOf(date, "", "", "", "", "0.00003", "ZEC", ""),
                listOf("12/31/$year 23:59:59", "", "", "", "", "0.00004", "ZEC", ""),
            ),
            rows,
        )
    }

    @Test
    fun csvEscapesCommasQuotesAndBothLineEndings() {
        val output = StringWriter()
        output.buffered().use {
            it.writeCsvRow(listOf("plain", "with,comma", "with\"quote", "with\rcarriage", "with\nnewline", ""))
        }

        assertEquals(
            "plain,\"with,comma\",\"with\"\"quote\",\"with\rcarriage\",\"with\nnewline\",\r\n",
            output.toString(),
        )
    }

    private fun transactions(year: Int): List<Transaction> {
        val date = Instant.parse("$year-01-01T00:00:00Z")
        fun receive(at: Instant) = mockk<ReceiveTransaction.Success> {
            every { timestamp } returns at
            every { overview.minedHeight } returns null
            every { amount } returns Zatoshi(100_000_000_001L)
        }
        fun send(overview: TransactionOverview, fee: Zatoshi?) = SendTransaction.Success(
            id = TransactionId.new(ByteArray(32)),
            amount = sentTransactionAmount(overview),
            timestamp = date,
            memoCount = 0,
            fee = fee,
            transactionOutputs = emptyList(),
            overview = overview,
            recipient = null,
        )
        val external = send(
            mockk {
                every { netValue } returns Zatoshi(200_000_000_003L)
                every { poolCrossingValue } returns null
                every { sentNoteCount } returns 1
                every { raw } returns FirstClassByteArray(byteArrayOf(1))
                every { minedHeight } returns BlockHeight.new(100L)
                every { zip318Kind } returns Zip318Kind.TRANSFER
            },
            Zatoshi(100_000_000_001L),
        )
        val migration = send(
            mockk {
                every { netValue } returns Zatoshi(1_000)
                every { poolCrossingValue } returns Zatoshi(500_000)
                every { minedHeight } returns null
                every { sentNoteCount } returns 0
                every { receivedNoteCount } returns 0
                every { totalReceived } returns Zatoshi(500_000)
            },
            null,
        )
        val historical = send(
            mockk {
                every { netValue } returns Zatoshi(2_000)
                every { poolCrossingValue } returns null
                every { minedHeight } returns null
                every { sentNoteCount } returns 0
                every { receivedNoteCount } returns 0
                every { totalReceived } returns Zatoshi(600_000)
            },
            Zatoshi(2_000),
        )
        val shielding = mockk<ShieldTransaction.Success> {
            every { timestamp } returns date
            every { overview.minedHeight } returns null
            every { fee } returns Zatoshi(3_000)
        }
        val boundary = Instant.parse("${year + 1}-01-01T00:00:00Z")
        fun pending(at: Instant, height: BlockHeight?) = mockk<ShieldTransaction.Pending> {
            every { timestamp } returns at
            every { overview.minedHeight } returns height
            every { overview.raw } returns FirstClassByteArray(byteArrayOf(1))
            every { fee } returns Zatoshi(4_000)
        }
        val failedShielding = mockk<ShieldTransaction.Failed> {
            every { timestamp } returns date
        }
        return listOf(
            receive(date.minusSeconds(1)), receive(date), external, migration, historical, shielding, failedShielding,
            pending(boundary.minusSeconds(1), BlockHeight.new(100)),
            pending(boundary, BlockHeight.new(101)),
            pending(date, null),
        )
    }
}
