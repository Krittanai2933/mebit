//! Issue #143. A server that has not caught up with a payment still lists the coins it spent, and a second payment of one
//! of them at a higher fee replaces the first, whose recipient is then never paid. A `Fake` answers the same after a
//! payment as before it, so each test here runs on such a server unless it moves the Fake on itself.

use super::*;
use crate::hot_wallet::SendAmount::{All, Exact};
use crate::script::tests::{WithMulti, one_key, two_of_three};
use crate::spend::SpendReview;
use crate::spend::tests::{drafted_on, funded};
use bitcoin::Psbt;
use std::sync::Arc;

const HOUR: Duration = Duration::from_secs(60 * 60);
const SECOND: Duration = Duration::from_secs(1);

/// The phone wallet with one confirmed coin of each of `values`, the first at receive 0 and named by `received(0)`.
fn holding(values: &[u64]) -> Fake {
    let mut fake = Fake::new();
    for (i, value) in values.iter().enumerate() {
        let digit = char::from_digit(i as u32 + 1, 10).unwrap();
        fake.fund(&addr(Chain::External, i as u32), *value, digit);
    }
    fake
}

fn received(index: usize) -> OutPoint {
    let digit = char::from_digit(index as u32 + 1, 10).unwrap();
    OutPoint::new(id(digit).parse().unwrap(), 0)
}

fn coins(tx: &Transaction) -> Vec<OutPoint> {
    let mut coins = inputs_of(tx);
    coins.sort();
    coins
}

/// `tx` as the app holds it before the post.
fn to_post(tx: &Transaction) -> PreparedSend {
    PreparedSend {
        txid: tx.compute_txid().to_string(),
        hex: serialize_hex(tx),
        fee_sats: 0,
        amount_sats: 0,
        dust_change_sats: 0,
        amount_cut_sats: 0,
    }
}

/// The app posts `tx` and the server takes it.
fn sent(fake: &Fake, tx: &Transaction) {
    let ready = to_post(tx);
    fake.broadcast(&ready, answer(200, &ready.txid)).unwrap();
}

/// The app posts `tx`, no answer comes, and no lookup finds it.
fn unclear(fake: &Fake, tx: &Transaction) {
    let result = fake.broadcast(&to_post(tx), no_answer());
    assert!(matches!(
        result,
        Err(MobileSignerError::BroadcastUnknown(_))
    ));
}

fn refused(fake: &Fake, tx: &Transaction) {
    let result = fake.broadcast(&to_post(tx), answer(400, NODE_REFUSES));
    assert!(matches!(result, Err(MobileSignerError::InvalidPsbtJson(_))));
}

fn why<T: std::fmt::Debug>(result: Result<T, MobileSignerError>) -> String {
    match result {
        Err(MobileSignerError::InvalidPsbtJson(why)) => why,
        other => panic!("expected a refusal, got {other:?}"),
    }
}

/// The transaction a drafted payment asks its keys to sign. The coins it spends are the signed one's.
fn unsigned(review: &SpendReview) -> Transaction {
    Psbt::from_str(&review.psbt).unwrap().unsigned_tx
}

#[test]
fn a_second_payment_takes_another_coin_than_the_one_just_spent() {
    let fake = holding(&[10_000, 8_000]);
    let first = fake.send(SOMEONE, 5_000, 2).unwrap();
    assert_eq!(coins(&first), [received(0)]);
    sent(&fake, &first);
    let quoted = fake.quote(SOMEONE, Exact(5_000), 5).unwrap();
    let (second, fee) = fake.send_at(SOMEONE, 5_000, 5).unwrap();
    assert_eq!(coins(&second), [received(1)]);
    assert_eq!(quoted.fee_sats, fee, "Review showed the payment signed");
}

#[test]
fn with_no_other_coin_a_second_payment_is_refused_for_its_funds() {
    let fake = holding(&[10_000]);
    sent(&fake, &fake.send(SOMEONE, 5_000, 2).unwrap());
    let amount = "insufficient funds: have 0 confirmed, need 1110";
    let all = "insufficient funds: have 0 confirmed, need 404";
    assert_eq!(why(fake.quote(SOMEONE, Exact(1_000), 1)), amount);
    assert_eq!(why(fake.send(SOMEONE, 1_000, 1)), amount);
    assert_eq!(why(fake.quote(SOMEONE, All, 1)), all);
    assert_eq!(why(fake.send_all_at(SOMEONE, 1)), all);
    let snapshot = fake.snapshot("").unwrap();
    assert_eq!(
        (snapshot.scan, snapshot.spendable_sats),
        (HotScan::Complete, 0)
    );
}

// The first call after a payment makes a sync and the ones after it share that sync, so each is asked twice.
#[test]
fn send_all_its_quote_and_the_spendable_figure_leave_out_the_coins_just_spent() {
    let fake = holding(&[10_000, 8_000, 3_000]);
    sent(&fake, &fake.send(SOMEONE, 5_000, 2).unwrap());
    for _ in 0..2 {
        assert_eq!(fake.snapshot("").unwrap().spendable_sats, 11_000);
        let quoted = fake.quote(SOMEONE, All, 3).unwrap();
        let (tx, fee) = fake.send_all_at(SOMEONE, 3).unwrap();
        assert_eq!(coins(&tx), [received(1), received(2)]);
        assert_eq!(tx.output[0].value.to_sat(), 11_000 - fee);
        assert_eq!((quoted.amount_sats, quoted.fee_sats), (11_000 - fee, fee));
    }
}

#[test]
fn every_coin_of_every_payment_sent_is_left_out() {
    let fake = holding(&[10_000, 8_000, 6_000]);
    let first = fake.send(SOMEONE, 15_000, 1).unwrap();
    assert_eq!(coins(&first), [received(0), received(1)]);
    sent(&fake, &first);
    let second = fake.send(SOMEONE, 1_000, 5).unwrap();
    assert_eq!(coins(&second), [received(2)]);
    sent(&fake, &second);
    let none = "insufficient funds: have 0 confirmed, need 1110";
    assert_eq!(why(fake.send(SOMEONE, 1_000, 1)), none);
}

#[test]
fn another_output_of_the_transaction_a_spent_coin_is_from_can_still_pay() {
    let mut fake = holding(&[10_000, 8_000]);
    fake.utxos.insert(
        addr(Chain::External, 1),
        format!("[{}]", coin('1', 1, 8_000, true)),
    );
    let first = fake.send(SOMEONE, 5_000, 2).unwrap();
    assert_eq!(coins(&first), [received(0)]);
    sent(&fake, &first);
    let second = fake.send(SOMEONE, 5_000, 5).unwrap();
    assert_eq!(coins(&second), [OutPoint::new(received(0).txid, 1)]);
}

// The server knows the first payment and not the second, which spent the first one's change.
#[test]
fn the_change_of_a_payment_can_pay_once_and_not_again() {
    let mut fake = holding(&[10_000]);
    let first = fake.send(SOMEONE, 3_000, 1).unwrap();
    sent(&fake, &first);
    let (txid, change) = (first.compute_txid(), first.output[1].value.to_sat());
    let (receive, back) = (addr(Chain::External, 0), addr(Chain::Internal, 0));
    fake.touch(&receive);
    fake.utxos.insert(receive.clone(), "[]".into());
    fake.fund_unconfirmed(&back, change, '9');
    let listed = coin('9', 1, change, false).replace(&id('9'), &txid.to_string());
    fake.utxos.insert(back.clone(), format!("[{listed}]"));
    fake.parents.insert(
        txid.to_string(),
        tx_of(
            &txid.to_string(),
            &[spent(&receive, 10_000)],
            &[txo(SOMEONE, 3_000), txo(&back, change)],
            MEMPOOL,
        ),
    );
    let second = fake.send(SOMEONE, 1_000, 1).unwrap();
    assert_eq!(coins(&second), [OutPoint::new(txid, 1)]);
    sent(&fake, &second);
    let none = "insufficient funds: have 0 confirmed, need 1110";
    assert_eq!(why(fake.send(SOMEONE, 1_000, 1)), none);
}

// A Jade's or a Safe 7's one-key wallet of each type, and a 2-of-3, hold 50,000 and 20,000 sats.
#[test]
fn a_hardware_wallet_and_a_several_key_wallet_draft_no_coin_just_spent() {
    let one_key_wallets = AddressType::ALL.map(one_key);
    for wallet in one_key_wallets.into_iter().chain([two_of_three()]) {
        let fake = funded(&wallet);
        let draft = |amount, rate| drafted_on(&fake, &wallet, amount, rate);
        let every = coins(&unsigned(&draft(All, 1).unwrap()));
        let first = unsigned(&draft(Exact(30_000), 2).unwrap());
        assert_eq!((every.len(), first.input.len()), (2, 1), "{wallet}");
        sent(&fake, &first);
        for (amount, rate) in [(Exact(10_000), 9), (All, 9)] {
            let second = unsigned(&draft(amount, rate).unwrap());
            assert_eq!(second.input.len(), 1, "{wallet}");
            assert_ne!(coins(&second), coins(&first), "{wallet} {amount:?}");
        }
        let snapshot = described_snapshot(
            &EsploraSource(&WithMulti(&fake)),
            &wallet,
            KeyNetwork::Test,
            &|| fake.now(),
            &fake.store,
        );
        assert_eq!(snapshot.unwrap().spendable_sats, 20_000, "{wallet}");
        sent(&fake, &unsigned(&draft(Exact(10_000), 9).unwrap()));
        let refusal = why(draft(Exact(1_000), 1));
        assert!(
            refusal.starts_with("insufficient funds: have 0 confirmed"),
            "{wallet}: {refusal}"
        );
    }
}

#[test]
fn a_phone_and_a_hardware_wallet_of_the_same_key_leave_out_each_others_spent_coins() {
    let hardware = one_key(AddressType::NativeSegwit);
    let fake = funded(&hardware);
    let draft = |amount, rate| unsigned(&drafted_on(&fake, &hardware, amount, rate).unwrap());
    let first = fake.send(SOMEONE, 30_000, 2).unwrap();
    assert_eq!(coins(&first), coins(&draft(Exact(30_000), 2)));
    sent(&fake, &first);
    let second = draft(Exact(10_000), 9);
    assert_ne!(coins(&second), coins(&first));
    sent(&fake, &second);
    assert_eq!(fake.snapshot("").unwrap().spendable_sats, 0);
}

#[test]
fn a_payment_of_one_wallet_leaves_the_coins_of_another_free() {
    let vault = two_of_three();
    let mut fake = funded(&vault);
    fake.fund(&addr(Chain::External, 0), 10_000, '7');
    let draft = || unsigned(&drafted_on(&fake, &vault, Exact(30_000), 2).unwrap());
    let (vault_payment, phone_payment) = (draft(), fake.send(SOMEONE, 5_000, 2).unwrap());
    sent(&fake, &phone_payment);
    assert_eq!(draft(), vault_payment);
    let other = holding(&[10_000]);
    let free = other.send(SOMEONE, 5_000, 2).unwrap();
    sent(&other, &vault_payment);
    assert_eq!(other.send(SOMEONE, 5_000, 2).unwrap(), free);
}

/// A post of a payment and how the app learned of it.
type Post = fn(&Fake, &Transaction);

// Each is compared with the same replacement made where nothing was posted, so what the app remembers changes no byte of it.
#[test]
fn a_fee_bump_and_a_cancel_spend_the_coins_of_the_payment_they_replace_however_its_post_ended() {
    for (name, post) in [("sent", sent as Post), ("unclear", unclear)] {
        for amount in [Exact(15_000), All] {
            let (fake, untouched) = (holding(&[10_000, 8_000]), holding(&[10_000, 8_000]));
            let mut earlier = fake.sent(SOMEONE, amount, 1).unwrap().tx;
            let coins = inputs_of(&earlier);
            post(&fake, &earlier);
            for (rate, kind) in [
                (3, Replacement::FeeBump),
                (6, Replacement::FeeBump),
                (12, Replacement::Cancel),
                (24, Replacement::Cancel),
            ] {
                let case = (name, amount, rate, kind);
                let next = fake.replace(&earlier, rate, kind).unwrap();
                assert_eq!(next, untouched.replace(&earlier, rate, kind).unwrap());
                assert_eq!(inputs_of(&next.0), coins, "{case:?}");
                post(&fake, &next.0);
                earlier = next.0;
            }
        }
    }
}

// The payment to bump has no change, so its bump looks for another coin to pay the new fee. The largest one is the first
// payment's, and a bump that took it would replace that payment too.
#[test]
fn a_fee_bump_adds_no_coin_that_another_payment_spent() {
    let fake = holding(&[50_000, 10_000]);
    let first = fake.send(SOMEONE, 30_000, 1).unwrap();
    assert_eq!(coins(&first), [received(0)]);
    sent(&fake, &first);
    let (second, _) = fake.send_all_at(SOMEONE, 1).unwrap();
    assert_eq!(coins(&second), [received(1)]);
    unclear(&fake, &second);
    let (bump, _) = fake.replace(&second, 9, Replacement::FeeBump).unwrap();
    assert_eq!(coins(&bump), [received(1)]);
}

#[test]
fn a_coin_the_server_lists_an_hour_after_its_payment_can_pay_again() {
    let fake = holding(&[10_000]);
    let first = fake.send(SOMEONE, 5_000, 2).unwrap();
    sent(&fake, &first);
    fake.tick(HOUR - SECOND);
    assert_eq!(fake.snapshot("").unwrap().spendable_sats, 0);
    fake.send(SOMEONE, 5_000, 2).unwrap_err();
    fake.tick(SECOND);
    assert_eq!(fake.send(SOMEONE, 5_000, 2).unwrap(), first);
    assert_eq!(fake.snapshot("").unwrap().spendable_sats, 10_000);
}

#[test]
fn a_clock_moved_back_after_a_payment_frees_none_of_its_coins() {
    let fake = holding(&[10_000, 8_000]);
    sent(&fake, &fake.send(SOMEONE, 5_000, 2).unwrap());
    *fake.now.lock().unwrap() -= 24 * HOUR;
    assert_eq!(fake.snapshot("").unwrap().spendable_sats, 8_000);
    // The next payment drops the coins whose hour is over, and this one's is not.
    sent(&fake, &fake.send(SOMEONE, 5_000, 2).unwrap());
    assert_eq!(fake.snapshot("").unwrap().spendable_sats, 0);
}

#[test]
fn the_same_bytes_posted_again_are_taken_and_start_the_hour_again() {
    let fake = holding(&[10_000]);
    let first = fake.send(SOMEONE, 5_000, 2).unwrap();
    sent(&fake, &first);
    fake.tick(HOUR - SECOND);
    let ready = to_post(&first);
    let again = fake.broadcast(&ready, answer(400, NODE_HOLDS_IT)).unwrap();
    assert_eq!(again.txid, ready.txid);
    fake.tick(HOUR - SECOND);
    assert_eq!(fake.snapshot("").unwrap().spendable_sats, 0);
    fake.tick(SECOND);
    assert_eq!(fake.snapshot("").unwrap().spendable_sats, 10_000);
}

// After a refusal nothing is out. After an unclear answer the first payment may be, and the user may send another only once
// they cleared its guard, so the next payment spends the same coins and at most one of the two can confirm.
#[test]
fn a_refused_and_an_unclear_payment_leave_their_coins_to_the_next_one() {
    for post in [refused as Post, unclear] {
        let fake = holding(&[10_000, 8_000]);
        let first = fake.send(SOMEONE, 5_000, 2).unwrap();
        post(&fake, &first);
        assert_eq!(fake.snapshot("").unwrap().spendable_sats, 18_000);
        assert_eq!(fake.send(SOMEONE, 5_000, 2).unwrap(), first);
    }
}

#[test]
fn an_unclear_payment_posted_again_and_taken_keeps_its_coins() {
    let fake = holding(&[10_000, 8_000]);
    let first = fake.send(SOMEONE, 5_000, 2).unwrap();
    unclear(&fake, &first);
    sent(&fake, &first);
    let second = fake.send(SOMEONE, 5_000, 5).unwrap();
    assert_eq!(coins(&second), [received(1)]);
}

// Erasing a wallet forgets every scan, and the same words can be imported again before the server catches up.
#[test]
fn forgetting_the_scans_frees_no_coin_just_spent() {
    let fake = holding(&[10_000]);
    sent(&fake, &fake.send(SOMEONE, 5_000, 2).unwrap());
    fake.store.forget();
    assert_eq!(fake.snapshot("").unwrap().spendable_sats, 0);
}

/// The app starts again and names `folder`, so what it knows is what the folder holds.
fn restart(fake: &mut Fake, folder: &Folder) {
    fake.store = ScanStore::default();
    fake.store.use_dir(folder.0.clone());
}

/// The history lists `tx` with `status` on the page of each address whose coin it spends. The coin lists stay behind.
fn list(fake: &mut Fake, tx: &Transaction, status: &str) {
    let owner = |coin: &OutPoint| {
        let listed = |(_, coins): &(&String, &String)| coins.contains(&coin.txid.to_string());
        fake.utxos.iter().find(listed).unwrap().0.clone()
    };
    let spent_coin = |coin: &OutPoint| {
        let txid = coin.txid.to_string();
        spent_at(&txid, coin.vout, &owner(coin), 10_000)
    };
    let vin: Vec<String> = inputs_of(tx).iter().map(spent_coin).collect();
    let owners: Vec<String> = inputs_of(tx).iter().map(owner).collect();
    let txid = tx.compute_txid().to_string();
    list_row(
        fake,
        &owners,
        &tx_of(&txid, &vin, &[txo(SOMEONE, 5_000)], status),
    );
}

/// The history page of each of `addresses` starts with `row`.
fn list_row(fake: &mut Fake, addresses: &[String], row: &str) {
    for address in addresses {
        let page = fake.txs.get(address).or(PROOF.pages.get(address));
        let page = match page.map_or("[]", String::as_str) {
            "[]" => format!("[{row}]"),
            page => page.replacen('[', &format!("[{row},"), 1),
        };
        fake.txs.insert(address.clone(), page);
    }
}

/// What the app reads before it drops the guard of `tx`, which the history must list.
fn seen(fake: &Fake, tx: &Transaction) {
    let txid = tx.compute_txid().to_string();
    assert!(fake.history().unwrap().iter().any(|row| row.txid == txid));
}

#[test]
fn a_restart_inside_the_lag_frees_no_coin_just_spent() {
    let folder = Folder::new("spent-restart");
    let mut fake = holding(&[10_000, 8_000]);
    fake.store.use_dir(folder.0.clone());
    sent(&fake, &fake.send(SOMEONE, 5_000, 2).unwrap());
    for _ in 0..3 {
        restart(&mut fake, &folder);
        assert_eq!(fake.snapshot("").unwrap().spendable_sats, 8_000);
        let second = fake.send(SOMEONE, 5_000, 5).unwrap();
        assert_eq!(coins(&second), [received(1)]);
        fake.tick(60 * SECOND);
    }
    sent(&fake, &fake.send(SOMEONE, 5_000, 5).unwrap());
    restart(&mut fake, &folder);
    assert_eq!(fake.snapshot("").unwrap().spendable_sats, 0);
    fake.tick(HOUR - 180 * SECOND);
    restart(&mut fake, &folder);
    assert_eq!(fake.snapshot("").unwrap().spendable_sats, 10_000);
}

#[test]
fn a_restart_frees_no_coin_a_hardware_or_a_several_key_wallet_just_spent() {
    for wallet in [one_key(AddressType::NativeSegwit), two_of_three()] {
        let folder = Folder::new("spent-restart-described");
        let mut fake = funded(&wallet);
        fake.store.use_dir(folder.0.clone());
        let draft = |fake: &Fake, rate| drafted_on(fake, &wallet, Exact(10_000), rate).unwrap();
        let first = unsigned(&draft(&fake, 2));
        sent(&fake, &first);
        restart(&mut fake, &folder);
        let second = unsigned(&draft(&fake, 9));
        assert_ne!(coins(&second), coins(&first), "{wallet}");
    }
}

// The app drops its guard of an unclear payment once the history lists it, and the user may pay again at once.
#[test]
fn an_unclear_payment_that_the_history_lists_keeps_its_coins_also_after_a_restart() {
    let folder = Folder::new("spent-listed");
    let mut fake = holding(&[10_000, 8_000, 6_000]);
    fake.store.use_dir(folder.0.clone());
    let first = fake.send(SOMEONE, 15_000, 2).unwrap();
    assert_eq!(coins(&first), [received(0), received(1)]);
    unclear(&fake, &first);
    list(&mut fake, &first, MEMPOOL);
    seen(&fake, &first);
    for _ in 0..2 {
        assert_eq!(fake.snapshot("").unwrap().spendable_sats, 6_000);
        let second = fake.send(SOMEONE, 1_000, 5).unwrap();
        assert_eq!(coins(&second), [received(2)]);
        restart(&mut fake, &folder);
    }
}

// Nothing here was posted from this phone, as when another holder of the same wallet pays from theirs.
#[test]
fn a_payment_only_the_history_knows_keeps_its_coins_from_a_hardware_and_a_several_key_wallet() {
    let one_key_wallets = AddressType::ALL.map(one_key);
    for wallet in one_key_wallets.into_iter().chain([two_of_three()]) {
        let mut fake = funded(&wallet);
        let draft =
            |fake: &Fake, rate| unsigned(&drafted_on(fake, &wallet, Exact(10_000), rate).unwrap());
        let first = draft(&fake, 2);
        list(&mut fake, &first, MEMPOOL);
        let rows = described_history(
            &EsploraSource(&WithMulti(&fake)),
            &wallet,
            KeyNetwork::Test,
            &|| fake.now(),
            &fake.store,
        );
        assert_eq!(rows.unwrap()[0].txid, first.compute_txid().to_string());
        assert_ne!(coins(&draft(&fake, 9)), coins(&first), "{wallet}");
    }
}

// The server still names the block a reorg took, and the app reads the payment as unconfirmed, which drops its guard too.
#[test]
fn a_payment_whose_block_a_reorg_took_keeps_its_coins() {
    let mut fake = holding(&[8_000, 10_000]);
    let first = fake.send(SOMEONE, 5_000, 2).unwrap();
    assert_eq!(coins(&first), [received(1)]);
    unclear(&fake, &first);
    let tip: u64 = TIP.parse().unwrap();
    fake.best.insert(tip, BlockHash::from_byte_array([1; 32]));
    let lost = BlockHash::from_byte_array([2; 32]);
    let status = format!(r#"{{"confirmed":true,"block_height":{tip},"block_hash":"{lost}"}}"#);
    list(&mut fake, &first, &status);
    assert_eq!(fake.history().unwrap()[0].confirmations, 0);
    let second = fake.send(SOMEONE, 5_000, 5).unwrap();
    assert_eq!(coins(&second), [received(0)]);
}

// The history says the payment is in a block, which drops the guard too, while the server that lists coins is behind that
// block. The six newest blocks count, so a payment with six confirmations still holds its coins and one with seven does not.
#[test]
fn an_unclear_payment_in_one_of_the_six_newest_blocks_keeps_its_coins() {
    let tip: u64 = TIP.parse().unwrap();
    for (height, confirmations, held) in [
        (tip + 1_000, 1, true),
        (tip + 1, 1, true),
        (tip, 1, true),
        (tip - 1, 2, true),
        (tip - 5, 6, true),
        (tip - 6, 7, false),
        (tip - 7, 8, false),
    ] {
        let mut fake = holding(&[8_000, 10_000]);
        let first = fake.send(SOMEONE, 5_000, 2).unwrap();
        assert_eq!(coins(&first), [received(1)]);
        unclear(&fake, &first);
        list(&mut fake, &first, &in_proof_block(&PROOF.header, height));
        let rows = fake.history().unwrap();
        let row = rows
            .iter()
            .find(|row| row.txid == first.compute_txid().to_string());
        assert_eq!(row.unwrap().confirmations, confirmations, "{height}");
        let second = fake.send(SOMEONE, 5_000, 5).unwrap();
        assert_eq!(coins(&second) != coins(&first), held, "{height}");
    }
}

#[test]
fn a_payment_in_a_block_keeps_its_coins_from_a_hardware_and_a_several_key_wallet_after_a_restart() {
    for wallet in [one_key(AddressType::NativeSegwit), two_of_three()] {
        let folder = Folder::new("spent-block");
        let mut fake = funded(&wallet);
        fake.store.use_dir(folder.0.clone());
        let draft = |fake: &Fake| unsigned(&drafted_on(fake, &wallet, Exact(10_000), 2).unwrap());
        let first = draft(&fake);
        let status = format!(r#"{{"confirmed":true,"block_height":{TIP}}}"#);
        list(&mut fake, &first, &status);
        let rows = described_history(
            &EsploraSource(&WithMulti(&fake)),
            &wallet,
            KeyNetwork::Test,
            &|| fake.now(),
            &fake.store,
        );
        let listed =
            |row: &HotTx| row.txid == first.compute_txid().to_string() && row.confirmations == 1;
        assert!(rows.unwrap().iter().any(listed), "{wallet}");
        restart(&mut fake, &folder);
        assert_ne!(coins(&draft(&fake)), coins(&first), "{wallet}");
    }
}

// The payment gets a block, and its coins are held for an hour from the last time the history had it among the newest six.
#[test]
fn a_payment_that_goes_deeper_than_six_blocks_holds_its_coins_an_hour_more_and_no_longer() {
    let mut fake = holding(&[10_000]);
    let first = fake.send(SOMEONE, 5_000, 2).unwrap();
    list(&mut fake, &first, &in_proof_block(&PROOF.header, 100));
    seen(&fake, &first);
    fake.tip = "106".into();
    fake.tick(HOUR - SECOND);
    seen(&fake, &first);
    assert_eq!(fake.snapshot("").unwrap().spendable_sats, 0);
    fake.tick(SECOND);
    seen(&fake, &first);
    assert_eq!(fake.snapshot("").unwrap().spendable_sats, 10_000);
}

// The network dropped the payment. The server listed it for almost three hours first and never shows its coins as spent.
#[test]
fn a_payment_the_history_no_longer_lists_frees_its_coins_an_hour_after_the_last_time_it_did() {
    let folder = Folder::new("spent-dropped");
    let mut fake = holding(&[10_000]);
    fake.store.use_dir(folder.0.clone());
    let first = fake.send(SOMEONE, 5_000, 2).unwrap();
    sent(&fake, &first);
    let before = fake.txs.clone();
    list(&mut fake, &first, MEMPOOL);
    for _ in 0..3 {
        fake.tick(HOUR - SECOND);
        seen(&fake, &first);
        assert_eq!(fake.snapshot("").unwrap().spendable_sats, 0);
    }
    fake.txs = before;
    restart(&mut fake, &folder);
    fake.tick(HOUR - SECOND);
    fake.history().unwrap();
    assert_eq!(fake.snapshot("").unwrap().spendable_sats, 0);
    fake.tick(SECOND);
    assert_eq!(fake.snapshot("").unwrap().spendable_sats, 10_000);
}

#[test]
fn a_history_of_other_peoples_unconfirmed_payments_holds_no_coin_of_the_wallet() {
    let mut fake = holding(&[10_000, 8_000]);
    let to_us = tx_json(
        'a',
        &[spent_at(&id('b'), 0, SOMEONE, 9_000)],
        &[txo(&addr(Chain::External, 0), 8_000)],
        MEMPOOL,
    );
    list_row(&mut fake, &[addr(Chain::External, 0)], &to_us);
    assert_eq!(fake.history().unwrap()[0].txid, id('a'));
    assert_eq!(fake.snapshot("").unwrap().spendable_sats, 18_000);
}

// Esplora names both parts of every coin. A server that leaves one out still gives a history, and the coins it names count.
#[test]
fn an_input_the_history_does_not_fully_name_costs_neither_the_rows_nor_the_other_inputs_coin() {
    let whole = spent_at(&id('1'), 0, &addr(Chain::External, 0), 10_000);
    for (from, to) in [
        (r#""vout":0,"#, ""),
        (r#""vout":0"#, r#""vout":null"#),
        (r#""vout":0"#, r#""vout":"0""#),
        (r#""vout":0"#, r#""vout":-1"#),
        (r#""vout":0"#, r#""vout":4294967296"#),
        (r#""txid":"#, r#""was":"#),
        (r#""txid":"1"#, r#""txid":"x"#),
    ] {
        let partial = whole.replacen(from, to, 1);
        assert_ne!(partial, whole);
        let mut fake = holding(&[10_000, 8_000]);
        let named = spent_at(&id('2'), 0, &addr(Chain::External, 1), 8_000);
        let row = tx_json(
            'c',
            &[partial.clone(), named],
            &[txo(SOMEONE, 17_000)],
            MEMPOOL,
        );
        list_row(&mut fake, &[addr(Chain::External, 0)], &row);
        assert_eq!(fake.history().unwrap()[0].txid, id('c'), "{partial}");
        assert_eq!(
            fake.snapshot("").unwrap().spendable_sats,
            10_000,
            "{partial}"
        );
    }
}

// After a restart the history may be all the app knows of a payment, and its bump or cancel must still spend its coins.
#[test]
fn a_fee_bump_and_a_cancel_of_a_payment_the_history_lists_are_the_ones_made_without_it() {
    for amount in [Exact(15_000), All] {
        let untouched = holding(&[10_000, 8_000]);
        let earlier = untouched.sent(SOMEONE, amount, 1).unwrap().tx;
        for kind in [Replacement::FeeBump, Replacement::Cancel] {
            let mut fake = holding(&[10_000, 8_000]);
            list(&mut fake, &earlier, MEMPOOL);
            seen(&fake, &earlier);
            assert_eq!(fake.snapshot("").unwrap().spendable_sats, 0);
            let next = fake.replace(&earlier, 3, kind).unwrap();
            assert_eq!(next, untouched.replace(&earlier, 3, kind).unwrap());
        }
    }
}

// The bump added a coin. A history that lags lists the payment it replaced, and then neither payment's coin is free.
#[test]
fn a_history_that_still_lists_a_replaced_payment_frees_no_coin_of_its_replacement() {
    let mut fake = holding(&[10_000, 50_000, 7_000]);
    fake.utxos.insert(addr(Chain::External, 1), "[]".into());
    let (earlier, _) = fake.send_all_at(SOMEONE, 1).unwrap();
    assert_eq!(coins(&earlier), [received(0), received(2)]);
    list(&mut fake, &earlier, MEMPOOL);
    fake.fund(&addr(Chain::External, 1), 50_000, '2');
    let (bump, _) = fake.replace(&earlier, 9, Replacement::FeeBump).unwrap();
    assert_eq!(coins(&bump), [received(0), received(1), received(2)]);
    sent(&fake, &bump);
    seen(&fake, &earlier);
    assert_eq!(fake.snapshot("").unwrap().spendable_sats, 0);
}

#[test]
fn a_payment_sent_while_the_clock_was_ahead_holds_its_coins_for_an_hour_of_the_right_clock() {
    let ahead = 30 * 24 * HOUR;
    let folder = Folder::new("spent-clock");
    for restarts in [false, true] {
        let mut fake = holding(&[10_000]);
        fake.store.use_dir(folder.0.clone());
        fake.tick(ahead);
        sent(&fake, &fake.send(SOMEONE, 5_000, 2).unwrap());
        *fake.now.lock().unwrap() -= ahead;
        if restarts {
            restart(&mut fake, &folder);
        }
        assert_eq!(fake.snapshot("").unwrap().spendable_sats, 0);
        fake.tick(HOUR - SECOND);
        assert_eq!(fake.snapshot("").unwrap().spendable_sats, 0);
        fake.tick(SECOND);
        assert_eq!(fake.snapshot("").unwrap().spendable_sats, 10_000);
    }
}

#[test]
fn a_payment_after_a_forget_is_known_after_a_restart() {
    let folder = Folder::new("spent-forget");
    let mut fake = holding(&[10_000, 8_000]);
    fake.store.use_dir(folder.0.clone());
    sent(&fake, &fake.send(SOMEONE, 5_000, 2).unwrap());
    fake.store.forget();
    assert!(folder.files().is_empty(), "{:?}", folder.files());
    let second = fake.send(SOMEONE, 5_000, 2).unwrap();
    assert_eq!(coins(&second), [received(1)]);
    sent(&fake, &second);
    restart(&mut fake, &folder);
    assert_eq!(fake.snapshot("").unwrap().spendable_sats, 0);
}

// The app names another folder when the user switches the network, and the choice it starts with is the last one made.
#[test]
fn a_switch_to_another_networks_folder_and_back_frees_no_coin_just_spent() {
    let (test, main) = (Folder::new("spent-test"), Folder::new("spent-main"));
    let mut fake = holding(&[10_000, 8_000, 6_000]);
    fake.store.use_dir(test.0.clone());
    sent(&fake, &fake.send(SOMEONE, 5_000, 2).unwrap());
    let posting = fake.send(SOMEONE, 5_000, 2).unwrap();
    fake.store.use_dir(main.0.clone());
    sent(&fake, &posting);
    assert_eq!(fake.snapshot("").unwrap().spendable_sats, 6_000);
    restart(&mut fake, &main);
    assert_eq!(fake.snapshot("").unwrap().spendable_sats, 6_000);
    fake.store.use_dir(test.0.clone());
    assert_eq!(fake.snapshot("").unwrap().spendable_sats, 6_000);
}

// The payment was posted again while the other folder was named, so the first folder's file has its older time.
#[test]
fn a_folder_named_again_does_not_take_back_the_later_time_of_a_coin() {
    let now = Fake::new().now();
    let (test, main) = (Folder::new("spent-again"), Folder::new("spent-between"));
    let store = ScanStore::default();
    store.use_dir(test.0.clone());
    store.record_spent([received(0)], now);
    store.use_dir(main.0.clone());
    store.record_spent([received(0)], now + HOUR / 2);
    store.use_dir(test.0.clone());
    assert_eq!(store.spent(now + HOUR), [received(0)].into());
}

/// The coins the folder names to an app that starts at `now`.
fn kept(folder: &Folder, now: SystemTime) -> HashSet<OutPoint> {
    let store = ScanStore::default();
    store.use_dir(folder.0.clone());
    store.spent(now)
}

fn spent_file(folder: &Folder) -> PathBuf {
    folder.0.join("spent.json")
}

// The user approved this file on 23 Dec 2026 knowing that it names txids. Anything more in it, such as an address, an amount
// or which wallet paid, needs their word again.
#[test]
fn the_spent_file_holds_nothing_but_coins_and_times() {
    let folder = Folder::new("spent-private");
    let mut fake = holding(&[10_000, 8_000]);
    fake.store.use_dir(folder.0.clone());
    let seconds = |fake: &Fake| fake.now().duration_since(UNIX_EPOCH).unwrap().as_secs();
    let sent_at = seconds(&fake);
    sent(&fake, &fake.send(SOMEONE, 5_000, 2).unwrap());
    fake.tick(120 * SECOND);
    let listed = fake.send(SOMEONE, 5_000, 2).unwrap();
    list(&mut fake, &listed, MEMPOOL);
    seen(&fake, &listed);
    let text = fs::read_to_string(spent_file(&folder)).unwrap();
    let file: Value = serde_json::from_str(&text).unwrap();
    let (first, second) = (received(0).to_string(), received(1).to_string());
    let coins = serde_json::json!({first: sent_at, second: seconds(&fake)});
    assert_eq!(file, serde_json::json!({"version": 1, "spent": coins}));
}

#[test]
fn a_spent_file_no_build_of_this_format_wrote_names_no_coin_and_the_next_payment_replaces_it() {
    let now = Fake::new().now();
    let folder = Folder::new("spent-damaged");
    let store = ScanStore::default();
    store.use_dir(folder.0.clone());
    store.record_spent([received(0)], now);
    assert_eq!(kept(&folder, now), [received(0)].into());
    let good = fs::read_to_string(spent_file(&folder)).unwrap();
    let edited = |from: &str, to: &str| {
        let edited = good.replacen(from, to, 1);
        assert_ne!(edited, good, "{from}");
        edited.into_bytes()
    };
    let seconds = now
        .duration_since(UNIX_EPOCH)
        .unwrap()
        .as_secs()
        .to_string();
    let mut damaged: Vec<Vec<u8>> = (0..good.len())
        .map(|end| good.as_bytes()[..end].to_vec())
        .collect();
    damaged.extend([
        edited(r#""version":1"#, r#""version":2"#),
        edited(r#""version":1"#, r#""version":"1""#),
        edited(r#""version":1"#, r#""format":1"#),
        edited(":0\"", ":x\""),
        edited(":0\"", "\""),
        edited(":0\"", ":4294967296\""),
        edited(&seconds, "-1"),
        edited(&seconds, "null"),
        edited(&seconds, &u64::MAX.to_string()),
        b"null".to_vec(),
        b"[]".to_vec(),
        br#"{"version":1,"spent":[]}"#.to_vec(),
        vec![0xff; 1_000],
        vec![b'['; 10_000_000],
    ]);
    for text in damaged {
        let start: String = String::from_utf8_lossy(&text).chars().take(120).collect();
        fs::write(spent_file(&folder), &text).unwrap();
        let store = ScanStore::default();
        store.use_dir(folder.0.clone());
        assert!(store.spent(now).is_empty(), "{start}");
        store.record_spent([received(1)], now);
        assert_eq!(kept(&folder, now), [received(1)].into(), "{start}");
    }
}

#[test]
fn a_coin_whose_hour_is_over_leaves_the_file_at_the_next_read() {
    let now = Fake::new().now();
    let folder = Folder::new("spent-expired");
    let store = ScanStore::default();
    store.use_dir(folder.0.clone());
    store.record_spent([received(0)], now);
    store.record_spent([received(1)], now + SECOND);
    let named = |coin: OutPoint| {
        let text = fs::read_to_string(spent_file(&folder)).unwrap();
        text.contains(&coin.txid.to_string())
    };
    assert!(named(received(0)) && named(received(1)));
    store.spent(now + HOUR);
    assert!(!named(received(0)) && named(received(1)));
    assert!(kept(&folder, now + HOUR + SECOND).is_empty());
    assert!(!named(received(1)));
}

// A sync holds its wallet's lock while it asks for the spent coins and saves its scan. A deadlock fails at the timeout.
#[test]
fn payments_and_reads_at_once_all_end_and_every_coin_is_kept() {
    let folder = Folder::new("spent-threads");
    let fake = Arc::new(holding(&[10_000, 8_000]));
    fake.store.use_dir(folder.0.clone());
    let now = fake.now();
    let coin = |thread: usize, n: u32| OutPoint::new(received(thread).txid, 1 + n);
    let (ended, all) = std::sync::mpsc::channel();
    for thread in 0..4 {
        let (fake, ended, dir) = (fake.clone(), ended.clone(), folder.0.clone());
        std::thread::spawn(move || {
            for n in 0..50 {
                fake.store.record_spent([coin(thread, n)], now);
                match thread {
                    0 => drop(fake.snapshot("").unwrap()),
                    1 => drop(fake.history().unwrap()),
                    2 => fake.store.mark_paid(),
                    _ => fake.store.use_dir(dir.clone()),
                }
                assert!(fake.store.spent(now).contains(&coin(thread, n)));
            }
            ended.send(()).unwrap();
        });
    }
    for _ in 0..4 {
        all.recv_timeout(Duration::from_secs(60))
            .expect("a thread is stuck");
    }
    let every: HashSet<OutPoint> = (0..4)
        .flat_map(|t| (0..50).map(move |n| coin(t, n)))
        .collect();
    assert_eq!(fake.store.spent(now), every);
    assert_eq!(kept(&folder, now), every);
}

// Each writes the whole file, so the one that writes last must hold the other's coin.
#[test]
fn two_payments_that_end_at_once_are_both_known_after_a_restart() {
    let folder = Folder::new("spent-both");
    let now = Fake::new().now();
    for round in 0..200 {
        let store = ScanStore::default();
        store.use_dir(folder.0.clone());
        let coin = |payment| OutPoint::new(received(payment).txid, round);
        let start = std::sync::Barrier::new(2);
        std::thread::scope(|scope| {
            for payment in 0..2 {
                let (store, start) = (&store, &start);
                scope.spawn(move || {
                    start.wait();
                    store.record_spent([coin(payment)], now);
                });
            }
        });
        let kept = kept(&folder, now);
        assert!(
            kept.contains(&coin(0)) && kept.contains(&coin(1)),
            "{round}"
        );
        store.forget();
    }
}
