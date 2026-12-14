#!/usr/bin/env -S python3
"""Writes test-data/numpy-array-parity/numpy-reference.txt: NumPy's (and SciPy's) own output for
the functions of `uni::np` / `uni.data.np`, which both twins' tests read.

Each case is

    case <function>#<tag>
    arg <kind> <hex word>...     one line per argument, in call order
    out <kind> <hex word>...

Kinds: `f` IEEE-754 bits of a float64, `i` a signed 64-bit integer, `b` 0 or 1, and for a
result only `~`, a float64 the twins match to a few ulps and not to the bit (libm and BLAS
results), `t`, one they match to a relative 1e-9 (an iterative solve), and `l`, one they match to a relative 1e-10 (a
least-squares solve through the twins' own SVD). Every NaN is written as 7ff8000000000000.

Run from the repository root with NumPy 2.x and SciPy; rerun only when values are meant to move.
"""
import struct
import sys
from pathlib import Path

import numpy as np
from scipy import optimize, stats

OUT = Path("test-data/numpy-array-parity/numpy-reference.txt")
NAN = "7ff8000000000000"
lines = []


def fword(v):
    v = float(v)
    return NAN if v != v else struct.pack(">d", v).hex()


def iword(v):
    return format(int(v) & 0xFFFFFFFFFFFFFFFF, "016x")


def words(kind, values):
    values = np.atleast_1d(np.asarray(values)).ravel()
    if kind in ("f", "~", "l"):
        return [fword(v) for v in values]
    return [iword(v) for v in values]


def case(name, args, kind, result):
    lines.append(f"case {name}")
    for k, values in args:
        lines.append(" ".join(["arg", k] + words(k, values)))
    lines.append(" ".join(["out", kind] + words(kind, result)))


rng = np.random.default_rng(20261207)


def floats(n, wild=False):
    x = rng.standard_normal(n)
    return x * 10.0 ** rng.integers(-6, 7, n) if wild else x


def with_nans(x, every=5):
    x = x.copy()
    x[::every] = np.nan
    return x


def ties(n, levels=7):
    return rng.integers(0, levels, n).astype(float)


LENGTHS = [1, 2, 7, 8, 9, 31, 127, 128, 129, 300, 1000]

# selection and shape
for n in (1, 9, 40):
    cond = rng.random(n) < 0.5
    a, b = floats(n), floats(n)
    case(f"where#arrays{n}", [("b", cond), ("f", a), ("f", b)], "f", np.where(cond, a, b))
    case(f"where#scalar{n}", [("b", cond), ("f", a), ("f", [0.25])], "f", np.where(cond, a, 0.25))
    x = np.where(rng.random(n) < 0.4, 0.0, floats(n))
    case(f"nonzero#float{n}", [("f", x)], "i", np.nonzero(x)[0])
    case(f"nonzero#bool{n}", [("b", cond)], "i", np.nonzero(cond)[0])
case("nonzero#nan", [("f", [0.0, np.nan, -0.0, 3.0])], "i", np.nonzero(np.array([0.0, np.nan, -0.0, 3.0]))[0])
parts = [floats(3), floats(0), floats(5), floats(1)]
case("concatenate#four", [("f", p) for p in parts], "f", np.concatenate(parts))
for n in (1, 6, 25):
    x = floats(n)
    for shift in (0, 1, -1, 3, -4, n, n + 2, -3 * n - 1):
        case(f"roll#{n}_{shift}", [("f", x), ("i", [shift])], "f", np.roll(x, shift))
x = floats(12)
idx = rng.integers(0, 12, 9)
case("take#twelve", [("f", x), ("i", idx)], "f", np.take(x, idx))
for gone in ([0], [11], [3, 4, 9], [5, 5, 2], []):
    case(f"delete#{len(gone)}_{sum(gone)}", [("f", x), ("i", gone)], "f", np.delete(x, np.array(gone, dtype=int)))
for n in (2, 9, 40):
    x = floats(n, wild=True)
    case(f"diff#{n}", [("f", x)], "f", np.diff(x))
    case(f"clip#{n}", [("f", x), ("f", [-0.5]), ("f", [1.5])], "f", np.clip(x, -0.5, 1.5))
case("clip#nan", [("f", [np.nan, -9.0, 9.0]), ("f", [-1.0]), ("f", [1.0])], "f", np.clip(np.array([np.nan, -9.0, 9.0]), -1.0, 1.0))

# sorting and searching
for n in (1, 8, 33, 200):
    for label, x in (("plain", floats(n)), ("ties", ties(n)), ("nan", with_nans(ties(n), 4))):
        case(f"sort#{label}{n}", [("f", x)], "f", np.sort(x))
        case(f"argsort#{label}{n}", [("f", x)], "i", np.argsort(x, kind="stable"))
        case(f"argsort_desc#{label}{n}", [("f", x)], "i", np.argsort(-x, kind="stable"))
        if label != "nan":
            case(f"unique#{label}{n}", [("f", x)], "f", np.unique(x))
        for method in ("average", "min", "max", "dense", "ordinal"):
            case(f"rankdata#{method}_{label}{n}", [("f", x)], "f", stats.rankdata(x, method=method))
case("unique#nan", [("f", [3.0, np.nan, 1.0, np.nan, 3.0])], "f", np.unique(np.array([3.0, np.nan, 1.0, np.nan, 3.0])))
for n in (0, 1, 10, 60):
    a = np.sort(ties(n, 12))
    v = np.concatenate([ties(15, 12), [-1.0, 12.0, 5.5, np.nan]])
    for side in ("left", "right"):
        case(f"searchsorted#{side}{n}", [("f", a), ("f", v)], "i", np.searchsorted(a, v, side=side))
a = np.array([1.0, 2.0, 2.0, np.nan, np.nan])
for side in ("left", "right"):
    v = np.array([2.0, np.nan, 9.0])
    case(f"searchsorted#{side}_nan", [("f", a), ("f", v)], "i", np.searchsorted(a, v, side=side))
for n in (1, 12, 50):
    keys = [ties(n, 3), ties(n, 4), ties(n, 2)]
    case(f"lexsort#{n}", [("f", k) for k in keys], "i", np.lexsort(keys))

# reductions
case("sum#empty", [("f", [])], "f", np.sum(np.array([])))
case("nansum#empty", [("f", [])], "f", np.nansum(np.array([])))
for n in LENGTHS:
    x = floats(n, wild=True)
    xn = with_nans(x) if n > 1 else x
    case(f"sum#{n}", [("f", x)], "f", np.sum(x))
    case(f"mean#{n}", [("f", x)], "f", np.mean(x))
    case(f"var#{n}", [("f", x)], "f", np.var(x))
    case(f"std#{n}", [("f", x)], "f", np.std(x))
    if n > 1:
        case(f"var_ddof#{n}", [("f", x), ("i", [1])], "f", np.var(x, ddof=1))
        case(f"std_ddof#{n}", [("f", x), ("i", [1])], "f", np.std(x, ddof=1))
    case(f"nansum#{n}", [("f", xn)], "f", np.nansum(xn))
    case(f"nanmean#{n}", [("f", xn)], "f", np.nanmean(xn))
    case(f"median#{n}", [("f", x)], "f", np.median(x))
    case(f"max#{n}", [("f", x)], "f", np.max(x))
    case(f"min#{n}", [("f", x)], "f", np.min(x))
    case(f"argmax#{n}", [("f", x)], "i", [np.argmax(x)])
    case(f"argmin#{n}", [("f", x)], "i", [np.argmin(x)])
    for q in (0.0, 2.5, 25.0, 50.0, 90.0, 99.9, 100.0):
        case(f"percentile#{n}_{q}", [("f", x), ("f", [q])], "f", np.percentile(x, q))
x = np.array([1.0, np.nan, 5.0, 2.0])
for name, value in (("median", np.median(x)), ("max", np.max(x)), ("min", np.min(x)), ("sum", np.sum(x)), ("percentile", None)):
    if value is not None:
        case(f"{name}#nan", [("f", x)], "f", value)
case("percentile#nan", [("f", x), ("f", [30.0])], "f", np.percentile(x, 30.0))
case("argmax#nan", [("f", x)], "i", [np.argmax(x)])
case("argmin#nan", [("f", x)], "i", [np.argmin(x)])
case("argmax#ties", [("f", [2.0, 7.0, 7.0, 1.0])], "i", [1])
case("median#neg_zero", [("f", [-0.0, -0.0])], "f", np.median(np.array([-0.0, -0.0])))

# accumulations
for n in (1, 9, 40, 300):
    x = floats(n, wild=True)
    case(f"cumsum#{n}", [("f", x)], "f", np.cumsum(x))
    case(f"maximum_accumulate#{n}", [("f", x)], "f", np.maximum.accumulate(x))
    case(f"minimum_accumulate#{n}", [("f", x)], "f", np.minimum.accumulate(x))
x = np.array([1.0, 3.0, np.nan, 9.0, 2.0])
case("maximum_accumulate#nan", [("f", x)], "f", np.maximum.accumulate(x))
case("minimum_accumulate#nan", [("f", x)], "f", np.minimum.accumulate(x))
for n in (10, 150, 700):
    x = floats(n, wild=True)
    for label, idx in (
        ("blocks", np.sort(rng.choice(n, 4, replace=False))),
        ("zero", [0]),
        ("repeat", [0, n // 2, n // 2, n - 1]),
        ("back", [n // 2, 1, n - 3]),
    ):
        case(f"add_reduceat#{label}{n}", [("f", x), ("i", idx)], "f", np.add.reduceat(x, idx))
        case(f"maximum_reduceat#{label}{n}", [("f", x), ("i", idx)], "f", np.maximum.reduceat(x, idx))

# element-wise
x = np.array([np.nan, np.inf, -np.inf, 0.0, -0.0, 1.5, -2.5e300])
case("nan_to_num#defaults", [("f", x)], "f", np.nan_to_num(x))
case("nan_to_num_with#custom", [("f", x), ("f", [-1.0]), ("f", [9.0]), ("f", [-9.0])], "f",
     np.nan_to_num(x, nan=-1.0, posinf=9.0, neginf=-9.0))
x = np.concatenate([floats(200) * 3.0, floats(100, wild=True) * 1e-3, [0.0, -0.0, 1.0, -1.0, 700.0, -700.0, 1e-300]])
case("exp#spread", [("f", x)], "~", np.exp(x))
case("expm1#spread", [("f", x)], "~", np.expm1(x))
pos = np.abs(x) + 1e-12
case("log#spread", [("f", pos)], "~", np.log(pos))
above = np.concatenate([np.abs(x), -rng.random(100) * 0.999])
case("log1p#spread", [("f", above)], "~", np.log1p(above))

# interpolation and statistics
for n in (2, 5, 40):
    xp = np.cumsum(rng.random(n) + 0.01)
    fp = floats(n)
    x = np.concatenate([rng.uniform(xp[0] - 1.0, xp[-1] + 1.0, 30), xp, [np.nan]])
    case(f"interp#{n}", [("f", x), ("f", xp), ("f", fp)], "f", np.interp(x, xp, fp))
case("interp#one", [("f", [0.0, 1.0, 2.0]), ("f", [1.0]), ("f", [5.0])], "f", np.interp([0.0, 1.0, 2.0], [1.0], [5.0]))
for n in (1, 2, 9, 10, 101):
    for label, x in (("plain", floats(n, wild=True)), ("ties", ties(n))):
        case(f"median_abs_deviation#{label}{n}", [("f", x), ("f", [1.0])], "f", stats.median_abs_deviation(x))
        case(f"median_abs_deviation#normal_{label}{n}", [("f", x), ("f", [0.67448975019608171])], "f",
             stats.median_abs_deviation(x, scale="normal"))
for n in (1, 6, 61):
    for label, x in (("plain", floats(n)), ("ties", ties(n))):
        for least in (1, 4):
            med = [np.median(x[: i + 1]) if i + 1 >= least else np.nan for i in range(n)]
            mad = [stats.median_abs_deviation(x[: i + 1]) if i + 1 >= least else np.nan for i in range(n)]
            case(f"expanding_median#{label}{n}_{least}", [("f", x), ("i", [least])], "f", med)
            case(f"expanding_mad#{label}{n}_{least}", [("f", x), ("i", [least])], "f", mad)
for n in (3, 30, 400):
    a = floats(n)
    b = 0.6 * a + floats(n)
    case(f"corrcoef#{n}", [("f", a), ("f", b)], "~", [np.corrcoef(a, b)[0, 1]])
    ta, tb = ties(n), ties(n) + ties(n)
    case(f"spearmanr#{n}", [("f", ta), ("f", tb)], "~", [stats.spearmanr(ta, tb).statistic])

# root finding: the functions are named in the tag and written out in each twin's test
ROOTS = {
    "cubic": (lambda v: v * v * v - v - 2.0, 1.0, 2.0),
    "square": (lambda v: v * v - 2.0, 0.0, 2.0),
    "line": (lambda v: 3.0 * v - 1.0, 0.0, 1.0),
    "falling": (lambda v: 0.5 - v * v * v, -1.0, 3.0),
    "endpoint": (lambda v: v - 1.0, 1.0, 4.0),
}
for label, (f, lo, hi) in ROOTS.items():
    case(f"bisect#{label}", [("f", [lo]), ("f", [hi])], "f", [optimize.bisect(f, lo, hi)])

# bits
for n in (1, 8, 9, 37):
    bits = rng.random(n) < 0.5
    packed = np.packbits(bits)
    case(f"packbits#{n}", [("b", bits)], "i", packed)
    case(f"unpackbits#{n}", [("i", packed)], "b", np.unpackbits(packed))
    case(f"unpackbits_n#{n}", [("i", packed), ("i", [n])], "b", np.unpackbits(packed, count=n))
raw = rng.integers(0, 2**63, 20, dtype=np.int64)
case("bitwise_count#u64", [("i", raw)], "i", np.bitwise_count(raw.astype(np.uint64)))

# matrices: values and indices row-major, each followed by its shape
m = floats(12).reshape(3, 4)
for axis in (0, 1):
    order = np.argsort(m, axis=axis, kind="stable")
    case(f"take_along_axis#sorted{axis}", [("f", m), ("i", m.shape), ("i", order), ("i", order.shape), ("i", [axis])],
         "f", np.take_along_axis(m, order, axis=axis))
pick0 = rng.integers(0, 3, (2, 4))
case("take_along_axis#pick0", [("f", m), ("i", m.shape), ("i", pick0), ("i", pick0.shape), ("i", [0])],
     "f", np.take_along_axis(m, pick0, axis=0))
pick1 = rng.integers(0, 4, (3, 2))
case("take_along_axis#pick1", [("f", m), ("i", m.shape), ("i", pick1), ("i", pick1.shape), ("i", [1])],
     "f", np.take_along_axis(m, pick1, axis=1))

# the second batch: constructors, masks, stacking, exact sums, quantiles, combinations, casts, bytes
for label, (start, stop, step) in {"up": (0.0, 1.0, 0.1), "down": (5.0, -2.0, -0.75), "none": (1.0, 1.0, 0.5), "odd": (0.3, 7.9, 0.37)}.items():
    case(f"arange_step#{label}", [("f", [start]), ("f", [stop]), ("f", [step])], "f", np.arange(start, stop, step))
for label, (start, stop, num) in {"unit": (0.0, 1.0, 11), "thirds": (-1.0, 2.0, 7), "one": (3.0, 9.0, 1), "two": (3.0, 9.0, 2), "wide": (1e-3, 1e3, 50)}.items():
    case(f"linspace#{label}", [("f", [start]), ("f", [stop]), ("i", [num])], "f", np.linspace(start, stop, num))
x = np.concatenate([floats(20, wild=True), [np.nan, np.inf, -np.inf, 0.0, -0.0]])
case("sign#mixed", [("f", x)], "f", np.sign(x))
case("isfinite#mixed", [("f", x)], "b", np.isfinite(x))
case("isnan#mixed", [("f", x)], "b", np.isnan(x))
case("isinf#mixed", [("f", x)], "b", np.isinf(x))
case("abs#mixed", [("f", x)], "f", np.abs(x))
case("square#mixed", [("f", x)], "f", np.square(x))
case("sqrt#mixed", [("f", np.abs(x))], "f", np.sqrt(np.abs(x)))
y = np.concatenate([floats(20), [1.0, np.nan, 2.0, -0.0, 0.0]])
for name, f in (("maximum", np.maximum), ("minimum", np.minimum)):
    case(f"{name}#arrays", [("f", x), ("f", y)], "f", f(x, y))
    case(f"{name}#scalar", [("f", x), ("f", [0.0])], "f", f(x, 0.0))
mask = rng.random(len(x)) < 0.4
case("compress#mixed", [("b", mask), ("f", x)], "f", x[mask])
put = x.copy(); put[mask] = -7.5
case("putmask#scalar", [("f", x), ("b", mask), ("f", [-7.5])], "f", put)
put = x.copy(); np.putmask(put, mask, y)
case("putmask#array", [("f", x), ("b", mask), ("f", y)], "f", put)
vals = floats(int(mask.sum()))
put = x.copy(); put[mask] = vals
case("place#mixed", [("f", x), ("b", mask), ("f", vals)], "f", put)
case("count_nonzero#mixed", [("f", x)], "i", [np.count_nonzero(x)])
case("append#scalar", [("f", y), ("f", [4.5])], "f", np.append(y, 4.5))
case("append#array", [("f", y), ("f", x)], "f", np.append(y, x))
parts = [floats(6), floats(6), floats(6)]
for axis in (0, 1):
    case(f"stack#{axis}", [("f", p) for p in parts] + [("i", [axis])], "f", np.stack(parts, axis))
case("column_stack#three", [("f", p) for p in parts], "f", np.column_stack(parts))
import itertools, math, statistics
for n in (1, 5, 40, 400):
    base = floats(n, wild=True)
    cancelling = np.concatenate([base, -base[::-1] * (1.0 + 1e-16), [1e-30, 1e100, 1.0, -1e100]])
    rng.shuffle(cancelling)
    for label, v in (("plain", base), ("cancelling", cancelling)):
        case(f"fsum#{label}{n}", [("f", v)], "f", [math.fsum(v.tolist())])
        case(f"fmean#{label}{n}", [("f", v)], "f", [statistics.fmean(v.tolist())])
case("fsum#empty", [("f", [])], "f", [math.fsum([])])
case("fsum#halfway", [("f", [1e16, 1.0, 1e-16])], "f", [math.fsum([1e16, 1.0, 1e-16])])
for n in (2, 3, 9, 50):
    v = floats(n, wild=True)
    for groups in (2, 4, 10, 100):
        case(f"quantiles#{n}_{groups}", [("f", v), ("i", [groups])], "f", statistics.quantiles(v.tolist(), n=groups))
for n, k in ((5, 3), (4, 4), (4, 0), (3, 5), (6, 2), (7, 1)):
    v = floats(n)
    case(f"combinations#{n}_{k}", [("f", v), ("i", [k])], "f", np.array(list(itertools.combinations(v.tolist(), k))).ravel())
v = np.concatenate([floats(30, wild=True), floats(10) * 100.0, [0.0, -0.0, 0.5, -0.5, 1.5, -1.5, 255.0]])
case("astype#float32", [("f", v)], "f", v.astype(np.float32).astype(np.float64))
whole = v[np.abs(v) < 1e9]
case("astype#int64", [("f", whole)], "i", whole.astype(np.int64))
case("astype#int32", [("f", whole)], "i", whole.astype(np.int32))
ints = rng.integers(-2**40, 2**40, 20)
case("astype#int_to_float", [("i", ints)], "f", ints.astype(np.float64))
case("astype#int_to_uint8", [("i", ints)], "i", ints.astype(np.uint8))
case("astype#to_bool", [("f", v)], "b", v.astype(bool))
case("tobytes#float64", [("f", v)], "i", np.frombuffer(v.tobytes(), dtype=np.uint8))
case("tobytes#float32", [("f", v)], "i", np.frombuffer(v.astype(np.float32).tobytes(), dtype=np.uint8))
case("tobytes#int64", [("i", ints)], "i", np.frombuffer(ints.astype(np.int64).tobytes(), dtype=np.uint8))
case("tobytes#uint8", [("i", ints)], "i", np.frombuffer(ints.astype(np.uint8).tobytes(), dtype=np.uint8))
m = floats(35, wild=True).reshape(5, 7)
m[2, 3] = np.nan
for axis in (0, 1):
    idx = [0, 2, 2, 4] if axis == 0 else [1, 0, 5, 6]
    shape = [("f", m), ("i", m.shape)]
    case(f"maximum_accumulate_axis#{axis}", shape + [("i", [axis])], "f", np.maximum.accumulate(m, axis=axis))
    case(f"minimum_accumulate_axis#{axis}", shape + [("i", [axis])], "f", np.minimum.accumulate(m, axis=axis))
    case(f"add_reduceat_axis#{axis}", shape + [("i", idx), ("i", [axis])], "f", np.add.reduceat(m, idx, axis=axis))
    case(f"maximum_reduceat_axis#{axis}", shape + [("i", idx), ("i", [axis])], "f", np.maximum.reduceat(m, idx, axis=axis))

# NaN-skipping and seeded extremes, the one-pass drawdown, a roll on packed bits
for n in (1, 9, 200):
    v = floats(n, wild=True)
    vn = with_nans(v) if n > 1 else v
    case(f"nanmax#{n}", [("f", vn)], "f", [np.nanmax(vn)])
    case(f"nanmin#{n}", [("f", vn)], "f", [np.nanmin(vn)])
    for seed in (-np.inf, 0.0, 1e9):
        case(f"max_initial#{n}_{seed}", [("f", v), ("f", [seed])], "f", [np.max(v, initial=seed)])
        case(f"min_initial#{n}_{seed}", [("f", v), ("f", [-seed])], "f", [np.min(v, initial=-seed)])
case("max_initial#empty", [("f", []), ("f", [-np.inf])], "f", [np.max(np.array([]), initial=-np.inf)])
case("min_initial#empty", [("f", []), ("f", [np.inf])], "f", [np.min(np.array([]), initial=np.inf)])
for n in (1, 2, 50, 3000):
    steps = floats(n) * 0.02
    path = np.cumsum(steps)
    depth = np.maximum.accumulate(path) - path
    for limit in (0.0, 0.05):
        case(f"drawdown#{n}_{limit}", [("f", steps), ("f", [limit])], "f", [depth.max(), path[-1], float((depth > limit).sum())])
steps = np.array([0.1, -0.2, np.nan, 0.3])
path = np.cumsum(steps)
depth = np.maximum.accumulate(path) - path
case("drawdown#nan", [("f", steps), ("f", [0.0])], "f", [depth.max(), path[-1], float((depth > 0.0).sum())])
for n in (1, 63, 64, 65, 200, 5142):
    flags = rng.random(n) < 0.5
    for start in sorted({0, 7, 64, 100, n} & set(range(n + 1))):
        for shift in (0, 1, 63, 64, 65, -3, 3 * n + 5):
            rolled = np.concatenate([np.zeros(start, dtype=bool), np.roll(flags[start:], shift)])
            case(f"roll_bits#{n}_{start}_{shift}", [("b", flags), ("i", [start]), ("i", [shift])], "b", rolled)

# a drawdown with the path's start included
for n in (0, 1, 2, 50, 3000):
    steps = floats(n) * 0.02
    for start in (0.0, 1.0, -2.5):
        path = np.cumsum(np.concatenate(([start], steps)))
        depth = np.maximum.accumulate(path) - path
        for limit in (0.0, 0.05, -1.0):
            case(f"drawdown_from#{n}_{start}_{limit}", [("f", steps), ("f", [start]), ("f", [limit])], "f",
                 [depth.max(), path[-1], float((depth > limit).sum())])
steps = np.array([0.1, -0.2, np.nan, 0.3])
path = np.cumsum(np.concatenate(([0.0], steps)))
depth = np.maximum.accumulate(path) - path
case("drawdown_from#nan", [("f", steps), ("f", [0.0]), ("f", [0.0])], "f", [depth.max(), path[-1], float((depth > 0.0).sum())])

# non-negative least squares: matrix row-major, its shape, then b; x followed by the residual norm,
# held to a relative 1e-9 (kind t), the tolerance of a least-squares solve
for label, (rows, cols) in {"tall": (9, 4), "square": (6, 6), "wide": (4, 7), "thin": (12, 2)}.items():
    a = floats(rows * cols).reshape(rows, cols)
    b = floats(rows)
    solution, norm = optimize.nnls(a, b)
    lines.append(f"case nnls#{label}")
    lines.append(" ".join(["arg", "f"] + words("f", a)))
    lines.append(" ".join(["arg", "i"] + words("i", a.shape)))
    lines.append(" ".join(["arg", "f"] + words("f", b)))
    lines.append(" ".join(["out", "t"] + words("f", np.append(solution, norm))))
a = np.abs(floats(15)).reshape(5, 3)
exact = np.array([0.5, 0.0, 2.0])
solution, norm = optimize.nnls(a, a @ exact)
lines.append("case nnls#exact")
lines.append(" ".join(["arg", "f"] + words("f", a)))
lines.append(" ".join(["arg", "i"] + words("i", a.shape)))
lines.append(" ".join(["arg", "f"] + words("f", a @ exact)))
lines.append(" ".join(["out", "t"] + words("f", np.append(solution, norm))))

# bit order and rows of bytes
for order in ("big", "little"):
    for n in (1, 8, 9, 37, 64, 130):
        bits = rng.random(n) < 0.5
        packed = np.packbits(bits, bitorder=order)
        case(f"packbits_order#{order}_{n}", [("b", bits)], "i", packed)
        case(f"unpackbits_order#{order}_{n}", [("i", packed)], "b", np.unpackbits(packed, bitorder=order))
    for rows, cols in ((1, 1), (3, 2), (4, 8)):
        m = rng.integers(0, 256, (rows, cols), dtype=np.uint8)
        case(
            f"unpackbits_rows#{order}_{rows}x{cols}",
            [("i", m), ("i", m.shape)],
            "b",
            np.unpackbits(m, axis=1, bitorder=order),
        )
words64 = rng.integers(0, 2**63, 3, dtype=np.int64).astype(np.uint64)
case("unpackbits_order#little_words", [("i", words64.view(np.uint8))], "b", [(int(w) >> k) & 1 for w in words64 for k in range(64)])

# trailing windows
for n, windows in ((1, (1, 3)), (7, (1, 2, 7, 9)), (61, (5, 6, 40)), (300, (48,))):
    series = [("plain", floats(n)), ("ties", ties(n))]
    if n > 6:
        series.append(("nans", with_nans(floats(n), every=17)))
    for label, x in series:
        for window in windows:
            for least in sorted({1, (window + 1) // 2, window}):
                held = [x[max(0, i - window + 1) : i + 1] for i in range(n)]
                med = [np.median(h) if len(h) >= least else np.nan for h in held]
                mad = [stats.median_abs_deviation(h) if len(h) >= least else np.nan for h in held]
                args = [("f", x), ("i", [window]), ("i", [least])]
                case(f"rolling_median#{label}{n}_{window}_{least}", args, "f", med)
                case(f"rolling_mad#{label}{n}_{window}_{least}", args, "f", mad)

# NaN-skipping variance: the squared deviations summed pairwise over the whole length, each NaN as 0; NumPy warns of
# the degrees of freedom left where the result is NaN
import warnings
EDGES = {
    "empty": [],
    "allnan": [np.nan] * 5,
    "one": [3.5],
    "onekept": [np.nan, 2.0, np.nan],
    "two": [1.0, np.nan, 4.0],
    "zeros": [-0.0, -0.0, np.nan],
    "mixedzeros": [-0.0, 0.0, np.nan, -0.0],
    "inf": [np.inf, 1.0, np.nan],
    "infs": [np.inf, -np.inf],
    "neginf": [-np.inf, np.nan],
    "overflow": [1e308, -1e308, 1e308, np.nan],
    "tiny": [5e-324, -5e-324, np.nan, 0.0],
}
with np.errstate(all="ignore"), warnings.catch_warnings():
    warnings.simplefilter("ignore")
    for n in (1, 2, 7, 8, 9, 31, 127, 128, 129, 300, 1000, 10000):
        x = floats(n, wild=True)
        holes = np.where(rng.random(n) < 0.3, np.nan, x)
        series = [("holes", holes)] if n == 10000 else [("plain", x), ("every5", with_nans(x)), ("holes", holes)]
        for label, v in series:
            case(f"nanvar#{label}{n}", [("f", v)], "f", np.nanvar(v))
            case(f"nanstd_ddof#{label}{n}", [("f", v), ("i", [1])], "f", np.nanstd(v, ddof=1))
            if n < 10000:
                case(f"nanstd#{label}{n}", [("f", v)], "f", np.nanstd(v))
                case(f"nanvar_ddof#{label}{n}", [("f", v), ("i", [1])], "f", np.nanvar(v, ddof=1))
    for label, v in EDGES.items():
        v = np.array(v, dtype=float)
        case(f"nanvar#{label}", [("f", v)], "f", np.nanvar(v))
        case(f"nanstd#{label}", [("f", v)], "f", np.nanstd(v))
        for ddof in (1, 2):
            case(f"nanvar_ddof#{label}_{ddof}", [("f", v), ("i", [ddof])], "f", np.nanvar(v, ddof=ddof))
            case(f"nanstd_ddof#{label}_{ddof}", [("f", v), ("i", [ddof])], "f", np.nanstd(v, ddof=ddof))


# least squares through each twin's own SVD, held to a relative 1e-10 (kind l): a row-major and its shape, b
# row-major and its shape, then rcond for lstsq_rcond; out is the rank, x row-major, the residuals, the singular values
def lstsq_case(name, a, b, rcond=None):
    x, residuals, rank, s = np.linalg.lstsq(a, b, rcond=rcond)
    args = [("f", a), ("i", a.shape), ("f", b), ("i", b.shape)] + ([("f", [rcond])] if rcond is not None else [])
    case(name, args, "l", np.concatenate([[float(rank)], x.ravel(), residuals, s]))


for label, (rows, cols, rhs) in {"tall": (9, 4, 1), "tall_multi": (12, 3, 3), "square": (5, 5, 2), "wide": (3, 6, 2)}.items():
    lstsq_case(f"lstsq#{label}", floats(rows * cols).reshape(rows, cols), floats(rows * rhs).reshape(rows, rhs))
a = rng.integers(-4, 5, (8, 4)).astype(float)
a[:, 3] = a[:, 0] + a[:, 1]
lstsq_case("lstsq#deficient", a, floats(16).reshape(8, 2))
a = rng.integers(-4, 5, (4, 7)).astype(float)
a[3] = a[0] - a[2]
lstsq_case("lstsq#deficient_wide", a, floats(8).reshape(4, 2))
lstsq_case("lstsq#zero", np.zeros((3, 2)), np.ones((3, 2)))
lstsq_case("lstsq#rows0", np.zeros((0, 3)), np.zeros((0, 2)))
lstsq_case("lstsq#cols0", np.zeros((3, 0)), floats(6).reshape(3, 2))
a = floats(28).reshape(7, 4)
a[:, 3] = a[:, 0] + 1e-9 * floats(7)
lstsq_case("lstsq_rcond#near", a, floats(14).reshape(7, 2), 1e-6)
a = np.array([[1.0, 0.0], [0.0, 0.5], [0.0, 0.0]])
b = np.array([[1.0], [1.0], [1.0]])
for label, rcond in {"at": 0.5, "below": 0.4999, "one": 1.0, "above": 2.0}.items():
    lstsq_case(f"lstsq_rcond#{label}", a, b, rcond)
a = np.array([[1.0, 0.0], [0.0, 1e-20], [0.0, 0.0]])
for label, rcond in {"tiny_zero": 0.0, "tiny_negative": -1.0, "tiny_kept": 1e-30}.items():
    lstsq_case(f"lstsq_rcond#{label}", a, b, rcond)
# more rows than columns: the twins' QR-first path, then a square solve by Jacobi (at most 8 columns) or gelsd
for label, (rows, cols, rhs) in {"qr_tall": (40, 3, 2), "qr_one_column": (25, 1, 2), "qr_many_rhs": (15, 2, 5),
                                 "qr_near_square": (9, 8, 2), "qr_wide_triangle": (40, 12, 2)}.items():
    lstsq_case(f"lstsq#{label}", floats(rows * cols).reshape(rows, cols), floats(rows * rhs).reshape(rows, rhs))
lstsq_case("lstsq#qr_no_rhs", floats(18).reshape(6, 3), np.zeros((6, 0)))
a = rng.integers(-4, 5, (30, 5)).astype(float)
a[:, 4] = a[:, 1] - a[:, 2]
lstsq_case("lstsq#qr_deficient", a, floats(60).reshape(30, 2))
a = rng.integers(-4, 5, (36, 12)).astype(float)
a[:, 11] = a[:, 0] + a[:, 5]
lstsq_case("lstsq#qr_deficient_wide_triangle", a, floats(72).reshape(36, 2))
a = floats(24 * 4).reshape(24, 4)
a[:, 3] = a[:, 0] + 1e-9 * floats(24)
lstsq_case("lstsq_rcond#qr_near", a, floats(48).reshape(24, 2), 1e-6)
# singular values exactly 2, 1 and 2e-12 (one nonzero a column, so every QR is exact), so rcond can sit exactly at
# the smallest
a = np.zeros((12, 3))
a[0, 0], a[4, 1], a[8, 2] = 2.0, 1.0, 2e-12
for label, rcond in {"qr_at": 1e-12, "qr_below": 0.999e-12}.items():
    lstsq_case(f"lstsq_rcond#{label}", a, floats(24).reshape(12, 2), rcond)
# square and wide solves past the twins' Jacobi limit: gelsd in Scala, the two-stage SVD in Rust
lstsq_case("lstsq#square_large", floats(144).reshape(12, 12), floats(24).reshape(12, 2))
lstsq_case("lstsq#near_square_large", floats(140).reshape(14, 10), floats(28).reshape(14, 2))
lstsq_case("lstsq#wide_large", floats(10 * 14).reshape(10, 14), floats(20).reshape(10, 2))
lstsq_case("lstsq#wide_no_rhs", floats(12).reshape(3, 4), np.zeros((3, 0)))
# the two-stage SVD on more columns: rank-deficient square, tall and wide systems, tall ones bidiagonalised whole
# (fewer than 1.6 times as many rows as columns) and after the QR, a wide one, graded columns, extreme magnitudes
a = floats(32 * 32).reshape(32, 32)
a[:, 28:] = a[:, :4]
lstsq_case("lstsq#bidiagonal_square_deficient", a, floats(64).reshape(32, 2))
a = floats(44 * 36).reshape(44, 36)
a[:, 33:] = a[:, 5:8]
lstsq_case("lstsq#bidiagonal_tall_deficient", a, floats(88).reshape(44, 2))
a = floats(20 * 48).reshape(20, 48)
a[17:] = a[:3]
lstsq_case("lstsq#bidiagonal_wide_deficient", a, floats(40).reshape(20, 2))
lstsq_case("lstsq#bidiagonal_tall", floats(50 * 36).reshape(50, 36), floats(100).reshape(50, 2))
lstsq_case("lstsq#bidiagonal_tall_qr", floats(100 * 30).reshape(100, 30), floats(200).reshape(100, 2))
lstsq_case("lstsq#bidiagonal_wide", floats(28 * 41).reshape(28, 41), floats(56).reshape(28, 2))
lstsq_case("lstsq#bidiagonal_graded", floats(40 * 30).reshape(40, 30) * 10.0 ** np.linspace(-2, 2, 30),
           floats(80).reshape(40, 2))
lstsq_case("lstsq#bidiagonal_tiny", floats(33 * 33).reshape(33, 33) * 1e-300, floats(66).reshape(33, 2))
lstsq_case("lstsq#bidiagonal_huge", floats(36 * 29).reshape(36, 29) * 1e300, floats(72).reshape(36, 2))

# files NumPy wrote, for `load`
NPZ = OUT.parent / "reference.npz"
np.savez(
    NPZ,
    a=np.arange(5) * 0.5,
    m=np.arange(12, dtype=np.float64).reshape(3, 4) + 0.25,
    f=np.array([1.5, -2.25], dtype=np.float32),
    i=np.array([-3, 2**40], dtype=np.int64),
    small=np.array([-7, 7], dtype=np.int16),
    flags=np.array([True, False, True]),
    u=np.array([0, 255], dtype=np.uint8),
)
np.save(OUT.parent / "reference.npy", np.array([[1.0, -2.0], [3.5, 4.0]]))
np.savez_compressed(OUT.parent / "compressed.npz", a=np.zeros(64))

OUT.parent.mkdir(parents=True, exist_ok=True)
header = [
    f"# NumPy {np.__version__}, SciPy {sys.modules['scipy'].__version__}; written by py/gen_numpy_array_reference.py",
    "# case <function>#<tag> / arg <kind> <words> / out <kind> <words>; kinds f i b, and ~ for a few-ulp match",
]
OUT.write_text("\n".join(header + lines) + "\n", encoding="utf-8", newline="\n")
print(f"{OUT}: {sum(1 for line in lines if line.startswith('case '))} cases")
