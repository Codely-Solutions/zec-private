# ZEC Private privacy: shielded Zcash and Tor

Software-wallet keys and databases are stored on your device. Keep your recovery information secure. The FOSS release does not enable Firebase collection.

Android may include encrypted contacts and wallet metadata, such as transaction notes and swap records, in system backup or device transfer according to your Android settings. The app's backup rules exclude wallet keys and the recovery phrase. Keep your recovery phrase and wallet birthday separately for wallet recovery.

## Network connections

With Tor enabled, the wallet sync engine uses Tor for compact blocks, including initial sync. Sensitive wallet metadata, transaction and swap-provider requests use Tor and fail if it is unavailable. Normal DNS can use direct connections. Tor is not a device-wide tunnel.

On mainnet, choose OHTTP via Zodl in server settings to send wallet server requests through an independent relay. With Tor off, the relay sees your IP address and forwards encrypted requests. The gateway reads the request and sees the relay’s IP. This separation depends on the relay and gateway operating independently. With Tor on, the sync engine connects to the relay through Tor. OHTTP alone does not hide your IP from swap providers. Changing servers does not rewrite earlier broadcast plans. A pending transaction can still be retried through its original servers, even after you select OHTTP.

NEAR receives swap assets, amounts, recipient/refund addresses and timing. Public-chain transactions and amounts can be correlated. Incoming swaps use fresh shielded recipients, and outgoing swaps use fresh shielded refund addresses. Tor and fresh addresses reduce exposure but cannot erase provider records or guarantee anonymity.

Independent swap-price checks send public market and pool identifiers to exchanges and blockchain RPCs. They follow your Tor setting and exclude wallet addresses, swap amounts and quote data.

**Currency Conversion** checks the ZEC price over Tor even when Tor Protection is off. The standard build uses the wallet SDK for USD prices. Builds configured with CoinMarketCap also query it over Tor. Enabling conversion leaves the route for other wallet traffic unchanged.

Home and About check GitHub for updates. After a check finishes, the wallet normally waits 24 hours before the next automatic check. An interrupted check can retry when you return. The request identifies ZEC Private and follows your Tor setting. On a direct connection, GitHub can see your IP address.

When you open a transaction in a block explorer, your browser sends the transaction ID to that site. The browser uses its own connection settings. Apps you share data with can keep a copy.

## Sharing diagnostics

When you share a sync or app error, the report includes the current error type, code locations, app build, Zcash network and Android version. It leaves out prior crashes, phone model, storage, permissions, locale and Tor settings.

Other exports may contain wallet history, addresses, amounts, notes and device details. Inspect them before sharing. Never include a recovery phrase, viewing key or gift secret. Exports are not sent automatically to Zodl or a support service.
