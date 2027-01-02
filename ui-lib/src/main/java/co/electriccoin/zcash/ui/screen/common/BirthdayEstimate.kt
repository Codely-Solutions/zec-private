package co.electriccoin.zcash.ui.screen.common

import android.app.Application
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.toRoute
import cash.z.ecc.android.sdk.SdkSynchronizer
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.MutableLce
import co.electriccoin.zcash.ui.common.model.VersionInfo
import co.electriccoin.zcash.ui.common.model.guardLoading
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.time.YearMonth

// The wheel can move during estimation, while retry is visible or before navigation is delivered.
internal inline fun <reified Picker : Any> MutableLce<Unit>.estimateBirthday(
    application: Application,
    router: NavigationRouter,
    picker: Picker,
    month: YearMonth,
    crossinline stillSelected: () -> Boolean,
    crossinline destination: (Long) -> Any,
) = guardLoading {
    if (!stillSelected()) return@guardLoading
    execute {
        if (!stillSelected()) return@execute
        val height = SdkSynchronizer.estimateBirthdayHeight(
            context = application,
            date = month.recoveryStart(),
            network = VersionInfo.NETWORK,
        )
        currentCoroutineContext().ensureActive()
        if (!stillSelected()) return@execute
        router.custom { current ->
            if (current?.destination?.hasRoute<Picker>() == true &&
                current.toRoute<Picker>() == picker && stillSelected()
            ) {
                NavigationCommand.Forward(listOf(destination(height.value)))
            } else {
                null
            }
        }
    }
}
