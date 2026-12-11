# mebit wallet app — design reference

The wallet app's design lives in Penpot file `mebit`. The `Organize` page has the screens, and the `Organize · Design System` page has the colors, type, geometry and components they are built from. Colors, type, layout, logo use and voice are written out in [`DESIGN.md`](DESIGN.md).

This document maps the flows on `Organize`, then lists what the app needs to be a real wallet.

## Current design: Penpot Organize

### Reading the page

- Every screen is a 402 × 874 board named by its number and title, as in `4.3 Send`. A number with more parts is a state or a branch of the screen above it, as in `4.4.4 Send · insufficient funds`.
- A board marked `(proposal)` is a suggested screen that hasn't been agreed yet.
- Flow labels and lane labels above the rows of boards name each flow and each branch, such as passphrase, skipped backup, or failure cases.
- Text notes that start `หมายเหตุสำหรับ dev` sit beside some boards. They describe behavior a board can't show, such as what copying an address does.
- Penpot prototype flows start at the first board of each flow. Run them in view mode to step through the screens.

### Flows

| Flow | Starts at | What it covers |
|---|---|---|
| 1 Onboarding · software key | `1.1 Welcome` | Key source, key created, backup words with an optional passphrase, verify words, address type, app lock, then Home. Includes a lane where the user skips the backup. |
| 1B Import existing seed | `1B.1 Import Seed · empty` | Typing the 24 words, picking the last word, optional passphrase, confirming the fingerprint, address type, app lock, then Home. Includes invalid-word and invalid-checksum states. |
| 1B Unlock on return | `1B.6.1 App Lock · unlock on return` | Unlocking the app when the user comes back to it. |
| 2 Add key · keyring | `2.1 Keyring` | The keyring, adding a key, pairing a hardware wallet over Bluetooth (Jade, Trezor Safe 7), and confirming the key. Includes Bluetooth-off and code-mismatch states. |
| Delete key · Keyring ⋯ | `2.1.0 Keyring · ⋯ closed` | The ⋯ menu on a key card. A key used by any wallet can't be deleted. |
| 3 Create wallet | `3.1 Policy` | Choosing the policy (one key or several), choosing keys, script and address type, reviewing the descriptor, and the created wallet. |
| 3 Wallets | `3.6 Wallets` | The wallet list, wallet detail, its keys, refreshing, and transaction detail. |
| 4 Single-sig wallet | `4.1 Home · single-sig` | Home for a one-key wallet. Send (choose wallet, address, amount in BTC or baht, send all, scan QR), review and sign, the sent slip, and Receive (choose wallet, backup gate, sharing). |
| 5 Wallet send (multisig) | `5.1 Send · wallet` | Sending from a several-key wallet. Collecting signatures one key at a time on this phone, a Jade or a Trezor, ready to broadcast, and sent. Includes rejection, lost connection, Face ID failure and broadcast failure. |
| Delete wallet · Home ⋯ | `1.8.0 Home · ⋯ closed` | The ⋯ menu on a wallet card, which removes a one-key or several-key wallet from this phone. |
| 6 Error & edge states | `6.1 Connect HW — UnsupportedModel` | Connecting a hardware wallet model the app doesn't support. |

The page also has Settings boards (`Settings Idea 1 — Compact Rows`, plus network and node proposals) and History boards (`4.1.3`, `4.1.4`), which aren't yet linked into a flow.

## The app is a full Bitcoin wallet, not just a PSBT-signing screen

The app has to be a real wallet, not just a display of a number:

1. **Transaction construction** — coin selection from the UTXO set, fee calculation, assembling transactions
2. **Send** — build, sign, and broadcast
3. **Receive** — generate a new address per the descriptor, track incoming deposits, confirm on-chain
4. **Node connectivity** — an Electrum/Esplora client (or full node later) to sync UTXOs, balance, history, and fee estimates *from the app itself*, not through a backend — this is what makes "self-custody" actually true: the user can see and move their own BTC even if mebit's servers are down
5. **Watch-only PSBT construction** — a device holding only the public descriptor/xpub (no private key) builds an unsigned PSBT that a different device with the real key signs separately, as a several-key wallet does with a Jade or a Trezor Safe 7

**Recommendation: build this on `bdk` (Bitcoin Dev Kit) Rust core**, not `bdk-rn`/`bdk-dart` wrappers (those were still integration-testing-only as of July 2026) and not a hand-rolled wallet layer. `bdk` supports all 5 items above natively — a wallet bound to a descriptor, a swappable blockchain backend (Electrum/Esplora), coin selection, PSBT-native everywhere including watch-only mode. The wallet in `vault-workspace/mobile-signer-ffi/rust/src/hot_wallet.rs` is hand-written today, and moving it to `bdk` or not is item 2 of [`04-open-items.md`](04-open-items.md).

## Copy worth keeping

- **Deleting the app doesn't delete the BTC, but losing the seed phrase means nobody — including the mebit team — can recover the wallet.** Keep this sentence verbatim on the Settings screen in any real implementation. It is a load-bearing trust claim for a self-custody product.

## Earlier lending prototype

The earlier 12-screen lending prototype (multi-loan model, LTV and liquidation fixtures, risk-display variants) was removed on 2026-12-11. It is archived at the git tag `lending-archive-2026-12-11`.

## Assets

- Colors, type, layout, components, logo use and voice are in [`DESIGN.md`](DESIGN.md) and on Penpot `Organize · Design System`.
- Place the logo from its file. Never redraw it.
