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
 * Order is NumPy's: NaN sorts last, `-0.0` equals `0.0` (and comes first of the two out of
 * `sort`), and positions are stable (`np.sort`'s
 * values, `np.argsort(kind="stable")`'s positions). The Rust twin is `uni::np`.
 */
object np:

  /** NumPy's sort order: ascending, NaN last, `-0.0` equal to `0.0`. */
  private def order(a: Double, b: Double): Int =
    if a < b then -1
    else if a > b then 1
    else if a == b then 0
    else java.lang.Boolean.compare(a.isNaN, b.isNaN)

  /** An integer that orders as its double does: ascending, `-0.0` before `0.0`. */
  private def sortKey(v: Double): Long =
    val bits = java.lang.Double.doubleToRawLongBits(v)
    bits ^ ((bits >> 63) >>> 1)

  /** As [[sortKey]] with `-0.0` and `0.0` one key and every NaN the last key: NumPy's equality. */
  private def tieKey(v: Double): Long = if v.isNaN then Long.MaxValue else sortKey(v + 0.0)

  /** The positions `0 until n` in the order `notAfter` gives, equal ones in order of appearance: a merge sort on primitives. */
  private def sortedPositions(n: Int)(notAfter: (Int, Int) => Boolean): Array[Int] =
    val from = Array.range(0, n)
    val into = new Array[Int](n)
    def merge(src: Array[Int], dst: Array[Int], lo: Int, mid: Int, hi: Int): Unit =
      var (i, j, k) = (lo, mid, lo)
      while k < hi do
        if i < mid && (j >= hi || notAfter(src(i), src(j))) then
          dst(k) = src(i)
          i += 1
        else
          dst(k) = src(j)
          j += 1
        k += 1
    @annotation.tailrec
    def passes(src: Array[Int], dst: Array[Int], width: Int): Array[Int] =
      if width >= n then src
      else
        Iterator.range(0, n, 2 * width).foreach(lo => merge(src, dst, lo, math.min(lo + width, n), math.min(lo + 2 * width, n)))
        passes(dst, src, 2 * width)
    passes(from, into, 1)

  private def positionsByKey(keys: Array[Long]): Array[Int] = sortedPositions(keys.length)((i, j) => keys(i) <= keys(j))

  /** The slice length from which a pure function is mapped across cores. */
  private val ParallelFrom = 1 << 13

  /** `f` of each element; a long array across cores, each element still by the same `f`, so the same bits. */
  private def mapPure(x: Array[Double])(f: Double => Double): Array[Double] =
    val out = new Array[Double](x.length)
    if x.length < ParallelFrom then
      var i = 0
      while i < x.length do
        out(i) = f(x(i))
        i += 1
    else java.util.Arrays.parallelSetAll(out, i => f(x(i)))
    out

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

  /** `np.maximum(a, b)`: the larger, NaN if either is; of two equal values (the two zeros) the second, as NumPy's. */
  private def larger(a: Double, b: Double): Double = if a.isNaN || a > b then a else b

  /** `np.minimum(a, b)`: the smaller, NaN if either is; of two equal values the second. */
  private def smaller(a: Double, b: Double): Double = if a.isNaN || a < b then a else b

  private def clipped(v: Double, lo: Double, hi: Double): Double = if v < lo then lo else if v > hi then hi else v

  /** `np.clip(x, lo, hi)`. NaN stays NaN. */
  def clip(x: Array[Double], lo: Double, hi: Double): Array[Double] = x.map(clipped(_, lo, hi))

  /** `np.argsort(x, kind="stable")`: the positions that sort `x`, equal values in order of appearance. */
  def argsort(x: Array[Double]): Array[Int] = positionsByKey(x.map(tieKey))

  /** `np.argsort(-x, kind="stable")`: the positions from the largest value down, NaN last. */
  def argsort_desc(x: Array[Double]): Array[Int] = positionsByKey(x.map(v => tieKey(-v)))

  /** `np.sort(x)`: `-0.0` before `0.0`, NaN last. */
  def sort(x: Array[Double]): Array[Double] =
    val sorted = x.clone
    java.util.Arrays.sort(sorted)
    sorted

  /** `np.unique(x)`: the distinct values, ascending; every NaN is one value. */
  def unique(x: Array[Double]): Array[Double] =
    val sorted = sort(x)
    sorted.indices.filter(i => i == 0 || order(sorted(i - 1), sorted(i)) != 0).map(i => sorted(i)).toArray

  /** `np.lexsort(keys)`: the positions that sort by the LAST key, ties by the one before it; stable. */
  def lexsort(keys: Array[Double]*): Array[Int] =
    val n = keys.headOption.fold(0)(_.length)
    require(keys.forall(_.length == n), "lexsort needs keys of one length")
    val last = keys.reverse
    sortedPositions(n)((i, j) => last.iterator.map(k => order(k(i), k(j))).find(_ != 0).forall(_ < 0))

  /** The first position of `a` at which `holds` fails; `holds` is true on a prefix of `a`. */
  private def partitionPoint(a: Array[Double], n: Int)(holds: Double => Boolean): Int =
    @annotation.tailrec
    def narrow(lo: Int, hi: Int): Int =
      if lo >= hi then lo
      else
        val mid = (lo + hi) >>> 1
        if holds(a(mid)) then narrow(mid + 1, hi) else narrow(lo, mid)
    narrow(0, n)

  private def partitionPoint(a: Array[Double])(holds: Double => Boolean): Int = partitionPoint(a, a.length)(holds)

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

  /** [[searchsorted]] over any ordered type (dates, positions, text): where `v` would go in the ascending `a`. */
  def searchsorted_ord[T](a: IndexedSeq[T], v: T, side: String)(using ord: Ordering[T]): Int =
    require(side == "left" || side == "right", s"""side must be "left" or "right", got "$side"""")
    @annotation.tailrec
    def narrow(lo: Int, hi: Int): Int =
      if lo >= hi then lo
      else
        val mid   = (lo + hi) >>> 1
        val goesAfter = if side == "left" then ord.lt(a(mid), v) else ord.lteq(a(mid), v)
        if goesAfter then narrow(mid + 1, hi) else narrow(lo, mid)
    narrow(0, a.length)

  /** NumPy's pairwise sum of the values `at(from) until at(until)`. */
  private def pairwiseBy(from: Int, until: Int)(at: Int => Double): Double =
    val n = until - from
    if n < 8 then
      var s = 0.0
      var i = from
      while i < until do
        s += at(i)
        i += 1
      s
    else if n <= 128 then
      val r     = Array.tabulate(8)(j => at(from + j))
      val whole = from + n - n % 8
      var i     = from + 8
      while i < whole do
        var j = 0
        while j < 8 do
          r(j) += at(i + j)
          j += 1
        i += 8
      var s = ((r(0) + r(1)) + (r(2) + r(3))) + ((r(4) + r(5)) + (r(6) + r(7)))
      while i < until do
        s += at(i)
        i += 1
      s
    else
      val half = n / 2 - (n / 2) % 8
      pairwiseBy(from, from + half)(at) + pairwiseBy(from + half, until)(at)

  /** NumPy's pairwise sum of `a(from) until a(until)`. */
  private def pairwise(a: Array[Double], from: Int, until: Int): Double = pairwiseBy(from, until)(i => a(i))

  /** `np.sum(x)`, in NumPy's pairwise order. */
  def sum(x: Array[Double]): Double = 0.0 + pairwise(x, 0, x.length)

  /** `np.mean(x)`. NaN for an empty array. */
  def mean(x: Array[Double]): Double = sum(x) / x.length

  /** `np.var(x, ddof=ddof)`: the squared deviations summed over `length - ddof`. */
  def `var`(x: Array[Double], ddof: Int): Double =
    val centre = mean(x)
    val squares = pairwiseBy(0, x.length): i =>
      val d = x(i) - centre
      d * d
    (0.0 + squares) / math.max(x.length - ddof, 0)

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
  def nansum(x: Array[Double]): Double = 0.0 + pairwiseBy(0, x.length)(i => if x(i).isNaN then 0.0 else x(i))

  /** `np.nanmean(x)`: the mean of the elements that are not NaN. NaN when there are none. */
  def nanmean(x: Array[Double]): Double = nansum(x) / x.count(v => !v.isNaN)

  /** `np.max(x)`. NaN if any element is. */
  def max(x: Array[Double]): Double = x.reduceLeft(larger)

  /** `np.min(x)`. NaN if any element is. */
  def min(x: Array[Double]): Double = x.reduceLeft(smaller)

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
  private def medianOfSorted(sorted: Array[Double], n: Int): Double =
    if n == 0 then Double.NaN
    else if n % 2 == 1 then mean(Array(sorted(n / 2)))
    else mean(Array(sorted(n / 2 - 1), sorted(n / 2)))

  /** `np.median(x)`. NaN if any element is, or for an empty array. */
  def median(x: Array[Double]): Double =
    if x.exists(_.isNaN) then Double.NaN else medianOfSorted(sort(x), x.length)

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
  def maximum_accumulate(x: Array[Double]): Array[Double] = accumulate(x)(larger)

  /** `np.minimum.accumulate(x)`: the running minimum. NaN from the first NaN on. */
  def minimum_accumulate(x: Array[Double]): Array[Double] = accumulate(x)(smaller)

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
  def log(x: Array[Double]): Array[Double] = mapPure(x)(StrictMath.log)

  /** `np.log1p(x)`: `StrictMath.log1p`. */
  def log1p(x: Double): Double = StrictMath.log1p(x)

  /** `np.log1p(x)` of each element. */
  def log1p(x: Array[Double]): Array[Double] = mapPure(x)(StrictMath.log1p)

  /** `np.exp(x)`: `StrictMath.exp`. */
  def exp(x: Double): Double = StrictMath.exp(x)

  /** `np.exp(x)` of each element. */
  def exp(x: Array[Double]): Array[Double] = mapPure(x)(StrictMath.exp)

  /** `np.expm1(x)`: `StrictMath.expm1`. */
  def expm1(x: Double): Double = StrictMath.expm1(x)

  /** `np.expm1(x)` of each element. */
  def expm1(x: Array[Double]): Array[Double] = mapPure(x)(StrictMath.expm1)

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

  /**
   * The `k`-th smallest (from 0) distance from `centre` among the ascending `s(0) until s(n)`, `split`
   * the first position not below `centre`: found by halving, the distances growing away from `split`.
   */
  private def kthDistance(s: Array[Double], n: Int, centre: Double, split: Int, k: Int): Double =
    def below(i: Int): Double = math.abs(s(split - 1 - i) - centre)
    def above(i: Int): Double = math.abs(s(split + i) - centre)
    @annotation.tailrec
    def narrow(lo: Int, hi: Int): Int =
      if lo >= hi then lo
      else
        val take = (lo + hi) / 2
        if below(take) < above(k - take) then narrow(take + 1, hi) else narrow(lo, take)
    val taken = narrow(math.max(k + 1 - (n - split), 0), math.min(k + 1, split))
    if taken > 0 && k + 1 > taken then math.max(below(taken - 1), above(k - taken))
    else if taken > 0 then below(taken - 1)
    else above(k - taken)

  /** The median distance from the median of the ascending `s(0) until s(n)`. */
  private def madOfSorted(s: Array[Double], n: Int): Double =
    val centre = medianOfSorted(s, n)
    val split  = partitionPoint(s, n)(_ < centre)
    val upper  = kthDistance(s, n, centre, split, n / 2)
    if n % 2 == 1 then mean(Array(upper)) else mean(Array(kthDistance(s, n, centre, split, n / 2 - 1), upper))

  /**
   * One statistic of each growing prefix of `x`, NaN until the prefix holds `minPeriods`; the history
   * kept in order by insertion.
   */
  private def expanding(x: Array[Double], minPeriods: Int)(read: (Array[Double], Int) => Double): Array[Double] =
    val history = new Array[Double](x.length)
    var held    = 0
    var hasNaN  = false
    Array.tabulate(x.length): i =>
      val v = x(i)
      if v.isNaN then hasNaN = true
      else
        val at = partitionPoint(history, held)(_ <= v)
        System.arraycopy(history, at, history, at + 1, held - at)
        history(at) = v
        held += 1
      if i + 1 < minPeriods || hasNaN then Double.NaN else read(history, held)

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
   * One statistic of the `window` elements ending at each `i`, read from them in ascending order; NaN
   * while they number fewer than `minPeriods` or hold a NaN.
   */
  private def rolling(x: Array[Double], window: Int, minPeriods: Int)(read: (Array[Double], Int) => Double): Array[Double] =
    require(minPeriods >= 1 && minPeriods <= window, s"min_periods $minPeriods must be from 1 to the window $window")
    val sorted = new Array[Double](math.min(window, x.length))
    var held   = 0
    var nans   = 0
    Array.tabulate(x.length): i =>
      if i >= window then
        val gone = x(i - window)
        if gone.isNaN then nans -= 1
        else
          val at = partitionPoint(sorted, held)(java.lang.Double.compare(_, gone) < 0)
          System.arraycopy(sorted, at + 1, sorted, at, held - at - 1)
          held -= 1
      val v = x(i)
      if v.isNaN then nans += 1
      else
        val at = partitionPoint(sorted, held)(java.lang.Double.compare(_, v) <= 0)
        System.arraycopy(sorted, at, sorted, at + 1, held - at)
        sorted(at) = v
        held += 1
      if nans > 0 || math.min(i + 1, window) < minPeriods then Double.NaN else read(sorted, held)

  /**
   * pandas `x.rolling(window, min_periods).median()` on data without NaN: the median of the `window`
   * elements ending at `i`, the element at `i` included, NaN before `min_periods` of them. For the window
   * before each element, read the result one place earlier. A window that holds a NaN reads NaN.
   */
  def rolling_median(x: Array[Double], window: Int, min_periods: Int): Array[Double] =
    rolling(x, window, min_periods)(medianOfSorted)

  /**
   * [[median_abs_deviation]] (scale 1) of the `window` elements ending at each `i`, the element at `i`
   * included, NaN before `min_periods` of them.
   */
  def rolling_mad(x: Array[Double], window: Int, min_periods: Int): Array[Double] =
    rolling(x, window, min_periods)(madOfSorted)

  /**
   * `scipy.optimize.bisect(f, a, b, xtol=xtol, rtol=rtol, maxiter=maxiter)`. `None` if `f(a)` and
   * `f(b)` have the same sign, or the halving has not converged in `maxiter` steps. With both tolerances 0
   * it runs until the midpoint stops moving, the closest double the halving reaches.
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
        if fm == 0.0 || math.abs(half) < xtol + rtol * math.abs(middle) || middle == from then Some(middle)
        else halve(if fm * fa >= 0.0 then middle else from, half, left - 1)
    if fa == 0.0 then Some(a)
    else if fb == 0.0 then Some(b)
    else if negative(fa) == negative(fb) then None
    else halve(a, b - a, maxiter)

  /** `scipy.optimize.bisect(f, a, b)`: a root of `f` between `a` and `b`, with SciPy's default tolerances. */
  def bisect(f: Double => Double, a: Double, b: Double): Option[Double] =
    bisect(f, a, b, 2e-12, 4.0 * math.ulp(1.0), 100)

  /** The bit of its byte that flag `i` of eight takes: the high bit first for `"big"`, the low bit first for `"little"`. */
  private def bitPlace(bitorder: String): Int => Int =
    require(bitorder == "big" || bitorder == "little", s"bitorder must be \"big\" or \"little\", got \"$bitorder\"")
    if bitorder == "big" then i => 7 - i else i => i

  /** `np.packbits(bits)`: eight flags a byte, the first in the high bit, the last byte padded with zeros. */
  def packbits(bits: Array[Boolean]): Array[Byte] = packbits(bits, "big")

  /**
   * `np.packbits(bits, bitorder=bitorder)`: eight flags a byte, the first in the high bit (`"big"`) or the low bit
   * (`"little"`), the last byte padded with zeros.
   */
  def packbits(bits: Array[Boolean], bitorder: String): Array[Byte] =
    val place = bitPlace(bitorder)
    bits.grouped(8).map(_.zipWithIndex.foldLeft(0)((byte, flag) => if flag._1 then byte | (1 << place(flag._2)) else byte).toByte).toArray

  /** `np.unpackbits(bytes)`: eight flags from each byte, high bit first. */
  def unpackbits(bytes: Array[Byte]): Array[Boolean] = unpackbits(bytes, "big")

  /**
   * `np.unpackbits(bytes, bitorder=bitorder)`: eight flags from each byte, high bit first (`"big"`) or low bit first
   * (`"little"`). Low bit first on the bytes of 64-bit words gives flag `k` from bit `k % 64` of word `k / 64`.
   */
  def unpackbits(bytes: Array[Byte], bitorder: String): Array[Boolean] =
    val place = bitPlace(bitorder)
    bytes.flatMap(byte => Array.tabulate(8)(i => ((byte >> place(i)) & 1) != 0))

  /**
   * `np.unpackbits(m, axis=1, bitorder=bitorder)`: the flags of each row of a byte matrix, one row of flags for each
   * row of bytes.
   */
  def unpackbits_rows(rows: Array[Array[Byte]], bitorder: String): Array[Array[Boolean]] = rows.map(unpackbits(_, bitorder))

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

  /** `np.inf`. */
  val inf: Double = Double.PositiveInfinity

  /** `np.nan`. */
  val nan: Double = Double.NaN

  /** `np.pi`. */
  val pi: Double = math.Pi

  /** `np.e`. */
  val e: Double = math.E

  /** `np.float32`, for `np.zeros[np.float32](n)` and `np.astype[np.int64](x)`. */
  type float32 = Float

  /** `np.float64`. */
  type float64 = Double

  /** `np.int8`. */
  type int8 = Byte

  /** `np.int16`. */
  type int16 = Short

  /** `np.int32`. */
  type int32 = Int

  /** `np.int64`. */
  type int64 = Long

  /**
   * A type [[astype]] converts to, as NumPy's `astype` does: a float to an integer toward zero, a wider
   * integer to a narrower by wrapping, a number to `Boolean` as "not zero". A float outside an integer
   * type's range takes the nearest value of the type and NaN takes 0. The JVM has no unsigned types:
   * `np.uint8` is `Byte` and `np.uint64` is `Long`, the same bits.
   */
  trait Dtype[T]:
    def fromDouble(v: Double): T
    def fromLong(v: Long): T

  object Dtype:
    private def clamped(v: Double, lo: Long, hi: Long): Long = math.min(math.max(v.toLong, lo), hi)
    given Dtype[Double] with
      def fromDouble(v: Double): Double = v
      def fromLong(v: Long): Double     = v.toDouble
    given Dtype[Float] with
      def fromDouble(v: Double): Float = v.toFloat
      def fromLong(v: Long): Float     = v.toFloat
    given Dtype[Long] with
      def fromDouble(v: Double): Long = v.toLong
      def fromLong(v: Long): Long     = v
    given Dtype[Int] with
      def fromDouble(v: Double): Int = v.toInt
      def fromLong(v: Long): Int     = v.toInt
    given Dtype[Short] with
      def fromDouble(v: Double): Short = clamped(v, Short.MinValue, Short.MaxValue).toShort
      def fromLong(v: Long): Short     = v.toShort
    given Dtype[Byte] with
      def fromDouble(v: Double): Byte = clamped(v, Byte.MinValue, Byte.MaxValue).toByte
      def fromLong(v: Long): Byte     = v.toByte
    given Dtype[Boolean] with
      def fromDouble(v: Double): Boolean = v != 0.0
      def fromLong(v: Long): Boolean     = v != 0L

  /** `x.astype(T)`: each element as a `T`, `np.astype[np.float32](x)`. */
  def astype[T: ClassTag]: AsType[T] = new AsType[T]

  /** The second half of `np.astype[T](x)`, so that only the target type is written. */
  final class AsType[T: ClassTag]:
    def apply[S](x: Array[S])(using source: Numeric[S], to: Dtype[T]): Array[T] =
      source match
        case _: Integral[?] => x.map(v => to.fromLong(source.toLong(v)))
        case _              => x.map(v => to.fromDouble(source.toDouble(v)))
    def apply(x: Array[Boolean])(using to: Dtype[T]): Array[T] = x.map(v => to.fromLong(if v then 1L else 0L))

  /** `np.array(x)`: a copy. */
  def array[T](x: Array[T]): Array[T] = x.clone

  /** `np.asarray(x)`: the array itself. */
  def asarray[T](x: Array[T]): Array[T] = x

  /** `np.zeros(n, dtype=T)`. */
  def zeros[T: ClassTag](n: Int): Array[T] = new Array[T](n)

  /** `np.ones(n, dtype=T)`. */
  def ones[T: ClassTag](n: Int)(using to: Dtype[T]): Array[T] = Array.fill(n)(to.fromLong(1L))

  /** `np.full(n, value)`. */
  def full[T: ClassTag](n: Int, value: T): Array[T] = Array.fill(n)(value)

  /** `np.zeros_like(x)`. */
  def zeros_like[T: ClassTag](x: Array[T]): Array[T] = zeros[T](x.length)

  /** `np.ones_like(x)`. */
  def ones_like[T: ClassTag](x: Array[T])(using Dtype[T]): Array[T] = ones[T](x.length)

  /** `np.full_like(x, value)`. */
  def full_like[T: ClassTag](x: Array[T], value: T): Array[T] = full(x.length, value)

  /** `np.arange(stop)`: the positions `0 until stop`. */
  def arange(stop: Int): Array[Int] = Array.range(0, stop)

  /** `np.arange(start, stop, step)` of floats: steps of NumPy's own size while short of `stop`. */
  def arange(start: Double, stop: Double, step: Double): Array[Double] =
    require(step != 0.0, "arange needs a step that is not zero")
    val count = math.max(math.ceil((stop - start) / step), 0.0).toInt
    val delta = (start + step) - start
    Array.tabulate(count)(i => start + i * delta)

  /** `np.linspace(start, stop, num)`: `num` evenly spaced values, both ends included. */
  def linspace(start: Double, stop: Double, num: Int): Array[Double] =
    if num < 2 then Array.fill(num)(start)
    else
      val step = (stop - start) / (num - 1)
      Array.tabulate(num)(i => if i == num - 1 then stop else i * step + start)

  /** `np.isfinite(x)`. */
  def isfinite(x: Double): Boolean = !x.isNaN && !x.isInfinite

  /** `np.isfinite(x)` of each element. */
  def isfinite(x: Array[Double]): Array[Boolean] = x.map(isfinite)

  /** `np.isnan(x)`. */
  def isnan(x: Double): Boolean = x.isNaN

  /** `np.isnan(x)` of each element. */
  def isnan(x: Array[Double]): Array[Boolean] = x.map(_.isNaN)

  /** `np.isinf(x)`. */
  def isinf(x: Double): Boolean = x.isInfinite

  /** `np.isinf(x)` of each element. */
  def isinf(x: Array[Double]): Array[Boolean] = x.map(_.isInfinite)

  /** `np.sqrt(x)`. */
  def sqrt(x: Double): Double = math.sqrt(x)

  /** `np.sqrt(x)` of each element. */
  def sqrt(x: Array[Double]): Array[Double] = x.map(math.sqrt)

  /** `np.abs(x)`. */
  def abs(x: Double): Double = math.abs(x)

  /** `np.abs(x)` of each element. */
  def abs(x: Array[Double]): Array[Double] = x.map(math.abs)

  /** `np.square(x)`. */
  def square(x: Double): Double = x * x

  /** `np.square(x)` of each element. */
  def square(x: Array[Double]): Array[Double] = x.map(v => v * v)

  /** `np.sign(x)`: -1, 0 or 1, and NaN for NaN. */
  def sign(x: Double): Double = if x > 0.0 then 1.0 else if x < 0.0 then -1.0 else if x == 0.0 then 0.0 else x

  /** `np.sign(x)` of each element. */
  def sign(x: Array[Double]): Array[Double] = x.map(sign)

  /** `np.maximum(a, b)`: the larger of each pair, NaN if either is. */
  def maximum(a: Array[Double], b: Array[Double]): Array[Double] =
    require(a.length == b.length, "the operands differ in length")
    Array.tabulate(a.length)(i => larger(a(i), b(i)))

  /** `np.maximum(a, b)` against one value. */
  def maximum(a: Array[Double], b: Double): Array[Double] = a.map(larger(_, b))

  /** `np.minimum(a, b)`: the smaller of each pair, NaN if either is. */
  def minimum(a: Array[Double], b: Array[Double]): Array[Double] =
    require(a.length == b.length, "the operands differ in length")
    Array.tabulate(a.length)(i => smaller(a(i), b(i)))

  /** `np.minimum(a, b)` against one value. */
  def minimum(a: Array[Double], b: Double): Array[Double] = a.map(smaller(_, b))

  /** `np.maximum(x, b, out=x)`. */
  def maximum_inplace(x: Array[Double], b: Double): Unit = x.indices.foreach(i => x(i) = larger(x(i), b))

  /** `np.minimum(x, b, out=x)`. */
  def minimum_inplace(x: Array[Double], b: Double): Unit = x.indices.foreach(i => x(i) = smaller(x(i), b))

  /** `np.clip(x, lo, hi, out=x)`. */
  def clip_inplace(x: Array[Double], lo: Double, hi: Double): Unit = x.indices.foreach(i => x(i) = clipped(x(i), lo, hi))

  /** `x[mask]`, `np.compress(mask, x)`: the elements where `mask` holds. */
  def compress[T: ClassTag](mask: Array[Boolean], x: Array[T]): Array[T] =
    require(mask.length == x.length, "the mask is not of the array's length")
    x.indices.filter(i => mask(i)).map(i => x(i)).toArray

  /** `x[mask] = v`, `np.putmask(x, mask, v)`: `v` written wherever `mask` holds. */
  def putmask[T](x: Array[T], mask: Array[Boolean], v: T): Unit =
    require(mask.length == x.length, "the mask is not of the array's length")
    x.indices.foreach(i => if mask(i) then x(i) = v)

  /** `np.putmask(x, mask, values)`: `values`' element at the same position written wherever `mask` holds. */
  @annotation.targetName("putmaskArray")
  def putmask[T](x: Array[T], mask: Array[Boolean], values: Array[T]): Unit =
    require(mask.length == x.length && values.length == x.length, "the mask and the values are not of the array's length")
    x.indices.foreach(i => if mask(i) then x(i) = values(i))

  /** `x[mask] = values`: the next of `values` written at each position where `mask` holds. */
  def place[T](x: Array[T], mask: Array[Boolean], values: Array[T]): Unit =
    require(mask.length == x.length, "the mask is not of the array's length")
    val held = x.indices.filter(i => mask(i))
    require(held.length == values.length, s"the mask holds at ${held.length} positions, not at one for each value")
    held.indices.foreach(k => x(held(k)) = values(k))

  /** `x.any()`. */
  def any(x: Array[Boolean]): Boolean = x.contains(true)

  /** `x.all()`. */
  def all(x: Array[Boolean]): Boolean = !x.contains(false)

  /** `np.count_nonzero(x)`. */
  def count_nonzero(x: Array[Double]): Int = x.count(_ != 0.0)

  /** `np.count_nonzero(x)`. */
  def count_nonzero(x: Array[Boolean]): Int = x.count(identity)

  /** `np.append(a, v)`: `a` followed by one value. */
  def append[T: ClassTag](a: Array[T], v: T): Array[T] = a :+ v

  /** `np.append(a, b)`: `a` followed by `b`. */
  @annotation.targetName("appendArray")
  def append[T: ClassTag](a: Array[T], b: Array[T]): Array[T] = a ++ b

  /** `np.hstack([a, b, ...])` of one-dimensional arrays: [[concatenate]]. */
  def hstack[T: ClassTag](parts: Array[T]*): Array[T] = Array.concat(parts*)

  /** `np.stack(parts, axis)`: the series as the rows (`axis` 0) or the columns (`axis` 1) of a matrix. */
  def stack(parts: Seq[Array[Double]], axis: Int): Mat[Double] =
    require(axis == 0 || axis == 1, s"axis must be 0 or 1, got $axis")
    val n = parts.headOption.fold(0)(_.length)
    require(parts.forall(_.length == n), "all input arrays must have the same shape")
    if axis == 0 then Mat.create(Array.concat(parts*), parts.length, n)
    else Mat.create(Array.tabulate(n * parts.length)(k => parts(k % parts.length)(k / parts.length)), n, parts.length)

  /** `np.vstack(parts)`: the series as the rows of a matrix. */
  def vstack(parts: Array[Double]*): Mat[Double] = stack(parts, 0)

  /** `np.column_stack(parts)`: the series as the columns of a matrix. */
  def column_stack(parts: Array[Double]*): Mat[Double] = stack(parts, 1)

  /** `np.expand_dims(x, axis)`, `x[None, :]` (`axis` 0, one row) and `x[:, None]` (`axis` 1, one column). */
  def expand_dims(x: Array[Double], axis: Int): Mat[Double] =
    require(axis == 0 || axis == 1, s"axis must be 0 or 1, got $axis")
    if axis == 0 then Mat.create(x.clone, 1, x.length) else Mat.create(x.clone, x.length, 1)

  /**
   * `math.fsum(x)`: the sum rounded once, as if added exactly. NaN if any element is; an infinity if
   * the sum holds infinities of one sign.
   */
  def fsum(x: Array[Double]): Double =
    if x.exists(v => v.isNaN || v.isInfinite) then x.filter(v => v.isNaN || v.isInfinite).sum
    else
      val partials = new Array[Double](x.length + 1)
      var held     = 0
      x.foreach: value =>
        var v    = value
        var kept = 0
        var i    = 0
        while i < held do
          val p        = partials(i)
          val (big, small) = if math.abs(v) < math.abs(p) then (p, v) else (v, p)
          val hi       = big + small
          val lo       = small - (hi - big)
          if lo != 0.0 then
            partials(kept) = lo
            kept += 1
          v = hi
          i += 1
        partials(kept) = v
        held = kept + 1
      if held == 0 then 0.0
      else
        @annotation.tailrec
        def fold(n: Int, hi: Double): (Int, Double, Double) =
          if n == 0 then (0, hi, 0.0)
          else
            val p    = partials(n - 1)
            val next = hi + p
            val lo   = p - (next - hi)
            if lo != 0.0 then (n - 1, next, lo) else fold(n - 1, next)
        val (left, hi, lo) = fold(held - 1, partials(held - 1))
        val halfway        = left > 0 && ((lo < 0.0 && partials(left - 1) < 0.0) || (lo > 0.0 && partials(left - 1) > 0.0))
        if halfway && lo * 2.0 == (hi + lo * 2.0) - hi then hi + lo * 2.0 else hi

  /** `statistics.fmean(x)`: [[fsum]] over the length. NaN for an empty array. */
  def fmean(x: Array[Double]): Double = fsum(x) / x.length

  /**
   * `statistics.quantiles(x, n=n)`: the `n - 1` cut points that divide `x` into `n` groups of equal
   * probability, by Python's default exclusive method.
   */
  def quantiles(x: Array[Double], n: Int): Array[Double] =
    require(n >= 1, "n must be at least 1")
    require(x.length >= 2, "must have at least two data points")
    val sorted = sort(x)
    val len    = sorted.length
    Array.tabulate(n - 1): k =>
      val i     = k + 1L
      val j     = math.min(math.max(i * (len + 1) / n, 1L), len - 1L).toInt
      val delta = (i * (len + 1) - j.toLong * n).toDouble
      (sorted(j - 1) * (n - delta) + sorted(j) * delta) / n

  /** `itertools.combinations(x, k)`: every choice of `k` elements, in the order of their positions. */
  def combinations[T: ClassTag](x: Array[T], k: Int): Iterator[Array[T]] =
    val n = x.length
    def following(at: Vector[Int]): Option[Vector[Int]] =
      (k - 1 to 0 by -1).find(i => at(i) != i + n - k).map: i =>
        at.take(i) ++ Vector.tabulate(k - i)(d => at(i) + 1 + d)
    if k > n then Iterator.empty
    else Iterator.unfold(Option(Vector.range(0, k)))(_.map(at => (at.map(i => x(i)).toArray, following(at))))

  private def bytesOf(count: Int)(write: java.nio.ByteBuffer => Unit): Array[Byte] =
    val buffer = java.nio.ByteBuffer.allocate(count).order(java.nio.ByteOrder.LITTLE_ENDIAN)
    write(buffer)
    buffer.array

  /** `x.tobytes()`: the elements' bytes in order, little-endian. Equal arrays give equal keys. */
  def tobytes(x: Array[Double]): Array[Byte] = bytesOf(8 * x.length)(b => x.foreach(b.putDouble))

  /** `x.tobytes()` of 32-bit floats. */
  def tobytes(x: Array[Float]): Array[Byte] = bytesOf(4 * x.length)(b => x.foreach(b.putFloat))

  /** `x.tobytes()` of 64-bit integers. */
  def tobytes(x: Array[Long]): Array[Byte] = bytesOf(8 * x.length)(b => x.foreach(b.putLong))

  /** `x.tobytes()` of 32-bit integers. */
  def tobytes(x: Array[Int]): Array[Byte] = bytesOf(4 * x.length)(b => x.foreach(b.putInt))

  /** `x.tobytes()` of 16-bit integers. */
  def tobytes(x: Array[Short]): Array[Byte] = bytesOf(2 * x.length)(b => x.foreach(b.putShort))

  /** `x.tobytes()` of bytes: a copy. */
  def tobytes(x: Array[Byte]): Array[Byte] = x.clone

  /** `x.view(np.uint8)`: [[tobytes]], a copy where NumPy's is a view. */
  def view_u8(x: Array[Double]): Array[Byte] = tobytes(x)

  /** `f` of every lane along `axis` (columns for 0, rows for 1), the results laid along the same axis. */
  private def along(m: Mat[Double], axis: Int)(f: Array[Double] => Array[Double]): Mat[Double] =
    require(axis == 0 || axis == 1, s"axis must be 0 or 1, got $axis")
    val lanes  = if axis == 0 then m.cols else m.rows
    val mapped = Vector.tabulate(lanes): k =>
      f(if axis == 0 then Array.tabulate(m.rows)(i => m(i, k)) else Array.tabulate(m.cols)(j => m(k, j)))
    val length = mapped.headOption.fold(0)(_.length)
    if axis == 0 then Mat.create(Array.tabulate(length * lanes)(c => mapped(c % lanes)(c / lanes)), length, lanes)
    else Mat.create(Array.concat(mapped*), lanes, length)

  /** `np.maximum.accumulate(m, axis)`: down each column (axis 0) or along each row (axis 1). */
  def maximum_accumulate(m: Mat[Double], axis: Int): Mat[Double] = along(m, axis)(maximum_accumulate)

  /** `np.minimum.accumulate(m, axis)`. */
  def minimum_accumulate(m: Mat[Double], axis: Int): Mat[Double] = along(m, axis)(minimum_accumulate)

  /** `np.add.reduceat(m, indices, axis)`: of each column (axis 0) or row (axis 1). */
  def add_reduceat(m: Mat[Double], indices: Array[Int], axis: Int): Mat[Double] = along(m, axis)(add_reduceat(_, indices))

  /** `np.maximum.reduceat(m, indices, axis)`. */
  def maximum_reduceat(m: Mat[Double], indices: Array[Int], axis: Int): Mat[Double] = along(m, axis)(maximum_reduceat(_, indices))

  /**
   * `scipy.optimize.nnls(a, b)`: the `x >= 0` that minimises `‖a·x − b‖`, and that norm. Lawson and
   * Hanson's active-set method over `Mat.lstsq`, so it agrees with SciPy to the tolerance of a
   * least-squares solve, not to the bit.
   */
  def nnls(a: Mat[Double], b: Array[Double]): (Array[Double], Double) =
    val (m, n) = (a.rows, a.cols)
    require(b.length == m, "b must have one element for each row of a")
    def residual(x: Array[Double]): Array[Double] =
      Array.tabulate(m)(i => b(i) - (0 until n).foldLeft(0.0)((s, j) => s + a(i, j) * x(j)))
    val columnScale = (0 until n).map(j => (0 until m).foldLeft(0.0)((s, i) => s + math.abs(a(i, j)))).foldLeft(0.0)(math.max)
    val tolerance   = 10.0 * math.ulp(1.0) * columnScale * math.max(m, n)
    val target      = Mat.create(b.clone, m, 1)
    val limit       = 3 * math.max(n, 1)

    /** Solves on the passive columns, stepping back to the boundary while any goes negative. */
    @annotation.tailrec
    def settle(x: Array[Double], passive: Set[Int], left: Int): (Array[Double], Set[Int]) =
      if left == 0 then (x, passive)
      else
        val columns = passive.toArray.sorted
        val solved  = Mat.create(Array.tabulate(m * columns.length)(k => a(k / columns.length, columns(k % columns.length))), m, columns.length).lstsq(target)._1
        val trial   = new Array[Double](n)
        columns.indices.foreach(row => trial(columns(row)) = solved(row, 0))
        if columns.forall(k => trial(k) > 0.0) then (trial, passive)
        else
          val step  = columns.filter(k => trial(k) <= 0.0).map(k => x(k) / (x(k) - trial(k))).foldLeft(Double.PositiveInfinity)(math.min)
          val moved = x.clone
          columns.foreach(k => moved(k) = x(k) + step * (trial(k) - x(k)))
          val gone  = columns.filter(k => moved(k) <= tolerance)
          gone.foreach(k => moved(k) = 0.0)
          settle(moved, passive -- gone, left - 1)

    @annotation.tailrec
    def enter(x: Array[Double], passive: Set[Int], left: Int): Array[Double] =
      if left == 0 then x
      else
        val r        = residual(x)
        val entering = (0 until n).filterNot(passive).map(j => (j, (0 until m).foldLeft(0.0)((s, i) => s + a(i, j) * r(i))))
          .foldLeft(Option.empty[(Int, Double)])((best, c) => if best.exists(_._2 >= c._2) then best else Some(c))
        entering match
          case Some((j, steepest)) if steepest > tolerance =>
            val (next, kept) = settle(x, passive + j, limit)
            enter(next, kept, left - 1)
          case _ => x

    val x = enter(new Array[Double](n), Set.empty, limit)
    (x, math.sqrt(residual(x).foldLeft(0.0)((s, v) => s + v * v)))

  /** An array as a `.npy` file holds it: its shape and its elements in row order. */
  final case class NpArray(shape: Vector[Int], data: Array[Double]):
    /** The array as a matrix: one row for a one-dimensional array. */
    def toMat: Mat[Double] =
      require(shape.length <= 2, "a matrix has at most two dimensions")
      shape match
        case Vector(rows, cols) => Mat.create(data.clone, rows, cols)
        case _                  => Mat.create(data.clone, 1, data.length)

  object NpArray:
    def apply(x: Array[Double]): NpArray = NpArray(Vector(x.length), x)
    def apply(m: Mat[Double]): NpArray =
      NpArray(Vector(m.rows, m.cols), Array.tabulate(m.rows * m.cols)(k => m(k / m.cols, k % m.cols)))

  private def invalid(message: String): java.io.IOException = new java.io.IOException(message)

  /** The bytes of a `.npy` file holding `array` as `float64`. */
  private def npyBytes(array: NpArray): Array[Byte] =
    val shape  = if array.shape.length == 1 then s"(${array.shape.head},)" else array.shape.mkString("(", ", ", ")")
    val start  = s"{'descr': '<f8', 'fortran_order': False, 'shape': $shape, }"
    val header = (start + " " * (64 - (10 + start.length + 1) % 64) + "\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII)
    val buffer = java.nio.ByteBuffer.allocate(10 + header.length + 8 * array.data.length).order(java.nio.ByteOrder.LITTLE_ENDIAN)
    buffer.put(Array[Byte](0x93.toByte, 'N', 'U', 'M', 'P', 'Y', 1, 0)).putShort(header.length.toShort).put(header)
    array.data.foreach(buffer.putDouble)
    buffer.array

  /** The text of `key`'s value in a `.npy` header. */
  private def headerValue(header: String, key: String): String =
    val at = header.indexOf(key)
    if at < 0 then throw invalid(s"no $key in the .npy header")
    val rest = header.substring(at + key.length).dropWhile(c => c == ':' || c == ' ')
    val end  = if rest.startsWith("(") then rest.indexOf(')') + 1 else rest.indexOf(',')
    if end <= 0 then throw invalid(s"no value for $key in the .npy header")
    rest.substring(0, end).trim

  /** The array a `.npy` file's bytes hold, any NumPy number type read as `Double`. */
  private def parseNpy(bytes: Array[Byte]): NpArray =
    val magic = Array[Byte](0x93.toByte, 'N', 'U', 'M', 'P', 'Y')
    if bytes.length < 12 || !bytes.take(6).sameElements(magic) then throw invalid("not a .npy file")
    val buffer          = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
    val (start, length) = if bytes(6) == 1 then (10, buffer.getShort(8) & 0xffff) else (12, buffer.getInt(8))
    if start + length > bytes.length then throw invalid("a truncated .npy header")
    val header = new String(bytes, start, length, java.nio.charset.StandardCharsets.US_ASCII)
    if headerValue(header, "'fortran_order'") != "False" then throw invalid("column-ordered (Fortran) arrays are not read")
    val shape = headerValue(header, "'shape'").filterNot(c => c == '(' || c == ')').split(',').map(_.trim).filter(_.nonEmpty).map(_.toInt).toVector
    val descr = headerValue(header, "'descr'").filterNot(_ == '\'')
    if descr.startsWith(">") then throw invalid(s"big-endian arrays ($descr) are not read")
    buffer.position(start + length)
    val reader: (Int, () => Double) = descr.dropWhile(c => c == '<' || c == '|' || c == '=') match
      case "f8"        => (8, () => buffer.getDouble)
      case "f4"        => (4, () => buffer.getFloat.toDouble)
      case "i8"        => (8, () => buffer.getLong.toDouble)
      case "u8"        => (8, () => java.lang.Long.toUnsignedString(buffer.getLong).toDouble)
      case "i4"        => (4, () => buffer.getInt.toDouble)
      case "u4"        => (4, () => (buffer.getInt & 0xffffffffL).toDouble)
      case "i2"        => (2, () => buffer.getShort.toDouble)
      case "u2"        => (2, () => (buffer.getShort & 0xffff).toDouble)
      case "i1"        => (1, () => buffer.get.toDouble)
      case "u1" | "b1" => (1, () => (buffer.get & 0xff).toDouble)
      case other       => throw invalid(s"arrays of NumPy type $other are not read")
    val (width, read) = reader
    val count         = shape.product
    if buffer.remaining != count * width then throw invalid(s"${buffer.remaining / width} elements for a shape of ${shape.mkString("(", ", ", ")")}")
    NpArray(shape, Array.fill(count)(read()))

  /** `np.save(path, x)`: one array as a `.npy` file of `float64`. */
  def save(path: java.nio.file.Path, array: NpArray): Unit = java.nio.file.Files.write(path, npyBytes(array)): Unit

  /** `np.savez(path, name=array, ...)`: the named arrays as an uncompressed `.npz` of `float64`. */
  def savez(path: java.nio.file.Path, arrays: (String, NpArray)*): Unit =
    val out = new java.util.zip.ZipOutputStream(java.nio.file.Files.newOutputStream(path))
    try
      out.setMethod(java.util.zip.ZipOutputStream.STORED)
      arrays.foreach: (name, array) =>
        val bytes = npyBytes(array)
        val crc   = new java.util.zip.CRC32
        crc.update(bytes)
        val entry = new java.util.zip.ZipEntry(s"$name.npy")
        entry.setSize(bytes.length)
        entry.setCompressedSize(bytes.length)
        entry.setCrc(crc.getValue)
        out.putNextEntry(entry)
        out.write(bytes)
        out.closeEntry()
    finally out.close()

  /**
   * `np.load(path)`: the arrays of a `.npz` by name, or the one array of a `.npy` as `arr_0`. A member
   * `np.savez_compressed` deflated is refused, as in the Rust twin.
   */
  def load(path: java.nio.file.Path): Map[String, NpArray] =
    val bytes = java.nio.file.Files.readAllBytes(path)
    if bytes.length >= 6 && bytes(0) == 0x93.toByte && bytes(1) == 'N' then Map("arr_0" -> parseNpy(bytes))
    else
      val zip = new java.util.zip.ZipFile(path.toFile)
      try
        import scala.jdk.CollectionConverters.*
        zip.entries.asScala.map: entry =>
          if entry.getMethod != java.util.zip.ZipEntry.STORED then
            throw invalid(s"${entry.getName} is compressed: write the file with np.savez, not np.savez_compressed")
          val in = zip.getInputStream(entry)
          try entry.getName.stripSuffix(".npy") -> parseNpy(in.readAllBytes())
          finally in.close()
        .toMap
      finally zip.close()

  /** `np.nanmax(x)`: the largest element that is not NaN. NaN when every element is. */
  def nanmax(x: Array[Double]): Double =
    require(x.nonEmpty, "zero-size array to reduction operation")
    x.iterator.filterNot(_.isNaN).reduceOption(larger).getOrElse(Double.NaN)

  /** `np.nanmin(x)`: the smallest element that is not NaN. NaN when every element is. */
  def nanmin(x: Array[Double]): Double =
    require(x.nonEmpty, "zero-size array to reduction operation")
    x.iterator.filterNot(_.isNaN).reduceOption(smaller).getOrElse(Double.NaN)

  /** `np.max(x, initial=initial)`: the largest of `initial` and the elements, so an empty array gives `initial`. */
  def max(x: Array[Double], initial: Double): Double = x.foldLeft(initial)(larger)

  /** `np.min(x, initial=initial)`: the smallest of `initial` and the elements. */
  def min(x: Array[Double], initial: Double): Double = x.foldLeft(initial)(smaller)

  /** Alias for `max` with a start value: the Rust twin's name. */
  def max_initial(x: Array[Double], initial: Double): Double = max(x, initial)

  /** Alias for `min` with a start value: the Rust twin's name. */
  def min_initial(x: Array[Double], initial: Double): Double = min(x, initial)

  /** What [[drawdown]] reads off a path in one pass: its deepest fall below its running high, its last value, and the count of points more than the limit below the high. */
  final case class Drawdown(deepest: Double, total: Double, below: Int)

  /**
   * One pass over the path `np.cumsum(steps)`, with no array made: its deepest fall below its running
   * high (`(np.maximum.accumulate(path) - path).max()`), its last value, and the count of points more
   * than `limit` below the high. The same bits as the NumPy expressions; all zero for no steps.
   */
  def drawdown(steps: Array[Double], limit: Double): Drawdown =
    var (deepest, total, high, below) = (0.0, 0.0, 0.0, 0)
    var i = 0
    while i < steps.length do
      total += steps(i)
      high = if i == 0 then total else larger(high, total)
      val depth = high - total
      deepest = if i == 0 then depth else larger(deepest, depth)
      if depth > limit then below += 1
      i += 1
    Drawdown(deepest, total, below)

  /** The deepest fall of the running sum of `steps` below its running high, in one pass. 0 for no steps. */
  def max_drawdown(steps: Array[Double]): Double = drawdown(steps, Double.PositiveInfinity).deepest

  /** The `count` bits of `words` from bit `at`, low bits first; bit `i` is bit `i % 64` of word `i / 64`. */
  private def bitsAt(words: Array[Long], at: Int, count: Int): Long =
    val (word, offset) = (at / 64, at % 64)
    val low  = words(word) >>> offset
    val both = if offset > 0 && word + 1 < words.length then low | (words(word + 1) << (64 - offset)) else low
    if count == 64 then both else both & ((1L << count) - 1)

  /**
   * `np.roll(x[from:], shift)` on packed bits: the `len` bits of `words` (bit `i` is bit `i % 64` of
   * word `i / 64`) with those from `from` on moved `shift` places later, wrapping within `from until len`;
   * the bits before `from` are clear in the result.
   */
  def roll_bits(words: Array[Long], len: Int, from: Int, shift: Int): Array[Long] =
    require(from <= len, s"the start $from is past the length $len")
    require(words.length >= (len + 63) / 64, s"$len bits need more words")
    val out  = new Array[Long]((len + 63) / 64)
    val span = len - from
    def copy(fromAt: Int, intoAt: Int, count: Int): Unit =
      var done = 0
      while done < count do
        val offset = (intoAt + done) % 64
        val take   = math.min(count - done, 64 - offset)
        out((intoAt + done) / 64) |= bitsAt(words, fromAt + done, take) << offset
        done += take
    if span > 0 then
      val later = Math.floorMod(shift, span)
      copy(from, from + later, span - later)
      copy(from + span - later, from, later)
    out

  /**
   * A path walked one step at a time from a start value, with what [[drawdown_from]] reads off it so
   * far: its current value, its highest value (the start included), the deepest fall below the running
   * high, and the count of points more than `limit` below the high. Each `push` returns the next state,
   * so any state is a snapshot a walk can resume from.
   */
  final case class DrawdownWalk(path: Double, high: Double, deepest: Double, below: Int, limit: Double):
    /** The walk after one more step. */
    def push(step: Double): DrawdownWalk =
      val next  = path + step
      val top   = larger(high, next)
      val depth = top - next
      DrawdownWalk(next, top, larger(deepest, depth), if depth > limit then below + 1 else below, limit)

    /** The walk so far as [[drawdown]] reports one. */
    def summary: Drawdown = Drawdown(deepest, path, below)

  object DrawdownWalk:
    /** A path at `start` with no step taken, counting points more than `limit` below the high. */
    def apply(start: Double, limit: Double): DrawdownWalk =
      val depth = start - start
      DrawdownWalk(start, start, depth, if depth > limit then 1 else 0, limit)

  /**
   * [[drawdown]] of a path that starts at `start` before its first step, the steps from any collection
   * or iterator: the NumPy expressions on `c = np.cumsum(np.concatenate(([start], steps)))`, so a first
   * step down is already a fall. One pass, no array made.
   */
  def drawdown_from(steps: IterableOnce[Double], start: Double, limit: Double): Drawdown =
    steps.iterator.foldLeft(DrawdownWalk(start, limit))(_.push(_)).summary
