//! Checks `estimate3prf` on a panel with missing values against `py/tprf3.py`, through
//! `test-data/tprf3-parity/python-missing-reference.txt` (written by
//! `py/gen_tprf3_missing_reference.py`; the Scala twin is `Tprf3MissingSuite`), and the
//! properties the procedures hold by construction.

#![allow(
    clippy::expect_used,
    clippy::panic,
    clippy::print_stderr,
    reason = "a missing or malformed fixture should abort the test loudly; the largest \
              difference from the reference is reported for the record"
)]

use std::collections::HashMap;
use std::fs;
use std::path::Path;
use std::path::PathBuf;

use ndarray::Array2;
use ndarray::s;
use uni::Estimate3prfOpts;
use uni::Proxies;
use uni::Tprf3Result;
use uni::estimate_3prf_oos_cv;
use uni::estimate_3prf_oos_rec;
use uni::estimate3prf;
use uni::forecast3prf;
use uni::forecast3prfWith;

/// The reference solves by least squares, the library by the normal equations.
const ATOL: f64 = 1e-9;
const RTOL: f64 = 1e-7;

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

fn missing_panel() -> Data {
    let dir = fixture_dir();
    Data {
        x: load_csv(&dir.join("missing_X.csv")),
        y: load_csv(&dir.join("missing_y.csv")),
        z: load_csv(&dir.join("missing_Z.csv")),
    }
}

fn complete_panel(tag: &str) -> Data {
    let dir = fixture_dir();
    Data {
        x: load_csv(&dir.join(format!("{tag}_X.csv"))),
        y: load_csv(&dir.join(format!("{tag}_y.csv"))),
        z: load_csv(&dir.join(format!("{tag}_Z.csv"))),
    }
}

/// Reference values keyed by `(case, field)`.
fn load_reference() -> HashMap<(String, String), f64> {
    let path = fixture_dir().join("python-missing-reference.txt");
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

fn opts(procedure: &str) -> Estimate3prfOpts {
    Estimate3prfOpts {
        procedure: procedure.to_string(),
        ..Estimate3prfOpts::default()
    }
}

fn recursive(mintrain: (i64, i64), pls: bool) -> Estimate3prfOpts {
    Estimate3prfOpts {
        mintrain,
        pls,
        ..opts("OOS Recursive")
    }
}

fn rolling(rollwin: (usize, usize, usize)) -> Estimate3prfOpts {
    Estimate3prfOpts {
        rollwin,
        ..opts("OOS Rolling")
    }
}

fn cross_val(window: (usize, usize)) -> Estimate3prfOpts {
    Estimate3prfOpts {
        window,
        ..opts("OOS Cross Val")
    }
}

/// `m` with column 3 set to `v` over its first `rows` rows.
fn held(m: &Array2<f64>, rows: usize, v: f64) -> Array2<f64> {
    let mut out = m.clone();
    out.slice_mut(s![..rows, 3]).fill(v);
    out
}

fn bits(m: &Array2<f64>) -> Vec<u64> {
    m.iter().map(|v| v.to_bits()).collect()
}

/// Largest |a − b| relative to the tolerance's scale, with NaN only against NaN.
fn deviation(got: f64, want: f64) -> Option<f64> {
    if got.is_nan() || want.is_nan() {
        return (got.is_nan() == want.is_nan()).then_some(0.0);
    }
    Some((got - want).abs())
}

fn close(got: f64, want: f64) -> bool {
    if got.is_nan() || want.is_nan() {
        return got.is_nan() == want.is_nan();
    }
    (got - want).abs() <= ATOL + RTOL * got.abs().max(want.abs())
}

#[test]
fn matches_python_on_a_panel_with_missing_values() {
    let d = missing_panel();
    let reference = load_reference();
    let given = Proxies::Given(&d.z);
    let constant = held(&d.x, 50, 2.0);
    let cases: Vec<(&str, &Array2<f64>, Proxies<'_>, Estimate3prfOpts)> = vec![
        ("isfull", &d.x, given, opts("IS Full")),
        ("isfull-auto2", &d.x, Proxies::Auto(2), opts("IS Full")),
        (
            "isfull-pls1",
            &d.x,
            Proxies::Auto(1),
            Estimate3prfOpts {
                pls: true,
                ..opts("IS Full")
            },
        ),
        ("oosrec", &d.x, given, recursive((60, 0), false)),
        ("oosrec-gap5", &d.x, given, recursive((60, 5), false)),
        (
            "oosrec-auto2",
            &d.x,
            Proxies::Auto(2),
            recursive((60, 3), false),
        ),
        (
            "oosrec-pls1",
            &d.x,
            Proxies::Auto(1),
            recursive((60, 3), true),
        ),
        ("ooscv01", &d.x, given, cross_val((0, 1))),
        ("ooscv25", &d.x, given, cross_val((2, 5))),
        ("roll", &d.x, given, rolling((40, 20, 0))),
        ("roll-gap4", &d.x, given, rolling((40, 20, 4))),
        ("roll-auto1", &d.x, Proxies::Auto(1), rolling((40, 15, 2))),
        ("const-oosrec", &constant, given, recursive((30, 3), false)),
        (
            "const-oosrec-pls1",
            &constant,
            Proxies::Auto(1),
            recursive((30, 3), true),
        ),
    ];
    let mut worst = (0.0_f64, String::new());
    for (tag, x, z, o) in &cases {
        let r: Tprf3Result = estimate3prf(&d.y, x, *z, o).expect(tag);
        let mut fields = vec![
            ("r2".to_string(), r.r_squared),
            ("enc".to_string(), r.encnew),
        ];
        fields.extend((0..r.forecasts.nrows()).map(|i| (format!("f{i}"), r.forecasts[[i, 0]])));
        fields.extend((0..r.rollfore.nrows()).map(|i| (format!("roll{i}"), r.rollfore[[i, 0]])));
        for (field, got) in fields {
            let want = *reference
                .get(&((*tag).to_string(), field.clone()))
                .unwrap_or_else(|| panic!("reference has no entry for {tag} {field}"));
            assert!(
                close(got, want),
                "{tag} {field}: got {got}, reference {want}"
            );
            let dev = deviation(got, want).unwrap_or(f64::INFINITY);
            if dev > worst.0 {
                worst = (dev, format!("{tag} {field}"));
            }
        }
    }
    eprintln!(
        "largest difference from py/tprf3.py: {:e} at {}",
        worst.0, worst.1
    );
}

#[test]
fn a_predictor_constant_over_a_window_is_left_out_as_a_missing_one_is() {
    let d = missing_panel();
    let constant = held(&d.x, 50, 2.0);
    let missing = held(&d.x, 55, f64::NAN);
    // training windows ending by row 50 see column 3 as constant or as missing
    for (z, pls) in [
        (Proxies::Given(&d.z), false),
        (Proxies::Auto(1), false),
        (Proxies::Auto(1), true),
    ] {
        let o = recursive((30, 3), pls);
        let with = estimate3prf(&d.y, &constant, z, &o)
            .expect("constant")
            .forecasts;
        let without = estimate3prf(&d.y, &missing, z, &o)
            .expect("missing")
            .forecasts;
        let rows = s![..55, ..];
        assert_eq!(
            bits(&with.slice(rows).to_owned()),
            bits(&without.slice(rows).to_owned()),
            "{z:?} pls={pls}"
        );
        assert!(!with[[40, 0]].is_nan());
    }
}

#[test]
fn on_complete_data_a_window_constant_predictor_is_left_out_as_a_missing_one_is() {
    let d = complete_panel("T100N10L2");
    for o in [recursive((30, 0), false), rolling((25, 15, 0))] {
        let fit = |x: &Array2<f64>| {
            estimate3prf(&d.y, x, Proxies::Given(&d.z), &o)
                .expect("fit")
                .forecasts
        };
        let with = fit(&held(&d.x, 70, 2.0));
        let without = fit(&held(&d.x, 72, f64::NAN));
        let rows = s![..72, ..];
        assert_eq!(
            bits(&with.slice(rows).to_owned()),
            bits(&without.slice(rows).to_owned()),
            "{}",
            o.procedure
        );
        assert!(!with[[60, 0]].is_nan());
    }
}

#[test]
fn a_predictor_constant_over_the_whole_sample_is_left_out_in_sample() {
    let d = missing_panel();
    let rows = d.x.nrows();
    let given = Proxies::Given(&d.z);
    let with =
        estimate3prf(&d.y, &held(&d.x, rows, 2.0), given, &opts("IS Full")).expect("constant");
    let without =
        estimate3prf(&d.y, &held(&d.x, rows, f64::NAN), given, &opts("IS Full")).expect("missing");
    assert_eq!(bits(&with.forecasts), bits(&without.forecasts));
    let c = complete_panel("T100N10L2");
    let given = Proxies::Given(&c.z);
    let with =
        estimate3prf(&c.y, &held(&c.x, 100, 2.0), given, &opts("IS Full")).expect("constant");
    let without =
        estimate3prf(&c.y, &held(&c.x, 100, f64::NAN), given, &opts("IS Full")).expect("missing");
    assert_eq!(bits(&with.forecasts), bits(&without.forecasts));
    assert!(with.forecasts.iter().all(|v| !v.is_nan()));
}

fn with_avar(o: Estimate3prfOpts) -> Estimate3prfOpts {
    Estimate3prfOpts {
        computeAvar: true,
        ..o
    }
}

/// `m` with cell `(r, c)` missing.
fn hole(m: &Array2<f64>, r: usize, c: usize) -> Array2<f64> {
    let mut out = m.clone();
    out[[r, c]] = f64::NAN;
    out
}

/// IS Full's `alpha` and `avar` are missing values in their shapes when an input value is
/// missing or a predictor is constant over the whole sample.
#[test]
fn alpha_and_avar_are_missing_values_when_the_fit_leaves_something_out() {
    let m = missing_panel();
    let c = complete_panel("T100N10L2");
    let constant = held(&c.x, c.x.nrows(), 2.0);
    let (y_hole, z_hole) = (hole(&c.y, 7, 0), hole(&c.z, 7, 1));
    let cases: Vec<(&str, &Array2<f64>, &Array2<f64>, Proxies<'_>)> = vec![
        ("missing", &m.y, &m.x, Proxies::Given(&m.z)),
        ("missing auto", &m.y, &m.x, Proxies::Auto(2)),
        ("constant", &c.y, &constant, Proxies::Given(&c.z)),
        ("constant auto", &c.y, &constant, Proxies::Auto(2)),
        ("y hole", &y_hole, &c.x, Proxies::Given(&c.z)),
        ("z hole", &c.y, &c.x, Proxies::Given(&z_hole)),
    ];
    for (tag, y, x, z) in cases {
        let (t, n) = x.dim();
        let r = estimate3prf(y, x, z, &with_avar(opts("IS Full"))).expect(tag);
        let alpha = r.alpha.expect(tag);
        let avar = r.avar.expect(tag);
        assert_eq!(
            (alpha.dim(), avar.alpha.dim(), avar.forecasts.dim()),
            ((n, 1), (n, n), (t, t)),
            "{tag}"
        );
        for v in [&alpha, &avar.alpha, &avar.forecasts] {
            assert!(v.iter().all(|e| e.is_nan()), "{tag}");
        }
    }
    let r = estimate3prf(&c.y, &c.x, Proxies::Given(&c.z), &opts("IS Full")).expect("IS Full");
    assert!(r.alpha.is_some_and(|a| a.iter().all(|e| !e.is_nan())));
    assert!(r.avar.is_none());
}

/// The out-of-sample procedures give neither `alpha` nor `avar`, the older entry points
/// included.
#[test]
fn the_out_of_sample_procedures_give_no_alpha_or_avar() {
    for d in [missing_panel(), complete_panel("T100N10L2")] {
        for (z, o) in [
            (Proxies::Given(&d.z), recursive((30, 0), false)),
            (Proxies::Auto(2), recursive((30, 2), false)),
            (Proxies::Given(&d.z), cross_val((2, 3))),
            (Proxies::Given(&d.z), rolling((25, 15, 0))),
            (Proxies::Auto(1), rolling((25, 15, 1))),
        ] {
            let r = estimate3prf(&d.y, &d.x, z, &with_avar(o.clone())).expect(&o.procedure);
            assert!(r.alpha.is_none() && r.avar.is_none(), "{}", o.procedure);
        }
        let rec = estimate_3prf_oos_rec(&d.y, &d.x, &d.z, 30).expect("oos_rec");
        let cv = estimate_3prf_oos_cv(&d.y, &d.x, &d.z, 2, 3).expect("oos_cv");
        for r in [rec, cv] {
            assert!(r.alpha.is_none() && r.avar.is_none());
        }
    }
}

#[test]
fn dropping_later_rows_leaves_earlier_forecasts_unchanged() {
    let keep = 70;
    let head = |m: &Array2<f64>| m.slice(s![..keep, ..]).to_owned();
    for d in [missing_panel(), complete_panel("T100N10L2")] {
        let (yh, xh, zh) = (head(&d.y), head(&d.x), head(&d.z));
        for o in [
            recursive((30, 3), false),
            recursive((30, 3), true),
            rolling((25, 15, 2)),
        ] {
            for (z, zcut) in [
                (Proxies::Auto(1), Proxies::Auto(1)),
                (Proxies::Given(&d.z), Proxies::Given(&zh)),
            ] {
                let whole = estimate3prf(&d.y, &d.x, z, &o).expect("whole").forecasts;
                let cut = estimate3prf(&yh, &xh, zcut, &o).expect("cut").forecasts;
                assert_eq!(bits(&head(&whole)), bits(&cut), "{} {z:?}", o.procedure);
            }
        }
    }
}

#[test]
fn a_rolling_window_is_the_expanding_window_of_the_panel_starting_there() {
    let d = missing_panel();
    let (width, min, gap, t) = (25, 15, 3, 60);
    let lo = t - width - gap;
    let tail = |m: &Array2<f64>| m.slice(s![lo.., ..]).to_owned();
    let (ys, xs, zs) = (tail(&d.y), tail(&d.x), tail(&d.z));
    let expanding = recursive((min as i64, gap as i64), false);
    for (z, zshift) in [
        (Proxies::Auto(1), Proxies::Auto(1)),
        (Proxies::Given(&d.z), Proxies::Given(&zs)),
    ] {
        let rolled = estimate3prf(&d.y, &d.x, z, &rolling((width, min, gap))).expect("rolling");
        let expanded = estimate3prf(&ys, &xs, zshift, &expanding).expect("expanding");
        let (a, b) = (rolled.forecasts[[t, 0]], expanded.forecasts[[t - lo, 0]]);
        assert!(!a.is_nan());
        assert_eq!(a.to_bits(), b.to_bits(), "{z:?}");
    }
}

/// The per-regression Recursive procedure against the batched downdate of
/// `estimate_3prf_oos_rec`, on complete data.
#[test]
fn gap_zero_matches_the_ungapped_recursive_function() {
    for tag in ["T100N10L2", "T140N12L3", "T60N25L2"] {
        let d = complete_panel(tag);
        let mt = d.y.nrows() / 2;
        let ours = estimate3prf(
            &d.y,
            &d.x,
            Proxies::Given(&d.z),
            &recursive((mt as i64, 0), false),
        )
        .expect("estimate3prf");
        let theirs = estimate_3prf_oos_rec(&d.y, &d.x, &d.z, mt).expect("oos_rec");
        let scale = theirs
            .forecasts
            .iter()
            .filter(|v| !v.is_nan())
            .fold(0.0_f64, |m, v| m.max(v.abs()));
        for (i, (a, b)) in ours.forecasts.iter().zip(&theirs.forecasts).enumerate() {
            assert_eq!(a.is_nan(), b.is_nan(), "{tag} row {i}");
            if !a.is_nan() {
                assert!(
                    (a - b).abs() <= 1e-12 * scale,
                    "{tag} row {i}: {a} against {b}"
                );
            }
        }
    }
}

/// `estimate_3prf_oos_rec` fits a window that leaves a predictor out, and any input with a
/// missing value, as `estimate3prf` does.
#[test]
fn the_ungapped_recursive_function_fits_what_its_batched_passes_cannot() {
    let d = complete_panel("T100N10L2");
    let x = held(&d.x, 70, 2.0);
    let ours = estimate3prf(&d.y, &x, Proxies::Given(&d.z), &recursive((30, 0), false))
        .expect("estimate3prf");
    let theirs = estimate_3prf_oos_rec(&d.y, &x, &d.z, 30).expect("oos_rec");
    // windows ending by row 70 see column 3 as constant
    let rows = s![..72, ..];
    assert_eq!(
        bits(&ours.forecasts.slice(rows).to_owned()),
        bits(&theirs.forecasts.slice(rows).to_owned())
    );
    assert!(!theirs.forecasts[[60, 0]].is_nan());

    let m = missing_panel();
    let ours = estimate3prf(&m.y, &m.x, Proxies::Given(&m.z), &recursive((60, 0), false))
        .expect("estimate3prf");
    let theirs = estimate_3prf_oos_rec(&m.y, &m.x, &m.z, 60).expect("oos_rec");
    assert_eq!(bits(&ours.forecasts), bits(&theirs.forecasts));
    assert_eq!(ours.encnew.to_bits(), theirs.encnew.to_bits());
}

/// On complete data IS Full and Cross Val with given proxies take the batched passes;
/// autoproxy takes the per-regression ones, and with one proxy its proxy is the target.
#[test]
fn batched_and_per_regression_passes_agree_on_complete_data() {
    let d = complete_panel("T100N10L2");
    for o in [opts("IS Full"), cross_val((0, 1)), cross_val((2, 3))] {
        let batched = estimate3prf(&d.y, &d.x, Proxies::Given(&d.y), &o).expect("given");
        let per_regression = estimate3prf(&d.y, &d.x, Proxies::Auto(1), &o).expect("auto");
        for (a, b) in batched.forecasts.iter().zip(&per_regression.forecasts) {
            assert!(
                (a - b).abs() <= 1e-12 * a.abs().max(1.0),
                "{}: {a} against {b}",
                o.procedure
            );
        }
    }
}

#[test]
fn forecast3prf_gives_estimate3prfs_forecasts() {
    let d = missing_panel();
    let given = Proxies::Given(&d.z);
    for (z, o) in [
        (given, rolling((40, 20, 4))),
        (given, recursive((60, 5), false)),
        (given, cross_val((2, 5))),
        (Proxies::Auto(2), recursive((60, 3), false)),
        (
            Proxies::Auto(1),
            Estimate3prfOpts {
                pls: true,
                ..rolling((40, 15, 2))
            },
        ),
    ] {
        let direct = estimate3prf(&d.y, &d.x, z, &o)
            .expect("estimate3prf")
            .forecasts;
        let wrapped = forecast3prfWith(&d.y, &d.x, z, &o).expect("forecast3prfWith");
        assert_eq!(bits(&direct), bits(&wrapped), "{}", o.procedure);
    }
    let direct = estimate3prf(&d.y, &d.x, given, &rolling((40, 20, 4))).expect("rolling");
    assert!(direct.forecasts[[44, 0]].is_nan() && !direct.forecasts[[45, 0]].is_nan());

    // the given-proxy form takes a gap and the default rolling window
    let gapped = forecast3prf(&d.y, &d.x, &d.z, "OOS Recursive", (0, 1), (60, 5)).expect("gap");
    let direct = estimate3prf(&d.y, &d.x, given, &recursive((60, 5), false)).expect("gap");
    assert_eq!(bits(&gapped), bits(&direct.forecasts));
    let rolled = forecast3prf(&d.y, &d.x, &d.z, "OOS Rolling", (0, 1), (-1, 0)).expect("rolling");
    let direct = estimate3prf(&d.y, &d.x, given, &rolling((30, 20, 0))).expect("rolling");
    assert_eq!(bits(&rolled), bits(&direct.forecasts));
}

#[test]
fn a_forecast_is_produced_wherever_enough_predictors_are_present() {
    let d = missing_panel();
    let r = estimate3prf(&d.y, &d.x, Proxies::Given(&d.z), &opts("IS Full")).expect("IS Full");
    assert_eq!(r.forecasts.iter().filter(|v| !v.is_nan()).count(), 120);
}

#[test]
fn refuses_what_it_cannot_fit() {
    let d = missing_panel();
    let given = Proxies::Given(&d.z);
    assert!(estimate3prf(&d.y, &d.x, given, &opts("IS Partial")).is_err());
    assert!(estimate3prf(&d.y, &d.x, given, &recursive((60, -1), false)).is_err());
    assert!(estimate3prf(&d.y, &d.x, Proxies::Auto(0), &opts("IS Full")).is_err());
    assert!(estimate3prf(&d.y, &d.x, Proxies::Auto(5), &recursive((60, 0), false)).is_err());
    let short = d.y.slice(s![..100, ..]).to_owned();
    assert!(estimate3prf(&short, &d.x, given, &opts("IS Full")).is_err());
}
