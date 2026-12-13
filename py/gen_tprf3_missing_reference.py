#!/usr/bin/env -S python3
"""Writes test-data/tprf3-parity/missing_{X,y,Z}.csv and python-missing-reference.txt: a panel whose
predictors begin at different rows and carry holes, with the results py/tprf3.py gives on it for every
procedure. Run from the repository root; the Scala suite Tprf3MissingSuite reads the files.
"""
import sys
import warnings
from pathlib import Path

import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parent))
from tprf3 import estimate3prf  # noqa: E402

OUT = Path("test-data/tprf3-parity")
T, N, L = 120, 14, 2
STARTS = [0, 0, 0, 0, 20, 20, 20, 45, 45, 45, 70, 70, 112, 0]

CASES = [
    ("isfull",       dict(procedure="IS Full"), "Z"),
    ("isfull-auto2", dict(procedure="IS Full"), 2),
    ("isfull-pls1",  dict(procedure="IS Full", pls=True), 1),
    ("oosrec",       dict(procedure="OOS Recursive", mintrain=(60, 0)), "Z"),
    ("oosrec-gap5",  dict(procedure="OOS Recursive", mintrain=(60, 5)), "Z"),
    ("oosrec-auto2", dict(procedure="OOS Recursive", mintrain=(60, 3)), 2),
    ("oosrec-pls1",  dict(procedure="OOS Recursive", mintrain=(60, 3), pls=True), 1),
    ("ooscv01",      dict(procedure="OOS Cross Val", window=(0, 1)), "Z"),
    ("ooscv25",      dict(procedure="OOS Cross Val", window=(2, 5)), "Z"),
    ("roll",         dict(procedure="OOS Rolling", rollwin=(40, 20, 0)), "Z"),
    ("roll-gap4",    dict(procedure="OOS Rolling", rollwin=(40, 20, 4)), "Z"),
    ("roll-auto1",   dict(procedure="OOS Rolling", rollwin=(40, 15, 2)), 1),
    ("const-oosrec",      dict(procedure="OOS Recursive", mintrain=(30, 3)), "Z"),
    ("const-oosrec-pls1", dict(procedure="OOS Recursive", mintrain=(30, 3), pls=True), 1),
]
# the `const-` cases hold this column at one value over these rows
CONST_COL, CONST_ROWS, CONST_VALUE = 3, 50, 2.0


def panel():
    rng = np.random.default_rng(20261213)
    f = rng.standard_normal((T, L))
    X = f @ rng.standard_normal((L, N)) + 0.8 * rng.standard_normal((T, N))
    y = f @ np.array([[0.7], [-0.4]]) + 0.5 * rng.standard_normal((T, 1))
    Z = f + 0.3 * rng.standard_normal((T, L))
    for j, s in enumerate(STARTS):
        X[:s, j] = np.nan
    X[rng.random((T, N)) < 0.03] = np.nan
    X[30:38, 1] = np.nan
    y[[17, 64, 101], 0] = np.nan
    Z[[9, 83], 0] = np.nan
    Z[52, 1] = np.nan
    return X, y, Z


def num(v):
    return "NaN" if np.isnan(v) else f"{v:.17e}"


def main():
    X, y, Z = panel()
    for name, m in (("X", X), ("y", y), ("Z", Z)):
        text = "".join(",".join(num(v) for v in row) + "\n" for row in m)
        (OUT / f"missing_{name}.csv").write_text(text, newline="\n")
    lines = ["# py/tprf3.py on the panel with missing values; regenerate with",
             "#   python3 py/gen_tprf3_missing_reference.py"]
    with warnings.catch_warnings():
        warnings.simplefilter("ignore")
        for tag, kw, z in CASES:
            Xc = X
            if tag.startswith("const-"):
                Xc = X.copy()
                Xc[:CONST_ROWS, CONST_COL] = CONST_VALUE
            fore, pt, _ = estimate3prf(y, Xc, Z if isinstance(z, str) else z, **kw)
            lines.append(f"{tag} r2 {num(pt.rsquare)}")
            lines.append(f"{tag} enc {num(pt.encnew)}")
            lines += [f"{tag} f{i} {num(fore[i, 0])}" for i in range(T)]
            roll = pt.rollfore if pt.rollfore.shape[0] == T else np.full((T, 1), np.nan)
            lines += [f"{tag} roll{i} {num(roll[i, 0])}" for i in range(T)]
            print(tag, "forecasts", int((~np.isnan(fore)).sum()), "r2", pt.rsquare, "max", np.nanmax(np.abs(fore)))
    (OUT / "python-missing-reference.txt").write_text("\n".join(lines) + "\n", newline="\n")


if __name__ == "__main__":
    main()
