package uni.apps

import uni.*
import uni.data.*

/**
 * The `np` benchmark and its standard: every function of `uni.data.np` that has a NumPy, SciPy or
 * pandas equivalent is at least as fast as that equivalent, in Scala and in Rust, and so are `Mat`'s
 * `sum` and `std` on a matrix, its transpose and its row- and column-range slices (the `mat.` rows), and
 * `np.linalg.lstsq` at three shapes (the `lstsq` rows).
 *
 * {{{
 *   ./runNpBench.sh -check              # builds the Rust half, measures all three, exits 1 on a slow row
 *   sbt "runMain uni.apps.NpBench"      # against whatever Rust binary exists
 * }}}
 *
 * The three halves (`py/bench_np.py`, `rust/src/bin/bench_np.rs`, this object) time the same calls
 * on the same inputs and are joined on the row label. Each function is timed at two sizes: `/1k`
 * (the minimum over `Batches` batches of `Calls` calls, divided by `Calls`) and `/1m` (the minimum
 * over `Iters` single calls), the minimum taken over at least `TimedMs` of rounds, after at least
 * `Warmup` rounds and `WarmupMs` of them: a row that streams its input from the shared L3 cache takes
 * up to 1.5x as long until that path has been busy for a few hundred milliseconds. The `mat.` rows
 * reduce a 30x33 matrix at `/1k` and a 1000x1000 one at `/1m`, holding the first elements of the flat
 * rows' input. A `lstsq` row is labelled by its shape and timed as `/1k` is when `a` holds at most `Small`
 * elements, else as `/1m`. Sizes, counts and times must match across the halves.
 *
 * On a machine that mixes core classes this process first confines itself, through `py/bench_np.py
 * --pin`, to the fastest class, and the NumPy and Rust halves it starts inherit that (the Rust half
 * with a thread pool of that many cores, as the JVM sizes its own): a row timed on an efficiency core
 * takes up to twice as long. `-nopin` leaves the process as it was started.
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
  val TimedMs  = 200.0
  val WarmupCalls = 30000

  /** The functions benchmarked, in display order. */
  val names: Vector[String] = Vector(
    "sort", "argsort", "unique", "lexsort", "searchsorted", "sum", "mean", "var", "std", "nansum", "nanvar", "nanstd", "max",
    "min",
    "argmax", "median", "percentile", "cumsum", "maximum_accumulate", "add_reduceat", "diff", "clip", "where",
    "nonzero", "compress", "count_nonzero", "take", "roll", "concatenate", "exp", "log", "log1p", "expm1", "sqrt",
    "abs", "square", "sign", "isfinite", "isnan", "nan_to_num", "maximum", "interp", "rankdata", "corrcoef",
    "spearmanr", "median_abs_deviation", "max_drawdown", "fsum", "packbits", "unpackbits", "bitwise_count",
    "linspace", "astype", "expanding_median", "rolling_median",
  )

  /** The `Mat` reductions benchmarked, in display order: on the matrix, its transpose (`T`), its rows from 1 on
   *  (`rows1`) and its columns from 1 on (`cols1`). */
  val matNames: Vector[String] = Vector("sum", "T.sum", "rows1.sum", "cols1.sum", "std", "T.std", "cols1.std")

  /** The shapes (rows, columns of `a`) of the `np.linalg.lstsq` rows, each with `LstsqRhs` right-hand sides. */
  val lstsqShapes: Vector[(Int, Int)] = Vector((200, 5), (2000, 20), (300, 300))
  val LstsqRhs = 2

  /** Row labels in display order: every function at the small size, then at the large, then the `lstsq` rows. */
  val labels: Vector[String] =
    (for tag <- Vector("1k", "1m"); name <- names.map(n => s"np.$n") ++ matNames.map(n => s"mat.$n") yield s"$name/$tag") ++
      lstsqShapes.map((m, n) => s"np.linalg.lstsq/${m}x$n")

  /** Rows and columns of the matrix the `mat.` rows reduce at each size. */
  def matShape(n: Int): (Int, Int) = if n == Small then (30, 33) else (1000, 1000)

  /** Minimum wall time of one call, in ms, over at least `TimedMs` of rounds, after the warm-up rounds, at least
   *  `WarmupMs` of calls and, at the small size, `WarmupCalls` of them: the JIT optimizes a method by how often it
   *  has run. */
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
    @annotation.tailrec
    def timed(rounds: Int, spent: Double, best: Double): Double =
      if rounds >= (if small then Batches else Iters) && spent >= TimedMs then best
      else
        val ms = round()
        timed(rounds + 1, spent + ms * calls, math.min(best, ms))
    warm(0, 0.0)
    timed(0, 0.0, Double.PositiveInfinity)

  /** The operations of one size, on inputs drawn and derived as the other two halves do, each keyed by its label
   *  without the size. */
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
      "nanvar"               -> (() => np.nanvar(x)),
      "nanstd"               -> (() => np.nanstd(x)),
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
    ).map((name, op) => s"np.$name" -> op) ++ matOperations(x, n)

  /** The `Mat` reductions of one size, on a matrix holding the first elements of `x` and on views of it, each view
   *  built once, outside the timed call. */
  private def matOperations(x: Array[Double], n: Int): Vector[(String, () => Any)] =
    val (r, c) = matShape(n)
    val m      = Mat.create(x.take(r * c), r, c)
    val t      = m.T
    val rows1  = m.slice(1 until r, 0 until c)
    val cols1  = m.slice(0 until r, 1 until c)
    Vector[(String, () => Any)](
      "sum"       -> (() => m.sum),
      "T.sum"     -> (() => t.sum),
      "rows1.sum" -> (() => rows1.sum),
      "cols1.sum" -> (() => cols1.sum),
      "std"       -> (() => m.std),
      "T.std"     -> (() => t.std),
      "cols1.std" -> (() => cols1.std),
    ).map((name, op) => s"mat.$name" -> op)

  /** `np.linalg.lstsq` at each of `lstsqShapes`, on a standard-normal `a` and the `LstsqRhs` right-hand sides drawn
   *  after it, each with whether it is timed as the small size is (`a` holds at most `Small` elements). */
  private def lstsqOperations: Vector[(String, Boolean, () => Any)] =
    lstsqShapes.map: (m, n) =>
      val rng = NumPyRNG.defaultRng(42)
      val a   = Mat.create(rng.randn(m * n), m, n)
      val b   = Mat.create(rng.randn(m * LstsqRhs), m, LstsqRhs)
      (s"np.linalg.lstsq/${m}x$n", m * n <= Small, () => np.linalg.lstsq(a, b))

  /** One row measured and printed. */
  private def timedRow(label: String, small: Boolean, op: () => Any): (String, Double) =
    val ms = minMs(small)(op)
    println(f"  [Scala] $label%-28s $ms%12.6f ms/call")
    label -> ms

  /** The rows whose label contains `only`, measured in this JVM, each printed as it finishes. */
  def scalaRows(only: String): Vector[(String, Double)] =
    val sized =
      for
        (n, tag)   <- Vector(Small -> "1k", Large -> "1m")
        (name, op) <- operations(n)
        if s"$name/$tag".contains(only)
      yield timedRow(s"$name/$tag", n == Small, op)
    sized ++ lstsqOperations.filter(_._1.contains(only)).map((label, small, op) => timedRow(label, small, op))

  /** The CPUs this process runs on after `py/bench_np.py --pin`, of the CPUs it was started on. */
  case class Cores(count: Int, of: Int):
    def pinned: Boolean = count < of
    override def toString: String = if pinned then s"$count of $of, the fastest class" else s"all $of"

  private val CoresLine = """\s*cores: (\d+) of (\d+).*""".r

  /** Confines this process, and the processes it starts from then on, to the fastest core class it may run on. */
  def pin(python: String, root: String): Option[Cores] =
    BenchRunner.capture(Seq(python, s"$root/py/bench_np.py", "--pin", ProcessHandle.current.pid.toString))
      .collectFirst { case CoresLine(n, of) => Cores(n.toInt, of.toInt) }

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
    "-nopin            ; time on every core class (default: the fastest class, where the machine mixes them)",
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
    var pinCores  = true
    var pyOverride: Option[String] = None
    eachArg(args.toSeq, usage) {
      case "-check"     => check = true
      case "-tolerance" => tolerance = consumeNext.toDouble
      case "-rows"      => only = consumeNext
      case "-nopython"  => runPython = false
      case "-norust"    => runRust = false
      case "-nopin"     => pinCores = false
      case "-python"    => pyOverride = Some(consumeNext)
      case a            => usage(s"unrecognized arg [$a]")
    }
    val root   = sys.props.getOrElse("user.dir", ".")
    val filter = if only.isEmpty then Seq.empty else Seq(only)
    val python = if runPython || pinCores then BenchRunner.findPython(pyOverride) else None
    val cores  = if pinCores then python.flatMap(pin(_, root)) else None

    println("── Scala ──")
    val scala = scalaRows(only).toMap

    val numpy: Option[BenchRunner.Result] =
      if !runPython then None
      else python match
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
        val pool = cores.filter(c => c.pinned && !sys.env.contains("RAYON_NUM_THREADS"))
          .map(c => "RAYON_NUM_THREADS" -> c.count.toString)
        Some(BenchRunner.parse(BenchRunner.capture(Seq(exe) ++ filter, pool.toSeq*)))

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
    println(s"- **Cores**: ${cores.fold("as started")(_.toString)}")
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
