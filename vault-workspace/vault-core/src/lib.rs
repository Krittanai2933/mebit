//! Core Bitcoin logic for an M-of-N self-custody wallet, on `rust-bitcoin`
//! and `miniscript` types.
//!
//! - `descriptor` builds the `wsh(sortedmulti(...))` descriptor of a
//!   several-key wallet and derives its receive and change addresses.
//! - `derivation` derives non-hardened children beneath an account xpub.
//! - `keys` is the shared key data model and BIP-39 to BIP-32 derivation.
//! - `hw` holds the hardware-wallet protocols, with no I/O inside.
//!
//! Every other crate in this workspace depends on this one.

pub mod error;

pub mod descriptor {
    //! Builds the P2WSH sorted-multisig descriptor of an M-of-N wallet from its
    //! keys' account xpubs, and derives its addresses.

    use crate::error::VaultCoreError;
    use bitcoin::bip32::{ChildNumber, DerivationPath, Xpub};
    use miniscript::{
        DescriptorPublicKey, Threshold,
        descriptor::{Descriptor, DescriptorXKey, Wildcard},
    };

    /// A chain of a sorted-multisig wallet, receive or change, as a BSMS file's path line `/0/*,/1/*` declares them.
    /// Only these two exist, so no caller can build `xpub/7/*`.
    #[derive(Clone, Copy, Debug, PartialEq, Eq)]
    pub enum Branch {
        Receive,
        Change,
    }

    impl Branch {
        fn index(self) -> u32 {
            match self {
                Branch::Receive => 0,
                Branch::Change => 1,
            }
        }
    }

    pub fn build_multisig_descriptor(
        xpubs: &[Xpub],
        threshold: usize,
    ) -> Result<Descriptor<DescriptorPublicKey>, VaultCoreError> {
        build_multisig_descriptor_on(xpubs, threshold, Branch::Receive)
    }

    /// `wsh(sortedmulti(threshold, xpub/<branch>/*, ...))` over `xpubs` in any order. `Branch::Receive` is exactly the
    /// descriptor `build_multisig_descriptor` returns, so an address at index `i` is the same whichever is called.
    pub fn build_multisig_descriptor_on(
        xpubs: &[Xpub],
        threshold: usize,
        branch: Branch,
    ) -> Result<Descriptor<DescriptorPublicKey>, VaultCoreError> {
        let branch_path = DerivationPath::from(vec![ChildNumber::Normal {
            index: branch.index(),
        }]);

        let keys = xpubs
            .iter()
            .cloned()
            .map(|xkey| {
                DescriptorPublicKey::XPub(DescriptorXKey {
                    origin: None,
                    xkey,
                    derivation_path: branch_path.clone(),
                    wildcard: Wildcard::Unhardened,
                })
            })
            .collect();

        let threshold = Threshold::new(threshold, keys)?;

        Ok(Descriptor::new_wsh_sortedmulti(threshold)?)
    }

    /// Derives `descriptor` at `index` and returns its real Bitcoin address.
    ///
    /// A ranged descriptor contains `/*` after its xpub derivation path. For a
    /// non-ranged descriptor, Miniscript accepts the index but derives no child.
    pub fn derive_address_at(
        descriptor: &Descriptor<DescriptorPublicKey>,
        index: u32,
        network: bitcoin::Network,
    ) -> Result<bitcoin::Address, VaultCoreError> {
        let secp = bitcoin::secp256k1::Secp256k1::verification_only();
        let definite_descriptor = descriptor.at_derivation_index(index)?;
        let derived_descriptor = definite_descriptor.derived_descriptor(&secp);

        Ok(derived_descriptor.address(network)?)
    }

    #[cfg(test)]
    mod tests {
        use super::*;
        use bitcoin::{
            Network, NetworkKind,
            bip32::{ChainCode, ChildNumber, Fingerprint, Xpub},
            secp256k1::PublicKey,
        };
        use miniscript::descriptor::WshInner;
        use std::str::FromStr;

        fn test_xpubs() -> Vec<Xpub> {
            [
                "0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798",
                "02c6047f9441ed7d6d3045406e95c07cd85c778e4b8cef3ca7abac09b95c709ee5",
                "02f9308a019258c31049344f85f89d5229b531c845836f99b08601f113bce036f9",
            ]
            .into_iter()
            .enumerate()
            .map(|(index, key)| Xpub {
                network: NetworkKind::Test,
                depth: 0,
                parent_fingerprint: Fingerprint::default(),
                child_number: ChildNumber::Normal { index: 0 },
                public_key: PublicKey::from_str(key).expect("valid compressed public key"),
                chain_code: ChainCode::from([(index + 1) as u8; 32]),
            })
            .collect()
        }

        #[test]
        fn generic_multisig_descriptor_round_trips() {
            let descriptor =
                build_multisig_descriptor(&test_xpubs(), 2).expect("valid 2-of-3 descriptor");
            let encoded = descriptor.to_string();

            assert!(encoded.starts_with("wsh(sortedmulti(2,"));
            assert_eq!(encoded.matches("/0/*").count(), 3);
            assert!(descriptor.has_wildcard());

            let parsed = Descriptor::<DescriptorPublicKey>::from_str(&encoded)
                .expect("generated descriptor parses");

            assert_eq!(parsed, descriptor);

            let Descriptor::Wsh(wsh) = &parsed else {
                panic!("expected P2WSH descriptor");
            };
            let WshInner::SortedMulti(sortedmulti) = wsh.as_inner() else {
                panic!("expected sortedmulti descriptor");
            };

            assert_eq!(sortedmulti.k(), 2);
            assert_eq!(sortedmulti.n(), 3);
            assert_eq!(sortedmulti.pks().len(), 3);
        }

        #[test]
        fn generic_multisig_descriptor_has_real_addresses() {
            let descriptor =
                build_multisig_descriptor(&test_xpubs(), 2).expect("valid 2-of-3 descriptor");

            let testnet_address = derive_address_at(&descriptor, 0, Network::Testnet)
                .expect("real testnet P2WSH address");
            let mainnet_address = derive_address_at(&descriptor, 0, Network::Bitcoin)
                .expect("real mainnet P2WSH address");
            let next_testnet_address = derive_address_at(&descriptor, 1, Network::Testnet)
                .expect("real next testnet P2WSH address");

            assert!(testnet_address.to_string().starts_with("tb1q"));
            assert!(mainnet_address.to_string().starts_with("bc1q"));
            assert_ne!(testnet_address, mainnet_address);
            assert_ne!(testnet_address, next_testnet_address);
        }

        #[test]
        fn sortedmulti_address_is_independent_of_input_order() {
            let xpubs = test_xpubs();
            let descriptor = build_multisig_descriptor(&xpubs, 2).expect("valid 2-of-3 descriptor");

            let mut reordered_xpubs = xpubs;
            reordered_xpubs.rotate_left(1);
            let reordered_descriptor = build_multisig_descriptor(&reordered_xpubs, 2)
                .expect("valid reordered 2-of-3 descriptor");

            let address =
                derive_address_at(&descriptor, 0, Network::Testnet).expect("testnet P2WSH address");
            let reordered_address = derive_address_at(&reordered_descriptor, 0, Network::Testnet)
                .expect("reordered testnet P2WSH address");

            assert_eq!(address, reordered_address);
        }

        #[test]
        fn the_receive_branch_is_build_multisig_descriptor() {
            let xpubs = test_xpubs();
            assert_eq!(
                build_multisig_descriptor_on(&xpubs, 2, Branch::Receive)
                    .unwrap()
                    .to_string(),
                build_multisig_descriptor(&xpubs, 2).unwrap().to_string(),
                "no receive address moves"
            );
        }

        // Built from rust-bitcoin alone, as wallet-e2e's `independent_script` is, so miniscript is checked against something that is not miniscript.
        #[test]
        fn the_change_branch_is_each_key_at_1_i_sorted_into_one_p2wsh_multisig() {
            let secp = bitcoin::secp256k1::Secp256k1::verification_only();
            let xpubs = test_xpubs();
            let change = build_multisig_descriptor_on(&xpubs, 2, Branch::Change).unwrap();
            let receive = build_multisig_descriptor_on(&xpubs, 2, Branch::Receive).unwrap();
            for index in [0, 1, 7, 19, 20, 1000] {
                let path = [
                    ChildNumber::Normal { index: 1 },
                    ChildNumber::Normal { index },
                ];
                let mut keys: Vec<bitcoin::PublicKey> = xpubs
                    .iter()
                    .map(|xpub| {
                        bitcoin::PublicKey::new(xpub.derive_pub(&secp, &path).unwrap().public_key)
                    })
                    .collect();
                keys.sort_by_key(|key| key.to_bytes());
                let mut script = bitcoin::script::Builder::new().push_int(2);
                for key in &keys {
                    script = script.push_key(key);
                }
                let script = script
                    .push_int(3)
                    .push_opcode(bitcoin::opcodes::all::OP_CHECKMULTISIG)
                    .into_script();
                let address = derive_address_at(&change, index, Network::Testnet4).unwrap();
                assert_eq!(
                    address.script_pubkey(),
                    script.to_p2wsh(),
                    "change address {index}"
                );
                assert_ne!(
                    address,
                    derive_address_at(&receive, index, Network::Testnet4).unwrap(),
                    "receive and change at index {index}"
                );
            }
        }

        #[test]
        fn rejects_threshold_greater_than_key_count() {
            let err = build_multisig_descriptor(&test_xpubs(), 4).unwrap_err();
            assert!(matches!(err, VaultCoreError::Threshold(_)), "got {err:?}");
        }

        #[test]
        fn wraps_invalid_derivation_indices_in_vault_core_error() {
            let descriptor = build_multisig_descriptor(&test_xpubs(), 2).unwrap();
            let err = derive_address_at(&descriptor, 1 << 31, Network::Testnet).unwrap_err();

            assert!(
                matches!(err, VaultCoreError::NonDefiniteDescriptorKey(_)),
                "got {err:?}"
            );
        }
    }
}

pub mod derivation {
    //! Non-hardened `<change>/<index>` derivation beneath an account xpub.

    use crate::error::VaultCoreError;
    use bitcoin::bip32::{ChildNumber, DerivationPath, Fingerprint, Xpub};

    /// `Debug` is safe here: every field is public key material. Contrast the
    /// warning on `keys::generate_entropy` — nothing in this struct is secret.
    #[derive(Debug)]
    pub struct DerivedKey {
        pub fingerprint: Fingerprint,
        pub xpub: Xpub,
        pub derivation_path: DerivationPath,
    }

    pub fn derive_account_xpub(
        account_xpub: &Xpub,
        change: u32,
        index: u32,
    ) -> Result<DerivedKey, VaultCoreError> {
        let path = DerivationPath::from(vec![
            ChildNumber::from_normal_idx(change)?,
            ChildNumber::from_normal_idx(index)?,
        ]);

        let derived = account_xpub.derive_pub(&bitcoin::secp256k1::Secp256k1::new(), &path)?;

        Ok(DerivedKey {
            fingerprint: derived.fingerprint(),
            xpub: derived,
            derivation_path: path,
        })
    }

    #[cfg(test)]
    mod tests {
        use std::str::FromStr;

        use super::*;

        /// BIP-32 Test Vector 1, chain `m/0H/1/2H`, verbatim from the BIP.
        fn vector1_account_xpub() -> Xpub {
            Xpub::from_str(
                "xpub6D4BDPcP2GT577Vvch3R8wDkScZWzQzMMUm3PWbmWvVJrZwQY4VUNgqFJPMM3No2dFDFGTsxxpG5uJh7n7epu4trkrX7x7DogT5Uv6fcLW5",
            )
            .unwrap()
        }

        /// Two key holders at the same BIP-48 path must not collide — a duplicate key
        /// in a 2-of-3 descriptor would let one party satisfy two of the three slots.
        #[test]
        fn two_parties_derive_different_fingerprints() {
            use crate::keys::{ScriptType, account_multisig_xpub_from_mnemonic, generate_mnemonic};
            use bitcoin::Network;

            // Fixed entropy, so each "party" is deterministic without pasting word lists.
            let account_xpub = |entropy: [u8; 32]| {
                let mnemonic = generate_mnemonic(&entropy).unwrap();
                account_multisig_xpub_from_mnemonic(
                    &mnemonic,
                    "",
                    Network::Bitcoin,
                    0,
                    ScriptType::P2wsh,
                )
                .unwrap()
                .1
            };

            let first_account = account_xpub([0u8; 32]);
            let first = derive_account_xpub(&first_account, 0, 0).unwrap();
            let second = derive_account_xpub(&account_xpub([1u8; 32]), 0, 0).unwrap();

            assert_ne!(first.fingerprint, second.fingerprint);
            assert_ne!(first.xpub, second.xpub);
            // …and the function actually descended two levels, rather than handing
            // back the account key it was given (which the asserts above can't catch).
            assert_eq!(first.xpub.depth, first_account.depth + 2);
        }

        /// BIP-32 Test Vector 1, chain `m/0H/1/2H` → `m/0H/1/2H/2/1000000000`
        /// (github.com/bitcoin/bips/blob/master/bip-0032.mediawiki).
        ///
        /// Provenance: both xpubs are verbatim from the BIP's table and were never
        /// produced by this crate. The fingerprint is not published there — it is
        /// `hash160(pubkey)[..4]` of the expected xpub, so it follows from the BIP
        /// value without depending on our derivation. The path string just restates
        /// the arguments. That is what separates this test from
        /// `keys::tests::account_derivation_functions_match_bip_vectors`, whose
        /// expected values came out of this implementation and so can only catch a
        /// *change* in our derivation, never a systematic error in it.
        ///
        /// The two elements below are non-hardened, and this is the only function in
        /// vault-core that derives from a public key alone. The account paths in
        /// `keys` are fully hardened, so nothing else exercises CKDpub.
        #[test]
        fn derive_account_xpub_matches_bip32_vector_1() {
            // `change` and `index` are deliberately different values: swapping the two
            // arguments changes the result, so this catches an argument-order bug.
            // (0, 0) or (0, 1) would not — don't "tidy" these into round numbers.
            let derived = derive_account_xpub(&vector1_account_xpub(), 2, 1_000_000_000).unwrap();

            assert_eq!(
                derived.xpub.to_string(),
                "xpub6H1LXWLaKsWFhvm6RVpEL9P4KfRZSW7abD2ttkWP3SSQvnyA8FSVqNTEcYFgJS2UaFcxupHiYkro49S8yGasTvXEYBVPamhGW6cFJodrTHy"
            );
            // The base58 above already covers depth, parent fingerprint, child number,
            // chain code and key under one checksum. `fingerprint` is this key's *own*
            // identifier, which the serialization does not carry — pin it separately so
            // a later switch to the master fingerprint (what descriptor key-origin
            // actually wants) fails loudly instead of silently.
            assert_eq!(derived.fingerprint.to_string(), "d69aa102");
            assert_eq!(derived.derivation_path.to_string(), "2/1000000000");
        }

        /// `2^31` is the first hardened index, and CKDpub cannot derive hardened
        /// children at all — it must be rejected, not silently wrapped into a normal
        /// index. Mirrors `keys::tests::out_of_range_account_is_a_bip32_error` on the
        /// derivation side.
        #[test]
        fn out_of_range_change_is_a_bip32_error() {
            let err = derive_account_xpub(&vector1_account_xpub(), 0x8000_0000, 0)
                .expect_err("change index 2^31 is hardened and cannot be derived from an xpub");
            assert!(matches!(err, VaultCoreError::Bip32(_)), "got {err:?}");
        }
    }
}

pub mod keys;

pub mod hw;
