package co.electriccoin.zcash.ui.screen.donation

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.navigation.NavBackStackEntry
import androidx.compose.ui.platform.LocalContext
import cash.z.ecc.android.sdk.model.Memo
import cash.z.ecc.android.sdk.model.WalletAddress
import cash.z.ecc.android.sdk.model.ZecSend
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.zcash.DonationPolicy
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.repository.ExchangeRateRepository
import co.electriccoin.zcash.ui.common.wallet.usableConversion
import co.electriccoin.zcash.ui.design.util.getString
import co.electriccoin.zcash.ui.screen.send.model.AmountField
import co.electriccoin.zcash.ui.screen.send.model.AmountState
import co.electriccoin.zcash.ui.screen.send.model.refreshFiat
import co.electriccoin.zcash.ui.screen.send.model.MemoState
import co.electriccoin.zcash.ui.screen.send.model.needsReplacement
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.rememberScreenVisit
import co.electriccoin.zcash.ui.common.datasource.PaymentDraft
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.usecase.PaymentReviewOrigin
import co.electriccoin.zcash.ui.common.usecase.PreparePaymentReviewUseCase
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.screen.ExternalUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Suppress("MagicNumber", "CyclomaticComplexMethod", "TooGenericExceptionCaught", "LongMethod")
@Composable
fun DonationScreen(entry: NavBackStackEntry) {
    val visit = rememberScreenVisit(entry)
    val access = koinInject<AppAccessSession>()
    val router = koinInject<NavigationRouter>()
    val accounts = koinInject<AccountDataSource>()
    val review = koinInject<PreparePaymentReviewUseCase>()
    val rates = koinInject<ExchangeRateRepository>()
    val exchangeRate by rates.state.collectAsState()
    val context = LocalContext.current
    val preferences = remember(context) { DonationPreferences(context) }
    val scope = rememberCoroutineScope()
    val account by accounts.selectedAccount.collectAsState(initial = null)
    var amountState by rememberSaveable(stateSaver = AmountState.getSaver(context)) {
        mutableStateOf(AmountState.newFromZec("", "", false, exchangeRate))
    }
    var memoState by rememberSaveable(stateSaver = MemoState.Saver) { mutableStateOf(MemoState.new("")) }
    var memoExpanded by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (memoState.needsReplacement) memoExpanded = true }
    LaunchedEffect(rates) { rates.refreshExchangeRateUsd() }
    LaunchedEffect(exchangeRate, busy) {
        if (!busy) {
            amountState = if (amountState.lastFieldChangedByUser == AmountField.FIAT) {
                amountState.refreshFiat(context, false, exchangeRate, roundForSend = false)
            } else {
                AmountState.newFromZec(
                    amountState.value.getString(context), amountState.fiatValue.getString(context), false, exchangeRate
                )
            }
        }
    }
    val displayed = account
    val renderedAmount = amountState
    val priced = renderedAmount.lastFieldChangedByUser != AmountField.FIAT || exchangeRate.usableConversion() != null
    val zatoshi = (amountState as? AmountState.Valid)?.zatoshi?.takeIf { it.value > 0 && priced }
    DonationView(
        state = DonationViewState(
            amountState = amountState,
            memoState = memoState,
            memoExpanded = memoExpanded,
            exchangeRateState = exchangeRate,
            spendableShieldedBalance = account?.spendableShieldedBalance,
            busy = busy,
            error = failed,
            unsupported = displayed != null && displayed !is ZodlAccount,
            canReview = zatoshi != null && memoState is MemoState.Correct &&
                DonationPolicy.recipient() != null && displayed is ZodlAccount &&
                displayed.spendableShieldedBalance?.let { it >= zatoshi } == true,
        ),
        onAmountChanged = { if (!busy) { amountState = it; failed = false } },
        onMemoChanged = { if (!busy) { memoState = it; failed = false } },
        onToggleMemo = { if (!busy) memoExpanded = !memoExpanded },
        onReview = review@{
            if (renderedAmount !== amountState) return@review
            val reviewedAmount = zatoshi ?: return@review
            if (amountState.lastFieldChangedByUser == AmountField.FIAT) {
                val latest = rates.state.value
                val current = amountState.refreshFiat(context, false, latest, roundForSend = false)
                if (current !is AmountState.Valid || current.zatoshi != reviewedAmount) {
                    amountState = current
                    return@review
                }
            }
            val reviewedMemo = (memoState as? MemoState.Correct)?.text ?: return@review
            val grant = access.capture()
            val permits = { visit?.isCurrent() == true && grant?.invoke() == true }
            if (!busy && displayed is ZodlAccount && permits()) {
                val origin = PaymentReviewOrigin(entry.id, displayed, permits)
                busy = true
                failed = false
                scope.launch {
                    try {
                        val send = ZecSend(
                            WalletAddress.Unified.new(requireNotNull(DonationPolicy.recipient())),
                            reviewedAmount, Memo(reviewedMemo), null
                        )
                        preferences.postpone(System.currentTimeMillis())
                        review.open(origin, PaymentDraft.Donation(send)) { route, _ ->
                            NavigationCommand.Forward(listOf(route))
                        }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        if (permits()) failed = true
                    } finally {
                        busy = false
                    }
                }
            }
        },
        onExternalAddresses = { router.forward(ExternalUrl(DonationPolicy.DOCUMENT)) },
        onBack = { if (!busy) router.back() }
    )
}
