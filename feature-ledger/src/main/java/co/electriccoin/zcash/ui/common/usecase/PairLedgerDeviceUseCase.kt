package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.ledger.LedgerAccountPairing
import cash.z.ecc.android.sdk.ledger.LedgerBluetoothDevice
import cash.z.ecc.android.sdk.model.Zip32AccountIndex
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.LedgerDeviceDataSource
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.provider.LedgerAccountBindingProvider
import co.electriccoin.zcash.ui.common.provider.WalletEnrollmentAccess
import co.electriccoin.zcash.ui.common.provider.WalletEnrollmentToken
import co.electriccoin.zcash.ui.common.repository.LedgerPairingRepository
import co.electriccoin.zcash.ui.common.repository.LedgerRepairTarget
import co.electriccoin.zcash.ui.common.repository.LedgerRepairTargetRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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
    private val walletEnrollment: WalletEnrollmentAccess,
) {
    private val bindingMutex = Mutex()

    @Suppress("TooGenericExceptionCaught")
    suspend operator fun invoke(
        device: LedgerBluetoothDevice,
        zip32AccountIndex: Zip32AccountIndex,
        canContinue: () -> Boolean = { true },
    ): PairLedgerDeviceResult {
        val target = ledgerRepairTargetRepository.current()
        val owner = (target?.owner ?: walletEnrollment.capture())?.takeIf(walletEnrollment::permits)
            ?: return PairLedgerDeviceResult.Superseded
        val ownsTarget = { ledgerRepairTargetRepository.current() === target && walletEnrollment.permits(owner) }
        val ownsAttempt = { canContinue() && ownsTarget() }
        val result = try {
            if (ownsAttempt()) {
                pairForTarget(device, zip32AccountIndex, target, owner, ownsAttempt)
            } else {
                PairLedgerDeviceResult.Superseded
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            if (ownsAttempt()) throw e
            PairLedgerDeviceResult.Superseded
        }
        val wasInterrupted = result == PairLedgerDeviceResult.Superseded && !canContinue()
        return if (wasInterrupted && ownsTarget()) PairLedgerDeviceResult.Interrupted(ownsTarget) else result
    }

    private suspend fun pairForTarget(
        device: LedgerBluetoothDevice,
        zip32AccountIndex: Zip32AccountIndex,
        target: LedgerRepairTarget?,
        owner: WalletEnrollmentToken,
        ownsAttempt: () -> Boolean,
    ): PairLedgerDeviceResult {
        val pairing = ledgerDeviceDataSource.pair(device, zip32AccountIndex)
        if (!ownsAttempt()) return PairLedgerDeviceResult.Superseded
        val ledgerAccounts = accountDataSource.getAllAccounts().filterIsInstance<LedgerAccount>()
        val existing = ledgerAccounts.firstOrNull { account -> account.sdkAccount.ufvk == pairing.ufvk.encoding }
        return when {
            target != null && existing != null && existing.sdkAccount.accountUuid == target.accountUuid ->
                rebind(existing, pairing, target, owner, ownsAttempt)
            target == null && existing != null && !existing.isBound ->
                rebind(existing, pairing, null, owner, ownsAttempt)
            else -> stagePairing(target, owner, pairing, ledgerAccounts, existing, ownsAttempt)
        }
    }

    private suspend fun stagePairing(
        target: LedgerRepairTarget?,
        owner: WalletEnrollmentToken,
        pairing: LedgerAccountPairing,
        ledgerAccounts: List<LedgerAccount>,
        existing: LedgerAccount?,
        ownsAttempt: () -> Boolean,
    ): PairLedgerDeviceResult = walletEnrollment.stage(owner) {
        when {
            !ownsAttempt() -> PairLedgerDeviceResult.Superseded
            target == null && ledgerAccounts.isEmpty() -> {
                ledgerPairingRepository.set(pairing, owner)
                PairLedgerDeviceResult.Paired
            }
            else -> {
                ledgerPairingRepository.clear()
                if (target == null && existing != null) {
                    PairLedgerDeviceResult.AlreadyAdded(existing)
                } else {
                    PairLedgerDeviceResult.WrongLedger
                }
            }
        }
    } ?: PairLedgerDeviceResult.Superseded

    private suspend fun rebind(
        existing: LedgerAccount,
        pairing: LedgerAccountPairing,
        target: LedgerRepairTarget?,
        owner: WalletEnrollmentToken,
        ownsAttempt: () -> Boolean,
    ): PairLedgerDeviceResult = bindingMutex.withLock {
        val uuid = existing.sdkAccount.accountUuid
        walletEnrollment.complete(owner) { synchronizer ->
            if (!ownsAttempt() || synchronizer.getAccounts().none { it.accountUuid == uuid }) {
                return@complete null
            }
            walletEnrollment.write(owner) {
                if (!ownsAttempt()) return@write null
                val saved = ledgerAccountBindingProvider.saveIfAllowed(
                    accountUuid = uuid,
                    deviceIdentityEncoding = pairing.binding.deviceIdentity.encoding,
                    zip32AccountIndex = pairing.binding.zip32AccountIndex.index,
                    canCommit = ownsAttempt,
                )
                val stillOwnsReceipt =
                    walletEnrollment.permits(owner) && ledgerRepairTargetRepository.current() === target
                val canAcknowledge = saved && stillOwnsReceipt
                if (canAcknowledge && (target == null || ledgerRepairTargetRepository.clear(target))) {
                    ledgerPairingRepository.clear()
                    PairLedgerDeviceResult.Rebound(existing)
                } else {
                    null
                }
            }
        } ?: PairLedgerDeviceResult.Superseded
    }
}

sealed interface PairLedgerDeviceResult {
    data object Paired : PairLedgerDeviceResult

    data object Superseded : PairLedgerDeviceResult

    data class Interrupted(val permitsRetry: () -> Boolean) : PairLedgerDeviceResult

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
