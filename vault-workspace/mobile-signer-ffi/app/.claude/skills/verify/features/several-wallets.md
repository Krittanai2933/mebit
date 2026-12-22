# Several wallets

A key and a wallet live and die separately. A phone holds up to ten keys of its own, and adding one never makes a wallet. A wallet is made from the Wallet list's + with a key that is already on the Keyring, and one key can have one wallet per address type. The Wallet list (Penpot 1.8) shows each wallet with its own balance and backup tag and a total, and the bar's รับ / ส่ง list and Home's own buttons pick the wallet. Deleting a wallet keeps its key. Deleting a key keeps its wallets, which then show ไม่มีกุญแจ, still receive, and cannot send. Each delete asks for the phone's owner check, and Forget erases every key and wallet.

## Sub-features

- `sw-list` the Wallet list shows the title, a 32 by 32 + that asks to make or open a Wallet, the total and every wallet, then the vaults, with no buttons under them.
- `sw-add-key` Add Key shows one list of four cards, with the bar and the Keys tab lit. Each adds a key and none makes a wallet.
- `sw-add-create` a second key is created with no App Lock step and ends on the Keyring, and a second wallet is made from it with the +.
- `sw-add-refused` an import of words already on the phone is refused, and a refused add shows one line on Add Key.
- `sw-choose` the bar's list and the lists' balances show every wallet, and two Backs return to where the user started.
- `sw-restart` a relaunch asks Face ID once and opens the Wallet list.
- `sw-keys` each key of this phone is on the Keyring, the first named มือถือของฉัน and the others มือถือ and a number, with or without a wallet, and can be picked for any wallet.
- `sw-remove` each card on the Wallet list has a ⋯ with a floating menu (Penpot 1.8.A1 to A3). Every wallet's menu offers ลบ Wallet, the last one's too, while the wallet is saved and the book can be read, and a vault that uses the same key does not block it. A one-key wallet's sheet (1.8.8) confirms it, and after one owner check the wallet is gone and its key stays on the Keyring. An unsaved wallet's menu shows a grey ลบ Wallet with the reason instead. A several-key wallet's sheet (1.8.9) can export the BSMS file first, then removes it after one owner check and leaves its keys on the Keyring. Home's key details have no remove row.
- `sw-delete-key` ลบกุญแจ on a key's ⋯ deletes the key after a sheet and one owner check, and keeps every wallet that uses it.
- `sw-missing-key` a wallet whose key is gone has the badge ไม่มีกุญแจ, opens Receive, and cannot sign. Importing the same 24 words brings the key back.
- `sw-last-key` the last key that opens can be deleted like any other, even beside a key that does not open. The wallets stay, and the next cold start opens the Wallet list, not a recovery screen. A key that never opens is a card on the Keyring with เปิดไม่ได้ and its own ลบกุญแจ.
- `sw-forget` Forget on the unlock screen says it erases every wallet, and erases every key and wallet.

## How to get to it (user POV)

- Tab กุญแจ → the + on the title row → Add Key. A key added from here ends on the Keyring.
- Wallet list + → สร้าง Wallet ใหม่ → Policy → Choose Key or Choose Keys → เพิ่มกุญแจอีก → Add Key. A key added from here ends back on the step it left, see [vault](./movie-page-vault.md).
- Wallet list → a card's ⋯ → ลบ Wallet.
- Keyring → a key's ⋯ → ลบกุญแจ.
- Cold start → the unlock screen → ใช้ 24 คำแทน → the Forget sheet.

## Driving it with verify.sh

Preconditions:

- `verify.sh ios-start` on a fresh simulator with Face ID enrolled, a key, and a wallet made from it as in [Make a one-key wallet](./README.md#make-a-one-key-wallet). Never the physical iPhone.
- `.audit/overnight-tools`' `drive.sh import` and `.audit/several-wallets-sim/check.py` drive the flow where a key made its own wallet, so do not use either until it is updated.
- The delete and missing-key bullets passed on older commits on 17 Dec 2026 (runs `20261217-074132` on Android and `20261217-161951-ios`). Nothing here has run on the code after those commits.

- **List and +.** `verify.sh ios-tap "id:tab_wallets"`, `verify.sh ios-see "id:screen_vaults"`, then the title reads "Wallet ของคุณ", `id:cta_vaults_add` is 32 by 32 and `id:vaults_total` shows. `id:cta_add_wallet`, `id:cta_new_vault` and `id:cta_vaults_keyring` are gone. Shot `sw-list`.
- **Add Key.** `verify.sh ios-tap "id:tab_keys"`, `verify.sh ios-tap "id:cta_keyring_add"`, `verify.sh ios-see "id:screen_keys/add"`. The cards, top down, are `id:cta_add_this_device`, `id:cta_add_mebit_other`, `id:cta_add_hardware` and `id:cta_add_import`, and `id:tab_keys` shows. Shot `sw-add-key`.
- **Create a second key and its wallet.** `verify.sh ios-tap "id:cta_add_this_device"`, `verify.sh ios-tap "id:cta_skip_backup"`. No Address Type or App Lock screen shows. `verify.sh ios-see "id:screen_keys/keyring"` and `verify.sh ios-gone "id:back"`, and the list has a second key มือถือ 2, while `id:tab_wallets` still shows one card. Make its wallet with the shared steps and pick มือถือ 2 on Choose Key. `id:card_spending_sig_2` carries the tag ยังไม่ได้สำรอง, and `verify.sh ios-tap "id:card_spending_sig_2"` opens Home named กระเป๋า 2. Shot `sw-home-2`.
- **Two cards.** `id:card_spending_sig_1` and `id:card_spending_sig_2` on 3.5, each with its own name and balance and the line กุญแจเดียว · and its key's name. Shot `sw-list-two`.
- **The bar's list.** `verify.sh ios-tap "id:tab_receive_send"` shows `id:choose_sig_sig_1` and `id:choose_sig_sig_2`. A pick pushes that wallet's screen, and `verify.sh ios-tap "id:back"` twice returns to the Home the user started from.
- **Refused import.** Add Key → `id:cta_add_import` → type the words of a key already on the phone → import. The screen stays on Import Seed and `id:error` shows a line.
- **Keyring and vault.** `id:tab_keys` lists `id:key_onboard_<fingerprint>` once per key of this phone, with the pill ยืนยันแล้ว, or an amber ยังไม่ยืนยัน and a place at the top of the list while the key's backup is not done. Choose Key and Choose Keys offer `id:pick_onboard_<fingerprint>` for each.
- **Delete a wallet.** A tap on `id:cta_more_sig_1` never opens the card. Its menu holds `id:menu_delete_sig_1` (ลบ Wallet), which opens the sheet `id:dialog_remove_wallet` with `id:cta_remove_confirm` (ลบออกจากเครื่องนี้) and `id:cta_remove_cancel`. The sheet says the key stays in the คลังกุญแจ. Confirm brings up the owner check. Cancel it, and `verify.sh ios-see "id:card_spending_sig_1"` still passes with no error line. Confirm again and pass the check: the card leaves the list, `id:vaults_empty` shows when it was the last, and `id:tab_keys` still lists the key. A check that fails keeps the card and shows `id:remove_failed` (ยืนยันตัวตนไม่สำเร็จ · ยังไม่ได้ลบ), which no run has checked. Shot `sw-remove-sheet`.
- **Delete a key.** On the Keyring, `id:cta_more_onboard_<fingerprint>`, then ลบกุญแจ (`id:menu_delete_onboard_<fingerprint>`) opens `id:dialog_delete_key` with `id:cta_delete_key_confirm` and `id:cta_delete_key_cancel`. The sheet names the wallets that use the key and warns when the key is not backed up. A cancelled owner check keeps the key with no error line, and a passed one removes it (`id:keyring_empty` after the last key). Shot `sw-delete-key-sheet`.
- **A wallet with no key.** After that delete, `id:tab_wallets` still lists the wallet with the badge ไม่มีกุญแจ and the line ไม่มีกุญแจในเครื่อง. Its Home shows `id:missing_key_policy`. `id:cta_s1_receive` opens `id:screen_send/s3` with no backup gate and the wallet's own address. `id:cta_s1_send` opens `id:screen_send/s4` with `id:missing_key_banner` and a grey `id:cta_s4_review`. With no key left, a cold start still opens `id:screen_unlock` and then the Wallet list. Import the same 24 words from the Keyring and the badge goes away. The import was not part of the 17 Dec runs. Shot `sw-missing-key`.
- **The last key that opens.** With a second saved key that no longer opens (see [wallet restart](./wallet-restart.md), **A key that cannot open**), ลบกุญแจ on the good key opens the same sheet and, after one owner check, removes it. The Keyring then lists only the broken key's card, the wallets stay, and a cold start opens the unlock screen and then the Wallet list. `WalletsTest` covers the rule. No run has driven it, because no recipe here breaks one saved key alone.
- **Remove a several-key wallet.** `id:cta_more_<vault id>` opens a menu with `id:menu_delete_<vault id>`, which opens `id:dialog_remove_vault` with `id:cta_vault_export` (ส่งออก BSMS ก่อน), `id:cta_vault_remove` (ลบออกจากเครื่องนี้) and `id:cta_vault_remove_cancel`. A saved export turns the first button into ส่งออก BSMS แล้ว and makes the remove the filled button. The remove asks the owner once with the reason ลบ plus the wallet's name and ออกจากเครื่องนี้, the card leaves the list and the Keyring keeps its keys. A removal that cannot be saved keeps the card and shows `id:remove_failed` on the list. Shot `sw-remove-vault`.
- **Forget.** `xcrun simctl terminate`, `xcrun simctl launch`, `notifyutil -p com.apple.BiometricKit_Sim.pearl.nomatch`, tap Cancel at (201, 519), `verify.sh ios-tap "id:cta_unlock_forget"`. The sheet title reads ลบกระเป๋าทั้งหมดออกจากเครื่องนี้ไหม. After the confirm and the owner check, Welcome shows and a relaunch still shows Welcome.

## Gotchas

- A relaunch opens the Wallet list whether or not a wallet is backed up, so the Home check taps the wallet's card.
- Taps on a simulator below y 800 are lost. Scroll first, let the scroll settle, then tap. The debug link floats over the bottom centre, so tap a wide button at its left end.
- A key that the phone has not saved cannot be deleted (ลบไม่ได้ · กุญแจนี้ยังไม่ได้บันทึกในเครื่อง), and no wallet can be made from it, one-key or several-key. The Address Type step or Review then shows why in `id:error`, over Review's button, and writes nothing.
- A phone upgraded from a build where the key was the wallet keeps its keys and makes no wallet: the Wallet list is empty until the user makes one from a key. App Lock stays on, from the book. Only unit tests cover it so far.
- The sheets are their own windows. `idb ui describe-all` lists their tags, `verify.sh ios-see "id:screen_*"` does not apply to them.
- On Android a ⋯ menu is its own window too, where tags are not resource ids, so tap ลบ Wallet and ลบกุญแจ by their text, and the sheets' buttons too. On iOS the 17 Dec run tapped ลบ Wallet by its text and the sheet's buttons by id.
- Never print or copy the driver's `wallets.json`. Read only its `fingerprint` field.
