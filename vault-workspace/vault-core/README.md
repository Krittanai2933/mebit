# vault-core

**Owners**: person 1 (descriptor + key derivation) and person 2 (PSBT + policy engine) — `docs/00-capstone-brief.md` §3.6. Everyone else reads this crate; only these two write to it without a second reviewer.

**Depends on**: nothing in this workspace. Everything else depends on this.

## Responsibilities

- `descriptor` — P2WSH 2-of-3 multisig output descriptor from the borrower/platform/lender pubkeys
- `derivation` — BIP-48 child pubkey derivation (`m/48'/0'/0'/2'`) from an account xpub
- `psbt` — PSBT construction and validation
- `policy` — verifies a PSBT's outputs match the reason it was submitted for signing, before any key signs it
- `keys` — shared key data model (`VaultKey`/`KeySourceType`/`HwVendor`) for the M-of-N wallet-first pivot; real `bitcoin::bip32` types, plus real BIP-39 → BIP-32 derivation (mnemonic → seed → account xpub)
- `hw` — hardware-wallet clients, each a device protocol with no I/O inside. Owner: @phoovich (wallet-first pivot work, outside the 4-way split).
  - `hw::jade::JadeSession`: the Jade's CBOR-RPC protocol; BLE transport in the `jade-ble` crate.
  - `hw::trezor::TrezorSession` (feature `trezor`, off by default): the Trezor Safe 7 over the Trezor-Host Protocol, on Trezor's own `trezor-thp` crate and generated protobuf bindings. It accepts exactly the Safe 7 (`T3W1`), checked twice per connection, and co-signs only P2WSH `sortedmulti` vault spends. BLE transport in the `trezor-ble` crate.
  - `hw::psbt_check`: what both clients run on a PSBT a device returns. It must be the PSBT that was sent plus valid signatures from the expected key, and nothing else.

## Why this is the critical path

Every other module (`custody-service`, `mobile-signer-ffi`, `lender-signer-cli`, and eventually `monitor-service`) links against this crate or depends on the invariants it encodes. If the descriptor/PSBT interface is still shifting past week 4, downstream work stalls — see the timeline in `../../docs/00-capstone-brief.md` §4.

## The policy module is security-critical

The multisig script only enforces *how many* signatures; `policy` is what enforces *why*. Any change here needs two-person review (that's why it has two owners) and should grow the adversarial test suite alongside the feature — see `../../.claude/skills/policy-engine-review/SKILL.md`.

## Getting started

```
cargo test -p vault-core
```

`psbt`, `policy`, `derivation::derive_child_pubkey` and the three-party `descriptor::build_descriptor` are still a **simplified skeleton**: plain strings/structs stand in for real Bitcoin types (no actual script, keys, or signatures), but the public shapes and the policy engine's authorization logic are the real thing — `PolicyEngine::authorize` already enforces default-deny with adversarial tests for wrong address, wrong amount, wrong loan, and a legit output plus a siphoned extra output. `custody-service` and `lender-signer-cli` already depend on `psbt::UnsignedPsbt` and `policy::SigningReason` as their shared interchange format.

`descriptor::build_multisig_descriptor`/`derive_address_at`, `derivation::derive_account_xpub`, `keys` and `hw` already run on real types. `bitcoin = "0.32"` / `miniscript = "13"` are enabled, and `descriptor`, `derivation`, `keys` and `hw` use them — the next step is swapping the remaining mock internals in `descriptor`/`derivation`/`psbt` for real ones — the function signatures shouldn't need to change much, and `policy`'s tests should keep passing against the real `Psbt` type with minimal edits.
