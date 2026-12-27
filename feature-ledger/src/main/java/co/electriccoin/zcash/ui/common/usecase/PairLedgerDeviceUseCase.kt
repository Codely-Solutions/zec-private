package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.ledger.LedgerAccountPairing
import cash.z.ecc.android.sdk.ledger.LedgerBluetoothDevice
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import cash.z.ecc.android.sdk.model.Zip32AccountIndex
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.LedgerDeviceDataSource
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.provider.LedgerAccountBindingProvider
import co.electriccoin.zcash.ui.common.repository.LedgerPairingRepository
import co.electriccoin.zcash.ui.common.repository.LedgerRepairTargetRepository

/**
 * Pairs the ZIP 32 account the user chose on the device and stashes the result for the birthday
 * screens that follow. Returns the account the wallet already holds for that viewing key instead,
 * if any — the caller then shows the "Account Already Added" sheet rather than importing a
 * duplicate. An account the wallet holds without a Ledger binding gets the new pairing's binding
 * stored instead, so it can be signed for again.
 *
 * When the flow pairs an account again ([LedgerRepairTargetRepository] holds its UUID), the pairing
 * is stored with that account whatever binding it had, since the one it had may be unusable, and a
 * Ledger that exports any other viewing key is the wrong Ledger. The wallet holds one Ledger account
 * at most, so a viewing key no Ledger account has while another one exists is the wrong Ledger too;
 * nothing is stashed for import either way.
 */
class PairLedgerDeviceUseCase(
    private val ledgerDeviceDataSource: LedgerDeviceDataSource,
    private val ledgerPairingRepository: LedgerPairingRepository,
    private val ledgerRepairTargetRepository: LedgerRepairTargetRepository,
    private val accountDataSource: AccountDataSource,
    private val ledgerAccountBindingProvider: LedgerAccountBindingProvider,
) {
    suspend operator fun invoke(
        device: LedgerBluetoothDevice,
        zip32AccountIndex: Zip32AccountIndex,
    ): PairLedgerDeviceResult {
        val request = ledgerRepairTargetRepository.current()
        val pairing = ledgerDeviceDataSource.pair(device, zip32AccountIndex)
        val ledgerAccounts = accountDataSource.getAllAccounts().filterIsInstance<LedgerAccount>()
        val existing = ledgerAccounts.firstOrNull { account -> account.sdkAccount.ufvk == pairing.ufvk.encoding }
        currentCoroutineContext().ensureActive()
        check(ledgerRepairTargetRepository.current() === request) { "Pairing request changed" }
        return when {
            request.accountUuid != null -> {
                repair(request, existing, pairing)
            }

            existing == null && ledgerAccounts.isNotEmpty() -> {
                ledgerPairingRepository.clear()
                PairLedgerDeviceResult.WrongLedger
            }

            existing == null -> {
                PairLedgerDeviceResult.Paired(ledgerPairingRepository.set(pairing))
            }

            existing.isBound -> {
                ledgerPairingRepository.clear()
                PairLedgerDeviceResult.AlreadyAdded(existing)
            }

            else -> {
                rebind(existing, pairing, request)
            }
        }
    }

    private suspend fun repair(
        request: LedgerRepairTargetRepository.Request,
        existing: LedgerAccount?,
        pairing: LedgerAccountPairing,
    ): PairLedgerDeviceResult =
        if (existing != null && existing.sdkAccount.accountUuid == request.accountUuid) {
            rebind(existing, pairing, request)
        } else {
            ledgerPairingRepository.clear()
            PairLedgerDeviceResult.WrongLedger
        }

    private suspend fun rebind(
        existing: LedgerAccount,
        pairing: LedgerAccountPairing,
        request: LedgerRepairTargetRepository.Request,
    ): PairLedgerDeviceResult {
        ledgerPairingRepository.clear()
        val attempt = currentCoroutineContext()
        val saved = ledgerAccountBindingProvider.saveIfAllowed(
            accountUuid = existing.sdkAccount.accountUuid,
            deviceIdentityEncoding = pairing.binding.deviceIdentity.encoding,
            zip32AccountIndex = pairing.binding.zip32AccountIndex.index,
        ) { attempt.isActive && ledgerRepairTargetRepository.current() === request }
        attempt.ensureActive()
        check(saved && ledgerRepairTargetRepository.finish(request)) { "Pairing request changed" }
        return PairLedgerDeviceResult.Rebound(existing)
    }
}

sealed interface PairLedgerDeviceResult {
    data class Paired(val pairingId: String) : PairLedgerDeviceResult

    data class AlreadyAdded(
        val account: WalletAccount
    ) : PairLedgerDeviceResult

    /**
     * The pairing's binding is now stored with an account the wallet already held: one without a
     * Ledger binding, or the account being paired again.
     */
    data class Rebound(
        val account: WalletAccount
    ) : PairLedgerDeviceResult

    /**
     * The Ledger exported a viewing key other than the account being paired again, or a second
     * Ledger's while the wallet already holds one. Nothing was stored or stashed.
     */
    data object WrongLedger : PairLedgerDeviceResult
}
