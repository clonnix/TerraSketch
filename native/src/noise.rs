//! Perlin noise, for eight places at once.

use crate::random::{Name, Positions, Xoroshiro};

pub const LANES: usize = 8;
/// Results are rounded to 32 bits, which is a lot more exact than a block.
pub type Lanes = [f32; LANES];
/// Places need more, because worlds are large.
pub type Places = [f64; LANES];

/// One layer of noise: a shuffled table, and where it starts.
#[derive(Clone)]
#[repr(C, align(32))]
pub struct Octave {
    /// A little longer than needed, because places are read four bytes at a time.
    table: [u8; 260],
    offset: [f64; 3],
    /// Most noise is read at height 0 only. For that, the first two of three lookups are the same for a whole column of
    /// cells, below and above that height.
    columns: [[u8; 2]; 258],
}

impl Octave {
    pub const EMPTY: Self = Self { table: [0; 260], offset: [0.0; 3], columns: [[0; 2]; 258] };

    pub fn shuffle(&mut self, random: &mut Xoroshiro) {
        self.offset = [random.next_f64() * 256.0, random.next_f64() * 256.0, random.next_f64() * 256.0];
        self.table[..256].iter_mut().enumerate().for_each(|(i, value)| *value = i as u8);

        // A copy can stay in registers. The mask changes nothing, but shows that every place is within the table.
        let mut next = *random;

        for i in 0..256 {
            let other = i + next.next_below(256 - i as u32) as usize & 255;
            (self.table[i], self.table[other]) = (self.table[other], self.table[i]);
        }

        *random = next;
        self.table.copy_within(..4, 256);
        let height = self.offset[1] as usize;

        for (i, column) in self.columns.iter_mut().enumerate() {
            let below = self.table[i & 255] as usize + height & 255;
            // The table goes on with its start.
            *column = [self.table[below], self.table[below + 1]];
        }
    }

    /// The noise at height 0. An idea from Cubiomes, which also keeps what belongs to that height.
    #[inline(always)]
    pub fn flat(&self, x: &Places, z: &Places) -> Lanes {
        let (cell_x, inside_x) = Self::split(x, self.offset[0]);
        let (cell_z, inside_z) = Self::split(z, self.offset[2]);
        let inside_y = [(self.offset[1] - self.offset[1].floor()) as f32; LANES];

        #[cfg(target_arch = "x86_64")]
        if cfg!(target_feature = "avx2") {
            return unsafe { self.flat_avx2(&cell_x, &cell_z, &inside_x, &inside_y, &inside_z) };
        }

        self.blend_plain(&cell_x, &[self.offset[1] as i32 & 255; LANES], &cell_z, &inside_x, &inside_y, &inside_z, &inside_y)
    }

    #[cfg(target_arch = "x86_64")]
    #[inline(always)]
    unsafe fn flat_avx2(&self, cx: &[i32; LANES], cz: &[i32; LANES], x: &Lanes, y: &Lanes, z: &Lanes) -> Lanes {
        use std::arch::x86_64::*;

        unsafe {
            let byte = _mm256_set1_epi32(255);
            let cz = _mm256_loadu_si256(cz.as_ptr().cast());
            // Every one of these reads four bytes: below and above, for this cell and the next one.
            let columns = _mm256_i32gather_epi32::<2>(self.columns.as_ptr().cast(), _mm256_loadu_si256(cx.as_ptr().cast()));
            // And these read the cell and the one behind it.
            let row = |column: __m256i| {
                let index = _mm256_and_si256(_mm256_add_epi32(_mm256_and_si256(column, byte), cz), byte);
                _mm256_i32gather_epi32::<1>(self.table.as_ptr().cast(), index)
            };
            let (h00, h01) = (row(columns), row(_mm256_srli_epi32::<8>(columns)));
            let (h10, h11) = (row(_mm256_srli_epi32::<16>(columns)), row(_mm256_srli_epi32::<24>(columns)));
            let ones = _mm256_set1_ps(1.0);
            let (x0, y0, z0) = (_mm256_loadu_ps(x.as_ptr()), _mm256_loadu_ps(y.as_ptr()), _mm256_loadu_ps(z.as_ptr()));
            let (x1, y1, z1) = (_mm256_sub_ps(x0, ones), _mm256_sub_ps(y0, ones), _mm256_sub_ps(z0, ones));
            let blend = |t: __m256, from: __m256, to: __m256| _mm256_fmadd_ps(t, _mm256_sub_ps(to, from), from);
            let (u, v, w) = (smooth_avx2(x0), smooth_avx2(y0), smooth_avx2(z0));
            let side = |shift: bool, z: __m256| {
                let hash = |hash: __m256i| if shift { _mm256_srli_epi32::<8>(hash) } else { hash };
                blend(v, blend(u, slope_avx2(hash(h00), x0, y0, z), slope_avx2(hash(h10), x1, y0, z)),
                    blend(u, slope_avx2(hash(h01), x0, y1, z), slope_avx2(hash(h11), x1, y1, z)))
            };
            let mut result = [0.0; LANES];
            _mm256_storeu_ps(result.as_mut_ptr(), blend(w, side(false, z0), side(true, z1)));
            result
        }
    }

    #[inline(always)]
    fn split(place: &Places, offset: f64) -> ([i32; LANES], Lanes) {
        #[cfg(target_arch = "x86_64")]
        if cfg!(target_feature = "avx2") {
            return unsafe { Self::split_avx2(place, offset) };
        }

        Self::split_plain(place, offset)
    }

    #[cfg(target_arch = "x86_64")]
    #[inline(always)]
    unsafe fn split_avx2(place: &Places, offset: f64) -> ([i32; LANES], Lanes) {
        use std::arch::x86_64::*;

        unsafe {
            let offset = _mm256_set1_pd(offset);
            // Added to a whole number, this moves it to the lowest bits. That also works for numbers beyond 32 bits.
            let magic = _mm256_set1_pd(6_755_399_441_055_744.0);
            let half = |from: usize| {
                let moved = _mm256_add_pd(_mm256_loadu_pd(place.as_ptr().add(from)), offset);
                let floor = _mm256_floor_pd(moved);
                (_mm256_castpd_ps(_mm256_add_pd(floor, magic)), _mm256_cvtpd_ps(_mm256_sub_pd(moved, floor)))
            };
            let ((cell_low, low), (cell_high, high)) = (half(0), half(4));
            let cells = _mm256_castps_pd(_mm256_shuffle_ps::<0b10_00_10_00>(cell_low, cell_high));
            let cells = _mm256_and_si256(_mm256_castpd_si256(_mm256_permute4x64_pd::<0b11_01_10_00>(cells)), _mm256_set1_epi32(255));
            let (mut cell, mut inside) = ([0; LANES], [0.0; LANES]);
            _mm256_storeu_si256(cell.as_mut_ptr().cast(), cells);
            _mm256_storeu_ps(inside.as_mut_ptr(), _mm256_set_m128(high, low));
            (cell, inside)
        }
    }

    #[inline(always)]
    fn split_plain(place: &Places, offset: f64) -> ([i32; LANES], Lanes) {
        let mut cell = [0; LANES];
        let mut inside = [0.0; LANES];

        for i in 0..LANES {
            let moved = place[i] + offset;
            let floor = moved.floor();
            cell[i] = floor as i64 as i32 & 255;
            inside[i] = (moved - floor) as f32;
        }

        (cell, inside)
    }

    /// The noise at eight places.
    #[inline(always)]
    pub fn at(&self, x: &Places, y: &Places, z: &Places) -> Lanes {
        let (cell_x, inside_x) = Self::split(x, self.offset[0]);
        let (cell_y, inside_y) = Self::split(y, self.offset[1]);
        let (cell_z, inside_z) = Self::split(z, self.offset[2]);
        self.blend(&cell_x, &cell_y, &cell_z, &inside_x, &inside_y, &inside_z, &inside_y)
    }

    /// Noise that is stretched into layers, for the oldest part of the terrain.
    #[inline(always)]
    pub fn layered(&self, x: &Places, y: &Places, z: &Places, layer: f64, limit: &Places) -> Lanes {
        let (cell_x, inside_x) = Self::split(x, self.offset[0]);
        let (cell_y, inside_y) = Self::split(y, self.offset[1]);
        let (cell_z, inside_z) = Self::split(z, self.offset[2]);
        let mut stretched = inside_y;

        if layer != 0.0 {
            stretched = Self::stretch(&inside_y, layer, limit);
        }

        self.blend(&cell_x, &cell_y, &cell_z, &inside_x, &stretched, &inside_z, &inside_y)
    }

    #[inline(always)]
    fn stretch(inside: &Lanes, layer: f64, limit: &Places) -> Lanes {
        const A_BIT: f64 = 1.0E-7f32 as f64;

        #[cfg(target_arch = "x86_64")]
        if cfg!(target_feature = "avx2") {
            use std::arch::x86_64::*;

            return unsafe {
                let half = |from: usize| {
                    let inside = _mm256_cvtps_pd(_mm_loadu_ps(inside.as_ptr().add(from)));
                    let limit = _mm256_loadu_pd(limit.as_ptr().add(from));
                    let limited = _mm256_and_pd(_mm256_cmp_pd::<_CMP_GE_OQ>(limit, _mm256_setzero_pd()), _mm256_cmp_pd::<_CMP_LT_OQ>(limit, inside));
                    let height = _mm256_blendv_pd(inside, limit, limited);
                    let layer = _mm256_set1_pd(layer);
                    let layers = _mm256_floor_pd(_mm256_add_pd(_mm256_div_pd(height, layer), _mm256_set1_pd(A_BIT)));
                    _mm256_cvtpd_ps(_mm256_sub_pd(inside, _mm256_mul_pd(layers, layer)))
                };
                let mut result = [0.0; LANES];
                _mm256_storeu_ps(result.as_mut_ptr(), _mm256_set_m128(half(4), half(0)));
                result
            };
        }

        std::array::from_fn(|i| {
            let inside = f64::from(inside[i]);
            let height = if limit[i] >= 0.0 && limit[i] < inside { limit[i] } else { inside };
            (inside - (height / layer + A_BIT).floor() * layer) as f32
        })
    }

    #[inline(always)]
    fn blend(&self, cx: &[i32; LANES], cy: &[i32; LANES], cz: &[i32; LANES], x: &Lanes, y: &Lanes, z: &Lanes, smooth_y: &Lanes) -> Lanes {
        #[cfg(target_arch = "x86_64")]
        if cfg!(target_feature = "avx2") {
            return unsafe { self.blend_avx2(cx, cy, cz, x, y, z, smooth_y) };
        }

        self.blend_plain(cx, cy, cz, x, y, z, smooth_y)
    }

    #[inline(always)]
    fn blend_plain(&self, cx: &[i32; LANES], cy: &[i32; LANES], cz: &[i32; LANES], x: &Lanes, y: &Lanes, z: &Lanes, smooth_y: &Lanes) -> Lanes {
        let at = |index: i32| self.table[(index & 255) as usize] as i32;
        std::array::from_fn(|i| {
            let (a, b) = (at(cx[i]), at(cx[i] + 1));
            let corners = [at(a + cy[i]), at(b + cy[i]), at(a + cy[i] + 1), at(b + cy[i] + 1)];
            let slope = |corner: usize, up: i32| {
                let hash = at(corners[corner] + cz[i] + up) & 15;
                let (dx, dy, dz) = (x[i] - (corner & 1) as f32, y[i] - (corner >> 1) as f32, z[i] - up as f32);
                let u = if hash < 8 { dx } else { dy };
                let v = if hash < 4 { dy } else if hash == 12 || hash == 14 { dx } else { dz };
                (if hash & 1 == 0 { u } else { -u }) + if hash & 2 == 0 { v } else { -v }
            };
            let (u, v, w) = (smooth(x[i]), smooth(smooth_y[i]), smooth(z[i]));
            let side = |up: i32| lerp(v, lerp(u, slope(0, up), slope(1, up)), lerp(u, slope(2, up), slope(3, up)));
            lerp(w, side(0), side(1))
        })
    }

    #[cfg(target_arch = "x86_64")]
    #[inline(always)]
    #[allow(clippy::too_many_arguments)]
    unsafe fn blend_avx2(&self, cx: &[i32; LANES], cy: &[i32; LANES], cz: &[i32; LANES], x: &Lanes, y: &Lanes, z: &Lanes, smooth_y: &Lanes) -> Lanes {
        use std::arch::x86_64::*;

        unsafe {
            let byte = _mm256_set1_epi32(255);
            let one = _mm256_set1_epi32(1);
            let table = self.table.as_ptr().cast::<i32>();
            let at = |index: __m256i| _mm256_and_si256(_mm256_i32gather_epi32::<1>(table, _mm256_and_si256(index, byte)), byte);
            let ints = |values: &[i32; LANES]| _mm256_loadu_si256(values.as_ptr().cast());
            let (cx, cy, cz) = (ints(cx), ints(cy), ints(cz));
            let ones = _mm256_set1_ps(1.0);
            let x0 = _mm256_loadu_ps(x.as_ptr());
            let y0 = _mm256_loadu_ps(y.as_ptr());
            let z0 = _mm256_loadu_ps(z.as_ptr());
            let x1 = _mm256_sub_ps(x0, ones);
            let y1 = _mm256_sub_ps(y0, ones);
            let z1 = _mm256_sub_ps(z0, ones);
            let a = _mm256_add_epi32(at(cx), cy);
            let b = _mm256_add_epi32(at(_mm256_add_epi32(cx, one)), cy);
            let c00 = _mm256_add_epi32(at(a), cz);
            let c10 = _mm256_add_epi32(at(b), cz);
            let c01 = _mm256_add_epi32(at(_mm256_add_epi32(a, one)), cz);
            let c11 = _mm256_add_epi32(at(_mm256_add_epi32(b, one)), cz);
            let slope = |hash: __m256i, x: __m256, y: __m256, z: __m256| {
                // The lowest four bits choose a direction. Shifting them to the front makes them work as signs.
                let bit3 = _mm256_castsi256_ps(_mm256_slli_epi32::<28>(hash));
                let bit2 = _mm256_castsi256_ps(_mm256_slli_epi32::<29>(hash));
                let bit1 = _mm256_slli_epi32::<30>(hash);
                let bit0 = _mm256_slli_epi32::<31>(hash);
                let sign = _mm256_set1_epi32(i32::MIN);
                let u = _mm256_blendv_ps(x, y, bit3);
                let special = _mm256_castsi256_ps(_mm256_cmpeq_epi32(_mm256_and_si256(hash, _mm256_set1_epi32(13)), _mm256_set1_epi32(12)));
                let far = _mm256_blendv_ps(z, x, special);
                let v = _mm256_blendv_ps(y, far, _mm256_or_ps(bit3, bit2));
                _mm256_add_ps(
                    _mm256_xor_ps(u, _mm256_castsi256_ps(_mm256_and_si256(bit0, sign))),
                    _mm256_xor_ps(v, _mm256_castsi256_ps(_mm256_and_si256(bit1, sign))),
                )
            };
            let blend = |t: __m256, from: __m256, to: __m256| _mm256_fmadd_ps(t, _mm256_sub_ps(to, from), from);
            let smooth = |t: __m256| {
                let inner = _mm256_fmadd_ps(t, _mm256_fmsub_ps(t, _mm256_set1_ps(6.0), _mm256_set1_ps(15.0)), _mm256_set1_ps(10.0));
                _mm256_mul_ps(_mm256_mul_ps(_mm256_mul_ps(t, t), t), inner)
            };
            let u = smooth(x0);
            let v = smooth(_mm256_loadu_ps(smooth_y.as_ptr()));
            let w = smooth(z0);
            let near = blend(v, blend(u, slope(at(c00), x0, y0, z0), slope(at(c10), x1, y0, z0)), blend(u, slope(at(c01), x0, y1, z0), slope(at(c11), x1, y1, z0)));
            let next = |hash: __m256i| at(_mm256_add_epi32(hash, one));
            let far = blend(v, blend(u, slope(next(c00), x0, y0, z1), slope(next(c10), x1, y0, z1)), blend(u, slope(next(c01), x0, y1, z1), slope(next(c11), x1, y1, z1)));
            let mut result = [0.0; LANES];
            _mm256_storeu_ps(result.as_mut_ptr(), blend(w, near, far));
            result
        }
    }
}

/// How the noise rises from a corner. The lowest four bits choose a direction, and work as signs once they are in front.
#[cfg(target_arch = "x86_64")]
#[inline(always)]
unsafe fn slope_avx2(hash: std::arch::x86_64::__m256i, x: std::arch::x86_64::__m256, y: std::arch::x86_64::__m256, z: std::arch::x86_64::__m256) -> std::arch::x86_64::__m256 {
    use std::arch::x86_64::*;

    unsafe {
        let bit3 = _mm256_castsi256_ps(_mm256_slli_epi32::<28>(hash));
        let bit2 = _mm256_castsi256_ps(_mm256_slli_epi32::<29>(hash));
        let sign = _mm256_set1_epi32(i32::MIN);
        let bit1 = _mm256_castsi256_ps(_mm256_and_si256(_mm256_slli_epi32::<30>(hash), sign));
        let bit0 = _mm256_castsi256_ps(_mm256_slli_epi32::<31>(hash));
        let u = _mm256_blendv_ps(x, y, bit3);
        let special = _mm256_castsi256_ps(_mm256_cmpeq_epi32(_mm256_and_si256(hash, _mm256_set1_epi32(13)), _mm256_set1_epi32(12)));
        let v = _mm256_blendv_ps(y, _mm256_blendv_ps(z, x, special), _mm256_or_ps(bit3, bit2));
        _mm256_add_ps(_mm256_xor_ps(u, bit0), _mm256_xor_ps(v, bit1))
    }
}

#[cfg(target_arch = "x86_64")]
#[inline(always)]
unsafe fn smooth_avx2(t: std::arch::x86_64::__m256) -> std::arch::x86_64::__m256 {
    use std::arch::x86_64::*;

    unsafe {
        let inner = _mm256_fmadd_ps(t, _mm256_fmsub_ps(t, _mm256_set1_ps(6.0), _mm256_set1_ps(15.0)), _mm256_set1_ps(10.0));
        _mm256_mul_ps(_mm256_mul_ps(_mm256_mul_ps(t, t), t), inner)
    }
}

#[inline(always)]
fn smooth(t: f32) -> f32 {
    t * t * t * (t * (t * 6.0 - 15.0) + 10.0)
}

#[inline(always)]
pub fn lerp(t: f32, from: f32, to: f32) -> f32 {
    from + t * (to - from)
}

/// Noise that adds up several octaves, twice. Everything that does not depend on the seed.
#[derive(Clone, Debug)]
pub struct NoiseShape {
    name: Name,
    /// The hash of the name, the frequency and the weight of every octave that counts, the largest shapes first.
    octaves: Vec<(Name, f64, f32)>,
}

/// How the newer noises are made as loud as all the others.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Normalize {
    Never,
    Always,
    Legacy,
}

/// How far a single octave usually is from zero, as the game measured it.
const DEVIATION: f64 = 0.270_224_783_124_521_1;

/// The second half is stretched a tiny bit, so the two do not line up.
const STRETCH: f64 = 1.018_126_888_217_522_7;

impl NoiseShape {
    pub fn new(seed_name: &str, first_octave: i32, amplitudes: &[f64]) -> Self {
        let used: Vec<usize> = (0..amplitudes.len()).filter(|&i| amplitudes[i] != 0.0).collect();
        let span = used.last().map_or(0, |last| last - used[0]);
        let factor = 0.166_666_666_666_666_66 / (0.1 * (1.0 + 1.0 / (span + 1) as f64));
        let count = amplitudes.len() as i32;
        let loudest = 2f64.powi(count - 1) / (2f64.powi(count) - 1.0);
        let octaves = used.into_iter().map(|i| {
            let octave = first_octave + i as i32;
            (Name::new(&format!("octave_{octave}")), 2f64.powi(octave), (amplitudes[i] * loudest * 0.5f64.powi(i as i32) * factor) as f32)
        }).collect();
        Self { name: Name::new(seed_name), octaves }
    }

    /// The way it is written since Minecraft 26.3.
    pub fn newer(seed_name: &str, base_octave: i32, base_amplitude: f64, weights: &[f64], normalize: Normalize) -> Self {
        let count = weights.len() as i32;
        let first = if normalize == Normalize::Never { base_amplitude } else { base_amplitude * 2f64.powi(count - 1) / (2f64.powi(count) - 1.0) };
        let used: Vec<(i32, f64)> = (0..count).zip(weights).filter(|(_, weight)| **weight != 0.0).map(|(i, weight)| (i, first * 0.5f64.powi(i) * weight)).collect();
        let sum: f64 = used.iter().map(|octave| octave.1.abs()).sum();
        let spread = used.iter().map(|octave| (DEVIATION * octave.1).powi(2)).sum::<f64>().sqrt() * 2f64.sqrt();
        let mut factor = if spread == 0.0 { 0.0 } else { sum / 3.0 / spread };

        if normalize == Normalize::Legacy && factor != 0.0 {
            let span = used[used.len() - 1].0 - used[0].0;
            factor = base_amplitude * 0.5 / 3.0 / (0.1 * (1.0 + 1.0 / f64::from(span + 1)));
        }

        let octaves = used.into_iter().map(|(i, amplitude)| {
            (Name::new(&format!("octave_{}", base_octave + i)), 2f64.powi(base_octave + i), (factor * amplitude) as f32)
        }).collect();
        Self { name: Name::new(seed_name), octaves }
    }

    /// Without octaves that are smaller than a part of the largest one.
    pub fn simplified(mut self, smallest: f32) -> Self {
        let largest = self.octaves.iter().map(|octave| octave.2.abs()).fold(0.0, f32::max);
        self.octaves.retain(|octave| octave.2.abs() >= largest * smallest);
        self
    }

    /// Leaves out octaves whose bit is not set.
    pub fn keep(&mut self, mask: u32) {
        let mut bit = 0;
        self.octaves.retain(|_| {
            bit += 1;
            mask >> (bit - 1) & 1 == 1
        });
    }

    /// One bit for every octave.
    pub fn mask(&self) -> u32 {
        ((1u64 << self.octaves.len().min(32)) as u32).wrapping_sub(1)
    }

    pub fn name(&self) -> &Name {
        &self.name
    }

    pub fn octave_names(&self) -> Vec<Name> {
        self.octaves.iter().map(|octave| octave.0).collect()
    }

    /// The frequency of every octave in the first and in the second half, and the weight of both.
    pub fn layers(&self) -> impl Iterator<Item = (f32, f32, f32)> {
        self.octaves.iter().map(|&(_, frequency, weight)| (frequency as f32, (frequency * STRETCH) as f32, weight))
    }

    /// The result is never larger than this.
    pub fn largest(&self) -> f32 {
        self.octaves.iter().map(|octave| octave.2.abs()).sum::<f32>() * 2.1
    }

    /// How many octaves of space it needs.
    pub fn len(&self) -> usize {
        self.octaves.len() * 2
    }

    pub fn is_empty(&self) -> bool {
        self.octaves.is_empty()
    }

    pub fn shuffle(&self, positions: &Positions, space: &mut [Octave]) {
        let mut random = positions.of_name(&self.name);
        let count = self.octaves.len();

        for half in 0..2 {
            let positions = random.fork();

            for (i, (name, ..)) in self.octaves.iter().enumerate() {
                space[half * count + i].shuffle(&mut positions.of_name(name));
            }
        }
    }

    #[inline(always)]
    pub fn at(&self, space: &[Octave], x: &Places, y: &Places, z: &Places, mask: u32) -> Lanes {
        self.sum(space, mask, |octave, scale| octave.at(&x.map(|x| x * scale), &y.map(|y| y * scale), &z.map(|z| z * scale)))
    }

    /// At height 0, and only with the octaves of the mask.
    #[inline(always)]
    pub fn flat(&self, space: &[Octave], x: &Places, z: &Places, mask: u32) -> Lanes {
        self.sum(space, mask, |octave, scale| octave.flat(&x.map(|x| x * scale), &z.map(|z| z * scale)))
    }

    #[inline(always)]
    fn sum(&self, space: &[Octave], mask: u32, read: impl Fn(&Octave, f64) -> Lanes) -> Lanes {
        let count = self.octaves.len();
        let mut sum = [0.0; LANES];

        for (i, &(_, frequency, weight)) in self.octaves.iter().enumerate() {
            if mask >> i & 1 == 0 {
                continue;
            }

            for half in 0..2 {
                let scale = if half == 0 { frequency } else { frequency * STRETCH };
                let noise = read(&space[half * count + i], scale);

                for lane in 0..LANES {
                    sum[lane] += noise[lane] * weight;
                }
            }
        }

        sum
    }
}

/// The oldest noise of the game, which makes the ground uneven and full of overhangs.
#[derive(Clone, Debug, PartialEq)]
pub struct BlendedShape {
    pub xz_scale: f64,
    pub y_scale: f64,
    pub xz_factor: f64,
    pub y_factor: f64,
    pub smear: f64,
}

impl BlendedShape {
    pub const LEN: usize = 40;
    /// No octave is ever further away from zero: every corner adds up two numbers from -1 to 1.
    const MOST: f32 = 2.0;
    const OCTAVES: usize = 16;
    const CHOICES: usize = 8;

    pub fn shuffle(&self, positions: &Positions, space: &mut [Octave]) {
        let mut random = positions.of_name(&Name::new("minecraft:terrain"));
        space.iter_mut().for_each(|octave| octave.shuffle(&mut random));
    }

    #[inline(always)]
    pub fn at(&self, space: &[Octave], x: &Places, y: &Places, z: &Places) -> Lanes {
        let place = self.scaled(x, y, z);
        let mut main = [0.0; LANES];

        for i in 0..Self::CHOICES {
            let noise = self.octave(&space[2 * Self::OCTAVES + i], i, self.xz_factor, self.y_factor, &place);
            (0..LANES).for_each(|lane| main[lane] += noise[lane]);
        }

        let choice = main.map(|value| (value / 10.0 + 1.0) / 2.0);
        let mut ends = [[0.0; LANES]; 2];

        for (end, sum) in ends.iter_mut().enumerate() {
            // Most places only need one of the two.
            if choice.iter().any(|&value| if end == 0 { value < 1.0 } else { value > 0.0 }) {
                for i in 0..Self::OCTAVES {
                    let noise = self.octave(&space[end * Self::OCTAVES + i], i, 1.0, 1.0, &place);
                    (0..LANES).for_each(|lane| sum[lane] += noise[lane]);
                }
            }
        }

        std::array::from_fn(|lane| lerp(choice[lane].clamp(0.0, 1.0), ends[0][lane] / 512.0, ends[1][lane] / 512.0) / 128.0)
    }

    fn scaled(&self, x: &Places, y: &Places, z: &Places) -> [Places; 3] {
        let (scale_xz, scale_y) = (684.412 * self.xz_scale, 684.412 * self.y_scale);
        [x.map(|x| x * scale_xz), y.map(|y| y * scale_y), z.map(|z| z * scale_xz)]
    }

    #[inline(always)]
    fn octave(&self, octave: &Octave, i: usize, xz: f64, height: f64, place: &[Places; 3]) -> Lanes {
        let part = 1.0 / f64::from(1u32 << i);
        let factor = (1u32 << i) as f32;
        let y = place[1].map(|y| y / height * part);
        let layer = 684.412 * self.y_scale * self.smear / height * part;
        octave.layered(&place[0].map(|x| x / xz * part), &y, &place[2].map(|z| z / xz * part), layer, &y).map(|value| value * factor)
    }

    /// Between which numbers it is at the wanted places, exactly enough to know whether that is above the limit. The
    /// largest octaves come first, and the small ones hardly ever matter.
    #[inline(always)]
    pub fn around(&self, space: &[Octave], x: &Places, y: &Places, z: &Places, limit: &Lanes, wanted: u8) -> (Lanes, Lanes) {
        let place = self.scaled(x, y, z);
        let mut main = [0.0; LANES];

        for i in (0..Self::CHOICES).rev() {
            let noise = self.octave(&space[2 * Self::OCTAVES + i], i, self.xz_factor, self.y_factor, &place);
            (0..LANES).for_each(|lane| main[lane] += noise[lane]);
            let left = Self::MOST * ((1u32 << i) - 1) as f32;

            if (0..LANES).all(|lane| wanted >> lane & 1 == 0 || main[lane].abs() - left >= 10.0) {
                break;
            }
        }

        let choice = main.map(|value| ((value / 10.0 + 1.0) / 2.0).clamp(0.0, 1.0));
        let needed = [0, 1].map(|end| (0..LANES).any(|lane| wanted >> lane & 1 != 0 && choice[lane] != 1.0 - end as f32));
        let mut ends = [[0.0; LANES]; 2];
        let (mut middle, mut off) = ([0.0; LANES], 0.0);

        for i in (0..Self::OCTAVES).rev() {
            for (end, sum) in ends.iter_mut().enumerate().filter(|(end, _)| needed[*end]) {
                let noise = self.octave(&space[end * Self::OCTAVES + i], i, 1.0, 1.0, &place);
                (0..LANES).for_each(|lane| sum[lane] += noise[lane]);
            }

            middle = std::array::from_fn(|lane| lerp(choice[lane], ends[0][lane] / 512.0, ends[1][lane] / 512.0) / 128.0);
            off = Self::MOST * ((1u32 << i) - 1) as f32 / 65_536.0;

            if (0..LANES).all(|lane| wanted >> lane & 1 == 0 || (middle[lane] - limit[lane]).abs() > off) {
                break;
            }
        }

        (std::array::from_fn(|lane| if wanted >> lane & 1 != 0 { middle[lane] - off } else { f32::NEG_INFINITY }),
         std::array::from_fn(|lane| if wanted >> lane & 1 != 0 { middle[lane] + off } else { f32::INFINITY }))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn number(random: &mut Xoroshiro, size: f64) -> f64 {
        (random.next_f64() - 0.5) * size
    }

    #[test]
    fn splits_the_same_with_and_without_special_instructions() {
        let mut random = Xoroshiro::of_seed(3);

        for size in [1.0, 1000.0, 3.0e7, 1.0e12] {
            for _ in 0..200 {
                let place = std::array::from_fn(|_| number(&mut random, size));
                let offset = random.next_f64() * 256.0;
                assert_eq!(Octave::split(&place, offset), Octave::split_plain(&place, offset));
            }
        }
    }

    #[test]
    fn stops_adding_octaves_only_when_the_answer_is_certain() {
        let shape = BlendedShape { xz_scale: 0.25, y_scale: 0.125, xz_factor: 80.0, y_factor: 160.0, smear: 8.0 };
        let mut random = Xoroshiro::of_seed(8);
        let mut space = vec![Octave::EMPTY; BlendedShape::LEN];
        shape.shuffle(&random.fork(), &mut space);

        for _ in 0..500 {
            let (x, z) = (std::array::from_fn(|_| number(&mut random, 1.0e5).floor()), std::array::from_fn(|_| number(&mut random, 1.0e5).floor()));
            let y = std::array::from_fn(|_| number(&mut random, 300.0).floor());
            let limit = std::array::from_fn(|_| number(&mut random, 1.0) as f32);
            let real = shape.at(&space, &x, &y, &z);
            let (low, high) = shape.around(&space, &x, &y, &z, &limit, 0b1011_0111);

            for lane in 0..LANES {
                assert!(low[lane] - 1.0e-5 <= real[lane] && real[lane] <= high[lane] + 1.0e-5);
                assert!(0b1011_0111 >> lane & 1 == 0 || low[lane] >= limit[lane] || high[lane] <= limit[lane], "it is still open");
            }
        }
    }
}
