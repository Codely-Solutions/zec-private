@file:Suppress("ktlint:standard:filename")

package co.electriccoin.zcash.ui.screen.send

import co.electriccoin.zcash.ui.R
import android.widget.Toast
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.screen.scan.scanOwner
import co.electriccoin.zcash.ui.common.usecase.Zip321ParseUriValidationUseCase
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccount
import android.app.ActivityManager
import android.content.Context
import cash.z.ecc.android.sdk.model.TransactionSizeBound
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.model.zcash.DonationPolicy
import androidx.activity.compose.BackHandler
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import co.electriccoin.zcash.ui.design.theme.balances.LocalBalancesAvailable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import cash.z.ecc.android.sdk.model.ZecSend
import cash.z.ecc.android.sdk.model.toZecString
import co.electriccoin.zcash.di.koinActivityViewModel
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.appbar.ZashiTopAppBarVM
import co.electriccoin.zcash.ui.common.compose.LocalActivity
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.repository.ExchangeRateRepository
import co.electriccoin.zcash.ui.common.usecase.PaymentReviewOrigin
import co.electriccoin.zcash.ui.common.usecase.PrefillSendData
import co.electriccoin.zcash.ui.common.usecase.PrefillSendUseCase
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import co.electriccoin.zcash.ui.design.component.CircularScreenProgressIndicator
import co.electriccoin.zcash.ui.design.util.StringResource.Companion.NUMBER_FORMAT_LOCALE
import co.electriccoin.zcash.ui.design.util.TickerLocation
import co.electriccoin.zcash.ui.design.util.getString
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.rememberScreenVisit
import co.electriccoin.zcash.ui.screen.balances.BalanceWidgetArgs
import co.electriccoin.zcash.ui.screen.balances.BalanceWidgetState
import co.electriccoin.zcash.ui.screen.balances.BalanceWidgetVM
import co.electriccoin.zcash.ui.screen.scan.PaymentScanActions
import co.electriccoin.zcash.ui.screen.scan.hasScanCamera
import co.electriccoin.zcash.ui.screen.send.ext.Saver
import co.electriccoin.zcash.ui.screen.send.model.AmountState
import co.electriccoin.zcash.ui.screen.send.model.refreshSend
import co.electriccoin.zcash.ui.screen.send.model.MemoState
import co.electriccoin.zcash.ui.screen.send.model.RecipientAddressState
import co.electriccoin.zcash.ui.screen.send.model.SendStage
import co.electriccoin.zcash.ui.screen.send.model.isPublicRecipient
import co.electriccoin.zcash.ui.screen.send.model.maxMemo
import co.electriccoin.zcash.ui.screen.send.view.Send
import kotlinx.coroutines.flow.collectLatest
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import org.koin.core.parameter.parametersOf

@Composable
internal fun WrapSend(args: Send, entry: NavBackStackEntry) {
    val visit = rememberScreenVisit(entry)
    val access = koinInject<AppAccessSession>()

    val activity = LocalActivity.current

    val navigationRouter = koinInject<NavigationRouter>()

    val balanceWidgetVM =
        koinViewModel<BalanceWidgetVM> {
            parametersOf(
                BalanceWidgetArgs(
                    isBalanceButtonEnabled = true,
                    isExchangeRateButtonEnabled = false,
                    showDust = true
                )
            )
        }

    val accountDataSource = koinInject<AccountDataSource>()
    val wallet = koinInject<WalletWriteAccess>()

    val exchangeRateRepository = koinInject<ExchangeRateRepository>()

    val hasCameraFeature = activity.packageManager.hasScanCamera()

    val selectedAccount = accountDataSource.selectedAccount.collectAsStateWithLifecycle(null).value

    val balanceState = balanceWidgetVM.state.collectAsStateWithLifecycle().value

    val exchangeRateState = exchangeRateRepository.state.collectAsStateWithLifecycle().value

    val actions = PaymentScanActions(
        navigationRouter, entry.id, visit, access, access.grant.collectAsStateWithLifecycle().value
    )
    BackHandler(onBack = actions::back)

    WrapSend(
        balanceWidgetState = balanceState,
        exchangeRateState = exchangeRateState,
        goToQrScanner = { actions.open(args.isScanZip321Enabled) },
        goBack = actions::back,
        hasCameraFeature = hasCameraFeature,
        sendArguments = args,
        sendEntryId = entry.id,
        selectedAccount = selectedAccount,
        capturePaymentOrigin = { displayed ->
            val grant = access.capture()
            val owner = accountDataSource.scanOwner(displayed, wallet)
            val permits = { visit?.isCurrent() == true && grant?.invoke() == true && owner() }
            PaymentReviewOrigin(entry.id, displayed, permits).takeIf { permits() }
        },
    )
}

@Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod")
@VisibleForTesting
@Composable
internal fun WrapSend(
    balanceWidgetState: BalanceWidgetState,
    exchangeRateState: ExchangeRateState,
    goToQrScanner: () -> Unit,
    goBack: () -> Unit,
    hasCameraFeature: Boolean,
    sendArguments: Send,
    sendEntryId: String,
    selectedAccount: WalletAccount?,
    capturePaymentOrigin: (WalletAccount) -> PaymentReviewOrigin? = { null },
) {
    val viewModel = koinViewModel<SendViewModel>()
    if (!LocalBalancesAvailable.current) SideEffect { viewModel.cancelReview(maxOnly = true) }

    LifecycleResumeEffect(viewModel) {
        onPauseOrDispose { viewModel.cancelReview() }
    }
    viewModel.initializeRecipient(sendArguments)

    val sendAddressBookState by viewModel.sendAddressBookState.collectAsStateWithLifecycle()

    val topAppBarViewModel = koinActivityViewModel<ZashiTopAppBarVM>()

    val zashiMainTopAppBarState by topAppBarViewModel.state.collectAsStateWithLifecycle()

    val context = LocalContext.current

    val (sendStage, setSendStage) =
        rememberSaveable(stateSaver = SendStage.Saver) { mutableStateOf(SendStage.Form) }

    val (zecSend, setZecSend) = rememberSaveable(stateSaver = ZecSend.Saver) { mutableStateOf(null) }

    val recipientAddressState = viewModel.recipientAddressState.collectAsStateWithLifecycle().value

    val prefillSend = koinInject<PrefillSendUseCase>()

    // Amount computation:
    val (amountState, setAmountState) =
        rememberSaveable(stateSaver = AmountState.getSaver(context)) {
            // Default amount state
            mutableStateOf(
                AmountState.newFromZec(
                    value = zecSend?.amount?.toZecString(NUMBER_FORMAT_LOCALE) ?: "",
                    fiatValue = "",
                    isTransparentOrTextRecipient = recipientAddressState.paymentType.isPublicRecipient,
                    exchangeRateState = exchangeRateState,
                )
            )
        }
    // New amount state based on the recipient address type (e.g. shielded supports zero funds sending and
    // transparent not)
    LaunchedEffect(recipientAddressState, exchangeRateState) {
        val publicRecipient = recipientAddressState.paymentType.isPublicRecipient
        setAmountState(amountState.refreshSend(context, publicRecipient, exchangeRateState))
    }

    // Memo computation:
    val memoDraft =
        rememberSaveable(stateSaver = MemoState.Saver) {
            mutableStateOf(MemoState.new(zecSend?.memo?.value ?: ""))
        }

    val (memoState, setMemoState) = memoDraft
    BindMemoRecipient(memoDraft, recipientAddressState)

    ApplySendPrefill(
        sendEntryId, sendArguments.prefillToken, prefillSend, viewModel, exchangeRateState,
    ) { data, amount ->
        setSendStage(SendStage.Form)
        setZecSend(null)
        if (data is PrefillSendData.All && amount != null) {
            setAmountState(amount)
            setMemoState(MemoState.new(data.memos?.firstOrNull().orEmpty(), data.address))
        }
    }

    val onBackAction = {
        when (sendStage) {
            SendStage.Form, SendStage.Proposing -> goBack()

            is SendStage.SendFailure -> {
                setSendStage(SendStage.Form)
            }
        }
    }

    if (null == selectedAccount) {
        // TODO [#1146]: Consider moving CircularScreenProgressIndicator from Android layer to View layer
        // TODO [#1146]: Improve this by allowing screen composition and updating it after the data is available
        // TODO [#1146]: https://github.com/Electric-Coin-Company/zashi-android/issues/1146
        CircularScreenProgressIndicator()
    } else {
        val parse = koinInject<Zip321ParseUriValidationUseCase>()
        val renderedForm = viewModel.formRevision
        val emptyAmount = amountState.value.isEmpty() && amountState.fiatValue.isEmpty()
        val canSweep = selectedAccount is ZodlAccount &&
            (selectedAccount.spendableShieldedBalance?.value ?: 0L) > 0L &&
            recipientAddressState.address != DonationPolicy.recipient()
        Send(
            balanceWidgetState = balanceWidgetState,
            sendStage = if (viewModel.preparingReview) SendStage.Proposing else sendStage,
            onCreateZecSend = { newZecSend ->
                capturePaymentOrigin(selectedAccount)?.let { origin ->
                    viewModel.onCreateZecSendClick(
                        newZecSend, amountState, recipientAddressState, origin, renderedForm, setSendStage
                    )
                }
            },
            onReviewLink = if (sendArguments.isScanZip321Enabled && selectedAccount !is ViewOnlyAccount) {
                {
                    capturePaymentOrigin(selectedAccount)?.let { origin ->
                        viewModel.reviewLink(
                            recipientAddressState, origin, renderedForm, setSendStage, parse, setMemoState
                        ) {
                            Toast.makeText(context, R.string.scan_payment_link_invalid, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            } else {
                null
            },
            onReviewMax = if (canSweep && emptyAmount && recipientAddressState.maxMemo(memoState) != null) {
                {
                    capturePaymentOrigin(selectedAccount)?.let { origin ->
                        viewModel.reviewShieldedMax(
                            recipientAddressState, memoState, origin, renderedForm, context::provingBound, setSendStage
                        )
                    }
                }
            } else {
                null
            },
            onBack = onBackAction,
            onQrScannerOpen = goToQrScanner,
            hasCameraFeature = hasCameraFeature,
            recipientAddressState = recipientAddressState,
            onRecipientAddressChange = { input ->
                viewModel.updateRecipient(recipientAddressState, input)
            },
            setAmountState = {
                viewModel.onAmountOrMemoEdited()
                setAmountState(it)
            },
            amountState = amountState,
            setMemoState = {
                viewModel.onAmountOrMemoEdited()
                setMemoState(it)
            },
            memoState = memoState,
            selectedAccount = selectedAccount,
            exchangeRateState = exchangeRateState,
            sendAddressBookState = viewModel.bindAddressBook(sendAddressBookState) {
                capturePaymentOrigin(selectedAccount)
            },
            zashiMainTopAppBarState = zashiMainTopAppBarState
        )
    }
}

@Composable
internal fun BindMemoRecipient(
    draft: androidx.compose.runtime.MutableState<MemoState>,
    recipient: RecipientAddressState,
) {
    val memo = draft.value
    val type = recipient.paymentType
    if (type is cash.z.ecc.android.sdk.type.AddressType.Valid && !type.isPublicRecipient) {
        val bound = memo.bind(recipient.address)
        if (bound !== memo) SideEffect {
            if (draft.value === memo) draft.value = bound
        }
    }
}

@Composable
internal fun ApplySendPrefill(
    entryId: String,
    token: String?,
    prefill: PrefillSendUseCase,
    viewModel: SendViewModel,
    rate: ExchangeRateState,
    apply: (PrefillSendData, AmountState?) -> Unit,
) {
    val context = LocalContext.current
    val latestRate by rememberUpdatedState(rate)
    val deliver by rememberUpdatedState(apply)
    LaunchedEffect(entryId, token, prefill, viewModel) {
        prefill.observe(entryId, token).collectLatest { draft ->
            val type = viewModel.acceptPrefill(draft) ?: return@collectLatest
            val amount = (draft.data as? PrefillSendData.All)?.let { data ->
                val fee = data.fee
                val value = data.amount?.let { if (fee == null || fee > it) it else it - fee }
                AmountState.newFromZec(
                    value = value?.let { stringRes(it, TickerLocation.HIDDEN).getString(context) }.orEmpty(),
                    fiatValue = "",
                    isTransparentOrTextRecipient = type.isPublicRecipient,
                    exchangeRateState = latestRate,
                )
            }
            deliver(draft.data, amount)
        }
    }
}

private const val MEMORY_RESERVE_DIVISOR = 5L

private fun Context.provingBound(): TransactionSizeBound {
    val manager = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    val available = if (manager.isLowRamDevice) 0L else ActivityManager.MemoryInfo().apply {
        manager.getMemoryInfo(this)
    }.availMem
    return TransactionSizeBound.forProvingMemory(available - available / MEMORY_RESERVE_DIVISOR)
}
