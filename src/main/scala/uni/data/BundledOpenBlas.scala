package uni.data

import org.bytedeco.javacpp.Loader
import org.bytedeco.openblas.global.openblas
import scala.jdk.CollectionConverters.*

/** Bytedeco's bundled OpenBLAS on Windows, its thread count held to the CPUs the process may use.
 *
 *  OpenBLAS sizes its thread pool when it loads: from `OPENBLAS_NUM_THREADS`, `GOTO_NUM_THREADS` or
 *  `OMP_NUM_THREADS`, the first that holds a positive count, else from the processors it counts. On Linux it counts
 *  those of the process's affinity; on Windows every processor of the machine, so a process confined to 8 of 24 CPUs
 *  runs 24 threads on 8, and LAPACK, which synchronises them often, slows 25-fold (`dgesdd` on 300 x 300: 260 ms
 *  against 10 ms at 8 threads).
 *
 *  Bytedeco holds two copies of OpenBLAS on Windows: `libopenblas_nolapack.dll`, made for `jniopenblas_nolapack`,
 *  and `libopenblas.dll`, which `jniopenblas`, and so every `uni` call, uses. Its `blas_set_num_threads` sets the
 *  count in whichever exports `openblas_set_num_threads` first in load order, ordinarily the copy no call uses. So
 *  when the count must change, `libopenblas.dll` is loaded alone first, and the count is set only when the setter
 *  found after the full load is the one it exported while it was the only OpenBLAS in the process.
 */
private[data] object BundledOpenBlas:
  private val Setter          = "openblas_set_num_threads"
  private val ThreadVariables = Seq("OPENBLAS_NUM_THREADS", "GOTO_NUM_THREADS", "OMP_NUM_THREADS")
  private val LeadingInteger  = """\s*([+-]?\d+)""".r
  private val ProcessorCountFlag = "-XX:ActiveProcessorCount="

  /** What [[ready]] did to the thread count. */
  enum Outcome:
    /** Not Windows: nothing is done, and OpenBLAS loads at its first call. */
    case Elsewhere
    /** OpenBLAS's own count stands: a thread variable sets it, `-XX:ActiveProcessorCount` is given, or the process
     *  may use every CPU. */
    case Kept
    /** Held to `threads`, the CPUs the process may use. */
    case Held(threads: Int)
    /** Should be `threads`, but an OpenBLAS was already loaded, so the copy `uni` calls could not be told apart. */
    case Missed(threads: Int)

  /** True when OpenBLAS takes a thread count from `value`: C's `atoi` of it, OpenBLAS's reading, is positive. */
  def countsThreads(value: String): Boolean =
    LeadingInteger.findPrefixMatchOf(value).exists(m => BigInt(m.group(1)) > 0)

  /** The thread count OpenBLAS is given on Windows, when it differs from its own: `available` (the CPUs of the
   *  process's affinity) when fewer than the machine's `total` and no thread variable in `env` sets a count. With
   *  `-XX:ActiveProcessorCount` among `jvmArgs` the JVM's count is that flag's, not the affinity's, and OpenBLAS's
   *  own count stands. */
  def threadCap(env: Map[String, String], jvmArgs: Seq[String], available: Int, total: Int): Option[Int] =
    val variableSets = ThreadVariables.exists(v => env.get(v).exists(countsThreads))
    val countForced  = jvmArgs.exists(_.startsWith(ProcessorCountFlag))
    Option.when(!variableSets && !countForced && available >= 1 && available < total)(available)

  /** The JVM's arguments, those of `JAVA_TOOL_OPTIONS` included; empty when they cannot be read. */
  private def jvmArguments: Seq[String] =
    try java.lang.management.ManagementFactory.getRuntimeMXBean.getInputArguments.asScala.toSeq
    catch case scala.util.control.NonFatal(_) => Seq.empty

  /** Loads the bundled OpenBLAS on Windows and applies [[threadCap]]; elsewhere does nothing. */
  lazy val outcome: Outcome =
    if !System.getProperty("os.name", "").toLowerCase.startsWith("windows") then Outcome.Elsewhere
    else
      val result = threadCap(sys.env, jvmArguments, Runtime.getRuntime.availableProcessors, Loader.totalProcessors) match
        case None =>
          Loader.load(classOf[openblas])
          Outcome.Kept
        case Some(threads) => loadHeld(threads)
      if Mat.blasVerbose then System.err.print(s"[uni] bundled OpenBLAS on Windows: $result\n")
      result

  /** Runs before the first call into the bundled OpenBLAS. */
  def ready(): Unit =
    val _ = outcome

  private def loadHeld(threads: Int): Outcome =
    val setter =
      if Loader.addressof(Setter) != null then None
      else loadServingCopy().flatMap(_ => Option(Loader.addressof(Setter)))
    Loader.load(classOf[openblas])
    if setter.exists(s => Option(Loader.addressof(Setter)).exists(_.address == s.address)) then
      org.bytedeco.openblas.presets.openblas_nolapack.blas_set_num_threads(threads)
      Outcome.Held(threads)
    else Outcome.Missed(threads)

  /** Loads `libopenblas.dll`, the copy `jniopenblas` links, through its own preload entry; its path, or None. */
  private def loadServingCopy(): Option[String] =
    val cls   = classOf[openblas]
    val props = Loader.loadProperties(cls, Loader.loadProperties(), true)
    props.get("platform.preload").asScala.find(_.split('#').distinct.sameElements(Seq("libopenblas"))).flatMap: entry =>
      try Option(Loader.loadLibrary(cls, Loader.findLibrary(cls, props, entry), entry))
      catch
        case _: UnsatisfiedLinkError       => None
        case scala.util.control.NonFatal(_) => None
