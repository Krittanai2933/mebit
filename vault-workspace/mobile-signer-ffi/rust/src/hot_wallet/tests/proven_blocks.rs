//! Issue #185. A guard against paying twice goes only on a block that is proven: six deep, or named by the node at its height. Every
//! other answer to that look leaves the row as the node told it and says that nobody proved it, and only another block there takes
//! the row's block away. Each test here reads the rows as the app does, for a phone wallet, a Jade's or Safe 7's and one of several keys.

use super::*;
use crate::chain::find_tx_tests::{read_from, serve};
use crate::script::tests::{WithMulti, at as address_at, fund_multi, one_key, two_of_three};
use std::sync::Arc;

/// The node's tip. The payment that proves the wallet's address used is at 100 or 101, so it needs no look.
const TOP: u64 = 110;
/// The block every row here names, and another one at its height.
const NAMED: &str = "00000000000000000000000000000000000000000000000000000000000000aa";
const OTHER: &str = "00000000000000000000000000000000000000000000000000000000000000bb";
const TIME: Option<u64> = Some(1_790_000_000);

/// What the node answers when it is asked for the block at one height.
#[derive(Clone, Copy, Debug, PartialEq)]
enum Look {
    Named,
    Other,
    Limit,
    ServerError,
    NotFound,
    Silent,
    /// Text that is no block id: a page, nothing, and an id that is cut short.
    Page,
    Empty,
    Short,
}

const EVERY_LOOK: [Look; 9] = [
    Look::Named,
    Look::Other,
    Look::Limit,
    Look::ServerError,
    Look::NotFound,
    Look::Silent,
    Look::Page,
    Look::Empty,
    Look::Short,
];

impl Look {
    /// The HTTP status and the body, or None for a node that says nothing.
    fn says(self) -> Option<(u16, &'static str)> {
        Some(match self {
            Look::Named => (200, NAMED),
            Look::Other => (200, OTHER),
            Look::Limit => (429, "Too Many Requests"),
            Look::ServerError => (500, "oops"),
            Look::NotFound => (404, "Block not found"),
            Look::Silent => return None,
            Look::Page => (200, "<html>Sign in</html>"),
            Look::Empty => (200, ""),
            Look::Short => (200, &NAMED[1..]),
        })
    }
}

#[derive(Clone, Copy, Debug, PartialEq)]
enum Whose {
    Phone,
    Device,
    SeveralKeys,
}

const EVERY_WALLET: [Whose; 3] = [Whose::Phone, Whose::Device, Whose::SeveralKeys];

/// A payment out of the wallet: the digit its id repeats, its block's height and the id the node gives for that block.
type Paid = (char, u64, Option<&'static str>);

/// A node that lists `payments` for one wallet, and answers each look by `looks`. A look at any other height fails the test.
struct Node {
    whose: Whose,
    fake: Fake,
    looks: Mutex<HashMap<u64, Look>>,
}

impl Node {
    fn listing(whose: Whose, payments: &[Paid]) -> Self {
        let mut fake = Fake::new();
        fake.tip = TOP.to_string();
        let receive = match whose {
            Whose::Phone | Whose::Device => {
                let receive = addr(Chain::External, 0);
                fake.touch(&receive);
                fake.txs
                    .insert(receive.clone(), PROOF.pages[&receive].clone());
                receive
            }
            Whose::SeveralKeys => {
                let receive = address_at(&two_of_three(), Chain::External, 0);
                fund_multi(&mut fake, &receive, 10_000, '9');
                receive.to_string()
            }
        };
        let mut page = String::from("[");
        for (digit, height, block) in payments {
            let block = block.map_or(String::new(), |id| format!(r#","block_hash":"{id}""#));
            let status = format!(
                r#"{{"confirmed":true,"block_height":{height},"block_time":1790000000{block}}}"#
            );
            let tx = full_tx(
                *digit,
                &[spent(&receive, 10_000)],
                &[txo(SOMEONE, 9_000)],
                &status,
            );
            page.push_str(&tx);
            page.push(',');
            fake.parents.insert(id(*digit), tx);
        }
        page.push_str(&fake.txs[&receive][1..]);
        fake.txs.insert(receive, page);
        Node {
            whose,
            fake,
            looks: Mutex::default(),
        }
    }

    fn says(&self, height: u64, look: Look) {
        self.looks.lock().unwrap().insert(height, look);
    }

    fn looking(self, height: u64, look: Look) -> Self {
        self.says(height, look);
        self
    }

    fn rows_from(&self, source: &dyn ChainSource) -> Vec<HotTx> {
        let clock = || self.fake.now();
        let described = |descriptor: &str| {
            described_history(
                source,
                descriptor,
                KeyNetwork::Test,
                &clock,
                &self.fake.store,
            )
        };
        let mut rows = match self.whose {
            Whose::Phone => history_of(
                source,
                &abandon_about(),
                "",
                KeyNetwork::Test,
                AddressType::NativeSegwit,
                &clock,
                &self.fake.store,
            ),
            Whose::Device => described(&one_key(AddressType::NativeSegwit)),
            Whose::SeveralKeys => described(&two_of_three()),
        }
        .unwrap();
        let used = rows.pop().expect("the payment that proves the address");
        assert!(
            used.block_proven && used.confirmations >= 10,
            "{:?}: {used:?}",
            self.whose
        );
        rows
    }

    /// The wallet's rows but the last, which is the payment that proves its address used.
    fn rows(&self) -> Vec<HotTx> {
        self.rows_from(&EsploraSource(self))
    }

    fn detail_from(&self, source: &dyn ChainSource, digit: char) -> HotTxDetail {
        let (txid, store) = (id(digit), &self.fake.store);
        let described =
            |descriptor: &str| described_detail(source, descriptor, KeyNetwork::Test, &txid, store);
        match self.whose {
            Whose::Phone => detail_of(
                source,
                &abandon_about(),
                "",
                KeyNetwork::Test,
                AddressType::NativeSegwit,
                &txid,
                store,
            ),
            Whose::Device => described(&one_key(AddressType::NativeSegwit)),
            Whose::SeveralKeys => described(&two_of_three()),
        }
        .unwrap()
        .unwrap()
    }

    fn detail(&self, digit: char) -> HotTxDetail {
        self.detail_from(&EsploraSource(self), digit)
    }

    /// The paths that `read` asked for, in order, without the ones of a sync.
    fn asked<T>(&self, read: impl FnOnce(&Self) -> T) -> Vec<String> {
        let before = self.fake.requests();
        read(self);
        self.fake.calls.lock().unwrap()[before..]
            .iter()
            .map(|url| url.strip_prefix(ESPLORA_TESTNET4).unwrap().to_string())
            .collect()
    }

    /// What this node sends back for a request of `path`, or None when it says nothing.
    fn answers(&self, path: &str) -> Option<(u16, String)> {
        let path = path.split('?').next().unwrap();
        if let Some(height) = path.strip_prefix("/block-height/") {
            let look = self
                .looks
                .lock()
                .unwrap()
                .get(&height.parse().unwrap())
                .copied();
            let look = look.unwrap_or_else(|| panic!("nobody may ask for the block at {height}"));
            return look.says().map(|(status, body)| (status, body.into()));
        }
        Some(
            match WithMulti(&self.fake).get(&format!("{ESPLORA_TESTNET4}{path}")) {
                Ok(body) => (200, body),
                Err(e) if e.to_string().contains("status code 404") => (404, "not found".into()),
                Err(e) => panic!("{path}: {e}"),
            },
        )
    }
}

/// The node with no wire between, each failure worded as `classify` words it.
impl Transport for Node {
    fn canonical(&self) -> &'static str {
        ESPLORA_TESTNET4
    }

    fn get(&self, url: &str) -> Result<String, MobileSignerError> {
        let path = url.strip_prefix(ESPLORA_TESTNET4).unwrap();
        if path.starts_with("/block-height/") {
            self.fake.calls.lock().unwrap().push(url.into());
        }
        let refused = |why: String| {
            Err(MobileSignerError::InvalidPsbtJson(format!(
                "esplora get: {why}"
            )))
        };
        match self.answers(path) {
            None => refused(format!("{url}: Network Error: timed out reading response")),
            Some((200, body)) => Ok(body),
            Some((429, _)) => refused("HTTP status 429".into()),
            Some((status, _)) => refused(format!("{url}: status code {status}")),
        }
    }

    fn broadcast(&self, _: &str, _: &str) -> Result<String, MobileSignerError> {
        unreachable!("a test that only reads posts nothing")
    }
}

/// The row of the payment `digit` at `depth` as the node told it, or with no block for none.
fn told(digit: char, depth: u32) -> HotTx {
    let time = TIME.filter(|_| depth > 0);
    hot(&id(digit), -10_000, depth, time)
}

/// What a row `depth` blocks deep must say after `look`.
fn after(look: Look, digit: char, depth: u32) -> HotTx {
    match look {
        Look::Named => proven(told(digit, depth)),
        Look::Other => told(digit, 0),
        _ => told(digit, depth),
    }
}

#[test]
fn a_block_one_to_five_deep_is_proven_by_the_node_that_names_it_and_lost_by_another_one_there() {
    for whose in EVERY_WALLET {
        for depth in 1..=5 {
            let height = TOP + 1 - u64::from(depth);
            let node = Node::listing(whose, &[('1', height, Some(NAMED))]);
            for look in EVERY_LOOK {
                node.says(height, look);
                let want = after(look, '1', depth);
                let case = format!("{whose:?}, {depth} deep, {look:?}");
                assert_eq!(
                    node.rows(),
                    std::slice::from_ref(&want),
                    "the history, {case}"
                );
                let detail = node.detail('1');
                assert_eq!(detail.tx, want, "the detail, {case}");
                let block = (look != Look::Other).then_some(height);
                assert_eq!(detail.block_height, block, "the detail's block, {case}");
            }
        }
    }
}

// The same rows over a socket, read by the app's own transport with its retries, its limits and its words for each failure.
#[test]
fn over_real_http_the_apps_transport_reads_each_answer_to_a_look_the_same() {
    for whose in EVERY_WALLET {
        for look in EVERY_LOOK.into_iter().filter(|look| *look != Look::Silent) {
            let node =
                Arc::new(Node::listing(whose, &[('1', 109, Some(NAMED))]).looking(109, look));
            let want = after(look, '1', 2);
            // Each on a host of its own, because a 429 limits the host for a minute.
            for detail in [false, true] {
                let behind = node.clone();
                let (base, asked) = serve(Box::new(move |path| behind.answers(path)));
                let row = read_from(base, || {
                    let http = Http::new(KeyNetwork::Main, || {});
                    let source = EsploraSource(&http);
                    if detail {
                        return node.detail_from(&source, '1').tx;
                    }
                    let mut rows = node.rows_from(&source);
                    assert_eq!(rows.len(), 1, "{rows:?}");
                    rows.remove(0)
                });
                assert_eq!(row, want, "{whose:?}, {look:?}, detail {detail}");
                let asked = asked.lock().unwrap();
                let last = asked.last().unwrap();
                assert_eq!(
                    last, "/block-height/109",
                    "{whose:?}, {look:?}, detail {detail}"
                );
            }
        }
    }
}

// The node that has no answer for a look has one for the next read, or by then says that a reorg took the block.
#[test]
fn the_next_read_proves_the_block_or_loses_it_and_a_later_block_proves_the_payment_again() {
    for whose in EVERY_WALLET {
        for fails in EVERY_LOOK
            .into_iter()
            .filter(|look| !matches!(look, Look::Named | Look::Other))
        {
            let mut node = Node::listing(whose, &[('1', 109, Some(NAMED))]);
            for (look, want) in [
                (fails, told('1', 2)),
                (Look::Named, proven(told('1', 2))),
                (fails, told('1', 2)),
                (Look::Other, told('1', 0)),
            ] {
                node.says(109, look);
                assert_eq!(
                    node.rows(),
                    std::slice::from_ref(&want),
                    "{whose:?}, {fails:?}, {look:?}"
                );
                assert_eq!(node.detail('1').tx, want, "{whose:?}, {fails:?}, {look:?}");
            }
            // The next block took the payment, and the node names that one for it.
            node = Node::listing(whose, &[('1', 110, Some(OTHER))]).looking(110, Look::Other);
            assert_eq!(node.rows(), [proven(told('1', 1))], "{whose:?}");
        }
    }
}

#[test]
fn a_look_that_fails_leaves_five_deep_unproven_and_six_deep_needs_none() {
    for whose in EVERY_WALLET {
        let node = Node::listing(whose, &[('1', 106, Some(NAMED)), ('2', 105, Some(NAMED))])
            .looking(106, Look::ServerError);
        assert_eq!(
            node.rows(),
            [told('1', 5), proven(told('2', 6))],
            "{whose:?}"
        );
        assert_eq!(node.detail('1').tx, told('1', 5), "{whose:?}");
        assert_eq!(node.detail('2').tx, proven(told('2', 6)), "{whose:?}");
    }
}

// No look can speak for such a block, so none is made and the row stays the node's word.
#[test]
fn a_block_with_no_id_or_above_the_tip_is_never_proven_and_never_looked_at() {
    for whose in EVERY_WALLET {
        for (height, block, depth) in [
            (110, None, 1),
            (106, None, 5),
            (108, Some("not a block"), 3),
            (111, Some(NAMED), 1),
            (111, None, 1),
            (500, Some(NAMED), 1),
        ] {
            let node = Node::listing(whose, &[('1', height, block)]);
            let case = format!("{whose:?}, a block at {height} with {block:?}");
            assert_eq!(node.rows(), [told('1', depth)], "{case}");
            assert_eq!(node.detail('1').tx, told('1', depth), "{case}");
        }
        // Six deep it is believed with no id either, as it always was.
        let node = Node::listing(whose, &[('1', 105, None)]);
        assert_eq!(node.rows(), [proven(told('1', 6))], "{whose:?}");
        assert_eq!(node.detail('1').tx, proven(told('1', 6)), "{whose:?}");
    }
}

// The looks of one read stand or fall together, but a 404 is an answer of its own.
#[test]
fn a_look_that_fails_at_one_of_two_heights_proves_neither_and_a_404_only_not_its_own() {
    use Look::{Limit, Named, NotFound, Other, ServerError};
    for whose in EVERY_WALLET {
        for (low, high, rows) in [
            (Named, Named, [proven(told('1', 1)), proven(told('2', 4))]),
            (Named, ServerError, [told('1', 1), told('2', 4)]),
            (ServerError, Named, [told('1', 1), told('2', 4)]),
            (Other, Limit, [told('1', 1), told('2', 4)]),
            (Limit, Other, [told('1', 1), told('2', 4)]),
            (Named, NotFound, [told('1', 1), proven(told('2', 4))]),
            (NotFound, Named, [proven(told('1', 1)), told('2', 4)]),
        ] {
            let node = Node::listing(whose, &[('1', 110, Some(NAMED)), ('2', 107, Some(NAMED))])
                .looking(107, low)
                .looking(110, high);
            assert_eq!(
                node.rows(),
                rows,
                "{whose:?}, {low:?} at 107, {high:?} at 110"
            );
        }
        let node = Node::listing(whose, &[('1', 110, Some(NAMED)), ('2', 107, Some(NAMED))])
            .looking(107, Other)
            .looking(110, NotFound);
        assert_eq!(node.rows(), [told('2', 0), told('1', 1)], "{whose:?}");
    }
}

#[test]
fn of_two_payments_at_one_height_only_the_one_in_the_block_the_node_names_is_proven() {
    for whose in EVERY_WALLET {
        let node = Node::listing(whose, &[('1', 109, Some(OTHER)), ('2', 109, Some(NAMED))])
            .looking(109, Look::Named);
        assert_eq!(
            node.rows(),
            [told('1', 0), proven(told('2', 2))],
            "{whose:?}"
        );
    }
}

/// The payments a node lists, its answers to the looks, and the heights a read may look at, in order.
type Reads<'a> = (&'a [Paid], &'a [(u64, Look)], &'a [u64]);

// To say whether a block is proven costs no request of its own: these are the looks that a reorg check alone needs.
#[test]
fn a_read_looks_once_at_each_shallow_height_up_to_the_first_that_fails_and_asks_nothing_more() {
    use Look::{Named, NotFound, Other, ServerError};
    let named = |digit, height| (digit, height, Some(NAMED));
    let cases: [Reads; 9] = [
        (&[named('1', 105), named('2', 50)], &[], &[]),
        (&[('1', 109, None), ('2', 105, None)], &[], &[]),
        (&[named('1', 111)], &[], &[]),
        (&[named('1', 109)], &[(109, Named)], &[109]),
        (&[named('1', 109)], &[(109, ServerError)], &[109]),
        (
            &[named('1', 109), named('2', 109), ('3', 109, Some(OTHER))],
            &[(109, Named)],
            &[109],
        ),
        (
            &[
                named('1', 110),
                named('2', 109),
                named('3', 108),
                named('4', 107),
                named('5', 106),
            ],
            &[
                (110, Named),
                (109, Other),
                (108, NotFound),
                (107, Named),
                (106, NotFound),
            ],
            &[106, 107, 108, 109, 110],
        ),
        (
            &[named('1', 110), named('2', 109), named('3', 108)],
            &[(108, Named), (109, ServerError)],
            &[108, 109],
        ),
        (
            &[named('1', 110), named('2', 106)],
            &[(106, ServerError)],
            &[106],
        ),
    ];
    for whose in EVERY_WALLET {
        for (payments, looks, heights) in cases {
            let mut node = Node::listing(whose, payments);
            for (height, look) in looks {
                node = node.looking(*height, *look);
            }
            node.rows(); // its sync, which the next read shares
            let asked = node.asked(Node::rows);
            let looked: Vec<String> = heights
                .iter()
                .map(|height| format!("/block-height/{height}"))
                .collect();
            let (first, rest) = asked.split_first().unwrap();
            assert!(first.starts_with("/address/") && first.ends_with("/txs"));
            assert_eq!(rest[0], "/blocks/tip/height", "{whose:?}, {payments:?}");
            assert_eq!(rest[1..], looked, "the history, {whose:?}, {payments:?}");
        }
        for (payment, look, heights) in [
            (named('1', 105), None, vec![]),
            (named('1', 111), None, vec![]),
            (('1', 109, None), None, vec![]),
            (named('1', 106), Some(Named), vec![106]),
            (named('1', 106), Some(ServerError), vec![106]),
        ] {
            let node = Node::listing(whose, &[payment]);
            if let Some(look) = look {
                node.says(payment.1, look);
            }
            let mut want = vec![format!("/tx/{}", id('1')), "/blocks/tip/height".into()];
            want.extend(
                heights
                    .iter()
                    .map(|height| format!("/block-height/{height}")),
            );
            let asked = node.asked(|node| node.detail('1'));
            assert_eq!(asked, want, "the detail, {whose:?}, {payment:?}");
        }
    }
}
