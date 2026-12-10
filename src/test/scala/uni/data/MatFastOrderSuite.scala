package uni.data

import munit.FunSuite

/**
 * The doubles' fast paths of `Mat.sort`, `argsort`, `percentile`, `median` and `clip` give the results of the
 * general path, element for element and bit for bit: an ordering that compares as the default does, and is not the
 * default, takes the general path, and a reference built here stands for the percentile.
 */
class MatFastOrderSuite extends FunSuite:

  private val general: Ordering[Double] = (a, b) => java.lang.Double.compare(a, b)

  private def bits(x: Array[Double]): Vector[Long] = x.toVector.map(java.lang.Double.doubleToRawLongBits)

  /** As [[bits]] with every NaN one value: arithmetic on several NaNs gives a NaN whose payload the hardware picks. */
  private def values(x: Array[Double]): Vector[Long] = x.toVector.map(one)

  private def one(x: Double): Long = if x.isNaN then 0x7ff8000000000000L else java.lang.Double.doubleToRawLongBits(x)

  private val negativeNaN = java.lang.Double.longBitsToDouble(0xfff8000000000001L)
  private val payloadNaN  = java.lang.Double.longBitsToDouble(0x7ff8000000000123L)

  private val special = Array(Double.NaN, -0.0, 0.0, Double.PositiveInfinity, Double.NegativeInfinity, payloadNaN, 0.0, -0.0, 1.0, 1.0)

  private def corpora: Seq[(String, Array[Double])] =
    val rng = new java.util.Random(31)
    def plain(n: Int)  = Array.fill(n)(rng.nextGaussian() * 5.0)
    def tied(n: Int)   = Array.fill(n)(rng.nextInt(7).toDouble - 3.0)
    def odd(n: Int)    = Array.fill(n)(if rng.nextInt(4) == 0 then special(rng.nextInt(special.length)) else rng.nextGaussian())
    def signed(n: Int) = odd(n).updated(n / 2, negativeNaN)
    for
      n         <- Seq(1, 2, 5, 12, 100, 5000)
      (name, a) <- Seq(("plain", plain(n)), ("tied", tied(n)), ("special", odd(n)), ("negative NaN", signed(n)))
    yield (s"$name $n", a)

  test("sort and argsort along every axis"):
    for (name, a) <- corpora do
      val shapes = Seq((a.length, 1), (1, a.length)) ++ (if a.length % 4 == 0 then Seq((a.length / 4, 4), (4, a.length / 4)) else Nil)
      for (rows, cols) <- shapes; axis <- Seq(-1, 0, 1) do
        val m = Mat.create(a.clone, rows, cols)
        assertEquals(bits(m.sort(axis).toArray), bits(m.sort(axis)(using general).toArray), s"sort $name ${rows}x$cols axis $axis")
        assertEquals(m.argsort(axis).toArray.toVector, m.argsort(axis)(using general).toArray.toVector, s"argsort $name ${rows}x$cols axis $axis")
        val view = m.T
        assertEquals(bits(view.sort(axis).toArray), bits(view.sort(axis)(using general).toArray), s"sort of a view $name axis $axis")
        assertEquals(view.argsort(axis).toArray.toVector, view.argsort(axis)(using general).toArray.toVector, s"argsort of a view $name axis $axis")

  test("percentile and median"):
    def reference(a: Array[Double], p: Double): Double =
      val sorted = a.clone
      java.util.Arrays.sort(sorted)
      val n = sorted.length
      if n == 1 then sorted(0)
      else
        val idx = (p / 100.0) * (n - 1)
        val lo  = idx.toInt
        val hi  = math.min(lo + 1, n - 1)
        sorted(lo) + (idx - lo) * (sorted(hi) - sorted(lo))
    for (name, a) <- corpora do
      val m = Mat.create(a.clone, a.length, 1)
      for p <- Seq(0.0, 1.0, 12.5, 50.0, 73.3, 99.0, 100.0) do
        assertEquals(one(m.percentile(p)), one(reference(a, p)), s"percentile $p $name")
      assertEquals(one(m.median), one(reference(a, 50.0)), s"median $name")
      if a.length % 4 == 0 then
        val wide = Mat.create(a.clone, a.length / 4, 4)
        val cols = wide.percentile(30.0, 0).toArray
        assertEquals(values(cols), values(Array.tabulate(4)(j => reference(Array.tabulate(a.length / 4)(i => a(i * 4 + j)), 30.0))), s"by column $name")

  test("clip"):
    for (name, a) <- corpora; (lo, hi) <- Seq((-1.0, 1.0), (0.0, 0.0), (-0.0, 0.0), (0.0, Double.PositiveInfinity), (Double.NegativeInfinity, -0.0)) do
      val m = Mat.create(a.clone, a.length, 1)
      assertEquals(bits(m.clip(lo, hi).toArray), bits(m.clip(lo, hi)(using general).toArray), s"clip $lo $hi $name")
      assertEquals(bits(m.T.clip(lo, hi).toArray), bits(m.T.clip(lo, hi)(using general).toArray), s"clip of a view $lo $hi $name")

  test("the sequential sum is a plain loop's"):
    for (name, a) <- corpora do
      val want = a.foldLeft(0.0)(_ + _)
      assertEquals(one(Mat.create(a.clone, a.length, 1).sumSequential), one(want), name)
      assertEquals(one(Mat.create(a.clone, 1, a.length).T.sumSequential), one(want), s"view $name")
    assertEquals(Mat.create(Array(1, 2, 3, 4), 2, 2).sumSequential, 10)
