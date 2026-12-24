//! The noise of the FastNoiseLite library, which some mods use. It needs no tables, so new seeds cost nothing.
//!
//! MIT License, Copyright (c) 2023 Jordan Peck (jordan.me2@gmail.com), Copyright (c) 2023 Contributors.

use crate::cells::Wanted;
use crate::noise::{LANES, Lanes, Places};

pub const PRIME_X: i32 = 501_125_321;
pub const PRIME_Y: i32 = 1_136_930_381;
pub const PRIME_Z: i32 = 1_720_413_743;
pub const HASH: i32 = 0x27d4_eb2d;
/// The second grid of simplex noise has other random numbers.
pub const SECOND: i32 = 1_293_373;

#[derive(Clone, Copy, PartialEq, Debug)]
pub enum FastMetric {
    Straight,
    Squared,
    Manhattan,
    Hybrid,
}

#[derive(Clone, Copy, PartialEq, Debug)]
pub enum FastKind {
    Perlin,
    Simplex,
    Cells { metric: FastMetric, wanted: Wanted, jitter: f32 },
}

#[derive(Clone, Copy, PartialEq, Debug)]
pub enum Fractal {
    None,
    Sum,
    Ridged,
    PingPong,
}

#[derive(Clone, PartialEq, Debug)]
pub struct FastShape {
    pub kind: FastKind,
    pub fractal: Fractal,
    pub frequency: f32,
    pub salt: i32,
    pub octaves: u32,
    pub lacunarity: f32,
    pub gain: f32,
}

/// The directions of a corner: two of the three axes, and which way each goes.
pub fn direction(hash: i32) -> [i32; 3] {
    const LAST: [[i32; 3]; 4] = [[1, 1, 0], [0, -1, 1], [-1, 1, 0], [0, -1, -1]];
    let index = hash >> 2 & 63;

    if index >= 60 {
        return LAST[index as usize - 60];
    }

    let (first, second) = (1 - (index & 1) * 2, 1 - (index & 2));
    match index / 4 % 3 {
        0 => [0, first, second],
        1 => [first, 0, second],
        _ => [first, second, 0],
    }
}

#[inline(always)]
fn hash(seed: i32, x: i32, y: i32, z: i32) -> i32 {
    (seed ^ x ^ y ^ z).wrapping_mul(HASH)
}

#[inline(always)]
fn slope(seed: i32, corner: [i32; 3], at: [f32; 3]) -> f32 {
    let hash = hash(seed, corner[0], corner[1], corner[2]);
    let [x, y, z] = direction(hash ^ hash >> 15);
    at[0] * x as f32 + at[1] * y as f32 + at[2] * z as f32
}

#[inline(always)]
fn split(place: [f64; 3]) -> ([i32; 3], [f32; 3]) {
    let cell = place.map(|value| if value >= 0.0 { value as i32 } else { value as i32 - 1 });
    (cell, std::array::from_fn(|axis| (place[axis] - f64::from(cell[axis])) as f32))
}

const PRIMES: [i32; 3] = [PRIME_X, PRIME_Y, PRIME_Z];

fn primed(cell: [i32; 3]) -> [i32; 3] {
    std::array::from_fn(|axis| cell[axis].wrapping_mul(PRIMES[axis]))
}

fn perlin(seed: i32, place: [f64; 3]) -> f32 {
    let (cell, at) = split(place);
    let low = primed(cell);
    let mix = |a: f32, b: f32, t: f32| a + t * (b - a);
    let [sx, sy, sz] = at.map(|t| t * t * t * (t * (t * 6.0 - 15.0) + 10.0));
    let corner = |x: usize, y: usize, z: usize| {
        let up = [x, y, z];
        slope(seed, std::array::from_fn(|axis| if up[axis] == 1 { low[axis].wrapping_add(PRIMES[axis]) } else { low[axis] }), std::array::from_fn(|axis| if up[axis] == 1 { at[axis] - 1.0 } else { at[axis] }))
    };
    let side = |z: usize| mix(mix(corner(0, 0, z), corner(1, 0, z), sx), mix(corner(0, 1, z), corner(1, 1, z), sx), sy);
    mix(side(0), side(1), sz) * 0.964_921_4
}

type Ints = [i32; LANES];

#[inline(always)]
fn each<T>(make: impl FnMut(usize) -> T) -> [T; LANES] {
    std::array::from_fn(make)
}

/// The same as [`direction`] for eight corners at once, without any lookups.
#[inline(always)]
fn slopes(seed: i32, corner: [Ints; 3], at: [Lanes; 3]) -> Lanes {
    // Which numbers from 0 to 15 are dividable by three, and which are two more than that. The last one is special.
    const FIRST: u32 = 0b0001_0010_0100_1001;
    const THIRD: u32 = 0b0100_1001_0010_0100;
    each(|lane| {
        let hash = hash(seed, corner[0][lane], corner[1][lane], corner[2][lane]);
        let index = (hash ^ hash >> 15) >> 2 & 63;
        let (row, last) = (index as u32 >> 2, index >= 60);
        // The last row is x + y, z - y, y - x and -y - z.
        let is_first = if last { index & 1 != 0 } else { FIRST >> row & 1 != 0 };
        let is_third = if last { index & 1 == 0 } else { THIRD >> row & 1 != 0 };
        let signs = if index == 62 { 1 } else { index };
        let first = if is_first { at[1][lane] } else { at[0][lane] };
        let second = if is_third { at[1][lane] } else { at[2][lane] };
        f32::from_bits(first.to_bits() ^ (signs as u32 & 1) << 31) + f32::from_bits(second.to_bits() ^ (signs as u32 & 2) << 30)
    })
}

/// OpenSimplex2S: two grids of cubes that are half a cube apart. Calculates every corner that could matter, because that
/// is faster for eight places than deciding for each of them.
#[inline(always)]
fn simplex(seed: i32, place: &[Places; 3]) -> Lanes {
    #[cfg(target_arch = "x86_64")]
    if cfg!(target_feature = "avx2") {
        return unsafe { simplex_avx2(seed, place) };
    }

    simplex_plain(seed, place)
}

/// The same as [`simplex_plain`], with the instructions written out. That is several times as fast.
#[cfg(target_arch = "x86_64")]
#[inline(always)]
unsafe fn simplex_avx2(seed: i32, place: &[Places; 3]) -> Lanes {
    use std::arch::x86_64::*;

    unsafe {
        let ints = |value: i32| _mm256_set1_epi32(value);
        let number = |value: f32| _mm256_set1_ps(value);
        let mut at = [_mm256_setzero_ps(); 3];
        let mut low = [_mm256_setzero_si256(); 3];

        for axis in 0..3 {
            let (first, second) = (_mm256_loadu_pd(place[axis].as_ptr()), _mm256_loadu_pd(place[axis].as_ptr().add(4)));
            let (floor_first, floor_second) = (_mm256_floor_pd(first), _mm256_floor_pd(second));
            at[axis] = _mm256_set_m128(_mm256_cvtpd_ps(_mm256_sub_pd(second, floor_second)), _mm256_cvtpd_ps(_mm256_sub_pd(first, floor_first)));
            let cell = _mm256_set_m128i(_mm256_cvttpd_epi32(floor_second), _mm256_cvttpd_epi32(floor_first));
            low[axis] = _mm256_mullo_epi32(cell, ints(PRIMES[axis]));
        }

        let half = at.map(|at| _mm256_sub_ps(at, number(0.5)));
        // All bits are set on the far side of the middle.
        let far = at.map(|at| _mm256_cmp_ps::<_CMP_GE_OQ>(at, number(0.5)));
        let near: [__m256; 3] = std::array::from_fn(|axis| _mm256_sub_ps(at[axis], _mm256_and_ps(far[axis], number(1.0))));
        let side = far.map(|far| _mm256_blendv_ps(number(1.0), number(-1.0), far));
        let reach = |at: &[__m256; 3]| {
            let left = _mm256_sub_ps(number(0.75), _mm256_mul_ps(at[0], at[0]));
            _mm256_sub_ps(_mm256_sub_ps(left, _mm256_mul_ps(at[1], at[1])), _mm256_mul_ps(at[2], at[2]))
        };
        let (a0, a1) = (reach(&near), reach(&half));
        let flip: [__m256; 3] = std::array::from_fn(|axis| _mm256_mul_ps(_mm256_mul_ps(side[axis], number(2.0)), half[axis]));
        let flip_second: [__m256; 3] = std::array::from_fn(|axis| _mm256_sub_ps(_mm256_mul_ps(_mm256_mul_ps(side[axis], number(-2.0)), half[axis]), number(1.0)));
        // Everything about a corner that depends on one axis: where it is, and how far away. For both grids and both sides.
        let corner = |axis: usize, is_second: bool, other: bool| {
            let far = _mm256_castps_si256(far[axis]);
            let prime = ints(PRIMES[axis]);
            let step = match (is_second, other) {
                (false, false) => _mm256_and_si256(far, prime),
                (false, true) => _mm256_andnot_si256(far, prime),
                (true, false) => prime,
                (true, true) => _mm256_and_si256(far, ints(PRIMES[axis].wrapping_mul(2))),
            };
            let at = match (is_second, other) {
                (false, false) => near[axis],
                (false, true) => _mm256_sub_ps(near[axis], side[axis]),
                (true, false) => half[axis],
                (true, true) => _mm256_add_ps(side[axis], half[axis]),
            };
            (_mm256_add_epi32(low[axis], step), at)
        };
        let corners: [[[(__m256i, __m256); 2]; 2]; 3] = std::array::from_fn(|axis| [false, true].map(|is_second| [false, true].map(|other| corner(axis, is_second, other))));
        let seeds = [ints(seed), ints(seed.wrapping_add(SECOND))];
        // Three numbers for each of the 64 directions, as bits: which axis comes first and second, and which way they go.
        let first_is_y = _mm256_setr_epi32(DIRECTIONS[0] as i32, DIRECTIONS[1] as i32, DIRECTIONS[2] as i32, DIRECTIONS[3] as i32, DIRECTIONS[4] as i32, DIRECTIONS[5] as i32, DIRECTIONS[6] as i32, DIRECTIONS[7] as i32);
        let mut value = _mm256_setzero_ps();
        let mut add = |a: __m256, counts: __m256, is_second: bool, other: [bool; 3]| {
            let [(x, dx), (y, dy), (z, dz)] = std::array::from_fn(|axis| corners[axis][usize::from(is_second)][usize::from(other[axis])]);
            let hash = _mm256_xor_si256(_mm256_xor_si256(seeds[usize::from(is_second)], x), _mm256_xor_si256(y, z));
            let hash = _mm256_mullo_epi32(hash, ints(HASH));
            let index = _mm256_srli_epi32::<2>(_mm256_xor_si256(hash, _mm256_srai_epi32::<15>(hash)));
            // Eight directions share a number with four bits for each, and the lowest three bits say which of those.
            let word = _mm256_permutevar8x32_epi32(first_is_y, _mm256_srli_epi32::<3>(_mm256_and_si256(index, ints(63))));
            let bits = _mm256_srlv_epi32(word, _mm256_slli_epi32::<2>(_mm256_and_si256(index, ints(7))));
            let bit = |place: __m256i| _mm256_castsi256_ps(place);
            let first = _mm256_blendv_ps(dx, dy, bit(_mm256_slli_epi32::<31>(bits)));
            let second = _mm256_blendv_ps(dz, dy, bit(_mm256_slli_epi32::<30>(bits)));
            let sign = ints(i32::MIN);
            let first = _mm256_xor_ps(first, bit(_mm256_and_si256(_mm256_slli_epi32::<29>(bits), sign)));
            let second = _mm256_xor_ps(second, bit(_mm256_and_si256(_mm256_slli_epi32::<28>(bits), sign)));
            let square = _mm256_mul_ps(a, a);
            let part = _mm256_mul_ps(_mm256_mul_ps(square, square), _mm256_add_ps(first, second));
            value = _mm256_add_ps(value, _mm256_and_ps(part, counts));
        };
        let all = _mm256_castsi256_ps(ints(-1));
        let is_positive = |a: __m256| _mm256_cmp_ps::<_CMP_GT_OQ>(a, _mm256_setzero_ps());
        add(a0, all, false, [false; 3]);
        add(a1, all, true, [false; 3]);
        let mut skip = [all; 3];

        for axis in 0..3 {
            let own: [bool; 3] = std::array::from_fn(|other| other == axis);
            let (b, c) = OTHERS[axis];
            let a = _mm256_add_ps(flip[axis], a0);
            let is_near = is_positive(a);
            add(a, is_near, false, own);
            let a = _mm256_add_ps(_mm256_add_ps(flip[b], flip[c]), a0);
            add(a, _mm256_andnot_ps(is_near, is_positive(a)), false, own.map(|own| !own));
            let a = _mm256_add_ps(flip_second[axis], a1);
            skip[axis] = _mm256_andnot_ps(is_near, is_positive(a));
            add(a, skip[axis], true, own);
        }

        for axis in 0..3 {
            let (b, c) = OTHERS[axis];
            let a = _mm256_add_ps(_mm256_add_ps(flip_second[b], flip_second[c]), a1);
            add(a, _mm256_andnot_ps(skip[axis], is_positive(a)), true, std::array::from_fn(|other| other != axis));
        }

        let mut result = [0.0; LANES];
        _mm256_storeu_ps(result.as_mut_ptr(), _mm256_mul_ps(value, number(9.046_026)));
        result
    }
}

/// Four bits for each of the 64 directions: whether the first number is the one for y instead of x, whether the second one
/// is that instead of z, and whether each of them counts backwards.
#[cfg(target_arch = "x86_64")]
const DIRECTIONS: [u32; 8] = {
    let mut words = [0; 8];
    let mut index = 0;

    while index < 64 {
        // The last row is x + y, z - y, y - x and -y - z.
        let (first, second) = if index >= 60 { (index & 1 != 0, index & 1 == 0) } else { (index / 4 % 3 == 0, index / 4 % 3 == 2) };
        let signs = if index == 62 { 1 } else { index as u32 & 3 };
        words[index / 8] |= (first as u32 | (second as u32) << 1 | signs << 2) << (index % 8 * 4);
        index += 1;
    }

    words
};

#[inline(always)]
fn simplex_plain(seed: i32, place: &[Places; 3]) -> Lanes {
    let cell: [Places; 3] = place.map(|axis| axis.map(f64::floor));
    let at: [Lanes; 3] = std::array::from_fn(|axis| each(|lane| (place[axis][lane] - cell[axis][lane]) as f32));
    let low: [Ints; 3] = std::array::from_fn(|axis| cell[axis].map(|cell| (cell as i32).wrapping_mul(PRIMES[axis])));
    // Minus one on the far side of the middle.
    let far: [Ints; 3] = at.map(|axis| axis.map(|value| -i32::from(value >= 0.5)));
    let near: [Lanes; 3] = std::array::from_fn(|axis| each(|lane| at[axis][lane] + far[axis][lane] as f32));
    let half = at.map(|axis| axis.map(|value| value - 0.5));
    let side: [Lanes; 3] = far.map(|axis| axis.map(|far| (far | 1) as f32));
    let reach = |at: &[Lanes; 3]| -> Lanes { each(|lane| 0.75 - at[0][lane] * at[0][lane] - at[1][lane] * at[1][lane] - at[2][lane] * at[2][lane]) };
    let (a0, a1) = (reach(&near), reach(&half));
    let flip: [Lanes; 3] = std::array::from_fn(|axis| each(|lane| side[axis][lane] * 2.0 * half[axis][lane]));
    let flip_second: [Lanes; 3] = std::array::from_fn(|axis| each(|lane| side[axis][lane] * -2.0 * half[axis][lane] - 1.0));
    let second = seed.wrapping_add(SECOND);
    let mut value = [0.0; LANES];
    let mut add = |a: Lanes, counts: [bool; LANES], is_second: bool, other: [bool; 3]| {
        // Corners of the first grid, on the other side for some axes, and the same for the second one.
        let corner: [Ints; 3] = std::array::from_fn(|axis| each(|lane| low[axis][lane].wrapping_add(match (is_second, other[axis]) {
            (false, false) => far[axis][lane] & PRIMES[axis],
            (false, true) => !far[axis][lane] & PRIMES[axis],
            (true, false) => PRIMES[axis],
            (true, true) => far[axis][lane] & PRIMES[axis].wrapping_mul(2),
        })));
        let at: [Lanes; 3] = std::array::from_fn(|axis| each(|lane| match (is_second, other[axis]) {
            (false, false) => near[axis][lane],
            (false, true) => near[axis][lane] - side[axis][lane],
            (true, false) => half[axis][lane],
            (true, true) => side[axis][lane] + half[axis][lane],
        }));
        let slope = slopes(if is_second { second } else { seed }, corner, at);

        for lane in 0..LANES {
            let part = (a[lane] * a[lane]) * (a[lane] * a[lane]) * slope[lane];
            value[lane] += if counts[lane] { part } else { 0.0 };
        }
    };
    add(a0, [true; LANES], false, [false; 3]);
    add(a1, [true; LANES], true, [false; 3]);
    let mut skip = [[false; LANES]; 3];

    for axis in 0..3 {
        let own: [bool; 3] = std::array::from_fn(|other| other == axis);
        let (b, c) = OTHERS[axis];
        let a: Lanes = each(|lane| flip[axis][lane] + a0[lane]);
        let is_near = a.map(|a| a > 0.0);
        add(a, is_near, false, own);
        let a: Lanes = each(|lane| flip[b][lane] + flip[c][lane] + a0[lane]);
        add(a, each(|lane| !is_near[lane] && a[lane] > 0.0), false, own.map(|own| !own));
        let a: Lanes = each(|lane| flip_second[axis][lane] + a1[lane]);
        skip[axis] = each(|lane| !is_near[lane] && a[lane] > 0.0);
        add(a, skip[axis], true, own);
    }

    for axis in 0..3 {
        let (b, c) = OTHERS[axis];
        let a: Lanes = each(|lane| flip_second[b][lane] + flip_second[c][lane] + a1[lane]);
        add(a, each(|lane| !skip[axis][lane] && a[lane] > 0.0), true, std::array::from_fn(|other| other != axis));
    }

    value.map(|value| value * 9.046_026)
}

/// The other two axes.
const OTHERS: [(usize, usize); 3] = [(1, 2), (0, 2), (0, 1)];

fn cells(seed: i32, place: [f64; 3], metric: FastMetric, wanted: Wanted, jitter: f32) -> f32 {
    let middle = place.map(|value| if value >= 0.0 { (value + 0.5) as i32 } else { (value - 0.5) as i32 });
    let jitter = 0.396_143_53 * jitter;
    let (mut first, mut second, mut closest) = (f32::MAX, f32::MAX, 0);

    for i in 0..27 {
        let cell = [middle[0] + i / 9 - 1, middle[1] + i / 3 % 3 - 1, middle[2] + i % 3 - 1];
        let [x, y, z] = primed(cell);
        let hash = hash(seed, x, y, z);
        let point = POINTS[(hash >> 2 & 255) as usize];
        let [x, y, z]: [f32; 3] = std::array::from_fn(|axis| (f64::from(cell[axis]) - place[axis]) as f32 + point[axis] * jitter);
        let distance = match metric {
            FastMetric::Straight | FastMetric::Squared => x * x + y * y + z * z,
            FastMetric::Manhattan => x.abs() + y.abs() + z.abs(),
            FastMetric::Hybrid => (x.abs() + y.abs() + z.abs()) + (x * x + y * y + z * z),
        };
        second = second.min(distance).max(first);

        if distance < first {
            first = distance;
            closest = hash;
        }
    }

    if metric == FastMetric::Straight {
        (first, second) = (first.sqrt(), second.sqrt());
    }

    match wanted {
        Wanted::Value => closest as f32 * (1.0 / 2_147_483_648.0),
        Wanted::First => first - 1.0,
        Wanted::Second => second - 1.0,
        Wanted::Sum => (second + first) * 0.5 - 1.0,
        Wanted::Difference => second - first - 1.0,
        Wanted::Product => second * first * 0.5 - 1.0,
        Wanted::Quotient => first / second - 1.0,
    }
}

impl FastShape {
    /// How many octaves are left with a mask.
    pub fn left(&self, mask: u32) -> u32 {
        (0..self.octaves).filter(|octave| mask >> octave & 1 != 0).count() as u32
    }

    /// How much work an octave is on a graphics card, compared to one of the usual noise.
    pub fn work(&self) -> f32 {
        match self.kind {
            FastKind::Perlin => 3.0,
            FastKind::Simplex => 8.0,
            FastKind::Cells { .. } => 20.0,
        }
    }

    pub fn seed(&self, world: i64) -> i32 {
        (world as i32).wrapping_add(self.salt)
    }

    /// The weight of the first octave, so all of them together stay between minus one and one.
    pub fn weight(&self) -> f32 {
        let gain = self.gain.abs();
        let (mut one, mut all) = (gain, 1.0);

        for _ in 1..self.octaves {
            all += one;
            one *= gain;
        }

        1.0 / all
    }

    /// The noise at eight places. Only the octaves of the mask count, one bit for each.
    pub fn at(&self, world: i64, place: &[Places; 3], mask: u32) -> Lanes {
        let mut place = place.map(|axis| axis.map(|value| value * f64::from(self.frequency)));

        if self.kind == FastKind::Simplex {
            // Turned, so that its grid is not in line with the blocks.
            let turn: Places = each(|lane| (place[0][lane] + place[1][lane] + place[2][lane]) * (2.0 / 3.0));
            place = place.map(|axis| each(|lane| turn[lane] - axis[lane]));
        }

        let seed = self.seed(world);

        if self.fractal == Fractal::None {
            return self.single(seed, &place);
        }

        let (mut sum, mut weight) = ([0.0; LANES], self.weight());

        for octave in 0..self.octaves {
            if mask >> octave & 1 != 0 {
                let noise = self.single(seed.wrapping_add(octave as i32), &place);

                for lane in 0..LANES {
                    sum[lane] += weight * match self.fractal {
                        Fractal::Ridged => noise[lane].abs() * -2.0 + 1.0,
                        Fractal::PingPong => {
                            let turns = (noise[lane] + 1.0) * 2.0;
                            let part = turns - ((turns * 0.5) as i32 * 2) as f32;
                            (if part < 1.0 { part } else { 2.0 - part } - 0.5) * 2.0
                        }
                        _ => noise[lane],
                    };
                }
            }

            place = place.map(|axis| axis.map(|value| value * f64::from(self.lacunarity)));
            weight *= self.gain;
        }

        sum
    }

    fn single(&self, seed: i32, place: &[Places; 3]) -> Lanes {
        let one = |lane: usize| place.map(|axis| axis[lane]);
        match self.kind {
            FastKind::Perlin => each(|lane| perlin(seed, one(lane))),
            FastKind::Simplex => simplex(seed, place),
            FastKind::Cells { metric, wanted, jitter } => each(|lane| cells(seed, one(lane), metric, wanted, jitter)),
        }
    }
}

/// Where the points of cells are: 256 directions of the same length.
#[rustfmt::skip]
#[allow(clippy::excessive_precision)]
pub const POINTS: [[f32; 3]; 256] = [
    [-0.729_273_7, -0.661_843_97, 0.173_558_19], [0.790_292_1, -0.548_088_7, -0.273_929_1], [0.721_757_9, 0.622_621_25, -0.302_338_1],
    [0.565_683_1, -0.820_829_8, -0.079_000_026], [0.760_049_03, -0.555_597_95, -0.337_099_96], [0.371_394_56, 0.501_126_45, 0.781_625_46],
    [-0.127_706_25, -0.425_443_9, -0.895_928_9], [-0.288_156_1, -0.581_583_9, 0.760_740_6], [0.584_956_1, -0.662_820_2, -0.467_435_2],
    [0.330_717_12, 0.039_165_374, 0.942_916_89], [0.871_212_2, -0.411_337_44, -0.267_938_154], [0.580_981, 0.702_191_6, 0.411_567_78],
    [0.503_756_9, 0.633_005_7, -0.587_820_4], [0.449_371_22, 0.601_390_2, 0.660_602_3], [-0.687_840_4, 0.090_188_908, -0.720_237_2],
    [-0.595_895_65, -0.646_935_06, 0.475_797_65], [-0.512_705_2, 0.194_692_2, -0.836_198_73], [-0.991_150_71, -0.054_102_765, -0.121_215_315],
    [-0.214_972_104, 0.972_088_2, -0.093_976_08], [-0.751_865_1, -0.542_805_76, 0.374_246_96], [0.523_706_9, 0.851_637_7, -0.021_078_178],
    [0.633_350_5, 0.192_616_71, -0.749_510_49], [-0.067_882_42, 0.399_830_58, 0.914_071_9], [-0.553_862_86, -0.472_989_67, -0.685_212_9],
    [-0.726_145_54, -0.591_199_1, 0.350_993_323], [-0.922_927_5, -0.178_280_88, 0.341_204_93], [-0.696_881_5, 0.651_127_43, 0.300_648_03],
    [0.960_804_48, -0.209_836_32, -0.181_172_49], [0.068_171_461, -0.974_340_5, 0.214_506_916], [-0.357_728_5, -0.669_708_7, -0.650_784_55],
    [-0.186_862_11, 0.764_861_7, -0.616_497_46], [-0.654_169_76, 0.396_791_5, 0.643_908_72], [0.699_334, -0.616_453_85, 0.361_823_92],
    [-0.154_666_57, 0.629_128_4, 0.761_758_3], [-0.684_161_3, -0.258_048_2, -0.682_154_26], [0.538_398_1, 0.425_865_5, 0.727_163],
    [-0.502_698_8, -0.793_983_3, -0.341_883_7], [0.320_297_17, 0.283_441_53, 0.903_919_6], [0.868_322_71, -0.000_376_265_64, -0.495_999_526],
    [0.791_120_03, -0.085_110_457, 0.605_710_58], [-0.040_110_16, -0.439_724_87, 0.897_236_4], [0.914_512, 0.357_934_62, -0.188_548_76],
    [-0.961_203_91, -0.275_648_428, 0.010_246_669], [0.651_036_17, -0.287_779_92, -0.702_377_83], [-0.204_178_635, 0.736_523_73, 0.644_859_6],
    [-0.771_826_4, 0.379_062_69, 0.510_485_6], [-0.306_008_27, -0.769_298_8, 0.560_837_17], [0.454_007_34, -0.502_484_3, 0.735_789_95],
    [0.481_679_55, 0.602_120_8, -0.636_738], [0.696_198_04, -0.322_219_74, 0.641_469_2], [-0.653_216_05, -0.678_114_9, 0.336_851_58],
    [0.508_930_12, -0.615_466_23, -0.601_823_44], [-0.163_591_98, -0.913_360_5, -0.372_840_89], [0.524_080_2, -0.843_766_4, 0.115_750_59],
    [0.590_258_7, 0.498_381_8, -0.634_988_37], [0.586_322_8, 0.494_764_75, 0.641_430_8], [0.677_933_5, 0.234_134_52, 0.696_840_9],
    [0.717_705_45, -0.685_897_93, 0.120_178_63], [-0.532_882, -0.520_512_5, 0.667_160_8], [-0.865_487_4, -0.070_072_71, -0.496_005_4],
    [-0.286_181, 0.795_208_92, 0.534_549_52], [-0.048_495_296, 0.981_083_64, -0.187_411_56], [-0.635_852_17, 0.605_834_87, 0.478_180_02],
    [0.625_479_47, -0.286_161_97, 0.725_869_66], [-0.258_526, 0.506_194_93, -0.822_758_2], [0.021_363_068, 0.506_401_68, -0.862_033],
    [0.200_111_77, 0.859_926_35, 0.469_555_06], [0.474_356_14, 0.601_498_5, -0.642_795_3], [0.662_299_4, -0.520_247_46, -0.539_168],
    [0.080_849_73, -0.653_272_05, 0.752_794_1], [-0.689_368_75, 0.059_286_035, 0.721_980_5], [-0.112_188_71, -0.967_318_51, 0.227_395_25],
    [0.734_411_6, 0.597_966_87, -0.321_053_3], [0.578_939_3, -0.248_884_97, 0.776_457], [0.698_818_28, 0.355_716_98, -0.620_579_1],
    [-0.863_684_55, -0.274_877_12, -0.422_482_6], [-0.424_702_8, -0.464_088_097, 0.777_335_05], [0.525_772_25, -0.842_701_76, 0.115_832_99],
    [0.934_383_06, 0.316_302_47, -0.163_954_39], [-0.101_683_64, -0.805_730_3, -0.583_488_74], [-0.652_923_9, 0.506_021_26, -0.563_589_3],
    [-0.246_528_616, -0.966_820_6, -0.066_944_97], [-0.977_689_7, -0.209_925_05, -0.007_368_825_3], [0.773_689_3, 0.573_424_47, 0.269_423_8],
    [-0.609_508_8, 0.499_567_9, 0.615_573_7], [0.579_453_5, 0.743_454_7, 0.333_929_23], [-0.822_621_1, 0.081_425_819, 0.562_729_36],
    [-0.510_385_48, 0.470_366_77, 0.719_904], [-0.576_497_2, -0.072_316_563, -0.813_892_69], [0.725_062_9, 0.394_997_15, -0.564_146_312],
    [-0.152_542_4, 0.486_084_08, -0.860_495_8], [-0.555_097_62, -0.495_782_08, 0.667_882_3], [-0.188_361_43, 0.914_586_94, 0.357_841_72],
    [0.762_555_67, -0.541_440_82, -0.354_048_98], [-0.587_023_2, -0.322_649_8, -0.742_496_4], [0.305_112_42, 0.226_254_4, -0.925_048_8],
    [0.637_957_61, 0.577_242_42, -0.509_707_05], [-0.596_677_6, 0.145_485_24, -0.789_183_1], [-0.658_330_57, 0.655_548_75, -0.369_941_47],
    [0.743_489_24, 0.235_108_46, 0.626_057_3], [0.556_211_4, 0.826_436_04, -0.087_363_284_3], [-0.302_894, -0.825_152_7, 0.476_841_92],
    [0.112_934_38, -0.985_888_4, -0.123_571_078], [0.593_765_3, -0.589_681_4, 0.547_465_7], [0.675_796_4, -0.583_575_86, -0.450_264_84],
    [0.724_230_3, -0.115_271_98, 0.679_855_06], [-0.951_191_4, 0.075_362_4, -0.299_258_08], [0.253_947_1, -0.188_633_94, 0.948_645_4],
    [0.571_433_6, -0.167_945_09, -0.803_279_6], [-0.067_782_35, 0.397_826_93, 0.914_953_2], [0.607_497_3, 0.733_06, -0.305_892_26],
    [-0.543_547_84, 0.167_582_25, 0.822_479_1], [-0.587_667_8, -0.338_004_5, -0.735_118_7], [-0.796_756_24, 0.040_978_227, -0.602_909_84],
    [-0.199_635_09, 0.870_629_5, 0.449_611_1], [-0.027_876_603, -0.910_623_27, -0.412_296_2], [-0.779_762_6, -0.625_763_5, 0.019_757_756],
    [-0.521_123_3, 0.740_164_43, -0.424_955_45], [0.857_542_5, 0.405_327_3, -0.316_750_18], [0.104_522_33, 0.839_019_6, -0.533_967_44],
    [0.350_182_3, 0.924_252_4, -0.152_085_02], [0.198_784_99, 0.076_476_133, 0.977_054_7], [0.784_599_64, 0.606_625_7, -0.128_096_42],
    [0.090_067_37, -0.975_098_99, -0.202_656_91], [-0.827_434_35, -0.542_299_56, 0.145_820_36], [-0.348_579_77, -0.415_802_28, 0.840_000_4],
    [-0.247_177_9, -0.730_482, -0.636_631_1], [-0.370_015_5, 0.857_794_8, 0.356_758_45], [0.591_339_49, -0.548_311_97, -0.591_330_36],
    [0.120_487_351, -0.762_647_2, -0.635_493_5], [0.616_959_3, 0.030_796_48, 0.786_392_3], [0.125_815_684, -0.664_083, -0.736_996_742],
    [-0.647_756_5, -0.174_014_73, -0.741_707_74], [0.621_788_9, -0.780_443_045, -0.065_476_55], [0.658_994_3, -0.609_698_8, 0.440_447_35],
    [-0.268_983_75, -0.673_240_3, -0.688_763_54], [-0.384_977_51, 0.567_654_26, 0.727_709_4], [0.575_444_44, 0.811_047_12, -0.105_196_35],
    [0.914_159_37, 0.383_294_8, 0.131_900_57], [-0.107_925_32, 0.924_549_4, 0.365_459_35], [0.377_977_1, 0.304_314_88, 0.874_371_65],
    [-0.214_288_52, -0.825_928_6, 0.521_461_7], [0.580_254_45, 0.414_809_86, -0.700_883_4], [-0.198_266_09, 0.856_716_13, -0.476_159_676],
    [-0.033_815_537, 0.377_318_08, -0.925_466_1], [-0.686_792_28, -0.665_659_8, 0.291_913_36], [0.773_174_3, -0.287_579_35, -0.565_243],
    [-0.096_559_42, 0.919_370_84, -0.381_357_5], [0.271_570_25, -0.957_791, -0.094_266_06], [0.245_101_57, -0.691_799_9, -0.679_218_8],
    [0.977_700_78, -0.175_385_54, 0.115_503_654], [-0.522_474, 0.852_160_7, 0.029_036_159], [-0.773_488_06, -0.526_129_23, 0.353_417_95],
    [-0.713_449_24, -0.269_547_24, 0.646_787_8], [0.164_403_727, 0.510_584_6, -0.843_963_72], [0.649_463_6, 0.055_856_113, 0.758_338_4],
    [-0.471_197_1, 0.501_728_05, -0.725_425_6], [-0.633_576_43, -0.238_168_63, -0.736_109_1], [-0.902_153_3, -0.270_947_8, -0.335_718_18],
    [-0.379_371_1, 0.872_258_1, 0.308_615_2], [-0.685_559_897, -0.325_014_33, 0.651_439_4], [0.290_094_22, -0.779_905_8, -0.554_610_1],
    [-0.209_831_934, 0.850_370_7, 0.482_535_16], [-0.459_260_38, 0.659_850_4, -0.594_707_75], [0.871_594_55, 0.096_163_65, -0.480_703_12],
    [-0.677_666_6, 0.711_850_49, -0.184_490_7], [0.704_437_8, 0.312_427_6, 0.637_304], [-0.705_231_9, -0.240_109_33, -0.667_079_8],
    [0.081_921_007, -0.720_733_614, -0.688_354_56], [-0.699_368_1, -0.587_576_3, -0.406_986_9], [-0.128_145_448, 0.641_989_6, 0.755_928_64],
    [-0.633_738_8, -0.678_547_15, -0.371_414_7], [0.556_505_2, -0.216_888_76, -0.802_035_7], [-0.579_155_45, 0.724_437_2, -0.373_857_9],
    [0.117_577_91, -0.709_645_1, 0.694_679_25], [-0.613_462, 0.132_363_11, 0.778_552_8], [0.698_463_53, -0.029_805_162, -0.715_024_7],
    [0.831_808_296, -0.393_017_2, 0.391_959_75], [0.146_957_64, 0.055_416_517, -0.987_589_22], [0.708_868_58, -0.269_050_4, 0.652_010_15],
    [0.272_605_32, 0.673_697_66, -0.686_889_95], [-0.659_129_54, 0.303_545_86, -0.688_046_63], [0.481_513_14, -0.752_827, 0.448_772_3],
    [0.943_001, 0.167_564_74, -0.287_526_13], [0.434_802_96, 0.769_530_5, -0.467_727_78], [0.393_199_62, 0.594_473_6, 0.701_423_67],
    [0.725_433_67, -0.603_925_65, 0.330_181_47], [0.759_023_52, -0.650_608_3, 0.024_333_132], [-0.855_276_9, -0.343_004_3, 0.388_393_57],
    [-0.613_974_7, 0.698_172_5, 0.368_225_76], [-0.746_590_55, -0.575_201, 0.334_284_94], [0.573_006_6, 0.810_555_5, -0.121_091_68],
    [-0.922_587_74, -0.347_521_1, -0.167_514_04], [-0.710_581_68, -0.471_969_203, -0.521_841_7], [-0.085_646_1, 0.358_300_14, 0.929_669_7],
    [-0.827_969_8, -0.204_315_7, 0.522_227_1], [0.427_944_02, 0.278_166, 0.859_934_6], [0.539_908, -0.785_712_07, -0.301_920_4],
    [0.567_840_4, -0.549_541_4, -0.612_830_73], [-0.989_607_1, 0.136_563_91, -0.045_034_184], [-0.615_434_3, -0.644_087_56, 0.454_303_73],
    [0.107_420_44, -0.794_634_07, 0.597_509_45], [-0.359_545, -0.888_553, 0.284_957_84], [-0.218_040_53, 0.152_988_9, 0.963_873_8],
    [-0.727_743_2, -0.616_405_05, -0.300_723_46], [0.724_972_9, -0.006_697_194_8, 0.688_744_82], [-0.555_365_9, -0.533_658_6, 0.637_790_8],
    [0.513_755_8, 0.797_620_82, -0.316], [-0.379_402_5, 0.924_560_86, -0.035_227_515], [0.822_924_87, 0.274_536_59, -0.497_417_66],
    [-0.540_411_4, 0.609_114_144, 0.580_461_4], [0.803_658_2, -0.270_302_95, 0.530_160_2], [0.604_431_89, 0.683_296_84, 0.409_594_34],
    [0.063_899_89, 0.965_820_86, -0.251_210_8], [0.108_711_33, 0.740_247_12, -0.663_487_8], [-0.713_427_7, -0.692_678_4, 0.105_912_85],
    [0.645_889_78, -0.572_454_85, -0.505_095_865], [-0.655_393_1, 0.738_147_16, 0.159_995_62], [0.391_096_132, 0.918_887_14, -0.051_867_56],
    [-0.487_902_25, -0.590_437_7, 0.642_911_14], [0.601_479, 0.770_744_14, -0.210_182_01], [-0.567_717_3, 0.751_136_1, 0.336_885_18],
    [0.785_857_4, 0.226_674_66, 0.575_366_7], [-0.452_034_55, -0.604_222_7, -0.656_185_73], [0.002_272_116_3, 0.413_284_4, -0.910_599_2],
    [-0.581_575_14, -0.516_292_6, 0.628_659_1], [-0.037_037_05, 0.827_378_6, 0.560_422_1], [-0.511_969_25, 0.795_354_34, -0.324_498],
    [-0.268_241_74, -0.957_229, -0.108_438_76], [-0.232_248_27, -0.967_913_1, -0.095_942_43], [0.355_432_9, -0.888_150_6, 0.291_300_62],
    [0.734_652_05, -0.437_137_3, 0.518_842_3], [0.998_512, 0.046_590_112, -0.028_339_446], [-0.372_768_75, -0.908_248_1, 0.190_075_73],
    [0.917_373_8, -0.348_364_2, 0.192_529_849], [0.271_491_1, 0.414_752_97, -0.868_488_66], [0.513_176_3, -0.711_633_42, 0.479_820_7],
    [-0.873_735_36, 0.188_869_92, -0.448_235_06], [0.846_004_38, -0.372_521_8, 0.381_45], [0.897_872_75, -0.178_020_91, -0.402_657_53],
    [0.217_806_56, -0.969_832_3, -0.109_478_95], [-0.151_803_13, -0.778_891_8, -0.608_509_1], [-0.260_038_5, -0.475_539_8, -0.840_382],
    [0.572_313_5, -0.747_434_1, -0.337_341_85], [-0.717_414_1, 0.169_901_72, -0.675_611_14], [-0.684_180_8, 0.021_457_076, -0.728_996_74],
    [-0.200_744_8, 0.065_556_06, -0.977_447_7], [-0.114_880_37, -0.804_488_7, 0.582_752_4], [-0.787_035, 0.034_474_89, 0.615_944_35],
    [-0.201_559_642, 0.685_987_23, 0.699_138_92], [-0.085_810_825, -0.109_208_36, -0.990_308_05], [0.553_269_3, 0.732_525_04, -0.396_610_77],
    [-0.184_248_933, -0.977_737_5, -0.100_407_674], [0.077_547_38, -0.911_150_6, 0.404_711_03], [0.139_983_841, 0.760_163_1, -0.634_473_45],
    [0.448_441_936, -0.845_289_25, 0.290_492_54],
];

#[cfg(test)]
mod tests {
    use super::*;

    /// Numbers from the original library: the kind, the fractal, frequency, octaves, lacunarity, gain, seed, place and result.
    type Example = (FastKind, Fractal, f32, u32, f32, f32, i64, [f64; 3], u32);

    #[rustfmt::skip]
    #[allow(clippy::excessive_precision, clippy::unreadable_literal)]
    const EXAMPLES: &[Example] = &[
        (FastKind::Perlin, Fractal::None, 0.008025763, 3, 1.8457472, 0.6799804, -1298315633, [-5615.109961502242, 126.12420349506888, 7721.1157435388795], 0x3d93caee),
        (FastKind::Perlin, Fractal::Sum, 0.0039214557, 3, 1.5892657, 0.35078746, -1716215583, [-7732.691722007406, 63.97775345667195, -4913.883789440601], 0xbe3f2ed4),
        (FastKind::Perlin, Fractal::Ridged, 0.008121452, 4, 1.5410893, 0.5601907, 1823831973, [-6167.73408680809, -4.169189307804166, -8613.875599903482], 0x3f377d73),
        (FastKind::Perlin, Fractal::PingPong, 0.01024174, 5, 2.240699, 0.5726762, 1993735825, [-5066.558785060851, -43.50851820635589, 8753.019075177712], 0xbf1ea8ea),
        (FastKind::Simplex, Fractal::None, 0.0025876341, 3, 2.4329047, 0.79984426, -1352811170, [3819.137182202603, 5.8525395217475795, 6027.038988077542], 0x3d79fafb),
        (FastKind::Simplex, Fractal::Sum, 0.007664452, 4, 1.6643707, 0.56894934, -951873597, [7435.380840559483, -104.6626621127865, 7315.741269020755], 0x3eeaff6c),
        (FastKind::Simplex, Fractal::Ridged, 0.0066647646, 5, 2.1340508, 0.7293296, 332113274, [-3130.349682814564, 80.83013004941549, 5943.589398156619], 0x3f128b9c),
        (FastKind::Simplex, Fractal::PingPong, 0.0039321994, 5, 2.2975266, 0.34672752, -702184903, [1935.2226888037171, 32.090710801428976, 3792.1604790032284], 0xbefbdfcb),
        (FastKind::Cells { metric: FastMetric::Straight, wanted: Wanted::Value, jitter: 0.8127203 }, Fractal::None, 0.0024018094, 5, 1.7252538, 0.7355019, 1611267513, [4896.151692302362, -11.346515775751032, -3969.0179048369378], 0xbf215c60),
        (FastKind::Cells { metric: FastMetric::Squared, wanted: Wanted::First, jitter: 0.6791848 }, Fractal::None, 0.006587462, 4, 2.2925189, 0.7986985, -1086601168, [-8836.817979087002, 147.90479556248178, 3582.1404006867774], 0xbf37ac16),
        (FastKind::Cells { metric: FastMetric::Manhattan, wanted: Wanted::Second, jitter: 0.19313848 }, Fractal::None, 0.009371936, 3, 2.1332912, 0.6243379, 1567435625, [4080.1799341615983, -132.3075073473544, 9429.955311798734], 0x3e64d298),
        (FastKind::Cells { metric: FastMetric::Hybrid, wanted: Wanted::Sum, jitter: 0.3042587 }, Fractal::None, 0.009140232, 4, 2.1321814, 0.4381314, 1459589401, [-7439.204260641605, 68.81888601539391, -3405.019394295379], 0x3e21ec50),
        (FastKind::Cells { metric: FastMetric::Straight, wanted: Wanted::Product, jitter: 0.12141895 }, Fractal::None, 6.2329404E-4, 3, 1.905427, 0.40088043, -1796071605, [-704.75661164066, 26.043551229518613, -4457.368043517793], 0xbf599e8c),
        (FastKind::Cells { metric: FastMetric::Squared, wanted: Wanted::Quotient, jitter: 0.0023012757 }, Fractal::None, 0.005457253, 2, 2.0713193, 0.75958914, -1832632799, [-9290.296463647113, 148.48481969945703, 2093.435843000968], 0xbea99838),
        (FastKind::Cells { metric: FastMetric::Straight, wanted: Wanted::Value, jitter: 0.04471326 }, Fractal::Sum, 0.0021234672, 5, 1.6767602, 0.5788467, 854540439, [9599.258453204471, 49.21181866717933, 4621.3228384757185], 0x3ee7a678),
        (FastKind::Cells { metric: FastMetric::Straight, wanted: Wanted::Value, jitter: 0.5252163 }, Fractal::Ridged, 0.006179239, 5, 2.2597597, 0.5717155, 212880379, [-5206.05864045365, 144.79643909444704, -996.8061553551278], 0xbe317216),
        (FastKind::Cells { metric: FastMetric::Straight, wanted: Wanted::Value, jitter: 0.053102314 }, Fractal::PingPong, 0.008770151, 3, 2.331198, 0.64204186, -11910057, [-4848.635971876296, 46.76411975980105, 2765.246451911845], 0x3de110e8),
    ];

    #[test]
    fn is_the_same_as_the_original() {
        for &(kind, fractal, frequency, octaves, lacunarity, gain, seed, place, result) in EXAMPLES {
            let shape = FastShape { kind, fractal, frequency, salt: 0, octaves, lacunarity, gain };
            assert_eq!(shape.at(seed, &place.map(|axis| [axis; LANES]), u32::MAX), [f32::from_bits(result); LANES], "{shape:?}");
        }
    }

    #[test]
    fn is_the_same_with_and_without_special_instructions() {
        for i in 0..20_000 {
            let place = [1.37, 0.91, -2.13].map(|step| std::array::from_fn(|lane| step * f64::from(i * 8 + lane as i32) * 0.173 - 900.0));
            assert_eq!(simplex(i, &place), simplex_plain(i, &place));
        }
    }
}
