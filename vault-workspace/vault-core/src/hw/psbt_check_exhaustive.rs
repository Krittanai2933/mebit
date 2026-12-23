//! Runs the real `psbt_check` functions on every device answer in a bounded
//! alphabet, with real signatures, and compares each verdict with a rule
//! written from the promise and not from the code. The bounds, how to read a
//! failure and the breaks this must catch are in
//! `.claude/skills/verify-device-signatures/SKILL.md`.

use std::fmt;
use std::sync::{LazyLock, Mutex};

use bitcoin::bip32::{ChildNumber, DerivationPath, Fingerprint};
use bitcoin::hashes::Hash;
use bitcoin::key::TapTweak;
use bitcoin::psbt::raw;
use bitcoin::secp256k1::{Keypair, Message, Secp256k1, SecretKey};
use bitcoin::sighash::{Prevouts, SighashCache};
use bitcoin::{
    Amount, EcdsaSighashType, OutPoint, Psbt, PublicKey, ScriptBuf, Sequence, TapSighashType,
    Transaction, TxIn, TxOut, Txid, Witness, absolute, ecdsa, script, taproot, transaction,
};

use super::psbt_check::{verify_device_signatures, verify_device_signatures_preserving_host_psbt};

fn device() -> Fingerprint {
    Fingerprint::from([0xd1; 4])
}

fn cosigner() -> Fingerprint {
    Fingerprint::from([0xc2; 4])
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Sig {
    Absent,
    /// Right key, this input, this transaction, ALL or DEFAULT.
    Valid,
    /// As valid as `Valid`, with other bytes: the same key signed again.
    SignedAgain,
    /// The right key signed the other input.
    OtherInput,
    /// The right key signed a transaction that pays another amount.
    OtherTransaction,
    /// Valid for a sighash type the wallet does not use: NONE for ECDSA, an
    /// explicit ALL for Taproot.
    OtherSighash,
    /// `Valid`'s signature, labelled with that other sighash type.
    Mislabelled,
    /// Taproot only: the internal key signed without the BIP86 tweak.
    Untweaked,
}

const ECDSA_SIGS: [Sig; 7] = [
    Sig::Absent,
    Sig::Valid,
    Sig::SignedAgain,
    Sig::OtherInput,
    Sig::OtherTransaction,
    Sig::OtherSighash,
    Sig::Mislabelled,
];
const TAPROOT_SIGS: [Sig; 8] = [
    Sig::Absent,
    Sig::Valid,
    Sig::SignedAgain,
    Sig::OtherInput,
    Sig::OtherTransaction,
    Sig::OtherSighash,
    Sig::Mislabelled,
    Sig::Untweaked,
];
/// What a signature field holds before the device sees the PSBT.
const PRIOR: [Sig; 2] = [Sig::Absent, Sig::Valid];

/// Whose the two keys of an ECDSA input are, as the host PSBT says.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Keys {
    /// Key 0 is the device's, key 1 a cosigner's.
    DeviceAndCosigner,
    /// Key 1 is a cosigner's and key 0 is not listed.
    CosignerOnly,
    /// Both are the device's.
    BothDevice,
}

/// A signature in a field where no signature is allowed.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Extra {
    Nothing,
    /// A valid one by a key the host PSBT does not list.
    UnlistedKey,
    /// Key 0's valid one, filed under the key's uncompressed form.
    UncompressedKey,
    /// One in the other algorithm's field.
    OtherAlgorithm,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Input {
    Ecdsa {
        keys: Keys,
        before: [Sig; 2],
        after: [Sig; 2],
        extra: Extra,
    },
    Taproot {
        device_owns: bool,
        before: Sig,
        after: Sig,
        extra: Extra,
    },
}

/// A change the device makes outside the signature fields.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Change {
    Nothing,
    OutputAmount,
    OutputAddress,
    OutputAdded,
    OutputDropped,
    OutputsSwapped,
    InputDropped,
    InputOutpoint,
    InputSequence,
    LockTime,
    Version,
    PrevoutAmount(usize),
    PrevoutDropped(usize),
    WitnessScript(usize),
    RedeemScript(usize),
    KeyOriginsDropped(usize),
    UnlistedKeyClaimed(usize),
    CosignerKeyClaimed(usize),
    SighashType(usize),
    FinalWitness(usize),
    TaprootInternalKey(usize),
    UnknownInputField(usize),
    OutputKeyOrigin,
    OutputWitnessScript,
    UnknownGlobalField,
}

const CHANGES: [Change; 34] = {
    use Change::*;
    [
        OutputAmount,
        OutputAddress,
        OutputAdded,
        OutputDropped,
        OutputsSwapped,
        InputDropped,
        InputOutpoint,
        InputSequence,
        LockTime,
        Version,
        PrevoutAmount(0),
        PrevoutAmount(1),
        PrevoutDropped(0),
        PrevoutDropped(1),
        WitnessScript(0),
        WitnessScript(1),
        RedeemScript(0),
        RedeemScript(1),
        KeyOriginsDropped(0),
        KeyOriginsDropped(1),
        UnlistedKeyClaimed(0),
        UnlistedKeyClaimed(1),
        CosignerKeyClaimed(0),
        CosignerKeyClaimed(1),
        SighashType(0),
        SighashType(1),
        FinalWitness(0),
        FinalWitness(1),
        TaprootInternalKey(0),
        TaprootInternalKey(1),
        UnknownInputField(0),
        OutputKeyOrigin,
        OutputWitnessScript,
        UnknownGlobalField,
    ]
};

impl Change {
    fn is_to_the_transaction(self) -> bool {
        use Change::*;
        matches!(
            self,
            OutputAmount
                | OutputAddress
                | OutputAdded
                | OutputDropped
                | OutputsSwapped
                | InputDropped
                | InputOutpoint
                | InputSequence
                | LockTime
                | Version
        )
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Path {
    /// `verify_device_signatures`, the Safe 7's: any other change refuses.
    Safe7,
    /// `verify_device_signatures_preserving_host_psbt`, the Jade's: a change
    /// outside the transaction is dropped and the host's data kept.
    Jade,
}

#[derive(Clone, Copy, PartialEq, Eq)]
struct Case {
    path: Path,
    inputs: [Input; 2],
    change: Change,
}

impl fmt::Display for Case {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "{:?} path, change {:?}", self.path, self.change)?;
        for (index, input) in self.inputs.iter().enumerate() {
            write!(f, "; input {index} {input:?}")?;
        }
        Ok(())
    }
}

enum Field {
    Refused,
    Unchanged,
    Added,
}

fn field(devices: bool, before: Sig, after: Sig) -> Field {
    match (before, after) {
        (Sig::Valid, Sig::Valid) | (Sig::Absent, Sig::Absent) => Field::Unchanged,
        (Sig::Absent, Sig::Valid | Sig::SignedAgain) if devices => Field::Added,
        _ => Field::Refused,
    }
}

/// The promise, in the alphabet's words and with no look at a PSBT: accept
/// exactly when the transaction is the host's, each new signature is a valid
/// one by a key the host lists as the device's, no earlier signature moved,
/// every key of the device signed, and at least one signature is new.
fn must_accept(case: &Case) -> bool {
    if case.change != Change::Nothing
        && (case.path == Path::Safe7 || case.change.is_to_the_transaction())
    {
        return false;
    }
    let mut added = false;
    for input in &case.inputs {
        let (fields, extra) = match *input {
            Input::Ecdsa {
                keys,
                before,
                after,
                extra,
            } => (
                vec![
                    (keys != Keys::CosignerOnly, before[0], after[0]),
                    (keys == Keys::BothDevice, before[1], after[1]),
                ],
                extra,
            ),
            Input::Taproot {
                device_owns,
                before,
                after,
                extra,
            } => (vec![(device_owns, before, after)], extra),
        };
        if extra != Extra::Nothing {
            return false;
        }
        for (devices, before, after) in fields {
            match field(devices, before, after) {
                Field::Refused => return false,
                Field::Unchanged => {}
                Field::Added => added = true,
            }
            if devices && after == Sig::Absent {
                return false;
            }
        }
    }
    added
}

/// Key `number` of input `input`: 0 and 1 are the input's keys (0 the Taproot
/// internal key), 2 the unlisted one.
fn secret(input: usize, number: usize) -> SecretKey {
    SecretKey::from_slice(&[(1 + input * 3 + number) as u8; 32]).unwrap()
}

fn public(input: usize, number: usize) -> PublicKey {
    static KEYS: LazyLock<[[PublicKey; 3]; 2]> = LazyLock::new(|| {
        let secp = Secp256k1::new();
        [0, 1].map(|input| {
            [0, 1, 2].map(|number| PublicKey::new(secret(input, number).public_key(&secp)))
        })
    });
    KEYS[input][number]
}

fn path(purpose: u32) -> DerivationPath {
    let hardened = |index| ChildNumber::Hardened { index };
    let normal = |index| ChildNumber::Normal { index };
    match purpose {
        86 => vec![hardened(86), hardened(1), hardened(0), normal(0), normal(0)],
        _ => vec![
            hardened(48),
            hardened(1),
            hardened(0),
            hardened(2),
            normal(0),
            normal(0),
        ],
    }
    .into()
}

/// The host PSBT with no key origins or signatures, for one pair of input
/// kinds, and every signature the alphabet puts on it.
struct Fixture {
    taproot: [bool; 2],
    host: Psbt,
    ecdsa: [Vec<Vec<(Sig, ecdsa::Signature)>>; 2],
    schnorr: [Vec<(Sig, taproot::Signature)>; 2],
}

fn signature<S: Copy>(known: &[(Sig, S)], sig: Sig) -> Option<S> {
    if sig == Sig::Absent {
        return None;
    }
    let found = known.iter().find(|(name, _)| *name == sig);
    Some(found.expect("the fixture has every signature").1)
}

impl Fixture {
    fn new(taproot: [bool; 2]) -> Self {
        let secp = Secp256k1::new();
        let witness_script = |input| {
            script::Builder::new()
                .push_int(2)
                .push_key(&public(input, 0))
                .push_key(&public(input, 1))
                .push_key(&public(input, 2))
                .push_int(3)
                .push_opcode(bitcoin::opcodes::all::OP_CHECKMULTISIG)
                .into_script()
        };
        let keypair = |input| Keypair::from_secret_key(&secp, &secret(input, 0));
        let prevouts: Vec<TxOut> = (0..2)
            .map(|input| TxOut {
                value: Amount::from_sat(20_000 + input as u64),
                script_pubkey: if taproot[input] {
                    ScriptBuf::new_p2tr(&secp, keypair(input).x_only_public_key().0, None)
                } else {
                    witness_script(input).to_p2wsh()
                },
            })
            .collect();
        let txin = |previous_output| TxIn {
            previous_output,
            script_sig: ScriptBuf::new(),
            sequence: Sequence::ENABLE_RBF_NO_LOCKTIME,
            witness: Witness::new(),
        };
        let funding = Transaction {
            version: transaction::Version::TWO,
            lock_time: absolute::LockTime::ZERO,
            input: vec![txin(OutPoint::new(Txid::from_byte_array([9; 32]), 0))],
            output: prevouts.clone(),
        };
        let tx = Transaction {
            version: transaction::Version::TWO,
            lock_time: absolute::LockTime::ZERO,
            input: (0..2)
                .map(|vout| txin(OutPoint::new(funding.compute_txid(), vout)))
                .collect(),
            output: vec![
                TxOut {
                    value: Amount::from_sat(30_000),
                    script_pubkey: ScriptBuf::new_p2wsh(&witness_script(0).wscript_hash()),
                },
                TxOut {
                    value: Amount::from_sat(9_000),
                    script_pubkey: ScriptBuf::new_p2wsh(&witness_script(1).wscript_hash()),
                },
            ],
        };
        let mut other_tx = tx.clone();
        other_tx.output[0].value = Amount::from_sat(30_001);

        let ecdsa = [0, 1].map(|input| {
            let script = witness_script(input);
            let digest = |tx: &Transaction, at, kind| {
                let hash = SighashCache::new(tx)
                    .p2wsh_signature_hash(at, &script, prevouts[input].value, kind)
                    .unwrap();
                Message::from(hash)
            };
            (0..3)
                .map(|number| {
                    let key = secret(input, number);
                    let sign = |tx, at, sighash_type| ecdsa::Signature {
                        signature: secp.sign_ecdsa(&digest(tx, at, sighash_type), &key),
                        sighash_type,
                    };
                    let all = EcdsaSighashType::All;
                    let again =
                        secp.sign_ecdsa_with_noncedata(&digest(&tx, input, all), &key, &[5; 32]);
                    let none = EcdsaSighashType::None;
                    let valid = sign(&tx, input, all);
                    vec![
                        (Sig::Valid, valid),
                        (Sig::SignedAgain, ecdsa::Signature::sighash_all(again)),
                        (Sig::OtherInput, sign(&tx, 1 - input, all)),
                        (Sig::OtherTransaction, sign(&other_tx, input, all)),
                        (Sig::OtherSighash, sign(&tx, input, none)),
                        (
                            Sig::Mislabelled,
                            ecdsa::Signature {
                                sighash_type: none,
                                ..valid
                            },
                        ),
                    ]
                })
                .collect()
        });
        let schnorr = [0, 1].map(|input| {
            let tweaked = keypair(input).tap_tweak(&secp, None).to_keypair();
            let sign = |tx: &Transaction, at, sighash_type, key: &Keypair, aux: u8| {
                let hash = SighashCache::new(tx)
                    .taproot_key_spend_signature_hash(at, &Prevouts::All(&prevouts), sighash_type)
                    .unwrap();
                taproot::Signature {
                    signature: secp.sign_schnorr_with_aux_rand(
                        &Message::from(hash),
                        key,
                        &[aux; 32],
                    ),
                    sighash_type,
                }
            };
            let default = TapSighashType::Default;
            let all = TapSighashType::All;
            let valid = sign(&tx, input, default, &tweaked, 0);
            vec![
                (Sig::Valid, valid),
                (Sig::SignedAgain, sign(&tx, input, default, &tweaked, 5)),
                (Sig::OtherInput, sign(&tx, 1 - input, default, &tweaked, 0)),
                (
                    Sig::OtherTransaction,
                    sign(&other_tx, input, default, &tweaked, 0),
                ),
                (Sig::OtherSighash, sign(&tx, input, all, &tweaked, 0)),
                (
                    Sig::Mislabelled,
                    taproot::Signature {
                        sighash_type: all,
                        ..valid
                    },
                ),
                (
                    Sig::Untweaked,
                    sign(&tx, input, default, &keypair(input), 0),
                ),
            ]
        });

        let mut host = Psbt::from_unsigned_tx(tx).unwrap();
        for input in 0..2 {
            host.inputs[input].witness_utxo = Some(prevouts[input].clone());
            if taproot.contains(&true) {
                host.inputs[input].non_witness_utxo = Some(funding.clone());
            }
            if taproot[input] {
                host.inputs[input].tap_internal_key = Some(keypair(input).x_only_public_key().0);
            } else {
                host.inputs[input].witness_script = Some(witness_script(input));
            }
        }
        Self {
            taproot,
            host,
            ecdsa,
            schnorr,
        }
    }

    fn ecdsa_sig(&self, input: usize, number: usize, sig: Sig) -> Option<ecdsa::Signature> {
        signature(&self.ecdsa[input][number], sig)
    }

    fn schnorr_sig(&self, input: usize, sig: Sig) -> Option<taproot::Signature> {
        signature(&self.schnorr[input], sig)
    }

    fn host_psbt(&self, inputs: &[Input; 2]) -> Psbt {
        self.with_signatures(inputs, false)
    }

    fn answer(&self, inputs: &[Input; 2]) -> Psbt {
        self.with_signatures(inputs, true)
    }

    fn with_signatures(&self, inputs: &[Input; 2], answered: bool) -> Psbt {
        let mut psbt = self.host.clone();
        for (index, input) in inputs.iter().enumerate() {
            let filled = &mut psbt.inputs[index];
            match *input {
                Input::Ecdsa {
                    keys,
                    before,
                    after,
                    extra,
                } => {
                    let owners = match keys {
                        Keys::DeviceAndCosigner => [Some(device()), Some(cosigner())],
                        Keys::CosignerOnly => [None, Some(cosigner())],
                        Keys::BothDevice => [Some(device()), Some(device())],
                    };
                    let sigs = if answered { after } else { before };
                    for number in 0..2 {
                        let key = public(index, number);
                        if let Some(owner) = owners[number] {
                            filled.bip32_derivation.insert(key.inner, (owner, path(48)));
                        }
                        if let Some(sig) = self.ecdsa_sig(index, number, sigs[number]) {
                            filled.partial_sigs.insert(key, sig);
                        }
                    }
                    match extra {
                        _ if !answered => {}
                        Extra::Nothing => {}
                        Extra::UnlistedKey => {
                            let sig = self.ecdsa_sig(index, 2, Sig::Valid).unwrap();
                            filled.partial_sigs.insert(public(index, 2), sig);
                        }
                        Extra::UncompressedKey => {
                            let key = PublicKey {
                                compressed: false,
                                inner: public(index, 0).inner,
                            };
                            let sig = self.ecdsa_sig(index, 0, Sig::Valid).unwrap();
                            filled.partial_sigs.insert(key, sig);
                        }
                        Extra::OtherAlgorithm => {
                            filled.tap_key_sig = self.schnorr_sig(index, Sig::Valid);
                        }
                    }
                }
                Input::Taproot {
                    device_owns,
                    before,
                    after,
                    extra,
                } => {
                    let owner = if device_owns { device() } else { cosigner() };
                    let internal = filled.tap_internal_key.unwrap();
                    filled
                        .tap_key_origins
                        .insert(internal, (Vec::new(), (owner, path(86))));
                    filled.tap_key_sig =
                        self.schnorr_sig(index, if answered { after } else { before });
                    if answered && extra == Extra::OtherAlgorithm {
                        let sig = self.ecdsa_sig(index, 0, Sig::Valid).unwrap();
                        filled.partial_sigs.insert(public(index, 0), sig);
                    }
                }
            }
        }
        psbt
    }

    fn change(&self, psbt: &mut Psbt, change: Change) {
        let unknown = raw::Key {
            type_value: 0xf0,
            key: Vec::new(),
        };
        let tx = &mut psbt.unsigned_tx;
        match change {
            Change::Nothing => {}
            Change::OutputAmount => tx.output[0].value = Amount::from_sat(30_001),
            Change::OutputAddress => {
                tx.output[0].script_pubkey = ScriptBuf::new_p2wsh(&ScriptBuf::new().wscript_hash());
            }
            Change::OutputAdded => {
                tx.output.push(tx.output[0].clone());
                psbt.outputs.push(Default::default());
            }
            Change::OutputDropped => {
                tx.output.pop();
                psbt.outputs.pop();
            }
            Change::OutputsSwapped => tx.output.swap(0, 1),
            Change::InputDropped => {
                tx.input.pop();
                psbt.inputs.pop();
            }
            Change::InputOutpoint => tx.input[1].previous_output.vout = 7,
            Change::InputSequence => tx.input[1].sequence = Sequence::MAX,
            Change::LockTime => tx.lock_time = absolute::LockTime::from_consensus(1),
            Change::Version => tx.version = transaction::Version::ONE,
            Change::PrevoutAmount(at) => {
                psbt.inputs[at].witness_utxo.as_mut().unwrap().value = Amount::from_sat(1);
            }
            Change::PrevoutDropped(at) => psbt.inputs[at].witness_utxo = None,
            Change::WitnessScript(at) => psbt.inputs[at].witness_script = Some(ScriptBuf::new()),
            Change::RedeemScript(at) => psbt.inputs[at].redeem_script = Some(ScriptBuf::new()),
            Change::KeyOriginsDropped(at) => {
                psbt.inputs[at].bip32_derivation.clear();
                psbt.inputs[at].tap_key_origins.clear();
            }
            Change::UnlistedKeyClaimed(at) => {
                psbt.inputs[at]
                    .bip32_derivation
                    .insert(public(at, 2).inner, (device(), path(48)));
            }
            Change::CosignerKeyClaimed(at) => {
                if self.taproot[at] {
                    let internal = psbt.inputs[at].tap_internal_key.unwrap();
                    // A path the host did not write, so the change is one
                    // whoever owns the key.
                    psbt.inputs[at]
                        .tap_key_origins
                        .insert(internal, (Vec::new(), (device(), path(48))));
                } else {
                    psbt.inputs[at]
                        .bip32_derivation
                        .insert(public(at, 1).inner, (device(), path(86)));
                }
            }
            Change::SighashType(at) => {
                psbt.inputs[at].sighash_type = Some(EcdsaSighashType::None.into());
            }
            Change::FinalWitness(at) => {
                psbt.inputs[at].final_script_witness = Some(Witness::from_slice(&[[1u8]]));
            }
            Change::TaprootInternalKey(at) => {
                psbt.inputs[at].tap_internal_key = Some(public(at, 2).inner.x_only_public_key().0);
            }
            Change::UnknownInputField(at) => {
                psbt.inputs[at].unknown.insert(unknown, vec![1]);
            }
            Change::OutputKeyOrigin => {
                psbt.outputs[1]
                    .bip32_derivation
                    .insert(public(0, 2).inner, (device(), path(48)));
            }
            Change::OutputWitnessScript => psbt.outputs[1].witness_script = Some(ScriptBuf::new()),
            Change::UnknownGlobalField => {
                psbt.unknown.insert(unknown, vec![1]);
            }
        }
    }

    fn violation(&self, case: &Case) -> Option<String> {
        let host = self.host_psbt(&case.inputs);
        let expected = self.answer(&case.inputs);
        let mut answer = expected.clone();
        self.change(&mut answer, case.change);
        assert!(
            (answer == expected) == (case.change == Change::Nothing),
            "modeling error: the change is not one: {case}"
        );
        let verdict = match case.path {
            Path::Safe7 => verify_device_signatures(&host, answer, device()),
            Path::Jade => verify_device_signatures_preserving_host_psbt(&host, answer, device()),
        };
        match (must_accept(case), verdict) {
            (true, Ok(accepted)) if accepted == expected => None,
            (true, Ok(_)) => Some("accepted, but not as the host PSBT plus signatures".into()),
            (true, Err(error)) => Some(format!("refused an honest answer: {error}")),
            (false, Ok(_)) => Some("ACCEPTED an answer it must refuse".into()),
            (false, Err(_)) => None,
        }
    }
}

fn ecdsa_inputs() -> Vec<Input> {
    let mut all = Vec::new();
    for keys in [
        Keys::DeviceAndCosigner,
        Keys::CosignerOnly,
        Keys::BothDevice,
    ] {
        for before in PRIOR.iter().flat_map(|a| PRIOR.map(|b| [*a, b])) {
            for after in ECDSA_SIGS.iter().flat_map(|a| ECDSA_SIGS.map(|b| [*a, b])) {
                for extra in [
                    Extra::Nothing,
                    Extra::UnlistedKey,
                    Extra::UncompressedKey,
                    Extra::OtherAlgorithm,
                ] {
                    all.push(Input::Ecdsa {
                        keys,
                        before,
                        after,
                        extra,
                    });
                }
            }
        }
    }
    all
}

fn taproot_inputs() -> Vec<Input> {
    let mut all = Vec::new();
    for device_owns in [true, false] {
        for before in PRIOR {
            for after in TAPROOT_SIGS {
                for extra in [Extra::Nothing, Extra::OtherAlgorithm] {
                    all.push(Input::Taproot {
                        device_owns,
                        before,
                        after,
                        extra,
                    });
                }
            }
        }
    }
    all
}

/// The inputs every `Change` is crossed with: no `Extra`, and for ECDSA the
/// ordinary owners. The answers with no `Change` take every input.
fn crossed_with_changes(input: &Input) -> bool {
    match input {
        Input::Ecdsa { keys, extra, .. } => {
            *keys == Keys::DeviceAndCosigner && *extra == Extra::Nothing
        }
        Input::Taproot { extra, .. } => *extra == Extra::Nothing,
    }
}

fn distance(case: &Case) -> usize {
    let sig = |sig: Sig| usize::from(sig != Sig::Absent) + usize::from(sig as usize > 1);
    let extra = |extra: Extra| usize::from(extra != Extra::Nothing);
    usize::from(case.change != Change::Nothing)
        + case
            .inputs
            .iter()
            .map(|input| match *input {
                Input::Ecdsa {
                    keys,
                    before,
                    after,
                    extra: e,
                } => {
                    before.into_iter().chain(after).map(sig).sum::<usize>()
                        + extra(e)
                        + usize::from(keys != Keys::DeviceAndCosigner)
                }
                Input::Taproot {
                    before,
                    after,
                    extra: e,
                    device_owns,
                } => sig(before) + sig(after) + extra(e) + usize::from(!device_owns),
            })
            .sum::<usize>()
}

#[derive(Default)]
struct Tally {
    walked: usize,
    accepted: usize,
    violations: usize,
    plainest: Vec<(usize, String)>,
}

impl Tally {
    fn violated(&mut self, distance: usize, what: impl FnOnce() -> String) {
        self.violations += 1;
        if self.plainest.len() == 5 && self.plainest[4].0 <= distance {
            return;
        }
        self.plainest.push((distance, what()));
        self.keep_plainest();
    }

    fn keep_plainest(&mut self) {
        self.plainest.sort();
        self.plainest.truncate(5);
    }

    fn add(&mut self, other: Tally) {
        self.walked += other.walked;
        self.accepted += other.accepted;
        self.violations += other.violations;
        self.plainest.extend(other.plainest);
        self.keep_plainest();
    }
}

fn walk(taproot: [bool; 2]) -> Tally {
    let fixture = Fixture::new(taproot);
    let of = |taproot| {
        if taproot {
            taproot_inputs()
        } else {
            ecdsa_inputs()
        }
    };
    let (firsts, seconds) = (of(taproot[0]), of(taproot[1]));
    let next = Mutex::new(firsts.iter());
    let total = Mutex::new(Tally::default());
    let workers = std::thread::available_parallelism().map_or(4, usize::from);
    std::thread::scope(|scope| {
        for _ in 0..workers {
            scope.spawn(|| {
                let mut mine = Tally::default();
                loop {
                    let Some(first) = next.lock().unwrap().next() else {
                        break;
                    };
                    for second in &seconds {
                        let changes: &[Change] =
                            if crossed_with_changes(first) && crossed_with_changes(second) {
                                &CHANGES
                            } else {
                                &[]
                            };
                        for change in std::iter::once(&Change::Nothing).chain(changes) {
                            for path in [Path::Safe7, Path::Jade] {
                                let case = Case {
                                    path,
                                    inputs: [*first, *second],
                                    change: *change,
                                };
                                mine.walked += 1;
                                mine.accepted += usize::from(must_accept(&case));
                                if let Some(what) = fixture.violation(&case) {
                                    mine.violated(distance(&case), || format!("{what}: {case}"));
                                }
                            }
                        }
                    }
                }
                total.lock().unwrap().add(mine);
            });
        }
    });
    total.into_inner().unwrap()
}

/// Walks one pair of input kinds. The expected counts make an alphabet that
/// shrinks by mistake fail as a modeling error.
fn check(taproot: [bool; 2], walked: usize, must_accept: usize) {
    let tally = walk(taproot);
    println!(
        "taproot={taproot:?} walked={} must_accept={} violations={}",
        tally.walked, tally.accepted, tally.violations
    );
    assert_eq!(
        (tally.walked, tally.accepted),
        (walked, must_accept),
        "modeling error: the alphabet changed"
    );
    for (_, violation) in &tally.plainest {
        println!("{violation}");
    }
    assert!(
        tally.violations == 0,
        "violations={} plainest={}",
        tally.violations,
        tally.plainest[0].1
    );
}

#[test]
#[cfg_attr(debug_assertions, ignore = "slow without --release")]
fn two_ecdsa_inputs() {
    check([false, false], 13_676_096, 1_392);
}

#[test]
#[cfg_attr(debug_assertions, ignore = "slow without --release")]
fn ecdsa_then_taproot() {
    check([false, true], 727_552, 724);
}

#[test]
#[cfg_attr(debug_assertions, ignore = "slow without --release")]
fn taproot_then_ecdsa() {
    check([true, false], 727_552, 724);
}

#[test]
fn two_taproot_inputs() {
    check([true, true], 77_824, 416);
}
