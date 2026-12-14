//! NumPy's `np.linalg` on [`MatD`]: `np::linalg::lstsq(&a, &b)`. The Scala twin is
//! `uni.data.np.linalg`.

mod bdsqr;
mod bidiagonal;
mod fused;

use crate::udata::MatD;

/// LAPACK's machine precision, `dlamch('E')`: what `gelsd` takes for an `rcond` outside (0, 1).
const LAPACK_EPS: f64 = f64::EPSILON / 2.0;

/// The most columns of a square solve (rows of a wide one) the one-sided Jacobi SVD takes: the
/// two-stage SVD of [`bidiagonal`] is faster past it, and up to it a square solve is the Scala
/// twin's to the bit.
const JACOBI_COLS: usize = 8;

/// An `a` whose largest magnitude lies outside [2^-400, 2^400] is scaled by a power of two first,
/// so that no sum of squares in the QR, the bidiagonalisation or the Jacobi sweeps overflows or
/// underflows.
const SCALE_EXPONENT: i32 = 400;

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
/// An `a` of at most 8 columns (8 rows when it is wide) takes a one-sided Jacobi SVD: a tall one
/// is first reduced by a Householder QR to its square triangle, a wide one solved through `aᵀ`.
/// A larger `a` takes a two-stage SVD: a Householder bidiagonalisation (of the QR's triangle
/// when `a` has at least 1.6 times as many rows as columns, of `aᵀ`'s when it is wide), then
/// implicit-shift QR on the bidiagonal, `b` taken through the left reflections and `U` never
/// formed; when every singular value clears the cut-off, `x` is back-substituted through the
/// bidiagonal. The residuals are the squares of `Qᵀb` below row n, as in LAPACK's `gelsd`
/// (NumPy's driver). The values agree with NumPy's, and with the Scala twin's, to a tolerance (a
/// relative 1e-10 on a well-conditioned `a`), not to the bit, and a singular value within
/// rounding of the cut-off may count differently. Where the Scala twin also solves by Jacobi (a
/// square solve of at most 8 columns, after the QR when `a` is tall), the two agree to the bit.
///
/// # Panics
/// If `b` does not have `a`'s rows, or `a` holds a NaN or an infinity (NumPy raises
/// `LinAlgError`).
#[must_use]
pub fn lstsq_rcond(a: &MatD, b: &MatD, rcond: f64) -> (MatD, Vec<f64>, usize, Vec<f64>) {
    let (m, n, k) = (a.rows(), a.cols(), b.cols());
    assert!(b.rows() == m, "lstsq: b has {} rows, a has {m}", b.rows());
    let row_a = a.flatten();
    assert!(
        row_a.iter().all(|v| v.is_finite()),
        "lstsq: a holds a NaN or an infinity"
    );
    let scale = scaling(row_a.iter().fold(0.0, |top: f64, v| top.max(v.abs())));
    let ratio = if rcond > 0.0 && rcond < 1.0 {
        rcond
    } else {
        LAPACK_EPS
    };
    let cb = column_major(&b.flatten(), m, k, 1.0);
    let ((x, rank, s), residuals) = if m.min(n) > JACOBI_COLS {
        bidiagonal::solve(&row_a, (m, n, k), &cb, scale, ratio)
    } else {
        None
    }
    .unwrap_or_else(|| by_jacobi(&row_a, (m, n, k), cb, scale, ratio));
    (
        MatD::create(x.iter().map(|v| v * scale).collect(), n, k),
        residuals,
        rank,
        s.iter().map(|v| v / scale).collect(),
    )
}

/// [`lstsq_rcond`]'s solve by the one-sided Jacobi SVD, on the row-major m×n `row_a` (times
/// `scale`) and the column-major m×k `cb`: `((x row-major, rank, singular values), residuals)`.
/// Also the solve of a larger `a` should the bidiagonal's QR not converge.
fn by_jacobi(
    row_a: &[f64],
    (m, n, k): (usize, usize, usize),
    mut cb: Vec<f64>,
    scale: f64,
    ratio: f64,
) -> ((Vec<f64>, usize, Vec<f64>), Vec<f64>) {
    if m > n {
        let mut ca = column_major(row_a, m, n, scale);
        householder(&mut ca, m, n, &mut cb, k);
        let tails: Vec<f64> = (0..k)
            .map(|j| {
                let tail = &cb[j * m + n..(j + 1) * m];
                dot(tail, tail)
            })
            .collect();
        let solved = jacobi_solve(
            triangle(&ca, m, n),
            n,
            &leading(&cb, m, n, k),
            k,
            ratio,
            false,
        );
        let residuals = if solved.1 == n { tails } else { Vec::new() };
        (solved, residuals)
    } else if m == 0 {
        ((vec![0.0; n * k], 0, Vec::new()), Vec::new())
    } else if m == n {
        let ca = column_major(row_a, m, n, scale);
        (jacobi_solve(ca, n, &cb, k, ratio, false), Vec::new())
    } else {
        // aᵀ laid out by columns is a laid out by rows.
        let at: Vec<f64> = row_a.iter().map(|v| v * scale).collect();
        (jacobi_solve(at, m, &cb, k, ratio, true), Vec::new())
    }
}

/// `2^e` for `e` in [-1074, 1023], exactly.
fn pow2(e: i32) -> f64 {
    if e >= -1022 {
        f64::from_bits(((e + 1023) as u64) << 52)
    } else {
        f64::from_bits(1u64 << (e + 1074))
    }
}

/// The power of two that brings a largest magnitude `top` near 1 when it lies outside the safe
/// range, else 1.
fn scaling(top: f64) -> f64 {
    let limit = pow2(SCALE_EXPONENT);
    if top > 0.0 && (top < 1.0 / limit || top > limit) {
        // Java's `Math.getExponent`: the unbiased exponent, -1023 for a subnormal.
        let exponent = ((top.to_bits() >> 52) & 0x7ff) as i32 - 1023;
        pow2(-exponent)
    } else {
        1.0
    }
}

/// The row-major r×c `a`, times `scale`, laid out by columns.
fn column_major(a: &[f64], r: usize, c: usize, scale: f64) -> Vec<f64> {
    let mut out = vec![0.0; r * c];
    for i in 0..r {
        for j in 0..c {
            out[j * r + i] = a[i * c + j] * scale;
        }
    }
    out
}

/// The first `rows` rows of the column-major r×c `a` (r ≥ 1).
fn leading(a: &[f64], r: usize, rows: usize, c: usize) -> Vec<f64> {
    a.chunks_exact(r)
        .take(c)
        .flat_map(|col| &col[..rows])
        .copied()
        .collect()
}

/// The upper triangle of the first n rows of the column-major r×n `a`, as an n×n column-major
/// matrix.
fn triangle(a: &[f64], r: usize, n: usize) -> Vec<f64> {
    let mut out = vec![0.0; n * n];
    for j in 0..n {
        out[j * n..=j * n + j].copy_from_slice(&a[j * r..=j * r + j]);
    }
    out
}

/// `x · y` over four running sums, combined as the Scala twin combines them.
fn dot(x: &[f64], y: &[f64]) -> f64 {
    let (xs, ys) = (x.chunks_exact(4), y.chunks_exact(4));
    let rest = xs
        .remainder()
        .iter()
        .zip(ys.remainder())
        .fold(0.0, |s, (a, b)| s + a * b);
    let (mut s0, mut s1, mut s2, mut s3) = (0.0, 0.0, 0.0, 0.0);
    for (a, b) in xs.zip(ys) {
        s0 += a[0] * b[0];
        s1 += a[1] * b[1];
        s2 += a[2] * b[2];
        s3 += a[3] * b[3];
    }
    ((s0 + s1) + (s2 + s3)) + rest
}

/// `y -= f · x`.
fn subtract_scaled(f: f64, x: &[f64], y: &mut [f64]) {
    for (yi, xi) in y.iter_mut().zip(x) {
        *yi -= f * xi;
    }
}

/// Householder QR of the column-major m×n `a` (m > n) in place, its reflections applied to the
/// column-major m×k `b`: on return the upper triangle of `a`'s first n rows holds R, with R(j, j)
/// of the sign opposite to the column's leading element, and `b` holds Qᵀb.
fn householder(a: &mut [f64], m: usize, n: usize, b: &mut [f64], k: usize) {
    for j in 0..n {
        let at = j * m + j;
        let norm = {
            let v = &a[at..(j + 1) * m];
            dot(v, v).sqrt()
        };
        if norm != 0.0 {
            let lead = a[at];
            let beta = if lead >= 0.0 { -norm } else { norm };
            a[at] = lead - beta;
            let tau = -1.0 / (beta * (lead - beta));
            let (left, right) = a.split_at_mut((j + 1) * m);
            let v = &left[at..];
            for col in right.chunks_exact_mut(m) {
                let target = &mut col[j..];
                subtract_scaled(tau * dot(v, target), v, target);
            }
            for col in b.chunks_exact_mut(m).take(k) {
                let target = &mut col[j..];
                subtract_scaled(tau * dot(v, target), v, target);
            }
            left[at] = beta;
        }
    }
}

/// The least-norm `x` minimising `‖a·x − c‖` by a one-sided Jacobi SVD of the column-major `u`
/// (r×cols), which it overwrites: for a square `a` (or a tall one's triangle) `u` is `a` and `c`
/// its r×k column-major right-hand sides; for a wide one (`wide`, cols ≥ 1) `u` is `aᵀ` and `c`
/// the cols×k right-hand sides. Returns `(x row-major, rank, singular values descending)`, values
/// at or below `ratio` times the largest counted as zero.
fn jacobi_solve(
    mut u: Vec<f64>,
    cols: usize,
    c: &[f64],
    k: usize,
    ratio: f64,
    wide: bool,
) -> (Vec<f64>, usize, Vec<f64>) {
    if cols == 0 {
        return (Vec::new(), 0, Vec::new());
    }
    let r = u.len() / cols;
    let out_len = if wide { r } else { cols };
    let v = jacobi(&mut u, r, cols);
    let norms: Vec<f64> = u.chunks_exact(r).map(|col| dot(col, col).sqrt()).collect();
    let mut order: Vec<usize> = (0..cols).collect();
    order.sort_by(|&p, &q| norms[q].total_cmp(&norms[p]));
    let s: Vec<f64> = order.iter().map(|&j| norms[j]).collect();
    let cut = ratio * s[0];
    let rank = s.iter().filter(|&&v| v > cut).count();
    let (dot_side, dot_len, out_side) = if wide { (&v, cols, &u) } else { (&u, r, &v) };
    let mut x = vec![0.0; out_len * k];
    for l in 0..k {
        let cl = &c[l * dot_len..(l + 1) * dot_len];
        for (t, &j) in order.iter().take(rank).enumerate() {
            let y = dot(&dot_side[j * dot_len..(j + 1) * dot_len], cl) / s[t] / s[t];
            for (row, &w) in out_side[j * out_len..(j + 1) * out_len].iter().enumerate() {
                x[row * k + l] += y * w;
            }
        }
    }
    (x, rank, s)
}

/// One-sided (Hestenes) Jacobi on the columns of the column-major r×n `u`, in place, until every
/// pair is orthogonal to working precision: returns the column-major n×n rotation `v` that `u`
/// was multiplied by.
fn jacobi(u: &mut [f64], r: usize, n: usize) -> Vec<f64> {
    let mut v = vec![0.0; n * n];
    for d in 0..n {
        v[d * n + d] = 1.0;
    }
    for _sweep in 0..100 {
        let mut rotated = false;
        for p in 0..n {
            for q in (p + 1)..n {
                rotated |= rotate(u, &mut v, r, n, p, q);
            }
        }
        if !rotated {
            break;
        }
    }
    v
}

/// One Jacobi rotation of columns `p` < `q` of `u` (r×n) and `v` (n×n); false, and nothing
/// turned, when the two columns of `u` are already orthogonal to working precision.
fn rotate(u: &mut [f64], v: &mut [f64], r: usize, n: usize, p: usize, q: usize) -> bool {
    let (mut alpha, mut beta, mut gamma) = (0.0, 0.0, 0.0);
    for (&up, &uq) in u[p * r..(p + 1) * r].iter().zip(&u[q * r..(q + 1) * r]) {
        alpha += up * up;
        beta += uq * uq;
        gamma += up * uq;
    }
    if gamma == 0.0 || gamma.abs() <= f64::EPSILON * alpha.sqrt() * beta.sqrt() {
        return false;
    }
    let zeta = (beta - alpha) / (2.0 * gamma);
    let sign = if zeta >= 0.0 { 1.0 } else { -1.0 };
    let t = sign / (zeta.abs() + (1.0 + zeta * zeta).sqrt());
    let cos = 1.0 / (1.0 + t * t).sqrt();
    let sin = cos * t;
    turn(u, p, q, r, cos, sin);
    turn(v, p, q, n, cos, sin);
    true
}

/// Columns `p` < `q` of the column-major `a`, each `len` long, turned by the rotation (cos, sin).
fn turn(a: &mut [f64], p: usize, q: usize, len: usize, cos: f64, sin: f64) {
    let (left, right) = a.split_at_mut(q * len);
    for (ap, aq) in left[p * len..(p + 1) * len]
        .iter_mut()
        .zip(&mut right[..len])
    {
        let (x, y) = (*ap, *aq);
        *ap = cos * x - sin * y;
        *aq = sin * x + cos * y;
    }
}
