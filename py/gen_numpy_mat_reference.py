#!/usr/bin/env -S python3
"""Writes test-data/numpy-mat-parity/numpy-reference.txt: NumPy's own sum, mean, var and std of a matrix and of
views of it, which both twins' `Mat` tests read.

The inputs are not carried: both twins rebuild the corpus from NumPy's generator (`corpus N HEAD TAIL` checks its
first and last 100000 values), cut a ROWSxCOLS matrix from its front and take the named view. Each row is

    <stat> <rows>x<cols> <view> <copy bits> <native bits>

`native` is NumPy's result on the view itself, which a `Mat` holding that view must give. `copy` is NumPy's result on
a contiguous copy of the view, which a `Mat` that copied the view out must give.

`model` below is the rule both twins implement, read from NumPy's iterator (`npyiter_find_buffering_setup` in
`nditer_constr.c`): this script fails unless it reproduces `native` on every row.

Run from the repository root with NumPy 2.x; rerun only when values are meant to move.
"""
import struct
from pathlib import Path

import numpy as np

OUT = Path("test-data/numpy-mat-parity/numpy-reference.txt")
SEED = 20261210
N = 4100 * 4100
EDGE = 100000
MASK = (1 << 64) - 1
BUFFER = np.getbufsize()

corpus = np.random.default_rng(SEED).uniform(99.0, 101.0, N)


def bits(v):
    return struct.pack(">d", float(v)).hex()


def fnv(xs):
    digest = 0xCBF29CE484222325
    for (w,) in struct.iter_unpack(">Q", np.asarray(xs, dtype=">f8").tobytes()):
        digest = ((digest ^ w) * 0x100000001B3) & MASK
    return digest


def memory_order(v):
    """the view with its length-1 axes dropped and the axis of the smaller stride innermost"""
    w = v.reshape([n for n in v.shape if n != 1] or [1])
    return w if w.ndim == 1 or abs(w.strides[1]) <= abs(w.strides[0]) else w.T


def model_sum(v):
    w = memory_order(v)
    flat = np.ascontiguousarray(w).ravel()
    if w.ndim == 1 or w.strides[1] * w.shape[1] == w.strides[0]:
        return 0.0 + np.sum(flat)  # one run: one pairwise sum
    strip = w.shape[1]
    if strip > BUFFER // 2:
        piece = strip  # one strip at a time
    else:
        piece = flat.size if flat.size <= BUFFER else strip * (BUFFER // strip)  # whole strips up to the buffer
    total = 0.0
    for i in range(0, flat.size, piece):
        total = total + np.sum(flat[i : i + piece])
    return total


def model(stat, v):
    total = model_sum(v)
    if stat == "sum":
        return total
    centre = total / v.size
    if stat == "mean":
        return centre
    d = np.ascontiguousarray(memory_order(v)).ravel() - centre
    var = (0.0 + np.sum(d * d)) / v.size
    return var if stat == "var" else np.sqrt(var)


VIEWS = {
    "full": lambda a: a,
    "T": lambda a: a.T,
    "rows1": lambda a: a[1:, :],
    "cols1": lambda a: a[:, 1:],
    "tail": lambda a: a[1:, 1:],
    "head": lambda a: a[:-1, :-1],
    "Trows1": lambda a: a.T[1:, :],
    "Tcols1": lambda a: a.T[:, 1:],
    "Ttail": lambda a: a.T[1:, 1:],
}
STATS = {"sum": np.sum, "mean": np.mean, "var": np.var, "std": np.std}
SHAPES = [(1, 1), (1, 9), (9, 1), (3, 5), (5, 3), (8, 16), (1, 127), (1, 128), (129, 1), (37, 53), (53, 37), (64, 64),
          (90, 91), (128, 129), (129, 128), (5, 2000), (2000, 5), (1, 70000), (70000, 1), (300, 700), (700, 300),
          (1000, 1000), (4100, 4100)]

rows = []
for r, c in SHAPES:
    a = corpus[: r * c].reshape(r, c).copy()
    for name, view in VIEWS.items():
        v = view(a)
        if v.size == 0:
            continue
        copy = np.ascontiguousarray(v)
        for stat, f in STATS.items():
            native = f(v)
            assert bits(model(stat, v)) == bits(native), (stat, r, c, name)
            rows.append(f"{stat} {r}x{c} {name} {bits(f(copy))} {bits(native)}")

head = [
    f"# NumPy {np.__version__}, buffer {BUFFER}; written by py/gen_numpy_mat_reference.py",
    "# <stat> <rows>x<cols> <view> <copy bits> <native bits>",
    f"corpus {N} {fnv(corpus[:EDGE]):016x} {fnv(corpus[-EDGE:]):016x}",
]
OUT.write_text("\n".join(head + rows) + "\n", encoding="utf-8", newline="\n")
print(f"{len(rows)} rows; {sum(r.split()[3] != r.split()[4] for r in rows)} where a kept view differs from its copy")
