package co.electriccoin.zcash.viewingkey

import cash.z.ecc.android.sdk.model.BlockHeight
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.repository.PendingViewOnlyImport
import co.electriccoin.zcash.ui.common.repository.ViewOnlyPendingImportRepositoryImpl
import co.electriccoin.zcash.ui.screen.viewingkey.name.NameVKArgs
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.Test

class ViewOnlyBirthdayRetryTest {
    @Test
    fun theSameBirthdayCanBeConfirmedAfterBackingOutOfName() {
        val repository = ViewOnlyPendingImportRepositoryImpl().apply {
            set(PendingViewOnlyImport(ufvk = "fixture", name = ""))
        }
        val navigation = mockk<NavigationRouter>(relaxed = true)
        val importer = ViewOnlyAccountImporterImpl(repository, navigation, mockk())
        val birthday = BlockHeight.new(2_000_000L)

        importer.continueWithBirthday(birthday, null)
        navigation.back()
        importer.continueWithBirthday(birthday, null)

        verify(exactly = 2) { navigation.forward(NameVKArgs) }
    }
}
