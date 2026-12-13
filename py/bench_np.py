#!/usr/bin/env -S python3
"""
NumPy half of the `np` benchmark rows: the NumPy / SciPy / pandas call that each function of
`uni.data.np` (Scala) and `uni::np` (Rust) stands for, timed on the same inputs, and the `mat.`
rows: `Mat`'s sum and std on a matrix, its transpose and its row- and column-range slices; and
`np.linalg.lstsq` at three shapes (rows x columns of `a`, two right-hand sides).

Counterpart to `uni.apps.NpBench` and `rust/src/bin/bench_np.rs`; `uni.apps.NpBench` joins the
three on the row label and reports every row where uni is slower than this column.

    ./runNpBench.sh -check       # all three, and the verdict
    python py/bench_np.py        # this column alone; an argument limits it to matching rows

Each function is timed at two sizes: `/1k` (1,000 elements, the minimum over BATCHES batches of
CALLS calls, divided by CALLS) and `/1m` (1,000,000 elements, the minimum over ITERS single
calls), the minimum taken over at least TIMED_MS of rounds, after at least WARMUP rounds and
WARMUP_MS of them: a row that streams its input from the shared L3 cache takes up to 1.5x as long
until that path has been busy for a few hundred milliseconds. The `mat.` rows reduce a 30x33
matrix at `/1k` and a 1000x1000 one at `/1m`, holding the first elements of `x`. A `lstsq` row is
labelled by its shape and timed as `/1k` is when `a` holds at most 1,000 elements, else as `/1m`.
Inputs, sizes, counts and times must match the other two halves.

`uni.apps.NpBench` first runs `bench_np.py --pin PID` on its own process: on a machine that mixes
core classes it confines that process, and so the halves it starts, to the fastest class: a row
timed on an efficiency core takes up to twice as long.

Deps: numpy, scipy; pandas for the expanding and rolling rows (skipped without it).
"""

import ctypes
import math
import os
import struct
import sys
import time
from pathlib import Path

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
WARMUP_MS = 300.0
TIMED_MS = 200.0


def min_rounds(fn, calls, least, ms):
    """Minimum wall time of one call, in ms, over at least `least` rounds of `calls` calls and `ms`
    milliseconds of them."""
    rounds, spent, best = 0, 0.0, float("inf")
    while rounds < least or spent < ms:
        t0 = time.perf_counter_ns()
        for _ in range(calls):
            fn()
        took = (time.perf_counter_ns() - t0) / 1e6
        rounds, spent, best = rounds + 1, spent + took, min(best, took / calls)
    return best


def bench(label, fn, small):
    """Minimum wall time of one call, in ms, after the warm-up."""
    calls = CALLS if small else 1
    min_rounds(fn, calls, WARMUP, WARMUP_MS)
    best = min_rounds(fn, calls, BATCHES if small else ITERS, TIMED_MS)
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
        "nanvar": lambda: np.nanvar(x),
        "nanstd": lambda: np.nanstd(x),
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


LSTSQ_SHAPES = ((200, 5), (2000, 20), (300, 300))
LSTSQ_RHS = 2


def lstsq_rows():
    """`np.linalg.lstsq` at each shape of LSTSQ_SHAPES, on a standard-normal `a` and the LSTSQ_RHS
    right-hand sides drawn after it; each row timed as `/1k` is when `a` holds at most SMALL
    elements, else as `/1m`."""
    out = {}
    for m, n in LSTSQ_SHAPES:
        rng = np.random.default_rng(42)
        a = rng.standard_normal((m, n))
        b = rng.standard_normal((m, LSTSQ_RHS))
        out[f"np.linalg.lstsq/{m}x{n}"] = ((lambda a=a, b=b: np.linalg.lstsq(a, b)), m * n <= SMALL)
    return out


def cpu_list(text):
    """The CPUs of a Linux CPU list such as `0-7,16`."""
    cpus = []
    for part in text.strip().split(","):
        lo, _, hi = part.partition("-")
        cpus += range(int(lo), int(hi or lo) + 1)
    return cpus


def core_classes():
    """Each logical CPU's core class, higher the faster, or {} where the platform does not say."""
    if sys.platform == "win32":
        k32 = ctypes.WinDLL("kernel32")
        size = ctypes.c_ulong(0)
        k32.GetLogicalProcessorInformationEx(0, None, ctypes.byref(size))  # 0: a record a core
        buf = ctypes.create_string_buffer(size.value)
        if not k32.GetLogicalProcessorInformationEx(0, buf, ctypes.byref(size)):
            return {}
        raw, classes, at = buf.raw, {}, 0
        while at < size.value:
            (length,) = struct.unpack_from("<I", raw, at + 4)
            mask, group = struct.unpack_from("<QH", raw, at + 32)
            if group == 0:
                classes |= {cpu: raw[at + 9] for cpu in range(64) if mask >> cpu & 1}
            at += length
        return classes
    if sys.platform.startswith("linux"):
        cpus = sorted(os.sched_getaffinity(0))
        hybrid = Path("/sys/devices/cpu_core/cpus")
        if hybrid.exists():
            fast = set(cpu_list(hybrid.read_text()))
            return {cpu: int(cpu in fast) for cpu in cpus}
        caps = [Path(f"/sys/devices/system/cpu/cpu{cpu}/cpu_capacity") for cpu in cpus]
        if all(p.exists() for p in caps):
            return {cpu: int(p.read_text()) for cpu, p in zip(cpus, caps)}
    return {}


def kernel32():
    """kernel32 with the signatures the affinity calls need."""
    k32 = ctypes.WinDLL("kernel32")
    k32.OpenProcess.restype = ctypes.c_void_p
    k32.GetProcessAffinityMask.argtypes = [ctypes.c_void_p] + [ctypes.POINTER(ctypes.c_size_t)] * 2
    k32.SetProcessAffinityMask.argtypes = [ctypes.c_void_p, ctypes.c_size_t]
    k32.CloseHandle.argtypes = [ctypes.c_void_p]
    return k32


def allowed_cpus(pid):
    """The CPUs process `pid` may run on; [] when it cannot be read."""
    if sys.platform == "win32":
        k32 = kernel32()
        handle = k32.OpenProcess(0x1000, False, pid)  # query limited information
        own, system = ctypes.c_size_t(), ctypes.c_size_t()
        ok = handle and k32.GetProcessAffinityMask(handle, ctypes.byref(own), ctypes.byref(system))
        if handle:
            k32.CloseHandle(handle)
        return [cpu for cpu in range(64) if own.value >> cpu & 1] if ok else []
    if sys.platform.startswith("linux"):
        return sorted(os.sched_getaffinity(pid))
    return list(range(os.cpu_count() or 1))


def confine(pid, cpus):
    """Confines process `pid`, every thread of it and every process it starts from then on, to `cpus`."""
    if sys.platform == "win32":
        k32 = kernel32()
        handle = k32.OpenProcess(0x0200, False, pid)  # set information
        if handle:
            k32.SetProcessAffinityMask(handle, sum(1 << cpu for cpu in cpus))
            k32.CloseHandle(handle)
    else:
        for task in os.listdir(f"/proc/{pid}/task"):
            os.sched_setaffinity(int(task), cpus)


def pin(pid):
    """Confines process `pid` to the fastest core class of the CPUs it may run on, where they mix
    classes, and prints how many CPUs it then runs on."""
    allowed, classes = allowed_cpus(pid), core_classes()
    kinds = {classes.get(cpu) for cpu in allowed}
    if not allowed or None in kinds or len(kinds) < 2:
        print(f"cores: {len(allowed)} of {len(allowed)}" if allowed else "cores: not read")
        return
    fast = [cpu for cpu in allowed if classes[cpu] == max(kinds)]
    confine(pid, fast)
    print(f"cores: {len(allowed_cpus(pid))} of {len(allowed)}, the fastest class")


def max_drawdown(steps):
    path = np.cumsum(steps)
    return (np.maximum.accumulate(path) - path).max()


if __name__ == "__main__":
    if sys.argv[1:2] == ["--pin"]:
        pin(int(sys.argv[2]))
        sys.exit()
    print("── NumPy np Benchmarks ────────────────────────────────────────────────")
    pandas = pd.__version__ if pd is not None else "absent"
    print(f"config: numpy={np.__version__} pandas={pandas} small={SMALL} large={LARGE}")
    only = sys.argv[1] if len(sys.argv) > 1 else ""
    for n, tag in ((SMALL, "1k"), (LARGE, "1m")):
        for name, fn in rows(n).items():
            if only in f"{name}/{tag}":
                bench(f"{name}/{tag}", fn, n == SMALL)
    for label, (fn, small) in lstsq_rows().items():
        if only in label:
            bench(label, fn, small)
