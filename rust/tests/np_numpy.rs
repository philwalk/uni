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
    /// The relative tolerance of a `t` or `l` result; 0 for one held to the bit.
    relative: f64,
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
                relative: 0.0,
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
                case.relative = match kind {
                    "t" => 1e-9,
                    "l" => 1e-10,
                    _ => 0.0,
                };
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

/// `drawdown_from`'s three figures, after checking that a walk snapshotted half way and resumed
/// reads the same.
fn walked(steps: &[f64], start: f64, limit: f64) -> Vec<f64> {
    let seen = np::drawdown_from(steps.iter().copied(), start, limit);
    let mut walk = np::DrawdownWalk::new(start, limit);
    steps[..steps.len() / 2].iter().for_each(|&s| walk.push(s));
    let mut resumed = walk;
    steps[steps.len() / 2..]
        .iter()
        .for_each(|&s| resumed.push(s));
    assert_eq!(
        bits(&[resumed.deepest, resumed.path]),
        bits(&[seen.deepest, seen.total])
    );
    assert_eq!(resumed.below, seen.below);
    vec![seen.deepest, seen.total, seen.below as f64]
}

/// The words `uni::np` returns for the case, computed as the generator script computes them.
#[expect(
    clippy::too_many_lines,
    reason = "one arm for each function in the fixture"
)]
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
        "nanvar" => one(np::nanvar(&f(0))),
        "nanstd" => one(np::nanstd(&f(0))),
        "nanvar_ddof" => one(np::nanvar_ddof(&f(0), count(1))),
        "nanstd_ddof" => one(np::nanstd_ddof(&f(0), count(1))),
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
        "rolling_median" => from_floats(np::rolling_median(&f(0), count(1), count(2))),
        "rolling_mad" => from_floats(np::rolling_mad(&f(0), count(1), count(2))),
        "corrcoef" => one(np::corrcoef(&f(0), &f(1))),
        "spearmanr" => one(np::spearmanr(&f(0), &f(1))),
        "bisect" => one(root(tag, scalar(0), scalar(1))),
        "packbits" => np::packbits(&flags(&a[0]))
            .into_iter()
            .map(u64::from)
            .collect(),
        "unpackbits" => from_flags(np::unpackbits(&bytes(&a[0]))),
        "unpackbits_n" => from_flags(np::unpackbits_n(&bytes(&a[0]), count(1))),
        "packbits_order" => np::packbits_order(&flags(&a[0]), order_of(tag))
            .into_iter()
            .map(u64::from)
            .collect(),
        "unpackbits_order" => from_flags(np::unpackbits_order(&bytes(&a[0]), order_of(tag))),
        "unpackbits_rows" => {
            let all = bytes(&a[0]);
            let rows: Vec<&[u8]> = all.chunks(a[1][1] as usize).collect();
            from_flags(np::unpackbits_rows(&rows, order_of(tag)).concat())
        }
        "bitwise_count" => np::bitwise_count(&a[0])
            .into_iter()
            .map(u64::from)
            .collect(),
        "take_along_axis" => {
            let picked =
                matrix(&a[0], &a[1]).take_along_axis(&index_matrix(&a[2], &a[3]), count(4));
            from_floats(picked.toArray())
        }
        "arange_step" => from_floats(np::arange_step(scalar(0), scalar(1), scalar(2))),
        "linspace" => from_floats(np::linspace(scalar(0), scalar(1), count(2))),
        "sign" => from_floats(np::sign(&f(0))),
        "abs" => from_floats(np::abs(&f(0))),
        "square" => from_floats(np::square(&f(0))),
        "sqrt" => from_floats(np::sqrt(&f(0))),
        "isfinite" => from_flags(np::isfinite(&f(0))),
        "isnan" => from_flags(np::isnan(&f(0))),
        "isinf" => from_flags(np::isinf(&f(0))),
        "maximum" if tag == "scalar" => from_floats(np::maximum(&f(0), scalar(1))),
        "maximum" => from_floats(np::maximum(&f(0), &f(1))),
        "minimum" if tag == "scalar" => from_floats(np::minimum(&f(0), scalar(1))),
        "minimum" => from_floats(np::minimum(&f(0), &f(1))),
        "compress" => from_floats(np::compress(&flags(&a[0]), &f(1))),
        "putmask" => {
            let mut x = f(0);
            if tag == "scalar" {
                np::putmask(&mut x, &flags(&a[1]), scalar(2));
            } else {
                np::putmask(&mut x, &flags(&a[1]), &f(2));
            }
            from_floats(x)
        }
        "place" => {
            let mut x = f(0);
            np::place(&mut x, &flags(&a[1]), &f(2));
            from_floats(x)
        }
        "count_nonzero" => from_places(vec![np::count_nonzero(&f(0))]),
        "append" if tag == "scalar" => from_floats(np::append(&f(0), scalar(1))),
        "append" => from_floats(np::append(&f(0), &f(1))),
        "stack" | "column_stack" => {
            let series: Vec<Vec<f64>> = a
                .iter()
                .filter(|w| w.len() > 1)
                .map(|w| floats(w))
                .collect();
            let series: Vec<&[f64]> = series.iter().map(Vec::as_slice).collect();
            let stacked = if function == "stack" {
                np::stack(&series, a[a.len() - 1][0] as usize)
            } else {
                np::column_stack(&series)
            };
            from_floats(stacked.toArray())
        }
        "fsum" => one(np::fsum(&f(0))),
        "fmean" => one(np::fmean(&f(0))),
        "quantiles" => from_floats(np::quantiles(&f(0), count(1))),
        "combinations" => from_floats(np::combinations(&f(0), count(1)).flatten().collect()),
        "astype" => {
            let ints: Vec<i64> = a[0].iter().map(|&w| w as i64).collect();
            match tag {
                "float32" => from_floats(np::astype::<f64>(&np::astype::<np::float32>(&f(0)))),
                "int64" => np::astype::<np::int64>(&f(0))
                    .into_iter()
                    .map(|v| v as u64)
                    .collect(),
                "int32" => np::astype::<np::int32>(&f(0))
                    .into_iter()
                    .map(|v| i64::from(v) as u64)
                    .collect(),
                "int_to_float" => from_floats(np::astype::<np::float64>(&ints)),
                "int_to_uint8" => np::astype::<np::uint8>(&ints)
                    .into_iter()
                    .map(u64::from)
                    .collect(),
                "to_bool" => from_flags(np::astype::<bool>(&f(0))),
                other => panic!("unknown astype case {other}"),
            }
        }
        "tobytes" => {
            let ints: Vec<i64> = a[0].iter().map(|&w| w as i64).collect();
            let written = match tag {
                "float64" => np::tobytes(&f(0)),
                "float32" => np::tobytes(&np::astype::<f32>(&f(0))),
                "int64" => np::view_u8(&ints),
                "uint8" => np::tobytes(&np::astype::<u8>(&ints)),
                other => panic!("unknown tobytes case {other}"),
            };
            written.into_iter().map(u64::from).collect()
        }
        "maximum_accumulate_axis" => {
            from_floats(matrix(&a[0], &a[1]).maximum_accumulate(count(2)).toArray())
        }
        "minimum_accumulate_axis" => {
            from_floats(matrix(&a[0], &a[1]).minimum_accumulate(count(2)).toArray())
        }
        "add_reduceat_axis" => from_floats(
            matrix(&a[0], &a[1])
                .add_reduceat(&places(&a[2]), count(3))
                .toArray(),
        ),
        "maximum_reduceat_axis" => from_floats(
            matrix(&a[0], &a[1])
                .maximum_reduceat(&places(&a[2]), count(3))
                .toArray(),
        ),
        "nanmax" => one(np::nanmax(&f(0))),
        "nanmin" => one(np::nanmin(&f(0))),
        "max_initial" => one(np::max_initial(&f(0), scalar(1))),
        "min_initial" => one(np::min_initial(&f(0), scalar(1))),
        "drawdown" => {
            let seen = np::drawdown(&f(0), scalar(1));
            assert_eq!(np::max_drawdown(&f(0)).to_bits(), seen.deepest.to_bits());
            from_floats(vec![seen.deepest, seen.total, seen.below as f64])
        }
        "drawdown_from" => from_floats(walked(&f(0), scalar(1), scalar(2))),
        "roll_bits" => {
            let set = flags(&a[0]);
            let mut words = vec![0_u64; set.len().div_ceil(64)];
            for i in (0..set.len()).filter(|&i| set[i]) {
                words[i / 64] |= 1 << (i % 64);
            }
            let rolled = np::roll_bits(&words, set.len(), count(1), a[2][0] as i64 as isize);
            (0..set.len())
                .map(|i| (rolled[i / 64] >> (i % 64)) & 1)
                .collect()
        }
        "nnls" => {
            let (x, norm) = np::nnls(&matrix(&a[0], &a[1]), &f(2));
            from_floats(np::append(&x, norm))
        }
        "lstsq" | "lstsq_rcond" => {
            let (a0, b0) = (matrix(&a[0], &a[1]), matrix(&a[2], &a[3]));
            let (x, residuals, rank, s) = if function == "lstsq" {
                np::linalg::lstsq(&a0, &b0)
            } else {
                np::linalg::lstsq_rcond(&a0, &b0, scalar(4))
            };
            from_floats([vec![rank as f64], x.toArray(), residuals, s].concat())
        }
        other => panic!("fixture names function {other}, which this test cannot call"),
    }
}

/// The `bitorder` a case's tag starts with.
fn order_of(tag: &str) -> &str {
    tag.split('_').next().unwrap_or(tag)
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
        let (gv, wv) = (f64::from_bits(g), f64::from_bits(w));
        g == w
            || (case.approximate && g != NAN_WORD && w != NAN_WORD && ulps_apart(g, w) <= ULPS)
            || (case.relative > 0.0 && (gv - wv).abs() <= case.relative * wv.abs().max(1.0))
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
fn the_variants_beyond_numpy_defaults() {
    let closest = np::bisect_with(|v| v * v - 2.0, 0.0, 2.0, 0.0, 0.0, 200).expect("a root");
    assert!(
        (closest - 2.0_f64.sqrt()).abs() <= 2.0 * f64::EPSILON,
        "{closest}"
    );
    let days = [3_u32, 7, 7, 12];
    assert_eq!(np::searchsorted_ord(&days, &7, "left"), 1);
    assert_eq!(np::searchsorted_ord(&days, &7, "right"), 3);
    assert_eq!(
        np::searchsorted_ord(&["ant", "bee"], &"cat", np::Side::Left),
        2
    );
    assert_eq!(np::max_drawdown(&[]), 0.0);
    assert_eq!(np::max_drawdown(&[1.0, -3.0, 1.0, 4.0, -2.5]), 3.0);
    assert!(np::nanmax(&[f64::NAN, f64::NAN]).is_nan());
    // bits 1, 2, 3 of 0b1011 are 1, 0, 1; one place later within them: 1, 1, 0
    assert_eq!(np::roll_bits(&[0b1011], 4, 1, 1), [0b0110]);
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

fn bits(values: &[f64]) -> Vec<u64> {
    from_floats(values.to_vec())
}

#[test]
fn a_long_slice_maps_to_the_same_bits_as_its_elements() {
    let mut rng = uni::NumPyRng::new(11);
    let x: Vec<f64> = (0..100_000).map(|_| rng.randn() * 30.0).collect();
    let above: Vec<f64> = x.iter().map(|v| v.abs()).collect();
    let each = |f: fn(f64) -> f64, of: &[f64]| of.iter().map(|&v| f(v)).collect::<Vec<f64>>();
    assert_eq!(bits(&np::exp(&x)), bits(&each(np::exp, &x)));
    assert_eq!(bits(&np::expm1(&x)), bits(&each(np::expm1, &x)));
    assert_eq!(bits(&np::log(&above)), bits(&each(np::log, &above)));
    assert_eq!(bits(&np::log1p(&above)), bits(&each(np::log1p, &above)));
}

#[test]
fn the_fast_paths_agree_with_the_plain_definitions() {
    let mut rng = uni::NumPyRng::new(12);
    let mut x: Vec<f64> = (0..700)
        .map(|_| (rng.randn() * 4.0).round() / 2.0)
        .collect();
    x.extend([0.0, -0.0, 0.0, -0.0]);
    let mut by_hand = x.clone();
    by_hand.sort_by(f64::total_cmp);
    assert_eq!(bits(&np::sort(&x)), bits(&by_hand));
    let mut stable: Vec<usize> = (0..x.len()).collect();
    stable.sort_by(|&i, &j| x[i].partial_cmp(&x[j]).expect("no NaN"));
    assert_eq!(np::argsort(&x), stable);
    stable.sort_by(|&i, &j| x[j].partial_cmp(&x[i]).expect("no NaN"));
    assert_eq!(np::argsort_desc(&x), stable);

    let medians: Vec<f64> = (1..=x.len()).map(|n| np::median(&x[..n])).collect();
    let mads: Vec<f64> = (1..=x.len())
        .map(|n| np::median_abs_deviation(&x[..n], 1.0))
        .collect();
    assert_eq!(bits(&np::expanding_median(&x, 1)), bits(&medians));
    assert_eq!(bits(&np::expanding_mad(&x, 1)), bits(&mads));
    for q in [0.0, 12.5, 50.0, 99.0, 100.0] {
        let n = by_hand.len();
        let place = (n - 1) as f64 * (q / 100.0);
        let (lo, t) = (place.floor() as usize, place - place.floor());
        let (a, b) = (by_hand[lo], by_hand[(lo + 1).min(n - 1)]);
        let want = if t >= 0.5 {
            b - (b - a) * (1.0 - t)
        } else {
            a + (b - a) * t
        };
        assert_eq!(np::percentile(&x, q).to_bits(), want.to_bits(), "q = {q}");
    }

    let with_nan = [2.0, f64::NAN, 1.0, -f64::NAN];
    assert_eq!(
        bits(&np::sort(&with_nan)),
        [1.0_f64.to_bits(), 2.0_f64.to_bits(), NAN_WORD, NAN_WORD]
    );
    assert_eq!(np::argsort(&with_nan), [2, 0, 1, 3]);
    assert_eq!(
        bits(&np::expanding_median(&with_nan, 1)),
        [2.0_f64.to_bits(), NAN_WORD, NAN_WORD, NAN_WORD]
    );
}

/// NumPy's pairwise sum, written plainly.
fn plain_pairwise(a: &[f64]) -> f64 {
    if a.len() < 8 {
        return a.iter().fold(0.0, |s, &v| s + v);
    }
    if a.len() <= 128 {
        let mut r = a[..8].to_vec();
        let whole = a.len() - a.len() % 8;
        for i in 8..whole {
            r[i % 8] += a[i];
        }
        let head = ((r[0] + r[1]) + (r[2] + r[3])) + ((r[4] + r[5]) + (r[6] + r[7]));
        return a[whole..].iter().fold(head, |s, &v| s + v);
    }
    let half = a.len() / 2 - (a.len() / 2) % 8;
    plain_pairwise(&a[..half]) + plain_pairwise(&a[half..])
}

fn plain_larger(a: f64, b: f64) -> f64 {
    if a.is_nan() || a > b { a } else { b }
}

fn plain_smaller(a: f64, b: f64) -> f64 {
    if a.is_nan() || a < b { a } else { b }
}

/// The first NaN's position, else the first position nothing later beats.
fn plain_arg(x: &[f64], beats: impl Fn(f64, f64) -> bool) -> usize {
    x.iter().position(|v| v.is_nan()).unwrap_or_else(|| {
        (0..x.len()).fold(0, |best, i| if beats(x[i], x[best]) { i } else { best })
    })
}

fn plain_sign(v: f64) -> f64 {
    if v > 0.0 {
        1.0
    } else if v < 0.0 {
        -1.0
    } else if v == 0.0 {
        0.0
    } else {
        v
    }
}

/// A series long enough for every path that runs across cores, with ties and both zeros.
fn long_series(seed: u64, n: usize) -> Vec<f64> {
    let mut rng = uni::NumPyRng::new(seed);
    (0..n)
        .map(|i| {
            if i % 97 == 0 {
                if i % 2 == 0 { 0.0 } else { -0.0 }
            } else {
                (rng.randn() * 1000.0).round_ties_even() / 8.0
            }
        })
        .collect()
}

fn ascending(x: &[f64]) -> Vec<f64> {
    let mut sorted = x.to_vec();
    sorted.sort_by(f64::total_cmp);
    sorted
}

#[test]
fn a_long_slice_reduces_as_the_plain_definitions_do() {
    let n = 300_001;
    let x = long_series(21, n);
    let zeros: Vec<f64> = x.iter().map(|&v| if v > 0.0 { -v } else { v }).collect();
    let negated: Vec<f64> = zeros.iter().map(|v| -v).collect();
    let mut marked = x.clone();
    marked[123_456] = f64::NAN;
    marked[234_567] = -f64::NAN;
    marked[777] = f64::INFINITY;
    for series in [&x, &zeros, &negated, &marked] {
        let fold =
            |step: fn(f64, f64) -> f64| series[1..].iter().fold(series[0], |m, &v| step(m, v));
        assert_eq!(np::max(series).to_bits(), fold(plain_larger).to_bits());
        assert_eq!(np::min(series).to_bits(), fold(plain_smaller).to_bits());
        assert_eq!(np::argmax(series), plain_arg(series, |v, best| v > best));
        assert_eq!(np::argmin(series), plain_arg(series, |v, best| v < best));
        assert_eq!(
            np::sum(series).to_bits(),
            (0.0 + plain_pairwise(series)).to_bits()
        );
        let nan: Vec<bool> = series.iter().map(|v| v.is_nan()).collect();
        let finite: Vec<bool> = series.iter().map(|v| v.is_finite()).collect();
        assert_eq!(np::isnan(series), nan);
        assert_eq!(np::isfinite(series), finite);
        let held: Vec<usize> = (0..n).filter(|&i| series[i] != 0.0).collect();
        assert_eq!(np::count_nonzero(series), held.len());
        assert_eq!(np::nonzero(series), held);
    }
    let sorted = ascending(&x);
    assert_eq!(bits(&np::sort(&x)), bits(&sorted));
    assert_eq!(
        np::median(&x).to_bits(),
        np::mean(&[sorted[n / 2]]).to_bits()
    );
    let even = ascending(&x[..n - 1]);
    assert_eq!(
        np::median(&x[..n - 1]).to_bits(),
        np::mean(&[even[n / 2 - 1], even[n / 2]]).to_bits()
    );
    let y = long_series(22, n);
    let by_matrix = MatD::create([x.as_slice(), y.as_slice()].concat(), 2, n).corrcoef();
    assert_eq!(np::corrcoef(&x, &y).to_bits(), by_matrix.at(0, 1).to_bits());
}

#[test]
fn a_long_slice_maps_as_the_plain_definitions_do() {
    let n = 300_001;
    let mut x = long_series(23, n);
    let mut y = long_series(24, n);
    x[4321] = f64::NAN;
    y[54_321] = f64::NAN;
    x[99] = f64::NEG_INFINITY;
    let each = |f: &dyn Fn(f64) -> f64| x.iter().map(|&v| f(v)).collect::<Vec<f64>>();
    let pairs = |f: fn(f64, f64) -> f64| {
        x.iter()
            .zip(&y)
            .map(|(&a, &b)| f(a, b))
            .collect::<Vec<f64>>()
    };
    assert_eq!(bits(&np::maximum(&x, &y)), bits(&pairs(plain_larger)));
    assert_eq!(bits(&np::minimum(&x, &y)), bits(&pairs(plain_smaller)));
    assert_eq!(
        bits(&np::maximum(&x, 0.5)),
        bits(&each(&|v| plain_larger(v, 0.5)))
    );
    assert_eq!(
        bits(&np::clip(&x, -3.0, 2.5)),
        bits(&each(&|v| v.clamp(-3.0, 2.5)))
    );
    assert_eq!(bits(&np::abs(&x)), bits(&each(&f64::abs)));
    assert_eq!(bits(&np::sqrt(&x)), bits(&each(&f64::sqrt)));
    assert_eq!(bits(&np::square(&x)), bits(&each(&|v| v * v)));
    assert_eq!(bits(&np::sign(&x)), bits(&each(&|v| np::sign(v))));
    assert_eq!(
        bits(&np::nan_to_num(&x)),
        bits(&each(&|v| np::nan_to_num(v)))
    );
    assert_eq!(bits(&np::sign(&x)), bits(&each(&plain_sign)));
}

#[test]
fn a_long_slice_selects_as_the_plain_definitions_do() {
    let n = 300_001;
    let mut x = long_series(23, n);
    let y = long_series(24, n);
    let mask: Vec<bool> = x.iter().map(|&v| v > 0.0).collect();
    x[4321] = f64::NAN;
    let chosen: Vec<f64> = (0..n).map(|i| if mask[i] { x[i] } else { y[i] }).collect();
    assert_eq!(bits(&np::where_(&mask, &x, &y)), bits(&chosen));
    let kept: Vec<f64> = (0..n).filter(|&i| mask[i]).map(|i| x[i]).collect();
    assert_eq!(bits(&np::compress(&mask, &x)), bits(&kept));
    let held: Vec<usize> = (0..n).filter(|&i| mask[i]).collect();
    assert_eq!(np::nonzero(&mask), held);
    assert_eq!(np::count_nonzero(&mask), held.len());
    let running: Vec<f64> = x[..5000]
        .iter()
        .scan(0.0, |total, &v| {
            *total += v;
            Some(*total)
        })
        .collect();
    assert_eq!(bits(&np::cumsum(&x[..5000])), bits(&running));
}

#[test]
fn a_long_slice_sorts_and_searches_as_the_plain_definitions_do() {
    let n = 300_001;
    let mut x = long_series(23, n);
    let mut y = long_series(24, n);
    x[4321] = f64::NAN;
    y[54_321] = f64::NAN;
    x[99] = f64::NEG_INFINITY;

    let mut stable: Vec<usize> = (0..n).collect();
    stable.sort_by(|&i, &j| (y[i] + 0.0).total_cmp(&(y[j] + 0.0)));
    assert_eq!(np::argsort(&y), stable);
    let tied: Vec<f64> = x
        .iter()
        .map(|&v| {
            if v.is_finite() {
                (v / 40.0).floor()
            } else {
                0.0
            }
        })
        .collect();
    let mut by_two: Vec<usize> = (0..n).collect();
    by_two.sort_by(|&i, &j| {
        (tied[i] + 0.0)
            .total_cmp(&(tied[j] + 0.0))
            .then((y[i] + 0.0).total_cmp(&(y[j] + 0.0)))
    });
    assert_eq!(np::lexsort(&[&y, &tied]), by_two);
    let mut distinct = ascending(&tied);
    distinct.dedup_by(|a, b| a == b);
    assert_eq!(bits(&np::unique(&tied)), bits(&distinct));
    let finite: Vec<f64> = y.iter().copied().filter(|v| !v.is_nan()).collect();
    let ordered = np::sort(&finite);
    let probes = &x[..20_000];
    for side in ["left", "right"] {
        let one_by_one: Vec<usize> = probes
            .iter()
            .map(|&v| np::searchsorted(&ordered, v, side))
            .collect();
        assert_eq!(np::searchsorted(&ordered, probes, side), one_by_one);
    }
}

#[test]
fn bits_pack_and_unpack_as_the_plain_definitions_do() {
    let mut rng = uni::NumPyRng::new(25);
    for n in [0, 1, 7, 8, 9, 31, 32, 33, 63, 64, 65, 1003, 300_001] {
        for order in ["big", "little"] {
            let flags: Vec<bool> = (0..n).map(|_| rng.next_f64() < 0.4).collect();
            let place = |i: usize| if order == "big" { 7 - i } else { i };
            let packed: Vec<u8> = flags
                .chunks(8)
                .map(|chunk| {
                    chunk
                        .iter()
                        .enumerate()
                        .fold(0, |byte, (i, &flag)| byte | (u8::from(flag) << place(i)))
                })
                .collect();
            assert_eq!(np::packbits_order(&flags, order), packed, "{order} {n}");
            let unpacked: Vec<bool> = packed
                .iter()
                .flat_map(|&byte| (0..8).map(move |i| (byte >> place(i)) & 1 != 0))
                .collect();
            assert_eq!(
                np::unpackbits_order(&packed, order),
                unpacked,
                "{order} {n}"
            );
        }
    }
    let words: Vec<u64> = (0..300_001).map(|_| rng.next_u64()).collect();
    let counts: Vec<u8> = words
        .iter()
        .map(|w| u8::try_from(w.count_ones()).expect("at most 64"))
        .collect();
    assert_eq!(np::bitwise_count(&words), counts);
}

/// Where `v` goes in the ascending `a` by counting, NumPy's order (NaN last, the zeros equal).
fn plain_insertion(a: &[f64], v: f64, side: &str) -> usize {
    if v.is_nan() {
        if side == "right" {
            a.len()
        } else {
            a.iter().filter(|e| !e.is_nan()).count()
        }
    } else if side == "right" {
        a.iter().filter(|&&e| e <= v).count()
    } else {
        a.iter().filter(|&&e| e < v).count()
    }
}

#[test]
fn searchsorted_in_step_agrees_with_counting() {
    let mut rng = uni::NumPyRng::new(26);
    let mut drawn: Vec<f64> = (0..997)
        .map(|_| (rng.randn() * 8.0).round_ties_even() / 4.0)
        .collect();
    drawn.extend([0.0, -0.0, f64::INFINITY, f64::NEG_INFINITY]);
    let ordered = np::sort(&drawn);
    let tailed = [&ordered[..], &[f64::NAN, f64::NAN]].concat();
    let probes = [
        &drawn[..5],
        &[f64::NAN],
        &drawn[5..300],
        &[-0.0, 0.0, 1e300, -1e300, -f64::NAN],
        &drawn[300..340],
    ]
    .concat();
    let shapes: [&[f64]; 7] = [
        &ordered,
        &tailed,
        &[],
        &[1.0],
        &[f64::NAN],
        &[-0.0, 0.0, 0.0],
        &ordered[..17],
    ];
    for a in shapes {
        for side in ["left", "right"] {
            for n in (0..=40).chain([probes.len()]) {
                let plain: Vec<usize> = probes[..n]
                    .iter()
                    .map(|&v| plain_insertion(a, v, side))
                    .collect();
                assert_eq!(np::searchsorted(a, &probes[..n], side), plain, "{side} {n}");
            }
            for &v in &probes {
                assert_eq!(np::searchsorted(a, v, side), plain_insertion(a, v, side));
            }
        }
    }
    let long: Vec<f64> = (0..20_000)
        .map(|i| {
            if i % 4099 == 7 {
                f64::NAN
            } else {
                drawn[i % drawn.len()] + 0.125
            }
        })
        .collect();
    for side in ["left", "right"] {
        let plain: Vec<usize> = long
            .iter()
            .map(|&v| plain_insertion(&tailed, v, side))
            .collect();
        assert_eq!(np::searchsorted(&tailed, &long, side), plain, "long {side}");
    }
}

/// The positions that sort by the last key, ties by the one before it, then by position.
fn plain_lexsort(keys: &[&[f64]]) -> Vec<usize> {
    let n = keys.first().map_or(0, |k| k.len());
    let plain = |v: f64| if v.is_nan() { f64::NAN } else { v + 0.0 };
    let mut at: Vec<usize> = (0..n).collect();
    at.sort_by(|&i, &j| {
        keys.iter()
            .rev()
            .map(|k| plain(k[i]).total_cmp(&plain(k[j])))
            .find(|o| o.is_ne())
            .unwrap_or_else(|| i.cmp(&j))
    });
    at
}

#[test]
fn lexsort_of_any_count_of_keys_is_the_plain_stable_sort() {
    let mut rng = uni::NumPyRng::new(27);
    let normal: Vec<f64> = (0..1000).map(|_| rng.randn()).collect();
    let tied: Vec<f64> = normal.iter().map(|v| (v * 10.0).floor()).collect();
    let few: Vec<f64> = (0..1000).map(|_| rng.randn().round()).collect();
    let mut marked = tied.clone();
    marked[3] = f64::NAN;
    marked[5] = -f64::NAN;
    marked[7] = -0.0;
    let keys: [&[f64]; 5] = [&normal, &tied, &few, &marked, &few];
    for count in 0..=keys.len() {
        assert_eq!(
            np::lexsort(&keys[..count]),
            plain_lexsort(&keys[..count]),
            "{count} keys"
        );
    }
    assert_eq!(
        np::lexsort(&[&few[..], &marked]),
        plain_lexsort(&[&few, &marked])
    );
}

fn reference(name: &str) -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("../test-data/numpy-array-parity")
        .join(name)
}

#[test]
fn files_numpy_wrote_are_read() {
    let arrays = np::load(reference("reference.npz")).expect("load");
    let names: Vec<&str> = arrays.keys().map(String::as_str).collect();
    assert_eq!(names, ["a", "f", "flags", "i", "m", "small", "u"]);
    assert_eq!(arrays["a"].to_vec(), [0.0, 0.5, 1.0, 1.5, 2.0]);
    assert_eq!(arrays["m"].shape, [3, 4]);
    assert_eq!(arrays["m"].to_mat().at(2, 3), 11.25);
    assert_eq!(arrays["f"].data, [1.5, -2.25]);
    assert_eq!(arrays["i"].data, [-3.0, 1_099_511_627_776.0]);
    assert_eq!(arrays["small"].data, [-7.0, 7.0]);
    assert_eq!(arrays["flags"].data, [1.0, 0.0, 1.0]);
    assert_eq!(arrays["u"].data, [0.0, 255.0]);

    let single = np::load(reference("reference.npy")).expect("load");
    assert_eq!(single["arr_0"].shape, [2, 2]);
    assert_eq!(single["arr_0"].data, [1.0, -2.0, 3.5, 4.0]);

    let refused = np::load(reference("compressed.npz")).expect_err("a compressed member");
    assert!(
        refused.to_string().contains("np.savez_compressed"),
        "{refused}"
    );
}

#[test]
fn files_written_are_read_back() {
    let dir = tempfile::tempdir().expect("tempdir");
    let series = vec![1.5, -0.0, f64::NAN, f64::INFINITY];
    let table = MatD::create(vec![1.0, 2.0, 3.0, 4.0, 5.0, 6.0], 2, 3);
    let path = dir.path().join("out.npz");
    np::savez(
        &path,
        &[
            ("series", (&series).into()),
            ("table", (&table).into()),
            ("none", (&Vec::new()).into()),
        ],
    )
    .expect("savez");
    let back = np::load(&path).expect("load");
    assert_eq!(bits(&back["series"].data), bits(&series));
    assert_eq!(back["table"].shape, [2, 3]);
    assert_eq!(back["table"].to_mat().toArray(), table.toArray());
    assert_eq!(back["none"].shape, [0]);

    let one = dir.path().join("out.npy");
    np::save(&one, &table).expect("save");
    assert_eq!(np::load(&one).expect("load")["arr_0"], (&table).into());
    assert!(np::load(dir.path().join("absent.npz")).is_err());
}

#[test]
fn constructors_constants_and_casts() {
    assert_eq!(np::zeros::<np::float64>(3), [0.0; 3]);
    assert_eq!(np::ones::<np::int16>(2), [1_i16; 2]);
    assert_eq!(np::full(2, 7_u8), [7, 7]);
    let like = [4.0, 5.0];
    assert_eq!(np::zeros_like(&like), [0.0, 0.0]);
    assert_eq!(np::ones_like(&like), [1.0, 1.0]);
    assert_eq!(np::full_like(&like, 2.5), [2.5, 2.5]);
    assert_eq!(np::arange(4), [0, 1, 2, 3]);
    assert_eq!(np::array(&like), np::asarray(&like));
    assert!(np::INF.is_infinite() && np::NAN.is_nan());
    assert_eq!((np::PI, np::E), (std::f64::consts::PI, std::f64::consts::E));
}

#[test]
fn casts_take_the_nearest_value_of_the_type() {
    assert_eq!(np::astype::<np::int8>(&[300.0, -1.5]), [127_i8, -1]);
    assert_eq!(np::astype::<np::uint16>(&[70_000_i64]), [4464_u16]);
    assert_eq!(np::astype::<np::uint32>(&[-1.0]), [0_u32]);
    assert_eq!(np::astype::<np::uint64>(&[true, false]), [1_u64, 0]);
    assert_eq!(np::astype::<np::float32>(&[1_u8]), [1.0_f32]);
    assert_eq!(
        np::rankdata_by(&[2.0, 1.0, 2.0], np::RankMethod::Dense),
        [2.0, 1.0, 2.0]
    );
}

#[test]
fn shapes_flags_and_in_place_forms() {
    assert_eq!(np::hstack(&[&[1, 2][..], &[3][..]]), [1, 2, 3]);
    let rows = np::vstack(&[&[1.0, 2.0], &[3.0, 4.0]]);
    assert_eq!((rows.rows(), rows.cols(), rows.at(1, 0)), (2, 2, 3.0));
    let row = np::expand_dims(&[1.0, 2.0, 3.0], 0);
    let column = np::expand_dims(&[1.0, 2.0, 3.0], 1);
    assert_eq!((row.rows(), row.cols()), (1, 3));
    assert_eq!((column.rows(), column.cols(), column.at(2, 0)), (3, 1, 3.0));
    assert!(np::any(&[false, true]) && !np::any(&[false]) && !np::any(&[]));
    assert!(np::all(&[true, true]) && !np::all(&[true, false]) && np::all(&[]));

    let mut x = [-2.0, 0.5, 3.0, f64::NAN];
    np::maximum_inplace(&mut x, 0.0);
    assert_eq!(
        bits(&x),
        bits(&np::maximum(&[-2.0, 0.5, 3.0, f64::NAN], 0.0))
    );
    np::minimum_inplace(&mut x, &[1.0, 1.0, 1.0, 1.0]);
    assert_eq!(bits(&x), bits(&[0.0, 0.5, 1.0, f64::NAN]));
    let mut y = [-2.0, 0.5, 3.0];
    np::clip_inplace(&mut y, -1.0, 1.0);
    assert_eq!(y, np::clip(&[-2.0, 0.5, 3.0], -1.0, 1.0)[..]);

    let mut walk = np::DrawdownWalk::new(0.0, 0.5);
    [-1.0, 2.0, -0.25].into_iter().for_each(|s| walk.push(s));
    let seen: np::Drawdown = walk.summary();
    assert_eq!((seen.deepest, seen.total, seen.below), (1.0, 0.75, 1));
    let stored: np::NpArray = (&vec![1.0, 2.0]).into();
    assert_eq!(
        (stored.to_vec(), stored.to_mat().cols()),
        (vec![1.0, 2.0], 2)
    );
}

#[test]
fn lstsq_reads_a_view_as_its_elements() {
    let a = MatD::create(vec![2.0, 1.0, 1.0, 3.0, 0.5, -1.0, 4.0, 2.0], 2, 4);
    let b = MatD::create(vec![1.0, -2.0, 0.5, 3.0, 2.0, 1.0, -1.0, 0.0], 4, 2);
    let view = np::linalg::lstsq(&a.T(), &b);
    let copy = np::linalg::lstsq(&MatD::create(a.T().toArray(), 4, 2), &b);
    assert_eq!(bits(&view.0.toArray()), bits(&copy.0.toArray()));
    assert_eq!(
        (bits(&view.1), view.2, bits(&view.3)),
        (bits(&copy.1), copy.2, bits(&copy.3))
    );
}

#[test]
fn lstsq_takes_an_a_of_extreme_magnitude_through_a_power_of_two() {
    let pow2 = |e: i64| f64::from_bits(((1023 + e) as u64) << 52);
    let mut rng = uni::NumPyRng::new(5);
    for (m, n) in [(30, 4), (40, 12), (12, 12), (5, 9)] {
        let raw: Vec<f64> = (0..m * n).map(|_| rng.randn()).collect();
        let top = raw.iter().fold(0.0_f64, |t, v| t.max(v.abs()));
        let floor = f64::from_bits(top.to_bits() & 0x7ff0_0000_0000_0000);
        let unit: Vec<f64> = raw.iter().map(|v| v / floor).collect();
        let b = MatD::create((0..m * 2).map(|_| rng.randn()).collect(), m, 2);
        let (x, residuals, rank, s) = np::linalg::lstsq(&MatD::create(unit.clone(), m, n), &b);
        for e in [600, -600] {
            let scaled = MatD::create(unit.iter().map(|v| v * pow2(e)).collect(), m, n);
            let (xe, residuals_e, rank_e, s_e) = np::linalg::lstsq(&scaled, &b);
            let x_back: Vec<f64> = x.toArray().iter().map(|v| v * pow2(-e)).collect();
            let s_up: Vec<f64> = s.iter().map(|v| v * pow2(e)).collect();
            assert_eq!(bits(&xe.toArray()), bits(&x_back), "{m} x {n} at 2^{e}");
            assert_eq!(bits(&s_e), bits(&s_up));
            assert_eq!((bits(&residuals_e), rank_e), (bits(&residuals), rank));
        }
    }
}

#[test]
#[should_panic(expected = "lstsq: a holds a NaN or an infinity")]
fn lstsq_refuses_a_nan() {
    let a = MatD::create(vec![1.0, f64::NAN, 2.0, 3.0], 2, 2);
    let _solved = np::linalg::lstsq(&a, &MatD::create(vec![1.0, 2.0], 2, 1));
}

#[test]
#[should_panic(expected = "lstsq: b has 3 rows, a has 2")]
fn lstsq_refuses_b_of_other_rows() {
    let a = MatD::create(vec![1.0, 0.0, 2.0, 3.0], 2, 2);
    let _solved = np::linalg::lstsq(&a, &MatD::create(vec![1.0, 2.0, 3.0], 3, 1));
}
