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

  /** X with column 3 held at 2.0 over its first 50 rows, as the reference's `const-` cases. */
  private def heldConstant(m: MatD, rows: Int): MatD =
    Mat.create(Array.tabulate(m.rows * m.cols)(k =>
      if k % m.cols == 3 && k / m.cols < rows then 2.0 else m(k / m.cols, k % m.cols)), m.rows, m.cols)

  run("const-oosrec")(estimate3prf(y, heldConstant(X, 50), Right(Z), "OOS Recursive", mintrain = (30, 3)))
  run("const-oosrec-pls1")(
    estimate3prf(y, heldConstant(X, 50), Left(1), "OOS Recursive", mintrain = (30, 3), pls = true))

  /** `m` with column 3 missing over its first `rows` rows. */
  private def heldMissing(m: MatD, rows: Int): MatD =
    Mat.create(Array.tabulate(m.rows * m.cols)(k =>
      if k % m.cols == 3 && k / m.cols < rows then Double.NaN else m(k / m.cols, k % m.cols)), m.rows, m.cols)

  private def bits(v: Double): Long = java.lang.Double.doubleToLongBits(v)

  test("a predictor constant over a window is left out of that window's fit"):
    // training windows ending by row 50 see column 3 as constant or as missing
    for (z, pls) <- Seq[(Either[Int, MatD], Boolean)]((Right(Z), false), (Left(1), false), (Left(1), true)) do
      val held = estimate3prf(y, heldConstant(X, 50), z, "OOS Recursive", mintrain = (30, 3), pls = pls).forecasts
      val gone = estimate3prf(y, heldMissing(X, 55), z, "OOS Recursive", mintrain = (30, 3), pls = pls).forecasts
      for i <- 0 until 55 do assertEquals(bits(held(i, 0)), bits(gone(i, 0)), s"$z pls=$pls row $i")
      assert(!held(40, 0).isNaN)

  test("on complete data a window-constant predictor is left out as a missing one is"):
    val pdir = s"$dir/T100N10L2"
    val (xs, ys, zs) = (s"${pdir}_X.csv".asPath.loadMatD, s"${pdir}_y.csv".asPath.loadMatD, s"${pdir}_Z.csv".asPath.loadMatD)
    val cases = Seq[(String, MatD => MatD)](
      ("OOS Recursive", estimate3prf(ys, _, Right(zs), "OOS Recursive", mintrain = (30, 0)).forecasts),
      ("OOS Rolling", estimate3prf(ys, _, Right(zs), "OOS Rolling", rollwin = (25, 15, 0)).forecasts))
    for (name, fit) <- cases do
      val held = fit(heldConstant(xs, 70))
      val gone = fit(heldMissing(xs, 72))
      for i <- 0 until 72 do assert(close(held(i, 0), gone(i, 0)), s"$name row $i: ${held(i, 0)} vs ${gone(i, 0)}")
      assert(!held(60, 0).isNaN)

  test("a predictor constant over the whole sample is left out in sample"):
    val whole = heldConstant(X, X.rows)
    val r     = estimate3prf(y, whole, Right(Z), computeAvar = true)
    val gone  = estimate3prf(y, heldMissing(X, X.rows), Right(Z))
    for i <- 0 until X.rows do assertEquals(bits(r.forecasts(i, 0)), bits(gone.forecasts(i, 0)), s"row $i")
    assert(r.alpha.exists(a => (0 until a.rows).forall(i => a(i, 0).isNaN)))
    assert(r.avar.exists(_.alpha(0, 0).isNaN))

  test("dropping later rows leaves earlier forecasts unchanged bit for bit"):
    val keep = 70
    def head(m: MatD): MatD = m(0 until keep, ::)
    for (z, zHead) <- Seq[(Either[Int, MatD], Either[Int, MatD])]((Left(1), Left(1)), (Right(Z), Right(head(Z)))) do
      val whole = estimate3prf(y, X, z, "OOS Recursive", mintrain = (30, 3)).forecasts
      val cut   = estimate3prf(head(y), head(X), zHead, "OOS Recursive", mintrain = (30, 3)).forecasts
      for i <- 0 until keep do
        assertEquals(java.lang.Double.doubleToLongBits(cut(i, 0)), java.lang.Double.doubleToLongBits(whole(i, 0)), s"row $i")

  test("forecast3prf passes the rolling window through"):
    val direct = estimate3prf(y, X, Right(Z), "OOS Rolling", rollwin = (40, 20, 4)).forecasts
    val viaWrapper = Tprf3.forecast3prf(y, X, Right(Z), "OOS Rolling", rollwin = (40, 20, 4))
    for i <- 0 until direct.rows do
      assert(direct(i, 0).isNaN && viaWrapper(i, 0).isNaN || direct(i, 0) == viaWrapper(i, 0), s"row $i")
    assert(direct(44, 0).isNaN && !direct(45, 0).isNaN)

  test("a forecast is produced wherever enough predictors are present"):
    val r = estimate3prf(y, X, Right(Z))
    assertEquals((0 until r.forecasts.rows).count(i => !r.forecasts(i, 0).isNaN), 120)
