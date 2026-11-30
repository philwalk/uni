lazy val scala3 = "3.8.4"
lazy val scalaVer = scala3

lazy val supportedScalaVersions = List(scala3)

javacOptions ++= Seq("-source", "17", "-target", "17")

maxErrors := 10

// Maven Central has no keyword field, so this description carries the discoverability.
// Set in TWO places (here and the project's own `description` below); keep them in sync.
description := "NumPy- and pandas-style matrices and linear algebra for Scala 3 and big-data scripting, with MSYS2/Cygwin-aware paths, date-time parsing, BigDecimal-compatible decimals, and a Rust port pinned to the same results"

// these 2 prevent everything in vast.apps from being recompiled if only 1 vast.apps source changed:
ThisBuild / incOptions := incOptions.value.withRecompileOnMacroDef(false)
ThisBuild / watchTriggeredMessage := Watch.clearScreenOnTrigger

//enablePlugins(ScalaNativePlugin)
//nativeLinkStubs := true
//ThisBuild / envFileName   := "dev.env" // sbt-dotenv plugin gets build environment here
ThisBuild / scalaVersion  := scalaVer

lazy val projectName = "uni"
ThisBuild / version       := "0.26.0"
ThisBuild / versionScheme := Some("semver-spec")

ThisBuild / organization         := "org.vastblue"
ThisBuild / organizationName     := "vastblue.org"
ThisBuild / organizationHomepage := Some(url("https://vastblue.org"))
ThisBuild / homepage             := Some(url(s"https://github.com/philwalk/$projectName"))
ThisBuild / licenses.withRank(KeyRanks.Invisible) := Seq("Apache-2.0" -> url("https://www.apache.org/licenses/LICENSE-2.0.txt"))

//cancelable in Global := true

ThisBuild / scmInfo := Some(
  ScmInfo(
    url(s"https://github.com/philwalk/$projectName"),
    s"scm:git@github.com:philwalk/$projectName.git"
  )
)

ThisBuild / developers.withRank(KeyRanks.Invisible) := List(
  Developer(
    id = "philwalk",
    name = "Phil Walker",
    email = "philwalk9@gmail.com",
    url = url("https://github.com/philwalk")
  )
)

// Remove all additional repository other than Maven Central from POM
ThisBuild / publishTo := {
  // For accounts created after Feb 2021 and updated after 2025:
  val nexus = "https://central.sonatype.com/"
  if (isSnapshot.value)
    Some("snapshots" at nexus + "content/repositories/snapshots")
  else
    Some("releases" at nexus + "service/local/staging/deploy/maven2")
}

ThisBuild / publishMavenStyle.withRank(KeyRanks.Invisible) := true

ThisBuild / crossScalaVersions := supportedScalaVersions

// For all Sonatype accounts created on or after February 2021
ThisBuild / sonatypeCredentialHost := "https://central.sonatype.com/"

resolvers += Resolver.mavenLocal

publishTo := sonatypePublishToBundle.value

Compile / packageBin / packageOptions +=
  Package.ManifestAttributes(java.util.jar.Attributes.Name.CLASS_PATH -> "")

Test / parallelExecution := false // PathSpec tests use modal test mode for Paths.get behavior

Test / fork := true

// Fork `run` so apps/benchmarks (e.g. Tprf3Bench) get a fresh JVM instead of the
// long-lived sbt server, whose accumulated heap/JIT state inflates allocation-heavy
// timings (measured 2026-06-10: IS Full 29-67 ms in-server vs 16 ms forked).
// Forking also makes the `javaOptions` below (Vector API) actually apply to `run`.
Compile / run / fork := true
Compile / run / connectInput := true // forward stdin to forked process
// Route forked-process output through the logger so it reaches `sbt --client`
// sessions too (plain StdoutOutput goes to the server console, not the client)
Compile / run / outputStrategy := Some(OutputStrategy.LoggedOutput(sLog.value))

// Generate MatFOps.scala (the Mat[Float] indexing facade) from MatDOps.scala by
// scoped textual substitution.  Generated-only: emitted into sourceManaged (under
// target/, gitignored) and regenerated on every compile, so it can never drift
// from the Double source of truth and never appears as a tracked change (keeping
// the release pre-flight clean-tree gate happy).  MatDOps.scala is pure indexing
// (no BLAS / math.* / bare Double literals), so blanket Double→Float / matD→matF
// substitution is safe.
Compile / sourceGenerators += Def.task {
  val src = (Compile / scalaSource).value / "uni" / "data" / "MatDOps.scala"
  val out = (Compile / sourceManaged).value / "uni" / "data" / "MatFOps.scala"
  val banner =
    "// DO NOT EDIT — generated from MatDOps.scala by the build.sbt sourceGenerator.\n" +
    "// Edit MatDOps.scala (the Double source of truth); the Float twin regenerates.\n\n"
  val generated = IO.read(src)
    .replace("MatDOps", "MatFOps")
    .replace("matD", "matF")
    .replace("Double", "Float")
  IO.write(out, banner + generated)
  Seq(out)
}.taskValue

Test / envVars ++= Map("OPENBLAS_NUM_THREADS" -> "1")

  // Enable Java Vector API (used by netlib VectorBLAS for SIMD-accelerated BLAS)
val vectorApiOpts = Seq("--add-modules=jdk.incubator.vector")

/**
 * LF, not the platform separator, as the DEFAULT line terminator.
 *
 * This changes only what gets APPENDED implicitly — `println`, `%n`, `Console.println`,
 * `PrintWriter.println`, `System.lineSeparator()`. An explicitly written `\r` still
 * reaches the output untouched, so `print("a\r\n")` and a progress-bar `\r` behave
 * exactly as before. That is the distinction that rules out a byte-level CRLF→LF filter,
 * which would rewrite intentional output too.
 *
 * It has to be a launch flag: `System.lineSeparator()` is cached at VM init, so calling
 * `System.setProperty("line.separator", "\n")` from `main` provably does nothing. And a
 * PrintStream that overrides `println` cannot catch `%n`, because Scala's
 * `Console.printf` runs `String.format` before the stream ever sees the text.
 *
 * Only reaches forked JVMs, which is why `Compile / run / fork` and `Test / fork` above
 * matter. Scripts run straight from a scala-cli shebang cannot receive it — there is no
 * way to put a literal LF in a `#!/usr/bin/env -S` line — so those rely on `uni.println`
 * and on sources not using `%n`.
 */

Test / javaOptions ++= vectorApiOpts
javaOptions ++= vectorApiOpts

// tell MUnit to be quiet (it uses the same arguments as ScalaTest)

lazy val root = (project in file(".")).
  //enablePlugins(BuildInfoPlugin, JacocoPlugin).
  enablePlugins(BuildInfoPlugin).
  settings(
//  parallelExecution  := false,
    crossScalaVersions := supportedScalaVersions,
    name               := projectName,
    description        := "NumPy- and pandas-style matrices and linear algebra for Scala 3 and big-data scripting, with MSYS2/Cygwin-aware paths, date-time parsing, BigDecimal-compatible decimals, and a Rust port pinned to the same results",
 // mainClass          := Some("vast.apps.ShowSysProps"),
    buildInfoKeys      := Seq[BuildInfoKey](name, version, scalaVersion, sbtVersion),
    buildInfoPackage   := "uni", // available as "import uni.BuildInfo"
    /* 
    // uncomment for coverage reports (also uncomment in project/plugins.sbt)
    jacocoReportSettings := JacocoReportSettings(
      title  = "uni coverage",
      formats = Seq(JacocoReportFormats.HTML, JacocoReportFormats.XML),
    ),
    */
  )

Test / testOptions += Tests.Argument(TestFrameworks.MUnit, "-q")

libraryDependencies ++= Seq(
  "dev.ludovic.netlib"       % "blas"                       % "3.2.0",
  "dev.ludovic.netlib"       % "lapack"                     % "3.2.0",
  // pinned: 0.3.34-1.5.14 crashes the JVM on GitHub's windows-latest runners (access
  // violation at the return of libopenblas.dll's dgemm kernel, Haswell and Zen variants)
  "org.bytedeco"             % "openblas-platform"          % "0.3.31-1.5.13",
  "org.scala-lang.modules"  %% "scala-parallel-collections" % "1.3.0",
  "org.knowm.xchart"         % "xchart"                     % "4.0.4",
  "org.scalameta"           %% "munit"                      % "1.3.6" % Test,
  "org.scalameta"           %% "munit-scalacheck"           % "1.3.1" % Test,
)

/*
 * build.sbt
 * SemanticDB is enabled for all sub-projects via ThisBuild scope.
 * https://www.scala-sbt.org/1.x/docs/sbt-1.3-Release-Notes.html#SemanticDB+support
 */
inThisBuild(
  List(
    scalaVersion := scalaVersion.value, // 2.13.12, or 3.x
    // semanticdbEnabled := true     // enable SemanticDB
    // semanticdbVersion := scalafixSemanticdb.revision // only required for Scala 2.x
  )
)

scalacOptions := {
  Seq(
    // "-Xmaxerrs", "10",
    "-encoding",
    "utf-8",
    "-explaintypes",
    "-language:existentials",
    "-language:experimental.macros",
    "-language:higherKinds",
    "-language:implicitConversions",
    "-deprecation",
    "-feature",
    // Linting options
    "-Wunused:imports",
    "-unchecked",

    "-Wunused:privates",   // private members never referenced
    "-Wunused:locals",     // local vals/vars never used
    "-Wunused:params",     // method params never used
  )
}
scalacOptions ++= (CrossVersion.partialVersion(scalaVersion.value) match {
case Some((2, n)) if n >= 13 =>
  Seq(
    "-Ytasty-reader",
    "-Xsource:3",
    "-Xmaxerrs",
    "10",
    "-Xsource:3",
    "-Xsource-features:implicit-resolution",
    "-Yscala3-implicit-resolution",
    "-language:implicitConversions",
  )
case _ =>
  Nil
})

// key identifier, otherwise this field is ignored; passwords supplied by pinentry
credentials += Credentials(
  "GnuPG Key ID",
  "gpg",
  "1CF370113B7EE5A327DD25E7B5D88C95FC9CB6CA", // key identifier
  "ignored",
)

// CI supplies the GPG passphrase via env var; locally sbt-pgp falls back to pinentry.
pgpPassphrase := sys.env.get("PGP_PASSPHRASE").map(_.toArray)

val credFile = Path.userHome / ".sonatype_credentials"
credentials ++= (
  if (credFile.exists) Seq(Credentials(credFile))
  else Seq(Credentials(
    "Sonatype Nexus Repository Manager",
    "central.sonatype.com",
    sys.env.getOrElse("SONATYPE_USERNAME", ""),
    sys.env.getOrElse("SONATYPE_PASSWORD", "")
  ))
)

// Set this to the same value set as your credential files host.
sonatypeCredentialHost := "central.sonatype.com"
sonatypeRepository := "https://central.sonatype.com/service/local"


