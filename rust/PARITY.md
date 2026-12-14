# API parity: Scala `uni` ⇄ Rust `uni`

A module-by-module inventory of everything the Scala library exposes, what the Rust
crate covers today, and — because the goal is to make porting code between the two
languages mechanical — which gaps are porting candidates, in what order, and what is
deliberately out of scope. Method counts are from the 0.16.0 sources.

Naming contract (unchanged): public CamelCase names mirror the Scala spelling;
snake_case marks an internal helper, a `try_*` Result variant, a `std` / `pathlib` / NumPy
spelling with no Scala method of that name (`upath::idiom`: `is_file`, `join`, `read_text`, …;
`np`, whose Scala twin `uni.data.np` carries the same snake_case names), or on `MatD` an alias
that forwards to the camelCase method beside it (`value_counts` to `valueCounts`).

## At parity today (fixture/test-verified, as of 2026-08-18)

| Scala | Rust | Coverage |
| :--- | :--- | :--- |
| `uni.ext.PathExts` (188 defs: Path + JFile mirrors) | `upath` (174 pub fns) | the audited 92-method surface: paths, metadata, traversal, mutation, line I/O, charsets, CSV, hashes (`cksum`/`md5`/`sha256`/`hash64` + `try_*`), `delim` detection — case-folding now a context property, all relatives absolutise |
| `uni.BadPath` + `isBadPath`/`badPathString` | `upath::badpath` + `UPath::isBadPath`/`badPathString` | total `Paths.get`/`resolve`: unrepresentable strings become `<absent-drive>:/__uni-BadPath__/<PUA payload>` (cygwin `U+F000+c` mapping, `/`→U+F02F uni extension); byte-exact `badPathString` recovery; `exists`/`isFile`/`isDirectory`/`mkdirs` short-circuit; design: `docs/PathProviderDesignNote.md` |
| `UniDateTime` (57 methods), `DateFormat`, `SmartParse`, `TimeUtils` | `utime` (67 pub fns) | field arithmetic, plus/minus/with families, epoch-day, pattern formatting, smart parsing incl. `parseDateSmartWith(config)`; the clock (local wall time via `localOffsetMinutes`, no tzdb), the zone-free between/duration family, `getMillis`, `endOfMonth`, `quik*`, `whenModified`/`ageIn*` |
| `Big`, `BigUtils` + the CSV loaders | `udata` (43 pub fns) | full arithmetic incl. `round(precision, mode)`, HALF_EVEN contexts, `loadMatBig`/`loadSmartBig`; `numStr`/`NumFormat` (Java `%f` fidelity), `str2num`, `isNumeric`, `isBad`/`orBad` |
| `NumPyRNG` | `numpy_rng` | bit-identical `uniform`/`randn`/`next_*`; the NumPy-named draws `integers` (+`_n`), `normal` (+`_n`), `randn_n`, `shuffle`, `permutation`, `choice`, `coin`, `index`, `next_u32`, `spawn` and `with_key` (`withKey`), with the aliases `default_rng`, `random` (+`_n`) and `standard_normal` (+`_n`), pinned in both twins to NumPy's own output, `test-data/numpy-rng-parity/numpy-reference.txt` |
| `uni.data.np` | `np`, `fdlibm` | NumPy's names on arrays / slices (`where` / `where_`, `searchsorted`, `roll`, `nan_to_num`, `add_reduceat`, `rankdata`, `interp`, `expanding_median`, `bisect`, `packbits`, `astype`, `compress`, `stack`, `fsum`, `quantiles`, `combinations`, `tobytes`, `save`/`savez`/`load` of uncompressed `.npy`/`.npz`, `nanvar`/`nanstd` (+`_ddof`), `nnls` to 1e-9, `linalg::lstsq` (+`_rcond`; Scala `np.linalg.lstsq`) to a relative 1e-10, a one-sided Jacobi SVD up to 8 columns (after a Householder QR when `a` is tall), past them a two-stage SVD in Rust (Householder bidiagonalisation, implicit-shift QR on the bidiagonal) and LAPACK's `gelsd` in Scala, the twins to the bit where both solve by Jacobi, …): bit-identical across the twins and to NumPy / SciPy on `test-data/numpy-array-parity/numpy-reference.txt` (`py/gen_numpy_array_reference.py`); sums in NumPy's pairwise order; `log` `log1p` `exp` `expm1` are fdlibm's, `StrictMath` to the bit (`test-data/fdlibm-parity`), an ulp from NumPy's; `corrcoef` `spearmanr` through `Mat.corrcoef`. NumPy's `out=` (`np.abs(x, out)` and the same form of `square` `sqrt` `sign` `exp` `log` `log1p` `expm1` `clip` `maximum` `minimum`) is `abs_into(&x, &mut out)` …, and `abs_inplace(&mut x)` … for `out=x`, since a slice borrowed as an operand cannot also be the `&mut out` (`clip_inplace` `maximum_inplace` `minimum_inplace` as before). Scala's `np.maximum(a, b, b)` has no exact Rust spelling: `maximum_inplace(&mut b, &a)` swaps the operands, and the tie between the two zeros and the NaN kept go to the other operand. Rust only: the snake_case aliases on `MatD`, `MatD::take_along_axis` (Scala: `np.take_along_axis`) |
| `uni.data.NpVecOps` (29 names) | `udata::npvecops` | the 29 names as methods of `MatD`, `CVecD` and `RVecD`, each `np`'s function on the elements in row order (a buffer that holds exactly them read in place, a view copied once), the result in the receiver's type and shape: `log1p` `expm1` `square` `nansum` `nanmean` `nanvar`/`nanvar_ddof` `nanstd`/`nanstd_ddof` `nanmax` `nanmin` `fsum` `fmean` `count_nonzero` `median_abs_deviation(scale)` `spearmanr` `interp` on any shape, `rankdata`/`rankdata_by` `rolling_median` `rolling_mad` `expanding_median` `expanding_mad` on a vector (another shape panics where Scala's `require` throws); on `CVecD`/`RVecD` alone `searchsorted(x, side)` (generic as `np::searchsorted` is: one value gives a `usize`, a slice a `Vec<usize>`), `nonzero` `argsort_desc` (positions as exact integers, as `argsort`'s), `take`/`delete` (indices the same way) and `compress(&MatBool)`, of `f64` elements, and `nan_to_num(nan, posinf, neginf)` `maximum_accumulate()` `minimum_accumulate()` in the vector's own type. On a matrix those three are `MatD`'s own: `nan_to_num(nan, posinf, neginf)` (`nanToNum`'s alias, the same bits) and `maximum_accumulate(axis)` / `minimum_accumulate(axis)`; the vector methods shadow them, so the axis forms are not reachable on a `CVecD`/`RVecD` through `Deref` (`v.asMat().maximum_accumulate(axis)` reaches them). No zero-argument `nan_to_num`: NumPy's defaults are `(0.0, f64::MAX, f64::MIN)`. `np`'s overloads for a matrix or vector (`np.rankdata(v)`, `np.take(v, indices)`, …) are spelled as the methods in Rust (`v.rankdata()`, `v.take(&indices)`); `np::` takes slices. `take`/`compress`/`delete` hold `f64` only: Rust has no `CVec<T>` |
| `Mat[Double]` core — Tier 3 phases (a) + (b) | `udata::mat::MatD`, `udata::matreduce`, `udata::mataxis`, `udata::vecexts::{CVecD, RVecD}` | **the strided view model** (`transpose`/`T`, `slice`, `broadcastTo`, and the fragmented-layout materialisation `Internal.create` performs), broadcasting `+ - * /`, `Neg`, the `apply*` gather family, `reshape` `ravel` `matCopy` `copy` `item` `flatten`; reductions `sum` `mean` `min` `max` `argmin` `argmax` `std` `variance` `norm`, `sumParallel`, and `sumSequential` (one running total from `0.0` in row order, any layout; on `MatF` and `MatB` both are their `sum`'s fold); axis family `sumAxis` `meanAxis` `minAxis` `maxAxis` `stdAxis` `cumsumAxis` `cummax` `cummin` + `rowSums`/`colSums`/`rowMeans`/`colMeans`; elementwise `abs` `power` `exp` `log` `sqrt` `clip` `cumsum`. **Bit-identical except `exp`/`log`** (see below): `sum` `mean` `std` `variance` are `np`'s on the elements in memory order (NumPy's pairwise order; a matrix and its transpose agree), `sumAxis` `meanAxis` `stdAxis` NumPy's own on every layout (see the view-model note), `sumParallel` reproduces `sumD`'s 8-way unrolled combine tree and its pinned 16-chunk decomposition exactly, `abs` is `math.abs` (`-0.0` → `+0.0`), `power` is repeated multiplication rather than `powi`, `cumsum` returns `1×n` whatever the input shape — and, critically, **which `sumParallel` algorithm a matrix gets is a function of its layout in both languages alike** (see the view-model note below). Phase (c) — `MatMut` writes, `MatBool` masks, fancy indexing, `MatMathOps` (`sin`…`tanh`, `floor`/`ceil`/`trunc`, `log10`/`log2`, `sigmoid`/`relu`/`leakyRelu`/`elu`/`gelu`, `softmax`/`logSoftmax`, `dropout`) — and phase (e)'s `matmul` (`hstack`/`vstack` with it) are in (see below). Phase (e)'s linear algebra is in too — `udata::linalg` (`diagonal` `trace` `normOrd` `determinant` `inverse` `solve` `qrDecomposition` `outer` `cross` `kron` `tril` `triu` `fillna` `cov` `corrcoef`, all bit-identical ports of the Scala loops; `svd` `lstsq`/`leastSquares` `matrixRank` `pinv` `cholesky` as the crate's own Jacobi SVD / Cholesky, pinned to the JVM's LAPACK on a 2^-20 grid) and `udata::eig` (`eig`/`eigenvalues`: EISPACK `orthes`+`hqr2` as JAMA spells it, spectra pinned sorted on the same grid; eigenvectors are a basis, `A·v = λ·v` the only contract). The utility remainder is `udata::matutil`: `maximum`/`minimum` (+`Scalar`; `Ordering[Double]`, i.e. `java_double_compare`, so `minimum(NaN, 1) = 1` as in Scala, not NumPy), `sign` `round` `powerF` `hadamard` `allclose` `containsNaN` `exists` `wherePred` `nanToNum` `ndim` `toContiguous` `zipMap`, `mapRows` `mapCols` `filterRows` `applyAlongAxis` (closures over 1×n / n×1 views), the named broadcast helpers `addToEachRow`… `divEachCol`, `scale`, `repeat`/`repeatAxis`/`tile`, `vsplit`/`hsplit`/`split` (+`N`), `csvText`/`saveCSV`/`writeCsv` (Java `Double.toString` cells). Deliberately not ported: the print configuration (`show`, `precision`, `edgeItems`, `suppressScientific`, `snapshot`, `threshold`, `maxRows`/`maxCols`) — `Debug` prints; `iterator`/`foreach`/`eachRow`/`eachCol`/`typeName`/`shapes`/`isWeirdLayout` — Rust idiom or aliases. Phase (d) is `udata::pandas` — `idxmin idxmax sort argsort nlargest nsmallest between unique nunique valueCounts diff diffAxis shift pct_change percentile median (+Axis) describe rolling(window).{mean sum min max std} histogram histogramEdges`, every ordering under `java_double_compare` and every sort stable, so bits agree — and `udata::signal` — `polyval convolve correlate` (bit-identical), `polyfit` (through `lstsq`, 2^-20 grid). **`Mat` is generic in Rust too now** — `Mat<T>` carries the descriptor, views, slicing, transpose, stacking and gathers; `MatD = Mat<f64>` keeps every numeric method as before (the fixture did not move a bit across the split), and `MatB = Mat<Big>` (`udata::matbig`) adds the exact-decimal numerics and `MatF = Mat<f32>` (`udata::matf`) the single-precision ones — see "Mat[Float]" and "Mat[Big]" below |
| `MatResult` `groupBy` / `merge` | `upath::matresult` on `CsvTable<f64>` | group keys by `doubleToLongBits` in first-appearance order, aggregates through `MatD` (`sum mean min max std`), joins emit left rows in order then per-row right matches; `_x`/`_y` suffixes and NaN gaps as Scala. Aggregated columns come out in header order on both sides |
| `uni.plot` (`plot scatter hist bar heatmap boxPlot pairs`, `PlotStyle`) | `uplot` (`MatD::{plot,scatter,hist,bar,heatmap,boxPlot,pairs}` + `*Svg`, `PlotStyle`, option structs) | **byte-identical SVG**: both sides draw the chart themselves — axes, 1/2/5 ticks, bins, quartiles, layout — from constants and `floor(x·100+0.5)` coordinates, no charting library, no font metrics, no `pow`, and its own bit-identical `log10` for the log axis (no libm call at all); 98 `pl.` fixture rows (14 charts × 7 shapes) digest the SVG text. `saveTo` writes `<name>.svg`/`.html`; showing writes a temp page and starts the platform opener, printing the path when it cannot (or `UNI_PLOT_NO_OPEN`). Scala's named parameters are option structs (`PlotOpts` …) here |
| `uni.Proc` (`run` ×2, `proc`/`ProcBuilder`, `ProcResult`, `execLines`, `bashExe` `pythonExe` `unameExe` `uname` `isWsl` `osType` `hostname` `where` `whereInPath`, the `!!`/`orElse`/`orFail` extensions, `failFast`) | `uproc` (`run`, `runLines`, `runStream`, `proc`/`ProcBuilder`, `ProcResult`, `execLines`, `StatusExt`, the tool family) | the routing table (`route_cmd(cmd, is_windows)`, both platforms unit-tested), status −1 + message for a program that cannot start, `timeout` → −1, `orLog` for `!!`, `orFail` → `Result<_, i32>` in place of `failFast`; `where` → `whereExe` (keyword) returning `Option`; the streaming callbacks run on the caller's thread via a channel |
| `Tprf3` | `t3prf` (31 pub fns) | `estimate3prf` in all four procedures, Scala's defaulted parameters the fields of `Estimate3prfOpts` (`default()` holds Scala's defaults) and `Z: Either[Int, MatD]` the enum `Proxies` (`Auto(L)`, `Given(&z)`): the gap, automatic proxies, `pls`, missing values dropped per regression, a window-constant predictor left out, each out-of-sample window scaled by its own deviation; held to `py/tprf3.py` on `python-missing-reference.txt` at 1e-9 + 1e-7 relative (2.7e-13 measured), and the given-proxy procedures to `scala-reference.txt` at `rtol 1e-9`. `python-edge-reference.txt` puts each floor at its edge (pass 1 one row under its minimum and at it, a forecast row one predictor short of pass 2's floor and at it, one pass-3 row) and leaves predictors out of windows for no value, one value or equal values: six one-proxy cases held at 1e-9 + 1e-7 relative (2.2e-15 measured), and a predictor left out of every window gives the bits of the fit without it. A one-row pass 3 takes `lstsq`'s minimum-norm solution, as `py/tprf3.py` and Scala do. `forecast3prfWith(y, x, z, &opts)` is Scala's `forecast3prf` with every parameter; `forecast3prf` keeps its given-proxy signature and takes a gap and "OOS Rolling" (default `rollwin`). Also `t3prf_core`, `estimate_3prf_is_full`/`oos_cv`/`oos_rec`, `ols_solve`, `standardize_columns`, and the closed forms `tprfClosedForm`, `plsClosedForm`, `pls1Fit`. Recursive and Rolling are fitted regression by regression on every input, so no forecast reads a later row even on complete data, where Scala's downdate lets later rows reach them near 1e-13. Any number of proxies: a run with at most 4 keeps its regressions' coefficients in fixed arrays, one with more on the heap, by the same operations; 5 and 6, given and automatic, held to `py/tprf3.py` on `python-manyproxy-reference.txt` (16 procedure and 3 `fit3prf` cases) at 1e-9 + 1e-7 relative (3.7e-9 measured). Both twins solve normal equations, so where pass 2's design is ill conditioned they part from `lstsq` (six automatic proxies on T100N10L2's 10 predictors: condition 1.6e7, forecasts apart near 1e-4). IS Full gives `alpha` and, with `computeAvar`, `avar` (`AvarEstimates`): Scala's products in Scala's grouping (ndarray `dot`; `.inverse` as `MatD::inverse`), missing values in their shapes where Scala's are; held to `scala-reference.txt` at `rtol 1e-9` (`alpha`, `avar` diagonals and six cells off them, `auto2alpha` under `Auto(2)`; 1.6e-13 relative measured). `fit3prf(y, x, z, pls, min_obs)` is Scala's `fit3prf` (`min_obs` below 1 taken as 1, as the procedures take it), one regression-by-regression fit returned as a `Tprf3Model`: `predict(&[f64])`, `predictAll(&[Vec<f64>])` as `Pls3prfModel`'s, NaN for a row of the wrong length where Scala throws, and `phi`, `beta`, `colStd` as `pub` fields that are copies (editing them leaves the forecasts alone); Scala's `predictAll(X: MatD)` overload is `predictAllMat(&x)`, all NaN on a wrong column count. On a Recursive or Rolling forecast row's training window `predict` is `estimate3prf`'s forecast of the row to the bit, on complete data too. `Estimate3prfOpts::refit` (default 1) is Scala's `refit`, an error where Scala throws (0, or above 1 outside Recursive and Rolling): each refit row is fitted once and the rows up to the next are forecast from that fit, so a refit row's forecast and every `rollfore` are the bits at 1, and the work is about 1/refit (one thread, 3,000 × 60 with holes, Recursive (2000, 21), `Auto(1)`: 0.27, 0.055, 0.015 s at 1, 5, 21). Both held to `py/tprf3.py` on `python-refit-reference.txt`, its 15 refit and 5 `fit3prf` cases, at 1e-9 + 1e-7 relative (2.3e-13 measured). `t3prf(y, x, z)` is Scala's `t3prf`, the passes as batched solves through `.inverse`; it and `tprfClosedForm` fill `Tprf3Result`'s `phi` (N×L), `sigma` (T×L), `phiHat` ((L+1)×N) and `beta3`, and its copies `X` (the predictors as scaled), `y` and `Z`, as Scala's do, and the procedures leave them 0×0 and `None`, as Scala's do; held to `scala-reference.txt` at `rtol 1e-9` (2.4e-13 relative measured). On a missing value each closed form does what Scala's does: `t3prf` carries it through; `tprfClosedForm` leaves every forecast missing and fits passes 1 and 2 one `Lm` per predictor and per row over its complete rows, pass 3 as without; `plsClosedForm` and `pls1Fit` return an error where Scala's `require` throws. A `tprfClosedForm` regression or an `Lm` left with fewer rows than coefficients (a predictor with at most L values, a row with at most L predictors) takes the minimum-norm solution, `np::linalg::lstsq` as Scala's takes `np.linalg.lstsq` (to rounding, not the bit: Scala solves a wide system by LAPACK's `gelsd`); one with no row is an error where Scala throws. The closed forms leave a column of equal values unscaled, as Scala's do. `Lm::new(y, x, addIntercept)` is Scala's `Lm`, its members `pub` fields, an error where Scala throws; each member Scala's result derives is a method computed when called: `y_hat`, `n`, `df`, `rss`, `adjRsq`, `coefficients`, `intercept`, `pass1columnsRsquared`, `estimateYhat` (NaN where Scala throws), `degreesOfFreedom` (an error where Scala throws; the crate's SVD, so Scala's LAPACK to rounding), and `Display` is its `toString`. Held to `scala-reference.txt` at `rtol 1e-9` in both twins: the members on the closed forms and two procedures, the closed forms with a missing value in `x`, `y` or `z`, with a row or predictor of `x` emptied or left with L + 1 values or fewer, and with a column of equal values, `Lm`, also on fewer rows than coefficients, and the closed forms' `rollfore`, a T×1 column of NaN (2.3e-12 relative measured; the minimum-norm cells 1.2e-14). Not ported: the companion's two `Tprf3Result` constructors (the defaulted one, and the `(X, y, Z, phi, sigma, betaHat)` bridge Scala's test suites use); a struct literal builds a result |
| `StringExts` (partial) | `StrExts`/`StrPathExts` | `lc uc posx dropSuffix startsWithIgnoreCase stripPrefix asPath absPath posix` |
| `uni.cli.ArgsParser` | `cli` | `eachArg`/`showUsage` + cursor helpers (`thisArg consumeNext peekNext nextInt nextLong nextDouble`); prog name from the caller's source file (`#[track_caller]` mirroring the Scala macro) |

**Demo pairs** (each `jsrc/<name>.sc` ↔ `examples/<name>.rs`, byte-identical output —
end-to-end parity checks that read as documentation): `pairProbe` (metadata +
mutation semantics), `treestat` (traversal, stats, hashes, seeded sampling, CSV),
`pathshow` (every path rendering + mount-table resolution + BadPath + String
extensions), `datecalc` (the utime surface on fixed dates — portable output),
`forecast` (NumPyRNG randn → byte-identical CSV → `loadMatBig` → the 3PRF
closed forms + `forecast3prf` incl. the OOS procedures), `bigcalc` (the whole
udata surface — str2num/isNumeric, arithmetic via the `std::ops` overloads,
every rounding mode, numStr/numStrPct variants, the BigNaN sentinel — framed
as an exact-decimal invoice; fixed inputs, portable output), `marketSim` /
`market_sim` (the odd one out: not a tour of an API but a real 1,300-line workload —
200 paths × 100 years of price formation on a seeded `NumPyRng`, then `MatD`
reductions, drawdown episodes, exposure rules and four report modes. It is the
consumer that drove Tier 3 milestone 1, and the pair that proved the transcendental
question above is closable), `tprfRunner` / `tprf_runner` (`TprfRunner.data_generator`:
the `update` recurrences via `MatMut`, `hstack`, the pinned matmul, the noise blend —
every cell of `X` printed, so the matmul is on the record), `matdcalc` (the `MatD` core on
one seeded matrix — views, broadcasting, reductions, the pinned matmul, masks, exact
linalg, pandas-style ops, stacking, CSV — machine-independent).

Ten committed fixtures under `../test-data/*-parity/` pin these — roughly 36,180 rows
(path 10,537 — incl. 38 `badpath`/`badpayload` rows · date 4,173 · tprf3 17,555 · big 629 · smartparse 539 · csv 458 ·
mat 1,864 · numpy-rng 378 · walk 30 · hash 23) — plus the byte-identical pair probe
(`jsrc/pairProbe.sc` / `examples/pair_probe.rs`). See `README.md`.

**`exp` is the one operation in the port that is not bit-identical, and every claim below
is measured, not assumed.** On a 200,000-value corpus:

| pair | differ | max |
| :--- | ---: | ---: |
| Rust `f64::exp` vs system C `exp` (`extern "C"`) | **0** | — |
| Rust `f64::exp` vs **NumPy** `np.exp` | **0** | — |
| Rust `f64::exp` vs JVM `Math.exp` | 1,122 (0.561%) | 1 ulp |
| system C `exp` vs JVM `Math.exp` | 1,122 (0.561%) | 1 ulp |
| JVM `StrictMath.exp` (fdlibm) vs JVM `Math.exp` | 19,340 (9.67%) | 1 ulp |
| Rust `libm` crate (pure-Rust musl/fdlibm) vs JVM `StrictMath.exp` | **0** | — |
| libm `log` vs JVM `Math.log` | 470 (0.235%) | 1 ulp |

Rust, the platform C library and NumPy are byte-identical to each other; the JVM stands
apart. But **the JVM is the more accurate of the two**, which is the fact that decides
what to do about it. Against exact arithmetic (60-digit decimal, 20,000 values):

| implementation | correctly rounded | off by 1 ulp |
| :--- | ---: | ---: |
| JVM `Math.exp` | **99.74%** | 0.26% |
| C / Rust / NumPy `exp` | 99.43% | 0.575% |

So matching NumPy here would mean deliberately adopting *its* last-ulp rounding errors.
That is worth separating from real NumPy fidelity: matching NumPy's **conventions**
(percentile interpolation, `str2num` formatting, summation order) is a genuine contract;
matching its `exp` noise is importing someone else's error, at a cost in both accuracy and
speed.

**Decision: both sides keep their native fast path.** Rust's `f64::exp` already equals
NumPy exactly and is the fastest option there; Scala's `Math.exp` is both the fastest
(a HotSpot assembly intrinsic, no call boundary) and the most accurate. Three alternatives
were measured and rejected:

- **`extern "C"` from Rust** — changes nothing: `f64::exp` already *is* that symbol on
  targets with a system libm.
- **fdlibm on both sides** (`StrictMath.exp` + the `libm` crate, which are bit-identical,
  verified above) — would give exact cross-language agreement for one line and one
  pure-Rust dependency, but fdlibm is the least accurate of all the candidates and the
  furthest from NumPy, losing on both stated priorities.
- **FFM/Panama on the Scala side** — worst performance of all: `exp` is one native call
  per element, so unlike BLAS (O(n³) work per O(n²) copy, hence the `blasThreshold = 216`
  crossover) there is nothing to amortize, and it replaces an inlined intrinsic with an
  opaque downcall that also blocks loop optimization.

`exp` is therefore pinned on a 2^-40 grid, exactly as `randn` is for its `log1p` tail, and
the contract is stated as "agrees to ~40 bits" rather than pretending to an exactness that
does not exist. Everything else in `mat-parity`, `min`/`max`/`cummax` included, stays
bit-for-bit.

**The same holds for `log`**, measured the same way: the JVM's `Math.log` differs from
libm's on **0.235%** of a 200,000-value corpus, never by more than 1 ulp. Treat every
transcendental as agreeing to ~1 ulp rather than exactly, and assume nothing about any one
of them without measuring it.

Consequence for consumers, and how it actually plays out — `uni.apps.MarketSim` and
`src/market_sim.rs` are the worked example. A 1-ulp difference is invisible at any
normal print precision, so it can only surface where a printed column's true value is
**identically zero** and the rounding noise is the only thing left in it. In marketSim
that is exactly one column: the always-invested rule against buy-and-hold, where
`eq(end) - eq(peak)` and `log(price(end)/price(peak))` are mathematically equal because
the cumulative sum telescopes. There the printed sign was a coin flip between the two
languages.

The fix is not a tolerance, and not a workaround: **a rendering whose digits are all zero
carries no sign.** `-0.0` and `+0.0` both print as ` 0.0`. That is the correct rendering
on its own merits — in a signed column, a blanked sign says "zero, direction not
resolvable at this precision", where `-0.0` would report noise as direction — and it is
already uni's convention in `numStr`. Note it must act on the *rendered string*: the
underlying value is a tiny non-zero (~1e-14) that merely rounds to `-0.0`, so normalising
signed zeros at the value level would miss it.

With that in place, marketSim is byte-identical across `-emit`, `-validate`, `-buffer`,
`-power`, `-strategies`, `-fitness` and `-calibrate` at every size tried — including
`-emit`'s JSON sidecar, whose every number is rendered through the same `%.6f`. So the
practical rule for a new script is: transcendental noise is only a parity risk in
identically-zero columns, and blanking the sign there removes it.

**The simulation goes further: its paths are the same bits, not only the same digits.** Every
`exp`, `log` and `pow` that builds or evolves a path goes through `exp_det` / `ln_det` /
`pow_det` (`expDet` / `lnDet` / `powDet`): the state, the emitted series and the
`-emitvolparts` cells. A platform call there lets a one-ulp difference enter the state
and compound. The readers, statistics of finished paths, take their natural logs through
`ln_strict` / `lnStrict` (fdlibm's `__ieee754_log`, equal to `StrictMath.log` to the bit, under
one ulp, -inf at 0 as the platform log gives; `test-data/ln-parity` holds both twins to it), so
a full-precision reading (`-historyrows`) is the same bits in both; their `exp` and `log1p` stay
the platform's under the rendering rule above. `ln_det` stays the simulation's log: swapping it
would move every path. One source of a bit difference remains, kept on purpose: `randn`
calls the platform `log1p` in its tail and the platform `exp` in its wedge-acceptance test.
Rust's match NumPy's bit for bit, so the generator reproduces NumPy's stream and that stream
is a third reference; the JVM's differ by one ulp on about 2.5 tail draws per million, and a
wedge flip, never observed, would desynchronise the stream after it (see
`numpy_rng_parity.rs`). Making them deterministic would end the NumPy match where
`exp_det`'s ~2 ulp differ from C's; the decision is twin identity against NumPy identity.
The tail's deterministic replacement exists and is unused: `ln_1p_strict` / `ln1pStrict` (fdlibm's
`log1p`, equal to `StrictMath.log1p` to the bit; `test-data/ln1p-parity` holds both twins to it).
`randn`'s tail stays on the platform call so the paths of published worlds do not move.

One state-level exception is on record, unexplained: on the `0.25.1-nasdaq` recipe of 2026-11-04 (the
family point, since re-solved; the recipe now installed shows it nowhere) at `-paths 8 -years 40 -seed 7`,
path 4's policy rate differs between the twins by one ulp on four sessions of its 1927, seen in
`-emitvolparts`' `markdown` cell (`discount` x the rate's excess, 2.8e-17) and the `rounding` cell
that closes the row; the log price absorbs it (its ulp is sixteen times larger), so the emitted
series, the digests and the validates stay byte-identical. Every other path, session and world
tried is bit-identical. A rate update that rounds differently on the two sides in a rare tie is
the suspect; a difference that reached the price would show in the digest first.

The membership's margin is a reader of the same kind: its Student's t quantile
(`student_t_quantile` / `studentTQuantile`) bisects on the platform `atan`, `sin`, `cos` and
`tan`, so the twins' need may differ in the last ulp. It prints at two decimals, and a margin
verdict can differ only where a clause's mean clearance meets the need to that ulp.

## A table's ORDER can be a parity surface

`-calibrate` draws one uniform per searchable dial from a single stream, in the order the
ranges table declares. The order is therefore part of the sampler, not presentation: permute
it and the same seed builds a different world. The two tables were permuted against each
other at positions 15 to 23 — Scala had `volOfVol`/`jumpVar`/`jumpRate` before the asymmetry
group, Rust after — so `-calibrate` sampled different worlds in the two languages while
`-validate`, `-emit` and `-fitness` all stayed byte-identical, because none of them reads
that table. The visible symptom was a per-sample loss gap that looked like rounding in the
scoring path and was not.

`CALIBRATE_DIAL_ORDER` / `CalibrateDialOrder` restates the order as a literal beside the
table in each twin, checked by that twin's own contract test, exactly as `EMIT_SCHEMA` /
`EmitSchema` restate the sidecar's keys. Changing one twin's table now fails that twin's
build rather than showing up as a diff nobody runs. The rule generalises: **when a table is
consumed positionally — by an RNG stream, by a file's column order, by an index — its order
needs a contract, and a set-equality check on its names is not one.**

The world block's optional keys are a second such table (`OPTIONAL_WORLD_KEYS` /
`OptionalWorldKeys`): the keys a set member may omit, each with the value an absent key reads
-- `volPullStep` 0, the row 65 probes `recessStep` and `recessSteps` 0, the linear vol answer's
`declineVol` 0, `declineVolHalf` 5, `drawdownVol` 0 and `declineVolAttack` 0, and the rate side's
`yieldAnchor` 0 (written after `expAnchor`), `termPress` 0 (written after `termVol`) and the
cycle's `cycleVol` 0 (written after `cycleYears`). A key is
written only away from its off value (`declineVolHalf` only while `declineVol` is on,
`declineVolAttack` only while either dial is), so adding a dial moves no frozen world's body or digest, and the
loader appends each absent key after the body's own in the table's order, so both twins hand
the CLI the same arguments. The probe dials (`probe_dials` / `ProbeDials`) are optional keys
outside the searched table: a search sets them and never steps them. A searched dial an
archive or seed table lacks is refused by name, never defaulted.

The world dials' domain is one table in each twin (`WORLD_DOMAIN` / `WorldDomain`), check for
check in the CLI's order, each check the CLI's refusal text. The CLI reads it once the world is
built and the search re-draws any proposal it refuses, so no searched world is one the CLI
would refuse. The first failing check is the refusal, so the order is under contract too; a
check on which flags were given stays in the parser.

`-emit`'s own columns are levels rather than differences, so that trap is remote there —
but `rate` is floored at zero and `inflPress` starts there, and a column that can be
*identically* zero is exactly the case. They are folded through `(-0.0) + 0.0 = +0.0`,
which IEEE-754 guarantees in both languages, before formatting.

`src/main/scala/apps/MarketSim.scala`, in the published jar, is the only Scala copy of the
model. `jsrc/marketSim.sc` is a launcher that dispatches into it — one copy cannot drift,
and the version the sidecar stamps (`uni.BuildInfo.version`) and the code that runs come
from the same artifact. `ScriptTwinSuite` fails the build if the launcher stops dispatching
or is overwritten with a copy of the model. A consumer fork (`/opt/ue/jsrc`) should adopt
the launcher rather than track the old full-source copy, which no longer exists upstream.
The Rust side ships in the crate itself, as `uni::market_sim` (the `market-sim` feature, on by
default) with a two-line binary: `cargo install vastblue-uni` builds it, and a crate that depends
on `vastblue-uni` drives the same paths in-process through `named_world` / `simulate` /
`sim_paths`, grades them with `measure` / `gate_checks` / `fidelity_rows` and writes them with
`write_emitted` — no subprocess and no TSV round trip.
The sidecar's shape is itself under contract: `EMIT_SCHEMA`/`EMIT_SIDECAR_KEYS` here and
`EmitSchema`/`EmitSidecarKeys` in the Scala twin, cross-checked by tests on both sides
(`emit_sidecar_tests`, `EmitSidecarSuite`), so a key added to one twin's sidecar fails the
build rather than the byte-diff.

`mat-parity` is small by row count and unusually load-bearing: 13 sizes × 12 reductions,
compared as raw IEEE-754 bit patterns rather than decimal text, over a corpus of
alternating 1e6/1e-6 magnitudes drawn from `NumPyRNG` (not from `math.sin`, which the JVM
and Rust may round differently in the last ulp). The sizes straddle the 8-way unroll
boundary and *both* chunking thresholds — 4096, where summation goes parallel, and 65536,
where the `MaxSumChunks` cap starts binding. Both test suites additionally assert that a
naive left fold **disagrees** with `sum` on that corpus, so a fixture that stopped
discriminating would fail loudly rather than pass vacuously.

## Porting checklist: where Scala and Rust quietly disagree

The goal of this document is that porting be *mechanical*. These are the places it is not —
each one found by byte-diffing a demo pair against its twin, mostly during the `marketSim`
port, and each one silent until it reached a printed digit. Read this before starting a
port, not after the diff fails.

**1. `.sum` has a different identity.** Rust's `Iterator::sum` for floats folds from
`-0.0`; Scala's `.sum` folds from `Numeric[Double].zero`, i.e. `+0.0`. `-0.0 + x == x` for
every `x`, so the two agree on every non-empty sum and disagree only on an **empty** one —
which then prints as `-0.0` on one side and `0.0` on the other. Fold explicitly:
`it.fold(0.0, |a, b| a + b)`. Found in a share-of-time column where no episode cleared the
threshold; it affected 18 call sites at once.

**2. `signum` differs at zero.** Scala's `Double.sign` returns `0.0` there (preserving the
zero's sign); Rust's `f64::signum` returns `±1.0` and never `0.0`. Any branch of the form
`a.sign == b.sign` changes meaning. Write the three-way test out.

**3. Sorting and the order statistics are total-order, and `total_cmp` is not quite it.**
Scala's `.sorted`/`.sortBy`/`.min`/`.max` on `Double` use `Ordering.Double.TotalOrdering`,
i.e. `java.lang.Double.compare`. Two rules follow that `<`/`>` do not have, and they are
easy to port wrongly because a random corpus never exercises them:

- **NaN ranks above every number**, so `max` of a lane containing NaN is NaN. With `>` it
  is the largest ordinary value, since every comparison against NaN is false.
- **`-0.0 < 0.0`**, so `min(0.0, -0.0)` is `-0.0` and `argmin` moves off index 0.

The near-miss is worse than the obvious miss: `f64::total_cmp` gets both of those right
and is still not `Double.compare`, because it implements the IEEE totalOrder predicate
and places **-NaN below -Infinity**, where `doubleToLongBits` canonicalises every NaN so
the JVM treats -NaN and +NaN as equal and both as the maximum. Use
`udata::mat::java_double_compare`. This cost a real bug: the Rust port shipped `<`/`>`
here and all 427 fixture rows passed, because `uniform(-1e6, 1e6)` produces no NaN and no
signed zero — which is why the fixture now carries 330 `adv/` rows, `negnan` among them.
Both languages' sorts are stable, so `sortBy(-x)` ties keep source order in both.

**4. Float formatting is not the same rounding.** Java's `%f` rounds the *shortest decimal
representation* half-up; Rust's `{:.n}` rounds the *exact binary value* half-to-even. They
disagree whenever the two straddle the boundary — rare per value, certain across a report
printing thousands. Use `udata::java_format_f`. Three further Java behaviours it does not
cover on its own: `%+w.df` joins the sign to the number *then* pads to width; `%-w.df`
left-justifies (`java_format_f` only right-justifies); and both leave NaN unsigned.

**5. `%n` is the platform line separator.** In a Java/Scala format string it is `\r\n` on
Windows, `\n` elsewhere — so a report using it is not even byte-stable against *itself*
across hosts. Use `\n`.

**6. Transcendentals agree to ~1 ulp, not exactly.** Measured above: `exp` differs on
0.561% of values, `log` on 0.235%, always by 1 ulp, because the JVM uses hand-written
intrinsics where Rust uses the platform libm. This is invisible at any normal print
precision and can only surface where a printed column's true value is **identically zero**
and the noise is all that remains. The fix is a rendering rule, not a tolerance: **a
rendering whose digits are all zero carries no sign.** Note it must act on the formatted
string — the underlying value is typically a tiny non-zero that merely *rounds* to `-0.0`,
so normalising signed zeros at the value level misses it.

**7. Elementwise `f64` methods are not always the Scala expression.** `f64::abs` maps
`-0.0` to `+0.0`, where Scala's `if x < zero then -x else x` leaves it alone; `powi` is
repeated squaring where a Scala loop is repeated multiplication; `f64::max`/`min` propagate
NaN differently from `math.max`/`math.min`. Port the *expression*, not the intent.

**8. `!(a..=b).contains(&x)` is not `x < a || x > b`.** They differ on NaN: `contains`
returns false for NaN, so the negation is true, where the explicit comparison chain is
false. Clippy suggests the rewrite; refuse it wherever NaN can reach the test.

**9. A view is not a copy, and the difference is arithmetic.** This is the one that would
have been easiest to "simplify" away, and the most expensive. `sumD` — the chunked, 8-way
unrolled sum — is only ever reached with a **contiguous array whose length is exactly
`rows * cols`**: one call site, `sumParallel`, guarded that way. `transpose`/`slice`/
`broadcastTo` return zero-copy strided views that fail the guard and are summed by the
SAME algorithm over a different sequence. As of 0.17.0 one rule covers every layout:
**8 unrolled accumulators over the logical row-major sequence, `min(MaxSumChunks, rows/8)`
row blocks above 65536 elements, partials combined in block order.** What differs between
a matrix and its transpose is the sequence, not the algorithm — so `m.sumParallel` ≠
`m.T.sumParallel` in the last ulp, and both are chunked. `sum`, `mean`, `std` and
`variance` are NumPy's as of 0.26.1: `np.sum` and `np.var` of the elements in memory order
(the axis with the smaller stride innermost, so a matrix and its transpose agree), the
backing array read in place when it holds exactly that sequence; any other view is summed in
NumPy's buffered pieces (8192 values, or one strip when a strip is over 4096), read in place
when its strips are contiguous, and its variance taken in one pairwise sum over all its
values, read in place when its strips are contiguous and over one copy otherwise. The view's
strides are walked in `udata::matreduce` alone (`Strips`, Scala's `Mat.gatherD`); `np` takes
slices or a fill callback.
`test-data/numpy-mat-parity/` (`py/gen_numpy_mat_reference.py`) holds NumPy's own results
and both twins read it (`MatNumpySuite`, `tests/mat_numpy.rs`).

Before 0.17.0 a strided view was one sequential accumulator, which made `m.T.sum` 3.3x
slower than NumPy with no way to improve it that did not move the last ulp. Both
languages changed together and the fixture was regenerated; `sum` on a view therefore
differs from what pre-0.17.0 produced. The contiguous path was not touched.

Two thresholds are part of that contract rather than tuning knobs, because each selects
between one block and many: `ParallelThreshold` (4096) for the contiguous `sumD` and
`StridedSumParallelThreshold` (65536) for the strided form. Change either and the answer
moves.

The family spells the guard as the shared `fastD` predicate, and
`min`/`max`/`argmin`/`argmax`/`cummax`/`cummin` give one stride-aware scan's answer
whatever the layout. Three consequences, all reproduced rather than tidied up:

- Materialising every derived matrix into a fresh contiguous copy — the obvious Rust
  simplification — silently picks `sumParallel`'s contiguous order where Scala picks the
  strided one.
- `Internal.create` materialises a *fragmented* view back into a copy, and its test
  compares the major stride against the row count. Dropping a column therefore copies on
  a wide matrix and stays a view on a tall one: the same logical slice, two different
  algorithms, decided by aspect ratio.
- `sum(axis)`, `mean(axis)` and `std(axis)` are NumPy's own (`numpy-axis-reference.txt`):
  every output starts at `+0.0`; lanes that run along the smaller stride (the column axis on
  a tie), or a single lane, are added pairwise, a strided lane copied out first; any other
  lane is one running total in index order, and `std(axis)` sums each lane's squared
  deviations in the lane's own order. A transposed view and its copy therefore report
  different axis results for the same lanes, as NumPy's do.

The `<rows>x<cols>` half of `test-data/mat-parity/` exists for exactly this, and both
suites assert the corpus actually distinguishes the two paths, so the rows cannot pass
vacuously.

**10. CSV I/O *failure* signaling differs by design; row content never does.** On any
file read to the end, every reader pair agrees row for row (480 fixture rows pin it,
`schema` included). On a file that cannot be opened or fails mid-read, the signal
diverges: Scala's `csvRows`/`csvRowsStream`/`csvRowsAsync`/`csvSchema` throw (empty only
for a missing file or directory), while Rust's lenient layer is total — `csvRows` returns
`[]`, the streams end early, `csvSchema` reports what was read — and `try_csv_rows` is
the throwing twin. Shared guarantee on a mid-read error, and the part to preserve: **no
reader fabricates rows** — Scala propagates the exception past the rows already yielded;
Rust ends the stream without flushing the parser's partial row. A fixture cannot pin any
of this (it would need a file that fails on demand), so it lives here.

The method that catches all of these is the same: a demo pair whose two halves print
byte-identical output, diffed at more than one size. Single-size agreement is weak evidence
— several of the above appeared only at small sample counts, where an empty collection or
an identically-zero column becomes reachable.

### The second divergence class: the same constant, two files

Items 1-10 are places the two *languages* disagree. There is a second class that no amount
of care about semantics prevents, and it is the one a downstream consumer is most exposed
to: a value edited in one twin and not the other. It has no language tell, no clever
near-miss, and it will not show up in a code review of either file alone, because each file
is internally consistent.

**Worked example, `marketSim` 0.19.1.** Eleven default parameters moved at once. In Scala
they are one statement block; in Rust they are eleven separate `let mut` bindings a hundred
lines from the parsing code. Ten were updated in both. `flight` went 0.38 → 0.30 in Scala
and stayed 0.38 in Rust. (The defaults moved again before 0.19.1 shipped, so the figures
below reproduce nothing you can run today — they are the incident, not a current reading.)

What that produced:

```
  annualised volatility   Rust 14.77%   Scala 14.80%
  daily return kurtosis   Rust 12.47    Scala 12.57
  drawdowns of 15%+       Rust 24.8/path  Scala 25.3/path
```

Every acceptance-gate verdict still agreed — all nine realism bands, all four mechanism
checks, all six fidelity bands, on both sides. A reviewer reading either report would have
seen a healthy world. The divergence lived in the fourth significant digit of a calibration
statistic, which is exactly where a consumer's threshold rule reads.

Two consequences worth stating plainly:

- **The gate cannot catch this and is not meant to.** A band asks "is this value plausible";
  both values were. Only the byte-diff asks "are these the same program".
- **A consumer that runs only one twin has no local signal at all.** One consumer runs the Rust
  binary exclusively; had this shipped, it would have silently inherited a different
  calibration from the one every published number in the CHANGELOG describes, with nothing
  on its side to notice.

**The rule that follows:** when a change touches values that live in two files, the
byte-diff is not a final check, it is the *only* check. Run it before believing any other
evidence — including a full green gate on both sides.

**Diff the mode that names the constant first.** For `marketSim` that is `-emit`: bare
`-emit` writes the *default* world and its sidecar lists every `World` field, so the same
divergence reads `"flight": 0.480000` against `"flight": 0.380000` instead of a 0.03
difference in annualised volatility. The statistical modes tell you *that* two programs
differ; a mode that prints the inputs tells you *which input*. Any demo pair with
configuration worth diffing should have one.

## Gaps inside already-ported modules (Tier 1 — cheapest wins, fixtures exist)

1. **`t3prf`: the closed-form entry points.** ~~Scala added `tprfClosedForm`,
   `plsClosedForm`, `pls1Fit` and `forecast3prf`; the Rust module predates them.~~
   **Done (2026-08-10):** all four ported, pinned by new `closed`/`pls` rows in the
   `tprf3-parity` fixture (615 rows appended; the pre-existing rows kept their
   original platform-generated values).
2. **`utime`: no clock, no between/duration family.** **Done (2026-08-10):**
   `utime::timeutils` ports `now`, `yesterday`, `nowUTC`, `secondsBetween`,
   `secondsSince`, `minutesBetween`, `hoursBetween`, `daysBetween`, `daysRounded`,
   `elapsedDays`, `getDuration`, `endOfMonth`, `quikDate`, `quikDateTime`,
   `monthAbbrev2Number`, `whenModified`, `ageInMinutes`, `ageInDays` — the pure parts
   pinned by new `between`/`duration`/`eom`/`quikdate`/`quikdt`/`mon2num` rows in
   `date-parity`. The difference family is zone-free **on both sides**: the Scala
   `ZoneId` parameters these functions once carried were judged misguided (a
   difference between two local datetimes is field arithmetic no zone can affect)
   and removed in 0.16.0, so these are exact ports. `whenModified` is UTC on both
   sides too, and `getMillis` (fields → epoch millis, at UTC — the exact inverse of
   `epoch2DateTime`) is ported with `getmillis` fixture rows. The clock divergence is
   closed: `localOffsetMinutes()` reads the machine's current UTC offset from one
   platform call (`GetTimeZoneInformation` / `localtime_r`'s `tm_gmtoff`, no tzdb, no
   new dependency), so `now` is local wall time exactly as in Scala, with a UTC
   fallback on platforms that cannot say. Remaining documented differences: `nowZoned`
   has no port (zone *resolution* needs a tzdb), and the `quik*` parsers answer
   `BAD_DATE` where Scala throws. `epoch2DateTime` was already ported
   (`upath::times`).
3. **`udata`: Big is ported, BigUtils is not.** **Done (2026-08-10):** `udata::bigutils`
   ports `numStr`/`numStrPct`/`num2string` + `NumFormat`, `str2num`, `isNumeric`
   (the four Scala regexes as character scans; two authoring accidents in them were
   repaired Scala-first in 0.16.0 — pattern 3's missing `(?i)`, pattern 4's unescaped
   dot — and the repaired behavior is what both sides pin), `isBad`/`orBad` and
   `big2double`; `Big.round` landed on **both** sides (`round(MathContext)` in Scala,
   `round(precision, mode)` here — `QuaxMerge` now calls it directly). 286 rows added
   to `big-parity`, including the significant-digit carry cases and Java's `%f`
   shortest-digits-half-up formatting quirks. (`getMostSpecificType: String | Big |
   DateTime` and `toStr(CVD)` still wait on inference and Mat — see below.)
4. **String sugar:** `local`, `readCsv`/`readCsvB`/`readCsvF`/`writeCsv` on String —
   one-line delegation to the existing UPath loaders.
5. **`uni` misc, already half-present:** `tmpDir`, `pwd`, `isWinshell`, byte-array
   `cksum` overloads.

## New modules (Tier 2 — the porting-ergonomics play)

6. **`Proc` → new `uproc` module.** `run → ProcResult{status, stdout, stderr, cmd}` +
   `ok`, `execLines` (spawn + lazy line reader), the `proc` builder, `where` /
   `whereInPath`, `bashExe`/`pythonExe`/`unameExe`, `uname`, `osType`, `isWsl`,
   `hostname`. Pure `std::process`, zero new dependencies. The single biggest enabler
   for porting `jsrc` scripts — the pallet migration leaned on `execLines`/`run`/
   `bashExe` at ~15 sites.
7. **`cli.ArgsParser` → new `cli` module.** **Done (2026-08-11):** `eachArg`
   (closure over an explicit `ArgCtx`, since Rust has neither partial functions nor
   dynamic scoping), `showUsage`, and the cursor family `thisArg`/`consumeNext`/
   `peekNext`/`nextInt`/`nextLong`/`nextDouble`. Named `cli`, not `ucli`, to match the
   Scala package. The program name comes from the caller's *source* file via
   `#[track_caller]` + `Location::caller().file()` — NOT `argv[0]` as this item
   originally proposed: Scala names the source file (scala-cli properties, then a
   macro), so `treestat.rs` beside `treestat.sc` is the faithful mirror while an
   executable name would not be. Demonstrated by the `treestat` pair, which exercises
   every cursor method.
8. **`HereDoc.DATA/END`** — portable as a `data!()` macro using `file!()` to locate
   the source file; works for rust-script-style single files. Small; low priority.
9. **`inferType(path, scanRows)` + `getMostSpecificType`** — column type inference
   over String | Big | date. Both ingredients are already ported; only the classifier
   is missing.

## The big-ticket item (Tier 3): the Mat/Vec stack, ~590 public methods

`Mat` 319 (the core type — construction, shape, broadcast arithmetic, AND the whole
reduction/stat family: `sum mean std variance min max argmin argmax cumsum abs power
norm` plus their `axis` variants) · `VecExts` 77 (thin `CVec`/`RVec` facade; nearly
every method delegates via `.asMat`) · `MatFacades` 63 · `MatDOps` 36 (Double-
specialised **indexing**: 18 `apply` + 18 `update` overloads over `Range`, `Int`,
`::`, `Mat[Boolean]`, `Array[Int]` — not reductions) · `MatMathOps` 23 (elementwise
math and activations: `sin cos tanh floor ceil sigmoid relu softmax logSoftmax gelu
elu dropout log10 log2 trunc …`) · `MatPandasOps` 22 (`describe rolling shift diff
percentile percentileOf valueCounts nlargest nsmallest nunique idxmax idxmin median
histogram between unique sort argsort pct_change …`) · `MatElem` 15 ·
`BlasCrossover` 9 · `MatSignalOps` 4 · `MatFormat` 5, plus `AggOp`/`JoinType`/
`matResultOps` groupBy/join.

Two facts make this more tractable than the count suggests: the crate **already
depends on ndarray + rayon with an optional BLAS feature** (the "no dependencies"
story is specifically no JNI / no date crate / no decimal crate / no regex engine),
and `matcsv` already has a minimal matrix type with `nrows`/`ncols`/`dim`/indexing
that the loaders return. Realistic phasing:

- (a) ~~`MatD`/`CVecD`/`RVecD` core — construction, slicing, transpose, broadcast
  arithmetic~~ **done**, though *not* over `Array2<f64>`: `MatD` is a flat
  `Arc<[f64]>` plus Scala's own `(transposed, offset, rs, cs)` descriptor. `Array2`
  forces a `Result` and an `Option` into paths that cannot fail, in a crate free of
  `unwrap`/`expect`/`panic!`, and it cannot express Scala's stride-0 broadcast or its
  fragmented-layout rule — which are load-bearing, not incidental (see checklist item
  9). `ArrayView2::from_shape` over the same buffer stays available, zero-copy, when
  matmul and the BLAS crossover arrive;
- (b) ~~the reduction/stat family (in `Mat` itself, not `MatDOps`): `sum mean std
  variance min max argmin argmax cumsum abs power norm` + `axis` variants~~ **done**;
- (c) ~~the `MatDOps` indexing surface: the `apply` gather family, mask indexing, and the
  `update` write family; `MatMathOps` elementwise math~~ **done**;
- (d) ~~pandas ops~~ **done** — `udata::pandas` (`MatPandasOps` + `RollingWindow`) and `udata::signal` (`MatSignalOps`), 469 `pd.*`/`sg.*` fixture rows;
- (e) ~~`matmul` and the BLAS question; `leastSquares` and the decomposition family~~ **done** — see "matmul" and "linear algebra" below;
- (f) ~~`matResultOps` join/groupBy~~ **done** — `upath::matresult`: `groupBy`/`groupByOps`/`merge` on `CsvTable<f64>` (Scala's `MatResult`), `AggOp`, `JoinType`; the two suites (`MatResultOpsSuite`, `matresult::tests`) run the same tables to the same layouts.

Two constraints that shape (a)/(b), recorded so they are not rediscovered late:

**Rust cannot overload, and `Index` cannot slice.** `MatDOps`'s 36 `apply`/`update`
overloads are distinguished purely by argument type, which has no Rust analog; and
`std::ops::Index` must return a `&Self::Output`, so `m[(0..5, 2)]` cannot construct a
new vector. Only scalar element access can use bracket syntax.

**Decision: distinct named methods, CamelCase, resolved by the naming contract above
in two steps.** (1) Where Scala already has a *named* method for the operation, mirror
it exactly — `at`, `slice`, `head`, `tail`. (2) Where the operation exists only as an
`apply`/`update` overload, use CamelCase with a suffix naming the argument pattern, so
the pieces mirror `apply`/`update` collectively — the established `ofFull`/`ofYmd`
precedent: `applyRowsCol`, `applyRowCols`, `applyAllCol`, `applyRowsAll`, `applyMask`,
`applyRowsIdx`, `updateRowsCols`, … Add `Index<(usize, usize)>` for scalar reads as
Rust sugar over `at`.

Do **not** spell these `rows_range`/`select_rows`: a snake_case name on `MatD` is only ever the
mechanical alias of a camelCase method (`apply_rows_cols` of `applyRowsCols`), never a second
design. Note also that `row`/`col` are unavailable as
accessor names — in Scala they are the varargs *constructors* `Mat.row(1,2,3)` /
`Mat.col(1,2,3)`, and must stay constructors here.

**As applied in (a)/(b).** Two additions the contract did not anticipate:

- **An `Axis` suffix for the axis overloads**, since `sum`/`sum(axis)` collide the same
  way `apply` overloads do: `sumAxis`, `meanAxis`, `minAxis`, `maxAxis`, `stdAxis`,
  `cumsumAxis`. `cummax`/`cummin` keep their bare names — Scala has no non-axis form of
  them, so there is nothing to disambiguate.
- **`slice` and `applyRowsCols` are different operations and must not be conflated.**
  Scala's `m.slice(rows, cols)` is a zero-copy *view*; `m(rows, cols)` gathers a fresh
  contiguous *copy*. They differ in more than allocation — the copy lands on the fast
  summation path and the view does not — so the port keeps both, and `head`/`tail` build
  on the copying one exactly as Scala's do.

**As applied in (c).** Three decisions the contract did not anticipate:

- **Mutation is a separate type reached by a panicking conversion.** `MatD::intoMut()`
  consumes the matrix and returns a `MatMut`, panicking if anything else holds the
  buffer. Scala and NumPy each have one always-mutable type, and writing through a view
  mutates the parent; no safe Rust design reproduces that, so the divergence is made
  loud rather than silent. It panics rather than returning a `Result` because a `Result`
  propagates — a ported function that mutates a matrix it received would return
  `Result<…>` where its Scala original returns a plain value, and every caller up the
  chain would inherit it, changing the shape of the port rather than one call site.
  Copy-on-write was the third candidate and is the worst: it reads exactly like Scala
  while inverting the semantics, since the view would stop tracking its parent.
  `MatD::zeros(r, c).intoMut()` is the one construction route, mirroring Scala's single
  `MatD.zeros`; `examples/tprf_runner.rs` is the reference call site.
- **`MatBool` is a real type, not `&[bool]`** — and not `MatB`, which is Scala's alias
  for `Mat[Big]` and stays reserved for that port. Scala's `Mat[Boolean]` supports `&&`/`||`/`!`,
  `all`/`any` with axis forms, and `where`; every one needs the shape. Rust cannot
  overload `&&`, so those are `BitAnd`/`BitOr`/`Not`, and `where` is a keyword, so
  `Mat.where(cond, x, y)` becomes `cond.whereMat(x, y)` / `cond.whereScalar(x, y)`.
  `:==`/`:!=` are not Rust identifiers either and become `eqTo`/`neTo`.
- **The mask family is IEEE in both languages, as of 0.17.0.** `gt`/`lt`/`gte`/`lte`/
  `eqTo`/`neTo` are false at every NaN and treat `-0.0 == 0.0`. Scala previously routed
  them through `Ordering[Double]` — `TotalOrdering`, which ranks NaN above every number
  and `-0.0` below `0.0` — and so disagreed with NumPy; the Scala side moved to match.
  `TotalOrdering` remains correct for `min`/`max`/`sort`/`argmax`, which are order
  statistics; a mask is not one. Note this is the *opposite* direction from the ordering
  rule the reductions follow, and the two are easy to conflate.

**`MatMathOps` is formula-pinned, and only its exact members are bit-pinned.** Every
method is a per-element function, so the contract is the formula as Scala spells it —
`relu` as `Math.max` (NaN survives, `-0.0` → `+0.0`, unlike Rust's `f64::max`), `log2` as
`ln x / ln 2`, `gelu`'s association, `softmax`'s plain-fold sum after max-subtraction —
and the port copies each choice. `floor ceil trunc relu leakyRelu dropout` are exact and
the fixture holds them bit for bit (`math.*` rows, 275 of them). The transcendental
members inherit the `exp` situation above; measured on the bounded corpus, JVM vs Rust:

| function | inputs that differ | max ulps |
| :--- | ---: | ---: |
| `sin cos tan asin acos atan atan2 log10 exp` | 0.1–21% | 1 |
| `sinh cosh tanh log2 sigmoid` | 0.1–28% | 2 |
| `elu` | 0.2% | 64 |
| `gelu` | 7% | 292,378 |

The last two are the formula's conditioning, not a divergence: `gelu` at x = −5 computes
`0.5·x·(1 + tanh(−8.45))` with `1 + tanh ≈ 4.5e-8`, so one ulp of `tanh` is 2e-9 of the
result while its absolute error stays ~1e-16. That is why those rows are pinned on an
**absolute** grid — 2⁻³², coarser than `exp`'s 2⁻⁴⁰ because outputs like `sinh(−5) ≈ 74`
leave 2⁻⁴⁰ only ~64 ulps wide (a 2-ulp libm disagreement then crosses a grid line once per
few thousand elements — which is exactly how the first regeneration failed); `softmax`/
`logSoftmax` on 2⁻²⁴, since every element of a lane inherits a 400-term sum's drift. The
corpus is bounded so every output is O(1) (`tan` on `m/4`, `arcsin arccos sinh cosh` on
`m/5`, logs on `|m|+1`). `dropout` takes the generator explicitly — the crate has no
global RNG — with Scala's draw order, so a seeded call agrees exactly.

**matmul: `matmulPure` is the pinned loop on both sides; `*@` in Scala is BLAS by
default (`os-best`), Rust's `matmul` is the pinned loop.** Decided on measurement (this machine, 24 threads, all BLAS columns OpenBLAS; ms/call,
best of runs; re-measure with `sbt "runMain uni.apps.MatmulProbe"`,
`cargo run --release --bin bench_matmul`, `python py/bench_matmul.py`):

| shape | Scala pure | Scala BLAS | Rust pure | Rust `matrixmultiply` | Rust OpenBLAS | NumPy |
| :--- | ---: | ---: | ---: | ---: | ---: | ---: |
| 64³ | 0.056 | 0.010 | 0.028 | 0.030 | 0.0084 | 0.0090 |
| 128³ | 0.18 | 0.089 | 0.12 | 0.15 | 0.094 | 0.083 |
| 256³ | 0.77 | 0.20 | 0.44 | 0.72 | 0.35 | 0.32 |
| 512³ | 4.7 | 0.7–1.25 | 2.4 | 4.3 | 1.08 | 0.91 |
| 512×8×512 | 0.23 | 0.21 | 0.47 | 0.41 | 0.36 | 0.36 |
| 512×512×8 | 0.16 | 0.085 | 0.10 | 0.16 | 0.094 | 0.085 |

Three facts decided it. The pure tiled loop — `TILE = 32`, parallel over row tiles, a
**sequential k-sum from 0.0 per cell** — is reproduced bit for bit by the port (22
fixture rows, `mmfnv`/`tmmfnv`, second operand a transposed view) and, since neither
runtime fuses `x*y + z`, is **independent of the machine**; nothing else in the table
is — an optimised BLAS and `matrixmultiply` pick kernels by CPU feature and thread
count. (The *reference* BLAS is the exception that proves the rule: its `dgemm` is a
sequential k-loop per cell and reproduces the pinned bits exactly, as it does on the Linux
CI runner — which is why the sensitivity tests assert against a deliberately reassociated
kernel rather than against "BLAS differs".) For
Rust, pure-parallel already beats `matrixmultiply` above 128³, so the pin costs nothing
against the dependency-free alternative; OpenBLAS is 1.3–2.2× faster and needs the system
library — a build-time feature a library cannot switch on for its users, so the Rust
default stays pinned. Scala can choose at runtime, and does what NumPy does: `*@` goes to
a native BLAS by default (2–4× on large dense products, level with NumPy on every OS),
and reproducibility is the opt-in — `-Duni.mat.blas=pure` for a program, `matmulPure` per
call. Every fixture generator and demo pair calls `matmulPure` explicitly, so the parity
contract never depends on either language's default.

The flag: Scala `-Duni.mat.blas=os-best|bundled|system|pure` or env `UNI_MAT_BLAS`
(property wins, read once; no programmatic setter; the Linux one-OpenBLAS-per-process
rule and the netlib-LAPACK path under `system` are documented on `Mat.blasChoice`); Rust
`--features blas`, which is already the act that links OpenBLAS. Both sides expose
`matmulPure` (pinned, whatever the mode) and `matmulBlas` (BLAS, whatever the mode; Rust:
only under the feature, so a call in a non-BLAS build is a compile error). `blasThreshold`
is tuning, not contract: products under it take the pinned loop in every mode, so it
decides which algorithm runs and moves last ulps.

**`Tprf3` multiplies through `*@`** — BLAS under the Scala default, the pinned loop under
`pure` and in Rust; its parity fixture compares to `rtol 1e-9`, so either mode passes.
Under `pure` the cost turned out
to be larger than the skinny-shape row above suggested — IS Full 0.25 → 0.67 ms at first
— because `Tprf3` multiplies narrow outputs (`*@ y`, `*@ β`: one to three columns) and
transposed-view left operands (`X'`), neither of which the square benchmarks exercise.
The answer was to make the pure loop fast on *those* shapes rather than to exempt one
consumer from the contract: `MatmulPure` is now a 4×4 register-accumulator microkernel
over packed panels (`B` 4-wide, `A` k-major when its k-stride is not 1), with a streaming
saxpy path for short K and narrow outputs, and a 2-D parallel split so few-row products
still fill the pool. Bit-identical throughout — every candidate was checked against the
fixture. Result on the large `Tprf3` rows: within ~1.2–1.9× of BLAS (launch variance on
these sub-ms rows is ±30%), pure ahead on the small rows; 512³ 6.5 → 1.4 ms. The Rust
kernel took the same microkernel (8-wide panels, since LLVM vectorises the lane loop):
512³ 2.4 → 1.7 ms, the skinny `512×512×8` 0.10 → 0.03, the middle sizes a wash — LLVM
was already vectorising the old loop, so the JVM's 4× is not repeatable there. What
remains between it and `matrixmultiply` single-threaded (14 vs 4.3 ms) is ISA: the crate
targets baseline x86-64 while `matrixmultiply` dispatches AVX2 at runtime, and closing
that needs `#[target_feature]` behind an `unsafe` call, which this crate allows beyond FFI
only for a kernel chosen at run time that gives its scalar loop's bits (`np`'s sum blocks).

**Mat[Float]: single precision, bit-for-bit.** `MatF = Mat<f32>` (`udata::matf`) mirrors
the Scala `Mat[Float]` paths: the generic sequential folds in `f32`, `Float.compare` for
the order statistics (`java_float_compare`), IEEE masks widened to `f64` as `cmpIeee`
does, `sqrt`/`std` through `f64` (`MatElem[Float].sqrtT`), `abs` under IEEE `<` (so
`-0.0` and NaN survive — `Numeric[Float].lt` is IEEE while `Ordering[Float]` is total),
`matmul` as the sequential k-sum per cell that `multiplyFloat`'s tiling produces, LU with
the pivot by `|toDouble|`. Deterministic single precision, so 286 `mf.*` rows pin raw
`floatToIntBits`. Not pinned: `exp`/`log` (through `Math.exp`); not present: the
Double-only decompositions, and Scala's `Mat[Float]` BLAS route (`matmul` is always the
pinned loop here).

**Mat[Big]: the exact-decimal matrix, digit-for-digit.** On the Scala side `Mat[Big]` is
the generic `Mat[T]` with `Fractional[Big]`: no `fastD` branch, so every reduction is the
plain sequential row-major fold and every elementwise op the guarded `Big` operator. The
Rust `MatB` reproduces those folds — `sum mean std variance norm cumsum` and the axis
family from `Big(0)`, `power` as repeated multiplication from `Big(1)`, `matmul` as a
sequential k-sum, LU `inverse`/`determinant`/`solve` with the pivot chosen by `|toDouble|`
— and the fixture pins results as `BigDecimal.toString` text, scale included (293 `bm.*`
rows on shapes up to 64×64, a NaN-injected variant alongside). Rules pinned there:
`BigNaN` orders highest (`compare`), so `sort` puts it last, `min` skips it, `max` returns
it; the ordering masks `gt lt gte lte` are false against it (guarded operators) while
`:==`/`hasNaN` recognise it; arithmetic and every fold propagate it. `exp`/`log` go
through `Math.exp` on both sides and are not fixture-pinned (libm). `svd eig cholesky
lstsq pinv matrixRank` are Double-only in Scala and absent from `MatB`. Two `Big::sqrt`
defects surfaced only here — the scalar fixture never hit them — and are fixed: the result
now strips trailing zeros down to the preferred scale as `BigDecimal.sqrt(mc)` does, and
an inexact root rounds ONCE on the most significant dropped digit rather than digit by
digit (which double-rounded a `…49` tail up).

**Linear algebra: two contracts, stated per method.** The pure-JVM methods (`diagonal`
`trace` `norm(ord)` `determinant` `inverse` `solve` `qrDecomposition` `outer` `cross`
`kron` `tril` `triu` `fillna` `cov` `corrcoef`) are loops with a fixed association order,
so the port reproduces them operation for operation and the fixture pins their bits
(`la.*` rows, raw). The LAPACK-backed ones cannot be pinned that way: LAPACK's blocked
kernels reassociate, and the bundled and system OpenBLAS differ from each other in the
last ulps. The crate computes them itself — one-sided Jacobi (Hestenes) SVD behind
`svd`/`lstsq`/`pinv`/`matrixRank`, Cholesky–Banachiewicz behind `cholesky`, EISPACK
`orthes` + `hqr2` (the JAMA spelling) behind `eig`/`eigenvalues` — and the fixture pins
singular values, solutions, ranks and sorted spectra on a 2^-20 grid, on the shapes whose
conditioning keeps a 1e-13 kernel difference inside a grid cell (`MatParityGen.laTol`:
small, or far from square; the symmetric spectrum is scaled by its trace first).
Eigenvectors and singular vectors are a basis, not a canonical one — LAPACK's
normalisation is reproduced (unit norm, largest component real for complex pairs), signs
are not a contract, and only `A·v = λ·v` / `U·S·Vᵀ = A` are asserted. `dgesdd`'s
argument checker in netlib sizes `u` as m×m whatever `jobz` says, which is why the JVM's
`system`-mode path uses `dgesvd`; the Rust side has no such constraint. Two things Scala
throws for come back as `Err(Error::SingularMatrix)`: an exactly-zero LU pivot
(`determinant`/`inverse`/`solve`; NumPy's `det` would return 0) and a non-positive-definite
`cholesky`.

**Where the two pure kernels stand (zx, 2026-08-18, `MatmulProbe` / `bench_matmul`, 512³).**
Single-threaded the Rust kernel is ~1.2× faster (14.1 vs 16.9 ms — LLVM vectorises the
8-wide panels even at SSE2 baseline; C2 keeps the 4×4 register block scalar), and both
parallel splits scale near-linearly from there (Scala 8.85 → 6.87 → 4.92 → 3.38 → 2.89 → 1.90
ms at 2/3/5/7/9/24 threads; Rust 7.37 → 5.19 → 3.96 → 3.19 → 2.76 → 1.74 at 2/3/4/6/8/24), so
the few-core gap seen on the 4-core Linux machine is the kernel difference magnified by JVM 17
on Skylake, not a split inefficiency. The microkernel is the right choice on the JVM: forcing
the streaming saxpy path (`-Duni.mat.pure.minKMicro=100000`) is 1.55× slower at 512³.
Closing the remaining kernel gap needs SIMD, which is the Vector API question below;
since `*@` is BLAS by default it matters only under `-Duni.mat.blas=pure`.

The Vector API was ruled out for this: `jdk.incubator.vector` must be added to the
module graph by every JVM that runs the library, and most scala-cli scripts do not, so a
hard dependency in `Mat` would break them at class-load time. A reflective kernel behind
a fallback is the next step if the remaining gap ever matters.

`slice` also takes `Range<i64>` rather than `Range<usize>`, because Scala reads a
negative *start* as an offset from the end (`-2 until 0`). Only the start is adjusted
there, and the length stays the range's own; that asymmetry is mirrored, not corrected.

**Reductions must be bit-exact, not merely correct.** `sum`, `mean`, `std` and
`variance` are `np::sum` and `np::var` on the elements in memory order, in NumPy's pairwise
order (halves, split at a multiple of 8, down to blocks of at most 128 elements, each
added in eight running totals). On an x86-64 processor with AVX2, detected at run time with
no `target-cpu` flag, a block's eight totals are two 256-bit vectors (Scala: `NpSimd.sumBlock`,
when the JVM has the Vector API): the same additions in the same order, so the same bits; the
split and
the additions between blocks are one scalar code for both kernels. Only the sign of a NaN
made where a NaN meets a NaN of the other sign inside a block is left open, as Rust leaves
it. `sumParallel`'s `Mat.sumD` is not a naive fold either:
`sumRange` accumulates into 8 unrolled accumulators combined as
`((s0+s1)+(s2+s3))+((s4+s5)+(s6+s7))`, and above `ParallelThreshold` (4096) the array is
split into `min(MaxSumChunks, n/4096)` chunks (`MaxSumChunks` = 16, pinned to a constant
precisely so the result is machine-independent), each summed by `sumRange`, partials
combined sequentially. A Rust
`iter().sum()` lands on a different last ulp from either. The fixture must straddle
**both** `sumD` thresholds — sizes below 4096, between 4096 and 65536, and above
65536 — since each region exercises a different chunk count.

`Mat[Big]` and a generic `Mat<T>` stay deferred — no consumer yet, and little is lost
by waiting: `pub type MatD = Mat<f64>` generalises later without moving call sites,
while bit-exact `sumD` is inherently f64-specific and would need an f64 specialisation
under any generic scheme. This is the only multi-session item; everything above it is
hours, not days.

## Intentionally no Rust analog (documented, not forgotten)

- `cli.Caller` macros — `file!()`/`line!()`/`column!()` are native.
- `showLimitedStack`/`getLimitedStackTrace` — Rust errors are `Result`; backtraces
  are a different mechanism.
- `LocalDateTime`/`Instant` extension shims — java.time interop only.
- `given Conversion` Int/Long/Float/Double→Big — Rust `From` impls cover it; the
  Scala conversions don't participate in `==`/overload resolution anyway.
- `withTimeConfig`/`withDMY`/`withMDY` thread-local config — Rust's explicit
  `parseDateSmartWith(config)` is the documented equivalent.
- `eprint`/`eprintln`/`eprintf` — macros.
- `LcLookupOrderedMap` — internal to the mount tables on both sides.
- `posixAbs`/`posixRel` — deprecated on the Scala side, headed for `private[uni]`
  (never removal: they power `posix`/`relpath`). Not ported as public API; the same
  machinery lives internally in `upath::resolve`. Its two long-documented quirks
  were repaired in 0.16.0, both sides together: case-folding became a context
  property (fold on Windows/macOS, exact on Linux — the unconditional fold
  mis-relativised case-twin paths there), and every relative form now absolutises
  (the `a/b`-vs-`bare.txt` asymmetry is gone).
- `FileOps.loadSmartUrl` — HTTP; would need a network dependency. Feature-gate later
  if ever.

## Recommended order

1. `t3prf` closed-form four — closes a real hole in a module the README calls ported.
2. `utime` clock + between/duration family — direct script-porting friction,
   fixture-able against `java.time`.
3. BigUtils formatting + `Big.round` on both sides — accounting fidelity.
4. `uproc`, then `ucli` — the two modules that make script ports mechanical.
5. String sugar + misc, opportunistically.
6. ~~Mat phases (a)–(b), scoped by a real consumer rather than by API completeness:
   the first milestone is the ~14 operations `jsrc/marketSim.sc` needs, which lands a
   byte-identical demo pair and pins `sumD` bit-exactness against a live workload.~~
   **Done.** The consumer-first scoping worked: `marketSim` drove milestone 1, and the
   view model that followed was verified by re-running that same pair (still byte-
   identical across twelve configurations) alongside a 297-row 2-D fixture. Phase (c)
   followed: the aliasing decision `update` forces is settled (`MatMut`, reached by a
   panicking conversion), and mask indexing brought `MatBool`. Then matmul, which made
   `tprfRunner` / `tprf_runner` the eighth demo pair, and `MatMathOps`, which closed
   phase (c); the decomposition family closed phase (e), pandas and signal ops phase (d),
   `groupBy`/`merge` phase (f). What remains of `Mat` is `Mat[Big]`.
