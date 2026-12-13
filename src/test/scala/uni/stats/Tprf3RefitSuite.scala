package uni.stats

import munit.FunSuite
import uni.*
import uni.data.*

/** `estimate3prf`'s refit interval and `fit3prf`'s model: against the results of
 *  `py/tprf3.py` in `test-data/tprf3-parity/python-refit-reference.txt` (written by
 *  `py/gen_tprf3_missing_reference.py`), and against `estimate3prf` itself on the
 *  panel with missing values and on the complete panel T100N10L2. */
class Tprf3RefitSuite extends FunSuite:
  import Tprf3.{estimate3prf, fit3prf}

  private val dir = s"${sys.props.getOrElse("user.dir", ".")}/test-data/tprf3-parity"

  // the reference solves by least squares, the library by the normal equations
  private val atol = 1e-9
  private val rtol = 1e-7

  private lazy val reference: Map[(String, String), Double] =
    s"$dir/python-refit-reference.txt".asPath.lines.iterator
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
  private lazy val Z  = load("missing_Z.csv")
  private lazy val cX = load("T100N10L2_X.csv")
  private lazy val cy = load("T100N10L2_y.csv")
  private lazy val cZ = load("T100N10L2_Z.csv")

  /** `m` with column 3 held at 2.0 over its first `rows` rows, as the reference's `const-` cases. */
  private def heldConstant(m: MatD, rows: Int): MatD =
    Mat.create(Array.tabulate(m.rows * m.cols)(k =>
      if k % m.cols == 3 && k / m.cols < rows then 2.0 else m(k / m.cols, k % m.cols)), m.rows, m.cols)

  private lazy val hX = heldConstant(X, 50)

  private def close(a: Double, b: Double): Boolean =
    if a.isNaN || b.isNaN then a.isNaN == b.isNaN
    else math.abs(a - b) <= atol + rtol * math.max(math.abs(a), math.abs(b))

  private def relDiff(a: Double, b: Double): Double =
    if a.isNaN || b.isNaN then (if a.isNaN == b.isNaN then 0.0 else Double.PositiveInfinity)
    else math.abs(a - b) / math.max(1.0, math.abs(a))

  private def bits(v: Double): Long = java.lang.Double.doubleToLongBits(v)

  private def cmp(tag: String, field: String, got: Double): Unit =
    val want = reference.getOrElse((tag, field), fail(s"reference has no entry for $tag $field"))
    assert(close(got, want), s"$tag $field: got $got, reference $want")

  private val rec  = "OOS Recursive"
  private val roll = "OOS Rolling"

  // ── against py/tprf3.py ────────────────────────────────────────────────────

  private def run(tag: String)(fit: => Tprf3.Tprf3Result): Unit =
    test(s"$tag matches py/tprf3.py"):
      val r = fit
      cmp(tag, "r2", r.rSquared)
      cmp(tag, "enc", r.encnew)
      for i <- 0 until r.forecasts.rows do
        cmp(tag, s"f$i", r.forecasts(i, 0))
        cmp(tag, s"roll$i", r.rollfore(i, 0))

  run("rec-r5")(estimate3prf(y, X, Right(Z), rec, mintrain = (60, 0), refit = 5))
  run("rec-gap5-r21")(estimate3prf(y, X, Right(Z), rec, mintrain = (60, 5), refit = 21))
  run("rec-auto2-r5")(estimate3prf(y, X, Left(2), rec, mintrain = (60, 3), refit = 5))
  run("rec-pls1-r21")(estimate3prf(y, X, Left(1), rec, mintrain = (60, 3), pls = true, refit = 21))
  run("roll-r5")(estimate3prf(y, X, Right(Z), roll, rollwin = (40, 20, 0), refit = 5))
  run("roll-gap4-r21")(estimate3prf(y, X, Right(Z), roll, rollwin = (40, 20, 4), refit = 21))
  run("roll-auto1-r5")(estimate3prf(y, X, Left(1), roll, rollwin = (40, 15, 2), refit = 5))
  run("roll-pls1-r5")(estimate3prf(y, X, Left(1), roll, rollwin = (40, 15, 2), pls = true, refit = 5))
  run("const-rec-r5")(estimate3prf(y, hX, Right(Z), rec, mintrain = (30, 3), refit = 5))
  run("const-rec-pls1-r21")(estimate3prf(y, hX, Left(1), rec, mintrain = (30, 3), pls = true, refit = 21))
  run("const-roll-auto1-r5")(estimate3prf(y, hX, Left(1), roll, rollwin = (25, 15, 0), refit = 5))
  run("t100-rec-r5")(estimate3prf(cy, cX, Right(cZ), rec, mintrain = (30, 0), refit = 5))
  run("t100-rec-auto1-r21")(estimate3prf(cy, cX, Left(1), rec, mintrain = (30, 2), refit = 21))
  run("t100-roll-gap2-r5")(estimate3prf(cy, cX, Right(cZ), roll, rollwin = (25, 15, 2), refit = 5))
  run("t100-roll-pls1-r21")(estimate3prf(cy, cX, Left(1), roll, rollwin = (25, 15, 0), pls = true, refit = 21))

  private def fitCase(tag: String, rows: Range, pls: Boolean, minObs: Int)(data: => (MatD, MatD, Either[Int, MatD])): Unit =
    test(s"$tag: fit3prf's model matches py/tprf3.py"):
      val (xs, ys, zs) = data
      val m = fit3prf(ys(rows, ::), xs(rows, ::), zs.map(_(rows, ::)), pls, minObs)
      val p = m.predictAll(xs)
      for i <- 0 until xs.rows do cmp(tag, s"p$i", p(i, 0))
      for j <- 0 until m.beta.rows do cmp(tag, s"beta$j", m.beta(j, 0))
      for j <- 0 until m.colStd.cols do cmp(tag, s"std$j", m.colStd(0, j))
      for i <- 0 until m.phi.rows; k <- 0 until m.phi.cols do cmp(tag, s"phi${i}_$k", m.phi(i, k))

  fitCase("fit-given", 10 until 90, false, 10)((X, y, Right(Z)))
  fitCase("fit-auto2", 20 until 110, false, 30)((X, y, Left(2)))
  fitCase("fit-pls1", 0 until 80, true, 40)((X, y, Left(1)))
  fitCase("const-fit", 0 until 50, false, 10)((hX, y, Right(Z)))
  fitCase("t100-fit-auto1", 0 until 70, false, 30)((cX, cy, Left(1)))

  // ── against estimate3prf ───────────────────────────────────────────────────

  /** One Recursive or Rolling configuration; `exact` when every window holds a
   *  missing value, so each forecast is fitted regression by regression. */
  private case class Run(
    label:    String,
    exact:    Boolean,
    ys:       MatD,
    xs:       MatD,
    z:        Either[Int, MatD],
    proc:     String,
    mintrain: (Int, Int)      = (30, 0),
    rollwin:  (Int, Int, Int) = (30, 20, 0),
    pls:      Boolean         = false,
  ):
    private val recursive = proc == rec
    def est(refit: Int): Tprf3.Tprf3Result =
      estimate3prf(ys, xs, z, proc, mintrain = mintrain, rollwin = rollwin, pls = pls, refit = refit)
    def plain: Tprf3.Tprf3Result = estimate3prf(ys, xs, z, proc, mintrain = mintrain, rollwin = rollwin, pls = pls)
    val first: Int = if recursive then mintrain._1 + 1 + mintrain._2 else rollwin._1 + 1 + rollwin._3
    def T: Int = ys.rows
    /** The training rows of forecast row t. */
    def span(t: Int): Range =
      if recursive then 0 until t - 1 - mintrain._2
      else math.max(t - rollwin._1 - rollwin._3, 0) until math.min(t - 1 - rollwin._3, T)
    /** The fit the procedure makes for forecast row t, as a model. */
    def model(t: Int): Tprf3.Tprf3Model =
      val rows   = span(t)
      val minObs = z.fold(_ => if recursive then mintrain._1 else rollwin._2, _ => 10)
      fit3prf(ys(rows, ::), xs(rows, ::), z.map(_(rows, ::)), pls, minObs)
    def row(t: Int): Array[Double] = Array.tabulate(xs.cols)(xs(t, _))

  private lazy val runs: Seq[Run] = Seq(
    Run("rec Z", true, y, X, Right(Z), rec, mintrain = (60, 0)),
    Run("rec Z gap 5", true, y, X, Right(Z), rec, mintrain = (60, 5)),
    Run("rec auto 2", true, y, X, Left(2), rec, mintrain = (60, 3)),
    Run("rec pls", true, y, X, Left(1), rec, mintrain = (40, 3), pls = true),
    Run("roll Z", true, y, X, Right(Z), roll, rollwin = (40, 20, 0)),
    Run("roll Z gap 4", true, y, X, Right(Z), roll, rollwin = (40, 20, 4)),
    Run("roll auto 1", true, y, X, Left(1), roll, rollwin = (40, 15, 2)),
    Run("roll pls", true, y, X, Left(1), roll, rollwin = (40, 15, 2), pls = true),
    Run("const rec Z", true, y, hX, Right(Z), rec, mintrain = (30, 3)),
    Run("const rec pls", true, y, hX, Left(1), rec, mintrain = (30, 3), pls = true),
    Run("const roll auto 1", true, y, hX, Left(1), roll, rollwin = (25, 15, 0)),
    Run("t100 rec Z", false, cy, cX, Right(cZ), rec, mintrain = (30, 0)),
    Run("t100 rec Z gap 3", false, cy, cX, Right(cZ), rec, mintrain = (30, 3)),
    Run("t100 rec auto 2", false, cy, cX, Left(2), rec, mintrain = (30, 2)),
    Run("t100 rec pls", false, cy, cX, Left(1), rec, mintrain = (30, 0), pls = true),
    Run("t100 roll Z", false, cy, cX, Right(cZ), roll, rollwin = (25, 15, 2)),
    Run("t100 roll auto 1", false, cy, cX, Left(1), roll, rollwin = (25, 15, 0)),
    Run("t100 roll pls", false, cy, cX, Left(1), roll, rollwin = (25, 15, 0), pls = true),
    Run("t100 const rec Z", false, cy, heldConstant(cX, 70), Right(cZ), rec, mintrain = (30, 0)),
    Run("t100 const roll Z", false, cy, heldConstant(cX, 70), Right(cZ), roll, rollwin = (25, 15, 0)),
  )

  test("refit = 1 is the call without it, bit for bit"):
    for r <- runs do
      val (a, b) = (r.est(1), r.plain)
      for i <- 0 until r.T do
        assertEquals(bits(a.forecasts(i, 0)), bits(b.forecasts(i, 0)), s"${r.label} forecast $i")
        assertEquals(bits(a.rollfore(i, 0)), bits(b.rollfore(i, 0)), s"${r.label} rollfore $i")
      assertEquals(bits(a.rSquared), bits(b.rSquared), r.label)
      assertEquals(bits(a.encnew), bits(b.encnew), r.label)

  test("a refit row's forecast and every training mean are the same for any interval"):
    for r <- runs; refit <- Seq(2, 5, 21) do
      val (base, got) = (r.est(1), r.est(refit))
      for t <- 0 until r.T do
        assertEquals(bits(got.rollfore(t, 0)), bits(base.rollfore(t, 0)), s"${r.label} refit $refit rollfore $t")
        if t < r.first then assert(got.forecasts(t, 0).isNaN, s"${r.label} refit $refit row $t")
        else if (t - r.first) % refit == 0 then
          assertEquals(bits(got.forecasts(t, 0)), bits(base.forecasts(t, 0)), s"${r.label} refit $refit row $t")

  test("fit3prf on a row's training window gives estimate3prf's forecast of that row"):
    for r <- runs do
      val f = r.plain.forecasts
      for t <- r.first until r.T do
        val got = r.model(t).predict(r.row(t))
        if r.exact then assertEquals(bits(got), bits(f(t, 0)), s"${r.label} row $t: $got vs ${f(t, 0)}")
        else assert(relDiff(got, f(t, 0)) <= 1e-10, s"${r.label} row $t: $got vs ${f(t, 0)}")

  test("a row between refits is forecast by the last refit row's model"):
    for r <- runs; refit <- Seq(5, 21) do
      val f = r.est(refit).forecasts
      for t <- r.first until r.T if (t - r.first) % refit != 0 do
        val want = r.model(r.first + (t - r.first) / refit * refit).predict(r.row(t))
        if r.exact then assertEquals(bits(f(t, 0)), bits(want), s"${r.label} refit $refit row $t")
        else assert(relDiff(f(t, 0), want) <= 1e-10, s"${r.label} refit $refit row $t: ${f(t, 0)} vs $want")

  test("forecast3prf passes refit through"):
    val direct  = estimate3prf(y, X, Left(1), roll, rollwin = (40, 15, 2), refit = 5).forecasts
    val wrapped = Tprf3.forecast3prf(y, X, Left(1), roll, rollwin = (40, 15, 2), refit = 5)
    for i <- 0 until direct.rows do assertEquals(bits(wrapped(i, 0)), bits(direct(i, 0)), s"row $i")

  test("refit is at least 1, and 1 outside Recursive and Rolling"):
    intercept[IllegalArgumentException](estimate3prf(y, X, Right(Z), rec, mintrain = (60, 0), refit = 0))
    intercept[IllegalArgumentException](estimate3prf(y, X, Right(Z), "IS Full", refit = 2))
    intercept[IllegalArgumentException](estimate3prf(y, X, Right(Z), "OOS Cross Val", refit = 2))

  test("a predictor left out of the window has no loading and no scale"):
    val m = fit3prf(y(0 until 50, ::), hX(0 until 50, ::), Right(Z(0 until 50, ::)))
    assert(m.colStd(0, 3).isNaN)
    assert((0 until m.phi.cols).forall(k => m.phi(3, k).isNaN))
    assert(!m.colStd(0, 0).isNaN && !m.phi(0, 0).isNaN)
    // column 12 has no values before row 112
    assert(m.colStd(0, 12).isNaN && m.phi(12, 0).isNaN)

  test("predict needs L + 2 present predictors with a loading"):
    val m    = fit3prf(y(10 until 90, ::), X(10 until 90, ::), Right(Z(10 until 90, ::)))
    val full = Array.tabulate(X.cols)(j => if j == 12 then Double.NaN else 1.0 + 0.1 * j)
    assert(!m.predict(full).isNaN)
    def keep(n: Int) = full.zipWithIndex.map((v, j) => if j < n then v else Double.NaN)
    assert(!m.predict(keep(4)).isNaN)   // columns 0..3 present: L + 2 = 4
    assert(m.predict(keep(3)).isNaN)
    intercept[IllegalArgumentException](m.predict(Array(1.0, 2.0)))

  test("the model's fields are copies"):
    val m    = fit3prf(y(10 until 90, ::), X(10 until 90, ::), Right(Z(10 until 90, ::)))
    val row  = Array.tabulate(X.cols)(X(95, _))
    val want = m.predict(row)
    m.phi(0, 0) = 99.0; m.beta(0, 0) = 99.0; m.colStd(0, 0) = 99.0
    assertEquals(bits(m.predict(row)), bits(want))
