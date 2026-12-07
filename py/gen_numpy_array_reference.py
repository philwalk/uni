#!/usr/bin/env -S python3
"""Writes test-data/numpy-array-parity/numpy-reference.txt: NumPy's (and SciPy's) own output for
the functions of `uni::np` / `uni.data.np`, which both twins' tests read.

Each case is

    case <function>#<tag>
    arg <kind> <hex word>...     one line per argument, in call order
    out <kind> <hex word>...

Kinds: `f` IEEE-754 bits of a float64, `i` a signed 64-bit integer, `b` 0 or 1, and for a
result only `~`, a float64 the twins match to a few ulps and not to the bit (libm and BLAS
results). Every NaN is written as 7ff8000000000000.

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
    if kind in ("f", "~"):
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

OUT.parent.mkdir(parents=True, exist_ok=True)
header = [
    f"# NumPy {np.__version__}, SciPy {sys.modules['scipy'].__version__}; written by py/gen_numpy_array_reference.py",
    "# case <function>#<tag> / arg <kind> <words> / out <kind> <words>; kinds f i b, and ~ for a few-ulp match",
]
OUT.write_text("\n".join(header + lines) + "\n", encoding="utf-8", newline="\n")
print(f"{OUT}: {sum(1 for line in lines if line.startswith('case '))} cases")
