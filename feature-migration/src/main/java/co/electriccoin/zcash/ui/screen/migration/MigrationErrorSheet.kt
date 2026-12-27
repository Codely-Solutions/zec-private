package co.electriccoin.zcash.ui.screen.migration

import co.electriccoin.zcash.ui.common.model.LceContent
import co.electriccoin.zcash.ui.common.model.LceError
import co.electriccoin.zcash.ui.common.usecase.MigrationWalletWrites
import co.electriccoin.zcash.ui.common.usecase.MigrationWriteOwner

/** A price or balance update must not replace a visible error and cancel the user's support request. */
internal class MigrationErrorSheet(private val writes: MigrationWalletWrites) {
    private var previous: LceContent.Error? = null
    private var owner: MigrationWriteOwner? = null
    private var sheet: LceError? = null

    fun render(
        error: LceContent.Error?,
        create: (LceContent.Error) -> LceError,
    ): LceError? {
        val current = error?.let { writes.captureSelected() }
        if (error !== previous || current != owner) {
            sheet = error?.let(create)
            previous = error
            owner = current
        }
        return sheet
    }
}
