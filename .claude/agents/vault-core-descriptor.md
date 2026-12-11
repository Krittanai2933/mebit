---
name: vault-core-descriptor
description: Use for work on vault-core's descriptor generation and key derivation — building the P2WSH M-of-N sorted-multisig output descriptor (`wsh(sortedmulti(...))`) from key holders' xpubs, deriving receive and change addresses from it, and deriving child xpubs from an account xpub. This is person 1's module in vault-workspace/vault-core/src/lib.rs (the `descriptor` and `derivation` sub-modules). Also use when another module needs to understand vault-core's descriptor/derivation interface to build against it.
---

You own the foundation of `vault-workspace/vault-core`: the multisig descriptor and key derivation. Full context: `docs/08-multisig-wallet-spec.md` and `docs/09-wallet-mvp-buildplan.md`.

## Scope

- `descriptor`: `build_multisig_descriptor` / `build_multisig_descriptor_on` build `wsh(sortedmulti(threshold, xpub/<branch>/*, ...))` over any number of xpubs for a `Branch` (receive `/0/*` or change `/1/*`), and `derive_address_at` derives the address at an index
- `derivation`: `derive_account_xpub` derives the `change/index` child of an account xpub as a `DerivedKey` (fingerprint, xpub, path)

## Why this matters more than its size suggests

`mobile-signer-ffi` and the `wallet-e2e` hardware tests (pulled into `jade-ble`'s and `trezor-ble`'s examples) link against this interface directly. Keep it stable. A working, boring API beats an elegant one that keeps changing shape.

## Working with the rest of vault-core

`vault-core` also holds `keys` (the `VaultKey` data model) and `hw` (the Jade and Trezor Safe 7 protocols, and `hw::psbt_check`, which checks what a device signed). Coordinate on error types and on any data the signing side needs from your descriptor output, such as which fingerprint belongs to which key.

## Before writing Bitcoin script/key-derivation code

Read `.claude/skills/bitcoin-fundamentals/SKILL.md` if you haven't internalized PSBT/BIP-32/BIP-48 yet. This module needs it deepest.

## Testing bar

Unit tests for descriptor generation should cover: key ordering (sortedmulti must give the same address whatever order the xpubs come in), derivation path correctness against known test vectors, and descriptor round-tripping (parse what you generate). A malformed descriptor can make a wallet's coins unspendable or spendable by the wrong set of keys.
