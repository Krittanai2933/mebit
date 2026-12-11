# vault-core

**Owners**: person 1 (descriptor + key derivation) and person 2 — `docs/00-capstone-brief.md` §3.6. Everyone else reads this crate; only these two write to it without a second reviewer.

**Depends on**: nothing in this workspace. Everything else depends on this.

## Responsibilities

- `descriptor` — the P2WSH `sortedmulti` descriptor of an M-of-N wallet from its keys' account xpubs, and its receive and change addresses
- `derivation` — non-hardened `<change>/<index>` derivation beneath an account xpub
- `keys` — shared key data model (`VaultKey`/`KeySourceType`/`HwVendor`) for the M-of-N wallet-first pivot; real `bitcoin::bip32` types, plus real BIP-39 → BIP-32 derivation (mnemonic → seed → account xpub)
- `hw` — hardware-wallet clients, each a device protocol with no I/O inside. Owner: @phoovich (wallet-first pivot work, outside the 4-way split).
  - `hw::jade::JadeSession`: the Jade's CBOR-RPC protocol; BLE transport in the `jade-ble` crate.
  - `hw::trezor::TrezorSession` (feature `trezor`, off by default): the Trezor Safe 7 over the Trezor-Host Protocol, on Trezor's own `trezor-thp` crate and generated protobuf bindings. It accepts exactly the Safe 7 (`T3W1`), checked twice per connection, and co-signs only P2WSH `sortedmulti` vault spends. BLE transport in the `trezor-ble` crate.
  - `hw::psbt_check`: what both clients run on a PSBT a device returns. It must be the PSBT that was sent plus valid signatures from the expected key, and nothing else.

## Why this is the critical path

Every other crate in this workspace (`mobile-signer-ffi`, `jade-ble`, `trezor-ble`) links against this crate or depends on the invariants it encodes, so a change to its public interface is a breaking change for them.

## Getting started

```
cargo test -p vault-core
```

Everything here runs on real `bitcoin = "0.32"` / `miniscript = "13"` types. The lending modules (`psbt`, `policy` and the three-party descriptor) were removed and are archived at tag `lending-archive-2026-12-11`.
