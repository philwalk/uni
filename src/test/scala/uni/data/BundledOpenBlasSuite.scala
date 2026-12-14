package uni.data

import munit.FunSuite
import BundledOpenBlas.{Outcome, countsThreads, threadCap}

/** The Windows thread-count rule of the bundled OpenBLAS: held to the CPUs the process may use, unless a thread
 *  variable sets the count or the process may use every CPU. */
class BundledOpenBlasSuite extends FunSuite:

  private val onWindows = sys.props("os.name").toLowerCase.startsWith("windows")

  test("a thread variable counts as OpenBLAS's atoi reads it") {
    for v <- Seq("1", "8", " 4", "+3", "4,2", "12abc", "99999999999999999999") do assert(countsThreads(v), v)
    for v <- Seq("", "0", "-2", "abc", " ", "x4") do assert(!countsThreads(v), v)
  }

  test("threadCap holds the count to the CPUs the process may use, only when fewer than the machine's") {
    assertEquals(threadCap(Map.empty, 8, 24), Some(8))
    assertEquals(threadCap(Map.empty, 1, 24), Some(1))
    assertEquals(threadCap(Map.empty, 24, 24), None)
    assertEquals(threadCap(Map.empty, 8, 0), None)
    assertEquals(threadCap(Map("PATH" -> "x"), 8, 24), Some(8))
  }

  test("threadCap leaves a count set by OPENBLAS_NUM_THREADS, GOTO_NUM_THREADS or OMP_NUM_THREADS") {
    for v <- Seq("OPENBLAS_NUM_THREADS", "GOTO_NUM_THREADS", "OMP_NUM_THREADS") do
      assertEquals(threadCap(Map(v -> "2"), 8, 24), None, v)
      assertEquals(threadCap(Map(v -> "0"), 8, 24), Some(8), v)
  }

  test("the outcome follows threadCap on Windows, and nothing is done elsewhere") {
    val expected =
      if !onWindows then Outcome.Elsewhere
      else
        val cap = threadCap(sys.env, Runtime.getRuntime.availableProcessors, org.bytedeco.javacpp.Loader.totalProcessors)
        cap.fold(Outcome.Kept)(Outcome.Held(_))
    assertEquals(BundledOpenBlas.outcome, expected)
  }
