#!/usr/bin/env -S python3
"""Writes test-data/tprf3-parity/missing_{X,y,Z}.csv and python-missing-reference.txt: a panel whose
predictors begin at different rows and carry holes, with the results py/tprf3.py gives on it for every
procedure. Run from the repository root; the Scala suite Tprf3MissingSuite reads the files.
It also writes python-refit-reference.txt: Recursive and Rolling with a refit interval, on the same panel
and on the complete panel T100N10L2, and fit3prf's model on fixed windows (every row predicted, and the
model's phi, beta and column std); Tprf3RefitSuite reads it.
With `-check-fast` it writes nothing and holds py/tprf3fast.py to py/tprf3.py on the same cases.
"""
import sys
import warnings
from pathlib import Path

import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parent))
from tprf3 import estimate3prf, fit3prf  # noqa: E402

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

# refit cases: the `t100-` ones run on the complete panel T100N10L2
REFIT_CASES = [
    ("rec-r5",              dict(procedure="OOS Recursive", mintrain=(60, 0), refit=5), "Z"),
    ("rec-gap5-r21",        dict(procedure="OOS Recursive", mintrain=(60, 5), refit=21), "Z"),
    ("rec-auto2-r5",        dict(procedure="OOS Recursive", mintrain=(60, 3), refit=5), 2),
    ("rec-pls1-r21",        dict(procedure="OOS Recursive", mintrain=(60, 3), pls=True, refit=21), 1),
    ("roll-r5",             dict(procedure="OOS Rolling", rollwin=(40, 20, 0), refit=5), "Z"),
    ("roll-gap4-r21",       dict(procedure="OOS Rolling", rollwin=(40, 20, 4), refit=21), "Z"),
    ("roll-auto1-r5",       dict(procedure="OOS Rolling", rollwin=(40, 15, 2), refit=5), 1),
    ("roll-pls1-r5",        dict(procedure="OOS Rolling", rollwin=(40, 15, 2), pls=True, refit=5), 1),
    ("const-rec-r5",        dict(procedure="OOS Recursive", mintrain=(30, 3), refit=5), "Z"),
    ("const-rec-pls1-r21",  dict(procedure="OOS Recursive", mintrain=(30, 3), pls=True, refit=21), 1),
    ("const-roll-auto1-r5", dict(procedure="OOS Rolling", rollwin=(25, 15, 0), refit=5), 1),
    ("t100-rec-r5",         dict(procedure="OOS Recursive", mintrain=(30, 0), refit=5), "Z"),
    ("t100-rec-auto1-r21",  dict(procedure="OOS Recursive", mintrain=(30, 2), refit=21), 1),
    ("t100-roll-gap2-r5",   dict(procedure="OOS Rolling", rollwin=(25, 15, 2), refit=5), "Z"),
    ("t100-roll-pls1-r21",  dict(procedure="OOS Rolling", rollwin=(25, 15, 0), pls=True, refit=21), 1),
]

# fit3prf cases: (tag, rows [a, b) of the window, proxies, pls, min_obs)
FIT_CASES = [
    ("fit-given",      (10, 90),  "Z", False, 10),
    ("fit-auto2",      (20, 110), 2,   False, 30),
    ("fit-pls1",       (0, 80),   1,   True,  40),
    ("const-fit",      (0, 50),   "Z", False, 10),
    ("t100-fit-auto1", (0, 70),   1,   False, 30),
]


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


def complete_panel():
    """T100N10L2, the complete panel the given-proxy parity fixture runs on."""
    def load(name):
        return np.loadtxt(OUT / f"T100N10L2_{name}.csv", delimiter=",", ndmin=2)
    return load("X"), load("y"), load("Z")


def case_data(tag, X, y, Z):
    """The (X, y, Z) a case's tag selects."""
    if tag.startswith("t100-"):
        return complete_panel()
    if tag.startswith("const-"):
        X = X.copy()
        X[:CONST_ROWS, CONST_COL] = CONST_VALUE
    return X, y, Z


def num(v):
    return "NaN" if np.isnan(v) else f"{v:.17e}"


def check_fast(X, y, Z):
    """Hold py/tprf3fast.py to py/tprf3.py on every case; returns the largest difference."""
    from tprf3fast import estimate3prf_fast
    worst = 0.0
    with warnings.catch_warnings():
        warnings.simplefilter("ignore")
        for tag, kw, z in CASES + REFIT_CASES:
            Xc, yc, Zc = case_data(tag, X, y, Z)
            zz = Zc if isinstance(z, str) else z
            ref, rp, _ = estimate3prf(yc, Xc, zz, **kw)
            for n_jobs in ((1, 4) if "refit" in kw else (1,)):
                got, gp, _ = estimate3prf_fast(yc, Xc, zz, n_jobs=n_jobs, **kw)
                pairs = [(ref, got), (np.array([rp.rsquare, rp.encnew]), np.array([gp.rsquare, gp.encnew]))]
                if rp.rollfore.shape == gp.rollfore.shape:
                    pairs.append((rp.rollfore, gp.rollfore))
                for a, b in pairs:
                    assert (np.isnan(a) == np.isnan(b)).all(), f"{tag}: missing values differ"
                    d = float(np.nanmax(np.abs(a - b) / np.maximum(1.0, np.abs(a)), initial=0.0))
                    assert d <= 1e-9, f"{tag}: difference {d}"
                    worst = max(worst, d)
    return worst


def refit_reference(X, y, Z):
    """The lines of python-refit-reference.txt."""
    lines = ["# py/tprf3.py with a refit interval, and fit3prf's model, on the panel with missing values",
             "# (`t100-`: the complete panel T100N10L2); regenerate with",
             "#   python3 py/gen_tprf3_missing_reference.py"]
    for tag, kw, z in REFIT_CASES:
        Xc, yc, Zc = case_data(tag, X, y, Z)
        fore, pt, _ = estimate3prf(yc, Xc, Zc if isinstance(z, str) else z, **kw)
        n = yc.shape[0]
        lines.append(f"{tag} r2 {num(pt.rsquare)}")
        lines.append(f"{tag} enc {num(pt.encnew)}")
        lines += [f"{tag} f{i} {num(fore[i, 0])}" for i in range(n)]
        lines += [f"{tag} roll{i} {num(pt.rollfore[i, 0])}" for i in range(n)]
        print(tag, "forecasts", int((~np.isnan(fore)).sum()), "r2", pt.rsquare)
    for tag, (a, b), z, pls, min_obs in FIT_CASES:
        Xc, yc, Zc = case_data(tag, X, y, Z)
        model = fit3prf(yc[a:b], Xc[a:b], Zc[a:b] if isinstance(z, str) else z, pls, min_obs)
        pred = model.predict_all(Xc)
        lines += [f"{tag} p{i} {num(pred[i, 0])}" for i in range(Xc.shape[0])]
        lines += [f"{tag} beta{j} {num(v)}" for j, v in enumerate(model.beta.ravel())]
        lines += [f"{tag} std{j} {num(v)}" for j, v in enumerate(model.col_std.ravel())]
        lines += [f"{tag} phi{i}_{k} {num(model.phi[i, k])}"
                  for i in range(model.phi.shape[0]) for k in range(model.phi.shape[1])]
        print(tag, "predictions", int((~np.isnan(pred)).sum()), "of", Xc.shape[0])
    return lines


def main():
    X, y, Z = panel()
    if sys.argv[1:] == ["-check-fast"]:
        print("tprf3fast agrees with tprf3 on", len(CASES) + len(REFIT_CASES), "cases; largest difference",
              check_fast(X, y, Z))
        return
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
        refit_lines = refit_reference(X, y, Z)
    (OUT / "python-missing-reference.txt").write_text("\n".join(lines) + "\n", newline="\n")
    (OUT / "python-refit-reference.txt").write_text("\n".join(refit_lines) + "\n", newline="\n")


if __name__ == "__main__":
    main()
