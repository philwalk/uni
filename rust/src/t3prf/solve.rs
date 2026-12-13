//! Small dense least squares for the per-regression passes: at most [`MAX_K`] coefficients.
//!
//! A well-posed fit is solved by Cholesky on its (centred) normal equations. A design that is
//! rank deficient to working precision takes the minimum-norm solution, as `np.linalg.lstsq`
//! does, through a Jacobi eigendecomposition of the uncentred Gram matrix.

/// Most proxies (factors) a per-regression fit may carry.
pub(super) const MAX_FACTORS: usize = 4;

/// Most coefficients one regression solves for: the factors and an intercept.
pub(super) const MAX_K: usize = MAX_FACTORS + 1;

/// A pivot below this fraction of its diagonal marks the design as rank deficient.
const PIVOT_FLOOR: f64 = 64.0 * f64::EPSILON;

/// Solves `a·x = b` in place for symmetric positive-definite `a` (`k`×`k`, row-major).
/// Returns false, leaving `b` unspecified, when a pivot is not clearly positive.
pub(super) fn cholesky_solve(a: &[f64], k: usize, b: &mut [f64]) -> bool {
    let mut l = [0.0_f64; MAX_K * MAX_K];
    for i in 0..k {
        for j in 0..=i {
            let mut s = a[i * k + j];
            for p in 0..j {
                s -= l[i * MAX_K + p] * l[j * MAX_K + p];
            }
            if i == j {
                if s.is_nan() || s <= a[i * k + i] * PIVOT_FLOOR {
                    return false;
                }
                l[i * MAX_K + i] = s.sqrt();
            } else {
                l[i * MAX_K + j] = s / l[j * MAX_K + j];
            }
        }
    }
    for i in 0..k {
        let mut v = b[i];
        for p in 0..i {
            v -= l[i * MAX_K + p] * b[p];
        }
        b[i] = v / l[i * MAX_K + i];
    }
    for i in (0..k).rev() {
        let mut v = b[i];
        for p in (i + 1)..k {
            v -= l[p * MAX_K + i] * b[p];
        }
        b[i] = v / l[i * MAX_K + i];
    }
    true
}

/// Minimum-norm solution of the normal equations `g·x = b` (`g` = `AᵀA` of a design with
/// `rows` rows), eigenvalues below the Gram matrix's rounding level taken as zero.
fn pinv_solve(g: &[f64], k: usize, rows: usize, b: &mut [f64]) {
    let mut a = [0.0_f64; MAX_K * MAX_K];
    let mut v = [0.0_f64; MAX_K * MAX_K];
    for i in 0..k {
        for j in 0..k {
            a[i * MAX_K + j] = g[i * k + j];
        }
        v[i * MAX_K + i] = 1.0;
    }
    jacobi(&mut a, &mut v, k);
    let lmax = (0..k).map(|i| a[i * MAX_K + i]).fold(0.0_f64, f64::max);
    let cutoff = lmax * f64::EPSILON * rows.max(k) as f64;
    let mut x = [0.0_f64; MAX_K];
    for e in 0..k {
        let lambda = a[e * MAX_K + e];
        if lambda > cutoff {
            let proj = (0..k).map(|i| v[i * MAX_K + e] * b[i]).sum::<f64>() / lambda;
            for i in 0..k {
                x[i] += v[i * MAX_K + e] * proj;
            }
        }
    }
    b[..k].copy_from_slice(&x[..k]);
}

/// Cyclic Jacobi: diagonalises symmetric `a` in place, accumulating eigenvectors in `v`'s columns.
fn jacobi(a: &mut [f64; MAX_K * MAX_K], v: &mut [f64; MAX_K * MAX_K], k: usize) {
    for _ in 0..64 {
        let off: f64 = (0..k)
            .flat_map(|i| ((i + 1)..k).map(move |j| (i, j)))
            .map(|(i, j)| a[i * MAX_K + j] * a[i * MAX_K + j])
            .sum();
        if off == 0.0 {
            return;
        }
        for p in 0..k {
            for q in (p + 1)..k {
                let apq = a[p * MAX_K + q];
                if apq == 0.0 {
                    continue;
                }
                let theta = (a[q * MAX_K + q] - a[p * MAX_K + p]) / (2.0 * apq);
                let t = theta.signum() / (theta.abs() + (theta * theta + 1.0).sqrt());
                let t = if theta == 0.0 { 1.0 } else { t };
                let c = 1.0 / (t * t + 1.0).sqrt();
                let s = t * c;
                for r in 0..k {
                    let arp = a[r * MAX_K + p];
                    let arq = a[r * MAX_K + q];
                    a[r * MAX_K + p] = c * arp - s * arq;
                    a[r * MAX_K + q] = s * arp + c * arq;
                }
                for r in 0..k {
                    let apr = a[p * MAX_K + r];
                    let aqr = a[q * MAX_K + r];
                    a[p * MAX_K + r] = c * apr - s * aqr;
                    a[q * MAX_K + r] = s * apr + c * aqr;
                }
                for r in 0..k {
                    let vrp = v[r * MAX_K + p];
                    let vrq = v[r * MAX_K + q];
                    v[r * MAX_K + p] = c * vrp - s * vrq;
                    v[r * MAX_K + q] = s * vrp + c * vrq;
                }
            }
        }
    }
}

/// Centred sufficient statistics of a regression of a response on `[1 | x]`, `x` with
/// `k ≤ MAX_FACTORS` columns, over `n` observations.
pub(super) struct Centred {
    pub(super) n: usize,
    pub(super) k: usize,
    pub(super) xbar: [f64; MAX_K],
    pub(super) ybar: f64,
    pub(super) cxx: [f64; MAX_K * MAX_K],
    pub(super) cxy: [f64; MAX_K],
}

impl Centred {
    pub(super) fn new(k: usize) -> Self {
        Self {
            n: 0,
            k,
            xbar: [0.0; MAX_K],
            ybar: 0.0,
            cxx: [0.0; MAX_K * MAX_K],
            cxy: [0.0; MAX_K],
        }
    }

    /// Slopes into `slopes[..k]`; returns the intercept.
    pub(super) fn solve(&self, slopes: &mut [f64]) -> f64 {
        let k = self.k;
        let mut a = [0.0_f64; MAX_K * MAX_K];
        for i in 0..k {
            for j in 0..k {
                a[i * k + j] = self.cxx[i * MAX_K + j];
            }
        }
        let mut b = self.cxy;
        if cholesky_solve(&a, k, &mut b) {
            slopes[..k].copy_from_slice(&b[..k]);
            let fitted: f64 = (0..k).map(|i| self.xbar[i] * b[i]).sum();
            return self.ybar - fitted;
        }
        self.solve_min_norm(slopes)
    }

    /// The minimum-norm solution over `[1 | x]` uncentred, as `lstsq` gives for a deficient design.
    fn solve_min_norm(&self, slopes: &mut [f64]) -> f64 {
        let (k, n) = (self.k, self.n as f64);
        let w = k + 1;
        let mut g = [0.0_f64; MAX_K * MAX_K];
        let mut b = [0.0_f64; MAX_K];
        g[0] = n;
        b[0] = n * self.ybar;
        for i in 0..k {
            g[i + 1] = n * self.xbar[i];
            g[(i + 1) * w] = n * self.xbar[i];
            b[i + 1] = self.cxy[i] + n * self.xbar[i] * self.ybar;
            for j in 0..k {
                g[(i + 1) * w + j + 1] = self.cxx[i * MAX_K + j] + n * self.xbar[i] * self.xbar[j];
            }
        }
        pinv_solve(&g, w, self.n, &mut b);
        slopes[..k].copy_from_slice(&b[1..=k]);
        b[0]
    }
}

/// Uncentred normal equations `g·x = r` of a regression without intercept.
pub(super) struct Raw {
    pub(super) n: usize,
    pub(super) k: usize,
    pub(super) g: [f64; MAX_K * MAX_K],
    pub(super) r: [f64; MAX_K],
}

impl Raw {
    pub(super) fn new(k: usize) -> Self {
        Self {
            n: 0,
            k,
            g: [0.0; MAX_K * MAX_K],
            r: [0.0; MAX_K],
        }
    }

    /// Coefficients into `out[..k]`.
    pub(super) fn solve(&self, out: &mut [f64]) {
        let k = self.k;
        let mut a = [0.0_f64; MAX_K * MAX_K];
        for i in 0..k {
            for j in 0..k {
                a[i * k + j] = self.g[i * MAX_K + j];
            }
        }
        let mut b = self.r;
        if !cholesky_solve(&a, k, &mut b) {
            b = self.r;
            pinv_solve(&a, k, self.n, &mut b);
        }
        out[..k].copy_from_slice(&b[..k]);
    }
}
