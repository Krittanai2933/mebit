# mebit — project guide for coding agents

Bitcoin self-custody wallet for Thai users, built by a 4-person capstone team. The product is **wallet-first**: general self-custody, single-sig and M-of-N multisig over any mix of key holders (this phone, a Jade, a Trezor Safe 7). Buy-sell may come later on top of the wallet. The lending leg (a fixed 2-of-3 borrower / platform / lender vault) was removed on 2026-12-11. Its code and docs are archived at the git tag `lending-archive-2026-12-11` and may return later.

Start with [`docs/07-product-vision-mebit.md`](docs/07-product-vision-mebit.md) (north star) and [`docs/09-wallet-mvp-buildplan.md`](docs/09-wallet-mvp-buildplan.md) (what's actually being built right now, phase 0-3). [`docs/00-README.md`](docs/00-README.md) indexes the full doc set.

## Layout

- `docs/` — numbered doc set (`00`-`10`); see `docs/00-README.md` for what each file covers
- `design-reference/` — mebit/Mapboss design tokens and fonts (for `mobile-signer-ffi`)
- `vault-workspace/` — the Rust workspace; `cargo build`/`cargo test` from here. Four crates (`vault-core`, `mobile-signer-ffi`, `jade-ble`, `trezor-ble`), each with its own `README.md` with owner/deps/responsibilities. `wallet-e2e/` is not a crate: the Jade and Trezor hardware tests (`jade-ble`'s and `trezor-ble`'s examples) pull it in with `#[path]`, and `wallet-e2e-audit/` holds its design and verification notes. `jade-ble` and `trezor-ble` sit outside `default-members` (btleplug needs libdbus on Linux): reach them with `-p jade-ble` / `-p trezor-ble`. vault-core's Trezor protocol is behind its non-default `trezor` feature (`cargo test -p vault-core --features trezor`). Don't run cargo commands from the repo root, there's no top-level `Cargo.toml`.
- `.claude/`, `.agents/skills` and `scripts/` hold the agent context and its check. See Agent context below.

## Agent context

Module briefs live in `.claude/agents/` and skills in `.claude/skills/`. Claude Code loads both itself and runs each brief as a subagent, so prefer the matching one when working inside a module. Any other agent reads the matching brief before working in that module, and a skill when its description fits the task. Edit skills under `.claude/skills/` only, because `.agents/skills` is a link to it for tools that read just that path. Keep module rules out of nested `AGENTS.md` files, because Claude Code ignores them.

| Brief | Covers |
|---|---|
| `.claude/agents/vault-core-descriptor.md` | `vault-core/src/lib.rs`, descriptor and derivation |
| `.claude/agents/mobile-signer.md` | `mobile-signer-ffi` |

Skills (each one's `description` says when to use it):

- `.claude/skills/bitcoin-fundamentals/SKILL.md`
- `.claude/skills/testnet-workflow/SKILL.md`
- `.claude/skills/design-tokens/SKILL.md`
- `.claude/skills/organize-vault-send/SKILL.md`
- `.claude/skills/verify-device-signatures/SKILL.md`
- `vault-workspace/mobile-signer-ffi/app/.claude/skills/verify/SKILL.md` drives the mobile app on an emulator or simulator and applies only under `vault-workspace/mobile-signer-ffi/app`. Agents that read only `.agents/skills` do not list it, so read it before verifying app changes.

## Module dependency order

`vault-core` has no in-workspace dependencies and is depended on by everything else. Treat changes to `vault-core`'s public interface (`descriptor`, `derivation`, `keys` and `hw` signatures) as breaking changes — check who else in `vault-workspace/` calls them before changing signatures.

`vault-core` also has `keys` (shared `VaultKey`/`KeySourceType`/`HwVendor` data model, using real `bitcoin::bip32` types) and `hw` (hardware-wallet clients, each a protocol with no I/O: `hw::jade` for the Jade, transport crate `jade-ble`; `hw::trezor` for the Trezor Safe 7 and no other Trezor model, transport crate `trezor-ble`; `hw::psbt_check`, shared by both, checks what a device signed) — added 2026-08-25 when the crate moved to M-of-N.

## The check before signing is security-critical

`vault-core/src/hw/psbt_check.rs` and the PSBT checks in `vault-workspace/mobile-signer-ffi/rust/src/spend.rs` are what stop a key from signing a transaction that pays the wrong output or the wrong change. A bug here moves coins wrongly. It is not a UI glitch. Any change to them:

- needs review from someone other than its author
- comes with new adversarial test cases (wrong address, wrong amount, an extra output, change that isn't the wallet's), not only happy-path tests. For a several-key wallet's send, also follow `.claude/skills/organize-vault-send/SKILL.md`. For `psbt_check.rs`, also follow `.claude/skills/verify-device-signatures/SKILL.md`

## Conventions

- Don't build UniFFI/mobile app scaffolding speculatively ahead of `vault-core`'s interface stabilizing — mock it instead (see `vault-workspace/mobile-signer-ffi/README.md`).
- When a doc spec and the existing code disagree (e.g. derivation path format, field types) and it's not obviously a typo, don't pick one yourself — flag it as an open item in `docs/04-open-items.md`, add its row to the status table at the top of that file, and ask, per the pattern already used there. Read that table first when you need the state of the open items, not the whole file.
- After editing `AGENTS.md`, `CLAUDE.md`, a skill or a brief, run `python3 -I scripts/check-agent-context.py`. It exits 1 and names the fix for each problem.

## Out of scope

Legal/regulatory compliance (SEC/BOT) is the company's responsibility, not this codebase's. Don't design around solving it.
