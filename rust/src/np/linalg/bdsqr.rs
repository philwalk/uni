//! Implicit-shift QR on an upper bidiagonal (LAPACK's `dbdsqr`): its singular values to high
//! relative accuracy, the rotations optionally turning the rows of Vᵀ and of Uᵀc.

use super::LAPACK_EPS;
use crate::np::wide;

/// `dbdsqr`'s MAXITR: the QR gives up after `MAX_ITER · n²` inner steps.
const MAX_ITER: usize = 6;

/// The rows of a row-major matrix that the bidiagonal's QR turns, two adjacent rows at a time; of
/// width 0 when the QR turns nothing.
pub(super) struct Rows<'a> {
    data: &'a mut [f64],
    width: usize,
}

impl<'a> Rows<'a> {
    pub(super) fn new(data: &'a mut [f64], width: usize) -> Self {
        Self { data, width }
    }

    pub(super) fn none() -> Self {
        Self {
            data: &mut [],
            width: 0,
        }
    }

    /// Rows `j` and `j + 1` turned by `(cos, sin)`, as LAPACK's `drot` turns them.
    fn turn(&mut self, j: usize, cos: f64, sin: f64) {
        if self.width > 0 {
            wide(|| turn_pair(self.data, self.width, j, (cos, sin)));
        }
    }

    /// Rows `lo + t` and `lo + t + 1` turned by `rotations[t]`, for t ascending when `forward`, else
    /// descending (LAPACK's `dlasr` with pivot `V`).
    fn sweep(&mut self, lo: usize, rotations: &[(f64, f64)], forward: bool) {
        if self.width == 0 {
            return;
        }
        let (data, width) = (&mut *self.data, self.width);
        wide(|| {
            if forward {
                for (t, &r) in rotations.iter().enumerate() {
                    turn_pair(data, width, lo + t, r);
                }
            } else {
                for (t, &r) in rotations.iter().enumerate().rev() {
                    turn_pair(data, width, lo + t, r);
                }
            }
        });
    }

    /// Row `i` negated.
    fn negate(&mut self, i: usize) {
        self.data[i * self.width..(i + 1) * self.width]
            .iter_mut()
            .for_each(|v| *v = -*v);
    }
}

/// Rows `j` and `j + 1` of the row-major `data` of rows `width` long turned by `(cos, sin)`.
#[inline(always)]
fn turn_pair(data: &mut [f64], width: usize, j: usize, (cos, sin): (f64, f64)) {
    let (top, bottom) = data[j * width..(j + 2) * width].split_at_mut(width);
    for (x, y) in top.iter_mut().zip(bottom) {
        let (p, q) = (*x, *y);
        *x = cos * p + sin * q;
        *y = cos * q - sin * p;
    }
}

/// The singular values of the upper bidiagonal of diagonal `d` and superdiagonal `e` by
/// implicit-shift QR (LAPACK's `dbdsqr`, to high relative accuracy), in place: on return `d`
/// holds them, unsorted and non-negative, and `e` is scratch. Each right rotation turns two rows of
/// `right` (rows of Vᵀ) and each left rotation two rows of `left` (rows of Uᵀc), and a row of
/// `right` changes sign with its value. False when the QR does not converge.
pub(super) fn bdsqr(d: &mut [f64], e: &mut [f64], right: &mut Rows, left: &mut Rows) -> bool {
    let n = d.len();
    if n > 1 && !qr_sweeps(d, e, right, left) {
        return false;
    }
    for (i, v) in d.iter_mut().enumerate() {
        if *v < 0.0 {
            *v = -*v;
            right.negate(i);
        }
    }
    true
}

/// `dbdsqr`'s relative tolerance: `ε` times `ε^(-1/8)` within [10, 100].
fn tolerance() -> f64 {
    let tolmul = (1.0 / LAPACK_EPS.sqrt().sqrt().sqrt()).clamp(10.0, 100.0);
    tolmul * LAPACK_EPS
}

/// `dbdsqr`'s main loop on n ≥ 2: deflates the bottom block a value or a 2×2 block at a time.
fn qr_sweeps(d: &mut [f64], e: &mut [f64], right: &mut Rows, left: &mut Rows) -> bool {
    let n = d.len();
    let tol = tolerance();
    let thresh = (tol * smallest_estimate(d, e))
        .max(MAX_ITER as f64 * (n as f64 * (n as f64 * f64::MIN_POSITIVE)));
    let max_iter = MAX_ITER * n * n;
    let (mut iter, mut hi) = (0, n - 1);
    let (mut old_lo, mut old_hi): (Option<usize>, Option<usize>) = (None, None);
    let mut forward = true;
    let mut rot_r = vec![(0.0, 0.0); n];
    let mut rot_l = vec![(0.0, 0.0); n];
    'deflate: while hi > 0 {
        if iter > max_iter {
            return false;
        }
        let mut smax = d[hi].abs();
        let mut lo = 0;
        for ll in (0..hi).rev() {
            let abse = e[ll].abs();
            if abse <= thresh {
                e[ll] = 0.0;
                if ll == hi - 1 {
                    hi -= 1;
                    continue 'deflate;
                }
                lo = ll + 1;
                break;
            }
            smax = smax.max(d[ll].abs()).max(abse);
        }
        if lo == hi - 1 {
            let (small, big, sin_r, cos_r, sin_l, cos_l) = svd2(d[hi - 1], e[hi - 1], d[hi]);
            (d[hi - 1], e[hi - 1], d[hi]) = (big, 0.0, small);
            right.turn(hi - 1, cos_r, sin_r);
            left.turn(hi - 1, cos_l, sin_l);
            hi = hi.saturating_sub(2);
            continue;
        }
        if old_hi.is_none_or(|h| lo > h) || old_lo.is_none_or(|l| hi < l) {
            forward = d[lo].abs() >= d[hi].abs();
        }
        let Some(sminl) = converge(d, e, lo, hi, forward, tol) else {
            continue;
        };
        (old_lo, old_hi) = (Some(lo), Some(hi));
        let shift = shift(d, e, (lo, hi), forward, (tol, sminl, smax));
        let len = hi - lo;
        iter += len;
        let turns = (&mut rot_r[..len], &mut rot_l[..len]);
        let tail = match (shift == 0.0, forward) {
            (true, true) => zero_shift_down(d, e, lo, hi, turns),
            (true, false) => zero_shift_up(d, e, lo, hi, turns),
            (false, true) => shifted_down(d, e, (lo, hi), shift, turns),
            (false, false) => shifted_up(d, e, (lo, hi), shift, turns),
        };
        right.sweep(lo, &rot_r[..len], forward);
        left.sweep(lo, &rot_l[..len], forward);
        if e[tail].abs() <= thresh {
            e[tail] = 0.0;
        }
    }
    true
}

/// `dbdsqr`'s estimate of the smallest singular value, over `√n`.
fn smallest_estimate(d: &[f64], e: &[f64]) -> f64 {
    let mut smin = d[0].abs();
    if smin != 0.0 {
        let mut mu = smin;
        for (di, ei) in d[1..].iter().zip(e) {
            mu = di.abs() * (mu / (mu + ei.abs()));
            smin = smin.min(mu);
            if smin == 0.0 {
                break;
            }
        }
    }
    smin / (d.len() as f64).sqrt()
}

/// `dbdsqr`'s convergence tests on the block `lo..=hi` in the chasing direction: `None` when they
/// set a superdiagonal element to zero, else the estimate of the block's smallest singular value.
fn converge(
    d: &[f64],
    e: &mut [f64],
    lo: usize,
    hi: usize,
    forward: bool,
    tol: f64,
) -> Option<f64> {
    if forward {
        if e[hi - 1].abs() <= tol * d[hi].abs() {
            e[hi - 1] = 0.0;
            return None;
        }
        let mut mu = d[lo].abs();
        let mut sminl = mu;
        for l in lo..hi {
            if e[l].abs() <= tol * mu {
                e[l] = 0.0;
                return None;
            }
            mu = d[l + 1].abs() * (mu / (mu + e[l].abs()));
            sminl = sminl.min(mu);
        }
        Some(sminl)
    } else {
        if e[lo].abs() <= tol * d[lo].abs() {
            e[lo] = 0.0;
            return None;
        }
        let mut mu = d[hi].abs();
        let mut sminl = mu;
        for l in (lo..hi).rev() {
            if e[l].abs() <= tol * mu {
                e[l] = 0.0;
                return None;
            }
            mu = d[l].abs() * (mu / (mu + e[l].abs()));
            sminl = sminl.min(mu);
        }
        Some(sminl)
    }
}

/// `dbdsqr`'s shift for the block `lo..=hi`: zero where shifting would cost relative accuracy or
/// would be negligible, else the smaller singular value of the 2×2 at the far end.
fn shift(
    d: &[f64],
    e: &[f64],
    (lo, hi): (usize, usize),
    forward: bool,
    (tol, sminl, smax): (f64, f64, f64),
) -> f64 {
    if d.len() as f64 * tol * (sminl / smax) <= LAPACK_EPS.max(0.01 * tol) {
        return 0.0;
    }
    let (sll, (shift, _)) = if forward {
        (d[lo].abs(), singular_pair(d[hi - 1], e[hi - 1], d[hi]))
    } else {
        (d[hi].abs(), singular_pair(d[lo], e[lo], d[lo + 1]))
    };
    if sll > 0.0 && (shift / sll) * (shift / sll) < LAPACK_EPS {
        0.0
    } else {
        shift
    }
}

/// The right and left rotations of one sweep.
type Turns<'a> = (&'a mut [(f64, f64)], &'a mut [(f64, f64)]);

/// One zero-shift QR sweep down the block `lo..=hi` (Demmel and Kahan's); returns the index of
/// the superdiagonal element to test.
fn zero_shift_down(d: &mut [f64], e: &mut [f64], lo: usize, hi: usize, (rr, rl): Turns) -> usize {
    let (mut cs, mut old_cs, mut old_sn) = (1.0, 1.0, 0.0);
    for i in lo..hi {
        let (c, sn, r) = rotation(d[i] * cs, e[i]);
        cs = c;
        if i > lo {
            e[i - 1] = old_sn * r;
        }
        (old_cs, old_sn, d[i]) = rotation(old_cs * r, d[i + 1] * sn);
        rr[i - lo] = (cs, sn);
        rl[i - lo] = (old_cs, old_sn);
    }
    let h = d[hi] * cs;
    d[hi] = h * old_cs;
    e[hi - 1] = h * old_sn;
    hi - 1
}

/// One zero-shift QR sweep up the block `lo..=hi`; returns the index of the superdiagonal
/// element to test.
fn zero_shift_up(d: &mut [f64], e: &mut [f64], lo: usize, hi: usize, (rr, rl): Turns) -> usize {
    let (mut cs, mut old_cs, mut old_sn) = (1.0, 1.0, 0.0);
    for i in (lo + 1..=hi).rev() {
        let (c, sn, r) = rotation(d[i] * cs, e[i - 1]);
        cs = c;
        if i < hi {
            e[i] = old_sn * r;
        }
        (old_cs, old_sn, d[i]) = rotation(old_cs * r, d[i - 1] * sn);
        rl[i - lo - 1] = (cs, -sn);
        rr[i - lo - 1] = (old_cs, -old_sn);
    }
    let h = d[lo] * cs;
    d[lo] = h * old_cs;
    e[lo] = h * old_sn;
    lo
}

/// One shifted QR sweep down the block `lo..=hi`; returns the index of the superdiagonal element
/// to test.
fn shifted_down(
    d: &mut [f64],
    e: &mut [f64],
    (lo, hi): (usize, usize),
    shift: f64,
    (rr, rl): Turns,
) -> usize {
    let mut f = (d[lo].abs() - shift) * (1.0_f64.copysign(d[lo]) + shift / d[lo]);
    let mut g = e[lo];
    for i in lo..hi {
        let (cos_r, sin_r, r) = rotation(f, g);
        if i > lo {
            e[i - 1] = r;
        }
        f = cos_r * d[i] + sin_r * e[i];
        e[i] = cos_r * e[i] - sin_r * d[i];
        g = sin_r * d[i + 1];
        d[i + 1] *= cos_r;
        let (cos_l, sin_l, r) = rotation(f, g);
        d[i] = r;
        f = cos_l * e[i] + sin_l * d[i + 1];
        d[i + 1] = cos_l * d[i + 1] - sin_l * e[i];
        if i < hi - 1 {
            g = sin_l * e[i + 1];
            e[i + 1] *= cos_l;
        }
        rr[i - lo] = (cos_r, sin_r);
        rl[i - lo] = (cos_l, sin_l);
    }
    e[hi - 1] = f;
    hi - 1
}

/// One shifted QR sweep up the block `lo..=hi`; returns the index of the superdiagonal element
/// to test.
fn shifted_up(
    d: &mut [f64],
    e: &mut [f64],
    (lo, hi): (usize, usize),
    shift: f64,
    (rr, rl): Turns,
) -> usize {
    let mut f = (d[hi].abs() - shift) * (1.0_f64.copysign(d[hi]) + shift / d[hi]);
    let mut g = e[hi - 1];
    for i in (lo + 1..=hi).rev() {
        let (cos_r, sin_r, r) = rotation(f, g);
        if i < hi {
            e[i] = r;
        }
        f = cos_r * d[i] + sin_r * e[i - 1];
        e[i - 1] = cos_r * e[i - 1] - sin_r * d[i];
        g = sin_r * d[i - 1];
        d[i - 1] *= cos_r;
        let (cos_l, sin_l, r) = rotation(f, g);
        d[i] = r;
        f = cos_l * e[i - 1] + sin_l * d[i - 1];
        d[i - 1] = cos_l * d[i - 1] - sin_l * e[i - 1];
        if i > lo + 1 {
            g = sin_l * e[i - 2];
            e[i - 2] *= cos_l;
        }
        rl[i - lo - 1] = (cos_r, -sin_r);
        rr[i - lo - 1] = (cos_l, -sin_l);
    }
    e[lo] = f;
    lo
}

/// The plane rotation `(c, s, r)` with `c·f + s·g = r` and `c·g − s·f = 0`, `c ≥ 0` and `r` of
/// `f`'s sign (LAPACK's `dlartg`).
fn rotation(f: f64, g: f64) -> (f64, f64, f64) {
    const SAFE_MIN: f64 = f64::MIN_POSITIVE;
    const SAFE_MAX: f64 = 1.0 / f64::MIN_POSITIVE;
    if g == 0.0 {
        return (1.0, 0.0, f);
    }
    if f == 0.0 {
        return (0.0, 1.0_f64.copysign(g), g.abs());
    }
    let (f1, g1) = (f.abs(), g.abs());
    let (rt_min, rt_max) = (SAFE_MIN.sqrt(), (SAFE_MAX / 2.0).sqrt());
    if f1 > rt_min && f1 < rt_max && g1 > rt_min && g1 < rt_max {
        let d = (f * f + g * g).sqrt();
        let r = d.copysign(f);
        (f1 / d, g / r, r)
    } else {
        let u = SAFE_MIN.max(f1).max(g1).min(SAFE_MAX);
        let (fs, gs) = (f / u, g / u);
        let d = (fs * fs + gs * gs).sqrt();
        let r = d.copysign(f);
        (fs.abs() / d, gs / r, r * u)
    }
}

/// The singular values `(smaller, larger)` of the upper triangular `[[f, g], [0, h]]` (LAPACK's
/// `dlas2`).
fn singular_pair(f: f64, g: f64, h: f64) -> (f64, f64) {
    let (fa, ga, ha) = (f.abs(), g.abs(), h.abs());
    let (fhmn, fhmx) = (fa.min(ha), fa.max(ha));
    if fhmn == 0.0 {
        if fhmx == 0.0 {
            return (0.0, ga);
        }
        let (big, small) = (fhmx.max(ga), fhmx.min(ga));
        return (0.0, big * (1.0 + (small / big) * (small / big)).sqrt());
    }
    let sum = 1.0 + fhmn / fhmx;
    let difference = (fhmx - fhmn) / fhmx;
    if ga < fhmx {
        let au = (ga / fhmx) * (ga / fhmx);
        let c = 2.0 / ((sum * sum + au).sqrt() + (difference * difference + au).sqrt());
        return (fhmn * c, fhmx / c);
    }
    let au = fhmx / ga;
    if au == 0.0 {
        return ((fhmn * fhmx) / ga, ga);
    }
    let c = 1.0
        / ((1.0 + (sum * au) * (sum * au)).sqrt()
            + (1.0 + (difference * au) * (difference * au)).sqrt());
    let small = (fhmn * c) * au;
    (small + small, ga / (c + c))
}

/// The SVD of the upper triangular `[[f, g], [0, h]]` (LAPACK's `dlasv2`): `(ssmin, ssmax, snr,
/// csr, snl, csl)` with `[[csl, snl], [−snl, csl]]·[[f, g], [0, h]]·[[csr, −snr], [snr, csr]] =
/// diag(ssmax, ssmin)`, `|ssmax| ≥ |ssmin|`.
fn svd2(f: f64, g: f64, h: f64) -> (f64, f64, f64, f64, f64, f64) {
    let swap = h.abs() > f.abs();
    let (ft, ht) = if swap { (h, f) } else { (f, h) };
    let (fa, ha, ga) = (ft.abs(), ht.abs(), g.abs());
    let mut largest = if swap { Largest::H } else { Largest::F };
    let (ssmin, ssmax, clt, slt, crt, srt) = if ga == 0.0 {
        (ha, fa, 1.0, 0.0, 1.0, 0.0)
    } else if ga > fa && fa / ga < LAPACK_EPS {
        largest = Largest::G;
        let ssmin = if ha > 1.0 {
            fa / (ga / ha)
        } else {
            (fa / ga) * ha
        };
        (ssmin, ga, 1.0, ht / g, ft / g, 1.0)
    } else {
        if ga > fa {
            largest = Largest::G;
        }
        svd2_general(ft, g, ht)
    };
    let (csl, snl, csr, snr) = if swap {
        (srt, crt, slt, clt)
    } else {
        (clt, slt, crt, srt)
    };
    let sign = |v: f64| 1.0_f64.copysign(v);
    let tsign = match largest {
        Largest::F => sign(csr) * sign(csl) * sign(f),
        Largest::G => sign(snr) * sign(csl) * sign(g),
        Largest::H => sign(snr) * sign(snl) * sign(h),
    };
    (
        ssmin.copysign(tsign * sign(f) * sign(h)),
        ssmax.copysign(tsign),
        snr,
        csr,
        snl,
        csl,
    )
}

/// Which element of `[[f, g], [0, h]]` is largest in magnitude.
enum Largest {
    F,
    G,
    H,
}

/// `dlasv2`'s normal case, `|ft| ≥ |ht|` and `g` not overwhelming: `(ssmin, ssmax, clt, slt, crt,
/// srt)` unsigned and unswapped.
fn svd2_general(ft: f64, gt: f64, ht: f64) -> (f64, f64, f64, f64, f64, f64) {
    let (fa, ha) = (ft.abs(), ht.abs());
    let d = fa - ha;
    let l = if d == fa { 1.0 } else { d / fa };
    let m = gt / ft;
    let t = 2.0 - l;
    let mm = m * m;
    let s = (t * t + mm).sqrt();
    let r = if l == 0.0 {
        m.abs()
    } else {
        (l * l + mm).sqrt()
    };
    let a = 0.5 * (s + r);
    let t = if mm == 0.0 {
        if l == 0.0 {
            2.0_f64.copysign(ft) * 1.0_f64.copysign(gt)
        } else {
            gt / d.copysign(ft) + m / t
        }
    } else {
        (m / (s + t) + m / (r + l)) * (1.0 + a)
    };
    let l = (t * t + 4.0).sqrt();
    let (crt, srt) = (2.0 / l, t / l);
    let clt = (crt + srt * m) / a;
    let slt = (ht / ft) * srt / a;
    (ha / a, fa * a, clt, slt, crt, srt)
}

#[cfg(test)]
mod tests {
    use super::Rows;
    use super::bdsqr;
    use super::singular_pair;
    use super::svd2;
    use crate::np::linalg::jacobi;

    /// `[[csl, snl], [−snl, csl]]·[[f, g], [0, h]]·[[csr, −snr], [snr, csr]]` is
    /// `diag(ssmax, ssmin)` to rounding, `|ssmax| ≥ |ssmin|`, and `dlas2` gives the same pair.
    #[test]
    fn the_two_by_two_svd_meets_its_contract() {
        let mut rng = crate::NumPyRng::new(20_261_213);
        let mut cases: Vec<(f64, f64, f64)> = vec![
            (1.0, 0.0, 2.0),
            (0.0, 1.0, 0.0),
            (3.0, 1e-30, -2.0),
            (1e-20, 1.0, 1e-20),
            (-2.0, 5.0, 0.0),
            (0.0, -5.0, 3.0),
            (1.0, 1e18, 1.0),
            (4.0, 4.0, 4.0),
        ];
        cases.extend((0..500).map(|_| {
            let mut draw = || rng.randn() * 10f64.powi(rng.integers(0, 9) as i32 - 4);
            (draw(), draw(), draw())
        }));
        for (f, g, h) in cases {
            let (ssmin, ssmax, snr, csr, snl, csl) = svd2(f, g, h);
            let left = [[csl, snl], [-snl, csl]];
            let right = [[csr, -snr], [snr, csr]];
            let a = [[f, g], [0.0, h]];
            let top = f.abs().max(g.abs()).max(h.abs());
            for (i, want) in [[ssmax, 0.0], [0.0, ssmin]].iter().enumerate() {
                for (j, &w) in want.iter().enumerate() {
                    let got: f64 = (0..2)
                        .map(|p| {
                            (0..2)
                                .map(|q| left[i][p] * a[p][q] * right[q][j])
                                .sum::<f64>()
                        })
                        .sum();
                    assert!(
                        (got - w).abs() <= 2e-15 * top,
                        "{f} {g} {h}: ({i}, {j}) {got} for {w}"
                    );
                }
            }
            assert!(ssmax.abs() >= ssmin.abs());
            let (small, big) = singular_pair(f, g, h);
            assert!(
                (small - ssmin.abs()).abs() <= 2e-15 * top
                    && (big - ssmax.abs()).abs() <= 2e-15 * top
            );
        }
    }

    /// Bidiagonals plain, graded, with zeros on either diagonal, and of one or two values.
    fn bidiagonals() -> Vec<(Vec<f64>, Vec<f64>)> {
        let mut rng = crate::NumPyRng::new(7);
        let mut out = Vec::new();
        for n in [1, 2, 3, 5, 17, 60] {
            let d: Vec<f64> = (0..n).map(|_| rng.randn()).collect();
            let e: Vec<f64> = (1..n).map(|_| rng.randn()).collect();
            out.push((d.clone(), e.clone()));
            let graded = |v: &[f64]| {
                v.iter()
                    .enumerate()
                    .map(|(i, x)| x * 0.3f64.powi(i as i32))
                    .collect()
            };
            out.push((graded(&d), graded(&e)));
            if n > 2 {
                let (mut dz, mut ez) = (d.clone(), e.clone());
                dz[n / 2] = 0.0;
                ez[n / 3] = 0.0;
                out.push((dz, e.clone()));
                out.push((d.clone(), ez));
                let mut low = d.clone();
                low[n - 1] = 1e-14;
                out.push((low, e));
            }
        }
        out
    }

    /// The bidiagonal's QR turning Vᵀ and Uᵀ diagonalises it: `Uᵀ·B·V` is the diagonal of its
    /// values to rounding, the values non-negative.
    #[test]
    fn the_qr_with_vectors_diagonalises_the_bidiagonal() {
        for (d, e) in bidiagonals() {
            let n = d.len();
            let eye = || {
                let mut m = vec![0.0; n * n];
                m.iter_mut().step_by(n + 1).for_each(|v| *v = 1.0);
                m
            };
            let (mut vt, mut ut) = (eye(), eye());
            let (mut s, mut scratch) = (d.clone(), e.clone());
            assert!(bdsqr(
                &mut s,
                &mut scratch,
                &mut Rows::new(&mut vt, n),
                &mut Rows::new(&mut ut, n)
            ));
            let top = d.iter().chain(&e).fold(0.0_f64, |t, v| t.max(v.abs()));
            let b = |p: usize, q: usize| {
                if q == p {
                    d[p]
                } else if q == p + 1 {
                    e[p]
                } else {
                    0.0
                }
            };
            for i in 0..n {
                assert!(s[i] >= 0.0);
                for j in 0..n {
                    let got: f64 = (0..n)
                        .map(|p| {
                            ut[i * n + p] * (0..n).map(|q| b(p, q) * vt[j * n + q]).sum::<f64>()
                        })
                        .sum();
                    let want = if i == j { s[i] } else { 0.0 };
                    assert!(
                        (got - want).abs() <= 1e-14 * top * n as f64,
                        "n {n}: ({i}, {j}) {got} for {want}"
                    );
                }
            }
        }
    }

    /// Without vectors the QR gives the values it gives with them, and the values of the dense
    /// bidiagonal by the one-sided Jacobi SVD.
    #[test]
    fn the_values_match_the_jacobi_svd() {
        for (d, e) in bidiagonals() {
            let n = d.len();
            let (mut s, mut scratch) = (d.clone(), e.clone());
            assert!(bdsqr(
                &mut s,
                &mut scratch,
                &mut Rows::none(),
                &mut Rows::none()
            ));
            let (mut sv, mut scratch) = (d.clone(), e.clone());
            let mut vt = vec![0.0; n * n];
            assert!(bdsqr(
                &mut sv,
                &mut scratch,
                &mut Rows::new(&mut vt, n),
                &mut Rows::none()
            ));
            assert_eq!(
                s.iter().map(|v| v.to_bits()).collect::<Vec<_>>(),
                sv.iter().map(|v| v.to_bits()).collect::<Vec<_>>()
            );
            let mut dense = vec![0.0; n * n];
            for i in 0..n {
                dense[i * n + i] = d[i];
                if i + 1 < n {
                    dense[(i + 1) * n + i] = e[i];
                }
            }
            let _rotation = jacobi(&mut dense, n, n);
            let mut want: Vec<f64> = dense
                .chunks_exact(n)
                .map(|c| c.iter().map(|v| v * v).sum::<f64>().sqrt())
                .collect();
            want.sort_by(|p, q| q.total_cmp(p));
            s.sort_by(|p, q| q.total_cmp(p));
            for (got, want) in s.iter().zip(&want) {
                assert!(
                    (got - want).abs() <= 1e-13 * want + 1e-15 * s[0],
                    "{got} for {want}"
                );
            }
        }
    }
}
