//! NumPy's `out=`: a result written into a slice the caller keeps, and no array made.
//! `abs_into(&x, &mut out)` writes into a second slice of the operand's length;
//! `abs_inplace(&mut x)` writes into the operand itself, NumPy's `out=x`, which a shared borrow of
//! the operand cannot alias. Each element is the returning form's to the bit.

use rayon::prelude::*;

use super::Operand;
use super::PARALLEL_CHUNK;
use super::PARALLEL_FROM;
use super::PARALLEL_FROM_CHEAP;
use super::clipped;
use super::larger;
use super::same_extent;
use super::share;
use super::sign_of;
use super::smaller;
use super::wide;
use crate::fdlibm;

/// Refuses an `out` that is not of the operand's length `n`.
fn same_length(out: &[f64], n: usize) {
    assert_eq!(
        out.len(),
        n,
        "out holds {} elements, not the operand's {n}",
        out.len()
    );
}

/// `out` filled with `f` of each element of `x`, for an `f` of a few instructions: a long slice
/// across cores from the length the returning forms take.
fn fill_cheap(x: &[f64], out: &mut [f64], f: impl Fn(f64) -> f64 + Sync + Send) {
    same_length(out, x.len());
    if x.len() < PARALLEL_FROM_CHEAP {
        wide(|| {
            for (slot, &v) in out.iter_mut().zip(x) {
                *slot = f(v);
            }
        });
    } else {
        out.par_iter_mut()
            .zip(x.par_iter())
            .with_min_len(share(x.len()))
            .for_each(|(slot, &v)| *slot = f(v));
    }
}

/// As `fill_cheap`, for an `f` of many instructions: across cores from a shorter slice.
fn fill_pure(x: &[f64], out: &mut [f64], f: impl Fn(f64) -> f64 + Sync + Send) {
    same_length(out, x.len());
    if x.len() < PARALLEL_FROM {
        for (slot, &v) in out.iter_mut().zip(x) {
            *slot = f(v);
        }
    } else {
        out.par_iter_mut()
            .zip(x.par_iter())
            .with_min_len(PARALLEL_CHUNK)
            .for_each(|(slot, &v)| *slot = f(v));
    }
}

/// Each element of `x` replaced by `f` of it, for an `f` of a few instructions.
fn update_cheap(x: &mut [f64], f: impl Fn(f64) -> f64 + Sync + Send) {
    let n = x.len();
    if n < PARALLEL_FROM_CHEAP {
        wide(|| {
            for v in x.iter_mut() {
                *v = f(*v);
            }
        });
    } else {
        x.par_iter_mut()
            .with_min_len(share(n))
            .for_each(|v| *v = f(*v));
    }
}

/// As `update_cheap`, for an `f` of many instructions.
fn update_pure(x: &mut [f64], f: impl Fn(f64) -> f64 + Sync + Send) {
    if x.len() < PARALLEL_FROM {
        for v in x.iter_mut() {
            *v = f(*v);
        }
    } else {
        x.par_iter_mut()
            .with_min_len(PARALLEL_CHUNK)
            .for_each(|v| *v = f(*v));
    }
}

/// `np.abs(x, out=out)`: written into `out`; no array is made.
///
/// # Panics
/// If `out` is not of `x`'s length.
pub fn abs_into(x: &[f64], out: &mut [f64]) {
    fill_cheap(x, out, f64::abs);
}

/// `np.square(x, out=out)`: written into `out`; no array is made.
///
/// # Panics
/// If `out` is not of `x`'s length.
pub fn square_into(x: &[f64], out: &mut [f64]) {
    fill_cheap(x, out, |v| v * v);
}

/// `np.sqrt(x, out=out)`: written into `out`; no array is made.
///
/// # Panics
/// If `out` is not of `x`'s length.
pub fn sqrt_into(x: &[f64], out: &mut [f64]) {
    fill_cheap(x, out, f64::sqrt);
}

/// `np.sign(x, out=out)`: written into `out`; no array is made.
///
/// # Panics
/// If `out` is not of `x`'s length.
pub fn sign_into(x: &[f64], out: &mut [f64]) {
    fill_cheap(x, out, sign_of);
}

/// `np.exp(x, out=out)`: [`fdlibm::exp_strict`], written into `out`; no array is made.
///
/// # Panics
/// If `out` is not of `x`'s length.
pub fn exp_into(x: &[f64], out: &mut [f64]) {
    fill_pure(x, out, fdlibm::exp_strict);
}

/// `np.log(x, out=out)`: [`fdlibm::ln_strict`], written into `out`; no array is made.
///
/// # Panics
/// If `out` is not of `x`'s length.
pub fn log_into(x: &[f64], out: &mut [f64]) {
    fill_pure(x, out, fdlibm::ln_strict);
}

/// `np.log1p(x, out=out)`: [`fdlibm::ln_1p_strict`], written into `out`; no array is made.
///
/// # Panics
/// If `out` is not of `x`'s length.
pub fn log1p_into(x: &[f64], out: &mut [f64]) {
    fill_pure(x, out, fdlibm::ln_1p_strict);
}

/// `np.expm1(x, out=out)`: [`fdlibm::exp_m1_strict`], written into `out`; no array is made.
///
/// # Panics
/// If `out` is not of `x`'s length.
pub fn expm1_into(x: &[f64], out: &mut [f64]) {
    fill_pure(x, out, fdlibm::exp_m1_strict);
}

/// `np.clip(x, lo, hi, out=out)`: written into `out`; no array is made. NaN stays NaN.
///
/// # Panics
/// If `out` is not of `x`'s length.
pub fn clip_into(x: &[f64], lo: f64, hi: f64, out: &mut [f64]) {
    fill_cheap(x, out, |v| clipped(v, lo, hi));
}

/// `np.maximum(a, b, out=out)`: written into `out`; no array is made. `b` is a slice of `a`'s
/// length or one value.
///
/// # Panics
/// If `b` is a slice of another length, or `out` is not of `a`'s length.
pub fn maximum_into(a: &[f64], b: impl Operand<f64>, out: &mut [f64]) {
    same_extent(a.len(), b);
    same_length(out, a.len());
    for (i, (slot, &v)) in out.iter_mut().zip(a).enumerate() {
        *slot = larger(v, b.value(i));
    }
}

/// `np.minimum(a, b, out=out)`: written into `out`; no array is made. `b` is a slice of `a`'s
/// length or one value.
///
/// # Panics
/// If `b` is a slice of another length, or `out` is not of `a`'s length.
pub fn minimum_into(a: &[f64], b: impl Operand<f64>, out: &mut [f64]) {
    same_extent(a.len(), b);
    same_length(out, a.len());
    for (i, (slot, &v)) in out.iter_mut().zip(a).enumerate() {
        *slot = smaller(v, b.value(i));
    }
}

/// `np.abs(x, out=x)`.
pub fn abs_inplace(x: &mut [f64]) {
    update_cheap(x, f64::abs);
}

/// `np.square(x, out=x)`.
pub fn square_inplace(x: &mut [f64]) {
    update_cheap(x, |v| v * v);
}

/// `np.sqrt(x, out=x)`.
pub fn sqrt_inplace(x: &mut [f64]) {
    update_cheap(x, f64::sqrt);
}

/// `np.sign(x, out=x)`.
pub fn sign_inplace(x: &mut [f64]) {
    update_cheap(x, sign_of);
}

/// `np.exp(x, out=x)`.
pub fn exp_inplace(x: &mut [f64]) {
    update_pure(x, fdlibm::exp_strict);
}

/// `np.log(x, out=x)`.
pub fn log_inplace(x: &mut [f64]) {
    update_pure(x, fdlibm::ln_strict);
}

/// `np.log1p(x, out=x)`.
pub fn log1p_inplace(x: &mut [f64]) {
    update_pure(x, fdlibm::ln_1p_strict);
}

/// `np.expm1(x, out=x)`.
pub fn expm1_inplace(x: &mut [f64]) {
    update_pure(x, fdlibm::exp_m1_strict);
}
