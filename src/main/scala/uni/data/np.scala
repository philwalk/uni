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

  /** The double [[sortKey]] made `key` from. */
  private inline def fromSortKey(key: Long): Double = java.lang.Double.longBitsToDouble(key ^ ((key >> 63) >>> 1))

  /** As [[sortKey]] with `-0.0` and `0.0` one key and every NaN the last key: NumPy's equality. */
  private def tieKey(v: Double): Long = if v.isNaN then Long.MaxValue else sortKey(v + 0.0)

  /**
   * `pos` reordered so that their keys ascend, `ks(i)` the key of `pos(i)`, equal keys in the order `pos` has them: a radix
   * sort by byte, each key moved with its position. Both arrays may be reused.
   */
  private def radixSorted(ks: Array[Long], pos: Array[Int]): Array[Int] =
    val n      = pos.length
    val counts = new Array[Int](8 * 256)
    var i      = 0
    while i < n do
      val key = ks(i) ^ Long.MinValue
      var d   = 0
      while d < 8 do
        counts(d * 256 + ((key >>> (8 * d)) & 0xff).toInt) += 1
        d += 1
      i += 1
    var keys     = ks
    var places   = pos
    var toKeys   = new Array[Long](n)
    var toPlaces = new Array[Int](n)
    var d        = 0
    while d < 8 do
      val base  = d * 256
      var b     = 0
      var total = 0
      var one   = false
      while b < 256 do
        val count = counts(base + b)
        one ||= count == n
        counts(base + b) = total
        total += count
        b += 1
      if !one then
        scatter(keys, places, toKeys, toPlaces, counts, base, 8 * d)
        val sortedKeys   = toKeys
        val sortedPlaces = toPlaces
        toKeys = keys
        toPlaces = places
        keys = sortedKeys
        places = sortedPlaces
      d += 1
    places

  /**
   * One pass of a radix sort: each key of `ks` and its position in `pos` moved to the next slot `counts` holds for the
   * key's byte at `shift`, the bytes' slots counted from `base`. [[settled]] and [[radixSorted]] share it, so that the JIT
   * compiles it on short arrays for long ones.
   */
  private def scatter(ks: Array[Long], pos: Array[Int], toKs: Array[Long], toPos: Array[Int], counts: Array[Int], base: Int, shift: Int): Unit =
    var i = 0
    while i < ks.length do
      val key  = ks(i)
      val slot = base + (((key ^ Long.MinValue) >>> shift) & 0xff).toInt
      val at   = counts(slot)
      toKs(at) = key
      toPos(at) = pos(i)
      counts(slot) = at + 1
      i += 1

  /** As [[doubles]], of the keys the positions sort by. */
  private inline def longs(n: Int)(inline at: Int => Long): Array[Long] =
    val out = new Array[Long](n)
    var i   = 0
    while i < n do
      out(i) = at(i)
      i += 1
    out

  /** The length below which [[ordered]] sorts by [[settled]]. */
  private val SettleBelow = 1 << 13

  /**
   * `pos` reordered so that their keys ascend, `ks(i)` the key of `pos(i)`, equal keys in the order `pos` has them: placed
   * by the sixteen leading bits in which the keys differ, then settled by insertion. Keys crowded into few of those places
   * take [[radixSorted]]. Both arrays may be reused.
   */
  private def settled(ks: Array[Long], pos: Array[Int]): Array[Int] =
    val n      = pos.length
    var varied = 0L
    var i      = 0
    while i < n do
      varied |= ks(i) ^ ks(0)
      i += 1
    if varied == 0L then pos
    else
      val shift = math.max(0, 48 - java.lang.Long.numberOfLeadingZeros(varied))
      inline def placeOf(key: Long): Int = ((key ^ Long.MinValue) >>> shift).toInt
      val counts = new Array[Int](512)
      i = 0
      while i < n do
        val place = placeOf(ks(i))
        counts(place & 0xff) += 1
        counts(256 + ((place >>> 8) & 0xff)) += 1
        i += 1
      var b    = 0
      var low  = 0
      var high = 0
      while b < 256 do
        val l = counts(b)
        val h = counts(256 + b)
        counts(b) = low
        counts(256 + b) = high
        low += l
        high += h
        b += 1
      val byLow  = new Array[Long](n)
      val posLow = new Array[Int](n)
      scatter(ks, pos, byLow, posLow, counts, 0, shift)
      scatter(byLow, posLow, ks, pos, counts, 256, shift + 8)
      val budget = 8L * n
      var moved  = 0L
      i = 1
      while i < n && moved <= budget do
        val key = ks(i)
        if ks(i - 1) > key then
          val at = pos(i)
          var j  = i - 1
          while j >= 0 && ks(j) > key do
            ks(j + 1) = ks(j)
            pos(j + 1) = pos(j)
            j -= 1
          ks(j + 1) = key
          pos(j + 1) = at
          moved += i - 1 - j
        i += 1
      if i == n then pos else radixSorted(ks, pos)

  /** `start`'s positions reordered so that their keys ascend, equal keys in the order `start` has them; may reuse `start`. */
  private inline def ordered(start: Array[Int])(inline key: Int => Long): Array[Int] =
    val n = start.length
    if n < 2 then start
    else
      val ks = longs(n)(i => key(start(i)))
      if n < SettleBelow then settled(ks, start) else radixSorted(ks, start)

  /** `at` of each position `0 until n`, in a loop on primitives. */
  private inline def doubles(n: Int)(inline at: Int => Double): Array[Double] =
    val out = new Array[Double](n)
    var i   = 0
    while i < n do
      out(i) = at(i)
      i += 1
    out

  /** As [[doubles]], of flags. */
  private inline def flags(n: Int)(inline at: Int => Boolean): Array[Boolean] =
    val out = new Array[Boolean](n)
    var i   = 0
    while i < n do
      out(i) = at(i)
      i += 1
    out

  /** As [[doubles]], of integers. */
  private inline def ints(n: Int)(inline at: Int => Int): Array[Int] =
    val out = new Array[Int](n)
    var i   = 0
    while i < n do
      out(i) = at(i)
      i += 1
    out

  /** The length from which a step of a few instructions is run across cores. */
  private val ParallelFromCheap = 1 << 17

  /** The positions one core takes of such a run. */
  private val ParallelBlock = 1 << 14

  /** The cores a long array is run across. */
  private val Cores = Runtime.getRuntime.availableProcessors

  /** The positions one task takes of `n` run across cores, at least `least`: two tasks a core, so that the hand-off is paid a few times, not once a small block. */
  private def share(n: Int, least: Int = ParallelBlock): Int = math.max(least, (n + 2 * Cores - 1) / (2 * Cores))

  /** `work(from, until)` over `0 until n`: one call below `across`, else a call a core's share (at least `least`) across cores. */
  private def inBlocks(n: Int, across: Int = ParallelFromCheap, least: Int = ParallelBlock)(work: (Int, Int) => Unit): Unit =
    if n < across then work(0, n)
    else
      val block = share(n, least)
      java.util.stream.IntStream.range(0, (n + block - 1) / block).parallel().forEach(k => work(k * block, math.min(n, (k + 1) * block)))

  /** As [[doubles]] for an `at` that depends on its position alone: a long array is filled across cores. */
  private inline def doublesAcross(n: Int)(inline at: Int => Double): Array[Double] =
    val out = new Array[Double](n)
    inBlocks(n): (from, until) =>
      var i = from
      while i < until do
        out(i) = at(i)
        i += 1
    out

  /**
   * Whether the kernels run on the JVM's Vector API ([[NpSimd]]): the module `jdk.incubator.vector` is in the
   * running JVM (`--add-modules=jdk.incubator.vector`) and `-Duni.np.simd=false` is not given. The bits are the
   * same either way.
   */
  val simd: Boolean =
    !sys.props.get("uni.np.simd").contains("false") && ModuleLayer.boot().findModule("jdk.incubator.vector").isPresent

  /** `out`, of length `n`, filled as [[doublesAcross]] fills a new array. */
  private inline def doublesInto(out: Array[Double], n: Int)(inline at: Int => Double): Array[Double] =
    require(out.length == n, s"out holds ${out.length} elements, not the operand's $n")
    inBlocks(n): (from, until) =>
      var i = from
      while i < until do
        out(i) = at(i)
        i += 1
    out

  /** As [[doublesAcross]], of flags. */
  private inline def flagsAcross(n: Int)(inline at: Int => Boolean): Array[Boolean] =
    val out = new Array[Boolean](n)
    inBlocks(n): (from, until) =>
      var i = from
      while i < until do
        out(i) = at(i)
        i += 1
    out

  /** The first block of `0 until n` that `holds`, searched across cores; -1 if none does. */
  private def firstBlock(n: Int)(holds: (Int, Int) => Boolean): Int =
    java.util.stream.IntStream
      .range(0, (n + ParallelBlock - 1) / ParallelBlock)
      .parallel()
      .filter(k => holds(k * ParallelBlock, math.min(n, (k + 1) * ParallelBlock)))
      .findFirst()
      .orElse(-1)

  /** The first position of `x` that `holds`, -1 if none does. */
  private inline def firstWhere(x: Array[Double])(inline holds: Double => Boolean): Int =
    if x.length < ParallelFromCheap then
      var i = 0
      while i < x.length && !holds(x(i)) do i += 1
      if i < x.length then i else -1
    else
      val block = firstBlock(x.length): (from, until) =>
        var any = false
        var i   = from
        while i < until do
          any |= holds(x(i))
          i += 1
        any
      if block < 0 then -1
      else
        var i = block * ParallelBlock
        while !holds(x(i)) do i += 1
        i

  /** How many of the positions `0 until n` hold. */
  private inline def countWhere(n: Int)(inline holds: Int => Boolean): Int =
    var count = 0
    var i     = 0
    while i < n do
      count += (if holds(i) then 1 else 0)
      i += 1
    count

  /** The positions `0 until n` that hold, ascending; each is written before it is known to hold, so no branch. */
  private inline def positionsWhere(n: Int)(inline holds: Int => Boolean): Array[Int] =
    val count = countWhere(n)(holds)
    val out   = new Array[Int](count)
    var k     = 0
    var i     = 0
    while k < count do
      out(k) = i
      k += (if holds(i) then 1 else 0)
      i += 1
    out

  /** The slice length from which a pure function is mapped across cores. */
  private val ParallelFrom = 1 << 13

  /** `out` filled as [[mapPure]] fills a new array. */
  private inline def mapPureInto(x: Array[Double], out: Array[Double])(inline f: Double => Double): Array[Double] =
    require(out.length == x.length, s"out holds ${out.length} elements, not the operand's ${x.length}")
    inBlocks(x.length, ParallelFrom, ParallelFrom >> 3): (from, until) =>
      var i = from
      while i < until do
        out(i) = f(x(i))
        i += 1
    out

  /** `f` of each element; a long array across cores, each element still by the same `f`, so the same bits. */
  private inline def mapPure(x: Array[Double])(inline f: Double => Double): Array[Double] =
    val out = new Array[Double](x.length)
    inBlocks(x.length, ParallelFrom, ParallelFrom >> 3): (from, until) =>
      var i = from
      while i < until do
        out(i) = f(x(i))
        i += 1
    out

  /** `out` filled with `a`'s value at a position where `cond` holds and `b`'s elsewhere, on the storage `A` is at the call. */
  private inline def whereInto[A](cond: Array[Boolean], out: Array[A])(inline a: Int => A, inline b: Int => A): Unit =
    var i = 0
    while i < cond.length do
      out(i) = if cond(i) then a(i) else b(i)
      i += 1

  /** `out` filled with `x`'s elements at `indices`. */
  private inline def takeInto[A](x: Array[A], indices: Array[Int], out: Array[A]): Array[A] =
    var i = 0
    while i < indices.length do
      out(i) = x(indices(i))
      i += 1
    out

  /** `out`, of the length `mask` holds at, filled with `x`'s elements there; each is written before it is known to be kept, so no branch. */
  private inline def compressInto[A](mask: Array[Boolean], x: Array[A], out: Array[A]): Array[A] =
    var k = 0
    var i = 0
    while k < out.length do
      out(k) = x(i)
      k += (if mask(i) then 1 else 0)
      i += 1
    out

  /** `v`'s value written into `x` wherever `mask` holds. */
  private inline def putmaskAt[A](x: Array[A], mask: Array[Boolean])(inline v: Int => A): Unit =
    var i = 0
    while i < x.length do
      if mask(i) then x(i) = v(i)
      i += 1

  /** The next of `values` written into `x` at each position where `mask` holds. */
  private inline def placeAt[A](x: Array[A], mask: Array[Boolean], values: Array[A]): Unit =
    var k = 0
    var i = 0
    while i < x.length do
      if mask(i) then
        x(i) = values(k)
        k += 1
      i += 1

  /** `np.where(cond, a, b)`: `a` where `cond` holds, `b` elsewhere. */
  def where[T: ClassTag](cond: Array[Boolean], a: Array[T], b: Array[T]): Array[T] =
    require(a.length == cond.length && b.length == cond.length, "where needs operands of cond's length")
    val n = cond.length
    ((a, b) match
      case (a: Array[Double], b: Array[Double])   => doublesAcross(n)(i => if cond(i) then a(i) else b(i))
      case (a: Array[Float], b: Array[Float])     => val out = new Array[Float](n); whereInto(cond, out)(i => a(i), i => b(i)); out
      case (a: Array[Int], b: Array[Int])         => val out = new Array[Int](n); whereInto(cond, out)(i => a(i), i => b(i)); out
      case (a: Array[Long], b: Array[Long])       => val out = new Array[Long](n); whereInto(cond, out)(i => a(i), i => b(i)); out
      case (a: Array[Boolean], b: Array[Boolean]) => val out = new Array[Boolean](n); whereInto(cond, out)(i => a(i), i => b(i)); out
      case (a: Array[AnyRef], b: Array[AnyRef]) =>
        val out = new Array[T](n).asInstanceOf[Array[AnyRef]]; whereInto(cond, out)(i => a(i), i => b(i)); out
      case _ => Array.tabulate(n)(i => if cond(i) then a(i) else b(i))
    ).asInstanceOf[Array[T]]

  /** `np.where(cond, a, b)` with one value for every position where `cond` fails. */
  @annotation.targetName("whereArrayValue")
  def where[T: ClassTag](cond: Array[Boolean], a: Array[T], b: T): Array[T] =
    require(a.length == cond.length, "where needs operands of cond's length")
    val n = cond.length
    (a match
      case a: Array[Double]  => val v = b.asInstanceOf[Double]; doublesAcross(n)(i => if cond(i) then a(i) else v)
      case a: Array[Float]   => val v = b.asInstanceOf[Float]; val out = new Array[Float](n); whereInto(cond, out)(i => a(i), _ => v); out
      case a: Array[Int]     => val v = b.asInstanceOf[Int]; val out = new Array[Int](n); whereInto(cond, out)(i => a(i), _ => v); out
      case a: Array[Long]    => val v = b.asInstanceOf[Long]; val out = new Array[Long](n); whereInto(cond, out)(i => a(i), _ => v); out
      case a: Array[Boolean] => val v = b.asInstanceOf[Boolean]; val out = new Array[Boolean](n); whereInto(cond, out)(i => a(i), _ => v); out
      case a: Array[AnyRef] =>
        val v = b.asInstanceOf[AnyRef]; val out = new Array[T](n).asInstanceOf[Array[AnyRef]]; whereInto(cond, out)(i => a(i), _ => v); out
      case _ => Array.tabulate(n)(i => if cond(i) then a(i) else b)
    ).asInstanceOf[Array[T]]

  /** `np.where(cond, a, b)` with one value for every position where `cond` holds. */
  @annotation.targetName("whereValueArray")
  def where[T: ClassTag](cond: Array[Boolean], a: T, b: Array[T]): Array[T] =
    require(b.length == cond.length, "where needs operands of cond's length")
    val n = cond.length
    (b match
      case b: Array[Double]  => val v = a.asInstanceOf[Double]; doublesAcross(n)(i => if cond(i) then v else b(i))
      case b: Array[Float]   => val v = a.asInstanceOf[Float]; val out = new Array[Float](n); whereInto(cond, out)(_ => v, i => b(i)); out
      case b: Array[Int]     => val v = a.asInstanceOf[Int]; val out = new Array[Int](n); whereInto(cond, out)(_ => v, i => b(i)); out
      case b: Array[Long]    => val v = a.asInstanceOf[Long]; val out = new Array[Long](n); whereInto(cond, out)(_ => v, i => b(i)); out
      case b: Array[Boolean] => val v = a.asInstanceOf[Boolean]; val out = new Array[Boolean](n); whereInto(cond, out)(_ => v, i => b(i)); out
      case b: Array[AnyRef] =>
        val v = a.asInstanceOf[AnyRef]; val out = new Array[T](n).asInstanceOf[Array[AnyRef]]; whereInto(cond, out)(_ => v, i => b(i)); out
      case _ => Array.tabulate(n)(i => if cond(i) then a else b(i))
    ).asInstanceOf[Array[T]]

  /** `np.where(cond, a, b)` of two values. */
  @annotation.targetName("whereValues")
  def where[T: ClassTag](cond: Array[Boolean], a: T, b: T): Array[T] =
    val out = new Array[T](cond.length)
    out match
      case out: Array[Double]  => val (v, w) = (a.asInstanceOf[Double], b.asInstanceOf[Double]); whereInto(cond, out)(_ => v, _ => w)
      case out: Array[Float]   => val (v, w) = (a.asInstanceOf[Float], b.asInstanceOf[Float]); whereInto(cond, out)(_ => v, _ => w)
      case out: Array[Int]     => val (v, w) = (a.asInstanceOf[Int], b.asInstanceOf[Int]); whereInto(cond, out)(_ => v, _ => w)
      case out: Array[Long]    => val (v, w) = (a.asInstanceOf[Long], b.asInstanceOf[Long]); whereInto(cond, out)(_ => v, _ => w)
      case out: Array[Boolean] => val (v, w) = (a.asInstanceOf[Boolean], b.asInstanceOf[Boolean]); whereInto(cond, out)(_ => v, _ => w)
      case out: Array[AnyRef]  => val (v, w) = (a.asInstanceOf[AnyRef], b.asInstanceOf[AnyRef]); whereInto(cond, out)(_ => v, _ => w)
      case _                   => whereInto(cond, out)(_ => a, _ => b)
    out

  /** `np.nonzero(x)[0]`: the positions of the elements that are not zero. NaN counts. */
  def nonzero(x: Array[Double]): Array[Int] = positionsWhere(x.length)(i => x(i) != 0.0)

  /** `np.nonzero(x)[0]`: the positions that hold. */
  def nonzero(x: Array[Boolean]): Array[Int] = positionsWhere(x.length)(i => x(i))

  /** Alias for [[nonzero]]: `np.flatnonzero(x)`. */
  def flatnonzero(x: Array[Double]): Array[Int] = nonzero(x)

  /** Alias for [[nonzero]]: `np.flatnonzero(x)`. */
  def flatnonzero(x: Array[Boolean]): Array[Int] = nonzero(x)

  /** `np.concatenate([a, b, ...])`. */
  def concatenate[T: ClassTag](parts: Array[T]*): Array[T] =
    var total = 0
    val sizes = parts.iterator
    while sizes.hasNext do total += sizes.next().length
    val out  = new Array[T](total)
    val each = parts.iterator
    var at   = 0
    while each.hasNext do
      val part = each.next()
      System.arraycopy(part, 0, out, at, part.length)
      at += part.length
    out

  /** `np.roll(x, shift)`: the elements moved `shift` places toward the end, wrapping round. */
  def roll[T: ClassTag](x: Array[T], shift: Int): Array[T] =
    val n = x.length
    if n == 0 then x.clone
    else
      val split = (n - Math.floorMod(shift, n)) % n
      val out   = new Array[T](n)
      System.arraycopy(x, split, out, 0, n - split)
      System.arraycopy(x, 0, out, n - split, split)
      out

  /** `np.take(x, indices)`, and `np.take_along_axis` of one dimension. */
  def take[T: ClassTag](x: Array[T], indices: Array[Int]): Array[T] =
    val n = indices.length
    (x match
      case x: Array[Double]  => doublesAcross(n)(i => x(indices(i)))
      case x: Array[Float]   => takeInto(x, indices, new Array[Float](n))
      case x: Array[Int]     => takeInto(x, indices, new Array[Int](n))
      case x: Array[Long]    => takeInto(x, indices, new Array[Long](n))
      case x: Array[Boolean] => takeInto(x, indices, new Array[Boolean](n))
      case x: Array[AnyRef]  => takeInto(x, indices, new Array[T](n).asInstanceOf[Array[AnyRef]])
      case _                 => indices.map(i => x(i))
    ).asInstanceOf[Array[T]]

  /** `np.delete(x, indices)`: `x` without the elements at `indices`. */
  def delete[T: ClassTag](x: Array[T], indices: Array[Int]): Array[T] =
    require(indices.forall(i => i >= 0 && i < x.length), "delete needs indices inside the array")
    val kept = Array.fill(x.length)(true)
    indices.foreach(i => kept(i) = false)
    compress(kept, x)

  /** `np.diff(x)`: each element less the one before it. */
  def diff(x: Array[Double]): Array[Double] =
    doublesAcross(math.max(x.length - 1, 0))(i => x(i + 1) - x(i))

  /** `np.maximum(a, b)`: the larger, NaN if either is; of two equal values (the two zeros) the second, as NumPy's. */
  private inline def larger(a: Double, b: Double): Double = if (a != a) | (a > b) then a else b

  /** `np.minimum(a, b)`: the smaller, NaN if either is; of two equal values the second. */
  private inline def smaller(a: Double, b: Double): Double = if (a != a) | (a < b) then a else b

  private inline def clipped(v: Double, lo: Double, hi: Double): Double = if v < lo then lo else if v > hi then hi else v

  /** `np.clip(x, lo, hi)`. NaN stays NaN. */
  def clip(x: Array[Double], lo: Double, hi: Double): Array[Double] = doublesAcross(x.length)(i => clipped(x(i), lo, hi))

  /** `np.argsort(x, kind="stable")`: the positions that sort `x`, equal values in order of appearance. */
  def argsort(x: Array[Double]): Array[Int] = ordered(Array.range(0, x.length))(i => tieKey(x(i)))

  /** As [[sortKey]] with every NaN the last key: the order of `java.lang.Double.compare`. */
  private def totalKey(v: Double): Long = if v.isNaN then Long.MaxValue else sortKey(v)

  /**
   * The positions that sort `x` in the order of `java.lang.Double.compare` (`-0.0` before `0.0`, NaN last), equal
   * values in order of appearance: [[argsort]] but for the two zeros, which NumPy holds equal.
   */
  private[data] def argsortTotal(x: Array[Double]): Array[Int] = ordered(Array.range(0, x.length))(i => totalKey(x(i)))

  /** `np.argsort(-x, kind="stable")`: the positions from the largest value down, NaN last. */
  def argsort_desc(x: Array[Double]): Array[Int] = ordered(Array.range(0, x.length))(i => tieKey(-x(i)))

  /** `np.sort(x)`: `-0.0` before `0.0`, NaN last. */
  def sort(x: Array[Double]): Array[Double] =
    if x.length >= ShortSortFrom && x.length < ShortSortBelow then sortedShort(x) else sortedPlain(x)

  private val ShortSortFrom  = 48
  private val ShortSortBelow = 1 << 13

  private def sortedPlain(x: Array[Double]): Array[Double] =
    val sorted = x.clone
    java.util.Arrays.parallelSort(sorted)
    sorted

  /**
   * [[sort]] of a short array: the keys placed by the sixteen leading bits in which they differ, then settled by
   * insertion. Values crowded into few of those places, and arrays holding NaN, take the general sort.
   */
  private def sortedShort(x: Array[Double]): Array[Double] =
    val n      = x.length
    val keys   = new Array[Long](n)
    val first  = sortKey(x(0))
    var varied = 0L
    var nan    = false
    var i      = 0
    while i < n do
      val v   = x(i)
      val key = sortKey(v)
      keys(i) = key
      varied |= key ^ first
      nan |= v != v
      i += 1
    if nan then sortedPlain(x)
    else if varied == 0L then x.clone
    else
      val shift  = math.max(0, 48 - java.lang.Long.numberOfLeadingZeros(varied))
      inline def placeOf(key: Long): Int = ((key ^ Long.MinValue) >>> shift).toInt
      val counts = new Array[Int](512)
      i = 0
      while i < n do
        val place = placeOf(keys(i))
        counts(place & 0xff) += 1
        counts(256 + ((place >>> 8) & 0xff)) += 1
        i += 1
      var b     = 0
      var low   = 0
      var high  = 0
      while b < 256 do
        val l = counts(b)
        val h = counts(256 + b)
        counts(b) = low
        counts(256 + b) = high
        low += l
        high += h
        b += 1
      val byLow = new Array[Long](n)
      i = 0
      while i < n do
        val key  = keys(i)
        val slot = placeOf(key) & 0xff
        byLow(counts(slot)) = key
        counts(slot) += 1
        i += 1
      i = 0
      while i < n do
        val key  = byLow(i)
        val slot = 256 + ((placeOf(key) >>> 8) & 0xff)
        keys(counts(slot)) = key
        counts(slot) += 1
        i += 1
      val budget = 8L * n
      var moved  = 0L
      i = 1
      while i < n && moved <= budget do
        val key = keys(i)
        var j   = i - 1
        while j >= 0 && keys(j) > key do
          keys(j + 1) = keys(j)
          j -= 1
        keys(j + 1) = key
        moved += i - 1 - j
        i += 1
      if i < n then java.util.Arrays.sort(keys)
      doubles(n)(at => fromSortKey(keys(at)))

  /** `np.unique(x)`: the distinct values, ascending; every NaN is one value. */
  def unique(x: Array[Double]): Array[Double] =
    val sorted = sort(x)
    val n      = sorted.length
    val out    = new Array[Double](n)
    var held   = 0
    var i      = 0
    while i < n do
      if i == 0 || order(sorted(i - 1), sorted(i)) != 0 then
        out(held) = sorted(i)
        held += 1
      i += 1
    java.util.Arrays.copyOf(out, held)

  /** `np.lexsort(keys)`: the positions that sort by the LAST key, ties by the one before it; stable. */
  def lexsort(keys: Array[Double]*): Array[Int] =
    val n = keys.headOption.fold(0)(_.length)
    require(keys.forall(_.length == n), "lexsort needs keys of one length")
    keys.foldLeft(Array.range(0, n))((placed, key) => ordered(placed)(i => tieKey(key(i))))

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

  /**
   * The first position of `a` at which `holds(e, v)` fails, `holds` true on a prefix of `a`: the Rust twin's halvings
   * (`partition_point`'s), whose count `a`'s length fixes, so that several values can take them in step. On an ascending
   * `a` the same position as [[partitionPoint]]'s.
   */
  private inline def halved(a: Array[Double], v: Double)(inline holds: (Double, Double) => Boolean): Int =
    if a.length == 0 then 0
    else
      var base = 0
      var size = a.length
      while size > 1 do
        val half = size >>> 1
        base = if holds(a(base + half), v) then base + half else base
        size -= half
      if holds(a(base), v) then base + 1 else base

  /** [[searchsorted]] of one value by [[halved]]: of a value that is not NaN, NumPy's order is the plain comparison, a NaN in `a` after it. */
  private def insertionPoint(a: Array[Double], v: Double, right: Boolean): Int =
    if v != v then if right then a.length else halved(a, v)((e, _) => e == e)
    else if right then halved(a, v)(_ <= _)
    else halved(a, v)(_ < _)

  /**
   * `np.searchsorted(a, v, side)` of each value. A short `v` is placed by [[insertionPoints]], whose halvings are the Rust
   * twin's: on an `a` that is not ascending, outside NumPy's contract, its positions are the twin's and may differ from
   * those of the one-value form.
   */
  def searchsorted(a: Array[Double], v: Array[Double], side: String): Array[Int] =
    require(side == "left" || side == "right", s"""side must be "left" or "right", got "$side"""")
    val out = new Array[Int](v.length)
    if v.length >= ParallelFrom then java.util.Arrays.parallelSetAll(out, i => searchsorted(a, v(i), side))
    else if a.length > 0 then
      if side == "right" then pointsRight(a, v, out) else pointsLeft(a, v, out)
    out

  private def pointsLeft(a: Array[Double], v: Array[Double], out: Array[Int]): Unit = insertionPoints(a, v, out, right = false)(_ < _)

  private def pointsRight(a: Array[Double], v: Array[Double], out: Array[Int]): Unit = insertionPoints(a, v, out, right = true)(_ <= _)

  /**
   * [[insertionPoint]] of each of `v` into `out`, `a` not empty, `holds` the comparison of a value that is not NaN: eight
   * values at a time, their halvings in step, so that the loads of one overlap those of the others.
   */
  private inline def insertionPoints(a: Array[Double], v: Array[Double], out: Array[Int], right: Boolean)(
      inline holds: (Double, Double) => Boolean
  ): Unit =
    var i = 0
    while i < v.length do
      val whole = i + 8 <= v.length
      var nan   = !whole
      var k     = i
      while whole && k < i + 8 do
        nan |= v(k) != v(k)
        k += 1
      if nan then
        out(i) = insertionPoint(a, v(i), right)
        i += 1
      else
        val x0   = v(i)
        val x1   = v(i + 1)
        val x2   = v(i + 2)
        val x3   = v(i + 3)
        val x4   = v(i + 4)
        val x5   = v(i + 5)
        val x6   = v(i + 6)
        val x7   = v(i + 7)
        var b0   = 0
        var b1   = 0
        var b2   = 0
        var b3   = 0
        var b4   = 0
        var b5   = 0
        var b6   = 0
        var b7   = 0
        var size = a.length
        while size > 1 do
          val half = size >>> 1
          b0 = if holds(a(b0 + half), x0) then b0 + half else b0
          b1 = if holds(a(b1 + half), x1) then b1 + half else b1
          b2 = if holds(a(b2 + half), x2) then b2 + half else b2
          b3 = if holds(a(b3 + half), x3) then b3 + half else b3
          b4 = if holds(a(b4 + half), x4) then b4 + half else b4
          b5 = if holds(a(b5 + half), x5) then b5 + half else b5
          b6 = if holds(a(b6 + half), x6) then b6 + half else b6
          b7 = if holds(a(b7 + half), x7) then b7 + half else b7
          size -= half
        out(i) = if holds(a(b0), x0) then b0 + 1 else b0
        out(i + 1) = if holds(a(b1), x1) then b1 + 1 else b1
        out(i + 2) = if holds(a(b2), x2) then b2 + 1 else b2
        out(i + 3) = if holds(a(b3), x3) then b3 + 1 else b3
        out(i + 4) = if holds(a(b4), x4) then b4 + 1 else b4
        out(i + 5) = if holds(a(b5), x5) then b5 + 1 else b5
        out(i + 6) = if holds(a(b6), x6) then b6 + 1 else b6
        out(i + 7) = if holds(a(b7), x7) then b7 + 1 else b7
        i += 8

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

  /** NumPy's sum of a block of at most 128 values `at(from) until at(until)`: eight running sums. */
  private inline def pairwiseBlock(from: Int, until: Int)(inline at: Int => Double): Double =
    val n = until - from
    if n < 8 then
      var s = 0.0
      var i = from
      while i < until do
        s += at(i)
        i += 1
      s
    else
      var r0    = at(from)
      var r1    = at(from + 1)
      var r2    = at(from + 2)
      var r3    = at(from + 3)
      var r4    = at(from + 4)
      var r5    = at(from + 5)
      var r6    = at(from + 6)
      var r7    = at(from + 7)
      val whole = from + n - n % 8
      var i     = from + 8
      while i < whole do
        r0 += at(i)
        r1 += at(i + 1)
        r2 += at(i + 2)
        r3 += at(i + 3)
        r4 += at(i + 4)
        r5 += at(i + 5)
        r6 += at(i + 6)
        r7 += at(i + 7)
        i += 8
      var s = ((r0 + r1) + (r2 + r3)) + ((r4 + r5) + (r6 + r7))
      while i < until do
        s += at(i)
        i += 1
      s

  /** NumPy's pairwise split of `from until until` down to blocks of at most 128, each summed by `block`. */
  private[data] def pairwiseSplit(from: Int, until: Int)(block: (Int, Int) => Double): Double =
    val n = until - from
    if n <= 128 then block(from, until)
    else
      val half = n / 2 - (n / 2) % 8
      pairwiseSplit(from, from + half)(block) + pairwiseSplit(from + half, until)(block)

  /** NumPy's pairwise sum of the values `at(from) until at(until)`. */
  private inline def pairwiseBy(from: Int, until: Int)(inline at: Int => Double): Double =
    pairwiseSplit(from, until)((lo, hi) => pairwiseBlock(lo, hi)(at))

  /** NumPy's sum of the block of at most 128 values `a(from) until a(until)`. */
  private[data] def sumBlock(a: Array[Double], from: Int, until: Int): Double =
    if simd then NpSimd.sumBlock(a, from, until) else pairwiseBlock(from, until)(i => a(i))

  /** NumPy's sum of the squared deviations from `centre` of the block of at most 128 values `a(from) until a(until)`. */
  private[data] def squaresBlock(a: Array[Double], from: Int, until: Int, centre: Double): Double =
    pairwiseBlock(from, until): i =>
      val d = a(i) - centre
      d * d

  /** NumPy's pairwise sum of the squared deviations from `centre` of `a(from) until a(until)`. */
  private[data] def squaresRange(a: Array[Double], from: Int, until: Int, centre: Double): Double =
    0.0 + pairwiseSplit(from, until)((lo, hi) => squaresBlock(a, lo, hi, centre))

  /** NumPy's pairwise sum of `a(from) until a(until)`. */
  private def pairwise(a: Array[Double], from: Int, until: Int): Double =
    if simd then NpSimd.pairwise(a, from, until) else pairwiseLoop(a, from, until)

  /** [[pairwise]] on the plain loop, whatever the JVM offers. */
  private[data] def pairwiseLoop(a: Array[Double], from: Int, until: Int): Double = pairwiseBy(from, until)(i => a(i))

  /** `np.sum(x)`, in NumPy's pairwise order. */
  def sum(x: Array[Double]): Double = 0.0 + pairwise(x, 0, x.length)

  /** [[sum]] of `a(from) until a(until)`, read in place. */
  private[data] def sumRange(a: Array[Double], from: Int, until: Int): Double = 0.0 + pairwise(a, from, until)

  /** [[var]] of `a(from) until a(until)`, read in place. */
  private[data] def varRange(a: Array[Double], from: Int, until: Int): Double =
    val n      = until - from
    val centre = sumRange(a, from, until) / n
    val squares = pairwiseBy(from, until): i =>
      val d = a(i) - centre
      d * d
    (0.0 + squares) / n

  /** The elements NumPy's iterator buffers at a time (`np.getbufsize()`'s default). */
  private val ReduceBuffer = 8192

  /** The elements NumPy's iterator hands a reduction at a time when the strips of `nInner` do not join into one run. */
  private[data] def reducePiece(n: Int, nInner: Int): Int =
    if nInner > ReduceBuffer / 2 then nInner
    else if n <= ReduceBuffer then math.max(n, 1)
    else nInner * (ReduceBuffer / nInner)

  /**
   * `np.sum` of `n` values in strips of `nInner` that do not join into one run of an array, `fill(from, into, count)`
   * copying `count` of them from the one numbered `from` to the front of `into`: added as NumPy's iterator hands
   * them over, whole strips in pieces of up to its buffer, or one strip at a time when a strip is over half the
   * buffer, each piece added pairwise, the pieces in order.
   */
  private[data] def sumPieces(n: Int, nInner: Int)(fill: (Int, Array[Double], Int) => Unit): Double =
    val piece  = reducePiece(n, nInner)
    val buffer = new Array[Double](math.min(piece, n))
    var total  = 0.0
    var from   = 0
    while from < n do
      val count = math.min(piece, n - from)
      fill(from, buffer, count)
      total += pairwise(buffer, 0, count)
      from += count
    total

  /** `np.var` of the same values: the squared deviations from that mean, of one copy of them all, in one pairwise sum. */
  private[data] def varPieces(n: Int, nInner: Int)(fill: (Int, Array[Double], Int) => Unit): Double =
    val centre = sumPieces(n, nInner)(fill) / n
    val all    = new Array[Double](n)
    if n > 0 then fill(0, all, n)
    val squares = pairwiseBy(0, n): i =>
      val d = all(i) - centre
      d * d
    (0.0 + squares) / n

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

  /**
   * `np.nanvar(x, ddof=ddof)`: the squared deviations of the elements that are not NaN from their mean, summed
   * over their count less `ddof`. NaN when that is not positive, all-NaN and empty arrays included.
   */
  def nanvar(x: Array[Double], ddof: Int): Double =
    val count = x.count(v => !v.isNaN)
    if count - ddof <= 0 then Double.NaN
    else
      val centre = nansum(x) / count
      val squares = pairwiseBy(0, x.length): i =>
        val v = x(i)
        if v.isNaN then 0.0
        else
          val d = v - centre
          d * d
      (0.0 + squares) / (count - ddof)

  /** `np.nanvar(x)`: the population variance of the elements that are not NaN. */
  def nanvar(x: Array[Double]): Double = nanvar(x, 0)

  /** `np.nanstd(x, ddof=ddof)`. */
  def nanstd(x: Array[Double], ddof: Int): Double = math.sqrt(nanvar(x, ddof))

  /** `np.nanstd(x)`: the population standard deviation of the elements that are not NaN. */
  def nanstd(x: Array[Double]): Double = nanstd(x, 0)

  /**
   * `x(from) until x(until)` folded under `pick` (the greater or the lesser, which never picks a NaN) on
   * four running values; NaN if the block holds one.
   */
  private inline def foldByFour(x: Array[Double], from: Int, until: Int)(inline pick: (Double, Double) => Double): Double =
    var m0  = x(from)
    var m1  = m0
    var m2  = m0
    var m3  = m0
    var nan = false
    var i   = from
    while i + 4 <= until do
      val v0 = x(i)
      val v1 = x(i + 1)
      val v2 = x(i + 2)
      val v3 = x(i + 3)
      m0 = pick(m0, v0)
      m1 = pick(m1, v1)
      m2 = pick(m2, v2)
      m3 = pick(m3, v3)
      nan |= (v0 != v0) | (v1 != v1) | (v2 != v2) | (v3 != v3)
      i += 4
    while i < until do
      val v = x(i)
      m0 = pick(m0, v)
      nan |= v != v
      i += 1
    if nan then Double.NaN else pick(pick(m0, m1), pick(m2, m3))

  /** [[foldByFour]] of the whole of `x`, a long array across cores. */
  private inline def foldAcross(x: Array[Double])(inline pick: (Double, Double) => Double): Double =
    if x.length < ParallelFromCheap then foldByFour(x, 0, x.length)(pick)
    else
      val block = share(x.length)
      java.util.stream.IntStream
        .range(0, (x.length + block - 1) / block)
        .parallel()
        .mapToDouble(k => foldByFour(x, k * block, math.min(x.length, (k + 1) * block))(pick))
        .reduce((a, b) => if a != a then a else if b != b then b else pick(a, b))
        .getAsDouble

  /** `x` folded as NumPy folds `maximum` or `minimum`: the first NaN if there is one; of two equal values (the two zeros) the later. */
  private inline def extreme(x: Array[Double], what: String)(inline pick: (Double, Double) => Double): Double =
    if x.isEmpty then throw new UnsupportedOperationException(s"$what of an empty array")
    val best = foldAcross(x)(pick)
    if best != best then x(firstWhere(x)(v => v != v))
    else if best == 0.0 then
      var i = x.length - 1
      while x(i) != 0.0 do i -= 1
      x(i)
    else best

  /** `np.max(x)`. NaN if any element is. */
  def max(x: Array[Double]): Double = extreme(x, "max")((m, v) => if v > m then v else m)

  /** `np.min(x)`. NaN if any element is. */
  def min(x: Array[Double]): Double = extreme(x, "min")((m, v) => if v < m then v else m)

  /** The first position of the value `pick` folds `x` to (the greatest or the least); of the first NaN if any. */
  private inline def argBest(x: Array[Double])(inline pick: (Double, Double) => Double): Int =
    require(x.nonEmpty, "attempt to get the arg of an empty sequence")
    val best = foldAcross(x)(pick)
    if best != best then firstWhere(x)(v => v != v) else firstWhere(x)(v => v == best)

  /** `np.argmax(x)`: the first position of the largest value; of the first NaN if there is one. */
  def argmax(x: Array[Double]): Int = argBest(x)((m, v) => if v > m then v else m)

  /** `np.argmin(x)`: the first position of the smallest value; of the first NaN if there is one. */
  def argmin(x: Array[Double]): Int = argBest(x)((m, v) => if v < m then v else m)

  /** The median of the ascending `sorted(0) until sorted(n)`, no NaN: NumPy's mean of the middle one or two. */
  private def medianOfSorted(sorted: Array[Double], n: Int): Double =
    if n == 0 then Double.NaN
    else if n % 2 == 1 then mean(Array(sorted(n / 2)))
    else mean(Array(sorted(n / 2 - 1), sorted(n / 2)))

  private def hasNaN(x: Array[Double]): Boolean =
    var i = 0
    while i < x.length && x(i) == x(i) do i += 1
    i < x.length

  /**
   * The value an ascending sort (`-0.0` before `0.0`) would leave at `k`, `a` holding no NaN; `a` is
   * reordered so that nothing before `k` is above it and nothing after `k` below it.
   */
  private def selected(a: Array[Double], k: Int): Double =
    var lo = 0
    var hi = a.length - 1
    while hi > lo do
      val mid = (lo + hi) >>> 1
      if java.lang.Double.compare(a(mid), a(lo)) < 0 then swap(a, mid, lo)
      if java.lang.Double.compare(a(hi), a(lo)) < 0 then swap(a, hi, lo)
      if java.lang.Double.compare(a(hi), a(mid)) < 0 then swap(a, hi, mid)
      val pivot = a(mid)
      var i     = lo
      var j     = hi
      while i <= j do
        while java.lang.Double.compare(a(i), pivot) < 0 do i += 1
        while java.lang.Double.compare(a(j), pivot) > 0 do j -= 1
        if i <= j then
          swap(a, i, j)
          i += 1
          j -= 1
      if k <= j then hi = j
      else if k >= i then lo = i
      else
        lo = k
        hi = k
    a(k)

  private inline def swap(a: Array[Double], i: Int, j: Int): Unit =
    val held = a(i)
    a(i) = a(j)
    a(j) = held

  /** The greatest of `a(0) until a(k)` in sort order, after [[selected]] at `k`: the value a sort would leave at `k - 1`. */
  private def largestBelow(a: Array[Double], k: Int): Double =
    var best = a(0)
    var i    = 1
    while i < k do
      if java.lang.Double.compare(a(i), best) > 0 then best = a(i)
      i += 1
    best

  /** `np.median(x)`. NaN if any element is, or for an empty array. */
  def median(x: Array[Double]): Double =
    val n = x.length
    if n == 0 || hasNaN(x) then Double.NaN
    else
      val work = x.clone
      val high = selected(work, n / 2)
      if n % 2 == 1 then mean(Array(high)) else mean(Array(largestBelow(work, n / 2), high))

  /** `np.percentile(x, q)`, `q` in `[0, 100]`, by NumPy's default linear interpolation. */
  def percentile(x: Array[Double], q: Double): Double =
    require(q >= 0.0 && q <= 100.0, s"percentiles must be in the range [0, 100], got $q")
    if x.isEmpty || hasNaN(x) then Double.NaN
    else
      val n      = x.length
      val place  = (n - 1) * (q / 100.0)
      val below  = math.floor(place)
      val t      = place - below
      val (lo, hi) = if place >= n - 1 then (n - 1, n - 1) else (below.toInt, below.toInt + 1)
      val work   = x.clone
      val b      = selected(work, hi)
      val a      = if lo == hi then b else largestBelow(work, hi)
      val step   = b - a
      if t >= 0.5 then b - step * (1.0 - t) else a + step * t

  /** `np.cumsum(x)`: the running total. */
  def cumsum(x: Array[Double]): Array[Double] =
    var total = 0.0
    doubles(x.length): i =>
      total += x(i)
      total

  /** The running fold of `x` under `step`, the first element as it is. */
  private inline def accumulate(x: Array[Double])(inline step: (Double, Double) => Double): Array[Double] =
    if x.isEmpty then x.clone
    else
      var held = x(0)
      doubles(x.length): i =>
        if i > 0 then held = step(held, x(i))
        held

  /** `np.maximum.accumulate(x)`: the running maximum. NaN from the first NaN on. */
  def maximum_accumulate(x: Array[Double]): Array[Double] = accumulate(x)((a, b) => larger(a, b))

  /** `np.minimum.accumulate(x)`: the running minimum. NaN from the first NaN on. */
  def minimum_accumulate(x: Array[Double]): Array[Double] = accumulate(x)((a, b) => smaller(a, b))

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
    doubles(indices.length): i =>
      val from = indices(i)
      require(from >= 0 && from < x.length, s"index $from out of bounds for a length of ${x.length}")
      val until = if i + 1 == indices.length then x.length else if indices(i + 1) > from then indices(i + 1) else from + 1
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
    doublesAcross(x.length)(i => nan_to_num(x(i), nan, posinf, neginf))

  /** `np.nan_to_num(x)`. */
  def nan_to_num(x: Array[Double]): Array[Double] = nan_to_num(x, 0.0, Double.MaxValue, -Double.MaxValue)

  /** `np.log(x)`: `StrictMath.log`'s bits. */
  def log(x: Double): Double = Fdlibm.log(x)

  /** `np.log(x)` of each element. */
  def log(x: Array[Double]): Array[Double] = mapPure(x)(Fdlibm.log)

  /** `np.log1p(x)`: `StrictMath.log1p`'s bits. */
  def log1p(x: Double): Double = Fdlibm.log1p(x)

  /** `np.log1p(x)` of each element. */
  def log1p(x: Array[Double]): Array[Double] = mapPure(x)(Fdlibm.log1p)

  /** `np.exp(x)`: `StrictMath.exp`. */
  def exp(x: Double): Double = StrictMath.exp(x)

  /** `np.exp(x)` of each element. */
  def exp(x: Array[Double]): Array[Double] = mapPure(x)(StrictMath.exp)

  /** `np.expm1(x)`: `StrictMath.expm1`'s bits. */
  def expm1(x: Double): Double = Fdlibm.expm1(x)

  /** `np.expm1(x)` of each element. */
  def expm1(x: Array[Double]): Array[Double] = mapPure(x)(Fdlibm.expm1)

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
  def interp(x: Array[Double], xp: Array[Double], fp: Array[Double]): Array[Double] =
    mapPure(x)(v => interp(v, xp, fp))

  /**
   * `scipy.stats.rankdata(x, method=method)`: each element's place in the ascending order, from 1;
   * `method` is `average`, `min`, `max`, `dense` or `ordinal`. All NaN if any element is.
   */
  def rankdata(x: Array[Double], method: String): Array[Double] =
    require(Set("average", "min", "max", "dense", "ordinal")(method), s"unknown ranking method \"$method\"")
    if hasNaN(x) then Array.fill(x.length)(Double.NaN)
    else
      val at      = argsort(x)
      val n       = at.length
      val ranks   = new Array[Double](n)
      val ordinal = method == "ordinal"
      var from    = 0
      var group   = 1
      while from < n do
        val value = x(at(from))
        var until = from + 1
        while until < n && x(at(until)) == value do until += 1
        val shared = method match
          case "average" => 0.5 * (until + from + 1)
          case "min"     => from + 1.0
          case "max"     => until.toDouble
          case _         => group.toDouble
        var place = from
        while place < until do
          ranks(at(place)) = if ordinal then place + 1.0 else shared
          place += 1
        from = until
        group += 1
      ranks

  /** `scipy.stats.rankdata(x)`: equal values share the mean of their places. */
  def rankdata(x: Array[Double]): Array[Double] = rankdata(x, "average")

  /** `np.corrcoef(a, b)[0, 1]`: the correlation of two series, `Mat.corrcoef`'s sum for sum. */
  def corrcoef(a: Array[Double], b: Array[Double]): Double =
    require(a.length == b.length, "corrcoef needs series of one length")
    require(a.length > 1, "cov requires at least 2 observations (cols)")
    val n    = a.length
    var sumA = 0.0
    var sumB = 0.0
    var i    = 0
    while i < n do
      sumA += a(i)
      sumB += b(i)
      i += 1
    val meanA = sumA / n
    val meanB = sumB / n
    var aa    = 0.0
    var ab    = 0.0
    var bb    = 0.0
    i = 0
    while i < n do
      val da = a(i) - meanA
      val db = b(i) - meanB
      aa += da * da
      ab += da * db
      bb += db * db
      i += 1
    val denom = (n - 1).toDouble
    (ab / denom) / (math.sqrt(aa / denom) * math.sqrt(bb / denom))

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
    median(doubles(x.length)(i => math.abs(x(i) - centre))) / scale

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

  /** A binary heap of doubles under `Double.compare`: its top the greatest, or the least when `least`. */
  private final class DoubleHeap(capacity: Int, least: Boolean):
    private val held = new Array[Double](capacity)
    private var n    = 0

    private def above(a: Double, b: Double): Boolean =
      val c = java.lang.Double.compare(a, b)
      if least then c < 0 else c > 0

    def size: Int   = n
    def top: Double = held(0)

    def push(v: Double): Unit =
      var i = n
      n += 1
      while i > 0 && above(v, held((i - 1) >>> 1)) do
        held(i) = held((i - 1) >>> 1)
        i = (i - 1) >>> 1
      held(i) = v

    def pop(): Double =
      val out = held(0)
      n -= 1
      val v     = held(n)
      var i     = 0
      var going = true
      while going do
        val left = 2 * i + 1
        if left >= n then going = false
        else
          val child = if left + 1 < n && above(held(left + 1), held(left)) then left + 1 else left
          if above(held(child), v) then
            held(i) = held(child)
            i = child
          else going = false
      held(i) = v
      out

  /**
   * pandas `x.expanding(min_periods).median()`: the median of `x(0..i)` at each `i`, NaN before
   * `min_periods` elements. Two heaps, so each step costs the logarithm of the history; NaN from the
   * first NaN on.
   */
  def expanding_median(x: Array[Double], min_periods: Int): Array[Double] =
    val lower  = DoubleHeap(x.length / 2 + 2, least = false)
    val upper  = DoubleHeap(x.length / 2 + 2, least = true)
    var hasNaN = false
    Array.tabulate(x.length): i =>
      val v = x(i)
      if v.isNaN then hasNaN = true
      else if lower.size == 0 || v <= lower.top then lower.push(v)
      else upper.push(v)
      if lower.size > upper.size + 1 then upper.push(lower.pop())
      else if upper.size > lower.size then lower.push(upper.pop())
      if hasNaN || i + 1 < min_periods || lower.size == 0 then Double.NaN
      else if lower.size == upper.size then mean(Array(lower.top, upper.top))
      else mean(Array(lower.top))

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

  /** Whether flag `i` of eight takes the high bit first: `"big"`; `"little"` takes the low bit first. */
  private def highBitFirst(bitorder: String): Boolean =
    require(bitorder == "big" || bitorder == "little", s"bitorder must be \"big\" or \"little\", got \"$bitorder\"")
    bitorder == "big"

  /** `np.packbits(bits)`: eight flags a byte, the first in the high bit, the last byte padded with zeros. */
  def packbits(bits: Array[Boolean]): Array[Byte] = packbits(bits, "big")

  /**
   * `np.packbits(bits, bitorder=bitorder)`: eight flags a byte, the first in the high bit (`"big"`) or the low bit
   * (`"little"`), the last byte padded with zeros.
   */
  def packbits(bits: Array[Boolean], bitorder: String): Array[Byte] =
    val high = highBitFirst(bitorder)
    val n    = bits.length
    val out  = new Array[Byte]((n + 7) / 8)
    inline def bit(i: Int, place: Int): Int = if bits(i) then 1 << place else 0
    if simd then inBlocks(n / 8, ParallelFromCheap / 8, ParallelBlock / 8)((from, until) => NpSimd.pack(bits, high, out, from, until))
    else inBlocks(n / 8, ParallelFromCheap / 8, ParallelBlock / 8): (from, until) =>
      var at = from
      while at < until do
        val i = 8 * at
        out(at) = (
          if high then bit(i, 7) | bit(i + 1, 6) | bit(i + 2, 5) | bit(i + 3, 4) | bit(i + 4, 3) | bit(i + 5, 2) | bit(i + 6, 1) | bit(i + 7, 0)
          else bit(i, 0) | bit(i + 1, 1) | bit(i + 2, 2) | bit(i + 3, 3) | bit(i + 4, 4) | bit(i + 5, 5) | bit(i + 6, 6) | bit(i + 7, 7)
        ).toByte
        at += 1
    var last = 0
    var i    = n - n % 8
    while i < n do
      last |= bit(i, if high then 7 - i % 8 else i % 8)
      i += 1
    if n % 8 != 0 then out(n / 8) = last.toByte
    out

  /** `np.unpackbits(bytes)`: eight flags from each byte, high bit first. */
  def unpackbits(bytes: Array[Byte]): Array[Boolean] = unpackbits(bytes, "big")

  /**
   * `np.unpackbits(bytes, bitorder=bitorder)`: eight flags from each byte, high bit first (`"big"`) or low bit first
   * (`"little"`). Low bit first on the bytes of 64-bit words gives flag `k` from bit `k % 64` of word `k / 64`.
   */
  def unpackbits(bytes: Array[Byte], bitorder: String): Array[Boolean] =
    val high = highBitFirst(bitorder)
    val out  = new Array[Boolean](8 * bytes.length)
    if simd then inBlocks(bytes.length, ParallelFromCheap / 8, ParallelBlock / 8)((from, until) => NpSimd.unpack(bytes, high, out, from, until))
    else inBlocks(bytes.length, ParallelFromCheap / 8, ParallelBlock / 8): (from, until) =>
      var at = from
      while at < until do
        val byte = bytes(at).toInt
        val i    = 8 * at
        if high then
          out(i) = (byte & 128) != 0
          out(i + 1) = (byte & 64) != 0
          out(i + 2) = (byte & 32) != 0
          out(i + 3) = (byte & 16) != 0
          out(i + 4) = (byte & 8) != 0
          out(i + 5) = (byte & 4) != 0
          out(i + 6) = (byte & 2) != 0
          out(i + 7) = (byte & 1) != 0
        else
          out(i) = (byte & 1) != 0
          out(i + 1) = (byte & 2) != 0
          out(i + 2) = (byte & 4) != 0
          out(i + 3) = (byte & 8) != 0
          out(i + 4) = (byte & 16) != 0
          out(i + 5) = (byte & 32) != 0
          out(i + 6) = (byte & 64) != 0
          out(i + 7) = (byte & 128) != 0
        at += 1
    out

  /**
   * `np.unpackbits(m, axis=1, bitorder=bitorder)`: the flags of each row of a byte matrix, one row of flags for each
   * row of bytes.
   */
  def unpackbits_rows(rows: Array[Array[Byte]], bitorder: String): Array[Array[Boolean]] = rows.map(unpackbits(_, bitorder))

  /** `np.unpackbits(bytes, count=count)`: the first `count` flags, padded with `false`. */
  def unpackbits(bytes: Array[Byte], count: Int): Array[Boolean] = unpackbits(bytes).take(count).padTo(count, false)

  /**
   * `np.bitwise_count(x)`: the number of set bits in each element, a byte each as NumPy's `uint8`.
   *
   * The counts go through an `Int` buffer: JDK 23's JIT miscompiles a loop that stores `bitCount(...).toByte`
   * directly (wrong bytes, or a crash of the JVM), and compiles a count into `Int`s and a narrowing copy correctly.
   */
  def bitwise_count(x: Array[Long]): Array[Byte] =
    val out = new Array[Byte](x.length)
    inBlocks(x.length): (from, until) =>
      val counts = new Array[Int](math.min(BitCountChunk, until - from))
      var at     = from
      while at < until do
        val n = math.min(BitCountChunk, until - at)
        var i = 0
        while i < n do
          counts(i) = java.lang.Long.bitCount(x(at + i))
          i += 1
        i = 0
        while i < n do
          out(at + i) = counts(i).toByte
          i += 1
        at += n
    out

  /** The elements [[bitwise_count]] counts at a time into its `Int` buffer. */
  private val BitCountChunk = 64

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
      x match
        case x: Array[Double] if summon[ClassTag[T]].runtimeClass == java.lang.Float.TYPE =>
          val out = new Array[Float](x.length)
          var i   = 0
          while i < x.length do
            out(i) = x(i).toFloat
            i += 1
          out.asInstanceOf[Array[T]]
        case _ =>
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
      doublesAcross(num)(i => if i == num - 1 then stop else i * step + start)

  /** `np.isfinite(x)`. */
  def isfinite(x: Double): Boolean = !x.isNaN && !x.isInfinite

  /** `np.isfinite(x)` of each element. */
  def isfinite(x: Array[Double]): Array[Boolean] = flagsAcross(x.length)(i => x(i) - x(i) == 0.0)

  /** `np.isnan(x)`. */
  def isnan(x: Double): Boolean = x.isNaN

  /** `np.isnan(x)` of each element. */
  def isnan(x: Array[Double]): Array[Boolean] = flagsAcross(x.length)(i => x(i) != x(i))

  /** `np.isinf(x)`. */
  def isinf(x: Double): Boolean = x.isInfinite

  /** `np.isinf(x)` of each element. */
  def isinf(x: Array[Double]): Array[Boolean] = x.map(_.isInfinite)

  /** `np.sqrt(x)`. */
  def sqrt(x: Double): Double = math.sqrt(x)

  /** `np.sqrt(x)` of each element. */
  def sqrt(x: Array[Double]): Array[Double] = doublesAcross(x.length)(i => math.sqrt(x(i)))

  /** `np.abs(x)`. */
  def abs(x: Double): Double = math.abs(x)

  /** `np.abs(x)` of each element. */
  def abs(x: Array[Double]): Array[Double] = doublesAcross(x.length)(i => math.abs(x(i)))

  /** `np.square(x)`. */
  def square(x: Double): Double = x * x

  /** `np.square(x)` of each element. */
  def square(x: Array[Double]): Array[Double] = doublesAcross(x.length)(i => x(i) * x(i))

  /** `np.sign(x)`: -1, 0 or 1, and NaN for NaN. */
  def sign(x: Double): Double = if x > 0.0 then 1.0 else if x < 0.0 then -1.0 else if x == 0.0 then 0.0 else x

  /** `np.sign(x)` of each element. */
  def sign(x: Array[Double]): Array[Double] = doublesAcross(x.length)(i => sign(x(i)))

  /** `np.maximum(a, b)`: the larger of each pair, NaN if either is. */
  def maximum(a: Array[Double], b: Array[Double]): Array[Double] =
    require(a.length == b.length, "the operands differ in length")
    doublesAcross(a.length)(i => larger(a(i), b(i)))

  /** `np.maximum(a, b)` against one value. */
  def maximum(a: Array[Double], b: Double): Array[Double] = doublesAcross(a.length)(i => larger(a(i), b))

  /** `np.minimum(a, b)`: the smaller of each pair, NaN if either is. */
  def minimum(a: Array[Double], b: Array[Double]): Array[Double] =
    require(a.length == b.length, "the operands differ in length")
    doublesAcross(a.length)(i => smaller(a(i), b(i)))

  /** `np.minimum(a, b)` against one value. */
  def minimum(a: Array[Double], b: Double): Array[Double] = doublesAcross(a.length)(i => smaller(a(i), b))

  /** `np.maximum(x, b, out=x)`. */
  def maximum_inplace(x: Array[Double], b: Double): Unit = x.indices.foreach(i => x(i) = larger(x(i), b))

  /** `np.minimum(x, b, out=x)`. */
  def minimum_inplace(x: Array[Double], b: Double): Unit = x.indices.foreach(i => x(i) = smaller(x(i), b))

  /** `np.clip(x, lo, hi, out=x)`. */
  def clip_inplace(x: Array[Double], lo: Double, hi: Double): Unit = x.indices.foreach(i => x(i) = clipped(x(i), lo, hi))

  /** `x[mask]`, `np.compress(mask, x)`: the elements where `mask` holds. */
  def compress[T: ClassTag](mask: Array[Boolean], x: Array[T]): Array[T] =
    require(mask.length == x.length, "the mask is not of the array's length")
    val count = count_nonzero(mask)
    (x match
      case x: Array[Double]  => compressInto(mask, x, new Array[Double](count))
      case x: Array[Float]   => compressInto(mask, x, new Array[Float](count))
      case x: Array[Int]     => compressInto(mask, x, new Array[Int](count))
      case x: Array[Long]    => compressInto(mask, x, new Array[Long](count))
      case x: Array[Boolean] => compressInto(mask, x, new Array[Boolean](count))
      case x: Array[AnyRef]  => compressInto(mask, x, new Array[T](count).asInstanceOf[Array[AnyRef]])
      case _                 => x.indices.filter(i => mask(i)).map(i => x(i)).toArray
    ).asInstanceOf[Array[T]]

  /** `x[mask] = v`, `np.putmask(x, mask, v)`: `v` written wherever `mask` holds. */
  def putmask[T](x: Array[T], mask: Array[Boolean], v: T): Unit =
    require(mask.length == x.length, "the mask is not of the array's length")
    x match
      case x: Array[Double]  => val w = v.asInstanceOf[Double]; putmaskAt(x, mask)(_ => w)
      case x: Array[Float]   => val w = v.asInstanceOf[Float]; putmaskAt(x, mask)(_ => w)
      case x: Array[Int]     => val w = v.asInstanceOf[Int]; putmaskAt(x, mask)(_ => w)
      case x: Array[Long]    => val w = v.asInstanceOf[Long]; putmaskAt(x, mask)(_ => w)
      case x: Array[Boolean] => val w = v.asInstanceOf[Boolean]; putmaskAt(x, mask)(_ => w)
      case x: Array[AnyRef]  => val w = v.asInstanceOf[AnyRef]; putmaskAt(x, mask)(_ => w)
      case _                 => putmaskAt(x, mask)(_ => v)

  /** `np.putmask(x, mask, values)`: `values`' element at the same position written wherever `mask` holds. */
  @annotation.targetName("putmaskArray")
  def putmask[T](x: Array[T], mask: Array[Boolean], values: Array[T]): Unit =
    require(mask.length == x.length && values.length == x.length, "the mask and the values are not of the array's length")
    (x, values) match
      case (x: Array[Double], w: Array[Double])   => putmaskAt(x, mask)(i => w(i))
      case (x: Array[Float], w: Array[Float])     => putmaskAt(x, mask)(i => w(i))
      case (x: Array[Int], w: Array[Int])         => putmaskAt(x, mask)(i => w(i))
      case (x: Array[Long], w: Array[Long])       => putmaskAt(x, mask)(i => w(i))
      case (x: Array[Boolean], w: Array[Boolean]) => putmaskAt(x, mask)(i => w(i))
      case (x: Array[AnyRef], w: Array[AnyRef])   => putmaskAt(x, mask)(i => w(i))
      case _                                      => putmaskAt(x, mask)(i => values(i))

  /** `x[mask] = values`: the next of `values` written at each position where `mask` holds. */
  def place[T](x: Array[T], mask: Array[Boolean], values: Array[T]): Unit =
    require(mask.length == x.length, "the mask is not of the array's length")
    val held = count_nonzero(mask)
    require(held == values.length, s"the mask holds at $held positions, not at one for each value")
    (x, values) match
      case (x: Array[Double], w: Array[Double])   => placeAt(x, mask, w)
      case (x: Array[Float], w: Array[Float])     => placeAt(x, mask, w)
      case (x: Array[Int], w: Array[Int])         => placeAt(x, mask, w)
      case (x: Array[Long], w: Array[Long])       => placeAt(x, mask, w)
      case (x: Array[Boolean], w: Array[Boolean]) => placeAt(x, mask, w)
      case (x: Array[AnyRef], w: Array[AnyRef])   => placeAt(x, mask, w)
      case _                                      => placeAt(x, mask, values)

  /** `x.any()`. */
  def any(x: Array[Boolean]): Boolean = x.contains(true)

  /** `x.all()`. */
  def all(x: Array[Boolean]): Boolean = !x.contains(false)

  /** `np.count_nonzero(x)`. */
  def count_nonzero(x: Array[Double]): Int = countWhere(x.length)(i => x(i) != 0.0)

  /** `np.count_nonzero(x)`. */
  def count_nonzero(x: Array[Boolean]): Int =
    if x.length < ParallelFromCheap then (if simd then NpSimd.count(x, 0, x.length) else countWhere(x.length)(i => x(i)))
    else
      val block = share(x.length)
      java.util.stream.IntStream
        .range(0, (x.length + block - 1) / block)
        .parallel()
        .map: k =>
          val from  = k * block
          val until = math.min(x.length, from + block)
          if simd then NpSimd.count(x, from, until) else countWhere(until - from)(i => x(from + i))
        .sum()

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
    if firstWhere(x)(v => v - v != 0.0) >= 0 then x.filter(v => v.isNaN || v.isInfinite).sum
    else
      val partials = new Array[Double](x.length + 1)
      var held     = 0
      var at       = 0
      while at < x.length do
        var v    = x(at)
        var kept = 0
        var i    = 0
        while i < held do
          val p     = partials(i)
          val swap  = math.abs(v) < math.abs(p)
          val big   = if swap then p else v
          val small = if swap then v else p
          val hi    = big + small
          val lo    = small - (hi - big)
          if lo != 0.0 then
            partials(kept) = lo
            kept += 1
          v = hi
          i += 1
        partials(kept) = v
        held = kept + 1
        at += 1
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

  // NumPy's out=: the result written into an array the caller keeps. A call that returns a new array of a thousand
  // doubles spends four fifths of its time being given that array.

  /** `np.abs(x, out=out)`: written into `out`, which may be an operand, and returned; no array is made. */
  def abs(x: Array[Double], out: Array[Double]): Array[Double] = doublesInto(out, x.length)(i => math.abs(x(i)))

  /** `np.square(x, out=out)`: written into `out`, which may be an operand, and returned; no array is made. */
  def square(x: Array[Double], out: Array[Double]): Array[Double] = doublesInto(out, x.length)(i => x(i) * x(i))

  /** `np.sqrt(x, out=out)`: written into `out`, which may be an operand, and returned; no array is made. */
  def sqrt(x: Array[Double], out: Array[Double]): Array[Double] = doublesInto(out, x.length)(i => math.sqrt(x(i)))

  /** `np.sign(x, out=out)`: written into `out`, which may be an operand, and returned; no array is made. */
  def sign(x: Array[Double], out: Array[Double]): Array[Double] = doublesInto(out, x.length)(i => sign(x(i)))

  /** `np.exp(x, out=out)`: written into `out`, which may be an operand, and returned; no array is made. */
  def exp(x: Array[Double], out: Array[Double]): Array[Double] = mapPureInto(x, out)(StrictMath.exp)

  /** `np.log(x, out=out)`: written into `out`, which may be an operand, and returned; no array is made. */
  def log(x: Array[Double], out: Array[Double]): Array[Double] = mapPureInto(x, out)(Fdlibm.log)

  /** `np.log1p(x, out=out)`: written into `out`, which may be an operand, and returned; no array is made. */
  def log1p(x: Array[Double], out: Array[Double]): Array[Double] = mapPureInto(x, out)(Fdlibm.log1p)

  /** `np.expm1(x, out=out)`: written into `out`, which may be an operand, and returned; no array is made. */
  def expm1(x: Array[Double], out: Array[Double]): Array[Double] = mapPureInto(x, out)(Fdlibm.expm1)

  /** `np.clip(x, lo, hi, out=out)`: written into `out`, which may be an operand, and returned; no array is made. */
  def clip(x: Array[Double], lo: Double, hi: Double, out: Array[Double]): Array[Double] = doublesInto(out, x.length)(i => clipped(x(i), lo, hi))

  /** `np.maximum(a, b, out=out)`: written into `out`, which may be an operand, and returned; no array is made. */
  def maximum(a: Array[Double], b: Double, out: Array[Double]): Array[Double] = doublesInto(out, a.length)(i => larger(a(i), b))

  /** `np.minimum(a, b, out=out)`: written into `out`, which may be an operand, and returned; no array is made. */
  def minimum(a: Array[Double], b: Double, out: Array[Double]): Array[Double] = doublesInto(out, a.length)(i => smaller(a(i), b))

  /** `np.maximum(a, b, out=out)`: written into `out`, which may be an operand, and returned; no array is made. */
  def maximum(a: Array[Double], b: Array[Double], out: Array[Double]): Array[Double] =
    require(a.length == b.length, "the operands differ in length")
    doublesInto(out, a.length)(i => larger(a(i), b(i)))

  /** `np.minimum(a, b, out=out)`: written into `out`, which may be an operand, and returned; no array is made. */
  def minimum(a: Array[Double], b: Array[Double], out: Array[Double]): Array[Double] =
    require(a.length == b.length, "the operands differ in length")
    doublesInto(out, a.length)(i => smaller(a(i), b(i)))

  // A matrix or vector under np's names: each is NpVecOps' method, np's own function on the elements in row
  // order, in the argument's type and shape.

  /** `np.nan_to_num` of a matrix or vector: [[NpVecOps]]' `nan_to_num`. */
  def nan_to_num[V <: Mat[Double]](x: V): V = NpVecOps.nan_to_num(x)

  /** `np.nan_to_num` of a matrix or vector: [[NpVecOps]]' `nan_to_num`. */
  def nan_to_num[V <: Mat[Double]](x: V, nan: Double, posinf: Double, neginf: Double): V = NpVecOps.nan_to_num(x)(nan, posinf, neginf)

  /** `np.log1p` of a matrix or vector: [[NpVecOps]]' `log1p`. */
  def log1p[V <: Mat[Double]](x: V): V = NpVecOps.log1p(x)

  /** `np.expm1` of a matrix or vector: [[NpVecOps]]' `expm1`. */
  def expm1[V <: Mat[Double]](x: V): V = NpVecOps.expm1(x)

  /** `np.square` of a matrix or vector: [[NpVecOps]]' `square`. */
  def square[V <: Mat[Double]](x: V): V = NpVecOps.square(x)

  /** `np.rankdata` of a matrix or vector: [[NpVecOps]]' `rankdata`. */
  def rankdata[V <: Mat[Double]](x: V): V = NpVecOps.rankdata(x)

  /** `np.rankdata` of a matrix or vector: [[NpVecOps]]' `rankdata`. */
  def rankdata[V <: Mat[Double]](x: V, method: String): V = NpVecOps.rankdata(x)(method)

  /** `np.maximum_accumulate` of a matrix or vector: [[NpVecOps]]' `maximum_accumulate`. */
  def maximum_accumulate[V <: Mat[Double]](x: V): V = NpVecOps.maximum_accumulate(x)

  /** `np.minimum_accumulate` of a matrix or vector: [[NpVecOps]]' `minimum_accumulate`. */
  def minimum_accumulate[V <: Mat[Double]](x: V): V = NpVecOps.minimum_accumulate(x)

  /** `np.interp` of a matrix or vector: [[NpVecOps]]' `interp`. */
  def interp[V <: Mat[Double]](x: V, xp: Mat[Double], fp: Mat[Double]): V = NpVecOps.interp(x)(xp, fp)

  /** `np.rolling_median` of a matrix or vector: [[NpVecOps]]' `rolling_median`. */
  def rolling_median[V <: Mat[Double]](x: V, window: Int, min_periods: Int): V = NpVecOps.rolling_median(x)(window, min_periods)

  /** `np.rolling_mad` of a matrix or vector: [[NpVecOps]]' `rolling_mad`. */
  def rolling_mad[V <: Mat[Double]](x: V, window: Int, min_periods: Int): V = NpVecOps.rolling_mad(x)(window, min_periods)

  /** `np.expanding_median` of a matrix or vector: [[NpVecOps]]' `expanding_median`. */
  def expanding_median[V <: Mat[Double]](x: V, min_periods: Int): V = NpVecOps.expanding_median(x)(min_periods)

  /** `np.expanding_mad` of a matrix or vector: [[NpVecOps]]' `expanding_mad`. */
  def expanding_mad[V <: Mat[Double]](x: V, min_periods: Int): V = NpVecOps.expanding_mad(x)(min_periods)

  /** `np.nansum` of a matrix or vector: [[NpVecOps]]' `nansum`. */
  def nansum(x: Mat[Double]): Double = NpVecOps.nansum(x)

  /** `np.nanmean` of a matrix or vector: [[NpVecOps]]' `nanmean`. */
  def nanmean(x: Mat[Double]): Double = NpVecOps.nanmean(x)

  /** `np.nanvar` of a matrix or vector: [[NpVecOps]]' `nanvar`. */
  def nanvar(x: Mat[Double]): Double = NpVecOps.nanvar(x)

  /** `np.nanvar` of a matrix or vector: [[NpVecOps]]' `nanvar`. */
  def nanvar(x: Mat[Double], ddof: Int): Double = NpVecOps.nanvar(x)(ddof)

  /** `np.nanstd` of a matrix or vector: [[NpVecOps]]' `nanstd`. */
  def nanstd(x: Mat[Double]): Double = NpVecOps.nanstd(x)

  /** `np.nanstd` of a matrix or vector: [[NpVecOps]]' `nanstd`. */
  def nanstd(x: Mat[Double], ddof: Int): Double = NpVecOps.nanstd(x)(ddof)

  /** `np.nanmax` of a matrix or vector: [[NpVecOps]]' `nanmax`. */
  def nanmax(x: Mat[Double]): Double = NpVecOps.nanmax(x)

  /** `np.nanmin` of a matrix or vector: [[NpVecOps]]' `nanmin`. */
  def nanmin(x: Mat[Double]): Double = NpVecOps.nanmin(x)

  /** `np.fsum` of a matrix or vector: [[NpVecOps]]' `fsum`. */
  def fsum(x: Mat[Double]): Double = NpVecOps.fsum(x)

  /** `np.fmean` of a matrix or vector: [[NpVecOps]]' `fmean`. */
  def fmean(x: Mat[Double]): Double = NpVecOps.fmean(x)

  /** `np.count_nonzero` of a matrix or vector: [[NpVecOps]]' `count_nonzero`. */
  def count_nonzero(x: Mat[Double]): Int = NpVecOps.count_nonzero(x)

  /** `np.median_abs_deviation` of a matrix or vector: [[NpVecOps]]' `median_abs_deviation`. */
  def median_abs_deviation(x: Mat[Double]): Double = NpVecOps.median_abs_deviation(x)

  /** `np.median_abs_deviation` of a matrix or vector: [[NpVecOps]]' `median_abs_deviation`. */
  def median_abs_deviation(x: Mat[Double], scale: Double): Double = NpVecOps.median_abs_deviation(x)(scale)

  /** `np.spearmanr` of a matrix or vector: [[NpVecOps]]' `spearmanr`. */
  def spearmanr(x: Mat[Double], b: Mat[Double]): Double = NpVecOps.spearmanr(x)(b)

  /** `np.searchsorted(a, v)` of a vector. */
  @annotation.targetName("cvSearchsorted")
  def searchsorted(a: CVec[Double], v: Double): Int = NpVecOps.searchsorted(a)(v)

  /** `np.searchsorted(a, v, side=)` of a vector. */
  @annotation.targetName("cvSearchsortedSide")
  def searchsorted(a: CVec[Double], v: Double, side: String): Int = NpVecOps.searchsorted(a)(v, side)

  /** `np.searchsorted(a, v)` of a vector, a position for each of `v`. */
  @annotation.targetName("cvSearchsortedEach")
  def searchsorted(a: CVec[Double], v: Mat[Double]): CVec[Int] = NpVecOps.searchsorted(a)(v)

  /** `np.searchsorted(a, v, side=)` of a vector, a position for each of `v`. */
  @annotation.targetName("cvSearchsortedEachSide")
  def searchsorted(a: CVec[Double], v: Mat[Double], side: String): CVec[Int] = NpVecOps.searchsorted(a)(v, side)

  /** `np.nonzero(x)[0]` of a vector. */
  @annotation.targetName("cvNonzero")
  def nonzero(x: CVec[Double]): CVec[Int] = NpVecOps.nonzero(x)

  /** The positions that sort a vector descending. */
  @annotation.targetName("cvArgsortDesc")
  def argsort_desc(x: CVec[Double]): CVec[Int] = NpVecOps.argsort_desc(x)

  /** `np.take(x, indices)` of a vector. */
  @annotation.targetName("cvTake")
  def take[T: ClassTag](x: CVec[T], indices: Mat[Int]): CVec[T] = NpVecOps.take(x)(indices)

  /** `np.compress(mask, x)` of a vector. */
  @annotation.targetName("cvCompress")
  def compress[T: ClassTag](mask: Mat[Boolean], x: CVec[T]): CVec[T] = NpVecOps.compress(x)(mask)

  /** `np.delete(x, indices)` of a vector. */
  @annotation.targetName("cvDelete")
  def delete[T: ClassTag](x: CVec[T], indices: Mat[Int]): CVec[T] = NpVecOps.delete(x)(indices)

  /** `np.searchsorted(a, v)` of a vector. */
  @annotation.targetName("rvSearchsorted")
  def searchsorted(a: RVec[Double], v: Double): Int = NpVecOps.searchsorted(a)(v)

  /** `np.searchsorted(a, v, side=)` of a vector. */
  @annotation.targetName("rvSearchsortedSide")
  def searchsorted(a: RVec[Double], v: Double, side: String): Int = NpVecOps.searchsorted(a)(v, side)

  /** `np.searchsorted(a, v)` of a vector, a position for each of `v`. */
  @annotation.targetName("rvSearchsortedEach")
  def searchsorted(a: RVec[Double], v: Mat[Double]): RVec[Int] = NpVecOps.searchsorted(a)(v)

  /** `np.searchsorted(a, v, side=)` of a vector, a position for each of `v`. */
  @annotation.targetName("rvSearchsortedEachSide")
  def searchsorted(a: RVec[Double], v: Mat[Double], side: String): RVec[Int] = NpVecOps.searchsorted(a)(v, side)

  /** `np.nonzero(x)[0]` of a vector. */
  @annotation.targetName("rvNonzero")
  def nonzero(x: RVec[Double]): RVec[Int] = NpVecOps.nonzero(x)

  /** The positions that sort a vector descending. */
  @annotation.targetName("rvArgsortDesc")
  def argsort_desc(x: RVec[Double]): RVec[Int] = NpVecOps.argsort_desc(x)

  /** `np.take(x, indices)` of a vector. */
  @annotation.targetName("rvTake")
  def take[T: ClassTag](x: RVec[T], indices: Mat[Int]): RVec[T] = NpVecOps.take(x)(indices)

  /** `np.compress(mask, x)` of a vector. */
  @annotation.targetName("rvCompress")
  def compress[T: ClassTag](mask: Mat[Boolean], x: RVec[T]): RVec[T] = NpVecOps.compress(x)(mask)

  /** `np.delete(x, indices)` of a vector. */
  @annotation.targetName("rvDelete")
  def delete[T: ClassTag](x: RVec[T], indices: Mat[Int]): RVec[T] = NpVecOps.delete(x)(indices)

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

  /** NumPy's `np.linalg` on matrices: `np.linalg.lstsq(a, b)`. The Rust twin is `uni::np::linalg`. */
  object linalg:

    /** LAPACK's machine precision, `dlamch('E')`: what `gelsd` takes for an `rcond` outside (0, 1). */
    private val LapackEps = math.ulp(1.0) / 2

    /** The most columns a square solve takes on the JVM, by a one-sided Jacobi SVD; above, LAPACK's `gelsd` is faster.
     *  Tuning, not contract, as are the two below: they decide which rounding a result carries. */
    private val JacobiCols = 8

    /** Past `JacobiCols` columns, the QR runs on the JVM only for an `a` with at least `TallRatio` times as many rows
     *  as columns and at most `QrCols` columns; LAPACK's `gelsd` on the whole of `a` is faster otherwise. */
    private val TallRatio = 2
    private val QrCols    = 200

    /** An `a` whose largest magnitude lies outside [2^-400, 2^400] is scaled by a power of two first, so that no sum of
     *  squares in the QR or the Jacobi sweeps overflows or underflows. */
    private val ScaleExponent = 400

    /** `np.linalg.lstsq(a, b)`: the form with `rcond` at NumPy's default, machine epsilon times the larger dimension of `a`. */
    def lstsq(a: Mat[Double], b: Mat[Double]): (Mat[Double], Array[Double], Int, Array[Double]) =
      lstsq(a, b, math.ulp(1.0) * math.max(a.rows, a.cols))

    /**
     * `np.linalg.lstsq(a, b, rcond=rcond)`: `(x, residuals, rank, s)`. `x` minimises `‖a·x − b‖` for each column of
     * `b`, the least-norm such `x` when `a` lacks full rank; `residuals` holds each column's sum of squared
     * residuals when `a` has more rows than columns and full column rank, and is empty otherwise; `s` holds the
     * singular values of `a`, descending. Singular values at or below `rcond` times the largest count as zero; an
     * `rcond` outside (0, 1) means LAPACK's machine precision, as in NumPy.
     *
     * A tall `a` (more rows than columns, and either at most `JacobiCols` columns or at least `TallRatio` times as
     * many rows as columns and at most `QrCols` columns) is first reduced on the JVM by a Householder QR to its square
     * triangle. A square solve of at most `JacobiCols` columns is a one-sided Jacobi SVD on the JVM, any other solve
     * LAPACK's `gelsd` (NumPy's driver); the residuals are the squares of `Qᵀb` below row n, as NumPy's are. The values
     * agree with NumPy's to a tolerance (a relative 1e-10 on a well-conditioned `a`), not to the bit, and a singular
     * value within rounding of the cut-off may count differently. An `a` holding a NaN or an infinity throws
     * `IllegalArgumentException` where NumPy raises `LinAlgError`.
     */
    def lstsq(a: Mat[Double], b: Mat[Double], rcond: Double): (Mat[Double], Array[Double], Int, Array[Double]) =
      val (m, n, k) = (a.rows, a.cols, b.cols)
      require(b.rows == m, s"lstsq: b has ${b.rows} rows, a has $m")
      val rowA = a.flatten
      val top  = largestMagnitude(rowA)
      require(!top.isNaN, "lstsq: a holds a NaN or an infinity")
      val scale = scaling(top)
      val ca    = columnMajor(rowA, m, n, scale)
      val cb    = columnMajor(b.flatten, m, k, 1.0)
      val ((x, rank, s), residuals) =
        if m > n && (n <= JacobiCols || (m >= TallRatio * n && n <= QrCols)) then
          householder(ca, m, n, cb, k)
          val below  = tails(cb, m, n, k)
          val solved = squareSolve(triangle(ca, m, n), leading(cb, m, n, k), n, k, rcond)
          (solved, if solved._2 == n then below else Array.empty[Double])
        else if m == 0 then ((new Array[Double](n * k), 0, Array.empty[Double]), Array.empty[Double])
        else if m == n then (squareSolve(ca, cb, n, k, rcond), Array.empty[Double])
        else
          val solved = gelsd(ca, m, n, cb, k, rcond)
          (solved, if m > n && solved._2 == n then tails(cb, m, n, k) else Array.empty[Double])
      if scale == 1.0 then (Mat.create(x, n, k), residuals, rank, s)
      else (Mat.create(x.map(_ * scale), n, k), residuals, rank, s.map(_ / scale))

    /** The largest magnitude in `a`, or NaN when `a` holds a NaN or an infinity. */
    private def largestMagnitude(a: Array[Double]): Double =
      var top    = 0.0
      var finite = true
      var i = 0
      while i < a.length do
        val v = math.abs(a(i))
        if v > top then top = v
        if !(v <= Double.MaxValue) then finite = false
        i += 1
      if finite then top else Double.NaN

    /** Each column's sum of squares below row n of the column-major m×k `b`. */
    private def tails(b: Array[Double], m: Int, n: Int, k: Int): Array[Double] =
      Array.tabulate(k)(j => dot(b, j * m + n, b, j * m + n, m - n))

    /** The power of two that brings a largest magnitude `top` near 1 when it lies outside the safe range, else 1. */
    private def scaling(top: Double): Double =
      val limit = math.scalb(1.0, ScaleExponent)
      if top > 0.0 && (top < 1.0 / limit || top > limit) then math.scalb(1.0, -math.getExponent(top)) else 1.0

    /** The row-major r×c `a`, times `scale`, laid out by columns. */
    private def columnMajor(a: Array[Double], r: Int, c: Int, scale: Double): Array[Double] =
      val out = new Array[Double](r * c)
      var i = 0
      while i < r do
        var j = 0
        while j < c do
          out(j * r + i) = a(i * c + j) * scale
          j += 1
        i += 1
      out

    /** The first `rows` rows of the column-major r×c `a`. */
    private def leading(a: Array[Double], r: Int, rows: Int, c: Int): Array[Double] =
      val out = new Array[Double](rows * c)
      var j = 0
      while j < c do
        System.arraycopy(a, j * r, out, j * rows, rows)
        j += 1
      out

    /** The upper triangle of the first n rows of the column-major r×n `a`, as an n×n column-major matrix. */
    private def triangle(a: Array[Double], r: Int, n: Int): Array[Double] =
      val out = new Array[Double](n * n)
      var j = 0
      while j < n do
        System.arraycopy(a, j * r, out, j * n, j + 1)
        j += 1
      out

    /** `x(xo until xo + len) · y(yo until yo + len)`, over four running sums. */
    private def dot(x: Array[Double], xo: Int, y: Array[Double], yo: Int, len: Int): Double =
      var s0 = 0.0
      var s1 = 0.0
      var s2 = 0.0
      var s3 = 0.0
      var i  = 0
      while i < len - 3 do
        s0 += x(xo + i) * y(yo + i)
        s1 += x(xo + i + 1) * y(yo + i + 1)
        s2 += x(xo + i + 2) * y(yo + i + 2)
        s3 += x(xo + i + 3) * y(yo + i + 3)
        i += 4
      var rest = 0.0
      while i < len do
        rest += x(xo + i) * y(yo + i)
        i += 1
      ((s0 + s1) + (s2 + s3)) + rest

    /** `y(yo until yo + len) -= f · x(xo until xo + len)`. */
    private def subtractScaled(f: Double, x: Array[Double], xo: Int, y: Array[Double], yo: Int, len: Int): Unit =
      var i = 0
      while i < len do
        y(yo + i) -= f * x(xo + i)
        i += 1

    /**
     * Householder QR of the column-major m×n `a` (m > n) in place, its reflections applied to the column-major m×k
     * `b`: on return the upper triangle of `a`'s first n rows holds R, with R(j, j) of the sign opposite to the
     * column's leading element, and `b` holds Qᵀb.
     */
    private def householder(a: Array[Double], m: Int, n: Int, b: Array[Double], k: Int): Unit =
      var j = 0
      while j < n do
        val at   = j * m + j
        val len  = m - j
        val norm = math.sqrt(dot(a, at, a, at, len))
        if norm != 0.0 then
          val lead = a(at)
          val beta = if lead >= 0.0 then -norm else norm
          a(at) = lead - beta
          val tau = -1.0 / (beta * (lead - beta))
          var c = j + 1
          while c < n do
            subtractScaled(tau * dot(a, at, a, c * m + j, len), a, at, a, c * m + j, len)
            c += 1
          c = 0
          while c < k do
            subtractScaled(tau * dot(a, at, b, c * m + j, len), a, at, b, c * m + j, len)
            c += 1
          a(at) = beta
        j += 1

    /** The least-norm `x` minimising `‖u·x − c‖` for the column-major n×n `u` and n×k `c`, both overwritten:
     *  `(x row-major n×k, rank, singular values of u descending)`. */
    private def squareSolve(u: Array[Double], c: Array[Double], n: Int, k: Int, rcond: Double): (Array[Double], Int, Array[Double]) =
      if n == 0 then (Array.empty[Double], 0, Array.empty[Double])
      else if n <= JacobiCols then jacobiSolve(u, c, n, k, if rcond > 0.0 && rcond < 1.0 then rcond else LapackEps)
      else gelsd(u, n, n, c, k, rcond)

    /** [[squareSolve]] by a one-sided Jacobi SVD of `u`, singular values at or below `ratio` times the largest counted
     *  as zero. */
    private def jacobiSolve(u: Array[Double], c: Array[Double], n: Int, k: Int, ratio: Double): (Array[Double], Int, Array[Double]) =
      val v     = jacobi(u, n, n)
      val norms = Array.tabulate(n)(j => math.sqrt(dot(u, j * n, u, j * n, n)))
      val order = Array.range(0, n).sortWith((p, q) => norms(p) > norms(q))
      val s     = order.map(norms)
      val cut   = ratio * s(0)
      val rank  = s.count(_ > cut)
      val x     = new Array[Double](n * k)
      var l = 0
      while l < k do
        var t = 0
        while t < rank do
          val j = order(t)
          val y = dot(u, j * n, c, l * n, n) / s(t) / s(t)
          var row = 0
          while row < n do
            x(row * k + l) += y * v(j * n + row)
            row += 1
          t += 1
        l += 1
      (x, rank, s)

    /** One-sided (Hestenes) Jacobi on the columns of the column-major r×n `u`, in place, until every pair is orthogonal
     *  to working precision: returns the column-major n×n rotation `v` that `u` was multiplied by. */
    private def jacobi(u: Array[Double], r: Int, n: Int): Array[Double] =
      val v = new Array[Double](n * n)
      var d = 0
      while d < n do
        v(d * n + d) = 1.0
        d += 1
      var sweep   = 0
      var rotated = true
      while rotated && sweep < 100 do
        rotated = false
        var p = 0
        while p < n - 1 do
          var q = p + 1
          while q < n do
            rotated = rotate(u, v, r, n, p, q) || rotated
            q += 1
          p += 1
        sweep += 1
      v

    /** One Jacobi rotation of columns `p` and `q` of `u` (r×n) and `v` (n×n); false, and nothing turned, when the two
     *  columns of `u` are already orthogonal to working precision. */
    private def rotate(u: Array[Double], v: Array[Double], r: Int, n: Int, p: Int, q: Int): Boolean =
      val po    = p * r
      val qo    = q * r
      var alpha = 0.0
      var beta  = 0.0
      var gamma = 0.0
      var i = 0
      while i < r do
        val up = u(po + i)
        val uq = u(qo + i)
        alpha += up * up
        beta += uq * uq
        gamma += up * uq
        i += 1
      if gamma == 0.0 || math.abs(gamma) <= math.ulp(1.0) * math.sqrt(alpha) * math.sqrt(beta) then false
      else
        val zeta = (beta - alpha) / (2.0 * gamma)
        val t    = (if zeta >= 0.0 then 1.0 else -1.0) / (math.abs(zeta) + math.sqrt(1.0 + zeta * zeta))
        val cos  = 1.0 / math.sqrt(1.0 + t * t)
        val sin  = cos * t
        turn(u, po, qo, r, cos, sin)
        turn(v, p * n, q * n, n, cos, sin)
        true

    /** Columns at `po` and `qo` of `a`, `len` long, turned by the rotation (cos, sin). */
    private def turn(a: Array[Double], po: Int, qo: Int, len: Int, cos: Double, sin: Double): Unit =
      var i = 0
      while i < len do
        val ap = a(po + i)
        val aq = a(qo + i)
        a(po + i) = cos * ap - sin * aq
        a(qo + i) = sin * ap + cos * aq
        i += 1

    /** LAPACK's `gelsd` on the column-major m×n `a` and m×k `b`, both overwritten: `(x row-major n×k, rank, singular
     *  values descending)`. When m ≥ n, `b` is solved in place, and its rows below n then hold Qᵀb's, whose squares
     *  are the residuals. A `b` of no columns goes to LAPACK as one column of zeros, which it accepts where it
     *  refuses an empty one; the singular values and rank do not depend on it. */
    private def gelsd(a: Array[Double], m: Int, n: Int, b: Array[Double], k: Int, rcond: Double): (Array[Double], Int, Array[Double]) =
      val ldb    = math.max(m, n)
      val cols   = math.max(k, 1)
      val padded =
        if ldb == m && k > 0 then b
        else Array.tabulate(ldb * cols)(at => if at % ldb < m && at / ldb < k then b(at / ldb * m + at % ldb) else 0.0)
      val s      = new Array[Double](math.min(m, n))
      val rank   =
        if Mat.lapackViaNetlib then LapackNetlib.dgelsd(m, n, cols, a, padded, ldb, s, rcond)
        else bundledGelsd(m, n, cols, a, padded, ldb, s, rcond)
      (Array.tabulate(n * k)(at => padded(at % k * ldb + at / k)), rank, s)

    /** `dgelsd` through the bundled OpenBLAS's Fortran entry, which, as NumPy's call does, leaves a NaN in `b` to the
     *  solve (LAPACKE's entry refuses one). Returns the rank. */
    private def bundledGelsd(m: Int, n: Int, k: Int, a: Array[Double], b: Array[Double], ldb: Int, s: Array[Double],
        rcond: Double): Int =
      import org.bytedeco.openblas.global.openblas.LAPACK_dgelsd
      BundledOpenBlas.ready()
      val rank  = new Array[Int](1)
      val info  = new Array[Int](1)
      val query = new Array[Double](1)
      val sized = new Array[Int](1)
      def call(work: Array[Double], iwork: Array[Int], lwork: Int): Unit =
        LAPACK_dgelsd(Array(m), Array(n), Array(k), a, Array(m), b, Array(ldb), s, Array(rcond), rank, work, Array(lwork), iwork, info)
        if info(0) != 0 then throw ArithmeticException(s"dgelsd failed with info=${info(0)}")
      call(query, sized, -1)
      val lwork = math.max(1, query(0).toInt)
      call(new Array[Double](lwork), new Array[Int](math.max(sized(0), LapackNetlib.gelsdIworkLength(m, n))), lwork)
      rank(0)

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
