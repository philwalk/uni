//! NumPy's functions as methods of `MatD`, `CVecD` and `RVecD` (`uni::udata::npvecops`), NumPy's
//! `out=` forms in `uni::np`, `sumSequential`, and a view's sum and variance in NumPy's buffered
//! pieces: each against the plain function or loop it stands for, bit for bit. The Scala twins
//! are `NpVecSuite`, `NpSuite`'s "a result written into the caller's array" and
//! `MatFastOrderSuite`'s "the sequential sum".

#![allow(
    clippy::cast_precision_loss,
    reason = "positions held as exact doubles, as the methods return them"
)]

use uni::NumPyRng;
use uni::np;
use uni::udata::Big;
use uni::udata::CVecD;
use uni::udata::MatB;
use uni::udata::MatBool;
use uni::udata::MatD;
use uni::udata::MatF;
use uni::udata::RVecD;

const XS: [f64; 9] = [
    3.0,
    f64::NAN,
    -1.5,
    0.0,
    7.25,
    -0.0,
    2.0,
    f64::INFINITY,
    2.0,
];

fn bits(x: &[f64]) -> Vec<u64> {
    x.iter().map(|v| v.to_bits()).collect()
}

fn one(x: f64) -> Vec<u64> {
    bits(&[x])
}

fn places(at: &[usize]) -> Vec<f64> {
    at.iter().map(|&i| i as f64).collect()
}

#[test]
fn a_vectors_methods_are_nps_functions_in_the_vectors_own_type() {
    let cv = CVecD::apply(&XS);
    let rv: RVecD = cv.T();
    let ranked: CVecD = cv.rankdata();
    let across: RVecD = rv.rankdata();
    assert_eq!(bits(&ranked.toArray()), bits(&np::rankdata(&XS)));
    assert_eq!(bits(&across.toArray()), bits(&np::rankdata(&XS)));
    assert_eq!(ranked.shape(), (XS.len(), 1));
    assert_eq!(across.shape(), (1, XS.len()));
    assert_eq!(
        bits(&cv.rankdata_by("min").toArray()),
        bits(&np::rankdata_by(&XS, "min"))
    );
    assert_eq!(bits(&cv.log1p().toArray()), bits(&np::log1p(&XS)));
    assert_eq!(bits(&rv.expm1().toArray()), bits(&np::expm1(&XS)));
    assert_eq!(bits(&cv.square().toArray()), bits(&np::square(&XS)));
    assert_eq!(
        bits(&cv.rolling_median(3, 2).toArray()),
        bits(&np::rolling_median(&XS, 3, 2))
    );
    assert_eq!(
        bits(&rv.rolling_mad(3, 2).toArray()),
        bits(&np::rolling_mad(&XS, 3, 2))
    );
    assert_eq!(
        bits(&cv.expanding_median(2).toArray()),
        bits(&np::expanding_median(&XS, 2))
    );
    assert_eq!(
        bits(&rv.expanding_mad(2).toArray()),
        bits(&np::expanding_mad(&XS, 2))
    );
}

#[test]
fn a_vectors_reductions_are_nps_functions_of_its_elements() {
    let cv = CVecD::apply(&XS);
    let rv: RVecD = cv.T();
    assert_eq!(
        bits(&[cv.nansum(), cv.nanmean(), rv.nanmax(), rv.nanmin()]),
        bits(&[
            np::nansum(&XS),
            np::nanmean(&XS),
            np::nanmax(&XS),
            np::nanmin(&XS)
        ])
    );
    let holed: Vec<f64> = XS
        .iter()
        .map(|&v| if v.is_infinite() { 1.0 } else { v })
        .collect();
    let hv = CVecD::apply(&holed);
    assert_eq!(
        bits(&[
            hv.nanvar(),
            hv.nanvar_ddof(1),
            hv.T().nanstd(),
            hv.T().nanstd_ddof(1)
        ]),
        bits(&[
            np::nanvar(&holed),
            np::nanvar_ddof(&holed, 1),
            np::nanstd(&holed),
            np::nanstd_ddof(&holed, 1)
        ])
    );
    let finite: Vec<f64> = XS.iter().copied().filter(|v| v.is_finite()).collect();
    let fv = CVecD::apply(&finite);
    assert_eq!(
        bits(&[fv.fsum(), fv.fmean()]),
        bits(&[np::fsum(&finite), np::fmean(&finite)])
    );
    assert_eq!(
        bits(&[
            fv.median_abs_deviation(1.0),
            fv.T().median_abs_deviation(np::NORMAL_SCALE)
        ]),
        bits(&[
            np::median_abs_deviation(&finite, 1.0),
            np::median_abs_deviation(&finite, np::NORMAL_SCALE)
        ])
    );
    assert_eq!(
        one(fv.spearmanr(&fv.square())),
        one(np::spearmanr(&finite, &np::square(&finite)))
    );
    assert_eq!(cv.count_nonzero(), np::count_nonzero(&XS));
    assert_eq!(rv.count_nonzero(), np::count_nonzero(&XS));
}

#[test]
fn positions_come_back_as_vectors_of_exact_integers() {
    let sorted = [-2.0, 0.0, 0.0, 1.5, 4.0];
    let cv = CVecD::apply(&sorted);
    let rv = cv.T();
    for x in [0.0, 5.0, -3.0, 1.5, -0.0, f64::NAN] {
        assert_eq!(
            cv.searchsorted(x, "left"),
            np::searchsorted(&sorted, x, "left")
        );
        assert_eq!(
            rv.searchsorted(x, "right"),
            np::searchsorted(&sorted, x, "right")
        );
    }
    let at: CVecD = cv.nonzero();
    assert_eq!(at.toArray(), places(&np::nonzero(&sorted)));
    assert_eq!(at.shape(), (3, 1));
    let across: RVecD = rv.nonzero();
    assert_eq!(across.toArray(), places(&np::nonzero(&sorted)));
    let down: CVecD = CVecD::apply(&XS).argsort_desc();
    assert_eq!(down.toArray(), places(&np::argsort_desc(&XS)));
    assert_eq!(down.shape(), (XS.len(), 1));
    assert_eq!(CVecD::apply(&XS).T().argsort_desc().shape(), (1, XS.len()));
}

#[test]
fn many_values_are_placed_as_np_places_them() {
    let sorted = [-2.0, 0.0, 0.0, 1.5, 4.0];
    let probes = [0.0, 5.0, -3.0, 1.5, -0.0, f64::NAN];
    let cv = CVecD::apply(&sorted);
    let rv = cv.T();
    let down: Vec<usize> = cv.searchsorted(&probes[..], "left");
    assert_eq!(down, np::searchsorted(&sorted, &probes[..], "left"));
    let over: Vec<usize> = rv.searchsorted(&probes, "right");
    assert_eq!(over, np::searchsorted(&sorted, &probes, "right"));
    let owned = probes.to_vec();
    assert_eq!(
        cv.searchsorted(&owned, "right"),
        np::searchsorted(&sorted, &owned, "right")
    );
    assert_eq!(cv.searchsorted(1.5, "right"), 4);
    assert_eq!(cv.toArray(), sorted.to_vec());
}

#[test]
fn a_vectors_nan_to_num_is_nps_in_the_vectors_own_type() {
    let cv = CVecD::apply(&XS);
    let rv: RVecD = cv.T();
    let down: CVecD = cv.nan_to_num(1.0, 2.0, -2.0);
    let across: RVecD = rv.nan_to_num(0.0, f64::MAX, f64::MIN);
    assert_eq!(
        bits(&down.toArray()),
        bits(&np::nan_to_num_with(&XS, 1.0, 2.0, -2.0))
    );
    assert_eq!(bits(&across.toArray()), bits(&np::nan_to_num(&XS)));
    assert_eq!(down.shape(), (XS.len(), 1));
    assert_eq!(across.shape(), (1, XS.len()));
    assert_eq!(
        bits(&down.toArray()),
        bits(&cv.asMat().nan_to_num(1.0, 2.0, -2.0).toArray()),
        "a vector's nan_to_num is the matrix's on the same elements"
    );
    assert_eq!(bits(&cv.toArray()), bits(&XS));
    assert_eq!(bits(&rv.toArray()), bits(&XS));
}

#[test]
fn a_vectors_running_extremes_are_nps_in_the_vectors_own_type() {
    let cv = CVecD::apply(&XS);
    let rv: RVecD = cv.T();
    let high: CVecD = cv.maximum_accumulate();
    let low: RVecD = rv.minimum_accumulate();
    assert_eq!(bits(&high.toArray()), bits(&np::maximum_accumulate(&XS)));
    assert_eq!(bits(&low.toArray()), bits(&np::minimum_accumulate(&XS)));
    assert_eq!(high.shape(), (XS.len(), 1));
    assert_eq!(low.shape(), (1, XS.len()));
    let signed = [0.0, -0.0, 3.0, -1.0, -0.0, 0.0, 2.0];
    let line = RVecD::apply(&signed);
    assert_eq!(
        bits(&line.maximum_accumulate().toArray()),
        bits(&np::maximum_accumulate(&signed))
    );
    assert_eq!(
        bits(&line.T().minimum_accumulate().toArray()),
        bits(&np::minimum_accumulate(&signed))
    );
    assert_eq!(
        bits(&line.maximum_accumulate().toArray()),
        bits(&line.asMat().maximum_accumulate(1).toArray()),
        "a vector's running maximum is the matrix's along its one axis"
    );
    assert_eq!(bits(&cv.toArray()), bits(&XS));
    assert_eq!(bits(&line.toArray()), bits(&signed));
}

#[test]
fn elements_are_taken_kept_and_dropped() {
    let indices = CVecD::apply(&[4.0, 0.0, 2.0, 2.0]);
    let flags: Vec<bool> = (0..XS.len()).map(|i| i % 3 != 1).collect();
    let mask = MatBool::create(flags.clone(), XS.len(), 1);
    let taken: CVecD = CVecD::apply(&XS).take(&indices);
    assert_eq!(bits(&taken.toArray()), bits(&np::take(&XS, &[4, 0, 2, 2])));
    assert_eq!(taken.shape(), (4, 1));
    let kept: RVecD = CVecD::apply(&XS).T().compress(&mask);
    assert_eq!(bits(&kept.toArray()), bits(&np::compress(&flags, &XS)));
    assert_eq!(kept.shape(), (1, flags.iter().filter(|&&f| f).count()));
    let counts = CVecD::apply(&[10.0, 20.0, 30.0, 40.0, 50.0]);
    assert_eq!(
        counts.take(&indices).toArray(),
        vec![50.0, 10.0, 30.0, 30.0]
    );
    let dropped: CVecD = counts.delete(&RVecD::apply(&[0.0, 2.0]));
    assert_eq!(dropped.toArray(), vec![20.0, 40.0, 50.0]);
    assert_eq!(
        counts.T().delete(&indices).toArray(),
        np::delete(&[10.0, 20.0, 30.0, 40.0, 50.0], &[4, 0, 2, 2])
    );
}

#[test]
fn a_matrix_keeps_its_shape_and_a_view_reads_as_its_own_elements() {
    let m = MatD::create(vec![1.0, f64::NAN, -3.0, 4.0, 0.0, 6.0], 2, 3);
    let squared: MatD = m.square();
    assert_eq!(squared.shape(), (2, 3));
    assert_eq!(bits(&squared.toArray()), bits(&np::square(&m.toArray())));
    assert_eq!(one(m.nansum()), one(np::nansum(&m.toArray())));
    let turned = m.T();
    assert_eq!(turned.log1p().shape(), (3, 2));
    assert_eq!(
        bits(&turned.log1p().toArray()),
        bits(&np::log1p(&turned.toArray()))
    );
    assert_eq!(one(turned.nansum()), one(np::nansum(&turned.toArray())));
    assert_eq!(
        bits(&[
            m.nanvar(),
            turned.nanvar_ddof(1),
            m.nanstd(),
            turned.nanstd_ddof(1)
        ]),
        bits(&[
            np::nanvar(&m.toArray()),
            np::nanvar_ddof(&turned.toArray(), 1),
            np::nanstd(&m.toArray()),
            np::nanstd_ddof(&turned.toArray(), 1)
        ])
    );
    let window = MatD::create((0..20).map(f64::from).collect(), 4, 5).slice(1..3, 2..5);
    assert_eq!(
        bits(&window.expm1().toArray()),
        bits(&np::expm1(&window.toArray()))
    );
    assert_eq!(window.expm1().shape(), (2, 3));
    let column = MatD::create((0..20).map(f64::from).collect(), 4, 5).slice(0..4, 3..4);
    assert_eq!(
        bits(&column.rankdata_by("dense").toArray()),
        bits(&np::rankdata_by(&column.toArray(), "dense"))
    );
    let before = (bits(&m.toArray()), bits(&turned.toArray()));
    let _derived = (m.square(), m.log1p(), m.expm1(), turned.square());
    assert_eq!((bits(&m.toArray()), bits(&turned.toArray())), before);
}

/// The values NumPy's iterator hands a reduction at a time over `n` values in strips of `strip`
/// that do not join: whole strips up to its buffer of 8192, or one strip over half of it.
fn numpy_piece(n: usize, strip: usize) -> usize {
    if strip > 4096 {
        strip
    } else if n <= 8192 {
        n
    } else {
        strip * (8192 / strip)
    }
}

#[test]
fn a_views_sum_and_variance_are_nps_over_numpys_pieces_of_its_elements() {
    let mut rng = NumPyRng::new(20_261_211);
    let mut draw =
        |n: usize| -> Vec<f64> { (0..n).map(|i| rng.randn() * (i % 7) as f64).collect() };
    let row = draw(150);
    let spread: Vec<f64> = row.iter().flat_map(|&v| [v; 100]).collect();
    let mut views = vec![(MatD::create(row, 1, 150).broadcastTo(100, 150), spread, 100)];
    for (r, c) in [(300, 37), (9000, 3), (200, 150), (70, 69)] {
        let m = MatD::create(draw(r * c), r, c);
        let part = m.slice(1..r as i64, 1..c as i64);
        views.push((part.clone(), part.toArray(), c - 1));
        let column = m.slice(0..r as i64, 1..2);
        views.push((column.clone(), column.toArray(), r));
    }
    for (view, order, strip) in views {
        let n = order.len();
        assert!(!view.isContiguous(), "{n} in strips of {strip} is a view");
        let pieces = order.chunks(numpy_piece(n, strip).max(1));
        let sum = pieces.fold(0.0, |total, piece| total + np::sum(piece));
        let centre = sum / n as f64;
        let squares: Vec<f64> = order.iter().map(|x| (x - centre) * (x - centre)).collect();
        let var = np::sum(&squares) / n as f64;
        for v in [view.clone(), view.T()] {
            assert_eq!(one(v.sum()), one(sum), "sum of {n} in strips of {strip}");
            assert_eq!(
                one(v.variance()),
                one(var),
                "var of {n} in strips of {strip}"
            );
        }
    }
}

#[test]
#[should_panic(expected = "rankdata needs a vector, not 2x3")]
fn a_matrix_is_refused_where_a_vector_is_needed() {
    let _ranked = MatD::create(vec![1.0, 2.0, 3.0, 4.0, 5.0, 6.0], 2, 3).rankdata();
}

#[test]
#[should_panic(expected = "rolling_median needs a vector, not 2x2")]
fn a_rolling_median_needs_a_vector() {
    let _medians = MatD::create(vec![1.0, 2.0, 3.0, 4.0], 2, 2).rolling_median(2, 1);
}

#[test]
fn a_line_through_points_is_read_at_each_element() {
    let xp = CVecD::apply(&[0.0, 1.0, 3.0]);
    let fp = CVecD::apply(&[10.0, 20.0, 0.0]);
    let at: RVecD = CVecD::apply(&[-1.0, 0.5, 2.0, 9.0]).T().interp(&xp, &fp);
    assert_eq!(
        bits(&at.toArray()),
        bits(&np::interp(
            &[-1.0, 0.5, 2.0, 9.0],
            &[0.0, 1.0, 3.0],
            &[10.0, 20.0, 0.0]
        ))
    );
    assert_eq!(at.shape(), (1, 4));
}

#[test]
#[should_panic(expected = "interp needs a vector, not 2x2")]
fn points_must_lie_on_a_vector() {
    let grid = MatD::create(vec![0.0, 1.0, 2.0, 3.0], 2, 2);
    let _at = CVecD::apply(&[0.5]).interp(&grid, &grid);
}

#[test]
#[should_panic(expected = "the mask is not of the array's length")]
fn a_mask_of_another_length_is_refused() {
    let _kept = CVecD::apply(&XS).compress(&MatBool::filled(3, 1, true));
}

#[test]
#[should_panic(expected = "corrcoef needs series of one length")]
fn series_of_two_lengths_are_refused() {
    let _rho = CVecD::apply(&[1.0, 2.0, 3.0]).spearmanr(&MatD::create(vec![1.0, 2.0], 2, 1));
}

#[test]
#[should_panic(expected = "an index must be a whole number from 0")]
fn a_negative_index_is_refused() {
    let _taken = CVecD::apply(&XS).take(&CVecD::apply(&[-1.0]));
}

const X: [f64; 9] = [
    -2.5,
    f64::NAN,
    0.0,
    -0.0,
    3.0,
    f64::INFINITY,
    1e-300,
    -7.0,
    0.5,
];
const Y: [f64; 9] = [1.0, 2.0, f64::NAN, 0.0, -3.0, 4.0, -1e-300, -7.0, 0.25];

#[test]
fn a_result_written_into_the_callers_slice_is_the_returned_ones_bits() {
    let pos: Vec<f64> = X.iter().map(|v| v.abs() + 0.5).collect();
    let mut out = [0.0; X.len()];
    np::abs_into(&X, &mut out);
    assert_eq!(bits(&out), bits(&np::abs(&X)));
    np::square_into(&X, &mut out);
    assert_eq!(bits(&out), bits(&np::square(&X)));
    np::sqrt_into(&pos, &mut out);
    assert_eq!(bits(&out), bits(&np::sqrt(&pos)));
    np::sign_into(&X, &mut out);
    assert_eq!(bits(&out), bits(&np::sign(&X)));
    np::exp_into(&X, &mut out);
    assert_eq!(bits(&out), bits(&np::exp(&X)));
    np::log_into(&pos, &mut out);
    assert_eq!(bits(&out), bits(&np::log(&pos)));
    np::log1p_into(&pos, &mut out);
    assert_eq!(bits(&out), bits(&np::log1p(&pos)));
    np::expm1_into(&X, &mut out);
    assert_eq!(bits(&out), bits(&np::expm1(&X)));
    np::clip_into(&X, -1.0, 1.0, &mut out);
    assert_eq!(bits(&out), bits(&np::clip(&X, -1.0, 1.0)));
    np::maximum_into(&X, 0.0, &mut out);
    assert_eq!(bits(&out), bits(&np::maximum(&X, 0.0)));
    np::minimum_into(&X, 0.0, &mut out);
    assert_eq!(bits(&out), bits(&np::minimum(&X, 0.0)));
    np::maximum_into(&X, &Y, &mut out);
    assert_eq!(bits(&out), bits(&np::maximum(&X, &Y)));
    np::minimum_into(&X, &Y, &mut out);
    assert_eq!(bits(&out), bits(&np::minimum(&X, &Y)));
}

/// `f` applied to a copy of `x` in place.
fn in_place(x: &[f64], f: impl Fn(&mut [f64])) -> Vec<u64> {
    let mut own = x.to_vec();
    f(&mut own);
    bits(&own)
}

#[test]
fn a_result_written_into_the_operand_is_the_returned_ones_bits() {
    let pos: Vec<f64> = X.iter().map(|v| v.abs() + 0.5).collect();
    assert_eq!(in_place(&X, np::abs_inplace), bits(&np::abs(&X)));
    assert_eq!(in_place(&X, np::square_inplace), bits(&np::square(&X)));
    assert_eq!(in_place(&pos, np::sqrt_inplace), bits(&np::sqrt(&pos)));
    assert_eq!(in_place(&X, np::sign_inplace), bits(&np::sign(&X)));
    assert_eq!(in_place(&X, np::exp_inplace), bits(&np::exp(&X)));
    assert_eq!(in_place(&pos, np::log_inplace), bits(&np::log(&pos)));
    assert_eq!(in_place(&pos, np::log1p_inplace), bits(&np::log1p(&pos)));
    assert_eq!(in_place(&X, np::expm1_inplace), bits(&np::expm1(&X)));
}

#[test]
fn a_long_slice_is_written_across_cores_to_the_same_bits() {
    let big: Vec<f64> = (0..300_000)
        .map(|i| f64::from(i % 7) - 3.0 + 0.125)
        .collect();
    let mut out = vec![0.0; big.len()];
    np::square_into(&big, &mut out);
    assert_eq!(bits(&out), bits(&np::square(&big)));
    np::exp_into(&big, &mut out);
    assert_eq!(bits(&out), bits(&np::exp(&big)));
    np::clip_into(&big, -1.0, 1.0, &mut out);
    assert_eq!(bits(&out), bits(&np::clip(&big, -1.0, 1.0)));
    assert_eq!(in_place(&big, np::sign_inplace), bits(&np::sign(&big)));
    assert_eq!(in_place(&big, np::expm1_inplace), bits(&np::expm1(&big)));
}

#[test]
#[should_panic(expected = "out holds 8 elements, not the operand's 9")]
fn a_short_out_is_refused() {
    np::abs_into(&X, &mut [0.0; 8]);
}

#[test]
#[should_panic(expected = "out holds 10 elements, not the operand's 9")]
fn a_long_out_is_refused() {
    np::exp_into(&X, &mut [0.0; 10]);
}

#[test]
#[should_panic(expected = "the operands differ in length")]
fn operands_of_two_lengths_are_refused() {
    np::maximum_into(&X, &Y[..8], &mut [0.0; 9]);
}

/// Series of several kinds and lengths, the special values among them.
fn corpora() -> Vec<(String, Vec<f64>)> {
    let special = [
        f64::NAN,
        -0.0,
        0.0,
        f64::INFINITY,
        f64::NEG_INFINITY,
        1.0,
        1.0,
    ];
    let mut rng = NumPyRng::new(31);
    let mut out = Vec::new();
    for n in [1, 2, 5, 12, 100, 5000, 70_000] {
        let plain: Vec<f64> = (0..n).map(|_| rng.normal(0.0, 5.0)).collect();
        let wide: Vec<f64> = (0..n)
            .map(|i| rng.uniform(-1.0, 1.0) * if i % 2 == 0 { 1e6 } else { 1e-6 })
            .collect();
        let odd: Vec<f64> = (0..n)
            .map(|_| {
                if rng.uniform(0.0, 1.0) < 0.25 {
                    special[(rng.uniform(0.0, 7.0) as usize).min(6)]
                } else {
                    rng.randn()
                }
            })
            .collect();
        out.push((format!("plain {n}"), plain));
        out.push((format!("wide {n}"), wide));
        out.push((format!("special {n}"), odd));
    }
    out
}

/// The bits with every NaN one value: a sum of several NaNs is a NaN of the hardware's choosing.
fn value(x: f64) -> u64 {
    if x.is_nan() {
        0x7ff8_0000_0000_0000
    } else {
        x.to_bits()
    }
}

#[test]
fn the_sequential_sum_is_a_plain_loops() {
    let mut differs = false;
    for (name, a) in corpora() {
        let want = a.iter().fold(0.0, |total, &x| total + x);
        let n = a.len();
        let column = MatD::create(a.clone(), n, 1);
        assert_eq!(value(column.sumSequential()), value(want), "{name}");
        assert_eq!(value(column.sum_sequential()), value(want), "{name}");
        let view = MatD::create(a.clone(), 1, n).T();
        assert_eq!(value(view.sumSequential()), value(want), "view {name}");
        let padded: Vec<f64> = [0.5].iter().chain(&a).copied().collect();
        let window = MatD::create(padded, n + 1, 1).slice(1..i64::try_from(n + 1).unwrap(), 0..1);
        assert_eq!(value(window.sumSequential()), value(want), "slice {name}");
        differs |= value(column.sum()) != value(want);
    }
    assert!(
        differs,
        "the corpus never separates the sequential sum from sum"
    );
    assert_eq!(MatD::create(vec![], 0, 3).sumSequential().to_bits(), 0);
    assert_eq!(
        MatD::create(vec![-0.0, -0.0], 1, 2)
            .sumSequential()
            .to_bits(),
        0
    );
}

#[test]
fn the_sequential_sum_of_floats_and_decimals_is_their_fold() {
    let floats: Vec<f32> = (0..1000).map(|i| (i as f32).sin() * 1e3).collect();
    let want = floats.iter().fold(0.0f32, |total, &x| total + x);
    let m = MatF::create(floats, 25, 40);
    assert_eq!(m.sumSequential().to_bits(), want.to_bits());
    assert_eq!(m.T().sumSequential(), m.T().sum());
    let decimals = MatB::create(["1", "2", "3", "4"].map(Big::parse).to_vec(), 2, 2);
    assert_eq!(decimals.sumSequential(), Big::parse("10"));
    assert_eq!(decimals.T().sumSequential(), decimals.sum());
}
