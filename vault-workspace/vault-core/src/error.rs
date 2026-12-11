use thiserror::Error;

#[derive(Debug, Error)]
pub enum VaultCoreError {
    #[error("entropy generation failed: {0}")]
    Entropy(#[from] getrandom::Error),

    #[error("mnemonic error: {0}")]
    Mnemonic(#[from] bip39::Error),

    /// Every `bitcoin::bip32` failure, not just derivation — the same type also
    /// carries base58/hex parse errors, unknown version bytes, and wrong key
    /// lengths, which is why this isn't called `Derivation`.
    #[error("BIP-32 key error: {0}")]
    Bip32(#[from] bitcoin::bip32::Error),

    #[error("descriptor error: {0}")]
    Miniscript(#[from] miniscript::Error),

    #[error("invalid multisig threshold: {0}")]
    Threshold(#[from] miniscript::ThresholdError),

    #[error("descriptor cannot be derived at the requested index: {0}")]
    NonDefiniteDescriptorKey(#[from] miniscript::descriptor::NonDefiniteKeyError),

    #[error("Jade: {0}")]
    Jade(#[from] crate::hw::jade::JadeError),

    #[cfg(feature = "trezor")]
    #[error("Trezor: {0}")]
    Trezor(#[from] crate::hw::trezor::TrezorError),
}
