//! fdlibm's elementary functions, operation for operation: each equals Java's `StrictMath`
//! counterpart TO THE BIT, so the Scala twin's is `StrictMath` itself and a result is the same
//! on every platform. Each is under one ulp from the true value.
//!
//! [`crate::np`] offers them under NumPy's names (`log`, `log1p`, `exp`, `expm1`).

pub use crate::numpy_rng::ln_1p_strict;

/// THE READERS' natural log: fdlibm's `__ieee754_log`, operation for operation in both twins and
/// equal to Java's `StrictMath.log` TO THE BIT, so a statistic of a finished path is the same
/// bits in both. Under one ulp from the true log, and total as the platform log is: NaN below 0
/// and for NaN, -inf at +-0, +inf at +inf. `ln_det` stays the simulation's log: a path is a
/// function of its bits.
#[must_use]
#[inline]
pub fn ln_strict(x: f64) -> f64 {
    // fdlibm's constants, as BIT PATTERNS so the twins' are identical by inspection
    const LN2_HI: f64 = f64::from_bits(0x3FE6_2E42_FEE0_0000);
    const LN2_LO: f64 = f64::from_bits(0x3DEA_39EF_3579_3C76);
    const TWO54: f64 = f64::from_bits(0x4350_0000_0000_0000);
    const THIRD: f64 = f64::from_bits(0x3FD5_5555_5555_5555);
    const LG1: f64 = f64::from_bits(0x3FE5_5555_5555_5593);
    const LG2: f64 = f64::from_bits(0x3FD9_9999_9997_FA04);
    const LG3: f64 = f64::from_bits(0x3FD2_4924_9422_9359);
    const LG4: f64 = f64::from_bits(0x3FCC_71C5_1D8E_78AF);
    const LG5: f64 = f64::from_bits(0x3FC7_4664_96CB_03DE);
    const LG6: f64 = f64::from_bits(0x3FC3_9A09_D078_C69F);
    const LG7: f64 = f64::from_bits(0x3FC2_F112_DF3E_5244);
    const SIGN: u64 = 0x8000_0000_0000_0000;
    let raw = x.to_bits();
    if raw & !SIGN == 0 {
        return f64::NEG_INFINITY;
    }
    if raw & SIGN != 0 {
        return f64::NAN;
    }
    if (raw >> 52) == 0x7ff {
        return x + x;
    }
    // a subnormal is scaled by 2^54 first, so the exponent field below is a normal's
    let sub = (raw >> 52) == 0;
    let bits = if sub { (x * TWO54).to_bits() } else { raw };
    // the high word's 20 mantissa bits and the unbiased exponent, both exact in an i64
    let hx = ((bits >> 32) & 0x000f_ffff).cast_signed();
    let k0 = ((bits >> 52) & 0x7ff).cast_signed() - 1023 - if sub { 54 } else { 0 };
    // i is 2^20 where the mantissa is past sqrt(2), which halves it into [sqrt(1/2), sqrt(2))
    let i = (hx + 0x95f64) & 0x10_0000;
    let high = (hx | (i ^ 0x3ff0_0000)).cast_unsigned();
    let m = f64::from_bits((high << 32) | (bits & 0xffff_ffff));
    let k = k0 + (i >> 20);
    let dk = k as f64;
    let f = m - 1.0;
    if (0x000f_ffff & (2 + hx)) < 3 {
        // |f| < 2^-20
        if f == 0.0 {
            return if k == 0 {
                0.0
            } else {
                dk * LN2_HI + dk * LN2_LO
            };
        }
        let r = f * f * (0.5 - THIRD * f);
        return if k == 0 {
            f - r
        } else {
            dk * LN2_HI - ((r - dk * LN2_LO) - f)
        };
    }
    let s = f / (2.0 + f);
    let z = s * s;
    let w = z * z;
    let t1 = w * (LG2 + w * (LG4 + w * LG6));
    let t2 = z * (LG1 + w * (LG3 + w * (LG5 + w * LG7)));
    let r = t2 + t1;
    if ((hx - 0x6147a) | (0x6b851 - hx)) > 0 {
        let hfsq = 0.5 * f * f;
        if k == 0 {
            f - (hfsq - s * (hfsq + r))
        } else {
            dk * LN2_HI - ((hfsq - (s * (hfsq + r) + dk * LN2_LO)) - f)
        }
    } else if k == 0 {
        f - s * (f - r)
    } else {
        dk * LN2_HI - ((s * (f - r) - dk * LN2_LO) - f)
    }
}

/// The high 32 bits of `x`.
fn high_word(x: f64) -> u32 {
    (x.to_bits() >> 32) as u32
}

/// `x` with `k` added to its binary exponent field: fdlibm's `__HI(y) += k << 20`.
fn add_to_exponent(x: f64, k: i32) -> f64 {
    let hi = high_word(x).wrapping_add((k << 20) as u32);
    f64::from_bits((u64::from(hi) << 32) | (x.to_bits() & 0xFFFF_FFFF))
}

const HUGE: f64 = 1.0e300;
const LN2_HI: f64 = f64::from_bits(0x3FE6_2E42_FEE0_0000);
const LN2_LO: f64 = f64::from_bits(0x3DEA_39EF_3579_3C76);
const INV_LN2: f64 = f64::from_bits(0x3FF7_1547_652B_82FE);
const OVERFLOW_ABOVE: f64 = f64::from_bits(0x4086_2E42_FEFA_39EF);

/// The deterministic e^x: fdlibm's `__ieee754_exp`, equal to Java's `StrictMath.exp` TO THE BIT.
/// Total as the platform call is: NaN for NaN, +inf past the largest double, 0 below the least
/// subnormal.
#[must_use]
#[inline]
pub fn exp_strict(x: f64) -> f64 {
    const TWO_M1000: f64 = f64::from_bits(0x0170_0000_0000_0000);
    const UNDERFLOW_BELOW: f64 = f64::from_bits(0xC087_4910_D52D_3051);
    const P1: f64 = f64::from_bits(0x3FC5_5555_5555_553E);
    const P2: f64 = f64::from_bits(0xBF66_C16C_16BE_BD93);
    const P3: f64 = f64::from_bits(0x3F11_566A_AF25_DE2C);
    const P4: f64 = f64::from_bits(0xBEBB_BD41_C5D2_6BF1);
    const P5: f64 = f64::from_bits(0x3E66_3769_72BE_A4D0);

    let negative = x.is_sign_negative();
    let hx = high_word(x) & 0x7FFF_FFFF;
    if hx >= 0x4086_2E42 {
        if hx >= 0x7FF0_0000 {
            return if x.is_nan() {
                x + x
            } else if negative {
                0.0
            } else {
                x
            };
        }
        if x > OVERFLOW_ABOVE {
            return HUGE * HUGE;
        }
        if x < UNDERFLOW_BELOW {
            return TWO_M1000 * TWO_M1000;
        }
    }
    let (mut r, mut hi, mut lo, mut k) = (x, 0.0_f64, 0.0_f64, 0_i32);
    if hx > 0x3FD6_2E42 {
        if hx < 0x3FF0_A2B2 {
            (hi, lo, k) = if negative {
                (x + LN2_HI, -LN2_LO, -1)
            } else {
                (x - LN2_HI, LN2_LO, 1)
            };
        } else {
            k = (INV_LN2 * x + if negative { -0.5 } else { 0.5 }) as i32;
            let t = f64::from(k);
            hi = x - t * LN2_HI;
            lo = t * LN2_LO;
        }
        r = hi - lo;
    } else if hx < 0x3E30_0000 && HUGE + x > 1.0 {
        return 1.0 + x;
    }
    let t = r * r;
    let c = r - t * (P1 + t * (P2 + t * (P3 + t * (P4 + t * P5))));
    if k == 0 {
        return 1.0 - ((r * c) / (c - 2.0) - r);
    }
    let y = 1.0 - ((lo - (r * c) / (2.0 - c)) - hi);
    if k >= -1021 {
        add_to_exponent(y, k)
    } else {
        add_to_exponent(y, k + 1000) * TWO_M1000
    }
}

/// The deterministic e^x - 1: fdlibm's `expm1`, equal to Java's `StrictMath.expm1` TO THE BIT.
/// Total as the platform call is: NaN for NaN, +inf past the largest double, -1 at -inf, a zero
/// returned with its sign.
#[must_use]
#[inline]
pub fn exp_m1_strict(x: f64) -> f64 {
    const TINY: f64 = 1.0e-300;
    const Q1: f64 = f64::from_bits(0xBFA1_1111_1111_10F4);
    const Q2: f64 = f64::from_bits(0x3F5A_01A0_19FE_5585);
    const Q3: f64 = f64::from_bits(0xBF14_CE19_9EAA_DBB7);
    const Q4: f64 = f64::from_bits(0x3ED0_CFCA_86E6_5239);
    const Q5: f64 = f64::from_bits(0xBE8A_FDB7_6E09_C32D);

    let negative = x.is_sign_negative();
    let hx = high_word(x) & 0x7FFF_FFFF;
    if hx >= 0x4043_687A {
        if hx >= 0x4086_2E42 {
            if hx >= 0x7FF0_0000 {
                return if x.is_nan() {
                    x + x
                } else if negative {
                    -1.0
                } else {
                    x
                };
            }
            if x > OVERFLOW_ABOVE {
                return HUGE * HUGE;
            }
        }
        if negative && x + TINY < 0.0 {
            return TINY - 1.0;
        }
    }
    let (mut r, mut c, mut k) = (x, 0.0_f64, 0_i32);
    if hx > 0x3FD6_2E42 {
        let (hi, lo);
        if hx < 0x3FF0_A2B2 {
            (hi, lo, k) = if negative {
                (x + LN2_HI, -LN2_LO, -1)
            } else {
                (x - LN2_HI, LN2_LO, 1)
            };
        } else {
            k = (INV_LN2 * x + if negative { -0.5 } else { 0.5 }) as i32;
            let t = f64::from(k);
            hi = x - t * LN2_HI;
            lo = t * LN2_LO;
        }
        r = hi - lo;
        c = (hi - r) - lo;
    } else if hx < 0x3C90_0000 {
        let t = HUGE + x;
        return x - (t - (HUGE + x));
    }
    let hfx = 0.5 * r;
    let hxs = r * hfx;
    let r1 = 1.0 + hxs * (Q1 + hxs * (Q2 + hxs * (Q3 + hxs * (Q4 + hxs * Q5))));
    let t = 3.0 - r1 * hfx;
    let mut e = hxs * ((r1 - t) / (6.0 - r * t));
    if k == 0 {
        return r - (r * e - hxs);
    }
    e = r * (e - c) - c;
    e -= hxs;
    if k == -1 {
        return 0.5 * (r - e) - 0.5;
    }
    if k == 1 {
        return if r < -0.25 {
            -2.0 * (e - (r + 0.5))
        } else {
            1.0 + 2.0 * (r - e)
        };
    }
    if k <= -2 || k > 56 {
        return add_to_exponent(1.0 - (e - r), k) - 1.0;
    }
    if k < 20 {
        // 1 - 2^-k
        let t = f64::from_bits(u64::from(0x3FF0_0000_u32 - (0x0020_0000_u32 >> k)) << 32);
        add_to_exponent(t - (e - r), k)
    } else {
        // 2^-k
        let t = f64::from_bits(u64::from(((0x3FF - k) << 20) as u32) << 32);
        add_to_exponent((r - (e + t)) + 1.0, k)
    }
}

#[cfg(test)]
mod tests {
    use super::exp_m1_strict;
    use super::exp_strict;

    /// Both against `test-data/fdlibm-parity`, `StrictMath`'s results at the same inputs:
    /// `uni.data.NpSuite` holds the fixture's lines to `StrictMath` itself.
    #[test]
    fn exp_and_expm1_reproduce_the_shared_fixture() {
        let text = std::fs::read_to_string(concat!(
            env!("CARGO_MANIFEST_DIR"),
            "/../test-data/fdlibm-parity/strictmath-reference.txt"
        ))
        .unwrap();
        let mut seen = 0;
        for line in text
            .lines()
            .filter(|l| !l.starts_with('#') && !l.trim().is_empty())
        {
            let field: Vec<&str> = line.split_whitespace().collect();
            let x = f64::from_bits(u64::from_str_radix(field[1], 16).unwrap());
            let got = match field[0] {
                "exp" => exp_strict(x),
                "expm1" => exp_m1_strict(x),
                other => panic!("unknown function {other}"),
            };
            if field[2] == "nan" {
                assert!(
                    got.is_nan(),
                    "{}({x}) = {got}, NaN in the fixture",
                    field[0]
                );
            } else {
                let want = u64::from_str_radix(field[2], 16).unwrap();
                assert_eq!(
                    got.to_bits(),
                    want,
                    "{}({x:e}) = {:#018X}",
                    field[0],
                    got.to_bits()
                );
            }
            seen += 1;
        }
        assert_eq!(seen, 12_000);
    }
}
