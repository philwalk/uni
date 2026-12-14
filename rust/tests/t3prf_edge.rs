//! Checks `estimate3prf` with one proxy on the edge panels `minobs_*.csv` and `degenerate_*.csv`
//! against `py/tprf3.py`, through `test-data/tprf3-parity/python-edge-reference.txt` (written by
//! `py/gen_tprf3_missing_reference.py`, which asserts the windows each edge falls in; the Scala twin
//! is `Tprf3EdgeSuite`): a pass-1 count one under the minimum and at it, with the target and with a
//! given proxy; forecast rows holding one fewer usable predictors than pass 2 needs and exactly as
//! many, pls included; a window whose pass 3 has one row; and predictors left out of a window for
//! holding no value, one value or equal values. A predictor left out of every window leaves every
//! result unchanged to the bit.

#![allow(
    clippy::expect_used,
    clippy::panic,
    clippy::print_stderr,
    reason = "a missing or malformed fixture should abort the test loudly; the largest \
              difference from the reference is reported for the record"
)]

use std::collections::HashMap;
use std::fs;
use std::path::PathBuf;

use ndarray::Array2;
use ndarray::Axis;
use ndarray::concatenate;
use ndarray::s;
use uni::Estimate3prfOpts;
use uni::Proxies;
use uni::Tprf3Result;
use uni::estimate3prf;

/// The reference solves by least squares, the library by the normal equations.
const ATOL: f64 = 1e-9;
const RTOL: f64 = 1e-7;

fn fixture_dir() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("../test-data/tprf3-parity")
        .canonicalize()
        .expect("test-data/tprf3-parity missing")
}

fn load_csv(name: &str) -> Array2<f64> {
    let path = fixture_dir().join(name);
    let text = fs::read_to_string(&path).unwrap_or_else(|e| panic!("read {}: {e}", path.display()));
    let rows: Vec<Vec<f64>> = text
        .lines()
        .filter(|l| !l.trim().is_empty())
        .map(|l| {
            l.split(',')
                .map(|v| v.trim().parse::<f64>().expect("parse f64"))
                .collect()
        })
        .collect();
    let (r, c) = (rows.len(), rows[0].len());
    Array2::from_shape_vec((r, c), rows.into_iter().flatten().collect())
        .expect("consistent row widths")
}

/// The minobs panel with its given proxy, and the degenerate panel.
struct Panels {
    mx: Array2<f64>,
    my: Array2<f64>,
    mz: Array2<f64>,
    dx: Array2<f64>,
    dy: Array2<f64>,
}

fn panels() -> Panels {
    Panels {
        mx: load_csv("minobs_X.csv"),
        my: load_csv("minobs_y.csv"),
        mz: load_csv("minobs_Z.csv"),
        dx: load_csv("degenerate_X.csv"),
        dy: load_csv("degenerate_y.csv"),
    }
}

/// Every `(case, field)` checked against the reference, and the largest difference seen.
struct Checker {
    reference: HashMap<(String, String), f64>,
    seen: usize,
    worst: (f64, String),
}

impl Checker {
    fn new() -> Self {
        let path = fixture_dir().join("python-edge-reference.txt");
        let text =
            fs::read_to_string(&path).unwrap_or_else(|e| panic!("read {}: {e}", path.display()));
        let reference = text
            .lines()
            .map(str::trim)
            .filter(|l| !l.is_empty() && !l.starts_with('#'))
            .filter_map(|l| {
                let mut it = l.split_whitespace();
                match (it.next(), it.next(), it.next()) {
                    (Some(tag), Some(field), Some(v)) => Some((
                        (tag.to_string(), field.to_string()),
                        v.parse().expect("parse f64"),
                    )),
                    _ => None,
                }
            })
            .collect();
        Self {
            reference,
            seen: 0,
            worst: (0.0, String::new()),
        }
    }

    fn check(&mut self, tag: &str, field: &str, got: f64) {
        let want = *self
            .reference
            .get(&(tag.to_string(), field.to_string()))
            .unwrap_or_else(|| panic!("reference has no entry for {tag} {field}"));
        let dev = if got.is_nan() || want.is_nan() {
            assert_eq!(
                got.is_nan(),
                want.is_nan(),
                "{tag} {field}: got {got}, reference {want}"
            );
            0.0
        } else {
            let d = (got - want).abs();
            assert!(
                d <= ATOL + RTOL * got.abs().max(want.abs()),
                "{tag} {field}: got {got}, reference {want}"
            );
            d
        };
        self.seen += 1;
        if dev > self.worst.0 {
            self.worst = (dev, format!("{tag} {field}"));
        }
    }

    fn report(&self, what: &str) {
        eprintln!(
            "{what}: {} values, largest difference from py/tprf3.py {:e} at {}",
            self.seen, self.worst.0, self.worst.1
        );
    }
}

fn recursive(mintrain: (i64, i64), pls: bool) -> Estimate3prfOpts {
    Estimate3prfOpts {
        procedure: "OOS Recursive".to_string(),
        mintrain,
        pls,
        ..Estimate3prfOpts::default()
    }
}

fn rolling(rollwin: (usize, usize, usize)) -> Estimate3prfOpts {
    Estimate3prfOpts {
        procedure: "OOS Rolling".to_string(),
        rollwin,
        ..Estimate3prfOpts::default()
    }
}

fn in_sample(pls: bool) -> Estimate3prfOpts {
    Estimate3prfOpts {
        pls,
        ..Estimate3prfOpts::default()
    }
}

fn cross_val(window: (usize, usize)) -> Estimate3prfOpts {
    Estimate3prfOpts {
        procedure: "OOS Cross Val".to_string(),
        window,
        ..Estimate3prfOpts::default()
    }
}

#[test]
fn edge_panels_match_python() {
    let p = panels();
    let given = Proxies::Given(&p.mz);
    let target = Proxies::Auto(1);
    let m = (&p.my, &p.mx);
    let d = (&p.dy, &p.dx);
    let cases = [
        ("minobs-auto1", m, target, recursive((10, 0), false)),
        ("minobs-given", m, given, recursive((10, 0), false)),
        ("minobs-given-mt6", m, given, recursive((6, 0), false)),
        ("minobs-pls1", m, target, recursive((10, 0), true)),
        ("degen-rec", d, target, recursive((20, 2), false)),
        ("degen-roll", d, target, rolling((16, 12, 2))),
    ];
    let mut ck = Checker::new();
    for (tag, (y, x), z, o) in &cases {
        let r = estimate3prf(y, x, *z, o).expect(tag);
        ck.check(tag, "r2", r.r_squared);
        ck.check(tag, "enc", r.encnew);
        for i in 0..r.forecasts.nrows() {
            ck.check(tag, &format!("f{i}"), r.forecasts[[i, 0]]);
            ck.check(tag, &format!("roll{i}"), r.rollfore[[i, 0]]);
        }
    }
    ck.report("edge panels");
}

/// `m` with the column `col(row)` inserted before column `at`.
fn with_column(m: &Array2<f64>, at: usize, col: impl Fn(usize) -> f64) -> Array2<f64> {
    let inserted = Array2::from_shape_fn((m.nrows(), 1), |(i, _)| col(i));
    concatenate(
        Axis(1),
        &[
            m.slice(s![.., ..at]),
            inserted.view(),
            m.slice(s![.., at..]),
        ],
    )
    .expect("same row count")
}

fn bits(r: &Tprf3Result) -> Vec<u64> {
    [r.r_squared, r.encnew]
        .into_iter()
        .chain(r.forecasts.iter().copied())
        .chain(r.rollfore.iter().copied())
        .map(f64::to_bits)
        .collect()
}

/// A kind of predictor left out of every window, and its value at each row.
type LeftOut = (&'static str, fn(usize) -> f64);

/// A predictor with no values, one value or equal values in every window: every procedure on the
/// degenerate panel with the target as proxy, and on the minobs panel with its given proxy (every
/// window of both holds a missing value), gives the bits it gives without that predictor.
#[test]
fn a_predictor_left_out_of_every_window_leaves_every_result_unchanged() {
    let p = panels();
    let target = Proxies::Auto(1);
    let given = Proxies::Given(&p.mz);
    let d = (&p.dy, &p.dx);
    let m = (&p.my, &p.mx);
    let procedures = [
        ("IS Full", d, target, in_sample(false)),
        ("IS Full pls", d, target, in_sample(true)),
        ("Recursive", d, target, recursive((20, 2), false)),
        ("Recursive pls", d, target, recursive((20, 2), true)),
        ("Rolling", d, target, rolling((16, 12, 2))),
        ("Cross Val", d, target, cross_val((2, 5))),
        ("IS Full given", m, given, in_sample(false)),
        ("Recursive given", m, given, recursive((10, 0), false)),
        ("Rolling given", m, given, rolling((12, 10, 0))),
        ("Cross Val given", m, given, cross_val((0, 1))),
    ];
    let kinds: [LeftOut; 3] = [
        ("no values", |_| f64::NAN),
        ("one value", |i| if i == 5 { 1.5 } else { f64::NAN }),
        ("equal values", |_| 0.1),
    ];
    for (kind, col) in kinds {
        for (name, (y, x), z, o) in &procedures {
            let without = estimate3prf(y, x, *z, o).expect(name);
            let with = estimate3prf(y, &with_column(x, 2, col), *z, o).expect(name);
            assert_eq!(bits(&with), bits(&without), "{kind}: {name}");
            assert!(
                without.forecasts.iter().any(|v| !v.is_nan()),
                "{kind}: {name}"
            );
        }
    }
}
