//! Small dense least squares for the per-regression passes.
//!
//! A well-posed fit is solved by Cholesky on its (centred) normal equations. A design that is
//! rank deficient to working precision takes the minimum-norm solution, as `np.linalg.lstsq`
//! does, through a Jacobi eigendecomposition of the uncentred Gram matrix.
//!
//! A run's coefficients live in [`Scratch`]: fixed arrays when it has at most
//! [`INLINE_FACTORS`] proxies, heap vectors when it has more.

use std::fmt::Debug;
use std::ops::Index;
use std::ops::IndexMut;

/// Most proxies (factors) whose regressions run in fixed arrays; a run with more takes the heap.
pub(super) const INLINE_FACTORS: usize = 4;

/// Coefficients the fixed arrays hold: the factors and an intercept.
const INLINE_K: usize = INLINE_FACTORS + 1;

/// A pivot below this fraction of its diagonal marks the design as rank deficient.
const PIVOT_FLOOR: f64 = 64.0 * f64::EPSILON;

/// Storage of a run's coefficient vectors and matrices.
pub(super) trait Buf:
    Clone
    + Debug
    + Send
    + Sync
    + Index<usize, Output = f64>
    + IndexMut<usize>
    + AsRef<[f64]>
    + AsMut<[f64]>
{
}

impl<T> Buf for T where
    T: Clone
        + Debug
        + Send
        + Sync
        + Index<usize, Output = f64>
        + IndexMut<usize>
        + AsRef<[f64]>
        + AsMut<[f64]>
{
}

/// Where a run's regressions keep their coefficients: a vector of [`stride`](Self::stride)
/// entries and a square matrix of that row stride, enough for every fit of the run (its proxies
/// and an intercept).
pub(super) trait Scratch: Copy + Debug + Send + Sync {
    type Vector: Buf;
    type Matrix: Buf;

    /// Entries of a vector, and the row stride of a matrix.
    fn stride(self) -> usize;

    /// A vector of `fill`.
    fn vector(self, fill: f64) -> Self::Vector;

    /// A matrix of zeros.
    fn matrix(self) -> Self::Matrix;
}

/// Fixed arrays, for a run with at most [`INLINE_FACTORS`] proxies.
#[derive(Clone, Copy, Debug)]
pub(super) struct Inline;

impl Scratch for Inline {
    type Vector = [f64; INLINE_K];
    type Matrix = [f64; INLINE_K * INLINE_K];

    #[inline(always)]
    fn stride(self) -> usize {
        INLINE_K
    }

    #[inline(always)]
    fn vector(self, fill: f64) -> Self::Vector {
        [fill; INLINE_K]
    }

    #[inline(always)]
    fn matrix(self) -> Self::Matrix {
        [0.0; INLINE_K * INLINE_K]
    }
}

/// Heap vectors, for a run with more proxies.
#[derive(Clone, Copy, Debug)]
pub(super) struct Heap {
    k: usize,
}

impl Heap {
    /// Scratch for a run with `factors` proxies.
    pub(super) fn new(factors: usize) -> Self {
        Self { k: factors + 1 }
    }
}

impl Scratch for Heap {
    type Vector = Vec<f64>;
    type Matrix = Vec<f64>;

    fn stride(self) -> usize {
        self.k
    }

    fn vector(self, fill: f64) -> Self::Vector {
        vec![fill; self.k]
    }

    fn matrix(self) -> Self::Matrix {
        vec![0.0; self.k * self.k]
    }
}

/// Solves `a·x = b` in place for symmetric positive-definite `a` (`k`×`k`, row-major).
/// Returns false, leaving `b` unspecified, when a pivot is not clearly positive.
pub(super) fn cholesky_solve<S: Scratch>(scratch: S, a: &[f64], k: usize, b: &mut [f64]) -> bool {
    let w = scratch.stride();
    let mut l = scratch.matrix();
    for i in 0..k {
        for j in 0..=i {
            let mut s = a[i * k + j];
            for p in 0..j {
                s -= l[i * w + p] * l[j * w + p];
            }
            if i == j {
                if s.is_nan() || s <= a[i * k + i] * PIVOT_FLOOR {
                    return false;
                }
                l[i * w + i] = s.sqrt();
            } else {
                l[i * w + j] = s / l[j * w + j];
            }
        }
    }
    for i in 0..k {
        let mut v = b[i];
        for p in 0..i {
            v -= l[i * w + p] * b[p];
        }
        b[i] = v / l[i * w + i];
    }
    for i in (0..k).rev() {
        let mut v = b[i];
        for p in (i + 1)..k {
            v -= l[p * w + i] * b[p];
        }
        b[i] = v / l[i * w + i];
    }
    true
}

/// Minimum-norm solution of the normal equations `g·x = b` (`g` = `AᵀA` of a design with
/// `rows` rows), eigenvalues below the Gram matrix's rounding level taken as zero: at or under
/// [`PIVOT_FLOOR`] of the largest, the share a computed zero eigenvalue stays within.
fn pinv_solve<S: Scratch>(scratch: S, g: &[f64], k: usize, rows: usize, b: &mut [f64]) {
    let w = scratch.stride();
    let mut a = scratch.matrix();
    let mut v = scratch.matrix();
    for i in 0..k {
        for j in 0..k {
            a[i * w + j] = g[i * k + j];
        }
        v[i * w + i] = 1.0;
    }
    jacobi(a.as_mut(), v.as_mut(), w, k);
    let lmax = (0..k).map(|i| a[i * w + i]).fold(0.0_f64, f64::max);
    let cutoff = lmax * PIVOT_FLOOR.max(f64::EPSILON * rows.max(k) as f64);
    let mut x = scratch.vector(0.0);
    for e in 0..k {
        let lambda = a[e * w + e];
        if lambda > cutoff {
            let proj = (0..k).map(|i| v[i * w + e] * b[i]).sum::<f64>() / lambda;
            for i in 0..k {
                x[i] += v[i * w + e] * proj;
            }
        }
    }
    b[..k].copy_from_slice(&x.as_ref()[..k]);
}

/// Cyclic Jacobi: diagonalises symmetric `a` (`k`×`k`, row stride `w`) in place, accumulating
/// eigenvectors in `v`'s columns.
fn jacobi(a: &mut [f64], v: &mut [f64], w: usize, k: usize) {
    for _ in 0..64 {
        let off: f64 = (0..k)
            .flat_map(|i| ((i + 1)..k).map(move |j| (i, j)))
            .map(|(i, j)| a[i * w + j] * a[i * w + j])
            .sum();
        if off == 0.0 {
            return;
        }
        for p in 0..k {
            for q in (p + 1)..k {
                let apq = a[p * w + q];
                if apq == 0.0 {
                    continue;
                }
                let theta = (a[q * w + q] - a[p * w + p]) / (2.0 * apq);
                let t = theta.signum() / (theta.abs() + (theta * theta + 1.0).sqrt());
                let t = if theta == 0.0 { 1.0 } else { t };
                let c = 1.0 / (t * t + 1.0).sqrt();
                let s = t * c;
                for r in 0..k {
                    let arp = a[r * w + p];
                    let arq = a[r * w + q];
                    a[r * w + p] = c * arp - s * arq;
                    a[r * w + q] = s * arp + c * arq;
                }
                for r in 0..k {
                    let apr = a[p * w + r];
                    let aqr = a[q * w + r];
                    a[p * w + r] = c * apr - s * aqr;
                    a[q * w + r] = s * apr + c * aqr;
                }
                for r in 0..k {
                    let vrp = v[r * w + p];
                    let vrq = v[r * w + q];
                    v[r * w + p] = c * vrp - s * vrq;
                    v[r * w + q] = s * vrp + c * vrq;
                }
            }
        }
    }
}

/// Centred sufficient statistics of a regression of a response on `[1 | x]`, `x` with `k`
/// columns, over `n` observations; `cxx` has the scratch's row stride.
pub(super) struct Centred<S: Scratch> {
    pub(super) scratch: S,
    pub(super) n: usize,
    pub(super) k: usize,
    pub(super) xbar: S::Vector,
    pub(super) ybar: f64,
    pub(super) cxx: S::Matrix,
    pub(super) cxy: S::Vector,
}

impl<S: Scratch> Centred<S> {
    pub(super) fn new(scratch: S, k: usize) -> Self {
        Self {
            scratch,
            n: 0,
            k,
            xbar: scratch.vector(0.0),
            ybar: 0.0,
            cxx: scratch.matrix(),
            cxy: scratch.vector(0.0),
        }
    }

    /// Slopes into `slopes[..k]`; returns the intercept. Fewer observations than coefficients
    /// take the minimum-norm solution by their count: with the pivots before it small, the last
    /// pivot of such a design can pass the Cholesky floor on rounding alone.
    pub(super) fn solve(&self, slopes: &mut [f64]) -> f64 {
        let (k, w) = (self.k, self.scratch.stride());
        if self.n <= k {
            return self.solve_min_norm(slopes);
        }
        let mut a = self.scratch.matrix();
        for i in 0..k {
            for j in 0..k {
                a[i * k + j] = self.cxx[i * w + j];
            }
        }
        let mut b = self.cxy.clone();
        if cholesky_solve(self.scratch, a.as_ref(), k, b.as_mut()) {
            slopes[..k].copy_from_slice(&b.as_ref()[..k]);
            let fitted: f64 = (0..k).map(|i| self.xbar[i] * b[i]).sum();
            return self.ybar - fitted;
        }
        self.solve_min_norm(slopes)
    }

    /// The minimum-norm solution over `[1 | x]` uncentred, as `lstsq` gives for a deficient design.
    fn solve_min_norm(&self, slopes: &mut [f64]) -> f64 {
        let (k, n, s) = (self.k, self.n as f64, self.scratch.stride());
        let w = k + 1;
        let mut g = self.scratch.matrix();
        let mut b = self.scratch.vector(0.0);
        g[0] = n;
        b[0] = n * self.ybar;
        for i in 0..k {
            g[i + 1] = n * self.xbar[i];
            g[(i + 1) * w] = n * self.xbar[i];
            b[i + 1] = self.cxy[i] + n * self.xbar[i] * self.ybar;
            for j in 0..k {
                g[(i + 1) * w + j + 1] = self.cxx[i * s + j] + n * self.xbar[i] * self.xbar[j];
            }
        }
        pinv_solve(self.scratch, g.as_ref(), w, self.n, b.as_mut());
        slopes[..k].copy_from_slice(&b.as_ref()[1..=k]);
        b[0]
    }
}

/// Uncentred normal equations `g·x = r` of a regression without intercept; `g` has the scratch's
/// row stride.
pub(super) struct Raw<S: Scratch> {
    pub(super) scratch: S,
    pub(super) n: usize,
    pub(super) k: usize,
    pub(super) g: S::Matrix,
    pub(super) r: S::Vector,
}

impl<S: Scratch> Raw<S> {
    pub(super) fn new(scratch: S, k: usize) -> Self {
        Self {
            scratch,
            n: 0,
            k,
            g: scratch.matrix(),
            r: scratch.vector(0.0),
        }
    }

    /// Coefficients into `out[..k]`; fewer observations than coefficients take the minimum-norm
    /// solution by their count, as [`Centred::solve`] does.
    pub(super) fn solve(&self, out: &mut [f64]) {
        let (k, w) = (self.k, self.scratch.stride());
        let mut a = self.scratch.matrix();
        for i in 0..k {
            for j in 0..k {
                a[i * k + j] = self.g[i * w + j];
            }
        }
        let mut b = self.r.clone();
        if self.n < k || !cholesky_solve(self.scratch, a.as_ref(), k, b.as_mut()) {
            b.clone_from(&self.r);
            pinv_solve(self.scratch, a.as_ref(), k, self.n, b.as_mut());
        }
        out[..k].copy_from_slice(&b.as_ref()[..k]);
    }
}
