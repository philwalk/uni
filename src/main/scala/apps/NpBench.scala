package uni.apps

import uni.*
import uni.data.*

/**
 * The `np` benchmark and its standard: every function of `uni.data.np` that has a NumPy, SciPy or
 * pandas equivalent is at least as fast as that equivalent, in Scala and in Rust.
 *
 * {{{
 *   ./runNpBench.sh -check              # builds the Rust half, measures all three, exits 1 on a slow row
 *   sbt "runMain uni.apps.NpBench"      # against whatever Rust binary exists
 * }}}
 *
 * The three halves (`py/bench_np.py`, `rust/src/bin/bench_np.rs`, this object) time the same calls
 * on the same inputs and are joined on the row label. Each function is timed at two sizes: `/1k`
 * (the minimum over `Batches` batches of `Calls` calls, divided by `Calls`) and `/1m` (the minimum
 * over `Iters` single calls). Sizes and counts must match across the halves.
 *
 * A row fails when uni's time exceeds NumPy's by more than the tolerance, which covers timing
 * noise. `py/bench_np_allowances.tsv` lists the rows a contract holds to a looser bound,
 * each with the bound and the reason; an allowance its row no longer needs is reported.
 */
object NpBench:
  def println(s: String = ""): Unit = print(s"$s\n")

  val Small   = 1000
  val Large   = 1000000
  val Calls   = 100
  val Batches = 40
  val Warmup  = 5
  val Iters   = 30
  val WarmupMs = 300.0
  val WarmupCalls = 30000

  /** The functions benchmarked, in display order. */
  val names: Vector[String] = Vector(
    "sort", "argsort", "unique", "lexsort", "searchsorted", "sum", "mean", "var", "std", "nansum", "max", "min",
    "argmax", "median", "percentile", "cumsum", "maximum_accumulate", "add_reduceat", "diff", "clip", "where",
    "nonzero", "compress", "count_nonzero", "take", "roll", "concatenate", "exp", "log", "log1p", "expm1", "sqrt",
    "abs", "square", "sign", "isfinite", "isnan", "nan_to_num", "maximum", "interp", "rankdata", "corrcoef",
    "spearmanr", "median_abs_deviation", "max_drawdown", "fsum", "packbits", "unpackbits", "bitwise_count",
    "linspace", "astype", "expanding_median", "rolling_median",
  )

  /** Row labels in display order: every function at the small size, then at the large. */
  val labels: Vector[String] = for tag <- Vector("1k", "1m"); name <- names yield s"np.$name/$tag"

  /** Minimum wall time of one call, in ms, after the warm-up rounds, at least `WarmupMs` of calls and, at the small
   *  size, `WarmupCalls` of them: the JIT optimizes a method by how often it has run. */
  private def minMs(small: Boolean)(op: () => Any): Double =
    val calls = if small then Calls else 1
    def round(): Double =
      val t0   = System.nanoTime()
      val sink = (0 until calls).foldLeft(0L)((acc, _) => acc + op().hashCode)
      if sink == Long.MinValue then println()
      (System.nanoTime() - t0) / 1e6 / calls
    @annotation.tailrec
    def warm(rounds: Int, spent: Double): Unit =
      if rounds < Warmup || spent < WarmupMs || (small && rounds * calls < WarmupCalls) then warm(rounds + 1, spent + round() * calls)
    warm(0, 0.0)
    Iterator.fill(if small then Batches else Iters)(round()).min

  /** The operations of one size, on inputs drawn and derived as the other two halves do. */
  private def operations(n: Int): Vector[(String, () => Any)] =
    val rng     = NumPyRNG.defaultRng(42)
    val x       = rng.randn(n)
    val y       = rng.randn(n)
    val pos     = x.map(v => math.abs(v) + 1.0)
    val tied    = x.map(v => math.floor(v * 10.0))
    val mask    = x.map(_ > 0.0)
    val ordered = np.sort(x)
    val places  = np.argsort(y)
    val starts  = Array.range(0, n, 10)
    val packed  = np.packbits(mask)
    val words   = x.map(java.lang.Double.doubleToRawLongBits)
    val window  = math.min(480, n)
    Vector[(String, () => Any)](
      "sort"                 -> (() => np.sort(x)),
      "argsort"              -> (() => np.argsort(x)),
      "unique"               -> (() => np.unique(tied)),
      "lexsort"              -> (() => np.lexsort(y, tied)),
      "searchsorted"         -> (() => np.searchsorted(ordered, y)),
      "sum"                  -> (() => np.sum(x)),
      "mean"                 -> (() => np.mean(x)),
      "var"                  -> (() => np.`var`(x)),
      "std"                  -> (() => np.std(x)),
      "nansum"               -> (() => np.nansum(x)),
      "max"                  -> (() => np.max(x)),
      "min"                  -> (() => np.min(x)),
      "argmax"               -> (() => np.argmax(x)),
      "median"               -> (() => np.median(x)),
      "percentile"           -> (() => np.percentile(x, 37.5)),
      "cumsum"               -> (() => np.cumsum(x)),
      "maximum_accumulate"   -> (() => np.maximum_accumulate(x)),
      "add_reduceat"         -> (() => np.add_reduceat(x, starts)),
      "diff"                 -> (() => np.diff(x)),
      "clip"                 -> (() => np.clip(x, -1.0, 1.0)),
      "where"                -> (() => np.where(mask, x, y)),
      "nonzero"              -> (() => np.nonzero(mask)),
      "compress"             -> (() => np.compress(mask, x)),
      "count_nonzero"        -> (() => np.count_nonzero(mask)),
      "take"                 -> (() => np.take(x, places)),
      "roll"                 -> (() => np.roll(x, 7)),
      "concatenate"          -> (() => np.concatenate(x, y)),
      "exp"                  -> (() => np.exp(x)),
      "log"                  -> (() => np.log(pos)),
      "log1p"                -> (() => np.log1p(pos)),
      "expm1"                -> (() => np.expm1(x)),
      "sqrt"                 -> (() => np.sqrt(pos)),
      "abs"                  -> (() => np.abs(x)),
      "square"               -> (() => np.square(x)),
      "sign"                 -> (() => np.sign(x)),
      "isfinite"             -> (() => np.isfinite(x)),
      "isnan"                -> (() => np.isnan(x)),
      "nan_to_num"           -> (() => np.nan_to_num(x)),
      "maximum"              -> (() => np.maximum(x, y)),
      "interp"               -> (() => np.interp(y, ordered, x)),
      "rankdata"             -> (() => np.rankdata(tied)),
      "corrcoef"             -> (() => np.corrcoef(x, y)),
      "spearmanr"            -> (() => np.spearmanr(x, y)),
      "median_abs_deviation" -> (() => np.median_abs_deviation(x)),
      "max_drawdown"         -> (() => np.max_drawdown(x)),
      "fsum"                 -> (() => np.fsum(x)),
      "packbits"             -> (() => np.packbits(mask)),
      "unpackbits"           -> (() => np.unpackbits(packed)),
      "bitwise_count"        -> (() => np.bitwise_count(words)),
      "linspace"             -> (() => np.linspace(0.0, 1.0, n)),
      "astype"               -> (() => np.astype[Float](x)),
      "expanding_median"     -> (() => np.expanding_median(x, 1)),
      "rolling_median"       -> (() => np.rolling_median(x, window, window / 2)),
    )

  /** The rows whose label contains `only`, measured in this JVM, each printed as it finishes. */
  def scalaRows(only: String): Vector[(String, Double)] =
    for
      (n, tag)   <- Vector(Small -> "1k", Large -> "1m")
      (name, op) <- operations(n)
      if s"np.$name/$tag".contains(only)
    yield
      val label = s"np.$name/$tag"
      val ms    = minMs(n == Small)(op)
      println(f"  [Scala] $label%-28s $ms%12.6f ms/call")
      label -> ms

  /** A row a contract holds to a looser bound: `port` may take up to `bound` times NumPy's time. */
  case class Allowance(label: String, port: String, bound: Double, reason: String)

  val AllowancesFile = "py/bench_np_allowances.tsv"

  def allowances(root: String): Vector[Allowance] =
    val file = Paths.get(s"$root/$AllowancesFile")
    if !file.toFile.isFile then Vector.empty
    else
      file.lines.toVector.map(_.trim).filter(l => l.nonEmpty && !l.startsWith("#")).map(_.split("\t").toList).collect:
        case label :: port :: bound :: reason :: Nil => Allowance(label, port, bound.toDouble, reason)

  /** How one port's row stands against NumPy; `ratio` is the port's time over NumPy's. */
  enum Standing:
    case Met, Slow, Allowed, AllowanceUnused

  case class Verdict(label: String, port: String, ratio: Double, standing: Standing, allowance: Option[Allowance])

  def verdicts(port: String, ms: Map[String, Double], numpy: Map[String, Double], limit: Double,
      allowed: Vector[Allowance]): Vector[Verdict] =
    for
      label <- labels
      own   <- ms.get(label)
      base  <- numpy.get(label)
      if own > 0.0 && base > 0.0
    yield
      val ratio     = own / base
      val allowance = allowed.find(a => a.label == label && a.port == port)
      val standing = allowance match
        case Some(_) if ratio <= limit            => Standing.AllowanceUnused
        case Some(a) if ratio <= a.bound          => Standing.Allowed
        case _ if ratio <= limit                  => Standing.Met
        case _                                    => Standing.Slow
      Verdict(label, port, ratio, standing, allowance)

  def usage(m: String = ""): Nothing = showUsage(m, "",
    "-check            ; exit 1 when a row is slower than NumPy beyond the tolerance",
    "-tolerance <pct>  ; slack for timing noise, in percent (default 10)",
    "-rows <text>      ; only the rows whose label contains <text>",
    "-nopython         ; skip the NumPy column (no verdict)",
    "-norust           ; skip the Rust column",
    "-python <exe>     ; interpreter to use (default: first on PATH with a working numpy)",
    "",
    "Build the Rust half first (runNpBench.sh does):",
    "  cargo build --release --bin bench_np",
  )

  def main(args: Array[String]): Unit =
    var check     = false
    var tolerance = 10.0
    var only      = ""
    var runPython = true
    var runRust   = true
    var pyOverride: Option[String] = None
    eachArg(args.toSeq, usage) {
      case "-check"     => check = true
      case "-tolerance" => tolerance = consumeNext.toDouble
      case "-rows"      => only = consumeNext
      case "-nopython"  => runPython = false
      case "-norust"    => runRust = false
      case "-python"    => pyOverride = Some(consumeNext)
      case a            => usage(s"unrecognized arg [$a]")
    }
    val root   = sys.props.getOrElse("user.dir", ".")
    val filter = if only.isEmpty then Seq.empty else Seq(only)

    println("── Scala ──")
    val scala = scalaRows(only).toMap

    val numpy: Option[BenchRunner.Result] =
      if !runPython then None
      else BenchRunner.findPython(pyOverride) match
        case None =>
          println("\n(no python with a working numpy found; no verdict)")
          None
        case Some(exe) =>
          println(s"\n── NumPy  [${BenchRunner.pythonLabel(exe)}] ──")
          Some(BenchRunner.parse(BenchRunner.capture(Seq(exe, s"$root/py/bench_np.py") ++ filter)))

    val rust: Option[BenchRunner.Result] =
      val exe = BenchRunner.rustExe(root, "bench_np")
      if !runRust then None
      else if !java.io.File(exe).isFile then
        println("\n(no Rust bench_np binary; see -h)")
        None
      else
        println("\n── Rust ──")
        if BenchRunner.staleAgainstSources(root, exe) then println("  WARNING: binary is older than rust/src")
        Some(BenchRunner.parse(BenchRunner.capture(Seq(exe) ++ filter)))

    val shown = labels.filter(_.contains(only))
    def ratio(base: Option[Double], own: Option[Double]): String =
      (for b <- base; o <- own yield BenchRunner.ratioCell(b, o)).getOrElse("—")
    def cell(o: Option[Double]): String = o.map(v => f"$v%.6f").getOrElse("—")
    println("\n## np rows, ms/call (lower is better)\n")
    BenchRunner.table(
      Vector("Row", "NumPy", "Scala", "Rust", "Scala vs NumPy", "Rust vs NumPy"),
      shown.map: label =>
        val p = numpy.flatMap(_.ms.get(label)); val s = scala.get(label); val r = rust.flatMap(_.ms.get(label))
        Vector(s"`$label`", cell(p), cell(s), cell(r), ratio(p, s), ratio(p, r)),
    )
    println()
    println(s"- **Scala**: jvm=${System.getProperty("java.version")} small=$Small large=$Large")
    numpy.foreach(r => println(s"- **NumPy**: ${r.config}"))
    rust.foreach(r => println(s"- **Rust**: ${r.config}"))

    numpy.foreach: base =>
      val limit   = 1.0 + tolerance / 100.0
      val allowed = allowances(root)
      val all = verdicts("Scala", scala, base.ms, limit, allowed) ++
        rust.toVector.flatMap(r => verdicts("Rust", r.ms, base.ms, limit, allowed))
      def of(standing: Standing): Vector[Verdict] = all.filter(_.standing == standing).sortBy(-_.ratio)
      val slow = of(Standing.Slow)
      println(f"\n## Verdict (a row may take up to $limit%.2f× NumPy's time)\n")
      for port <- Vector("Scala", "Rust") do
        val mine = all.filter(_.port == port)
        if mine.nonEmpty then
          println(s"- $port: ${mine.count(_.standing == Standing.Slow)} of ${mine.length} rows slower than NumPy, " +
            s"${mine.count(_.standing == Standing.Allowed)} within an allowance")
      if slow.nonEmpty then
        println("\nSlower than NumPy:\n")
        slow.foreach(v => println(f"- ${v.port}%-5s `${v.label}` ${v.ratio}%.2f×"))
      of(Standing.Allowed).foreach: v =>
        val a = v.allowance.get
        println(f"- allowed: ${v.port} `${v.label}` ${v.ratio}%.2f× (bound ${a.bound}%.2f×: ${a.reason})")
      of(Standing.AllowanceUnused).foreach: v =>
        println(f"- allowance no longer needed: ${v.port} `${v.label}` ${v.ratio}%.2f×")
      if check && slow.nonEmpty then sys.exit(1)
