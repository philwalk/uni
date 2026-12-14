//! The large-system path of [`super::lstsq_rcond`]: an SVD in two stages, a Householder
//! bidiagonalisation (LAPACK's `dgebd2`) and implicit-shift QR on the bidiagonal (LAPACK's
//! `dbdsqr`), the left transformations applied to the right-hand sides and never formed.
//!
//! The singular values come from the bidiagonal's QR without vectors. When all of them clear the
//! cut-off, `x` is the back-substitution through the bidiagonal, taken through the right
//! reflections; otherwise the QR runs again turning the right singular vectors and the
//! right-hand sides, and `x` keeps only the components above the cut-off.

use super::bdsqr::Rows;
use super::bdsqr::bdsqr;
use super::column_major;
use super::fused;
use super::householder;
use super::leading;
use super::triangle;
#[cfg(target_arch = "x86_64")]
use crate::np::has_avx2;
use crate::np::wide;

/// Running sums in a product: enough independent additions to keep a core's adders busy.
const LANES: usize = 8;

/// A solve's `(x row-major, rank, singular values descending)`, then the residuals.
type Solution = ((Vec<f64>, usize, Vec<f64>), Vec<f64>);

/// [`reduce`]'s `(x column-major, rank, singular values descending, sums of squares below row n)`.
type Reduced = (Vec<f64>, usize, Vec<f64>, Vec<f64>);

/// `lstsq_rcond` on the row-major m×n `row_a` (times `scale`) and the column-major m×k `cb`, both
/// m and n at least 1: an `a` with at least 1.6 times as many rows as columns (LAPACK's `gelsd`
/// crossover) is first reduced by the QR to its triangle; a wide one is solved as the transpose
/// of its `aᵀ`'s triangle, then taken back through that QR. `None` when the bidiagonal's QR does
/// not converge.
pub(super) fn solve(
    row_a: &[f64],
    (m, n, k): (usize, usize, usize),
    cb: &[f64],
    scale: f64,
    ratio: f64,
) -> Option<Solution> {
    if m < n {
        // aᵀ laid out by columns is a laid out by rows.
        let mut at: Vec<f64> = row_a.iter().map(|v| v * scale).collect();
        let taus = wide(|| qr(&mut at, n, m));
        let (x, rank, s, _) = reduce(lower_transpose(&at, n, m), m, m, cb.to_vec(), k, ratio)?;
        let x = expand(&x, &at, &taus, (n, m, k));
        return Some(((row_major(&x, n, k), rank, s), Vec::new()));
    }
    let mut ca = column_major(row_a, m, n, scale);
    let (x, rank, s, tails) = if m > n && 5 * m >= 8 * n {
        let mut c = cb.to_vec();
        householder(&mut ca, m, n, &mut c, k);
        let tails = c
            .chunks_exact(m)
            .take(k)
            .map(|col| sum_squares(&col[n..]))
            .collect();
        let (x, rank, s, _) = reduce(triangle(&ca, m, n), n, n, leading(&c, m, n, k), k, ratio)?;
        (x, rank, s, tails)
    } else {
        reduce(ca, m, n, cb.to_vec(), k, ratio)?
    };
    let residuals = if m > n && rank == n {
        tails
    } else {
        Vec::new()
    };
    Some(((row_major(&x, n, k), rank, s), residuals))
}

/// The column-major r×c `x` laid out by rows.
fn row_major(x: &[f64], r: usize, c: usize) -> Vec<f64> {
    (0..r * c).map(|at| x[(at % c) * r + at / c]).collect()
}

/// The least-norm `x` minimising `‖a·x − c‖` for the column-major m×n `a` (m ≥ n ≥ 1) and m×k
/// `c`: `(x column-major n×k, rank, singular values descending, each column's sum of squares of
/// Qᵀc below row n)`.
fn reduce(
    mut a: Vec<f64>,
    m: usize,
    n: usize,
    mut c: Vec<f64>,
    k: usize,
    ratio: f64,
) -> Option<Reduced> {
    let b = bidiagonalise(&mut a, m, n, &mut c, k);
    let tails = c
        .chunks_exact(m)
        .take(k)
        .map(|col| sum_squares(&col[n..]))
        .collect();
    let (mut d, mut e) = (b.d.clone(), b.e.clone());
    if !bdsqr(&mut d, &mut e, &mut Rows::none(), &mut Rows::none()) {
        return None;
    }
    let mut s: Vec<f64> = d.iter().map(|v| v.abs()).collect();
    s.sort_by(|p, q| q.total_cmp(p));
    let cut = ratio * s[0];
    let rank = s.iter().filter(|&&v| v > cut).count();
    let mut x = vec![0.0; n * k];
    if rank == n {
        for (xl, cl) in x.chunks_exact_mut(n).zip(c.chunks_exact(m)) {
            back_substitute(&b.d, &b.e, &cl[..n], xl);
        }
    } else {
        let mut vt = vec![0.0; n * n];
        vt.iter_mut().step_by(n + 1).for_each(|v| *v = 1.0);
        let mut ct: Vec<f64> = (0..n * k).map(|at| c[(at % k) * m + at / k]).collect();
        let (mut d, mut e) = (b.d.clone(), b.e.clone());
        let turned = bdsqr(
            &mut d,
            &mut e,
            &mut Rows::new(&mut vt, n),
            &mut Rows::new(&mut ct, k),
        );
        if !turned {
            return None;
        }
        for (i, &di) in d.iter().enumerate().filter(|&(_, &di)| di > cut) {
            let v = &vt[i * n..(i + 1) * n];
            for (l, xl) in x.chunks_exact_mut(n).enumerate() {
                add_scaled(ct[i * k + l] / di, v, xl);
            }
        }
    }
    x.chunks_exact_mut(n).for_each(|xl| b.apply_p(xl));
    Some((x, rank, s, tails))
}

/// `y` with `B·y = c` for the upper bidiagonal B of diagonal `d` and superdiagonal `e`.
fn back_substitute(d: &[f64], e: &[f64], c: &[f64], y: &mut [f64]) {
    let n = d.len();
    y[n - 1] = c[n - 1] / d[n - 1];
    for i in (0..n - 1).rev() {
        y[i] = (c[i] - e[i] * y[i + 1]) / d[i];
    }
}

/// The upper bidiagonal `B = Qᵀ·a·P` of an m×n `a` (m ≥ n ≥ 1): its diagonal, its superdiagonal,
/// and the reflections whose product is `P`.
struct Bidiagonal {
    d: Vec<f64>,
    e: Vec<f64>,
    /// `τ` of `P`'s reflections `I − τ·u·uᵀ`, the i-th acting on coordinates i+1 onwards.
    taus: Vec<f64>,
    /// Their `u` (`u[0] = 1`) end to end, the i-th n − 1 − i long.
    us: Vec<f64>,
}

impl Bidiagonal {
    /// `x ← P·x` for an `x` of n coordinates.
    fn apply_p(&self, x: &mut [f64]) {
        let n = self.d.len();
        let mut end = self.us.len();
        for (i, &tau) in self.taus.iter().enumerate().rev() {
            let u = &self.us[end - (n - 1 - i)..end];
            end -= n - 1 - i;
            if tau != 0.0 {
                let seg = &mut x[i + 1..];
                subtract_scaled(tau * dot(u, seg), u, seg);
            }
        }
    }
}

/// Trailing columns the fused pass takes together: the left reflection's `v`, the pending right
/// reflection's `w` and the product being gathered are loaded once for all of them.
const GROUP: usize = 4;

/// Householder bidiagonalisation of the column-major m×n `a` (m ≥ n ≥ 1), each left reflection
/// also applied to the column-major m×k `c`; `a` is left as scratch. A step takes one pass over
/// the trailing columns, [`GROUP`] at a time while they are in cache: the previous step's right
/// reflection, this step's left one, and their share of the product the next right reflection
/// needs. The same bits with or without AVX2.
fn bidiagonalise(a: &mut [f64], m: usize, n: usize, c: &mut [f64], k: usize) -> Bidiagonal {
    #[cfg(target_arch = "x86_64")]
    if has_avx2() {
        // SAFETY: the processor has AVX2
        return unsafe { bidiagonalise_avx2(a, (m, n), c, k) };
    }
    bidiagonalise_with::<false>(a, (m, n), c, k)
}

/// [`bidiagonalise`] built for 256-bit registers.
#[cfg(target_arch = "x86_64")]
#[target_feature(enable = "avx2")]
fn bidiagonalise_avx2(a: &mut [f64], dims: (usize, usize), c: &mut [f64], k: usize) -> Bidiagonal {
    bidiagonalise_with::<true>(a, dims, c, k)
}

/// [`bidiagonalise`], its column kernels AVX2's when `AVX2`.
#[inline(always)]
fn bidiagonalise_with<const AVX2: bool>(
    a: &mut [f64],
    (m, n): (usize, usize),
    c: &mut [f64],
    k: usize,
) -> Bidiagonal {
    let mut b = Bidiagonal {
        d: Vec::with_capacity(n),
        e: Vec::with_capacity(n - 1),
        taus: Vec::with_capacity(n - 1),
        us: Vec::with_capacity(n * (n - 1) / 2),
    };
    let (mut v, mut w, mut gather, mut row) =
        (vec![0.0; m], vec![0.0; m], vec![0.0; m], vec![0.0; n]);
    // τ of the right reflection not yet applied below its row, and where its u starts in `us`.
    let (mut pending, mut u_at) = (0.0, 0);
    for i in 0..n {
        let len = m - i;
        let (done, trailing) = a.split_at_mut((i + 1) * m);
        let col = &mut done[i * m + i..];
        if pending != 0.0 {
            subtract_scaled(pending, &w[..len], col);
        }
        let (beta, tau, _) = reflector(col);
        b.d.push(beta);
        v[0] = 1.0;
        v[1..len].copy_from_slice(&col[1..]);
        let step = Step {
            v: &v[..len],
            tau,
            pending,
            u: &b.us[u_at..],
            w: &w[..len],
        };
        let gather = &mut gather[..len - 1];
        gather.fill(0.0);
        for (g, group) in trailing.chunks_mut(GROUP * m).enumerate() {
            let t = g * GROUP;
            if group.len() == GROUP * m {
                pass::<AVX2, GROUP>(&step, &mut columns(group, m, i), t, &mut row, gather);
            } else {
                for (j, col) in group.chunks_exact_mut(m).enumerate() {
                    pass::<AVX2, 1>(&step, &mut [&mut col[i..]], t + j, &mut row, gather);
                }
            }
        }
        for cl in c.chunks_exact_mut(m).take(k) {
            let cl = &mut cl[i..];
            subtract_scaled(tau * dot(step.v, cl), step.v, cl);
        }
        if i + 1 < n {
            let r = &mut row[..n - 1 - i];
            let (beta, tau, scale) = reflector(r);
            b.e.push(beta);
            b.taus.push(tau);
            u_at = b.us.len();
            b.us.push(1.0);
            b.us.extend_from_slice(&r[1..]);
            pending = tau;
            if tau != 0.0 {
                let base = &a[(i + 1) * m + i + 1..(i + 2) * m];
                for ((wt, &bt), &g) in w.iter_mut().zip(base).zip(gather.iter()) {
                    *wt = bt + scale * g;
                }
            }
        }
    }
    b
}

/// The rows from `i` of the `N` columns, each m long, of `group`.
fn columns<const N: usize>(group: &mut [f64], m: usize, i: usize) -> [&mut [f64]; N] {
    let mut cols = group.chunks_exact_mut(m).map(|col| &mut col[i..]);
    std::array::from_fn(|_| cols.next().unwrap_or_default())
}

/// What one step's pass applies to each trailing column, rows i onwards.
struct Step<'a> {
    /// The left reflection `I − τ·v·vᵀ` made from column i.
    v: &'a [f64],
    tau: f64,
    /// `τ` of the previous step's right reflection, 0 when it is the identity; its `u` from
    /// column i, and its product `w = a·u`.
    pending: f64,
    u: &'a [f64],
    w: &'a [f64],
}

/// The pass on the `N` trailing columns from the t-th: the pending right reflection and the left
/// one, each column's new row-i entry into `row[t..]`, and their share of the product the next
/// right reflection needs into `gather` (the first trailing column, u's leading 1, has none).
#[inline(always)]
fn pass<const AVX2: bool, const N: usize>(
    step: &Step,
    cols: &mut [&mut [f64]; N],
    t: usize,
    row: &mut [f64],
    gather: &mut [f64],
) {
    let products = if step.pending == 0.0 {
        std::array::from_fn(|j| dot(step.v, cols[j]))
    } else {
        let f = std::array::from_fn(|j| step.pending * step.u[t + 1 + j]);
        fused::update_dot::<AVX2, N>(cols, f, step.w, step.v)
    };
    let s = products.map(|p| step.tau * p);
    let mut r = [0.0; N];
    for (j, (col, &sj)) in cols.iter_mut().zip(&s).enumerate() {
        col[0] -= sj;
        row[t + j] = col[0];
        if t + j > 0 {
            r[j] = col[0];
        }
    }
    let mut below = cols.each_mut().map(|col| &mut col[1..]);
    fused::reflect_gather::<AVX2, N>(&mut below, s, &step.v[1..], r, gather);
}

/// The reflection `I − τ·v·vᵀ` (`v[0] = 1`) taking `x` to `β·e₁` (LAPACK's `dlarfg`): on return
/// `x[1..]` holds `v[1..]`; returns `(β, τ, 1 / (x[0] − β))`, `τ` 0 and `β` `x[0]` when `x[1..]`
/// is zero.
#[inline(always)]
fn reflector(x: &mut [f64]) -> (f64, f64, f64) {
    let alpha = x[0];
    let below = sum_squares(&x[1..]);
    if below == 0.0 {
        return (alpha, 0.0, 0.0);
    }
    let norm = (alpha * alpha + below).sqrt();
    let beta = if alpha >= 0.0 { -norm } else { norm };
    let scale = 1.0 / (alpha - beta);
    x[1..].iter_mut().for_each(|v| *v *= scale);
    (beta, (beta - alpha) / beta, scale)
}

/// Householder QR (LAPACK's `dgeqr2`) of the column-major r×c `a` (r > c) in place: R on and above
/// the diagonal, each reflection's `v` below it (`v[0] = 1`); returns their `τ`.
#[inline(always)]
fn qr(a: &mut [f64], r: usize, c: usize) -> Vec<f64> {
    (0..c)
        .map(|j| {
            let (done, rest) = a.split_at_mut((j + 1) * r);
            let col = &mut done[j * r + j..];
            let (beta, tau, _) = reflector(col);
            col[0] = 1.0;
            for cj in rest.chunks_exact_mut(r) {
                let cj = &mut cj[j..];
                subtract_scaled(tau * dot(col, cj), col, cj);
            }
            col[0] = beta;
            tau
        })
        .collect()
}

/// The transpose of the c×c triangle R of [`qr`]'s column-major r×c result, column-major.
fn lower_transpose(a: &[f64], r: usize, c: usize) -> Vec<f64> {
    let mut out = vec![0.0; c * c];
    for (q, col) in out.chunks_exact_mut(c).enumerate() {
        for (p, x) in col.iter_mut().enumerate().skip(q) {
            *x = a[p * r + q];
        }
    }
    out
}

/// `Q·[x; 0]` for each column of the column-major c×k `x`, Q the product of [`qr`]'s reflections
/// of the r×c `a`: column-major r×k.
fn expand(x: &[f64], a: &[f64], taus: &[f64], (r, c, k): (usize, usize, usize)) -> Vec<f64> {
    let mut out = vec![0.0; r * k];
    for (ol, xl) in out.chunks_exact_mut(r).zip(x.chunks_exact(c)) {
        ol[..c].copy_from_slice(xl);
        for (j, &tau) in taus.iter().enumerate().rev().filter(|&(_, &t)| t != 0.0) {
            let v = &a[j * r + j + 1..(j + 1) * r];
            let (head, seg) = ol[j..].split_at_mut(1);
            let s = tau * (head[0] + dot(v, seg));
            head[0] -= s;
            subtract_scaled(s, v, seg);
        }
    }
    out
}

/// `x · y` over [`LANES`] running sums.
#[inline(always)]
fn dot(x: &[f64], y: &[f64]) -> f64 {
    let y = &y[..x.len()];
    let (xs, x_rest) = x.as_chunks::<LANES>();
    let (ys, y_rest) = y.as_chunks::<LANES>();
    let mut acc = [0.0; LANES];
    for (p, q) in xs.iter().zip(ys) {
        for ((s, a), b) in acc.iter_mut().zip(p).zip(q) {
            *s += a * b;
        }
    }
    x_rest
        .iter()
        .zip(y_rest)
        .fold(lanes_sum(&acc), |s, (a, b)| s + a * b)
}

/// `x · x`.
#[inline(always)]
fn sum_squares(x: &[f64]) -> f64 {
    dot(x, x)
}

/// The lanes of `acc` summed pairwise.
#[inline(always)]
fn lanes_sum(acc: &[f64; LANES]) -> f64 {
    ((acc[0] + acc[1]) + (acc[2] + acc[3])) + ((acc[4] + acc[5]) + (acc[6] + acc[7]))
}

/// `y −= f·x`.
#[inline(always)]
fn subtract_scaled(f: f64, x: &[f64], y: &mut [f64]) {
    for (yi, xi) in y.iter_mut().zip(x) {
        *yi -= f * xi;
    }
}

/// `y += f·x`.
#[inline(always)]
fn add_scaled(f: f64, x: &[f64], y: &mut [f64]) {
    for (yi, xi) in y.iter_mut().zip(x) {
        *yi += f * xi;
    }
}

#[cfg(test)]
mod tests {
    #[cfg(target_arch = "x86_64")]
    use super::bidiagonalise_with;
    use super::solve;
    #[cfg(target_arch = "x86_64")]
    use crate::np::has_avx2;
    use crate::np::linalg::by_jacobi;
    #[cfg(target_arch = "x86_64")]
    use crate::np::linalg::column_major;

    /// A standard-normal m×n `a` (row-major), its last `copies` columns repeating its first, each
    /// column j scaled by `10^(grade·j / n)`.
    fn matrix(
        rng: &mut crate::NumPyRng,
        (m, n): (usize, usize),
        copies: usize,
        grade: f64,
    ) -> Vec<f64> {
        let mut a: Vec<f64> = (0..m * n).map(|_| rng.randn()).collect();
        for row in a.chunks_exact_mut(n) {
            for j in n - copies..n {
                row[j] = row[j - (n - copies)];
            }
            for (j, x) in row.iter_mut().enumerate() {
                *x *= 10f64.powf(grade * j as f64 / n as f64);
            }
        }
        a
    }

    /// The bidiagonalisation with AVX2's kernels and with the scalar ones, to the same bits.
    #[test]
    fn the_bidiagonalisation_is_the_same_with_or_without_avx2() {
        #[cfg(target_arch = "x86_64")]
        if has_avx2() {
            let mut rng = crate::NumPyRng::new(11);
            for (m, n, k) in [(9, 9, 1), (31, 23, 2), (64, 64, 0), (130, 97, 3)] {
                let a = column_major(&matrix(&mut rng, (m, n), 0, 0.0), m, n, 1.0);
                let c: Vec<f64> = (0..m * k).map(|_| rng.randn()).collect();
                let run = |avx2: bool| {
                    let (mut a, mut c) = (a.clone(), c.clone());
                    let b = if avx2 {
                        // SAFETY: the processor has AVX2
                        unsafe { super::bidiagonalise_avx2(&mut a, (m, n), &mut c, k) }
                    } else {
                        bidiagonalise_with::<false>(&mut a, (m, n), &mut c, k)
                    };
                    [b.d, b.e, b.taus, b.us, c]
                        .map(|v| v.iter().map(|x| x.to_bits()).collect::<Vec<_>>())
                };
                assert_eq!(run(true), run(false), "{m} x {n}");
            }
        }
    }

    /// The two-stage solve agrees with the one-sided Jacobi's on square, tall (bidiagonalised
    /// whole and after the QR) and wide systems, of full rank, rank-deficient and graded: the rank,
    /// the singular values, `x` and the residuals.
    #[test]
    fn the_solve_agrees_with_the_jacobi_solve() {
        let mut rng = crate::NumPyRng::new(20_261_213);
        for (m, n) in [
            (9, 9),
            (12, 12),
            (40, 40),
            (30, 24),
            (25, 21),
            (100, 20),
            (60, 12),
            (12, 30),
            (20, 90),
        ] {
            for (copies, grade) in [(0, 0.0), (0, 6.0), (3, 0.0), (2, 4.0)] {
                let a = matrix(&mut rng, (m, n), copies.min(m.min(n) - 1), grade);
                let a = if m < n && copies > 0 {
                    // a wide a lacks rank through repeated rows instead
                    let mut a = a;
                    for i in m - copies..m {
                        let (top, rest) = a.split_at_mut(i * n);
                        rest[..n].copy_from_slice(
                            &top[(i - (m - copies)) * n..(i - (m - copies) + 1) * n],
                        );
                    }
                    a
                } else {
                    a
                };
                let k = 2;
                let cb: Vec<f64> = (0..m * k).map(|_| rng.randn()).collect();
                let ratio = f64::EPSILON * m.max(n) as f64;
                let ((x, rank, s), residuals) =
                    solve(&a, (m, n, k), &cb, 1.0, ratio).expect("converges");
                let ((xj, rank_j, sj), residuals_j) =
                    by_jacobi(&a, (m, n, k), cb.clone(), 1.0, ratio);
                let shape = format!("{m} x {n}, {copies} copies, grade {grade}");
                assert_eq!(rank, rank_j, "{shape}");
                for (got, want) in s.iter().zip(&sj) {
                    assert!(
                        (got - want).abs() <= 1e-12 * sj[0],
                        "{shape}: s {got} for {want}"
                    );
                }
                // both solves are backward stable: x moves by up to the condition number times ε
                let condition = sj[0] / sj[rank_j - 1];
                let top = xj.iter().fold(1.0_f64, |t, v| t.max(v.abs()));
                for (got, want) in x.iter().zip(&xj) {
                    assert!(
                        (got - want).abs() <= 1e-13 * condition * top,
                        "{shape}: x {got} for {want}"
                    );
                }
                assert_eq!(residuals.len(), residuals_j.len(), "{shape}");
                for (got, want) in residuals.iter().zip(&residuals_j) {
                    assert!(
                        (got - want).abs() <= 1e-10 * want.max(1.0),
                        "{shape}: residual {got} for {want}"
                    );
                }
            }
        }
    }
}
