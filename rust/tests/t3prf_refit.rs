//! Checks `estimate3prf`'s refit interval and `fit3prf`'s model against `py/tprf3.py`, through
//! `test-data/tprf3-parity/python-refit-reference.txt` (written by
//! `py/gen_tprf3_missing_reference.py`; the Scala twin is `Tprf3RefitSuite`), and against
//! `estimate3prf` itself on the panel with missing values and on the complete panel T100N10L2.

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
use std::path::Path;
use std::path::PathBuf;

use ndarray::Array2;
use ndarray::s;
use uni::Estimate3prfOpts;
use uni::Proxies;
use uni::Tprf3Model;
use uni::Tprf3Result;
use uni::estimate3prf;
use uni::fit3prf;
use uni::forecast3prfWith;

/// The reference solves by least squares, the library by the normal equations.
const ATOL: f64 = 1e-9;
const RTOL: f64 = 1e-7;

const RECURSIVE: &str = "OOS Recursive";
const ROLLING: &str = "OOS Rolling";

fn fixture_dir() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("../test-data/tprf3-parity")
        .canonicalize()
        .expect("test-data/tprf3-parity missing")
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
    Array2::from_shape_vec((r, c), rows.into_iter().flatten().collect())
        .expect("consistent row widths")
}

struct Data {
    x: Array2<f64>,
    y: Array2<f64>,
    z: Array2<f64>,
}

fn panel(tag: &str) -> Data {
    let dir = fixture_dir();
    Data {
        x: load_csv(&dir.join(format!("{tag}_X.csv"))),
        y: load_csv(&dir.join(format!("{tag}_y.csv"))),
        z: load_csv(&dir.join(format!("{tag}_Z.csv"))),
    }
}

/// `m` with column 3 held at 2.0 over its first `rows` rows, as the reference's `const-` cases.
fn held(m: &Array2<f64>, rows: usize) -> Array2<f64> {
    let mut out = m.clone();
    out.slice_mut(s![..rows, 3]).fill(2.0);
    out
}

/// The panel with missing values, the same with column 3 held constant over its first 50 rows,
/// the complete panel T100N10L2, and the same with column 3 held constant over its first 70.
struct Panels {
    m: Data,
    hx: Array2<f64>,
    c: Data,
    hcx: Array2<f64>,
}

fn panels() -> Panels {
    let (m, c) = (panel("missing"), panel("T100N10L2"));
    Panels {
        hx: held(&m.x, 50),
        hcx: held(&c.x, 70),
        m,
        c,
    }
}

/// Reference values keyed by `(case, field)`.
fn load_reference() -> HashMap<(String, String), f64> {
    let path = fixture_dir().join("python-refit-reference.txt");
    let text = fs::read_to_string(&path).unwrap_or_else(|e| panic!("read {}: {e}", path.display()));
    text.lines()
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
        .collect()
}

/// Every `(case, field)` checked against the reference, and the largest difference seen.
struct Checker {
    reference: HashMap<(String, String), f64>,
    seen: usize,
    worst: (f64, String),
}

impl Checker {
    fn new() -> Self {
        Self {
            reference: load_reference(),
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

fn opts(procedure: &str, pls: bool, refit: usize) -> Estimate3prfOpts {
    Estimate3prfOpts {
        procedure: procedure.to_string(),
        pls,
        refit,
        ..Estimate3prfOpts::default()
    }
}

fn rec(mintrain: (i64, i64), pls: bool, refit: usize) -> Estimate3prfOpts {
    Estimate3prfOpts {
        mintrain,
        ..opts(RECURSIVE, pls, refit)
    }
}

fn roll(rollwin: (usize, usize, usize), pls: bool, refit: usize) -> Estimate3prfOpts {
    Estimate3prfOpts {
        rollwin,
        ..opts(ROLLING, pls, refit)
    }
}

fn bits(v: f64) -> u64 {
    v.to_bits()
}

/// One Recursive or Rolling configuration.
struct Run<'a> {
    label: &'static str,
    y: &'a Array2<f64>,
    x: &'a Array2<f64>,
    z: Proxies<'a>,
    opts: Estimate3prfOpts,
}

fn run<'a>(
    label: &'static str,
    d: &'a Data,
    x: &'a Array2<f64>,
    z: Proxies<'a>,
    opts: Estimate3prfOpts,
) -> Run<'a> {
    Run {
        label,
        y: &d.y,
        x,
        z,
        opts,
    }
}

impl Run<'_> {
    fn est(&self, refit: usize) -> Tprf3Result {
        let o = Estimate3prfOpts {
            refit,
            ..self.opts.clone()
        };
        estimate3prf(self.y, self.x, self.z, &o).expect(self.label)
    }

    fn recursive(&self) -> bool {
        self.opts.procedure == RECURSIVE
    }

    fn rows(&self) -> usize {
        self.y.nrows()
    }

    /// The first forecast row.
    fn first(&self) -> usize {
        if self.recursive() {
            (self.opts.mintrain.0 + 1 + self.opts.mintrain.1) as usize
        } else {
            self.opts.rollwin.0 + 1 + self.opts.rollwin.2
        }
    }

    /// The training rows of forecast row `t`.
    fn span(&self, t: usize) -> Range<usize> {
        if self.recursive() {
            0..t - 1 - self.opts.mintrain.1 as usize
        } else {
            let (width, _, gap) = self.opts.rollwin;
            t - width - gap..t - 1 - gap
        }
    }

    /// The fit the procedure makes for forecast row `t`, as a model.
    fn model(&self, t: usize) -> Tprf3Model {
        let rows = self.span(t);
        let cut = |m: &Array2<f64>| m.slice(s![rows.clone(), ..]).to_owned();
        let (min_obs, zw) = match self.z {
            Proxies::Auto(_) if self.recursive() => (self.opts.mintrain.0 as usize, None),
            Proxies::Auto(_) => (self.opts.rollwin.1, None),
            Proxies::Given(z) => (10, Some(cut(z))),
        };
        let z = zw.as_ref().map_or(self.z, Proxies::Given);
        fit3prf(&cut(self.y), &cut(self.x), z, self.opts.pls, min_obs).expect(self.label)
    }

    fn row(&self, t: usize) -> Vec<f64> {
        self.x.row(t).to_vec()
    }
}

/// The refit cases of `python-refit-reference.txt`.
fn reference_runs(p: &Panels) -> Vec<Run<'_>> {
    let (m, c, hx) = (&p.m, &p.c, &p.hx);
    let (mz, cz, a1) = (Proxies::Given(&m.z), Proxies::Given(&c.z), Proxies::Auto(1));
    vec![
        run("rec-r5", m, &m.x, mz, rec((60, 0), false, 5)),
        run("rec-gap5-r21", m, &m.x, mz, rec((60, 5), false, 21)),
        run(
            "rec-auto2-r5",
            m,
            &m.x,
            Proxies::Auto(2),
            rec((60, 3), false, 5),
        ),
        run("rec-pls1-r21", m, &m.x, a1, rec((60, 3), true, 21)),
        run("roll-r5", m, &m.x, mz, roll((40, 20, 0), false, 5)),
        run("roll-gap4-r21", m, &m.x, mz, roll((40, 20, 4), false, 21)),
        run("roll-auto1-r5", m, &m.x, a1, roll((40, 15, 2), false, 5)),
        run("roll-pls1-r5", m, &m.x, a1, roll((40, 15, 2), true, 5)),
        run("const-rec-r5", m, hx, mz, rec((30, 3), false, 5)),
        run("const-rec-pls1-r21", m, hx, a1, rec((30, 3), true, 21)),
        run(
            "const-roll-auto1-r5",
            m,
            hx,
            a1,
            roll((25, 15, 0), false, 5),
        ),
        run("t100-rec-r5", c, &c.x, cz, rec((30, 0), false, 5)),
        run("t100-rec-auto1-r21", c, &c.x, a1, rec((30, 2), false, 21)),
        run(
            "t100-roll-gap2-r5",
            c,
            &c.x,
            cz,
            roll((25, 15, 2), false, 5),
        ),
        run(
            "t100-roll-pls1-r21",
            c,
            &c.x,
            a1,
            roll((25, 15, 0), true, 21),
        ),
    ]
}

#[test]
fn refit_matches_python_on_every_case() {
    let p = panels();
    let mut ck = Checker::new();
    for r in reference_runs(&p) {
        let tag = r.label;
        let res = estimate3prf(r.y, r.x, r.z, &r.opts).expect(tag);
        ck.check(tag, "r2", res.r_squared);
        ck.check(tag, "enc", res.encnew);
        for i in 0..res.forecasts.nrows() {
            ck.check(tag, &format!("f{i}"), res.forecasts[[i, 0]]);
            ck.check(tag, &format!("roll{i}"), res.rollfore[[i, 0]]);
        }
    }
    ck.report("refit cases");
}

/// One `fit3prf` case: its model's forecast of every row of `x`, `beta`, `colStd` and `phi`.
fn check_model(ck: &mut Checker, tag: &str, model: &Tprf3Model, x: &Array2<f64>) {
    let rows: Vec<Vec<f64>> = x.rows().into_iter().map(|r| r.to_vec()).collect();
    let column = model.predictAllMat(x);
    assert_eq!(column.dim(), (x.nrows(), 1), "{tag}: predictAllMat shape");
    for (i, p) in model.predictAll(&rows).into_iter().enumerate() {
        assert_eq!(
            column[[i, 0]].to_bits(),
            p.to_bits(),
            "{tag}: predictAllMat row {i}"
        );
        ck.check(tag, &format!("p{i}"), p);
    }
    for (j, &b) in model.beta.iter().enumerate() {
        ck.check(tag, &format!("beta{j}"), b);
    }
    for (j, &s) in model.colStd.iter().enumerate() {
        ck.check(tag, &format!("std{j}"), s);
    }
    for ((i, k), &p) in model.phi.indexed_iter() {
        ck.check(tag, &format!("phi{i}_{k}"), p);
    }
}

/// A `fit3prf` case: its window's rows, `L` automatic proxies or the given ones, `pls` and
/// the pass-1 minimum.
struct FitCase {
    rows: Range<usize>,
    auto: Option<usize>,
    pls: bool,
    min_obs: usize,
}

fn fit_case(rows: Range<usize>, auto: Option<usize>, pls: bool, min_obs: usize) -> FitCase {
    FitCase {
        rows,
        auto,
        pls,
        min_obs,
    }
}

#[test]
fn fit3prf_matches_python_on_every_case() {
    let p = panels();
    let (m, c) = (&p.m, &p.c);
    let cases = [
        ("fit-given", m, &m.x, fit_case(10..90, None, false, 10)),
        ("fit-auto2", m, &m.x, fit_case(20..110, Some(2), false, 30)),
        ("fit-pls1", m, &m.x, fit_case(0..80, Some(1), true, 40)),
        ("const-fit", m, &p.hx, fit_case(0..50, None, false, 10)),
        (
            "t100-fit-auto1",
            c,
            &c.x,
            fit_case(0..70, Some(1), false, 30),
        ),
    ];
    let mut ck = Checker::new();
    for (tag, d, x, fc) in cases {
        let cut = |a: &Array2<f64>| a.slice(s![fc.rows.clone(), ..]).to_owned();
        let zw = cut(&d.z);
        let z = fc.auto.map_or(Proxies::Given(&zw), Proxies::Auto);
        let model = fit3prf(&cut(&d.y), &cut(x), z, fc.pls, fc.min_obs).expect(tag);
        check_model(&mut ck, tag, &model, x);
    }
    ck.report("fit3prf cases");
}

/// Recursive and Rolling configurations on the panel with missing values, at refit 1.
fn missing_runs(p: &Panels) -> Vec<Run<'_>> {
    let (m, hx) = (&p.m, &p.hx);
    let (mz, a1, a2) = (Proxies::Given(&m.z), Proxies::Auto(1), Proxies::Auto(2));
    vec![
        run("rec Z", m, &m.x, mz, rec((60, 0), false, 1)),
        run("rec Z gap 5", m, &m.x, mz, rec((60, 5), false, 1)),
        run("rec auto 2", m, &m.x, a2, rec((60, 3), false, 1)),
        run("rec pls", m, &m.x, a1, rec((40, 3), true, 1)),
        run("roll Z", m, &m.x, mz, roll((40, 20, 0), false, 1)),
        run("roll Z gap 4", m, &m.x, mz, roll((40, 20, 4), false, 1)),
        run("roll auto 1", m, &m.x, a1, roll((40, 15, 2), false, 1)),
        run("roll pls", m, &m.x, a1, roll((40, 15, 2), true, 1)),
        run("const rec Z", m, hx, mz, rec((30, 3), false, 1)),
        run("const rec pls", m, hx, a1, rec((30, 3), true, 1)),
        run("const roll auto 1", m, hx, a1, roll((25, 15, 0), false, 1)),
    ]
}

/// Recursive and Rolling configurations on the complete panel T100N10L2, at refit 1.
fn complete_runs(p: &Panels) -> Vec<Run<'_>> {
    let (c, hcx) = (&p.c, &p.hcx);
    let (cz, a1, a2) = (Proxies::Given(&c.z), Proxies::Auto(1), Proxies::Auto(2));
    vec![
        run("t100 rec Z", c, &c.x, cz, rec((30, 0), false, 1)),
        run("t100 rec Z gap 3", c, &c.x, cz, rec((30, 3), false, 1)),
        run("t100 rec auto 2", c, &c.x, a2, rec((30, 2), false, 1)),
        run("t100 rec pls", c, &c.x, a1, rec((30, 0), true, 1)),
        run("t100 roll Z", c, &c.x, cz, roll((25, 15, 2), false, 1)),
        run("t100 roll auto 1", c, &c.x, a1, roll((25, 15, 0), false, 1)),
        run("t100 roll pls", c, &c.x, a1, roll((25, 15, 0), true, 1)),
        run("t100 const rec Z", c, hcx, cz, rec((30, 0), false, 1)),
        run("t100 const roll Z", c, hcx, cz, roll((25, 15, 0), false, 1)),
    ]
}

fn runs(p: &Panels) -> Vec<Run<'_>> {
    let mut all = missing_runs(p);
    all.extend(complete_runs(p));
    all
}

#[test]
fn refit_1_is_the_default() {
    let p = panels();
    assert_eq!(Estimate3prfOpts::default().refit, 1);
    for r in runs(&p) {
        let plain = Estimate3prfOpts {
            refit: Estimate3prfOpts::default().refit,
            ..r.opts.clone()
        };
        let (a, b) = (
            r.est(1),
            estimate3prf(r.y, r.x, r.z, &plain).expect(r.label),
        );
        for (u, v) in a.forecasts.iter().zip(&b.forecasts) {
            assert_eq!(bits(*u), bits(*v), "{}", r.label);
        }
        for (u, v) in a.rollfore.iter().zip(&b.rollfore) {
            assert_eq!(bits(*u), bits(*v), "{}", r.label);
        }
        assert_eq!(bits(a.r_squared), bits(b.r_squared), "{}", r.label);
        assert_eq!(bits(a.encnew), bits(b.encnew), "{}", r.label);
    }
}

/// A refit row's forecast and every row's training mean at `refit` are those at 1.
fn assert_refit_rows_kept(r: &Run<'_>, base: &Tprf3Result, refit: usize) {
    let got = r.est(refit);
    let first = r.first();
    for t in 0..r.rows() {
        let (g, b) = (got.forecasts[[t, 0]], base.forecasts[[t, 0]]);
        let at = format!("{} refit {refit} row {t}", r.label);
        let (gr, br) = (got.rollfore[[t, 0]], base.rollfore[[t, 0]]);
        assert_eq!(bits(gr), bits(br), "{at}");
        if t < first {
            assert!(g.is_nan(), "{at}");
        } else if (t - first).is_multiple_of(refit) {
            assert_eq!(bits(g), bits(b), "{at}");
        }
    }
}

#[test]
fn a_refit_rows_forecast_and_every_training_mean_are_the_same_for_any_interval() {
    let p = panels();
    for r in runs(&p) {
        let base = r.est(1);
        for refit in [2, 5, 21] {
            assert_refit_rows_kept(&r, &base, refit);
        }
    }
}

#[test]
fn fit3prf_on_a_rows_training_window_gives_estimate3prfs_forecast_of_that_row() {
    let p = panels();
    let mut compared = 0;
    for r in runs(&p) {
        let f = r.est(1).forecasts;
        for t in r.first()..r.rows() {
            let (got, want) = (r.model(t).predict(&r.row(t)), f[[t, 0]]);
            assert_eq!(
                bits(got),
                bits(want),
                "{} row {t}: {got} vs {want}",
                r.label
            );
            compared += usize::from(!want.is_nan());
        }
    }
    eprintln!("fit3prf's model gives estimate3prf's forecast to the bit on {compared} rows");
}

/// Each row between refits at `refit` is the last refit row's model's forecast of it.
fn assert_rows_between_from_last_model(r: &Run<'_>, refit: usize) {
    let f = r.est(refit).forecasts;
    let first = r.first();
    let mut model: Option<Tprf3Model> = None;
    for t in first..r.rows() {
        if (t - first).is_multiple_of(refit) {
            model = Some(r.model(t));
            continue;
        }
        let last = model.as_ref().expect("a refit row before");
        let want = last.predict(&r.row(t));
        assert_eq!(
            bits(f[[t, 0]]),
            bits(want),
            "{} refit {refit} row {t}",
            r.label
        );
    }
}

#[test]
fn a_row_between_refits_is_forecast_by_the_last_refit_rows_model() {
    let p = panels();
    for r in runs(&p) {
        for refit in [5, 21] {
            assert_rows_between_from_last_model(&r, refit);
        }
    }
}

#[test]
fn forecast3prf_with_passes_refit_through() {
    let d = panel("missing");
    let a1 = Proxies::Auto(1);
    let o = roll((40, 15, 2), false, 5);
    let direct = estimate3prf(&d.y, &d.x, a1, &o).expect("estimate3prf");
    let wrapped = forecast3prfWith(&d.y, &d.x, a1, &o).expect("forecast3prfWith");
    for (a, b) in direct.forecasts.iter().zip(&wrapped) {
        assert_eq!(bits(*a), bits(*b));
    }
    let every = estimate3prf(&d.y, &d.x, a1, &roll((40, 15, 2), false, 1)).expect("refit 1");
    let differ = |(a, b): (&f64, &f64)| bits(*a) != bits(*b);
    assert!(direct.forecasts.iter().zip(&every.forecasts).any(differ));
}

#[test]
fn refit_is_at_least_1_and_1_outside_recursive_and_rolling() {
    let d = panel("missing");
    let given = Proxies::Given(&d.z);
    let fit = |o: &Estimate3prfOpts| estimate3prf(&d.y, &d.x, given, o);
    assert!(fit(&rec((60, 0), false, 0)).is_err());
    assert!(fit(&roll((40, 20, 0), false, 0)).is_err());
    assert!(fit(&opts("IS Full", false, 2)).is_err());
    assert!(fit(&opts("OOS Cross Val", false, 2)).is_err());
    assert!(fit(&opts("IS Full", false, 1)).is_ok());
}

#[test]
fn fit3prf_refuses_what_it_cannot_fit() {
    let d = panel("missing");
    let short = |m: &Array2<f64>| m.slice(s![..100, ..]).to_owned();
    let (ys, zs) = (short(&d.y), short(&d.z));
    let fit = |y: &Array2<f64>, z| fit3prf(y, &d.x, z, false, 10);
    assert!(fit(&d.y, Proxies::Auto(0)).is_err());
    assert!(fit(&d.y, Proxies::Auto(5)).is_err());
    assert!(fit(&ys, Proxies::Auto(1)).is_err());
    assert!(fit(&d.y, Proxies::Given(&zs)).is_err());
    assert!(fit(&d.y, Proxies::Auto(4)).is_ok());
}

fn head_fit(d: &Data, x: &Array2<f64>, rows: Range<usize>) -> Tprf3Model {
    let cut = |m: &Array2<f64>| m.slice(s![rows.clone(), ..]).to_owned();
    let z = cut(&d.z);
    fit3prf(&cut(&d.y), &cut(x), Proxies::Given(&z), false, 10).expect("fit3prf")
}

#[test]
fn a_predictor_left_out_of_the_window_has_no_loading_and_no_scale() {
    let d = panel("missing");
    let m = head_fit(&d, &held(&d.x, 50), 0..50);
    assert!(m.colStd[[0, 3]].is_nan());
    assert!(m.phi.row(3).iter().all(|v| v.is_nan()));
    assert!(!m.colStd[[0, 0]].is_nan() && !m.phi[[0, 0]].is_nan());
    // column 12 has no values before row 112
    assert!(m.colStd[[0, 12]].is_nan() && m.phi[[12, 0]].is_nan());
    let dims = (m.phi.dim(), m.beta.dim(), m.colStd.dim());
    assert_eq!(dims, ((14, 2), (3, 1), (1, 14)));
}

#[test]
fn predict_needs_l_plus_2_present_predictors_with_a_loading() {
    let d = panel("missing");
    let m = head_fit(&d, &d.x, 10..90);
    let value = |j: usize| {
        if j == 12 {
            f64::NAN
        } else {
            1.0 + 0.1 * j as f64
        }
    };
    let full: Vec<f64> = (0..d.x.ncols()).map(value).collect();
    assert!(!m.predict(&full).is_nan());
    let keep = |n: usize| -> Vec<f64> {
        let kept = |(j, &v): (usize, &f64)| if j < n { v } else { f64::NAN };
        full.iter().enumerate().map(kept).collect()
    };
    // columns 0..3 present: L + 2 = 4
    assert!(!m.predict(&keep(4)).is_nan());
    assert!(m.predict(&keep(3)).is_nan());
    assert!(m.predict(&[1.0, 2.0]).is_nan());
}

#[test]
fn the_models_fields_are_copies() {
    let d = panel("missing");
    let mut m = head_fit(&d, &d.x, 10..90);
    let row = d.x.row(95).to_vec();
    let want = m.predict(&row);
    m.phi[[0, 0]] = 99.0;
    m.beta[[0, 0]] = 99.0;
    m.colStd[[0, 0]] = 99.0;
    assert_eq!(bits(m.predict(&row)), bits(want));
}
