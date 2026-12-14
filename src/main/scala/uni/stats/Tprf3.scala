package uni.stats

import uni.data.*
import uni.*
import scala.collection.parallel.CollectionConverters.*

/**
 * Three-Pass Regression Filter (Kelly & Pruitt, 2015)
 *
 * Three entry points:
 *   - tprfClosedForm →  Tprf3Result (IS Full; closed-form projection; normalizes X)
 *   - t3prf          →  Tprf3Result (IS Full; vectorized batch solves; phi/sigma/estimateYhat)
 *   - estimate3prf   →  Tprf3Result (all procedures; OOS modes, autoproxy, avar)
 *
 * Reference: Kelly, Bryan and Seth Pruitt (2015):
 *   "The Three-Pass Regression Filter: A New Approach to Forecasting
 *    Using Many Predictors," Journal of Econometrics.
 */
object Tprf3 {

  // ── Output types ───────────────────────────────────────────────────────────

  case class AvarEstimates(
    alpha:     MatD,   // (N x N) asymptotic covariance of alpha
    forecasts: MatD,   // (T x T) asymptotic covariance of forecasts
  )

  object Tprf3Result {
    def apply(
        forecasts: MatD,
        residuals: MatD,
        rSquared:  Double,
        encnew:    Double = Double.NaN,
        rollfore:  MatD   = MatD.zeros(0, 0),
        X:         MatD   = MatD.zeros(0, 0),
        y:         MatD   = MatD.zeros(0, 0),
        Z:         MatD   = MatD.zeros(0, 0),
        beta3: Option[MatD]          = None,     // (L+1 x 1) pass-3 OLS coefficients
        alpha: Option[MatD]          = None,     // (N x 1) K&P pointests.alpha (IS Full)
        avar:  Option[AvarEstimates] = None,     // asymptotic variance (IS Full + computeAvar)
        phi:   MatD     = MatD.zeros(0, 0),
        sigma: MatD     = MatD.zeros(0, 0),
        phiHat: MatD    = MatD.zeros(0, 0)
    ): Tprf3Result = new Tprf3Result(
      forecasts, residuals, rSquared, encnew,
      rollfore, X, y, Z, beta3, alpha, avar, phi, sigma, phiHat
    )

    /** Compatibility Bridge for test suites.
     * Maps the old TprfFast signature to Tprf3Result.
     */
    def apply(
        X: MatD, y: MatD, Z: MatD,
        phi: MatD, sigma: MatD, betaHat: MatD
    ): Tprf3Result = {
      val Xaug = MatD.hstack(MatD.ones(sigma.rows, 1), sigma) // add intercept
      val yHat = Xaug *@ betaHat
      Tprf3Result(
        forecasts = yHat,
        residuals = y - yHat,
        rSquared  = 0.0, // Tests usually check specific values of phi/sigma/beta
        rollfore  = nanCol(y.rows),
        X = X, y = y, Z = Z,
        phi    = phi,
        sigma  = sigma,
        beta3  = Some(betaHat), // keep intercept column
        alpha  = None,
        phiHat = MatD.zeros(0, 0) // Not used in this manual test mode
      )
    }
  }

  case class Tprf3Result(
    forecasts: MatD,                        // (T x 1) forecast series
    override val residuals: MatD,           // (T x 1) forecast errors
    override val rSquared:  Double,         // R² vs rolling mean (can be negative OOS)
    encnew: Double,
    rollfore: MatD,

    // satisfy TprfResult trait fields
    X: MatD,
    y: MatD,
    Z: MatD,

    beta3: Option[MatD],                    // (L+1 x 1) pass-3 OLS coefficients; set by t3prf / tprfClosedForm
    alpha: Option[MatD],                    // (N x 1) K&P pointests.alpha; set by estimate3prf IS Full
    avar:  Option[AvarEstimates],

    // Model state from IS Full
    override val phi:   MatD,
    override val sigma: MatD,
    phiHat: MatD,
  ) extends TprfResult {
    // K&P: inner `t3prf` calls this `yhat`; outer `estimate3prf` calls this `forecasts`.
    // `forecasts` is the stored field; `y_hat` aliases it for TprfResult trait compatibility.
    def y_hat: MatD = forecasts

    override def coefficients: MatD =
      val b = beta3.getOrElse(MatD.zeros(0, 0))
      if (b.rows > 1) b(1 until b.rows, ::) else b

    /** Preserved: Vectorized OOS prediction logic */
    override def estimateYhat(oos: VecD): Double = {
      if (phi.rows == 0 || coefficients.rows == 0) Double.NaN
      else
        val oosCol = if (oos.rows == 1) oos.T else oos
        val designPhi = withIntercept(phi)

        // Project oos onto factor space
        val b_oos = (designPhi.T *@ designPhi).inverse *@ (designPhi.T *@ oosCol)
        val sigma_oos = b_oos(1 until b_oos.rows, ::)

        // finalDesign is (1 x L+1)
        val finalDesign = MatD.hstack(MatD.ones(1, 1), sigma_oos.T)
        val fullBeta = beta3.get // (L+1 x 1) pass-3 OLS coefficients

        if (finalDesign.cols != fullBeta.rows) Double.NaN
        else (finalDesign *@ fullBeta)(0, 0)
    }

    /** Preserved: Lazy pass-1 R² calculation */
    override lazy val pass1columnsRsquared: Array[Double] =
      if phiHat.rows == 0 then Array.empty
      else
        val dZ       = withIntercept(Z)
        val Xfitted1 = dZ *@ phiHat
        val colMeans = X.sum(0) / X.rows.toDouble
        val rssCols  = ((X - Xfitted1) ~^ 2.0).sum(0)
        val sstCols  = ((X - colMeans) ~^ 2.0).sum(0)
        Array.tabulate(X.cols)(i => if sstCols(0, i) == 0.0 then 0.0 else 1.0 - rssCols(0, i) / sstCols(0, i))

    override def intercept: Double = beta3.map(_(0, 0)).getOrElse(Double.NaN)

    override def toString: String =
      s"Tprf3Result(R²=$rSquared, n=$n, df=$df, residuals=${residuals.shape}, y_hat=${y_hat.shape})"
  }


  // ── TprfResult trait ────────────────────────────────────────────────────────

  trait TprfResult {
    def X: MatD       // design matrix (T×N), normalised to unit-variance columns
    def y: MatD       // response column vector (T×1)
    def Z: MatD       // proxy matrix (T×L)
    def y_hat: MatD   // estimated response (T×1)

    def residuals: MatD = y - y_hat
    lazy val n:         Int  = X.rows
    lazy val df:        Double = Z.cols.toDouble
    lazy val rss:       Double = (residuals ~^ 2.0).sum

    def rSquared: Double =
      val ssy = ((y - y.mean) ~^ 2.0).sum
      if ssy == 0.0 then 0.0 else 1.0 - rss / ssy

    def coefficients: MatD

    /** Pass-1 loadings: (N×L) regression coefficients of each X column on Z. */
    def phi: MatD = MatD.zeros(0, 0)

    /** Pass-2 factors: (T×L) estimated latent factor scores. */
    def sigma: MatD = MatD.zeros(0, 0)

    /** Adjusted R-squared: penalizes for the number of proxies (L). */
    lazy val adjRsq: Double =
      if n <= df + 1 then 0.0
      else 1.0 - (1.0 - rSquared) * (n - 1.0) / (n - df - 1.0)

    /** Per-column R² from pass-1 regressions (length N). */
    def pass1columnsRsquared: Array[Double]; // = Array.empty

    /** OOS prediction for a single held-out x row (N×1). */
    def estimateYhat(oos: VecD): Double //= Double.NaN

    def degreesOfFreedom: Double =
      // J(T)/J(N) products expressed as centering — no dense T×T matrix
      val XtJt = centerColumns(X).T                  // X'·J(T)
      val Wxz  = centerColumns(XtJt *@ Z)            // J(N)·X'·J(T)·Z
      val Sxx  = XtJt *@ X
      val hatX = Wxz *@ (Wxz.T *@ Sxx *@ Wxz).inverse *@ Wxz.T *@ XtJt
      val centered = centerColumns(hatX)
      val (u, _, _) = centered.svd
      val H = u *@ u.T
      H.trace

    def intercept: Double = Double.NaN
  }

  // ── tprfClosedForm ──────────────────────────────────────────────────────────

  /** Closed-form 3PRF (K&P IS Full, algebraic matrix formula).
   *  Collapses the three passes into a single projection; normalizes X internally.
   *  Equivalent in result to t3prf but never iterates — ŷ follows directly from:
   *
   *    α̂ = Wxz(Wxz'SxxWxz)⁻¹Wxz'X'J(T)y
   *    ŷ = J(T)Xα̂
   *
   *  where Wxz = J(N)·X'·J(T)·Z,  Sxx = X'·J(T)·X,  J(k) = I_k − (1/k)·1·1'
   *  Pass-1 (Phi) and pass-2 (Sigma) are still computed for phi/sigma fields, one [[Lm]] per
   *  regression over its complete rows; one left with fewer rows than coefficients takes the
   *  minimum-norm solution, as in [[estimate3prf]]. `rollfore` is a column of NaN, as in
   *  [[t3prf]]: neither computes a rolling benchmark. Throws `IllegalArgumentException` unless
   *  X has more columns and more rows than Z has columns: the formula is not identified there. */
  def tprfClosedForm(y: MatD, X: MatD, Z: MatD): Tprf3Result =
    requireIdentified("tprfClosedForm", X, Z)
    val Xn   = X / nanStdCols(X)
    val T    = Xn.rows; val N = Xn.cols
    // J(T)/J(N) products expressed as centering — no dense T×T matrix
    val JtX  = centerColumns(Xn)                   // J(T)·Xn
    val XtJt = JtX.T                               // Xn'·J(T)
    val Wxz  = centerColumns(XtJt *@ Z)            // J(N)·Xn'·J(T)·Z
    val Sxx  = XtJt *@ Xn
    val alpha_hat_factor: MatD = Wxz *@ (Wxz.T *@ Sxx *@ Wxz).inverse *@ Wxz.T *@ XtJt
    val alpha_hat = alpha_hat_factor *@ y           // N×1
    val y_hat_val = JtX *@ alpha_hat + y.mean       // T×1

    // Pass-1 (K&P: Phi N×L)
    val phiMat     = MatD.zeros(N, Z.cols)
    val phiHatFull = MatD.zeros(Z.cols + 1, N)
    val r2         = Array.ofDim[Double](N)
    for i <- 0 until N do
      val m = Lm(Xn(::, i), Z)
      phiMat(i until i+1, ::) = m.coef_.T
      phiHatFull(::, i until i+1) = m.beta
      val v = m.rSquared
      r2(i) = if isNan(v) || java.lang.Double.isInfinite(v) then 0.0 else v
    val phi = phiMat                                // N×L

    // Pass-2 (K&P: Sigma T×L)
    val sigma = MatD.zeros(T, Z.cols)
    for t <- 0 until T do
      val m = Lm(Xn(t, ::).T, phi, addIntercept = true)
      sigma(t until t+1, ::) = m.coef_.T

    // Pass-3 (K&P: beta = [iota(T) Sigma]\y)
    val Xaug  = withIntercept(sigma)
    val beta3 = (Xaug.T *@ Xaug).inverse *@ (Xaug.T *@ y)  // L+1×1

    // K&P: Szz = Z'·J(T)·Z; beta_hat = Szz⁻¹·Wxz'·alpha_hat (closed-form pass-3 alt)
    val JtZ      = centerColumns(Z)                // J(T)·Z
    val Szz      = Z.T *@ JtZ
    @annotation.unused
    lazy val _beta_hat = Szz.inverse *@ Wxz.T *@ alpha_hat       // L×1, K&P closed-form alt

    val resids = y - y_hat_val
    val ssy    = ((y - y.mean) ~^ 2.0).sum
    val rsq    = if ssy == 0.0 then 0.0 else 1.0 - (resids ~^ 2.0).sum / ssy

    Tprf3Result(
      forecasts = y_hat_val,
      residuals = resids,
      rSquared  = rsq,
      rollfore  = nanCol(T),
      X = Xn, y = y, Z = Z,
      beta3  = Some(beta3),
      phi    = phi,
      sigma  = sigma,
      phiHat = phiHatFull
    )

  // ── t3prf (K&P vectorized) ──────────────────────────────────────────────────

  /** Vectorized 3PRF: K&P t3prf with batch matrix solves replacing N+T OLS loops.
   *  Normalizes X internally (nanStdCols). Produces identical results to tprfClosedForm.
   *  Pass-3: beta = [iota(T) Sigma] \ y,  ŷ = [iota(T) Sigma]·beta
   *  (cf. tprfClosedForm closed form: α̂ = Wxz(Wxz'SxxWxz)⁻¹Wxz'X'J(T)y, ŷ = J(T)Xα̂)
   *  This is the batched form and carries a missing value through as NaN; [[tprfClosedForm]]
   *  and [[estimate3prf]] are the forms that drop incomplete rows. Throws
   *  `IllegalArgumentException` unless X has more columns and more rows than Z has columns. */
  def t3prf(y: MatD, X: MatD, Z: MatD): Tprf3Result = {
    requireIdentified("t3prf", X, Z)
    val Xn        = X / nanStdCols(X)
    val designZ   = withIntercept(Z)
    val B1        = (designZ.T *@ designZ).inverse *@ (designZ.T *@ Xn)
    val phi       = B1(1 until B1.rows, ::).T        // N×L
    val designPhi = withIntercept(phi)
    val B2        = (designPhi.T *@ designPhi).inverse *@ (designPhi.T *@ Xn.T)
    val sigma     = B2(1 until B2.rows, ::).T         // T×L
    val Xaug      = withIntercept(sigma)
    val beta      = (Xaug.T *@ Xaug).inverse *@ (Xaug.T *@ y)

    val y_hat_val = Xaug *@ beta
    val resids    = y - y_hat_val

    val ssy = ((y - y.mean) ~^ 2.0).sum
    val rsq = if (ssy == 0.0) 0.0 else 1.0 - (resids ~^ 2.0).sum / ssy

    Tprf3Result(
      forecasts = y_hat_val,
      residuals = resids,
      rSquared  = rsq,
      rollfore  = nanCol(Xn.rows),
      X         = Xn,
      y         = y,
      Z         = Z,
      phi       = phi,
      sigma     = sigma,
      beta3     = Some(beta),
      phiHat    = B1
    )
  }

  // ── PLS-variant 3PRF (closed form) ─────────────────────────────────────────

  /** Fitted PLS-variant 3PRF model, retaining the pass-1/2/3 state.
   *
   *  Unlike [[Tprf3Result]] this also keeps the column mean and scale used to
   *  normalise X, so [[predict]] takes a raw row — callers never have to
   *  reproduce the internal normalisation (`Tprf3Result.estimateYhat` silently
   *  requires an already-scaled row, since the scale is not part of that type). */
  case class Pls3prfModel(
    phi:       MatD,     // (N×1) pass-1 loadings
    sigma:     MatD,     // (T×1) pass-2 factor scores
    beta:      MatD,     // (2×1) pass-3 coefficients: [intercept, slope]
    forecasts: MatD,     // (T×1) in-sample fitted values
    colMean:   MatD,     // (1×N) column means of the scaled X
    colStd:    MatD,     // (1×N) column std-devs of the raw X
    rSquared:  Double,
  ):
    // Predicting a new row re-runs passes 2 and 3 for that row alone:
    //   sigma_new = (phi'phi)⁻¹·phi'·xc,   yhat = b0 + b1·sigma_new
    // Both passes are 1-D here, so this is a dot product — no matrix work to
    // amortise. Held as primitive arrays so the hot path allocates nothing and
    // avoids Mat indexing indirection.
    private val phiA:  Array[Double] = phi.toArray
    private val meanA: Array[Double] = colMean.toArray
    private val stdA:  Array[Double] = colStd.toArray
    private val phiSS: Double =
      var s = 0.0; var j = 0
      while j < phiA.length do { s += phiA(j) * phiA(j); j += 1 }
      s
    private val b0: Double = beta(0, 0)
    private val b1: Double = beta(1, 0)

    /** Forecast for one raw (un-normalised) predictor row. */
    def predict(row: Array[Double]): Double =
      require(row.length == phiA.length,
        s"row length ${row.length} != ${phiA.length} predictors")
      var dot = 0.0
      var j = 0
      while j < phiA.length do
        dot += (row(j) / stdA(j) - meanA(j)) * phiA(j)
        j += 1
      b0 + b1 * (dot / phiSS)

    /** Forecast for each raw predictor row. */
    def predictAll(rows: Array[Array[Double]]): Array[Double] =
      val out = Array.ofDim[Double](rows.length)
      var i = 0
      while i < rows.length do { out(i) = predict(rows(i)); i += 1 }
      out

  /** Closed-form PLS-variant 3PRF: K&P autoproxy with L=1 and no intercept in
   *  passes 1 and 2 — i.e. `estimate3prf(y, X, Z = Left(1), pls = true)`.
   *
   *  Dropping those intercepts makes both passes plain projections, so the N+T
   *  separate `nanOls` solves of [[runT3prf]]'s pls branch collapse to three
   *  matrix products (the same relationship [[t3prf]] has to [[tprfClosedForm]]
   *  for the non-pls variant):
   *
   *    Phi   = Xc'y / (y'y)          pass 1  (N×1)
   *    Sigma = Xc·Phi / (Phi'Phi)    pass 2  (T×1)
   *    beta  = [iota(T) Sigma] \ y   pass 3  (2×1)
   *
   *  where Xc is X scaled to unit column variance, then column-centred.
   *
   *  With L=1 the autoproxy loop runs once with the proxy equal to y, so this is
   *  the 3PRF form that coincides with one-component PLS-1 — see [[pls1Fit]].
   *
   *  Requires NaN-free input: the vectorised passes cannot do the per-regression
   *  NaN-row dropping that `nanOls` does. Use `estimate3prf` for gappy data. */
  def plsClosedForm(y: MatD, X: MatD): Pls3prfModel =
    require(X.rows == y.rows,
      s"X has ${X.rows} rows but y has ${y.rows}")
    require(!anyNan(X) && !anyNan(y),
      "plsClosedForm requires NaN-free input; use estimate3prf(pls = true) for gappy data")

    val colStd  = stdCols(X, hasNan = false)      // 1×N
    val Xn      = X / colStd
    val colMean = nanMeanCols(Xn)                 // 1×N
    val Xc      = Xn - colMean

    // Pass 1 — no intercept, proxy is y itself
    val yss = (y.T *@ y)(0, 0)
    val phi = (Xc.T *@ y) / yss                   // N×1

    // Pass 2 — no intercept, design is phi
    val phiSS = (phi.T *@ phi)(0, 0)
    val sigma = (Xc *@ phi) / phiSS               // T×1

    // Pass 3 — with intercept, as in every 3PRF variant
    val Xaug = withIntercept(sigma)               // T×2
    val beta = (Xaug.T *@ Xaug).inverse *@ (Xaug.T *@ y)

    val forecasts = Xaug *@ beta
    val resids    = y - forecasts
    val ssy       = ((y - y.mean) ~^ 2.0).sum
    val rsq       = if ssy == 0.0 then 0.0 else 1.0 - (resids ~^ 2.0).sum / ssy

    Pls3prfModel(phi, sigma, beta, forecasts, colMean, colStd, rsq)

  /** [[plsClosedForm]] over plain arrays: `x` is row-major (T rows × N columns).
   *
   *  The 3PRF whose forecasts equal one-component PLS-1, fitted from the same
   *  argument shapes a hand-rolled PLS-1 would take. Predict with
   *  `model.predict(row)`. */
  def pls1Fit(x: Array[Array[Double]], y: Array[Double]): Pls3prfModel =
    require(x.nonEmpty, "x is empty")
    require(x.length == y.length,
      s"x has ${x.length} rows but y has ${y.length}")
    // toCVec/toMat copy, so the returned model shares no storage with the
    // caller's arrays — MatD(rows, cols, data) would have aliased `y`.
    plsClosedForm(y.toCVec, x.toMat)

  // ── Fitted model ───────────────────────────────────────────────────────────

  /** A three-pass filter fitted on one window: what a forecast of any row needs.
   *
   *  Built by [[fit3prf]]. [[predict]] takes a raw predictor row: each value is
   *  scaled by the window's column deviation, a missing value (NaN) is left out of
   *  that row's pass-2 regression, and a predictor with no loading never enters it.
   *  The fields are copies; changing them does not change the forecasts. */
  final class Tprf3Model private[Tprf3] (
    design:  MatD,              // pass-2 design: [1 | Phi], or Phi alone for pls
    beta3:   MatD,
    invSd:   Array[Double],     // reciprocal window std; NaN for a predictor left out
    stdRow:  MatD,
    meanRow: Option[MatD],      // pls: column means of the scaled window
  ):
    private val n = design.rows
    private val l = beta3.rows - 1
    private val minPresent = design.cols + 1

    /** (N×L) pass-1 loadings; a NaN row marks a predictor left out of the fit. */
    val phi: MatD =
      if meanRow.isDefined then design.copy else design(0 until n, 1 until design.cols)

    /** (L+1 × 1) pass-3 coefficients: the intercept, then one slope per factor. */
    val beta: MatD = beta3.copy

    /** (1×N) column std over the window; NaN for a predictor constant there or with
     *  fewer than two values. */
    val colStd: MatD = stdRow.copy

    /** Forecast for one raw predictor row (NaN = missing). NaN when the row holds
     *  fewer than L + 2 (pls: L + 1) of the predictors that have a loading. */
    def predict(row: Array[Double]): Double =
      require(row.length == n, s"row length ${row.length} != $n predictors")
      forecast(row(_))

    /** Forecast for each raw predictor row. */
    def predictAll(rows: Array[Array[Double]]): Array[Double] =
      val out = Array.ofDim[Double](rows.length)
      var i = 0
      while i < rows.length do { out(i) = predict(rows(i)); i += 1 }
      out

    /** Forecast for each row of a raw predictor matrix (rows × N), as a column. */
    def predictAll(X: MatD): MatD =
      require(X.cols == n, s"X has ${X.cols} columns, the model $n predictors")
      val out = Array.ofDim[Double](X.rows)
      var i = 0
      while i < X.rows do
        val r = i
        out(i) = forecast(X.atD(r, _))
        i += 1
      Mat.create(out, X.rows, 1)

    /** Passes 2 and 3 for one row read through `x`, in the operations the
     *  procedures' own forecast of that row takes. */
    private[Tprf3] def forecast(x: Int => Double): Double = meanRow match
      case None =>
        olsDropNan(n, k => x(k) * invSd(k), design, minPresent) match
          case None => Double.NaN
          case Some(b) =>
            var acc = beta3(0, 0)
            var j = 0
            while j < l do { acc += b.atD(j + 1, 0) * beta3(j + 1, 0); j += 1 }
            acc
      case Some(mean) =>
        val xc = scaleCols(Mat.create(Array.tabulate(n)(x), 1, n), Some(invSd)) - mean
        nanOls(xc.T, design, minPresent, hasNan = true) match
          case None        => Double.NaN
          case Some(sigma) => (MatD.hstack(MatD.ones(1, 1), sigma.T) *@ beta3)(0, 0)

  /** A model from one of the procedures' fits and its window's reciprocal std. */
  private def modelOf(f: Fitted, invSd: Array[Double]): Tprf3Model =
    Tprf3Model(f.design, f.beta, invSd, Mat.create(invSd.map(1.0 / _), 1, invSd.length), f.colMean)

  /** Fits the three passes once on (y, X, Z), for forecasting any number of rows.
   *
   *  As in [[estimate3prf]]'s out-of-sample procedures: X is scaled by its own
   *  column deviation, every regression drops its own incomplete rows, a predictor
   *  constant over the window or with fewer than `minObs` values has no loading,
   *  and automatic proxies (`Left(L)`) are built from the target and the residuals.
   *  `pls` applies to automatic proxies only. On a forecast row's training window,
   *  `fit3prf(...).predict(row)` is [[estimate3prf]]'s forecast of that row: the same
   *  bits where that forecast is fitted regression by regression on a window scaled
   *  directly (any window holding a missing value; any Rolling window that leaves a
   *  predictor out), within about 1e-12 relative where it comes from the batched or
   *  downdated solves.
   *
   *  @param minObs pass-1 minimum count per predictor; the procedures use 10 with
   *                given proxies and, under automatic proxies, `mintrain`'s size
   *                (Recursive) or `rollwin`'s minimum (Rolling)
   */
  def fit3prf(y: MatD, X: MatD, Z: Either[Int, MatD], pls: Boolean = false, minObs: Int = 10): Tprf3Model =
    require(y.cols == 1, s"y must be one column, got ${y.cols}")
    require(X.rows == y.rows, s"X has ${X.rows} rows but y has ${y.rows}")
    Z match
      case Right(z) => require(z.rows == y.rows, s"Z has ${z.rows} rows but y has ${y.rows}")
      case Left(l)  => require(l >= 1, s"automatic proxies need L >= 1, got $l")
    val std = stdCols(X, anyNan(X), Double.NaN)
    val inv = Array.tabulate(std.cols)(j => 1.0 / std.atD(0, j))
    val fit = Z match
      case Right(z) => t3prfDropNan(y, X, Some(inv), z, None, minObs)
      case Left(l)  =>
        autoproxyFit(y, l, r0 =>
          if pls then runT3prf(y, X, Some(inv), r0, pls = true, None, minObs, hasNan = true)
          else t3prfDropNan(y, X, Some(inv), r0, None, minObs))
    val f = fit.fitted
    Tprf3Model(f.design, f.beta, inv, std, f.colMean)

  // ── NaN-aware OLS ──────────────────────────────────────────────────────────

  /** OLS with silent NaN-row filtering.
   *  Rows where y or any X column is NaN are dropped before fitting.
   *  All downstream members (coef_, rSquared, etc.) reflect the filtered data.
   *  Fewer rows kept than coefficients take the minimum-norm solution, as `np.linalg.lstsq`
   *  gives; no row kept, with a coefficient to fit, throws `ArithmeticException`. */
  class Lm(y: MatD, X: MatD, addIntercept: Boolean = true):
    private val validIdx: Seq[Int] = (0 until X.rows).filter { i =>
      !y(i, 0).isNaN && (0 until X.cols).forall(j => !X(i, j).isNaN)
    }
    private val yf: MatD = if validIdx.length == X.rows then y else selectRows(y, validIdx)
    private val Xf: MatD = if validIdx.length == X.rows then X else selectRows(X, validIdx)
    val nObs:    Int = Xf.rows
    val nCols:   Int = Xf.cols
    private val Xaug: MatD =
      if addIntercept then MatD.hstack(MatD.ones(nObs, 1), Xf) else Xf
    val nParams: Int = Xaug.cols
    private[uni] val beta: MatD =
      if nObs == 0 then (Xaug.T *@ Xaug).inverse *@ (Xaug.T *@ yf) else solveOls(yf, Xaug)
    val intercept_ : Double = if addIntercept then beta(0, 0) else 0.0
    val coef_      : MatD   = if addIntercept then beta(1 until nParams, ::) else beta
    private val yHatLm:   MatD = Xaug *@ beta
    private val residsLm: MatD = yf - yHatLm
    val rSquared: Double =
      val rss_ = (residsLm ~^ 2.0).sum
      val ybar = yf.mean
      val ssy  = ((yf - ybar) ~^ 2.0).sum
      if ssy == 0.0 then 0.0 else 1.0 - rss_ / ssy
    val dfResid: Int = nObs - nParams
    val adjRs: Double =
      if dfResid <= 0 || nObs <= 1 then 0.0
      else 1.0 - (1.0 - rSquared) * (nObs - 1.0) / dfResid

  // ── Private helpers ────────────────────────────────────────────────────────

  /** A Cholesky pivot at or under this share of its diagonal marks normal equations as
   *  rank deficient; the Rust twin's floor. */
  private val PivotFloor = 64.0 * math.ulp(1.0)

  /** True when the symmetric `a` is not positive definite to working precision: its
   *  Cholesky factorisation meets a pivot at or under `PivotFloor` of its diagonal. */
  private def deficient(a: MatD): Boolean =
    val k = a.rows
    val l = Array.ofDim[Double](k * k)
    var bad = false
    var i = 0
    while i < k && !bad do
      var j = 0
      while j <= i && !bad do
        var sum = a.atD(i, j)
        var q = 0
        while q < j do { sum -= l(i * k + q) * l(j * k + q); q += 1 }
        if i != j then l(i * k + j) = sum / l(j * k + j)
        else if isNan(sum) || sum <= a.atD(i, i) * PivotFloor then bad = true
        else l(i * k + i) = math.sqrt(sum)
        j += 1
      i += 1
    bad

  /** The inverse of normal equations `a`; `ArithmeticException` when they are rank
   *  deficient, which the callers answer with the minimum-norm solution. */
  private def inverseOfNormal(a: MatD): MatD =
    if deficient(a) then throw ArithmeticException("normal equations are rank deficient")
    else a.inverse

  /** The closed forms need more predictors and more rows than proxies. */
  private def requireIdentified(form: String, X: MatD, Z: MatD): Unit =
    require(X.cols > Z.cols && X.rows > Z.cols,
      s"$form needs more predictors and more rows than proxies; got ${X.cols} predictors, ${X.rows} rows, ${Z.cols} proxies")

  /** Primitive NaN test. `x.isNaN` on a `Double` routes through `Predef.double2Double`,
   *  which BOXES x into a java.lang.Double just to call its instance `isNaN` — defeating
   *  the unboxed `atD` reads in the hot loops below. The static method takes a primitive. */
  private inline def isNan(x: Double): Boolean = java.lang.Double.isNaN(x)

  /** Extract selected rows into a new MatD (shared by Lm, nanOls, OOS modes). */
  private def selectRows(m: MatD, rows: Seq[Int]): MatD =
    val arr = Array.ofDim[Double](rows.length * m.cols)
    for (r, ri) <- rows.zipWithIndex do
      for c <- 0 until m.cols do
        arr(ri * m.cols + c) = m.atD(r, c)
    Mat.create(arr, rows.length, m.cols)

  /** Centering matrix: I_n − (1/n)·1·1ᵀ */
  // The K&P centering matrix J(k) = I_k − (1/k)·1·1' never needs to be built:
  // J(rows) *@ m subtracts column means and m *@ J(cols) subtracts row means.
  // (The former jMat-based products built a dense T×T matrix and did O(T²·N)
  // work where O(T·N) centering suffices — and dominated IS Full timing.)

  /** Centre each column (subtract column mean): equivalent to J(m.rows) *@ m. */
  private def centerColumns(m: MatD): MatD =
    m - (m.sum(0) / m.rows.toDouble)

  /** Centre each row (subtract row mean): equivalent to m *@ J(m.cols). */
  private def centerRows(m: MatD): MatD =
    m - (m.sum(1) / m.cols.toDouble)

  /** Column std-dev ignoring NaN; returns (1×N). A constant column, or one with
   *  fewer than two values, reads `constAs`: 1 keeps it unscaled, NaN marks it
   *  for leaving out of the fit (see estimate3prf).
   *  A column is constant when its values are equal, not when its computed
   *  deviation is zero: the mean of equal values need not round back to them.
   *  Row-major sweep (i outer, j inner): each column accumulates in the same i=0..rows
   *  order as a column-outer loop, so the result is bit-identical — but memory is touched
   *  sequentially over the row-major backing array instead of striding cols*8 bytes/step. */
  private def nanStdCols(m: MatD, constAs: Double = 1.0): MatD =
    val rows = m.rows; val cols = m.cols
    val n    = Array.ofDim[Int](cols)
    val sum  = Array.ofDim[Double](cols)
    val head = Array.ofDim[Double](cols)
    val vary = Array.ofDim[Boolean](cols)
    var i = 0
    while i < rows do
      var j = 0
      while j < cols do
        val v = m.atD(i, j)
        if !isNan(v) then
          if n(j) == 0 then head(j) = v else if v != head(j) then vary(j) = true
          n(j) += 1; sum(j) += v
        j += 1
      i += 1
    val mu = Array.ofDim[Double](cols)
    var j = 0
    while j < cols do { if n(j) > 1 then mu(j) = sum(j) / n(j); j += 1 }
    val ss = Array.ofDim[Double](cols)
    i = 0
    while i < rows do
      var jj = 0
      while jj < cols do
        val v = m.atD(i, jj)
        if !isNan(v) then { val d = v - mu(jj); ss(jj) += d * d }
        jj += 1
      i += 1
    val arr = Array.ofDim[Double](cols)
    j = 0
    while j < cols do
      arr(j) =
        if n(j) > 1 && vary(j) then
          val sd = math.sqrt(ss(j) / (n(j) - 1))
          if sd == 0.0 then constAs else sd
        else constAs
      j += 1
    Mat.create(arr, 1, cols)

  /** Column means ignoring NaN; returns (1×N). Row-major sweep, bit-identical to the
   *  column-outer form (see nanStdCols). */
  private def nanMeanCols(m: MatD): MatD =
    val rows = m.rows; val cols = m.cols
    val n    = Array.ofDim[Int](cols)
    val sum  = Array.ofDim[Double](cols)
    var i = 0
    while i < rows do
      var j = 0
      while j < cols do
        val v = m.atD(i, j)
        if !isNan(v) then { n(j) += 1; sum(j) += v }
        j += 1
      i += 1
    val arr = Array.ofDim[Double](cols)
    var j = 0
    while j < cols do { arr(j) = if n(j) > 0 then sum(j) / n(j) else Double.NaN; j += 1 }
    Mat.create(arr, 1, cols)

  /** Mean of a column vector ignoring NaN. */
  private def nanMean(v: MatD): Double =
    var n = 0; var sum = 0.0
    var i = 0
    while i < v.rows do
      val x = v.atD(i, 0)
      if !isNan(x) then { n += 1; sum += x }
      i += 1
    if n > 0 then sum / n else Double.NaN

  /** True if any element is NaN. Once-per-call detection lets the OOS hot loops
   *  take the cheaper NaN-free std/mean paths (stdCols/colMean) when possible. */
  private def anyNan(m: MatD): Boolean =
    val rows = m.rows; val cols = m.cols
    var found = false
    var i = 0
    while i < rows && !found do
      var j = 0
      while j < cols && !found do
        if isNan(m.atD(i, j)) then found = true
        j += 1
      i += 1
    found

  /** Column std-dev (1×N). When `hasNan` is false, skips the per-element NaN
   *  test and per-column count of nanStdCols (every column has `rows` obs),
   *  giving bit-identical results via the same accumulation order. */
  private def stdCols(m: MatD, hasNan: Boolean, constAs: Double = 1.0): MatD =
    if hasNan then nanStdCols(m, constAs)
    else
      val rows = m.rows; val cols = m.cols
      val sum  = Array.ofDim[Double](cols)
      val vary = Array.ofDim[Boolean](cols)
      var i = 0
      while i < rows do
        var j = 0
        while j < cols do
          val v = m.atD(i, j)
          if v != m.atD(0, j) then vary(j) = true
          sum(j) += v
          j += 1
        i += 1
      val mu = Array.ofDim[Double](cols)
      var j = 0
      while j < cols do { if rows > 1 then mu(j) = sum(j) / rows; j += 1 }
      val ss = Array.ofDim[Double](cols)
      i = 0
      while i < rows do
        var jj = 0
        while jj < cols do { val d = m.atD(i, jj) - mu(jj); ss(jj) += d * d; jj += 1 }
        i += 1
      val arr = Array.ofDim[Double](cols)
      j = 0
      while j < cols do
        arr(j) =
          if rows > 1 && vary(j) then
            val sd = math.sqrt(ss(j) / (rows - 1))
            if sd == 0.0 then constAs else sd
          else constAs
        j += 1
      Mat.create(arr, 1, cols)

  /** Mean of a column vector; NaN-free fast path when `hasNan` is false. */
  private def colMean(v: MatD, hasNan: Boolean): Double =
    if hasNan then nanMean(v)
    else
      val rows = v.rows
      var sum = 0.0; var i = 0
      while i < rows do { sum += v.atD(i, 0); i += 1 }
      if rows > 0 then sum / rows else Double.NaN

  /** Copy all rows of `m` except the contiguous block [lo, hi) (clamped to
   *  [0, rows)). Replaces the OOS Cross Val `setdiff` (Set build + filter) with
   *  a single primitive copy of the kept rows, in order — bit-identical to
   *  selectRows over the setdiff index list. */
  private def dropRows(m: MatD, lo: Int, hi: Int): MatD =
    val rows = m.rows; val cols = m.cols
    val a = math.max(lo, 0); val b = math.min(hi, rows)
    val drop = if b > a then b - a else 0
    val keep = rows - drop
    val arr  = Array.ofDim[Double](keep * cols)
    var ri = 0; var r = 0
    while r < rows do
      if r < a || r >= b then
        var c = 0
        while c < cols do { arr(ri * cols + c) = m.atD(r, c); c += 1 }
        ri += 1
      r += 1
    Mat.create(arr, keep, cols)

  /** Reciprocal column std-devs — the form the three passes actually consume.
   *  `window` may be a zero-copy `slice` view; it is read through stride-safe
   *  `atD` and nothing the size of the window is allocated. */
  private def invStdCols(window: MatD, hasNan: Boolean): Array[Double] =
    val stds = stdCols(window, hasNan, Double.NaN)
    Array.tabulate(stds.cols)(j => 1.0 / stds.atD(0, j))

  /** Multiply column j of `m` by `f(j)`; identity when `f` is absent.
   *  Only ever applied to an (L+1)-row or (L+1)-column intermediate — see
   *  t3prfFast for why the window itself never needs scaling. */
  private def scaleCols(m: MatD, f: Option[Array[Double]]): MatD = f match
    case None => m
    case Some(sd) =>
      val rows = m.rows; val cols = m.cols
      val out  = Array.ofDim[Double](rows * cols)
      var i = 0
      while i < rows do
        var j = 0
        while j < cols do { out(i * cols + j) = m.atD(i, j) * sd(j); j += 1 }
        i += 1
      Mat.create(out, rows, cols)

  /** Multiply row i of `m` by `f(i)`; identity when `f` is absent. */
  private def scaleRows(m: MatD, f: Option[Array[Double]]): MatD = f match
    case None => m
    case Some(sd) =>
      val rows = m.rows; val cols = m.cols
      val out  = Array.ofDim[Double](rows * cols)
      var i = 0
      while i < rows do
        val s = sd(i)
        var j = 0
        while j < cols do { out(i * cols + j) = m.atD(i, j) * s; j += 1 }
        i += 1
      Mat.create(out, rows, cols)

  /** Full-data per-column sufficient statistics: column sums and Σ(x−μ)²
   *  (the latter via the stable two-pass form). Computed once per Cross Val
   *  call and shared (read-only) across the parallel windows so each window's
   *  std becomes an O(drop·N) downdate instead of an O(keep·N) recompute. */
  private def fullColStats(m: MatD): (Array[Double], Array[Double]) =
    val rows = m.rows; val cols = m.cols
    val sum  = Array.ofDim[Double](cols)
    var i = 0
    while i < rows do
      var j = 0
      while j < cols do { sum(j) += m.atD(i, j); j += 1 }
      i += 1
    val mu = Array.ofDim[Double](cols)
    var j = 0
    while j < cols do { mu(j) = if rows > 0 then sum(j) / rows else 0.0; j += 1 }
    val ssd = Array.ofDim[Double](cols)
    i = 0
    while i < rows do
      var jj = 0
      while jj < cols do { val d = m.atD(i, jj) - mu(jj); ssd(jj) += d * d; jj += 1 }
      i += 1
    (sum, ssd)

  /** Rows [lo, hi) of `m` as a fresh contiguous matrix. The pass-1 downdate
   *  multiplies these blocks, and a slice view at a non-zero offset does not
   *  reach the same matmul path a contiguous operand does — for a block this
   *  small the copy costs far less than losing that path. */
  private def contigRows(m: MatD, lo: Int, hi: Int): MatD =
    val cols = m.cols
    val n    = hi - lo
    val out  = Array.ofDim[Double](n * cols)
    var i = 0
    while i < n do
      var j = 0
      while j < cols do { out(i * cols + j) = m.atD(lo + i, j); j += 1 }
      i += 1
    Mat.create(out, n, cols)

  /** Std-dev of column `j` of `m` over the rows outside [a, a + drop), NaN for a
   *  column constant there. `keep` is the number of rows read. */
  private def sdExcluding(m: MatD, j: Int, a: Int, drop: Int, keep: Int): Double =
    if keep <= 1 then Double.NaN
    else
      val head = m.atD(if a > 0 then 0 else drop, j)
      var vary = false
      var sum  = 0.0
      var i = 0
      while i < keep do
        val v = m.atD(if i < a then i else i + drop, j)      // skip the dropped block
        if v != head then vary = true
        sum += v
        i += 1
      if !vary then Double.NaN
      else
        val mu = sum / keep
        var ss = 0.0
        i = 0
        while i < keep do
          val d = m.atD(if i < a then i else i + drop, j) - mu
          ss += d * d
          i += 1
        val sd = math.sqrt(ss / (keep - 1))
        if sd == 0.0 then Double.NaN else sd

  /** Column std-devs over the rows of `m` outside [lo, hi), without
   *  materializing that subset. Constant columns → NaN. */
  private def stdColsExcluding(m: MatD, lo: Int, hi: Int): Array[Double] =
    val rows = m.rows
    val a = math.max(lo, 0); val b = math.min(hi, rows)
    val drop = if b > a then b - a else 0
    Array.tabulate(m.cols)(j => sdExcluding(m, j, a, drop, rows - drop))

  /** Share of a column's whole-sample squared spread under which the downdate in
   *  invStdDropRows is recomputed directly: the downdate carries a relative error
   *  near 1e-16 of the whole-sample figure, so above this share it keeps eight digits. */
  private val DowndateFloor = 1e-8

  /** Reciprocal column std-devs for the window that drops rows [lo, hi).
   *
   *  Given precomputed full-data stats this is an O(drop·N) downdate of the
   *  dropped block, via the parallel-axis identity
   *  Σ_kept(x−m_loo)² = (Σ_all(x−μ)² − Σ_drop(x−μ)²) − keep·(m_loo−μ)², rather
   *  than an O(keep·N) recompute. Numerically O(ε) — same order as the direct
   *  two-pass — PROVIDED the kept set is the majority, so `Σ_all − Σ_drop`
   *  doesn't cancel. When the dropped block is large (keep small) we recompute
   *  directly, cheap in that regime, keeping this not-inferior to the two-pass
   *  form everywhere. Not bit-identical (~1e-13 drift). */
  private def invStdDropRows(
    src: MatD, lo: Int, hi: Int,
    stats: Option[(Array[Double], Array[Double])],
    hasNan: Boolean,
  ): Array[Double] =
    val rows = src.rows; val cols = src.cols
    val a = math.max(lo, 0); val b = math.min(hi, rows)
    val drop = if b > a then b - a else 0
    val keep = rows - drop
    stats match
      // downdate only when the kept set dominates (cancellation < ~1 bit)
      case Some((fullSum, fullSsd)) if !hasNan && keep >= 2 && keep * 2 >= rows =>
        val dropSum = Array.ofDim[Double](cols)
        val dropSsd = Array.ofDim[Double](cols)
        var r = a
        while r < b do
          var j = 0
          while j < cols do
            val v  = src.atD(r, j)
            val mu = fullSum(j) / rows
            dropSum(j) += v
            val d = v - mu
            dropSsd(j) += d * d
            j += 1
          r += 1
        val inv = Array.ofDim[Double](cols)
        var j = 0
        while j < cols do
          val mu    = fullSum(j) / rows
          val muLoo = (fullSum(j) - dropSum(j)) / keep
          val shift = muLoo - mu
          val ss0   = (fullSsd(j) - dropSsd(j)) - keep.toDouble * shift * shift
          // a kept spread this far under the whole column's is all cancellation,
          // and a column constant over the kept rows must read as constant
          val s =
            if ss0 <= DowndateFloor * fullSsd(j) then sdExcluding(src, j, a, drop, keep)
            else math.sqrt(ss0 / (keep - 1))
          inv(j) = if s == 0.0 then Double.NaN else 1.0 / s
          j += 1
        inv
      case _ if hasNan =>
        invStdCols(dropRows(src, lo, hi), hasNan = true)
      case _ =>
        stdColsExcluding(src, lo, hi).map(1.0 / _)

  /** The OOS Cross Val kept-set (all rows of `src` except the contiguous block
   *  [lo, hi)) together with its reciprocal column std-devs.
   *
   *  The kept rows are copied but never scaled — the scaling rides on the
   *  returned reciprocals and lands on an (L+1)-column operand inside
   *  `t3prfTail`, so the window is written exactly once. */
  private def keptRowsInvStd(
    src: MatD, lo: Int, hi: Int,
    stats: Option[(Array[Double], Array[Double])],
    hasNan: Boolean,
  ): (MatD, Array[Double]) =
    (dropRows(src, lo, hi), invStdDropRows(src, lo, hi, stats, hasNan))

  /** Full-sample quantities shared read-only across the windows of an OOS run.
   *
   *  Every window keeps all rows but one contiguous block — an interior block
   *  for Cross Val, the suffix [end, T) for Recursive — so its pass-1 cross
   *  products are the full-sample ones minus that block's contribution: an
   *  O(drop·N·L) downdate instead of an O(keep·N·L) product.
   *
   *  Only valid when the proxy matrix is the same for every window, which rules
   *  out autoproxy (it rebuilds Z from each window's residuals). */
  private class FullSample(val Xn: MatD, Z: MatD):
    val designZ:  MatD = withIntercept(Z)
    val ZtZ:      MatD = designZ.T *@ designZ
    val ZtX:      MatD = designZ.T *@ Xn
    val colStats: (Array[Double], Array[Double]) = fullColStats(Xn)

    /** Pass-1 normal equations for the window dropping rows [lo, hi):
     *  (dZ_kept'·dZ_kept, dZ_kept'·X_kept·D⁻¹). */
    def pass1Downdated(lo: Int, hi: Int, invSd: Option[Array[Double]]): (MatD, MatD) =
      val a = math.max(lo, 0); val b = math.min(hi, Xn.rows)
      if b <= a then (ZtZ, scaleCols(ZtX, invSd))
      else
        val dzDrop = contigRows(designZ, a, b)
        val xDrop  = contigRows(Xn, a, b)
        (ZtZ - (dzDrop.T *@ dzDrop), scaleCols(ZtX - (dzDrop.T *@ xDrop), invSd))

  /** OLS with NaN-row filtering and minObs guard; returns Some(beta) or None.
   *  `hasNan = false` skips the row scan and the selectRows copies entirely —
   *  with no NaNs every row is kept, so the filtered fit equals the direct one. */
  private def nanOls(y: MatD, X: MatD, minObs: Int, hasNan: Boolean): Option[MatD] =
    if !hasNan then
      if y.rows < minObs then None
      else Some(solveOls(y, X))
    else
      val validBuf = Array.newBuilder[Int]
      var i = 0
      while i < y.rows do
        if !isNan(y.atD(i, 0)) then
          var allOk = true
          var jj = 0
          while jj < X.cols && allOk do
            if isNan(X.atD(i, jj)) then allOk = false
            jj += 1
          if allOk then validBuf += i
        i += 1
      val valid = validBuf.result()
      if valid.length < minObs then None
      else if valid.length == y.rows then
        Some(solveOls(y, X))   // nothing filtered — skip the copies
      else
        val yv  = selectRows(y, valid.toIndexedSeq)
        val Xv  = selectRows(X, valid.toIndexedSeq)
        Some(solveOls(yv, Xv))

  /** Normal equations; with fewer rows than coefficients (a pass 3 on one row), or
   *  normal equations that are singular, the minimum-norm solution, as
   *  `np.linalg.lstsq` gives. */
  private def solveOls(y: MatD, X: MatD): MatD =
    if X.rows < X.cols then np.linalg.lstsq(X, y)._1
    else
      try inverseOfNormal(X.T *@ X) *@ (X.T *@ y)
      catch case _: ArithmeticException => np.linalg.lstsq(X, y)._1

  /** Prepend an intercept column: [1 | X]. Writes the augmented matrix into a
   *  single buffer (intercept slot + row copy) instead of allocating a `ones`
   *  column and routing through `hstack`'s Seq-based path. Bit-identical. */
  private def withIntercept(X: MatD): MatD =
    val rows = X.rows; val cols = X.cols
    val w    = cols + 1
    val out  = Array.ofDim[Double](rows * w)
    var i = 0
    while i < rows do
      val base = i * w
      out(base) = 1.0
      var j = 0
      while j < cols do { out(base + 1 + j) = X.atD(i, j); j += 1 }
      i += 1
    Mat.create(out, rows, w)

  private def nanCol(T: Int): MatD =
    // Array.fill boxes each element (by-name generic); fill a primitive array.
    val a = new Array[Double](T)
    java.util.Arrays.fill(a, Double.NaN)
    Mat.create(a, T, 1)

  private def encnew(foreErr1: MatD, foreErr2: MatD): Double =
    val valid = (0 until foreErr1.rows).filter(i =>
      !foreErr1(i, 0).isNaN && !foreErr2(i, 0).isNaN)
    val p  = valid.length.toDouble
    val e1 = valid.map(i => foreErr1(i, 0))
    val e2 = valid.map(i => foreErr2(i, 0))
    p * e1.zip(e2).map((a, b) => a*a - a*b).sum / e2.map(x => x*x).sum

  // ── Factory functions ───────────────────────────────────────────────────────

  // ── Core 3-pass engine (used by estimate3prf) ───────────────────────────────

  /** Vectorized three-pass engine: 2 batch matrix solves replace N+T OLS loops.
   *  No NaN-per-column tolerance in passes 1/2; pass 3 retains nanOls guard.
   *
   *  `X` is the RAW (unscaled) window and `invSd`, when present, holds
   *  1/column-std. Column scaling commutes with both products the filter takes
   *  against X:
   *
   *    designZ'·(X·D⁻¹)  == (designZ'·X)·D⁻¹      — scale the (L+1)×N result
   *    (X·D⁻¹)·designPhi == X·(D⁻¹·designPhi)     — scale the N×(L+1) operand
   *
   *  so the scaling always lands on a matrix with L+1 columns and the T×N
   *  product X·D⁻¹ is never materialized. The OOS windows therefore pass a
   *  plain slice view and allocate nothing window-sized for X.
   *
   *  Pass 2 also works in natural order: B2' = X·designPhi·PtPinv' delivers
   *  Sigma directly, where the former `designPhi.T *@ X.T` read BOTH operands
   *  through transpose views. */
  private def t3prfFast(
    y:      MatD,
    X:      MatD,
    invSd:  Option[Array[Double]],
    Z:      MatD,
    oosX:   Option[MatD],
    minObs: Int,
    hasNan: Boolean,
  ): TailResult = {
    val T = y.rows
    if T < minObs then
      TailResult(Mat.create(Array.fill(T)(Double.NaN), T, 1), Double.NaN, noFit(X.cols, Z.cols))
    else
      // Pass 1: batch OLS — all N columns of X on Z simultaneously
      val designZ = withIntercept(Z)
      val ZtX     = scaleCols(designZ.T *@ X, invSd)    // == designZ'·(X·D⁻¹)
      val B1      = inverseOfNormal(designZ.T *@ designZ) *@ ZtX
      t3prfTail(y, X, invSd, withIntercept(B1(1 until B1.rows, ::).T), oosX, hasNan)
    }

  /** Three-pass outputs. `yhat` is by-name and memoised: only IS Full reads the
   *  fitted series, while every OOS window reads just `yhatt` — materialising
   *  yhat there would cost a matmul and a T×1 allocation per window, discarded
   *  immediately. */
  private class TailResult(mkYhat: => MatD, val yhatt: Double, mkFitted: => Fitted):
    lazy val yhat: MatD = mkYhat
    /** What forecasting another row needs; built only when a model is asked for. */
    lazy val fitted: Fitted = mkFitted

  /** A fit's forecasting state: the pass-2 design ([1 | Phi], or Phi alone for
   *  pls), the pass-3 coefficients and, for pls, the scaled window's column means. */
  private case class Fitted(design: MatD, beta: MatD, colMean: Option[MatD])

  /** The state of a window too short to fit: every forecast from it is NaN. */
  private def noFit(n: Int, l: Int): Fitted =
    Fitted(nanMat(n, l + 1), nanMat(l + 1, 1), None)

  private def nanMat(r: Int, c: Int): MatD =
    val a = new Array[Double](r * c)
    java.util.Arrays.fill(a, Double.NaN)
    Mat.create(a, r, c)

  /** Passes 2 and 3 plus the optional out-of-sample forecast, given the pass-1
   *  design `designPhi = [1 | Phi]`. Shared by the direct pass-1 path above and
   *  the downdated one the OOS procedures take. */
  private def t3prfTail(
    y:         MatD,
    X:         MatD,
    invSd:     Option[Array[Double]],
    designPhi: MatD,
    oosX:      Option[MatD],
    hasNan:    Boolean,
  ): TailResult =
    val L = designPhi.cols - 1

    // Pass 2: batch OLS — all T rows of X on Phi simultaneously
    val PtPinv   = inverseOfNormal(designPhi.T *@ designPhi)
    val dpScaled = scaleRows(designPhi, invSd)        // == D⁻¹·designPhi
    val Sigma    = ((X *@ dpScaled) *@ PtPinv.T)(::, 1 until L + 1)   // T×L

    // Pass 3
    val Xaug = withIntercept(Sigma)
    val beta = nanOls(y, Xaug, minObs = 1, hasNan).getOrElse(
      Mat.create(Array.fill(L + 1)(Double.NaN), L + 1, 1))

    // OOS point forecast — reuse PtPinv and the scaled design; xt is (1×N)
    val yhatt = oosX match
      case None => Double.NaN
      case Some(xt) =>
        val bo = (xt *@ dpScaled) *@ PtPinv.T          // 1×(L+1)
        var acc = beta(0, 0)
        var j = 0
        while j < L do { acc += bo(0, j + 1) * beta(j + 1, 0); j += 1 }
        acc

    TailResult(Xaug *@ beta, yhatt, Fitted(designPhi, beta, None))

  /** t3prfFast with pass 1 taken from a downdate of `fs` rather than computed
   *  from the window: the window keeps every row but the contiguous block
   *  [lo, hi), so its cross products are the full-sample ones minus that
   *  block's — O(drop·N·L) instead of O(keep·N·L).
   *
   *  `X` is still the window itself (unscaled), which pass 2 needs. */
  private def t3prfDowndated(
    y:      MatD,
    X:      MatD,
    invSd:  Option[Array[Double]],
    fs:     FullSample,
    lo:     Int,
    hi:     Int,
    oosX:   Option[MatD],
    minObs: Int,
    hasNan: Boolean,
  ): TailResult =
    val T = y.rows
    if T < minObs then
      TailResult(Mat.create(Array.fill(T)(Double.NaN), T, 1), Double.NaN, noFit(X.cols, fs.designZ.cols - 1))
    else
      val (ztz, ztx) = fs.pass1Downdated(lo, hi, invSd)
      val B1 = inverseOfNormal(ztz) *@ ztx
      t3prfTail(y, X, invSd, withIntercept(B1(1 until B1.rows, ::).T), oosX, hasNan)

  /** OLS of `resp(0 until n)` on the rows of `design`, over the rows where the
   *  response and every design entry are present. None under `minObs` such rows, or
   *  with none. Fewer rows than coefficients, or singular normal equations, take the
   *  minimum-norm solution, as `np.linalg.lstsq` gives. */
  private def olsDropNan(n: Int, resp: Int => Double, design: MatD, minObs: Int): Option[MatD] =
    val p   = design.cols
    val xtx = Array.ofDim[Double](p * p)
    val xty = Array.ofDim[Double](p)
    val row = Array.ofDim[Double](p)
    var used = 0
    var i = 0
    while i < n do
      val r = resp(i)
      var ok = !isNan(r)
      var j = 0
      while j < p && ok do
        val v = design.atD(i, j)
        if isNan(v) then ok = false else row(j) = v
        j += 1
      if ok then
        used += 1
        var a = 0
        while a < p do
          val ra = row(a)
          xty(a) += ra * r
          var b = 0
          while b < p do { xtx(a * p + b) += ra * row(b); b += 1 }
          a += 1
      i += 1
    def minNorm: MatD =
      val a = Array.ofDim[Double](used * p)
      val b = Array.ofDim[Double](used)
      var at = 0
      var k = 0
      while k < n do
        val r = resp(k)
        var ok = !isNan(r)
        var j = 0
        while j < p && ok do
          val v = design.atD(k, j)
          if isNan(v) then ok = false else a(at * p + j) = v
          j += 1
        if ok then { b(at) = r; at += 1 }
        k += 1
      np.linalg.lstsq(Mat.create(a, used, p), Mat.create(b, used, 1))._1
    if used < math.max(minObs, 1) then None
    else if used < p then Some(minNorm)
    else
      try Some(inverseOfNormal(Mat.create(xtx, p, p)) *@ Mat.create(xty, p, 1))
      catch case _: ArithmeticException => Some(minNorm)

  /** The three passes with missing values: every regression drops its own
   *  incomplete rows. A predictor with fewer than `minObs` rows in pass 1 has no
   *  loading and leaves pass 2; a row of X then loads on the predictors present
   *  in it, and needs two more of them than there are proxies. */
  private def t3prfDropNan(
    y:      MatD,
    X0:     MatD,
    invSd:  Option[Array[Double]],
    Z:      MatD,
    oosX0:  Option[MatD],
    minObs: Int,
  ): TailResult =
    val X = scaleCols(X0, invSd)
    val T = y.rows
    val N = X.cols
    val L = Z.cols

    // Pass 1
    val designZ = withIntercept(Z)
    val phi     = Array.fill(N * L)(Double.NaN)
    var i = 0
    while i < N do
      val col = i
      olsDropNan(T, t => X.atD(t, col), designZ, minObs).foreach { b =>
        var j = 0
        while j < L do { phi(col * L + j) = b.atD(j + 1, 0); j += 1 }
      }
      i += 1

    // Pass 2
    val designPhi   = withIntercept(Mat.create(phi, N, L))
    val pass2MinObs = L + 2
    def factors(x: MatD, r: Int): Option[MatD] =
      olsDropNan(N, k => x.atD(r, k), designPhi, pass2MinObs)
    val sigma = Array.fill(T * L)(Double.NaN)
    var t = 0
    while t < T do
      factors(X, t).foreach { b =>
        var j = 0
        while j < L do { sigma(t * L + j) = b.atD(j + 1, 0); j += 1 }
      }
      t += 1

    // Pass 3
    val Xaug = withIntercept(Mat.create(sigma, T, L))
    val beta = nanOls(y, Xaug, minObs = 1, hasNan = true).getOrElse(
      Mat.create(Array.fill(L + 1)(Double.NaN), L + 1, 1))

    val yhatt = oosX0.map(xt => scaleCols(xt, invSd)).flatMap(factors(_, 0)) match
      case None => Double.NaN
      case Some(b) =>
        var acc = beta(0, 0)
        var j = 0
        while j < L do { acc += b.atD(j + 1, 0) * beta(j + 1, 0); j += 1 }
        acc

    TailResult(Xaug *@ beta, yhatt, Fitted(designPhi, beta, None))

  /** True when X has fewer columns than pass 2's floor, two more than the proxies. */
  private def belowFloor(X: MatD, l: Int): Boolean = X.cols < l + 2

  /** True when a window's scaling marks a column for leaving out (see invStdCols). */
  private def leavesOut(invSd: Option[Array[Double]]): Boolean =
    invSd.exists { sd =>
      var j = 0
      while j < sd.length && !isNan(sd(j)) do j += 1
      j < sd.length
    }

  /** The out-of-sample autoproxy loop: `l` fits, the first with the target as its
   *  proxy and each later one with the previous fit's residual added as the leading
   *  proxy. The last fit is the window's. */
  private def autoproxyFit(yt: MatD, l: Int, fit: MatD => TailResult): TailResult =
    @annotation.tailrec
    def go(r0: MatD, k: Int): TailResult =
      val r = fit(r0)
      if k >= l then r else go(MatD.hstack(yt - r.yhat, r0), k + 1)
    go(yt * 1.0, 1)

  /** Three-pass OLS with hoisted design matrices and NaN tolerance.
   *  Dispatches to t3prfFast for the non-PLS case (eliminates N+T loops).
   *  @param oosX  (1×N) out-of-sample predictor row, or None */
  private def runT3prf(
    y:      MatD,
    X0:     MatD,
    invSd:  Option[Array[Double]],
    Z:      MatD,
    pls:    Boolean,
    oosX0:  Option[MatD] = None,
    minObs: Int          = 10,
    hasNan: Boolean,
  ): TailResult =
    if !pls then
      // the batched solves cannot carry a per-regression mask, so a window
      // holding a missing value or a left-out column takes the
      // regression-by-regression path; so does one with fewer predictors than
      // pass 2's floor, and one whose batched normal equations are singular
      if leavesOut(invSd) || belowFloor(X0, Z.cols) ||
          hasNan && (anyNan(X0) || anyNan(y) || anyNan(Z) || oosX0.exists(anyNan)) then
        t3prfDropNan(y, X0, invSd, Z, oosX0, minObs)
      else
        try t3prfFast(y, X0, invSd, Z, oosX0, minObs, hasNan)
        catch case _: ArithmeticException => t3prfDropNan(y, X0, invSd, Z, oosX0, minObs)
    else
      // The pls branch centres X and fits column-by-column, so it cannot fold
      // the scaling into a small operand the way t3prfFast does — materialize
      // the scaled window here instead.
      val masked = hasNan || leavesOut(invSd)
      val X    = scaleCols(X0, invSd)
      val oosX = oosX0.map(xt => scaleCols(xt, invSd))
      val T = y.rows
      val N = X.cols
      val L = Z.cols

      val Phi   = Mat.create(Array.fill(N * L)(Double.NaN), N, L)
      val Sigma = Mat.create(Array.fill(T * L)(Double.NaN), T, L)

      val colMeans  = nanMeanCols(X)
      val xCentered = X - colMeans

      // Pass 1
      val designZ = Z
      for i <- 0 until N do
        nanOls(xCentered(::, i), designZ, minObs, masked) match
          case Some(phi) => Phi(i until i+1, ::) = phi.T
          case None      => ()

      // Pass 2 — cross-sectional: each row's N predictor values are regressed on
      // Phi, so this fit has N observations, not T.  `minObs` is a time-series
      // guard (it belongs on pass 1 and on t3prfFast's `T < minObs` check);
      // applying it here rejected every row whenever N < minObs, leaving Sigma
      // all-NaN and silently producing NaN forecasts.  The floor that actually
      // applies is identification: L parameters, no intercept, so N > L.
      val pass2MinObs = L + 1
      val designPhi = Phi
      for t <- 0 until T do
        nanOls(xCentered(t, ::).T, designPhi, pass2MinObs, masked) match
          case Some(sigma) => Sigma(t until t+1, ::) = sigma.T
          case None        => ()

      // Pass 3
      val Xaug = withIntercept(Sigma)
      val beta  = nanOls(y, Xaug, minObs = 1, masked).getOrElse(
        Mat.create(Array.fill(L + 1)(Double.NaN), L + 1, 1))

      val yhatt = oosX match
        case None => Double.NaN
        case Some(xt) =>
          // xt and colMeans are both (1×N); subtracting colMeans.T (N×1) here
          // broadcast to an N×N matrix, which made the fit below return an L×N
          // sigma and the hstack fail.  Latent until pass2MinObs made this
          // branch reachable — nanOls previously rejected every call.
          val xc = xt - colMeans
          // Same cross-sectional fit as pass 2 — see pass2MinObs above.
          nanOls(xc.T, designPhi, pass2MinObs, masked) match
            case None      => Double.NaN
            case Some(sigma) =>
              (MatD.hstack(MatD.ones(1, 1), sigma.T) *@ beta)(0, 0)

      TailResult(Xaug *@ beta, yhatt, Fitted(Phi, beta, Some(colMeans)))

  // ── Main API ───────────────────────────────────────────────────────────────

  /**
   * Three-Pass Regression Filter — full estimation.
   *
   * Missing values (NaN) in y, X or Z are allowed: each regression drops its own
   * incomplete rows, so predictors may begin at different rows or carry holes. A
   * predictor with fewer than the minimum count of rows in a window (10; under
   * autoproxy the training minimum or the rolling minimum) is left out of that fit, and a row is
   * forecast when it holds at least L + 2 of the predictors that remain. A
   * predictor whose values in a window are all equal is left out of that fit
   * likewise. `alpha` and `avar` are NaN when a predictor is left out of the
   * whole sample or a value is missing. A regression with fewer rows than
   * coefficients, or rank deficient to working precision, takes the minimum-norm
   * solution, as `np.linalg.lstsq` gives; with fewer than L + 2 predictors (pls: L + 1)
   * no row is forecast.
   *
   * @param y           (T×1) target time series
   * @param X           (T×N) predictor matrix (normalised to unit variance internally)
   * @param Z           Right(matrix T×L) or Left(L: Int) for L auto-proxies
   * @param procedure   "IS Full" | "OOS Recursive" | "OOS Cross Val" | "OOS Rolling"
   * @param window      (before, total) obs dropped for OOS Cross Val
   * @param mintrain    (minSize, gap) for OOS Recursive; negative minSize → T/2
   * @param rollwin     (winSize, minNonmissing, gap) for OOS Rolling
   * @param pls         PLS variant (no intercept in passes 1 & 2; autoproxy only)
   * @param computeAvar compute asymptotic variance (IS Full only)
   * @param refit       refit interval for OOS Recursive and OOS Rolling (1 elsewhere):
   *                    the first forecast row and every `refit`-th row after it are
   *                    fitted and forecast as with 1; a row between them is forecast by
   *                    the last of those fits, applied to its own raw predictors at that
   *                    fit's window scale ([[Tprf3Model.predict]]). `rollfore` is each
   *                    row's own training mean whatever the interval.
   */
  def estimate3prf(
    y:           MatD,
    X:           MatD,
    Z:           Either[Int, MatD],
    procedure:   String          = "IS Full",
    window:      (Int, Int)      = (0, 1),
    mintrain:    (Int, Int)      = (-1, 0),
    rollwin:     (Int, Int, Int) = (30, 20, 0),
    pls:         Boolean         = false,
    computeAvar: Boolean         = false,
    refit:       Int             = 1,
  ): Tprf3Result =
    require(refit >= 1, s"refit must be at least 1, got $refit")
    require(refit == 1 || procedure == "OOS Recursive" || procedure == "OOS Rolling",
      s"refit applies to OOS Recursive and OOS Rolling only; got $refit with '$procedure'")
    require(y.cols == 1, s"y must be one column, got ${y.cols}")
    require(X.rows == y.rows, s"X has ${X.rows} rows but y has ${y.rows}")
    Z.foreach(z => require(z.rows == y.rows, s"Z has ${z.rows} rows but y has ${y.rows}"))

    val T = y.rows
    val N = X.cols

    val (autoproxy, nProx, zMat) = Z match
      case Left(l)  => (true,  l, None)
      case Right(z) => (false, z.cols, Some(z))
    val l = nProx

    val effPls              = pls && autoproxy
    val mt                  = if mintrain._1 < 0 then (T / 2, mintrain._2) else mintrain
    val (win, minNona, gap) = rollwin

    val inputNan  = anyNan(X) || anyNan(y) || zMat.exists(anyNan)
    val Xstd      = stdCols(X, inputNan, Double.NaN)
    // a column left out of the whole sample is a missing column from here on
    val hasNan    = inputNan || anyNan(Xstd)
    val Xn        = X / Xstd
    val forecasts = nanCol(T)
    val rollfore  = nanCol(T)
    var zFinal    = zMat
    // The out-of-sample procedures read X itself and scale each window by its own
    // std alone, so a forecast's scaling holds nothing from outside its window.

    // Pass-1 cross products can be downdated per window only when the proxy
    // matrix is the same for every window — autoproxy rebuilds Z from each
    // window's own residuals, and the pls branch does not use them at all.
    lazy val fullSample: Option[FullSample] =
      if autoproxy || effPls || hasNan then None
      else zMat.map(z => FullSample(X, z))

    /** Rows [first, T) of a Recursive or Rolling run. `fitAt(t)` is row t's fit and
     *  its window's reciprocal std, `trainMean(t)` its training mean. With `refit` > 1
     *  only `first` and every `refit`-th row after it are fitted; the rows between
     *  take the last fit's model. */
    def forecastRows(
      first:     Int,
      fitAt:     Int => (Option[TailResult], Array[Double]),
      trainMean: Int => Double,
    ): Unit =
      if refit == 1 then
        (first until T).toVector.par.foreach: t =>
          forecasts(t, 0) = fitAt(t)._1.fold(Double.NaN)(_.yhatt)
          rollfore(t, 0)  = trainMean(t)
      else
        (first until T by refit).toVector.par.foreach: r =>
          val (fit, inv) = fitAt(r)
          forecasts(r, 0) = fit.fold(Double.NaN)(_.yhatt)
          rollfore(r, 0)  = trainMean(r)
          val model = fit.map(f => modelOf(f.fitted, inv))
          for t <- r + 1 until math.min(r + refit, T) do
            forecasts(t, 0) = model.fold(Double.NaN)(_.forecast(X.atD(t, _)))
            rollfore(t, 0)  = trainMean(t)

    procedure match

      case "IS Full" =>
        if autoproxy then
          var r0   = y * 1.0
          var fore = nanCol(T)
          for j <- 0 until l do
            // Xn is already unit-variance, so no further scaling to fold in
            val f = runT3prf(y, Xn, None, r0, effPls, hasNan = hasNan).yhat
            if j == l - 1 then zFinal = Some(r0)
            r0   = MatD.hstack(r0, y - f)
            fore = f
          for i <- 0 until T do forecasts(i, 0) = fore(i, 0)
        else
          val f = runT3prf(y, Xn, None, zMat.get, effPls, hasNan = hasNan).yhat
          for i <- 0 until T do forecasts(i, 0) = f(i, 0)
          zFinal = zMat

      case "OOS Cross Val" =>
        // precompute full-data column stats once (clean case); each window's std
        // is then an O(drop·N) downdate. NaN case keeps the per-window recompute.
        val cvStats: Option[(Array[Double], Array[Double])] =
          if hasNan then None else Some(fullColStats(X))
        (0 until T).toVector.par.foreach { t =>
          // dropped block is contiguous [lo, hi)
          val lo   = math.max(t - window._1, 0)
          val hi   = math.min(t - window._1 + window._2, T)
          val yt   = dropRows(y, lo, hi)
          val kri  = keptRowsInvStd(X, lo, hi, cvStats, hasNan)
          val Xt   = kri._1
          val inv  = Some(kri._2)
          // raw row: the window's scaling rides on `inv` (see t3prfTail)
          val oos  = Some(X(t, ::))
          val tmpt =
            if autoproxy then
              if l < 1 then Double.NaN
              else autoproxyFit(yt, l, runT3prf(yt, Xt, inv, _, effPls, oos, hasNan = hasNan)).yhatt
            else fullSample match
              // dropped block is the interior [lo, hi)
              case Some(fs) if !leavesOut(inv) && !belowFloor(X, l) =>
                def direct = runT3prf(yt, Xt, inv, dropRows(zMat.get, lo, hi), effPls, oos, hasNan = hasNan)
                (try t3prfDowndated(yt, Xt, inv, fs, lo, hi, oos, 10, hasNan)
                 catch case _: ArithmeticException => direct).yhatt
              case _ =>
                runT3prf(yt, Xt, inv, dropRows(zMat.get, lo, hi), effPls, oos, hasNan = hasNan).yhatt
          forecasts(t, 0) = tmpt
          rollfore(t, 0)  = colMean(yt, hasNan)
        }

      case "OOS Recursive" =>
        // the training prefix [0, end) is the full sample minus the suffix
        // [end, T), so both the column std and the pass-1 cross products come
        // from downdating that block — cheaper than a direct pass for every
        // window past the halfway point, with a direct fallback below it.
        val recStats: Option[(Array[Double], Array[Double])] =
          if hasNan then None else Some(fullColStats(X))
        def recFit(t: Int): (Option[TailResult], Array[Double]) =
          val end = t - 1 - mt._2
          val yt  = y(0 until end, ::)
          // zero-copy view; nothing window-sized is allocated for X, since the
          // scaling folds into an (L+1)-column operand inside t3prfTail
          val Xt  = X.slice(0 until end, 0 until X.cols)
          val sd  = invStdDropRows(X, end, T, recStats, hasNan)
          val inv = Some(sd)
          val oos = Some(X(t, ::))
          val fit =
            if autoproxy then
              Option.when(l >= 1)(autoproxyFit(yt, l, runT3prf(yt, Xt, inv, _, effPls, oos, mt._1, hasNan)))
            else fullSample match
              // dropped block is the suffix [end, T)
              case Some(fs) if !leavesOut(inv) && !belowFloor(X, l) =>
                def direct = runT3prf(yt, Xt, inv, zMat.get(0 until end, ::), effPls, oos, hasNan = hasNan)
                Some(try t3prfDowndated(yt, Xt, inv, fs, end, T, oos, 10, hasNan)
                     catch case _: ArithmeticException => direct)
              case _ =>
                Some(runT3prf(yt, Xt, inv, zMat.get(0 until end, ::), effPls, oos, hasNan = hasNan))
          (fit, sd)
        forecastRows(mt._1 + 1 + mt._2, recFit, t => colMean(y(0 until t - 1 - mt._2, ::), hasNan))

      case "OOS Rolling" =>
        // rolling window is a contiguous index range [lo, hi): slice is a view
        // when wide enough; otherwise the layout guard materializes it (no
        // worse than a copy). standardize emits a fresh contiguous Xt either way.
        def span(t: Int): Range = math.max(t - win - gap, 0) until math.min(t - 1 - gap, T)
        def rollFit(t: Int): (Option[TailResult], Array[Double]) =
          val rows = span(t)
          val yt   = y(rows, ::)
          val Xt   = X.slice(rows, 0 until X.cols)
          val sd   = invStdCols(Xt, hasNan)
          val inv  = Some(sd)
          val oos  = Some(X(t, ::))
          val fit =
            if autoproxy then
              Option.when(l >= 1)(autoproxyFit(yt, l, runT3prf(yt, Xt, inv, _, effPls, oos, minNona, hasNan)))
            else
              Some(runT3prf(yt, Xt, inv, zMat.get(rows, ::), effPls, oos, hasNan = hasNan))
          (fit, sd)
        forecastRows(win + 1 + gap, rollFit, t => colMean(y(span(t), ::), hasNan))

      case other =>
        throw IllegalArgumentException(
          s"Unknown procedure '$other'. " +
          "Choose: 'IS Full', 'OOS Recursive', 'OOS Cross Val', 'OOS Rolling'")

    // ── Point estimates ──────────────────────────────────────────────────────
    val residuals = y - forecasts
    val loc     = (0 until T).filter(i => !isNan(residuals.atD(i, 0)))

    // Primitive sums over `loc` via atD — the prior loc.map(...).sum chains boxed
    // every element (Seq[Double] storage + Numeric.plus). idxs avoids Int boxing.
    val idxs  = loc.toArray
    val nLoc  = idxs.length
    val rsq =
      if procedure == "IS Full" then
        var sy = 0.0; var k = 0
        while k < nLoc do { sy += y.atD(idxs(k), 0); k += 1 }
        val mu = sy / nLoc
        var see = 0.0; var syy = 0.0; k = 0
        while k < nLoc do
          val i = idxs(k)
          val e = residuals.atD(i, 0); see += e * e
          val d = y.atD(i, 0) - mu;   syy += d * d
          k += 1
        1.0 - see / syy
      else
        var see = 0.0; var ssT = 0.0; var k = 0
        while k < nLoc do
          val i = idxs(k)
          val e = residuals.atD(i, 0);          see += e * e
          val d = y.atD(i, 0) - rollfore.atD(i, 0); ssT += d * d
          k += 1
        if ssT != 0.0 then 1.0 - see / ssT else Double.NaN

    val encStat =
      if procedure == "OOS Recursive" then
        encnew(selectRows(rollfore, loc), selectRows(residuals, loc))
      else Double.NaN

    val alpha: Option[MatD] =
      if procedure == "IS Full" && hasNan then zFinal.map(_ => nanMat(N, 1))
      else if procedure == "IS Full" then
        zFinal.map { zf =>
          // J(T)/J(N) products expressed as centering — the former dense T×T
          // jMat matmul here dominated the whole IS Full timing
          val XtJt = centerColumns(Xn).T                 // Xn'·J(T)
          val Wxz  = centerColumns(XtJt *@ zf)           // J(N)·Xn'·J(T)·zf
          val Sxx  = XtJt *@ Xn
          Wxz *@ (Wxz.T *@ Sxx *@ Wxz).inverse *@ Wxz.T *@ (XtJt *@ y)
        }
      else None

    // ── Asymptotic variance (IS Full only) ───────────────────────────────────
    val avarests: Option[AvarEstimates] =
      if computeAvar && procedure == "IS Full" && hasNan then
        zFinal.map(_ => AvarEstimates(nanMat(N, N), nanMat(T, T)))
      else if computeAvar && procedure == "IS Full" then
        zFinal.map { zf =>
          // Every J(T)/J(N) factor expressed as centering (see jMat identity note);
          // groupings preserve the original left-to-right evaluation order
          val Xc       = centerColumns(Xn)               // J(T)·Xn      (T×N)
          val Zc       = centerColumns(zf)               // J(T)·zf      (T×L)
          val XtJtZ    = Xc.T *@ zf                      // Xn'·J(T)·zf  (N×L)
          val ZtJtXnJn = centerRows(Zc.T *@ Xn)          // zf'·J(T)·Xn·J(N)  (L×N)
          val XtJtXnJn = centerRows(Xc.T *@ Xn)          // Xn'·J(T)·Xn·J(N)  (N×N)
          val a  = XtJtZ * (1.0 / T)
          val b  = (ZtJtXnJn *@ XtJtXnJn *@ XtJtZ) * (math.pow(T, -3) * math.pow(N, -2))
          val c  = ZtJtXnJn * (1.0 / T / N)
          val omegaA = centerColumns(a) *@ b.inverse *@ c   // J(N)·a·b⁻¹·c
          val Xm = Xn.sum(0) / T.toDouble
          var tmp = MatD.zeros(N, N)
          for ti <- 0 until T do
            val xrow = Xn(ti, ::) - Xm
            tmp = tmp + xrow.T *@ xrow * (math.pow(residuals(ti, 0), 2) / T)
          val alphaAvar = omegaA *@ tmp *@ omegaA.T
          AvarEstimates(
            alpha     = alphaAvar,
            forecasts = Xc *@ alphaAvar *@ Xc.T * math.pow(N, -2))  // J(T)·Xn·αA·Xn'·J(T)
        }
      else None

    Tprf3Result(
      forecasts = forecasts,
      residuals = residuals,
      rSquared = rsq,
      encnew = encStat,
      rollfore = rollfore,
      alpha = alpha,
      avar = avarests,
    )

  /** Forecasts only — simplified wrapper around estimate3prf. `pls` comes before `rollwin`
   *  here, the reverse of [[estimate3prf]]: pass `rollwin` and `refit` by name. */
  def forecast3prf(
    y:         MatD,
    X:         MatD,
    Z:         Either[Int, MatD],
    procedure: String     = "IS Full",
    window:    (Int, Int) = (0, 1),
    mintrain:  (Int, Int) = (-1, 0),
    pls:       Boolean    = false,
    rollwin:   (Int, Int, Int) = (30, 20, 0),
    refit:     Int        = 1,
  ): MatD =
    estimate3prf(y, X, Z, procedure, window, mintrain, rollwin, pls, refit = refit).forecasts

  // ── Smoke test ──────────────────────────────────────────────────────────────
  def main(args: Array[String]): Unit =
    Mat.setSeed(42)
    val T = 200; val N = 30; val L = 2
    val X = MatD.randn(T, N)
    val y = MatD.randn(T, 1)
    val Z = MatD.randn(T, L)

    // IS Full
    val rf: Tprf3Result = t3prf(y, X, Z)
    val rc: Tprf3Result = tprfClosedForm(y, X, Z)
    val r3: Tprf3Result = estimate3prf(y, X, Right(Z), procedure = "IS Full")

    printf("t3prf          R²=%.4f  yhat[0]=%.6f  adjR²=%.4f  phi:%dx%d  sigma:%dx%d\n",
      rf.rSquared, rf.y_hat(0, 0), rf.adjRsq, rf.phi.rows, rf.phi.cols, rf.sigma.rows, rf.sigma.cols)
    printf("tprfClosedForm R²=%.4f  yhat[0]=%.6f\n", rc.rSquared, rc.y_hat(0, 0))
    printf("estimate3prf   R²=%.4f  yhat[0]=%.6f\n", r3.rSquared, r3.forecasts(0, 0))

    // Autoproxy IS Full
    val r4 = estimate3prf(y, X, Left(2), procedure = "IS Full")
    printf("Autoproxy   R²=%.4f  yhat[0]=%.6f\n", r4.rSquared, r4.forecasts(0, 0))

    // OOS Recursive
    val r5 = estimate3prf(y, X, Right(Z), procedure = "OOS Recursive", mintrain = (100, 0))
    val nFore = (0 until T).count(i => !r5.forecasts(i, 0).isNaN)
    printf("OOS Rec     R²=%.4f  n_forecasts=%d\n", r5.rSquared, nFore)
}
