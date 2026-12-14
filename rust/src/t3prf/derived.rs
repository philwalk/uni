//! The members Scala's `Tprf3Result` derives from its fields and from the copies of `X`, `y` and
//! `Z` it carries (its `TprfResult` parent's included), each a method computed when called, in
//! Scala's operations and order: `MatD`'s, as Scala's are `Mat`'s.

use std::fmt;

use ndarray::Array2;
use ndarray::s;

use super::Tprf3Result;
use super::lm::arr;
use super::lm::mat;
use crate::error::Error;
use crate::udata::MatD;
use crate::udata::big::java_double_to_string;

/// Scala's `centerColumns`: each column less its mean, `J(rows)·m`.
fn center_columns(m: &MatD) -> MatD {
    m - &(m.sumAxis(0) / m.rows() as f64)
}

/// Scala's `withIntercept`: `[1 | m]`.
fn with_intercept(m: &MatD) -> MatD {
    MatD::hstack(&[&MatD::ones(m.rows(), 1), m])
}

/// Java's `Double.toString`, the non-finite values included.
fn java_string(d: f64) -> String {
    if d.is_nan() {
        "NaN".to_owned()
    } else if d.is_infinite() {
        if d > 0.0 { "Infinity" } else { "-Infinity" }.to_owned()
    } else {
        java_double_to_string(d)
    }
}

impl Tprf3Result {
    /// Scala's `y_hat`: the forecasts.
    #[must_use]
    pub fn y_hat(&self) -> &Array2<f64> {
        &self.forecasts
    }

    /// Scala's `n`: the rows of [`X`](Self::X); 0 from the procedures, which carry no `X`.
    #[must_use]
    pub fn n(&self) -> usize {
        self.X.nrows()
    }

    /// Scala's `df`: the proxies, the columns of [`Z`](Self::Z); 0 from the procedures.
    #[must_use]
    pub fn df(&self) -> f64 {
        self.Z.ncols() as f64
    }

    /// Scala's `rss`: the sum of the squared residuals, in NumPy's pairwise order; NaN when a
    /// residual is missing (any row an out-of-sample procedure does not forecast).
    #[must_use]
    pub fn rss(&self) -> f64 {
        mat(&self.residuals).power(2).sum()
    }

    /// Scala's `adjRsq`: R² adjusted for the proxies, `1 − (1 − R²)(n − 1)/(n − df − 1)`; 0 when
    /// `n ≤ df + 1`, so always 0 from the procedures.
    #[must_use]
    pub fn adjRsq(&self) -> f64 {
        let (n, df) = (self.n() as f64, self.df());
        if n <= df + 1.0 {
            0.0
        } else {
            1.0 - (1.0 - self.r_squared) * (n - 1.0) / (n - df - 1.0)
        }
    }

    /// Scala's `coefficients`: the pass-3 slopes, [`beta3`](Self::beta3) without its intercept
    /// (L×1); `beta3` itself when it has one row, and 0×0 without it (the procedures).
    #[must_use]
    pub fn coefficients(&self) -> Array2<f64> {
        match &self.beta3 {
            Some(b) if b.nrows() > 1 => b.slice(s![1.., ..]).to_owned(),
            Some(b) => b.clone(),
            None => Array2::zeros((0, 0)),
        }
    }

    /// Scala's `intercept`: the pass-3 intercept, `beta3`'s first element; NaN without `beta3`.
    #[must_use]
    pub fn intercept(&self) -> f64 {
        self.beta3
            .as_ref()
            .and_then(|b| b.get((0, 0)).copied())
            .unwrap_or(f64::NAN)
    }

    /// Scala's `pass1columnsRsquared`: each predictor's R² in pass 1, `1 − Σ(X − [1 Z]·phiHat)² /
    /// Σ(X − X̄)²` down its column of [`X`](Self::X) (0 when the column does not vary), N long;
    /// empty without `phiHat` (the procedures). Missing where the column or the proxies hold a
    /// missing value. All missing for a result whose `X`, `Z` and `phiHat` disagree in shape,
    /// where Scala throws.
    #[must_use]
    pub fn pass1columnsRsquared(&self) -> Vec<f64> {
        if self.phiHat.nrows() == 0 {
            return Vec::new();
        }
        let (t, n) = self.X.dim();
        if self.Z.nrows() != t || self.phiHat.dim() != (self.Z.ncols() + 1, n) {
            return vec![f64::NAN; n];
        }
        let x = mat(&self.X);
        let fitted = with_intercept(&mat(&self.Z)).matmul(&mat(&self.phiHat));
        let col_means = x.sumAxis(0) / t as f64;
        let rss = (&x - &fitted).power(2).sumAxis(0);
        let sst = (&x - &col_means).power(2).sumAxis(0);
        (0..n)
            .map(|i| {
                let s = sst.at(0, i);
                if s == 0.0 {
                    0.0
                } else {
                    1.0 - rss.at(0, i) / s
                }
            })
            .collect()
    }

    /// Scala's `estimateYhat`: the forecast for one held-out predictor row, already scaled as
    /// [`X`](Self::X) is, given as a row (1×N) or a column (N×1): its factors from
    /// `([1 phi]'[1 phi])⁻¹[1 phi]'x`, then `[1 factors]·beta3`. NaN without `phi` or `beta3` (the
    /// procedures) and when the row holds a missing value; NaN too where Scala throws: a row of
    /// the wrong length or shape, or an exactly zero pivot in `[1 phi]'[1 phi]`.
    #[must_use]
    pub fn estimateYhat(&self, oos: &Array2<f64>) -> f64 {
        let Some(beta3) = self.beta3.as_ref() else {
            return f64::NAN;
        };
        if self.phi.nrows() == 0 || self.coefficients().nrows() == 0 {
            return f64::NAN;
        }
        let oos_col = if oos.nrows() == 1 {
            oos.t().to_owned()
        } else {
            oos.clone()
        };
        if oos_col.dim() != (self.phi.nrows(), 1) || beta3.ncols() == 0 {
            return f64::NAN;
        }
        let design_phi = with_intercept(&mat(&self.phi));
        let Ok(inv) = design_phi.T().matmul(&design_phi).inverse() else {
            return f64::NAN;
        };
        let b = arr(&inv.matmul(&design_phi.T().matmul(&mat(&oos_col))));
        let sigma = mat(&b.slice(s![1.., ..]).t().to_owned());
        let design = MatD::hstack(&[&MatD::ones(1, 1), &sigma]);
        if design.cols() != beta3.nrows() {
            return f64::NAN;
        }
        design.matmul(&mat(beta3)).at(0, 0)
    }

    /// Scala's `degreesOfFreedom`: the trace of `U·U'`, `U` the left singular vectors (economy
    /// SVD) of the hat matrix `Wxz(Wxz'·Sxx·Wxz)⁻¹Wxz'·X'J(T)` with its columns centred, where
    /// `Wxz = J(N)·X'·J(T)·Z` and `Sxx = X'·J(T)·X`; 0 from the procedures. The SVD is the
    /// crate's own, so the value agrees with Scala's LAPACK to rounding.
    ///
    /// # Errors
    /// Where Scala throws: [`Error::SingularMatrix`] when `Wxz'·Sxx·Wxz` meets an exactly zero
    /// pivot, [`Error::InvalidInput`] when a missing value reaches the SVD (any missing value in
    /// `X` or `Z`), and [`Error::DimensionMismatch`] when `X` and `Z` disagree in rows.
    pub fn degreesOfFreedom(&self) -> Result<f64, Error> {
        let (t, n) = self.X.dim();
        if self.Z.nrows() != t {
            return Err(Error::DimensionMismatch {
                expected: format!("Z with {t} rows"),
                actual: format!("Z {}x{}", self.Z.nrows(), self.Z.ncols()),
            });
        }
        if t == 0 || n == 0 {
            // The hat matrix is empty, and so its trace, unless proxies make Wxz'·Sxx·Wxz an
            // L×L matrix of zeros.
            return if self.Z.ncols() == 0 {
                Ok(0.0)
            } else {
                Err(Error::SingularMatrix(format!(
                    "degreesOfFreedom: X is {t}x{n}, so Wxz'·Sxx·Wxz is zero"
                )))
            };
        }
        let x = mat(&self.X);
        let xtjt = center_columns(&x).T(); //                        X'·J(T)               (N×T)
        let wxz = center_columns(&xtjt.matmul(&mat(&self.Z))); //    J(N)·X'·J(T)·Z        (N×L)
        let sxx = xtjt.matmul(&x); //                                X'·J(T)·X             (N×N)
        let core = wxz.T().matmul(&sxx).matmul(&wxz).inverse()?; //                        (L×L)
        let hat_x = wxz.matmul(&core).matmul(&wxz.T()).matmul(&xtjt); //                   (N×T)
        let centered = center_columns(&hat_x);
        if centered.flatten().iter().any(|v| v.is_nan()) {
            return Err(Error::InvalidInput(
                "degreesOfFreedom: a missing value in X or Z reaches the SVD".to_owned(),
            ));
        }
        let (u, _, _) = centered.svd();
        Ok(u.matmul(&u.T()).trace())
    }
}

/// Scala's `toString`: `Tprf3Result(R²=…, n=…, df=…, residuals=(T,1), y_hat=(T,1))`, the numbers
/// as Java prints them.
impl fmt::Display for Tprf3Result {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        let (rr, rc) = self.residuals.dim();
        let (fr, fc) = self.forecasts.dim();
        write!(
            f,
            "Tprf3Result(R²={}, n={}, df={}, residuals=({rr},{rc}), y_hat=({fr},{fc}))",
            java_string(self.r_squared),
            self.n(),
            java_string(self.df())
        )
    }
}

#[cfg(test)]
mod tests {
    use ndarray::Array2;

    use super::java_string;
    use crate::t3prf::Tprf3Result;

    /// A result as the procedures leave it: no pass state and no copies of the inputs.
    fn bare(t: usize, r_squared: f64) -> Tprf3Result {
        Tprf3Result {
            forecasts: Array2::zeros((t, 1)),
            residuals: Array2::zeros((t, 1)),
            r_squared,
            rollfore: Array2::zeros((t, 1)),
            encnew: f64::NAN,
            alpha: None,
            avar: None,
            beta3: None,
            phi: Array2::zeros((0, 0)),
            sigma: Array2::zeros((0, 0)),
            phiHat: Array2::zeros((0, 0)),
            X: Array2::zeros((0, 0)),
            y: Array2::zeros((0, 0)),
            Z: Array2::zeros((0, 0)),
        }
    }

    #[test]
    fn prints_as_scala() {
        let shown = [f64::NAN, f64::INFINITY, f64::NEG_INFINITY, 2.0, 0.009_144_6].map(java_string);
        assert_eq!(shown, ["NaN", "Infinity", "-Infinity", "2.0", "0.0091446"]);
        assert_eq!(
            bare(4, f64::NAN).to_string(),
            "Tprf3Result(R²=NaN, n=0, df=0.0, residuals=(4,1), y_hat=(4,1))"
        );
    }

    /// Scala's members on a result without pass state, as the procedures give.
    #[test]
    fn members_without_pass_state() {
        let r = bare(4, 0.25);
        assert_eq!((r.n(), r.df(), r.adjRsq(), r.rss()), (0, 0.0, 0.0, 0.0));
        assert_eq!(r.coefficients().dim(), (0, 0));
        assert!(r.intercept().is_nan() && r.pass1columnsRsquared().is_empty());
        assert_eq!(r.degreesOfFreedom().ok(), Some(0.0));
        assert!(r.estimateYhat(&Array2::zeros((1, 3))).is_nan());
        assert!(std::ptr::eq(r.y_hat(), &r.forecasts));
    }

    /// Shapes that disagree, possible only in a result built by hand: NaN or an error where Scala
    /// throws, never a panic.
    #[test]
    fn disagreeing_shapes() {
        let mut r = bare(6, 0.5);
        r.X = Array2::from_shape_fn((6, 3), |(i, j)| (i * 3 + j) as f64 * 0.37 % 1.3);
        r.Z = Array2::from_shape_fn((5, 2), |(i, j)| (i + 2 * j) as f64);
        r.phi = Array2::ones((3, 2));
        r.phiHat = Array2::ones((3, 3));
        r.beta3 = Some(Array2::ones((3, 1)));
        assert!(r.degreesOfFreedom().is_err());
        assert!(r.pass1columnsRsquared().iter().all(|v| v.is_nan()));
        assert!(r.estimateYhat(&Array2::ones((1, 4))).is_nan());
        assert!(r.estimateYhat(&Array2::ones((3, 2))).is_nan());
    }
}
