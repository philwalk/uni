//! Scala's `Tprf3.Lm`: ordinary least squares that drops its incomplete rows, the regression
//! `tprfClosedForm` runs for each predictor in pass 1 and each row in pass 2.

use ndarray::Array2;
use ndarray::s;

use super::batched::Chol;
use crate::error::Error;
use crate::np::linalg::lstsq;
use crate::udata::MatD;

/// Scala's `Lm(y, X, addIntercept)`: OLS of `y` on `x` (with a leading column of ones when
/// `addIntercept`), fitted by the normal equations `(X'X)⁻¹·X'y` over the rows where column 0 of
/// `y` and every column of `x` hold a value. Fewer rows kept than coefficients, or normal
/// equations rank deficient to working precision, take the minimum-norm solution,
/// [`np::linalg::lstsq`](crate::np::linalg::lstsq), as Scala's does. Every
/// member describes that fit, in Scala's operations and order.
#[derive(Debug, Clone)]
pub struct Lm {
    /// The rows the fit kept.
    pub nObs: usize,
    /// The columns of `x`.
    pub nCols: usize,
    /// The coefficients: `nCols`, plus one for the intercept.
    pub nParams: usize,
    /// The intercept; 0 without one.
    pub intercept_: f64,
    /// (nCols × k) the slopes, one column per column of `y`.
    pub coef_: Array2<f64>,
    /// `1 − Σe²/Σ(y − ȳ)²` over the kept rows; 0 when `y` does not vary there.
    pub rSquared: f64,
    /// `nObs − nParams`.
    pub dfResid: i64,
    /// `rSquared` adjusted for `dfResid`; 0 when `dfResid` is not positive or one row was kept.
    pub adjRs: f64,
    /// (nParams × k) every coefficient, the intercept first: Scala's `private[uni]` `beta`.
    pub(super) beta: Array2<f64>,
}

/// `m`'s elements in a `MatD` of its shape.
pub(super) fn mat(m: &Array2<f64>) -> MatD {
    MatD::create(m.iter().copied().collect(), m.nrows(), m.ncols())
}

/// `m`'s elements in an `Array2` of its shape.
pub(super) fn arr(m: &MatD) -> Array2<f64> {
    Array2::from_shape_fn(m.shape(), |(i, j)| m.at(i, j))
}

/// Rows `rows` of `m`, in order.
fn select_rows(m: &Array2<f64>, rows: &[usize]) -> MatD {
    let data = rows.iter().flat_map(|&r| m.row(r).to_vec()).collect();
    MatD::create(data, rows.len(), m.ncols())
}

impl Lm {
    /// The fit of `y` (T×k, usually k = 1) on `x` (T×N). Scala's `addIntercept` defaults to
    /// `true`.
    ///
    /// # Errors
    /// [`Error::DimensionMismatch`] when `y` has not `x`'s rows or has no column,
    /// [`Error::SingularMatrix`] when the normal equations meet an exactly zero pivot (no row
    /// kept for one coefficient or more among them), and [`Error::InvalidInput`] when a
    /// minimum-norm fit meets an infinity in `x`: Scala throws in each.
    pub fn new(y: &Array2<f64>, x: &Array2<f64>, addIntercept: bool) -> Result<Self, Error> {
        if y.nrows() != x.nrows() || y.ncols() == 0 {
            return Err(Error::DimensionMismatch {
                expected: format!("y with {} rows and a column", x.nrows()),
                actual: format!("y {}x{}", y.nrows(), y.ncols()),
            });
        }
        let valid: Vec<usize> = (0..x.nrows())
            .filter(|&i| !y[[i, 0]].is_nan() && x.row(i).iter().all(|v| !v.is_nan()))
            .collect();
        let (yf, xf) = if valid.len() == x.nrows() {
            (mat(y), mat(x))
        } else {
            (select_rows(y, &valid), select_rows(x, &valid))
        };
        let (n_obs, n_cols) = xf.shape();
        let xaug = if addIntercept {
            MatD::hstack(&[&MatD::ones(n_obs, 1), &xf])
        } else {
            xf
        };
        let n_params = xaug.cols();
        let xtx = xaug.T().matmul(&xaug);
        let deficient = n_obs > 0 && (n_obs < n_params || Chol::new(arr(&xtx).view()).is_err());
        let beta = if deficient {
            if xaug.flatten().iter().any(|v| !v.is_finite()) {
                return Err(Error::InvalidInput(
                    "lstsq: a holds a NaN or an infinity".to_string(),
                ));
            }
            lstsq(&xaug, &yf).0
        } else {
            let xty = xaug.T().matmul(&yf);
            xtx.inverse()?.matmul(&xty)
        };
        let resid = &yf - &xaug.matmul(&beta);
        let rss = resid.power(2).sum();
        let ybar = yf.mean();
        let ssy = (&yf - ybar).power(2).sum();
        let r_squared = if ssy == 0.0 { 0.0 } else { 1.0 - rss / ssy };
        let df_resid = n_obs as i64 - n_params as i64;
        let adj_rs = if df_resid <= 0 || n_obs <= 1 {
            0.0
        } else {
            1.0 - (1.0 - r_squared) * (n_obs as f64 - 1.0) / df_resid as f64
        };
        let beta = arr(&beta);
        let (intercept, coef) = if addIntercept {
            (beta[[0, 0]], beta.slice(s![1.., ..]).to_owned())
        } else {
            (0.0, beta.clone())
        };
        Ok(Self {
            nObs: n_obs,
            nCols: n_cols,
            nParams: n_params,
            intercept_: intercept,
            coef_: coef,
            rSquared: r_squared,
            dfResid: df_resid,
            adjRs: adj_rs,
            beta,
        })
    }
}

#[cfg(test)]
mod tests {
    use ndarray::Array2;
    use ndarray::array;

    use super::Lm;

    fn col(v: &[f64]) -> Array2<f64> {
        Array2::from_shape_fn((v.len(), 1), |(i, _)| v[i])
    }

    /// Scala's values on the same inputs, printed by `Lm` there.
    #[test]
    fn matches_scala_on_small_fits() {
        let xs = col(&[1.0, 2.0, 3.0, 4.0, 5.0]);
        let m = Lm::new(&col(&[3.0, 5.0, 7.0, 9.0, 11.0]), &xs, true).expect("exact");
        assert_eq!((m.nObs, m.nCols, m.nParams, m.dfResid), (5, 1, 2, 3));
        assert_eq!((m.rSquared, m.adjRs), (1.0, 1.0));
        assert!((m.intercept_ - 1.0).abs() < 1e-12 && (m.coef_[[0, 0]] - 2.0).abs() < 1e-12);

        let m = Lm::new(&col(&[2.0, 4.0, 6.0, 8.0, 10.0]), &xs, false).expect("no intercept");
        assert_eq!((m.nParams, m.intercept_, m.dfResid), (1, 0.0, 4));
        assert!((m.coef_[[0, 0]] - 2.0).abs() < 1e-12);

        let m = Lm::new(
            &col(&[3.0, 5.5, 7.0, 9.0, 11.0]),
            &col(&[1.0, 2.0, f64::NAN, 4.0, 5.0]),
            true,
        )
        .expect("x NaN row");
        assert_eq!((m.nObs, m.dfResid), (4, 2));
        for (got, want) in [
            (m.intercept_, 1.275_000_000_000_002_1),
            (m.coef_[[0, 0]], 1.950_000_000_000_001),
            (m.rSquared, 0.995_744_680_851_063_8),
            (m.adjRs, 0.993_617_021_276_595_8),
        ] {
            assert!((got - want).abs() <= 1e-12 * want.abs(), "{got} vs {want}");
        }

        let m = Lm::new(&col(&[3.0, 5.0]), &col(&[1.0, 2.0]), true).expect("dfResid 0");
        assert_eq!((m.dfResid, m.adjRs, m.rSquared), (0, 0.0, 1.0));

        let m = Lm::new(&col(&[5.0, 5.0, 5.0]), &col(&[1.0, 2.0, 3.0]), true).expect("constant");
        assert_eq!((m.rSquared, m.adjRs, m.dfResid), (0.0, -1.0, 1));
    }

    /// No columns: the intercept alone, or nothing at all, as Scala fits them.
    #[test]
    fn fits_without_columns() {
        let m = Lm::new(&col(&[3.0, 5.0]), &Array2::zeros((2, 0)), false).expect("empty");
        assert_eq!((m.nObs, m.nCols, m.nParams, m.dfResid), (2, 0, 0, 2));
        assert_eq!((m.intercept_, m.rSquared, m.adjRs), (0.0, -16.0, -7.5));
        assert_eq!(m.coef_.dim(), (0, 1));
        let m = Lm::new(&col(&[3.0, 5.0, 4.0]), &Array2::zeros((3, 0)), true).expect("mean");
        assert_eq!(
            (m.nParams, m.intercept_, m.rSquared, m.adjRs),
            (1, 4.0, 0.0, 0.0)
        );
    }

    /// Scala checks only the first column of `y` for a missing value and fits every column.
    #[test]
    fn two_target_columns() {
        let y = array![[3.0, 1.0], [5.0, f64::NAN], [7.1, 2.0], [9.0, 0.5]];
        let m = Lm::new(&y, &col(&[1.0, 2.0, 3.0, 4.0]), true).expect("two columns");
        assert_eq!((m.nObs, m.coef_.dim()), (4, (1, 2)));
        assert!((m.coef_[[0, 0]] - 2.01).abs() < 1e-12 && m.coef_[[0, 1]].is_nan());
        assert!(m.rSquared.is_nan() && m.adjRs.is_nan());
    }

    /// Fewer rows than coefficients: the minimum-norm solution, `aᵀ(aaᵀ)⁻¹y`.
    #[test]
    fn takes_the_minimum_norm_fit_below_one_row_per_coefficient() {
        let m = Lm::new(&col(&[3.0, f64::NAN]), &col(&[2.0, 1.0]), true).expect("one row");
        assert_eq!((m.nObs, m.nParams, m.dfResid, m.adjRs), (1, 2, -1, 0.0));
        for (got, want) in [(m.intercept_, 0.6), (m.coef_[[0, 0]], 1.2)] {
            assert!((got - want).abs() < 1e-14, "{got} vs {want}");
        }
        let x2 = array![[1.0, 2.0], [2.0, 0.5]];
        let m = Lm::new(&col(&[3.0, 4.0]), &x2, true).expect("two rows");
        for (got, want) in [
            (m.intercept_, 11.75 / 15.5),
            (m.coef_[[0, 0]], 23.75 / 15.5),
            (m.coef_[[1, 0]], 5.5 / 15.5),
        ] {
            assert!((got - want).abs() < 1e-14, "{got} vs {want}");
        }
        assert_eq!((m.rSquared, m.dfResid), (1.0, -1));
    }

    /// Where Scala throws: no row kept, an infinity in a minimum-norm fit, a wrong shape.
    #[test]
    fn refuses_no_row_and_bad_shapes() {
        let x = col(&[1.0, 2.0]);
        assert!(Lm::new(&col(&[f64::NAN, f64::NAN]), &x, true).is_err());
        assert!(Lm::new(&col(&[f64::NAN, f64::NAN]), &x, false).is_err());
        assert!(Lm::new(&col(&[3.0, f64::NAN]), &col(&[f64::INFINITY, 2.0]), true).is_err());
        assert!(Lm::new(&col(&[3.0, 5.0, 7.0]), &x, true).is_err());
        assert!(Lm::new(&Array2::zeros((2, 0)), &x, true).is_err());
    }
}
