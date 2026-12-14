//! Checks `estimate3prf` and `fit3prf` with five and six proxies, given and automatic, against
//! `py/tprf3.py`, through `test-data/tprf3-parity/python-manyproxy-reference.txt` (written by
//! `py/gen_tprf3_missing_reference.py`; the Scala twin is `Tprf3ManyProxySuite`), on the panel
//! with missing values and on the complete panel T60N25L2. The given proxies are the first five
//! or all six columns of `manyproxy_Z.csv`.

#![allow(
    clippy::expect_used,
    clippy::panic,
    clippy::print_stderr,
    reason = "a missing or malformed fixture should abort the test loudly; the largest \
              difference from the reference is reported for the record"
)]

use std::collections::HashMap;
use std::fs;
use std::ops::Range;
use std::path::PathBuf;

use ndarray::Array2;
use ndarray::s;
use uni::Estimate3prfOpts;
use uni::Proxies;
use uni::estimate3prf;
use uni::fit3prf;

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

/// The panel with missing values with the six proxies of `manyproxy_Z.csv`, and the complete
/// panel T60N25L2.
struct Panels {
    x: Array2<f64>,
    y: Array2<f64>,
    z6: Array2<f64>,
    z5: Array2<f64>,
    cx: Array2<f64>,
    cy: Array2<f64>,
}

fn panels() -> Panels {
    let z6 = load_csv("manyproxy_Z.csv");
    Panels {
        x: load_csv("missing_X.csv"),
        y: load_csv("missing_y.csv"),
        z5: z6.slice(s![.., ..5]).to_owned(),
        z6,
        cx: load_csv("T60N25L2_X.csv"),
        cy: load_csv("T60N25L2_y.csv"),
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
        let path = fixture_dir().join("python-manyproxy-reference.txt");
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

fn opts(procedure: &str) -> Estimate3prfOpts {
    Estimate3prfOpts {
        procedure: procedure.to_string(),
        ..Estimate3prfOpts::default()
    }
}

fn rec(mintrain: (i64, i64)) -> Estimate3prfOpts {
    Estimate3prfOpts {
        mintrain,
        ..opts("OOS Recursive")
    }
}

#[test]
fn five_and_six_proxies_match_python() {
    let p = panels();
    let (z5, z6) = (Proxies::Given(&p.z5), Proxies::Given(&p.z6));
    let (a5, a6) = (Proxies::Auto(5), Proxies::Auto(6));
    let pls = |o: Estimate3prfOpts| Estimate3prfOpts { pls: true, ..o };
    let m = (&p.y, &p.x);
    let c = (&p.cy, &p.cx);
    let cases = [
        ("isfull-z5", m, z5, opts("IS Full")),
        ("isfull-z6", m, z6, opts("IS Full")),
        ("isfull-auto5", m, a5, opts("IS Full")),
        ("isfull-auto6", m, a6, opts("IS Full")),
        ("isfull-pls5", m, a5, pls(opts("IS Full"))),
        ("oosrec-z5", m, z5, rec((60, 0))),
        ("oosrec-z6-gap3", m, z6, rec((60, 3))),
        ("oosrec-auto5", m, a5, rec((60, 3))),
        ("oosrec-auto6", m, a6, rec((60, 0))),
        ("oosrec-pls6", m, a6, pls(rec((60, 3)))),
        (
            "oosrec-auto6-r5",
            m,
            a6,
            Estimate3prfOpts {
                refit: 5,
                ..rec((60, 3))
            },
        ),
        (
            "ooscv-z6",
            m,
            z6,
            Estimate3prfOpts {
                window: (2, 5),
                ..opts("OOS Cross Val")
            },
        ),
        (
            "roll-z5",
            m,
            z5,
            Estimate3prfOpts {
                rollwin: (40, 20, 0),
                ..opts("OOS Rolling")
            },
        ),
        (
            "roll-auto5",
            m,
            a5,
            Estimate3prfOpts {
                rollwin: (40, 15, 2),
                ..opts("OOS Rolling")
            },
        ),
        ("t60-isfull-auto6", c, a6, opts("IS Full")),
        ("t60-rec-auto5", c, a5, rec((30, 0))),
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
        assert!(
            r.forecasts.iter().any(|v| !v.is_nan()),
            "{tag}: no forecasts"
        );
    }
    ck.report("five and six proxies");
}

type FitCase = (&'static str, Range<usize>, Option<usize>, bool, usize);

#[test]
fn fit3prf_with_five_and_six_proxies_matches_python() {
    let p = panels();
    // (tag, the window's rows, automatic proxies or the six given ones, pls, the pass-1 minimum)
    let cases: [FitCase; 3] = [
        ("fit-z6", 10..100, None, false, 10),
        ("fit-auto5", 20..110, Some(5), false, 30),
        ("fit-pls6", 0..90, Some(6), true, 40),
    ];
    let mut ck = Checker::new();
    for (tag, rows, auto, pls, min_obs) in cases {
        let cut = |a: &Array2<f64>| a.slice(s![rows.clone(), ..]).to_owned();
        let zw = cut(&p.z6);
        let z = auto.map_or(Proxies::Given(&zw), Proxies::Auto);
        let model = fit3prf(&cut(&p.y), &cut(&p.x), z, pls, min_obs).expect(tag);
        assert_eq!(model.phi.ncols(), auto.unwrap_or(6), "{tag}: proxies");
        let rows: Vec<Vec<f64>> = p.x.rows().into_iter().map(|r| r.to_vec()).collect();
        for (i, f) in model.predictAll(&rows).into_iter().enumerate() {
            ck.check(tag, &format!("p{i}"), f);
        }
        for (j, &b) in model.beta.iter().enumerate() {
            ck.check(tag, &format!("beta{j}"), b);
        }
        for (j, &s) in model.colStd.iter().enumerate() {
            ck.check(tag, &format!("std{j}"), s);
        }
        for ((i, k), &v) in model.phi.indexed_iter() {
            ck.check(tag, &format!("phi{i}_{k}"), v);
        }
    }
    ck.report("fit3prf with five and six proxies");
}
