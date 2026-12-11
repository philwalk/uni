//! NumPy's functions under NumPy's names, on slices: `np::where_(&cond, &a, 0.0)`,
//! `np::searchsorted(&a, v, "right")`, `np::cumsum(&x)`.
//!
//! Each result is NumPy's own to the bit, pinned by `test-data/numpy-array-parity`, except the
//! few that NumPy takes from the platform's libm or BLAS: `log` `log1p` `exp` `expm1` are
//! fdlibm's ([`crate::fdlibm`], within an ulp of NumPy's and the same on every platform), and
//! `corrcoef` `spearmanr` are [`MatD::corrcoef`]'s. Sums follow NumPy's pairwise order, so `sum`
//! `mean` `var` `std` `nansum` `nanmean` are NumPy's bits and need not be [`MatD::sumParallel`]'s.
//!
//! Order is NumPy's: NaN sorts last, `-0.0` equals `0.0` (and comes first of the two out of
//! `sort`), and positions are stable (`np.sort`'s
//! values, `np.argsort(kind="stable")`'s positions).
//!
//! Python's optional arguments become a second function (`std_ddof`, `nan_to_num_with`,
//! `rankdata_by`, `bisect_with`); `where` is a Rust keyword, hence `where_`. A function that
//! takes a scalar or an array in Python takes either here. NumPy's `out=` is a third function:
//! `abs_into(&x, &mut out)` writes into a slice the caller keeps, `abs_inplace(&mut x)` into the
//! operand itself, and neither makes an array.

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
#![allow(
    clippy::cast_lossless,
    clippy::unnecessary_cast,
    reason = "`astype`'s one macro for every pair of number types"
)]

mod io;
mod out;

use std::cmp::Ordering;
use std::cmp::Reverse;
use std::collections::BinaryHeap;

pub use io::NpArray;
pub use io::load;
pub use io::save;
pub use io::savez;
pub use out::abs_inplace;
pub use out::abs_into;
pub use out::clip_into;
pub use out::exp_inplace;
pub use out::exp_into;
pub use out::expm1_inplace;
pub use out::expm1_into;
pub use out::log_inplace;
pub use out::log_into;
pub use out::log1p_inplace;
pub use out::log1p_into;
pub use out::maximum_into;
pub use out::minimum_into;
pub use out::sign_inplace;
pub use out::sign_into;
pub use out::sqrt_inplace;
pub use out::sqrt_into;
pub use out::square_inplace;
pub use out::square_into;
use rayon::prelude::*;

use crate::fdlibm;
use crate::udata::MatD;

/// A float, or a slice of them: what a NumPy function that takes "a scalar or an array" takes.
pub trait Elements {
    /// `U` for a scalar, `Vec<U>` for a slice.
    type Mapped<U>;
    /// `f` of the scalar, or of each element.
    fn map_each<U>(self, f: impl FnMut(f64) -> U) -> Self::Mapped<U>;
    /// As [`Self::map_each`] for an `f` that depends on its argument alone: a long slice is
    /// mapped across cores, each element still by the same `f`, so the result is the same bits.
    fn map_pure<U: Send>(self, f: impl Fn(f64) -> U + Sync + Send) -> Self::Mapped<U>;
    /// As [`Self::map_pure`] for an `f` of a few instructions (a comparison, a square root): only
    /// a much longer slice is worth the cores.
    fn map_cheap<U: Send>(self, f: impl Fn(f64) -> U + Sync + Send) -> Self::Mapped<U>;
}

/// The slice length from which [`Elements::map_pure`] maps across cores.
const PARALLEL_FROM: usize = 1 << 13;

/// The fewest elements one core takes of a slice mapped across cores.
const PARALLEL_CHUNK: usize = 1 << 10;

/// The slice length from which a step of a few instructions is run across cores.
const PARALLEL_FROM_CHEAP: usize = 1 << 17;

/// The fewest elements one core takes of such a slice.
const PARALLEL_CHUNK_CHEAP: usize = 1 << 14;

/// The slice length from which a sort is run across cores.
const PARALLEL_SORT_FROM: usize = 1 << 14;

/// `work`, built for 256-bit registers and the bit-count instruction where the processor has
/// them: the same loops on twice as many elements a step, and the same bits.
#[inline]
fn wide<R>(work: impl FnOnce() -> R) -> R {
    #[cfg(target_arch = "x86_64")]
    if std::arch::is_x86_feature_detected!("avx2") && std::arch::is_x86_feature_detected!("popcnt")
    {
        // SAFETY: the processor has the features `wide_x86` is built for
        return unsafe { wide_x86(work) };
    }
    work()
}

#[cfg(target_arch = "x86_64")]
#[target_feature(enable = "avx2,popcnt")]
fn wide_x86<R>(work: impl FnOnce() -> R) -> R {
    work()
}

/// The elements one core takes of a slice of `n` run across cores: an equal share, so that the
/// hand-off is paid once a core.
fn share(n: usize) -> usize {
    PARALLEL_CHUNK_CHEAP.max(n.div_ceil(rayon::current_num_threads()))
}

/// `f` of each element, a long slice across cores: for an `f` of a few instructions that depends
/// on its argument alone.
fn cheap<T: Copy + Sync, U: Send>(x: &[T], f: impl Fn(T) -> U + Sync + Send) -> Vec<U> {
    if x.len() < PARALLEL_FROM_CHEAP {
        wide(|| x.iter().map(|&v| f(v)).collect())
    } else {
        x.par_iter()
            .with_min_len(share(x.len()))
            .map(|&v| f(v))
            .collect()
    }
}

/// Sorts keys of a total order, a long slice across cores: the same result either way.
fn sort_keys<K: Ord + Send>(keys: &mut [K]) {
    if keys.len() < PARALLEL_SORT_FROM {
        keys.sort_unstable();
    } else {
        keys.par_sort_unstable();
    }
}

/// The first position that holds, found a block of 64 at a time.
fn first_where(x: &[f64], holds: impl Fn(f64) -> bool + Sync) -> Option<usize> {
    if x.len() >= PARALLEL_FROM_CHEAP {
        return x
            .par_chunks(PARALLEL_CHUNK_CHEAP)
            .position_first(|chunk| chunk.iter().fold(false, |any, &v| any | holds(v)))
            .and_then(|chunk| {
                let from = PARALLEL_CHUNK_CHEAP * chunk;
                x[from..].iter().position(|&v| holds(v)).map(|i| from + i)
            });
    }
    let block = x
        .chunks(64)
        .position(|block| block.iter().fold(false, |any, &v| any | holds(v)))?;
    let from = 64 * block;
    x[from..].iter().position(|&v| holds(v)).map(|i| from + i)
}

impl Elements for f64 {
    type Mapped<U> = U;
    fn map_each<U>(self, mut f: impl FnMut(f64) -> U) -> U {
        f(self)
    }
    fn map_pure<U: Send>(self, f: impl Fn(f64) -> U + Sync + Send) -> U {
        f(self)
    }
    fn map_cheap<U: Send>(self, f: impl Fn(f64) -> U + Sync + Send) -> U {
        f(self)
    }
}

impl Elements for &[f64] {
    type Mapped<U> = Vec<U>;
    fn map_each<U>(self, f: impl FnMut(f64) -> U) -> Vec<U> {
        self.iter().copied().map(f).collect()
    }
    fn map_pure<U: Send>(self, f: impl Fn(f64) -> U + Sync + Send) -> Vec<U> {
        if self.len() < PARALLEL_FROM {
            self.iter().map(|&v| f(v)).collect()
        } else {
            self.par_iter()
                .with_min_len(PARALLEL_CHUNK)
                .map(|&v| f(v))
                .collect()
        }
    }
    fn map_cheap<U: Send>(self, f: impl Fn(f64) -> U + Sync + Send) -> Vec<U> {
        cheap(self, f)
    }
}

impl Elements for &Vec<f64> {
    type Mapped<U> = Vec<U>;
    fn map_each<U>(self, f: impl FnMut(f64) -> U) -> Vec<U> {
        self.as_slice().map_each(f)
    }
    fn map_pure<U: Send>(self, f: impl Fn(f64) -> U + Sync + Send) -> Vec<U> {
        self.as_slice().map_pure(f)
    }
    fn map_cheap<U: Send>(self, f: impl Fn(f64) -> U + Sync + Send) -> Vec<U> {
        self.as_slice().map_cheap(f)
    }
}

impl<const N: usize> Elements for &[f64; N] {
    type Mapped<U> = Vec<U>;
    fn map_each<U>(self, f: impl FnMut(f64) -> U) -> Vec<U> {
        self.as_slice().map_each(f)
    }
    fn map_pure<U: Send>(self, f: impl Fn(f64) -> U + Sync + Send) -> Vec<U> {
        self.as_slice().map_pure(f)
    }
    fn map_cheap<U: Send>(self, f: impl Fn(f64) -> U + Sync + Send) -> Vec<U> {
        self.as_slice().map_cheap(f)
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

/// Which bit of a byte the first flag takes in [`packbits_order`] and [`unpackbits_order`]:
/// NumPy's `bitorder`. `"big"` and `"little"` convert.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum BitOrder {
    /// The high bit first.
    Big,
    /// The low bit first.
    Little,
}

impl BitOrder {
    /// The bit of its byte that flag `i` of eight takes.
    const fn place(self, i: usize) -> usize {
        match self {
            Self::Big => 7 - i,
            Self::Little => i,
        }
    }
}

impl From<&str> for BitOrder {
    /// # Panics
    /// On any text but `big` or `little`.
    fn from(bitorder: &str) -> Self {
        assert!(
            bitorder == "big" || bitorder == "little",
            "bitorder must be \"big\" or \"little\", got {bitorder:?}"
        );
        if bitorder == "big" {
            Self::Big
        } else {
            Self::Little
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

/// An integer that orders as its double does: ascending, `-0.0` before `0.0`, every NaN last.
fn sort_key(v: f64) -> i64 {
    let bits = (if v.is_nan() { v.abs() } else { v }).to_bits() as i64;
    bits ^ (((bits >> 63) as u64) >> 1) as i64
}

/// The double [`sort_key`] came from (a NaN without its sign).
fn from_sort_key(key: i64) -> f64 {
    f64::from_bits((key ^ (((key >> 63) as u64) >> 1) as i64) as u64)
}

/// As [`sort_key`] with `-0.0` and `0.0` one key and every NaN one key: NumPy's equality.
fn tie_key(v: f64) -> i64 {
    if v.is_nan() {
        i64::MAX
    } else {
        sort_key(v + 0.0)
    }
}

/// The positions of `x` in ascending order of `key`, equal keys in order of appearance.
fn positions_by(x: &[f64], key: impl Fn(f64) -> i64) -> Vec<usize> {
    let mut keyed: Vec<(i64, usize)> = x.iter().enumerate().map(|(i, &v)| (key(v), i)).collect();
    sort_keys(&mut keyed);
    keyed.into_iter().map(|(_, i)| i).collect()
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
    let mut out = vec![0; count_nonzero(x)];
    let mut held = 0;
    for (i, v) in x.iter().enumerate() {
        if held == out.len() {
            break;
        }
        out[held] = i;
        held += usize::from(*v != zero);
    }
    out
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
    wide(|| x.windows(2).map(|w| w[1] - w[0]).collect())
}

/// `np.clip(x, lo, hi)`. NaN stays NaN.
pub fn clip(x: &[f64], lo: f64, hi: f64) -> Vec<f64> {
    cheap(x, |v| clipped(v, lo, hi))
}

fn clipped(v: f64, lo: f64, hi: f64) -> f64 {
    if v < lo {
        lo
    } else if v > hi {
        hi
    } else {
        v
    }
}

/// `np.sort(x)`.
pub fn sort(x: &[f64]) -> Vec<f64> {
    let mut keys = cheap(x, sort_key);
    sort_keys(&mut keys);
    keys.into_iter().map(from_sort_key).collect()
}

/// `np.argsort(x, kind="stable")`: the positions that sort `x`, equal values in order of
/// appearance.
pub fn argsort(x: &[f64]) -> Vec<usize> {
    positions_by(x, tie_key)
}

/// `np.argsort(-x, kind="stable")`: the positions from the largest value down, equal values in
/// order of appearance, NaN last.
pub fn argsort_desc(x: &[f64]) -> Vec<usize> {
    positions_by(x, |v| tie_key(-v))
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
    keys.iter()
        .fold((0..n).collect::<Vec<usize>>(), |placed, key| {
            let mut keyed: Vec<(i64, usize, usize)> = placed
                .iter()
                .enumerate()
                .map(|(rank, &i)| (tie_key(key[i]), rank, i))
                .collect();
            sort_keys(&mut keyed);
            keyed.into_iter().map(|(_, _, i)| i).collect()
        })
}

/// `np.searchsorted(a, v, side)`: where `v` would go in the ascending `a`; before equal values
/// for `"left"`, after them for `"right"`. `v` is one value or a slice of them.
pub fn searchsorted<V: Elements>(a: &[f64], v: V, side: impl Into<Side>) -> V::Mapped<usize> {
    let side = side.into();
    v.map_pure(|v| match side {
        Side::Left => a.partition_point(|&e| order(e, v).is_lt()),
        Side::Right => a.partition_point(|&e| order(e, v).is_le()),
    })
}

/// [`searchsorted`] over any ordered type (dates, positions, text): where `v` would go in the
/// ascending `a`.
pub fn searchsorted_ord<T: Ord>(a: &[T], v: &T, side: impl Into<Side>) -> usize {
    match side.into() {
        Side::Left => a.partition_point(|e| e < v),
        Side::Right => a.partition_point(|e| e <= v),
    }
}

/// NumPy's sum of a block of at most 128 values `at(from)..at(until)`: eight running totals.
fn block_by(from: usize, until: usize, at: &impl Fn(usize) -> f64) -> f64 {
    let n = until - from;
    if n < 8 {
        return (from..until).fold(0.0, |s, i| s + at(i));
    }
    let mut r: [f64; 8] = std::array::from_fn(|j| at(from + j));
    let whole = from + n - n % 8;
    let mut i = from + 8;
    while i < whole {
        for (j, acc) in r.iter_mut().enumerate() {
            *acc += at(i + j);
        }
        i += 8;
    }
    let head = ((r[0] + r[1]) + (r[2] + r[3])) + ((r[4] + r[5]) + (r[6] + r[7]));
    (whole..until).fold(head, |s, i| s + at(i))
}

/// NumPy's pairwise split of `from..until` down to blocks of at most 128, each summed by `block`.
pub(crate) fn pairwise_split(
    from: usize,
    until: usize,
    block: &impl Fn(usize, usize) -> f64,
) -> f64 {
    let n = until - from;
    if n <= 128 {
        return block(from, until);
    }
    let half = n / 2;
    let half = half - half % 8;
    pairwise_split(from, from + half, block) + pairwise_split(from + half, until, block)
}

/// NumPy's pairwise sum of the values `at(from)..at(until)`.
fn pairwise_by(from: usize, until: usize, at: &impl Fn(usize) -> f64) -> f64 {
    pairwise_split(from, until, &|lo, hi| block_by(lo, hi, at))
}

/// NumPy's sum of a block of at most 128 values: eight running totals, combined as
/// `((r0 + r1) + (r2 + r3)) + ((r4 + r5) + (r6 + r7))`, then the rest one at a time.
fn block_scalar(a: &[f64]) -> f64 {
    if a.len() < 8 {
        return a.iter().fold(0.0, |s, &v| s + v);
    }
    let (first, rest) = a.split_at(8);
    let mut r = [0.0; 8];
    r.copy_from_slice(first);
    let blocks = rest.chunks_exact(8);
    let tail = blocks.remainder();
    for block in blocks {
        for (acc, &v) in r.iter_mut().zip(block) {
            *acc += v;
        }
    }
    let head = ((r[0] + r[1]) + (r[2] + r[3])) + ((r[4] + r[5]) + (r[6] + r[7]));
    tail.iter().fold(head, |s, &v| s + v)
}

/// [`block_scalar`] with the eight running totals as the lanes of two 256-bit vectors, `r0..r3`
/// and `r4..r7`: the same additions in the same order, so the same bits.
#[cfg(target_arch = "x86_64")]
#[target_feature(enable = "avx2")]
fn block_avx2(a: &[f64]) -> f64 {
    use std::arch::x86_64::_mm256_add_pd;
    use std::arch::x86_64::_mm256_setr_pd;
    if a.len() < 8 {
        return a.iter().fold(0.0, |s, &v| s + v);
    }
    let (first, rest) = a.split_at(8);
    let mut low = _mm256_setr_pd(first[0], first[1], first[2], first[3]);
    let mut high = _mm256_setr_pd(first[4], first[5], first[6], first[7]);
    let blocks = rest.chunks_exact(8);
    let tail = blocks.remainder();
    for b in blocks {
        low = _mm256_add_pd(low, _mm256_setr_pd(b[0], b[1], b[2], b[3]));
        high = _mm256_add_pd(high, _mm256_setr_pd(b[4], b[5], b[6], b[7]));
    }
    let (r, q) = (lanes(low), lanes(high));
    let head = ((r[0] + r[1]) + (r[2] + r[3])) + ((q[0] + q[1]) + (q[2] + q[3]));
    tail.iter().fold(head, |s, &v| s + v)
}

/// The four lanes of `v`, lowest first.
#[cfg(target_arch = "x86_64")]
#[target_feature(enable = "avx2")]
fn lanes(v: std::arch::x86_64::__m256d) -> [f64; 4] {
    use std::arch::x86_64::_mm_cvtsd_f64;
    use std::arch::x86_64::_mm_unpackhi_pd;
    use std::arch::x86_64::_mm256_castpd256_pd128;
    use std::arch::x86_64::_mm256_extractf128_pd;
    let (low, high) = (_mm256_castpd256_pd128(v), _mm256_extractf128_pd::<1>(v));
    [
        _mm_cvtsd_f64(low),
        _mm_cvtsd_f64(_mm_unpackhi_pd(low, low)),
        _mm_cvtsd_f64(high),
        _mm_cvtsd_f64(_mm_unpackhi_pd(high, high)),
    ]
}

/// Whether the processor runs [`block_avx2`]; `is_x86_feature_detected!` asks it once and keeps
/// the answer. The kernel is chosen at run time, so a build for baseline x86-64 still takes it.
#[cfg(target_arch = "x86_64")]
fn has_avx2() -> bool {
    std::arch::is_x86_feature_detected!("avx2")
}

/// NumPy's pairwise sum of a slice, each block by `block`. The split and its additions are this
/// one code whichever kernel sums the blocks, so where two block sums meet, a NaN meeting a NaN
/// of the other sign gives the same one on either kernel.
fn pairwise_with(a: &[f64], block: impl Fn(&[f64]) -> f64) -> f64 {
    pairwise_split(0, a.len(), &|lo, hi| block(&a[lo..hi]))
}

/// NumPy's pairwise sum of a slice: one block as [`block_scalar`] sums it, a longer slice its
/// blocks on AVX2 where the processor has it; the same bits either way.
fn pairwise(a: &[f64]) -> f64 {
    if a.len() <= 128 {
        return block_scalar(a);
    }
    #[cfg(target_arch = "x86_64")]
    if has_avx2() {
        return pairwise_with(a, |block| {
            // SAFETY: the processor has AVX2
            unsafe { block_avx2(block) }
        });
    }
    pairwise_with(a, block_scalar)
}

/// NumPy's sum of a block of at most 128 values, on AVX2 where the processor has it.
pub(crate) fn sum_block(a: &[f64]) -> f64 {
    #[cfg(target_arch = "x86_64")]
    if has_avx2() {
        // SAFETY: the processor has AVX2
        return unsafe { block_avx2(a) };
    }
    block_scalar(a)
}

/// NumPy's sum of the squared deviations from `centre` of a block of at most 128 values.
pub(crate) fn squares_block(a: &[f64], centre: f64) -> f64 {
    block_by(0, a.len(), &|i| {
        let d = a[i] - centre;
        d * d
    })
}

/// NumPy's pairwise sum of the squared deviations of `a` from `centre`, from `+0.0`: the sum
/// [`var`] divides.
pub(crate) fn squares_sum(a: &[f64], centre: f64) -> f64 {
    0.0 + pairwise_split(0, a.len(), &|lo, hi| squares_block(&a[lo..hi], centre))
}

/// `np.sum(x)`, in NumPy's pairwise order.
pub fn sum(x: &[f64]) -> f64 {
    0.0 + pairwise(x)
}

/// The elements NumPy's iterator buffers at a time (`np.getbufsize()`'s default).
const REDUCE_BUFFER: usize = 8192;

/// The elements NumPy's iterator hands a reduction at a time when the strips of `n_inner` do not
/// join into one run.
pub(crate) fn reduce_piece(n: usize, n_inner: usize) -> usize {
    if n_inner > REDUCE_BUFFER / 2 {
        n_inner
    } else if n <= REDUCE_BUFFER {
        n.max(1)
    } else {
        n_inner * (REDUCE_BUFFER / n_inner)
    }
}

/// `np.sum` of `n` values in strips of `n_inner` that do not join into one run of an array,
/// `fill(from, into)` copying the values numbered from `from` into all of `into`: added as
/// NumPy's iterator hands them over, whole strips in pieces of up to its buffer, or one strip at
/// a time when a strip is over half the buffer, each piece pairwise, the pieces in order.
pub(crate) fn sum_pieces(n: usize, n_inner: usize, fill: impl Fn(usize, &mut [f64])) -> f64 {
    let piece = reduce_piece(n, n_inner);
    let mut buffer = vec![0.0; piece.min(n)];
    let mut total = 0.0;
    let mut from = 0;
    while from < n {
        let into = &mut buffer[..piece.min(n - from)];
        fill(from, into);
        total += pairwise(into);
        from += into.len();
    }
    total
}

/// `np.var` of the same values: the squared deviations from that mean, of one copy of them all,
/// in one pairwise sum.
pub(crate) fn var_pieces(n: usize, n_inner: usize, fill: impl Fn(usize, &mut [f64])) -> f64 {
    let centre = sum_pieces(n, n_inner, &fill) / n as f64;
    let mut all = vec![0.0; n];
    if n > 0 {
        fill(0, &mut all);
    }
    let squares = pairwise_by(0, n, &|i| {
        let d = all[i] - centre;
        d * d
    });
    (0.0 + squares) / n as f64
}

/// [`sum`] of the values `f(0)..f(n - 1)`, bit for bit, without storing them and on one core: for
/// a caller already running across cores, and for a sum of a function of the elements.
#[cfg(any(feature = "market-sim", test))]
pub(crate) fn sum_by(n: usize, f: impl Fn(usize) -> f64) -> f64 {
    0.0 + pairwise_by(0, n, &f)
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
    let squares = pairwise_by(0, x.len(), &|i| {
        let d = x[i] - centre;
        d * d
    });
    (0.0 + squares) / x.len().saturating_sub(ddof) as f64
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
    0.0 + pairwise_by(0, x.len(), &|i| if x[i].is_nan() { 0.0 } else { x[i] })
}

/// `np.nanmean(x)`: the mean of the elements that are not NaN. NaN when there are none.
pub fn nanmean(x: &[f64]) -> f64 {
    let count = x.iter().filter(|v| !v.is_nan()).count();
    nansum(x) / count as f64
}

/// `np.maximum(a, b)`: the larger, NaN if either is; of two equal values (the two zeros) the
/// second, as NumPy's.
fn larger(a: f64, b: f64) -> f64 {
    if a.is_nan() || a > b { a } else { b }
}

/// `np.minimum(a, b)`: the smaller, NaN if either is; of two equal values the second.
fn smaller(a: f64, b: f64) -> f64 {
    if a.is_nan() || a < b { a } else { b }
}

/// `np.max(x)`. NaN if any element is.
///
/// # Panics
/// On an empty slice.
pub fn max(x: &[f64]) -> f64 {
    extreme(x, |m, v| if v > m { v } else { m })
}

/// The fold of `x` under `pick` (the greater or the lesser, a NaN never picked) on eight running
/// values, and whether `x` holds a NaN.
fn fold_by_eight(x: &[f64], pick: impl Fn(f64, f64) -> f64 + Sync) -> (f64, bool) {
    if x.len() < PARALLEL_FROM_CHEAP {
        wide(|| fold_block(x, &pick))
    } else {
        x.par_chunks(share(x.len()))
            .map(|chunk| wide(|| fold_block(chunk, &pick)))
            .reduce(
                || (x[0], false),
                |(a, a_nan), (b, b_nan)| (pick(a, b), a_nan | b_nan),
            )
    }
}

/// [`fold_by_eight`] of one block, on one core.
fn fold_block(x: &[f64], pick: &impl Fn(f64, f64) -> f64) -> (f64, bool) {
    let mut best = [x[0]; 8];
    let mut nan = false;
    let blocks = x.chunks_exact(8);
    let tail = blocks.remainder();
    for block in blocks {
        for (m, &v) in best.iter_mut().zip(block) {
            *m = pick(*m, v);
            nan |= v.is_nan();
        }
    }
    for &v in tail {
        best[0] = pick(best[0], v);
        nan |= v.is_nan();
    }
    (best.into_iter().fold(x[0], pick), nan)
}

/// `x` folded as NumPy folds `maximum` or `minimum`: the first NaN if there is one; of two equal
/// values (the two zeros) the later.
fn extreme(x: &[f64], pick: impl Fn(f64, f64) -> f64 + Sync) -> f64 {
    let (best, nan) = fold_by_eight(x, pick);
    if nan {
        first_where(x, f64::is_nan).map_or(best, |i| x[i])
    } else if best == 0.0 {
        x.iter().rev().copied().find(|&v| v == 0.0).unwrap_or(best)
    } else {
        best
    }
}

/// `np.min(x)`. NaN if any element is.
///
/// # Panics
/// On an empty slice.
pub fn min(x: &[f64]) -> f64 {
    extreme(x, |m, v| if v < m { v } else { m })
}

/// The first position of the value `pick` folds `x` to (the greatest or the least); of the first
/// NaN if any.
fn arg_best(x: &[f64], pick: impl Fn(f64, f64) -> f64 + Sync) -> usize {
    assert!(!x.is_empty(), "attempt to get the arg of an empty sequence");
    let (best, nan) = fold_by_eight(x, pick);
    let found = if nan {
        first_where(x, f64::is_nan)
    } else {
        first_where(x, |v| v == best)
    };
    found.unwrap_or(0)
}

/// `np.argmax(x)`: the first position of the largest value; of the first NaN if there is one.
///
/// # Panics
/// On an empty slice.
pub fn argmax(x: &[f64]) -> usize {
    arg_best(x, |m, v| if v > m { v } else { m })
}

/// `np.argmin(x)`: the first position of the smallest value; of the first NaN if there is one.
///
/// # Panics
/// On an empty slice.
pub fn argmin(x: &[f64]) -> usize {
    arg_best(x, |m, v| if v < m { v } else { m })
}

/// The median of an ascending slice with no NaN: NumPy's mean of the middle one or two.
fn median_of_sorted(sorted: &[f64]) -> f64 {
    let n = sorted.len();
    if n == 0 {
        return f64::NAN;
    }
    mean(&sorted[(n - 1) / 2..=n / 2])
}

/// The elements that would be at `lo` and at `hi` (`lo` or `lo + 1`) were `values` sorted as
/// [`sort`] sorts; no NaN among them. A selection, not a sort.
fn order_statistics(values: &mut [f64], lo: usize, hi: usize) -> (f64, f64) {
    let (_, &mut low, above) = values.select_nth_unstable_by(lo, f64::total_cmp);
    if hi == lo {
        return (low, low);
    }
    let high = above.iter().copied().min_by(f64::total_cmp).unwrap_or(low);
    (low, high)
}

/// `np.median(x)`. NaN if any element is, or for an empty slice.
pub fn median(x: &[f64]) -> f64 {
    if x.is_empty() || x.iter().any(|v| v.is_nan()) {
        return f64::NAN;
    }
    let n = x.len();
    let (low, high) = order_statistics(&mut x.to_vec(), (n - 1) / 2, n / 2);
    if n % 2 == 1 {
        mean(&[low])
    } else {
        mean(&[low, high])
    }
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
    let n = x.len();
    let q = q / 100.0;
    let place = (n - 1) as f64 * q;
    let below = place.floor();
    let t = place - below;
    let (lo, hi) = if place >= (n - 1) as f64 {
        (n - 1, n - 1)
    } else {
        (below as usize, below as usize + 1)
    };
    let (a, b) = order_statistics(&mut x.to_vec(), lo, hi);
    let step = b - a;
    if t >= 0.5 {
        b - step * (1.0 - t)
    } else {
        a + step * t
    }
}

/// `np.cumsum(x)`: the running total.
pub fn cumsum(x: &[f64]) -> Vec<f64> {
    let mut total = 0.0;
    x.iter()
        .map(|&v| {
            total += v;
            total
        })
        .collect()
}

/// The running fold of `x` under `step`, the first element as it is.
fn accumulate(x: &[f64], step: impl Fn(f64, f64) -> f64) -> Vec<f64> {
    let Some((&first, rest)) = x.split_first() else {
        return Vec::new();
    };
    let mut out = Vec::with_capacity(x.len());
    let mut acc = first;
    out.push(acc);
    for &v in rest {
        acc = step(acc, v);
        out.push(acc);
    }
    out
}

/// `np.maximum.accumulate(x)`: the running maximum. NaN from the first NaN on.
pub fn maximum_accumulate(x: &[f64]) -> Vec<f64> {
    accumulate(x, larger)
}

/// `np.minimum.accumulate(x)`: the running minimum. NaN from the first NaN on.
pub fn minimum_accumulate(x: &[f64]) -> Vec<f64> {
    accumulate(x, smaller)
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
    x.map_cheap(|v| {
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
    x.map_pure(fdlibm::ln_strict)
}

/// `np.log1p(x)`: [`fdlibm::ln_1p_strict`] of a value or of each element.
pub fn log1p<X: Elements>(x: X) -> X::Mapped<f64> {
    x.map_pure(fdlibm::ln_1p_strict)
}

/// `np.exp(x)`: [`fdlibm::exp_strict`] of a value or of each element.
pub fn exp<X: Elements>(x: X) -> X::Mapped<f64> {
    x.map_pure(fdlibm::exp_strict)
}

/// `np.expm1(x)`: [`fdlibm::exp_m1_strict`] of a value or of each element.
pub fn expm1<X: Elements>(x: X) -> X::Mapped<f64> {
    x.map_pure(fdlibm::exp_m1_strict)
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

/// `np.corrcoef(a, b)[0, 1]`: the correlation of two series, [`MatD::corrcoef`]'s sum for sum.
///
/// # Panics
/// If the lengths differ.
pub fn corrcoef(a: &[f64], b: &[f64]) -> f64 {
    assert_eq!(a.len(), b.len(), "corrcoef needs series of one length");
    assert!(a.len() > 1, "cov requires at least 2 observations (cols)");
    // `MatD::corrcoef` of the two rows, sum for sum: the sums of a pass run side by side.
    let n = a.len() as f64;
    let (sum_a, sum_b) = a
        .iter()
        .zip(b)
        .fold((0.0, 0.0), |(sa, sb), (&x, &y)| (sa + x, sb + y));
    let (mean_a, mean_b) = (sum_a / n, sum_b / n);
    let (aa, ab, bb) = a
        .iter()
        .zip(b)
        .fold((0.0, 0.0, 0.0), |(aa, ab, bb), (&x, &y)| {
            let (da, db) = (x - mean_a, y - mean_b);
            (aa + da * da, ab + da * db, bb + db * db)
        });
    let denom = n - 1.0;
    (ab / denom) / ((aa / denom).sqrt() * (bb / denom).sqrt())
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

/// A double under `f64::total_cmp`, for a heap of values that are not NaN.
#[derive(Clone, Copy, PartialEq)]
struct Ranked(f64);

impl Eq for Ranked {}

impl PartialOrd for Ranked {
    fn partial_cmp(&self, other: &Self) -> Option<Ordering> {
        Some(self.cmp(other))
    }
}

impl Ord for Ranked {
    fn cmp(&self, other: &Self) -> Ordering {
        self.0.total_cmp(&other.0)
    }
}

/// pandas `x.expanding(min_periods).median()`: the median of `x[..=i]` at each `i`, NaN before
/// `min_periods` elements. Two heaps, so each step costs the logarithm of the history; NaN from
/// the first NaN on, as `np.median` of each prefix.
pub fn expanding_median(x: &[f64], min_periods: usize) -> Vec<f64> {
    let mut lower: BinaryHeap<Ranked> = BinaryHeap::with_capacity(x.len() / 2 + 1);
    let mut upper: BinaryHeap<Reverse<Ranked>> = BinaryHeap::with_capacity(x.len() / 2 + 1);
    let mut has_nan = false;
    x.iter()
        .enumerate()
        .map(|(i, &v)| {
            if v.is_nan() {
                has_nan = true;
            } else if lower.peek().is_none_or(|top| v <= top.0) {
                lower.push(Ranked(v));
            } else {
                upper.push(Reverse(Ranked(v)));
            }
            if lower.len() > upper.len() + 1 {
                if let Some(top) = lower.pop() {
                    upper.push(Reverse(top));
                }
            } else if upper.len() > lower.len() {
                if let Some(Reverse(top)) = upper.pop() {
                    lower.push(top);
                }
            }
            match (lower.peek(), upper.peek()) {
                _ if has_nan || i + 1 < min_periods => f64::NAN,
                (Some(low), Some(Reverse(high))) if lower.len() == upper.len() => {
                    mean(&[low.0, high.0])
                }
                (Some(low), _) => mean(&[low.0]),
                (None, _) => f64::NAN,
            }
        })
        .collect()
}

/// The `k`-th smallest (from 0) distance from `centre` in the ascending `s`, `split` the first
/// position not below `centre`: the distances below it grow toward the start and those from it
/// grow toward the end, so the `k`-th is found by halving, not by walking.
fn kth_distance(s: &[f64], centre: f64, split: usize, k: usize) -> f64 {
    let below = |i: usize| (s[split - 1 - i] - centre).abs();
    let above = |i: usize| (s[split + i] - centre).abs();
    let (n_below, n_above) = (split, s.len() - split);
    // the count taken from `below` among the k + 1 smallest
    let (mut lo, mut hi) = ((k + 1).saturating_sub(n_above), (k + 1).min(n_below));
    while lo < hi {
        let take = (lo + hi) / 2;
        // too few from `below` when the next one there is smaller than the last taken from `above`
        if below(take) < above(k - take) {
            lo = take + 1;
        } else {
            hi = take;
        }
    }
    let from_below = (lo > 0).then(|| below(lo - 1));
    let from_above = (k + 1 > lo).then(|| above(k - lo));
    match (from_below, from_above) {
        (Some(b), Some(a)) => b.max(a),
        (Some(b), None) => b,
        (None, Some(a)) => a,
        (None, None) => f64::NAN,
    }
}

/// [`median_abs_deviation`] (scale 1) of `x[..=i]` at each `i`, NaN before `min_periods`
/// elements. The history is kept in order by insertion and each median distance found by
/// halving, so a step costs one insertion.
pub fn expanding_mad(x: &[f64], min_periods: usize) -> Vec<f64> {
    let mut sorted: Vec<f64> = Vec::with_capacity(x.len());
    let mut has_nan = false;
    x.iter()
        .enumerate()
        .map(|(i, &v)| {
            if v.is_nan() {
                has_nan = true;
            } else {
                let at = sorted.partition_point(|&e| e <= v);
                sorted.insert(at, v);
            }
            if has_nan || i + 1 < min_periods {
                return f64::NAN;
            }
            mad_of_sorted(&sorted)
        })
        .collect()
}

/// The median distance from the median of an ascending slice with no NaN.
fn mad_of_sorted(sorted: &[f64]) -> f64 {
    let n = sorted.len();
    if n == 0 {
        return f64::NAN;
    }
    let centre = median_of_sorted(sorted);
    let split = sorted.partition_point(|&e| e < centre);
    let upper = kth_distance(sorted, centre, split, n / 2);
    if n % 2 == 1 {
        mean(&[upper])
    } else {
        mean(&[kth_distance(sorted, centre, split, n / 2 - 1), upper])
    }
}

/// One statistic of the `window` elements ending at each `i`, read from them in ascending order;
/// NaN while they number fewer than `min_periods` or hold a NaN.
fn rolling(x: &[f64], window: usize, min_periods: usize, read: impl Fn(&[f64]) -> f64) -> Vec<f64> {
    assert!(
        (1..=window).contains(&min_periods),
        "min_periods {min_periods} must be from 1 to the window {window}"
    );
    let mut sorted: Vec<f64> = Vec::with_capacity(window);
    let mut nans = 0_usize;
    x.iter()
        .enumerate()
        .map(|(i, &v)| {
            if let Some(&gone) = i.checked_sub(window).and_then(|at| x.get(at)) {
                if gone.is_nan() {
                    nans -= 1;
                } else {
                    sorted.remove(sorted.partition_point(|e| e.total_cmp(&gone).is_lt()));
                }
            }
            if v.is_nan() {
                nans += 1;
            } else {
                let at = sorted.partition_point(|e| e.total_cmp(&v).is_le());
                sorted.insert(at, v);
            }
            if nans > 0 || (i + 1).min(window) < min_periods {
                f64::NAN
            } else {
                read(&sorted)
            }
        })
        .collect()
}

/// pandas `x.rolling(window, min_periods).median()` on data without NaN: the median of the
/// `window` elements ending at `i`, the element at `i` included, NaN before `min_periods` of
/// them. For the window before each element, read the result one place earlier. A window that
/// holds a NaN reads NaN, as `np.median` of it. The window is kept in order, so a step costs one
/// removal and one insertion.
///
/// # Panics
/// If `min_periods` is 0 or above `window`.
pub fn rolling_median(x: &[f64], window: usize, min_periods: usize) -> Vec<f64> {
    rolling(x, window, min_periods, median_of_sorted)
}

/// [`median_abs_deviation`] (scale 1) of the `window` elements ending at each `i`, the element
/// at `i` included, NaN before `min_periods` of them; the windows of [`rolling_median`].
///
/// # Panics
/// If `min_periods` is 0 or above `window`.
pub fn rolling_mad(x: &[f64], window: usize, min_periods: usize) -> Vec<f64> {
    rolling(x, window, min_periods, mad_of_sorted)
}

/// `scipy.optimize.bisect(f, a, b)`: a root of `f` between `a` and `b`, by halving, with SciPy's
/// default tolerances. `None` if `f(a)` and `f(b)` have the same sign.
pub fn bisect(f: impl FnMut(f64) -> f64, a: f64, b: f64) -> Option<f64> {
    bisect_with(f, a, b, 2e-12, 4.0 * f64::EPSILON, 100)
}

/// `scipy.optimize.bisect(f, a, b, xtol=xtol, rtol=rtol, maxiter=maxiter)`. `None` if `f(a)` and
/// `f(b)` have the same sign, or the halving has not converged in `maxiter` steps. With both
/// tolerances 0 it runs until the midpoint stops moving, the closest double the halving reaches.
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
        let stalled = middle == from;
        if fm * fa >= 0.0 {
            from = middle;
        }
        if fm == 0.0 || width.abs() < xtol + rtol * middle.abs() || stalled {
            return Some(middle);
        }
    }
    None
}

/// `np.packbits(bits)`: eight flags a byte, the first in the high bit, the last byte padded with
/// zeros.
pub fn packbits(bits: &[bool]) -> Vec<u8> {
    packbits_order(bits, BitOrder::Big)
}

/// `np.packbits(bits, bitorder=bitorder)`: eight flags a byte, the first in the high bit
/// (`"big"`) or the low bit (`"little"`), the last byte padded with zeros.
pub fn packbits_order(bits: &[bool], bitorder: impl Into<BitOrder>) -> Vec<u8> {
    // A multiplier that gathers the low bit of each of a word's eight bytes into its top byte,
    // the first byte's in the top bit (`Big`) or in the eighth from the top (`Little`).
    let gather: u64 = match bitorder.into() {
        BitOrder::Big => 0x8040_2010_0804_0201,
        BitOrder::Little => 0x0102_0408_1020_4080,
    };
    let pack = |places: [u8; 8]| (u64::from_le_bytes(places).wrapping_mul(gather) >> 56) as u8;
    let whole = bits.chunks_exact(8);
    let tail = whole.remainder();
    let mut out = Vec::with_capacity(bits.len().div_ceil(8));
    out.extend(whole.map(|chunk| pack(std::array::from_fn(|i| u8::from(chunk[i])))));
    if !tail.is_empty() {
        out.push(pack(std::array::from_fn(|i| {
            u8::from(tail.get(i).copied().unwrap_or(false))
        })));
    }
    out
}

/// The eight flags of every byte, in `bitorder`.
const fn flag_table(bitorder: BitOrder) -> [[bool; 8]; 256] {
    let mut table = [[false; 8]; 256];
    let mut byte = 0;
    while byte < 256 {
        let mut i = 0;
        while i < 8 {
            table[byte][i] = (byte >> bitorder.place(i)) & 1 != 0;
            i += 1;
        }
        byte += 1;
    }
    table
}

static FLAGS_BIG: [[bool; 8]; 256] = flag_table(BitOrder::Big);
static FLAGS_LITTLE: [[bool; 8]; 256] = flag_table(BitOrder::Little);

/// `np.unpackbits(bytes)`: eight flags from each byte, high bit first.
pub fn unpackbits(bytes: &[u8]) -> Vec<bool> {
    unpackbits_order(bytes, BitOrder::Big)
}

/// `np.unpackbits(bytes, bitorder=bitorder)`: eight flags from each byte, high bit first
/// (`"big"`) or low bit first (`"little"`). Low bit first on [`view_u8`] of 64-bit words gives
/// flag `k` from bit `k % 64` of word `k / 64`.
pub fn unpackbits_order(bytes: &[u8], bitorder: impl Into<BitOrder>) -> Vec<bool> {
    let table = match bitorder.into() {
        BitOrder::Big => &FLAGS_BIG,
        BitOrder::Little => &FLAGS_LITTLE,
    };
    let flags: Vec<[bool; 8]> = bytes.iter().map(|&byte| table[usize::from(byte)]).collect();
    flags.into_flattened()
}

/// `np.unpackbits(bytes, count=count)`: the first `count` flags, padded with `false`.
pub fn unpackbits_n(bytes: &[u8], count: usize) -> Vec<bool> {
    let mut bits = unpackbits(bytes);
    bits.resize(count, false);
    bits
}

/// `np.unpackbits(m, axis=1, bitorder=bitorder)`: the flags of each row of a byte matrix, one
/// row of flags for each row of bytes.
pub fn unpackbits_rows<R: AsRef<[u8]>>(
    rows: &[R],
    bitorder: impl Into<BitOrder>,
) -> Vec<Vec<bool>> {
    let bitorder = bitorder.into();
    rows.iter()
        .map(|row| unpackbits_order(row.as_ref(), bitorder))
        .collect()
}

/// An integer whose set bits [`bitwise_count`] counts.
pub trait Bits: Copy + Sync {
    /// The number of set bits.
    fn ones(self) -> u8;
}

macro_rules! bits {
    ($($t:ty),*) => {$(
        impl Bits for $t {
            #[expect(clippy::cast_possible_truncation, reason = "at most 128 bits are set")]
            fn ones(self) -> u8 {
                self.count_ones() as u8
            }
        }
    )*};
}
bits!(u8, u16, u32, u64, u128, usize);

/// `np.bitwise_count(x)`: the number of set bits in each element, a byte as NumPy's `uint8`.
pub fn bitwise_count<T: Bits>(x: &[T]) -> Vec<u8> {
    cheap(x, Bits::ones)
}

/// `np.inf`.
pub const INF: f64 = f64::INFINITY;
/// `np.nan`.
pub const NAN: f64 = f64::NAN;
/// `np.pi`.
pub const PI: f64 = std::f64::consts::PI;
/// `np.e`.
pub const E: f64 = std::f64::consts::E;

/// NumPy's dtype names, for `np::zeros::<np::float32>(n)` and `np::astype::<np::int64>(&x)`.
#[expect(non_camel_case_types, reason = "NumPy's own names")]
mod dtypes {
    /// `np.float32`.
    pub type float32 = f32;
    /// `np.float64`.
    pub type float64 = f64;
    /// `np.int8`.
    pub type int8 = i8;
    /// `np.int16`.
    pub type int16 = i16;
    /// `np.int32`.
    pub type int32 = i32;
    /// `np.int64`.
    pub type int64 = i64;
    /// `np.uint8`.
    pub type uint8 = u8;
    /// `np.uint16`.
    pub type uint16 = u16;
    /// `np.uint32`.
    pub type uint32 = u32;
    /// `np.uint64`.
    pub type uint64 = u64;
}
pub use dtypes::*;

/// A value [`astype`] converts to `T` as NumPy's `astype` does: a float to an integer toward
/// zero, a wider number to a narrower by wrapping or rounding, a number to `bool` as "not zero".
pub trait Cast<T>: Copy {
    /// The value as a `T`.
    fn cast(self) -> T;
}

macro_rules! casts {
    ($($from:ty),*) => {$(
        casts!(@to $from; f64, f32, i8, i16, i32, i64, u8, u16, u32, u64, usize, isize);
        impl Cast<bool> for $from {
            fn cast(self) -> bool {
                self != (0 as $from)
            }
        }
        impl Cast<$from> for bool {
            fn cast(self) -> $from {
                u8::from(self) as $from
            }
        }
    )*};
    (@to $from:ty; $($to:ty),*) => {$(
        impl Cast<$to> for $from {
            fn cast(self) -> $to {
                self as $to
            }
        }
    )*};
}
casts!(f64, f32, i8, i16, i32, i64, u8, u16, u32, u64, usize, isize);

impl Cast<bool> for bool {
    fn cast(self) -> bool {
        self
    }
}

/// `x.astype(T)`: each element as a `T`, `np::astype::<np::float32>(&x)`. A float outside an
/// integer type's range takes the nearest value of the type and NaN takes 0, where NumPy leaves
/// the result to the platform.
pub fn astype<T>(x: &[impl Cast<T>]) -> Vec<T> {
    x.iter().map(|v| v.cast()).collect()
}

/// `np.array(x)`: a copy.
pub fn array<T: Clone>(x: &[T]) -> Vec<T> {
    x.to_vec()
}

/// `np.asarray(x)`: a copy; a slice is already an array, so prefer the slice itself.
pub fn asarray<T: Clone>(x: &[T]) -> Vec<T> {
    x.to_vec()
}

/// `np.zeros(n, dtype=T)`.
pub fn zeros<T: Default + Clone>(n: usize) -> Vec<T> {
    vec![T::default(); n]
}

/// `np.ones(n, dtype=T)`.
pub fn ones<T: Clone>(n: usize) -> Vec<T>
where
    u8: Cast<T>,
{
    vec![1_u8.cast(); n]
}

/// `np.full(n, value)`.
pub fn full<T: Clone>(n: usize, value: T) -> Vec<T> {
    vec![value; n]
}

/// `np.zeros_like(x)`.
pub fn zeros_like<T: Default + Clone>(x: &[T]) -> Vec<T> {
    zeros(x.len())
}

/// `np.ones_like(x)`.
pub fn ones_like<T: Clone>(x: &[T]) -> Vec<T>
where
    u8: Cast<T>,
{
    ones(x.len())
}

/// `np.full_like(x, value)`.
pub fn full_like<T: Clone>(x: &[T], value: T) -> Vec<T> {
    full(x.len(), value)
}

/// `np.arange(stop)`: the positions `0..stop`.
pub fn arange(stop: usize) -> Vec<usize> {
    (0..stop).collect()
}

/// `np.arange(start, stop, step)` of floats: `start + i * step` while short of `stop`.
///
/// # Panics
/// If `step` is zero.
pub fn arange_step(start: f64, stop: f64, step: f64) -> Vec<f64> {
    assert!(step != 0.0, "arange needs a step that is not zero");
    let count = ((stop - start) / step).ceil().max(0.0) as usize;
    // NumPy steps by the difference of its first two values
    let delta = (start + step) - start;
    (0..count).map(|i| start + i as f64 * delta).collect()
}

/// `np.linspace(start, stop, num)`: `num` evenly spaced values, both ends included.
pub fn linspace(start: f64, stop: f64, num: usize) -> Vec<f64> {
    if num < 2 {
        return vec![start; num];
    }
    let step = (stop - start) / (num - 1) as f64;
    let mut out: Vec<f64> = (0..num).map(|i| i as f64 * step + start).collect();
    out[num - 1] = stop;
    out
}

/// `np.isfinite(x)`, of a value or of each element.
pub fn isfinite<X: Elements>(x: X) -> X::Mapped<bool> {
    x.map_cheap(f64::is_finite)
}

/// `np.isnan(x)`, of a value or of each element.
pub fn isnan<X: Elements>(x: X) -> X::Mapped<bool> {
    x.map_cheap(f64::is_nan)
}

/// `np.isinf(x)`, of a value or of each element.
pub fn isinf<X: Elements>(x: X) -> X::Mapped<bool> {
    x.map_cheap(f64::is_infinite)
}

/// `np.sqrt(x)`, of a value or of each element.
pub fn sqrt<X: Elements>(x: X) -> X::Mapped<f64> {
    x.map_cheap(f64::sqrt)
}

/// `np.abs(x)`, of a value or of each element.
pub fn abs<X: Elements>(x: X) -> X::Mapped<f64> {
    x.map_cheap(f64::abs)
}

/// `np.square(x)`, of a value or of each element.
pub fn square<X: Elements>(x: X) -> X::Mapped<f64> {
    x.map_cheap(|v| v * v)
}

/// `np.sign(x)`: -1, 0 or 1, and NaN for NaN; of a value or of each element.
pub fn sign<X: Elements>(x: X) -> X::Mapped<f64> {
    x.map_cheap(sign_of)
}

/// `np.sign(v)` of one value.
fn sign_of(v: f64) -> f64 {
    // without a branch on the sign: the two comparisons as 0 or 1
    let sign = f64::from(u8::from(v > 0.0)) - f64::from(u8::from(v < 0.0));
    if v.is_nan() { v } else { sign }
}

/// `np.maximum(a, b)`: the larger of each pair, NaN if either is. `b` is a slice of `a`'s
/// length or one value.
///
/// # Panics
/// If `b` is a slice of another length.
pub fn maximum(a: &[f64], b: impl Operand<f64>) -> Vec<f64> {
    same_extent(a.len(), b);
    a.iter()
        .enumerate()
        .map(|(i, &v)| larger(v, b.value(i)))
        .collect()
}

/// `np.minimum(a, b)`: the smaller of each pair, NaN if either is.
///
/// # Panics
/// If `b` is a slice of another length.
pub fn minimum(a: &[f64], b: impl Operand<f64>) -> Vec<f64> {
    same_extent(a.len(), b);
    a.iter()
        .enumerate()
        .map(|(i, &v)| smaller(v, b.value(i)))
        .collect()
}

fn same_extent<T>(len: usize, b: impl Operand<T>) {
    if let Some(extent) = b.extent() {
        assert_eq!(extent, len, "the operands differ in length");
    }
}

/// `np.maximum(x, b, out=x)`.
///
/// # Panics
/// If `b` is a slice of another length.
pub fn maximum_inplace(x: &mut [f64], b: impl Operand<f64>) {
    same_extent(x.len(), b);
    for (i, v) in x.iter_mut().enumerate() {
        *v = larger(*v, b.value(i));
    }
}

/// `np.minimum(x, b, out=x)`.
///
/// # Panics
/// If `b` is a slice of another length.
pub fn minimum_inplace(x: &mut [f64], b: impl Operand<f64>) {
    same_extent(x.len(), b);
    for (i, v) in x.iter_mut().enumerate() {
        *v = smaller(*v, b.value(i));
    }
}

/// `np.clip(x, lo, hi, out=x)`.
pub fn clip_inplace(x: &mut [f64], lo: f64, hi: f64) {
    for v in x {
        *v = clipped(*v, lo, hi);
    }
}

/// `x[mask]`, `np.compress(mask, x)`: the elements where `mask` holds.
///
/// # Panics
/// If the lengths differ.
pub fn compress<T: Copy>(mask: &[bool], x: &[T]) -> Vec<T> {
    assert_eq!(mask.len(), x.len(), "the mask is not of the array's length");
    let Some(&first) = x.first() else {
        return Vec::new();
    };
    let mut out = vec![first; count_nonzero(mask)];
    let mut held = 0;
    for (&v, &m) in x.iter().zip(mask) {
        if held == out.len() {
            break;
        }
        out[held] = v;
        held += usize::from(m);
    }
    out
}

/// `x[mask] = v` for one value, `np.putmask(x, mask, v)`: `v` (its element at the same position,
/// when a slice) written wherever `mask` holds.
///
/// # Panics
/// If the lengths differ.
pub fn putmask<T: Copy>(x: &mut [T], mask: &[bool], v: impl Operand<T>) {
    assert_eq!(mask.len(), x.len(), "the mask is not of the array's length");
    same_extent(x.len(), v);
    for (i, slot) in x.iter_mut().enumerate() {
        if mask[i] {
            *slot = v.value(i);
        }
    }
}

/// `x[mask] = values`: the next of `values` written at each position where `mask` holds.
///
/// # Panics
/// If the mask is not of `x`'s length or does not hold at exactly `values.len()` positions.
pub fn place<T: Copy>(x: &mut [T], mask: &[bool], values: &[T]) {
    assert_eq!(mask.len(), x.len(), "the mask is not of the array's length");
    let held = mask.iter().filter(|&&m| m).count();
    assert_eq!(
        held,
        values.len(),
        "the mask holds at {held} positions, not at one for each value"
    );
    let slots = x
        .iter_mut()
        .zip(mask)
        .filter(|&(_, &m)| m)
        .map(|(slot, _)| slot);
    for (slot, &v) in slots.zip(values) {
        *slot = v;
    }
}

/// `x.any()`.
pub fn any(x: &[bool]) -> bool {
    x.contains(&true)
}

/// `x.all()`.
pub fn all(x: &[bool]) -> bool {
    !x.contains(&false)
}

/// `np.count_nonzero(x)`.
pub fn count_nonzero<T: PartialEq + Default>(x: &[T]) -> usize {
    let zero = T::default();
    x.chunks(240)
        .map(|block| {
            usize::from(
                block
                    .iter()
                    .fold(0_u8, |count, v| count + u8::from(*v != zero)),
            )
        })
        .sum()
}

/// `np.append(a, v)`: `a` followed by `v`, one value or a slice.
pub fn append<T: Copy>(a: &[T], v: impl Operand<T>) -> Vec<T> {
    let mut out = a.to_vec();
    out.extend((0..v.extent().unwrap_or(1)).map(|i| v.value(i)));
    out
}

/// `np.hstack([a, b, ...])` of one-dimensional arrays: [`concatenate`].
pub fn hstack<T: Copy>(parts: &[&[T]]) -> Vec<T> {
    parts.concat()
}

/// `np.stack(parts, axis)`: the series as the rows (`axis` 0) or the columns (`axis` 1) of a
/// matrix.
///
/// # Panics
/// If `axis` is not 0 or 1 or the series differ in length.
pub fn stack(parts: &[&[f64]], axis: usize) -> MatD {
    assert!(axis == 0 || axis == 1, "axis must be 0 or 1, got {axis}");
    let n = parts.first().map_or(0, |p| p.len());
    assert!(
        parts.iter().all(|p| p.len() == n),
        "all input arrays must have the same shape"
    );
    if axis == 0 {
        MatD::create(parts.concat(), parts.len(), n)
    } else {
        let columns: Vec<f64> = (0..n)
            .flat_map(|i| parts.iter().map(move |p| p[i]))
            .collect();
        MatD::create(columns, n, parts.len())
    }
}

/// `np.vstack(parts)`: the series as the rows of a matrix.
///
/// # Panics
/// If the series differ in length.
pub fn vstack(parts: &[&[f64]]) -> MatD {
    stack(parts, 0)
}

/// `np.column_stack(parts)`: the series as the columns of a matrix.
///
/// # Panics
/// If the series differ in length.
pub fn column_stack(parts: &[&[f64]]) -> MatD {
    stack(parts, 1)
}

/// `np.expand_dims(x, axis)`, `x[None, :]` (`axis` 0, one row) and `x[:, None]` (`axis` 1, one
/// column).
///
/// # Panics
/// If `axis` is not 0 or 1.
pub fn expand_dims(x: &[f64], axis: usize) -> MatD {
    assert!(axis == 0 || axis == 1, "axis must be 0 or 1, got {axis}");
    if axis == 0 {
        MatD::create(x.to_vec(), 1, x.len())
    } else {
        MatD::create(x.to_vec(), x.len(), 1)
    }
}

/// `math.fsum(x)`: the sum rounded once, as if added exactly. NaN if any element is; an
/// infinity if the sum holds infinities of one sign.
pub fn fsum(x: &[f64]) -> f64 {
    if x.iter().any(|v| !v.is_finite()) {
        return x.iter().filter(|v| !v.is_finite()).sum();
    }
    let mut partials: Vec<f64> = Vec::new();
    for &value in x {
        let (mut v, mut kept) = (value, 0);
        for i in 0..partials.len() {
            let mut p = partials[i];
            if v.abs() < p.abs() {
                std::mem::swap(&mut v, &mut p);
            }
            let hi = v + p;
            let lo = p - (hi - v);
            if lo != 0.0 {
                partials[kept] = lo;
                kept += 1;
            }
            v = hi;
        }
        partials.truncate(kept);
        partials.push(v);
    }
    let Some(mut hi) = partials.pop() else {
        return 0.0;
    };
    let mut lo = 0.0;
    while let Some(p) = partials.pop() {
        let v = hi;
        hi = v + p;
        lo = p - (hi - v);
        if lo != 0.0 {
            break;
        }
    }
    // a half-way case rounds to even on the sign of what is left below it
    if let Some(&below) = partials.last() {
        if (lo < 0.0 && below < 0.0) || (lo > 0.0 && below > 0.0) {
            let twice = lo * 2.0;
            let rounded = hi + twice;
            if twice == rounded - hi {
                hi = rounded;
            }
        }
    }
    hi
}

/// `statistics.fmean(x)`: [`fsum`] over the length. NaN for an empty slice.
pub fn fmean(x: &[f64]) -> f64 {
    fsum(x) / x.len() as f64
}

/// `statistics.quantiles(x, n=n)`: the `n - 1` cut points that divide `x` into `n` groups of
/// equal probability, by Python's default exclusive method.
///
/// # Panics
/// If `n` is zero or `x` has fewer than two elements.
pub fn quantiles(x: &[f64], n: usize) -> Vec<f64> {
    assert!(n >= 1, "n must be at least 1");
    assert!(x.len() >= 2, "must have at least two data points");
    let sorted = sort(x);
    let len = sorted.len();
    (1..n)
        .map(|i| {
            let j = (i * (len + 1) / n).clamp(1, len - 1);
            let delta = (i * (len + 1)) as f64 - (j * n) as f64;
            (sorted[j - 1] * (n as f64 - delta) + sorted[j] * delta) / n as f64
        })
        .collect()
}

/// The `k`-element choices from a slice, in `itertools.combinations` order.
pub struct Combinations<'a, T> {
    items: &'a [T],
    at: Vec<usize>,
    done: bool,
}

impl<T: Clone> Iterator for Combinations<'_, T> {
    type Item = Vec<T>;

    fn next(&mut self) -> Option<Vec<T>> {
        if self.done {
            return None;
        }
        let chosen: Vec<T> = self.at.iter().map(|&i| self.items[i].clone()).collect();
        let (n, k) = (self.items.len(), self.at.len());
        match (0..k).rev().find(|&i| self.at[i] != i + n - k) {
            Some(i) => {
                self.at[i] += 1;
                for j in i + 1..k {
                    self.at[j] = self.at[j - 1] + 1;
                }
            }
            None => self.done = true,
        }
        Some(chosen)
    }
}

/// `itertools.combinations(x, k)`: every choice of `k` elements, in the order of their
/// positions.
pub fn combinations<T: Clone>(x: &[T], k: usize) -> Combinations<'_, T> {
    Combinations {
        items: x,
        at: (0..k).collect(),
        done: k > x.len(),
    }
}

/// A number whose bytes [`tobytes`] writes.
pub trait Bytes: Copy {
    /// The little-endian bytes, appended to `out`.
    fn write_le(self, out: &mut Vec<u8>);
}

macro_rules! bytes {
    ($($t:ty),*) => {$(
        impl Bytes for $t {
            fn write_le(self, out: &mut Vec<u8>) {
                out.extend_from_slice(&self.to_le_bytes());
            }
        }
    )*};
}
bytes!(f64, f32, i8, i16, i32, i64, u8, u16, u32, u64);

/// `x.tobytes()`: the elements' bytes in order, little-endian, as NumPy writes them on the
/// platforms it is built for. Equal arrays give equal keys.
pub fn tobytes<T: Bytes>(x: &[T]) -> Vec<u8> {
    let mut out = Vec::with_capacity(size_of_val(x));
    for &v in x {
        v.write_le(&mut out);
    }
    out
}

/// `x.view(np.uint8)`: [`tobytes`], a copy where NumPy's is a view.
pub fn view_u8<T: Bytes>(x: &[T]) -> Vec<u8> {
    tobytes(x)
}

/// `scipy.optimize.nnls(a, b)`: the `x >= 0` that minimises `‖a·x − b‖`, and that norm. Lawson
/// and Hanson's active-set method over [`MatD::lstsq`], so it agrees with SciPy to the
/// tolerance of a least-squares solve, not to the bit.
///
/// # Panics
/// If `b` is not of `a`'s row count.
pub fn nnls(a: &MatD, b: &[f64]) -> (Vec<f64>, f64) {
    let (m, n) = (a.rows(), a.cols());
    assert_eq!(b.len(), m, "b must have one element for each row of a");
    let residual = |x: &[f64]| -> Vec<f64> {
        (0..m)
            .map(|i| b[i] - (0..n).fold(0.0, |s, j| s + a.at(i, j) * x[j]))
            .collect()
    };
    let column_scale = (0..n)
        .map(|j| (0..m).fold(0.0, |s, i| s + a.at(i, j).abs()))
        .fold(0.0, f64::max);
    let tolerance = 10.0 * f64::EPSILON * column_scale * m.max(n) as f64;
    let target = MatD::create(b.to_vec(), m, 1);
    let mut x = vec![0.0; n];
    let mut passive = vec![false; n];
    for _ in 0..3 * n.max(1) {
        let r = residual(&x);
        let gradient = |j: usize| (0..m).fold(0.0, |s, i| s + a.at(i, j) * r[i]);
        let entering = (0..n)
            .filter(|&j| !passive[j])
            .map(|j| (j, gradient(j)))
            .fold(None, |best: Option<(usize, f64)>, c| match best {
                Some(b) if b.1 >= c.1 => Some(b),
                _ => Some(c),
            });
        let Some((j, steepest)) = entering else {
            break;
        };
        if steepest <= tolerance {
            break;
        }
        passive[j] = true;
        // solve on the passive columns, stepping back to the boundary while any goes negative
        for _ in 0..3 * n.max(1) {
            let columns: Vec<usize> = (0..n).filter(|&k| passive[k]).collect();
            let solved = a.applyIdxCols(&columns).lstsq(&target).0;
            let mut trial = vec![0.0; n];
            for (row, &k) in columns.iter().enumerate() {
                trial[k] = solved.at(row, 0);
            }
            if columns.iter().all(|&k| trial[k] > 0.0) {
                x = trial;
                break;
            }
            let step = columns
                .iter()
                .filter(|&&k| trial[k] <= 0.0)
                .map(|&k| x[k] / (x[k] - trial[k]))
                .fold(f64::INFINITY, f64::min);
            for &k in &columns {
                x[k] += step * (trial[k] - x[k]);
                if x[k] <= tolerance {
                    x[k] = 0.0;
                    passive[k] = false;
                }
            }
        }
    }
    let norm = residual(&x).iter().fold(0.0, |s, v| s + v * v).sqrt();
    (x, norm)
}

/// `np.nanmax(x)`: the largest element that is not NaN. NaN when every element is.
///
/// # Panics
/// On an empty slice.
pub fn nanmax(x: &[f64]) -> f64 {
    assert!(!x.is_empty(), "zero-size array to reduction operation");
    let kept = x.iter().copied().filter(|v| !v.is_nan());
    kept.reduce(larger).unwrap_or(f64::NAN)
}

/// `np.nanmin(x)`: the smallest element that is not NaN. NaN when every element is.
///
/// # Panics
/// On an empty slice.
pub fn nanmin(x: &[f64]) -> f64 {
    assert!(!x.is_empty(), "zero-size array to reduction operation");
    let kept = x.iter().copied().filter(|v| !v.is_nan());
    kept.reduce(smaller).unwrap_or(f64::NAN)
}

/// `np.max(x, initial=initial)`: the largest of `initial` and the elements, so an empty slice
/// gives `initial`. NaN if any of them is.
pub fn max_initial(x: &[f64], initial: f64) -> f64 {
    x.iter().fold(initial, |m, &v| larger(m, v))
}

/// `np.min(x, initial=initial)`: the smallest of `initial` and the elements.
pub fn min_initial(x: &[f64], initial: f64) -> f64 {
    x.iter().fold(initial, |m, &v| smaller(m, v))
}

/// What [`drawdown`] reads off a path in one pass.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Drawdown {
    /// The deepest fall of the path below its running high.
    pub deepest: f64,
    /// The path's last value: the sum of the steps.
    pub total: f64,
    /// How many points sit more than the limit below the running high.
    pub below: usize,
}

/// One pass over the path `np.cumsum(steps)`, with no array made: its deepest fall below its
/// running high (`(np.maximum.accumulate(path) - path).max()`), its last value, and the count of
/// points more than `limit` below the high. The same bits as the NumPy expressions; all zero
/// for no steps.
pub fn drawdown(steps: &[f64], limit: f64) -> Drawdown {
    let mut seen = Drawdown {
        deepest: 0.0,
        total: 0.0,
        below: 0,
    };
    let mut high = 0.0;
    for (i, &step) in steps.iter().enumerate() {
        seen.total += step;
        high = if i == 0 {
            seen.total
        } else {
            larger(high, seen.total)
        };
        let depth = high - seen.total;
        seen.deepest = if i == 0 {
            depth
        } else {
            larger(seen.deepest, depth)
        };
        seen.below += usize::from(depth > limit);
    }
    seen
}

/// `(np.maximum.accumulate(path) - path).max()` for `path = np.cumsum(steps)`: the deepest fall
/// of the running sum below its running high, in one pass with no array made. 0 for no steps.
pub fn max_drawdown(steps: &[f64]) -> f64 {
    drawdown(steps, f64::INFINITY).deepest
}

/// The `count` bits of `words` from bit `at`, low bits first; bit `i` is bit `i % 64` of word
/// `i / 64`.
fn bits_at(words: &[u64], at: usize, count: usize) -> u64 {
    let (word, offset) = (at / 64, at % 64);
    let low = words[word] >> offset;
    let both = match words.get(word + 1) {
        Some(&next) if offset > 0 => low | (next << (64 - offset)),
        _ => low,
    };
    if count == 64 {
        both
    } else {
        both & ((1 << count) - 1)
    }
}

/// ORs the `count` bits of `from` that start at `from_at` into `into` at `into_at`.
fn copy_bits(from: &[u64], from_at: usize, into: &mut [u64], into_at: usize, count: usize) {
    let mut done = 0;
    while done < count {
        let offset = (into_at + done) % 64;
        let take = (count - done).min(64 - offset);
        into[(into_at + done) / 64] |= bits_at(from, from_at + done, take) << offset;
        done += take;
    }
}

/// `np.roll(x[from:], shift)` on packed bits: the `len` bits of `words` (bit `i` is bit `i % 64`
/// of word `i / 64`) with those from `from` on moved `shift` places later, wrapping within
/// `from..len`; the bits before `from` are clear in the result.
///
/// # Panics
/// If `from` is past `len` or `words` is too short for `len` bits.
pub fn roll_bits(words: &[u64], len: usize, from: usize, shift: isize) -> Vec<u64> {
    assert!(from <= len, "the start {from} is past the length {len}");
    assert!(
        words.len() >= len.div_ceil(64),
        "{len} bits need more words"
    );
    let mut out = vec![0_u64; len.div_ceil(64)];
    let span = len - from;
    if span > 0 {
        let later = shift.rem_euclid(span as isize) as usize;
        copy_bits(words, from, &mut out, from + later, span - later);
        copy_bits(words, from + span - later, &mut out, from, later);
    }
    out
}

/// A path walked one step at a time from a start value, with what [`drawdown_from`] reads off
/// it so far. A copy is a snapshot: push to the copy and the original is where it was.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct DrawdownWalk {
    /// The path's current value: the start plus the steps so far.
    pub path: f64,
    /// The highest value so far, the start included.
    pub high: f64,
    /// The deepest fall below the running high so far.
    pub deepest: f64,
    /// How many points, the start included, sit more than the limit below the running high.
    pub below: usize,
    limit: f64,
}

impl DrawdownWalk {
    /// A path at `start` with no step taken, counting points more than `limit` below the high.
    #[must_use]
    pub fn new(start: f64, limit: f64) -> Self {
        // the start's own depth: 0, or NaN for a start that is not finite, as NumPy's
        let high = start;
        let depth = high - start;
        Self {
            path: start,
            high: start,
            deepest: depth,
            below: usize::from(depth > limit),
            limit,
        }
    }

    /// Takes one step.
    pub fn push(&mut self, step: f64) {
        self.path += step;
        self.high = larger(self.high, self.path);
        let depth = self.high - self.path;
        self.deepest = larger(self.deepest, depth);
        self.below += usize::from(depth > self.limit);
    }

    /// The walk so far as [`drawdown`] reports one.
    #[must_use]
    pub fn summary(&self) -> Drawdown {
        Drawdown {
            deepest: self.deepest,
            total: self.path,
            below: self.below,
        }
    }
}

/// [`drawdown`] of a path that starts at `start` before its first step, the steps from any
/// iterator: the NumPy expressions on `c = np.cumsum(np.concatenate(([start], steps)))`, so a
/// first step down is already a fall. One pass, no array made.
pub fn drawdown_from(steps: impl IntoIterator<Item = f64>, start: f64, limit: f64) -> Drawdown {
    let mut walk = DrawdownWalk::new(start, limit);
    for step in steps {
        walk.push(step);
    }
    walk.summary()
}

#[cfg(test)]
mod tests {
    use super::*;

    /// The AVX2 block kernel gives the scalar kernel's bits, alone and under the pairwise split,
    /// on random blocks of every length to 300 whose magnitudes differ enough that any change of
    /// order would show, some holding an infinity or a NaN. Where a NaN meets a NaN of the other
    /// sign, Rust leaves the sign of the result open, so there only the NaN is compared.
    #[cfg(target_arch = "x86_64")]
    #[test]
    fn the_avx2_kernel_is_the_scalar_one_to_the_bit() {
        if !has_avx2() {
            return;
        }
        let same = |wide: f64, scalar: f64, mixed: bool| {
            if mixed {
                wide.is_nan() && scalar.is_nan()
            } else {
                wide.to_bits() == scalar.to_bits()
            }
        };
        let mut rng = crate::NumPyRng::new(20_261_211);
        let specials = [f64::NAN, -f64::NAN, f64::INFINITY, f64::NEG_INFINITY];
        for n in 0..=300 {
            for trial in 0..20 {
                let mut a: Vec<f64> = (0..n)
                    .map(|_| match rng.integers(0, 16) {
                        0 => -0.0,
                        scale => rng.randn() * 10f64.powi(scale as i32 - 8),
                    })
                    .collect();
                let pair = match trial {
                    12..=15 => Some((trial - 12, trial - 12)),
                    16 => Some((2, 3)),
                    17.. => Some((0, 1)),
                    _ => None,
                };
                let mixed = trial >= 17 && n >= 2;
                if let Some((p, q)) = pair.filter(|_| n >= 2) {
                    let at = |rng: &mut crate::NumPyRng| rng.integers(0, n as i64) as usize;
                    let (i, j) = (at(&mut rng), at(&mut rng));
                    (a[i], a[j]) = (specials[p], specials[q]);
                }
                let scalar = pairwise_with(&a, block_scalar);
                assert!(same(pairwise(&a), scalar, mixed), "{n} values");
                let wide = pairwise_with(&a, |block| {
                    // SAFETY: the processor has AVX2
                    unsafe { block_avx2(block) }
                });
                assert!(same(wide, scalar, mixed), "{n} values");
                if n <= 128 {
                    // SAFETY: the processor has AVX2
                    let block = unsafe { block_avx2(&a) };
                    assert!(same(block, block_scalar(&a), mixed), "a block of {n}");
                }
            }
        }
    }
}
