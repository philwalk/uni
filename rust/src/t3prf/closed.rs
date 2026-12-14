//! Closed-form variants: ports of the Scala 0.16.0 entry points `tprfClosedForm`,
//! `plsClosedForm` and `pls1Fit`, and of Scala's `t3prf`, the three passes as batched solves.
//! Pinned by the same `test-data/tprf3-parity/` fixture as the procedures (`closed`, `pls` and
//! `t3prf` rows). They keep a column whose values are all equal unscaled, as the Scala forms do.

use ndarray::Array2;
use ndarray::ArrayView2;
use ndarray::Axis;
use ndarray::s;

use super::Tprf3Result;
use super::alpha::inverse;
use super::batched::Chol;
use super::batched::mean_col;
use super::batched::nan_col;
use super::batched::with_intercept;
use super::lm::Lm;
use super::ols_solve;
use crate::error::Error;

/// Row of per-column means, shape `(1, cols)`.
fn mean_cols(m: ArrayView2<'_, f64>) -> Array2<f64> {
    let means = m.sum_axis(Axis(0)) / m.nrows() as f64;
    means.insert_axis(Axis(0))
}

/// Centre each column (subtract its mean): `J(rows)·m` without the dense `J`.
fn center_columns(m: ArrayView2<'_, f64>) -> Array2<f64> {
    &m - &mean_cols(m)
}

/// `y` must be (T×1) and, when given, `z` must have T rows.
pub(super) fn check_shapes(
    t: usize,
    y: &Array2<f64>,
    z: Option<&Array2<f64>>,
) -> Result<(), Error> {
    if y.nrows() != t || y.ncols() != 1 || z.is_some_and(|z| z.nrows() != t) {
        return Err(Error::DimensionMismatch {
            expected: format!("y {t}x1 with {t}-row z"),
            actual: format!(
                "y {}x{}, z {}",
                y.nrows(),
                y.ncols(),
                z.map_or_else(
                    || "-".to_string(),
                    |z| format!("{}x{}", z.nrows(), z.ncols())
                )
            ),
        });
    }
    Ok(())
}

/// The closed forms need more predictors and more rows than proxies: Scala's `require`.
fn check_identified(form: &str, x: &Array2<f64>, z: &Array2<f64>) -> Result<(), Error> {
    let (t, n, l) = (x.nrows(), x.ncols(), z.ncols());
    if n > l && t > l {
        return Ok(());
    }
    Err(Error::InvalidInput(format!(
        "{form} needs more predictors and more rows than proxies; got {n} predictors, {t} rows, \
         {l} proxies"
    )))
}

/// In-sample R² against the full-sample mean of `y`.
fn is_r2(y: &Array2<f64>, residuals: &Array2<f64>, ybar: f64) -> f64 {
    let ssy: f64 = y.iter().map(|v| (v - ybar) * (v - ybar)).sum();
    if ssy == 0.0 {
        0.0
    } else {
        1.0 - residuals.iter().map(|r| r * r).sum::<f64>() / ssy
    }
}

/// Closed-form 3PRF (K&P IS Full, algebraic matrix formula). Collapses the
/// three passes into a single projection; normalizes `x` internally.
/// Numerically equivalent to `estimate_3prf_is_full` (the parity fixture pins
/// both):
///
/// ```text
/// alpha = Wxz(Wxz'SxxWxz)^-1 Wxz'X'J(T)y      yhat = J(T)X·alpha + ybar
/// ```
///
/// where `Wxz = J(N)·X'·J(T)·Z`, `Sxx = X'·J(T)·X`, and `J(k)` is the
/// centering matrix, applied as column centering rather than built dense. `x` is scaled as
/// [`t3prf`] scales it.
/// As in Scala, the three passes also run for the result's `phi`, `sigma`, `phiHat` and `beta3`,
/// and the forecasts do not come from them: without a missing value in `x` or `z` as [`t3prf`]
/// runs them, the same fit as Scala's one regression at a time.
///
/// With a missing value, as in Scala: one in `x`, `y` or `z` leaves every forecast and residual
/// missing, and R² (0 when `y` does not vary); one in `x` or `z` takes passes 1 and 2 one
/// regression at a time ([`Lm`]), each dropping its incomplete rows, and pass 3 as without. A
/// regression left with fewer rows than coefficients (a predictor with at most L values, a row
/// with at most L predictors) takes the minimum-norm solution, as in Scala. A missing value in
/// `y` leaves `beta3` missing. `rollfore` is a column of missing values, as in [`t3prf`]: neither
/// computes a rolling benchmark.
///
/// # Errors
/// A shape mismatch, no more predictors or no more rows than proxies, or a design whose
/// elimination meets an exactly zero pivot (where Scala throws), among them a regression of
/// passes 1 or 2 left with no row.
pub fn tprfClosedForm(
    y: &Array2<f64>,
    x: &Array2<f64>,
    z: &Array2<f64>,
) -> Result<Tprf3Result, Error> {
    let t = x.nrows();
    check_shapes(t, y, Some(z))?;
    check_identified("tprfClosedForm", x, z)?;
    let xn = x / &nan_std_cols(x.view());
    if !(complete(x) && complete(z)) {
        let passes = Passes::dropping(y, &xn, z)?;
        return Ok(passes.result(y, nan_col(t), xn, z));
    }
    let jt_x = center_columns(xn.view()); // J(T)·Xn                      (T×N)
    let wxz = center_columns(jt_x.t().dot(z).view()); // J(N)·Xn'·J(T)·Z  (N×L)
    // Wxz'·Sxx·Wxz = (J(T)Xn·Wxz)'(J(T)Xn·Wxz): Gram form keeps it SPD for Chol.
    let g = jt_x.dot(&wxz); //                                            (T×L)
    let core = g.t().dot(&g); //                                          (L×L)
    let rhs = wxz.t().dot(&jt_x.t().dot(y)); // Wxz'·Xn'·J(T)·y           (L×1)
    let s = Chol::new(core.view())?.solve(rhs.view()); //                 (L×1)
    let alpha = wxz.dot(&s); //                                           (N×1)
    let ybar = mean_col(y.view());
    let forecasts = jt_x.dot(&alpha) + ybar; //                           (T×1)
    let passes = Passes::new(y, &xn, z)?;
    Ok(passes.result(y, forecasts, xn, z))
}

fn complete(m: &Array2<f64>) -> bool {
    m.iter().all(|v| !v.is_nan())
}

/// Scala's `t3prf(y, X, Z)`: the three passes over the whole sample, each a batched solve,
/// `x` scaled internally to unit column deviation (ddof 1), a column whose values are all equal
/// left unscaled. The forecasts are the pass-3 fit `[1 | sigma]·beta3`, the same values
/// [`tprfClosedForm`] gives to rounding; the result carries `phi`, `sigma`, `phiHat` and `beta3`,
/// and `x` so scaled, `y` and `z`.
///
/// Missing values are not dropped, as in Scala: one in `x` leaves its predictor's row of `phi`
/// (and column of `phiHat`) missing and every factor, coefficient and forecast after it; one in
/// `z` leaves the whole result missing. A shape mismatch, no more predictors or no more rows
/// than proxies, or a design whose elimination meets an exactly zero pivot (where Scala throws),
/// is an error.
pub fn t3prf(y: &Array2<f64>, x: &Array2<f64>, z: &Array2<f64>) -> Result<Tprf3Result, Error> {
    check_shapes(x.nrows(), y, Some(z))?;
    check_identified("t3prf", x, z)?;
    let xn = x / &nan_std_cols(x.view());
    let passes = Passes::new(y, &xn, z)?;
    let forecasts = passes.design.dot(&passes.beta3);
    Ok(passes.result(y, forecasts, xn, z))
}

/// Scala's `nanStdCols(m)`: each column's deviation (ddof 1) over its present values, 1 for a
/// column with fewer than two of them or whose values are all equal.
fn nan_std_cols(m: ArrayView2<'_, f64>) -> Array2<f64> {
    let cols = m.ncols();
    let (mut n, mut sum) = (vec![0_usize; cols], vec![0.0_f64; cols]);
    let (mut head, mut vary) = (vec![0.0_f64; cols], vec![false; cols]);
    for row in m.rows() {
        for (j, &v) in row.iter().enumerate().filter(|(_, v)| !v.is_nan()) {
            if n[j] == 0 {
                head[j] = v;
            } else if v != head[j] {
                vary[j] = true;
            }
            n[j] += 1;
            sum[j] += v;
        }
    }
    let mu: Vec<f64> = (0..cols)
        .map(|j| if n[j] > 1 { sum[j] / n[j] as f64 } else { 0.0 })
        .collect();
    let mut ss = vec![0.0_f64; cols];
    for row in m.rows() {
        for (j, &v) in row.iter().enumerate().filter(|(_, v)| !v.is_nan()) {
            let d = v - mu[j];
            ss[j] += d * d;
        }
    }
    Array2::from_shape_fn((1, cols), |(_, j)| {
        let sd = (ss[j] / (n[j].max(2) - 1) as f64).sqrt();
        if n[j] > 1 && vary[j] && sd != 0.0 {
            sd
        } else {
            1.0
        }
    })
}

/// The three passes over the whole sample as Scala's `t3prf` takes them, each a batched solve
/// through `.inverse` in Scala's grouping:
///
/// ```text
/// phiHat = ([1 Z]'[1 Z])⁻¹ [1 Z]'Xn          pass 1, ((L+1)×N); phi = its slopes, (N×L)
/// B2     = ([1 phi]'[1 phi])⁻¹ [1 phi]'Xn'   pass 2, ((L+1)×T); sigma = its slopes, (T×L)
/// beta3  = (D'D)⁻¹ D'y,  D = [1 sigma]       pass 3, ((L+1)×1)
/// ```
///
/// Scala's `tprfClosedForm` takes passes 1 and 2 one regression at a time, which on its input
/// (no missing values in `x` or `z`) is the same fit.
struct Passes {
    phi_hat: Array2<f64>,
    phi: Array2<f64>,
    sigma: Array2<f64>,
    /// `[1 | sigma]`, pass 3's design.
    design: Array2<f64>,
    beta3: Array2<f64>,
}

impl Passes {
    fn new(y: &Array2<f64>, xn: &Array2<f64>, z: &Array2<f64>) -> Result<Self, Error> {
        let dz = with_intercept(z.view());
        let phi_hat = inverse(&dz.t().dot(&dz))?.dot(&dz.t().dot(xn));
        let phi = phi_hat
            .slice(s![1.., ..])
            .t()
            .as_standard_layout()
            .into_owned();
        let dp = with_intercept(phi.view());
        let b2 = inverse(&dp.t().dot(&dp))?.dot(&dp.t().dot(&xn.t()));
        let sigma = b2.slice(s![1.., ..]).t().as_standard_layout().into_owned();
        Self::finish(y, phi_hat, phi, sigma)
    }

    /// Scala's `tprfClosedForm` passes on a missing value in `xn` or `z`: pass 1 one [`Lm`] of each
    /// predictor on `[1 | z]`, pass 2 one of each row on `[1 | phi]`, each over its complete rows;
    /// pass 3 as [`new`](Self::new) takes it.
    fn dropping(y: &Array2<f64>, xn: &Array2<f64>, z: &Array2<f64>) -> Result<Self, Error> {
        let (t, n) = xn.dim();
        let mut phi_hat = Array2::<f64>::zeros((z.ncols() + 1, n));
        for (i, mut col) in phi_hat.columns_mut().into_iter().enumerate() {
            let fit = Lm::new(&xn.column(i).to_owned().insert_axis(Axis(1)), z, true)?;
            col.assign(&fit.beta.column(0));
        }
        let phi = phi_hat
            .slice(s![1.., ..])
            .t()
            .as_standard_layout()
            .into_owned();
        let mut sigma = Array2::<f64>::zeros((t, z.ncols()));
        for (r, mut row) in sigma.rows_mut().into_iter().enumerate() {
            let fit = Lm::new(&xn.row(r).to_owned().insert_axis(Axis(1)), &phi, true)?;
            row.assign(&fit.coef_.column(0));
        }
        Self::finish(y, phi_hat, phi, sigma)
    }

    /// Pass 3 on `sigma`.
    fn finish(
        y: &Array2<f64>,
        phi_hat: Array2<f64>,
        phi: Array2<f64>,
        sigma: Array2<f64>,
    ) -> Result<Self, Error> {
        let design = with_intercept(sigma.view());
        let beta3 = inverse(&design.t().dot(&design))?.dot(&design.t().dot(y));
        Ok(Self {
            phi_hat,
            phi,
            sigma,
            design,
            beta3,
        })
    }

    /// The in-sample result of `forecasts`, carrying the passes and the inputs they read.
    fn result(
        self,
        y: &Array2<f64>,
        forecasts: Array2<f64>,
        xn: Array2<f64>,
        z: &Array2<f64>,
    ) -> Tprf3Result {
        let residuals = y - &forecasts;
        let r_squared = is_r2(y, &residuals, mean_col(y.view()));
        Tprf3Result {
            rollfore: nan_col(y.nrows()),
            forecasts,
            residuals,
            r_squared,
            encnew: f64::NAN,
            alpha: None,
            avar: None,
            beta3: Some(self.beta3),
            phi: self.phi,
            sigma: self.sigma,
            phiHat: self.phi_hat,
            X: xn,
            y: y.clone(),
            Z: z.clone(),
        }
    }
}

/// Fitted PLS-variant 3PRF model (see [`plsClosedForm`]), retaining the
/// pass-1/2/3 state plus the column mean and scale used to normalise `x`, so
/// [`predict`](Self::predict) takes a raw row — callers never reproduce the
/// internal normalisation.
#[derive(Debug, Clone)]
pub struct Pls3prfModel {
    /// (N×1) pass-1 loadings.
    pub phi: Array2<f64>,
    /// (T×1) pass-2 factor scores.
    pub sigma: Array2<f64>,
    /// (2×1) pass-3 coefficients: `[intercept, slope]`.
    pub beta: Array2<f64>,
    /// (T×1) in-sample fitted values.
    pub forecasts: Array2<f64>,
    /// (1×N) column means of the scaled `x`.
    pub colMean: Array2<f64>,
    /// (1×N) column std-devs of the raw `x`.
    pub colStd: Array2<f64>,
    pub rSquared: f64,
}

impl Pls3prfModel {
    /// Forecast for one raw (un-normalised) predictor row.
    ///
    /// Where the Scala original throws on a wrong-length row, this returns
    /// `NaN` (the crate never panics where Scala throws).
    pub fn predict(&self, row: &[f64]) -> f64 {
        let n = self.phi.nrows();
        if row.len() != n {
            return f64::NAN;
        }
        // sigma_new = phi'·xc / (phi'phi),  yhat = b0 + b1·sigma_new
        let phi_ss: f64 = self.phi.iter().map(|p| p * p).sum();
        let mut dot = 0.0;
        for (j, &v) in row.iter().enumerate() {
            dot += (v / self.colStd[[0, j]] - self.colMean[[0, j]]) * self.phi[[j, 0]];
        }
        self.beta[[0, 0]] + self.beta[[1, 0]] * (dot / phi_ss)
    }

    /// Forecast for each raw predictor row.
    pub fn predictAll(&self, rows: &[Vec<f64>]) -> Vec<f64> {
        rows.iter().map(|r| self.predict(r)).collect()
    }
}

/// Closed-form PLS-variant 3PRF: K&P autoproxy with `L = 1` and no intercept
/// in passes 1 and 2 — the 3PRF whose forecasts coincide with one-component
/// PLS-1 (see [`pls1Fit`]):
///
/// ```text
/// Phi   = Xc'y / (y'y)          pass 1  (N×1)
/// Sigma = Xc·Phi / (Phi'Phi)    pass 2  (T×1)
/// beta  = ols([1 Sigma], y)     pass 3  (2×1)
/// ```
///
/// where `Xc` is `x` scaled to unit column variance, then column-centred.
/// Requires NaN-free input: the vectorised passes cannot drop incomplete rows per
/// regression. `estimate3prf` with `Proxies::Auto(1)` and `pls` fits missing values.
pub fn plsClosedForm(y: &Array2<f64>, x: &Array2<f64>) -> Result<Pls3prfModel, Error> {
    check_shapes(x.nrows(), y, None)?;
    if x.iter().any(|v| v.is_nan()) || y.iter().any(|v| v.is_nan()) {
        return Err(Error::InvalidInput(
            "plsClosedForm requires NaN-free input".to_string(),
        ));
    }
    let col_std = nan_std_cols(x.view());
    let xn = x / &col_std;
    let col_mean = mean_cols(xn.view());
    let xc = &xn - &col_mean;

    // Pass 1 — no intercept, proxy is y itself
    let yss = y.t().dot(y)[[0, 0]];
    let phi = xc.t().dot(y) / yss; //                                     (N×1)

    // Pass 2 — no intercept, design is phi
    let phi_ss = phi.t().dot(&phi)[[0, 0]];
    let sigma = xc.dot(&phi) / phi_ss; //                                 (T×1)

    // Pass 3 — with intercept, as in every 3PRF variant
    let xaug = with_intercept(sigma.view()); //                           (T×2)
    let beta = ols_solve(&xaug, y)?; //                                   (2×1)

    let forecasts = xaug.dot(&beta);
    let residuals = y - &forecasts;
    let r_squared = is_r2(y, &residuals, mean_col(y.view()));
    Ok(Pls3prfModel {
        phi,
        sigma,
        beta,
        forecasts,
        colMean: col_mean,
        colStd: col_std,
        rSquared: r_squared,
    })
}

/// [`plsClosedForm`] over plain arrays: `x` is row-major (T rows × N columns).
///
/// Fitted from the argument shapes a hand-rolled PLS-1 would take; predict
/// with `model.predict(row)`. The data is copied, so the returned model shares
/// no storage with the caller's slices.
pub fn pls1Fit(x: &[Vec<f64>], y: &[f64]) -> Result<Pls3prfModel, Error> {
    if x.is_empty() {
        return Err(Error::InvalidInput("x is empty".to_string()));
    }
    if x.len() != y.len() {
        return Err(Error::DimensionMismatch {
            expected: format!("{} rows of y", x.len()),
            actual: format!("{} rows", y.len()),
        });
    }
    let n = x[0].len();
    if x.iter().any(|row| row.len() != n) {
        return Err(Error::InvalidInput("ragged rows in x".to_string()));
    }
    let flat: Vec<f64> = x.iter().flatten().copied().collect();
    let xm = Array2::from_shape_vec((x.len(), n), flat)
        .map_err(|e| Error::InvalidInput(e.to_string()))?;
    let ym = Array2::from_shape_vec((y.len(), 1), y.to_vec())
        .map_err(|e| Error::InvalidInput(e.to_string()))?;
    plsClosedForm(&ym, &xm)
}
