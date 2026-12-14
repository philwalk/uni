//! Three-Pass Regression Filter (Kelly & Pruitt, 2015).
//!
//! Ported to match `src/main/scala/uni/stats/Tprf3.scala` and `py/tprf3.py`,
//! which share the reference MATLAB's conventions: the recursive training window
//! is `[0, t-1-gap)`, the Cross Val drop block is clipped with signed arithmetic,
//! and the out-of-sample R² is measured against the prevailing training-window
//! mean (`rollfore`) rather than the full-sample mean.
//!
//! Missing values (NaN) in `y`, `x` or the proxies are allowed: each regression drops its
//! own incomplete rows, and a predictor whose values in a window are all equal is left out
//! of that window's fit as if missing there. Out-of-sample windows are scaled by their own
//! deviation alone. In IS Full and Cross Val with given proxies, a window without missing
//! values or a left-out predictor, with at least L + 2 predictors and a design of full rank,
//! takes the batched passes (`batched`); every other fit, and
//! every Recursive and Rolling window, is fitted regression by regression (`filter`), so no
//! Recursive or Rolling forecast reads a row after its own. [`fit3prf`] is one such fit,
//! returned as a [`Tprf3Model`].

#![allow(
    non_snake_case,
    reason = "the closed-form entry points mirror the Scala API name-for-name (the crate's \
              naming contract); this module's older snake_case entry points predate the \
              contract and keep their names."
)]

mod alpha;
mod batched;
mod closed;
mod derived;
mod filter;
mod lm;
mod solve;

use ndarray::Array1;
use ndarray::Array2;
use ndarray::ArrayView2;
use ndarray::Axis;
use ndarray::s;
use rayon::prelude::*;

use self::batched::CvWindow;
use self::batched::FullSample;
use self::batched::NormalEq;
use self::batched::mean_col;
use self::batched::nan_col;
use self::batched::std_cols_view;
pub use self::closed::Pls3prfModel;
pub use self::closed::pls1Fit;
pub use self::closed::plsClosedForm;
pub use self::closed::t3prf;
pub use self::closed::tprfClosedForm;
use self::filter::Model;
use self::filter::Panel;
use self::filter::Source;
use self::filter::Window;
pub use self::lm::Lm;
use crate::error::Error;

/// Minimum training observations per three-pass fit, matching the reference
/// implementations' `min_obs` / `minObs` default. Shorter windows yield a NaN
/// forecast instead of an ill-conditioned fit.
const MIN_OBS: usize = 10;

#[derive(Debug, Clone)]
pub struct Tprf3Result {
    pub forecasts: Array2<f64>,
    pub residuals: Array2<f64>,
    pub r_squared: f64,
    /// Prevailing (training-window) mean of `y` at each forecast origin — the
    /// benchmark series the out-of-sample R² is measured against. All-NaN for
    /// IS Full, which is scored against the full-sample mean instead.
    pub rollfore: Array2<f64>,
    /// Clark–McCracken ENC-NEW statistic; NaN except for OOS Recursive.
    pub encnew: f64,
    /// (N×1) Kelly & Pruitt's `alpha` from IS Full, `Wxz·(Wxz'·Sxx·Wxz)⁻¹·Wxz'·Xn'·J(T)·y` with
    /// `Xn` the predictors scaled to unit deviation, `Sxx = Xn'·J(T)·Xn`, `Wxz = J(N)·Xn'·J(T)·Z`
    /// and `Z` the proxies of the fit's last pass: the given ones, or under automatic proxies
    /// the target and the residuals of the passes before it. Missing values when an input value
    /// is missing or a predictor is constant over the whole sample; `None` for the out-of-sample
    /// procedures and the closed form.
    pub alpha: Option<Array2<f64>>,
    /// IS Full's asymptotic variances, with [`Estimate3prfOpts::computeAvar`]: missing values
    /// where `alpha` is, `None` otherwise.
    pub avar: Option<AvarEstimates>,
    /// ((L+1)×1) pass-3 coefficients: the intercept, then one slope per factor. Set by [`t3prf`]
    /// and [`tprfClosedForm`]; `None` from the procedures, as in Scala.
    pub beta3: Option<Array2<f64>>,
    /// (N×L) pass-1 loadings: each scaled predictor's slopes on the proxies. Set by [`t3prf`] and
    /// [`tprfClosedForm`]; 0×0 from the procedures, as in Scala.
    pub phi: Array2<f64>,
    /// (T×L) pass-2 factors: each row's slopes on `[1 | phi]`. Set as `phi` is.
    pub sigma: Array2<f64>,
    /// ((L+1)×N) pass-1 coefficients: the intercepts in the first row, `phi`'s transpose below.
    /// Set as `phi` is.
    pub phiHat: Array2<f64>,
    /// (T×N) the predictors as the passes read them, each column over its deviation (ddof 1; 1
    /// for a column with fewer than two values or all equal). Set as `phi` is; 0×0 from the
    /// procedures, as in Scala.
    pub X: Array2<f64>,
    /// (T×1) the target. Set as `X` is.
    pub y: Array2<f64>,
    /// (T×L) the proxies. Set as `X` is.
    pub Z: Array2<f64>,
}

/// Scala's `AvarEstimates`: the asymptotic covariances IS Full gives with
/// [`Estimate3prfOpts::computeAvar`].
#[derive(Debug, Clone)]
pub struct AvarEstimates {
    /// (N×N) asymptotic covariance of `alpha`.
    pub alpha: Array2<f64>,
    /// (T×T) asymptotic covariance of the forecasts.
    pub forecasts: Array2<f64>,
}

/// The proxies of [`estimate3prf`]: Scala's `Z: Either[Int, MatD]`.
#[derive(Clone, Copy, Debug)]
pub enum Proxies<'a> {
    /// Scala's `Left(L)`: `L` automatic proxies, the target and then each fit's residual.
    Auto(usize),
    /// Scala's `Right(z)`: a (T×L) proxy matrix.
    Given(&'a Array2<f64>),
}

/// The defaulted parameters of Scala's `estimate3prf` and `forecast3prf` (which has no
/// `computeAvar`); `default()` holds Scala's defaults.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Estimate3prfOpts {
    /// `"IS Full"`, `"OOS Recursive"`, `"OOS Cross Val"` or `"OOS Rolling"`.
    pub procedure: String,
    /// `(before, total)`: Cross Val drops `total` rows starting `before` rows ahead of the
    /// forecast row.
    pub window: (usize, usize),
    /// `(minSize, gap)` for Recursive; a negative `minSize` means `T/2`.
    pub mintrain: (i64, i64),
    /// `(winSize, minNonmissing, gap)` for Rolling.
    pub rollwin: (usize, usize, usize),
    /// The PLS form: no intercept in passes 1 and 2. Effective with [`Proxies::Auto`] only.
    pub pls: bool,
    /// IS Full only: also give the asymptotic variances, [`Tprf3Result::avar`].
    pub computeAvar: bool,
    /// Refit interval for Recursive and Rolling, at least 1 (1 elsewhere): the first forecast
    /// row and every `refit`-th row after it are fitted and forecast as with 1, and each row
    /// between is forecast by the last of those fits from its own raw predictors at that fit's
    /// scale, as [`Tprf3Model::predict`] gives it. A predictor without a loading there stays
    /// out until the next refit, and a fit with no loadings leaves its rows without forecasts.
    /// `rollfore` is each row's own training mean for any interval.
    pub refit: usize,
}

impl Default for Estimate3prfOpts {
    fn default() -> Self {
        Self {
            procedure: "IS Full".to_string(),
            window: (0, 1),
            mintrain: (-1, 0),
            rollwin: (30, 20, 0),
            pls: false,
            computeAvar: false,
            refit: 1,
        }
    }
}

/// Scala's `Tprf3Model`: the three-pass filter fitted on one window, from [`fit3prf`].
///
/// [`predict`](Self::predict) takes a raw predictor row: each value is scaled by the window's
/// column deviation, a missing value (NaN) is left out of that row's pass-2 regression, and a
/// predictor with no loading never enters it. The fields are copies; changing them does not
/// change the forecasts.
#[derive(Debug, Clone)]
pub struct Tprf3Model {
    /// (N×L) pass-1 loadings of the scaled predictors; a NaN row marks a predictor left out of
    /// the fit.
    pub phi: Array2<f64>,
    /// (L+1 × 1) pass-3 coefficients: the intercept, then one slope per factor.
    pub beta: Array2<f64>,
    /// (1×N) column std (ddof 1) over the window; NaN for a predictor constant there or with
    /// fewer than two values.
    pub colStd: Array2<f64>,
    fit: Model,
}

impl Tprf3Model {
    fn new(fit: Model) -> Self {
        let (sd, k) = (fit.deviations(), fit.factors());
        let loadings = fit.loadings();
        let coefficients = fit.coefficients();
        Self {
            phi: Array2::from_shape_fn((sd.len(), k), |(j, a)| loadings[j * k + a]),
            beta: Array2::from_shape_fn((k + 1, 1), |(a, _)| coefficients[a]),
            colStd: Array2::from_shape_fn((1, sd.len()), |(_, j)| sd[j]),
            fit,
        }
    }

    /// Forecast for one raw predictor row (NaN = missing): NaN when the row holds fewer than
    /// L + 2 (`pls`: L + 1) of the predictors that have a loading.
    ///
    /// Where the Scala original throws on a wrong-length row, this returns `NaN`.
    pub fn predict(&self, row: &[f64]) -> f64 {
        if row.len() != self.colStd.ncols() {
            return f64::NAN;
        }
        self.fit.predict(row)
    }

    /// Forecast for each raw predictor row.
    pub fn predictAll(&self, rows: &[Vec<f64>]) -> Vec<f64> {
        rows.iter().map(|r| self.predict(r)).collect()
    }

    /// Forecast for each row of a raw predictor matrix (rows × N), as a column: the Scala
    /// original's `predictAll(X: MatD)`. All NaN when `x` has the wrong number of columns,
    /// where Scala throws.
    pub fn predictAllMat(&self, x: &Array2<f64>) -> Array2<f64> {
        let out: Vec<f64> = x
            .rows()
            .into_iter()
            .map(|r| self.predict(&r.to_vec()))
            .collect();
        Array2::from_shape_fn((out.len(), 1), |(i, _)| out[i])
    }
}

// ── Scoring ─────────────────────────────────────────────────────────────────

/// In-sample R²: 1 − Σe² / Σ(y − ȳ)² over the rows with a fitted value.
fn is_full_r2(y: ArrayView2<'_, f64>, residuals: ArrayView2<'_, f64>) -> f64 {
    let idx: Vec<usize> = (0..y.nrows())
        .filter(|&i| !residuals[[i, 0]].is_nan())
        .collect();
    let mu = idx.iter().map(|&i| y[[i, 0]]).sum::<f64>() / idx.len() as f64;
    let sse: f64 = idx.iter().map(|&i| residuals[[i, 0]].powi(2)).sum();
    let syy: f64 = idx.iter().map(|&i| (y[[i, 0]] - mu).powi(2)).sum();
    1.0 - sse / syy
}

/// Out-of-sample R² against the prevailing training-window mean:
/// 1 − Σe² / Σ(y − rollfore)², over the rows where a forecast exists.
fn oos_r2(
    y: ArrayView2<'_, f64>,
    residuals: ArrayView2<'_, f64>,
    rollfore: ArrayView2<'_, f64>,
) -> f64 {
    let (mut sse, mut sst) = (0.0_f64, 0.0_f64);
    for i in 0..y.nrows() {
        let e = residuals[[i, 0]];
        if !e.is_nan() {
            sse += e * e;
            let d = y[[i, 0]] - rollfore[[i, 0]];
            sst += d * d;
        }
    }
    if sst != 0.0 {
        1.0 - sse / sst
    } else {
        f64::NAN
    }
}

/// Clark–McCracken ENC-NEW statistic, over rows where both series are present.
/// Argument order follows the reference implementations, which pass `rollfore`
/// as the first series and the forecast errors as the second.
fn encnew_stat(a: ArrayView2<'_, f64>, b: ArrayView2<'_, f64>) -> f64 {
    let idx: Vec<usize> = (0..a.nrows())
        .filter(|&i| !a[[i, 0]].is_nan() && !b[[i, 0]].is_nan())
        .collect();
    let p = idx.len() as f64;
    let num: f64 = idx
        .iter()
        .map(|&i| a[[i, 0]] * a[[i, 0]] - a[[i, 0]] * b[[i, 0]])
        .sum();
    let den: f64 = idx.iter().map(|&i| b[[i, 0]] * b[[i, 0]]).sum();
    p * num / den
}

/// How a procedure's forecasts are scored.
#[derive(Clone, Copy, PartialEq, Eq)]
enum Scoring {
    InSample,
    OutOfSample,
    Recursive,
}

fn assemble(
    y: &Array2<f64>,
    forecasts: Array2<f64>,
    rollfore: Array2<f64>,
    scoring: Scoring,
) -> Tprf3Result {
    let residuals = y - &forecasts;
    let r_squared = match scoring {
        Scoring::InSample => is_full_r2(y.view(), residuals.view()),
        Scoring::OutOfSample | Scoring::Recursive => {
            oos_r2(y.view(), residuals.view(), rollfore.view())
        }
    };
    let encnew = if scoring == Scoring::Recursive {
        encnew_stat(rollfore.view(), residuals.view())
    } else {
        f64::NAN
    };
    Tprf3Result {
        forecasts,
        residuals,
        r_squared,
        rollfore,
        encnew,
        alpha: None,
        avar: None,
        beta3: None,
        phi: Array2::zeros((0, 0)),
        sigma: Array2::zeros((0, 0)),
        phiHat: Array2::zeros((0, 0)),
        X: Array2::zeros((0, 0)),
        y: Array2::zeros((0, 0)),
        Z: Array2::zeros((0, 0)),
    }
}

// ── Dispatch between the batched and the per-regression passes ─────────────

fn complete(m: &Array2<f64>) -> bool {
    m.iter().all(|v| !v.is_nan())
}

fn column(v: Vec<f64>) -> Array2<f64> {
    Array1::from_vec(v).insert_axis(Axis(1))
}

fn panel_of(y: &Array2<f64>, x: &Array2<f64>, z: Proxies<'_>) -> Panel {
    let (zv, zcols) = match z {
        Proxies::Auto(_) => (Vec::new(), 0),
        Proxies::Given(m) => (m.iter().copied().collect(), m.ncols()),
    };
    let xv = x.iter().copied().collect();
    Panel::new(y.iter().copied().collect(), xv, x.ncols(), zv, zcols)
}

/// Forecasts and training means at `rows`, NaN elsewhere.
fn placed(t_total: usize, rows: &[usize], fitted: Vec<(f64, f64)>) -> (Array2<f64>, Array2<f64>) {
    let mut forecasts = nan_col(t_total);
    let mut rollfore = nan_col(t_total);
    for (&t, (f, roll)) in rows.iter().zip(fitted) {
        forecasts[[t, 0]] = f;
        rollfore[[t, 0]] = roll;
    }
    (forecasts, rollfore)
}

/// IS Full: the fitted series of one fit over the whole sample, each predictor scaled by
/// its whole-sample deviation, and the proxies of its last pass.
fn is_full(
    y: &Array2<f64>,
    x: &Array2<f64>,
    z: Proxies<'_>,
    source: Source,
) -> Result<(Array2<f64>, Array2<f64>), Error> {
    if let Proxies::Given(zm) = z
        && complete(y)
        && complete(x)
        && complete(zm)
    {
        let inv_sd = batched::inv_std_window(x.view());
        if inv_sd.iter().all(|v| !v.is_nan()) && !below_floor(x, zm) {
            match batched::t3prf_view(y.view(), x.view(), &inv_sd, zm.view(), None, MIN_OBS) {
                Ok(tail) => {
                    let fitted = tail.map_or_else(|| nan_col(y.nrows()), |tail| tail.fitted());
                    return Ok((fitted, zm.clone()));
                }
                // a rank-deficient design is fitted regression by regression
                Err(Error::SingularMatrix(_)) => {}
                Err(e) => return Err(e),
            }
        }
    }
    let l = proxy_count(z);
    let (fitted, proxies) = filter::in_sample(source, &panel_of(y, x, z));
    let last = Array2::from_shape_fn((y.nrows(), l), |(r, c)| proxies[r * l + c]);
    Ok((column(fitted), last))
}

/// The IS Full procedure: the fit, its score, `alpha` and, when `compute_avar`, `avar`.
fn in_sample(
    y: &Array2<f64>,
    x: &Array2<f64>,
    z: Proxies<'_>,
    source: Source,
    compute_avar: bool,
) -> Result<Tprf3Result, Error> {
    let (forecasts, last) = is_full(y, x, z, source)?;
    let mut r = assemble(y, forecasts, nan_col(y.nrows()), Scoring::InSample);
    let given_nan = matches!(z, Proxies::Given(m) if !complete(m));
    let input_nan = given_nan || !complete(y) || !complete(x);
    let (alpha, avar) = alpha::in_sample(y, x, last.view(), &r.residuals, input_nan, compute_avar)?;
    r.alpha = Some(alpha);
    r.avar = avar;
    Ok(r)
}

/// True when `x` has fewer columns than pass 2's floor, two more than the proxies: no row can
/// be forecast, which the per-regression path reports and the batched one does not test.
fn below_floor(x: &Array2<f64>, z: &Array2<f64>) -> bool {
    x.ncols() < z.ncols() + 2
}

/// A batched step whose design is rank deficient, as one left to the per-regression path.
fn or_per_regression<T>(step: Result<Option<T>, Error>) -> Result<Option<T>, Error> {
    match step {
        Err(Error::SingularMatrix(_)) => Ok(None),
        other => other,
    }
}

fn proxy_count(z: Proxies<'_>) -> usize {
    match z {
        Proxies::Auto(l) => l,
        Proxies::Given(m) => m.ncols(),
    }
}

/// What the predictors are related to in pass 1; `pls` applies to automatic proxies only.
fn source_of(z: Proxies<'_>, pls: bool) -> Source {
    match z {
        Proxies::Auto(factors) => Source::Target { factors, pls },
        Proxies::Given(_) => Source::Given,
    }
}

/// OOS Cross Val: each row forecast from a fit on every row outside its dropped block.
fn cross_val(
    y: &Array2<f64>,
    x: &Array2<f64>,
    z: Proxies<'_>,
    source: Source,
    (before, total): (usize, usize),
) -> Result<(Array2<f64>, Array2<f64>), Error> {
    let t_total = y.nrows();
    let folds: Vec<CvWindow> = (0..t_total)
        .map(|t| {
            // Signed arithmetic then clamp, as in the reference: a block starting
            // before row 0 is clipped, never wrapped.
            let lo_raw = t as i64 - before as i64;
            let lo = lo_raw.max(0) as usize;
            let hi = (lo_raw + total as i64).clamp(0, t_total as i64) as usize;
            CvWindow {
                t,
                lo,
                hi: hi.max(lo),
            }
        })
        .collect();
    let mut forecasts = nan_col(t_total);
    let mut rollfore = nan_col(t_total);
    let mut rest: Vec<(usize, usize, usize)> = Vec::new();
    match z {
        Proxies::Given(zm) if complete(y) && complete(x) && complete(zm) && !below_floor(x, zm) => {
            let pre = FullSample::new(x.view(), zm.view());
            let steps = folds
                .par_iter()
                .map(|&w| {
                    let step = batched::cv_step(&pre, x.view(), y.view(), w, MIN_OBS);
                    or_per_regression(step.map(|(f, roll)| f.map(|f| (f, roll))))
                })
                .collect::<Result<Vec<_>, Error>>()?;
            for (w, step) in folds.iter().zip(steps) {
                match step {
                    Some((f, roll)) => {
                        forecasts[[w.t, 0]] = f;
                        rollfore[[w.t, 0]] = roll;
                    }
                    None => rest.push((w.t, w.lo, w.hi)),
                }
            }
        }
        _ => rest = folds.iter().map(|w| (w.t, w.lo, w.hi)).collect(),
    }
    if !rest.is_empty() {
        let fitted = filter::cross_val(source, &panel_of(y, x, z), &rest);
        for (&(t, _, _), (f, roll)) in rest.iter().zip(fitted) {
            forecasts[[t, 0]] = f;
            rollfore[[t, 0]] = roll;
        }
    }
    Ok((forecasts, rollfore))
}

/// OOS Recursive and Rolling: the first forecast row and every `refit`-th row after it from a
/// fit on its own training window, each row between from the last of those fits.
fn out_of_sample(
    y: &Array2<f64>,
    x: &Array2<f64>,
    z: Proxies<'_>,
    source: Source,
    window: Window,
    refit: usize,
) -> Result<(Array2<f64>, Array2<f64>), Error> {
    let t_total = y.nrows();
    let rows: Vec<usize> = (window.first_row()..t_total).collect();
    let fits: Vec<usize> = rows.iter().copied().step_by(refit).collect();
    let fitted = filter::out_of_sample(source, &panel_of(y, x, z), window, &fits, refit);
    Ok(placed(t_total, &rows, fitted))
}

fn shape_check(y: &Array2<f64>, x: &Array2<f64>, z: Proxies<'_>) -> Result<(), Error> {
    let zm = match z {
        Proxies::Given(m) => Some(m),
        Proxies::Auto(_) => None,
    };
    closed::check_shapes(x.nrows(), y, zm)?;
    if x.ncols() == 0 || proxy_count(z) == 0 {
        return Err(Error::InvalidInput(format!(
            "{} predictors and {} proxies; at least one of each is needed",
            x.ncols(),
            proxy_count(z)
        )));
    }
    Ok(())
}

// ── Public estimation entry points ──────────────────────────────────────────

/// Three-Pass Regression Filter, full estimation: Scala's `estimate3prf`.
///
/// `y` is (T×1), `x` (T×N); `x` is scaled to unit variance internally. The procedure and
/// its parameters come from `opts` (see [`Estimate3prfOpts`]). Missing values (NaN) in `y`,
/// `x` or the proxies are allowed: each regression drops its own incomplete rows, so
/// predictors may begin at different rows or carry holes. A predictor with fewer than the
/// minimum count of rows in a window (10; under autoproxy `mintrain`'s size for Recursive,
/// `rollwin`'s minimum for Rolling) is left out of that fit, and a row is forecast when it
/// holds at least L + 2 of the predictors that remain (L + 1 in the PLS form). A predictor
/// whose values in a window are all equal is left out of that fit likewise. A design rank
/// deficient to working precision takes the minimum-norm solution. IS Full also gives
/// [`Tprf3Result::alpha`] and, with `computeAvar`, [`Tprf3Result::avar`].
///
/// With [`Estimate3prfOpts::refit`] above 1, Recursive and Rolling fit only every `refit`-th
/// forecast row and forecast the rows between from the last fit.
///
/// Any number of proxies from one. An unknown procedure, a negative `mintrain` gap, a `refit` of 0
/// or one above 1 outside Recursive and Rolling, or a shape mismatch is an error, as is a
/// singular L×L system of `alpha` or `avar`. With fewer than L + 2
/// predictors (L + 1 in the PLS form) no row is forecast.
pub fn estimate3prf(
    y: &Array2<f64>,
    x: &Array2<f64>,
    z: Proxies<'_>,
    opts: &Estimate3prfOpts,
) -> Result<Tprf3Result, Error> {
    let refit = opts.refit;
    if refit == 0 {
        return Err(Error::InvalidInput(
            "refit must be at least 1, got 0".to_string(),
        ));
    }
    if refit != 1 && !matches!(opts.procedure.as_str(), "OOS Recursive" | "OOS Rolling") {
        return Err(Error::InvalidInput(format!(
            "refit applies to OOS Recursive and OOS Rolling only; got {refit} with '{}'",
            opts.procedure
        )));
    }
    shape_check(y, x, z)?;
    let t_total = y.nrows();
    let source = source_of(z, opts.pls);
    match opts.procedure.as_str() {
        "IS Full" => in_sample(y, x, z, source, opts.computeAvar),
        "OOS Cross Val" => {
            let (f, roll) = cross_val(y, x, z, source, opts.window)?;
            Ok(assemble(y, f, roll, Scoring::OutOfSample))
        }
        "OOS Recursive" => {
            let gap = usize::try_from(opts.mintrain.1).map_err(|e| {
                Error::InvalidInput(format!("mintrain gap {}: {e}", opts.mintrain.1))
            })?;
            let min_train = usize::try_from(opts.mintrain.0).unwrap_or(t_total / 2);
            let window = Window::Expanding { min_train, gap };
            let (f, roll) = out_of_sample(y, x, z, source, window, refit)?;
            Ok(assemble(y, f, roll, Scoring::Recursive))
        }
        "OOS Rolling" => {
            let (width, min_nonmissing, gap) = opts.rollwin;
            let window = Window::Rolling {
                width,
                min_nonmissing,
                gap,
            };
            let (f, roll) = out_of_sample(y, x, z, source, window, refit)?;
            Ok(assemble(y, f, roll, Scoring::OutOfSample))
        }
        other => Err(Error::InvalidInput(format!(
            "unknown procedure '{other}'; choose 'IS Full', 'OOS Recursive', 'OOS Cross Val', \
             'OOS Rolling'"
        ))),
    }
}

/// Forecasts only: Scala's `forecast3prf` with every parameter, the defaulted ones in
/// `opts`. Exactly `estimate3prf(y, x, z, opts)?.forecasts`.
pub fn forecast3prfWith(
    y: &Array2<f64>,
    x: &Array2<f64>,
    z: Proxies<'_>,
    opts: &Estimate3prfOpts,
) -> Result<Array2<f64>, Error> {
    Ok(estimate3prf(y, x, z, opts)?.forecasts)
}

/// Forecasts only for given proxies, keyed by the Scala procedure names:
/// `"IS Full"`, `"OOS Recursive"`, `"OOS Cross Val"`, `"OOS Rolling"`.
///
/// `window` is `(before, total)` for Cross Val; `mintrain` is `(minSize, gap)` for
/// Recursive, with a negative `minSize` meaning `T/2` as in Scala; Rolling takes Scala's
/// default `rollwin` (30, 20, 0). [`forecast3prfWith`] takes `pls`, `rollwin` and automatic
/// proxies.
pub fn forecast3prf(
    y: &Array2<f64>,
    x: &Array2<f64>,
    z: &Array2<f64>,
    procedure: &str,
    window: (usize, usize),
    mintrain: (i64, i64),
) -> Result<Array2<f64>, Error> {
    let opts = Estimate3prfOpts {
        procedure: procedure.to_string(),
        window,
        mintrain,
        ..Estimate3prfOpts::default()
    };
    forecast3prfWith(y, x, Proxies::Given(z), &opts)
}

/// Fits the three passes once on `(y, x, z)`, for forecasting any number of rows: Scala's
/// `fit3prf(y, X, Z, pls, minObs)`, whose defaults are `pls = false`, `minObs = 10`.
///
/// As in [`estimate3prf`]'s out-of-sample procedures: `x` is scaled by its own column
/// deviation, every regression drops its own incomplete rows, a predictor constant over the
/// window or with fewer than `min_obs` values (at least 1) has no loading, and automatic proxies
/// are built from the target and the residuals. `pls` applies to [`Proxies::Auto`] only. On a
/// Recursive or Rolling forecast row's training window, `fit3prf(...)?.predict(row)` is
/// `estimate3prf`'s forecast of that row, the same bits; the procedures' `min_obs` is 10 with
/// given proxies and, with automatic ones, `mintrain`'s size (Recursive) or `rollwin`'s
/// minimum (Rolling).
///
/// Any number of proxies from one; none, or a shape mismatch, is an error.
pub fn fit3prf(
    y: &Array2<f64>,
    x: &Array2<f64>,
    z: Proxies<'_>,
    pls: bool,
    min_obs: usize,
) -> Result<Tprf3Model, Error> {
    shape_check(y, x, z)?;
    let fit = filter::fit_window(source_of(z, pls), &panel_of(y, x, z), min_obs);
    Ok(Tprf3Model::new(fit))
}

/// IS Full 3PRF: fit on the whole sample and return the fitted series;
/// `estimate3prf` with [`Proxies::Given`] and the default options.
pub fn estimate_3prf_is_full(
    y: &Array2<f64>,
    x: &Array2<f64>,
    z: &Array2<f64>,
) -> Result<Tprf3Result, Error> {
    estimate3prf(y, x, Proxies::Given(z), &Estimate3prfOpts::default())
}

/// OOS Recursive 3PRF: for each `t`, fit on `[0, t-1)` and forecast row `t`.
///
/// `min_train` is the smallest training size; forecasts begin at `min_train + 1`. On input
/// without missing values each window's pass 1 and column deviations are downdated from the
/// whole sample's (Scala's form; later rows reach earlier forecasts near 1e-13), and a window
/// leaving a predictor out is fitted regression by regression; with a missing value this is
/// `estimate3prf`'s Recursive procedure with no gap.
pub fn estimate_3prf_oos_rec(
    y: &Array2<f64>,
    x: &Array2<f64>,
    z: &Array2<f64>,
    min_train: usize,
) -> Result<Tprf3Result, Error> {
    let given = Proxies::Given(z);
    shape_check(y, x, given)?;
    let window = Window::Expanding { min_train, gap: 0 };
    if !(complete(y) && complete(x) && complete(z)) || below_floor(x, z) {
        let (f, roll) = out_of_sample(y, x, given, Source::Given, window, 1)?;
        return Ok(assemble(y, f, roll, Scoring::Recursive));
    }
    let t_total = x.nrows();
    let full = FullSample::new(x.view(), z.view());
    let steps = (min_train + 1..t_total)
        .into_par_iter()
        .map(|t| {
            // training rows [0, t-1), matching the reference
            let end = t - 1;
            let roll = mean_col(y.slice(s![..end, ..]));
            let f = or_per_regression(batched::rec_step(
                &full,
                x.view(),
                y.view(),
                t,
                end,
                MIN_OBS,
            ))?;
            Ok((t, f, roll))
        })
        .collect::<Result<Vec<_>, Error>>()?;

    let mut forecasts = nan_col(t_total);
    let mut rollfore = nan_col(t_total);
    let mut rest = Vec::new();
    for (t, f, roll) in steps {
        rollfore[[t, 0]] = roll;
        match f {
            Some(f) => forecasts[[t, 0]] = f,
            None => rest.push(t),
        }
    }
    if !rest.is_empty() {
        let fitted = filter::out_of_sample(Source::Given, &panel_of(y, x, given), window, &rest, 1);
        for (&t, (f, _)) in rest.iter().zip(fitted) {
            forecasts[[t, 0]] = f;
        }
    }
    Ok(assemble(y, forecasts, rollfore, Scoring::Recursive))
}

/// OOS Cross Val 3PRF: for each `t`, drop the block starting `win_left` rows
/// before `t` and spanning `win_right` rows, fit on the rest, and forecast `t`;
/// `estimate3prf` with [`Proxies::Given`] and `window = (win_left, win_right)`.
pub fn estimate_3prf_oos_cv(
    y: &Array2<f64>,
    x: &Array2<f64>,
    z: &Array2<f64>,
    win_left: usize,
    win_right: usize,
) -> Result<Tprf3Result, Error> {
    let opts = Estimate3prfOpts {
        procedure: "OOS Cross Val".to_string(),
        window: (win_left, win_right),
        ..Estimate3prfOpts::default()
    };
    estimate3prf(y, x, Proxies::Given(z), &opts)
}

// ── Retained public helpers ─────────────────────────────────────────────────

/// Column-wise sample standard deviation (ddof = 1); zero std becomes 1.0.
pub fn std_cols(x: &Array2<f64>) -> Array2<f64> {
    std_cols_view(x.view())
}

/// Scale each column of `x` to unit sample variance.
pub fn standardize_columns(x: &Array2<f64>) -> Array2<f64> {
    let stds = std_cols_view(x.view());
    x / &stds
}

/// Least-squares solution of `A·B = Y` via the normal equations `AᵀA·B = AᵀY`.
pub fn ols_solve(a: &Array2<f64>, y: &Array2<f64>) -> Result<Array2<f64>, Error> {
    if y.nrows() != a.nrows() {
        return Err(Error::DimensionMismatch {
            expected: format!("{} rows", a.nrows()),
            actual: format!("{} rows", y.nrows()),
        });
    }
    let ne = NormalEq::factor(a.view())?;
    Ok(ne.solve_normal(a.t().dot(y).view()))
}

/// Core three-pass filter on pre-standardized `x_std`, without missing values.
pub fn t3prf_core(
    y: &Array2<f64>,
    x_std: &Array2<f64>,
    z: &Array2<f64>,
    oos_x: Option<&Array2<f64>>,
) -> Result<(Array2<f64>, f64), Error> {
    let unit = vec![1.0_f64; x_std.ncols()];
    let tail = batched::t3prf_view(
        y.view(),
        x_std.view(),
        &unit,
        z.view(),
        oos_x.map(|m| m.view()),
        MIN_OBS,
    )?;
    Ok(match tail {
        Some(tail) => (tail.fitted(), tail.yhatt),
        None => (nan_col(x_std.nrows()), f64::NAN),
    })
}
