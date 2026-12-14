package uni

import munit.FunSuite
import uni.data.*

/**
 * [[uni.data.NpVecOps]] from outside `uni.data`, as a client sees it: each method is [[uni.data.np]]'s own
 * function on the elements, in the receiver's type and shape, whatever the receiver's layout.
 */
class NpVecSuite extends FunSuite:

  private def bits(x: Array[Double]): Vector[Long] = x.toVector.map(java.lang.Double.doubleToRawLongBits)

  private val xs = Array(3.0, Double.NaN, -1.5, 0.0, 7.25, -0.0, 2.0, Double.PositiveInfinity, 2.0)

  test("a vector's methods are np's functions, in the vector's own type"):
    val cv: CVec[Double] = CVec(xs)
    val rv: RVec[Double] = cv.T
    val ranked: CVec[Double] = cv.rankdata
    val across: RVec[Double] = rv.rankdata
    assertEquals(bits(ranked.toArray), bits(np.rankdata(xs)))
    assertEquals(bits(across.toArray), bits(np.rankdata(xs)))
    assertEquals(ranked.shape, (xs.length, 1))
    assertEquals(across.shape, (1, xs.length))
    assertEquals(bits(cv.rankdata("min").toArray), bits(np.rankdata(xs, "min")))
    assertEquals(bits(cv.nan_to_num.toArray), bits(np.nan_to_num(xs)))
    assertEquals(bits(cv.nan_to_num(1.0, 2.0, -2.0).toArray), bits(np.nan_to_num(xs, 1.0, 2.0, -2.0)))
    assertEquals(bits(cv.log1p.toArray), bits(np.log1p(xs)))
    assertEquals(bits(cv.expm1.toArray), bits(np.expm1(xs)))
    assertEquals(bits(cv.square.toArray), bits(np.square(xs)))
    assertEquals(bits(cv.maximum_accumulate.toArray), bits(np.maximum_accumulate(xs)))
    assertEquals(bits(rv.minimum_accumulate.toArray), bits(np.minimum_accumulate(xs)))
    assertEquals(bits(cv.rolling_median(3, 2).toArray), bits(np.rolling_median(xs, 3, 2)))
    assertEquals(bits(cv.rolling_mad(3, 2).toArray), bits(np.rolling_mad(xs, 3, 2)))
    assertEquals(bits(cv.expanding_median(2).toArray), bits(np.expanding_median(xs, 2)))
    assertEquals(bits(cv.expanding_mad(2).toArray), bits(np.expanding_mad(xs, 2)))
    assertEquals(bits(Array(cv.nansum, cv.nanmean, cv.nanmax, cv.nanmin)), bits(Array(np.nansum(xs), np.nanmean(xs), np.nanmax(xs), np.nanmin(xs))))
    val holed = xs.map(v => if v.isInfinite then 1.0 else v)
    val hv    = CVec(holed)
    assertEquals(bits(Array(hv.nanvar, hv.nanvar(1), hv.T.nanstd, hv.T.nanstd(1))),
      bits(Array(np.nanvar(holed), np.nanvar(holed, 1), np.nanstd(holed), np.nanstd(holed, 1))))
    val finite = xs.filter(v => !v.isNaN && !v.isInfinite)
    val fv     = CVec(finite)
    assertEquals(bits(Array(fv.fsum, fv.fmean)), bits(Array(np.fsum(finite), np.fmean(finite))))
    assertEquals(bits(Array(fv.median_abs_deviation, fv.median_abs_deviation(np.NORMAL_SCALE))),
      bits(Array(np.median_abs_deviation(finite), np.median_abs_deviation(finite, np.NORMAL_SCALE))))
    assertEquals(bits(Array(fv.spearmanr(fv.square))), bits(Array(np.spearmanr(finite, np.square(finite)))))
    assertEquals(cv.count_nonzero, np.count_nonzero(xs))

  test("positions come back as vectors of integers"):
    val sorted = Array(-2.0, 0.0, 0.0, 1.5, 4.0)
    val probes = Array(0.0, 5.0, -3.0, 1.5)
    val cv     = CVec(sorted)
    val rv     = cv.T
    assertEquals(cv.searchsorted(0.0), np.searchsorted(sorted, 0.0))
    assertEquals(rv.searchsorted(0.0, "right"), np.searchsorted(sorted, 0.0, "right"))
    val down: CVec[Int] = cv.searchsorted(CVec(probes))
    val over: RVec[Int] = rv.searchsorted(CVec(probes), "right")
    assertEquals(down.toArray.toVector, np.searchsorted(sorted, probes).toVector)
    assertEquals(over.toArray.toVector, np.searchsorted(sorted, probes, "right").toVector)
    assertEquals(down.shape, (probes.length, 1))
    assertEquals(over.shape, (1, probes.length))
    val where: CVec[Int] = cv.nonzero
    assertEquals(where.toArray.toVector, np.nonzero(sorted).toVector)
    assertEquals(CVec(xs).argsort_desc.toArray.toVector, np.argsort_desc(xs).toVector)
    assertEquals(CVec(xs).T.argsort_desc.shape, (1, xs.length))

  test("elements of any type are taken, kept and dropped"):
    val indices = CVec(Array(4, 0, 2, 2))
    val mask    = CVec(Array.tabulate(xs.length)(i => i % 3 != 1))
    val taken: CVec[Double] = CVec(xs).take(indices)
    assertEquals(bits(taken.toArray), bits(np.take(xs, Array(4, 0, 2, 2))))
    val kept: RVec[Double] = CVec(xs).T.compress(mask)
    assertEquals(bits(kept.toArray), bits(np.compress(mask.toArray, xs)))
    assertEquals(kept.shape, (1, mask.toArray.count(identity)))
    val counts = Array(10, 20, 30, 40, 50)
    val picked: CVec[Int] = CVec(counts).take(indices)
    assertEquals(picked.toArray.toVector, Vector(50, 10, 30, 30))
    assertEquals(picked.toArray.getClass, classOf[Array[Int]])
    assertEquals(CVec(counts).delete(CVec(Array(0, 2))).toArray.toVector, Vector(20, 40, 50))
    assertEquals(CVec(Array(true, false, true)).compress(CVec(Array(true, true, false))).toArray.toVector, Vector(true, false))

  test("a matrix keeps its shape, and a view reads as its own elements"):
    val m: Mat[Double] = Mat.create(Array(1.0, Double.NaN, -3.0, 4.0, 0.0, 6.0), 2, 3)
    val squared: Mat[Double] = m.square
    assertEquals(squared.shape, (2, 3))
    assertEquals(bits(squared.toArray), bits(np.square(m.toArray)))
    assertEquals(bits(Array(m.nansum)), bits(Array(np.nansum(m.toArray))))
    val turned = m.T
    assertEquals(bits(turned.nan_to_num.toArray), bits(np.nan_to_num(turned.toArray)))
    assertEquals(bits(Array(turned.nansum)), bits(Array(np.nansum(turned.toArray))))
    assertEquals(bits(Array(m.nanvar, turned.nanvar(1), m.nanstd, turned.nanstd(1))),
      bits(Array(np.nanvar(m.toArray), np.nanvar(turned.toArray, 1), np.nanstd(m.toArray), np.nanstd(turned.toArray, 1))))
    assertEquals(turned.nan_to_num.shape, (3, 2))
    intercept[IllegalArgumentException](m.rankdata)
    val before = m.toArray.clone
    m.square
    m.nan_to_num
    assertEquals(bits(m.toArray), bits(before))

  test("a line through points is read at each element"):
    val xp = CVec(Array(0.0, 1.0, 3.0))
    val fp = CVec(Array(10.0, 20.0, 0.0))
    val at: RVec[Double] = CVec(Array(-1.0, 0.5, 2.0, 9.0)).T.interp(xp, fp)
    assertEquals(bits(at.toArray), bits(np.interp(Array(-1.0, 0.5, 2.0, 9.0), Array(0.0, 1.0, 3.0), Array(10.0, 20.0, 0.0))))

  test("np's names take a vector as they take an array"):
    val cv: CVec[Double] = CVec(xs)
    val rv: RVec[Double] = cv.T
    val ranked: CVec[Double] = np.rankdata(cv)
    val across: RVec[Double] = np.rankdata(rv, "min")
    assertEquals(bits(ranked.toArray), bits(np.rankdata(xs)))
    assertEquals(bits(across.toArray), bits(np.rankdata(xs, "min")))
    assertEquals(bits(np.nan_to_num(cv).toArray), bits(np.nan_to_num(xs)))
    assertEquals(bits(np.log1p(rv).toArray), bits(np.log1p(xs)))
    assertEquals(bits(np.maximum_accumulate(cv).toArray), bits(np.maximum_accumulate(xs)))
    assertEquals(bits(np.rolling_median(cv, 3, 2).toArray), bits(np.rolling_median(xs, 3, 2)))
    assertEquals(bits(Array(np.nansum(cv), np.nanmax(rv))), bits(Array(np.nansum(xs), np.nanmax(xs))))
    val holed = CVec(xs.map(v => if v.isInfinite then 1.0 else v))
    assertEquals(bits(Array(np.nanvar(holed), np.nanvar(holed.T, 1), np.nanstd(holed), np.nanstd(holed.T, 1))),
      bits(Array(holed.nanvar, holed.nanvar(1), holed.nanstd, holed.nanstd(1))))
    assertEquals(np.count_nonzero(cv), np.count_nonzero(xs))
    val sorted = CVec(Array(-2.0, 0.0, 0.0, 1.5, 4.0))
    assertEquals(np.searchsorted(sorted, 0.0, "right"), 3)
    val each: RVec[Int] = np.searchsorted(sorted.T, CVec(Array(0.0, 5.0)))
    assertEquals(each.toArray.toVector, Vector(1, 5))
    val where: CVec[Int] = np.nonzero(sorted)
    assertEquals(where.toArray.toVector, Vector(0, 3, 4))
    val picked: CVec[Double] = np.take(sorted, CVec(Array(4, 0)))
    assertEquals(picked.toArray.toVector, Vector(4.0, -2.0))
    val kept: RVec[Double] = np.compress(CVec(Array(true, false, false, true, false)), sorted.T)
    assertEquals(kept.toArray.toVector, Vector(-2.0, 1.5))
    assertEquals(np.delete(sorted, CVec(Array(1, 2))).toArray.toVector, Vector(-2.0, 1.5, 4.0))
    val m: Mat[Double] = Mat.create(Array(1.0, -2.0, 3.0, -4.0), 2, 2)
    val squared: Mat[Double] = np.square(m)
    assertEquals(squared.toArray.toVector, Vector(1.0, 4.0, 9.0, 16.0))
