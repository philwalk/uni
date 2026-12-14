//! The batched passes for windows without missing values: passes 1 and 2 as a few matrix
//! products over the whole window, the column scaling folded into an `L+1`-wide operand.

use ndarray::Array2;
use ndarray::ArrayView2;
use ndarray::s;

use crate::error::Error;

// ── Small dense linear algebra ──────────────────────────────────────────────
//
// Every system solved here is `AᵀA·B = AᵀY` with `A` having `L+1` columns, so
// the factored matrix is tiny (typically 3×3) while `Y` may be wide. `AᵀA` is
// symmetric positive definite whenever `A` has full column rank, which is
// exactly the condition for the fit to be identified — so Cholesky both suits
// the structure and detects rank deficiency, with half the work of an LU.

/// A pivot at or under this share of its diagonal marks the design as rank deficient: the
/// per-regression solves' floor, and the Scala twin's.
const PIVOT_FLOOR: f64 = 64.0 * f64::EPSILON;

/// Lower-triangular Cholesky factor of a small symmetric positive-definite
/// matrix, held row-major in a flat buffer.
pub(super) struct Chol {
    l: Vec<f64>,
    k: usize,
}

impl Chol {
    pub(super) fn new(a: ArrayView2<'_, f64>) -> Result<Self, Error> {
        let k = a.nrows();
        let mut l = vec![0.0_f64; k * k];
        for i in 0..k {
            for j in 0..=i {
                let mut sum = a[[i, j]];
                for p in 0..j {
                    sum -= l[i * k + p] * l[j * k + p];
                }
                if i == j {
                    // a pivot lost to rounding, or NaN ⇒ the design is rank deficient
                    if sum.is_nan() || sum <= a[[i, i]] * PIVOT_FLOOR {
                        return Err(Error::SingularMatrix(format!(
                            "normal equations not positive definite at pivot {i}"
                        )));
                    }
                    l[i * k + i] = sum.sqrt();
                } else {
                    l[i * k + j] = sum / l[j * k + j];
                }
            }
        }
        Ok(Self { l, k })
    }

    /// Solve `L·Lᵀ·X = rhs` for every column of `rhs`.
    pub(super) fn solve(&self, rhs: ArrayView2<'_, f64>) -> Array2<f64> {
        let k = self.k;
        let mut x = rhs.to_owned();
        let m = x.ncols();
        for i in 0..k {
            let lii = self.l[i * k + i];
            for c in 0..m {
                let mut v = x[[i, c]];
                for p in 0..i {
                    v -= self.l[i * k + p] * x[[p, c]];
                }
                x[[i, c]] = v / lii;
            }
        }
        for i in (0..k).rev() {
            let lii = self.l[i * k + i];
            for c in 0..m {
                let mut v = x[[i, c]];
                for p in (i + 1)..k {
                    v -= self.l[p * k + i] * x[[p, c]];
                }
                x[[i, c]] = v / lii;
            }
        }
        x
    }
}

/// Cached factorization of `AᵀA` for a design matrix `A`. Holding it lets one
/// design serve several right-hand sides: pass 2 reuses its factorization for
/// the out-of-sample row rather than re-forming and re-factorizing the same
/// system, which is the single largest redundancy in the OOS loops.
pub(super) struct NormalEq {
    chol: Chol,
}

impl NormalEq {
    pub(super) fn factor(a: ArrayView2<'_, f64>) -> Result<Self, Error> {
        Ok(Self {
            chol: Chol::new(a.t().dot(&a).view())?,
        })
    }

    /// Solve `AᵀA·B = rhs`, where `rhs` is already the cross-product `Aᵀ·Y`.
    pub(super) fn solve_normal(&self, rhs: ArrayView2<'_, f64>) -> Array2<f64> {
        self.chol.solve(rhs)
    }
}

// ── Column statistics and window preparation ────────────────────────────────

/// Prepend a column of ones: `[1 | m]`.
pub(super) fn with_intercept(m: ArrayView2<'_, f64>) -> Array2<f64> {
    let mut out = Array2::<f64>::ones((m.nrows(), m.ncols() + 1));
    out.slice_mut(s![.., 1..]).assign(&m);
    out
}

pub(super) fn nan_col(t: usize) -> Array2<f64> {
    Array2::from_elem((t, 1), f64::NAN)
}

/// NaN-ignoring mean of column 0.
pub(super) fn mean_col(v: ArrayView2<'_, f64>) -> f64 {
    let (mut n, mut sum) = (0_usize, 0.0_f64);
    for i in 0..v.nrows() {
        let x = v[[i, 0]];
        if !x.is_nan() {
            n += 1;
            sum += x;
        }
    }
    if n > 0 { sum / n as f64 } else { f64::NAN }
}

/// Column sample standard deviations (ddof = 1); zero std becomes 1.0 so the
/// scaling below never divides by zero. Swept row-major so the passes run
/// sequentially over the backing store instead of striding one column at a time.
pub(super) fn std_cols_view(m: ArrayView2<'_, f64>) -> Array2<f64> {
    let (rows, cols) = (m.nrows(), m.ncols());
    let mut out = Array2::<f64>::ones((1, cols));
    if rows <= 1 {
        return out;
    }
    let mut sum = vec![0.0_f64; cols];
    for row in m.rows() {
        for (j, &v) in row.iter().enumerate() {
            sum[j] += v;
        }
    }
    let mu: Vec<f64> = sum.iter().map(|s| s / rows as f64).collect();
    let mut ss = vec![0.0_f64; cols];
    for row in m.rows() {
        for (j, &v) in row.iter().enumerate() {
            let d = v - mu[j];
            ss[j] += d * d;
        }
    }
    for j in 0..cols {
        let sd = (ss[j] / (rows - 1) as f64).sqrt();
        out[[0, j]] = if sd == 0.0 { 1.0 } else { sd };
    }
    out
}

/// Reciprocal column std-devs (ddof = 1) of a window without missing values, NaN for a
/// column left out: one whose values there are all equal, or one row only. Constancy is
/// tested by equality, never by a computed deviation of zero.
pub(super) fn inv_std_window(m: ArrayView2<'_, f64>) -> Vec<f64> {
    std_cols_excluding(m, 0, 0)
}

/// Scale column `j` of `m` by `f[j]`.
fn scale_cols(m: &mut Array2<f64>, f: &[f64]) {
    for mut row in m.rows_mut() {
        for (j, v) in row.iter_mut().enumerate() {
            *v *= f[j];
        }
    }
}

/// Scale row `i` of `m` by `f[i]`.
fn scale_rows(m: &mut Array2<f64>, f: &[f64]) {
    for (i, mut row) in m.rows_mut().into_iter().enumerate() {
        let s = f[i];
        for v in row.iter_mut() {
            *v *= s;
        }
    }
}

/// Reciprocal column std-devs (ddof = 1) over the rows outside `[lo, hi)`, without
/// materializing that subset; NaN for a column constant there or with one row.
fn std_cols_excluding(m: ArrayView2<'_, f64>, lo: usize, hi: usize) -> Vec<f64> {
    let (rows, cols) = (m.nrows(), m.ncols());
    let keep = rows - (hi - lo);
    if keep <= 1 {
        return vec![f64::NAN; cols];
    }
    let head = m.row(if lo > 0 { 0 } else { hi });
    let mut vary = vec![false; cols];
    let mut sum = vec![0.0_f64; cols];
    for i in (0..lo).chain(hi..rows) {
        for (j, &v) in m.row(i).iter().enumerate() {
            vary[j] |= v != head[j];
            sum[j] += v;
        }
    }
    let mu: Vec<f64> = sum.iter().map(|s| s / keep as f64).collect();
    let mut ss = vec![0.0_f64; cols];
    for i in (0..lo).chain(hi..rows) {
        for (j, &v) in m.row(i).iter().enumerate() {
            let d = v - mu[j];
            ss[j] += d * d;
        }
    }
    (0..cols)
        .map(|j| {
            let sd = (ss[j] / (keep - 1) as f64).sqrt();
            if vary[j] && sd != 0.0 {
                1.0 / sd
            } else {
                f64::NAN
            }
        })
        .collect()
}

/// Std-dev of column `j` over the rows outside `[lo, hi)`, NaN for a column constant there.
fn sd_excluding(m: ArrayView2<'_, f64>, j: usize, lo: usize, hi: usize) -> f64 {
    let rows = m.nrows();
    let keep = rows - (hi - lo);
    if keep <= 1 {
        return f64::NAN;
    }
    let head = m[[if lo > 0 { 0 } else { hi }, j]];
    let (mut vary, mut sum) = (false, 0.0_f64);
    for i in (0..lo).chain(hi..rows) {
        let v = m[[i, j]];
        vary |= v != head;
        sum += v;
    }
    if !vary {
        return f64::NAN;
    }
    let mu = sum / keep as f64;
    let mut ss = 0.0_f64;
    for i in (0..lo).chain(hi..rows) {
        let d = m[[i, j]] - mu;
        ss += d * d;
    }
    let sd = (ss / (keep - 1) as f64).sqrt();
    if sd == 0.0 { f64::NAN } else { sd }
}

/// Full-sample per-column sufficient statistics: column sums and Σ(x−μ)².
/// Computed once per call and shared read-only across windows.
fn full_col_stats(m: ArrayView2<'_, f64>) -> (Vec<f64>, Vec<f64>) {
    let (rows, cols) = (m.nrows(), m.ncols());
    let mut sum = vec![0.0_f64; cols];
    for row in m.rows() {
        for (j, &v) in row.iter().enumerate() {
            sum[j] += v;
        }
    }
    let mu: Vec<f64> = sum
        .iter()
        .map(|s| if rows > 0 { s / rows as f64 } else { 0.0 })
        .collect();
    let mut ssd = vec![0.0_f64; cols];
    for row in m.rows() {
        for (j, &v) in row.iter().enumerate() {
            let d = v - mu[j];
            ssd[j] += d * d;
        }
    }
    (sum, ssd)
}

/// Share of a column's whole-sample squared spread under which the downdate in
/// [`kept_inv_std`] is recomputed directly: the downdate carries a relative error near
/// 1e-16 of the whole-sample figure, so above this share it keeps eight digits.
const DOWNDATE_FLOOR: f64 = 1e-8;

/// Reciprocal column std-devs of the window that keeps every row but `[lo, hi)`, from
/// precomputed full-sample stats; NaN for a column left out there. The kept-set sum of
/// squares follows from
///
/// ```text
/// Σ_kept(x − m_keep)² = (Σ_all(x − μ)² − Σ_drop(x − μ)²) − keep·(m_keep − μ)²
/// ```
///
/// making the std an O(drop·N) downdate instead of an O(keep·N) recompute. Cancellation is
/// negligible while the kept set is the majority; when it is not, or a column's kept spread
/// falls under [`DOWNDATE_FLOOR`] of its whole-sample one, recompute directly. Not
/// bit-identical to the direct two-pass form (~1e-13 drift).
fn kept_inv_std(
    src: ArrayView2<'_, f64>,
    lo: usize,
    hi: usize,
    full: &(Vec<f64>, Vec<f64>),
) -> Vec<f64> {
    let (rows, cols) = (src.nrows(), src.ncols());
    let keep = rows - (hi - lo);
    if keep < 2 || keep * 2 < rows {
        return std_cols_excluding(src, lo, hi);
    }

    let (full_sum, full_ssd) = full;
    let mut drop_sum = vec![0.0_f64; cols];
    let mut drop_ssd = vec![0.0_f64; cols];
    for i in lo..hi {
        for (j, &v) in src.row(i).iter().enumerate() {
            let mu = full_sum[j] / rows as f64;
            drop_sum[j] += v;
            let d = v - mu;
            drop_ssd[j] += d * d;
        }
    }

    (0..cols)
        .map(|j| {
            let mu = full_sum[j] / rows as f64;
            let mu_keep = (full_sum[j] - drop_sum[j]) / keep as f64;
            let shift = mu_keep - mu;
            let ss = (full_ssd[j] - drop_ssd[j]) - keep as f64 * shift * shift;
            // a kept spread this far under the whole column's is all cancellation, and a
            // column constant over the kept rows must read as constant
            let s = if ss <= DOWNDATE_FLOOR * full_ssd[j] {
                sd_excluding(src, j, lo, hi)
            } else {
                (ss / (keep - 1) as f64).sqrt()
            };
            if s == 0.0 { f64::NAN } else { 1.0 / s }
        })
        .collect()
}

// ── Core three-pass engine ──────────────────────────────────────────────────

/// Three-pass filter, optionally producing a point forecast for one
/// out-of-sample predictor row.
///
/// `x_raw` is the *unscaled* window and `inv_sd` the reciprocal column std-devs.
/// Column scaling commutes with both products the filter takes against X:
///
/// ```text
/// Zᵀ·(X·D⁻¹) == (Zᵀ·X)·D⁻¹        (scale the (L+1)×N result)
/// (X·D⁻¹)·P  == X·(D⁻¹·P)         (scale the N×(L+1) operand)
/// ```
///
/// so the scaling always lands on a matrix with `L+1` columns and the T×N
/// product `X·D⁻¹` is never materialized. That lets every caller pass a plain
/// view of its window — the OOS loops allocate nothing per iteration for X.
pub(super) fn t3prf_view(
    y: ArrayView2<'_, f64>,
    x_raw: ArrayView2<'_, f64>,
    inv_sd: &[f64],
    z: ArrayView2<'_, f64>,
    oos_raw: Option<ArrayView2<'_, f64>>,
    min_obs: usize,
) -> Result<Option<Tail>, Error> {
    let t = x_raw.nrows();
    if t < min_obs {
        return Ok(None);
    }

    // Pass 1: regress X on [1 | Z] → Phi (N×L, held transposed as the L×N tail)
    let dz = with_intercept(z);
    let ne1 = NormalEq::factor(dz.view())?;
    let mut rhs1 = dz.t().dot(&x_raw);
    scale_cols(&mut rhs1, inv_sd); // == dzᵀ·(X·D⁻¹)
    let beta1 = ne1.solve_normal(rhs1.view());
    let dp = with_intercept(beta1.slice(s![1.., ..]).t());
    Ok(Some(t3prf_tail(y, x_raw, inv_sd, &dp, oos_raw)?))
}

/// Three-pass outputs. The fitted series is not built here: only IS Full reads
/// it, while every OOS window reads just `yhatt` — materializing it there would
/// cost a matmul and a T×1 allocation per window, discarded immediately. Call
/// [`Tail::fitted`] where it is actually wanted.
pub(super) struct Tail {
    ds: Array2<f64>,
    beta3: Array2<f64>,
    pub(super) yhatt: f64,
}

impl Tail {
    pub(super) fn fitted(&self) -> Array2<f64> {
        self.ds.dot(&self.beta3)
    }
}

/// Passes 2 and 3 plus the optional out-of-sample forecast, given the pass-1
/// design `dp = [1 | Phi]`. Shared by the direct pass-1 path above and the
/// downdated one used by OOS Recursive.
fn t3prf_tail(
    y: ArrayView2<'_, f64>,
    x_raw: ArrayView2<'_, f64>,
    inv_sd: &[f64],
    dp: &Array2<f64>,
    oos_raw: Option<ArrayView2<'_, f64>>,
) -> Result<Tail, Error> {
    let l = dp.ncols() - 1;

    // Pass 2: regress Xᵀ on [1 | Phi] → Sigma (T×L).
    // dpᵀ·Xᵀ == (X·dp)ᵀ, so form the small T×(L+1) product and swap axes; the
    // T×N transpose of X is never materialized either.
    let ne2 = NormalEq::factor(dp.view())?;
    let mut dps = dp.clone();
    scale_rows(&mut dps, inv_sd); // == D⁻¹·dp, so X·dps == (X·D⁻¹)·dp
    let beta2 = ne2.solve_normal(x_raw.dot(&dps).reversed_axes().view());

    // Pass 3: regress y on [1 | Sigma]
    let ds = with_intercept(beta2.slice(s![1.., ..]).t());
    let ne3 = NormalEq::factor(ds.view())?;
    let beta3 = ne3.solve_normal(ds.t().dot(&y).view());

    let yhatt = match oos_raw {
        None => f64::NAN,
        Some(oos) => {
            // reuse pass 2's factorization and its scaled design
            let b_oos = ne2.solve_normal(oos.dot(&dps).reversed_axes().view());
            (0..l).fold(beta3[[0, 0]], |acc, j| {
                acc + b_oos[[j + 1, 0]] * beta3[[j + 1, 0]]
            })
        }
    };
    Ok(Tail { ds, beta3, yhatt })
}

// ── OOS window specialisations ──────────────────────────────────────────────

/// Full-sample quantities shared read-only across the windows of an OOS run.
///
/// Every window keeps all rows but one contiguous block — an interior block for
/// Cross Val, the suffix `[end, T)` for Recursive — so its pass-1 cross products
/// are the full-sample ones minus that block's contribution: an O(drop·N·L)
/// downdate instead of an O(keep·N·L) product. `X` is the raw panel; each window
/// is scaled by its own deviation alone.
pub(super) struct FullSample {
    dz: Array2<f64>,           // [1 | Z]    T×(L+1)
    ztz: Array2<f64>,          // dzᵀ·dz     (L+1)×(L+1)
    ztx: Array2<f64>,          // dzᵀ·X      (L+1)×N
    col: (Vec<f64>, Vec<f64>), // column sums and Σ(x−μ)², for the std downdate
}

impl FullSample {
    pub(super) fn new(x: ArrayView2<'_, f64>, z: ArrayView2<'_, f64>) -> Self {
        let dz = with_intercept(z);
        let ztz = dz.t().dot(&dz);
        let ztx = dz.t().dot(&x);
        Self {
            dz,
            ztz,
            ztx,
            col: full_col_stats(x),
        }
    }

    /// Pass-1 normal equations for the window that drops rows `[lo, hi)`:
    /// `(dz_keptᵀ·dz_kept, dz_keptᵀ·X_kept·D⁻¹)`.
    fn pass1_downdated(
        &self,
        x: ArrayView2<'_, f64>,
        lo: usize,
        hi: usize,
        inv_sd: &[f64],
    ) -> (Array2<f64>, Array2<f64>) {
        let dz_drop = self.dz.slice(s![lo..hi, ..]);
        let x_drop = x.slice(s![lo..hi, ..]);
        let ztz = &self.ztz - &dz_drop.t().dot(&dz_drop);
        let mut rhs = &self.ztx - &dz_drop.t().dot(&x_drop);
        scale_cols(&mut rhs, inv_sd);
        (ztz, rhs)
    }
}

/// One Recursive window: fit on the prefix `[0, end)` and forecast row `t`; `None` when the
/// window leaves a column out, which only the per-regression path can fit.
///
/// The prefix is the full sample minus the suffix `[end, T)`, so pass 1 and the
/// column std both come from downdating that block — O((T−end)·N·L) instead of
/// O(end·N·L), the cheaper side of the trade for every window past the halfway
/// point (and `kept_inv_std` falls back to a direct pass below it).
///
/// Pass 2 runs on the prefix slice itself: unlike Cross Val the kept rows are
/// contiguous, so it is a zero-copy view and there is nothing to gain from
/// computing over the full matrix.
pub(super) fn rec_step(
    full: &FullSample,
    x: ArrayView2<'_, f64>,
    y: ArrayView2<'_, f64>,
    t: usize,
    end: usize,
    min_obs: usize,
) -> Result<Option<f64>, Error> {
    let rows = x.nrows();
    if end < min_obs {
        return Ok(Some(f64::NAN));
    }

    let inv_sd = kept_inv_std(x, end, rows, &full.col);
    if inv_sd.iter().any(|v| v.is_nan()) {
        return Ok(None);
    }
    let (ztz, rhs1) = full.pass1_downdated(x, end, rows, &inv_sd);
    let beta1 = Chol::new(ztz.view())?.solve(rhs1.view());
    let dp = with_intercept(beta1.slice(s![1.., ..]).t());

    let tail = t3prf_tail(
        y.slice(s![..end, ..]),
        x.slice(s![..end, ..]),
        &inv_sd,
        &dp,
        Some(x.slice(s![t..=t, ..])),
    )?;
    Ok(Some(tail.yhatt))
}

/// A Cross Val fold: forecast row `t` with rows `[lo, hi)` held out.
#[derive(Clone, Copy)]
pub(super) struct CvWindow {
    pub(super) t: usize,
    pub(super) lo: usize,
    pub(super) hi: usize,
}

/// One Cross Val window: fit on every row outside `[lo, hi)`, forecast row `t`.
/// Returns `(forecast, rollfore)`, the forecast `None` when the window leaves a column
/// out, which only the per-regression path can fit.
///
/// X is never gathered. Pass 1 downdates the precomputed full-sample cross
/// products by the dropped block, and pass 2's `X_kept·dps` is just `X_full·dps`
/// with the dropped rows skipped — identical flops, but the only per-window copy
/// is `L+1` wide instead of `N` wide. Row `t` of that same product is the
/// out-of-sample design, so the forecast costs nothing extra.
pub(super) fn cv_step(
    pre: &FullSample,
    x: ArrayView2<'_, f64>,
    y: ArrayView2<'_, f64>,
    win: CvWindow,
    min_obs: usize,
) -> Result<(Option<f64>, f64), Error> {
    let CvWindow { t, lo, hi } = win;
    let rows = x.nrows();
    let l = pre.dz.ncols() - 1;
    let keep = rows - (hi - lo);

    // prevailing mean of the kept response, the OOS R² benchmark
    let (mut ysum, mut yn) = (0.0_f64, 0_usize);
    for i in (0..lo).chain(hi..rows) {
        let v = y[[i, 0]];
        if !v.is_nan() {
            ysum += v;
            yn += 1;
        }
    }
    let roll = if yn > 0 { ysum / yn as f64 } else { f64::NAN };
    if keep < min_obs {
        return Ok((Some(f64::NAN), roll));
    }

    let inv_sd = kept_inv_std(x, lo, hi, &pre.col);
    if inv_sd.iter().any(|v| v.is_nan()) {
        return Ok((None, roll));
    }
    let (ztz, rhs1) = pre.pass1_downdated(x, lo, hi, &inv_sd);
    let beta1 = Chol::new(ztz.view())?.solve(rhs1.view());
    let dp = with_intercept(beta1.slice(s![1.., ..]).t());

    // Pass 2 — over every row; the kept ones are read out below
    let ne2 = NormalEq::factor(dp.view())?;
    let mut dps = dp.clone();
    scale_rows(&mut dps, &inv_sd);
    let w_full = x.dot(&dps); // T×(L+1)
    let b2 = ne2.solve_normal(w_full.t()); // (L+1)×T

    // Pass 3 — gather the kept design and response together, L+1 wide
    let mut ds = Array2::<f64>::ones((keep, l + 1));
    let mut y_kept = Array2::<f64>::zeros((keep, 1));
    for (oi, si) in (0..lo).chain(hi..rows).enumerate() {
        for j in 0..l {
            ds[[oi, j + 1]] = b2[[j + 1, si]];
        }
        y_kept[[oi, 0]] = y[[si, 0]];
    }
    let ne3 = NormalEq::factor(ds.view())?;
    let beta3 = ne3.solve_normal(ds.t().dot(&y_kept).view());

    // column t of b2 is already the out-of-sample solve
    let yhatt = (0..l).fold(beta3[[0, 0]], |acc, j| {
        acc + b2[[j + 1, t]] * beta3[[j + 1, 0]]
    });
    Ok((Some(yhatt), roll))
}
