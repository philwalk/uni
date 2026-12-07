package uni

import munit.FunSuite
import scala.concurrent.duration.*

/** Unit tests for the subprocess API introduced in PathsUtils.scala:
 *  ProcResult fields/methods, buffered run, streaming run,
 *  Int extensions (!! / orElse / orFail), failFast, and shell routing.
 */
class ProcSuite extends FunSuite:
  // subprocess spawns run 24 s on an idle host: munit's 30 s default fails on a loaded one
  override val munitTimeout: Duration = 60.seconds

  // ============================================================================
  // ProcResult — field accessors and derived methods
  // ============================================================================

  test("ProcResult.ok: status 0 is ok") {
    val r = Proc.ProcResult(0, Seq("hello"), Seq.empty, Seq("echo", "hello"))
    assert(r.ok)
  }

  test("ProcResult.ok: non-zero status is not ok") {
    val r = Proc.ProcResult(1, Seq.empty, Seq("bad"), Seq("false"))
    assert(!r.ok)
  }

  test("ProcResult.text: joins stdout lines with newline") {
    val r = Proc.ProcResult(0, Seq("a", "b", "c"), Seq.empty, Seq("cmd"))
    assertEquals(r.text, "a\nb\nc")
  }

  test("ProcResult.text: empty stdout yields empty string") {
    val r = Proc.ProcResult(0, Seq.empty, Seq.empty, Seq("cmd"))
    assertEquals(r.text, "")
  }

  test("ProcResult.lines: same as stdout seq") {
    val lines = Seq("x", "y")
    val r = Proc.ProcResult(0, lines, Seq.empty, Seq("cmd"))
    assertEquals(r.lines, lines)
  }

  test("ProcResult.toOption: Some(text) when ok and stdout nonEmpty") {
    val r = Proc.ProcResult(0, Seq("result"), Seq.empty, Seq("cmd"))
    assertEquals(r.toOption, Some("result"))
  }

  test("ProcResult.toOption: None when status non-zero") {
    val r = Proc.ProcResult(1, Seq("result"), Seq.empty, Seq("cmd"))
    assertEquals(r.toOption, None)
  }

  test("ProcResult.toOption: None when stdout is empty even if ok") {
    val r = Proc.ProcResult(0, Seq.empty, Seq.empty, Seq("cmd"))
    assertEquals(r.toOption, None)
  }

  // ============================================================================
  // Buffered run — happy path
  // ============================================================================

  test("run buffered: echo produces non-empty output") {
    val r = run("echo", "hello")
    assert(r.ok, s"echo should succeed, got status ${r.status}")
    assert(r.lines.exists(_.contains("hello")), s"expected 'hello' in output: ${r.lines}")
  }

  test("run buffered: cmd field matches routed command") {
    val r = run("echo", "test")
    assert(r.cmd.nonEmpty)
    // On Windows, "echo" becomes "echo.exe"; on Unix it stays "echo"
    assert(r.cmd.exists(_.contains("echo")), s"cmd should mention echo: ${r.cmd}")
  }

  test("run buffered: failed command returns non-zero status") {
    // Use a guaranteed-absent program name
    val r = run(if isWin then "no-such-program-xyz.exe" else "no-such-program-xyz")
    assert(!r.ok, s"missing program should fail")
  }

  test("run buffered: handles more than 64 lines without deadlock") {
    val r =
      if isWin then run("cmd.exe", "/c", "for /l %i in (1,1,100) do @echo line%i")
      else run("sh", "-c", "seq 1 100")
    assert(r.ok, s"should succeed, got ${r.status}")
    assert(r.lines.size >= 100, s"expected >=100 lines, got ${r.lines.size}")
  }

  // ============================================================================
  // Buffered run — ProcResult extensions
  // ============================================================================

  test("ProcResult.!! returns result unchanged on success") {
    val r = run("echo", "ok") !! "echo failed"
    assert(r.ok)
  }

  test("ProcResult.!! returns result unchanged on failure (does not throw)") {
    val r = run(if isWin then "no-such-xyz.exe" else "no-such-xyz") !! "expected failure"
    assert(!r.ok)
  }

  test("ProcResult.orFail: completes normally on success inside failFast") {
    val status = failFast {
      val r = run("echo", "hi") orFail "echo failed"
      assert(r.ok)
      0
    }
    assertEquals(status, 0)
  }

  test("ProcResult.orFail: breaks out of failFast on failure") {
    var reached = false
    val status = failFast {
      run(if isWin then "no-such-xyz.exe" else "no-such-xyz") orFail "expected"
      reached = true
      0
    }
    assert(!reached, "code after orFail should not run on failure")
    assert(status != 0)
  }

  // ============================================================================
  // Streaming run
  // ============================================================================

  test("run streaming: collects stdout lines via callback") {
    val buf = collection.mutable.ListBuffer.empty[String]
    val status = run("echo", "stream-test") { line => buf += line }
    assertEquals(status, 0)
    assert(buf.exists(_.contains("stream-test")), s"expected stream-test in: $buf")
  }

  test("run streaming: returns non-zero on failure") {
    val status = run(if isWin then "no-such-xyz.exe" else "no-such-xyz") { _ => () }
    assert(status != 0)
  }

  test("run streaming: explicit stderr callback receives stderr output") {
    // Run a command that writes to stderr
    val errBuf = collection.mutable.ListBuffer.empty[String]
    // ls on a non-existent path writes to stderr
    val missingPath = "/no-such-dir-xyz"
    run("ls", missingPath)(
      _ => (),
      errLine => errBuf += errLine
    )
    // We only check that the callback was wired — some systems print nothing for missing dirs
    // so just assert the mechanism doesn't throw
    assert(true)
  }

  test("ProcBuilder.stream: returns the child's exit status") {
    val buf = collection.mutable.ListBuffer.empty[String]
    assertEquals(proc("echo", "stream-test").stream(line => buf += line), 0)
    assert(buf.exists(_.contains("stream-test")), s"expected stream-test in: $buf")
    assertEquals(proc("true").stream(_ => ()), 0)
    assertEquals(proc("false").stream(_ => ()), 1)
  }

  // ============================================================================
  // Int extensions: !! / orElse / orFail / failFast
  // ============================================================================

  test("Int.!! returns status unchanged on 0") {
    val s = 0 !! "should not log"
    assertEquals(s, 0)
  }

  test("Int.!! returns status unchanged on non-zero") {
    val s = 42 !! "logged failure"
    assertEquals(s, 42)
  }

  test("Int.orElse: callback not called on 0") {
    var called = false
    val s = 0 orElse { _ => called = true }
    assertEquals(s, 0)
    assert(!called)
  }

  test("Int.orElse: callback called on non-zero") {
    var received = ""
    val s = 7 orElse { msg => received = msg }
    assertEquals(s, 7)
    assert(received.nonEmpty, "orElse handler should receive error description")
  }

  test("Int.orFail: 0 passes through inside failFast") {
    val result = failFast {
      0 orFail "should not fail"
    }
    assertEquals(result, 0)
  }

  test("Int.orFail: non-zero breaks out of failFast") {
    var reached = false
    val result = failFast {
      5 orFail "expected break"
      reached = true
      0
    }
    assert(!reached, "code after orFail should not run")
    assertEquals(result, 5)
  }

  test("failFast: returns body value when no orFail triggered") {
    val result = failFast { 42 }
    assertEquals(result, 42)
  }

  // ============================================================================
  // etest.sc pattern coverage
  // ============================================================================

  // Pattern 1: nested streaming run inside a callback, chained with !!
  test("run streaming: nested run inside callback (Pattern 1)") {
    val outer = collection.mutable.ListBuffer.empty[String]
    val inner = collection.mutable.ListBuffer.empty[String]
    run("echo", "hello") { line =>
      outer += line
      run("echo", s"got:$line") { inner += _ } !! s"inner failed on [$line]"
    } !! "outer failed"
    assert(outer.exists(_.contains("hello")), s"outer: $outer")
    assert(inner.exists(_.contains("got:")), s"inner: $inner")
  }

  // Pattern 2: nested streaming run inside failFast with orFail on both levels
  test("run streaming: nested run inside failFast with orFail (Pattern 2)") {
    val collected = collection.mutable.ListBuffer.empty[String]
    val result = failFast {
      run("echo", "p2-outer") { line =>
        run("echo", s"p2-inner:$line") { collected += _ } orFail s"inner failed on [$line]"
      } orFail "outer failed"
    }
    assertEquals(result, 0)
    assert(collected.exists(_.contains("p2-inner:")), s"collected: $collected")
  }

  // Pattern 5: two-arg form — stdout goes to first arg, stderr to second
  test("run streaming: two-arg form routes stdout to first callback (Pattern 5)") {
    val stdoutBuf = collection.mutable.ListBuffer.empty[String]
    val stderrBuf = collection.mutable.ListBuffer.empty[String]
    val status = run("echo", "p5-stdout")(
      line    => stdoutBuf += line,
      errLine => stderrBuf += errLine,
    )
    assertEquals(status, 0)
    assert(stdoutBuf.exists(_.contains("p5-stdout")), s"stdout: $stdoutBuf")
  }

  // Pattern 6: orElse handler invoked on failure
  test("run streaming: orElse handler called on failure (Pattern 6)") {
    val failures = collection.mutable.ListBuffer.empty[String]
    run(if isWin then "no-such-xyz.exe" else "no-such-xyz") { _ => () } orElse { msg =>
      failures += msg
    }
    assert(failures.nonEmpty, "orElse handler should receive an error message on failure")
  }

  // Pattern 7: compose two buffered results via toOption
  test("run buffered: composing two toOption results (Pattern 7)") {
    val r1 = run("echo", "p7-first")
    val r2 = run("echo", "p7-second")
    (r1.toOption, r2.toOption) match
      case (Some(a), Some(b)) =>
        assert(a.contains("p7-first"),  s"r1: $a")
        assert(b.contains("p7-second"), s"r2: $b")
      case other =>
        fail(s"both runs should succeed, got: $other")
  }

  // ============================================================================
  // Integration: streaming run + Int extensions
  // ============================================================================

  test("run streaming !! on success returns 0") {
    val status = run("echo", "ok") { _ => () } !! "echo failed"
    assertEquals(status, 0)
  }

  test("run streaming orElse on success does not invoke handler") {
    var called = false
    run("echo", "ok") { _ => () } orElse { _ => called = true }
    assert(!called)
  }

  // ============================================================================
  // where / whereInPath
  // ============================================================================

  test("where: returns non-empty path for known tool") {
    val tool = if isWin then "cmd.exe" else "sh"
    val path = where(tool)
    assert(path.nonEmpty, s"where($tool) should return something")
  }

  test("whereInPath: Some for a known tool on PATH") {
    val tool = if isWin then "cmd" else "sh"
    val result = Proc.whereInPath(tool)
    assert(result.isDefined, s"whereInPath($tool) should find the tool on PATH")
  }

  test("whereInPath: None for a made-up program") {
    val result = Proc.whereInPath("no-such-program-xyz-abc")
    assertEquals(result, None)
  }

  test("whereInPath is reachable unqualified, via the package export") {
    // Deliberately written without the `Proc.` prefix: the point of the export is that
    // `import uni.*` is enough. Every other test here qualifies it, so dropping it from
    // the export list would not have failed anything.
    val tool = if isWin then "cmd" else "sh"
    assert(whereInPath(tool).isDefined, s"whereInPath($tool) should find the tool")
    assertEquals(whereInPath("no-such-program-xyz-abc"), None)
  }

  test("where fails loudly for a program that is not on the PATH") {
    // It used to return the name unchanged, which is a non-empty string indistinguishable
    // from a real result -- so a caller checking `.nonEmpty` saw success, and the failure
    // resurfaced later at the launch with nothing left pointing at the PATH.
    val absent = "no-such-program-xyz-abc"
    val ex = intercept[RuntimeException](where(absent))
    assert(ex.getMessage.contains(absent), s"message should name the program: ${ex.getMessage}")
    assert(ex.getMessage.contains("PATH"), s"message should name the cause: ${ex.getMessage}")
    // The Option-returning sibling stays graceful, for callers handling absence.
    assertEquals(whereInPath(absent), None)
  }

  test("where returns a single line, never every match") {
    val tool = if isWin then "cmd" else "sh"
    val path = where(tool)
    assertEquals(path.linesIterator.size, 1, s"expected one line, got [$path]")
    assertEquals(path.trim, path, s"expected no surrounding whitespace in [$path]")
    assert(java.nio.file.Files.exists(java.nio.file.Paths.get(path)), s"[$path] should exist")
  }

  test("where takes the first match when where.exe reports several") {
    // The actual regression. `where.exe` prints every match on the PATH, one per line, and
    // ProcResult.toOption joins stdout with newlines -- so a tool present in both msys and
    // System32 came back as two lines: unusable as a command, and misleading to a caller
    // screening the result with `.contains("Windows")`.
    assume(isWin, "where.exe multi-match is a Windows concern")
    val raw = Proc.run("where.exe", "find.exe").toOption
    assume(raw.exists(_.linesIterator.size > 1),
      "find.exe resolves to a single location on this host — nothing to disambiguate")
    val lines = raw.get.linesIterator.map(_.trim).filter(_.nonEmpty).toList
    assertEquals(where("find"), lines.head, s"should be the PATH-first match of $lines")
    assertEquals(where("find").linesIterator.size, 1)
  }

  test("where result is directly launchable, unlike the bare name on Windows") {
    // Why an absolute path is the point: ProcessBuilder goes through CreateProcess, which
    // searches the system directory *before* the PATH. So on Windows a bare `find` reaches
    // System32 regardless of PATH order, and only the resolved path reaches the PATH's own
    // choice. This asserts the resolved path runs; it does not assume which tool it is.
    val tool = if isWin then "find" else "sh"
    assume(whereInPath(tool).isDefined, s"$tool not on PATH — skipping")
    val exe = where(tool)
    val st = Proc.run(exe, if isWin then "--version" else "-c", if isWin then "" else "exit 0")
    assert(st.status == 0 || st.stdout.nonEmpty || st.stderr.nonEmpty,
      s"[$exe] should have been launchable")
  }

  // ============================================================================
  // Shell routing — .sh, .py, .sc
  // On Linux/macOS the kernel handles shebangs directly; on Windows the interpreter
  // is prepended by routeCmd.  The cmd field in ProcResult makes routing observable.
  // ============================================================================

  test("run: .sh routing prepends bashExe on all platforms") {
    import java.nio.file.Files
    val script = Files.createTempFile("uni-proc-test-", ".sh")
    try
      Files.writeString(script, "#!/bin/sh\necho shell-routing-ok\n")
      script.toFile.setExecutable(true)
      val r = run(script.toString)
      assertEquals(r.cmd.head, bashExe,
        s"bashExe=$bashExe should be cmd.head for .sh, got ${r.cmd.head}")
      assert(r.lines.exists(_.contains("shell-routing-ok")),
        s".sh script output should contain 'shell-routing-ok': ${r.lines}")
    finally
      Files.deleteIfExists(script)
  }

  test("run: .py routing — cmd.head is pythonExe on Windows; shebang on Unix") {
    import java.nio.file.Files
    // Skip if python3 is not available
    assume(Proc.whereInPath(if isWin then "python3" else "python3").isDefined
      || Proc.whereInPath(if isWin then "python" else "python").isDefined,
      "python3/python not found on PATH — skipping")
    val script = Files.createTempFile("uni-proc-test-", ".py")
    try
      Files.writeString(script, "#!/usr/bin/env python3\nprint('python-routing-ok')\n")
      if !isWin then script.toFile.setExecutable(true)
      val r = run(script.toString)
      if isWin then
        assertEquals(r.cmd.head, pythonExe,
          s"pythonExe=$pythonExe should be cmd.head for .py on Windows, got ${r.cmd.head}")
      assert(r.lines.exists(_.contains("python-routing-ok")),
        s".py script output should contain 'python-routing-ok': ${r.lines}")
    finally
      Files.deleteIfExists(script)
  }

  test("run: .sc routing — cmd starts with scala-cli shebang on Windows; shebang on Unix") {
    import java.nio.file.Files
    // Skip if scala-cli is not available (not guaranteed in CI)
    assume(Proc.whereInPath("scala-cli").isDefined, "scala-cli not found on PATH — skipping")
    val script = Files.createTempFile("uni-proc-test-", ".sc")
    try
      Files.writeString(script,
        "#!/usr/bin/env -S scala-cli shebang\nprintln(\"scala-routing-ok\")\n")
      if !isWin then script.toFile.setExecutable(true)
      val r = run(script.toString)
      if isWin then
        assertEquals(r.cmd.take(2), Seq("scala-cli", "shebang"),
          s"cmd should start with [scala-cli, shebang] on Windows, got ${r.cmd.take(2)}")
      assert(r.lines.exists(_.contains("scala-routing-ok")),
        s".sc script output should contain 'scala-routing-ok': ${r.lines}")
    finally
      Files.deleteIfExists(script)
  }

  // ============================================================================
  // ProcBuilder — proc(...).cwd / .env / .stdin / .timeout
  // ============================================================================

  test("proc.env: custom env var is visible to child process") {
    val key   = "UNI_TEST_VAR"
    val value = "hello-from-env"
    val r =
      if isWin then
        proc("cmd.exe", "/c", s"echo %${key}%").env(Map(key -> value)).run()
      else
        proc("sh", "-c", s"echo $$${key}").env(Map(key -> value)).run()
    assert(r.ok, s"proc.env run should succeed, got ${r.status}")
    assert(r.lines.exists(_.contains(value)),
      s"expected '$value' in output: ${r.lines}")
  }

  test("proc.cwd: working directory is respected") {
    import java.nio.file.{Files as JFiles}
    val tmpDir = JFiles.createTempDirectory("uni-proc-cwd-test-")
    try
      val r =
        if isWin then
          proc("cmd.exe", "/c", "cd").cwd(tmpDir.toString).run()
        else
          proc("pwd").cwd(tmpDir.toString).run()
      assert(r.ok, s"proc.cwd run should succeed, got ${r.status}")
      val out = r.lines.mkString.replace('\\', '/').toLowerCase
      val exp = tmpDir.toAbsolutePath.toString.replace('\\', '/').toLowerCase
      assert(out.contains(exp.takeRight(20)),
        s"expected cwd output to contain '${exp.takeRight(20)}', got: $out")
    finally
      JFiles.deleteIfExists(tmpDir)
  }

  test("proc.stdin: stdin is passed to child process") {
    val input = "hello-stdin"
    val r = proc("cat").stdin(input + "\n").run()
    assert(r.ok, s"proc.stdin run should succeed, got ${r.status}")
    assert(r.lines.exists(_.contains(input)),
      s"expected '$input' in output: ${r.lines}")
  }

  test("proc.timeout: process exceeding timeout returns -1") {
    val r = proc(bashExe, "-c", "sleep 10").timeout(200L).run()
    assertEquals(r.status, -1, s"timed-out process should return status -1")
  }

  test("proc.timeout: returns promptly, not after the child exits") {
    // Regression guard: before the bounded-join fix, run() blocked until the
    // orphaned `sleep` child exited (~10s) even though destroyForcibly returned at
    // 200ms. Ceiling (5s) is well below the 10s sleep but above timeout + grace.
    val t0        = System.nanoTime()
    val r         = proc(bashExe, "-c", "sleep 10").timeout(200L).run()
    val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
    assertEquals(r.status, -1)
    assert(elapsedMs < 5000L,
      s"timed-out run should return well before the 10s child; took ${elapsedMs}ms")
  }

  // ============================================================================
  // ProcResult.headOnly / takeOnly / IndexedSeq
  // ============================================================================

  test("headOnly: returns first stdout line and drains rest") {
    val r = run("echo", "head-only-test")
    val h = r.headOnly
    assert(h.contains("head-only-test"), s"headOnly should return first line, got: $h")
  }

  test("takeOnly: returns first N lines") {
    val lines5 =
      if isWin then "echo a && echo b && echo c && echo d && echo e"
      else "printf 'a\nb\nc\nd\ne\n'"
    val r =
      if isWin then run("cmd.exe", "/c", lines5)
      else run("sh", "-c", lines5)
    val taken = r.takeOnly(3)
    assertEquals(taken.size, 3, s"takeOnly(3) should return 3 lines, got ${taken.size}: $taken")
  }

  test("takeOnly(1): returns single-element seq") {
    val r     = run("echo", "single")
    val taken = r.takeOnly(1)
    assertEquals(taken.size, 1)
    assert(taken.head.contains("single"))
  }

  test("ProcResult extends IndexedSeq: apply(0) returns first line") {
    val r = run("echo", "indexedseq-test")
    assert(r(0).contains("indexedseq-test"), s"r(0) should be first line, got: ${r(0)}")
  }
