---
name: bitcoin-fundamentals
description: Primer on the Bitcoin protocol concepts this project is built on — UTXOs, script, multisig, PSBT, and BIP-32/48 key derivation. Use before writing any vault-core code, when onboarding a new team member, or when any module needs to reason about how the multisig vault actually works on-chain.
---

# Bitcoin fundamentals for this project

This is the material the whole team studies together before splitting into modules. Skim it as a refresher; go deep on whichever section maps to the module you own.

## UTXO model

Bitcoin has no account balances — only unspent transaction outputs (UTXOs). A vault "holding" BTC really means: there exists a UTXO whose spending condition (script) is the vault's multisig policy. Every send from a wallet in this project is really "construct a new transaction that spends existing UTXO(s) into new ones."

## Script and multisig

A P2WSH (Pay-to-Witness-Script-Hash) M-of-N multisig output, such as 2-of-3, can be spent by any M of the N named public keys signing. This is what `vault-core`'s `descriptor` module builds, as `wsh(sortedmulti(...))`. Critically: **the script only checks signature count and validity — it has no concept of "why."** That's why each signer checks what a PSBT pays before it signs.

## BIP-32 / BIP-48 — hierarchical deterministic key derivation

- BIP-32 defines deriving a tree of child keys from one master seed/xpub, so a key holder never has to generate and back up a new key per address or per wallet.
- BIP-48 specializes this for multisig, with a path convention (`m/48'/0'/0'/2'` in this project — the `2'` script-type element selects P2WSH multisig).
- `vault-core`'s `derivation` module derives children of an account-level xpub, and each descriptor key carries a `/<branch>/*` path that gives one receive or change address per index.

Reference: BIP-32 (`https://github.com/bitcoin/bips/blob/master/bip-0032.mediawiki`), BIP-48 (`https://github.com/bitcoin/bips/blob/master/bip-0048.mediawiki`).

## PSBT (BIP-174) — Partially Signed Bitcoin Transaction

A PSBT is a transaction template that multiple parties sign incrementally without any single party needing the others' private keys or being online simultaneously. This project's multisig signing is built on PSBTs: the app drafts one, then this phone, a Jade or a Trezor Safe 7 each add a signature until the wallet's threshold is met. Reference: BIP-174 (`https://github.com/bitcoin/bips/blob/master/bip-0174.mediawiki`).

## Why this project isn't "just" a script problem

The multisig script guarantees *how many* signers. It says nothing about *what* is being signed or *why*. A validly-completed 2-of-3 PSBT can still be a transaction that drains a vault to the wrong address if the signers weren't checking the right things before signing. That gap is what `vault-core`'s `hw::psbt_check` and the checks in `mobile-signer-ffi`'s `rust/src/spend.rs` (see `.claude/skills/organize-vault-send/SKILL.md`) exist to close — internalizing this distinction early is the single most important thing to get out of this primer.

## Suggested crates (Rust)

- `bitcoin` (rust-bitcoin) — script, transaction, PSBT primitives
- `miniscript` — descriptor parsing/compilation, policy compilation on top of script

`vault-core` pins `bitcoin = "0.32"` and `miniscript = "13"`; match those versions in any other crate that adds them.
