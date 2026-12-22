package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.screen.scan.ScanGenericAddressArgs
import java.math.BigDecimal

class NavigateToScanGenericAddressUseCase(navigationRouter: NavigationRouter) {
    internal val requests = PickerRequests<ScanResult>(navigationRouter)

    suspend operator fun invoke(): ScanResult? = open(null)

    internal suspend fun openContact(route: (ScanResult) -> Any) {
        open(route)
    }

    private suspend fun open(route: ((ScanResult) -> Any)?): ScanResult? {
        val args = ScanGenericAddressArgs()
        return requests.open(args.requestId, args, route)
    }

    fun onScanCancelled(args: ScanGenericAddressArgs) = requests.finish(args.requestId, null)

    internal fun onScanRedirected(args: ScanGenericAddressArgs, route: () -> Any) =
        requests.complete(args.requestId, null, route)

    fun onScanned(
        address: String,
        amount: BigDecimal?,
        args: ScanGenericAddressArgs,
        rawInput: String? = null
    ) = requests.complete(args.requestId, ScanResult(address, amount, rawInput))
}

data class ScanResult(
    val address: String,
    val amount: BigDecimal?,
    val rawInput: String? = null
)
