use super::*;
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering::SeqCst};

const RATE_LIMITED: &str = "esplora get: HTTP status 429, gave up after 3 attempts";

struct CachedAccount {
    id: WalletId,
    chains: [Vec<Address>; 2],
}

static CACHED: LazyLock<CachedAccount> = LazyLock::new(|| {
    let account = Account::new(
        &abandon_about(),
        "",
        Network::Testnet4,
        AddressType::NativeSegwit,
    )
    .unwrap();
    let derive = |chain| {
        (0..100)
            .map(|i| account.key(chain, i).unwrap().address)
            .collect()
    };
    CachedAccount {
        id: account.id(),
        chains: [derive(Chain::External), derive(Chain::Internal)],
    }
});

impl AddressSource for CachedAccount {
    fn address(&self, chain: Chain, index: u32) -> Result<Address, MobileSignerError> {
        Ok(self.chains[chain as usize][index as usize].clone())
    }

    fn id(&self) -> WalletId {
        self.id
    }
}

fn hold_coin(fake: &mut Fake, chain: Chain, i: u32, sats: u64, confirmed: bool) {
    let address = CACHED.chains[chain as usize][i as usize].to_string();
    let stats = match confirmed {
        true => used_stats(sats),
        false => format!(
            r#"{{"chain_stats":{{"funded_txo_sum":0,"spent_txo_sum":0,"tx_count":0}},"mempool_stats":{{"funded_txo_sum":{sats},"spent_txo_sum":0,"tx_count":1}}}}"#
        ),
    };
    fake.stats.insert(address.clone(), stats);
    let digit = match chain {
        Chain::External => '4',
        Chain::Internal => '5',
    };
    fake.utxos
        .insert(address, format!("[{}]", coin(digit, i, sats, confirmed)));
}

fn spent_used(fake: &mut Fake, chain: Chain, i: u32) {
    let address = CACHED.chains[chain as usize][i as usize].to_string();
    fake.stats.insert(
        address,
        r#"{"chain_stats":{"funded_txo_sum":1000,"spent_txo_sum":1000,"tx_count":2},"mempool_stats":{"funded_txo_sum":0,"spent_txo_sum":0,"tx_count":0}}"#.into(),
    );
}

fn scan_with(fake: &Fake, transport: &dyn Transport) -> (HotScan, u64) {
    let synced = sync_scan(
        &EsploraSource(transport),
        &*CACHED,
        Anchor::Testnet4,
        &|| fake.now(),
        &fake.store,
    )
    .unwrap();
    for c in 0..2 {
        assert_eq!(synced.scan.chains[c].seen.len(), synced.balances[c].len());
    }
    let sats = held(&synced.scan.chains, &synced.balances).unwrap();
    (HotScan::from(&synced.status), sats)
}

fn scan_fake(fake: &Fake) -> (HotScan, u64) {
    let read = |url: &str| fake.get(url);
    scan_with(fake, &Reads(&read))
}

fn balances_after_two_payments(cut: bool) -> Vec<(HotScan, u64)> {
    let mut fake = Fake::new();
    (0..8).for_each(|i| hold_coin(&mut fake, Chain::External, i, 1_000, true));
    let first = fake.snapshot("").unwrap();
    assert_eq!((first.scan, first.balance_sats), (HotScan::Complete, 8_000));
    [8, 15]
        .into_iter()
        .for_each(|i| hold_coin(&mut fake, Chain::External, i, 1_000, true));
    let limited = AtomicBool::new(cut);
    let second_part = format!("/address/{}", CACHED.chains[0][10]);
    let mut shown = Vec::new();
    for _ in 0..4 {
        fake.tick(Duration::from_secs(60 * 60));
        let throttling =
            |url: &str| match url.ends_with(&second_part) && limited.swap(false, SeqCst) {
                true => Err(MobileSignerError::InvalidPsbtJson(RATE_LIMITED.into())),
                false => fake.get(url),
            };
        let next = snapshot_from(
            &EsploraSource(&Reads(&throttling)),
            &abandon_about(),
            "",
            KeyNetwork::Test,
            AddressType::NativeSegwit,
            &|| fake.now(),
            &fake.store,
        )
        .unwrap();
        shown.push((next.scan, next.balance_sats));
    }
    shown.retain(|(scan, _)| *scan == HotScan::Complete);
    shown
}

#[test]
fn a_routine_sync_cut_short_inside_its_lookahead_finds_every_coin_the_whole_one_finds() {
    let whole = balances_after_two_payments(false);
    assert_eq!(whole, [(HotScan::Complete, 10_000); 4]);
    let cut = balances_after_two_payments(true);
    assert_eq!(cut, [(HotScan::Complete, 10_000); 3], "one sync an hour");
}

#[test]
fn every_cut_point_on_receive_and_change_finds_every_coin() {
    for chain in [Chain::External, Chain::Internal] {
        for (initial, first_new, second_new) in [(8u32, 8u32, 15u32), (18, 18, 25)] {
            let expected = (u64::from(initial) + 2) * 1_000;
            let mut baseline = Fake::new();
            (0..initial).for_each(|i| hold_coin(&mut baseline, chain, i, 1_000, true));
            assert_eq!(
                scan_fake(&baseline),
                (HotScan::Complete, u64::from(initial) * 1_000)
            );
            hold_coin(&mut baseline, chain, first_new, 1_000, true);
            hold_coin(&mut baseline, chain, second_new, 1_000, true);
            baseline.tick(Duration::from_secs(60));
            let before = baseline.requests();
            assert_eq!(scan_fake(&baseline), (HotScan::Complete, expected));
            let whole_gets = baseline.requests() - before;

            let max_cut = whole_gets.min(initial as usize + GAP as usize + 12);
            for cut_at in 0..max_cut {
                let folder = Folder::new("cut-lookahead");
                let mut fake = Fake::new();
                fake.store.use_dir(folder.0.clone());
                (0..initial).for_each(|i| hold_coin(&mut fake, chain, i, 1_000, true));
                assert_eq!(scan_fake(&fake).0, HotScan::Complete);
                hold_coin(&mut fake, chain, first_new, 1_000, true);
                hold_coin(&mut fake, chain, second_new, 1_000, true);

                fake.tick(Duration::from_secs(60));
                let seen_gets = AtomicUsize::new(0);
                let limited = AtomicBool::new(true);
                let throttled = |url: &str| {
                    if seen_gets.fetch_add(1, SeqCst) == cut_at && limited.swap(false, SeqCst) {
                        return Err(MobileSignerError::InvalidPsbtJson(RATE_LIMITED.into()));
                    }
                    fake.get(url)
                };
                assert_eq!(
                    scan_with(&fake, &Reads(&throttled)).0,
                    HotScan::Continuing,
                    "{chain:?} initial={initial} cut_at={cut_at}"
                );

                if cut_at % 3 == 0 {
                    fake.store = ScanStore::default();
                    fake.store.use_dir(folder.0.clone());
                }

                for round in 0..2 {
                    fake.tick(Duration::from_secs(60));
                    assert_eq!(
                        scan_fake(&fake),
                        (HotScan::Complete, expected),
                        "{chain:?} initial={initial} cut_at={cut_at} round={round}"
                    );
                }
            }
        }
    }
}

#[test]
fn normal_routine_sync_asks_no_more_requests() {
    let mut fake = Fake::new();
    (0..18).for_each(|i| hold_coin(&mut fake, Chain::External, i, 1_000, true));
    (0..4).for_each(|i| hold_coin(&mut fake, Chain::Internal, i, 1_000, true));
    assert_eq!(scan_fake(&fake), (HotScan::Complete, 22_000));

    fake.tick(Duration::from_secs(60));
    let before_scan = fake.requests();
    assert_eq!(scan_fake(&fake), (HotScan::Complete, 22_000));
    let scan_gets = fake.requests() - before_scan;
    assert_eq!(scan_gets, (18 + LOOKAHEAD) + (4 + LOOKAHEAD));

    fake.tick(Duration::from_secs(60));
    let before_snap = fake.requests();
    let routine = fake.snapshot("").unwrap();
    let snap_gets = fake.requests() - before_snap;
    assert_eq!(
        (routine.scan, routine.balance_sats),
        (HotScan::Complete, 22_000)
    );
    assert_eq!(snap_gets, scan_gets + 22);
}

#[test]
fn a_transport_error_after_a_lookahead_hit_still_finds_later_coins_on_retry_and_restart() {
    for restart in [false, true] {
        let folder = Folder::new("err-lookahead");
        let mut fake = Fake::new();
        fake.store.use_dir(folder.0.clone());
        (0..8).for_each(|i| hold_coin(&mut fake, Chain::External, i, 1_000, true));
        assert_eq!(scan_fake(&fake), (HotScan::Complete, 8_000));
        [8, 15]
            .into_iter()
            .for_each(|i| hold_coin(&mut fake, Chain::External, i, 1_000, true));

        fake.tick(Duration::from_secs(60));
        let failed = AtomicBool::new(true);
        let second_part = format!("/address/{}", CACHED.chains[0][10]);
        let broken = |url: &str| match url.ends_with(&second_part) && failed.swap(false, SeqCst) {
            true => Err(MobileSignerError::InvalidPsbtJson(
                "esplora get: timed out".into(),
            )),
            false => fake.get(url),
        };
        let err = sync_scan(
            &EsploraSource(&Reads(&broken)),
            &*CACHED,
            Anchor::Testnet4,
            &|| fake.now(),
            &fake.store,
        );
        assert!(err.is_err(), "restart={restart}");

        if restart {
            fake.store = ScanStore::default();
            fake.store.use_dir(folder.0.clone());
        }
        fake.tick(Duration::from_secs(60));
        assert_eq!(
            scan_fake(&fake),
            (HotScan::Complete, 10_000),
            "restart={restart}"
        );
    }
}

#[test]
fn random_cut_short_routine_syncs_match_whole_syncs() {
    let mut continuing_seen = 0usize;
    let mut both_chains_new = 0usize;
    let mut restarts = 0usize;

    for seed in 1..=500u64 {
        let mut state = seed.wrapping_mul(0x9e37_79b9_7f4a_7c15).max(1);
        let mut next_u64 = || {
            state ^= state << 13;
            state ^= state >> 7;
            state ^= state << 17;
            state
        };
        let mut below = |n: u64| next_u64() % n;

        let mut initial_paid: [Vec<(u32, bool)>; 2] = [Vec::new(), Vec::new()];
        let mut new_paid: [Vec<(u32, bool)>; 2] = [Vec::new(), Vec::new()];
        let mut max_initial = [0u32; 2];

        for c in 0..2 {
            let count = (if c == 0 { 6 + below(16) } else { 2 + below(12) }) as u32;
            let mut idx = 0u32;
            for _ in 0..count {
                let funded = below(5) != 0;
                initial_paid[c].push((idx, funded));
                max_initial[c] = idx + 1;
                idx += 1 + (below(3) == 0) as u32;
            }
            if c == 0 || below(3) != 0 {
                let in_lookahead = max_initial[c] + below(LOOKAHEAD as u64) as u32;
                let beyond_lookahead = in_lookahead + LOOKAHEAD as u32 + 1 + below(8) as u32;
                new_paid[c].push((in_lookahead, below(4) != 0));
                new_paid[c].push((beyond_lookahead, below(4) != 0));
                if below(3) == 0 {
                    let third = beyond_lookahead + 1 + below(6) as u32;
                    new_paid[c].push((third, below(2) == 0));
                }
            }
        }
        if !new_paid[0].is_empty() && !new_paid[1].is_empty() {
            both_chains_new += 1;
        }

        let setup = |fake: &mut Fake| {
            for (c, chain) in [Chain::External, Chain::Internal].into_iter().enumerate() {
                for &(i, funded) in &initial_paid[c] {
                    if funded {
                        hold_coin(fake, chain, i, 1_000, true);
                    } else {
                        spent_used(fake, chain, i);
                    }
                }
            }
            assert_eq!(scan_fake(fake).0, HotScan::Complete);
            for (c, chain) in [Chain::External, Chain::Internal].into_iter().enumerate() {
                for &(i, confirmed) in &new_paid[c] {
                    hold_coin(fake, chain, i, 1_000, confirmed);
                }
            }
        };

        let mut whole = Fake::new();
        setup(&mut whole);
        whole.tick(Duration::from_secs(60));
        let whole_before = whole.requests();
        let (whole_status, whole_sats) = scan_fake(&whole);
        let whole_gets = (whole.requests() - whole_before).max(1);
        assert_eq!(whole_status, HotScan::Complete, "seed {seed}");

        let folder = Folder::new("rand-cut-lookahead");
        let mut cut = Fake::new();
        cut.store.use_dir(folder.0.clone());
        setup(&mut cut);

        let num_cuts = 1 + below(3) as usize;
        let mut cut_points: Vec<usize> = (0..num_cuts)
            .map(|_| below(whole_gets.min(60) as u64) as usize)
            .collect();
        let mut completed = 0usize;
        for step_idx in 0..8 {
            cut.tick(Duration::from_secs(60));
            let (status, sats) = if let Some(cut_at) = cut_points.pop() {
                let seen_gets = AtomicUsize::new(0);
                let limited = AtomicBool::new(true);
                let throttled = |url: &str| {
                    if seen_gets.fetch_add(1, SeqCst) == cut_at && limited.swap(false, SeqCst) {
                        return Err(MobileSignerError::InvalidPsbtJson(RATE_LIMITED.into()));
                    }
                    cut.get(url)
                };
                scan_with(&cut, &Reads(&throttled))
            } else {
                scan_fake(&cut)
            };
            match status {
                HotScan::Continuing => {
                    continuing_seen += 1;
                    if below(4) == 0 {
                        cut.store = ScanStore::default();
                        cut.store.use_dir(folder.0.clone());
                        restarts += 1;
                    }
                }
                HotScan::Complete => {
                    assert_eq!(sats, whole_sats, "seed {seed} step {step_idx}");
                    completed += 1;
                    if completed >= 2 && cut_points.is_empty() {
                        break;
                    }
                }
                HotScan::Unverified => panic!("seed {seed}: unexpected Unverified"),
            }
        }
        assert!(completed >= 2, "seed {seed}: only {completed} completed");
    }

    assert!(continuing_seen >= 400, "continuing_seen={continuing_seen}");
    assert!(both_chains_new >= 250, "both_chains_new={both_chains_new}");
    assert!(restarts >= 60, "restarts={restarts}");
}
