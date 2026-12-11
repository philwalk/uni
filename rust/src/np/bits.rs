//! NumPy's bit functions: `packbits` and `unpackbits` in either bit order, and `bitwise_count`.

use super::cheap;
#[cfg(target_arch = "x86_64")]
use super::has_avx2;

/// Which bit of a byte the first flag takes in [`packbits_order`] and [`unpackbits_order`]:
/// NumPy's `bitorder`. `"big"` and `"little"` convert.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum BitOrder {
    /// The high bit first.
    Big,
    /// The low bit first.
    Little,
}

impl BitOrder {
    /// The bit of its byte that flag `i` of eight takes.
    const fn place(self, i: usize) -> usize {
        match self {
            Self::Big => 7 - i,
            Self::Little => i,
        }
    }
}

impl From<&str> for BitOrder {
    /// # Panics
    /// On any text but `big` or `little`.
    fn from(bitorder: &str) -> Self {
        assert!(
            bitorder == "big" || bitorder == "little",
            "bitorder must be \"big\" or \"little\", got {bitorder:?}"
        );
        if bitorder == "big" {
            Self::Big
        } else {
            Self::Little
        }
    }
}

/// `np.packbits(bits)`: eight flags a byte, the first in the high bit, the last byte padded with
/// zeros.
pub fn packbits(bits: &[bool]) -> Vec<u8> {
    packbits_order(bits, BitOrder::Big)
}

/// `np.packbits(bits, bitorder=bitorder)`: eight flags a byte, the first in the high bit
/// (`"big"`) or the low bit (`"little"`), the last byte padded with zeros.
pub fn packbits_order(bits: &[bool], bitorder: impl Into<BitOrder>) -> Vec<u8> {
    let bitorder = bitorder.into();
    let mut out = vec![0; bits.len().div_ceil(8)];
    #[cfg(target_arch = "x86_64")]
    let done = if has_avx2() {
        let done = bits.len() - bits.len() % 32;
        // SAFETY: the processor has AVX2
        unsafe { pack_avx2(&bits[..done], bitorder == BitOrder::Big, &mut out) };
        done
    } else {
        0
    };
    #[cfg(not(target_arch = "x86_64"))]
    let done = 0;
    // A multiplier that gathers the low bit of each of a word's eight bytes into its top byte,
    // the first byte's in the top bit (`Big`) or in the eighth from the top (`Little`).
    let gather: u64 = match bitorder {
        BitOrder::Big => 0x8040_2010_0804_0201,
        BitOrder::Little => 0x0102_0408_1020_4080,
    };
    let pack = |places: [u8; 8]| (u64::from_le_bytes(places).wrapping_mul(gather) >> 56) as u8;
    let whole = bits[done..].chunks_exact(8);
    let tail = whole.remainder();
    let (bytes, last) = out[done / 8..].split_at_mut(whole.len());
    for (byte, chunk) in bytes.iter_mut().zip(whole) {
        *byte = pack(std::array::from_fn(|i| u8::from(chunk[i])));
    }
    if let Some(byte) = last.first_mut() {
        *byte = pack(std::array::from_fn(|i| {
            u8::from(tail.get(i).copied().unwrap_or(false))
        }));
    }
    out
}

/// The first bytes of [`packbits_order`], from whole runs of 32 flags: a flag's byte (0 or 1)
/// shifted into its high bit, the 32 high bits gathered as one word, a flag a bit from the low
/// end; for the high bit first each eight bytes are turned round before.
#[cfg(target_arch = "x86_64")]
#[target_feature(enable = "avx2")]
fn pack_avx2(bits: &[bool], high_first: bool, out: &mut [u8]) {
    use std::arch::x86_64::_mm256_loadu_si256;
    use std::arch::x86_64::_mm256_movemask_epi8;
    use std::arch::x86_64::_mm256_setr_epi8;
    use std::arch::x86_64::_mm256_shuffle_epi8;
    use std::arch::x86_64::_mm256_slli_epi16;
    let turn = _mm256_setr_epi8(
        7, 6, 5, 4, 3, 2, 1, 0, 15, 14, 13, 12, 11, 10, 9, 8, 7, 6, 5, 4, 3, 2, 1, 0, 15, 14, 13,
        12, 11, 10, 9, 8,
    );
    for (flags, bytes) in bits.chunks_exact(32).zip(out.chunks_exact_mut(4)) {
        // SAFETY: the 32 flags are 32 bytes
        let v = unsafe { _mm256_loadu_si256(flags.as_ptr().cast()) };
        let v = if high_first {
            _mm256_shuffle_epi8(v, turn)
        } else {
            v
        };
        bytes.copy_from_slice(&_mm256_movemask_epi8(_mm256_slli_epi16::<7>(v)).to_le_bytes());
    }
}

/// The eight flags of every byte, in `bitorder`.
const fn flag_table(bitorder: BitOrder) -> [[bool; 8]; 256] {
    let mut table = [[false; 8]; 256];
    let mut byte = 0;
    while byte < 256 {
        let mut i = 0;
        while i < 8 {
            table[byte][i] = (byte >> bitorder.place(i)) & 1 != 0;
            i += 1;
        }
        byte += 1;
    }
    table
}

static FLAGS_BIG: [[bool; 8]; 256] = flag_table(BitOrder::Big);
static FLAGS_LITTLE: [[bool; 8]; 256] = flag_table(BitOrder::Little);

/// `np.unpackbits(bytes)`: eight flags from each byte, high bit first.
pub fn unpackbits(bytes: &[u8]) -> Vec<bool> {
    unpackbits_order(bytes, BitOrder::Big)
}

/// `np.unpackbits(bytes, bitorder=bitorder)`: eight flags from each byte, high bit first
/// (`"big"`) or low bit first (`"little"`). Low bit first on [`view_u8`](super::view_u8) of 64-bit words gives
/// flag `k` from bit `k % 64` of word `k / 64`.
pub fn unpackbits_order(bytes: &[u8], bitorder: impl Into<BitOrder>) -> Vec<bool> {
    let table = match bitorder.into() {
        BitOrder::Big => &FLAGS_BIG,
        BitOrder::Little => &FLAGS_LITTLE,
    };
    let flags: Vec<[bool; 8]> = bytes.iter().map(|&byte| table[usize::from(byte)]).collect();
    flags.into_flattened()
}

/// `np.unpackbits(bytes, count=count)`: the first `count` flags, padded with `false`.
pub fn unpackbits_n(bytes: &[u8], count: usize) -> Vec<bool> {
    let mut bits = unpackbits(bytes);
    bits.resize(count, false);
    bits
}

/// `np.unpackbits(m, axis=1, bitorder=bitorder)`: the flags of each row of a byte matrix, one
/// row of flags for each row of bytes.
pub fn unpackbits_rows<R: AsRef<[u8]>>(
    rows: &[R],
    bitorder: impl Into<BitOrder>,
) -> Vec<Vec<bool>> {
    let bitorder = bitorder.into();
    rows.iter()
        .map(|row| unpackbits_order(row.as_ref(), bitorder))
        .collect()
}

/// An integer whose set bits [`bitwise_count`] counts.
pub trait Bits: Copy + Sync {
    /// The number of set bits.
    fn ones(self) -> u8;
}

macro_rules! bits {
    ($($t:ty),*) => {$(
        impl Bits for $t {
            #[expect(clippy::cast_possible_truncation, reason = "at most 128 bits are set")]
            fn ones(self) -> u8 {
                self.count_ones() as u8
            }
        }
    )*};
}
bits!(u8, u16, u32, u64, u128, usize);

/// `np.bitwise_count(x)`: the number of set bits in each element, a byte as NumPy's `uint8`.
pub fn bitwise_count<T: Bits>(x: &[T]) -> Vec<u8> {
    cheap(x, Bits::ones)
}
