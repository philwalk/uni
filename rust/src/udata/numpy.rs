//! NumPy's and pandas' spellings on [`MatD`]: `take_along_axis`, and a snake_case alias for each
//! method whose Scala-mirroring name is camelCase.

#![allow(
    clippy::cast_possible_truncation,
    clippy::cast_sign_loss,
    reason = "positions held as exact f64, as `argsort` returns them"
)]

use crate::np;
use crate::udata::MatD;

impl MatD {
    /// `np.take_along_axis(m, indices, axis)`: the elements `indices` names along `axis`, one for
    /// each cell of `indices` — `m[indices[i, j], j]` for axis 0, `m[i, indices[i, j]]` for
    /// axis 1. `indices` holds exact integers, as [`MatD::argsort`] returns them.
    ///
    /// # Panics
    /// If `axis` is not 0 or 1, `indices` does not match the other dimension, or an index is
    /// past the end.
    #[must_use]
    pub fn take_along_axis(&self, indices: &Self, axis: usize) -> Self {
        assert!(axis == 0 || axis == 1, "axis must be 0 or 1, got {axis}");
        let (rows, cols) = (indices.rows(), indices.cols());
        if axis == 0 {
            assert_eq!(cols, self.cols(), "indices must have the matrix's columns");
        } else {
            assert_eq!(rows, self.rows(), "indices must have the matrix's rows");
        }
        let mut out = Vec::with_capacity(rows * cols);
        for i in 0..rows {
            for j in 0..cols {
                let at = indices.at(i, j) as usize;
                out.push(if axis == 0 {
                    self.at(at, j)
                } else {
                    self.at(i, at)
                });
            }
        }
        Self::create(out, rows, cols)
    }

    /// One lane along `axis`: column `k` for axis 0, row `k` for axis 1.
    fn lane(&self, axis: usize, k: usize) -> Vec<f64> {
        if axis == 0 {
            (0..self.rows()).map(|i| self.at(i, k)).collect()
        } else {
            (0..self.cols()).map(|j| self.at(k, j)).collect()
        }
    }

    /// `f` of every lane along `axis`, the results laid along the same axis.
    fn along(&self, axis: usize, f: impl Fn(&[f64]) -> Vec<f64>) -> Self {
        assert!(axis == 0 || axis == 1, "axis must be 0 or 1, got {axis}");
        let lanes = if axis == 0 { self.cols() } else { self.rows() };
        let mapped: Vec<Vec<f64>> = (0..lanes).map(|k| f(&self.lane(axis, k))).collect();
        let length = mapped.first().map_or(0, Vec::len);
        if axis == 0 {
            let cells = (0..length).flat_map(|i| mapped.iter().map(move |lane| lane[i]));
            Self::create(cells.collect(), length, lanes)
        } else {
            Self::create(mapped.concat(), lanes, length)
        }
    }

    /// `np.maximum.accumulate(m, axis)`: [`np::maximum_accumulate`] down each column (axis 0) or
    /// along each row (axis 1).
    ///
    /// # Panics
    /// If `axis` is not 0 or 1.
    #[must_use]
    pub fn maximum_accumulate(&self, axis: usize) -> Self {
        self.along(axis, np::maximum_accumulate)
    }

    /// `np.minimum.accumulate(m, axis)`.
    ///
    /// # Panics
    /// If `axis` is not 0 or 1.
    #[must_use]
    pub fn minimum_accumulate(&self, axis: usize) -> Self {
        self.along(axis, np::minimum_accumulate)
    }

    /// `np.add.reduceat(m, indices, axis)`: [`np::add_reduceat`] of each column (axis 0) or row
    /// (axis 1), so that axis takes `indices`' length.
    ///
    /// # Panics
    /// If `axis` is not 0 or 1, or an index is past the end.
    #[must_use]
    pub fn add_reduceat(&self, indices: &[usize], axis: usize) -> Self {
        self.along(axis, |lane| np::add_reduceat(lane, indices))
    }

    /// `np.maximum.reduceat(m, indices, axis)`.
    ///
    /// # Panics
    /// If `axis` is not 0 or 1, or an index is past the end.
    #[must_use]
    pub fn maximum_reduceat(&self, indices: &[usize], axis: usize) -> Self {
        self.along(axis, |lane| np::maximum_reduceat(lane, indices))
    }
}
