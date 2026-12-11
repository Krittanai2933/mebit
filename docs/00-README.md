# mebit — โปรดักต์บิตคอยน์ไทย (Self-Custody, On-chain Transparent)

**เริ่มอ่านที่ `07-product-vision-mebit.md` ก่อน** — เป็น north star ล่าสุด: mebit คือโปรดักต์บิตคอยน์สำหรับคนไทย มี wallet/custody เป็นฐาน แล้วต่อยอดด้วย buy-sell

**ลำดับความสำคัญตอนนี้**: พัฒนาขา **Wallet/Custody ก่อน** (ก่อน buy-sell) — ดูแผนจริงที่จะ build ได้ใน `09-wallet-mvp-buildplan.md`

ขา lending และเอกสารของขานี้ (`00-capstone-brief.md`, `01-architecture.md`, `01-architecture-overview.md`, `02-roles-and-responsibilities.md`, `03-flows.md`, `05-capstone-proposal.md`) ถูกถอดออกเมื่อ 2026-12-11 เก็บไว้ที่ git tag `lending-archive-2026-12-11`

## ไฟล์ในชุดนี้

0. `07-product-vision-mebit.md` — **north star**: โครงสร้างโปรดักต์, โมเดลกุญแจ Nunchuk-first/Casa-optional, app flow v3, นัยต่อ vault-core
1. `04-open-items.md` — สิ่งที่ยังไม่ได้ตัดสินใจ / ยังไม่ได้ทำ ต้องกลับมาคุยต่อ (ข้อส่วนใหญ่เป็นเรื่อง wallet, BLE และแอป ตารางสถานะอยู่ต้นไฟล์)
2. `06-mobile-app-design-mebit.md` — current Penpot Organize flows and visual summary, และ wallet capability checklist
3. `08-multisig-wallet-spec.md` — สเปคเชิงเทคนิคของ multisig wallet: key-first data model, script types, miniscript policy (timelock fallback, decaying multisig), hardware wallet support (Jade + Trezor Safe 7, QR+BLE เท่านั้น), roadmap MVP → phase 2
4. `09-wallet-mvp-buildplan.md` — **แผนเริ่ม build จริง**: Rust CLI (พิสูจน์ engine) → Kotlin Multiplatform กับ Compose Multiplatform + UniFFI (production mobile), ลำดับ phase 0-3
5. `10-wallet-storage-d1.md` (ภาษาอังกฤษ) สรุปการออกแบบ D1 การเก็บกระเป๋าซอฟต์แวร์ไว้ในเครื่องนี้เท่านั้น การปลดล็อกตอนเปิดแอป สิ่งที่ป้องกันและไม่ป้องกัน สิ่งที่พิสูจน์แล้ว และสิ่งที่ยังค้าง
6. `05-progress-and-next-steps.md` — สถานะโค้ดจริงของแต่ละโมดูลและสิ่งที่ต้องทำต่อ
7. `design-notes.md` — flow ของ Penpot Organize และ wallet capability checklist
8. `DESIGN.md` (ภาษาอังกฤษ) — brand standard ของ mebit
9. `ONBOARDING.md` — คู่มือเริ่มต้นสำหรับทีม

## สถานะเอกสาร

ร่างจากการคุยออกแบบสถาปัตยกรรมรอบแรก (ก.ค. 2026) — ยังไม่ครอบคลุมประเด็นกฎหมาย (ก.ล.ต./ธปท.) ซึ่งถูกตัดออกจากรอบนี้โดยตั้งใจ ดูรายละเอียดใน `04-open-items.md` และ `07-product-vision-mebit.md`
