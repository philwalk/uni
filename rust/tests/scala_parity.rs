//! Checks the Rust port against the committed reference in
//! `test-data/tprf3-parity/`, produced by the Scala implementation.
//!
//! The Scala side (`uni.stats.Tprf3ParitySuite`) checks itself against the same
//! files, so the pair pins both implementations to one set of numbers without
//! either test needing the other language installed. A change that moves Rust's
//! results fails here; a change that moves only Scala's fails there.
//!
//! Regenerate the reference with `sbt "runMain uni.apps.Tprf3ParityGen"` — and
//! only when the values are meant to move.

#![allow(
    clippy::expect_used,
    clippy::panic,
    clippy::print_stderr,
    reason = "a missing or malformed fixture should abort the test loudly, not be handled; the \
              largest difference from the reference is reported for the record"
)]

use std::collections::HashMap;
use std::fs;
use std::path::Path;
use std::path::PathBuf;

use ndarray::Array2;
use ndarray::s;
use uni::Error;
use uni::Estimate3prfOpts;
use uni::Lm;
use uni::Pls3prfModel;
use uni::Proxies;
use uni::Tprf3Result;
use uni::estimate_3prf_is_full;
use uni::estimate_3prf_oos_cv;
use uni::estimate_3prf_oos_rec;
use uni::estimate3prf;
use uni::forecast3prf;
use uni::pls1Fit;
use uni::plsClosedForm;
use uni::t3prf;
use uni::tprfClosedForm;

/// Matches the fixtures written by Tprf3ParityGen.
const CASES: &[(usize, usize, usize)] = &[(100, 10, 2), (140, 12, 3), (60, 25, 2)];

/// Absolute floor plus relative term — a plain relative test is too harsh on
/// forecasts that land near zero. On these fixtures the two implementations
/// actually agree to ~3e-15 relative, so this leaves ~6 orders of headroom for
/// platform BLAS differences while still catching anything economically real.
const ATOL: f64 = 1e-12;
const RTOL: f64 = 1e-9;

fn fixture_dir() -> PathBuf {
    // CARGO_MANIFEST_DIR is <repo>/rust; the fixtures are shared with Scala.
    PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("../test-data/tprf3-parity")
        .canonicalize()
        .expect("test-data/tprf3-parity missing — regenerate with: sbt \"runMain uni.apps.Tprf3ParityGen\"")
}

fn load_csv(path: &Path) -> Array2<f64> {
    let text = fs::read_to_string(path).unwrap_or_else(|e| panic!("read {}: {e}", path.display()));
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
    let flat: Vec<f64> = rows.into_iter().flatten().collect();
    Array2::from_shape_vec((r, c), flat).expect("consistent row widths")
}

/// Reference values keyed by "<tag> <field>".
fn load_reference(dir: &Path) -> HashMap<String, f64> {
    let path = dir.join("scala-reference.txt");
    let text = fs::read_to_string(&path).unwrap_or_else(|e| panic!("read {}: {e}", path.display()));
    text.lines()
        .map(str::trim)
        .filter(|l| !l.is_empty() && !l.starts_with('#'))
        .filter_map(|l| {
            let mut it = l.split_whitespace();
            match (it.next(), it.next(), it.next()) {
                (Some(tag), Some(field), Some(v)) => {
                    Some((format!("{tag} {field}"), v.parse().expect("parse f64")))
                }
                _ => None,
            }
        })
        .collect()
}

fn close(a: f64, b: f64) -> bool {
    if a.is_nan() || b.is_nan() {
        a.is_nan() == b.is_nan()
    } else {
        (a - b).abs() <= ATOL + RTOL * a.abs().max(b.abs())
    }
}

fn check(reference: &HashMap<String, f64>, tag: &str, r: &Tprf3Result) {
    let cmp = |field: String, got: f64| {
        let key = format!("{tag} {field}");
        let want = *reference
            .get(&key)
            .unwrap_or_else(|| panic!("reference has no entry for {key}"));
        assert!(
            close(got, want),
            "{key}: got {got}, reference {want} (|delta|={})",
            (got - want).abs()
        );
    };
    cmp("r2".to_string(), r.r_squared);
    cmp("enc".to_string(), r.encnew);
    for i in 0..r.forecasts.nrows() {
        cmp(format!("f{i}"), r.forecasts[[i, 0]]);
    }
    for i in 0..r.rollfore.nrows() {
        cmp(format!("roll{i}"), r.rollfore[[i, 0]]);
    }
}

#[test]
fn matches_scala_reference() {
    let dir = fixture_dir();
    let reference = load_reference(&dir);

    for &(t, n, l) in CASES {
        let tag = format!("T{t}N{n}L{l}");
        let x = load_csv(&dir.join(format!("{tag}_X.csv")));
        let y = load_csv(&dir.join(format!("{tag}_y.csv")));
        let z = load_csv(&dir.join(format!("{tag}_Z.csv")));

        check(
            &reference,
            &format!("{tag}/isfull"),
            &estimate_3prf_is_full(&y, &x, &z).expect("IS Full"),
        );
        check(
            &reference,
            &format!("{tag}/oosrec"),
            &estimate_3prf_oos_rec(&y, &x, &z, t / 2).expect("OOS Recursive"),
        );
        check(
            &reference,
            &format!("{tag}/ooscv01"),
            &estimate_3prf_oos_cv(&y, &x, &z, 0, 1).expect("OOS Cross Val (0,1)"),
        );
        check(
            &reference,
            &format!("{tag}/ooscv23"),
            &estimate_3prf_oos_cv(&y, &x, &z, 2, 3).expect("OOS Cross Val (2,3)"),
        );
        check_closed(
            &reference,
            &format!("{tag}/closed"),
            &tprfClosedForm(&y, &x, &z).expect("tprfClosedForm"),
        );
        check_pls(
            &reference,
            &format!("{tag}/pls"),
            &plsClosedForm(&y, &x).expect("plsClosedForm"),
            &x,
        );

        // The wrappers are pinned through what they wrap: forecast3prf must
        // return exactly the isfull forecasts, and pls1Fit exactly the
        // plsClosedForm fit.
        let via_wrapper =
            forecast3prf(&y, &x, &z, "IS Full", (0, 1), (-1, 0)).expect("forecast3prf");
        let direct = estimate_3prf_is_full(&y, &x, &z)
            .expect("IS Full")
            .forecasts;
        assert_eq!(
            via_wrapper, direct,
            "{tag} forecast3prf != isfull forecasts"
        );

        let rows: Vec<Vec<f64>> = (0..x.nrows()).map(|i| x.row(i).to_vec()).collect();
        let ys: Vec<f64> = (0..y.nrows()).map(|i| y[[i, 0]]).collect();
        let via_arrays = pls1Fit(&rows, &ys).expect("pls1Fit");
        let via_mat = plsClosedForm(&y, &x).expect("plsClosedForm");
        assert_eq!(
            via_arrays.forecasts, via_mat.forecasts,
            "{tag} pls1Fit != plsClosedForm forecasts"
        );
    }
}

/// Matches `Tprf3ParityGen.avarCells`: the whole diagonal and a few cells off it.
fn avar_cells(n: usize) -> Vec<(usize, usize)> {
    let mut cells: Vec<(usize, usize)> = (0..n).map(|i| (i, i)).collect();
    cells.extend([
        (0, 1),
        (1, 0),
        (0, n - 1),
        (n - 1, 0),
        (n / 2, n / 3),
        (n / 3, n / 2),
    ]);
    cells
}

fn bits(m: Option<&Array2<f64>>) -> Vec<u64> {
    m.expect("alpha").iter().map(|v| v.to_bits()).collect()
}

/// IS Full's `alpha` with the given proxies and with two automatic ones, and `avar`.
#[test]
fn alpha_and_avar_match_scala_reference() {
    let dir = fixture_dir();
    let reference = load_reference(&dir);
    // largest absolute and relative differences, and where the relative one is
    let mut worst = (0.0_f64, 0.0_f64, String::new());
    let mut cmp = |key: String, got: f64| {
        let want = *reference
            .get(&key)
            .unwrap_or_else(|| panic!("reference has no entry for {key}"));
        let delta = (got - want).abs();
        assert!(
            close(got, want),
            "{key}: got {got}, reference {want} (|delta|={delta})"
        );
        let rel = delta / got.abs().max(want.abs()).max(f64::MIN_POSITIVE);
        worst.0 = worst.0.max(delta);
        if rel > worst.1 {
            (worst.1, worst.2) = (rel, key);
        }
    };
    let is_full = Estimate3prfOpts::default();
    let with_avar = Estimate3prfOpts {
        computeAvar: true,
        ..Estimate3prfOpts::default()
    };

    for &(t, n, l) in CASES {
        let tag = format!("T{t}N{n}L{l}");
        let x = load_csv(&dir.join(format!("{tag}_X.csv")));
        let y = load_csv(&dir.join(format!("{tag}_y.csv")));
        let z = load_csv(&dir.join(format!("{tag}_Z.csv")));

        let plain = estimate3prf(&y, &x, Proxies::Given(&z), &is_full).expect("IS Full");
        assert!(plain.avar.is_none(), "{tag}: avar without computeAvar");
        let alpha = plain.alpha.as_ref().expect("alpha");
        assert_eq!(alpha.dim(), (n, 1));
        for i in 0..n {
            cmp(format!("{tag}/alpha a{i}"), alpha[[i, 0]]);
        }

        let r = estimate3prf(&y, &x, Proxies::Given(&z), &with_avar).expect("IS Full, avar");
        assert_eq!(bits(r.alpha.as_ref()), bits(plain.alpha.as_ref()));
        let v = r.avar.as_ref().expect("avar");
        assert_eq!((v.alpha.dim(), v.forecasts.dim()), ((n, n), (t, t)));
        for (name, m) in [("aa", &v.alpha), ("af", &v.forecasts)] {
            for (i, j) in avar_cells(m.nrows()) {
                cmp(format!("{tag}/avar {name}{i}_{j}"), m[[i, j]]);
            }
        }

        let auto = estimate3prf(&y, &x, Proxies::Auto(2), &is_full).expect("IS Full, Auto(2)");
        let alpha = auto.alpha.as_ref().expect("alpha");
        for i in 0..n {
            cmp(format!("{tag}/auto2alpha a{i}"), alpha[[i, 0]]);
        }

        let older = estimate_3prf_is_full(&y, &x, &z).expect("IS Full");
        assert_eq!(bits(older.alpha.as_ref()), bits(plain.alpha.as_ref()));
        assert!(older.avar.is_none());
    }
    eprintln!(
        "largest difference from Scala's alpha and avar: {:e} absolute, {:e} relative (at {})",
        worst.0, worst.1, worst.2
    );
}

/// `x` with one missing value, at row 5 of column 3, as the reference's `t3prf-hole` rows.
fn with_hole(x: &Array2<f64>) -> Array2<f64> {
    let mut out = x.clone();
    out[[5, 3]] = f64::NAN;
    out
}

/// The largest absolute and relative differences seen, and where the relative one is.
type Worst = (f64, f64, String);

/// The pass state of `t3prf` and `tprfClosedForm`, in its shapes: every cell of `phi`, `sigma`
/// and `phiHat`, and `beta3`.
fn check_state(
    reference: &HashMap<String, f64>,
    tag: &str,
    r: &Tprf3Result,
    (t, n, l): (usize, usize, usize),
    worst: &mut Worst,
) {
    let beta3 = r.beta3.as_ref().expect("beta3");
    assert_eq!(
        [r.phi.dim(), r.sigma.dim(), r.phiHat.dim(), beta3.dim()],
        [(n, l), (t, l), (l + 1, n), (l + 1, 1)],
        "{tag}: pass-state shapes"
    );
    let cells = [("phi", &r.phi), ("sigma", &r.sigma), ("phiHat", &r.phiHat)]
        .into_iter()
        .flat_map(|(name, m)| {
            m.indexed_iter()
                .map(move |((i, j), &v)| (format!("{name}{i}_{j}"), v))
        })
        .chain(
            beta3
                .iter()
                .enumerate()
                .map(|(i, &v)| (format!("beta{i}"), v)),
        );
    for (field, got) in cells {
        let key = format!("{tag} {field}");
        let want = *reference
            .get(&key)
            .unwrap_or_else(|| panic!("reference has no entry for {key}"));
        assert!(
            close(got, want),
            "{key}: got {got}, reference {want} (|delta|={})",
            (got - want).abs()
        );
        if got.is_nan() {
            continue;
        }
        let delta = (got - want).abs();
        let rel = delta / got.abs().max(want.abs()).max(f64::MIN_POSITIVE);
        worst.0 = worst.0.max(delta);
        if rel > worst.1 {
            (worst.1, worst.2) = (rel, key);
        }
    }
}

/// `tprfClosedForm` and `t3prf` carry Scala's pass state (`t3prf` also with a missing value,
/// which Scala carries through); the procedures carry none, as in Scala.
#[test]
fn pass_state_matches_scala_reference() {
    let dir = fixture_dir();
    let reference = load_reference(&dir);
    let mut worst: Worst = (0.0, 0.0, String::new());
    for &(t, n, l) in CASES {
        let tag = format!("T{t}N{n}L{l}");
        let x = load_csv(&dir.join(format!("{tag}_X.csv")));
        let y = load_csv(&dir.join(format!("{tag}_y.csv")));
        let z = load_csv(&dir.join(format!("{tag}_Z.csv")));

        let closed = tprfClosedForm(&y, &x, &z).expect("tprfClosedForm");
        check_state(
            &reference,
            &format!("{tag}/closed"),
            &closed,
            (t, n, l),
            &mut worst,
        );
        for (name, xs) in [("t3prf", x.clone()), ("t3prf-hole", with_hole(&x))] {
            let r = t3prf(&y, &xs, &z).expect("t3prf");
            check_closed(&reference, &format!("{tag}/{name}"), &r);
            check_state(
                &reference,
                &format!("{tag}/{name}"),
                &r,
                (t, n, l),
                &mut worst,
            );
        }

        let is = estimate_3prf_is_full(&y, &x, &z).expect("IS Full");
        assert_eq!([is.phi.dim(), is.sigma.dim(), is.phiHat.dim()], [(0, 0); 3]);
        assert!(is.beta3.is_none());
    }
    eprintln!(
        "largest difference from Scala's pass state: {:e} absolute, {:e} relative (at {})",
        worst.0, worst.1, worst.2
    );
}

/// Closed-form rows carry no enc/rollfore.
fn check_closed(reference: &HashMap<String, f64>, tag: &str, r: &Tprf3Result) {
    let cmp = |field: String, got: f64| {
        let key = format!("{tag} {field}");
        let want = *reference
            .get(&key)
            .unwrap_or_else(|| panic!("reference has no entry for {key}"));
        assert!(
            close(got, want),
            "{key}: got {got}, reference {want} (|delta|={})",
            (got - want).abs()
        );
    };
    cmp("r2".to_string(), r.r_squared);
    for i in 0..r.forecasts.nrows() {
        cmp(format!("f{i}"), r.forecasts[[i, 0]]);
    }
}

/// PLS rows also pin the pass-3 coefficients and one raw-row prediction.
fn check_pls(reference: &HashMap<String, f64>, tag: &str, m: &Pls3prfModel, x: &Array2<f64>) {
    let cmp = |field: String, got: f64| {
        let key = format!("{tag} {field}");
        let want = *reference
            .get(&key)
            .unwrap_or_else(|| panic!("reference has no entry for {key}"));
        assert!(
            close(got, want),
            "{key}: got {got}, reference {want} (|delta|={})",
            (got - want).abs()
        );
    };
    cmp("r2".to_string(), m.rSquared);
    cmp("b0".to_string(), m.beta[[0, 0]]);
    cmp("b1".to_string(), m.beta[[1, 0]]);
    for i in 0..m.forecasts.nrows() {
        cmp(format!("f{i}"), m.forecasts[[i, 0]]);
    }
    cmp("pred0".to_string(), m.predict(&x.row(0).to_vec()));
}

/// `m` with a missing value at each (row, column) of `cells`, as `Tprf3ParityGen.withMissing`.
fn with_missing(m: &Array2<f64>, cells: &[(usize, usize)]) -> Array2<f64> {
    let mut out = m.clone();
    for &(r, c) in cells {
        out[[r, c]] = f64::NAN;
    }
    out
}

/// `x` with column 3 held at 0.1, as `Tprf3ParityGen.withConstant`.
fn with_constant(x: &Array2<f64>) -> Array2<f64> {
    let mut out = x.clone();
    out.column_mut(3).fill(0.1);
    out
}

fn nan_count(m: &Array2<f64>) -> f64 {
    m.iter().filter(|v| v.is_nan()).count() as f64
}

fn same_bits(a: &Array2<f64>, b: &Array2<f64>) -> bool {
    a.dim() == b.dim() && a.iter().zip(b).all(|(x, y)| x.to_bits() == y.to_bits())
}

/// Compares against the reference, keeping the largest absolute difference seen and the largest
/// relative one among values above 1e-9 (below it, as in a loading of a column of equal values,
/// both sides hold rounding noise).
struct Checker<'a> {
    reference: &'a HashMap<String, f64>,
    worst: Worst,
}

impl Checker<'_> {
    fn has(&self, tag: &str, field: &str) -> bool {
        self.reference.contains_key(&format!("{tag} {field}"))
    }

    fn cmp(&mut self, tag: &str, field: &str, got: f64) {
        let key = format!("{tag} {field}");
        let want = *self
            .reference
            .get(&key)
            .unwrap_or_else(|| panic!("reference has no entry for {key}"));
        assert!(
            close(got, want),
            "{key}: got {got}, reference {want} (|delta|={})",
            (got - want).abs()
        );
        if !got.is_nan() {
            let delta = (got - want).abs();
            let scale = got.abs().max(want.abs());
            self.worst.0 = self.worst.0.max(delta);
            if scale > 1e-9 && delta / scale > self.worst.1 {
                (self.worst.1, self.worst.2) = (delta / scale, key);
            }
        }
    }

    /// R², the count of forecasts present and the forecasts of rows 0, 5 and T−1.
    fn brief(&mut self, tag: &str, r: &Tprf3Result) {
        let t = r.forecasts.nrows();
        self.cmp(tag, "r2", r.r_squared);
        self.cmp(tag, "nfin", (t as f64) - nan_count(&r.forecasts));
        for i in [0, 5, t - 1] {
            self.cmp(tag, &format!("f{i}"), r.forecasts[[i, 0]]);
        }
    }

    /// The pass state with sigma at rows 0, 5, 7 and T−1, and the missing cells of each part.
    fn state_brief(&mut self, tag: &str, r: &Tprf3Result) {
        let t = r.sigma.nrows();
        let parts: [(&str, &Array2<f64>, Vec<usize>); 3] = [
            ("phi", &r.phi, (0..r.phi.nrows()).collect()),
            ("sigma", &r.sigma, vec![0, 5, 7, t - 1]),
            ("phiHat", &r.phiHat, (0..r.phiHat.nrows()).collect()),
        ];
        for (name, m, rows) in parts {
            for i in rows {
                for j in 0..m.ncols() {
                    self.cmp(tag, &format!("{name}{i}_{j}"), m[[i, j]]);
                }
            }
        }
        let b = r.beta3.as_ref().expect("beta3");
        for (i, &v) in b.iter().enumerate() {
            self.cmp(tag, &format!("beta{i}"), v);
        }
        for (name, m) in [
            ("phi", &r.phi),
            ("sigma", &r.sigma),
            ("phiHat", &r.phiHat),
            ("beta", b),
        ] {
            self.cmp(tag, &format!("nan{name}"), nan_count(m));
        }
    }

    /// The members the result derives, as `Tprf3ParityGen.appendDerived` writes them.
    fn derived(&mut self, tag: &str, r: &Tprf3Result, x_in: &Array2<f64>) {
        self.cmp(tag, "n", r.n() as f64);
        self.cmp(tag, "df", r.df());
        self.cmp(tag, "rss", r.rss());
        self.cmp(tag, "adjRsq", r.adjRsq());
        if self.has(tag, "dofthrows") {
            assert!(
                r.degreesOfFreedom().is_err(),
                "{tag}: Scala throws on degreesOfFreedom"
            );
        } else {
            self.cmp(tag, "dof", r.degreesOfFreedom().expect("degreesOfFreedom"));
        }
        let co = r.coefficients();
        self.cmp(tag, "ncoef", co.nrows() as f64);
        for i in 0..co.nrows() {
            self.cmp(tag, &format!("coef{i}"), co[[i, 0]]);
        }
        self.cmp(tag, "intercept", r.intercept());
        let p1 = r.pass1columnsRsquared();
        self.cmp(tag, "np1r2", p1.len() as f64);
        for (i, &v) in p1.iter().enumerate() {
            self.cmp(tag, &format!("p1r2_{i}"), v);
        }
        let xs = if r.X.nrows() > 0 { &r.X } else { x_in };
        let rows = [0, 5, xs.nrows() - 1];
        for i in rows {
            let row = xs.slice(s![i..=i, ..]).to_owned();
            self.cmp(tag, &format!("ey{i}"), r.estimateYhat(&row));
        }
        let col = xs.slice(s![0..1, ..]).t().to_owned();
        self.cmp(tag, "eyc0", r.estimateYhat(&col));
        for i in rows {
            for j in 0..r.X.ncols() {
                self.cmp(tag, &format!("X{i}_{j}"), r.X[[i, j]]);
            }
        }
    }

    fn lm(&mut self, tag: &str, m: &Lm) {
        self.cmp(tag, "nObs", m.nObs as f64);
        self.cmp(tag, "nCols", m.nCols as f64);
        self.cmp(tag, "nParams", m.nParams as f64);
        self.cmp(tag, "intercept", m.intercept_);
        for i in 0..m.coef_.nrows() {
            self.cmp(tag, &format!("coef{i}"), m.coef_[[i, 0]]);
        }
        self.cmp(tag, "rSquared", m.rSquared);
        self.cmp(tag, "dfResid", m.dfResid as f64);
        self.cmp(tag, "adjRs", m.adjRs);
    }

    /// Where the reference records `throws`, an error.
    fn throws<T>(&self, tag: &str, r: Result<T, Error>) {
        assert!(
            self.has(tag, "throws"),
            "{tag}: the reference records no throw"
        );
        assert!(r.is_err(), "{tag}: Scala throws");
    }
}

/// One fixture panel and its variants with a missing value, as `Tprf3ParityGen.appendMissing`
/// builds them.
struct Case {
    tag: String,
    dims: (usize, usize, usize),
    x: Array2<f64>,
    y: Array2<f64>,
    z: Array2<f64>,
    x_hole: Array2<f64>,
    y_hole: Array2<f64>,
    z_hole: Array2<f64>,
}

impl Case {
    fn load(dir: &Path, (t, n, l): (usize, usize, usize)) -> Self {
        let tag = format!("T{t}N{n}L{l}");
        let x = load_csv(&dir.join(format!("{tag}_X.csv")));
        let y = load_csv(&dir.join(format!("{tag}_y.csv")));
        let z = load_csv(&dir.join(format!("{tag}_Z.csv")));
        Self {
            x_hole: with_hole(&x),
            y_hole: with_missing(&y, &[(5, 0)]),
            z_hole: with_missing(&z, &[(5, 1)]),
            tag,
            dims: (t, n, l),
            x,
            y,
            z,
        }
    }
}

impl Checker<'_> {
    /// The members on the complete closed forms, `t3prf` with a hole and two procedures, and the
    /// copies of the inputs.
    fn members(&mut self, c: &Case) {
        let (tag, t) = (&c.tag, c.dims.0);
        let closed = tprfClosedForm(&c.y, &c.x, &c.z).expect("tprfClosedForm");
        let plain = t3prf(&c.y, &c.x, &c.z).expect("t3prf");
        self.derived(&format!("{tag}/closed"), &closed, &c.x);
        self.derived(&format!("{tag}/t3prf"), &plain, &c.x);
        let hole = t3prf(&c.y, &c.x_hole, &c.z).expect("t3prf, hole");
        self.derived(&format!("{tag}/t3prf-hole"), &hole, &c.x_hole);
        let is_full = estimate_3prf_is_full(&c.y, &c.x, &c.z).expect("IS Full");
        self.derived(&format!("{tag}/isfull"), &is_full, &c.x);
        let rec = estimate_3prf_oos_rec(&c.y, &c.x, &c.z, t / 2).expect("OOS Recursive");
        self.derived(&format!("{tag}/oosrec"), &rec, &c.x);
        assert_eq!(
            [is_full.X.dim(), is_full.y.dim(), is_full.Z.dim()],
            [(0, 0); 3]
        );
        for r in [&closed, &plain] {
            assert!(
                same_bits(&r.y, &c.y) && same_bits(&r.Z, &c.z),
                "{tag}: y and Z are the inputs"
            );
            assert!(
                same_bits(&r.X, &closed.X),
                "{tag}: t3prf and tprfClosedForm scale x alike"
            );
        }
        let constant_y = Array2::from_elem((t, 1), 5.0);
        assert_eq!(
            t3prf(&constant_y, &c.x, &c.z).expect("t3prf").to_string(),
            format!(
                "Tprf3Result(R²=0.0, n={t}, df={}.0, residuals=({t},1), y_hat=({t},1))",
                c.dims.2
            )
        );
    }

    /// `tprfClosedForm` and `t3prf` with one missing value in `x`, `y` or `z`.
    fn missing_values(&mut self, c: &Case) {
        let tag = &c.tag;
        for (name, xx, zz) in [("hole", &c.x_hole, &c.z), ("zhole", &c.x, &c.z_hole)] {
            let r = tprfClosedForm(&c.y, xx, zz).expect("tprfClosedForm, missing value");
            let tg = format!("{tag}/closed-{name}");
            self.brief(&tg, &r);
            check_state(self.reference, &tg, &r, c.dims, &mut self.worst);
            self.derived(&tg, &r, xx);
        }
        for name in ["closed", "t3prf"] {
            let fit = if name == "closed" {
                tprfClosedForm
            } else {
                t3prf
            };
            let (r, whole) = (
                fit(&c.y_hole, &c.x, &c.z).expect("y hole"),
                fit(&c.y, &c.x, &c.z).expect("complete"),
            );
            let tg = format!("{tag}/{name}-yhole");
            self.brief(&tg, &r);
            self.state_brief(&tg, &r);
            self.derived(&tg, &r, &c.x);
            assert!(
                same_bits(&r.phi, &whole.phi)
                    && same_bits(&r.sigma, &whole.sigma)
                    && same_bits(&r.phiHat, &whole.phiHat),
                "{tg}: passes 1 and 2 do not read y"
            );
        }
        let zr = t3prf(&c.y, &c.x, &c.z_hole).expect("t3prf, z hole");
        self.brief(&format!("{tag}/t3prf-zhole"), &zr);
        self.state_brief(&format!("{tag}/t3prf-zhole"), &zr);
        self.derived(&format!("{tag}/t3prf-zhole"), &zr, &c.x);
    }

    /// Row 7 or column 3 of `x` emptied, or left with L + 1 values.
    fn emptied(&mut self, c: &Case) {
        let ((t, n, l), x) = (c.dims, &c.x);
        let cells = |rows: std::ops::Range<usize>, cols: std::ops::Range<usize>| {
            let all: Vec<(usize, usize)> = rows
                .flat_map(|r| cols.clone().map(move |col| (r, col)))
                .collect();
            with_missing(x, &all)
        };
        let emptied = [
            ("rowgone", cells(7..8, 0..n)),
            ("colgone", cells(0..t, 3..4)),
            ("rowfit", cells(7..8, l + 1..n)),
            ("colfit", cells(l + 1..t, 3..4)),
        ];
        for (name, xx) in &emptied {
            let tg = format!("{}/closed-{name}", c.tag);
            if self.has(&tg, "throws") {
                self.throws(&tg, tprfClosedForm(&c.y, xx, &c.z));
            } else {
                let r = tprfClosedForm(&c.y, xx, &c.z).expect("tprfClosedForm, emptied");
                self.brief(&tg, &r);
                self.state_brief(&tg, &r);
            }
            let r = t3prf(&c.y, xx, &c.z).expect("t3prf, emptied");
            self.brief(&format!("{}/t3prf-{name}", c.tag), &r);
            self.state_brief(&format!("{}/t3prf-{name}", c.tag), &r);
        }
    }

    /// The closed forms on a column of equal values, the PLS forms on a missing value, and `Lm`.
    fn constant_pls_lm(&mut self, c: &Case) {
        let tag = &c.tag;
        let x_const = with_constant(&c.x);
        for (name, r) in [
            ("closed", tprfClosedForm(&c.y, &x_const, &c.z)),
            ("t3prf", t3prf(&c.y, &x_const, &c.z)),
        ] {
            let r = r.expect("constant column");
            check_closed(self.reference, &format!("{tag}/{name}-const"), &r);
            self.state_brief(&format!("{tag}/{name}-const"), &r);
        }
        check_pls(
            self.reference,
            &format!("{tag}/pls-const"),
            &plsClosedForm(&c.y, &x_const).expect("plsClosedForm, constant column"),
            &x_const,
        );
        for (name, yy, xx) in [("hole", &c.y, &c.x_hole), ("yhole", &c.y_hole, &c.x)] {
            self.throws(&format!("{tag}/pls-{name}"), plsClosedForm(yy, xx));
            let rows: Vec<Vec<f64>> = xx.rows().into_iter().map(|r| r.to_vec()).collect();
            let ys: Vec<f64> = yy.column(0).to_vec();
            self.throws(&format!("{tag}/pls1fit-{name}"), pls1Fit(&rows, &ys));
        }
        self.lm(
            &format!("{tag}/lm"),
            &Lm::new(&c.y, &c.z, true).expect("Lm"),
        );
        self.lm(
            &format!("{tag}/lm-noint"),
            &Lm::new(&c.y, &c.z, false).expect("Lm, no intercept"),
        );
        let z8 = with_missing(&c.z, &[(8, 0)]);
        self.lm(
            &format!("{tag}/lm-hole"),
            &Lm::new(&c.y_hole, &z8, true).expect("Lm, holes"),
        );
    }

    /// Regressions with fewer rows than coefficients, k = 1..L: `tprfClosedForm` with row 7 of `x`
    /// left with k predictors or column 3 with k values, and `Lm` on the first k rows of `y`; and
    /// the closed forms' `rollfore`.
    fn underdetermined(&mut self, c: &Case) {
        let ((t, n, l), tag) = (c.dims, &c.tag);
        for k in 1..=l {
            let row_short: Vec<(usize, usize)> = (k..n).map(|col| (7, col)).collect();
            let col_short: Vec<(usize, usize)> = (k..t).map(|r| (r, 3)).collect();
            for (name, cells) in [("rowshort", row_short), ("colshort", col_short)] {
                let tg = format!("{tag}/closed-{name}{k}");
                let r = tprfClosedForm(&c.y, &with_missing(&c.x, &cells), &c.z)
                    .expect("tprfClosedForm, fewer rows than coefficients");
                self.brief(&tg, &r);
                self.state_brief(&tg, &r);
            }
            let y_short = with_missing(&c.y, &(k..t).map(|r| (r, 0)).collect::<Vec<_>>());
            self.lm(
                &format!("{tag}/lm-short{k}"),
                &Lm::new(&y_short, &c.z, true).expect("Lm, fewer rows than coefficients"),
            );
        }
        for (name, r) in [
            ("closed", tprfClosedForm(&c.y, &c.x, &c.z)),
            ("closed-hole", tprfClosedForm(&c.y, &c.x_hole, &c.z)),
            ("t3prf", t3prf(&c.y, &c.x, &c.z)),
        ] {
            let (r, tg) = (r.expect("closed form"), format!("{tag}/{name}"));
            self.cmp(&tg, "rollrows", r.rollfore.nrows() as f64);
            self.cmp(&tg, "rollcols", r.rollfore.ncols() as f64);
            self.cmp(&tg, "rollnan", nan_count(&r.rollfore));
        }
    }
}

impl Checker<'_> {
    /// `Tprf3ParityGen.appendDegenerate`: one predictor under pass 2's floor (`few`), a repeated
    /// proxy (`dup`), a pass 1 with fewer rows than coefficients (`p1short`), the closed forms on
    /// as many proxies as predictors (`wide`) and `Lm` on the repeated proxy.
    fn degenerate(&mut self, c: &Case) {
        let ((t, _, l), tag) = (c.dims, &c.tag);
        let run = |x: &Array2<f64>, z: Proxies<'_>, procedure: &str, rollwin| {
            let opts = Estimate3prfOpts {
                procedure: procedure.to_string(),
                mintrain: ((t / 2) as i64, 0),
                rollwin,
                ..Estimate3prfOpts::default()
            };
            estimate3prf(&c.y, x, z, &opts)
        };
        let default_roll = Estimate3prfOpts::default().rollwin;
        let few = c.x.slice(s![.., ..=l]).to_owned();
        let few_hole = with_missing(&few, &[(5, 1)]);
        let z_dup =
            Array2::from_shape_fn((t, l), |(i, j)| c.z[[i, if j == l - 1 { 0 } else { j }]]);
        for (name, procedure) in [
            ("isfull", "IS Full"),
            ("oosrec", "OOS Recursive"),
            ("ooscv", "OOS Cross Val"),
            ("oosroll", "OOS Rolling"),
        ] {
            for (kind, x) in [("few", &few), ("few-hole", &few_hole)] {
                let r =
                    run(x, Proxies::Given(&c.z), procedure, default_roll).expect("below the floor");
                self.brief(&format!("{tag}/{kind}-{name}"), &r);
            }
            let tg = format!("{tag}/dup-{name}");
            let r = run(&c.x, Proxies::Given(&z_dup), procedure, default_roll);
            if self.has(&tg, "throws") {
                self.throws(&tg, r);
            } else {
                self.brief(&tg, &r.expect("a repeated proxy"));
            }
            let r = run(&c.x_hole, Proxies::Given(&z_dup), procedure, default_roll);
            self.brief(
                &format!("{tag}/dup-hole-{name}"),
                &r.expect("a repeated proxy, a hole"),
            );
        }
        let short: Vec<(usize, usize)> = (0..t).filter(|r| r % 12 != 0).map(|r| (r, 3)).collect();
        let r = run(
            &with_missing(&c.x, &short),
            Proxies::Auto(l),
            "OOS Rolling",
            (30, 2, 0),
        );
        self.brief(
            &format!("{tag}/p1short-oosroll"),
            &r.expect("a short pass 1"),
        );
        let wide = c.x.slice(s![.., ..l]).to_owned();
        self.throws(
            &format!("{tag}/closed-wide"),
            tprfClosedForm(&c.y, &wide, &c.z),
        );
        self.throws(&format!("{tag}/t3prf-wide"), t3prf(&c.y, &wide, &c.z));
        self.lm(
            &format!("{tag}/lm-dup"),
            &Lm::new(&c.y, &z_dup, true).expect("Lm, a repeated proxy"),
        );
    }
}

/// Designs under pass 2's floor, rank-deficient proxies, a pass 1 with fewer rows than
/// coefficients, and the closed forms' refusal of as many proxies as predictors.
#[test]
fn degenerate_designs_match_scala_reference() {
    let dir = fixture_dir();
    let reference = load_reference(&dir);
    let mut ck = Checker {
        reference: &reference,
        worst: (0.0, 0.0, String::new()),
    };
    for &dims in CASES {
        ck.degenerate(&Case::load(&dir, dims));
    }
    eprintln!(
        "largest difference from Scala's degenerate designs: {:e} absolute, {:e} relative (at {})",
        ck.worst.0, ck.worst.1, ck.worst.2
    );
}

/// What `Tprf3Result` derives, and its copies of `X`, `y` and `Z`; `tprfClosedForm` and `t3prf` on
/// a missing value in `x`, `y` or `z` and on emptied rows and columns, the three closed forms on a
/// column of equal values, `plsClosedForm` and `pls1Fit` on a missing value, and `Lm`.
#[test]
fn derived_members_missing_values_and_lm_match_scala_reference() {
    let dir = fixture_dir();
    let reference = load_reference(&dir);
    let mut ck = Checker {
        reference: &reference,
        worst: (0.0, 0.0, String::new()),
    };
    for &dims in CASES {
        let case = Case::load(&dir, dims);
        ck.members(&case);
        ck.missing_values(&case);
        ck.emptied(&case);
        ck.constant_pls_lm(&case);
    }
    eprintln!(
        "largest difference from Scala's derived members, missing-value fits and Lm: {:e} absolute, \
         {:e} relative (at {})",
        ck.worst.0, ck.worst.1, ck.worst.2
    );
}

/// `tprfClosedForm` and `Lm` with fewer rows than coefficients in a regression (the minimum-norm
/// solution), and the closed forms' `rollfore`.
#[test]
fn underdetermined_regressions_and_rollfore_match_scala_reference() {
    let dir = fixture_dir();
    let reference = load_reference(&dir);
    let mut ck = Checker {
        reference: &reference,
        worst: (0.0, 0.0, String::new()),
    };
    for &dims in CASES {
        ck.underdetermined(&Case::load(&dir, dims));
    }
    eprintln!(
        "largest difference from Scala's underdetermined fits: {:e} absolute, {:e} relative (at {})",
        ck.worst.0, ck.worst.1, ck.worst.2
    );
}
