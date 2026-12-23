#!/usr/bin/env python3
"""Prove that the exhaustive device-signature check can fail.

Removes one rule at a time from a temporary copy of psbt_check.rs and expects
the check to go red. The repo's own files are only read.

  python3 -I .claude/skills/verify-device-signatures/breaks.py
"""
import concurrent.futures
import pathlib
import re
import shutil
import subprocess
import sys
import tempfile

WORKSPACE = pathlib.Path(__file__).resolve().parents[3] / "vault-workspace"
CHECK = "vault-core/src/hw/psbt_check.rs"
LANES = 4
# Quick to rebuild after each break; the dependencies stay fully optimized.
MANIFEST = """[workspace]
resolver = "2"
members = ["vault-core"]
[profile.release]
opt-level = 1
incremental = true
[profile.release.package."*"]
opt-level = 3
"""
TEST = ["cargo", "test", "--offline", "--release", "-p", "vault-core", "--lib"]

# (rule removed, exact text in psbt_check.rs, text in its place)
BREAKS = [
    ("the transaction must be the host's",
     "if signed.unsigned_tx != unsigned.unsigned_tx\n        || signed.inputs.len()",
     "if signed.inputs.len()"),
    ("Safe 7 path: nothing but signatures may change",
     "if !preserve_host_psbt && stripped != *unsigned {",
     "if false && stripped != *unsigned {"),
    ("Jade path: return the host PSBT, not the device's",
     "    if !preserve_host_psbt {\n        return Ok(signed);",
     "    if true {\n        return Ok(signed);"),
    ("an earlier ECDSA signature must stay",
     "after.partial_sigs.get(key) == Some(signature)",
     "{ let _ = (key, signature); true }"),
    ("an earlier Taproot signature must stay",
     ".is_some_and(|signature| after.tap_key_sig != Some(signature))",
     ".is_some_and(|_| false)"),
    ("an ECDSA signature must be by a key of the device",
     "if !key.compressed || !ours.contains(&key.inner) {",
     "if !key.compressed {"),
    ("an ECDSA key must be compressed",
     "if !key.compressed || !ours.contains(&key.inner) {",
     "if !ours.contains(&key.inner) {"),
    ("an ECDSA signature must be ALL",
     "if signature.sighash_type != EcdsaSighashType::All\n                || signature.sighash_type != sighash_type\n                || secp",
     "let _ = sighash_type;\n            if secp"),
    ("an ECDSA signature must verify",
     ".verify_ecdsa(&message, &signature.signature, &key.inner)\n                    .is_err()",
     ".verify_ecdsa(&message, &signature.signature, &key.inner)\n                    .is_err() && false"),
    ("an ECDSA signature must be over its own input",
     ".sighash_ecdsa(index, &mut sighashes)",
     ".sighash_ecdsa(0, &mut sighashes)"),
    ("an ECDSA input takes no Taproot signature",
     "if after.tap_key_sig != before.tap_key_sig {",
     "if false {"),
    ("a Taproot input takes no ECDSA signature",
     "if after.partial_sigs != before.partial_sigs {",
     "if false {"),
    ("a Taproot signature must be by a key of the device",
     "if *owner != signer {",
     "if false {"),
    ("a Taproot signature must be DEFAULT",
     "if signature.sighash_type != TapSighashType::Default\n                    || secp",
     "if secp"),
    ("a Taproot signature must verify",
     "output_key)\n                        .is_err()",
     "output_key)\n                        .is_err() && false"),
    ("every key of the device must sign",
     "        .iter()\n            .all(|ours| after",
     "        .iter()\n            .any(|ours| after"),
    ("every input of the device must be signed",
     "if let Some(input) = first_unsigned_input {",
     "if let Some(input) = first_unsigned_input.filter(|_| false) {"),
    ("at least one signature must be new",
     "if added == 0 {",
     "if false {"),
]


def prepare(roots):
    first = roots[0]
    shutil.copytree(WORKSPACE / "vault-core", first / "vault-core")
    shutil.copy(WORKSPACE / "Cargo.lock", first)
    (first / "Cargo.toml").write_text(MANIFEST)
    subprocess.run(TEST + ["--no-run"], cwd=first, check=True, capture_output=True)
    for root in roots[1:]:
        shutil.copytree(first, root)


def lane(root, breaks, source):
    results = []
    for rule, old, new in breaks:
        if source.count(old) != 1:
            results.append((rule, "STALE", "its text is in psbt_check.rs %d times, not once" % source.count(old)))
            continue
        (root / CHECK).write_text(source.replace(old, new))
        run = subprocess.run(
            TEST + ["--", "psbt_check_exhaustive::ecdsa_then_taproot", "psbt_check_exhaustive::taproot_then_ecdsa"],
            cwd=root, capture_output=True, text=True)
        out = run.stdout + run.stderr
        plainest = re.search(r"plainest=(.*)", out)
        if plainest:
            results.append((rule, "caught", plainest.group(1)))
        elif run.returncode == 0:
            results.append((rule, "MISSED", "the check stayed green"))
        else:
            results.append((rule, "DID NOT RUN", out[-1500:]))
    return results


def main():
    source = (WORKSPACE / CHECK).read_text()
    with tempfile.TemporaryDirectory(prefix="psbt-breaks-") as tmp:
        roots = [pathlib.Path(tmp) / str(i) for i in range(LANES)]
        prepare(roots)
        with concurrent.futures.ThreadPoolExecutor(LANES) as pool:
            lanes = [pool.submit(lane, root, BREAKS[i::LANES], source) for i, root in enumerate(roots)]
            results = [r for done in lanes for r in done.result()]
    for rule, verdict, detail in results:
        print("%s: %s\n    %s" % (verdict, rule, detail))
    caught = sum(verdict == "caught" for _, verdict, _ in results)
    print("%d of %d breaks caught" % (caught, len(BREAKS)))
    return 0 if caught == len(BREAKS) else 1


if __name__ == "__main__":
    sys.exit(main())
