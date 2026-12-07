//! Checks the NumPy-named draws of `NumPyRng` against NumPy's own output, committed in
//! `test-data/numpy-rng-parity/numpy-reference.txt` by `py/gen_numpy_rng_reference.py`.
//!
//! The Scala suite `uni.data.NumPyRngNumpySuite` checks the same file, so the twins are
//! pinned to NumPy and through it to each other. Each case is a stream of 64-bit words:
//! the first few verbatim and an FNV-1a digest over all of them. Normal draws are snapped
//! to a 2^-40 grid, as in `numpy_rng_parity.rs`.

#![allow(
    clippy::expect_used,
    clippy::panic,
    reason = "a missing or malformed fixture should abort the test loudly, not be handled"
)]
#![allow(
    clippy::cast_sign_loss,
    clippy::cast_possible_truncation,
    reason = "reducing draws to the fixture's 64-bit words"
)]

use std::collections::BTreeMap;
use std::fs;
use std::path::PathBuf;

use uni::NumPyRng;

const FNV_OFFSET: u64 = 0xcbf2_9ce4_8422_2325;
const FNV_PRIME: u64 = 0x100_0000_01b3;
const QUANTUM_SCALE: f64 = 1099511627776.0;

fn quantize(v: f64) -> u64 {
    ((v * QUANTUM_SCALE + 0.5).floor() as i64) as u64
}

fn range(case: &str) -> Option<(i64, i64)> {
    Some(match case {
        "int_small" => (26, 4000),
        "int_neg" => (-5, 5),
        "int_coin" => (0, 2),
        "int_one" => (7, 8),
        "int_reject" => (0, (1 << 31) + 1),
        "int_full32" => (0, 1 << 32),
        "int_wide" => (-(1 << 62), (1 << 62) + 3),
        "int_max" => (i64::MIN, i64::MAX),
        _ => return None,
    })
}

fn key(case: &str) -> Option<u64> {
    Some(match case {
        "key_0" => 0,
        "key_7" => 7,
        "key_wide" => (1 << 40) + 9,
        _ => return None,
    })
}

/// The first `count` words of `case`, drawn as the generator script draws them.
fn stream(seed: u64, case: &str, count: usize) -> Vec<u64> {
    if let Some(k) = key(case) {
        let mut rng = NumPyRng::with_key(seed, k);
        return (0..count).map(|_| rng.next_u64()).collect();
    }
    let mut rng = NumPyRng::new(seed);
    if let Some((low, high)) = range(case) {
        return (0..count).map(|_| rng.integers(low, high) as u64).collect();
    }
    let blocks = count / 50;
    let mut words: Vec<u64> = match case {
        "int_array" => (0..blocks)
            .flat_map(|_| rng.integers_n(52, 3000, 50))
            .map(|v| v as u64)
            .collect(),
        "int_mixed" => (0..count)
            .map(|i| match i % 3 {
                0 => rng.integers(0, 10) as u64,
                1 => rng.random().to_bits(),
                _ => rng.integers(-1000, 1000) as u64,
            })
            .collect(),
        "normal" => (0..count)
            .map(|_| quantize(rng.normal(3.0, 0.25)))
            .collect(),
        "normal_array" => (0..blocks)
            .flat_map(|_| rng.normal_n(-1.5, 2.0, 50))
            .map(quantize)
            .collect(),
        "randn_array" => (0..blocks)
            .flat_map(|_| rng.randn_n(50))
            .map(quantize)
            .collect(),
        "permutation" | "shuffle" => {
            let mut out: Vec<u64> = Vec::with_capacity(count + 99);
            let mut k = 0_usize;
            while out.len() < count {
                if case == "permutation" {
                    out.extend(rng.permutation(1 + k % 99).iter().map(|&v| v as u64));
                } else {
                    let mut items: Vec<u64> = (100..=100 + (k % 99) as u64).collect();
                    rng.shuffle(&mut items);
                    out.extend(items);
                }
                k += 1;
            }
            out
        }
        "random_array" => (0..blocks)
            .flat_map(|_| rng.random_n(50))
            .map(f64::to_bits)
            .collect(),
        "spawn" => {
            let mut children = rng.spawn(3);
            let grand = children[1].spawn(2);
            let second = rng.spawn(2);
            let picked = [
                &children[0],
                &children[2],
                &grand[1],
                &second[0],
                &second[1],
            ];
            picked
                .into_iter()
                .flat_map(|g| {
                    let mut g = g.clone();
                    (0..count / 5).map(move |_| g.next_u64())
                })
                .collect()
        }
        "choice" => {
            let items: Vec<u64> = (1000..1100).collect();
            (0..count).map(|_| *rng.choice(&items)).collect()
        }
        other => panic!("fixture names case {other}, which this test cannot generate"),
    };
    words.truncate(count);
    words
}

/// The first `count` words of `case` drawn through the alias spellings, for the cases that
/// have one.
fn alias_stream(seed: u64, case: &str, count: usize) -> Option<Vec<u64>> {
    let mut rng = NumPyRng::default_rng(seed);
    let words = match case {
        "int_coin" => (0..count).map(|_| u64::from(!rng.coin())).collect(),
        "int_reject" => (0..count)
            .map(|_| rng.index((1 << 31) + 1) as u64)
            .collect(),
        "random_array" => (0..count).map(|_| rng.random().to_bits()).collect(),
        "randn_array" => (0..count)
            .map(|_| quantize(rng.standard_normal()))
            .collect(),
        _ => return None,
    };
    Some(words)
}

/// Checks every fixture case `draw` produces words for; returns how many it checked.
fn check_against_numpy(draw: impl Fn(u64, &str, usize) -> Option<Vec<u64>>) -> usize {
    let path = PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("../test-data/numpy-rng-parity/numpy-reference.txt");
    let text = fs::read_to_string(&path).unwrap_or_else(|e| panic!("read {}: {e}", path.display()));
    let mut heads: BTreeMap<(u64, String), Vec<u64>> = BTreeMap::new();
    let mut digests: BTreeMap<(u64, String), (usize, u64)> = BTreeMap::new();
    for line in text
        .lines()
        .filter(|l| !l.is_empty() && !l.starts_with('#'))
    {
        let field: Vec<&str> = line.split_whitespace().collect();
        let [seed, case, kind, n, hex] = field[..] else {
            panic!("malformed fixture line: {line}");
        };
        let key = (seed.parse().expect("seed"), case.to_owned());
        let value = u64::from_str_radix(hex, 16).expect("hex value");
        match kind {
            "head" => heads.entry(key).or_default().push(value),
            "fnv" => {
                digests.insert(key, (n.parse().expect("count"), value));
            }
            other => panic!("unknown record kind {other}: {line}"),
        }
    }
    assert!(!digests.is_empty(), "fixture parsed but held no cases");

    let mut failures: Vec<String> = Vec::new();
    let mut checked = 0_usize;
    for (key @ (seed, case), &(count, want_digest)) in &digests {
        let Some(words) = draw(*seed, case, count) else {
            continue;
        };
        checked += 1;
        let head = heads.get(key).expect("every digest line has head lines");
        let digest = words
            .iter()
            .fold(FNV_OFFSET, |h, w| (h ^ w).wrapping_mul(FNV_PRIME));
        if words.len() != count || !words.starts_with(head) {
            failures.push(format!("seed {seed} case {case}: the first words differ"));
        } else if digest != want_digest {
            failures.push(format!("seed {seed} case {case}: diverges after the head"));
        }
    }
    assert!(
        failures.is_empty(),
        "{} of {} cases diverged from NumPy:\n  {}",
        failures.len(),
        checked,
        failures.join("\n  ")
    );
    checked
}

#[test]
fn matches_numpy_reference() {
    let checked = check_against_numpy(|seed, case, count| Some(stream(seed, case, count)));
    assert!(checked > 100, "only {checked} cases checked");
}

#[test]
fn the_alias_spellings_match_numpy_too() {
    let checked = check_against_numpy(alias_stream);
    assert_eq!(checked % 4, 0);
    assert!(checked >= 24, "only {checked} cases checked");
}

#[test]
fn derived_draws_agree_with_their_definitions() {
    let (mut a, mut b) = (NumPyRng::new(9), NumPyRng::new(9));
    for _ in 0..1000 {
        assert_eq!(a.coin(), b.integers(0, 2) == 0);
        assert_eq!(a.index(37) as i64, b.integers(0, 37));
        assert_eq!(a.standard_normal().to_bits(), b.randn().to_bits());
    }
    let bits = |v: Vec<f64>| v.into_iter().map(f64::to_bits).collect::<Vec<_>>();
    assert_eq!(bits(a.standard_normal_n(64)), bits(b.randn_n(64)));
    // one buffered half is shared by every 32-bit draw
    assert_eq!(
        u64::from(a.next_u32()) | (u64::from(a.next_u32()) << 32),
        b.next_u64()
    );
    assert_ne!(
        NumPyRng::with_key(1, 1).next_u64(),
        NumPyRng::with_key(2, 0).next_u64()
    );
    assert_eq!(
        NumPyRng::default_rng(5).spawn(4)[3].next_u64(),
        NumPyRng::with_key(5, 3).next_u64()
    );
}

#[test]
#[should_panic(expected = "integers needs low < high")]
fn an_empty_range_is_rejected() {
    let _ = NumPyRng::new(0).integers(5, 5);
}
