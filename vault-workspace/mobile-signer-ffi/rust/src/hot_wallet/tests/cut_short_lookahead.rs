//! A routine sync asks its indices `WINDOW` at a time, so a host's request limit can fall between two parts of one
//! chain's lookahead. The syncs after it must find what one that was not cut short finds.

use super::*;
use std::sync::atomic::{AtomicBool, Ordering::SeqCst};

/// The balance each of the next syncs shows once receive 8 and receive 15 were paid while receive 0 to 7 hold coins.
/// With `cut`, the first of them meets the host's request limit at receive 10, the first index of its second part.
fn balances_after_two_payments(cut: bool) -> Vec<(HotScan, u64)> {
    let mut fake = Fake::new();
    let hold = |fake: &mut Fake, i: u32| {
        let address = addr(Chain::External, i);
        fake.stats.insert(address.clone(), used_stats(1_000));
        fake.utxos
            .insert(address, format!("[{}]", coin('4', i, 1_000, true)));
    };
    (0..8).for_each(|i| hold(&mut fake, i));
    let first = fake.snapshot("").unwrap();
    assert_eq!((first.scan, first.balance_sats), (HotScan::Complete, 8_000));
    [8, 15].into_iter().for_each(|i| hold(&mut fake, i));
    let limited = AtomicBool::new(cut);
    let second_part = format!("/address/{}", addr(Chain::External, 10));
    let mut shown = Vec::new();
    for _ in 0..4 {
        fake.tick(Duration::from_secs(60 * 60));
        let throttling =
            |url: &str| match url.ends_with(&second_part) && limited.swap(false, SeqCst) {
                true => Err(MobileSignerError::InvalidPsbtJson(
                    "esplora get: HTTP status 429, gave up after 3 attempts".into(),
                )),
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
