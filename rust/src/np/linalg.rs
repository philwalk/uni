//! NumPy's `np.linalg` on [`MatD`]: `np::linalg::lstsq(&a, &b)`. The Scala twin is
//! `uni.data.np.linalg`.

use crate::udata::MatD;

/// LAPACK's machine precision, `dlamch('E')`: what `gelsd` takes for an `rcond` outside (0, 1).
const LAPACK_EPS: f64 = f64::EPSILON / 2.0;

/// The sum of `at(0)..at(n - 1)`, in order.
fn total(n: usize, at: impl Fn(usize) -> f64) -> f64 {
    (0..n).fold(0.0, |s, i| s + at(i))
}

/// `np.linalg.lstsq(a, b)`: [`lstsq_rcond`] with NumPy's default `rcond`, machine epsilon times
/// the larger dimension of `a`.
///
/// # Panics
/// As [`lstsq_rcond`].
#[must_use]
pub fn lstsq(a: &MatD, b: &MatD) -> (MatD, Vec<f64>, usize, Vec<f64>) {
    lstsq_rcond(a, b, f64::EPSILON * a.rows().max(a.cols()) as f64)
}

/// `np.linalg.lstsq(a, b, rcond=rcond)`: `(x, residuals, rank, s)`. `x` minimises `‖a·x − b‖`
/// for each column of `b`, the least-norm such `x` when `a` lacks full rank; `residuals` holds
/// each column's sum of squared residuals when `a` has more rows than columns and full column
/// rank, and is empty otherwise; `s` holds the singular values of `a`, descending. Singular values
/// at or below `rcond` times the largest count as zero; an `rcond` outside (0, 1) means LAPACK's
/// machine precision, as in NumPy.
///
/// Solved through [`MatD::svd`], not LAPACK's `gelsd`: the values agree with NumPy's, and with
/// the Scala twin's, to a tolerance (a relative 1e-10 on a well-conditioned `a`), not to the bit,
/// and a singular value within rounding of the cut-off may count differently.
///
/// # Panics
/// If `b` does not have `a`'s rows, or `a` holds a NaN or an infinity (NumPy raises
/// `LinAlgError`).
#[must_use]
pub fn lstsq_rcond(a: &MatD, b: &MatD, rcond: f64) -> (MatD, Vec<f64>, usize, Vec<f64>) {
    let (m, n, k) = (a.rows(), a.cols(), b.cols());
    assert!(b.rows() == m, "lstsq: b has {} rows, a has {m}", b.rows());
    assert!(
        (0..m).all(|i| (0..n).all(|j| a.at(i, j).is_finite())),
        "lstsq: a holds a NaN or an infinity"
    );
    let (vectors, s) = if m > 0 && n > 0 {
        let (u, s, vt) = a.svd();
        (Some((u, vt)), s)
    } else {
        (None, Vec::new())
    };
    let ratio = if rcond > 0.0 && rcond < 1.0 {
        rcond
    } else {
        LAPACK_EPS
    };
    let cut = ratio * s.first().copied().unwrap_or(0.0);
    let rank = s.iter().filter(|&&v| v > cut).count();
    let x: Vec<f64> = match &vectors {
        Some((u, vt)) => {
            let scaled: Vec<f64> = (0..rank * k)
                .map(|at| total(m, |r| u.at(r, at / k) * b.at(r, at % k)) / s[at / k])
                .collect();
            (0..n * k)
                .map(|at| total(rank, |i| vt.at(i, at / k) * scaled[i * k + at % k]))
                .collect()
        }
        None => vec![0.0; n * k],
    };
    let residuals: Vec<f64> = if m > n && rank == n {
        (0..k)
            .map(|j| {
                total(m, |r| {
                    let d = total(n, |c| a.at(r, c) * x[c * k + j]) - b.at(r, j);
                    d * d
                })
            })
            .collect()
    } else {
        Vec::new()
    };
    (MatD::create(x, n, k), residuals, rank, s)
}
