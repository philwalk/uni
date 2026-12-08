//! PCG64 (XSL RR 128) behind NumPy's SeedSequence — a bit-exact port of
//! `src/main/scala/uni/data/NumPyRNG.scala`, which itself reproduces
//! `np.random.default_rng(seed)`.
//!
//! For the same seed this yields the same stream as the Scala implementation by
//! construction, not by tolerance: the seeding, the state advance and the output
//! function are integer arithmetic, and `next_f64` closes with a division by
//! 2^53, which is exact.
//!
//! `randn`'s tail branch draws through [`ln_1p_strict`] (fdlibm's `log1p`, `StrictMath.log1p` in
//! the Scala twin), so a tail draw is the same on every platform and in both twins. Its wedge
//! branch still calls the platform `exp`, accurate to within an ulp and not promised bit-identical.
//! Over six seeds and a million draws each the wedge's `exp` comparison never once
//! disagreed with the JVM's. That is the failure that would matter: it decides whether
//! to consume another draw, so a single disagreement desynchronizes the streams
//! permanently instead of perturbing one value.
//!
//! `tests/numpy_rng_parity.rs` pins all of this.
//!
//! The 128-bit state is a plain `u128`. The Scala version splits it across two
//! `Long`s and hand-rolls the wide multiply, because the JVM has no 128-bit
//! integer; there is nothing to gain by imitating that here.

mod ziggurat;

/// PCG64 multiplier: 0x2360ED051FC65DA4_4385DF649FCCF645.
const MULT: u128 = 0x2360_ED05_1FC6_5DA4_4385_DF64_9FCC_F645;

/// NumPy's default PCG64 generator, seeded through SeedSequence.
///
/// Not thread-safe and deliberately not `Sync`-friendly by design: bit-exact
/// reproducibility requires that one thread seed it and take every draw, the
/// same contract the Scala side documents on `Mat.globalRNG`.
#[derive(Debug, Clone)]
pub struct NumPyRng {
    state: u128,
    inc: u128,
    /// `next_bounded_u32` splits one 64-bit draw into two 32-bit halves, low
    /// half first, and carries the unused half here. So a bounded-int sequence
    /// only reproduces from a freshly seeded generator, and interleaving
    /// `next_bounded_u32` with the other methods consumes draws in an order
    /// that depends on this flag — again matching Scala.
    use_upper: bool,
    cached_raw: u64,
    /// What it was seeded from, and how many children it has spawned: [`Self::spawn`]
    /// derives each child's seeding from these, as NumPy's `SeedSequence` does.
    seed: u64,
    spawn_key: Vec<u64>,
    spawned: u64,
}

impl NumPyRng {
    /// Seeds exactly as `np.random.default_rng(seed)` does.
    ///
    /// Scala takes a `Long` and rejects negatives, so every seed below 2^63 has
    /// a one-to-one Scala counterpart; the range above that is reachable only
    /// from Rust and has no Scala equivalent to be compared against.
    #[must_use]
    pub fn new(seed: u64) -> Self {
        Self::keyed(seed, Vec::new())
    }

    /// Alias for [`Self::new`]. `np.random.default_rng(seed)`.
    #[must_use]
    pub fn default_rng(seed: u64) -> Self {
        Self::new(seed)
    }

    /// The generator of one unit of parallel work: seeds as
    /// `np.random.default_rng(np.random.SeedSequence(seed, spawn_key=(key,)))` does, which is
    /// child `key` of `SeedSequence(seed).spawn(n)`. Streams of different keys are unrelated,
    /// where `new(seed + key)` makes run 1's unit 0 the same stream as run 0's unit 1.
    #[must_use]
    pub fn with_key(seed: u64, key: u64) -> Self {
        Self::keyed(seed, vec![key])
    }

    /// `n` child generators with unrelated streams: NumPy's `rng.spawn(n)`. A later call
    /// continues the numbering, so no two children of one generator share a stream, and
    /// child `k` of a freshly seeded generator is [`Self::with_key`]`(seed, k)`.
    pub fn spawn(&mut self, n: usize) -> Vec<Self> {
        let first = self.spawned;
        self.spawned += n as u64;
        (first..self.spawned)
            .map(|k| {
                let mut key = self.spawn_key.clone();
                key.push(k);
                Self::keyed(self.seed, key)
            })
            .collect()
    }

    fn keyed(seed: u64, spawn_key: Vec<u64>) -> Self {
        let mut entropy = entropy_words(seed);
        if !spawn_key.is_empty() {
            // NumPy pads the seed's words to the pool before appending the spawn key's.
            entropy.resize(POOL_SIZE, 0);
            entropy.extend(spawn_key.iter().flat_map(|&k| entropy_words(k)));
        }
        let (state, inc) = initial_state(&entropy);
        Self {
            state,
            inc,
            use_upper: false,
            cached_raw: 0,
            seed,
            spawn_key,
            spawned: 0,
        }
    }

    /// LCG advance of the 128-bit state.
    fn step(&mut self) {
        self.state = self.state.wrapping_mul(MULT).wrapping_add(self.inc);
    }

    /// XSL RR output: xor-fold the state to 64 bits, then rotate right by the
    /// state's top 6 bits.
    fn output(&self) -> u64 {
        // Both truncations are the algorithm: the fold to 64 bits, and a
        // rotation count that `rotate_right` reduces modulo 64 anyway.
        let xored = ((self.state >> 64) as u64) ^ (self.state as u64);
        xored.rotate_right((self.state >> 122) as u32)
    }

    /// Next raw 64-bit draw — the unit every other method is built from.
    pub fn next_u64(&mut self) -> u64 {
        self.step();
        self.output()
    }

    /// Low 32 bits of the next draw, reinterpreted as signed.
    ///
    /// Matches Scala's `nextInt()`, which is `nextLong().toInt`. Note the Scala
    /// comment there claims the *upper* 32 bits; the code takes the lower, and
    /// the code is what the fixtures pin.
    pub fn next_i32(&mut self) -> i32 {
        self.next_u64() as i32
    }

    /// Uniform in [0, 1) from the top 53 bits of a draw.
    ///
    /// Exact in both languages: a 53-bit integer converts to `f64` without
    /// rounding, and 2^53 is a power of two, so the division is too.
    pub fn next_f64(&mut self) -> f64 {
        (self.next_u64() >> 11) as f64 / 9_007_199_254_740_992.0
    }

    /// Alias for [`Self::next_f64`]. NumPy's `rng.random()`.
    pub fn random(&mut self) -> f64 {
        self.next_f64()
    }

    /// `size` draws of [`Self::next_f64`]: NumPy's `rng.random(size)`.
    pub fn random_n(&mut self, size: usize) -> Vec<f64> {
        (0..size).map(|_| self.next_f64()).collect()
    }

    /// Uniform in [`low`, `high`).
    pub fn uniform(&mut self, low: f64, high: f64) -> f64 {
        low + self.next_f64() * (high - low)
    }

    /// Uniform integer in [0, `bound`) via Lemire's 32-bit multiply-shift.
    ///
    /// This is the biased fast form, without Lemire's rejection step, so its stream leaves
    /// NumPy's on about `bound` draws in 2^32. [`Self::integers`] is NumPy's.
    ///
    /// # Panics
    /// If `bound` is zero, mirroring the Scala `require(bound > 0)`.
    pub fn next_bounded_u32(&mut self, bound: u32) -> u32 {
        assert!(bound > 0, "bound must be positive");
        // Both factors are under 2^32, so the product cannot overflow u64, and
        // its high half fits u32 by construction.
        ((u64::from(self.next_u32()) * u64::from(bound)) >> 32) as u32
    }

    /// The next 32 bits. One 64-bit draw serves two calls, low half then high half, as
    /// NumPy's `next_uint32` buffers it; the unused half survives calls to the other methods.
    pub fn next_u32(&mut self) -> u32 {
        let half = if self.use_upper {
            (self.cached_raw >> 32) as u32
        } else {
            self.cached_raw = self.next_u64();
            self.cached_raw as u32
        };
        self.use_upper = !self.use_upper;
        half
    }

    /// Uniform in [0, `max`], unbiased: NumPy's Lemire multiply-shift with its rejection step,
    /// on 32-bit halves while `max` fits them and on whole draws beyond.
    fn bounded_inclusive(&mut self, max: u64) -> u64 {
        if max == 0 {
            return 0;
        }
        if max == u64::from(u32::MAX) {
            return u64::from(self.next_u32());
        }
        if max < u64::from(u32::MAX) {
            let span = max + 1;
            let mut m = u64::from(self.next_u32()) * span;
            if (m & 0xFFFF_FFFF) < span {
                let threshold = (u64::from(u32::MAX) - max) % span;
                while (m & 0xFFFF_FFFF) < threshold {
                    m = u64::from(self.next_u32()) * span;
                }
            }
            return m >> 32;
        }
        if max == u64::MAX {
            return self.next_u64();
        }
        let span = max + 1;
        let mut m = u128::from(self.next_u64()) * u128::from(span);
        if (m as u64) < span {
            let threshold = (u64::MAX - max) % span;
            while (m as u64) < threshold {
                m = u128::from(self.next_u64()) * u128::from(span);
            }
        }
        (m >> 64) as u64
    }

    /// Uniform in [0, `max`] by masked rejection: NumPy's `random_interval`, which its
    /// `shuffle` and `permutation` draw indices with.
    fn interval(&mut self, max: u64) -> u64 {
        if max == 0 {
            return 0;
        }
        let mask = u64::MAX >> max.leading_zeros();
        loop {
            let value = if max <= u64::from(u32::MAX) {
                u64::from(self.next_u32()) & mask
            } else {
                self.next_u64() & mask
            };
            if value <= max {
                return value;
            }
        }
    }

    /// Uniform integer in [`low`, `high`): NumPy's `rng.integers(low, high)`, the same stream
    /// draw for draw, over any range an `i64` pair can name.
    ///
    /// # Panics
    /// If `high <= low`.
    pub fn integers(&mut self, low: i64, high: i64) -> i64 {
        assert!(low < high, "integers needs low < high");
        // The two's-complement difference is the range's true width, even across zero.
        let max = (high - 1).wrapping_sub(low).cast_unsigned();
        low.wrapping_add(self.bounded_inclusive(max).cast_signed())
    }

    /// `size` draws of [`Self::integers`]: NumPy's `rng.integers(low, high, size)`.
    ///
    /// # Panics
    /// If `high <= low`.
    pub fn integers_n(&mut self, low: i64, high: i64, size: usize) -> Vec<i64> {
        (0..size).map(|_| self.integers(low, high)).collect()
    }

    /// Uniform index in [0, `len`): [`Self::integers`] for slice positions.
    ///
    /// # Panics
    /// If `len` is zero.
    pub fn index(&mut self, len: usize) -> usize {
        assert!(len > 0, "index needs a non-empty range");
        self.bounded_inclusive(len as u64 - 1) as usize
    }

    /// A uniformly chosen element: NumPy's `rng.choice(items)`.
    ///
    /// # Panics
    /// If `items` is empty.
    pub fn choice<'a, T>(&mut self, items: &'a [T]) -> &'a T {
        &items[self.index(items.len())]
    }

    /// A fair coin: `rng.integers(0, 2) == 0`.
    pub fn coin(&mut self) -> bool {
        self.index(2) == 0
    }

    /// Shuffles in place: NumPy's `rng.shuffle(items)`, the same order for the same seed.
    pub fn shuffle<T>(&mut self, items: &mut [T]) {
        for i in (1..items.len()).rev() {
            let j = self.interval(i as u64) as usize;
            items.swap(i, j);
        }
    }

    /// The indices `0..n` shuffled: NumPy's `rng.permutation(n)`. For `rng.permutation(x)`,
    /// clone `x` and [`Self::shuffle`] it.
    pub fn permutation(&mut self, n: usize) -> Vec<usize> {
        let mut order: Vec<usize> = (0..n).collect();
        self.shuffle(&mut order);
        order
    }

    /// Normal with mean `loc` and standard deviation `scale`: NumPy's
    /// `rng.normal(loc, scale)`, `loc + scale * randn()`.
    pub fn normal(&mut self, loc: f64, scale: f64) -> f64 {
        loc + scale * self.randn()
    }

    /// `size` draws of [`Self::normal`]: NumPy's `rng.normal(loc, scale, size)`.
    pub fn normal_n(&mut self, loc: f64, scale: f64, size: usize) -> Vec<f64> {
        (0..size).map(|_| self.normal(loc, scale)).collect()
    }

    /// `size` draws of [`Self::randn`]: NumPy's `rng.standard_normal(size)`.
    pub fn randn_n(&mut self, size: usize) -> Vec<f64> {
        (0..size).map(|_| self.randn()).collect()
    }

    /// Alias for [`Self::randn_n`].
    pub fn standard_normal_n(&mut self, size: usize) -> Vec<f64> {
        self.randn_n(size)
    }

    /// Alias for [`Self::randn`]. NumPy's `rng.standard_normal()`.
    pub fn standard_normal(&mut self) -> f64 {
        self.randn()
    }

    /// Standard normal via the 256-layer Ziggurat, matching NumPy's
    /// `random_standard_normal` and the Scala `randn`.
    ///
    /// One draw supplies the layer index (bits 0-7), the sign (bit 8) and a
    /// 52-bit x coordinate (bits 9-60). Most draws land in a layer's
    /// rectangular part and return immediately, having consumed exactly one
    /// `next_u64`; the wedge and tail paths consume more, which is why any
    /// disagreement about whether to accept desynchronizes the two streams
    /// rather than merely perturbing one value.
    pub fn randn(&mut self) -> f64 {
        loop {
            let draw = self.next_u64();
            let idx = (draw & 0xFF) as usize; // masked to 8 bits: a valid table index
            let rest = draw >> 8;
            let sign = if rest & 1 != 0 { -1.0 } else { 1.0 };
            let rabs = (rest >> 1) & 0x000F_FFFF_FFFF_FFFF;

            // rabs is 52 bits, so the conversion to f64 is exact.
            let x = rabs as f64 * ziggurat::WI[idx];

            if rabs < ziggurat::KI[idx] {
                return sign * x; // rectangular part of the layer — accept
            }
            if idx == 0 {
                return self.sample_tail(rabs);
            }
            if self.wedge_accepts(idx, x) {
                return sign * x;
            }
        }
    }

    /// Marsaglia's exponential-rejection sampler for the tail beyond
    /// [`ziggurat::R`].
    ///
    /// Takes its sign from bit 8 of `rabs` rather than reusing the sign already
    /// extracted by the caller — an oddity of NumPy's implementation, preserved
    /// because dropping it would change the stream.
    ///
    /// The logarithm feeds the returned value directly, so it is [`ln_1p_strict`]: a
    /// platform `ln_1p` differs by an ulp between C libraries and moved this draw with
    /// it. Reached on about 1 draw in 3900 — every |z| > R draw comes from here.
    ///
    /// `ziggurat::R` is read here and nowhere else, which is what made it
    /// possible for a wrong value to sit in the Scala source undetected: it
    /// displaces exactly these draws and leaves every other one correct.
    fn sample_tail(&mut self, rabs: u64) -> f64 {
        let mut xx = -ziggurat::INV_R * ln_1p_strict(-self.next_f64());
        let mut yy = -ln_1p_strict(-self.next_f64());
        while yy + yy <= xx * xx {
            xx = -ziggurat::INV_R * ln_1p_strict(-self.next_f64());
            yy = -ln_1p_strict(-self.next_f64());
        }
        let sign = if (rabs >> 8) & 1 != 0 { -1.0 } else { 1.0 };
        sign * (ziggurat::R + xx)
    }

    /// Accept/reject test for the curved wedge of layer `idx`.
    ///
    /// The comparison is the only place in the port where a sub-ulp difference in
    /// `exp` could change *control flow*, and so permanently desynchronize the two
    /// streams rather than perturb a single value. It needs the two sides to fall
    /// within an ulp of each other, which over six million draws never happened.
    fn wedge_accepts(&mut self, idx: usize, x: f64) -> bool {
        let (upper, lower) = (ziggurat::FI[idx - 1], ziggurat::FI[idx]);
        (upper - lower) * self.next_f64() + lower < (-0.5 * x * x).exp()
    }
}

// ── NumPy SeedSequence ──────────────────────────────────────────────────────
//
// Port of the entropy mixer in NumPy's `_seed_sequence.pyx`, narrowed to what this
// generator needs: one non-negative integer seed, the default four-word (128-bit) pool,
// and at most one spawn key. The Scala `SeedSequenceModule` carries the general form
// (strings, sequences, spawned child sequences).

const INIT_A: u32 = 0x43b0_d7e5;
const MULT_A: u32 = 0x931e_8875;
const INIT_B: u32 = 0x8b51_f9dd;
const MULT_B: u32 = 0x58f3_8ded;
const MIX_MULT_L: u32 = 0xca01_f9dd;
const MIX_MULT_R: u32 = 0x4973_f715;
const XSHIFT: u32 = 16;
const POOL_SIZE: usize = 4;

/// `hashmix(value, hash_const)`: mixes one word and advances the chain constant.
fn hashmix(value: u32, hash_const: &mut u32) -> u32 {
    let mixed = value ^ *hash_const;
    *hash_const = hash_const.wrapping_mul(MULT_A);
    let mixed = mixed.wrapping_mul(*hash_const);
    mixed ^ (mixed >> XSHIFT)
}

/// `mix(x, y)`: combines two pool words.
fn mix(x: u32, y: u32) -> u32 {
    let result = MIX_MULT_L
        .wrapping_mul(x)
        .wrapping_sub(MIX_MULT_R.wrapping_mul(y));
    result ^ (result >> XSHIFT)
}

/// The seed as 32-bit little-endian words.
///
/// NumPy emits at least one word for any integer, so a zero seed is `[0]`
/// rather than empty — the pool would mix differently otherwise.
fn entropy_words(seed: u64) -> Vec<u32> {
    if seed == 0 {
        return vec![0];
    }
    let mut remaining = seed;
    let mut words = Vec::with_capacity(2);
    while remaining != 0 {
        words.push(remaining as u32);
        remaining >>= 32;
    }
    words
}

/// `mix_entropy`: fold the seed words into the entropy pool.
fn mix_entropy(entropy: &[u32]) -> [u32; POOL_SIZE] {
    let mut hash_const = INIT_A;
    let mut pool = [0_u32; POOL_SIZE];

    for (i, slot) in pool.iter_mut().enumerate() {
        *slot = hashmix(entropy.get(i).copied().unwrap_or(0), &mut hash_const);
    }

    // Mix every word into every other, so late bits can affect earlier slots.
    for i_src in 0..POOL_SIZE {
        for i_dst in 0..POOL_SIZE {
            if i_src != i_dst {
                let hashed = hashmix(pool[i_src], &mut hash_const);
                pool[i_dst] = mix(pool[i_dst], hashed);
            }
        }
    }

    // Entropy beyond the pool, which only a spawn key supplies, is folded into every slot.
    for &word in entropy.iter().skip(POOL_SIZE) {
        for slot in &mut pool {
            let hashed = hashmix(word, &mut hash_const);
            *slot = mix(*slot, hashed);
        }
    }

    pool
}

/// `generate_state(n_words, dtype=uint32)`: a second hash chain over the pool,
/// cycled if more words are asked for than the pool holds. The chain restarts
/// from `INIT_B` on every call, so asking for 8 words once is not the same as
/// asking for 4 words twice.
fn generate_state_u32(pool: &[u32; POOL_SIZE], n_words: usize) -> Vec<u32> {
    let mut hash_const = INIT_B;
    (0..n_words)
        .map(|i| {
            let data = pool[i % POOL_SIZE] ^ hash_const;
            hash_const = hash_const.wrapping_mul(MULT_B);
            let data = data.wrapping_mul(hash_const);
            data ^ (data >> XSHIFT)
        })
        .collect()
}

/// The `(state, inc)` pair a generator seeded with these entropy words starts from;
/// `np.random.default_rng(seed)` for `entropy_words(seed)`.
fn initial_state(entropy: &[u32]) -> (u128, u128) {
    let pool = mix_entropy(entropy);

    // NumPy requests `generate_state(4, dtype=uint64)`, which is eight uint32
    // words packed into pairs, low word first.
    let words32 = generate_state_u32(&pool, 8);
    let word64 = |i: usize| (u64::from(words32[2 * i + 1]) << 32) | u64::from(words32[2 * i]);

    // pcg64_set_seed then packs each pair of uint64 into a 128-bit argument
    // high word first — the opposite order from the packing just above.
    let init_state = (u128::from(word64(0)) << 64) | u128::from(word64(1));
    let init_seq = (u128::from(word64(2)) << 64) | u128::from(word64(3));

    // pcg64_srandom_r: increment must be odd; then step, add the seed, step.
    let inc = (init_seq << 1) | 1;
    let state = inc.wrapping_add(init_state); // step(0, inc) == inc
    let state = state.wrapping_mul(MULT).wrapping_add(inc);
    (state, inc)
}

/// The deterministic ln(1 + x): fdlibm's `log1p`, operation for operation in both twins and equal
/// to Java's `StrictMath.log1p` TO THE BIT. Under one ulp from the true value, and total as the
/// platform call is: NaN below -1 and for NaN, -inf at -1, +inf at +inf, a zero returned with its
/// sign. The normal sampler's tail draws through it, so a stream is the same on every platform.
#[must_use]
#[inline]
pub fn ln_1p_strict(x: f64) -> f64 {
    // fdlibm's constants, as BIT PATTERNS so the twins' are identical by inspection
    const LN2_HI: f64 = f64::from_bits(0x3FE6_2E42_FEE0_0000);
    const LN2_LO: f64 = f64::from_bits(0x3DEA_39EF_3579_3C76);
    const TWO_THIRDS: f64 = f64::from_bits(0x3FE5_5555_5555_5555);
    const LP1: f64 = f64::from_bits(0x3FE5_5555_5555_5593);
    const LP2: f64 = f64::from_bits(0x3FD9_9999_9997_FA04);
    const LP3: f64 = f64::from_bits(0x3FD2_4924_9422_9359);
    const LP4: f64 = f64::from_bits(0x3FCC_71C5_1D8E_78AF);
    const LP5: f64 = f64::from_bits(0x3FC7_4664_96CB_03DE);
    const LP6: f64 = f64::from_bits(0x3FC3_9A09_D078_C69F);
    const LP7: f64 = f64::from_bits(0x3FC2_F112_DF3E_5244);
    // the high word as fdlibm's signed int, sign-extended, and its magnitude
    let hx = x.to_bits().cast_signed() >> 32;
    let ax = hx & 0x7fff_ffff;
    // x < 0.41422, every negative x included
    let low = hx < 0x3FDA_827A;
    if low && ax >= 0x3ff0_0000 {
        return if x == -1.0 {
            f64::NEG_INFINITY
        } else {
            f64::NAN
        };
    }
    if low && ax < 0x3e20_0000 {
        // |x| < 2^-29, and below 2^-54 the argument is its own log
        return if ax < 0x3c90_0000 { x } else { x - x * x * 0.5 };
    }
    if hx >= 0x7ff0_0000 {
        return x + x;
    }
    // (k, f, hu, c): 1 + x = 2^k (1 + f) with 1 + f in [sqrt(1/2), sqrt(2)), hu zero where
    // |f| < 2^-20, and c the rounding error of 1 + x relative to it
    let (k, f, hu, c) = if low && (hx > 0 || (hx < 0 && ax <= 0x3fd2_bec3)) {
        // -0.2929 < x < 0.41422: x is f itself
        (0_i64, x, 1_i64, 0.0)
    } else {
        // past 2^53 the sum 1 + x is x and carries no rounding error
        let summed = hx < 0x4340_0000;
        let u = if summed { 1.0 + x } else { x };
        // u is positive, so its sign bit is clear and the shifts read fdlibm's hu
        let ub = u.to_bits();
        let ku = (ub >> 52).cast_signed() - 1023;
        let c = if !summed {
            0.0
        } else if ku > 0 {
            (1.0 - (u - x)) / u
        } else {
            (x - (u - 1.0)) / u
        };
        let hm = ((ub >> 32) & 0x000f_ffff).cast_signed();
        let lo = ub & 0xffff_ffff;
        if hm < 0x6a09e {
            let m = f64::from_bits(((hm | 0x3ff0_0000).cast_unsigned() << 32) | lo);
            (ku, m - 1.0, hm, c)
        } else {
            let m = f64::from_bits(((hm | 0x3fe0_0000).cast_unsigned() << 32) | lo);
            (ku + 1, m - 1.0, (0x0010_0000 - hm) >> 2, c)
        }
    };
    let dk = k as f64;
    let hfsq = 0.5 * f * f;
    if hu == 0 {
        if f == 0.0 {
            return if k == 0 {
                0.0
            } else {
                dk * LN2_HI + (c + dk * LN2_LO)
            };
        }
        let r = hfsq * (1.0 - TWO_THIRDS * f);
        return if k == 0 {
            f - r
        } else {
            dk * LN2_HI - ((r - (dk * LN2_LO + c)) - f)
        };
    }
    let s = f / (2.0 + f);
    let z = s * s;
    let r = z * (LP1 + z * (LP2 + z * (LP3 + z * (LP4 + z * (LP5 + z * (LP6 + z * LP7))))));
    if k == 0 {
        f - (hfsq - s * (hfsq + r))
    } else {
        dk * LN2_HI - ((hfsq - (s * (hfsq + r) + (dk * LN2_LO + c))) - f)
    }
}

#[cfg(test)]
mod tests {
    use super::entropy_words;
    use super::initial_state;

    /// Seed expansion checked against NumPy itself, not against Scala: these are
    /// the values `np.random.default_rng(seed).bit_generator.state` reports, and
    /// they are the same constants baked into
    /// `src/test/scala/uni/data/NumPyRNGTest.scala`. Agreeing here means the two
    /// ports agree with NumPy rather than merely with each other.
    #[test]
    fn seed_expansion_matches_numpy() {
        let cases: &[(u64, u128, u128)] = &[
            (
                0,
                35399562948360463058890781895381311971,
                87136372517582989555478159403783844777,
            ),
            (
                1,
                207833532711051698738587646355624148094,
                194290289479364712180083596243593368443,
            ),
            (
                42,
                274674114334540486603088602300644985544,
                332724090758049132448979897138935081983,
            ),
            (
                2046,
                198982872981414863821223506010253655692,
                257458945125046561499864971702341220287,
            ),
            (
                1844,
                156476218878725487961904583726022207393,
                93571803503315984792249732680669757431,
            ),
            (
                12345,
                33261208707367790463622745601869196757,
                268209174141567072605526753992732310247,
            ),
            (
                i64::MAX as u64,
                276272391916443190492159920656047484577,
                151628497062642123835381847185082110735,
            ),
        ];
        for &(seed, want_state, want_inc) in cases {
            assert_eq!(
                initial_state(&entropy_words(seed)),
                (want_state, want_inc),
                "seed {seed}"
            );
        }
    }
}
