//! The three passes with missing values: every regression drops its own incomplete rows.
//!
//! Conventions are `estimate3prf`'s (`Tprf3.scala`, `py/tprf3.py`):
//! - an expanding fit for row `t` trains on rows `[0, t-1-gap)`, a rolling one on
//!   `[t-width-gap, t-1-gap)`; forecasts begin at `min_train+1+gap` / `width+1+gap`;
//! - pass 1 needs `min_obs` rows per column, pass 2 two more present predictors with loadings
//!   than it has proxies (one more in the PLS form, which has no intercept), pass 3 one row;
//! - predictors are scaled by their sample deviation (ddof 1) over the training window alone;
//! - a predictor with fewer than two values in the window, or all of them equal, is left out of
//!   that fit, as one with no values there is. Constancy is tested by equality of values.
//!
//! A fit reads its training rows and the forecast row only, so no forecast depends on a later
//! row. Each regression is solved from centred sums by Cholesky; a design rank deficient to
//! working precision takes the minimum-norm solution, as `np.linalg.lstsq` gives.
//!
//! Any number of proxies: a run with at most [`INLINE_FACTORS`] keeps its coefficients in fixed
//! arrays and one with more on the heap ([`Scratch`]), and a column sweep with at most that many
//! has its count fixed at compile time. Neither changes an operation, so a fit's results do not
//! depend on which a run takes.

use std::array;
use std::iter;
use std::mem;

use rayon::prelude::*;

use super::solve::Centred;
use super::solve::Heap;
use super::solve::INLINE_FACTORS;
use super::solve::Inline;
use super::solve::Raw;
use super::solve::Scratch;
use super::solve::cholesky_solve;
use crate::np;

/// Target, predictors and given proxies on one row index; NaN marks a missing cell.
pub(super) struct Panel {
    rows: usize,
    cols: usize,
    y: Vec<f64>,
    by_col: Vec<f64>,
    by_row: Vec<f64>,
    /// Given proxies row-major, `zcols` per row; empty under autoproxy.
    z: Vec<f64>,
    zcols: usize,
}

impl Panel {
    /// `x` is row-major, `y.len()` rows of `cols ≥ 1` columns; `z` row-major with `zcols` per row.
    pub(super) fn new(y: Vec<f64>, x: Vec<f64>, cols: usize, z: Vec<f64>, zcols: usize) -> Self {
        let rows = y.len();
        let mut by_col = vec![0.0; x.len()];
        for (r, row) in x.chunks_exact(cols).enumerate() {
            for (j, &v) in row.iter().enumerate() {
                by_col[j * rows + r] = v;
            }
        }
        Self {
            rows,
            cols,
            y,
            by_col,
            by_row: x,
            z,
            zcols,
        }
    }

    fn empty() -> Self {
        Self {
            rows: 0,
            cols: 0,
            y: Vec::new(),
            by_col: Vec::new(),
            by_row: Vec::new(),
            z: Vec::new(),
            zcols: 0,
        }
    }

    fn row(&self, t: usize) -> &[f64] {
        &self.by_row[t * self.cols..(t + 1) * self.cols]
    }

    fn column(&self, j: usize, lo: usize, hi: usize) -> &[f64] {
        &self.by_col[j * self.rows + lo..j * self.rows + hi]
    }

    /// Every row but `[lo, hi)`, in order, into `out` (its buffers reused).
    fn gather_without(&self, lo: usize, hi: usize, out: &mut Self) {
        let kept = || (0..lo).chain(hi..self.rows);
        out.rows = self.rows - (hi - lo);
        out.cols = self.cols;
        out.zcols = self.zcols;
        out.y.clear();
        out.y.extend(kept().map(|r| self.y[r]));
        out.by_row.clear();
        out.z.clear();
        for r in kept() {
            out.by_row.extend_from_slice(self.row(r));
            out.z
                .extend_from_slice(&self.z[r * self.zcols..(r + 1) * self.zcols]);
        }
        out.by_col.clear();
        for j in 0..self.cols {
            let c = &self.by_col[j * self.rows..(j + 1) * self.rows];
            out.by_col.extend_from_slice(&c[..lo]);
            out.by_col.extend_from_slice(&c[hi..]);
        }
    }
}

/// What the predictors are related to in pass 1.
#[derive(Clone, Copy)]
pub(super) enum Source {
    /// The target as its own proxy, `factors` deep, each further proxy the previous fit's
    /// residual. `pls` drops the intercept from passes 1 and 2 (the PLS form).
    Target { factors: usize, pls: bool },
    /// The panel's given proxies.
    Given,
}

impl Source {
    fn pls(self) -> bool {
        matches!(self, Self::Target { pls: true, .. })
    }

    /// Pass 1's minimum rows per column: 10, or under autoproxy the window's training minimum.
    fn pass1_min(self, window: Option<Window>) -> usize {
        let min = match (self, window) {
            (Self::Target { .. }, Some(Window::Expanding { min_train, .. })) => min_train,
            (Self::Target { .. }, Some(Window::Rolling { min_nonmissing, .. })) => min_nonmissing,
            _ => 10,
        };
        min.max(1)
    }

    /// The proxies of a fit's last pass on `panel`.
    fn factors(self, panel: &Panel) -> usize {
        match self {
            Self::Target { factors, .. } => factors,
            Self::Given => panel.zcols,
        }
    }
}

/// The training window of each out-of-sample forecast row.
#[derive(Clone, Copy)]
pub(super) enum Window {
    Expanding {
        min_train: usize,
        gap: usize,
    },
    Rolling {
        width: usize,
        min_nonmissing: usize,
        gap: usize,
    },
}

impl Window {
    pub(super) fn first_row(self) -> usize {
        match self {
            Self::Expanding { min_train, gap } => min_train + 1 + gap,
            Self::Rolling { width, gap, .. } => width + 1 + gap,
        }
    }

    /// Training rows `[lo, hi)` of forecast row `t ≥ first_row()`.
    fn span(self, t: usize) -> (usize, usize) {
        match self {
            Self::Expanding { gap, .. } => (0, t - 1 - gap),
            // a zero width is an empty window, as in the reference
            Self::Rolling { width, gap, .. } => ((t - width - gap).min(t - 1 - gap), t - 1 - gap),
        }
    }
}

/// The column order of the automatic proxies: in sample each residual is appended after the
/// target, out of sample each is put before the previous ones.
#[derive(Clone, Copy, PartialEq, Eq)]
enum Order {
    OldestFirst,
    NewestFirst,
}

/// Forecast and training-window mean of each forecast row of `window` from `fits[0]` on, in
/// order. Each row of `fits` is fitted on its own window; with `refit` > 1 the rows after it,
/// up to `refit` rows from it or the panel's end, are forecast by that fit from their own raw
/// rows, and take their own windows' means.
pub(super) fn out_of_sample(
    source: Source,
    panel: &Panel,
    window: Window,
    fits: &[usize],
    refit: usize,
) -> Vec<(f64, f64)> {
    let l = source.factors(panel);
    if l <= INLINE_FACTORS {
        out_of_sample_in(Inline, source, panel, window, fits, refit)
    } else {
        out_of_sample_in(Heap::new(l), source, panel, window, fits, refit)
    }
}

fn out_of_sample_in<S: Scratch>(
    scratch: S,
    source: Source,
    panel: &Panel,
    window: Window,
    fits: &[usize],
    refit: usize,
) -> Vec<(f64, f64)> {
    let min_obs = source.pass1_min(Some(window));
    let blocks: Vec<Vec<(f64, f64)>> = fits
        .par_iter()
        .with_min_len(4_usize.div_ceil(refit))
        .map_init(
            || Workspace::new(scratch, source, panel),
            |ws, &r| {
                ws.fit(source, panel, window.span(r), min_obs, Order::NewestFirst);
                let fit = &ws.fit;
                let between = (r + 1..r.saturating_add(refit).min(panel.rows)).map(|t| {
                    let (lo, hi) = window.span(t);
                    (fit.predict(panel.row(t)), np::nanmean(&panel.y[lo..hi]))
                });
                iter::once((fit.predict(panel.row(r)), fit.rollfore))
                    .chain(between)
                    .collect()
            },
        )
        .collect();
    blocks.into_iter().flatten().collect()
}

/// One fit over every row of `panel`, the automatic proxies ordered as the out-of-sample
/// procedures order them.
pub(super) fn fit_window(source: Source, panel: &Panel, min_obs: usize) -> Model {
    let l = source.factors(panel);
    if l <= INLINE_FACTORS {
        Model::Inline(fit_window_in(Inline, source, panel, min_obs))
    } else {
        Model::Heap(fit_window_in(Heap::new(l), source, panel, min_obs))
    }
}

fn fit_window_in<S: Scratch>(scratch: S, source: Source, panel: &Panel, min_obs: usize) -> Fit<S> {
    let mut ws = Workspace::new(scratch, source, panel);
    ws.fit(
        source,
        panel,
        (0, panel.rows),
        min_obs.max(1),
        Order::NewestFirst,
    );
    ws.fit
}

/// The fitted series of one fit over the whole panel (IS Full), and the proxies of its last
/// pass, row-major with one column per proxy.
pub(super) fn in_sample(source: Source, panel: &Panel) -> (Vec<f64>, Vec<f64>) {
    let l = source.factors(panel);
    if l <= INLINE_FACTORS {
        in_sample_in(Inline, source, panel)
    } else {
        in_sample_in(Heap::new(l), source, panel)
    }
}

fn in_sample_in<S: Scratch>(scratch: S, source: Source, panel: &Panel) -> (Vec<f64>, Vec<f64>) {
    let mut ws = Workspace::new(scratch, source, panel);
    let span = (0, panel.rows);
    ws.fit(
        source,
        panel,
        span,
        source.pass1_min(None),
        Order::OldestFirst,
    );
    let fitted = (0..panel.rows).map(|r| ws.fitted(r)).collect();
    (fitted, ws.z[..panel.rows * ws.fit.k].to_vec())
}

/// For each fold `(t, lo, hi)`, the forecast of row `t` fitted on every row but `[lo, hi)`,
/// and that fit's training mean (OOS Cross Val).
pub(super) fn cross_val(
    source: Source,
    panel: &Panel,
    folds: &[(usize, usize, usize)],
) -> Vec<(f64, f64)> {
    let l = source.factors(panel);
    if l <= INLINE_FACTORS {
        cross_val_in(Inline, source, panel, folds)
    } else {
        cross_val_in(Heap::new(l), source, panel, folds)
    }
}

fn cross_val_in<S: Scratch>(
    scratch: S,
    source: Source,
    panel: &Panel,
    folds: &[(usize, usize, usize)],
) -> Vec<(f64, f64)> {
    let min_obs = source.pass1_min(None);
    folds
        .par_iter()
        .map_init(
            || (Workspace::new(scratch, source, panel), Panel::empty()),
            |(ws, kept), &(t, lo, hi)| {
                panel.gather_without(lo, hi, kept);
                ws.fit(source, kept, (0, kept.rows), min_obs, Order::NewestFirst);
                (ws.fit.predict(panel.row(t)), ws.fit.rollfore)
            },
        )
        .collect()
}

/// A fitted filter of either scratch, as [`fit_window`] returns it.
#[derive(Clone, Debug)]
pub(super) enum Model {
    Inline(Fit<Inline>),
    Heap(Fit<Heap>),
}

impl Model {
    /// The number of factors (proxies) of the fit.
    pub(super) fn factors(&self) -> usize {
        match self {
            Self::Inline(f) => f.k,
            Self::Heap(f) => f.k,
        }
    }

    /// Pass-1 loadings of the scaled columns, `cols × k` row-major; NaN rows for columns left out.
    pub(super) fn loadings(&self) -> &[f64] {
        match self {
            Self::Inline(f) => f.loadings(),
            Self::Heap(f) => f.loadings(),
        }
    }

    /// Pass-3 intercept then slopes.
    pub(super) fn coefficients(&self) -> &[f64] {
        match self {
            Self::Inline(f) => f.coefficients(),
            Self::Heap(f) => f.coefficients(),
        }
    }

    /// Window std per column; NaN for columns left out.
    pub(super) fn deviations(&self) -> &[f64] {
        match self {
            Self::Inline(f) => &f.sd,
            Self::Heap(f) => &f.sd,
        }
    }

    /// Forecast for one raw predictor row.
    pub(super) fn predict(&self, row: &[f64]) -> f64 {
        match self {
            Self::Inline(f) => f.predict(row),
            Self::Heap(f) => f.predict(row),
        }
    }
}

/// One fitted filter: what a forecast needs from passes 1 and 3, and pass 2's design.
#[derive(Clone, Debug)]
pub(super) struct Fit<S: Scratch> {
    scratch: S,
    k: usize,
    pls: bool,
    /// Reciprocal window std per column; NaN for a column left out of the window.
    inv_s: Vec<f64>,
    /// Window std per column (ddof 1); NaN for a column left out of the window.
    sd: Vec<f64>,
    /// Window mean per column (read by the PLS form only).
    mean: Vec<f64>,
    /// Pass-1 loadings, `cols × k`; a row holding NaN marks a column left out.
    phi: Vec<f64>,
    full: FullDesign<S>,
    /// Pass-3 intercept then slopes.
    beta: S::Vector,
    rollfore: f64,
}

/// Pass 2 over every column with loadings: their loading sums, and when solvable the
/// weights that give a complete row's factors as `sigma = Σ wts_j · x_j`.
#[derive(Clone, Debug)]
struct FullDesign<S: Scratch> {
    cols: Vec<usize>,
    sp: S::Vector,
    spp: S::Matrix,
    wts: Vec<f64>,
    solved: bool,
}

impl<S: Scratch> FullDesign<S> {
    fn new(scratch: S) -> Self {
        Self {
            cols: Vec::new(),
            sp: scratch.vector(0.0),
            spp: scratch.matrix(),
            wts: Vec::new(),
            solved: false,
        }
    }
}

/// One row's pass-2 sums: loadings `sp`, `spp` over its present cells, the scaled values `su`
/// and their products with the loadings `spu`.
struct RowSums<S: Scratch> {
    sp: S::Vector,
    spp: S::Matrix,
    su: f64,
    spu: S::Vector,
}

impl<S: Scratch> Fit<S> {
    /// An empty fit of `cols` columns for up to `factors` proxies.
    fn new(scratch: S, cols: usize, factors: usize, pls: bool) -> Self {
        Self {
            scratch,
            k: 1,
            pls,
            inv_s: vec![f64::NAN; cols],
            sd: vec![f64::NAN; cols],
            mean: vec![f64::NAN; cols],
            phi: vec![f64::NAN; cols * factors],
            full: FullDesign::new(scratch),
            beta: scratch.vector(f64::NAN),
            rollfore: f64::NAN,
        }
    }

    /// Pass-1 loadings of the scaled columns, `cols × k` row-major; NaN rows for columns left out.
    fn loadings(&self) -> &[f64] {
        &self.phi[..self.sd.len() * self.k]
    }

    /// Pass-3 intercept then slopes.
    fn coefficients(&self) -> &[f64] {
        &self.beta.as_ref()[..=self.k]
    }

    /// Forecast for one raw predictor row.
    fn predict(&self, row: &[f64]) -> f64 {
        let mut sigma = self.scratch.vector(0.0);
        if !self.sigma(row, sigma.as_mut()) {
            return f64::NAN;
        }
        self.combine(sigma.as_ref())
    }

    fn combine(&self, sigma: &[f64]) -> f64 {
        (0..self.k).fold(self.beta[0], |acc, l| acc + sigma[l] * self.beta[l + 1])
    }

    /// Pass 2 for one row: its factor values, or false when too few of its cells are usable.
    fn sigma(&self, row: &[f64], out: &mut [f64]) -> bool {
        if self.full.solved && full_row(self, row, out) {
            return true;
        }
        if self.pls {
            self.sigma_raw(row, out)
        } else {
            self.sigma_centred(row, out)
        }
    }

    fn phi_ok(&self, j: usize) -> bool {
        self.phi[j * self.k..(j + 1) * self.k]
            .iter()
            .all(|v| !v.is_nan())
    }

    /// One sweep of pass 2 over the row's cells: sums over its present cells, the loading sums
    /// downdated from the full design's by its missing ones; and the count of present cells.
    fn row_sums(&self, row: &[f64]) -> (RowSums<S>, usize) {
        let (k, w) = (self.k, self.scratch.stride());
        let f = &self.full;
        let mut sums: RowSums<S> = RowSums {
            sp: f.sp.clone(),
            spp: f.spp.clone(),
            su: 0.0,
            spu: self.scratch.vector(0.0),
        };
        let mut n = f.cols.len();
        for &j in &f.cols {
            let p = &self.phi[j * k..(j + 1) * k];
            let x = row[j];
            if x.is_nan() {
                n -= 1;
                for a in 0..k {
                    sums.sp[a] -= p[a];
                    for b in 0..k {
                        sums.spp[a * w + b] -= p[a] * p[b];
                    }
                }
                continue;
            }
            let u = (if self.pls { x - self.mean[j] } else { x }) * self.inv_s[j];
            sums.su += u;
            for (spu, &pa) in sums.spu.as_mut().iter_mut().zip(p) {
                *spu += pa * u;
            }
        }
        (sums, n)
    }

    /// Pass 2 with intercept over the row's present cells.
    fn sigma_centred(&self, row: &[f64], out: &mut [f64]) -> bool {
        let (k, w) = (self.k, self.scratch.stride());
        let (sums, n) = self.row_sums(row);
        if n < k + 2 {
            return false;
        }
        let nf = n as f64;
        let mut c = Centred::new(self.scratch, k);
        c.n = n;
        c.ybar = sums.su / nf;
        for a in 0..k {
            c.xbar[a] = sums.sp[a] / nf;
        }
        for a in 0..k {
            c.cxy[a] = sums.spu[a] - nf * c.xbar[a] * c.ybar;
            for b in 0..k {
                c.cxx[a * w + b] = sums.spp[a * w + b] - nf * c.xbar[a] * c.xbar[b];
            }
        }
        c.solve(out);
        true
    }

    /// Pass 2 without intercept (PLS form) over the row's present cells.
    fn sigma_raw(&self, row: &[f64], out: &mut [f64]) -> bool {
        let k = self.k;
        let (sums, n) = self.row_sums(row);
        if n < k + 1 {
            return false;
        }
        let r = Raw {
            scratch: self.scratch,
            n,
            k,
            g: sums.spp,
            r: sums.spu,
        };
        r.solve(out);
        true
    }

    /// Lists the columns with loadings and their loading sums, and solves pass 2 once over them
    /// all for the rows that have every one.
    fn solve_full_design(&mut self) {
        self.index_loadings();
        let need = if self.pls { self.k + 1 } else { self.k + 2 };
        self.full.solved = self.full.cols.len() >= need && self.solve_weights();
    }

    fn index_loadings(&mut self) {
        let (k, w) = (self.k, self.scratch.stride());
        let mut cols = mem::take(&mut self.full.cols);
        cols.clear();
        cols.extend((0..self.inv_s.len()).filter(|&j| self.phi_ok(j)));
        self.full.cols = cols;
        self.full.sp.as_mut().fill(0.0);
        self.full.spp.as_mut().fill(0.0);
        for &j in &self.full.cols {
            let p = &self.phi[j * k..(j + 1) * k];
            for a in 0..k {
                self.full.sp[a] += p[a];
                for b in 0..k {
                    self.full.spp[a * w + b] += p[a] * p[b];
                }
            }
        }
    }

    /// The weights of a complete row: `C⁻¹(φ_j − φ̄)/s_j` with intercept, `G⁻¹φ_j/s_j` without.
    /// False when the loadings' Gram matrix is singular, leaving every row to the masked path.
    fn solve_weights(&mut self) -> bool {
        let (k, scratch) = (self.k, self.scratch);
        let m = self.full.cols.len() as f64;
        let mut centre = scratch.vector(0.0);
        if !self.pls {
            for l in 0..k {
                centre[l] = self.full.sp[l] / m;
            }
        }
        let mut gram = scratch.matrix();
        for &j in &self.full.cols {
            for a in 0..k {
                let da = self.phi[j * k + a] - centre[a];
                for b in 0..k {
                    gram[a * k + b] += da * (self.phi[j * k + b] - centre[b]);
                }
            }
        }
        let mut inv = scratch.matrix();
        let mut col = scratch.vector(0.0);
        for e in 0..k {
            col.as_mut().fill(0.0);
            col[e] = 1.0;
            if !cholesky_solve(scratch, gram.as_ref(), k, col.as_mut()) {
                return false;
            }
            for a in 0..k {
                inv[a * k + e] = col[a];
            }
        }
        self.full.wts.clear();
        for &j in &self.full.cols {
            for a in 0..k {
                let w: f64 = (0..k)
                    .map(|b| inv[a * k + b] * (self.phi[j * k + b] - centre[b]))
                    .sum();
                self.full.wts.push(w * self.inv_s[j]);
            }
        }
        true
    }
}

/// `c.cxx += p·pᵀ`, `c.cxy += p·d` for regressors centred on `c.xbar`; `dp` is scratch.
fn accumulate<S: Scratch>(c: &mut Centred<S>, dp: &mut S::Vector, p: &[f64], d: f64) {
    let (k, w) = (c.k, c.scratch.stride());
    for l in 0..k {
        dp[l] = p[l] - c.xbar[l];
    }
    for a in 0..k {
        c.cxy[a] += dp[a] * d;
        for b in 0..k {
            c.cxx[a * w + b] += dp[a] * dp[b];
        }
    }
}

/// Pass 2 through the solved full design; false when the row lacks one of its columns.
fn full_row<S: Scratch>(fit: &Fit<S>, row: &[f64], out: &mut [f64]) -> bool {
    match fit.k {
        1 => full_row_k::<S, 1>(fit, row, out),
        2 => full_row_k::<S, 2>(fit, row, out),
        3 => full_row_k::<S, 3>(fit, row, out),
        4 => full_row_k::<S, 4>(fit, row, out),
        _ => full_row_any(fit, row, out),
    }
}

fn full_row_k<S: Scratch, const N: usize>(fit: &Fit<S>, row: &[f64], out: &mut [f64]) -> bool {
    let mut acc = [0.0; N];
    for (w, &j) in fit.full.wts.as_chunks::<N>().0.iter().zip(&fit.full.cols) {
        let x = row[j];
        if x.is_nan() {
            return false;
        }
        let d = if fit.pls { x - fit.mean[j] } else { x };
        for l in 0..N {
            acc[l] += w[l] * d;
        }
    }
    out[..N].copy_from_slice(&acc);
    true
}

/// [`full_row_k`] for any number of factors, summing into `out`.
#[inline(never)]
fn full_row_any<S: Scratch>(fit: &Fit<S>, row: &[f64], out: &mut [f64]) -> bool {
    let k = fit.k;
    let acc = &mut out[..k];
    acc.fill(0.0);
    for (w, &j) in fit.full.wts.chunks_exact(k).zip(&fit.full.cols) {
        let x = row[j];
        if x.is_nan() {
            return false;
        }
        let d = if fit.pls { x - fit.mean[j] } else { x };
        for (a, &wl) in acc.iter_mut().zip(w) {
            *a += wl * d;
        }
    }
    true
}

/// Buffers one worker reuses across fits, for windows of up to `cap` rows.
struct Workspace<S: Scratch> {
    fit: Fit<S>,
    cap: usize,
    /// Current proxies, `window × k` row-major.
    z: Vec<f64>,
    /// Target proxies by age (the target, then each residual), `factors × cap`.
    zage: Vec<f64>,
    zok: Vec<bool>,
    sigma: Vec<f64>,
    sig_ok: Vec<bool>,
}

impl<S: Scratch> Workspace<S> {
    /// Buffers for fits of `source` on windows of `panel`, sized for at least [`INLINE_FACTORS`]
    /// proxies: sized for fewer, the runs with one proxy moved by about 5% in time.
    fn new(scratch: S, source: Source, panel: &Panel) -> Self {
        let (cap, factors) = (panel.rows, source.factors(panel).max(INLINE_FACTORS));
        Self {
            fit: Fit::new(scratch, panel.cols, factors, source.pls()),
            cap,
            z: vec![0.0; cap * factors],
            zage: vec![0.0; cap * factors],
            zok: vec![false; cap],
            sigma: vec![0.0; cap * factors],
            sig_ok: vec![false; cap],
        }
    }

    /// Fits the filter on training rows `[lo, hi)` of `panel` into `self.fit`.
    fn fit(
        &mut self,
        source: Source,
        panel: &Panel,
        (lo, hi): (usize, usize),
        min_obs: usize,
        order: Order,
    ) {
        let y = &panel.y[lo..hi];
        self.fit.rollfore = np::nanmean(y);
        match source {
            Source::Given => {
                let k = panel.zcols;
                self.z[..(hi - lo) * k].copy_from_slice(&panel.z[lo * k..hi * k]);
                self.passes(panel, (lo, hi), k, min_obs, true);
            }
            Source::Target { factors, .. } => {
                let w = hi - lo;
                self.zage[..w].copy_from_slice(y);
                for it in 0..factors {
                    let k = it + 1;
                    for r in 0..w {
                        for c in 0..k {
                            let age = if order == Order::NewestFirst {
                                it - c
                            } else {
                                c
                            };
                            self.z[r * k + c] = self.zage[age * self.cap + r];
                        }
                    }
                    self.passes(panel, (lo, hi), k, min_obs, it == 0);
                    if k < factors {
                        for (r, &yr) in y.iter().enumerate() {
                            self.zage[k * self.cap + r] = yr - self.fitted(r);
                        }
                    }
                }
            }
        }
    }

    /// The fitted value of training row `r` (offset in the window) from the latest passes.
    fn fitted(&self, r: usize) -> f64 {
        let k = self.fit.k;
        if self.sig_ok[r] {
            self.fit.combine(&self.sigma[r * k..(r + 1) * k])
        } else {
            f64::NAN
        }
    }

    /// Passes 1 to 3 over training rows `[lo, hi)` with the `k` proxies in `self.z`; `fresh`
    /// on a fit's first pass, which also takes the column scales.
    fn passes(
        &mut self,
        panel: &Panel,
        (lo, hi): (usize, usize),
        k: usize,
        min_obs: usize,
        fresh: bool,
    ) {
        let w = hi - lo;
        let fit = &mut self.fit;
        fit.k = k;
        for (r, ok) in self.zok[..w].iter_mut().enumerate() {
            *ok = self.z[r * k..(r + 1) * k].iter().all(|v| !v.is_nan());
        }
        let cx = ColumnCtx {
            scratch: fit.scratch,
            k,
            pls: fit.pls,
            min_obs,
            z: &self.z[..w * k],
            zok: &self.zok[..w],
        };
        for j in 0..panel.cols {
            let scale = (!fresh).then(|| (fit.mean[j], fit.inv_s[j]));
            let phi = &mut fit.phi[j * k..(j + 1) * k];
            let (mean, inv_s, sd) = column_pass(&cx, panel.column(j, lo, hi), scale, phi);
            (fit.mean[j], fit.inv_s[j]) = (mean, inv_s);
            if fresh {
                fit.sd[j] = sd;
            }
        }
        fit.solve_full_design();
        for r in 0..w {
            let out = &mut self.sigma[r * k..(r + 1) * k];
            self.sig_ok[r] = fit.sigma(panel.row(lo + r), out);
        }
        pass3(
            fit,
            &panel.y[lo..hi],
            &self.sigma[..w * k],
            &self.sig_ok[..w],
        );
    }
}

/// Independent partial sums per accumulator, so a sweep does not wait on one addition chain.
const LANES: usize = 4;

fn total(lanes: [f64; LANES]) -> f64 {
    (lanes[0] + lanes[1]) + (lanes[2] + lanes[3])
}

/// Visits rows `0..rows` as `(lane, row)`, rows interleaved across the lanes.
#[inline(always)]
fn by_lane(rows: usize, mut step: impl FnMut(usize, usize)) {
    let whole = rows / LANES * LANES;
    for base in (0..whole).step_by(LANES) {
        for l in 0..LANES {
            step(l, base + l);
        }
    }
    for r in whole..rows {
        step(r - whole, r);
    }
}

/// Pass 1 for one column in two sweeps: its loadings on the proxies `z`, scaled, into `phi`
/// (NaN when it has fewer than `min_obs` rows with proxies). On the first pass of a fit
/// (`scale` unset) the same sweeps take the column's window mean and std (ddof 1); a column
/// with fewer than two values, or all values equal, gets no scale and so no loadings.
/// Returns the column's (mean, 1/std, std); the std is NaN when `scale` is set.
fn column_pass<S: Scratch>(
    cx: &ColumnCtx<'_, S>,
    x: &[f64],
    scale: Option<(f64, f64)>,
    phi: &mut [f64],
) -> (f64, f64, f64) {
    match cx.k {
        1 => column_pass_k::<S, 1>(cx, x, scale, phi),
        2 => column_pass_k::<S, 2>(cx, x, scale, phi),
        3 => column_pass_k::<S, 3>(cx, x, scale, phi),
        4 => column_pass_k::<S, 4>(cx, x, scale, phi),
        _ => column_pass_wide(cx, x, scale, phi),
    }
}

fn column_pass_k<S: Scratch, const K: usize>(
    cx: &ColumnCtx<'_, S>,
    x: &[f64],
    scale: Option<(f64, f64)>,
    phi: &mut [f64],
) -> (f64, f64, f64) {
    let first = FirstSweep::<K>::new(cx, x);
    let mean = scale.map_or(first.sum / first.nx as f64, |(m, _)| m);
    phi.fill(f64::NAN);
    if scale.is_some_and(|(_, inv)| inv.is_nan()) || (scale.is_none() && !first.varies) {
        return (mean, f64::NAN, f64::NAN);
    }
    let fits = first.n >= cx.min_obs;
    let second = SecondSweep::<K>::new(cx, x, mean, fits.then_some(&first));
    let (inv_s, sd) = match scale {
        None => {
            let sd = (second.ss / (first.nx - 1) as f64).sqrt();
            (1.0 / sd, sd)
        }
        Some((_, inv)) => (inv, f64::NAN),
    };
    // a deviation that rounds to zero marks the column constant too
    if inv_s.is_infinite() {
        return (mean, f64::NAN, f64::NAN);
    }
    if fits {
        second.solve(cx, &first, phi);
        phi.iter_mut().for_each(|p| *p *= inv_s);
    }
    (mean, inv_s, sd)
}

/// A column's first sweep: its present cells, and those whose proxies are complete.
struct FirstSweep<const K: usize> {
    nx: usize,
    sum: f64,
    varies: bool,
    n: usize,
    xbar: f64,
    zbar: [f64; K],
}

impl<const K: usize> FirstSweep<K> {
    fn new<S: Scratch>(cx: &ColumnCtx<'_, S>, x: &[f64]) -> Self {
        let (z, zok) = (cx.z, cx.zok);
        let zero = [0.0; LANES];
        let (mut nx, mut sum, mut n, mut sx, mut sz) = (zero, zero, zero, zero, [zero; K]);
        let (mut lo, mut hi) = ([f64::INFINITY; LANES], [f64::NEG_INFINITY; LANES]);
        by_lane(x.len(), |l, r| {
            let v = x[r];
            let present = !v.is_nan();
            let joint = present && zok[r];
            nx[l] += if present { 1.0 } else { 0.0 };
            sum[l] += if present { v } else { 0.0 };
            lo[l] = lo[l].min(if present { v } else { f64::INFINITY });
            hi[l] = hi[l].max(if present { v } else { f64::NEG_INFINITY });
            n[l] += if joint { 1.0 } else { 0.0 };
            sx[l] += if joint { v } else { 0.0 };
            for a in 0..K {
                sz[a][l] += if joint { z[r * K + a] } else { 0.0 };
            }
        });
        let n = total(n);
        Self {
            nx: total(nx) as usize,
            sum: total(sum),
            varies: lo.iter().fold(f64::INFINITY, |m, &v| m.min(v))
                < hi.iter().fold(f64::NEG_INFINITY, |m, &v| m.max(v)),
            n: n as usize,
            xbar: total(sx) / n,
            zbar: array::from_fn(|a| total(sz[a]) / n),
        }
    }
}

/// A column's second sweep: squared deviations from its mean and, when it is fitted, the
/// cross products of pass 1 (centred with intercept; raw proxies on the centred column in the
/// PLS form).
struct SecondSweep<const K: usize> {
    ss: f64,
    cxy: [f64; K],
    cxx: [[f64; K]; K],
}

impl<const K: usize> SecondSweep<K> {
    fn new<S: Scratch>(
        cx: &ColumnCtx<'_, S>,
        x: &[f64],
        mean: f64,
        fit: Option<&FirstSweep<K>>,
    ) -> Self {
        let (z, zok) = (cx.z, cx.zok);
        let zero = [0.0; LANES];
        let (mut ss, mut cxy, mut cxx) = (zero, [zero; K], [[zero; K]; K]);
        by_lane(x.len(), |l, r| {
            let v = x[r];
            let present = !v.is_nan();
            let d = v - mean;
            ss[l] += if present { d * d } else { 0.0 };
            let Some(first) = fit else { return };
            let joint = present && zok[r];
            let (dx, dz): (f64, [f64; K]) = if cx.pls {
                (d, array::from_fn(|a| z[r * K + a]))
            } else {
                (
                    v - first.xbar,
                    array::from_fn(|a| z[r * K + a] - first.zbar[a]),
                )
            };
            for a in 0..K {
                cxy[a][l] += if joint { dz[a] * dx } else { 0.0 };
                for b in 0..K {
                    cxx[a][b][l] += if joint { dz[a] * dz[b] } else { 0.0 };
                }
            }
        });
        Self {
            ss: total(ss),
            cxy: cxy.map(total),
            cxx: cxx.map(|row| row.map(total)),
        }
    }

    /// The column's unscaled loadings into `phi`.
    fn solve<S: Scratch>(&self, cx: &ColumnCtx<'_, S>, first: &FirstSweep<K>, phi: &mut [f64]) {
        let w = cx.scratch.stride();
        if cx.pls {
            let mut raw = Raw::new(cx.scratch, K);
            raw.n = first.n;
            for a in 0..K {
                raw.r[a] = self.cxy[a];
                for b in 0..K {
                    raw.g[a * w + b] = self.cxx[a][b];
                }
            }
            raw.solve(phi);
        } else {
            let mut c = Centred::new(cx.scratch, K);
            c.n = first.n;
            c.ybar = first.xbar;
            for a in 0..K {
                c.xbar[a] = first.zbar[a];
                c.cxy[a] = self.cxy[a];
                for b in 0..K {
                    c.cxx[a * w + b] = self.cxx[a][b];
                }
            }
            c.solve(phi);
        }
    }
}

/// [`column_pass_k`] for more than [`INLINE_FACTORS`] proxies, the count read at run time: the
/// same sums in the same order, in lanes on the heap. The fixed-count sweeps keep their own code:
/// a form generic over both measured 2.3 times slower with one proxy.
#[inline(never)]
fn column_pass_wide<S: Scratch>(
    cx: &ColumnCtx<'_, S>,
    x: &[f64],
    scale: Option<(f64, f64)>,
    phi: &mut [f64],
) -> (f64, f64, f64) {
    let first = WideFirst::new(cx, x);
    let mean = scale.map_or(first.sum / first.nx as f64, |(m, _)| m);
    phi.fill(f64::NAN);
    if scale.is_some_and(|(_, inv)| inv.is_nan()) || (scale.is_none() && !first.varies) {
        return (mean, f64::NAN, f64::NAN);
    }
    let fits = first.n >= cx.min_obs;
    let second = WideSecond::new(cx, x, mean, fits.then_some(&first));
    let (inv_s, sd) = match scale {
        None => {
            let sd = (second.ss / (first.nx - 1) as f64).sqrt();
            (1.0 / sd, sd)
        }
        Some((_, inv)) => (inv, f64::NAN),
    };
    if inv_s.is_infinite() {
        return (mean, f64::NAN, f64::NAN);
    }
    if fits {
        second.solve(cx, &first, phi);
        phi.iter_mut().for_each(|p| *p *= inv_s);
    }
    (mean, inv_s, sd)
}

/// [`FirstSweep`] at a run-time proxy count.
struct WideFirst {
    nx: usize,
    sum: f64,
    varies: bool,
    n: usize,
    xbar: f64,
    zbar: Vec<f64>,
}

impl WideFirst {
    fn new<S: Scratch>(cx: &ColumnCtx<'_, S>, x: &[f64]) -> Self {
        let (z, zok, k) = (cx.z, cx.zok, cx.k);
        let zero = [0.0; LANES];
        let (mut nx, mut sum, mut n, mut sx, mut sz) = (zero, zero, zero, zero, vec![zero; k]);
        let (mut lo, mut hi) = ([f64::INFINITY; LANES], [f64::NEG_INFINITY; LANES]);
        by_lane(x.len(), |l, r| {
            let v = x[r];
            let present = !v.is_nan();
            let joint = present && zok[r];
            nx[l] += if present { 1.0 } else { 0.0 };
            sum[l] += if present { v } else { 0.0 };
            lo[l] = lo[l].min(if present { v } else { f64::INFINITY });
            hi[l] = hi[l].max(if present { v } else { f64::NEG_INFINITY });
            n[l] += if joint { 1.0 } else { 0.0 };
            sx[l] += if joint { v } else { 0.0 };
            for (s, &za) in sz.iter_mut().zip(&z[r * k..(r + 1) * k]) {
                s[l] += if joint { za } else { 0.0 };
            }
        });
        let n = total(n);
        Self {
            nx: total(nx) as usize,
            sum: total(sum),
            varies: lo.iter().fold(f64::INFINITY, |m, &v| m.min(v))
                < hi.iter().fold(f64::NEG_INFINITY, |m, &v| m.max(v)),
            n: n as usize,
            xbar: total(sx) / n,
            zbar: sz.into_iter().map(|s| total(s) / n).collect(),
        }
    }
}

/// [`SecondSweep`] at a run-time proxy count; `cxx` is row-major.
struct WideSecond {
    ss: f64,
    cxy: Vec<f64>,
    cxx: Vec<f64>,
}

impl WideSecond {
    fn new<S: Scratch>(
        cx: &ColumnCtx<'_, S>,
        x: &[f64],
        mean: f64,
        fit: Option<&WideFirst>,
    ) -> Self {
        let (z, zok, k) = (cx.z, cx.zok, cx.k);
        let zero = [0.0; LANES];
        let (mut ss, mut cxy, mut cxx) = (zero, vec![zero; k], vec![zero; k * k]);
        let mut dz = vec![0.0; k];
        by_lane(x.len(), |l, r| {
            let v = x[r];
            let present = !v.is_nan();
            let d = v - mean;
            ss[l] += if present { d * d } else { 0.0 };
            let Some(first) = fit else { return };
            let joint = present && zok[r];
            let dx = if cx.pls { d } else { v - first.xbar };
            for ((dza, &za), &zb) in dz.iter_mut().zip(&z[r * k..(r + 1) * k]).zip(&first.zbar) {
                *dza = if cx.pls { za } else { za - zb };
            }
            for (a, &dza) in dz.iter().enumerate() {
                cxy[a][l] += if joint { dza * dx } else { 0.0 };
                for (c, &dzb) in cxx[a * k..(a + 1) * k].iter_mut().zip(&dz) {
                    c[l] += if joint { dza * dzb } else { 0.0 };
                }
            }
        });
        Self {
            ss: total(ss),
            cxy: cxy.into_iter().map(total).collect(),
            cxx: cxx.into_iter().map(total).collect(),
        }
    }

    /// The column's unscaled loadings into `phi`.
    fn solve<S: Scratch>(&self, cx: &ColumnCtx<'_, S>, first: &WideFirst, phi: &mut [f64]) {
        let (k, w) = (cx.k, cx.scratch.stride());
        if cx.pls {
            let mut raw = Raw::new(cx.scratch, k);
            raw.n = first.n;
            for a in 0..k {
                raw.r[a] = self.cxy[a];
                for b in 0..k {
                    raw.g[a * w + b] = self.cxx[a * k + b];
                }
            }
            raw.solve(phi);
        } else {
            let mut c = Centred::new(cx.scratch, k);
            c.n = first.n;
            c.ybar = first.xbar;
            for a in 0..k {
                c.xbar[a] = first.zbar[a];
                c.cxy[a] = self.cxy[a];
                for b in 0..k {
                    c.cxx[a * w + b] = self.cxx[a * k + b];
                }
            }
            c.solve(phi);
        }
    }
}

/// What pass 1 reads besides the column: the proxies over the window and their completeness.
struct ColumnCtx<'a, S: Scratch> {
    scratch: S,
    k: usize,
    pls: bool,
    min_obs: usize,
    z: &'a [f64],
    zok: &'a [bool],
}

/// Pass 3: the target on `[1 | sigma]` over the rows holding both.
fn pass3<S: Scratch>(fit: &mut Fit<S>, y: &[f64], sigma: &[f64], sig_ok: &[bool]) {
    let (k, scratch) = (fit.k, fit.scratch);
    let mut c = Centred::new(scratch, k);
    let (mut sy, mut ss) = (0.0, scratch.vector(0.0));
    let rows = || (0..y.len()).filter(|&r| sig_ok[r] && !y[r].is_nan());
    for r in rows() {
        c.n += 1;
        sy += y[r];
        for l in 0..k {
            ss[l] += sigma[r * k + l];
        }
    }
    if c.n == 0 {
        fit.beta.as_mut().fill(f64::NAN);
        return;
    }
    let n = c.n as f64;
    c.ybar = sy / n;
    for (xbar, &s) in c.xbar.as_mut().iter_mut().zip(&ss.as_ref()[..k]) {
        *xbar = s / n;
    }
    let ybar = c.ybar;
    let mut dp = scratch.vector(0.0);
    for r in rows() {
        accumulate(&mut c, &mut dp, &sigma[r * k..(r + 1) * k], y[r] - ybar);
    }
    let mut slopes = scratch.vector(0.0);
    fit.beta[0] = c.solve(slopes.as_mut());
    fit.beta.as_mut()[1..=k].copy_from_slice(&slopes.as_ref()[..k]);
}
