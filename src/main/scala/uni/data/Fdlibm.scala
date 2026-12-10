package uni.data

/**
 * fdlibm's `log`, `log1p` and `expm1`, operation for operation: each equal to `StrictMath`'s to the
 * bit, and to the Rust twin's `uni::fdlibm`, without the call out of the JVM that `StrictMath` makes.
 */
private[uni] object Fdlibm:

  /** `StrictMath.log(x)`: NaN below 0 and for NaN, -inf at a zero, +inf at +inf. */
  def log(x: Double): Double =
    val raw = java.lang.Double.doubleToRawLongBits(x)
    if (raw & 0x7fffffffffffffffL) == 0L then Double.NegativeInfinity
    else if raw < 0L then Double.NaN
    else if (raw >>> 52) == 0x7ffL then x + x
    else
      // fdlibm's constants, as BIT PATTERNS so the twins' are identical by inspection
      val Ln2Hi = java.lang.Double.longBitsToDouble(0x3FE62E42FEE00000L)
      val Ln2Lo = java.lang.Double.longBitsToDouble(0x3DEA39EF35793C76L)
      val Two54 = java.lang.Double.longBitsToDouble(0x4350000000000000L)
      val Third = java.lang.Double.longBitsToDouble(0x3FD5555555555555L)
      val Lg1   = java.lang.Double.longBitsToDouble(0x3FE5555555555593L)
      val Lg2   = java.lang.Double.longBitsToDouble(0x3FD999999997FA04L)
      val Lg3   = java.lang.Double.longBitsToDouble(0x3FD2492494229359L)
      val Lg4   = java.lang.Double.longBitsToDouble(0x3FCC71C51D8E78AFL)
      val Lg5   = java.lang.Double.longBitsToDouble(0x3FC7466496CB03DEL)
      val Lg6   = java.lang.Double.longBitsToDouble(0x3FC39A09D078C69FL)
      val Lg7   = java.lang.Double.longBitsToDouble(0x3FC2F112DF3E5244L)
      // a subnormal is scaled by 2^54 first, so the exponent field below is a normal's
      val sub  = (raw >>> 52) == 0L
      val bits = if sub then java.lang.Double.doubleToRawLongBits(x * Two54) else raw
      // the high word's 20 mantissa bits and the unbiased exponent, both exact in a Long
      val hx = (bits >>> 32) & 0x000fffffL
      val k0 = ((bits >>> 52) & 0x7ffL) - 1023L - (if sub then 54L else 0L)
      // i is 2^20 where the mantissa is past sqrt(2), which halves it into [sqrt(1/2), sqrt(2))
      val i  = (hx + 0x95f64L) & 0x100000L
      val m  = java.lang.Double.longBitsToDouble(((hx | (i ^ 0x3ff00000L)) << 32) | (bits & 0xffffffffL))
      val k  = k0 + (i >> 20)
      val dk = k.toDouble
      val f  = m - 1.0
      if (0x000fffffL & (2L + hx)) < 3L then
        // |f| < 2^-20
        if f == 0.0 then (if k == 0L then 0.0 else dk * Ln2Hi + dk * Ln2Lo)
        else
          val r = f * f * (0.5 - Third * f)
          if k == 0L then f - r else dk * Ln2Hi - ((r - dk * Ln2Lo) - f)
      else
        val s  = f / (2.0 + f)
        val z  = s * s
        val w  = z * z
        val t1 = w * (Lg2 + w * (Lg4 + w * Lg6))
        val t2 = z * (Lg1 + w * (Lg3 + w * (Lg5 + w * Lg7)))
        val r  = t2 + t1
        if ((hx - 0x6147aL) | (0x6b851L - hx)) > 0L then
          val hfsq = 0.5 * f * f
          if k == 0L then f - (hfsq - s * (hfsq + r))
          else dk * Ln2Hi - ((hfsq - (s * (hfsq + r) + dk * Ln2Lo)) - f)
        else if k == 0L then f - s * (f - r)
        else dk * Ln2Hi - ((s * (f - r) - dk * Ln2Lo) - f)

  /** `StrictMath.log1p(x)`: NaN below -1 and for NaN, -inf at -1, +inf at +inf, a zero with its sign. */
  def log1p(x: Double): Double =
    // the high word as fdlibm's signed int, sign-extended, and its magnitude
    val hx = java.lang.Double.doubleToRawLongBits(x) >> 32
    val ax = hx & 0x7fffffffL
    // x < 0.41422, every negative x included
    val low = hx < 0x3FDA827AL
    if low && ax >= 0x3ff00000L then (if x == -1.0 then Double.NegativeInfinity else Double.NaN)
    // |x| < 2^-29, and below 2^-54 the argument is its own log
    else if low && ax < 0x3e200000L then (if ax < 0x3c900000L then x else x - x * x * 0.5)
    else if hx >= 0x7ff00000L then x + x
    else
      // fdlibm's constants, as BIT PATTERNS so the twins' are identical by inspection
      val Ln2Hi     = java.lang.Double.longBitsToDouble(0x3FE62E42FEE00000L)
      val Ln2Lo     = java.lang.Double.longBitsToDouble(0x3DEA39EF35793C76L)
      val TwoThirds = java.lang.Double.longBitsToDouble(0x3FE5555555555555L)
      val Lp1       = java.lang.Double.longBitsToDouble(0x3FE5555555555593L)
      val Lp2       = java.lang.Double.longBitsToDouble(0x3FD999999997FA04L)
      val Lp3       = java.lang.Double.longBitsToDouble(0x3FD2492494229359L)
      val Lp4       = java.lang.Double.longBitsToDouble(0x3FCC71C51D8E78AFL)
      val Lp5       = java.lang.Double.longBitsToDouble(0x3FC7466496CB03DEL)
      val Lp6       = java.lang.Double.longBitsToDouble(0x3FC39A09D078C69FL)
      val Lp7       = java.lang.Double.longBitsToDouble(0x3FC2F112DF3E5244L)
      // 1 + x = 2^k (1 + f) with 1 + f in [sqrt(1/2), sqrt(2)), hu zero where |f| < 2^-20, and c the
      // rounding error of 1 + x relative to it; for -0.2929 < x < 0.41422, x is f itself
      val direct = low && (hx > 0L || (hx < 0L && ax <= 0x3fd2bec3L))
      // past 2^53 the sum 1 + x is x and carries no rounding error
      val summed = hx < 0x43400000L
      val u      = if summed then 1.0 + x else x
      // u is positive where it is used, so its sign bit is clear and the shifts read fdlibm's hu
      val ub = java.lang.Double.doubleToRawLongBits(u)
      val ku = (ub >>> 52) - 1023L
      val c =
        if direct || !summed then 0.0
        else if ku > 0L then (1.0 - (u - x)) / u
        else (x - (u - 1.0)) / u
      val hm    = (ub >>> 32) & 0x000fffffL
      val lo    = ub & 0xffffffffL
      val below = hm < 0x6a09eL
      val k     = if direct then 0L else if below then ku else ku + 1L
      val f =
        if direct then x
        else java.lang.Double.longBitsToDouble(((hm | (if below then 0x3ff00000L else 0x3fe00000L)) << 32) | lo) - 1.0
      val hu = if direct then 1L else if below then hm else (0x00100000L - hm) >> 2
      val dk   = k.toDouble
      val hfsq = 0.5 * f * f
      if hu == 0L then
        if f == 0.0 then (if k == 0L then 0.0 else dk * Ln2Hi + (c + dk * Ln2Lo))
        else
          val r = hfsq * (1.0 - TwoThirds * f)
          if k == 0L then f - r else dk * Ln2Hi - ((r - (dk * Ln2Lo + c)) - f)
      else
        val s = f / (2.0 + f)
        val z = s * s
        val r = z * (Lp1 + z * (Lp2 + z * (Lp3 + z * (Lp4 + z * (Lp5 + z * (Lp6 + z * Lp7))))))
        if k == 0L then f - (hfsq - s * (hfsq + r))
        else dk * Ln2Hi - ((hfsq - (s * (hfsq + r) + (dk * Ln2Lo + c))) - f)

  /** `x` with `k` added to its binary exponent field. */
  private def addToExponent(x: Double, k: Int): Double =
    val bits = java.lang.Double.doubleToRawLongBits(x)
    val high = ((bits >>> 32) + (k.toLong << 20)) & 0xffffffffL
    java.lang.Double.longBitsToDouble((high << 32) | (bits & 0xffffffffL))

  /** `StrictMath.expm1(x)`: NaN for NaN, +inf past the largest double, -1 at -inf, a zero with its sign. */
  def expm1(x: Double): Double =
    val Tiny          = 1.0e-300
    val Huge          = 1.0e300
    val Ln2Hi         = java.lang.Double.longBitsToDouble(0x3FE62E42FEE00000L)
    val Ln2Lo         = java.lang.Double.longBitsToDouble(0x3DEA39EF35793C76L)
    val InvLn2        = java.lang.Double.longBitsToDouble(0x3FF71547652B82FEL)
    val OverflowAbove = java.lang.Double.longBitsToDouble(0x40862E42FEFA39EFL)
    val Q1            = java.lang.Double.longBitsToDouble(0xBFA11111111110F4L)
    val Q2            = java.lang.Double.longBitsToDouble(0x3F5A01A019FE5585L)
    val Q3            = java.lang.Double.longBitsToDouble(0xBF14CE199EAADBB7L)
    val Q4            = java.lang.Double.longBitsToDouble(0x3ED0CFCA86E65239L)
    val Q5            = java.lang.Double.longBitsToDouble(0xBE8AFDB76E09C32DL)
    val raw           = java.lang.Double.doubleToRawLongBits(x)
    val negative      = raw < 0L
    val hx            = ((raw >>> 32) & 0x7fffffffL).toInt
    if hx >= 0x7FF00000 then (if x != x then x + x else if negative then -1.0 else x)
    else if hx >= 0x40862E42 && x > OverflowAbove then Huge * Huge
    else if hx >= 0x4043687A && negative && x + Tiny < 0.0 then Tiny - 1.0
    else if hx < 0x3C900000 then
      val t = Huge + x
      x - (t - (Huge + x))
    else
      // x = k ln2 + r, c the rounding error of r
      val reduced = hx > 0x3FD62E42
      val near    = hx < 0x3FF0A2B2
      val k =
        if !reduced then 0
        else if near then (if negative then -1 else 1)
        else (InvLn2 * x + (if negative then -0.5 else 0.5)).toInt
      val hi =
        if !reduced then x
        else if near then (if negative then x + Ln2Hi else x - Ln2Hi)
        else x - k.toDouble * Ln2Hi
      val lo =
        if !reduced then 0.0
        else if near then (if negative then -Ln2Lo else Ln2Lo)
        else k.toDouble * Ln2Lo
      val r   = if reduced then hi - lo else x
      val c   = if reduced then (hi - r) - lo else 0.0
      val hfx = 0.5 * r
      val hxs = r * hfx
      val r1  = 1.0 + hxs * (Q1 + hxs * (Q2 + hxs * (Q3 + hxs * (Q4 + hxs * Q5))))
      val t   = 3.0 - r1 * hfx
      val e0  = hxs * ((r1 - t) / (6.0 - r * t))
      if k == 0 then r - (r * e0 - hxs)
      else
        val e = (r * (e0 - c) - c) - hxs
        if k == -1 then 0.5 * (r - e) - 0.5
        else if k == 1 then (if r < -0.25 then -2.0 * (e - (r + 0.5)) else 1.0 + 2.0 * (r - e))
        else if k <= -2 || k > 56 then addToExponent(1.0 - (e - r), k) - 1.0
        else if k < 20 then
          // 1 - 2^-k
          val below = java.lang.Double.longBitsToDouble((0x3FF00000L - (0x00200000L >> k)) << 32)
          addToExponent(below - (e - r), k)
        else
          // 2^-k
          val power = java.lang.Double.longBitsToDouble(((0x3FF - k).toLong << 20) << 32)
          addToExponent((r - (e + power)) + 1.0, k)
