# mebit — คู่มือเริ่มต้นสำหรับทีม

ยินดีต้อนรับเข้าโปรเจกต์ capstone! นี่คือระบบปล่อยกู้ค้ำด้วย Bitcoin แบบ self-custody — ลูกค้าเอา BTC มาวางค้ำในกระเป๋า 2-of-3 multisig (ผู้กู้ / แพลตฟอร์ม / ผู้ให้กู้) แล้วกู้เงินบาทได้โดยไม่ต้องขาย BTC ไม่มีฝ่ายใดฝ่ายหนึ่งเคลื่อนย้ายเหรียญได้คนเดียว

## อ่านอะไรก่อน (เรียงตามลำดับ)

1. [`docs/00-capstone-brief.md`](00-capstone-brief.md) — โจทย์ต้นฉบับฉบับเต็ม (ภาษาไทย) **อ่านอันนี้ก่อนทุกอย่าง**
2. [`docs/01-architecture.md`](01-architecture.md) — สรุปสถาปัตยกรรมแบบย่อ (อังกฤษ)
3. [`docs/02-roles-and-responsibilities.md`](02-roles-and-responsibilities.md) — ใครถือคีย์ไหน เซ็นคู่กับใครตอนไหน
4. [`docs/03-flows.md`](03-flows.md) — โฟลว์แบบละเอียด: onboarding, เปิด loan, คืนหลักประกัน, liquidation, fallback
5. [`docs/04-open-items.md`](04-open-items.md) — สิ่งที่ยังไม่ได้ตัดสินใจ — เช็คก่อนเชื่อว่าตัวเลข/กติกาไหนล็อกแล้ว
6. [`docs/design-notes.md`](design-notes.md) — current Penpot Organize wallet/custody flow และโน้ตดีไซน์ lending รุ่นก่อน (ทีม mobile-signer-ffi ควรอ่าน)
7. [`docs/05-progress-and-next-steps.md`](05-progress-and-next-steps.md) — **สถานะปัจจุบันจริงๆ ของแต่ละโมดูล และสิ่งที่ต้องทำต่อ** เช็คอันนี้ก่อนเริ่มงานทุกครั้งเพื่อไม่ให้ทำซ้ำกับที่มีอยู่แล้ว

## โครงสร้าง repo

```
mebit/
├── docs/                 # โจทย์ + สถาปัตยกรรม + ดีไซน์ + สถานะความคืบหน้า
├── design-reference/     # design token / ฟอนต์ ของแอป mobile
├── assets/               # รูปที่ใช้ใน README
├── vault-workspace/      # โค้ดจริงทั้งหมด — Rust workspace, cargo build/test จากโฟลเดอร์นี้
│   ├── vault-core/           # descriptor, key derivation, PSBT, policy engine — จุดวิกฤตของระบบ
│   ├── custody-service/      # REST service ฝั่งแพลตฟอร์ม (axum, รันได้จริงที่ :8080)
│   ├── mobile-signer-ffi/    # UniFFI bindings + แอป Kotlin Multiplatform สำหรับ Android และ iOS (รันได้จริง)
│   ├── jade-ble/             # ช่องทาง Bluetooth ของ Jade
│   ├── trezor-ble/           # ช่องทาง Bluetooth ของ Trezor Safe 7
│   ├── wallet-e2e/           # ทดสอบการเซ็นแบบ end-to-end บน testnet
│   ├── wallet-e2e-audit/     # รายงานตรวจสอบของ wallet-e2e
│   ├── lender-signer-cli/    # CLI เซ็น PSBT แบบ offline (clap, รันได้จริง)
│   └── monitor-service/      # ตรวจ LTV / trigger liquidation (รันได้จริง)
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

แต่ละโฟลเดอร์ใน `vault-workspace/` มี `README.md` ของตัวเอง บอกว่าใครดูแล ขึ้นกับอะไร และรันยังไง — เข้าไปอ่านก่อนแตะโค้ดในโมดูลนั้น

## ใครทำโมดูลไหน

ทีมนี้มี **4 คน** — ดูรายละเอียดเหตุผลเต็มๆ ที่ `docs/00-capstone-brief.md` §3.6:

| โมดูล | คนดูแล |
|---|---|
| `vault-core` (descriptor + derivation) | คนที่ 1 |
| `vault-core` (PSBT + policy engine) | คนที่ 2 |
| `custody-service` + `lender-signer-cli` + `monitor-service` | คนที่ 3 |
| `mobile-signer-ffi` (hot wallet + vault signer — ขอบเขตใหญ่ที่สุดในทีม) | คนที่ 4 |
| `jade-ble` + `trezor-ble` + `vault-core::hw` (Jade และ Trezor Safe 7 ผ่าน BLE — งานของ wallet-first pivot นอกแผนแบ่งงาน 4 คนข้างบน) | @phoovich |

`vault-core` เป็นจุดวิกฤต — ทุกโมดูลอื่นพึ่งพามันโดยตรงหรือผ่าน invariant ที่มันกำหนด ส่วน `policy` module ข้างในคือโค้ดที่เสี่ยงที่สุดในทั้งโปรเจกต์ (อ่าน `.claude/skills/policy-engine-review/SKILL.md` ก่อนแก้) — เป็นเหตุผลที่ยังคงให้ 2 คนดูแลแยกกันแม้ทีมจะเหลือ 4 คน คนที่ 3 ดูแล 3 โมดูลพร้อมกัน แต่จังหวะงานถูกออกแบบให้ทยอยทำทีละโมดูล ไม่ใช่พร้อมกันหมด (ดู `.claude/agents/platform-services.md`)

## เริ่มรันโค้ดยังไง

**Rust workspace** (`vault-core`, `custody-service`, `mobile-signer-ffi/rust`, `lender-signer-cli`, `monitor-service`):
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
- `.claude/agents/` — 1 agent ต่อคน/ขอบเขตงาน (`vault-core-descriptor`, `vault-core-policy`, `platform-services`, `mobile-signer`) ใช้ agent ที่ตรงกับโมดูลที่กำลังทำ
- `.claude/skills/` — ความรู้ร่วม: `bitcoin-fundamentals` (พื้นฐาน Bitcoin), `policy-engine-review` (checklist รีวิว policy engine), `testnet-workflow` (วิธีทดสอบบน testnet), `design-tokens` (ดีไซน์ระบบของแอป), `organize-vault-send` (เช็คการส่งเงินจาก wallet หลายกุญแจ)

`AGENTS.md` เป็นไฟล์คำสั่งกลาง Codex, Cursor, Kimi และ coding agent ตัวอื่นอ่านไฟล์นี้ตรง ๆ ส่วน `CLAUDE.md` เป็น stub ที่ import ไฟล์นั้นให้ Claude Code โหลดข้อความเดียวกัน ดังนั้นให้แก้ข้อความกลางที่ `AGENTS.md` ที่เดียว Claude Code ใช้ agent ใน `.claude/agents/` เป็น subagent ได้เลย ส่วน agent ตัวอื่นให้อ่านไฟล์ที่ตรงกับโมดูลตามตารางใน `AGENTS.md` และ `.agents/skills` เป็น symlink ไป `.claude/skills` สำหรับเครื่องมือที่อ่านแค่ path นั้น หลังแก้ไฟล์เหล่านี้ให้รัน `python3 -I scripts/check-agent-context.py`

## กฎที่ต้องรู้ก่อนเริ่ม

- **LTV และราคาบังคับขาย (liquidation price) ต้องคำนวณเสมอ ห้าม hardcode** — ดูเหตุผลใน `docs/design-notes.md`
- **การเปลี่ยนแปลงใน `policy` module ของ vault-core ต้องมีคนรีวิว 2 คนเสมอ** ไม่ใช่แค่คนเขียน
- **State machine transition ใน `custody-service` ต้อง idempotent** — ส่ง request ซ้ำต้องไม่ทำให้เกิด double-spend
- อย่าเริ่มสร้าง UniFFI/native binding ล่วงหน้าก่อน `vault-core` เสร็จ — ใช้ mock ไปก่อน

## ติดขัดตรงไหน

เช็ค `docs/05-progress-and-next-steps.md` ก่อนว่ามีคนทำหรือวางแผนไว้แล้วหรือยัง ถ้าไม่แน่ใจเรื่อง scope หรือ ownership ถามในทีมก่อนเริ่มลงมือ
