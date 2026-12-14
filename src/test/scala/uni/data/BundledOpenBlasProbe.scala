package uni.data

import uni.*

/** Writes what [[BundledOpenBlas]] did in this JVM to the file named by the first argument:
 *  the child process of `BundledOpenBlasSuite`'s confined run. */
object BundledOpenBlasProbe:
  def main(args: Array[String]): Unit =
    val _ = java.nio.file.Files.writeString(args(0).asPath, BundledOpenBlas.outcome.toString)
