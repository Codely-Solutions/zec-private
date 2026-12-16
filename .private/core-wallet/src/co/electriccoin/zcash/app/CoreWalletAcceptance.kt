package co.electriccoin.zcash.app

import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.graphics.Color
import android.app.KeyguardManager
import android.content.Intent
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import android.accessibilityservice.AccessibilityService
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.screen.tor.settings.TorSettingsArgs
import co.electriccoin.zcash.ui.screen.updates.AppUpdateRepository
import co.electriccoin.zcash.ui.screen.send.Send
import co.electriccoin.zcash.ui.screen.send.SendTag
import co.electriccoin.zcash.ui.common.repository.SubmitProposalState
import co.electriccoin.zcash.ui.common.repository.ExchangeRateRepository
import co.electriccoin.zcash.ui.screen.send.model.AmountState
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.getString
import co.electriccoin.zcash.ui.design.util.TickerLocation
import co.electriccoin.zcash.ui.design.util.StringResource.Companion.NUMBER_FORMAT_LOCALE
import cash.z.ecc.android.sdk.model.ZecSendExt
import cash.z.ecc.android.sdk.model.BlockHeight
import cash.z.ecc.android.sdk.model.Memo
import cash.z.ecc.android.sdk.model.SeedPhrase
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.android.sdk.model.ZcashNetwork
import cash.z.ecc.android.sdk.model.ZecSend
import cash.z.ecc.android.sdk.model.TransactionId
import co.electriccoin.lightwallet.client.model.Response
import co.electriccoin.lightwallet.client.model.LightWalletEndpoint
import co.electriccoin.lightwallet.client.model.RawTransactionUnsafe
import cash.z.ecc.android.sdk.type.ServerValidation
import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.WalletCoordinator
import cash.z.ecc.android.sdk.internal.Backend
import cash.z.ecc.android.sdk.internal.model.TorClient
import cash.z.ecc.android.sdk.internal.model.TorHttp
import cash.z.ecc.sdk.model.AddressType
import cash.z.ecc.sdk.type.fromResources
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.TransactionProposal
import co.electriccoin.zcash.ui.common.model.SubmitResult
import co.electriccoin.zcash.ui.common.provider.AddressBookKeyStorageProvider
import co.electriccoin.zcash.ui.common.provider.AddressBookProvider
import co.electriccoin.zcash.ui.common.provider.AddressBookStorageProvider
import co.electriccoin.zcash.ui.common.provider.IsTorEnabledStorageProvider
import co.electriccoin.zcash.ui.common.provider.MetadataKeyStorageProvider
import co.electriccoin.zcash.ui.common.provider.MetadataProvider
import co.electriccoin.zcash.ui.common.provider.MetadataStorageProvider
import co.electriccoin.zcash.ui.common.provider.HttpClientProvider
import co.electriccoin.zcash.ui.common.provider.ApplicationStateProvider
import co.electriccoin.zcash.ui.common.provider.PersistableWalletProvider
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.WalletTransportAccess
import co.electriccoin.zcash.ui.common.repository.AddressBookRepository
import co.electriccoin.zcash.ui.common.repository.MetadataRepository
import co.electriccoin.zcash.ui.common.repository.ReceiveTransaction
import co.electriccoin.zcash.ui.common.repository.SendTransaction
import co.electriccoin.zcash.ui.common.repository.TransactionRepository
import co.electriccoin.zcash.ui.common.repository.WalletRepository
import co.electriccoin.zcash.ui.common.repository.ZashiProposalRepository
import co.electriccoin.zcash.ui.common.usecase.CreateProposalUseCase
import co.electriccoin.zcash.ui.common.usecase.RestoreWalletUseCase
import co.electriccoin.zcash.ui.common.usecase.ConfirmResyncUseCase
import io.ktor.client.request.get
import io.ktor.client.HttpClient
import io.ktor.client.plugins.ClientRequestException
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.launch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONArray
import org.junit.Test
import org.koin.core.context.GlobalContext
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy
import java.security.MessageDigest

/** Exercises the installed app graph. No mocks, SDK-only wallet, or mainnet spending. */
class CoreWalletAcceptance {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val arguments = InstrumentationRegistry.getArguments()
    private val reviewedDonationMemo = "Isolated testnet support 💚"
    private var approvalActions = 0
    private var reviewReadyChecks = 0
    private var reviewReadyWaitMillis = 0L
    private val resetContactLabel = "Synthetic reset contact"
    private inline fun <reified T : Any> dependency(): T = GlobalContext.get().get()
    // The guarded host briefly preserves this fixture around explicit target-data
    // erasure. It restores only this seed/birthday fixture, never an SDK database.
    private val fixtureFile get() = File(context.filesDir, "core-private.json")
    private fun fixture() = if (fixtureFile.exists()) JSONObject(fixtureFile.readText()) else JSONObject()
    private fun save(value: JSONObject) = fixtureFile.writeText(value.toString())

    @Test
    fun executeStage() = runBlocking {
        check(context.packageName == "com.personal.zecprivate.testnet.foss.debug")
        check(context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0)
        check(ZcashNetwork.fromResources(context) == ZcashNetwork.Testnet)
        check(arguments.getString("isolatedTestnet") == "valueless-coins-only")
        val stage = checkNotNull(arguments.getString("stage"))
        val transport = arguments.getString("transport") ?: "tor"
        check(transport in setOf("tor", "direct"))
        val useTor = transport == "tor"
        check(useTor || stage !in setOf("networkTargets", "rpcProbe", "transport", "transportProbe"))
        val started = System.nanoTime()
        withTimeout(900_000) {
            val preference = dependency<IsTorEnabledStorageProvider>()
            val modeProbe = stage == "torModeSave" || stage == "torModeResume"
            val walletProvider = dependency<PersistableWalletProvider>()
            val initializeTransport = !modeProbe || (stage == "torModeSave" && walletProvider.getPersistableWallet() == null)
            if (initializeTransport && stage !in setOf("settingsResetVerify", "reopenProbe")) {
                preference.store(useTor)
                check(preference.get() == useTor)
            }
            if (stage !in listOf("networkTargets", "rpcProbe", "receiptProbe")) {
                val intent = checkNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                instrumentation.startActivitySync(intent)
                withTimeout(15_000) { dependency<ApplicationStateProvider>().isInForeground.first { it } }
            }
            when (stage) {
                "receiptProbe" -> check(dependency<PersistableWalletProvider>().getPersistableWallet() == null)
                "torModeSave" -> saveOppositeTorMode(useTor)
                "torModeResume" -> verifyTorModeAfterRestart(useTor)
                "recipient" -> createWallet("recipient")
                "sender" -> createWallet("sender")
                "fund" -> {
                    val state = fixture()
                    check(state.getBoolean("claimAttempted"))
                    check(state.getString("fundingTxId").matches(Regex("[0-9a-f]{64}")))
                    checkWallet("sender")
                    val received = awaitFundingTransaction(state.getString("fundingTxId"), allowSyncRestart = !useTor)
                    awaitBalance(2_000_000)
                    check(balance()==received.amount.value)
                    withTimeout(850_000) {
                        while ((dependency<AccountDataSource>().getZashiAccount().spendableShieldedBalance?.value ?: 0L)<2_000_000L) delay(2_000)
                    }
                    // Reuse this already required spendability wait to establish the incoming
                    // confirmed state. Do not add another ten-block wait after recipient recovery.
                    val confirmed = withTimeout(60_000) {
                        dependency<TransactionRepository>().observeTransaction(state.getString("fundingTxId"))
                            .filterNotNull().first { it is ReceiveTransaction.Success }
                    }
                    state.put("fundedBalance", balance())
                        .put("fundConfirmedState",confirmed.overview.transactionState.toString())
                    save(state)
                }
                "upgrade", "restart" -> {
                    val state = fixture()
                    checkWallet("sender")
                    if (stage == "upgrade") {
                        awaitBalance(state.getLong("fundedBalance"))
                        check(balance() == state.getLong("fundedBalance"))
                        withTimeout(120_000) {
                            dependency<TransactionRepository>().observeTransaction(state.getString("fundingTxId"))
                                .filterNotNull().first { it is ReceiveTransaction.Success }
                        }
                    } else checkSent()
                }
                "send" -> {
                    val state = fixture()
                    checkWallet("sender")
                    check(!state.has("sendAttempted"))
                    awaitBalance(state.getLong("fundedBalance"))
                    val before = balance()
                    val destination = state.getString("recipientAddress")
                    check(destination.startsWith("utest1"))
                    checkNotNull(dependency<TransactionRepository>().resolveWalletAddress(destination))
                    check(!checkNotNull(context.getSystemService(android.app.KeyguardManager::class.java)).isDeviceSecure)
                    val proposals = dependency<ZashiProposalRepository>()
                    check(proposals.submitState.value == null)
                    var reviewAttempt = 0
                    awaitReviewSync()
                    val sdk = dependency<SynchronizerProvider>().getSynchronizer()
                    val account = dependency<AccountDataSource>().getZashiAccount()
                    beginClipboardCheck(state)
                    val multiUri = "zcash:$destination?amount=0.001&address.1=" +
                        state.getString("senderAddress") + "&amount.1=0.001"
                    val multiProposal = sdk.proposeFulfillingPaymentUri(account.sdkAccount, multiUri)
                    val multiDecoded = cash.z.wallet.sdk.internal.ffi.ProposalOuterClass.Proposal
                        .parseFrom(multiProposal.toByteArray())
                    val requested = multiDecoded.stepsList.sumOf { step ->
                        val parsed = org.zecdev.zip321.ZIP321.request(
                            uriString = step.transactionRequest,
                            context = org.zecdev.zip321.parser.ParserContext.TESTNET,
                            validatingRecipients = null
                        ) as org.zecdev.zip321.ZIP321.ParserResult.Request
                        parsed.paymentRequest.payments.size
                    }
                    check(requested == 2)
                    val rejected = runCatching {
                        dependency<co.electriccoin.zcash.ui.common.datasource.ProposalDataSource>()
                            .createZip321Proposal(account, multiUri)
                    }.exceptionOrNull()
                    check(rejected is co.electriccoin.zcash.ui.common.datasource.UnsupportedZip321PaymentCountException)
                    check(proposals.transactionProposal.value == null && proposals.submitState.value == null)
                    save(state.put("multiRecipientSdkAccepted", true).put("multiRecipientRejectedByWallet", true)
                        .put("multiRecipientPayments", requested).put("multiRecipientSubmitted", false))
                    co.electriccoin.zcash.ui.common.model.zcash.DonationPolicy.setIsolatedTestnetRecipient(destination)
                    dependency<NavigationRouter>().forward(co.electriccoin.zcash.ui.screen.donation.DonationArgs("2"))
                    enterEditableText("0.01")
                    clickUi(context.getString(co.electriccoin.zcash.ui.R.string.private_support_add_message), "expand_memo")
                    enterEditableText(reviewedDonationMemo, SendTag.SEND_MEMO_FIELD)
                    scrollToText(context.getString(co.electriccoin.zcash.ui.R.string.private_support_review))
                    var reviewRetryAvailable = true
                    suspend fun openReview() {
                        reviewAttempt++
                        awaitReviewSync()
                        val logBoundary = "CORE_REVIEW_BEGIN_" + reviewAttempt
                        android.util.Log.i("CoreReview", logBoundary)
                        val reviewText = context.getString(co.electriccoin.zcash.ui.R.string.private_support_review)
                        val proposalFailed = context.getString(co.electriccoin.zcash.ui.R.string.private_support_failed)
                        suspend fun requestReview(): TransactionProposal? {
                            try {
                                clickUi(reviewText, "form_review")
                            } catch (error: Exception) {
                                proposalFailureDiagnostic(logBoundary, reviewAttempt)
                                throw error
                            }
                            return withTimeoutOrNull(45_000) {
                                var pending = proposals.transactionProposal.value
                                while (pending == null) {
                                    val insufficientTitle = context.getString(
                                        co.electriccoin.zcash.ui.R.string.sheet_insufficientBalance_title
                                    )
                                    if (hasUiText(insufficientTitle) || hasUiText(proposalFailed)) {
                                        proposalFailureDiagnostic(logBoundary, reviewAttempt)
                                        error("Core UI rejected the donation proposal")
                                    }
                                    delay(200)
                                    pending = proposals.transactionProposal.value
                                }
                                pending
                            }
                        }
                        var proposal = requestReview()
                        if (proposal == null && reviewRetryAvailable && proposals.submitState.value == null &&
                            hasUiText(reviewText) && hasUiText(reviewedDonationMemo) && !hasUiText(proposalFailed)
                        ) {
                            reviewRetryAvailable = false
                            proposalFailureDiagnostic(logBoundary, reviewAttempt)
                            proposal = proposals.transactionProposal.value ?: requestReview()
                        }
                        if (proposal == null) {
                            // Keep the bounded log classification last, even if input validation fails.
                            runCatching { validateSendInput(destination, "proposal_timeout") }
                            println("CORE_ACCOUNTING_DIAGNOSTIC " + JSONObject()
                                .put("ui_control", "form_review").put("ui_outcome", "proposal_timeout")
                                .put("submit_state_class", proposals.submitState.value?.javaClass?.simpleName ?: "none"))
                            proposalFailureDiagnostic(logBoundary, reviewAttempt)
                            error("Core UI review did not create a proposal")
                        }
                        check(proposal is co.electriccoin.zcash.ui.common.datasource.RegularTransactionProposal)
                        if (proposal.proposal.usesOrchardInputs()) {
                            clickUi(
                                context.getString(co.electriccoin.zcash.ui.R.string.send_orchardWarning_continue),
                                "orchard_continue"
                            )
                        }
                        // SmallTopAppBar uppercases titles; body and button text retain their case.
                        waitUi(
                            context.getString(co.electriccoin.zcash.ui.R.string.send_confirmationTitle).uppercase(),
                            "review_title"
                        )
                        waitUi("0.01", "review_amount", exact = false)
                        scrollToText(reviewedDonationMemo)
                        co.electriccoin.zcash.ui.common.model.zcash.DonationPolicy.requireShielded(
                            proposal.proposal,
                            ZecSend(proposal.destination, proposal.amount, proposal.memo, null)
                        )
                        check(proposal.isDonation)
                        check(proposal.amount.value == 1_000_000L)
                        check(proposal.destination.address == destination)
                        check(proposal.memo.value == reviewedDonationMemo)
                    }
                    openReview()
                    check(instrumentation.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
                    withTimeout(15_000) { proposals.transactionProposal.first { it == null } }
                    check(proposals.submitState.value == null)
                    check(balance() == before)
                    waitUi(context.getString(co.electriccoin.zcash.ui.R.string.private_support_review), "cancel_retained_donation")
                    // Cancellation retains Support development; do not push another route.
                    openReview()
                    state.put("sendAttempted", true).put("balanceBeforeSend", before)
                        .put("uiReview", true).put("uiCancelNoSubmission", true)
                    save(state)
                    // One real UI approval only. No direct repository submit or auth substitution.
                    val approvalBoundary = "CORE_APPROVAL_BEGIN_1"
                    android.util.Log.i("CoreReview", approvalBoundary)
                    clickUi(context.getString(co.electriccoin.zcash.ui.R.string.tabs_send), "review_approve")
                    val result = withTimeout(180_000) {
                        proposals.submitState.filterNotNull().first { it is SubmitProposalState.Result }
                    }.let { (it as SubmitProposalState.Result).submitResult }
                    save(fixture().put("uiApproval", true))
                    fun safeDescription(value: String?): String? = value
                        ?.replace(Regex("[0-9a-fA-F]{64,}"), "[hex omitted]")
                        ?.replace(Regex("utest1[a-z0-9]+"), "[isolated test address]")?.take(400)
                    val diagnostic=JSONObject().put("type",result.javaClass.simpleName)
                        .put("tx_ids",JSONArray(result.txIds)).put("manual_resubmissions",0)
                    when (result) {
                        is SubmitResult.Failure -> diagnostic.put("code",result.code).put("description",safeDescription(result.description))
                        is SubmitResult.GrpcFailure -> diagnostic.put("reason",result.reason?.name).put("description",safeDescription(result.description))
                        is SubmitResult.Partial -> diagnostic.put("statuses",JSONArray(result.statuses.map { safeDescription(it) }))
                        is SubmitResult.Error -> diagnostic.put("cause_class",result.cause.javaClass.simpleName)
                        is SubmitResult.Success -> Unit
                    }
                    if (result !is SubmitResult.Success) {
                        diagnostic.put("rpc_failure", submissionRpcDiagnostic(approvalBoundary))
                    }
                    println("CORE_SEND_DIAGNOSTIC $diagnostic")
                    save(state.put("uiApproval",true).put("initialSubmitType",result.javaClass.simpleName).put("candidateTxIds",JSONArray(result.txIds)))
                    // The app deliberately keeps attempted gRPC failures pending
                    // for SDK resubmission. Observe that exact transaction; never
                    // invoke submit again or accept an unconfirmed result.
                    check((result is SubmitResult.Success || result is SubmitResult.GrpcFailure) && result.txIds.size == 1) {
                        "Submission did not establish one accepted or SDK-pending transaction"
                    }
                    state.put("txId", result.txIds.single()); save(state)
                    checkSent()
                    finishClipboardCheck()
                }
                "reopenProbe" -> {
                    check(!useTor && preference.get() == false)
                    val state = fixture()
                    checkWallet("recipient")
                    val wallet = walletProvider.requirePersistableWallet()
                    check(wallet.birthday?.value == state.getLong("recipientBirthday"))
                    check(getOwnedTestnetAddress("recipient") == state.getString("recipientAddress"))
                    checkEmptyWalletSync("reopen_probe")
                }
                "restore", "restoreProbe" -> {
                    val state = fixture()
                    check(dependency<PersistableWalletProvider>().getPersistableWallet() == null)
                    dependency<RestoreWalletUseCase>()(
                        seedPhrase = SeedPhrase.new(state.getString("recipientSeed")),
                        enableTor = useTor,
                        birthday = BlockHeight.new(state.getLong("recipientBirthday")),
                    )
                    check(preference.get() == useTor) { "Restore changed the requested transport" }
                    val restored = dependency<PersistableWalletProvider>().persistableWallet.filterNotNull().first()
                    check(restored.birthday?.value == state.getLong("recipientBirthday"))
                    checkWallet("recipient")
                    if (stage == "restoreProbe") {
                        checkEmptyWalletSync("restore_probe")
                    } else {
                        val transaction = withTimeout(600_000) {
                            dependency<TransactionRepository>().observeTransaction(state.getString("txId"))
                                .filterNotNull().first { it is ReceiveTransaction && it.overview.minedHeight != null }
                        }
                        check(transaction.amount.value == 1_000_000L)
                        check(dependency<TransactionRepository>().getMemos(transaction).single() == reviewedDonationMemo)
                        awaitBalance(1_000_000)
                        check(balance() == 1_000_000L)
                        save(state.put("restoreMinedHeight", checkNotNull(transaction.overview.minedHeight).value)
                            .put("restoreTransactionState", transaction.overview.transactionState.toString()))
                    }
                }
                "settingsReset" -> prepareSettingsReset(keepMetadata = false)
                "settingsResetKeep" -> prepareSettingsReset(keepMetadata = true)
                "settingsResetVerify" -> verifySettingsResetAndRestore(useTor)
                "transport", "transportProbe" -> try {
                    runTransport(probeOnly = stage == "transportProbe")
                } catch (error: Exception) {
                    println("CORE_SYNC_DIAGNOSTIC " + JSONObject()
                        .put("phase", "transport_exception")
                        .put("exception_class", error.javaClass.simpleName)
                        .put("http_status", (error as? ClientRequestException)?.response?.status?.value)
                        .put("cause_class", error.cause?.javaClass?.simpleName ?: "none"))
                    throw error
                }
                "rpcProbe" -> {
                    check(dependency<PersistableWalletProvider>().getPersistableWallet() == null)
                    val tor = createPublicProbeTor()
                    try {
                        save(fixture().put("nativeRpcProbe", nativeRpcProbe(tor, arguments.getString("probeTxId"))))
                    } finally {
                        withContext(NonCancellable) { tor.dispose() }
                    }
                }
                "networkTargets" -> {
                    check(dependency<PersistableWalletProvider>().getPersistableWallet() == null)
                    val backend=Proxy.newProxyInstance(Backend::class.java.classLoader,arrayOf(Backend::class.java)) { _, _, _ ->
                        error("Wallet access forbidden during isolated Tor bootstrap")
                    } as Backend
                    val tor=TorClient.new(File(context.cacheDir,"core-bootstrap-tor"),backend)
                    try {
                        save(fixture().put("nativeRpcProbe", nativeRpcProbe(tor, null)))
                        val isolated=tor.isolatedTorClient()
                        HttpClient(TorHttp) {
                            engine { this.tor=isolated; retryLimit=1 }
                            expectSuccess=true
                        }.use { client ->
                            val addresses = JSONObject()
                            for (host in listOf("testnet.zec.rocks", "zcashfaucet.jinolabs.xyz")) {
                                val hostAddresses=JSONArray()
                                if (host=="testnet.zec.rocks") {
                                    java.net.InetAddress.getAllByName(host).forEach { hostAddresses.put(it.hostAddress) }
                                }
                                for (type in listOf("A", "AAAA")) {
                                    val result = JSONObject(client.get("https://dns.google/resolve?name=$host&type=$type").bodyAsText())
                                    val answers = result.optJSONArray("Answer") ?: continue
                                    for (index in 0 until answers.length()) {
                                        val answer = answers.getJSONObject(index)
                                        if (answer.optInt("type") in listOf(1, 28)) hostAddresses.put(answer.getString("data"))
                                    }
                                }
                                check(hostAddresses.length()>0)
                                addresses.put(if (host=="testnet.zec.rocks") "bulk" else "sensitive",hostAddresses)
                            }
                            check(addresses.length() > 0)
                            println("CORE_TARGETS $addresses")
                            // Public firewall fixture only: no wallet, account or provider data.
                            // Sensitive requests below still use native Tor under the installed firewall.
                            val publicStarted = System.nanoTime()
                            val connection = java.net.URL(
                                "https://onionoo.torproject.org/details?running=true&fields=or_addresses"
                            ).openConnection() as javax.net.ssl.HttpsURLConnection
                            val directory = try {
                                connection.connectTimeout = 20_000
                                connection.readTimeout = 20_000
                                connection.instanceFollowRedirects = false
                                connection.useCaches = false
                                connection.setRequestProperty("Connection", "close")
                                check(connection.responseCode == 200)
                                val bytes = connection.inputStream.use { it.readNBytes(2_097_153) }
                                check(bytes.size in 1..2_097_152)
                                JSONObject(String(bytes, Charsets.UTF_8))
                            } finally {
                                connection.disconnect()
                            }
                            val relays = directory.getJSONArray("relays")
                            check(relays.length() in 1000..20000)
                            File(context.filesDir, "core-relays.json").writeText(directory.toString())
                            save(fixture().put("publicRelayFetchMillis", (System.nanoTime() - publicStarted) / 1_000_000))
                        }
                    } finally {
                        withContext(NonCancellable) { tor.dispose() }
                    }
                }
                else -> error("Unsupported core stage")
            }
            if (stage != "torModeSave") check(preference.get() == useTor)
        }
        val receipt = JSONObject().put("stage", stage).put("passed", true)
            .put("network", "zcash-testnet").put("tor_enabled", useTor)
            .put("transport", if (useTor) "Tor sensitive RPCs; upstream direct bulk" else "direct")
            .put("seconds", (System.nanoTime() - started) / 1_000_000_000.0)
        if (stage == "torModeSave" || stage == "torModeResume") {
            receipt.put("process_id", android.os.Process.myPid())
                .put("saved_mode", if (stage == "torModeSave") !useTor else useTor)
                .put("wallet_preserved", true)
                .put("admission_blocked_until_restart", stage == "torModeSave")
            if (stage == "torModeResume" && arguments.getString("torModeRouteProbe") == "true") {
                receipt.put("sdk_endpoint_recovered", true)
            }
        }
        if (stage in listOf("send", "restart", "restore")) receipt.put("txId", fixture().getString("txId"))
        if (useTor && stage in listOf("rpcProbe", "networkTargets", "fund")) {
            receipt.put("native_rpc_probe", fixture().getJSONObject("nativeRpcProbe"))
        }
        if (stage=="transportProbe") receipt.put("probe_only", true)
        if (stage == "fund") {
            receipt.put("funding_txid", fixture().getString("fundingTxId"))
                .put("balance_zatoshi", fixture().getLong("fundedBalance"))
                .put("app_transaction_state", fixture().getString("fundConfirmedState"))
            if (useTor) {
                receipt.put("public_relay_directory_transport", "direct HTTPS before wallet firewall; no wallet data")
                    .put("public_relay_fetch_millis", fixture().getLong("publicRelayFetchMillis"))
            }
        }
        if (stage=="sender") receipt.put("scanned_height",fixture().getLong("preflightScannedHeight"))
            .put("network_height",fixture().getLong("preflightNetworkHeight"))
            .put("mode",fixture().getString("preflightMode"))
        if (stage in listOf("fund", "upgrade")) receipt.put("database_input", databaseInputDiagnostic())
        if (stage=="send") receipt.put("fee_zatoshi",fixture().getLong("feeZatoshi"))
            .put("initial_submit_type",fixture().getString("initialSubmitType")).put("manual_resubmissions",0)
            .put("ui_review",fixture().getBoolean("uiReview"))
            .put("ui_cancel_no_submission",fixture().getBoolean("uiCancelNoSubmission"))
            .put("ui_approval",fixture().getBoolean("uiApproval"))
            .put("ui_approval_actions",approvalActions)
            .put("ui_review_sync_checks",reviewReadyChecks)
            .put("ui_review_sync_wait_millis",reviewReadyWaitMillis)
            .put("setup","production support screen; actual donation review/cancel and approval clicks")
            .put("shielded_donation",true).put("automatic_identifying_memo",false).put("reviewed_memo_verified",true)
            .put("clipboard_metadata_verified",fixture().getBoolean("clipboardMetadataVerified"))
            .put("newer_clipboard_preserved",fixture().getBoolean("newerClipboardPreserved"))
            .put("clipboard_lease_age_ms",fixture().getLong("clipboardLeaseAgeMs"))
            .put("multi_recipient_sdk_accepted",fixture().getBoolean("multiRecipientSdkAccepted"))
            .put("multi_recipient_wallet_rejected",fixture().getBoolean("multiRecipientRejectedByWallet"))
            .put("multi_recipient_submitted",false)
            .put("biometric_prompt_executed",false)
        if (stage=="restore") receipt.put("mined_height",fixture().getLong("restoreMinedHeight"))
            .put("amount_zatoshi",1_000_000L).put("app_transaction_state",fixture().getString("restoreTransactionState"))
            .put("reviewed_memo_verified",true)

        // Deliver the bounded receipt on the instrumentation channel so a busy
        // wallet log buffer cannot discard the outcome before the host reads it.
        instrumentation.sendStatus(1000, android.os.Bundle().apply {
            putString("zec_core_receipt", receipt.toString())
        })
    }

    /** Test-only: the host restores DROP independently after receiving requested.json. */
    private suspend fun runTransport(probeOnly: Boolean) = kotlinx.coroutines.coroutineScope {
        val started = System.nanoTime()
        fun elapsed() = (System.nanoTime() - started) / 1_000_000
        fun mark(phase: String) {
            println("CORE_SYNC_DIAGNOSTIC " + JSONObject().put("phase", phase)
                .put("elapsed_ms", elapsed()).put("probe_only", probeOnly))
        }
        mark("transport_start")
        val provider = dependency<SynchronizerProvider>()
        val original = provider.getSynchronizer()
        withTimeout(120_000) { original.status.first { it == Synchronizer.Status.SYNCED } }
        val height = original.fullyScannedHeight.filterNotNull().first()
        val beforeBalance = balance()
        val fundingId = if (probeOnly) {
            check(beforeBalance == 0L && !fixture().has("fundingTxId")) { "Probe requires an unfunded fixture" }
            null
        } else fixture().getString("fundingTxId")
        mark("wallet_ready_before_outage")
        val endpoint = dependency<PersistableWalletProvider>().requirePersistableWallet().endpoint
        requireEndpointReady(original, "before_outage")
        mark("endpoint_ready_before_outage")
        val updates = dependency<AppUpdateRepository>()
        val updateBefore = try {
            updates.readLatestRelease()
        } catch (_: IOException) {
            // The read is public metadata routed through the same app Tor path.
            mark("updater_read_before_outage_retry")
            delay(2_000)
            updates.readLatestRelease()
        }
        mark("updater_read_before_outage_succeeded")
        // Resolve public endpoint DNS before the host starts its 35-second DROP window.
        val bulkAddress = withContext(kotlinx.coroutines.Dispatchers.IO) {
            java.net.InetSocketAddress(endpoint.host, endpoint.port).also { check(!it.isUnresolved) }
        }
        File(context.filesDir, "core-sync-ready.json").writeText(
            JSONObject().put("ready", true).put("height", height.value).put("probe_only", probeOnly).toString())
        mark("ready_waiting_for_drop")
        withTimeout(60_000) { while (!File(context.filesDir, "core-sync-drop").exists()) delay(100) }
        val dropMs = elapsed()
        mark("drop_observed")
        val metadataStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val updateStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val metadataSucceeded = java.util.concurrent.atomic.AtomicBoolean(false)
        val updateSucceeded = java.util.concurrent.atomic.AtomicBoolean(false)
        val metadataFinishedMs = java.util.concurrent.atomic.AtomicLong(-1)
        val updateFinishedMs = java.util.concurrent.atomic.AtomicLong(-1)
        val metadataJob = launch(kotlinx.coroutines.Dispatchers.IO) {
            mark("metadata_start")
            metadataStarted.complete(Unit)
            try {
                metadataSucceeded.set(original.validateServerEndpoint(context, endpoint) == ServerValidation.Valid)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A failed read is fail-closed; never retain endpoint or response data.
            } finally {
                metadataFinishedMs.set(elapsed())
                mark("metadata_finished")
            }
        }
        val updateJob = launch(kotlinx.coroutines.Dispatchers.Main) {
            mark("update_start")
            updateStarted.complete(Unit)
            try {
                updates.readLatestRelease()
                updateSucceeded.set(true)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A failed read is fail-closed; pending native reads are checked below.
            } finally {
                updateFinishedMs.set(elapsed())
                mark("update_finished")
            }
        }
        metadataStarted.await()
        updateStarted.await()
        // Observe failure or pending native work without cancelling and waiting on JNI.
        delay(8_000)
        mark("outage_observation_complete")
        check(!metadataSucceeded.get()) { "Sensitive metadata succeeded during DROP" }
        check(!updateSucceeded.get()) { "Update request succeeded during DROP" }
        mark("direct_tls_start")
        checkPublicEndpointTls(endpoint, bulkAddress)
        mark("direct_tls_finished")
        check(!metadataSucceeded.get() && !updateSucceeded.get()) { "Sensitive read succeeded before DROP release marker" }
        val requestedMs = elapsed()
        File(context.filesDir, "core-sync-requested.json").writeText(JSONObject()
            .put("requested", true).put("metadata_blocked", true).put("update_blocked", true)
            .put("direct_bulk_reachable", true).put("probe_only", probeOnly)
            .put("outage_observed_ms", requestedMs - dropMs)
            .put("metadata_completed_during_outage", metadataJob.isCompleted)
            .put("update_completed_during_outage", updateJob.isCompleted).toString())
        mark("requested_marker_written")
        // Only now may cancellation wait for native completion: the host has its marker,
        // holds DROP for its existing 10 seconds, counts blocked packets and restores it.
        // No timeout wrapper is claimed to interrupt JNI. These are structured children.
        metadataJob.cancel()
        updateJob.cancel()
        // Exercise the real caller dispatcher while native disposal may still be pending.
        // The host already has its release marker, so this check cannot recreate the DROP cycle.
        val heartbeatStartedMs = elapsed()
        mark("update_ui_heartbeat_start")
        val updateUiResponsive = withTimeout(5_000) {
            withContext(kotlinx.coroutines.Dispatchers.Main) { true }
        }
        val updateUiHeartbeatMs = elapsed() - heartbeatStartedMs
        check(updateUiResponsive && updateUiHeartbeatMs < 5_000) { "Update cancellation blocked the UI dispatcher" }
        mark("update_ui_heartbeat_finished")
        metadataJob.join()
        updateJob.join()
        mark("outage_children_joined")
        dependency<ConfirmResyncUseCase>()(BlockHeight.new(height.value - 1))
        val recovered = withTimeout(180_000) { provider.synchronizer.filterNotNull().first { it !== original } }
        withTimeout(180_000) {
            recovered.status.first { it == Synchronizer.Status.SYNCED }
            recovered.fullyScannedHeight.filterNotNull().first { it.value >= height.value }
            while (balance() != beforeBalance) delay(500)
            if (!probeOnly) {
                dependency<TransactionRepository>().observeTransaction(checkNotNull(fundingId))
                    .filterNotNull().first { it is ReceiveTransaction.Success }
            }
            requireEndpointReady(recovered, "after_outage")
        }
        mark("wallet_recovered")
        var updateStatusAfter = 200
        val updateValidAfter = try {
            check(updates.readLatestRelease().versionCode > 0)
            mark("update_after_valid")
            true
        } catch (error: ClientRequestException) {
            // A confirmed quota response proves the post-outage HTTPS path
            // worked. The earlier parsed release establishes usable metadata.
            updateStatusAfter = error.response.status.value
            val headers = error.response.headers
            val throttled = updateStatusAfter == 429 || (updateStatusAfter == 403 &&
                (headers["X-RateLimit-Remaining"] == "0" || headers["Retry-After"] != null))
            if (!throttled) throw error
            mark("update_after_rate_limited")
            false
        }
        val result = JSONObject().put("sync_restarted", true).put("synced", true).put("balance_preserved", true)
            .put("update_metadata_valid_before", updateBefore.versionCode > 0)
            .put("update_metadata_valid_after", updateValidAfter).put("update_blocked_during_outage", true)
            .put("update_http_status_after", updateStatusAfter).put("update_rate_limited_after", !updateValidAfter)
            .put("probe_only", probeOnly).put("scanned_height", recovered.fullyScannedHeight.value?.value)
            .put("outage_marker_ms", requestedMs).put("outage_observed_ms", requestedMs - dropMs)
            .put("metadata_finished_ms", metadataFinishedMs.get())
            .put("update_finished_ms", updateFinishedMs.get()).put("total_ms", elapsed())
            .put("update_ui_responsive", updateUiResponsive).put("update_ui_heartbeat_ms", updateUiHeartbeatMs)
        if (!probeOnly) result.put("history_preserved", true)
        File(context.filesDir, "core-sync-result.json").writeText(result.toString())
        mark("transport_finished")
    }
    private suspend fun createPublicProbeTor(): TorClient {
        val backend = Proxy.newProxyInstance(Backend::class.java.classLoader, arrayOf(Backend::class.java)) { _, _, _ ->
            error("Wallet access forbidden during unfunded native RPC diagnostic")
        } as Backend
        return TorClient.new(File(context.cacheDir, "core-rpc-probe-tor"), backend)
    }

    private fun rejectionCode(description: String): Int? =
        Regex("Failed to submit transaction \\((-?\\d+)\\):").find(description)
            ?.groupValues?.get(1)?.toIntOrNull()

    private suspend fun nativeRpcProbe(tor: TorClient, lookupTxId: String?): JSONObject {
        val result = JSONObject().put("wallet_access", false).put("valid_transaction_submissions", 0)
        val started = System.nanoTime()
        val isolated = tor.isolatedTorClient()
        try {
            val client = isolated.createWalletClient("https://testnet.zec.rocks:443")
            try {
                val height = withTimeout(30_000) { client.getLatestBlockHeight() }
                result.put("height_response_class", height.javaClass.simpleName)
                if (height is Response.Success) {
                    result.put("height", height.result.value)
                } else {
                    val failure = height as Response.Failure
                    result.put("sdk_code", failure.code)
                    println("CORE_NATIVE_ERROR " + result.put("probe_stage", "latest_height"))
                    error("Unfunded native Tor latest-height RPC failed")
                }
                if (lookupTxId != null) {
                    check(lookupTxId.matches(Regex("[0-9a-f]{64}")))
                    val lookup = withTimeout(30_000) {
                        client.fetchTransaction(TransactionId.new(lookupTxId).value.byteArray)
                    }
                    val detail = JSONObject().put("response_class", lookup.javaClass.simpleName)
                    if (lookup is Response.Success) {
                        val transaction = lookup.result
                        detail.put("known", true).put("state", transaction.javaClass.simpleName)
                        if (transaction is RawTransactionUnsafe.MainChain) {
                            detail.put("height", transaction.height.value)
                        }
                    } else {
                        detail.put("known", false).put("sdk_code", (lookup as Response.Failure).code)
                    }
                    result.put("lookup_tx_id", lookupTxId).put("previous_test_transaction_lookup", detail)
                }
                // One malformed byte cannot be a valid signed transaction and spends no funds.
                val rejected = withTimeout(30_000) { client.submitTransaction(byteArrayOf(0)) }
                result.put("malformed_submit_calls", 1).put("submit_response_class", rejected.javaClass.simpleName)
                val code = when (rejected) {
                    is Response.Failure -> {
                        result.put("sdk_code", rejected.code)
                        rejectionCode(rejected.description.orEmpty())
                    }
                    is Response.Success -> rejected.result.code.takeIf { it != 0 }
                }
                result.put("native_rejection_code", code ?: JSONObject.NULL)
                result.put("seconds", (System.nanoTime() - started) / 1_000_000_000.0)
                if (code == null || code == 0) {
                    println("CORE_NATIVE_ERROR " + result.put("probe_stage", "malformed_submit"))
                    error("Native Tor malformed-transaction RPC did not establish server rejection")
                }
                return result
            } finally {
                withContext(NonCancellable) { client.dispose() }
            }
        } catch (error: Exception) {
            result.put("exception_class", error.javaClass.simpleName)
                .put("seconds", (System.nanoTime() - started) / 1_000_000_000.0)
            println("CORE_NATIVE_ERROR $result")
            throw error
        } finally {
            withContext(NonCancellable) { isolated.dispose() }
        }
    }

    private fun submissionRpcDiagnostic(boundary: String): JSONObject {
        val result = JSONObject()
        try {
            val descriptor = instrumentation.uiAutomation.executeShellCommand(
                "timeout 3 logcat -d -b main -v raw --uid=" + android.os.Process.myUid()
            )
            val captured = android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).use {
                String(it.readNBytes(2_097_152), Charsets.UTF_8)
            }
            val start = captured.lastIndexOf(boundary)
            result.put("approval_marker_found", start >= 0)
            if (start >= 0) {
                val logs = captured.substring(start)
                val code = rejectionCode(logs)
                result.put("native_rejection_code", code ?: JSONObject.NULL)
                result.put("height_preflight_failed", logs.contains(
                    "Could not read the server height before submitting"
                ))
                result.put("sdk_submit_failure_logged", logs.contains(
                    "FAILURE! submit transaction failed with gRPC response"
                ))
                result.put("raw_submit_results_logged", logs.contains("Internal transaction submit results:"))
                val relevant = logs.lineSequence().filter { it.contains("Failed to submit transaction (") }.take(3)
                val tokens = relevant.flatMap { line ->
                    Regex("\\b(?:[a-z][a-z0-9]+-){1,8}[a-z0-9]+\\b").findAll(line)
                        .map { it.value.take(80) }
                }.distinct().take(12).toList()
                result.put("rejection_reason_tokens", JSONArray(tokens))
            }
        } catch (error: Exception) {
            result.put("capture_failure_class", error.javaClass.simpleName)
        }
        return result
    }

    @Suppress("DEPRECATION")
    private suspend fun proposalFailureDiagnostic(logBoundary: String, reviewAttempt: Int) {
        var logAvailable = false
        var capped = false
        var logs = ""
        var readFailureClass: String? = null
        try {
            // Static command plus our own UID only. Never emit captured log lines or messages.
            val descriptor = instrumentation.uiAutomation.executeShellCommand(
                "logcat -d -v raw --uid=" + android.os.Process.myUid() + " -t 600"
            )
            android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { stream ->
                val bytes = ByteArray(131_072)
                var count = 0
                while (count < bytes.size) {
                    val read = stream.read(bytes, count, bytes.size - count)
                    if (read < 0) break
                    count += read
                }
                capped = count == bytes.size
                val captured = String(bytes, 0, count, Charsets.UTF_8)
                val boundary = captured.lastIndexOf(logBoundary)
                logAvailable = boundary >= 0
                logs = if (logAvailable) captured.substring(boundary + logBoundary.length) else ""
            }
        } catch (error: Exception) {
            readFailureClass = error.javaClass.name
        }
        val invalidEnums = listOf("INVALID_AMOUNT", "INVALID_ADDRESS", "INVALID_MEMO")
            .filter { Regex("\\b" + it + "\\b").containsMatchIn(logs) }
        val exceptionClasses = Regex(
            "\\b(?:[a-zA-Z_$][a-zA-Z0-9_$]*\\.)+[A-Z][A-Za-z0-9_$]*(?:Exception|Error)\\b"
        ).findAll(logs).map { it.value }.distinct().take(6).toList()
        val insufficient = Regex("Insufficient balance \\(have ([0-9]{1,16}), need ([0-9]{1,16}) including fee\\)")
            .find(logs)
        val selected = dependency<AccountDataSource>().getSelectedAccount()
        val zashi = dependency<AccountDataSource>().getZashiAccount()
        val synchronizer = dependency<SynchronizerProvider>().getSynchronizer()
        fun visible(id: Int): Boolean {
            val node = findUi(context.getString(id), true, false, UiProbe())
            return (node != null).also { node?.recycle() }
        }
        println("CORE_ACCOUNTING_DIAGNOSTIC " + JSONObject()
            .put("ui_control", "form_review").put("ui_outcome", "proposal_log_classification")
            .put("review_attempt", reviewAttempt)
            .put("insufficient_balance_sheet", visible(co.electriccoin.zcash.ui.R.string.sheet_insufficientBalance_title))
            .put("form_review_visible", visible(co.electriccoin.zcash.ui.design.R.string.send_review))
            .put("review_title_visible", hasUiText(
                context.getString(co.electriccoin.zcash.ui.R.string.send_confirmationTitle).uppercase()
            ))
            .put("own_uid_log_available", logAvailable).put("log_byte_cap_reached", capped)
            .put("proposal_error_logged", logs.contains("Error creating proposal"))
            .put("send_validation_failed_logged", logs.contains("Send failed with"))
            .put("invalid_enums", JSONArray(invalidEnums))
            .put("exception_classes", JSONArray(exceptionClasses))
            .put("regular_proposal_frame", logs.contains("ProposalDataSourceImpl") && logs.contains("createProposal"))
            .put("send_view_model_frame", logs.contains("SendViewModel"))
            .put("native_insufficient_balance", insufficient != null)
            .put("native_available_zatoshi", insufficient?.groupValues?.get(1)?.toLongOrNull() ?: -1L)
            .put("native_required_zatoshi", insufficient?.groupValues?.get(2)?.toLongOrNull() ?: -1L)
            .put("native_additional_change", logs.contains("The transaction requires an additional change output of"))
            .put("selected_is_zashi", selected.sdkAccount.accountUuid == zashi.sdkAccount.accountUuid)
            .put("selected_total_zatoshi", selected.totalShieldedBalance?.value ?: -1L)
            .put("selected_spendable_zatoshi", selected.spendableShieldedBalance?.value ?: -1L)
            .put("orchard_available_zatoshi", selected.orchardBalance?.available?.value ?: -1L)
            .put("ironwood_available_zatoshi", selected.ironwoodBalance?.available?.value ?: -1L)
            .put("sapling_available_zatoshi", selected.saplingBalance?.available?.value ?: -1L)
            .put("scanned_height", synchronizer.fullyScannedHeight.value?.value ?: -1L)
            .put("sync_status", synchronizer.status.first().toString())
            .put("database_input", databaseInputDiagnostic())
            .put("log_read_failure_class", readFailureClass ?: "none"))
    }

    private fun databaseInputDiagnostic(): JSONObject {
        val result = JSONObject()
        try {
            // Only this fresh isolated app's SDK database. Never export keys, addresses, memos or rows.
            val files = context.noBackupFilesDir.walkTopDown().maxDepth(4).take(1000)
                .filter { it.isFile && it.name.endsWith("data.sqlite3") }.take(2).toList()
            result.put("database_count", files.size)
            check(files.size == 1)
            android.database.sqlite.SQLiteDatabase.openDatabase(
                files.single().path, null,
                android.database.sqlite.SQLiteDatabase.OPEN_READONLY or
                    android.database.sqlite.SQLiteDatabase.NO_LOCALIZED_COLLATORS
            ).use { db ->
                val queries = linkedMapOf(
                    "accounts" to "SELECT COUNT(*) FROM accounts",
                    "ironwood_note_counts" to """
                        SELECT COUNT(*), COALESCE(SUM(rn.value),0), SUM(t.block IS NULL),
                        SUM(t.mined_height IS NULL), SUM(rn.nf IS NULL),
                        SUM(rn.recipient_key_scope IS NULL), SUM(rn.commitment_tree_position IS NULL),
                        SUM(rn.witness_stabilized=1), SUM(rn.lock_expiry_height IS NOT NULL),
                        MIN(rn.lock_expiry_height), MAX(rn.lock_expiry_height)
                        FROM ironwood_received_notes rn JOIN transactions t ON t.id_tx=rn.transaction_id
                    """.trimIndent(),
                    "checkpoint_counts_and_maxima" to """
                        SELECT (SELECT COUNT(*) FROM sapling_tree_checkpoints),
                        (SELECT MAX(checkpoint_id) FROM sapling_tree_checkpoints),
                        (SELECT COUNT(*) FROM orchard_tree_checkpoints),
                        (SELECT MAX(checkpoint_id) FROM orchard_tree_checkpoints),
                        (SELECT COUNT(*) FROM ironwood_tree_checkpoints),
                        (SELECT MAX(checkpoint_id) FROM ironwood_tree_checkpoints)
                    """.trimIndent(),
                    "ironwood_shard_counts" to """
                        SELECT COUNT(*), SUM(ss.max_priority IS NULL), SUM(ss.max_priority>10)
                        FROM ironwood_received_notes rn LEFT JOIN v_ironwood_shards_scan_state ss
                        ON rn.commitment_tree_position>=ss.start_position
                        AND rn.commitment_tree_position<ss.end_position_exclusive
                    """.trimIndent(),
                    "note_height_ranges" to """
                        SELECT MIN(t.block), MAX(t.block), MIN(t.mined_height), MAX(t.mined_height),
                        MIN(t.trust_status), MAX(t.trust_status)
                        FROM ironwood_received_notes rn JOIN transactions t ON t.id_tx=rn.transaction_id
                    """.trimIndent(),
                    "legacy_tip_and_anchor" to """
                        WITH h AS (SELECT MAX(block_range_end) AS target FROM scan_queue),
                        a AS (SELECT target,
                        (SELECT MAX(checkpoint_id) FROM sapling_tree_checkpoints
                         WHERE checkpoint_id<=target-3) AS s,
                        (SELECT MAX(checkpoint_id) FROM orchard_tree_checkpoints
                         WHERE checkpoint_id<=target-3) AS o FROM h),
                        c AS (SELECT target,s,o,CASE WHEN s IS NULL THEN o WHEN o IS NULL THEN s
                        ELSE MIN(s,o) END AS anchor FROM a)
                        SELECT target,s,o,anchor,EXISTS(SELECT 1
                        FROM v_ironwood_shard_unscanned_ranges r WHERE r.block_range_start<=c.anchor
                        AND c.anchor BETWEEN r.subtree_start_height AND IFNULL(r.subtree_end_height,c.anchor))
                        FROM c
                    """.trimIndent()
                )
                for ((label, sql) in queries) {
                    try {
                        db.rawQuery(sql, null).use { cursor ->
                            check(cursor.moveToFirst() && cursor.columnCount <= 12)
                            val values = JSONArray()
                            for (column in 0 until cursor.columnCount) {
                                values.put(if (cursor.isNull(column)) JSONObject.NULL else cursor.getLong(column))
                            }
                            result.put(label, values)
                        }
                    } catch (error: Exception) {
                        result.put(label + "_error_class", error.javaClass.simpleName)
                    }
                }
            }
        } catch (error: Exception) {
            result.put("error_class", error.javaClass.simpleName)
        }
        return result
    }

    private fun validateSendInput(destination: String, label: String): String {
        try {
            // Check the typed amount's rendered form and the Send validation contract.
            val formatted = stringRes(Zatoshi(1_000_000), TickerLocation.HIDDEN).getString(context)
            val amount = AmountState.newFromZec(
                value = formatted,
                fiatValue = "",
                isTransparentOrTextRecipient = false,
                exchangeRateState = dependency<ExchangeRateRepository>().state.value,
            )
            val rendered = amount.value.getString(context)
            val validation = ZecSendExt.new(NUMBER_FORMAT_LOCALE, destination, rendered, "core-testnet-acceptance")
            val errors = if (validation is ZecSendExt.ZecSendValidation.Invalid) {
                validation.validationErrors.map { it.name }
            } else emptyList()
            println("CORE_ACCOUNTING_DIAGNOSTIC " + JSONObject()
                .put("ui_control", label).put("ui_outcome", "input_validation")
                .put("amount_state_class", amount.javaClass.simpleName)
                .put("sdk_validation_class", validation.javaClass.simpleName)
                .put("invalid_enums", JSONArray(errors)))
            check(amount is AmountState.Valid && amount.zatoshi.value == 1_000_000L)
            check(validation is ZecSendExt.ZecSendValidation.Valid && validation.zecSend.amount.value == 1_000_000L)
            return rendered
        } catch (error: Exception) {
            println("CORE_ACCOUNTING_DIAGNOSTIC " + JSONObject()
                .put("ui_control", label).put("ui_outcome", "input_validation_exception")
                .put("exception_class", error.javaClass.simpleName))
            throw IllegalStateException("Core UI input validation failed")
        }
    }

    private suspend fun openUnfundedSendForm(destination: String) {
        val renderedAmount = validateSendInput(destination, "form_input")
        dependency<NavigationRouter>().forward(Send(destination, AddressType.UNIFIED))
        waitUi(destination, "form_recipient")
        // The editable field preserves fractional digits. Enter the exact representation
        // already validated by the app and SDK as 1,000,000 zatoshi.
        enterEditableText(renderedAmount, SendTag.SEND_AMOUNT_FIELD)
        waitUi(renderedAmount, "form_amount")
        val memo = "core-testnet-acceptance"
        scrollToText(context.getString(co.electriccoin.zcash.ui.design.R.string.send_message))
        enterEditableText(memo, SendTag.SEND_MEMO_FIELD)
        waitUi(memo, "form_memo")
    }

    private class UiProbe {
        var rootPresent = false
        var visibleMatch = false
        var enabledControl = false
        var clickableControl = false
        var disabledAncestor = false
        var buttonRole = false
    }

    @Suppress("DEPRECATION")
    private fun findUi(
        text: String,
        exact: Boolean,
        clickable: Boolean,
        probe: UiProbe,
        maxControlDp: Int = 96,
    ): AccessibilityNodeInfo? {
        val root = instrumentation.uiAutomation.rootInActiveWindow ?: return null
        probe.rootPresent = true
        val pending = java.util.ArrayDeque<AccessibilityNodeInfo>()
        pending.add(root)
        var count = 0
        try {
            while (pending.isNotEmpty() && count++ < 500) {
                val node = pending.removeFirst()
                try {
                    val value = node.text?.toString().orEmpty()
                    val matches = if (exact) value == text else value.contains(text)
                    if (matches && node.isVisibleToUser) {
                        probe.visibleMatch = true
                        if (!clickable) return AccessibilityNodeInfo.obtain(node)
                        var control: AccessibilityNodeInfo? = AccessibilityNodeInfo.obtain(node)
                        try {
                            var depth = 0
                            while (control != null && depth++ < 4) {
                                val current = control
                                probe.enabledControl = probe.enabledControl || current.isEnabled
                                probe.clickableControl = probe.clickableControl || current.isClickable
                                val button = current.className?.toString() == "android.widget.Button"
                                probe.buttonRole = probe.buttonRole || button
                                if (!current.isEnabled) {
                                    probe.disabledAncestor = true
                                    break
                                }
                                if (current.isClickable) {
                                    // Compose does not expose a Button class in this guest. Select the nearest
                                    // bounded ACTION_CLICK control; never climb into the screen background.
                                    val bounds = android.graphics.Rect()
                                    val labelBounds = android.graphics.Rect()
                                    current.getBoundsInScreen(bounds)
                                    node.getBoundsInScreen(labelBounds)
                                    val density = context.resources.displayMetrics.density
                                    val boundedControl = bounds.height() >= 24 * density &&
                                        bounds.height() <= maxControlDp * density && bounds.contains(labelBounds)
                                    val clickAction = current.actionList.any {
                                        it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK.id
                                    }
                                    if (current.isVisibleToUser && boundedControl && clickAction) {
                                        println("CORE_ACCOUNTING_DIAGNOSTIC " + JSONObject()
                                            .put("ui_control", "resolved_click")
                                            .put("ui_outcome", "bounded_enabled_action")
                                            .put("control_class", current.className?.toString())
                                            .put("height_dp", bounds.height() / density)
                                            .put("button_role", button))
                                        return AccessibilityNodeInfo.obtain(current)
                                    }
                                    break
                                }
                                control = current.parent
                                current.recycle()
                            }
                        } finally {
                            control?.recycle()
                        }
                    }
                    for (index in 0 until node.childCount) node.getChild(index)?.let { pending.add(it) }
                } finally {
                    node.recycle()
                }
            }
        } finally {
            while (pending.isNotEmpty()) pending.removeFirst().recycle()
        }
        return null
    }

    @Suppress("DEPRECATION")
    private fun hasUiText(text: String): Boolean {
        val node = findUi(text, true, false, UiProbe()) ?: return false
        node.recycle()
        return true
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun awaitReviewSync() {
        val provider = dependency<SynchronizerProvider>()
        data class Snapshot(
            val sync: Synchronizer,
            val status: Synchronizer.Status,
            val tip: BlockHeight?,
            val scanned: BlockHeight?
        )
        var last: Snapshot? = null
        val started = System.nanoTime()
        try {
            val ready = withTimeout(120_000) {
                provider.synchronizer.filterNotNull().flatMapLatest { current ->
                    combine(current.status, current.networkHeight, current.fullyScannedHeight) { status, tip, scanned ->
                        Snapshot(current, status, tip, scanned)
                    }
                }.first { snapshot ->
                    last = snapshot
                    snapshot.status == Synchronizer.Status.SYNCED && snapshot.tip != null &&
                        snapshot.scanned != null && snapshot.scanned.value >= snapshot.tip.value &&
                        provider.synchronizer.value === snapshot.sync
                }
            }
            check(provider.synchronizer.value === ready.sync)
            reviewReadyChecks++
            reviewReadyWaitMillis += (System.nanoTime() - started) / 1_000_000
            println("CORE_ACCOUNTING_DIAGNOSTIC " + JSONObject()
                .put("ui_control", "review_sync_precondition").put("ui_outcome", "current_instance_synced")
                .put("network_height", ready.tip?.value).put("scanned_height", ready.scanned?.value))
        } catch (error: Exception) {
            println("CORE_ACCOUNTING_DIAGNOSTIC " + JSONObject()
                .put("ui_control", "review_sync_precondition").put("ui_outcome", "not_ready")
                .put("status", last?.status?.toString()).put("network_height", last?.tip?.value)
                .put("scanned_height", last?.scanned?.value).put("exception_class", error.javaClass.simpleName))
            throw error
        }
    }

    @Suppress("DEPRECATION")
    private fun beginClipboardCheck(state: JSONObject) {
        instrumentation.runOnMainSync {
            dependency<co.electriccoin.zcash.ui.common.usecase.CopyRecoveryToClipboardUseCase>()("isolated clipboard fixture")
            val clipboard = checkNotNull(context.getSystemService(android.content.ClipboardManager::class.java))
            val description = checkNotNull(clipboard.primaryClipDescription)
            val metadata = checkNotNull(description.extras)
            check(metadata.getBoolean("android.content.extra.IS_SENSITIVE"))
            check(!metadata.getString("co.electriccoin.zcash.recovery.clipboard.OWNER").isNullOrEmpty())
            check(clipboard.primaryClip?.getItemAt(0)?.text?.toString() == "isolated clipboard fixture")
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("", "newer isolated fixture"))
        }
        save(state.put("clipboardMetadataVerified",true).put("clipboardLeaseStartMs",android.os.SystemClock.elapsedRealtime()))
    }

    private fun finishClipboardCheck() {
        instrumentation.runOnMainSync {
            val clipboard = checkNotNull(context.getSystemService(android.content.ClipboardManager::class.java))
            check(clipboard.primaryClip?.getItemAt(0)?.text?.toString() == "newer isolated fixture")
            clipboard.clearPrimaryClip()
        }
        val state = fixture()
        save(state.put("newerClipboardPreserved",true)
            .put("clipboardLeaseAgeMs",android.os.SystemClock.elapsedRealtime()-state.getLong("clipboardLeaseStartMs")))
    }

    private suspend fun enterEditableText(text: String, tag: String? = null) {
        withTimeout(15_000) {
            while (true) {
                val pending = java.util.ArrayDeque<AccessibilityNodeInfo>()
                instrumentation.uiAutomation.rootInActiveWindow?.let { pending.add(it) }
                var entered = false
                var count = 0
                try {
                    while (pending.isNotEmpty() && count++ < 500 && !entered) {
                        val node = pending.removeFirst()
                        try {
                            if (node.isEnabled && node.isEditable && (tag == null || node.viewIdResourceName == tag)) {
                                if (!node.isVisibleToUser) {
                                    node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id)
                                }
                                val arguments = android.os.Bundle().apply {
                                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                                }
                                entered = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
                            }
                            if (!entered) {
                                for (index in 0 until node.childCount) node.getChild(index)?.let { pending.add(it) }
                            }
                        } finally {
                            releaseUiNode(node)
                        }
                    }
                } finally {
                    while (pending.isNotEmpty()) releaseUiNode(pending.removeFirst())
                }
                if (entered) return@withTimeout
                delay(200)
            }
        }
    }

    private suspend fun scrollToText(text: String) {
        repeat(4) {
            if (hasUiText(text)) return
            val root = instrumentation.uiAutomation.rootInActiveWindow ?: return@repeat
            val pending = java.util.ArrayDeque<AccessibilityNodeInfo>()
            pending.add(root)
            var count = 0
            var scrolled = false
            try {
                while (pending.isNotEmpty() && count++ < 500 && !scrolled) {
                    val node = pending.removeFirst()
                    try {
                        if (node.isVisibleToUser && node.isScrollable) {
                            scrolled = node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                        }
                        if (!scrolled) {
                            for (index in 0 until node.childCount) node.getChild(index)?.let { pending.add(it) }
                        }
                    } finally {
                        releaseUiNode(node)
                    }
                }
            } finally {
                while (pending.isNotEmpty()) releaseUiNode(pending.removeFirst())
            }
            delay(300)
        }
        waitUi(text, "scroll_target")
    }

    // Pooling ended in API 33; retain cleanup only for older Android runtimes.
    @Suppress("DEPRECATION")
    private fun releaseUiNode(node: AccessibilityNodeInfo) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) node.recycle()
    }

    private fun uiDiagnostic(label: String, outcome: String, probe: UiProbe) {
        println("CORE_ACCOUNTING_DIAGNOSTIC " + JSONObject()
            .put("ui_control", label).put("ui_outcome", outcome)
            .put("root_present", probe.rootPresent).put("visible_match", probe.visibleMatch)
            .put("enabled_control", probe.enabledControl).put("clickable_control", probe.clickableControl)
            .put("disabled_ancestor", probe.disabledAncestor).put("button_role", probe.buttonRole)
            .put("confirmation_visible", hasUiText(
                context.getString(co.electriccoin.zcash.ui.R.string.send_confirmationTitle).uppercase()
            ))
            .put("insufficient_funds_visible", hasUiText(
                context.getString(co.electriccoin.zcash.ui.R.string.sheet_insufficientBalance_title)
            )))
    }

    private suspend fun awaitUi(
        text: String,
        label: String,
        exact: Boolean = true,
        clickable: Boolean = false,
        maxControlDp: Int = 96,
    ): AccessibilityNodeInfo {
        val probe = UiProbe()
        val node = withTimeoutOrNull(60_000) {
            var found = findUi(text, exact, clickable, probe, maxControlDp)
            while (found == null) {
                delay(200)
                found = findUi(text, exact, clickable, probe, maxControlDp)
            }
            found
        }
        if (node == null) {
            uiDiagnostic(label, "readiness_timeout", probe)
            error("Core UI control readiness timed out")
        }
        return node
    }

    @Suppress("DEPRECATION")
    private suspend fun waitUi(text: String, label: String, exact: Boolean = true) {
        awaitUi(text, label, exact).recycle()
    }

    @Suppress("DEPRECATION")
    private suspend fun clickUi(text: String, label: String, exact: Boolean = true, maxControlDp: Int = 96) {
        val node = awaitUi(text, label, exact, clickable = true, maxControlDp = maxControlDp)
        try {
            // Use the exposed accessibility action for this read-only review control.
            if (label == "form_review") {
                check(node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) { "Core Review action rejected" }
                return
            }
            // Readiness may be polled; an action with an ambiguous result is never retried.
            check(label != "review_approve" || approvalActions == 0) { "Core approval may be attempted only once" }
            if (label == "review_approve") approvalActions++
            val bounds = android.graphics.Rect()
            node.getBoundsInScreen(bounds)
            check(!bounds.isEmpty && bounds.centerX() > 0 && bounds.centerY() > 0)
            val downTime = android.os.SystemClock.uptimeMillis()
            fun inject(action: Int): Boolean {
                val event = android.view.MotionEvent.obtain(
                    downTime, android.os.SystemClock.uptimeMillis(), action,
                    bounds.exactCenterX(), bounds.exactCenterY(), 0
                )
                event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                return try {
                    instrumentation.uiAutomation.injectInputEvent(event, true)
                } finally {
                    event.recycle()
                }
            }
            val down = inject(android.view.MotionEvent.ACTION_DOWN)
            android.os.SystemClock.sleep(60)
            val up = inject(android.view.MotionEvent.ACTION_UP)
            val acted = down && up
            if (!acted) {
                uiDiagnostic(label, "single_touch_rejected", UiProbe().apply {
                    rootPresent = true
                    visibleMatch = node.isVisibleToUser
                    enabledControl = node.isEnabled
                    clickableControl = node.isClickable
                })
            }
            check(acted) { "Core UI single action rejected" }
        } finally {
            node.recycle()
        }
    }

    private suspend fun prepareSettingsReset(keepMetadata: Boolean) {
        check(Build.HARDWARE in setOf("ranchu", "goldfish"))
        val walletProvider = dependency<PersistableWalletProvider>()
        check(walletProvider.getPersistableWallet() == null) { "Reset probe requires a fresh app install" }
        check(!checkNotNull(context.getSystemService(KeyguardManager::class.java)).isDeviceSecure)
        val repository = dependency<WalletRepository>()
        repository.markIronwoodAnnouncementShown()
        repository.createNewWallet()

        val wallet = withTimeout(120_000) { walletProvider.persistableWallet.filterNotNull().first() }
        val address = getOwnedTestnetAddress("settings_reset")
        val account = withTimeout(120_000) { dependency<AccountDataSource>().getZashiAccount() }
        val walletDb = File(dependency<SynchronizerProvider>().getVotingWalletDbPath())
        check(walletDb.isFile)
        dependency<AddressBookRepository>().saveContact(resetContactLabel, address, null)
        check(dependency<MetadataRepository>().setAccountColor(account, Color.Red))
        val contactKey = checkNotNull(dependency<AddressBookKeyStorageProvider>().getAddressBookKey())
        val contacts = checkNotNull(dependency<AddressBookStorageProvider>().getStorageFile(contactKey))
        val metadataKey = checkNotNull(dependency<MetadataKeyStorageProvider>().get(account.sdkAccount.accountUuid))
        val metadataFiles = dependency<MetadataStorageProvider>().getStorageFiles(metadataKey)
        check(contacts.isFile && metadataFiles.isNotEmpty())

        val originals = JSONObject()
        (metadataFiles + contacts).forEach { file ->
            originals.put(file.absolutePath, fingerprint(file))
        }
        // The seed belongs to this blank guest and stays in the app-private fixture across Reset.
        save(JSONObject()
            .put("resetSeed", wallet.seedPhrase.joinToString())
            .put("resetBirthday", checkNotNull(wallet.birthday).value)
            .put("resetAddress", address)
            .put("resetSdkFile", walletDb.absolutePath)
            .put("resetEncryptedFiles", originals)
            .put("resetKeepMetadata", keepMetadata)
            .put("resetProcess", android.os.Process.myPid()))
        waitUi("Receive", "reset_home_ready")
        resetProbePhase("synthetic_wallet_staged")
    }

    private suspend fun verifySettingsResetAndRestore(useTor: Boolean) {
        check(Build.HARDWARE in setOf("ranchu", "goldfish"))
        val original = fixture()
        check(original.getInt("resetProcess") != android.os.Process.myPid()) {
            "Restore verification requires a cold process after Settings Reset"
        }
        val keepMetadata = original.getBoolean("resetKeepMetadata")
        val walletProvider = dependency<PersistableWalletProvider>()
        val progress = dependency<co.electriccoin.zcash.ui.screen.deletewallet.ResetProgressStore>()
        check(!progress.isPending.value && !progress.isSdkInputSuppressed.value)
        check(walletProvider.getPersistableWallet() == null)
        check(!File(original.getString("resetSdkFile")).exists()) {
            "Settings Reset left the SDK wallet database on disk"
        }
        val encrypted = original.getJSONObject("resetEncryptedFiles")
        val files = encrypted.keys().asSequence().toList()
        check(files.isNotEmpty())
        for (path in files) {
            val file = File(path)
            if (keepMetadata) {
                check(file.isFile && fingerprint(file) == encrypted.getString(path)) {
                    "Settings Reset changed a retained encrypted file"
                }
            } else {
                check(!file.exists()) { "Settings Reset left an encrypted file selected for removal" }
            }
        }
        val transport = dependency<IsTorEnabledStorageProvider>()
        check(transport.observe().first() == null)
        resetProbePhase(if (keepMetadata) "retained_encrypted_files" else "removed_encrypted_files")

        transport.store(useTor)
        val seed = SeedPhrase.new(original.getString("resetSeed"))
        val birthday = BlockHeight.new(original.getLong("resetBirthday"))
        val address = original.getString("resetAddress")
        dependency<RestoreWalletUseCase>()(seed, useTor, birthday)
        val restored = withTimeout(120_000) { walletProvider.persistableWallet.filterNotNull().first() }
        check(restored.seedPhrase == seed && restored.birthday == birthday)
        check(getOwnedTestnetAddress("settings_reset_restore") == address)
        resetProbePhase("same_identity_restored_after_restart")
        if (keepMetadata) {
            requireRestoredSettingsData(address)
            resetProbePhase("retained_data_decrypted")
        }
        check(fixtureFile.delete())
    }

    private suspend fun requireRestoredSettingsData(address: String) {
        val account = withTimeout(120_000) { dependency<AccountDataSource>().getZashiAccount() }
        withTimeout(30_000) {
            dependency<AddressBookRepository>().observeContactByAddress(address)
                .first { it?.name == resetContactLabel }
            dependency<MetadataRepository>().observeColor(account.sdkAccount.accountUuid).first { it == Color.Red }
        }
        val contactKey = checkNotNull(dependency<AddressBookKeyStorageProvider>().getAddressBookKey())
        val contactFile = checkNotNull(dependency<AddressBookStorageProvider>().getStorageFile(contactKey))
        val contacts = dependency<AddressBookProvider>().readAddressBookFromFile(contactFile, contactKey)
        check(contacts.contacts.any { it.name == resetContactLabel && it.address == address })
        val metadataKey = checkNotNull(dependency<MetadataKeyStorageProvider>().get(account.sdkAccount.accountUuid))
        val metadataFiles = dependency<MetadataStorageProvider>().getStorageFiles(metadataKey)
        check(metadataFiles.any { file ->
            dependency<MetadataProvider>().readMetadataFromFile(file, metadataKey)
                .accountMetadata.appearance?.color == Color.Red
        })
    }

    private fun fingerprint(file: File): String =
        MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }

    private fun resetProbePhase(phase: String) {
        android.util.Log.i("ProjectReviewReset", JSONObject().put("phase", phase).toString())
    }


    private suspend fun saveOppositeTorMode(originalTor: Boolean) {
        val walletProvider = dependency<PersistableWalletProvider>()
        val preference = dependency<IsTorEnabledStorageProvider>()
        val synchronizer = dependency<SynchronizerProvider>()
        val state = fixture()
        check(preference.observe().first() == originalTor) { "Unexpected original stored Tor choice" }
        if (walletProvider.getPersistableWallet() == null) {
            check(!originalTor && !state.has("torModeWalletId")) { "Test wallet disappeared during the mode change" }
            val repository = dependency<WalletRepository>()
            repository.markIronwoodAnnouncementShown()
            repository.createNewWallet()
        }
        val walletId = withTimeout(45_000) {
            walletProvider.persistableWallet.filterNotNull().first()
            dependency<WalletRepository>().secretState.first {
                it == co.electriccoin.zcash.ui.common.viewmodel.SecretState.READY
            }
            torModeWalletId(synchronizer.getSynchronizer())
        }
        if (originalTor) {
            check(state.getString("torModeWalletId") == walletId) { "Wallet changed before the reverse transition" }
        } else {
            check(!state.has("torModeWalletId")) { "An initial Tor transition wallet was already recorded" }
        }
        check(dependency<HttpClientProvider>().supportsKtorTimeouts() == !originalTor)
        waitUi("Receive", "tor_mode_wallet_ready")
        dependency<NavigationRouter>().forward(TorSettingsArgs)
        waitUi(context.getString(co.electriccoin.zcash.ui.R.string.torSetup_title), "tor_mode_settings_ready")
        val choice = if (originalTor) co.electriccoin.zcash.ui.R.string.currencyConversion_learnMoreOptionDisable
        else co.electriccoin.zcash.ui.R.string.torSetup_ccSheet_enable
        clickUi(context.getString(choice), "tor_mode_opposite_choice")
        clickUi(context.getString(co.electriccoin.zcash.ui.R.string.currencyConversion_saveBtn), "tor_mode_save")
        waitUi("Open Android Settings", "tor_mode_restart_notice")
        check(preference.observe().first() == !originalTor) { "Tor choice was not durably stored" }
        withTimeout(30_000) { synchronizer.synchronizer.first { it == null } }
        check(runCatching { dependency<HttpClientProvider>().supportsKtorTimeouts() }.isFailure) {
            "A new request was admitted before restarting the wallet"
        }
        if (!originalTor) save(state.put("torModeWalletId", walletId))
    }

    private suspend fun verifyTorModeAfterRestart(usesTor: Boolean) {
        val preference = dependency<IsTorEnabledStorageProvider>()
        check(preference.observe().first() == usesTor) { "Reopened wallet did not retain the original choice" }
        check(dependency<PersistableWalletProvider>().getPersistableWallet() != null) {
            "Wallet was absent after the app process restart"
        }
        val synchronizer = withTimeout(45_000) { dependency<SynchronizerProvider>().getSynchronizer() }
        val walletId = withTimeout(30_000) { torModeWalletId(synchronizer) }
        check(walletId == fixture().getString("torModeWalletId")) { "Tor change replaced the test wallet" }
        check(dependency<HttpClientProvider>().supportsKtorTimeouts() == !usesTor)
        check(!hasUiText("Open Android Settings")) { "Tor restart notice is still visible after restarting" }
        requireEndpointReady(synchronizer, "after_tor_mode_restart")
        if (arguments.getString("torModeRouteProbe") == "true") verifySdkModeUnderInterruption(synchronizer, usesTor)
    }

    private suspend fun verifySdkModeUnderInterruption(sync: Synchronizer, usesTor: Boolean) =
        kotlinx.coroutines.coroutineScope {
            val endpoint = dependency<PersistableWalletProvider>().requirePersistableWallet().endpoint
            check(endpoint.host == "testnet.zec.rocks" && endpoint.port == 443 && endpoint.isSecure)
            val addresses = withContext(kotlinx.coroutines.Dispatchers.IO) {
                java.net.InetAddress.getAllByName(endpoint.host).map { it.hostAddress }
            }
            check(addresses.isNotEmpty())
            File(context.filesDir, "core-mode-ready.json").writeText(JSONObject()
                .put("public_testnet_endpoint", true).put("addresses", JSONArray(addresses)).toString())
            awaitModeMarker("core-mode-interrupted")
            check(dependency<SynchronizerProvider>().synchronizer.value === sync)
            val reached = java.util.concurrent.atomic.AtomicBoolean(false)
            val requestEntered = CompletableDeferred<Unit>()
            val metadata = launch(kotlinx.coroutines.Dispatchers.IO) {
                try {
                    requestEntered.complete(Unit)
                    reached.set(sync.validateServerEndpoint(context, endpoint) == ServerValidation.Valid)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // The SDK can reject the interrupted route before the observation window ends.
                }
            }
            try {
                withTimeout(5_000) { requestEntered.await() }
                if (usesTor) delay(8_000)
                checkPublicEndpointTls(endpoint, java.net.InetSocketAddress(endpoint.host, endpoint.port))
                if (!usesTor) withTimeout(8_000) { metadata.join() }
                check(reached.get() == !usesTor) { "SDK metadata did not distinguish the applied route" }
                File(context.filesDir, "core-mode-checked.json").writeText(JSONObject()
                    .put("sdk_request_entered", true)
                    .put("direct_tls", true).put("sdk_endpoint_ready", reached.get()).toString())
                awaitModeMarker("core-mode-restored")
                requireEndpointReady(sync, "after_tor_mode_interruption")
                check(dependency<SynchronizerProvider>().synchronizer.value === sync)
                check(dependency<PersistableWalletProvider>().requirePersistableWallet().endpoint == endpoint)
            } finally {
                metadata.cancel()
            }
        }

    private suspend fun awaitModeMarker(name: String) {
        val marker = File(context.filesDir, name)
        withTimeout(40_000) { while (!marker.exists()) delay(100) }
    }

    private suspend fun torModeWalletId(synchronizer: Synchronizer): String {
        val account = dependency<AccountDataSource>().getZashiAccount()
        val address = synchronizer.getUnifiedAddress(account.sdkAccount)
        check(address.startsWith("utest1"))
        return MessageDigest.getInstance("SHA-256").digest(address.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    @Suppress("DEPRECATION")
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun createWallet(role: String) {
        check(dependency<PersistableWalletProvider>().getPersistableWallet() == null)
        dependency<WalletRepository>().createNewWallet()
        val wallet = dependency<PersistableWalletProvider>().persistableWallet.filterNotNull().first()
        check(wallet.network == ZcashNetwork.Testnet)
        val address = getOwnedTestnetAddress(role)
        check(address.startsWith("utest1"))
        val state = fixture().put(role + "Seed", wallet.seedPhrase.joinToString())
            .put(role + "Birthday", checkNotNull(wallet.birthday).value)
            .put(role + "Address", address)
        save(state)
        // Prove the real app is syncing before requesting scarce faucet coins.
        if (role == "sender") {
            val provider = dependency<SynchronizerProvider>()
            val engines = dependency<WalletCoordinator>().synchronizer
            data class Snapshot(val sync: Synchronizer, val status: Synchronizer.Status, val tip: BlockHeight?, val scanned: BlockHeight?)
            var last: Snapshot? = null
            var observed: Synchronizer? = null
            var initial: Long? = null
            try {
                val ready = withTimeout(120_000) {
                    val snapshot = engines.flatMapLatest { current ->
                        if (current == null) {
                            kotlinx.coroutines.flow.flowOf(null)
                        } else {
                            combine(
                                current.status, current.networkHeight, current.fullyScannedHeight,
                            ) { status, tip, scanned -> Snapshot(current, status, tip, scanned) }
                        }
                    }.first { snapshot ->
                        last = snapshot
                        if (observed !== snapshot?.sync) {
                            observed = snapshot?.sync
                            initial = snapshot?.scanned?.value
                        }
                        if (snapshot == null || engines.value !== snapshot.sync) {
                            return@first false
                        }
                        if (initial == null) {
                            initial = snapshot.scanned?.value
                        }
                        val height = snapshot.scanned?.value
                        val tip = snapshot.tip?.value
                        height != null && tip != null && height <= tip &&
                            ((snapshot.status == Synchronizer.Status.SYNCED && height >= tip) || height > (initial ?: height))
                    }
                    checkNotNull(snapshot)
                }
                check(engines.value === ready.sync) { "Sender engine changed before endpoint readiness" }
                save(fixture().put("preflightScannedHeight",checkNotNull(ready.scanned).value)
                    .put("preflightNetworkHeight",checkNotNull(ready.tip).value)
                    .put("preflightMode",if (ready.status == Synchronizer.Status.SYNCED) "caught-up" else "advancing-scan"))
                requireEndpointReady(ready.sync, "before_funding")
                check(engines.value === ready.sync) { "Sender engine changed after endpoint readiness" }
                // Fail parser/form mismatches before the host requests scarce faucet coins.
                openUnfundedSendForm(fixture().getString("recipientAddress"))
                // A zero-balance wallet must not resolve Review to a clickable background ancestor.
                val reviewText = context.getString(co.electriccoin.zcash.ui.design.R.string.send_review)
                scrollToText(reviewText)
                waitUi(reviewText, "unfunded_review")
                val probe = UiProbe()
                val clickableReview = findUi(reviewText, true, true, probe)
                clickableReview?.recycle()
                check(probe.visibleMatch && probe.disabledAncestor && clickableReview == null) {
                    "Unfunded Send requires a visible, disabled Review control"
                }
                check(engines.value === ready.sync) { "Sender engine changed during the Send form probe" }
                check(instrumentation.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
            } catch (error: Exception) {
                val currentError = provider.error.value
                println("CORE_SYNC_DIAGNOSTIC " + JSONObject()
                    .put("phase", "sender_readiness")
                    .put("status",last?.status?.toString() ?: "not-emitted")
                    .put("scanned_height",last?.scanned?.value ?: -1L)
                    .put("network_height",last?.tip?.value ?: -1L)
                    .put("error_type",currentError?.javaClass?.simpleName ?: "none")
                    .put("cause_class",currentError?.cause?.javaClass?.simpleName ?: "none")
                    .put("foreground",withTimeoutOrNull(1_000) { dependency<ApplicationStateProvider>().isInForeground.first() } ?: false)
                    .put("exception_class", error.javaClass.simpleName))
                throw error
            }
        }
    }

    private suspend fun getOwnedTestnetAddress(role: String): String = withTimeoutOrNull(45_000) {
        val engines = dependency<WalletCoordinator>().synchronizer
        val accounts = dependency<AccountDataSource>()
        repeat(3) {
            val synchronizer = engines.filterNotNull().first()
            try {
                val accountId = accounts.getZashiAccount().sdkAccount.accountUuid
                if (engines.value !== synchronizer) return@repeat
                val ownedAccount = checkNotNull(synchronizer.getAccounts().singleOrNull { it.accountUuid == accountId })
                if (engines.value !== synchronizer) return@repeat
                val address = synchronizer.getUnifiedAddress(ownedAccount)
                if (engines.value === synchronizer) return@withTimeoutOrNull address
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                val sameEngine = engines.value === synchronizer
                println("CORE_SYNC_DIAGNOSTIC " + JSONObject()
                    .put("phase", role + "_address")
                    .put("exception_class", error.javaClass.simpleName)
                    .put("same_engine", sameEngine))
                check(!sameEngine) { "Current testnet wallet engine could not resolve its address" }
            }
        }
        error("Testnet wallet engine changed during address setup")
    } ?: error("Timed out waiting for the current testnet wallet address")

    private suspend fun checkWallet(role: String) {
        val wallet = dependency<PersistableWalletProvider>().requirePersistableWallet()
        check(wallet.network == ZcashNetwork.Testnet)
        check(wallet.seedPhrase.joinToString() == fixture().getString(role + "Seed"))
        dependency<SynchronizerProvider>().getSynchronizer()
    }

    private suspend fun checkPublicEndpointTls(
        endpoint: LightWalletEndpoint,
        address: java.net.InetSocketAddress,
    ) {
        withContext(kotlinx.coroutines.Dispatchers.IO) {
            java.net.Socket().use { plain ->
                // Socket read timeouts alone are per-read, not a whole handshake deadline.
                // Closing the owned socket also bounds a peer that trickles handshake data.
                val deadline = launch(kotlinx.coroutines.Dispatchers.Default) {
                    delay(12_000)
                    plain.close()
                }
                try {
                    plain.connect(address, 6_000)
                    plain.soTimeout = 6_000
                    val factory = javax.net.ssl.SSLSocketFactory.getDefault() as javax.net.ssl.SSLSocketFactory
                    (factory.createSocket(plain, endpoint.host, endpoint.port, true) as javax.net.ssl.SSLSocket).use {
                        it.soTimeout = 6_000
                        val parameters = it.sslParameters
                        parameters.endpointIdentificationAlgorithm = "HTTPS"
                        it.sslParameters = parameters
                        it.startHandshake()
                    }
                } finally {
                    deadline.cancel()
                    deadline.join()
                }
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun checkEmptyWalletSync(label: String) {
        val provider = dependency<SynchronizerProvider>()
        val transport = dependency<WalletTransportAccess>()
        val engines = dependency<WalletCoordinator>().synchronizer
        fun current(sync: Synchronizer) =
            engines.value === sync && provider.synchronizer.value === sync &&
                provider.isCurrentEngine(sync) && !transport.isRetired(sync)

        var observed: Synchronizer? = null
        var initial: BlockHeight? = null
        var last: Synchronizer.Status? = null
        var replaced = false
        try {
            // Account provisioning may close its setup engine. A null emission also cancels the
            // old wait. A replacement must independently pass every check within the same budget.
            withTimeout(170_000) {
                engines.mapLatest { sync ->
                    if (sync == null) return@mapLatest null
                    if (observed != null && observed !== sync) replaced = true
                    observed = sync
                    initial = sync.fullyScannedHeight.value
                    last = null
                    provider.synchronizer.first { it === sync }
                    if (!current(sync)) return@mapLatest null
                    requireEndpointReady(sync, label)
                    withTimeout(120_000) {
                        sync.status.first {
                            last = it
                            it == Synchronizer.Status.SYNCED
                        }
                    }
                    if (!current(sync)) return@mapLatest null
                    checkWallet("recipient")
                    check(getOwnedTestnetAddress("recipient") == fixture().getString("recipientAddress"))
                    checkEmptyRecipientBalance(sync)
                    sync
                }.first { it != null && current(it) }
            }
        } catch (error: Exception) {
            val scanned = observed?.fullyScannedHeight?.value
            val tip = observed?.networkHeight?.value
            val failure = provider.error.value
            println("CORE_SYNC_DIAGNOSTIC " + JSONObject()
                .put("phase", "empty_wallet_sync").put("readiness", label)
                .put("exception_class", error.javaClass.simpleName)
                .put("status", last?.toString() ?: "none")
                .put("error_type", failure?.javaClass?.simpleName ?: "none")
                .put("cause_class", failure?.cause?.javaClass?.simpleName ?: "none")
                .put("wallet_behind_tip", scanned != null && tip != null && scanned < tip)
                .put("scan_stalled", scanned != null && scanned == initial && tip != null && scanned < tip)
                .put("sync_restarted", replaced))
            throw error
        }
    }

    private suspend fun checkEmptyRecipientBalance(sync: Synchronizer) {
        val accounts = dependency<AccountDataSource>()
        val id = accounts.getZashiAccount().sdkAccount.accountUuid
        check(sync.getAccounts().any { it.accountUuid == id })
        // SYNCED can precede the account snapshot. Require both the SDK and app amounts for
        // the same account. An actual nonzero amount fails immediately instead of being retried.
        combine(sync.walletBalances, accounts.zashiAccount) { balances, account ->
            val raw = balances?.get(id)
            val displayed = account?.takeIf { it.sdkAccount.accountUuid == id }?.totalShieldedBalance
            if (raw != null) {
                check(raw.sapling.total.value == 0L && raw.orchard.total.value == 0L && raw.ironwood.total.value == 0L)
            }
            if (displayed != null) check(displayed.value == 0L)
            raw != null && displayed != null
        }.first { it }
    }

    private suspend fun requireEndpointReady(sync: Synchronizer, label: String) {
        val endpoint = dependency<PersistableWalletProvider>().requirePersistableWallet().endpoint
        // Read-only metadata readiness only; never retry a send, approval or broadcast.
        repeat(3) { attempt ->
            val result = withTimeoutOrNull(15_000) { sync.validateServerEndpoint(context, endpoint) }
            if (result == ServerValidation.Valid) return
            println("CORE_SYNC_DIAGNOSTIC " + JSONObject()
                .put("readiness", label).put("attempt", attempt + 1)
                .put("result_class", result?.javaClass?.simpleName ?: "timeout")
                .put("cause_class", (result as? ServerValidation.InValid)?.reason?.javaClass?.simpleName ?: "none"))
            if (attempt < 2) delay(2_000)
        }
        error("Core wallet metadata readiness was not established")
    }

    private suspend fun balance(): Long = dependency<AccountDataSource>().getZashiAccount().totalShieldedBalance?.value ?: -1L

    private suspend fun awaitFundingTransaction(txId: String, allowSyncRestart: Boolean): ReceiveTransaction {
        val transactions = dependency<TransactionRepository>()
        val provider = dependency<SynchronizerProvider>()
        val original = provider.getSynchronizer()
        val initialScan = original.fullyScannedHeight.value?.value
        suspend fun observeMined(): ReceiveTransaction = transactions.observeTransaction(txId)
            .filterNotNull().first { it is ReceiveTransaction && it.overview.minedHeight != null } as ReceiveTransaction

        withTimeoutOrNull(if (allowSyncRestart) 360_000 else 850_000) { observeMined() }?.let { return it }
        val sync = withTimeoutOrNull(3_000) { provider.getSynchronizer() }
        val scanned = sync?.fullyScannedHeight?.value?.value
        val tip = sync?.networkHeight?.value?.value
        val stalled = sync === original && scanned != null && scanned == initialScan && tip != null && tip > scanned
        val restart = allowSyncRestart && stalled
        println("CORE_SYNC_DIAGNOSTIC " + JSONObject().put("phase", "funding_observation_wait")
            .put("wallet_behind_tip", scanned != null && tip != null && scanned < tip)
            .put("scan_stalled", stalled).put("sync_restarted", restart))
        if (!allowSyncRestart) error("The original testnet funding transaction was not observed")
        if (restart) provider.resetSynchronizer()
        // Observe the same txid in the same wallet after a read-only reset or a slow confirmation.
        return withTimeout(480_000) { observeMined() }
    }

    private suspend fun awaitBalance(minimum: Long) = withTimeout(600_000) {
        while (balance() < minimum) delay(2_000)
    }

    private suspend fun checkSent() {
        val state = fixture()
        val transaction = withTimeout(600_000) {
            dependency<TransactionRepository>().observeTransaction(state.getString("txId"))
                .filterNotNull().first { it is SendTransaction.Success }
        }
        val fee = checkNotNull(transaction.fee).value
        // SDK netValue is abs(accountBalanceDelta), including the fee. The
        // freshly restored recipient independently verifies the payment itself.
        val recipientMatches = transaction.recipient == state.getString("recipientAddress")
        println("CORE_ACCOUNTING_DIAGNOSTIC " + JSONObject()
            .put("sender_debit_zatoshi",transaction.amount.value).put("fee_zatoshi",fee)
            .put("recipient_matches",recipientMatches)
            .put("mined_height",transaction.overview.minedHeight?.value))
        check(transaction.amount.value == 1_000_000L + fee)
        check(recipientMatches)
        check(fee > 0)
        withTimeout(120_000) {
            while (balance() != state.getLong("balanceBeforeSend") - 1_000_000L - fee) delay(2_000)
        }
        save(state.put("feeZatoshi", fee).put("senderConfirmedBalance", balance()))
    }
}
