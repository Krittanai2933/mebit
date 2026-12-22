# Movie Page address type

Making a one-key wallet from a phone key asks which address type the wallet uses, on the wizard's last step (Policy ·
ขั้น 3 / 3, the layout of Penpot 1.5.1). Native SegWit is preselected. A type that a wallet of the same key already has is
grey and names that wallet, and when Native SegWit is taken the first free type is picked. สร้างกระเป๋า makes the wallet,
and leaving the wizard before it saves nothing. Receive, change, signing and fees follow the wallet's type, and one key can
have one wallet per type. On Mainnet only Native SegWit can be picked. First setup no longer asks for a type: a new or
imported key gets its wallets from the Wallet list. A Jade or Safe 7 wallet has its own address type step, see [hardware
wallets](./hardware-wallets.md).

## Sub-features

- `mp-type-screen` shows four rows (Legacy BIP44, Nested SegWit BIP49, Native SegWit BIP84, Taproot BIP86) with Native
  SegWit selected and its "ค่าเริ่มต้น" badge, the eyebrow POLICY · ขั้น 3 / 3, and each row's address prefixes for the
  network (testnet `m หรือ n`, `2`, `tb1q`, `tb1p`; mainnet `1`, `3`, `bc1q`, `bc1p`).
- `mp-type-create` สร้างกระเป๋า makes the wallet of the picked type and opens Wallet Created.
- `mp-type-taken` greys a type that a phone or hardware wallet of the same key has, with the line "Wallet นี้อยู่ในเครื่องนี้แล้ว ·"
  and that wallet's name, and moves the pick to the first free type.
- `mp-type-receive` makes Receive show an address of the wallet's type, and a cold start keeps it.
- `mp-type-mainnet` keeps the Legacy, Nested SegWit and Taproot rows visible on Mainnet, grey, with the badge
  ยังไม่รองรับบน Mainnet, and a tap on them changes nothing.
- `mp-type-old-record` the first-setup screen (`id:screen_onboarding/address-type`) is left only for a key that a build
  before the key and wallet split saved with its type not yet confirmed, and for its catalog row.

## Navigate

- Wallet list + → สร้าง Wallet ใหม่ → Policy (กระเป๋าเดี่ยว) → Choose Key → Address Type → สร้างกระเป๋า → Wallet Created →
  the Wallet list. [Make a one-key wallet](./README.md#make-a-one-key-wallet) has the commands.
- The passphrase fingerprint sheets come before this, in first setup: Import Seed for an import, ทำทีหลัง or ยืนยัน for a
  new key. See [import seed](./movie-page-import-seed.md) and [onboarding](./movie-page-onboarding.md).

## Recipes (iOS simulator)

- **The screen.** After Choose Key, `verify.sh ios-see "id:screen_vault/single-sig-address-type"`. Shot
  `mp-type-default`: Native SegWit has the orange frame, the filled radio and the badge, and the rows read the testnet
  prefixes.
- **Pick a type.** `verify.sh ios-tap "id:single_sig_address_type_taproot"` (or `single_sig_address_type_legacy`,
  `single_sig_address_type_nested_segwit`, `single_sig_address_type_native_segwit`), then `verify.sh ios-tap
  "id:cta_single_sig_create"` and `verify.sh ios-see "id:screen_vault/single-sig-created"`.
- **Taken.** Make a second wallet from the same key. The first wallet's type is grey, `verify.sh ios-see
  "id:address_type_taken"` reads Wallet นี้อยู่ในเครื่องนี้แล้ว · กระเป๋าใช้จ่าย, and the first free type is picked. Shot
  `mp-type-taken`.
- **Not saved.** On a phone that could not save the key, สร้างกระเป๋า writes nothing and `id:error` shows the not-saved line
  of [wallet restart](./wallet-restart.md). Worked out from the code, not run.
- **Receive.** On the Wallet list: `verify.sh ios-tap "id:card_spending_sig_1"`, `verify.sh ios-tap "id:cta_s1_receive"`,
  `verify.sh ios-see "id:screen_send/s3"`. The address starts with the chosen type's prefix. Check it against an
  independent derivation, never against the app itself.
- **Cold start.** As in [wallet restart](./wallet-restart.md). After the unlock the app opens on the Wallet list
  (`id:screen_vaults`), and the card opens `id:screen_send/s1`. Receive shows the same address.
- **Mainnet.** The app has no network switch and saves testnet wallets only, so no simulator run reaches the Mainnet
  rows. `AddressTypeScreenTest.onMainnetOnlyNativeSegwitsRowIsEnabled` and the core's
  `the_rows_the_app_enables_are_the_accounts_the_core_derives` cover them. `AddressTypeChoiceTest.onMainnetATapOnATypeTheCoreRefusesChangesNothing`
  covers the first-setup screen.
- None of these recipes has run on the wizard's step. The 17 Dec 2026 runs of the shared steps passed through it with
  Native SegWit only.

## Seen in practice

- These runs drove the first-setup screen before the key and wallet split. The derivations they checked still hold for a
  wallet of the same type.
- Run `20261107-233612-ios` (create, Taproot): Receive showed `tb1p9y49…c94sw`, which embit derives at
  `m/86'/1'/0'/0/0` for that run's throwaway words, and a cold start showed the same address.
- Run `20261108-004826-ios` (import, `TREZOR`, Nested SegWit): Receive showed `2MuE6YWmddvYPJdpQFzgJiEKHCnAxYLEJ4F`,
  which embit derives at `m/49'/1'/0'/0/0`.
- Run `20261108-014538-ios`: one `ios-type` of `TREZOR` keeps all six letters in both passphrase sheets, and the import
  draft survives ไม่ตรง · แก้ไข and the back chip.
- `verify.sh ios-see` takes no wait in seconds on iOS. `ios-see SELECTOR 30` stops with a usage line.
- The first `ios-tap` on Welcome right after `ios-start` can land during the launch animation and do nothing. Tap again
  when the next screen does not show.
- The first tap into a text field on a fresh simulator brings up iOS's slide-to-type tip, which can take the next keys.
  Dismiss it with `verify.sh ios-tap "Continue"` before typing.
- A text field's value is not its accessibility label, so `ios-see "text~:TREZOR"` does not find a typed passphrase.
  Reveal it with `id:seed_passphrase_eye` and read the screenshot.
