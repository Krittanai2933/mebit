//! Animated QR parts for a wallet file: the text goes out as `ur:bytes` (Uniform Resources, the
//! `ur` crate) and comes back through `QrPartsReader`. The UR payload is a CBOR byte string of the
//! text's UTF-8 bytes.

use std::sync::Mutex;

/// Longest fragment in a part. 140 bytes keeps a part at about QR version 10 in alphanumeric mode.
const MAX_FRAGMENT: usize = 140;

/// Most parts a scanned UR may state. The largest file the app opens, 64 KiB (`MAX_PICKED_BYTES`), fits at 65 bytes a
/// part, and the 4 KiB descriptor `script` reads fits at 5. The `ur` crate believes the stated count, and its work on
/// one mixed part grows with the square of it, so one QR that states a million parts would hold the scan screen for
/// over a minute.
const MAX_PARTS: usize = 1024;

/// The text as `ur:bytes` parts, uppercased so a QR uses its alphanumeric mode. Only the plain
/// fragments `1..=N` come back, so a screen that cycles them shows an exact "x / N". A text that
/// fits one fragment is one single-part UR.
#[uniffi::export]
pub fn wallet_qr_parts(text: String) -> Vec<String> {
    let cbor = cbor_bytes(text.as_bytes());
    let parts = if cbor.len() <= MAX_FRAGMENT {
        vec![ur::ur::encode(&cbor, &ur::Type::Bytes)]
    } else {
        let mut encoder =
            ur::Encoder::bytes(&cbor, MAX_FRAGMENT).expect("the payload is not empty");
        (0..encoder.fragment_count())
            .map(|_| encoder.next_part().expect("a fragment encodes"))
            .collect()
    };
    parts.into_iter().map(|p| p.to_uppercase()).collect()
}

/// What one scanned frame did to a `QrPartsReader`.
#[derive(Clone, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum QrScanProgress {
    /// Not a UR: the caller uses the text as the file text.
    NotUr,
    /// A UR part arrived: `received` of `expected` fragments are known.
    Part { received: u32, expected: u32 },
    /// Every fragment is in.
    Done { text: String },
    /// A UR of another type, a part of another message, or bytes that are not UTF-8.
    Refused { reason: String },
}

/// Collects the parts of one wallet-file UR. Make a new one to start over.
#[derive(uniffi::Object)]
pub struct QrPartsReader {
    decoder: Mutex<ur::Decoder>,
}

#[uniffi::export]
impl QrPartsReader {
    #[uniffi::constructor]
    pub fn new() -> std::sync::Arc<Self> {
        std::sync::Arc::new(Self {
            decoder: Mutex::new(ur::Decoder::default()),
        })
    }

    pub fn receive(&self, scanned: String) -> QrScanProgress {
        let lower = scanned.trim().to_ascii_lowercase();
        let Some(rest) = lower.strip_prefix("ur:") else {
            return QrScanProgress::NotUr;
        };
        let refused = |reason: &str| QrScanProgress::Refused {
            reason: reason.into(),
        };
        if rest.split('/').next() != Some("bytes") {
            return refused("a UR of another type");
        }
        let message = if rest.matches('/').count() == 1 {
            match ur::ur::decode(&lower) {
                Ok((_, payload)) => payload,
                Err(e) => return refused(&e.to_string()),
            }
        } else {
            let stated = rest
                .split('/')
                .nth(1)
                .and_then(|indices| indices.split_once('-'))
                .and_then(|(_, count)| count.parse().ok());
            if !stated.is_some_and(|count: usize| count <= MAX_PARTS) {
                return refused("no part count, or more parts than a wallet file has");
            }
            let mut decoder = self.decoder.lock().unwrap_or_else(|e| e.into_inner());
            if let Err(e) = decoder.receive(&lower) {
                return refused(&e.to_string());
            }
            if !decoder.complete() {
                return QrScanProgress::Part {
                    received: decoder.resolved_fragment_count().unwrap_or(0) as u32,
                    expected: decoder.fragment_count() as u32,
                };
            }
            match decoder.message() {
                Ok(Some(message)) => message,
                _ => return refused("the parts do not make one message"),
            }
        };
        match unwrap_cbor_bytes(&message).map(String::from_utf8) {
            Some(Ok(text)) => QrScanProgress::Done { text },
            Some(Err(_)) => refused("the bytes are not UTF-8 text"),
            None => refused("the payload is not a byte string"),
        }
    }
}

/// The CBOR byte string (major type 2) of `bytes`.
fn cbor_bytes(bytes: &[u8]) -> Vec<u8> {
    let n = bytes.len();
    let mut out = match n {
        0..=23 => vec![0x40 | n as u8],
        24..=0xff => vec![0x58, n as u8],
        0x100..=0xffff => [&[0x59][..], &(n as u16).to_be_bytes()].concat(),
        _ => [&[0x5a][..], &(n as u32).to_be_bytes()].concat(),
    };
    out.extend_from_slice(bytes);
    out
}

/// The bytes inside a definite-length CBOR byte string that fills `cbor` exactly.
fn unwrap_cbor_bytes(cbor: &[u8]) -> Option<Vec<u8>> {
    let (&head, rest) = cbor.split_first()?;
    let (n, body) = match head {
        0x40..=0x57 => ((head & 0x1f) as usize, rest),
        0x58 => (*rest.first()? as usize, &rest[1..]),
        0x59 => (
            u16::from_be_bytes(rest.get(..2)?.try_into().ok()?) as usize,
            &rest[2..],
        ),
        0x5a => (
            u32::from_be_bytes(rest.get(..4)?.try_into().ok()?) as usize,
            &rest[4..],
        ),
        _ => return None,
    };
    (body.len() == n).then(|| body.to_vec())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::KeyNetwork;
    use crate::bsms::{
        WalletFileRead, wallet_bsms_record, wallet_descriptor_text, wallet_file_read,
    };
    use crate::script::tests::{multisig, three_of_five, two_of_three};

    fn read_all(parts: &[String]) -> QrScanProgress {
        let reader = QrPartsReader::new();
        let mut last = QrScanProgress::NotUr;
        for part in parts {
            last = reader.receive(part.clone());
        }
        last
    }

    fn text(n: usize) -> String {
        (0..n).map(|i| char::from(b'a' + (i % 26) as u8)).collect()
    }

    fn done(text: &str) -> QrScanProgress {
        QrScanProgress::Done { text: text.into() }
    }

    #[test]
    fn a_two_of_three_record_is_four_parts_that_read_back() {
        let record = wallet_bsms_record(two_of_three(), KeyNetwork::Test).unwrap();
        let parts = wallet_qr_parts(record.clone());
        assert_eq!(parts.len(), 4, "{} bytes", record.len());
        assert!(parts[0].starts_with("UR:BYTES/1-4/"));
        assert_eq!(read_all(&parts), done(&record));
        let big = wallet_bsms_record(three_of_five(), KeyNetwork::Test).unwrap();
        assert_eq!(read_all(&wallet_qr_parts(big.clone())), done(&big));
    }

    #[test]
    fn parts_in_reverse_and_with_duplicates_read_back() {
        let t = text(500);
        let parts = wallet_qr_parts(t.clone());
        let reversed: Vec<String> = parts.iter().rev().cloned().collect();
        assert_eq!(read_all(&reversed), done(&t));
        let doubled: Vec<String> = parts.iter().flat_map(|p| [p.clone(), p.clone()]).collect();
        assert_eq!(read_all(&doubled), done(&t));
        let reader = QrPartsReader::new();
        assert_eq!(
            reader.receive(parts[0].clone()),
            QrScanProgress::Part {
                received: 1,
                expected: 4
            }
        );
        assert_eq!(
            reader.receive(parts[0].clone()),
            QrScanProgress::Part {
                received: 1,
                expected: 4
            }
        );
    }

    #[test]
    fn a_missing_part_is_made_up_by_mixed_parts() {
        let t = text(500);
        let cbor = cbor_bytes(t.as_bytes());
        let mut encoder = ur::Encoder::bytes(&cbor, MAX_FRAGMENT).unwrap();
        let n = encoder.fragment_count();
        let plain: Vec<String> = (0..n).map(|_| encoder.next_part().unwrap()).collect();
        let reader = QrPartsReader::new();
        for p in plain.iter().skip(1) {
            assert!(matches!(
                reader.receive(p.to_uppercase()),
                QrScanProgress::Part { .. }
            ));
        }
        let mut last = reader.receive(plain[1].clone());
        for _ in 0..50 {
            if matches!(last, QrScanProgress::Done { .. }) {
                break;
            }
            last = reader.receive(encoder.next_part().unwrap());
        }
        assert_eq!(last, done(&t));
    }

    #[test]
    fn a_short_text_is_one_single_part_ur() {
        let parts = wallet_qr_parts("hello".into());
        assert_eq!(parts.len(), 1);
        assert!(parts[0].starts_with("UR:BYTES/") && parts[0].matches('/').count() == 1);
        assert_eq!(read_all(&parts), done("hello"));
    }

    #[test]
    fn plain_text_is_not_a_ur() {
        let reader = QrPartsReader::new();
        assert_eq!(
            reader.receive("BSMS 1.0\nwsh(...)".into()),
            QrScanProgress::NotUr
        );
        assert_eq!(reader.receive("bc1qabc".into()), QrScanProgress::NotUr);
    }

    #[test]
    fn another_type_or_another_message_is_refused() {
        let reader = QrPartsReader::new();
        assert!(matches!(
            reader.receive("ur:crypto-psbt/1-2/lpadaxcfax".into()),
            QrScanProgress::Refused { .. }
        ));
        assert!(matches!(
            reader.receive("ur:crypto-psbt/iehsjyhspmwfwfia".into()),
            QrScanProgress::Refused { .. }
        ));
        let a = wallet_qr_parts(text(500));
        let b = wallet_qr_parts(text(520).to_uppercase());
        assert_eq!(a.len(), b.len());
        let reader = QrPartsReader::new();
        reader.receive(a[0].clone());
        assert!(matches!(
            reader.receive(b[1].clone()),
            QrScanProgress::Refused { .. }
        ));
    }

    #[test]
    fn bytes_that_are_not_utf8_are_refused() {
        let ur = ur::ur::encode(&cbor_bytes(&[0xff, 0xfe]), &ur::Type::Bytes);
        assert!(matches!(
            QrPartsReader::new().receive(ur),
            QrScanProgress::Refused { .. }
        ));
    }

    #[test]
    fn lowercase_input_reads() {
        let t = text(300);
        let parts: Vec<String> = wallet_qr_parts(t.clone())
            .iter()
            .map(|p| p.to_lowercase())
            .collect();
        assert_eq!(read_all(&parts), done(&t));
    }

    #[test]
    fn cbor_headers_round_trip_at_their_edges() {
        for n in [0, 23, 24, 255, 256, 65_535, 65_536] {
            let bytes = vec![7u8; n];
            assert_eq!(unwrap_cbor_bytes(&cbor_bytes(&bytes)), Some(bytes));
        }
        assert_eq!(unwrap_cbor_bytes(&[0x42, 1]), None);
    }

    /// One part as a crafted QR may hold it: `path` between the type and the words, and the words' own sequence,
    /// count and checksum, which nothing makes agree with `path`.
    fn crafted(path: &str, sequence: u32, count: u32, checksum: u32) -> String {
        let mut cbor = vec![0x85];
        for n in [sequence, count, 200, checksum] {
            cbor.push(0x1a);
            cbor.extend(n.to_be_bytes());
        }
        cbor.extend(cbor_bytes(&[0; 100]));
        let words = ur::bytewords::encode(&cbor, ur::bytewords::Style::Minimal);
        format!("ur:bytes/{path}/{words}")
    }

    /// What `reader` says to one scanned text. The sheet calls `receive` on the main thread, so an answer that takes
    /// seconds is a frozen screen.
    fn answer(reader: &std::sync::Arc<QrPartsReader>, part: String) -> QrScanProgress {
        let (tell, told) = std::sync::mpsc::channel();
        let reader = reader.clone();
        std::thread::spawn(move || tell.send(reader.receive(part)));
        told.recv_timeout(std::time::Duration::from_secs(5))
            .expect("no answer to one scanned QR after 5 s")
    }

    fn is_refused(answer: &QrScanProgress) -> bool {
        matches!(answer, QrScanProgress::Refused { .. })
    }

    /// Parts no wallet QR holds: too many stated, no count at all, or a text and words that disagree.
    fn hostile_parts() -> Vec<String> {
        let million = 1_000_000;
        let past_usize = format!("1-{}0", usize::MAX);
        let mut parts = vec![
            crafted("1000001-1000000", million + 1, million, 2),
            crafted("1-1025", 1, 1025, 2),
            crafted("1-1000000", 1, million, 2),
            crafted("1-+1000000", 1, million, 2),
            crafted("1-4294967295", 1, u32::MAX, 2),
            crafted(&format!("1-{}", usize::MAX), 1, u32::MAX, 2),
            crafted(&past_usize, 1, u32::MAX, 2),
            // The text states 4 and the words a million, then the other way round.
            crafted("1000001-4", million + 1, million, 2),
            crafted("5-4", million + 1, million, 2),
            crafted("1000001-1000000", 5, 4, 2),
            // A second count, before or after the one that is checked.
            crafted("1000001-4/1000001-1000000", million + 1, million, 2),
            crafted("1000001-1000000/1000001-4", million + 1, million, 2),
            crafted("1000001-4-1000000", million + 1, million, 2),
            crafted("/1000001-1000000", million + 1, million, 2),
            crafted("1000001-1000000/", million + 1, million, 2),
        ];
        for path in [
            "1-0", "1-", "-4", "0-4", "1", "", "-", "1-four", "1--4", "1- 4", "1-4.0", "1-0x4",
        ] {
            parts.push(crafted(path, 1, 4, 2));
        }
        parts
    }

    /// The parts an encoder shows from part `from` on, without end, `fragment` bytes at most in each.
    fn shown(
        text: &str,
        fragment: usize,
        from: usize,
    ) -> (usize, impl Iterator<Item = String> + use<>) {
        let mut encoder =
            ur::Encoder::new(&cbor_bytes(text.as_bytes()), fragment, "bytes").unwrap();
        let count = encoder.fragment_count();
        let parts = std::iter::from_fn(move || Some(encoder.next_part().unwrap()));
        (count, parts.skip(from - 1))
    }

    /// Feeds `parts` until one finishes the text. Panics on a refusal or when they run out.
    fn scan(reader: &QrPartsReader, parts: impl Iterator<Item = String>) -> String {
        for part in parts {
            match reader.receive(part) {
                QrScanProgress::Done { text } => return text,
                QrScanProgress::Part { .. } => {}
                other => panic!("{other:?}"),
            }
        }
        panic!("the parts ran out");
    }

    /// The largest wallet the app writes: 15 keys, the most a wallet takes.
    fn largest_wallet() -> String {
        multisig(15, &(1..=15).collect::<Vec<u8>>())
    }

    // Checksum 2 mixes a large share of the million fragments.
    #[test]
    fn a_part_stating_a_million_fragments_is_answered_at_once() {
        let part = crafted("1000001-1000000", 1_000_001, 1_000_000, 2);
        assert!(
            part.len() < 400,
            "it fits one QR: {} characters",
            part.len()
        );
        assert!(is_refused(&answer(&QrPartsReader::new(), part)));
    }

    #[test]
    fn a_part_of_1024_is_taken_and_a_part_of_1025_is_refused() {
        for sequence in [1, 1024, 1025, u32::MAX] {
            let answer = answer(
                &QrPartsReader::new(),
                crafted(&format!("{sequence}-1024"), sequence, 1024, 2),
            );
            assert!(
                matches!(answer, QrScanProgress::Part { expected: 1024, .. }),
                "part {sequence} of 1024: {answer:?}"
            );
        }
        for sequence in [1, 1024, 1025, 1026] {
            let answer = answer(
                &QrPartsReader::new(),
                crafted(&format!("{sequence}-1025"), sequence, 1025, 2),
            );
            assert!(is_refused(&answer), "part {sequence} of 1025: {answer:?}");
        }
    }

    #[test]
    fn a_text_in_1024_parts_reads_back() {
        let t = text(10_237);
        let (count, parts) = shown(&t, 10, 1);
        assert_eq!(count, 1024);
        assert_eq!(scan(&QrPartsReader::new(), parts.take(count)), t);
        let (count, mut parts) = shown(&text(10_238), 10, 1);
        assert_eq!(count, 1025);
        assert!(is_refused(&answer(
            &QrPartsReader::new(),
            parts.next().unwrap()
        )));
    }

    #[test]
    fn a_part_with_a_hostile_count_is_refused_at_once() {
        for part in hostile_parts() {
            let answer = answer(&QrPartsReader::new(), part.clone());
            assert!(is_refused(&answer), "{part}: {answer:?}");
        }
    }

    #[test]
    fn a_refused_part_leaves_the_scan_able_to_finish() {
        let t = text(500);
        let parts = wallet_qr_parts(t.clone());
        let reader = QrPartsReader::new();
        // Before the first good part too, so a refused part never sets the count the others must match.
        for hostile in hostile_parts() {
            assert!(is_refused(&answer(&reader, hostile.clone())), "{hostile}");
        }
        for (i, part) in parts[..3].iter().enumerate() {
            let known = QrScanProgress::Part {
                received: i as u32 + 1,
                expected: 4,
            };
            assert_eq!(reader.receive(part.clone()), known);
            for hostile in hostile_parts() {
                assert!(is_refused(&answer(&reader, hostile.clone())), "{hostile}");
            }
            assert_eq!(reader.receive(part.clone()), known);
        }
        assert_eq!(reader.receive(parts[3].clone()), done(&t));
    }

    #[test]
    fn the_largest_wallet_the_app_writes_reads_back_at_any_fragment_size() {
        let stored = largest_wallet();
        let files = [
            wallet_bsms_record(stored.clone(), KeyNetwork::Test).unwrap(),
            wallet_descriptor_text(stored.clone(), KeyNetwork::Test).unwrap(),
        ];
        for file in files {
            assert_eq!(read_all(&wallet_qr_parts(file.clone())), done(&file));
            // 10 bytes is the least a fragment of the Sparrow and Nunchuk encoders holds.
            for fragment in [3, 10, 50, MAX_FRAGMENT] {
                let (count, parts) = shown(&file, fragment, 1);
                let read = scan(&QrPartsReader::new(), parts.take(count));
                let WalletFileRead::Read { wallet } = wallet_file_read(read, KeyNetwork::Test)
                else {
                    panic!("{count} parts of {fragment} bytes");
                };
                assert_eq!(wallet.descriptor, stored);
            }
        }
    }

    // 64 KiB is `MAX_PICKED_BYTES` in the app's Share.kt, the most it opens as a file.
    #[test]
    fn the_largest_file_the_app_opens_reads_back_from_qr_parts() {
        let stored = largest_wallet();
        let mut file = wallet_descriptor_text(stored.clone(), KeyNetwork::Test).unwrap() + "\n# ";
        file.push_str(&text(64 * 1024 - file.len()));
        assert_eq!(file.len(), 64 * 1024);
        assert_eq!(read_all(&wallet_qr_parts(file.clone())), done(&file));
        // 80 bytes is Sparrow's low density.
        let (count, parts) = shown(&file, 80, 1);
        assert_eq!(scan(&QrPartsReader::new(), parts.take(count)), file);
        let WalletFileRead::Read { wallet } = wallet_file_read(file, KeyNetwork::Test) else {
            panic!("the app reads a file of 64 KiB");
        };
        assert_eq!(wallet.descriptor, stored);
    }

    // Sparrow shows parts without end at 80, 400 or 1000 bytes a fragment:
    // https://github.com/sparrowwallet/sparrow/blob/26c6e1928413f6f8369c9325f20b468439757636/src/main/java/com/sparrowwallet/sparrow/control/QRDensity.java
    #[test]
    fn a_sparrow_animation_reads_back_from_plain_and_mixed_parts() {
        let file = wallet_descriptor_text(largest_wallet(), KeyNetwork::Test).unwrap();
        for fragment in [80, 400, 1000] {
            let (count, _) = shown(&file, fragment, 1);
            // From the start with every third frame missed, from the middle, and long after the last plain part.
            for (from, missed) in [(1, 3), (count / 2 + 1, 5), (count + 1, usize::MAX)] {
                let (_, parts) = shown(&file, fragment, from);
                let seen = parts
                    .take(20 * count)
                    .enumerate()
                    .filter(|(i, _)| i % missed != missed - 1)
                    .map(|(_, part)| part);
                assert_eq!(
                    scan(&QrPartsReader::new(), seen),
                    file,
                    "{fragment} bytes, from part {from} of {count}"
                );
            }
        }
    }

    // Nunchuk makes parts 1 to 2N + 1 in capitals and shows them in a loop, at 50, 100, 200 or 1000 bytes a fragment:
    // https://github.com/nunchuk-io/libnunchuk/blob/a1551de7a81dca46f95d106cb93f37bc2229a1ad/src/nunchukutils.cpp#L1215-L1227
    // https://github.com/nunchuk-io/nunchuk-android/blob/33aea54fe4702a21b37ae817037a9eb147d1c037/nunchuk-core/src/main/java/com/nunchuk/android/core/util/Util.kt#L119-L122
    #[test]
    fn a_nunchuk_animation_reads_back_from_plain_and_mixed_parts() {
        let file = wallet_bsms_record(largest_wallet(), KeyNetwork::Test).unwrap();
        for fragment in [50, 100, 200, 1000] {
            let (count, parts) = shown(&file, fragment, 1);
            let made: Vec<String> = parts
                .take(2 * count + 1)
                .map(|p| p.to_uppercase())
                .collect();
            for from in [0, count / 2, count] {
                let looped = made.iter().cycle().skip(from).take(3 * made.len()).cloned();
                assert_eq!(
                    scan(&QrPartsReader::new(), looped),
                    file,
                    "{fragment} bytes, from part {} of {count}",
                    from + 1
                );
            }
        }
    }
}
