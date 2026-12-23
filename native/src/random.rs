//! The random numbers of the game, exactly as it makes them.

const GOLDEN: u64 = 0x9E37_79B9_7F4A_7C15;
const SILVER: u64 = 0x6A09_E667_F3BC_C909;

#[derive(Clone, Copy)]
pub struct Xoroshiro {
    low: u64,
    high: u64,
}

fn mix(mut value: u64) -> u64 {
    value = (value ^ value >> 30).wrapping_mul(0xBF58_476D_1CE4_E5B9);
    value = (value ^ value >> 27).wrapping_mul(0x94D0_49BB_1331_11EB);
    value ^ value >> 31
}

/// Spreads seeds out, so every start leads to different ones.
pub fn nth_seed(start: i64, index: i32) -> i64 {
    mix((start as u64).wrapping_add((index as u64).wrapping_mul(GOLDEN))) as i64
}

impl Xoroshiro {
    pub fn of_seed(seed: i64) -> Self {
        let low = seed as u64 ^ SILVER;
        Self::new(mix(low), mix(low.wrapping_add(GOLDEN)))
    }

    fn new(low: u64, high: u64) -> Self {
        if low | high == 0 { Self { low: GOLDEN, high: SILVER } } else { Self { low, high } }
    }

    #[inline]
    pub fn next_u64(&mut self) -> u64 {
        let low = self.low;
        let mut high = self.high;
        let result = low.wrapping_add(high).rotate_left(17).wrapping_add(low);
        high ^= low;
        self.low = low.rotate_left(49) ^ high ^ high << 21;
        self.high = high.rotate_left(28);
        result
    }

    #[inline]
    pub fn next_below(&mut self, bound: u32) -> u32 {
        let mut product = self.next_u64() as u32 as u64 * bound as u64;

        if (product as u32) < bound {
            let least = bound.wrapping_neg() % bound;

            while (product as u32) < least {
                product = self.next_u64() as u32 as u64 * bound as u64;
            }
        }

        (product >> 32) as u32
    }

    #[inline]
    pub fn next_f64(&mut self) -> f64 {
        (self.next_u64() >> 11) as f64 * 1.110_223_024_625_156_5E-16
    }

    pub fn fork(&mut self) -> Positions {
        Positions { low: self.next_u64(), high: self.next_u64() }
    }
}

/// The random numbers of Java, which some older parts of the game still use.
pub struct JavaRandom {
    state: u64,
}

impl JavaRandom {
    /// Also what every seed is mixed with.
    pub const FACTOR: u64 = 0x5_DEEC_E66D;
    const MASK: u64 = (1 << 48) - 1;

    pub fn new(seed: i64) -> Self {
        Self { state: (seed as u64 ^ Self::FACTOR) & Self::MASK }
    }

    #[inline]
    fn next(&mut self, bits: u32) -> i32 {
        self.state = self.state.wrapping_mul(Self::FACTOR).wrapping_add(11) & Self::MASK;
        (self.state >> (48 - bits)) as i32
    }

    #[inline]
    pub fn next_below(&mut self, bound: i32) -> i32 {
        if bound & (bound - 1) == 0 {
            return ((i64::from(bound) * i64::from(self.next(31))) >> 31) as i32;
        }

        loop {
            let number = self.next(31);
            let result = number % bound;

            if number.wrapping_sub(result).wrapping_add(bound - 1) >= 0 {
                return result;
            }
        }
    }

    #[inline]
    pub fn next_f32(&mut self) -> f32 {
        self.next(24) as f32 * 5.960_464_5E-8
    }
}

/// Makes a random source for every name.
#[derive(Clone, Copy)]
pub struct Positions {
    low: u64,
    high: u64,
}

impl Positions {
    /// The start of everything that belongs to a seed.
    pub fn of_seed(seed: i64) -> Self {
        Xoroshiro::of_seed(seed).fork()
    }

    /// As four smaller numbers, the lowest one first.
    pub fn words(&self) -> [u32; 4] {
        [self.low as u32, (self.low >> 32) as u32, self.high as u32, (self.high >> 32) as u32]
    }

    pub fn of_name(&self, name: &Name) -> Xoroshiro {
        Xoroshiro::new(name.low ^ self.low, name.high ^ self.high)
    }
}

/// The hash of a name, which does not depend on the seed.
#[derive(Clone, Copy, Debug)]
pub struct Name {
    low: u64,
    high: u64,
}

impl Name {
    pub fn new(name: &str) -> Self {
        let hash = md5(name.as_bytes());
        Self { low: u64::from_be_bytes(hash[..8].try_into().unwrap()), high: u64::from_be_bytes(hash[8..].try_into().unwrap()) }
    }

    /// As four smaller numbers, the lowest one first.
    pub fn words(&self) -> [u32; 4] {
        [self.low as u32, (self.low >> 32) as u32, self.high as u32, (self.high >> 32) as u32]
    }
}

fn md5(input: &[u8]) -> [u8; 16] {
    const SHIFTS: [[u32; 4]; 4] = [[7, 12, 17, 22], [5, 9, 14, 20], [4, 11, 16, 23], [6, 10, 15, 21]];
    let mut state = [0x6745_2301u32, 0xEFCD_AB89, 0x98BA_DCFE, 0x1032_5476];
    let mut message = input.to_vec();
    message.push(0x80);

    while message.len() % 64 != 56 {
        message.push(0);
    }

    message.extend((input.len() as u64 * 8).to_le_bytes());

    for block in message.chunks_exact(64) {
        let words: Vec<u32> = block.chunks_exact(4).map(|word| u32::from_le_bytes(word.try_into().unwrap())).collect();
        let [mut a, mut b, mut c, mut d] = state;

        for i in 0..64 {
            let (mixed, word) = match i / 16 {
                0 => (b & c | !b & d, i),
                1 => (d & b | !d & c, (5 * i + 1) % 16),
                2 => (b ^ c ^ d, (3 * i + 5) % 16),
                _ => (c ^ (b | !d), 7 * i % 16),
            };
            let constant = (((i + 1) as f64).sin().abs() * 4_294_967_296.0) as u32;
            let sum = a.wrapping_add(mixed).wrapping_add(constant).wrapping_add(words[word]);
            (a, d, c) = (d, c, b);
            b = b.wrapping_add(sum.rotate_left(SHIFTS[i / 16][i % 4]));
        }

        for (value, change) in state.iter_mut().zip([a, b, c, d]) {
            *value = value.wrapping_add(change);
        }
    }

    let mut result = [0; 16];
    result.chunks_exact_mut(4).zip(state).for_each(|(bytes, value)| bytes.copy_from_slice(&value.to_le_bytes()));
    result
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn hashes_names() {
        assert_eq!(md5(b"abc").map(|byte| format!("{byte:02x}")).concat(), "900150983cd24fb0d6963f7d28e17f72");
    }
}
