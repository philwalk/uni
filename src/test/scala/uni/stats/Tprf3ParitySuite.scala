package uni.stats

import munit.FunSuite
import uni.*
import uni.data.*

/**
 * Checks Tprf3 against the committed reference in `test-data/tprf3-parity/`.
 *
 * The Rust port (`rust/tests/scala_parity.rs`) checks itself against the same
 * files, so the pair pins both implementations to one set of numbers without
 * either test needing the other language installed. A change that moves Scala's
 * results fails here; a change that moves only Rust's fails there.
 *
 * Regenerate the reference with `sbt "runMain uni.apps.Tprf3ParityGen"` — and
 * only when the values are meant to move.
 */
class Tprf3ParitySuite extends FunSuite:

  private val dir = s"${sys.props.getOrElse("user.dir", ".")}/test-data/tprf3-parity"

  /** Matches the fixtures written by Tprf3ParityGen. */
  private val cases = Seq((100, 10, 2), (140, 12, 3), (60, 25, 2))

  /** Absolute floor plus relative term — a plain relative test is too harsh on
   *  forecasts that land near zero. Comfortably above the ~3e-12 drift seen
   *  between the two implementations, far below anything economically real. */
  private val atol = 1e-12
  private val rtol = 1e-9

  private lazy val reference: Map[(String, String), Double] =
    val p = s"$dir/scala-reference.txt".asPath
    require(p.isFile,
      s"missing ${p.posx} — regenerate with: sbt \"runMain uni.apps.Tprf3ParityGen\"")
    p.lines.iterator
      .map(_.trim)
      .filter(l => l.nonEmpty && !l.startsWith("#"))
      .flatMap(_.split("\\s+") match
        case Array(tag, field, v) => Some((tag, field) -> v.toDouble)
        case _                    => None)
      .toMap

  private def close(a: Double, b: Double): Boolean =
    if a.isNaN || b.isNaN then a.isNaN == b.isNaN
    else math.abs(a - b) <= atol + rtol * math.max(math.abs(a), math.abs(b))

  private def cmp(tag: String)(field: String, got: Double): Unit =
    val want = reference.getOrElse((tag, field),
      fail(s"reference has no entry for $tag $field"))
    assert(close(got, want),
      s"$tag $field: got $got, reference $want (|Δ|=${math.abs(got - want)})")

  private def check(tag: String, r: Tprf3.Tprf3Result): Unit =
    val c = cmp(tag)
    c("r2", r.rSquared)
    c("enc", r.encnew)
    for i <- 0 until r.forecasts.rows do c(s"f$i", r.forecasts(i, 0))
    for i <- 0 until r.rollfore.rows do c(s"roll$i", r.rollfore(i, 0))

  /** Closed-form rows carry no enc/rollfore. */
  private def checkClosed(tag: String, r: Tprf3.Tprf3Result): Unit =
    val c = cmp(tag)
    c("r2", r.rSquared)
    for i <- 0 until r.forecasts.rows do c(s"f$i", r.forecasts(i, 0))

  private def checkPls(tag: String, m: Tprf3.Pls3prfModel, x: MatD): Unit =
    val c = cmp(tag)
    c("r2", m.rSquared)
    c("b0", m.beta(0, 0))
    c("b1", m.beta(1, 0))
    for i <- 0 until m.forecasts.rows do c(s"f$i", m.forecasts(i, 0))
    c("pred0", m.predict(Array.tabulate(x.cols)(j => x(0, j))))

  /** Matches `Tprf3ParityGen.avarCells`: the whole diagonal and a few cells off it. */
  private def avarCells(n: Int): Seq[(Int, Int)] =
    (0 until n).map(i => (i, i)) ++
      Seq((0, 1), (1, 0), (0, n - 1), (n - 1, 0), (n / 2, n / 3), (n / 3, n / 2))

  private def checkAlpha(tag: String, r: Tprf3.Tprf3Result): Unit =
    val a = r.alpha.getOrElse(fail(s"$tag: no alpha"))
    for i <- 0 until a.rows do cmp(tag)(s"a$i", a(i, 0))

  private def checkAvar(tag: String, r: Tprf3.Tprf3Result): Unit =
    val v = r.avar.getOrElse(fail(s"$tag: no avar"))
    for (name, m) <- Seq("aa" -> v.alpha, "af" -> v.forecasts); (i, j) <- avarCells(m.rows) do
      cmp(tag)(s"$name${i}_$j", m(i, j))

  /** The pass state of `t3prf` and `tprfClosedForm`, in its shapes: every cell of phi, sigma and
   *  phiHat, and beta3. */
  private def checkState(tag: String, r: Tprf3.Tprf3Result, t: Int, n: Int, l: Int): Unit =
    val b = r.beta3.getOrElse(fail(s"$tag: no beta3"))
    assertEquals(Seq(r.phi.shape, r.sigma.shape, r.phiHat.shape, b.shape), Seq((n, l), (t, l), (l + 1, n), (l + 1, 1)))
    for
      (name, m) <- Seq("phi" -> r.phi, "sigma" -> r.sigma, "phiHat" -> r.phiHat)
      i         <- 0 until m.rows
      j         <- 0 until m.cols
    do cmp(tag)(s"$name${i}_$j", m(i, j))
    for i <- 0 until b.rows do cmp(tag)(s"beta$i", b(i, 0))

  /** `X` with one missing value, at row 5 of column 3, as the reference's `t3prf-hole` rows. */
  private def withHole(X: MatD): MatD =
    Mat.create(Array.tabulate(X.rows * X.cols)(k =>
      if k == 5 * X.cols + 3 then Double.NaN else X(k / X.cols, k % X.cols)), X.rows, X.cols)

  /** `m` with a missing value at each (row, column) of `cells`, as `Tprf3ParityGen.withMissing`. */
  private def withMissing(m: MatD, cells: Seq[(Int, Int)]): MatD =
    val at = cells.map((r, c) => r * m.cols + c).toSet
    Mat.create(Array.tabulate(m.rows * m.cols)(k =>
      if at(k) then Double.NaN else m(k / m.cols, k % m.cols)), m.rows, m.cols)

  /** `X` with column 3 held at 0.1, as `Tprf3ParityGen.withConstant`. */
  private def withConstant(X: MatD): MatD =
    Mat.create(Array.tabulate(X.rows * X.cols)(k =>
      if k % X.cols == 3 then 0.1 else X(k / X.cols, k % X.cols)), X.rows, X.cols)

  private def nanCount(m: MatD): Int =
    (for i <- 0 until m.rows; j <- 0 until m.cols yield m(i, j)).count(_.isNaN)

  private def has(tag: String, field: String): Boolean = reference.contains((tag, field))

  private def sameBits(a: MatD, b: MatD): Boolean =
    a.shape == b.shape && (for i <- 0 until a.rows; j <- 0 until a.cols yield
      java.lang.Double.doubleToRawLongBits(a(i, j)) == java.lang.Double.doubleToRawLongBits(b(i, j))).forall(identity)

  /** R², the count of forecasts present and the forecasts of rows 0, 5 and T−1. */
  private def checkBrief(tag: String, r: Tprf3.Tprf3Result): Unit =
    val t = r.forecasts.rows
    val c = cmp(tag)
    c("r2", r.rSquared)
    c("nfin", (0 until t).count(i => !r.forecasts(i, 0).isNaN).toDouble)
    for i <- Seq(0, 5, t - 1) do c(s"f$i", r.forecasts(i, 0))

  /** The pass state with sigma at rows 0, 5, 7 and T−1, and the missing cells of each part. */
  private def checkStateBrief(tag: String, r: Tprf3.Tprf3Result): Unit =
    val c = cmp(tag)
    val t = r.sigma.rows
    for
      (name, m, rows) <- Seq(("phi", r.phi, 0 until r.phi.rows), ("sigma", r.sigma, Seq(0, 5, 7, t - 1)),
                             ("phiHat", r.phiHat, 0 until r.phiHat.rows))
      i               <- rows
      j               <- 0 until m.cols
    do c(s"$name${i}_$j", m(i, j))
    val b = r.beta3.getOrElse(fail(s"$tag: no beta3"))
    for i <- 0 until b.rows do c(s"beta$i", b(i, 0))
    for (name, m) <- Seq("phi" -> r.phi, "sigma" -> r.sigma, "phiHat" -> r.phiHat, "beta" -> b) do
      c(s"nan$name", nanCount(m).toDouble)

  /** The members the result derives, as `Tprf3ParityGen.appendDerived` writes them. */
  private def checkDerived(tag: String, r: Tprf3.Tprf3Result, xIn: MatD): Unit =
    val c = cmp(tag)
    c("n", r.n.toDouble)
    c("df", r.df)
    c("rss", r.rss)
    c("adjRsq", r.adjRsq)
    if has(tag, "dofthrows") then intercept[ArithmeticException](r.degreesOfFreedom)
    else c("dof", r.degreesOfFreedom)
    val co = r.coefficients
    c("ncoef", co.rows.toDouble)
    for i <- 0 until co.rows do c(s"coef$i", co(i, 0))
    c("intercept", r.intercept)
    val p1 = r.pass1columnsRsquared
    c("np1r2", p1.length.toDouble)
    for i <- p1.indices do c(s"p1r2_$i", p1(i))
    val xs   = if r.X.rows > 0 then r.X else xIn
    val rows = Seq(0, 5, xs.rows - 1)
    for i <- rows do c(s"ey$i", r.estimateYhat(xs(i, ::)))
    c("eyc0", r.estimateYhat(xs(0, ::).T))
    for i <- rows; j <- 0 until r.X.cols do c(s"X${i}_$j", r.X(i, j))

  private def checkLm(tag: String, m: Tprf3.Lm): Unit =
    val c = cmp(tag)
    c("nObs", m.nObs.toDouble)
    c("nCols", m.nCols.toDouble)
    c("nParams", m.nParams.toDouble)
    c("intercept", m.intercept_)
    for i <- 0 until m.coef_.rows do c(s"coef$i", m.coef_(i, 0))
    c("rSquared", m.rSquared)
    c("dfResid", m.dfResid.toDouble)
    c("adjRs", m.adjRs)

  /** Where the reference records `throws`, `fit` throws. */
  private def checkThrows(tag: String)(fit: => Any): Unit =
    assert(has(tag, "throws"), s"$tag: the reference records no throw")
    intercept[RuntimeException](fit)

  for (t, n, l) <- cases do
    val tag = s"T${t}N${n}L${l}"
    test(s"$tag pass state matches the parity reference"):
      val X = s"$dir/${tag}_X.csv".asPath.loadMatD
      val y = s"$dir/${tag}_y.csv".asPath.loadMatD
      val Z = s"$dir/${tag}_Z.csv".asPath.loadMatD
      checkState(s"$tag/closed", Tprf3.tprfClosedForm(y, X, Z), t, n, l)
      for (name, xs) <- Seq("t3prf" -> X, "t3prf-hole" -> withHole(X)) do
        val r = Tprf3.t3prf(y, xs, Z)
        checkClosed(s"$tag/$name", r)
        checkState(s"$tag/$name", r, t, n, l)

  for (t, n, l) <- cases do
    val tag = s"T${t}N${n}L${l}"
    test(s"$tag derived members, missing values and Lm match the parity reference"):
      val X = s"$dir/${tag}_X.csv".asPath.loadMatD
      val y = s"$dir/${tag}_y.csv".asPath.loadMatD
      val Z = s"$dir/${tag}_Z.csv".asPath.loadMatD
      val xHole = withHole(X)
      val yHole = withMissing(y, Seq((5, 0)))
      val zHole = withMissing(Z, Seq((5, 1)))
      val closed = Tprf3.tprfClosedForm(y, X, Z)
      val plain  = Tprf3.t3prf(y, X, Z)
      checkDerived(s"$tag/closed", closed, X)
      checkDerived(s"$tag/t3prf", plain, X)
      checkDerived(s"$tag/t3prf-hole", Tprf3.t3prf(y, xHole, Z), xHole)
      checkDerived(s"$tag/isfull", Tprf3.estimate3prf(y, X, Right(Z), procedure = "IS Full"), X)
      checkDerived(s"$tag/oosrec",
        Tprf3.estimate3prf(y, X, Right(Z), procedure = "OOS Recursive", mintrain = (t / 2, 0)), X)
      for r <- Seq(closed, plain) do
        assert(sameBits(r.y, y) && sameBits(r.Z, Z), s"$tag: y and Z are the inputs")
        assert(sameBits(r.X, closed.X), s"$tag: t3prf and tprfClosedForm scale X alike")
      for (name, yy, xx, zz) <- Seq(("hole", y, xHole, Z), ("zhole", y, X, zHole)) do
        val r = Tprf3.tprfClosedForm(yy, xx, zz)
        checkBrief(s"$tag/closed-$name", r)
        checkState(s"$tag/closed-$name", r, t, n, l)
        checkDerived(s"$tag/closed-$name", r, xx)
      for (name, f, whole) <- Seq[(String, (MatD, MatD, MatD) => Tprf3.Tprf3Result, Tprf3.Tprf3Result)](
          ("closed", Tprf3.tprfClosedForm, closed), ("t3prf", Tprf3.t3prf, plain)) do
        val r = f(yHole, X, Z)
        checkBrief(s"$tag/$name-yhole", r)
        checkStateBrief(s"$tag/$name-yhole", r)
        checkDerived(s"$tag/$name-yhole", r, X)
        assert(sameBits(r.phi, whole.phi) && sameBits(r.sigma, whole.sigma) && sameBits(r.phiHat, whole.phiHat),
          s"$tag/$name-yhole: passes 1 and 2 do not read y")
      val zr = Tprf3.t3prf(y, X, zHole)
      checkBrief(s"$tag/t3prf-zhole", zr)
      checkStateBrief(s"$tag/t3prf-zhole", zr)
      checkDerived(s"$tag/t3prf-zhole", zr, X)
      val emptied = Seq(
        "rowgone" -> withMissing(X, (0 until n).map(c => (7, c))),
        "colgone" -> withMissing(X, (0 until t).map(r => (r, 3))),
        "rowfit"  -> withMissing(X, (l + 1 until n).map(c => (7, c))),
        "colfit"  -> withMissing(X, (l + 1 until t).map(r => (r, 3))))
      for (name, xx) <- emptied do
        if has(s"$tag/closed-$name", "throws") then checkThrows(s"$tag/closed-$name")(Tprf3.tprfClosedForm(y, xx, Z))
        else
          val r = Tprf3.tprfClosedForm(y, xx, Z)
          checkBrief(s"$tag/closed-$name", r)
          checkStateBrief(s"$tag/closed-$name", r)
        val r = Tprf3.t3prf(y, xx, Z)
        checkBrief(s"$tag/t3prf-$name", r)
        checkStateBrief(s"$tag/t3prf-$name", r)
      val xConst = withConstant(X)
      for (name, f) <- Seq[(String, (MatD, MatD, MatD) => Tprf3.Tprf3Result)](
          "closed" -> Tprf3.tprfClosedForm, "t3prf" -> Tprf3.t3prf) do
        val r = f(y, xConst, Z)
        checkClosed(s"$tag/$name-const", r)
        checkStateBrief(s"$tag/$name-const", r)
      checkPls(s"$tag/pls-const", Tprf3.plsClosedForm(y, xConst), xConst)
      for (name, yy, xx) <- Seq(("hole", y, xHole), ("yhole", yHole, X)) do
        checkThrows(s"$tag/pls-$name")(Tprf3.plsClosedForm(yy, xx))
        checkThrows(s"$tag/pls1fit-$name")(Tprf3.pls1Fit(Array.tabulate(t, n)((i, j) => xx(i, j)),
          Array.tabulate(t)(i => yy(i, 0))))
      checkLm(s"$tag/lm", Tprf3.Lm(y, Z))
      checkLm(s"$tag/lm-noint", Tprf3.Lm(y, Z, addIntercept = false))
      checkLm(s"$tag/lm-hole", Tprf3.Lm(yHole, withMissing(Z, Seq((8, 0)))))
      assertEquals(Tprf3.t3prf(MatD.full(t, 1, 5.0), X, Z).toString,
        s"Tprf3Result(R²=0.0, n=$t, df=$l.0, residuals=($t,1), y_hat=($t,1))")

  for (t, n, l) <- cases do
    val tag = s"T${t}N${n}L${l}"
    test(s"$tag regressions with fewer rows than coefficients and rollfore match the parity reference"):
      val X = s"$dir/${tag}_X.csv".asPath.loadMatD
      val y = s"$dir/${tag}_y.csv".asPath.loadMatD
      val Z = s"$dir/${tag}_Z.csv".asPath.loadMatD
      for k <- 1 to l do
        for (name, xx) <- Seq(
            s"rowshort$k" -> withMissing(X, (k until n).map(c => (7, c))),
            s"colshort$k" -> withMissing(X, (k until t).map(r => (r, 3)))) do
          val r = Tprf3.tprfClosedForm(y, xx, Z)
          checkBrief(s"$tag/closed-$name", r)
          checkStateBrief(s"$tag/closed-$name", r)
        checkLm(s"$tag/lm-short$k", Tprf3.Lm(withMissing(y, (k until t).map(r => (r, 0))), Z))
      for (name, r) <- Seq(
          "closed"      -> Tprf3.tprfClosedForm(y, X, Z),
          "closed-hole" -> Tprf3.tprfClosedForm(y, withHole(X), Z),
          "t3prf"       -> Tprf3.t3prf(y, X, Z)) do
        val c = cmp(s"$tag/$name")
        c("rollrows", r.rollfore.rows.toDouble)
        c("rollcols", r.rollfore.cols.toDouble)
        c("rollnan", nanCount(r.rollfore).toDouble)

  for (t, n, l) <- cases do
    val tag = s"T${t}N${n}L${l}"
    test(s"$tag degenerate designs match the parity reference"):
      val X = s"$dir/${tag}_X.csv".asPath.loadMatD
      val y = s"$dir/${tag}_y.csv".asPath.loadMatD
      val Z = s"$dir/${tag}_Z.csv".asPath.loadMatD
      def leftCols(m: MatD, cols: Int): MatD =
        Mat.create(Array.tabulate(m.rows * cols)(k => m(k / cols, k % cols)), m.rows, cols)
      def run(xx: MatD, z: Either[Int, MatD], procedure: String, rollwin: (Int, Int, Int) = (30, 20, 0)) =
        Tprf3.estimate3prf(y, xx, z, procedure = procedure, mintrain = (t / 2, 0), rollwin = rollwin)
      val few  = leftCols(X, l + 1)
      val zDup = Mat.create(Array.tabulate(t * l)(k => Z(k / l, if k % l == l - 1 then 0 else k % l)), t, l)
      for (name, procedure) <- Seq("isfull" -> "IS Full", "oosrec" -> "OOS Recursive",
          "ooscv" -> "OOS Cross Val", "oosroll" -> "OOS Rolling") do
        checkBrief(s"$tag/few-$name", run(few, Right(Z), procedure))
        checkBrief(s"$tag/few-hole-$name", run(withMissing(few, Seq((5, 1))), Right(Z), procedure))
        if has(s"$tag/dup-$name", "throws") then checkThrows(s"$tag/dup-$name")(run(X, Right(zDup), procedure))
        else checkBrief(s"$tag/dup-$name", run(X, Right(zDup), procedure))
        checkBrief(s"$tag/dup-hole-$name", run(withHole(X), Right(zDup), procedure))
      val xShort = withMissing(X, (0 until t).filter(_ % 12 != 0).map(r => (r, 3)))
      checkBrief(s"$tag/p1short-oosroll", run(xShort, Left(l), "OOS Rolling", (30, 2, 0)))
      val wide = leftCols(X, l)
      checkThrows(s"$tag/closed-wide")(Tprf3.tprfClosedForm(y, wide, Z))
      checkThrows(s"$tag/t3prf-wide")(Tprf3.t3prf(y, wide, Z))
      checkLm(s"$tag/lm-dup", Tprf3.Lm(y, zDup))

  for (t, n, l) <- cases do
    val tag = s"T${t}N${n}L${l}"
    test(s"$tag matches the parity reference"):
      val X = s"$dir/${tag}_X.csv".asPath.loadMatD
      val y = s"$dir/${tag}_y.csv".asPath.loadMatD
      val Z = s"$dir/${tag}_Z.csv".asPath.loadMatD

      check(s"$tag/isfull",
        Tprf3.estimate3prf(y, X, Right(Z), procedure = "IS Full"))
      check(s"$tag/oosrec",
        Tprf3.estimate3prf(y, X, Right(Z), procedure = "OOS Recursive", mintrain = (t / 2, 0)))
      check(s"$tag/ooscv01",
        Tprf3.estimate3prf(y, X, Right(Z), procedure = "OOS Cross Val", window = (0, 1)))
      check(s"$tag/ooscv23",
        Tprf3.estimate3prf(y, X, Right(Z), procedure = "OOS Cross Val", window = (2, 3)))
      checkClosed(s"$tag/closed", Tprf3.tprfClosedForm(y, X, Z))
      checkPls(s"$tag/pls", Tprf3.plsClosedForm(y, X), X)
      checkAlpha(s"$tag/alpha",
        Tprf3.estimate3prf(y, X, Right(Z), procedure = "IS Full"))
      checkAvar(s"$tag/avar",
        Tprf3.estimate3prf(y, X, Right(Z), procedure = "IS Full", computeAvar = true))
      checkAlpha(s"$tag/auto2alpha",
        Tprf3.estimate3prf(y, X, Left(2), procedure = "IS Full"))

      // The wrappers are pinned through what they wrap: forecast3prf must return
      // exactly the isfull forecasts, and pls1Fit exactly the plsClosedForm fit.
      val viaWrapper = Tprf3.forecast3prf(y, X, Right(Z))
      val direct     = Tprf3.estimate3prf(y, X, Right(Z), procedure = "IS Full").forecasts
      for i <- 0 until direct.rows do
        assertEquals(viaWrapper(i, 0), direct(i, 0), s"$tag forecast3prf f$i")
      val viaArrays = Tprf3.pls1Fit(
        Array.tabulate(X.rows, X.cols)((i, j) => X(i, j)),
        Array.tabulate(y.rows)(i => y(i, 0)))
      val viaMat    = Tprf3.plsClosedForm(y, X)
      for i <- 0 until viaMat.forecasts.rows do
        assertEquals(viaArrays.forecasts(i, 0), viaMat.forecasts(i, 0), s"$tag pls1Fit f$i")
