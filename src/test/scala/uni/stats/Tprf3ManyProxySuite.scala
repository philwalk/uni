package uni.stats

import munit.FunSuite
import uni.*
import uni.data.*

/** `estimate3prf` and `fit3prf` with five and six proxies, given and automatic, against the
 *  results of `py/tprf3.py` in `test-data/tprf3-parity/python-manyproxy-reference.txt` (written by
 *  `py/gen_tprf3_missing_reference.py`), on the panel with missing values and on the complete panel
 *  T60N25L2. The given proxies are the first five or all six columns of `manyproxy_Z.csv`. */
class Tprf3ManyProxySuite extends FunSuite:
  import Tprf3.{estimate3prf, fit3prf}

  private val dir = s"${sys.props.getOrElse("user.dir", ".")}/test-data/tprf3-parity"

  // the reference solves by least squares, the library by the normal equations
  private val atol = 1e-9
  private val rtol = 1e-7

  private lazy val reference: Map[(String, String), Double] =
    s"$dir/python-manyproxy-reference.txt".asPath.lines.iterator
      .map(_.trim)
      .filter(l => l.nonEmpty && !l.startsWith("#"))
      .flatMap(_.split("\\s+") match
        case Array(tag, field, v) => Some((tag, field) -> v.toDouble)
        case _                    => None)
      .toMap

  private def load(file: String): MatD =
    val rows = s"$dir/$file".asPath.lines.filter(_.nonEmpty).map(_.split(",").map(_.toDouble)).toArray
    Mat.create(rows.flatten, rows.length, rows.head.length)

  private lazy val X  = load("missing_X.csv")
  private lazy val y  = load("missing_y.csv")
  private lazy val Z6 = load("manyproxy_Z.csv")
  private lazy val Z5 = Z6(::, 0 until 5)
  private lazy val cX = load("T60N25L2_X.csv")
  private lazy val cy = load("T60N25L2_y.csv")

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

  run("isfull-z5")(estimate3prf(y, X, Right(Z5)))
  run("isfull-z6")(estimate3prf(y, X, Right(Z6)))
  run("isfull-auto5")(estimate3prf(y, X, Left(5)))
  run("isfull-auto6")(estimate3prf(y, X, Left(6)))
  run("isfull-pls5")(estimate3prf(y, X, Left(5), pls = true))
  run("oosrec-z5")(estimate3prf(y, X, Right(Z5), rec, mintrain = (60, 0)))
  run("oosrec-z6-gap3")(estimate3prf(y, X, Right(Z6), rec, mintrain = (60, 3)))
  run("oosrec-auto5")(estimate3prf(y, X, Left(5), rec, mintrain = (60, 3)))
  run("oosrec-auto6")(estimate3prf(y, X, Left(6), rec, mintrain = (60, 0)))
  run("oosrec-pls6")(estimate3prf(y, X, Left(6), rec, mintrain = (60, 3), pls = true))
  run("oosrec-auto6-r5")(estimate3prf(y, X, Left(6), rec, mintrain = (60, 3), refit = 5))
  run("ooscv-z6")(estimate3prf(y, X, Right(Z6), "OOS Cross Val", window = (2, 5)))
  run("roll-z5")(estimate3prf(y, X, Right(Z5), roll, rollwin = (40, 20, 0)))
  run("roll-auto5")(estimate3prf(y, X, Left(5), roll, rollwin = (40, 15, 2)))
  run("t60-isfull-auto6")(estimate3prf(cy, cX, Left(6)))
  run("t60-rec-auto5")(estimate3prf(cy, cX, Left(5), rec, mintrain = (30, 0)))

  private def fitCase(tag: String, rows: Range, pls: Boolean, minObs: Int)(z: Either[Int, MatD]): Unit =
    test(s"$tag: fit3prf's model matches py/tprf3.py"):
      val m = fit3prf(y(rows, ::), X(rows, ::), z.map(_(rows, ::)), pls, minObs)
      val p = m.predictAll(X)
      for i <- 0 until X.rows do cmp(tag, s"p$i", p(i, 0))
      for j <- 0 until m.beta.rows do cmp(tag, s"beta$j", m.beta(j, 0))
      for j <- 0 until m.colStd.cols do cmp(tag, s"std$j", m.colStd(0, j))
      for i <- 0 until m.phi.rows; k <- 0 until m.phi.cols do cmp(tag, s"phi${i}_$k", m.phi(i, k))

  fitCase("fit-z6", 10 until 100, false, 10)(Right(Z6))
  fitCase("fit-auto5", 20 until 110, false, 30)(Left(5))
  fitCase("fit-pls6", 0 until 90, true, 40)(Left(6))
