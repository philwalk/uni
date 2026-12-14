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

  /** Closed-form rows carry no enc/rollfore: tprfClosedForm never sets them. */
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
      println(s"  $tag: wrote inputs + 4 procedures + closed + pls + alpha + avar + auto2alpha + pass state + t3prf")

    java.nio.file.Files.writeString(s"$dir/scala-reference.txt".asPath, sb.toString)
    println(s"wrote $dir/scala-reference.txt")
    FixtureGuard.warnIfIgnored(dir.asPath)
}
