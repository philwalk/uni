#!/usr/bin/env -S python3
"""
NumPy half of the `np` benchmark rows: the NumPy / SciPy / pandas call that each function of
`uni.data.np` (Scala) and `uni::np` (Rust) stands for, timed on the same inputs, and the `mat.`
rows: `Mat`'s sum and std on a matrix, its transpose and its row- and column-range slices.

Counterpart to `uni.apps.NpBench` and `rust/src/bin/bench_np.rs`; `uni.apps.NpBench` joins the
three on the row label and reports every row where uni is slower than this column.

    ./runNpBench.sh -check       # all three, and the verdict
    python py/bench_np.py        # this column alone; an argument limits it to matching rows

Each function is timed at two sizes: `/1k` (1,000 elements, the minimum over BATCHES batches of
CALLS calls, divided by CALLS) and `/1m` (1,000,000 elements, the minimum over ITERS single
calls). The `mat.` rows reduce a 30x33 matrix at `/1k` and a 1000x1000 one at `/1m`, holding the
first elements of `x`. Inputs, sizes and counts must match the other two halves.

Deps: numpy, scipy; pandas for the expanding and rolling rows (skipped without it).
"""

import math
import sys
import time

import numpy as np
from scipy import stats

try:
    import pandas as pd
except ImportError:
    pd = None

SMALL = 1_000
LARGE = 1_000_000
CALLS = 100
BATCHES = 40
WARMUP = 5
ITERS = 30


def bench(label, fn, small):
    """Minimum wall time of one call, in ms."""
    calls = CALLS if small else 1
    best = float("inf")
    for i in range(WARMUP + (BATCHES if small else ITERS)):
        t0 = time.perf_counter_ns()
        for _ in range(calls):
            fn()
        ms = (time.perf_counter_ns() - t0) / 1e6 / calls
        if i >= WARMUP and ms < best:
            best = ms
    print(f"  [Python] {label:<28} {best:12.6f} ms/call")


def rows(n):
    """The rows for one size, on inputs the other two halves draw the same way, each keyed by its
    label without the size."""
    rng = np.random.default_rng(42)
    x = rng.standard_normal(n)
    y = rng.standard_normal(n)
    pos = np.abs(x) + 1.0
    tied = np.floor(x * 10.0)
    mask = x > 0.0
    ordered = np.sort(x)
    places = np.argsort(y)
    starts = np.arange(0, n, 10)
    packed = np.packbits(mask)
    words = x.view(np.uint64)
    out = {
        "sort": lambda: np.sort(x),
        "argsort": lambda: np.argsort(x, kind="stable"),
        "unique": lambda: np.unique(tied),
        "lexsort": lambda: np.lexsort((y, tied)),
        "searchsorted": lambda: np.searchsorted(ordered, y),
        "sum": lambda: np.sum(x),
        "mean": lambda: np.mean(x),
        "var": lambda: np.var(x),
        "std": lambda: np.std(x),
        "nansum": lambda: np.nansum(x),
        "max": lambda: np.max(x),
        "min": lambda: np.min(x),
        "argmax": lambda: np.argmax(x),
        "median": lambda: np.median(x),
        "percentile": lambda: np.percentile(x, 37.5),
        "cumsum": lambda: np.cumsum(x),
        "maximum_accumulate": lambda: np.maximum.accumulate(x),
        "add_reduceat": lambda: np.add.reduceat(x, starts),
        "diff": lambda: np.diff(x),
        "clip": lambda: np.clip(x, -1.0, 1.0),
        "where": lambda: np.where(mask, x, y),
        "nonzero": lambda: np.nonzero(mask)[0],
        "compress": lambda: x[mask],
        "count_nonzero": lambda: np.count_nonzero(mask),
        "take": lambda: x[places],
        "roll": lambda: np.roll(x, 7),
        "concatenate": lambda: np.concatenate([x, y]),
        "exp": lambda: np.exp(x),
        "log": lambda: np.log(pos),
        "log1p": lambda: np.log1p(pos),
        "expm1": lambda: np.expm1(x),
        "sqrt": lambda: np.sqrt(pos),
        "abs": lambda: np.abs(x),
        "square": lambda: np.square(x),
        "sign": lambda: np.sign(x),
        "isfinite": lambda: np.isfinite(x),
        "isnan": lambda: np.isnan(x),
        "nan_to_num": lambda: np.nan_to_num(x),
        "maximum": lambda: np.maximum(x, y),
        "interp": lambda: np.interp(y, ordered, x),
        "rankdata": lambda: stats.rankdata(tied),
        "corrcoef": lambda: np.corrcoef(x, y)[0, 1],
        "spearmanr": lambda: stats.spearmanr(x, y).statistic,
        "median_abs_deviation": lambda: stats.median_abs_deviation(x),
        "max_drawdown": lambda: max_drawdown(x),
        "fsum": lambda: math.fsum(x),
        "packbits": lambda: np.packbits(mask),
        "unpackbits": lambda: np.unpackbits(packed),
        "bitwise_count": lambda: np.bitwise_count(words),
        "linspace": lambda: np.linspace(0.0, 1.0, n),
        "astype": lambda: x.astype(np.float32),
    }
    if pd is not None:
        series = pd.Series(x)
        window = min(480, n)
        out["expanding_median"] = lambda: series.expanding(1).median().to_numpy()
        out["rolling_median"] = lambda: series.rolling(window, min_periods=window // 2).median().to_numpy()
    return {f"np.{name}": fn for name, fn in out.items()} | mat_rows(x, n)


def mat_shape(n):
    """Rows and columns of the matrix the `mat.` rows reduce at each size."""
    return (30, 33) if n == SMALL else (1000, 1000)


def mat_rows(x, n):
    """`Mat`'s reductions as NumPy computes them on a matrix holding the first elements of `x` and
    on views of it, each view built once, outside the timed call."""
    r, c = mat_shape(n)
    a = x[: r * c].reshape(r, c)
    t, rows1, cols1 = a.T, a[1:], a[:, 1:]
    return {
        "mat.sum": lambda: a.sum(),
        "mat.T.sum": lambda: t.sum(),
        "mat.rows1.sum": lambda: rows1.sum(),
        "mat.cols1.sum": lambda: cols1.sum(),
        "mat.std": lambda: a.std(),
        "mat.T.std": lambda: t.std(),
        "mat.cols1.std": lambda: cols1.std(),
    }


def max_drawdown(steps):
    path = np.cumsum(steps)
    return (np.maximum.accumulate(path) - path).max()


if __name__ == "__main__":
    print("── NumPy np Benchmarks ────────────────────────────────────────────────")
    pandas = pd.__version__ if pd is not None else "absent"
    print(f"config: numpy={np.__version__} pandas={pandas} small={SMALL} large={LARGE}")
    only = sys.argv[1] if len(sys.argv) > 1 else ""
    for n, tag in ((SMALL, "1k"), (LARGE, "1m")):
        for name, fn in rows(n).items():
            if only in f"{name}/{tag}":
                bench(f"{name}/{tag}", fn, n == SMALL)
