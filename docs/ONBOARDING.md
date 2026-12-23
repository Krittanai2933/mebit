# mebit — คู่มือเริ่มต้นสำหรับทีม

ยินดีต้อนรับเข้าโปรเจกต์ capstone! นี่คือกระเป๋า Bitcoin แบบ self-custody สำหรับคนไทย — ใช้ได้ทั้งกระเป๋ากุญแจเดียว และกระเป๋าหลายกุญแจแบบ M-of-N ที่ประกอบจากกุญแจในมือถือ, Jade และ Trezor Safe 7 โดย mebit ไม่ถือกุญแจของผู้ใช้

ขา lending เดิม (vault 2-of-3 ผู้กู้ / แพลตฟอร์ม / ผู้ให้กู้) ถูกถอดออกเมื่อ 2026-12-11 เก็บไว้ที่ git tag `lending-archive-2026-12-11`

## อ่านอะไรก่อน (เรียงตามลำดับ)

1. [`docs/07-product-vision-mebit.md`](07-product-vision-mebit.md) — north star ของโปรดักต์ **อ่านอันนี้ก่อนทุกอย่าง**
2. [`docs/09-wallet-mvp-buildplan.md`](09-wallet-mvp-buildplan.md) — แผน build จริง phase 0-3
3. [`docs/08-multisig-wallet-spec.md`](08-multisig-wallet-spec.md) — สเปคเทคนิคของ multisig wallet
4. [`docs/04-open-items.md`](04-open-items.md) — สิ่งที่ยังไม่ได้ตัดสินใจ — เช็คก่อนเชื่อว่าตัวเลข/กติกาไหนล็อกแล้ว
5. [`docs/design-notes.md`](design-notes.md) — current Penpot Organize wallet/custody flow (ทีม mobile-signer-ffi ควรอ่าน)
6. [`docs/05-progress-and-next-steps.md`](05-progress-and-next-steps.md) — **สถานะปัจจุบันจริงๆ ของแต่ละโมดูล และสิ่งที่ต้องทำต่อ** เช็คอันนี้ก่อนเริ่มงานทุกครั้งเพื่อไม่ให้ทำซ้ำกับที่มีอยู่แล้ว

## โครงสร้าง repo

```
mebit/
├── docs/                 # วิสัยทัศน์ + สเปค + ดีไซน์ + สถานะความคืบหน้า
├── design-reference/     # design token / ฟอนต์ ของแอป mobile
├── assets/               # รูปที่ใช้ใน README
├── vault-workspace/      # โค้ดจริงทั้งหมด — Rust workspace, cargo build/test จากโฟลเดอร์นี้
│   ├── vault-core/           # descriptor, key derivation, key model, hardware-wallet protocol — จุดวิกฤตของระบบ
│   ├── mobile-signer-ffi/    # UniFFI bindings + แอป Kotlin Multiplatform สำหรับ Android และ iOS (รันได้จริง)
│   ├── jade-ble/             # ช่องทาง Bluetooth ของ Jade
│   ├── trezor-ble/           # ช่องทาง Bluetooth ของ Trezor Safe 7
│   ├── wallet-e2e/           # ทดสอบการเซ็นแบบ end-to-end บน testnet
│   └── wallet-e2e-audit/     # รายงานตรวจสอบของ wallet-e2e
├── .claude/
│   ├── agents/           # subagent ต่อโมดูล — ใช้กับ Claude Code เวลาทำงานในโมดูลนั้น
│   └── skills/           # ความรู้ที่ใช้ร่วมกันได้ทุกโมดูล
├── .agents/
│   └── skills            # symlink ไป .claude/skills สำหรับเครื่องมือที่อ่านแค่ .agents/skills
├── AGENTS.md             # คำสั่งกลางสำหรับ coding agent ทุกตัว
├── CLAUDE.md             # stub ที่ import AGENTS.md
├── scripts/              # check-agent-context.py ตรวจไฟล์ของ agent
└── README.md
```

แต่ละ crate ใน `vault-workspace/` มี `README.md` ของตัวเอง บอกว่าใครดูแล ขึ้นกับอะไร และรันยังไง — เข้าไปอ่านก่อนแตะโค้ดในโมดูลนั้น

## ใครทำโมดูลไหน

ทีมนี้มี **4 คน** การแบ่งงานใหม่ของคนที่ 2 และคนที่ 3 หลังถอดขา lending ยังไม่ได้ตัดสิน:

| โมดูล | คนดูแล |
|---|---|
| `vault-core` (descriptor + derivation) | คนที่ 1 |
| `vault-core` (เดิมคือ PSBT + policy engine ของขา lending ซึ่งถูกถอดออกแล้ว) | คนที่ 2 |
| ยังไม่ได้มอบ (เดิมคือ `custody-service` + `lender-signer-cli` + `monitor-service` ซึ่งถูกถอดออกแล้ว) | คนที่ 3 |
| `mobile-signer-ffi` (hot wallet + vault signer — ขอบเขตใหญ่ที่สุดในทีม) | คนที่ 4 |
| `jade-ble` + `trezor-ble` + `vault-core::hw` (Jade และ Trezor Safe 7 ผ่าน BLE — งานของ wallet-first pivot นอกแผนแบ่งงาน 4 คนข้างบน) | @phoovich |

`vault-core` เป็นจุดวิกฤต — ทุกโมดูลอื่นพึ่งพามันโดยตรง

## เริ่มรันโค้ดยังไง

**Rust workspace** (`vault-core`, `mobile-signer-ffi/rust`, `jade-ble`, `trezor-ble`):
```
cd vault-workspace
cargo build
cargo test
```

ไม่ใส่ `--workspace` โดยตั้งใจ: default build ครอบทุก crate ยกเว้น `jade-ble` และ `trezor-ble` (ไดรเวอร์ Jade และ Trezor Safe 7 ผ่าน Bluetooth) เพราะ `btleplug` ต้องใช้ `libdbus-1-dev` + `pkg-config` บน Linux — ถ้าจะ build/test สองตัวนี้ใช้ `cargo test -p jade-ble` หรือ `cargo test -p trezor-ble` (ดู `vault-workspace/jade-ble/README.md` และ `vault-workspace/trezor-ble/README.md`)

**Mobile app** เป็น Kotlin Multiplatform กับ Compose Multiplatform โมดูล `shared` มีโค้ด UI และ logic ของทั้ง Android และ iOS และแอปเรียก Rust ผ่าน UniFFI bindings ที่ `scripts/ffi.sh` สร้าง รันบน macOS ด้วยคำสั่งนี้:
```
cd vault-workspace/mobile-signer-ffi
scripts/ffi.sh build          # ครั้งแรกหลัง clone และทุกครั้งที่แก้โค้ด Rust
scripts/ffi.sh apk            # ครั้งเดียว เพื่อให้ APK ของ Android มีไลบรารี Rust
cd app
./kotlin run -m androidApp    # หรือ ./kotlin run -m iosApp
```

คำสั่งอื่นของ `./kotlin` อยู่ใน `vault-workspace/mobile-signer-ffi/app/README.md`

## ทำงานกับ coding agent

ในโฟลเดอร์นี้มี agent และ skill เตรียมไว้ให้แล้ว:
- `.claude/agents/` — 1 agent ต่อคน/ขอบเขตงาน (`vault-core-descriptor`, `mobile-signer`) ใช้ agent ที่ตรงกับโมดูลที่กำลังทำ
- `.claude/skills/` — ความรู้ร่วม: `bitcoin-fundamentals` (พื้นฐาน Bitcoin), `testnet-workflow` (วิธีทดสอบบน testnet), `design-tokens` (ดีไซน์ระบบของแอป), `organize-vault-send` (เช็คการส่งเงินจาก wallet หลายกุญแจ), `verify-device-signatures` (เช็คตัวตรวจลายเซ็นที่ Jade และ Safe 7 ส่งกลับมา)

`AGENTS.md` เป็นไฟล์คำสั่งกลาง Codex, Cursor, Kimi และ coding agent ตัวอื่นอ่านไฟล์นี้ตรง ๆ ส่วน `CLAUDE.md` เป็น stub ที่ import ไฟล์นั้นให้ Claude Code โหลดข้อความเดียวกัน ดังนั้นให้แก้ข้อความกลางที่ `AGENTS.md` ที่เดียว Claude Code ใช้ agent ใน `.claude/agents/` เป็น subagent ได้เลย ส่วน agent ตัวอื่นให้อ่านไฟล์ที่ตรงกับโมดูลตามตารางใน `AGENTS.md` และ `.agents/skills` เป็น symlink ไป `.claude/skills` สำหรับเครื่องมือที่อ่านแค่ path นั้น หลังแก้ไฟล์เหล่านี้ให้รัน `python3 -I scripts/check-agent-context.py`

## กฎที่ต้องรู้ก่อนเริ่ม

- อย่าเริ่มสร้าง UniFFI/native binding ล่วงหน้าก่อน `vault-core` เสร็จ — ใช้ mock ไปก่อน

## ติดขัดตรงไหน

เช็ค `docs/05-progress-and-next-steps.md` ก่อนว่ามีคนทำหรือวางแผนไว้แล้วหรือยัง ถ้าไม่แน่ใจเรื่อง scope หรือ ownership ถามในทีมก่อนเริ่มลงมือ
