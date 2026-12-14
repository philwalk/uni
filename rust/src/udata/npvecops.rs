//! NumPy's functions as methods of a matrix or vector — the port of Scala's `uni.data.NpVecOps`.
//!
//! Each method is [`np`]'s own function on the elements in row order, so the result is `np`'s to
//! the bit. A receiver whose buffer holds exactly its elements is read in place; a view or a
//! transpose is copied once. A result takes the receiver's type and shape: a [`MatD`] gives a
//! `MatD` of its shape, a [`CVecD`] a `CVecD`, an [`RVecD`] an `RVecD`. Functions that order or
//! accumulate need a vector (one row or one column) and panic on any other shape, where Scala's
//! `require` throws. No receiver is modified.
//!
//! Optional Python arguments take `np`'s spelling: `rankdata()` and `rankdata_by(method)`,
//! `median_abs_deviation(scale)` (1 for SciPy's default, [`np::NORMAL_SCALE`] for `"normal"`),
//! `searchsorted(x, side)`, `nan_to_num(nan, posinf, neginf)`. Positions come back, and indices go
//! in, as exact integers in a vector of doubles, as [`MatD::argsort`] gives them; a mask is a
//! [`MatBool`]. On a vector `nan_to_num`, `maximum_accumulate()` and `minimum_accumulate()` shadow
//! `MatD`'s methods of those names, so a vector's result keeps its type; the axis forms are a
//! matrix's.

use std::borrow::Cow;

use crate::np;
use crate::np::Elements;
use crate::np::RankMethod;
use crate::np::Side;
use crate::udata::CVecD;
use crate::udata::MatBool;
use crate::udata::MatD;
use crate::udata::RVecD;

/// The elements in row order: the buffer itself when it holds exactly them, else a copy.
fn elements(m: &MatD) -> Cow<'_, [f64]> {
    m.row_major()
}

/// The elements of a vector in order.
///
/// # Panics
/// If `m` is neither one row nor one column.
fn line<'a>(m: &'a MatD, name: &str) -> Cow<'a, [f64]> {
    assert!(
        m.rows() == 1 || m.cols() == 1,
        "{name} needs a vector, not {}x{}",
        m.rows(),
        m.cols()
    );
    m.row_major()
}

/// Indices held as exact integers, read in row order, as positions.
///
/// # Panics
/// On an index that is negative or not a whole number.
fn places(indices: &MatD) -> Vec<usize> {
    elements(indices)
        .iter()
        .map(|&i| {
            assert!(
                i >= 0.0 && i.fract() == 0.0,
                "an index must be a whole number from 0, got {i}"
            );
            i as usize
        })
        .collect()
}

/// Positions as exact integers in doubles.
fn positions(at: Vec<usize>) -> Vec<f64> {
    at.into_iter().map(|i| i as f64).collect()
}

/// What the methods need of a receiver: its matrix, and a result in its own type.
trait Receiver {
    /// The receiver as a matrix.
    fn mat(&self) -> &MatD;
    /// `out` in the receiver's type: of the receiver's shape for a matrix, of `out`'s length
    /// along the one dimension for a vector.
    fn shaped(&self, out: Vec<f64>) -> Self;
}

impl Receiver for MatD {
    fn mat(&self) -> &MatD {
        self
    }
    fn shaped(&self, out: Vec<f64>) -> Self {
        Self::create(out, self.rows(), self.cols())
    }
}

impl Receiver for CVecD {
    fn mat(&self) -> &MatD {
        self.asMat()
    }
    fn shaped(&self, out: Vec<f64>) -> Self {
        let n = out.len();
        Self::fromMat(MatD::create(out, n, 1))
    }
}

impl Receiver for RVecD {
    fn mat(&self) -> &MatD {
        self.asMat()
    }
    fn shaped(&self, out: Vec<f64>) -> Self {
        let n = out.len();
        Self::fromMat(MatD::create(out, 1, n))
    }
}

/// The methods of any receiver, a matrix or a vector.
macro_rules! np_methods {
    ($($receiver:ty),*) => {$(
        impl $receiver {
            /// `np.log1p(m)`: [`np::log1p`] of each element.
            #[must_use]
            pub fn log1p(&self) -> Self {
                self.shaped(np::log1p(&*elements(self.mat())))
            }

            /// `np.expm1(m)`: [`np::expm1`] of each element.
            #[must_use]
            pub fn expm1(&self) -> Self {
                self.shaped(np::expm1(&*elements(self.mat())))
            }

            /// `np.square(m)`: each element times itself.
            #[must_use]
            pub fn square(&self) -> Self {
                self.shaped(np::square(&*elements(self.mat())))
            }

            /// `np.nansum(m)`: the sum of the elements that are not NaN, in NumPy's pairwise
            /// order.
            #[must_use]
            pub fn nansum(&self) -> f64 {
                np::nansum(&elements(self.mat()))
            }

            /// `np.nanmean(m)`: the mean of the elements that are not NaN.
            #[must_use]
            pub fn nanmean(&self) -> f64 {
                np::nanmean(&elements(self.mat()))
            }

            /// `np.nanvar(m)`: the population variance of the elements that are not NaN.
            #[must_use]
            pub fn nanvar(&self) -> f64 {
                np::nanvar(&elements(self.mat()))
            }

            /// `np.nanvar(m, ddof=ddof)`.
            #[must_use]
            pub fn nanvar_ddof(&self, ddof: usize) -> f64 {
                np::nanvar_ddof(&elements(self.mat()), ddof)
            }

            /// `np.nanstd(m)`: the population standard deviation of the elements that are not
            /// NaN.
            #[must_use]
            pub fn nanstd(&self) -> f64 {
                np::nanstd(&elements(self.mat()))
            }

            /// `np.nanstd(m, ddof=ddof)`.
            #[must_use]
            pub fn nanstd_ddof(&self, ddof: usize) -> f64 {
                np::nanstd_ddof(&elements(self.mat()), ddof)
            }

            /// `np.nanmax(m)`: the largest element that is not NaN.
            ///
            /// # Panics
            /// If there are no elements.
            #[must_use]
            pub fn nanmax(&self) -> f64 {
                np::nanmax(&elements(self.mat()))
            }

            /// `np.nanmin(m)`: the smallest element that is not NaN.
            ///
            /// # Panics
            /// If there are no elements.
            #[must_use]
            pub fn nanmin(&self) -> f64 {
                np::nanmin(&elements(self.mat()))
            }

            /// `math.fsum(m)`: the sum correctly rounded.
            #[must_use]
            pub fn fsum(&self) -> f64 {
                np::fsum(&elements(self.mat()))
            }

            /// `statistics.fmean(m)`.
            #[must_use]
            pub fn fmean(&self) -> f64 {
                np::fmean(&elements(self.mat()))
            }

            /// `np.count_nonzero(m)`. NaN counts.
            #[must_use]
            pub fn count_nonzero(&self) -> usize {
                np::count_nonzero(&*elements(self.mat()))
            }

            /// `scipy.stats.median_abs_deviation(m, scale=scale)`: 1 for SciPy's default,
            /// [`np::NORMAL_SCALE`] for `"normal"`.
            #[must_use]
            pub fn median_abs_deviation(&self, scale: f64) -> f64 {
                np::median_abs_deviation(&elements(self.mat()), scale)
            }

            /// `scipy.stats.spearmanr(m, other).statistic`, the two read in row order.
            ///
            /// # Panics
            /// If the two differ in size.
            #[must_use]
            pub fn spearmanr(&self, other: &MatD) -> f64 {
                np::spearmanr(&elements(self.mat()), &elements(other))
            }

            /// `scipy.stats.rankdata(v)`: average ranks.
            ///
            /// # Panics
            /// If this is not a vector.
            #[must_use]
            pub fn rankdata(&self) -> Self {
                self.shaped(np::rankdata(&line(self.mat(), "rankdata")))
            }

            /// `scipy.stats.rankdata(v, method=method)`.
            ///
            /// # Panics
            /// If this is not a vector.
            #[must_use]
            pub fn rankdata_by(&self, method: impl Into<RankMethod>) -> Self {
                self.shaped(np::rankdata_by(&line(self.mat(), "rankdata"), method))
            }

            /// `np.interp(m, xp, fp)`: the line through the points (`xp`, `fp`), two vectors,
            /// read at each element.
            ///
            /// # Panics
            /// If `xp` or `fp` is not a vector, `xp` is empty, or the two differ in length.
            #[must_use]
            pub fn interp(&self, xp: &MatD, fp: &MatD) -> Self {
                let (xp, fp) = (line(xp, "interp"), line(fp, "interp"));
                self.shaped(np::interp(&*elements(self.mat()), &xp, &fp))
            }

            /// [`np::rolling_median`]: the median of each trailing `window`, NaN before
            /// `min_periods` elements are behind.
            ///
            /// # Panics
            /// If this is not a vector, or `min_periods` is 0 or above `window`.
            #[must_use]
            pub fn rolling_median(&self, window: usize, min_periods: usize) -> Self {
                let x = line(self.mat(), "rolling_median");
                self.shaped(np::rolling_median(&x, window, min_periods))
            }

            /// [`np::rolling_mad`]: the median absolute deviation of each trailing `window`.
            ///
            /// # Panics
            /// If this is not a vector, or `min_periods` is 0 or above `window`.
            #[must_use]
            pub fn rolling_mad(&self, window: usize, min_periods: usize) -> Self {
                let x = line(self.mat(), "rolling_mad");
                self.shaped(np::rolling_mad(&x, window, min_periods))
            }

            /// [`np::expanding_median`]: the median of the elements so far.
            ///
            /// # Panics
            /// If this is not a vector.
            #[must_use]
            pub fn expanding_median(&self, min_periods: usize) -> Self {
                let x = line(self.mat(), "expanding_median");
                self.shaped(np::expanding_median(&x, min_periods))
            }

            /// [`np::expanding_mad`]: the median absolute deviation of the elements so far.
            ///
            /// # Panics
            /// If this is not a vector.
            #[must_use]
            pub fn expanding_mad(&self, min_periods: usize) -> Self {
                let x = line(self.mat(), "expanding_mad");
                self.shaped(np::expanding_mad(&x, min_periods))
            }
        }
    )*};
}

np_methods!(MatD, CVecD, RVecD);

/// The methods of a vector alone: positions, and elements taken, kept and dropped.
macro_rules! np_vector_methods {
    ($($receiver:ty),*) => {$(
        impl $receiver {
            /// `np.searchsorted(v, x, side)`: where `x` goes in the ascending `v`, before equal
            /// values for `"left"`, after them for `"right"`. `x` is one value, giving a position,
            /// or a slice of them, giving a `Vec` of positions, as [`np::searchsorted`] takes it.
            #[must_use]
            pub fn searchsorted<X: Elements>(&self, x: X, side: impl Into<Side>) -> X::Mapped<usize> {
                np::searchsorted(&elements(self.mat()), x, side)
            }

            /// `np.nan_to_num(v, nan=nan, posinf=posinf, neginf=neginf)`: [`np::nan_to_num_with`]
            /// of each element, as [`MatD::nan_to_num`] gives it, in the vector's own type.
            /// NumPy's defaults are `(0.0, f64::MAX, f64::MIN)`.
            #[must_use]
            pub fn nan_to_num(&self, nan: f64, posinf: f64, neginf: f64) -> Self {
                self.shaped(np::nan_to_num_with(&*elements(self.mat()), nan, posinf, neginf))
            }

            /// `np.maximum.accumulate(v)`: the running maximum, NaN from the first NaN on. On a
            /// vector this takes the place of [`MatD::maximum_accumulate`]'s axis form.
            #[must_use]
            pub fn maximum_accumulate(&self) -> Self {
                self.shaped(np::maximum_accumulate(&elements(self.mat())))
            }

            /// `np.minimum.accumulate(v)`: the running minimum, NaN from the first NaN on. On a
            /// vector this takes the place of [`MatD::minimum_accumulate`]'s axis form.
            #[must_use]
            pub fn minimum_accumulate(&self) -> Self {
                self.shaped(np::minimum_accumulate(&elements(self.mat())))
            }

            /// `np.nonzero(v)[0]`: the positions of the elements that are not zero. NaN counts.
            #[must_use]
            pub fn nonzero(&self) -> Self {
                self.shaped(positions(np::nonzero(&*elements(self.mat()))))
            }

            /// The positions that sort `v` descending, equal values in order of appearance, NaN
            /// last: [`np::argsort_desc`].
            #[must_use]
            pub fn argsort_desc(&self) -> Self {
                self.shaped(positions(np::argsort_desc(&elements(self.mat()))))
            }

            /// `np.take(v, indices)`: the elements at `indices`, read in row order.
            ///
            /// # Panics
            /// On an index that is negative, not a whole number or past the end.
            #[must_use]
            pub fn take(&self, indices: &MatD) -> Self {
                self.shaped(np::take(&*elements(self.mat()), &places(indices)))
            }

            /// `v[mask]`, `np.compress(mask, v)`: the elements where `mask`, read in row order,
            /// holds.
            ///
            /// # Panics
            /// If `mask` is not of `v`'s size.
            #[must_use]
            pub fn compress(&self, mask: &MatBool) -> Self {
                self.shaped(np::compress(mask.flags(), &*elements(self.mat())))
            }

            /// `np.delete(v, indices)`: `v` without the elements at `indices`.
            ///
            /// # Panics
            /// On an index that is negative, not a whole number or past the end.
            #[must_use]
            pub fn delete(&self, indices: &MatD) -> Self {
                self.shaped(np::delete(&*elements(self.mat()), &places(indices)))
            }
        }
    )*};
}

np_vector_methods!(CVecD, RVecD);
