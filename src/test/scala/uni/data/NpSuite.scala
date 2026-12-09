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
      case "bitwise_count"        => fromPlaces(np.bitwise_count(a(0)))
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
      case other                  => fail(s"fixture names function $other, which this test cannot call")

  /** How far apart two doubles are, in representable values. */
  private def ulpsApart(a: Long, b: Long): Long =
    def line(w: Long): Long = if w < 0 then Long.MinValue - w else w
    math.abs(line(a) - line(b))

  private def agrees(c: Case, got: Array[Long]): Boolean =
    got.length == c.want.length && got.indices.forall: i =>
      val (g, w) = (got(i), c.want(i))
      def close: Boolean =
        val (gv, wv) = (java.lang.Double.longBitsToDouble(g), java.lang.Double.longBitsToDouble(w))
        math.abs(gv - wv) <= 1e-9 * math.max(math.abs(wv), 1.0)
      g == w || (c.kind == "~" && g != NaNWord && w != NaNWord && ulpsApart(g, w) <= Ulps) || (c.kind == "t" && close)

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
