//! The two kernels of the bidiagonalisation's fused pass, on `N` equally long columns at once:
//! AVX2 where the processor has it, else the same additions in the same order on scalars, so the
//! same bits either way.

/// For each of the `N` columns, `col −= f·w`, then returns `v · col`: each product over two
/// 4-lane running sums by 8-element blocks, the rest added one by one.
#[inline(always)]
pub(super) fn update_dot<const AVX2: bool, const N: usize>(
    cols: &mut [&mut [f64]; N],
    f: [f64; N],
    w: &[f64],
    v: &[f64],
) -> [f64; N] {
    #[cfg(target_arch = "x86_64")]
    if AVX2 {
        // SAFETY: `AVX2` is set only on a processor that has it
        return unsafe { avx2::update_dot(cols, f, w, v) };
    }
    portable::update_dot(cols, f, w, v)
}

/// For each of the `N` columns, `col −= s·v`; then `gather += Σ r·col`, the terms added in column
/// order.
#[inline(always)]
pub(super) fn reflect_gather<const AVX2: bool, const N: usize>(
    cols: &mut [&mut [f64]; N],
    s: [f64; N],
    v: &[f64],
    r: [f64; N],
    gather: &mut [f64],
) {
    #[cfg(target_arch = "x86_64")]
    if AVX2 {
        // SAFETY: `AVX2` is set only on a processor that has it
        return unsafe { avx2::reflect_gather(cols, s, v, r, gather) };
    }
    portable::reflect_gather(cols, s, v, r, gather);
}

#[cfg(target_arch = "x86_64")]
mod avx2 {
    use std::arch::x86_64::__m256d;
    use std::arch::x86_64::_mm_add_pd;
    use std::arch::x86_64::_mm_add_sd;
    use std::arch::x86_64::_mm_cvtsd_f64;
    use std::arch::x86_64::_mm_unpackhi_pd;
    use std::arch::x86_64::_mm256_add_pd;
    use std::arch::x86_64::_mm256_castpd256_pd128;
    use std::arch::x86_64::_mm256_extractf128_pd;
    use std::arch::x86_64::_mm256_loadu_pd;
    use std::arch::x86_64::_mm256_mul_pd;
    use std::arch::x86_64::_mm256_set1_pd;
    use std::arch::x86_64::_mm256_setzero_pd;
    use std::arch::x86_64::_mm256_storeu_pd;
    use std::arch::x86_64::_mm256_sub_pd;

    use super::portable;

    /// The lanes of `a + b` summed as [`portable::hsum`] sums them.
    #[target_feature(enable = "avx2")]
    fn hsum(a: __m256d, b: __m256d) -> f64 {
        let s = _mm256_add_pd(a, b);
        let q = _mm_add_pd(_mm256_castpd256_pd128(s), _mm256_extractf128_pd::<1>(s));
        _mm_cvtsd_f64(_mm_add_sd(q, _mm_unpackhi_pd(q, q)))
    }

    /// [`super::update_dot`] in 256-bit registers.
    #[target_feature(enable = "avx2")]
    #[inline]
    pub(super) fn update_dot<const N: usize>(
        cols: &mut [&mut [f64]; N],
        f: [f64; N],
        w: &[f64],
        v: &[f64],
    ) -> [f64; N] {
        let len = cols[0].len();
        let (w, v) = (&w[..len], &v[..len]);
        let mut cols: [&mut [f64]; N] = cols.each_mut().map(|c| &mut c[..len]);
        let fv: [__m256d; N] = f.map(|x| _mm256_set1_pd(x));
        let mut acc = [[_mm256_setzero_pd(); 2]; N];
        let blocks = len - len % 8;
        for t in (0..blocks).step_by(8) {
            for (h, at) in [t, t + 4].into_iter().enumerate() {
                // SAFETY: at + 4 <= len, and every slice here is len long
                let (wv, vv) = unsafe {
                    (
                        _mm256_loadu_pd(w.as_ptr().add(at)),
                        _mm256_loadu_pd(v.as_ptr().add(at)),
                    )
                };
                for ((col, &fc), sums) in cols.iter_mut().zip(&fv).zip(acc.iter_mut()) {
                    let p = col.as_mut_ptr();
                    // SAFETY: as above
                    let x =
                        unsafe { _mm256_sub_pd(_mm256_loadu_pd(p.add(at)), _mm256_mul_pd(fc, wv)) };
                    // SAFETY: as above
                    unsafe { _mm256_storeu_pd(p.add(at), x) };
                    sums[h] = _mm256_add_pd(sums[h], _mm256_mul_pd(vv, x));
                }
            }
        }
        let mut out = acc.map(|[a, b]| hsum(a, b));
        for ((col, &fc), sum) in cols.iter_mut().zip(&f).zip(out.iter_mut()) {
            portable::update_tail(&mut col[blocks..], fc, &w[blocks..], &v[blocks..], sum);
        }
        out
    }

    /// [`super::reflect_gather`] in 256-bit registers.
    #[target_feature(enable = "avx2")]
    #[inline]
    pub(super) fn reflect_gather<const N: usize>(
        cols: &mut [&mut [f64]; N],
        s: [f64; N],
        v: &[f64],
        r: [f64; N],
        gather: &mut [f64],
    ) {
        let len = cols[0].len();
        let (v, gather) = (&v[..len], &mut gather[..len]);
        let mut cols: [&mut [f64]; N] = cols.each_mut().map(|c| &mut c[..len]);
        let (sv, rv) = (s.map(|x| _mm256_set1_pd(x)), r.map(|x| _mm256_set1_pd(x)));
        let blocks = len - len % 4;
        for t in (0..blocks).step_by(4) {
            // SAFETY: t + 4 <= len, and every slice here is len long
            let vv = unsafe { _mm256_loadu_pd(v.as_ptr().add(t)) };
            let mut sum = _mm256_setzero_pd();
            for (c, ((col, &sc), &rc)) in cols.iter_mut().zip(&sv).zip(&rv).enumerate() {
                let p = col.as_mut_ptr();
                // SAFETY: as above
                let x = unsafe { _mm256_sub_pd(_mm256_loadu_pd(p.add(t)), _mm256_mul_pd(sc, vv)) };
                // SAFETY: as above
                unsafe { _mm256_storeu_pd(p.add(t), x) };
                let term = _mm256_mul_pd(rc, x);
                sum = if c == 0 {
                    term
                } else {
                    _mm256_add_pd(sum, term)
                };
            }
            let g = gather.as_mut_ptr();
            // SAFETY: as above
            unsafe { _mm256_storeu_pd(g.add(t), _mm256_add_pd(_mm256_loadu_pd(g.add(t)), sum)) };
        }
        let mut tails: [&mut [f64]; N] = cols.map(|c| &mut c[blocks..]);
        portable::reflect_gather(&mut tails, s, &v[blocks..], r, &mut gather[blocks..]);
    }
}

mod portable {
    /// Four lanes of a 256-bit register.
    type Lanes = [f64; 4];

    /// The lanes of `a + b` summed: the low half added to the high half, then the two sums.
    #[inline(always)]
    pub(super) fn hsum(a: Lanes, b: Lanes) -> f64 {
        let s = [a[0] + b[0], a[1] + b[1], a[2] + b[2], a[3] + b[3]];
        (s[0] + s[2]) + (s[1] + s[3])
    }

    /// [`super::update_dot`] on scalars.
    #[inline(always)]
    pub(super) fn update_dot<const N: usize>(
        cols: &mut [&mut [f64]; N],
        f: [f64; N],
        w: &[f64],
        v: &[f64],
    ) -> [f64; N] {
        let len = cols[0].len();
        let (w, v) = (&w[..len], &v[..len]);
        let blocks = len - len % 8;
        let mut out = [0.0; N];
        for ((col, &fc), sum) in cols.iter_mut().zip(&f).zip(out.iter_mut()) {
            let col = &mut col[..len];
            let mut acc: [Lanes; 2] = [[0.0; 4]; 2];
            let quads = col[..blocks]
                .as_chunks_mut::<4>()
                .0
                .iter_mut()
                .zip(w[..blocks].as_chunks::<4>().0)
                .zip(v[..blocks].as_chunks::<4>().0);
            for (q, ((cq, wq), vq)) in quads.enumerate() {
                for (((x, a), b), s) in cq.iter_mut().zip(wq).zip(vq).zip(acc[q % 2].iter_mut()) {
                    *x -= fc * a;
                    *s += b * *x;
                }
            }
            *sum = hsum(acc[0], acc[1]);
            update_tail(&mut col[blocks..], fc, &w[blocks..], &v[blocks..], sum);
        }
        out
    }

    /// `col −= f·w` and `sum += v · col`, an element at a time.
    #[inline(always)]
    pub(super) fn update_tail(col: &mut [f64], f: f64, w: &[f64], v: &[f64], sum: &mut f64) {
        for ((x, a), b) in col.iter_mut().zip(w).zip(v) {
            *x -= f * a;
            *sum += b * *x;
        }
    }

    /// [`super::reflect_gather`] on scalars.
    #[inline(always)]
    pub(super) fn reflect_gather<const N: usize>(
        cols: &mut [&mut [f64]; N],
        s: [f64; N],
        v: &[f64],
        r: [f64; N],
        gather: &mut [f64],
    ) {
        let len = cols[0].len();
        for (t, (&a, g)) in v[..len].iter().zip(gather[..len].iter_mut()).enumerate() {
            let mut sum = 0.0;
            for (c, ((col, &sc), &rc)) in cols.iter_mut().zip(&s).zip(&r).enumerate() {
                let x = col[t] - sc * a;
                col[t] = x;
                sum = if c == 0 { rc * x } else { sum + rc * x };
            }
            *g += sum;
        }
    }
}

#[cfg(all(test, target_arch = "x86_64"))]
mod tests {
    use super::reflect_gather;
    use super::update_dot;
    use crate::np::has_avx2;

    /// Columns `len` long whose magnitudes differ enough that any change of order would show.
    fn columns<const N: usize>(rng: &mut crate::NumPyRng, len: usize) -> [Vec<f64>; N] {
        std::array::from_fn(|_| {
            (0..len)
                .map(|_| rng.randn() * 10f64.powi(rng.integers(0, 12) as i32 - 6))
                .collect()
        })
    }

    fn bits(x: &[f64]) -> Vec<u64> {
        x.iter().map(|v| v.to_bits()).collect()
    }

    /// Both kernels on `N` columns, AVX2's and the scalar one, to the same bits.
    fn same_bits<const N: usize>(rng: &mut crate::NumPyRng, len: usize) {
        let [w, v, gather] = columns::<3>(rng, len);
        let start = columns::<N>(rng, len);
        let f: [f64; N] = std::array::from_fn(|_| rng.randn());
        let r: [f64; N] = std::array::from_fn(|_| rng.randn());
        let run = |avx2: bool| {
            let mut cols = start.clone();
            let mut g = gather.clone();
            let mut refs = cols.each_mut().map(|c| c.as_mut_slice());
            let (dots, ()) = if avx2 {
                let dots = update_dot::<true, N>(&mut refs, f, &w, &v);
                (dots, reflect_gather::<true, N>(&mut refs, f, &v, r, &mut g))
            } else {
                let dots = update_dot::<false, N>(&mut refs, f, &w, &v);
                (
                    dots,
                    reflect_gather::<false, N>(&mut refs, f, &v, r, &mut g),
                )
            };
            (bits(&dots), cols.map(|c| bits(&c)), bits(&g))
        };
        assert_eq!(run(true), run(false), "{N} columns {len} long");
    }

    /// The AVX2 kernels give the scalar kernels' bits on one, two and four columns of every length
    /// to 40, and of 300.
    #[test]
    fn the_avx2_kernels_are_the_scalar_ones_to_the_bit() {
        if !has_avx2() {
            return;
        }
        let mut rng = crate::NumPyRng::new(20_261_213);
        for len in (0..=40).chain([300]) {
            same_bits::<1>(&mut rng, len);
            same_bits::<2>(&mut rng, len);
            same_bits::<4>(&mut rng, len);
        }
    }
}
