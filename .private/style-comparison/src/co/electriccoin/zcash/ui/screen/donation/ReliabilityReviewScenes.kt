package co.electriccoin.zcash.ui.screen.donation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.Modifier
import co.electriccoin.zcash.ui.design.theme.colors.ZashiColors
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import cash.z.ecc.android.sdk.model.WalletBalance
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.android.sdk.type.AddressType
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.screen.balances.breakdown.BalanceBreakdownItemState
import co.electriccoin.zcash.ui.screen.balances.breakdown.BalanceBreakdownState
import co.electriccoin.zcash.ui.screen.balances.breakdown.BalanceBreakdownView
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.SubmitResult
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.repository.WalletInitializationState
import co.electriccoin.zcash.ui.common.usecase.ShieldFundsUseCase
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import co.electriccoin.zcash.ui.design.component.*
import co.electriccoin.zcash.ui.common.model.AddressBookContact
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import co.electriccoin.zcash.ui.design.util.*
import co.electriccoin.zcash.ui.screen.addressbook.*
import co.electriccoin.zcash.ui.screen.balances.BalanceWidgetState
import co.electriccoin.zcash.ui.screen.balances.spendable.SpendableBalanceVM
import co.electriccoin.zcash.ui.screen.balances.spendable.SpendableBalanceView
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import co.electriccoin.zcash.ui.screen.home.restoring.WalletRestoringMessage
import co.electriccoin.zcash.ui.screen.home.restoring.WalletRestoringMessageState
import co.electriccoin.zcash.ui.screen.insufficientfunds.InsufficientFundsState
import co.electriccoin.zcash.ui.screen.insufficientfunds.InsufficientFundsView
import co.electriccoin.zcash.ui.screen.onboarding.view.Onboarding
import co.electriccoin.zcash.ui.screen.receive.*
import co.electriccoin.zcash.ui.screen.restore.seed.*
import co.electriccoin.zcash.ui.screen.reviewtransaction.FinancialInfoState
import co.electriccoin.zcash.ui.screen.reviewtransaction.PublicPaymentNotice
import co.electriccoin.zcash.ui.screen.reviewtransaction.ReceiverState
import co.electriccoin.zcash.ui.screen.reviewtransaction.ReviewTransactionState
import co.electriccoin.zcash.ui.screen.reviewtransaction.ReviewTransactionView
import co.electriccoin.zcash.ui.screen.send.model.*
import co.electriccoin.zcash.ui.screen.send.view.Send
import co.electriccoin.zcash.ui.screen.swap.refundwarning.*
import co.electriccoin.zcash.ui.screen.transactionprogress.TransactionProgressView
import co.electriccoin.zcash.ui.screen.transactionprogress.incompletePaymentProgress
import java.lang.reflect.Proxy
import kotlinx.coroutines.flow.MutableStateFlow

/** Seedless layout fixtures. No wallet initialization, clipboard, network or payment action is invoked. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReliabilityReviewScene(screen: String, originalAccount: ZodlAccount): Boolean {
    val watch = screen == "reliability-receive-view-only"
    val context = androidx.compose.ui.platform.LocalContext.current
    fun feature(name: String, type: String = "string") =
        context.resources.getIdentifier(name, type, context.packageName).also { check(it != 0) }
    when (screen) {
        "reliability-wallet-recovery" -> co.electriccoin.zcash.ui.screen.home.SeedMismatchNotice(
            mismatch = true, authorized = true, canDismiss = true, onExit = {}, onReset = {},
        )
        "reliability-sync-retry" -> co.electriccoin.zcash.ui.screen.error.SyncErrorContent(
            state = co.electriccoin.zcash.ui.screen.error.SyncErrorState.create(
                retry = {}, server = {}, tor = {}, support = {}, back = {},
                status = co.electriccoin.zcash.ui.screen.error.ReportStatus.FAILED,
            ),
            contentPadding = PaddingValues(0.dp),
            modifier = Modifier.background(ZashiColors.Surfaces.bgSecondary),
        )
        "reliability-wallet-switch" -> co.electriccoin.zcash.ui.common.appbar.ZashiTopAppBarWithAccountSelection(
            co.electriccoin.zcash.ui.fixture.ZashiMainTopAppBarStateFixture.new(
                accountSwitchState = co.electriccoin.zcash.ui.common.appbar.AccountSwitchState(
                    icon = null,
                    name = stringRes(co.electriccoin.zcash.ui.design.R.string.accounts_addressBook_your),
                    subtitle = null,
                    onAccountTypeClick = {},
                )
            )
        )
        "pending-swap" -> TransactionProgressView(
            co.electriccoin.zcash.ui.screen.transactionprogress.pendingPaymentProgress(
                stringRes(R.string.swapAndPay_pendingSwapTitle),
                stringRes(R.string.swapAndPay_pendingSwapInfo).withStyle(),
                {},
            )
        )
        "incomplete-payment" -> TransactionProgressView(
            incompletePaymentProgress(
                result = SubmitResult.Partial(List(3) { index -> index.toString().repeat(64) }, emptyList()),
                bound = true,
                close = {},
                copy = {},
                report = ButtonState(text = stringRes(R.string.error_share_diagnostics)),
            )
        )
        "refund-limit" -> SwapRefundWarningView(
            state =
                SwapRefundWarningState(
                    title = stringRes(R.string.swap_refund_warning_title),
                    message = stringRes(R.string.swap_refund_warning_message_swap),
                    checkbox =
                        CheckboxState(
                            title = stringRes(R.string.swap_refund_warning_checkbox),
                            isChecked = false,
                            onClick = {}
                        ),
                    cancelButton =
                        ButtonState(text = stringRes(co.electriccoin.zcash.ui.design.R.string.general_cancel)),
                    continueButton = ButtonState(text = stringRes(R.string.swap_refund_warning_continue)),
                    onBack = {}
                )
        )
        "book-search", "book-loading", "book-wait" -> AddressBookView(
            AddressBookState(
                info = null,
                title = stringRes(R.string.addressBook_selectRecipient),
                items = (if (screen == "book-wait") emptyList() else listOf("Lucía", "\uD83D\uDE80 Morgan", "Quinn"))
                    .mapIndexed { index, name ->
                        val address = "u1" + "example".repeat(16) + "sample$index"
                        EnhancedABContact(
                            AddressBookContact(name, address, kotlin.time.Instant.fromEpochSeconds(0), null),
                            blockchain = null,
                        ).row {}
                    },
                isLoading = screen != "book-search",
                onBack = {},
                scanButton = ButtonState(text = stringRes(R.string.addressBook_scanAddress)),
                manualButton = ButtonState(text = stringRes(R.string.addressBook_manualEntry)),
            )
        )
        "gift-stale-empty", "gift-stale-pending" -> co.electriccoin.zcash.ui.screen.redeemgift.RedeemGiftView(
            if (screen == "gift-stale-empty") {
                co.electriccoin.zcash.ui.screen.redeemgift.RedeemGiftState.empty(false, false, {}, {}, true)
            } else {
                co.electriccoin.zcash.ui.screen.redeemgift.RedeemGiftState.pending(
                    Zatoshi(1000000), false, {}, {}, refreshFailed = true
                )
            }
        )
        "gift-destination" -> co.electriccoin.zcash.ui.screen.redeemgift.RedeemGiftView(
            co.electriccoin.zcash.ui.screen.redeemgift.RedeemGiftState.destinationUnavailable({}, {})
        )
        "gift-waiting", "gift-viewing" -> {
            val approval = remember(screen) { androidx.compose.runtime.mutableStateOf(false) }
            co.electriccoin.zcash.ui.screen.redeemgift.RedeemGiftView(
                co.electriccoin.zcash.ui.screen.redeemgift.RedeemGiftState.ready(
                    redeemable = Zatoshi(1000000),
                    ticker = stringRes("ZEC"),
                    message = "Happy birthday!",
                    walletName = if (screen == "gift-waiting") null else stringRes("Savings"),
                    viewOnlyDisclaimer =
                        org.koin.compose.koinInject<co.electriccoin.zcash.ui.common.viewonly.ViewOnlyContent>()
                            .giftDestination(stringRes("Savings")),
                    confirmed = approval.value,
                    onConfirm = { approval.value = !approval.value },
                    onRedeem = {},
                    onBack = {},
                )
            )
        }
        "reliability-onboarding", "reliability-onboarding-pending", "reliability-onboarding-failed" -> Onboarding(
            onImportWallet = {},
            onCreateWallet = {},
            initialization = when (screen) {
                "reliability-onboarding-pending" -> WalletInitializationState.RUNNING
                "reliability-onboarding-failed" -> WalletInitializationState.FAILED
                else -> WalletInitializationState.IDLE
            }
        )
        "payment-link", "payment-setup" -> co.electriccoin.zcash.ui.screen.scan.thirdparty.ThirdPartyScanView(
            co.electriccoin.zcash.ui.screen.scan.thirdparty.ThirdPartyScanState(
                onScanClick = {}, onBack = {}, walletRoutesAllowed = screen == "payment-link",
            )
        )
        "restore-paste-length", "restore-paste-again",
        "restore-covered", "restore-ready", "restore-width", "restore-short", "restore-medium",
        "reliability-restore-blank", "reliability-restore-paste-error",
        "reliability-restore-word" -> {
            val covered = remember(screen) { androidx.compose.runtime.mutableStateOf(screen == "restore-covered") }
            val count = when (screen) {
                "restore-short", "restore-paste-again" -> 12
                "restore-medium" -> 18
                else -> 24
            }
            val state = RestoreSeedState(
                seed = SeedTextFieldState((1..count).map {
                    SeedWordTextFieldState(
                        innerState = SeedWordInnerTextFieldState(
                            when {
                                screen == "restore-ready" || screen == "restore-covered" -> "wideword"
                                screen == "restore-medium" && it == 1 -> "wideword"
                                screen == "restore-width" && it in setOf(1, 10, 24) -> "wideword"
                                else -> ""
                            },
                            TextSelection.Start,
                        ),
                        isError = screen == "reliability-restore-word" && it == 7, onValueChange = {}
                    )
                }),
                onBack = {},
                dialogButton = IconButtonState(R.drawable.ic_help) {},
                nextButton = if (screen == "restore-ready" || screen == "restore-covered") {
                    ButtonState(text = stringRes(R.string.general_next), onClick = {})
                } else null,
                pasteButton = ButtonState(
                    stringRes(R.string.restore_seed_paste), style = ButtonStyle.SECONDARY, onClick = {}
                ),
                isPhraseError = screen == "reliability-restore-word",
                isPasteError = screen == "reliability-restore-paste-error" || screen == "restore-paste-length",
                suggestedLength = 12.takeIf { screen == "restore-paste-length" },
                pasteAgain = screen == "restore-paste-again",
            )
            if (covered.value) CoveredRecoveryWords(state) { covered.value = false }
            else RestoreSeedView(state, RestoreSeedSuggestionsState(isVisible = false, suggestions = emptyList()))
        }
        "reliability-balance-watch" -> {
            fun item(id: Int, value: Long) = BalanceBreakdownItemState(stringRes(id), Zatoshi(value), null)
            BalanceBreakdownView(
                BalanceBreakdownState(
                    title = stringRes(R.string.balance_breakdown_title),
                    subtitle = stringRes(R.string.balance_spending_unavailable),
                    total = item(R.string.balance_breakdown_total, 1_500_000),
                    locked = Zatoshi(100_000),
                    pools = listOf(
                        item(R.string.balance_breakdown_pool_ironwood, 0),
                        item(R.string.balance_breakdown_pool_orchard, 1_000_000),
                        item(R.string.balance_breakdown_pool_sapling, 0),
                        item(R.string.balance_breakdown_pool_transparent, 500_000)
                    ),
                    positive = co.electriccoin.zcash.ui.design.component.ButtonState(
                        stringRes(R.string.balance_breakdown_got_it)
                    ),
                    onBack = {}
                )
            )
        }
        "reliability-balance-pending", "reliability-balance-remainder", "reliability-balance-locked" -> {
            val account = remember(screen) {
                originalAccount.copy(
                    orchardBalance = WalletBalance(
                        Zatoshi(1_000_000),
                        Zatoshi(if (screen == "reliability-balance-pending") 200_000 else 0),
                        Zatoshi(0), Zatoshi(0)
                    ),
                    transparentLocked = Zatoshi(if (screen == "reliability-balance-locked") 100_000 else 0),
                    transparentBalance = Zatoshi(when (screen) {
                        "reliability-balance-remainder" -> 1
                        "reliability-balance-locked" -> 500_000
                        else -> 0
                    })
                )
            }
            val accounts = remember(account) {
                reviewInterface<AccountDataSource>(mapOf(
                    "getAllAccounts" to MutableStateFlow<List<WalletAccount>?>(listOf(account)),
                    "getSelectedAccount" to MutableStateFlow<WalletAccount?>(account)
                ))
            }
            val navigation = remember { reviewInterface<NavigationRouter>(emptyMap()) }
            val shielding = remember(accounts, navigation) {
                ShieldFundsUseCase(
                    keystoneProposalRepository = reviewInterface(emptyMap()),
                    ledgerProposalPipeline = reviewInterface(emptyMap()),
                    ledgerNavigator = reviewInterface(emptyMap()),
                    zashiProposalRepository = reviewInterface(emptyMap()),
                    navigationRouter = navigation,
                    accountDataSource = accounts,
                    navigateToError = NavigateToErrorUseCase(navigation),
                    messageAvailabilityDataSource = reviewInterface(emptyMap())
                )
            }
            val vm = remember(accounts, navigation, shielding) {
                SpendableBalanceVM(accounts, navigation, shielding)
            }
            SpendableBalanceView(vm.state.collectAsState().value)
        }
        "reliability-insufficient-funds" -> InsufficientFundsView(InsufficientFundsState(onBack = {}))
        "scan-info-waiting", "scan-info-active", "scan-info-complete", "scan-info-offline" -> {
            val status = when (screen) {
                "scan-info-complete" -> cash.z.ecc.android.sdk.Synchronizer.Status.SYNCED
                "scan-info-offline" -> cash.z.ecc.android.sdk.Synchronizer.Status.DISCONNECTED
                else -> cash.z.ecc.android.sdk.Synchronizer.Status.SYNCING
            }
            co.electriccoin.zcash.ui.screen.home.WalletScanSheet(
                co.electriccoin.zcash.ui.common.model.WalletSnapshot(
                    status, cash.z.ecc.android.sdk.model.PercentDecimal(1f), null, false,
                    co.electriccoin.zcash.ui.common.model.WalletRestoringState.RESTORING,
                    isChainTipFresh = screen != "scan-info-waiting",
                    blocksRemaining = if (screen == "scan-info-complete") 0 else 1,
                ),
                onSettings = {},
            ) {}
        }
        "reliability-restoring-spendable" -> BlankSurface {
            WalletRestoringMessage(
                contentPadding = PaddingValues(16.dp),
                state = WalletRestoringMessageState(isSpendable = true, progress = 53.1f, onClick = {})
            )
        }
        "send-retry", "send-public-memo", "send-link", "send-link-busy",
        "send-link-conflict", "send-link-empty", "reliability-max" -> Send(
            balanceWidgetState = BalanceWidgetState(true, Zatoshi(500000L), null, ExchangeRateState.OptedOut),
            sendStage = if (screen == "send-link-busy") SendStage.Proposing else SendStage.Form,
            onCreateZecSend = {}, onBack = {}, onQrScannerOpen = {},
            hasCameraFeature = true,
            recipientAddressState = when (screen) {
                "send-retry" -> RecipientAddressState("t1example", AddressType.Invalid(), checkUnavailable = true)
                "send-public-memo" -> RecipientAddressState.new("t1example", AddressType.Transparent)
                "send-link-empty" -> RecipientAddressState.new("")
                "reliability-max" -> RecipientAddressState.new("synthetic-shielded-recipient", AddressType.Unified)
                else -> RecipientAddressState.new("zcash:example?amount=0.1")
            },
            onRecipientAddressChange = {}, setAmountState = {},
            amountState = AmountState.newFromZec("", "", false, ExchangeRateState.OptedOut),
            setMemoState = {},
            memoState = MemoState.new(if (screen in listOf("send-link-conflict", "send-public-memo")) "draft" else ""),
            selectedAccount = originalAccount, onReviewLink = {},
            exchangeRateState = ExchangeRateState.OptedOut,
            sendAddressBookState = SendAddressBookState(SendAddressBookState.Mode.PICK_FROM_ADDRESS_BOOK, false) {},
            zashiMainTopAppBarState = null, onReviewMax = if (screen == "send-public-memo") null else ({})
        )
        "reliability-public", "reliability-pq" -> ReviewTransactionView(
            ReviewTransactionState(
                title = stringRes(R.string.send_review),
                items = listOf(
                    ReceiverState(stringRes(R.string.send_to), null, styledStringResource("Synthetic recipient")),
                    FinancialInfoState(stringRes(R.string.send_amount), Zatoshi(500000L)),
                    FinancialInfoState(stringRes(R.string.private_wallet_transaction_fee), Zatoshi(10000L)),
                    PublicPaymentNotice(postQuantum = screen.endsWith("-pq"))
                ),
                primaryButton = ButtonState(stringRes("Confirm"), onClick = {}),
                onBack = {}
            )
        )
        "reliability-receive-unified-only", "reliability-receive-transparent",
        "reliability-receive-view-only" -> ReceiveView(ReceiveState(
            receiverNotice = if (watch) stringRes(feature("view_only_receive_notice")) else null,
            items = listOfNotNull(ReceiveAddressState(
                icon = if (watch) {
                    ImageResource.Layered(
                        background = androidx.compose.ui.graphics.Color.Unspecified,
                        foreground = ImageResource.ByDrawable(feature("view_only_ic_avatar_eye", "drawable")),
                    )
                } else {
                    imageRes(R.drawable.ic_zec_round_full)
                },
                title = stringRes(
                    if (watch) feature("view_only_receive_shielded_title") else R.string.accounts_zashi_shieldedAddress
                ),
                subtitle = styledStringResource("synthetic-shielded-address"),
                isExpanded = screen.endsWith("only"),
                colorMode = if (watch) ReceiveAddressState.ColorMode.HW_WALLET else ReceiveAddressState.ColorMode.ZASHI,
                infoIconButton = IconButtonState(
                    if (watch) R.drawable.ic_receive_ks_shielded_info else R.drawable.ic_receive_zashi_shielded_info
                ) {},
                onClick = {}, isShielded = true, onCopyClicked = {}, onQrClicked = {}, onRequestClicked = {}
            ), if (screen.endsWith("only")) null else ReceiveAddressState(
                icon = imageRes(R.drawable.ic_zec_round_full),
                title = stringRes(R.string.accounts_zashi_transparentAddress),
                subtitle = styledStringResource("synthetic-transparent-address"),
                isExpanded = true, colorMode = ReceiveAddressState.ColorMode.DEFAULT,
                infoIconButton = IconButtonState(R.drawable.ic_receive_zcash_info) {},
                onClick = {}, isShielded = false, onCopyClicked = {}, onQrClicked = {}, onRequestClicked = {}
            )),
            isLoading = false, onBack = {}
        ), appBarState = co.electriccoin.zcash.ui.fixture.ZashiMainTopAppBarStateFixture.new())
        else -> return false
    }
    return true
}

/** Only the account snapshot is supplied; navigation is inert and unexpected services fail closed. */
private inline fun <reified T> reviewInterface(values: Map<String, Any?>): T =
    Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { proxy, method, args ->
        when {
            method.name == "toString" -> "SyntheticReviewDependency"
            method.name == "hashCode" -> System.identityHashCode(proxy)
            method.name == "equals" -> proxy === args?.firstOrNull()
            values.containsKey(method.name) && method.parameterCount == 0 -> values[method.name]
            method.returnType == Void.TYPE -> null
            else -> error("Unexpected review dependency: ${method.name}")
        }
    } as T
