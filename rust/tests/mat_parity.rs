//! Checks the `MatD` reduction family against the committed reference in
//! `test-data/mat-parity/`, produced by the Scala implementation.
//!
//! The Scala side (`uni.data.MatParitySuite`) checks itself against the same file, so
//! the pair pins both implementations to one association order without either test
//! needing the other language installed. A change that moves Rust's sums fails here; a
//! change that moves only Scala's fails there.
//!
//! # What this is really testing
//!
//! Not correctness of the sum — a naive fold passes that. What is pinned is the
//! floating-point ASSOCIATION ORDER. `sum` (and `mean`, `std`, `variance` on it) adds the
//! elements in memory order in NumPy's pairwise order; `sumSequential` is one running total;
//! `sumParallel` is `Mat.sumD`: 8 unrolled accumulators combined as
//! `((s0+s1)+(s2+s3))+((s4+s5)+(s6+s7))`, then `min(MaxSumChunks=16, n/4096)` chunks
//! whose partials are combined sequentially. `iter().sum()` lands on a different last
//! ulp and would fail here, which is the point: any byte-identical Scala/Rust demo pair
//! built on these reductions depends on it.
//!
//! Comparisons are therefore on raw bit patterns. A tolerance would wave through exactly
//! the drift this exists to catch.
//!
//! Inputs are not carried in the fixture; both sides rebuild them from `NumPyRng`, which
//! is already bit-identical across the port. `math.sin` was rejected as a generator
//! because the JVM and Rust may round it differently in the last ulp.
//!
//! # The 2-D half
//!
//! Rows keyed `<rows>x<cols>` pin the **view model** rather than the arithmetic. In
//! Scala `transpose`/`slice`/`broadcastTo` return zero-copy strided views, and the
//! layout decides which `sumParallel` ORDER runs — contiguous at offset 0 gets the
//! chunked, 8-way unrolled `sumD`, anything else the same tree over the strided row-major
//! sequence. So `m.sumParallel` and `m.T.sumParallel` are not required to agree, and on
//! this corpus they do not. A port that materialised every view into a contiguous copy
//! would pick the contiguous order where Scala picks the strided one, and only these rows
//! would notice.
//!
//! Regenerate the reference with `sbt "runMain uni.apps.MatParityGen"` — and only when
//! the values are meant to move.

#![allow(
    clippy::expect_used,
    clippy::panic,
    reason = "a missing or malformed fixture should abort the test loudly, not be handled"
)]

use std::fs;
use std::path::PathBuf;

use uni::NumPyRng;
use uni::udata::Big;
use uni::udata::MatB;
use uni::udata::MatBool;
use uni::udata::MatD;
use uni::udata::MatF;
use uni::udata::linalg::NormOrd;
use uni::udata::signal::ConvMode;
use uni::udata::signal::convolve;
use uni::udata::signal::correlate;
use uni::udata::signal::polyfit;
use uni::udata::signal::polyval;
use uni::uplot::BarOpts;
use uni::uplot::BoxPlotOpts;
use uni::uplot::Color;
use uni::uplot::Font;
use uni::uplot::HeatmapOpts;
use uni::uplot::HistOpts;
use uni::uplot::PairsOpts;
use uni::uplot::PlotOpts;
use uni::uplot::PlotStyle;
use uni::uplot::ScatterOpts;

/// A fixture row's first field: a 1-D prefix length, a 2-D `<rows>x<cols>`, or an
/// `adv/<name>/<orientation>` ordering case.
enum Shape {
    Column(usize),
    Matrix(usize, usize),
    Adversarial(String, String),
}

/// The adversarial arrays, which must match `MatParityGen.adversarial` element for
/// element. These carry the values the random corpus cannot produce — NaN, signed zeros,
/// infinities — which is where `<`/`>` and Scala's `Ordering[Double]` part company.
fn adversarial_array(name: &str) -> Vec<f64> {
    let neg_nan = f64::from_bits(0xfff8_0000_0000_0000);
    match name {
        "nanmid" => vec![1.0, f64::NAN, -1.0, 2.0],
        "nanfirst" => vec![f64::NAN, 1.0, -1.0],
        "nanonly" => vec![f64::NAN, f64::NAN],
        "negnan" => vec![neg_nan, 1.0, -1.0],
        "zeros" => vec![0.0, -0.0],
        "zerosrev" => vec![-0.0, 0.0],
        "zerosmix" => vec![1.0, -0.0, 0.0, -1.0],
        "infs" => vec![f64::INFINITY, f64::NEG_INFINITY, 0.0],
        "infnan" => vec![f64::INFINITY, f64::NAN, f64::NEG_INFINITY],
        "ties" => vec![3.0, 1.0, 1.0, 3.0],
        other => panic!("unknown adversarial array {other}"),
    }
}

/// The three orientations, matching `MatParityGen.advShapes`. `colT` is a transposed
/// *view*, so the strided read path meets the same values.
fn adv_matrix(orient: &str, arr: Vec<f64>) -> MatD {
    let n = arr.len();
    match orient {
        "col" => MatD::create(arr, n, 1),
        "row" => MatD::create(arr, 1, n),
        "colT" => MatD::create(arr, n, 1).T(),
        other => panic!("unknown orientation {other}"),
    }
}

/// Bits with every NaN collapsed to one pattern — `MatParityGen.canon`.
///
/// IEEE does not specify which NaN payload an arithmetic operation propagates, so a raw
/// bit comparison of a sum over NaN would pin a platform's choice rather than the
/// language's semantics. This is also exactly what `Double.doubleToLongBits` does, which
/// is the comparison under test.
fn canon(d: f64) -> u64 {
    if d.is_nan() {
        0x7ff8_0000_0000_0000
    } else {
        d.to_bits()
    }
}

fn fnv_canon(xs: &[f64]) -> u64 {
    fnv_words(xs.iter().map(|&x| canon(x)))
}

/// The ordering cases. Every one of these was passing while `min`/`max` compared with
/// `<`/`>`, because the random corpus contains no NaN and no signed zero.
fn case_word_adv(m: &MatD, label: &str) -> u64 {
    let cols = m.cols() as u64;
    match label {
        "sum" => canon(m.sum()),
        "min" => canon(m.min()),
        "max" => canon(m.max()),
        "argmin" => {
            let (r, c) = m.argmin();
            r as u64 * cols + c as u64
        }
        "argmax" => {
            let (r, c) = m.argmax();
            r as u64 * cols + c as u64
        }
        "cmax0fnv" => fnv_canon(&m.cummax(0).toArray()),
        "cmax1fnv" => fnv_canon(&m.cummax(1).toArray()),
        "cmin0fnv" => fnv_canon(&m.cummin(0).toArray()),
        "cmin1fnv" => fnv_canon(&m.cummin(1).toArray()),
        "min0fnv" => fnv_canon(&m.minAxis(0).toArray()),
        "max1fnv" => fnv_canon(&m.maxAxis(1).toArray()),
        other => case_word_mask(m, other),
    }
}

/// A mask as an FNV digest, true as 1 — `MatParityGen.fnvMask`.
fn fnv_mask(mask: &MatBool) -> u64 {
    fnv_words(mask.toArray().into_iter().map(u64::from))
}

/// The mask family, over the same adversarial arrays as the ordering cases above.
///
/// These pin the OPPOSITE rule: the ordering cases use `java_double_compare`, where NaN
/// outranks every number and `-0.0 < 0.0`; masks are IEEE, so every comparison involving
/// NaN is false and `-0.0 == 0.0`. Routing masks through the ordering comparator passes
/// every row above and fails every row here.
fn case_word_mask(m: &MatD, label: &str) -> u64 {
    let pos = m.gt(0.0);
    let finite = m.isfinite();
    match label {
        "mask.gt0" => fnv_mask(&pos),
        "mask.lt0" => fnv_mask(&m.lt(0.0)),
        "mask.gte0" => fnv_mask(&m.gte(0.0)),
        "mask.lte0" => fnv_mask(&m.lte(0.0)),
        "mask.eq0" => fnv_mask(&m.eqTo(0.0)),
        "mask.ne0" => fnv_mask(&m.neTo(0.0)),
        "mask.eqnan" => fnv_mask(&m.eqTo(f64::NAN)),
        "mask.nenan" => fnv_mask(&m.neTo(f64::NAN)),
        "mask.gtinf" => fnv_mask(&m.gt(f64::INFINITY)),
        "mask.gteinf" => fnv_mask(&m.gte(f64::INFINITY)),
        "mask.ltninf" => fnv_mask(&m.lt(f64::NEG_INFINITY)),
        "mask.isnan" => fnv_mask(&m.isnan()),
        "mask.isinf" => fnv_mask(&m.isinf()),
        "mask.isfinite" => fnv_mask(&finite),
        "mask.and" => fnv_mask(&(&pos & &finite)),
        "mask.or" => fnv_mask(&(&pos | &finite)),
        "mask.not" => fnv_mask(&!&pos),
        "mask.all" => u64::from(pos.all()),
        "mask.any" => u64::from(pos.any()),
        "mask.all0" => fnv_mask(&pos.allAxis(0)),
        "mask.any0" => fnv_mask(&pos.anyAxis(0)),
        "mask.all1" => fnv_mask(&pos.allAxis(1)),
        "mask.any1" => fnv_mask(&pos.anyAxis(1)),
        "mask.selfnv" => fnv_canon(&m.applyMask(&pos).toArray()),
        "mask.selshape" => {
            let sel = m.applyMask(&pos);
            sel.rows() as u64 * 1000 + sel.cols() as u64
        }
        "mask.wherefnv" => fnv_canon(&pos.whereMat(m, &(m * -1.0)).toArray()),
        "mask.wheresfnv" => fnv_canon(&pos.whereScalar(1.0, -1.0).toArray()),
        other => panic!("unknown adversarial case {other} in fixture"),
    }
}

/// Must match `MatParityGen.Seed`.
const SEED: u64 = 20_260_814;

fn fixture() -> String {
    let path: PathBuf = std::path::Path::new(env!("CARGO_MANIFEST_DIR"))
        .join("../test-data/mat-parity/scala-reference.txt");
    fs::read_to_string(&path).unwrap_or_else(|e| panic!("cannot read {}: {e}", path.display()))
}

/// The shared corpus — must match `MatParityGen.corpus` exactly, including the
/// alternating magnitudes, which are what make association order observable.
fn corpus(n: usize) -> Vec<f64> {
    let mut rng = NumPyRng::new(SEED);
    (0..n)
        .map(|i| {
            if i % 2 == 0 {
                rng.uniform(-1e6, 1e6)
            } else {
                rng.uniform(-1e-6, 1e-6)
            }
        })
        .collect()
}

/// The second corpus — must match `MatParityGen.corpusExp`. Kept in a range where `exp`
/// does not overflow, mirroring where marketSim actually applies it.
fn corpus_exp(n: usize) -> Vec<f64> {
    let mut rng = NumPyRng::new(SEED + 1);
    (0..n).map(|_| rng.uniform(-5.0, 0.5)).collect()
}

/// FNV-1a over 64-bit words — must match `MatParityGen.fnv`.
const FNV_OFFSET: u64 = 0xcbf2_9ce4_8422_2325;
const FNV_PRIME: u64 = 0x100_0000_01b3;

fn fnv(xs: &[f64]) -> u64 {
    fnv_words(xs.iter().map(|x| x.to_bits()))
}

fn fnv_words(ws: impl Iterator<Item = u64>) -> u64 {
    let mut digest = FNV_OFFSET;
    for w in ws {
        digest = (digest ^ w).wrapping_mul(FNV_PRIME);
    }
    digest
}

/// Must match `MatParityGen.QuantumScale`: 2^40.
const QUANTUM_SCALE: f64 = 1099511627776.0;

/// Snaps to a 2^-40 grid — must match `MatParityGen.quantize`.
///
/// `exp` is the one operation in this fixture that is NOT bit-identical across the port.
/// Measured: Java's `Math.exp` and Rust's `f64::exp` differ on 0.561% of 200,000 values,
/// never by more than 1 ulp, and exact agreement is unavailable (see the note in
/// `MatParityGen.quantize`). `floor(x * scale + 0.5)`, not `round`/`rint`, because the
/// languages disagree on exact halves and this form does not.
#[expect(
    clippy::cast_possible_truncation,
    reason = "mirroring the Scala fixture's .toLong on an already-floored value"
)]
fn quantize(d: f64) -> u64 {
    (d * QUANTUM_SCALE + 0.5).floor() as i64 as u64
}

/// The 2^-32 grid the `MatMathOps` rows use — `MatParityGen.quantize32`. Coarser than
/// `exp`'s because those outputs reach |x| ≈ 74, where 2^-40 is only ~64 ulps wide.
#[expect(
    clippy::cast_possible_truncation,
    reason = "mirroring the Scala fixture's .toLong on an already-floored value"
)]
fn quantize32(d: f64) -> u64 {
    (d * 4_294_967_296.0 + 0.5).floor() as i64 as u64
}

/// 2^-24, for `softmax`/`logSoftmax` — `MatParityGen.quantize24`.
#[expect(
    clippy::cast_possible_truncation,
    reason = "mirroring the Scala fixture's .toLong on an already-floored value"
)]
fn quantize24(d: f64) -> u64 {
    (d * 16_777_216.0 + 0.5).floor() as i64 as u64
}

/// 2^-20, for the LAPACK-backed decompositions — `MatParityGen.quantize20`.
#[expect(
    clippy::cast_possible_truncation,
    reason = "mirroring the Scala fixture's .toLong on an already-floored value"
)]
fn quantize20(d: f64) -> u64 {
    (d * 1_048_576.0 + 0.5).floor() as i64 as u64
}

/// `me·meᵀ + rows·I` — the SPD matrix the cholesky and symmetric-eig rows use.
fn spd(me: &MatD) -> MatD {
    let rows = me.rows();
    let mut eye = vec![0.0; rows * rows];
    for i in 0..rows {
        eye[i * rows + i] = 1.0;
    }
    #[expect(clippy::cast_precision_loss, reason = "a matrix dimension")]
    let scaled = &MatD::create(eye, rows, rows) * rows as f64;
    &me.matmulPure(&me.T()) + &scaled
}

/// The linear-algebra rows — `MatParityGen.linalgCases`, on the bounded corpus. The
/// pure-loop methods go in as raw bits; `svd`/`lstsq`/`pinv`/`cholesky`, which Scala
/// takes from LAPACK and this crate computes itself, on the 2^-20 grid.
fn case_word_linalg(me: &MatD, label: &str) -> u64 {
    let (rows, cols) = me.shape();
    let q20 = |xs: Vec<f64>| fnv_words(xs.into_iter().map(quantize20));
    let ri = |n: usize| i64::try_from(n).expect("shape fits i64");
    match label {
        "la.diag" => fnv(&me.diagonal()),
        "la.trace" => me.trace().to_bits(),
        "la.nfro" => me.normOrd(NormOrd::Fro).to_bits(),
        "la.ninf" => me.normOrd(NormOrd::Inf).to_bits(),
        "la.n1" => me.normOrd(NormOrd::One).to_bits(),
        "la.qrq" => fnv(&me.qrDecomposition().0.toArray()),
        "la.qrr" => fnv(&me.qrDecomposition().1.toArray()),
        "la.outer" => fnv(&me
            .slice(0..1, 0..ri(cols))
            .outer(&me.slice(0..ri(rows), 0..1))
            .toArray()),
        "la.kron" => fnv(&me
            .kron(&me.slice(0..ri(rows.min(2)), 0..ri(cols.min(2))))
            .toArray()),
        "la.tril1" => fnv(&me.tril(1).toArray()),
        "la.triun1" => fnv(&me.triu(-1).toArray()),
        "la.fillna" => {
            let nan_mat = MatD::create(vec![f64::NAN; rows * cols], rows, cols);
            fnv(&me.lt(-1.0).whereMat(&nan_mat, me).fillna(7.0).toArray())
        }
        "la.cov" => fnv(&me.cov().toArray()),
        "la.corr" => fnv(&me.corrcoef().toArray()),
        "la.cross" => fnv(&me.slice(0..1, 0..3).cross(&me.slice(0..3, 0..1)).toArray()),
        "la.inv" => fnv(&me
            .inverse()
            .expect("fixture matrix is invertible")
            .toArray()),
        "la.solve" => fnv(&me
            .solve(&me.T())
            .expect("fixture matrix is invertible")
            .toArray()),
        "la.det" => me
            .determinant()
            .expect("fixture matrix is invertible")
            .to_bits(),
        "la.svq" => q20(me.svd().1),
        "la.lstsqq" => q20(me.lstsq(&me.abs().sumAxis(1)).0.toArray()),
        "la.resq" => q20(me.lstsq(&me.abs().sumAxis(1)).1.toArray()),
        "la.rank" => me.lstsq(&me.abs().sumAxis(1)).2 as u64,
        "la.rank2" => me.matrixRank(None) as u64,
        "la.pinvq" => q20(me.pinv(None).toArray()),
        "la.cholq" => q20(spd(me).cholesky().expect("SPD by construction").toArray()),
        "la.symeigq" => {
            let s = spd(me);
            let mut ev = (&s / s.trace()).eigenvalues();
            ev.sort_by(f64::total_cmp);
            q20(ev)
        }
        "la.eigq" | "la.eigiq" => {
            let (wr, wi, _) = me.eig();
            let mut order: Vec<usize> = (0..wr.len()).collect();
            order.sort_by(|&a, &b| wr[a].total_cmp(&wr[b]).then(wi[a].total_cmp(&wi[b])));
            let src = if label == "la.eigq" { &wr } else { &wi };
            q20(order.iter().map(|&i| src[i]).collect())
        }
        other => panic!("unknown linalg case {other}"),
    }
}

/// The utility rows — `MatParityGen.utilCases`, on the main corpus; raw bits throughout.
fn case_word_util(m: &MatD, label: &str) -> u64 {
    let (rows, cols) = m.shape();
    match label {
        "ut.maxneg" => fnv(&m.maximum(&-m).toArray()),
        "ut.minneg" => fnv(&m.minimum(&-m).toArray()),
        "ut.maxs" => fnv(&m.maximumScalar(0.0).toArray()),
        "ut.mins" => fnv(&m.minimumScalar(1e-6).toArray()),
        "ut.sign" => fnv(&m.sign().toArray()),
        "ut.round2" => fnv(&m.round(2).toArray()),
        "ut.roundn3" => fnv(&m.round(-3).toArray()),
        "ut.nan2num" => {
            let nan_mat = MatD::create(vec![f64::NAN; rows * cols], rows, cols);
            fnv(&m
                .lt(0.0)
                .whereMat(&nan_mat, m)
                .nanToNum(-1.0, 0.0, 0.0)
                .toArray())
        }
        "ut.tile" => fnv(&m.tile(2, 3).toArray()),
        "ut.rep1" => fnv(&m.repeatAxis(2, 1).toArray()),
        "ut.rep0" => fnv(&m.repeatAxis(3, 0).toArray()),
        "ut.repflat" => fnv(&m.repeat(2).toArray()),
        "ut.addrow" => fnv(&m.addToEachRow(&m.meanAxis(0)).toArray()),
        "ut.divcol" => fnv(&m.divEachCol(&(&m.abs().sumAxis(1) + 1.0)).toArray()),
        "ut.maprows" => fnv(&m.mapRows(|r| r - r.mean()).toArray()),
        "ut.mapcols" => fnv(&m.mapCols(|c| c * 2.0).toArray()),
        "ut.scale" => fnv(&m.scale(true, true).toArray()),
        "ut.scalenc" => fnv(&m.scale(false, true).toArray()),
        "ut.hsplit" => fnv(&m.hsplit(&[1])[1].toArray()),
        other => panic!("unknown util case {other}"),
    }
}

/// Exact non-negative integers carried as f64 (indices, counts) → the u64 words the
/// Scala side hashes (`fnvWords(a.map(_.toLong))`).
fn ints(xs: &[f64]) -> u64 {
    #[expect(
        clippy::cast_possible_truncation,
        clippy::cast_sign_loss,
        reason = "exact small integers"
    )]
    fnv_words(xs.iter().map(|&x| x as u64))
}

/// The pandas rows — `MatParityGen.pandasCases`, on the main corpus; raw bits and
/// integer values.
fn case_word_pandas(m: &MatD, label: &str) -> u64 {
    let counts = |v: &[usize]| fnv_words(v.iter().map(|&c| c as u64));
    match label {
        "pd.sort" => fnv(&m.sort(None).toArray()),
        "pd.sort0" => fnv(&m.sort(Some(0)).toArray()),
        "pd.sort1" => fnv(&m.sort(Some(1)).toArray()),
        "pd.argsort" => ints(&m.argsort(None).toArray()),
        "pd.argsort0" => ints(&m.argsort(Some(0)).toArray()),
        "pd.argsort1" => ints(&m.argsort(Some(1)).toArray()),
        "pd.nlarge" => fnv(&m.nlargest(5).toArray()),
        "pd.nsmall" => fnv(&m.nsmallest(5).toArray()),
        "pd.between" => fnv_mask(&m.between(-1e5, 1e5)),
        "pd.uniqv" => fnv(&m.unique().0),
        "pd.uniqc" => counts(&m.unique().1),
        "pd.nuniq" => m.nunique() as u64,
        "pd.vcounts" => fnv_words(
            m.valueCounts()
                .into_iter()
                .flat_map(|(v, c)| [v.to_bits(), c as u64]),
        ),
        "pd.idxmin0" => ints(&m.idxmin(0).toArray()),
        "pd.idxmax1" => ints(&m.idxmax(1).toArray()),
        "pd.shift0" => fnv(&m.shift(1, f64::NAN, 0).toArray()),
        "pd.shift1" => fnv(&m.shift(-2, 0.0, 1).toArray()),
        "pd.pct0" => fnv(&m.pct_change(0).toArray()),
        "pd.pct1" => fnv(&m.pct_change(1).toArray()),
        "pd.pctile" => m.percentile(37.5).to_bits(),
        "pd.median" => m.median().to_bits(),
        "pd.pctile1" => fnv(&m.percentileAxis(90.0, 1).toArray()),
        "pd.median0" => fnv(&m.medianAxis(0).toArray()),
        "pd.describe" => fnv(&m.describe().1.toArray()),
        "pd.rmean" => fnv(&m.rolling(3).mean().toArray()),
        "pd.rsum" => fnv(&m.rolling(3).sum().toArray()),
        "pd.rmin" => fnv(&m.rolling(3).min().toArray()),
        "pd.rmax" => fnv(&m.rolling(3).max().toArray()),
        "pd.rstd" => fnv(&m.rolling(3).std().toArray()),
        "pd.histc" => counts(&m.histogram(7, None).0),
        "pd.histe" => fnv(&m.histogram(7, None).1),
        "pd.histec" => counts(&m.histogramEdges(&[-1e6, -1.0, 0.0, 1.0, 1e6]).0),
        "pd.diff" => fnv(&m.diff().toArray()),
        "pd.diff0" => fnv(&m.diffAxis(0).toArray()),
        "pd.diff1" => fnv(&m.diffAxis(1).toArray()),
        other => panic!("unknown pandas case {other}"),
    }
}

/// The signal rows — `MatParityGen.signalCases`, on the bounded corpus.
fn case_word_signal(me: &MatD, label: &str) -> u64 {
    let (rows, cols) = me.shape();
    let ri = |n: usize| i64::try_from(n).expect("shape fits i64");
    let a = me.slice(0..1, 0..ri(cols));
    let b = me.slice(0..ri(rows), 0..1);
    match label {
        "sg.polyval" => fnv(&polyval(&a, &b).toArray()),
        "sg.convf" => fnv(&convolve(&a, &b, ConvMode::Full).toArray()),
        "sg.convs" => fnv(&convolve(&a, &b, ConvMode::Same).toArray()),
        "sg.convv" => fnv(&convolve(&a, &b, ConvMode::Valid).toArray()),
        "sg.corrf" => fnv(&correlate(&a, &b, ConvMode::Full).toArray()),
        "sg.corrs" => fnv(&correlate(&a, &b, ConvMode::Same).toArray()),
        "sg.corrv" => fnv(&correlate(&a, &b, ConvMode::Valid).toArray()),
        "sg.polyfitq" => {
            let last = me.slice(ri(rows - 1)..ri(rows), 0..ri(cols));
            fnv_words(polyfit(&a, &last, 2).toArray().into_iter().map(quantize20))
        }
        other => panic!("unknown signal case {other}"),
    }
}

/// FNV over a string's UTF-8 bytes — `MatParityGen.fnvStr`.
fn fnv_str(s: &str) -> u64 {
    fnv_words(s.bytes().map(u64::from))
}

/// The `Mat[Big]` rows — `MatParityGen.bigCases`: the bounded corpus through
/// `Big::from_f64` (Java's `Double.toString` digits), a NaN-injected variant, results
/// digested as `BigDecimal.toString` text.
fn case_word_big(me: &MatD, label: &str) -> u64 {
    let (rows, cols) = me.shape();
    let mb = MatB::fromMatD(me);
    let mbn = MatB::create(
        me.flatten()
            .into_iter()
            .map(|d| {
                if d < -4.0 {
                    Big::nan()
                } else {
                    Big::from_f64(d)
                }
            })
            .collect(),
        rows,
        cols,
    );
    let txt = |m: &MatB| {
        fnv_str(
            &m.flatten()
                .iter()
                .map(Big::toString)
                .collect::<Vec<_>>()
                .join(","),
        )
    };
    let one = |b: &Big| fnv_str(&b.toString());
    let ri = |n: usize| i64::try_from(n).expect("shape fits i64");
    let row0 = mb.slice(0..1, 0..ri(cols));
    let flat_idx = |(r, c): (usize, usize)| (r * cols + c) as u64;
    match label {
        "bm.sum" => one(&mb.sum()),
        "bm.mean" => one(&mb.mean()),
        "bm.std" => one(&mb.std()),
        "bm.var" => one(&mb.variance()),
        "bm.min" => one(&mb.min()),
        "bm.max" => one(&mb.max()),
        "bm.argmin" => flat_idx(mb.argmin()),
        "bm.argmax" => flat_idx(mb.argmax()),
        "bm.sum0" => txt(&mb.sumAxis(0)),
        "bm.mean1" => txt(&mb.meanAxis(1)),
        "bm.std0" => txt(&mb.stdAxis(0)),
        "bm.min0" => txt(&mb.minAxis(0)),
        "bm.max1" => txt(&mb.maxAxis(1)),
        "bm.cumsum" => txt(&mb.cumsum()),
        "bm.cumsum1" => txt(&mb.cumsumAxis(1)),
        "bm.addrow" => txt(&mb.add(&row0)),
        "bm.subs" => txt(&mb.subScalar(&Big::parse("0.5"))),
        "bm.mul" => txt(&mb.mul(&mb)),
        "bm.div" => txt(&mb.div(&mb.addScalar(&Big::from_i64(10)))),
        "bm.neg" => txt(&mb.neg()),
        "bm.abs" => txt(&mb.abs()),
        "bm.pow2" => txt(&mb.power(2)),
        "bm.sqrt" => txt(&mb.abs().sqrt()),
        "bm.mm" => txt(&mb.matmul(&mb.T())),
        "bm.gt" => fnv_mask(&mb.gt(&Big::from_i64(-1))),
        "bm.lte" => fnv_mask(&mbn.lte(&Big::zero())),
        "bm.eqnan" => fnv_mask(&mbn.eqTo(&Big::nan())),
        "bm.hasnan" => fnv_mask(&mbn.hasNaN()),
        "bm.nsum" => one(&mbn.sum()),
        "bm.nmin" => one(&mbn.min()),
        "bm.nmax" => one(&mbn.max()),
        "bm.nargmax" => flat_idx(mbn.argmax()),
        "bm.nsort" => txt(&mbn.sort()),
        "bm.nmm" => txt(&mbn.matmul(&mbn.T())),
        "bm.sort" => txt(&mb.sort()),
        "bm.argsort" => ints(&mb.argsort().toArray()),
        "bm.trace" => one(&mb.trace()),
        "bm.diag" => txt(&MatB::row(&mb.diagonal())),
        "bm.tod" => fnv(&mb.toMatD().toArray()),
        "bm.ntod" => fnv_canon(&mbn.toMatD().toArray()),
        "bm.csv" => fnv_str(mbn.csvText(",", "N/A").trim_end_matches('\n')),
        "bm.inv" => txt(&mb.inverse().expect("fixture matrix is invertible")),
        "bm.det" => one(&mb.determinant().expect("fixture matrix is invertible")),
        "bm.solve" => txt(&mb.solve(&mb.T()).expect("fixture matrix is invertible")),
        other => panic!("unknown Mat[Big] case {other}"),
    }
}

/// `Float.floatToIntBits` (all NaNs one pattern) — `MatParityGen.fbits`.
fn fbits(f: f32) -> u64 {
    if f.is_nan() {
        0x7fc0_0000
    } else {
        u64::from(f.to_bits())
    }
}
fn fnv_f(xs: &[f32]) -> u64 {
    fnv_words(xs.iter().map(|&f| fbits(f)))
}

/// The `uni.plot` rows — `MatParityGen.plotCases`: each chart's SVG text, digested as
/// UTF-8. `UNI_PLOT_DUMP=<dir>` writes every SVG for a diff against the Scala side's
/// `-Duni.plot.dump`.
#[expect(
    clippy::too_many_lines,
    reason = "one match arm per fixture row, each spelling the Scala call in full"
)]
fn case_word_plot(m: &MatD, me: &MatD, label: &str) -> u64 {
    let cols = me.cols();
    let yc = if cols > 1 { 1 } else { 0 };
    let ri = |n: usize| i64::try_from(n).expect("shape fits i64");
    let strs = |xs: &[&str]| xs.iter().map(|s| (*s).to_owned()).collect::<Vec<String>>();
    let grouped = {
        let mut w = me.copy().intoMut();
        for i in 0..me.rows() {
            w.updateAt(i, cols - 1, me.at(i, cols - 1).floor());
        }
        w.freeze()
    };
    let dark = PlotStyle {
        width: 640,
        height: 400,
        background: Some(Color::BLACK),
        plotBackground: Some(Color::rgb(30, 30, 30)),
        foreground: Some(Color::WHITE),
        seriesColors: vec![Color::RED, Color::rgb(0, 200, 0)],
        xLabel: "row".to_owned(),
        yLabel: "value".to_owned(),
        ..PlotStyle::default()
    };
    let logs = PlotStyle {
        width: 700,
        height: 450,
        xLog: true,
        yLog: true,
        xLabel: "log x".to_owned(),
        yLabel: "log y".to_owned(),
        ..PlotStyle::default()
    };
    let few = me.slice(0..ri(me.rows()), 0..ri(cols.min(5)));
    let svg = match label {
        "pl.plot" => me.plotSvg(&PlotOpts {
            title: "plot".to_owned(),
            labels: strs(&["a", "b"]),
            ..PlotOpts::default()
        }),
        "pl.plotdark" => me.plotSvg(&PlotOpts {
            style: dark,
            ..PlotOpts::default()
        }),
        "pl.plotlog" => me.abs().plotSvg(&PlotOpts {
            title: "log-log".to_owned(),
            style: logs,
            ..PlotOpts::default()
        }),
        "pl.plotbig" => m.plotSvg(&PlotOpts {
            title: "mixed magnitudes".to_owned(),
            ..PlotOpts::default()
        }),
        "pl.scatter" => me.scatterSvg(&ScatterOpts {
            xCol: 0,
            yCol: yc,
            title: "scatter".to_owned(),
            ..ScatterOpts::default()
        }),
        "pl.scatterg" => grouped.scatterSvg(&ScatterOpts {
            xCol: 0,
            yCol: yc,
            groupCol: ri(cols - 1),
            title: "grouped".to_owned(),
            style: PlotStyle {
                width: 600,
                height: 600,
                xLabel: "x".to_owned(),
                yLabel: "y".to_owned(),
                ..PlotStyle::default()
            },
            ..ScatterOpts::default()
        }),
        "pl.hist" => me.histSvg(&HistOpts {
            bins: 7,
            title: "hist".to_owned(),
            ..HistOpts::default()
        }),
        "pl.histbig" => m.histSvg(&HistOpts {
            bins: 5,
            ..HistOpts::default()
        }),
        "pl.bar" => me.barSvg(&BarOpts {
            col: 0,
            labelCol: if cols > 1 { 1 } else { -1 },
            title: "bar".to_owned(),
            ..BarOpts::default()
        }),
        "pl.heatmap" => me.heatmapSvg(&HeatmapOpts {
            title: "heat".to_owned(),
            rowLabels: strs(&["r0", "r1"]),
            colLabels: strs(&["c0"]),
            ..HeatmapOpts::default()
        }),
        "pl.heatstops" => me.heatmapSvg(&HeatmapOpts {
            style: PlotStyle {
                width: 500,
                height: 400,
                seriesColors: vec![Color::rgb(8, 48, 107), Color::rgb(247, 251, 255)],
                ..PlotStyle::default()
            },
            ..HeatmapOpts::default()
        }),
        "pl.box" => me.boxPlotSvg(&BoxPlotOpts {
            title: "box".to_owned(),
            labels: strs(&["a"]),
            ..BoxPlotOpts::default()
        }),
        "pl.pairs" => few.pairsSvg(&PairsOpts {
            labels: strs(&["a", "b", "c"]),
            bins: 6,
            dotSize: 2,
            scatterAlpha: 120,
            style: PlotStyle::sized(900, 900),
            ..PairsOpts::default()
        }),
        "pl.pairsflat" => few.pairsSvg(&PairsOpts {
            bins: 4,
            dotSize: 4,
            color: Color::rgb(200, 30, 30),
            scatterAlpha: 255,
            labelStyle: Font::ITALIC,
            style: PlotStyle::sized(640, 480),
            ..PairsOpts::default()
        }),
        other => panic!("unknown uni.plot case {other}"),
    };
    if let Some(dir) = std::env::var_os("UNI_PLOT_DUMP") {
        let dir = PathBuf::from(dir);
        fs::create_dir_all(&dir).expect("dump dir");
        fs::write(
            dir.join(format!("{}x{}_{label}.svg", me.rows(), me.cols())),
            &svg,
        )
        .expect("dump write");
    }
    fnv_str(&svg)
}

/// The `Mat[Float]` rows — `MatParityGen.floatCases`.
fn case_word_float(me: &MatD, label: &str) -> u64 {
    let (rows, cols) = me.shape();
    let mf = MatF::fromMatD(me);
    #[expect(
        clippy::cast_possible_truncation,
        reason = "the narrowing is the fixture's"
    )]
    let mfn = MatF::create(
        me.flatten()
            .into_iter()
            .map(|d| if d < -4.0 { f32::NAN } else { d as f32 })
            .collect(),
        rows,
        cols,
    );
    let fx = |m: &MatF| fnv_f(&m.toArray());
    let ri = |n: usize| i64::try_from(n).expect("shape fits i64");
    let row0 = mf.slice(0..1, 0..ri(cols));
    let flat_idx = |(r, c): (usize, usize)| (r * cols + c) as u64;
    match label {
        "mf.sum" => fbits(mf.sum()),
        "mf.mean" => fbits(mf.mean()),
        "mf.std" => fbits(mf.std()),
        "mf.var" => fbits(mf.variance()),
        "mf.min" => fbits(mf.min()),
        "mf.max" => fbits(mf.max()),
        "mf.argmin" => flat_idx(mf.argmin()),
        "mf.argmax" => flat_idx(mf.argmax()),
        "mf.sum0" => fx(&mf.sumAxis(0)),
        "mf.mean1" => fx(&mf.meanAxis(1)),
        "mf.std0" => fx(&mf.stdAxis(0)),
        "mf.min0" => fx(&mf.minAxis(0)),
        "mf.max1" => fx(&mf.maxAxis(1)),
        "mf.cumsum" => fx(&mf.cumsum()),
        "mf.cumsum1" => fx(&mf.cumsumAxis(1)),
        "mf.addrow" => fx(&mf.add(&row0)),
        "mf.subs" => fx(&mf.subScalar(0.5)),
        "mf.mul" => fx(&mf.mul(&mf)),
        "mf.div" => fx(&mf.div(&mf.addScalar(10.0))),
        "mf.neg" => fx(&mf.neg()),
        "mf.abs" => fx(&mf.abs()),
        "mf.pow2" => fx(&mf.power(2)),
        "mf.sqrt" => fx(&mf.abs().sqrt()),
        "mf.mm" => fx(&mf.matmul(&mf.T())),
        "mf.gt" => fnv_mask(&mf.gt(-1.0)),
        "mf.lte" => fnv_mask(&mfn.lte(0.0)),
        "mf.eqz" => fnv_mask(&mfn.eqTo(0.0)),
        "mf.isnan" => fnv_mask(&mfn.isnan()),
        "mf.nsum" => fbits(mfn.sum()),
        "mf.nmin" => fbits(mfn.min()),
        "mf.nmax" => fbits(mfn.max()),
        "mf.nargmax" => flat_idx(mfn.argmax()),
        "mf.nsort" => fx(&mfn.sort()),
        "mf.nmm" => fx(&mfn.matmul(&mfn.T())),
        "mf.sort" => fx(&mf.sort()),
        "mf.argsort" => ints(&mf.argsort().toArray()),
        "mf.trace" => fbits(mf.trace()),
        "mf.diag" => fnv_f(&mf.diagonal()),
        "mf.tod" => fnv(&mf.toMatD().toArray()),
        "mf.norm" => fbits(row0.norm()),
        "mf.inv" => fx(&mf.inverse().expect("fixture matrix is invertible")),
        "mf.det" => fbits(mf.determinant().expect("fixture matrix is invertible")),
        "mf.solve" => fx(&mf.solve(&mf.T()).expect("fixture matrix is invertible")),
        other => panic!("unknown Mat[Float] case {other}"),
    }
}

/// Dispatch for a `<rows>x<cols>` row: `math.*` and `la.*` compute on the bounded corpus
/// `me`, everything else on `m`.
fn case_word_matrix(m: &MatD, me: &MatD, label: &str) -> u64 {
    if label.starts_with("math.") {
        case_word_math(me, label)
    } else if label.starts_with("la.") {
        case_word_linalg(me, label)
    } else if label.starts_with("ut.") {
        case_word_util(m, label)
    } else if label.starts_with("pd.") {
        case_word_pandas(m, label)
    } else if label.starts_with("sg.") {
        case_word_signal(me, label)
    } else if label.starts_with("bm.") {
        case_word_big(me, label)
    } else if label.starts_with("mf.") {
        case_word_float(me, label)
    } else if label.starts_with("pl.") {
        case_word_plot(m, me, label)
    } else {
        case_word_2d(m, label)
    }
}

/// Every recorded case, as the raw 64-bit word the fixture carries. Reductions go in as
/// their IEEE bits; the `*fnv` cases are already digests.
fn case_word(m: &MatD, me: &MatD, label: &str) -> u64 {
    match label {
        "sum" => m.sum().to_bits(),
        "parsum" => m.sumParallel().to_bits(),
        "seqsum" => m.sumSequential().to_bits(),
        "mean" => m.mean().to_bits(),
        "abssum" => m.abs().sum().to_bits(),
        "sqsum" => m.power(2).sum().to_bits(),
        "sqmean" => m.power(2).mean().to_bits(),
        "cumlast" => {
            if m.isEmpty() {
                0.0f64.to_bits()
            } else {
                m.cumsum()
                    .toArray()
                    .last()
                    .copied()
                    .unwrap_or(0.0)
                    .to_bits()
            }
        }
        // The exp-corpus cases. Scala records 0 for all of them when the prefix is
        // empty, since min/max are undefined there.
        //
        // `expq` is digested over QUANTIZED values — the only case here not compared
        // bit-for-bit, because the two libms genuinely disagree by up to 1 ulp.
        "expq" => {
            if me.isEmpty() {
                0
            } else {
                fnv_words(me.exp().toArray().into_iter().map(quantize))
            }
        }
        "min" => {
            if me.isEmpty() {
                0
            } else {
                me.min().to_bits()
            }
        }
        "max" => {
            if me.isEmpty() {
                0
            } else {
                me.max().to_bits()
            }
        }
        "cummaxfnv" => {
            if me.isEmpty() {
                0
            } else {
                fnv(&me.cummax(0).toArray())
            }
        }
        other => panic!("unknown case {other} in fixture — port it or regenerate"),
    }
}

/// The 2-D cases. Each pins something the LAYOUT decides rather than the arithmetic:
/// `t*` run on a transposed view (summed in a different order), `slice*` on a slice
/// whose materialisation depends on the parent's aspect ratio, and `bcast*` on the 1×N
/// and N×1 broadcast shapes.
///
/// `std0fnv` and `tstd1fnv` reduce the SAME lanes by the same formula and are expected
/// to differ above a lane length of 8: Scala's `std(axis)` takes each lane's mean by a
/// plain fold when contiguous and via `sumD` when not.
/// The `MatMathOps` family on the bounded-corpus matrix — `MatParityGen.mathCases`. Exact
/// functions as raw-bit digests; transcendental ones on the 2^-32 grid, since HotSpot's
/// intrinsics and this platform's libm are each within an ulp and need not agree.
fn case_word_math(me: &MatD, label: &str) -> u64 {
    let q = |m: MatD| fnv_words(m.toArray().into_iter().map(quantize32));
    let q24 = |m: MatD| fnv_words(m.toArray().into_iter().map(quantize24));
    let pos = &me.abs() + 1.0;
    let small = me / 5.0;
    match label {
        "math.floor" => fnv(&me.floor().toArray()),
        "math.ceil" => fnv(&me.ceil().toArray()),
        "math.trunc" => fnv(&me.trunc().toArray()),
        "math.relu" => fnv(&me.relu().toArray()),
        "math.leakyRelu" => fnv(&me.leakyRelu(0.01).toArray()),
        "math.dropout" => {
            let mut rng = NumPyRng::new(20_260_816);
            fnv(&me.dropout(&mut rng, 0.3).toArray())
        }
        "math.sinq" => q(me.sin()),
        "math.cosq" => q(me.cos()),
        "math.tanq" => q((me / 4.0).tan()),
        "math.arcsinq" => q(small.arcsin()),
        "math.arccosq" => q(small.arccos()),
        "math.arctanq" => q(me.arctan()),
        "math.arctan2q" => q(me.arctan2(&pos)),
        "math.sinhq" => q(small.sinh()),
        "math.coshq" => q(small.cosh()),
        "math.tanhq" => q(me.tanh()),
        "math.log10q" => q(pos.log10()),
        "math.log2q" => q(pos.log2()),
        "math.sigmoidq" => q(me.sigmoid()),
        "math.eluq" => q(me.elu(1.0)),
        "math.geluq" => q(me.gelu()),
        "math.softmax0q" => q24(me.softmax(0)),
        "math.softmax1q" => q24(me.softmax(1)),
        "math.lsoftmax0q" => q24(me.logSoftmax(0)),
        "math.lsoftmax1q" => q24(me.logSoftmax(1)),
        other => panic!("unknown math case {other} in fixture — port it or regenerate"),
    }
}

fn case_word_2d(m: &MatD, label: &str) -> u64 {
    let (rows, cols) = (m.rows() as i64, m.cols() as i64);
    let sliced = || m.slice(0..rows, 1..cols);
    match label {
        "tsum" => m.T().sum().to_bits(),
        "tparsum" => m.T().sumParallel().to_bits(),
        "tmean" => m.T().mean().to_bits(),
        "tstd" => m.T().std().to_bits(),
        "std" => m.std().to_bits(),
        "var" => m.variance().to_bits(),
        "slicesum" => sliced().sum().to_bits(),
        "normr" => m.ravel().norm().to_bits(),
        "sum0fnv" => fnv(&m.sumAxis(0).toArray()),
        "sum1fnv" => fnv(&m.sumAxis(1).toArray()),
        "mean0fnv" => fnv(&m.meanAxis(0).toArray()),
        "mean1fnv" => fnv(&m.meanAxis(1).toArray()),
        "min0fnv" => fnv(&m.minAxis(0).toArray()),
        "max1fnv" => fnv(&m.maxAxis(1).toArray()),
        "std0fnv" => fnv(&m.stdAxis(0).toArray()),
        "tstd1fnv" => fnv(&m.T().stdAxis(1).toArray()),
        "cum0fnv" => fnv(&m.cumsumAxis(0).toArray()),
        "cum1fnv" => fnv(&m.cumsumAxis(1).toArray()),
        "cmax0fnv" => fnv(&m.cummax(0).toArray()),
        "cmin1fnv" => fnv(&m.cummin(1).toArray()),
        "bcast0fnv" => fnv(&(m - &m.meanAxis(0)).toArray()),
        "bcast1fnv" => fnv(&(m - &m.meanAxis(1)).toArray()),
        "tfnv" => fnv(&m.T().toArray()),
        "slicefnv" => fnv(&sliced().toArray()),
        "divfnv" => fnv(&(m / &(&m.abs() + 1.0)).toArray()),
        "negfnv" => fnv(&(-m).toArray()),
        "argmax" => flat_index(m.argmax(), m.cols()),
        "argmin" => flat_index(m.argmin(), m.cols()),
        // The pinned matmul, with a transposed VIEW as the second operand in both.
        "mmfnv" => fnv(&m.matmulPure(&m.T()).toArray()),
        "tmmfnv" => fnv(&m.T().matmulPure(m).toArray()),
        other => panic!("unknown 2-D case {other} in fixture — port it or regenerate"),
    }
}

/// `(row, col)` flattened as the generator records it.
fn flat_index((r, c): (usize, usize), cols: usize) -> u64 {
    (r * cols + c) as u64
}

/// `12` is an n×1 column over a corpus prefix; `3x5` is a row-major 2-D matrix over the
/// same corpus.
fn parse_shape(tok: &str) -> Shape {
    if let Some(rest) = tok.strip_prefix("adv/") {
        let (name, orient) = rest
            .split_once('/')
            .expect("adv key needs name/orientation");
        return Shape::Adversarial(name.to_string(), orient.to_string());
    }
    match tok.split_once('x') {
        Some((r, c)) => Shape::Matrix(
            r.parse().expect("rows not a number"),
            c.parse().expect("cols not a number"),
        ),
        None => Shape::Column(tok.parse().expect("n not a number")),
    }
}

/// Why a row failed, chosen from its key so the message names the contract that broke
/// rather than making the reader go looking for it.
fn failure_hint(shape: &str, label: &str) -> &'static str {
    if label.starts_with("exp") {
        "Math.exp and f64::exp disagree on this corpus; see the exp note in mat.rs"
    } else if shape.starts_with("adv/") {
        "ordering semantics drifted: Scala compares through Ordering[Double] \
         (java.lang.Double.compare), where NaN outranks every number and -0.0 < 0.0 — \
         see java_double_compare in mat.rs"
    } else if label.starts_with('t') || label.contains("slice") {
        "the view model drifted; see the layout note in mat.rs"
    } else {
        "association order drifted"
    }
}

/// The fixture as `(shape key, case label, expected word)`.
fn fixture_rows(text: &str) -> Vec<(String, String, u64)> {
    text.lines()
        .filter(|l| !l.starts_with('#') && !l.trim().is_empty())
        .map(|l| {
            let mut it = l.split_whitespace();
            let shape = it.next().expect("missing shape").to_string();
            let label = it.next().expect("missing case label").to_string();
            let bits = u64::from_str_radix(it.next().expect("missing hex"), 16)
                .expect("hex not parseable");
            (shape, label, bits)
        })
        .collect()
}

#[test]
fn mat_reductions_match_the_scala_reference_bit_for_bit() {
    let rows = fixture_rows(&fixture());
    assert!(!rows.is_empty(), "fixture carried no rows");

    // Draw once to the largest prefix any row needs; every shape takes a prefix, exactly
    // as the generator does.
    let max_n = rows
        .iter()
        .map(|(shape, _, _)| match parse_shape(shape) {
            Shape::Column(n) => n,
            Shape::Matrix(r, c) => r * c,
            // Adversarial rows carry their own literal values, not a corpus prefix.
            Shape::Adversarial(..) => 0,
        })
        .max()
        .expect("rows non-empty");
    let all = corpus(max_n);
    let all_exp = corpus_exp(max_n);

    for (shape, label, want) in &rows {
        let got = match parse_shape(shape) {
            Shape::Column(n) => {
                let m = MatD::apply(&all[..n]);
                let me = MatD::apply(&all_exp[..n]);
                case_word(&m, &me, label)
            }
            Shape::Matrix(r, c) => {
                let m = MatD::create(all[..r * c].to_vec(), r, c);
                let me = MatD::create(all_exp[..r * c].to_vec(), r, c);
                case_word_matrix(&m, &me, label)
            }
            Shape::Adversarial(name, orient) => {
                case_word_adv(&adv_matrix(&orient, adversarial_array(&name)), label)
            }
        };
        assert_eq!(
            got,
            *want,
            "shape={shape} case={label}: got {got:016x}, want {want:016x} — {}",
            failure_hint(shape, label)
        );
    }

    assert_coverage(&rows);
}

#[test]
fn the_matmul_rows_would_catch_a_reassociated_kernel() {
    // The pinned path is a sequential k-sum from 0.0 per cell. Any blocked kernel — a
    // BLAS, `matrixmultiply`, or a k-split — reassociates, and on this corpus that moves
    // bits. Demonstrate with the mildest possible reassociation: two half-sums combined.
    let m = MatD::create(corpus(300 * 400), 300, 400);
    let t = m.T();
    let pinned = m.matmulPure(&t);
    let (rows, k, cols) = (m.rows(), m.cols(), t.cols());
    let mut split = Vec::with_capacity(rows * cols);
    for i in 0..rows {
        for j in 0..cols {
            let (mut lo, mut hi) = (0.0f64, 0.0f64);
            for kk in 0..k / 2 {
                lo += m.at(i, kk) * t.at(kk, j);
            }
            for kk in k / 2..k {
                hi += m.at(i, kk) * t.at(kk, j);
            }
            split.push(lo + hi);
        }
    }
    assert_ne!(
        fnv(&pinned.toArray()),
        fnv(&split),
        "a k-split kernel agrees with the pinned path here; the matmul rows pin nothing"
    );
}

#[test]
fn the_corpus_is_sensitive_to_association_order() {
    // A test that cannot fail proves nothing. This asserts the corpus actually
    // DISTINGUISHES association orders: a naive left fold must disagree with sumD at a
    // size above the chunking threshold. If this ever passes trivially, the parity test
    // above has stopped being evidence.
    let a = corpus(200_000);
    let chunked = MatD::apply(&a).sum();
    let naive = a.iter().fold(0.0f64, |acc, &x| acc + x);
    assert_ne!(
        chunked.to_bits(),
        naive.to_bits(),
        "corpus no longer distinguishes a naive fold from sumD — the parity fixture would pass even for a wrong implementation"
    );
}

#[test]
fn the_mask_rows_record_ieee_not_the_ordering_beside_them() {
    // The adversarial corpus carries both rules at once: the ordering rows use
    // `java_double_compare`, the `mask.` rows use IEEE. If the two agreed here the mask
    // rows would pin nothing, so assert they still disagree — on NaN, which the total
    // order ranks above every number, and on -0.0, which it ranks below 0.0.
    use std::cmp::Ordering;

    use uni::udata::mat::java_double_compare;

    let m = adv_matrix("col", adversarial_array("nanmid"));
    assert_eq!(
        java_double_compare(f64::NAN, 0.0),
        Ordering::Greater,
        "the total order must still rank NaN above 0.0"
    );
    assert_eq!(
        m.gt(0.0).toArray(),
        vec![true, false, false, true],
        "gt must be false at NaN; a port using its ordering comparator would say true"
    );

    let z = adv_matrix("col", adversarial_array("zeros"));
    assert_eq!(
        java_double_compare(-0.0, 0.0),
        Ordering::Less,
        "the total order must still rank -0.0 below 0.0"
    );
    assert_eq!(
        z.lt(0.0).toArray(),
        vec![false, false],
        "-0.0 < 0.0 must be false for a mask"
    );
}

#[test]
fn the_adversarial_rows_would_catch_the_primitive_comparisons() {
    // These rows exist because `<`/`>` passed all 427 of the others. Assert they really
    // do separate the two orderings, so they cannot quietly become decoration.
    let zeros = adversarial_array("zeros");
    let naive_min = zeros
        .iter()
        .fold(f64::INFINITY, |a, &b| if b < a { b } else { a });
    assert_ne!(
        canon(adv_matrix("col", zeros.clone()).min()),
        canon(naive_min),
        "min over [0.0, -0.0] no longer distinguishes Ordering[Double] from `<`"
    );

    let nan = adversarial_array("nanmid");
    let naive_max = nan
        .iter()
        .fold(f64::NEG_INFINITY, |a, &b| if b > a { b } else { a });
    assert_ne!(
        canon(adv_matrix("col", nan.clone()).max()),
        canon(naive_max),
        "max over a lane containing NaN no longer distinguishes Ordering[Double] from `>`"
    );

    // And that negnan separates Double.compare from f64::total_cmp, which is the trap a
    // port falls into after fixing the first two.
    let neg = adversarial_array("negnan");
    let total_cmp_min = neg
        .iter()
        .copied()
        .reduce(|a, b| {
            if b.total_cmp(&a) == std::cmp::Ordering::Less {
                b
            } else {
                a
            }
        })
        .expect("non-empty");
    assert_ne!(
        canon(adv_matrix("col", neg.clone()).min()),
        canon(total_cmp_min),
        "negnan no longer separates java.lang.Double.compare from f64::total_cmp"
    );
}

#[test]
fn the_corpus_is_sensitive_to_the_view_model() {
    // The 2-D half of the fixture is only evidence if a view really does sum differently
    // from a contiguous matrix on this corpus. Both of these would pass vacuously for a
    // port that materialised every view, so assert they do not.
    let m = MatD::create(corpus(120_000), 300, 400);
    assert_ne!(
        m.sumParallel().to_bits(),
        m.T().sumParallel().to_bits(),
        "a transposed view sums identically here; the tparsum rows pin nothing"
    );
    // The reverse of what this asserted before 0.17.0, deliberately. `m.stdAxis(0)` and
    // `m.T().stdAxis(1)` reduce the SAME lanes -- row k of the transpose is column k of
    // the original -- so once `std(axis)` takes its per-lane mean the one way, the two
    // must agree bit for bit. They did not before: the strided path materialised each
    // lane and routed through `sum_d`, so identical data gave different answers depending
    // on layout. This guards the unification rather than the wart.
    assert_eq!(
        fnv(&m.stdAxis(0).toArray()),
        fnv(&m.T().stdAxis(1).toArray()),
        "std(axis) disagrees between a matrix and its transpose; the per-lane mean must          be the one meanAxis returns, whatever the layout"
    );
}

/// Guards against a fixture that silently shrinks: each family is counted by the same
/// predicate the dispatch uses, and asserted separately because losing any one of them
/// would leave the others looking healthy.
fn assert_coverage(rows: &[(String, String, u64)]) {
    let checked = rows.len();
    let count = |pred: &dyn Fn(&Shape, &str) -> bool| {
        rows.iter()
            .filter(|(shape, label, _)| pred(&parse_shape(shape), label))
            .count()
    };
    let masks = count(&|_, l| l.starts_with("mask."));
    let matmuls = count(&|_, l| l.ends_with("mmfnv"));
    let two_d = count(&|s, _| matches!(s, Shape::Matrix(..)));
    let adv = count(&|s, l| matches!(s, Shape::Adversarial(..)) && !l.starts_with("mask."));
    let maths = count(&|s, l| matches!(s, Shape::Matrix(..)) && l.starts_with("math."));
    let linalg = count(&|s, l| matches!(s, Shape::Matrix(..)) && l.starts_with("la."));
    let utils = count(&|s, l| matches!(s, Shape::Matrix(..)) && l.starts_with("ut."));
    let pandas = count(&|s, l| {
        matches!(s, Shape::Matrix(..)) && (l.starts_with("pd.") || l.starts_with("sg."))
    });
    let bigs = count(&|s, l| matches!(s, Shape::Matrix(..)) && l.starts_with("bm."));
    let floats = count(&|s, l| matches!(s, Shape::Matrix(..)) && l.starts_with("mf."));
    let plots = count(&|s, l| matches!(s, Shape::Matrix(..)) && l.starts_with("pl."));

    // Guard against a fixture that silently shrinks to nothing meaningful. Each count is
    // asserted separately because the three groups pin different things, and losing any
    // one of them would leave the others looking healthy.
    // These two minima track the actual counts with a few percent of slack, deliberately. At
    // 1550 and 250 they were DOMINATED: the per-family minima below sum to 2592, so neither
    // could fire before a family assertion did, and between them they would have waved through
    // a regeneration that silently dropped more than half the corpus. A count that cannot fail
    // is not coverage.
    assert!(
        checked >= 3400,
        "only {checked} rows checked, against 13 sizes x 12 + 11 shapes x 28 + 10 adversarial          x 60 and the per-family minima below; the corpus has shrunk — regenerate or explain"
    );
    assert!(
        masks >= 800,
        "only {masks} mask rows; IEEE comparison semantics would go unchecked — a port \
         using its ordering comparator would pass everything else"
    );
    assert!(
        two_d >= 2150,
        "only {two_d} 2-D rows; the view model would go under-checked"
    );
    assert!(
        adv >= 300,
        "only {adv} adversarial rows; NaN and signed-zero ordering would go unchecked — \
         which is exactly how they were wrong before"
    );
    assert!(
        matmuls >= 22,
        "only {matmuls} matmul rows; the pinned matmul path would go unchecked"
    );
    assert!(
        maths >= 250,
        "only {maths} MatMathOps rows; the elementwise math formulas would go unchecked"
    );
    assert!(
        linalg >= 180,
        "only {linalg} linalg rows; the decomposition family would go unchecked"
    );
    assert!(
        utils >= 150,
        "only {utils} util rows; maximum/minimum ordering, round, scale and friends would go unchecked"
    );
    assert!(
        pandas >= 300,
        "only {pandas} pandas/signal rows; the ordering and statistics family would go unchecked"
    );
    assert!(
        bigs >= 250,
        "only {bigs} Mat[Big] rows; the exact-decimal matrix would go unchecked"
    );
    assert!(
        floats >= 250,
        "only {floats} Mat[Float] rows; single precision would go unchecked"
    );
    assert!(
        plots >= 90,
        "only {plots} uni.plot rows; the SVG renderer would go unchecked"
    );
}
