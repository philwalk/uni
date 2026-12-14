#!/usr/bin/env -S python3
"""Writes test-data/tprf3-parity/missing_{X,y,Z}.csv and python-missing-reference.txt: a panel whose
predictors begin at different rows and carry holes, with the results py/tprf3.py gives on it for every
procedure. Run from the repository root; the Scala suite Tprf3MissingSuite reads the files.
It also writes python-refit-reference.txt: Recursive and Rolling with a refit interval, on the same panel
and on the complete panel T100N10L2, and fit3prf's model on fixed windows (every row predicted, and the
model's phi, beta and column std); Tprf3RefitSuite reads it.
It also writes manyproxy_Z.csv and python-manyproxy-reference.txt: five and six proxies, given (the first
five or all six columns of manyproxy_Z.csv) and automatic, on the same panel and on the complete panel
T60N25L2; Tprf3ManyProxySuite reads them.
It also writes minobs_{X,y,Z}.csv, degenerate_{X,y}.csv and python-edge-reference.txt: one-proxy panels
whose missing and repeated values put the pass-1, pass-2 and pass-3 floors and every way a predictor is
left out of a window (no values, one value, equal values) in known windows, which it asserts are hit;
Tprf3EdgeSuite reads them.
With `-check-fast` it writes nothing and holds py/tprf3fast.py to py/tprf3.py on the same cases.
"""
import sys
import warnings
from pathlib import Path

import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parent))
from tprf3 import _nanstd_cols, _t3prf_fit, estimate3prf, fit3prf  # noqa: E402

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

# many-proxy cases: "Z5" and "Z6" are the first five and all six columns of manyproxy_Z.csv; the `t60-`
# ones run on T60N25L2, whose 25 predictors keep pass 2 well conditioned with six automatic proxies (on
# T100N10L2 its design's condition number reaches 1.6e7, and normal equations part from lstsq near 1e-4)
MANY_CASES = [
    ("isfull-z5",         dict(procedure="IS Full"), "Z5"),
    ("isfull-z6",         dict(procedure="IS Full"), "Z6"),
    ("isfull-auto5",      dict(procedure="IS Full"), 5),
    ("isfull-auto6",      dict(procedure="IS Full"), 6),
    ("isfull-pls5",       dict(procedure="IS Full", pls=True), 5),
    ("oosrec-z5",         dict(procedure="OOS Recursive", mintrain=(60, 0)), "Z5"),
    ("oosrec-z6-gap3",    dict(procedure="OOS Recursive", mintrain=(60, 3)), "Z6"),
    ("oosrec-auto5",      dict(procedure="OOS Recursive", mintrain=(60, 3)), 5),
    ("oosrec-auto6",      dict(procedure="OOS Recursive", mintrain=(60, 0)), 6),
    ("oosrec-pls6",       dict(procedure="OOS Recursive", mintrain=(60, 3), pls=True), 6),
    ("oosrec-auto6-r5",   dict(procedure="OOS Recursive", mintrain=(60, 3), refit=5), 6),
    ("ooscv-z6",          dict(procedure="OOS Cross Val", window=(2, 5)), "Z6"),
    ("roll-z5",           dict(procedure="OOS Rolling", rollwin=(40, 20, 0)), "Z5"),
    ("roll-auto5",        dict(procedure="OOS Rolling", rollwin=(40, 15, 2)), 5),
    ("t60-isfull-auto6",  dict(procedure="IS Full"), 6),
    ("t60-rec-auto5",     dict(procedure="OOS Recursive", mintrain=(30, 0)), 5),
]

# many-proxy fit3prf cases: (tag, rows [a, b) of the window, proxies, pls, min_obs)
MANY_FIT_CASES = [
    ("fit-z6",    (10, 100), "Z6", False, 10),
    ("fit-auto5", (20, 110), 5,    False, 30),
    ("fit-pls6",  (0, 90),   6,    True,  40),
]

# fit3prf cases: (tag, rows [a, b) of the window, proxies, pls, min_obs)
FIT_CASES = [
    ("fit-given",      (10, 90),  "Z", False, 10),
    ("fit-auto2",      (20, 110), 2,   False, 30),
    ("fit-pls1",       (0, 80),   1,   True,  40),
    ("const-fit",      (0, 50),   "Z", False, 10),
    ("t100-fit-auto1", (0, 70),   1,   False, 30),
]

# edge cases: (tag, panel, options, proxies); 1 is the target as its own proxy, "Z" minobs_Z.csv
EDGE_CASES = [
    ("minobs-auto1",     "minobs",     dict(procedure="OOS Recursive", mintrain=(10, 0)), 1),
    ("minobs-given",     "minobs",     dict(procedure="OOS Recursive", mintrain=(10, 0)), "Z"),
    ("minobs-given-mt6", "minobs",     dict(procedure="OOS Recursive", mintrain=(6, 0)), "Z"),
    ("minobs-pls1",      "minobs",     dict(procedure="OOS Recursive", mintrain=(10, 0), pls=True), 1),
    ("degen-rec",        "degenerate", dict(procedure="OOS Recursive", mintrain=(20, 2)), 1),
    ("degen-roll",       "degenerate", dict(procedure="OOS Rolling", rollwin=(16, 12, 2)), 1),
]

# minobs panel (40 x 6): the rows each predictor is missing over, and the target's missing row. Window t
# of mintrain (10, 0) is rows [0, t-1): columns 0-2 hold 9 rows in window 15 and 10 in window 16, where
# only row 14 holds all three; column 3 reaches 10 rows in window 26, column 5 in window 36 with the given
# proxy and in 37 with the target; forecast row 16 holds three usable predictors, row 20 two, row 22 one
MINOBS_HOLES = {0: range(0, 5), 1: [*range(5, 10), 22], 2: [4, *range(10, 14), 20, 22],
                3: range(0, 15), 4: range(0, 20), 5: range(0, 25)}
MINOBS_Y_HOLE = 30

# degenerate panel (60 x 6): column 3 missing over rows 0-29, column 4 holding one value (row 3) before
# row 28, column 5 equal to 0.1 over rows 0-24 and to 0.7 over rows 35-53 (equal values whose computed
# std is not zero), and one hole in each of columns 0-2, so that every window holds a missing value
DEGEN_HOLES = {0: [41], 1: [47], 2: [52], 3: range(0, 30), 4: [*range(0, 3), *range(4, 28)]}
DEGEN_CONST_COL, DEGEN_CONST = 5, ((range(0, 25), 0.1), (range(35, 54), 0.7))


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


def many_proxies(Z):
    """manyproxy_Z.csv: the panel's two proxies and four more, each a mix of the panel's factors
    (its first draw, made again) and noise from a second stream, with a few missing values."""
    f = np.random.default_rng(20261213).standard_normal((T, L))
    rng = np.random.default_rng(20261214)
    extra = f @ rng.standard_normal((L, 4)) + 0.7 * rng.standard_normal((T, 4))
    extra[rng.random((T, 4)) < 0.02] = np.nan
    return np.hstack([Z, extra])


def one_factor_panel(seed, rows, cols):
    """A one-factor panel without missing values: (X, y, Z), Z the factor with noise."""
    rng = np.random.default_rng(seed)
    f = rng.standard_normal((rows, 1))
    X = f @ rng.standard_normal((1, cols)) + 0.8 * rng.standard_normal((rows, cols))
    y = 0.7 * f + 0.5 * rng.standard_normal((rows, 1))
    Z = f + 0.3 * rng.standard_normal((rows, 1))
    return X, y, Z


def edge_panels():
    """The edge panels by name, as (X, y, Z): minobs with MINOBS_HOLES, degenerate (Z None) with
    DEGEN_HOLES and DEGEN_CONST."""
    X, y, Z = one_factor_panel(20261215, 40, 6)
    for j, rows in MINOBS_HOLES.items():
        X[list(rows), j] = np.nan
    y[MINOBS_Y_HOLE, 0] = np.nan
    D, yd, _ = one_factor_panel(20261216, 60, 6)
    for j, rows in DEGEN_HOLES.items():
        D[list(rows), j] = np.nan
    for rows, v in DEGEN_CONST:
        D[list(rows), DEGEN_CONST_COL] = v
    return {"minobs": (X, y, Z), "degenerate": (D, yd, None)}


def oos_windows(kw, T, autoproxy):
    """(t, the rows of t's training window, its pass-1 minimum) for each forecast row of a Recursive or
    Rolling case, as estimate3prf takes them."""
    if kw["procedure"] == "OOS Recursive":
        mt, gap = kw["mintrain"]
        first, lo, size = mt + 1 + gap, None, mt
    else:
        win, size, gap = kw["rollwin"]
        first, lo = win + 1 + gap, win
    return [(t, np.arange(0 if lo is None else max(t - lo - gap, 0), t - 1 - gap), size if autoproxy else 10)
            for t in range(first, T)]


def window_info(y, X, z, pls, min_obs, x_t):
    """One window's fit with one proxy as fit3prf makes it (z 1: the target; else the given proxy
    column): per predictor its values, its pass-1 rows, whether its values are all equal and whether it
    has a loading; the pass-3 rows; and how many predictors forecast row x_t can use."""
    proxy = y if isinstance(z, int) else z
    sd = _nanstd_cols(X)
    yhat, Phi, _, _ = _t3prf_fit(y, X / sd, proxy, pls, min_obs)
    present = ~np.isnan(X)
    with warnings.catch_warnings():
        warnings.simplefilter("ignore", RuntimeWarning)
        equal = np.nanmax(X, axis=0) == np.nanmin(X, axis=0)
    loaded = ~np.isnan(Phi[:, 0])
    return dict(
        values=present.sum(axis=0),
        pass1=(present & ~np.isnan(proxy).any(axis=1)[:, None]).sum(axis=0),
        equal=equal & (present.sum(axis=0) >= 2),
        loaded=loaded,
        pass3=int((~np.isnan(yhat.ravel()) & ~np.isnan(y.ravel())).sum()),
        usable=int((~np.isnan(x_t / sd.ravel()) & loaded).sum()),
    )


def check_edges(tag, kw, z, X, y, Z, fore):
    """Asserts that edge case `tag` hits the edges its panel was built for; returns what it counted."""
    auto = isinstance(z, int)
    pls = kw.get("pls", False)
    wins = oos_windows(kw, X.shape[0], auto)
    info = {t: window_info(y[ts], X[ts], z if auto else Z[ts], pls, m, X[t]) for t, ts, m in wins}

    def where(pred):
        return {t for t, w in info.items() if pred(w)}

    if tag.startswith("minobs-"):
        floor = 2 if pls else 3                     # pass-2 floor: L + 1 with pls, L + 2 without
        reach = {0: 16, 1: 16, 2: 16, 3: 26, 5: 37 if auto else 36}
        for j, t in reach.items():
            assert info[t - 1]["pass1"][j] == 9 and not info[t - 1]["loaded"][j], (tag, j)
            assert info[t]["pass1"][j] == 10 and info[t]["loaded"][j], (tag, j)
        short, enough = (22, 20) if pls else (20, 16)
        assert info[short]["usable"] == floor - 1 and np.isnan(fore[short, 0]), tag
        assert info[enough]["usable"] == floor and not np.isnan(fore[enough, 0]), tag
        one_row = where(lambda w: w["pass3"] == 1)
        if not pls:
            assert one_row == {16} and not np.isnan(fore[16, 0]), tag
        if kw["mintrain"][0] != 10:
            # the given-proxy minimum stays 10: one of mintrain's size would load column 3 in window
            # 23 and change its forecast
            ts = np.arange(0, 22)
            model = fit3prf(y[ts], X[ts], Z[ts], False, kw["mintrain"][0])
            assert not info[23]["loaded"][3] and not np.isnan(model.phi[3, 0]), tag
            assert model.predict(X[23]) != fore[23, 0] and np.isnan(fore[:16, 0]).all(), tag
        return dict(reach=reach, no_forecast=(short, floor - 1), forecast=(enough, floor),
                    pass3_one_row=sorted(one_row))

    rec = kw["procedure"] == "OOS Recursive"
    first, last = min(info), max(info) + 1
    expect = dict(
        none3=set(range(first, 34)), one3={34},
        none4=set() if rec else set(range(22, 32)),
        one4=set(range(23, 32)) if rec else {19, 20, 21, 32},
        equal5=set(range(23, 29)) if rec else {*range(19, 29), *range(53, 58)},
    )
    assert where(lambda w: w["values"][3] == 0) == expect["none3"], tag
    assert where(lambda w: w["values"][3] == 1) == expect["one3"], tag
    assert where(lambda w: w["values"][4] == 0) == expect["none4"], tag
    assert where(lambda w: w["values"][4] == 1) == expect["one4"], tag
    assert where(lambda w: w["equal"][5]) == expect["equal5"], tag
    loads = {3: range(53 if rec else 45, last), 4: range(50 if rec else 43, last)}
    for j in range(X.shape[1]):
        want = set(loads.get(j, range(first, last))) - (expect["equal5"] if j == 5 else set())
        assert where(lambda w: w["loaded"][j]) == want, (tag, j)
    minimum, reach3 = (20, 53) if rec else (12, 45)
    assert info[reach3 - 1]["pass1"][3] == minimum - 1 and info[reach3]["pass1"][3] == minimum, tag
    spread = [np.nanstd(X[ts, 5], ddof=1) for t, ts, _ in wins if t in expect["equal5"]]
    assert all(s != 0 for s in spread), tag
    # the forecast row of every window that leaves column 5 out holds a value of it
    assert not np.isnan(X[sorted(expect["equal5"]), 5]).any(), tag
    assert not np.isnan(fore[first:, 0]).any(), tag
    return {k: len(v) for k, v in expect.items()}


def edge_reference(panels):
    """The lines of python-edge-reference.txt."""
    lines = ["# py/tprf3.py with one proxy on the edge panels minobs_*.csv and degenerate_*.csv; regenerate with",
             "#   python3 py/gen_tprf3_missing_reference.py"]
    for tag, name, kw, z in EDGE_CASES:
        X, y, Z = panels[name]
        fore, pt, _ = estimate3prf(y, X, Z if isinstance(z, str) else z, **kw)
        found = check_edges(tag, kw, z, X, y, Z, fore)
        n = y.shape[0]
        lines.append(f"{tag} r2 {num(pt.rsquare)}")
        lines.append(f"{tag} enc {num(pt.encnew)}")
        lines += [f"{tag} f{i} {num(fore[i, 0])}" for i in range(n)]
        lines += [f"{tag} roll{i} {num(pt.rollfore[i, 0])}" for i in range(n)]
        print(tag, "forecasts", int((~np.isnan(fore)).sum()), "r2", pt.rsquare, found)
    return lines


def complete_panel(tag="T100N10L2"):
    """A complete panel the given-proxy parity fixture runs on, T100N10L2 unless named."""
    def load(name):
        return np.loadtxt(OUT / f"{tag}_{name}.csv", delimiter=",", ndmin=2)
    return load("X"), load("y"), load("Z")


def case_data(tag, X, y, Z):
    """The (X, y, Z) a case's tag selects."""
    if tag.startswith("t100-"):
        return complete_panel()
    if tag.startswith("t60-"):
        return complete_panel("T60N25L2")
    if tag.startswith("const-"):
        X = X.copy()
        X[:CONST_ROWS, CONST_COL] = CONST_VALUE
    return X, y, Z


def proxies_of(z, Z6):
    """A case's proxies: an automatic count, or "Z5"/"Z6" of the many-proxy matrix."""
    if isinstance(z, str):
        return Z6[:, :int(z[1:])]
    return z


def manyproxy_reference(X, y, Z6):
    """The lines of python-manyproxy-reference.txt."""
    lines = ["# py/tprf3.py with five and six proxies on the panel with missing values (`t60-`: the complete",
             "# panel T60N25L2), given ones from manyproxy_Z.csv; regenerate with",
             "#   python3 py/gen_tprf3_missing_reference.py"]
    for tag, kw, z in MANY_CASES:
        Xc, yc, Zc = case_data(tag, X, y, Z6)
        fore, pt, _ = estimate3prf(yc, Xc, proxies_of(z, Zc), **kw)
        n = yc.shape[0]
        roll = pt.rollfore if pt.rollfore.shape[0] == n else np.full((n, 1), np.nan)
        lines.append(f"{tag} r2 {num(pt.rsquare)}")
        lines.append(f"{tag} enc {num(pt.encnew)}")
        lines += [f"{tag} f{i} {num(fore[i, 0])}" for i in range(n)]
        lines += [f"{tag} roll{i} {num(roll[i, 0])}" for i in range(n)]
        print(tag, "forecasts", int((~np.isnan(fore)).sum()), "r2", pt.rsquare)
    for tag, (a, b), z, pls, min_obs in MANY_FIT_CASES:
        zz = proxies_of(z, Z6)
        model = fit3prf(y[a:b], X[a:b], zz[a:b] if isinstance(z, str) else zz, pls, min_obs)
        pred = model.predict_all(X)
        lines += [f"{tag} p{i} {num(pred[i, 0])}" for i in range(X.shape[0])]
        lines += [f"{tag} beta{j} {num(v)}" for j, v in enumerate(model.beta.ravel())]
        lines += [f"{tag} std{j} {num(v)}" for j, v in enumerate(model.col_std.ravel())]
        lines += [f"{tag} phi{i}_{k} {num(model.phi[i, k])}"
                  for i in range(model.phi.shape[0]) for k in range(model.phi.shape[1])]
        print(tag, "predictions", int((~np.isnan(pred)).sum()), "of", X.shape[0])
    return lines


def num(v):
    return "NaN" if np.isnan(v) else f"{v:.17e}"


def check_fast(X, y, Z):
    """Hold py/tprf3fast.py to py/tprf3.py on every case; returns the largest difference."""
    from tprf3fast import estimate3prf_fast
    panels = edge_panels()
    runs = [(tag, kw, z, case_data(tag, X, y, Z)) for tag, kw, z in CASES + REFIT_CASES]
    runs += [(tag, kw, z, panels[name]) for tag, name, kw, z in EDGE_CASES]
    worst = 0.0
    with warnings.catch_warnings():
        warnings.simplefilter("ignore")
        for tag, kw, z, (Xc, yc, Zc) in runs:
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
    Z6 = many_proxies(Z)
    if sys.argv[1:] == ["-check-fast"]:
        print("tprf3fast agrees with tprf3 on", len(CASES) + len(REFIT_CASES) + len(EDGE_CASES),
              "cases; largest difference", check_fast(X, y, Z))
        return
    edges = edge_panels()
    (mX, my, mZ), (dX, dy, _) = edges["minobs"], edges["degenerate"]
    for name, m in (("missing_X", X), ("missing_y", y), ("missing_Z", Z), ("manyproxy_Z", Z6),
                    ("minobs_X", mX), ("minobs_y", my), ("minobs_Z", mZ),
                    ("degenerate_X", dX), ("degenerate_y", dy)):
        text = "".join(",".join(num(v) for v in row) + "\n" for row in m)
        (OUT / f"{name}.csv").write_text(text, newline="\n")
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
        many_lines = manyproxy_reference(X, y, Z6)
        edge_lines = edge_reference(edges)
    (OUT / "python-missing-reference.txt").write_text("\n".join(lines) + "\n", newline="\n")
    (OUT / "python-refit-reference.txt").write_text("\n".join(refit_lines) + "\n", newline="\n")
    (OUT / "python-manyproxy-reference.txt").write_text("\n".join(many_lines) + "\n", newline="\n")
    (OUT / "python-edge-reference.txt").write_text("\n".join(edge_lines) + "\n", newline="\n")


if __name__ == "__main__":
    main()
