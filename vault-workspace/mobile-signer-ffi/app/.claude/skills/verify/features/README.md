# mebit app verification map

This directory is the maintained source for verifying what a user sees and does in the mebit mobile app. Read this index before you drive the app, then use the matching feature file as the recipe. `verify.sh` is `../scripts/verify.sh`; `../SKILL.md` explains its commands.

## Baseline preconditions

- `verify.sh doctor` passes, and `verify.sh start` has just finished in this run.
- The emulator is `emulator-5580`, portrait, started by this run. `start` uninstalls the app first, so the app data is empty.
- `start` sets the emulator's screen lock to the PIN `1234` before the app's first launch, so the app opens on Welcome and saves its first key. `VERIFY_SCREEN_LOCK=0` leaves it without one, and the app then shows only its block screen ([no screen lock](./no-screen-lock.md)).
- Never drive an emulator or simulator that this run did not start.
- `start` uses the first AVD that `emulator -list-avds` prints, or `VERIFY_AVD`. The recipes passed on the nine AVDs listed in `SKILL.md`.
## Driving conventions

- Start every recipe from the baseline state unless its preconditions say otherwise.
- Find controls by visible text first, then `desc:`, then `id:`. Pass no coordinates to `tap`.
- Treat every command as literal. Keep quoted strings unchanged.
- Follow every `tap` with `see` or `gone`. Wait on the UI, never on `sleep`.
- Drive Android with `see`, `gone`, `tap`, `shot` and `drawer`. Drive iOS with `ios-start`, `ios-see`, `ios-gone`, `ios-tap`, `ios-shot` and `ios-stop`.
- Name each `shot` label after the sub-feature ID it proves, for example `mp-welcome`.
- On Android, popup menus and bottom sheets are their own windows, where tags are not resource ids. Select their rows and buttons by text there.

## Make a one-key wallet

First setup ends on the Keyring with a key and no wallet, and adding a key never makes one. Every recipe that needs a one-key wallet makes it with these steps, from a phone with a key (create or import one as in [onboarding](./movie-page-onboarding.md) or [import seed](./movie-page-import-seed.md)). On iOS put `ios-` before each action.

1. `verify.sh tap "id:tab_wallets"`, `verify.sh see "id:screen_vaults"`. With no wallet yet, `id:vaults_empty` shows.
2. `verify.sh tap "id:cta_vaults_add"`, `verify.sh tap "text:สร้าง Wallet ใหม่"`, `verify.sh see "id:screen_vault/policy"`.
3. `verify.sh tap "id:policy_single"`, `verify.sh gone "id:preset_2_3"`, `verify.sh tap "id:cta_policy_next"`, `verify.sh see "id:screen_vault/choose-key"`.
4. The first key is already picked. Tap another key's row (`id:pick_onboard_<fingerprint>` for a key on this phone) to change it. `verify.sh tap "id:cta_choose_key_next"`, `verify.sh see "id:screen_vault/single-sig-address-type"`.
5. Native SegWit is picked. Another row picks another type, see [address type](./movie-page-address-type.md). `verify.sh tap "id:cta_single_sig_create"`, `verify.sh see "id:screen_vault/single-sig-created"`.
6. `verify.sh tap "id:cta_open_wallet"`, `verify.sh see "id:screen_vaults"`, `verify.sh see "id:card_spending_sig_1"`.

The card is `id:card_spending_sig_<n>` and its ⋯ is `id:cta_more_sig_<n>`. The first wallet on a fresh install is 1, and a number is never used again, so after `sig_1` is deleted the next wallet is `sig_2`. These steps ran on older commits of the key and wallet split on 17 Dec 2026, on the Medium_Phone_API_36.0 emulator (run `20261217-074132`) and an iPhone 17 Pro simulator (run `20261217-161951-ios`). They have not run on the code after those commits.

## Probe wallet

A made wallet shows a dash and cannot send until an explorer answers, and no screen opens an offline demo wallet. A recipe that needs a balance uses a funded testnet4 wallet or this throwaway change, never committed, which answers for every one-key wallet of a phone key with no network. In `shared/src/navigation/NavGraph.kt`, pass these to the `SingleSigWallets(` call, import or qualify the names, and tag each line with the recipe's `// PROBE-` mark:

- `core = DescribedCore(snapshot = …, history = …, detail = …, postHex = …, findTx = …)`. `snapshot` returns `HotWalletSnapshot("tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx", 1_250_000uL, 1_250_000uL, KeyNetwork.TEST, HotScan.COMPLETE)`, `history` returns `emptyList()` or the recipe's rows, `detail` returns null or the recipe's answers, `postHex` returns `HotSendResult(txid)`, and `findTx`, which the clear of a payment guard and the first post after one ask, returns `TxSeen.NOT_KNOWN` or the recipe's answers.
- `quoteSend` returns `QuotedSend(rate * 141uL, amount ?: (1_250_000uL - rate * 141uL), 0uL, 141uL)`.
- `prepareAtRate` and `prepareAll` return a `PreparedSend` with a 64-digit hex txid, the hex `"00"`, and the fee and the amount of that quote.

Then make a wallet as above. Remove the probe before anything else and check that `grep -rIn "PROBE-" shared` prints nothing. The probe is worked out from the code and has not been built or run.

## Proof and skip reporting

- Capture the user action and the resulting state, not only the final screen.
- UI proof is the `NN-LABEL.png` and `NN-LABEL.xml` pair, plus `steps.tsv` from the same run directory.
- Look at every PNG you cite. Images are not in the accessibility tree.
- Record the feature ID and the entry point used with every artifact.
- Report an unreachable path with the attempted command and the unmet precondition.
- Do not report a skipped entry point as verified through a different path. A recipe that passed on Android does not verify iOS, and the reverse.

## Feature entry contract

Each feature file starts with an H1 title and one paragraph describing the user-visible behavior. It then uses exactly four H2 sections in this order.

1. `Sub-features` lists short IDs with one line for each behavior.
2. `How to get to it (user POV)` lists every user entry point.
3. `Driving it with verify.sh` starts with `Preconditions:` and uses bold-lead bullets that pair each user action with an exact command and the observable result.
4. `Gotchas` lists traps that can waste or invalidate a verification run.

Keep implementation details out of the map. Name only user paths, stable handles, required state, commands, and observable proof.

## Features

- [App launch](./app-launch.md) covers opening the app from the launcher icon, what survives leaving it, a cold start, and the iOS launch.
- [Movie Page welcome](./movie-page-welcome.md) covers Welcome, catalog, and create CTA.
- [Movie Page onboarding](./movie-page-onboarding.md) covers 00.* software key → backup → the Keyring, and the backup from the Receive gate.
- [Movie Page import seed](./movie-page-import-seed.md) covers the 24-word grid, suggestions, passphrase, fingerprint check, and import to the Keyring.
- [Movie Page address type](./movie-page-address-type.md) covers the address type step of making a one-key wallet, and Receive per type.
- [Movie Page app lock](./movie-page-app-lock.md) covers Face ID enable, failure, unlock on return, and the sign check (real iPhone).
- [No screen lock](./no-screen-lock.md) covers the block screen on a phone without a screen lock, the button to the screen-lock picker, and the cover when the lock is removed while the app runs.
- [Wallet restart](./wallet-restart.md) covers the saved keys and wallets: cold-start unlock, a payment of unknown outcome across a restart, the reinstall wipe, Forget, the App Lock read-back, and the not-saved notice.
- [Several wallets](./several-wallets.md) covers keys and wallets that live apart: adding each, the wallet lists, switching, deleting either one, a wallet whose key is gone, and the full Forget.
- [Hardware wallets](./hardware-wallets.md) covers a one-key wallet on a Jade or a Safe 7: creating it, its card, Home, Receive, Send to the device signing on the confirmed screen, and removing it, with the debug fake device on a simulator.
- [Movie Page keys](./movie-page-keys.md) covers AddKey, T13, T14.
- [Movie Page vault](./movie-page-vault.md) covers policy → BSMS file → list/detail/T20.
- [Movie Page send](./movie-page-send.md) covers S1 to S6 of a made one-key wallet, live on testnet4 or with the probe wallet, and M*, a several-key wallet's real testnet4 send from 5.1 through its review to 5.9's slip.
- [Movie Page history](./movie-page-history.md) covers S7, the full transaction list behind Home's ดูทั้งหมด link, and its empty state.
- [Movie Page transaction detail](./movie-page-tx-detail.md) covers S8, the detail a tap on a Home or history row opens, with its status, addresses, cost, TXID, technical parts, and the loading, not-found and failed states.

## Not mapped yet

Live HW unlock+xpub smoke needs a Jade or Safe 7 on BLE.
