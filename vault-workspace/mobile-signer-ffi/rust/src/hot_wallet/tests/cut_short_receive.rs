//! A sync that a host cuts short still answers the snapshot, and the Receive screen shows the address in it. These run
//! `hot_wallet_snapshot`'s body on such a host.

use super::*;

const LIMITED: &str = "esplora get: HTTP status 429, gave up after 3 attempts";
const TIMED_OUT: &str = "esplora get: timed out, gave up after 2 attempts";

/// A snapshot from a host whose reads of an address all fail with `why`.
fn cut_short(fake: &Fake, store: &ScanStore, why: &'static str) -> HotWalletSnapshot {
    let failing = |url: &str| match url.contains("/address/") {
        true => Err(MobileSignerError::InvalidPsbtJson(why.into())),
        false => fake.get(url),
    };
    let snapshot = snapshot_from(
        &EsploraSource(&Reads(&failing)),
        &abandon_about(),
        "",
        KeyNetwork::Test,
        AddressType::NativeSegwit,
        &|| fake.now(),
        store,
    );
    kept(store, &abandon_account());
    snapshot.unwrap()
}

/// The receive index `store` gives for `wallet` without waiting for a sync, once it is also what the wallet's scan gives.
/// Only for a wallet no sync runs on, because the scan is behind the lock a sync holds.
fn kept(store: &ScanStore, wallet: &dyn AddressSource) -> u32 {
    let id = wallet.id();
    let given = store.receive(&id);
    let entry = store.wallet(&id);
    let scan = &entry.try_lock().expect("no sync runs").scan;
    assert_eq!(given, scan.receive_unread(), "the index beside the scan");
    given
}

/// A wallet whose first `used` receive addresses were paid and emptied, scanned whole into `folder`.
fn scanned(used: u32, folder: &Folder) -> Fake {
    let mut fake = Fake::new();
    for i in 0..used {
        fake.touch(&addr(Chain::External, i));
    }
    let store = ScanStore::default();
    store.use_dir(folder.0.clone());
    let whole = fake.snapshot_in(&store).unwrap();
    assert_eq!(whole.scan, HotScan::Complete);
    assert_eq!(receive_index(&whole.receive_address), used);
    fake
}

#[test]
fn a_first_sync_after_a_restart_that_is_cut_short_hands_out_no_used_address() {
    let mut wrong = Vec::new();
    for (used, idle) in [(3, 0), (3, 7), (31, 0), (31, 7)] {
        for why in [LIMITED, TIMED_OUT] {
            let folder = Folder::new("cut-short-restart");
            let fake = scanned(used, &folder);
            fake.tick(Duration::from_secs(idle * 60 * 60));
            let restarted = ScanStore::default();
            restarted.use_dir(folder.0.clone());
            let shown = cut_short(&fake, &restarted, why);
            assert_eq!(shown.scan, HotScan::Continuing);
            let (shown, offline) = (
                receive_index(&shown.receive_address),
                receive_index(&last_receive(&abandon_account(), &restarted).unwrap()),
            );
            assert_eq!(
                offline, used,
                "what the app shows when the call fails instead"
            );
            if shown < used {
                wrong.push(format!(
                    "{used} used, {idle} h later, {why:?}: receive {shown}"
                ));
            }
        }
    }
    assert!(
        wrong.is_empty(),
        "used addresses handed out:\n{}",
        wrong.join("\n")
    );
}

#[test]
fn a_full_pass_cut_short_keeps_the_address_the_last_sync_handed_out() {
    let mut fake = Fake::new();
    fake.fund(&addr(Chain::External, 0), 1_000, '1');
    fake.fund_unconfirmed(&addr(Chain::External, 1), 2_000, '2');
    let before = receive_index(&fake.snapshot("").unwrap().receive_address);
    fake.tick(PUBLIC_FULL_PASS);
    let shown = cut_short(&fake, &fake.store, LIMITED);
    assert_eq!(shown.scan, HotScan::Continuing);
    let offline = last_receive(&abandon_account(), &fake.store).unwrap();
    assert_eq!(
        (
            before,
            receive_index(&shown.receive_address),
            receive_index(&offline)
        ),
        (2, 2, 2),
        "handed out before, by the pass cut short, and offline after it"
    );
}

#[test]
fn money_sent_to_the_address_a_cut_short_sync_showed_is_in_the_balance_of_the_next_syncs() {
    let folder = Folder::new("cut-short-paid");
    let mut fake = scanned(3, &folder);
    fake.tick(PUBLIC_FULL_PASS);
    let restarted = ScanStore::default();
    restarted.use_dir(folder.0.clone());
    let shown = cut_short(&fake, &restarted, LIMITED).receive_address;
    fake.tick(Duration::from_secs(60));
    assert_eq!(
        fake.snapshot_in(&restarted).unwrap().scan,
        HotScan::Complete
    );
    fake.fund(&shown, 50_000, '7');
    let mut seen = Vec::new();
    for _ in 0..5 {
        fake.tick(Duration::from_secs(60 * 60));
        let next = fake.snapshot_in(&restarted).unwrap();
        seen.push((next.scan, next.balance_sats));
    }
    assert_eq!(seen, [(HotScan::Complete, 50_000); 5], "one sync an hour");
}

/// What a host does with a read of a URL: Some is the text it fails with.
type Fails<'a> = &'a (dyn Fn(&str) -> Option<&'static str> + Sync);

/// The snapshot of the abandon-about wallet in `store`, from a host that is `fake` but for the reads `fails` names.
fn sync_with(
    fake: &Fake,
    store: &ScanStore,
    fails: Fails,
) -> Result<HotWalletSnapshot, MobileSignerError> {
    let host = |url: &str| match fails(url) {
        Some(why) => Err(MobileSignerError::InvalidPsbtJson(why.into())),
        None => fake.get(url),
    };
    let snapshot = snapshot_from(
        &EsploraSource(&Reads(&host)),
        &abandon_about(),
        "",
        KeyNetwork::Test,
        AddressType::NativeSegwit,
        &|| fake.now(),
        store,
    );
    kept(store, &abandon_account());
    snapshot
}

/// How far a sync got and the receive index in its snapshot.
fn shown(snapshot: &HotWalletSnapshot) -> (HotScan, u32) {
    (snapshot.scan, receive_index(&snapshot.receive_address))
}

/// The receive index the app shows with no request.
fn offline(store: &ScanStore) -> u32 {
    let account = abandon_account();
    let shown = receive_index(&last_receive(&account, store).unwrap());
    assert_eq!(shown, kept(store, &account));
    shown
}

/// The scans the app holds after a restart that reads `folder`.
fn restarted(folder: &Folder) -> ScanStore {
    let store = ScanStore::default();
    store.use_dir(folder.0.clone());
    store
}

/// Limits the summary of receive `index`, so a sync keeps the windows of ten below it.
fn limited_at(index: u32) -> impl Fn(&str) -> Option<&'static str> + Sync {
    let url = format!("/address/{}", addr(Chain::External, index));
    move |asked| asked.ends_with(&url).then_some(LIMITED)
}

/// Limits every read of a change address.
fn limited_change() -> impl Fn(&str) -> Option<&'static str> + Sync {
    let change: Vec<String> = (0..2 * GAP).map(|i| addr(Chain::Internal, i)).collect();
    move |asked| {
        change
            .iter()
            .any(|address| asked.contains(address))
            .then_some(LIMITED)
    }
}

/// Every place one sync can be cut: a host that limits every read from the `k`th on, for every `step`th `k` until the sync
/// ends whole. The chain does not change after the last whole read, so each cut shows the address that read handed out.
fn cut_at_every_read(
    (used, pending, step): (u32, u32, usize),
    idle: Duration,
    restart: bool,
) -> Vec<String> {
    let expected = addr(Chain::External, used + pending);
    let mut wrong = Vec::new();
    for k in (0..).step_by(step) {
        let folder = Folder::new("cut-every-read");
        let mut fake = Fake::new();
        for i in 0..used {
            fake.touch(&addr(Chain::External, i));
        }
        for i in used..used + pending {
            fake.fund_unconfirmed(&addr(Chain::External, i), 1_000, '1');
        }
        let first = restarted(&folder);
        let whole = fake.snapshot_in(&first).unwrap();
        assert_eq!(
            (whole.scan, &whole.receive_address),
            (HotScan::Complete, &expected)
        );
        fake.tick(idle);
        let store = match restart {
            true => restarted(&folder),
            false => first,
        };
        let from = fake.requests() + k;
        let cut = sync_with(&fake, &store, &|_| {
            (fake.requests() >= from).then_some(LIMITED)
        })
        .unwrap();
        let after = last_receive(&abandon_account(), &store).unwrap();
        if (&cut.receive_address, &after) != (&expected, &expected) {
            wrong.push(format!(
                "cut at read {k}: {:?}, then offline {}",
                shown(&cut),
                receive_index(&after)
            ));
        }
        if cut.scan == HotScan::Complete {
            assert!(k > 3, "no cut was tried");
            break;
        }
    }
    wrong
}

#[test]
fn a_sync_cut_at_any_read_shows_the_address_of_the_last_whole_read() {
    let mut wrong = Vec::new();
    for wallet in [(3, 0, 1), (21, 0, 6), (1, 1, 1)] {
        let (used, pending, _) = wallet;
        for idle in [Duration::from_secs(60), PUBLIC_FULL_PASS] {
            for restart in [false, true] {
                wrong.extend(
                    cut_at_every_read(wallet, idle, restart)
                        .into_iter()
                        .map(|cut| {
                            format!(
                                "{used} used, {pending} pending, {idle:?}, restart {restart}, {cut}"
                            )
                        }),
                );
            }
        }
    }
    assert!(wrong.is_empty(), "{}", wrong.join("\n"));
}

// Receive 5 and 24 were paid and a reorg undid the payment to 5, so a restore asks receive 0 to 19 and stops. Once a
// sync heard the whole of that gap it shows nothing past it, wherever it is cut after that and whatever was shown before.
#[test]
fn a_sync_cut_short_after_a_reorg_shows_nothing_past_the_gap_it_was_told_of() {
    let reach = last_asked_by_a_restore(&[24]);
    assert_eq!(reach, 19);
    for restart in [false, true] {
        for cut in [Some(20), Some(29), Some(30), Some(40), None] {
            let folder = Folder::new("cut-reorg");
            let mut fake = Fake::new();
            fake.fund(&addr(Chain::External, 5), 7_000, '5');
            fake.fund(&addr(Chain::External, 24), 9_000, '9');
            let first = restarted(&folder);
            assert_eq!(
                shown(&fake.snapshot_in(&first).unwrap()),
                (HotScan::Complete, 25)
            );
            undo_payment(&mut fake, 5);
            fake.tick(PUBLIC_FULL_PASS);
            let store = match restart {
                true => restarted(&folder),
                false => first,
            };
            let cut_short = match cut {
                Some(index) => sync_with(&fake, &store, &limited_at(index)),
                None => sync_with(&fake, &store, &limited_change()),
            }
            .unwrap();
            let case = format!("restart {restart}, cut at {cut:?}");
            assert_eq!(shown(&cut_short), (HotScan::Continuing, reach), "{case}");
            assert_eq!(offline(&store), reach, "{case}, offline");
            fake.tick(SHARE_TTL);
            let whole = fake.snapshot_in(&store).unwrap();
            assert_eq!(shown(&whole), (HotScan::Complete, reach), "{case}, whole");
            // A routine sync keeps what the whole read was told, so cutting it does not climb back to 25.
            fake.tick(SHARE_TTL);
            let routine = sync_with(&fake, &store, &limited_at(0)).unwrap();
            assert_eq!(shown(&routine), (HotScan::Continuing, reach), "{case}");
        }
    }
}

// A payment in the mempool to receive 1 was replaced and never confirms. A sync cut short cannot know that, so the wallet
// stays at receive 2. A whole read does, and what was shown before holds the wallet at 2 no longer.
#[test]
fn a_whole_read_moves_the_address_back_and_a_later_cut_short_sync_leaves_it_there() {
    let mut fake = Fake::new();
    fake.fund(&addr(Chain::External, 0), 1_000, '1');
    fake.fund_unconfirmed(&addr(Chain::External, 1), 2_000, '2');
    assert_eq!(shown(&fake.snapshot("").unwrap()), (HotScan::Complete, 2));
    let dropped = addr(Chain::External, 1);
    fake.stats.remove(&dropped);
    fake.utxos.remove(&dropped);
    fake.tick(PUBLIC_FULL_PASS);
    let cut = |fake: &Fake| shown(&sync_with(fake, &fake.store, &limited_at(0)).unwrap());
    assert_eq!(cut(&fake), (HotScan::Continuing, 2));
    fake.tick(SHARE_TTL);
    assert_eq!(shown(&fake.snapshot("").unwrap()), (HotScan::Complete, 1));
    assert_eq!(offline(&fake.store), 1);
    fake.tick(PUBLIC_FULL_PASS);
    assert_eq!(cut(&fake), (HotScan::Continuing, 1));
    assert_eq!(offline(&fake.store), 1);
}

// A host claims confirmed use of receive 2 to 9 and lists no payment there. Its claims go, and so does what the scan knew
// of the payment in the mempool to receive 1, but neither moves the address.
#[test]
fn a_host_caught_lying_moves_the_address_neither_way() {
    let mut fake = Fake::new();
    fake.fund(&addr(Chain::External, 0), 1_000, '1');
    fake.fund_unconfirmed(&addr(Chain::External, 1), 2_000, '2');
    assert_eq!(shown(&fake.snapshot("").unwrap()), (HotScan::Complete, 2));
    let claimed: Vec<String> = (2..10).map(|i| addr(Chain::External, i)).collect();
    let lying = |url: &str| {
        let of = |address: &String| url.ends_with(&format!("/address/{address}"));
        match claimed.iter().any(of) {
            true => Ok(used_stats(0)),
            false => fake.get(url),
        }
    };
    let limited = |_: &str| Err(MobileSignerError::InvalidPsbtJson(LIMITED.into()));
    let sync = |hosts: Vec<Host>| {
        let snapshot = snapshot_from(
            &EsploraSource(&Hosts {
                hosts,
                at: Mutex::new(0),
            }),
            &abandon_about(),
            "",
            KeyNetwork::Test,
            AddressType::NativeSegwit,
            &|| fake.now(),
            &fake.store,
        );
        shown(&snapshot.unwrap())
    };
    for (hosts, scan) in [
        (vec![&lying as Host], HotScan::Unverified),
        (vec![&lying, &limited], HotScan::Continuing),
        (vec![&limited], HotScan::Continuing),
        (vec![&lying], HotScan::Unverified),
    ] {
        fake.tick(PUBLIC_FULL_PASS);
        assert_eq!(sync(hosts), (scan, 2));
        assert_eq!(offline(&fake.store), 2, "offline after {scan:?}");
    }
    fake.tick(SHARE_TTL);
    let honest = |url: &str| fake.get(url);
    assert_eq!(sync(vec![&honest]), (HotScan::Complete, 2));
}

#[test]
fn a_sync_that_fails_after_one_cut_short_and_one_cut_short_after_that_keep_the_address() {
    for (used, pending, restart) in [(3, 0, true), (31, 0, true), (31, 0, false), (1, 1, false)] {
        let folder = Folder::new("cut-then-failed");
        let mut fake = Fake::new();
        for i in 0..used {
            fake.touch(&addr(Chain::External, i));
        }
        for i in used..used + pending {
            fake.fund_unconfirmed(&addr(Chain::External, i), 1_000, '1');
        }
        let first = restarted(&folder);
        fake.snapshot_in(&first).unwrap();
        fake.tick(PUBLIC_FULL_PASS);
        let store = match restart {
            true => restarted(&folder),
            false => first,
        };
        let expected = used + pending;
        let case = format!("{used} used, {pending} pending, restart {restart}");
        let cut = shown(&sync_with(&fake, &store, &limited_at(0)).unwrap());
        assert_eq!(cut, (HotScan::Continuing, expected), "{case}");
        for _ in 0..2 {
            fake.tick(SHARE_TTL);
            // A summary that times out fails the sync, where one refused by a request limit cuts it short.
            let first = format!("/address/{}", addr(Chain::External, 0));
            let failed = sync_with(&fake, &store, &|url| {
                url.ends_with(&first).then_some(TIMED_OUT)
            });
            assert!(failed.is_err(), "{case}: {failed:?}");
            assert_eq!(offline(&store), expected, "{case}, after the failure");
            fake.tick(SHARE_TTL);
            let cut = shown(&sync_with(&fake, &store, &limited_at(0)).unwrap());
            assert_eq!(cut, (HotScan::Continuing, expected), "{case}, cut again");
        }
        fake.tick(SHARE_TTL);
        assert_eq!(
            shown(&fake.snapshot_in(&store).unwrap()),
            (HotScan::Complete, expected),
            "{case}"
        );
    }
}

// The receive chain is read whole and the change chain is not, so a payment that landed since is known.
#[test]
fn a_sync_cut_short_on_the_change_chain_moves_on_past_a_new_payment() {
    for restart in [false, true] {
        for idle in [Duration::from_secs(60), PUBLIC_FULL_PASS] {
            for confirmed in [false, true] {
                let folder = Folder::new("cut-change");
                let mut fake = scanned(3, &folder);
                let store = restarted(&folder);
                if !restart {
                    fake.snapshot_in(&store).unwrap();
                }
                match confirmed {
                    true => fake.fund(&addr(Chain::External, 3), 5_000, '3'),
                    false => fake.fund_unconfirmed(&addr(Chain::External, 3), 5_000, '3'),
                }
                fake.tick(idle);
                let cut = sync_with(&fake, &store, &limited_change()).unwrap();
                let case = format!("restart {restart}, {idle:?}, confirmed {confirmed}");
                assert_eq!(shown(&cut), (HotScan::Continuing, 4), "{case}");
                assert_eq!(offline(&store), 4, "{case}, offline");
                // The next full pass forgets what that sync was told, and not what it showed.
                fake.tick(PUBLIC_FULL_PASS);
                let next = cut_short(&fake, &store, LIMITED);
                assert_eq!(shown(&next), (HotScan::Continuing, 4), "{case}, next");
            }
        }
    }
}

// The app reads a snapshot and then the history, and a call this soon after another shares its sync.
#[test]
fn a_call_that_shares_a_cut_short_sync_shows_the_same_address_and_asks_nothing() {
    let folder = Folder::new("cut-shared");
    let fake = scanned(31, &folder);
    fake.tick(PUBLIC_FULL_PASS);
    let store = restarted(&folder);
    let cut = cut_short(&fake, &store, LIMITED);
    assert_eq!(shown(&cut), (HotScan::Continuing, 31));
    let before = fake.requests();
    fake.tick(SHARE_TTL - Duration::from_secs(1));
    assert_eq!(fake.snapshot_in(&store).unwrap(), cut);
    assert_eq!(fake.requests(), before, "shared");
    fake.tick(Duration::from_secs(1));
    assert_eq!(
        shown(&fake.snapshot_in(&store).unwrap()),
        (HotScan::Complete, 31)
    );
    assert!(fake.requests() > before, "past the share window");
}

/// A wallet's addresses, counting how many are derived.
struct Counted(Account, Cell<usize>);

impl AddressSource for Counted {
    fn address(&self, chain: Chain, index: u32) -> Result<Address, MobileSignerError> {
        self.1.set(self.1.get() + 1);
        self.0.address(chain, index)
    }
    fn id(&self) -> WalletId {
        self.0.id()
    }
}

// A damaged file names the last index a scan file can hold. The gap its own flags show still caps the address. Without that
// gap, as when a full pass is due or the flags are damaged too, the cut-short sync shows the address after the index, as
// docs/04-open-items.md item 116 accepts, but derives that one key and no way there. The first whole read ends the claim.
#[test]
fn a_damaged_files_huge_index_derives_one_key_and_ends_at_the_next_whole_read() {
    let huge = (1u32 << 31) - 1 - GAP;
    for (all_used, idle, capped) in [
        (false, Duration::from_secs(60), Some(2 + GAP)),
        (false, PUBLIC_FULL_PASS, None),
        (true, Duration::from_secs(60), None),
    ] {
        let case = format!("all used {all_used}, {idle:?}");
        let expected = capped.unwrap_or(huge + 1);
        let folder = Folder::new("cut-damaged");
        let fake = scanned(3, &folder);
        let file = folder.0.join(&folder.files()[0]);
        let text = std::fs::read_to_string(&file).unwrap();
        let mut damaged = text.replacen("\"proof\":2", &format!("\"proof\":{huge}"), 1);
        assert_ne!(damaged, text);
        if all_used {
            let unused = damaged.clone();
            damaged = damaged.replacen(",0", ",15", 23);
            assert_ne!(damaged, unused);
        }
        std::fs::write(&file, damaged).unwrap();
        fake.tick(idle);

        let store = restarted(&folder);
        let wallet = Counted(abandon_account(), Cell::new(0));
        let keys = Cell::new(0);
        let limited = |_: &str| -> Result<String, _> {
            Err(MobileSignerError::InvalidPsbtJson(LIMITED.into()))
        };
        let synced = synced_by(
            &EsploraSource(&Reads(&limited)),
            &wallet,
            KeyNetwork::Test,
            &|| fake.now(),
            &store,
            |chain, index| {
                keys.set(keys.get() + 1);
                wallet.0.key(chain, index)
            },
        )
        .unwrap();
        assert_eq!(
            synced.next_unused(Chain::External).address.to_string(),
            addr(Chain::External, expected),
            "{case}"
        );
        assert!(
            keys.get() + wallet.1.get() <= 2 * GAP as usize + 5,
            "{case}: {} keys and {} addresses derived",
            keys.get(),
            wallet.1.get()
        );
        assert_eq!(
            last_receive(&abandon_account(), &store).unwrap(),
            addr(Chain::External, expected)
        );
        fake.tick(SHARE_TTL);
        assert_eq!(
            shown(&fake.snapshot_in(&store).unwrap()),
            (HotScan::Complete, 3),
            "{case}"
        );
        assert_eq!(offline(&store), 3, "{case}");
    }
}

// A Jade or Safe 7 one-key wallet reads its snapshot by descriptor, and a several-key wallet reads its balance and then
// asks for the receive address.
#[test]
fn described_wallets_keep_the_address_when_a_sync_is_cut_short() {
    use crate::script::tests::{WithMulti, at, fund_multi, one_key, two_of_three};
    for (descriptor, several) in [
        (one_key(AddressType::NativeSegwit), false),
        (one_key(AddressType::Taproot), false),
        (two_of_three(), true),
    ] {
        for (restart, pending) in [(true, false), (false, false), (false, true)] {
            let case = format!("{descriptor}, restart {restart}, pending {pending}");
            let folder = Folder::new("cut-described");
            let mut fake = Fake::new();
            for index in 0..2 {
                let to = at(&descriptor, Chain::External, index);
                match several {
                    true => {
                        fund_multi(&mut fake, &to, 1_000, ['1', '2'][index as usize]);
                    }
                    false => fake.touch(&to.to_string()),
                }
            }
            let next = 2 + u32::from(pending);
            if pending {
                let to = at(&descriptor, Chain::External, 2).to_string();
                fake.fund_unconfirmed(&to, 2_000, '3');
            }
            let expected = at(&descriptor, Chain::External, next).to_string();
            let wallet = Described::parse_on(&descriptor, KeyNetwork::Test).unwrap();
            let read = |store: &ScanStore, limited: bool| {
                let host = |url: &str| match limited && url.contains("/address/") {
                    true => Err(MobileSignerError::InvalidPsbtJson(LIMITED.into())),
                    false => WithMulti(&fake).get(url),
                };
                let (reads, clock) = (Reads(&host), || fake.now());
                let source = EsploraSource(&reads);
                match several {
                    true => {
                        let read = described_balance(
                            &source,
                            &descriptor,
                            KeyNetwork::Test,
                            &clock,
                            store,
                        )
                        .unwrap();
                        (read.scan, last_receive(&wallet, store).unwrap())
                    }
                    false => {
                        let read = described_snapshot(
                            &source,
                            &descriptor,
                            KeyNetwork::Test,
                            &clock,
                            store,
                        )
                        .unwrap();
                        assert_eq!(read.receive_address, last_receive(&wallet, store).unwrap());
                        (read.scan, read.receive_address)
                    }
                }
            };
            let first = restarted(&folder);
            assert_eq!(
                read(&first, false),
                (HotScan::Complete, expected.clone()),
                "{case}"
            );
            fake.tick(PUBLIC_FULL_PASS);
            let store = match restart {
                true => restarted(&folder),
                false => first,
            };
            assert_eq!(
                read(&store, true),
                (HotScan::Continuing, expected.clone()),
                "{case}, cut short"
            );
            fake.tick(SHARE_TTL);
            assert_eq!(
                read(&store, false),
                (HotScan::Complete, expected),
                "{case}, whole again"
            );
        }
    }
}

// Wherever the sync was cut, a payment to what it showed is counted, by the sync that ends the pass when that asks the address,
// and by the one after it when the pass had asked the address before the payment landed.
#[test]
fn money_sent_to_what_a_sync_cut_anywhere_showed_is_counted_within_two_syncs() {
    for restart in [false, true] {
        for cut in [0, 10, 30, 40, 50] {
            let folder = Folder::new("cut-paid-anywhere");
            let mut fake = scanned(31, &folder);
            let store = restarted(&folder);
            if !restart {
                fake.snapshot_in(&store).unwrap();
            }
            fake.tick(PUBLIC_FULL_PASS);
            let shown_to_payer = sync_with(&fake, &store, &limited_at(cut)).unwrap();
            let case = format!("restart {restart}, cut at {cut}");
            assert_eq!(shown_to_payer.scan, HotScan::Continuing, "{case}");
            fake.fund(&shown_to_payer.receive_address, 50_000, '7');
            for hour in 0..3 {
                fake.tick(Duration::from_secs(60 * 60));
                let next = fake.snapshot_in(&store).unwrap();
                assert_eq!(next.scan, HotScan::Complete, "{case}, hour {hour}");
                if hour > 0 || cut <= 31 {
                    assert_eq!(
                        (shown(&next), next.balance_sats),
                        ((HotScan::Complete, 32), 50_000),
                        "{case}, hour {hour}"
                    );
                }
            }
        }
    }
}

/// Receive 0 paid in a block and receive 1 in the mempool, scanned whole into `folder`, so the wallet shows receive 2.
fn scanned_with_a_pending_payment(folder: &Folder) -> Fake {
    let mut fake = Fake::new();
    fake.fund(&addr(Chain::External, 0), 1_000, '1');
    fake.fund_unconfirmed(&addr(Chain::External, 1), 2_000, '2');
    let whole = fake.snapshot_in(&restarted(folder)).unwrap();
    assert_eq!(shown(&whole), (HotScan::Complete, 2));
    fake
}

/// The receive index the scan file in `folder` holds as shown last.
fn index_in_file(folder: &Folder) -> Value {
    scan_file(folder).1["handedOut"].clone()
}

// Only the file's flags know a payment last seen in the mempool, and a full pass due at the first sync drops them before
// any host answers. That the payment confirmed since changes nothing, because only a sync that answers can tell.
#[test]
fn a_first_sync_after_a_restart_cut_short_keeps_the_address_past_a_mempool_payment() {
    for confirmed_since in [false, true] {
        let folder = Folder::new("pending-restart");
        let mut fake = scanned_with_a_pending_payment(&folder);
        if confirmed_since {
            fake.fund(&addr(Chain::External, 1), 2_000, '2');
        }
        fake.tick(PUBLIC_FULL_PASS);
        let store = restarted(&folder);
        let before = offline(&store);
        let cut = shown(&cut_short(&fake, &store, LIMITED));
        let again = restarted(&folder);
        fake.tick(Duration::from_secs(60));
        assert_eq!(
            (
                before,
                cut,
                offline(&store),
                offline(&again),
                shown(&cut_short(&fake, &again, LIMITED))
            ),
            (2, (HotScan::Continuing, 2), 2, 2, (HotScan::Continuing, 2)),
            "offline, cut short, offline after it, then the last two after another restart, confirmed {confirmed_since}"
        );
    }
}

#[test]
fn a_restart_after_a_full_pass_cut_short_keeps_the_address_past_a_mempool_payment() {
    let folder = Folder::new("pending-cut-restart");
    let fake = scanned_with_a_pending_payment(&folder);
    let running = restarted(&folder);
    fake.snapshot_in(&running).unwrap();
    fake.tick(PUBLIC_FULL_PASS);
    let cut = shown(&cut_short(&fake, &running, LIMITED));
    let store = restarted(&folder);
    fake.tick(Duration::from_secs(60));
    assert_eq!(
        (
            cut,
            offline(&store),
            shown(&cut_short(&fake, &store, LIMITED))
        ),
        ((HotScan::Continuing, 2), 2, (HotScan::Continuing, 2))
    );
}

// Two payments, to receive 1 and 2, were in the mempool at the last whole read. They confirmed and their coins were spent
// from another copy of the wallet while the app was closed.
#[test]
fn money_sent_to_the_address_shown_past_mempool_payments_is_counted() {
    let folder = Folder::new("pending-paid");
    let mut fake = Fake::new();
    fake.touch(&addr(Chain::External, 0));
    fake.fund_unconfirmed(&addr(Chain::External, 1), 2_000, '2');
    fake.fund_unconfirmed(&addr(Chain::External, 2), 3_000, '3');
    fake.snapshot_in(&restarted(&folder)).unwrap();
    for index in [1, 2] {
        fake.touch(&addr(Chain::External, index));
        fake.utxos.remove(&addr(Chain::External, index));
    }
    fake.tick(PUBLIC_FULL_PASS);
    let store = restarted(&folder);
    let cut = cut_short(&fake, &store, LIMITED);
    fake.tick(Duration::from_secs(60));
    assert_eq!(fake.snapshot_in(&store).unwrap().scan, HotScan::Complete);
    fake.fund(&cut.receive_address, 50_000, '7');
    let mut seen = Vec::new();
    for _ in 0..5 {
        fake.tick(Duration::from_secs(60 * 60));
        let next = fake.snapshot_in(&store).unwrap();
        seen.push((next.scan, next.balance_sats));
    }
    assert_eq!(
        (receive_index(&cut.receive_address), seen),
        (3, vec![(HotScan::Complete, 50_000); 5]),
        "the address shown, then one sync an hour"
    );
}

// The phone is offline, or a host answers the proof and then times out. The sync fails, and the app asks for the address
// with no request.
#[test]
fn a_first_sync_after_a_restart_that_fails_keeps_the_address() {
    let first = format!("/address/{}", addr(Chain::External, 0));
    let no_host = |_: &str| Some(TIMED_OUT);
    let no_summary = |url: &str| url.ends_with(&first).then_some(TIMED_OUT);
    let no_operator = Refusing(TIMED_OUT);
    let cases: [(&str, Option<Fails>); 3] = [
        ("every read times out", Some(&no_host)),
        ("the first summary times out", Some(&no_summary)),
        ("no host to choose", None),
    ];
    for (case, fails) in cases {
        let folder = Folder::new("pending-failed");
        let fake = scanned_with_a_pending_payment(&folder);
        fake.tick(PUBLIC_FULL_PASS);
        let store = restarted(&folder);
        let sync = || match fails {
            Some(fails) => sync_with(&fake, &store, fails),
            None => snapshot_from(
                &EsploraSource(&no_operator),
                &abandon_about(),
                "",
                KeyNetwork::Test,
                AddressType::NativeSegwit,
                &|| fake.now(),
                &store,
            ),
        };
        for _ in 0..2 {
            if let Ok(answered) = sync() {
                assert_eq!(shown(&answered), (HotScan::Continuing, 2), "{case}");
            }
            assert_eq!(offline(&store), 2, "{case}, offline");
            assert_eq!(offline(&restarted(&folder)), 2, "{case}, restarted");
            fake.tick(SHARE_TTL);
        }
        let again = restarted(&folder);
        assert_eq!(
            shown(&cut_short(&fake, &again, LIMITED)),
            (HotScan::Continuing, 2),
            "{case}, then cut short"
        );
        fake.tick(SHARE_TTL);
        assert_eq!(
            shown(&fake.snapshot_in(&again).unwrap()),
            (HotScan::Complete, 2),
            "{case}, then whole"
        );
    }
}

// An app update finds the file of a build that did not keep the index. Its flags still know the mempool payment, so the
// first sync takes the address from them before it clears them.
#[test]
fn a_file_without_the_index_shown_last_gives_the_address_by_its_flags() {
    let folder = Folder::new("no-handed-out");
    let fake = scanned_with_a_pending_payment(&folder);
    let (path, mut json) = scan_file(&folder);
    assert!(json.as_object_mut().unwrap().remove("handedOut").is_some());
    std::fs::write(&path, json.to_string()).unwrap();
    fake.tick(PUBLIC_FULL_PASS);
    let store = restarted(&folder);
    assert_eq!(offline(&store), 2);
    assert_eq!(
        shown(&cut_short(&fake, &store, LIMITED)),
        (HotScan::Continuing, 2)
    );
    assert_eq!(index_in_file(&folder), 2);
    assert_eq!(offline(&restarted(&folder)), 2);
}

// The file is outside data. An index no wallet has is dropped and the rest of the file still counts. The last one BIP-32
// has is capped by the gap the file's flags show. Without them, as after a full pass cut at its start, it is shown, costs one
// key, and the first whole read puts it right in the file too.
#[test]
fn a_damaged_index_shown_last_derives_one_key_and_ends_at_the_next_whole_read() {
    let last = (1u32 << 31) - 1;
    for (value, flags_kept, shows) in [
        (serde_json::json!("three"), true, 3),
        (serde_json::json!("7"), true, 3),
        (serde_json::json!(-1), true, 3),
        (serde_json::json!(7.5), true, 3),
        (serde_json::json!({"index": 7}), true, 3),
        (serde_json::json!(null), true, 3),
        (serde_json::json!(1u64 << 31), true, 3),
        (serde_json::json!((1u64 << 32) + 7), true, 3),
        (serde_json::json!(u64::MAX), true, 3),
        (serde_json::json!(0), true, 3),
        (serde_json::json!(last), true, 2 + GAP),
        (serde_json::json!(last), false, last),
    ] {
        let case = format!("{value}, flags kept {flags_kept}");
        let folder = Folder::new("damaged-handed-out");
        let fake = scanned(3, &folder);
        let (path, mut json) = scan_file(&folder);
        json["handedOut"] = value;
        if !flags_kept {
            json["chains"][0]["seen"] = serde_json::json!([]);
        }
        std::fs::write(&path, json.to_string()).unwrap();
        fake.tick(PUBLIC_FULL_PASS);
        let store = restarted(&folder);
        let wallet = Counted(abandon_account(), Cell::new(0));
        let keys = Cell::new(0);
        let limited = Refusing(LIMITED);
        let transport = Reads(&|url| limited.get(url));
        let synced = synced_by(
            &EsploraSource(&transport),
            &wallet,
            KeyNetwork::Test,
            &|| fake.now(),
            &store,
            |chain, index| {
                keys.set(keys.get() + 1);
                wallet.0.key(chain, index)
            },
        )
        .unwrap();
        assert_eq!(
            synced.next_unused(Chain::External).address.to_string(),
            addr(Chain::External, shows),
            "{case}"
        );
        assert!(
            keys.get() + wallet.1.get() <= 2 * GAP as usize + 5,
            "{case}: {} keys and {} addresses derived",
            keys.get(),
            wallet.1.get()
        );
        assert_eq!(index_in_file(&folder), shows, "{case}, saved");
        fake.tick(SHARE_TTL);
        assert_eq!(
            shown(&fake.snapshot_in(&store).unwrap()),
            (HotScan::Complete, 3),
            "{case}, whole"
        );
        assert_eq!(index_in_file(&folder), 3, "{case}, whole, saved");
        assert_eq!(offline(&restarted(&folder)), 3, "{case}, restarted");
    }
}

// The same reorg as above. What was shown before is in the file now, and it must not carry the wallet past the gap over a
// restart: not when the pass cut short had heard the gap, and not when the next one hears it.
#[test]
fn a_restart_after_a_reorg_and_a_sync_cut_short_shows_nothing_past_the_gap_once_told_of_it() {
    let reach = last_asked_by_a_restore(&[24]);
    for (cut, then_cut) in [(20, 20), (30, 40), (0, 20), (10, 30)] {
        let folder = Folder::new("reorg-cut-restart");
        let mut fake = Fake::new();
        fake.fund(&addr(Chain::External, 5), 7_000, '5');
        fake.fund(&addr(Chain::External, 24), 9_000, '9');
        let first = restarted(&folder);
        assert_eq!(
            shown(&fake.snapshot_in(&first).unwrap()),
            (HotScan::Complete, 25)
        );
        undo_payment(&mut fake, 5);
        fake.tick(PUBLIC_FULL_PASS);
        sync_with(&fake, &first, &limited_at(cut)).unwrap();
        let case = format!("cut at {cut}, then at {then_cut}");
        let store = restarted(&folder);
        if cut >= 20 {
            assert_eq!(offline(&store), reach, "{case}, offline after the restart");
        }
        fake.tick(Duration::from_secs(60));
        let next = sync_with(&fake, &store, &limited_at(then_cut)).unwrap();
        assert_eq!(shown(&next), (HotScan::Continuing, reach), "{case}");
        assert_eq!(offline(&restarted(&folder)), reach, "{case}, again");
        fake.tick(SHARE_TTL);
        let whole = fake.snapshot_in(&store).unwrap();
        assert_eq!(shown(&whole), (HotScan::Complete, reach), "{case}, whole");
        assert_eq!(index_in_file(&folder), reach, "{case}, saved");
    }
}

// A whole read lowers the index in the file too, so no restart brings back what was shown before it.
#[test]
fn a_whole_read_that_moves_the_address_back_holds_after_a_restart() {
    let folder = Folder::new("lowered-restart");
    let mut fake = scanned_with_a_pending_payment(&folder);
    let replaced = addr(Chain::External, 1);
    fake.stats.remove(&replaced);
    fake.utxos.remove(&replaced);
    fake.tick(PUBLIC_FULL_PASS);
    let store = restarted(&folder);
    assert_eq!(
        shown(&cut_short(&fake, &store, LIMITED)),
        (HotScan::Continuing, 2)
    );
    fake.tick(SHARE_TTL);
    assert_eq!(
        shown(&fake.snapshot_in(&store).unwrap()),
        (HotScan::Complete, 1)
    );
    fake.tick(PUBLIC_FULL_PASS);
    let again = restarted(&folder);
    assert_eq!(offline(&again), 1);
    assert_eq!(
        shown(&cut_short(&fake, &again, LIMITED)),
        (HotScan::Continuing, 1)
    );
}

/// Runs `sync` on a host that hangs at its first read of an address, and `meanwhile` once it hangs there. The host then
/// answers what `answer` gives, and the sync ends.
fn while_a_sync_hangs<T: Send>(
    answer: Host,
    sync: impl FnOnce(Host) + Send,
    meanwhile: impl FnOnce() -> T + Send,
) -> T {
    let (hangs, hanging) = std::sync::mpsc::channel();
    let (ends, ended) = std::sync::mpsc::channel::<()>();
    let (hangs, ended) = (Mutex::new(hangs), Mutex::new(ended));
    let host = move |url: &str| {
        if url.contains("/address/") {
            let _ = hangs.lock().unwrap().send(());
            // Err once the test dropped `ends`, which frees every read.
            let _ = ended.lock().unwrap().recv();
        }
        answer(url)
    };
    std::thread::scope(|threads| {
        threads.spawn(move || sync(&host));
        hanging
            .recv_timeout(Duration::from_secs(10))
            .expect("the sync asks for an address");
        let (tell, told) = std::sync::mpsc::channel();
        threads.spawn(move || tell.send(meanwhile()));
        let told = told.recv_timeout(Duration::from_secs(5));
        drop(ends);
        told.expect("an answer before the host's")
    })
}

// Receive asks for the address a wallet showed last while an earlier read of that wallet still waits for its host, as when
// the app's page was closed and opened again. The page is blank until the core answers, so the answer waits for no host.
#[test]
fn the_kept_address_is_there_while_a_sync_of_the_wallet_hangs() {
    let folder = Folder::new("kept-hang-words");
    let mut fake = scanned(4, &folder);
    fake.touch(&addr(Chain::External, 4));
    fake.tick(Duration::from_secs(60 * 60));
    let store = restarted(&folder);
    let shown = while_a_sync_hangs(
        &|url: &str| fake.get(url),
        |host| {
            snapshot_from(
                &EsploraSource(&Reads(host)),
                &abandon_about(),
                "",
                KeyNetwork::Test,
                AddressType::NativeSegwit,
                &|| fake.now(),
                &store,
            )
            .unwrap();
        },
        || last_receive(&abandon_account(), &store).unwrap(),
    );
    assert_eq!(receive_index(&shown), 4, "while the host hangs");
    assert_eq!(offline(&store), 5, "past the payment that the sync found");
}

#[test]
fn the_kept_address_of_a_described_wallet_is_there_while_a_sync_of_it_hangs() {
    use crate::script::tests::{WithMulti, at, fund_multi, one_key, two_of_three};
    for (descriptor, several) in [
        (one_key(AddressType::NativeSegwit), false),
        (one_key(AddressType::Taproot), false),
        (two_of_three(), true),
    ] {
        let folder = Folder::new("kept-hang-described");
        let mut fake = Fake::new();
        for (index, txid) in [(0, '1'), (1, '2')] {
            let to = at(&descriptor, Chain::External, index);
            match several {
                true => {
                    fund_multi(&mut fake, &to, 1_000, txid);
                }
                false => fake.touch(&to.to_string()),
            }
        }
        let wallet = Described::parse_on(&descriptor, KeyNetwork::Test).unwrap();
        let sync = |host: Host, store: &ScanStore| {
            let (reads, clock) = (Reads(host), || fake.now());
            let source = EsploraSource(&reads);
            let read = described_balance(&source, &descriptor, KeyNetwork::Test, &clock, store);
            assert_eq!(read.unwrap().scan, HotScan::Complete, "{descriptor}");
        };
        let answer = |url: &str| WithMulti(&fake).get(url);
        sync(&answer, &restarted(&folder));
        fake.tick(Duration::from_secs(60 * 60));
        let store = restarted(&folder);
        let shown = while_a_sync_hangs(
            &answer,
            |host| sync(host, &store),
            || last_receive(&wallet, &store).unwrap(),
        );
        assert_eq!(
            shown,
            at(&descriptor, Chain::External, 2).to_string(),
            "{descriptor}"
        );
        assert_eq!(kept(&store, &wallet), 2, "{descriptor}, after it");
    }
}

// One wallet through every way a sync ends, each of which leaves the scan another address to show. A restart after each
// reads the same one from the file.
#[test]
fn the_kept_address_follows_the_scan_through_every_way_a_sync_ends() {
    let folder = Folder::new("kept-every-end");
    let mut fake = scanned_with_a_pending_payment(&folder);
    let store = restarted(&folder);
    let both = |store: &ScanStore| (offline(store), offline(&restarted(&folder)));
    assert_eq!(both(&store), (2, 2), "read from the file");

    fake.fund(&addr(Chain::External, 2), 3_000, '3');
    fake.tick(SHARE_TTL);
    let cut = sync_with(&fake, &store, &limited_change()).unwrap();
    assert_eq!(cut.scan, HotScan::Continuing);
    assert_eq!(both(&store), (3, 3), "cut short past a new payment");

    // The round ends whole first, because a sync that goes on with it does not ask receive 3 again.
    fake.tick(SHARE_TTL);
    assert_eq!(fake.snapshot_in(&store).unwrap().scan, HotScan::Complete);
    fake.fund_unconfirmed(&addr(Chain::External, 3), 4_000, '4');
    fake.tick(SHARE_TTL);
    let limited = limited_change();
    let failed = sync_with(&fake, &store, &|url| limited(url).map(|_| TIMED_OUT));
    assert!(failed.is_err(), "{failed:?}");
    assert_eq!(both(&store), (4, 4), "failed past a new payment");

    let no_host = snapshot_from(
        &EsploraSource(&Refusing(TIMED_OUT)),
        &abandon_about(),
        "",
        KeyNetwork::Test,
        AddressType::NativeSegwit,
        &|| fake.now(),
        &store,
    );
    assert!(no_host.is_err(), "{no_host:?}");
    assert_eq!(both(&store), (4, 4), "no host to ask");

    let replaced = addr(Chain::External, 3);
    fake.stats.remove(&replaced);
    fake.utxos.remove(&replaced);
    fake.tick(PUBLIC_FULL_PASS);
    let whole = fake.snapshot_in(&store).unwrap();
    assert_eq!(shown(&whole), (HotScan::Complete, 3));
    assert_eq!(both(&store), (3, 3), "a whole read moved it back");

    let claimed = format!("/address/{}", addr(Chain::External, 5));
    let lying = |url: &str| match url.ends_with(&claimed) {
        true => Ok(used_stats(0)),
        false => fake.get(url),
    };
    fake.tick(PUBLIC_FULL_PASS);
    let caught = snapshot_from(
        &EsploraSource(&Reads(&lying)),
        &abandon_about(),
        "",
        KeyNetwork::Test,
        AddressType::NativeSegwit,
        &|| fake.now(),
        &store,
    );
    assert_eq!(shown(&caught.unwrap()), (HotScan::Unverified, 3));
    assert_eq!(both(&store), (3, 3), "a host caught lying");

    store.forget();
    assert_eq!(both(&store), (0, 0), "forgotten");
    fake.tick(SHARE_TTL);
    let again = fake.snapshot_in(&store).unwrap();
    assert_eq!(shown(&again), (HotScan::Complete, 3));
    assert_eq!(both(&store), (3, 3), "read again after it");
}

// A reorg undoes the payment to receive 5, so a restore stops at 19 and the whole read goes back there from 25.
#[test]
fn the_kept_address_goes_back_with_a_whole_read_after_a_reorg() {
    let mut fake = Fake::new();
    fake.fund(&addr(Chain::External, 5), 7_000, '5');
    fake.fund(&addr(Chain::External, 24), 9_000, '9');
    fake.snapshot("").unwrap();
    assert_eq!(offline(&fake.store), 25);
    undo_payment(&mut fake, 5);
    fake.tick(PUBLIC_FULL_PASS);
    fake.snapshot("").unwrap();
    assert_eq!(offline(&fake.store), 19);
}

#[test]
fn a_sync_that_ends_after_a_forget_brings_no_kept_address_back() {
    let folder = Folder::new("kept-forget");
    let fake = scanned(4, &folder);
    fake.tick(Duration::from_secs(60 * 60));
    let store = restarted(&folder);
    let during = while_a_sync_hangs(
        &|url: &str| fake.get(url),
        |host| {
            snapshot_from(
                &EsploraSource(&Reads(host)),
                &abandon_about(),
                "",
                KeyNetwork::Test,
                AddressType::NativeSegwit,
                &|| fake.now(),
                &store,
            )
            .unwrap();
        },
        || {
            store.forget();
            offline(&store)
        },
    );
    assert_eq!(during, 0, "forgotten while the sync hangs");
    assert_eq!(offline(&store), 0, "after that sync ended");
    assert_eq!(offline(&restarted(&folder)), 0, "nor from a file");
}

// As when the user switches network and back: each wallet keeps the folder it was opened from, and its own address.
#[test]
fn each_wallet_keeps_its_address_when_a_second_folder_is_named() {
    use crate::script::tests::{at, one_key};
    let (first, second) = (Folder::new("kept-first"), Folder::new("kept-second"));
    let mut fake = scanned(3, &first);
    let descriptor = one_key(AddressType::Taproot);
    let other = Described::parse_on(&descriptor, KeyNetwork::Test).unwrap();
    for index in 0..2 {
        fake.touch(&at(&descriptor, Chain::External, index).to_string());
    }
    let answer = |url: &str| fake.get(url);
    let (reads, clock) = (Reads(&answer), || fake.now());
    let source = EsploraSource(&reads);
    let read = |store: &ScanStore| {
        described_snapshot(&source, &descriptor, KeyNetwork::Test, &clock, store).unwrap()
    };
    assert_eq!(read(&restarted(&second)).scan, HotScan::Complete);

    let store = restarted(&first);
    assert_eq!(offline(&store), 3);
    store.use_dir(second.0.clone());
    assert_eq!(kept(&store, &other), 2, "opened from the second folder");
    assert_eq!(offline(&store), 3, "still open from the first");
    store.use_dir(first.0.clone());
    assert_eq!((offline(&store), kept(&store, &other)), (3, 2));

    fake.touch(&addr(Chain::External, 3));
    store.use_dir(second.0.clone());
    fake.tick(SHARE_TTL);
    fake.snapshot_in(&store).unwrap();
    assert_eq!((offline(&store), kept(&store, &other)), (4, 2));
    assert_eq!(offline(&restarted(&first)), 4, "saved where it was opened");
    assert_eq!(offline(&restarted(&second)), 0, "and not in the other");
}
