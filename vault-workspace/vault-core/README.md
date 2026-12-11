# vault-core

**Owners**: person 1 and person 2. Everyone else reads this crate; only these two write to it without a second reviewer.

**Depends on**: nothing in this workspace. Everything else depends on this.

## Responsibilities

- `descriptor` — `build_multisig_descriptor` / `build_multisig_descriptor_on` build the P2WSH M-of-N `wsh(sortedmulti(...))` descriptor over any number of xpubs for a `Branch` (receive `/0/*` or change `/1/*`); `derive_address_at` derives its address at an index
- `derivation` — `derive_account_xpub` derives the `change/index` child of an account xpub as a `DerivedKey`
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

Everything in the crate runs on real types: `bitcoin = "0.32"` and `miniscript = "13"`. The lending leg's three-party descriptor, `psbt` and `policy` modules were removed on 2026-12-11 and are archived at the git tag `lending-archive-2026-12-11`.
