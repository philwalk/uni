package uni.data

import scala.reflect.ClassTag

/**
 * NumPy's functions under NumPy's names, on arrays: `np.where(cond, a, 0.0)`,
 * `np.searchsorted(a, v, "right")`, `np.cumsum(x)`.
 *
 * Each result is NumPy's own to the bit, pinned by `test-data/numpy-array-parity`, except the few
 * NumPy takes from the platform's libm or BLAS: `log` `log1p` `exp` `expm1` are `StrictMath`'s
 * (within an ulp of NumPy's and the same on every platform), and `corrcoef` `spearmanr` are
 * `Mat.corrcoef`'s. Sums follow NumPy's pairwise order, so `sum` `mean` `var` `std` `nansum`
 * `nanmean` are NumPy's bits and need not be `Mat.sum`'s.
 *
 * Order is NumPy's: NaN sorts last, `-0.0` equals `0.0`, and every sort is stable (`np.sort`'s
 * values, `np.argsort(kind="stable")`'s positions). The Rust twin is `uni::np`.
 */
object np:

  /** NumPy's sort order: ascending, NaN last, `-0.0` equal to `0.0`. */
  private def order(a: Double, b: Double): Int =
    if a < b then -1
    else if a > b then 1
    else if a == b then 0
    else java.lang.Boolean.compare(a.isNaN, b.isNaN)

  private def sortedPositions(n: Int)(compare: (Int, Int) => Int): Array[Int] =
    Array.tabulate(n)(identity).sortWith((i, j) => compare(i, j) < 0)

  /** `np.where(cond, a, b)`: `a` where `cond` holds, `b` elsewhere. */
  def where[T: ClassTag](cond: Array[Boolean], a: Array[T], b: Array[T]): Array[T] =
    require(a.length == cond.length && b.length == cond.length, "where needs operands of cond's length")
    Array.tabulate(cond.length)(i => if cond(i) then a(i) else b(i))

  /** `np.where(cond, a, b)` with one value for every position where `cond` fails. */
  @annotation.targetName("whereArrayValue")
  def where[T: ClassTag](cond: Array[Boolean], a: Array[T], b: T): Array[T] =
    require(a.length == cond.length, "where needs operands of cond's length")
    Array.tabulate(cond.length)(i => if cond(i) then a(i) else b)

  /** `np.where(cond, a, b)` with one value for every position where `cond` holds. */
  @annotation.targetName("whereValueArray")
  def where[T: ClassTag](cond: Array[Boolean], a: T, b: Array[T]): Array[T] =
    require(b.length == cond.length, "where needs operands of cond's length")
    Array.tabulate(cond.length)(i => if cond(i) then a else b(i))

  /** `np.where(cond, a, b)` of two values. */
  @annotation.targetName("whereValues")
  def where[T: ClassTag](cond: Array[Boolean], a: T, b: T): Array[T] =
    cond.map(c => if c then a else b)

  /** `np.nonzero(x)[0]`: the positions of the elements that are not zero. NaN counts. */
  def nonzero(x: Array[Double]): Array[Int] = x.indices.filter(i => x(i) != 0.0).toArray

  /** `np.nonzero(x)[0]`: the positions that hold. */
  def nonzero(x: Array[Boolean]): Array[Int] = x.indices.filter(i => x(i)).toArray

  /** Alias for [[nonzero]]: `np.flatnonzero(x)`. */
  def flatnonzero(x: Array[Double]): Array[Int] = nonzero(x)

  /** Alias for [[nonzero]]: `np.flatnonzero(x)`. */
  def flatnonzero(x: Array[Boolean]): Array[Int] = nonzero(x)

  /** `np.concatenate([a, b, ...])`. */
  def concatenate[T: ClassTag](parts: Array[T]*): Array[T] = Array.concat(parts*)

  /** `np.roll(x, shift)`: the elements moved `shift` places toward the end, wrapping round. */
  def roll[T: ClassTag](x: Array[T], shift: Int): Array[T] =
    val n = x.length
    if n == 0 then x.clone
    else
      val split = (n - Math.floorMod(shift, n)) % n
      x.drop(split) ++ x.take(split)

  /** `np.take(x, indices)`, and `np.take_along_axis` of one dimension. */
  def take[T: ClassTag](x: Array[T], indices: Array[Int]): Array[T] = indices.map(i => x(i))

  /** `np.delete(x, indices)`: `x` without the elements at `indices`. */
  def delete[T: ClassTag](x: Array[T], indices: Array[Int]): Array[T] =
    require(indices.forall(i => i >= 0 && i < x.length), "delete needs indices inside the array")
    val gone = indices.toSet
    x.indices.filterNot(gone).map(i => x(i)).toArray

  /** `np.diff(x)`: each element less the one before it. */
  def diff(x: Array[Double]): Array[Double] =
    Array.tabulate(math.max(x.length - 1, 0))(i => x(i + 1) - x(i))

  /** `np.maximum(a, b)`: the larger, NaN if either is. */
  private def maximum(a: Double, b: Double): Double = if a.isNaN || a >= b then a else b

  /** `np.minimum(a, b)`: the smaller, NaN if either is. */
  private def minimum(a: Double, b: Double): Double = if a.isNaN || a <= b then a else b

  /** `np.clip(x, lo, hi)`. NaN stays NaN. */
  def clip(x: Array[Double], lo: Double, hi: Double): Array[Double] =
    x.map(v => minimum(maximum(v, lo), hi))

  /** `np.argsort(x, kind="stable")`: the positions that sort `x`, equal values in order of appearance. */
  def argsort(x: Array[Double]): Array[Int] = sortedPositions(x.length)((i, j) => order(x(i), x(j)))

  /** `np.argsort(-x, kind="stable")`: the positions from the largest value down, NaN last. */
  def argsort_desc(x: Array[Double]): Array[Int] = sortedPositions(x.length)((i, j) => order(-x(i), -x(j)))

  /** `np.sort(x)`. */
  def sort(x: Array[Double]): Array[Double] = argsort(x).map(i => x(i))

  /** `np.unique(x)`: the distinct values, ascending; every NaN is one value. */
  def unique(x: Array[Double]): Array[Double] =
    val sorted = sort(x)
    sorted.indices.filter(i => i == 0 || order(sorted(i - 1), sorted(i)) != 0).map(i => sorted(i)).toArray

  /** `np.lexsort(keys)`: the positions that sort by the LAST key, ties by the one before it; stable. */
  def lexsort(keys: Array[Double]*): Array[Int] =
    val n = keys.headOption.fold(0)(_.length)
    require(keys.forall(_.length == n), "lexsort needs keys of one length")
    val last = keys.reverse
    sortedPositions(n)((i, j) => last.iterator.map(k => order(k(i), k(j))).find(_ != 0).getOrElse(0))

  /** The first position of `a` at which `holds` fails; `holds` is true on a prefix of `a`. */
  private def partitionPoint(a: Array[Double])(holds: Double => Boolean): Int =
    @annotation.tailrec
    def narrow(lo: Int, hi: Int): Int =
      if lo >= hi then lo
      else
        val mid = (lo + hi) >>> 1
        if holds(a(mid)) then narrow(mid + 1, hi) else narrow(lo, mid)
    narrow(0, a.length)

  /** `np.searchsorted(a, v, side)`: where `v` would go in the ascending `a`, `side` `"left"` or `"right"`. */
  def searchsorted(a: Array[Double], v: Double, side: String): Int =
    side match
      case "left"  => partitionPoint(a)(e => order(e, v) < 0)
      case "right" => partitionPoint(a)(e => order(e, v) <= 0)
      case other   => throw new IllegalArgumentException(s"""side must be "left" or "right", got "$other"""")

  /** `np.searchsorted(a, v)`: before equal values. */
  def searchsorted(a: Array[Double], v: Double): Int = searchsorted(a, v, "left")

  /** `np.searchsorted(a, v, side)` of each value. */
  def searchsorted(a: Array[Double], v: Array[Double], side: String): Array[Int] = v.map(searchsorted(a, _, side))

  /** `np.searchsorted(a, v)` of each value: before equal values. */
  def searchsorted(a: Array[Double], v: Array[Double]): Array[Int] = searchsorted(a, v, "left")

  /** NumPy's pairwise sum of `a(from) until a(until)`. */
  private def pairwise(a: Array[Double], from: Int, until: Int): Double =
    val n = until - from
    if n < 8 then
      var s = 0.0
      var i = from
      while i < until do
        s += a(i)
        i += 1
      s
    else if n <= 128 then
      val r = Array.tabulate(8)(j => a(from + j))
      val whole = from + n - n % 8
      var i = from + 8
      while i < whole do
        var j = 0
        while j < 8 do
          r(j) += a(i + j)
          j += 1
        i += 8
      var s = ((r(0) + r(1)) + (r(2) + r(3))) + ((r(4) + r(5)) + (r(6) + r(7)))
      while i < until do
        s += a(i)
        i += 1
      s
    else
      val half = n / 2 - (n / 2) % 8
      pairwise(a, from, from + half) + pairwise(a, from + half, until)

  /** `np.sum(x)`, in NumPy's pairwise order. */
  def sum(x: Array[Double]): Double = 0.0 + pairwise(x, 0, x.length)

  /** `np.mean(x)`. NaN for an empty array. */
  def mean(x: Array[Double]): Double = sum(x) / x.length

  /** `np.var(x, ddof=ddof)`: the squared deviations summed over `length - ddof`. */
  def `var`(x: Array[Double], ddof: Int): Double =
    val centre = mean(x)
    val squares = x.map: v =>
      val d = v - centre
      d * d
    sum(squares) / math.max(x.length - ddof, 0)

  /** `np.var(x)`: the population variance. */
  def `var`(x: Array[Double]): Double = `var`(x, 0)

  /** Alias for `var`, which Scala needs backticks to call. */
  def variance(x: Array[Double]): Double = `var`(x, 0)

  /** Alias for `var` with `ddof`. */
  def variance(x: Array[Double], ddof: Int): Double = `var`(x, ddof)

  /** `np.std(x, ddof=ddof)`. */
  def std(x: Array[Double], ddof: Int): Double = math.sqrt(`var`(x, ddof))

  /** `np.std(x)`: the population standard deviation. */
  def std(x: Array[Double]): Double = std(x, 0)

  /** `np.nansum(x)`: the sum with every NaN taken as 0. */
  def nansum(x: Array[Double]): Double = sum(x.map(v => if v.isNaN then 0.0 else v))

  /** `np.nanmean(x)`: the mean of the elements that are not NaN. NaN when there are none. */
  def nanmean(x: Array[Double]): Double = nansum(x) / x.count(v => !v.isNaN)

  /** `np.max(x)`. NaN if any element is. */
  def max(x: Array[Double]): Double = x.reduceLeft(maximum)

  /** `np.min(x)`. NaN if any element is. */
  def min(x: Array[Double]): Double = x.reduceLeft(minimum)

  /** The first position whose value nothing later beats under `beats`; the first NaN if any. */
  private def argBest(x: Array[Double])(beats: (Double, Double) => Boolean): Int =
    require(x.nonEmpty, "attempt to get the arg of an empty sequence")
    val firstNaN = x.indexWhere(_.isNaN)
    if firstNaN >= 0 then firstNaN
    else x.indices.foldLeft(0)((best, i) => if beats(x(i), x(best)) then i else best)

  /** `np.argmax(x)`: the first position of the largest value; of the first NaN if there is one. */
  def argmax(x: Array[Double]): Int = argBest(x)(_ > _)

  /** `np.argmin(x)`: the first position of the smallest value; of the first NaN if there is one. */
  def argmin(x: Array[Double]): Int = argBest(x)(_ < _)

  /** The median of the ascending `sorted(0) until sorted(n)`, no NaN: NumPy's mean of the middle one or two. */
  private def medianOfSorted(sorted: collection.IndexedSeq[Double]): Double =
    val n = sorted.length
    if n == 0 then Double.NaN
    else mean(Array.range((n - 1) / 2, n / 2 + 1).map(i => sorted(i)))

  /** `np.median(x)`. NaN if any element is, or for an empty array. */
  def median(x: Array[Double]): Double =
    if x.exists(_.isNaN) then Double.NaN else medianOfSorted(sort(x))

  /** `np.percentile(x, q)`, `q` in `[0, 100]`, by NumPy's default linear interpolation. */
  def percentile(x: Array[Double], q: Double): Double =
    require(q >= 0.0 && q <= 100.0, s"percentiles must be in the range [0, 100], got $q")
    if x.isEmpty || x.exists(_.isNaN) then Double.NaN
    else
      val sorted = sort(x)
      val n      = sorted.length
      val place  = (n - 1) * (q / 100.0)
      val below  = math.floor(place)
      val t      = place - below
      val (lo, hi) = if place >= n - 1 then (n - 1, n - 1) else (below.toInt, below.toInt + 1)
      val (a, b) = (sorted(lo), sorted(hi))
      val step   = b - a
      if t >= 0.5 then b - step * (1.0 - t) else a + step * t

  /** `np.cumsum(x)`: the running total. */
  def cumsum(x: Array[Double]): Array[Double] = x.scanLeft(0.0)(_ + _).drop(1)

  /** The running fold of `x` under `step`, the first element as it is. */
  private def accumulate(x: Array[Double])(step: (Double, Double) => Double): Array[Double] =
    if x.isEmpty then x.clone else x.tail.scanLeft(x.head)(step)

  /** `np.maximum.accumulate(x)`: the running maximum. NaN from the first NaN on. */
  def maximum_accumulate(x: Array[Double]): Array[Double] = accumulate(x)(maximum)

  /** `np.minimum.accumulate(x)`: the running minimum. NaN from the first NaN on. */
  def minimum_accumulate(x: Array[Double]): Array[Double] = accumulate(x)(minimum)

  /** The bounds of the block `ufunc.reduceat` reduces for position `i` of `indices`. */
  private def reduceatBlock(x: Array[Double], indices: Array[Int], i: Int): (Int, Int) =
    val from = indices(i)
    require(from >= 0 && from < x.length, s"index $from out of bounds for a length of ${x.length}")
    if i + 1 == indices.length then (from, x.length)
    else if indices(i + 1) > from then (from, indices(i + 1))
    else (from, from + 1)

  /**
   * `np.add.reduceat(x, indices)`: the sum of each block of `x` that starts at an index and runs to
   * the next (to the end for the last); where the next index is not above, the one element.
   */
  def add_reduceat(x: Array[Double], indices: Array[Int]): Array[Double] =
    Array.tabulate(indices.length): i =>
      val (from, until) = reduceatBlock(x, indices, i)
      if until - from == 1 then x(from) else x(from) + pairwise(x, from + 1, until)

  /** `np.maximum.reduceat(x, indices)`: as [[add_reduceat]], the maximum of each block. */
  def maximum_reduceat(x: Array[Double], indices: Array[Int]): Array[Double] =
    Array.tabulate(indices.length): i =>
      val (from, until) = reduceatBlock(x, indices, i)
      max(x.slice(from, until))

  /** `np.nan_to_num(x, nan=nan, posinf=posinf, neginf=neginf)` of one value. */
  def nan_to_num(x: Double, nan: Double, posinf: Double, neginf: Double): Double =
    if x.isNaN then nan
    else if x == Double.PositiveInfinity then posinf
    else if x == Double.NegativeInfinity then neginf
    else x

  /** `np.nan_to_num(x)`: NaN to 0, the infinities to the largest and smallest finite doubles. */
  def nan_to_num(x: Double): Double = nan_to_num(x, 0.0, Double.MaxValue, -Double.MaxValue)

  /** `np.nan_to_num(x, nan=nan, posinf=posinf, neginf=neginf)`. */
  def nan_to_num(x: Array[Double], nan: Double, posinf: Double, neginf: Double): Array[Double] =
    x.map(nan_to_num(_, nan, posinf, neginf))

  /** `np.nan_to_num(x)`. */
  def nan_to_num(x: Array[Double]): Array[Double] = x.map(nan_to_num)

  /** `np.log(x)`: `StrictMath.log`. */
  def log(x: Double): Double = StrictMath.log(x)

  /** `np.log(x)` of each element. */
  def log(x: Array[Double]): Array[Double] = x.map(StrictMath.log)

  /** `np.log1p(x)`: `StrictMath.log1p`. */
  def log1p(x: Double): Double = StrictMath.log1p(x)

  /** `np.log1p(x)` of each element. */
  def log1p(x: Array[Double]): Array[Double] = x.map(StrictMath.log1p)

  /** `np.exp(x)`: `StrictMath.exp`. */
  def exp(x: Double): Double = StrictMath.exp(x)

  /** `np.exp(x)` of each element. */
  def exp(x: Array[Double]): Array[Double] = x.map(StrictMath.exp)

  /** `np.expm1(x)`: `StrictMath.expm1`. */
  def expm1(x: Double): Double = StrictMath.expm1(x)

  /** `np.expm1(x)` of each element. */
  def expm1(x: Array[Double]): Array[Double] = x.map(StrictMath.expm1)

  /**
   * `np.interp(x, xp, fp)`: the line through the points `(xp, fp)` read at `x`, `xp` ascending;
   * `fp`'s first value before the first point and its last after the last.
   */
  def interp(x: Double, xp: Array[Double], fp: Array[Double]): Double =
    require(xp.nonEmpty, "array of sample points is empty")
    require(xp.length == fp.length, "fp and xp are not of the same length")
    val last = xp.length - 1
    if x.isNaN then x
    else if x < xp(0) then fp(0)
    else if x > xp(last) then fp(last)
    else
      val j = partitionPoint(xp)(_ <= x) - 1
      if j == last || xp(j) == x then fp(j)
      else
        val slope = (fp(j + 1) - fp(j)) / (xp(j + 1) - xp(j))
        val y     = slope * (x - xp(j)) + fp(j)
        if !y.isNaN then y
        else
          val again = slope * (x - xp(j + 1)) + fp(j + 1)
          if again.isNaN && fp(j) == fp(j + 1) then fp(j) else again

  /** `np.interp(x, xp, fp)` at each `x`. */
  def interp(x: Array[Double], xp: Array[Double], fp: Array[Double]): Array[Double] = x.map(interp(_, xp, fp))

  /**
   * `scipy.stats.rankdata(x, method=method)`: each element's place in the ascending order, from 1;
   * `method` is `average`, `min`, `max`, `dense` or `ordinal`. All NaN if any element is.
   */
  def rankdata(x: Array[Double], method: String): Array[Double] =
    require(Set("average", "min", "max", "dense", "ordinal")(method), s"unknown ranking method \"$method\"")
    if x.exists(_.isNaN) then Array.fill(x.length)(Double.NaN)
    else
      val at    = argsort(x)
      val ranks = new Array[Double](x.length)
      @annotation.tailrec
      def fill(from: Int, group: Int): Unit =
        if from < at.length then
          val found = at.indexWhere(i => x(i) != x(at(from)), from)
          val until = if found < 0 then at.length else found
          (from until until).foreach: place =>
            ranks(at(place)) = method match
              case "average" => 0.5 * (until + from + 1)
              case "min"     => from + 1.0
              case "max"     => until.toDouble
              case "dense"   => group.toDouble
              case _         => place + 1.0
          fill(until, group + 1)
      fill(0, 1)
      ranks

  /** `scipy.stats.rankdata(x)`: equal values share the mean of their places. */
  def rankdata(x: Array[Double]): Array[Double] = rankdata(x, "average")

  /** `np.corrcoef(a, b)[0, 1]`: the correlation of two series, by `Mat.corrcoef`. */
  def corrcoef(a: Array[Double], b: Array[Double]): Double =
    require(a.length == b.length, "corrcoef needs series of one length")
    val c = Mat.create(a ++ b, 2, a.length).corrcoef
    c(0, 1)

  /** `scipy.stats.spearmanr(a, b).statistic`: the correlation of the two series' ranks. */
  def spearmanr(a: Array[Double], b: Array[Double]): Double = corrcoef(rankdata(a), rankdata(b))

  /** The `scale` that makes [[median_abs_deviation]] estimate a normal sample's standard deviation. */
  val NORMAL_SCALE: Double = 0.6744897501960817

  /**
   * `scipy.stats.median_abs_deviation(x, scale=scale)`: the median distance from the median, over
   * `scale` ([[NORMAL_SCALE]] for SciPy's `"normal"`). NaN if any element is, or for an empty array.
   */
  def median_abs_deviation(x: Array[Double], scale: Double): Double =
    val centre = median(x)
    median(x.map(v => math.abs(v - centre))) / scale

  /** `scipy.stats.median_abs_deviation(x)`. */
  def median_abs_deviation(x: Array[Double]): Double = median_abs_deviation(x, 1.0)

  /** The median distance from the median of an ascending history, walking outward from the median. */
  private def madOfSorted(s: collection.IndexedSeq[Double]): Double =
    val n      = s.length
    val centre = medianOfSorted(s)
    val start  = s.indexWhere(_ >= centre) match
      case -1 => n
      case i  => i
    @annotation.tailrec
    def walk(left: Int, right: Int, taken: Int, before: Double, latest: Double): (Double, Double) =
      if taken > n / 2 then (before, latest)
      else
        val below = if left > 0 then math.abs(s(left - 1) - centre) else Double.NaN
        val above = if right < n then math.abs(s(right) - centre) else Double.NaN
        if left > 0 && (right >= n || below <= above) then walk(left - 1, right, taken + 1, latest, below)
        else if right < n then walk(left, right + 1, taken + 1, latest, above)
        else (before, latest)
    val (before, latest) = walk(start, start, 0, 0.0, 0.0)
    if n % 2 == 1 then mean(Array(latest)) else mean(Array(before, latest))

  /** One statistic of each growing prefix of `x`, NaN until the prefix holds `minPeriods`. */
  private def expanding(x: Array[Double], minPeriods: Int)(read: collection.IndexedSeq[Double] => Double): Array[Double] =
    val history = collection.mutable.ArrayBuffer.empty[Double]
    var hasNaN  = false
    Array.tabulate(x.length): i =>
      val v = x(i)
      if v.isNaN then hasNaN = true
      else
        val at = history.indexWhere(_ > v) match
          case -1 => history.length
          case j  => j
        history.insert(at, v)
      if i + 1 < minPeriods || hasNaN then Double.NaN else read(history)

  /**
   * pandas `x.expanding(min_periods).median()`: the median of `x(0..i)` at each `i`, NaN before
   * `min_periods` elements. One ordered insertion a step, no sort; NaN from the first NaN on.
   */
  def expanding_median(x: Array[Double], min_periods: Int): Array[Double] =
    expanding(x, min_periods)(medianOfSorted)

  /** [[median_abs_deviation]] (scale 1) of `x(0..i)` at each `i`, NaN before `min_periods` elements. */
  def expanding_mad(x: Array[Double], min_periods: Int): Array[Double] =
    expanding(x, min_periods)(madOfSorted)

  /**
   * `scipy.optimize.bisect(f, a, b, xtol=xtol, rtol=rtol, maxiter=maxiter)`. `None` if `f(a)` and
   * `f(b)` have the same sign, or the halving has not converged in `maxiter` steps.
   */
  def bisect(f: Double => Double, a: Double, b: Double, xtol: Double, rtol: Double, maxiter: Int): Option[Double] =
    val (fa, fb) = (f(a), f(b))
    def negative(v: Double): Boolean = java.lang.Double.doubleToRawLongBits(v) < 0
    @annotation.tailrec
    def halve(from: Double, width: Double, left: Int): Option[Double] =
      if left == 0 then None
      else
        val half   = width * 0.5
        val middle = from + half
        val fm     = f(middle)
        if fm == 0.0 || math.abs(half) < xtol + rtol * math.abs(middle) then Some(middle)
        else halve(if fm * fa >= 0.0 then middle else from, half, left - 1)
    if fa == 0.0 then Some(a)
    else if fb == 0.0 then Some(b)
    else if negative(fa) == negative(fb) then None
    else halve(a, b - a, maxiter)

  /** `scipy.optimize.bisect(f, a, b)`: a root of `f` between `a` and `b`, with SciPy's default tolerances. */
  def bisect(f: Double => Double, a: Double, b: Double): Option[Double] =
    bisect(f, a, b, 2e-12, 4.0 * math.ulp(1.0), 100)

  /** `np.packbits(bits)`: eight flags a byte, the first in the high bit, the last byte padded with zeros. */
  def packbits(bits: Array[Boolean]): Array[Byte] =
    bits.grouped(8).map(_.zipWithIndex.foldLeft(0)((byte, flag) => if flag._1 then byte | (0x80 >> flag._2) else byte).toByte).toArray

  /** `np.unpackbits(bytes)`: eight flags from each byte, high bit first. */
  def unpackbits(bytes: Array[Byte]): Array[Boolean] =
    bytes.flatMap(byte => Array.tabulate(8)(i => (byte & (0x80 >> i)) != 0))

  /** `np.unpackbits(bytes, count=count)`: the first `count` flags, padded with `false`. */
  def unpackbits(bytes: Array[Byte], count: Int): Array[Boolean] = unpackbits(bytes).take(count).padTo(count, false)

  /** `np.bitwise_count(x)`: the number of set bits in each element. */
  def bitwise_count(x: Array[Long]): Array[Int] = x.map(java.lang.Long.bitCount)

  /**
   * `np.take_along_axis(m, indices, axis)`: the elements `indices` names along `axis`, one for each
   * cell of `indices` — `m(indices(i, j), j)` for axis 0, `m(i, indices(i, j))` for axis 1.
   */
  def take_along_axis(m: Mat[Double], indices: Mat[Int], axis: Int): Mat[Double] =
    require(axis == 0 || axis == 1, s"axis must be 0 or 1, got $axis")
    val (rows, cols) = (indices.rows, indices.cols)
    require(if axis == 0 then cols == m.cols else rows == m.rows, "indices must match the matrix's other dimension")
    val picked = Array.tabulate(rows * cols): k =>
      val (i, j) = (k / cols, k % cols)
      if axis == 0 then m(indices(i, j), j) else m(i, indices(i, j))
    Mat.create(picked, rows, cols)
