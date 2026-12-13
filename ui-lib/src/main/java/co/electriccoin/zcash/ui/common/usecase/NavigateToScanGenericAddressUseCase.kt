package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.activeVisit
import co.electriccoin.zcash.ui.captureForegroundAction
import co.electriccoin.zcash.ui.commitFrom
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.isAtEntry
import co.electriccoin.zcash.ui.retainsVisit
import co.electriccoin.zcash.ui.screen.scan.ScanGenericAddressArgs
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import java.math.BigDecimal
import kotlin.time.Duration.Companion.seconds

class NavigateToScanGenericAddressUseCase(
    private val navigationRouter: NavigationRouter,
    private val appAccess: AppAccessSession,
) {
    private val pipeline = MutableSharedFlow<ScanAddressPipelineResult>()
    private val ownedRequests = MutableStateFlow<Map<String, Channel<ScanAddressPipelineResult.Scanned>>>(emptyMap())

    internal fun observeOwnership(args: ScanGenericAddressArgs) = ownedRequests.map { args.requestId in it }
    internal fun owns(args: ScanGenericAddressArgs) = args.requestId in ownedRequests.value

    suspend operator fun invoke(): ScanResult? {
        val args = ScanGenericAddressArgs()
        val result = pipeline.onSubscription { navigationRouter.forward(args) }
            .first { it.args.requestId == args.requestId }
        return when (result) {
            is ScanAddressPipelineResult.Cancelled -> null
            is ScanAddressPipelineResult.Scanned -> ScanResult(
                address = result.address,
                amount = result.amount,
                rawInput = result.rawInput
            )
        }
    }

    internal suspend fun scanFrom(
        sourceEntryId: String,
        ownsVisit: (() -> Boolean)? = navigationRouter.captureForegroundAction(sourceEntryId),
        onAccepted: (ScanResult) -> NavigationCommand = { NavigationCommand.Back },
    ): ScanResult? {
        val canOpen = ownsVisit?.takeIf { it() } ?: return null
        val permits = appAccess.captureCurrentGrant()
        if (!permits()) return null
        val args = ScanGenericAddressArgs()
        val scans = Channel<ScanAddressPipelineResult.Scanned>(capacity = 1)
        ownedRequests.update { it + (args.requestId to scans) }
        return try {
            val active = navigationRouter.commitFrom(sourceEntryId, { canOpen() && permits() }) {
                NavigationCommand.Forward(listOf(args))
            }
            val scanner = navigationRouter.activeVisit().value
            if (active && scanner?.genericScanRequestId == args.requestId) {
                acceptFromScanner(scanner, scans, permits, onAccepted)
            } else {
                null
            }
        } finally {
            ownedRequests.update { it - args.requestId }
            scans.close()
            scans.tryReceive().getOrNull()?.acknowledge?.complete(false)
        }
    }

    private suspend fun acceptFromScanner(
        scanner: ActiveNavigationEntry,
        scans: Channel<ScanAddressPipelineResult.Scanned>,
        permits: () -> Boolean,
        onAccepted: (ScanResult) -> NavigationCommand,
    ): ScanResult? = coroutineScope {
        val ownsRequest = { permits() && navigationRouter.retainsVisit(scanner) }
        val left = async {
            merge(navigationRouter.activeVisit().map { Unit }, appAccess.grantChanges()).first { !ownsRequest() }
        }
        try {
            var accepted: ScanResult? = null
            while (accepted == null && ownsRequest()) {
                val event = select<ScanAddressPipelineResult.Scanned?> {
                    scans.onReceive { it }
                    left.onAwait { null }
                } ?: break
                val result = ScanResult(event.address, event.amount, event.rawInput)
                val delivered = event.sourceEntryId == scanner.id &&
                    navigationRouter.commitFrom(scanner.id, isStillAllowed = { ownsRequest() && event.canDeliver() }) {
                        onAccepted(result)
                    }
                event.acknowledge?.complete(delivered)
                accepted = result.takeIf { delivered }
            }
            accepted
        } finally {
            left.cancel()
        }
    }

    suspend fun onScanCancelled(
        args: ScanGenericAddressArgs,
        sourceEntryId: String? = null,
        ownsVisit: (() -> Boolean)? = navigationRouter.captureForegroundAction(sourceEntryId),
    ) {
        if (sourceEntryId != null) {
            val canClose = ownsVisit ?: return
            navigationRouter.commitFrom(sourceEntryId, canClose) { NavigationCommand.Back }
            return
        }
        pipeline.emit(ScanAddressPipelineResult.Cancelled(args))
        navigationRouter.back()
    }

    /**
     * Resolves the pending scan as cancelled without navigating, for a scan that opened a different flow instead
     * (e.g. a gift card link), which takes care of navigation itself.
     */
    suspend fun onScanRedirected(args: ScanGenericAddressArgs) {
        pipeline.emit(ScanAddressPipelineResult.Cancelled(args))
    }

    suspend fun onScanned(
        address: String,
        amount: BigDecimal?,
        args: ScanGenericAddressArgs,
        rawInput: String? = null,
        sourceEntryId: String? = null,
        canDeliver: () -> Boolean = { true },
    ): Boolean {
        if (sourceEntryId == null) {
            val admitted = canDeliver()
            if (admitted) pipeline.emit(ScanAddressPipelineResult.Scanned(address, amount, args, rawInput))
            return admitted
        }
        val request = ownedRequests.value[args.requestId]
        return withTimeoutOrNull(3.seconds) {
            val pending = currentCoroutineContext().job
            val acknowledged = CompletableDeferred<Boolean>()
            val scanned = ScanAddressPipelineResult.Scanned(
                address, amount, args, rawInput, sourceEntryId, acknowledged,
                canDeliver = { pending.isActive && canDeliver() },
            )
            navigationRouter.isAtEntry(sourceEntryId) && canDeliver() && request?.trySend(scanned)?.isSuccess == true &&
                acknowledged.await()
        } == true
    }
}

private sealed interface ScanAddressPipelineResult {
    val args: ScanGenericAddressArgs

    data class Cancelled(
        override val args: ScanGenericAddressArgs
    ) : ScanAddressPipelineResult

    data class Scanned(
        val address: String,
        val amount: BigDecimal?,
        override val args: ScanGenericAddressArgs,
        val rawInput: String? = null,
        val sourceEntryId: String? = null,
        val acknowledge: CompletableDeferred<Boolean>? = null,
        val canDeliver: () -> Boolean = { true },
    ) : ScanAddressPipelineResult
}

data class ScanResult(
    val address: String,
    val amount: BigDecimal?,
    val rawInput: String? = null
)
