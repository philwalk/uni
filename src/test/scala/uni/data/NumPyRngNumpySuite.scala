package uni.data

import munit.FunSuite
import uni.*

/**
 * Checks the NumPy-named draws of [[NumPyRNG]] against NumPy's own output, committed in
 * `test-data/numpy-rng-parity/numpy-reference.txt` by `py/gen_numpy_rng_reference.py`.
 *
 * The Rust port checks the same file (`rust/tests/numpy_rng_numpy.rs`), so the twins are
 * pinned to NumPy and through it to each other. Each case is a stream of 64-bit words: the
 * first few verbatim and an FNV-1a digest over all of them. Normal draws are snapped to a
 * 2^-40 grid, as in [[NumPyRngParitySuite]].
 */
class NumPyRngNumpySuite extends FunSuite:

  private val path = s"${sys.props.getOrElse("user.dir", ".")}/test-data/numpy-rng-parity/numpy-reference.txt"

  private val ranges: Map[String, (Long, Long)] = Map(
    "int_small"  -> (26L, 4000L),
    "int_neg"    -> (-5L, 5L),
    "int_coin"   -> (0L, 2L),
    "int_one"    -> (7L, 8L),
    "int_reject" -> (0L, (1L << 31) + 1),
    "int_full32" -> (0L, 1L << 32),
    "int_wide"   -> (-(1L << 62), (1L << 62) + 3),
    "int_max"    -> (Long.MinValue, Long.MaxValue),
  )
  private val keys: Map[String, Long] = Map("key_0" -> 0L, "key_7" -> 7L, "key_wide" -> ((1L << 40) + 9))

  private def quantize(v: Double): Long = math.floor(v * 1099511627776.0 + 0.5).toLong

  private def blocks(count: Int)(block: Int => Iterator[Long]): Iterator[Long] =
    Iterator.from(0).flatMap(block).take(count)

  /** The first `count` words of `label`, drawn as the generator script draws them. */
  private def stream(seed: Long, label: String, count: Int): Iterator[Long] =
    keys.get(label) match
      case Some(key) =>
        val rng = NumPyRNG.withKey(seed, key)
        Iterator.fill(count)(rng.nextLong())
      case None =>
        val rng = NumPyRNG(seed)
        label match
          case l if ranges.contains(l) =>
            val (low, high) = ranges(l)
            Iterator.fill(count)(rng.integers(low, high))
          case "int_array"    => blocks(count)(_ => rng.integers(52L, 3000L, 50).iterator)
          case "int_mixed"    =>
            Iterator.range(0, count).map: i =>
              i % 3 match
                case 0 => rng.integers(0L, 10L)
                case 1 => java.lang.Double.doubleToRawLongBits(rng.random())
                case _ => rng.integers(-1000L, 1000L)
          case "normal"       => Iterator.fill(count)(quantize(rng.normal(3.0, 0.25)))
          case "normal_array" => blocks(count)(_ => rng.normal(-1.5, 2.0, 50).iterator.map(quantize))
          case "randn_array"  => blocks(count)(_ => rng.randn(50).iterator.map(quantize))
          case "permutation"  => blocks(count)(k => rng.permutation(1 + k % 99).iterator.map(_.toLong))
          case "shuffle"      =>
            blocks(count): k =>
              val items = Array.range(100, 100 + 1 + k % 99)
              rng.shuffle(items)
              items.iterator.map(_.toLong)
          case "random_array" =>
            blocks(count)(_ => rng.random(50).iterator.map(java.lang.Double.doubleToRawLongBits))
          case "spawn"        =>
            val children = rng.spawn(3)
            val grand    = children(1).spawn(2)
            val second   = rng.spawn(2)
            Iterator(children(0), children(2), grand(1), second(0), second(1))
              .flatMap(g => Iterator.fill(count / 5)(g.nextLong()))
          case "choice"       =>
            val items = (1000L until 1100L).toVector
            Iterator.fill(count)(rng.choice(items))
          case other          => fail(s"fixture names case $other, which this test cannot generate")

  private val records: Vector[List[String]] =
    val p = path.asPath
    require(p.isFile, s"missing ${p.posx} — regenerate with py/gen_numpy_rng_reference.py")
    p.lines.iterator.map(_.trim).filter(l => l.nonEmpty && !l.startsWith("#")).map(_.split("\\s+").toList).toVector

  private val heads: Map[(Long, String), Vector[Long]] =
    records.collect { case seed :: label :: "head" :: _ :: hex :: Nil =>
      (seed.toLong, label) -> java.lang.Long.parseUnsignedLong(hex, 16)
    }.groupMap(_._1)(_._2)

  for case seed :: label :: "fnv" :: n :: hex :: Nil <- records do
    test(s"seed $seed case $label matches NumPy"):
      val words = stream(seed.toLong, label, n.toInt).toVector
      assertEquals(words.length, n.toInt)
      assertEquals(words.take(8), heads((seed.toLong, label)), "the first words differ")
      val digest = words.foldLeft(0xcbf29ce484222325L)((h, w) => (h ^ w) * 0x100000001b3L)
      assertEquals(digest, java.lang.Long.parseUnsignedLong(hex, 16), "diverges after the head")

  test("derived draws agree with their definitions"):
    val (a, b) = (NumPyRNG(9L), NumPyRNG(9L))
    for _ <- 0 until 1000 do
      assertEquals(a.coin(), b.integers(0L, 2L) == 0L)
      assertEquals(a.index(37).toLong, b.integers(0L, 37L))
      assertEquals(a.standardNormal(), b.randn())
    assertEquals(a.nextUInt32() | (a.nextUInt32() << 32), b.nextLong())
    assertEquals(a.permutation(Vector("x", "y", "z")).sorted, Vector("x", "y", "z"))
    assertEquals(NumPyRNG.defaultRng(5L).spawn(4)(3).nextLong(), NumPyRNG.withKey(5L, 3L).nextLong())
    intercept[IllegalArgumentException](a.integers(5L, 5L))
