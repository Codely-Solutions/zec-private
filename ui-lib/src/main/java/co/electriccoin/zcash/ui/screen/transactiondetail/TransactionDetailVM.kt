package co.electriccoin.zcash.ui.screen.transactiondetail

import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.common.model.isShieldedPool
import cash.z.ecc.android.sdk.model.WalletAddress
import cash.z.ecc.android.sdk.model.Zip318Kind
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.mapper.SwapSupportMapper
import co.electriccoin.zcash.ui.common.mapper.failureTitle
import co.electriccoin.zcash.ui.common.model.SwapMode.EXACT_INPUT
import co.electriccoin.zcash.ui.common.model.SwapMode.EXACT_OUTPUT
import co.electriccoin.zcash.ui.common.model.SwapMode.FLEX_INPUT
import co.electriccoin.zcash.ui.common.model.SwapStatus.EXPIRED
import co.electriccoin.zcash.ui.common.model.SwapStatus.FAILED
import co.electriccoin.zcash.ui.common.model.SwapStatus.INCOMPLETE_DEPOSIT
import co.electriccoin.zcash.ui.common.model.SwapStatus.PENDING
import co.electriccoin.zcash.ui.common.model.SwapStatus.PROCESSING
import co.electriccoin.zcash.ui.common.model.SwapStatus.REFUNDED
import co.electriccoin.zcash.ui.common.model.SwapStatus.SUCCESS
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.repository.ReceiveTransaction
import co.electriccoin.zcash.ui.common.repository.RecipientKind
import co.electriccoin.zcash.ui.common.repository.SendTransaction
import co.electriccoin.zcash.ui.common.repository.ShieldTransaction
import co.electriccoin.zcash.ui.common.repository.TransactionNoteOwner
import co.electriccoin.zcash.ui.common.usecase.CopyToClipboardUseCase
import co.electriccoin.zcash.ui.common.usecase.DetailedTransactionData
import co.electriccoin.zcash.ui.common.usecase.FlipTransactionBookmarkUseCase
import co.electriccoin.zcash.ui.common.usecase.GetTransactionDetailByIdUseCase
import co.electriccoin.zcash.ui.common.usecase.MarkTxMemoAsReadUseCase
import co.electriccoin.zcash.ui.common.usecase.SendTransactionAgainUseCase
import co.electriccoin.zcash.ui.common.usecase.SwapQuoteStatusData
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.IconButtonState
import co.electriccoin.zcash.ui.design.util.Ellipsize
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.TickerLocation.HIDDEN
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.design.util.loadingImageRes
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.stringResByAddress
import co.electriccoin.zcash.ui.design.util.stringResByCurrencyNumber
import co.electriccoin.zcash.ui.design.util.stringResByNumber
import co.electriccoin.zcash.ui.design.util.stringResByTransactionId
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.screen.contact.AddZashiABContactArgs
import co.electriccoin.zcash.ui.screen.swap.detail.support.SwapSupportArgs
import co.electriccoin.zcash.ui.screen.transactiondetail.info.ReceiveShieldedState
import co.electriccoin.zcash.ui.screen.transactiondetail.info.ReceiveTransparentState
import co.electriccoin.zcash.ui.screen.transactiondetail.info.SendShieldedState
import co.electriccoin.zcash.ui.screen.transactiondetail.info.SendSwapState
import co.electriccoin.zcash.ui.screen.transactiondetail.info.SendTransparentState
import co.electriccoin.zcash.ui.screen.transactiondetail.info.ShieldingState
import co.electriccoin.zcash.ui.screen.transactiondetail.info.TransactionDetailInfoState
import co.electriccoin.zcash.ui.screen.transactiondetail.info.TransactionDetailMemoState
import co.electriccoin.zcash.ui.screen.transactiondetail.info.TransactionDetailMemosState
import co.electriccoin.zcash.ui.screen.transactionnote.TransactionNote
import co.electriccoin.zcash.ui.util.CURRENCY_TICKER
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@Suppress("TooManyFunctions")
class TransactionDetailVM(
    getTransactionDetailById: GetTransactionDetailByIdUseCase,
    private val markTxMemoAsRead: MarkTxMemoAsReadUseCase,
    private val transactionDetailArgs: TransactionDetailArgs,
    private val copyToClipboard: CopyToClipboardUseCase,
    private val navigationRouter: NavigationRouter,
    private val sendTransactionAgain: SendTransactionAgainUseCase,
    private val flipTransactionBookmark: FlipTransactionBookmarkUseCase,
    private val mapper: CommonTransactionDetailMapper,
    private val getSwapMessage: SwapSupportMapper,
) : ViewModel() {
    private val reload = MutableStateFlow(0L)

    @OptIn(ExperimentalCoroutinesApi::class)
    private val transaction =
        reload
            .flatMapLatest { getTransactionDetailById.observe(transactionDetailArgs.transactionId) }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(replayExpirationMillis = 0),
                initialValue = null
            )

    @OptIn(ExperimentalCoroutinesApi::class)
    val state =
        transaction
            .combine(reload) { data, attempt -> data to attempt }
            .transformLatest { (data, attempt) ->
                if (data == null) {
                    emit(createEmptyState())
                    delay(DETAIL_WAIT_MS)
                    emit(retryState(attempt))
                } else {
                    emit(loadedState(data))
                }
            }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(replayExpirationMillis = 0),
                initialValue = createEmptyState()
            )

    private fun retryState(attempt: Long) = createEmptyState().copy(
        infoFooter = stringRes(R.string.transaction_details_delayed),
        primaryButton = ButtonState(
            text = stringRes(R.string.transaction_retry_details),
            onClick = {
                if (captureDetailVisit?.invoke()?.second?.invoke() == true &&
                    viewModelScope.isActive && transaction.value == null
                ) {
                    reload.compareAndSet(attempt, attempt + 1)
                }
            },
        ),
    )

    private fun loadedState(transaction: DetailedTransactionData): TransactionDetailState {
        val info = createTransactionInfoState(transaction)
        return TransactionDetailState(
            explorerLinks = navigationRouter.createExplorerLinks(transaction) { id ->
                { copyCurrent(transaction, id) }
            },
            onBack = ::onBack,
            info = info,
            unreadMemoOwner = when (info) {
                is ReceiveShieldedState, is SendShieldedState -> transaction.unreadMemoOwner()
                else -> null
            },
            header = createTransactionHeaderState(transaction, info),
            primaryButton = createPrimaryButtonState(transaction),
            secondaryButton = createSecondaryButtonState(transaction),
            bookmarkButton =
                transaction.metadata.noteOwner?.takeIf {
                    it.accountUuid == transaction.transaction.accountUuid
                }?.let { owner ->
                    IconButtonState(
                        icon =
                            if (transaction.metadata.isBookmarked) {
                                R.drawable.ic_transaction_detail_bookmark
                            } else {
                                R.drawable.ic_transaction_detail_no_bookmark
                            },
                        onClick = { onBookmarkClick(owner) },
                        hapticFeedbackType =
                            if (transaction.metadata.isBookmarked) {
                                HapticFeedbackType.ToggleOff
                            } else {
                                HapticFeedbackType.ToggleOn
                            }
                    )
                },
            errorFooter = createErrorFooter(transaction),
            infoFooter = when {
                info !is SendSwapState -> null
                transaction.swap?.isLoading == true -> stringRes(R.string.private_swap_refreshing)
                transaction.swap?.status?.status == PENDING && info.status == PENDING &&
                    transaction.metadata.swapMetadata?.fundingNotSubmitted != true ->
                    stringRes(R.string.deposits_info)
                else -> null
            }
        )
    }

    private fun DetailedTransactionData.unreadMemoOwner() =
        metadata.noteOwner?.takeIf {
            !metadata.isRead && it.accountUuid == transaction.accountUuid &&
                transaction.memoCount > 0 && !memos.isNullOrEmpty()
        }

    internal suspend fun markDisplayedMemo(owner: TransactionNoteOwner) {
        if (captureDetailVisit?.invoke()?.second?.invoke() == true &&
            state.value.unreadMemoOwner == owner && transaction.value?.unreadMemoOwner() == owner
        ) {
            markTxMemoAsRead(transactionDetailArgs.transactionId, owner)
        }
    }

    private fun createEmptyState(): TransactionDetailState =
        TransactionDetailState(
            onBack = ::onBack,
            bookmarkButton = null,
            header =
                TransactionDetailHeaderState(
                    title = null,
                    amount = null,
                    icons =
                        listOf(
                            loadingImageRes(),
                            loadingImageRes(),
                            loadingImageRes(),
                        )
                ),
            info = null,
            errorFooter = null,
            infoFooter = null,
            primaryButton = null,
            secondaryButton = null,
        )

    private fun memoState(detail: DetailedTransactionData) =
        TransactionDetailMemosState(
            memos = detail.memos?.map { memo ->
                TransactionDetailMemoState(content = stringRes(memo), onClick = { copyCurrent(detail, memo) })
            },
            onRetry = detail.memoRetry?.let { retry ->
                {
                    if (captureDetailVisit?.invoke()?.second?.invoke() == true &&
                        transaction.value?.memoRetry === retry
                    ) {
                        retry.requestReload()
                    }
                }
            },
        )

    private fun copyCurrent(transaction: DetailedTransactionData, text: String) {
        if (captureDetailVisit?.invoke()?.second?.invoke() != true) return
        if (viewModelScope.isActive && this.transaction.value === transaction && text.isNotEmpty()) {
            copyToClipboard(text)
        }
    }

    @Suppress("CyclomaticComplexMethod")
    private fun createTransactionInfoState(transaction: DetailedTransactionData): TransactionDetailInfoState {
        fun onCopyToClipboard(text: String) = copyCurrent(transaction, text)

        val id = transaction.transaction.id.txIdString()
        val idLabel = stringResByTransactionId(value = id, abbreviated = false)
        val copyId = { onCopyToClipboard(id) }
        val address = transaction.recipient?.address?.takeIf { it.isNotBlank() }
        return when (transaction.transaction) {
            is SendTransaction -> {
                val swap = transaction.swap ?: transaction.metadata.swapMetadata?.let {
                    SwapQuoteStatusData(isLoading = false)
                }
                when {
                    swap != null -> {
                        val recipient = swap.recipientAddress
                        val saved = transaction.metadata.swapMetadata
                        val live = swap.status?.status
                        val funding = transaction.transaction
                        val pendingFunding = funding is SendTransaction.Pending &&
                            isPending(transaction) && saved?.fundingNotSubmitted != true
                        val unchecked = live == null && saved?.unverifiedPayment == true
                        val outcome = if (unchecked) {
                            PENDING
                        } else if (funding is SendTransaction.Failed && saved != null) {
                            saved.outgoingStatus(funding, live)
                        } else {
                            live ?: transaction.offlineDeposit()
                                ?: saved?.recordedStatus?.takeIf { it.isTerminal || saved.payoutUnconfirmed }
                        }
                        SendSwapState(
                            status = outcome,
                            isSavedStatus = outcome != null && (live == null || swap.error != null) &&
                                outcome == saved?.recordedStatus,
                            pendingLabel = if (unchecked) stringRes(R.string.private_payment_unverified) else null,
                            message = getSwapMessage.getMessage(
                                swap.status,
                                refreshFailed = swap.error != null,
                                savedWarning = transaction.savedWarning(),
                                savedStatus = transaction.offlineDeposit(),
                            ),
                            diagnostics = expandedDiagnostics(transaction, swap),
                            quoteHeader =
                                mapper.createTransactionDetailQuoteHeaderState(
                                    swap = swap.status,
                                    originAsset = swap.originAsset,
                                    destinationAsset = swap.destinationAsset,
                                    funding = funding,
                                ),
                            depositAddress = address?.let { stringResByAddress(it, Ellipsize.NONE) },
                            totalFees = createFeeStringRes(transaction),
                            recipientAddress = recipient?.let { stringResByAddress(it, Ellipsize.NONE) },
                            transactionId = idLabel,
                            refundedAmount =
                                swap.refund
                                    ?.let {
                                        stringResByCurrencyNumber(amount = it, ticker = CURRENCY_TICKER)
                                    },
                            onTransactionIdClick = copyId,
                            onRecipientAddressClick =
                                if (recipient == null) {
                                    null
                                } else {
                                    { onCopyToClipboard(recipient) }
                                },
                            maxSlippage =
                                swap.status?.maxSlippage?.let {
                                    stringResByNumber(it, 0) + stringRes("%")
                                },
                            note = transaction.metadata.note?.let { stringRes(it) },
                            isSlippageRealized = swap.status?.isSlippageRealized == true,
                            isPending = pendingFunding,
                            completedTimestamp = mapper.createTransactionDetailTimestamp(
                                transaction.transaction.timestamp,
                                missingTime = if (pendingFunding) {
                                    R.string.transactionHistory_pending
                                } else {
                                    R.string.private_swap_status_unavailable
                                },
                            ),
                            donationBasisZec = transaction.transaction.fee?.let { fee ->
                                (transaction.transaction.amount - fee).value
                                    .toBigDecimal().movePointLeft(ZEC_DECIMAL_PLACES)
                                    .subtract(swap.refund ?: java.math.BigDecimal.ZERO)
                                    .takeIf {
                                        transaction.transaction.timestamp != null && it.signum() > 0 &&
                                            swap.status?.status ==
                                            co.electriccoin.zcash.ui.common.model.SwapStatus.SUCCESS
                                    }?.toPlainString()
                            },
                        )
                    }

                    transaction.recipient is WalletAddress.Transparent -> {
                        SendTransparentState(
                            recipientKind = transaction.transaction.recipientKind,
                            contact = transaction.contact?.let { stringRes(it.name) },
                            address = transaction.recipient.address,
                            transactionId = idLabel,
                            onTransactionIdClick = copyId,
                            onTransactionAddressClick = { onCopyToClipboard(transaction.recipient.address) },
                            fee = createFeeStringRes(transaction),
                            completedTimestamp = createTimestampStringRes(transaction),
                            isPending = isPending(transaction),
                            note = transaction.metadata.note?.let { stringRes(it) },
                        )
                    }

                    else -> {
                        SendShieldedState(
                            recipientKind = transaction.transaction.recipientKind,
                            contact = transaction.contact?.let { stringRes(it.name) },
                            address = address,
                            transactionId = idLabel,
                            onTransactionIdClick = copyId,
                            onTransactionAddressClick = address?.let { { onCopyToClipboard(it) } },
                            fee = createFeeStringRes(transaction),
                            completedTimestamp = createTimestampStringRes(transaction),
                            memo = memoState(transaction),
                            note = transaction.metadata.note?.let { stringRes(it) },
                            isPending = isPending(transaction)
                        )
                    }
                }
            }

            is ReceiveTransaction -> {
                if (!transaction.needsReceivedMemoSection()) {
                    ReceiveTransparentState(
                        transactionId = idLabel,
                        onTransactionIdClick = copyId,
                        completedTimestamp = createTimestampStringRes(transaction),
                        note = transaction.metadata.note?.let { stringRes(it) },
                        isPending = isPending(transaction)
                    )
                } else {
                    ReceiveShieldedState(
                        transactionId = idLabel,
                        onTransactionIdClick = copyId,
                        completedTimestamp = createTimestampStringRes(transaction),
                        memo = memoState(transaction),
                        note = transaction.metadata.note?.let { stringRes(it) },
                        isPending = isPending(transaction)
                    )
                }
            }

            is ShieldTransaction -> {
                ShieldingState(
                    transactionId = idLabel,
                    onTransactionIdClick = copyId,
                    completedTimestamp = createTimestampStringRes(transaction),
                    fee = createFeeStringRes(transaction),
                    note = transaction.metadata.note?.let { stringRes(it) },
                    isPending = isPending(transaction)
                )
            }
        }
    }

    private fun createFeeStringRes(data: DetailedTransactionData): StringResource =
        data.transaction.fee?.let { stringRes(it) } ?: stringRes(R.string.transaction_detail_fee_unavailable)

    private fun createTimestampStringRes(data: DetailedTransactionData) =
        mapper.createLocalTransactionTiming(data.transaction)

    // Ordinary rows use this flag to label the missing timestamp as a status.
    private fun isPending(data: DetailedTransactionData) = data.transaction.timestamp == null

    private fun expandedDiagnostics(data: DetailedTransactionData, swap: SwapQuoteStatusData): ButtonState? {
        val live = swap.status
        val saved = data.metadata.swapMetadata?.takeIf {
            it.depositAddress == data.transaction.recipient &&
                (live == null || live.depositAddress.address == it.depositAddress)
        } ?: return null
        return getSwapMessage.savedButton(saved.status, live, saved.payoutUnconfirmed) {
            onContactSupport(data, saved.depositAddress)
        }
    }

    private fun createErrorFooter(data: DetailedTransactionData): ErrorFooter? =
        mapper.createTransactionDetailErrorFooter(data.swap?.error)

    private fun DetailedTransactionData.offlineDeposit() =
        swap?.offlineDeposit(transaction.recipient, metadata.swapMetadata)

    private fun DetailedTransactionData.savedWarning() = metadata.swapMetadata?.let {
        it.depositAddress == transaction.recipient && it.payoutUnconfirmed
    } == true

    private fun DetailedTransactionData.canRefreshSwap() =
        offlineDeposit() != null || getSwapMessage.canRefreshReport(swap?.status, savedWarning()) ||
            swap?.hasIdleRefund(transaction.recipient) == true

    private fun createPrimaryButtonState(data: DetailedTransactionData): ButtonState? {
        if (data.canRefreshSwap()) {
            return ButtonState(
                text = stringRes(R.string.private_refresh_swap),
                onClick = { data.reloadHandle.requestReload() },
            )
        }
        val supportButton = liveDiagnostics(data)
        return when {
            supportButton != null -> {
                supportButton
            }

            data.swap?.error != null && data.swap.status == null -> {
                mapper.createTransactionDetailErrorButtonState(
                    error = data.swap.error,
                    reloadHandle = data.reloadHandle
                )
            }

            data.swap != null || data.metadata.swapMetadata != null || !data.contactLoaded -> {
                null
            }

            data.contact == null -> {
                if (data.transaction is SendTransaction &&
                    data.transaction.recipientKind == RecipientKind.PAYMENT &&
                    !data.recipient?.address.isNullOrBlank()
                ) {
                    ButtonState(
                        text = stringRes(R.string.transactionHistory_saveAddress),
                        onClick = { onSaveAddressClick(data) }
                    )
                } else {
                    null
                }
            }

            else -> repeatAction(data)
        }
    }

    private fun repeatAction(data: DetailedTransactionData): ButtonState? =
        when {
            data.canSendAgain -> ButtonState(
                text = stringRes(R.string.transactionHistory_sendAgain),
                onClick = { onSendAgainClick(data) }
            )

            data.recipient is WalletAddress.Transparent && data.repeatCandidate && data.transaction.memoCount == 0 ->
                memoState(data).onRetry?.let {
                    ButtonState(text = stringRes(R.string.transaction_retry_details), onClick = it)
                }

            else -> null
        }

    private fun liveDiagnostics(data: DetailedTransactionData): ButtonState? {
        val report = data.swap?.status?.takeIf { it.depositAddress.address == data.transaction.recipient }
            ?: return null
        return getSwapMessage.getButton(report) { onContactSupport(data, report.depositAddress.address) }
    }

    private fun onContactSupport(data: DetailedTransactionData, depositAddress: String) {
        if (data.transaction.recipient != depositAddress) return
        val (entry, current) = captureDetailVisit?.invoke() ?: return
        val active = { current() && viewModelScope.isActive && transaction.value === data }
        navigationRouter.navigateFromVisit(entry, active) {
            NavigationCommand.Forward(listOf(SwapSupportArgs(depositAddress)))
        }
    }

    private fun createSecondaryButtonState(transaction: DetailedTransactionData): ButtonState? {
        fun createAddNoteButtonState(): ButtonState? {
            val owner = transaction.metadata.noteOwner?.takeIf {
                it.accountUuid == transaction.transaction.accountUuid
            } ?: return null
            val route = TransactionNote(
                transactionDetailArgs.transactionId,
                owner.accountUuid.toStorageKeyId(),
                owner.token,
            )
            return ButtonState(
                text =
                    if (transaction.metadata.note != null) {
                        stringRes(R.string.transaction_detail_edit_note)
                    } else {
                        stringRes(R.string.annotation_addArticle)
                    },
                onClick = {
                    val current = this.transaction.value
                    if (current != null && current.metadata.noteOwner == owner &&
                        current.transaction.accountUuid == owner.accountUuid
                    ) {
                        navigationRouter.forward(route)
                    }
                }
            )
        }

        return when {
            transaction.swap != null &&
                transaction.swap.error == null &&
                transaction.swap.status?.status == SUCCESS
            -> createAddNoteButtonState()

            transaction.swap != null -> null

            else -> createAddNoteButtonState()
        }
    }

    private fun onSaveAddressClick(transaction: DetailedTransactionData) {
        val address = transaction.recipient?.address?.takeIf { it.isNotBlank() } ?: return
        val (entry, current) = captureDetailVisit?.invoke() ?: return
        navigationRouter.navigateFromVisit(entry, { current() && this.transaction.value === transaction }) {
            NavigationCommand.Forward(listOf(AddZashiABContactArgs(address)))
        }
    }

    internal var captureDetailVisit: HistoryVisit? = null

    private fun onSendAgainClick(transaction: DetailedTransactionData) {
        val (entry, current) = captureDetailVisit?.invoke() ?: return
        viewModelScope.launch {
            sendTransactionAgain(transaction, entry) {
                current() && this@TransactionDetailVM.transaction.value === transaction
            }
        }
    }

    @Suppress("CyclomaticComplexMethod", "NestedBlockDepth")
    private fun createTransactionHeaderState(
        data: DetailedTransactionData,
        info: TransactionDetailInfoState
    ): TransactionDetailHeaderState =
        TransactionDetailHeaderState(
            title =
                data.transaction.rejection?.takeIf { data.metadata.swapMetadata == null }?.failureTitle()
                ?: when (val transaction = data.transaction) {
                    is ReceiveTransaction.Success -> {
                        stringRes(R.string.transaction_received)
                    }

                    is ReceiveTransaction.Pending -> {
                        stringRes(R.string.transaction_receiving)
                    }

                    is ReceiveTransaction.Failed -> {
                        stringRes(R.string.transaction_history_receiving_failed)
                    }

                    is ShieldTransaction.Success -> {
                        stringRes(R.string.transaction_shieldedFunds)
                    }

                    is ShieldTransaction.Pending -> {
                        stringRes(R.string.transaction_shieldingFunds)
                    }

                    is ShieldTransaction.Failed -> {
                        stringRes(R.string.transaction_failedShieldedFunds)
                    }

                    is SendTransaction -> {
                        if (data.metadata.swapMetadata == null) {
                            when (transaction.overview.zip318Kind) {
                                Zip318Kind.PREPARATION -> {
                                    when (transaction) {
                                        is SendTransaction.Success -> stringRes(R.string.transaction_noteSplit)
                                        is SendTransaction.Pending -> stringRes(R.string.transaction_noteSplitting)
                                        is SendTransaction.Failed -> stringRes(R.string.transaction_noteSplitFailed)
                                    }
                                }

                                Zip318Kind.TRANSFER -> {
                                    when (transaction) {
                                        is SendTransaction.Success -> stringRes(R.string.transaction_migrated)
                                        is SendTransaction.Pending -> stringRes(R.string.transaction_migrating)
                                        is SendTransaction.Failed -> stringRes(R.string.transaction_migrationFailed)
                                    }
                                }

                                Zip318Kind.NOT_CLASSIFIED, Zip318Kind.NONCONFORMING -> {
                                    when (transaction) {
                                        is SendTransaction.Success -> {
                                            stringRes(R.string.transaction_sent)
                                        }

                                        is SendTransaction.Pending -> {
                                            stringRes(R.string.transaction_sending)
                                        }

                                        is SendTransaction.Failed -> {
                                            stringRes(R.string.transaction_history_sending_failed)
                                        }
                                    }
                                }
                            }
                        } else {
                            val swapStatus =
                                data.metadata.swapMetadata.outgoingStatus(transaction, data.swap?.status?.status)
                            when (data.metadata.swapMetadata.mode) {
                                EXACT_INPUT -> {
                                    when (swapStatus) {
                                        PROCESSING,
                                        PENDING -> stringRes(R.string.swapStatus_swapping)

                                        INCOMPLETE_DEPOSIT -> stringRes(R.string.swapStatus_swapIncomplete)

                                        SUCCESS -> stringRes(R.string.swapStatus_swapped)

                                        REFUNDED -> stringRes(R.string.private_original_payment)

                                        FAILED -> stringRes(R.string.swapStatus_swapFailed)

                                        EXPIRED -> stringRes(R.string.swapAndPay_expiredTitle)
                                    }
                                }

                                EXACT_OUTPUT -> {
                                    when (swapStatus) {
                                        PROCESSING,
                                        PENDING -> (info as? SendSwapState)?.pendingLabel
                                            ?: stringRes(R.string.swapStatus_paying)

                                        INCOMPLETE_DEPOSIT -> stringRes(R.string.swapStatus_paymentIncomplete)

                                        SUCCESS -> stringRes(R.string.swapStatus_paid)

                                        REFUNDED -> stringRes(R.string.private_original_payment)

                                        FAILED -> stringRes(R.string.swapStatus_paymentFailed)

                                        EXPIRED -> stringRes(R.string.swapStatus_paymentExpired)
                                    }
                                }

                                FLEX_INPUT -> {
                                    throw UnsupportedOperationException("FLEX_INPUT not supported")
                                }
                            }
                        }
                    }
                },
            amount =
                stringRes(data.transaction.amount, HIDDEN),
            icons =
                when (info) {
                    is ReceiveShieldedState,
                    is ReceiveTransparentState -> {
                        listOf(
                            imageRes(co.electriccoin.zcash.ui.design.R.drawable.ic_token_zec),
                            imageRes(R.drawable.ic_transaction_received)
                        )
                    }

                    is SendSwapState -> {
                        listOf(
                            data.metadata.swapMetadata
                                ?.origin
                                ?.tokenIcon ?: loadingImageRes(),
                            when (data.metadata.swapMetadata?.mode) {
                                FLEX_INPUT -> throw UnsupportedOperationException("FLEX_INPUT not supported")
                                EXACT_INPUT -> imageRes(R.drawable.ic_transaction_sent)
                                EXACT_OUTPUT -> imageRes(
                                    when (info.status) {
                                        SUCCESS -> R.drawable.ic_transaction_paid
                                        FAILED, EXPIRED, REFUNDED -> R.drawable.ic_transaction_pay_failed
                                        else -> R.drawable.ic_transaction_paying
                                    }
                                )
                                null -> imageRes(R.drawable.ic_transaction_sent)
                            },
                            data.metadata.swapMetadata
                                ?.destination
                                ?.tokenIcon ?: loadingImageRes()
                        )
                    }

                    is SendShieldedState,
                    is SendTransparentState -> {
                        listOf(
                            imageRes(co.electriccoin.zcash.ui.design.R.drawable.ic_token_zec),
                            imageRes(
                                when (data.transaction.overview.zip318Kind) {
                                    Zip318Kind.PREPARATION,
                                    Zip318Kind.TRANSFER -> R.drawable.ic_transaction_migration

                                    Zip318Kind.NOT_CLASSIFIED,
                                    Zip318Kind.NONCONFORMING -> R.drawable.ic_transaction_sent
                                }
                            )
                        )
                    }

                    is ShieldingState -> {
                        listOf(
                            imageRes(co.electriccoin.zcash.ui.design.R.drawable.ic_token_zec),
                            imageRes(R.drawable.ic_transaction_shielded),
                        )
                    }
                },
        )

    private fun onBack() = navigationRouter.back()

    private fun onBookmarkClick(owner: TransactionNoteOwner) =
        viewModelScope.launch {
            if (transaction.value?.metadata?.noteOwner == owner) {
                flipTransactionBookmark(transactionDetailArgs.transactionId, owner)
            }
        }
}

// A batch lookup can fail independently of the memo read. Missing outputs do not prove a public receipt.
private fun DetailedTransactionData.needsReceivedMemoSection(): Boolean {
    val outputs = transaction.transactionOutputs
    if (outputs.isNotEmpty()) return outputs.any { it.pool.isShieldedPool }
    return transaction.memoCount > 0 || !memos.isNullOrEmpty() || memoRetry != null
}

private const val DETAIL_WAIT_MS = 15_000L
private const val ZEC_DECIMAL_PLACES = 8
