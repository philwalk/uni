#!/usr/bin/env -S python3
"""Writes test-data/numpy-rng-parity/numpy-reference.txt: NumPy's own output for the
NumPy-named draws of uni's generator (integers, normal, permutation, choice, spawn keys).

Checked by rust/tests/numpy_rng_parity.rs and uni.data.NumPyRngNumpySuite. Each case is a
stream of 64-bit words; the first HEAD are recorded verbatim and all COUNT fold, a word at a
time, into the FNV-1a digest scala-reference.txt uses. Normal draws are snapped to a 2^-40 grid, as in scala-reference.txt.

Run from the repo root, only when the reference is meant to move.
"""
import math
import sys

import numpy as np

SEEDS = (0, 1, 42, 12345, 8589934592, 2**63 - 1)
COUNT = 20000
HEAD = 8
M64 = (1 << 64) - 1
RANGES = {
    "int_small": (26, 4000),
    "int_neg": (-5, 5),
    "int_coin": (0, 2),
    "int_one": (7, 8),
    "int_reject": (0, 2**31 + 1),
    "int_full32": (0, 2**32),
    "int_wide": (-(2**62), 2**62 + 3),
    "int_max": (-(2**63), 2**63 - 1),
}
KEYS = {"key_0": 0, "key_7": 7, "key_wide": 2**40 + 9}


def quantize(v):
    return math.floor(v * 1099511627776.0 + 0.5) & M64


def bits(v):
    return int(np.float64(v).view(np.uint64))


def words(case, rng):
    if case in RANGES:
        low, high = RANGES[case]
        return [int(rng.integers(low, high)) & M64 for _ in range(COUNT)]
    if case == "int_array":
        return [int(v) for _ in range(COUNT // 50) for v in rng.integers(52, 3000, 50)]
    if case == "int_mixed":
        out = []
        for i in range(COUNT):
            if i % 3 == 0:
                out.append(int(rng.integers(0, 10)))
            elif i % 3 == 1:
                out.append(bits(rng.random()))
            else:
                out.append(int(rng.integers(-1000, 1000)) & M64)
        return out
    if case == "normal":
        return [quantize(float(rng.normal(3.0, 0.25))) for _ in range(COUNT)]
    if case == "normal_array":
        return [quantize(float(v)) for _ in range(COUNT // 50) for v in rng.normal(-1.5, 2.0, 50)]
    if case == "randn_array":
        return [quantize(float(v)) for _ in range(COUNT // 50) for v in rng.standard_normal(50)]
    if case in ("permutation", "shuffle"):
        out = []
        k = 0
        while len(out) < COUNT:
            if case == "permutation":
                out.extend(int(v) for v in rng.permutation(1 + k % 99))
            else:
                items = np.arange(100, 100 + 1 + k % 99)
                rng.shuffle(items)
                out.extend(int(v) for v in items)
            k += 1
        return out[:COUNT]
    if case == "random_array":
        return [bits(v) for _ in range(COUNT // 50) for v in rng.random(50)]
    if case == "spawn":
        children = rng.spawn(3)
        grand = children[1].spawn(2)
        second = rng.spawn(2)
        out = []
        for g in (children[0], children[2], grand[1], second[0], second[1]):
            out.extend(int(v) for v in g.bit_generator.random_raw(COUNT // 5))
        return out
    if case == "choice":
        items = np.arange(1000, 1100)
        return [int(rng.choice(items)) for _ in range(COUNT)]
    raise ValueError(case)


def fnv(ws):
    h = 0xCBF29CE484222325
    for w in ws:
        h = ((h ^ w) * 0x100000001B3) & M64
    return h


def main():
    cases = list(RANGES) + [
        "int_array", "int_mixed", "normal", "normal_array", "randn_array",
        "permutation", "shuffle", "choice", "random_array", "spawn",
    ]
    lines = [
        f"# NumPy {np.__version__} reference for the NumPy-named draws of NumPyRng / NumPyRNG.",
        "# Regenerate with: py/gen_numpy_rng_reference.py",
        "#   <seed> <case> head <index> <hex>   -- the first words, in order",
        "#   <seed> <case> fnv  <count> <hex>   -- FNV-1a over that many words",
        "# key_* cases are raw 64-bit draws of SeedSequence(seed, spawn_key=(key,)).",
    ]
    for seed in SEEDS:
        streams = [(c, words(c, np.random.default_rng(seed))) for c in cases]
        for name, key in KEYS.items():
            child = np.random.SeedSequence(seed, spawn_key=(key,))
            raw = np.random.default_rng(child).bit_generator.random_raw(COUNT)
            streams.append((name, [int(v) for v in raw]))
        for case, ws in streams:
            for i, w in enumerate(ws[:HEAD]):
                lines.append(f"{seed} {case} head {i} {w:016x}")
            lines.append(f"{seed} {case} fnv {len(ws)} {fnv(ws):016x}")
    with open("test-data/numpy-rng-parity/numpy-reference.txt", "w", newline="\n") as out:
        out.write("\n".join(lines) + "\n")
    sys.stdout.write(f"{len(lines)} lines\n")


main()
