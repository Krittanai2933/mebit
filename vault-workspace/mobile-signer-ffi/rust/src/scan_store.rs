//! Where each wallet's scan lives between calls. It lives in memory, and once the app names a folder, in one file
//! per wallet there too, so a restart asks only what can have changed. A file holds, per chain, the index whose
//! payment proved its frontier and the flags of each index asked, and when the last full pass started and whether it
//! ended. It holds no key, address, amount or txid, so nothing in it points at a payment, and the chain and the words
//! give each of them back. A file that cannot be read, names another wallet, comes from another build or holds what
//! no scan writes is ignored, which costs requests and never coins. A file that parses is still outside data, so its
//! indices back nothing until a source proves them used again, except the receive address picked while no source
//! answers (`ChainScan::issued_unread`, docs/04-open-items.md item 116). The rules of a scan are in `crate::scan`.
//!
//! One more file, `SPENT_FILE`, names the coins that recent payments spent, for every wallet of the folder.

use std::collections::{HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex, MutexGuard, PoisonError};
use std::time::{Duration, SystemTime, UNIX_EPOCH};
use std::{fs, io};

use bitcoin::OutPoint;
use serde_json::{Value, json};

use crate::hot_wallet::Chain;
use crate::scan::{ChainScan, GAP, Proof, ScanStatus, Seen};

/// SHA-256 of the account's two chain xpubs, which is public and differs for other words, passphrase or network.
pub(crate) type WalletId = [u8; 32];

/// One wallet's scan as its file keeps it.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub(crate) struct WalletScan {
    /// The receive chain, then the change chain.
    pub(crate) chains: [ChainScan; 2],
    /// The last full pass, which asks every index again from 0. None before the first sync, whose discovery is
    /// the first full pass, and after a host lied, so the next sync starts one.
    pub(crate) full: Option<FullPass>,
    /// The receive index the wallet handed out last. A sync clears `seen` for a full pass before any host answers, and
    /// `seen` alone knows a payment no block holds yet, so this keeps the address past it until a whole read. None before
    /// the first sync, and in the file of a build that did not keep it.
    pub(crate) handed_out: Option<u32>,
}

impl WalletScan {
    /// The receive index the wallet shows with no whole read behind it, by `ChainScan::issued_unread`.
    pub(crate) fn receive_unread(&self) -> u32 {
        self.chains[Chain::External as usize].issued_unread(self.handed_out)
    }
}

/// When the last full pass started, in Unix seconds, and whether it ended.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum FullPass {
    /// It has not ended, so the next sync goes on with it.
    Running(u64),
    /// The next one is due a period after this one started, so a pass a throttle stretched out does not push it back.
    Ended(u64),
}

/// One wallet in memory. Its lock is held through a whole sync, so a second call for the wallet waits for the
/// first and then shares its answer. Nothing here but `scan` goes to a file.
#[derive(Default)]
pub(crate) struct Entry {
    pub(crate) scan: WalletScan,
    /// Each index's balance in sats as the round of syncs in progress found it, beside `seen` of the same chain.
    pub(crate) balances: [Vec<u64>; 2],
    /// How far the routine part of each chain got in the round in progress, which runs from a sync that starts
    /// one to the sync that ends Complete or Unverified: every index below it that the routine part asks was
    /// asked in the round. None when no round is in progress, so the next sync starts one.
    pub(crate) round: Option<Round>,
    /// What the last whole read of the wallet found, as `hot_wallet::holdings` gives it. Empty before the first one.
    pub(crate) holdings: Vec<(usize, usize, u64)>,
    /// What the last sync found, while a call may still share it.
    pub(crate) last: Option<Last>,
}

/// A round of syncs in progress.
#[derive(Clone, Copy)]
pub(crate) struct Round {
    /// The store's `payments` when the round began. A payment since then drops the round, so no answer from before it is
    /// summed with one from after it. A lost host does not, or a wallet too large for one hour's requests would start
    /// over at each lost connection and never complete.
    pub(crate) payments: u64,
    /// How far the routine part of each chain got.
    pub(crate) asked: [usize; 2],
}

/// The answer of a wallet's last sync, which no file holds.
#[derive(Clone)]
pub(crate) struct Last {
    pub(crate) ended: SystemTime,
    /// The store's epoch when the sync started. A payment or a lost host since then makes it stale.
    pub(crate) epoch: u64,
    pub(crate) status: ScanStatus,
}

/// How long a coin that this app's payment spent is offered to no other payment, whatever the source lists. A server
/// that has not caught up still lists it, and a second payment of it at a higher fee would replace the first, whose
/// recipient would never be paid. After that a listed coin is free again, because the network dropped the payment.
const SPENT_FOR: Duration = Duration::from_secs(60 * 60);

/// The spent coins in the folder `use_dir` names, so a restart inside a server's lag still knows them.
const SPENT_FILE: &str = "spent.json";

/// Every wallet's scan, each with the folder its file goes to.
#[derive(Default)]
pub(crate) struct ScanStore {
    wallets: Mutex<Wallets>,
    /// How many payments went out and hosts were lost. A picture taken under an older count may miss them.
    epoch: AtomicU64,
    /// How many payments went out from this app.
    payments: AtomicU64,
    /// The coins that payments of this phone's wallets spent, each with when a source last took or listed the payment.
    spent: Mutex<HashMap<OutPoint, SystemTime>>,
}

#[derive(Default)]
struct Wallets {
    /// The folder a wallet opened now reads its file from and keeps.
    dir: Option<PathBuf>,
    open: HashMap<WalletId, Open>,
}

struct Open {
    entry: Arc<Mutex<Entry>>,
    /// `ScanStore::change_proof`, outside `entry`, whose lock a sync holds across the network.
    change_proof: Option<u32>,
    /// `ScanStore::asked`, outside `entry` for the same reason.
    asked: [u32; 2],
    /// `ScanStore::receive`, outside `entry` for the same reason.
    receive: u32,
    /// The folder named when the wallet opened, else the first one named when it saved. Its saves go there whatever
    /// folder `use_dir` names later.
    dir: Option<PathBuf>,
}

impl Wallets {
    fn wallet(&mut self, id: &WalletId) -> &Open {
        let dir = &self.dir;
        self.open.entry(*id).or_insert_with(|| {
            let scan = dir
                .as_ref()
                .and_then(|dir| fs::read_to_string(dir.join(file_name(id))).ok())
                .and_then(|text| decode(id, &text))
                .unwrap_or_default();
            Open {
                change_proof: change_proof(&scan),
                asked: asked(&scan),
                receive: scan.receive_unread(),
                entry: Arc::new(Mutex::new(Entry {
                    scan,
                    ..Entry::default()
                })),
                dir: dir.clone(),
            }
        })
    }
}

impl ScanStore {
    fn wallets(&self) -> MutexGuard<'_, Wallets> {
        self.wallets.lock().unwrap_or_else(PoisonError::into_inner)
    }

    /// Each wallet opened from now on reads its file from `dir` and keeps it there. A wallet already open keeps the folder
    /// named when it opened, so a sync still running when the app names another network's folder saves into the
    /// wallet's own folder. One opened while no folder was named takes `dir` at its next sync.
    pub(crate) fn use_dir(&self, dir: PathBuf) {
        let kept = fs::read_to_string(dir.join(SPENT_FILE))
            .ok()
            .and_then(|text| decode_spent(&text))
            .unwrap_or_default();
        self.wallets().dir = Some(dir);
        let mut spent = self.spent.lock().unwrap_or_else(PoisonError::into_inner);
        for (coin, at) in kept {
            let known = spent.entry(coin).or_insert(at);
            *known = at.max(*known);
        }
    }

    /// The wallet `id`, from memory, else from its file, else as a wallet never scanned.
    pub(crate) fn wallet(&self, id: &WalletId) -> Arc<Mutex<Entry>> {
        self.wallets().wallet(id).entry.clone()
    }

    /// The change index the scan of `id` holds as proven used, a file's index included, as its file was read or a sync
    /// last saved it. It never waits for a sync in progress.
    pub(crate) fn change_proof(&self, id: &WalletId) -> Option<u32> {
        self.wallets().wallet(id).change_proof
    }

    /// How many indices of each chain the scan of `id` has asked, a file's included, as its file was read or a sync last
    /// saved it. It never waits for a sync in progress. No index a file claims makes it larger than the flags it holds.
    pub(crate) fn asked(&self, id: &WalletId) -> [u32; 2] {
        self.wallets().wallet(id).asked
    }

    /// The receive index the scan of `id` shows with no whole read behind it (`WalletScan::receive_unread`), as its file was
    /// read or a sync last saved it. It never waits for a sync in progress, so an address shows while a host does not answer.
    pub(crate) fn receive(&self, id: &WalletId) -> u32 {
        self.wallets().wallet(id).receive
    }

    pub(crate) fn epoch(&self) -> u64 {
        self.epoch.load(Ordering::SeqCst)
    }

    /// A source took or listed a payment of `coins` at `now`, so `spent` names them for `SPENT_FOR`.
    pub(crate) fn record_spent(&self, coins: impl IntoIterator<Item = OutPoint>, now: SystemTime) {
        self.update_spent(now, |spent| {
            spent.extend(coins.into_iter().map(|c| (c, now)))
        });
    }

    /// The coins of payments that a source took or listed less than `SPENT_FOR` before `now`.
    pub(crate) fn spent(&self, now: SystemTime) -> HashSet<OutPoint> {
        self.update_spent(now, |_| ()).into_keys().collect()
    }

    /// The spent coins as of `now` after `change`, written to the folder when that differs from what was held. A time
    /// after `now` was taken before the clock moved back, so it counts from `now`: that keeps the coin, but for no longer
    /// than `SPENT_FOR`. A clock set an hour or more back and then right again frees a coin early. A failed write leaves
    /// the coins in memory.
    fn update_spent(
        &self,
        now: SystemTime,
        change: impl FnOnce(&mut HashMap<OutPoint, SystemTime>),
    ) -> HashMap<OutPoint, SystemTime> {
        let dir = self.wallets().dir.clone();
        let mut spent = self.spent.lock().unwrap_or_else(PoisonError::into_inner);
        let before = spent.clone();
        for at in spent.values_mut() {
            *at = now.min(*at);
        }
        spent.retain(|_, at| now.duration_since(*at).is_ok_and(|ago| ago < SPENT_FOR));
        change(&mut spent);
        if let Some(dir) = dir
            && *spent != before
        {
            let _ = write_file(&dir, SPENT_FILE, &encode_spent(&spent));
        }
        spent.clone()
    }

    pub(crate) fn payments(&self) -> u64 {
        self.payments.load(Ordering::SeqCst)
    }

    /// A payment went out, or may have: `mark_stale`, and no wallet goes on with a round that began before it.
    pub(crate) fn mark_paid(&self) {
        self.payments.fetch_add(1, Ordering::SeqCst);
        self.mark_stale();
    }

    /// The host in use was lost or a payment went out, so no picture taken before now answers another call.
    /// Each wallet keeps its scan, and its next call is a routine sync.
    pub(crate) fn mark_stale(&self) {
        self.epoch.fetch_add(1, Ordering::SeqCst);
    }

    /// Writes `scan` to the file of `id` in the wallet's folder, as `use_dir` says, and keeps what `change_proof`,
    /// `asked` and `receive` answer, all only while `entry` is still the wallet open, so a sync that ends after `forget` leaves
    /// nothing behind. A failed write leaves the last file, which is only older.
    pub(crate) fn save(&self, id: &WalletId, entry: &Arc<Mutex<Entry>>, scan: &WalletScan) {
        let mut wallets = self.wallets();
        let named = wallets.dir.clone();
        let Some(open) = wallets.open.get_mut(id) else {
            return;
        };
        if !Arc::ptr_eq(&open.entry, entry) {
            return;
        }
        open.change_proof = change_proof(scan);
        open.asked = asked(scan);
        open.receive = scan.receive_unread();
        if open.dir.is_none() {
            open.dir = named;
        }
        let Some(dir) = &open.dir else {
            return;
        };
        let _ = write_file(dir, &file_name(id), &encode(id, scan));
    }

    /// Every wallet's scan gone from memory, and every file gone from the folder named now, but from no other. The spent
    /// coins stay in memory, because a wallet set up again at once could still spend one twice.
    pub(crate) fn forget(&self) {
        let mut wallets = self.wallets();
        wallets.open.clear();
        let Some(Ok(files)) = wallets.dir.as_ref().map(fs::read_dir) else {
            return;
        };
        for file in files.flatten() {
            let name = file.file_name();
            let name = name.to_string_lossy();
            if name.ends_with(".json") || name.ends_with(".json.tmp") {
                let _ = fs::remove_file(file.path());
            }
        }
    }
}

/// `text` in the file `name` of `dir`, by a temp file renamed into place, so a crash mid-write leaves the old file or
/// the new one, never half.
fn write_file(dir: &Path, name: &str, text: &str) -> io::Result<()> {
    let path = dir.join(name);
    let temp = path.with_extension("json.tmp");
    fs::create_dir_all(dir)?;
    fs::write(&temp, text)?;
    fs::rename(&temp, &path)
}

/// Each coin as `txid:vout` with the Unix second of its time.
fn encode_spent(spent: &HashMap<OutPoint, SystemTime>) -> String {
    let coins: HashMap<String, u64> = spent
        .iter()
        .map(|(coin, at)| {
            let at = at.duration_since(UNIX_EPOCH).unwrap_or_default();
            (coin.to_string(), at.as_secs())
        })
        .collect();
    json!({"version": SPENT_VERSION, "spent": coins}).to_string()
}

/// The coins in `text`, or None when it is not this version's file.
fn decode_spent(text: &str) -> Option<HashMap<OutPoint, SystemTime>> {
    let file: Value = serde_json::from_str(text).ok()?;
    if file["version"].as_u64() != Some(SPENT_VERSION) {
        return None;
    }
    file["spent"]
        .as_object()?
        .iter()
        .map(|(coin, at)| {
            let at = UNIX_EPOCH.checked_add(Duration::from_secs(at.as_u64()?))?;
            Some((coin.parse().ok()?, at))
        })
        .collect()
}

fn change_proof(scan: &WalletScan) -> Option<u32> {
    scan.chains[1].proof.map(|proof| proof.index())
}

fn asked(scan: &WalletScan) -> [u32; 2] {
    scan.chains.each_ref().map(|chain| chain.seen.len() as u32)
}

fn file_name(id: &WalletId) -> String {
    format!("{}.json", hex(id))
}

fn hex(id: &WalletId) -> String {
    id.iter().map(|byte| format!("{byte:02x}")).collect()
}

/// The file's format. A file of any other version is a fresh start.
const VERSION: u64 = 2;

/// The format of `SPENT_FILE`. A file of any other version names no coin.
const SPENT_VERSION: u64 = 1;

/// Each index's flags as one number.
const USED: u64 = 1;
const CONFIRMED: u64 = 2;
const PENDING: u64 = 4;
const FUNDED: u64 = 8;

fn encode(id: &WalletId, scan: &WalletScan) -> String {
    let chain = |chain: &ChainScan| {
        let seen: Vec<Value> = chain
            .seen
            .iter()
            .map(|seen| {
                let flags = [
                    (seen.used, USED),
                    (seen.confirmed, CONFIRMED),
                    (seen.pending, PENDING),
                    (seen.funded, FUNDED),
                ];
                let flags: u64 = flags.iter().filter(|(on, _)| *on).map(|(_, bit)| bit).sum();
                json!(flags)
            })
            .collect();
        json!({"proof": chain.proof.map(|proof| proof.index()), "seen": seen})
    };
    let full = scan.full.map(|full| match full {
        FullPass::Running(started) => json!({"started": started, "ended": false}),
        FullPass::Ended(started) => json!({"started": started, "ended": true}),
    });
    json!({
        "version": VERSION,
        "wallet": hex(id),
        "full": full,
        "handedOut": scan.handed_out,
        "chains": [chain(&scan.chains[0]), chain(&scan.chains[1])],
    })
    .to_string()
}

/// The scan in `text` when it is this version's file of wallet `id`, else None.
fn decode(id: &WalletId, text: &str) -> Option<WalletScan> {
    let file: Value = serde_json::from_str(text).ok()?;
    if file["version"].as_u64() != Some(VERSION) || file["wallet"].as_str() != Some(&hex(id)) {
        return None;
    }
    let full = match &file["full"] {
        Value::Null => None,
        full => {
            let started = full["started"].as_u64()?;
            Some(match full["ended"].as_bool()? {
                true => FullPass::Ended(started),
                false => FullPass::Running(started),
            })
        }
    };
    let chain = |chain: &Value| -> Option<ChainScan> {
        let proof = match &chain["proof"] {
            Value::Null => None,
            index => Some(u32::try_from(index.as_u64()?).ok()?),
        };
        let seen = chain["seen"]
            .as_array()?
            .iter()
            .map(|seen| {
                let flags = seen.as_u64().filter(|flags| *flags < 2 * FUNDED)?;
                Some(Seen {
                    used: flags & USED != 0,
                    confirmed: flags & CONFIRMED != 0,
                    pending: flags & PENDING != 0,
                    funded: flags & FUNDED != 0,
                })
            })
            .collect::<Option<Vec<_>>>()?;
        // A scan writes a window that BIP-32 normal indices reach, and no index past it.
        let frontier = proof.map_or(Some(0), |index| index.checked_add(1))?;
        let end = frontier.checked_add(GAP).filter(|end| *end <= 1 << 31)?;
        (seen.len() <= end as usize).then_some(ChainScan {
            proof: proof.map(Proof::Stored),
            seen,
        })
    };
    let [receive, change] = file["chains"].as_array()?.as_slice() else {
        return None;
    };
    Some(WalletScan {
        chains: [chain(receive)?, chain(change)?],
        full,
        handed_out: file["handedOut"]
            .as_u64()
            .filter(|index| *index < 1 << 31)
            .map(|index| index as u32),
    })
}

#[cfg(test)]
pub(crate) mod tests {
    use std::sync::atomic::AtomicUsize;

    use super::*;
    use crate::proof::ProvenUse;

    /// A folder of its own under the system's temp folder, removed when dropped.
    pub(crate) struct Folder(pub(crate) PathBuf);

    impl Folder {
        pub(crate) fn new(name: &str) -> Self {
            static COUNT: AtomicUsize = AtomicUsize::new(0);
            let n = COUNT.fetch_add(1, Ordering::SeqCst);
            let dir =
                std::env::temp_dir().join(format!("mebit-scan-{name}-{}-{n}", std::process::id()));
            let _ = fs::remove_dir_all(&dir);
            Folder(dir)
        }

        pub(crate) fn files(&self) -> Vec<String> {
            let mut names: Vec<String> = fs::read_dir(&self.0)
                .map(|files| {
                    files
                        .flatten()
                        .map(|f| f.file_name().to_string_lossy().into_owned())
                        .collect()
                })
                .unwrap_or_default();
            names.sort();
            names
        }
    }

    impl Drop for Folder {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(&self.0);
        }
    }

    const ID: WalletId = [7; 32];

    fn scan() -> WalletScan {
        let seen = |used, confirmed, pending, funded| Seen {
            used,
            confirmed,
            pending,
            funded,
        };
        WalletScan {
            chains: [
                ChainScan {
                    proof: Some(Proof::Stored(2)),
                    seen: vec![
                        seen(true, true, false, false),
                        seen(false, false, false, false),
                        seen(true, true, true, true),
                        seen(true, false, true, true),
                    ],
                },
                ChainScan::default(),
            ],
            full: Some(FullPass::Ended(1_762_300_000)),
            handed_out: Some(4),
        }
    }

    #[test]
    fn a_scan_reads_back_from_its_file_as_it_was_written() {
        assert_eq!(decode(&ID, &encode(&ID, &scan())), Some(scan()));
        let far_future = WalletScan {
            full: Some(FullPass::Ended(u64::MAX)),
            ..scan()
        };
        assert_eq!(
            decode(&ID, &encode(&ID, &far_future)),
            Some(far_future),
            "any time reads back, and a sync takes one it cannot place as a full pass due"
        );
        for full in [Some(FullPass::Running(1_762_300_000)), None] {
            let scan = WalletScan { full, ..scan() };
            assert_eq!(decode(&ID, &encode(&ID, &scan)), Some(scan));
        }
    }

    // R1 of the 5 Nov interrogate. A payment a source showed is written as its index alone and reads back as that
    // index, so after a restart it backs nothing until a source proves the index used again.
    #[test]
    fn a_payment_a_source_showed_reads_back_as_its_index_alone() {
        let mut scan = scan();
        scan.chains[1].proof = Some(Proof::Shown(ProvenUse::modelled(7)));
        let read = decode(&ID, &encode(&ID, &scan)).unwrap();
        assert_eq!(read.chains[1].proof, Some(Proof::Stored(7)));
        assert_eq!(read.chains[1].frontier(), 0);
    }

    #[test]
    fn a_file_that_cannot_be_read_names_another_wallet_or_comes_from_a_newer_build_is_ignored() {
        let good = encode(&ID, &scan());
        let edit = |from: &str, to: &str| {
            assert!(good.contains(from), "{from}");
            good.replacen(from, to, 1)
        };
        for (case, text) in [
            ("empty", String::new()),
            ("cut short", good[..good.len() / 2].to_string()),
            ("not an object", "[1,2]".into()),
            ("a newer version", edit("\"version\":2", "\"version\":3")),
            ("another wallet", encode(&[8; 32], &scan())),
            (
                "a proven index past u32",
                edit("\"proof\":2", "\"proof\":4294967296"),
            ),
            // No BIP-32 normal index reaches it, and a scan would walk toward it address by address.
            (
                "a proven index past the normal indices",
                edit("\"proof\":2", "\"proof\":2147483628"),
            ),
            (
                "a proof that is no index",
                edit("\"proof\":2", "\"proof\":-1"),
            ),
            (
                "a proof that names its payment",
                edit("\"proof\":2", "\"proof\":{\"index\":2,\"txid\":\"c5c5\"}"),
            ),
            (
                "more indices than the window past the frontier holds",
                edit(
                    ",{\"proof\":null,\"seen\":[]}",
                    &format!(",{{\"proof\":null,\"seen\":[{}]}}", ["0"; 21].join(",")),
                ),
            ),
            ("an unknown flag", edit("[3,0,15,", "[3,0,16,")),
            (
                "flags that are not a number",
                edit("[3,0,15,", "[3,\"0\",15,"),
            ),
            (
                "flags with a token beside them",
                edit("[3,0,15,", "[[3,1],0,15,"),
            ),
            ("one chain", edit(",{\"proof\":null,\"seen\":[]}", "")),
        ] {
            assert_eq!(decode(&ID, &text), None, "{case}: {text}");
        }
    }

    #[test]
    fn a_saved_scan_is_one_file_named_by_the_wallet_that_a_new_store_reads_back() {
        let folder = Folder::new("save");
        let store = ScanStore::default();
        store.use_dir(folder.0.clone());
        let entry = store.wallet(&ID);
        store.save(&ID, &entry, &scan());
        assert_eq!(folder.files(), [format!("{}.json", hex(&ID))]);
        let restarted = ScanStore::default();
        restarted.use_dir(folder.0.clone());
        assert_eq!(restarted.wallet(&ID).lock().unwrap().scan, scan());
        let without_folder = ScanStore::default();
        assert_eq!(
            without_folder.wallet(&ID).lock().unwrap().scan,
            WalletScan::default()
        );
    }

    // The mentor's note on PR #91, seen on an Android emulator on 26 Nov 2026: a testnet wallet's sync still ran when
    // the app switched to mainnet, and its save put the testnet scan in mainnet's folder.
    #[test]
    fn a_wallet_opened_under_one_folder_saves_there_after_another_is_named() {
        let (opened_under, named_later) = (Folder::new("opened-under"), Folder::new("named-later"));
        let store = ScanStore::default();
        store.use_dir(opened_under.0.clone());
        let entry = store.wallet(&ID);
        store.use_dir(named_later.0.clone());
        store.save(&ID, &entry, &scan());
        assert_eq!(
            (opened_under.files(), named_later.files()),
            (vec![file_name(&ID)], vec![])
        );
    }

    // `use_dir` still moves every wallet opened after it, so the network switched to keeps its own wallets in its folder.
    #[test]
    fn a_wallet_opened_after_another_folder_is_named_saves_into_that_one() {
        let (named_first, named_later) = (Folder::new("after-first"), Folder::new("after-later"));
        let store = ScanStore::default();
        store.use_dir(named_first.0.clone());
        store.use_dir(named_later.0.clone());
        let entry = store.wallet(&ID);
        store.save(&ID, &entry, &scan());
        assert_eq!(
            (named_first.files(), named_later.files()),
            (vec![], vec![file_name(&ID)])
        );
    }

    // As before folders were kept per wallet, a wallet opened before the app names any folder is written to the first
    // one named. From then on it keeps that folder.
    #[test]
    fn a_wallet_opened_before_any_folder_is_named_keeps_the_first_one_a_save_finds() {
        let (named_first, named_later) = (Folder::new("before-first"), Folder::new("before-later"));
        let store = ScanStore::default();
        let entry = store.wallet(&ID);
        store.save(&ID, &entry, &scan());
        store.use_dir(named_first.0.clone());
        store.save(&ID, &entry, &scan());
        store.use_dir(named_later.0.clone());
        store.save(&ID, &entry, &scan());
        assert_eq!(
            (named_first.files(), named_later.files()),
            (vec![file_name(&ID)], vec![])
        );
    }

    // Forget erases the folder named now and no other, so with a folder per network an erase leaves the other network's
    // scans. A wallet open from another folder leaves memory with the rest, so a sync of it that ends after the forget
    // writes nothing anywhere.
    #[test]
    fn forget_leaves_other_folders_and_a_sync_of_a_wallet_from_one_writes_nothing_after_it() {
        let (opened_under, named_now) = (
            Folder::new("forget-opened-under"),
            Folder::new("forget-named-now"),
        );
        let store = ScanStore::default();
        store.use_dir(opened_under.0.clone());
        let entry = store.wallet(&ID);
        store.save(&ID, &entry, &scan());
        store.use_dir(named_now.0.clone());
        let other = store.wallet(&[9; 32]);
        store.save(&[9; 32], &other, &scan());
        store.forget();
        store.save(&ID, &entry, &WalletScan::default());
        assert_eq!(
            (opened_under.files(), named_now.files()),
            (vec![file_name(&ID)], vec![])
        );
        let restarted = ScanStore::default();
        restarted.use_dir(opened_under.0.clone());
        assert_eq!(
            restarted.wallet(&ID).lock().unwrap().scan,
            scan(),
            "the save after the forget left the file as it was"
        );
    }

    #[test]
    fn forget_removes_every_scan_file_and_a_sync_that_ends_after_it_writes_nothing() {
        let folder = Folder::new("forget");
        let store = ScanStore::default();
        store.use_dir(folder.0.clone());
        let entry = store.wallet(&ID);
        store.save(&ID, &entry, &scan());
        let other = store.wallet(&[9; 32]);
        store.save(&[9; 32], &other, &scan());
        assert_eq!(folder.files().len(), 2);
        assert_eq!((store.asked(&ID), store.change_proof(&ID)), ([4, 0], None));
        store.forget();
        assert!(folder.files().is_empty(), "{:?}", folder.files());
        store.save(&ID, &entry, &scan());
        assert!(folder.files().is_empty(), "{:?}", folder.files());
        store.wallet(&ID);
        store.save(&ID, &entry, &scan());
        assert_eq!(store.asked(&ID), [0, 0], "nor to the wallet opened again");
        assert_eq!(
            store.wallet(&ID).lock().unwrap().scan,
            WalletScan::default()
        );
    }
}
