//! Writes the programs that sort out seeds, which only have to know roughly how high the ground is at a few hundred places.
//!
//! Whatever shuffles the table of an octave also calculates its noise at all of those places. So the table never leaves the
//! fast memory, and the program after it only has to add up bytes.

use crate::gpu::{THREADS, WHOLE_TABLES, float};
use crate::program::Program;
use crate::search::RANGE;
use std::fmt::Write;

/// Threads that shuffle at the same time. Each one has a table of its own in the fast memory.
pub const SHUFFLE_THREADS: usize = 64;
/// Long waves have the same corners for many places, so what those add to a column is calculated first. This many corners
/// in one direction are possible, as long as that saves some work.
const MOST_CORNERS: usize = 12;
/// What a byte means: noise times this. Noise is never larger than about 1, and its slope is never larger than about 4.
const VALUE_GAIN: f32 = 119.0;
const SLOPE_GAIN: f32 = 28.0;

/// One octave of a noise at all places of the lattice. With slopes, there are three of these behind each other: the noise
/// itself, and how fast it changes to the east and to the south.
pub struct Plane {
    pub octave: usize,
    /// Where it is in the memory of a seed.
    pub at: usize,
    pub frequency: f32,
    pub weight: f32,
    pub shift: [f32; 2],
    pub is_column: bool,
    pub is_sloped: bool,
}

/// The octaves of a noise together, and the variable for them.
pub struct Sum {
    pub name: String,
    pub is_sloped: bool,
    pub planes: Vec<Plane>,
}

/// Which places there are.
#[derive(Clone, Copy)]
pub struct Places {
    pub origin: [i32; 2],
    pub columns: usize,
    pub rows: usize,
    pub step: i32,
}

impl Places {
    /// The rows of a column fill whole numbers, with four of them in each.
    fn column_words(&self) -> usize {
        self.rows.div_ceil(4)
    }

    pub fn plane_words(&self) -> usize {
        (self.columns * self.column_words()).next_multiple_of(4)
    }

    /// How many corners a column has at most, if that is less work than calculating those of every place.
    fn corners(&self, plane: &Plane) -> usize {
        let cells = (((self.rows - 1) as i32 * self.step + 3) as f32 * plane.frequency.abs()) as usize + 2;
        if cells < MOST_CORNERS && (cells + 1) * 5 <= self.rows * 6 { cells + 1 } else { 0 }
    }
}

/// Reads all noise of a place.
pub fn read(sums: &[Sum], places: &Places) -> String {
    let mut code = String::new();

    if sums.is_empty() {
        return code;
    }

    let _ = writeln!(code, "    first_word = start + uint(lattice.x * {} + (lattice.y >> 2));\n    turn = (lattice.y & 3) << 3;", places.column_words());
    // Whole numbers are added up faster, because only the sum has to become one with a fraction.
    let one = |sum: &Sum, part: usize| {
        let gain = if part == 0 { VALUE_GAIN } else { SLOPE_GAIN };
        let weights: Vec<f64> = sum.planes.iter().map(|plane| f64::from(plane.weight) * if part == 0 { 1.0 } else { f64::from(plane.frequency) } / f64::from(gain)).collect();
        let all: f64 = weights.iter().map(|weight| weight.abs()).sum();
        let scale = if all > 0.0 { f64::from(1 << 22) / all / 255.0 } else { 1.0 };
        let list: Vec<String> = sum.planes.iter().zip(&weights).map(|(plane, weight)| format!("plane({}u) * {}", plane.at + part * places.plane_words(), (weight * scale).round() as i32)).collect();
        // Half of a step more, because the bytes are rounded down.
        format!("float({}) * {} + {}", if list.is_empty() { "0".into() } else { list.join(" + ") }, float((1.0 / scale) as f32), float((weights.iter().sum::<f64>() * -127.5) as f32))
    };

    for sum in sums {
        let _ = if sum.is_sloped {
            writeln!(code, "    vec3 {} = vec3({}, {}, {});", sum.name, one(sum, 0), one(sum, 1), one(sum, 2))
        } else {
            writeln!(code, "    float {} = {};", sum.name, one(sum, 0))
        };
    }

    code
}

pub const READ: &str = "
// Which place of the lattice this is, and where the bytes for it are.
ivec2 lattice;
uint first_word;
int turn;
int plane(uint at) { return int(shuffled[first_word + at] >> turn & 255u); }
";

/// Numbers with 64 bits are not in every version of the language, but every driver knows them, and most cards can move the
/// digits of two numbers together at once.
const HEAD: &str = "#version 430 core
#ifdef GL_ARB_gpu_shader_int64
#extension GL_ARB_gpu_shader_int64 : enable
#endif
";

const RANDOM: &str = "
// The lower half of two numbers that are moved to the right together.
#ifdef GL_ARB_gpu_shader_int64
uint after(uint high, uint low, int by) { return unpackUint2x32(packUint2x32(uvec2(low, high)) >> by).x; }
#else
uint after(uint high, uint low, int by) { return by == 0 ? low : high << 32 - by | low >> by; }
#endif
// The random numbers of the game. A state has two numbers with 64 bits.
uint a_low, a_high, b_low, b_high;
uint next() {
    uint carry, low = uaddCarry(a_low, b_low, carry), high = a_high + b_high + carry;
    uint result = after(low, high, 15) + a_low;
    b_low ^= a_low;
    b_high ^= a_high;
    uint new_low = after(a_high, a_low, 15) ^ b_low ^ b_low << 21;
    a_high = after(a_low, a_high, 15) ^ b_high ^ after(b_high, b_low, 11);
    a_low = new_low;
    new_low = after(b_low, b_high, 4);
    b_high = after(b_high, b_low, 4);
    b_low = new_low;
    return result;
}
// All 64 bits of the next one.
uvec2 next_two() {
    uint carry, low = uaddCarry(a_low, b_low, carry), high = a_high + b_high + carry;
    uint other = uaddCarry(after(low, high, 15), a_low, carry);
    uvec2 result = uvec2(other, after(high, low, 15) + a_high + carry);
    next();
    return result;
}
float next_offset() { return float(next_two().y >> 8) * (256.0 / 16777216.0); }
// The game throws away one of a few million numbers here, which does not matter for sorting out seeds.
uint next_below(uint bound) {
    uint high, low;
    umulExtended(next(), bound, high, low);
    return high;
}
// What is at one place gets another random one from the places after it. Nothing reads the place itself after that.
uint take(uint place, uint word_at, int turn) {
    uint other = place + next_below(256u - place), at = own | other << 4 & 0xfc0u;
    int other_turn = int(other << 3 & 31u);
    uint word = table[at], value = word >> other_turn;
    table[at] = word ^ ((value ^ table[word_at] >> turn) & 255u) << other_turn;
    return (value & 255u) << turn;
}
";

const NOISE: &str = "
// The lowest byte is the one with that number. The others are from somewhere else.
uint entry(int index) { return table[own | uint(index) << 4 & 0xfc0u] >> (index << 3 & 31); }
// Four that are next to each other.
uint entries(int index) {
    uint at = uint(index) << 4;
    return after(table[own | at + 64u & 0xfc0u], table[own | at & 0xfc0u], index << 3 & 31);
}
int up;
ivec2 above(int x) {
    uint two = entries(int(entry(x) & 255u) + up);
    return ivec2(two & 255u, two >> 8 & 255u);
}
// A whole number in the lowest digits of one with a fraction, which is a lot faster than the usual way.
const float WHOLE = 12582912.0;
ivec4 whole(vec4 value) { return floatBitsToInt(value + WHOLE) - 0x4b400000; }
// The cell of a place, and how far it is from the middle of that.
int split(float place, out float middle) {
    precise float near = place + WHOLE;
    precise float back = near - WHOLE;
    middle = place - back;
    return floatBitsToInt(near);
}
// How much the end of a cell counts, and how fast that changes.
float blend_of(float middle) { return middle * (middle * middle * (middle * middle * 6.0 - 5.0) + 1.875) + 0.5; }
float change_of(float middle) { return middle * middle * (middle * middle * 30.0 - 15.0) + 1.875; }

vec4 layer;
vec3 start;
// How much the corners below and above count, and how far those are from height 0.
vec2 level, rise;
// The four are the corners in the west below and above, and the same in the east: where the last lookups start, and how
// much a step of a direction counts, to the east, up, and to the south.
ivec4 base, to_east, to_up, to_south, slope_east, slope_up, slope_south, bias;
void go_to_column(int x, bool is_sloped) {
    float middle;
    int cell = split((float(x) + layer.y) * layer.x + start.x, middle);
    base = ivec4(above(cell), above(cell + 1));
    float blend = blend_of(middle);
    vec4 far = vec4(middle + 0.5, middle + 0.5, middle - 0.5, middle - 0.5);
    vec4 both = vec4((1.0 - blend) * level, blend * level) * VALUE_SCALE;
    to_east = whole(both * far);
    to_up = whole(both * rise.xyxy);
    to_south = whole(both);
    bias = ivec4(to_east.x + to_east.y + to_east.z + to_east.w + to_up.x + to_up.y + to_up.z + to_up.w, to_south.x + to_south.y + to_south.z + to_south.w, 0, 0);
    if (is_sloped) {
        vec4 change = vec4(-level, level) * (change_of(middle) * SLOPE_SCALE), more = both * (SLOPE_SCALE / VALUE_SCALE);
        slope_east = whole(change * far + more);
        slope_up = whole(change * rise.xyxy);
        slope_south = whole(change);
        bias.z = slope_east.x + slope_east.y + slope_east.z + slope_east.w + slope_up.x + slope_up.y + slope_up.z + slope_up.w;
        bias.w = slope_south.x + slope_south.y + slope_south.z + slope_south.w;
    }
}
// How much the two corners of a row count, and how much those change to the south.
ivec4 weights, slope_weights;
int go_to_row(int z, bool is_sloped) {
    float middle;
    int cell = split((float(z) + layer.z) * layer.x + start.z, middle);
    float blend = blend_of(middle), rest = 1.0 - blend;
    vec2 far = vec2(middle + 0.5, middle - 0.5);
    weights = whole(vec4(rest, rest * far.x, blend, blend * far.y) * ROW_SCALE);
    if (is_sloped) {
        float change = change_of(middle);
        slope_weights = whole(vec4(-change, rest - change * far.x, change, blend + change * far.y) * (ROW_SCALE * SLOPE_SCALE / VALUE_SCALE));
    }
    return cell;
}
// The directions are 0, 1 or 2 here instead of -1, 0 or 1. The numbers have all 16 of them with 2 bits for each.
void add_corner(uint value, int i, bool is_sloped, inout ivec4 sum) {
    uint way = value & 30u;
    int east = int(EAST >> way & 3u), high = int(UP >> way & 3u), south = int(SOUTH >> way & 3u);
    sum.x += east * to_east[i] + high * to_up[i];
    sum.y += south * to_south[i];
    if (is_sloped) {
        sum.z += east * slope_east[i] + high * slope_up[i];
        sum.w += south * slope_south[i];
    }
}
// What the corners of a column with the same row add: at that row, and for every step from it to the south.
ivec4 corners(uvec4 four, bool is_sloped) {
    ivec4 sum = -bias;
    add_corner(four.x, 0, is_sloped, sum);
    add_corner(four.y, 1, is_sloped, sum);
    add_corner(four.z, 2, is_sloped, sum);
    add_corner(four.w, 3, is_sloped, sum);
    return sum;
}
int between(ivec2 one, ivec2 two, ivec4 by) { return one.x * by.x + one.y * by.y + two.x * by.z + two.y * by.w; }
uvec4 ready[3];
void put(int part, uint at, uint four) {
    ready[part] = uvec4(ready[part].yzw, four);
    if ((at & 3u) == 3u) result[at >> 2] = ready[part];
}
void write_plane(uint first, int most_corners, ivec2 clear, bool is_sloped) {
    int lowest = 0;
    if (HAS_CORNERS && most_corners > 0) lowest = go_to_row(layer.x < 0.0 ? origin.y + LAST_ROW & clear.y : origin.y & clear.y, false);
    for (int column = 0; column < COLUMNS; column++) {
        go_to_column(origin.x + column * step_size & clear.x, is_sloped);
        if (HAS_CORNERS && most_corners > 0) {
            for (int i = 0; i < most_corners; i += 4) {
                uvec4 four = uvec4(entries(base.x + lowest + i), entries(base.y + lowest + i), entries(base.z + lowest + i), entries(base.w + lowest + i));
                for (int k = 0; k < 4 && i + k < most_corners; k++) {
                    ivec4 sum = corners(k == 0 ? four << 1 : four >> k * 8 - 1, is_sloped);
                    uint at = own | uint(i + k) << 6;
                    pairs[at] = sum.xy;
                    if (is_sloped) slope_pairs[at] = sum.zw;
                }
            }
        }
        for (int word = 0; word < COLUMN_WORDS; word++) {
            uint value = 0u, east = 0u, south = 0u;
            for (int k = 0; k < 4; k++) {
                int cell = go_to_row(origin.y + (word * 4 + k) * step_size & clear.y, is_sloped);
                ivec4 one, two;
                if (HAS_CORNERS && most_corners > 0) {
                    uint at = own | uint(cell - lowest) << 6;
                    one.xy = pairs[at];
                    two.xy = pairs[at + 64u];
                    if (is_sloped) { one.zw = slope_pairs[at]; two.zw = slope_pairs[at + 64u]; }
                } else if (HAS_PLACES) {
                    uvec4 four = uvec4(entries(base.x + cell), entries(base.y + cell), entries(base.z + cell), entries(base.w + cell));
                    one = corners(four << 1, is_sloped);
                    two = corners(four >> 7, is_sloped);
                }
                value = value >> 8 | uint(between(one.xy, two.xy, weights) ^ 0x80000000) & 0xff000000u;
                if (is_sloped) {
                    east = east >> 8 | uint(between(one.zw, two.zw, weights) ^ 0x80000000) & 0xff000000u;
                    south = south >> 8 | uint(between(one.xy, two.xy, slope_weights) ^ 0x80000000) & 0xff000000u;
                }
            }
            uint at = first + uint(column * COLUMN_WORDS + word);
            put(0, at, value);
            if (is_sloped) { put(1, at + PLANE_WORDSu, east); put(2, at + PLANE_WORDSu * 2u, south); }
        }
    }
    // The last numbers of a plane do not mean anything.
    for (uint at = first + uint(COLUMNS * COLUMN_WORDS); (at & 3u) != 0u; at++) {
        put(0, at, 0u);
        if (is_sloped) { put(1, at + PLANE_WORDSu, 0u); put(2, at + PLANE_WORDSu * 2u, 0u); }
    }
}
";

/// The program that shuffles, and what it reads. `whole` is code for octaves that are also needed as a table.
pub struct Shuffle<'a> {
    pub program: &'a Program,
    pub sums: &'a [Sum],
    pub places: Places,
    /// All numbers for a seed.
    pub words: usize,
    /// How seeds are found: the buffer for that, how many there are, and which one this is.
    pub chosen: &'a str,
    pub count: &'a str,
    pub seed: &'a str,
    /// Where the whole tables of octaves are, and the code for those.
    pub whole: &'a dyn Fn(usize) -> u32,
    pub whole_code: &'a str,
}

/// The directions of the noise of the game with 2 bits for each: 0, 1 or 2 for -1, 0 or 1.
fn ways(axis: i32) -> String {
    let bits = (0..16u32).fold(0u32, |all, hash| {
        let (first, second) = (if hash < 8 { 0 } else { 1 }, if hash < 4 { 1 } else if hash == 12 || hash == 14 { 0 } else { 2 });
        let one = |on: bool, minus: bool| if !on { 0i32 } else if minus { -1 } else { 1 };
        all | ((one(first == axis, hash & 1 != 0) + one(second == axis, hash & 2 != 0) + 1) as u32) << (hash * 2)
    });
    format!("{bits}u")
}

impl Shuffle<'_> {
    /// The program and the numbers that it reads.
    pub fn write(&self) -> (String, Vec<u32>) {
        let mut names: Vec<[u32; 4]> = Vec::new();

        for noise in &self.program.noises {
            let octaves = noise.octave_names();

            for half in 0..2 {
                for octave in &octaves {
                    names.extend([noise.name().words(), octave.words(), [half, 0, 0, 0]]);
                }
            }
        }

        let octaves = names.len() / 3;
        let mut planes: Vec<&Plane> = self.sums.iter().flat_map(|sum| &sum.planes).collect();
        // Those with corners and those with slopes are always together, so the threads take the same way.
        planes.sort_by_key(|plane| plane.octave);

        for octave in 0..octaves {
            let first = planes.partition_point(|plane| plane.octave < octave);
            let end = planes.partition_point(|plane| plane.octave <= octave);
            names.push([first as u32, end as u32, (self.whole)(octave), 0]);
        }

        let first_plane = names.len();
        let corners: Vec<usize> = planes.iter().map(|plane| self.places.corners(plane)).collect();
        names.extend(planes.iter().zip(&corners).flat_map(|(plane, &corners)| [
            [plane.frequency.to_bits(), plane.shift[0].to_bits(), plane.shift[1].to_bits(), plane.at as u32],
            [corners as u32, if plane.is_column { !3 } else { !0 }, u32::from(plane.is_sloped), 0],
        ]));
        let most_corners = corners.iter().copied().max().unwrap_or(0);
        let has_slopes = planes.iter().any(|plane| plane.is_sloped);
        let places = &self.places;
        let pairs = if most_corners == 0 { "ivec2 pairs[1], slope_pairs[1];".into() } else {
            format!("shared ivec2 pairs[{}];\nshared ivec2 slope_pairs[{}];", SHUFFLE_THREADS * most_corners, if has_slopes { SHUFFLE_THREADS * most_corners } else { 1 })
        };
        let noise = NOISE.replace("EAST >>", &format!("{} >>", ways(0))).replace("UP >>", &format!("{} >>", ways(1))).replace("SOUTH >>", &format!("{} >>", ways(2)))
            .replace("ROW_SCALE", "16384.0").replace("VALUE_SCALE", &float(VALUE_GAIN * 1024.0)).replace("SLOPE_SCALE", &float(SLOPE_GAIN * 1024.0))
            .replace("HAS_CORNERS", &(most_corners > 0).to_string()).replace("HAS_PLACES", &corners.contains(&0).to_string())
            .replace("COLUMN_WORDS", &places.column_words().to_string()).replace("PLANE_WORDS", &places.plane_words().to_string())
            .replace("COLUMNS", &places.columns.to_string()).replace("LAST_ROW", &((places.rows - 1) as i32 * places.step).to_string())
            .replace("step_size", &places.step.to_string());
        let sloped = if has_slopes { "what.z == 1u" } else { "false" };
        let Self { chosen, count, seed, whole_code, .. } = self;
        let code = format!("{HEAD}layout(local_size_x = {SHUFFLE_THREADS}) in;
layout(std430, binding = 0) readonly buffer Seeds {{ uvec4 seeds[]; }};
// Written four at a time, because every single write is a lot of work for the memory.
layout(std430, binding = 1) writeonly buffer Tables {{ uvec4 result[]; }};
layout(std140, binding = 0) uniform Names {{ uvec4 names[{names}]; }};
layout(location = 0) uniform uint count;
layout(location = 4) uniform ivec2 origin;
{chosen}// All threads work on the same place of their own table at the same time. The numbers of different threads are next to each
// other, because a card can only read numbers together that are.
shared uint table[{SHUFFLE_THREADS} * 64];
{pairs}
uint own;
{RANDOM}{noise}{whole_functions}
void main() {{
    uint octave = gl_WorkGroupID.x;
    own = gl_LocalInvocationID.x;
    uint seed = gl_WorkGroupID.y * {SHUFFLE_THREADS}u + own;
    if (seed >= {count}) return;
    uvec4 state = names[octave * 3u] ^ seeds[{seed}];
    a_low = state.x; a_high = state.y; b_low = state.z; b_high = state.w;
    if (names[octave * 3u + 2u].x == 1u) {{ next(); next(); }}
    uvec2 low = next_two();
    uvec2 high = next_two();
    state = names[octave * 3u + 1u] ^ uvec4(low, high);
    a_low = state.x; a_high = state.y; b_low = state.z; b_high = state.w;
    vec3 offset;
    offset.x = next_offset();
    offset.y = next_offset();
    offset.z = next_offset();
    up = int(offset.y);
    float height = fract(offset.y), blend = height * height * height * (height * (height * 6.0 - 15.0) + 10.0);
    for (uint i = 0u; i < 64u; i++) table[own | i << 6] = i * 0x04040404u + 0x03020100u;
    for (uint i = 0u; i < 256u; i += 4u) {{
        uint at = own | i << 4;
        uint word = take(i, at, 0);
        word |= take(i + 1u, at, 8);
        word |= take(i + 2u, at, 16);
        word |= take(i + 3u, at, 24);
        table[at] = word;
    }}
    uvec4 own_planes = names[{octaves}u * 3u + octave];
    // Cells are found by rounding to the closest whole number, so everything moves by half of one.
    start = offset - 0.5;
    level = vec2(1.0 - blend, blend);
    rise = vec2(height, height - 1.0);
    for (uint i = own_planes.x; i < own_planes.y; i++) {{
        uvec4 one = names[{first_plane}u + i * 2u], what = names[{first_plane}u + i * 2u + 1u];
        layer = vec4(uintBitsToFloat(one.xyz), 0.0);
        write_plane(seed * {words}u + one.w, int(what.x), ivec2(what.y), {sloped});
    }}
{whole_code}}}
", whole_functions = if whole_code.is_empty() { String::new() } else { format!("int byte_at(int index) {{ return int(entry(index) & 255u); }}\n{WHOLE_TABLES}") }, names = names.len(), words = self.words);
        (code, names.concat())
    }
}

/// What a program that sorts out seeds does besides that: the buffers that it reads and writes, how it finds the seed, and
/// what happens with it after that.
pub struct Sift<'a> {
    /// The code that knows how high the ground is, and how many numbers that reads.
    pub ground: &'a str,
    pub numbers: usize,
    pub sea_level: i32,
    pub places: Places,
    /// How many probes there is memory for, and how many moves there are between two places of the lattice.
    pub probes: usize,
    pub moves_between: usize,
    /// This many blocks above or below the drawing are as bad as any more.
    pub fade: f32,
    pub buffers: &'a str,
    pub begin: &'a str,
    pub end: &'a str,
}

impl Sift<'_> {
    /// A program that calculates all heights of a lattice, and tries the drawing at every second cell of the grid.
    pub fn write(&self) -> String {
        let Self { ground, numbers, sea_level, places, buffers, begin, end, .. } = self;
        let across = (RANGE + 1) as usize;
        // Every second one is like the black fields of a chess board, which is enough for a rough look, and every thread has one.
        let (part, first, stride) = if self.moves_between == 2 {
            ("(at.y & 1) * 2 + (at.x & 1)", format!("(at.y >> 1) * {} + (at.x >> 1)", places.columns), 2)
        } else {
            ("0", format!("at.y * {} + at.x", places.columns), 1)
        };
        format!("{HEAD}layout(local_size_x = {THREADS}) in;
layout(std430, binding = 1) readonly buffer Tables {{ uint shuffled[]; }};
layout(std140, binding = 0) uniform Numbers {{ vec4 numbers[{numbers}]; }};
// Every probe has five of these. The first one is the height, how far that may be off, whether it is a river, and the weight.
// The others are for moves by half of a cell: which place of the lattice it is, and how far it is behind that.
layout(std140, binding = 1) uniform Probes {{ vec4 probes[{all_probes}]; }};
{buffers}layout(location = 1) uniform int probe_count;
layout(location = 2) uniform uint needed;
layout(location = 4) uniform ivec2 origin;
shared float heights[{cells}];
shared uint scores[{moves}];
shared uint best;
const float SEA = {sea_level}.0;
uint start;
{READ}
{ground}
void main() {{
    uint thread = gl_LocalInvocationID.x;
{begin}    fetch(thread);
    barrier();
    for (int i = int(thread); i < {cells}; i += {THREADS}) {{
        lattice = ivec2(i % {columns}, i / {columns});
        heights[i] = float(estimate(origin + lattice * {step}));
    }}
    if (thread == 0u) best = 0u;
    barrier();
    for (int move = int(thread) * {stride}; move < {moves}; move += {THREADS} * {stride}) {{
        ivec2 at = ivec2(move % {across}, move / {across});
        int part = {part} + 1, first = {first};
        float score = 0.0;
        for (int p = 0; p < probe_count; p++) {{
            vec4 what = probes[p * 5], spot = probes[p * 5 + part];
            int cell = first + floatBitsToInt(spot.x);
            float north = heights[cell], south = heights[cell + {columns}];
            north += (heights[cell + 1] - north) * spot.y;
            south += (heights[cell + {columns} + 1] - south) * spot.y;
            float height = north + (south - north) * spot.z;
            // Much more forgiving than the real look, because the height can be a few hundred blocks away from where it should be.
            float rate = clamp(what.y - abs(height - what.x) * {fade}, 0.0, 1.0);
            if (what.z != 0.0) rate = height < SEA - 1.0 ? 1.0 : clamp(1.0 - (height - SEA) / 96.0, 0.0, 0.7);
            score += what.w * rate;
        }}
        scores[move] = uint(clamp(score, 0.0, 65535.0));
        atomicMax(best, scores[move]);
    }}
    barrier();
{end}}}
", all_probes = self.probes * 5, cells = places.columns * places.rows, columns = places.columns, step = places.step, moves = across * across, fade = float(1.0 / self.fade))
    }
}
