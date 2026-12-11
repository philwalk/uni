//! `MatD`'s sum, mean, variance and std against NumPy's own output in
//! `test-data/numpy-mat-parity/`, written by `py/gen_numpy_mat_reference.py`; the Scala twin's
//! `uni.data.MatNumpySuite` reads the same file.
//!
//! Every row carries NumPy's result on a view and on a contiguous copy of it. A matrix `MatD`
//! holds as that view must give the first, bit for bit; one `MatD` copied out must give the
//! second.

#![allow(
    non_snake_case,
    reason = "the port keeps Scala's method names so a caller can move between the two"
)]
#![allow(
    clippy::expect_used,
    clippy::panic,
    reason = "a missing or malformed fixture should abort the test loudly, not be handled"
)]

use std::fs;
use std::path::Path;

use uni::NumPyRng;
use uni::udata::MatD;

/// Must match the generator's.
const SEED: u64 = 20_261_210;
const EDGE: usize = 100_000;

fn corpus(n: usize) -> Vec<f64> {
    let mut rng = NumPyRng::new(SEED);
    (0..n).map(|_| rng.uniform(99.0, 101.0)).collect()
}

fn fnv(xs: &[f64]) -> u64 {
    xs.iter().fold(0xcbf2_9ce4_8422_2325_u64, |digest, x| {
        (digest ^ x.to_bits()).wrapping_mul(0x100_0000_01b3)
    })
}

fn word(hex: &str) -> u64 {
    u64::from_str_radix(hex, 16).unwrap_or_else(|e| panic!("bad word {hex}: {e}"))
}

fn view(base: &MatD, name: &str) -> MatD {
    let (r, c) = (base.rows() as i64, base.cols() as i64);
    match name {
        "full" => base.clone(),
        "T" => base.T(),
        "rows1" => base.slice(1..r, 0..c),
        "cols1" => base.slice(0..r, 1..c),
        "tail" => base.slice(1..r, 1..c),
        "head" => base.slice(0..r - 1, 0..c - 1),
        "Trows1" => base.T().slice(1..c, 0..r),
        "Tcols1" => base.T().slice(0..c, 1..r),
        "Ttail" => base.T().slice(1..c, 1..r),
        other => panic!("unknown view {other} in the fixture"),
    }
}

fn stat(m: &MatD, name: &str) -> f64 {
    match name {
        "sum" => m.sum(),
        "mean" => m.mean(),
        "var" => m.variance(),
        "std" => m.std(),
        other => panic!("unknown statistic {other} in the fixture"),
    }
}

#[test]
fn sum_mean_variance_and_std_are_numpys_own() {
    let path = Path::new(env!("CARGO_MANIFEST_DIR"))
        .join("../test-data/numpy-mat-parity/numpy-reference.txt");
    let text =
        fs::read_to_string(&path).unwrap_or_else(|e| panic!("cannot read {}: {e}", path.display()));
    let (mut all, mut rows, mut kept) = (Vec::new(), 0usize, 0usize);
    let mut base: Option<(String, MatD)> = None;
    for line in text.lines().filter(|l| !l.starts_with('#')) {
        let f: Vec<&str> = line.split(' ').collect();
        match f.as_slice() {
            ["corpus", n, head, tail] => {
                all = corpus(n.parse().expect("corpus size"));
                assert_eq!(
                    fnv(&all[..EDGE]),
                    word(head),
                    "the corpus is not the generator's"
                );
                assert_eq!(
                    fnv(&all[all.len() - EDGE..]),
                    word(tail),
                    "the corpus is not the generator's"
                );
            }
            [what, shape, layout, copy, native] => {
                if base.as_ref().is_none_or(|(held, _)| held != shape) {
                    let (r, c) = shape.split_once('x').expect("shape");
                    let (r, c): (usize, usize) =
                        (r.parse().expect("rows"), c.parse().expect("cols"));
                    base = Some((
                        (*shape).to_owned(),
                        MatD::create(all[..r * c].to_vec(), r, c),
                    ));
                }
                let m = view(&base.as_ref().expect("a base matrix").1, layout);
                let want = if m.isContiguous() { copy } else { native };
                assert_eq!(
                    stat(&m, what).to_bits(),
                    word(want),
                    "{what} of {shape} {layout}"
                );
                kept += usize::from(!m.isContiguous() && copy != native);
                rows += 1;
            }
            _ => panic!("unreadable fixture line: {line}"),
        }
    }
    assert!(rows > 600, "only {rows} rows in the fixture");
    assert!(
        kept > 40,
        "only {kept} rows where a kept view's result differs from its copy's"
    );
}
