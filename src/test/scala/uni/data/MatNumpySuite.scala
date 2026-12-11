package uni.data

import uni.*
import uni.apps.MatParityGen
import scala.concurrent.duration.*

/**
 * `Mat`'s sum, mean, variance and std against NumPy's own output in `test-data/numpy-mat-parity/`, written by
 * `py/gen_numpy_mat_reference.py`; `rust/tests/mat_numpy.rs` reads the same file.
 *
 * Every row carries NumPy's result on a view and on a contiguous copy of it. A matrix `Mat` holds as that view must
 * give the first, bit for bit; one `Mat` copied out must give the second.
 */
class MatNumpySuite extends munit.FunSuite:
  override val munitTimeout: Duration = 120.seconds

  private val fixture: java.nio.file.Path =
    s"${sys.props.getOrElse("user.dir", ".")}/test-data/numpy-mat-parity/numpy-reference.txt".asPath

  private val Seed = 20261210L
  private val Edge = 100000

  private def bits(d: Double): Long = java.lang.Double.doubleToRawLongBits(d)
  private def word(hex: String): Long = java.lang.Long.parseUnsignedLong(hex, 16)

  private def corpus(n: Int): Array[Double] =
    val rng = new NumPyRNG(Seed)
    Array.fill(n)(rng.uniform(99.0, 101.0))

  private def view(base: Mat[Double], name: String): Mat[Double] =
    val (r, c) = (base.rows, base.cols)
    name match
      case "full"   => base
      case "T"      => base.T
      case "rows1"  => base.slice(1 until r, 0 until c)
      case "cols1"  => base.slice(0 until r, 1 until c)
      case "tail"   => base.slice(1 until r, 1 until c)
      case "head"   => base.slice(0 until r - 1, 0 until c - 1)
      case "Trows1" => base.T.slice(1 until c, 0 until r)
      case "Tcols1" => base.T.slice(0 until c, 1 until r)
      case "Ttail"  => base.T.slice(1 until c, 1 until r)
      case other    => fail(s"unknown view $other in the fixture")

  private def stat(m: Mat[Double], name: String): Double = name match
    case "sum"  => m.sum
    case "mean" => m.mean
    case "var"  => m.variance
    case "std"  => m.std
    case other  => fail(s"unknown statistic $other in the fixture")

  test("sum, mean, variance and std are NumPy's own on every layout Mat holds") {
    val lines = fixture.lines.toVector.filterNot(_.startsWith("#")).map(_.split(' '))
    val all = lines.collectFirst { case Array("corpus", n, head, tail) =>
      val values = corpus(n.toInt)
      assertEquals(MatParityGen.fnv(values.take(Edge)), word(head), "the corpus is not the generator's")
      assertEquals(MatParityGen.fnv(values.takeRight(Edge)), word(tail), "the corpus is not the generator's")
      values
    }.get
    val rows = lines.filter(_.length == 5)
    assert(rows.length > 600, s"only ${rows.length} rows in the fixture")
    val kept = rows.groupBy(_(1)).toVector.map { (shape, group) =>
      val Array(r, c) = shape.split('x').map(_.toInt)
      val base        = MatParityGen.mat2d(all, r, c)
      group.count { case Array(what, _, layout, copy, native) =>
        val m = view(base, layout)
        assertEquals(bits(stat(m, what)), word(if m.isContiguous then copy else native), s"$what of $shape $layout")
        !m.isContiguous && copy != native
      }
    }.sum
    assert(kept > 40, s"only $kept rows where a kept view's result differs from its copy's")
  }

  test("sum, mean and std along an axis are NumPy's own on every layout Mat holds") {
    val axisFixture = s"${sys.props.getOrElse("user.dir", ".")}/test-data/numpy-mat-parity/numpy-axis-reference.txt".asPath
    val lines       = axisFixture.lines.toVector.filterNot(_.startsWith("#")).map(_.split(' '))
    val all         = lines.collectFirst { case Array("corpus", n, _, _) => corpus(n.toInt) }.get
    val rows        = lines.filter(row => row.length == 6 && !row(0).startsWith("var"))
    assert(rows.length > 900, s"only ${rows.length} rows in the axis fixture")
    val kept = rows.groupBy(_(1)).toVector.map { (shape, group) =>
      val Array(r, c) = shape.split('x').map(_.toInt)
      val base        = MatParityGen.mat2d(all, r, c)
      group.count { case Array(what, _, layout, length, copy, native) =>
        val m    = view(base, layout)
        val axis = what.last - '0'
        val got = what.init match
          case "sum"  => m.sum(axis)
          case "mean" => m.mean(axis)
          case "std"  => m.std(axis)
          case other  => fail(s"unknown statistic $other in the axis fixture")
        assertEquals(got.size, length.toInt, s"$what of $shape $layout")
        assertEquals(MatParityGen.fnv(got.toArray), word(if m.isContiguous then copy else native), s"$what of $shape $layout")
        !m.isContiguous && copy != native
      }
    }.sum
    assert(kept > 100, s"only $kept axis rows where a kept view's result differs from its copy's")
  }

  test("an empty view sums to zero and has no mean, variance or std") {
    val base = MatParityGen.mat2d(corpus(50), 10, 5)
    for empty <- Seq(base.slice(0 until 10, 2 until 2), base.slice(3 until 3, 0 until 5), base.T.slice(0 until 5, 4 until 4)) do
      assertEquals(bits(empty.sum), bits(0.0))
      assert(empty.mean.isNaN && empty.variance.isNaN && empty.std.isNaN)
      for axis <- Seq(0, 1) do
        assert(empty.sum(axis).toArray.forall(v => bits(v) == bits(0.0)))
        assert(empty.mean(axis).toArray.forall(_.isNaN))
        assert(empty.std(axis).toArray.forall(_.isNaN))
  }

  test("signed zeros and non-finite values sum as NumPy's on every layout") {
    val layouts = Seq("full", "T", "rows1", "cols1", "tail", "Trows1", "Tcols1", "Ttail")
    for (r, c) <- Seq((3, 5), (5, 3), (90, 91), (129, 128)); layout <- layouts do
      val zeros = view(MatParityGen.mat2d(Array.fill(r * c)(-0.0), r, c), layout)
      assertEquals(bits(zeros.sum), bits(0.0), s"sum of -0.0, ${r}x$c $layout")
      assertEquals(bits(zeros.mean), bits(0.0), s"mean of -0.0, ${r}x$c $layout")
      assertEquals(bits(zeros.variance), bits(0.0), s"variance of -0.0, ${r}x$c $layout")
      val both = view(MatParityGen.mat2d(Array.tabulate(r * c)(i => if i % 2 == 0 then Double.PositiveInfinity else Double.NegativeInfinity), r, c), layout)
      assert(both.sum.isNaN, s"sum of both infinities, ${r}x$c $layout")
      val up = view(MatParityGen.mat2d(Array.tabulate(r * c)(i => if i % 2 == 1 then Double.PositiveInfinity else 1.0), r, c), layout)
      assertEquals(up.sum, Double.PositiveInfinity, s"sum with +inf, ${r}x$c $layout")
      assert(up.variance.isNaN, s"variance with +inf, ${r}x$c $layout")
  }
