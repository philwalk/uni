package uni.stats

import munit.FunSuite
import uni.*
import uni.data.*

/** `estimate3prf` with one proxy on the edge panels `minobs_*.csv` and `degenerate_*.csv` against the
 *  results of `py/tprf3.py` in `test-data/tprf3-parity/python-edge-reference.txt` (written by
 *  `py/gen_tprf3_missing_reference.py`, which asserts the windows each edge falls in): a pass-1 count
 *  one under the minimum and at it, with the target and with a given proxy; forecast rows holding
 *  one fewer usable predictors than pass 2 needs and exactly as many, pls included; a window whose
 *  pass 3 has one row; and predictors left out of a window for holding no value, one value or equal
 *  values. A predictor left out of every window leaves every result unchanged to the bit. */
class Tprf3EdgeSuite extends FunSuite:
  import Tprf3.estimate3prf

  private val dir = s"${sys.props.getOrElse("user.dir", ".")}/test-data/tprf3-parity"

  // the reference solves by least squares, the library by the normal equations
  private val atol = 1e-9
  private val rtol = 1e-7

  private lazy val reference: Map[(String, String), Double] =
    s"$dir/python-edge-reference.txt".asPath.lines.iterator
      .map(_.trim)
      .filter(l => l.nonEmpty && !l.startsWith("#"))
      .flatMap(_.split("\\s+") match
        case Array(tag, field, v) => Some((tag, field) -> v.toDouble)
        case _                    => None)
      .toMap

  private def load(file: String): MatD =
    val rows = s"$dir/$file".asPath.lines.filter(_.nonEmpty).map(_.split(",").map(_.toDouble)).toArray
    Mat.create(rows.flatten, rows.length, rows.head.length)

  private lazy val mX = load("minobs_X.csv")
  private lazy val my = load("minobs_y.csv")
  private lazy val mZ = load("minobs_Z.csv")
  private lazy val dX = load("degenerate_X.csv")
  private lazy val dy = load("degenerate_y.csv")

  private def close(a: Double, b: Double): Boolean =
    if a.isNaN || b.isNaN then a.isNaN == b.isNaN
    else math.abs(a - b) <= atol + rtol * math.max(math.abs(a), math.abs(b))

  private def cmp(tag: String, field: String, got: Double): Unit =
    val want = reference.getOrElse((tag, field), fail(s"reference has no entry for $tag $field"))
    assert(close(got, want), s"$tag $field: got $got, reference $want")

  private val rec  = "OOS Recursive"
  private val roll = "OOS Rolling"

  private def run(tag: String)(fit: => Tprf3.Tprf3Result): Unit =
    test(s"$tag matches py/tprf3.py"):
      val r = fit
      cmp(tag, "r2", r.rSquared)
      cmp(tag, "enc", r.encnew)
      for i <- 0 until r.forecasts.rows do
        cmp(tag, s"f$i", r.forecasts(i, 0))
        cmp(tag, s"roll$i", r.rollfore(i, 0))

  run("minobs-auto1")(estimate3prf(my, mX, Left(1), rec, mintrain = (10, 0)))
  run("minobs-given")(estimate3prf(my, mX, Right(mZ), rec, mintrain = (10, 0)))
  run("minobs-given-mt6")(estimate3prf(my, mX, Right(mZ), rec, mintrain = (6, 0)))
  run("minobs-pls1")(estimate3prf(my, mX, Left(1), rec, mintrain = (10, 0), pls = true))
  run("degen-rec")(estimate3prf(dy, dX, Left(1), rec, mintrain = (20, 2)))
  run("degen-roll")(estimate3prf(dy, dX, Left(1), roll, rollwin = (16, 12, 2)))

  /** `m` with a column of values `col(row)` inserted before column `at`. */
  private def withColumn(m: MatD, at: Int, col: Int => Double): MatD =
    val w = m.cols + 1
    Mat.create(Array.tabulate(m.rows * w)(k =>
      val (i, j) = (k / w, k % w)
      if j < at then m(i, j) else if j == at then col(i) else m(i, j - 1)), m.rows, w)

  private def bits(v: Double): Long = java.lang.Double.doubleToLongBits(v)

  /** Every procedure on the degenerate panel with the target as proxy, and on the minobs panel with
   *  its given proxy; every window of both holds a missing value. */
  private val procedures: Seq[(String, MatD => Tprf3.Tprf3Result)] = Seq(
    ("IS Full", x => estimate3prf(dy, x, Left(1))),
    ("IS Full pls", x => estimate3prf(dy, x, Left(1), pls = true)),
    ("Recursive", x => estimate3prf(dy, x, Left(1), rec, mintrain = (20, 2))),
    ("Recursive pls", x => estimate3prf(dy, x, Left(1), rec, mintrain = (20, 2), pls = true)),
    ("Rolling", x => estimate3prf(dy, x, Left(1), roll, rollwin = (16, 12, 2))),
    ("Cross Val", x => estimate3prf(dy, x, Left(1), "OOS Cross Val", window = (2, 5))),
    ("IS Full given", x => estimate3prf(my, x, Right(mZ))),
    ("Recursive given", x => estimate3prf(my, x, Right(mZ), rec, mintrain = (10, 0))),
    ("Rolling given", x => estimate3prf(my, x, Right(mZ), roll, rollwin = (12, 10, 0))),
    ("Cross Val given", x => estimate3prf(my, x, Right(mZ), "OOS Cross Val", window = (0, 1))),
  )

  private def leavesNoTrace(kind: String, col: Int => Double): Unit =
    test(s"a predictor with $kind in every window leaves every result unchanged to the bit"):
      for (name, fit) <- procedures do
        val base = if name.endsWith("given") then mX else dX
        val without = fit(base)
        val withIt  = fit(withColumn(base, 2, col))
        assertEquals(bits(withIt.rSquared), bits(without.rSquared), s"$name r2")
        assertEquals(bits(withIt.encnew), bits(without.encnew), s"$name enc")
        for i <- 0 until base.rows do
          assertEquals(bits(withIt.forecasts(i, 0)), bits(without.forecasts(i, 0)), s"$name f$i")
          assertEquals(bits(withIt.rollfore(i, 0)), bits(without.rollfore(i, 0)), s"$name roll$i")
        assert((0 until base.rows).exists(i => !without.forecasts(i, 0).isNaN), name)

  leavesNoTrace("no values", _ => Double.NaN)
  leavesNoTrace("one value", i => if i == 5 then 1.5 else Double.NaN)
  leavesNoTrace("equal values", _ => 0.1)
