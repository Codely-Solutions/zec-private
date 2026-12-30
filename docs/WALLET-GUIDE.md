# ZEC Private: Android Zcash wallet guide

## Installation and updates

Download the APK and `SHA256SUMS` from [Releases](https://github.com/Codely-Solutions/zec-private/releases). Releases support ARM64 devices running Android 8.1 or later. Install updates over the existing app; avoid uninstalling or clearing its data without securing your recovery phrase and birthday.

Releases 17–18 may fail their in-app update check after the repository moved to Codely-Solutions. Use Obtainium or the Releases link above for the next update; install it over the existing app.

Check the APK against `SHA256SUMS`. To verify the signer, run Android SDK `apksigner verify --print-certs` and compare its certificate SHA-256 with:

```text
41:01:74:E0:D6:80:63:8D:19:64:7F:46:E0:E4:B4:1E:A6:25:3C:23:51:AD:FA:84:C5:D9:B1:78:8D:2D:A1:68
```

The package is `com.personal.zecprivate.foss`, so it can coexist with the official wallet.

### Automatic updates

[Obtainium](https://obtainium.imranr.dev/) can check GitHub and install new releases. [Add ZEC Private to Obtainium](https://apps.obtainium.imranr.dev/redirect?r=obtainium%3A%2F%2Fapp%2F%257B%2522id%2522%253A%2522com.personal.zecprivate.foss%2522%252C%2522url%2522%253A%2522https%253A%252F%252Fgithub.com%252FCodely-Solutions%252Fzec-private%2522%252C%2522author%2522%253A%2522Codely-Solutions%2522%252C%2522name%2522%253A%2522ZEC%2520Private%2522%252C%2522additionalSettings%2522%253A%2522%257B%255C%2522includePrereleases%255C%2522%253Afalse%252C%255C%2522includeDrafts%255C%2522%253Afalse%252C%255C%2522fallbackToOlderReleases%255C%2522%253Afalse%252C%255C%2522apkFilterRegEx%255C%2522%253A%255C%2522%255Ezec-private-latest%255B.%255Dapk%2524%255C%2522%252C%255C%2522autoApkFilterByArch%255C%2522%253Atrue%252C%255C%2522trackOnly%255C%2522%253Afalse%257D%2522%257D). Drafts, prereleases and non-production assets are excluded. Enable background updates in Obtainium; Android may require installation permission or confirmation.

The wallet also checks for updates while open, at most once a day. Use **About → Check for updates** to check sooner. If the check fails, retry there to see a current update offer. Dismissing a home notice hides that version. Update links open Obtainium or your browser; those apps use their own connection settings. Install over the existing wallet to preserve its data.

## Moving public ZEC into your shielded balance

When Home offers **Shield**, tap it to review the transfer. If you’ve hidden balances, reveal them first. Check how much public ZEC will move, the network fee and how much will reach your shielded balance. Choose **Cancel** to leave without moving funds. Shielding keeps the original public transactions visible.

## Payments and Tor protection

For a payment to one person, open **Activity**, select the payment and tap **More**. With balances visible, you can see the full address the wallet recorded. Tap the address to copy it. A payment to several recipients shows only one. **Address in this wallet** identifies your account and can differ from the address originally used.

To request payment, share the QR code or tap **Copy payment link** below it. If you added a memo, the button says **Copy link with memo**. Anyone with the code or link can read the memo.

To pay from a message, copy the entire `zcash:` payment link. In Send, tap the QR icon beside the address and choose **Paste link**. Without a rear camera, you can also use **Open QR image**. Check the address, amount and memo before approving. If you leave a request, reopen it to start again. You can also enter an address by hand or choose a contact without a camera.

Check Activity before repeating a payment. A pending payment can still confirm. After a rejection, funds may remain unavailable until the transaction expires and the wallet syncs. Send again becomes available after the wallet loads the memos for a confirmed single-recipient payment on the same account. Transparent and TEX addresses require a positive amount and cannot receive a memo. Ledger signing requires the Zcash device app version 3.12.0 or later. Check the payment on the device before signing.

To use a relay on mainnet, open Advanced Settings, choose a server, select **OHTTP via Zodl** under Connection mode and save. An independent relay forwards encrypted requests to Zodl’s gateway. The relay can see your IP address when Tor is off. Sync may take longer. Select **Automatic** to return to automatic server selection. Close any open gift before switching. Wait for pending payments to confirm before switching if the route matters. A retry uses the saved servers. If the wallet closed before recording a server, it can retry through your new selection.

To see what your ZEC is worth in US dollars, open **Settings → Currency Conversion**, select **Enable** and tap **Save changes**. Price checks use Tor even if Tor Protection is off. Use conversion only where Tor is allowed. To stop these checks, select **Disable** and save. Swap quotes work separately.

After changing Tor protection, open Android Settings from the restart notice, force stop ZEC Private and reopen it. If a gift wallet fails to close, restart the app the same way and save your Tor choice again. Keep your app data.

## Swaps and CrossPay

ZEC Private holds Zcash (ZEC); cross-chain swaps use external wallets for other assets. For example, swap Bitcoin (BTC) into shielded ZEC, or use CrossPay to pay a Bitcoin address from ZEC. Available assets and quotes depend on the provider.

### Incoming swaps

Choose the asset, network, amount and refund address. **Minimum deposit** tells you how much must arrive from your external wallet by the deadline. The amount you receive is in ZEC. Check what the sending wallet will deliver after fees.

Follow the instructions on the deposit screen. If you close it before sending, get a fresh quote. Never reuse a saved address or QR code.

**Already sent funds?** Open **Activity** in the original wallet and tap the swap. For an incomplete deposit, a failed or expired swap, or a reported refund, tap **Refresh status**. This checks the provider without sending money. **Saved status** shows the last result the wallet kept. If the check fails, use **Try again** when available or reopen the swap later.

For a reported refund, check the wallet that owns your refund address. Fees can reduce the amount.

Under **Swap Details**, tap **More**, then tap the deposit address to copy it. Tap a transaction ID under **More** to copy it without opening a website. When available, **View** opens the network’s explorer. If **Export diagnostics** appears, you can review what to share. Keep the record until the swap or refund finishes. You can see saved refund amounts offline.

[NEAR’s terms](https://near.com/terms) exclude recovery requests for mistaken transfers under USD 300. Recovery above that amount and refunds for failed swaps are never guaranteed.

### CrossPay

For CrossPay, choose the recipient asset/network, destination and target amount. Confirm that the destination accepts the selected asset and network; separate destination memo/tag fields are not supported. Review the ZEC total before approving. Follow progress in Activity. If a response is delayed, check the existing transaction and swap status before sending again.

Contacts are filtered by the selected network. Changing networks keeps your recipient visible; correct any inline mismatch before requesting a quote.

ZEC Private adds no app or affiliate fee. Provider costs are included in the quote; the NEAR platform percentage is only part of those costs. See [NEAR's fee schedule](https://docs.near-intents.org/resources/fees) for its current terms.

The **Zcash network fee** pays for sending ZEC from your wallet. **Total ZEC to spend** includes it. For incoming swaps funded from another wallet, that sending wallet may charge its own network fee.

Quoted output is an estimate; execution can differ. Completed swap details show the provider's executed amount when available. Your wallet transaction shows the ZEC actually received.

**Quote details** shows an independent price comparison and its sources. All supported swap assets have a reference. A quote at least 15% below its reference shows an inline warning with **Swap anyway** or **Pay anyway**. If a fresh price cannot be verified, **Price check unavailable** keeps the quote usable.

## Recovery and migration

If the wallet cannot open, try again or close and reopen the app. Keep your recovery phrase and wallet birthday secure before resetting the wallet, clearing app data or uninstalling. Never enter a hardware-wallet recovery phrase into this app or share it with anyone.

### Ironwood migration

New Orchard balance locks are paused. Existing locks stay in place. For Ironwood migration, review the plan, fees and privacy warnings before approving. Transfers between pools can reveal amounts and timing. For immediate migration, wallet Tor stays on if enabled. Otherwise, you can use Tor for just this submission and its retries. This choice leaves sync and scheduled plans unchanged.

If a balance remains in Orchard, you can leave it there or select **Review remaining balance**. Check the amount and fee before approving the transfer.

Scheduled transfers need connectivity and Android background access; reopen the app to check pending work. If a migration stalls, inspect its status before resetting anything.

Hardware firmware may call its companion app “Zodl”; that label is used in pairing instructions.

## Gifts

Gift links contain spending secrets. Tap **More** (the three dots on Home), then **Redeem Gift Card** to scan the QR code or paste the link. Android may open a tapped link in your browser. Keep the original gift link private until redemption finishes. Resetting the wallet clears links waiting to open. Never include gift links in diagnostics or public issue reports.

## Export transaction history

Select the account and wait for sync to finish. Open **Advanced Settings → Export history (CSV)** and authenticate. Under **Year**, choose a calendar year or the current year to date. Dates use UTC. Tap **Share CSV** and choose a trusted app. Anyone with the file can read the amounts.

**Export wallet database** shares much more, including private activity across accounts. Use the CSV option for a yearly report.

If the account or sync state changes while the report is being prepared, check the selected account and retry after sync finishes. If a payment fee is missing, the wallet cannot separate the payment amount from the fee and stops the export. Check that payment in Activity.

Each export uses a separate temporary file. The wallet schedules cleanup after one hour. Copies saved by other apps remain under their control.

## Donations and diagnostics

To [support development](DONATIONS.md), choose an amount and review the payment before sending. In-app donations require a software wallet.

Diagnostics open Android's share chooser. Inspect the export and choose its recipient yourself; no staffed support inbox is configured. See [privacy](PRIVACY.md) before sharing wallet information.
