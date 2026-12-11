---
name: testnet-workflow
description: How to test this project's flows against real Bitcoin testnet instead of mocks — getting testnet coins, inspecting wallet addresses and transactions, and what "definition of done" actually requires. Use when integration-testing vault-core, the Jade or Trezor Safe 7 hardware tests, or the mobile-signer-ffi app.
---

# Testnet workflow

This project's definition of done requires running on real Bitcoin testnet (testnet4), not mocks. Every module that touches a live transaction should be exercised against testnet before being called complete, not just against unit-test fixtures.

## Getting testnet coins

Use a testnet faucet to fund a test wallet, then send from there to a wallet address your code generates. (Search for a current "bitcoin testnet4 faucet" — faucet addresses change over time; don't hardcode one into project docs.) Keep a small pool of pre-funded testnet UTXOs around for the team to reuse rather than everyone faucet-hunting individually.

## Inspecting wallet addresses and transactions

Use a testnet4 Esplora block explorer (the app's own node connectivity is Esplora-based too) to confirm:
- a generated wallet address matches the expected descriptor (same address every time for the same inputs — descriptor generation must be deterministic)
- a broadcast PSBT actually confirms on-chain with the expected outputs
- the user can independently verify their own wallet's balance without going through any mebit server — this is a core self-custody requirement, not just a testing convenience

## What "tested on testnet" means per module

- **vault-core**: descriptors it generates should produce addresses that a block explorer recognizes as valid P2WSH multisig.
- **jade-ble / trezor-ble**: the `wallet-e2e` runner in their examples signs and broadcasts real testnet4 spends from a Jade and a Trezor Safe 7. `vault-workspace/wallet-e2e/README.md` has the commands, and `vault-workspace/wallet-e2e-audit/verification.md` records the results.
- **mobile-signer-ffi**: the app's receive and send flows, single-sig and several-key, should show a real testnet address and a real confirmation, not fixture data.

## Company-provided support

The company provides a sandbox testnet environment and CI — check with the mentor before standing up ad hoc infrastructure that might duplicate it.
