#!/usr/bin/env python3
"""
Three-Pass Regression Filter (Kelly & Pruitt, 2015)
Vectorized implementation: batch lstsq replaces per-column/per-row loops.

Identical API to tprf3.py; optional n_jobs parameter enables parallel OOS
via ThreadPoolExecutor (numpy lstsq releases the GIL, so threads provide
genuine parallelism without the overhead of process pickling).

Reference: Kelly, Bryan and Seth Pruitt (2015):
  "The Three-Pass Regression Filter: A New Approach to Forecasting
   Using Many Predictors," Journal of Econometrics.
"""

import warnings

import numpy as np
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass, field
from typing import Optional, Union
import os


# ---------------------------------------------------------------------------
# Output structures
# ---------------------------------------------------------------------------

@dataclass
class PointEstimates:
    """Point estimates returned by estimate3prf_fast."""
    forecasts: np.ndarray          # (T, 1) forecast series
    ferrors:   np.ndarray          # (T, 1) forecast errors
    rsquare:   float               # R² vs. rolling mean (can be negative OOS)
    encnew:    float = np.nan      # ENC-NEW stat (OOS Recursive only)
    rollfore:  np.ndarray = field(
        default_factory=lambda: np.full((1, 1), np.nan)
    )                              # (T, 1) rolling historical mean forecasts
    alpha:     Optional[np.ndarray] = None   # (N, 1) IS Full predictor coefficients


@dataclass
class AvarEstimates:
    """Asymptotic variance estimates (IS Full only)."""
    alpha:     np.ndarray    # (N, N) asymp. covariance of alpha
    forecasts: np.ndarray    # (T, T) asymp. covariance of forecasts


# ---------------------------------------------------------------------------
# Internal helpers
# ---------------------------------------------------------------------------

# The K&P centering matrix J(n) = I_n - (1/n)·1·1' is never built explicitly:
# J(rows) @ M subtracts column means and M @ J(cols) subtracts row means,
# which is O(rows·cols) instead of O(rows²·cols).

def _center_cols(M: np.ndarray) -> np.ndarray:
    """J(M.rows) @ M — subtract column means."""
    return M - M.mean(axis=0, keepdims=True)


def _center_rows(M: np.ndarray) -> np.ndarray:
    """M @ J(M.cols) — subtract row means."""
    return M - M.mean(axis=1, keepdims=True)


def _nanstd_cols(X: np.ndarray) -> np.ndarray:
    """Column-wise sample std dev ignoring NaN; returns (1, N) row.
    Columns with std = 0 are set to 1 to avoid division by zero."""
    with warnings.catch_warnings():
        warnings.simplefilter("ignore", RuntimeWarning)
        s = np.nanstd(X, axis=0, ddof=1)
        s[(s == 0) | (np.nanmax(X, axis=0) == np.nanmin(X, axis=0))] = np.nan
    return s.reshape(1, -1)


def _std_cols(X: np.ndarray, has_nan: bool) -> np.ndarray:
    """Column-wise sample std dev; returns (1, N) row. Columns with std = 0 are
    set to 1 to avoid division by zero. Uses the much faster NaN-free `std` path
    when the data has no NaNs (detected once per call); only falls back to the
    `nanstd` machinery when NaNs are actually present."""
    if has_nan:
        return _nanstd_cols(X)
    s = X.std(axis=0, ddof=1)
    # constant means equal values: their mean need not round back to them, so
    # the computed std can be about 1e-16 of the level instead of 0
    s[(s == 0) | (X.max(axis=0) == X.min(axis=0))] = np.nan
    return s.reshape(1, -1)


def _varying(X: np.ndarray, oos: Optional[np.ndarray], has_nan: bool):
    """X and the held-out row scaled to unit std, without the columns that are
    constant over X: such a column is left out of the fit. The third value is
    the (1, N) std, NaN for a column left out."""
    sd = _std_cols(X, has_nan)
    ok = ~np.isnan(sd.ravel())
    if ok.all():
        return X / sd, None if oos is None else oos / sd, sd
    return X[:, ok] / sd[:, ok], None if oos is None else oos[:, ok] / sd[:, ok], sd


def _col_mean(v: np.ndarray, has_nan: bool) -> float:
    """Mean of a column vector, skipping the `nanmean` overhead when NaN-free."""
    return float(np.nanmean(v)) if has_nan else float(v.mean())


def _ols(A: np.ndarray, Y: np.ndarray) -> np.ndarray:
    """Least-squares solution of A·B = Y via the normal equations.

    The 3PRF design matrices have only L+1 columns (typically 3), so AᵀA is a
    tiny SPD matrix and `solve` is several times faster than the SVD driver in
    `np.linalg.lstsq`. For full-rank, well-conditioned designs the result is
    identical to lstsq to machine precision; if AᵀA is exactly singular (a
    rank-deficient design), `solve` raises and we fall back to the rank-revealing
    `lstsq(rcond=None)` to preserve the original minimum-norm behaviour."""
    AtA = A.T @ A
    AtY = A.T @ Y
    try:
        return np.linalg.solve(AtA, AtY)
    except np.linalg.LinAlgError:
        return np.linalg.lstsq(A, Y, rcond=None)[0]


def _solve_normal(AtA: np.ndarray, AtY: np.ndarray) -> np.ndarray:
    """`_ols` for callers that already hold the cross-products `AᵀA` and `AᵀY`.

    The OOS windows below build those by downdating full-sample quantities, so
    the design matrix `A` is never assembled and the `lstsq(A, Y)` fallback in
    `_ols` is not available. The degenerate branch resolves the normal system
    instead; for a rank-deficient design that picks a different least-squares
    solution than `_ols` would, which only matters in a regime where the
    forecast is meaningless anyway."""
    try:
        return np.linalg.solve(AtA, AtY)
    except np.linalg.LinAlgError:
        return np.linalg.lstsq(AtA, AtY, rcond=None)[0]


@dataclass(frozen=True)
class _FullSample:
    """Full-sample quantities shared read-only across the windows of an OOS run.

    Every window of OOS Recursive and OOS Cross Val keeps all rows but one
    contiguous block — the suffix `[end, T)` for Recursive, an interior block for
    Cross Val — so its pass-1 cross products are the full-sample ones minus that
    block's contribution. That makes pass 1 an O(drop·N·L) downdate instead of an
    O(keep·N·L) product, which for a Cross Val window dropping a single row is
    the difference between O(N·L) and O(T·N·L)."""
    dZ:      np.ndarray   # [1 | Z]                (T, L+1)
    ZtZ:     np.ndarray   # dZᵀ·dZ                 (L+1, L+1)
    ZtX:     np.ndarray   # dZᵀ·Xn                 (L+1, N)
    col_sum: np.ndarray   # column sums of Xn      (N,)
    col_ssd: np.ndarray   # Σ(x − μ)² per column   (N,)


def _full_sample(Xn: np.ndarray, Z: np.ndarray) -> _FullSample:
    T = Xn.shape[0]
    dZ = np.column_stack([np.ones(T), Z])
    return _FullSample(
        dZ=dZ, ZtZ=dZ.T @ dZ, ZtX=dZ.T @ Xn,
        col_sum=Xn.sum(axis=0),
        col_ssd=((Xn - Xn.mean(axis=0)) ** 2).sum(axis=0),
    )


# Share of a column's whole-sample squared spread under which the downdate in
# _kept_inv_std is recomputed directly: the downdate carries a relative error
# near 1e-16 of the whole-sample figure, so above this share it keeps eight digits.
_DOWNDATE_FLOOR = 1e-8


def _kept_inv_std(Xn: np.ndarray, lo: int, hi: int, full: _FullSample) -> np.ndarray:
    """Reciprocal column std devs of the kept set (every row but `[lo, hi)`).

    Derived from the precomputed full-sample stats via

        Σ_kept(x − m_keep)² = (Σ_all(x − μ)² − Σ_drop(x − μ)²) − keep·(m_keep − μ)²

    an O(drop·N) downdate rather than an O(keep·N) pass. Cancellation is
    negligible while the kept set is the majority; when it is not, the direct
    recompute is cheap in that regime anyway, so take it. Not bit-identical to
    the two-pass form — expect ~1e-13 drift, the same trade the Scala and Rust
    implementations make."""
    rows = Xn.shape[0]
    keep = rows - (hi - lo)
    if keep < 2:
        return np.full(Xn.shape[1], np.nan)
    if keep * 2 < rows:
        kept = np.concatenate([Xn[:lo], Xn[hi:]]) if hi > lo else Xn
        return 1.0 / _std_cols(kept, False).ravel()

    mu       = full.col_sum / rows
    drop     = Xn[lo:hi]
    drop_sum = drop.sum(axis=0)
    drop_ssd = ((drop - mu) ** 2).sum(axis=0)
    mu_keep  = (full.col_sum - drop_sum) / keep
    shift    = mu_keep - mu
    ss = (full.col_ssd - drop_ssd) - keep * shift * shift
    # a kept spread this far under the whole column's is all cancellation, and a
    # column constant over the kept rows must read as constant: recompute those
    redo = ss <= _DOWNDATE_FLOOR * full.col_ssd
    s    = np.sqrt(np.where(redo, 0.0, ss) / (keep - 1))
    if redo.any():
        kept = np.concatenate([Xn[:lo, redo], Xn[hi:, redo]])
        s[redo] = _std_cols(kept, False).ravel()
    s[s == 0.0] = np.nan
    return 1.0 / s


def _pass1_downdated(full: _FullSample, Xn: np.ndarray, lo: int, hi: int,
                     inv_sd: np.ndarray) -> tuple[np.ndarray, np.ndarray]:
    """Pass-1 cross products for the kept set, and the scaled right-hand side.

    Column scaling commutes with the product pass 1 takes against X:

        Zᵀ·(X·D⁻¹) == (Zᵀ·X)·D⁻¹

    so the scaling lands on the (L+1)×N result instead of on a keep×N copy of X,
    and the normalised window is never materialised."""
    dz_drop = full.dZ[lo:hi]
    ZtZ = full.ZtZ - dz_drop.T @ dz_drop
    ZtX = full.ZtX - dz_drop.T @ Xn[lo:hi]
    return ZtZ, ZtX * inv_sd


def _dp_from_pass1(ZtZ: np.ndarray, ZtX: np.ndarray, N: int) -> np.ndarray:
    """[1 | Phi] — the pass-2 design, N×(L+1)."""
    return np.column_stack([np.ones(N), _solve_normal(ZtZ, ZtX)[1:].T])


def _rec_step(full: _FullSample, Xn: np.ndarray, y: np.ndarray,
              t: int, end: int, has_nan: bool) -> Optional[tuple[float, "_WindowModel"]]:
    """One OOS Recursive window: fit on the prefix `[0, end)`, forecast row `t`;
    returns the forecast and the window's model.

    The prefix is the full sample minus the suffix `[end, T)`, so pass 1 and the
    column std both come from downdating that block. Pass 2 runs in natural
    order — `dpᵀ·Xᵀ == (X·dp)ᵀ`, so the small end×(L+1) product is formed and
    transposed rather than materialising X's transpose — and the scaling rides on
    the N×(L+1) operand, since `(X·D⁻¹)·dp == X·(D⁻¹·dp)`."""
    T, N   = Xn.shape
    inv_sd = _kept_inv_std(Xn, end, T, full)
    if np.isnan(inv_sd).any():
        return None                      # a left-out column: the caller fits directly
    dp     = _dp_from_pass1(*_pass1_downdated(full, Xn, end, T, inv_sd), N)
    dps    = dp * inv_sd[:, None]
    AtA2   = dp.T @ dp

    Sigma = _solve_normal(AtA2, (Xn[:end] @ dps).T)[1:].T      # end×L
    dS    = np.column_stack([np.ones(end), Sigma])
    beta  = _solve_normal(dS.T @ dS, dS.T @ y[:end])

    sigma_t = _solve_normal(AtA2, (Xn[t:t + 1] @ dps).T)[1:]
    return (float(np.insert(sigma_t.ravel(), 0, 1.0) @ beta.ravel()),
            _WindowModel(dp, 1, beta, inv_sd.reshape(1, -1), None))


def _cv_step(full: _FullSample, Xn: np.ndarray, y: np.ndarray,
             t: int, lo: int, hi: int, has_nan: bool) -> Optional[tuple[float, float]]:
    """One OOS Cross Val window: fit outside `[lo, hi)`, forecast row `t`.

    X is never gathered. Pass 2 is a *cross-sectional* regression, independent
    per row, so running it over all T rows costs one extra row and yields the
    held-out row's design as a by-product — the forecast comes free and the only
    per-window gather is `L+1` wide instead of `N` wide."""
    T, N   = Xn.shape
    inv_sd = _kept_inv_std(Xn, lo, hi, full)
    if np.isnan(inv_sd).any():
        return None                      # a left-out column: the caller fits directly
    dp     = _dp_from_pass1(*_pass1_downdated(full, Xn, lo, hi, inv_sd), N)
    dps    = dp * inv_sd[:, None]
    AtA2   = dp.T @ dp

    Sigma = _solve_normal(AtA2, (Xn @ dps).T)[1:].T            # T×L, row t included
    if hi > lo:
        Sig_k = np.concatenate([Sigma[:lo], Sigma[hi:]])
        y_k   = np.concatenate([y[:lo], y[hi:]])
    else:
        Sig_k, y_k = Sigma, y

    dS   = np.column_stack([np.ones(Sig_k.shape[0]), Sig_k])
    beta = _solve_normal(dS.T @ dS, dS.T @ y_k)
    yhat = float(np.insert(Sigma[t], 0, 1.0) @ beta.ravel())
    return yhat, _col_mean(y_k, has_nan)


def _encnew(fore_err1: np.ndarray, fore_err2: np.ndarray) -> float:
    """Clark-McCracken (2001) ENC-NEW statistic."""
    e1, e2 = fore_err1.ravel(), fore_err2.ravel()
    loc = ~np.isnan(e1 + e2)
    P   = loc.sum()
    return float(P * np.nansum(e1[loc]**2 - e1[loc] * e2[loc]) / np.nansum(e2[loc]**2))


# ---------------------------------------------------------------------------
# Core vectorized engine  (X must already be column-normalised)
# ---------------------------------------------------------------------------

def _t3prf_core(
    y:     np.ndarray,
    X:     np.ndarray,          # pre-normalised (T, N)
    Z:     np.ndarray,          # proxy matrix  (T, L)
    oos_x: Optional[np.ndarray] = None,  # pre-normalised (1, N) OOS row
) -> tuple[np.ndarray, float]:
    """Vectorised 3-pass engine.  X (and oos_x) must already be column-normalised.

    Pass 1: lstsq([1|Z], X)   → Phi   (N×L)
    Pass 2: lstsq([1|Phi], Xᵀ) → Sigma (T×L)
    Pass 3: lstsq([1|Sigma], y) → beta, yhat
    """
    yhat, dP, beta = _t3prf_core_fit(y, X, Z)

    # OOS point forecast (reuse dP)
    yhatt = np.nan
    if oos_x is not None:
        sigma_t = _ols(dP, oos_x.T)[1:]
        yhatt = float(np.insert(sigma_t.ravel(), 0, 1.0) @ beta.ravel())

    return yhat, yhatt


def _t3prf_core_fit(y: np.ndarray, X: np.ndarray, Z: np.ndarray):
    """The three passes of `_t3prf_core` without a forecast: (yhat, [1|Phi], beta)."""
    T, N = X.shape

    # Pass 1  — normal-equations solve (L+1 columns ⇒ tiny AᵀA), see _ols
    dZ  = np.column_stack([np.ones(T), Z])
    Phi = _ols(dZ, X)[1:].T     # N×L

    # Pass 2
    dP  = np.column_stack([np.ones(N), Phi])
    Sigma = _ols(dP, X.T)[1:].T # T×L

    # Pass 3
    dS   = np.column_stack([np.ones(T), Sigma])
    beta = _ols(dS, y)
    yhat = dS @ beta
    return yhat, dP, beta


def _core_window(y: np.ndarray, Xw: np.ndarray, Z, autoproxy: bool, L: int,
                 oos_raw: np.ndarray, has_nan: bool) -> tuple[float, Optional["_WindowModel"]]:
    """One complete-data window on the batched engine: the forecast of the raw
    row `oos_raw` and the window's model (None without proxies to build)."""
    Xt, oos, sd = _varying(Xw, oos_raw, has_nan)
    if autoproxy:
        if L < 1:
            return np.nan, None
        r0 = y.copy()
        for _ in range(L):
            yhat, dP, beta = _t3prf_core_fit(y, Xt, r0)
            r0 = np.hstack([y - yhat, r0])
    else:
        _, dP, beta = _t3prf_core_fit(y, Xt, Z)
    sigma_t = _ols(dP, oos.T)[1:]
    f_t = float(np.insert(sigma_t.ravel(), 0, 1.0) @ beta.ravel())
    ok = ~np.isnan(sd.ravel())
    P = dP if ok.all() else np.full((Xw.shape[1], dP.shape[1]), np.nan)
    if not ok.all():
        P[ok] = dP
    return f_t, _WindowModel(P, 1, beta, 1.0 / sd, None)


def _t3prf_fast(
    y:     np.ndarray,
    X:     np.ndarray,
    Z:     np.ndarray,
    pls:   bool = False,
    oos_x: Optional[np.ndarray] = None,
) -> tuple[np.ndarray, float]:
    """Vectorised 3-pass with internal X normalisation (backward-compat wrapper)."""
    Xn, oos_x, _ = _varying(X, oos_x, True)
    return _t3prf_core(y, Xn, Z, oos_x)


# ---------------------------------------------------------------------------
# Masked engine: missing values and the pls form
# ---------------------------------------------------------------------------

def _masked_ols(R: np.ndarray, A: np.ndarray, min_obs: int) -> np.ndarray:
    """Each column of R regressed on A over the rows where that column and A
    are present; returns (p, K), a column NaN where fewer than `min_obs` rows.

    One batched solve of K small normal systems replaces K calls of lstsq: the
    Gram matrix of column k is Aᵀ·diag(m_k)·A, and with the rows of A laid out
    as their p² products that is one (K, n)·(n, p²) product for every k."""
    n, p  = A.shape
    K     = R.shape[1]
    ok_a  = ~np.isnan(A).any(axis=1)
    M     = ~np.isnan(R) & ok_a[:, None]
    A0    = np.where(ok_a[:, None], A, 0.0)
    R0    = np.where(M, R, 0.0)
    out   = np.full((p, K), np.nan)
    good  = M.sum(axis=0) >= min_obs
    if not good.any():
        return out
    Mg    = M[:, good].astype(float)
    outer = (A0[:, :, None] * A0[:, None, :]).reshape(n, p * p)
    G     = (Mg.T @ outer).reshape(-1, p, p)
    b     = R0[:, good].T @ A0
    try:
        out[:, good] = np.linalg.solve(G, b[:, :, None])[:, :, 0].T
    except np.linalg.LinAlgError:
        # a rank-deficient design: the minimum-norm solution, column by column
        for k in np.flatnonzero(good):
            rows = M[:, k]
            out[:, k] = np.linalg.lstsq(A[rows], R[rows, k], rcond=None)[0]
    return out


def _t3prf_masked(
    y:       np.ndarray,
    X:       np.ndarray,
    Z:       np.ndarray,
    pls:     bool = False,
    oos_x:   Optional[np.ndarray] = None,
    min_obs: int = 10,
) -> tuple[np.ndarray, float]:
    """The three passes of tprf3._t3prf, each regression dropping its own
    incomplete rows, with every pass batched through `_masked_ols`."""
    yhat, P, cut, beta, Xm = _t3prf_masked_fit(y, X, Z, pls, min_obs)
    yhatt = np.nan if oos_x is None else _masked_forecast(oos_x, P, cut, beta, Xm)
    return yhat, yhatt


def _masked_forecast(x: np.ndarray, P: np.ndarray, cut: int, beta: np.ndarray,
                     Xm: Optional[np.ndarray]) -> float:
    """Passes 2 and 3 of a fit for one scaled row x (1, N): P is pass 2's design,
    `cut` 1 when it carries an intercept column, Xm the pls form's column means."""
    row     = (x - Xm) if Xm is not None else x
    sigma_t = _masked_ols(row.T, P, P.shape[1] + 1)[cut:]
    return float(np.insert(sigma_t.ravel(), 0, 1.0) @ beta.ravel())


@dataclass(frozen=True)
class _WindowModel:
    """One window's fit, forecasting rows up to the next refit: pass 2's design
    over all N predictors (a NaN row for one left out), `cut` 1 when it carries an
    intercept column, the pass-3 coefficients, the window's reciprocal column std
    (1, N) and the pls form's column means."""
    P:    np.ndarray
    cut:  int
    beta: np.ndarray
    inv:  np.ndarray
    Xm:   Optional[np.ndarray]

    def predict(self, row: np.ndarray) -> float:
        """Forecast for one raw predictor row (1, N); NaN entries are missing."""
        return _masked_forecast(row * self.inv, self.P, self.cut, self.beta, self.Xm)


def _t3prf_masked_fit(y, X, Z, pls=False, min_obs=10):
    """The three passes of `_t3prf_masked` without a forecast:
    (yhat, P, cut, beta, Xm), Xm None without pls."""
    Xm = None
    T = X.shape[0]
    if pls:
        with warnings.catch_warnings():
            warnings.simplefilter("ignore", RuntimeWarning)
            Xm = np.nanmean(X, axis=0, keepdims=True)
        X   = X - Xm
        P   = _masked_ols(X, Z, min_obs).T                          # Phi, N×L
        cut = 0
    else:
        Phi = _masked_ols(X, np.column_stack([np.ones(T), Z]), min_obs)[1:].T
        P   = np.column_stack([np.ones(Phi.shape[0]), Phi])
        cut = 1
    floor = P.shape[1] + 1          # pass 2 is cross-sectional: identification only

    Sigma = _masked_ols(X.T, P, floor)[cut:].T                      # T×L
    dS    = np.column_stack([np.ones(T), Sigma])
    beta  = _masked_ols(y, dS, 1)
    yhat  = dS @ beta
    return yhat, P, cut, beta, Xm


def _scheduled(ts: range, refit: int, fit_row, between_row, nw: int) -> list:
    """The refit schedule over forecast rows `ts`: `fit_row(r)` -> (r, forecast,
    training mean, model) on the first row and every `refit`-th row after it,
    `between_row(t, model)` -> (t, forecast, training mean) on the rows between,
    each block of rows one task; returns every row's triple."""
    def block(r):
        _, f_r, rf, model = fit_row(r)
        return [(r, f_r, rf)] + [between_row(t, model) for t in range(r + 1, min(r + refit, ts.stop))]
    starts = range(ts.start, ts.stop, refit)
    if nw > 1:
        with ThreadPoolExecutor(max_workers=nw) as ex:
            blocks = list(ex.map(block, starts))
    else:
        blocks = [block(r) for r in starts]
    return [row for b in blocks for row in b]


def _masked_procedure(y, X, Z_mat, autoproxy, L, procedure, window, mintrain,
                      rollwin, pls, nw, refit=1):
    """tprf3.estimate3prf's four procedures on `_t3prf_masked`; returns
    (forecasts, rollfore, Z_final)."""
    T = X.shape[0]
    forecasts = np.full((T, 1), np.nan)
    rollfore  = np.full((T, 1), np.nan)

    def scaled(Xw, oos):
        sd = _nanstd_cols(Xw)       # NaN leaves a window-constant column out
        return Xw / sd, None if oos is None else oos / sd, sd

    def mean(v):
        with warnings.catch_warnings():
            warnings.simplefilter("ignore", RuntimeWarning)
            return float(np.nanmean(v))

    if procedure == 'IS Full':
        Xs, _, _ = scaled(X, None)
        if not autoproxy:
            return _t3prf_masked(y, Xs, Z_mat, pls)[0], rollfore, Z_mat
        r0 = y.copy(); fore = None; Z_final = None
        for j in range(L):
            fore, _ = _t3prf_masked(y, Xs, r0, pls)
            if j == L - 1:
                Z_final = r0.copy()
            r0 = np.hstack([r0, y - fore])
        return fore, rollfore, Z_final

    def fit(t, rows, min_obs):
        """Row t's forecast from the window `rows`, its training mean and the window's model."""
        yt = y[rows]
        Xt, oos, sd = scaled(X[rows], X[t:t+1])
        rf = mean(yt)
        if not autoproxy:
            _, P, cut, beta, Xm = _t3prf_masked_fit(yt, Xt, Z_mat[rows], pls)
        elif L < 1:
            return t, np.nan, rf, None
        else:
            r0 = yt.copy()
            for _ in range(L):
                tmp, P, cut, beta, Xm = _t3prf_masked_fit(yt, Xt, r0, pls, min_obs)
                r0 = np.hstack([yt - tmp, r0])
        return t, _masked_forecast(oos, P, cut, beta, Xm), rf, _WindowModel(P, cut, beta, 1.0 / sd, Xm)

    if procedure == 'OOS Cross Val':
        def window_rows(t):
            keep = np.ones(T, dtype=bool)
            keep[max(t - window[0], 0):max(min(t - window[0] + window[1], T), 0)] = False
            return keep
        min_obs, ts = 10, range(T)
    elif procedure == 'OOS Recursive':
        mt, gap = mintrain
        def window_rows(t):
            return slice(0, t - 1 - gap)
        min_obs, ts = mt, range(mt + 1 + gap, T)
    elif procedure == 'OOS Rolling':
        win, min_nona, gap = rollwin
        def window_rows(t):
            return slice(max(t - win - gap, 0), min(t - 1 - gap, T))
        min_obs, ts = min_nona, range(win + 1 + gap, T)
    else:
        raise ValueError(
            f"Unknown procedure: {procedure!r}. "
            "Choose from 'IS Full', 'OOS Recursive', 'OOS Cross Val', 'OOS Rolling'"
        )

    def task(t):
        return fit(t, window_rows(t), min_obs)

    if refit > 1:
        def between(t, model):
            return t, np.nan if model is None else model.predict(X[t:t+1]), mean(y[window_rows(t)])
        results = _scheduled(ts, refit, task, between, nw)
    elif nw > 1:
        with ThreadPoolExecutor(max_workers=nw) as ex:
            results = [r[:3] for r in ex.map(task, ts)]
    else:
        results = [task(t)[:3] for t in ts]
    for t, f_t, rf in results:
        forecasts[t] = f_t; rollfore[t] = rf
    return forecasts, rollfore, Z_mat


# ---------------------------------------------------------------------------
# Main API
# ---------------------------------------------------------------------------

def estimate3prf_fast(
    y:            np.ndarray,
    X:            np.ndarray,
    Z:            Union[np.ndarray, int],
    procedure:    str   = 'IS Full',
    window:       tuple = (0, 1),
    mintrain:     Union[int, tuple, None] = None,
    rollwin:      Union[tuple, list] = (30, 20, 0),
    pls:          bool  = False,
    compute_avar: bool  = False,
    n_jobs:       int   = 1,
    refit:        int   = 1,
) -> tuple[np.ndarray, PointEstimates, Optional[AvarEstimates]]:
    """Vectorised 3PRF — full output, identical API to estimate3prf in tprf3.py.

    Normalization matches tprf3.py exactly:
      - X is normalised globally once at entry.
      - OOS loops re-normalise each training window (per-window on top of global).

    Missing values (NaN) in y, X or Z are allowed, with tprf3.estimate3prf's
    rules: each regression drops its own incomplete rows. Such input, and the
    pls form, run on a masked engine that batches each pass into one solve.

    Parameters
    ----------
    n_jobs : int
        Number of worker threads for OOS loops.
        1  = sequential (default).
        -1 = os.cpu_count() threads.
        numpy lstsq releases the GIL, so ThreadPoolExecutor provides genuine
        parallelism without the overhead of process-level pickling.
    refit : int
        Refit interval for OOS Recursive and OOS Rolling, as in tprf3.py: the
        first forecast row and every refit-th row after it are fitted, a row
        between them is forecast by the last of those fits. Each worker task is
        one refit row and the rows it governs.
    """
    refit = int(refit)
    if refit < 1:
        raise ValueError(f"refit must be at least 1, got {refit}")
    if refit != 1 and procedure not in ('OOS Recursive', 'OOS Rolling'):
        raise ValueError(f"refit applies to 'OOS Recursive' and 'OOS Rolling' only; got {refit} with {procedure!r}")

    T, N = X.shape

    # ── autoproxy / Z ────────────────────────────────────────────────────────
    if np.isscalar(Z) and not isinstance(Z, np.ndarray):
        autoproxy, L, Z_mat = True, int(Z), None
    else:
        autoproxy, L, Z_mat = False, Z.shape[1], np.asarray(Z, dtype=float)
        pls = False    # pls only valid with autoproxy

    # ── normalise scalar options (matches tprf3.py) ──────────────────────────
    if mintrain is None:
        mintrain = (round(T / 2), 0)
    elif np.isscalar(mintrain):
        mintrain = (int(abs(mintrain)), 0)
    else:
        mintrain = (int(abs(mintrain[0])), int(abs(mintrain[1])) if len(mintrain) > 1 else 0)

    if len(rollwin) == 2:
        rollwin = (abs(int(rollwin[0])), abs(int(rollwin[1])), 0)
    else:
        rollwin = tuple(abs(int(v)) for v in rollwin)

    window = (abs(int(window[0])), abs(int(window[1])))

    # Missing values and the pls form take the masked engine, where every
    # regression drops its own incomplete rows; complete data without pls keeps
    # the batched solves and the per-window downdates below.
    has_nan = any(arr is not None and bool(np.isnan(arr).any()) for arr in (X, y, Z_mat))
    masked  = has_nan or pls

    # ── global normalisation (matches tprf3.py) ──────────────────────────────
    # The out-of-sample procedures read X itself and scale each window by its
    # own std alone, so a forecast's scaling holds nothing from outside its window.
    Xn, _, _ = _varying(X, None, has_nan)
    left_out = has_nan or Xn.shape[1] != N      # alpha and avar are then not defined

    forecasts = np.full((T, 1), np.nan)
    rollfore  = np.full((T, 1), np.nan)
    Z_final   = Z_mat

    nw = os.cpu_count() if n_jobs == -1 else max(1, n_jobs)

    # Full-sample cross products, shared read-only by every window of the two
    # procedures whose kept set is "all rows but one contiguous block". Built
    # only where the downdate is valid: autoproxy rebuilds Z on every inner
    # iteration so there is nothing to precompute, and the downdates have no
    # NaN-aware form, so those two cases keep the direct per-window path.
    # OOS Rolling is excluded for a different reason — its kept set is the small
    # contiguous window itself, so a direct pass is already the cheap side.
    full: Optional[_FullSample] = None
    if (not autoproxy) and (not has_nan) and procedure in ('OOS Recursive', 'OOS Cross Val'):
        full = _full_sample(X, Z_mat)

    if masked:
        forecasts, rollfore, Z_final = _masked_procedure(
            y, X, Z_mat, autoproxy, L, procedure, window, mintrain, rollwin, pls, nw, refit)

    # ── IS Full ───────────────────────────────────────────────────────────────
    elif procedure == 'IS Full':
        if autoproxy:
            r0 = y.copy(); fore = None
            for j in range(L):
                fore, _ = _t3prf_core(y, Xn, r0)
                if j == L - 1:
                    Z_final = r0.copy()
                r0 = np.hstack([r0, y - fore])
            forecasts = fore
        else:
            forecasts, _ = _t3prf_core(y, Xn, Z_mat)
            Z_final = Z_mat

    # ── OOS Cross Val ─────────────────────────────────────────────────────────
    elif procedure == 'OOS Cross Val':

        def _cv_task(t: int) -> tuple[int, float, float]:
            # The dropped block is a contiguous index range; a boolean mask
            # selects the complement directly, avoiding setdiff1d's hash/sort.
            lo = max(t - window[0], 0)
            hi = min(t - window[0] + window[1], T)
            if full is not None:
                step = _cv_step(full, X, y, t, lo, hi, has_nan)
                if step is not None:
                    return t, step[0], step[1]
            if hi > lo:
                keep = np.ones(T, dtype=bool); keep[lo:hi] = False
                Xt0 = X[keep]; yt = y[keep]
                Zt  = Z_mat[keep] if Z_mat is not None else None
            else:
                Xt0 = X; yt = y; Zt = Z_mat
            Xt, oos, _ = _varying(Xt0, X[t:t+1], has_nan)
            rf  = _col_mean(yt, has_nan)
            if autoproxy:
                r0 = yt.copy(); tmpt = np.nan
                for _ in range(L):
                    tmp, tmpt = _t3prf_core(yt, Xt, r0, oos_x=oos)
                    r0 = np.hstack([yt - tmp, r0])
                return t, tmpt, rf
            else:
                _, f_t = _t3prf_core(yt, Xt, Zt, oos_x=oos)
                return t, f_t, rf

        if nw > 1:
            with ThreadPoolExecutor(max_workers=nw) as ex:
                for t, f_t, rf in ex.map(_cv_task, range(T)):
                    forecasts[t] = f_t; rollfore[t] = rf
        else:
            for t in range(T):
                _, f_t, rf = _cv_task(t)
                forecasts[t] = f_t; rollfore[t] = rf

    # ── OOS Recursive ─────────────────────────────────────────────────────────
    elif procedure == 'OOS Recursive':
        mt, gap = mintrain

        def _rec_task(t: int) -> tuple[int, float, float, Optional[_WindowModel]]:
            # Training rows are the contiguous prefix [0, end); slicing yields a
            # view (no copy) instead of fancy-indexing a freshly built index array.
            end = t - 1 - gap
            rf  = _col_mean(y[:end], has_nan)
            if full is not None:
                step = _rec_step(full, X, y, t, end, has_nan)
                if step is not None:
                    return t, step[0], rf, step[1]
            f_t, model = _core_window(y[:end], X[:end], None if autoproxy else Z_mat[:end],
                                      autoproxy, L, X[t:t+1], has_nan)
            return t, f_t, rf, model

        def _rec_between(t: int, model: Optional[_WindowModel]) -> tuple[int, float, float]:
            f_t = np.nan if model is None else model.predict(X[t:t+1])
            return t, f_t, _col_mean(y[:t - 1 - gap], has_nan)

        ts_range = range(mt + 1 + gap, T)
        if refit > 1:
            for t, f_t, rf in _scheduled(ts_range, refit, _rec_task, _rec_between, nw):
                forecasts[t] = f_t; rollfore[t] = rf
        elif nw > 1:
            with ThreadPoolExecutor(max_workers=nw) as ex:
                for t, f_t, rf, _ in ex.map(_rec_task, ts_range):
                    forecasts[t] = f_t; rollfore[t] = rf
        else:
            for t in ts_range:
                _, f_t, rf, _ = _rec_task(t)
                forecasts[t] = f_t; rollfore[t] = rf

    # ── OOS Rolling ───────────────────────────────────────────────────────────
    elif procedure == 'OOS Rolling':
        win, min_nona, gap = rollwin

        def _roll_task(t: int) -> tuple[int, float, float, Optional[_WindowModel]]:
            # Rolling window is a contiguous index range; slice it as a view.
            lo  = max(t - win - gap, 0)
            hi  = min(t - 1 - gap, T)
            f_t, model = _core_window(y[lo:hi], X[lo:hi], None if autoproxy else Z_mat[lo:hi],
                                      autoproxy, L, X[t:t+1], has_nan)
            return t, f_t, _col_mean(y[lo:hi], has_nan), model

        def _roll_between(t: int, model: Optional[_WindowModel]) -> tuple[int, float, float]:
            f_t = np.nan if model is None else model.predict(X[t:t+1])
            return t, f_t, _col_mean(y[max(t - win - gap, 0):min(t - 1 - gap, T)], has_nan)

        ts_range = range(win + 1 + gap, T)
        if refit > 1:
            for t, f_t, rf in _scheduled(ts_range, refit, _roll_task, _roll_between, nw):
                forecasts[t] = f_t; rollfore[t] = rf
        elif nw > 1:
            with ThreadPoolExecutor(max_workers=nw) as ex:
                for t, f_t, rf, _ in ex.map(_roll_task, ts_range):
                    forecasts[t] = f_t; rollfore[t] = rf
        else:
            for t in ts_range:
                _, f_t, rf, _ = _roll_task(t)
                forecasts[t] = f_t; rollfore[t] = rf

    else:
        raise ValueError(
            f"Unknown procedure: {procedure!r}. "
            "Choose from 'IS Full', 'OOS Recursive', 'OOS Cross Val', 'OOS Rolling'"
        )

    # ── point estimates ───────────────────────────────────────────────────────
    ferrors = y - forecasts
    loc     = ~np.isnan(ferrors.ravel())

    if procedure == 'IS Full':
        rsq      = 1.0 - np.nanvar(ferrors[loc], ddof=1) / np.nanvar(y[loc], ddof=1)
        enc_stat = np.nan
    else:
        denom    = np.nansum((y[loc].ravel() - rollfore[loc].ravel()) ** 2)
        rsq      = 1.0 - np.nansum(ferrors[loc].ravel() ** 2) / denom if denom != 0 else np.nan
        enc_stat = np.nan
        if procedure == 'OOS Recursive':
            enc_stat = _encnew(rollfore[loc].ravel(), ferrors[loc].ravel())

    alpha = None
    if procedure == 'IS Full' and Z_final is not None and left_out:
        alpha = np.full((N, 1), np.nan)
    elif procedure == 'IS Full' and Z_final is not None:
        # J(T)/J(N) products expressed as centering — no dense T×T matrix
        XtJt = _center_cols(Xn).T               # Xn' J(T)
        Wxz  = _center_cols(XtJt @ Z_final)     # J(N) Xn' J(T) Z
        Sxx  = XtJt @ Xn
        alpha = Wxz @ np.linalg.inv(Wxz.T @ Sxx @ Wxz) @ Wxz.T @ (XtJt @ y)

    pointests = PointEstimates(
        forecasts=forecasts, ferrors=ferrors, rsquare=rsq,
        encnew=enc_stat, rollfore=rollfore, alpha=alpha,
    )

    # ── asymptotic variance (IS Full only) ────────────────────────────────────
    avarests = None
    if compute_avar and procedure == 'IS Full' and Z_final is not None and left_out:
        avarests = AvarEstimates(alpha=np.full((N, N), np.nan), forecasts=np.full((T, T), np.nan))
    elif compute_avar and procedure == 'IS Full' and Z_final is not None:
        # Every J(T)/J(N) factor expressed as centering; groupings preserve the
        # original term structure: [Z'J(T)XnJ(N)] [Xn'J(T)XnJ(N)] [Xn'J(T)Z]
        Xc        = _center_cols(Xn)             # J(T) Xn   (T×N)
        Zc        = _center_cols(Z_final)        # J(T) Z    (T×L)
        XtJtZ     = Xc.T @ Z_final               # Xn' J(T) Z       (N×L)
        ZtJtXnJn  = _center_rows(Zc.T @ Xn)      # Z' J(T) Xn J(N)  (L×N)
        XtJtXnJn  = _center_rows(Xc.T @ Xn)      # Xn' J(T) Xn J(N) (N×N)
        A  = (1 / T) * XtJtZ
        B  = (T**-3) * (N**-2) * (ZtJtXnJn @ XtJtXnJn @ XtJtZ)
        C  = (1 / T / N) * ZtJtXnJn
        omega_a = _center_cols(A) @ np.linalg.inv(B) @ C   # J(N) A B⁻¹ C
        Xm  = Xn.mean(axis=0)
        tmp = np.zeros((N, N))
        for ti in range(T):
            xrow = Xn[ti] - Xm
            tmp += (1 / T) * ferrors[ti].item() ** 2 * np.outer(xrow, xrow)
        alpha_avar = omega_a @ tmp @ omega_a.T
        avarests = AvarEstimates(
            alpha=alpha_avar,
            forecasts=(N**-2) * Xc @ alpha_avar @ Xc.T,    # J(T) Xn αA Xn' J(T)
        )

    return forecasts, pointests, avarests


def forecast3prf(
    y:         np.ndarray,
    X:         np.ndarray,
    Z:         Union[np.ndarray, int],
    procedure: str   = 'IS Full',
    window:    tuple = (0, 1),
    mintrain:  Union[int, tuple, None] = None,
    pls:       bool  = False,
    rollwin:   Union[tuple, list] = (30, 20, 0),
    refit:     int   = 1,
) -> np.ndarray:
    """Three-Pass Regression Filter — forecasts only (fast vectorized version)."""
    forecasts, _, _ = estimate3prf_fast(
        y, X, Z, procedure=procedure,
        window=window, mintrain=mintrain, rollwin=rollwin, pls=pls, refit=refit,
    )
    return forecasts


# ---------------------------------------------------------------------------
# Quick smoke test
# ---------------------------------------------------------------------------
if __name__ == '__main__':
    import os as _os
    rng = np.random.default_rng(42)
    T, N, L = 200, 30, 2
    X = rng.standard_normal((T, N))
    y = rng.standard_normal((T, 1))
    Z = rng.standard_normal((T, L))

    fore, pt, _ = estimate3prf_fast(y, X, Z, procedure='IS Full')
    print(f"IS Full       R²: {pt.rsquare:.4f}  yhat[:3]: {fore[:3].ravel()}")
    print(f"              alpha shape: {pt.alpha.shape if pt.alpha is not None else None}")

    fore2, pt2, _ = estimate3prf_fast(y, X, 2, procedure='IS Full')
    print(f"Autoproxy     R²: {pt2.rsquare:.4f}  yhat[:3]: {fore2[:3].ravel()}")

    fore3, pt3, _ = estimate3prf_fast(y, X, Z, procedure='OOS Recursive', mintrain=100)
    valid = ~np.isnan(fore3.ravel())
    print(f"OOS Rec       R²: {pt3.rsquare:.4f}  n_forecasts: {valid.sum()}  encnew: {pt3.encnew:.4f}")

    nw = _os.cpu_count()
    fore4, pt4, _ = estimate3prf_fast(y, X, Z, procedure='OOS Recursive', mintrain=100, n_jobs=-1)
    valid4 = ~np.isnan(fore4.ravel())
    print(f"OOS Rec (par) R²: {pt4.rsquare:.4f}  n_forecasts: {valid4.sum()}  n_jobs={nw}")
    print(f"  results match: {np.allclose(fore3[valid], fore4[valid], atol=1e-10)}")
