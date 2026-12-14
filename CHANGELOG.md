## v0.26.2 — 2026-12-14

**3PRF with missing values.** Scala `Tprf3.estimate3prf` without `pls` returned a forecast series of missing
values when any cell of `y`, `X` or `Z` was missing. It now drops incomplete rows regression by regression, as
`py/tprf3.py` and its own `pls` form do, in all four procedures: a predictor with fewer than the minimum count of rows in a window (10; under autoproxy `mintrain`'s size or
`rollwin`'s minimum) is left out of that fit, and a row is forecast when it holds at least L + 2 of the remaining predictors. Results
on input without missing values are unchanged. `test-data/tprf3-parity/python-missing-reference.txt` (from
`py/gen_tprf3_missing_reference.py`) pins the Scala results to `py/tprf3.py` on a panel whose predictors begin at
different rows. The Rust `t3prf` module drops them likewise, held to the same file.
`python-edge-reference.txt` puts each floor at its edge on two small one-proxy panels: a pass-1 count one under
the minimum and at it (with a given proxy the minimum stays 10 under any `mintrain`), forecast rows one predictor
short of pass 2's floor and at it (`pls` included), a window whose pass 3 has one row, and predictors left out of
a window for holding no value, one value or equal values; Scala, Rust and `py/tprf3fast.py` hold all six cases.
A regression with fewer rows than coefficients (a pass 3 on one row; a pass 1 on no more rows than proxies; in
`tprfClosedForm`'s passes 1 and 2, a predictor with at most L values or a row with at most L predictors), or whose
normal equations are rank deficient to working precision (a repeated proxy), takes `lstsq`'s minimum-norm solution
in every form, `Lm` included, in both twins, on complete data as with missing values; Scala's gave an arbitrary
forecast or threw there. One left with no row throws (Rust: an error), and IS Full on rank-deficient proxies without
a missing value throws likewise: its `alpha` is not defined.

**3PRF: the floors hold on complete data.** `estimate3prf` forecasts no row of a panel with fewer than L + 2
predictors (`pls`: L + 1), whether or not a value is missing; 0.26.1 forecast one with L + 1 when it was complete.
`tprfClosedForm` and `t3prf` throw `IllegalArgumentException` (Rust: an error) unless the predictors and the rows
each outnumber the proxies, where they returned numbers that were no fit. `scala-reference.txt` holds both twins
to 277 rows of these cases and of the rank-deficient ones.
Scala's `estimate3prf` checks its shapes as `fit3prf` does (`y` one column, `X` and `Z` of `y`'s rows), and
`Tprf3Result.apply`'s `rollfore` defaults to 0×0, as its other absent parts do.

**3PRF: a predictor constant over a window is left out.** In Scala `Tprf3.estimate3prf`, `py/tprf3.py` and
`py/tprf3fast.py` a predictor whose values are equal over a training window (or that has one value there) is left
out of that window's fit, exactly as if it were missing there; constancy is judged by the values, not by a
computed deviation of zero. Before, such a column was kept unscaled, and could be divided by a deviation near
1e-16 of its level: `py/tprf3.py` gave forecasts near 1.5e16 with one column held at 2.0 for 50 rows. In "IS
Full" a predictor constant over the whole sample is left out, and `alpha` and `avar` are then missing values, as
they are when any input value is missing. The out-of-sample procedures also scale each window by its own
deviation alone, no longer by the whole sample's first, which moves their results in the last digits (within the
parity fixtures' tolerance). With missing values present, dropping later rows leaves every earlier Scala forecast
unchanged bit for bit; on complete data with given proxies the whole-sample cross products are still downdated
per window, so later rows reach earlier forecasts near 1e-13. `t3prf`, `tprfClosedForm` and `plsClosedForm` keep a
constant column unscaled, as do the Rust `tprfClosedForm` and `plsClosedForm`.

**`py/tprf3fast.py` takes missing values and honours `pls`.** `estimate3prf_fast` raised an error on a missing
value and ran the plain form when `pls` was set. Both now run on a masked engine with `py/tprf3.py`'s rules, each
pass one batched solve: it agrees with `py/tprf3.py` within 1e-13 on the 14 reference cases
(`py/gen_tprf3_missing_reference.py -check-fast`) and fits a 1,400 x 60 window with holes in 2.6 ms against 21 ms,
0.95 ms per window on six threads (`n_jobs`). Complete data without `pls` keeps the earlier path.

**`forecast3prf` takes `rollwin`.** The forecasts-only wrapper in Scala, `py/tprf3.py` and `py/tprf3fast.py` has a
last parameter `rollwin` (window, minimum count, gap), default (30, 20, 0) as before, so "OOS Rolling" can be
run through it with a chosen window.

**3PRF: a fitted model and a refit interval.** Scala `Tprf3.fit3prf(y, X, Z, pls, minObs)` fits the three passes
once on a window, as the out-of-sample procedures fit theirs, and returns a `Tprf3Model`: `predict(row)` and
`predictAll` take raw predictor rows, scaled by the window's column deviation, a missing value left out of that
row's pass-2 regression, NaN when fewer than L + 2 (pls: L + 1) predictors with a loading are present; `phi` (a NaN
row for a predictor left out), `beta` and `colStd` are copies. On a forecast row's training window
`fit3prf(...).predict(row)` is `estimate3prf`'s forecast of that row: the same bits where the window holds a missing
value, to about 1e-12 relative where the batched or downdated solves give it. `estimate3prf` and `forecast3prf` take
`refit` (default 1; "OOS Recursive" and "OOS Rolling" only, 1 required elsewhere): the first forecast row and every
`refit`-th row after it are fitted and forecast exactly as with 1, and each row between is forecast by the last of
those fits on its own raw predictors at that fit's scale. A predictor without a loading there stays out until the
next refit, and a refit fit with no loadings leaves its rows without forecasts. `rollfore`, and so R²'s benchmark,
is each row's own training mean for any interval; R² and ENC-NEW count the rows between as ordinary forecasts. With
1 the results are unchanged bit for bit. On a 3,000 x 60 panel with holes, "OOS Recursive" (2000, 21) with one
automatic proxy takes 0.19 s at 1, 0.040 s at 5 and 0.012 s at 21 (`pls`: 0.89, 0.18 and 0.045 s). `py/tprf3.py` has
`fit3prf` (its `Tprf3Model` with `predict` and `predict_all`) and `refit`, `py/tprf3fast.py` has `refit` (within
1e-13 of `py/tprf3.py`); `test-data/tprf3-parity/python-refit-reference.txt` holds Scala to `py/tprf3.py` on 15 refit
cases, on the panel with missing values and on a complete one, and on five `fit3prf` windows. Rust has both:
`t3prf::fit3prf(y, x, z, pls, min_obs)` returns a `Tprf3Model` with `predict`, `predictAll` (over `&[Vec<f64>]`),
`predictAllMat` (a matrix in, a column out) and `phi`, `beta` and `colStd` as fields, and `Estimate3prfOpts::refit` defaults to 1, with an error in place of
Scala's exception. Rust fits every Recursive and Rolling window regression by regression, so `predict` on a forecast
row's training window is `estimate3prf`'s forecast of that row to the bit on any input, and a refit row's forecast
and every `rollfore` are the same bits for any interval; both are held to `py/tprf3.py` on the same file, all 20
cases (largest difference 2.3e-13). The same 3,000 x 60 run takes 0.020 s at 1, 0.0062 s at 5 and 0.0028 s at 21
(one thread: 0.27, 0.055 and 0.015 s).

**`np.nanvar`, `np.nanstd` and `np.linalg.lstsq`.** `np.nanvar` and `np.nanstd`, with `ddof` (Rust `nanvar_ddof`,
`nanstd_ddof`), on arrays and as methods of a matrix or vector, are NumPy's to the bit, NaN when no more than `ddof`
elements are not NaN. `np.linalg.lstsq(a, b)` and `np.linalg.lstsq(a, b, rcond)` (Rust `np::linalg::lstsq`,
`lstsq_rcond`) return NumPy's `(x, residuals, rank, s)` with NumPy's default `rcond`, the residuals empty unless `a`
has more rows than columns and full column rank. Up to 8 columns both solve by a one-sided Jacobi SVD, a tall `a`
reduced first by a Householder QR to its triangle (Scala's Jacobi takes square solves only). Past that Scala calls
LAPACK's `gelsd` (NumPy's driver), on the triangle when `a` has at least twice as many rows as columns and at most
200 columns, else on the whole of `a`; Rust takes its own two-stage SVD, a Householder bidiagonalisation (of the QR's
triangle when `a` has at least 1.6 times as many rows as columns, of `aᵀ`'s when it is wide) and implicit-shift QR
on the bidiagonal, `x` back-substituted through the bidiagonal when every singular value clears the cut-off. They
agree with NumPy to a relative 1e-10 on a well-conditioned `a`, not to the bit, and with each other to the bit where
both solve by Jacobi; an `a` holding a NaN or an infinity is refused where NumPy raises `LinAlgError`. At 200 x 5,
2000 x 20 and 300 x 300 with two right-hand sides Scala takes 0.5x, 0.4x and 1.0x NumPy's time and Rust 0.3x, 0.2x
and 0.6x. `Mat.lstsq` is unchanged.

**Rust `estimate3prf`.** `uni::estimate3prf(y, x, z, &opts)` is Scala's `estimate3prf`: the four procedures with
the gap, automatic proxies, `pls`, missing values dropped per regression, a window-constant predictor left out and
each out-of-sample window scaled by its own deviation alone. `z` is `Proxies::Auto(L)` (Scala's `Left(L)`) or
`Proxies::Given(&z)` (`Right(z)`); the defaulted parameters are the fields of `Estimate3prfOpts`, whose `default()`
holds Scala's defaults. `forecast3prfWith` is Scala's `forecast3prf` with every parameter; `forecast3prf` keeps its
signature and now takes a gap and "OOS Rolling" with the default `rollwin`. It agrees with `py/tprf3.py` on
`python-missing-reference.txt` to 2.7e-13. Recursive and Rolling forecasts read no later row, on complete data too.
Any number of proxies: five and six, given and automatic, are held to `py/tprf3.py` on
`python-manyproxy-reference.txt` in both twins (Rust to 3.7e-9). IS Full returns `alpha` and, with
`computeAvar`, `avar` (`AvarEstimates`), as Scala does. `estimate_3prf_is_full`, `estimate_3prf_oos_cv` and
`estimate_3prf_oos_rec` accept missing values and leave a constant predictor out; the two out-of-sample ones
scale each window by its own deviation, which moves their results in the last digits.

**Rust `t3prf` and the pass state.** `t3prf(y, x, z)` is Scala's `t3prf`: the three passes as batched solves,
`x` scaled internally, a missing value carried through as Scala carries it. It and `tprfClosedForm` fill the new
`Tprf3Result` fields `phi` (N×L), `sigma` (T×L), `phiHat` ((L+1)×N) and `beta3` ((L+1)×1) as Scala's do; the
procedures leave them 0×0 and `None`, as Scala's do. Both are held to new `scala-reference.txt` rows (to 2.4e-13
relative). Both also carry `X` (the predictors as scaled), `y` and `Z`, the result has Scala's derived members as
methods (`y_hat`, `n`, `df`, `rss`, `adjRsq`, `coefficients`, `intercept`, `pass1columnsRsquared`, `estimateYhat`,
`degreesOfFreedom`; `Display` is `toString`), and `uni::Lm` is Scala's `Lm`. `tprfClosedForm` takes a missing value as
Scala's does, every forecast missing and passes 1 and 2 fitted over each regression's complete rows, where it returned
an error. In both twins `tprfClosedForm` and `t3prf` return `rollfore` as a T×1 column of NaN (Scala's was a 1×1 zero):
the closed forms compute no rolling benchmark.

**Windows: the bundled OpenBLAS runs no more threads than the process has CPUs.** OpenBLAS on Windows starts a
thread for every processor of the machine, so in a process confined to fewer CPUs by its affinity `svd`, `eig`, `eigenvalues`, `cholesky`, `np.linalg.lstsq` and bundled `matmul` ran many
times slower (`svd` of 300 x 300 on 8 of 24 CPUs: 205 ms, now 11 ms; on one: 9.3 s, now 10 ms); it now runs one
thread per CPU the process may use unless `OPENBLAS_NUM_THREADS`, `GOTO_NUM_THREADS` or `OMP_NUM_THREADS` sets the
count, or the JVM runs with `-XX:ActiveProcessorCount`, which leaves OpenBLAS's own count standing. Results follow that count in the last bits, as they follow any OpenBLAS thread count; an unconfined process,
Linux and macOS are unchanged.

## v0.26.1 — 2026-12-11

**The gap's direction, and the 0.26.1 sets re-solved.** Four world keys, unset (0) in every earlier recipe and
bit-identical there, none adding a draw. `gapTilt` (`-gaptilt`) multiplies the drawdown gap that raises volatility
by max(1 + gapTilt x tanh(-M / s), 0) in a path's last 6868 sessions, the ledger's modern window on the S&P record: M is the 21-session
half-life average of the printed return in units of its own typical size, so a month that has drifted down opens
the gap and one that has drifted up closes it. `gapTiltSat` (`-gaptiltsat`) is the saturation s, 0.2 unset; the
sets' measure does not move with it between 0.1 and 0.4. `gapOld` (`-gapold`) multiplies the gap before those
sessions. `gapModern` (`-gapmodern`) is the stretch's length in sessions, 6868 unset. `0.26.1-sp500` (38 members) carries `gapTilt` 0.915 and `gapOld` 0.901 with its searched dials stepped
together on the set's normalised measure, the depth memory switched on by the step (`depthMem` 1.23): the record's modern volatility loadings on falls and rises sit at the
88th and 17th percentiles of the pooled histories (the 96th and 3rd in `0.26.0-sp500`) and the modern response rows
read centred; of 188 graded rows centre `OFF` on 10, member `FAIL` on 1 and `WIDE` on 3 (13, 2 and 1 of 184 in
`0.26.0-sp500`); the whitened surprise is 414.3. `0.26.1-nasdaq` (57 members) has its searched dials stepped together on the same
measure with the client's bands and the decline's length held, the gap keys unset, the step switching on the
volatility's tracking and era (`volTrack` 0.80, `eraSd` 0.10), its pull (`volPull` 0.068), `policyGrowth` 0.05 and
`recessSpread` 0.013: of 170 graded rows member `FAIL` on 3, `OFF` on 4 and `WIDE` on 4 (5, 5 and 2 of 165 in
`0.26.0-nasdaq`); the whitened surprise is 382.9. The effective member count is 28.7 (S&P) and 40.1 (Nasdaq). Both
sets' price paths differ from the 0.26.0 sets'. The 0.26.0 sets stay carried. Both twins.

**Scala 3.9.0.** The library is built with Scala 3.9.0 (3.8.4 in 0.26.0). An earlier Scala 3 compiler cannot read
it: a project or script that depends on `uni_3` 0.26.1 needs Scala 3.9.0 or later.
The Rust crate declares Rust 1.88 as its minimum (1.87 before, which could not compile it).

**The conditions index's crowd weight.** The world key `macroCondCrowd` (`-macrocondcrowd`) is the weight of the
trend-followers' excess share in the macro panel's conditions index. Unset (0) it reads the panel's constant, 2,
and is bit-identical; it is inert with the panel off, adds no draw and reaches no price. Every member of
`0.26.1-nasdaq` and `0.26.1-sp500` carries the key at 120. The record's index keeps 0.985 of itself over 20
sessions; the pooled histories of the 0.26.0 sets read 0.994 (Nasdaq) and 0.990 (S&P), the record at their 7th and
5th percentiles, and those of the 0.26.1 sets 0.984 in both, the record at their 54th and 56th. The hazard row (the
odds of a peak after a high index) reads 1.31 against the record's 1.44 on the Nasdaq and 1.85 against 2.72 on the
S&P, the record at the pool's 92nd percentile. Both twins.

**The Nasdaq's bars on QQQ's own bar statistics.** `0.26.1-nasdaq` carries its four bar dials where each one's
record statistic sits in the set's pooled histories: `overnight` 0.16 (0.22 in `0.26.0-nasdaq`), `rangeScale` 0.765
(0.78), `rangeDown` 0.115 (0.13) and `volIdio` 0.232 (0.27). The overnight share of variance reads 0.27 against the
record's 0.28, the record at the pool's 56th percentile, the volume's sd 0.417 against 0.416 (the 48th), the
range's down/up 1.137 against 1.142 (the 57th) and range clustering 0.66 against 0.71 (the 79th). The range's
level, `bar range vs cc vol`, is graded on the Nasdaq against QQQ's 1.118 (`bars-2026-11-02.tsv`, row `w1999
rangeMeanOverCcvol`); the pooled histories read 1.14, the record at their 39th percentile. No bar dial reaches a
price: only `logOpen`, `logHigh`, `logLow` and `logVolume` move with them. An earlier Nasdaq recipe or set now
reads the range level as a graded row. Both twins.

**Four more ledger rows: the volatility's step after bad months.** A session's step is the log of the mean absolute
return of its next 5 sessions less the log of the mean over the 21 sessions ending with it, and its month is the
return over those 21. `vol step after worst less best months` is the mean step of the fifth of sessions with the
lowest month less that of the fifth with the highest, `vol step after worst months` the mean step of the lowest fifth
alone; `vol step after worst less best months, modern` and `vol step after worst months, modern` are the same two
on the sessions after 1999-03-10. They grade the same response as the loading rows without the regression: the
record reads 0.220, 0.050, 0.307 and 0.086 (S&P) and 0.163, 0.010, 0.185 and 0.021 (Nasdaq). They print with the
ledger rows and in `-historyrows`, and are graded by the search's ledger where a row table (`-ledger`) names them.
Fixture `ledgerrows-2026-12-07.tsv`, the 50 earlier rows reproduced. The 0.26.1 sets are judged with them: the
record sits at the 20th, 43rd, 42nd and 54th percentiles of the S&P's pooled histories and at the 13th, 14th, 38th
and 36th of the Nasdaq's. `0.26.1-sp500` reads `OFF`, a member `FAIL` and `WIDE` on the whole-window difference and
`WIDE` on the whole-window worst months; `0.26.1-nasdaq` reads `OFF` on the whole-window difference.
Both twins (`market_sim`, `market_sim_search`, `record_bands -ledgerrows`).

**`Mat`'s `sum`, `mean`, `variance`, `std` and `abs` are NumPy's** (both twins). On a `Mat[Double]`, `m.sum`,
`m.mean`, `m.variance` and `m.std` give NumPy's own result bit for bit on every layout `Mat` holds (a matrix, a
transpose, a row range, a column range, of any size), one thread, checked against NumPy 2.5.5's output in
`test-data/numpy-mat-parity/` by both twins; a matrix and its transpose give the same sum. A slice `Mat` copies out
gives NumPy's result on the copy. `mean` of an empty `Double` or `Float` matrix is NaN, and of a `Big` one `BigNaN`, not zero. `m.abs` is
`math.abs`: `-0.0` becomes `0.0`. Results move in the last places against 0.26.0, by at most 4 ulps for a sum.
When positive and negative NaNs meet in a sum the result is NaN of either sign. The sum `Mat` had is
`m.sumParallel` (eight interleaved totals, chunks across cores) and `m.sumSequential` is one running total in row
order. `min`, `max` and the order statistics keep `Double.compare`'s order (NaN largest, `-0.0` below `0.0`), and
`exp` and `log` the platform's. `m.sum(axis)`, `m.mean(axis)` and `m.std(axis)` are NumPy's too, bit for bit on
every layout (`test-data/numpy-mat-parity/numpy-axis-reference.txt`): a pairwise sum of each lane along the axis
with the smaller stride (`axis = 1` of a matrix, `axis = 0` of its transpose), one running total a lane along the
other, as before. The pairwise sum runs on vector instructions: AVX2
chosen at run time in Rust, `jdk.incubator.vector` in Scala when the JVM has the module (below). On a 1000 x 1000
matrix `sum` takes 0.12 ms in Scala and 0.15 in Rust (NumPy 0.14), a column range 0.15 in both (NumPy 0.26) and
`std` 0.30 and 0.33 (NumPy 2.7); `runNpBench.sh -check` holds these layouts to NumPy's time (`mat.` rows).
`m.argsort` and `m.sort` no longer scan for `-0.0` or a sign-set NaN before taking the fast sort (Scala); NaNs of
different bits sort last in no stated order.

**`np` on matrices and vectors, and unboxed element moves** (the methods both twins, the moves Scala). NumPy's functions are methods of a
`Mat[Double]`, `CVec` or `RVec` and `np`'s names take them as they take arrays: `v.rankdata`, `np.rankdata(v)`,
`v.searchsorted(x)`, `v.take(indices)`, `v.compress(mask)`, `v.rolling_median(21, 5)`, `m.nan_to_num`, `m.nansum`
(`NpVecOps`; 27 names). Each is `np`'s own function on the elements in row order, so the bits are `np`'s; the
result has the receiver's type and shape (`CVec` to `CVec`, `RVec` to `RVec`), positions come back as
`CVec[Int]` / `RVec[Int]`, and a contiguous receiver is read in place without a copy. Functions that order or
accumulate need a vector; the names `Mat` already defines (`sort`, `exp`, `min`, ...) keep their own answers.
In Rust the names are methods of `MatD`, `CVecD` and `RVecD` (`udata::npvecops`), optional arguments spelled
as `np::` spells them (`v.rankdata_by("min")`, `v.median_abs_deviation(1.0)`, `v.searchsorted(x, "left")` with
`x` one value or a slice, `v.nan_to_num(nan, posinf, neginf)`) and positions as exact integers in a `CVecD` /
`RVecD`; on a matrix `nan_to_num` and `maximum_accumulate(axis)` / `minimum_accumulate(axis)` are `MatD`'s
existing methods, and on a vector the vector's own shadow them. `np::` takes slices; `np.rankdata(v)` is
`v.rankdata()`.
`np.where`, `take`, `compress`, `delete`, `putmask` and `place` no longer box: arrays of `Double`, `Float`, `Int`,
`Long` and `Boolean` are moved as primitives and arrays of references by reference; results are unchanged.

**`np` writes into the caller's array, and the flag kernels on the Vector API** (`out=` both twins, the Vector API
Scala). `np.abs(x, out)` and the same form of `square`, `sqrt`, `sign`, `exp`, `log`, `log1p`, `expm1`, `clip`,
`maximum` and `minimum` are NumPy's `out=`: the result goes into `out`, which may be an operand, and no array is
made. In Rust that is `np::abs_into(&x, &mut out)` and the same `_into` form of the others, and for `out=x`
`np::abs_inplace(&mut x)` and the same of `square` to `expm1`, beside `clip_inplace`, `maximum_inplace` and
`minimum_inplace`. On 1000 doubles the returning
`np.abs` takes 0.5 microseconds, 0.4 of them the JVM handing out the result array, and the `out` form 0.09.
`np.count_nonzero`, `packbits`, `unpackbits` and the pairwise sum of `np.sum` and `mean` run on `jdk.incubator.vector` when the JVM is started with
`--add-modules=jdk.incubator.vector` (`np.simd` says whether; `-Duni.np.simd=false` turns it off) and on the plain
loops otherwise, the same flags and bytes either way: on a million flags `count_nonzero` takes 0.0055 ms in place
of 0.032 (NumPy 0.013) and `packbits` 0.020 in place of 0.041 (NumPy 0.014). A JVM without the module never loads
the vector class.

**`UPath` answers to the `std` and `pathlib` names** (Rust). A script can be written by guessing from
`std::path` / `std::fs` or from Python's `pathlib` / `os.path`; the Scala spellings are unchanged.
- Construction is total and needs no context: `UPath::new(s)`, `UPath::from(s)`, `s.parse()`, `UPath::cwd()`,
  `UPath::home()`. `UPath::resolve(ctx, s)` remains the form with an explicit context and an error.
- `UPath` is `AsRef<Path>`, `AsRef<OsStr>` and derefs to `Path` in native form: `fs::read_dir(&p)`,
  `File::open(&p)`, `Command::arg(&p)`, `p.metadata()`. `Display` and `p.display()` print forward slashes.
  `Eq`, `Ord` and `Hash` are on that text.
- `join` / `joinpath` / `p / "child"`; `file_name` `file_stem` `name` `stem` `suffix` `basename` `dirname`;
  `with_file_name` `with_extension` `with_name` `with_suffix` `with_stem`; `is_file` `is_dir` `is_symlink`
  `samefile` `size`; `absolute` `canonicalize` `relative_to`.
- `read_to_string` `read` `read_text` `read_bytes` `write_text` `write_bytes`; `create_dir` `create_dir_all`
  `mkdir` `makedirs` `remove_file` `unlink` `remove_dir` `rmdir` `remove_dir_all` `rmtree` `touch` `rename`
  `copy`, all returning `io::Result`; `iterdir` `listdir`.
- New: `glob(pattern)` and `rglob(pattern)` with `*`, `?`, `[a-z]`, `[!a-z]` and `**`, sorted like `paths`.
- `filesTree` and `filesTreeIter`, the two `JFile` tree names the port lacked.
- `extension()` and `parent()` keep their Scala-mirroring signatures.

**`np`: NumPy's functions under NumPy's names**, on `Array[Double]` (`uni.data.np`) and `&[f64]` (`uni::np`),
bit-identical across the twins and to NumPy 2.5.5 / SciPy 1.18.1 on 1019 reference cases
(`test-data/numpy-array-parity/numpy-reference.txt`, from `py/gen_numpy_array_reference.py`).
- Selection: `where` (`where_` in Rust; arrays or single values) `nonzero` `flatnonzero` `concatenate` `roll`
  `take` `delete` `diff` `clip` `sort` `argsort` `argsort_desc` `unique` `lexsort` `searchsorted`.
- Reductions and scans: `sum` `mean` `var` `std` (with `ddof`) `nansum` `nanmean` `max` `min` `argmax` `argmin`
  `median` `percentile` `cumsum` `maximum_accumulate` `minimum_accumulate` `add_reduceat` `maximum_reduceat`.
  Sums are in NumPy's pairwise order, so they are NumPy's bits, as `Mat.sum`'s are.
- Statistics: `rankdata` (SciPy's five methods) `corrcoef(a, b)` `spearmanr` `median_abs_deviation` `interp`
  `nan_to_num`, the incremental `expanding_median` / `expanding_mad`, and `rolling_median` / `rolling_mad` over a
  trailing window that includes the element.
- `nanmax` `nanmin`, and `max_initial` / `min_initial` for NumPy's `initial=`. `max_drawdown(steps)` and
  `drawdown(steps, limit)` read the deepest fall of a cumulative sum below its running high in one pass, the same
  bits as `(np.maximum.accumulate(c) - c).max()`; `drawdown_from(steps, start, limit)` includes the path's start and
  takes its steps from an iterator, and `DrawdownWalk` is its running state, one `push` a step. `roll_bits` is `np.roll(x[from:], shift)` on bits packed in
  64-bit words.
- `searchsorted_ord` searches a sorted sequence of any ordered type. `bisect` with both tolerances 0 runs until the
  midpoint stops moving.
- `bisect(f, a, b)` is `scipy.optimize.bisect`, returning an `Option`; `packbits` `unpackbits` `bitwise_count` (bytes, as NumPy's `uint8`), with NumPy's `bitorder`
  (`packbits(bits, "little")` / `packbits_order`) and `unpackbits_rows` for `axis=1` on a byte matrix;
  `take_along_axis` on a matrix.
- Speed is held to NumPy's: `./runNpBench.sh -check` times 53 `np` functions at 1,000 and 1,000,000 elements against
  their NumPy / SciPy / pandas calls and fails a row more than 10% slower (`docs/MatDBenchmarks.md`). Long arrays run
  across cores with the same bits. Scala's `log` `log1p` `expm1` are a Scala fdlibm (`StrictMath`'s bits, 2-4x its speed).
  On 1,000 elements `searchsorted` takes half NumPy's time in Rust and four fifths in Scala, `lexsort` 0.5-0.6 and
  0.7-0.85, Scala's `argsort` 0.85-0.9; Rust's `packbits` of a million flags two thirds (AVX2 at run time). The array
  form of `searchsorted` takes the same probes in both twins, so on an array that is not ascending Scala's answer
  is Rust's and can differ from its one-value form.
- Construction and casts: `array` `zeros` `ones` `full` and the `_like` forms, `arange` `linspace`, `astype` with
  NumPy's dtype names as type aliases (`np.zeros[np.float32](n)` / `np::zeros::<np::float32>(n)`), `tobytes`
  `view_u8`, `inf` `nan` `pi` `e` (upper case in Rust).
- Masks and shape: `compress` (`x[mask]`) `putmask` `place` `any` `all` `count_nonzero` `append` `hstack`, and
  `stack` `vstack` `column_stack` `expand_dims` returning a matrix; `maximum` `minimum` of two arrays or an array
  and a value, with `_inplace` forms for NumPy's `out=x`; `isfinite` `isnan` `isinf` `sqrt` `abs` `square` `sign`.
- `axis` forms on a matrix: `maximum_accumulate` `minimum_accumulate` `add_reduceat` `maximum_reduceat`.
- Files: `save`, `savez` and `load` write and read NumPy's `.npy` and uncompressed `.npz` (arrays of any number
  type read as doubles, written as `float64`); a file from `np.savez_compressed` is refused with an error.
- `nnls(a, b)` is `scipy.optimize.nnls` by Lawson and Hanson's method over `lstsq`: SciPy's result to about 1e-9,
  not to the bit.
- From Python's standard library: `fsum` (exactly rounded) `fmean` `quantiles` (the exclusive method)
  `combinations`.
- `log` `log1p` `exp` `expm1`, on a value or an array, are fdlibm's: `StrictMath` in Scala and
  `uni::fdlibm` in Rust, identical to the bit (`test-data/fdlibm-parity`) and within an ulp of NumPy's.
  `ln_strict` moved to `uni::fdlibm` and no longer needs the `market-sim` feature; `market_sim::ln_strict`
  still resolves.
- A tie between `0.0` and `-0.0` in `maximum` `minimum` `max` `min` and their `accumulate` / `reduceat` forms goes to
  the later operand, as NumPy's on x86-64.
- Order is NumPy's: NaN last; `-0.0` equal to `0.0` in every comparison, and first of the two in `sort`'s output; positions (`argsort`, `rankdata`, `lexsort`) stable.
- `log` `log1p` `exp` `expm1` of an array of 8192 or more map across cores, the same bits as one element at a time.

**Rust `MatD`: a snake_case alias of every camelCase method** (`value_counts`, `sum_axis`, `nan_to_num`,
`apply_rows_all`, …, 70 in all) and `tolist()`. Each forwards to the camelCase method, which stays.

**`NumPyRNG` / `NumPyRng` gain NumPy's own draws**, in both twins and pinned to NumPy 2.5.5 output
(`test-data/numpy-rng-parity/numpy-reference.txt`, from `py/gen_numpy_rng_reference.py`). Existing streams are
unchanged.
- `integers(low, high)` is `rng.integers(low, high)` draw for draw: Lemire's multiply-shift with the rejection step
  on buffered 32-bit halves, and a 64-bit draw for ranges past 2^32. `nextBoundedInt` / `next_bounded_u32` keeps
  its stream, which omits the rejection.
- `shuffle`, `permutation`, `choice`, `normal(mean, sd)` and the vector forms (`integers(low, high, n)`,
  `normal(mean, sd, n)`, `randn(n)` in Scala; `integers_n`, `normal_n`, `randn_n` in Rust) match NumPy's.
  `shuffle` matches NumPy on an array; NumPy shuffles a Python list the same way.
- `index(len)`, `coin()`, `nextUInt32()` / `next_u32()`, and the aliases `defaultRng(seed)` / `default_rng(seed)`,
  `random()` (+ `random(n)` / `random_n(size)`) and `standardNormal()` / `standard_normal()` (+ the vector forms).
  Rust arguments carry NumPy's names (`loc`, `scale`, `size`).
- `rng.spawn(n)` is NumPy's `rng.spawn(n)`: children with unrelated streams, numbered on across calls.
  `NumPyRNG.withKey(seed, key)` / `NumPyRng::with_key(seed, key)` builds child `key` directly, seeding as
  `default_rng(SeedSequence(seed, spawn_key=(key,)))`. Neither is `default_rng([seed, key])`.

**Fixed: `ProcBuilder.stream` returned -1 on every run** (Scala, #45). It now returns the child's exit status, as the
Rust `stream` and the streaming `run` already did; -1 still means the program could not be started.

## v0.26.0 — 2026-12-05

**The macro members' noise.** Two world keys set the persistent measurement component of two members of the macro
panel: `macroSpreadSd` (`-macrospreadsd`) is the innovation sd of the spread's, and `macroIvolPhi` (`-macroivolphi`)
the persistence of the implied vol's, its stationary sd kept. Unset (0) each reads the panel's own constant (0.012 and
0.97) and is bit-identical; both are inert with the panel off, add no draw and reach no price. The 0.26.0 sets carry
0.048 and 0.885. The record's spread keeps 0.962 of itself over 20 sessions and its implied vol 0.771; the sets'
pooled histories read 0.939 and 0.821 (`0.26.0-nasdaq`) and 0.930 and 0.812 (`0.26.0-sp500`) at the constants, the
record at their 86th and 16th to 21st percentiles, and 0.966 and 0.772, 0.961 and 0.770 with the keys, the record
between their 38th and 51st. A member's price path and every row outside the macro panel's are unchanged to the
bit. Both twins.

**The satellite residual's tie to its beta.** The world key `satIdioBeta` (`-satidiobeta`) multiplies the satellite
leg's residual volatility by exp(k b - k^2 sd^2), b the beta state, sd `satBetaSd` and k this key, so years of high
beta are years of high residual volatility and the residual's variance keeps its mean; no draw is added. 0, the
default, is off and bit-identical, and the key is inert while the beta state is off; the 0.26.0 sets carry it at the
record's slope, 1.6. On the record (QQQ on SPY, 1999-03-10 on) the yearly log beta and the yearly log of residual
over primary volatility move together, correlation 0.75 and slope 1.60; a world with the beta state alone reads
0.20, with the tie 0.68. The pool's spread on `satellite vol ratio` widens by 26% in `0.26.0-nasdaq` and 30% in
`0.26.0-sp500`. A member's price path and its rows outside the satellite's thirteen are unchanged to the bit. Both
twins.

**A member's placement in the set's member table.** The member table `-worldsetverdict` prints for a 0.26.0 set
carries three more columns after the mechanism columns: `placementReads`, `placementP` and `placementVerdict`, the
member's judge reads pooled (200 histories each), the share of its pooled histories at least as far out as the
record, and `PASS` at 0.10 or more. A member near 0.10 fails single reads often while its pooled reading stands, so
a client that draws one world a member can read placement by member, as it reads realism and mechanism. The earlier
sixteen columns and the 0.25.2 sets' tables are unchanged. Both twins.

**A carried set's digest.** `-worldsetdigest NAME` prints `NAME<TAB>DIGEST`, a 64-bit FNV-1a over the carried set
file's bytes in sixteen hex digits, and `-worldsetverdict NAME` now begins with the line `# set file digest: DIGEST`.
An unreleased name may be re-solved in place, which the name alone does not show; a released name's file never
changes. `-worldsetdraw` and `-worldsetdump` print what they did. Both twins.

**The satellite's beta state.** The world key `satBetaSd` (`-satbetasd`) gives the satellite leg's beta a slow
state: the beta is `satBeta` times exp(b - sd^2 / 2), b stationary with this sd and a half-life of `satBetaHalf`
(`-satbetahalf`, default 3) years, on its own stream. 0, the default, is off and bit-identical, and the half-life is
inert then; the 0.26.0 sets carry it at the record's values (`satBetaSd` 0.195, half-life 3). On the record (QQQ on SPY, 1999-03-10 on) the beta over
successive one-year windows ranges 0.88 to 2.16 with sd 0.278, where a constant-beta leg reads 0.065 from sampling
alone; its year-to-year correlation is 0.79 (a half-life of 3.0 years) and the sd of its log 0.195. A constant beta
makes `satellite beta` and `satellite vol ratio` read nearly the same on every history of a world: across one
world's histories their spread was 0.3 to 0.4 and 0.6 of the record's own resampling spread, and with the state it is
1.3 and 1.0. The price path and every row outside the satellite's thirteen are unchanged to the bit. Both twins.

**The volatility's response, five optional mechanisms.** New world keys shape how a world's volatility answers
its own price; each is off at 0 and bit-identical then; the 0.26.0 sets carry them (all five in `0.26.0-sp500`, `dayAfter` in
`0.26.0-nasdaq`). `volTrack` (with
`volTrackHalf`, `volTrackFall`): volatility falls through a run of rises and, with the fall side open, rises through
a run of falls. `volRho`: a fall raises the next session's volatility and a rise lowers it. `inflLink` (with
`inflLinkLow`): both fade as inflation rises. `eraSd` (with `eraHalf`, `eraReact`, `eraReactCap`): a slow state on
its own stream makes eras differ in how strongly volatility answers the price. `dayAfter`: the session after a
large move is calmer, so the absolute return's autocorrelation at one session falls under its value at two, as
the record's does (0.27 against 0.32, CRSP). Flags are the keys in lower case; the dials' table in
`docs/MarketSimWorlds.md` gives each formula. Both twins.

**Six more ledger rows: the absolute return's autocorrelation by lag, and the response on the modern stretch.**
`abs return autocorr lag 2`, `abs return autocorr lag 5` and `abs return autocorr lag 1 less lag 2` are Pearson's
correlations of the absolute daily log return with itself, read on each set's volatility-state window. The record
reads lower at one session than at two (-0.048 on CRSP, -0.027 on the long tech record, both 1954-2026): the
session after a large move is calmer than the one after it, which a volatility state that only decays cannot show.
`vol loading on falls, modern`, `vol loading on rises, modern` and `drawdown-vol corr, modern` are the three
response rows read on the sessions after 1999-03-10 alone, where the response is stronger than over the whole window
(1.142, -1.212 and 0.781 on CRSP against 0.679, -0.703 and 0.719; 0.868, -0.629 and 0.841 on the long tech record
against 0.572, -0.291 and 0.698). All six are judged by where the record falls among the world's histories, print
with the ledger rows and in `-historyrows`, and are graded by the search's ledger where a row table (`-ledger`)
names them. Fixture `ledgerrows-2026-12-02.tsv`, the 44 earlier rows reproduced. Both twins (`market_sim`,
`record_bands -ledgerrows`).

**The implied vol's own premium.** A world's implied-vol member (`macroIvol`) is its index's conditional volatility
times a premium. The world key `ivolPremium` (`-ivolpremium`) sets that premium for the world; 0, the default, keeps
the broad market's 1.32 (VIX against CRSP) and every earlier recipe's output to the bit. A Nasdaq world needs its own:
a client reads VIX beside the Nasdaq's realised volatility, and on that pair the premium is 0.95 (VIX against QQQ's
forward 21-session realised volatility, 1999-03-10..2026-09-04), not 1.32. The Nasdaq row `macro vol premium` is now
graded against that record (-0.0521 in logs). Both twins.

**The margin on both spreads, and a member's mechanism verdict in the set's member table.** A member of a set must
now clear each bound's margin twice: by its own reads' spread, as before, and by the spread pooled over every
member of the set. One member's 40 reads estimate a spread poorly: a member of `0.25.2-nasdaq` admitted on a low
estimate fails `macro cond concentrates the big peaks` on 2.6% of single reads, where the margin promises 0.5%. The
member table `-worldsetverdict` prints for a 0.26.0 set carries seven more columns after the nine of the collapse
reading: `mechanismReads`, `mechanismClosest`, `mechanismSds`, `mechanismNeed`, `mechanismPooledSds`,
`mechanismPooledNeed` and `mechanismVerdict`. A client that draws one world a member can read mechanism by member,
as it reads realism. The basket's pair-correlation check reads a client's ruler and stays with the client's read. Earlier
sets' tables are unchanged. `-validate -seeds ... -clauserows FILE` writes every bound's clause on every read, which
the pooled spread is taken from. Both twins.

**The S&P set `0.26.0-sp500`.** 59 members: the members of `0.25.2-sp500` with the volatility's response in each (`volTrack` 11.23 with `volTrackFall` 0.033, `volRho` 0.908, `inflLink` 4.12 with `inflLinkLow` 1.39, `eraSd` 0.404
with `eraHalf` 6.66, `eraReact` 1.40 and `eraReactCap` 1.02, `dayAfter` 0.199) and seven dials stepped together on the
set's excess over the floor (`volOfVol` x0.82, `volResp` x0.59, `drawdownVol` x4.43, `declineVol` x0.09, `leverage`
x0.04, `noiseScale` x1.06, `drawdownCap` x0.064), each re-judged at those values, and the satellite's beta state
(`satBetaSd` 0.195) with the residual's tie to it (`satIdioBeta` 1.6), and the macro members' noise (`macroSpreadSd` 0.048, `macroIvolPhi` 0.885); the recipe of the same name is its
member 0, a typical member. Against `0.25.2-sp500` under the release rule the excess over the floor falls from 13.94
to 5.61 and the set misses from six to none: the volatility's response on the whole window and on the modern
stretch, and the absolute return's autocorrelation at one session under its value at two, now hold the record
inside the pool. Three rows are given up: `leverage corr` (the record at the pool's 7th percentile, 43rd before),
`run-up vol ratio` and `up-day vol slope in falls`. The verdict table has 183 rows: member `FAIL` on 2 (`vol-timing
edge pts/yr`, `vol loading on rises, modern`), centre `OFF` on 13, `WIDE` on 1. Kurtosis reads 14.6 at the pool's
median (16.6 in `0.25.2-sp500`). No member is over 0.72 of the collapse allowance; every member clears the mechanism
margin on both spreads, the least room 4.61 own sds against a need of 3.04. The searched ranges now
reach the members: `drawdownCap` to 0.15 (the tightest cap a member holds), `drawdownVol` to 14 and `leverage` to 0.22. Carried in the binary with its verdict and member tables;
`0.25.2-sp500` stays carried. Both twins.

**The Nasdaq set `0.26.0-nasdaq`.** 66 members: members of `0.25.2-nasdaq`, each with `ivolPremium` 0.9492, the
day-after response (`dayAfter` 0.182) and nine dials stepped together on the set's excess over the floor with the
decline's length held (`volOfVol` x0.68, `noiseScale` x1.03, `leverage` x1.84, `volResp` x1.64, `legBreakDepth`
x0.91, `legBreakSize`, `legBreakBack` and `earlyBreakSize` x1.14, `depthMem` x0.88), each re-judged at those values
and clear of the margin on both spreads, and the satellite's beta state (`satBetaSd` 0.195) with the residual's tie to it (`satIdioBeta` 1.6), and the macro members' noise (`macroSpreadSd` 0.048, `macroIvolPhi` 0.885); the recipe of the same name is its member 0. The implied-vol member sits
where VIX sits against the Nasdaq's realised volatility (`macro vol premium`: the record at the 65th percentile of
the pooled histories). The absolute return's autocorrelation at one session now reads under its value at two, as
the record's does (`abs return autocorr lag 1 less lag 2`: the record at the pool's 23rd percentile, outside the
pool without the response), and no row has the record outside the pool's central 95%. One row is given up, `vol
doubling months %` (the record at the 84th percentile, 69th before). The verdict table has 164 rows: member `FAIL`
on 5 (`decline length p50 y long`, `tips vol per duration`, `vol-exit spells a century`, `vol doubling months %`,
`run-up vol ratio`), centre `OFF` on 5, `WIDE` on 2. No member is over 0.70 of the collapse allowance; the least
mechanism room is 3.23 own sds against a need of 2.74 and 2.65 pooled against 2.61. Carried in the binary with its
verdict and member tables (`-worldset`, `-worldsetverdict`, `-worldsetrun`); `0.25.2-nasdaq` stays carried. Both twins.

**The volatility's response is three ledger rows.** `vol loading on falls` and `vol loading on rises` are the
coefficients of the recent falls and the recent rises (exponential averages of the daily log return's two halves,
half-life 21 sessions, over the mean absolute return) in a least-squares fit of the next five sessions' log mean
absolute return on its own last 1, 5, 21 and 63 sessions' and those two: how far volatility rises after falls and
eases after rises beyond what its own past says. `drawdown-vol corr` is the correlation of the close's shortfall
under its 252-session high with the mean absolute return of the last 63 sessions. They are read on each set's
volatility-state window (0.572, -0.291 and 0.698 on the long tech record, 0.679, -0.703 and 0.719 on CRSP, both
1954-2026) and on each history, and judged by where the record falls among the world's histories. The rows print
with the ledger rows and in `-historyrows`, and the search's ledger grades them: a row table (`-ledger`) has to name
them. Fixture `ledgerrows-2026-11-29.tsv`, the 41 earlier rows reproduced. Both twins (`market_sim`,
`market_sim_search`, `record_bands -ledgerrows`).

## v0.25.2 — 2026-11-28

**The set is what to pin.** `docs/MarketSimWorlds.md` opens with it: a release's product is its set of judged
worlds (`0.25.2-nasdaq`, `0.25.2-sp500`, 80 members each), read by `-worldsetverdict` and drawn by `-worldsetrun`;
the recipe of the same name is the set's member 0, a single world.

**A set's draw in one command.** `-worldsetrun F N [BASE]` runs the N worlds `-worldsetdraw F N [BASE]` lists, one
after another, each as `-worldset F -worldindex <member> -seed <seed>` with the rest of the command line, under a
line naming its draw, member and seed. An `-emit` name has to hold `{draw}` (the world's number, zero-padded) and
may hold `{member}` and `{seed}`, so each world writes its own files; `-seed`, `-seeds`, `-worldset`, `-worldindex`
and `-atrelease` are refused beside it. Both twins.

**A set's members against the collapse bound.** `-worldsetverdict NAME` prints, after the row table, one line a
member: its coverage weight, the edge (twice the record's worst year, in log), the reads pooled, the pooled reading
the bound compares with the edge, the histories the bound allows beyond the edge and those known beyond it, and
their ratio, under 0.75 for every member (the largest 0.72 in `0.25.2-nasdaq`, 0.70 in `0.25.2-sp500`). The realism
band `no collapse` is a statement about a member's pooled histories: one read of 200 prints FAIL when two of them are
beyond the edge, which members inside the bound do in a few reads of a hundred. A client grading realism reads this
table, not one read's verdict. Both twins; the tables are `test-data/worlds/NAME.members.tsv`.

**A set's verdict, by name.** `-worldsetverdict 0.25.2-nasdaq` (or `0.25.2-sp500`) prints the carried set's verdict
table and nothing else: one line a graded row, the record against the set's pooled histories three ways. `member`:
the record's percentile in each member's own histories, `FAIL` when more members than chance allows have it outside
their central 99%. `centre`: the record less the pool's median in half-widths of the record's own 5-95% resampling
band, `OFF` beyond 1. `width`: the pool's 5-95% range over the typical member's own, `WIDE` above 1.5, reported
only. A client reads the table in place of designing a test: a pool that passes by being wide shows in `width`, one
centred off the record in `centre`. The three rows that read the longest spell of a kind in the history take the
typical member's own spread as their band (`within-world`), since resampling one record cannot lengthen its longest
spell. `0.25.2-nasdaq` (80 members, 154 rows) reads `FAIL` on 5 rows, `OFF` on 3 and `WIDE` on 3; `0.25.2-sp500`
(80 members, 174 rows) 1, 7 and 1. Both twins.

**The downside gap is a ledger row.** `downside gap vol pts` is the root mean square of the falling sessions' daily
log returns less that of the rising sessions', annualised, in vol points. It is read on each set's sessions after
1999-03-10, where the one-day reversion is read (2.88 on QQQ 1999-2026, 2.45 on CRSP 1999-2026), and on the last
sessions of each history, and is judged by where the record falls among the world's histories. The gap is the modern
record's: the long tech record reads 0.3 over 1954-1999 and 2.5 after. The row prints with the ledger rows and in
`-historyrows`, and the search's ledger grades it: a row table (`-ledger`) has to name it. Fixture
`ledgerrows-2026-11-27.tsv`, the 40 earlier rows reproduced. Both twins (`market_sim`, `market_sim_search`,
`record_bands -ledgerrows`).

**The wings and the valuation dispersion are read as the record is.** The record's valuation measure is Shiller's
CAPE, price over ten-year average earnings; `upper wing months %`, `lower wing months %` and `valuation dispersion`
now divide the price by the fundamental's trailing ten-year mean (over the sessions there are while a path is younger;
the dispersion from the first full window) in place of the fundamental of the session. The dispersion's record is
0.41, the sd of log CAPE on every window of seven decades or more (1881-, 1926- and 1954-2023), in place of the
judgment centre 0.30 set for the unaveraged reading; the wings' records (7.6 / 6.7) are unchanged, and the
fidelity band (0.15-0.55) still reads the price over the fundamental of the session. Over the 95 members `0.25.2-nasdaq` had before its `-recoveryfloor` step the pooled medians read 7.68 / 4.26 and 0.404 against
4.35 / 1.06 and 0.290, the record at the pool's 49th and 71st percentile on the wings (from the 77th and 93rd); on the
`0.25.2-sp500` recipe the record sits at the 39th and 76th percentile of its histories (from the 74th and 96th). The
rows are the binary's, so every world's verdict moves on them; dials and paths do not. Beside each of the three
rows' ratios the verdict prints where the record falls among the world's 100-year histories (`record@`), and the
search's ledger grades the rows as it does every row with a percentile: a row table (`-ledger`) has to name them. Both twins (`market_sim`, `market_sim_search`).

**The S&P's short variance-ratio rungs are graded on 1999-2026.** `variance ratio 20d`, `60d` and `120d` under the
S&P anchors read CRSP 1999-03-11..2026-06-30, the window `return lag-1 autocorr` reads, on the last 27 years of each
history, in place of 1954-2026 at 72 years: the record's short-horizon serial dependence differs before and after the
1990s, as the lag-1 row already recognises (lag-free CRSP reads 1.03, 1.08 and 1.13 over 1954-1992 against 0.79, 0.72
and 0.74 over 1993-2026, apart by 4.5, 3.9 and 2.5 combined sds). The records are 0.786, 0.707 and 0.728 (joint bands
0.68-0.90, 0.55-0.89 and 0.43-1.03) against 0.892, 0.877 and 0.898, which stay in the verdict as a reported record,
never graded. The ten rows left on 1954-2026 keep their records; their joint bands are re-split over ten rows and move
in the third digit (`vol-timing edge pts/yr` −7.53..−0.44 from −7.50..−0.48). The 250-day rung, the three rungs
outside declines and the Nasdaq anchors are unchanged. The anchors are the binary's, so every S&P world's verdict
moves on these rows, `0.25.1-sp500` and earlier recipes included; their dials and paths do not. A set judged on the
1954-2026 rungs needs its members read again. Fixture `recordbands-2026-11-22.tsv`. Both twins.

**A release's sets by name.** `-worldset 0.25.2-nasdaq` (or `0.25.2-sp500`) reads the set the binary carries, as
`-atrelease` reads a recipe: the name always means the carried set, whatever the working directory holds, and it
selects the set's anchors (`-anchors` after it overrides). A path still reads a file; a file of that exact name is
reached as `./0.25.2-nasdaq`. `-worldsetdump NAME` prints a carried set's file and nothing else, for its member count
and `coverageWeight`s. A client installing the published crate or jar can now pin the set its release shipped with.
The two files add about 0.95 MB to the binary. Both twins.

**The depth memory.** Seven dials, off by default and bit-identical off: `-depthmem K` multiplies the
linear vol answer's factor by (1 + K S) / (1 + K M)^`-depthmemnorm`, S a slow average (half-life `-depthmemhalf`
years) of the depth under the 250-session high and M its mean over the path, so volatility follows how deep and how
long the price has been under water. `-depthmempower` makes the remembered depth convex (a 10% correction leaves
little, a deep bust a lot), `-depthmemstd` reads the depth in units of the path's own volatility, and
`-depthmemguard` / `-depthmemguardend` fade the memory out between two log gaps so it cannot feed itself in the
deepest busts. It raises the drawdown-volatility correlation and the persistence of volatility at a year. It needs
`-drawdownvol` above 0, consumes no draw and is not searched; its keys are written in a world's block only while
it is on, after the skew's bear cut. Both twins.

**`0.25.2-nasdaq` with the depth memory.** Every member of the Nasdaq set carries the depth memory (`-depthmem`
1.654, `-depthmemhalf` 0.459, `-depthmempower` 1.523, `-depthmemstd` 0.328, `-depthmemguard` 0.9,
`-depthmemguardend` 1.5, `-depthmemnorm` 0.084) with `-noisescale` at 0.92, `-ampequity` at 0.93 and `-levgain` at
0.9 of their values and `-boomvol` at 1.22 of its. On held-out statistics the correlation of the depth under the
252-session high with the trailing 63-session volatility reads a pooled median of 0.70 against 0.63 (the record's
0.84, at the pool's 92nd percentile from the 98th) and the autocorrelation of absolute returns at 250 sessions 0.071
against 0.046 (the record's 0.148, at the 84th from the 95th); the corrections of 10% run one session longer. The
set (80 members, none using more than three quarters of the collapse bound's allowance) against the 80 it replaces,
on 154 rows by the weighted pool and on three seed sets: the excess over the floor lower by 0.40 to 0.55 (1.28
against 1.69), the whitened surprise lower by 17 to 21, the ledger higher by 0.8 (28.22 against 27.43, all of it in
rows at or under their floor), `log vol sd` given up (0.06 above its floor), no row lost, no set miss; `kurtosis`
at a set median of 11.27 (10.83). Against the 0.25.1 set's 122: the excess over the floor 1.28 against 10.03 (−8.75
[−9.23, −8.17]), the ledger 28.22 against 35.26 (−7.04 [−7.99, −5.61]), the whitened surprise −66.5 [−75.8, −56.0]
at 80 members each. The set's verdict reads member `FAIL` on 5 rows, `decline length p50 y long` among them (the
record outside 7 of the 80 members' central 99%). The recipe is the set's member 0, chosen as a typical member: the
record's placement p reads 0.92 to 0.97 on three seed sets and its `upper wing months %` and `lower wing months %`
8.2 and 7.3 (the record's 7.6 and 6.7). Both twins.

**The skew's bear cut.** One dial, off by default and bit-identical off: `-skewbearcut K` scales the skewed
body's skew (`-noiseskew`) by max(0, 1 - K x the bear state), so daily shocks are skewed in ordinary markets and
symmetric once the bear state has run 1/K of its way. A larger skew then widens the gap between down-day and
up-day size over the whole record without raising the up-day share inside a bear market. The shock stays mean
zero and unit variance and takes the draws it took. The key is written in a world's block only while it is on,
after the early break's, and is not searched. Both twins.

**The early break.** A second break of the first-leg break's form, with its own state and four dials, off by
default and bit-identical off: `-earlybreakdepth D` fires a sale of `-earlybreaksize` in log return when the log
drawdown from the running peak first reaches D on a decline's first leg, spread over `-earlybreakdays` sessions
(default 5) and bought back over `-earlybreakback` (default 12); the two breaks' orders add and neither takes a
draw. Fired at 5% beside a first-leg break at half its size, the Nasdaq corrections of 10% run a median 38 sessions
peak to trough against 53 (the record's 20) with the declines of 20% and the 10-month-average timing row where they
were. The four keys are written in a world's block only while it is on, after the first-leg break's, and are not
searched. Both twins.

**A draw of N worlds from a set.** `-worldsetdraw F N [BASE]` prints one line a world (`draw`, `member`, `seed`,
`coverageWeight`) for the set F, a carried name or a file, each member's share of N in proportion to its
`coverageWeight` so the draw is the weighted pool the set was scored as; each line is the run `-worldset F
-worldindex <member> -seed <seed>`. One world a member, the habit this replaces, sits up to 1.1 of a draw's own
sampling error from the weighted pool on the 0.25.2 Nasdaq set; by weight it stays under 0.15, and 64 worlds in
place of 128 cost a sampling error 1.4 times larger and nothing else. Both twins, their lists identical.

**The search can score the excess over the floor.** `-floor` under `-objective ledger` counts each row's distance
only above its floor, what the read's own histories score as the record (64 of them standing in). A history of a
0.25.2 recipe scores a median 60-68 as its own record against the real record's 28-34, with 137 of the S&P's 170 rows
and 120 of the Nasdaq's 149 under their floor, so the ledger total falls under centring alone. Off by default and
bit-identical off. Rust harness only.

**Fewer up days in a bear state.** Two dials, off by default and bit-identical off, carried by the 0.25.2 recipes alone:
`-bearnews K` scales the news channel's event rate and its compensator by 1 − K × bear, and `-bearflip K` the day
flip's share of the compensator the same way (the lift pays what the flips no longer do, so the mean holds). Bear is
the place of the log drawdown from the running peak between 0.05 and 0.15 times the place of the trailing year's log
return between 0 and −0.10, on the price before the session. The news channel pays for its down jumps with up days;
at full strength on the unsolved 0.25.2 recipes `up-day share in a bear state %` reads 51.9 from 53.4 against the
S&P record's 50.7 and 51.7 from 53.0 against the Nasdaq's 50.3. Both are searched (124 dials; an archive searched
under 122 does not resume). Both twins.

**The policy rate stays at its floor.** One dial, off by default and bit-identical off, on in `0.25.2-sp500`:
`-floorshadow D` carries the policy rule's rate down to D rate points below zero and publishes its positive part, so
a rate at the floor leaves it when the rule's rate recovers and not on a session's noise. At 0.02 on an S&P recipe
`rate floor stays per century` reads 8.8 from 11.4 against the record's 2.8 and `rate floor stay max years` 4.0 from
3.0 against 8.0, with no other row worse by more than 0.02; the effect saturates near 0.02. Searched (125 dials; an
archive searched under 124 does not resume). Both twins.

**The bear state's up-day share in the ledger.** One ledger row, `up-day share in a bear state %`
(`ledgerrows-2026-11-17.tsv`): rising sessions as a percent of the sessions that moved, over the sessions that open
10% or more below the running peak with the 252 sessions before them down, on the volatility-state window. The
records read 50.70 (CRSP 1954-2026) and 50.32 (HiTec + QQQ) against 53.9 and 52.9 over all sessions; the row is
judged by where the record falls among the model's histories. Both twins.

**The run-up's volatility in the ledger.** One ledger row, `run-up vol ratio` (`ledgerrows-2026-11-17.tsv`, replacing
`ledgerrows-2026-11-02.tsv`; the 38 earlier rows unchanged): the root mean square daily log return of the sessions
that open within 10% of the running peak with the 252 sessions before them up more than 0.15 (log), over that of
the other sessions that open within 10% of the peak, on the volatility-state window. The records read 1.018 (CRSP
1954-2026) and 1.179 (HiTec + QQQ); the row is judged by where the record falls among the model's histories. Both
twins.

**A random stream is the same on every platform.** The normal sampler's tail draw (about 1 in 3,900) took its
logarithm from the platform's math library, which on Windows differs from Linux's in the last digit on some inputs.
It now goes through `ln_1p_strict` (Rust, moved to `numpy_rng` and re-exported from `market_sim`) and
`StrictMath.log1p` (Scala), equal to the bit, so a Windows and a Linux build print identical history rows. Against
0.25.1 a path can differ in its last digits (4 of 80 hundred-year histories on Windows, at most 7e-13 relative; the
`-validate` text unchanged). The depth rows' random-walk share (`equity d5 / d10 / d20 vs real`) takes its
exponential from the deterministic `exp_det` in both twins, where the platform's left the twins an ulp apart.

**`0.25.2-nasdaq`: more volatile run-ups, fewer up days in a bear state.** The 0.25.1 Nasdaq recipe re-solved
locally on the excess over the floor, with the boom's volatility (`-boomvol` 0.28 between `-boomvollo` 0.24 and
`-boomvolhi` 0.49) and the bear state's dials (`-bearnews` 1.0, `-bearflip` 0.93) searched and both vol coupling
rows and the bear state's up-day share held, with the satellite's relative cycle on (`-satcyclesd` 0.0003,
`-satdrifthalf` 0.2, `-satlevelhalf` 0.5), `-ratespeed` 10, and `-volpull` and `-policygrowth` off, and with two
steps applied by the same amounts in every member: eight dials (`-depth`, `-drift`, `-newsrate`, `-noiseskew`,
`-ampequity`, `-drawdownvol`, `-bustamp`, `-policygrowth` off) fitted on the judged members' ledger rows to lower
the set's excess over the floor, then nine (`-newsrate` +0.42, `-bearnews` +0.061, `-newsrevert` +0.083,
`-recessreprice` +0.046, `-recesstransient` −0.068, `-legbreakdepth` −0.014, `-drift` +0.006, `-easing` +0.007,
`-newssize` +0.001) to bring `up-day share %` back to the record, each dial's amount kept where its measured
effect left `up-day share in a bear state %`, `sma10 decline avoided %` and the volatility's response to falls
where they were. The recipe is member 0 of the set (`-depth` 17.5, `-drift` 0.154, `-newsrate` 2.31, `-noiseskew`
0.85, `-ampequity` 0.96, `-drawdownvol` 2.20, `-bustamp` 0.191), its `up-day share %` 54.6 against the record's 54.8. Every member carries
the early break (`-earlybreakdepth` 0.05, `-earlybreaksize` 0.04) beside its first-leg break at half the size
(`-legbreaksize` 0.055 in the recipe): over the set's worlds the corrections of 10% run a median 38 sessions peak to
trough against 53 without it (the record's 20), the declines of 20% keep their length and `sma10 decline avoided %`
stays where it was. Every member carries the ordinary daily shock's skew at `-noiseskew` 0.85, eased in the bear
state by `-skewbearcut` 2, and its leverage gain (`-levgain`) at three quarters of the solved value: downside
volatility's gap over upside reads a set median of 2.14 vol points against 1.33 without them (the record's 2.87)
and `kurtosis` 10.83 against 11.30 (the record's 9.55), with `up-day share in a bear state %` and the corrections'
length where they were. Every member carries `-recoveryfloor` at 0.6 of its solved value (0.052 in the recipe):
read on the fundamental's ten-year mean, `lower wing months %` has a pooled median of 5.24 against 4.26 without it
(the record's 6.7, at the pool's 62nd percentile from the 71st), `upper wing months %` 8.25 (the record's 7.6, at
the 46th) and `valuation dispersion` 0.419 (the record's 0.41, at the 47th); on held-out statistics the corrections
of 10% run half a session longer and the volatility's loading on falls reads 0.01 lower (0.54 against the record's
0.88). Its set, `0.25.2-nasdaq.json` (80 members, the members of two set
stages each judged where the steps, the early break, the skew and the recovery floor put it, none using more than
three quarters of the collapse bound's allowance), against the 0.25.1 set's 122 on 150 rows by the weighted pool: the
excess over the floor 1.69 against 10.68 (−8.99 [−9.44, −8.41]), the ledger 26.95 against 35.45 (−8.49 [−9.63, −7.04]),
the whitened surprise −49.7 [−58.2, −39.7] at 80 members each, `up-day share %` at a set median of 54.51, `run-up vol
ratio` inside the pool (11.4% of it at or above the record, from 0.8%), `up-day share in a bear state %` inside it
(11.6% of it as low as the record, from 1.1%), no set miss. The release tests pass. The Nasdaq set grades `macro cond
lag` on NDX 1990-2026 (−49 sessions, 37 years) in place of QQQ's four-episode median (+101); the record sits between
the 37th and the 56th percentile of every member's histories. The recipe and the set are Rust's (`market_sim`); the
Scala twin's recipe still carries the solved `recoveryFloor`.
`0.25.1-nasdaq` and its set stay as published; pin `0.25.2-nasdaq` in its place. Both twins.

**A run-up is more volatile.** Three dials, off by default and bit-identical off, carried by the 0.25.2 recipes alone:
`-boomvol K` scales the equity noise and the vol regime's multiplier by exp(K × share), share the place of the
trailing 252 sessions' log return between `-boomvollo` (0.15) and `-boomvolhi` (0.45). The Nasdaq record's near-peak
time is 30-45% more volatile with the year's return above +30% than otherwise and the worlds' was equal; the S&P
record shows no such gap. All three are searched (122 dials; an archive searched under 119 does not resume). Both
twins.

**A margin may settle at its first look.** `-marginlook S` on a `-validate` over 40 reads stops at 16 when every
clause clears by S sds and the pooled collapse share is inside 0.85 of its bound, and reads all 40 otherwise; off
without the flag. Both twins.

**`0.25.2-sp500`: both vol coupling rows inside the pool, more volatile run-ups, fewer up days in a bear state.**
The 0.25.1 S&P recipe re-solved locally on the excess over the floor, with the equity amplifier's dials, `slowLev`,
the first-leg break, the boom's volatility and the bear state's dials searched (`-ampfast` 0.38 at 3.8 sessions,
`-ampwhole` 0.53, `-ampequity` 0.55, `-slowlev` 1.04; the break at depth 0.036, size 0.050, 12 sessions, bought back
over 67; `-boomvol` 0.59 between `-boomvollo` 0.10 and `-boomvolhi` 0.30; `-bearnews` 0.80, `-bearflip` 0.5) and both
coupling rows, the bear state's up-day share and `run-up vol ratio` held, and
with the satellite's relative cycle at `-satcyclesd` 0.0002, `-trendshare` 0.24, `-newsrevert` 0.71,
`-spikeneg` 0.84, `-floorhold` 0.125, `-boomlen` 16, `-bustamp` 0.22, `-slowperm` 0.54 and `-floorshadow` 0.027,
and `-jumpskew` 1.29, `-jumpvar` 0.12, `-recoveryfloor` 0.16, `-recesslen` 1.14, `-recessnews` 1, `-recessspread` 0.15 and `-slowbeta` 0.68: twelve dials stepped by the same amounts in every member, the step fitted on the judged members' ledger
rows to lower the set's excess over the floor. Its set, `0.25.2-sp500.json` (80 members, member 0 the recipe, each
member judged where the step put it under the 1999-2026 short rungs and using at most three quarters of the collapse
bound's allowance), against the 0.25.1 set's 90 on 170 rows: the excess over the floor 3.43 against 7.36 (−3.92
[−4.41, −3.09]), the ledger 35.07 against 35.57 (−0.51 [−1.56, +0.54]), the whitened surprise −65.3 [−76.8, −55.4]
at 80 members each, `vol coupling monthly corr` at 11.7% of the pool beyond the record (1.9%) and `vol coupling
quarterly corr` at 3.4% (2.3%), no set miss. On fresh seeds the members nearest the bound read 0.54% of histories
beyond it against the 0.5% allowed, which is why they are left out. `0.25.1-sp500` and its set stay as published; pin `0.25.2-sp500` in its place. Both twins.

**The search steps a few dials at a time and can price a held row.** `-subset P` steps each free dial of a
proposal with probability P (at least one) and keeps the rest at the parent's value; `-holdprice W` adds W times a
`-hold` row's distance past its bar to a read's score in place of refusing the candidate. Both off by default and
bit-identical off. From a recipe at its plateau, 12 of 12 first candidates were feasible under `-subset 0.08
-holdprice 20` against 2 of 11 without. Rust harness only.

**The search takes a step size per dial.** `-steps NAME=K,...` multiplies the named dials' mutation sd by K (in
(0, 4]) and leaves the rest at `-sigma`; off by default and bit-identical off. A set search spends most of its
children on gate failures that a few dials' steps cause: of 480 children around a Nasdaq recipe, 21.7% passed every
gate and 16 entered the archive; under `-subset 0.3` 56.5% and 100; under `-subset 0.3 -steps
termVol=0.25,brkVol=0.25,ampFast=0.5,recessSize=0.5,noiseScale=0.5` 64.6% and 156. Rust harness only.

**A one-year run no longer panics under overflow checks.** A history too short to form one sector momentum spread
(`-years 1` on `0.25.1-sp500`, and on `0.25.1-nasdaq` with `-emit`) took the sample sd of an empty list and
subtracted from its zero length: exit 101 in a build with overflow checks on (a dependency built in dev), `NaN`
rows in a release build. The sample sd now reads `NaN` under two values in both twins, so the rows print `NaN`
in every build and a client needs no `overflow-checks = false` override for the crate.

**The equity amplifier answers a decline within the week.** Four dials, off by default and bit-identical off, carried
by the 0.25.2 recipes alone: `-ampfast` adds to the spiral's stress state (half-life 17 sessions) a second state of the
same one-sided signal at `-ampfasthalf` sessions (5); `-ampwhole` reads a share of that signal on the session's whole
printed loss in place of the market step's own return; `-ampequity` scales the equity spiral's gain over `-stress`,
which the bond markets keep. All four are searched, and `slowLev` with them (119 dials; an archive searched under 114
does not resume). Both twins.

## v0.25.1 — 2026-11-14

**The collapse bound.** A world may not end its market: at most one history in 200 may hold a 252-session log
return beyond twice the record's worst (`Anchors.worst_year`: the S&P's -1.03, the year to June 1932, the edge a year
at -87%; the Nasdaq's -1.20, the year to September 2001). The gate `no collapse` is in the realism class and is read
once on a membership's pooled histories, in the search as in `-validate`: a single read of 200 histories sets one
aside and cannot tell a world that collapses once in a hundred from one that never does. Medians and placements do
not see such histories, and both earlier 0.25.1 recipes held them (the S&P's bound history at -2.44 against the edge
-2.06). The report prints the bound's history, the edge and the read's worst year.

**Two ceilings hold a world inside the bound.** `-slowcap` bounds the slow vol state's lift of the price's vol (the
state passes unchanged below zero and through a smooth ceiling above, its mean restored); `-drawdowncap` bounds the
drawdown's gap in the vol's answer to it the same way. Both are 0 when off, bit-identical, written in a world's block
only when on, and searched with the families they bound. The collapses were the slow state and, on the Nasdaq, the
drawdown term compounding without limit; with the ceilings the ledger pays nothing for the bound.

**The give-back in a burst.** `-burstback B`: in a volatility burst a session gives back part of its move in the
next one, the share B x (b - 1), b the session return's fast sd over its slow sd, capped at 0.5; 0 is off and
bit-identical, and the key is written in a world's block only when on. The record's daily reversal since 1999 (lag-1
-0.08) lives in its bursts: 18% of a move given back in the months whose volatility is 1.5 times the quarter before,
4% outside them.

**The first-leg break.** On the Nasdaq record 85% of the declines of 20% reach 20% on their first leg, before any
rally of 8% off the low. `-legbreakdepth D`: when the log drawdown from the running peak first reaches D on a
decline's first leg (no 8% rally off the low since the peak, no break since it), a sale of `-legbreaksize` in log
return starts the next session, spread evenly over `-legbreakdays` sessions and then bought back evenly over
`-legbreakback` sessions; no sale starts while one or its buy-back runs, and the mechanism takes no draw. The depth
at 0 is off and bit-identical; the size is 0 and the sessions 10 and 75 when off, inert until the depth is on, whole
sessions (the fraction dropped) and at least 1 then. The four keys are written in a world's block only while the
break is on, and searched (depth 0-0.25, size 0-0.20, days 3-30, back 20-250), the last four dials of the search's
table, which now holds 114. `0.25.1-nasdaq` and its set carry it (depth 0.157, size 0.099, 9 sessions, bought back
over 70).

**The ledger's rows weighted.** The set score weights the rows (the `weight` column of `-ledger FILE`): half by a
row's independence of the other rows, half by its measured share of what a history gives a strategy that times the
market, rotates between categories, draws an income or holds; each weight between 0.25 and 4, their mean 1, the same
in both worlds, measured on the two 0.25.1 sets. Every figure below is read under those weights.

**The 0.25.1 recipes and sets re-solved under the bound.** `0.25.1-sp500` is member 0 of a 90-member set, `-slowcap`
3.59, `-drawdowncap` 1.01, `-spikeneg` 0.59, `-burstback` 0.5 and the sector channel at 40 legs; `0.25.1-nasdaq` is
member 0 of a 122-member set, `-slowcap` 2.57, `-drawdowncap` 0.76, `-spikeneg` 0.15 and the first-leg break; every
member inside the bound. Against the published 0.25.0 sets, read under this simulator: the S&P 64.90 to 37.15, -27.75
[-29.35, -24.79], the whitened surprise unchanged (-11.0 [-25.6, +2.8]), both sets at ten sector legs against the
ten-industry record; the Nasdaq 51.83 to 30.07, -21.76 [-24.01, -19.99], the whitened surprise -28.0 [-48.1, -15.5].
At 40 legs against the 40-industry record the S&P set reads 31.31, against 37.15 for the same members at ten legs
(-5.84 [-8.07, -5.24]), and 31.54 with the six long sector rows counted. The release rule's three tests pass on both sets against 0.25.0. 58 of the 60 published S&P
members and 34 of the 38 Nasdaq members fail the bound. The S&P set returns `real yield change vs inflation corr` to
its pool; the Nasdaq set that row, `vol coupling monthly corr`, `z beyond 3 sds %`, `z beyond 4 sds %` and `vol
doubling months %`. Known gaps (the record outside the central 95% of the pool; share of histories at or beyond the
record, 2.5% the line): the S&P set on `vol coupling monthly corr`, 0.22% in 0.25.0 to 1.72%, and `vol coupling
quarterly corr`, 3.03% to 2.24% (the record below the pool on each: the model's losses lift its vol less than the
record's do). The Nasdaq set has none: the break returns `decline length p50 y long` to its pool (3.14% of histories
at or beyond the record).

**`Path::price_returns` on a path built without its kept returns** computes them from the price; it recursed without
end.

**The readers' log is the same bits in both twins.** Every natural log a reader takes of a finished path goes through
`ln_strict` / `lnStrict`: fdlibm's algorithm, equal to `StrictMath.log` to the bit and under one ulp from the platform
log, with `test-data/ln-parity` holding both twins to it. Full-precision readings (`-historyrows`) now agree between
the twins except where the normal sampler's tail draw differs (the platform `log1p`, kept for the NumPy stream).
Emitted paths are unchanged and `-validate` prints the same text on the 0.25.1 recipes; the simulation keeps `ln_det`.

**The sector channel at 40 legs, with a trend that ends and a share count.** `-sectorchase` carries a share of a
leg's relative return over the past year into its drift over the next (the record's industry trend is flat over
months 2-12 and stops at a year, which the AR(1) drift cannot give); `-sectorlevelhalf` pulls a leg's level toward
the legs' mean; `-sectorflow` gives each leg a share count, emitted as `logShares1..K` beside `logSector1..K`, that
follows the past year's return and whose three-year growth lowers the leg's drift (in the record an industry's
three-year capital flow lowers its next three years' relative return beside its own past returns, t -2.9);
`-sectorbreadth` makes a share of the legs' idio variance common. All four are 0 off, bit-identical and written in a
world's block only when on. `0.25.1-sp500` carries 40 legs (the legs reach no price), read against the 40
industries of French's 49-industry file with a full history (`sectors-2026-11-12.tsv`; `record_bands -sectors`
prints the table `industries40`, and with `-block` the graded rows' resamples on the ten industries or, with
`-legs 40`, on those 40, `-reads FILE` writing them). A judged read costs 31% more at 40 legs. The emit schema
stays 32: a file with the four dials off is byte-identical to the file before them. Earlier recipes keep ten legs
and the ten-industry record.

**Six sector rows for a strategy that follows money between sectors**, graded on a 40-leg channel:
`sector strength months 13-24` (record -0.0095) and `sector strength months 61-120` (-0.0249), the rank correlation
of the legs' returns that far back with the month's; `sector xs sd 10y / xs sd` (11.5887), the legs' 10-year
spread over their monthly one; `sector flow persistence 1y` (0.2256), `sector flow after return 1y` (0.0513)
and `sector return after flow 3y` (-0.0405), rank correlations on the legs' share counts, absent while
`-sectorflow` is off. Records in `sectors-2026-11-13.tsv`; bands from `record_bands -sectors DIR -block 5040
-legs 40` (20-year blocks, which the rows' look-back needs). The S&P set holds the record inside its pool on all
thirteen sector rows, between 39% and 56% of histories below the record.

**The sector legs' shape.** Four dials read on the record's 40 industries. `-sectorbetalift` is added to every
leg's beta, so the legs' mean beta is 1 + the lift (the industries' mean beta is 1.06). `-sectoridiospread` is the sd
of a leg's log idio scale, drawn once a path, correlated 0.40 with the leg's beta draw and normalised to mean square
1 (the industries' idio sds vary with a coefficient of variation of 0.27 and correlate 0.40 with their betas).
`-sectoridioflat` is the share of the idio's vol held at the vol state's running rms: the idio's vol is
ref^flat x state^(1 - flat), where at 0 it rides the vol state whole (the industries' month-to-month cross-sectional
dispersion has a mean 0.91 of its rms). `-sectorbetanoise k` adds k^2 x the primary's squared session return to a
leg's own idio variance. Each is 0 off, bit-identical and written in a world's block and the sidecar's sector block
only when on; the spread takes its draws, after the legs' other draws of the path, only when on. `0.25.1-sp500`
carries lift 0.06, spread 0.25, flat 0.3 and noise 0.43 with idio 0.735, chase 0.245 and breadth 0.063 (level
half-life 8 years, flow 0.085; at a half-life of 12 the legs' 10-year spread stands 8% above the industries' for
their monthly one). The legs reach no price.

**The rate floor's stays.** Two rows read the floor's shape, which the two floor shares cannot: `rate floor stays
per century`, how often a stay of three months or more under 0.50% starts, and `rate floor stay max years`, the
longest one. The record's floor time is two stays, 2008-12..2016-12 and 2020-03..2022-05 (DFF on the equity's
session dates: 2.78 a century and 8.0 years on the S&P window, 7.30 and 8.0 on the Nasdaq's; every other crossing
is a flicker of days, all before 1963); the S&P recipe's is 8.3 dips a century, the median history's longest 3.7
years, the same 15% of sessions. The rows' band is the stays' own resample, the count a Poisson draw at the record's
rate and each length a draw from the record's stays, since no block of sessions carries an eight-year stay (a
one-year block bootstrap reads nine stays a century on the record itself). `record_bands -ratestays`;
`recordbands-2026-11-08.tsv`.

**The inflation pulse's other side.** `-spikeneg` is the share of the spike channel's arrivals whose pulse is
negative, the sign a draw on the spike's own stream only while the share is on (0 is bit-identical). The fiat era's
deflations are energy collapses, not regimes: the price level falls one to two percent over a few months (2008-09
after a 5.5% peak, 2014-15) and the year-over-year rate sits below zero for five to twelve months. A negative pulse
does that, the policy rate follows it down and the breakeven's estimate swings below with it; the deflation regime
(`-deflprob`, a target below zero held for years) reads 23 months against the record's longest 8. Searched 0-1,
written in a world's block only when on. The S&P recipe carries it at 0.62 and reaches the three deflation rows
and the rate floor share with it.

**The fiat era's rows.** Two graded rows spanned a monetary regime break and graded the model's one regime
against the other. `bond stress share %` is read on the DGS20 par bond since 1983 (0.04%; 1.81% in 1962-1982, the
reserve-targeting years), with `bond stress spells per century` and `bond stress spell max sessions` beside it, and
the 1962-2026 read reported. `cpi deflation share %` (the year-over-year rate below zero) is read on CPI-U 1954-2026
(2.6%; 30.4% in 1913-1953, the gold standard's slides), with `cpi deflation spells per century` and `cpi deflation
spell max months` beside it and `cpi 4%+ spells per century` on the same window, and the century read reported. Read
so, the model's bond passes the stress rows and its deflation fails on shape: four-year regimes against the era's
five-month dips.

**The bond stress share reads the model as it reads the record.** A history's `bond stress share %` is
`bond_stress_share` on its own bond returns, the reconstruction the DGS20 par bond is read with; the spiral's
internal index, which standardises the step's return by the step's own scale and never sees the yield repricing
added outside the step, read an order of magnitude above it on the same path (0.18-0.57% against 0.00-0.02% on the
S&P recipe) and stays a diagnostic (`mean_bond_stress`). Read consistently, the model's bond has no stress spells of
the record's kind; the row's record and its window are unchanged.

**One inflation expectation across the legs.** `-yieldanchor` is the share taken out of the gap
between the market's inflation estimates carried whole in the ten-year yield and carried at
`-expanchor` in the breakeven; at 1 the two legs price one expectation and the real yield (the
ten-year yield less the breakeven) holds no inflation surprise, only the slow means' drift. The
record's real yield moves with policy, not with the print: DFII10's monthly change against the
month's CPI-U inflation reads 0.11, where the two-expectation form reads a median 0.58 (0.35–0.76
over the 0.25.0 S&P set's 23-year histories). Searched (0–1), written in a world's block only when
on; 0 is bit-identical, and inert while `-expanchor` is 1. Three real-side rows grade it
(`tips-2026-10-29.tsv`, replacing `tips-2026-10-11.tsv`): `real yield change vs inflation corr`
(0.11) on DFII10 and CPI-U 2003–2026 in both sets, and `real rate ex post share below 0 %` and
`real rate ex post p10 %` on DFF less CPI-U over each set's rate window (35% and −2.0 on 1954–2025,
60% and −3.2 on 1999–2025). The breakeven's change sd stays an era row of the S&P set.

**The bond's vol regime under inflation pressure.** `-termpress` scales the term state's innovation
by `1 + termpress × max(pressure, 0) / 0.05`, the pressure in rate units, so at 1 a ten-point
pressure triples the ten-year yield's innovation and the long bond's vol with it, and `-termvol` is
the calm era's innovation. The record's par bond averaged 4.9% annual vol over 1962–78 and 14.7%
over 1979–82 (yield-change vol 45 and 202 bp a year), and three in four of its stressed sessions
(`bond stress share %`) fall in October 1979–April 1980 at 10–12% yields after a six-month rise of
one to three points. Under this tie the model's stressed sessions fall in inflation regimes nine
times in ten on the S&P recipe and six in ten on the Nasdaq's, where a vol state on the term
innovation's own stream puts them at random and costs the judge on both worlds; the long bond's
year-to-year vol variation (sd over mean of the calendar years' vol) is 0.32 on the S&P recipe
against 0.24 without the tie and the record's 0.45. Searched (0–4), written only when on; 0 is
bit-identical. The row's level (0.66 on 1962–2026) is one event, the 1979 shift of the vol regime
after seventeen calm years, and no multiplier on the pressure reaches it without losing the bond
vol rows: the S&P recipe reads 0.18 against the 0.25.0 recipe's 0.15, and the S&P set leaves the
record at the 97.5th percentile of its pooled histories, the 0.25.0 set's 97.2nd.

**The era rule reaches the bond stress share.** The Nasdaq set reports `bond stress share %`
instead of grading it: on its 1999–2026 rate window the record reads 0.06 from one four-session
episode, too thin to band, as the S&P set reports the TIPS era's breakeven rows. The S&P set grades
it on the 64-year record. A set's era rows leave its search objective, its membership units and its
band gates together (`fit_targets`); `-validate` lists them under the rows reported, not graded.

**The leverage hazard: engagement a mechanism row, the level a placement row.** `macro cond
concentrates the big peaks` passes above 1.1×, clear of a decoupled panel's 1.00 (±0.023 a read at
200 × 100), in place of the four references' smallest hazard floored to 1.4×: a level bound in the
mechanism class failed worlds whose leverage plainly concentrates the big peaks, a world at QQQ's
own 1.44 on one read in thirty. The level is the placement row `macro cond hazard`, each
history's quarter-horizon hazard against the set's record (CRSP's 2.72 over 36 years, QQQ's 1.44 over
27), a history without a 20% peak lacking the record's event. The S&P recipe places the record at
the 92nd–96th percentile of its histories, the Nasdaq's at the 46th–57th.

**The margin.** Four reads of four pass a world that fails a bound on one read in ten two times in
three, so a set's members are now also read on 40 fresh seeds and must clear every bound by the
margin: each clause's mean clearance over the reads, a read outside its bound counting negative, at
least 2.74 of their sds, Student's t prediction of the next read, so a member fails a bound on under
0.5% of a consumer's reads. Every gate is its clauses, each a reading and the interval it must sit
in, with its verdict unchanged. From 16 reads `-validate -seeds` decides the classes by the margin
alone (failing any of 40 reads would refuse a world at the 0.5% tail 18% of the time; at four
reads the margin would ask 6.53 sds), prints each class's closest clause and every clause short of
it (`THIN`), and ends `membership over N reads` with `by the margin`.

**The mechanism bounds audited.** Every mechanism bound sits clear of what the world reads without
the mechanism, by three sds of that reading's noise at 200 × 100, or holds the noisiest member by
the margin. `bonds rally in growth shocks` reads the bond's move over the equity's 15% declines net
of the bond's own drift (its mean session log move over the path times the decline's sessions) and
passes above 0.5: the gross move is carry over the decline on a bond with no link to the equity
(5.6 on the S&P recipe's world with every link off, 2.9 on the Nasdaq's, against the old floor of
3.0), while a bond read against a sibling path's declines nets −0.05 to 0.18 ±0.10. The gross level
stays the placement row `bond crash at 2% infl`; `-validate` prints both. The correlation flip's
rise above the calm correlation is 0.10 (was 0.15; the unlinked legs read 0.03 / 0.05 ±0.003, and
the level is the placement row). The worst sessions' overnight gap share must exceed all sessions'
by 0.015 (null 0 ±0.005 / ±0.008 a read), and the sector's and basket's worst-decile pair
correlation the middle decile's by 0.05 (null 0 ±0.013). The conditions index's build-up passes
above 0.60 (was 0.55; a decoupled panel reads 0.54 / 0.51 ±0.02, on which the old bound sat). The
valuation spread's stationarity band is ±0.25 (was ±0.20; a stationary world's read sd runs to
0.095, which the old band made a 3% failure rate per read). Sound as they stood: the inflation
slope (−0.5; the unlinked legs −0.15 / −0.29 ±0.07), the disasters, the hazard, the valuation
cycle's engagement and the gap's stationarity.

**The vol process in the ledger.** Seven ledger rows (`ledgerrows-2026-11-02.tsv`, replacing
`ledgerrows-2026-10-22.tsv`; the 29 earlier rows unchanged) grade the daily return decomposed
into a standardized innovation and a volatility level, each on its own, so that a world cannot buy
the level's persistence with the innovation's size or hide a tail count under one kurtosis: the
0.25.1 S&P recipe reads the record's kurtosis (20.3 against 20.5, the largest session's statistic)
with 113 sessions a century beyond 5% against the record's 85 and three times its 10%+ sessions. The
innovation z is the session's log return over the sample sd of the 21 sessions before it:
`z beyond 3 sds %` and `z beyond 4 sds %`. The level is the coupling's log rms over whole 21-session
blocks: `log vol sd`, `vol doubling months %` (blocks whose level rose ln 2 or more over the block
before) and `sessions beyond 5% a century`, one family with the innovation's two, judged by the
record's one-year-block band; `log vol autocorr 1m` and `log vol autocorr 12m` their own family
judged by where the record falls among the model's histories, since a one-year block resample
breaks the blocks' order and its band is the no-persistence null. What they read on the 0.25.1
recipes at 200 paths by 100 years (record in parentheses): S&P `z beyond 3 sds %` 1.25 (1.44),
`vol doubling months %` 3.0 (3.7), `log vol sd` 0.42 (0.46), `log vol autocorr 12m` 0.15 (0.24);
Nasdaq `z beyond 4 sds %` 0.19 (0.34), `z beyond 3 sds %` 1.00 (1.34), `vol doubling months %` 2.1
(3.7), `sessions beyond 5% a century` 367 (253), `log vol sd` 0.43 (0.44). The model's large
sessions arrive where the level is already high; the record's arrive more often from calm. Both
twins; `record_bands -ledgerrows` writes the family; the ledger table (`tmp/rulers/ledger-rows.tsv`)
carries the rows' scales, votes and knees from `record_bands -scales`. Ledger scores are not
comparable across this change: re-score, the rows being seven more.

**The `bar volume vs range` row reads one statistic on both sides.** The Nasdaq record's volume
carried QQQ's 2:1 split of 2000-03-20: Yahoo's volume is in the shares of its day, so ln volume
stepped by ln 2 across the 126 sessions until the trailing median caught up, the dot-com break's
widest ranges, and the row read a co-movement the market never had. The volume rows are
re-measured on the split-adjusted series (`bars-2026-11-02.tsv`, replacing `bars-2026-09-01.tsv`;
the price rows and the `const` rows unchanged): `volCorrRange` 0.56 → 0.49, `volSd` 0.417 →
0.416, the ungraded `volCorrAbsR` 0.44 → 0.39 and `volCorrVol21` 0.35 → 0.28. On the model's side
the row correlated the raw log volume with the range where the record's convention is ln volume
less its trailing 252-session median, the first 251 sessions dropped; the median removes the
volume's slow movement with the vol regime, and so the raw reading sat 0.07 above the
convention's on every world (`detrended_log_volume`, now the row's and the bars anchor tests'
series; the sd moves under 0.002). Fixed on one side alone the row swings to the 55th percentile
or to 0; fixed together, the 0.25.1 Nasdaq recipe reads 0.55 against the record's 0.49, the record
at the 6th percentile of 3,200 histories over sixteen seeds, where it was: the model's volume
follows the range more tightly than QQQ's, now a gap of the model's rather than of the ruler's.
The recipe's `vol_idio`, fitted to the old pair, is refitted on the corrected one and stays at
0.27: the volume sd sits at the record and any rise of the idio costs that row more than the
correlation gains (the two rows' summed CRPS 0.68 at 0.27, 0.99 at 0.30, 2.0 at 0.34). The S&P
row's model side falls by the same 0.07 to 0.52 against SPY's unchanged 0.54, the record at the
71st percentile.

**The search's candidate log carries the rows.** Under the ledger objective `cands.tsv` now holds
every evaluated candidate's ledger vector, `crps:ROW`, `sign:ROW` and `model:ROW` per table row
after its dials (NaN on a rejected read), where the archive held them for admitted members only:
the data a surrogate of the rows over the dials is fitted on.

**The search's cost is path-years.** A run's cost is the paths times the years it simulated, summed over
every read a generation makes (the children's full reads, the race reads, the members' re-reads and the
paired-noise reads); `gens.tsv` records each generation's by kind with its wall time beside, and the
checkpoint carries the run's total as `pathYears`. Wall time is reported, never compared: it moves with
whatever else the machine runs.

**The state profile in the ledger.** Two more rows, their own banded family in the same fixture,
read where the innovation's large sessions fall in the vol state and how high the state runs,
which the unconditional tail rows cannot see: `z beyond 3 sds calm/high`, the sessions ranked by
the trailing 21-session sd, the share beyond 3 sds among the lowest three tenths over the share
among the highest three tenths (each count plus a half); and `vol state p99 %`, the trailing sd's
99th percentile by nearest rank, annualised. The record's large sessions are relatively largest
in calm months (S&P 3.1, Nasdaq 3.0) and its state tops out at 45% on the S&P (68 on the long
tech record); the 0.25.1 S&P recipe reads 2.2 and 53, its surprises scaling with the state and its
crises running hotter on the same state distribution below them, a shape no dial was moved for
because no row read it. Ledger scores are not comparable across this change either.

**The cycle's increment in the vol state (`-cyclevol`).** The valuation cycle's daily innovation
was a constant-sd Gaussian component of the return, 0.33% a session and 9% of the daily variance
on the S&P recipe (0.26% and 2.6% on the Nasdaq's): a floor under the vol level that thinned the
standardized return's tail and damped the level's doubling, and the cause the vol-process rows
named. `-cyclevol P` multiplies the innovation by the session's conditional diffusion sd (the
session sigma's factors × the spiral's amplification) over its four-year rms, to the power P; at
1 the multiplier's mean square is 1, so the swing's stationary sd is preserved and the cycle
re-rates in the vol state the rest of the return arrives in. On the S&P recipe at 1 the four rows
move to the record together (`z beyond 3 sds %` 1.25 → 1.36 into its band, `z beyond 4 sds %`
0.35 → 0.41, `log vol sd` 0.42 → 0.465, `vol doubling months %` 3.1 → 4.0, records 1.44 / 0.37 /
0.46 / 3.7) with the wings, the dispersion and the stationarity row unmoved, where lowering the
cycle's amplitude to the same rows loses the wings (4.8 → 3.5 and 1.6 → 0.9 months against 7.6 and
6.7); the one new band miss is `clustering lag 1` (0.33 → 0.36, band to 0.35), which the recipe's
re-solve returns to its band. Inert on the Nasdaq recipe. It does not move the sessions beyond 5% a
century, the level process's tail. The power is the recipes' convention at 1 (a probe dial, set and
never searched; the world key `cycleVol`, written only when on); 0 is bit-identical, so every
earlier world reads as before.

**The 0.25.1 recipes and sets.** `0.25.1-sp500` and `0.25.1-nasdaq` are the 0.25.0 recipes
under the one-expectation form (`-yieldanchor` 0.73 / 0.63) and the vol regime (`-termpress`
1), re-solved around them: on both, the expectation's anchoring, the calm vol, the CPI noise
exponent, the policy rule's growth weight, the rate's mean and the refuge; on the S&P the term
premium and the bond's news and slow legs; on the Nasdaq the breakeven premium's innovation,
the yield's beta, the vol feedback and the leverage gain. Every dial that read no worse at the
0.25.0 value returned to it. On the judge's seeds and the 29-row ledger 39.2 against the 0.25.0
S&P recipe's 46.5, and 34.4 against the 0.25.0 Nasdaq recipe's 42.8 with the era row reported;
membership p 0.94 / 0.91, every class passing on every read, and by the margin on 40 more (the
closest clause, the valuation spread's stationarity, 5.6 and 4.8 sds clear). The S&P recipe
then carries the cycle's increment in the vol state (`-cyclevol` 1) with the spiral's stress
and the jump family re-solved around it (`-stress` 3.03, `-jumpvar` 0.130, `-jumprate` 0.0023,
`-jumpskew` 0.80, `-volofvol` 0.017; every other dial read no worse at its earlier value): on
the 36-row ledger 40.5 against 42.3 for the same recipe with the increment constant, the vol-
process rows at the record (`z beyond 3 sds %` 1.33 in its band from 1.25, `z beyond 4 sds %`
0.41, `log vol sd` 0.46, `vol doubling months %` 3.9, the wings and the dispersion unmoved),
the bar's range and the 60-day variance ratio 0.03 and 0.08 further from the record, membership
p 0.91. The Nasdaq recipe carries the convention too, inert on its rows (its innovation gap is
the noise and bust channels'). Each recipe is member 0 of its set, and each set is the members
one round of the loop admitted around its recipe that clear the margin under the audited
bounds; under the convention the S&P loop holds the vol feedback and the jump rate at the
recipe's values beside the record's pins, since the cycle in the vol state leaves the objective
indifferent to the feedback and the valuation wings are carried by it (a set bred without the
pin lost a quarter of the upper wing's months). The sets bred before the convention scored
significantly better than the 0.25.0 sets under the release rule, the hazard row among the
rows: the S&P's 56-member set 55.36 to 51.97, −3.39 [−4.38, −2.50], the Nasdaq's 37-member set
59.55 to 56.55, −3.00 [−4.57, −1.56]. The sets bred under it score within sampling error of
those: `0.25.1-sp500.json` (65 members) 50.93 to 51.29, +0.35 [−0.41, +1.15], and the Nasdaq's
68-member set 56.32 to 57.39, +1.07 [−0.45, +2.52], the rows scored predating the vol-process
rows. The Nasdaq recipe is then re-solved around that set's member 0 and read back by family (a
family of dials stays moved only where returning it together costs more than the seeds' noise):
first in small steps with the vol, recession and policy families kept (`-noisescale` 1.58,
`-volofvol` 0.024, `-volfeedback` 0.54, `-volpull` 0 from 0.14, `-noiseskew` 0.08 from 0; the
recession's rate 0.22 from 0.14, size 0.29 from 0.22, length 1.6 years, vol 0.087 from 0.13,
the spread's share 0.14 from 0.21; `-policygrowth` 0.14 from 0.18, `-expanchor` 0.50 from
0.54), then from the flagged search's best with six families kept, 44 dials: the leverage
(`-stress` 3.60 from 3.33, `-levgain` 4.14 from 6.36), the news (`-newsrate` 10.6 from 23.3,
`-newssize` 0.019 from 0.011), the boom (`-boomlen` 2.85 from 1.24), the vol's answer to the
drawdown (`-drawdownvol` 0.43 with `-declinevol` 0.006: the drawdown term alone, the
mechanism's first use in the Nasdaq world), the valuation (`-valuecapfall` 0.009, `-cyclesd` 0,
`-cycleyears` 7.4) and the jumps (`-jumpskew` 0.039 from 0.094); 37.29 against 41.40 for the
recipe before those six on the judge's seeds (−4.17 ± 0.25 on twelve fresh seeds). Then once
more around that point with seven families kept whole, 59 dials: the vol (`-volfeedback` 0.25
from 0.54, `-volpull` 0.15 from 0, `-slowvol` 0.82 from 0.99), the policy rule (`-policygrowth`
0 from 0.14, `-creditregime` 0.20 from 0.42), the vol's answer to the drawdown (`-drawdownvol`
0.86 from 0.43, `-declinevol` 0.052 from 0.006), the valuation (`-beliefshare` 0.71 from 0.61,
`-capyears` 2.9 from 3.6), the news (`-newsrate` 7.6 from 10.6, `-newsscale` 0.34 from 0.21),
the recession (rate 0.31 from 0.22, `-recessvol` 0 from 0.087, `-recesscredit` 0.04 from 0.14)
and the boom (`-boomlen` 1.9 from 2.85); the jumps, leverage, rates and drift families unmoved:
31.30 against 37.29 on the judge's seeds (−6.51 ± 0.26 on twelve fresh seeds), 93 rows nearer
the record and 46 further: `z beyond 4 sds %` 0.34 from 0.24 at the record, `z beyond 3 sds %`
1.40 from 1.17 against 1.34, `vol-exit spells a century` 58 from 67 against 50, `vol coupling
monthly corr` −0.24 from −0.21 against −0.29 and `kurtosis` 12.0 from 13.4 against 9.6, at the
cost of `cpi 4%+ spells per century` 26 from 18 against 19, `clustering lag 20` 0.18 from 0.21
against 0.25, `vol-exit cash earned pts/yr` 0.30 from 0.35 against 0.67 and `rate floor share
%` 20 from 29 against 37. Its set, `0.25.1-nasdaq.json` (37 members), scores 32.97 against the
66's 37.60 under the release rule as it now reads (the next entry), −4.63 [−5.77, −3.38]; the
66 scored 37.60 against the 65's 43.39, −5.79 [−6.65, −4.66], and the 65 43.39 against the 68's
46.95, −3.56 [−5.09, −2.74]. Set misses: the 68 and the 65 four rows each (`vol coupling
monthly corr`, `z beyond 3 sds %`, `z beyond 4 sds %`, `vol doubling months %`); the 66 `vol
doubling months %` (the record at the pool's 1.4% point); the 37 `decline length p50 y long`
(the record's three-month median decline at the pool's 1.6% point, at the 66's 3.5%), and `vol
doubling months %` no longer (4.7%); the S&P set `vol coupling monthly corr`. The 37's miss is
the open item on the Nasdaq world: its declines run longer than the record's at every point of
this line, and no dial setting shortens them without paying elsewhere. Each outgoing 0.25.0 set
had one set miss, the real yield's inflation link at 0.1% and 0.3%. They are the worlds to pin
in place of the 0.25.0 recipes. **The release rule reads the ledger.** A set's score is the
ledger over the set's pooled histories: every member's four judge reads (`-validate -seeds
1,2,3,4 -historyrows`) pooled, every ledger row in the record's resample scale with its knee
and sign term as a member is judged, the interval bootstrapped over members. Three tests
install a set: its total is significantly below the installed set's (the interval of the
difference excludes zero); on no row does the record fall beyond the pool's 0.5% tail on its
own side (under the 0.5% point or over the 99.5%) with the whole interval of that quantile
beyond it, a feature of the record made effectively impossible, which no total buys; and no row
the installed set reports as a miss sits deeper in the new set beyond noise (the new set's
share of histories at or beyond the record, with its whole interval, below the installed
set's). A set miss is the record outside the pool's central 95% on a row; the entry that
installs a set names every miss with its placement beside the installed set's, the fixed ones
too. A miss a set adds or carries is an open item on its world, a diagnosis of the mechanism
behind it with either a mechanism that closes it or a ruling that accepts the lean; the world's
next adoption waits on an item for each of its misses. The yardstick the earlier set scores
summed in (the record's resample sd where a row had one, the outgoing set's predictive sd
elsewhere) is retired; totals under it, the sets above through the Nasdaq's 68, do not compare
with these. A pooled total reads about 0.3 below its members' judge reads, the CRPS estimator's
finite-sample term at 200 histories, so a set is compared with a set, never with a read.

**The recent era's rows.** The S&P set's `equity vol %` and the three short variance-ratio rungs
are graded on CRSP 2009-2024 (`recordbands-2026-11-06.tsv`; the rows read on the last sixteen
years of each history, `Anchors::recent_window`), and its `dividend yield %` on Shiller's S&P
2009-2023 (1.95 from 2.95, the recipe's `-divyield` with it). Over the century's windows of the
record the short-horizon variance ratios fall about two record-sds a decade, the vol rises and the
yield falls three sds a decade (the stationarity table: every ledger row read on fifteen-year
windows stepped five, with a stationary null), so the whole record's average is a target the
market left; the Nasdaq's rows stay on its equity window, the recent era already. The rungs the
S&P grades there are `variance ratio 20d outside declines`, `60d outside declines` and `120d
outside declines` (`variance_ratio_outside_declines`): the same phase-averaged ratio on the
window's returns with the days of every 20% fall from the running peak removed, peak through
trough. The recent window's whole ratio is its declines' draw: the record's 2009-2024 reads 0.62
at 60 days whole and 0.78 outside its five declines, and the model's sixteen-year windows read
0.78 whole and 0.81 outside, so a whole-ratio target asks the typical window to carry no
recession-led slide, which only the vol-state and recession dials can deliver and the vol
coupling pays for. The declines themselves are graded on the whole record by the century rows.
The whole 20, 60 and 120-day rungs return to the century (CRSP 1954-2026: 0.89, 0.88, 0.90), and
the four recent rows' century read (16.8; outside the declines 0.93, 0.91, 0.91) is reported
beside their grades, placed among the world's 72-year histories, never graded
(`RowFamily::Recent`). The Nasdaq carries the three ordinary-time rungs on its own window beside
its whole ones (0.82, 0.97, 1.19 on QQQ 1999-2026).

**The stationarity table.** Every ledger row with a windowable derivation is read on fifteen-year
windows of its record stepped five, with the whole record block-resampled as a stationary null: a
row's width excess is how far the windows disagree beyond their own resample bands, in the row's
resample sd, with its slope per decade, trend share and direction share. The table is a reported
measurement of the record's eras, beside the ledger: the row table's scales are the record's
block-resample spread, the record's uncertainty as one draw of its window, which is what the
energy score's cloud reads. 105 world-rows disagree across their windows beyond their resample
bands (median factor 1.75; the S&P's short rate 4.4, rate floor share 3.9, stock-bond corr
monthly 3.3; the Nasdaq's `z beyond 3 sds %` 2.7): where a model's histories vary less across a
century than the record's eras do, that shows in the set's dispersion against the record's cloud.

**QQQ's window placed from its own start.** The Nasdaq set's `reportedRows` gain the volatility
state's five rows (`downside vol excess %`, `vol-timing edge pts/yr`, `vol-exit timing pts/yr`,
`vol-exit 3x interaction pts/yr`, `high-vol fifth return pts/yr`) on QQQ 1999-2026, placed among
the world's 27-year histories with the family's joint band at 0.05: once among the histories cut
at the paths' end, and three times among those opening where a path first enters the top 10%, 3%
and 1% of the world's sessions by valuation gap ln(price / fundamental). QQQ listed a year before
the Nasdaq-100's peak, and among every history its window reads rarer than a world that opens
there makes it; the record proxy puts no number on that start, so the start is a ladder of the
model's own quantiles. A conditioned window's label carries its start and the histories the
placement rests on. Reported, never graded.

**The ledger reads the record as its own resample cloud.** A graded row's distance is the energy
distance between the histories' readings and the record's cloud, the record with the row table's
scale (its block-resample spread) as the sd of a normal cloud laid out as 25 quantile points
(`CLOUD_K`, `cloud_point`, `energy_score` beside `crps`): the mean over the points of E|X - y_k|,
less E|X - X'| / 2, less the cloud's own E|Y - Y'| / 2, in the row's scale. It is the CRPS when the
scale is 0, zero when the readings are the cloud itself, and least for a pool as wide as the
record's uncertainty, where the CRPS of a point record is least for a point mass at it and so
rewarded a pool tighter than the record can confirm. The knee (the CRPS an indistinguishable
world earns, the dead zone of 2026-10-27) is retired: the energy score subtracts that world's
score itself; the row table keeps its knee columns, read and not applied. The search's ledger
objective and the tools' ledger, set judge and set ledger all score this way, bit for bit, and
the objective's digest names it (`energy|cloud 25`), so an archive scored under the point CRPS is
refused. A discrete cloud, so that a real joint resample can take the points' place without a
change of formula. The release rule's second total, the whitened surprise, is the record's
cloud through the pool in the same sense (the tools).

## v0.25.0 — 2026-10-29

**The calibrated membership rule.** A world is a member when the record is a typical single
history of it, over every graded row at once. Each row is read on each of the verdict ensemble's
histories at its record's own horizon, cut from the END of the path (the record's windows end
together); the rows form units — the declared families, every other graded row alone — and a unit's
score is the chi-square tail of the record's Mahalanobis distance on normal scores of the histories'
ranks; the statistic is the smallest unit score, and the record's conformal p is its place among the
histories' own leave-one-out scores: PASS above 0.10, a false-rejection rate of at most 10% whatever
the dependence between units (measured 9.5–10.0%). It replaces the record-band test, which passed a
correct world 0.6% (Nasdaq) to 2.9% (S&P) of the time — each fixture run spent its own 10%, and the
one-year-block bootstrap under-covers persistent rows by 2–5× — and the every-family-at-5% joint
depth, which passed one about half the time.

- `-validate` prints the placement (units, p, the failing and lowest units, the rows read but not
  graded) and the fidelity class carries it; the sidecar's `fidelityFailed` names `placement: UNIT`,
  or `placement: undecided UNIT` on a unit too thin to decide (fewer than ten readable histories a
  row), which fails the class until the read has histories enough; the default 200 decide every
  unit. Under the placement block, each row graded only there (the satellite, bar, sector, macro,
  dividend and multi-year rows) prints as the extreme rows do: the median history, and where the
  record falls among the histories (`record@`), no row deciding alone. Both twins print it byte for
  byte. The verdict builds its readings at the records' horizons once, for its fidelity rows and
  its placement's histories, and reads each history across cores in path order, the values
  unchanged: a 200 × 100 verdict runs 3.1 s (S&P) / 3.2 s (Nasdaq) in Rust.
- New in both twins: `Path.tail` / `tailSessions` (the end-aligned cut, the channels and the macro
  panel kept beside the price), the per-history readers `barRowsOfPath`, `sectorRowsOfPath`,
  `macroHistoryRead` and `historyRows`, `placement`, `crps`, `recordSd`, and `ndtri` (Wichura's
  AS241, the search's quantile).
- The fidelity class is the placement: every fidelity band gate on a row the rule places is
  retired — the equity table's six (equity vol, typical-year vol, return per vol, equity d5 and
  d10, bond depth vs its vol, bond vol per duration), the variance-ratio profile (its rungs are
  record-band rows, `variance ratio 20d` new beside the 60d, 120d and 250d rows; the slopes are
  what the unit's covariance sees; the trend-persistence lines stay reported), the six bar, seven
  sector and nine macro-panel bands, the satellite leg's thirteen and the dividend yield's. Those
  are rows read per history against each set's own index: the bars on SPY 1993–2026 / QQQ
  1999–2026 (QQQ has no range-vs-cc-vol record); the satellite's ratios on the QQQ/SPY 1999–2026
  window (`SATELLITE_ROWS`, records from `joint-coupling-2026-10-03.tsv`; the clustering ratios
  have none and are read, not graded; a primary with no episode leaves the crash ratio unread,
  as an absent event); the dividend yield as each history's mean over the record's window (70
  years S&P, 21 QQQ); the Nasdaq's vol premium (VIX against CRSP) and sector rows (the US
  industries) read, not graded. The realism bounds, the mechanism rows, `valuation dispersion`
  (the record has no observable fair value) and a client ruler's basket bands stay gates.
- `discountYield` leaves the searched dials (`CALIBRATE_DIAL_ORDER` 96 → 95): the model reads it
  as a switch and both recipes hold it at 1; every world file keeps the key. Archives built with
  the old column order are refused on resume.
- Two item 61 readings are bounded, so a world whose inflation barely moves cannot score them at
  any size: `cpi news by inflation seen` is the sd of the monthly CPI change in the months whose
  inflation seen is at or above the window's median as a share of that sd and the rest's together
  (S&P record 0.628, Nasdaq 0.594); `stock-bond corr vs inflation seen` is the correlation of the
  two standardised returns' product with the inflation seen, zero where the inflation never moves
  (0.144 / 0.129).
- `equity d5 vs real` and `equity d10 vs real` are graded against the set's own index's ratio to
  the fund relation (SPY 0.947 / 1.097, QQQ 1.130 / 1.407), each history's last 25 years against
  its whole path's running peak; the relation's 1.00 was the median of 35 instruments.
- Missing readings by cause: a history without the record's event (no crash, no 40% decline, no
  calm era, no 20% episode) counts as no more extreme than the record; both levered legs wiped out
  reads at −∞ (`log_growth` returns −∞ past a 100% loss, where two such sessions once multiplied
  to a finite value); an event no history produces fails the world; a structural absence (a leg
  off) excludes the unit.
- Over several reads the placement is one test over their pooled histories, at 0.10 whatever the
  number of reads; the reads share one record, so requiring each read to pass rejects a typical
  history 13–16% of the time at two reads and 18–21% at four, and Fisher's combination of four p's
  17–19%. `-validate -seeds S1,S2,...` reads each seed, then prints the bounds per read and the
  placement over the pooled histories, ending in one line, `membership over N reads (H histories):
  conformal p P PASS|FAIL|UNDECIDED at 0.10; realism R mechanism M fidelity F on every read`
  (fidelity there the hand bands); `-historyrows` writes the pooled rows. The placement's
  leave-one-out runs across cores: 0.45 s at 1600 histories.
- The search (`market_sim_search` and `jsrc/marketSimSearch.sc`): a candidate is feasible only if its bounds pass on every read
  and the placement passes over all its reads' histories pooled (the seed worlds exempt, as from
  `-gap`: a re-solve starts from the recipe that fails it, its placement reported); `-stage`'s
  prefix rejects on bounds alone; an archive written under the per-read placement is refused on
  resume. Its score is the ledger's: each graded row's CRPS of the record among the read's single
  histories, in the row's record scale (the record's own block-resample sd, model-free; every
  graded row has one, the bond, macro and bar rows' from the record's own resamples), plus a sign
  cost of up to three scales on a row on the wrong side of its null, each row weighted by its
  units (return 4, loss 3, vol 2, shape 1); a candidate scores by the worst of its reads. The
  table is `-ledger FILE` (row, units, weight, null, scale sp500, scale nasdaq; `record_bands
  -scales` writes the scale columns). `-noregress` prices each row's CRPS over the
  recipe's; `-depth`, the band pricing and the joint depth are gone, and the clustering rows are
  no longer priced twice. Archives built under the old objective are refused on resume. `-record FILE` (both the simulator and the search) overrides the graded rows' records
  from a row/value file, so a synthetic record cut from one history of a designed world can be fitted
  and the fit judged: the recipe that produced such a record passes the placement on it 4 of 4 fresh
  reads, and the search's fitted members 7 of 8 (one 27-year record, 20 generations).
- The Nasdaq's volume channel is fitted to QQQ: `volIdio` 0.27 in `0.25.0-nasdaq`, its set and the
  Nasdaq anchor set's channel dials (the S&P's 0.34, which every Nasdaq world carried, put QQQ's
  volume sd below every single history; 0.27 is the least summed CRPS of the two volume rows over the
  set's members, the volume-range correlation rising as the idio falls). A channels-off Nasdaq world
  graded under `-anchors nasdaq` now runs its volume at 0.27; the published Nasdaq channel worlds keep
  their own dials.
- The record-band fixtures and their generators stay as the record's source; their widths grade
  nothing. A member enters a set only when its bounds pass on each of four fresh seeds of 200
  histories and the placement passes over the four reads' pooled 800.

**The lag-free record.** A computed daily index's sessions through 1999-03-10 are read with the
stale-price lag removed: the recorded return is the stale-price moving average o_t = θ0 r_t +
θ1 r_{t−1} + θ2 r_{t−2}, inverted exactly per five-year block, θ1 set so the block's corrected lag-1
autocorrelation is zero and θ2 so its lag-2 is zero only where the recorded lag-2 is positive (a
negative lag-2 is the market's and stays); funds, yields and post-cut sessions are read as
recorded. The identifying assumption is that the true daily return had no lag-1 autocorrelation
before the cut, so no pre-cut one-day statistic is graded. Every record mode reads it
(`record_bands -index FILE` declares a Yahoo-format file with pre-cut sessions a computed index,
`-fund FILE` a fund, `-recorded` reads the raw record, `-unlagged OUT` writes the corrected
series) and the 23 fixtures are regenerated on it. CRSP 1954–2026 recorded / lag-free: vol 15.68 /
16.82, VR 20d 1.02 / 0.89, kurtosis 21.8 / 20.5. The S&P targets re-read on it: equity vol 16.8
(band 15–19), kurtosis 20.5, return per vol 0.643; crashes a century stays 20.7.

- `return lag-1 autocorr` is a graded row on the sessions after the cut only (CRSP −0.079, QQQ
  −0.056).
- The bubble row weights each all-time-high spell's three-year run-up by its depth, linear in log
  depth from 0 at a 30% decline to 1 at 50%, in place of the 40% cut (record: Nasdaq 0.58, CRSP
  0.10).
- `record_bands` (and `jsrc/recordBands.sc`, byte-identical) gains `-block 252|756` (the resample block), `-scales LEDGER.tsv -runs RUNS.tsv`
  (the record scale of every row), `-resampled OUT -block B -n N -seed S` (one resampled record per
  equity calendar; FRED series as levels in blocks; OHLCV with volume as a ratio to its trailing-252
  median) and the satellite, worst-crash, sector (`-sectors -block`) and dividend record modes; a
  `;`-separated run list.
- The macro placement literals are the record's (vol premium 0.2710, the S&P oracle bound
  0.0140), with record tests for the bar, sector and macro rows.
- The rebound waits for volatility in the step as well as in its estimate: `Market.step` applies
  `volPull`'s damp as `Market.predict` does (the `volPullStep` key, on in every 0.25.0 world and
  the default). A world published before 0.25.0 had the damp in `predict` alone, where it reached
  the price only through the news flip's estimate of the day; those worlds carry it off and
  reproduce as published. The key is written only when on, so their bodies and digests are
  unchanged, and a set file without it loads as off (`-volpullstep 0|1`).
- `-emitvolparts` (with `-emit`, both twins) writes beside each path's `F.tsv` an `F-vol.tsv`: the
  session's log price change split into every write to the price in the order they happen (the
  recession, the news, the slow channel, the regime's drift, the bust swing, the cycle, the boom,
  the flip's lift, then the step's return by its value pull, carry and each input times its
  amplified liquidity, and the halt and clamp, the markdown last), a `rounding` column closing
  the sum to the bit, then the conditional vol state as log multipliers, the amplification and
  the session's sd before and after it. The run refuses a path whose `logPrice` is not its emitted
  price to the bit and reports on how many sessions the parts close exactly.
- The Scala twin's `-emitall` behaves as the Rust twin's has since 0.24.7: a path holding a
  non-finite value in any emitted series refuses the whole batch before any file is written, and
  the paths are written in parallel. It used to write paths `0..k-1` and then refuse path `k`, and
  its check skipped the dividend, traded, open and basket series.
- Every `exp`, `log` and `pow` the simulation takes goes through the deterministic `exp_det`,
  `ln_det` and `pow_det` in both twins, so a path is the same bits in both. This covers the
  volatility multipliers, the leverage kick, the vol and jump responses, the credit and
  recession regimes, the slow channel, the noise asymmetry, the crowd's weights and lookback,
  the jump rate, the flip kernel, the half-life decays, the halt floor, the range and volume
  model, the emitted price levels and log columns, and the `-emitvolparts` cells. `exp_det` is
  now total (NaN, +inf, subnormals and 0 as the platform `exp` gives them) and unchanged inside
  the normal range. On the 0.25.0 recipes `-validate` prints the same digits as before and
  emitted values move by at most 2e-9 relative. The generator keeps the platform `exp` and
  `log1p` in its Gaussian draw's wedge test and tail, where Rust matches NumPy exactly and the
  JVM may differ by one ulp: the NumPy stream is a third reference, kept on purpose (see
  `rust/PARITY.md`). The Scala twin's stock-bond report line
  reads "vs inflation seen", as the Rust twin's does.
- The readers of the inflation seen treat rates within `SEEN_TOL` (1e-9 pp) as one rate, so a
  world whose inflation never moves is graded on its rate and not on its rounding noise. The
  bond crash fit takes only pairs of declines seen at least `CRASH_SEEN_RES` (0.0003 pp, one step
  of CPI-U's last published digit) apart, since a slope across a smaller gap is one the record
  could not measure (a near-flat inflation read millions per point); the stock-bond
  correlation with the inflation seen reads 0 where the seen rate is flat, and the CPI
  persistence reads NaN where either side of its twelve-month pairing is flat. The CPI news
  split sends the months within `SEEN_TOL` of the median together to the side that leaves the
  halves nearest equal, the upper side on a tie: a floor the rate sits on most months goes to
  the lower side, and a rate without ties splits at `>=` the median as before. The record's
  readings are unchanged; the CPI news row's resampled band in `stockbond-2026-10-18.tsv` moves
  by at most 1.1e-3, because a resample's repeated block repeats its rates exactly. The search's
  objective digest hashes the record bands, so it moves with that band: an archive started on an
  earlier build is refused on resume (`-force` overrides). On the default world the bond crash rows, which read bands near
  ±1e14, now read a fit wherever a history's declines are seen under rates at least
  `CRASH_SEEN_RES` apart. Both twins.

**The real side: a TIPS leg, a real yield and graded inflation.** The simulator emits a
constant-maturity TIPS leg (`-tips D`) beside the nominal ten-year leg, with the real yield it is
marked to (`realYield10`), the market's ten-year inflation expectation (`expInfl10`, the breakeven
over the nominal leg's yield by construction) and the policy rate less the one-year expectation
(`realRate`), all in percent, and its price (`tips10`) with the principal indexed to the model's
CPI session by session; a consumer applies its own reference lag. Everything is graded on
public-domain records only: a par TIPS built from FRED's DFII10 and CPI-U beside the DGS10 par bond
and Ken French's market, 2003–2026, and DFF less the next year's CPI-U, 1954–2025. Licensed
series are not fetched and no download code ships; a consumer grading a fund supplies its own
file.

Three mechanisms carry it, each on its own random stream so every frozen world is bit-identical
with its dials at zero:

- **Inflation has two components and a deflation side.** The slow regime now has a deflation
  side (`-deflprob`, `-deflsize`: a half-normal below zero at a switch; policy chases a target
  below its floor and holds at zero), rarer sharper spikes beside it (`-spikerate`, `-spikesize`:
  Poisson pulses decaying at 2 a year; the pressure the economy sees is regime plus pulse and is
  what `inflPress` emits), and the price level its own noise (`-cpinoise`). The record's
  inflation is a 1970s-like regime plus short spikes (1951, 1990, 2008, 2021–22); one regime
  could not make both the 4%+ spell rate and the month-to-month spread. Graded on CPI-U 1954–2026
  (`cpi mean %/yr`, `cpi yoy sd pp`, `cpi monthly sd pp`, `cpi 4%+ share %`) and on the century's
  not-seasonally-adjusted record from 1913 (`cpi deflation share % (century)`, `cpi 4%+ spells
  per century`: the row that tells one spell of 300 months from ten of thirty). A year of
  unchanged rounded prices counts as zero, not deflation.
- **The market filters inflation; it does not see it.** The market's ten-year and one-year
  expectations are built from its own estimates of the regime and the spike, updated each session
  by the steady-state Kalman filter of the model's own process on the price level's noisy session
  change. The gains are set by the inflation dials and nothing else, so the breakeven's rows grade
  those dials. The macro panel's `macroYield10` keeps the economy's states, and now carries the
  spike at its own decay (exactly zero without spikes).
- **A breakeven premium of its own.** With `-brkvol` above zero the market's ten-year breakeven
  carries a premium over its inflation expectation, an OU state reverting at 1.4 a year (the
  record's breakeven level has a 12-month persistence of 0.24) on its own stream, and the TIPS leg
  is marked to the nominal yield less that breakeven. The record's breakeven moves 0.167 pp a month
  and nine tenths of that is its own: the change's slope on the year-over-year inflation change is
  0.11 and their correlation 0.30, where a breakeven that is the filter's expectation alone moves
  with the prints at a slope of 0.5 whatever the inflation dials, and could only match the record's
  size by shrinking the regime below the CPI record's. At zero the breakeven is the expectation
  alone and every series is bit-identical. `expInfl10` is the breakeven, the expectation plus the
  premium; `realRate` keeps the one-year expectation, which carries none of it. `-brknominal` is
  the share of that state priced into the nominal yield as expected-inflation news, which the
  real yield does not carry: the record's breakeven change correlates 0.51 with the nominal
  yield's and −0.17 with the real yield's (`breakeven vs yield corr monthly`), where a premium
  the real yield carries whole reads about 0.15 and −0.5.
- **A ten-year yield of its own.** With `-termvol` above zero both ten-year legs are marked to a
  ten-year yield: the expected average short rate on the market's estimates, anchored on the
  policy rate's long-run mean as the market has seen it (anchored on the neutral rate, which the
  policy sits below on average, every yield carried a 1.3-point premium), plus a premium that
  moves as an OU state (reverting at 0.2 a year) rather than to the overnight rate, which gave a
  ten-year real yield 1.75 times the record's month-to-month movement. The two legs take one
  Treasury session draw at their own scales, since the record's TIPS and nominal move together
  day to day (0.81) beyond what a common yield gives two legs with noise of their own. At zero the
  legs are marked as every earlier release marked them. The long bond is marked to the same
  ten-year yield at its own duration, which is the overnight rate while the state is off, so it
  shares the equity's discount factor (`-discountyield`) as the ten-year leg does.

**The era rule.** The TIPS records begin in 2003 and the model's rates anchor on 1954–2026, so
the 2003–2026 levels (a real yield of 1.0 against the century's 2.3, a breakeven at that era's
target, the sd of each over one secular hump) are reported beside the model's and never graded;
the graded rows are era-free: `real yield monthly change sd pp` 0.222, `breakeven monthly
change sd pp` 0.167 and `breakeven own change sd pp` 0.159, the change's residual on the
year-over-year inflation change (resampled on the changes, since a resample of the levels puts a
jump at every block join), `breakeven vs yield corr monthly` 0.51, `tips vol per duration` 0.819,
`tips depth vs vol` 1.83, `tips vs bond10 corr` 0.81, `tips vs equity corr monthly` 0.156 (daily it
is −0.11, flight-to-quality days), `real rate ex post %` 1.08 and `real rate ex post sd pp` 2.98. A
ladder priced off the model's real yield is priced off the century's, not 2003–2026's 1.0; the
TIPS leg carries no refuge bid,
which is what its positive monthly correlation with the market reads. The CPI, real-rate and
ten-year-leg rows follow each set's rate window: the S&P set's 1954–2026 (DGS10 from 1962), the
Nasdaq set's 1999–2026 (`cpi mean %/yr` 2.57, `cpi yoy sd pp` 1.72, `cpi monthly sd pp` 0.30, `cpi
4%+ share %` 12.9, `real rate ex post %` −0.47, `real rate ex post sd pp` 2.58, `bond10 vol per
duration` 0.92, `bond10 depth vs vol` 0.84, `bond10 excess return pts/yr` 1.14), since a 2.1%
policy rate under 1954–2026's 3.5% inflation is a real rate near −1 that no dial holds at the
71-year record's +1.1, and a ten-year bond's depth against its volatility is the era's carry. The
year-over-year rate's persistence at twelve months (`cpi yoy persistence 12m`,
`cpipersist-2026-10-12.tsv`) is graded per set as a single-history row, the record's percentile
among the world's histories of the window's length: 0.73 on 1954–2026, 0.26 on 1999–2026. The S&P
set reports its breakeven rows and `tips vs bond10 corr` instead of grading them (its era rows):
a market whose inflation regimes last as 1954–2026's do moves its breakeven with the prints as the
TIPS era's market did not; the Nasdaq set grades them.

**The stock-bond correlation regime.** The ten-year leg is graded on its correlation with the equity
market over 21-session months on each set's rate window (`stock-bond corr monthly`: 0.07 on
1962–2026, −0.20 on 1999–2026, French's market against the DGS10 par bond) and on how that
correlation moves with the inflation the market had seen, the correlation of the two standardised
returns' product with the year-over-year CPI rate at the month's start (`stock-bond corr vs
inflation seen`, bounded where a slope per point is not: it runs to any size where the inflation
barely moves). The record's correlation is +0.26 over 1962–1999, −0.30 over 2000–2020 and +0.50
since 2021. A ten-year leg marked to a yield the equity's discount never sees reads the response
at zero whatever its dials, so
three dials carry it, each bit-identical at zero: `-discountyield` marks the equity's discount to
the ten-year yield the legs are marked to instead of the policy rate; `-cpinoiselevel` scales the
price level's noise with the inflation it carries, graded by `cpi news by inflation seen`, the CPI's
month-to-month spread above the window's median rate as a share of that spread and the one below
together (0.63 on 1954–2026, 0.59 on 1999–2026), which is the inflation news a regime brings to the
yield; and `-policygrowth` gives
the policy rule a growth term on the market's perceived fundamental growth over its own experienced
mean, which the ten-year yield carries at that estimate's own decay, so growth news moves the yield
with the equity in the calm regime where inflation news moves them apart; and `-yieldbeta` gives
the ten-year yield a state on the market's own previous-session return, reverting with the term
state and suppressed by inflation pressure, the breakeven carrying it whole so the real yield does not (the record's breakeven moves with the equity and its real yield against it), the policy-path repricing of ordinary months that the
growth term cannot carry (the calm correlation sat near −0.10 at any setting of it), with the
equity's discount reading the yield less that state, and `-yieldlag` spreads that response over the weeks after a move (an average of the observed return with this half-life in sessions), which is what carries the correlation from the month into the quarter; and `-expanchor` anchors the ten-year inflation expectation (the share of the regime estimates the breakeven carries, the nominal yield carrying them whole), so an inflation regime moves the real yield rather than the breakeven, as 2003–2026 did; and `-volfeedback` sells while volatility runs above its level, so a decline persists after a volatility spike, graded by `high-vol fifth return pts/yr`, the market's mean return over the sessions whose trailing 24-session volatility is in the span's top fifth (−3.2 points a year on QQQ 1999–2026 against +18 in the rest; +17.9 on the CRSP record, so the row is each set's own; fixture `volexit-2026-10-17.tsv`, a third row beside the volatility exit's two). The bond legs track their yields the session they move (the makers' pull from 0.7 to 1 of the gap a session): the DGS10 par bond's daily returns have a lag-1 autocorrelation of −0.01 and its daily-based volatility equals its monthly-based one, where a leg closing 70% a session carried +0.23 and read every daily-based bond volatility row 15–20% under what its yield implied, so the yields had been solved too volatile to compensate; every world's bond rows move with it. The correlation is graded on its horizon
too: the correlation of the two series' 3-month and 12-month returns less the monthly one
(`stock-bond corr 3-month less monthly`, `stock-bond corr 12-month less monthly`: −0.02 and +0.03 on
1962–2026, −0.13 and −0.15 on 1999–2026), since the record's comovement strengthens with the horizon
in every era (1999–2026: −0.20 over months, −0.33 over quarters, −0.35 over years, −0.48 over three
years; 1962–1998: +0.28 to +0.49), the comovement of trends where a flight that reverts within
months reads the monthly number and nothing at a year; graded as the difference, whose band is
half the level's. The rolling three-year correlation's sd and its share below zero and the 36-month
correlation are reported beside the record's (0.36, 37% and +0.13 on 1962–2026; 0.30, 85% and
−0.48 on 1999–2026). The fixture is `stockbond-2026-10-18.tsv` (`record_bands -stockbond`, both
generators byte-identical). The bond spiral's share of sessions is a placed row, `bond stress
share %`: the stress recursion run on the DGS20 par bond over every session of 1962–2026 (record
0.66%, one-year-block band 0.09–0.99%, in `recordbands-2026-09-26.tsv`, `record_bands -bondstress`,
both generators byte-identical), read on each history's last 64 years for both sets, a unit of its
own; the gate `bond spiral engages, not always` is retired with both its bounds (a floor at 0.08%
of sessions, the band's own floor, had rejected worlds in the record's direction by hand). The
recipes read 0.15% (S&P) and 0.21% (Nasdaq): the record sits in the upper tail of both worlds'
64-year histories on this row and the placement passes it; the S&P's bond makes its volatility in
broad inflation regimes where the record made it in short sharp sell-off runs, a mechanism item
the set-level row check will keep in view.

**The bond crash rows on the inflation seen.** The bond's return over the equity's declines of 15%
or more is graded as one fit instead of two regime medians: each decline's scaled move (percent at
the model bond's 13.5-year duration) on the CPI year-over-year rate at its trough, Theil-Sen with
the slope and intercept by the model's own median, read as the response at 2% inflation (`bond
crash at 2% infl`, the policy target, inside both records' mass) and the slope per point (`bond
crash per % infl`). The records, DGS20 over each set's index's declines since 1962 with every
episode kept: +7.5 and −2.2 per point over the market's 17 (`crash-response-1962-2026-10-05.tsv`),
+5.5 and −1.5 over HiTec's 22 (`crash-response-1962-hitec-2026-10-06.tsv`); the fixtures carry the
inflation at the peak and the trough, the regime column informational. The regime rule read the
1980–82 disinflation rally and HiTec's 2022 decline as growth episodes and left the row's window to
set the mix of eras (the Nasdaq set's record 3.8 over 1962–2026 against 5.5 over its own 1999–2026
window, where the fit reads 5.5 at 2% on either). Single-history rows as before, a history needing
three declines with distinct inflation; the ensemble's reading is one fit over the episodes pooled
across the paths, and the mechanism gate `bonds LOSE in inflation regimes` becomes `bonds lose more
the higher the inflation seen`, the slope under −0.5 per point. The row names change in the verdict
and the sidecar; the TLT reading reported beside them is the same fit over its six episodes (+7.1 at
2%, −6.1 per point).

**Two dials the set-level row check asked for.** `-sattaildrop` is the share of the satellite
leg's beta it does not carry on the part of the primary's session return beyond two of the
world's realized session sd, so a panic session moves the leg at `satBeta` × (1 − drop) on the
excess and ordinary sessions at `satBeta`: on SPY–QQQ 1999–2026 the satellite's beta is 0.99 on
SPY's top 1% of days against 1.30 on the rest, and its kurtosis 0.67 of SPY's, where a beta
carried whole onto the tail read 0.9 in every member of both sets (the tail is the vol state's,
not the jump channel's: a drop on the jump component alone moved the ratio 0.94 → 0.93). It is a
channel dial per set, like `satIdio`: beta 1.3 on ordinary sessions and a drop of 0.3 (S&P) or
0.4 (Nasdaq), the values that place the record's ratio at each set's own tail; the published
0.24.5 channel worlds keep 1.2 and no drop. `-bondbetacut` is the share of the yield's beta state
(`-yieldbeta`) the long bond's yield does not carry, the ten-year leg carrying it whole: the
record's 20-year yield falls 0.6–0.9 of the ten-year's over every large growth decline since 1998
(0.72 median; 0.80 on 1999–2026 monthly slopes), so a long bond marked to the ten-year yield whole
rallied about twice the record's `bond crash at 2% infl`. Both 0.25.0 recipes carry 0.3, the curve's
loading. Each is bit-identical at 0 and reaches nothing but its own leg; every set file carries
both keys.

**Slow-moving value capital.** `-valuecap` is the most the value pull may move the log price
upward in one session, so a crash's gap closes at the rate capital arrives, over months, not
days; `-valuecapfall` is the same cap while a recession's or a disaster's decline leg runs (the
channel's own state), the regain leg and every other session uncapped, read on top of the flat
cap. Each is one-sided like `-recoverydrag`: it binds the pull only while it points up, so
declines and the bust's selling are untouched. Both are searched (`CALIBRATE_DIAL_ORDER` 95 → 97,
each 0 to 0.01), bit-identical at 0, and every set file carries both keys at 0.

**The recession's sizes and its onset.** Each recession's log decline is `-recesssize` times a
Pareto draw on the recession's own size stream, `-recessspread` the tail's weight (the reciprocal
of its power-law index), `-recesssize` the floor; 0 keeps the one size and is bit-identical. The
record's earnings declines since 1950 are tight below their median and long-tailed above it (six
of twelve between 12.7% and 18.4%, then 19, 22, 32, 37, 54 and 92%), which one size or a
log-normal cannot give. No recession starts while the previous one's regain leg runs: the record's
twelve never overlap, where onsets at its rate would a third of the time, and two that overlapped
read as one decline of two to twenty years. A world with `-recessrecover` above 0 moves with the
rule; the 0.25.0 sets are re-solved on it. `-recesstransient` is the share of a recession the
market sees as transitory, continuously: the seen fundamental carries that share of the decline so
far while the slide runs and of the regain still to come after, so the price carries the rest of
each. The record's price moves 0.38 of the fundamental's regain over a profit regain and has
stopped falling two quarters before the profits trough (French's market around FRED's profits,
eleven regains since 1947), where a price tracking the fundamental carries the whole regain and
falls into the trough. `CALIBRATE_DIAL_ORDER` 97 → 99; every set file carries both keys at 0.

**The profit decline rows.** Five single-history rows grade the fundamental's declines, read at
quarter ends: `profit declines/century`, `profit decline median %`, `profit decline p75 %`,
`profit decline fall months` and `profit decline regain months`, a decline being a fall of 10% or
more from a running peak to the trough before the peak is regained. The record is FRED's corporate
profits after tax (CPATAX, quarterly, 1947–2026; `profits-2026-10-19.tsv`, `record_bands
-profits` in both generators), one ruler for both sets, read on the world's histories of 79 years
and graded like the bond crash rows, by where the record falls among them. Without them no search
holds the recession rate: a world with one earnings recession a century passes every other row
where the record has fourteen.

**The crowd's adjustment and the diffusion's scale.** `-crowdadjust` moves the momentum crowd's exposure toward its
target at a rate a session instead of jumping to it: a crowd that jumps trades the target's change, this session's
return less the return the window drops, so it sells the old return and the model reverts at months where the
record trends; a crowd adjusting over weeks carries the persistence. Its performance is on the exposure held; the
other crowds are untouched; 0 is off and bit-identical. `-noisescale` multiplies the price's diffusive noise and the
news budget that displaces it and nothing else: the calm-state vol floor was the one vol source no searched dial
reached, and the Nasdaq record's floor sits above the S&P's while every Nasdaq-specific vol source acts only in a
decline or an episode. Both are searched (`CALIBRATE_DIAL_ORDER` 99 → 101) and keyed in every set file; the S&P
recipe carries 1.60 and 1.12, the Nasdaq's 0.99 and 1.56. The recession step probes (`recessStep`, `recessSteps`)
are optional keys written only when on and off in every world.

**The vol's answer to declines and to the drawdown.** The conditional vol carries a linear factor
`1 + declineVol × d + drawdownVol × g` on the diffusion (the jump intensity untouched): `d` is the
exponential memory, half-life `-declinevolhalf` sessions (5), of the previous session's standardized
decline (its fall over its own conditional sd, capped at 4), and `g` the log gap of the printed
close below the previous 250 closes' high; `-declinevolattack` in [0, 1) shapes both into a rise
that peaks about four sessions after the decline instead of the session after (at 0.8 the unit
decline's term reads 0.20, 0.33, 0.42, 0.47, 0.49 at k = 1..5 against a memory alone falling from
1.00). The record's vol answers a return over the following two weeks, corr(r_t, r²_{t+k}) summing to
−0.47 over k = 3..10 where the model's summed to −0.29, and its 21-session vol doubles between a
10% and a 35% drawdown from the 250-session high (1.40 → 2.82 over the median) where the model's
rose a quarter (1.15 → 1.57). The four are searched (`CALIBRATE_DIAL_ORDER` 101 → 105, the ranges
0–0.6, 0–6, 0–0.95 and 2–20), each bit-identical at its off value (the half-life's 5), keyed in a
world file only away from it; an archive or seed table written before them is refused by name; the
vol-parts emit carries the factor's two terms as `declineVol` and `drawdownVol`. The
0.25.0 S&P recipe carries 0.41, 0.85, 0.8 and 5, solved with the vol budget's carriers free around
it (the spiral's `stress` 3.84 → 3.33, `jumpVar` 0.167 → 0.092, `volOfVol` 0.027 → 0.018, `levGain`
9.0 → 4.6, `volFeedback` 0.21 → 0.30, `noiseScale` 1.21 → 1.12, `depth` 17.9 → 16.9): kurtosis
27.8 → 20.8 against the record's 20.5, the downside vol excess 3.88 → 2.67 against 2.07, the
leverage profile's k = 3..10 sum −0.29 → −0.38, the drawdown bins 1.15/1.18/1.57 → 1.19/1.26/1.68,
clustering lag 20 0.17 → 0.19 against 0.21, at the cost of equity vol 16.7 → 17.9 against 16.8 and
the sign trend 0.29 → 0.23. The gap term above about 1 is affordable only with the spiral lowered,
and the vol coupling rows (monthly −0.25 against −0.41, quarterly −0.36 against −0.53) are out of
reach of any factor on one channel: the daily variance is split among the order flow, the slow
repricing channel, the valuation cycle and the markdown, which answer the price on different
clocks (the order flow within the session, the slow channel over months, the other two not at
all), and each channel's variance buys rows the record demands (the |r| memory, the implied-vol
persistence, the cross-section, the stock-bond correlation, the long record's valuation rows). The
rows stay a known gap until every channel shares one vol regime, a re-solve-scale change. The Nasdaq recipe carries the four
off. The search harness re-draws a proposal outside the world's domain (the CLI's domain checks and
the search's share one table, `WORLD_DOMAIN`; a jump variance with a zero rate was the pair that
made a NaN world) and scores a path with a non-finite series infeasible, naming the series.

**The recipes.** `0.25.0-sp500` and `0.25.0-nasdaq` are each member 0 of its 0.25.0 set: a world
admitted under the membership rule with every class passing on each of four fresh seeds at 200 ×
100. The S&P's is the lag-free record's ledger (every graded row's CRPS in its record scale with
the sign cost, every row at weight 1.0) solved with every searched dial free except the eight the
record reads directly, held at the record's readings (the disaster family's five, `spreadDd` 3.0,
the breakeven premium `brkVol` 0.0055 and its nominal share `brkNominal` 0.68, the last two off the
TIPS era's record since the set reports the breakeven rows), and `discountLag` at 0; the search put
the recession channel's rate at 0.43 and its length at 1.4 years with the uniform recovery drag and
the recession's vol at 0, the boom's fade at a 6.5-year half-life (the manias' unwind at the
record's eight years and the valuation's persistence at its ten-year half-life), the crowd's
adjustment at 1.60, the noise scale at 1.12, the term state's innovation at 0.0031, the expectation
anchor 0.37, the yield's lag 28.6 and beta 0, the vol feedback 0.30, the CPI noise exponent 0.62
and the policy rule's growth term 0.017, the vol's answer to declines at 0.41 (attack 0.8,
half-life 5) and to the drawdown at 0.85 with the spiral's stress 3.33, the jump variance 0.092,
the vol of vol 0.018 and the leverage gain 4.6 solved around it; the long bond's cut of the beta
state 0.3 and the satellite at the set's channel dials (beta 1.3, tail drop 0.3). Its placement
over the four seeds' pooled 800 histories p 0.78, every bound passing on every seed. The Nasdaq's is the same
ledger solved on its own era, the disaster family's five and `spreadDd` 1.0 held at the record's
readings and `discountLag` at 0, the breakeven premium and its nominal share free since it grades
the breakeven rows on that era (0.0041 and 0); the search put the recession channel's rate at 0.14
with its vol 0.13 and the uniform recovery drag 0.79, the crowd's adjustment at 0.99, the noise
scale at 1.56, the term state's innovation at 0.0030, the expectation anchor 0.30, the yield's lag
24.4 and beta 0.033, the vol feedback 0.47, the CPI noise exponent 0.97 and the policy rule's growth
term 0; the volume channel at QQQ's, the long bond's cut 0.3 and the satellite at the set's channel
dials (beta 1.3, tail drop 0.4); placement p 0.68 over the pooled histories, every bound passing on
every seed. Both hold the equity's discount on the ten-year yield.

**The sets.** `0.25.0-sp500.json` holds 60 members and `0.25.0-nasdaq.json` 38, member 0 the
recipe: the members the set loop admitted under the membership rule, the loop a search over every
searched dial (each set's record dials fixed, the S&P's eight and the Nasdaq's six, so the set
samples what the record leaves uncertain and not what it pins) whose candidates the verdict judges
on four fresh seeds at 200 × 100. A member is admitted on one test over its four seeds, the
placement's conformal p over the pooled 800 histories above 0.10 (four separate tests at 0.10
rejected a correct world about twice as often, the record being shared); realism, mechanism, a hand
band or an undecided read fail it on any one seed. Each set is one loop round from its recipe (the
S&P's 71 judged, 59 admitted: 7 out on the placement, 4 on mechanism; the Nasdaq's
46 judged, 37 admitted: 7 on the placement, 1 on mechanism). A member's `score` and `worstRow` are the search's,
and its `coverageWeight` the export's — the inverse of its kernel density in the descriptor space,
mean 1 — so a consumer weighting members by it counts a near-duplicate once; `seededFrom` names the
loop's seed row. Against the 0.24.6 sets under the release rule (the record's CRPS under each set's
pooled single-history predictive, summed over every graded row in a fixed yardstick — the record's
resample sd where the row has one, the outgoing set's predictive sd elsewhere — bootstrapped over
members): S&P 88.05 → 50.53 on its 118 rows, difference −37.53 [−39.21, −35.95]; Nasdaq 119.51 →
57.77 on its 105 rows, −61.73 [−62.72, −60.43]; both significantly better. As
a set, each row also reports where the record falls among the set's pooled single histories, and a
row outside the central 95% is a set miss. The S&P set has none (the 0.24.6 set has seven: the
CPI's 4%+ spells and deflation share, the TIPS and ten-year legs' vol per duration, the CPI's news
by inflation seen, bond vol and the real yield's monthly change sd); its edge rows, every member
leaning the same way, are the bond stress share (the record at the 97th percentile), the time
under water 20% on the long record and the ex-post real rate's sd (the 94th: the members' declines
regain sooner than the record's), the lower wing's months (the 93rd), and the satellite's 63-day
relative trend and the profit declines' regain months (the 6th and the 10th). The Nasdaq set
has none (the 0.24.6 set has thirteen, the real-side rows it could not read among them); its edge
rows are the bar's volume-range correlation (the record at the 3rd percentile), the bond stress
share (the 97th), the profit declines a century and the equity's ten-day response to the real rate
(the 95th), the macro conditional lag (the 94th), the SMA10 decline avoided (the 92nd), the macro
spread's persistence and the satellite's five-day ratio (the 90th), the median decline length on
the long record (the 10th) and the satellite's 252-day relative trend (the 8th). What moved on the S&P's 118 rows: 80
nearer the record, 38 further; the largest gains on the real-side rows (in yardstick units, the
TIPS leg's vol per duration 10.1 → 1.2, the real yield's monthly change sd 6.3 → 1.0, the ten-year
leg's vol per duration 3.3 → 0.5, the CPI's 4%+ spells 2.3 → 0.3 and deflation share 2.1 → 0.9,
bond vol 2.8 → 0.7, the TIPS-equity correlation 2.2 → 0.5, the monthly stock-bond correlation 2.0 →
0.7 and its slope on inflation seen 1.9 → 0.7, the CPI's news by inflation seen 0.8 → 0.05) and
the 20-day variance ratio 2.9 → 0.9; further, the time under water 20% on the long record 0.3 →
0.9, the satellite beta 0.2 → 0.7, the 120-day variance ratio 0.7 → 1.1, the lower wing's months
0.3 → 0.7, the TIPS leg's depth vs vol 0.6 → 0.9, the vol-timing edge 0.4 → 0.7, the sector pair
correlation 0.3 → 0.6 and the sign trend 0.3 → 0.6, the rest 0.3 or under. On the Nasdaq's 105
rows: 65 nearer, 40 further; the largest gains the real-side rows the 0.24.6 world could not read
at all (the TIPS leg's vol per duration 11.2 → 0.8, the ten-year leg's 7.9 → 1.2, the TIPS-nominal
correlation 6.8 → 0.6, the breakeven's correlation with the yield 6.9 → 1.1 and its own change sd
6.5 → 0.4, bond vol 6.3 → 1.3, the breakeven's monthly change sd 5.4 → 0.4, the real yield's monthly
change sd 4.4 → 1.0, the bar's volume sd 3.2 → 0.3, the monthly stock-bond correlation 2.9 → 0.7,
the CPI's deflation share 2.5 → 0.8 and 4%+ spells 1.9 → 0.3, its news by inflation seen 1.6 → 0.1)
and the 20-day variance ratio 2.1 → 0.9; further, the bar's volume-range correlation 0.4 → 1.6,
profit declines a century 0.6 → 1.8, the bond stress share 0.9 → 1.4, the equity's ten-day response
to the real rate 0.5 → 0.9 and the SMA10 decline avoided 0.5 → 0.8, the rest under 0.3.

- Emit schema 32: the four columns above are present exactly when `tips > 0`, after `bond10`;
  `world` gained `tips`, `termVol`, `brkVol`, `brkNominal` and the five inflation dials; the gate
  block gained `tips`. A tips-off file is byte-identical to its schema-31 counterpart except the
  schema number and those keys. The world digests moved with the keys. The verdict runs the TIPS
  leg at duration 8 when the caller leaves it off, as it runs the nominal leg; every set file
  carries the new keys at zero, and a member without them is refused as before.
- `record_bands -tips` (and `jsrc/recordBands.sc -tips`, byte-identical) builds the fixture
  `tips-2026-10-11.tsv` from the FRED and French files; monthly records resample in five-year
  blocks (a year-over-year rate straddles a join in every month of a twelve-month block).
- `-emit` with the legs on and `-macro 1` is byte-identical across the twins on every column.

## v0.24.7 — 2026-10-10

**`-emitall` writes its paths in parallel.** A batch's TSVs and sidecars were written one after
another on the main thread, which was 91% of a 128-path emit: the simulation finished on every
core in 3.5 s and the writing took 35 s on one, whatever the core count. Each path's files
depend on that path, the spec and the shared verdict alone, so `write_emitted_batch` writes
them on rayon, and the output is byte-identical (256 of 256 files, folio's bundle command).
A 128-path x 48-year emit takes 6.6 s against 39.1 s on a 24-core VM.

- A path holding a non-finite value now refuses the whole batch before any file is written;
  0.24.6 wrote paths `0..k-1` and then refused path `k`, leaving a partial directory. The
  message and exit code are unchanged. `-emitpath` and `-emitf32` are untouched.
- The Scala twin is unchanged: nothing it is compared against moved.

## v0.24.6 — 2026-10-08

**Each set on its own record.** The Nasdaq set grades its timing rows, its bubble coupling, its
long-window multi-year rows and the variance-ratio profile's 250-session rung on the 1971-2026
splice of the Nasdaq Composite (daily returns through 1985-10-01) and the Nasdaq-100 (after), both
price indexes read from Yahoo Finance's ^IXIC and ^NDX histories. A row that reads the reward a timing
rule earns cannot test whether it lasts when it is read off the window the rule was selected on,
and the Nasdaq consumer's rules were selected on the NDX from 1990. The same rows read off the NDX
from 1990, QQQ 1999-2026 (the multi-year rows' equity window) and CRSP's century (the timing rows)
are reported, not graded. The unconditional rows (volatility, tails, the up-day share) stay on QQQ.
The S&P set is unchanged.

| Nasdaq row | graded record (splice) | previously graded |
|---|---|---|
| `sma10 decline avoided %` | 59.8 | 64.7 (CRSP) |
| `sma10 false-exit return %` | 7.66 | 5.82 (CRSP) |
| `sma10 exits per year` | 0.81 | 0.75 (CRSP) |
| `market sign12 trend %/mo` | 1.10 | 0.66 (CRSP) |
| `bubble coupling 3y` | +1.10 | +1.04 (NDX 1990) |
| `variance ratio 3y long`, `5y long` | 0.95, 0.91 | 0.98, 0.96 (NDX 1990) |
| `decline gap p90 y long` | 8.0 | 18.4 (NDX 1990) |
| `under water 20% % long` | 39.6 | 41.9 (NDX 1990) |
| 250-session rung | 1.204 | 1.255 (CRSP century, at 100 years) |

On seeds 1-4 at 200 × 100, `0.24.5-nasdaq` passes every class and places the splice's records
inside every graded band but the coupling's: the avoided share at the 84th-89th percentile (98th
against CRSP), the long-window multi-year rows between the 1st and 26th, the 250-session rung at the
31st-42nd. The coupling misses on every seed, at the 96th-98th percentile (93rd-95th against the
NDX from 1990). 29 of the 30 members of `0.24.5-nasdaq.json` pass the set rule under this grading;
member 13 misses `decline length p50 y long` on three seeds of four.

**Return per vol held at the record.** 0.24.5's search let the loss slide the recipes' drift
down: return per vol stayed inside its band, so no gate saw it, and every world column read a
lower return than the record's, the 3x legs about three times as much. `0.24.6-sp500` is
`0.24.5-sp500` at drift 0.1475 (0.1364): return per vol 0.69 against CRSP 1954-2026's 0.69 (0.61),
the median annual return 11.6% (10.4%) over 100-year paths. Against `0.24.5-sp500` on 24 fresh
seeds, paired, both pass every class and miss nothing on all 24, and the new recipe sits 0.51
closer to the record in summed distance a seed (t −5.2). `0.24.6-nasdaq` is
`0.24.5-nasdaq` at drift 0.1512 (0.1354), which puts return per vol at QQQ's 0.38 on seeds 1-4 at
200 × 100 where the 0.24.5 recipe reads 0.30, and at `inflSize` 0.081 (0.10), the median of the bond
re-solve's pooled chains (5–95% 0.057–0.111; its term premium and drift sit at their medians), which
brings `bond10 vol per duration` inside its band on every seed (1.13–1.19 against 1.19–1.26, a miss
on three of four) with every class passing and no row newly missed; every other dial is unchanged,
and `0.24.6-nasdaq-basket` carries the same drift and inflation regime. Against `0.24.5-nasdaq` on 24 fresh seeds, paired,
under this release's grading, it misses 1.00 rows a seed against 1.50 (better on 13 seeds, worse on
2; sign test p 0.007): the coupling on 21 seeds against 17, the 10-year rows on one against 17, the
rate floor share on two against none; every class passes on all 24 for both.

**The sets sample what the record leaves uncertain.** `0.24.6-sp500.json` and `0.24.6-nasdaq.json`
hold 30 members each, member 0 the recipe. One history pins the long-run drift, the term premium and
the inflation regime only to its own sampling width, and a set whose members shared one value would
tell a consumer it is known exactly. So members 1-29 are drawn from a Markov-chain sample over every
searched dial under the membership rule and the record's likelihood over every banded row and the
two bond crash rows: a Gaussian copula on the worlds' single histories, each row's marginal a kernel
density, so no row's scale is set by hand. The sample is seeded from the previous set, judged on
seeds 1-4, and chosen one member per quantile of its drift. Return per vol runs 0.47-0.73 on the S&P
(CRSP 1954-2026 0.69; drift 0.119-0.167) and 0.22-0.65 on the Nasdaq (QQQ 0.38; drift
0.118-0.224); the term premium's median is 0.16 and 0.12, the inflation regime's size 0.073 and
0.062. Every member passes every class on seeds 1-4 under the set rule; the sets miss 0.23 rows a
read on the S&P (0.42 for `0.24.5-sp500.json`) and 1.18 on the Nasdaq (0.95), 0.90 of them the
bubble coupling, which the recipe misses too. Each member carries `coverageWeight` 1/30: the set is
an equal-weight sample with the recipe one member of it. A sample twice the size, pooled with an
independent replicate, reproduces both sets within their sampling error.

**A set is scored against the record.** A median member's distance from the record rewards
members bunched at it, so it cannot test a set that samples a dial. Each set is now scored by a
proper score: on every graded row, the CRPS of the record under the set's pooled single histories
(30 members, seeds 1-4, 200 paths of 100 years each), divided by a fixed yardstick (the record's
own resample sd on a banded row, else the outgoing set's spread, frozen), summed over the rows. A
proper score cannot be improved by widening a set to cover the record or by bunching its members on
it. A set regresses when its summed score is worse beyond its sampling error, bootstrapped over
members.

| | rows | `0.24.5` set | `0.24.6` set | change, 95% interval |
|---|---|---|---|---|
| S&P | 56 | 29.01 | 26.22 | −2.78 (−3.66 to −1.99) |
| Nasdaq | 48 | 25.94 | 23.32 | −2.62 (−3.17 to −2.08) |

Both sets sit nearer the record beyond their sampling error. What moved:

- **S&P:** nearer on the up-day share (1.23 → 0.32), the 10-year leg's depth vs vol (1.43 → 0.63),
  the bond's depth vs vol (0.62 → 0.27), kurtosis (0.74 → 0.48) and crashes a century (0.86 →
  0.61); further on equity vol (0.62 → 1.01), the rate floor share (0.75 → 1.02) and the avoided
  share (0.47 → 0.72).
- **Nasdaq:** nearer on the 10-year leg's depth vs vol (0.92 → 0.21) and its excess return (0.90 →
  0.25), the bond's depth vs vol (0.53 → 0.23) and its volatility (0.50 → 0.27), and the inflation
  crash (0.50 → 0.29); further on the long window's 3-year variance ratio (0.74 → 0.95), the bubble
  coupling (1.98 → 2.18), the long window's 5-year variance ratio (0.45 → 0.62) and its 3-year
  p95 excess (0.30 → 0.47).
- **Rows outside the central 90%:** on the S&P the record falls there on the 3-year variance ratio
  (at the 3rd percentile of the members' single histories), the annual autocorrelation (the 4th)
  and the decline gap p90 y (the 5th), and the set's leverage corr reads at the 97th percentile of
  the record's own resamples; on the Nasdaq only the bubble coupling 3y (the record at the 98th).

**The volatility exit, at 1x and 3x.** Two record-band rows read the consumer's simple
volatility exit, written down completely: hold the index while the sample sd of the last 24 daily
returns of the printed close is under 1.5%, cash at the short rate at or above 2.0%, keep the
position between, decided at a close and filled at the next; the 3x leg reset daily with financing
at the rate plus 0.60% and a 0.86% expense ratio. `vol-exit timing pts/yr` is the rule at 1x less
buy-and-hold; `vol-exit 3x interaction pts/yr` the rule on the 3x leg less the leg held, less the
timing row. QQQ 1999-2026 reads +4.1 and +23.2 (bands −2.7 to +13.0 and +2.2 to +50.4); CRSP
1954-2026 −0.5 and +1.1 (−1.7 to +1.1, −1.8 to +5.7). The verdict judges both; the loss weighs them
0. Both 0.24.6 recipes and every member of both 0.24.6 sets read inside on seeds 1-4.

**Streamed output.** `-emitf32 F` writes the paths `-emit` would write as one file of
little-endian f32 cells, path-major (path, then column, then session), with one sidecar for the
chunk; `-emitcols` picks the columns and their order. A path's bytes do not depend on the chunk
that holds it, and paths are written a batch at a time, so a bundle of thousands is a few chunks:
200 paths of 56 years in 36 columns make a 406 MB chunk written in 1.7 s on 24 cores, verdict
included. Every chunk carries the `-emitgate` ensemble's verdict, whatever its size; `-emitgate 0`
and `-validate` are refused with it. Values are the simulation's doubles at single precision; the
TSV prints the same doubles at six decimals, so the two differ by the TSV's rounding, most relative
to the smallest values such as `rate`. The Scala twin's chunk differs from the Rust one in about one
cell in three million, by one f32 ulp.

**The basket is a null world, graded only against the client's own ruler.** The basket's names
are exchangeable by construction: a shared leg on the primary plus each name's own idio and
symmetric jumps, every name at the same expected drift. A rule that ranks them has zero expected
edge, so the basket measures a rule's false-positive rate, and with `-basketdrift` swept up the
dispersion it would need. No set grades a basket any more; a run grades one against a ruler it
names:

- `record_bands -basket -closes WIDE.csv -closesdate D` measures a ruler from one wide CSV: `date`,
  the index named by its ticker, one column per name, a cell empty before a listing or after a
  delisting. Each row is read on the names present, with each name's coverage recorded. A name
  under 252 sessions stays in the aggregate and the tail coincidence but out of the per-name and
  pair ranges. Every row uses the model's own definition, so idio share is read on the aggregate.
  The Scala twin is `jsrc/recordBands.sc -basket`, byte-identical.
- `-basketruler FILE` grades the eight basket rows and the mechanism row against the ruler. It sets
  N to the ruler's names and the four dials to its fitted ones, on a `-worldset` member as on a
  recipe. The model reads under the ruler's
  coverage: name k counts over its listing's share of each path. A 45-name model's aggregate is
  therefore read against the 10 to 45 names the record held, not all 45, since diversification
  moves the aggregate rows by most of a band. A ruler whose record fails the mechanism premise is
  refused, and so is one without fitted dials.
- `-solvebasket` fits the dials to a ruler by coordinate descent at 12 × 30, confirms them at
  `-paths` × `-years`, and writes them into the ruler with the solve's version, seed and primary.
- `basket-ruler-smh8-qqq-2026-10-04.tsv` is an example ruler: SMH's eight largest holdings as of
  2026-10-02, against QQQ, from Yahoo Finance's adjusted closes. At its fitted dials on `0.24.6-nasdaq-basket`
  every basket row and the mechanism pass at 200 × 100. `basket-2026-10-03.tsv` is gone.
- The `*-basket` recipes keep their dials and eight names, emitted ungraded without a ruler. A
  basket costs about 0.2 ms and 0.23 MB a name per 100-year path: a 200 × 100 verdict reads in
  1.2 s at 8 names and 2.4 s at 45.

**What a leverage warning is worth.** Beside the build-up hazard, the macro panel reports its
warnings: stretches the conditions index spends in its top decile, runs fewer than a quarter apart
merged into one.

- **False alarms:** the share of warnings no 20% peak followed within a quarter of their end. The
  record reads 75-88% over 20 warnings since 1990 (CRSP, SPY, the NDX; 16 on QQQ's window), and the
  worlds 79% (`0.24.6-sp500`) and 75% (`0.24.6-nasdaq`).
- **The all-clear:** the chance of a 20% peak within a quarter from the quarter after a warning
  ends, over the unconditional chance. The record reads 0.28-0.38x and the worlds 1.0x. The record's
  figure rests on one peak, March 2000, so it is reported, not graded.

**Satellite depth rows at the record's drift.** The satellite's d5, d10 and crash ratios read both
legs with their own realized drift replaced by SPY's and QQQ's over 1999-2026 (8.24% and 10.26% a
year). Read raw, the d5 ratio rose 0.035 per 0.01 of the world's drift, so one 27-year window's
drift capped the S&P set's long-run drift; it now moves 0.007 per 0.01 and still answers to the
coupling. The d10 band is 1.1-2.2 (0.7-2.2); d5 stays 1.0-1.7. The coupling fixture is
re-measured from Yahoo Finance's adjusted closes (`joint-coupling-2026-10-03.tsv`), with the depth rows'
window and blocks beside it. Every member of both sets passes all three rows on seeds 1-4.

**A 10-year bond, and bonds that earn a term premium.** `-bond10 D` runs a second bond at duration
D. It takes the bond's own state and every flow the bond takes, each scaled to its duration, with
its noise on its own stream, so every other series is bit-identical with it on or off; `-emit` gains
`bond10`. The verdict runs it at duration 8 and grades it against FRED's DGS10 read as a par bond,
1962–2026, on three rows with their own joint band (`bond10-2026-10-05.tsv`):

| row | record | band |
|---|---|---|
| `bond10 vol per duration` (each session's return over the duration it was bought at) | 1.03 | 0.88–1.20 |
| `bond10 depth vs vol` | 0.54 | 0.13–1.44 |
| `bond10 excess return pts/yr` (log return over the short rate) | 0.78 | −1.37 to 3.06 |

Every bond used to earn the short rate alone: about a point a year less than a real 10-year over
1962–2026, so it climbed out of its drawdowns too slowly for its volatility. `-termpremium` gives
every bond the short rate plus the premium times its duration. At 0.10 a year of duration the leg's
excess sits on the record; the record pins the premium only to about ±0.11, so the sets sample it as
they sample the drift. At 0.10 the recipes read 1.11 / 1.14 per year of duration, 1.16 / 1.01 under
water and +0.76 / +0.81 excess (S&P / Nasdaq) on seed 1, the Nasdaq's at the inflation regime its
re-centre set (above).

**The bond crash rows on the record since 1962.** `bond growth-crash` and `bond infl-crash` are
graded against a 20-year Treasury from FRED's DGS20 over the set's index's declines of 15%+ since
1962: the market's for the S&P (+9.5 on ten growth episodes, −6.3 on seven inflation ones;
`crash-response-1962-2026-10-05.tsv`), Ken French's HiTec's for the Nasdaq (+3.8 on sixteen, −3.3
on six; `crash-response-1962-hitec-2026-10-06.tsv`). They are single-history rows: the record must
fall inside the joint band of the world's 64-year histories that, like it, hold declines of both
regimes. A decline is an inflation episode when CPI year over year rose over it and stood at 4% or
more at its trough, the records' rule, which the model reads on its own CPI. The TLT era's
+7.0 / −27.9 is reported beside them: its one inflation episode, 2022, held the inflation regime
high enough to push the 10-year bond's volatility per year of duration past its record. Both
recipes place the records inside the band on seeds 1–4: the S&P at the 56th–65th (growth) and
85th–92nd (inflation) percentiles, the Nasdaq at the 16th–25th and 81st–86th.

**A record horizon's read computes only what its rows take.** A banded row is read at its
record's length, so a verdict measures its ensemble three or four times more, cut to 24, 64 and 72
years for the S&P and to 24, 27, 56 and 64 for the Nasdaq, and each of those reads computed every
per-path statistic for the handful of rows it serves. Each read now computes the families its rows
name (`PathNeeds`: the equity rows, the clustering lags, the rate rows, the long bond's, the
10-year leg's), by the same functions on the same series, so every verdict, sidecar and emitted
path is byte-identical. A 200 × 100 read costs 7% less CPU on 24 threads (22.1 → 20.5 s); the
simulation is about 70% of a read's CPU and the rest of the measuring 25%.

**A term-premium move re-reads from a cache.** The term premium reaches nothing but the two bonds,
and a bond's session takes from the rest of the simulation only the rate, the equity's stress, the
slow and news legs' repricings and one draw. `sim_paths_taped` records those per path,
`replay_bonds` runs the bonds alone under another premium, bit-identical to `simulate`, and
`tp_reread` returns a moved world's statistics, fidelity rows and readings bit-identical to a full
read, from a `TpKeep` of the current world's read. A sampler that moves the premium alone pays a
fifth of a read for that move:

| 200 × 100, 24 threads | S&P | Nasdaq |
|---|---|---|
| full read | 0.84–0.97 s | 0.69–0.80 s |
| taped read and cache | 0.87–1.04 s | 0.78–0.88 s |
| term-premium re-read | 0.17–0.19 s | 0.18–0.22 s |
| cache's data per read (`TpKeep::bytes`) | 507 MB | 516 MB |
| process memory per cached read | about 0.70 GB | |

The cache copies what it keeps into fresh allocations: kept in place, the read's own vectors pinned
the memory around them and four cached reads held 7.7 GB where they now hold 2.8.

A world whose macro panel is a sibling path's (`-macronull`) is not replayed.

**A read does the same work once.** Every output is byte-identical:
- **One ensemble for the report and the verdict.** The report reads the verdict's ensemble with the
  series the verdict added dropped. A caller whose world left a derived series off had the same
  primary simulated twice.
- **The leg alone re-read.** Once the 10-year leg alone is dropped, the report re-reads the leg's
  statistics, not all of them.
- **Channel readings only for the full read.** The derived channels' readings are computed only for
  the full read, never for a record horizon's or the leg's.
- **Cheaper calendar and percentiles.** The month ends take one calendar conversion per month, not
  two per session. The sector windows are read in place, and the 3-year 95th percentile is selected
  rather than sorted.

| 200 × 100 read, CPU seconds | S&P, 1 thread | S&P, 24 threads | Nasdaq, 1 thread | Nasdaq, 24 threads |
|---|---|---|---|---|
| before | 11.2 | 20.0 | about 13 | 22.2 |
| after | 8.4 | 15.0 | 8.6 | 16.1 |

**The Scala twin's session loops compile.** C2 cannot compile a session loop the size of the price
loop as one method, and the profiled code that runs instead serializes every core. The price loop
and the derived channels now run each session as small methods on a per-path state class, which C2
compiles within the first paths. The per-path statistics read primitive arrays: the volatility exit,
the sector rows, quantiles by selection, and a macro member's trailing rank only at the sessions its
rows read. Every output is byte-identical.

| 200 × 100 S&P read, 24 threads | CPU seconds | wall seconds |
|---|---|---|
| Scala one-shot CLI read, before | 318 | 30.5 |
| Scala one-shot CLI read, after | 105 | 6.3 |
| Scala one-shot CLI read, after, `-XX:TieredStopAtLevel=1` | 57 | 3.9 |
| Scala warm read in a long-lived JVM, before | 202 | 9.5 |
| Scala warm read in a long-lived JVM, after | 34 | 1.8 |
| Rust read, for comparison | 13–14 | 1.0 |

The warm rows time the simulation, statistics and rows alone. A one-shot read runs fastest on C1
alone (`-XX:TieredStopAtLevel=1`). A long-lived JVM should keep the default, which is about a quarter
faster once warm.

**The Rust binaries reuse freed memory.** The simulator's binaries link mimalloc v2 and set it to
purge freed memory only after a second unused, first thing in `main`. mimalloc v3 handed every freed
large buffer back as fresh pages, whatever its purge setting, so a 200 × 100 read took 1.7 million
page faults and a fifth of its CPU in the kernel. Within the second a read's buffers come back
committed, and a long-lived process still returns what it stops using. Outputs are byte-identical.

| 200 × 100 read, 24 threads, one `market_sim` process | before (v3) | after (v2, 1 s purge) |
|---|---|---|
| CPU seconds, S&P | 14.3 | 12.0 |
| CPU seconds, Nasdaq | 16.0 | 11.9 |
| wall seconds, S&P | 1.06 | 0.77 |
| kernel seconds, S&P | 3.4 | 1.0 |
| peak working set, S&P | 2.4 GB | 2.9 GB |

Repeated reads in one process gain more: 0.99 → 0.64 s wall each, with kernel time 2.75 → 0.22 s,
the working set settling about 1 GB higher. Never purging (`keep_freed_memory`) is no faster, and
a long-lived process then holds every thread's peak.

**Upgrading**

- **Sidecar schema 28 → 31.** `reportedRows` follows `fidelity`: each a `fidelity` row led by its
  `window`, never in a verdict (`miss` says only where the record would fall); `[]` where the set
  reports nothing. The Nasdaq's `fidelity` list no longer holds the eight QQQ multi-year rows.
  Schema 31: `columns` gains `bond10` where the leg runs, `channels.bond10` names its duration and
  source, `verdictSeries` gains `bond10`, and `fidelity` gains the three `bond10` rows.
- **Bonds earn their term premium.** The default and the 0.24.6 recipes carry `termPremium` 0.10, so
  every emitted bond earns its duration times 0.10 a year over the short rate: 1.35 a year on the
  13.5-year bond. A result that holds bonds moves.
- **The bond crash rows are single-history rows.** Their sidecar `fidelity` entries carry the
  record's `percentile`, `historyBand` and `horizonYears` 64 in place of a ratio, and the loss prices
  them linearly (`ADDITIVE_TARGETS`). `bondGrowth` / `bondInfl`, and the 10-year leg's, classify a
  decline by the records' CPI rule, not by its mean inflation pressure, so every world's readings
  move.
- **Two new dials in every world block**, `bond10` and `termPremium`. Every set file carries them, 0
  in every frozen world, and every world digest moves (the default reads `517685b907e693d8`).
  `termPremium` is the search's last range, 0–0.30; it is sampled, never priced.
- **The basket's verdict.** No world is graded on a basket unless the run names a ruler:
  - The verdict world no longer turns a basket on, so a world without one simulates none.
  - The sets' verdicts drop the basket rows; the members are unchanged.
  - `verdictSeries` loses `logBasket` and `logName*`.
  - `verdictChannels.basket` reads `source` `emitted` or `off` and gains `graded`.
  - `channels.basket` is `{ "ruler": null, "graded": false }` for a basket run without a ruler. With
    one it carries the readings, `graded: true` and `ruler`: file, digest, index, basis,
    closesDate, window, names, minSessions, `readUnder`, per-name coverage, the rows with records
    and bands, the mechanism and the dials.
  - `logName*` are graded series only with a ruler; `logBasket` is never graded.
  - A run with a ruler omits `logBasket` from the TSV and the stream; an `-emitf32` run's
    `-emitcols logBasket` brings it back.
- The 250-session rung reads each era's record among the world's histories cut to that era's
  length, and a set grades the era of its own index nearest the run's years. The S&P at 100 years
  reads as before.
- The Nasdaq's loss spreads at the splice's 56 years: the avoided share 0.27, the coupling 0.32,
  the long window's variance ratios 0.22 / 0.33 and decline gap 0.43.
- Schema 30 also covers the `-emitf32` chunk's sidecar: `format`, `layout`, `columnsAbsent` and
  `paths` (`first`, `count`, the seeds and the calendar) where a TSV's carries `header` and `path`;
  `episodes.paths` holds each path's index and rows; `gate.gradedSeries` and
  `gate.ungradedChannelSeries` list only the file's columns. The TSV and its sidecar are unchanged.
- API: `write_emitted` takes an `EmitSpec` (world, years, seed, start date) and a `Verdict`
  (`verdict_of`: the gate ensemble's statistics, fidelity rows and reported rows); new
  `write_f32_chunk`, `emit_table`, `EmitColumn`, `emit_column_known`, `reported_record_rows`,
  `ReportedRecord`, `ReportedRow`, `RowFamily`; `Anchors` gains
  `vr250_eras` and `reported`, and `multi_year` is an `Option`; `vr250_era_of` takes the set's
  eras and fractional years; `variance_ratio` is public. The Scala twin matches.
- The `return per vol` gate is the record's own joint band: `return per vol 0.31-1.09` on the S&P
  (was `0.50-0.85`), `return per vol -0.18-0.97` on the Nasdaq (was `0.27-0.47`). A reader matching
  the gate's label sees the new band in the name.
- A set member's `seededFrom` names the chain particle it was drawn from (run id, founder index).
  Its `score` is the chain's estimate of the record's log-likelihood under that member, the copula
  over every banded row and the two crash rows at the read that accepted it (about 0.9 from read to
  read), not a search score, and its `worstRow` reads `chain log likelihood`.
- `record_bands -bond10 -yahoo DGS10.csv -fred DFF.csv` prints the three `bond10` rows (twin:
  `recordBands.sc -bond10`).
- Rust: `World::bond10`, `World::term_premium`, `VERDICT_BOND10`, `BOND10_BAND_ROWS`,
  `bond10_readings` and `bond10_resamples`. Scala: `World.bond10`, and `World.ext: WorldExt` holds
  `termPremium` (a JVM constructor takes at most 254 parameter slots, and `World` reached it).
- API, the selective read: `PathNeeds` (`ALL`, `NONE`, `BONDS`, `of_rows`) and
  `measure_needs(sims, years, needs)`, with `measure` the full read; `fidelity_rows_with_readings`
  returns the rows and the `HorizonReadings` they came from, and `rows_from_readings` builds the
  rows from them. `HorizonReadings` gains `extreme_by_path`, every extreme row's reading per path in
  path order with NaN where a history has none, and `banded_by_path`, every banded row read on each
  path alone at its record's horizon, the same way. Every banded row is one history's statistic, so
  each per-path reading stands beside the record's one history; they come from the reads the
  ensemble's statistics already take. Scala `PathNeeds`, `measureNeeds`, `fidelityRowsWithReadings`,
  `rowsFromReadings`, `extremeByPath`, `bandedByPath`.
- API, one ensemble per read: `report_world` returns the verdict world whenever the report and the
  verdict read the same `(paths, years)` and the macro panel is the world's own, and
  `as_callers_paths` turns its paths into the caller's; `PathNeeds::LEG` and
  `WorldStats::with_bond10_from` read the 10-year leg alone. Scala `reportWorld`, `asCallersPaths`,
  `PathNeeds.Leg`, `withBond10From`.
- API, the term-premium replay: `BondTape`, `simulate_taped`, `sim_paths_taped`, `replay_bonds`,
  `TpKeep` (`new`, `bytes`), `tp_reread` and `WorldStats::with_bonds_from`. Scala `BondTape`,
  `simulateTaped`, `simPathsTaped`, `replayBonds`, `TpKeep`, `tpReread`, `withBondsFrom`.
- API, the allocator (feature `fast-alloc`): `fast_alloc::reuse_freed_memory`, which a binary that
  installs mimalloc calls first in `main`, and `keep_freed_memory`, never purging, for a one-read
  process; the crate's mimalloc dependency builds v2.
- API, the bond crash rows: `Anchors` gains `bond_crash_window`, `bond_crash_years` and
  `bond_crash` (Scala `bondCrashWindow`, `bondCrashYears`, `bondCrash`); new `BOND_CRASH_ROWS`,
  `BOND_CRASH_ALPHA` and the reported `BOND_TLT_RECORD` (Scala `BondCrashRows`, `BondCrashAlpha`,
  `BondTltRecord`, and `crashIsInflation` / `bondCrashOf`, the rule and one history's reading).
- `record_bands`: `-splice FILE -at DATE` continues a `-yahoo` series with a second file's returns
  dated after DATE, repeatable and applied in order; a `-yahoo` or `-splice` file may be a
  `dlog_adj_close` CSV, FRED's `observation_date,DGSn` yields (read as an n-year par bond rebought
  each observation) or Ken French's daily industry file with `-column NAME`, told apart by the
  file. A licensed record frozen at its last date continues on a published proxy this way (TLT on
  DGS20, QQQ and the NDX on French's HiTec); the fixture headers carry the commands. `-timing` reads
  `-yahoo`; `-coupling` also prints `variance ratio 250d`.
- New `SAT_REF_DRIFT` (`SatRefDrift`): the satellite depth rows' reference drifts.
- `channels.macro` gains `warnings`, `falseAlarm` and `allClear` (schema 30 covers them); new
  `WARNING_MERGE` and `WARNING_HORIZON`.
- `macro-2026-09-06.tsv` is read from published sources (FRED's CSVs, Yahoo Finance, Ken French), each series
  cut where it was first measured. Every row reproduces but those on the revised series
  (NFCILEVERAGE, TOTBKCR, GDP), which move in the second or third decimal: the quarter hazard reads
  2.72 / 2.20 / 2.04 / 1.44 on CRSP / SPY / NDX / QQQ, where it read 2.74 / 2.21 / 2.05 / 1.45. No
  shipped band moves.
- The Nasdaq record bands' QQQ rows and both sets' TLT bond row are read from Yahoo Finance's
  adjusted closes taken 2026-10-04: records move in the sixth significant figure and band edges in
  the third decimal at most (`bond depth vs vol` 1.029058, the Nasdaq vol-timing record 1.395705),
  and no member of either set changes band membership. Every row of `recordbands-2026-09-26.tsv`
  now regenerates from published sources.
- API, the basket:
  - `Anchors` loses `basket_corr`, `basket_beta`, `basket_vol_ratio` and `basket_name_vol_band`, and
    gains `basket_ruler`.
  - `ChannelDials` loses its basket fields.
  - `measure` no longer reads the basket; `measure_for` reads it against the anchors' ruler.
  - `basket_stats` gives way to `basket_reading` and `basket_read`.
  - New: `BasketRuler`, `RulerName`, `RulerDials`, `BasketBand`, `BasketRead`, `BasketCloses`,
    `parse_basket_ruler`, `load_basket_ruler`, `parse_basket_closes`, `basket_ruler_tsv`,
    `ruler_with_dials`, `ruled_basket`, `solve_basket`, `with_basket_dials`, `primary_digest`,
    `BASKET_ROWS`, `BASKET_MECHANISM_ROW`, `SOLVE_BASKET_SPEC` and `SOLVE_BASKET_START`.
  - The Scala twin matches.
- `fidelity` gains `vol-exit timing pts/yr` and `vol-exit 3x interaction pts/yr` (schema 30 covers
  them). New `VOL_EXIT_ROWS`, `VolExitDay`, `vol_exit_of`, `vol_exit_days_of_path` and
  `vol_exit_resamples`; each set carries 22 `RecordBand`s. `record_bands -volexit` reads a
  `date,close,adj_close` file (`-closes`) or CRSP (`-french`) beside a `-fred` rate.
- **Speed.** A world's measurement reads in about half the time with the derived channels on,
  bit for bit the same: month ends come from integer calendar arithmetic, and the correlations
  and clustering lags sum `MatD`'s way without its temporaries.

**Calibration search** (`market_sim_search`), in both harnesses:

- `-stage P` reads the first P paths alone and rejects a candidate when two or more rows fail
  there; one that passes reads the rest, and the whole read is the unstaged one bit for bit.
  `-stagecheck P` records the prefix's verdict without acting on it.
- `-project DIAL:ROW` solves the dial for the row's record instead of stepping it: from the
  parent's reading, along the row's slope in the dial read on the first seed world at the start.
  The solve reads 8 significant digits, so the twins solve the same value. The 0.24.6 sets'
  searched members came out of it; the members carried over from 0.24.5 had their drift solved
  directly on four fresh seeds each.
- `-seedworlds F` seeds from worlds given as TSV rows.
- `-noregressset F` prices each row against the median member of a set's judged reads.
- The search directory gains `cands.tsv` (every candidate's dials and seconds), `held.tsv`,
  `stage.tsv` and `reference.tsv`.

## v0.24.5 — 2026-10-03

Written as one change from 0.24.4. Three new recipes, `0.24.5-sp500`, `0.24.5-nasdaq` and
`0.24.5-nasdaq-basket`, pass every class on 32 fresh seeds at 200 × 100 and miss no record row,
under a verdict that grades far more of the record than 0.24.4's. The default world is unchanged
(its digest equals the `0.24.4` row's). Every earlier recipe and set is bit-identical, except for
the panel's `macroIvol`.

**Upgrading from 0.24.4**

- **Sidecar schema 18 → 28.** A reader pinned at 18 finds:
  - `worldDigest` after `world`: sixteen hex digits, a 64-bit FNV-1a over the `world` block with
    each dial written as its IEEE-754 bit pattern. It identifies the world exactly, and both twins
    write the same value. Key a cache of paths on the version, the world digest, the seed, the
    path index and the length together.
  - `episodes`: every 20%+ decline of the path from its trailing-year high, nested declines
    included, with its joint shape. The fields are `peak`, `trough`, `regain`, `sessionsToTrough`,
    `sessionsToRegain`, `runUp3y`, `depth`, `volPeakOverMedian`, `worstSession`, `worst20`,
    `rateChange` and `spreadRise`. They are read on `logTraded` when the file has it.
  - `gate.verdictSeries` (everything the verdict graded) and `gate.verdictChannels` (each
    channel's dials as the verdict ran it, `emitted` or `anchored`).
  - `channels` on every file, led by the level the verdict's channels were sampled at.
  - `gate.reported`: the readings and records of `largest 3y run-up`, `longest calm stretch` and
    `equity d20 vs real`.
  - On every fidelity row, `historyBand`: the joint band of single histories on a single-history
    row, null elsewhere. Single-history rows carry `"aggregation": "single-history"`.
  - The new dials in `world` (below).
  - With `-macronull 2`, `nullMacroSpread` .. `nullMacroOutput`. With `-sectors K`,
    `logSector1..K` after the basket's columns, plus `channels.sector` and
    `verdictChannels.sector`.
- **Flags.** `-version` is unchanged: the bare version string. `-digest` prints the digest of the
  world the other flags select. `-buildid` prints the version, `+`, and a digest of every world
  `-atrelease` resolves. `-atrelease 0.24.4` resolves the 0.24.4 default.
- **API.** `write_emitted` / `writeEmitted` take two more arguments, the verdict world and one of
  its paths. Pass `verdict_world(anchors, w)` and a path simulated from it.
- **`macroIvol` moves on every recipe's panel.** The implied vol's own noise is 0.04, not 0.02:
  its persistence read 0.85 on the Nasdaq recipe, the top of its band (VIXCLS 0.77), and now
  reads 0.82 (S&P 0.78). No other member moves, and no price.
- **Dividends.** The emitted `price` is the total-return level, so a reader that accrues
  `divYield` on top of it counts the dividends twice.
- **Search.** `-fitness` totals are not comparable with 0.24.4's: rows entered and left the loss.
  There are 80 searched dials, not 48, so a 0.24.4 search archive refuses to resume. Wider search
  ranges: `rateMean` 0-0.08, `easing` 0-0.15, `valuePull` to 0.10, `recoveryFloor` from 0.01,
  `boomLen` to 16.

**New dials.** Each is off at its default and bit-identical there. Every earlier recipe and set
carries the default.

| dials | the mechanism |
|---|---|
| `-boomrate` `-boomsize` `-boomlen` `-boomfade` | the boom regime: a rare multi-year melt-up of perceived fair value, Poisson on its own stream, a rise of `-boomsize` log over `-boomlen` years repriced the same session. It fades at a `-boomfade`-year half-life (default 1) after the build, which is the drawdown that arms the bust swing; a world without the swing fails the variance-ratio profile under a boom |
| `-recessrate` `-recesssize` `-recesslen` `-recessrecover` `-recessnews` `-recessvol` | the recession: the disaster's shape started by stress, on its own stream, the price repriced with the earnings; while it runs the news rate is multiplied, and the noise and vol state by e^`-recessvol` |
| `-recessreprice` `-recessbase` `-recessshape` `-recessrecmult` `-recesscredit` `-recessinfl` | the slow decline. In order: the share of each step the price takes the same session, the rest a gap the value channel trades through; a calm base in the onset hazard; a convex slide whose sessions take shares growing as (t/T)^k; the recovery's length as a multiple of the decline's; onset terms for the credit growth gap past the regime's threshold and for inflation past the regime edge. Defaults 1 / 0 / 0 / 2 / 0 / 0 |
| `-overshoot` `-overshootrate` | the transient share of the spiral's amplification of a session's flow and noise, given back at `-overshootrate` a session (default 0.1) |
| `-regimedrift` | while a credit-regime spell runs, the fundamental and the price fall together by this times the spell's level a session, so the value pull does not buy it back |
| `-volpull` | the value pull's damp is divided by 1 + this × (fast realized vol over its four-year level, less 1, floored at 0): a gap opened in a turbulent decline is bought back as the vol settles |
| `-floorhold` | while the drawdown exceeds this (log), the policy accommodation does not unwind, so a rate eased to zero stays there until the market recovers |
| `-discountlag` `-discountref` | the equity markdown reads EWMAs of the policy rate at these horizons in years |
| `-disasteranticipate` `-disasterovershoot` | the disaster's recovery priced from the trough (a share of the recovery still to come), and its valuation leg (the market sees the fundamental less a share of the decline so far) |
| `-spreaddd` | the macro spread's level per unit of log drawdown from the trailing-year high, smoothed at a 10-session half-life: the persistent component the spread lacked |
| `-driftsd` | the sd a year of the drift the fundamental redraws every 1-11 years (default 0.04, the literal it replaces) |
| `-delevrate` `-delevfrom` `-delevsize` `-delevlen` | forced selling, started at a rate rising with the years since the last 20% drawdown, times the credit stock's growth in sds; a flow through the market's own step |
| `-satcyclesd` `-satdrifthalf` `-satlevelhalf` | the satellite's relative cycle: a persistent relative drift integrated into a relative level that reverts |
| `-sectors K` `-sectoridio` `-sectordriftsd` `-sectordrifthalf` | K sector legs: each a beta on the primary at the record's cross-sectional dispersion, idio on the vol state, and a centred AR(1) relative drift |
| `-macronull 2` | the paired control in one pass: the path's own macro columns graded as at `-macronull 0`, the sibling path's beside them (bit for bit what `-macronull 1` uses) |

**The recipes.** The mechanisms each carries, with their values; `-atrelease` and the sidecar
carry every dial.

- `0.24.5-sp500`, the S&P recipe, after `0.24.4-sp500-channels`:
  - the disaster at 1929-32's trend-free readings off Shiller's earnings and the CRSP daily index:
    1.5 log over 3 years, half regained over 5, the valuation leg 0.31, the recovery priced from
    the trough;
  - the spread's drawdown term at 3.0;
  - a drift regime of 0.005, with growth not capitalized (`capYears` 0.05);
  - 1.4 booms a century of 1.0 log over 12 years, fading at 1.7;
  - the credit-started recession: rate 0.08, credit 10, a 0.47-log convex slide over 1.5 years,
    half repriced, 0.8 regained over its own length, news 2.5x;
  - the overshoot at 0.8 and 0.2;
  - the policy at easing 0.11 and rate mean 0.066;
  - the satellite's relative cycle and ten sector legs.
- `0.24.5-nasdaq`, the Nasdaq recipe, after `0.24.4-nasdaq`:
  - 1.8 booms a century of 1.8 log over 1.4 years, fading at 2.1;
  - deleveragings at 1.04 a year per year of calm beyond 3.3, of 0.27 log over 0.11 years;
  - the credit-started recession at the Nasdaq's scale: rate 0.08, credit 6, a 0.35-log convex
    slide over 1.5 years, its vol 0.15;
  - the overshoot at 0.4, the regime drift at 0.00076, the spread's drawdown term at 1.0;
  - a rate mean of 4.5% with the floor holding.
- `0.24.5-nasdaq-basket`: `0.24.5-nasdaq` with `0.24.4-nasdaq-basket`'s eight-name basket, the
  satellite's relative cycle and ten sector legs.
- The Nasdaq anchors' spreads are frozen at `0.24.5-nasdaq` (`-noise`, 200 paths). The S&P
  anchors' spreads are the default world's.

**Before and after.** Medians over seeds 1-4 at 200 × 100 under this release's verdict; "miss"
marks a row outside its record's band on half the reads or more.

| row | S&P record | `0.24.4-sp500-channels` | `0.24.5-sp500` | Nasdaq record | `0.24.4-nasdaq` | `0.24.5-nasdaq` |
|---|---|---|---|---|---|---|
| record-band misses a read | | 4.5 | 0 | | 6.3 | 0 |
| 10-month exit avoids, % of a decline's fall | 64.7 | 42.4 | 58.2 | 64.7 | 34.8 miss | 43.6 |
| median 20% decline, years | 0.66 | 0.47 | 0.99 | 0.32 | 0.46 | 0.95 |
| kurtosis | 21.8 | 32.0 | 24.8 | 9.6 | 9.6 | 10.1 |
| upper / lower wing months % | 7.6 / 6.7 | 0.3 / 3.0 miss | 6.1 / 6.7 | 7.6 / 6.7 | 5.9 / 8.0 | 6.6 / 6.8 |
| variance ratio 3y | 0.75 | 1.27 | 1.12 | 0.99 | 1.21 | 1.25 |
| variance ratio 250d | 1.03 | 1.08 | 1.33 | 1.11 | 0.76 | 1.21 |
| short rate % | 4.60 | 4.36 | 4.29 | 2.14 | 4.68 miss | 2.07 |
| rate floor share % | 14.6 | 0.1 miss | 9.5 | 37.3 | 0.0 miss | 24.1 |
| post-trough rate % | 4.22 | 4.60 | 4.66 | 2.38 | 4.55 miss | 1.98 |
| bubble coupling 3y | +0.11 | −0.08 | +0.04 | +1.04 | −0.11 miss | +0.13 |
| vol-timing edge pts/yr | −4.2 | −2.8 | −3.7 | +1.4 | −2.2 | −0.3 |
| bond growth-crash / infl-crash | 7.0 / −27.9 | 6.7 / −36.9 | 6.0 / −33.4 | 7.0 / −27.9 | 4.5 miss / −25.5 | 5.2 / −25.4 |
| valuation dispersion | 0.30 | 0.21 miss | 0.30 | 0.30 | 0.38 | 0.41 |
| leverage hazard (record 2.0-2.7) | | x1.61 | x1.68 | | x1.58 | x1.74 |

The Nasdaq timing rows read CRSP's record, not the Nasdaq's, so the Nasdaq record sits at the
worlds' 97th percentile on the 10-month exit. `0.24.4-nasdaq` also failed the sector trend gate
on one read of four.

**New graded rows.** All are in `gate.fidelity` with their bands, and every verdict grades them.

- **Conditional and extreme rows.**
  - `vol-timing edge pts/yr`: hold the index while its 24-session realized vol is under the
    series' own 60th percentile, cash at or above the 80th; log growth less buy-and-hold's.
    QQQ +1.4, CRSP 1954-2026 −4.2.
  - `bubble coupling 3y`: the mean 3-year run-up into 40%+ declines' peaks less the mean at every
    all-time high. The record is placed among single histories of its own window: NDX 1990-2026
    +1.04, the CRSP century +0.11.
- **Longer variance ratios.** `variance ratio 120d` and `variance ratio 250d`, record-band rows.
  The variance-ratio profile's 250-session rung is graded against the CRSP era nearest the run's
  length: 1926-2026 1.255, 1954-2026 1.034, 1990-2026 0.796.
- **Rate rows.**
  - `short rate %` and `rate floor share %` (the share under 0.50%), on the effective fed funds
    rate over the set's window: 4.6% and 14.6% over 1954-2026; 2.1% and 37.3% over 1999-2026.
  - `post-trough rate %` and `post-trough floor share %`, over the two years after each 20%
    decline's trough: S&P 4.22% and 15.2%, Nasdaq 2.38% and 23.4%.
- **Multi-year rows.** Twelve rows: `annual autocorr`, `variance ratio 3y`, `variance ratio 5y`,
  `3y p95 excess`, `decline gap p90 y` and `under water 20% %`, each on the set's equity window
  and, with `long`, its long window (the CRSP century; the NDX from 1990). Beside them,
  `decline length p50 y` and `decline length max y` on both windows: CRSP from 1954 0.66 and 2.53
  years, the century 0.93 and 3.35, QQQ 0.32 and 2.52, the NDX 0.25 and 2.52. Each is graded by
  where the record falls among the world's single histories of the window's length, inside the
  family's joint band. A one-year block resample keeps no multi-year structure, so these rows
  carry no record band.
- **Timing rows**, on CRSP month-end closes 1926-2026: `sma10 decline avoided %` 64.7,
  `sma10 false-exit return %` 5.82, `sma10 exits per year` 0.75, `market sign12 trend %/mo` 0.66.
  Month ends, not Shiller's monthly averages, which read 4.0% and 0.55 on the same series.
- **Satellite rows.** Three `satellite rel-trend` rows: the persistence of the QQQ/SPY ratio at
  63, 126 and 252 sessions.
- **Sector rows**, from French's ten industries: momentum 12-1, trend, the cross-sectional sd
  over the market's, and pairwise correlation whole, in the worst decile and in the middle decile.
  They grade `-sectors` legs, never a rotation rule.
- **Bond rows.** `bond depth vs vol` is graded against TLT's own resample band. The bond crash
  rows are read at the model bond's 13.5-year duration: the inflation crash −27.9, the growth
  rally +7.0.
- **The derived series.** Every verdict grades every derived series and the macro panel, at the
  anchor set's channel dials where the caller left a channel off. A default's or a set member's
  PASS therefore implies the bundle's.
- **Reported, not graded:** `largest 3y run-up`, `longest calm stretch`, `equity d20 vs real`.

Fixtures, each from `record_bands` on public sources: `recordbands-2026-09-26.tsv`,
`multiyear-2026-09-29.tsv`, `rateafter-2026-09-30.tsv`, `timing-2026-09-30.tsv`,
`sectors-2026-09-30.tsv`, `bubblebust-2026-09-24.tsv`. `record_bands` / `recordBands.sc` gain
`-coupling`, `-multiyear [-long]`, `-rateafter`, `-timing` (with `-french` or `-shiller`) and
`-sectors`, and read `-yahoo` and `-fred` sources.

**`-power`.**

- Two rows per arm: `real 15y PWR p10 %` and `PWR < 4% starts %`. Each is the perfect
  withdrawal rate (the rate that exhausts wealth exactly at the horizon's end) on the monthly grid, from wealth 1 with quarterly CPI-indexed withdrawals over a
  180-month horizon. The rows are the 10th percentile over starts with a full horizon, and the
  share under 4% a year.
- Arms 10-13 are new: `sign 12m vs cash, monthly`, `SMA 10m, monthly`, and the daily
  `trend 200d` and `cut below -10%` rules re-read at each month's end.

**The sets.** `0.24.5-sp500.json` and `0.24.5-nasdaq.json` hold 30 members each, member 0 the
recipe.

- **Each member** passes every class on four fresh seeds at 200 × 100. It misses no record-band
  row on three or more of them, unless the recipe does.
- **As a set,** every graded row's median member distance from the record (percentile points
  from 50, or the log ratio) is no further than the outgoing set's beyond 5 points or 0.02.
- **Set medians:**
  - the S&P set avoids 54.2% of a decline's fall (47.7-62.8; record 64.7), kurtosis 26.8 (21.8),
    0.39 misses a read;
  - the Nasdaq set 42.2% (37.5-47.9), kurtosis 9.7 (9.6), return per vol 0.34 (0.38), the bubble
    coupling +0.14 (+1.04), 0.42 misses a read.
- **Search them at the verdict's own read:** 200 × 100 with every class gated, `-reps 1 -gate all`.
  At fewer paths or under 100 years, or gating realism and mechanism alone, a search admits
  mostly members the test rejects.

**Calibration search** (`market_sim_search`):

- `-fix DIALS` holds the named dials at the parent's value.
- `-gap` takes an extreme row (held by the record's percentile among the read's histories,
  5-95) and a multi-year row (held by their joint band).
- `-seedset DIAL=VALUE,...` moves every seed world to a hand-found form.
- `-hold` takes a single-history row.

All four work in both harnesses.

**Fixes.** No earlier recipe is moved by any of these.

- Where the news rate's cap binds under a recession's multiplier, the compensator reads the
  capped rate.
- The discount markdown's EWMAs weight a session by at most 1.
- The bond record's price path and the episode block use `exp_det` / `ln_det`.

**`isNaN` and `isInfinite` on `Double` and `Float` no longer box.** `import uni.data.*` brings
non-boxing extensions. Without them, `x.isNaN` resolves to `Predef.double2Double(x).isNaN()` and
allocates. Existing call sites switch over when recompiled.

## v0.24.4 — 2026-09-21

**Paths start stationary: the valuation cycle as a state**

- Every path used to start at fair value and the valuation gap then fell for decades (to −0.3 log
  on the Nasdaq recipe after ~40 years, to −1.0 on the S&P default after ~120): at the calibrated
  belief share the pull sees 5-27% of the fundamental, so the price tracked a disaster's decline
  and never its recovery leg (the S&P's gap −0.86 log under its onset level four years after the
  trough and −0.88 at twenty, with the fundamental fully regained), and every spiral crash did the
  same in miniature. The wing, dispersion, tail and underwater rows on both worlds were calibrated
  on that transient, in opposite directions (the shipped worlds read in the stationary state:
  Nasdaq wings 6.4/10.7 → 12.4/12.0, dispersion 0.37 → 0.44; S&P upper wing 0 → 2.0, century
  worst −83 → −67), a mania could not arm in a path's first two decades, and a consumer's
  40-year path carried a 0.25-0.40 log downtrend in price over fair from its first session.
- `-cyclesd S` / `-cycleyears Y`: the slow swing as a stationary AR(1) in perceived fair
  (stationary sd S in log, half-life Y years, 11.5 by default), drawn from its own stream and
  started from its own law so the first session is stationary, its move repriced the same
  session in the price (tracked through the pull it failed the variance-ratio profile); the
  beliefs track the gap net of it, and the recovery drag reads the drawdown of the price net of
  it (value capital is depleted by a crash, not by a slow re-rating; a drag reading the cycle's
  down-swings lifted the 250-day variance ratio to 1.17-1.22 at amplitudes 0.2-0.4 on the S&P,
  1.10 net of the cycle). 0 is bit-identical; schema 17 → 18 (`world.cycleSd`,
  `world.cycleYears`); the four shipped sets carry the keys at 0.
- `-beliefleak L`: the beliefs' own fade toward the fundamental, per year, so the belief share
  stays `-beliefshare` at the daily scale and falls to share × mu/(mu + L) in the long run. It is
  what holds the residual gap stationary at a high share: on the S&P default 0.2 reads drift
  −0.52 → −0.06 with the variance-ratio profile untouched (1.08 → 1.12 at 250 days), where a
  lower share breaks the profile. The dispersion and lower wing the walk supplied go with it
  (0.29 → 0.15, 11.8 → 3.1); the cycle carries them. 0 is bit-identical; searched (37 dials).
- `valuation stationary from the first session`, a mechanism gate row: the pooled gap's mean over
  the paths' later half minus over their first decade within 0.15 log (a stationary world reads
  within ±0.05 at 60 paths; the pre-cycle default −0.5 to −0.7). Every pre-cycle world fails it,
  the frozen release rows included. The report's `valuation gap` line prints the reading.
- Paths now run a 28-year warm-up (was 3), and the bust swing's 20-year average of the gap is a
  running mean until its window fills. The gap, started at the fundamental, took about 20 years
  to reach its long-run spread (Nasdaq recipe 0.45, S&P default 0.24) and the swing's average
  longer, so a path's first decades ran calm while the mean row passed: the Nasdaq recipe's first
  decade read 0.76 points of median path vol under decades 5-10 (now within 0.2), and its 27-year
  reading 23.2-23.5% (now 23.7-24.6).
- `valuation spread stationary from the first session`, a mechanism gate row: the pooled gap's sd
  over the paths' first decade within 20% of its sd over their later half. Both recipes read
  −0.16 to −0.42 on the 3-year warm-up; −0.07 to +0.15 now, at 60 paths on four seeds.
- Every world's paths move. `-fitness` reads the S&P default 4.413 → 1.894 (its upper wing
  0.00 → 0.18%, dispersion 0.15 → 0.18, worst crash −67 → −76). Both sets' spreads are re-frozen (bond vol 0.36 → 0.43 on the S&P; the Nasdaq's at its new
  recipe, below); the 3-year warm-up reproduces every one but the shared wing
  spreads, which stay. A read costs about 25% more at 100 years and a search read about 56% more.
  The sidecar's `burnIn` reads 7056.
- The S&P default is the 0.24.1 world with the beliefs' fade at 0.2 and the cycle at 0.1 (15
  years): the smallest change that starts its paths stationary (drift −0.53..−0.64 → −0.06 on
  four seeds), every class passing at 200 paths on all four. Against the outgoing world at seed
  1: kurtosis 32.0 → 27.5 (28), d10 1.28 → 1.25, d20 2.70 → 2.59, the lower wing 11.8 → 3.3
  (6.7), return per vol 0.66 → 0.70 (0.69); paid in the valuation dispersion 0.29 → 0.17 (0.30)
  and the typical year 13.0 → 13.4 (12.9), with pooled vol 16.4 → 16.6, crashes 21.1 → 22.8
  (20.7) and every bond row inside noise. The dispersion and the lower wing were the walk's: the
  outgoing world reads 0.30 / 6.6 once settled, from a random walk with a century's memory, and
  no larger cycle passes the variance-ratio profile on every seed (0.12 and 0.15 each fail it on
  one of three harness seeds). The S&P's upper wing (0.0 against 7.6) stays the disclosed miss it
  was. Three S&P searches under the row found no world that improves on this one without moving
  other rows down: with the cycle and a lower belief share (v22: 4 of 116 members pass every
  class, both four-seed passes regress six rows; the members that reach the wing do it as a trend
  through the growth-extrapolation term, VR250 2-4), with the fade (v24: one four-seed pass, no
  mania), and with the fade and the drag net of the cycle (v25: three members pass every class,
  each regressing vol, the typical year, downside, crashes or the bond rows). No S&P set ships;
  the 0.24.2 S&P set stays. The S&P spreads are re-frozen at the new default (16 of 21 move; the
  deep rung's 4.18 → 2.18 is the largest, the walk having made the rung unreadable), the same
  command at the 0.24.1 row reproducing all 21. `-crossasset` reads EDGE (d=5.70 0.67, d=13.50
  1.32). The released names built from the default (`0.24.1-macro`, `0.24.1-basket`, the
  0.24.0 row) are rebased on the frozen 0.24.1 row and reproduce byte for byte; `-atrelease
  0.24.3` resolves again (the released version had no row).

**The bust swing has a ceiling and an end**

- The swing never carries the price nearer than 0.10 log to the running peak, measured from the
  price without it: a mania's unwind never re-attains its high (the NDX's 2000 high stood until
  2015, the Dow's 1929 high until 1954; the nearest their rallies came was 0.14 and 0.20 under it).
  Without the ceiling the swing's rallies re-attained the high a month after the bust opened and
  minted 20% peaks whose quarter sat inside the bust — three per century at amplitude 0.14,
  reading a conditions rank of 0.52 where every other peak reads 0.85 — which is what failed the
  macro build-up band from 0.10. Once the price regains the running peak while the state is armed
  the unwind is over and the state fades with a one-month half-life: without that the swing ran
  on for up to a year after a full recovery and its downward moves minted 20% peaks under a
  still-depressed conditions index (two a century at 0.20 against 0.9 with the swing off; a
  relief fading near the peak and beliefs blind to the swing left them untouched), which is what
  remained of the band's failure under the ceiling; with both, every amplitude to 0.25 passes the
  band on every seed. The state is cut to exactly 0 once it has decayed below 1e-4, so the block
  is inert between manias, and `bustCeilDays` / `bust_ceil_days` on a path counts the sessions a
  live unwind was held. Every world with the dial at 0 is bit-identical; twins byte-identical on
  the default, the Nasdaq recipes and the swing at 0 and 0.20.
- `0.24.4-nasdaq` is the Nasdaq recipe re-solved for the daily return's shape: the 0.24.3 recipe
  with its kurtosis and up-day share inside their record bands, which `0.24.3-nasdaq` misses on 29
  and on all of 32 seeds, and its lag-1 clustering on the record. Four mechanisms carry it, on the
  0.24.3 recipe's un-searched dials: frequent, small, credit-coupled news, half its compensator
  paid by the day flip (`newsRate` 16.7 × 1.5% at a fixed size, `newsLev`, `newsRevert`,
  `newsFlip` 0.54, with a bond leg); a shock skewed long tail left (`noiseSkew`); a
  credit-triggered vol regime (`creditRegime` 0.66 at onset rate 17), which carries the kurtosis
  the spiral's credit gain did; and the slow bond leg reversed in an inflation regime
  (`slowBondInfl`), its beta at 0.8 for room under the bond's vol gate. At 200 paths × 100 years
  on 32 seeds against `0.24.3-nasdaq` on the same seeds no row sits further from its record past
  tolerance (5 percentile points on a banded row, 0.02 log on any other) and 15 sit nearer:
  kurtosis 13.8 → 9.5 (9.55), lag-1 clustering 0.32 → 0.29 (0.29), lag-20 0.17 → 0.19 (0.25),
  the up-day share 51.9 → 54.8 (54.8), the downside excess −0.0 → 1.0 (1.07), the wings 11.0 /
  11.9 → 6.3 / 8.2 (7.6 / 6.7), return per vol 0.35 → 0.40 (0.38), d20 1.24 → 1.15, the bond's
  growth-crash rally 4.2 → 4.5 (6.6); equity vol 23.4 against 26.9 and the typical year 20.4
  against 20.0, as `0.24.3-nasdaq`. Every class on all 32 seeds, where `0.24.3-nasdaq` passes on
  29. By the vol state before the day its up days are 54.9 / 55.4 / 53.6% of sessions (calm /
  middle / turbulent; QQQ 56.5 / 56.0 / 51.8), each inside the record's resampling band (the
  calm-minus-turbulent gradient and the calm state's down/up energy sit at or under their bands'
  lower edges, disclosed), and a
  3× daily-rebalanced fund of it sits inside the bands of the same fund of QQQ's whole record on
  vol, kurtosis, the downside gap, the up-day share, drawdown and drag. `-crossasset` reads the
  d=5.70 bond-depth rung at 0.53 (0.55 on `0.24.3-nasdaq`; band 0.65-1.35): the pre-existing
  miss, disclosed, not re-solved. The name was re-solved in place: no release has carried it. The
  Nasdaq anchor set's sampling spreads are re-frozen at it (`-noise -paths 200 -atrelease
  0.24.4-nasdaq -anchors nasdaq`: kurtosis 2.42 → 1.02, median depth 0.26 → 0.39, bond vol 0.36
  → 0.42; the wings' stay the record's own), under which `-fitness` reads it 1.161; a Nasdaq
  loss from any earlier binary is a different function's.
- `0.24.4-nasdaq-basket` is `0.24.4-nasdaq` with the basket on, anchored on the eight names
  under QQQ: `basketSector` 0.8 (corr 0.837-0.841, beta 1.37, vol ratio 1.63-1.64 on four seeds
  at 200 paths against the anchors' 0.837 / 1.365 / 1.630; pairwise 0.57, idio share 0.38, tail
  coincidence 0.46, worst-decile pair corr 0.51 against 0.19 mid; names 2.07x, gaps 3.3/yr; time
  below peak 0.70, disclosed), every class passing. It is the Nasdaq basket world to pin in
  place of `0.24.1-nasdaq-basket`, which stays as shipped.
- `0.24.4-sp500-channels` is the S&P default emitting everything a bundle reads, graded on the
  S&P anchors: the satellite, bars with the open, dividends, the basket and the macro panel
  (`-satbeta 1.2 -satidio 0.77 -rangescale 0.78 -rangedown 0.13 -volidio 0.34 -overnight 0.14
  -divyield 2.95 -basket 8 -basketbeta 1.56 -basketsector 1.1 -basketidio 0.9 -basketgaps 6.0
  -macro 1`), with `-levgain 8`. The default's own 6 leaves the panel's `macro cond build-up` on
  its gate's lower edge (0.83-0.85 against 0.82-1.00), so the default with the panel on passes
  every class on 19 of 32 seeds; the recipe reads 0.86-0.92 and passes on 29, where the default
  with the panel off passes on 30. Against the default on the same seeds no row is further from
  its record on every seed, d10 (1.27 → 1.21) and d20 (2.59 → 2.27) are nearer on every one, and
  bond depth against its vol (1.25 → 1.29) is further on 28. `-overnight` 0.14 centres the
  overnight share on the record (0.32-0.34 against 0.33; the 0.20 anchored at 0.23.1 reads
  0.37-0.40 on this world). Range vs close-to-close vol 1.13-1.15, down/up 1.15; basket corr
  0.81-0.82, beta 1.56, vol ratio 1.90-1.93, names 2.4x, gaps 2.4-2.6/yr. Pin it in place of
  `0.24.1-macro` and `0.24.1-basket`, which stay as shipped.
- `test-data/worlds/0.24.4-nasdaq.json`: the Nasdaq calibration set searched from `0.24.4-nasdaq`
  under `-gate all`, the daily-shape and bond crash rows under `-gap`, equity vol, the tail hedge,
  bond depth, d10, d20 and a margin on the bond's vol under `-hold`, the transport arm the S&P
  default. 62 members, each passing every class on all of four seeds at 200 paths × 100 years and
  missing no row on three of them (73 of the 104 searched did); member 28 is the recipe, byte for
  byte. The bond-vol margin holds the members at the recipe's level under that gate (`-hold "bond
  vol % (24y)<=0.092"`), which is what survives a seed: on four fresh seeds 54 of the 62 pass
  every class on all four and none fails the bond's vol gate; on a seed whose bond vol draws
  2 sd high, 12 do (37 of the 58 did at 0.105). Read seed by seed against the
  members of the 0.24.3 set that pass the same test (28 of 173), each row's median member
  distance from its record is nearer on eleven rows (kurtosis, lag-1 clustering, the downside
  excess, the up-day share, the leverage correlation, valuation dispersion, the lower wing, bond
  vol, both bond crash rows, bond depth against its vol), within tolerance on eleven and further
  on none; equity vol and d20 are unresolved (past tolerance on two seeds of four and on one).
  Coverage weights' effective sample 36.9. The 0.24.3 and 0.24.2 sets stay as shipped; every
  member of the older sets starts at fair value, which the stationarity row refuses, so their
  `score` and `worstRow` predate it.

**Each fidelity row is read against its own record**

- A verdict row's `real` is now the record, read the way the model reads a path, on every row one
  daily record can be read that way (twelve per set), and a new `target` carries what the loss
  grades against. They differ where the target is a theory value — the 60-day variance ratio's
  1.00, where QQQ reads 0.83 and CRSP 1.01 — or older than its record: S&P vol 16.0 against 15.68,
  kurtosis 28 (the century's) against 1954-2026's 21.8, crashes 20.7 against 24.9, median depth
  −21.4 against −20.8, and the Nasdaq downside excess 1.13 against 1.07. The targets are
  unchanged. A consumer that divided `model` by `real` on the variance ratio read a theory value
  as a bias.
- Each of those rows carries its record's own spread: 20,000 moving one-year-block resamples of
  QQQ 1999-2026 or CRSP 1954-2026 (the century for the S&P clustering rows), read with the
  model's own functions (`test-data/equity-anchors/recordbands-2026-09-18.tsv`, generated by
  `rust/src/bin/record_bands.rs` and `jsrc/recordBands.sc`, which agree byte for byte). The band
  is JOINT: a set's rows all fall inside theirs together on 90% of the resamples (`-joint 0.10`,
  split over the set's record windows by their rows with `-of`), which puts each row's edges near
  its 0.6th and 99.4th percentiles; twelve per-row 5th-95th bands held QQQ's resamples together
  only 42.7% of the time. The sidecar's rows gain `recordBand` (the joint band) and
  `recordPercentile` (where the model falls — the reverse of `percentile`, which places the record
  among the model's histories), and `miss` on those rows is the band's. The 0.667-1.5 ratio band
  it replaces there flagged the downside excess on every Nasdaq world, inside a record band that
  spans zero, and reached 1.5 times QQQ on lag-1 clustering, whose band ends at 1.21. `-validate`
  prints `model@` and the band, and `target` where it differs from the record by more than 1%.
  Schema stays 18.
- `up-day share %`, the share of moving sessions that rise: the count half of the return
  asymmetry, which the downside excess cancels by construction. QQQ rises on 54.8% of sessions
  (band 52.7-56.8) and CRSP 1954-2026 on 55.0% (53.5-56.3); the Nasdaq recipe's 52.4% misses and
  the S&P default's 53.8% sits at the 3rd percentile of CRSP's resamples, and `-noise` puts both
  records above 98% of the model's own histories. Reported at weight 0 in the loss until a
  mechanism reaches it.
- The Nasdaq equity-vol gate is QQQ's own 5th-95th over its resamples, 22.2-31.5% (was 23.5-30.3,
  a fixed ±12.5% around 26.9 that failed worlds inside what QQQ's own history produces). A level
  gate on a record-banded quantity is never narrower than the record's 5th-95th, which each
  twin's tests check; the S&P vol gate and both typical-year gates already were. Return per vol
  keeps its population-value gate.
- `typical-year vol %` is anchored on the median-year vol averaged over all 252 block phases: QQQ
  18.3 → 20.0, CRSP 1954-2026 12.9 → 12.5. One series' median year moves with where its years
  start (QQQ 18.2 to 21.5), and calendar years sat at the bottom of QQQ's range. The gate bands
  keep their widths around the new anchors (16.4-23.6, 10.9-14.1) and both shipped worlds pass
  (19.4 and 13.2 at 200 paths; the S&P default's ordinary year sits at the 86th percentile of
  CRSP's band). The Nasdaq spread re-freezes 0.16 → 0.15 with its anchor, and the same `-noise`
  runs reproduce every other spread on both sets. The loss moves with no model change — at the
  `-fitness` ensemble the S&P default 4.350 → 4.413 — and the search's objective digest with it,
  so an archive in progress will not resume.
- A banded row's `model` is read on paths as long as its record — 27 years on the Nasdaq set, 72
  on the S&P and the century for the S&P's two clustering rows — not on the verdict's 100: read
  off a longer ensemble, a statistic that grows with the window grades the horizon, not the model
  (the Nasdaq recipe reads kurtosis 21-24 over 100 years against 17-18 over 27, band 7.6-11.7). The
  60-day variance ratio follows its band's window, not its target's 25-year fund records: the S&P
  default reads 1.01-1.08 over 72 years (band 0.89-1.14; three seeds). Each horizon costs one
  ensemble, shared with the worst-crash row's where the two meet, and a horizon shorter than the
  verdict's is cut from the verdict's own paths. The sidecar's `horizonYears` on a banded row is
  that length (the variance ratio's 25 → 27 on the Nasdaq set, 72 on the S&P). `fidelity_rows` /
  `fidelityRows` take the verdict ensemble's paths and their length as new arguments, `main` and
  `years`.
- Every gate verdict — the report's, the sidecar's, and the admissibility the sweep, severity,
  power and buffer reports print — reads the quantities the fidelity table grades (equity vol,
  typical-year vol, return per vol, kurtosis, clustering, crash rate) where the table reads them,
  so a world has one value for each and one admissibility. A report run shorter than a record's
  horizon simulates that horizon once per world. `gate_checks_at` / `gateChecksAt` and
  `failed_in_at` / `failedInAt` take those readings; `gate_checks` / `gateChecks`, which the
  loss's gate penalty uses, read the ensemble they are given.
- `-emit nul` (any case, any directory) or `-emit /dev/null`, the run made for the 200-path
  verdict alone, writes its sidecar to the null device too; it left a `nul.json` in the working
  directory.

**Ten dials for the daily-return shape, all off by default**

- The record's session, in its own volatility's units, is centred right of zero with the heavier
  tail on the left (QQQ 54.8% up days); both shipped worlds read the up-day share low. Each dial
  below is 0 in every shipped world and bit-identical there, and draws, where it draws, from a
  stream of its own. The sidecar's `world` carries all ten; schema stays 18.
- `-newslev X`: the news intensity × (1 + X × the credit stock's rise over its trailing-year
  average), clipped to [0, 2] and held under 0.25 a session, the compensator paid on the same
  intensity, so the average rate is kept. Frequent moderate markdowns give the up-day share
  (52.2 → 55.0 on the Nasdaq recipe at 20/yr × 2%) but, independent, start declines no leverage
  preceded (macro build-up 0.87 → 0.67); tied to the credit stock they land late in the cycle,
  where the record's declines start.
- `-newsrevert S`: the share of each markdown that does not reach the fundamental, bought back by
  value capital. Permanent steps in place of the diffusion's transient noise lift the 60-day
  variance ratio (0.85 → 1.08 at 20/yr × 2%); a share of 0.6 reads 0.83, the record's.
- `-newsscale S`: the share of each markdown, and of its compensator, that scales with the
  session's conditional vol. At 22/yr × 2% the whole share lifts vol 22.8 → 25.1, the upper wing
  6.1 → 7.5 and the up-day share 53.7 → 55.2, and costs the tail hedge (−0.20 → −0.12).
- `-newsbond B`: the bond's fair value and price rise B × the markdown × duration/13.5 the session
  news lands, decaying with a half-year half-life, and fall instead in an inflation regime.
  Without it news-driven sessions carry no bond response (growth-crash rally 3.1 against the
  record's 6.6 at 22/yr × 2%).
- `-newsbondskip S`: the share of news the bond leg skips, the rest scaled by 1/(1 − S) to keep its
  mean. At a 0.42 leg on 12/yr × 2%, 0.3 reads the tail hedge −0.263 → −0.245 (record −0.24) and
  the growth-crash rally 4.30 → 4.33.
- `-noiseskew D`: the diffusion's unit shock as a mean-zero, unit-variance skew-normal with its
  long tail on the left. 0.9 moves the up-day share 51.8 → 53.3 on `0.24.3-nasdaq`, every other
  row within its seed noise, and the S&P default's 53.8 → 54.5.
- `-newsflip S`: THE DAY FLIP, the share of the news compensator paid by reflecting a small down
  day into an equal up day instead of a steady lift. The step is affine in its input, so the
  day's would-be return is known before it is taken (`Market.predict`) and the reflection is
  exact. QQQ's up days outnumber its down days in calm and middle vol states (56.5 / 56.0% of
  sessions against 51.8 in turbulent ones, by the 20-session vol before the day) with the down/up
  energy near even; news and skew buy a point of up-day share for 3-4 points of downside excess,
  the day flip for 1-1.5. Where the flips cannot pay it all the rest is a lift, so the mean
  holds at any rate.
- `-creditregime A` / `-creditregimerate L`: THE CREDIT-TRIGGERED VOL REGIME, turbulent spells
  that open at credit highs. Outside one, a session starts one with probability L × the credit
  growth gap's excess over half an sd / 252; the diffusive noise, the session's sd and the
  implied-vol state then take exp(A), held half a year and decaying at a quarter's half-life. The
  record's big down days sit inside such spells, each opening at a credit peak; the spiral's
  credit gain put them in calm markets as cascades. Carrying that onset, it lets `-levgain` fall:
  on the item-29 Nasdaq world at 0.8 and 10 with `-levgain` 9 → 2 and `-stress` 4.5 → 3.2,
  kurtosis 10.9 → 9.7 and lag-20 clustering 0.155 → 0.200, the build-up and hazard gates held.
  0 is bit-identical and draws nothing.
- `-slowbondinfl S`: the share of the slow channel's bond leg that reverses in an inflation
  regime, the news leg's rule. At 1 with `-slowbeta` 0.75 the inflation-crash row reads -24.9 →
  -25.5 (record -34.7). 0 is bit-identical.
- All ten are searched, with `levGain` (48 dials). `newsRate` and `creditRegimeRate` (0-30 a
  year) and `levGain` (0-15) are stepped in ln(1 + x), so a child of a recipe low in the range
  stays near it. A proposed `newsSize` is pulled back to 0.9 of the
  diffusion budget at its rate (`news_size_within_budget` / `newsSizeWithinBudget`), so no search
  scores a world the CLI refuses; `-calibrate` prints the size it scored.
- `ln_det` / `lnDet`: a natural log that agrees across the twins to the bit, beside `exp_det`,
  which is now public in the Rust crate. The record-band generators take CRSP's log returns
  through it: the joint band ranks the resamples, and a one-ulp difference in a return splits a
  tie.

**The calibration search prices the record and the outgoing recipe**

- Feasibility reads the verdict's horizons: equity vol, the typical year, return per vol,
  kurtosis, both clustering lags and the crash rate are gated at their records' horizons
  (`gate_checks_at`), as a recipe's verdict gates them. Every read takes those readings, cut from
  its own ensemble, so an S&P search at `-years 100` simulates nothing twice where one at 80
  simulates the century's clustering rows again (0.04 s against 0.10 s a read at 60 paths). A
  candidate that fails a gate those readings cannot change (`gate_reads_table` /
  `gateReadsTable`) is rejected before they are taken. An archive begun under the old gating
  refuses to resume without `-force` (`gates` in its settings).
- A record-band row outside its band costs a dead zone plus its distance past the edge in the
  resamples' own sd, (p95 − p5)/3.29, read at the record's horizon.
- `-noregress R`: every fitness row a candidate holds further from its record than recipe R does
  costs the difference — a banded row's distance is |percentile − 50| in anchor sd, any other
  row's its fitness term — with R the mean of six reads at the search's ensemble, on seeds no
  other read uses.
- `-gap ROWS`: named graded rows are a feasibility condition on the primary arm on every read — a
  row with a record band judged by that band, a row without one by its ratio to the anchor's
  target, which is the verdict's own miss either way. The seed worlds are exempt, since they root
  the lineages and the rows a release must close are the ones the outgoing recipe misses;
  `-holdout` holds every member to them.
- `-gate C`: the classes a candidate must pass to be feasible — `realism`, `mechanism`, `fidelity`
  or `all`, realism always among them; the default `realism,mechanism` is the verdict's own and
  leaves the search as it was. With `fidelity` the bands that are otherwise only priced gate too,
  which is what a calibration set needs, every member having to pass every class at the verdict's
  ensemble: priced at one dead zone against a row's worth of gain, they let an archive fill with
  members that buy a row by leaving a band — of one 300-member archive, 238 failed a class at 200
  paths and 3 were admissible. The transport arm keeps the default classes at any setting. The
  `gateClasses` settings key stops an archive resuming across a change.
- `-hold ROW<=D,...`: a graded row a candidate must hold within D of its record on every read of
  its primary arm to be feasible, D in the units a set is judged in — percentile points from the
  band's middle on a row with a record band, |ln(model/target)| on any other (`judge_distance` /
  `judgeDistance`, on the deterministic log, so the twins agree which side of a bar a candidate
  falls). What `-gap` is to a band's edges, for a distance: a priced row is traded away, and an
  archive ends where the loss pulls it whatever it was seeded from — four Nasdaq archives seeded
  inside every bar ended with pooled vol 36-40 points from its band's middle and the tail hedge
  0.11-0.17 from its record. The seed worlds are exempt; extreme rows are refused. The `hold`
  settings key and a digest line, written only when a row is held, stop an archive resuming
  across a change.
- The transport arm also holds the counterpart's news rate and size and its valuation dials
  (`beliefShare`, `capYears`, `beliefLeak`, `beliefYears`, the cycle, `bustAmp`): each market's
  valuation was solved on its own, and a Nasdaq solution carried to the S&P failed its
  stationarity row for reasons that say nothing about the mechanism under test.
- `-transportweight W` (default 0.25): the transport arm's share of the score. At 1 the
  counterpart's rows carry most of a seed's score (5-6 of 7.1 on a Nasdaq search) and outweigh
  the market being searched. Feasibility in both markets stays a gate at any weight. An archive
  begun before the weight resumes only at 1 (`transportWeight` in its settings).
- `-cov F`: that share of children is stepped along the archive's own shape — its covariance in
  the dials' search coordinates, shrunk toward the independent step (`-covshrink`, default 0.3)
  and scaled to the same expected step length, so only the direction changes. The dials are not
  independent in their effect (`depth` carries pooled volatility and the typical year together),
  so a step taken one dial at a time spends most children across the grain. At `-cov 0.5` a
  Nasdaq set search under `-gate all` read feasible children 1.8% → 4.3% and closed in 574
  generations against 1139, with the archive's spread unchanged. Default 0, which draws nothing extra
  from the mutation stream and reproduces the previous search byte for byte; the `proposal`
  settings key stops an archive resuming across a change.
- The archive's settings record `seedWorlds`, a digest of every field of every seed world. A
  member is its searched dials on the world it was seeded from by name, and an unreleased recipe
  may be re-solved under its name, so a resume, `-export` or `-prune` after that is refused
  without `-force`; an archive written before the key adopts it with a warning.
- `-export` writes each member's `coverageWeight`, and prints the set's effective sample. An
  archive is not a sample: where its members crowd says where the search looked, so a consumer
  counting the share of worlds that pass counts a near-duplicate twice. The weight is the inverse
  of the member's Gaussian-kernel density in the descriptor space admission keeps spread in, the
  bandwidth that archive's median nearest-neighbour distance, scaled to mean 1 — 0.6 counts as
  0.6 of a world. A set's shipped members gain it when the set is next exported.
- The objective digest covers the record bands, the held dials, `-gap` and the `-noregress`
  reference's distances, so an archive in progress will not resume, and neither will one whose
  reference a model change has moved. `-export` and `-prune` keep the archive's recorded digest
  and do not read the reference.
- FIXED: a candidate's reads were seeded a path stride apart. An ensemble at seed `s` runs path k
  at `s + k * 7919`, and rep j of a candidate read `seed + (eval + j) * 7919`, so consecutive
  reads were one window sliding a path at a time: a second rep re-read all but one path of the
  first (`-reps 2` cost two reads and bought one), the seed noise the replacement margin reads
  was measured between them, and a 6,400-candidate search at 200 paths saw about 33 independent
  ensembles. Candidates now read `seed + 3301 + (eval + j) * 1000003`, their own stream beside
  the pool's, the holdout's and the reference's, none sharing a path to 4,096 paths (a contract
  test sweeps it). Recorded as `candidateSeeds`; an archive searched the old way resumes only
  with `-force`, and exports, prunes and holds out as before. Twins byte-identical.
- `-reps 1` has a replacement margin. The margin is the running gap between two reads of one
  world, which one rep never takes, so it was 0 and any better single read replaced a member.
  Each generation now reads its first passing candidate once more, to the end whatever the bar,
  at a slot reserved past the generation's candidates (so no candidate's seed depends on an
  outcome); the gap feeds the estimate alone and the candidate is scored on its first read, as
  its siblings are. It costs one read a generation, an eighth more at `-pop 8`; `-reps 2` and up
  are unchanged. Recorded as
  `noiseReads`, so a one-rep archive from before resumes only with `-force`.

**A reachability check for the rows a world misses**

- `market_sim_reach` (Rust) and `jsrc/marketSimReach.sc` (Scala), byte-identical, not shipped:
  each searched dial's response on every graded row, read one search step away on the same seeds
  as the base with its standard error, then the one step that closes the largest equal share of
  every gap row while every other row holds its band. It solves at the mean responses and at
  their k-standard-error worst case (`-robust`, default 2), prints the constraints that bind with
  their dual weights, and reads the robust step on fresh seeds. It also holds what adopting the
  step would: every gate that is a band on one reading (`gate_bands_at`; `-nogates` drops them,
  and the check names the other gates the step breaks), and with `-noregress R` every row no
  further from its record than recipe R on the same seeds, plus the release judge's tolerance
  (`-tol`, default 5 percentile points on a banded row and 0.02 in log on any other). A dial at a
  range bound is read `-probe` steps away (default 3), and `-iterate N` re-reads the responses at
  the stepped world and steps again, stopping once every gap row is inside its band or no step
  closes any of the gap. `-flags FILE` starts from a candidate: the `-at` world with the searched
  dials a search export sets; `-margin M` closes a gap row only M inside its band's edge, the room
  a reading needs to clear it on other seeds. On `0.24.3-nasdaq` at 60 × 80 on 8 seeds, holding
  the record bands alone, the robust step closes 61% of its five gap rows and takes the world out
  of the equity-vol gate on fresh seeds; holding the gates as well it closes 31%, bound by that
  gate and the macro conditions build-up, which still fails on the fresh seeds: a gate that binds
  has no room to spare.
- `FidelityRow::interval` / `FidelityRow.interval`: the interval `miss` admits a reading in, the
  record band or the ratio band times `real`. Rust's `FidelityRow::miss` is now public.
- `gate_bands_at` / `gateBandsAt`: every gate that is a band on one reading, in gate order, with
  its reading, band and class. The gates that combine readings or count episodes are not bands
  and are left out; `gate_checks_at` grades every gate as before.

**The Rust simulator's binaries allocate through mimalloc**

- `market_sim`, `market_sim_search` and `record_bands` use mimalloc instead of the system heap,
  under a new feature, `fast-alloc`, on by default. Output is byte-identical. On Windows the system
  heap bounded every read: the Nasdaq recipe's `-validate` takes 1.5 s against 4.0 s, a 40-path ×
  40-year emit 5.6 s against 13.6 s, and a calibration-search generation about 7 s against 37 s
  (one 24-core Windows machine; Linux and macOS system allocators start faster, so expect less
  there).
- The allocator is set in the binaries only, so a crate that depends on `vastblue-uni` keeps its
  own. The feature compiles mimalloc's C source and needs a C compiler; `default-features = false,
  features = ["market-sim"]` keeps the simulator without it. The benchmark binaries keep the
  system allocator.

**The Scala price loop keeps clear of the JIT's method limit**

- HotSpot never compiles a method over 8000 bytes of bytecode, and `priceLoop` had reached 7598.
  The bust swing's state (`BustSwing`), the jump's Student-t draw and the channel and macro
  inputs' per-session records now live outside it, every `scala.math` call in it goes to
  `java.lang.Math` (C2 had stopped inlining the forwarders into a method this large) and the
  news block's per-session tuple is two scalars: 6085 bytes, every emitted path byte-identical,
  the Nasdaq recipe's 200-path × 100-year `-validate` 24 s against 31 s. `PriceLoopSizeSuite`
  reads the compiled method's length and fails past 7000.

## v0.24.3 — 2026-09-16

**`0.24.3-nasdaq`: the Nasdaq recipe re-solved under the new rows, and its set**

- `-atrelease 0.24.3-nasdaq` names member 53 of `test-data/worlds/0.24.3-nasdaq.json`, the
  Nasdaq set searched under the typical-year and wing rows with thirty-four dials (173 members,
  seeded from `0.24.2-nasdaq`, pruned by 3- and 12-seed holdouts): the steadiest of the nine
  members that pass every class on four seeds at 200 paths. Against `0.24.2-nasdaq` on the same
  four seeds: fitness loss 1.50-1.89 from 1.58-2.61; the upper wing 2.5 → 7.2 (record 7.6), the
  lower 14.0 → 10.7 (6.7), the downside excess 0.3 → 0.1 (1.1); paid in the worst crash (−66 →
  −63 against −83) and crashes per century 30.8 → 31.4 (25.6). The bust swing runs at the
  archive's 0.014: at 0.10 and above its rallies mint 20% peaks inside the busts and the macro
  build-up band fails. The Nasdaq anchor set's sampling spreads are re-frozen at it from
  `-noise -paths 200` (the same command at `0.24.2-nasdaq` reproduces every previous literal):
  median depth 0.45 → 0.36, the tail hedge 0.48 → 0.37, valuation dispersion 0.46 → 0.38,
  kurtosis 1.53 → 1.69, the deep rung 0.35 → 0.44. `0.24.2-nasdaq` stays as a named world; the
  0.24.2 sets stay as shipped. `-crossasset` reads the recipe's d=5.70 `bond depth vs vol` rung
  at 0.58 (band 0.65-1.35), from 0.54 at `0.24.2-nasdaq`: the Nasdaq recipe's one cross-asset
  miss, the ladder's mid rung that no searched row grades.
- `-atrelease 0.24.1` and `0.24.2` resolve: the S&P default both shipped, which 0.24.3 ships
  unchanged, is a frozen `-releases` row, so the names survive the next default move.

**`-bustamp`: the mania's unwind as the record has it**

- A new dial, 0 in every shipped world and bit-identical there. When a 0.2-log drawdown opens
  under a peak that stood 0.5 log or more over the gap's 20-year mean, a months-long stationary
  swing of amplitude `bustAmp` is repriced the same session in the price and in perceived fair
  while the unwind keeps making new lows, the recovery drag relieved and the spiral's amplifier
  blind to it. At 0.14 on `0.24.2-nasdaq` the busts of 2000 size that start from a mania peak run
  2.5-3.2 years at 45-51% vol with five rallies of 20%, against the model's 3.2 years, 35% and two
  before, and NDX 2000-02's 2.5 years at 53% with five; the other deep episodes and the typical
  year are untouched. Sixteen forms of the bust's vol were measured first (every one that
  multiplies diffusive noise inside a bust shortens and deepens it). Schema 16 → 17: `world`
  gains `bustAmp`; the shipped sets under `test-data/worlds` carry it at 0. `BustSwingSuite` /
  `bust_swing_tests`; twins byte-identical on and off.
- `mania-2026-09-15.tsv`: the valuation cycle's wings about its own 20-year mean, from Shiller's
  CAPE — 7.6% of months above +0.5 and 6.7% below −0.5 (sd 0.375; four spells past +0.5 in 123
  years). The model's Nasdaq recipe reads 2.5% above and 13.7% below, the S&P default 0.2% and
  11.7%: the record's amplitude with the wrong sign. Graded: `upper wing months %` and
  `lower wing months %` are fitness rows on both sets, pooled over paths (a spell past +0.5 is
  a once-in-decades event; a per-path median reads 0), targets 7.6 and 6.7, with the record's
  own spread (a moving-block bootstrap of the level series, relative sd 0.60) rather than a
  `-noise` spread a world that never makes a wing cannot supply. Losses are not comparable: the default reads 1.538 from
  0.817, `0.24.2-nasdaq` 1.656 from 1.347. `ManiaAnchorSuite` / `mania_anchor_tests` pin the
  anchors and the finding. `beliefYears` joins the searched dials (33 from 32): the 0.23.0 sweep
  found the cycle's persistence on Shiller's at 1.0 years where the recipe runs 1.5, and nothing
  graded the wings until now; `capYears` is searched to 8.0 from 4.0, where the archive under
  these rows sat at the ceiling. The 0.24.2 sets under `test-data/worlds` carry the new dial at
  0, and their `score` and `worstRow` fields are the search's own readings under the objective it
  ran with (before these rows); the current binary's reading of a member is
  `-worldset F -worldindex K -fitness`.

**`typical-year vol %`: the median calendar-year vol is a graded row on both anchor sets**

- A new fitness row and fidelity band beside `equity vol %`: the median over whole 252-session
  blocks of each block's own annualised vol, median across paths, anchored on
  `yearvol-2026-09-15.tsv` — QQQ 1999-2026 18.3% (band 15.0-21.6), CRSP 1954-2026 12.9% (band
  11.3-14.5), each band one sd of the row's own single-history spread wide. It separates an ordinary year from an episode, which the pooled row cannot: QQQ's
  median year is 0.68 of its pooled vol where QQQ from 2007, SPY and CRSP from 1954 read
  0.82-0.83, because the window's volatility is 2000-02. The model reads 0.81 on both worlds, so
  the Nasdaq recipe's pooled vol miss is the bust's own, and a search can no longer close it by
  making every year more volatile. The row appears in `-fitness`, `-validate`, `-noise`,
  `-crossasset`'s equity section and the sidecar's `fidelity` list under its name. Spreads frozen
  from `-noise -paths 200` at each set's own world: 0.11 (S&P, 72-year histories, the record at
  the 47th percentile) and 0.18 (Nasdaq, 27-year, the record at the 23rd: the recipe's ordinary
  year runs 19.8% against 18.3%). Losses are not comparable with 0.24.2's: the default reads
  0.817 from 0.768, `0.24.2-nasdaq` 1.347 from 1.258. `YearVolAnchorSuite` /
  `year_vol_anchor_tests` pin the anchors to the fixture and the finding to the record.

**The slow repricing channel's bond leg and permanent share are searched dials**

- `slowBeta` and `slowPerm` join `CalibrateRanges` (thirty-two searched dials from thirty; the
  archive format widens with them, so an archive written under thirty is refused by name and a
  new search starts fresh). With `slowBeta` fixed, every step the search took in `slowVol` moved
  Treasury vol with it: on `0.24.2-nasdaq` the bond leaves its 0.70-1.10x-duration band at
  `-slowshare 0.5 -slowvol 1.5`, and at `-slowbeta 0` it loses its growth-shock rally (2.2 against
  the record's 6.6), so the archive could not grow the equity's channel without growing the
  bond's. Held at the recipe's product, 0.4 / 1.3 passes every class at vol 25.1 with lag-20
  clustering 0.23 against the record's 0.25 at the recipe's loss. No world moves: both dials
  ship at one value everywhere.

## v0.24.2 — 2026-09-14

**`0.24.2-nasdaq`: the Nasdaq recipe re-solved by the calibration search, and the Nasdaq spreads re-frozen at it**

- `-atrelease 0.24.2-nasdaq` is `0.24.1-nasdaq` re-solved by the archive search below with the slow
  repricing channel's share and scale among the thirty searched dials, under the inflation
  regime's ceiling, judged on both markets, admitted under the quality bar and picked as the
  steadiest of the fourteen members that pass every gate class on four seeds at 200 paths. Every
  searched dial moved; the literals are the archive's own, so the recipe reproduces the member
  byte for byte. Against `0.24.1-nasdaq` at 200 paths: crashes per century 39.7 → 29.0 (record
  25.6), lag-20 clustering 0.16 → 0.19 (0.25), the 60-day variance ratio 0.81 → 0.96, the
  record's worst crash at the 14th percentile of the model's 27-year worsts from the 12th, the
  downside excess −1.3 → −0.3 (sign still wrong). Paid: kurtosis 15.8 → 17.3 (record 9.6), lag-1
  clustering 0.32 → 0.33 (0.29), equity vol 24.0 against 26.9. Fitness loss 1.20–1.24 on four
  seeds against 1.36 for the recipe it was seeded from, under the weights frozen at that recipe;
  1.26 under the ones re-frozen at this one. `0.24.1-nasdaq` stays a frozen row.
- The Nasdaq anchor set's sampling spreads are re-frozen from `-noise -paths 200` at the new
  recipe, each step checked against the recipe it replaced. Wider on median depth (0.39 → 0.45) and lag-20 clustering (0.15 → 0.20): the slow channel's
  regime shows in single histories. Nasdaq losses are not comparable across this change.

**The inflation regime has a ceiling, so the policy rate's upper tail is the record's**

- An inflation regime's target is a half-normal of `inflSize` capped at 0.12, twelve points over
  the mean rate: the record's 1980–81 plateau. Uncapped, a two-sigma regime held the rate near 26%
  for the regime's one to eleven years, and a century put 1.7% of sessions above 20% on the default
  (2.4% on the Nasdaq recipe, the widest century 45%) against the record's 0.11% over 1954–2026,
  its maximum 22.4% and its longest run above 20% four sessions. Capped: 0.02% of sessions above
  20%, the widest of 128 centuries 21.75%, the longest run a quarter. Above 15% the model still
  puts 3.1% of sessions against the record's 1.6%: its high-rate regimes are plateaus where the
  record's was a spike.
- VALUES CHANGE on any path whose inflation regimes reach the cap — 70 of 128 century paths on
  the default, 81 on the Nasdaq recipe, about a third of forty-year paths: price, fundamental,
  bond, rate, liquidity and the macro columns move together. On EVERY path, whether or not its
  own regimes reach the cap, every channel levelled on the world's fixed eight-century level
  ensemble moves, because one of those centuries reaches it on every shipped world: the
  satellite (`kSat`, `kVs`), the bars and the open, volume, the dividend stream (`kDiv`), the
  basket names and `macroIvol` (`kIv`). The shift is the level constant's: on
  `0.24.1-nasdaq-basket` `kSat` and `kVs` move −0.6%, `kIv` −0.4%, `kDiv` +0.004%, read from the
  sidecar's `level` block. The cap consumes no draw, so a path's price columns are bit-identical
  unless its own regimes reach it.
- Every frozen release and recipe passes every gate class as before. Fitness loss on the default
  0.749 → 0.724 under the old weights (0.768 under the re-frozen ones below). On `0.24.2-nasdaq`
  1.17 → 1.26 (1.36 re-frozen): equity vol 24.9 → 24.3 (target 26.9) and lag-20 clustering 0.20 → 0.19, because
  extreme rate regimes were supplying variance, and part of the worst crashes: 43 of the Nasdaq
  batch's 119 crashes deeper than 70% sat inside a rate regime above 20%, 17 of the default's 77;
  capped, 4 and 0 (the default's worst-crash row −74.6 → −68.1 against the record's −84.1).
- The ruler gains DFF's upper-tail rows on the series' whole span (`shareGt10` / `shareGt15` /
  `shareGt20`, `max`, `run20`), and a test per twin holds eight model centuries to them.
- Both anchor sets' sampling spreads are re-frozen from `-noise -paths 200` at the capped
  worlds; the same command at the uncapped default reproduces all twenty previous S&P literals
  exactly. Narrower where the tail was: volatility 0.16 → 0.12 on both, lag-20 clustering 0.25 →
  0.21 (S&P) and 0.22 → 0.20 (Nasdaq), bond vol 0.52 → 0.36 and 0.57 → 0.37, the bond's
  inflation-crash 2.00 → 1.55 and 2.62 → 1.83. Losses are not comparable across this change.
- The two calibration sets below are searched under the ceiling.

**The slow repricing channel's bond leg is a yield move, so it scales with duration**

- The bond took the channel's repricing as a price shock of the same size at every duration,
  and `-crossasset` FAILED at the shipped default since 0.24.1: a 1.8-year bond read 2.74% vol
  where the duration relation predicts 1.8, the bond-vol-times-duration rung 1.52 against a
  0.70–1.10 band. The leg now scales by duration over `DurationRef` like the bond's noise and
  the refuge flow, a bit-exact 1.0 at the shipped 13.5 years: every shipped world is bit-identical,
  and the ladder reads 1.00 on every graded rung, verdict PASS at 400 paths (EDGE at 200, the
  13.5-year depth cell 1.33 against a 1.35 ceiling, 1.32 at 400). Only a world with `-duration`
  off 13.5 changes.

**Two derived channels read the slow repricing channel at the state's full share**

- `macroIvol`'s VALUES CHANGE. The implied-vol member is re-levelled by `kIv`, the mean over
  sessions of log forward-21-session realized vol minus log of the factor the member reads, solved
  on the world's level ensemble, so its log premium over forward realized vol reads the record's
  0.28 by construction in every world (0.24–0.26 on every shipped world and every archive member
  checked) and only the premium's R² and persistence read the world. The old level re-levelled
  the diffusive sd while the member also carried the slow channel's variance, which counted that
  variance twice: `0.24.1-macro` read 0.44 and FAILED its own band, and a world with the channel
  at half share read 0.55.
- The state factor the satellite leg's idio and the basket's sector leg ride — the vol state times
  the spiral's amplification — carries the slow channel's variance beside the diffusive state at
  its share, as the implied-vol member reads it. Without it a world carrying its long-lag
  clustering in the channel gave the satellite none of it. Satellite and basket columns move on
  worlds with the channel on, which includes the S&P default's recipes; a channel-off world is
  bit-identical, and every shipped world with channels on passes every class as before.
- Sidecar schema 15 → 16: the `level` block gains `kIv`. A panel-off file is byte-identical to its
  schema-15 counterpart except the schema number and that key. `-validate`, `-fitness` and `-emit`
  are byte-identical between the twins on every macro and channel world.

**The fitness weights are re-frozen at the current worlds, and the variance ratio has a spread of its own**

- Every fidelity row's sampling spread is re-frozen from `-noise -paths 200` at the world its anchor
  set describes: the default world for the S&P set, the Nasdaq recipe for the Nasdaq set. The same
  command at the 0.24.0 worlds reproduces 19 of the 20 previous spreads in each set exactly, so
  every move is the world's.
- The 60-day variance ratio's spread was one constant, 0.35, shared by both sets and never measured.
  The S&P world reads 0.28 and the Nasdaq 0.24, so the row was underweighted on both. `Anchors`
  gains `vr60Sd` (`vr60_sd` in Rust).
- `-fitness` losses are not comparable across this change: every model reading is the same and the
  weights moved. The S&P default reads 0.749 where it read 0.762, mostly because lag-20 clustering
  weighs less.
- Rust's `fit_targets` and `StatFn` are public, as Scala's `fitTargets` already is.

**The realism kurtosis band is 4-40, and no realism edge may sit inside a target's own noise**

- `kurtosis 4-30` is now `kurtosis 4-40`. The ceiling sat two points above the S&P fidelity target
  of 28.0, and `measure` reads kurtosis as a median over paths whose seed spread is 1.9 at 200
  paths and 2.8 at 60, so the band rejected the actual S&P century on roughly one seed in four. In
  a calibration search it was a third of all rejections, and it removed the heavy-tailed end of
  the surviving set. 40 clears 28.0 by three of those spreads. The fidelity targets, 28.0 for the
  S&P and 9.55 for the Nasdaq, are unchanged: they answer "is this this market", which the realism
  band does not.
- Widening a realism ceiling cannot fail a world that passed, so every frozen release and recipe
  reproduces. A world reading kurtosis between 30 and 40 now passes the realism class.
- A contract test on each side asserts that no realism band edge lies within three estimator
  standard deviations of a fidelity target for the same statistic, across equity volatility,
  kurtosis, lag-1 clustering and crash rate on both anchor sets. Kurtosis was the only violation.
  The four bands are named constants the gate and the test both read.

**Both simulators measure their ensembles across cores: a calibration search runs 4.8 times faster in Rust and 2.7 in Scala**

- Measured on a calibration search at 60 paths by 80 years with the Nasdaq transport arm, on 24
  cores: Rust 42.6 seconds to 8.9, Scala 158.2 to 58.7. Every statistic `measure`, the extreme rows
  and `fitness` produce is bit-identical to before, compared at full precision across four worlds
  in each twin, and the twins still agree byte for byte.
- `measure` computes each path's statistics in ONE parallel pass and takes the medians after. They
  ran one path at a time while the simulation used every core: a 60-path Nasdaq ensemble simulated
  in 0.07 seconds and measured in 1.07. The channel and macro-panel statistics run across paths the
  same way.
- The extreme-horizon rows read each path's worst decline directly (`extremeReadingsFrom` /
  `extreme_readings_from` take an ensemble the caller already holds). They ran all of `measure` on
  every path, macro panel and channels included, to take one statistic from each. A contract test
  in each twin holds the direct reading to `measure`'s, bit for bit. The extreme row is read at its
  anchor's own horizon whatever `-years` says, so a caller at that horizon no longer simulates the
  same paths twice.
- Percentiles and medians sort one copy, and the macro panel sorts each series once for its three
  quantiles instead of three times. The clustering lags share their absolute returns, centring and
  denominator. The kernels stay on `MatD`'s own arithmetic: its summation order and its handling
  of -0.0 are what the twins agree on.
- Scala only: the sorts are on primitive arrays rather than boxed values; `trailingRank` keeps a
  sorted window instead of rescanning; the price loop calls `java.lang.Math` for `min` and `max`,
  which the JIT could not inline from `scala.math` in a method that large. In Rust the plain rescan
  stays, since it vectorizes and measured faster than a sorted window.
- Measured and NOT taken: evaluating a generation's candidates in parallel. Going from 30 paths to
  48 improves per-path efficiency only 8%, so there is little idle capacity to reclaim, and it
  would have changed which parents a generation draws from.

**Two calibration archives ship: the sets of worlds consistent with the record, one per market**

- `test-data/worlds/0.24.2-sp500.json` (150 members, seeded from the default) and
  `test-data/worlds/0.24.2-nasdaq.json` (174 members, seeded from `0.24.2-nasdaq`), each the
  output of the calibration search below under the inflation regime's ceiling, at 60 paths by 80
  years on three seeds, judged on both markets, admitted under the quality bar with the fidelity
  bands scored, run until its spread closed (877 and 535 generations), re-scored on two seed
  streams of 3 and then 12 that the search never selected on, and pruned to what survived.
  `-worldset test-data/worlds/0.24.2-nasdaq.json -worldindex K -anchors nasdaq` runs member K.
  Every fitness row of each set's own market has members inside the record's sampling error: on
  the Nasdaq set equity vol for 62 of 174, crashes per century 50, lag-20 clustering 41, the
  worst crash 5; on the S&P set lag-20 clustering for 121 of 150 and the worst crash 139. On the
  fitness seed 55 of the S&P members and 114 of the Nasdaq members fail a fidelity band, the
  ensemble's own seed flips at 60 paths. The null control flags 68 of the S&P set's 199 holdout
  survivors as better than the shipped default on the whole signature and 16 of the Nasdaq set's
  224 as better than the recipe: a pool for the next default and recipe, under the ordinary
  checklist. What the sets are for, and how to read a ranking across one, is in
  `MarketSimWorlds.md`'s `-worldset` section.

**The calibration search: an archive of the worlds consistent with the record, in both twins**

- `rust/src/bin/market_sim_search.rs` and `jsrc/marketSimSearch.sc` (built with
  `cargo build --release --bin market_sim_search`; the Rust one is excluded from the published
  crate, like the `bench_*` binaries) run the same search and agree byte for byte on the archive,
  the checkpoint, the log, the exported worlds and the pruned sets; a Scala `-holdout` re-scores a
  Rust archive exactly. The Rust harness costs 1.2 s a candidate at 60 paths by 80 years on two
  repetitions against a warmed JVM's 10.3; channels dominate what is left. `MarketSimWorlds.md`'s
  `-worldset` section says what the archive is, what feasible means, and how to read a ranking
  across the set.
- WHAT IT PRODUCES is a set, not a champion: thirty searched dials against some forty-five graded
  rows that are not independent means distinct worlds match the record equally well, and a
  strategy feels the mechanism rather than the summary statistic.
- FEASIBILITY is a hard gate: every realism and mechanism row on every one of `-reps` seeds, on
  both markets when `-transport` names a counterpart, and a failed row is never priced into a
  scalar. THE SCORE is the sum over every fitness row of both arms of `max(0, term − dead)`: inside
  the record's own sampling error a row contributes nothing, so a long search cannot optimise
  noise; outside it every row counts, and a row cannot be bought below the dead zone because its
  excess is paid in full. Each fidelity-class gate band a candidate fails adds one dead zone — the
  macro panel's, the channels', the variance-ratio profile and the bond's volatility have no
  fitness row, and a band flips on a seed at 60 paths, so they are scored rather than gated; a
  feasible candidate names its failed bands in `gateFail` with a `fidelity:` prefix. The
  checkpoint records the objective as a digest of every row's name, target and weight, and refuses
  to resume an archive scored under different ones.
- ADMISSION keeps a spread, not a ranking. A candidate replaces its NEAREST member inside `-sep`
  only by more than the seed-noise spread measured during the run from each candidate's own
  repetitions; an overflowing archive drops the member whose removal costs the least behavioural
  ground, the closest pair in descriptor space with the worse score losing. A/B over 40
  generations against a score-sorted trim: lag-1 range 0.043 to 0.074, variance ratio 250 0.59 to
  1.79, crashes per path 2.1 to 7.9. `-bar M` (default 1.0) is the quality bar: a candidate enters
  only if its score is at most M times its seed world's, judged the same way, so every member fits
  the record at least as well as the shipped world its lineage started from; members above it are
  dropped on resume and counted. Measured on the S&P set: median summed excess 1.50 → 1.06 and rows
  past the dead zone 5 → 2.5 (default 1). `admit`, `score`, `bar` and the seed-noise accumulator
  are part of the checkpoint; a resume under different settings is refused.
- AN EVALUATION STOPS AS SOON AS ITS REJECTION IS CERTAIN. The score is the maximum over the reps
  plus the transport arm, so once the primary arm's reps so far put a candidate over its bar no
  later rep or the other arm can bring it back, and neither is run; a cut-short reading is
  rejected as before and kept out of the seed-noise estimate. Two thirds of a search's time went
  to finishing such evaluations (1837 of 3664 in one run, 59 of 86 minutes), and the archive a
  search admits is unchanged: the same twelve generations with and without the exit admit the
  same members with the same scores.
- THE SEARCH STOPS ITSELF. `-close P` (default 2) ends a run when the last two blocks of
  generations added under P points of the archive's spread, the report's CLOSED rule, a block
  being an eighth of the run and at least 75 generations; `-gens 0` now runs until then, `-close
  0` until killed. The trace is rebuilt from the log on a resume, so the rule reads the whole run.
  The floor is 75 because live the ruler is the span so far, not the report's final span:
  replayed over three archived searches, a floor of 10 stopped them at generation 54–84 and a
  floor of 50 forfeited a tenth of one set's spread; 75 stops at 496–516 keeping 96–97% of it.
- BEHAVIOUR DESCRIPTORS ride beside every candidate's dials — signed lag-1, the 250-session
  variance ratio, lag-20 clustering, kurtosis, crashes per path and median crash depth — into
  `archive.tsv` and into `log.tsv` for every candidate, the rejected majority included. The
  archive thins in dial space, a proxy for behavioural difference; these measure it. Signed lag-1
  leads because it is the axis the record cannot pin down. Never graded, never optimised.
- `-transport 0.24.1-nasdaq` judges every candidate on both markets, feasible in each and the
  scores added, so a world that fits the S&P by doing something the Nasdaq will not tolerate never
  enters. The MARKET DIALS — `depth`, `drift`, `stress`, `volOfVol`, `jumpVar`, `refuge`,
  `slowShare`, named in both harnesses and printed at startup — stay at the counterpart's values
  and the candidate's other twenty-three transport, in either direction.
- `slowShare` (0–0.8) and `slowVol` (0.5–2.5) join `CalibrateRanges` / `calibrate_ranges`, 30
  searched dials from 28. The channel is what carries volatility clustering past lag 20 — the S&P
  world reads 0.117 at lag 60 with it, the 0.24.1 Nasdaq recipe 0.036 against a record of 0.175 —
  and Nasdaq lag-20 clustering was the one fitness row no member of a 113-world archive could
  reach. `slowVol` is searched beside the share because the channel bypasses the spiral: the share
  takes volatility out and the scale gives it back without thinning the market.
- `-holdout K` re-scores every member on two seed streams the search never selected on and drops
  the seed-sensitive; `-prune` keeps what survived. It runs a NULL CONTROL: each member against
  the world it was seeded from, flagged only when it beats its seed's worst row by more than twice
  the pooled seed-noise sd AND reads no worse on the summed loss over both arms — the ones that
  paid for the worst row elsewhere are counted separately, as the objective's hole — and it prints
  its own resolution, so an empty result is never read as evidence of nothing.
- `-export F` writes the archive as a worlds JSON at the archive's own eight significant digits,
  and `-worldset F -worldindex K` seeds every dial from member K the way `-atrelease` does, with an
  explicit flag after it still overriding. A world block that is not exactly this binary's dials
  is refused, naming what is missing or unknown; `-worldset` and `-atrelease` each name a whole
  world, so giving both is refused. `-valuepull` is the flag name the loader's key rule needs;
  `-value` still sets the same dial. An archive whose header is not exactly this binary's dial and
  descriptor columns is refused by name.
- `-fidelity 20x40,30x60,…` scores the frozen pool at the reference ensemble and at each cheaper
  one and reports how faithfully each RANKS the worlds. Against 60 paths by 80 years: 30 by 80
  keeps a rank correlation of 0.993 at half the cost; paths govern feasibility agreement and years
  govern ranking, and 20 paths is a floor. The search should run at 60 paths: at 30 the shipped
  default's kurtosis seed sd is 7.4 against a target of 28.0, and that one row was a third of all
  rejections.
- `log.tsv` records, per candidate, its seed base (`eval`; seeds are `seed + (eval + j) * 7919`),
  the gate rows a rejected candidate failed (`gateFail`) and whether it entered (`admitted`); a
  resume whose log was written with different columns is refused. `jsrc/marketSimSearchReport.sc`
  reports convergence from the files alone — cost, yield, best-so-far and per-block draw
  quantiles, admission pressure, the growth of the archive's behavioural spread, and a verdict
  that reads the spread, since under spread-keeping candidates keep entering after the set has
  stopped widening.
- Both harnesses mutate through `NumPyRNG`, whose `randn` and bounded-integer draw are gated
  bit-identical across the twins, so one `-seed` walks one trajectory in either language; a
  language-native Gaussian is scaled by a logarithm the twins measure 1 ulp apart on 0.235% of a
  corpus.

**The searchable dials are in one order, the search box contains the model, and the twins agree on `-calibrate`**

- The two ranges tables were permuted against each other at positions 15 to 23. `-calibrate`
  draws one uniform per dial from a single stream in table order, so the same seed built
  different worlds in the two languages; `-validate`, `-emit` and `-fitness` were unaffected,
  since none reads that table. `CalibrateDialOrder` / `CALIBRATE_DIAL_ORDER` restates the order as
  a literal beside each twin's table, asserted by that twin's contract test — the shape
  `EmitSchema` / `EMIT_SCHEMA` already use. A table consumed positionally needs a contract on its
  order; a set-equality check on its names is not one. `-calibrate` is byte-identical across the
  twins on the same seed.
- `-calibrate`'s ranges hold every frozen world, and a contract test in both twins asserts it.
  `margin` had shipped at 0.006 since 0.19.1 against a ceiling of 0.004, so for eleven releases the
  search could not propose the value the default itself uses. Also widened: `depth` to 8.0 (the
  0.24.0 Nasdaq recipes run 8.4), `jumpRate` to 0.0 .. 0.006, `volOfVol` to 0.010. Bounds round
  outward past the extreme so a dial shipped at the edge can still be explored past it. Each range
  row gained a getter beside its setter, because a range that cannot be read back cannot be
  checked against the worlds it must contain.
- `fitness`, `extreme_score_stats`, `calibrate_ranges`, `world_json_body`, `pctile` and
  `SD_REL_REF` are `pub` in `uni::market_sim`, as the Scala twin already exposed them.

**The macro panel gains the overnight rate**

- `-macro 1` emits `macroPolicy` (DFF, pp): the loop's own policy rate, published the way policy
  publishes a target — re-set every 32 sessions (8 a year) to the nearest quarter point and held
  between meetings. Draw-free, so every other member of a world is unchanged. The rate has always
  been the `rate` column, in DECIMAL and naming no counterpart; a vote that decides on DFF beside
  the credit spread and the term spread reads all three from the panel now, in the units its
  thresholds are in.
- The publication is the point. Read raw, the loop's rate moves every session — it carries the
  rate uncertainty that makes stocks and bonds co-move in an inflation regime — where the record's
  overnight rate is unchanged on 42% of weekdays. Published, the model holds 0.976 of sessions and
  moves a quarter point when it moves, and its persistence lands: 0.9916 at 20 sessions against
  the record's 0.9934.
- DISCLOSED, and the rate process's rather than the publication's: **no zero bound**. `easing`
  caps accommodation at one easing cycle and inflation suppresses it, so the model reaches the
  floor only in brief episodes — 0.000 of a century's sessions below 0.5%, 0.011 on the widest
  path — where the record spent 28% of 1990–2026 there. The high end transports (0.19 of sessions
  above 5% against 0.27). A rate leg read as a rank transports; one read as a fixed low threshold
  fires on the record and almost never here. The upper tail is held to the record's by the
  inflation regime's ceiling (the block above).
- The ruler gains DFF's shape rows (`macro-2026-09-06.tsv`, on WEEKDAYS: the record publishes the
  rate every calendar day and a weekend repeats Friday's value, which no session calendar has),
  including how much of a rate series is decision rather than drift — `hold`, `move50`, `d63` —
  and the two rows that size the level gap, `shareLt05` and `shareGt5`. They are shape rows only:
  the equity-relation rows need the four reference histories at the vintage the rest of the file
  was measured at.

**The variance-ratio rungs are phase-averaged, and the record's bands tighten**

- `varianceRatio` now averages over all q block offsets instead of starting at the first
  observation. Non-overlapping blocks have to start somewhere, and on one historical series that
  arbitrary choice was worth as much as the statistic: the CRSP century reads vr60 1.175 at offset
  zero against a span of 1.057 to 1.333 across the 60 offsets, and vr250 1.564 against 0.955 to
  1.613. The shipped rows sat at or near the top of their phase range on three rungs of four.
- A single observation of phase is the entire difference between `persistence-2026-09-02.tsv` and
  its predecessor on the same data (vr60 1.175 against 1.143). The construction that reproduces the
  09-02 rows compounds the index WITHOUT a leading 1.0 and then differences it, dropping the first
  observation; that detail was not recorded, and it is now.
- `persistence-2026-09-11.tsv` carries the same 39 readings phase-averaged. The generator was
  validated by reproducing all 156 of the previous file's values at offset zero before averaging.
- EVERY BAND TIGHTENS, because much of the cross-section's apparent spread was alignment rather
  than a difference between markets or eras. The vr250 range falls from 0.240–1.564 to
  0.474–1.255. The ladder moves to (20, 0.70–1.15), (60, 0.55–1.20), (120, 0.45–1.20),
  (250, 0.45–1.30) and the two slopes to −0.20..0.10 and −0.15..0.15, all still the fixture's own
  range rounded outward, re-derived by the anchor suites.
- The model side is unaffected in practice: an ensemble already averages phases across its paths,
  so the default world reads 1.049 / 1.070 / 1.103 / 1.222 and passes every rung and both slopes.
  The gate is stricter on evidence that did not change.

- THE LAG-1 RUNG, reported and never graded. A variance ratio constrains a weighted SUM of the
  first q-1 autocorrelations, so a world can hold vr60 at 1.0 with a positive first term paid for
  by negatives further out, and the clustering rows read |r| and are blind to sign. Signed lag-1
  was therefore unconstrained by anything in the target set. `-validate` now prints it, and
  `persistence-2026-09-11.tsv` carries an `ac1` column beside the four rungs, same series and
  windows.
- It is NOT graded because the record has no one value to grade against: CRSP reads +0.047 over
  the century, +0.023 from 1954 and −0.058 from 1990, and all 18 modern funds revert, spanning
  −0.106 to −0.018. Two of the 39 readings are positive and both are long CRSP windows. The
  shipped world reads +0.039, inside the long-window record and above the whole modern
  cross-section.
- The record numbers the report quotes live in one place and the anchor suites check them against
  the file, so a printed claim cannot outlive the evidence behind it.

**The credit system gets a baseline of its own, and splits**

- `macroCredit` REPLACES ITS STATE. It was the leverage cycle read in percent, and one state
  cannot be two record series: the cycle `macroCond` reads turns every four years (weekly
  autocorrelation 0.42 at a year, −0.07 at two) where bank credit over output turns over decades
  (0.97, 0.93), so the emitted ratio changed 18pp a year against the record's 2.1 and its rank was
  a four-year clock. The column keeps its name, its counterpart and its units; **its values
  change**, and a consumer's credit gate tuned on the old series must be re-tuned.
- The new stock grows at the smooth nominal rate output does, plus a deepening term that fades
  toward a 72% ceiling, minus a paydown of 0.45 a year at full equity stress, plus the borrowing
  cycle's deviation — every term a state the loop already carries, so it stays draw-free.
- `-macro 1` also emits `macroBankCredit` (TOTBKCR) and `macroOutput` (GDP), the two levels the
  ratio is now the quotient of. Output is an INDEX at 100 on the first emitted session and bank
  credit is the ratio times it, so it starts at the ratio's first value (about 55): the model
  has no anchor for the size of its economy, so growth and the ratio are the readable questions.
  `macroBankCredit / macroOutput × 100` reproduces `macroCredit` to 2e-6 pp read back from the
  emitted text, the columns' own six-decimal rounding. Output is a 2.4%/yr real trend plus 0.12 of the fundamental's excess growth — the
  fundamental is the model's real activity and a macro disaster is its depression — carried to
  nominal by the price level, and the ratio is net of it, so a depression raises the ratio the way
  the record's rose in 2020.
- ANCHORED ON THE RECORD DETRENDED. Bank credit over output rose 43 to 63 over 1990–2026, +0.72pp
  a year, and no century-long stationary world reproduces a secular rise — that trend also
  dominates the raw persistence rows, so the ruler gained the same statistics on the residual
  (`trend`, `sdDetrend`, `ac52d`, `ac104d`, `lvl10d`, `lvl90d`, `d52sd`) and rows for TOTBKCR's and
  GDP's growth. Against those the ratio reads 0.72 / 0.42 at one and two years (record 0.75 /
  0.47), a p10–p90 spread of 7.3pp (6.6), a year-over-year change of 1.99pp (2.14) and a median
  55.9 (57.3); the Nasdaq recipe 0.78 / 0.53, 7.5pp, 1.77pp, 54.8.
- DISCLOSED: nominal growth runs hot. Emitted output grows 6.4%/yr against the record's 4.85 with
  a year-over-year sd of 3.3 against 2.6, and bank credit inherits both (4.97 against 3.05),
  because the model's price level runs 4.0%/yr where the record's window ran 2.5. A rule reading
  the ratio, real growth, or a rank of either is unaffected. DISCLOSED also: both levels TREND, so
  their trailing-year rank sits in the top decile almost always and their `warn` / `prePeak` /
  `lag` readings say nothing — the ratio is the member to rank.
- Schema 13 → 15: the TSV gained `macroPolicy`, then `macroBankCredit` and `macroOutput`, and
  `channels.macro` their member blocks. A panel-off file is byte-identical to its schema-13
  counterpart except the schema number. Twins byte-identical on `-validate`, `-emit` and the
  sidecar across every world, and both disclosed recipes pass realism, mechanism and fidelity.

## v0.24.1 — 2026-09-09

**The volatility profile after a fall — two mechanisms, on by default**

- `-volresp` (default 0.021; 0 is bit-identical): the diffusive noise times exp(V × S), S the
  session's decline in units of the conditional sd that GENERATED it, accumulated at
  `-volrespphi` 0.992 and fed through `-volrespattack` 0.5 so the response builds over two to five
  sessions instead of peaking at lag 1. Two things separate it from the item-12 forms that failed:
  the denominator is the session's own sd rather than a trailing scale, so the state is scale-free
  instantly and cannot self-excite, and the accumulation is unnormalised, so one decline's
  response is a PLATEAU rather than an integral divided over the sessions after it. `-volrespcap`
  bounds the state, which is what makes the accumulation safe in a thin market rather than a
  nicety: the Nasdaq recipe at depth 8.4 ran to 49% volatility uncapped.
- `-stressadapt` (default 0.036; 0.005 is bit-identical) is what unblocked it. At the spiral's old
  ~140-session scale a stretch that a persistent vol mechanism had genuinely made volatile read as
  continuous STRESS and the spiral minted spikes out of it — the measured blocker on every form
  tried. The index the rest of the world reads — policy easing, the refuge bid, joint-stress
  margin selling, the credit stock's paydown, the panel's spread and conditions members — keeps
  the SLOW scale: letting the dial move both shrank the equity stress the bond's crisis behaviour
  reads and `-crossasset` failed its short-duration rung.
- `-slowshare` (default 0.20; 0 is bit-identical): THE SLOW REPRICING CHANNEL. That share of the
  diffusive variance leaves the order-flow channel and reprices the fundamental and the price
  TOGETHER, the way a fair-value news jump does, so the value channel has nothing to arbitrage and
  the move never passes through the liquidity spiral. `-slowvol` 0.894 sets its scale, `-slowphi`
  0.996 its persistence, and `-slowlev` 1.1 its OWN leverage effect — the only thing driving its
  state, because variance moved out of the amplifier otherwise loses the leverage profile the
  amplifier was supplying. Own RNG stream.
- The spiral is a FAST channel, and with all the variance running through it the abs-r
  autocorrelation profile is too steep: lag 20 over lag 1 reads 0.527 against the record's 0.753,
  where 0.24.0 read 0.578. Moving a fifth of the variance to a channel the amplifier cannot
  steepen reads 0.594. Measured
  400 × 100 on sixteen seeds, model against record: lag-1 clustering 1.15 → 1.08, lag-20 0.78 →
  0.84, the lag-1 leverage correlation 1.08 → 0.96, the lag-5 response 0.71 → 0.66 and lag-20 0.95
  → 0.90, kurtosis 0.96 → 0.97, the crash count 0.98 → 0.97, the downside excess 1.13 → 1.02, time
  spent 20% underwater 2.86 → 2.67. Scored on 32 seeds the calibration loss falls 0.102 ± 0.040
  against the channel-free world, better on 29 of them.
- `-slowperm` 0.30: only that share of each repricing reaches the FUNDAMENTAL, the rest opening a
  gap the value channel closes over its own horizon. Fully permanent, the momentum crowd chases a
  move nothing arbitrages and the 60-day variance ratio reads 1.14 against the record's 1.00; at
  0.30 it reads 1.09, which is where the channel-free world sits.
- `-slowbeta` 0.55: the bond takes the same repricing with the opposite sign, a flight-to-quality
  factor. Without it the channel is equity-only and the worst equity days — which its own leverage
  effect concentrates — have no bond response at all: the tail hedge correlation reads −0.239
  against a record of −0.270 and the bond's growth-shock rally 5.64 against 6.60. At 0.55 they
  read −0.268 and 6.56.
- FIVE DIALS RE-SOLVED around the two mechanisms: `stress` 4.7 → 5.0, `volPersist` 0.993 → 0.982,
  `volOfVol` 0.022 → 0.028, `jumpVar` 0.11 → 0.16 and `jumpSkew` 1.0 → 0.65. Kurtosis and the
  crash count end where they started and the downside excess lands on the record.
- PRICED, and disclosed: **equity volatility runs 5% over the record**, against 3% for the
  channel-free world and 0% for 0.24.0, and the return per unit of volatility 0.94 against 0.96.
  Six attacks on it all cost more than they bought, because the slow channel's variance is
  unamplified and therefore generates no 20% declines while the spiral's does — swapping one for
  the other at constant volatility necessarily cuts the crash count, which is anchored. The
  volatility fidelity band is 14–18%: the world sits 10.8 seed-sd inside it at 400 × 100 and 3.9
  at 60 × 80, and below that ensemble the statistic's own spread rather than its level decides.
- Also disclosed: the record's profile HUMPS above its own lag 1 at lags 2 to 5 and the model's
  does not, so the lag-5 response holds two thirds of lag 1's strength against the record's 0.85.
  `-noiseasym` and `-levpersist` still ship at 0 — at any setting that closes part of the hump,
  kurtosis passes 45 or the downside excess halves.

**The macro panel gains two members, and every pooled statistic a per-path spread**

- `-macro 1` emits `macroYield10` (DGS10: the OU-expected average of the short rate over ten years
  plus the term premium, so the slope cannot contradict it) and `macroCredit` (TOTBKCR/GDP: the
  borrowing stock itself in percent, already credit relative to the economy's scale). Both are
  draw-free states the loop already carries.
- Every pooled panel statistic carries a `perPath` block — p5 / p50 / p95 of the per-path
  readings, the width of the null a single path sits in — at the panel level and inside each
  member.
- `0.24.0-nasdaq` re-solves `depth` 8.7 → 8.4 for its volatility band, which sat on the floor and
  failed it on a consumer's seed. This CHANGES a recipe named after a shipped release: the frozen
  `-releases` row `0.24.0` is what reproduces that release, and the `0.24.0-*` recipes are named
  for the world they were built on, not pinned to the binary that shipped it.

**Recipes, the frozen row and the schema**

- `-releases` gains `0.24.0`, and `-atrelease 0.24.1-macro` / `-nasdaq` / `-basket` /
  `-nasdaq-basket` name the new set. The slow repricing channel is ON in the S&P recipes and OFF
  in the Nasdaq ones: those carry their own dials for their own depth and have not been re-solved
  against it.
- Schema 12 → 13. `world` gained the two mechanisms' dials and the item-12 cascade's
  `noiseAsymPhi` / `noiseAsymCap`; the TSV gained the panel's two columns; `channels.macro` gained
  the two members and the `perPath` blocks. A reader that reconstructs a `World` from a schema-12
  sidecar and runs it here gets a different market with no error.
- Twins byte-identical on `-emit` across every world, and both CLIs reject the new flags with the
  same messages.

## v0.24.0 — 2026-09-07

**Declines that follow leverage — the leverage cycle, on by default**

- `-levgain` (default 6; 0 is 0.23.1's amplification bit for bit): a borrowing stock swings over
  years as a credit cycle of its own — a damped oscillator on a dedicated stream, four-year
  period, damping 0.2, the shape of the record's NFCILEVERAGE (weekly changes autocorrelated over
  a quarter, the level's autocorrelation 0.42 at a year and ~0 at two, rank spells of ~four
  months) — is paid down under stress, and the liquidity spiral's gain is multiplied by
  1 + levgain × (the stock's rise over its trailing-year average), so an ordinary shock cascades
  into a 20% decline where leverage has been building and not where it has not: credit GROWTH
  precedes the crisis (Schularick–Taylor), and the record's leverage index rises into every
  classic peak. Reading the stock's level, or the leverage ratio, instead puts the gain inside the
  drawdown, where the spiral already amplifies, and deepens crashes without concentrating them
  (hazard 1.1–1.3 at kurtosis 50–150); the growth read concentrates them at the calibrated
  kurtosis.
- The record's target, from FRED's NFCILEVERAGE on CRSP / SPY / NDX / QQQ 1990–2026
  (`macro-2026-09-06.tsv`): with the index in the top decile of its trailing year, a 20% peak
  falls within the next quarter 2.0–2.7× as often as unconditionally (1.45× on QQQ's four
  episodes), ~1.2× within a year, ~1× for 10% dips; the index's mean rank over the quarter before
  a 20% peak is 0.92–0.94. The model, on the emitted `macroCond` with the record's own statistics:
  1.68× / 1.39× / 1.35× on the S&P (a decoupled panel 0.94×), 1.47× on the Nasdaq at its
  re-solved recipe; build-up 0.92 / 0.84 (0.55 before the cycle); in its top decile at 0.51 of its 20% peaks (the record five of
  six), rank spells of 11 weeks against the record's 15. Two rows grade it: mechanism `macro cond
  concentrates the big peaks` (quarter hazard > 1.4×, the references' floor) and the build-up's
  fidelity band 0.82–1.00, now a PASS on both recipes. `hazard20q` / `hazard20y` / `hazard10q` /
  `p20q` join the sidecar's `macro` block; `world.levGain` names the dial.
- SIX DIALS RE-SOLVED so that every row the 0.23.1 world read stays where it was, on four seeds:
  `stress` 5.15 → 4.7 and `jumpVar` 0.14 → 0.11 (the cycle's cascades supply tail the jump channel
  and the spiral's base gain used to), `jumpSkew` 0.7 → 1.0 (the downside excess back on 3.26),
  `leverage` 0.12 → 0.10 (the leverage correlation and lag-1 clustering), `fundVol` 0.070 → 0.060
  (the cycle's fragile phases lengthen time under water: d10 back on 1.38) and `volPersist`
  0.992 → 0.993 with the stock's paydown at 0.007 per unit stress (its cascades shorten vol
  memory: lag-20 clustering back on 0.19). At the default seed: kurtosis 25.9, crashes 20.0 per
  century, median depth −22.2, worst-crash percentile 36th, vr60 1.08, downside excess 1.07,
  leverage corr 1.02, tail hedge 0.96, d5 / d10 1.08 / 1.38; every gate row green on both
  recipes and four seeds, `-crossasset` PASS (5 graded, 0 outside), the frozen fitness loss 0.786
  against 0.796. Disclosed: lag-20 clustering 0.19 against 0.225 (0.20 before), the one row the
  cycle costs.
- The defaults-change checklist executed: `0.23.1` joins the `-releases` rows (0.23.0's world,
  which 0.23.1 shipped unchanged), so `-atrelease 0.23.1` reproduces it bit for bit; every
  anchor spread re-frozen from `-noise -paths 200` at the adopted world (the same command at the
  outgoing world reproduces the previous literals); the dial-sensitivity table and the
  worlds document's measured numbers regenerated; the 0.24.0 recipes carry the cycle (below).

**The vol response to a fall, measured and reported**

- Every report now prints the |r| autocorrelation at lags 5 and 60 beside the graded 1 and 20,
  and a new line: the leverage-effect profile corr(r_t, |r_{t+k}|) at k = 1, 5 and 20 — how much
  of the next sessions' volatility a decline predicts. Both are in the sidecar's readings and in
  `amplifier-2026-09-07.tsv` for the CRSP century, SPY, QQQ and NDX.
- What they say: the record's volatility after a decline BUILDS for two to five sessions and
  stays elevated for about twenty (its |r| autocorrelation humps at lags 2–5, its leverage-effect
  profile still reads −0.079 at lag 5), where the model's fires on the next session and fades
  (−0.090 at lag 1, the record's, and −0.042 at lag 5, half of it). Every channel that makes
  volatility here responds on the session after the shock, so the profiles peak at lag 1 by
  construction. A 5–60 session volatility forecast read off a path decays about twice too fast;
  ranks and thresholds on the level are unaffected. REPORTED, not graded: the `equity d20`
  precedent for a statistic the model cannot currently reach.
- `-noiseasym T` and `-levpersist P` (both default 0, bit-identical) are the two mechanisms that
  move it, shipped off because each closes part of the gap and opens another. `-noiseasym`
  multiplies the diffusive noise by exp(g − Var g), g a cascade of the session's own diffusive
  DRAW — a unit normal, the one input the price cannot inflate — through a fast attack into a
  17-session decay, so the response peaks at lag 3–5: at 0.05 with the kick off it puts the
  lag-5 response on −0.053 at kurtosis 27.8, but the downside volatility excess falls to 1.5
  against 3.06; at 0.06 with the kick on it reaches −0.067 at kurtosis 45. `-levpersist` spreads
  the existing kick through weights that sum to 1: at 0.95 the hump closes and lag-1 clustering
  lands on the record's 0.298, but preserving the integral divides the per-lag amplitude and the
  lag-1 leverage correlation falls to −0.04 against a −0.093 anchor. The record's response is a
  plateau, not a spread integral. Closing it needs the model's tail to come from persistent
  volatility rather than from the spiral's spikes, a change to how kurtosis is sourced rather
  than a dial.

**The amplifier's gain scale, and the record's clustering profile**

- `-stressscale E` (default 0, bit-identical): the liquidity spiral's excess gain multiplied by
  (depth / 17.4)^E, so a thinner market's liquidity event is not proportionally larger than the
  reference world's. The ruler is the fresh-start cross-section of 35 instruments on a window
  opening at the 2007 high (`amplifier-2026-09-07.tsv`): crash count against volatility has a
  log-log slope of 0.01 — flat — where the model's `depth` sweep reads 1.8 and its two recipes
  1.44. The default world is unchanged at any E. `0.24.0-nasdaq` runs at 0.5 with `depth` 8.4,
  `refuge` 0.15 and `levGain` 8 re-solved: daily kurtosis 24 → 16 (the record's 9.6 at its own
  horizon), lag-1 clustering 0.38 → 0.31 (0.29), volatility 24.1–24.5% against the band's 23.5%
  floor, every class PASS on six seeds. Disclosed: the
  crash count stays at 36–37 per century against 25.6 (diffusion alone at this volatility
  crosses 15% thirty times a century, and the volatility band sets the depth), and lag-20
  clustering gives 0.22 → 0.18 against 0.25.
- The record's |r| autocorrelation PROFILE at lags 1 to 120, on the CRSP century and QQQ, is a
  new fixture: it rises from lag 1 to a hump at lags 2–5 and holds 0.13–0.17 at lags 60–120,
  where the model's decays from lag 1 and dies by 60; its leverage-effect profile
  corr(r_t, |r_t+k|) stays at −0.08 to −0.11 through lag 5 where the model's spiral gives −0.04
  past lag 1. A persistent asymmetric vol response at a ~20-session timescale is what the
  amplifier lacks; six forms inside it (a slow stress index, a slow vol factor, a delayed or
  spread attack, an EGARCH feed in three forms, a slower decay) each buy it with kurtosis or
  crash count, so the profile ships as a reported ruler (`AmplifierAnchorSuite` /
  `amplifier_anchor_tests` pin the fixture and the scale's flattening of the depth sweep).

**A macro panel, so a rule that reads FRED can be graded on simulated paths**

- `-macro 1` (default 0, off): six observables DERIVED from the model's own state after the price
  loop, each the counterpart of a FRED series and in its units — `macroSpread` (BAA10Y: equity and
  bond stress, the fast index plus a ~400-session credit cycle), `macroSlope` (T10Y2Y: the 10y
  minus the 2y yield the rate process implies, each the OU-expected average of the short rate over
  its horizon plus a term premium — derived from the same path that prices the bond, so it cannot
  contradict the `bond` column, and it inverts when policy is tight against neutral), `macroCond`
  (NFCILEVERAGE: the leverage cycle's ratio — the borrowing stock over the equity securing it —
  over its mean, plus the trend crowd's share over its home; emitted RAW because its counterpart
  is full-sample standardized and a fixed threshold on that level reads the future), `macroIvol` (VIXCLS: the session's conditional
  sd re-levelled onto the world's realized volatility by the bar channels' `k`, times the record's
  variance risk premium e^0.28), and two draw-free levels the loop already carries —
  `macroYield10` (DGS10: the 10-year yield the slope's long leg is, so the slope is this less the
  2-year) and `macroCredit` (TOTBKCR/GDP: the leverage cycle's borrowing stock, in percent; a
  consumer ranks the three-year change of the record's ratio, which carries a secular rise the
  model's stationary cycle does not — disclosed). Reaches no price: 0 is bit-identical, and every
  other column of a world with the panel on is that world's byte for byte. With `rate` already
  emitted, every input of a six-vote macro rule has a counterpart. Both twins byte-identical;
  sidecar schema 11 → 13 (`world.macro`, the six columns present only when on, `channels.macro`
  with each column's `counterpart` and natural `cadence`, and a `perPath` block beside each pooled
  macro statistic — `[p5, p50, p95]` across the ensemble of the per-path readings, for the
  hazard, the slope's inversion share, the vol premium and its R², and each member's forward R²,
  build-up and firing lag — so a consumer running one path can state the null's width without
  re-deriving it; the report prints one line of it). The 10-year and the credit ratio are
  reported, never graded: their record rows sit in the fixture (build-up 0.67 / 0.94 on the S&P
  against the model's 0.69 / 0.92).
- NO scale dials: a consumer's votes are percentile ranks against trailing history or a sign, so a
  column's scale is invisible to them; each map is a literal in its counterpart's units, disclosed
  as unanchored. The slope is the exception — rate units the model anchors — and is graded
  absolutely. Each noisy member carries a PERSISTENT measurement component (an AR(1), the credit
  factor as slow as the level itself) sized so no member predicts the forward 60-session return
  better than the record's counterparts do: the ORACLE BOUND, a graded row (record ≤ 0.019; the
  model reads 0.002–0.016).
- Publication is the consumer's layer. The panel is the value an agency would MEASURE that
  session; release lag, cadence and revisions are applied to an emitted column exactly as to the
  real series — a consumer's point-in-time loader already owns those rules, and the sidecar names
  each column's counterpart so it can route the column through the same table.
- The no-edge world is a sibling path, and `-macronull 1` writes one into the path's own file:
  the six columns come from the same world at another seed, its own price loop and measurement
  stream, so their coupling to this file's `price` is nil. The macro rows do not grade a null
  panel (its readings print as the no-edge level), the sidecar lists its columns in
  `ungradedChannelSeries` with `channels.macro.null` true, and `world.macroNull` records the
  dial. Needs `-macro 1`; one extra price loop per path. This is the distribution a
  minimum-detectable-effect calculation needs — and its readings say how large that effect must
  be: a decoupled panel still fires in 0.64–0.76 of the 20% episodes (coupled: 0.88–0.96),
  because a persistent series crosses its top decile somewhere in a quarter-plus-decline window
  whether or not it is coupled; what separates the two is the hazard (1.68× against 0.94×) and
  the build-up (0.92 against 0.48), while by the predictive R² they are barely apart (0.002–0.005
  against 0.001), as the record's own series are (0.0006–0.019). The fired shares are reported,
  not graded: they say a member is alive, not that it is coupled.
- The 10% episodes' firing lag and fired share are reported beside the graded 20% rows (`lag10`,
  `fired10`, in the report and the sidecar): on the S&P they put 8–9 fired episodes per reference
  behind the timing (record: conditions −44, spread +4; model −63, −9). On the Nasdaq the 10% set
  is mostly not macro events and corroborates nothing.
- Levels: a fixed threshold inside the record's interquartile range transports roughly (the
  spread's p10 and p50 sit on the record's); one in the upper tail fires less often in the model
  (its spread tops out near 3 against the record's 6 in 2008, its implied vol's p90 is 21 against
  28.5), because no map constant creates a tail the world does not have.
- Graded when on against the record (`macro-2026-09-06.tsv`, FRED 1990–2026 joined to CRSP / SPY
  and to NDX / QQQ, over the 20% episodes). The coupling tests are the conditions index's HAZARD
  and BUILD-UP above — the one genuinely leading signal in the panel, and not the run-up itself
  (the trailing-year return's own pre-peak rank is 0.46–0.78 on the record). The fidelity rows:
  the FIRING LAG of the spread and the conditions index, sessions from the peak to the first
  firing, the timing statistic that is invariant to how fast the decline runs — the record's
  conditions index leads the peak by about two months on every reference's classic episodes
  (−48 / −44 / −49 on CRSP / SPY / NDX; QQQ's +101 is a four-episode median with two late
  firings) and the model's is already firing when the quarter before the peak opens (−63); its
  spread trails the peak by +7 / +16, the model's leads by −6 / −14; both bands are shared by the
  two sets, ±40 sessions around the four references' median. Each member's persistence at 20
  sessions (spread 0.912 vs 0.962, conditions 0.992 vs 0.985 weekly, implied vol 0.750 vs 0.771;
  ±0.08); the slope's inversion share (0.130 vs 0.115); the variance risk premium (0.27 / 0.29 vs
  0.28–0.29). Both recipes pass realism, mechanism and fidelity on four seeds.
- Reported, not graded: every WARNING SHARE — the fraction of the decline still ahead at the first
  firing — because at one and the same lag it reads lower on an index that runs up harder into
  its peaks and falls less deep (2020: fired 44 sessions before both peaks, 0.82 of the S&P's
  decline ahead and 0.59 of the Nasdaq's), so it grades the index's price dynamics as much as the
  signal's timing; the model reads 0.63–0.74 against the record's 0.38–0.96. The implied-vol
  member fires a month BEFORE the peak (−33 / −36) where the record's VIX is coincident (±12): a
  high vol state is a cause of the model's declines where VIX is a response. The slope never
  leads: the model's inversions are regime-length (482 sessions against the record's 42 — it has
  no policy-tightening-causes-downturn channel). Its implied vol forecasts its own forward
  realized vol at R² 0.19 / 0.32 against VIX's 0.55, the unforecastable jump and cascade share of
  its realized variance. Levels are context only; the conditions index is wider than its
  counterpart (p10–p90 4.3 index units against 1.8) because its drawdown term rises with every
  decline, and a rank over a trailing window is the only sensible reading. The gate grades pooled
  statistics and a consumer runs one path: per 40-year path the slope's inverted share runs
  0–0.56 in one spell, and a single path's forward-return R² on the conditions index can reach
  ~0.1 — the sibling-path pairing is the no-edge comparison.
- `-atrelease 0.24.0-macro` (the default with the panel), `0.24.0-nasdaq`, `0.24.0-basket` and
  `0.24.0-nasdaq-basket` — each its 0.23.1 base with the panel and the leverage cycle: the S&P
  worlds take the dials 0.24.0 moved from the default, so none is restated; the Nasdaq worlds
  re-solve `stress` (4.4) and `jumpVar` (0) for their own depth and pass every class on four
  seeds.

**The Rust simulator is library code**

- `uni::market_sim` (the `market-sim` feature, on by default) replaces the `market_sim` example.
  `cargo install vastblue-uni` builds the binary — no `--example` — and a crate that depends on
  `vastblue-uni` runs the same paths in-process: `named_world("0.24.0-macro")`, `simulate` and
  `sim_paths` return `Path`s whose columns are the emitted TSV's (`price`, `bond`, `rate`, …, the
  channels, `macro_panel`), and `World`'s fields are the dials; `measure` reads an ensemble into
  a `WorldStats`, `gate_checks` / `failed_in` grade it against `anchors_named("sp500" | "nasdaq")`,
  `fidelity_rows` builds the sidecar's fidelity table, and `write_emitted` writes a path with its
  sidecar exactly as `-emit` does (`verdict_spec` says which ensemble the verdict is measured on).
  `main` is the CLI, so the binary and an in-process caller cannot diverge. The simulator's
  contract suites run as the library's unit tests. A consumer that wants only the numerics builds
  with `default-features = false`.

## v0.23.1 — 2026-09-03

**`-atrelease` names recipes, and 0.23.0 is frozen**

- `-atrelease 0.23.0-nasdaq` seeds the channel-emitting Nasdaq world (`-anchors nasdaq -depth 10
  -drift 0.105 -jumpvar 0.02 -fundvol 0.06`, every channel at its anchored dial) and selects its
  anchor set; an explicit `-anchors` still overrides. Recipes are built on the frozen release row,
  so a later defaults change cannot move them, and they are not `-releases` rows: that table grades
  every world against one anchor set. Both twins; contract tests pin the recipe to the frozen row
  and the nine published dials.
- `0.23.0` joins the frozen `-releases` rows, so `-atrelease 0.23.0` reproduces it under this and
  later binaries. The three `0.23.1-*` recipes carry every channel this release adds, the dividend
  stream at the set's anchor included.

**`-ddshape` grades against the anchor set's own references, on the model's own median**

- Each anchor set carries its drawdown-shape references (`ddshape-2026-09-02.tsv`, re-derived by
  `DdShapeAnchorSuite` / `dd_shape_anchor_tests`): the CRSP century, its three 33-year windows and
  SPY for the S&P set; the Nasdaq-100 index from 1990 and QQQ for the Nasdaq set. The report
  prints every reference, min/max rows across them, and the ratio against the longest history.
- The references are measured with the twins' own `ddEpisodes` and `pctile(.., 0.5)`. The 0.23.0
  SPY rows were NumPy medians, which average the two middle elements where `pctile` takes the
  upper, and the model rows were never on that convention: at four episodes the 20% depth read
  −40.6 against the model's-median −33.7, the decline 275 sessions against 355. The 1.42× decline
  duration and 0.61× worst-day share 0.23.0 reported at 10% were that mismatch; against the same
  median the shipped world reads 0.97× and 0.85× on SPY, and the deep decline's duration (0.51× the
  century's at 20%) is the miss that survives every reference.
- The eight loss spreads that were inline S&P constants — the three depth rungs, the valuation
  proxy and the four bond rows — are anchor fields, measured for the Nasdaq set at the
  `0.23.0-nasdaq` recipe. Its loss reads 2.020 under its own spreads (1.672 on the carried ones).

**The variance ratio is graded as a four-rung profile**

- `-validate` prints the variance ratio at 20, 60, 120 and 250 sessions, and the gate carries the
  ladder as ONE fidelity row (`variance-ratio profile ...`, the bounds in its name): every rung
  inside the real cross-section's envelope and the two short slopes inside theirs
  (`persistence-2026-09-02.tsv`, 39 readings, re-derived by `PersistenceAnchorSuite` /
  `persistence_anchor_tests`). The 250-session rung cannot discriminate — the record spans
  0.24-1.56 there — so the row binds at the short rungs and on the profile's shape. The
  `variance ratio 60d` gate row is retired into it; the loss row keeps its theory value of 1.00.
  The sidecar's `gate.varianceRatio` carries the four rungs' readings, since the profile is a
  gate row and not a `fidelity` row.
- The 60-session envelope is 0.50-1.20, from 0.50-1.15. The superseded fixture's century row
  (1.143) was on an unrecorded construction; on the model's own returns the CRSP century reads
  1.175, and a bound below a real reading fails the market that produced it. `WorldStats` gains
  `vr20`, `vr120`, `vr250`.

**A dividend stream, so a consumer's two-series convention has simulated coverage**

- `-divyield Y` (default 0, off): the world's mean dividend yield in %/yr. The session yield is
  Y × fundamental/price over the world's mean of it — a world constant solved on the fixed
  ensemble the bar level uses (`channels.level.kDiv`: 2.06 at the default, 2.30 on the Nasdaq
  recipe), because a per-path mean would leak the path's future — so a rich session yields less,
  as the record's does, and the ensemble's pooled mean yield is the dial; the reported median
  path's mean reads about 0.9× of it (2.62 at 2.95, 0.69 at 0.78). The traded price is the total-return
  index deflated by the yield accrued each session. Derived after the price loop, draw-free,
  reaching no price: `price` keeps its meaning and 0 is bit-identical. `-emit` gains `logTraded`
  and `divYield` when on; sidecar schema 10 → 11 (`world.divYield`, `channels.level.kDiv`, a
  `channels.dividend` reading). Both twins byte-identical.
- Anchored per set (`dividend-2026-09-02.tsv`, re-derived by `DividendSuite` / `dividend_tests`):
  2.95 on Shiller's S&P D/P over 1954–2023, 0.78 on QQQ's distribution yield over 2005–2026; the
  `dividend yield %` fidelity row grades the level against the window's annual means when the dial
  is on. An identity parameter, never searched.

**An open, so the bar is OHLC and a gap is a gap**

- `-overnight X` (default 0, off): the overnight share of the session's diffusive variance. The
  open is the bridge point at that share of the session — one normal per session from a dedicated
  stream — with the session's news jump and jump-channel move landing overnight whole, since they
  are the news that arrives while the market is closed, and the whole move becoming the gap when
  it overshoots the session on its own side. The bar's bridge then runs from the open over the
  remaining variance and the sign coupling reads the intraday return. Derived after the price
  loop, reaching no price: `price` keeps its meaning, and at 0 every existing bar is byte-identical.
  `-emit` gains `logOpen` when on; `logHigh`/`logLow` then bracket the open and the close.
- Graded when on (`bars-2026-09-01.tsv`, whose `overnightShare` rows become graded rows at tol
  0.10): the overnight share of daily variance as a fidelity row, 0.23–0.43, and a mechanism row
  the record shows — the worst 1% of sessions open with a larger share of the day gone than
  sessions do on average. Anchored `-overnight 0.20` on the S&P default (share 0.328; record 0.33)
  and 0.22 on the Nasdaq recipe (0.279; record 0.28).
- The bar dials re-anchor with the open, because the intraday bridge carries less of the session:
  `-rangescale 0.78` (from 0.63, the intraday haircut made explicit — 0.63/√0.67) and
  `-rangedown 0.13` (from 0.09, the coupling now read on the intraday return); range vs cc vol
  1.097 / 1.104 and down/up 1.135 / 1.136 on the two worlds. `-atrelease 0.23.1-nasdaq` names the
  Nasdaq recipe with the open on at those dials; `0.23.0-nasdaq` keeps its bars byte for byte.

**A basket of single names, so a rule that ranks a basket has something to rank**

- `-basket N` (default 0, off): N names as observational second-pass instances of the primary,
  each the shared sector leg (`-basketbeta` on the primary's observed return plus `-basketsector`
  idio riding the vol state × spiral) plus its own idio (`-basketidio`, on the vol state alone) and
  its own Student-t gaps (`-basketgaps` per year, symmetric). The equal-weight aggregate is the sector; the
  primary is untouched and 0 is bit-identical. `-emit` gains `logBasket` and `logName1..N` when
  on; `channels.basket` carries the readings and `channels.level.kVs` the idio's level. Both twins
  byte-identical.
- Graded at three levels against `basket-2026-09-02.tsv` (the consumer's eight semiconductor names under
  SMH, 2012–2026; re-derived by `BasketAnchorSuite` / `basket_anchor_tests`): per-name vol ratio
  and gap rate against the eight's ranges, the aggregate's correlation, beta and vol ratio against
  the eight's own basket read on the anchor set's primary, pairwise correlation, idio share and
  same-day tail coincidence against the eight's, and a mechanism row — pairwise correlation on the primary's worst decile exceeds its
  middle decile — that a beta-plus-noise leg cannot pass. The names' time 20% below peak is
  reported, not graded: the eight's 0.08–0.61 is survivorship, disclosed in the fixture.
- **A name's own gaps are symmetric, and the channel is therefore drift-neutral.** The down-skew
  belongs to the INDEX and already reaches every name through the shared leg: across the eight,
  own moves past 10% run 41 up to 32 down with mean +0.011, while SMH itself reads 1 up to 3 down
  at skew −0.27 (`basket-drift-2026-09-03.tsv`). A shifted own-gap channel would impose drift
  nothing compensates — at these rates about −0.2/yr of log drift, enough to turn a name's expected
  drift negative — so `BasketDriftSuite` / `basket_drift_tests` pin both the record's symmetry and
  the model's drift-neutrality.
- Anchored N 8, beta 1.56, sector 1.1, idio 0.9, gaps 6.0: at 200 × 100 the names read 2.49× the
  primary's vol and 2.13 gaps/yr, the aggregate corr 0.793 / beta 1.562 / vol 1.97×, pairwise 0.575,
  idio share 0.374, tail coincidence 0.547, worst-decile pairwise 0.682 vs 0.212. `-atrelease
  0.23.1-basket` names the S&P default with it on. Time below peak reads 0.548 against the eight's
  0.084–0.610 (median 0.236), a reported reading.
- The level-2 bands come from the anchor set: the eight against SPY (0.770 / 1.557 / 2.023) or
  against QQQ (0.837 / 1.365 / 1.630), and level 1's vol ratio against that set's primary.
  **The dials do not transport with them** — `-atrelease 0.23.1-nasdaq-basket` names the Nasdaq
  world with the basket at beta 1.37, sector 0.7, idio 0.85, gaps 8.0, and reads names 2.04× /
  3.78 gaps per year, aggregate corr 0.853 / beta 1.371 / vol 1.61×, pairwise 0.567, idio share
  0.380, coincidence 0.537, worst-decile 0.636 vs 0.140: all three classes PASS. Time below peak
  0.710, reported. The higher-volatility primary wants less idio and more own gaps than the S&P
  set, because the cross-section rows need per-name tails the shared leg cannot supply.
- The Nasdaq gap rate is a level, not a match. Level 1 grades volatility as a ratio to the
  primary, and that ratio's anchor is the eight against QQQ over 2012–2026 while the model's
  primary is anchored to QQQ over 1999–2026, which is a fifth more volatile. A name at the right
  ratio therefore clears 10% more often than the eight did: with own gaps off entirely the rate
  still reads 1.94/yr against their mean of 1.86, before the tail-coincidence row asks for more.
  The row passes on the eight's own range; read the rate as a level, not as a match.
- `-basketdrift X` (default 0, off, bit-identical): cross-sectional drift dispersion — the sd of
  the names' own annual log-drift offsets as a fraction of the primary's volatility, drawn once per
  name per path from its own stream and centred exactly, so the sector's log drift is untouched and
  only the cross-section moves. `channels.basket` gains `nameD20Spread`. Both twins.
- **What it is for: a null world for a rule that ranks names.** At 0 every name has the same
  expected drift by construction, so no name is better than another and any cross-sectional edge a
  rule shows is noise; set the dial and there is a real edge of known size to find. Sweeping it
  gives a ranking rule's detection threshold and the history it needs there — the basket analogue
  of what `-power` asks of the single-series statistics.
- **It ships at 0, and the fixture is why** (`basket-drift-2026-09-03.tsv`, re-derived by
  `BasketDriftSuite` / `basket_drift_tests`). Over the eight's own window the spread of realized
  drift across them is 0.068 against the 0.070 that a 14.6-year window generates from their idio
  volatility alone; for the 26-name population, 0.075 against 0.085. No true dispersion is
  detectable, and selecting survivors truncates the left tail, so 0 is a floor from biased data.
- The names' time below peak is **not** a dispersion miss and this dial does not close it: the eight's common drift is +0.304/yr against the shared leg's +0.117 over the same
  horizon, which is the survivorship the basket fixture discloses. Dispersion around the same
  centre widens the spread (0.14 → 0.67 across the dial's range) and moves the median only 0.528 →
  0.557. A rule reading mean drawdown across names should use its own rolling quantile, not an
  absolute level.

## v0.23.0 — 2026-09-02

**NEW MECHANISM, and a defaults change — the slow valuation cycle**

The model's valuation gap was 4x too tight and all lower wing: sd log(price/fair) read 0.095-0.102
against the record's CAPE-proxy dispersion of 0.24-0.41 (`valuation-2026-08-30.tsv`, from Shiller's
series: century sd 0.41, the calm 1990-2023 window 0.24, manias at 2.0-2.7x the mean valuation),
and no gate-passing setting of any existing dial moved it — every continuous channel paid the
60-day variance-ratio band first (the full sweep bought +0.01 of sd for the whole vr60 budget).

Two draw-free belief channels close it, both bit-identical off at 0:

- **`-beliefshare`** (default 0.95, `-beliefyears` 1.5): perceived fair value drifts toward
  realized prices, splitting reversion by FREQUENCY — the daily pull is untouched (beliefs barely
  move in 60 sessions), multi-year reversion falls to `1 - share` of the pull, which is where
  CAPE-scale swings live. Strictly below 1, or nothing anchors the price level (refused at the
  CLI, guarded again by the mechanism row's ceiling). SHORTER half-life and HIGHER share are the
  amplitude directions — the naive long-memory intuition inverts, measured: 12 years reads
  dispersion 0.115 where 1.5 reads 0.26 at share 0.9 — and share is the cheap currency: the
  half-life is what pays the depth rungs (0.5 years fails d10 outright).
- **`-capyears`** (default 1.5, `-capwindow` 6): beliefs capitalize the fundamental's recent
  excess growth into perceived fair — a growth regime priced as permanent — so a regime ending on
  its re-draw is a valuation decline with the fundamental fine. Bounded by a frozen 0.80-log span;
  the 6-year reading window is load-bearing (at 1 year the term passes `fundVol` noise into vr60
  capYears-fold: 2.3-5.2, measured).

The two halves are a PAIR: alone, the cap term fails the variance-ratio band (1.16) and beliefs
alone read all lower wing; the belief half REFUNDS the vr60 the cap half spends. The 0.22.1 world
is frozen as `V0_22_1` in the release table.

Graded on a new fidelity row, `valuation dispersion` (band 0.15-0.55, loss target 0.30 at
judgment 0.5) — a BAND, never a point ratio, because the record has no observable fair value and
CAPE is a proxy, with the haircut stated in the fixture — plus a two-sided mechanism row
(`valuation cycle engages, not unmoored`), an off-world in the sweep, the binding diagnostic
printed in every report (`valuation gap sd log(p/fair) ... century max ... over fair`), and
contract tests in both twins pinning bit-identity at zero, release inheritance, and
discrimination.

The defaults are anchored on a measured mania vector (Shiller 1881-2023, log CAPE about its mean:
sd 0.415, monthly-AR1 half-life 11.5y, BOTH wings near 27.5% of months past ±0.25 log — the
record's valuation wings are SYMMETRIC, so a mania is amplitude and persistence, not a missing
upper-wing channel; and at every major peak the 3-year resolution is price falling, never earnings
catching up). The shipped world reads dispersion 0.33 — inside the proxy windows' own 0.24-0.41 —
with a per-path cycle of half-life 7.9y and both wings near 23%, roughly HALF the record's cycle
from a fifth of it, and the record reads as a TYPICAL history on the row (real@ 39%). Disclosed:
the ensemble century max stays near +11% over FAIR (the ensemble's mean gap sits below fair; a
collapse from a 2x-fair peak remains out of reach — `-capyears 3` pays vr60 1.20 and d10 1.69),
and the model's cycle is more REGULAR than the record's (5y autocorrelation 0.84 vs 0.55, out of
reach from above at every setting). The slow epochs buy underwater time on the way to the record's
dispersion — the d10 and d20 moves in the table below are the price.

**What it moves, and the two rulers that read part of it as regression:**

```
                          0.22.1   0.23.0
  worst crash %, record@     18%      38%   <-- pessimism deepens what disasters start
  crashes/century           1.03     0.97
  return per vol            1.03     0.98
  variance ratio 60d        1.10     1.12
  equity d5 vs real         0.98     1.10
  equity d10 vs real        1.13     1.39
  equity d20 vs real        2.36     2.90   <-- see below
  median depth %            1.04     1.07
```

The depth rungs are graded against a relation fitted on 35 funds over 2001-2026 — a window with no
depression in it — and the CRSP index's own shares, measured with the model's definition and
committed as `depth-shares-2026-08-30.tsv`, run 1.3/2.3x that relation post-1954 and 1.8/4.6x over
the century at d10/d20. The model's shipped shares sit between the fund cross-section and the
post-war index. On the horizon-matched `-noise` reading nothing left its band on any seed tried,
and the tail improved materially; d10 stays inside its 0.70-1.55 gate with margin.

**Long-horizon variance ratios were measured and CANNOT anchor** — the negative result is
committed so it stays settled (`longhorizon-2026-08-30.tsv`, control columns reproduce the
persistence fixture to the third decimal): the record's vr(5y) is era-split with the sign flipping
between windows (0.730 for the century, 1.152 post-1954) under 30-40% block noise, and the model
sits inside the record on both horizons.

**FIXED — the twins' paths could diverge by one ulp through native libm calls.** The momentum
crowd's `tanh` disagreed between the JVM and Rust on a cycle-world input after four releases of
input luck (rebuilding it from the NATIVE `exp` only inherits exp's own wide-argument ulps — the
PARITY.md `log` class). `expDet`/`exp_det` is the fix: Cody-Waite reduction with fdlibm's split ln2
as bit patterns, a fixed Horner Taylor, and 2^k from raw exponent bits — every operation
IEEE-exact-or-fixed, so the twins agree to the bit BY CONSTRUCTION (~2 ulp accuracy, invisible to
a behavioural squash). Both squash sites use it. The cost is one cross-release compatibility:
pre-0.23.0 paths reproduce STATISTICALLY but not bit-for-bit at any dial setting, because
`trendPos` moved off the native tanh. Use it for any future transcendental that must match across
the twins.

Per the defaults-change rule, every `-noise`-frozen spread was re-measured at this release's
world, with the outgoing world run as the control (`volSd` 0.13, `retVolSd` 0.27, `kurtSd` 1.17,
`ac1Sd` 0.11, `crashesSd` 0.26, `medDepthSd` 0.17, `worstDepthSd` 0.19, `semiExcessSd` 1.54,
`levCorrSd` 0.44, `tailHedgeSd` 0.24, `vr` 0.35, `valuation dispersion` 0.64 — the wider cycle
makes single-history dispersion twice as variable, which is exactly the record's own
window-dependence — `d5` 0.19, `d10` 0.45, `d20` 2.38, bond vol 0.52, bond growth-crash 1.48,
infl-crash 1.99, bond depth 0.36; kurtosis stays pinned twice as tightly as pre-0.23 because the
rarer-larger jump pair narrows single-history spread) — and the measured tables in
`docs/MarketSimWorlds.md` were regenerated at it. The calibration loss on the frozen ensemble
reads **0.796** (not comparable to 0.22.1's 0.579: the target set gained the valuation row and the
three asymmetry rows below, and the weights re-froze). `beliefShare` and `capYears` joined
`-calibrate`'s ranges. The Nasdaq recipe inherits every defaults change and still passes all three
gate classes unchanged.

**The verdict is graded at the calibration horizon.** Every band and anchor weight is calibrated
on 100-year ensembles, and several graded statistics grow with the measurement window — sd
log(p/fair) reads 0.11 at `-years 30` against a mechanism floor of 0.13 set from the century
record, so a 30-year `-validate` failed the gate on horizon, not on substance, and every short
export's sidecar stamped `mechanism: FAIL`. `-validate` and `-emit` now measure their verdict
ensemble — gate classes, fidelity table, sidecar rows — at 100 years whatever `-years` is passed;
`-emitgate 0` still grades the emitted ensemble itself, caller's horizon and all. The report
section keeps describing the ensemble you asked for, and names the split when the two differ
(`graded on 200 paths x 100 years — the calibration horizon; …`). `gate.ensembleYears` records
the verdict ensemble's horizon. At `-years 100` nothing moves: same seed, same draws,
byte-identical output.

**FIXED — `-emitall` re-simulated the extreme rows' century ensemble once per emitted path.** The
sidecar's fidelity rows are constant across a batch, but every write rebuilt them, and building
them simulates a fresh 200-path × 100-year ensemble — in every release since the
extreme-percentile rows landed in 0.22.1. The rows are now built once per invocation and shared
by the printed table and every sidecar (which also removes the one way the two could disagree): a
40-path × 33-year `-emitall` drops from 22.2 s to 2.9 s, and the marginal cost per path returns
to the ~45 ms formatting floor `docs/MarketSimWorlds.md` states.

**Three return asymmetries measured, anchored — and CLOSED by the mechanisms below.** Equity
records are asymmetric three ways the target set could not see: the downside disperses more
than the upside (Roy 1952 / Markowitz 1959 ch. 9), a decline raises future volatility where an
equal rally does not (the leverage effect), and stock-bond dependence differs between calm days
and crisis (Longin-Solnik 2001 / Ang-Chen 2002). Three per-path fidelity rows grade them, each
against a committed fixture measured with the model's own close-only conventions
(`test-data/equity-anchors/asymmetry-2026-08-31.tsv` — the CRSP daily control plus 18 fund
histories; `test-data/bond-anchors/tailcorr-2026-08-31.tsv` — the SPY/TLT and QQQ/TLT pairs;
`AsymmetryAnchorSuite` / `asymmetry_anchor_tests` re-derive every shipped literal):

- **`downside vol excess %`** — `100*(sd_down/sd_up - 1)` at tau 0, graded as the excess
  because the raw ratio sits too near 1 for a model/real quotient to ever miss. Record +3.1 on
  every CRSP era, positive on 15 of 18 funds; the shipped world reads **+3.05** (-1.4 without
  the news channel).
- **`leverage corr`** — `corr(r_t, r^2_{t+1})`. Record -0.09 on every CRSP era, negative on
  all 18 funds; the shipped world reads **-0.089** (-0.03 from the liquidity spiral alone).
  The sharper Patton-Sheppard signed-half regression was measured and CANNOT anchor on
  close-only data — era-split with the sign flipping (c1926 -0.20, c1990 +0.34; the 1930s'
  giant up-days live inside the same high-volatility stretches as the down-days) — and the
  fixture commits those columns so the negative result stays settled.
- **`tail hedge corr`** — stock-bond correlation on calm sessions with the equity return below
  its own calm q10, against the pair's own record (-0.27; the TLT window is one disinflation
  era, matched by the model's calm mask). The shipped world reads **-0.24** (-0.55 with the
  refuge reading live stress: day-frequency flight-to-quality twice too reliable exactly in
  the left tail).

All three carry judgment 0.5 with `-noise`-frozen spreads and NO gate bands — first-cycle
disclosure, the `d20` pattern; bands wait for a release of margin data. On all three the record
reads as a TYPICAL single history of this model (43rd / 47th / 22nd percentile).

**NEW MECHANISMS, and a defaults change — the asymmetry adoption.** Three channels close the
rows above; each consumes no draws when off, is bit-identical off, and is pinned inert in every
frozen release by contract tests in both twins:

- **`-leverage`** (adopted 0.12) — EGARCH's signed term: a decline raises the NEXT session's
  diffusive volatility by `exp(leverage * decline-in-realized-sds)`, saturated at 4 sds; an
  equal rally raises nothing. Two constraints set the form. Fed into the 0.99-persistent
  log-vol state the kick self-excites — log-vol responds per session while the normalising
  scale EWMA lags ~140, so every expansion reads as fresh declines (vol 16% -> 45% at the
  first anchor-reaching setting) — so it is a transient one-session multiplier, which is also
  the lag-1 statistic the row grades. The saturation is a priced trade: uncapped, one jump day
  mints a 2.6x next-session multiplier and the kurtosis ceiling flips on seed draws; capped,
  roughly a third of the graded correlation goes with those co-extreme pairs and the dial
  sizes ~2x larger. The decline it reads INCLUDES the same session's news jump.
- **`-newsrate` / `-newssize`** (adopted 1.3/yr x -3.3%) — fair-value news jumps, the
  PERMANENT repricing channel: the fundamental and the price take the full drop in the SAME
  session, gap-invariant, so the value channel, the belief EWMA and the mispricing see nothing
  and there is no rebound to arbitrage back. That is the channel a transitory dial cannot be:
  an amplified transitory down-shock must be arbitraged back and the recovery IS trend (vr60
  pays ~+0.02 per 0.01 whether the asymmetry rides the noise or the flow-and-noise — both
  measured), where the permanent step leaks ~+0.02 of vr60 at FULL effect (four-seed mean;
  neither the momentum crowd nor the recovery drag carries it — both measured). Its variance
  DISPLACES diffusive noise, the `jumpVar` budget rule: added on top instead, equity vol and
  the crash rate pay ~5 seed-sd and no amplifier dial buys them back. The budget bounds the
  pair: `newsRate * newsSize^2` must stay below `252 * SIGMA_N^2` (0.0123; size below 0.097 at
  the default rate) — past it there is no diffusion left to displace, the price runs on jumps
  alone and the bar channels' world level has no diffusion sd to stand on, so the CLI refuses
  the world naming the bound (`-calibrate`'s ranges cannot reach it). Rarer-larger events buy
  more asymmetry and more kurtosis per unit of variance (at equal variance, 1.5/yr x -4% buys
  +3.4 of excess where 6/yr x -2% buys +1.3). Draws come from a dedicated stream; a
  deterministic compensator returns the drift cost on both legs. `-downshock` ships at 0 —
  retired as a default by this channel, kept as a dial with its structural bound documented.
- **`-refugedays`** (adopted 1) — the refuge bid reads SETTLED stress, an EWMA that EXCLUDES
  the current session: flight-to-quality follows the stress investors went home with, not the
  move printing right now. The calm-day stock-bond correlation is carried almost entirely by
  the same-session stress delta (cov(r_eq, stress_t) is cov(r_eq, delta-stress_t), and
  delta-stress is r_eq's mirror), while the crisis rally rides the stress LEVEL, which a
  one-session lag keeps: calm-day corr -0.50 -> -0.23 with the growth-crash rally intact, and
  by 10 sessions the rally dies (the mechanism gate fails there). `margin` keeps reading live
  stress — a margin call does not wait overnight.

`-jumpskew` moves 0.4 -> 0.7 (a deeper down-shift, variance-normalised), the jump channel goes
rarer-larger (`-jumpvar` 0.14 at `-jumprate` 0.0035), and stress 5.15 / volOfVol 0.022 /
volPersist 0.992 / valuePull 0.056 / recoveryDrag 8.5 / drift 0.122 / refuge 0.115 hold the rest
of the world on its anchors. All three mechanisms joined `-calibrate`'s ranges.

Verified at 200x100 as 8-replicate means: the three asymmetry rows read **1.06 / 0.95 / 0.87** of
their records at the shipped world, `bond growth-crash` 1.09, clustering lag 1 ON the century
anchor (1.04), `bond depth vs vol` 1.29 (the easing re-solve below spends its head-room on the
`-crossasset` ladder), d20 2.90; on the four gate seeds three PASS all three classes and seed 7
fails only vr60 (1.15-1.18). **One row gives ground beyond seed noise as this adoption's priced
cost: clustering lag 20 reads 0.197 against the 0.225 anchor — serially-independent news days
dilute long-lag |r| correlation, and no in-band dial buys it back.** `easing` re-solves 0.060 ->
0.052 — the settled-stress refuge moves the `-crossasset` window with the equity world, as 0.22.0's
equity change did — and 5.2 rate points is the BOTTOM of the real easing-cycle range (2007-08 ran
5.1), so the "one full real easing cycle" anchor holds: at 0.060 the shipped duration's bond
depth fails its band outright (1.37 on the gate seed), at 0.045 the d=5.70 ladder rung converges
below its floor (0.64 at 400 paths), and 0.052 passes both (`-crossasset` verdict PASS, 0.70 /
1.30). `-releases` aggregate |ratio-1|: this world reads 3.89 against 6.09 for the best earlier
release (0.22.0).

**NEW — `-atrelease V` runs a past release's world under the current binary.** Seeds every dial
from the frozen world of release `V` (any `-releases` row, or the current version), so a consumer
pinned to a past calibration takes binary fixes without taking a recalibration; explicit dial
flags override the base wherever they appear. Paths reproduce statistically, bit-for-bit only
back to 0.23.0 (`expDet`), and the gate grades with the current rulers — a world predating a
mechanism fails that mechanism's rows honestly; pair with `-gate realism` to require only what it
claims. See "A pinned world without a pinned binary" in `docs/MarketSimWorlds.md`.

**NEW MECHANISM — the satellite equity leg (`-satbeta`, `-satidio`), off by default.** A second,
higher-beta equity market — the Nasdaq to the default world's S&P — derived from the primary leg:
`satBeta` times the primary's observed return plus idiosyncratic noise riding the primary's FULL
vol state, log-vol and spiral amplification both. The state-sharing is the anchored constraint,
not a convenience: SPY–QQQ correlation is state-flat (0.853 calm, 0.852 stressed) BECAUSE
idiosyncratic vol triples with the shared state; constant idio noise manufactures a
stress-correlation kick the record does not have (+0.30, measured). At the anchored
`-satbeta 1.2 -satidio 0.77` the leg reads corr 0.849 / vol ratio 1.41 / beta 1.20 against
anchors 0.853 / 1.40 / 1.195 (`joint-coupling-2026-08-31.tsv`, SPY–QQQ 1999–2026; re-derived by
contract tests in both twins). `satIdio` is the idio sd as a FRACTION of the world's realized
volatility, the depth rungs' own-vol philosophy, so the coupling holds at any world's volatility,
and the dials are anchored, not searchable, like `-duration`. Disclosed misses, one family:
rolling-correlation and rolling-beta distributions run narrower than the record's (the missing
corr-regime and mania structure), idio clustering light (0.25 vs 0.35). Draws come from a
dedicated stream; 0 is bit-identical off. The TSV gains a `logSat` column present ONLY when the
leg is on — the NATURAL LOG of the satellite price, because a level near 1e6 at six decimals sits
within reach of a cross-language rounding tie (PARITY.md §6, measured).

**NEW — `-crowd drawdownNN`: the drawdown family as a crowd.** Exposure 1 within NN% of the
running peak, 0 past it, same banded structure and information set as the trend crowds;
draw-free, default world untouched. What it answers: a crowd running the drawdown rule's own
family at the rule's own threshold is SYMBIOTIC, not destructive — `cut below -10%` reads vsFlat
net +1.29 pp/yr under `-crowd drawdown10` against +0.25/+0.43/+0.29 under the
momentum/trend200/volscaled crowds, with 0% ruin: the crowd's de-risking deepens declines the
rule has already left and its re-entry powers the recovery the rule buys back into. The boost is
threshold-specific — the drawdown-20 crowd's world fails the acceptance gate, and inside it the
-10% rule reads +0.36 — and the pressed-hard REACTIVE world remains the case where the family's
rank collapses.

**EVERY EMITTED CHANNEL IS GRADED — the gate covers what it ships beside.** A channel that is
bit-identical off cannot perturb the graded price series, which is what makes it safe to add — and
exactly why a verdict computed from the primary leg alone cannot see it: without rows of its own a
sidecar would print `"fidelity": "PASS"` beside a `logSat` column that verdict never examined, and
`logSat` is exactly the column a reader would take as their second index. **Fifteen gate rows
close it.** The satellite leg is graded on ten — correlation, |r| correlation, beta, and
volatility ratio, plus kurtosis, both clustering lags, the 5% and 10% depth shares and the crash
rate — every one a RATIO to the primary leg rather than a level, anchored on what QQQ holds to
SPY over their shared window. Ratios are the honest form: the satellite is a coupled second leg at
this world's own scale and is not claimed to be any index, so what can be graded is the relation a
higher-beta leg holds to its primary, exactly as the depth rungs grade each world at its own
volatility. Levels would have asked the wrong question — against QQQ's absolutes the leg misses
kurtosis in both directions. The bar channels take five more rows, the same readings the
build-time suites assert from `bars-2026-09-01.tsv`, carried into the runtime gate. The rows exist
only when their channel ran, so a channels-off world's verdict is byte-identical to what it always
was, and contract tests in both twins pin both halves: no channel rows when off, and a materially
wrong leg or bar (2.6x beta, 3x range scale) must FAIL. `gradedSeries` lists every series the
verdict was computed from — `price` and `bond`, plus the channel columns whenever their rows ran —
and `ungradedChannelSeries` is consequently empty in every world the model can currently emit; it
stays in the schema because the next channel is ungraded until someone anchors it, and that has to
be said beside the data. The report prints every channel reading the rows grade, and a top-level
`channels` sidecar block carries them as data, led by the world level the channels were sampled
at, so a channel FAIL can be sized from the file alone (`fidelityFailed` names a band, not a
value).

One row carries a disclosed tension rather than a clean pass: the model's leg opens ~1.6 crash
episodes per primary episode against the record's 1.17. One history cannot resolve that ratio at
all (SPY and QQQ show ~6 and ~7 episodes in 27 years; five-year blocks read 1.00-2.00), so the
band admits the model and the central tendency is stated rather than buried.

**FIXED — the Nasdaq anchor set's sampling spreads were the S&P's**, carried over with a comment
promising to re-freeze them once a Nasdaq-calibrated world existed. One has existed since 0.22.x,
so they are now measured at that recipe — and the assumption that carried values were
"approximately right" was false where the worlds differ most: `medDepthSd` read 0.10 against a
measured 0.37, a 3.7x OVERWEIGHT on the heaviest row in that set's loss, and `semiExcessSd` 1.54
against 3.57. The S&P world is untouched, and the Nasdaq recipe still passes all three classes on
its corrected weights. Its fitness loss reads 1.672 where the carried spreads gave 2.209, with the
weight moving off median depth and clustering — a `-calibrate -anchors nasdaq` result from before
this change optimised a different function. Still shared and now disclosed in code: the sds passed
inline to `wgt` are per-target rather than per-anchor, so they remain the S&P world's readings for
both sets. Three smaller corrections travel with it: the fidelity header printed `return per vol
CRSP 1954-2026` as a literal and so mislabelled every Nasdaq run (now a per-anchor field), the
depth-solve bracket started at 10.0 and therefore refused the equity-at-anchor solve for every
Nasdaq world (now 5.0, since volatility falls as depth rises), and `-releases` grades
S&P-calibrated frozen worlds against whatever anchor set is active, which it now says out loud.

**The channel dials are relative to the world's own volatility, and the level is a constant of
the world.** `-satidio` and `-rangescale` both ride the session's own diffusion state re-levelled
onto the world's realized close-to-close volatility — k = realized sd / mean diffusion sd, solved
once per world on a fixed ensemble (8 paths × 100 years at a fixed seed; a mean over ~200k
sessions, under 1% sampling error even at kurtosis 60) and shared by every path of that world —
because what share of a world's variance its diffusion carries is a property of the world (depth
10 and jumpVar 0.02 each move the range ratio by 0.06-0.08), so an absolute dial cannot transport.
At the same dials on the default world / the Nasdaq recipe / a kurtosis-61 world, satellite
correlation reads 0.853 / 0.848 / 0.86 and range vs cc vol 1.111 / 1.112 / 1.07, and across
sixteen worlds correlation holds within 0.001 and vol ratio within 0.003. The realized side is the
OBSERVED return, markdown and news included (the model's internal scale excludes both, and their
share differs by world too); the satellite's state factor is the vol state times the spiral's
amplification, re-levelled by its own root mean square. The channels are observational — nothing
reaches a price; the first nine emitted columns are bit-identical with them on or off — which is
what licenses sampling them in a second pass after the price loop, at a level from OUTSIDE the
path. It has to come from outside: a causal estimator is biased or noisy (an EWMA saturated at
four sds has a truncated variance as its fixed point whose truncated share is a property of the
tail, 0.92 at kurtosis 13 and 0.56 at 96; unsaturated, it re-learns the level from every extreme
session and mints idio kurtosis 31 against the record's 17), and a constant read off the path
itself LEAKS — it says nothing about when, but it carries the whole path's level, so years 1-10 of
a bar series predicted the log volatility of years 11-100 at +0.81 against +0.06 in a channel-free
control, and pinned the graded range row by its own definition. `channels.level` in the sidecar
records the k the emitted data was sampled at.

**NEW MECHANISMS — the bar channels (`-rangescale`, `-volidio`), off by default.** Bars stop
being close-only. The RANGE: high/low sampled per session from the EXACT Brownian-bridge extreme
distributions, endpoints at the observed open (= prior close; the model has no overnight) and
close, diffusion scale the session's OWN noise sd as the price received it — news damp, vol
state, leverage kick, jump mixing, spiral amplification — re-levelled onto the world's realized
volatility, times the one disclosed identification dial (anchored 0.63). The range therefore
scales with the session's noise, not with |return|, which is what a range-reading detector can
test: the record's corr(lnH/L, |r|) is only 0.70-0.72 (`bars-2026-09-01.tsv`, SPY/QQQ OHLCV),
and the clustering that makes range a better vol proxy than |r| (acf20 0.42-0.54 vs ~0.20)
EMERGES from the shared vol state — at the anchored dial the model reads mean-range/ccvol 1.110
vs 1.10-1.12, acf1/5/20 0.66/0.57/0.41 vs 0.67/0.56/0.42, corr with trailing vol 0.69 vs 0.68.
The VOLUME: a log turnover index riding the range — elasticity 0.51 to the range's deviation
from its slow normal plus 0.145 to yesterday's (the distributed lag `v_t ~ rx_t + rx_{t-1}`; a
single-lag fit reads 0.59 because the range's own autocorrelation absorbs the second term), a
down-day term, and a two-component persistent idio, all structural constants FROZEN from the
measured volume-on-range regression (the fixture's `const` rows, asserted by contract tests in
both twins; the residual's acf5/acf1 of 0.84 is what rules out a single AR(1)) with one anchored
dial (total idio sd 0.34): sd 0.490 vs 0.42-0.50, corr with range 0.53 vs 0.54-0.55. The lag
term exists because the record's volume autocorrelation EXCEEDS the variance-share blend of its
parts (0.64 vs 0.52) — only a cross-term can do that, and an independent idio leaves
corr(rx_t, resid_{t+1}) at ~0 where the record reads +0.14/+0.19; with it the cross-term reads
+0.140 and volume acf1 0.59, acf5 0.47 and acf20 0.32 sit on anchor. `-rangedown` (anchored 0.09)
is the SAME-SESSION sign<->vol coupling — the bridge sigma takes (1 + x) on a down session and
its reciprocal on an up one — and ONE dial carries BOTH channels' sign asymmetry: range down/up
1.14 against 1.109-1.142 and, through the elasticity with no volume-side term, volume's down-up
gap 0.097 against the intraday-sign 0.094-0.098. What remains disclosed: the bridge draws' lag-0
noise leaves corr(range,|r|) at 0.82 against the intraday 0.79-0.80 and volume acf1 short of
0.64-0.70; a joint (H,L) sampler does not help — measured against discretized-bridge ground truth
it raises that correlation further (+0.045 to +0.089 across sigma regimes) for 4-6% less relative
range noise. The overnight share (33%/28% of close-close variance) is the stated
commensurability haircut, and Parkinson recovering real INTRADAY vol at 1.00 exactly is what
validates the ruler pair. Draws come from dedicated streams; 0 is bit-identical off, and volume
leaves the sampled bars bit-identical (tested). The TSV gains `logHigh`/`logLow` and `logVolume`
when their channels are on — log columns, the `logSat` tie rule.

**`EmitSchema` 6 -> 10.** The `world` block gains the four valuation-cycle dials, the six
asymmetry dials (`leverage`, `downShock`, `jumpSkew`, `newsRate`, `newsSize`, `refugeDays`), the
satellite's `satBeta`/`satIdio` and the bars' `rangeScale`/`rangeDown`/`volIdio`; `gate` gains
`ensembleYears` (the verdict horizon), `anchors` (which ruler graded the world — a `-anchors
nasdaq` run was otherwise indistinguishable from an S&P one in its own provenance record),
`gradedSeries` and `ungradedChannelSeries`; a top-level `channels` block carries the channel
readings. The TSV gains `logSat`, `logHigh`/`logLow` and `logVolume`, each present only when its
channel is on and each a natural log. A channels-off 0.23.0 sidecar differs from a 0.22.1 one in
the schema number, the new zero-valued world fields and the new `gate` fields, so a schema-6
reader that ignores unknown fields and columns keeps working. Schemas 7 through 9 were never in a
release.

## v0.22.1 — 2026-08-30

The release where the century-scale tail became measurable, turned out to be the OPPOSITE of what
four releases of documentation claimed, and got its mechanism. Three strands: how an extreme is
reported (a percentile, never a ratio), what it is anchored to (the century, not a window that
opens after 1929), and the macro-disaster channel plus defaults change that closes the miss the
first two exposed. Below them, five defects in how the simulator reports on itself. Any world
carrying `-disasterrate 0` reproduces its pre-0.22.1 paths bit for bit.

**FIXED — `worst crash %` was graded as a ratio, and that ratio measured the ensemble size**

Every other fidelity row compares a per-path central value against the record. This one is the
deepest episode in the *whole pooled ensemble* — ~4,400 episodes at 200 x 100 — divided by the
deepest of roughly 18 in one 72-year history. It never converges. Same world, same seed, every dial
fixed:

```
   paths   market-years   worst crash %   old ratio (vs the old -56.8 anchor)
       1            100         -72.92        1.28
      20           2000         -80.40        1.42
     200          20000         -85.33        1.50   <-- old report said MISS
     400          40000         -89.71        1.58
```

The old MISS verdict flips between 20 paths and 200. A median survives pooling; a minimum does not.

`-validate` and the `-emit` sidecar now report such a row as the record's **percentile among single
histories of the anchor's own length** — `-noise`'s `real@`, computed from the same call so the two
reports cannot disagree — and carry **no ratio at all**:

```
 worst crash %   model   -85.33   real   -84.10   record@   1% of 100y histories (n=200)
```

Below 20 histories the row reads `n/a` and a MISS: one history reads 0% or 100% and neither is a
measurement. `ExtremeTargets` / `EXTREME_TARGETS` classifies the rows, and contract tests in each
twin pin the split, the no-ratio invariant, the unmeasurable case, and that the pooled minimum still
runs away across the range the percentile holds steady over — so the fix cannot be undone as
cosmetic.

**RE-ANCHORED with it — `worst crash %` −56.8 -> −84.1, and its own window**

−56.8 was the worst of 1954-2026, and **1954 opens after the 1929-32 decline that sets the record's
worst**. The anchor graded the tail against a window with the tail removed. Over the century, on the
model's own 15% threshold, the record reads −84.1% (`episodes-2026-08-29.tsv`, `w1926`).

The deepest episode is the one statistic a window can delete, so `Anchors` now carries
`tailWindow` / `tailYears` separately: across the fixture, median depth swings 11% between windows
and the crash rate 30%, while the worst swings **54%**. `tailYears` is 100 for the S&P set, 27 for
the Nasdaq set, and `EpisodeAnchorSuite` re-derives the value from the fixture and pins what the old
one was. The test that used to assert `worstDepth` matched `w1954.worst` is gone — **it certified
the truncation**, which is what a test does when it pins an anchor without asking whether the window
can host the statistic.

**The miss runs the OTHER WAY from what this project reported for four releases.** Against the
century the record sits at the **1st percentile**: the model's median century reaches −60.1% where
the record reached −84.1%, so its century-scale tail is too *shallow*. The claim that the worst
crash was "overstated 1.60x" is withdrawn — it was an ensemble minimum over a truncated window.
It is one episode and so one draw; p≈0.01 under this model is suggestive, not proof. Ruin rates for
levered sleeves read off the ensemble minimum remain **upper bounds, not estimates** — that minimum
is drawn from 20,000 market-years and no fund lives that long.

**It also surfaced a Nasdaq miss the ratio was hiding.** That world reads `record@ 2%`: QQQ's −83.0%
is deeper than 98% of 27-year model histories. The old ratio read 1.16 and looked fine. Disclosed,
not gated; the gate verdict is unchanged.

**The calibration loss now grades the tail by a statistic that converges.** `-fitness` and
`-calibrate` score `worst crash %` as the **median of single-history worsts at the anchor's own
horizon** — the converging centre of the distribution the percentile is read from, in the standard
loss form — never as the pooled ensemble minimum, whose distance from a one-history anchor tracks
the ensemble size. Judgment stays 0.5 — one draw of a max, partially redundant with the crash-rate
and depth rows. Each scoring evaluation pays one extra single-history ensemble per extreme anchor
(60 at the frozen configuration; `-calibrate` roughly doubles per candidate).

Scope: `-releases` and `-crossasset` keep the ratio, because every column there shares one ensemble
size, so the movement between worlds is real even where the level is not; both mark the row.
`EmitSchema` 5 -> 6: each fidelity row gained `aggregation` and `horizonYears`, `ratio` became
nullable, `percentile` is new — and `world` gained the five `disaster*` dials below.

**NEW MECHANISM, and a defaults change — macro disasters carry the century-scale tail**

With the tail honestly anchored, the model could not reach it: across every gate-passing setting of
every dial (recovery pair, stress, depth, value, jumpvar, haltlimit, volofvol, volpersist, fundvol —
measured 2026-08-30) the median century-worst sat at −58..−61 against the record's −84.1, because
the calibrated bands fence off every CONTINUOUS extra-variance channel: `-fundvol` breaks the 60d
variance ratio, `-stress` breaks kurtosis, `-depth` breaks volatility. Decomposing the model's
deepest crashes showed why: **every one starts from a peak at fair value** (p/f 0.96-1.19) — a
fundamental collapse plus undershoot, with no 1929-style mania to unwind and no depression channel.
A limits-to-arbitrage drag on overvaluation was tried and moved nothing: with `valuePull` closing
gaps in ~15 sessions, nothing ever gets 10% above fair value, so there is no brake to release.

`-disasterrate` (default **0.6**/century) starts a rare multi-year collapse of the real
fundamental — the Barro-Rietz channel: `-disastersize` 2.0 log over `-disasterlen` 2.5 years, with
`-disasterrecover` 0.5 of it reversing over `-disasterreclen` 4 years and the rest permanent.
RARITY is what buys admission: a once-per-century-scale event barely touches daily volatility,
kurtosis or clustering. Draws come from their own stream, so `-disasterrate 0` reproduces the
pre-disaster world **bit for bit** and every frozen release row inherits it. Ships with the house
mechanism rules: a binding diagnostic (`macro disasters N/century` in every report), a two-sided
mechanism gate row (`macro disasters strike, not every decade` — an off-world fails it, which is
what a mechanism row means), an off-world in the sweep, and contract tests in both twins pinning
bit-identity at zero, release inheritance, and that the channel moves the statistic it was added
for.

`Defaults` moves: the five disaster dials plus `drift` 0.113 -> 0.118, compensating the expected-
return cost of the unreversed half (~0.6%/yr); the 0.22.0 world is frozen as `V0_22_0` in the
release table. What it buys, at 200x100 on four seeds (all three gate classes PASS on every one):

```
                        0.22.0   0.22.1           the record's century-worst among
  worst crash %, record@    1%      18%       <-- model centuries; the headline
  crashes/century         1.07     1.03
  equity d5 vs real       0.95     0.98
  kurtosis                1.01     0.98
  median depth %          1.04     1.04
  equity vol %            1.00     1.00
  variance ratio 60d      1.00     1.10       <-- the stated price, see below
  equity d10 vs real      0.99     1.13
  equity d20 vs real      1.73     2.36       <-- see below
  bond growth-crash       1.44     1.48
```

The Nasdaq recipe inherits the channel and improves the same way: QQQ's −83.0% moves from the 2nd
percentile of 27-year model histories to the 9th.

**The two rows that move against their targets are measured against disaster-free windows, and the
committed fixtures say so.** The variance-ratio target (1.00) comes from modern windows; the CRSP
**century** — the window with 1929-32 in it — reads **1.143** in `persistence-2026-08-29.tsv`, and
a multi-year decline IS signed serial dependence, so a disaster-bearing century at 1.10 is more
century-like than the 1.00 the old world read. The d20 relation is fitted on 35 funds over
2001-2026; the model's time >20% under water (0.126 of sessions, median path) sits *below* a rough
reading of the real century's own share (~0.15-0.20). Both are disclosed beside their rows in
`docs/MarketSimWorlds.md`; neither band moved.

Per the defaults-change rule, every `-noise`-frozen spread was re-measured at the adopted world
(`retVolSd` 0.18→0.21, `kurtSd` 2.25→2.37, `medDepthSd` 0.13→0.16, `worstDepthSd` 0.24→0.18 at the
new 100-year horizon, `vr` 0.32→0.36, `d5` 0.15→0.17, `d10` 0.34→0.38, `d20` 1.62→1.89, bond
growth-crash 1.18→1.48, infl-crash 1.95→1.97, bond depth 0.34→0.36), the measured tables in
`docs/MarketSimWorlds.md` were regenerated at it, and the calibration loss on the frozen ensemble
reads **0.579** against the 0.22.0 world's 1.149 under the same weights (0.649 of that is fidelity;
0.5 is its now-failing disaster mechanism row). The three disaster dials joined `-calibrate`'s
search ranges.

**FIXED — the printed MISS flag and the sidecar's `miss` disagreed on a NaN ratio.** The report used
`ratio > 1.5 || ratio < 0.667`, which a NaN fails both halves of, so the table showed no flag where
the sidecar recorded `miss: true`. Both now read one admissible interval, negated.

The four below fired only where a run was already off the calibrated path and the tool said
otherwise.

**FIXED — a dial outside its domain produced a certified world rather than an error**

Structural arguments were bounds-checked; not one physical dial was. `-jumprate 0` with the default
`-jumpvar` divided by zero in the jump size and wrote a full TSV of `NaN` prices at exit 0.
`-recoveryfloor 3` pinned the recovery damper at 3.0, running asymmetric recovery backwards —
arbitrage STRONGER in a deep drawdown, not weaker — in a world that then PASSED the acceptance gate.
`-haltlimit 1.5` took `log` of a negative and silently disabled the halt. Every dial now states its
domain: shares in 0..1, `-volpersist` and `-haltlimit` below 1, `-depth` and `-duration` positive,
the rest non-negative, and `-jumpvar > 0` requires `-jumprate > 0` because the jump size is their
ratio. `-drift` is deliberately unconstrained. Every value recorded in this repo is admitted,
`-jumpvar 0` and `-haltlimit 0` included.

**FIXED — `miss` in the `-emit` sidecar could not fire on an unmeasurable statistic.** Written as
`ratio > 1.5 || ratio < 0.667`, a `NaN` ratio failed both comparisons and recorded `"miss": false` —
a clean bill of health in the one field a consumer reads to decide whether to trust the file. It is
now the admissible interval negated. Finite rows are unaffected. `EmitSchema` is unchanged: the
shape is the same and `version` separates the two behaviours.

**`-emit` now REFUSES a path holding a non-finite price**, exit 2, nothing written. Every other gate
verdict stays advisory, because an unrealistic world is still a world; a file whose every row reads
`NaN` is not data.

**FIXED — percentiles were biased downward by a contaminated ensemble.** `Ordering[Double]` and
`total_cmp` both rank `NaN` above every number, so an unfiltered sort parked them in the top slots:
one world reported a 6.17% median volatility against a 15.7% baseline. `pctile` now drops non-finite
entries, as `med` already did, and both drop the same set. The reports state how many paths they
excluded rather than summarising the survivors in silence. No gate-passing world contains a
non-finite value, so no measured figure in this file or in `docs/` moves.

**Usage errors exit 2 in BOTH twins.** The Scala side exited 1, the same code as a gate-failure
verdict; the Rust side already used 2. One convention now: 0 clean, 1 a verdict (`-validate` gate
failure, a `-crossasset` miss), 2 CLI misuse — including the new dial-domain rejections and the
`-emit` refusal.

**`-fitness` refuses `-paths`/`-years`** instead of accepting and silently ignoring them. The loss
is only comparable on the frozen 60x80 scoring ensemble the `-noise` weights were frozen from; a
loss measured anywhere else is not comparable to any recorded value.

## v0.22.0 — 2026-08-29

**FIXED — price impact came from the exposure the crowd HELD, not the exposure it TRADED, and that
manufactured a three-month trend no equity market has**

The momentum crowd's pressure was proportional to the LEVEL of its position: a crowd that had been
long for a month and was still long went on pushing the price up every session it stayed long. The
other two crowds already pressed on the CHANGE in position, so the model carried two price-impact
laws and the odd one out was the default. One law now covers every crowd: `crowdImpact * wTrend *
(crowdE - crowdPrev)`.

**FIXED — three fidelity targets were not the statistics the model computes.** Chasing what looked
like a crash-depth cost of the change turned up the real defect: three targets were single named
episodes, or a different threshold, used where `measure` computes a MEDIAN over a distribution.

```
target               shipped    the record, measured the way the model measures    what it was
median depth %         -27.1    -21.4% (1954-2026), -23.7% (century)               the median at a 20%
                                                                                   threshold; the model
                                                                                   uses 15%
bond growth-crash      +20.0    +6.6% — median of +6.6/+22.4/+4.4/+13.3/+0.8       2008 ALONE, the
                                                                                   largest of the five
bond infl-crash        -25.0    -34.7% — the one inflation-regime drawdown         2022, rounded 28%
                                                                                   toward zero
```

Every conclusion these rows supported was the wrong sign. The model was being pushed toward crashes
**deeper** than the record for its own definition. `docs/MarketSimWorlds.md` has said for releases
that the bond's crash rally is understated and not to size a refuge sleeve on it; the model's bond
in fact rallies about 45% MORE than the record's median. And a `refuge` increase made against the
phantom shortfall broke the bond-volatility band on one seed before the measurement caught it —
tuning against a mis-specified anchor makes the model worse while every report says otherwise.

**The check that found it, which is the part worth keeping.** Take the model's own statistic
function, apply it to the control series, and see whether the anchor comes out. It discriminates
rather than re-anchoring everything: `crashes/century` 20.7 sits between the record's 19.2 and 24.9
and was left alone, and `worst crash %` −56.8 is the same 2007-09 episode the control reads at
−54.6%. Two of five survived; three did not.

Both corrected targets are now backed by committed measurements —
`test-data/equity-anchors/episodes-2026-08-29.tsv` and
`test-data/bond-anchors/crash-response-2026-08-29.tsv` — which `EpisodeAnchorSuite`, `BondCrashSuite`
and their Rust twins re-derive the shipped values from, and which also pin the evidence for what the
old anchors were.

**NO FIDELITY ROW GOES BACKWARDS.** Every one of the sixteen, each world measured under its own code
and both scored on the corrected anchors, as |ratio − 1|:

```
target                 0.21.0  0.22.0        target                 0.21.0  0.22.0
equity vol %             0.03    0.00        bond vol % (24y)         0.06    0.06
return per vol           0.02    0.01        bond growth-crash        0.55    0.44
kurtosis                 0.02    0.01        bond infl-crash          0.14    0.12
clustering lag 1         0.08    0.03        equity d5 vs real        0.08    0.06
clustering lag 20        0.10    0.04        equity d10 vs real       0.03    0.01
variance ratio 60d       0.52    0.00        equity d20 vs real       0.91    0.73
crashes/century          0.09    0.07        bond depth vs vol        0.29    0.27
median depth %           0.18    0.04
```

**How the trend defect was found: `variance ratio 60d`, a new fidelity target and gate band.**
Nothing in the target set measured SIGNED serial dependence — the two `clustering` rows are
autocorrelations of |r| — so the crowd's own footprint was ungated for four releases. Measured over
non-overlapping 60-session blocks, where 1.00 is no serial dependence, the 0.21.0 default read 1.52
and every earlier published default 1.72 to 2.22, against a real range of 0.55–1.15.

A per-lag check would not have caught it: the signed autocorrelation is about +0.01 at every lag out
to 60, inside the sampling noise of a 100-year path. They are all the same sign, so they accumulate,
and only a horizon-scale statistic sees the sum.

The target is **1.00**, a theory value and the only row in the table that is not a reading off a
record: the real cross-section sits *below* it (0.74 median over 2001–2026, because modern equity
indices mean-revert mildly at three months) and this model has no mean-reversion channel to reproduce
that with. The target says "do not manufacture a trend"; the band is where the record's own spread
lives.

The band is **0.50–1.15**, the observed range rounded outward to the nearest 0.05, from
`test-data/equity-anchors/persistence-2026-08-29.tsv`: 18 real equity funds over their full histories
and over the depth cross-section's 2001–2026 window, plus the CRSP value-weighted market opening in
1926, 1954 and 1990. `PersistenceAnchorSuite` and `persistence_anchor_tests` re-derive both bounds
from that file, so the band cannot be widened to admit a world without a real market moving first.
It is shared across anchor sets rather than carried per asset because what separates these readings
is the ERA, not the index: QQQ reads 0.720 against SPY's 0.705 over their full histories, while the
same market reads 1.14 over the century and 0.82 since 1990.

**FIDELITY class, not realism.** `-crowdimpact 0.12` is one of the world sweep's own off-worlds —
pressing the reflexive channel hard is what it is for — and a realism band would make it inadmissible
in every report rather than describing it.

**`EmitSchema` 4 → 5.** `world.crowdImpact` is a different quantity: price pressure per unit of
exposure TRADED, one rule for every crowd, where it was per unit HELD under `momentum` and per unit
traded on a 13x larger scale under the other two. A reader reconstructing a `World` from a schema-4
sidecar would otherwise get a different market with no error.

**Recalibrated onto the new mechanism.** `depth` 16.94 → 17.4 puts volatility back on its anchor.
`fundVol` 0.041 → 0.070 is what the freed persistence budget paid for: a warmer fundamental buys time
under water and costs trend, and under the old law the crowd had already spent that budget — it is
what carries `d5` and `d10` to 0.95 and 0.99. `crowdImpact` 0.07 → 0.030, which is not a comparable
number: under the new law the loss is flat across 0.002–0.014 and rises above it, so the value was
chosen to hold the reflexive channel at roughly its historical size (5.2% of the noise term against
6.8%) rather than by the loss. `easing` 0.052 → 0.060 keeps the `-crossasset` ladder graded, at 4 PASS and 1 EDGE across five
seeds — the standard 0.21.0 shipped at; the equity side moved that window four times.

**`jumpVar` 0.10 → 0.17 with `jumpRate` 0.0010 → 0.0050, and the pair is the point.** Raising
`jumpVar` alone cannot reach the kurtosis anchor: at the old rate, 0.12 read 35.2 on one seed of five
against a realism ceiling of 30. The same jump variance arriving as more, smaller jumps raises the
MEDIAN without the extremes running away — the five seeds now read 25.9 to 28.7. **Rarer jumps are
not fatter tails; they are noisier ones**, and one handle moves the median and the extremes in the
same direction where two can separate them. Note that a world sitting ON its kurtosis anchor of 28 is
by construction close to the 30 realism ceiling; that tightness is a property of the band, not of
this world.

**Every `sdRel` re-frozen** from `-noise -paths 200` at the adopted world — the first time all of
them came from one ensemble at one size. 0.21.0 had re-frozen only `kurtSd` at 200 paths and the rest
still carried a 120-path run's readings, so several moved by more than the world change explains.

**The reflexive sweep world needed its own strength.** With one impact law the vol-scaling crowd
reaches 1.2% of the noise term at the default and is effectively inert, so its sweep entry now sets
`crowdImpact = 0.20` — the largest value that stays a market, since 0.30 fails the kurtosis realism
band. Even there it reaches only 2.3% against the momentum crowd's 5.2%: **a crowd selling into
volatility destabilises the market faster than a crowd buying trends, so it cannot be run as hard.**

**Also worth knowing.** `-fundvol` and `-value` are persistence dials and nothing said so before:
`-fundvol 0.10` reads 1.11 and `-value 0.020` reads 1.09, and time under water bought on either is
bought against the null a trailing-window statistic is scored against. The dial-sensitivity table in
`docs/MarketSimWorlds.md` carries a `vr` column now. `-jumpvar 0` still isolates the tail channel
exactly — it consumes no draws — but it no longer reproduces a pre-0.21 world, because price
formation moved. Median-depth and bond crash-response figures quoted in CHANGELOG entries below are
against the pre-0.22.0 anchors and do not compare with the ones above.

## v0.21.0 — 2026-08-27

**FIXED — the numerical guard was authoring the extreme tail, and the check that watched it could
not see that**

The `+/-0.50` guard on a session's log return is documented as protecting arithmetic, and
`clamp rarely binds` graded it against ALL sessions: 0.000% at the shipped world, a comfortable
PASS. Measured against the sessions it actually touches, it bound on **10.9%** of the world's
deep-tail sessions and produced every one of the ten worst. `exp(-0.50) - 1 = -39.35%`, and the
worst sessions piled against that wall rather than tailing off. A consumer reading worst-case
behaviour off an emitted path was reading the guard, not the model.

Two changes, and the first is the one that generalises.

**`clamp shapes no tail`** — a second gate row measuring the guard against sessions past 0.20 in log
terms, where the real record holds about one event per century. Both rows are kept: one says the
guard is not distorting the body, the other that it is not authoring the tail. Cut at 0.10 first and
the statistic read 1.1-1.4% everywhere against a guard that was shaping every worst session — the
shallower threshold buries the signal in ordinary bad days and the band could not fail.

**`-haltlimit` — a trading halt, replacing truncation with market structure.** A guard discards
whatever wanted to happen past it; a halt DEFERS it to the next session, which is what a real market
does. US market-wide breakers close the day at a 20% decline. The unfilled pressure carries, so the
tail arrives as a multi-session cascade rather than one impossible day. Decline-only, because that
is the real asymmetry; advances keep the guard, which is the job it was written for.

**Default 0.25, not the breaker's own 0.20.** A floor must admit the record it is calibrated
against, and the worst real S&P session is -20.5% (1987-10-19) — a day that pre-dates the breaker
system that would exclude it. These worlds span a century, most of it without any market-wide
breaker. `-haltlimit 0.20` gives the strict post-1988 world at a stated price: kurtosis 0.98 -> 0.86,
because at that level the halt starts removing the sessions the kurtosis anchor is made of.

At 0.25 the guard's grip on the tail goes **10.9% -> 0.0%** while the calibration holds: kurtosis
stays at 27.50, and equity volatility, clustering, crash rate and median depth all move in the third
decimal. The halt binds on 0.002% of sessions. `-haltlimit 0` reproduces the pre-halt world bit for
bit — the mechanism consumes no random draws — and every frozen release row carries 0, correctly,
since no earlier release had it.

**Kurtosis spread re-frozen: `kurtSd` 2.65 -> 1.51 (S&P), 2.65 -> 1.23 (Nasdaq).** A re-measurement,
not a correction: truncating the tail at an arbitrary constant was itself a large source of
kurtosis variation across histories, and removing it nearly halves the spread. No other weight moved.

`EmitSchema` 3 -> 4: the sidecar's world block gains `haltLimit`.

**ADDED — `-ddshape`: how a decline is delivered, not how deep it gets**

Median decline duration, recovery duration, time underwater and **worst-day share** — the fraction
of a peak-to-trough log decline delivered by its single worst session — at the 10% and 20%
thresholds, against SPY 1993-2026.

This is a SECOND episode definition and the difference is the point. The model's own crash count is
a 15%-below-peak excursion re-arming at 2%, built for counting; these are
peak-to-trough-to-full-recovery episodes, built for shape. They must not be mixed. The definition
matches the one the consumer measures with, and lives here so a consumer is not maintaining a second
copy free to drift from ours.

NOTHING IN IT IS GATED. The reference is one history — 12 episodes at the 10% threshold, 4 at the
20% — and a band off four episodes could not fail. The ratios are for reading.

What it shows at the shipped world: declines at the 10% threshold take 1.42x as long as SPY's and
deliver 0.61x as much of themselves in their worst session, while at 20% they are 0.34x as long and
0.34x as slow to recover. **Daily kurtosis is not the explanation** — it has sat on its anchor since
this release while the worst-day ratio moved only 0.57 -> 0.61. A decline taking twice as long
dilutes its worst session by construction, so shape here is a duration finding, not a tail one.

Medians are `pctile(.., 0.5)` — the lower of two middle elements on an even count, where NumPy
averages them — so a consumer reproducing the table can land one element away on a duration and be
right. The report says so.

**FIXED — `-crossasset` clears, and the EDGE it clears was hiding a FAIL**

`easing` shipped at 0.046, and `usage` interpolates it while asserting it IS one full real easing
cycle — which makes the value a claim the program makes about itself. Real full cycles: 2007-08 took
the target 5.25 -> 0.125 (5.1 rate points), 2001-03 took 6.50 -> 1.00 (5.5), 1989-92 took
9.81 -> 3.00 (6.8). At 4.6 points the shipped value was below every one of them and the help text was
slightly false. It is now 0.052 — 5.2 points, inside the range and below its median.

The cross-asset ladder ROTATES on this dial, and the admissible window is narrow. Below about 0.050
the `bond depth vs vol` rung at d=5.70 falls through its 0.65 floor; above about 0.056 the d=13.50
rung reaches its 1.35 ceiling. 0.046 sat under the window: at the default seed the cell read 0.66 and
the ladder reported EDGE, but across five seeds it read 0.62-0.66 and reported **FAIL on two of
them**. The standing EDGE was the favourable draw, not the finding.

It was also not resolvable by ensemble size, which is what an EDGE verdict invites you to try. Run
at 400, 800, 1600 and 3200 paths the cell converges to 0.64-0.65 while its sampling spread shrinks
from 0.04 to 0.01 — the value sits ON the floor, so more paths sharpen the failure rather than
clearing it.

At 0.052 the ladder reads PASS on five of six seeds and EDGE on the sixth, with d=5.70 at 0.71 and
d=13.50 at 1.29. Cost: calibration loss 1.375 -> 1.385, `bond depth vs vol` on the acceptance gate
1.23 -> 1.29 (inside its band), and **every equity statistic unchanged**. No `sdRel` moved beyond its
own measurement noise, so the calibration weights are unchanged.

The anchor argument and the ladder argument are independent: the help text was false at 0.046
whether or not `-crossasset` exists.

KNOWN — on two of the six seeds the d=13.50 rung reads EXTRAP rather than being graded, because the
model's bond volatility there (13.9%) sits just under the anchors' 14.12% support ceiling. The
ladder loses a graded cell exactly where the model is most volatile, which is a fragility in the
support, not in the world.

**FIXED — two realism bands were the S&P's shape and called real markets unreal**

`equity vol 8-25%` excluded **17 of the 35 real equity instruments** in `test-data/equity-anchors`:
QQQ at 26.9%, Taiwan, Brazil, semiconductors, energy and most of Europe. `crash rate 8-45/century`
excluded two more. A REALISM band answers "is this a market at all", so a band that rejects markets
people can buy is measuring the wrong thing — the same failure the bond volatility band already
records ("of eight real funds it admitted one, and asserted of the US Aggregate that it is not a
market").

Both are now set from the cross-section: over the clean w1996 window the 35 instruments span
15.2-37.4% volatility and 13.2-49.4 crashes per century, so the bands are 8-40% and 8-55/century,
rounded outward. The FIDELITY bands are what answer "is this THIS market", and they stayed narrow —
14-18% volatility for the S&P, 24-30% for the Nasdaq, from `Anchors.volBand`.

This changes no shipped verdict: the default world reads 16.6% volatility and 23.4 crashes per
century, far inside either band.

**A Nasdaq world now passes the gate.**

    market_sim -anchors nasdaq -depth 10 -drift 0.105 -jumpvar 0.02 -fundvol 0.06

Realism PASS, mechanism PASS, fidelity PASS, on all six seeds tried, with margin rather than on a
band edge (`equity d10 vs real` reads 0.76-0.78 against a 0.70 floor, seed spread +/-0.01). Against
the QQQ anchors: volatility 0.98, return per volatility 1.04, median depth 1.28, worst crash 1.16,
depth rungs 0.88 / 0.77 / 0.71.

KNOWN — it passes with two large fidelity misses the gate does not band: kurtosis 1.98 and
crashes/century 1.78. Those are the vol-to-crash elasticity gap (the model's 1.44 against a real
0.50) showing up at Nasdaq volatility, and they are disclosed in the fidelity table rather than
gated. A world that passes here is admissible for RELATIVE work at Nasdaq-like volatility; it is not
a calibrated Nasdaq. Clustering also sits at 0.378 against its 0.40 ceiling.

**ADDED — `-anchors sp500|nasdaq`: which real index the fidelity targets describe**

Every equity fidelity target was the S&P's, hard-coded, so a world calibrated to any other index
failed the target set for BEING that other index. It could be run but not graded, and `-calibrate`
could not search for one at all. The asset is now a parameter.

Only the equity rows move. The bond targets stay literal — the refuge asset is the same Treasury
whatever the equity index is — and the three depth rungs are already ratios against a relation
evaluated at each world's own volatility and return, so they read 1.00 for any asset by
construction. The realism bands do not move with the anchor either — they ask "is this a market at
all", and a Nasdaq is still a market. (Two of them were separately found to be the S&P's shape and
widened; see the entry above.) The two FIDELITY bands do move with the anchor, because they ask "is
this THIS market".

The Nasdaq set is QQQ measured over its own full history, 1999-03-10 to 2026-08-20: volatility
26.90%, return per volatility 0.38, kurtosis 9.55, clustering 0.293 and 0.249, 25.6 crashes per
century, median depth -22.8%, worst -83.0%.

THAT WINDOW IS A DECISION. Drawdown-episode counts swing 1.7x on the measurement convention alone:
the same QQQ data reads 24.1 per century with the running peak seeded from prior history, 40.1 with
a fresh start on a window opening 2001-08-27 — mid dot-com bear, which resets the peak about 60%
down and manufactures episodes on the recovery — and 25.6 fresh-start from QQQ's own inception. The
model measures each path fresh from its own start, so fresh start is the matching convention, but
only on a window that opens near a high. The equity-anchor fixture already states this rule for
`w1996` and warns against grading a model ensemble on the mid-bear `w2001` block. Control: the same
pipeline on SPY 1993-01-29 reproduces the committed w1993 fixture row exactly.

KNOWN — the Nasdaq set's sampling spreads are the S&P's, carried over. An `sdRel` is model-implied,
so an honest set needs `-noise -anchors nasdaq` run at a Nasdaq-calibrated world, which does not
exist yet. The two fidelity bands are likewise the S&P bands' proportional widths. Neither is
asserted to be measured.

KNOWN — a Nasdaq world does not pass. At QQQ's volatility the model produces roughly 45 crashes per
century against 25.6, because its volatility-to-crash elasticity is 1.44 where the real
cross-section reads about 0.50. The anchor set buys honest measurement of that gap, not a passing
gate. The closest world found, `-depth 11.5 -drift 0.126 -jumpvar 0.02`, reads volatility 0.85 and
return per volatility 1.43 of the Nasdaq anchors with crashes at 1.52 and kurtosis at 1.90.

`-validate` and `-noise` now name the anchor set and its windows, because the same world graded
against a different index is a different verdict.

**FIXED — crash frequency and the shallow median crash, which were one defect**

`crashes/century` read 1.32 and `median depth %` 0.84, and both had stood for releases. They are the
same defect seen twice. Measured against the real record: the model spends HALF the time below 15%
that SPY does (d15 0.115 against 0.240) while crossing 15% 40% MORE often, so each excursion lasts a
third as long — 0.395 years against 1.148. Its deep drawdowns recover far too fast. The median
fall-to-rise ratio reads 1.02 here against 1.44 for SPY and 1.28 for QQQ.

The diagnosis that mattered came from a random-walk reference: under the model's own episode
definition a pure random walk produces 35.3 crashes/century at SPY's drift and volatility and 48.8
at QQQ's, where both real series produce 24.1. Real markets are far quieter than chance and this
model was not — it sat at 0.92 of the random-walk rate. That is the same asymmetry the 0.21.0 depth
relation already encodes as a grading rule; the model had the rule without the mechanism.

`recoveryDrag` is the mechanism. Value arbitrage is WEAKER, not stronger, when the market is far
below its own peak — the capital that closes a gap is most depleted exactly when the gap is largest.
It is one-sided, touching the pull only while it points up and only past a 10% drawdown, so declines
are unaffected and recoveries grind. `recoveryFloor` is the residual arbitrage that never vanishes;
unbounded, the pull falls to a seventeenth of strength at a 30% drawdown, which is capital switched
off rather than depleted, and the deepest drawdowns run away.

Against their anchors: crashes/century 1.32 -> 1.13, median depth 0.84 -> 0.95, bond growth-crash
0.40 -> 0.53, kurtosis 1.00 -> 0.99, d10 0.96 -> 1.03. The decisive reading is `-noise`: the real
crash-rate and median-depth anchors sat at the 4th and 6th percentiles of the model-implied spread
and now sit at the 33rd and 30th. Calibration loss falls 1.515 -> 1.292 as a median over four seeds,
scored multi-seed because single-seed refinement has produced a false optimum here before.

The cost is the deep rung: `equity d20 vs real` 1.38 -> 1.78, and `worst crash %` 1.54 -> 1.61.
Slowing the climb out of a deep hole is more time deep; that is the mechanism working, not a side
effect of it. Rules keyed to a deep distance from peak inherit it. `bond infl-crash` also drifts
1.40 -> 1.61 through the stress coupling — both it and d20 are the two least measurable targets in
the set, with sampling spreads of 2.78 and 1.56 against a median 0.16.

FIVE MECHANISMS WERE TRIED AND REJECTED FIRST, each for a measured reason, and all are recorded so
none is re-attempted: promoting the frozen `SigmaN` (raises crashes faster than volatility, the same
spiral coupling as `depth`); `fundVol` (flat at the shipped operating point); a value pull convex in
the MISPRICING (cuts crash count but drains d5, d10 and kurtosis with it, because a market can sit
10% under fair while 3% under its peak); dip-buying flow keyed to drawdown depth (cuts depth, not
count); and reverting the fundamental to a trend line — the "slow valuation cycle" this miss had been
attributed to for four releases, which turns out to be inert.

**CHANGED — `valuePull` 0.017 -> 0.045, and its search range 0.010-0.035 -> 0.010-0.070**

With the drag, the base pull governs SHALLOW water only and its useful range moved up. The two are
one pair: turn the drag off at the shipped pull and `d10` collapses to 0.76; weaken the pull instead
and it runs to 1.53. The old ceiling would have excluded the shipped value, which is the `fundVol`
failure mode — a search that cannot reach the answer.

**CHANGED — `equity d20 vs real`'s calibration weight, from a re-measured sampling spread**

Its `sdRel` moves 0.99 -> 1.56, dropping its weight to 0.06. Like kurtosis's move earlier in this
release this is a re-measurement rather than a correction: slowing recovery from deep drawdowns makes
time spent deep swing much harder between histories (p5 0.19, p95 4.35 over 25 years). No other
target's `sdRel` moved beyond its own noise.

**ADDED — `-recoverydrag X` and `-recoveryfloor X`, both searchable**

`-recoverydrag 0 -recoveryfloor 1.0 -value 0.017` reproduces 0.20.0's statistics. Both are in
`-calibrate`'s ranges from the release they arrive in.

**FIXED — daily kurtosis, a recorded scope exclusion since 0.17.0, via a second tail channel**

`kurtosis` read 0.45 of its CRSP-century anchor and was parked as needing a slow valuation cycle.
The sharper reason on record was that kurtosis and clustering could not both be right: driving
`stress` to 7.5 reached kurtosis 26.4 against a real 28 and pushed clustering to 1.67, outside its
realism band. That was true of `stress`, which was the only tail channel this model had. It was
never a statement about tails in general, and the same note said so.

`jumpVar` is a second channel. A share of the equity flow's variance moves out of the diffusion and
into a compensated jump, so total flow variance is unchanged and `equity vol %` does not move. The
model never needed more crash magnitude — crashes and worst-crash depth both run ABOVE their
anchors — it needed the magnitude it already had arriving in fewer, more violent sessions. The jump
is a flow rather than a return, so it passes through `Market.step` like any other shock and the
stress, liquidity and crowd machinery all see it; intensity scales with the volatility state, so
extreme sessions cluster inside a crisis instead of scattering.

The trade-off it was supposed to face did not appear. Against their anchors: kurtosis 0.45 -> 1.00,
clustering 1.11 -> 1.03 and 1.15 -> 1.05, crashes/century 1.36 -> 1.32, equity vol 1.03 -> 1.02,
return per vol 0.98 -> 0.99. Calibration loss 1.947 -> 1.575 with no other parameter touched. The
decisive reading is `-noise`: the real kurtosis anchor sat at the 97th percentile of the
model-implied spread of 72-year histories and now sits at the 57th, so the anchor can no longer
distinguish this model from the record it came from.

Two shape constants are fixed rather than dialled, and both for reasons that bind. A Student-t with
four or fewer degrees of freedom has an infinite fourth moment, so a kurtosis target fitted against
one is not a calibration — `JumpNu` is 5. And intensity scales as `m^gamma` in the volatility state,
whose expectation is `exp(volNorm*(gamma^2/2 - gamma))`, exactly 1 at `gamma = 2` and at no other
positive value; anywhere else `jumpRate` would not mean the unconditional rate it claims to be.

`jumpVar` is set by the realism band, not by the target. At 0.10 the ratio averages 0.87 over eight
replicates with a 2 sd spread of 0.16, which keeps every seed inside `kurtosis 4-30`. Tuning the
mean onto 28.0 would put some seeds through the ceiling, and widening a band to admit your own model
is not a fix.

**CHANGED — `kurtosis`'s calibration weight, from a re-measured sampling spread**

Its `sdRel` moves 0.14 -> 1.51, dropping its weight from 0.71 to 0.07. This is not a correction of a
mis-measurement: the channel makes single-history kurtosis as variable as it really is, so one
72-year window now reads 9.2 at the 5th percentile and 95 at the 95th, exactly as a real window
either contains its 1987 or does not — SPY 1993-2026 reads 14.4 where the CRSP century reads 28.
Weighting by measurability therefore has to drop it. What pins `jumpVar` instead is clustering, at a
combined weight of 3.1 and a tenth of the sampling spread: turning the channel off moves clustering
to 1.11 and 1.15, which the loss sees clearly. No other target's `sdRel` moved beyond its own
measurement noise.

**ADDED — `marketSim`/`market_sim`: `-jumpvar X` and `-jumprate X`**

`-jumpvar 0` disables the channel and reproduces 0.20.0's statistics bit for bit: the jump draws
come from their own RNG stream, so nothing else in a path shifts. Both are in `-calibrate`'s ranges
from the release they arrive in — `fundVol` sat outside them for four releases and that is exactly
why its defect survived four releases of one-knob-at-a-time sweeps.

**CHANGED — `-emit` sidecar schema 2 -> 3**

The `world` block carries `jumpVar` and `jumpRate`. A schema-2 reader reconstructing a `World` from
a schema-3 sidecar would silently get one with no tail channel.

**CHANGED — the equity depth rungs are graded against a real relation, not against SPY's levels**

The three depth targets were SPY's time-under-water shares over 1993-2026 — 0.447 / 0.315 / 0.169 —
and they contradicted the two rows above them in the same table. SPY produced those shares at 18.6%
volatility and 0.554 return per unit volatility, while `equity vol %` and `return per vol` ask this
model to run at 16.0 and 0.69. Thirty-five real equity funds at that operating point spend
1.11x / 1.33x / 1.64x less time under water than SPY's levels demanded. The target set was asking
for a market calmer than SPY, better-returning than SPY, and yet under water as long as SPY, which
no real fund is; the only way to satisfy it was a market too deep for its own volatility.

Each rung is now a ratio against what a real equity fund of the SAME volatility and return spends
below its peak, targeted at 1.00 — the form `bond depth vs vol` already used. The relation is the
random walk's own closed form for time under water, `exp(-2*rv*ln(1/(1-d))/vol)`, times a
correction fitted linear in volatility across the 35 instruments in `test-data/equity-anchors`. The
closed form carries the return dependence because the model runs at a return per unit volatility
near 0.8 while the anchor funds span 0.20-0.53, and a fitted coefficient extrapolated that far is
arithmetic; a closed form is not.

The correction says real markets make new highs sooner than chance, and increasingly so the calmer
they are. All three rungs independently reach 1.00 at the top of the real volatility range: the most
volatile equity markets spend random-walk time under water, and one at 14% volatility spends about
half of it. `EquityAnchorSuite` and `equity_anchor_tests` re-derive every constant from the fixture,
so a re-measurement moves them or fails the build.

Two rungs are gated, at bands admitting every real instrument in both windows — `equity d5 vs real
0.75-1.30` and `equity d10 vs real 0.70-1.55`. The 20% rung is a fit target and a reported number
but carries no band: its relation does not transport (R^2 0.25-0.41 to the independent window
against 0.66-0.73 for the other two) and an honest band there would span 0.35-2.60, which cannot
fail. A check that reads as verification while testing nothing is worse than no check.

The rungs' weights were re-measured by `-noise` at the adopted defaults, because a ratio compounds
the depth share's own sampling error with the volatility and return sampling in its denominator:
0.13 / 0.25 / 0.99 against the absolute rungs' 0.22 / 0.34 / 0.55. The deep rung's 0.99 holds its
weight near 0.10, which is the measurement saying that one 25-year record barely pins its ratio.

**ADDED — `marketSim`/`market_sim`: `-fundvol X` exposes the fundamental's volatility**

`fundVol` was the one `World` field with neither a CLI flag nor a `-calibrate` range, so no sweep
and no search could reach it. It is the second axis of the depth profile: raising it 0.06 to 0.24
moves time spent more than 10% below the running peak from 0.225 to 0.472 while measured volatility
stays near 16%. The value channel passes only a few percent of any fundamental move into a single
session, so fundamental variance accumulates into drawdown depth without showing up in daily return
scale — which is why `drift` had been recorded as the only lever on the depth profile at constant
volatility. It is now searched as well as flagged; against SPY's absolute levels a search free to
raise it would have closed them by making the fundamental hotter still.

**CHANGED — defaults recalibrated against the corrected targets**

`fundVol` 0.13 → 0.041 is the substantive move; `depth` 16.1 → 16.94, `drift` 0.123 → 0.113,
`volOfVol` 0.014 → 0.027, `valuePull` 0.0145 → 0.017, `stress` 5.6 → 5.37, `trendShare` 0.07 →
0.055 and `discount` 5.0 → 5.73 follow it. `crowdImpact`, `easing`, `refuge`, `inflSize`, `margin`
and every identity parameter are unchanged.

Measured over six seeds x 60 paths x 100 years, ratios against each target's anchor:

| | 0.20.0 | 0.21.0 |
|---|---|---|
| equity d5 vs real | 1.19 | **0.99** |
| equity d10 vs real | 1.55 | **1.00** |
| equity d20 vs real | 2.98 | **1.57** |
| equity vol % | 1.02 | 1.03 |
| return per vol | 1.09 | 1.00 |
| kurtosis | 0.42 | 0.47 |
| crashes/century | 1.42 | 1.40 |
| worst crash % | 1.51 | 1.50 |
| median depth % | 0.97 | 0.85 |
| clustering lag 1 | 1.06 | 1.10 |

The acceptance gate goes from failing `equity d10 vs real` to **no failures on any seed**.

Three of the search's proposals were declined by hand, for reasons the loss cannot see. It pushed
`crowdImpact` to its 0.01 range floor, where `meanCrowdFlow` reads 0.9% of the noise term — the
reflexive channel switched off, which is the defect that diagnostic exists to catch. Pinned back at
0.07 it reads 6.7%, and the pin also bought volatility (16.03 against 15.38) and crash depth. It
raised `refuge` to 0.159, taking bond volatility to 1.12x duration and outside its band; at the
unchanged 0.11 it reads 1.03 and the equity side does not move at all. It cut `easing` to 0.037,
which is not a tuning question: the help text interpolates that field and asserts it IS one full
real easing cycle, and real cycles run about 5 rate points. At 0.037 the help text states something
false, so the value is anchored the way `duration` is.

And it cut `inflSize` 0.10 → 0.084, which was reverted for the **second** time and the same reason:
0.20.0's search proposed the same cut and it was put back then because it breaks the d=5.70 rung of
the `-crossasset` bond ladder, which no version of the loss can see. Measured: 0.084 puts that rung
over its floor on one seed of four, 0.10 on three of four. The cost falls on `worst crash %` and
`bond infl-crash`, a documented horizon artifact and the least measurable row in the set
respectively. A parameter the search keeps proposing to cut, and that keeps having to be put back,
is a candidate for the identity list; it has not been promoted because unlike `duration` it names
no single published number.

Candidates are scored on the median of three seeds. A single-seed refinement here found a 1.687
that was a 2.15 median over five — depth-rung agreement is cheap to overfit, because the relation's
denominator moves with the sample.

**KNOWN — the calibration loss cannot see the `-crossasset` ladder**

`fitness` scores a single `WorldStats`; the ladder re-simulates at other durations. So the only
bond-depth reading a search can see is the one at the shipped duration — where it reads 1.24, in
band — and every off-duration rung is free to be spent. This release's search duly proposed an
`inflSize` cut that pushed `bond depth vs vol` at d=5.70 from its band floor to 0.55-0.62, the same
cut 0.20.0's search proposed and that was reverted then for the same reason. Reverted again; the
rung is back on its floor, where it has sat since 0.19.2, and the ladder verdict flips between
`PASS`, `EDGE` and `FAIL` on the seed. **Run `-crossasset` after any recalibration.**

The residual is not tuned away. Every dial that lifts d=5.70 further also pushes d=13.50 toward its
1.35 ceiling — the ladder is rotated rather than shifted, so buying margin on one rung spends the
other. This release does grade one more cell than 0.20.0, because the new world's bond volatility at
d=13.50 falls inside the anchor funds' support.

**KNOWN — time under water and crash depth cannot both be right**

Every world that puts the depth rungs near 1.00 lands `median depth %` at 0.78-0.81 of its -27.1
anchor; the world this replaces held 0.97 there only while its 10% rung sat at 1.6. Measured across
the global search's winner, the local optimum and six hand variants including `stress` at its range
ceiling — nothing separates them, because cooling the fundamental makes drawdowns shorter AND
shallower and no present lever deepens a crash without re-lengthening it. Read median crash depth
as a level this model now understates; ranking and timing conclusions are unaffected. Closing it
needs a channel that deepens crashes without adding low-frequency variance.

**ADDED — `marketSim`/`market_sim`: `-emitall` batches survive past 1000 paths, and can be split
across invocations**

A consumer generating a null distribution writes thousands of paths, and paid a process start,
a report ensemble and a 200-path gate ensemble for each one when it ran the simulator per path.
`-emitall` already amortised all three — one invocation writes every path of the run — but two
things stood between it and an ensemble of thousands.

- The index was zero-padded to a fixed three digits, so a batch crossing 1000 wrote `f-999.tsv`
  beside `f-1000.tsv` and lost the path-order sort the padding exists to give. The width now comes
  from the highest index the batch writes, floored at 3: every ensemble of 1000 or fewer keeps the
  names it has always had, and a larger one widens uniformly.
- `-emitfrom K` writes indices `K..K+paths-1` instead of `0..paths-1`, so one batch can be split
  across invocations — for a resume, or across machines — without repeating a path or an index.
  Path k is a function of (world, years, seed, k) alone, so a chunk is byte-identical to the same
  indices of the whole run: verified TSV and sidecar. Used without `-emitall` it is refused rather
  than ignored, because silently writing `0..paths-1` under it is how every chunk of a job ends up
  holding path 0.

Two properties of a chunked batch, both deliberate. The report and the gate stay measured on
`0..paths` — the verdict describes the WORLD, not the chunk — so at the default `-emitgate` every
chunk's sidecar carries the same verdict; under `-emitgate 0`, which asks to be judged by the run's
own sample, each chunk is judged by its own and they will differ. And the padding follows the
highest index of THIS invocation, so chunks either side of 1000 differ in width: sort numerically,
or emit the batch in one invocation.

What this does not change is the cost of writing a path: at 33 years it is ~45 ms, nearly all of it
formatting the eight columns, and it is per path rather than per invocation. `-emitall` is worth
roughly 5x against a per-path invocation loop (~47 ms/path against ~245 ms), and a consumer
generating 16,000 paths across parallel invocations measured 12 minutes end to end — the same
45 ms/path. A faster emit formatter is the only thing that moves the remainder, and it is a
byte-parity risk of the `mul_add` class.

**ADDED — `marketSim`/`market_sim`: `-fundvol X` exposes the fundamental's volatility**

`fundVol` was the one `World` field with neither a CLI flag nor a `-calibrate` range, so no sweep
and no search could reach it. It is the second axis of the depth profile: raising it 0.06 to 0.24
moves time spent more than 10% below the running peak from 0.225 to 0.472 while measured
volatility stays near 16%. The value channel passes only a few percent of any fundamental move
into a single session, so fundamental variance accumulates into drawdown depth without showing up
in daily return scale — which is why `drift` had been recorded as the only lever on the depth
profile at constant volatility.

The default is unchanged and the shipped world is bit-identical; this adds reach, not a new
calibration. `-calibrate` still does not search it: with the depth-rung targets stated as SPY's
levels, a search free to raise `fundVol` would close them by making the fundamental hotter still.

**CHANGED — `-calibrate` no longer searches `duration`, and cannot be made to again**

`duration` is an identity parameter: it says which asset is being simulated, not how a market
behaves, and its value is a real fund's published number. A duration chosen to reduce loss
describes no bond anyone can buy. Worse, `-crossasset` grades the two bond relations by MOVING
duration across the values real funds have — so a fitted duration would have that grader scoring
the search's own choice against bands the same search was free to accommodate.

The rule is now enforced rather than remembered: `IdentityParams`/`IDENTITY_PARAMS` names the
class, the ranges are a named table beside it, and a contract test in each twin fails if one
appears in the other. The 0.20.0 re-search proposed `duration = 11.1` and was refused by hand;
that refusal is what this makes structural.

`-duration` on the command line is unaffected, and `-crossasset` still walks the ladder. Only the
random search is narrowed, from thirteen parameters to twelve. A `-calibrate` run at a given seed
now explores different worlds, because each sample draws one fewer number — the same
already-documented reason a recorded "best world" from an older release does not reproduce.

**ADDED — the equity cross-index anchors are checked in**

`test-data/equity-anchors/yahoo-2026-08-24.tsv` carries per-instrument volatility and depth-rung
measurements for the future `-crossasset` equity leg: 88 rows over four window blocks, from daily
total-return series. It is a MEASUREMENT fixture only — no constant in either twin is fitted from
it yet, so nothing re-derives it and `FixtureGuardSuite` asserts trackedness rather than agreement.

The methodology is validated by reproduction rather than asserted: the `w1993` row is SPY over the
committed anchor window and reads the three depth fit targets (0.447 / 0.315 / 0.169) and the 18.6%
volatility exactly, from uni's own definitions.

The rows say something the single-index anchors cannot: depth is not a function of volatility
alone. Return per unit of volatility carries what volatility does not — the same quantity that
sets the model's own depth profile. On the band-fit block,
`d10 = 0.1618 + 0.02156 x annVol - 0.4149 x (annRet/annVol)`, R2 0.67, fitted on all 35 rows
because the internationals span the rv range that identifies its coefficient (a US-only refit
flips the sign — collinearity, not information).

The peak seed is part of the measurement, and the fixture measures its own bias rather than
footnoting it. `depthShares` seeds the running peak at the first session, which truncates a
drawdown inherited from before a window that opens mid-bear — and the 2001 window does. The
`w2001w` block re-measures the same instruments with the peak seeded from full prior history:
fitted on the truncated block, the 1996 window reads back at R2 0.47 with median ratio 1.08;
fitted on `w2001w`, R2 0.66 and median 0.96. Bands come from `w2001w`; the truncated block stays
as the measured warning. One more constraint for whoever fits: an equity rung needs TWO identity
parameters set from the rung's own measurements (`depth` for its volatility, `drift` for its
return), where the bond ladder moves one.

## v0.20.0 — 2026-08-26

**CHANGED — the default world is recalibrated under the measured-precision objective; every
published number moves**

Two 2000-sample searches under the reweighted loss, five-seed verification, and one repair found
by `-crossasset`. Ten parameters move; `duration` is pinned by principle (it is a MEASURED identity
parameter, a real fund's number — the search wanted 11.1 and was refused), and `inflSize` and
`margin` end where they started: the search's `inflSize` cut broke the duration ladder's 5.7-year
depth rung and was reverted, and its `margin` cut bought 0.002 of loss while weakening the
joint-stress mechanism by 78% — a freebie the objective cannot see, declined on judgment.

```
              old      new                     old      new
trendShare    0.06     0.07      volOfVol     0.011    0.014
depth         16.6     16.1      valuePull    0.013    0.0145
stress        5.1      5.6       easing       0.045    0.046
drift         0.117    0.123     refuge       0.08     0.11
crowdImpact   0.088    0.07      discount     3.35     5.0
```

What it buys and what it pays, at 200 paths x 100 years (the `-releases` measurement):

```
                     0.19.2   0.20.0
  equity vol %         0.90     1.03    <- ON the anchor; the miss 2a diagnosed, closed
  return per vol       1.17     1.07
  median depth %       1.03     0.98
  bond growth-crash    0.42     0.47
  crashes/century      1.32     1.43    <- the stated price
  clustering lag 1     1.06     1.08
  worst crash %        1.44     1.52    <- horizon artifact; grows with vol, judgment already 0.5
  bond infl-crash      0.96     1.18
```

The crash-rate ratio needs its confound stated: at MATCHED volatility the old world already read
~1.50 (`-crossasset`'s equity section) — the 1.32 was partly the crash bias hiding inside a
volatility 10% below its anchor. The new world displays the same mechanism honestly. For a
consumer building no-edge nulls from emitted paths this is the correct direction twice over: the
old vol miss made null bands ~10% too NARROW, the one direction that can flatter a record into a
promotion; the residual crash excess only raises the null bar, which hides skill and never
manufactures it.

**The equal-weight aggregate reads WORSE (2.87 -> 3.10), and that is expected.** `-releases`'
`AGGREGATE |ratio-1|` row weighs every target as equally measurable — the assumption the
reweighting removed. Under the measured-precision loss the new world wins on 7 of 8 verification
seeds (the eighth is a small-ensemble gate flip at `-fitness`'s 60x80 configuration; at the
canonical 200x100 all three gate classes PASS on every seed tried). Read the aggregate row as the
old objective's opinion, kept visible on purpose.

`stress` moves UP for the first time since the guard against it was written. That guard existed
because the objective was blind to the clustering regression; the reweighted objective prices
clustering at 2.2x and still prefers 5.6 — the trade is now bought with open eyes, and clustering
1.08 (lag 20: 1.12) is the recorded price.

The 0.19.2 row in `-releases` is frozen as a full literal (`v0_19_2`), and the historical worlds
chain from it rather than from the live default — derived from the default, every field a past
release shipped unchanged would have silently taken the new value.

**ADDED — `marketSim`/`market_sim`: `-crossasset` grades one mechanism across the bond duration
ladder**

Every fidelity target but two is a level calibrated to a single fund, so agreement with it says
nothing about whether the mechanism generalises. The exceptions are `bond vol x duration` and
`bond depth vs vol`, whose bands were fitted across five real Treasury funds. `-crossasset` runs
both at duration 1.80, 5.70, 13.50 and 25.00 with every other parameter frozen: one identity
parameter moves, and only to durations real funds have — 0 fitted, 1 measured.

A cell outside the range its band was fitted across reads `EXTRAP` and is excluded from the
verdict, because a line evaluated past its data can neither pass nor fail honestly. Exit is
non-zero on an in-support miss, when a relation graded zero cells (`INCONCLUSIVE` — "the test did
not run" must not print as the test passing), or when any cell is `EDGE`.

A cell within one estimated sampling sd of a band edge — on either side — reads `EDGE` (marked
`~` in the table): the verdict cannot resolve it at that ensemble size, and a hard PASS or FAIL
there would be a seed draw wearing a verdict's clothes. The sd is estimated in-run from
quarter-ensemble spread, costing four extra measurements and no extra simulation. The case that
forced this: the d=5.70 depth cell reads 0.64-0.65 against a 0.65 floor across seeds at 200 paths
— under the 0.19.2 AND 0.20.0 defaults alike — flipping PASS/FAIL on seed alone. The model
genuinely sits at the band floor there: real funds of comparable volatility read 0.98-1.06, so the
mid-duration synthetic bond recovers from drawdowns faster than any real fund of its volatility.
Recorded as a known miss; no nearby parameter moves the cell more than +-0.02.

At the adopted 0.20.0 defaults (200 paths x 100 years): `bond vol x duration` holds at 1.00-1.02
across the three in-support rungs; `bond depth vs vol` reads 0.65~ (EDGE) at d=5.70 and 1.24 at
d=13.50; verdict EDGE.

`n/a` is a third state, and a finding about the relation rather than the ladder: the depth line
predicts non-positive time-under-water below 1.98% volatility, so its usable range is narrower than
the 1.44–14.12% range it was fitted across. Real funds there read `d10 = 0.000`, and 0/0 is not
agreement.

Scope, printed in the report itself: the bands came from Treasury funds and the ladder walks
Treasury durations, so this is a consistency check. It cannot detect a mechanism wrong in a way
every Treasury shares — that needs an asset class the bands did not come from.

**ADDED — `-crossasset` re-reads every equity target with volatility on its anchor, and four grades
get worse**

`depth` moves volatility and drawdown together, so a drawdown statistic graded while the model sits
10% below its own volatility anchor mixes two errors and reports one. The equity section solves
`depth` so volatility lands on the anchor — 1 identity parameter, set from 1 measured statistic,
nothing else touched — and re-reads the rest (40 paths × 100 years):

```
  statistic                default  at anchor      real  ratio def  ratio anc
  crashes/century            27.95      31.10     20.70       1.35       1.50
  equity >5% below pk         0.49       0.52      0.45       1.09       1.17
  equity >10% below pk        0.32       0.36      0.32       1.03       1.14
  equity >20% below pk        0.14       0.16      0.17       0.83       0.97
  return per vol              0.80       0.72      0.69       1.16       1.04
```

The recorded "crashes arrive 1.32x too often" was partly an artifact of the model running below the
real volatility; on the anchor it is 1.50. The shallow-drawdown bias is likewise larger than its
default grade, the deep rung is nearly exact rather than 17% short, and `return per vol` is better
than it looked. None of these are new defects — they are the same ones, read without the volatility
miss folded in.

Diagnostic: it does not affect the exit code, because the equity leg has no cross-index bands yet.
And it does not fix the anchors coming from different windows (`equity vol %` S&P 1954-2026, the
depth rungs SPY 1993-2026, `return per vol` CRSP 1954-2026) — a ratio there is conditional on
hitting the volatility anchor, not window-matched. Both limits print in the report.

**ADDED — `-noise`: what one history can pin down, per fidelity target**

Every fidelity target is a point read from one historical record, graded as if exact. `-noise` asks
the model what spread of readings independent histories of each anchor's OWN length would produce
(72y for the S&P/CRSP rows, the century for clustering, 33y for the SPY depth rungs, 24y for the
bond), where the real record falls in that spread, and — in a second section — the seed-to-seed
noise of the scoring ensemble itself. Model-implied, and the report says so: where the model is
known biased the spread is biased with it; there is no other estimate, the record is one draw.

What it measures at the adopted 0.20.0 defaults (200 paths; the values frozen into `wgt` carry
this measurement):

- **`bond infl-crash` is close to unmeasurable from its own anchor.** One 24-year history reads
  p5-p95 of −194 to +16 around the −25 target (sd/real 2.89), and only 95 of 200 histories produce
  a reading at all — yet it carried the largest weight in the loss. Fixed by the reweighting below.
- **The `worst crash %` miss is mostly a horizon artifact.** Graded at 100 years it reads 1.52x
  real; at its anchor's own 72 years the model's median is −61.3 against the real −56.8, with the
  record at the 64th percentile of model histories. The fitness ratio folds a max-order-statistic
  horizon mismatch into a number that reads as a defect.
- **The crash-rate excess is genuine, not sampling.** Only 1% of model 72-year histories read at or
  below the record's 20.7/century. Kurtosis likewise (real at the 98th percentile — the model
  cannot reach 28, the recorded scope exclusion).
- **The depth-rung anchors are consistent with the model** at their own 33-year horizon (record at
  the 34th/55th/72nd percentile) — the ensemble-mean bias 2a shows is real but small against what
  one 33-year history can pin down.
- **`bond growth-crash`'s anchor is itself one draw of a wide spread**: 13% of model 24-year
  histories read at or above the +20 target, so the 0.47 ratio overstates how certainly the model
  is wrong there.

The seed-noise section licenses the other reports' flags: at 200 paths x 100 years most targets'
ensemble ratios carry 2 sd of 0.01-0.05, so `-crossasset`'s equity moves of 0.08-0.15 are real —
while `worst crash %` and `bond infl-crash` (2 sd 0.1-0.2) can swing a `-releases` row by a tenth
on seed alone.

**CHANGED — the calibration loss weights are judgment × measured precision**

The old weights graded every target as equally measurable: `median depth %` (single-history sd/real
0.15) and `bond growth-crash` (0.39) carried the same 1.0, and the least measurable target in the
set carried the largest weight. Each weight is now `wgt(judgment, sdRel) = judgment × (0.20 /
sdRel)`, where `sdRel` is the single-history sd over the anchor measured by `-noise` at the
anchor's own horizon (2026-08-25, 200 paths, at the adopted defaults) and **frozen as a literal**,
exactly as the anchors are — computed live, a candidate world under `-calibrate` that widened its
own spread would down-weight its own misses.

`judgment` keeps carrying what a number cannot — redundancy, scope, importance — and every judgment
is unchanged except one: `worst crash %` drops 1.0 → 0.5, because `-noise` showed its ratio is
mostly a horizon artifact, and weighting it fully would push `-calibrate` to close an artifact.
`bond infl-crash`'s judgment *stays* at 1.5 (inflation-crash behaviour is why the refuge exists);
the measured precision crushes its weight to 0.13 on its own.

The largest moves, old → new: `clustering lag 1` 1.0 → 2.22, `equity vol %` 1.0 → 2.0 (the
best-pinned targets in the set), `bond infl-crash` 1.5 → 0.10, `equity >20% below pk` 0.5 → 0.18,
`bond vol` 1.0 → 0.39. The 0.20 reference keeps the weight sum near the old objective's (12.2 vs
12.5), so the 0.5-per-failed-gate penalty keeps its established bite. (`-fitness` measures at its
own fixed 60 paths x 80 years; quote its losses with that provenance, not the invocation's.)

The defaults were then re-searched under this objective — the recalibration entry above.

**CHANGED — the fidelity gate refuses, and discloses, bands its anchors cannot grade**

The two anchor-fitted fidelity bands — `bond depth vs its vol` and `bond vol x duration` — printed
FAIL in any world their anchors cannot reach: a 1.8-year-duration world made the depth relation
undefined (NaN failed the band), and a duration past the funds' 1.80–14.89-year span was graded
against an extrapolated line. Meanwhile `-crossasset` refused both cases as `n/a`/`EXTRAP` — the
same statistic, opposite verdicts on two surfaces of one binary.

Both graders now share the refusal. `-validate` prints such a band as `n/a` with the reason, in
place, plus a `no anchor:` summary; the sidecar's `gate` block gains `fidelityUnanchored` so an
emitted path cannot show fidelity PASS while a level was never graded at all. Unanchored bands do
not fail the gate, count toward the fitness penalty, or block admission: "no anchor to compare
against" and "the level is wrong" are different findings, and only one is about the model. The
default world grades both bands, so its output is unchanged.

**ADDED — the bond anchors are checked in, and both twins re-derive the coefficients from them**

`0.0397` and `−0.0785` were fitted numbers that nothing in the repo could reproduce: the
coefficients were written down and the eight-fund measurement they came from lived in a prose
table. `test-data/bond-anchors/ishares-2026-08-22.tsv` now carries the rows, and `BondAnchorSuite`
and `bond_anchor_tests` re-fit them and assert the result rounds to the constants each twin carries.
A re-measurement that moves a line now fails the build instead of silently disagreeing with code
still holding the old one. Both read the same file; neither needs the other language.

Two claims that previously existed only as prose are now assertions: the `vol = -0.07 + 0.937 x
duration` line whose near-zero intercept is why `SigmaNBond` scales with duration at all, and the
`±0.35` band's scope — it admits the Aggregate (1.06) and investment grade (0.71) and excludes high
yield (0.50), which is a decision about what this model has no channel for, not a tolerance.

Both bands are now single constants (`BondD10Band`, `BondVolPerYearBand`) shared by the acceptance
gate and `-crossasset`, which had been carrying their own copies of the same four numbers.

The fixture directory does not match `.gitignore`'s `test-data/*-parity/` negation and is tracked
by a rule of its own — the residual that file documents. `FixtureGuardSuite` now names it, since a
fixture present locally and ignored everywhere else passes every test for whoever generated it.

## v0.19.3 — 2026-08-25

**ADDED — `marketSim`/`market_sim`: the simulator names its own release, and so does every emitted
path**

A consumer holding an emitted path had no way to tell which simulator wrote it, and the default
world moved at 0.19.1 and again at 0.19.2. A stale `market_sim` on `PATH`, or a script pinned by an
old `//> using dep`, produced plausible files that were silently incomparable with current ones.

- `-version` prints the version alone on stdout and exits 0, so a caller can gate on it without
  parsing: `[ "$(market_sim -version)" = "$want" ] || exit 1`.
- The `-emit` sidecar gains `"version"`, beside `"generator"`. Provenance travels with the file; a
  check made at generation time does not.
- Both twins read the version from the build — `env!("CARGO_PKG_VERSION")` and
  `uni.BuildInfo.version` — so neither can report a version it was not built from.

The sidecar's `"schema"` goes `1` → `2`, which makes the absence of `"version"` itself a version.
`schema` says whether a reader can parse the file; `version` says which release's world it
describes. For the exact parameters the `world` block is still authoritative — it also catches a run
made with overridden flags, which no version string can.

`cargo install` writes one `market_sim` per `--root`, so a consumer pinned to a release should
install into a versioned root and invoke the absolute path rather than resolve the name on `PATH`.

**CHANGED — `jsrc/marketSim.sc` is now a launcher; the model's one Scala copy lives in the jar**

The script no longer contains the model: it dispatches into `uni.apps.MarketSim` from the `uni`
version its `//> using dep` pins. While the model also existed as a loose script, an edited copy
produced sidecars stamping a version its code was not built from; with one copy, the stamp and the
code come from the same artifact. `ScriptTwinSuite` now guards the launcher (it must dispatch, and
must stay small) instead of byte-comparing two copies.

Consequences: read or modify the model in `src/main/scala/apps/MarketSim.scala`; the script runs
the last *published* `uni`, so during development `sbt publishLocal` is what moves it forward. The
Rust twin is unchanged — `examples/market_sim.rs` was already the crate's single copy.

The sidecar's shape is under test on both sides: its top-level keys are declared next to the schema
constant (`EmitSidecarKeys`/`EMIT_SIDECAR_KEYS`), and a key added, removed or renamed fails the
build beside the schema number that then has to be reconsidered, instead of surfacing in a consumer
that trusted the declared schema.

## v0.19.2 — 2026-08-22

**CHANGED — `marketSim`/`market_sim`: the bond's refuge mechanism is rebuilt; every published number
moves. `-flight` is removed and is rejected, not reinterpreted.**

The bond spent 87% of sessions more than 10% below its running peak where a real bond of the same
volatility spends 45%. Measured cause: **75% of that time was spent recovering from a spike**, in
episodes where inflation pressure never rose and the rate never left 4.6-4.8%. The policy rate ran
4.2% → 0% → 4.2% inside a quarter, 23 times a century (real holds: 7.0 years in 2008-15, 2.0 in
2020-22, ~15 in 1932-47). `flight` was a cut *speed* with no bound, so a stress episode drove the
rate to the floor and the same `rateSpeed` pulled it straight back, marking a bond peak ~65% above
the normal level that then took a decade of carry to regain.

The rate cut is now a capped accommodation *stock* — `-easing` (cap, in rate points), eased in over
~2 months, withdrawn at `-unwind` — and the bond gains `-refuge`, a duration-scaled flight-to-quality
bid. Capping the cut alone fixes the drawdown profile and removes the crash rally entirely, because
the rally *was* the spike — hence refuge, without which the mechanism check "bonds rally in growth
shocks" fails. The two are not symmetric, and the gate says so: `-refuge 0` FAILS mechanism, while
`-easing 0` passes all three classes and reads *closer* to real on bond depth (0.93 against the
default's 1.24, target 1.00). Easing is kept for the objective — growth-crash 0.34 → 0.42,
inflation-crash 0.87 → 0.96, loss 3.27 → 2.76 — and the depth row is the price. Read bond drawdown
off `-easing 0`.

```
                                    0.19.1 + W7a       0.19.2             real
  bond >10% below pk               0.868 (1.91 FAIL)  0.553 (1.24)        0.510 (TLT)
  bond infl-crash                -29.47 (1.18)      -23.95 (0.96)       -25.00
  bond growth-crash               13.32 (0.67 MISS)   8.41 (0.42 MISS)   20.00
  crashes/century                 24.85 (1.20)       27.40 (1.32)        20.70
  clustering lag 1 / lag 20         1.08 / 1.07 x      1.06 / 1.08 x      0.299 / 0.225
  equity >5 / >10 / >20 below pk   0.50  0.34  0.16   0.48  0.32  0.15   0.447 0.315 0.169
  worst crash %                  -84.43 (1.49)      -81.61 (1.44)       -56.80
  equity vol %                    14.73 (0.92)       14.39 (0.90)        16.00
  kurtosis                        12.78 (0.46 MISS)  11.84 (0.42 MISS)   28.00
```

**The world clears all three gate classes — realism, mechanism and fidelity — the first default to
do so.** It does at duration 5.7 and 25.0 as well, so an Aggregate-like bond is representable, which
is what this line of work was opened for.

**Default dials moved with the mechanism, not for their own sake.** Capping the cut removed a
discount-channel cushion the equity leg was getting in crashes; at unchanged dials the crash rate
went 1.20 → 1.38 and clustering 1.08 → 1.13. `depth` 16.3 → 16.6 buys back a third of the crash
rate; `stress` 5.4 → 5.1 returns clustering to 1.06 — the same trade 0.19.1 made against the same
dial — at a cost of kurtosis 0.46 → 0.42, a recorded scope exclusion either way. The remaining crash
regression is the mechanism's price and is not tuned away.

The default is not the calibration search's optimum and does not need to be: across 8,000 samples
the best training loss re-scored at 3.120 on the held-out seed, against the default's **2.588**, the
best holdout figure in the run.

**Who this affects.**

*Improves* — anything that reads a bond's distance from its running peak, which was unreadable
before (the gate said so) and is now in band at every duration tested; bond behaviour conditional on
inflation regimes (1.18 → 0.96); studies of aggregate or intermediate bond funds, which had no
admissible world at all; the two shallow equity depth rungs and the worst-crash overstatement, all
slightly closer.

*Degrades* — crash-frequency and crash-conditioned work: crashes arrive 1.32x too often against
1.20x, so any per-crash hazard is **over-sampled**. Refuge sizing: the bond's growth-shock rally
falls 13.3% → 8.4% against a 20.0 anchor, so a refuge sleeve modelled on this will look **weaker**
than a long Treasury did in 2008 — though 8.4% sits nearer TLT's six-episode median of 9.65% than
the old 13.3% did. Absolute volatility thresholds: the equity level errs 10% **low** against 8%
before, so such a threshold is crossed even less often than it should be. Tail-day magnitudes:
kurtosis 0.46 → 0.42, already excluded from scope.

*Unchanged* — rank comparisons between rules, which the world sweep governs rather than the default.
A ranking that survives `-strategies` did not depend on this move. `-power` and `-buffer` read the
same world but ask questions the move does not bear on directly.

**Migration.** `-flight X` now exits with an error naming its replacements. It is not silently
reinterpreted: it was a cut speed per year and `-easing` is a cut cap in rate points, so every
recorded `-flight` value is wrong by two orders of magnitude under the new mechanism and would still
have produced a plausible-looking run. `-emit` sidecars gain `easing`, `unwind` and `refuge` and
lose `flight`; `-calibrate` now searches thirteen parameters. `-releases` gains a 0.19.2 row.

**A gate gap this found, recorded because it is not fixed.** Nothing in the acceptance gate
constrains the policy rate's own distribution. A one-line variant reached the bond-depth band exactly
while putting the rate below 1% for half the century, against a real ~19%, and reported PASS. The
fix shipped here does not do that — the rate's median is 3.3% and it is below 1% on 1.5% of
sessions — but the gate would not have caught it either way.

**CHANGED — the volatility-clustering anchors are re-derived on a century; every clustering ratio
moves**

`clustering lag 1` 0.27 → **0.299** and `lag 20` 0.20 → **0.225**. Source: Ken French / CRSP
value-weighted US market, daily, 1926-07-01..2026-06-30. The retired pair had no recorded source,
window or convention — the only two of fifteen fidelity anchors that did not.

The window is the century deliberately, not the 1954-2026 one the equity rows use. This statistic is
horizon-DEPENDENT in the record (0.271 over 72 years, 0.299 over 100, 0.175-0.311 across
non-overlapping 20-year blocks) and horizon-INDEPENDENT in the model (0.320 at 20 years, 0.330 at
150), and the model is scored on 100-year paths. A 72-year anchor was therefore comparing a
100-year model reading against a 72-year real one.

The convention is stated because its absence is what blocked this: autocorrelation of `|r|` about
its mean, normalised by the full-series sum of squares — `autocorrAbs`, the function the model
grades itself with. On this data `autocorr(r²)` reads 0.108 at lag 20 against 0.208 for `|r|`, 92%
apart; a re-derivation using the wrong one would have concluded the model is 2.2x too high.

*Improves* — anyone reading whether the model's clustering is defensible. The default's readings are
unchanged (0.316 and 0.243); scored against the retired anchors they were 1.17x and 1.21x, and
against these they are **1.06x and 1.08x**. The 1.2x gap was the anchor's horizon, not the model.
*Degrades* — nothing measured. *Unchanged* — every other target, and every rank comparison.

`jsrc/clusteringAnchor.sc` re-measures the anchor from any daily series and calls `autocorrAbs`
rather than restating the formula, so the two cannot drift. `docs/MarketSimWorlds.md` is new: what
each dial costs, as a table of ratios.

**FIXED — three checks that could not fail**

- **"both recovery shapes"** read `vCount >= nShapes / 10` with INTEGER division, so below ten
  shapes both clauses were `>= 0` and the check passed with NEITHER shape present. Measured at
  `-drift 0.9`: V=0, balanced=1, U=0 — and PASS. It degenerated where episodes are scarce, which
  is where shape evidence is weakest. Now `max(1, …)`: a run that has not demonstrated both shapes
  FAILS. Worlds with fewer than ten crash episodes that used to pass realism may now fail it.
- **The reflexive rank-inversion panel** required the whole reflexive SPAN to clear the character
  range. The two reflexive worlds vary different axes and routinely disagree, so the test flagged
  nothing in the case worth flagging. Any reflexive world outside the range is now the finding.
- **`MatParitySuite` / `mat_parity.rs` corpus minima** were 1550 rows and 250 2-D rows against
  per-family minima summing to 2592 — neither could fire before a family assertion did, and between
  them they would have admitted a regeneration that dropped more than half the corpus. Now 3400 and
  2150.

**ADDED — `-releases`, `-powerarms`, `-poweryears`**

`-releases` prints every fidelity ratio at every published default plus the world the invocation
describes, and flags each row where some earlier default read closer to real than the current one.
It exists because the natural comparison — candidate against its immediate predecessor — is exactly
the reading under which a sequence of individually-acceptable trades accumulates with nothing
showing it. The worlds are historical, the measurement is current: the row answers "how has the
default moved", not "what did that version report".

`-powerarms N,N` and `-poweryears L,L` make `-power`'s contrast arms and history lengths arguments
rather than constants, so "these two rules, at the length of history I have" is answerable without a
code change. The defaults reproduce the previous report. A bad `-powerarms` index prints the
numbered rule list.

## v0.19.1 — 2026-08-21

**CHANGED — `marketSim`/`market_sim`: new default world; every published number moves**

The calibration search sampled eight parameters and could not vary `depth`, `trendShare`, `drift` or
`crowdImpact` — the four strongest levers on the defects the other eight cannot reach. The defaults
inherited a blind spot rather than a frontier. With all four in the search:

```
                                    old default        new default        real
  crashes/century                 35.30 (1.71 MISS)  24.85 (1.20)        20.70
  equity >5 / >10 / >20 below pk   0.64  0.46  0.22   0.50  0.34  0.16   0.447 0.315 0.169
  return per vol                   0.59 (0.86)        0.79 (1.14)         0.69
  kurtosis                         7.71 (0.28 MISS)  12.78 (0.46 MISS)   28.00
  median depth %                 -24.83 (0.92)      -25.16 (0.93)       -27.10
  bond growth-crash                7.81 (0.39 MISS)  13.32 (0.67 MISS)   20.00
  bond infl-crash                -16.44 (0.66 MISS) -29.47 (1.18)       -25.00
  equity vol %                    16.62 (1.04)       14.73 (0.92)        16.00
  clustering lag 1 / lag 20        0.24 / 0.18        0.32 / 0.24         0.27 / 0.20
  worst crash %                  -79.26 (1.40)      -84.43 (1.49)       -56.80
  bond vol %                      14.78 (1.14)       17.12 (1.32)        13.00
  bond >10% below pk               0.83 (1.63 MISS)   0.87 (1.70 MISS)    0.510
```

Eight of fifteen rows read closer to real, six further, one unchanged; aggregate |ratio−1| 5.17 →
3.68. The equity leg passes every fidelity band it has, and the verdict's only failure is the bond's
10% depth rung. Three MISS flags remain — kurtosis, `bond growth-crash` and the bond depth rung —
and `bond infl-crash` left the set.

**`stress` is deliberately off the objective's minimum.** The loss minimises at `-stress 5.9`
(3.128 against 3.280, about 0.13 across five scoring seeds). The shipped 5.4 buys back a regression
the objective does not weigh heavily enough to see: the liquidity spiral is one amplifier producing
volatility, fat tails *and* volatility clustering together — `stress` alone moves lag-1 clustering
from 0.160 at 3.4 to 0.420 at 7.0 — so raising it to fix kurtosis drove clustering from an
almost-exact 0.90 to 1.33. At 5.4 the split is: clustering 1.20, the 10% rung 1.06, crash rate 1.20,
worst crash 1.49 (back under the MISS threshold); paid for with kurtosis 0.46, equity volatility
0.92, return per vol 1.14, median depth 0.93 and the 20% rung 0.92.

**Kurtosis and clustering cannot both be right.** `-stress 7.5` reaches kurtosis 26.4 against a real
28 — and clustering 1.65, failing the realism band. That is the measured reason the kurtosis MISS
stands, and it is more precise than the header's old "no slow valuation cycle": the missing cycle is
why there is no *second* channel for tails, not why this one cannot reach them.

**Who this affects.**

*Improves* — rules keyed to a shallow distance from a running peak (the three equity depth rungs
move into band, so the level is readable for the first time); crash-frequency and crash-conditioned
work (1.71 → 1.20); levered tail estimates, which were flattered by kurtosis at 0.28; and bond
behaviour conditional on inflation regimes (0.66 → 1.18).

*Degrades* — anything that forecasts volatility, because clustering at 1.20 makes volatility more
predictable here than in the record; rules keyed to an absolute volatility threshold, because the
level now errs 8% **low** and such a threshold is crossed less often than it should be; and any
reading of bond volatility (1.14 → 1.32) or the bond depth rung (1.63 → 1.70).

*Unchanged* — rank comparisons between rules, which the world sweep governs rather than the default.
A ranking that survives `-strategies` did not depend on this move.

**Two known bias directions, recorded because nothing else nets them away, and they point opposite
ways.** Volatility clustering at 1.20 makes volatility more predictable here than in the record,
which flatters any rule that forecasts it. Against that, worst crash at 1.49 puts index paths near
−84% where the real worst is −56.8%, and no levered fund survives those: ruin rates for levered
sleeves read off this model are **upper bounds, not estimates** — usable and conservative, but not
quotable as levels.

The previous world is reproducible in full: `-depth 12 -trendshare 0.30 -drift 0.100 -stress 3.4
-value 0.015 -volofvol 0.028 -flight 0.38 -duration 13.5 -inflsize 0.07 -discount 4.0
-margin 0.0008 -crowdimpact 0.06`.

**ADDED — return per unit volatility, as a fidelity target and a two-sided band**

Volatility was gated at 8-25% — half to 1.5x the real value, a band that never bound inside the
search space — and return per unit volatility was not measured at all. Between them they left the
depth profile buyable: `drift` is the only knob that moves it at constant volatility, so a search
free to raise drift buys the depth rungs with a Sharpe no 20-year stretch of the real record
produced, and no check notices, because `no runaway drift` only asks `|annRet| < 30%`.

`return per vol` targets 0.69 — Ken French US total market, 1954-2026, restated into this report's
own units (annualised LOG return over the no-mean-subtraction volatility, on daily data; a CAGR read
as a simple rate and a monthly-derived volatility each inflate the ratio). The band is 0.50-0.85:
below the 1926-2026 reading of 0.55, above the anchor, and below the most favourable non-overlapping
20-year block the record produced. Volatility gains a second band at 14-18%.

Both are `fidelity`, not `realism`. Realism is unconditionally required, so a band there would make
the model's own OFF-worlds inadmissible in every report — `low growth` runs at 0.35 and
`shallow market` at 19.6% volatility, both deliberate. Class costs nothing as a search constraint:
the calibration loss counts 0.5 per failed check whatever the class. The band is not decorative — a
world at 0.92 placed third on the held-out seed in the search that produced these defaults, and is
refused.

**ADDED — `depth`, `trendShare`, `drift` and `crowdImpact` in the `-calibrate` search**

Twelve parameters, not eight. `depth` carries crash frequency (at fixed stress, 12 to 24 takes it
from 35 to 13 per century) but moves volatility in lockstep; `drift` moves the depth profile at
constant volatility, which is why it could not be searched before the band above existed; and
`crowdImpact` could not usefully be searched at all until it stopped being inert in the default
world — it is the parameter that opens the corner the shipped defaults sit in.

**FIXED — three sweep arms had stopped bracketing their own baseline**

The world sweep's job is to turn every conclusion into a curve over a parameter, which requires the
two arms to straddle the baseline. Moving the defaults silently broke that for three pairs, and
nothing in the output said so: `few trend followers` (0.15 against a baseline of 0.06) had **2.5x the
baseline's trend followers**, `deep market` (15.0 against 16.3) was **shallower** than the baseline,
and `calm volatility` (0.010 against 0.011) had become a near-copy of it.

Those three pairs are now relative — `trendShare` /3 and x3, `depth` x0.8 and x1.25, `volOfVol` x0.5
and x2 — joining `stress`, `valuePull` and `inflSize`, which already were. A multiplier below 1 and
one above cannot stop straddling the base, so bracketing is structural rather than a thing to
re-check after every recalibration. `beta`, `drift` and `rateMean` keep absolute points: they name
economic conditions rather than perturbation sizes, and all three still bracket.

Worth knowing when reading the trend arms: the mandate is a spring, so the **realized** share moves
far less than the mandate. The new arms span 0.19-0.30 realized against the baseline's 0.22.

**ADDED — reflexive worlds in the `-strategies` sweep, ranked in their own panel**

`sweepWorlds` varied nineteen parameters and not one of them was the crowd, so every rank-stability
result ever produced was really "ranks are stable across market character, *holding the crowd fixed
and non-reactive*" — with the second half invisible. That qualifier matters here rather than being
pedantry: the existing crowd evidence says a vol-scaling crowd turns every trend rule's edge
negative, which is a rank inversion, and it is the one axis the sweep never varied.

Two worlds, varying **different axes** — a separation only possible now that the momentum crowd has
a strength dial, since a mode entry that states no strength silently picks one:

```
reflexive: crowd runs a vol rule   mode      -crowd volscaled at the default strength
reflexive: crowd pressed hard      strength  -crowdimpact 0.12 under momentum (0.25 fails the gate)
```

**They are ranked separately and never pooled.** A character world varies what the market is like;
a reflexive world changes who is trading. One "stable across 21 worlds" that concealed an inversion
in the two worlds most able to produce one would be worse than not running them, so the split is
structural: `RANK STABILITY` counts character worlds only, `REFLEXIVITY` reports the reflexive ranks
beside the character range and flags any rule that moves outside it, and the flight-to-safety and
refuge tables stay on character worlds. Per-world detail marks reflexive worlds `[REFLEXIVE]`.

Scoped to `-strategies`. `-power` and `-buffer` pass `withReflexive = false` and are unchanged —
reflexivity is the point in the rank table and a second-order effect on dispersion elsewhere.

**FIXED — the momentum crowd had no strength dial (`-crowdimpact` was inert)**

`Crowd::Momentum` — the default — never read `crowdImpact`. `-crowdimpact 0.01` and `-crowdimpact
0.50` produced byte-identical output, so the one experiment this simulator offers that resampling a
real series cannot ("what happens when the crowd runs my rule") had no strength control in the world
every report defaults to. The momentum flow now scales by `crowdImpact / 0.06`; the ratio is what
enters, so the default divides to a bit-exact 1.0 and no shipped number moves.

It survived four releases because the crowd had no binding diagnostic, which the header requires of
every mechanism — a dead knob is indistinguishable from a live one with a small effect. `-validate`
now prints crowd flow in bp/session and as a share of the noise term: 0.60 bp (0.9%) at
`-crowdimpact 0.01`, 4.09 bp (5.8%) at the default, 42.18 bp (60.3%) at 0.25.

Related, and measured rather than assumed: on the new default world **all seven crowd modes pass
realism and mechanism** — `momentum`, `trend60/100/200/300/500` and `volscaled` — where the plan
recorded every `trendNNN` world as gate-failing. The crowding result is quotable in seven admissible
worlds instead of one.

**FIXED — the fidelity table named one window for anchors drawn from four**

The header read `S&P 1954-2026 equity; long-Treasury refuge`. The three equity depth rungs are SPY
1993-2026, and `return per vol` is CRSP 1954-2026. Measured over the *stated* window the depth rungs
read 0.436 / 0.269 / 0.126 against the 0.447 / 0.315 / 0.169 targeted — so anyone re-deriving the
anchors from the label would get materially different numbers at the 10% and 20% rungs and conclude
the model had drifted. The anchors are defensible; the label was not. Each anchor group is now named.

Recorded beside the targets while fixing it: the real depth profile is strongly window-dependent —
the 10% rung reads 0.269 over 1954-2026, 0.315 over 1993-2026 and 0.386 over 1926-2026. The ±0.10
gate bands span that spread, which is part of why they pass, so a passing depth rung is not
agreement with any particular window.

**ADDED — the depth profile validated against a series the calibration never saw**

The SPY rungs are fit targets, so agreement with SPY is a calibration check, not evidence. Against
CRSP value-weighted, 33-year windows inside 1954-2026: model 0.49 / 0.33 / 0.13 against a real
median of 0.451 / 0.291 / 0.151 and real ranges of 0.405-0.507 / 0.219-0.346 / 0.084-0.184. **All
three rungs land inside the range of real 33-year windows** — the shallow ones about 10% above the
median, the deep one about 14% below. A level bias in both directions, surviving the gate, inherited
by any rule scored on a distance-from-peak threshold.

The check is not fully independent: `return per vol` is anchored on CRSP 1954-2026, and
return-per-unit-volatility is the strongest single driver of the depth profile. It is independent in
the *shape* of the drawdown distribution, not in the level of the quantity that most determines it.
SPY cannot serve at all — its rungs are the targets.

**FIXED — help text is generated from the defaults, and every flag now states one**

Three `-help` defaults were stale on arrival (`-inflsize` read 0.06 against 0.07, `-discount` 6
against 4, `-duration` 15 against 13.5) and six flags stated none at all. Hand-maintained help that
restates a default is a second copy of a constant — the same failure class PARITY.md documents — so
adding six more copies would have enlarged the surface rather than fixing it. There is now one
source, `Defaults`, a `World` value that `main` seeds its CLI variables from and that `usage`
interpolates. Every flag states its default and none can drift.

The cross-twin half of that check already existed and is worth naming: bare `-emit` writes the
**default** world, and its sidecar lists every `World` field. A constant updated in one twin and not
the other shows up there as `"flight": 0.480000` against `"flight": 0.380000` — named, not inferred
from the fourth decimal of a statistic. Byte-diff `-emit` first; the statistical modes show the
consequence, the sidecar shows the cause.

## v0.19.0 — 2026-08-21

**ADDED — `marketSim`/`market_sim`: `-emit` exports the full model state, named and provenanced**

An emitted path is the whole external interface — a consumer grades its own rules on it without
importing either twin — and it carried three columns. It now carries nine: `date price bond rate
cpi liq bliq fundamental inflPress`, with a header row. Without `rate` a rule that de-risks to cash
is mis-scored; without `cpi` a real-terms question is unanswerable; `bliq` is the bond market's own
slippage multiplier, computed since the two-market rewrite and discarded until now; `fundamental` is
an oracle label (fundamental-led versus liquidity-led decline) that no real series can supply.

```
-emitpath N     which path index (default 0); path k is seed + k*7919 and needs no larger run
-emitall        every path to F-000.tsv, F-001.tsv, ... each with its sidecar
-emitstart D    YYYY-MM-DD (validated as a real calendar date), stepping by WEEKDAYS so the
                file joins a real dated series
-emitgate P     paths in the ensemble that decides the verdict (default 200; 0 = the sample)
```

`-emit F` also writes `F.json`: the world's every field, the base seed and stride, the path index
and its derived seed, the calendar, the gate verdicts with their named failures, and the fidelity
ratios. A warning printed to stderr does not survive the file being moved, and an ensemble that
cannot be named cannot be inventoried.

Default dates step `365/252` days from 1900-01-02 and land on weekends, so an emitted path could
never be joined to a real dated series. `-emitstart` steps weekdays instead — no holiday calendar.

**ADDED — the simulator ships in both published artifacts**

`uni.apps.MarketSim` is compiled into the jar — run it from the published library with
`scala-cli run --jar uni_3-0.19.0.jar --main-class uni.apps.MarketSim -- -validate`. The crate now
packages `examples/` (the nine cross-language demo pairs; they were excluded), so
`cargo install vastblue-uni --example market_sim` builds the simulator from crates.io. The two
shipped forms are byte-identical in output, and a test (`ScriptTwinSuite`) pins the packaged Scala
object to `jsrc/marketSim.sc` — they may differ only in the two-line shebang/package header.

**CHANGED — the acceptance gate reports three verdicts, and `-gate` takes a set of classes**

"bond vol 7-20%" says *this world is not a market*; "bond spiral engages, not always" says *a
mechanism is inert here*; "equity >10% below peak 0.215-0.415" says *this quantity's level cannot be
read here*. The first invalidates every conclusion, the second only conclusions that lean on the
named mechanism, the third only conclusions that read a level — a time-out-of-market, a percentile
threshold, a drawdown-conditioned hazard. Under one verdict the duration-6y world, which passes
every realism band, was excluded from every pooled panel.

`-validate` prints the three groups separately, then a `verdict:` line naming any inert mechanism
and any unreadable level. `-gate` takes the set of classes a report requires and sets admissibility
for both the `-validate` exit code and the world sweeps behind `-strategies`, `-power` and
`-buffer`:

```
-gate realism             is this a market
-gate realism,mechanism   ...with its mechanisms live      (the default; unchanged admissibility)
-gate realism,fidelity    ...and this quantity's LEVEL readable
-gate all                 everything
```

Realism is always implied — `-gate fidelity` means `realism,fidelity` — so no configuration admits
a non-market. The default is `realism,mechanism`, the historical verdict, so every existing report
keeps its output and its exit code.

**ADDED — the drawdown-depth profile is measured, targeted and gated**

The share of sessions spent more than 5%, 10% and 20% below the running peak, on both markets.
Volatility, maximum drawdown and underwater fraction can all match a real series while this does
not, and nothing noticed: one series drifts far below its peak and stays, the other hugs it and
makes new highs. Every rule that reads distance from a running peak is a different rule on the two.

Four of the six rungs carry a measured real anchor and enter the fidelity targets and the gate —
three equity rungs from SPY 1993-2026, the bond's 10% rung from a clean TLT total-return series. The
bond's 5% and 20% rungs are reported but not targeted; interpolating them would manufacture an
anchor. The four targets also enter the `-fitness`/`-calibrate` objective (weighted log-ratio terms
plus 0.5 per failed gate check, like every other target), so a `-calibrate` re-run now searches
toward the depth profile. `-drift` and `-ratemean` join the CLI, so every `World` field the sweep
moves is now dialable.

Measured, 19 worlds × 60 paths × 33 years: every world is too deep at the rungs peak-relative rules
use, and **no world passes `-gate realism,fidelity`**. `drawdownRule(10, 0.0)` cuts exposure exactly
when depth exceeds 10%, so its share of sessions out of the market IS the gated quantity: 0.454
against a real 0.315. The liquidity spiral is the mechanism — `-stress 0` puts the bond at 0.546
against a real 0.510 — but turning it down drops volatility to 12.3% and kurtosis to 3.39, failing
the `kurtosis 4-30` band. Depth trades directly against the tail calibration.

**FIXED — every short `-emit` warned that the world had failed the gate**

`-paths 1 -years 20 -emit` reported all four mechanism checks failed for a world that passes every
check at 200 paths: they are conditional on crash episodes, which one short path cannot measure.
Every export carried a false alarm, which is worse than no warning. The verdict now comes from an
ensemble of the same world (`-emitgate`, default 200 paths); `-emitgate 0` judges by the sample.

**FIXED — malformed CLI input crashed, or silently substituted a default**

Rust's parse-or-default argument handling silently substituted the default for any unparseable
number — `-paths 1O0` ran 200 paths with exit 0 — and Scala died on the same inputs with raw
exceptions. Both twins now reject every malformed numeric argument with a named error, and bound
`-paths`/`-years` at 1 (0 crashed both), `-seed`/`-emitpath`/`-emitgate` at 0, `-crowd trendN` at
N > 0. Error exit codes keep each twin's convention (Rust 2, Scala 1); success outputs are the
byte-parity surface.

**FIXED — a sweep with no admissible world threw in Scala and printed zeros in Rust**

`-strategies` with zero worlds past the gate raised `empty.min` on one side and an all-zeros rank
table on the other, which reads as "every rule tied". Both now say no world qualified and skip the
ranks. Reachable before (`-strategies -single -crowd trend200`), routine with `-gate ...,fidelity`.

**CHANGED — `csvRows` and the streaming readers return rows as parsed; padding removed**

0.16.0–0.18.x padded every short row to a common width. A padded cell is `""`, which no
caller can tell from a genuinely empty one, and the padding erased per-row arity — the
channel that distinguishes header, data and footer rows in a ragged file (a Fidelity
export: header 16 cells, data 17 via a trailing comma, quoted disclaimers at 1). All four
readers — `csvRows`, `csvRowsStream`, `csvRowsAsync`, `csvRows(onRow)` — now report rows
exactly as parsed, and agree row for row. Blank-row dropping is unchanged.

Rectangular output is opt-in: `FastCsv.rectangular(p.csvRows)` reproduces the old output.
The matrix loaders are unchanged and still rectangular — `loadSmart` already padded for
itself, and `loadCSV` now does too (to the file's widest, where it previously took a width
from the first 100 rows and truncated anything wider that came later).

Same change in Rust (`upath::csv`): `csvRows` no longer wraps `rectangular`, the streaming
width window is gone, and `matcsv` pads for itself.

**ADDED — `p.csvSchema` / `FastCsv.schema`: what shape is this file?**

An arity histogram plus the modal arity (`CsvSchema(widths, arity)`; ties resolve wider, so
no field is voted away). A report, never a transformation: when the modal call is wrong, the
outvoted widths are there in `widths` and no row was altered. `p.csvSchema` streams — one
pass, constant memory, safe on files too large for `csvRows` — and `schema` takes any
`IterableOnce`. `UPath::csvSchema` in Rust. Both languages' modal call is pinned by a
committed `schema` reading in the parity fixture.

**FIXED — a mid-read I/O failure no longer masquerades as end-of-file**

`csvRowsAsync` swallowed a producer-thread exception and delivered a clean but truncated
stream; it now rethrows on the consumer, agreeing with `csvRowsStream`. Rust's streaming
reader flushed the parser's partial row on a read *error* as though the file ended there,
fabricating a torn half-row; it now ends the stream without it (`try_csv_rows` still
reports the error).

**ADDED — a ninth demo pair, `matdcalc`: the `MatD` core in both languages, byte-identical**

`jsrc/matdcalc.sc` ↔ `rust/examples/matdcalc.rs`, written to read line for line alike: one
seeded 4×3 matrix through creation, views and gathers, broadcasting, reductions, the pinned
matmul, masks and `where`, exact `inverse`/`determinant`/`solve`, `svd`,
`sort`/`argsort`/`percentile`/`rolling`/`diff`/`nlargest`, stacking, CSV — the same output on
any machine (`diff` is the test; see `docs/DemoPairs.md`).

**ADDED — README version badges**

Maven Central (`org.vastblue:uni_3`) and crates.io (`vastblue-uni`) badges under the title,
served by shields.io from the repositories themselves — so they show the released version
even while Scaladex's index lags (its listing stopped at 0.14.1; scalacenter/scaladex#1769).

## v0.18.0 — 2026-08-18

**ADDED — Rust: `Mat[Big]` (`MatB`), and `Mat<T>` — the port of `Mat` is complete**

`rust/src/udata/mat.rs` is generic now: `Mat<T>` carries the descriptor, views, slicing,
transpose, stacking and gathers, `MatD = Mat<f64>` keeps every numeric method exactly as
it was (the fixture did not move a bit), and `MatB = Mat<Big>` (`udata::matbig`) adds
the exact-decimal numerics: `+ − × ÷` (matrix, scalar, broadcasting), `neg abs power sqrt
exp log`, `sum mean std variance norm cumsum min max argmin argmax` and the axis family,
the masks (`gt lt gte lte eqTo neTo hasNaN`, `applyMask`), `matmul`, LU
`inverse`/`determinant`/`solve`, `trace`/`diagonal`, `sort`/`argsort`, `toMatD`/`fromMatD`,
`fromArray2` (from the loaders), `csvText`. Every one is the JVM's sequential fold in
`Big` arithmetic, so results agree to the last decimal digit and scale; 293 `bm.*` fixture
rows pin them as `BigDecimal.toString` text, a NaN-injected variant alongside.

**ADDED — Rust: `uni::uproc`, the subprocess API — nothing is Scala-only any more**

`run(&cmd) → ProcResult` (`text lines ok toOption orElse headOnly takeOnly cmd`, `orLog`
for Scala's `!!`, `orFail → Result<_, i32>` for `failFast`), `runLines`/`runStream`
(callbacks on the caller's thread), `proc(&cmd).cwd().env().stdin().timeout().run()/stream()`,
`execLines` as a lazy iterator, and the tool family `bashExe pythonExe unameExe uname isWsl
osType hostname whereInPath` — with the routing table that is the API's reason to exist:
`.sh` through bash on every OS, `.py`/`.sc`/`.bat`/`.ps1` through their interpreters and
`.exe` appended on Windows (`route_cmd(cmd, is_windows)`, both platforms unit-tested
anywhere). A program that cannot start is status −1 with the message on `stderr`; a
timeout is −1. Scala's `where` is `whereExe` (a Rust keyword) returning `Option`.
`SubprocessAPI.md` gains the Scala → Rust table and a compiled example; the Rust scripting
guide a Subprocesses section; `checkRustDocs.sh` now also builds and runs the Rust blocks
the Scala guides under `docs/` carry.

**CHANGED — `uni.plot` renders SVG itself and opens the browser; the Rust crate has the same charts, byte for byte**

`plot`, `scatter`, `hist`, `bar`, `heatmap`, `boxPlot` and `pairs` keep their names and
parameters but no longer go through XChart or AWT: the library draws the SVG (axes, 1/2/5
ticks, bins, quartiles, layout) and either writes it — `saveTo` now yields `<name>.svg`, or
a page when it ends in `.html` — or writes a temp page and shows it in a **standalone
window** of the default browser: the OS's registered HTML handler (Windows URL association,
macOS LaunchServices, `xdg-settings`), launched in app mode for the Chromium family or with
`-new-window` for Firefox; the PATH is probed, Edge last, when the default cannot be read.
`UNI_PLOT_WINDOW=tab` gives a browser tab, `UNI_PLOT_BROWSER=<name-or-path>` picks the
browser. Each method has a `*Svg` twin returning the text (`plotSvg`, `histSvg`, …).
Headless runs never fail: with no opener, or `UNI_PLOT_NO_OPEN` set, the page's path is
printed. `PlotStyle` is
unchanged (`seriesColors` on a heatmap become the gradient stops); log axes apply to `plot`
and `scatter`. The XChart renderer remains for one release as `uni.plot.xchart` (PNG,
Swing windows) and will be removed with its dependency.

The Rust crate gains `uni::uplot` — `MatD::{plot, scatter, hist, bar, heatmap, boxPlot,
pairs}` and the `*Svg` twins, `PlotStyle`, `Color`, `Font`, and one option struct per chart
(`PlotOpts` … with `Default`) in place of Scala's named parameters — producing the **same
SVG bytes** for the same matrix: coordinates through `floor(x·100+0.5)`, tick labels
through integer arithmetic, decades by repeated ×10, no font metrics, no `pow`, and the
log axis through the renderer's own `log10` (bit-exact exponent split, odd-power series,
Cody–Waite ln 2), so no libm call is made on either side. 98 new
`pl.` fixture rows (14 charts × 7 shapes, FNV of the SVG text) pin it in
`MatParitySuite`/`mat_parity`; `-Duni.plot.dump=<dir>` (Scala) and `UNI_PLOT_DUMP=<dir>`
(Rust) write every SVG for a diff. `PlotSvgSuite` and the Rust unit tests pin the primitives
by value. Docs: `PlotGuide.md` rewritten for the new delivery, Charts sections in both quick
starts and the cheat sheet, `PARITY.md` row; `plot` leaves the "no Rust analog" list.

**CHANGED — docs split: `docs/MatDBenchmarks.md` and `docs/BreezeComparison.md`**

The migration table, the MatD | Breeze column pair for every cheat-sheet section (97 rows),
and the three benchmark tables against Breeze now live in one page for readers coming
from Breeze. The NumPy | Scala | Rust tables and the regeneration recipe move to
`docs/MatDBenchmarks.md`, so `MatDCheatSheet.md` is the cheat sheet from its first line —
MatD | NumPy | R | MATLAB; the README's core-operations section carries the current
three-language geometric means and points at all three pages.

**CHANGED — Scala docs: every ```scala block is a complete script, and the doc gate runs them**

README.md and docs/*.md carried 74 code fragments — snippets that named values set up in
the prose and could not be pasted into a terminal. Every one is now a complete
scala-cli script (134 in total; the two `using dep`/`libraryDependencies` lines are the
only ```scala blocks that are not), or a ```text block where it was a signature listing or
a deliberately non-compiling snippet. `checkDocScripts.sh` now RUNS each script after
compiling it (125 of the 134; `// doc: compile-only` marks the nine that need a display,
python, or would mutate a repository, `// doc: args` feeds CLI-style examples), in CI and
as release gate 6c. Running found what compiling could not: `QuickStartGuide` fancy-indexed
row 2 of a 2-row matrix; its "extract a scalar" example called `.item` on a `Double`
(`diagonal.sum` returns a scalar); `BigTypeGuide` said `compare` returns 0 against `BigNaN`
(it ranks the sentinel highest); the `loadSmart` examples read a `data.csv` that did not
exist (they now write it first) — the harness verified every `// expected` comment against
the actual output. The plot examples save PNGs instead of opening windows, so they run
headless. The README opens with an eight-row Scala | Rust | NumPy excerpt and a Documentation
table, cheat sheet first (`rust/docs/RustCheatSheet.md`, retitled as the three-language
sheet; `docs/CheatSheet.md` points at it); cheat-sheet cells that showed two equivalent
expressions joined by ` / ` now stack them, so the slash is never read as division.

**ADDED — Rust documentation: quick start, cheat sheet, scripting guide — every example compiled**

The crate had 85 lines of README against the Scala library's 4,600 lines of guides. Three
guides now parallel the Scala set section for section: `rust/docs/RustQuickStart.md`
(the twenty sections of `QuickStartGuide.md`, every block a complete program),
`rust/docs/RustCheatSheet.md` (three columns — uni Scala | uni Rust | NumPy — section for
section with `MatDCheatSheet.md`, ending in one compiled program that calls every table
row) and `rust/docs/RustScriptingGuide.md` (paths, files, CSV at three levels, argument
parsing, `UniDateTime`, `Big` — parallel to `UniScriptingTools`, `PathIOReference`,
`DateTimeParser`, `BigTypeGuide`). `checkRustDocs.sh` extracts every ```rust block with a `fn main` from
`rust/docs/*.md` and `rust/README.md` into the `uni-doc-examples` crate and builds them
with warnings denied — in CI (`rust.yml`) and as release gate 6d — the Rust twin of
`checkDocScripts.sh`. `MatD` gained the constructors the guides needed to say the same
things as the Scala's: `full eye eyeK diag arange linspace tabulate zerosLike onesLike
fullLike randn rand normal uniform` (the random ones take the `NumPyRng` explicitly) and
`fromArray2` (`MatF` too), the bridge from the CSV loaders' `Array2`.

**ADDED — Rust: `MatF` (`Mat[Float]`); the facade trio `MatD`/`MatF`/`MatB` is complete in both languages**

`udata::matf`: `MatF = Mat<f32>` on the generic core, with the numerics as Scala's
`Mat[Float]` runs them — sequential single-precision folds (`sum mean std variance norm
cumsum` and the axis family), `Float.compare` ordering for `min max argmin argmax sort
argsort` (`java_float_compare`: NaN highest, `-0.0 < 0.0`), IEEE masks widened through
`f64`, `sqrt` through `f64` (`MatElem[Float].sqrtT`), `matmul` as the sequential k-sum
`multiplyFloat` produces, LU `inverse`/`determinant`/`solve`, `toMatD`/`fromMatD`. 286
`mf.*` fixture rows pin them as `floatToIntBits`, NaN-injected variant included; every
one agreed on the first run.

**CHANGED (speed) — Rust elementwise maps stop oversubscribing the memory bus**

`map_elems`/`bin_op` let rayon split a 1M-element map into small pieces across every
thread; a memory-bound streaming pass wants long contiguous runs instead — on the 24-core
Windows machine `add`/`abs`/`exp` read 1.05–1.14 ms that way. A parallel task now takes at
least 64K elements (`ELEMENTWISE_MIN_LEN`), so a 1M map is 16 contiguous chunks: `add`
1.05 → 0.53 ms, `abs` 1.07 → 0.54, `exp` 1.14 → 0.62, `relu` 1.10 → 0.55 — ahead of the
JVM on those rows now. Above ~4M elements the pass is at memory bandwidth and the
granularity no longer matters (2000², 4000² unchanged), so this needs no core count and
is neutral on few-core machines. Bits are unchanged (elementwise). The allocator was tried
and ruled out (mimalloc: ~5%).

**ADDED — `MatB` and `MatD` as each other's second opinion: `MatBigVsDoubleSuite` / `matb_vs_matd`**

Every fixture pins each element type against its own Scala reference; nothing had ever
asserted that `Mat[Big]` and `Mat[Double]` agree with each other. Now, in both languages,
every benchmarked operation — elementwise, reductions, the axis family, `matmul`, LU,
`sort`/`argsort`, the masks — runs on the same seeded 60×60 input in both types and must
agree to `rtol 1e-9` (Double's own precision), land on the same `argmin`/`argmax` cell,
and place NaN identically (`Double.NaN` vs `BigNaN`: folds, `min`/`max`, `sort`, masks,
`isnan`/`hasNaN`). The one intended difference is recorded in the suite: `Big` has no
signed zero. Both suites passed on their first run.

**ADDED — `MatB.col(Big*)` / `MatB.row(Big*)`; the `bigcalc` demo pair covers `MatB`**

The facade's `col`/`row` take Doubles, so `MatB.col(Big("1.5"), …)` — the form
`BigTypeGuide.md` showed — did not compile; `object MatB` now takes `Big` values directly.
`jsrc/bigcalc.sc` ↔ `rust/examples/bigcalc.rs` gained the same invoice as a `MatB`
(elementwise ops, `matmul`, folds, masks, `csvText`, exact-decimal `inverse`/`solve`),
still byte-identical.

**FIXED — Rust `Big::sqrt`: trailing zeros and single rounding, as `BigDecimal.sqrt(mc)`**

Found by the `Mat[Big]` fixture, never by the scalar one: the result now strips trailing
zeros down to the preferred scale (`this.scale()/2`) as Java does, and an inexact root is
rounded once on the most significant dropped digit — it used to round digit by digit,
which turned a `…49` tail into `…5` and then up.

**FIXED — `Mat[Big]`: `matmul` through the stride equation and the guarded arithmetic; masks false against `BigNaN`**

`multiplyBig` read its operands' raw buffers with only the transposed flag, so a sliced or
offset `Mat[Big]` view multiplied wrong, and it summed raw `BigDecimal`s, so a `BigNaN`
cell leaked the sentinel's digits into the product; it now reads through `m(i, k)` and
`Fractional[Big]`, and a NaN operand makes its cell `BigNaN`. The ordering masks
`gt`/`lt`/`gte`/`lte` on `Mat[Big]` are false against `BigNaN` (the guarded operators, as
the IEEE masks are for `Double` NaN); `:==` still recognises the sentinel.

**CHANGED — `BigNaN` orders above every number, as `Double.NaN` does**

`Big.compare` and `Fractional[Big].compare` used to return 0 whenever either operand was
the sentinel — a non-transitive comparator: `MatB.min`/`max` depended on where the NaN
sat, `sort` left it in place, and Java's TimSort is entitled to reject such a comparator.
`BigNaN` now ranks highest and equal to itself, which is exactly `Double.compare`'s rule,
so `MatB` sorts, `min`s and `max`es as `MatD` does (NaN last; `min` skips it, `max`
returns it). Scalar `Big.max`/`min` still propagate the sentinel; `<`/`>` are still false
against it. Both languages; two `cmp` rows of the `big-parity` fixture moved.

**FIXED — `exp` and `log` on `MatF` and `MatB`**

Their generic branch cast a `Double` to `T`, which compiles under erasure and then dies at
the first store: `ClassCastException` on `MatF`, `ArrayStoreException` on `MatB`. They go
back through `MatElem.fromDouble` now (so on `MatB` a non-finite result is `BigNaN`), and
`MatActivationSuite`'s two "documented limitation" tests became value tests.

## v0.17.0 — 2026-08-17

The Rust port of `Mat[Double]` is complete: every phase of the Tier 3 checklist in
`rust/PARITY.md` — the view model, reductions, indexing and masks, `MatMathOps`, matmul,
the linear-algebra and decomposition family, pandas-style and signal ops, `groupBy`/`merge`
— is in, pinned to the JVM by a 3,371-row fixture. `Mat[Big]` is the remaining item.
Matrix products go to a native BLAS by default, as NumPy's do (`-Duni.mat.blas=os-best`),
with `matmulPure` and `-Duni.mat.blas=pure` as the reproducibility opt-in; the mask family is IEEE like NumPy's; the Linux OpenBLAS/LAPACKE
crash is fixed at the root. Breaking in the 0.x sense: `posixAbs`/`posixRel` are
`private[uni]`, and the Rust `MatB` is now `MatBool`.

**CHANGED — one apples-to-apples benchmark table per platform; `runBenchAll.sh`**

`uni.apps.BenchAll` prints an executive summary and then a single table with five numeric
columns — `NumPy | Scala·pure | Rust·pure | Scala·BLAS | Rust·BLAS` — over every MatD
row, every layout row and the six 3PRF rows. Each column is a named configuration: the
pinned loop on each side, and each side's BLAS. The summary compares the languages like
for like (BLAS on all three where BLAS applies, since NumPy has no other mode; and the
pinned loop in both ports), then the as-shipped defaults, labelled as a comparison of
configurations — Rust's default build is the pure loop because its BLAS is a build-time
feature, which is a packaging constraint and never the number that represents Rust.
Every line is a geometric mean of per-row speedups with the median beside it. The BLAS
columns carry a number only on the rows BLAS can change and `·` elsewhere. `runBenchAll.sh`
builds both Rust flavours (the BLAS one in its own target dir), runs everything, and
writes `bench-logs/benchAll-<os>-<host>-<stamp>.out`; `-blas <mode>` picks the Scala
BLAS mode measured. Found by its first runs: `MatD::matmulBlas` copied both operands
into owned `Array2`s and spent more time copying than multiplying (1.9 vs 0.9 ms at 512³)
— it now lends views.

**FIXED (Linux) — the OpenBLAS/LAPACKE crash; `-Duni.mat.blas=os-best|bundled|system|pure`**

Ubuntu's `libopenblas0` is built without LAPACKE and shares bytedeco's bundled OpenBLAS's
SONAME; two OpenBLAS instances in one JVM interpose on each other and kill the process
(`undefined symbol: LAPACKE_dgeev`, or `SIGSEGV` in `dgemm_oncopy`, by load order). One
BLAS per process is now the rule, and the flag says which:

| `-Duni.mat.blas=` (or `UNI_MAT_BLAS`) | meaning |
|---|---|
| unset, `os-best`, `true`, `1` | **default.** `system` wherever netlib binds a native BLAS — Accelerate on macOS, the OS OpenBLAS on Linux/Windows — else `bundled` |
| `system` | netlib → the OS BLAS. On Linux `eig`/`eigenvalues`/`svd`/`cholesky` then go through netlib's LAPACK (the OS `liblapack.so.3`, or its pure-Java fallback) instead of bytedeco's LAPACKE, so the bundled copy is never mapped |
| `bundled` | bytedeco's OpenBLAS for everything, no OS packages involved (2–4.5× slower than the system OpenBLAS at 512³) |
| `pure`, `false`, `0` | no BLAS: every `*@` is the pinned pure loop |

Read once per JVM; no programmatic setter; `matmulPure` / `matmulBlas` override per call.
The remedy in force until now — purge `libopenblas0` — is withdrawn: install it, it also
restores an optimised BLAS to an apt-installed NumPy on the same box. `BlasDiagSuite`
covers both Linux modes and `LapackNetlibSuite` proves the netlib LAPACK path against
bytedeco's on every platform. New dependency: `dev.ludovic.netlib:lapack`.

**ADDED — Rust: the linear-algebra family (Tier 3 phase (e) complete)**

`udata::linalg`: `diagonal trace normOrd determinant inverse solve qrDecomposition outer
cross kron tril triu fillna cov corrcoef` as bit-identical ports of the Scala loops, and
`svd lstsq leastSquares matrixRank pinv cholesky` computed by the crate itself (one-sided
Jacobi SVD, Cholesky–Banachiewicz); `udata::eig`: `eig` / `eigenvalues` (EISPACK
`orthes` + `hqr2`). Scala takes the second group from LAPACK, whose bits no pure loop
reproduces, so the fixture pins those on a 2^-20 grid — singular values, solutions,
ranks, sorted spectra — and the first group as raw bits: 236 `la.*` rows added to
`test-data/mat-parity/`, none moved. Singular matrices and non-positive-definite input
are `Err(Error::SingularMatrix)` where Scala throws.

**ADDED — Rust: `groupBy` / `merge` on named tables (Tier 3 phase (f) complete)**

`upath::matresult`: `CsvTable<f64>::groupBy(key, op)`, `groupByOps(key, &[(col, op)])`
and `merge(right, on, how)` with `AggOp` and `JoinType` — Scala's `matResultOps` on
`MatResult`, same group order (first appearance), same join layout, same `_x`/`_y`
suffixes and NaN gaps; aggregates go through `MatD` so they carry the JVM's association
order. `MatResultOpsSuite` and the Rust tests run the same tables to the same layouts.

**FIXED — `groupBy` with per-column ops emits the aggregated columns in header order**

`MatResult.groupBy(keyCol, aggOps: Map[…])` used to lay the output out in the `Map`'s
iteration order — insertion order up to four entries, hash order beyond — so a five-column
aggregation's layout depended on the column names. It is now the header order, and an
aggregated column that is not a header is rejected up front (`IllegalArgumentException`)
instead of failing on lookup.

**ADDED — Rust: pandas-style and signal ops (Tier 3 phase (d) complete)**

`udata::pandas`: `idxmin idxmax sort argsort nlargest nsmallest between unique nunique
valueCounts diff diffAxis shift pct_change percentile median percentileAxis medianAxis
describe rolling(window).{mean sum min max std} histogram histogramEdges` — every
ordering under `Ordering[Double]` semantics and every sort stable, as in Scala, so the
results agree bit for bit. `udata::signal`: `polyval convolve correlate` (bit-identical)
and `polyfit` (via `lstsq`). 469 `pd.*`/`sg.*` fixture rows added.

**ADDED — Rust: the `Mat` utility remainder**

`udata::matutil`: `maximum`/`minimum` (matrix and scalar; `Ordering[Double]` semantics, as
in Scala), `sign round powerF hadamard allclose containsNaN exists wherePred nanToNum
ndim toContiguous zipMap`, `mapRows`/`mapCols`/`filterRows`/`applyAlongAxis` over row and
column views, `addToEachRow` … `divEachCol`, `scale`, `repeat`/`repeatAxis`/`tile`,
`vsplit`/`hsplit`/`split` (index and count forms), and `saveCSV`/`writeCsv` through
Java's `Double.toString`. Exact ports; 206 `ut.*` fixture rows pin them bit for bit.

**ADDED — Rust: `MatMathOps` (Tier 3 phase (c) complete)**

`sin cos tan arcsin arccos arctan arctan2 sinh cosh tanh floor ceil trunc log10 log2
sigmoid relu leakyRelu elu gelu softmax logSoftmax dropout` on `MatD`, each spelled as
the Scala spells it — `relu` with `Math.max` semantics (NaN survives, `-0.0` → `+0.0`),
`log2` as `ln x / ln 2`, `softmax` summing with a plain fold after max-subtraction.
`dropout` takes the generator explicitly (`dropout(&mut rng, p)`); the crate has no
global RNG. The exact members are pinned bit for bit in `test-data/mat-parity/` (275
`math.*` rows added, none moved); the transcendental ones on an absolute grid, since the
JVM's intrinsics and Rust's libm differ by 1–2 ulps on up to a quarter of inputs — the
measured table is in `rust/PARITY.md`. The `sigmoid` and `relu` benchmark rows now have a
Rust column.

**CHANGED (numeric, and speed) — `matmulPure` is pinned across languages; `*@` is BLAS by default, like NumPy**

`a.matmulPure(b)` on `Mat[Double]` and `Mat[Float]` is the tiled pure loop whose per-cell
association order is a sequential k-sum from 0.0: **bit-identical to the Rust port and
independent of the machine** — neither runtime fuses `x*y + z`, and the fixture pins 22
matmul rows including transposed-view operands. No BLAS offers that; every one selects
kernels by CPU feature and thread count. It is what fixture generators and the demo pairs
(`jsrc/tprfRunner.sc` ↔ `rust/examples/tprf_runner.rs`) call.

`*@` / `matmul` / `dot` follow `-Duni.mat.blas`, and the default is `os-best`: large
products go to a native BLAS, as NumPy's do (the match-NumPy rule), so their last ulps
depend on the library, its threading and the CPU. `-Duni.mat.blas=pure` makes every `*@`
the pinned loop instead; per call, `matmulBlas` is BLAS whatever the mode. Products below
`uni.mat.blasThreshold` / `blasThinThreshold` (216 / 384 ops; macOS 1728 / 768) take the
pure loop in every mode — the thresholds decide which algorithm runs, so they move last
ulps and are tuning, not contract. Native BLAS is loaded lazily, on the first BLAS call.

The pure loop is not the old one. It is a register-blocked microkernel (`MatmulPure`:
4×4 accumulator blocks over packed panels, a streaming path for short K and narrow
outputs, a 2-D parallel split), tuned on the shapes `Tprf3` actually multiplies rather
than on square benchmarks, and bit-identical to the loop it replaced — the same
sequential k-sum per cell, verified against the fixture at every step. 512³ went
6.5 → 1.4 ms, and the `Tprf3` large rows sit within ~1.2–1.9× of BLAS instead of 2–3×.
Views cost no copy: both operands are read through their strides.

Rust: `MatD::matmul` / `dot` are the pinned loop (BLAS is a build-time feature there,
`--features blas`, which a library cannot switch on for its users), plus `matmulPure`,
`matmulBlas` and `hstack`/`vstack`. Its kernel is the same microkernel with 8-wide panels
— 512³ 2.4 → 1.7 ms, `512×512×8` 0.10 → 0.03 — and reads views in place through their
strides, as the Scala does.

**CHANGED (behaviour) — the mask family is IEEE, matching NumPy**

`gt` `lt` `gte` `lte` `:==` `:!=` on `Mat[Double]` and `Mat[Float]` now compare with the
primitive operators instead of `Ordering`. Two results change:

- **Every comparison involving NaN is false.** `MatD.row(1.0, Double.NaN).gt(0.0)` was
  `[true, true]` and is now `[true, false]`; `m :== Double.NaN` is false everywhere.
- **`-0.0 == 0.0`.** `MatD.row(-0.0) :== 0.0` was false and is now true, and `lt(0.0)`
  on `-0.0` was true and is now false.

Both were artifacts of the default `Ordering[Double]`/`Ordering[Float]` being the
`TotalOrdering`, which ranks NaN above every number and `-0.0` below `0.0`. That is the
right contract for `min`/`max`/`sort`/`argmin`/`argmax` — unchanged — and the wrong one
for a mask, which mirrors NumPy's operators; `jsrc/numpy2mat.sc` already translates
Python's `>` straight to `gt`. Element type decides: `Mat[T]` for other `T` still uses
its `Ordering`.

Masks built from finite values are unaffected, which is every use in the test corpus.

`test-data/mat-parity/` grew 810 mask rows — 27 cases over the ten adversarial arrays
(NaN, −NaN, ±0.0, ±inf, ties) in three orientations including a transposed view — so the
two implementations are now pinned to each other and not only to NumPy independently. No
existing row moved. The rows sit beside ordering rows built from the same inputs, and the
two record opposite rules deliberately: a port that routes masks through its ordering
comparator passes every ordering row and fails every mask row.

**ADDED — Rust: the `MatDOps` indexing surface (Tier 3 phase (c))**

Mask indexing, the `apply` gather family and the `update` write family are ported.

- `MatBool` mirrors `Mat[Boolean]` (not `MatB`, which in Scala is `Mat[Big]`):
  `gt`/`lt`/`gte`/`lte`/`eqTo`/`neTo` and
  `isnan`/`isinf`/`isfinite` produce one; `&`/`|`/`!` combine them (Rust cannot overload
  `&&`); `all`/`any` reduce, with `allAxis`/`anyAxis` keeping the numeric axis
  orientation; `whereMat`/`whereScalar` are `Mat.where`, which is a Rust keyword.
- `m.applyMask(&mask)` reads the true cells as a `1×k` row, as Scala's `m(mask)` does.
- `MatD::intoMut()` returns a writable `MatMut` and **panics if the buffer is shared**,
  which includes any live view; `MatMut::freeze()` returns the `MatD`. `updateAt`, `updateRowAll`,
  `updateRowsCols`, `updateMask`, the `*From` matrix-source writes and `applyRowsIdx`/
  `applyIdxCols`/`applyIdxIdx` complete the surface.

Writing through a view to mutate its parent — legal in Scala and NumPy — is not
reproducible in safe Rust and is recorded in `PARITY.md` as an intentional divergence.
The conversion panics rather than returning a `Result` so that a ported function keeps
the signature its Scala original has.

**CHANGED (output-visible) — LF is the default line terminator, and `uni.println` exists**

`import uni.*` now brings in a package-level `println` that terminates with `\n` rather
than the platform separator, alongside the `eprintln` that was already there. On Windows
this changes the bytes a client's `println` emits.

It shadows `scala.Predef.println` without ambiguity or call-site changes — the parameter
is `Any` with a default, so `println("s")`, `println(42)`, `println()` and `println(a, b)`
all still compile. A file that defines its own local `println` still wins over the import,
so the ~38 scripts carrying that two-line shadow are unaffected until they drop it.

Only the implicitly appended terminator changes. `print` is untouched: `print("a\r\n")`
still emits CR LF, and a progress-bar `\r` still works.

Two supporting changes, since `println` alone does not finish the job:

- `%n` is gone from the sources (19 occurrences across six files, including
  `uni.stats.Tprf3`, which is library code and so emitted CRLF for downstream users
  whatever their own code did). `%n` *is* the platform separator, so only not using it
  fixes it.
- `build.sbt` passes `-Dline.separator=\n` to every forked JVM, converting `println`,
  `%n`, `Console.println`, `PrintWriter.println` and `System.lineSeparator()` while
  leaving an explicitly written `\r` verbatim.

A scala-cli script launched from a `#!/usr/bin/env -S` shebang cannot receive that flag —
there is no way to put a literal LF on that line — so scripts depend on `uni.println` and
on not using `%n`.

**CHANGED (numeric) — a strided `sum` is chunked; views' sums move in the last ulp**

`sum` on a view — transpose, offset slice, stride-0 broadcast — was one sequential
accumulator. It is now the same shape as the contiguous `sumD`: **8 unrolled accumulators
over the logical row-major sequence, `min(MaxSumChunks, rows/8)` row blocks above 65536
elements, partials combined in block order.** One rule now covers every layout; what
differs between a matrix and its transpose is the sequence, not the algorithm.

**A view's sum therefore differs from what earlier versions produced**, and `mean`/`std`
on views inherit that. The contiguous path is untouched, so an ordinary matrix's sum is
unchanged. Both languages changed together and `test-data/mat-parity/` was regenerated;
21 rows moved, all `tsum`/`tmean`/`slicesum`, by 1-2 ulp.

Deliberate, not incidental: the old order could not be improved without moving it, and it
left `sum` on a view 2-3.3x behind NumPy. Now 1.8-6.1x ahead of it, and 10.8-25.8x faster
than before at 2000x2000.

Two thresholds are part of the numeric contract rather than tuning knobs, since each
selects between one block and many: `ParallelThreshold` (4096) for the contiguous form
and `StridedSumParallelThreshold` (65536) for the strided one.

**CHANGED (numeric) — `std(axis)` takes its per-lane mean the way `mean(axis)` does**

The `std` family carried three mean algorithms: whole-matrix `std` took its mean from
`sum`, a contiguous `std(axis)` used a per-lane fold, and a strided `std(axis)`
materialised each lane and routed through `sumD`. The same data gave three answers
depending on shape and layout. One rule now: **the mean `std(axis)` uses is the mean
`mean(axis)` returns.**

A strided `std(axis)` therefore differs from what earlier versions produced; contiguous is
unchanged. Six fixture rows moved, all `tstd1fnv`. No performance cost — the strided path
also stopped materialising a lane per column, so it got faster.

The `std0fnv`/`tstd1fnv` rows existed to pin that difference, which meant both sensitivity
guards were asserting the wart still existed and failed the moment it was fixed. They now
assert the opposite and stronger property: `m.std(0)` and `m.T.std(1)` reduce the SAME
lanes — row k of the transpose is column k of the original — so they must agree bit for
bit whatever the layout.

**PERFORMANCE — both languages now beat NumPy on every benchmarked `Mat` operation**

Nothing in `docs/MatDCheatSheet.md` trails NumPy in either language except `matmul`,
which is a BLAS question rather than a `Mat` one and has no Rust column yet. Nine rows
did, by up to 23x.

On the Scala side:

- `sum`, `mean`, `std`, `variance`, `sum(axis)`, `min(axis)`, `max(axis)`, the order
  statistics and the elementwise family (`abs` `sqrt` `exp` `log`) gained unboxed
  branches that read a `Mat[Double]` of **any** layout through the stride equation.
  Previously only contiguous-at-offset-0 matrices avoided `Numeric`/`Ordering` dispatch
  on erased `T`. `min(axis)`/`max(axis)` were the worst of them, boxing on every layout
  including contiguous.
- The elementwise maps went parallel. That was the larger half: `m + 1.0` was already 6x
  faster than `m.abs` on identical data purely because one used `fillD` and the other did
  not.
- The order statistics went parallel, split by row block.
- The axis family — `sum(axis)`, `min(axis)`, `max(axis)` — splits by LANE (columns for
  axis 0, rows for axis 1), and the column forms hold eight accumulators in registers
  across the row sweep rather than doing a read-modify-write per element.
- `std(axis = 0)` walks two row-major sweeps, means then squared deviations, instead of
  one column-at-a-time double sweep through row-major storage. 8.3x, the largest single
  win here.

A `Rust vs Scala` column was added to the benchmark output for this, because a gap
between the two ports is a signal that one is doing more work rather than that a language
is slower — and the NumPy baseline hides it. `stdAxis` read 2.8x faster than NumPy while
being 6.6x behind its own sibling port; blocking and the lane split closed that to
parity (0.79 -> 0.095 ms).

Ported to Rust, whose `scan`, `sumAxis`, `minAxis`/`maxAxis`, `cummax`/`cummin` and
`stdAxis` were all still sequential or allocating: `scan` splits by row block with the
same order-preserving combine, the axis family splits by lane with the same eight-wide
blocking, `cummax`/`cummin` on axis 0 carry an accumulator array so `out` is written in
row-major order instead of jumping `cols` elements per store, and `stdAxis` reads each
lane in place rather than materialising it into a `Vec` first.

**All of these are bit-preserving**, so `test-data/mat-parity/` is unchanged by them —
unlike the two numeric changes above, which move values on purpose. Two properties do the
work: an extremum is associative and commutative under a total order, so chunking cannot
move it, and the block combine runs in block order replacing only on a strictly better
value, which preserves first-occurrence tie-breaking for `argmin`/`argmax`. Splitting the
axis sums by lane leaves each lane's accumulation order intact; splitting them the other
way would not. Verified byte-identical over 1896 cells spanning four element types, five
layouts, eight shapes, NaN/signed-zero/infinity values and empty shapes with their
exception types.

Two behavioural edges are preserved rather than optimized away: the fast path declines
when the caller supplied an `Ordering` other than `TotalOrdering`, and empty matrices
fall through to the general path so their asymmetric exception behaviour is unchanged.

Against NumPy at 1000x1000, worst rows before and after:

| row | Scala | Rust |
| :--- | :--- | :--- |
| `sum0@bcast` | 23.0x slower → 2.3x faster | 3.2x slower → 2.8x faster |
| `sum0@transposed` | 18.7x slower → at parity | 4.1x slower → 4.4x faster |
| `max1` | 9.3x slower → 1.7x faster | 2.3x slower → 2.7x faster |
| `max` | 8.6x slower → 1.6x faster | 2.4x slower → 2.6x faster |
| `min0` | 6.6x slower → 1.7x faster | 2.9x slower → 1.9x faster |
| `argmax` | 3.4x slower → 2.0x faster | 2.0x slower → 2.8x faster |
| `sqrt` | 2.4x slower → 3.8x faster | already ahead |
| `std0` | 2.3x → 18.8x faster | 1.6x → 2.8x faster |
| `cummax0` | already ahead | 1.3x → 3.4x faster |

Five thresholds now exist across the two languages and are not interchangeable. Two are
NUMERIC CONTRACT, because each selects between one block and many and so changes the
answer: `ParallelThreshold` (4096) for contiguous sums and `StridedSumParallelThreshold`
(65536) for strided ones, both mirrored in the Rust port. Three are tuning and may be
retuned per language: 65536 for elementwise maps and the order statistics, 524288 for the
axis-sum lane split, where a thread gets a strided slice rather than a contiguous run and
has to repay the lost locality in cores.

**FIXED — the Rust port's order statistics follow `Ordering[Double]`**

`min`/`max`/`argmin`/`argmax`/`cummax`/`cummin` in the Rust `MatD` compared with `<`/`>`.
`Ordering[Double]` is `TotalOrdering`, i.e. `java.lang.Double.compare`: **NaN ranks above
every number**, so `max` of a lane containing NaN is NaN rather than the largest ordinary
value, and **`-0.0 < 0.0`**, so `min(0.0, -0.0)` is `-0.0` and argmin moves off index 0.

`NumPyRNG.uniform(-1e6, 1e6)` produces neither value, so all 427 parity rows passed while
this was wrong. The fixture gained 330 `adv/` rows over ten adversarial arrays in three
orientations, and both suites assert that count separately.

Use `udata::mat::java_double_compare`, not `f64::total_cmp`: the latter implements IEEE
totalOrder and places **-NaN below -Infinity**, where `doubleToLongBits` canonicalises
every NaN so the JVM ranks them all highest. The `negnan` rows separate the two.

**ADDED — Tier 3 phases (a) and (b) of the Rust port: the `Mat` core**

`udata::mat::MatD` gains the **strided view model** (`transpose`/`T`, `slice`,
`broadcastTo`, and the fragmented-layout materialisation `Internal.create` performs),
broadcasting arithmetic, the `apply*` gather family, `reshape`/`ravel`/`matCopy`; plus
`udata::mataxis` (`sumAxis` `meanAxis` `minAxis` `maxAxis` `stdAxis` `cumsumAxis` `cummax`
`cummin` and the four `rowSums`-style shorthands) and `udata::vecexts` (`CVecD`/`RVecD` as
newtypes over `MatD` with `Deref`, standing in for Scala's `<: Mat[T]` opaque-type bound).

`MatD` carries Scala's own `(transposed, offset, rs, cs)` descriptor rather than
materialising views, because the layout selects the summation algorithm: a contiguous
matrix gets the chunked `sumD`, a view gets a sequential fold, and the two differ in the
last ulp. Materialising would silently pick the chunked order where Scala picks the
sequential one. The parity fixture grew from 130 to 757 rows to pin this, in aspect-ratio
pairs, since whether a slice is materialised flips with the parent's shape.

**ADDED — one command regenerates every benchmark table**

```bash
cd rust && cargo build --release --bin bench_mat --bin bench_tprf3 && cd ..
sbt "runMain uni.apps.BenchAll"
```

`uni.apps.BenchAll` runs `MatBench` and `Tprf3Bench` across NumPy, Scala and Rust and
prints finished markdown for all four tables. New: `BenchRunner` (shared interpreter
discovery, binary staleness checks, output parsing, table emission), `MatBench`,
`BenchAll` and `rust/src/bin/bench_mat.rs`; `py/bench.py` rewritten to match; `make bench`
gained `--release`.

All three halves must keep the same row labels, sizes, warmup/iteration counts and input
generator — the label is the join key. The previous two-script manual merge had them
drawing inputs from different generators (`MatD.setSeed` is PCG64, `np.random.seed` is the
legacy MT19937) with different iteration counts.

Coverage grew past the original list — `log`, `sqrt`, `argmax`, `mean0`, `min0`, `max1`,
`std0`, `cumsum1`, `cummin1` — and gained a second table over **layouts**. Widening it
paid immediately: `min(axis)`/`max(axis)` had never appeared in any table and turned out
to be 6.6x and 9.3x behind NumPy, boxing on every layout. NumPy's `M.T` and `M[1:]` are views exactly as
`MatD`'s are, and NumPy's reductions are flat across them (`sum` 0.127 → 0.128 ms) where
ours are not (0.040 → 0.422 Scala, 0.033 → 0.424 Rust); `sum(axis=0)` on a transposed view
is 19× behind NumPy on the Scala side. Rows the Rust port lacks print "—", so the table
doubles as a coverage report against `rust/PARITY.md`.

**BREAKING — `posixAbs` and `posixRel` are `private[uni]`, the deprecation removed**

v0.16.0 deprecated them with the note that `private[uni]` was the destination and removal
never was. This is that narrowing. They stay alive underneath the public API forever, since
they are the engine behind `Path.posix`/`Path.relpath` and the resolution machinery -- what
changes is only that the outside can no longer name them.

Source-breaking in principle, but a survey of the working script corpus and of `jsrc/` found
**no caller outside the library**; every in-repo user is `package uni`, which `private[uni]`
still admits. Side benefit: the twelve deprecation warnings that appeared on every compile
are gone, which was most of the noise in the build output.

## v0.16.0 — 2026-08-11

**0.16.0, not 0.15.2.** `versionScheme := semver-spec` is declared, and under 0.x the
MINOR position acts as MAJOR -- so a release that removes public API and changes output
bumps it. This one does both: `ChronoParse` and `parseDateChrono` are gone; `hash64`
returns a different value for any file of 64 bytes or more; `relpath` returns a relative
path where it returned an absolute one; `toString` rejects a pattern it used to accept
(capital `Y`); `posx` strips every trailing separator rather than one; `standardizePath`
resolves against the config's working directory rather than the JVM's; `DateFormat`
renders month names in English regardless of locale; file timestamps render in UTC where
they rendered in system-local time; `Path.weekDay` returns an `Int` rather than a
`java.time.DayOfWeek`; every line reader preserves an interior carriage return where it
used to discard it; the six `lastMod*` alias spellings are gone; the `*Iter` traversal
methods are lazy and no longer sorted; `newerThan`/`olderThan` compare in the direction their
names say; and `copyTo` requires its `overwrite` argument and returns `Option[Path]`, with
`File.copyTo(dest)` removed. Bigger than any of those: the date type moved off `java.time`
(below).

Of those, `copyTo` is the only one that fails to *compile* rather than changing behaviour
quietly, which is why it was done that way.

`posixAbs`/`posixRel` are **deprecated as of** this release -- `"0.16.0"` is the `since`
argument of `@deprecated`, not a removal target. They are never to be removed: the plan
is `private[uni]` -- out of the public API, permanently alive underneath it, since they
are the engine behind `Path.posix`/`Path.relpath` and the resolution machinery.


**ADDED — the BadPath family: `Paths.get`/`asPath` are total**

A path string the host filesystem cannot represent (`"a:b:c"`, `"a<b"`, an embedded NUL on
POSIX) no longer throws. It comes back as a member of the **BadPath family**: an ordinary
`java.nio.file.Path` of shape `<absent-drive>:/__uni-BadPath__/<payload>`, where the payload
is the original string encoded with cygwin/MSYS2's own on-disk convention (each rejected
character mapped to its Private Use Area counterpart at `U+F000 + char`, plus `/` → U+F02F so
the whole input stays one name element). `Path.badPathString` decodes it back exactly, which
makes the canonical idiom safe on arbitrary input:

```scala
if "some-file".asPath.isFile then ...          // never throws, whatever the string
val p = "f:/weekly".asPath
if p.isBadPath then println(s"bad path [${p.badPathString}]")
```

`uni.Paths.get` and `.asPath` are total *identically* — the latter is a one-line delegation
and client code treats them as interchangeable. The loud alternative is
`java.nio.file.Paths.get`, which uni does not touch.

The family cannot be written to: the root is a drive letter chosen at runtime from the
letters absent from `GetLogicalDrives`, so `Files.write`, `createFile`, `copy` and even
`createDirectories` fail at the driver level — no stray file can appear, even through JDK
calls outside uni's control. Construction is a pure string parse (no `GetFullPathName`, no
drive-cwd probe), and uni's own `exists`/`isFile`/`isDirectory` short-circuit to `false` with
zero OS contact.

Renderings follow MSYS2's namespace split: the POSIX-namespace forms (`posix`, `stdpath`,
`relpath`) decode the payload, as `ls` and `cygpath -u` do; the Windows-namespace forms
(`posx`, `localpath`, `dospath`) stay raw, as `cygpath -m`/`-w` do. Only family members
decode — a real file whose name genuinely holds PUA characters keeps raw renderings, because
those strings get handed to Windows programs and the raw form is the one that works there.
Design, lineage (this revives `vastblue.unifile`'s `PathBad`, fixing its two flaws) and the
deferred parse-side question: `docs/PathProviderDesignNote.md`.

**ADDED — `uni.cli` in Rust, and six matched demo pairs that are also parity tests**

The Rust port gains `eachArg`/`showUsage` and the argument cursor (`thisArg`, `consumeNext`,
`peekNext`, `nextInt`, `nextLong`, `nextDouble`), with the program name derived from the
caller's *source* file via `#[track_caller]` — the structural analogue of the Scala macro, so
usage messages read `treestat.rs` beside `treestat.sc` rather than naming an executable.

Alongside it, five new demo pairs join `pairProbe`: `treestat`, `pathshow`, `datecalc`,
`bigcalc`, `forecast`. Each is one program written twice — `jsrc/<name>.sc` and
`rust/examples/<name>.rs` — printing **byte-identical output**, so `diff` is a test that
covers what per-method fixtures cannot: composition, and any method with no fixture row.
`datecalc` and `bigcalc` use fixed inputs and no filesystem, so their output is identical on
any machine on any day. Catalogue and technique: `docs/DemoPairs.md`.

They immediately earned it, finding an `is_absolute` that applied the Windows root rule under
POSIX rules, a walk fixture row that had pinned NTFS enumeration order as if it were API, and
the two `Big` divergences resolved below.

**FIXED — `sqrt` of a negative and a negative `pow` exponent answer BigNaN in both languages**

`Big(-1).sqrt` and `x ~^ -2` used to throw `ArithmeticException` in Scala while the no-panic
Rust port answered `BigNaN`; neither answer was fixture-pinned, so the divergence was live and
invisible. Scala now adopts `BigNaN` — unrepresentable input travelling as data is the house
style (compare `BadDate`, `BadPath`, `str2num`) — and both cases are recorded in the
big-parity fixture, since an error case nobody records is an error case that can drift.

**FIXED — `isNumeric` is now exactly "`str2num` can parse this"**

It answered a third question that matched neither of its callers: `validNumChar` admitted `$`
and `,`, which routed `"$1,234.56"` into a strict branch whose patterns could not accept a
currency-with-grouping shape, so it reported `false` for a string `str2num` parses happily —
while the CSV loaders' own type sniffing stripped the `$` and called the same string numeric.
`isNumeric` now delegates (`!isBad(str2num(col))`), so the two cannot disagree, and
`getMostSpecificType` gets its own predicate for the decorated shapes it alone parses (`5K`,
`(100)`, trailing `%`). The `NumPattern1..4` regex set that only ever approximated `str2num`
is gone, along with its hand-rolled Rust equivalent. Fixture rows move accordingly: currency
and grouping shapes to `true`, the decorated shapes to `false`.

**BREAKING — path comparisons fold case only where the platform folds, and every
relative form absolutises**

Three related repairs to the path machinery, all mirrored in the Rust port and
pinned by the regenerated `path-parity` fixture:

- **Case-folding is a context property** (`PathsConfig.caseFold` /
  `PathContext::case_fold`), not a hard-coded behavior: Windows and macOS fold
  (their default filesystems are case-insensitive), Linux compares exactly, and
  synthetic configs follow the *simulated* platform so fixtures stay deterministic
  on any host. The unconditional fold in `relpath`'s cwd test relativised
  `/home/User/x` against a cwd of `/home/user` on Linux — a different, legal
  directory — silently pointing callers at the wrong tree. `samePathString` and
  `UPath::relativize` consult the same flag (Java's own `relativize` is
  case-insensitive on `WindowsPath` and exact on `UnixPath`).
- **Every relative form resolves against the config working directory**, not just
  bare filenames: `a/b` staying relative while `bare.txt` absolutised was an
  asymmetry with no niche (`posx` normalises without absolutising), and it made
  `Paths.get("a/b")` the one relative-returning constructor — diverging from the
  Rust port's always-absolute `UPath`.
- **Drive-lettered shapes (`X:...`) pass through under either rule set** (the
  pass-through used to be Windows-rules-only). Under POSIX rules a colon is an
  ordinary character, but such strings denote host-absolute paths in every real
  corpus, and resolving them against the working directory produced
  `/munit/test/C:/...` — unparseable on the very hosts that create them. A genuine
  POSIX name like `C:x` is reachable explicitly as `./C:x`.

The pair probe (`jsrc/pairProbe.sc` / `rust/examples/pair_probe.rs`) remains
byte-identical across the change.

**FIXED — six defects repaired Scala-first, mirrored in Rust, all fixture-pinned**

The parity audit turned up quirks that were at first ported bug-for-bug; on review all
were judged genuinely wrong and repaired on the Scala side, with the Rust port moving
in lockstep:

- `str2num`: the leading-junk strip made `"%50"` parse as `50` (the `%` went as junk,
  so no percent divide) while `"50%"` was `0.5`, and let `"E5"` read as `5`; the
  global `%`-removal made `"5%5"` parse as `55`. Now: `$`/`,` are decoration anywhere,
  `%` is one *trailing* suffix, a leading `+` parses as a sign, anything else is BigNaN.
- `NumPattern2` gained the `(?i)` the other suffix patterns have: `1.5e5%` classifies
  like `1.5E5%` (`str2num` could always parse both, so the two disagreed).
- `getDuration` carries its sign on the largest **nonzero** unit: −5 hours used to
  report `(0, 5, 0, 0)` — indistinguishable from +5 hours.
- `numStr` blanks the minus of ANY all-zero rendering, before the suffix: `-0.000`
  (dec 3) and `-0.00%` no longer keep a sign on a zero. And abbreviation is by
  magnitude, so `-2.5e9` renders `-2.50B` instead of full-width.
- `getMostSpecificType`: the `length < 7` guard meant `"1/2/24"` could never be a
  date (now `< 6`) — and a regression from the SmartParse migration is fixed: with
  `parseDate` no longer throwing, the vestigial `Try(..).getOrElse` returned the
  **BadDate sentinel as a DateTime** for every unparseable longer string; the String
  is restored explicitly.

**ADDED — `Big.round(MathContext)` on both sides, and the BigUtils surface in Rust**

`Big` gains `round(mc)` — `java.math.BigDecimal.round` semantics, BigNaN-propagating
like `setScale` — closing the gap accounting code (`QuaxMerge`) had to work around
with `toBigDecimal`. The Rust `Big::round(precision, mode)` matches, including the
carry case (`999.9` at precision 3 is `1.00E+3`, not `1000`). `udata::bigutils` (new
Rust module) ports `numStr`/`numStrPct`/`num2string` + `NumFormat`, `str2num`,
`isNumeric`, `isBad`/`orBad` and `big2double`; `numStr` reproduces Java's
`%f` contract exactly (shortest decimal digits of the double, rounded half-up), and
`isNumeric`'s four regexes are ported as character scans. Two authoring accidents in
those regexes are **repaired** (Scala-first, then mirrored): pattern 3 gains the `(?i)`
pattern 1 always had, so a single-digit `5k` classifies like `5K`; and pattern 4's
decimal point is escaped — the bare `.` matched *any* character, so `12,34E+5` and
`12$34E+5` read as numeric. The dead `'/'` half of the double-minus guard is also
gone ('/' was never a validNumChar). Columns whose cells include lone
lowercase-suffixed digits may now infer as numeric where they inferred as text.
289 new `big-parity` rows pin all of it — parity item 3.

**BREAKING — the difference family is zone-free: the `ZoneId` parameters are removed**

A difference between two local datetimes is field arithmetic: no timezone can
legitimately affect it. `secondsBetween`, `minutesBetween`, `hoursBetween`,
`daysRounded`, `elapsedDays`, `secondsSince` and `getDuration` nevertheless routed
their operands through `atZone(zone).toInstant`, which imported DST artifacts into
results the arguments fully determine: wall-clock 01:30 and 03:30 on a US
spring-forward day answered one hour apart instead of two — a fact about Denver, not
about the datetimes. The `zone` parameters (and the zone-taking overloads) are gone;
every function now computes over the local fields. Behaviour changes only for
system-zone calls whose operands straddled a DST transition, and only by the
transition amount. Callers who mean instant arithmetic should use the `Instant`
overload of `secondsBetween`, which is unchanged. `whenModified` also moves from the
system zone to UTC, consistent with `Path.lastModifiedTime` (UTC since earlier in
this release) and the Rust port. No caller in uni or the `/opt/ue` corpus passed a
zone; the date-parity fixture values are unchanged (they were generated at UTC,
which the naive arithmetic equals by construction).

`getMillis()` moves the same way: it read the fields at the system zone, now at UTC,
making it the exact inverse of `epoch2DateTime(_, UTC)` (new `getmillis` fixture
rows pin it, and the Rust port gains the same function). Callers that meant "the
physical instant of this local wall time" must now say so —
`d.toLocalDateTime.atZone(ZoneId.systemDefault).toInstant.toEpochMilli` — because
that conversion genuinely depends on the zone. The corpus had two such callers
(fidPdf2txt stamping mtimes, grafByDate feeding a locally-rendered JFreeChart axis),
both updated to the explicit form; ordering-only uses are unaffected (the shift is
constant).

**RUST — the `TimeUtils` surface is ported: the clock, the between/duration family, `quikDate`, and file age**

`utime::timeutils` (new module) ports `now`, `yesterday`, `nowUTC`, `secondsBetween`,
`secondsSince`, `minutesBetween`, `hoursBetween`, `daysBetween`, `daysRounded`,
`elapsedDays`, `getDuration`, `endOfMonth`, `quikDate`, `quikDateTime`,
`monthAbbrev2Number`, `whenModified`, `ageInMinutes` and `ageInDays` — parity item 2.
The pure parts are pinned by 71 new `date-parity` rows (between/duration at UTC with
both directions, sub-second floor-vs-truncate cases, a <24h cross-midnight span, leap
and epoch crossings, and a US DST gap that at UTC must not matter; every pre-existing
row regenerated byte-identical). Differences are documented rather than silent: the
functions are zone-naive (`std` has no tzdb) and so match Scala's explicit-UTC forms;
the clock is UTC where Scala's `now` is local wall time; `nowZoned` has no port; and
the strict `quik*` parsers answer `BAD_DATE` where Scala throws.

**RUST — the closed-form Tprf3 entry points are ported: `tprfClosedForm`, `plsClosedForm`, `pls1Fit`, `forecast3prf`**

The `t3prf` module predated Scala's closed-form additions; the parity review
(`rust/PARITY.md`, new) caught the gap. All four are now ported with the Scala
spellings (the crate naming contract), `Pls3prfModel.predict` takes a raw row and
returns NaN on a wrong-length row where Scala throws, and the `tprf3-parity` fixture
grew `closed`/`pls` rows — appended, with every pre-existing row keeping its
original platform-generated value (a full regeneration on Windows would have
re-stamped 634 OOS lines with ~1e-15 drift). `Error` gained an `InvalidInput`
variant for the NaN-input and unknown-procedure refusals.

**ADDED — two pallet-era globals join the scripting surface**

Migrating the `/opt/ue` corpus off `vastblue.pallet`/`vastblue.unifile` surfaced two
functions that scripts call constantly and uni had no spelling for:

- `getLimitedStackTrace(using e: Throwable): String` -- the string-returning sibling of
  `showLimitedStack`, with the same client-frames-only filter. The `using` parameter
  matches the `vastblue.file.Util` signature, so `catch { case e: Exception =>
  getLimitedStackTrace(using e) }` ports unchanged.
- `execLines(cmd: String*): LazyList[String]` -- already implemented in `Proc`, was
  `private[uni]`; now public and exported from `uni.*`. Same lazy semantics as the
  pallet-era global of the same name.

Neither touches the Rust parity surface: `ProcUtils` and stack-trace helpers were never
part of the ported 92.

**FIXED — divergences caught by the new cross-language pair probe**

- `jsrc/pairProbe.sc` + `rust/examples/pair_probe.rs`: both halves build the same tree with the
  same fixed mtimes, run the same ~50 operations, and print diffable `op/key/value` lines. This is
  the "matched pair of scripts" idea -- fixtures pin one method at a time, so a method without a
  fixture was pinned by nothing, and that is exactly where all three catches came from.
- **RUST BUG -- `canRead` and `canExecute` answered `false` for every directory.** Java's checks
  are ACL checks, true for a readable, traversable directory; the port asked `File::open` (fails
  on a Windows directory) and `isFile()`. Now: directories answer via `read_dir`, and `canExecute`
  on Windows answers `exists()` -- an approximation Java's ACL check can beat only for a file
  whose ACL explicitly denies execute.
- **BREAKING (Scala) -- `mkdirs` over a name occupied by a file returns `false` instead of
  throwing.** `Files.createDirectories` threw `FileAlreadyExistsException` there, which made the
  `Boolean` decorative: success returned `true` and every failure threw, so `false` was
  unreachable. The Rust port already had the re-check semantics; its doc claimed the Scala did
  too, and the probe showed the claim false. The Scala now matches its own documentation.
- **Documented, not changed:** on a refused overwrite `copyTo` throws in Scala and returns `None`
  in Rust -- the port's error shape is values, not panics. The probe pins this as its one designed
  difference.
- The probe also **confirmed** parity where nothing had: `lastModifiedYMD`/`weekDay`/
  `weekDayName`/`epoch2DateTime` render identically, `renameViaCopy` status codes, `renameToOpt`
  collision handling, `realPath` on a missing child, `length`/`isEmpty` on missing files, and
  `write`/`writeLines` roundtrips -- 53 of 54 lines byte-identical.

**DOCS — the Rust crate gets its introduction**

- The README's "Rust companion crate" section was three releases stale: it still named the
  crate `t3prf` and described only the numerics, while the port had grown to the whole
  path/time/decimal surface. Rewritten as the crate's actual introduction -- the naming
  contract, module coverage, the nine parity fixtures and the probe pair -- with every count
  verified against the audit rather than asserted.
- New `rust/README.md` for anyone landing in the crate directly: the contract, a module
  table, the parity methodology and its regeneration warning, build lines, and pointers back
  to the per-area Scala docs.

**BREAKING — the generic-named deprecated members are removed too**

- Gone: `Path.name`, `Path.file`, `Path.text`, `JFile.name`, `JFile.path`, `String.path` and
  `String.toPath`. Replacements: `last`, `asFile`, `contentAsString`, `asPath`. The compiler
  had already proven all 503 `vast`+`apps` sources clean of them (a `-deprecation` clean
  compile shows zero warnings), and grep could not: it counted 598 "uses" of `.name`, every
  one a different receiver.
- **New `JFile.asPath`** (and its Rust identity alias), completing the conversion square with
  `Path.asFile` and `String.asPath` -- also what the migration rule `.path -> .asPath` needs
  to land on for a `File` receiver.
- The `jsrc` script corpus (935 uni_3 scripts) is migrated per-script by
  `applyMigrations.sc`, whose rule table gained the missing rules: `.lcname`, `.trimmedLines`,
  `.toPath`, and `.text` (the last with an XML caveat -- `NodeSeq.text` is not a file read).
  Scripts still using the removed members fail loudly at compile and migrate on touch, which
  is the corpus's established mechanism.

**BREAKING — the 0.9-era deprecated members are removed**

- Gone: `basename`, `lcbasename`, `lcname`, `lcsuffix`, `suffix`, `trimmedLines` (both the
  `Path` and `JFile` extensions), `Big.BadNum`, `Big.BigZero`, and
  `FastCsv.autoDetectDelimiter` with its tests. Replacements: `baseName`, `baseName.lc`,
  `last.lc`, `ext.lc`, `ext`, `lines`, `BigNaN`, `Big.zero`, `uni.io.Delimiter.detect`.
- None of these exist in the Rust port -- deliberately -- so their removal makes the two API
  surfaces genuinely identical rather than Scala carrying a deprecated surplus.
- **Two measurement findings from the sweep, worth more than the sweep:**
  - A clean `-deprecation` compile of the entire `vast`+`apps` corpus produced **zero**
    warnings for any uni-deprecated member: every apparent grep hit was a *different* API --
    pallet's (`vastblue.*`), a local extension (`TaxFile.lcname`, `ScalaSource.suffix`), or a
    class's own member (`Link.basename`). Grep counted 598 "uses" of `.name`; the compiler
    counted zero.
  - **Scala 3 `export` aliases silently drop `@deprecated`.** `BadNum` was re-exported from
    `object Big`, so its 20+ real call sites never produced a single deprecation warning in
    the years it was deprecated. An export-aliased deprecation reaches nobody.
- 24 call sites rewritten across 15 files (1 in `apps`, 14 `jsrc` scripts), each first
  verified to resolve to uni -- scripts on `pallet_3`/`unifile_3`, files with local shadows,
  and the self-referential `applyMigrations.sc` rule table were excluded. Two rewrites were
  applied and then reverted when compilation proved the receivers were vast's own types.
- Not removed: the class-2 generic names (`name`, `file`, `text`, `path`, `toPath` --
  compiler-proven unused in the sbt corpus but unmeasured in scripts), and
  `posixAbs`/`posixRel`, whose planned end state is `private[uni]`, not removal.

**RUST — the crate is `uni` now, not `t3prf`**

- With the port complete, the old name described one module of six. `Cargo.toml` renames the
  package and lib to `uni`, every test/example/bench import moves from `use t3prf::` to
  `use uni::`, and the docs drop their "currently named" apology. Done **before** any release
  or external consumer exists, which is the only cheap moment to do it.
- The `t3prf` *module* keeps its name -- it genuinely is the Kelly-Pruitt 3PRF estimator, and
  `uni::t3prf::...` reads correctly. Nothing about its API changed.

**RUST — `Big` ported, and with it the last four loaders: the audit reads 92 of 92**

- `udata::big` is a hand-rolled arbitrary-precision decimal with `java.math.BigDecimal`
  semantics -- base-10^9 limbs, no dependency, which was the choice made for accounting
  exactness over convenience. `loadMatBig`, `loadMatB`, `loadSmartBig` and `readCsvB` follow
  as thin wrappers, with `CsvCell for Big` making the BigNaN sentinel the missing-cell value
  (unlike `i64`'s lossy zero). `eachPath` followed as an alias of `pathsIter().for_each` --
  in Rust it scopes nothing (the iterator closes on drop), but a ported line compiles
  unchanged, the same contract as `asFile`. **The audit reads 92 of 92: every `Path`
  extension method has a Rust counterpart under the same name.**
- **The rule nobody documents, found by probing rather than reading:**
  `scala.math.BigDecimal(String)` never rounds at construction -- a 35-digit literal keeps 35
  digits and carries `MathContext(35, HALF_EVEN)`, i.e. `max(34, literal digits)` -- and every
  operator applies the **left operand's** context to the exact Java result. The first
  implementation assumed textbook DECIMAL128-everywhere and failed 22 of 335 fixture rows;
  one probe printing `.mc` exposed the real rule, and encoding it fixed all 22 at once.
- What the fixture pins beyond arithmetic: division's preferred-scale and trailing-zero
  stripping (`2.50 / 0.25` is `10`, not `10.00...`), `sqrt`'s exact-result scale (`2.25` ->
  `1.5`), `toString`'s scientific-notation thresholds, `toInt`/`toLong`'s low-order-bits
  truncation (`1e40.toLong` is `-5047021154770878464`, ported because callers compiled
  against it), Java's `Double.toString` layout on the `from_f64` path, the `$`/`,`/`%%`
  parse grammar, and the sentinel surviving every operation by short-circuit. 335 rows,
  `java.math.BigDecimal` as transitive oracle, generated by `BigParityGen`.
- The committed loader CSV deliberately contains `$2,000.00` **unquoted**, so the comma
  splits it -- padding, missing cells and the currency grammar are pinned in one file.
- Divergences, documented and loud rather than silent: Scala throws on `sqrt` of a negative
  and on a negative `pow` exponent; the no-panic port answers BigNaN, and the fixture records
  neither. What is NOT ported: the wider `Mat[Big]` arithmetic surface -- this is the type and
  the loaders, not the matrix algebra.

**RUST — `SmartParse` ported: the whole of `uni.time` now has a Rust counterpart**

- `utime::smartparse` -- `parseDateSmart` reads a date string of unknown format or answers
  `BAD_DATE`, total by contract, with `classify`, `numericDateOrder`, `parseDate` and the
  `*With` configured forms beside it. No regex engine and no date crate: the Scala's five
  regexes became character scans, `java.text.Normalizer` became a whitespace-and-fullwidth
  fold, and `DateTimeFormatter.ISO_DATE_TIME` a hand ISO reader.
- **Ported faithfully, warts included.** The ISO fast path is dead in both languages -- the
  dispatcher never answers `ISO8601`, so an ISO string travels the YMD token path and
  fractional seconds drop to `nano = 0`. The 2-digit-year split at 30 and the edit-distance-1
  month fuzzing are reproduced, not repaired. One divergence is documented rather than hidden:
  a typo within distance 1 of two months resolves by unspecified `Map` order in Scala and by
  calendar order in Rust; the fixture pins only unambiguous typos.
- The dynamically-scoped `timeConfig` becomes an explicit `TimeConfig` parameter -- Rust has no
  dynamic scope, and an implicit global would un-Rust the API for no fidelity gain.
- Pinned by `test-data/smartparse-parity/`: **539 recorded answers**, generated by
  `SmartParseParityGen` (in the *test* tree, uniquely -- its corpus is `TestDates`) from the
  shared date corpus plus one input per documented trap, under all four day/month-order
  configurations for the ambiguous cases. `!bad` refusals are recorded too: what does not
  parse is pinned as hard as what does. Checked by `SmartParseParitySuite` (Scala) and
  `smartparse_parity.rs` (Rust); the Rust side reproduced all 539 on its first run.

**RUST — the audit table is closed: 87 of 92, and nothing silent remains**

- Five alias spellings added so a line ported from Scala compiles untranslated: `parentPath` and
  `parentFile` (≡ `getParentPath`; Rust has one path type), `local` (≡ `localpath`), `abspath`
  (`toAbsolutePath.normalize`, distinct from `abs` which consults the filesystem and returns a
  string), and `pathsTreeIter` (≡ `walkIter`). Each is a one-line forward under the
  CamelCase-means-parity rule.
- **The last silent divergence is now loud.** `Charset::by_name` returned UTF-8 for *any*
  unrecognised name, so `lines("Shift_JIS")` decoded properly in Scala and silently mis-read as
  UTF-8 in Rust. It now returns `ErrorKind::Unsupported` for a name it recognises as a real
  charset it has no tables for -- the Shift_JIS/EUC/GB families, Big5, UTF-32, ISO-8859-2..16,
  windows-125x, KOI8, EBCDIC, ISO-2022 -- and keeps the UTF-8 fallback only where the Scala has
  it too, for names `Charset.forName` would also reject. Free of breakage: `by_name` had no
  production callers, the Rust API taking `Charset` values directly.
- What remains unported is exactly: the four `Big` loaders (blocked on `Big`), `eachPath`
  (Scala-only by design; Rust's `DirIter` closes on drop), and `SmartParse`.

**BREAKING — `copyTo` returns `Option[Path]`; a refused overwrite is `None`, not an exception**

- `Some(dest)` when the copy happened, `None` when `overwrite = false` and `dest` exists -- which
  is the shape `renameToOpt` already had, and the answer the Rust port already gave, so the two
  languages now agree and the pair probe's outputs are **byte-identical** with no designed
  difference left.
- Nearly free in practice: every production call site in the corpus (20 across `apps`, `jsrc`,
  `vast`) discards the return value; the only binding uses were one test line and the probe.
- Detected by catching `FileAlreadyExistsException` rather than by an `exists` pre-check, so
  there is no TOCTOU window -- the same reasoning as the Rust side's `create_new`.
- Real I/O failures (permissions, disk) still throw in Scala. In Rust they fold into `None` with
  `try_copyTo` carrying the reason; that residual is inherent to a port that never panics, and it
  is now the *only* error-shape difference in the mutation family.

**BREAKING — `newerThan`/`olderThan` now compare in the direction their names say**

- `a.newerThan(b)` was true when **b** had the larger `lastModified` -- inverted, in both
  languages, with the Rust port faithfully reproducing the inversion. Flipped together, so
  `a.newerThan(b)` now asks whether *a* is newer, and `olderThan` likewise.
- The caller survey is why the flip was safe: the only extension callers in the corpus
  (`manifestClasspath`, twice: `val ojStale = ij.newerThan(oj)`) read as if the name were true,
  so they were silently backwards and are silently corrected. The other two candidates
  (`RouteTripReport`, `sclaunch.sc`) had each written their **own local `newerThan`** with the
  name's semantics rather than use the extension -- independent evidence for which direction is
  the expected one.
- Direction was never pinned in either language, which is how it survived: the only tests
  asserted `false` for non-files, which both directions satisfy. Now pinned by a mirrored pair --
  `PathExtsSuite` and `rust/tests/upath_times.rs` -- and by the `newerThan`/`olderThan` lines of
  the pair probe.

**RUST — the method named `parent` was implementing a different Scala method**

- `UPath::parent` was documented, in its own doc comment, as `PathExts.getParentNonNull`. So the
  API audit matched it to Scala's `parent` **by name** and reported the pair as ported while the
  semantics differed -- and `PathParityGen` records no parent method at all, so nothing tested it.
  A name match counted as parity for the whole life of the port.
- Renamed to `getParentNonNull`, with `parent` and `getParentPath` added beside it. Free of charge:
  there were **zero** `UPath::parent()` call sites -- the one apparent hit was
  `std::path::Path::parent` on a `&Path` cursor inside `realPath`.
- **The three then turn out to coincide in Rust, structurally.** Scala's three differ only for a
  *relative* `java.nio.file.Path`: `getParentNonNull` falls back to self, `parent` absolutises,
  `getParentPath` absolutises only as a fallback. A `UPath` is resolved against its context when
  constructed and is therefore always absolute, so no relative input exists to distinguish them.
  All three names are kept so a ported line reads unchanged.
- That was found by writing the test, not by reading: the first version asserted the Scala
  behaviour and failed, because `resolve(ctx, "loneName.txt")` yields
  `/home/tester/loneName.txt`. The doc comments written minutes earlier claimed a difference that
  cannot occur, and were corrected.
- Pinned by `rust/tests/upath_parent.rs`, which asserts the agreement rather than leaving it
  implied -- including the premise that a `UPath` is always absolute.

**BREAKING — the six `lastMod*` alias spellings are removed**

- Gone: `lastModSeconds`, `lastModMinutes`, `lastModHours`, `lastModDays`, `ageInDays` and the
  already-deprecated `lastModSecondsDbl`, from both the `Path` and `JFile` extensions. Each was a
  one-line forward to the `*Ago` method of the same name.
- Use `lastModSecondsAgo`, `lastModMinutesAgo`, `lastModHoursAgo`, `lastModDaysAgo`. `ageInDays`
  was `lastModDaysAgo` under a name kept for pallet compatibility.
- **Nothing is lost**: no alias had behaviour of its own, which is also why the Rust port never
  carried them. Removing them closes that group of parity exceptions by deleting the difference
  rather than by porting names -- 6 of the 18 unported methods were this one issue.
- `uni.time.TimeUtils.ageInDays(File)` is **untouched**: a standalone function taking an argument,
  not one of these extensions.
- 41 call sites rewritten across 13 files -- 4 in `/opt/ue/apps`, 6 `/opt/ue/jsrc` scripts, 2 in
  `/opt/ue/vast`, and this repo's own suite. Verified: `/opt/ue` compiles (200 `vast` + 303 `apps`
  sources) and all six edited scripts compile under scala-cli, which matters because they pin
  `uni_3:0.16.0` and therefore see the removal.

**BREAKING — the `*Iter` traversal methods are now genuinely lazy**

- `filesIter` was `files.iterator` and `pathsIter` was `paths.iterator`, over an already-listed,
  already-sorted `Seq`. `pathsTreeIter` was `Files.walk(p).iterator.asScala.toSeq.sortBy(...)`.
  All three were eager collections wearing an `Iterator` type, so the name promised something it
  did not deliver.
- That is not cosmetic. On a USB or network directory with thousands of entries an eager listing
  yields nothing until the last entry arrives, which is the difference between usable and not.
- Now backed by `Files.newDirectoryStream` and a lazy `Files.walk` stream, yielding as the
  filesystem returns entries. **They no longer sort**, because sorting requires the complete
  listing -- the two properties are mutually exclusive, and now each spelling provides one:
  `paths`/`files`/`pathsTree` for canonical order, `pathsIter`/`filesIter`/`pathsTreeIter` for
  latency.
- They return `Iterator[Path] & AutoCloseable` and hold an open handle. Exhausting closes it;
  abandoning does not. **New `eachPath(f)`** applies `f` to each entry and closes even if `f`
  throws -- the safe form, as `withLines` is beside `linesStream`.
- `paths` is now built on the same `newDirectoryStream` iterator instead of `File.listFiles`,
  which materialised a `File[]` only for every element to be converted straight back to a
  `Path`. One pass and one collection, then the sort. `paths`/`files` keep `Seq` and their
  canonical order -- a sorted listing has to be complete, so lazy access stays with the
  `Iter` spellings.
- `pathsTree` keeps its sorted contract, now as `Using.resource(pathsTreeIter)(_.toSeq.sortBy(...))`.
  Parent-before-descendant never needed the sort: `Files.walk` is depth-first pre-order, so the
  sort only ever ordered siblings, contrary to what the old comment claimed.
- **RUST:** new `pathsIter`/`filesIter` over `read_dir`, lazy and handle-releasing on drop.
  `walk()` changed from an alias of `pathsTree` (sorted `Vec`) to an alias of `walkIter` (lazy),
  matching Scala -- otherwise the same line means different things in the two languages.
- `test-data/walk-parity/` was unaffected: it pins `paths`, `subdirs`, `subfiles` and `pathsTree`,
  all of which keep their order. Laziness is pinned separately by `uni.LazyTraversalSuite` and
  `rust/tests/upath_lazy_walk.rs`.

**FIXED — a charset wider than one byte garbled every line it read**

- `lines("UTF-16BE")` returned the raw bytes with embedded NULs, not text. The byte-oriented
  reader splits on `0x0A` before decoding; in UTF-16 that byte is half of a code unit, so each
  line arrived with an odd byte count, the strict decoder rejected it, and the reader's Latin-1
  fallback handed back the bytes. `contentAsString(UTF_16BE)` was always correct, which is what
  made the reader look fine.
- Wide charsets now decode the whole file and split the text. Selected by a general predicate --
  does a newline encode to the single byte `0x0A` in this charset -- so UTF-32 and the EBCDIC
  family are covered by the same branch rather than by a list of names.
- **The cost is laziness**, unavoidably: a byte-level split cannot find a terminator that is not a
  whole byte. Single-byte and UTF-8 charsets still stream exactly as before.
- **RUST:** `Charset` gains `Utf16`, `Utf16Le` and `Utf16Be`, with `Utf16` taking its byte order
  from a BOM and consuming it, defaulting to big-endian -- matching the JVM. `encode` emits a
  big-endian BOM for `Utf16` and none for the explicit forms, again as Java does. No dependency:
  `String::from_utf16` and `str::encode_utf16` are in `std`.
- Pinned by `uni.CharsetSuite` and `rust/tests/upath_charset.rs`, mirrored case for case.
- **Still divergent, and now documented as such:** the Scala honours every charset the JVM knows,
  while Rust supports UTF-8, Latin-1 and UTF-16 and falls back to UTF-8 for the rest. The Rust doc
  previously claimed `uni` "does the same" -- true only for names the JVM also rejects. This is the
  one silent parity gap left in the port.
- Also corrected: `upath::mutate` still said `copyTo`'s `overwrite` was "not defaulted, unlike the
  Scala where it defaults to `true`". The Scala default was removed earlier in this same release,
  so the comment documented a divergence that no longer existed.

**BREAKING — line readers split on `\r?\n`; an interior carriage return is preserved**

- Earlier in this release cycle the rule was written as "a line-oriented reader removes **every**
  `\r`". That is not the same rule as the split on `\r?\n` the docs also described, and the two
  disagree on two cases: an **interior** CR (`a\rb`) and a **trailing** CR at end-of-file,
  neither of which has a `\n` to pair with.
- The pattern is the rule that shipped, because it is the self-consistent one. Splitting on
  `\r?\n` is what makes lines immune to the OS that wrote the file -- that was always the
  justification -- and it reaches only the CR a newline consumed. Discarding an interior CR is a
  separate act with a separate cost: it destroys data, silently, in the one API that is supposed to
  be the faithful one.
- **Scala behaviour change.** `PathExts.readNextLine` dropped every `0x0D` byte in a line; it now
  drops one only when the newline consumed it. So `a\rb\nc\r\nd\re\n` reads as
  `[a\rb, c, d\re]` where it previously read as `[ab, c, de]`. `lines`, `linesStream`,
  `withLines`, `eachLine` and `firstLine` are all affected, being one reader.
- Rust matches, and is now simpler for it: the UTF-8 path is plain `BufRead::lines`, whose rule this
  already is, and `strip_cr` is gone.
- Unchanged: a CRLF terminator still loses its CR, so CRLF, LF and a missing final newline still
  yield identical lines; `contentAsString` and `byteArray` still keep the bytes exactly.
- Pinned on both sides, case for case, by `uni.CarriageReturnSuite` and
  `rust/tests/upath_lines.rs`. **Scala had no test for the CR rule at all** before this -- the full
  2546-test suite passed both before and after a change to what every line reader returns, which is
  the sharpest example yet of a suite that looks like coverage.

**RUST — `Path.delim` ported**

- `UPath::delim` reports the sniffed CSV delimiter, or **empty** when nothing was found. It is
  not the same question as the delimiter the parser uses: `csv_delimiter` must name a byte to
  parse with, so it falls back to a comma, while `delim` reports whether a delimiter was found
  at all -- and substituting a comma there would turn "no" into a confident wrong answer.
- Samples 50 rows, matching `Delimiter.detect(p, 50)` rather than `CsvConfig::sample_rows`, and
  returns `String` rather than `Option<char>` because the Scala callers test for emptiness.
- Pinned against the Scala's own answers for seven inputs, including the three that surprise:
  a single-column file, an empty file and a prose file all yield empty rather than a comma.

**RUST BUG — `readCsv` counted the header row as data**

- `upath::matcsv`'s `try_read_csv` took every row as data (its own doc said so), while Scala's
  `readCsv` **is** `loadMatD`, which **is** `loadSmart(p, map).mat` -- and `loadSmart` excludes a
  detected header row. So a CSV with headers came back one row taller than the Scala's, topped
  with a row of `missing` cells.
- Fixed to go through the smart path. Nothing is lost for a headerless file: `loadSmart` drops
  row 0 only when it looks like a header.
- **`csv-parity` did not catch it.** The fixture exercises `csvRows` and `loadSmart` directly and
  so never compared Scala's `readCsv` against Rust's. That is the second divergence this release
  found hiding behind a fixture that looked like coverage -- the first was the carriage-return
  policy, where the `lone-cr` case tested CR as a line *separator* and never inside a line. Both
  surfaced only from writing a test that used the method the way a caller would.

**RUST — the `Double`/`Float` matrix loaders and `csvRowsAsync` ported**

- `loadMatD`, `loadMatF`, `readCsvF` and `loadSmartD` as named wrappers over the generic
  `readCsv::<T>`/`read_csv_smart::<T>`. Thin, but they are why a line ported from Scala needs no
  edit -- the same reasoning as the CamelCase naming and `asFile`.
- `csvRowsAsync` is a real prefetching reader, not an alias: a thread plus a bounded `mpsc`
  channel, no dependency. Bounded so a slow consumer applies backpressure rather than letting the
  reader pull the file into memory; abandoning the iterator closes the channel and ends the
  thread. Tested to yield exactly what `csvRowsStream` yields, in the same order -- including the
  final row, whose loss when the channel closes is the classic failure -- and to release the file
  when abandoned.
- The four `Big`-typed loaders (`loadMatBig`, `loadMatB`, `loadSmartBig`, `readCsvB`) remain
  unported, blocked on `Big`: an opaque `BigDecimal` with `MathContext.DECIMAL128` plus a NaN
  sentinel recognised by equality. `std` has no decimal type, so it would be the port's first real
  dependency.
- Worth recording, since it nearly produced a wrong port: **`MatB` is `Mat[Big]`, not
  `Mat[Boolean]`** (`MatFacades.scala:23`).

**RUST — the carriage-return policy is now enforced, and reads are ported**

- uni's line-oriented readers were taken to remove **every** `\r` from a line, and the Rust port
  was made to match. **That rule was superseded within this same release** -- see "line readers
  split on `\r?\n`" above, which is the rule that shipped. What stands from this entry is that
  Rust's line handling was brought under the Scala's control rather than left to
  `BufRead::lines` by default.
- The Rust port **did not** do this. `split_lines` used `strip_suffix('\r')` and the UTF-8 path
  used `BufRead::lines`, which strips only the terminator. So `a\rb\nc\r\nd\re\n` gave
  `[a\rb, c, d\re]` in Rust against `[ab, c, de]` in Scala. Fixed; both now agree.
- `csv-parity` did not catch it. It has a `lone-cr` case, but that exercises CR as a line
  *separator* -- never inside a line. The fixture looked like coverage and was not. Now pinned by
  `rust/tests/upath_lines.rs`, which also asserts that CRLF, LF and a missing final newline all
  yield identical lines, and that `contentAsString`/`byteArray` keep the bytes intact -- they are
  the escape hatch, and deliberately the only way to see a `\r` through this API.
- `linesStream` and `withLines` ported. Reads with `read_until` on bytes rather than
  `BufRead::lines`, so a non-UTF-8 charset is decoded by `Charset` instead of rejected.
- One place the port is stronger, and it is documented rather than claimed as parity: Scala's
  `linesStream` returns an `Iterator & AutoCloseable` that leaks the handle unless closed or
  exhausted -- which is *why* `withLines` exists beside it. `LineStream` owns its reader, so the
  handle closes on drop whether the caller exhausts it or abandons it. There is a test for the
  abandoned case, observable on Windows where an open handle blocks deletion.
- `asFile` is the **identity** in Rust rather than absent. Scala converts `Path` to
  `java.io.File`; Rust has one path type, so there is nothing to convert to -- but Scala's `File`
  extensions mirror the `Path` ones, so `p.asFile.lastModifiedYMD` ports unchanged. Earlier notes
  called this unportable, which confused the return type with the method.
- `withWriter` **honoured its charset**, having previously accepted and discarded it (`let _ =
  charset`), so a caller asking for Latin-1 silently got UTF-8. Added `Charset::encode` and a
  `TextWriter` that takes text, mirroring the `PrintWriter` Scala hands its body -- deliberately
  not an `io::Write`, which takes bytes and would let a caller bypass the encoding again.
- `isSameFile` **folds case on Windows and macOS**, matching Scala's `samePathString`. It was
  case-sensitive everywhere, so `C:/x/File.txt` and `C:/x/file.txt` -- one file on Windows --
  compared unequal when neither existed and `canonicalize` could not help.

**BEHAVIOUR — directory listings have a specified order, in both languages**

- `paths`, `files`, `subdirs`, `subfiles`, `pathsTree` and `walk` now sort: case-insensitive
  first, case-sensitive as a tiebreak. `listFiles`, `Files.walk` and `read_dir` all promise no
  sibling order, so the same script listed a directory differently on Linux and Windows and no
  fixture could pin it.
- Deliberately **not** `Seq[Path].sorted`, whose `Path.compareTo` is case-insensitive on Windows
  and case-sensitive on Linux. The Rust port could have matched that per-platform -- its
  `is_windows` is data, and `isSameFile` folds case exactly that way -- so this is a choice: one
  platform-independent order means a script lists a directory identically everywhere, and one
  parity fixture instead of the per-platform pair `test-data/path-parity/` needs.
- `Locale.ROOT` on the Scala side, since `toLowerCase()` without a locale maps `I` to a dotless
  `i` under a Turkish locale, which would make listing order depend on where the machine thinks
  it is.
- `walkIter` stays unsorted: sorting needs the whole listing, which is what its laziness avoids.

**API — `copyTo` requires `overwrite`; the rename family does not**

- `Path.copyTo(dest, overwrite, copyAttributes = false)` — `overwrite` has **no default**. It
  used to default to `true`, so `copyTo(dest)` clobbered silently while `renameTo(dest)` —
  defaulting to `false` — did not. The asymmetry ran in the dangerous direction and no reader
  could guess it.
- Flipping the default was considered and rejected: it changes behaviour at every call site with
  **nothing to catch it at build time**. Requiring the parameter makes the compiler name each
  one. `File.copyTo(dest)` is gone for the same reason — that overload *was* the old default.
- Measured across `jsrc`, `apps` and `vast` (1745 sources): **19 call sites**, 1 already
  explicit, 18 needing a decision. Of those, **6 wanted `false`** — and in every one the
  surrounding code already guarded against clobbering, so the old default had been working
  against the author's intent. `bankfileNorm` throws `"avoiding clobber"` three lines above its
  copy; `fnameDate` builds its destination with `nextUniquePath`; `fyoSourceCopy` is only reached
  in the branch where the backup is absent.
- The 13 `true` sites preserve the previous behaviour exactly, so they cannot introduce data
  loss. The 6 `false` sites are the only behaviour change, and the failure mode if a reading was
  wrong is a thrown `FileAlreadyExistsException` — loud, never silent.
- `renameTo`, `renameToOpt` and `renameViaCopy` keep `overwrite = false`: already the safe
  answer, meant by every existing call site, and requiring it would have been ~24 edits for no
  behavioural change. `copyAttributes` keeps its default on the same principle — a flag that can
  destroy data must be stated, one that cannot may default.

**RUST — metadata, traversal and mutation ported**

- `upath::meta` — `exists`, `isDirectory`, `length`, `isEmpty`, `nonEmpty`, `canRead`,
  `canExecute`, `isSymbolicLink`, `isSameFile`, `realPath`. This module *does* use `cfg(unix)`,
  for a permission bit, and that is not a departure from the "everything is data" rule in
  `upath`: that rule is about the path *algorithm*, where `cfg` would make the Windows rules
  untestable off Windows. Here the question is what the host filesystem provides, and the answer
  genuinely differs per platform. **`cfg` for what the OS provides, data for what the path rules
  are.**
- `upath::walk` — `paths`, `files`, `subdirs`, `subfiles`, `pathsTree`, `walk`, and `walkIter`
  (a lazy stack-based `TreeWalk`, so a deep tree cannot overflow and a caller can stop early).
  Fixture-backed via `test-data/walk-parity/`, which **sorts both sides**: neither language
  promises sibling order, so it pins what is traversed and not the order. Pre-order — a directory
  before its contents — is guaranteed and is asserted by unit tests on each side instead.
- `upath::mutate` — `copyTo`, `renameTo`, `renameToOpt`, `renameViaCopy`, `delete`, `mkdirs`,
  `withWriter`, each with a `try_*` form that keeps the outcomes Scala distinguishes. `delete` is
  the example: Scala returns `true` deleted, `false` absent, and *throws* on a real failure;
  `try_delete() -> io::Result<bool>` keeps all three, and `delete() -> bool` collapses them for
  callers who do not care.
- No-clobber copy is **atomic**: `create_new` (O_EXCL / CREATE_NEW) rather than checking
  `exists()` and then calling `fs::copy`, which always overwrites and would leave a TOCTOU window.
  `fs::rename` has no non-replacing variant, so `renameTo` checks first — which matches Java's
  `Files.move` on Unix, race included.
- Semantics pinned that are easy to get wrong: `pathsTree` includes the starting path; the walk
  does not follow symlinks (which also stops a cyclic link hanging it); `subfiles` filters on
  *regular* files, so a device or socket is excluded; a file lists empty but walks to itself.
- `files` and `paths` coincide in Rust — in Scala they differ only in `java.io.File` versus
  `Path`, and there is no second path type here. `files` is kept as an alias.

**BEHAVIOUR — file timestamps are now UTC, and timezone is gone from that API**

- `lastModifiedTime` and `lastModifiedYMD` render in **UTC**. They used
  `ZoneId.systemDefault()`, which no port outside the JVM can reproduce: Rust's `std` has no
  timezone database and no way to read the local offset. The alternative was an offset
  parameter on every call — a value almost no caller has an opinion about, since a file
  timestamp is used either for *comparison*, where any consistent offset cancels, or for
  *display*, where machine-independence is an advantage.
- **This changes printed output.** Measured across the 166-script corpus: `lastModifiedYMD` and
  `weekDay` had **zero** callers, and of eight `lastModifiedTime` callers three are pure
  comparisons (`parquetTableStatus` `maxByOption`, `fyoSourceCopy`'s `sd`/`dd`) where the offset
  cancels. So **three** sites print a value shifted by the local offset: `fidgrab.sc` (an
  `_HH-mm` filename label) and `fidPdf2txt.sc` twice.
- It also removed an inconsistency already present: `epoch2DateTime` has always defaulted to
  `UTC`, so `p.epoch2DateTime(p.lastModified)` and `p.lastModifiedTime` disagreed by the local
  offset for the same file, in the same extension block. They now agree, and a parity test
  asserts it.
- Local time needs no API — it is one explicit call:
  `p.epoch2DateTime(p.lastModified, ZoneId.systemDefault())`.
- `lastModifiedYMD` also stopped constructing a `SimpleDateFormat` per call. That class is not
  thread-safe, and it was the reason this rendered local time in the first place.

**API — weekday off `java.time`, and the abbreviation it was missing**

- `Path.weekDay` returns `Int` (1 = Monday .. 7 = Sunday) rather than `java.time.DayOfWeek`.
  Same numbering, so nothing is lost, and it becomes portable. Zero corpus callers.
- New: `UniDateTime.dayOfWeekName` (`"Mon"`..`"Sun"`), `dayOfWeekFull` (`"Monday"`..), and
  `Path.weekDayName`. This is the form client code was hand-rolling as
  `getDisplayName(TextStyle.SHORT, Locale.ENGLISH)` — several scripts wrap exactly that in a
  local `dow` helper. The explicit `Locale` there is load-bearing: without it the same script
  yields `lun.` on a French machine. These are English by construction.
- Two vacuous assertions surfaced when the type changed: `assert(p.weekDay != null)` was always
  true for a `DayOfWeek`. Now range checks.
- Fixed a comment in `DateFormat` claiming `dayNames` was Sunday-first; the data has always
  been Monday-first, which is what the `dayOfWeek - 1` indexing requires.

**RUST — file timestamps ported to `upath::times`**

- `lastModified`, `lastModMillisAgo`, the four `lastMod*Ago` values, `lastModifiedTime`,
  `lastModifiedYMD`, `weekDay`, `weekDayName`, `newerThan`, `olderThan`, plus `epoch2DateTime`
  and `agoFromMillis`.
- The `Ago` arithmetic is split from the clock read, which is what makes it testable. It also
  had to be transcribed *exactly*: the Scala rounds at every step on an already-rounded value,
  so `daysAgo` is not `round(millis / 86_400_000, 6)`. Measured over 200k realistic file ages,
  the chained and direct forms disagree for **2.0% of inputs**, always by one unit in the sixth
  decimal — and since these read the clock, no fixture could catch a regression.
- Fixed a sign bug found while documenting: `SystemTime::duration_since` returns `Err` when the
  receiver is *earlier*, so the obvious `.ok().unwrap_or(0)` reported a pre-1970 file as the
  epoch. Java returns a negative value there. Now handled by `millisOf`, which measures the
  other way on the error branch.
- The `lastMod*Ago` aliases are deliberately absent: they add names, not capability.

**RUST — public method names now match the Scala spelling**

- `baseName`, `plusDays`, `lastModifiedTime` rather than snake_case, under a **module-scoped**
  `#![allow(non_snake_case)]` — no crate-root allow, so `t3prf` and `numpy_rng` keep the lint.
  The precedent is `windows-rs`, which spells Win32 functions `SetEvent` rather than
  `set_event`: the documented API is the contract, and here that contract is the Scala one.
- 63 methods CamelCase, 326 snake_case. Internal helpers and Rust trait contracts
  (`Display::fmt`, `cmp`) stay snake_case, so **the case says whether a Scala counterpart
  exists**. Where Rust cannot overload or default an argument, one Scala member becomes several
  with a suffix — `ofFull`, `ofYmd`, `isValidFields` — and those keep CamelCase, being API
  rather than internals.
- `is_file` was the only name colliding with a `std` method, so it was renamed by hand:
  `UPath::isFile` now sits directly above a preserved `self.as_std_path().is_file()`.

**RUST — `uni.time` ported to `rust/src/utime/`**

- `utime::datetime::UniDateTime` and `utime::format` mirror the Scala type and formatter:
  same fields, same validation, same day-0 sentinels and `<BadDate>` rendering, same
  epoch-day arithmetic, **no date-library dependency**. That last part is what decoupling the
  Scala type from `java.time` bought.
- `SmartParse` is not ported; only the date type and its formatter are.
- The Scala arithmetic delegates to `java.time`, which the port cannot, so the calendar math
  is written out — Hinnant's civil-calendar algorithms, month-end clamping, time-shift carry.
  `test-data/date-parity/` pins the two languages across 4020 cases, making `java.time` the
  transitive oracle. It caught a real defect on the first run: the port returned
  **2000-03-01 for 2000-02-29**, from using 146097 rather than 146096 as the day-of-era
  divisor — visible only on the last day of a 400-year era.
- Checked from both sides (`uni.time.DateParitySuite`, `rust/tests/date_parity.rs`) so
  regenerating the fixture cannot quietly rewrite the expectations.

**API — the date type is now `uni.time.UniDateTime`, not `java.time.LocalDateTime`**

- `type DateTime` and `parseDate`/`parseDateSmart` now yield `UniDateTime`: a plain case
  class of integer fields. The parser therefore carries no `java.time` coupling and ports
  to Rust as a struct with **no date-library dependency** -- the alternative was `jiff`
  plus a Java-pattern-to-strftime translation layer.
- Source compatibility comes from implicit conversions **both ways**, so a parsed date
  still flows into a `java.time` API and back. All 166 client scripts in the reference
  corpus compile.
- **Everything that produces or shifts a date moved with it**, and had to: `now`,
  `yesterday`, `nowZoned`, `quikDate`, `quikDateTime`, `NullDate`, `whenModified`,
  `epoch2DateTime`, `Path`/`File`.`lastModifiedTime`, `endOfMonth`, the
  `elapsed*`/`*Between` family, `getDuration`, `TimeArith`'s `+`/`-`, and a full
  `plusX`/`minusX`/`withX`/`atStartOfDay`/`lastDayOfMonth` surface on `UniDateTime`.
  Leaving any of them on `LocalDateTime` makes a script that mixes the two infer the union
  `LocalDateTime | UniDateTime`, which satisfies neither position and which no conversion
  repairs. That union was the single largest source of breakage while converting.
- The overloaded `secondsBetween` and `getDuration` gained explicit `UniDateTime`
  alternatives, because **implicit conversions are not applied during overload
  resolution** -- Scala reports "none of the overloaded alternatives match" without ever
  retrying with a conversion in hand.
- `uni.data.CVD` is now `UniDateTime | Big | Option[Int] | String | Int`. A union cannot be
  entered through a conversion, so a `LocalDateTime` member would have been unreachable
  from uni's own parser and `toStr` would have thrown `MatchError` on parsed dates.
- What does **not** survive: a `java.time.LocalDateTime` written in a generic position --
  assigning an existing `Seq[UniDateTime]` to a `Seq[LocalDateTime]`, an explicit
  `Ordering[LocalDateTime]`, or `case d: LocalDateTime`. Each is a compile error, never a
  silent difference. Note `val xs: Seq[LocalDateTime] = lines.map(parseDate)` *does* still
  compile, since the expected element type propagates into `map`.
- Caution: `==` across the two types compiles, warns nothing, and is always `false`. That
  is why the sentinels and the parser's return type had to move in one change rather than
  one at a time.

**BEHAVIOUR — `BadDate`/`EmptyDate` are dates that cannot exist, and print as markers**

- Both now carry **day 0**, which occurs in no month. `of` validates, so no parsed date can
  equal a sentinel: a file containing a real `1900-01-02` yields an ordinary date instead of
  a false parse failure. It previously *was* that value, and 1900-01-02 is a common
  placeholder in financial data -- so the collision was not hypothetical.
- `BadDate.toString` is now `<BadDate>` (`<EmptyDate>` likewise) rather than
  `1900-01-02T03:04:05`, which read as real data in every log line and printed column.
- The pattern formatters still yield digits -- `BadDate.fmt("yyyyMMdd")` is `19000100` --
  because they feed filenames, CSV keys and SQL binds, where a marker would produce
  valid-looking output that quietly matches nothing. Guard those paths with `isValid`.
- `toLocalDateTime` projects each sentinel onto the moment it historically was, so every
  arithmetic helper and every conversion behaves exactly as before.
- Sentinels now absorb arithmetic and `withOffsetMinutes`, as `Double.NaN` does;
  `toEpochDay` yields `Long.MinValue`.

**BUG — `BigNaN` was destroyed by three operations (`Big.scala`)**

`BigNaN` is meant to behave as `Double.NaN` and never participate in arithmetic. Three
operations broke that, and because the sentinel is recognised by *equality*, the loss was
silent:

| operation | before | now |
|---|---|---|
| `BigNaN.setScale(2, HALF_UP)` | `0.00`, `isNaN` **false** | propagates |
| `BigNaN ~^ 2` (integer exponent) | `1.52…E-16`, `isNaN` **false** | propagates |
| `BigNaN ~^ 0.5` (fractional) | threw `NumberFormatException` | propagates |

`setScale` is the serious one: the sentinel is a tiny magnitude, so rounding it to any
ordinary scale produced an unremarkable zero. **A NaN reaching a report formatter emerged
as `0.00`.** All other arithmetic, comparison and conversion operations were already
correct.

The sentinel literal also went from 19 to 28 significant digits, keeping deliberate slack
below `MathContext.DECIMAL128`'s 34 -- an operation that rounded it would corrupt it, which
is exactly the failure just fixed. A test asserts the headroom.

**API — `where` fails loudly, and `whereInPath` is exported (`ProcUtils.scala`)**

- `Proc.where` returned a **multi-line** string on Windows: `where.exe` prints every match
  and `ProcResult.toOption` joins stdout with newlines, so a tool present in both msys and
  System32 came back as two paths. Unusable as a command, and misleading to a caller
  screening the result with `.contains("Windows")`. It now takes the first (PATH-first)
  match.
- Absence now raises `sys.error(s"prog [$prog] not in PATH")` instead of returning `prog`
  unchanged. The old fallback deferred the failure to the launch, where nothing pointed at
  the PATH any more. Use `whereInPath` when absence is a case to handle.
- `whereInPath` is now in the package export, so `import uni.*` reaches it unqualified.
- `unameExe` deliberately uses `whereInPath`, since a Windows host without msys
  legitimately has no `uname` and `where` now throws.
- Worth knowing on Windows: neither function predicts what a *bare* name would launch.
  `ProcessBuilder` goes through `CreateProcess`, which searches the system directory
  **before** the PATH, so `C:\Windows\System32\find.exe` wins over an msys `find.exe`
  however the PATH is ordered. Passing the absolute path is the only way to reach the tool
  the PATH nominates.

**DOCS**

- `docs/DateTimeParser.md` rewritten as the client reference for `uni.time`: the date type
  and its companion, sentinels, formatting, arithmetic, strict `DateOrder`, and the
  pitfalls above. It had documented `ChronoParse` as a fallback parser, which no longer
  exists, and pinned `0.15.2`. Its "BigData Prep" example also did not compile --
  `import uni.data.*` and `import uni.data.BigUtils.*` together make `getMostSpecificType`
  ambiguous.
- `UniScriptingTools.md` and `PathIOReference.md` corrected for the new date type, and
  `PathIOReference.md` gained a table of which subsystems have Rust counterparts.
- `MatDCheatSheet.md` verified rather than read: every MatD expression in its API tables was
  extracted and compiled (148/148 type-check, 6/6 code blocks compile). That found three
  errors -- its "From rows (Seq)" row invited `Seq[Seq[Double]]`, which `toMat`/`fromRows`
  do **not** accept (only `Seq[Array[T]]`); `show` returns the rendering rather than printing
  it, so the documented `m.show` on its own line outputs nothing; and the documented
  `println(m)` cannot compile in a script that shadows `println` to a `String`-only signature,
  as the CR-free output convention requires. All three now documented, with `println(m.show)`
  and `println(s"$m")` as the working forms.
- `PathIOReference.md` and `DateTimeParser.md` updated for the UTC timestamp decision, the
  weekday changes, `upath::times`, and the Rust CamelCase naming convention.

**BUG — ragged CSV rows were silently discarded, sometimes almost all of them (`FileOps.scala`)**

- `loadSmart` took the column count from the *first* row and dropped every row that
  did not match it. A single malformed line lost that line; a malformed **first**
  line lost nearly the whole file:

  | input | matrix before | matrix now |
  |---|---|---|
  | short row in the middle | 2x2 | 3x2 |
  | long row in the middle | 2x2 | 3x3 |
  | **first** row short | **1x1** | 4x2 |
  | **first** row long | 1x3 | 3x3 |

- Rows are now padded to the widest rather than filtered. Widest rather than
  first-row width on purpose: keying off the first row means truncating anything
  longer, which is the same data loss wearing a different hat. A padded cell is
  `""`, which already reads back as NaN — no new concept
- `csvRows` and `loadSmart` now share `FastCsv.rectangular`, because the two must
  not disagree about which rows a file contains. They previously did: `csvRows`
  returned every row while `loadSmart` dropped the mismatched ones
- The streaming readers cannot pad to a true maximum — the width is unknown until
  the last row — so each buffers a 100-row window, takes the widest row in it, and
  streams the rest padded to that. A row wider than the window is emitted at its own
  width rather than truncated
- Reusing the widths `Delimiter.detect` already tallies looked free and does not
  work: `detect` stops as soon as a candidate dominates, which for a row over its
  100-character check interval happens partway through the **first** row. Every row
  is then recorded as truncated, `rowCounts` comes back empty, and nothing is padded
  — on most real files. The width is now measured by the reader, from rows the real
  parser produced, so it is exact for the window rather than an undercount
- `eachRow` — which backs the callback overload of `PathExts.csvRows` — had neither
  the blank-row filter nor padding, so `p.csvRows` and `p.csvRows(fn)` disagreed
  about a file's contents. Now aligned, and pinned by a shared fixture

**BUG — `FastCsv.rowsAsync` hung when `hasNext` was called twice after exhaustion**

- The producer thread puts exactly one end-of-stream marker. `hasNext` took from the
  queue on every call, so a second call after the marker blocked forever on a
  producer that had already exited. Any caller checking twice hung outright
- `hasNext` is now idempotent

**BUG - `SmartParse` lost the time whenever the year came before it**

- `parseMonthDayYear` / `parseDayMonthYear` took the time to be the numbers *between*
  the day and the year. That holds for `Aug 18 22:29:47 2018` and little else:

  | input | before | now |
  |---|---|---|
  | `01 Jan 2001 12:34:56 -0700` | `2001-01-01T00:00` | `12:34:56` |
  | `Sun, 12 May 2024 14:30:00 GMT` | `2024-05-12T00:00` | `14:30` |
  | `May 12, 2024 2:30 PM` | `2024-05-12T12:00` | `14:30` |

- The first two are RFC 2822, i.e. every email header. The third read `2:30 PM` as
  noon because the PM adjustment was applied to an hour of zero. The time is now
  whatever numbers remain once day and year are accounted for, with positional
  validation so a trailing `-0700` cannot fill the seconds slot.
- Measured against the project's 132-date corpus, disagreements with `ChronoParse`
  fell from 24 to 11, and every remaining one is `ChronoParse` being wrong.

**BUG - `parseDateSmart` could throw instead of returning `BadDate`**

- `12:34 -0700` put 700 in the seconds field and `LocalDateTime.of` threw
  `DateTimeException`. The sentinel is the whole reason this is usable for a CSV
  column without wrapping every cell in a `Try`, so the boundary now catches.

**NEW - enforceable day/month order (`DateOrder`, `inferDateOrder`)**

- `monthFirst` only ever decided the *ambiguous* case; an unambiguous date overrode
  it. So a consistent European column parsed as a mixture under the default -- rows
  with a day of 12 or less read month-first, the rest day-first -- and nothing looked
  wrong. The file was internally consistent; the parse was not.
- `DateOrder.Auto` is that behaviour and remains the default, so nothing has to be
  declared. `MonthFirst` / `DayFirst` enforce, turning a contradicting date into
  `BadDate` instead of silently reinterpreting it.
- `withDateOrder(order) { ... }` is dynamically scoped and thread-local, like
  `withTimeConfig`. It derives from the enclosing config, so `Auto` keeps an outer
  `monthFirst` rather than resetting it.
- `inferDateOrder(column)` reads the convention off the unambiguous rows: `Some(order)`
  when one is proved, `Some(Auto)` when nothing is decisive, and **`None`** when rows
  prove both -- a genuinely mixed column, reported rather than guessed at.

**CHANGED - `ChronoParse` deprecated; two of its formats folded into `SmartParse`**

- `parseDate` is now `parseDateSmart` alone. Across the 132-date corpus `ChronoParse`
  rescued **zero** inputs that `SmartParse` failed, and where both succeeded and
  disagreed it is the wrong one: `12:00:00 AM` as noon, `2nd Jan 2020` as February 1st,
  `19 Jun.2023` as 2026.
- The two formats it did handle alone are folded in, as `preNormalize` rewrites so the
  existing ISO/YMD path does the parsing: bare `yyyyMMdd` (with `HHmm`/`HHmmss`, since
  the compact time is part of the same format) and a leading time
  (`13:45 2020-01-02`). Guarded: `99999999` and `20201345` stay `BadDate`.
- `parseDateChrono` is `@deprecated`, not removed -- `TimeUtils` still uses its
  `monthAbbrev2Number`, and deleting 900 lines is a separate step.

**BUG - `SmartParse` silently dropped part of the time when a number collided with the year**

- `parseMonthDayYear` and `parseDayMonthYear` found the year's *value*, then searched
  the number list for its *position* by value, allowing a two-digit expansion. That
  matched whichever number expanded to the same year, and the slice between day and
  year then cut the time at the wrong point:

  | input | before | now |
  |---|---|---|
  | `Aug 18 22:29:47 2018` | `2018-08-18T00:00` | `2018-08-18T22:29:47` |
  | `Aug 1 22:29:47 2022` | `2022-08-01T00:00` | `2022-08-01T22:29:47` |
  | `Aug 1 22:29:47 2029` | `2029-08-01T22:00` | `2029-08-01T22:29:47` |

- Three separate collisions, one per field: the day `18` expands to 2018, the hour
  `22` to 2022, the minute `29` to 2029. Nothing threw and nothing returned `BadDate`
  -- the results were plausible timestamps -- and it struck roughly one row in a
  hundred. For the CSV date-column use case that is the worst available failure mode.
- The year and its index are now determined together, preferring an unambiguous
  4-digit token and falling back to the 2-digit reading at its fixed position. A
  regression suite sweeps 28 days x 46 years through both parsers: 0 wrong, from 56.
- `Aug 18 22:29:47 2018` is the standard `ls -l` / syslog timestamp, so this was not
  an exotic input.

**BUG - `noTrailingSlash` stripped only one trailing separator**

- It used `stripSuffix("/")`, so `/usr/bin//` came back as `/usr/bin/` -- still
  trailing, from a function whose name says otherwise. It now strips all of them.
  `/` keeps its slash, and a bare `C:` must not *gain* one: `C:/` is the drive root
  while `C:` is drive-relative, and turning one into the other changes which
  directory is meant.
- Affects `joinPosix` and `toPosixAbs` as well as `posx`, all of which route through
  it. Mirrored in the Rust port.
- `posx` itself is unchanged in meaning: it converts `\` to `/` and nothing more.
  Interior runs of separators are deliberately *not* collapsed -- `"a//b".posx` stays
  `a//b`. Collapsing duplicates is what `Paths.get` does, so code wanting that should
  go through a path rather than a string.

**BUG - `Path.relpath` never returned a relative path, and mixed two working directories**

- It was `standardizePath(relativePathToCwd(p))`. The first computed the relative
  form; the second immediately threw it away by calling `toAbsolutePath`:

  | call | before | now |
  |---|---|---|
  | `Paths.get(cwd + "/src/main").relpath` | `/Users/philwalk/workspace/uni/src/main` | `src/main` |
  | `Paths.get(cwd).relpath` | `/Users/philwalk/workspace/uni` | `.` |
  | `Paths.get("/tmp").relpath` | `/tmp` | `/tmp` |

- The worse half: the two halves disagreed about which working directory they meant.
  `relativePathToCwd` relativised against the *config's* `pwd` while
  `standardizePath` re-absolutised against the *JVM's* `user.dir`. Under an injected
  user those differ, so the answer named a different file -- `C:/munit/test/foo` came
  back as `/c/Users/philwalk/workspace/uni/foo`
- `relpath` is now the `Path`-facing form of `posixRel`, which is what that method's
  own deprecation note already promised ("Use `Path.relpath`"). The two returned
  different answers for the same input; `PathSpec` had already worked around it by
  calling `posixRel` directly

**BUG - the mount root mapped to the empty string, and a sibling matched it (`toPosixAbs`)**

- Found while fixing `relpath`, which surfaced the divergence. Two defects in one
  expression, `cygMixed.startsWithIgnoreCase(config.cygRoot)`:

  | input | before | now |
  |---|---|---|
  | `toPosixAbs("C:/msys64")` (the root) | `""` | `/` |
  | `Paths.get("/").posix` | `""` | `/` |
  | `toPosixAbs("C:/msys64extra")` | `extra` | `/c/msys64extra` |

- Dropping the whole prefix left nothing, so the root of the filesystem came back as
  the empty string. And the prefix test had no segment boundary, so a *sibling*
  directory whose name merely starts with the mount root was rewritten as though it
  were inside -- returning a relative string for an absolute path. Same defect
  `standardizePath` had; both now go through `Resolver.findPrefix`
- Fixed identically in the Rust port (`upath::resolve::windows_to_posix`), which had
  faithfully reproduced both. The parity fixture missed them because it had no
  mount-root input; `C:/msys64`, `C:/msys64/`, `C:/msys64/usr`, `C:/msys64extra` and
  `C:/msys64extra/x` are now among its cases

**Windows path rules are now testable on Linux and macOS**

- `isWin` came straight from `scala.util.Properties` (i.e. `os.name`), so the Windows
  rules could only be exercised on Windows. `PathsConfig` gained an injectable
  `isWindows`, defaulted from the real platform and settable through
  `withMountLines`. Nine rule-selection sites read it: the main gate in
  `resolvePathstr`, two in `parseMountLines`, plus `safeAbsolutePath`, `toPosixAbs`,
  the drive-letter guard, `PathExts.localpath`, `PathExts.dospath` and
  `StringExts.local`
- Windows-only tests dropped from ~117 to 13. `PosixFmtSuite`'s 66 mount-translation
  cases and all 17 of `SyntheticMountsSuite` now run everywhere
- `PathParitySuite` used to *fail* off Windows rather than skip: it required
  `scala-reference-$platform.txt` and only the Windows file was committed.
  `PathParityGen` now emits both blocks from one run on any host, and the suite
  checks both (9 tests -> 18). The Rust test already looped over both platforms
- What stays host-bound, and why: anything reaching `java.nio.file.Path` renders
  through the *host's* FileSystem, which no flag can override --
  `Paths.get("/munit/test").toString` is backslashed on Windows regardless, and
  `Paths.get("F:/")` is a root there but a relative name on Linux. So the fixture
  records `classify`/`win`/`posixabs` for both platforms and the extension-method
  rows only for the generating host. Environment probes (`mount.exe`, `cygpath.exe`,
  `File.listRoots`) still read the real platform, as they must
- Four tests were gated for no reason at all: `winAbsToPosixAbs` is pure string work
  with no `isWin` in it, and `UniRootCoverageSuite`'s `resolveWindowsPathstr` cases
  were reading the *ambient* MSYS mount table. Those now use an injected table, so
  they no longer depend on a particular developer's install

**BUG - drive-relative paths (`C:`, `C:foo`) resolved wrongly, and `C:foo` threw**

- `Resolver.resolvePathstr` calls `applyTildeAndDots` *before* `classify`, and
  `applyTildeAndDots` claimed any two-character drive string for itself. So the
  `DriveRel` branch that exists to handle these -- `resolveDriveRelPathstr`, the one
  place that knows the per-drive working directory -- never saw them:

  | input | before | now |
  |---|---|---|
  | `Paths.get("C:")` | `C:\...\uni\.` | `C:\...\uni` |
  | `Paths.get("C:foo")` | **throws** `InvalidPathException` | `C:\...\uni\foo` |
  | `Paths.get("C:foo/bar")` | `C:\...\uni\.\foo\bar` | `C:\...\uni\foo\bar` |

- `C:foo` contains no `/`, so it fell into the bare-filename branch and was appended
  to the user directory as `C:/Users/.../uni/C:foo` -- a colon buried mid-path, which
  `java.nio` rejects. `C:foo/bar` escaped that only by containing a slash
- The stray `.` came from `driveCwd` building its answer from the string `C:.`:
  `Paths.get("C:.").toAbsolutePath` keeps the dot, `Paths.get("C:").toAbsolutePath`
  does not. `toAbsolutePath` is what asks Windows for the drive's own cwd
- Expectations are asserted against `java.nio.file.Paths` rather than written by
  hand, so they cannot drift from real Windows behaviour
- The committed path-parity reference had recorded the broken values, including
  POSIX paths with backslashes in them (`posixabs "C:"` was `/c\munit\test`, and
  under a `cygdrive` mount it ignored the prefix entirely). Regenerated; the diff is
  36 lines, all of them the `C:` and `F:` cases
- Fixed identically in the Rust port (`upath::resolve::expand_bare`), which had
  faithfully reproduced the same defect. Both fixes are guarded so that off Windows
  `C:foo` stays an ordinary filename containing a colon

**BUG — `hash64` ignored bytes 32–63 of every 64-byte block (`Hash64.scala`)**

- `processChunk` advanced 64 bytes per chunk but mixed only offsets 0, 8, 16 and 24,
  so half of every block never reached the hash. Two 128-byte inputs differing in 64
  of their bytes hashed identically — for a duplicate-file finder, a false positive
  on entirely different files
- Fixed by mixing both 32-byte stripes. A test now flips every byte position in a
  128-byte file and requires the hash to change
- **`hash64` values recorded before this change do not match values produced after
  it.** Only inputs of 64 bytes or more are affected; shorter files never reached
  `processChunk` and are unchanged
- `md5`, `sha256` and `cksum` are unaffected
- Blank header labels become canonical `colN`, numbered by position so `col3` is
  the third column. Padding a short header row would otherwise produce columns that
  cannot be looked up by name — trading a lost row for an unreachable column. A
  file with no header row still reports no headers
- Six regression tests, including that `csvRows.length` equals `readCsv.rows` for
  every ragged shape

**BUG — `FastCsv.rowsAsync` discarded every row of a single-column file (`FastCsv.scala`)**

- The two readers filtered rows differently: `rowsPulled` dropped rows with no
  non-blank field, `rowsAsync` dropped rows with fewer than two fields. Both
  carried the same comment — "discard if empty or text-with-no-delimiter" — and
  neither implemented it; they had drifted into opposite halves of it
- Consequence: `rowsAsync` on a one-column CSV returned an empty iterator. The two
  also disagreed on blank rows (kept by async, dropped by pulled) and on ragged
  rows (dropped by async, kept by pulled)

  | input | `rowsPulled` | `rowsAsync` |
  |---|---|---|
  | `alpha
beta
gamma` | 3 rows | **none** |
  | `a,b` / ` , ` / `c,d` | 2 rows | 3 rows |
  | `a,b` / `solo` / `c,d` | 3 rows | 2 rows |

- Unified on `isContentRow` — at least one field with non-whitespace content —
  named once so the two cannot drift again. A blank row is dropped; a single-field
  row is kept, because one column is a legitimate CSV and dropping it silently is
  worse than keeping a delimiter-less line
- Two regression tests: one asserting the readers agree across all four shapes, one
  pinning the single-column case on `rowsAsync` specifically
- Found while scoping the Rust CSV port, which will now reproduce one rule rather
  than choosing between two

**NEW — Rust file I/O (`rust/src/upath/io.rs`)**

Tier 3, first half: the text read/write surface.

- Every operation exists twice. `uni`'s I/O is deliberately total — a missing file
  gives an empty result and nothing throws — which is good for scripting but would
  make failures permanently unreportable if that were the only form. So `lines()`
  returns `vec![]` and `try_lines()` returns the `io::Error`, with the total form a
  one-line wrapper over the fallible one
- Ported: `byteArray`, `contentAsString` (both arities), `lines`, `linesStream`,
  `firstLine`, `eachLine`, `write`, `writeLines`
- `Charset` covers UTF-8 and Latin-1, which is all `uni` actually uses —
  `contentAsString` tries UTF-8 then falls back to Latin-1. `Charset::by_name`
  resolves anything unrecognised to UTF-8, matching `Charset.forName` being caught
  and defaulted. `#[non_exhaustive]`, so a real encoding table can arrive later
  without breaking callers and without a dependency today
- `writeLines` keeps its trailing newline, and always emits LF — the Scala comment
  says it "ensures the file isn't missing a newline at EOF", so it is intent rather
  than an accident to tidy away. Both are pinned by tests
- `as_std_path()` is the bridge to `std::fs`. No wrappers for `exists`, `len`,
  `read_dir` and the rest: they are one-liners on the far side of that call
- 8 round-trip tests against a real temp directory, covering CRLF input, the
  trailing newline, invalid UTF-8 falling back to Latin-1 while strict UTF-8
  errors, and the total-vs-fallible split on a missing file

**NEW — Rust path-string conversions (`rust/src/upath/ext.rs`)**

Tier 2 of the `uni.Paths` port: the `Path` extension methods scripts actually call.

- `UPath` reproduces what `java.nio.file.Path` contributes, which is the reason
  this needed a type rather than a handful of string functions. Measured, not
  assumed: `Paths.get` collapses duplicate separators (`a//b` → `a/b`) and drops
  trailing ones (`a/b/` → `a/b`), but does **not** resolve dot segments — `a/./b`
  and `a/../b` survive intact, since only `normalize()` touches those
- Ported: `posx`, `local`/`localpath`, `dospath`, `posix`, `noDrive`, `last`,
  `baseName`, `ext`, `dotsuffix`, `extension`, `segments`, `reversePath`, `parent`,
  `stdpath`, `relpath`, `abs`/`abspath`, plus `normalize`, `toAbsolutePath`,
  `relativize` and `isAbsolute` as the supporting Path machinery
- `abs`, `stdpath` and `relpath` are covered by unit tests rather than the shared
  fixture, because each consults the machine: `abs` branches on `Files.exists`, and
  the other two reach `toAbsolutePath`, which resolves against the JVM's real
  `user.dir` — Java knows nothing about an injected config. Pinning them would have
  committed this checkout's own paths (it briefly did: 126 lines)
- `segments` yields Java's *name* elements only, so `C:/Users` has one and `C:/`
  has none; `last` on a root-only path is an error, where the Scala throws on a
  null `getFileName`
- `dospath` is deliberately not `localpath`: Java renders a root with its trailing
  separator (`\server\share\`), which `posx` strips from the UNC form

**Path fixture now pins the extension methods (`test-data/path-parity/`)**

- Previously only `classify`, `resolvePathstr` and `posixAbs` were pinned — the
  internals. Scripts call `.posx`/`.posix`/`.dospath`, which differ from those
  precisely because `Paths.get` normalises on the way in, so the two `posixAbs`
  could agree while the two `.posix` diverged
- 11 extension fields added across all 9 mount tables, plus inputs covering
  interior `.`, `..` and doubled separators. 4,127 cases, up from 638
- It immediately earned its keep: `Paths.get` special-cases `file://`
  (`Paths.scala:26-31`), routing URIs through `resolvePath(uri)` rather than
  rejecting them, so `Paths.get("file:///c/tmp").posx` is `C:/tmp` while
  `Resolver.resolvePathstr` on the same string throws. Nothing pinned that
  asymmetry before, and the Rust port did not have it
- Both harnesses had the same encode/decode bug — re-encoding an empty result as
  `!empty` when the fixture side had already decoded it to `""`. The generator
  still writes `!empty`, which keeps the committed file unambiguous
- The Scala suite evaluates these fields via `PathParityGen.extFields`, so the
  suite and the generator cannot disagree about what a field means

**Found — `relpath` never returns a relative path, and mixes two working directories**

Not fixed; recorded because it needs a decision rather than a patch.

- `relpath` is `standardizePath(relativePathToCwd(p))`. The first half relativises
  against the working directory, the second half calls `toAbsolutePath` and
  absolutises it again — so the result is always absolute, despite the name and
  despite `docs/PathIOReference.md` describing it as "path relative to the current
  working directory"
- Worse, the two halves disagree about *which* directory is current:
  `relativePathToCwd` reads `config.userdir`, which `withMountLines` can inject,
  while `standardizePath` falls through to Java's real `user.dir`. Visible in one
  pair of values under an injected user — `stdpath "."` gives the injected
  `/c/munit/test`, `relpath "."` gives the real checkout path
- So the earlier `pwd` fix only reached half of it. The Rust port has both halves
  agreeing, which makes the relativise-then-absolutise round trip an exact no-op
  and `relpath` identical to `stdpath` — arguably revealing that the relativisation
  step earns nothing as written

**BUG — `standardizePath` matched mount prefixes without a segment boundary (`PathsUtils.scala`)**

- It scanned the mount keys itself —
  `keys.filter(pstr.startsWithIgnoreCase).sortBy(-_.length).headOption` —
  longest-first, but a plain string prefix. So `C:/msys64extra/x` matched the
  `c:/msys64` root mount and `.stdpath` returned the bare remainder `extra/x`: a
  relative string standing in for an absolute path
- Now uses `Resolver.findPrefix`, which requires the next character to be `/` or
  `:` and is the matcher the rest of resolution already uses. `C:/msys64extra/x`
  falls through to the drive mount and yields `/c/msys64extra/x`; the genuine child
  `C:/msys64/usr/bin` still resolves to `/usr/bin`
- This was the third hand-rolled prefix scan in the codebase, after the two in
  `String.local`. All three are now the one matcher
- Covered by a new test in `PathsUtilsCoverageSuite`, verified to fail against the
  old scan

**BUG — `String.local` produced garbage on Windows (`StringExts.scala`)**

- Every Windows result was wrong: `/tmp/x` came back as `Tmp/x`, `/c/Users` as
  `C/Users`, `/usr/bin` as `Usr/bin`. Two faults in one expression:
  - `winSeq.head` was taken from a `posix2win` value, but that map is
    `LcLookupMap[String]` — `.head` was the first *character* of the Windows path,
    not the path. The variable name suggests `win2posix` (`Seq[String]`) was meant,
    which maps the other direction
  - `collectFirst` over an unordered map returned an arbitrary matching prefix with
    no segment-boundary check, so the synthetic drive mount `/t` beat the real
    `/tmp` — the stray `T` in `Tmp/x`
- Now routed through `Resolver`, which already does longest-prefix matching with a
  boundary check and is covered by the cross-language parity fixtures
- It survived because the Windows assertion in `StringExtsSuite` was
  `assert(result.nonEmpty)` — true of garbage. Replaced with value assertions over
  a synthetic mount table, plus an equivalence check against `Path.localpath` that
  cannot drift with the machine's mounts
- Non-POSIX input is still returned untouched, which is what makes `String.local`
  differ from `Path.localpath`; that distinction is now documented and tested

**`Path.local` now yields the native form (`PathExts.scala`)**

- It was `normalizePosix(p.toString)` — character-for-character identical to
  `.posx`, which made the pair pointless. The intended split is that `.posx`
  always gives forward slashes and `.local` gives whatever the platform uses, so
  `.local` is now an alias for `.localpath`: `C:\tmp\x` on Windows, unchanged
  elsewhere
- **Behaviour change** for callers of `.local` on Windows. `docs/PathIOReference.md`
  documented the old aliasing and has been corrected

**`pwd` tracks the active config (`PathsUtils.scala`, `Paths.scala`)**

- `pwd` was a top-level `lazy val`, so it captured `config.userdir` at first access
  and never saw a later `withMountLines`. Correct in production — the JVM's
  `user.dir` is fixed for the process — but it meant an injected user was ignored,
  so `relativePathToCwd` and `Path.relpath` relativised against the wrong directory
  and could not be covered by the synthetic-mount suites
- Now a `def` reading `PathsConfig.pwdPath`, a `lazy val` on the config itself. The
  cache lives where the lifetime does: one instance per `withMountLines`, so it is
  invalidated exactly when the user changes, and `pwd` stays allocation-free at the
  call site. No observable change in production

**BUG — the RNG parity fixture was never tracked (`.gitignore`)**

- `.gitignore` has `test-data/*` with a single `!test-data/tprf3-parity/`
  exception, so `test-data/numpy-rng-parity/` — added last commit — was silently
  ignored and never committed. `rust/tests/numpy_rng_parity.rs` and
  `uni.data.NumPyRngParitySuite` both pass on the machine that generated it,
  because the file is simply there, and both fail everywhere else with a missing
  fixture. The failure mode is invisible to the author by construction
- Exceptions added for `numpy-rng-parity/` and `path-parity/`, and the comment now
  says that each new fixture directory needs one

**Deprecated — `posixAbs` and `posixRel` (`PathsUtils.scala`)**

- Both are plumbing behind `Path.posix`, `String.posix` and `Path.relpath`, are
  undocumented, and have no callers outside the library. They will become
  `private[uni]` in a later release; deprecating first rather than narrowing
  outright, since narrowing is source-breaking for a published artifact
- Each is now a one-line delegate to a `private[uni]` `toPosixAbs` / `toPosixRel`
  holding the implementation. That keeps the library's own call sites
  warning-free, and when the narrowing happens the deprecated wrapper simply
  disappears rather than needing the body moved
- The only remaining callers of the deprecated names are the suites that test
  them by name (`PathsUtilsCoverageSuite`, `PosixFmtSuite`, `UniRootCoverageSuite`,
  `PathSpec`). Those warn on a fresh compile, deliberately — the warning is the
  reminder that the narrowing is still pending

**BUG — `.posix` threw on any relative path containing a separator (`PathsUtils.scala`)**

- `Paths.get("a/b").posix` raised `IllegalArgumentException`, while
  `Paths.get("bare.txt").posix` returned `/c/munit/test/bare.txt`. `posixRel`
  delegates to `posixAbs`, so it threw too
- Cause: `applyTildeAndDots` absolutises a bare filename but deliberately leaves
  anything containing a slash alone. Such a value survived resolution untouched,
  matched no mount prefix, and reached `winAbsToPosixAbs`, whose
  `require(cygMixed(1) == ':')` fails for a path with no drive letter
- `posixAbs` now returns a relative result unchanged, matching `cygpath -u a/b`,
  which likewise preserves it. The `bare.txt` / `a/b` asymmetry in
  `applyTildeAndDots` is left as-is — narrowing that is a semantics change rather
  than a bug fix, and `cygpath` would preserve both

**BUG — four defects in mount-table parsing and resolution (`Paths.scala`)**

All four are latent behind "if uni is ever handed an fstab": production parses
`mount.exe` output, which has no comments and no `none` line, and on MSYS2 the
default cygdrive prefix `/` happens to be right. The Rust port needs an fstab
fallback — there is no `mount.exe` on non-MSYS Windows, and fstab is the only
source on Linux and macOS — which is how all four surfaced.

- **Comment lines were parsed as mounts.** MSYS2's shipped `/etc/fstab` has 16
  comment lines, several of them commented-out example mounts written with no
  space after the `#`: `#C:/cygwin64 / ntfs binary,noacl,auto` splits into
  `("#C:/cygwin64", "/")`. Those became live entries whose Windows side starts
  with `#`, so resolution built strings like `#C://Users` and `JPaths.get` threw
  `InvalidPathException` — `/c/Users` and `/etc/fstab` failed outright. A
  comment-derived `/c` entry also satisfied `isRealDrive` and suppressed the
  synthetic `C:` drive that should have mapped it
- **`none` was treated as a device.** It is a directive; the shipped line's own
  comment reads *"It removes cygdrive prefix from path"*. Read as a mount it made
  `msysRoot` the literal string `none`, so `/` resolved to `none`
- **cygdrive derivation only examined the first entry.** The `collectFirst`
  pattern `case (win, posix)` is total, so it was satisfied by entry 0 and never
  scanned on; the `else null` shows the intent was to keep looking. The prefix
  silently defaulted to `/` unless the declaring line came first. Measured on
  tables differing only in line order: marker first → `/cygdrive/` and
  `/cygdrive/c/tmp` → `C:/tmp`; marker second → `/` and `/cygdrive/c/tmp` →
  **`none/c/tmp`**. That is the one case where a valid POSIX path yielded a wrong
  `Path`, and it is the normal situation on Cygwin, whose `mount` output does not
  list the drive-root line first. Fixed with guards on the cases
- **A bare-drive mount produced a doubled separator.** `/c/Users` resolved to
  `C://Users`, because a target ending in `:` had `/` appended while the suffix
  already began with one. `JPaths.get` collapses the pair, which is why it went
  unnoticed — but the raw string is what other implementations must reproduce, and
  Rust has no such collapser

Verified against `cygpath -m` on 28 real POSIX paths: the only remaining
differences are a trailing slash on `/`, cygpath's `.exe` suffixing, and
`/proc/cpuinfo`, which has no Windows equivalent.

**NEW — Rust port of mount-aware path resolution (`rust/src/upath/`)**

Tier 1 of the `uni.Paths` port: the mount-dependent POSIX↔Windows conversion, so
Rust client code can be written once for Windows, Linux and macOS. `std::path`
understands drive letters and UNC but nothing about MSYS2/Cygwin mount tables, so
`/database-backups/x` had no way to reach its Windows location.

- `MountMaps::parse` handles both `mount.exe` output and `/etc/fstab` columns,
  derives the cygdrive prefix, and synthesises the `X: -> /x` entries for unmapped
  drives plus a root entry when the table lacks one — which is what makes `/q/file`
  resolve to `Q:/file` on a machine whose fstab never mentions Q:
- `classify` covers all seven path shapes and `find_prefix` does **longest-prefix**
  matching with a segment-boundary check, so overlapping mounts resolve to the
  deeper target: with `/opt` and `/opt/ue` both mounted, `/opt/ue/src` is `D:/ue/src`
- `resolve_pathstr`, `posix_abs`, `posix_rel` and `apply_tilde_and_dots` ported from
  `Resolver` and `PathsUtils`, including the hidden-file carve-out that keeps
  `.gitignore`'s leading dot
- **`is_windows` is data, not `cfg!(windows)`.** Rust's is compile-time, unlike the
  JVM's runtime `os.name`, so gating on it would make the Windows rules
  uncompilable — and untestable — off Windows. One live `cfg!(windows)` remains, in
  `PathContext::from_env`. This is strictly better than the Scala, whose path suites
  are `if isWin`-gated and skip entirely on Linux
- `drive_cwd` needs no `windows` crate and no subprocess. Windows keeps the
  per-drive working directory as **per-process** state in hidden `=X:` environment
  slots, inherited by children; `GetFullPathNameW("X:.")` — what the JVM's
  `toAbsolutePath` calls — is defined in terms of those, so reading them agrees with
  the Scala by construction. A drive never visited has no slot and Windows itself
  answers with the root, so that is the correct answer rather than a fallback
- Two places where fidelity beat instinct, both caught by the fixtures: a bare `C:`
  input keeps Windows **backslashes**, because `applyTildeAndDots` interpolates the
  `Path` verbatim while `resolveDriveRelPathstr` normalises separately; and
  `posix_abs` **fails** for a relative path containing a slash, because it reaches
  the cygdrive fallback with no drive letter, exactly as `winAbsToPosixAbs`'s
  `require` does

**Path parity fixtures (`test-data/path-parity/`)**

- `uni.apps.PathParityGen` writes a per-platform reference over six synthetic mount
  tables × 32 inputs × 3 fields, plus derived facts and `driveCwd` — 618 cases.
  Checked independently by `uni.PathParitySuite` and `rust/tests/path_parity.rs`
- Tables are chosen to pin one thing each: minimal root, drive mounts, cygdrive
  style, **overlapping** mounts, **one-to-many** reverse mapping, and fstab format
  with no root entry
- Every case is driven by `withMountLines` and a fake user, so nothing depends on
  the host's drives. The fixture is tagged with the platform that produced it,
  because Scala can only record the rules of the host it runs on; the Rust test
  takes `is_windows` from the tag and so verifies Windows semantics from any host.
  Regenerate on a second platform to add its block
- 15 Rust unit tests cover the pieces directly, including that the Windows rules
  run with `is_windows = true` regardless of host

**BUG — `NumPyRNG.randn` tail draws were displaced by 0.2115 (`NumPyRNG.scala`)**

- `ZIGNOR_R`, the Ziggurat's right edge, was `3.442619855899` — Marsaglia &
  Tsang's constant for *their* 256-level table, not NumPy's `3.6541528853610088`.
  It was also inconsistent with the file's own `ziggurat_nor_inv_r`, which is
  NumPy's and is supposed to be its reciprocal
- `ZIGNOR_R` is read in exactly one place, the tail sampler's `R + xx` return, and
  in no comparison. So the effect was confined to draws beyond the ziggurat edge —
  about 1 in 3900, or 0.026% — each returned 0.2115 too far from zero, with the
  other 99.97% of draws bit-exact against NumPy. That is invisible to a
  mean/variance check (it moves a 10,000-sample mean by ~6e-5) and to every
  reproducibility test, since it was deterministic
- **Impact:** anything reading the far tail — extreme quantiles, VaR/expected
  shortfall, tail-dependence, rare-event Monte Carlo — was drawing from a
  slightly wrong distribution. Ordinary uses of `Mat.randn`/`normal` were not
  measurably affected
- `nextLong`, `nextInt`, `nextDouble`, `uniform` and `nextBoundedInt` were never
  affected: they do not touch the Ziggurat
- Now verified against NumPy 2.4.6 draw-for-draw, and guarded three ways: the
  generator refuses to emit tables whose `R` is not `1/inv_r`, and both test
  suites pin specific tail draws to NumPy's exact bit patterns — an absolute
  check, so regenerating the fixtures cannot bless a wrong constant
- Found by the Rust port below. Building a second implementation of the same
  algorithm and demanding the two streams agree bit-for-bit is what exposed it:
  the mismatch was 266 draws in a million, all displaced by an identical
  0.2115, which is what identified `ZIGNOR_R` as the single constant involved.
  Nothing weaker would have caught it — the draws are correctly distributed
  apart from a shifted tail, so every distributional and reproducibility test in
  the suite passed both before and after

**NEW — Rust port of `NumPyRNG` (`rust/src/numpy_rng.rs`)**

- `NumPyRng` reproduces PCG64 XSL RR 128 and NumPy's SeedSequence expansion,
  giving the same stream as the Scala class for the same seed. The 128-bit state
  is a plain `u128` rather than the Scala version's two-`Long` split, which the
  JVM needs and Rust does not
- Exact by construction for `next_u64`, `next_i32`, `next_f64`, `uniform` and
  `next_bounded_u32`: integer arithmetic plus one exactly-representable division
  by 2^53
- `randn` agrees with NumPy bit-for-bit, and with the JVM on all but ~2.5 tail
  draws per million, where `Math.log1p` and C's `log1p` round differently by one
  ulp. Never a control-flow divergence: over 6M draws the wedge's `exp`
  comparison never disagreed, so the streams stay aligned rather than
  desynchronizing. The parity fixture snaps `randn` to a 2^-40 grid for this
  reason and this reason only
- Ziggurat tables are generated from the Scala source by `py/gen_ziggurat_rs.py`
  rather than transcribed, so the 768 constants cannot drift apart
- Cross-checked by `uni.data.NumPyRngParitySuite` and
  `rust/tests/numpy_rng_parity.rs` against one committed fixture
  (`test-data/numpy-rng-parity/`), covering 6 seeds × 7 draw patterns; neither
  side needs the other language installed. One pattern interleaves the methods,
  which is the only way to pin the half-draw `nextBoundedInt` carries in state

**Benchmark inputs are now identical across all three languages (`bench_tprf3.rs`)**

- `rust/src/bin/bench_tprf3.rs` drew its inputs from `StdRng` seeded with 42 and
  a Box–Muller transform, while `jsrc/tprf3Bench.sc` and `py/bench_tprf3.py` both
  seed 0 and draw `randn`/`standard_normal` for X, y, Z in order. The Rust column
  of the `uni.apps.Tprf3Bench` table was therefore measured on different matrices
  than the other two — a confound in a table whose whole purpose is comparison
- It now uses `NumPyRng::new(0)` with a row-major fill, verified element-for-element
  against NumPy: `Mat`, NumPy and `ndarray` are all row-major, so the same value
  lands at the same `(r, c)` in all three
- Rust timings from before this change are not comparable with ones after it. No
  committed table carried Rust numbers, so nothing published needed revising
- Drops the `rand` dependency, which the benchmark was its only user of
- `print_config` in the bench now documents what the `blas` feature is worth:
  ~2.3× on both large OOS rows, enough to turn OOS Recursive from a 2.2× loss
  against Scala into a 1.2× win, since Scala runs on JNIBLAS-backed OpenBLAS and a
  default pure-Rust build is not the like-for-like baseline. It inverts at the
  small size, where BLAS call overhead exceeds the kernel win

**BUG — `tprf3.py` autoproxy returned no OOS forecasts at all (`py/tprf3.py`)**

- `mintrain` (OOS Recursive) and `min_nona` (OOS Rolling) were passed down as
  `_t3prf`'s `min_obs`, which also gated **pass 2** and the **out-of-sample
  fit** — both cross-sectional regressions whose observation count is N, the
  predictor count, not T. With the default `mintrain = T/2 = 45` and N = 12,
  `_ols` demanded 45 valid rows out of 12 and returned NaN for every one, so
  `Sigma` came out all-NaN and every forecast with it
- Symptom was a clean cliff at `mintrain = N`: with N = 12, mintrain 12 produced
  77 forecasts and mintrain 13 produced **zero**. Affected autoproxy OOS
  Recursive and OOS Rolling; Cross Val was spared only because its call site
  never passed `min_obs`
- Both sites now take the identification floor — one more observation than the
  design has parameters — leaving `min_obs` to gate pass 1, where a time-series
  threshold belongs. Restores 44 and 59 forecasts on a T=90/N=12 case, matching
  `tprf3fast.py` to 6e-13
- This is the same defect v0.15.1 fixed in `Tprf3.scala` (`pass2MinObs = L + 1`).
  Scala had corrected *both* its pass 2 and its OOS fit; Python had neither, and
  fixing only pass 2 left the point forecast NaN while `yhat` came out correct —
  so the visible symptom survived the first half of the fix
- Bit-identical on all twelve fixture/procedure combinations in
  `test-data/tprf3-parity/`, which all have N ≥ 10 and so never tripped it

**`estimate3prf_fast` now rejects NaN input instead of returning all-NaN (`py/tprf3fast.py`)**

- The vectorized passes batch every per-column and per-row regression into one
  solve, which cannot carry the per-regression NaN masks `tprf3.py` applies. A
  single NaN therefore poisoned `AᵀA` and the function returned an all-NaN
  series, giving a caller no way to distinguish an unsupported input from a model
  that fitted nothing
- Raises `ValueError` naming the offending array and its NaN count, and pointing
  at `tprf3.estimate3prf` for data with missing values. NaN support is not
  implemented rather than broken — the Rust port declines the same way
- `tprf3.py` is unchanged here and still filters NaN rows per regression

**NumPy 3PRF gets the v0.15.1 OOS optimizations (`py/tprf3fast.py`)**

- v0.15.1 tuned the Scala OOS windows only, which made the published Py/Scala OOS
  ratios a comparison between differently-optimized algorithms rather than between
  implementations. All three techniques are now in `tprf3fast.py`, so the
  comparison is like-for-like again:
  - **Pass-1 cross products by downdate.** Every OOS Recursive and Cross Val
    window keeps all rows but one contiguous block, so `dZᵀdZ` and `dZᵀX` are the
    full-sample ones minus that block's contribution — O(drop·N·L) rather than
    O(keep·N·L). For a Cross Val window dropping one row that is O(N·L) instead
    of O(T·N·L)
  - **Column std by downdate**, via
    `Σ_kept(x−m_keep)² = (Σ_all(x−μ)² − Σ_drop(x−μ)²) − keep·(m_keep−μ)²`, with
    the same majority-kept guard and direct-recompute fallback as Scala and Rust
  - **Scaling folded onto the (L+1)-column operand.** `Zᵀ(X·D⁻¹) == (ZᵀX)·D⁻¹`
    and `(X·D⁻¹)·P == X·(D⁻¹·P)`, so the normalised window is never materialised —
    which also removes the per-window keep×N gather and divide
  - **Pass 2 in natural order.** `dpᵀ·Xᵀ == (X·dp)ᵀ`, so the small keep×(L+1)
    product is formed and transposed instead of taking products against Xᵀ. For
    Cross Val, pass 2 is a cross-sectional regression and therefore independent
    per row, so running it over all T rows yields the held-out row's design as a
    by-product: the forecast costs nothing and the only per-window gather is
    `L+1` wide
- Measured at T=650/N=40/L=2: OOS Cross Val 84.3 → 38.6 ms (2.2×), OOS Recursive
  30.6 → 21.7 ms (1.4×). Scala's lead on Cross Val halves as a result — 13.6×
  against the un-ported NumPy, 6.7× against the ported one — which is the measure
  of how much of the previously published gap was algorithm rather than language.
  At T=200/N=30: OOS Cross Val 13.1 → 8.5 ms, OOS Recursive 5.4 → 4.7 ms
- IS Full is untouched and bit-identical. The OOS forecasts move by ~1e-16 from
  reassociation, well inside the 1e-12/1e-9 tolerance the cross-language fixtures
  already use; verified against both `test-data/tprf3-parity/`'s Scala golden
  values and `py/tprf3.py`, the loop-based reference, on 2424 recorded quantities
- Unchanged where the downdate does not apply, matching where Scala and Rust draw
  the same line: autoproxy rebuilds the proxies each inner iteration, the
  downdates have no NaN-aware form, and OOS Rolling's kept set is the short window
  itself, so a direct pass is already cheaper

**Docs — Rust crate and its 3PRF numbers (`README.md`, `docs/MatDCheatSheet.md`)**

- New "Rust companion crate" section near the top of the README, covering the
  bit-identical NumPy RNG, `randn`'s one-ulp JVM caveat, the 3PRF procedures and
  the parity fixtures that pin them
- The Windows 3PRF table now carries a Rust column, and the cheat sheet gains a
  three-way section with both data sizes. Both state the build configuration,
  because it decides which language wins
- Python and Scala figures come from a single `uni.apps.Tprf3Bench` run so those
  ratios are internally consistent; the Rust column is a `--features blas` build
  measured separately, cross-checked by its pure-Rust baseline landing within 5% of
  the pure-Rust column the same run produced. The previously published median-of-3
  two-way numbers are retained in prose. The Linux and macOS tables are untouched
  and carry no Rust column — the crate has not been benchmarked there

## v0.15.1 — 2026-08-05

*v0.15.0 was built and published to the local Ivy repository but never released
to Maven Central, so this entry covers everything since v0.14.1. Same convention
as the unpublished v0.14.0 folded into v0.14.1.*

**BREAKING — `MatD(rows, cols)` removed (`MatFacades.scala`)**

- Two `Int` arguments used to select a `(rows, cols)` zero-matrix constructor.
  That was the one place where Ints meant *dimensions*; at every other arity —
  and for Doubles at every arity — Ints mean *values*, NumPy-style
  (`MatD(1, 2, 3)` is a 3×1 column of `1.0, 2.0, 3.0`, as `np.array([1, 2, 3])`
  is). Applies to `MatD`, `MatF` and `MatB` alike, via the shared `MatFacade`
- **Migration:** `MatD.zeros(r, c)` for a zero matrix, `MatD.empty` for 0×0, or
  `MatD(3.0, 4.0)` for a 2×1 column of values
- The overload is retained as a `@compileTimeOnly` **tombstone**. Deleting it
  outright would have left `MatD(3, 4)` compiling and silently resolving to the
  Double varargs overload — a 2×1 column instead of a 3×4 matrix. The tombstone
  turns that into a compile error naming the replacements. It should be deleted
  in a later release, once downstream code has migrated
- Note this cannot be covered by a `compileErrors` unit test: munit's
  `compileErrors` runs the typer only, while `@compileTimeOnly` is enforced in a
  later phase. See `src/test/resources/tombstone-check.md`
- NumPy draws the same line by naming rather than by argument type:
  `np.array([1, 2])` vs `np.zeros((3, 4))`

**Fix — `Mat.scale(center = false, doScale = true)` (`Mat.scala`)**

- The divisor is now the root-mean-square of the (possibly centered) values with
  Bessel's correction, `sqrt(Σc²/(n−1))`, computed from the data actually being
  scaled. Previously it always divided by the CENTERED std, even when
  `center = false`
- `center = true` (the default) is **unchanged** — centered data has zero mean,
  so its RMS is exactly the sample std. Only the uncentered case moves
- Why: dividing uncentered data by a statistic that measures only variation
  leaves the result unbounded when the mean dwarfs the sd. A column of
  1000 ± 0.001 scaled to ≈1e6 instead of ≈1, inflating the condition number of
  any design built from it. The RMS bounds every scaled column to unit RMS, and
  it is one rule that specializes to the sample std when centered rather than
  two cases
- This also matches R's `scale(x, center = FALSE, scale = TRUE)`, which the
  method's docstring already claimed to follow. Note sklearn's
  `StandardScaler(with_mean = False)` uses the centered std instead, so uni
  differs from sklearn here

**Array → Mat / CVec / RVec conversions (`Mat.scala`, `VecExts.scala`, `MatFacades.scala`)**

- New extension methods on arrays: `arr.toCVec` (n×1), `arr.toRVec` (1×n),
  `arr.toMat` (column), and `.toMat` on `Array[Array[T]]` and `Seq[Array[T]]`
  (row-major). A 1-D array becomes a column, matching `MatD(…)` / `CVec(…)`
- New `Mat.fromRows` (`Array[Array[T]]` and `Seq[Array[T]]` overloads) — the
  first 2-D factory in the library; also surfaced as `MatD.fromRows`. Previously
  the only route was `MatD(rows, cols, arr2d.flatten)`
- New `apply` overloads taking arrays on `CVec`, `RVec`, `Mat`, and the
  `MatD`/`MatB`/`MatF` facades
- **Fixes a wrong-shape result:** `CVec(arr)` / `RVec(arr)` previously bound the
  varargs overload with `T := Array[Double]`, and `Mat(arr)` / `Mat(arr2d)` bound
  the scalar lift — all four produced a **1×1 matrix holding the array object**
  rather than a vector or matrix of its elements. The scalar lift `Mat(42.0)` →
  1×1 is unchanged
- `Mat.apply(Array)` carries `@targetName` because `Array[T]` and a bare `T`
  erase to the same signature
- New `Mat.wrap(arr, rows, cols)`: explicit zero-copy wrapping. All the new
  conversions **copy**, since `Mat` is mutable (`m(r,c) = v` writes into the
  backing array) and aliasing would make the matrix and the caller's array share
  state in both directions. `Mat.create` and `MatD(rows, cols, data)` still
  alias — unchanged, now documented

**Fixes (`Tprf3.scala`)**

- `estimate3prf(…, pls = true)` returned **all-NaN whenever N < 10**. Pass 2 is a
  cross-sectional regression whose observation count is N, but it was gated on
  `minObs` (a time-series guard, default 10). Now gated on `L + 1`, the
  identification floor. Every real predictor count downstream is below 10, so
  this affected essentially every call
- Fixing that made the pls OOS forecast branch reachable for the first time and
  exposed a latent transpose bug: `xt - colMeans.T` subtracted an N×1 from a 1×N,
  broadcasting to N×N. Now `xt - colMeans`
- `pls1Fit` no longer aliases the caller's `y` array

**Additions (`Tprf3.scala`)**

- `plsClosedForm(y, X)`: vectorized closed form of the PLS-variant 3PRF
  (autoproxy L=1, no intercept in passes 1–2). Both passes collapse to
  projections, replacing the N+T separate OLS solves — 4–6× faster to fit than
  the iterative path. Requires NaN-free input
- `pls1Fit(x: Array[Array[Double]], y: Array[Double])`: array-friendly wrapper
- `Pls3prfModel`: retains phi/sigma/beta *and* the column mean/scale, so
  `predict(rawRow)` takes an un-normalized row (`Tprf3Result.estimateYhat`
  silently requires a pre-scaled one)

**Performance — 3PRF out-of-sample procedures (`Tprf3.scala`)**

- The OOS windows no longer materialize the scaled predictor block. Column
  scaling commutes with both products the filter takes against X —
  `Z'·(X·D⁻¹) == (Z'·X)·D⁻¹` and `(X·D⁻¹)·P == X·(D⁻¹·P)` — so the scaling now
  lands on a matrix with `L+1` columns and `X·D⁻¹` is never built. OOS Recursive
  passes a plain slice view and allocates nothing window-sized for X
- Pass 2 runs in natural order: `B2' = X·designPhi·PtPinv'` yields Sigma
  directly, where the previous `designPhi.T *@ X.T` read **both** operands
  through transpose views
- Each window's pass-1 cross products are now downdated from full-sample ones
  (`FullSample.pass1Downdated`) rather than recomputed: the Cross Val window
  drops an interior block, the Recursive window the suffix `[end, T)`, so both
  cost O(drop·N·L) instead of O(keep·N·L). Only valid when the proxy matrix is
  the same for every window, so autoproxy and the pls branch keep the direct path
- `yhat` is computed lazily (`TailResult`): only IS Full reads the fitted series,
  while every OOS window reads just the point forecast
- Net on Windows (T=650, N=40, L=2): OOS Recursive 3.6 → 1.8 ms, OOS Cross Val
  7.4 → 7.1 ms. **The NumPy twin was not tuned this round**, so the published
  ratios are no longer like-for-like algorithm work — see the README note

**Additions — Rust port (`rust/`)**

- `t3prf` crate: a Rust implementation of the three IS/OOS procedures, matching
  the Scala results to ~3e-15 relative. Carries the same optimizations plus a
  Cross Val specialisation that avoids gathering X at all — `X_kept·dps` is
  `X_full·dps` with the dropped rows skipped, so the only per-window copy is
  `L+1` wide rather than `N` wide
- Optional `blas` feature routes ndarray's matmul through a system OpenBLAS,
  worth ~3× on the OOS paths, whose gemms are skinny. Set `OPENBLAS_NUM_THREADS=1`:
  the window loop is already parallel, and nesting BLAS threads inside it costs ~10%
- Fixes carried over from reviewing the port against the Scala reference: the
  out-of-sample R² is measured against the prevailing training-window mean
  (`rollfore`) rather than the full-sample mean, the recursive training window is
  `[0, t-1)`, the `min_obs` guard is honoured, and the Cross Val drop block is
  clipped with signed arithmetic

**Additions — cross-language parity test**

- `test-data/tprf3-parity/`: committed input fixtures at 17 significant digits
  plus `scala-reference.txt`, 2424 reference values across 3 sizes × 4 procedures
- `uni.stats.Tprf3ParitySuite` (MUnit) and `rust/tests/scala_parity.rs` both check
  against those files, so neither test needs the other language installed — a
  change that moves one implementation fails on that side alone, localizing drift
- Regenerate with `sbt "runMain uni.apps.Tprf3ParityGen"`, and only when the
  values are meant to move

**Benchmark harness (`jsrc/tprf3Bench.sc`, `uni.apps.Tprf3Bench`)**

- Reports Rust alongside Python and Scala when a release binary is already built,
  gated on its presence rather than invoking cargo — so the Scala/Python
  comparison still runs on a machine with no Rust toolchain. Both Rust builds land
  at the same path and differ ~3× on the OOS rows, so the binary reports its own
  configuration and the table states which one produced the numbers. Warns when
  the binary is older than `rust/src`
- Ratio cells within 5% now render `≈ tied` instead of `1.0× slower`, which
  presented run-to-run noise as a directional result
- IS Full is sampled at least 200 times with the heap settled first. At `loops`
  sized for the OOS procedures it saw only a few ms of measurement, and GC pauses
  from the neighbouring OOS sections moved its median by 2× (Large read 0.56 ms
  against 0.25 ms measured standalone)
- Python discovery prefers WinPython installs found under `/opt/winPython`,
  globbed rather than hard-coded, and probes candidates with `import numpy`
  instead of `--version` — the previously preferred install has a broken numpy
  that passed the old check and then failed inside the bench script
- The documented `-python <exe>` override was parsed but never read; it now works,
  with MSYS2-style paths resolved. Added `-norust`
- The NumPy BLAS name in the section header is read from `show_config('dicts')`;
  the old text scan returned `?` on builds that emit JSON-ish output

## v0.14.1 — 2026-07-10

*(v0.14.0 was tagged but never published; this entry covers everything since
v0.13.4, including all changes originally staged for v0.14.0.)*

**Performance — 3PRF OOS hot path (`Tprf3.scala`, `Mat.scala`)**

- NaN presence is now detected once per `estimate3prf` call (`anyNan` over X, y, Z)
  and gates NaN-free fast paths throughout: `stdCols`/`colMean` skip the
  per-element NaN test and per-column observation counts, and `nanOls` skips the
  row scan and `selectRows` copies entirely (with no NaNs every row is kept, so
  the filtered fit equals the direct one)
- `nanStdCols` / `nanMeanCols` rewritten as row-major sweeps — the same
  per-column accumulation order (bit-identical results) but sequential memory
  access over the row-major backing array instead of striding cols×8 bytes/step
- OOS Cross Val: the dropped window is a contiguous block [lo, hi), so the
  `setdiff` Set build + `selectRows` copies are replaced by
  `standardizeDropRows`, which fuses the row drop, the column std, and the
  normalize into one pass-set with a single output allocation. Clean (NaN-free)
  inputs go further via `standardizeDropRowsInc`: full-data column stats are
  computed once per call and each window's std becomes an O(drop·N) downdate
  instead of an O(keep·N) recompute, with a cancellation guard that recomputes
  directly when the kept set is not the majority. Downdated stds drift ≤ ~1e-13
  from the two-pass form (not bit-identical)
- OOS Recursive / Rolling: training windows are read through zero-copy slice
  views — `standardize` reads the view stride-safely and emits one fresh
  contiguous matrix, so no intermediate window copy is materialized
- `withIntercept` writes `[1 | X]` into a single buffer instead of allocating a
  `ones` column and routing through `hstack`
- `Mat`: `fastBinOp`'s broadcast branches (1×N row, N×1 column, and the
  strided-view forms) now run in parallel above a dedicated 64K-element
  threshold (`bcastRows`) — previously single-threaded at any size. The
  threshold is higher than the usual 4096 because `IntStream.parallel()` setup
  (~100 µs measured) makes medium-sized broadcasts slower in parallel
- Measured (`jsrc/tprf3Bench.sc` side-by-side, Windows 11, netlib Java11BLAS,
  vs Python 3.14.6 / NumPy on OpenBLAS; medians of 25 timed calls per OOS
  procedure after explicit warm-up):

  | Scenario | Python | Scala | Ratio |
  | :--- | ---: | ---: | :--- |
  | IS Full (Small: T=200, N=30, L=2) | 0.12 ms | 0.06 ms | 2.1× |
  | OOS Recursive (Small) | 5.47 ms | 1.00 ms | 5.5× |
  | OOS Cross Val (Small) | 13.89 ms | 1.40 ms | 9.9× |
  | IS Full (Large: T=650, N=40, L=2) | 0.36 ms | 0.34 ms | ~tie |
  | OOS Recursive (Large) | 32.59 ms | 3.60 ms | 9.1× |
  | OOS Cross Val (Large) | 87.65 ms | 7.37 ms | 11.9× |

**Benchmarks — measurement fairness and stability**

- `Tprf3Bench` / `jsrc/tprf3Bench.sc` / `py/bench_tprf3.py`: each OOS procedure
  is explicitly warmed before timing (previously they were timed cold — JIT and
  ForkJoin/OpenBLAS spin-up landed in the samples) and readings are the median
  of 25 individually-timed runs instead of a mean over 5 (which showed 5–55 ms
  spreads for identical code). The Scala driver now captures the Python output
  and prints a side-by-side markdown comparison table (Python vs Scala with
  ratio) in the MatDCheatSheet style
- `py/tprf3fast.py` (the benchmark-fairness twin): gains the same once-per-call
  NaN detection gating `np.std` vs the slower `nanstd` machinery; the three
  `lstsq` passes are replaced by `_ols` normal-equations solves — the 3PRF
  designs have only L+1 columns, so AᵀA is tiny and `solve` beats the SVD
  driver several-fold, with a rank-revealing `lstsq` fallback if AᵀA is
  singular; OOS Cross Val drops the contiguous block directly instead of
  `setdiff` indexing
- `jsrc/tprf3Bench.sc`: python interpreter discovery no longer relies on a
  hard-coded WinPython install path — it scans every `python3`/`python` on
  PATH and picks the first that is runnable *and* has numpy (skipping broken
  shims such as the Microsoft Store app-execution alias, and looking past a
  numpy-less `/usr/bin/python3` to a numpy-capable homebrew python). New
  `-python <exe>` flag overrides discovery (validated rather than silently
  falling back)

**Bug fixes — view correctness (`Mat.scala`)**

Several operations read the raw backing array (`m.tdata`) directly, which for a
zero-copy view (e.g. a full-width row slice, `offset > 0`) is the *parent's* storage —
producing silently wrong results (wrong elements and wrong length). All now use
stride/offset-aware access:

- `gt`, `lt`, `gte`, `lte`, `:==`, `:!=` — rewritten via `m.map`
- `isnan`, `isinf`, `isfinite` — rewritten via `m.map`
- `std`, `variance` (general, non-Double path) — sum of squares now accumulates
  stride-aware instead of folding over the raw array
- `filterRows` — replaced `System.arraycopy` (which assumed column stride 1 and
  produced garbage for transposed matrices) with a stride-aware element copy

**Bug fixes — semantics**

- `containsNaN`: now checks `Numeric.toDouble(v).isNaN` (correct for Double, Float,
  and the `BigNaN` sentinel) instead of per-element `toString == "NaN"`
- `linspace(start, stop, num = 1)`: no longer truncates a fractional `start`
  (previously returned `start.toInt`)
- `power(n: Int)`: negative exponents are rejected before computing instead of
  throwing mid-loop after wasted work
- Tuple factory `Mat[T]((…), (…))`: `Float`, `Double`, `BigDecimal`, and `Long`
  elements are now *converted* to the target element type instead of cast —
  previously `MatD((1.0, 2.5f))` threw `ClassCastException`, `MatB((1, 2.5))`
  threw `ArrayStoreException`, and `Long` elements were rejected outright
- `saveCSV` on `MatB`: `BigNaN` now honors the `nanAs` parameter like Double/Float
  NaN (default `"NaN"`) — previously it was hard-coded to `"N/A"` regardless of
  `nanAs`, so a `loadMatB`/`saveCSV` round-trip silently changed the NaN spelling
- `proc(...).timeout(ms).run()` / `.stream(...)` now return promptly when the timeout
  fires instead of blocking until the child process exits. On a forced-timeout kill,
  orphaned grandchildren (e.g. bash's `sleep`) can keep the stdout/stderr pipes open,
  so the reader threads never saw EOF and the drain-thread joins blocked for the
  child's full lifetime (a 200 ms timeout on `sleep 10` took ~10 s, longer with an
  orphaned child). `awaitProcess` now reports whether it timed out, and `run`/`stream`
  bound the drain joins in that case (the drain/reader threads are daemons, so
  abandoning them is safe). Status is unchanged (`-1` on timeout)

**API additions**

- `<`, `<=`, `>`, `>=` operator aliases for `lt` / `lte` / `gt` / `gte` (scalar `T`
  and `Int` overloads, returning `Mat[Boolean]`), so NumPy-style `m > 0.0` now works.
  Equality remains `:==` / `:!=` — `==` and `!=` are defined on `Any` and cannot
  return `Mat[Boolean]`
- New `MatElem[T]` type class (`MatElem.scala`, exported from `uni`): bundles the
  Double→T conversion, precision-aware sqrt, and NaN sentinel, with givens for
  Double, Float, Big, and plain BigDecimal. Methods that previously dispatched on
  `ClassTag.runtimeClass` (sqrt, norm, std, round, power, percentile/median,
  nanToNum, corrcoef, rolling aggregations, arange/linspace, scale, describe,
  pct_change, qrDecomposition, eigenvalues, ~^, the tuple factory) now take
  `using MatElem[T]` — resolved silently from companion scope for normal callers;
  unsupported element types become compile-time errors instead of runtime throws.
  16 of 26 runtime-dispatch blocks deleted; the rest are per-type kernel selection
  and Double-only LAPACK gates

**API changes (breaking) — continued**

- `m.svd` returns **economy** shapes: U is nRows×p and Vt is p×nCols
  (p = min(nRows, nCols)) instead of full nRows×nRows / nCols×nCols — full U was
  O(n²) memory for tall-skinny regression matrices and no consumer (lstsq, pinv,
  matrixRank) ever read past column p. Reconstruction is `U *@ diag(s) *@ Vt`
  with a p×p sigma
- `round` / `power(Double)` / `nanToNum` on `MatB`: a non-finite Double result now
  becomes `BigNaN` instead of throwing `NumberFormatException` from
  `BigDecimal(Double.NaN)`
- `scale()` now standardizes with the **sample** standard deviation (ddof = 1,
  matching R's `scale()` and the inference convention, and consistent with
  `Tprf3.nanStdCols`) instead of the population std — values shrink by
  √(n/(n−1)). `m.std` itself is unchanged (population, NumPy `ddof=0` parity);
  the doc comment spells out both conventions
- Exception types are now consistent across the API — `IllegalArgumentException`
  (via `require`) for bad arguments/bounds, `UnsupportedOperationException` for
  unsupported element types, `ArithmeticException` for numerical failure
  (singular matrix, LAPACK `info ≠ 0`). Changed: `slice(rows, cols)` out of
  bounds threw `IndexOutOfBoundsException`, `power(n < 0)` threw
  `UnsupportedOperationException` — both now `IllegalArgumentException`

**Performance — continued**

- `Tprf3`: all K&P `J(k) = I − (1/k)·1·1'` products rewritten as row/column
  centering (`J(T) *@ M` ≡ subtract column means) instead of building a dense
  T×T matrix and multiplying — O(T·N) instead of O(T²·N). The always-on IS Full
  alpha block's `Xn' *@ J(T)` was the dominant cost of the whole benchmark and
  hypersensitive to BLAS/threading state (9.7 vs 75 ms across machine states for
  identical code). After: IS Full Large (T=650, N=40) ≈ **2.5 ms** without avar
  (was 56 ms same-machine), ≈ 21 ms with avar (was 138 ms). Affected sites:
  `estimate3prf` alpha and avar blocks, `tprfClosedForm`, `degreesOfFreedom`;
  `jMat` deleted, `centerRows` helper added. Validated bit-equivalent against
  the MATLAB K&P references (`jsrc/verifyTprfResults.sc`: max diff ≤ 4.4e-16).
  For benchmark fairness the same rewrite was applied to `py/tprf3fast.py`
  (verified against its explicit-J formulas at ≤ 4e-13): Python IS Full Large
  drops 10.0 → 1.8 ms, making IS Full roughly a tie — the honest result, since
  both sides are dominated by the same two batch solves. Also fixed a latent
  NumPy 2.x incompatibility in its avar loop (`float(1-element array)` was
  removed in NumPy 2.0; now `.item()`)
- `eigenvalues()` on `Mat[Double]` routes through LAPACK `dgeev` (eigenvalues-only,
  no eigenvector computation) instead of 500 unshifted QR iterations — O(n³) once
  with exact results (and correct real parts for non-symmetric input); the QR
  fallback remains for Float/Big
- Plain `*` (element-wise multiply) now takes the same contiguous-Double fast path
  as `*:*` — previously it always used the boxed generic loop
- New N×1 column-broadcast fast path in `+`, `-`, `*`, `*:*`, `/`
  (e.g. `m - m.mean(axis = 1)`); previously only 1×N row broadcasts had one and
  column broadcasts fell to the boxed path
- `Double` autoboxing eliminated from the remaining `Mat[Double]` hot paths,
  driven by JFR profiling of `jsrc/tprf3Bench.sc` (boxed `java.lang.Double`
  allocation samples 188 → 0). `MatData._tdata: Array[T]` erases to `Object`, so
  the generic element accessor and `Numeric`/`Fractional` dispatch boxed every
  read; each site now branches to a primitive `Array[Double]` path under a
  `ClassTag == Double` guard (correct for views via the stride equation). Sites:
  row/column extraction (`m(i, ::)`, `m(::, j)`), `m(Range, Range)` slicing,
  `inverse`/`luDecompose` (shared primitive-LU helper), `zeros`/`ones`/`eye`,
  `randn`/`normal`/`uniform` (primitive fills preserving RNG call order), `power`
  (both overloads), `hstack`, `map`/`zipMap`, and the `Tprf3` OOS hot path
  (`atD` reads, `java.lang.Double.isNaN`, the rsq post-processing loops). Result
  (Large, T=650 N=40 L=2, JVM 21): OOS Recursive 42 → 21 ms, OOS Cross Val
  77 → 56 ms, IS Full 1.3 → 0.55 ms.
- Client-facing element boxing eliminated for `MatD`/`MatF`: the ordinary `m(i, j)`
  read and `m(i, j) = v` write (and the rest of the indexing family) on a
  `Mat[Double]`/`Mat[Float]` no longer allocate a `java.lang.Double`/`Float` for
  external (`import uni.data.*`) callers — no special accessor needed. The generic
  `apply(i,j): T` / `update(i,j,v: T)` box because `Array[T]` erases to `Object[]`;
  a new package-level facade (`MatDOps.scala`) re-supplies the **complete** family —
  scalar access/assignment, slices, boolean masks, fancy `Array[Int]` indexing,
  slice assignment, and `at` — specialized to `Mat[Double]` and reading the primitive
  backing array directly. (Scala 3 extension overloads don't merge across receiver
  specificity, so adding any `Mat[Double]` `apply` shadows the entire generic family
  for that receiver — hence the whole family is re-supplied.) These win by specificity
  for a `Mat[Double]` receiver; in-package `import Mat.*` sites keep the generic path.
  The `Mat[Float]` twin (`MatFOps.scala`) is generated from `MatDOps.scala` by a
  `build.sbt` sourceGenerator (generated into `sourceManaged`, never checked in) so the
  two cannot drift. Verified at the bytecode level (`daload`/`faload`, no `*.valueOf`)
  and by JFR allocation profiling (zero boxed-scalar samples on the element path).

**Internals**

- TASTY transparency fix: `object CVec` / `object RVec` moved from inside
  `object Mat` to package level (VecExts.scala), constructing through new
  `private[data]` cast bridges `Mat.mkCVec` / `Mat.mkRVec`. Inside `object Mat`
  the opaque types are transparent (`CVec[T] = Mat[T]`), so every method
  declared there recorded `Mat[T]` return types in TASTY, breaking typed
  dispatch for external callers; at package level the signatures stay
  `CVec[T]`/`RVec[T]`. The companions' extension methods (accessors,
  converters, scalar ops, `update`) moved into `VecOps` alongside the existing
  `.T`/`*@` overloads and now simply delegate via `asMat` — the
  inside-object-Mat recursion hazards (and the raw `MatData` field access they
  forced) no longer apply. Because the package-level companions are no longer
  in the opaque types' implicit scope, `uni/package.scala` now forwards
  `export uni.data.VecOps.*` so `import uni.*`-only clients keep (and gain
  TASTY-correct versions of) the full vector API — verified from an external
  scala-cli script (`jsrc/tastyCheck.sc`): `val rv: RVecD = cv.T`,
  typed `*@` dot/outer products, `show` labels, and `CVec(…)` factories all
  dispatch correctly against the published jar
- The MatD/MatB/MatF facades (~80 near-identical forwarders × 3) now share one
  `private[data] trait MatFacade[T: ClassTag: Fractional: MatElem]`; the only
  per-type members left are an abstract `fromBig` (CSV element conversion),
  MatD's Double-only extras (leastSquares, signal processing, `zeros(n)`/
  `ones(n)`/`randn(n)`/`rnorm(n)`, specialized RNG fills), and one-line
  `object MatB` / `object MatF` declarations. Behavioral nuance: facade
  Double-argument conversions now go through `MatElem.fromDouble`, so e.g.
  `MatB.full(r, c, Double.NaN)` produces `BigNaN` cells instead of throwing
  from `BigDecimal(NaN)` (consistent with this release's MatB non-finite policy)
- File split (first step): the facades, `MatFacade`, `LeastSquaresResult`, and
  the `MatD`/`MatB`/`MatF`/vector type aliases moved from Mat.scala to a new
  `MatFacades.scala` (Mat.scala: 5,352 → 4,860 lines). Pure relocation of
  package-level definitions — no dispatch or API change
- File split (completed): three method groups with no companion-dispatch
  constraint moved out of `object Mat` into sibling files, re-exported inside
  `object Mat` (`export MatXxxOps.*`) so they remain companion members —
  implicit-scope and `import Mat.*` dispatch are byte-for-byte unchanged for
  clients (verified by the full suite plus `jsrc/docCheck.sc` /
  `jsrc/tastyCheck.sc` against the published jar):
  - `MatMathOps.scala` — trig/hyperbolic/floor/ceil/log10/log2/trunc and the
    ML activations (sigmoid, relu, leakyRelu, softmax, logSoftmax, elu, gelu,
    dropout) plus their shared `mapToDouble` kernel
  - `MatPandasOps.scala` — sort/argsort/nlargest/nsmallest/between/unique/
    nunique/valueCounts, diff/shift/pct_change, percentile/median (+ the
    private `percentileOf` kernel), describe, idxmin/idxmax, histogram, and
    the `rolling` entry point (`class RollingWindow` itself stays in Mat.scala)
  - `MatSignalOps.scala` — polyfit/polyval/convolve/correlate companion methods
  Mat.scala: 4,860 → 4,025 lines. Internals widened to `private[data]` for the
  new files: `fastD`, `fillD`, `nanFill`. One subtlety the new files must
  respect: the opaque type must be imported as a direct member
  (`import Mat.Mat`) — the package-level forwarder (`export Mat.{Mat, …}`)
  cannot be elaborated while `object Mat` is mid-completion with the
  `export MatXxxOps.*` clauses (cyclic; manifests as "Not found: type Mat")

- The ~25 hand-copied Double fast-path guards
  (`runtimeClass == classOf[Double] && isContiguous && offset == 0 && …`) are now
  one pair of inline helpers, `fastD` / `fastD2`; `+`, `-`, `*:*`, `/` share a
  single `fastBinOp` kernel (also removing the mid-expression `return`s)
- ~350 lines of identical trig/activation loops (sin, cos, tan, arcsin, arccos,
  arctan, sinh, cosh, tanh, floor, ceil, log10, log2, trunc, leakyRelu, elu, gelu)
  collapsed to one-liners over a shared stride-aware `mapToDouble` kernel — which
  also gains the parallel contiguous-Double fast path these methods never had
- Thread safety: `globalRNG` is `@volatile` and every fill captures the generator
  once, so a concurrent `setSeed` cannot interleave two generators within one
  fill (NumPyRNG itself remains single-thread-reproducible, same contract as
  NumPy's global generator); print options are an immutable `PrintConfig` swapped
  atomically and `formatMatrix` reads one consistent snapshot
- Source hygiene in `Mat.scala`: removed first-person scaffolding comments
  ("Phase 0", "Choke Point", "your legacy code", "exactly like your tests"),
  a stray debug `println`, and commented-out code; `@annotation.unused` removed
  from public API methods (`svd`, `lstsq`, `matrixRank`, `eig`, `pinv`,
  `cholesky`, `arange`, `apply(unit)`, `RVec.zeros`) — where the `Fractional`
  evidence is intentionally unused (Double-only LAPACK kernels) the annotation
  now sits on the parameter, with a comment explaining it restricts the API to
  numeric element types

**API changes (breaking)**

- `MatD(1.0, 2.0, …)` / `MatB(…)` / `MatF(…)` flat varargs now build a **column**
  vector (n×1), matching `Mat(…)`, `CVec(…)`, every vector-producing factory
  (`randn`, `arange`, `linspace`, `fromSeq`), and Breeze's `DenseVector(…)` —
  previously these were the lone row-vector outliers. The `ReferenceGuide`
  examples written against column semantics now behave as documented. For an
  explicit row vector use `MatD.row(…)` / `Mat.row[T](…)` / `RVec(…)`
- `m ~^ 0.0` is now element-wise all-ones, matching `m ~^ 0` and NumPy `**`
  semantics — previously it returned the identity matrix (matrix-power semantics
  leaking into an otherwise element-wise operator)
- Removed `cloneMat` — it copied the entire parent array and dropped the view
  offset (wrong data for views); use `copy` / `matCopy`
- Removed `inspect` — never produced meaningful output
- `def data` is now `private[data]` — it exposed the raw backing array (the
  *parent's* storage for views), bypassing all layout invariants; use `toArray`
  or `flatten` for a flat copy
- Relaxed constraints: slicing (`m(::)`, `m(r, ::)`, `m(rows, cols)`, …), `head`,
  `tail`, `filterRows`, `applyAlongAxis`, `vsplit`, `hsplit`, and `split` no longer
  require `Fractional[T]` — they now work for any element type (e.g. `Mat[Int]`)

**Performance**

- New shared helpers `fillD` / `sumD` apply a uniform 4096-element threshold before
  going parallel across all Double fast paths (`+`, `-`, `*:*`, `/`, scalar ops,
  `unary_-`, `sigmoid`, `relu`, `sum`, `mean`, `std`, `variance`). Previously only
  scalar `/` had the threshold; every other op paid fork/join overhead on small
  matrices. Confirmed on Tprf3Bench Large: IS Full 9.7 ms vs 13 ms documented for
  v0.13.4 (the avar block does ~1,300 small-matrix ops per call)
- `sumD` rewritten from `DoubleStream.sum` to a chunked parallel sum over an
  8-accumulator unrolled kernel (independent accumulators break the FP-add latency
  chain; fixed chunk boundaries keep results deterministic). NumPy 2.4.1's
  SIMD reductions had overtaken the old implementation; measured on the
  bench.sc 1000×1000 suite (JVM 21):
  `sum` 0.45 → **0.09 ms**, `mean` 0.45 → **0.09 ms**, `std` 1.46 → **1.12 ms**
  (NumPy 2.4.1: 0.25 / 0.27 / 3.28 ms — both reductions flip from ~1.8× losses
  back to ~2.8× wins). Note: plain summation replaces DoubleStream's compensated
  summation, so last-ulp rounding of `sum`/`mean`/`std`/`variance`/`cov` may
  differ from v0.13.x; all 2,219 tests pass unchanged

**Tests**

- `ViewOpsSuite`: regression suite running every fixed operation against an offset
  row-slice view and a transposed matrix, compared against `matCopy` results
- `MatSemanticsSuite`: pins `~^` element-wise semantics, the `power` guard,
  `linspace(num=1)`, `containsNaN` (Double and BigNaN), `Fractional`-free
  slicing/splitting on `Mat[Int]`, the comparison-operator aliases (including
  offset-view correctness and precedence vs arithmetic), and tuple-factory
  element conversion for all numeric element types

**Build**

- `Compile / run / fork := true` (with `connectInput` and logger-routed output so
  `sbt --client` sessions see it): benchmarks now run in a fresh JVM instead of the
  long-lived sbt server, whose accumulated heap/JIT state inflated allocation-heavy
  timings (IS Full Large measured 29–67 ms in-server vs 9.7 ms forked), and the
  Vector API `javaOptions` (`--add-modules=jdk.incubator.vector`) now actually
  apply to `run` — previously they were silently ignored
- Tprf3Bench (Large, forked, this machine): IS Full 9.7 ms, OOS Rec 24 ms,
  OOS CV 61 ms — all at or better than the v0.13.4 documented numbers

**Docs**

- Windows benchmark tables in `README.md` and `docs/MatDCheatSheet.md` re-measured
  once more at release time, all on the same (faster) machine: NumPy 2.4.6 /
  Python 3.14.6 vs uni 0.14.1 / JVM 21, min times. MatD wins 8/9 scored ops vs
  NumPy — the matmul row is now an honest fallback-vs-native comparison (netlib
  JNIBLAS could not load `libopenblas.dll` on that machine, so MatD/Breeze matmul
  ran pure-JVM while NumPy used native OpenBLAS; level where JNIBLAS loads) — and
  6 wins + 1 tie over Breeze's 7 scored ops (geomean ~4.3×). 3PRF tables updated
  with the v0.14.1-tuned numbers (IS Full ≈ tied, OOS Recursive 9.1×,
  OOS Cross Val 11.9×). The Linux/macOS tables are current as measured on their
  own machines. Version references across the docs now cite v0.14.1 (v0.14.0 was
  never published)
- Refreshed all benchmark tables in `README.md` and `docs/MatDCheatSheet.md` with
  same-day, same-machine measurements of uni 0.14.x vs NumPy 2.4.1 vs Breeze 2.1.0
  (JVM 21): MatD wins 9/9 scored ops vs NumPy and wins or ties 9/9 vs Breeze
  (geomean ~6.2×); 3PRF tables updated to the post-centering numbers with both
  implementations optimized (loops=5 OOS measurements): IS Full 1.2/1.3 ms tied,
  OOS Recursive 270/42 ms (6.4×), OOS Cross Val 720/77 ms (9.4×)
- `docs/ReferenceGuide.md`: added the eleven sections its table of contents promised
  but never delivered (Indexing and Slicing, Arithmetic, Broadcasting, Linear Algebra,
  Statistics, Element-wise Math, Machine Learning, RNG, Data Manipulation,
  Comparison/Boolean, Display), plus the new column-vararg factories and the
  `MatD(3, 4)`-is-zeros vs `MatD(3.0, 4.0)`-is-a-vector gotcha
- Fixed examples that never compiled: `docs/QuickStartGuide.md` used nonexistent
  `m > 5.0` / `m < 0.0` comparison operators (Mat has only `gt`/`lt`/`gte`/`lte`)
  and `Mat.randn[Double](r, c)` (randn is not generic); `docs/MatDCheatSheet.md`
  listed nonexistent `MatD.from(arr, r, c)` (now `MatD(r, c, arr)`)
- Corrected `.norm` (vector-only; matrices need `norm("fro")`), `cov` (NumPy
  rows-as-variables convention), and `sort()` (flattens by default) descriptions
- New `jsrc/docCheck.sc` compile-checks and runs every ReferenceGuide/QuickStart
  snippet against the published library — this is what caught the errors above

---

## v0.13.4 — 2026-05-23

**Performance — Double unboxing elimination (`Mat.scala`)**

Profiling of the 3PRF benchmark revealed that generic `Numeric[T]` / `Fractional[T]`
dispatch was boxing every `Double` operand.  All high-frequency operations on contiguous
`MatD` arrays now have dedicated fast paths that cast `tdata` to `Array[Double]` and use
raw arithmetic, bypassing the typeclass layer entirely.

Operations that gained fast paths:
- `+`, `-`, `*:*` (Hadamard element-wise): same-shape parallel and 1×N broadcast
- `unary_-`: parallel negation
- Scalar `+(T)`, `-(T)`, `*(T)`, `/(T)`: parallel scalar broadcast (all four operators)
- `sum(axis=0/1)`: direct while-loop accumulation, no `Numeric.plus` dispatch
- `std(axis=0/1)`: two-pass direct loop (mean then variance), no `Array.tabulate` boxing
- `/(other: Mat[T])`: same-shape parallel and 1×N broadcast division

**Performance — 3PRF (`Tprf3.scala`)**

`nanStdCols`, `nanMeanCols`, `nanMean`, `nanOls`: replaced `.collect`/`.filter`/`.map`/`.sum`
chains on ranges (which produce `Seq[Double]` and box every element) with explicit `while`
loops accumulating into `Double` locals and `Array.newBuilder[Int]`.

**Bug fix — nested-parallelism regression in scalar `/(T)`**

The initial `/(T)` fast path used `parallelSetAll` unconditionally, which caused severe
fork/join pool thrashing when called inside the OOS parallel loop on small vectors
(e.g. the 1×N result of `sum(axis=0)` divided by row count in `centerColumns`).
Fixed by using a sequential while loop for arrays smaller than 4096 elements, matching
the approach used for threshold-based dispatch in the other scalar ops.

**Measured improvements (Windows 11, JVM 17, T=650 N=40 L=2):**

| Operation | v0.13.3 | v0.13.4 | Speedup |
| :--- | ---: | ---: | ---: |
| 3PRF OOS Recursive | 159 ms | 27 ms | **5.9×** |
| 3PRF OOS Cross Val | 375 ms | 66 ms | **5.7×** |
| 3PRF IS Full | 19 ms | 13 ms | **1.5×** |

MatD now wins **8/8** core operations vs NumPy on Windows (was 7/8; `sum` flipped from
a marginal loss to 1.8× win). Geometric mean vs Breeze improved from 3.1× to 3.3×.

**New: `uni.io.Cksum`**

- `Cksum.cksum(bytes: Array[Byte]): (Long, Long)` — POSIX `cksum`-compatible CRC32/length
- `Cksum.cksum(bytes: Iterator[Byte]): (Long, Long)` — streaming variant
- `Cksum.cksum(path: Path): (Long, Long)` — file variant
- `HashSuite`: new test suite covering CRC32 correctness and streaming equivalence

**Benchmarks**

- `bench.sc`, `benchBreeze.sc`, `py/bench.py`: added `mean(1000×1000)` and `std(1000×1000)`
  rows to all three benchmark scripts
- Updated all documented benchmark numbers in `README.md` and `docs/MatDCheatSheet.md`
  to reflect results measured on Windows 11 with the current optimisations

---

## v0.13.3 — 2026-05-10

**Bug fixes — Linux BLAS**
- Fixed bytedeco/OpenBLAS native library loading failure on Linux that prevented LAPACK operations
  (SVD, eigenvalues, Cholesky) from initialising correctly
- `Mat.matMultiply`: detect at runtime whether netlib loaded its native JNIBLAS implementation;
  fall back to bytedeco/OpenBLAS matmul only when the native path is unavailable, restoring
  optimal performance on Linux systems where `libblas.so.3` is present

**Bug fixes — Windows path handling**
- `Resolver.classify`: `C://ghcup/bin` (double slash after drive letter) was incorrectly classified
  as `Invalid` because the old guard was `p.contains("://")`; changed to `p.indexOf("://") > 1`
  so single-character drive letters are not mistaken for URI schemes
- `Proc.whereInPath`: replaced `sys.env.get("PATH")` (Scala's case-sensitive `Map`) with
  `System.getenv("PATH")` (case-insensitive on Windows) so the variable is found regardless
  of whether the OS names it `PATH` or `Path`
- `Proc.whereInPath`: replaced `Files.isExecutable` with `Files.exists` on Windows —
  `isExecutable` is unreliable for system executables (ACL check can return `false` for
  files that are plainly runnable)
- `Proc.whereInPath`: switched from `java.nio.file.Paths.get` to `uni.Paths.get` so that
  POSIX-style PATH entries emitted by MSYS2/Git Bash shells resolve correctly on Windows

**CI — Windows support**
- Added `windows-latest` to the CI test matrix
- Added `.gitattributes` enforcing LF line endings for `*.scala`, `*.sc`, `*.sbt`, `*.yml`,
  `*.md` — prevents Git's `core.autocrlf` from injecting `\r` into triple-quoted string
  literals, which broke `assertEquals` comparisons on Windows runners
- `RootRelativeTest`: added `assume` guard to skip drive-letter tests when the MSYS/Git Bash
  root (`C:`) is on a different drive than the workspace (`D:`) — a common CI runner layout
- `MatCoverageSuite`: raised `munitTimeout` to 120 s — Windows Defender scans bytedeco's
  extracted native DLL on first use, which can exceed MUnit's default 30 s timeout on CI
- Release workflow: publish step now requires tests to pass on all three platforms
  (ubuntu, macos, windows) before Sonatype upload proceeds

**Tests**
- `BlasDiagSuite`: new suite verifying BLAS backend selection logic on Linux
- `UniRootCoverageSuite`: regression test asserting that `C://ghcup/bin` and similar
  double-slash Windows paths are classified as `Absolute`, not `Invalid`

**Benchmarks (internal)**
- Cleaned up and extended matmul benchmark scripts (`bench.sc`, `benchBreeze.sc`,
  `benchMatmulNetlib.sc`, `benchMatmulBytedeco.sc`)

---

## v0.13.2

**Subprocess API — deadlock fix and cleanup**
- `Proc.run(cmd*)`: replaced `LazyList`/queue-backed lazy streams with eager draining threads —
  a dedicated daemon thread drains each output queue into a `ListBuffer` concurrently with
  `process.waitFor()`, eliminating the bounded-queue (64-slot) deadlock on long-running commands
- `ProcResult.lines` / `.errLines` now return `Seq[String]` (eagerly collected) instead of lazy `LazyList`
- Streaming `run(cmd*)(out, err)` overload no longer requires an implicit `ExecutionContext` —
  switched from `Future`-based readers to plain daemon `Thread`s
- Added `Int` extensions (moved from `PathsUtils` to `ProcUtils`, now package-level):
  - `status !! msg` — log to stderr on non-zero exit; chainable
  - `status orElse f` — invoke callback with error description on failure
  - `status orFail msg` — short-circuit a `failFast` block on non-zero exit
- Added `failFast { ... }` block: any `.orFail` call inside short-circuits the block and returns the failing status

**Path I/O — safe resource management**
- Added `p.withLines[A](f: Iterator[String] => A): A` — bracket pattern using `Using.resource`;
  guarantees stream close even on partial reads or exceptions; also available with a `charset` overload
- Added `p.eachLine(f: String => Unit)` — convenience wrapper around `withLines`; also available with a `charset` overload
- `firstLine`, `lines`, `lines(charset)` reimplemented via `withLines` (safe resource management)
- All new methods also available on `java.io.File` extension block
- `streamLines` made `private`; now wraps input in `BufferedInputStream` for better performance
- Removed unreliable `finalize()` safety net from `streamLines` iterator

**New app: `SourceTimestamps`**
- `src/main/scala/apps/SourceTimestamps.scala`: lists Scala source files whose filesystem mtime
  is newer than the last git commit timestamp; emits `touch -d` commands to sync them

**`updateVersion.sc` improvements**
- Added `-v` (verbose), `--` (report version and exit) flags
- Now accepts explicit file/directory arguments to scope the version update

**Tests**
- `PathExtsSuite`: 12 new tests covering `eachLine` and `withLines` for both `Path` and `java.io.File`
- `ProcSuite`: 8 new tests including a deadlock regression test (>64 output lines), nested streaming,
  `failFast`/`orFail`, `orElse`, and `toOption` composition patterns
- `StreamLinesSuite`: refactored to use `p.linesStream` instead of internal `streamLines` calls directly

## v0.13.1

**Bug fixes**
- `Paths`: dotfile paths (e.g. `.gitignore`, `.env`) were incorrectly resolved relative to
  `userdir` with the leading dot stripped — now preserved correctly
- `Big`: percentage strings (`"75%"`) now parse to `0.75` instead of `BigNaN`
- `PathExts`: corrected stale deprecation messages (`asFast` → `asFile`, `toPath` → `asPath`)

**Subprocess API**
- Extract `object Proc` to dedicated `ProcUtils.scala`
- Add fluent `proc(cmd*)` builder with `.cwd()`, `.env()`, `.stdin()`, `.timeout()`, `.run()`, `.stream()`
- `run(cmd*)` stdout/stderr backed by lazy `LinkedBlockingQueue` + daemon reader threads
- `ProcResult` extends `IndexedSeq[String]`; add `orElse`, `headOnly`, `takeOnly(n)`
- Add `Proc.whereInPath(prog): Option[String]`

**Matrix API**
- Add `Mat.eachCol` / `Mat.eachRow` — named alternatives to `m(::, *).map(f)` / `m(*, ::).map(f)`;
  avoids `*` import conflict when mixing `uni.data.*` and `breeze.linalg.*`

**Documentation**
- `SubprocessAPI.md`: document `proc` builder, full `ProcResult` API, environment utilities
- `MatDCheatSheet.md`: add "Migrating from Breeze" table; add reshape/flatten/ravel/size rows;
  show all equivalent MatD spellings for column/row mapping
- `README.md`: add reshape and per-axis mapping rows to NumPy mapping table

## v0.13.0

- See release commit for full change list

## v0.12.1
- Windows: netlib 3.2.0 publication JNIBLAS ->  Accelerate framework (always present, zero user setup)
- match on Opaque type `Big` at runtime
- Path extension methods return type implicit in method names
  - docs/UniScriptingTools.md details updated to match implementation
  - linesStream: Iterator[String]
  - lines: Seq[String])    | all lines; UTF-8 with Latin-1 fallback
  - linesStream: Iterator[String] | streaming lines; suitable for large files
  - firstLine: String | first line from Iterator
  - contentAsString: String | entire file as a string
  - byteArray: Array[Byte] | raw file content as bytes

**CSV**

| Method | Returns | Description |
| :--- | :--- | :--- |
| `.csvRows` | `Seq[Seq[String]]` | all parsed CSV rows |
| `.csvRowsStream` | `Iterator[Seq[String]]` | streaming CSV rows; suitable for large files |
| `.csvRowsAsync` | `Iterator[Seq[String]]` | async variant |
| `.csvRows(onRow)` | `Unit` | callback-per-row variant |


## v0.11.2
- Add `foreach` for `RowsView` and `ColsView` (enables `for (row <- m(*, ::))` and `for (col <- m(::, *))`)
- Fall back to bytedeco/OpenBLAS matmul if netlib fails to load its fast native implementation
- Align `threePrfUni.sc` and `threePrfBreeze.sc` RNG streams for reproducible cross-validation
- Add `release-and-publish.sh` release script

## v0.11.0
- Switch matrix multiply backend from bytedeco/OpenBLAS to `dev.ludovic.netlib:blas:3.1.1`
  - macOS: JNIBLAS → Accelerate framework (always present, zero user setup)
  - Linux: JNIBLAS → `libblas.so.3` (install `libopenblas0` for best performance)
  - Windows: falls back to VectorBLAS (Java Vector API SIMD) pending netlib 3.2.0 publication
- Add opaque types `CVec[T]` / `RVec[T]` with full `*@` dispatch table
- Rename matrix multiply operator `~@` → `*@`
- Add `.item` to extract scalar from a 1×1 matrix
- Add `uni.plot` package with `pairs()` scatterplot matrix
- Add CSV read/write extension methods
- macOS added to CI matrix

## v0.10.2
- Last release using bytedeco/OpenBLAS as the matrix multiply backend
- Add `uni.plot` package (XChart-based visualization)

## v0.10.1 and earlier
- added Windows filetype enum and classifier
- refactor Paths.scala removing unrelated code
- switch tests to munit
- add more test cases
- dropped all third-party deps except test harness
- fast LinesIterator for streaming / large files 
- fast csv streaming with delimiter-detection
- performance refactor + csv extension methods
- update README
- lots of bug fixes as a side effect of refactor
- from-scratch rewrite of org.vastblue:pallet
