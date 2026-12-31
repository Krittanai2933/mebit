//! The seam between the wallet and a chain source. `hot_wallet` reads address summaries, history,
//! transactions and coins, posts payments and asks for fee rates through `ChainSource`, and never sees a
//! URL, a JSON body or a host. `EsploraSource` speaks Esplora's REST API over a `Transport`. `Http`, the
//! real transport, owns the host list, the genesis probe, the retry, the request limits and the HTTP
//! agent, and a test answers URLs with its own.

use std::collections::HashSet;
use std::str::FromStr;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{LazyLock, Mutex, mpsc};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use bitcoin::block::Header;
use bitcoin::consensus::encode::deserialize_hex;
use bitcoin::{Address, BlockHash, Transaction, TxMerkleNode, Txid};
use serde_json::Value;

use crate::hot_wallet::{FeeTiers, MAX_FEE_RATE, check_blocks};
use crate::proof::NotProven;
use crate::{KeyNetwork, MobileSignerError};

/// What the wallet reads from a chain, and the payment it posts. Every read answers in the order asked,
/// and one failure fails the whole call, so a caller never works from a partial picture of the wallet.
pub(crate) trait ChainSource {
    /// Whether each address was ever paid, and what it holds, the mempool included.
    fn summaries(&self, addresses: &[&Address]) -> Result<Vec<Summary>, MobileSignerError>;
    /// The first page of each address's history, the mempool first and then confirmed transactions
    /// newest first, and the tip height. The tip is read after the pages, so a block landing between
    /// them only raises it above every listed transaction.
    fn history(&self, addresses: &[&Address])
    -> Result<(Vec<Vec<TxView>>, u64), MobileSignerError>;
    /// `txid` and the tip height, read after it, or None when the source does not know `txid`.
    fn tx(&self, txid: &Txid) -> Result<Option<(TxView, u64)>, MobileSignerError>;
    /// The block at each height on the source's best chain, in the order asked, or None for a height the source
    /// answers it has no block at (404), such as one above its tip.
    fn best_blocks(&self, heights: &[u64]) -> Result<Vec<Option<BlockHash>>, MobileSignerError>;
    /// The addresses whose coins each transaction spends.
    fn spends_from(&self, txids: &[Txid]) -> Result<Vec<Vec<String>>, MobileSignerError>;
    /// Each address's unspent coins. No outpoint is listed twice across them.
    fn utxos(&self, addresses: &[&Address]) -> Result<Vec<Vec<Utxo>>, MobileSignerError>;
    /// Posts `hex`, a signed transaction whose id is `txid`, once, and returns `txid` once the source
    /// shows it took it. A `hex` that is not that transaction is refused before anything is posted, and
    /// a payment that may be out fails with `BroadcastUnknown`.
    fn broadcast(&self, hex: &str, txid: &str) -> Result<String, MobileSignerError>;
    /// Slow, normal and fast rates in sat/vB, or None when the source gives no usable estimate.
    fn fee_tiers(&self) -> Option<FeeTiers>;
    /// `txid` from the source's raw bytes, unchecked. `crate::proof` checks it and the next two answers.
    /// Each fails `Unreachable` when no answer came, `Gone` when the source answered that it does not know
    /// the thing asked, and `Lie` when the answer is not the thing asked.
    fn raw_tx(&self, txid: &Txid) -> Result<Transaction, NotProven>;
    /// Where `txid` sits in the merkle tree of the block that holds it.
    fn merkle_branch(&self, txid: &Txid) -> Result<MerkleBranch, NotProven>;
    /// The header of block `hash`.
    fn header(&self, hash: &BlockHash) -> Result<Header, NotProven>;
    /// Leaves the host that gave the last answers, which lied, for the rest of this source's life, and says
    /// whether another host passed the network check to read from instead.
    fn skip_host(&self) -> bool;
    /// Who runs the host the next read goes to, which sets how often a full pass runs.
    fn operator(&self) -> Result<Operator, MobileSignerError>;
}

/// What a source says about one address.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) struct Summary {
    pub(crate) used: bool,
    /// A block holds a transaction of it, so `prove_use` can prove it used.
    pub(crate) confirmed: bool,
    /// The mempool holds a transaction of it, so its picture changes once a block takes that one.
    pub(crate) pending: bool,
    pub(crate) balance: u64,
}

/// A transaction as a source reports it, read as far as every reader needs and no further. Each value
/// is at most `i64::MAX`, the most a net in sats can hold.
pub(crate) struct TxView {
    pub(crate) txid: String,
    pub(crate) inputs: Vec<Input>,
    pub(crate) outputs: Vec<Txo>,
    /// None while unconfirmed.
    pub(crate) confirmed: Option<Confirmed>,
    // Only the detail reads these, so they stay as the source gave them.
    pub(crate) size: Option<u64>,
    pub(crate) weight: Option<u64>,
}

pub(crate) struct Input {
    /// None for a coinbase, which spends no coin.
    pub(crate) prevout: Option<Txo>,
    /// The transaction that created the coin it spends, or None when the source gave none that reads as a
    /// txid. Only a proof needs it.
    pub(crate) prev_txid: Option<Txid>,
    /// Which output of `prev_txid` that coin is, or None when the source gave no output index.
    pub(crate) prev_vout: Option<u32>,
    /// As the source gave it, since only the detail reads it.
    pub(crate) sequence: Option<u64>,
}

/// An output, whether the transaction creates it or an input spends it. A script with no address has none.
pub(crate) struct Txo {
    pub(crate) address: Option<String>,
    pub(crate) value: u64,
}

/// The block that holds a transaction.
pub(crate) struct Confirmed {
    pub(crate) height: u64,
    /// Unix seconds as the source gave them, unchecked.
    pub(crate) time: Option<u64>,
    /// The block's id, or None when the source gave none that reads as one. A proof needs it, and so does the check that a
    /// shallow block is still on the source's best chain (`hot_wallet::check_blocks`).
    pub(crate) block_hash: Option<BlockHash>,
    /// Whether that check showed the block there. Until it ran, and after a look that failed, this is only the source's word.
    pub(crate) proven: bool,
}

/// A transaction's place in its block's merkle tree, as Electrum's protocol and Esplora give it.
pub(crate) struct MerkleBranch {
    /// The transaction's index in the block. Read lowest bit first, a 1 says the node climbed so far
    /// is the right child at that level, and a 0 says it is the left.
    pub(crate) pos: u64,
    /// The sibling at each level, from the transaction's up to the root's children.
    pub(crate) hashes: Vec<TxMerkleNode>,
}

pub(crate) struct Utxo {
    pub(crate) txid: Txid,
    pub(crate) vout: u32,
    pub(crate) value: u64,
    pub(crate) confirmed: bool,
}

/// The one gate every chain call passes. Both networks have hosts, so it takes both; a call that
/// reaches it with a network the build lacks would fail here, in one place.
pub(crate) fn check_network(network: KeyNetwork) -> Result<(), MobileSignerError> {
    match network {
        KeyNetwork::Test | KeyNetwork::Main => Ok(()),
    }
}

pub(crate) fn history_error(what: String) -> MobileSignerError {
    MobileSignerError::InvalidPsbtJson(format!("esplora history: {what}"))
}

pub(crate) fn tx_error(what: String) -> MobileSignerError {
    MobileSignerError::InvalidPsbtJson(format!("esplora tx: {what}"))
}

// Lookups in flight at once. Ten fills a fresh chain's gap in two windows and is a small burst for a
// public explorer.
pub(crate) const WINDOW: usize = 10;

/// Esplora's REST API over a `Transport`. Every URL is built on the transport's `canonical` base (its
/// network's), which `Http` moves to the host in use.
pub(crate) struct EsploraSource<'a>(pub(crate) &'a dyn Transport);

impl EsploraSource<'_> {
    /// The body at `path` for a proof, or `Gone` saying `unknown` when the source answers 404.
    fn proof_read(
        &self,
        path: &str,
        unknown: impl FnOnce() -> String,
    ) -> Result<String, NotProven> {
        self.0
            .get(&format!("{}{path}", self.0.canonical()))
            .map_err(|error| match answered_404(&error, path) {
                true => NotProven::Gone(unknown()),
                false => NotProven::from(error),
            })
    }

    /// Every URL's body, in the order given, `WINDOW` requests in flight at a time. One failure fails
    /// the whole batch, so a caller never works from a partial picture of the wallet.
    fn get_all(&self, urls: &[String]) -> Result<Vec<String>, MobileSignerError> {
        let mut bodies = Vec::with_capacity(urls.len());
        for window in urls.chunks(WINDOW) {
            let answers = std::thread::scope(|scope| {
                let handles: Vec<_> = window
                    .iter()
                    .map(|url| scope.spawn(move || self.0.get(url.as_str())))
                    .collect();
                handles.into_iter().map(|h| h.join()).collect::<Vec<_>>()
            });
            for answer in answers {
                let body = answer.map_err(|_| {
                    MobileSignerError::InvalidPsbtJson("esplora get: lookup thread panicked".into())
                })??;
                bodies.push(body);
            }
        }
        Ok(bodies)
    }
}

impl ChainSource for EsploraSource<'_> {
    fn summaries(&self, addresses: &[&Address]) -> Result<Vec<Summary>, MobileSignerError> {
        let urls: Vec<String> = addresses
            .iter()
            .map(|address| format!("{}/address/{address}", self.0.canonical()))
            .collect();
        self.get_all(&urls)?
            .iter()
            .map(|body| parse_address_stats(body))
            .collect()
    }

    fn history(
        &self,
        addresses: &[&Address],
    ) -> Result<(Vec<Vec<TxView>>, u64), MobileSignerError> {
        // shortcut: first page only per address, upgrade when a full History screen exists
        let urls: Vec<String> = addresses
            .iter()
            .map(|address| format!("{}/address/{address}/txs", self.0.canonical()))
            .collect();
        let pages = self.get_all(&urls)?;
        let tip = self
            .0
            .get(&format!("{}/blocks/tip/height", self.0.canonical()))?;
        read_history(&pages, &tip)
    }

    fn tx(&self, txid: &Txid) -> Result<Option<(TxView, u64)>, MobileSignerError> {
        let body = match self.0.get(&format!("{}/tx/{txid}", self.0.canonical())) {
            Err(e) if is_not_found(&e, txid) => return Ok(None),
            answer => answer?,
        };
        let tip = self
            .0
            .get(&format!("{}/blocks/tip/height", self.0.canonical()))?;
        read_tx(&body, &tip, txid).map(Some)
    }

    fn best_blocks(&self, heights: &[u64]) -> Result<Vec<Option<BlockHash>>, MobileSignerError> {
        heights
            .iter()
            .map(|height| {
                let path = format!("/block-height/{height}");
                match self.0.get(&format!("{}{path}", self.0.canonical())) {
                    Err(e) if answered_404(&e, &path) => Ok(None),
                    answer => answer?.trim().parse().map(Some).map_err(|e| {
                        MobileSignerError::InvalidPsbtJson(format!(
                            "esplora block: height {height}: the answer is not a block id: {e}"
                        ))
                    }),
                }
            })
            .collect()
    }

    fn spends_from(&self, txids: &[Txid]) -> Result<Vec<Vec<String>>, MobileSignerError> {
        let urls: Vec<String> = txids
            .iter()
            .map(|txid| format!("{}/tx/{txid}", self.0.canonical()))
            .collect();
        let answers = self.get_all(&urls)?;
        txids
            .iter()
            .zip(&answers)
            .map(|(txid, body)| spent_from(body, txid))
            .collect()
    }

    fn utxos(&self, addresses: &[&Address]) -> Result<Vec<Vec<Utxo>>, MobileSignerError> {
        let urls: Vec<String> = addresses
            .iter()
            .map(|address| format!("{}/address/{address}/utxo", self.0.canonical()))
            .collect();
        let mut seen = HashSet::new();
        let mut lists = Vec::with_capacity(urls.len());
        for list in self.get_all(&urls)? {
            let utxos = parse_utxos(&list)?;
            for utxo in &utxos {
                if !seen.insert((utxo.txid, utxo.vout)) {
                    return Err(MobileSignerError::InvalidPsbtJson(format!(
                        "esplora utxo: {}:{} is listed twice",
                        utxo.txid, utxo.vout
                    )));
                }
            }
            lists.push(utxos);
        }
        Ok(lists)
    }

    fn broadcast(&self, hex: &str, txid: &str) -> Result<String, MobileSignerError> {
        self.0.broadcast(hex, txid)
    }

    /// mempool's `/v1/fees/recommended` first, since the own node is one; a host without it
    /// (blockstream.info answers 404) is asked Esplora's `/fee-estimates` instead. `None` when neither
    /// gives a usable rate.
    fn fee_tiers(&self) -> Option<FeeTiers> {
        let get = |path: &str, estimates: fn(&Value) -> Vec<(u32, &Value)>| {
            let body = self.0.get(&format!("{}{path}", self.0.canonical())).ok()?;
            let json: Value = serde_json::from_str(&body).ok()?;
            tiers_from(&estimates(&json))
        };
        get("/v1/fees/recommended", recommended_estimates)
            .or_else(|| get("/fee-estimates", esplora_estimates))
    }

    fn raw_tx(&self, txid: &Txid) -> Result<Transaction, NotProven> {
        let hex = self.proof_read(&format!("/tx/{txid}/hex"), || {
            format!("the source does not know transaction {txid}")
        })?;
        deserialize_hex(hex.trim()).map_err(|e| {
            NotProven::Lie(format!(
                "transaction {txid}: the raw answer is not a transaction: {e}"
            ))
        })
    }

    fn merkle_branch(&self, txid: &Txid) -> Result<MerkleBranch, NotProven> {
        // Esplora answers 404 for a transaction no block holds.
        let json = self.proof_read(&format!("/tx/{txid}/merkle-proof"), || {
            format!("the source knows no block that holds transaction {txid}")
        })?;
        read_merkle_branch(&json)
            .map_err(|what| NotProven::Lie(format!("transaction {txid}: merkle proof {what}")))
    }

    fn header(&self, hash: &BlockHash) -> Result<Header, NotProven> {
        let hex = self.proof_read(&format!("/block/{hash}/header"), || {
            format!("the source does not know block {hash}")
        })?;
        deserialize_hex(hex.trim()).map_err(|e| {
            NotProven::Lie(format!(
                "block {hash}: the header answer is not a header: {e}"
            ))
        })
    }

    fn skip_host(&self) -> bool {
        self.0.skip_host()
    }

    fn operator(&self) -> Result<Operator, MobileSignerError> {
        self.0.operator()
    }
}

/// Esplora's `/tx/{txid}/merkle-proof` answer, `{"block_height", "merkle", "pos"}`. The height is not
/// read, because the block is the one the history names and the header check ties the branch to it.
fn read_merkle_branch(json: &str) -> Result<MerkleBranch, String> {
    let body: Value = serde_json::from_str(json).map_err(|e| format!("is not JSON: {e}"))?;
    let pos = body["pos"].as_u64().ok_or("has no unsigned integer pos")?;
    let hashes = body["merkle"]
        .as_array()
        .ok_or("has no merkle array")?
        .iter()
        .enumerate()
        .map(|(i, hash)| {
            hash.as_str()
                .and_then(|hash| hash.parse().ok())
                .ok_or_else(|| format!("hash {i} is not 64 hex characters"))
        })
        .collect::<Result<_, _>>()?;
    Ok(MerkleBranch { pos, hashes })
}

// Defaulting a missing field to 0 would show a Wi-Fi sign-in page as an empty wallet.
fn parse_address_stats(json: &str) -> Result<Summary, MobileSignerError> {
    let bad = |what: String| MobileSignerError::InvalidPsbtJson(format!("esplora balance: {what}"));
    let body: Value = serde_json::from_str(json).map_err(|e| bad(format!("not JSON: {e}")))?;
    if !body.is_object() {
        return Err(bad("not an object".into()));
    }
    let sum = |section: &str, field: &str| {
        body[section][field]
            .as_u64()
            .map(u128::from)
            .ok_or_else(|| bad(format!("no unsigned integer {section}.{field}")))
    };
    // Subtract totals. A coin can be funded in chain_stats and spent in mempool_stats.
    let funded = sum("chain_stats", "funded_txo_sum")? + sum("mempool_stats", "funded_txo_sum")?;
    let spent = sum("chain_stats", "spent_txo_sum")? + sum("mempool_stats", "spent_txo_sum")?;
    let balance = funded
        .checked_sub(spent)
        .ok_or_else(|| bad(format!("spent {spent} is more than funded {funded}")))?;
    let balance =
        u64::try_from(balance).map_err(|_| bad(format!("{balance} sats does not fit u64")))?;
    let confirmed = sum("chain_stats", "tx_count")?;
    let pending = sum("mempool_stats", "tx_count")?;
    let txs = confirmed + pending;
    if txs == 0 && (funded > 0 || spent > 0) {
        return Err(bad(format!(
            "tx_count is 0 but funded {funded} and spent {spent}, the answer contradicts itself"
        )));
    }
    Ok(Summary {
        used: txs > 0,
        confirmed: confirmed > 0,
        pending: pending > 0,
        balance,
    })
}

/// The pages as read at the tip `tip_text`. An answer it cannot read fails the whole call, never one
/// transaction.
fn read_history(
    pages: &[String],
    tip_text: &str,
) -> Result<(Vec<Vec<TxView>>, u64), MobileSignerError> {
    let tip = tip_height(tip_text).map_err(history_error)?;
    let mut read = Vec::with_capacity(pages.len());
    for page in pages {
        let body: Value =
            serde_json::from_str(page).map_err(|e| history_error(format!("not JSON: {e}")))?;
        let txs = body
            .as_array()
            .ok_or_else(|| history_error("not an array".into()))?;
        // A bad transaction fails the list. Skipping it would show a history that is quietly wrong.
        read.push(
            txs.iter()
                .enumerate()
                .map(|(i, tx)| tx_view(tx).map_err(|e| history_error(format!("tx {i}: {e}"))))
                .collect::<Result<Vec<_>, _>>()?,
        );
    }
    Ok((read, tip))
}

/// The parts of a transaction every reader needs. A part it cannot read fails the transaction.
fn tx_view(tx: &Value) -> Result<TxView, String> {
    let txid = tx["txid"].as_str().ok_or("no string txid")?;
    let vin = tx["vin"].as_array().ok_or("vin is not an array")?;
    let vout = tx["vout"].as_array().ok_or("vout is not an array")?;
    let txo = |part: &Value, value| Txo {
        address: part["scriptpubkey_address"].as_str().map(str::to_string),
        value,
    };
    let outputs = vout
        .iter()
        .enumerate()
        .map(|(j, output)| {
            let value = sats(&output["value"])
                .ok_or_else(|| format!("output {j} has no unsigned integer value"))?;
            Ok(txo(output, value))
        })
        .collect::<Result<Vec<_>, String>>()?;
    let inputs = vin
        .iter()
        .enumerate()
        .map(|(j, input)| {
            let prevout = &input["prevout"];
            let prevout = if prevout.is_null() && input["is_coinbase"] == true {
                None
            } else {
                let value = sats(&prevout["value"]).ok_or_else(|| {
                    format!("input {j} has no prevout with an unsigned integer value")
                })?;
                Some(txo(prevout, value))
            };
            Ok(Input {
                prevout,
                prev_txid: input["txid"].as_str().and_then(|txid| txid.parse().ok()),
                prev_vout: input["vout"].as_u64().and_then(|vout| vout.try_into().ok()),
                sequence: input["sequence"].as_u64(),
            })
        })
        .collect::<Result<Vec<_>, String>>()?;

    let status = &tx["status"];
    let confirmed = if status["confirmed"]
        .as_bool()
        .ok_or("status.confirmed is not a boolean")?
    {
        let height = status["block_height"]
            .as_u64()
            .ok_or("confirmed without an integer block_height")?;
        Some(Confirmed {
            height,
            time: status["block_time"].as_u64(),
            block_hash: status["block_hash"].as_str().and_then(|h| h.parse().ok()),
            proven: false,
        })
    } else {
        None
    };
    Ok(TxView {
        txid: txid.to_string(),
        inputs,
        outputs,
        confirmed,
        size: tx["size"].as_u64(),
        weight: tx["weight"].as_u64(),
    })
}

// At most i64::MAX, because a net is signed and a value above it is no real amount.
fn sats(value: &Value) -> Option<u64> {
    value.as_u64().filter(|n| i64::try_from(*n).is_ok())
}

/// The `/tx/{txid}` answer as read at the tip `tip_text`. An answer for another transaction is an error.
fn read_tx(tx_json: &str, tip_text: &str, txid: &Txid) -> Result<(TxView, u64), MobileSignerError> {
    let bad = |what: String| tx_error(format!("transaction {txid}: {what}"));
    let tip = tip_height(tip_text).map_err(bad)?;
    let tx: Value = serde_json::from_str(tx_json).map_err(|e| bad(format!("not JSON: {e}")))?;
    if tx["txid"] != txid.to_string().as_str() {
        return Err(bad("the answer is another transaction".into()));
    }
    Ok((tx_view(&tx).map_err(bad)?, tip))
}

/// `classify`'s text for an HTTP 404 of `/tx/{txid}` on any host (ureq 2.12.1 prints "{url}: status code 404", error.rs:214,
/// then maybe " (redirected from ...)"). The status is gone past the `Transport` boundary, so a test pins this to `classify`.
/// A probe's 404 that `pick_host` quotes in its own error names `/block-height/0`, so it is a failure.
pub(crate) fn is_not_found(error: &MobileSignerError, txid: &Txid) -> bool {
    answered_404(error, &format!("/tx/{txid}"))
}

/// Whether `error` is `classify`'s text for an HTTP 404 of `path` past the base, as `is_not_found` reads it.
fn answered_404(error: &MobileSignerError, path: &str) -> bool {
    matches!(error, MobileSignerError::InvalidPsbtJson(t) if t.contains(&format!("{path}: status code 404")))
}

/// The text of a read refused with HTTP 429, a host's request limit, or not made because its host is
/// under one, or of a round in which a host was, or None for any other failure. `limited_text` writes
/// every such text, and a test pins each producer's against it.
pub(crate) fn throttled(error: &MobileSignerError) -> Option<&str> {
    match error {
        MobileSignerError::InvalidPsbtJson(text)
            if text.starts_with("esplora get: ") && text.contains("HTTP status 429") =>
        {
            Some(text)
        }
        _ => None,
    }
}

fn tip_height(text: &str) -> Result<u64, String> {
    text.trim()
        .parse()
        .map_err(|e| format!("tip height is not an integer: {e}"))
}

/// The addresses the inputs of the `/tx/{txid}` answer `json` spend from. An answer that is not that
/// transaction, or whose inputs cannot be read, is an error, because a guess either way would spend a
/// stranger's coin or hide the wallet's own.
fn spent_from(json: &str, txid: &Txid) -> Result<Vec<String>, MobileSignerError> {
    let bad = |what: &str| {
        MobileSignerError::InvalidPsbtJson(format!("esplora utxo: transaction {txid}: {what}"))
    };
    let tx: Value = serde_json::from_str(json).map_err(|e| bad(&format!("not JSON: {e}")))?;
    if tx["txid"] != txid.to_string().as_str() {
        return Err(bad("the answer is another transaction"));
    }
    let vin = tx["vin"]
        .as_array()
        .ok_or_else(|| bad("vin is not an array"))?;
    Ok(vin
        .iter()
        .filter_map(|input| input["prevout"]["scriptpubkey_address"].as_str())
        .map(str::to_string)
        .collect())
}

// A bad element fails the whole list. Skipping it would hide funds behind "insufficient funds".
// `status.confirmed` is read strictly: a missing status would otherwise spend an incoming coin that
// may never confirm.
fn parse_utxos(json: &str) -> Result<Vec<Utxo>, MobileSignerError> {
    let bad = |what: String| MobileSignerError::InvalidPsbtJson(format!("esplora utxo: {what}"));
    let body: serde_json::Value =
        serde_json::from_str(json).map_err(|e| bad(format!("not JSON: {e}")))?;
    let items = body.as_array().ok_or_else(|| bad("not an array".into()))?;
    items
        .iter()
        .enumerate()
        .map(|(i, item)| {
            let txid = item["txid"]
                .as_str()
                .ok_or_else(|| bad(format!("item {i} has no string txid")))?;
            let txid = Txid::from_str(txid)
                .map_err(|e| bad(format!("item {i} txid is not 64 hex characters: {e}")))?;
            let vout = item["vout"]
                .as_u64()
                .and_then(|v| u32::try_from(v).ok())
                .ok_or_else(|| bad(format!("item {i} has no u32 vout")))?;
            let value = item["value"]
                .as_u64()
                .ok_or_else(|| bad(format!("item {i} has no unsigned integer value")))?;
            let confirmed = item["status"]["confirmed"]
                .as_bool()
                .ok_or_else(|| bad(format!("item {i} has no boolean status.confirmed")))?;
            Ok(Utxo {
                txid,
                vout,
                value,
                confirmed,
            })
        })
        .collect()
}

/// Confirmation targets in blocks for slow, normal and fast. mempool's `hourFee`, `halfHourFee` and
/// `fastestFee` are read as these same targets, so both answer formats go through one rule.
const FEE_TARGETS: [u32; 3] = [6, 3, 1];

/// `hourFee`, `halfHourFee` and `fastestFee` as the targets 6, 3 and 1.
fn recommended_estimates(json: &Value) -> Vec<(u32, &Value)> {
    ["hourFee", "halfHourFee", "fastestFee"]
        .into_iter()
        .zip(FEE_TARGETS)
        .map(|(field, target)| (target, &json[field]))
        .collect()
}

/// Esplora's map from confirmation target in blocks to sat/vB, as `{"1": 12.3, "2": 9.0}`.
fn esplora_estimates(json: &Value) -> Vec<(u32, &Value)> {
    json.as_object()
        .into_iter()
        .flatten()
        .filter_map(|(target, rate)| Some((target.parse().ok()?, rate)))
        .collect()
}

/// The highest tier, 1% under `MAX_FEE_RATE`, so a payment at the fast tier leaves room for the fee
/// bump or cancel the app asks at the fast tier too: BIP-125 rule 6 asks a rate above the earlier one,
/// and a payment at the limit itself could never be replaced.
const MAX_TIER_RATE: u64 = MAX_FEE_RATE - MAX_FEE_RATE / 100;

/// A rate as the Send screen can use it: a finite positive number rounded up to whole sat/vB and
/// capped at `MAX_TIER_RATE`, under the network's limit that `hot_prepare_send_at_rate` refuses above.
/// Anything else (zero, negative, NaN, a string, a missing field) is no estimate.
fn whole_sat_vb(rate: &Value) -> Option<u64> {
    let rate = rate.as_f64().filter(|r| r.is_finite() && *r > 0.0)?;
    Some((rate.ceil() as u64).min(MAX_TIER_RATE))
}

/// Slow, normal and fast from whatever targets a host gave. Each tier takes the rate at the nearest
/// present target, the faster one on a tie, so a sparse map still gives a fee that confirms in the
/// tier's time. The lower tiers are then raised to keep slow <= normal <= fast: a host's estimates
/// are not always in that order and the screen promises it.
fn tiers_from(estimates: &[(u32, &Value)]) -> Option<FeeTiers> {
    let usable: Vec<(u32, u64)> = estimates
        .iter()
        .filter_map(|(target, rate)| Some((*target, whole_sat_vb(rate)?)))
        .collect();
    let nearest = |wanted: u32| {
        usable
            .iter()
            .min_by_key(|(target, _)| (target.abs_diff(wanted), *target))
            .map(|(_, rate)| *rate)
    };
    let [slow, normal, fast] = FEE_TARGETS.map(nearest);
    let (slow, normal, fast) = (slow?, normal?, fast?);
    let normal = normal.max(slow);
    Some(FeeTiers {
        slow_sat_vb: slow,
        normal_sat_vb: normal,
        fast_sat_vb: fast.max(normal),
        live: true,
    })
}

// After an unclear broadcast: about 6 s of asking, for the explorer to index what its node took.
const LOOKUPS: u32 = 4;
const LOOKUP_PAUSE: Duration = Duration::from_secs(2);

// What a node says about a transaction it already holds, so the payment is out. "outputs already in
// utxo set" is what blockstream.info testnet said on 2026-11-02; older Bitcoin Core says "already in
// block chain".
const ALREADY_HELD: [&str; 5] = [
    "txn-already-in-mempool",
    "txn-already-known",
    "already in block chain",
    "already in utxo set",
    "already in the utxo set",
];

/// A POST or a lookup as the broadcast reads it, taken out of ureq's result by `answer_of` where the call is made.
pub(crate) enum Answer {
    /// A status below 400, with the body, or `None` when it could not be read.
    Success { status: u16, body: Option<String> },
    /// A status of 400 or more, which ureq hands over as an error, with the body as `Success` has it and `what`, ureq's
    /// own words for the exchange (`{url}: status code {status}`), which a refusal's message carries.
    Failure {
        status: u16,
        body: Option<String>,
        what: String,
    },
    /// No status: the connection failed, or a read timed out.
    Lost,
}

/// `call`, the result of ureq's `call()` or `send_string()`, as an `Answer`. The body is read here, once.
pub(crate) fn answer_of(call: Result<ureq::Response, ureq::Error>) -> Answer {
    match call {
        Ok(response) => Answer::Success {
            status: response.status(),
            body: response.into_string().ok(),
        },
        Err(error) => {
            let what = error.to_string();
            match error {
                ureq::Error::Status(status, response) => Answer::Failure {
                    status,
                    body: response.into_string().ok(),
                    what,
                },
                ureq::Error::Transport(_) => Answer::Lost,
            }
        }
    }
}

/// Posts the signed transaction once and returns `txid`, the id computed from it here, when the
/// explorer shows it took it. A txid the server sends back is never trusted.
///
/// A 200 naming `txid`, or a 4xx whose reason says the node already holds it, means the payment is
/// out. Any other 4xx is a refusal, and a retry after a refusal is safe. Anything else (no answer, a
/// 5xx, a 200 naming something else, a body that cannot be read) leaves it unclear: it looks `txid`
/// up to `LOOKUPS` times with `pause` between asks and never posts again. Still not found is
/// `BroadcastUnknown`, because a retry could pay twice.
pub(crate) fn broadcast_signed(
    post: &dyn Fn(&str) -> Answer,
    lookup: &dyn Fn(&str) -> Answer,
    pause: &dyn Fn(),
    hex: &str,
    txid: &str,
) -> Result<String, MobileSignerError> {
    match post(hex) {
        Answer::Success {
            status: 200,
            body: Some(body),
        } if body.trim() == txid => return Ok(txid.to_string()),
        Answer::Failure {
            status: 400..=499,
            body: Some(reason),
            what,
        } => {
            let reason = reason.to_lowercase();
            if ALREADY_HELD.iter().any(|held| reason.contains(held)) {
                return Ok(txid.to_string());
            }
            return Err(MobileSignerError::InvalidPsbtJson(format!(
                "esplora post: {what}"
            )));
        }
        _ => {}
    }
    for ask in 0..LOOKUPS {
        if ask > 0 {
            pause();
        }
        if shows(lookup(txid), txid) {
            return Ok(txid.to_string());
        }
    }
    Err(MobileSignerError::BroadcastUnknown(txid.to_string()))
}

// Only the transaction itself counts as found: a Wi-Fi sign-in page answers 200 to any URL.
fn shows(answer: Answer, txid: &str) -> bool {
    let Answer::Success {
        status: 200,
        body: Some(body),
    } = answer
    else {
        return false;
    };
    serde_json::from_str::<Value>(&body).is_ok_and(|tx| tx["txid"] == txid)
}

/// `broadcast_matching` on `host`. When `host` is the error from `pick_host`, nothing is posted.
pub(crate) fn broadcast_on(
    host: Result<&str, MobileSignerError>,
    post: &dyn Fn(&str, &str) -> Answer,
    lookup: &dyn Fn(&str, &str) -> Answer,
    pause: &dyn Fn(),
    hex: &str,
    txid: &str,
) -> Result<String, MobileSignerError> {
    let base = host?;
    broadcast_matching(
        &|hex| post(base, hex),
        &|txid| lookup(base, txid),
        pause,
        hex,
        txid,
    )
}

/// `broadcast_signed`, after checking that `hex` is a transaction whose id is `txid`.
pub(crate) fn broadcast_matching(
    post: &dyn Fn(&str) -> Answer,
    lookup: &dyn Fn(&str) -> Answer,
    pause: &dyn Fn(),
    hex: &str,
    txid: &str,
) -> Result<String, MobileSignerError> {
    let tx: Transaction = bitcoin::consensus::encode::deserialize_hex(hex).map_err(|e| {
        MobileSignerError::InvalidPsbtJson(format!("broadcast: not a transaction: {e}"))
    })?;
    let computed = tx.compute_txid().to_string();
    if computed != txid {
        return Err(MobileSignerError::InvalidPsbtJson(format!(
            "broadcast: txid {txid} does not match the transaction {computed}"
        )));
    }
    broadcast_signed(post, lookup, pause, hex, txid)
}

/// What an `EsploraSource` sends. `Http` is the real one, and a test scripts its own.
pub(crate) trait Transport: Sync {
    /// The base every URL of this transport is built on, its network's [`canonical_base`]. Required, so a
    /// transport never falls back to testnet4 by leaving it out.
    fn canonical(&self) -> &'static str;
    /// One GET of a URL built on `canonical`, the whole body as text.
    fn get(&self, url: &str) -> Result<String, MobileSignerError>;
    /// Runs `broadcast_on` against the host a payment goes to.
    fn broadcast(&self, hex: &str, txid: &str) -> Result<String, MobileSignerError>;
    /// `ChainSource::skip_host`. A transport with one host has none to go to.
    fn skip_host(&self) -> bool {
        false
    }
    /// `ChainSource::operator`. A test's transport stands for the first public host unless it says otherwise.
    fn operator(&self) -> Result<Operator, MobileSignerError> {
        Ok(Operator::Blockstream)
    }
}

/// The real transport over the hosts this build knows, with the genesis probe that picks one, the
/// retry, and the limit a host's 429 sets. `lost` runs each time a GET leaves the host in use forgotten. A host it skipped after a lie is
/// never read again through it, so a scan makes one `Http` per pass.
pub(crate) struct Http {
    network: KeyNetwork,
    lost: fn(),
    hosts: Mutex<Skips>,
}

/// The hosts an `Http` skipped, as indices into the host list, and the one its last read went to.
struct Skips {
    skipped: Vec<usize>,
    last: Option<usize>,
}

impl Http {
    pub(crate) const fn new(network: KeyNetwork, lost: fn()) -> Self {
        Http {
            network,
            lost,
            hosts: Mutex::new(Skips {
                skipped: Vec::new(),
                last: None,
            }),
        }
    }

    fn skips(&self) -> std::sync::MutexGuard<'_, Skips> {
        self.hosts
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    /// The host to read from, probing the list when none is cached, never one this source skipped.
    fn host(&self) -> Result<&'static HostSpec, MobileSignerError> {
        let skipped = self.skips().skipped.clone();
        let (hosts, picked) = pick_current(self.network, &skipped);
        let index = picked?;
        self.skips().last = Some(index);
        Ok(&hosts[index])
    }

    fn base(&self) -> Result<&'static str, MobileSignerError> {
        Ok(self.host()?.base)
    }
}

impl Transport for Http {
    fn get(&self, url: &str) -> Result<String, MobileSignerError> {
        let base = self.base()?;
        let url = past_caches(on_host_from(canonical_base(self.network), url, base));
        let net = net_of(self.network);
        get_forgetting(
            &|| {
                attempt_unless_limited(
                    base,
                    &|| classify(AGENT.get(&url).call()),
                    &net.limits,
                    &Instant::now,
                )
            },
            &std::thread::sleep,
            &net.chosen,
            &self.lost,
        )
    }

    fn broadcast(&self, hex: &str, txid: &str) -> Result<String, MobileSignerError> {
        let post = |base: &str, hex: &str| {
            answer_of(
                AGENT
                    .post(&format!("{base}/tx"))
                    .set("Content-Type", "text/plain")
                    .send_string(hex),
            )
        };
        // Not /tx/{txid}/status: Esplora answers that one 200 for a txid it never saw (blockstream.info, 2026-11-02).
        let lookup =
            |base: &str, txid: &str| answer_of(AGENT.get(&format!("{base}/tx/{txid}")).call());
        let pause = || std::thread::sleep(LOOKUP_PAUSE);
        broadcast_on(self.base(), &post, &lookup, &pause, hex, txid)
    }

    fn skip_host(&self) -> bool {
        let skipped = {
            let mut skips = self.skips();
            if let Some(last) = skips.last.take() {
                skips.skipped.push(last);
            }
            skips.skipped.clone()
        };
        pick_current(self.network, &skipped).1.is_ok()
    }

    fn canonical(&self) -> &'static str {
        canonical_base(self.network)
    }

    fn operator(&self) -> Result<Operator, MobileSignerError> {
        Ok(self.host()?.operator)
    }
}

/// Who runs a host.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum Operator {
    /// This project's own node, from `OWN_NODE`.
    Mebit,
    Blockstream,
    MempoolSpace,
}

/// One Esplora host and who runs it.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) struct HostSpec {
    pub(crate) base: &'static str,
    pub(crate) operator: Operator,
}

impl HostSpec {
    /// How long its genesis probe may take, DNS to the last body byte.
    pub(crate) fn probe_timeout(&self) -> Duration {
        match self.operator {
            Operator::Mebit => OWN_NODE_PROBE_TIMEOUT,
            Operator::Blockstream | Operator::MempoolSpace => PROBE_TIMEOUT,
        }
    }
}

/// A private Esplora or mempool instance tried before the public hosts, read at build time from
/// `MEBIT_ESPLORA_HOST`. `scripts/ffi.sh` passes the one line of `esplora-host.local`, which git
/// ignores: a tailnet address is the developer's own network, not this repository's. A build without
/// it tries only the public hosts.
pub(crate) const OWN_NODE: Option<&str> = option_env!("MEBIT_ESPLORA_HOST");
/// The public testnet4 Esplora hosts in the order they are tried. Each limits requests per IP.
/// blockstream.info's own throttle reply on 2026-11-03 allowed 700 an hour and 500,000 a month without
/// an account (docs/04-open-items.md item 49), and a phone network shares one IP among many phones.
/// mempool.space is last because its TLS handshake hung from a phone on 5G and from the user's
/// networks on 2026-11-03.
pub(crate) const PUBLIC_TESTNET4_HOSTS: [HostSpec; 2] = [
    HostSpec {
        base: ESPLORA_TESTNET4,
        operator: Operator::Blockstream,
    },
    HostSpec {
        base: "https://mempool.space/testnet4/api",
        operator: Operator::MempoolSpace,
    },
];
/// The public mainnet Esplora hosts, in the order they are tried. mempool.space is last for the same
/// reason as on testnet4.
pub(crate) const PUBLIC_MAINNET_HOSTS: [HostSpec; 2] = [
    HostSpec {
        base: ESPLORA_MAINNET,
        operator: Operator::Blockstream,
    },
    HostSpec {
        base: "https://mempool.space/api",
        operator: Operator::MempoolSpace,
    },
];

/// The public hosts of `network`.
fn public_hosts(network: KeyNetwork) -> [HostSpec; 2] {
    match network {
        KeyNetwork::Test => PUBLIC_TESTNET4_HOSTS,
        KeyNetwork::Main => PUBLIC_MAINNET_HOSTS,
    }
}

/// The base every URL of `network` is built on, and its first public host. `Http` rewrites it to the
/// host in use.
pub(crate) fn canonical_base(network: KeyNetwork) -> &'static str {
    match network {
        KeyNetwork::Test => ESPLORA_TESTNET4,
        KeyNetwork::Main => ESPLORA_MAINNET,
    }
}

/// Hash of block 0 of `network`, and its name for error texts.
fn genesis_of(network: KeyNetwork) -> (&'static str, &'static str) {
    match network {
        KeyNetwork::Test => (TESTNET4_GENESIS, "testnet4"),
        KeyNetwork::Main => (MAINNET_GENESIS, "mainnet"),
    }
}

/// What one network keeps apart from the other, so a switch never reuses the other's host, its limits
/// or its trust: the hosts in use and the host last chosen, in `chosen`, and the hosts that answered 429.
pub(crate) struct NetState {
    pub(crate) chosen: LazyLock<HostChoice>,
    pub(crate) limits: Limits,
}

static TEST_NET: NetState = NetState {
    chosen: LazyLock::new(|| HostChoice::over(hosts_with_on(KeyNetwork::Test, OWN_NODE))),
    limits: Mutex::new(Vec::new()),
};
static MAIN_NET: NetState = NetState {
    chosen: LazyLock::new(|| HostChoice::over(hosts_with_on(KeyNetwork::Main, OWN_NODE))),
    limits: Mutex::new(Vec::new()),
};

pub(crate) fn net_of(network: KeyNetwork) -> &'static NetState {
    match network {
        KeyNetwork::Test => &TEST_NET,
        KeyNetwork::Main => &MAIN_NET,
    }
}

/// A pick over the hosts `network` uses now, and those hosts, which the index points into. The list
/// and its generation are read together, so the pick can store a verdict only about this list.
fn pick_current(
    network: KeyNetwork,
    skipped: &[usize],
) -> (&'static [HostSpec], Result<usize, MobileSignerError>) {
    let net = net_of(network);
    let (hosts, generation) = net.chosen.hosts_and_generation();
    let picked = pick_host_on(
        network,
        hosts,
        &probe_genesis,
        Instant::now(),
        &net.chosen,
        generation,
        skipped,
        &net.limits,
    );
    (hosts, picked)
}

#[cfg(test)]
pub(crate) fn current_hosts() -> &'static [HostSpec] {
    TEST_NET.chosen.hosts()
}

/// Which hosts the wallet reads from and posts to.
#[derive(Clone, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum NodeChoice {
    /// This build's own node if it has one, then blockstream.info, then mempool.space.
    Auto,
    /// blockstream.info alone, with no fallback.
    Blockstream,
    /// mempool.space alone, with no fallback.
    MempoolSpace,
    /// The user's own Esplora, `base` ending in its `/api` path, alone. Never logged.
    Own { base: String },
}

/// What `chain_check_node` found.
#[derive(Clone, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum NodeCheck {
    Testnet4,
    /// It answered, and its block 0 is another chain's.
    OtherChain,
    /// The URL is neither `https://` nor `http://` on a Tailscale address.
    BadUrl,
    Unreachable {
        reason: String,
    },
    /// It answered, and its block 0 is the Bitcoin mainnet's.
    Mainnet,
}

/// The host in use for the settings screen, its name only. When none passes the probe, `reachable` is
/// false and `host` is the first one of the choice.
#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct NodeStatus {
    pub host: String,
    pub reachable: bool,
}

/// `https://` always. Cleartext `http://` only for a Tailscale address, 100.64.0.0/10 or a `*.ts.net`
/// name, which the tunnel already encrypts. Returns the URL without a trailing `/`.
pub(crate) fn own_node_url(base: &str) -> Result<String, MobileSignerError> {
    let bad = || MobileSignerError::Network("the node URL is not allowed".into());
    let base = base.trim().trim_end_matches('/');
    let (tls, rest) = match base.strip_prefix("https://") {
        Some(rest) => (true, rest),
        None => (false, base.strip_prefix("http://").ok_or_else(bad)?),
    };
    let authority = rest.split('/').next().unwrap_or_default();
    let host = authority.split(':').next().unwrap_or_default();
    let clean = |c: char| c.is_ascii_alphanumeric() || matches!(c, '.' | '-');
    if host.is_empty() || !host.chars().all(clean) || rest.contains(['?', '#', '@', ' ', '\\']) {
        return Err(bad());
    }
    let tailscale = host.ends_with(".ts.net")
        || host
            .parse::<std::net::Ipv4Addr>()
            .is_ok_and(|ip| ip.octets()[0] == 100 && ip.octets()[1] & 0xc0 == 0x40);
    if tls || tailscale {
        Ok(base.to_string())
    } else {
        Err(bad())
    }
}

fn host_name(base: &str) -> String {
    let rest = base.split("://").nth(1).unwrap_or(base);
    rest.split(['/', ':']).next().unwrap_or(rest).to_string()
}

#[cfg(test)]
pub(crate) fn hosts_for(choice: &NodeChoice) -> Result<Vec<HostSpec>, MobileSignerError> {
    hosts_for_on(KeyNetwork::Test, choice)
}

/// The host list a choice stands for on `network`. Every host still passes the genesis probe before use.
pub(crate) fn hosts_for_on(
    network: KeyNetwork,
    choice: &NodeChoice,
) -> Result<Vec<HostSpec>, MobileSignerError> {
    let public = public_hosts(network);
    Ok(match choice {
        NodeChoice::Auto => hosts_with_on(network, OWN_NODE),
        NodeChoice::Blockstream => vec![public[0]],
        NodeChoice::MempoolSpace => vec![public[1]],
        NodeChoice::Own { base } => vec![HostSpec {
            base: Box::leak(own_node_url(base)?.into_boxed_str()),
            operator: Operator::Mebit,
        }],
    })
}

/// Sets the hosts of `cache` to `choice` and drops its trusted host, so the next request probes the new
/// list. It moves the generation on too, so a round begun on the old list stores no verdict. It never
/// waits for that round, because the node page calls it on the main thread. A choice of the hosts
/// already in use changes nothing.
#[cfg(test)]
pub(crate) fn switch_hosts(
    choice: &NodeChoice,
    cache: &HostChoice,
) -> Result<(), MobileSignerError> {
    switch_hosts_on(KeyNetwork::Test, choice, cache)
}

pub(crate) fn switch_hosts_on(
    network: KeyNetwork,
    choice: &NodeChoice,
    cache: &HostChoice,
) -> Result<(), MobileSignerError> {
    let hosts = hosts_for_on(network, choice)?;
    let mut state = cache.state();
    // The node page's card fires on the node already in use too. That tap must not fail the requests
    // of a sync in flight.
    if *state.hosts == *hosts {
        return Ok(());
    }
    state.hosts = Box::leak(hosts.into_boxed_slice());
    state.verdict = None;
    state.generation += 1;
    Ok(())
}

/// Chooses the node every later request of `network` goes to. The other network keeps its own choice.
/// Call it before the first request at start-up.
#[uniffi::export]
pub fn chain_use_node(choice: NodeChoice, network: KeyNetwork) -> Result<(), MobileSignerError> {
    switch_hosts_on(network, &choice, &net_of(network).chosen)
}

/// The genesis probe on `base` for `network`, for the "ทดสอบ" button. Blocks up to a few seconds.
#[uniffi::export]
pub fn chain_check_node(base: String, network: KeyNetwork) -> NodeCheck {
    let Ok(hosts) = hosts_for_on(network, &NodeChoice::Own { base }) else {
        return NodeCheck::BadUrl;
    };
    match probe_genesis(&hosts[0]) {
        Ok(body) if body.trim() == genesis_of(network).0 => match network {
            KeyNetwork::Test => NodeCheck::Testnet4,
            KeyNetwork::Main => NodeCheck::Mainnet,
        },
        Ok(_) => NodeCheck::OtherChain,
        // Short fixed words: the failure's own text names the URL.
        Err(failure) => NodeCheck::Unreachable {
            reason: match failure {
                GetError::TimedOut(_) => "timed out",
                GetError::Unreachable(_) => "no connection",
                GetError::Throttled { .. } => "request limit",
                GetError::Retryable { .. } | GetError::Fatal(_) => "unusable answer",
            }
            .into(),
        },
    }
}

/// The host the wallet reads from now on `network`, probing the list if none is trusted yet. Blocks
/// up to a few seconds.
#[uniffi::export]
pub fn chain_node_status(network: KeyNetwork) -> NodeStatus {
    let (hosts, picked) = pick_current(network, &[]);
    let index = picked.as_ref().copied().unwrap_or(0);
    NodeStatus {
        host: host_name(hosts[index].base),
        reachable: picked.is_ok(),
    }
}

/// What the nodes in use say of one transaction, the answer that says less of it first.
#[derive(Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord, uniffi::Enum)]
pub enum TxSeen {
    /// At least one node of this network answered that it does not know it, and none that answered knows it.
    NotKnown,
    /// A node knows it, and none showed that a block on its best chain holds it.
    Unconfirmed,
    /// A block on a node's best chain holds it.
    InBlock,
}

/// Asks every node in use on `network` for `txid`. Fails when none gave a usable answer, which says nothing of the
/// transaction. Blocks up to 20 seconds.
#[uniffi::export]
pub fn chain_find_tx(txid: String, network: KeyNetwork) -> Result<TxSeen, MobileSignerError> {
    let txid = Txid::from_str(&txid)
        .map_err(|e| tx_error(format!("txid is not 64 hex characters: {e}")))?;
    check_network(network)?;
    let (hosts, _) = net_of(network).chosen.hosts_and_generation();
    let hosts = hosts
        .iter()
        .map(|host| OneHost::new(*host, network))
        .collect();
    find_on(hosts, network, txid, FIND_TIMEOUT)
}

/// `chain_find_tx` over `hosts`, asked side by side, in at most `limit`. A host that knows `txid` wins over every host that
/// does not, because each keeps its own mempool and only one of them may have been given the payment. A host counts from the
/// moment it shows the transaction, whatever it still has to say of the block. One still silent at `limit` gave no answer,
/// and its thread ends by itself later.
pub(crate) fn find_on<T: Transport + Send + 'static>(
    hosts: Vec<T>,
    network: KeyNetwork,
    txid: Txid,
    limit: Duration,
) -> Result<TxSeen, MobileSignerError> {
    let end = Instant::now() + limit;
    let (answered, answers) = mpsc::channel();
    for host in hosts {
        let answered = answered.clone();
        std::thread::spawn(move || {
            // Nobody listens any more once `limit` passed.
            let tell = |answer| drop(answered.send(answer));
            tell(seen_on(&host, network, &txid, &|| {
                tell(Ok(TxSeen::Unconfirmed))
            }));
        });
    }
    drop(answered);
    let mut best = None;
    let mut failures = Vec::new();
    while let Ok(answer) = answers.recv_timeout(end.saturating_duration_since(Instant::now())) {
        match answer {
            Ok(seen) => best = best.max(Some(seen)),
            Err(e) => failures.push(e.to_string()),
        }
    }
    best.ok_or_else(|| {
        tx_error(format!(
            "transaction {txid}: no host gave a usable answer ({})",
            failures.join("; ")
        ))
    })
}

/// What `host` says of `txid`. An error is no answer. Only the transaction itself says that the host knows it, as for
/// `shows`, and it says so even when the rest of the answer, the tip or the look at its block fails, because a payment that
/// is out must never read as one that is not. It is in a block only once `check_blocks` proved the block, so each of those
/// failures leaves it unconfirmed. `known` runs as soon as the host shows the transaction, because the requests after that
/// can outlast the caller. Only a 404 for that transaction, from a host whose block 0 is `network`'s, says that the host does
/// not know it. Never `/tx/{txid}/status`, which Esplora answers 200 for a txid it never saw.
fn seen_on(
    host: &dyn Transport,
    network: KeyNetwork,
    txid: &Txid,
    known: &dyn Fn(),
) -> Result<TxSeen, MobileSignerError> {
    let get = |path: &str| host.get(&format!("{}{path}", host.canonical()));
    let bad = |what: String| tx_error(format!("transaction {txid}: {what}"));
    // `answered_404` looks for the path as it was asked, with its query.
    let path = unseen_by_caches(format!("/tx/{txid}"));
    let body = match get(&path) {
        Err(e) if answered_404(&e, &path) => {
            let (genesis, name) = genesis_of(network);
            if get("/block-height/0")?.trim() == genesis {
                return Ok(TxSeen::NotKnown);
            }
            return Err(bad(format!("404 from a host that is not on {name}")));
        }
        answer => answer?,
    };
    let tx: Value = serde_json::from_str(&body).map_err(|e| bad(format!("not JSON: {e}")))?;
    if tx["txid"] != txid.to_string().as_str() {
        return Err(bad("the answer is another transaction".into()));
    }
    known();
    let Ok(mut tx) = tx_view(&tx) else {
        return Ok(TxSeen::Unconfirmed);
    };
    if tx.confirmed.is_some()
        && let Ok(Ok(tip)) = get("/blocks/tip/height").map(|text| tip_height(&text))
    {
        check_blocks(&EsploraSource(host), [&mut tx], tip);
    }
    Ok(match tx.confirmed {
        Some(block) if block.proven => TxSeen::InBlock,
        _ => TxSeen::Unconfirmed,
    })
}

/// One host asked by itself, for `chain_find_tx`: no pick, no retry and no verdict, so the question changes nothing of
/// which host the wallet uses. Its request limit counts here as everywhere, and each request gets as long as its probe.
struct OneHost {
    base: &'static str,
    network: KeyNetwork,
    agent: ureq::Agent,
}

impl OneHost {
    fn new(host: HostSpec, network: KeyNetwork) -> Self {
        let limit = host.probe_timeout();
        OneHost {
            base: host.base,
            network,
            agent: agent(limit, limit, limit),
        }
    }
}

impl Transport for OneHost {
    fn canonical(&self) -> &'static str {
        self.base
    }

    fn get(&self, url: &str) -> Result<String, MobileSignerError> {
        Ok(attempt_unless_limited(
            self.base,
            &|| classify(self.agent.get(url).call()),
            &net_of(self.network).limits,
            &Instant::now,
        )?)
    }

    fn broadcast(&self, _: &str, _: &str) -> Result<String, MobileSignerError> {
        Err(MobileSignerError::InvalidPsbtJson(
            "broadcast: a question to one host posts nothing".into(),
        ))
    }
}

#[cfg(test)]
pub(crate) fn hosts_with(own: Option<&'static str>) -> Vec<HostSpec> {
    hosts_with_on(KeyNetwork::Test, own)
}

/// The hosts of a build whose private node is `own`. Cleartext `http://` is acceptable for a private
/// host, which Tailscale already encrypts, and for no other. The build's own node is a testnet4
/// node, so mainnet never lists it.
pub(crate) fn hosts_with_on(network: KeyNetwork, own: Option<&'static str>) -> Vec<HostSpec> {
    let own = own.filter(|_| network == KeyNetwork::Test);
    own.map(|base| HostSpec {
        base,
        operator: Operator::Mebit,
    })
    .into_iter()
    .chain(public_hosts(network))
    .collect()
}
/// The testnet4 base every URL is built on, and the first public host. `Http` rewrites it to the host
/// in use.
pub(crate) const ESPLORA_TESTNET4: &str = "https://blockstream.info/testnet4/api";
/// The mainnet base, the same way.
pub(crate) const ESPLORA_MAINNET: &str = "https://blockstream.info/api";
/// Hash of the Bitcoin mainnet's block 0, checked the same way.
pub(crate) const MAINNET_GENESIS: &str =
    "000000000019d6689c085ae165831e934ff763ae46a2a6c172b3f1b60a8ce26f";
/// Hash of testnet4 block 0. A host whose `/block-height/0` says anything else serves another
/// chain, and a balance or a broadcast there would be wrong, so it is never used.
pub(crate) const TESTNET4_GENESIS: &str =
    "00000000da84f2bafbbc53dee25a72ae507ff4914b867c565be350b0da8bf043";
/// How long a host that passed the genesis check is used before it is probed again.
pub(crate) const HOST_TRUST: Duration = Duration::from_secs(10 * 60);
/// The whole probe of a public host, DNS to the last body byte. The per-read limit alone let a host
/// that sent one byte every 3 s hold the probe lock for 30 s.
const PROBE_TIMEOUT: Duration = Duration::from_secs(8);
/// The own node answers in under 100 ms when Tailscale is up and not at all when it is down, so a
/// phone off the tailnet loses at most this once per `HOST_TRUST` before the public hosts.
const OWN_NODE_PROBE_TIMEOUT: Duration = Duration::from_secs(3);
/// The longest `chain_find_tx` waits for its hosts, whatever they do.
const FIND_TIMEOUT: Duration = Duration::from_secs(20);
/// How long a round in which no host passed is answered from memory. It counts from when that round's
/// pick began, so a caller that began its pick inside it gets the same error with no probe, but one
/// that queued more than this far into a slow round probes again.
pub(crate) const PROBE_FAILURE_TTL: Duration = Duration::from_secs(5);

// Esplora connects in well under a second. Past 10 s on a weak phone network the host is not answering.
pub(crate) const CONNECT_TIMEOUT: Duration = Duration::from_secs(10);
// Per read and per write. ureq 2 has neither by default, so a server that went silent held the call for good.
pub(crate) const IO_TIMEOUT: Duration = Duration::from_secs(20);
// The whole request, DNS to the last body byte. The per-read limit alone lets a body that trickles
// hold a call for as long as the host likes.
const REQUEST_TIMEOUT: Duration = Duration::from_secs(45);

/// `whole` is ureq's deadline over the request. A body read that runs past it fails with an io
/// `TimedOut`, which `classify` reports as the host being unreachable.
pub(crate) fn agent(connect: Duration, io: Duration, whole: Duration) -> ureq::Agent {
    ureq::AgentBuilder::new()
        .timeout_connect(connect)
        .timeout_read(io)
        .timeout_write(io)
        .timeout(whole)
        .build()
}

pub(crate) static AGENT: LazyLock<ureq::Agent> =
    LazyLock::new(|| agent(CONNECT_TIMEOUT, IO_TIMEOUT, REQUEST_TIMEOUT));

/// What the last probe round decided: the host in use, by its base, and when it passed the genesis
/// check, or that no host passed, when, and the error that says so. A base, not a position in the
/// list: a pick that began on a list `chain_use_node` then replaced can read a verdict about the new
/// list, and must not take it for whichever host of its own list sits at the same position.
#[derive(Clone, Debug, PartialEq, Eq)]
pub(crate) enum HostVerdict {
    Chosen(&'static str, Instant),
    NoneReachable(Instant, String),
}

/// One network's host choice. `state` holds the hosts in use, the last round's verdict about them and
/// the generation, which each switch to another list moves on. A switch writes all three at once and a
/// pick reads its list with the generation that goes with it, so no order of statements matters.
/// Nothing holds `state` across I/O, so a switch or a forget never waits on a probe. `probing` is held
/// across a round's probes, and every pick takes it before it reads the verdict: a pick waits out the
/// round in flight and then reads its verdict instead of probing too, because blockstream.info limits
/// this app's requests. A pick a fresh verdict would answer waits as well, as it always did, so while a
/// scan that caught a host lying probes for another, no other pick is handed that host.
pub(crate) struct HostChoice {
    state: Mutex<Choice>,
    probing: Mutex<()>,
}

/// What `HostChoice::state` guards.
struct Choice {
    /// The hosts in use, in the order they are tried. Auto until `chain_use_node` says otherwise. A
    /// choice is leaked once so the hosts stay `'static` like the public ones: it happens only when the
    /// user picks another node. Passing the genesis check does not make a host honest about balances,
    /// which every host here is trusted with alike. Only a proof moves a scan, see `crate::scan`.
    hosts: &'static [HostSpec],
    verdict: Option<HostVerdict>,
    generation: u64,
}

impl HostChoice {
    /// A choice of `hosts` with no verdict yet.
    pub(crate) fn over(hosts: Vec<HostSpec>) -> Self {
        HostChoice {
            state: Mutex::new(Choice {
                hosts: Box::leak(hosts.into_boxed_slice()),
                verdict: None,
                generation: 0,
            }),
            probing: Mutex::new(()),
        }
    }

    /// A choice of no hosts holding `verdict`, for a test that passes its own hosts to `pick_host_on`.
    #[cfg(test)]
    pub(crate) fn new(verdict: Option<HostVerdict>) -> Self {
        let choice = Self::over(Vec::new());
        choice.state().verdict = verdict;
        choice
    }

    fn state(&self) -> std::sync::MutexGuard<'_, Choice> {
        self.state
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    /// The hosts in use and their generation, read together, for `pick_host_on`.
    pub(crate) fn hosts_and_generation(&self) -> (&'static [HostSpec], u64) {
        let state = self.state();
        (state.hosts, state.generation)
    }

    #[cfg(test)]
    pub(crate) fn hosts(&self) -> &'static [HostSpec] {
        self.state().hosts
    }

    #[cfg(test)]
    pub(crate) fn generation(&self) -> u64 {
        self.state().generation
    }

    #[cfg(test)]
    pub(crate) fn verdict(&self) -> Option<HostVerdict> {
        self.state().verdict.clone()
    }
}

#[cfg(test)]
impl Default for HostChoice {
    fn default() -> Self {
        Self::new(None)
    }
}

/// The hosts that answered 429, each with when its latest limit ends. One entry per host, so it never
/// grows past the host list. An entry stays after its limit ends, because `pick_host` reads it as the
/// evidence that a host came back. In memory only, so a restart asks a limited host once more.
pub(crate) type Limits = Mutex<Vec<(&'static str, Instant)>>;
/// How long a 429 without a usable Retry-After limits its host. It is also the wait before Home's first
/// ask after a sync that stopped short, so that ask finds the host free.
pub(crate) const LIMIT_DEFAULT: Duration = Duration::from_secs(60);
/// The longest Retry-After believed, so one header cannot shut a host out for good.
pub(crate) const LIMIT_MAX: Duration = Duration::from_secs(10 * 60);

// Retries are for a GET only. A retried broadcast could pay twice, so `broadcast_signed` has none.
const RETRIES: usize = 2;
const BACKOFF: [Duration; RETRIES] = [Duration::from_secs(1), Duration::from_secs(2)];
const MAX_RETRY_AFTER: Duration = Duration::from_secs(5);
const MAX_EXTRA_WAIT: Duration = Duration::from_secs(8);

/// Why one attempt at a GET failed, which decides whether it is asked again, with the text the caller
/// gets when it is the last attempt.
pub(crate) enum GetError {
    /// HTTP 429, the host's request limit. Never asked again. `attempt_unless_limited` limits the host
    /// and puts the limit in `what`.
    Throttled {
        retry_after: Option<Duration>,
        what: String,
    },
    /// A brief server error, 502, 503 or 504, answered quickly.
    Retryable {
        retry_after: Option<Duration>,
        what: String,
    },
    /// No whole answer arrived and no limit ran out: no connection, TLS, a reset, a body cut short.
    Unreachable(String),
    /// The connect, a read or the whole request ran past its limit.
    TimedOut(String),
    /// The host answered and the answer is no use: another status, or a body that cannot be read.
    Fatal(String),
}

impl GetError {
    fn text(&mut self) -> &mut String {
        match self {
            GetError::Throttled { what, .. } | GetError::Retryable { what, .. } => what,
            GetError::Unreachable(text) | GetError::TimedOut(text) | GetError::Fatal(text) => text,
        }
    }
}

impl From<GetError> for MobileSignerError {
    fn from(mut failure: GetError) -> Self {
        MobileSignerError::InvalidPsbtJson(std::mem::take(failure.text()))
    }
}

/// Asks until an attempt gets a 200, or the attempts run out: `RETRIES + 1`, or two once one timed
/// out, because a timeout has already held the call up to `REQUEST_TIMEOUT`. A 429 is never asked
/// again, and neither is a `Fatal` answer. A GET is a read, so asking again after a lost connection is
/// safe. The waits add up to at most `MAX_EXTRA_WAIT`. The error is the last attempt's, so the caller
/// sees whether the host answered.
/// shortcut: Retry-After in HTTP-date form is ignored, upgrade if the host is seen sending it.
pub(crate) fn get_with_retry(
    attempt: &dyn Fn() -> Result<String, GetError>,
    sleep: &dyn Fn(Duration),
) -> Result<String, GetError> {
    let mut slept = Duration::ZERO;
    let mut timed_out = false;
    for n in 0.. {
        let mut failure = match attempt() {
            Ok(body) => return Ok(body),
            Err(failure) => failure,
        };
        let retry_after = match &failure {
            GetError::Fatal(_) | GetError::Throttled { .. } => return Err(failure),
            GetError::Retryable { retry_after, .. } => *retry_after,
            GetError::Unreachable(_) => None,
            GetError::TimedOut(_) => {
                timed_out = true;
                None
            }
        };
        if n == RETRIES || (timed_out && n > 0) {
            let attempts = format!(", gave up after {} attempts", n + 1);
            failure.text().push_str(&attempts);
            return Err(failure);
        }
        let wait = retry_after
            .map_or(BACKOFF.get(n).copied().unwrap_or_default(), |d| {
                d.min(MAX_RETRY_AFTER)
            })
            .min(MAX_EXTRA_WAIT - slept);
        sleep(wait);
        slept += wait;
    }
    unreachable!()
}

// A timeout is asked again once: one stalled connection in a scan of hundreds says little about the
// host, and a second timeout ends it. A limit on a blocking socket can surface as `WouldBlock`, which
// ureq turns into `TimedOut` while reading the answer but not while writing the request, where a TLS
// handshake that stalls can run out.
pub(crate) fn classify(answer: Result<ureq::Response, ureq::Error>) -> Result<String, GetError> {
    use std::io::ErrorKind;
    let limit = |kind| matches!(kind, ErrorKind::TimedOut | ErrorKind::WouldBlock);
    match answer {
        Ok(response) => {
            let what = format!("esplora body of {}", response.get_url());
            response.into_string().map_err(|e| {
                let text = format!("{what}: {e}");
                match e.kind() {
                    kind if limit(kind) => GetError::TimedOut(text),
                    ErrorKind::ConnectionReset
                    | ErrorKind::ConnectionAborted
                    | ErrorKind::UnexpectedEof => GetError::Unreachable(text),
                    _ => GetError::Fatal(text),
                }
            })
        }
        Err(ureq::Error::Status(code @ (429 | 502 | 503 | 504), response)) => {
            let retry_after = response
                .header("Retry-After")
                .and_then(|v| v.trim().parse::<u64>().ok())
                .map(Duration::from_secs);
            let what = format!("esplora get: HTTP status {code}");
            Err(match code {
                429 => GetError::Throttled { retry_after, what },
                _ => GetError::Retryable { retry_after, what },
            })
        }
        Err(e @ ureq::Error::Transport(_)) => {
            let timed_out = std::error::Error::source(&e)
                .and_then(|source| source.downcast_ref::<std::io::Error>())
                .is_some_and(|io| limit(io.kind()));
            let text = format!("esplora get: {e}");
            Err(if timed_out {
                GetError::TimedOut(text)
            } else {
                GetError::Unreachable(text)
            })
        }
        Err(e) => Err(GetError::Fatal(format!("esplora get: {e}"))),
    }
}

/// The index of the host to use: the cached one while it is under `HOST_TRUST` old, else the first
/// in `hosts` whose `probe` returns the testnet4 genesis hash, which is then cached as of `now`. A
/// host that answers another hash is skipped like one that does not answer. A host in `skipped` (a
/// scan caught it lying) is neither used nor probed. No host passing fails with `esplora get: no
/// testnet4 host is reachable`, naming each host's failure, and that round is remembered for
/// `PROBE_FAILURE_TTL`: a caller inside it gets the same error with no probe.
///
/// Three rules for `limits`, the hosts that answered 429. A host under a limit is never used and never
/// probed, the cached host included. An earlier host that came out of a limit after the cached verdict
/// was made wins back: the verdict is dropped and the list is probed from the top, so the own node
/// returns at the cost of one probe. A probe's 429 limits its host like a GET's, from when it answered.
#[cfg(test)]
pub(crate) fn pick_host(
    hosts: &[HostSpec],
    probe: &dyn Fn(&HostSpec) -> Result<String, GetError>,
    now: Instant,
    cache: &HostChoice,
    skipped: &[usize],
    limits: &Limits,
) -> Result<usize, MobileSignerError> {
    let generation = cache.generation();
    pick_host_on(
        KeyNetwork::Test,
        hosts,
        probe,
        now,
        cache,
        generation,
        skipped,
        limits,
    )
}

/// `pick_host` for the chain of `network`: its genesis hash is the one a host must answer.
/// `generation` is `cache`'s, read together with `hosts`. A switch since then may have replaced
/// `hosts`. The pick then stores no verdict. When its turn to probe comes, it fails without probing,
/// unless the verdict it finds already stands for `hosts`. So the picks queued behind a round never
/// probe the old list one after another.
#[allow(clippy::too_many_arguments)]
pub(crate) fn pick_host_on(
    network: KeyNetwork,
    hosts: &[HostSpec],
    probe: &dyn Fn(&HostSpec) -> Result<String, GetError>,
    now: Instant,
    cache: &HostChoice,
    generation: u64,
    skipped: &[usize],
    limits: &Limits,
) -> Result<usize, MobileSignerError> {
    let (genesis, name) = genesis_of(network);
    // One copy of the table per look at the verdict, so a look and the round after it never see two
    // states of it.
    let limit_ends = || -> Vec<Option<Instant>> {
        let table = limits.lock().unwrap_or_else(|p| p.into_inner());
        hosts
            .iter()
            .map(|host| {
                table
                    .iter()
                    .find(|(base, _)| *base == host.base)
                    .map(|(_, end)| *end)
            })
            .collect()
    };
    let age = |at: &Instant| now.saturating_duration_since(*at);
    let limited = |ends: &[Option<Instant>], index: usize| ends[index].filter(|end| now < *end);
    // A verdict made at `at` stands only while no host before `before` came out of a limit since then.
    let freed_since = |ends: &[Option<Instant>], at: Instant, before: usize| {
        ends[..before]
            .iter()
            .any(|end| end.is_some_and(|end| at < end && end <= now))
    };
    // The answer `verdict` gives this pick with no probe, if it stands.
    let stands = |verdict: &Option<HostVerdict>, ends: &[Option<Instant>]| {
        // The cached host counts only where this list has it.
        let cached = match verdict {
            Some(HostVerdict::Chosen(base, verified)) => hosts
                .iter()
                .position(|host| host.base == *base)
                .map(|index| (index, *verified)),
            _ => None,
        };
        match (verdict, cached) {
            (_, Some((index, verified)))
                if age(&verified) < HOST_TRUST
                    && !skipped.contains(&index)
                    && limited(ends, index).is_none()
                    && !freed_since(ends, verified, index) =>
            {
                Some(Ok(index))
            }
            (Some(HostVerdict::NoneReachable(at, error)), _)
                if age(at) < PROBE_FAILURE_TTL && !freed_since(ends, *at, hosts.len()) =>
            {
                Some(Err(MobileSignerError::InvalidPsbtJson(error.clone())))
            }
            _ => None,
        }
    };
    let _round = cache
        .probing
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner());
    // The round this pick waited for may have left a verdict.
    let (verdict, current) = {
        let state = cache.state();
        (state.verdict.clone(), state.generation)
    };
    let ends = limit_ends();
    if let Some(answer) = stands(&verdict, &ends) {
        return answer;
    }
    if current != generation {
        return Err(MobileSignerError::InvalidPsbtJson(format!(
            "esplora get: the node changed while this request waited, so no {name} host was asked"
        )));
    }
    let store = |found: HostVerdict| {
        let mut state = cache.state();
        if state.generation == generation {
            state.verdict = Some(found);
        }
    };
    let mut failures = Vec::with_capacity(hosts.len());
    let began = Instant::now();
    for (index, host) in hosts.iter().enumerate() {
        if skipped.contains(&index) {
            failures.push(format!("{}: skipped, it lied", host.base));
            continue;
        }
        if let Some(end) = limited(&ends, index) {
            failures.push(limited_text(host.base, end, now));
            continue;
        }
        match probe(host) {
            Ok(body) if body.trim() == genesis => {
                store(HostVerdict::Chosen(host.base, now));
                return Ok(index);
            }
            Ok(body) => {
                let shown: String = body.trim().chars().take(24).collect();
                failures.push(format!("{}: block 0 is {shown:?}, not {name}", host.base));
            }
            Err(GetError::Throttled { retry_after, .. }) => {
                // This probe and the ones before it may have taken seconds.
                let answered = now + began.elapsed();
                let end = limit_host(limits, host.base, retry_after, answered);
                failures.push(limited_text(host.base, end, answered));
            }
            Err(mut failure) => failures.push(format!("{}: {}", host.base, failure.text())),
        }
    }
    let error = format!(
        "esplora get: no {name} host is reachable ({})",
        failures.join("; ")
    );
    store(HostVerdict::NoneReachable(now, error.clone()));
    Err(MobileSignerError::InvalidPsbtJson(error))
}

/// Forgets the host in use after a GET that got no whole answer (no connection, TLS, a reset, a body
/// cut short, a timeout), so the next call probes again, and calls `lost`. A status or an unreadable
/// body is the host answering and changes nothing.
pub(crate) fn forget_host_if_unreachable(
    got: &Result<String, GetError>,
    cache: &HostChoice,
    lost: &dyn Fn(),
) {
    if matches!(got, Err(GetError::Unreachable(_) | GetError::TimedOut(_))) {
        cache.state().verdict = None;
        lost();
    }
}

#[cfg(test)]
pub(crate) fn on_host(url: &str, base: &str) -> String {
    on_host_from(ESPLORA_TESTNET4, url, base)
}

/// `url` with the `canonical` base swapped for `base`. Any other URL is returned as it is.
pub(crate) fn on_host_from(canonical: &str, url: &str, base: &str) -> String {
    match url.strip_prefix(canonical) {
        Some(rest) => format!("{base}{rest}"),
        None => url.to_string(),
    }
}

/// `url` through `unseen_by_caches` when it asks about an address. blockstream.info keeps such an answer for 10 seconds in
/// several caches that expire apart, so just after a payment one address could answer from before it and the next from
/// after it.
fn past_caches(url: String) -> String {
    match url.contains("/address/") {
        true => unseen_by_caches(url),
        false => url,
    }
}

/// `url` with a query no earlier read used, so the answer is the host's and not a cache's. Measured on 2026-12-23 on
/// blockstream.info: a request header `Cache-Control: no-cache` still got cached answers, and a new query got none in 12 reads.
fn unseen_by_caches(url: String) -> String {
    static READS: AtomicU64 = AtomicU64::new(0);
    let since = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_or(0, |since| since.as_millis());
    let read = READS.fetch_add(1, Ordering::Relaxed);
    format!("{url}?read={since}-{read}")
}

// The connect and each read get the host's whole-probe limit too: a host that cannot say its block 0
// hash in time is skipped for the next one instead of holding the scan. The answer goes through
// `classify`, so a probe's 429 arrives as `Throttled` with its Retry-After.
pub(crate) fn probe_genesis(host: &HostSpec) -> Result<String, GetError> {
    let limit = host.probe_timeout();
    classify(
        agent(limit, limit, limit)
            .get(&format!("{}/block-height/0", host.base))
            .call(),
    )
}

/// One attempt at a GET on `base`, made only while `base` is under no limit. A 429 limits `base` and
/// fails `Throttled`, and so does an attempt not made, each with the limit's text. `get_with_retry`
/// never asks a `Throttled` again, so once one lookup of a batch records a 429 its siblings make no
/// further attempt on that host. An attempt not made records nothing. Nothing here forgets the host or
/// calls `lost`, because a 429 is the host answering.
pub(crate) fn attempt_unless_limited(
    base: &'static str,
    call: &dyn Fn() -> Result<String, GetError>,
    limits: &Limits,
    clock: &dyn Fn() -> Instant,
) -> Result<String, GetError> {
    let now = clock();
    if let Some(end) = limit_end(limits, base).filter(|end| now < *end) {
        return Err(GetError::Throttled {
            retry_after: None,
            what: format!("esplora get: {}", limited_text(base, end, now)),
        });
    }
    match call() {
        Err(GetError::Throttled { retry_after, .. }) => {
            let now = clock(); // the call may have taken seconds
            let end = limit_host(limits, base, retry_after, now);
            Err(GetError::Throttled {
                retry_after,
                what: format!("esplora get: {}", limited_text(base, end, now)),
            })
        }
        got => got,
    }
}

/// Limits `base` until `now` plus its Retry-After, or `LIMIT_DEFAULT` without one or with 0, at most
/// `LIMIT_MAX`, and returns when the limit ends. A limit already running past that end stands, so
/// siblings' 429s end the same whatever their order. The only writer of a `Limits`.
fn limit_host(
    limits: &Limits,
    base: &'static str,
    retry_after: Option<Duration>,
    now: Instant,
) -> Instant {
    let end = now
        + retry_after
            .filter(|wait| !wait.is_zero())
            .unwrap_or(LIMIT_DEFAULT)
            .min(LIMIT_MAX);
    let mut table = limits.lock().unwrap_or_else(|p| p.into_inner());
    match table.iter_mut().find(|(host, _)| *host == base) {
        Some((_, stored)) => {
            *stored = (*stored).max(end);
            *stored
        }
        None => {
            table.push((base, end));
            end
        }
    }
}

/// When the latest limit `base` set ends, or ended, or None if it never answered 429.
fn limit_end(limits: &Limits, base: &str) -> Option<Instant> {
    limits
        .lock()
        .unwrap_or_else(|p| p.into_inner())
        .iter()
        .find(|(host, _)| *host == base)
        .map(|(_, end)| *end)
}

/// `{base}: HTTP status 429, limited for {n} s more`, with n rounded up so the last second reads 1.
/// Every 429 text the wallet gives is built here, so `throttled` matches each by construction.
fn limited_text(base: &str, end: Instant, now: Instant) -> String {
    let left = end.saturating_duration_since(now);
    let n = left.as_secs() + u64::from(left.subsec_nanos() > 0);
    format!("{base}: HTTP status 429, limited for {n} s more")
}

/// `call` with the retry, forgetting the host in use and calling `lost` when the last attempt got no
/// whole answer, since a loss the retry recovered says the host answers. Every GET of the wallet goes
/// through here, the fee tiers included.
pub(crate) fn get_forgetting(
    call: &dyn Fn() -> Result<String, GetError>,
    sleep: &dyn Fn(Duration),
    hosts: &HostChoice,
    lost: &dyn Fn(),
) -> Result<String, MobileSignerError> {
    let got = get_with_retry(call, sleep);
    forget_host_if_unreachable(&got, hosts, lost);
    Ok(got?)
}

#[cfg(test)]
mod node_choice_tests {
    use super::*;
    use std::sync::atomic::{AtomicUsize, Ordering::SeqCst};
    use std::sync::mpsc;

    fn bases(choice: &NodeChoice) -> Vec<&'static str> {
        hosts_for(choice).unwrap().iter().map(|h| h.base).collect()
    }

    #[test]
    fn own_url_allows_https_and_http_only_on_tailscale() {
        for ok in [
            "https://node.example.org/testnet4/api",
            "https://node.example.org:3000/api/",
            "http://100.64.0.1:3002/api",
            "http://100.127.255.254/api",
            "http://box.tail1234.ts.net/api",
        ] {
            assert!(own_node_url(ok).is_ok(), "{ok}");
        }
        for bad in [
            "http://node.example.org/api",
            "http://100.63.0.1/api",
            "http://100.128.0.1/api",
            "http://192.168.1.2/api",
            "http://evilts.net/api",
            "ftp://node.example.org",
            "https://",
            "https://user@node.example.org/api",
            "https://node.example.org/api?x=1",
            "node.example.org",
            "",
        ] {
            assert!(own_node_url(bad).is_err(), "{bad}");
        }
        assert_eq!(
            own_node_url(" https://a.org/api/ ").unwrap(),
            "https://a.org/api"
        );
    }

    #[test]
    fn a_choice_maps_to_its_host_list_with_no_fallback_for_one_node() {
        assert_eq!(hosts_for(&NodeChoice::Auto).unwrap(), hosts_with(OWN_NODE));
        assert_eq!(bases(&NodeChoice::Blockstream), [ESPLORA_TESTNET4]);
        assert_eq!(
            bases(&NodeChoice::MempoolSpace),
            ["https://mempool.space/testnet4/api"]
        );
        let own = NodeChoice::Own {
            base: "https://n.example.org/api/".into(),
        };
        assert_eq!(bases(&own), ["https://n.example.org/api"]);
        assert_eq!(hosts_for(&own).unwrap()[0].operator, Operator::Mebit);
        assert!(
            hosts_for(&NodeChoice::Own {
                base: "http://n.org".into()
            })
            .is_err()
        );
    }

    #[test]
    fn a_host_cached_from_a_replaced_list_never_vouches_for_a_host_of_the_new_one() {
        let spec = |base| HostSpec {
            base,
            operator: Operator::Blockstream,
        };
        let old = [spec("https://a.example/api"), spec("https://b.example/api")];
        let new = [spec("https://c.example/api")];
        let limits = Limits::default();
        let cache = HostChoice::default();
        let now = Instant::now();
        // A pick that began on the old list finishes after the swap, leaving its second host cached.
        let first_down = |host: &HostSpec| -> Result<String, GetError> {
            if host.base == old[0].base {
                Err(GetError::Unreachable("down".into()))
            } else {
                Ok(TESTNET4_GENESIS.into())
            }
        };
        assert_eq!(
            pick_host(&old, &first_down, now, &cache, &[], &limits).unwrap(),
            1
        );
        // The shorter new list is probed: nothing indexes past its end, and its host is not trusted unprobed.
        let asked = Mutex::new(Vec::new());
        let probe = |host: &HostSpec| -> Result<String, GetError> {
            asked.lock().unwrap().push(host.base);
            Ok(TESTNET4_GENESIS.into())
        };
        assert_eq!(
            pick_host(&new, &probe, now, &cache, &[], &limits).unwrap(),
            0
        );
        assert_eq!(*asked.lock().unwrap(), [new[0].base]);
        // A host on both lists keeps the pass it earned, wherever it sits.
        let mixed = [spec("https://b.example/api"), spec("https://c.example/api")];
        assert_eq!(
            pick_host(&mixed, &probe, now, &cache, &[], &limits).unwrap(),
            1
        );
        assert_eq!(asked.lock().unwrap().len(), 1, "c passed already");
    }

    #[test]
    fn switching_sets_the_list_and_drops_the_trusted_host() {
        let cached = "https://cached.example/api";
        let cache = HostChoice::new(Some(HostVerdict::Chosen(cached, Instant::now())));
        switch_hosts(&NodeChoice::MempoolSpace, &cache).unwrap();
        assert_eq!(cache.hosts()[0].operator, Operator::MempoolSpace);
        assert_eq!(cache.verdict(), None);
        // A refused choice changes nothing.
        cache.state().verdict = Some(HostVerdict::Chosen(cached, Instant::now()));
        let bad = NodeChoice::Own {
            base: "http://n.org".into(),
        };
        assert!(switch_hosts(&bad, &cache).is_err());
        assert_eq!(cache.hosts().len(), 1);
        assert!(cache.verdict().is_some());
    }

    fn main_bases(choice: &NodeChoice) -> Vec<&'static str> {
        hosts_for_on(KeyNetwork::Main, choice)
            .unwrap()
            .iter()
            .map(|h| h.base)
            .collect()
    }

    #[test]
    fn each_network_has_its_own_hosts_and_the_build_node_is_testnet_only() {
        assert_eq!(
            main_bases(&NodeChoice::Auto),
            ["https://blockstream.info/api", "https://mempool.space/api"]
        );
        assert_eq!(
            main_bases(&NodeChoice::Blockstream),
            ["https://blockstream.info/api"]
        );
        assert_eq!(
            main_bases(&NodeChoice::MempoolSpace),
            ["https://mempool.space/api"]
        );
        let own = NodeChoice::Own {
            base: "https://n.example.org/api/".into(),
        };
        assert_eq!(main_bases(&own), ["https://n.example.org/api"]);
        // The build's private node serves testnet4: mainnet never lists it.
        let with_own = hosts_with_on(KeyNetwork::Main, Some(OWN_NODE_FIXTURE));
        assert_eq!(with_own, PUBLIC_MAINNET_HOSTS);
        let with_own = hosts_with_on(KeyNetwork::Test, Some(OWN_NODE_FIXTURE));
        assert_eq!(with_own[0].base, OWN_NODE_FIXTURE);
        assert_eq!(&with_own[1..], PUBLIC_TESTNET4_HOSTS);
    }

    const OWN_NODE_FIXTURE: &str = "http://100.64.0.1:3002/api";

    #[test]
    fn a_url_is_built_on_its_networks_base_and_moves_only_from_that_base() {
        assert_eq!(
            canonical_base(KeyNetwork::Main),
            "https://blockstream.info/api"
        );
        assert_eq!(
            Http::new(KeyNetwork::Main, || {}).canonical(),
            ESPLORA_MAINNET
        );
        assert_eq!(
            Http::new(KeyNetwork::Test, || {}).canonical(),
            ESPLORA_TESTNET4
        );
        let other = "https://mempool.space/api";
        assert_eq!(
            on_host_from(ESPLORA_MAINNET, &format!("{ESPLORA_MAINNET}/tx/ab"), other),
            "https://mempool.space/api/tx/ab"
        );
        // A testnet URL on the mainnet transport is not rewritten onto a mainnet host.
        let testnet = format!("{ESPLORA_TESTNET4}/tx/ab");
        assert_eq!(on_host_from(ESPLORA_MAINNET, &testnet, other), testnet);
    }

    // A transport standing for mainnet that records the URLs `EsploraSource` builds.
    struct MainnetTransport(Mutex<Vec<String>>);
    impl Transport for MainnetTransport {
        fn canonical(&self) -> &'static str {
            ESPLORA_MAINNET
        }
        fn get(&self, url: &str) -> Result<String, MobileSignerError> {
            self.0.lock().unwrap().push(url.to_string());
            Err(MobileSignerError::Network("recorded".into()))
        }
        fn broadcast(&self, _: &str, _: &str) -> Result<String, MobileSignerError> {
            unreachable!()
        }
    }

    #[test]
    fn the_source_builds_every_request_on_the_transports_network_base() {
        let transport = MainnetTransport(Mutex::new(Vec::new()));
        let source = EsploraSource(&transport);
        let address: Address = "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu"
            .parse::<Address<_>>()
            .unwrap()
            .assume_checked();
        let txid = Txid::from_str(&"11".repeat(32)).unwrap();
        let _ = source.summaries(&[&address]);
        let _ = source.history(&[&address]);
        let _ = source.utxos(&[&address]);
        let _ = source.tx(&txid);
        let _ = source.spends_from(&[txid]);
        let _ = source.fee_tiers();
        let _ = source.raw_tx(&txid);
        let urls = transport.0.lock().unwrap();
        assert!(!urls.is_empty());
        for url in urls.iter() {
            assert!(url.starts_with("https://blockstream.info/api/"), "{url}");
        }
    }

    #[test]
    fn a_host_must_answer_its_networks_genesis_and_no_other() {
        let hosts = [HostSpec {
            base: "https://a.example/api",
            operator: Operator::Blockstream,
        }];
        let says = |genesis: &'static str| {
            move |_: &HostSpec| -> Result<String, GetError> { Ok(format!("{genesis}\n")) }
        };
        let pick = |network, genesis| {
            pick_host_on(
                network,
                &hosts,
                &says(genesis),
                Instant::now(),
                &HostChoice::default(),
                0,
                &[],
                &Limits::default(),
            )
        };
        assert_eq!(pick(KeyNetwork::Main, MAINNET_GENESIS).unwrap(), 0);
        assert_eq!(pick(KeyNetwork::Test, TESTNET4_GENESIS).unwrap(), 0);
        let wrong = pick(KeyNetwork::Main, TESTNET4_GENESIS)
            .unwrap_err()
            .to_string();
        assert!(wrong.contains("no mainnet host is reachable"), "{wrong}");
        assert!(wrong.contains("not mainnet"), "{wrong}");
        let wrong = pick(KeyNetwork::Test, MAINNET_GENESIS)
            .unwrap_err()
            .to_string();
        assert!(wrong.contains("not testnet4"), "{wrong}");
        assert_eq!(
            MAINNET_GENESIS,
            "000000000019d6689c085ae165831e934ff763ae46a2a6c172b3f1b60a8ce26f"
        );
    }

    /// How long a change of the host choice may take while a probe hangs. The probe never answers
    /// until it is let go, so any bound tells waiting on it from not waiting.
    const SWITCH_BOUND: Duration = Duration::from_millis(200);

    /// Runs `f` on its own thread in `s`. Returns what `f` returned if it returned inside
    /// `SWITCH_BOUND`, and None if it was still running then, so a test fails instead of hanging.
    fn within_bound<'scope, T: Send + 'scope>(
        s: &'scope std::thread::Scope<'scope, '_>,
        f: impl FnOnce() -> T + Send + 'scope,
    ) -> Option<T> {
        let (done, finished) = mpsc::channel();
        s.spawn(move || {
            let _ = done.send(f());
        });
        finished.recv_timeout(SWITCH_BOUND).ok()
    }

    /// Waits for a pick to reach its probe. One that never does fails the test instead of hanging it.
    fn reached(in_probe: &mpsc::Receiver<()>) {
        let entered = in_probe.recv_timeout(Duration::from_secs(5));
        entered.expect("the pick never reached its probe");
    }

    /// A pick over the hosts of `cache`, read with their generation as `pick_current` reads them.
    fn pick_from(
        cache: &HostChoice,
        probe: &dyn Fn(&HostSpec) -> Result<String, GetError>,
        limits: &Limits,
    ) -> Result<usize, MobileSignerError> {
        let (hosts, generation) = cache.hosts_and_generation();
        let now = Instant::now();
        pick_host_on(
            KeyNetwork::Test,
            hosts,
            probe,
            now,
            cache,
            generation,
            &[],
            limits,
        )
    }

    /// Runs `change` on its own thread while a pick over the hosts of `cache` waits in its first
    /// probe, then lets every probe answer `answer` (a body, or a failure). Returns whether `change`
    /// returned inside `SWITCH_BOUND`, and the pick's own result.
    fn while_a_probe_hangs(
        cache: &HostChoice,
        answer: Result<&'static str, &'static str>,
        change: impl FnOnce() + Send,
    ) -> (bool, Result<usize, MobileSignerError>) {
        let (entered, in_probe) = mpsc::channel();
        let (release, released) = mpsc::channel::<()>();
        let released = Mutex::new(released);
        let probe = |_: &HostSpec| -> Result<String, GetError> {
            entered.send(()).unwrap();
            let _ = released.lock().unwrap().recv();
            answer
                .map(String::from)
                .map_err(|why| GetError::Unreachable(why.into()))
        };
        let limits = Limits::default();
        std::thread::scope(|s| {
            let pick = s.spawn(|| pick_from(cache, &probe, &limits));
            reached(&in_probe);
            let changed = within_bound(s, change).is_some();
            drop(release);
            (changed, pick.join().unwrap())
        })
    }

    // A tap on the node page ran `chain_use_node` on the main thread, where it waited out a 4-5 s
    // probe of a host it was about to drop (ANR, 2026-11-26).
    #[test]
    fn a_switch_while_a_probe_hangs_returns_without_waiting_for_it() {
        let cache = HostChoice::over(PUBLIC_TESTNET4_HOSTS[..1].to_vec());
        let (switched, _) = while_a_probe_hangs(&cache, Ok(TESTNET4_GENESIS), || {
            switch_hosts(&NodeChoice::MempoolSpace, &cache).unwrap();
        });
        assert!(
            switched,
            "the switch waited on the probe: no return inside {SWITCH_BOUND:?}"
        );
        assert_eq!(cache.hosts()[0].operator, Operator::MempoolSpace);
    }

    // A failure planted by the old list's round would answer the new list from memory for
    // `PROBE_FAILURE_TTL`, and a pass would spare the new list its probe.
    #[test]
    fn a_round_begun_before_a_switch_leaves_no_verdict_and_the_next_pick_probes_the_new_list() {
        let cases = [
            (Err("down"), NodeChoice::MempoolSpace),
            (Ok(TESTNET4_GENESIS), NodeChoice::Blockstream),
        ];
        for (answer, choice) in cases {
            // Auto's public hosts, so that either choice is another list.
            let cache = HostChoice::over(PUBLIC_TESTNET4_HOSTS.to_vec());
            let (switched, old) = while_a_probe_hangs(&cache, answer, || {
                switch_hosts(&choice, &cache).unwrap();
            });
            assert!(switched, "{answer:?}: the switch waited on the probe");
            assert_eq!(
                old.is_ok(),
                answer.is_ok(),
                "the round answers its own pick"
            );
            let asked = Mutex::new(Vec::new());
            let probe = |host: &HostSpec| -> Result<String, GetError> {
                asked.lock().unwrap().push(host.base);
                Ok(TESTNET4_GENESIS.into())
            };
            let picked = pick_from(&cache, &probe, &Limits::default());
            assert_eq!(picked.unwrap(), 0, "{answer:?}");
            assert_eq!(
                *asked.lock().unwrap(),
                [cache.hosts()[0].base],
                "{answer:?}"
            );
        }
    }

    #[test]
    fn two_picks_with_no_verdict_probe_once() {
        let cache = HostChoice::default();
        let limits = Limits::default();
        let probes = AtomicUsize::new(0);
        let (entered, in_probe) = mpsc::channel();
        let (release, released) = mpsc::channel::<()>();
        let released = Mutex::new(released);
        let probe = |_: &HostSpec| -> Result<String, GetError> {
            probes.fetch_add(1, SeqCst);
            entered.send(()).unwrap();
            let _ = released.lock().unwrap().recv();
            Ok(TESTNET4_GENESIS.into())
        };
        let pick = || {
            let one = &PUBLIC_TESTNET4_HOSTS[..1];
            pick_host(one, &probe, Instant::now(), &cache, &[], &limits)
        };
        std::thread::scope(|s| {
            let first = s.spawn(pick);
            reached(&in_probe);
            let second = s.spawn(pick);
            // Time for the second pick to start a probe of its own, were it not to wait.
            let _ = in_probe.recv_timeout(Duration::from_millis(200));
            drop(release);
            assert_eq!(first.join().unwrap().unwrap(), 0);
            assert_eq!(second.join().unwrap().unwrap(), 0);
        });
        assert_eq!(
            probes.into_inner(),
            1,
            "the second pick waited for the round"
        );
    }

    // Up to `WINDOW` GETs queue behind one round. Were each to probe the old list in turn after a
    // switch, the new list would wait behind all of them, and blockstream.info would count each probe.
    #[test]
    fn picks_queued_behind_a_round_over_a_replaced_list_fail_without_probing_it() {
        let cache = HostChoice::over(PUBLIC_TESTNET4_HOSTS[..1].to_vec());
        let limits = Limits::default();
        let probes = AtomicUsize::new(0);
        let (entered, in_probe) = mpsc::channel();
        let (release, released) = mpsc::channel::<()>();
        let released = Mutex::new(released);
        let probe = |_: &HostSpec| -> Result<String, GetError> {
            probes.fetch_add(1, SeqCst);
            entered.send(()).unwrap();
            let _ = released.lock().unwrap().recv();
            Err(GetError::TimedOut("timed out".into()))
        };
        // A pick reads its list with its generation, as `pick_current` does, then says it has.
        let pick = |ready: mpsc::Sender<()>| {
            let (hosts, generation) = cache.hosts_and_generation();
            let _ = ready.send(());
            let now = Instant::now();
            pick_host_on(
                KeyNetwork::Test,
                hosts,
                &probe,
                now,
                &cache,
                generation,
                &[],
                &limits,
            )
        };
        std::thread::scope(|s| {
            let (ready, all_read) = mpsc::channel();
            let first = s.spawn({
                let ready = ready.clone();
                move || pick(ready)
            });
            reached(&in_probe);
            let queued: Vec<_> = (0..3)
                .map(|_| {
                    let ready = ready.clone();
                    s.spawn(move || pick(ready))
                })
                .collect();
            for _ in 0..4 {
                all_read.recv().unwrap();
            }
            let switch = || switch_hosts(&NodeChoice::MempoolSpace, &cache).unwrap();
            let switched = within_bound(s, switch).is_some();
            drop(release);
            assert!(switched, "the switch waited on the probe");
            assert!(first.join().unwrap().is_err(), "its own round timed out");
            for pick in queued {
                match pick.join().unwrap() {
                    Err(MobileSignerError::InvalidPsbtJson(m)) => assert!(
                        m.starts_with("esplora get: ") && m.contains("the node changed"),
                        "{m}"
                    ),
                    other => panic!("expected the node changed, got {other:?}"),
                }
            }
        });
        assert_eq!(probes.into_inner(), 1, "only the round in flight probed");
        assert_eq!(cache.verdict(), None, "the round's failure was not kept");
    }

    // A pick reads its list with the generation that goes with it, and a switch writes both at once.
    // Were either split in two, a pick could pair the old list with the new generation, probe the old
    // list, and leave its failure in force for the new one. One pick reads just before a switch, and
    // one the moment the generation moves.
    #[test]
    fn a_pick_racing_a_switch_leaves_no_failure_for_the_new_list() {
        // blockstream.info, the old list, is down, and mempool.space, the new one, is up.
        let probe = |host: &HostSpec| -> Result<String, GetError> {
            match host.operator {
                Operator::Blockstream => Err(GetError::Unreachable("down".into())),
                _ => Ok(TESTNET4_GENESIS.into()),
            }
        };
        let limits = Limits::default();
        for before in [true, false] {
            let cache = HostChoice::over(PUBLIC_TESTNET4_HOSTS[..1].to_vec());
            let (started, start) = mpsc::channel();
            std::thread::scope(|s| {
                let racer = s.spawn(|| {
                    let deadline = Instant::now() + Duration::from_secs(5);
                    while !before && cache.generation() == 0 {
                        assert!(
                            Instant::now() < deadline,
                            "the switch never moved the generation"
                        );
                        std::thread::yield_now();
                    }
                    let _ = started.send(());
                    pick_from(&cache, &probe, &limits)
                });
                if before {
                    start.recv().unwrap();
                    std::thread::sleep(Duration::from_millis(20));
                }
                switch_hosts(&NodeChoice::MempoolSpace, &cache).unwrap();
                let _ = racer.join().unwrap();
            });
            let picked = pick_from(&cache, &probe, &limits);
            let left = cache.verdict();
            assert_eq!(
                picked.ok(),
                Some(0),
                "read before: {before}, left: {left:?}"
            );
        }
    }

    // A pick that read its list before a switch still takes the verdict the new list's round left,
    // where its own list has that host, rather than failing as if it had nothing to go on.
    #[test]
    fn a_pick_over_a_replaced_list_takes_a_verdict_that_stands_for_it() {
        let cache = HostChoice::over(PUBLIC_TESTNET4_HOSTS.to_vec());
        let limits = Limits::default();
        let (old, generation) = cache.hosts_and_generation();
        switch_hosts(&NodeChoice::MempoolSpace, &cache).unwrap();
        let up = |_: &HostSpec| -> Result<String, GetError> { Ok(TESTNET4_GENESIS.into()) };
        assert_eq!(pick_from(&cache, &up, &limits).unwrap(), 0);
        let unasked =
            |host: &HostSpec| -> Result<String, GetError> { panic!("probed {}", host.base) };
        let now = Instant::now();
        let picked = pick_host_on(
            KeyNetwork::Test,
            old,
            &unasked,
            now,
            &cache,
            generation,
            &[],
            &limits,
        );
        assert_eq!(
            picked.unwrap(),
            1,
            "mempool.space, the old list's second host"
        );
    }

    // The node page's card also fires on the node already in use. That tap must neither fail the
    // requests of a sync in flight nor drop the host they trust.
    #[test]
    fn a_switch_to_the_hosts_in_use_changes_nothing() {
        let cache = HostChoice::over(PUBLIC_TESTNET4_HOSTS[..1].to_vec());
        let limits = Limits::default();
        let probes = AtomicUsize::new(0);
        let up = |_: &HostSpec| -> Result<String, GetError> {
            probes.fetch_add(1, SeqCst);
            Ok(TESTNET4_GENESIS.into())
        };
        // A request read its list before the tap.
        let (hosts, generation) = cache.hosts_and_generation();
        switch_hosts(&NodeChoice::Blockstream, &cache).unwrap();
        let now = Instant::now();
        let picked = pick_host_on(
            KeyNetwork::Test,
            hosts,
            &up,
            now,
            &cache,
            generation,
            &[],
            &limits,
        );
        assert_eq!(picked.unwrap(), 0, "the request goes on");
        switch_hosts(&NodeChoice::Blockstream, &cache).unwrap();
        assert_eq!(pick_from(&cache, &up, &limits).unwrap(), 0);
        assert_eq!(
            probes.into_inner(),
            1,
            "the host verified before the tap is still trusted"
        );
    }

    /// Held by each test that changes the mainnet hosts, which every test of this process shares.
    pub(super) static MAINNET_IN_USE: Mutex<()> = Mutex::new(());

    /// What `Http` asked a host for each of `paths`, read at the same time, as the host saw them.
    fn asked_of_a_host(paths: &[&str]) -> Vec<String> {
        use std::io::{BufRead, BufReader, Write};
        let _in_use = MAINNET_IN_USE.lock().unwrap_or_else(|p| p.into_inner());
        let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        let base: &'static str = format!("http://{}/api", listener.local_addr().unwrap()).leak();
        let net = net_of(KeyNetwork::Main);
        {
            let mut state = net.chosen.state();
            state.hosts = vec![HostSpec {
                base,
                operator: Operator::Blockstream,
            }]
            .leak();
            state.verdict = Some(HostVerdict::Chosen(base, Instant::now()));
        }
        let http = Http::new(KeyNetwork::Main, || {});
        let asked = std::thread::scope(|scope| {
            for path in paths {
                let http = &http;
                scope.spawn(move || http.get(&format!("{ESPLORA_MAINNET}{path}")).unwrap());
            }
            let answer = |_| {
                let (mut socket, _) = listener.accept().unwrap();
                let mut lines = BufReader::new(socket.try_clone().unwrap()).lines();
                let line = lines.next().unwrap().unwrap();
                for header in lines {
                    if header.unwrap().is_empty() {
                        break;
                    }
                }
                let ok = "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\n[]";
                socket.write_all(ok.as_bytes()).unwrap();
                let path = line.split(' ').nth(1).unwrap();
                path.strip_prefix("/api").unwrap().to_string()
            };
            paths.iter().map(answer).collect()
        });
        chain_use_node(NodeChoice::Auto, KeyNetwork::Main).unwrap();
        asked
    }

    // blockstream.info answered an address from a cache up to 10 seconds old, and a query it had not seen from its index
    // (issue #139). A path of its own, the same for a wallet's balance, coins and history.
    #[test]
    fn every_read_about_an_address_asks_for_a_url_no_read_asked_before() {
        let paths = [
            "/address/bc1qa",
            "/address/bc1qa/utxo",
            "/address/bc1qa/txs",
        ];
        let reads: Vec<&str> = paths.iter().copied().cycle().take(24).collect();
        let asked = asked_of_a_host(&reads);
        let urls: HashSet<&String> = asked.iter().collect();
        assert_eq!(urls.len(), asked.len(), "{asked:?}");
        for path in paths {
            let same = asked
                .iter()
                .filter(|url| url.split_once('?').is_some_and(|(asked, _)| asked == path));
            assert_eq!(same.count(), 8, "{path} with a query, in {asked:?}");
        }
    }

    // What a block or a txid names does not change with a payment, and `answered_404` finds these paths in the error text.
    #[test]
    fn a_read_about_anything_but_an_address_asks_for_the_url_as_it_is() {
        let paths = [
            "/tx/ab",
            "/tx/ab/hex",
            "/tx/ab/merkle-proof",
            "/block/cd/header",
            "/block-height/0",
            "/blocks/tip/height",
            "/fee-estimates",
            "/v1/fees/recommended",
        ];
        let mut asked = asked_of_a_host(&paths);
        asked.sort();
        let mut expected = paths.map(str::to_string);
        expected.sort();
        assert_eq!(asked, expected);
    }

    #[test]
    fn a_switch_on_one_network_leaves_the_other_hosts_trust_and_limits_alone() {
        let _in_use = MAINNET_IN_USE.lock().unwrap_or_else(|p| p.into_inner());
        let main = net_of(KeyNetwork::Main);
        let test = net_of(KeyNetwork::Test);
        assert!(!std::ptr::eq(main, test));
        let before = test.chosen.hosts();
        test.chosen.state().verdict =
            Some(HostVerdict::Chosen("https://t.example", Instant::now()));
        chain_use_node(NodeChoice::Blockstream, KeyNetwork::Main).unwrap();
        assert_eq!(main.chosen.hosts(), [PUBLIC_MAINNET_HOSTS[0]]);
        assert_eq!(test.chosen.hosts(), before);
        assert!(test.chosen.verdict().is_some());
        test.chosen.state().verdict = None;
        chain_use_node(NodeChoice::Auto, KeyNetwork::Main).unwrap();
        assert_eq!(main.chosen.hosts(), PUBLIC_MAINNET_HOSTS);
    }
}

#[cfg(test)]
pub(crate) mod find_tx_tests {
    use super::node_choice_tests::MAINNET_IN_USE;
    use super::*;
    use std::sync::Arc;

    const TXID: &str = "4a5e1e4baab89f3a32518a88c31bc87f618f76673e2cc77ab2127b7afdeda33b";
    const BEST: &str = "00000000000000000000000000000000000000000000000000000000000000aa";
    const LOST: &str = "00000000000000000000000000000000000000000000000000000000000000bb";
    const TIP: u64 = 150_000;

    /// Every way a host can answer the question.
    #[derive(Clone, Copy, Debug, PartialEq)]
    enum Is {
        InMempool,
        InBlock,
        /// In a block that another one replaced on the host's own best chain.
        InLostBlock,
        /// In a block, and the host fails to say its tip.
        InBlockNoTip,
        /// In a block, and the host's request limit comes at the tip.
        InBlockLimitedTip,
        /// In a block, and the host says no more once it was asked for its tip.
        ThenSilentTip,
        /// In a block, and the host says no more once it was asked for the block of that height.
        ThenSilentBlock,
        /// In a block, and the host fails to say the block of that height.
        ThenNoBlock,
        /// In a block, and the host's request limit comes at the block of that height.
        ThenLimitedBlock,
        /// The transaction with a part that nobody can read.
        Unreadable,
        Without,
        /// A 404 from a host of the other network, or from no node at all.
        OtherNetwork,
        FourOhFourToAll,
        SignInPage,
        AnotherTx,
        ServerError,
        Refuses429,
        UnderLimit,
        NoConnection,
        Silent,
    }

    const EVERY: [Is; 20] = [
        Is::InMempool,
        Is::InBlock,
        Is::InLostBlock,
        Is::InBlockNoTip,
        Is::InBlockLimitedTip,
        Is::ThenSilentTip,
        Is::ThenSilentBlock,
        Is::ThenNoBlock,
        Is::ThenLimitedBlock,
        Is::Unreadable,
        Is::Without,
        Is::OtherNetwork,
        Is::FourOhFourToAll,
        Is::SignInPage,
        Is::AnotherTx,
        Is::ServerError,
        Is::Refuses429,
        Is::UnderLimit,
        Is::NoConnection,
        Is::Silent,
    ];

    /// What one host's answer says of the payment, by the rules of the question. None is no answer.
    fn says(host: Is) -> Option<TxSeen> {
        match host {
            Is::InBlock => Some(TxSeen::InBlock),
            Is::InMempool
            | Is::InLostBlock
            | Is::InBlockNoTip
            | Is::InBlockLimitedTip
            | Is::ThenSilentTip
            | Is::ThenSilentBlock
            | Is::ThenNoBlock
            | Is::ThenLimitedBlock
            | Is::Unreadable => Some(TxSeen::Unconfirmed),
            Is::Without => Some(TxSeen::NotKnown),
            _ => None,
        }
    }

    fn tx_json(txid: &str, block: Option<&str>) -> String {
        let status = match block {
            Some(hash) => format!(
                r#"{{"confirmed":true,"block_height":{},"block_hash":"{hash}","block_time":1700000000}}"#,
                TIP - 1
            ),
            None => r#"{"confirmed":false}"#.to_string(),
        };
        format!(
            r#"{{"txid":"{txid}","vin":[],"vout":[{{"value":1000}}],"size":100,"weight":400,"status":{status}}}"#
        )
    }

    struct Fake(Is);

    impl Transport for Fake {
        fn canonical(&self) -> &'static str {
            ESPLORA_TESTNET4
        }

        fn get(&self, url: &str) -> Result<String, MobileSignerError> {
            let refused = |what: String| {
                Err(MobileSignerError::InvalidPsbtJson(format!(
                    "esplora get: {what}"
                )))
            };
            let status = |code: u16| refused(format!("{url}: status code {code}"));
            let silent = || {
                std::thread::sleep(Duration::from_secs(4));
                status(500)
            };
            let path = url.strip_prefix(ESPLORA_TESTNET4).unwrap();
            match self.0 {
                Is::ServerError => return status(500),
                Is::Refuses429 => return refused("HTTP status 429".into()),
                Is::UnderLimit => {
                    let now = Instant::now();
                    return refused(limited_text("a host", now + Duration::from_secs(60), now));
                }
                Is::NoConnection => return refused(format!("{url}: Connection Failed")),
                Is::Silent => return silent(),
                Is::SignInPage => return Ok("<html>Sign in</html>".into()),
                Is::FourOhFourToAll => return status(404),
                _ => {}
            }
            match path {
                "/block-height/0" => Ok(genesis_of(match self.0 {
                    Is::OtherNetwork => KeyNetwork::Main,
                    _ => KeyNetwork::Test,
                })
                .0
                .to_string()),
                "/blocks/tip/height" => match self.0 {
                    Is::InBlockNoTip => status(500),
                    Is::InBlockLimitedTip => refused("HTTP status 429".into()),
                    Is::ThenSilentTip => silent(),
                    _ => Ok(TIP.to_string()),
                },
                _ if path.starts_with("/block-height/") => match self.0 {
                    Is::ThenSilentBlock => silent(),
                    Is::ThenNoBlock => status(500),
                    Is::ThenLimitedBlock => refused("HTTP status 429".into()),
                    _ => Ok(BEST.to_string()),
                },
                _ if path.split('?').next() == Some(&format!("/tx/{TXID}")) => match self.0 {
                    Is::InMempool => Ok(tx_json(TXID, None)),
                    Is::InBlock
                    | Is::InBlockNoTip
                    | Is::InBlockLimitedTip
                    | Is::ThenSilentTip
                    | Is::ThenSilentBlock
                    | Is::ThenNoBlock
                    | Is::ThenLimitedBlock => Ok(tx_json(TXID, Some(BEST))),
                    Is::InLostBlock => Ok(tx_json(TXID, Some(LOST))),
                    Is::AnotherTx => Ok(tx_json(LOST, Some(BEST))),
                    Is::Unreadable => Ok(format!(r#"{{"txid":"{TXID}","vin":7}}"#)),
                    _ => status(404),
                },
                _ => panic!("the question asked for {path}"),
            }
        }

        fn broadcast(&self, _: &str, _: &str) -> Result<String, MobileSignerError> {
            panic!("a question posts nothing")
        }
    }

    fn asked_of(hosts: &[Is], limit: Duration) -> Option<TxSeen> {
        let hosts: Vec<Fake> = hosts.iter().map(|host| Fake(*host)).collect();
        find_on(hosts, KeyNetwork::Test, TXID.parse().unwrap(), limit).ok()
    }

    // The payment is out once one host knows it, whatever the others say, and is not only when a node of this network says so
    // and none knows it. Nothing else a host can answer is a word on it.
    #[test]
    fn every_mix_of_one_to_three_hosts_answers_by_the_one_that_knows_most() {
        // Three hosts at once are one of each thing a host can come to: a word of its own, a quick failure, or none in time.
        let each = [
            Is::InBlock,
            Is::InMempool,
            Is::Without,
            Is::ServerError,
            Is::Silent,
        ];
        let mut mixes: Vec<Vec<Is>> = EVERY.iter().map(|a| vec![*a]).collect();
        mixes.extend(EVERY.iter().flat_map(|a| EVERY.map(|b| vec![*a, b])));
        for a in each {
            mixes.extend(each.iter().flat_map(|b| each.map(|c| vec![a, *b, c])));
        }
        assert_eq!(mixes.len(), 20 + 20 * 20 + 5 * 5 * 5);
        let wrong = Mutex::new(Vec::new());
        std::thread::scope(|scope| {
            for part in mixes.chunks(mixes.len() / 48 + 1) {
                let wrong = &wrong;
                scope.spawn(move || {
                    for mix in part {
                        let want = mix.iter().filter_map(|host| says(*host)).max();
                        // Only a silent host uses the whole limit, and the others get it to answer.
                        let got = asked_of(mix, Duration::from_millis(1_500));
                        if got != want {
                            wrong
                                .lock()
                                .unwrap()
                                .push(format!("{mix:?}: {got:?}, not {want:?}"));
                        }
                    }
                });
            }
        });
        let wrong = wrong.into_inner().unwrap();
        assert!(wrong.is_empty(), "{} wrong: {wrong:#?}", wrong.len());
    }

    // Only a proven block makes the answer that a payment is final, and the question asks a host no more than the proof takes.
    #[test]
    fn a_question_says_in_a_block_only_once_the_block_is_proven_and_asks_no_more_than_that() {
        struct Asked<'a>(Is, u64, &'a str, &'a Mutex<Vec<String>>);
        impl Transport for Asked<'_> {
            fn canonical(&self) -> &'static str {
                ESPLORA_TESTNET4
            }
            fn get(&self, url: &str) -> Result<String, MobileSignerError> {
                let path = url.strip_prefix(ESPLORA_TESTNET4).unwrap();
                let path = path.split('?').next().unwrap();
                self.3.lock().unwrap().push(path.into());
                if path != format!("/tx/{TXID}") {
                    return Fake(self.0).get(url);
                }
                let status = r#"{"confirmed":true"#;
                let Asked(_, height, block, _) = self;
                Ok(format!(
                    r#"{{"txid":"{TXID}","vin":[],"vout":[{{"value":1000}}],"size":100,"weight":400,"status":{status},"block_height":{height}{block}}}}}"#
                ))
            }
            fn broadcast(&self, _: &str, _: &str) -> Result<String, MobileSignerError> {
                panic!("a question posts nothing")
            }
        }
        let id = |hash: &str| format!(r#","block_hash":"{hash}""#);
        let (tx, tip) = (format!("/tx/{TXID}"), "/blocks/tip/height".to_string());
        let look = |height: u64| vec![format!("/block-height/{height}")];
        for (host, height, block, seen, looks) in [
            (Is::InBlock, TIP, id(BEST), TxSeen::InBlock, look(TIP)),
            (
                Is::InBlock,
                TIP - 4,
                id(BEST),
                TxSeen::InBlock,
                look(TIP - 4),
            ),
            (
                Is::InBlock,
                TIP - 4,
                id(LOST),
                TxSeen::Unconfirmed,
                look(TIP - 4),
            ),
            (
                Is::ThenNoBlock,
                TIP - 4,
                id(BEST),
                TxSeen::Unconfirmed,
                look(TIP - 4),
            ),
            (
                Is::ThenLimitedBlock,
                TIP - 4,
                id(BEST),
                TxSeen::Unconfirmed,
                look(TIP - 4),
            ),
            (Is::ThenNoBlock, TIP - 5, id(BEST), TxSeen::InBlock, vec![]),
            (
                Is::ThenNoBlock,
                TIP - 5,
                String::new(),
                TxSeen::InBlock,
                vec![],
            ),
            (
                Is::ThenNoBlock,
                TIP - 4,
                String::new(),
                TxSeen::Unconfirmed,
                vec![],
            ),
            (
                Is::ThenNoBlock,
                TIP + 1,
                id(BEST),
                TxSeen::Unconfirmed,
                vec![],
            ),
        ] {
            let asked = Mutex::default();
            let host = Asked(host, height, &block, &asked);
            let got = seen_on(&host, KeyNetwork::Test, &TXID.parse().unwrap(), &|| {});
            let mut want = vec![tx.clone(), tip.clone()];
            want.extend(looks);
            assert_eq!(got.ok(), Some(seen), "at {height} with {block}");
            assert_eq!(*asked.lock().unwrap(), want, "at {height} with {block}");
        }
    }

    #[test]
    fn a_question_of_no_host_is_an_error() {
        assert_eq!(asked_of(&[], Duration::from_secs(1)), None);
    }

    #[test]
    fn a_silent_host_costs_no_more_than_the_limit_and_leaves_the_others_answer() {
        assert!(FIND_TIMEOUT <= Duration::from_secs(20));
        let begun = Instant::now();
        assert_eq!(asked_of(&[Is::Silent], Duration::from_millis(300)), None);
        assert_eq!(
            asked_of(&[Is::Silent, Is::InMempool], Duration::from_millis(300)),
            Some(TxSeen::Unconfirmed)
        );
        assert_eq!(
            asked_of(&[Is::Without, Is::Silent], Duration::from_millis(300)),
            Some(TxSeen::NotKnown)
        );
        assert!(
            begun.elapsed() < Duration::from_secs(3),
            "{:?}",
            begun.elapsed()
        );
    }

    /// A host that takes its time, in milliseconds, over each of the three requests: the transaction, its tip, and the block of that
    /// height.
    struct Slow(Is, [u64; 3]);

    impl Transport for Slow {
        fn canonical(&self) -> &'static str {
            ESPLORA_TESTNET4
        }

        fn get(&self, url: &str) -> Result<String, MobileSignerError> {
            let request = match url.strip_prefix(ESPLORA_TESTNET4).unwrap() {
                "/blocks/tip/height" => 1,
                path if path.starts_with("/block-height/") => 2,
                _ => 0,
            };
            std::thread::sleep(Duration::from_millis(self.1[request]));
            Fake(self.0).get(url)
        }

        fn broadcast(&self, _: &str, _: &str) -> Result<String, MobileSignerError> {
            panic!("a question posts nothing")
        }
    }

    // The payment is out, and the host that shows it is only slow to say of which block. A host that never saw it is no word against that,
    // because on its word the user's clear lets the same payment go again.
    #[test]
    fn a_host_that_shows_the_payment_and_then_says_nothing_wins_over_one_without_it() {
        let limit = Duration::from_millis(400);
        for shows in [Is::ThenSilentTip, Is::ThenSilentBlock] {
            for hosts in [
                vec![shows],
                vec![shows, Is::Without],
                vec![Is::Without, shows],
                vec![Is::Without, shows, Is::Without],
                vec![shows, Is::Silent, Is::Without],
                vec![Is::ServerError, shows],
                vec![shows, shows],
            ] {
                let begun = Instant::now();
                assert_eq!(
                    asked_of(&hosts, limit),
                    Some(TxSeen::Unconfirmed),
                    "{hosts:?}"
                );
                assert!(
                    begun.elapsed() < limit * 4,
                    "{hosts:?}: {:?}",
                    begun.elapsed()
                );
            }
            // A finer word of another host still counts.
            assert_eq!(
                asked_of(&[shows, Is::InBlock], limit),
                Some(TxSeen::InBlock)
            );
        }
    }

    // A host that shows the payment knows it, whichever of its later answers fails, and without them it is in no block.
    #[test]
    fn a_host_that_fails_after_it_showed_the_payment_still_knows_it() {
        for shows in [
            Is::InBlockNoTip,
            Is::InBlockLimitedTip,
            Is::ThenNoBlock,
            Is::ThenLimitedBlock,
        ] {
            for hosts in [
                vec![shows],
                vec![shows, Is::Without],
                vec![Is::Without, shows],
            ] {
                let seen = asked_of(&hosts, Duration::from_secs(2));
                assert_eq!(seen, Some(TxSeen::Unconfirmed), "{hosts:?}");
            }
        }
    }

    /// A host that has the payment with this `status`, and its answers to the two requests after that: a body, or the status code of a
    /// failure. `looks` counts how often it was asked for the block of a height.
    #[derive(Clone)]
    struct Shows {
        status: String,
        tip: Result<String, u16>,
        block: Result<String, u16>,
        looks: Arc<Mutex<usize>>,
    }

    impl Shows {
        /// In the block `hash`, which has this many confirmations at the host's tip, and which the host answers with `block` when asked
        /// for the one of that height.
        fn deep(confirmations: u64, hash: Option<&str>, block: Result<&str, u16>) -> Self {
            let hash = hash.map_or(String::new(), |hash| format!(r#","block_hash":"{hash}""#));
            let height = TIP + 1 - confirmations;
            Self {
                status: format!(r#"{{"confirmed":true,"block_height":{height}{hash}}}"#),
                tip: Ok(TIP.to_string()),
                block: block.map(str::to_string),
                looks: Arc::default(),
            }
        }
    }

    impl Transport for Shows {
        fn canonical(&self) -> &'static str {
            ESPLORA_TESTNET4
        }

        fn get(&self, url: &str) -> Result<String, MobileSignerError> {
            let answer = match url.strip_prefix(ESPLORA_TESTNET4).unwrap() {
                "/blocks/tip/height" => self.tip.clone(),
                path if path.starts_with("/block-height/") => {
                    *self.looks.lock().unwrap() += 1;
                    self.block.clone()
                }
                _ => Ok(format!(
                    r#"{{"txid":"{TXID}","vin":[],"vout":[],"status":{}}}"#,
                    self.status
                )),
            };
            answer.map_err(|code| {
                MobileSignerError::InvalidPsbtJson(format!(
                    "esplora get: {url}: status code {code}"
                ))
            })
        }

        fn broadcast(&self, _: &str, _: &str) -> Result<String, MobileSignerError> {
            panic!("a question posts nothing")
        }
    }

    fn seen_by(host: &Shows) -> Option<TxSeen> {
        let hosts = vec![host.clone()];
        let limit = Duration::from_secs(5);
        find_on(hosts, KeyNetwork::Test, TXID.parse().unwrap(), limit).ok()
    }

    // Only a block settles a payment that has a cancel, so the word of one has to stand on more than the host's first answer.
    #[test]
    fn a_block_counts_only_when_the_host_names_it_at_its_height_too() {
        let cut = &BEST[..40];
        let line = format!("{BEST}\n");
        let cases = [
            ("the same block", Some(BEST), Ok(BEST), true),
            ("the same, with a line end", Some(BEST), Ok(&*line), true),
            ("another block", Some(LOST), Ok(BEST), false),
            ("no block at that height", Some(BEST), Err(404), false),
            ("a server error", Some(BEST), Err(500), false),
            ("a request limit", Some(BEST), Err(429), false),
            ("nothing", Some(BEST), Ok(""), false),
            ("a cut id", Some(BEST), Ok(cut), false),
            (
                "a sign-in page",
                Some(BEST),
                Ok("<html>Sign in</html>"),
                false,
            ),
            ("no id of its own", None, Ok(BEST), false),
            ("no id and no block there", None, Err(404), false),
            ("an id that is none", Some("zz"), Ok(BEST), false),
            ("an empty id", Some(""), Ok(""), false),
        ];
        for confirmations in [1, 2, 5] {
            for (what, own, block, shown) in cases {
                let host = Shows::deep(confirmations, own, block);
                let want = [TxSeen::Unconfirmed, TxSeen::InBlock][usize::from(shown)];
                let told = format!("{what}, {confirmations} confirmations");
                assert_eq!(seen_by(&host), Some(want), "{told}");
                let looks = usize::from(own.is_some_and(|own| own.len() == 64));
                assert_eq!(*host.looks.lock().unwrap(), looks, "{told}");
            }
        }
    }

    // Six confirmations are the depth at which the app takes a host's word everywhere else.
    #[test]
    fn a_block_six_deep_counts_with_no_look_at_it_and_one_five_deep_does_not() {
        for own in [Some(BEST), Some(LOST), None] {
            for (confirmations, want) in [
                (5, TxSeen::Unconfirmed),
                (6, TxSeen::InBlock),
                (7, TxSeen::InBlock),
                (TIP, TxSeen::InBlock),
            ] {
                let host = Shows::deep(confirmations, own, Err(500));
                assert_eq!(
                    seen_by(&host),
                    Some(want),
                    "{own:?}, {confirmations} confirmations"
                );
                let looks = usize::from(confirmations == 5 && own.is_some());
                assert_eq!(*host.looks.lock().unwrap(), looks, "{confirmations}");
            }
        }
    }

    // A host behind its own tip, or with none, cannot say how deep a block is.
    #[test]
    fn a_block_above_the_hosts_tip_or_with_no_tip_to_count_from_does_not_count() {
        let shown = Shows::deep(1, Some(BEST), Ok(BEST));
        let tips: [Result<&str, u16>; 8] = [
            Ok("149999"),
            Ok("0"),
            Ok("-1"),
            Ok(""),
            Ok("soon"),
            Ok("99999999999999999999999"),
            Err(404),
            Err(500),
        ];
        for tip in tips {
            let host = Shows {
                tip: tip.map(str::to_string),
                ..shown.clone()
            };
            assert_eq!(
                seen_by(&host),
                Some(TxSeen::Unconfirmed),
                "a tip of {tip:?}"
            );
        }
        for status in [
            r#"{"confirmed":true}"#.to_string(),
            format!(r#"{{"confirmed":true,"block_height":"{TIP}","block_hash":"{BEST}"}}"#),
            format!(r#"{{"confirmed":true,"block_height":-1,"block_hash":"{BEST}"}}"#),
            format!(r#"{{"confirmed":"true","block_height":{TIP},"block_hash":"{BEST}"}}"#),
            format!(
                r#"{{"confirmed":true,"block_height":{},"block_hash":"{BEST}"}}"#,
                u64::MAX
            ),
            format!(r#"{{"confirmed":false,"block_height":{TIP},"block_hash":"{BEST}"}}"#),
            "null".to_string(),
        ] {
            let host = Shows {
                status: status.clone(),
                ..shown.clone()
            };
            assert_eq!(seen_by(&host), Some(TxSeen::Unconfirmed), "{status}");
        }
        assert_eq!(seen_by(&shown), Some(TxSeen::InBlock), "{TIP} is its tip");
    }

    // Each request may take as long as a probe, so the three of one host can outlast the question.
    #[test]
    fn what_a_slow_host_said_before_the_limit_counts_and_nothing_after_it() {
        let limit = Duration::from_millis(1_200);
        let cases = [
            ("all in time", [100, 100, 100], TxSeen::InBlock),
            (
                "shown just before the limit",
                [700, 900, 0],
                TxSeen::Unconfirmed,
            ),
            (
                "the tip after the limit",
                [100, 1_600, 0],
                TxSeen::Unconfirmed,
            ),
            (
                "the block after the limit",
                [100, 100, 1_600],
                TxSeen::Unconfirmed,
            ),
            (
                "each in time, together after it",
                [500, 500, 500],
                TxSeen::Unconfirmed,
            ),
        ];
        for (what, pace, want) in cases {
            for others in [None, Some(Slow(Is::Without, [0; 3]))] {
                let alone = others.is_none();
                let hosts = std::iter::once(Slow(Is::InBlock, pace))
                    .chain(others)
                    .collect();
                let begun = Instant::now();
                let seen = find_on(hosts, KeyNetwork::Test, TXID.parse().unwrap(), limit);
                assert_eq!(seen.ok(), Some(want), "{what}, alone {alone}");
                assert!(begun.elapsed() < limit * 2, "{what}: {:?}", begun.elapsed());
            }
        }
    }

    /// What a host on this computer answers a path: the status and the body, or None to hold the request.
    pub(crate) type Says = Box<dyn Fn(&str) -> Option<(u16, String)> + Send>;

    /// A host on this computer, and every path it was asked for.
    pub(crate) fn serve(says: Says) -> (&'static str, Arc<Mutex<Vec<String>>>) {
        use std::io::{BufRead, BufReader, Write};
        let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        let base: &'static str = format!("http://{}/api", listener.local_addr().unwrap()).leak();
        let asked = Arc::new(Mutex::new(Vec::new()));
        let seen = asked.clone();
        std::thread::spawn(move || {
            let mut held = Vec::new();
            for socket in listener.incoming() {
                let mut socket = socket.unwrap();
                let mut lines = BufReader::new(socket.try_clone().unwrap()).lines();
                let Some(Ok(line)) = lines.next() else {
                    continue;
                };
                for header in lines {
                    if header.map_or(true, |header| header.is_empty()) {
                        break;
                    }
                }
                let path = line.split(' ').nth(1).unwrap();
                let path = path.strip_prefix("/api").unwrap_or(path).to_string();
                seen.lock().unwrap().push(path.clone());
                match says(&path) {
                    None => held.push(socket),
                    Some((status, body)) => {
                        let answer = format!(
                            "HTTP/1.1 {status} X\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
                            body.len()
                        );
                        let _ = socket.write_all(answer.as_bytes());
                    }
                }
            }
        });
        (base, asked)
    }

    fn node(tx: Option<String>) -> Says {
        Box::new(move |path| {
            Some(match (path, &tx) {
                ("/block-height/0", _) => (200, MAINNET_GENESIS.into()),
                ("/blocks/tip/height", _) => (200, TIP.to_string()),
                (path, Some(tx)) if path.starts_with("/tx/") => (200, tx.clone()),
                _ => (404, "Transaction not found".into()),
            })
        })
    }

    /// Runs `body` while the app's mainnet choice is `hosts`, with a verdict for the first, and puts the choice back.
    fn while_in_use(hosts: &[&'static str], body: impl FnOnce()) {
        let _in_use = MAINNET_IN_USE.lock().unwrap_or_else(|p| p.into_inner());
        let net = net_of(KeyNetwork::Main);
        let specs = hosts
            .iter()
            .map(|base| HostSpec {
                base,
                operator: Operator::Blockstream,
            })
            .collect::<Vec<_>>();
        let verdict = Some(HostVerdict::Chosen(hosts[0], Instant::now()));
        {
            let mut state = net.chosen.state();
            state.hosts = specs.leak();
            state.verdict = verdict.clone();
        }
        let generation = net.chosen.generation();
        body();
        assert_eq!(net.chosen.verdict(), verdict, "the host in use");
        assert_eq!(net.chosen.generation(), generation);
        let now: Vec<_> = net.chosen.hosts().iter().map(|host| host.base).collect();
        assert_eq!(now, hosts, "the hosts in use");
        chain_use_node(NodeChoice::Auto, KeyNetwork::Main).unwrap();
    }

    /// Runs `body` while the app's mainnet choice is `base` alone, already verified, whatever `body` leaves of that verdict.
    pub(crate) fn read_from<T>(base: &'static str, body: impl FnOnce() -> T) -> T {
        let _in_use = MAINNET_IN_USE.lock().unwrap_or_else(|p| p.into_inner());
        {
            let mut state = net_of(KeyNetwork::Main).chosen.state();
            state.hosts = vec![HostSpec {
                base,
                operator: Operator::Blockstream,
            }]
            .leak();
            state.verdict = Some(HostVerdict::Chosen(base, Instant::now()));
        }
        let read = body();
        chain_use_node(NodeChoice::Auto, KeyNetwork::Main).unwrap();
        read
    }

    fn ask() -> Result<TxSeen, MobileSignerError> {
        chain_find_tx(TXID.into(), KeyNetwork::Main)
    }

    // The export itself over real HTTP, on hosts of this computer: the second host has the payment that the host in use does not.
    #[test]
    fn the_export_asks_every_host_of_the_choice_and_changes_none_of_it() {
        let (without, asked_without) = serve(node(None));
        let (with, asked_with) = serve(node(Some(tx_json(TXID, None))));
        while_in_use(&[without, with], || {
            assert_eq!(ask().unwrap(), TxSeen::Unconfirmed);
            assert_eq!(ask().unwrap(), TxSeen::Unconfirmed);
        });
        let of_tx = |asked: &Arc<Mutex<Vec<String>>>| -> Vec<String> {
            let asked = asked.lock().unwrap();
            asked
                .iter()
                .filter(|path| path.starts_with("/tx/"))
                .cloned()
                .collect()
        };
        for asked in [of_tx(&asked_without), of_tx(&asked_with)] {
            assert_eq!(
                asked.len(),
                2,
                "each host is asked once by each question: {asked:?}"
            );
            assert_ne!(
                asked[0], asked[1],
                "a cache could answer the second question"
            );
            for path in asked {
                assert_eq!(path.split('?').next(), Some(&*format!("/tx/{TXID}")));
                assert!(path.contains('?'), "{path}");
            }
        }
    }

    // A list of one, as for a node the user picked, with each status as ureq and `classify` word it.
    #[test]
    fn the_export_over_one_host_reads_each_real_answer_by_the_same_rule() {
        let block = |hash| tx_json(TXID, Some(hash));
        let best: fn(&str) -> Option<(u16, String)> = |path| {
            (path.starts_with("/block-height/") && path != "/block-height/0")
                .then(|| (200, BEST.to_string()))
        };
        let with_best = move |tx: String| -> Says {
            let node = node(Some(tx));
            Box::new(move |path| best(path).or_else(|| node(path)))
        };
        let always = |status, body: &'static str| -> Says {
            Box::new(move |_| Some((status, body.to_string())))
        };
        let testnet: Says = Box::new(|path| {
            Some(match path {
                "/block-height/0" => (200, TESTNET4_GENESIS.into()),
                _ => (404, "Transaction not found".into()),
            })
        });
        let cases: Vec<(&str, Says, Option<TxSeen>)> = vec![
            ("a node without it", node(None), Some(TxSeen::NotKnown)),
            (
                "in the mempool",
                node(Some(tx_json(TXID, None))),
                Some(TxSeen::Unconfirmed),
            ),
            ("in a block", with_best(block(BEST)), Some(TxSeen::InBlock)),
            (
                "in a lost block",
                with_best(block(LOST)),
                Some(TxSeen::Unconfirmed),
            ),
            ("a node of the other network", testnet, None),
            ("a 404 to every path", always(404, "nothing here"), None),
            ("a sign-in page", always(200, "<html>Sign in</html>"), None),
            ("another transaction", node(Some(tx_json(LOST, None))), None),
            ("a server error", always(500, "oops"), None),
            ("a bad gateway", always(502, "oops"), None),
            ("a request limit", always(429, "Too Many Requests"), None),
        ];
        for (what, says, want) in cases {
            let (base, _) = serve(says);
            while_in_use(&[base], || assert_eq!(ask().ok(), want, "{what}"));
        }
        while_in_use(&["http://127.0.0.1:1/api"], || {
            assert_eq!(ask().ok(), None, "nobody listens")
        });
    }

    // The hosts of the export itself, with a shorter limit than the app's: one shows the payment and holds the request after that open.
    #[test]
    fn over_real_http_a_host_that_goes_silent_after_the_payment_wins_over_one_without_it() {
        for held in ["/blocks/tip/height", "/block-height/"] {
            let shows = node(Some(tx_json(TXID, Some(BEST))));
            let (quiet, asked) = serve(Box::new(move |path| {
                if path.starts_with(held) {
                    return None;
                }
                shows(path)
            }));
            let (without, _) = serve(node(None));
            let hosts = [quiet, without]
                .map(|base| HostSpec {
                    base,
                    operator: Operator::Blockstream,
                })
                .map(|host| OneHost::new(host, KeyNetwork::Main))
                .into();
            let limit = Duration::from_secs(1);
            let seen = find_on(hosts, KeyNetwork::Main, TXID.parse().unwrap(), limit);
            assert_eq!(seen.ok(), Some(TxSeen::Unconfirmed), "{held}");
            let asked = asked.lock().unwrap();
            assert!(asked.iter().any(|path| path.starts_with(held)), "{asked:?}");
        }
    }

    #[test]
    fn a_host_that_answers_429_is_left_alone_by_the_next_question() {
        let (base, asked) = serve(Box::new(|_| Some((429, "Too Many Requests".into()))));
        while_in_use(&[base], || {
            assert!(ask().is_err());
            assert!(ask().unwrap_err().to_string().contains("429"));
        });
        assert_eq!(
            asked.lock().unwrap().len(),
            1,
            "one request, then its limit"
        );
    }

    #[test]
    fn a_txid_that_is_none_is_refused_before_any_request() {
        let (base, asked) = serve(node(None));
        while_in_use(&[base], || {
            for bad in [
                "",
                "ab",
                &TXID[1..],
                &format!("{TXID}00"),
                &TXID.replace('4', "g"),
                "../blocks",
            ] {
                let refused = chain_find_tx(bad.into(), KeyNetwork::Main).unwrap_err();
                assert!(refused.to_string().contains("64 hex"), "{bad}: {refused}");
            }
        });
        assert!(asked.lock().unwrap().is_empty());
    }
}
