package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.exception.InitializeException
import cash.z.ecc.android.sdk.model.BlockHeight
import co.electriccoin.zcash.ui.EnrollmentReturn
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.LedgerPairingMissingException
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.repository.LedgerPairingRepository
import co.electriccoin.zcash.ui.screen.connectledger.connected.LedgerConnectedArgs
import co.electriccoin.zcash.ui.screen.keepopen.KeepOpenArgs
import co.electriccoin.zcash.ui.screen.keepopen.KeepOpenFlow

class CreateLedgerAccountUseCase(
    private val accountDataSource: AccountDataSource,
    private val ledgerPairingRepository: LedgerPairingRepository,
    private val synchronizerProvider: SynchronizerProvider,
    private val navigationRouter: NavigationRouter,
) {
    /**
     * @throws LedgerPairingMissingException if the pending pairing is gone — the flow was resumed
     *         after process death, and the device has to be paired again.
     * @throws InitializeException.ImportAccountCollisionException if the wallet already holds an
     *         account sharing a viewing key component with the paired one; trying again cannot
     *         succeed, and the pairing is kept, as for any other failed import.
     */
    @Throws(
        InitializeException.ImportAccountException::class,
        InitializeException.ImportAccountCollisionException::class,
    )
    suspend operator fun invoke(pairingId: String, birthday: BlockHeight? = null) {
        val pairing = ledgerPairingRepository.get(pairingId) ?: throw LedgerPairingMissingException()
        val result = EnrollmentReturn(navigationRouter)
        if (!result.isCurrent()) return
        val createdAccount = accountDataSource.importLedgerAccount(pairing, birthday)
        val success: Any = if (birthday != null) KeepOpenArgs(KeepOpenFlow.LEDGER) else LedgerConnectedArgs
        accountDataSource.finishHardwareImport(
            createdAccount,
            synchronizerProvider,
            result,
            success,
            ownsImport = { ledgerPairingRepository.get(pairingId) === pairing },
            retireImport = { ledgerPairingRepository.clearIfCurrent(pairingId) },
        )
    }
}
