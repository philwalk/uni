package uni.data

import munit.FunSuite
import uni.*

/**
 * Checks [[np]] against NumPy's and SciPy's own output, committed in
 * `test-data/numpy-array-parity/numpy-reference.txt` by `py/gen_numpy_array_reference.py`, and the
 * `StrictMath` reference the Rust twin's `exp` and `expm1` are held to.
 *
 * The Rust port checks the same files (`rust/tests/np_numpy.rs`, `rust/src/fdlibm.rs`). A case is a
 * function name, its arguments and its result as 64-bit words; results marked `~` come from the
 * platform's libm or BLAS in NumPy and are held to a few ulps, every other to the bit.
 */
class NpSuite extends FunSuite:

  private val NaNWord = 0x7ff8000000000000L
  private val Ulps    = 4L

  private final case class Case(name: String, args: Vector[Array[Long]], kind: String, want: Array[Long])

  private def lines(relative: String): Vector[String] =
    val p = s"${sys.props.getOrElse("user.dir", ".")}/$relative".asPath
    require(p.isFile, s"missing ${p.posx}")
    p.lines.iterator.map(_.trim).filter(l => l.nonEmpty && !l.startsWith("#")).toVector

  private def wordsOf(fields: Array[String]): Array[Long] = fields.drop(2).map(java.lang.Long.parseUnsignedLong(_, 16))

  private val cases: Vector[Case] =
    lines("test-data/numpy-array-parity/numpy-reference.txt").foldLeft(Vector.empty[Case]): (done, line) =>
      val fields = line.split(' ')
      fields(0) match
        case "case" => done :+ Case(fields(1), Vector.empty, "", Array.empty)
        case "arg"  => done.init :+ done.last.copy(args = done.last.args :+ wordsOf(fields))
        case "out"  => done.init :+ done.last.copy(kind = fields(1), want = wordsOf(fields))
        case other  => fail(s"unknown record $other: $line")

  private def floats(words: Array[Long]): Array[Double]   = words.map(java.lang.Double.longBitsToDouble)
  private def places(words: Array[Long]): Array[Int]      = words.map(_.toInt)
  private def flags(words: Array[Long]): Array[Boolean]   = words.map(_ != 0L)
  private def fromFloats(values: Array[Double]): Array[Long] =
    values.map(v => if v.isNaN then NaNWord else java.lang.Double.doubleToRawLongBits(v))
  private def fromPlaces(values: Array[Int]): Array[Long]    = values.map(_.toLong)
  private def fromFlags(values: Array[Boolean]): Array[Long] = values.map(b => if b then 1L else 0L)

  private def matrix(values: Array[Long], shape: Array[Long]): Mat[Double] =
    Mat.create(floats(values), shape(0).toInt, shape(1).toInt)

  private def cells(m: Mat[Double]): Array[Double] = Array.tabulate(m.rows * m.cols)(k => m(k / m.cols, k % m.cols))

  private def root(tag: String, lo: Double, hi: Double): Double =
    val f: Double => Double = tag match
      case "cubic"    => v => v * v * v - v - 2.0
      case "square"   => v => v * v - 2.0
      case "line"     => v => 3.0 * v - 1.0
      case "falling"  => v => 0.5 - v * v * v
      case "endpoint" => v => v - 1.0
      case other      => fail(s"fixture names root function $other, which this test does not define")
    np.bisect(f, lo, hi).getOrElse(fail(s"no sign change for $tag"))

  /** The words [[np]] returns for the case, computed as the generator script computes them. */
  private def compute(function: String, tag: String, a: Vector[Array[Long]]): Array[Long] =
    def f(i: Int): Array[Double] = floats(a(i))
    def scalar(i: Int): Double   = java.lang.Double.longBitsToDouble(a(i)(0))
    def count(i: Int): Int       = a(i)(0).toInt
    def one(v: Double): Array[Long] = fromFloats(Array(v))
    function match
      case "where" if tag.startsWith("scalar") => fromFloats(np.where(flags(a(0)), f(1), scalar(2)))
      case "where"                => fromFloats(np.where(flags(a(0)), f(1), f(2)))
      case "nonzero" if tag.startsWith("bool") => fromPlaces(np.nonzero(flags(a(0))))
      case "nonzero"              => fromPlaces(np.nonzero(f(0)))
      case "concatenate"          => fromFloats(np.concatenate(a.map(floats)*))
      case "roll"                 => fromFloats(np.roll(f(0), count(1)))
      case "take"                 => fromFloats(np.take(f(0), places(a(1))))
      case "delete"               => fromFloats(np.delete(f(0), places(a(1))))
      case "diff"                 => fromFloats(np.diff(f(0)))
      case "clip"                 => fromFloats(np.clip(f(0), scalar(1), scalar(2)))
      case "sort"                 => fromFloats(np.sort(f(0)))
      case "argsort"              => fromPlaces(np.argsort(f(0)))
      case "argsort_desc"         => fromPlaces(np.argsort_desc(f(0)))
      case "unique"               => fromFloats(np.unique(f(0)))
      case "rankdata"             => fromFloats(np.rankdata(f(0), tag.takeWhile(_ != '_')))
      case "searchsorted"         => fromPlaces(np.searchsorted(f(0), f(1), if tag.startsWith("left") then "left" else "right"))
      case "lexsort"              => fromPlaces(np.lexsort(a.map(floats)*))
      case "sum"                  => one(np.sum(f(0)))
      case "mean"                 => one(np.mean(f(0)))
      case "var"                  => one(np.`var`(f(0)))
      case "std"                  => one(np.std(f(0)))
      case "var_ddof"             => one(np.variance(f(0), count(1)))
      case "std_ddof"             => one(np.std(f(0), count(1)))
      case "nansum"               => one(np.nansum(f(0)))
      case "nanmean"              => one(np.nanmean(f(0)))
      case "nanvar"               => one(np.nanvar(f(0)))
      case "nanstd"               => one(np.nanstd(f(0)))
      case "nanvar_ddof"          => one(np.nanvar(f(0), count(1)))
      case "nanstd_ddof"          => one(np.nanstd(f(0), count(1)))
      case "median"               => one(np.median(f(0)))
      case "max"                  => one(np.max(f(0)))
      case "min"                  => one(np.min(f(0)))
      case "argmax"               => fromPlaces(Array(np.argmax(f(0))))
      case "argmin"               => fromPlaces(Array(np.argmin(f(0))))
      case "percentile"           => one(np.percentile(f(0), scalar(1)))
      case "cumsum"               => fromFloats(np.cumsum(f(0)))
      case "maximum_accumulate"   => fromFloats(np.maximum_accumulate(f(0)))
      case "minimum_accumulate"   => fromFloats(np.minimum_accumulate(f(0)))
      case "add_reduceat"         => fromFloats(np.add_reduceat(f(0), places(a(1))))
      case "maximum_reduceat"     => fromFloats(np.maximum_reduceat(f(0), places(a(1))))
      case "nan_to_num"           => fromFloats(np.nan_to_num(f(0)))
      case "nan_to_num_with"      => fromFloats(np.nan_to_num(f(0), scalar(1), scalar(2), scalar(3)))
      case "exp"                  => fromFloats(np.exp(f(0)))
      case "expm1"                => fromFloats(np.expm1(f(0)))
      case "log"                  => fromFloats(np.log(f(0)))
      case "log1p"                => fromFloats(np.log1p(f(0)))
      case "interp"               => fromFloats(np.interp(f(0), f(1), f(2)))
      case "median_abs_deviation" => one(np.median_abs_deviation(f(0), scalar(1)))
      case "expanding_median"     => fromFloats(np.expanding_median(f(0), count(1)))
      case "expanding_mad"        => fromFloats(np.expanding_mad(f(0), count(1)))
      case "rolling_median"       => fromFloats(np.rolling_median(f(0), count(1), count(2)))
      case "rolling_mad"          => fromFloats(np.rolling_mad(f(0), count(1), count(2)))
      case "corrcoef"             => one(np.corrcoef(f(0), f(1)))
      case "spearmanr"            => one(np.spearmanr(f(0), f(1)))
      case "bisect"               => one(root(tag, scalar(0), scalar(1)))
      case "packbits"             => np.packbits(flags(a(0))).map(_ & 0xffL)
      case "unpackbits"           => fromFlags(np.unpackbits(a(0).map(_.toByte)))
      case "unpackbits_n"         => fromFlags(np.unpackbits(a(0).map(_.toByte), count(1)))
      case "packbits_order"       => np.packbits(flags(a(0)), tag.takeWhile(_ != '_')).map(_ & 0xffL)
      case "unpackbits_order"     => fromFlags(np.unpackbits(a(0).map(_.toByte), tag.takeWhile(_ != '_')))
      case "unpackbits_rows"      =>
        val rows = a(0).map(_.toByte).grouped(a(1)(1).toInt).toArray
        fromFlags(np.unpackbits_rows(rows, tag.takeWhile(_ != '_')).flatten)
      case "bitwise_count"        => np.bitwise_count(a(0)).map(_.toLong)
      case "take_along_axis"      =>
        val m       = Mat.create(f(0), a(1)(0).toInt, a(1)(1).toInt)
        val indices = Mat.create(places(a(2)), a(3)(0).toInt, a(3)(1).toInt)
        val picked  = np.take_along_axis(m, indices, count(4))
        fromFloats(Array.tabulate(picked.rows * picked.cols)(k => picked(k / picked.cols, k % picked.cols)))
      case "arange_step"          => fromFloats(np.arange(scalar(0), scalar(1), scalar(2)))
      case "linspace"             => fromFloats(np.linspace(scalar(0), scalar(1), count(2)))
      case "sign"                 => fromFloats(np.sign(f(0)))
      case "abs"                  => fromFloats(np.abs(f(0)))
      case "square"               => fromFloats(np.square(f(0)))
      case "sqrt"                 => fromFloats(np.sqrt(f(0)))
      case "isfinite"             => fromFlags(np.isfinite(f(0)))
      case "isnan"                => fromFlags(np.isnan(f(0)))
      case "isinf"                => fromFlags(np.isinf(f(0)))
      case "maximum"              => fromFloats(if tag == "scalar" then np.maximum(f(0), scalar(1)) else np.maximum(f(0), f(1)))
      case "minimum"              => fromFloats(if tag == "scalar" then np.minimum(f(0), scalar(1)) else np.minimum(f(0), f(1)))
      case "compress"             => fromFloats(np.compress(flags(a(0)), f(1)))
      case "putmask"              =>
        val x = f(0)
        if tag == "scalar" then np.putmask(x, flags(a(1)), scalar(2)) else np.putmask(x, flags(a(1)), f(2))
        fromFloats(x)
      case "place"                =>
        val x = f(0)
        np.place(x, flags(a(1)), f(2))
        fromFloats(x)
      case "count_nonzero"        => fromPlaces(Array(np.count_nonzero(f(0))))
      case "append"               => fromFloats(if tag == "scalar" then np.append(f(0), scalar(1)) else np.append(f(0), f(1)))
      case "stack" | "column_stack" =>
        val series  = a.filter(_.length > 1).map(floats)
        val stacked = if function == "stack" then np.stack(series, a.last(0).toInt) else np.column_stack(series*)
        fromFloats(cells(stacked))
      case "fsum"                 => one(np.fsum(f(0)))
      case "fmean"                => one(np.fmean(f(0)))
      case "quantiles"            => fromFloats(np.quantiles(f(0), count(1)))
      case "combinations"         => fromFloats(np.combinations(f(0), count(1)).flatten.toArray)
      case "astype"               =>
        tag match
          case "float32"      => fromFloats(np.astype[Double](np.astype[np.float32](f(0))))
          case "int64"        => np.astype[np.int64](f(0))
          case "int32"        => np.astype[np.int32](f(0)).map(_.toLong)
          case "int_to_float" => fromFloats(np.astype[np.float64](a(0)))
          case "int_to_uint8" => np.astype[Byte](a(0)).map(_ & 0xffL)
          case "to_bool"      => fromFlags(np.astype[Boolean](f(0)))
          case other          => fail(s"unknown astype case $other")
      case "tobytes"              =>
        val written = tag match
          case "float64" => np.tobytes(f(0))
          case "float32" => np.tobytes(np.astype[Float](f(0)))
          case "int64"   => np.tobytes(a(0))
          case "uint8"   => np.tobytes(np.astype[Byte](a(0)))
          case other     => fail(s"unknown tobytes case $other")
        written.map(_ & 0xffL)
      case "maximum_accumulate_axis" => fromFloats(cells(np.maximum_accumulate(matrix(a(0), a(1)), count(2))))
      case "minimum_accumulate_axis" => fromFloats(cells(np.minimum_accumulate(matrix(a(0), a(1)), count(2))))
      case "add_reduceat_axis"       => fromFloats(cells(np.add_reduceat(matrix(a(0), a(1)), places(a(2)), count(3))))
      case "maximum_reduceat_axis"   => fromFloats(cells(np.maximum_reduceat(matrix(a(0), a(1)), places(a(2)), count(3))))
      case "nanmax"               => one(np.nanmax(f(0)))
      case "nanmin"               => one(np.nanmin(f(0)))
      case "max_initial"          => one(np.max_initial(f(0), scalar(1)))
      case "min_initial"          => one(np.min(f(0), scalar(1)))
      case "drawdown"             =>
        val seen = np.drawdown(f(0), scalar(1))
        fromFloats(Array(seen.deepest, seen.total, seen.below.toDouble))
      case "drawdown_from"        =>
        val seen    = np.drawdown_from(f(0), scalar(1), scalar(2))
        val resumed = f(0).foldLeft(np.DrawdownWalk(scalar(1), scalar(2)))(_.push(_))
        assertEquals(bits(Array(resumed.deepest, resumed.path)), bits(Array(seen.deepest, seen.total)))
        assertEquals(resumed.below, seen.below)
        fromFloats(Array(seen.deepest, seen.total, seen.below.toDouble))
      case "roll_bits"            =>
        val set   = flags(a(0))
        val words = new Array[Long]((set.length + 63) / 64)
        set.indices.filter(i => set(i)).foreach(i => words(i / 64) |= 1L << (i % 64))
        val rolled = np.roll_bits(words, set.length, count(1), a(2)(0).toInt)
        Array.tabulate(set.length)(i => (rolled(i / 64) >>> (i % 64)) & 1L)
      case "nnls"                 =>
        val (x, norm) = np.nnls(matrix(a(0), a(1)), f(2))
        fromFloats(x :+ norm)
      case "lstsq" | "lstsq_rcond" =>
        val (a0, b0) = (matrix(a(0), a(1)), matrix(a(2), a(3)))
        val (x, residuals, rank, s) = if function == "lstsq" then np.linalg.lstsq(a0, b0) else np.linalg.lstsq(a0, b0, scalar(4))
        fromFloats(Array(rank.toDouble) ++ cells(x) ++ residuals ++ s)
      case other                  => fail(s"fixture names function $other, which this test cannot call")

  /** How far apart two doubles are, in representable values. */
  private def ulpsApart(a: Long, b: Long): Long =
    def line(w: Long): Long = if w < 0 then Long.MinValue - w else w
    math.abs(line(a) - line(b))

  private def agrees(c: Case, got: Array[Long]): Boolean =
    got.length == c.want.length && got.indices.forall: i =>
      val (g, w) = (got(i), c.want(i))
      def close(relative: Double): Boolean =
        val (gv, wv) = (java.lang.Double.longBitsToDouble(g), java.lang.Double.longBitsToDouble(w))
        math.abs(gv - wv) <= relative * math.max(math.abs(wv), 1.0)
      g == w || (c.kind == "~" && g != NaNWord && w != NaNWord && ulpsApart(g, w) <= Ulps) || (c.kind == "t" && close(1e-9)) ||
        (c.kind == "l" && close(1e-10))

  test("np matches the NumPy reference"):
    assert(cases.length > 400, s"only ${cases.length} cases in the fixture")
    val failures = cases.flatMap: c =>
      val Array(function, tag) = c.name.split("#", 2)
      val got                  = compute(function, tag, c.args)
      Option.when(!agrees(c, got)):
        val at = got.indices.find(i => i >= c.want.length || got(i) != c.want(i)).getOrElse(got.length)
        s"${c.name}: ${got.length} words for ${c.want.length}, first difference at $at"
    assert(failures.isEmpty, s"${failures.length} of ${cases.length} cases differ from NumPy:\n  ${failures.mkString("\n  ")}")

  test("a scalar or an array is taken alike"):
    val a = Array(1.0, 2.0, 2.0, 5.0)
    assertEquals(np.searchsorted(a, 2.0), 1)
    assertEquals(np.searchsorted(a, 2.0, "right"), 3)
    assertEquals(np.searchsorted(a, Array(0.0, 9.0)).toVector, Vector(0, 4))
    assertEquals(np.log(1.0), 0.0)
    assertEquals(np.interp(1.5, Array(1.0, 2.0), Array(10.0, 20.0)), 15.0)
    assertEquals(np.nan_to_num(Double.NaN), 0.0)
    assertEquals(np.where(Array(true, false), 1L, 0L).toVector, Vector(1L, 0L))
    assertEquals(np.where(Array(true, false), Array("a", "b"), Array("c", "d")).toVector, Vector("a", "d"))
    assertEquals(np.rankdata(Array(10.0, 30.0, 10.0)).toVector, Vector(1.5, 3.0, 1.5))
    assertEquals(np.median_abs_deviation(Array(1.0, 2.0, 4.0), np.NORMAL_SCALE), 1.0 / np.NORMAL_SCALE)
    assertEquals(np.variance(a), np.`var`(a))
    assertEquals(np.bisect(v => v * v + 1.0, -1.0, 1.0), None)
    assertEquals(np.bisect(v => v - 0.3, 0.0, 1.0, 0.0, 0.0, 3), None)
    val closest = np.bisect(v => v * v - 2.0, 0.0, 2.0, 0.0, 0.0, 200).get
    assert(math.abs(closest - math.sqrt(2.0)) <= 2.0 * math.ulp(1.0), closest.toString)
    assertEquals(np.searchsorted_ord(Vector(3, 7, 7, 12), 7, "left"), 1)
    assertEquals(np.searchsorted_ord(Vector(3, 7, 7, 12), 7, "right"), 3)
    assertEquals(np.searchsorted_ord(Vector("ant", "bee"), "cat", "left"), 2)
    intercept[IllegalArgumentException](np.searchsorted(a, 1.0, "middle"))

  test("the exp and expm1 reference is StrictMath's"):
    // the Rust twin's `fdlibm` tests hold `exp_strict` and `exp_m1_strict` to the same file
    val rows = lines("test-data/fdlibm-parity/strictmath-reference.txt").map(_.split(' '))
    assertEquals(rows.length, 12000)
    rows.foreach: r =>
      val x   = java.lang.Double.longBitsToDouble(java.lang.Long.parseUnsignedLong(r(1), 16))
      val got = if r(0) == "exp" then np.exp(x) else np.expm1(x)
      if r(2) == "nan" then assert(got.isNaN, s"${r(0)}($x) = $got")
      else assertEquals(java.lang.Double.doubleToRawLongBits(got), java.lang.Long.parseUnsignedLong(r(2), 16), s"${r(0)}($x)")

  private def bits(values: Array[Double]): Vector[Long] = fromFloats(values).toVector

  test("log, log1p and expm1 are StrictMath's to the bit"):
    val rng    = NumPyRNG(13L)
    val edges  = Array(0.0, -0.0, 1.0, -1.0, 2.0, 0.5, Double.MinPositiveValue, java.lang.Double.MIN_NORMAL, Double.MaxValue,
      -Double.MaxValue, Double.PositiveInfinity, Double.NegativeInfinity, Double.NaN, 1e-30, -1e-30, 1e-10, 0.41, -0.29, 709.0, -745.0)
    val spread = Array.fill(200000)(math.exp(rng.randn() * 40.0) * (if rng.nextDouble() < 0.5 then -1.0 else 1.0))
    val near   = Array.fill(200000)(rng.randn())
    val x      = edges ++ spread ++ near ++ near.map(_ * 1e-3) ++ near.map(v => 1.0 + v * 1e-6)
    assertEquals(bits(x.map(np.log)), bits(x.map(StrictMath.log)))
    assertEquals(bits(x.map(np.log1p)), bits(x.map(StrictMath.log1p)))
    assertEquals(bits(x.map(np.expm1)), bits(x.map(StrictMath.expm1)))

  test("a long array maps to the same bits as its elements"):
    val rng   = NumPyRNG(11L)
    val x     = Array.fill(100000)(rng.randn() * 30.0)
    val above = x.map(math.abs)
    assertEquals(bits(np.exp(x)), bits(x.map(v => np.exp(v))))
    assertEquals(bits(np.expm1(x)), bits(x.map(v => np.expm1(v))))
    assertEquals(bits(np.log(above)), bits(above.map(v => np.log(v))))
    assertEquals(bits(np.log1p(above)), bits(above.map(v => np.log1p(v))))

  test("the fast paths agree with the plain definitions"):
    val rng = NumPyRNG(12L)
    val x   = Array.fill(700)(math.rint(rng.randn() * 4.0) / 2.0) ++ Array(0.0, -0.0, 0.0, -0.0)
    assertEquals(bits(np.sort(x)), bits(x.sortWith((a, b) => java.lang.Double.compare(a, b) < 0)))
    assertEquals(np.argsort(x).toVector, x.indices.sortWith((i, j) => x(i) < x(j)).toVector)
    assertEquals(np.argsort_desc(x).toVector, x.indices.sortWith((i, j) => x(i) > x(j)).toVector)
    val prefixes = (1 to x.length).map(n => x.take(n))
    assertEquals(bits(np.expanding_median(x, 1)), bits(prefixes.map(np.median).toArray))
    assertEquals(bits(np.expanding_mad(x, 1)), bits(prefixes.map(p => np.median_abs_deviation(p)).toArray))
    val withNaN = Array(2.0, Double.NaN, 1.0, -Double.NaN)
    assertEquals(bits(np.sort(withNaN)), Vector(java.lang.Double.doubleToRawLongBits(1.0), java.lang.Double.doubleToRawLongBits(2.0), NaNWord, NaNWord))
    assertEquals(np.argsort(withNaN).toVector, Vector(2, 0, 1, 3))
    assertEquals(np.lexsort(Array(3.0, 1.0, 2.0, 1.0), Array(0.0, 1.0, 0.0, 1.0)).toVector, Vector(2, 0, 1, 3))

  test("a short array sorts as Double.compare orders it"):
    val rng     = NumPyRNG(31L)
    val plain   = (a: Array[Double]) => bits(a.sortWith((p, q) => java.lang.Double.compare(p, q) < 0))
    val normal  = Array.fill(1000)(rng.randn())
    val crowded = Array.fill(3000)(1.0e9 + rng.randn() * 1.0e-3) ++ Array(-1.0e300, 1.0e300)
    val mixed   = normal.take(500) ++ Array(0.0, -0.0, Double.PositiveInfinity, Double.NegativeInfinity, 0.0, -0.0)
    val tied    = Array.fill(2000)(math.rint(rng.randn() * 3.0))
    val same    = Array.fill(100)(2.5)
    val withNaN = normal.take(200) ++ Array(Double.NaN, -Double.NaN)
    Seq(normal, crowded, mixed, tied, same, withNaN, normal.take(48), normal.take(8191), normal.map(-_).sorted).foreach: a =>
      assertEquals(bits(np.sort(a)), plain(a))
    val long = Array.fill(8191)(rng.uniform(-1.0, 1.0))
    assertEquals(bits(np.sort(long)), plain(long))

  /** NumPy's pairwise sum, written plainly. */
  private def plainPairwise(a: Array[Double]): Double =
    if a.length < 8 then a.foldLeft(0.0)(_ + _)
    else if a.length <= 128 then
      val r     = a.take(8)
      val whole = a.length - a.length % 8
      (8 until whole).foreach(i => r(i % 8) += a(i))
      a.drop(whole).foldLeft(((r(0) + r(1)) + (r(2) + r(3))) + ((r(4) + r(5)) + (r(6) + r(7))))(_ + _)
    else
      val half = a.length / 2 - (a.length / 2) % 8
      plainPairwise(a.take(half)) + plainPairwise(a.drop(half))

  private def plainLarger(a: Double, b: Double): Double  = if a.isNaN || a > b then a else b
  private def plainSmaller(a: Double, b: Double): Double = if a.isNaN || a < b then a else b

  /** The first NaN's position, else the first position nothing later beats. */
  private def plainArg(x: Array[Double])(beats: (Double, Double) => Boolean): Int =
    val firstNaN = x.indexWhere(_.isNaN)
    if firstNaN >= 0 then firstNaN else x.indices.foldLeft(0)((best, i) => if beats(x(i), x(best)) then i else best)

  /** A series long enough for every path that runs across cores, with ties and both zeros. */
  private def longSeries(seed: Long, n: Int): Array[Double] =
    val rng = NumPyRNG(seed)
    Array.tabulate(n)(i => if i % 97 == 0 then (if i % 2 == 0 then 0.0 else -0.0) else math.rint(rng.randn() * 1000.0) / 8.0)

  test("a long array reduces as the plain definitions do"):
    val n      = 300001
    val x      = longSeries(21L, n)
    val zeros  = x.map(v => if v > 0.0 then -v else v)
    val marked = x.clone
    marked(123456) = Double.NaN
    marked(234567) = -Double.NaN
    marked(777) = Double.PositiveInfinity
    for series <- Seq(x, zeros, zeros.map(-_), marked) do
      assertEquals(bits(Array(np.max(series))), bits(Array(series.reduceLeft(plainLarger))))
      assertEquals(bits(Array(np.min(series))), bits(Array(series.reduceLeft(plainSmaller))))
      assertEquals(np.argmax(series), plainArg(series)(_ > _))
      assertEquals(np.argmin(series), plainArg(series)(_ < _))
      assertEquals(bits(Array(np.sum(series))), bits(Array(0.0 + plainPairwise(series))))
      assertEquals(bits(np.isnan(series).map(b => if b then 1.0 else 0.0)), bits(series.map(v => if v.isNaN then 1.0 else 0.0)))
      assertEquals(np.isfinite(series).toVector, series.map(v => !v.isNaN && !v.isInfinite).toVector)
      assertEquals(np.count_nonzero(series), series.count(_ != 0.0))
      assertEquals(np.nonzero(series).toVector, series.indices.filter(i => series(i) != 0.0).toVector)
    val sorted = x.sortWith((a, b) => java.lang.Double.compare(a, b) < 0)
    assertEquals(bits(np.sort(x)), bits(sorted))
    assertEquals(bits(Array(np.median(x))), bits(Array(np.mean(Array(sorted(n / 2))))))
    val even = x.take(n - 1).sortWith((a, b) => java.lang.Double.compare(a, b) < 0)
    assertEquals(bits(Array(np.median(x.take(n - 1)))), bits(Array(np.mean(Array(even(n / 2 - 1), even(n / 2))))))
    assertEquals(bits(Array(np.percentile(x, 100.0), np.percentile(x, 0.0))), bits(Array(sorted(n - 1), sorted(0))))
    val place = (n - 1) * (37.5 / 100.0)
    val (lo, t) = (math.floor(place).toInt, place - math.floor(place))
    assertEquals(bits(Array(np.percentile(x, 37.5))), bits(Array(sorted(lo) + (sorted(lo + 1) - sorted(lo)) * t)))
    val y = longSeries(22L, n)
    assertEquals(bits(Array(np.corrcoef(x, y))), bits(Array(Mat.create(x ++ y, 2, n).corrcoef(0, 1))))
    val short = x.take(20000)
    val exact = short.foldLeft(BigDecimal(0))((total, v) => total + BigDecimal(v)).toDouble
    assertEquals(bits(Array(np.fsum(short))), bits(Array(exact)))

  test("a long array maps and selects as the plain definitions do"):
    val n    = 300001
    val x    = longSeries(23L, n)
    val y    = longSeries(24L, n)
    val mask = x.map(_ > 0.0)
    x(4321) = Double.NaN
    y(54321) = Double.NaN
    x(99) = Double.NegativeInfinity
    assertEquals(bits(np.maximum(x, y)), bits(x.zip(y).map(plainLarger)))
    assertEquals(bits(np.minimum(x, y)), bits(x.zip(y).map(plainSmaller)))
    assertEquals(bits(np.maximum(x, 0.5)), bits(x.map(plainLarger(_, 0.5))))
    assertEquals(bits(np.clip(x, -3.0, 2.5)), bits(x.map(v => if v < -3.0 then -3.0 else if v > 2.5 then 2.5 else v)))
    assertEquals(bits(np.abs(x)), bits(x.map(v => math.abs(v))))
    assertEquals(bits(np.sqrt(x)), bits(x.map(v => math.sqrt(v))))
    assertEquals(bits(np.square(x)), bits(x.map(v => v * v)))
    assertEquals(bits(np.sign(x)), bits(x.map(v => np.sign(v))))
    assertEquals(bits(np.nan_to_num(x)), bits(x.map(v => np.nan_to_num(v))))
    assertEquals(bits(np.diff(x)), bits(Array.tabulate(n - 1)(i => x(i + 1) - x(i))))
    assertEquals(bits(np.where(mask, x, y)), bits(Array.tabulate(n)(i => if mask(i) then x(i) else y(i))))
    assertEquals(bits(np.compress(mask, x)), bits(x.indices.filter(i => mask(i)).map(i => x(i)).toArray))
    assertEquals(np.nonzero(mask).toVector, mask.indices.filter(i => mask(i)).toVector)
    assertEquals(np.count_nonzero(mask), mask.count(identity))
    assertEquals(bits(np.cumsum(x.take(5000))), bits(x.take(5000).scanLeft(0.0)(_ + _).drop(1)))
    assertEquals(bits(np.maximum_accumulate(x)), bits(x.tail.scanLeft(x.head)(plainLarger)))
    assertEquals(bits(np.minimum_accumulate(x)), bits(x.tail.scanLeft(x.head)(plainSmaller)))
    assertEquals(bits(np.roll(x, 7)), bits(x.takeRight(7) ++ x.dropRight(7)))
    assertEquals(bits(np.roll(x, -3)), bits(x.drop(3) ++ x.take(3)))
    assertEquals(bits(np.linspace(-1.0, 2.0, n)).take(5), bits(Array.tabulate(5)(i => i * (3.0 / (n - 1)) + -1.0)))
    assertEquals(np.astype[Float](x).toVector.map(java.lang.Float.floatToRawIntBits), x.toVector.map(v => java.lang.Float.floatToRawIntBits(v.toFloat)))
    val places = np.argsort(y)
    assertEquals(places.toVector, y.indices.sortWith((i, j) => java.lang.Double.compare(y(i) + 0.0, y(j) + 0.0) < 0).toVector)
    assertEquals(bits(np.take(x, places)), bits(places.map(i => x(i))))
    val tied = x.map(v => if v.isNaN || v.isInfinite then 0.0 else math.floor(v / 40.0))
    val byTwo = tied.indices.sortWith: (i, j) =>
      val first = java.lang.Double.compare(tied(i) + 0.0, tied(j) + 0.0)
      if first != 0 then first < 0 else java.lang.Double.compare(y(i) + 0.0, y(j) + 0.0) < 0
    assertEquals(np.lexsort(y, tied).toVector, byTwo.toVector)
    val ordered = np.sort(y.filterNot(_.isNaN))
    val probes  = x.take(20000)
    assertEquals(np.searchsorted(ordered, probes).toVector, probes.toVector.map(v => np.searchsorted(ordered, v)))
    assertEquals(np.searchsorted(ordered, probes, "right").toVector, probes.toVector.map(v => np.searchsorted(ordered, v, "right")))
    val finite = probes.map(v => if v.isInfinite then 0.0 else v)
    assertEquals(bits(np.interp(finite, ordered, np.cumsum(ordered))), bits(finite.map(v => np.interp(v, ordered, np.cumsum(ordered)))))
    val distinct = np.unique(tied)
    val ascending = tied.sortWith((a, b) => java.lang.Double.compare(a, b) < 0)
    assertEquals(bits(distinct), bits(ascending.indices.filter(i => i == 0 || ascending(i - 1) != ascending(i)).map(i => ascending(i)).toArray))
    for method <- Seq("average", "min", "max", "dense", "ordinal") do
      val small = tied.take(3000)
      val at    = small.indices.sortWith((i, j) => small(i) < small(j))
      val ranks = new Array[Double](small.length)
      at.indices.foreach: place =>
        val same  = at.indices.filter(q => small(at(q)) == small(at(place)))
        ranks(at(place)) = method match
          case "average" => (same.head + same.last + 2) / 2.0
          case "min"     => same.head + 1.0
          case "max"     => same.last + 1.0
          case "dense"   => 1.0 + (1 to place).count(q => small(at(q)) != small(at(q - 1)))
          case _         => place + 1.0
      assertEquals(bits(np.rankdata(small, method)), bits(ranks), method)

  test("bits pack and unpack as the plain definitions do, long arrays included"):
    val rng = NumPyRNG(25L)
    for n <- Seq(0, 1, 7, 8, 9, 1003, 300001); order <- Seq("big", "little") do
      val flags = Array.fill(n)(rng.nextDouble() < 0.4)
      def place(i: Int): Int = if order == "big" then 7 - i else i
      val packed = flags.grouped(8).map(_.zipWithIndex.foldLeft(0)((byte, f) => if f._1 then byte | (1 << place(f._2)) else byte).toByte).toArray
      assertEquals(np.packbits(flags, order).toVector, packed.toVector, s"$order $n")
      val unpacked = packed.flatMap(byte => Array.tabulate(8)(i => ((byte >> place(i)) & 1) != 0))
      assertEquals(np.unpackbits(packed, order).toVector, unpacked.toVector, s"$order $n")
    val words = Array.fill(300001)(rng.nextLong())
    assertEquals(np.bitwise_count(words).toVector, words.toVector.map(w => java.lang.Long.bitCount(w).toByte))
    val many = Array.tabulate(300000)(i => i.toLong * 0x9E3779B97F4A7C15L)
    val want = many.map(w => java.lang.Long.bitCount(w))
    for call <- 0 until 400 do
      val got = np.bitwise_count(many)
      assert((0 until got.length).forall(i => got(i) == want(i)), s"a long array's counts, call $call")

  test("concatenate joins arrays of every element type as Array.concat does"):
    val x = Array(1.5, -0.0, Double.NaN)
    assertEquals(bits(np.concatenate(x, Array.empty[Double], Array(2.5))), bits(Array.concat(x, Array.empty[Double], Array(2.5))))
    assertEquals(np.concatenate(Array(1, 2), Array(3)).toVector, Vector(1, 2, 3))
    assertEquals(np.concatenate(Array(true), Array(false, true)).toVector, Vector(true, false, true))
    assertEquals(np.concatenate(Array("a"), Array("b", "c")).toVector, Vector("a", "b", "c"))
    assertEquals(np.concatenate[Double]().length, 0)
    assertEquals(np.concatenate(Array.empty[Long], Array.empty[Long]).length, 0)

  /** Where `v` goes in the ascending `a` by counting, NumPy's order (NaN last, the zeros equal). */
  private def plainInsertion(a: Array[Double], v: Double, side: String): Int =
    if v.isNaN then (if side == "right" then a.length else a.count(e => !e.isNaN))
    else if side == "right" then a.count(_ <= v)
    else a.count(_ < v)

  test("searchsorted in step agrees with counting, NaN, zeros, ties and every remainder included"):
    val rng     = NumPyRNG(26L)
    val drawn   = Array.fill(997)(math.rint(rng.randn() * 8.0) / 4.0) ++ Array(0.0, -0.0, Double.PositiveInfinity, Double.NegativeInfinity)
    val ordered = np.sort(drawn)
    val tailed  = ordered ++ Array(Double.NaN, Double.NaN)
    val probes  = drawn.take(5) ++ Array(Double.NaN) ++ drawn.slice(5, 300) ++ Array(-0.0, 0.0, 1e300, -1e300, -Double.NaN) ++ drawn.slice(300, 340)
    for a <- Seq(ordered, tailed, Array.empty[Double], Array(1.0), Array(Double.NaN), Array(-0.0, 0.0, 0.0), ordered.take(17)); side <- Seq("left", "right") do
      for n <- (0 to 20) :+ probes.length do
        val v = probes.take(n)
        assertEquals(np.searchsorted(a, v, side).toVector, v.toVector.map(plainInsertion(a, _, side)), s"$side ${a.length} $n")
      assertEquals(probes.toVector.map(np.searchsorted(a, _, side)), probes.toVector.map(plainInsertion(a, _, side)), s"one $side ${a.length}")
    val long = Array.tabulate(20000)(i => if i % 4099 == 7 then Double.NaN else drawn(i % drawn.length) + 0.125)
    for side <- Seq("left", "right") do
      assertEquals(np.searchsorted(tailed, long, side).toVector, long.toVector.map(plainInsertion(tailed, _, side)), s"long $side")

  /** The positions that sort `keys` by the last key, ties by the one before it, then by position: written plainly. */
  private def plainLexsort(keys: Array[Double]*): Vector[Int] =
    def cmp(i: Int, j: Int): Int =
      keys.reverseIterator.map(k => java.lang.Double.compare(k(i) + 0.0, k(j) + 0.0)).find(_ != 0).getOrElse(Integer.compare(i, j))
    keys.headOption.fold(Vector.empty[Int])(k => k.indices.toVector.sortWith((i, j) => cmp(i, j) < 0))

  test("a short array's positions sort as the plain stable sort does, crowded keys included"):
    val rng     = NumPyRNG(27L)
    val normal  = Array.fill(1000)(rng.randn())
    val tied    = normal.map(v => math.floor(v * 10.0))
    val crowded = Array.fill(3000)(1.0e9 + rng.randn() * 1.0e-3) ++ Array(-1.0e300, 1.0e300)
    val few     = Array.fill(5000)(math.rint(rng.randn()))
    val marked  = normal.take(500) ++ Array(Double.NaN, 0.0, -0.0, Double.PositiveInfinity, -Double.NaN, -0.0, Double.NegativeInfinity)
    val same    = Array.fill(100)(2.5)
    for x <- Seq(normal, tied, crowded, few, marked, same, normal.take(2), normal.take(3), normal.take(47), normal.map(-_).sorted, Array.fill(8191)(rng.randn()), Array.fill(8192)(rng.randn())) do
      assertEquals(np.argsort(x).toVector, plainLexsort(x), s"argsort ${x.length}")
      assertEquals(np.argsort_desc(x).toVector, plainLexsort(x.map(v => -v)), s"argsort_desc ${x.length}")
    assertEquals(np.lexsort(normal, tied).toVector, plainLexsort(normal, tied))
    assertEquals(np.lexsort(crowded.take(1000), tied).toVector, plainLexsort(crowded.take(1000), tied))
    assertEquals(np.lexsort(normal, few.take(1000), tied).toVector, plainLexsort(normal, few.take(1000), tied))
    assertEquals(np.lexsort(marked, marked.reverse).toVector, plainLexsort(marked, marked.reverse))

  private def reference(name: String) = s"${sys.props.getOrElse("user.dir", ".")}/test-data/numpy-array-parity/$name".asPath

  test("files NumPy wrote are read"):
    val arrays = np.load(reference("reference.npz"))
    assertEquals(arrays.keySet, Set("a", "f", "flags", "i", "m", "small", "u"))
    assertEquals(arrays("a").data.toVector, Vector(0.0, 0.5, 1.0, 1.5, 2.0))
    assertEquals(arrays("m").shape, Vector(3, 4))
    assertEquals(arrays("m").toMat(2, 3), 11.25)
    assertEquals(arrays("f").data.toVector, Vector(1.5, -2.25))
    assertEquals(arrays("i").data.toVector, Vector(-3.0, 1099511627776.0))
    assertEquals(arrays("small").data.toVector, Vector(-7.0, 7.0))
    assertEquals(arrays("flags").data.toVector, Vector(1.0, 0.0, 1.0))
    assertEquals(arrays("u").data.toVector, Vector(0.0, 255.0))
    val single = np.load(reference("reference.npy"))("arr_0")
    assertEquals((single.shape, single.data.toVector), (Vector(2, 2), Vector(1.0, -2.0, 3.5, 4.0)))
    val refused = intercept[java.io.IOException](np.load(reference("compressed.npz")))
    assert(refused.getMessage.contains("np.savez_compressed"), refused.getMessage)

  test("files written are read back"):
    val dir    = java.nio.file.Files.createTempDirectory("np-suite")
    val series = Array(1.5, -0.0, Double.NaN, Double.PositiveInfinity)
    val table  = Mat.create(Array(1.0, 2.0, 3.0, 4.0, 5.0, 6.0), 2, 3)
    val path   = dir.resolve("out.npz")
    np.savez(path, "series" -> np.NpArray(series), "table" -> np.NpArray(table), "none" -> np.NpArray(Array.empty[Double]))
    val back = np.load(path)
    assertEquals(bits(back("series").data), bits(series))
    assertEquals(back("table").shape, Vector(2, 3))
    assertEquals(back("table").data.toVector, Vector(1.0, 2.0, 3.0, 4.0, 5.0, 6.0))
    assertEquals(back("none").shape, Vector(0))
    val one = dir.resolve("out.npy")
    np.save(one, np.NpArray(table))
    assertEquals(np.load(one)("arr_0").shape, Vector(2, 3))
    Seq(path, one).foreach(java.nio.file.Files.delete)
    java.nio.file.Files.delete(dir)

  test("constructors, constants and casts"):
    assertEquals(np.zeros[np.float64](3).toVector, Vector(0.0, 0.0, 0.0))
    assertEquals(np.ones[np.int16](2).toVector, Vector[Short](1, 1))
    assertEquals(np.full(2, 7).toVector, Vector(7, 7))
    val like = Array(4.0, 5.0)
    assertEquals(np.zeros_like(like).toVector, Vector(0.0, 0.0))
    assertEquals(np.ones_like(like).toVector, Vector(1.0, 1.0))
    assertEquals(np.full_like(like, 2.5).toVector, Vector(2.5, 2.5))
    assertEquals(np.arange(4).toVector, Vector(0, 1, 2, 3))
    assert(np.asarray(like) eq like)
    assert(!(np.array(like) eq like))
    assert(np.inf.isInfinite && np.nan.isNaN)
    assertEquals((np.pi, np.e), (math.Pi, math.E))
    assertEquals(np.astype[np.int8](Array(300.0, -1.5)).toVector, Vector[Byte](127, -1))
    assertEquals(np.astype[np.int16](Array(70000L)).toVector, Vector[Short](4464))
    assertEquals(np.astype[np.float32](Array(true, false)).toVector, Vector(1.0f, 0.0f))

  /** The element-moving functions against a plain reference, for one element type. */
  private def movesAlike[T: scala.reflect.ClassTag](x: Array[T], y: Array[T], v: T, w: T): Unit =
    val n       = x.length
    val cond    = Array.tabulate(n)(i => i % 3 != 1)
    val indices = Array(n - 1, 0, 2, 2, 1)
    val kind    = x.getClass.getComponentType.getSimpleName
    assertEquals(np.where(cond, x, y).toVector, Vector.tabulate(n)(i => if cond(i) then x(i) else y(i)), kind)
    assertEquals(np.where(cond, x, w).toVector, Vector.tabulate(n)(i => if cond(i) then x(i) else w), kind)
    assertEquals(np.where(cond, v, y).toVector, Vector.tabulate(n)(i => if cond(i) then v else y(i)), kind)
    assertEquals(np.where(cond, v, w).toVector, Vector.tabulate(n)(i => if cond(i) then v else w), kind)
    assertEquals(np.where(cond, x, y).getClass, x.getClass, kind)
    assertEquals(np.where(cond, v, w).getClass, x.getClass, kind)
    assertEquals(np.take(x, indices).toVector, indices.toVector.map(i => x(i)), kind)
    assertEquals(np.take(x, indices).getClass, x.getClass, kind)
    assertEquals(np.compress(cond, x).toVector, x.toVector.zip(cond).collect { case (e, true) => e }, kind)
    assertEquals(np.compress(cond, x).getClass, x.getClass, kind)
    assertEquals(np.delete(x, Array(0, 2, 2)).toVector, x.toVector.zipWithIndex.collect { case (e, i) if i != 0 && i != 2 => e }, kind)
    val one = x.clone
    np.putmask(one, cond, v)
    assertEquals(one.toVector, Vector.tabulate(n)(i => if cond(i) then v else x(i)), kind)
    val each = x.clone
    np.putmask(each, cond, y)
    assertEquals(each.toVector, Vector.tabulate(n)(i => if cond(i) then y(i) else x(i)), kind)
    val placed = x.clone
    val held   = cond.count(identity)
    np.place(placed, cond, y.take(held))
    val next = cond.scanLeft(0)((k, c) => if c then k + 1 else k)
    assertEquals(placed.toVector, Vector.tabulate(n)(i => if cond(i) then y(next(i)) else x(i)), kind)
    intercept[IllegalArgumentException](np.place(x.clone, cond, y.take(held - 1)))

  test("the element-moving functions on every storage"):
    val n = 7
    movesAlike(Array.tabulate(n)(i => i * 1.5), Array.tabulate(n)(i => -i * 0.25), 9.5, -9.5)
    movesAlike(Array.tabulate(n)(i => i * 1.5f), Array.tabulate(n)(i => -i * 0.25f), 9.5f, -9.5f)
    movesAlike(Array.tabulate(n)(i => i + 1), Array.tabulate(n)(i => -i), 90, -90)
    movesAlike(Array.tabulate(n)(i => i + 1L), Array.tabulate(n)(i => -i.toLong), 90L, -90L)
    movesAlike(Array.tabulate(n)(i => i % 2 == 0), Array.tabulate(n)(i => i % 3 == 0), true, false)
    movesAlike(Array.tabulate(n)(i => s"a$i"), Array.tabulate(n)(i => s"b$i"), "v", "w")
    movesAlike(Array.tabulate(n)(i => BigDecimal(i)), Array.tabulate(n)(i => BigDecimal(-i)), BigDecimal(90), BigDecimal(-90))
    movesAlike(Array.tabulate(n)(i => i.toByte), Array.tabulate(n)(i => (-i).toByte), 90.toByte, (-90).toByte)
    movesAlike(Array.tabulate(n)(i => i.toShort), Array.tabulate(n)(i => (-i).toShort), 90.toShort, (-90).toShort)

  test("the Vector API bit kernels give the loops' flags and bytes"):
    assume(np.simd, "the JVM runs without jdk.incubator.vector")
    val rng = new java.util.Random(11)
    for n <- Seq(0, 1, 7, 8, 9, 31, 32, 33, 63, 64, 65, 255, 256, 1000, 4099) do
      val flags = Array.fill(n)(rng.nextInt(3) == 0)
      assertEquals(NpSimd.count(flags, 0, n), flags.count(identity), s"count $n")
      if n > 4 then assertEquals(NpSimd.count(flags, 3, n - 1), flags.slice(3, n - 1).count(identity), s"count part $n")
      for high <- Seq(true, false) do
        val want = flags.grouped(8).filter(_.length == 8).map: g =>
          g.zipWithIndex.foldLeft(0)((byte, f) => if f._1 then byte | (1 << (if high then 7 - f._2 else f._2)) else byte).toByte
        .toVector
        val packed = new Array[Byte](n / 8)
        NpSimd.pack(flags, high, packed, 0, n / 8)
        assertEquals(packed.toVector, want, s"pack $n $high")
        val back = new Array[Boolean](8 * packed.length)
        NpSimd.unpack(packed, high, back, 0, packed.length)
        assertEquals(back.toVector, flags.take(8 * packed.length).toVector, s"unpack $n $high")
        val order = if high then "big" else "little"
        assertEquals(np.unpackbits(np.packbits(flags, order), order).take(n).toVector, flags.toVector, s"round trip $n $order")
      assertEquals(np.count_nonzero(flags), flags.count(identity), s"count_nonzero $n")

  test("the Vector API pairwise sum gives the loop's bits at every length"):
    assume(np.simd, "the JVM runs without jdk.incubator.vector")
    val rng    = new java.util.Random(13)
    val values = Array.fill(70000)((rng.nextDouble() - 0.5) * math.pow(10.0, rng.nextInt(30) - 15))
    val edges  = Array(0.0, -0.0, Double.PositiveInfinity, Double.NaN, Double.MinPositiveValue, Double.MaxValue, -Double.MaxValue)
    val mixed  = values.take(4000).zipWithIndex.map((v, i) => if i % 37 == 0 then edges(i / 37 % edges.length) else v)
    def same(a: Array[Double], from: Int, until: Int): Unit =
      assertEquals(
        java.lang.Double.doubleToRawLongBits(NpSimd.pairwise(a, from, until)),
        java.lang.Double.doubleToRawLongBits(np.pairwiseLoop(a, from, until)),
        s"$from until $until"
      )
    for n <- 0 to 300; from <- Seq(0, 1, 5) do
      same(values, from, from + n)
      same(mixed, from, from + n)
    for n <- Seq(1023, 1024, 1025, 4096, 8191, 8192, 8193, 65536, 69999) do same(values, 1, 1 + n)
    same(Array.fill(40)(-0.0), 0, 40)

  test("a result written into the caller's array is the returned one's bits"):
    val x   = Array(-2.5, Double.NaN, 0.0, -0.0, 3.0, Double.PositiveInfinity, 1e-300, -7.0, 0.5)
    val y   = Array(1.0, 2.0, Double.NaN, 0.0, -3.0, 4.0, -1e-300, -7.0, 0.25)
    val pos = x.map(v => math.abs(v) + 0.5)
    val out = new Array[Double](x.length)
    assert(np.abs(x, out) eq out)
    assertEquals(bits(out), bits(np.abs(x)))
    assertEquals(bits(np.square(x, out)), bits(np.square(x)))
    assertEquals(bits(np.sqrt(pos, out)), bits(np.sqrt(pos)))
    assertEquals(bits(np.sign(x, out)), bits(np.sign(x)))
    assertEquals(bits(np.exp(x, out)), bits(np.exp(x)))
    assertEquals(bits(np.log(pos, out)), bits(np.log(pos)))
    assertEquals(bits(np.log1p(pos, out)), bits(np.log1p(pos)))
    assertEquals(bits(np.expm1(x, out)), bits(np.expm1(x)))
    assertEquals(bits(np.clip(x, -1.0, 1.0, out)), bits(np.clip(x, -1.0, 1.0)))
    assertEquals(bits(np.maximum(x, 0.0, out)), bits(np.maximum(x, 0.0)))
    assertEquals(bits(np.minimum(x, 0.0, out)), bits(np.minimum(x, 0.0)))
    assertEquals(bits(np.maximum(x, y, out)), bits(np.maximum(x, y)))
    assertEquals(bits(np.minimum(x, y, out)), bits(np.minimum(x, y)))
    val own  = x.clone
    val want = np.abs(x)
    np.abs(own, own)
    assertEquals(bits(own), bits(want))
    val big = Array.tabulate(300000)(i => (i % 7) - 3.0)
    assertEquals(bits(np.square(big, new Array[Double](big.length))), bits(np.square(big)))
    intercept[IllegalArgumentException](np.abs(x, new Array[Double](x.length - 1)))
    intercept[IllegalArgumentException](np.exp(x, new Array[Double](x.length + 1)))

  test("shapes, flags and in-place forms"):
    assertEquals(np.hstack(Array(1, 2), Array(3)).toVector, Vector(1, 2, 3))
    val rows = np.vstack(Array(1.0, 2.0), Array(3.0, 4.0))
    assertEquals((rows.rows, rows.cols, rows(1, 0)), (2, 2, 3.0))
    val (row, column) = (np.expand_dims(Array(1.0, 2.0, 3.0), 0), np.expand_dims(Array(1.0, 2.0, 3.0), 1))
    assertEquals((row.rows, row.cols, column.rows, column.cols, column(2, 0)), (1, 3, 3, 1, 3.0))
    assert(np.any(Array(false, true)) && !np.any(Array(false)) && !np.any(Array.empty[Boolean]))
    assert(np.all(Array(true, true)) && !np.all(Array(true, false)) && np.all(Array.empty[Boolean]))
    assertEquals(np.flatnonzero(Array(0.0, 4.0, 0.0, 5.0)).toVector, Vector(1, 3))
    assertEquals(np.flatnonzero(Array(false, true)).toVector, Vector(1))
    val x = Array(-2.0, 0.5, 3.0, Double.NaN)
    np.maximum_inplace(x, 0.0)
    assertEquals(bits(x), bits(np.maximum(Array(-2.0, 0.5, 3.0, Double.NaN), 0.0)))
    np.minimum_inplace(x, 1.0)
    assertEquals(bits(x), bits(Array(0.0, 0.5, 1.0, Double.NaN)))
    val y = Array(-2.0, 0.5, 3.0)
    np.clip_inplace(y, -1.0, 1.0)
    assertEquals(y.toVector, np.clip(Array(-2.0, 0.5, 3.0), -1.0, 1.0).toVector)
    assertEquals(np.view_u8(Array(1.0)).toVector, np.tobytes(Array(1.0)).toVector)
    assertEquals(np.max_drawdown(Array(1.0, -3.0, 1.0, 4.0, -2.5)), 3.0)
    assertEquals(np.max_drawdown(Array.empty[Double]), 0.0)
    val seen: np.Drawdown = Array(-1.0, 2.0, -0.25).foldLeft(np.DrawdownWalk(0.0, 0.5))(_.push(_)).summary
    assertEquals(seen, np.Drawdown(1.0, 0.75, 1))

  test("lstsq reads a view as its elements and refuses what NumPy refuses"):
    val a    = Mat.create(Array(2.0, 1.0, 1.0, 3.0, 0.5, -1.0, 4.0, 2.0), 2, 4)
    val b    = Mat.create(Array(1.0, -2.0, 0.5, 3.0, 2.0, 1.0, -1.0, 0.0), 4, 2)
    val view = np.linalg.lstsq(a.T, b)
    val copy = np.linalg.lstsq(Mat.create(a.T.toArray, 4, 2), b)
    assertEquals(bits(cells(view._1) ++ view._2 ++ view._4), bits(cells(copy._1) ++ copy._2 ++ copy._4))
    assertEquals(view._3, copy._3)
    intercept[IllegalArgumentException](np.linalg.lstsq(Mat.create(Array(1.0, Double.NaN, 2.0, 3.0), 2, 2), b.T))
    intercept[IllegalArgumentException](np.linalg.lstsq(Mat.create(Array(1.0, Double.PositiveInfinity, 2.0, 3.0), 2, 2), b.T))
    intercept[IllegalArgumentException](np.linalg.lstsq(a, b))

  test("lstsq takes an a of extreme magnitude through a power of two, to the bit"):
    val rng = NumPyRNG.defaultRng(5)
    for (m, n) <- Seq((30, 4), (40, 12), (12, 12), (5, 9)) do
      val raw  = rng.randn(m * n)
      val unit = raw.map(v => math.scalb(v, -math.getExponent(raw.map(math.abs).max)))
      val b    = Mat.create(rng.randn(m * 2), m, 2)
      val (x, residuals, rank, s) = np.linalg.lstsq(Mat.create(unit, m, n), b)
      for e <- Seq(600, -600) do
        val (xe, residualsE, rankE, sE) = np.linalg.lstsq(Mat.create(unit.map(v => math.scalb(v, e)), m, n), b)
        assertEquals(bits(cells(xe)), bits(cells(x).map(v => math.scalb(v, -e))), s"$m x $n at 2^$e")
        assertEquals(bits(sE), bits(s.map(v => math.scalb(v, e))))
        assertEquals((bits(residualsE), rankE), (bits(residuals), rank))
