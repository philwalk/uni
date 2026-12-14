//! Rust half of the `np` benchmark rows: every function of `uni::np` that has a NumPy, SciPy or
//! pandas equivalent, timed on the inputs `py/bench_np.py` and `uni.apps.NpBench` draw, and the
//! `mat.` rows: `MatD`'s sum and std on a matrix, its transpose and its row- and column-range
//! slices; and `np.linalg.lstsq` at three shapes.
//!
//! `uni.apps.NpBench` joins the three on the row label and reports every row where this column
//! is slower than NumPy's. An argument limits the run to the rows whose label contains it. Each function is timed at two sizes: `/1k` (the minimum over
//! `BATCHES` batches of `CALLS` calls, divided by `CALLS`) and `/1m` (the minimum over `ITERS`
//! single calls), the minimum taken over at least `TIMED_MS` of rounds, after at least `WARMUP`
//! rounds and `WARMUP_MS` of them: a row that streams its input from the shared L3 cache takes up
//! to 1.5x as long until that path has been busy for a few hundred milliseconds. The `mat.` rows
//! reduce a 30x33 matrix at `/1k` and a 1000x1000 one at `/1m`, holding the first elements of
//! `x`. A `lstsq` row is labelled by its shape. Sizes, counts and times must match the other two
//! halves.

#![allow(
    clippy::print_stdout,
    reason = "benchmark runner; its whole output is the result"
)]

use std::hint::black_box;
use std::time::Instant;

use uni::NumPyRng;
use uni::np;
use uni::udata::MatD;

const SMALL: usize = 1_000;
const LARGE: usize = 1_000_000;
const CALLS: usize = 100;
const BATCHES: usize = 40;
const WARMUP: usize = 5;
const ITERS: usize = 30;
const WARMUP_MS: f64 = 300.0;
const TIMED_MS: f64 = 200.0;

/// The inputs of one size, drawn and derived as the other two halves do.
struct Inputs {
    x: Vec<f64>,
    y: Vec<f64>,
    pos: Vec<f64>,
    tied: Vec<f64>,
    mask: Vec<bool>,
    ordered: Vec<f64>,
    places: Vec<usize>,
    starts: Vec<usize>,
    packed: Vec<u8>,
    words: Vec<u64>,
}

impl Inputs {
    fn new(n: usize) -> Self {
        let mut rng = NumPyRng::new(42);
        let x: Vec<f64> = (0..n).map(|_| rng.randn()).collect();
        let y: Vec<f64> = (0..n).map(|_| rng.randn()).collect();
        let mask: Vec<bool> = x.iter().map(|&v| v > 0.0).collect();
        Self {
            pos: x.iter().map(|v| v.abs() + 1.0).collect(),
            tied: x.iter().map(|v| (v * 10.0).floor()).collect(),
            ordered: np::sort(&x),
            places: np::argsort(&y),
            starts: (0..n).step_by(10).collect(),
            packed: np::packbits(&mask),
            words: x.iter().map(|v| v.to_bits()).collect(),
            mask,
            x,
            y,
        }
    }
}

/// Minimum wall time of one call in ms, over at least `least` rounds and `ms` milliseconds of them.
fn min_rounds(calls: usize, least: usize, ms: f64, op: &mut impl FnMut() -> f64) -> f64 {
    let (mut rounds, mut spent, mut best) = (0, 0.0, f64::INFINITY);
    while rounds < least || spent < ms {
        let t0 = Instant::now();
        for _ in 0..calls {
            black_box(op());
        }
        let round = t0.elapsed().as_secs_f64() * 1000.0;
        (rounds, spent, best) = (rounds + 1, spent + round, best.min(round / calls as f64));
    }
    best
}

/// Minimum wall time of one call in ms, after the warm-up; `op` returns a value read from its
/// result, which keeps the call alive.
fn min_ms(small: bool, mut op: impl FnMut() -> f64) -> f64 {
    let calls = if small { CALLS } else { 1 };
    min_rounds(calls, WARMUP, WARMUP_MS, &mut op);
    min_rounds(
        calls,
        if small { BATCHES } else { ITERS },
        TIMED_MS,
        &mut op,
    )
}

/// Times one row and prints it, unless its label lacks `only`.
fn timed(label: &str, small: bool, only: &str, op: &mut dyn FnMut() -> f64) {
    if label.contains(only) {
        let ms = min_ms(small, op);
        println!("  [Rust] {label:<28} {ms:12.6} ms/call");
    }
}

/// Rows and columns of the matrix the `mat.` rows reduce at each size.
const fn mat_shape(n: usize) -> (usize, usize) {
    if n == SMALL { (30, 33) } else { (1000, 1000) }
}

/// The `mat.` rows of one size, on a matrix holding the first elements of `x` and on views of
/// it, each view built once, outside the timed call.
fn mat_rows(n: usize, tag: &str, only: &str, x: &[f64]) {
    let small = n == SMALL;
    let (r, c) = mat_shape(n);
    let m = MatD::create(x[..r * c].to_vec(), r, c);
    let (ri, ci) = (r as i64, c as i64);
    let t = m.T();
    let rows1 = m.slice(1..ri, 0..ci);
    let cols1 = m.slice(0..ri, 1..ci);
    let row = |name: &str, op: &mut dyn FnMut() -> f64| {
        timed(&format!("mat.{name}/{tag}"), small, only, op);
    };
    row("sum", &mut || m.sum());
    row("T.sum", &mut || t.sum());
    row("rows1.sum", &mut || rows1.sum());
    row("cols1.sum", &mut || cols1.sum());
    row("std", &mut || m.std());
    row("T.std", &mut || t.std());
    row("cols1.std", &mut || cols1.std());
}

/// The shapes (rows, columns of `a`) of the `np.linalg.lstsq` rows, each with `LSTSQ_RHS`
/// right-hand sides.
const LSTSQ_SHAPES: [(usize, usize); 3] = [(200, 5), (2000, 20), (300, 300)];
const LSTSQ_RHS: usize = 2;

/// `np.linalg.lstsq` at each of `LSTSQ_SHAPES`, on a standard-normal `a` and the `LSTSQ_RHS`
/// right-hand sides drawn after it; a row is timed as `/1k` is when `a` holds at most `SMALL`
/// elements, else as `/1m`.
fn lstsq_rows(only: &str) {
    for (m, n) in LSTSQ_SHAPES {
        let mut rng = NumPyRng::new(42);
        let a = MatD::create((0..m * n).map(|_| rng.randn()).collect(), m, n);
        let b = MatD::create(
            (0..m * LSTSQ_RHS).map(|_| rng.randn()).collect(),
            m,
            LSTSQ_RHS,
        );
        timed(
            &format!("np.linalg.lstsq/{m}x{n}"),
            m * n <= SMALL,
            only,
            &mut || np::linalg::lstsq(&a, &b).0.at(0, 0),
        );
    }
}

fn first(values: &[f64]) -> f64 {
    values.first().copied().unwrap_or(0.0)
}

fn first_place(values: &[usize]) -> f64 {
    values.first().map_or(0.0, |&v| v as f64)
}

fn first_flag(values: &[bool]) -> f64 {
    values.first().map_or(0.0, |&v| f64::from(u8::from(v)))
}

/// Every row of one size, in the order the tables show them.
fn rows(n: usize, tag: &str, only: &str) {
    let small = n == SMALL;
    let d = Inputs::new(n);
    let (x, y, pos, tied, mask) = (&d.x[..], &d.y[..], &d.pos[..], &d.tied[..], &d.mask[..]);
    let window = 480.min(n);
    let row = |name: &str, op: &mut dyn FnMut() -> f64| {
        timed(&format!("np.{name}/{tag}"), small, only, op);
    };
    row("sort", &mut || first(&np::sort(x)));
    row("argsort", &mut || first_place(&np::argsort(x)));
    row("unique", &mut || first(&np::unique(tied)));
    row("lexsort", &mut || first_place(&np::lexsort(&[y, tied])));
    row("searchsorted", &mut || {
        first_place(&np::searchsorted(&d.ordered, y, np::Side::Left))
    });
    row("sum", &mut || np::sum(x));
    row("mean", &mut || np::mean(x));
    row("var", &mut || np::var(x));
    row("std", &mut || np::std(x));
    row("nansum", &mut || np::nansum(x));
    row("nanvar", &mut || np::nanvar(x));
    row("nanstd", &mut || np::nanstd(x));
    row("max", &mut || np::max(x));
    row("min", &mut || np::min(x));
    row("argmax", &mut || np::argmax(x) as f64);
    row("median", &mut || np::median(x));
    row("percentile", &mut || np::percentile(x, 37.5));
    row("cumsum", &mut || first(&np::cumsum(x)));
    row("maximum_accumulate", &mut || {
        first(&np::maximum_accumulate(x))
    });
    row("add_reduceat", &mut || {
        first(&np::add_reduceat(x, &d.starts))
    });
    row("diff", &mut || first(&np::diff(x)));
    row("clip", &mut || first(&np::clip(x, -1.0, 1.0)));
    row("where", &mut || first(&np::where_(mask, x, y)));
    row("nonzero", &mut || first_place(&np::nonzero(mask)));
    row("compress", &mut || first(&np::compress(mask, x)));
    row("count_nonzero", &mut || np::count_nonzero(mask) as f64);
    row("take", &mut || first(&np::take(x, &d.places)));
    row("roll", &mut || first(&np::roll(x, 7)));
    row("concatenate", &mut || first(&np::concatenate(&[x, y])));
    row("exp", &mut || first(&np::exp(x)));
    row("log", &mut || first(&np::log(pos)));
    row("log1p", &mut || first(&np::log1p(pos)));
    row("expm1", &mut || first(&np::expm1(x)));
    row("sqrt", &mut || first(&np::sqrt(pos)));
    row("abs", &mut || first(&np::abs(x)));
    row("square", &mut || first(&np::square(x)));
    row("sign", &mut || first(&np::sign(x)));
    row("isfinite", &mut || first_flag(&np::isfinite(x)));
    row("isnan", &mut || first_flag(&np::isnan(x)));
    row("nan_to_num", &mut || first(&np::nan_to_num(x)));
    row("maximum", &mut || first(&np::maximum(x, y)));
    row("interp", &mut || first(&np::interp(y, &d.ordered, x)));
    row("rankdata", &mut || first(&np::rankdata(tied)));
    row("corrcoef", &mut || np::corrcoef(x, y));
    row("spearmanr", &mut || np::spearmanr(x, y));
    row("median_abs_deviation", &mut || {
        np::median_abs_deviation(x, 1.0)
    });
    row("max_drawdown", &mut || np::max_drawdown(x));
    row("fsum", &mut || np::fsum(x));
    row("packbits", &mut || {
        np::packbits(mask).first().map_or(0.0, |&b| f64::from(b))
    });
    row("unpackbits", &mut || first_flag(&np::unpackbits(&d.packed)));
    row("bitwise_count", &mut || {
        np::bitwise_count(&d.words)
            .first()
            .map_or(0.0, |&c| f64::from(c))
    });
    row("linspace", &mut || first(&np::linspace(0.0, 1.0, n)));
    row("astype", &mut || {
        np::astype::<f32>(x).first().map_or(0.0, |&v| f64::from(v))
    });
    row("expanding_median", &mut || {
        np::expanding_median(x, 1).last().copied().unwrap_or(0.0)
    });
    row("rolling_median", &mut || {
        np::rolling_median(x, window, window / 2)
            .last()
            .copied()
            .unwrap_or(0.0)
    });
    mat_rows(n, tag, only, x);
}

fn main() {
    println!("── Rust np Benchmarks ─────────────────────────────────────────────────");
    if cfg!(debug_assertions) {
        println!("  WARNING: debug build — run with `cargo run --release --bin bench_np`");
    }
    println!(
        "config: threads={} small={SMALL} large={LARGE}",
        rayon::current_num_threads()
    );
    let only = std::env::args().nth(1).unwrap_or_default();
    rows(SMALL, "1k", &only);
    rows(LARGE, "1m", &only);
    lstsq_rows(&only);
}
