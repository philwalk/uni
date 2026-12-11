//! The snake_case aliases of [`Mat`]'s and [`MatD`]'s camelCase methods in `mat`, for a reader
//! coming from NumPy or pandas. Each forwards to the method it names.

use std::ops::Range;

use crate::udata::Mat;
use crate::udata::MatD;

/// snake_case aliases of the camelCase methods, for a reader coming from NumPy or pandas.
impl MatD {
    /// Alias for [`Self::fromArray2`].
    #[must_use]
    pub fn from_array2(a: &ndarray::Array2<f64>) -> Self {
        Self::fromArray2(a)
    }

    /// Alias for [`Self::eyeK`].
    #[must_use]
    pub fn eye_k(n: usize, k: i64) -> Self {
        Self::eyeK(n, k)
    }

    /// Alias for [`Self::zerosLike`].
    #[must_use]
    pub fn zeros_like(m: &Self) -> Self {
        Self::zerosLike(m)
    }

    /// Alias for [`Self::onesLike`].
    #[must_use]
    pub fn ones_like(m: &Self) -> Self {
        Self::onesLike(m)
    }

    /// Alias for [`Self::fullLike`].
    #[must_use]
    pub fn full_like(m: &Self, value: f64) -> Self {
        Self::fullLike(m, value)
    }

    /// Alias for [`Self::sumSequential`].
    #[must_use]
    pub fn sum_sequential(&self) -> f64 {
        self.sumSequential()
    }

    /// Alias for [`Self::sumParallel`].
    #[must_use]
    pub fn sum_parallel(&self) -> f64 {
        self.sumParallel()
    }
}

/// snake_case aliases of the camelCase methods, for a reader coming from NumPy or pandas.
impl<T: Clone> Mat<T> {
    /// Alias for [`Self::isEmpty`].
    pub fn is_empty(&self) -> bool {
        self.isEmpty()
    }

    /// Alias for [`Self::isContiguous`].
    pub fn is_contiguous(&self) -> bool {
        self.isContiguous()
    }

    /// Alias for [`Self::isStandardContiguous`].
    pub fn is_standard_contiguous(&self) -> bool {
        self.isStandardContiguous()
    }

    /// Alias for [`Self::atFlat`].
    pub fn at_flat(&self, i: usize) -> T {
        self.atFlat(i)
    }

    /// Alias for [`Self::toArray`].
    pub fn to_array(&self) -> Vec<T> {
        self.toArray()
    }

    /// Alias for [`Self::matCopy`].
    pub fn mat_copy(&self) -> Self {
        self.matCopy()
    }

    /// Alias for [`Self::broadcastTo`].
    pub fn broadcast_to(&self, target_rows: usize, target_cols: usize) -> Self {
        self.broadcastTo(target_rows, target_cols)
    }

    /// Alias for [`Self::applyRowsCols`].
    pub fn apply_rows_cols(&self, rows: Range<usize>, cols: Range<usize>) -> Self {
        self.applyRowsCols(rows, cols)
    }

    /// Alias for [`Self::applyRowsAll`].
    pub fn apply_rows_all(&self, rows: Range<usize>) -> Self {
        self.applyRowsAll(rows)
    }

    /// Alias for [`Self::applyAllCols`].
    pub fn apply_all_cols(&self, cols: Range<usize>) -> Self {
        self.applyAllCols(cols)
    }

    /// Alias for [`Self::applyAllCol`].
    pub fn apply_all_col(&self, col: usize) -> Self {
        self.applyAllCol(col)
    }

    /// Alias for [`Self::applyRowAll`].
    pub fn apply_row_all(&self, row: usize) -> Self {
        self.applyRowAll(row)
    }

    /// Alias for [`Self::applyRowsCol`].
    pub fn apply_rows_col(&self, rows: Range<usize>, col: usize) -> Self {
        self.applyRowsCol(rows, col)
    }

    /// Alias for [`Self::applyRowCols`].
    pub fn apply_row_cols(&self, row: usize, cols: Range<usize>) -> Self {
        self.applyRowCols(row, cols)
    }

    /// Alias for [`Self::applyRowsIdx`].
    pub fn apply_rows_idx(&self, row_indices: &[usize]) -> Self {
        self.applyRowsIdx(row_indices)
    }

    /// Alias for [`Self::applyIdxCols`].
    pub fn apply_idx_cols(&self, col_indices: &[usize]) -> Self {
        self.applyIdxCols(col_indices)
    }

    /// Alias for [`Self::applyIdxIdx`].
    pub fn apply_idx_idx(&self, row_indices: &[usize], col_indices: &[usize]) -> Self {
        self.applyIdxIdx(row_indices, col_indices)
    }

    /// Alias for [`Self::toArray`]: NumPy's `m.tolist()`, flattened.
    pub fn tolist(&self) -> Vec<T> {
        self.toArray()
    }
}
