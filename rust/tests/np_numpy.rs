//! Checks `uni::np` against NumPy's and SciPy's own output, committed in
//! `test-data/numpy-array-parity/numpy-reference.txt` by `py/gen_numpy_array_reference.py`.
//!
//! The Scala suite `uni.data.NpSuite` checks the same file. A case is a function name, its
//! arguments and its result as 64-bit words; results marked `~` come from the platform's libm
//! or BLAS in NumPy and are held to a few ulps, every other to the bit.

#![allow(
    clippy::expect_used,
    clippy::panic,
    reason = "a missing or malformed fixture should abort the test loudly, not be handled"
)]
#![allow(
    clippy::cast_sign_loss,
    clippy::cast_possible_truncation,
    clippy::cast_possible_wrap,
    clippy::cast_precision_loss,
    reason = "decoding the fixture's 64-bit words"
)]

use std::fs;
use std::path::PathBuf;

use uni::np;
use uni::udata::MatD;

const NAN_WORD: u64 = 0x7ff8_0000_0000_0000;

/// The most a `~` result may differ from NumPy's, in units in the last place.
const ULPS: i64 = 4;

struct Case {
    name: String,
    args: Vec<Vec<u64>>,
    approximate: bool,
    want: Vec<u64>,
}

fn load() -> Vec<Case> {
    let path = PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("../test-data/numpy-array-parity/numpy-reference.txt");
    let text = fs::read_to_string(&path).unwrap_or_else(|e| panic!("read {}: {e}", path.display()));
    let mut cases: Vec<Case> = Vec::new();
    for line in text
        .lines()
        .filter(|l| !l.is_empty() && !l.starts_with('#'))
    {
        let mut field = line.split(' ');
        let head = field.next().expect("a record kind");
        if head == "case" {
            cases.push(Case {
                name: field.next().expect("a case name").to_owned(),
                args: Vec::new(),
                approximate: false,
                want: Vec::new(),
            });
            continue;
        }
        let kind = field.next().expect("a value kind");
        let words: Vec<u64> = field
            .map(|w| u64::from_str_radix(w, 16).expect("a hex word"))
            .collect();
        let case = cases.last_mut().expect("a case line first");
        match head {
            "arg" => case.args.push(words),
            "out" => {
                case.approximate = kind == "~";
                case.want = words;
            }
            other => panic!("unknown record {other}: {line}"),
        }
    }
    cases
}

fn floats(words: &[u64]) -> Vec<f64> {
    words.iter().map(|&w| f64::from_bits(w)).collect()
}

fn places(words: &[u64]) -> Vec<usize> {
    words.iter().map(|&w| w as usize).collect()
}

fn flags(words: &[u64]) -> Vec<bool> {
    words.iter().map(|&w| w != 0).collect()
}

fn from_floats(values: Vec<f64>) -> Vec<u64> {
    values
        .into_iter()
        .map(|v| if v.is_nan() { NAN_WORD } else { v.to_bits() })
        .collect()
}

fn from_places(values: Vec<usize>) -> Vec<u64> {
    values.into_iter().map(|v| v as u64).collect()
}

fn from_flags(values: Vec<bool>) -> Vec<u64> {
    values.into_iter().map(u64::from).collect()
}

fn root(tag: &str, lo: f64, hi: f64) -> f64 {
    let found = match tag {
        "cubic" => np::bisect(|v| v * v * v - v - 2.0, lo, hi),
        "square" => np::bisect(|v| v * v - 2.0, lo, hi),
        "line" => np::bisect(|v| 3.0 * v - 1.0, lo, hi),
        "falling" => np::bisect(|v| 0.5 - v * v * v, lo, hi),
        "endpoint" => np::bisect(|v| v - 1.0, lo, hi),
        other => panic!("fixture names root function {other}, which this test does not define"),
    };
    found.expect("a sign change")
}

fn matrix(values: &[u64], shape: &[u64]) -> MatD {
    MatD::create(floats(values), shape[0] as usize, shape[1] as usize)
}

/// The words `uni::np` returns for the case, computed as the generator script computes them.
fn compute(function: &str, tag: &str, a: &[Vec<u64>]) -> Vec<u64> {
    let f = |i: usize| floats(&a[i]);
    let scalar = |i: usize| f64::from_bits(a[i][0]);
    let count = |i: usize| a[i][0] as usize;
    let one = |v: f64| from_floats(vec![v]);
    match function {
        "where" if tag.starts_with("scalar") => {
            from_floats(np::where_(&flags(&a[0]), &f(1), scalar(2)))
        }
        "where" => from_floats(np::where_(&flags(&a[0]), &f(1), &f(2))),
        "nonzero" if tag.starts_with("bool") => from_places(np::nonzero(&flags(&a[0]))),
        "nonzero" => from_places(np::nonzero(&f(0))),
        "concatenate" => {
            let parts: Vec<Vec<f64>> = a.iter().map(|w| floats(w)).collect();
            let parts: Vec<&[f64]> = parts.iter().map(Vec::as_slice).collect();
            from_floats(np::concatenate(&parts))
        }
        "roll" => from_floats(np::roll(&f(0), a[1][0] as i64 as isize)),
        "take" => from_floats(np::take(&f(0), &places(&a[1]))),
        "delete" => from_floats(np::delete(&f(0), &places(&a[1]))),
        "diff" => from_floats(np::diff(&f(0))),
        "clip" => from_floats(np::clip(&f(0), scalar(1), scalar(2))),
        "sort" => from_floats(np::sort(&f(0))),
        "argsort" => from_places(np::argsort(&f(0))),
        "argsort_desc" => from_places(np::argsort_desc(&f(0))),
        "unique" => from_floats(np::unique(&f(0))),
        "rankdata" => {
            let method = tag.split('_').next().expect("a method");
            from_floats(np::rankdata_by(&f(0), method))
        }
        "searchsorted" => {
            let side = if tag.starts_with("left") {
                "left"
            } else {
                "right"
            };
            from_places(np::searchsorted(&f(0), &f(1), side))
        }
        "lexsort" => {
            let keys: Vec<Vec<f64>> = a.iter().map(|w| floats(w)).collect();
            let keys: Vec<&[f64]> = keys.iter().map(Vec::as_slice).collect();
            from_places(np::lexsort(&keys))
        }
        "sum" => one(np::sum(&f(0))),
        "mean" => one(np::mean(&f(0))),
        "var" => one(np::var(&f(0))),
        "std" => one(np::std(&f(0))),
        "var_ddof" => one(np::var_ddof(&f(0), count(1))),
        "std_ddof" => one(np::std_ddof(&f(0), count(1))),
        "nansum" => one(np::nansum(&f(0))),
        "nanmean" => one(np::nanmean(&f(0))),
        "median" => one(np::median(&f(0))),
        "max" => one(np::max(&f(0))),
        "min" => one(np::min(&f(0))),
        "argmax" => from_places(vec![np::argmax(&f(0))]),
        "argmin" => from_places(vec![np::argmin(&f(0))]),
        "percentile" => one(np::percentile(&f(0), scalar(1))),
        "cumsum" => from_floats(np::cumsum(&f(0))),
        "maximum_accumulate" => from_floats(np::maximum_accumulate(&f(0))),
        "minimum_accumulate" => from_floats(np::minimum_accumulate(&f(0))),
        "add_reduceat" => from_floats(np::add_reduceat(&f(0), &places(&a[1]))),
        "maximum_reduceat" => from_floats(np::maximum_reduceat(&f(0), &places(&a[1]))),
        "nan_to_num" => from_floats(np::nan_to_num(&f(0))),
        "nan_to_num_with" => {
            from_floats(np::nan_to_num_with(&f(0), scalar(1), scalar(2), scalar(3)))
        }
        "exp" => from_floats(np::exp(&f(0))),
        "expm1" => from_floats(np::expm1(&f(0))),
        "log" => from_floats(np::log(&f(0))),
        "log1p" => from_floats(np::log1p(&f(0))),
        "interp" => from_floats(np::interp(&f(0), &f(1), &f(2))),
        "median_abs_deviation" => one(np::median_abs_deviation(&f(0), scalar(1))),
        "expanding_median" => from_floats(np::expanding_median(&f(0), count(1))),
        "expanding_mad" => from_floats(np::expanding_mad(&f(0), count(1))),
        "corrcoef" => one(np::corrcoef(&f(0), &f(1))),
        "spearmanr" => one(np::spearmanr(&f(0), &f(1))),
        "bisect" => one(root(tag, scalar(0), scalar(1))),
        "packbits" => np::packbits(&flags(&a[0]))
            .into_iter()
            .map(u64::from)
            .collect(),
        "unpackbits" => from_flags(np::unpackbits(&bytes(&a[0]))),
        "unpackbits_n" => from_flags(np::unpackbits_n(&bytes(&a[0]), count(1))),
        "bitwise_count" => np::bitwise_count(&a[0])
            .into_iter()
            .map(u64::from)
            .collect(),
        "take_along_axis" => {
            let picked =
                matrix(&a[0], &a[1]).take_along_axis(&index_matrix(&a[2], &a[3]), count(4));
            from_floats(picked.toArray())
        }
        other => panic!("fixture names function {other}, which this test cannot call"),
    }
}

fn bytes(words: &[u64]) -> Vec<u8> {
    words.iter().map(|&w| w as u8).collect()
}

fn index_matrix(values: &[u64], shape: &[u64]) -> MatD {
    let values: Vec<f64> = values.iter().map(|&w| w as f64).collect();
    MatD::create(values, shape[0] as usize, shape[1] as usize)
}

/// How far apart two doubles are, in representable values.
fn ulps_apart(a: u64, b: u64) -> i64 {
    let line = |w: u64| {
        let v = w as i64;
        if v < 0 { i64::MIN - v } else { v }
    };
    line(a).wrapping_sub(line(b)).wrapping_abs()
}

fn agrees(case: &Case, got: &[u64]) -> bool {
    if got.len() != case.want.len() {
        return false;
    }
    got.iter().zip(&case.want).all(|(&g, &w)| {
        g == w || (case.approximate && g != NAN_WORD && w != NAN_WORD && ulps_apart(g, w) <= ULPS)
    })
}

#[test]
fn matches_numpy_reference() {
    let cases = load();
    assert!(
        cases.len() > 400,
        "only {} cases in the fixture",
        cases.len()
    );
    let mut failures: Vec<String> = Vec::new();
    for case in &cases {
        let (function, tag) = case.name.split_once('#').expect("function#tag");
        let got = compute(function, tag, &case.args);
        if !agrees(case, &got) {
            let at = got
                .iter()
                .zip(&case.want)
                .position(|(g, w)| g != w)
                .unwrap_or(got.len().min(case.want.len()));
            failures.push(format!(
                "{}: {} words for {}, first difference at {at}: {:016x} for {:016x}",
                case.name,
                got.len(),
                case.want.len(),
                got.get(at).copied().unwrap_or(0),
                case.want.get(at).copied().unwrap_or(0),
            ));
        }
    }
    assert!(
        failures.is_empty(),
        "{} of {} cases differ from NumPy:\n  {}",
        failures.len(),
        cases.len(),
        failures.join("\n  ")
    );
}

#[test]
fn a_scalar_or_a_slice_is_taken_alike() {
    let a = [1.0, 2.0, 2.0, 5.0];
    assert_eq!(np::searchsorted(&a, 2.0, "left"), 1);
    assert_eq!(np::searchsorted(&a, 2.0, np::Side::Right), 3);
    assert_eq!(np::searchsorted(&a, &[0.0, 9.0], "left"), [0, 4]);
    assert_eq!(np::log(1.0).to_bits(), 0.0_f64.to_bits());
    assert_eq!(np::exp(&vec![0.0, 0.0]), [1.0, 1.0]);
    assert_eq!(np::interp(1.5, &[1.0, 2.0], &[10.0, 20.0]), 15.0);
    assert_eq!(np::nan_to_num(f64::NAN), 0.0);
    assert_eq!(np::where_(&[true, false], 1_i64, 0_i64), [1, 0]);
    assert_eq!(
        np::where_(&[true, false], &["a", "b"], &["c", "d"]),
        ["a", "d"]
    );
    assert_eq!(np::flatnonzero(&[0_i32, 4, 0, 5]), [1, 3]);
    assert_eq!(np::rankdata(&[10.0, 30.0, 10.0]), [1.5, 3.0, 1.5]);
    assert_eq!(
        np::median_abs_deviation(&[1.0, 2.0, 4.0], np::NORMAL_SCALE),
        1.0 / np::NORMAL_SCALE
    );
    assert_eq!(np::bisect(|v| v * v + 1.0, -1.0, 1.0), None);
    assert_eq!(np::bisect_with(|v| v - 0.3, 0.0, 1.0, 0.0, 0.0, 3), None);
}

#[test]
#[should_panic(expected = "side must be")]
fn an_unknown_side_is_rejected() {
    let _ = np::searchsorted(&[1.0], 1.0, "middle");
}

#[test]
fn snake_case_aliases_forward_to_the_camel_case_methods() {
    let m = MatD::create(vec![3.0, 1.0, 1.0, f64::NAN, 2.0, 3.0], 2, 3);
    assert_eq!(m.tolist().len(), 6);
    assert_eq!(np::nansum(&m.to_array()), np::nansum(&m.toArray()));
    assert_eq!(m.value_counts().len(), m.valueCounts().len());
    assert!(m.contains_nan());
    assert_eq!(
        m.nan_to_num(0.0, 0.0, 0.0).toArray(),
        m.nanToNum(0.0, 0.0, 0.0).toArray()
    );
    let clean = m.nan_to_num(0.0, 0.0, 0.0);
    assert_eq!(clean.sum_axis(0).toArray(), clean.sumAxis(0).toArray());
    assert_eq!(clean.apply_rows_all(0..1).toArray(), [3.0, 1.0, 1.0]);
    assert_eq!(
        clean.apply_along_axis(|lane| lane.sum(), 1).toArray(),
        clean.applyAlongAxis(|lane| lane.sum(), 1).toArray()
    );
    assert_eq!(MatD::eye_k(3, 1).toArray(), MatD::eyeK(3, 1).toArray());
    assert_eq!(MatD::zeros_like(&m).size(), 6);
    assert!(!m.is_empty());
}
