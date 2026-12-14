---
name: uni-numerics
description: What the uni library already provides for random numbers, linear algebra, statistics, dataframe operations, exact decimals and plotting, in both Scala and Rust, and which of it is bit-identical across the two. Read this BEFORE writing any numerical routine, any random draw, any transcendental, or any code whose output the twins must agree on.
---

# uni's numerical surface, and what the twins agree on

Two rules first, because they are the ones that get broken.

**Do not hand-roll what is here.** Random draws, a matrix decomposition, a percentile,
a rolling window, a deterministic exponential: all of it already exists in both
languages, already parity-gated. Reaching for `scala.util.Random`, `rand`, `f64::ln` or
a fresh Gaussian is how a twin divergence gets introduced.

**Do not assume parity; look it up.** Most of this library is bit-identical between
Scala and Rust by construction. Some of it is pinned to a grid instead, and the
difference decides whether a rank, a sign or a gate verdict is reproducible.

`rust/PARITY.md` is the authority and carries the full module inventory. This is the
lookup table.

## Random numbers — `NumPyRNG` / `NumPyRng`

`uni.data.NumPyRNG` and `uni::NumPyRng`. PCG64 with NumPy's own stream, so a seed
reproduces NumPy's sequence, and **bit-identical across the twins**.

| need | Scala | Rust |
| :--- | :--- | :--- |
| uniform in [0,1) | `nextDouble()` | `next_f64()` |
| uniform in [lo,hi) | `uniform(lo, hi)` | `uniform(lo, hi)` |
| standard normal | `randn()` | `randn()` |
| integer in [0,bound) | `nextBoundedInt(b)` | `next_bounded_u32(b)` |
| raw bits | `nextLong()` / `nextInt()` | `next_u64()` / `next_i32()` |
| NumPy's `integers(lo, hi)`, unbiased, any range | `integers(lo, hi)`, `integers(lo, hi, n)` | `integers(lo, hi)`, `integers_n(lo, hi, n)` |
| slice index, element, coin | `index(len)`, `choice(xs)`, `coin()` | same |
| NumPy's `shuffle` / `permutation` | `shuffle(arr)`, `permutation(n)` | same |
| NumPy's `normal(mean, sd)` | `normal(mean, sd)`, `normal(mean, sd, n)`, `randn(n)` | `normal`, `normal_n`, `randn_n` |
| NumPy's spellings of the above | `defaultRng(seed)`, `random()`, `random(n)`, `standardNormal()`, `standardNormal(n)` | `default_rng(seed)`, `random()`, `random_n(n)`, `standard_normal()`, `standard_normal_n(n)` |
| raw 32 bits, sharing NumPy's buffered half | `nextUInt32()` | `next_u32()` |
| a stream per unit of parallel work (`rng.spawn`) | `rng.spawn(n)`, `NumPyRNG.withKey(seed, key)` | `rng.spawn(n)`, `NumPyRng::with_key(seed, key)` |

`nextBoundedInt` / `next_bounded_u32` skips Lemire's rejection step and leaves NumPy's stream
on about `bound` draws in 2^32; new code that must match NumPy uses `integers`. Never derive
per-unit seeds by arithmetic (`seed + k`): use `spawn` or `withKey`.

**Never use a language-native generator in code that has a twin.** `scala.util.Random`
is `java.util.Random`, whose `nextGaussian` scales by `StrictMath.log`; Rust's `rand` is
a different algorithm entirely. `-calibrate` and the calibration search were both moved
onto `NumPyRNG` for this reason.

`randn` is a ziggurat. The rectangular path, which is the overwhelming majority of
draws, is integer arithmetic and exact. The wedge's accept test calls `exp` and the
tail calls `log1p`, so those two branches are pinned rather than exact — a returned
value can differ in the last place in the tail, and an accept decision could in
principle flip where two doubles sit within an ulp of each other. Seed a generator with
a non-negative value: Scala types it `Long` and Rust `u64`.

## Linear algebra and matrices — `Mat` / `MatD`

`uni.data.Mat` and `uni::udata`. A strided view model on both sides, so `transpose`,
`slice` and `broadcastTo` are views, and **which summation algorithm a matrix gets is a
function of its layout in both languages alike**.

- **Core**: broadcasting arithmetic, the `apply*` gather family, `reshape` `ravel`
  `flatten` `item`.
- **Reductions**: `sum` `mean` `min` `max` `argmin` `argmax` `std` `variance` `norm`,
  and the axis family `sumAxis` `meanAxis` `stdAxis` `cumsumAxis` `cummax` `cummin`
  plus `rowSums`/`colSums`/`rowMeans`/`colMeans`.
- **Elementwise**: `abs` `power` `exp` `log` `sqrt` `clip` `cumsum`, and in
  `MatMathOps` the trig, `floor`/`ceil`/`trunc`, `log10`/`log2`, `sigmoid`/`relu`/
  `gelu`, `softmax`/`logSoftmax`.
- **`linalg`**: `diagonal` `trace` `normOrd` `determinant` `inverse` `solve`
  `qrDecomposition` `outer` `cross` `kron` `tril` `triu` `fillna` `cov` `corrcoef` —
  bit-identical. `svd` `lstsq`/`leastSquares` `matrixRank` `pinv` `cholesky` and
  `eig`/`eigenvalues` — pinned on a 2^-20 grid, not exact.
- **`matmul` / `*@`**: routes to a native BLAS above a size crossover.

### BLAS, and the one trap

`-Duni.mat.blas=…` or `UNI_MAT_BLAS`, read once per JVM. `os-best` (the default),
`bundled`, `system`, or `pure`. **`pure` is the only setting that is bit-identical to
the Rust port and machine-independent**; use it whenever reproducibility outranks
speed. One BLAS per process on Linux: the system and bundled OpenBLAS interpose on each
other and a process holding both segfaults.

## Statistics and dataframes

- **`udata::pandas` / `MatPandasOps`**: `idxmin` `idxmax` `sort` `argsort` `nlargest`
  `nsmallest` `between` `unique` `nunique` `valueCounts` `diff` `shift` `pct_change`
  `percentile` `median` `describe` `rolling(window).{mean sum min max std}`
  `histogram`. Every ordering is `Double.compare` and every sort stable, so the bits
  agree.
- **`udata::signal` / `MatSignalOps`**: `polyval` `convolve` `correlate` bit-identical;
  `polyfit` through `lstsq`, so on the 2^-20 grid.
- **`MatResult`**: `groupBy` and `merge`, first-appearance key order.
- **`uni.stats.Tprf3` / `t3prf`**: the three-pass regression filter and its closed
  forms — `t3prf`, `tprfClosedForm`, `plsClosedForm`, `pls1Fit`, `forecast3prf`, plus the
  in-sample and out-of-sample procedures with IS Full's `alpha` and `avar`, the `refit`
  interval of Recursive and Rolling, and `fit3prf` (a fitted `Tprf3Model` whose `predict`
  takes raw rows). Any number of proxies on both sides, and `t3prf` and `tprfClosedForm`
  carry the pass state (`phi`, `sigma`, `phiHat`, `beta3`) and the scaled `X`, `y` and `Z` on
  both; `Lm`, the members the result derives (`estimateYhat`, `pass1columnsRsquared`,
  `degreesOfFreedom`, `adjRsq`, `rss`, `coefficients`, `intercept`) and the closed forms'
  handling of missing values are on both too. Still differing: a `tprfClosedForm` regression
  left with fewer rows than coefficients is an error in Rust, where Scala throws or returns
  numbers that are no fit; the closed forms' `rollfore` (Rust T×1 missing, Scala 1×1 zero).

- **`uni.data.np` / `uni::np`**: NumPy's functions under NumPy's names on arrays / slices, for
  porting Python line by line: `where` (`where_` in Rust) `nonzero` `concatenate` `roll` `take`
  `delete` `diff` `clip` `sort` `argsort` `argsort_desc` `unique` `lexsort` `searchsorted` `sum`
  `mean` `var` `std` `nansum` `nanmean` `nanvar` `nanstd` `max` `min` `argmax` `argmin` `median` `percentile`
  `cumsum` `maximum_accumulate` `minimum_accumulate` `add_reduceat` `maximum_reduceat`
  `nan_to_num` `interp` `rankdata` `corrcoef` `spearmanr` `median_abs_deviation`
  `expanding_median` `expanding_mad` `rolling_median` `rolling_mad` `bisect` `packbits` `unpackbits` (with `bitorder`, and by row) `bitwise_count`
  `take_along_axis`; constructors and `astype` with NumPy's dtype names, `compress` `putmask`
  `place`, `stack` `column_stack` `expand_dims`, `maximum` `minimum`, `fsum` `fmean` `quantiles`
  `combinations`, `tobytes`, `save` / `savez` / `load` for uncompressed `.npy` / `.npz`;
  `searchsorted_ord` for any ordered type, `nanmax` `nanmin` `max_initial`, the one-pass
  `max_drawdown` / `drawdown` / `drawdown_from` (`DrawdownWalk`), `roll_bits`, `nnls`,
  `np.linalg.lstsq` (`np::linalg::lstsq` / `lstsq_rcond`). The full list is
  the table in `rust/docs/RustCheatSheet.md` and `docs/ReferenceGuide.md`.
  Bit-identical across the twins AND to NumPy / SciPy (1266 reference cases; `nnls` is
  SciPy's to about 1e-9 and `linalg.lstsq`, by each twin's own SVD, NumPy's to a relative 1e-10), with NumPy's order (NaN last, `-0.0 == 0.0`, stable) and NumPy's pairwise sums, so
  `np.sum` is not `MatD.sum` in the last bit. Do not mix the two families inside one statistic.
  Rust's `MatD` also has a snake_case alias of every camelCase method.

**`Ordering[Double]` is `Double.compare`, not IEEE**: NaN ranks highest, `-0.0 < 0.0`,
and `minimum(NaN, 1) == 1` as in Scala rather than as in NumPy. Rust's `total_cmp` is
the near-miss that looks right and is not.

## Exact decimals — `Big`

`uni.data.Big` / `udata`. Full arithmetic including `round(precision, mode)` and
HALF_EVEN contexts, `loadMatBig`/`loadSmartBig`, `numStr`/`NumFormat` at Java `%f`
fidelity, `str2num`, `isNumeric`. `Mat[Big]` / `MatB` carries the matrix surface over
it. `BigNaN` is an equality-recognised sentinel: every operation must guard it or it
vanishes silently.

## Plotting — `uni.plot` / `uplot`

`plot scatter hist bar heatmap boxPlot pairs`. **Byte-identical SVG**: both sides draw
the chart themselves from constants and `floor(x·100+0.5)` coordinates, with no
charting library, no font metrics, no `pow`, and their own bit-identical `log10` that
makes no libm call at all. That `log10` is the worked example of how to get a
transcendental to agree across the twins.

## Transcendentals — the actual parity boundary

This is where twin divergence comes from, so it has its own rules.

The JVM's `Math.exp` is correctly rounded on 99.74% of a 200,000-value corpus and
C/Rust/NumPy's on 99.43%; `Math.log` differs from libm's on **0.235%**, never by more
than 1 ulp. Both sides therefore keep their native fast path, and `exp`, `log` and
`randn`'s tail are contracted as **"agrees to ~40 bits"** rather than exactly.

- A 1-ulp difference is invisible at any normal print precision. It surfaces only where
  a printed column's true value is **identically zero** and the rounding noise is all
  that is left. The fix is a rendering whose digits are all zero carries no sign, not a
  tolerance.
- **Never branch on a residual.** A comparison or a rank selection on a quantity whose
  true value is near zero is a coin flip between the languages.
- When you need a transcendental that must agree **to the bit**, write it: Cody-Waite
  range reduction with fdlibm's split ln2 as bit patterns, a fixed Horner polynomial,
  and powers of two built from raw exponent bits. `MarketSim.expDet` / `exp_det` and
  `tanhP` / `tanh_p` are the pattern, and `PlotSvg.log10` / `uplot::svg::log10` is the
  same thing for a logarithm.
- A natural log of data in a reader or a statistic: `MarketSim.lnStrict` / `ln_strict`,
  fdlibm's log, equal to `StrictMath.log` to the bit. `lnDet` / `ln_det` is the
  simulation's and returns NaN at 0.
- A `log1p` the twins must agree on: `MarketSim.ln1pStrict` / `ln_1p_strict`, fdlibm's
  `log1p`, equal to `StrictMath.log1p` to the bit. `randn`'s tail does not use it yet: it
  stays on the platform call so published worlds' paths do not move.
- `exp`, `expm1`, `log`, `log1p` the twins must agree on, on a value or an array: `np.exp` and
  its siblings (`uni::fdlibm::{exp_strict, exp_m1_strict, ln_strict, ln_1p_strict}` /
  `StrictMath`), fdlibm to the bit, within an ulp of NumPy's. `expDet` / `exp_det` is a
  different algorithm (about 2 ulp) and stays the simulation's.
- `floor(x + 0.5)`, written out. Java's `round` and Rust's differ on negative halves,
  and `rint` is banker's rounding.

## Before you write numerical code

1. Is it in the table above? Use it.
2. Does it draw a random number? `NumPyRNG`, never the language's own.
3. Does it call a transcendental in something the twins must match? Check whether the
   result can reach a comparison, a rank or an identically-zero column. If it can, use
   a deterministic implementation.
4. Is it a table something consumes **positionally** — an RNG stream, a file's columns,
   an index? Its order needs a contract restated as a literal and checked by each
   twin's own test. A set-equality check on its names is not one.
5. Does it change output? Run both gates: `sbt --client test`, and `make lint && make
   test` in `rust/`. Never both at once — they kill each other's servers.

## Where this file lives

One copy, in the uni repo at `skills/uni-numerics/SKILL.md`, so it is reviewed and
versioned with the code it describes — `.claude/` is gitignored here, which is why it
does not live there. `~/.claude/skills/uni-numerics` is an NTFS symlink to this
directory, and that is what makes it visible to every session on this machine.

Do not make a second copy; edit this one. When the library gains a capability,
`rust/PARITY.md` gets the detail and this file gets the one-line pointer.
