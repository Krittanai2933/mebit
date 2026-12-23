---
name: verify-device-signatures
description: >-
  Use when a change touches vault-core/src/hw/psbt_check.rs, or the Jade or Safe 7
  code that calls it: verify_device_signatures,
  verify_device_signatures_preserving_host_psbt, signing_policy. Runs the real check
  on every device answer in a bounded set and fails if it accepts anything but the
  device's own valid signatures on the transaction the host asked it to sign.
---

# Verify device signatures

**Property.** A PSBT that a Jade or a Safe 7 returns is accepted exactly when it is the host's transaction with new valid signatures by the keys the host lists as that device's. No earlier signature is lost or replaced, every key of the device has a signature, and at least one signature is new. What comes back to the caller is the host's PSBT plus those signatures and nothing else.

**Harm.** The wallet takes a signature on a payment nobody reviewed, credits a device with a signature it did not make, loses a cosigner's signature, or refuses a device that signed correctly.

The two devices differ in one rule. On the Safe 7 path (`verify_device_signatures`) any change outside the signature fields refuses the answer. On the Jade path (`verify_device_signatures_preserving_host_psbt`) a change to data outside the transaction is dropped and the host's data is kept, because a Jade rewrites metadata when it serializes. A change to the transaction refuses on both.

## When to run

Run this when a change touches any of these:

- `vault-workspace/vault-core/src/hw/psbt_check.rs`
- `vault-workspace/vault-core/src/hw/psbt_check_exhaustive.rs`
- which of the two functions `verify_signed_psbt` in `hw/jade.rs`, or the end of signing in `hw/trezor/bitcoin.rs`, calls, and with which PSBT and fingerprint
- the `bitcoin` or `secp256k1` version in `vault-workspace/Cargo.lock`

Leave it alone when the diff touches none of them.

## Run

From `vault-workspace`:

```bash
cargo test --release -p vault-core psbt_check_exhaustive -- --nocapture
```

About 15 seconds, with no tool beyond cargo. It must say `4 passed`. Keep `--release`: a plain `cargo test` runs only `two_taproot_inputs` and skips the other three, which are slow in a debug build. A green `cargo test` is not this check.

## Bounds

Every case has two inputs, two outputs and real signatures from fixed keys. The four tests are the four pairs of input kinds. Together they walk 15,209,024 answers, of which 3,256 must be accepted.

- **ECDSA input**, a P2WSH 2-of-3 with two listed keys: device and cosigner, cosigner only, or both the device's. Each key had no signature or a valid one before. It comes back with none, a valid one, another valid one, one over the other input, one over another transaction, one of type NONE, or a valid one labelled NONE.
- **Taproot input**, BIP86 key path: the device's or a cosigner's. The same states with an explicit ALL in place of NONE, and one by the untweaked internal key.
- **Extra signature**, at most one per input: by an unlisted key, under the key's uncompressed form, or in the other algorithm's field. A Taproot input takes only the last.
- **Change outside the signature fields**, at most one per answer: 10 to the transaction (amount, address, output added, dropped or swapped, input dropped, outpoint, sequence, lock time, version) and 24 to the PSBT's other data. These are crossed with the answers that have no extra signature and, for ECDSA, the device and cosigner keys.

`must_accept` holds the property in the alphabet's own words. It never looks at a PSBT, so it cannot repeat a mistake of the code. Do not rewrite it to call or copy `psbt_check.rs`.

## What a failure means

Each failed test prints the count and the five violations nearest an honest answer. Read one as a story: what the host PSBT held (`before`), what the device answered (`after`, `extra`), and what else it changed (`change`).

- `ACCEPTED an answer it must refuse`: a forged or wrong answer gets through. Treat it as a security bug.
- `accepted, but not as the host PSBT plus signatures`: device data reached the caller.
- `refused an honest answer`: a correctly signed payment is stuck.
- `modeling error`: the test is wrong, not the product. Either the alphabet changed size, or a `Change` no longer changes anything.

To tell a real bug from a mistake in the test, write the plainest violation as a plain test beside the ones in `psbt_check.rs`. If the promise above says that answer should be refused and the code takes it, it is a bug. Report it. Do not weaken `must_accept` or drop a letter from the alphabet to turn the test green.

## Proving the check can still fail

From the repo root:

```bash
python3 -I .claude/skills/verify-device-signatures/breaks.py
```

It removes 18 rules one at a time from a temporary copy of `psbt_check.rs` and runs the two mixed-input tests on each. It takes a minute or two and must end with `18 of 18 breaks caught`. Run it after any edit to either file.

- `MISSED`: the check no longer watches that rule. Fix the check.
- `STALE`: the rule's text in `psbt_check.rs` changed. Update that entry in `BREAKS` so it still removes the same rule.
- `DID NOT RUN`: the broken copy did not compile. Fix the entry's replacement text.

## When the rule is meant to change

Change the property at the top of this file first, then `must_accept`, then the alphabet, then the code. A new accepted signature form, such as a Taproot script path, is a new `Sig`, `Extra` or `Input` letter. A new rule in the code gets an entry in `BREAKS`. Copy the new counts into the four tests only after you can explain the difference. AGENTS.md also asks for a reviewer other than the author and for new adversarial cases.

## Coverage

| | |
|---|---|
| Sync commit | `8b47f0f` |
| Check | `vault-workspace/vault-core/src/hw/psbt_check_exhaustive.rs` |
| Verified | `psbt_check.rs`: `verify_device_signatures`, `verify_device_signatures_preserving_host_psbt`, `verify_device_signatures_inner` |
| Only as those call it | `psbt_check.rs`: `signing_policy`, on host PSBTs that it allows |
| Callers, read and not run | `hw/jade.rs`: `verify_signed_psbt`. `hw/trezor/bitcoin.rs`: the call that ends signing |

To see whether the code moved since:

```bash
git diff 8b47f0f -- vault-workspace/vault-core/src/hw/psbt_check.rs
```

Move the sync commit only after you have read that diff against the property, and both commands above pass at the new commit.

## Left out

- This is every case in the alphabet, not a proof for every PSBT. More than two inputs, two changes at once and arbitrary bytes are outside it.
- Host PSBTs that `signing_policy` must refuse. The `signing_policy_*` tests in `psbt_check.rs` cover those.
- Earlier signatures. The code keeps them unchanged and does not verify them, so a bad one already in the host PSBT stays there.
- Which error is returned. The tests in `psbt_check.rs` pin those.
- Whether the host's transaction is the one the user meant. That is `review` in `vault-workspace/mobile-signer-ffi/rust/src/spend.rs`, with its own attack table.
- The signature mathematics, which is libsecp256k1's.

Kani 0.69.0 was tried first, on 2026-12-23, because it could cover every value and not a list. Its smallest question about this function, one input with another output amount, did not finish in 150 seconds. The PSBT's `BTreeMap`s were still being unrolled, and Kani cannot read libsecp256k1's C code.
