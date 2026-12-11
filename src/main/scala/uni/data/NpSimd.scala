package uni.data

import jdk.incubator.vector.{ByteVector, DoubleVector, LongVector, VectorMask}

/**
 * [[np]]'s flag kernels on the JVM's Vector API, each the same flags and bytes as the loop it stands in for.
 *
 * The only class that names `jdk.incubator.vector`: [[np]] calls it when that module is in the running JVM
 * (`--add-modules=jdk.incubator.vector`) and never loads it otherwise, so a JVM started without the module runs
 * the plain loops. A species is read from its vector class's own constant at each use: the JIT compiles a vector
 * operation to machine instructions only on a species it sees as a constant, which a field of this object is not.
 *
 * Only kernels the JIT does not vectorize by itself are here, and only where the gain holds whatever else the JVM
 * has run: a loop of doubles (`abs`, a product) already runs wide, and `maximum` on vectors ran a fifth faster
 * alone and ten times slower once vectors of another element type had been used.
 */
private[data] object NpSimd:

  /** NumPy's pairwise sum of `a(from) until a(until)`: the split down to blocks of at most 128, each by [[sumBlock]]. */
  def pairwise(a: Array[Double], from: Int, until: Int): Double =
    val n = until - from
    if n <= 128 then sumBlock(a, from, until)
    else
      val half = n / 2 - (n / 2) % 8
      pairwise(a, from, from + half) + pairwise(a, from + half, until)

  /** NumPy's sum of a block of at most 128 values: its eight running sums as the lanes of two vectors of four. */
  def sumBlock(a: Array[Double], from: Int, until: Int): Double =
    val n = until - from
    if n < 8 then
      var s = 0.0
      var i = from
      while i < until do
        s += a(i)
        i += 1
      s
    else
      var low   = DoubleVector.fromArray(DoubleVector.SPECIES_256, a, from)
      var high  = DoubleVector.fromArray(DoubleVector.SPECIES_256, a, from + 4)
      val whole = from + n - n % 8
      var i     = from + 8
      while i < whole do
        low = low.add(DoubleVector.fromArray(DoubleVector.SPECIES_256, a, i))
        high = high.add(DoubleVector.fromArray(DoubleVector.SPECIES_256, a, i + 4))
        i += 8
      var s = ((low.lane(0) + low.lane(1)) + (low.lane(2) + low.lane(3))) + ((high.lane(0) + high.lane(1)) + (high.lane(2) + high.lane(3)))
      while i < until do
        s += a(i)
        i += 1
      s

  /** How many of `mask`'s flags in `from until until` are set. */
  def count(mask: Array[Boolean], from: Int, until: Int): Int =
    val whole = from + ByteVector.SPECIES_PREFERRED.loopBound(until - from)
    var total = 0
    var i     = from
    while i < whole do
      total += VectorMask.fromArray(ByteVector.SPECIES_PREFERRED, mask, i).trueCount
      i += ByteVector.SPECIES_PREFERRED.length
    while i < until do
      total += (if mask(i) then 1 else 0)
      i += 1
    total

  /**
   * The bytes `from until until` of `np.packbits(bits)`, each of eight flags: a vector of flags is read as one
   * word, a flag a bit from the low end, and for the high bit first each byte of the word is turned round.
   */
  def pack(bits: Array[Boolean], high: Boolean, out: Array[Byte], from: Int, until: Int): Unit =
    val each  = ByteVector.SPECIES_PREFERRED.length / 8
    val whole = from + (until - from) / each * each
    var at    = from
    while at < whole do
      val word  = VectorMask.fromArray(ByteVector.SPECIES_PREFERRED, bits, 8 * at).toLong
      val bytes = if high then java.lang.Long.reverseBytes(java.lang.Long.reverse(word)) else word
      var k     = 0
      while k < each do
        out(at + k) = (bytes >>> (8 * k)).toByte
        k += 1
      at += each
    while at < until do
      var byte = 0
      var k    = 0
      while k < 8 do
        if bits(8 * at + k) then byte |= 1 << (if high then 7 - k else k)
        k += 1
      out(at) = byte.toByte
      at += 1

  /** A byte's eight flags as the eight bytes of a word, the first flag in the low byte: one table an order. */
  private def flagWords(high: Boolean): Array[Long] =
    Array.tabulate(256): byte =>
      (0 until 8).foldLeft(0L)((word, k) => word | (((byte >>> (if high then 7 - k else k)) & 1).toLong << (8 * k)))

  private val HighFlags = flagWords(true)
  private val LowFlags  = flagWords(false)

  /** The flags of the bytes `from until until` of `np.unpackbits(bytes)`: a table word a byte, a vector of them stored as flags. */
  def unpack(bytes: Array[Byte], high: Boolean, out: Array[Boolean], from: Int, until: Int): Unit =
    val table = if high then HighFlags else LowFlags
    val each  = LongVector.SPECIES_PREFERRED.length
    val words = new Array[Long](each)
    val whole = from + (until - from) / each * each
    var at    = from
    while at < whole do
      var k = 0
      while k < each do
        words(k) = table(bytes(at + k) & 0xff)
        k += 1
      LongVector.fromArray(LongVector.SPECIES_PREFERRED, words, 0).reinterpretAsBytes().intoBooleanArray(out, 8 * at)
      at += each
    while at < until do
      val word = table(bytes(at) & 0xff)
      var k    = 0
      while k < 8 do
        out(8 * at + k) = ((word >>> (8 * k)) & 1L) != 0L
        k += 1
      at += 1
