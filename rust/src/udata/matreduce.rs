//! The reductions of [`MatD`] — Scala's `sum`, `mean`, `variance`, `std`, `norm`, `min`,
//! `max`, `argmin`, `argmax`, `sumParallel` and `sumSequential`, and the lane sums behind
//! `sum(axis)`, `mean(axis)` and `std(axis)` (`numpyReduceD`, `sumStripsD`, `varStripsD`,
//! `laneSumsD`).
//!
//! Split out of `mat.rs` for length; these are members of `Mat` itself on the Scala side.
//! `Strips` here is the one walker of a view's strides: a reduction that reads a view in place,
//! or copies part of it out, goes through it, and [`crate::np`] only ever sees slices.

#![allow(
    non_snake_case,
    reason = "public items mirror the Scala API name-for-name; see the note in mat.rs"
)]

use rayon::prelude::*;

use crate::np;
use crate::udata::mat::MAX_SUM_CHUNKS;
use crate::udata::mat::MatD;
use crate::udata::mat::SCAN_PARALLEL_THRESHOLD;
use crate::udata::mat::STRIDED_SUM_PARALLEL_THRESHOLD;
use crate::udata::mat::gt_total;
use crate::udata::mat::lt_total;
use crate::udata::mat::sum_d;
use crate::udata::mataxis::over_lanes;

/// A view's values `a[off + r * outer + c * inner]` in memory order, `c` innermost over strips
/// of `n_inner`: the one walker of a view's strides.
struct Strips<'a> {
    a: &'a [f64],
    off: usize,
    outer: usize,
    inner: usize,
    n_inner: usize,
}

impl Strips<'_> {
    /// The values from number `from` copied into `into` — Scala's `gatherD`.
    fn gather(&self, from: usize, into: &mut [f64]) {
        let mut c = from % self.n_inner;
        let mut base = self.off + from / self.n_inner * self.outer;
        if self.inner == 1 {
            let mut k = 0;
            while k < into.len() {
                let piece = (self.n_inner - c).min(into.len() - k);
                into[k..k + piece].copy_from_slice(&self.a[base + c..base + c + piece]);
                (k, c, base) = (k + piece, 0, base + self.outer);
            }
        } else {
            for slot in into {
                *slot = self.a[base + c * self.inner];
                c += 1;
                if c == self.n_inner {
                    (c, base) = (0, base + self.outer);
                }
            }
        }
    }

    /// `np.sum` of the first `n` values of contiguous strips, read in place in the pieces of
    /// [`np::sum_pieces`] — Scala's `sumStripsD`.
    fn sum_strips(&self, n: usize) -> f64 {
        let piece = np::reduce_piece(n, self.n_inner);
        let mut total = 0.0;
        for start in (0..n).step_by(piece) {
            total += np::pairwise_split(0, piece.min(n - start), &|lo, hi| {
                let (first, len) = (start + lo, hi - lo);
                let c = first % self.n_inner;
                let at = self.off + first / self.n_inner * self.outer + c;
                if c + len <= self.n_inner {
                    np::sum_block(&self.a[at..at + len])
                } else {
                    let mut edge = [0.0; 128];
                    self.gather(first, &mut edge[..len]);
                    np::sum_block(&edge[..len])
                }
            });
        }
        total
    }

    /// `np.var` of the values [`Strips::sum_strips`] adds: the squared deviations from their
    /// mean in one pairwise sum over them all, as [`np::var_pieces`] adds them, each block read
    /// in place and only one that crosses strips copied out — Scala's `varStripsD`.
    fn var_strips(&self, n: usize) -> f64 {
        let centre = self.sum_strips(n) / n as f64;
        // An empty view's strips can be empty, leaving no strip length to place a block by.
        let squares = if n == 0 {
            0.0
        } else {
            np::pairwise_split(0, n, &|lo, hi| {
                let (c, len) = (lo % self.n_inner, hi - lo);
                let at = self.off + lo / self.n_inner * self.outer + c;
                if c + len <= self.n_inner {
                    np::squares_block(&self.a[at..at + len], centre)
                } else {
                    let mut edge = [0.0; 128];
                    self.gather(lo, &mut edge[..len]);
                    np::squares_block(&edge[..len], centre)
                }
            })
        };
        (0.0 + squares) / n as f64
    }
}

impl MatD {
    /// NumPy's sum — Scala's `sum`: the elements in memory order, added in NumPy's pairwise
    /// order, so a matrix and its transpose give the same sum. Bit for bit NumPy's on a
    /// matrix, a transpose, a row or column range and any view of up to 8192 elements; NumPy
    /// adds a larger view that skips elements in pieces of its buffer.
    /// [`MatD::sumParallel`] is the faster chunked sum and [`MatD::sumSequential`] the plain
    /// loop in row order; the three can differ in the last places.
    pub fn sum(&self) -> f64 {
        self.numpy_reduce(false)
    }

    /// `np::sum` (or `np::var`, with `variance`) in memory order, the order NumPy's reductions
    /// read a matrix in: the axis with the smaller stride innermost, so a matrix and its
    /// transpose give the same result — Scala's `numpyReduceD`. A layout whose elements are one
    /// run of the buffer goes to the slice kernels.
    fn numpy_reduce(&self, variance: bool) -> f64 {
        let (a, off, rs, cs) = self.strided();
        let (rows, cols) = self.shape();
        // A length-1 axis is dropped: a vector is one strip, whatever its stride.
        let (outer, inner, n_outer, n_inner) = if rows == 1 {
            (0, cs, 1, cols)
        } else if cols == 1 {
            (0, rs, 1, rows)
        } else if cs <= rs {
            (rs, cs, rows, cols)
        } else {
            (cs, rs, cols, rows)
        };
        let n = n_outer * n_inner;
        let one_run = (n_inner == 1 || inner == 1) && (n_outer == 1 || outer == n_inner);
        if one_run {
            let run = &a[off..off + n];
            return if variance { np::var(run) } else { np::sum(run) };
        }
        let strips = Strips {
            a,
            off,
            outer,
            inner,
            n_inner,
        };
        let fill = |from: usize, into: &mut [f64]| strips.gather(from, into);
        match (inner == 1, variance) {
            (true, true) => strips.var_strips(n),
            (true, false) => strips.sum_strips(n),
            (false, true) => np::var_pieces(n, n_inner, fill),
            (false, false) => np::sum_pieces(n, n_inner, fill),
        }
    }

    /// The sum added in eight interleaved totals and, for a large matrix, in chunks across
    /// cores — Scala's `sumParallel`: the fastest of the three sums, the same on every machine.
    ///
    /// On a contiguous matrix at offset 0 whose buffer is exactly `rows * cols` long, this is
    /// `sumD`: 8 unrolled accumulators, chunked above
    /// [`PARALLEL_THRESHOLD`](crate::udata::mat::PARALLEL_THRESHOLD). Any other layout
    /// takes the same tree over its row-major sequence (`strided_sum`), so
    /// `m.sumParallel()` and `m.T().sumParallel()` are not required to agree, in either
    /// language.
    #[must_use]
    pub fn sumParallel(&self) -> f64 {
        if self.fast_d() {
            sum_d(self.strided().0)
        } else {
            self.strided_sum()
        }
    }

    /// Sum of a strided view, in the same shape as [`sum_d`] but over the logical
    /// row-major sequence: 8 unrolled accumulators, then `min(MAX_SUM_CHUNKS, rows / 8)`
    /// row blocks whose partials are combined sequentially in block order.
    ///
    /// CHANGED in 0.17.0, in lockstep with `Mat.sumStrided` on the Scala side, and the
    /// fixture regenerated. It was a single sequential accumulator, which no amount of
    /// tuning could improve without moving its last ulp. The contiguous path is
    /// untouched.
    ///
    /// One rule now covers every layout: **8 unrolled accumulators over the logical
    /// row-major sequence, chunked, partials combined in order.** What differs between a
    /// matrix and its transpose is the sequence, not the algorithm.
    ///
    /// Accumulators carry across row boundaries within a block, and each row's sub-8
    /// tail goes to its own carried accumulator — that is what makes the result a
    /// function of shape and strides alone, not of how rows divided into blocks.
    fn strided_sum(&self) -> f64 {
        let (rows, cols) = self.shape();
        let n = rows * cols;
        if n < STRIDED_SUM_PARALLEL_THRESHOLD || rows < 8 {
            return self.sum_row_block(0, rows);
        }
        let chunks = MAX_SUM_CHUNKS.min((rows / 8).max(1));
        let step = rows.div_ceil(chunks);
        let partials: Vec<f64> = (0..chunks)
            .into_par_iter()
            .map(|c| {
                let from = c * step;
                let until = (from + step).min(rows);
                if from < until {
                    self.sum_row_block(from, until)
                } else {
                    0.0
                }
            })
            .collect();
        let mut total = 0.0f64;
        for p in partials {
            total += p;
        }
        total
    }

    /// Rows `[r0, r1)`, 8 unrolled accumulators carried across rows. Mirrors Scala's
    /// `sumRowBlock` exactly; the association order here is the contract.
    fn sum_row_block(&self, r0: usize, r1: usize) -> f64 {
        let (mut s0, mut s1, mut s2, mut s3) = (0.0f64, 0.0f64, 0.0f64, 0.0f64);
        let (mut s4, mut s5, mut s6, mut s7) = (0.0f64, 0.0f64, 0.0f64, 0.0f64);
        let mut tail = 0.0f64;
        let (a, off, rs, cs) = self.strided();
        let cols = self.cols();
        // Scala computes `cols - 7` in Int arithmetic, where a short row yields a
        // negative limit and the unrolled loop does not run.
        let limit = cols.saturating_sub(7);
        for r in r0..r1 {
            let base = off + r * rs;
            let mut j = 0;
            while j < limit {
                s0 += a[base + j * cs];
                s1 += a[base + (j + 1) * cs];
                s2 += a[base + (j + 2) * cs];
                s3 += a[base + (j + 3) * cs];
                s4 += a[base + (j + 4) * cs];
                s5 += a[base + (j + 5) * cs];
                s6 += a[base + (j + 6) * cs];
                s7 += a[base + (j + 7) * cs];
                j += 8;
            }
            while j < cols {
                tail += a[base + j * cs];
                j += 1;
            }
        }
        (((s0 + s1) + (s2 + s3)) + ((s4 + s5) + (s6 + s7))) + tail
    }

    /// The sum as one running total over the elements in row order, from `0.0`, whatever the
    /// layout: what a plain loop over the same elements gives — Scala's `sumSequential`.
    /// [`MatD::sum`] adds in NumPy's pairwise order and [`MatD::sumParallel`] in eight
    /// interleaved totals, in chunks across cores; the three can differ in the last places.
    #[must_use]
    pub fn sumSequential(&self) -> f64 {
        if self.fast_d() {
            return self.strided().0.iter().fold(0.0, |total, &x| total + x);
        }
        let mut total = 0.0f64;
        for i in 0..self.rows() {
            for j in 0..self.cols() {
                total += self.at(i, j);
            }
        }
        total
    }

    /// Arithmetic mean — Scala's `mean`: [`MatD::sum`] over the element count, one division.
    ///
    /// NaN for an empty matrix, as NumPy's.
    pub fn mean(&self) -> f64 {
        if self.isEmpty() {
            return f64::NAN;
        }
        self.sum() / self.size() as f64
    }

    /// Population variance (NumPy's `ddof=0`) — Scala's `variance`: [`crate::np::var`] of the
    /// elements in memory order, bit for bit, whatever the layout.
    pub fn variance(&self) -> f64 {
        self.numpy_reduce(true)
    }

    /// Population standard deviation — Scala's `std`, i.e. `sqrt(variance)`.
    pub fn std(&self) -> f64 {
        self.variance().sqrt()
    }

    /// L2 norm of a vector — Scala's `norm`.
    ///
    /// # Panics
    /// If the matrix is not 1×n or n×1, mirroring Scala's `require`.
    pub fn norm(&self) -> f64 {
        assert!(
            self.cols() == 1 || self.rows() == 1,
            "norm requires a vector (1xn or nx1), got {:?}",
            self.shape()
        );
        let mut sum_sq = 0.0f64;
        for i in 0..self.rows() {
            for j in 0..self.cols() {
                let x = self.at(i, j);
                sum_sq += x * x;
            }
        }
        sum_sq.sqrt()
    }

    /// Smallest element — Scala's `min`.
    ///
    /// Compares with [`java_double_compare`](crate::udata::mat::java_double_compare), not
    /// `<`: Scala scans through `Ordering[Double]`, under which `-0.0 < 0.0` and NaN outranks
    /// every number. `min(&[0.0, -0.0])` is therefore `-0.0`. Seeded from element (0,0) and
    /// replaced only on a strict `Less`, so ties keep their first occurrence. A contiguous
    /// matrix takes [`np::min`]'s fold first, where it gives that answer: not for a NaN (the
    /// largest here, so never the least) and not for a zero.
    ///
    /// # Panics
    /// On an empty matrix, mirroring Scala's `UnsupportedOperationException`.
    pub fn min(&self) -> f64 {
        assert!(!self.isEmpty(), "min of an empty matrix");
        if self.fast_d() {
            let least = np::min(self.strided().0);
            if !least.is_nan() && least != 0.0 {
                return least;
            }
        }
        self.scan(lt_total).1
    }

    /// Largest element — Scala's `max`. See [`MatD::min`] on the comparison; here it
    /// means `max(&[1.0, NaN, -1.0, 2.0])` is **NaN**, as it is in Scala. A contiguous matrix
    /// takes [`np::max`]'s fold first, where it gives that answer: the first NaN if there is
    /// one, and not for a zero.
    ///
    /// # Panics
    /// On an empty matrix, mirroring Scala's `UnsupportedOperationException`.
    pub fn max(&self) -> f64 {
        assert!(!self.isEmpty(), "max of an empty matrix");
        if self.fast_d() {
            let greatest = np::max(self.strided().0);
            if greatest != 0.0 {
                return greatest;
            }
        }
        self.scan(gt_total).1
    }

    /// `(row, col)` of the smallest element — Scala's `argmin`. First occurrence wins.
    ///
    /// # Panics
    /// On an empty matrix.
    pub fn argmin(&self) -> (usize, usize) {
        assert!(!self.isEmpty(), "argmin of an empty matrix");
        self.scan(lt_total).0
    }

    /// `(row, col)` of the largest element — Scala's `argmax`. First occurrence wins.
    ///
    /// # Panics
    /// On an empty matrix.
    pub fn argmax(&self) -> (usize, usize) {
        assert!(!self.isEmpty(), "argmax of an empty matrix");
        self.scan(gt_total).0
    }

    /// Row-major scan seeded from (0,0), replacing the accumulator whenever `better`
    /// holds. The single shape behind `min`/`max`/`argmin`/`argmax`, all four of which
    /// Scala writes as this same loop.
    fn scan(&self, better: impl Fn(f64, f64) -> bool + Sync + Send) -> ((usize, usize), f64) {
        let rows = self.rows();
        if self.size() < SCAN_PARALLEL_THRESHOLD || rows < 8 {
            return self.scan_rows(0, rows, &better);
        }
        // Split by row block. This cannot move the answer -- an extremum is associative
        // and commutative under a total order -- and the combine below runs in block
        // order replacing only on a strictly better value, so each block keeps its own
        // first occurrence and the earliest block wins a tie, exactly as the sequential
        // scan does.
        let chunks = MAX_SUM_CHUNKS.min((rows / 8).max(1));
        let step = rows.div_ceil(chunks);
        let partials: Vec<Option<((usize, usize), f64)>> = (0..chunks)
            .into_par_iter()
            .map(|c| {
                let from = c * step;
                let until = (from + step).min(rows);
                if from < until {
                    Some(self.scan_rows(from, until, &better))
                } else {
                    None
                }
            })
            .collect();
        let mut acc: Option<((usize, usize), f64)> = None;
        for p in partials.into_iter().flatten() {
            match acc {
                None => acc = Some(p),
                Some((_, best)) if better(p.1, best) => acc = Some(p),
                _ => {}
            }
        }
        acc.unwrap_or(((0, 0), self.at(0, 0)))
    }

    /// Rows `[r0, r1)`, seeded from the first cell of `r0`.
    fn scan_rows(
        &self,
        r0: usize,
        r1: usize,
        better: &(impl Fn(f64, f64) -> bool + Sync + Send),
    ) -> ((usize, usize), f64) {
        let mut best = self.at(r0, 0);
        let mut at = (r0, 0usize);
        for i in r0..r1 {
            for j in 0..self.cols() {
                let current = self.at(i, j);
                if better(current, best) {
                    best = current;
                    at = (i, j);
                }
            }
        }
        (at, best)
    }
}

impl MatD {
    /// Whether NumPy sums `axis` of this layout a lane at a time, pairwise: when the lanes run
    /// along the axis with the smaller stride (the columns' on a tie) or one lane remains —
    /// Scala's `pairwiseAxis`. Otherwise it keeps one running total a lane, in index order.
    pub(crate) fn pairwise_axis(&self, axis: usize) -> bool {
        let (_, _, rs, cs) = self.strided();
        if axis == 0 {
            self.cols() == 1 || rs < cs
        } else {
            self.rows() == 1 || cs <= rs
        }
    }

    /// NumPy's pairwise sum of each lane along `axis`, from `+0.0`, or with `centres` of each
    /// lane's squared deviations from its centre: a lane of adjacent elements read in place,
    /// any other copied out first — Scala's `laneSumsD`. The lanes split across threads as
    /// the other axis forms' do; an empty lane gives `+0.0`. Valid when
    /// [`MatD::pairwise_axis`] holds.
    pub(crate) fn lane_sums(&self, axis: usize, centres: Option<&[f64]>) -> Vec<f64> {
        let (a, off, rs, cs) = self.strided();
        let (lanes, n, between, step) = if axis == 0 {
            (self.cols(), self.rows(), cs, rs)
        } else {
            (self.rows(), self.cols(), rs, cs)
        };
        let mut out = vec![0.0; lanes];
        if n == 0 {
            return out;
        }
        let in_place = step == 1 || n == 1;
        over_lanes(lanes * n, &mut out, |l0, slot| {
            let mut copied = vec![0.0; if in_place { 0 } else { n }];
            for (l, result) in (l0..).zip(slot.iter_mut()) {
                let base = off + l * between;
                let lane: &[f64] = if in_place {
                    &a[base..base + n]
                } else {
                    let strip = Strips {
                        a,
                        off: base,
                        outer: 0,
                        inner: step,
                        n_inner: n,
                    };
                    strip.gather(0, &mut copied);
                    &copied
                };
                *result = centres.map_or_else(|| np::sum(lane), |mu| np::squares_sum(lane, mu[l]));
            }
        });
        out
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn probe(n: usize) -> Vec<f64> {
        (0..n)
            .map(|i| (i as f64).sin() * 1e3 + 1e-9 * i as f64)
            .collect()
    }

    /// The variance of contiguous strips read in place is the one of their copy, bit for bit.
    #[test]
    fn strips_give_the_variance_of_their_copy() {
        for (r, c) in [
            (3, 5),
            (90, 91),
            (129, 128),
            (9000, 3),
            (3, 9000),
            (2, 5000),
        ] {
            let a = probe(r * c);
            let strips = Strips {
                a: &a,
                off: 1,
                outer: c,
                inner: 1,
                n_inner: c - 1,
            };
            let n = r * (c - 1);
            let copied = np::var_pieces(n, c - 1, |from, into| strips.gather(from, into));
            assert_eq!(strips.var_strips(n).to_bits(), copied.to_bits(), "{r}x{c}");
        }
    }

    /// A view with no columns but many rows has empty strips: its variance is NaN, as
    /// NumPy's, not a division by its zero strip length.
    #[test]
    fn the_variance_of_an_empty_view_is_nan() {
        let empty = MatD::create(probe(50), 10, 5).slice(0..10, 2..2);
        assert_eq!(empty.shape(), (10, 0));
        assert!(empty.variance().is_nan() && empty.std().is_nan());
        assert_eq!(empty.sum().to_bits(), 0.0f64.to_bits());
    }

    /// `min` and `max` of a matrix that is its whole buffer take `np`'s fold only where it
    /// is the scan's answer: the same bits as a view of the same elements, which scans.
    #[test]
    fn min_and_max_take_the_np_fold_only_where_it_is_the_scans_answer() {
        let neg_nan = f64::from_bits(0xfff8_0000_0000_0000);
        let mut zeros = probe(300);
        zeros[17] = 0.0;
        zeros[240] = -0.0;
        let cases: [Vec<f64>; 5] = [
            probe(300),
            vec![2.0, -0.0, 0.0, 3.0],
            vec![-2.0, 0.0, -0.0, -3.0],
            vec![1.0, neg_nan, f64::NAN, -1.0],
            vec![0.0, 1.0, f64::NAN, -0.0],
        ];
        for values in cases.iter().chain([&zeros]) {
            let n = values.len();
            let whole = MatD::create(values.clone(), 1, n);
            let twice = [values.as_slice(), values.as_slice()].concat();
            let view = MatD::create(twice, 2, n).slice(0..1, 0..n as i64);
            assert!(whole.fast_d() && !view.fast_d());
            assert_eq!(whole.min().to_bits(), view.min().to_bits(), "{values:?}");
            assert_eq!(whole.max().to_bits(), view.max().to_bits(), "{values:?}");
        }
    }
}
