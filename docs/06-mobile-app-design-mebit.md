# mebit mobile app — design references

Current UI source: Penpot Organize and Organize · Design System. The earlier 12-screen lending prototype was removed on 2026-12-11 and is archived at the git tag `lending-archive-2026-12-11`.

## Current Penpot reference — Organize

Organize contains seven flows: Onboarding, Import existing seed, Add key · keyring, Create vault, Single-sig wallet, Vault send (multisig), and Error & edge states. Its inventory has 105 full-size screen boards and 378 navigate-to interactions; 99 boards are reachable from flow starts. Unreached boards are 4.2 Receive · backup gate, 6.8 Vault Detail — actions, 6.2 KeyVault — empty, 6.5 Select Policy — decaying, 6.6 Compose Vault — count mismatch, and 6.7 Confirm Vault — backend error.

The current Settings page offers TH/EN language and sat/BTC currency as text choices, plus light/dark mode as icon controls. Screen references captured from Organize: Anuphan; background #f6f7f9; white cards; border #e4e8ee; primary text #0e1116; secondary text #5b6472; navy #042c49; amber #c2700f; pale amber #fdefdd; 24px card corners. Use Organize · Design System as canonical for shared tokens.


- ยังไม่มี icon set ของ Mapboss CI จริง ดีไซน์ปัจจุบันใช้ minimal line icon เป็น placeholder ไปก่อน (ดู `04-open-items.md` ข้อ 8)

## Wallet capability checklist (สิ่งที่ "hot wallet เต็มรูปแบบ" ต้องทำได้จริง)

การเรียกว่าเป็น hot wallet ไม่ใช่แค่โชว์ balance — ต้องรองรับทุกความสามารถพื้นฐานของ Bitcoin wallet จริง ไม่ใช่แค่ signing UI:

1. **สร้างธุรกรรม (transaction construction)** — coin selection จาก UTXO set, คำนวณ fee, ประกอบ transaction
2. **ส่ง BTC (send)** — สร้าง, เซ็น, และ broadcast ธุรกรรมออกไปที่เครือข่าย
3. **รับ BTC (receive)** — สร้าง address ใหม่ตาม descriptor, ติดตาม deposit ที่เข้ามา ยืนยันบนเชน
4. **เชื่อมต่อโหนด (node connectivity)** — client สำหรับคุยกับ Electrum/Esplora (หรือ full node ในอนาคต) เพื่อ sync UTXO, ยอดคงเหลือ, ประวัติธุรกรรม, และ fee estimate จากในแอปเอง เพื่อให้ทำงานได้แม้เซิร์ฟเวอร์ของ mebit ล่ม (สอดคล้องกับหลัก self-custody: ผู้ใช้ต้องดูข้อมูลของตัวเองได้โดยไม่พึ่งแพลตฟอร์ม)
5. **สร้าง PSBT สำหรับ watch-only** — อุปกรณ์หนึ่งถือแค่ public descriptor/xpub (ไม่มี private key) สร้าง PSBT ที่ยังไม่เซ็นได้ แล้วส่งให้อุปกรณ์ที่ถือ private key จริงเซ็นแยกต่างหาก เช่น Jade หรือ Trezor Safe 7 ใน wallet หลายกุญแจ

ทั้ง 5 ข้อนี้คือสิ่งที่ `bdk` (Bitcoin Dev Kit) Rust core รองรับให้อยู่แล้วแบบ built-in (wallet ที่ผูกกับ descriptor, blockchain backend แบบ swap ได้ระหว่าง Electrum/Esplora, coin selection, PSBT-native ทุกจุด รวมถึงโหมด watch-only) — เป็นเหตุผลที่แนะนำ `bdk` แทนการเขียน wallet logic เอง ตอนนี้ hot wallet ใน `mobile-signer-ffi` ยังเขียนเอง และการตัดสินใจเรื่อง `bdk` อยู่ใน `04-open-items.md` ข้อ 2
