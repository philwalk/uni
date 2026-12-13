package uni.stats

import munit.FunSuite
import uni.*
import uni.data.*

/** Checks `estimate3prf` on a panel with missing values against the results of
 *  `py/tprf3.py` in `test-data/tprf3-parity/python-missing-reference.txt`
 *  (written by `py/gen_tprf3_missing_reference.py`). */
class Tprf3MissingSuite extends FunSuite:

  private val dir = s"${sys.props.getOrElse("user.dir", ".")}/test-data/tprf3-parity"

  // the reference solves by least squares, the library by the normal equations
  private val atol = 1e-9
  private val rtol = 1e-7

  private lazy val reference: Map[(String, String), Double] =
    s"$dir/python-missing-reference.txt".asPath.lines.iterator
      .map(_.trim)
      .filter(l => l.nonEmpty && !l.startsWith("#"))
      .flatMap(_.split("\\s+") match
        case Array(tag, field, v) => Some((tag, field) -> v.toDouble)
        case _                    => None)
      .toMap

  private def load(name: String): MatD =
    val rows = s"$dir/missing_$name.csv".asPath.lines.filter(_.nonEmpty).map(_.split(",").map(_.toDouble)).toArray
    Mat.create(rows.flatten, rows.length, rows.head.length)

  private lazy val X = load("X")
  private lazy val y = load("y")
  private lazy val Z = load("Z")

  private def close(a: Double, b: Double): Boolean =
    if a.isNaN || b.isNaN then a.isNaN == b.isNaN
    else math.abs(a - b) <= atol + rtol * math.max(math.abs(a), math.abs(b))

  private def check(tag: String, r: Tprf3.Tprf3Result): Unit =
    def cmp(field: String, got: Double): Unit =
      val want = reference.getOrElse((tag, field), fail(s"reference has no entry for $tag $field"))
      assert(close(got, want), s"$tag $field: got $got, reference $want")
    cmp("r2", r.rSquared)
    cmp("enc", r.encnew)
    for i <- 0 until r.forecasts.rows do cmp(s"f$i", r.forecasts(i, 0))
    if r.rollfore.rows == r.forecasts.rows then
      for i <- 0 until r.rollfore.rows do cmp(s"roll$i", r.rollfore(i, 0))

  private def run(tag: String)(fit: => Tprf3.Tprf3Result): Unit =
    test(s"$tag on a panel with missing values matches py/tprf3.py")(check(tag, fit))

  import Tprf3.estimate3prf

  run("isfull")(estimate3prf(y, X, Right(Z)))
  run("isfull-auto2")(estimate3prf(y, X, Left(2)))
  run("isfull-pls1")(estimate3prf(y, X, Left(1), pls = true))
  run("oosrec")(estimate3prf(y, X, Right(Z), "OOS Recursive", mintrain = (60, 0)))
  run("oosrec-gap5")(estimate3prf(y, X, Right(Z), "OOS Recursive", mintrain = (60, 5)))
  run("oosrec-auto2")(estimate3prf(y, X, Left(2), "OOS Recursive", mintrain = (60, 3)))
  run("oosrec-pls1")(estimate3prf(y, X, Left(1), "OOS Recursive", mintrain = (60, 3), pls = true))
  run("ooscv01")(estimate3prf(y, X, Right(Z), "OOS Cross Val", window = (0, 1)))
  run("ooscv25")(estimate3prf(y, X, Right(Z), "OOS Cross Val", window = (2, 5)))
  run("roll")(estimate3prf(y, X, Right(Z), "OOS Rolling", rollwin = (40, 20, 0)))
  run("roll-gap4")(estimate3prf(y, X, Right(Z), "OOS Rolling", rollwin = (40, 20, 4)))
  run("roll-auto1")(estimate3prf(y, X, Left(1), "OOS Rolling", rollwin = (40, 15, 2)))

  test("forecast3prf passes the rolling window through"):
    val direct = estimate3prf(y, X, Right(Z), "OOS Rolling", rollwin = (40, 20, 4)).forecasts
    val viaWrapper = Tprf3.forecast3prf(y, X, Right(Z), "OOS Rolling", rollwin = (40, 20, 4))
    for i <- 0 until direct.rows do
      assert(direct(i, 0).isNaN && viaWrapper(i, 0).isNaN || direct(i, 0) == viaWrapper(i, 0), s"row $i")
    assert(direct(44, 0).isNaN && !direct(45, 0).isNaN)

  test("a forecast is produced wherever enough predictors are present"):
    val r = estimate3prf(y, X, Right(Z))
    assertEquals((0 until r.forecasts.rows).count(i => !r.forecasts(i, 0).isNaN), 120)
