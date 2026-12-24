//! A payment can land while a sync asks one address after another, so its answers can come from before and after it.
//! These run whole syncs on `World`, whose payments land at a chosen answer, and check each balance a screen may show
//! against what the wallet truly held.

use super::*;
use crate::script::tests::{WithMulti, at as described_at, fund_multi, one_key, two_of_three};
use bitcoin::hashes::Hash;

/// What one address holds, and whether a block or the mempool has a transaction of it.
#[derive(Clone, Default)]
struct Held {
    coins: Vec<(Txid, u64)>,
    confirmed: bool,
    pending: bool,
}

/// A source whose answers are counted, one per address asked. Payment k reaches its index at answer `lands[k]`, and it never
/// goes back in time.
struct World {
    fake: Fake,
    /// What the addresses hold after each payment, the first entry before any.
    after: Vec<HashMap<Address, Held>>,
    lands: Vec<usize>,
    answers: Cell<usize>,
    /// The answer that fails, with its text. It fails once, with the rest of its batch.
    fails: RefCell<Option<(usize, &'static str)>>,
    /// The answer at which the app forgets every scan.
    forgets: Option<usize>,
    /// From this answer on the host calls every address unused.
    lies: Cell<Option<usize>>,
    /// Whether an honest host is there to skip to.
    honest_host: Cell<bool>,
    /// The version a replica answers from instead of the newest, by answer and newest version.
    replica: Option<Box<dyn Fn(usize, usize) -> usize>>,
}

impl World {
    /// Each address of `held` holds one confirmed coin, which `Fake` or `MULTI` proves.
    fn new(held: &[(&Address, u64)]) -> Self {
        let mut fake = Fake::new();
        let mut first = HashMap::new();
        for (i, (address, sats)) in held.iter().enumerate() {
            if address.script_pubkey().is_p2wsh() {
                fund_multi(&mut fake, address, *sats, '1');
            } else {
                fake.touch(&address.to_string());
            }
            let coin = (Txid::from_byte_array([i as u8 + 1; 32]), *sats);
            first.insert(
                (*address).clone(),
                Held {
                    coins: vec![coin],
                    confirmed: true,
                    pending: false,
                },
            );
        }
        World {
            fake,
            after: vec![first],
            lands: Vec::new(),
            answers: Cell::new(0),
            fails: RefCell::new(None),
            forgets: None,
            lies: Cell::new(None),
            honest_host: Cell::new(false),
            replica: None,
        }
    }

    /// Every coin so far is still in the mempool, so no sync stops to prove one, for runs by the ten thousand.
    fn unconfirmed(mut self) -> Self {
        for held in self.after.iter_mut().flat_map(HashMap::values_mut) {
            (held.confirmed, held.pending) = (false, true);
        }
        self
    }

    /// Each of `addresses` was paid in a block and emptied again.
    fn emptied(mut self, addresses: &[&Address]) -> Self {
        for address in addresses {
            self.fake.touch(&address.to_string());
            let held = Held {
                confirmed: true,
                ..Held::default()
            };
            self.after[0].insert((*address).clone(), held);
        }
        self
    }

    /// The next payment: it spends every coin of `from` and pays `to`, and lands at answer `lands`.
    fn pay(&mut self, from: &[&Address], to: &[(&Address, u64)], lands: usize) {
        let mut next = self.after.last().unwrap().clone();
        let txid = Txid::from_byte_array([100 + self.lands.len() as u8; 32]);
        for address in from {
            let held = next.get_mut(*address).expect("a funded address");
            assert!(!held.coins.is_empty(), "nothing to spend at {address}");
            held.coins.clear();
            held.pending = true;
        }
        for (address, sats) in to {
            let held = next.entry((*address).clone()).or_default();
            held.coins.push((txid, *sats));
            held.pending = true;
        }
        self.after.push(next);
        self.lands.push(lands);
    }

    fn version(&self, answer: usize) -> usize {
        self.lands.iter().filter(|&&at| at <= answer).count()
    }

    /// What the wallet held in all after `version` payments.
    fn truth(&self, version: usize) -> u64 {
        self.after[version]
            .values()
            .flat_map(|held| held.coins.iter().map(|(_, sats)| sats))
            .sum()
    }

    /// Whether the wallet held `sats` in all at some moment between answers `from` and `to`.
    fn held_between(&self, sats: u64, from: usize, to: usize) -> bool {
        (self.version(from)..=self.version(to)).any(|version| self.truth(version) == sats)
    }

    fn each<T>(
        &self,
        addresses: &[&Address],
        read: impl Fn(&Held) -> T,
    ) -> Result<Vec<T>, MobileSignerError> {
        let mut answers = Vec::new();
        for address in addresses {
            let n = self.answers.replace(self.answers.get() + 1);
            if self.forgets == Some(n) {
                self.fake.store.forget();
            }
            let failed = self.fails.borrow().is_some_and(|(at, _)| at <= n);
            if failed {
                let (_, text) = self.fails.take().unwrap();
                if text == TIMED_OUT {
                    self.fake.store.mark_stale();
                }
                return Err(MobileSignerError::InvalidPsbtJson(text.into()));
            }
            let newest = self.version(n);
            let version = self.replica.as_ref().map_or(newest, |r| r(n, newest));
            let held = match self.lies.get().is_some_and(|from| from <= n) {
                true => None,
                false => self.after[version].get(*address),
            };
            answers.push(read(held.unwrap_or(&Held::default())));
        }
        Ok(answers)
    }

    /// The batch that holds answer `at` fails once with `why`.
    fn cut_short_at(&self, at: usize, why: &'static str) {
        *self.fails.borrow_mut() = Some((at, why));
    }

    /// The next sync is no longer inside the share window of the last one.
    fn later(&self) {
        self.fake.tick(SHARE_TTL);
    }

    fn read(&self, how: How) -> Result<(HotScan, u64), MobileSignerError> {
        let clock = || self.fake.now();
        let store = &self.fake.store;
        let net = KeyNetwork::Test;
        let whole = |s: HotWalletSnapshot| (s.scan, s.balance_sats);
        let part = |b: WalletBalance| (b.scan, b.balance_sats);
        match how {
            How::Phone => self.snapshot().map(whole),
            How::Described => described_balance(
                self,
                &one_key(AddressType::NativeSegwit),
                net,
                &clock,
                store,
            )
            .map(part),
            How::Several => described_balance(self, &two_of_three(), net, &clock, store).map(part),
            How::SeveralSnapshot => {
                described_snapshot(self, &two_of_three(), net, &clock, store).map(whole)
            }
        }
    }

    fn snapshot(&self) -> Result<HotWalletSnapshot, MobileSignerError> {
        snapshot_from(
            self,
            &abandon_about(),
            "",
            KeyNetwork::Test,
            AddressType::NativeSegwit,
            &|| self.fake.now(),
            &self.fake.store,
        )
    }

    /// This app posts a payment and the host answers `answer`.
    fn post(&self, answer: &str) {
        let sent = broadcast_via(self, answer, "txid", &|| self.fake.now(), &self.fake.store);
        assert_eq!(sent.is_ok(), answer == SENT);
    }

    /// One sync of the phone wallet with no key derived, for runs by the thousand.
    fn sync(&self) -> Result<(ScanStatus, u64), MobileSignerError> {
        let synced = sync_scan(
            self,
            &*DERIVED,
            Anchor::Testnet4,
            &|| self.fake.now(),
            &self.fake.store,
        )?;
        let sats = held(&synced.scan.chains, &synced.balances)?;
        Ok((synced.status, sats))
    }
}

impl ChainSource for World {
    fn summaries(&self, addresses: &[&Address]) -> Result<Vec<Summary>, MobileSignerError> {
        self.each(addresses, |held| Summary {
            used: held.confirmed || held.pending,
            confirmed: held.confirmed,
            pending: held.pending,
            balance: held.coins.iter().map(|(_, sats)| sats).sum(),
        })
    }
    fn utxos(&self, addresses: &[&Address]) -> Result<Vec<Vec<Utxo>>, MobileSignerError> {
        self.each(addresses, |held| {
            held.coins
                .iter()
                .map(|&(txid, value)| Utxo {
                    txid,
                    vout: 0,
                    value,
                    confirmed: txid.to_byte_array()[0] < 100,
                })
                .collect()
        })
    }
    fn spends_from(&self, txids: &[Txid]) -> Result<Vec<Vec<String>>, MobileSignerError> {
        Ok(vec![vec![addr(Chain::External, 0)]; txids.len()])
    }
    fn history(
        &self,
        addresses: &[&Address],
    ) -> Result<(Vec<Vec<TxView>>, u64), MobileSignerError> {
        EsploraSource(&WithMulti(&self.fake)).history(addresses)
    }
    fn tx(&self, _: &Txid) -> Result<Option<(TxView, u64)>, MobileSignerError> {
        unreachable!("a sync reads no detail")
    }
    fn best_blocks(&self, heights: &[u64]) -> Result<Vec<Option<BlockHash>>, MobileSignerError> {
        EsploraSource(&WithMulti(&self.fake)).best_blocks(heights)
    }
    /// `answer` is `UNCLEAR`, `REFUSED`, or a payment the host takes: `SENT`, or a transaction's hex, whose coins the app
    /// then knows as spent. The payment itself lands by `lands`.
    fn broadcast(&self, answer: &str, txid: &str) -> Result<String, MobileSignerError> {
        match answer {
            UNCLEAR => Err(MobileSignerError::BroadcastUnknown("no answer".into())),
            REFUSED => Err(MobileSignerError::InvalidPsbtJson("refused".into())),
            _ => Ok(txid.into()),
        }
    }
    fn fee_tiers(&self) -> Option<FeeTiers> {
        None
    }
    fn raw_tx(&self, txid: &Txid) -> Result<Transaction, NotProven> {
        EsploraSource(&WithMulti(&self.fake)).raw_tx(txid)
    }
    fn merkle_branch(&self, txid: &Txid) -> Result<MerkleBranch, NotProven> {
        EsploraSource(&WithMulti(&self.fake)).merkle_branch(txid)
    }
    fn header(&self, hash: &BlockHash) -> Result<bitcoin::block::Header, NotProven> {
        EsploraSource(&WithMulti(&self.fake)).header(hash)
    }
    fn skip_host(&self) -> bool {
        self.lies.set(None);
        self.honest_host.replace(false)
    }
    fn operator(&self) -> Result<Operator, MobileSignerError> {
        Ok(Operator::Blockstream)
    }
}

/// What the host answers a payment this app posts.
const SENT: &str = "sent";
const UNCLEAR: &str = "unclear";
const REFUSED: &str = "refused";

/// The app's reads that show a balance.
#[derive(Clone, Copy, Debug)]
enum How {
    /// `hot_wallet_snapshot`.
    Phone,
    /// `wallet_balance` of a one-key wallet the book describes.
    Described,
    /// `wallet_balance` of a 2-of-3.
    Several,
    /// `wallet_snapshot` of a 2-of-3.
    SeveralSnapshot,
}

const EVERY_READ: [How; 4] = [
    How::Phone,
    How::Described,
    How::Several,
    How::SeveralSnapshot,
];

impl How {
    fn address(self, chain: Chain, index: u32) -> Address {
        match self {
            How::Phone | How::Described => own(chain, index).address,
            How::Several | How::SeveralSnapshot => described_at(&two_of_three(), chain, index),
        }
    }
}

/// The phone wallet's addresses, derived once.
struct Derived([Vec<Address>; 2]);

static DERIVED: LazyLock<Derived> = LazyLock::new(|| {
    let account = Account::new(
        &abandon_about(),
        "",
        Network::Testnet4,
        AddressType::NativeSegwit,
    )
    .unwrap();
    Derived([Chain::External, Chain::Internal].map(|chain| {
        (0..130)
            .map(|index| account.key(chain, index).unwrap().address)
            .collect()
    }))
});

impl AddressSource for Derived {
    fn address(&self, chain: Chain, index: u32) -> Result<Address, MobileSignerError> {
        Ok(self.0[chain as usize][index as usize].clone())
    }
    fn id(&self) -> WalletId {
        [7; 32]
    }
}

fn receive(index: usize) -> &'static Address {
    &DERIVED.0[0][index]
}

fn change(index: usize) -> &'static Address {
    &DERIVED.0[1][index]
}

const LIMITED: &str =
    "esplora get: https://blockstream.info/testnet4/api: HTTP status 429, limited for 60 s more";
/// A read that loses the host, which marks every scan stale.
const TIMED_OUT: &str = "esplora get: timed out";
const OUTAGE: &str = "esplora get: HTTP status 503, gave up after 3 attempts";

// Issue #139, as the POCO showed it on 23 Dec 2026: 7,847 sats, which is the 2,847 of change and the 5,000 just spent.
#[test]
fn a_payment_that_lands_after_the_spent_address_answered_is_not_counted_twice() {
    for how in EVERY_READ {
        let (spent, back) = (
            how.address(Chain::External, 0),
            how.address(Chain::Internal, 0),
        );
        let mut world = World::new(&[(&spent, 5_000)]);
        assert_eq!(world.read(how).unwrap(), (HotScan::Complete, 5_000));
        world.later();
        world.pay(&[&spent], &[(&back, 2_847)], world.answers.get() + 1);
        assert_eq!(
            world.read(how).unwrap(),
            (HotScan::Complete, 2_847),
            "{how:?}"
        );
    }
}

// The other direction: a coin on a change address pays this wallet's next receive address, whose answer came first.
#[test]
fn a_payment_to_the_wallets_own_receive_address_during_a_sync_is_not_left_out() {
    for how in EVERY_READ {
        let (kept, next, from) = (
            how.address(Chain::External, 0),
            how.address(Chain::External, 1),
            how.address(Chain::Internal, 0),
        );
        let mut world = World::new(&[(&kept, 5_000), (&from, 4_000)]);
        assert_eq!(world.read(how).unwrap(), (HotScan::Complete, 9_000));
        world.later();
        world.pay(&[&from], &[(&next, 3_900)], world.answers.get() + 2);
        assert_eq!(
            world.read(how).unwrap(),
            (HotScan::Complete, 8_900),
            "{how:?}"
        );
    }
}

// 5,000 is what the last sync showed too, so a check of the totals alone would take this read.
#[test]
fn a_read_whose_total_alone_matches_the_last_one_is_made_again() {
    let mut world = World::new(&[(change(0), 5_000)]);
    assert_eq!(world.sync().unwrap(), (ScanStatus::Complete, 5_000));
    world.later();
    let start = world.answers.get();
    world.pay(&[], &[(receive(0), 5_000)], start);
    // Between the answers for the receive chain, 0 to 19 now that 0 is used, and those for the change chain.
    world.pay(&[change(0)], &[(receive(1), 2_900)], start + 20);
    assert_eq!(world.sync().unwrap(), (ScanStatus::Complete, 7_900));
}

/// The payments one step of a run can make, each from what the wallet holds then.
#[derive(Clone, Copy, Debug)]
enum Moves {
    /// A receive coin out, with change.
    Send,
    /// A change coin to the next receive address.
    ToSelf,
    /// A stranger pays the next receive address.
    Receive,
    /// A stranger pays an address that holds a coin already.
    Again,
    /// Every coin out, with no change.
    SendAll,
}

const EVERY_PAYMENT: [Moves; 5] = [
    Moves::Send,
    Moves::ToSelf,
    Moves::Receive,
    Moves::Again,
    Moves::SendAll,
];

impl World {
    fn next_unused(&self, chain: usize) -> &'static Address {
        let last = self.after.last().unwrap();
        DERIVED.0[chain]
            .iter()
            .find(|address| !last.contains_key(*address))
            .unwrap()
    }

    fn funded(&self, chain: usize) -> Option<(&'static Address, u64)> {
        let last = self.after.last().unwrap();
        DERIVED.0[chain].iter().find_map(|address| {
            let held = last.get(address)?;
            let sats: u64 = held.coins.iter().map(|(_, sats)| sats).sum();
            (sats > 0).then_some((address, sats))
        })
    }

    /// `payment` by what the wallet holds after the ones before it. False when it holds nothing to make it from.
    fn make(&mut self, payment: Moves, lands: usize) -> bool {
        // Every payment moves another amount, so no two states of the wallet hold the same coins or total.
        let odd = 13 * (self.lands.len() as u64 + 1);
        match payment {
            Moves::Send => match self.funded(0) {
                Some((from, sats)) => {
                    let to = self.next_unused(1);
                    self.pay(&[from], &[(to, sats / 2 - odd)], lands);
                }
                None => return false,
            },
            Moves::ToSelf => match self.funded(1) {
                Some((from, sats)) => {
                    let to = self.next_unused(0);
                    self.pay(&[from], &[(to, sats - odd)], lands);
                }
                None => return false,
            },
            Moves::Receive => {
                let to = self.next_unused(0);
                self.pay(&[], &[(to, 100_000 * odd)], lands);
            }
            Moves::Again => match self.funded(0) {
                Some((to, _)) => self.pay(&[], &[(to, 1_000 * odd)], lands),
                None => return false,
            },
            Moves::SendAll => {
                let funded: Vec<&Address> = DERIVED
                    .0
                    .iter()
                    .flatten()
                    .filter(|address| {
                        self.after
                            .last()
                            .unwrap()
                            .get(*address)
                            .is_some_and(|held| !held.coins.is_empty())
                    })
                    .collect();
                if funded.is_empty() {
                    return false;
                }
                self.pay(&funded, &[], lands);
            }
        }
        true
    }
}

/// How the sync under test begins.
#[derive(Clone, Copy, Debug, PartialEq)]
enum Start {
    /// The phone never read this wallet.
    Cold,
    /// A sync ended a while ago.
    Routine,
    /// A full pass is due.
    Full,
}

/// A wallet that holds 87,000 sats on three addresses, just before the sync `start` names.
fn wallet_of_three(start: Start) -> World {
    started(
        World::new(&[
            (receive(0), 50_000),
            (receive(1), 7_000),
            (change(0), 30_000),
        ]),
        start,
    )
}

/// `world`, which holds 87,000 sats, just before the sync `start` names.
fn started(world: World, start: Start) -> World {
    if start != Start::Cold {
        assert_eq!(world.sync().unwrap(), (ScanStatus::Complete, 87_000));
        world.later();
    }
    if start == Start::Full {
        world.fake.tick(PUBLIC_FULL_PASS);
    }
    world
}

/// `world`'s next sync, which must show nothing or a total the wallet held while it ran.
#[track_caller]
fn shows_a_true_balance(world: &World, case: &dyn std::fmt::Debug) -> ScanStatus {
    let from = world.answers.get();
    let (status, sats) = world.sync().unwrap();
    let to = world.answers.get() - 1;
    if status == ScanStatus::Complete {
        assert!(
            world.held_between(sats, from, to),
            "{case:?}: shows {sats}, which the wallet held at no moment of the sync"
        );
    }
    status
}

#[test]
fn one_payment_landing_at_any_answer_of_a_sync_leaves_a_true_balance_and_always_shows_one() {
    for start in [Start::Cold, Start::Routine, Start::Full] {
        for payment in EVERY_PAYMENT {
            for offset in 0..100 {
                let mut world = wallet_of_three(start);
                assert!(world.make(payment, world.answers.get() + offset));
                let case = (start, payment, offset);
                assert_eq!(
                    shows_a_true_balance(&world, &case),
                    ScanStatus::Complete,
                    "{case:?}"
                );
            }
        }
    }
}

/// The wallet `wallet_of_three` holds, with no proof to make, just before a routine sync or the one `start` names.
fn quick_wallet() -> World {
    quick_wallet_at(Start::Routine)
}

fn quick_wallet_at(start: Start) -> World {
    let held = [
        (receive(0), 50_000),
        (receive(1), 7_000),
        (change(0), 30_000),
    ];
    started(World::new(&held).unconfirmed(), start)
}

#[test]
fn two_payments_landing_at_any_two_answers_of_a_sync_leave_a_true_balance() {
    std::thread::scope(|scope| {
        for first in EVERY_PAYMENT {
            scope.spawn(move || {
                for second in EVERY_PAYMENT {
                    for a in 0..32 {
                        for b in a..32 {
                            let mut world = quick_wallet();
                            let now = world.answers.get();
                            world.make(first, now + a);
                            world.make(second, now + b);
                            shows_a_true_balance(&world, &(first, second, a, b));
                        }
                    }
                }
            });
        }
    });
}

// Up to five payments over several syncs, some of them cut short. A round a request limit or an outage cut short goes on in
// the next sync, so its total may be one the wallet held when that round began.
#[test]
fn random_payments_and_cut_short_syncs_leave_a_true_balance() {
    let mut shown = 0;
    for seed in 1..=2_000u64 {
        let mut random = xorshift(seed.wrapping_mul(0x9e37_79b9_7f4a_7c15));
        let start = [Start::Cold, Start::Routine, Start::Full][random(3) as usize];
        let mut world = wallet_of_three(start);
        let mut at = world.answers.get();
        for _ in 0..=random(5) {
            at += random(30) as usize;
            world.make(EVERY_PAYMENT[random(5) as usize], at);
        }
        let mut round = world.answers.get();
        let mut in_progress = false;
        for _ in 0..6 {
            if random(3) == 0 {
                let text = [LIMITED, TIMED_OUT, OUTAGE][random(3) as usize];
                let at = world.answers.get() + random(40) as usize;
                world.cut_short_at(at, text);
            }
            let result = world.sync();
            let to = world.answers.get() - 1;
            in_progress = !matches!(result, Ok((ScanStatus::Complete, _)));
            if let Ok((ScanStatus::Complete, sats)) = result {
                assert!(
                    world.held_between(sats, round, to),
                    "seed {seed}: shows {sats}"
                );
                shown += 1;
                round = world.answers.get();
            }
            world.later();
        }
        // A round still in progress may end on a balance from since it began. The sync after it, or this one when there is
        // none, shows the newest.
        world.fails.take();
        let mut since = world.version(round)..=world.lands.len();
        world.lands.iter_mut().for_each(|at| *at = 0);
        if in_progress {
            let (status, sats) = world.sync().unwrap();
            assert_eq!(status, ScanStatus::Complete, "seed {seed}");
            assert!(
                since.any(|version| world.truth(version) == sats),
                "seed {seed}: shows {sats} at the end"
            );
            world.later();
        }
        assert_eq!(
            world.sync().unwrap(),
            (ScanStatus::Complete, world.truth(world.lands.len())),
            "seed {seed}: once nothing moves the next sync shows the balance"
        );
    }
    assert!(shown > 6_000, "only {shown} syncs showed a balance");
}

// Two sends in a row, whose change goes to change 1 and 2. The answer for change 1 comes from before both and the one for
// change 2 from after them, so change 1 is an unused address below a used one.
#[test]
fn change_whose_address_answered_before_a_later_change_address_is_found_by_the_same_sync() {
    let mut world = quick_wallet();
    let now = world.answers.get();
    // Answers 0 to 6 are receive 0 to 6, then change 0, 1 and 2.
    world.make(Moves::Send, now + 9);
    world.make(Moves::Send, now + 9);
    let holds = world.truth(2);
    assert_eq!(world.sync().unwrap(), (ScanStatus::Complete, holds));
}

// Change 0 pays receive 2, whose answer came just before, and by its next answer everything went out, so it reads 0 both times.
#[test]
fn an_address_paid_and_emptied_between_two_reads_makes_the_reads_differ() {
    let mut world = quick_wallet();
    let now = world.answers.get();
    world.make(Moves::ToSelf, now + 3);
    world.make(Moves::SendAll, now + 15);
    assert_eq!(world.sync().unwrap(), (ScanStatus::Complete, 0));
}

// The spent coin answered before the limit or the lost connection, its change after it.
#[test]
fn a_sync_cut_short_before_a_payment_and_gone_on_with_after_it_does_not_count_it_twice() {
    for why in [LIMITED, TIMED_OUT, OUTAGE] {
        let mut world = World::new(&[(receive(0), 5_000)]);
        assert_eq!(world.sync().unwrap(), (ScanStatus::Complete, 5_000));
        world.later();
        let start = world.answers.get();
        world.cut_short_at(start + 6, why);
        assert!(!matches!(world.sync(), Ok((ScanStatus::Complete, _))));
        world.later();
        world.pay(&[receive(0)], &[(change(0), 2_847)], world.answers.get());
        assert_eq!(
            world.sync().unwrap(),
            (ScanStatus::Complete, 2_847),
            "{why}"
        );
    }
}

/// `world`'s sync cut short at answer `cut` by `why`, and then `payment`, `offset` answers into the next sync.
fn cut_short_then(
    mut world: World,
    payment: Moves,
    cut: usize,
    why: &'static str,
    offset: usize,
) -> World {
    world.cut_short_at(world.answers.get() + cut, why);
    assert!(!matches!(world.sync(), Ok((ScanStatus::Complete, _))));
    world.later();
    assert!(world.make(payment, world.answers.get() + offset));
    world
}

// Sent, or with no clear answer: no answer from before this app's payment is in a balance shown after it.
#[test]
fn a_round_cut_short_before_this_apps_payment_is_started_over_after_it() {
    for (start, cuts, step) in [
        (Start::Routine, 13, 1),
        (Start::Cold, 40, 3),
        (Start::Full, 40, 3),
    ] {
        for payment in EVERY_PAYMENT {
            for cut in (0..cuts).step_by(step) {
                for offset in (0..20).step_by(step) {
                    for answer in [SENT, UNCLEAR] {
                        let world =
                            cut_short_then(quick_wallet_at(start), payment, cut, LIMITED, offset);
                        world.post(answer);
                        let case = (start, payment, cut, offset, answer);
                        assert_eq!(
                            shows_a_true_balance(&world, &case),
                            ScanStatus::Complete,
                            "{case:?}"
                        );
                    }
                }
            }
        }
    }
}

// The round goes on where it was cut short, so a wallet too large for one hour's requests completes on a phone that loses its
// connection now and then. Only this app's payment starts it over.
#[test]
fn a_round_goes_on_after_a_lost_host_or_a_refused_payment_and_starts_over_after_a_sent_or_unclear_one()
 {
    // Receive 0 to 6, which are answered, then change 0 to 5.
    let (rest, whole) = (6, 7 + 6);
    let lose_a_host = |world: &World| {
        let hosts = HostChoice::new(None);
        forget_host_if_unreachable(&classify(Err(timed_out())), &hosts, &|| {
            world.fake.store.mark_stale()
        });
    };
    type Event<'a> = &'a dyn Fn(&World);
    let cases: [(&str, Event, usize); 5] = [
        ("nothing", &|_| {}, rest),
        ("a lost host", &lose_a_host, rest),
        ("a refused payment", &|world| world.post(REFUSED), rest),
        ("a sent payment", &|world| world.post(SENT), whole),
        ("an unclear payment", &|world| world.post(UNCLEAR), whole),
    ];
    for why in [LIMITED, TIMED_OUT, OUTAGE] {
        for (name, event, asked) in &cases {
            let world = quick_wallet();
            world.cut_short_at(world.answers.get() + 8, why);
            assert!(!matches!(world.sync(), Ok((ScanStatus::Complete, _))));
            event(&world);
            world.later();
            let before = world.answers.get();
            assert_eq!(world.sync().unwrap(), (ScanStatus::Complete, 87_000));
            assert_eq!(world.answers.get() - before, *asked, "{name} after {why}");
        }
    }
}

// A sync shared inside ten seconds is over after a lost host and a payment, and not after a refused one.
#[test]
fn a_refused_payment_leaves_the_last_answer_shared_and_a_lost_host_does_not() {
    let world = quick_wallet();
    world.sync().unwrap();
    let asked = world.answers.get();
    world.post(REFUSED);
    world.sync().unwrap();
    assert_eq!(world.answers.get(), asked, "shared");
    world.fake.store.mark_stale();
    world.sync().unwrap();
    assert!(world.answers.get() > asked, "asked again");
}

// A payment the app did not make can land while a round waits for a host's limit to end. The round may still end on the balance
// from before it, which the wallet held when the round began, and the next sync shows the payment.
#[test]
fn a_round_gone_on_with_after_an_outside_payment_shows_a_balance_it_held_and_the_next_sync_the_new_one()
 {
    let mut older = 0;
    for payment in EVERY_PAYMENT {
        for why in [LIMITED, OUTAGE] {
            for cut in 0..13 {
                for offset in 0..20 {
                    let world = cut_short_then(quick_wallet(), payment, cut, why, offset);
                    let resumed = world.answers.get();
                    let (status, sats) = world.sync().unwrap();
                    let case = (payment, why, cut, offset);
                    assert_eq!(status, ScanStatus::Complete, "{case:?}");
                    assert!(
                        [world.truth(0), world.truth(1)].contains(&sats),
                        "{case:?}: shows {sats}"
                    );
                    let landed = world.version(world.answers.get() - 1);
                    assert!(world.version(resumed) == 0 || landed == 1);
                    older += usize::from(offset == 0 && sats == world.truth(0));
                    world.later();
                    if landed == 1 {
                        let now = (ScanStatus::Complete, world.truth(1));
                        assert_eq!(world.sync().unwrap(), now, "{case:?}");
                    }
                }
            }
        }
    }
    assert!(
        older > 0,
        "no round ended on the balance from before the payment"
    );
}

#[test]
fn balances_that_never_stop_changing_show_no_balance_until_they_do() {
    let mut world = World::new(&[(receive(0), 5_000)]);
    assert_eq!(world.sync().unwrap(), (ScanStatus::Complete, 5_000));
    world.later();
    let start = world.answers.get();
    for n in 0..150 {
        world.pay(&[], &[(receive(0), 1_000)], start + n);
    }
    let (status, _) = world.sync().unwrap();
    assert!(matches!(status, ScanStatus::Continuing(_)), "{status:?}");
    assert!(
        world.answers.get() - start <= 4 * 11,
        "the sync gives up after four reads"
    );
    world.later();
    world.lands.iter_mut().for_each(|at| *at = 0);
    assert_eq!(world.sync().unwrap(), (ScanStatus::Complete, 155_000));
}

// The first read is split by the payment, and the host lies in the second about a payment it shows.
#[test]
fn a_host_caught_lying_in_the_second_read_leaves_no_balance_or_the_next_hosts() {
    for honest_host in [false, true] {
        let mut world = World::new(&[(receive(0), 5_000)]);
        assert_eq!(world.sync().unwrap(), (ScanStatus::Complete, 5_000));
        world.later();
        let start = world.answers.get();
        world.pay(&[receive(0)], &[(change(0), 2_847)], start + 1);
        // The first read asks 6 receive and 5 change addresses, then 15 more once change 0 turns out used.
        world.lies.set(Some(start + 6 + 5 + 15));
        world.honest_host.set(honest_host);
        let (status, sats) = world.sync().unwrap();
        if honest_host {
            assert_eq!((status, sats), (ScanStatus::Complete, 2_847));
        } else {
            assert!(matches!(status, ScanStatus::Unverified(_)), "{status:?}");
        }
        world.later();
        assert_eq!(world.sync().unwrap(), (ScanStatus::Complete, 2_847));
    }
}

#[test]
fn the_first_sync_after_a_restart_does_not_count_a_payment_twice() {
    let folder = Folder::new("two-reads-restart");
    let mut world = World::new(&[(receive(0), 5_000)]);
    world.fake.store.use_dir(folder.0.clone());
    assert_eq!(world.sync().unwrap(), (ScanStatus::Complete, 5_000));
    world.fake.store = ScanStore::default();
    world.fake.store.use_dir(folder.0.clone());
    world.later();
    world.pay(
        &[receive(0)],
        &[(change(0), 2_847)],
        world.answers.get() + 1,
    );
    assert_eq!(world.sync().unwrap(), (ScanStatus::Complete, 2_847));
}

// The one coin is on a change address, and it pays a receive address whose answer came before it, so every balance read is 0.
#[test]
fn the_first_sync_after_a_restart_that_reads_only_zeros_from_used_addresses_reads_again() {
    let folder = Folder::new("two-reads-zeros");
    let mut world = World::new(&[(change(0), 5_000)]);
    world.fake.store.use_dir(folder.0.clone());
    assert_eq!(world.sync().unwrap(), (ScanStatus::Complete, 5_000));
    world.fake.store = ScanStore::default();
    world.fake.store.use_dir(folder.0.clone());
    let start = world.answers.get();
    world.pay(&[change(0)], &[(receive(0), 4_800)], start + 5);
    assert_eq!(world.sync().unwrap(), (ScanStatus::Complete, 4_800));
}

// Inside ten seconds a second call shares the first one's answer, right or `Continuing`, unless a payment went out.
#[test]
fn a_shared_answer_is_the_agreed_one_and_a_sent_payment_ends_the_sharing() {
    let mut world = World::new(&[(receive(0), 5_000)]);
    let start = world.answers.get();
    world.pay(&[receive(0)], &[(change(0), 2_847)], start + 1);
    let first = world.sync().unwrap();
    assert_eq!(first, (ScanStatus::Complete, 2_847));
    let asked = world.answers.get();
    world.pay(&[change(0)], &[(change(1), 1_000)], asked + 1);
    assert_eq!(world.sync().unwrap(), first);
    assert_eq!(world.answers.get(), asked, "shared");
    world.post(SENT);
    assert_eq!(world.sync().unwrap(), (ScanStatus::Complete, 1_000));
}

#[test]
fn a_payment_between_two_wallets_is_right_in_both() {
    let (phone, several) = (How::Phone, How::Several);
    let (from, back) = (
        phone.address(Chain::External, 0),
        phone.address(Chain::Internal, 0),
    );
    let to = several.address(Chain::External, 0);
    let mut world = World::new(&[(&from, 5_000), (&to, 5_000)]);
    assert_eq!(world.read(phone).unwrap(), (HotScan::Complete, 5_000));
    assert_eq!(world.read(several).unwrap(), (HotScan::Complete, 5_000));
    world.later();
    world.pay(
        &[&from],
        &[(&to, 2_000), (&back, 2_847)],
        world.answers.get() + 1,
    );
    assert_eq!(world.read(phone).unwrap(), (HotScan::Complete, 2_847));
    assert_eq!(world.read(several).unwrap(), (HotScan::Complete, 7_000));
}

#[test]
fn a_wallet_forgotten_during_the_second_read_still_answers_right_and_leaves_nothing_behind() {
    let folder = Folder::new("two-reads-forget");
    let mut world = World::new(&[(receive(0), 5_000)]);
    world.fake.store.use_dir(folder.0.clone());
    assert_eq!(world.sync().unwrap(), (ScanStatus::Complete, 5_000));
    world.later();
    let start = world.answers.get();
    world.pay(&[receive(0)], &[(change(0), 2_847)], start + 1);
    world.forgets = Some(start + 30);
    assert_eq!(world.sync().unwrap(), (ScanStatus::Complete, 2_847));
    assert!(folder.files().is_empty(), "{:?}", folder.files());
    world.forgets = None;
    let before = world.answers.get();
    assert_eq!(world.sync().unwrap(), (ScanStatus::Complete, 2_847));
    assert!(
        world.answers.get() - before >= 40,
        "found again from index 0"
    );
}

// A payment that lands between the sync and the coin lists leaves its coin out of the spendable figure, never in it twice.
#[test]
fn the_spendable_figure_never_counts_a_payments_money_twice() {
    for payment in EVERY_PAYMENT {
        for offset in 0..60 {
            let mut world = wallet_of_three(Start::Routine);
            assert!(world.make(payment, world.answers.get() + offset));
            let seen = world.snapshot().unwrap();
            let most = world.truth(0).max(world.truth(1));
            assert!(
                seen.spendable_sats <= most,
                "{payment:?} at {offset}: spendable {} of {most}",
                seen.spendable_sats
            );
        }
    }
}

// This app's own payment, sent to a host that shows it only at some later answer: during the next sync, after it, or after a
// restart (issues #139 and #143 at once). The balance is one the wallet held, and the coin just spent is never on offer.
#[test]
fn a_payment_sent_from_here_shows_a_true_balance_and_never_offers_its_coin_while_the_host_catches_up()
 {
    let (rest, kept) = (7_000 + 30_000, 24_987);
    for restarted in [false, true] {
        for offset in 0..60 {
            let case = format!("restarted {restarted}, lands at answer {offset}");
            let folder = Folder::new("two-reads-own-payment");
            let mut world = wallet_of_three(Start::Cold);
            world.fake.store.use_dir(folder.0.clone());
            assert_eq!(world.snapshot().unwrap().spendable_sats, 87_000, "{case}");
            world.later();
            let spent = world.after[0][receive(0)].coins[0].0;
            let payment = Transaction {
                version: bitcoin::transaction::Version::TWO,
                lock_time: bitcoin::absolute::LockTime::ZERO,
                input: vec![bitcoin::TxIn {
                    previous_output: OutPoint::new(spent, 0),
                    ..Default::default()
                }],
                output: Vec::new(),
            };
            let hex = serialize_hex(&payment);
            broadcast_via(
                &world,
                &hex,
                "txid",
                &|| world.fake.now(),
                &world.fake.store,
            )
            .unwrap();
            if restarted {
                world.fake.store = ScanStore::default();
                world.fake.store.use_dir(folder.0.clone());
            }
            let start = world.answers.get();
            world.pay(&[receive(0)], &[(change(1), kept)], start + offset);

            let seen = world.snapshot().unwrap();
            assert_eq!(seen.scan, HotScan::Complete, "{case}");
            assert!(
                world.held_between(seen.balance_sats, start, world.answers.get() - 1),
                "{case}: shows {}",
                seen.balance_sats
            );
            assert!(
                [rest, rest + kept].contains(&seen.spendable_sats),
                "{case}: offers {}",
                seen.spendable_sats
            );

            world.later();
            world.lands[0] = 0;
            let seen = world.snapshot().unwrap();
            assert_eq!(
                (seen.balance_sats, seen.spendable_sats),
                (rest + kept, rest + kept),
                "{case}: once the host caught up"
            );
        }
    }
}

// Replicas behind a load balancer can go back in time, so two reads may agree on a balance the wallet never held. The next sync
// after they caught up shows the right one.
#[test]
fn a_balance_read_from_replicas_that_lag_is_right_once_they_caught_up() {
    for seed in 1..=200u64 {
        let mut world = World::new(&[(receive(0), 5_000)]);
        world.sync().unwrap();
        world.later();
        world.pay(&[receive(0)], &[(change(0), 2_847)], world.answers.get());
        let random = RefCell::new(xorshift(seed.wrapping_mul(0x9e37_79b9_7f4a_7c15)));
        world.replica = Some(Box::new(move |_, newest| {
            newest - usize::from(random.borrow_mut()(2) == 0)
        }));
        world.sync().unwrap();
        world.replica = None;
        world.later();
        assert_eq!(world.sync().unwrap(), (ScanStatus::Complete, 2_847));
    }
}

// A routine sync asks each unused address below the last used one, so a payment there shows, and no emptied one.
#[test]
fn a_routine_sync_asks_the_unused_addresses_below_the_last_used_one_and_not_the_emptied_ones() {
    for (every, unused) in [(1, 0), (5, 80)] {
        let emptied: Vec<&Address> = (0..100).step_by(every).map(receive).collect();
        let world = World::new(&[(receive(100), 7_000)]).emptied(&emptied);
        assert_eq!(world.sync().unwrap(), (ScanStatus::Complete, 7_000));
        world.later();
        let before = world.answers.get();
        assert_eq!(world.sync().unwrap(), (ScanStatus::Complete, 7_000));
        assert_eq!(
            world.answers.get() - before,
            unused + 1 + 2 * LOOKAHEAD,
            "every {every}: the unused ones, receive 100 and the lookahead of each chain"
        );
    }
}

// A payment no block took can be dropped, and then the coins it spent are the wallet's again.
#[test]
fn a_dropped_payment_gives_its_coins_back_at_the_next_sync() {
    let mut world = World::new(&[(receive(0), 5_000), (receive(1), 7_000)]);
    assert_eq!(world.sync().unwrap(), (ScanStatus::Complete, 12_000));
    world.later();
    world.make(Moves::SendAll, 0);
    assert_eq!(world.sync().unwrap(), (ScanStatus::Complete, 0));
    world.later();
    world.replica = Some(Box::new(|_, _| 0));
    assert_eq!(world.sync().unwrap(), (ScanStatus::Complete, 12_000));
}
