//! Issue #143. A server that has not caught up with a payment still lists the coins it spent, and a second payment of one
//! of them at a higher fee replaces the first, whose recipient is then never paid. A `Fake` answers the same after a
//! payment as before it, so each test here runs on such a server unless it moves the Fake on itself.

use super::*;
use crate::hot_wallet::SendAmount::{All, Exact};
use crate::script::tests::{WithMulti, one_key, two_of_three};
use crate::spend::SpendReview;
use crate::spend::tests::{drafted_on, funded};
use bitcoin::Psbt;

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
