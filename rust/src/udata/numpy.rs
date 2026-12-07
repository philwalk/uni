//! NumPy's and pandas' spellings on [`MatD`]: `take_along_axis`, and a snake_case alias for each
//! method whose Scala-mirroring name is camelCase.

#![allow(
    clippy::cast_possible_truncation,
    clippy::cast_sign_loss,
    reason = "positions held as exact f64, as `argsort` returns them"
)]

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
}
