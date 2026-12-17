package co.electriccoin.zcash.app

import cash.z.ecc.android.sdk.model.FirstClassByteArray
import co.electriccoin.zcash.ui.common.repository.TransactionRepository
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlinx.coroutines.CancellationException
import android.app.Application
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.WalletInitMode
import cash.z.ecc.android.sdk.model.BlockHeight
import cash.z.ecc.android.sdk.model.PersistableWallet
import cash.z.ecc.android.sdk.model.ZcashNetwork
import cash.z.ecc.sdk.type.fromResources
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.InsufficientFundsException
import co.electriccoin.zcash.ui.common.datasource.ProposalDataSource
import co.electriccoin.zcash.ui.common.provider.ApplicationStateProvider
import co.electriccoin.zcash.ui.common.provider.IsTorEnabledStorageProvider
import co.electriccoin.zcash.ui.common.provider.LightWalletEndpointProvider
import co.electriccoin.zcash.ui.common.provider.PersistableWalletProvider
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.usecase.RestoreWalletUseCase
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.koin.core.context.GlobalContext

private const val ACTIVATION = 3_685_000L
private const val START_HEIGHT = 3_684_900L
private const val SYNC_TIMEOUT_MS = 600_000L
private const val FIRST_FORMAT = 5
private const val LAST_FORMAT = 7
private const val HEX_RADIX = 16

class MainnetObservation {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private inline fun <reified T : Any> dependency(): T = GlobalContext.get().get()
    private fun digest(data: ByteArray) =
        android.util.Base64.encodeToString(
            java.security.MessageDigest.getInstance("SHA-256").digest(data),
            android.util.Base64.NO_WRAP,
        )

    private fun checkpoint(value: String) {
        instrumentation.sendStatus(1, Bundle().apply { putString("observation", value) })
    }

    // This SDK exposes no public parser. Invoke the same debug backend used for enhancement.
    private suspend fun decodePublicFixtures(sync: Synchronizer) {
        checkpoint("backend")
        val backend = checkNotNull(sync.javaClass.getDeclaredField("backend").apply { isAccessible = true }.get(sync))
        val decode = backend.javaClass.getMethod(
            "decryptAndStoreTransaction", ByteArray::class.java, BlockHeight::class.java,
            kotlin.coroutines.Continuation::class.java,
        )
        checkpoint("method")
        val history = dependency<TransactionRepository>()
        val assets = instrumentation.context.assets
        for (version in FIRST_FORMAT..LAST_FORMAT) {
            checkpoint("asset_" + version)
            val raw = assets.open("nu8-$version").use { it.readBytes() }
            val txid = assets.open("nu8-$version.id").bufferedReader().use { it.readText() }
            checkpoint("invoke_" + version)
            val result = runCatching {
                suspendCoroutineUninterceptedOrReturn<FirstClassByteArray> { continuation ->
                    decode.invoke(backend, raw, BlockHeight.new(ACTIVATION), continuation)
                }
            }.getOrElse { error ->
                if (error is CancellationException || error !is Exception) throw error
                checkpoint("decode_" + version + "_error_" + error.javaClass.simpleName)
                null
            } ?: continue
            val expected = txid.chunked(2).map { it.toInt(HEX_RADIX).toByte() }.reversed().toByteArray()
            if (!result.byteArray.contentEquals(expected)) {
                checkpoint("decode_" + version + "_error_IdMismatch")
            } else {
                checkpoint("identity_" + version)
                // These unrelated public transactions must never appear as wallet details.
                check(history.transactions.filterNotNull().first().isEmpty())
                check(history.observeTransaction(txid).first() == null)
                checkpoint("decode_" + version + "_ok")
            }
        }
    }

    @Test
    fun observe() {
        check(context.packageName == "com.personal.zecprivate.foss.debug")
        check(context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
        check(ZcashNetwork.fromResources(context) == ZcashNetwork.Mainnet)
        val stage = InstrumentationRegistry.getArguments().getString("stage")
        check(stage == "cross" || stage == "restart")
        val birthday = START_HEIGHT
        runBlocking {
            withTimeout(SYNC_TIMEOUT_MS) {
                val wallets = dependency<PersistableWalletProvider>()
                val tor = dependency<IsTorEnabledStorageProvider>()
                if (stage == "cross") {
                    check(wallets.getPersistableWallet() == null)
                    tor.store(true)
                }
                check(tor.get() == true)
                val intent = checkNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                instrumentation.startActivitySync(intent)
                dependency<ApplicationStateProvider>().isInForeground.first { it }
                checkpoint("foreground")
                if (stage == "cross") {
                    val disposable = PersistableWallet.new(
                        application = context.applicationContext as Application,
                        zcashNetwork = ZcashNetwork.Mainnet,
                        endpoint = dependency<LightWalletEndpointProvider>().getDefaultEndpoint(),
                        walletInitMode = WalletInitMode.NewWallet,
                    )
                    dependency<RestoreWalletUseCase>()(
                        seedPhrase = disposable.seedPhrase,
                        enableTor = true,
                        birthday = BlockHeight.new(birthday),
                    )
                }
                val wallet = wallets.persistableWallet.filterNotNull().first()
                check(wallet.network == ZcashNetwork.Mainnet && wallet.birthday?.value == birthday)
                checkpoint("wallet")
                val provider = dependency<SynchronizerProvider>()
                val sync = provider.getSynchronizer()
                checkpoint("engine")
                val scanned = combine(sync.status, sync.networkHeight, sync.fullyScannedHeight) { state, tip, height ->
                    height?.value?.takeIf {
                        state == Synchronizer.Status.SYNCED && tip != null && it >= tip.value && it > ACTIVATION
                    }
                }.filterNotNull().first()
                check(provider.synchronizer.value === sync)
                checkpoint("scanned_" + scanned)
                val accounts = dependency<AccountDataSource>()
                val original = accounts.getSelectedAccount()
                val next = accounts.requestNextShieldedAddress(requireFresh = true)
                check(next.startsWith("u1") && next != original.unifiedAddress)
                val continuity =
                    context.getSharedPreferences("isolated-observation", android.content.Context.MODE_PRIVATE)
                val owner = digest(original.sdkAccount.accountUuid.value)
                val address = digest(next.toByteArray())
                if (stage == "cross") {
                    check(continuity.edit().putString("owner", owner).putString("address", address).commit())
                } else {
                    check(continuity.getString("owner", null) == owner)
                    check(checkNotNull(continuity.getString("address", null)) != address)
                    check(continuity.edit().clear().commit())
                }
                checkpoint("rotated")
                try {
                    dependency<ProposalDataSource>().createZip321Proposal(original, "zcash:" + next + "?amount=0.01")
                    error("Unexpected funded proposal")
                } catch (_: InsufficientFundsException) {
                    check(provider.synchronizer.value === sync && tor.get() == true)
                    checkpoint("unfunded")
                }
                if (stage == "restart" && InstrumentationRegistry.getArguments().getString("decode") == "true") {
                    runCatching { decodePublicFixtures(sync) }
                        .onFailure { checkpoint("failure_" + it.javaClass.simpleName) }
                        .getOrThrow()
                }
            }
        }
    }
}
