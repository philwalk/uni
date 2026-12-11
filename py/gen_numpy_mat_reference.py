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

It also writes test-data/numpy-mat-parity/numpy-axis-reference.txt, the same statistics along one axis (`sum0` is
`np.sum(v, axis=0)`, `std1` is `np.std(v, axis=1)`). An axis result is a vector, so a row carries its length and the
FNV-1a digest of its values' bits (`fnv`, the same as `MatParityGen.fnv`):

    <stat><axis> <rows>x<cols> <view> <length> <copy fnv> <native fnv>

The axis rows have a file of their own because the readers of numpy-reference.txt reject any row but a statistic row.
`axis_model` below is NumPy's order for them (`npyiter_find_buffering_setup`, `reduce_loop` in `ufunc_object.c`,
`_var` in `_methods.py`); this script fails unless it reproduces both `copy` and `native` on every axis row.

Run from the repository root with NumPy 2.x; rerun only when values are meant to move.
"""
import struct
from pathlib import Path

import numpy as np

OUT = Path("test-data/numpy-mat-parity/numpy-reference.txt")
AXIS_OUT = Path("test-data/numpy-mat-parity/numpy-axis-reference.txt")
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


def pairwise_down(x):
    """NumPy's pairwise sum down each column of `x` (column j is output j's strip); NumPy is used only for
    element-wise additions, each one IEEE addition per output"""
    n = x.shape[0]
    if n < 8:
        res = np.full(x.shape[1], -0.0)
        for row in x:
            res = res + row
        return res
    if n <= 128:
        r = [x[j] for j in range(8)]  # eight running totals over blocks of eight
        i = 8
        while i < n - n % 8:
            r = [r[j] + x[i + j] for j in range(8)]
            i += 8
        res = ((r[0] + r[1]) + (r[2] + r[3])) + ((r[4] + r[5]) + (r[6] + r[7]))
        for row in x[i:]:
            res = res + row
        return res
    n2 = n // 2 - (n // 2) % 8
    return pairwise_down(x[:n2]) + pairwise_down(x[n2:])


def running_down(x):
    """a running total down each column of `x`, from 0.0"""
    acc = np.zeros(x.shape[1])
    for row in x:
        acc = acc + row
    return acc


def inner_axis(v):
    """the axis NumPy's iterator makes innermost when both lengths exceed 1: the smaller |stride|, axis 1 on a tie"""
    return 0 if abs(v.strides[0]) < abs(v.strides[1]) else 1


def axis_sum(v, axis):
    """np.sum(v, axis): one unbuffered strip per inner loop, so no strip is cut. Reducing along the inner axis (or
    with the kept axis of length 1, which coalesces away) gives 0.0 + a pairwise sum per output; reducing along the
    outer axis gives a running total per output, from 0.0, in index order."""
    n_red, n_keep = v.shape[axis], v.shape[1 - axis]
    if n_red == 0 or n_keep == 0:
        return np.zeros(n_keep)
    down = np.ascontiguousarray(v if axis == 0 else v.T)
    if n_red == 1:
        return 0.0 + down[0]
    if n_keep == 1 or inner_axis(v) == axis:
        return 0.0 + pairwise_down(down)
    return running_down(down)


def axis_model(v, axis):
    """sum, mean, var and std of `v` along `axis` as NumPy computes them: mean = sum / n; var sums, along the same
    axis, the squares of v - mean held in a contiguous temporary with v's inner axis innermost (K order), / n"""
    total = axis_sum(v, axis)
    n = v.shape[axis]
    centre = total / n
    squares = np.empty(v.shape) if min(v.shape) < 2 or inner_axis(v) == 1 else np.empty(v.shape[::-1]).T
    d = v - np.expand_dims(centre, axis)
    squares[...] = d * d
    var = axis_sum(squares, axis) / n
    return {"sum": total, "mean": centre, "var": var, "std": np.sqrt(var)}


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

rows, axis_rows = [], []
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
        for axis in (0, 1):
            native_model, copy_model = axis_model(v, axis), axis_model(copy, axis)
            for stat, f in STATS.items():
                native, copied = f(v, axis=axis), f(copy, axis=axis)
                for want, got in ((native, native_model[stat]), (copied, copy_model[stat])):
                    assert want.shape == got.shape and want.tobytes() == got.tobytes(), (stat, axis, r, c, name)
                axis_rows.append(f"{stat}{axis} {r}x{c} {name} {native.size} {fnv(copied):016x} {fnv(native):016x}")

title = f"# NumPy {np.__version__}, buffer {BUFFER}; written by py/gen_numpy_mat_reference.py"
corpus_line = f"corpus {N} {fnv(corpus[:EDGE]):016x} {fnv(corpus[-EDGE:]):016x}"
head = [title, "# <stat> <rows>x<cols> <view> <copy bits> <native bits>", corpus_line]
OUT.write_text("\n".join(head + rows) + "\n", encoding="utf-8", newline="\n")
axis_head = [title, "# <stat><axis> <rows>x<cols> <view> <length> <copy fnv> <native fnv>", corpus_line]
AXIS_OUT.write_text("\n".join(axis_head + axis_rows) + "\n", encoding="utf-8", newline="\n")
print(f"{len(rows)} rows; {sum(r.split()[3] != r.split()[4] for r in rows)} where a kept view differs from its copy")
print(f"{len(axis_rows)} axis rows; {sum(r.split()[4] != r.split()[5] for r in axis_rows)} where a kept view differs")
