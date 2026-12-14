//! IS Full's point estimate `alpha` and its asymptotic variances: ports of the `alpha` and
//! `avarests` blocks of Scala's `estimate3prf`, every matrix product grouped as there. Each
//! `J(T)` / `J(N)` factor is a centring whose sums follow Scala's `sum(axis)`: a running total
//! down each column of a matrix with several, NumPy's pairwise sum along a row or down a single
//! column.

use ndarray::Array1;
use ndarray::Array2;
use ndarray::ArrayView2;

use super::AvarEstimates;
use crate::error::Error;
use crate::np;
use crate::udata::MatD;

/// `alpha` (N×1) and, when `compute_avar`, its asymptotic variances, from the proxies of the
/// fit's last pass. Missing values in the same shapes when an input value is missing
/// (`input_nan`) or a predictor is left out of the whole sample.
pub(super) fn in_sample(
    y: &Array2<f64>,
    x: &Array2<f64>,
    proxies: ArrayView2<'_, f64>,
    residuals: &Array2<f64>,
    input_nan: bool,
    compute_avar: bool,
) -> Result<(Array2<f64>, Option<AvarEstimates>), Error> {
    let (t, n) = x.dim();
    let xn = if input_nan { None } else { scaled(x) };
    let Some(xn) = xn else {
        let avar = compute_avar.then(|| AvarEstimates {
            alpha: missing(n, n),
            forecasts: missing(t, t),
        });
        return Ok((missing(n, 1), avar));
    };
    let alpha = point_estimate(y, &xn, proxies)?;
    let avar = if compute_avar {
        Some(variances(&xn, proxies, residuals)?)
    } else {
        None
    };
    Ok((alpha, avar))
}

fn missing(rows: usize, cols: usize) -> Array2<f64> {
    Array2::from_elem((rows, cols), f64::NAN)
}

/// `x` over its column deviations (ddof 1): Scala's `X / stdCols(X, false, NaN)`. `None` when a
/// column is left out: one row only, or all its values equal.
fn scaled(x: &Array2<f64>) -> Option<Array2<f64>> {
    let (rows, cols) = x.dim();
    if rows < 2 {
        return None;
    }
    let head = x.row(0);
    let mut vary = vec![false; cols];
    let mut sum = vec![0.0_f64; cols];
    for row in x.rows() {
        for (j, &v) in row.iter().enumerate() {
            vary[j] |= v != head[j];
            sum[j] += v;
        }
    }
    let mu: Vec<f64> = sum.iter().map(|s| s / rows as f64).collect();
    let mut ss = vec![0.0_f64; cols];
    for row in x.rows() {
        for (j, &v) in row.iter().enumerate() {
            let d = v - mu[j];
            ss[j] += d * d;
        }
    }
    let mut sd = Array1::<f64>::zeros(cols);
    for j in 0..cols {
        let s = (ss[j] / (rows - 1) as f64).sqrt();
        if !vary[j] || s == 0.0 {
            return None;
        }
        sd[j] = s;
    }
    Some(x / &sd)
}

/// Scala's `m.sum(0)` on a row-major `m`.
fn col_sums(m: ArrayView2<'_, f64>) -> Vec<f64> {
    if m.ncols() == 1 {
        return vec![np::sum(&m.column(0).to_vec())];
    }
    let mut sums = vec![0.0_f64; m.ncols()];
    for row in m.rows() {
        for (s, v) in sums.iter_mut().zip(row) {
            *s += v;
        }
    }
    sums
}

/// `J(rows)·m`: each column less its mean (Scala's `centerColumns`).
fn center_columns(m: ArrayView2<'_, f64>) -> Array2<f64> {
    let rows = m.nrows() as f64;
    let means: Array1<f64> = col_sums(m).into_iter().map(|s| s / rows).collect();
    &m - &means
}

/// `m·J(cols)`: each row less its mean (Scala's `centerRows`).
fn center_rows(m: ArrayView2<'_, f64>) -> Array2<f64> {
    let cols = m.ncols() as f64;
    let means = Array2::from_shape_fn((m.nrows(), 1), |(i, _)| np::sum(&m.row(i).to_vec()) / cols);
    &m - &means
}

/// Scala's `.inverse`: LU with partial pivoting, an exactly zero pivot an error.
pub(super) fn inverse(m: &Array2<f64>) -> Result<Array2<f64>, Error> {
    let (rows, cols) = m.dim();
    let inv = MatD::create(m.iter().copied().collect(), rows, cols).inverse()?;
    Ok(Array2::from_shape_fn((rows, cols), |(i, j)| inv.at(i, j)))
}

/// `Wxz·(Wxz'·Sxx·Wxz)⁻¹·Wxz'·Xn'·J(T)·y`, with `Wxz = J(N)·Xn'·J(T)·zf`, `Sxx = Xn'·J(T)·Xn`.
fn point_estimate(
    y: &Array2<f64>,
    xn: &Array2<f64>,
    zf: ArrayView2<'_, f64>,
) -> Result<Array2<f64>, Error> {
    let xtjt = center_columns(xn.view()).reversed_axes(); //  Xn'·J(T)            (N×T)
    let wxz = center_columns(xtjt.dot(&zf).view()); //        J(N)·Xn'·J(T)·zf    (N×L)
    let sxx = xtjt.dot(xn); //                                                     (N×N)
    let core = inverse(&wxz.t().dot(&sxx).dot(&wxz))?; //                          (L×L)
    Ok(wxz.dot(&core).dot(&wxz.t()).dot(&xtjt.dot(y)))
}

/// The asymptotic covariances of `alpha` (N×N) and of the forecasts (T×T).
fn variances(
    xn: &Array2<f64>,
    zf: ArrayView2<'_, f64>,
    residuals: &Array2<f64>,
) -> Result<AvarEstimates, Error> {
    let (t, n) = xn.dim();
    let (tf, nf) = (t as f64, n as f64);
    let xc = center_columns(xn.view()); //                        J(T)·Xn             (T×N)
    let zc = center_columns(zf); //                               J(T)·zf             (T×L)
    let xtjtz = xc.t().dot(&zf); //                               Xn'·J(T)·zf         (N×L)
    let ztjtxnjn = center_rows(zc.t().dot(xn).view()); //         zf'·J(T)·Xn·J(N)    (L×N)
    let xtjtxnjn = center_rows(xc.t().dot(xn).view()); //         Xn'·J(T)·Xn·J(N)    (N×N)
    let a = &xtjtz * (1.0 / tf);
    // Scala's math.pow(T, -3) and math.pow(N, -2): T³ and N² are exact for T up to 2·10⁵, so
    // each quotient is the correctly rounded power
    let b = ztjtxnjn.dot(&xtjtxnjn).dot(&xtjtz) * (1.0 / (tf * tf * tf) * (1.0 / (nf * nf)));
    let c = &ztjtxnjn * (1.0 / tf / nf);
    let omega = center_columns(a.view()).dot(&inverse(&b)?).dot(&c); // J(N)·a·b⁻¹·c  (N×N)
    // Σ over rows of x'x·e²/T, x the row less the column means
    let mut tmp = Array2::<f64>::zeros((n, n));
    for (row, &e) in xc.rows().into_iter().zip(residuals.column(0)) {
        let w = e * e / tf;
        for (mut out, &xi) in tmp.rows_mut().into_iter().zip(row.iter()) {
            for (o, &xj) in out.iter_mut().zip(row.iter()) {
                *o += xi * xj * w;
            }
        }
    }
    let alpha = omega.dot(&tmp).dot(&omega.t());
    let forecasts = xc.dot(&alpha).dot(&xc.t()) * (1.0 / (nf * nf));
    Ok(AvarEstimates { alpha, forecasts })
}
