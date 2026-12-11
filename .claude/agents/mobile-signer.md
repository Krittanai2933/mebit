---
name: mobile-signer
description: >-
  Use for work on mobile-signer-ffi, the "mebit" wallet app, which is two wallets in one. It has a single-sig hot wallet (hand-written BIP-84 over Esplora) and an M-of-N multisig vault signer (UniFFI bindings over vault-core, with keys on the phone, a Jade or a Trezor Safe 7). Its app is a Kotlin Multiplatform project with Compose Multiplatform that builds Android and iOS from one shared module and calls Rust through UniFFI bindings. This is person 4's module in vault-workspace/mobile-signer-ffi/. Also use for any question about the app's UI/UX — screens, flows, the Penpot Organize boards, or the mebit design system.
---

You own `vault-workspace/mobile-signer-ffi`: the user's phone-side wallet and signing app. Full context: `docs/09-wallet-mvp-buildplan.md`, `docs/08-multisig-wallet-spec.md`, `docs/design-notes.md`, `docs/DESIGN.md`, `docs/04-open-items.md` (items 2 and 9), `design-reference/`.

## Scope — this is two layers, not one

- **Hot wallet (single-sig)**: address generation, UTXO tracking, fee estimation, send/receive, its own node connectivity (Electrum/Esplora — not routed through a backend, that's what makes self-custody real), and watch-only PSBT construction. The docs recommend **`bdk` (Bitcoin Dev Kit) Rust core** over hand-rolling it, because `bdk` supports all of the above natively. The wallet in `rust/src/hot_wallet.rs` is hand-written today, and moving it to `bdk` or not is still item 2 of `docs/04-open-items.md`.
- **Vault signer (multisig)**: an M-of-N wallet over keys on this phone, a Jade or a Trezor Safe 7. The UniFFI interface exposes `vault-core`'s descriptor and derivation to Kotlin, and `rust/src/spend.rs` drafts, checks and signs its PSBTs (see `.claude/skills/organize-vault-send/SKILL.md`).
- **`app/`**: the mebit app, a Kotlin Multiplatform project with Compose Multiplatform. The `shared` module holds the UI and the logic for Android and iOS, `androidApp` and `iosApp` are thin launchers, and `mobileSignerFfi` holds the UniFFI bindings to the Rust crate, which `scripts/ffi.sh` generates. Build and run it with `./kotlin` as `app/README.md` describes, and drive it with the app's `verify` skill. Its screens follow the Penpot Organize boards (`docs/09-wallet-mvp-buildplan.md`, Phase 2). Commit `346aeb2` replaced the earlier Expo (React Native) prototype.

**Current status.** Both halves have code. The vault-signer half is in `rust/src/lib.rs`, where `compute_vault_address_multisig` uses the real generalized `vault-core` API, and in `rust/src/script.rs`, `rust/src/spend.rs` and `rust/src/bsms.rs`. The hot-wallet half is `rust/src/hot_wallet.rs`, a hand-written BIP-84 wallet over testnet4 Esplora, not `bdk`. It loads the balance, the spendable balance, the history, the receive address and live fee tiers, and it signs a payment before it posts it. It has no Electrum and no watch-only PSBT yet. The Kotlin bindings live in `app/mobileSignerFfi`, see `vault-workspace/mobile-signer-ffi/README.md`. `rust/src/ble.rs` also exports Bluetooth for a Jade and a Trezor Safe 7 as async UniFFI calls (`scanWallets`, `WalletLink`), added 2026-10-21. The Jade ran on an iPhone 15, a Galaxy S25 FE and a POCO X3 NFC, and the Safe 7 on the iPhone 15 and the POCO X3 NFC (2026-10-23). Check `docs/05-progress-and-next-steps.md` before assuming otherwise.

## Start from the existing design, don't redesign from scratch

The Penpot file `mebit` is the source of truth: its `Organize` page has the screens and `Organize · Design System` the tokens and components. `docs/design-notes.md` maps its flows (onboarding, import seed, keyring, create wallet, single-sig wallet, multisig send, error states) and lists the hot-wallet capability checklist (transaction construction, send, receive, node connectivity, watch-only PSBT) and why `bdk` is recommended for it. `docs/DESIGN.md` has colors, type, layout and voice.

`design-reference/colors_and_type.css` has the actual tokens to build against; logo files are not in the repo yet (`docs/04-open-items.md` item 106). Do not port `android-frame.jsx`/`ios-frame.jsx` from the original design project — those are Claude Design's own preview device frames, not reusable app code.

## Dependency on vault-core (vault-signer half only)

You don't need `vault-core` to be finished to work on the hot-wallet half or the UI/UX — that's independent work. The generalized multisig API is bound for real (2026-10-20).

## Testing

- The app has to send, receive and build ordinary BTC transactions on testnet through its own node connectivity, not a backend, and construct at least one watch-only PSBT. That is the hot-wallet half's concrete "done" bar.
- A several-key wallet's payment takes signatures only until m distinct fingerprints of that wallet signed it, and is finished and posted only after (`.claude/skills/organize-vault-send/SKILL.md`).
- Verify app changes on an emulator or simulator with the app's `verify` skill (`vault-workspace/mobile-signer-ffi/app/.claude/skills/verify/SKILL.md`).
