package uni.data

import Mat.*
import scala.reflect.ClassTag

/**
 * NumPy's functions as methods of a matrix or vector, each one [[np]]'s own function on the elements in
 * row order, so the result is `np`'s to the bit.
 *
 * A receiver whose backing array is exactly its elements is read in place; a view or a transpose is
 * copied once. A result takes the receiver's type and shape: a `CVec` gives a `CVec`, an `RVec` an
 * `RVec`. Functions that order or accumulate need a vector (one row or one column); the others take
 * any shape. Elements other than `Double` are moved, never computed with.
 *
 * Lives at package level, outside `Mat.scala`, so that `CVec` and `RVec` results keep their types.
 */
object NpVecOps:

  /** The elements in row order: the backing array itself when it holds exactly them, else a copy. Read only. */
  private def flat[T: ClassTag](m: Mat[T]): Array[T] =
    if m.isContiguous && m.offset == 0 && m.underlying.length == m.size then m.underlying else m.flatten

  /** The elements of a vector in order. */
  private def line[T: ClassTag](m: Mat[T], name: String): Array[T] =
    require(m.rows == 1 || m.cols == 1, s"$name needs a vector, not ${m.rows}x${m.cols}")
    flat(m)

  /** `out`, one value an element of `like`, in `like`'s type and shape. */
  private def shaped[V <: Mat[Double]](like: V, out: Array[Double]): V =
    Mat.create(out, like.rows, like.cols).asInstanceOf[V]

  private def column[T: ClassTag](out: Array[T]): CVec[T] = Mat.mkCVec(Mat.create(out, out.length, 1))

  private def row[T: ClassTag](out: Array[T]): RVec[T] = Mat.mkRVec(Mat.create(out, 1, out.length))

  extension [V <: Mat[Double]](v: V)

    /** `np.nan_to_num(v)`: NaN as 0 and the infinities as the largest finite values. */
    def nan_to_num: V = shaped(v, np.nan_to_num(flat(v)))

    /** `np.nan_to_num(v, nan=, posinf=, neginf=)`. */
    def nan_to_num(nan: Double, posinf: Double, neginf: Double): V = shaped(v, np.nan_to_num(flat(v), nan, posinf, neginf))

    /** `np.log1p(v)`. */
    def log1p: V = shaped(v, np.log1p(flat(v)))

    /** `np.expm1(v)`. */
    def expm1: V = shaped(v, np.expm1(flat(v)))

    /** `np.square(v)`. */
    def square: V = shaped(v, np.square(flat(v)))

    /** `np.nansum(v)`: the sum of the elements that are not NaN. */
    def nansum: Double = np.nansum(flat(v))

    /** `np.nanmean(v)`. */
    def nanmean: Double = np.nanmean(flat(v))

    /** `np.nanvar(v)`. */
    def nanvar: Double = np.nanvar(flat(v))

    /** `np.nanvar(v, ddof=ddof)`. */
    def nanvar(ddof: Int): Double = np.nanvar(flat(v), ddof)

    /** `np.nanstd(v)`. */
    def nanstd: Double = np.nanstd(flat(v))

    /** `np.nanstd(v, ddof=ddof)`. */
    def nanstd(ddof: Int): Double = np.nanstd(flat(v), ddof)

    /** `np.nanmax(v)`. */
    def nanmax: Double = np.nanmax(flat(v))

    /** `np.nanmin(v)`. */
    def nanmin: Double = np.nanmin(flat(v))

    /** `math.fsum(v)`: the sum correctly rounded. */
    def fsum: Double = np.fsum(flat(v))

    /** `statistics.fmean(v)`. */
    def fmean: Double = np.fmean(flat(v))

    /** `np.count_nonzero(v)`. */
    def count_nonzero: Int = np.count_nonzero(flat(v))

    /** `scipy.stats.median_abs_deviation(v)`. */
    def median_abs_deviation: Double = np.median_abs_deviation(flat(v))

    /** `scipy.stats.median_abs_deviation(v, scale=)`. */
    def median_abs_deviation(scale: Double): Double = np.median_abs_deviation(flat(v), scale)

    /** `scipy.stats.spearmanr(v, other)`'s correlation, the two read in row order. */
    def spearmanr(other: Mat[Double]): Double = np.spearmanr(flat(v), flat(other))

    /** `scipy.stats.rankdata(v)`: average ranks. */
    def rankdata: V = shaped(v, np.rankdata(line(v, "rankdata")))

    /** `scipy.stats.rankdata(v, method=)`. */
    def rankdata(method: String): V = shaped(v, np.rankdata(line(v, "rankdata"), method))

    /** `np.maximum.accumulate(v)`: the running maximum. */
    def maximum_accumulate: V = shaped(v, np.maximum_accumulate(line(v, "maximum_accumulate")))

    /** `np.minimum.accumulate(v)`: the running minimum. */
    def minimum_accumulate: V = shaped(v, np.minimum_accumulate(line(v, "minimum_accumulate")))

    /** `np.interp(v, xp, fp)`: the line through the points (`xp`, `fp`) at each element. */
    def interp(xp: Mat[Double], fp: Mat[Double]): V = shaped(v, np.interp(flat(v), line(xp, "interp"), line(fp, "interp")))

    /** The median of each trailing `window`, NaN before `min_periods` elements are behind. */
    def rolling_median(window: Int, min_periods: Int): V = shaped(v, np.rolling_median(line(v, "rolling_median"), window, min_periods))

    /** The median absolute deviation of each trailing `window`. */
    def rolling_mad(window: Int, min_periods: Int): V = shaped(v, np.rolling_mad(line(v, "rolling_mad"), window, min_periods))

    /** The median of the elements so far. */
    def expanding_median(min_periods: Int): V = shaped(v, np.expanding_median(line(v, "expanding_median"), min_periods))

    /** The median absolute deviation of the elements so far. */
    def expanding_mad(min_periods: Int): V = shaped(v, np.expanding_mad(line(v, "expanding_mad"), min_periods))

  extension (v: CVec[Double])

    /** `np.searchsorted(v, x)`: where `x` goes in the ascending `v`. */
    @annotation.targetName("cvSearchsorted")
    def searchsorted(x: Double): Int = np.searchsorted(flat(v), x)

    /** `np.searchsorted(v, x, side=)`. */
    @annotation.targetName("cvSearchsortedSide")
    def searchsorted(x: Double, side: String): Int = np.searchsorted(flat(v), x, side)

    /** `np.searchsorted(v, xs)`. */
    @annotation.targetName("cvSearchsortedEach")
    def searchsorted(xs: Mat[Double]): CVec[Int] = column(np.searchsorted(flat(v), flat(xs)))

    /** `np.searchsorted(v, xs, side=)`. */
    @annotation.targetName("cvSearchsortedEachSide")
    def searchsorted(xs: Mat[Double], side: String): CVec[Int] = column(np.searchsorted(flat(v), flat(xs), side))

    /** `np.nonzero(v)[0]`: the positions of the elements that are not zero. */
    @annotation.targetName("cvNonzero")
    def nonzero: CVec[Int] = column(np.nonzero(flat(v)))

    /** The positions that sort `v` descending, NaN last. */
    @annotation.targetName("cvArgsortDesc")
    def argsort_desc: CVec[Int] = column(np.argsort_desc(flat(v)))

  extension (v: RVec[Double])

    /** `np.searchsorted(v, x)`: where `x` goes in the ascending `v`. */
    @annotation.targetName("rvSearchsorted")
    def searchsorted(x: Double): Int = np.searchsorted(flat(v), x)

    /** `np.searchsorted(v, x, side=)`. */
    @annotation.targetName("rvSearchsortedSide")
    def searchsorted(x: Double, side: String): Int = np.searchsorted(flat(v), x, side)

    /** `np.searchsorted(v, xs)`. */
    @annotation.targetName("rvSearchsortedEach")
    def searchsorted(xs: Mat[Double]): RVec[Int] = row(np.searchsorted(flat(v), flat(xs)))

    /** `np.searchsorted(v, xs, side=)`. */
    @annotation.targetName("rvSearchsortedEachSide")
    def searchsorted(xs: Mat[Double], side: String): RVec[Int] = row(np.searchsorted(flat(v), flat(xs), side))

    /** `np.nonzero(v)[0]`: the positions of the elements that are not zero. */
    @annotation.targetName("rvNonzero")
    def nonzero: RVec[Int] = row(np.nonzero(flat(v)))

    /** The positions that sort `v` descending, NaN last. */
    @annotation.targetName("rvArgsortDesc")
    def argsort_desc: RVec[Int] = row(np.argsort_desc(flat(v)))

  extension [T](v: CVec[T])

    /** `np.take(v, indices)`: the elements at `indices`. */
    @annotation.targetName("cvTake")
    def take(indices: Mat[Int])(using ClassTag[T]): CVec[T] = column(np.take(flat(v), flat(indices)))

    /** `v[mask]`, `np.compress(mask, v)`: the elements where `mask` holds. */
    @annotation.targetName("cvCompress")
    def compress(mask: Mat[Boolean])(using ClassTag[T]): CVec[T] = column(np.compress(flat(mask), flat(v)))

    /** `np.delete(v, indices)`: `v` without the elements at `indices`. */
    @annotation.targetName("cvDelete")
    def delete(indices: Mat[Int])(using ClassTag[T]): CVec[T] = column(np.delete(flat(v), flat(indices)))

  extension [T](v: RVec[T])

    /** `np.take(v, indices)`: the elements at `indices`. */
    @annotation.targetName("rvTake")
    def take(indices: Mat[Int])(using ClassTag[T]): RVec[T] = row(np.take(flat(v), flat(indices)))

    /** `v[mask]`, `np.compress(mask, v)`: the elements where `mask` holds. */
    @annotation.targetName("rvCompress")
    def compress(mask: Mat[Boolean])(using ClassTag[T]): RVec[T] = row(np.compress(flat(mask), flat(v)))

    /** `np.delete(v, indices)`: `v` without the elements at `indices`. */
    @annotation.targetName("rvDelete")
    def delete(indices: Mat[Int])(using ClassTag[T]): RVec[T] = row(np.delete(flat(v), flat(indices)))

export NpVecOps.*
