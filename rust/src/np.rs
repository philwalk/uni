//! NumPy's functions under NumPy's names, on slices: `np::where_(&cond, &a, 0.0)`,
//! `np::searchsorted(&a, v, "right")`, `np::cumsum(&x)`.
//!
//! Each result is NumPy's own to the bit, pinned by `test-data/numpy-array-parity`, except the
//! few that NumPy takes from the platform's libm or BLAS: `log` `log1p` `exp` `expm1` are
//! fdlibm's ([`crate::fdlibm`], within an ulp of NumPy's and the same on every platform), and
//! `corrcoef` `spearmanr` are [`MatD::corrcoef`]'s. Sums follow NumPy's pairwise order, so `sum`
//! `mean` `var` `std` `nansum` `nanmean` are NumPy's bits and need not be [`MatD::sum`]'s.
//!
//! Order is NumPy's: NaN sorts last, `-0.0` equals `0.0`, and every sort is stable (`np.sort`'s
//! values, `np.argsort(kind="stable")`'s positions).
//!
//! Python's optional arguments become a second function (`std_ddof`, `nan_to_num_with`,
//! `rankdata_by`, `bisect_with`); `where` is a Rust keyword, hence `where_`. A function that
//! takes a scalar or an array in Python takes either here.

#![allow(
    clippy::cast_precision_loss,
    clippy::cast_possible_truncation,
    clippy::cast_possible_wrap,
    clippy::cast_sign_loss,
    reason = "lengths and positions as f64, as NumPy computes them"
)]
#![allow(
    clippy::float_cmp,
    reason = "NumPy's own exact comparisons, reproduced"
)]

use std::cmp::Ordering;

use crate::fdlibm;
use crate::udata::MatD;

/// A float, or a slice of them: what a NumPy function that takes "a scalar or an array" takes.
pub trait Elements {
    /// `U` for a scalar, `Vec<U>` for a slice.
    type Mapped<U>;
    /// `f` of the scalar, or of each element.
    fn map_each<U>(self, f: impl FnMut(f64) -> U) -> Self::Mapped<U>;
}

impl Elements for f64 {
    type Mapped<U> = U;
    fn map_each<U>(self, mut f: impl FnMut(f64) -> U) -> U {
        f(self)
    }
}

impl Elements for &[f64] {
    type Mapped<U> = Vec<U>;
    fn map_each<U>(self, f: impl FnMut(f64) -> U) -> Vec<U> {
        self.iter().copied().map(f).collect()
    }
}

impl Elements for &Vec<f64> {
    type Mapped<U> = Vec<U>;
    fn map_each<U>(self, f: impl FnMut(f64) -> U) -> Vec<U> {
        self.as_slice().map_each(f)
    }
}

impl<const N: usize> Elements for &[f64; N] {
    type Mapped<U> = Vec<U>;
    fn map_each<U>(self, f: impl FnMut(f64) -> U) -> Vec<U> {
        self.as_slice().map_each(f)
    }
}

/// A value for every position, or one value for all of them: an argument NumPy broadcasts.
pub trait Operand<T>: Copy {
    /// The value at position `i`.
    fn value(self, i: usize) -> T;
    /// The length, when this is a slice.
    fn extent(self) -> Option<usize>;
}

impl<T: Copy> Operand<T> for &[T] {
    fn value(self, i: usize) -> T {
        self[i]
    }
    fn extent(self) -> Option<usize> {
        Some(self.len())
    }
}

impl<T: Copy> Operand<T> for &Vec<T> {
    fn value(self, i: usize) -> T {
        self[i]
    }
    fn extent(self) -> Option<usize> {
        Some(self.len())
    }
}

impl<T: Copy, const N: usize> Operand<T> for &[T; N] {
    fn value(self, i: usize) -> T {
        self[i]
    }
    fn extent(self) -> Option<usize> {
        Some(N)
    }
}

macro_rules! scalar_operand {
    ($($t:ty),*) => {$(
        impl Operand<$t> for $t {
            fn value(self, _: usize) -> $t {
                self
            }
            fn extent(self) -> Option<usize> {
                None
            }
        }
    )*};
}
scalar_operand!(f64, f32, i64, i32, u64, u32, u8, usize, isize, bool);

/// Which end of a run of equal values [`searchsorted`] returns: NumPy's `side`. `"left"` and
/// `"right"` convert.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Side {
    /// The first position that keeps the order.
    Left,
    /// The last.
    Right,
}

impl From<&str> for Side {
    /// # Panics
    /// On any text but `left` or `right`.
    fn from(side: &str) -> Self {
        assert!(
            side == "left" || side == "right",
            "side must be \"left\" or \"right\", got {side:?}"
        );
        if side == "left" {
            Self::Left
        } else {
            Self::Right
        }
    }
}

/// How [`rankdata_by`] ranks equal values: SciPy's `method`. The lower-case names convert.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum RankMethod {
    /// The mean of the places the tied values share.
    Average,
    /// The first of those places.
    Min,
    /// The last.
    Max,
    /// As `Min`, with no gaps between groups.
    Dense,
    /// Each value its own place, in order of appearance.
    Ordinal,
}

impl From<&str> for RankMethod {
    /// # Panics
    /// On any text but SciPy's five method names.
    fn from(method: &str) -> Self {
        assert!(
            ["average", "min", "max", "dense", "ordinal"].contains(&method),
            "unknown ranking method {method:?}"
        );
        match method {
            "average" => Self::Average,
            "min" => Self::Min,
            "max" => Self::Max,
            "dense" => Self::Dense,
            _ => Self::Ordinal,
        }
    }
}

/// NumPy's sort order: ascending, NaN last, `-0.0` equal to `0.0`.
fn order(a: f64, b: f64) -> Ordering {
    a.partial_cmp(&b)
        .unwrap_or_else(|| a.is_nan().cmp(&b.is_nan()))
}

/// `np.where(cond, a, b)`: `a` where `cond` holds, `b` elsewhere. `a` and `b` are slices of
/// `cond`'s length or single values.
///
/// # Panics
/// If a slice's length is not `cond`'s.
pub fn where_<T: Copy>(cond: &[bool], a: impl Operand<T>, b: impl Operand<T>) -> Vec<T> {
    for extent in [a.extent(), b.extent()].into_iter().flatten() {
        assert_eq!(extent, cond.len(), "where_ needs operands of cond's length");
    }
    cond.iter()
        .enumerate()
        .map(|(i, &c)| if c { a.value(i) } else { b.value(i) })
        .collect()
}

/// `np.nonzero(x)[0]`: the positions of the elements that are not zero (not `false`). NaN counts.
pub fn nonzero<T: PartialEq + Default>(x: &[T]) -> Vec<usize> {
    let zero = T::default();
    (0..x.len()).filter(|&i| x[i] != zero).collect()
}

/// Alias for [`nonzero`]: `np.flatnonzero(x)`.
pub fn flatnonzero<T: PartialEq + Default>(x: &[T]) -> Vec<usize> {
    nonzero(x)
}

/// `np.concatenate([a, b, ...])`.
pub fn concatenate<T: Copy>(parts: &[&[T]]) -> Vec<T> {
    parts.concat()
}

/// `np.roll(x, shift)`: the elements moved `shift` places toward the end, those pushed off one
/// end returning at the other.
pub fn roll<T: Copy>(x: &[T], shift: isize) -> Vec<T> {
    let n = x.len();
    if n == 0 {
        return Vec::new();
    }
    let split = n - shift.rem_euclid(n as isize) as usize;
    [&x[split % n..], &x[..split % n]].concat()
}

/// `np.take(x, indices)`, and `np.take_along_axis` of one dimension.
///
/// # Panics
/// On an index past the end.
pub fn take<T: Copy>(x: &[T], indices: &[usize]) -> Vec<T> {
    indices.iter().map(|&i| x[i]).collect()
}

/// `np.delete(x, indices)`: `x` without the elements at `indices`.
///
/// # Panics
/// On an index past the end.
pub fn delete<T: Copy>(x: &[T], indices: &[usize]) -> Vec<T> {
    let mut gone = vec![false; x.len()];
    for &i in indices {
        gone[i] = true;
    }
    (0..x.len()).filter(|&i| !gone[i]).map(|i| x[i]).collect()
}

/// `np.diff(x)`: each element less the one before it.
pub fn diff(x: &[f64]) -> Vec<f64> {
    x.windows(2).map(|w| w[1] - w[0]).collect()
}

/// `np.clip(x, lo, hi)`. NaN stays NaN.
pub fn clip(x: &[f64], lo: f64, hi: f64) -> Vec<f64> {
    x.iter().map(|&v| minimum(maximum(v, lo), hi)).collect()
}

/// `np.sort(x)`.
pub fn sort(x: &[f64]) -> Vec<f64> {
    let mut sorted = x.to_vec();
    sorted.sort_by(|&a, &b| order(a, b));
    sorted
}

/// `np.argsort(x, kind="stable")`: the positions that sort `x`, equal values in order of
/// appearance.
pub fn argsort(x: &[f64]) -> Vec<usize> {
    let mut at: Vec<usize> = (0..x.len()).collect();
    at.sort_by(|&i, &j| order(x[i], x[j]));
    at
}

/// `np.argsort(-x, kind="stable")`: the positions from the largest value down, equal values in
/// order of appearance, NaN last.
pub fn argsort_desc(x: &[f64]) -> Vec<usize> {
    let mut at: Vec<usize> = (0..x.len()).collect();
    at.sort_by(|&i, &j| order(-x[i], -x[j]));
    at
}

/// `np.unique(x)`: the distinct values, ascending; every NaN is one value.
pub fn unique(x: &[f64]) -> Vec<f64> {
    let mut distinct = sort(x);
    distinct.dedup_by(|a, b| order(*a, *b) == Ordering::Equal);
    distinct
}

/// `np.lexsort(keys)`: the positions that sort by the LAST key, ties by the one before it, and
/// so on; stable.
///
/// # Panics
/// If the keys differ in length.
pub fn lexsort(keys: &[&[f64]]) -> Vec<usize> {
    let n = keys.first().map_or(0, |k| k.len());
    assert!(
        keys.iter().all(|k| k.len() == n),
        "lexsort needs keys of one length"
    );
    let mut at: Vec<usize> = (0..n).collect();
    at.sort_by(|&i, &j| {
        keys.iter()
            .rev()
            .map(|k| order(k[i], k[j]))
            .find(|o| o.is_ne())
            .unwrap_or(Ordering::Equal)
    });
    at
}

/// `np.searchsorted(a, v, side)`: where `v` would go in the ascending `a`; before equal values
/// for `"left"`, after them for `"right"`. `v` is one value or a slice of them.
pub fn searchsorted<V: Elements>(a: &[f64], v: V, side: impl Into<Side>) -> V::Mapped<usize> {
    let side = side.into();
    v.map_each(|v| match side {
        Side::Left => a.partition_point(|&e| order(e, v).is_lt()),
        Side::Right => a.partition_point(|&e| order(e, v).is_le()),
    })
}

/// NumPy's pairwise sum of a block.
fn pairwise(a: &[f64]) -> f64 {
    let n = a.len();
    if n < 8 {
        return a.iter().fold(0.0, |s, &v| s + v);
    }
    if n <= 128 {
        let mut r = [a[0], a[1], a[2], a[3], a[4], a[5], a[6], a[7]];
        let whole = n - n % 8;
        for block in a[8..whole].chunks_exact(8) {
            for (acc, &v) in r.iter_mut().zip(block) {
                *acc += v;
            }
        }
        let head = ((r[0] + r[1]) + (r[2] + r[3])) + ((r[4] + r[5]) + (r[6] + r[7]));
        return a[whole..].iter().fold(head, |s, &v| s + v);
    }
    let half = n / 2;
    let half = half - half % 8;
    pairwise(&a[..half]) + pairwise(&a[half..])
}

/// `np.sum(x)`, in NumPy's pairwise order.
pub fn sum(x: &[f64]) -> f64 {
    0.0 + pairwise(x)
}

/// `np.mean(x)`. NaN for an empty slice.
pub fn mean(x: &[f64]) -> f64 {
    sum(x) / x.len() as f64
}

/// `np.var(x)`: the population variance.
pub fn var(x: &[f64]) -> f64 {
    var_ddof(x, 0)
}

/// `np.var(x, ddof=ddof)`: the squared deviations summed over `len - ddof`.
pub fn var_ddof(x: &[f64], ddof: usize) -> f64 {
    let centre = mean(x);
    let squares: Vec<f64> = x
        .iter()
        .map(|&v| {
            let d = v - centre;
            d * d
        })
        .collect();
    sum(&squares) / x.len().saturating_sub(ddof) as f64
}

/// `np.std(x)`: the population standard deviation.
pub fn std(x: &[f64]) -> f64 {
    var(x).sqrt()
}

/// `np.std(x, ddof=ddof)`.
pub fn std_ddof(x: &[f64], ddof: usize) -> f64 {
    var_ddof(x, ddof).sqrt()
}

/// `np.nansum(x)`: the sum with every NaN taken as 0.
pub fn nansum(x: &[f64]) -> f64 {
    let kept: Vec<f64> = x
        .iter()
        .map(|&v| if v.is_nan() { 0.0 } else { v })
        .collect();
    sum(&kept)
}

/// `np.nanmean(x)`: the mean of the elements that are not NaN. NaN when there are none.
pub fn nanmean(x: &[f64]) -> f64 {
    let count = x.iter().filter(|v| !v.is_nan()).count();
    nansum(x) / count as f64
}

/// `np.maximum(a, b)`: the larger, NaN if either is.
fn maximum(a: f64, b: f64) -> f64 {
    if a.is_nan() || a >= b { a } else { b }
}

/// `np.minimum(a, b)`: the smaller, NaN if either is.
fn minimum(a: f64, b: f64) -> f64 {
    if a.is_nan() || a <= b { a } else { b }
}

/// `np.max(x)`. NaN if any element is.
///
/// # Panics
/// On an empty slice.
pub fn max(x: &[f64]) -> f64 {
    x[1..].iter().fold(x[0], |m, &v| maximum(m, v))
}

/// `np.min(x)`. NaN if any element is.
///
/// # Panics
/// On an empty slice.
pub fn min(x: &[f64]) -> f64 {
    x[1..].iter().fold(x[0], |m, &v| minimum(m, v))
}

/// The first position whose value nothing later beats under `beats`; the first NaN if any.
fn arg_best(x: &[f64], beats: impl Fn(f64, f64) -> bool) -> usize {
    assert!(!x.is_empty(), "attempt to get the arg of an empty sequence");
    let mut best = 0;
    for (i, &v) in x.iter().enumerate() {
        if v.is_nan() {
            return i;
        }
        if beats(v, x[best]) {
            best = i;
        }
    }
    best
}

/// `np.argmax(x)`: the first position of the largest value; of the first NaN if there is one.
///
/// # Panics
/// On an empty slice.
pub fn argmax(x: &[f64]) -> usize {
    arg_best(x, |v, best| v > best)
}

/// `np.argmin(x)`: the first position of the smallest value; of the first NaN if there is one.
///
/// # Panics
/// On an empty slice.
pub fn argmin(x: &[f64]) -> usize {
    arg_best(x, |v, best| v < best)
}

/// The median of an ascending slice with no NaN: NumPy's mean of the middle one or two.
fn median_of_sorted(sorted: &[f64]) -> f64 {
    let n = sorted.len();
    if n == 0 {
        return f64::NAN;
    }
    mean(&sorted[(n - 1) / 2..=n / 2])
}

/// `np.median(x)`. NaN if any element is, or for an empty slice.
pub fn median(x: &[f64]) -> f64 {
    if x.iter().any(|v| v.is_nan()) {
        return f64::NAN;
    }
    median_of_sorted(&sort(x))
}

/// `np.percentile(x, q)`, `q` in `[0, 100]`, by NumPy's default linear interpolation. NaN if any
/// element is, or for an empty slice.
///
/// # Panics
/// If `q` is outside `[0, 100]`.
pub fn percentile(x: &[f64], q: f64) -> f64 {
    assert!(
        (0.0..=100.0).contains(&q),
        "percentiles must be in the range [0, 100], got {q}"
    );
    if x.is_empty() || x.iter().any(|v| v.is_nan()) {
        return f64::NAN;
    }
    let sorted = sort(x);
    let n = sorted.len();
    let q = q / 100.0;
    let place = (n - 1) as f64 * q;
    let below = place.floor();
    let t = place - below;
    let (lo, hi) = if place >= (n - 1) as f64 {
        (n - 1, n - 1)
    } else {
        (below as usize, below as usize + 1)
    };
    let (a, b) = (sorted[lo], sorted[hi]);
    let step = b - a;
    if t >= 0.5 {
        b - step * (1.0 - t)
    } else {
        a + step * t
    }
}

/// `np.cumsum(x)`: the running total.
pub fn cumsum(x: &[f64]) -> Vec<f64> {
    x.iter()
        .scan(0.0, |total, &v| {
            *total += v;
            Some(*total)
        })
        .collect()
}

/// The running fold of `x` under `step`, the first element as it is.
fn accumulate(x: &[f64], step: impl Fn(f64, f64) -> f64) -> Vec<f64> {
    let mut out = Vec::with_capacity(x.len());
    for &v in x {
        out.push(out.last().map_or(v, |&acc| step(acc, v)));
    }
    out
}

/// `np.maximum.accumulate(x)`: the running maximum. NaN from the first NaN on.
pub fn maximum_accumulate(x: &[f64]) -> Vec<f64> {
    accumulate(x, maximum)
}

/// `np.minimum.accumulate(x)`: the running minimum. NaN from the first NaN on.
pub fn minimum_accumulate(x: &[f64]) -> Vec<f64> {
    accumulate(x, minimum)
}

/// The block of `x` that `ufunc.reduceat` reduces for position `i` of `indices`: up to the next
/// index, to the end for the last, and the one element at the index where the next is not above.
fn reduceat_block<'a>(x: &'a [f64], indices: &[usize], i: usize) -> &'a [f64] {
    let from = indices[i];
    match indices.get(i + 1) {
        Some(&until) if until > from => &x[from..until],
        Some(_) => &x[from..=from],
        None => &x[from..],
    }
}

/// `np.add.reduceat(x, indices)`: the sum of each block of `x` that starts at an index and runs
/// to the next (to the end for the last); where the next index is not above, the one element.
///
/// # Panics
/// On an index past the end.
pub fn add_reduceat(x: &[f64], indices: &[usize]) -> Vec<f64> {
    (0..indices.len())
        .map(|i| {
            let block = reduceat_block(x, indices, i);
            if block.len() == 1 {
                block[0]
            } else {
                block[0] + pairwise(&block[1..])
            }
        })
        .collect()
}

/// `np.maximum.reduceat(x, indices)`: as [`add_reduceat`], the maximum of each block.
///
/// # Panics
/// On an index past the end.
pub fn maximum_reduceat(x: &[f64], indices: &[usize]) -> Vec<f64> {
    (0..indices.len())
        .map(|i| max(reduceat_block(x, indices, i)))
        .collect()
}

/// `np.nan_to_num(x)`: NaN to 0, the infinities to the largest and smallest finite doubles.
pub fn nan_to_num<X: Elements>(x: X) -> X::Mapped<f64> {
    nan_to_num_with(x, 0.0, f64::MAX, f64::MIN)
}

/// `np.nan_to_num(x, nan=nan, posinf=posinf, neginf=neginf)`.
pub fn nan_to_num_with<X: Elements>(x: X, nan: f64, posinf: f64, neginf: f64) -> X::Mapped<f64> {
    x.map_each(|v| {
        if v.is_nan() {
            nan
        } else if v == f64::INFINITY {
            posinf
        } else if v == f64::NEG_INFINITY {
            neginf
        } else {
            v
        }
    })
}

/// `np.log(x)`: [`fdlibm::ln_strict`] of a value or of each element.
pub fn log<X: Elements>(x: X) -> X::Mapped<f64> {
    x.map_each(fdlibm::ln_strict)
}

/// `np.log1p(x)`: [`fdlibm::ln_1p_strict`] of a value or of each element.
pub fn log1p<X: Elements>(x: X) -> X::Mapped<f64> {
    x.map_each(fdlibm::ln_1p_strict)
}

/// `np.exp(x)`: [`fdlibm::exp_strict`] of a value or of each element.
pub fn exp<X: Elements>(x: X) -> X::Mapped<f64> {
    x.map_each(fdlibm::exp_strict)
}

/// `np.expm1(x)`: [`fdlibm::exp_m1_strict`] of a value or of each element.
pub fn expm1<X: Elements>(x: X) -> X::Mapped<f64> {
    x.map_each(fdlibm::exp_m1_strict)
}

/// `np.interp(x, xp, fp)`: the line through the points `(xp, fp)` read at `x`, `xp` ascending;
/// `fp`'s first value before the first point and its last after the last. `x` is one value or a
/// slice of them.
///
/// # Panics
/// If `xp` is empty or `fp` is not of its length.
pub fn interp<X: Elements>(x: X, xp: &[f64], fp: &[f64]) -> X::Mapped<f64> {
    assert!(!xp.is_empty(), "array of sample points is empty");
    assert_eq!(xp.len(), fp.len(), "fp and xp are not of the same length");
    let last = xp.len() - 1;
    x.map_each(|x| {
        if x.is_nan() {
            return x;
        }
        if x < xp[0] {
            return fp[0];
        }
        if x > xp[last] {
            return fp[last];
        }
        let j = xp.partition_point(|&p| p <= x) - 1;
        if j == last || xp[j] == x {
            return fp[j];
        }
        let slope = (fp[j + 1] - fp[j]) / (xp[j + 1] - xp[j]);
        let mut y = slope * (x - xp[j]) + fp[j];
        if y.is_nan() {
            y = slope * (x - xp[j + 1]) + fp[j + 1];
            if y.is_nan() && fp[j] == fp[j + 1] {
                y = fp[j];
            }
        }
        y
    })
}

/// `scipy.stats.rankdata(x)`: each element's place in the ascending order, from 1, equal values
/// sharing the mean of their places. All NaN if any element is.
pub fn rankdata(x: &[f64]) -> Vec<f64> {
    rankdata_by(x, RankMethod::Average)
}

/// `scipy.stats.rankdata(x, method=method)`.
pub fn rankdata_by(x: &[f64], method: impl Into<RankMethod>) -> Vec<f64> {
    let method = method.into();
    if x.iter().any(|v| v.is_nan()) {
        return vec![f64::NAN; x.len()];
    }
    let at = argsort(x);
    let mut ranks = vec![0.0; x.len()];
    let (mut from, mut group) = (0, 0);
    while from < at.len() {
        let until = (from..at.len())
            .find(|&i| x[at[i]] != x[at[from]])
            .unwrap_or(at.len());
        group += 1;
        for (place, &i) in at[from..until].iter().enumerate() {
            ranks[i] = match method {
                RankMethod::Average => 0.5 * (until + from + 1) as f64,
                RankMethod::Min => (from + 1) as f64,
                RankMethod::Max => until as f64,
                RankMethod::Dense => f64::from(group),
                RankMethod::Ordinal => (from + place + 1) as f64,
            };
        }
        from = until;
    }
    ranks
}

/// `np.corrcoef(a, b)[0, 1]`: the correlation of two series, by [`MatD::corrcoef`].
///
/// # Panics
/// If the lengths differ.
pub fn corrcoef(a: &[f64], b: &[f64]) -> f64 {
    assert_eq!(a.len(), b.len(), "corrcoef needs series of one length");
    MatD::create([a, b].concat(), 2, a.len())
        .corrcoef()
        .at(0, 1)
}

/// `scipy.stats.spearmanr(a, b).statistic`: the correlation of the two series' ranks.
///
/// # Panics
/// If the lengths differ.
pub fn spearmanr(a: &[f64], b: &[f64]) -> f64 {
    corrcoef(&rankdata(a), &rankdata(b))
}

/// The `scale` that makes [`median_abs_deviation`] estimate a normal sample's standard
/// deviation: SciPy's `scale="normal"`.
pub const NORMAL_SCALE: f64 = 0.674_489_750_196_081_7;

/// `scipy.stats.median_abs_deviation(x, scale=scale)`: the median distance from the median, over
/// `scale` (1 for SciPy's default, [`NORMAL_SCALE`] for `"normal"`). NaN if any element is, or
/// for an empty slice.
pub fn median_abs_deviation(x: &[f64], scale: f64) -> f64 {
    let centre = median(x);
    let distances: Vec<f64> = x.iter().map(|&v| (v - centre).abs()).collect();
    median(&distances) / scale
}

/// A history kept in ascending order as it grows by one element.
struct Ascending {
    sorted: Vec<f64>,
    has_nan: bool,
}

impl Ascending {
    fn new(capacity: usize) -> Self {
        Self {
            sorted: Vec::with_capacity(capacity),
            has_nan: false,
        }
    }

    fn insert(&mut self, v: f64) {
        if v.is_nan() {
            self.has_nan = true;
        } else {
            let at = self.sorted.partition_point(|&e| e <= v);
            self.sorted.insert(at, v);
        }
    }

    fn median(&self) -> f64 {
        if self.has_nan {
            f64::NAN
        } else {
            median_of_sorted(&self.sorted)
        }
    }

    /// The median distance from the median, the distances taken in ascending order by walking
    /// outward from the median on both sides.
    fn mad(&self) -> f64 {
        if self.has_nan {
            return f64::NAN;
        }
        let (s, centre) = (&self.sorted, self.median());
        let n = s.len();
        let (mut left, mut right) = (s.partition_point(|&e| e < centre), 0);
        right += left;
        let mut nearest = [0.0_f64; 2];
        for _ in 0..=n / 2 {
            let below = (left > 0).then(|| (s[left - 1] - centre).abs());
            let above = (right < n).then(|| (s[right] - centre).abs());
            let next = match (below, above) {
                (Some(b), Some(a)) if b <= a => {
                    left -= 1;
                    b
                }
                (Some(b), None) => {
                    left -= 1;
                    b
                }
                (_, Some(a)) => {
                    right += 1;
                    a
                }
                (None, None) => break,
            };
            nearest = [nearest[1], next];
        }
        if n % 2 == 1 {
            mean(&nearest[1..])
        } else {
            mean(&nearest)
        }
    }
}

/// One statistic of each growing prefix of `x`, NaN until the prefix holds `min_periods`.
fn expanding(x: &[f64], min_periods: usize, read: impl Fn(&Ascending) -> f64) -> Vec<f64> {
    let mut history = Ascending::new(x.len());
    x.iter()
        .enumerate()
        .map(|(i, &v)| {
            history.insert(v);
            if i + 1 >= min_periods {
                read(&history)
            } else {
                f64::NAN
            }
        })
        .collect()
}

/// pandas `x.expanding(min_periods).median()`: the median of `x[..=i]` at each `i`, NaN before
/// `min_periods` elements. One ordered insertion a step, no sort; NaN from the first NaN on, as
/// `np.median` of each prefix.
pub fn expanding_median(x: &[f64], min_periods: usize) -> Vec<f64> {
    expanding(x, min_periods, Ascending::median)
}

/// [`median_abs_deviation`] (scale 1) of `x[..=i]` at each `i`, NaN before `min_periods`
/// elements.
pub fn expanding_mad(x: &[f64], min_periods: usize) -> Vec<f64> {
    expanding(x, min_periods, Ascending::mad)
}

/// `scipy.optimize.bisect(f, a, b)`: a root of `f` between `a` and `b`, by halving, with SciPy's
/// default tolerances. `None` if `f(a)` and `f(b)` have the same sign.
pub fn bisect(f: impl FnMut(f64) -> f64, a: f64, b: f64) -> Option<f64> {
    bisect_with(f, a, b, 2e-12, 4.0 * f64::EPSILON, 100)
}

/// `scipy.optimize.bisect(f, a, b, xtol=xtol, rtol=rtol, maxiter=maxiter)`. `None` if `f(a)` and
/// `f(b)` have the same sign, or the halving has not converged in `maxiter` steps.
pub fn bisect_with(
    mut f: impl FnMut(f64) -> f64,
    a: f64,
    b: f64,
    xtol: f64,
    rtol: f64,
    maxiter: usize,
) -> Option<f64> {
    let (fa, fb) = (f(a), f(b));
    if fa == 0.0 {
        return Some(a);
    }
    if fb == 0.0 {
        return Some(b);
    }
    if fa.is_sign_negative() == fb.is_sign_negative() {
        return None;
    }
    let (mut from, mut width) = (a, b - a);
    for _ in 0..maxiter {
        width *= 0.5;
        let middle = from + width;
        let fm = f(middle);
        if fm * fa >= 0.0 {
            from = middle;
        }
        if fm == 0.0 || width.abs() < xtol + rtol * middle.abs() {
            return Some(middle);
        }
    }
    None
}

/// `np.packbits(bits)`: eight flags a byte, the first in the high bit, the last byte padded with
/// zeros.
pub fn packbits(bits: &[bool]) -> Vec<u8> {
    bits.chunks(8)
        .map(|chunk| {
            chunk
                .iter()
                .enumerate()
                .fold(0, |byte, (i, &bit)| byte | (u8::from(bit) << (7 - i)))
        })
        .collect()
}

/// `np.unpackbits(bytes)`: eight flags from each byte, high bit first.
pub fn unpackbits(bytes: &[u8]) -> Vec<bool> {
    bytes
        .iter()
        .flat_map(|&byte| (0..8).map(move |i| byte & (0x80 >> i) != 0))
        .collect()
}

/// `np.unpackbits(bytes, count=count)`: the first `count` flags, padded with `false`.
pub fn unpackbits_n(bytes: &[u8], count: usize) -> Vec<bool> {
    let mut bits = unpackbits(bytes);
    bits.resize(count, false);
    bits
}

/// An integer whose set bits [`bitwise_count`] counts.
pub trait Bits: Copy {
    /// The number of set bits.
    fn ones(self) -> u32;
}

macro_rules! bits {
    ($($t:ty),*) => {$(
        impl Bits for $t {
            fn ones(self) -> u32 {
                self.count_ones()
            }
        }
    )*};
}
bits!(u8, u16, u32, u64, u128, usize);

/// `np.bitwise_count(x)`: the number of set bits in each element.
pub fn bitwise_count<T: Bits>(x: &[T]) -> Vec<u32> {
    x.iter().map(|v| v.ones()).collect()
}
