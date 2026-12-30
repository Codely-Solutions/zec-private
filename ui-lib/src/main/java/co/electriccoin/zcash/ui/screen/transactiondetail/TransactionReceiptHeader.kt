package co.electriccoin.zcash.ui.screen.transactiondetail

import cash.z.ecc.android.sdk.model.Zip318Kind
import co.electriccoin.zcash.ui.R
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
import co.electriccoin.zcash.ui.common.repository.ReceiveTransaction
import co.electriccoin.zcash.ui.common.repository.SendTransaction
import co.electriccoin.zcash.ui.common.repository.ShieldTransaction
import co.electriccoin.zcash.ui.common.usecase.DetailedTransactionData
import co.electriccoin.zcash.ui.design.util.TickerLocation.HIDDEN
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.design.util.loadingImageRes
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.transactiondetail.info.ReceiveShieldedState
import co.electriccoin.zcash.ui.screen.transactiondetail.info.ReceiveTransparentState
import co.electriccoin.zcash.ui.screen.transactiondetail.info.SendShieldedState
import co.electriccoin.zcash.ui.screen.transactiondetail.info.SendSwapState
import co.electriccoin.zcash.ui.screen.transactiondetail.info.SendTransparentState
import co.electriccoin.zcash.ui.screen.transactiondetail.info.ShieldingState
import co.electriccoin.zcash.ui.screen.transactiondetail.info.TransactionDetailInfoState

@Suppress("CyclomaticComplexMethod", "NestedBlockDepth")
internal fun createTransactionHeaderState(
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
