package co.electriccoin.zcash.ui.common.appbar

import androidx.compose.ui.graphics.Color
import cash.z.ecc.android.sdk.model.AccountUuid
import cash.z.ecc.android.sdk.model.Zip32AccountIndex
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.preference.StandardPreferenceProvider
import co.electriccoin.zcash.preference.api.PreferenceProvider
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccount
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.model.metadata.MetadataV3
import co.electriccoin.zcash.ui.common.usecase.AccountIconFixtures
import co.electriccoin.zcash.ui.common.usecase.AccountIconFixtures.PICKED
import co.electriccoin.zcash.ui.common.usecase.EditAccountFixtures
import co.electriccoin.zcash.ui.common.usecase.GetWalletAccountsUseCase
import co.electriccoin.zcash.ui.common.viewonly.ViewOnlyContent
import co.electriccoin.zcash.ui.design.R
import co.electriccoin.zcash.ui.design.util.ImageResource
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.preference.StandardPreferenceKeys
import co.electriccoin.zcash.ui.screen.more.MoreArgs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain

/**
 * The top app bar shows the selected account as the account itself describes it - its avatar and
 * name - and only a view-only account adds the small label from the view-only feature above the
 * name. A view-only account is not a hardware wallet, so it never changes where the more button
 * leads. An account's stored colour reaches the bar's avatar, live.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ZashiTopAppBarVMTest {
    private val allMetadata = MutableStateFlow<Map<AccountUuid, MetadataV3>>(emptyMap())

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun spendableAccountsShowTheirOwnAvatarAndNameWithoutALabel() =
        runTest {
            val accounts = listOf(zodl(isSelected = true), keystone(isSelected = true), ledger(isSelected = true))
            val icons = listOf(R.drawable.ic_item_zashi, R.drawable.ic_item_keystone, R.drawable.ic_item_ledger)
            accounts.zip(icons).forEach { (account, icon) ->
                val bar = vm(listOf(account))
                collect(bar)
                val switch = assertNotNull(bar.state.value.accountSwitchState)
                assertEquals(imageRes(icon), switch.icon)
                assertEquals(account.name, switch.name)
                assertNull(switch.subtitle)
            }
        }

    @Test
    fun returningAfterTimeoutCannotReplayTheOriginalViewingAccount() =
        runTest {
            val original = listOf(zodl(isSelected = false), viewOnly(isSelected = true))
            val current = MutableStateFlow<List<WalletAccount>?>(original)
            val bar = vm(original, current = current)
            val collection = collect(bar)
            val switch = assertNotNull(bar.state.value.accountSwitchState)
            assertEquals(AccountIconFixtures.viewOnlyIcon(), switch.icon)
            assertEquals(stringRes("Savings"), switch.name)
            assertEquals(VIEW_ONLY_LABEL, switch.subtitle)

            val selected = zodl(isSelected = true)
            current.value = listOf(selected)
            assertEquals(selected.name, bar.state.value.accountSwitchState?.name)
            collection.cancel()
            advanceTimeBy(ANDROID_STATE_FLOW_TIMEOUT.inWholeMilliseconds + 1)
            runCurrent()
            assertNull(bar.state.value.accountSwitchState)
            assertFalse(bar.state.value.balanceVisibilityButton.isEnabled)
            collect(bar)
            assertEquals(selected.name, bar.state.value.accountSwitchState?.name)
        }

    @Test
    fun theSwitchOpensWalletsWhenOnlyUnselectedAccountsAreReady() =
        runTest {
            val router = mockk<NavigationRouter>(relaxed = true)
            val current = MutableStateFlow<List<WalletAccount>?>(null)
            val bar = vm(null, navigationRouter = router, current = current)
            collect(bar)
            assertNull(bar.state.value.accountSwitchState)
            current.value = listOf(zodl(isSelected = false))
            val switch = assertNotNull(bar.state.value.accountSwitchState)
            assertNull(switch.icon)
            assertNotNull(switch.onAccountTypeClick).invoke()
            verify(exactly = 1) { router.forward(co.electriccoin.zcash.ui.screen.accountlist.AccountListArgs) }
        }

    @Test
    fun viewOnlyAccountsOpenSettingsDirectly() =
        runTest {
            val navigationRouter = mockk<NavigationRouter>(relaxed = true)
            val vm =
                vm(
                    listOf(zodl(isSelected = false), viewOnly(isSelected = true)),
                    navigationRouter = navigationRouter,
                )

            collect(vm)
            val moreButton = vm.state.value.moreButton
            moreButton.onClick()
            verify(exactly = 1) { navigationRouter.forward(MoreArgs) }
        }

    @Test
    fun connectedHardwareWalletsOpenTheSameSettings() =
        runTest {
            val navigationRouter = mockk<NavigationRouter>(relaxed = true)
            val vm =
                vm(
                    listOf(zodl(isSelected = false), keystone(isSelected = true)),
                    navigationRouter = navigationRouter,
                )

            collect(vm)
            val moreButton = vm.state.value.moreButton
            moreButton.onClick()

            verify(exactly = 1) { navigationRouter.forward(MoreArgs) }
        }

    @Test
    fun aColoredViewOnlyAccountShowsItsColorOnTheBar() =
        runTest {
            val viewOnly = viewOnly(isSelected = true)
            allMetadata.value = mapOf(viewOnly.sdkAccount.accountUuid to AccountIconFixtures.metadata(Color(PICKED)))
            val vm = vm(listOf(zodl(isSelected = false), viewOnly))
            collect(vm)

            assertEquals(
                AccountIconFixtures.viewOnlyIcon(Color(PICKED)),
                assertNotNull(vm.state.value.accountSwitchState).icon
            )
        }

    @Test
    fun aColoredZodlAccountShowsItsMarkOnTheBar() =
        runTest {
            val zodl = zodl(isSelected = true)
            allMetadata.value = mapOf(zodl.sdkAccount.accountUuid to AccountIconFixtures.metadata(Color(PICKED)))
            val vm = vm(listOf(zodl))
            collect(vm)

            assertEquals(
                ImageResource.Layered(
                    background = Color(PICKED),
                    foreground = ImageResource.ByDrawable(R.drawable.ic_item_zodl_glyph)
                ),
                assertNotNull(vm.state.value.accountSwitchState).icon
            )
        }

    @Test
    fun aColorChangeReachesTheBarLive() =
        runTest {
            val viewOnly = viewOnly(isSelected = true)
            val vm = vm(listOf(zodl(isSelected = false), viewOnly))
            collect(vm)
            assertEquals(AccountIconFixtures.viewOnlyIcon(), assertNotNull(vm.state.value.accountSwitchState).icon)

            allMetadata.value = mapOf(viewOnly.sdkAccount.accountUuid to AccountIconFixtures.metadata(Color(PICKED)))
            assertEquals(
                AccountIconFixtures.viewOnlyIcon(Color(PICKED)),
                assertNotNull(vm.state.value.accountSwitchState).icon
            )

            allMetadata.value = mapOf(viewOnly.sdkAccount.accountUuid to AccountIconFixtures.metadata(Color(OTHER)))
            assertEquals(
                AccountIconFixtures.viewOnlyIcon(Color(OTHER)),
                assertNotNull(vm.state.value.accountSwitchState).icon
            )
        }

    @Test
    fun balanceActionMatchesItsLabelAndDoesNotQueueOrReverseStaleTaps() =
        runTest {
            val key = StandardPreferenceKeys.IS_HIDE_BALANCES.key
            val hidden = MutableStateFlow<String?>("true")
            val preferences = mockk<PreferenceProvider>(relaxed = true)
            every { preferences.observe(key) } returns hidden
            coEvery { preferences.getString(key) } answers { hidden.value }
            val provider = mockk<StandardPreferenceProvider> { coEvery { this@mockk() } returns preferences }
            val vm = vm(listOf(zodl(isSelected = true)), provider = provider)
            val loading = vm.state.value.balanceVisibilityButton
            assertFalse(loading.isEnabled)
            loading.onClick()
            val collection = collect(vm)
            coVerify(exactly = 0) { preferences.putString(key, any()) }

            val show = vm.state.value.balanceVisibilityButton
            assertTrue(show.isEnabled)
            assertEquals(stringRes(R.string.show_balances_content_description), show.contentDescription)
            show.onClick()
            hidden.value = "false"
            val hide = vm.state.value.balanceVisibilityButton
            assertTrue(hide.isEnabled)
            assertEquals(stringRes(R.string.hide_balances_content_description), hide.contentDescription)
            hide.onClick()
            hidden.value = "true"
            hide.onClick()
            collection.cancel()
            advanceTimeBy(ANDROID_STATE_FLOW_TIMEOUT.inWholeMilliseconds + 1)
            runCurrent()
            val delayed = MutableSharedFlow<String?>(extraBufferCapacity = 1)
            every { preferences.observe(key) } returns delayed
            collect(vm)
            val resuming = vm.state.value.balanceVisibilityButton
            assertFalse(resuming.isEnabled)
            resuming.onClick()
            hidden.value = "false"
            delayed.emit(hidden.value)
            assertEquals(hide.contentDescription, vm.state.value.balanceVisibilityButton.contentDescription)
            coVerify(exactly = 1) { preferences.putString(key, "false") }
            coVerify(exactly = 1) { preferences.putString(key, "true") }
        }

    private fun TestScope.collect(vm: ZashiTopAppBarVM) =
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect { } }

    private fun vm(
        accounts: List<WalletAccount>?,
        navigationRouter: NavigationRouter = mockk(relaxed = true),
        provider: StandardPreferenceProvider = mockk(relaxed = true),
        current: MutableStateFlow<List<WalletAccount>?> = MutableStateFlow(accounts),
    ) = ZashiTopAppBarVM(
        getWalletAccountsUseCase =
            mockk<GetWalletAccountsUseCase> {
                every { observe() } returns current
            },
        standardPreferenceProvider = provider,
        navigationRouter = navigationRouter,
        viewOnlyContent =
            mockk<ViewOnlyContent> {
                every { topBarSubtitle } returns VIEW_ONLY_LABEL
            },
        observeAccountIcon = AccountIconFixtures.useCase(allMetadata),
    )

    private fun zodl(isSelected: Boolean) =
        ZodlAccount(
            sdkAccount = EditAccountFixtures.sdkAccount(0),
            unifiedAddress = "u-zodl",
            transparentAddress = "t-zodl",
            saplingAddress = "s-zodl",
            orchardBalance = null,
            saplingBalance = null,
            ironwoodBalance = null,
            transparentBalance = null,
            isSelected = isSelected,
        )

    private fun keystone(isSelected: Boolean) =
        KeystoneAccount(
            sdkAccount = EditAccountFixtures.sdkAccount(1),
            unifiedAddress = "u-keystone",
            transparentAddress = "t-keystone",
            orchardBalance = null,
            ironwoodBalance = null,
            transparentBalance = null,
            isSelected = isSelected,
        )

    private fun ledger(isSelected: Boolean) =
        LedgerAccount(
            sdkAccount = EditAccountFixtures.sdkAccount(2),
            unifiedAddress = "u-ledger",
            transparentAddress = "t-ledger",
            orchardBalance = null,
            ironwoodBalance = null,
            transparentBalance = null,
            isSelected = isSelected,
            deviceIdentity = null,
            zip32AccountIndex = Zip32AccountIndex.new(0L),
        )

    private fun viewOnly(isSelected: Boolean) =
        ViewOnlyAccount(
            sdkAccount = EditAccountFixtures.sdkAccount(3),
            unifiedAddress = "u-view-only",
            transparentAddress = "t-view-only",
            orchardBalance = null,
            saplingBalance = null,
            ironwoodBalance = null,
            transparentBalance = null,
            isSelected = isSelected,
            name = stringRes("Savings"),
            customName = "Savings",
            icon = AccountIconFixtures.VIEW_ONLY_ICON,
        )
}

/**
 * A resource-backed text: mockk cannot return the inline `StringResource.ByString` from a mocked
 * interface property.
 */
private val VIEW_ONLY_LABEL = StringResource.ByResource(resource = 7, args = emptyList())

private const val OTHER = 0xFF0088FF
