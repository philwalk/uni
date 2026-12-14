package uni.apps

import uni.*
import uni.data.*
import uni.stats.Tprf3

/**
 * Regenerates the cross-language parity fixtures in `test-data/tprf3-parity/`:
 * the input matrices and the golden reference of Tprf3 results.
 *
 * Those fixtures are consumed by two tests that must agree with each other:
 *   - uni.stats.Tprf3ParitySuite   (Scala, src/test)
 *   - rust/tests/scala_parity.rs   (Rust)
 *
 * Neither test needs the other language installed, because both compare
 * against the committed reference rather than against each other.
 *
 * Run ONLY when the reference is meant to move — regenerating it rewrites the
 * very values the tests check, so an unintended run would mask a regression
 * instead of catching it. Review the diff before keeping it. To add rows while
 * the committed ones keep their values, write elsewhere with `-out <dir>` and
 * append only the new rows.
 *
 * Run:  sbt "runMain uni.apps.Tprf3ParityGen"
 */
object Tprf3ParityGen {
  def println(s: String = ""): Unit = print(s"$s\n")

  def usage(m: String = ""): Nothing =
    showUsage(m, "",
      "[-out <dir>] ; write the fixtures to <dir> instead of test-data/tprf3-parity",
    )

  /** Sizes chosen to cover both proxy counts and a range of T/N ratios while
   *  keeping the committed fixtures small. */
  val cases: Seq[(Int, Int, Int)] = Seq((100, 10, 2), (140, 12, 3), (60, 25, 2))

  /** Deterministic pseudo-random value in [-1, 1) from an index alone — a pure
   *  function, so the fixtures are reproducible without carrying generator
   *  state and without depending on any library's RNG. */
  def rnd(i: Long): Double =
    var h = i * 6364136223846793005L + 1442695040888963407L
    h ^= (h >>> 33); h *= 0xff51afd7ed558ccdL
    h ^= (h >>> 33); h *= 0xc4ceb9fe1a85ec53L
    h ^= (h >>> 33)
    ((h >>> 11).toDouble / 9007199254740992.0) * 2.0 - 1.0

  def mk(rows: Int, cols: Int, salt: Long): MatD =
    val m = MatD.zeros(rows, cols)
    for i <- 0 until rows; j <- 0 until cols do
      m(i, j) = rnd(salt * 1000003L + i.toLong * 131L + j.toLong)
    m

  /** 17 significant digits, so every value round-trips through text exactly. */
  def writeCsv(path: String, m: MatD): Unit =
    val sb = StringBuilder()
    for i <- 0 until m.rows do
      sb ++= (0 until m.cols).map(j => f"${m(i, j)}%.17e").mkString(",")
      sb ++= "\n"
    java.nio.file.Files.writeString(path.asPath, sb.toString)

  def append(sb: StringBuilder, tag: String, r: Tprf3.Tprf3Result): Unit =
    sb ++= f"$tag r2 ${r.rSquared}%.17e\n"
    sb ++= f"$tag enc ${r.encnew}%.17e\n"
    for i <- 0 until r.forecasts.rows do
      sb ++= f"$tag f$i ${r.forecasts(i, 0)}%.17e\n"
    for i <- 0 until r.rollfore.rows do
      sb ++= f"$tag roll$i ${r.rollfore(i, 0)}%.17e\n"

  /** Closed-form rows carry no enc/rollfore: the closed forms compute neither (see `appendRoll`). */
  def appendClosed(sb: StringBuilder, tag: String, r: Tprf3.Tprf3Result): Unit =
    sb ++= f"$tag r2 ${r.rSquared}%.17e\n"
    for i <- 0 until r.forecasts.rows do
      sb ++= f"$tag f$i ${r.forecasts(i, 0)}%.17e\n"

  /** PLS rows also pin the pass-3 coefficients and one raw-row prediction, so
   *  the predict path (internal re-normalisation) is pinned, not just the fit. */
  def appendPls(sb: StringBuilder, tag: String, m: Tprf3.Pls3prfModel, x: MatD): Unit =
    sb ++= f"$tag r2 ${m.rSquared}%.17e\n"
    sb ++= f"$tag b0 ${m.beta(0, 0)}%.17e\n"
    sb ++= f"$tag b1 ${m.beta(1, 0)}%.17e\n"
    for i <- 0 until m.forecasts.rows do
      sb ++= f"$tag f$i ${m.forecasts(i, 0)}%.17e\n"
    val row0 = Array.tabulate(x.cols)(j => x(0, j))
    sb ++= f"$tag pred0 ${m.predict(row0)}%.17e\n"

  /** The cells pinned in an avar matrix of side `n`: its whole diagonal and a few off it. */
  def avarCells(n: Int): Seq[(Int, Int)] =
    (0 until n).map(i => (i, i)) ++
      Seq((0, 1), (1, 0), (0, n - 1), (n - 1, 0), (n / 2, n / 3), (n / 3, n / 2))

  /** IS Full's `alpha` (N×1), every element. */
  def appendAlpha(sb: StringBuilder, tag: String, r: Tprf3.Tprf3Result): Unit =
    val a = r.alpha.getOrElse(sys.error(s"$tag: no alpha"))
    for i <- 0 until a.rows do
      sb ++= f"$tag a$i ${a(i, 0)}%.17e\n"

  /** IS Full's `avar`: the `avarCells` of its alpha (N×N) and forecasts (T×T) matrices. */
  def appendAvar(sb: StringBuilder, tag: String, r: Tprf3.Tprf3Result): Unit =
    val v = r.avar.getOrElse(sys.error(s"$tag: no avar"))
    for (name, m) <- Seq("aa" -> v.alpha, "af" -> v.forecasts); (i, j) <- avarCells(m.rows) do
      sb ++= f"$tag $name${i}_$j ${m(i, j)}%.17e\n"

  /** The pass state `t3prf` and `tprfClosedForm` carry: every cell of phi (N×L), sigma (T×L)
   *  and phiHat ((L+1)×N), and beta3 ((L+1)×1). */
  def appendState(sb: StringBuilder, tag: String, r: Tprf3.Tprf3Result): Unit =
    for
      (name, m) <- Seq("phi" -> r.phi, "sigma" -> r.sigma, "phiHat" -> r.phiHat)
      i         <- 0 until m.rows
      j         <- 0 until m.cols
    do sb ++= f"$tag $name${i}_$j ${m(i, j)}%.17e\n"
    val b = r.beta3.getOrElse(sys.error(s"$tag: no beta3"))
    for i <- 0 until b.rows do
      sb ++= f"$tag beta$i ${b(i, 0)}%.17e\n"

  /** `X` with one missing value, at row 5 of column 3. */
  def withHole(X: MatD): MatD =
    Mat.create(Array.tabulate(X.rows * X.cols)(k =>
      if k == 5 * X.cols + 3 then Double.NaN else X(k / X.cols, k % X.cols)), X.rows, X.cols)

  /** `m` with a missing value at each (row, column) of `cells`. */
  def withMissing(m: MatD, cells: Seq[(Int, Int)]): MatD =
    val at = cells.map((r, c) => r * m.cols + c).toSet
    Mat.create(Array.tabulate(m.rows * m.cols)(k =>
      if at(k) then Double.NaN else m(k / m.cols, k % m.cols)), m.rows, m.cols)

  /** `X` with column 3 held at 0.1: equal values whose computed mean is not 0.1, so a deviation
   *  taken without testing for equal values is not 0. */
  def withConstant(X: MatD): MatD =
    Mat.create(Array.tabulate(X.rows * X.cols)(k =>
      if k % X.cols == 3 then 0.1 else X(k / X.cols, k % X.cols)), X.rows, X.cols)

  def nanCount(m: MatD): Int =
    (for i <- 0 until m.rows; j <- 0 until m.cols yield m(i, j)).count(_.isNaN)

  /** A result whose forecasts may all be missing: R², the count of forecasts present and the
   *  forecasts of rows 0, 5 and T−1. */
  def appendBrief(sb: StringBuilder, tag: String, r: Tprf3.Tprf3Result): Unit =
    val t = r.forecasts.rows
    sb ++= f"$tag r2 ${r.rSquared}%.17e\n"
    sb ++= f"$tag nfin ${(0 until t).count(i => !r.forecasts(i, 0).isNaN).toDouble}%.17e\n"
    for i <- Seq(0, 5, t - 1) do sb ++= f"$tag f$i ${r.forecasts(i, 0)}%.17e\n"

  /** The pass state with sigma at rows 0, 5, 7 and T−1 only, and the count of missing cells in
   *  each of phi, sigma, phiHat and beta3. */
  def appendStateBrief(sb: StringBuilder, tag: String, r: Tprf3.Tprf3Result): Unit =
    val t = r.sigma.rows
    for
      (name, m, rows) <- Seq(("phi", r.phi, 0 until r.phi.rows), ("sigma", r.sigma, Seq(0, 5, 7, t - 1)),
                             ("phiHat", r.phiHat, 0 until r.phiHat.rows))
      i               <- rows
      j               <- 0 until m.cols
    do sb ++= f"$tag $name${i}_$j ${m(i, j)}%.17e\n"
    val b = r.beta3.getOrElse(sys.error(s"$tag: no beta3"))
    for i <- 0 until b.rows do sb ++= f"$tag beta$i ${b(i, 0)}%.17e\n"
    for (name, m) <- Seq("phi" -> r.phi, "sigma" -> r.sigma, "phiHat" -> r.phiHat, "beta" -> b) do
      sb ++= f"$tag nan$name ${nanCount(m).toDouble}%.17e\n"

  /** The members `Tprf3Result` derives: n, df, rss, adjRsq, degreesOfFreedom (`dofthrows 1`
   *  where it throws), coefficients, intercept, pass1columnsRsquared, estimateYhat of rows 0, 5
   *  and T−1 of its X (of `xIn` without one) as rows and of row 0 as a column, and rows 0, 5 and
   *  T−1 of its X. */
  def appendDerived(sb: StringBuilder, tag: String, r: Tprf3.Tprf3Result, xIn: MatD): Unit =
    sb ++= f"$tag n ${r.n.toDouble}%.17e\n"
    sb ++= f"$tag df ${r.df}%.17e\n"
    sb ++= f"$tag rss ${r.rss}%.17e\n"
    sb ++= f"$tag adjRsq ${r.adjRsq}%.17e\n"
    try sb ++= f"$tag dof ${r.degreesOfFreedom}%.17e\n"
    catch case _: ArithmeticException => sb ++= s"$tag dofthrows 1\n"
    val c = r.coefficients
    sb ++= f"$tag ncoef ${c.rows.toDouble}%.17e\n"
    for i <- 0 until c.rows do sb ++= f"$tag coef$i ${c(i, 0)}%.17e\n"
    sb ++= f"$tag intercept ${r.intercept}%.17e\n"
    val p1 = r.pass1columnsRsquared
    sb ++= f"$tag np1r2 ${p1.length.toDouble}%.17e\n"
    for i <- p1.indices do sb ++= f"$tag p1r2_$i ${p1(i)}%.17e\n"
    val xs   = if r.X.rows > 0 then r.X else xIn
    val rows = Seq(0, 5, xs.rows - 1)
    for i <- rows do sb ++= f"$tag ey$i ${r.estimateYhat(xs(i, ::))}%.17e\n"
    sb ++= f"$tag eyc0 ${r.estimateYhat(xs(0, ::).T)}%.17e\n"
    for i <- rows; j <- 0 until r.X.cols do sb ++= f"$tag X${i}_$j ${r.X(i, j)}%.17e\n"

  /** Every public member of an `Lm`. */
  def appendLm(sb: StringBuilder, tag: String, m: Tprf3.Lm): Unit =
    sb ++= f"$tag nObs ${m.nObs.toDouble}%.17e\n"
    sb ++= f"$tag nCols ${m.nCols.toDouble}%.17e\n"
    sb ++= f"$tag nParams ${m.nParams.toDouble}%.17e\n"
    sb ++= f"$tag intercept ${m.intercept_}%.17e\n"
    for i <- 0 until m.coef_.rows do sb ++= f"$tag coef$i ${m.coef_(i, 0)}%.17e\n"
    sb ++= f"$tag rSquared ${m.rSquared}%.17e\n"
    sb ++= f"$tag dfResid ${m.dfResid.toDouble}%.17e\n"
    sb ++= f"$tag adjRs ${m.adjRs}%.17e\n"

  /** `write(fit)`, or `throws 1` where `fit` throws. */
  def orThrows[A](sb: StringBuilder, tag: String)(fit: => A)(write: A => Unit): Unit =
    val r = try Some(fit) catch case _: (ArithmeticException | IllegalArgumentException) => None
    r match
      case Some(a) => write(a)
      case None    => sb ++= s"$tag throws 1\n"

  /** The closed forms on missing values and a column of equal values, the members the results
   *  derive, and `Lm`. Each missing value sits at row 5 (y), row 5 of column 3 (X) or row 5 of
   *  column 1 (Z); `rowgone` and `colgone` empty row 7 or column 3 of X, `rowfit` and `colfit`
   *  leave there exactly L + 1 values, a regression with as many rows as coefficients. */
  def appendMissing(sb: StringBuilder, tag: String, X: MatD, y: MatD, Z: MatD): Unit =
    val (t, n, l) = (X.rows, X.cols, Z.cols)
    val xHole = withHole(X)
    val yHole = withMissing(y, Seq((5, 0)))
    val zHole = withMissing(Z, Seq((5, 1)))
    appendDerived(sb, s"$tag/closed", Tprf3.tprfClosedForm(y, X, Z), X)
    appendDerived(sb, s"$tag/t3prf", Tprf3.t3prf(y, X, Z), X)
    appendDerived(sb, s"$tag/t3prf-hole", Tprf3.t3prf(y, xHole, Z), xHole)
    appendDerived(sb, s"$tag/isfull", Tprf3.estimate3prf(y, X, Right(Z), procedure = "IS Full"), X)
    appendDerived(sb, s"$tag/oosrec",
      Tprf3.estimate3prf(y, X, Right(Z), procedure = "OOS Recursive", mintrain = (t / 2, 0)), X)
    for (name, yy, xx, zz) <- Seq(("hole", y, xHole, Z), ("zhole", y, X, zHole)) do
      val r = Tprf3.tprfClosedForm(yy, xx, zz)
      appendBrief(sb, s"$tag/closed-$name", r)
      appendState(sb, s"$tag/closed-$name", r)
      appendDerived(sb, s"$tag/closed-$name", r, xx)
    for (name, f) <- Seq[(String, (MatD, MatD, MatD) => Tprf3.Tprf3Result)](
        "closed" -> Tprf3.tprfClosedForm, "t3prf" -> Tprf3.t3prf) do
      val r = f(yHole, X, Z)
      appendBrief(sb, s"$tag/$name-yhole", r)
      appendStateBrief(sb, s"$tag/$name-yhole", r)
      appendDerived(sb, s"$tag/$name-yhole", r, X)
    val zr = Tprf3.t3prf(y, X, zHole)
    appendBrief(sb, s"$tag/t3prf-zhole", zr)
    appendStateBrief(sb, s"$tag/t3prf-zhole", zr)
    appendDerived(sb, s"$tag/t3prf-zhole", zr, X)
    val emptied = Seq(
      "rowgone" -> withMissing(X, (0 until n).map(c => (7, c))),
      "colgone" -> withMissing(X, (0 until t).map(r => (r, 3))),
      "rowfit"  -> withMissing(X, (l + 1 until n).map(c => (7, c))),
      "colfit"  -> withMissing(X, (l + 1 until t).map(r => (r, 3))))
    for (name, xx) <- emptied do
      orThrows(sb, s"$tag/closed-$name")(Tprf3.tprfClosedForm(y, xx, Z)): r =>
        appendBrief(sb, s"$tag/closed-$name", r)
        appendStateBrief(sb, s"$tag/closed-$name", r)
      val r = Tprf3.t3prf(y, xx, Z)
      appendBrief(sb, s"$tag/t3prf-$name", r)
      appendStateBrief(sb, s"$tag/t3prf-$name", r)
    val xConst = withConstant(X)
    for (name, f) <- Seq[(String, (MatD, MatD, MatD) => Tprf3.Tprf3Result)](
        "closed" -> Tprf3.tprfClosedForm, "t3prf" -> Tprf3.t3prf) do
      val r = f(y, xConst, Z)
      appendClosed(sb, s"$tag/$name-const", r)
      appendStateBrief(sb, s"$tag/$name-const", r)
    appendPls(sb, s"$tag/pls-const", Tprf3.plsClosedForm(y, xConst), xConst)
    for (name, yy, xx) <- Seq(("hole", y, xHole), ("yhole", yHole, X)) do
      orThrows(sb, s"$tag/pls-$name")(Tprf3.plsClosedForm(yy, xx))(appendPls(sb, s"$tag/pls-$name", _, xx))
      orThrows(sb, s"$tag/pls1fit-$name")(Tprf3.pls1Fit(Array.tabulate(t, n)((i, j) => xx(i, j)),
        Array.tabulate(t)(i => yy(i, 0))))(appendPls(sb, s"$tag/pls1fit-$name", _, xx))
    appendLm(sb, s"$tag/lm", Tprf3.Lm(y, Z))
    appendLm(sb, s"$tag/lm-noint", Tprf3.Lm(y, Z, addIntercept = false))
    appendLm(sb, s"$tag/lm-hole", Tprf3.Lm(yHole, withMissing(Z, Seq((8, 0)))))

  /** `rollfore`'s shape and its count of missing values. */
  def appendRoll(sb: StringBuilder, tag: String, r: Tprf3.Tprf3Result): Unit =
    sb ++= f"$tag rollrows ${r.rollfore.rows.toDouble}%.17e\n"
    sb ++= f"$tag rollcols ${r.rollfore.cols.toDouble}%.17e\n"
    sb ++= f"$tag rollnan ${nanCount(r.rollfore).toDouble}%.17e\n"

  /** Regressions with fewer rows than coefficients: `tprfClosedForm` with row 7 of X left with k
   *  predictors (`rowshort{k}`) or column 3 with k values (`colshort{k}`), and `Lm` on the first k
   *  rows of y (`lm-short{k}`), k = 1..L; and the closed forms' `rollfore`. */
  def appendUnderdetermined(sb: StringBuilder, tag: String, X: MatD, y: MatD, Z: MatD): Unit =
    val (t, n, l) = (X.rows, X.cols, Z.cols)
    for k <- 1 to l do
      for (name, xx) <- Seq(
          s"rowshort$k" -> withMissing(X, (k until n).map(c => (7, c))),
          s"colshort$k" -> withMissing(X, (k until t).map(r => (r, 3)))) do
        val r = Tprf3.tprfClosedForm(y, xx, Z)
        appendBrief(sb, s"$tag/closed-$name", r)
        appendStateBrief(sb, s"$tag/closed-$name", r)
      appendLm(sb, s"$tag/lm-short$k", Tprf3.Lm(withMissing(y, (k until t).map(r => (r, 0))), Z))
    appendRoll(sb, s"$tag/closed", Tprf3.tprfClosedForm(y, X, Z))
    appendRoll(sb, s"$tag/closed-hole", Tprf3.tprfClosedForm(y, withHole(X), Z))
    appendRoll(sb, s"$tag/t3prf", Tprf3.t3prf(y, X, Z))

  /** The procedures of the degenerate cases, by tag. */
  val procedures: Seq[(String, String)] = Seq(
    "isfull" -> "IS Full", "oosrec" -> "OOS Recursive", "ooscv" -> "OOS Cross Val", "oosroll" -> "OOS Rolling")

  /** The first `cols` columns of `m`. */
  def leftCols(m: MatD, cols: Int): MatD =
    Mat.create(Array.tabulate(m.rows * cols)(k => m(k / cols, k % cols)), m.rows, cols)

  /** `Z` with its last column a copy of its first: a rank-deficient proxy matrix. */
  def withRepeat(Z: MatD): MatD =
    Mat.create(Array.tabulate(Z.rows * Z.cols)(k =>
      Z(k / Z.cols, if k % Z.cols == Z.cols - 1 then 0 else k % Z.cols)), Z.rows, Z.cols)

  /** Degenerate designs. `few` keeps L + 1 predictors, one under pass 2's floor, so no row is
   *  forecast, with a missing value (`few-hole`) or without. `dup` repeats the first proxy as the
   *  last: the out-of-sample procedures take the minimum-norm solution, and so does IS Full with
   *  a missing value (`dup-hole`), while IS Full without one throws on its `alpha`. `p1short`
   *  leaves column 3 a value every twelfth row under L automatic proxies and a rolling minimum of
   *  2: a pass 1 with fewer rows than coefficients. The closed forms refuse as many proxies as
   *  predictors (`wide`), and `lm-dup` is `Lm` on the repeated proxy. */
  def appendDegenerate(sb: StringBuilder, tag: String, X: MatD, y: MatD, Z: MatD): Unit =
    val (t, l) = (X.rows, Z.cols)
    def run(xx: MatD, z: Either[Int, MatD], procedure: String, rollwin: (Int, Int, Int) = (30, 20, 0)) =
      Tprf3.estimate3prf(y, xx, z, procedure = procedure, mintrain = (t / 2, 0), rollwin = rollwin)
    val few  = leftCols(X, l + 1)
    val zDup = withRepeat(Z)
    for (name, procedure) <- procedures do
      appendBrief(sb, s"$tag/few-$name", run(few, Right(Z), procedure))
      appendBrief(sb, s"$tag/few-hole-$name", run(withMissing(few, Seq((5, 1))), Right(Z), procedure))
      orThrows(sb, s"$tag/dup-$name")(run(X, Right(zDup), procedure))(appendBrief(sb, s"$tag/dup-$name", _))
      appendBrief(sb, s"$tag/dup-hole-$name", run(withHole(X), Right(zDup), procedure))
    val xShort = withMissing(X, (0 until t).filter(_ % 12 != 0).map(r => (r, 3)))
    appendBrief(sb, s"$tag/p1short-oosroll", run(xShort, Left(l), "OOS Rolling", (30, 2, 0)))
    val wide = leftCols(X, l)
    orThrows(sb, s"$tag/closed-wide")(Tprf3.tprfClosedForm(y, wide, Z))(appendBrief(sb, s"$tag/closed-wide", _))
    orThrows(sb, s"$tag/t3prf-wide")(Tprf3.t3prf(y, wide, Z))(appendBrief(sb, s"$tag/t3prf-wide", _))
    appendLm(sb, s"$tag/lm-dup", Tprf3.Lm(y, zDup))

  def main(args: Array[String]): Unit =
    var out = ""
    eachArg(args.toSeq, usage):
      case "-out" => out = consumeNext
      case arg    => usage(s"unrecognized arg [$arg]")
    val root = sys.props.getOrElse("user.dir", ".")
    val dir  = if out.nonEmpty then out else s"$root/test-data/tprf3-parity"
    java.nio.file.Files.createDirectories(dir.asPath)

    val sb = StringBuilder()
    sb ++= "# Tprf3 cross-language parity reference — regenerate with\n"
    sb ++= "#   sbt \"runMain uni.apps.Tprf3ParityGen\"\n"
    for (t, n, l) <- cases do
      val tag = s"T${t}N${n}L${l}"
      val X = mk(t, n, 1L); val y = mk(t, 1, 2L); val Z = mk(t, l, 3L)
      writeCsv(s"$dir/${tag}_X.csv", X)
      writeCsv(s"$dir/${tag}_y.csv", y)
      writeCsv(s"$dir/${tag}_Z.csv", Z)

      append(sb, s"$tag/isfull",
        Tprf3.estimate3prf(y, X, Right(Z), procedure = "IS Full"))
      append(sb, s"$tag/oosrec",
        Tprf3.estimate3prf(y, X, Right(Z), procedure = "OOS Recursive", mintrain = (t / 2, 0)))
      append(sb, s"$tag/ooscv01",
        Tprf3.estimate3prf(y, X, Right(Z), procedure = "OOS Cross Val", window = (0, 1)))
      append(sb, s"$tag/ooscv23",
        Tprf3.estimate3prf(y, X, Right(Z), procedure = "OOS Cross Val", window = (2, 3)))
      appendClosed(sb, s"$tag/closed", Tprf3.tprfClosedForm(y, X, Z))
      appendPls(sb, s"$tag/pls", Tprf3.plsClosedForm(y, X), X)
      appendAlpha(sb, s"$tag/alpha",
        Tprf3.estimate3prf(y, X, Right(Z), procedure = "IS Full"))
      appendAvar(sb, s"$tag/avar",
        Tprf3.estimate3prf(y, X, Right(Z), procedure = "IS Full", computeAvar = true))
      appendAlpha(sb, s"$tag/auto2alpha",
        Tprf3.estimate3prf(y, X, Left(2), procedure = "IS Full"))
      appendState(sb, s"$tag/closed", Tprf3.tprfClosedForm(y, X, Z))
      for (name, xs) <- Seq("t3prf" -> X, "t3prf-hole" -> withHole(X)) do
        val r = Tprf3.t3prf(y, xs, Z)
        appendClosed(sb, s"$tag/$name", r)
        appendState(sb, s"$tag/$name", r)
      appendMissing(sb, tag, X, y, Z)
      appendUnderdetermined(sb, tag, X, y, Z)
      appendDegenerate(sb, tag, X, y, Z)
      println(s"  $tag: wrote inputs + 4 procedures + closed + pls + alpha + avar + auto2alpha + pass state + t3prf" +
        " + derived members + missing values + Lm + underdetermined regressions + rollfore + degenerate designs")

    java.nio.file.Files.writeString(s"$dir/scala-reference.txt".asPath, sb.toString)
    println(s"wrote $dir/scala-reference.txt")
    FixtureGuard.warnIfIgnored(dir.asPath)
}
