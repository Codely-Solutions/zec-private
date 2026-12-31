package co.electriccoin.zcash.ui.common.usecase

import android.content.Context
import cash.z.ecc.android.sdk.ext.convertZatoshiToZec
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.android.sdk.model.AccountUuid
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.work.DeleteDiagnosticExportWorker
import java.nio.file.Files
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.currentCoroutineContext
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.provider.GetVersionInfoProvider
import co.electriccoin.zcash.ui.common.repository.ReceiveTransaction
import co.electriccoin.zcash.ui.common.repository.SendTransaction
import co.electriccoin.zcash.ui.common.repository.ShieldTransaction
import co.electriccoin.zcash.ui.common.repository.Transaction
import co.electriccoin.zcash.ui.common.repository.isPending
import co.electriccoin.zcash.ui.common.repository.awaitingDetails
import co.electriccoin.zcash.ui.common.repository.TransactionRepository
import co.electriccoin.zcash.ui.util.CURRENCY_TICKER
import co.electriccoin.zcash.ui.util.FileShareUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedWriter
import java.io.File
import java.time.Year
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

internal class IncompleteHistory : IllegalStateException("Transaction details are still missing")

internal class EmptyExportYear : IllegalStateException("No mined transactions for this year")

internal class MissingExportFee : IllegalStateException("A transaction fee is unavailable")

internal class MissingExportDate : IllegalStateException("A mined transaction has no date")

private const val FIRST_ZCASH_YEAR = 2016
internal val exportYears get() = FIRST_ZCASH_YEAR..Year.now(ZoneOffset.UTC).value

private val csvDate = DateTimeFormatter.ofPattern("MM/dd/yyyy HH:mm:ss").withZone(ZoneOffset.UTC)

private fun Transaction.exportDate(year: Int): String? =
    when {
        this is SendTransaction.Failed || this is ReceiveTransaction.Failed || this is ShieldTransaction.Failed -> null
        // Pending includes mined payments still awaiting confirmations at the UTC year boundary.
        isPending && overview.minedHeight == null -> null
        else -> {
            val date = timestamp?.atZone(ZoneOffset.UTC) ?: throw MissingExportDate()
            date.takeIf { it.year == year }?.let(csvDate::format)
        }
    }

class ExportTaxUseCase(
    private val transactionRepository: TransactionRepository,
    private val accountDataSource: AccountDataSource,
    private val versionInfoProvider: GetVersionInfoProvider,
    private val context: Context,
    private val walletAccess: WalletWriteAccess,
) {
    suspend operator fun invoke(
        account: WalletAccount,
        onShared: () -> Unit = {},
        year: Int = exportYears.last - 1,
        allowIncomplete: Boolean = false,
        ownsVisit: () -> Boolean,
    ): Boolean {
        require(year in exportYears)
        val token = walletAccess.token()
        if (!ownsVisit() || !walletAccess.permits(token)) return false
        val selection = accountDataSource.confirmSelection(account)
        val allowed = { selection?.canOperate() == true && walletAccess.permits(token) && ownsVisit() }
        return allowed() && withContext(Dispatchers.IO) {
            val report = getCsvReport(account.sdkAccount.accountUuid, year, allowIncomplete)
            ensureActive()
            if (!allowed()) return@withContext false
            if (report.rows.isEmpty()) throw EmptyExportYear()
            share(report, token, allowed, onShared)
        }
    }

    private suspend fun share(
        report: CsvReport,
        token: Long,
        allowed: () -> Boolean,
        onShared: () -> Unit,
    ): Boolean {
        val root = File(context.cacheDir, DeleteDiagnosticExportWorker.TAX_DIRECTORY).apply { mkdirs() }
        check(Files.isDirectory(root.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
        val id = java.util.UUID.randomUUID().toString()
        val folder = File(root, "tax-$id")
        val prefix = if (report.incomplete) "Incomplete_" else ""
        val output = File(folder, "${prefix}Transaction_History_${report.year}_${id.substringBefore('-')}.csv")
        // WorkManager admission must not hold the wallet reset lock or leave untracked data.
        runInterruptible { DeleteDiagnosticExportWorker.scheduleTax(context, output) }
        return walletAccess.write(token) {
            currentCoroutineContext().ensureActive()
            if (!allowed()) return@write false
            Files.createDirectory(folder.toPath())
            var handedOff = false
            try {
                writeCsvToFile(output, report.rows)
                val intent = FileShareUtil.newShareContentIntent(
                    context = context,
                    file = output,
                    sharePickerText = context.getString(R.string.taxExport_taxFile),
                    versionInfo = versionInfoProvider(),
                    fileType = "text/csv"
                )
                withContext(Dispatchers.Main.immediate) {
                    ensureActive()
                    if (allowed()) {
                        context.startActivity(intent)
                        handedOff = true
                        onShared()
                    }
                }
                handedOff
            } finally {
                if (!handedOff) {
                    output.delete()
                    folder.delete()
                }
            }
        } == true
    }

    private fun writeCsvToFile(
        outputFile: File,
        data: List<CsvEntry>
    ) {
        outputFile.outputStream().bufferedWriter().use { writer ->
            writer.writeCsvRow(
                listOf(
                    context.getString(R.string.tax_export_date),
                    context.getString(R.string.tax_export_received_quantity),
                    context.getString(R.string.tax_export_received_currency),
                    context.getString(R.string.tax_export_sent_quantity),
                    context.getString(R.string.tax_export_sent_currency),
                    context.getString(R.string.tax_export_fee_amount),
                    context.getString(R.string.tax_export_fee_currency),
                    context.getString(R.string.tax_export_tag)
                )
            )

            data.forEach {
                writer.writeCsvRow(
                    listOf(
                        it.date,
                        it.receivedQuantity,
                        it.receivedCurrency,
                        it.sentQuantity,
                        it.sentCurrency,
                        it.feeAmount,
                        it.feeCurrency,
                        it.tag,
                    )
                )
            }
        }
    }

    private suspend fun getCsvReport(accountUuid: AccountUuid, year: Int, allowIncomplete: Boolean): CsvReport {
        var missing = false
        val rows = transactionRepository
            .getTaxTransactions(accountUuid)
            .mapNotNull { transaction ->
                val dateString = transaction.exportDate(year) ?: return@mapNotNull null
                if (transaction.overview.awaitingDetails) missing = true
                when (transaction) {
                    is SendTransaction.Success,
                    is SendTransaction.Pending -> {
                        val overview = transaction.overview
                        val debit = overview.netValue
                        // The SDK reports a known wallet-internal pool crossing's net debit as its fee.
                        val fee = if (overview.poolCrossingValue != null) debit else transaction.fee.requiredForExport()
                        val sentQuantity = debit.takeIf { it > fee }?.minus(fee)

                        CsvEntry(
                            date = dateString,
                            receivedQuantity = "",
                            receivedCurrency = "",
                            sentQuantity = sentQuantity?.toCsvQuantity().orEmpty(),
                            sentCurrency = CURRENCY_TICKER.takeIf { sentQuantity != null }.orEmpty(),
                            feeAmount = fee.toCsvQuantity(),
                            feeCurrency = CURRENCY_TICKER,
                            tag = ""
                        )
                    }

                    is SendTransaction.Failed -> {
                        null
                    }

                    is ReceiveTransaction.Success,
                    is ReceiveTransaction.Pending -> {
                        CsvEntry(
                            date = dateString,
                            receivedQuantity = transaction.amount.toCsvQuantity(),
                            receivedCurrency = CURRENCY_TICKER,
                            sentQuantity = "",
                            sentCurrency = "",
                            feeAmount = "",
                            feeCurrency = "",
                            tag = ""
                        )
                    }

                    is ReceiveTransaction.Failed -> {
                        null
                    }

                    is ShieldTransaction.Pending,
                    is ShieldTransaction.Success -> {
                        val fee = transaction.fee.requiredForExport()
                        CsvEntry(
                            date = dateString,
                            receivedQuantity = "",
                            receivedCurrency = "",
                            sentQuantity = "",
                            sentCurrency = "",
                            feeAmount = fee.toCsvQuantity(),
                            feeCurrency = CURRENCY_TICKER,
                            tag = ""
                        )
                    }

                    is ShieldTransaction.Failed -> {
                        null
                    }
                }
            }
        // Check every row for missing dates and fees even when the user accepts incomplete details.
        if (missing && !allowIncomplete) throw IncompleteHistory()
        return CsvReport(year, rows, incomplete = missing)
    }
}

private class CsvReport(val year: Int, val rows: List<CsvEntry>, val incomplete: Boolean)

private data class CsvEntry(
    val date: String,
    val receivedQuantity: String,
    val receivedCurrency: String,
    val sentQuantity: String,
    val sentCurrency: String,
    val feeAmount: String,
    val feeCurrency: String,
    val tag: String,
)

private fun Zatoshi?.requiredForExport(): Zatoshi = this ?: throw MissingExportFee()

private fun Zatoshi.toCsvQuantity(): String =
    convertZatoshiToZec(scale = ZEC_DECIMAL_PLACES).stripTrailingZeros().toPlainString()

internal fun BufferedWriter.writeCsvRow(fields: List<String>) {
    write(fields.joinToString(",") { field ->
        if (field.any { it in ",\"\r\n" }) {
            "\"" + field.replace("\"", "\"\"") + "\""
        } else {
            field
        }
    })
    write("\r\n")
}

private const val ZEC_DECIMAL_PLACES = 8
