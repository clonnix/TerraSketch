//! Writes the first look at a seed as programs for the graphics card, out of the same formulas.

use crate::cells::{CellShape, Metric, Wanted, X_STEP, Z_STEP};
use crate::fast::{FastKind, FastMetric, FastShape, Fractal, HASH, POINTS, PRIME_X, PRIME_Y, PRIME_Z, SECOND};
use crate::noise::LANES;
use crate::program::{Id, Program, SplineValue, Spot, Step};
use crate::random::{JavaRandom, Name};
use crate::kernel::Kernel;
use crate::search::{EXACT_CELLS, EXACT_STEP, FINE_CELLS, FINE_STEP, Lattice, RANGE, SIEVE_CELLS, SIEVE_STEP, Sketch};
use crate::sift::{self, Places, Plane, SHUFFLE_THREADS, Shuffle, Sift, Sum};
use crate::tables::{Graph, Kind, Table};
use crate::world::World;
use crate::terrain::Generator;
use std::cell::{Cell, RefCell};
use std::collections::HashMap;
use std::fmt::Write;

/// Numbers for the whole table of an octave, for noise at height 0: the last lookup with the directions of two neighbours in one byte, the first
/// two lookups with two pairs in one number, and the offset with the height within its cell and how far that blends.
const FLAT_SIZE: usize = 196;
/// Noise at other heights also needs the shuffled table itself with four in one, and the whole offset of the height.
const SOLID_SIZE: usize = FLAT_SIZE + 68;
/// The offset of an octave with the height within its cell and how far that blends, in front of the cells of a layer.
const WINDOW_HEAD: usize = 4;
/// Layers with more cells in one direction than this read the whole table instead, which is about as large.
const WINDOW_CELLS: usize = 28;
/// So many cells of a line fit in one number, with 4 bits for the direction of each corner. The last corner is also the first
/// one of the next number, so both ends of a cell are always together.
const PART: usize = 7;
/// Corners that are read many times are calculated only once for each seed. These are how many times one has to be read for
/// that, and how much fast memory there is for it.
const CORNER_READS: usize = 2;
const CORNER_MEMORY: usize = 1024;
/// With fewer layers than this, the extra step takes longer than it saves.
const CORNER_LAYERS: usize = 12;
/// Every graphics card offers this much fast memory for a group of threads.
pub const FAST_MEMORY: usize = 32 * 1024;
/// Drawings with about as many cells share a program, because compiling one takes a while.
const CELL_STEPS: usize = 512;
/// So many threads look at one seed together. A card can only have a few seeds in its fast memory at once, so with fewer
/// threads most of it would wait.
pub const THREADS: usize = 128;
/// How many different scores of the sieve are counted, and how many of both sieves together.
const SIEVE_SCORES: usize = 1024;
const BOTH_SCORES: usize = 128;
/// Noise that is read again this far away, as a part of the cells of its smallest octave, follows from the slope.
const NEAR: f32 = 0.25;
/// Places that tell which numbers a formula usually gets.
const EXAMPLE_SEEDS: i64 = 128;
const EXAMPLES_PER_SEED: i32 = 2;
/// How many of the next probes can fill up the threads that have nothing to do for the current one.
const AHEAD: usize = 40;
/// How many cells wait for their height at most. A probe that needs more gets another turn. The less memory a seed needs, the more
/// of them fit in a card at once, and that matters a lot more than anything else here.
const QUEUE: usize = 256;

/// The programs: one shuffles all octaves of all seeds, and the others look at them.
pub struct Shaders {
    /// What sorts out most seeds before the others get to them, if that is possible.
    pub sieve: Option<Sieve>,
    /// Sorts out most of the seeds that are left, and knows where the drawing fits best in the others.
    pub fine: Option<Sieve>,
    /// Looks at every cell, so its scores are nearly the real ones.
    pub exact: Option<Sieve>,
    pub shuffle: String,
    pub look: String,
    /// The threads that shuffle work on the same octave of many seeds, so there are so many groups of them for those.
    pub octaves: usize,
    /// How many numbers the shuffled octaves of a seed have.
    pub words: usize,
    /// What the programs read, four numbers at a time. Written into the programs, some drivers would copy all of them
    /// for every thread.
    pub names: Vec<u32>,
    pub numbers: Vec<f32>,
}

/// The same for a much faster look at every fourth cell with only the octaves that matter the most, or at every second one.
pub struct Sieve {
    pub shuffle: String,
    pub sift: String,
    pub octaves: usize,
    pub words: usize,
    pub names: Vec<u32>,
    pub numbers: Vec<f32>,
    /// The pictures that most of the formula became.
    pub tables: Vec<Table>,
}

const RANDOM: &str = "
// Whole numbers of 64 bits as two of 32, the lower half first.
uvec2 add(uvec2 a, uvec2 b) { uint carry; uint low = uaddCarry(a.x, b.x, carry); return uvec2(low, a.y + b.y + carry); }
uvec2 left(uvec2 a, int by) { return by >= 32 ? uvec2(0u, a.x << (by - 32)) : uvec2(a.x << by, a.y << by | a.x >> (32 - by)); }
uvec2 turn(uvec2 a, int by) {
    if (by >= 32) { a = a.yx; by -= 32; }
    return by == 0 ? a : uvec2(a.x << by | a.y >> (32 - by), a.y << by | a.x >> (32 - by));
}
uvec4 state;
uvec2 next() {
    uvec2 low = state.xy;
    uvec2 high = state.zw;
    uvec2 result = add(turn(add(low, high), 17), low);
    high ^= low;
    state = uvec4(turn(low, 49) ^ high ^ left(high, 21), turn(high, 28));
    return result;
}
uint next_below(uint bound) {
    uint high, low;
    umulExtended(next().x, bound, high, low);
    if (low < bound) {
        uint least = (0u - bound) % bound;
        while (low < least) umulExtended(next().x, bound, high, low);
    }
    return high;
}
float next_offset() { return float(next().y >> 8) * (256.0 / 16777216.0); }
";

const NOISE: &str = "
float slope(int hash, float x, float y, float z) {
    hash &= 15;
    float u = hash < 8 ? x : y;
    float v = hash < 4 ? y : hash == 12 || hash == 14 ? x : z;
    return ((hash & 1) == 0 ? u : -u) + ((hash & 2) == 0 ? v : -v);
}
// Noise at height 0. The first two of three lookups are prepared, and the last one always needs two neighbours.
float flat_perlin(int octave, vec2 place) {
    vec4 start = offset(octave);
    place += start.xz;
    vec2 cell = floor(place);
    vec2 at = place - cell;
    float height = start.y;
    ivec2 c = ivec2(cell);
    int low = pairs(octave, c.x & 255), high = pairs(octave, c.x + 1 & 255);
    int a = ends(octave, (low & 255) + c.y), b = ends(octave, (high & 255) + c.y), c1 = ends(octave, (low >> 8) + c.y), d = ends(octave, (high >> 8) + c.y);
    vec2 s = at * at * at * (at * (at * 6.0 - 15.0) + 10.0);
    vec4 below = vec4(slope(a, at.x, height, at.y), slope(b, at.x - 1.0, height, at.y),
        slope(a >> 4, at.x, height, at.y - 1.0), slope(b >> 4, at.x - 1.0, height, at.y - 1.0));
    vec4 above = vec4(slope(c1, at.x, height - 1.0, at.y), slope(d, at.x - 1.0, height - 1.0, at.y),
        slope(c1 >> 4, at.x, height - 1.0, at.y - 1.0), slope(d >> 4, at.x - 1.0, height - 1.0, at.y - 1.0));
    vec4 all = mix(below, above, start.w);
    return mix(mix(all.x, all.y, s.x), mix(all.z, all.w, s.x), s.y);
}
// The directions of a corner. Each has 2 bits in these numbers: 0, 1 or -1.
vec3 way(int hash) { return vec3(bitfieldExtract(ivec3(WAYS), (hash & 15) << 1, 2)); }
// The same, and how fast it changes to the east and to the south.
vec3 sloped_perlin(int octave, vec2 place) {
    vec4 start = offset(octave);
    place += start.xz;
    vec2 cell = floor(place);
    vec2 at = place - cell;
    ivec2 c = ivec2(cell);
    int low = pairs(octave, c.x & 255), high = pairs(octave, c.x + 1 & 255);
    ivec2 a = ivec2(ends(octave, (low & 255) + c.y), ends(octave, (low >> 8) + c.y));
    ivec2 b = ivec2(ends(octave, (high & 255) + c.y), ends(octave, (high >> 8) + c.y));
    vec2 s = at * at * at * (at * (at * 6.0 - 15.0) + 10.0);
    vec2 change = 30.0 * at * at * (at * (at - 2.0) + 1.0);
    // The two directions above each other become one: what they add to the east, at the corner itself, and to the south.
    vec3 under = vec3(1.0, start.y, 1.0) * (1.0 - start.w), over = vec3(1.0, start.y - 1.0, 1.0) * start.w;
    vec3 corner = way(a.x) * under + way(a.y) * over, east = way(b.x) * under + way(b.y) * over;
    vec3 south = way(a.x >> 4) * under + way(a.y >> 4) * over, both = way(b.x >> 4) * under + way(b.y >> 4) * over;
    vec4 all = vec4(dot(corner.xz, at) + corner.y, dot(east.xz, at - vec2(1.0, 0.0)) + east.y,
        dot(south.xz, at - vec2(0.0, 1.0)) + south.y, dot(both.xz, at - 1.0) + both.y);
    float near = mix(all.x, all.y, s.x), far = mix(all.z, all.w, s.x);
    vec2 slopes = mix(mix(corner.xz, east.xz, s.x), mix(south.xz, both.xz, s.x), s.y);
    return vec3(mix(near, far, s.y), slopes + change * vec2(mix(all.y - all.x, all.w - all.z, s.y), far - near));
}
// The octaves of a noise: the frequency and the weight of each, and where its table is.
float flat_noise(int first, int end, vec2 p) {
    float sum = 0.0;
    for (int i = first; i < end; i++) {
        vec4 layer = numbers[i];
        sum += layer.y * FLAT_LAYER;
    }
    return sum;
}
vec3 sloped_noise(int first, int end, vec2 p) {
    vec3 sum = vec3(0.0);
    for (int i = first; i < end; i++) {
        vec4 layer = numbers[i];
        sum += layer.y * vec3(1.0, layer.xx) * SLOPED_LAYER;
    }
    return sum;
}
float rarity(float value, bool wide) {
    return wide ? (value < -0.75 ? 0.5 : value < -0.5 ? 0.75 : value < 0.5 ? 1.0 : value < 0.75 ? 2.0 : 3.0)
        : (value < -0.5 ? 0.75 : value < 0.0 ? 1.0 : value < 0.5 ? 1.5 : 2.0);
}
";

/// Most waves are so long that a drawing only touches a few of their cells, so only those are ever calculated.
const WINDOWS: &str = "
struct Window { vec2 at; vec3 corner, east, south, both; };
// What a corner adds to the east, at itself, and to the south, in one number. Those become the digits of numbers between 1 and
// 2, because a card needs much longer to turn a whole number into one with a fraction.
uint pack_corner(vec3 corner) {
    uvec3 parts = uvec3(ivec3(round(corner * vec3(1023.0, 511.0, 1023.0))) + ivec3(1023, 511, 1023));
    return parts.x << 21 | parts.z << 10 | parts.y;
}
vec3 unpack_corner(uint corner) {
    return uintBitsToFloat(uvec3(corner >> 9 & 0x7ff000u, corner << 13 & 0x7fe000u, corner << 2 & 0x7ff000u) | 0x3f800000u)
        * vec3(2048.0 / 1023.0, 1024.0 / 511.0, 2048.0 / 1023.0) - vec3(3071.0 / 1023.0, 1535.0 / 511.0, 3071.0 / 1023.0);
}
void unpack_corners(uint thread) {
    for (uint i = thread; i < HEADSu; i += THREADSu) heads[i] = uintBitsToFloat(window(int(numbers[HEAD_ROWS + int(i)].x)));
    for (uint i = thread; i < CORNERSu; i += THREADSu) {
        vec4 two = numbers[CORNER_ROWS + int(i >> 1)];
        ivec2 what = ivec2((i & 1u) == 0u ? two.xy : two.zw);
        ivec2 all = ivec2(window(what.x >> 3)) >> ((what.x & 7) << 2);
        vec2 height = uintBitsToFloat(window(what.y));
        corners[i] = pack_corner(way(all.x) * vec3(1.0, height.x, 1.0) * (1.0 - height.y) + way(all.y) * vec3(1.0, height.x - 1.0, 1.0) * height.y);
    }
}
Window window_of(int code, int corners_at, vec2 place) {
    int first = code >> 7, cells = code & 63;
    bool is_unpacked = HAS_CORNERS && (!HAS_LINES || (code & 64) != 0);
    place += is_unpacked ? heads[first] : uintBitsToFloat(window(first));
    vec2 cell = clamp(floor(place), 0.0, float(cells - 1));
    ivec2 c = ivec2(cell);
    if (is_unpacked) {
        int at = corners_at + c.x * (cells + 1) + c.y;
        return Window(place - cell, unpack_corner(corners[at]), unpack_corner(corners[at + cells + 1]), unpack_corner(corners[at + 1]), unpack_corner(corners[at + cells + 2]));
    }
    vec2 height = uintBitsToFloat(window(first + 1));
    int part = c.y / PART, parts = (cells + PART - 1) / PART;
    int line = first + 2 + c.x * parts + part;
    ivec4 all = ivec4(window(line), window(line + parts)) >> (c.y - part * PART << 2);
    vec3 under = vec3(1.0, height.x, 1.0) * (1.0 - height.y), over = vec3(1.0, height.x - 1.0, 1.0) * height.y;
    return Window(place - cell, way(all.x) * under + way(all.y) * over, way(all.z) * under + way(all.w) * over,
        way(all.x >> 4) * under + way(all.y >> 4) * over, way(all.z >> 4) * under + way(all.w >> 4) * over);
}
vec4 ends_of(Window w) {
    return vec4(dot(w.corner.xz, w.at) + w.corner.y, dot(w.east.xz, w.at - vec2(1.0, 0.0)) + w.east.y,
        dot(w.south.xz, w.at - vec2(0.0, 1.0)) + w.south.y, dot(w.both.xz, w.at - 1.0) + w.both.y);
}
float window_perlin(int code, int corners_at, vec2 place) {
    Window w = window_of(code, corners_at, place);
    vec2 s = w.at * w.at * w.at * (w.at * (w.at * 6.0 - 15.0) + 10.0);
    vec4 all = ends_of(w);
    return mix(mix(all.x, all.y, s.x), mix(all.z, all.w, s.x), s.y);
}
vec3 sloped_window(int code, int corners_at, vec2 place) {
    Window w = window_of(code, corners_at, place);
    vec2 s = w.at * w.at * w.at * (w.at * (w.at * 6.0 - 15.0) + 10.0);
    vec2 change = 30.0 * w.at * w.at * (w.at * (w.at - 2.0) + 1.0);
    vec4 all = ends_of(w);
    float near = mix(all.x, all.y, s.x), far = mix(all.z, all.w, s.x);
    vec2 slopes = mix(mix(w.corner.xz, w.east.xz, s.x), mix(w.south.xz, w.both.xz, s.x), s.y);
    return vec3(mix(near, far, s.y), slopes + change * vec2(mix(all.y - all.x, all.w - all.z, s.y), far - near));
}
";

/// The seeds for the fine sieve: those that the rough one left, or all of them.
const CHOSEN: &str = "// Which seeds are left if there was a sieve, with the score that they had there.
layout(std430, binding = 5) readonly buffer Chosen { uint kept; uint shuffles[3]; uint looks[3]; uint padding; uint counts[1024]; uint chosen[]; };
layout(location = 10) uniform uint most_chosen;
uint seed_count() { return most_chosen == 0u ? count : min(kept, most_chosen); }
uint seed_at(uint slot) { return most_chosen == 0u ? slot : chosen[slot] & 4194303u; }
uint score_at(uint slot) { return most_chosen == 0u ? 0u : chosen[slot] >> 22 << 6; }
";

/// The same for the real look, after both sieves.
const LEFT: &str = "// Which seeds are left if there was a sieve, with the score that they had there.
layout(std430, binding = 5) readonly buffer Chosen { uint kept; uint shuffles[3]; uint looks[3]; uint padding; uint counts[1024]; uint chosen[]; };
layout(location = 10) uniform uint most_chosen;
// Which of those are left after the fine sieve with the score that they had there, and one bit for every move that is worth a look.
layout(std430, binding = 7) readonly buffer Close { uint left_seeds; uint groups[3]; uint left_shuffles[3]; uint more_padding; uint both[16384]; uint close[]; };
layout(location = 11) uniform uint most_close;
uint list;
uint seed_count() { return most_close != 0u ? min(left_seeds, most_close) : most_chosen != 0u ? min(kept, most_chosen) : count; }
uint chosen_at(uint slot) { return most_close != 0u ? close[slot * 9u] & 65535u : slot; }
uint seed_at(uint slot) { return most_chosen == 0u ? chosen_at(slot) : chosen[chosen_at(slot)] & 4194303u; }
uint score_at(uint slot) { return most_chosen == 0u ? 0u : chosen[chosen_at(slot)] >> 22 << 6; }
";

/// Only for formulas that have noise at other heights than 0.
const SOLID_NOISE: &str = "
int entry(int octave, int index) {
    index &= 255;
    return int(four(octave, FLAT_SIZE + (index >> 2)) >> ((index & 3) << 3) & 255u);
}
float perlin(int octave, vec3 place) {
    vec4 start = offset(octave);
    place += vec3(start.x, uintBitsToFloat(four(octave, FLAT_SIZE + 64)), start.z);
    vec3 cell = floor(place);
    vec3 at = place - cell;
    ivec3 c = ivec3(cell);
    int a = entry(octave, c.x) + c.y, b = entry(octave, c.x + 1) + c.y;
    int c00 = entry(octave, a) + c.z, c10 = entry(octave, b) + c.z, c01 = entry(octave, a + 1) + c.z, c11 = entry(octave, b + 1) + c.z;
    vec3 s = at * at * at * (at * (at * 6.0 - 15.0) + 10.0);
    vec4 near = vec4(slope(entry(octave, c00), at.x, at.y, at.z), slope(entry(octave, c10), at.x - 1.0, at.y, at.z),
        slope(entry(octave, c01), at.x, at.y - 1.0, at.z), slope(entry(octave, c11), at.x - 1.0, at.y - 1.0, at.z));
    vec4 far = vec4(slope(entry(octave, c00 + 1), at.x, at.y, at.z - 1.0), slope(entry(octave, c10 + 1), at.x - 1.0, at.y, at.z - 1.0),
        slope(entry(octave, c01 + 1), at.x, at.y - 1.0, at.z - 1.0), slope(entry(octave, c11 + 1), at.x - 1.0, at.y - 1.0, at.z - 1.0));
    vec4 all = mix(near, far, s.z);
    return mix(mix(all.x, all.y, s.x), mix(all.z, all.w, s.x), s.y);
}
float noise(int first, int count, vec3 p) {
    float sum = 0.0;
    for (int i = first; i < first + count; i++) {
        vec3 layer = numbers[i].xyz;
        sum += layer.y * perlin(int(layer.z), p * layer.x);
    }
    return sum;
}
";

/// Only for formulas that have cells with random points: the random numbers of Java, and the closest two points.
const CELLS: &str = "
uvec2 java_state;
uvec2 plus(uvec2 a, uvec2 b) { uint carry; uint low = uaddCarry(a.x, b.x, carry); return uvec2(low, a.y + b.y + carry); }
// The lower 64 bits of a whole number times one with 64 bits.
uvec2 times(int a, uvec2 b) {
    uint high, low;
    umulExtended(uint(a), b.x, high, low);
    return uvec2(low, high + uint(a) * b.y + (a < 0 ? 0u - b.x : 0u));
}
int java_next(int bits) {
    uint high, low;
    umulExtended(java_state.x, FACTOR_LOW, high, low);
    java_state = plus(uvec2(low, high + java_state.x * FACTOR_HIGH + java_state.y * FACTOR_LOW), uvec2(11u, 0u));
    java_state.y &= 65535u;
    return int(java_state.y << (bits - 16) | java_state.x >> (48 - bits));
}
int java_below(int bound) {
    if ((bound & bound - 1) == 0) return java_next(31) >> 31 - findMSB(bound);
    // The last numbers would make some results more likely, so they are thrown away.
    int number = java_next(31), result = number % bound;
    while (number - result > 2147483647 - (bound - 1)) { number = java_next(31); result = number % bound; }
    return result;
}
struct Nearest { float first, second, value; ivec2 one, two; };
Nearest nearest(ivec2 place, int width, int reach, int metric, uvec2 salt) {
    Nearest found = Nearest(1e30, 1e30, 0.0, ivec2(0), ivec2(0));
    ivec2 cell = ivec2(floor(vec2(place) / float(width)));
    // Large numbers with a fraction are not exact.
    cell += ivec2(greaterThanEqual(place, (cell + 1) * width)) - ivec2(lessThan(place, cell * width));
    for (int i = 0; i < 9; i++) {
        ivec2 at = cell + ivec2(i % 3, i / 3) - 1;
        uvec2 seed = plus(plus(plus(times(at.x, X_STEP), times(at.y, Z_STEP)), world), salt);
        java_state = uvec2(seed.x ^ FACTOR_LOW, (seed.y ^ FACTOR_HIGH) & 65535u);
        ivec2 point = at * width;
        point.x += java_below(reach + 1);
        point.y += java_below(reach + 1);
        float value = float(java_next(24)) * 5.9604645e-8;
        vec2 far = vec2(point - place);
        float distance = metric == 0 ? length(far) : metric == 1 ? dot(far, far) : metric == 2 ? abs(far.x) + abs(far.y) : max(abs(far.x), abs(far.y));
        // The game goes through them in another order, which only matters when two are equally far away.
        if (distance < found.first) {
            found.second = found.first; found.two = found.one;
            found.first = distance; found.one = point; found.value = value;
        } else if (distance < found.second) {
            found.second = distance; found.two = point;
        }
    }
    return found;
}
";

/// Only for formulas with noise of the FastNoiseLite library. MIT License, Copyright (c) 2023 Jordan Peck and contributors.
const FAST: &str = "
int fast_hash(int seed, ivec3 corner) { return (seed ^ corner.x ^ corner.y ^ corner.z) * HASH; }
float fast_slope(int seed, ivec3 corner, vec3 at) {
    int hash = fast_hash(seed, corner);
    int index = (hash ^ hash >> 15) >> 2 & 63;
    if (index >= 60) return index == 60 ? at.x + at.y : index == 61 ? at.z - at.y : index == 62 ? at.y - at.x : -at.y - at.z;
    int kind = index / 4 % 3;
    float first = kind == 0 ? at.y : at.x, second = kind == 2 ? at.y : at.z;
    return ((index & 1) == 0 ? first : -first) + ((index & 2) == 0 ? second : -second);
}
float fast_perlin(int seed, vec3 place) {
    vec3 cell = floor(place), at = place - cell;
    ivec3 low = ivec3(cell) * PRIMES, high = low + PRIMES;
    vec3 far = at - 1.0, s = at * at * at * (at * (at * 6.0 - 15.0) + 10.0);
    vec4 all = mix(
        vec4(fast_slope(seed, low, at), fast_slope(seed, ivec3(low.x, high.y, low.z), vec3(at.x, far.y, at.z)),
            fast_slope(seed, ivec3(low.xy, high.z), vec3(at.xy, far.z)), fast_slope(seed, ivec3(low.x, high.yz), vec3(at.x, far.yz))),
        vec4(fast_slope(seed, ivec3(high.x, low.yz), vec3(far.x, at.yz)), fast_slope(seed, ivec3(high.xy, low.z), vec3(far.xy, at.z)),
            fast_slope(seed, ivec3(high.x, low.y, high.z), vec3(far.x, at.y, far.z)), fast_slope(seed, high, far)), s.x);
    return mix(mix(all.x, all.y, s.y), mix(all.z, all.w, s.y), s.z) * 0.9649214;
}
float fast_part(float a, int seed, ivec3 corner, vec3 at) { return a > 0.0 ? a * a * a * a * fast_slope(seed, corner, at) : 0.0; }
ivec3 fast_choose(ivec3 a, ivec3 b, bvec3 which) { return a + ivec3(which) * (b - a); }
float fast_simplex(int seed, vec3 place) {
    vec3 cell = floor(place), at = place - cell, halfway = at - 0.5;
    ivec3 low = ivec3(cell) * PRIMES;
    bvec3 is_far = greaterThanEqual(at, vec3(0.5));
    ivec3 far = -ivec3(is_far);
    vec3 near = at + vec3(far), side = mix(vec3(1.0), vec3(-1.0), is_far);
    float a0 = 0.75 - dot(near, near), a1 = 0.75 - dot(halfway, halfway);
    vec3 flip = 2.0 * side * halfway, other = -flip - 1.0;
    ivec3 one = low + (far & PRIMES), one_far = low + (~far & PRIMES), two = low + PRIMES, two_far = low + (far & PRIMES * 2);
    int second = seed + SECOND;
    float value = a0 * a0 * a0 * a0 * fast_slope(seed, one, near) + a1 * a1 * a1 * a1 * fast_slope(second, two, halfway);
    for (int axis = 0; axis < 3; axis++) {
        bvec3 own = equal(ivec3(axis), ivec3(0, 1, 2)), others = not(own);
        float a = flip[axis] + a0;
        bool skip = false;
        if (a > 0.0) {
            value += fast_part(a, seed, fast_choose(one, one_far, own), near - side * vec3(own));
        } else {
            value += fast_part(dot(flip, vec3(others)) + a0, seed, fast_choose(one, one_far, others), near - side * vec3(others));
            a = other[axis] + a1;
            skip = a > 0.0;
            value += fast_part(a, second, fast_choose(two, two_far, own), halfway + side * vec3(own));
        }
        if (!skip) value += fast_part(dot(other, vec3(others)) + a1, second, fast_choose(two, two_far, others), halfway + side * vec3(others));
    }
    return value * 9.046026;
}
";

/// The same for its cells, which need a list of directions.
const FAST_CELLS: &str = "
vec3 fast_cells(int seed, vec3 place, int metric, float jitter) {
    vec3 middle = sign(place) * floor(abs(place) + 0.5);
    vec3 found = vec3(1e30, 1e30, 0.0);
    for (int i = 0; i < 27; i++) {
        vec3 cell = middle + vec3(i / 9, i / 3 % 3, i % 3) - 1.0;
        int hash = fast_hash(seed, ivec3(cell) * PRIMES);
        vec3 far = cell - place + numbers[POINTS + (hash >> 2 & 255)].xyz * jitter;
        float distance = metric == 2 ? dot(abs(far), vec3(1.0)) : metric == 3 ? dot(abs(far), vec3(1.0)) + dot(far, far) : dot(far, far);
        found.y = max(min(found.y, distance), found.x);
        if (distance < found.x) { found.x = distance; found.z = float(hash) / 2147483648.0; }
    }
    return metric == 0 ? vec3(sqrt(found.xy), found.z) : found;
}
";

/// A function for one of these noises, with everything about it written out.
fn fast_function(index: usize, shape: &FastShape, mask: u32) -> String {
    let single = match shape.kind {
        FastKind::Perlin => "fast_perlin(seed, place)".into(),
        FastKind::Simplex => "fast_simplex(seed, place)".into(),
        FastKind::Cells { metric, wanted, jitter } => {
            let metric = match metric {
                FastMetric::Straight => 0,
                FastMetric::Squared => 1,
                FastMetric::Manhattan => 2,
                FastMetric::Hybrid => 3,
            };
            let found = format!("fast_cells(seed, place, {metric}, {})", float(0.396_143_53 * jitter));
            match wanted {
                Wanted::Value => format!("{found}.z"),
                Wanted::First => format!("{found}.x - 1.0"),
                Wanted::Second => format!("{found}.y - 1.0"),
                Wanted::Sum => format!("dot({found}.xy, vec2(0.5)) - 1.0"),
                Wanted::Difference => format!("dot({found}.xy, vec2(-1.0, 1.0)) - 1.0"),
                Wanted::Product => format!("fast_times({found}.xy) * 0.5 - 1.0"),
                Wanted::Quotient => format!("fast_share({found}.xy) - 1.0"),
            }
        }
    };
    let turn = if shape.kind == FastKind::Simplex { "    place = dot(place, vec3(2.0 / 3.0)) - place;\n" } else { "" };
    let each = match shape.fractal {
        Fractal::None | Fractal::Sum => "noise",
        Fractal::Ridged => "(1.0 - 2.0 * abs(noise))",
        Fractal::PingPong => "(1.0 - 2.0 * abs(mod((noise + 1.0) * 2.0, 2.0) - 1.0))",
    };
    let mask = mask & (1 << shape.octaves) - 1;
    let last = 32 - mask.leading_zeros();
    let weight = if shape.fractal == Fractal::None { 1.0 } else { shape.weight() };
    format!("float fast_{index}_{mask}(vec3 place) {{
    int seed = int(world.x) + {};
    place *= {};
{turn}    float sum = 0.0, weight = {};
    for (int i = 0; i < {last}; i++) {{
        if (({mask}u >> i & 1u) != 0u) {{ float noise = {single}; sum += {each} * weight; }}
        seed++;
        place *= {};
        weight *= {};
    }}
    return sum;
}}
", shape.salt, float(shape.frequency), float(weight), float(shape.lacunarity), float(shape.gain))
}

/// Everything for the noises of this library that a program reads.
fn fast_functions(program: &Program, needed: &[bool], numbers: &mut Vec<[f32; 4]>) -> String {
    let mut used: Vec<(usize, u32)> = program.nodes.iter().zip(needed).filter_map(|(node, needed)| match node.step {
        Step::Fast { noise, mask, .. } if *needed => Some((noise, mask & (1 << program.fast[noise].octaves) - 1)),
        _ => None,
    }).collect();
    used.sort_unstable();
    used.dedup();

    if used.is_empty() {
        return String::new();
    }

    let mut code = FAST.to_owned();

    if used.iter().any(|&(index, _)| matches!(program.fast[index].kind, FastKind::Cells { .. })) {
        code += "float fast_times(vec2 two) { return two.x * two.y; }\nfloat fast_share(vec2 two) { return two.x / two.y; }\n";
        code += &FAST_CELLS.replace("POINTS", &numbers.len().to_string());
        numbers.extend(POINTS.iter().map(|&[x, y, z]| [x, y, z, 0.0]));
    }

    let code = code.replace("PRIMES", &format!("ivec3({PRIME_X}, {PRIME_Y}, {PRIME_Z})")).replace("HASH", &HASH.to_string()).replace("SECOND", &SECOND.to_string());
    used.into_iter().fold(code, |code, (index, mask)| code + &fast_function(index, &program.fast[index], mask))
}

/// Seeds follow from the first number of a batch and their place in it, the same way as in [`crate::random::nth_seed`]. So
/// the card makes its own ones, and nothing has to be sent there.
pub const SEEDS: &str = "uniform uvec2 first_seed;
uvec2 seed_plus(uvec2 a, uvec2 b) { uint carry; uint low = uaddCarry(a.x, b.x, carry); return uvec2(low, a.y + b.y + carry); }
uvec2 seed_times(uvec2 a, uvec2 b) { uint high, low; umulExtended(a.x, b.x, high, low); return uvec2(low, high + a.x * b.y + a.y * b.x); }
uvec2 seed_mixed(uvec2 value) {
    value = seed_times(value ^ uvec2(value.x >> 30 | value.y << 2, value.y >> 30), uvec2(0x1ce4e5b9u, 0xbf58476du));
    value = seed_times(value ^ uvec2(value.x >> 27 | value.y << 5, value.y >> 27), uvec2(0x133111ebu, 0x94d049bbu));
    return value ^ uvec2(value.x >> 31 | value.y << 1, value.y >> 31);
}
const uvec2 SEED_STEP = uvec2(0x7f4a7c15u, 0x9e3779b9u);
uvec2 world_seed(uint index) { return seed_mixed(seed_plus(first_seed, seed_times(uvec2(index, 0u), SEED_STEP))); }
";

/// What all random numbers of a world start from: the first two of a generator with that seed.
pub const POSITIONS: &str = "uvec2 seed_turn(uvec2 a, int by) { return uvec2(a.x << by | a.y >> 32 - by, a.y << by | a.x >> 32 - by); }
uvec4 positions(uint index) {
    uvec2 start = world_seed(index) ^ uvec2(0xf3bcc909u, 0x6a09e667u);
    uvec2 a = seed_mixed(start), b = seed_mixed(seed_plus(start, SEED_STEP));
    uvec2 first = seed_plus(seed_turn(seed_plus(a, b), 17), a);
    b ^= a;
    // Turning by 49 is the same as switching both halves and turning by 17.
    a = seed_turn(a.yx, 17) ^ b ^ uvec2(b.x << 21, b.y << 21 | b.x >> 11);
    b = seed_turn(b, 28);
    return uvec4(first, seed_plus(seed_turn(seed_plus(a, b), 17), a));
}
";

const WORLD: &str = "uvec2 world;
void find_world(uint seed) { world = world_seed(seed); }
";

/// The directions of the noise of the game as numbers with 2 bits for each: how much they go to the east, up, and to the south.
fn ways() -> String {
    let axes = |hash: u32| (if hash < 8 { 0 } else { 1 }, if hash < 4 { 1 } else if hash == 12 || hash == 14 { 0 } else { 2 });
    let bits = |axis: i32| (0..16u32).fold(0u32, |all, hash| {
        let (first, second) = axes(hash);
        let one = |on: bool, minus: bool| if !on { 0i32 } else if minus { -1 } else { 1 };
        let sum = one(first == axis, hash & 1 != 0) + one(second == axis, hash & 2 != 0);
        all | (sum as u32 & 3) << (hash * 2)
    });
    [0, 1, 2].map(|axis| (bits(axis) as i32).to_string()).join(", ")
}

/// A number that the shader language reads as one with a fraction.
pub fn float(value: f32) -> String {
    if value.is_finite() { format!("{value:?}") } else if value > 0.0 { "1e30".into() } else { "-1e30".into() }
}

pub fn write(generator: &Generator, sketch: &Sketch) -> Result<Shaders, String> {
    if !generator.can_estimate() {
        return Err("there are no estimates".into());
    }

    let region = Region { origin: [sketch.origin_x, sketch.origin_z], columns: sketch.columns, rows: sketch.rows, step: sketch.step, places: None, kernel: None };
    let (look, numbers, tables) = look(generator, &region, sketch)?;
    let (shuffle, names) = shuffle(&generator.glimpse, &tables, &region);
    let rough = generator.sieve_for(sketch.step);
    let mut made = [None, None, None];

    if !rough.nodes.is_empty() {
        let all = [(Stage::Rough, rough, SIEVE_STEP, SIEVE_CELLS), (Stage::Fine, &generator.glimpse, FINE_STEP, FINE_CELLS), (Stage::Exact, &generator.glimpse, EXACT_STEP, EXACT_CELLS)];

        for (made, (stage, program, every_cell, cells)) in made.iter_mut().zip(all) {
            *made = sketch.lattice(every_cell, cells).and_then(|lattice| sieve(generator, program, &lattice, stage).ok());

            // Every one needs what the one before it left.
            if made.is_none() {
                break;
            }
        }
    }

    let [sieve, fine, exact] = made;
    Ok(Shaders { sieve, fine, exact, shuffle, look, octaves: generator.glimpse.octaves, words: tables.words, names, numbers })
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum Stage {
    Rough,
    Fine,
    Exact,
}

/// Makes both programs of a sieve. `chosen` is for finding the seeds, `words` for the numbers of a seed, and the others are
/// what the second program does besides looking.
fn sieve(generator: &Generator, program: &Program, lattice: &Lattice, stage: Stage) -> Result<Sieve, String> {
    let is_rough = stage == Stage::Rough;
    let places = Places { origin: [lattice.origin_x, lattice.origin_z], columns: lattice.columns as usize, rows: lattice.rows as usize, step: lattice.step, strip: 0 };
    let usual: Vec<f32> = generator.steps.iter().map(|step| step.1).collect();
    // Every second move is like the black fields of a chess board: at a place of the rough lattice, or in the middle of four.
    let kernel = Kernel::new(lattice, &usual, generator.sea_level as f32, if is_rough { &[0.0, 0.5] } else { &[0.0] });
    let region = Region { origin: places.origin, columns: lattice.columns, rows: lattice.rows, step: lattice.step, places: Some(places), kernel: Some(&kernel) };
    let mut numbers = Vec::new();
    let (ground, tables, Lattices { sums, pictures, places }) = ground(generator, program, &region, 0, &mut numbers)?;
    let places = places.unwrap_or_default();
    let solid = if tables.size == SOLID_SIZE { SOLID_TABLE } else { "" };
    let whole_code = if tables.whole.is_empty() { String::new() } else { whole_table(tables.words, solid) };
    let listed = match stage {
        Stage::Rough => ("", "count", "seed"),
        Stage::Fine => (CHOSEN, "seed_count()", "seed_at(seed)"),
        Stage::Exact => (LEFT, "seed_count()", "seed_at(seed)"),
    };
    let Some((shuffle, names)) = Shuffle {
        program,
        sums: &sums,
        places,
        words: tables.words,
        chosen: listed.0,
        count: listed.1,
        seed: listed.2,
        whole: &|octave| tables.place_of(octave),
        whole_code: &whole_code,
    }.write() else { return Err("there is not enough fast memory".into()) };
    let (world, find) = world_of(program, listed.2);
    let (buffers, begin, end) = if is_rough {
        (format!("layout(std430, binding = 5) buffer Chosen {{ uint kept; uint shuffles[3]; uint looks[3]; uint padding; uint counts[{SIEVE_SCORES}]; uint chosen[]; }};
layout(location = 0) uniform uint count;
{world}layout(location = 6) uniform uint most;
// A batch can have several rounds of this, and all of them write to the same list. So these are the seeds before this round.
layout(location = 8) uniform uint begin;
"), "if (seed >= count) return;", format!("    if (thread == 0u) {{
        // How many seeds have which score tells what the next ones need.
        atomicAdd(counts[best * {SIEVE_SCORES}u >> 16], 1u);
        if (best < needed) return;
        uint slot = atomicAdd(kept, 1u);
        if (slot >= most) return;
        chosen[slot] = begin + seed | best >> 6 << 22;
        atomicMax(shuffles[1], (slot + {SHUFFLE_THREADS}u) / {SHUFFLE_THREADS}u);
        atomicMax(looks[0], slot + 1u);
    }}
"))
    } else if stage == Stage::Exact {
        let moves = (RANGE + 1) * (RANGE + 1);
        (format!("layout(location = 0) uniform uint count;
{world}{LEFT}// The same list again, with only the seeds and moves that can be good enough.
layout(std430, binding = 8) buffer Last {{ uint last_seeds; uint last_groups[3]; uint last_shuffles[3]; uint last_padding; uint unused[{BOTH_SCORES} * {BOTH_SCORES}]; uint last[]; }};
layout(location = 6) uniform uint most;
shared uint bits[8];
"), "if (seed >= seed_count()) return;\n    if (thread < 8u) bits[thread] = 0u;", format!("    if (best < needed) return;
    for (uint move = thread; move < {moves}u; move += {THREADS}u) {{
        if (scores[move] >= needed) atomicOr(bits[move >> 5], 1u << (move & 31u));
    }}
    barrier();
    if (thread == 0u) {{
        uint slot = atomicAdd(last_seeds, 1u);
        if (slot >= most) return;
        last[slot * 9u] = close[seed * 9u];
        for (uint i = 0u; i < 8u; i++) last[slot * 9u + 1u + i] = bits[i];
        atomicMax(last_groups[0], slot + 1u);
        atomicMax(last_shuffles[1], (slot + {SHUFFLE_THREADS}u) / {SHUFFLE_THREADS}u);
    }}
"))
    } else {
        let moves = (RANGE + 1) * (RANGE + 1);
        (format!("layout(location = 0) uniform uint count;
{world}{CHOSEN}layout(std430, binding = 7) buffer Close {{ uint left_seeds; uint groups[3]; uint left_shuffles[3]; uint more_padding; uint both[{BOTH_SCORES} * {BOTH_SCORES}]; uint close[]; }};
layout(location = 6) uniform uint most;
// Moves that are this much worse than the best one still get a look.
layout(location = 8) uniform float margin;
// Whether to count which scores seeds have in both sieves.
layout(location = 9) uniform bool learns;
shared uint bits[8];
"), "if (seed >= seed_count()) return;\n    if (thread < 8u) bits[thread] = 0u;", format!("    if (thread == 0u && learns) atomicAdd(both[(score_at(seed) * {BOTH_SCORES}u >> 16) * {BOTH_SCORES}u + (best * {BOTH_SCORES}u >> 16)], 1u);
    if (best < needed) return;
    for (uint move = thread; move < {moves}u; move += {THREADS}u) {{
        if (float(scores[move]) >= float(best) - margin * 65535.0) atomicOr(bits[move >> 5], 1u << (move & 31u));
    }}
    barrier();
    if (thread == 0u) {{
        uint slot = atomicAdd(left_seeds, 1u);
        if (slot >= most) return;
        close[slot * 9u] = seed | best << 16;
        for (uint i = 0u; i < 8u; i++) close[slot * 9u + 1u + i] = bits[i];
        atomicMax(groups[0], slot + 1u);
        atomicMax(left_shuffles[1], (slot + {SHUFFLE_THREADS}u) / {SHUFFLE_THREADS}u);
    }}
"))
    };
    let sift = Sift {
        ground: &ground,
        numbers: numbers.len().max(1),
        places,
        kernel: &kernel,
        stride: if stage == Stage::Exact { 2 } else { 1 },
        certain: lattice.certain,
        buffers: &buffers,
        begin: &format!("    uint seed = gl_WorkGroupID.x;\n    {begin}\n    start = seed * {}u;\n    {find}\n", tables.words),
        end: &end,
    }.write();
    numbers.resize(numbers.len().max(1), [0.0; 4]);
    Ok(Sieve { shuffle, sift, octaves: program.octaves, words: tables.words, names, numbers: numbers.concat(), tables: pictures })
}

/// The columns that a program looks at.
struct Region<'a> {
    origin: [i32; 2],
    columns: i32,
    rows: i32,
    step: i32,
    /// For programs that always look at all of them. Those get finished noise.
    places: Option<Places>,
    kernel: Option<&'a Kernel>,
}

/// One octave that is read at the columns of the region.
#[derive(Clone, Copy)]
struct Layer {
    /// Where it is in the numbers.
    row: usize,
    is_column: bool,
    shift: [f32; 2],
}

/// The cells of a layer that the region touches.
struct Window {
    octave: usize,
    /// Where it starts, and how many cells there are in each direction.
    at: usize,
    cells: usize,
    is_column: bool,
    frequency: f32,
    shift: [f32; 2],
}

/// What a program needs from the shuffled octaves of a seed.
struct Tables {
    windows: Vec<Window>,
    /// How many numbers those have together.
    window_words: usize,
    /// The octaves with a whole table, which come after the windows, and how many numbers each of those has.
    whole: Vec<usize>,
    size: usize,
    words: usize,
    /// How many corners are calculated only once, and where the numbers say which ones.
    corners: usize,
    corner_rows: usize,
    /// The same for where these layers start.
    heads: usize,
    head_rows: usize,
}

/// Programs for drawings with about the same size are the same, because compiling one takes a while.
fn rounded(words: usize) -> usize {
    (6..).flat_map(|i| [1 << i, 3 << (i - 1)]).find(|&size| size >= words).unwrap_or(words)
}

impl Tables {
    /// Where the whole table of an octave is, in groups of four numbers. None of them has the largest number.
    fn place_of(&self, octave: usize) -> u32 {
        self.whole.binary_search(&octave).map_or(u32::MAX, |place| ((self.window_words + place * self.size) / 4) as u32)
    }

    /// Decides for every layer how it is read, and writes that into the numbers.
    fn new(layers: &[Layer], others: &[usize], has_solid: bool, region: &Region, corner_memory: usize, numbers: &mut Vec<[f32; 4]>) -> Self {
        let mut windows = Vec::new();
        let mut whole: Vec<usize> = others.iter().map(|&row| numbers[row][2] as usize).collect();
        let mut at = 0;
        let far = (region.columns.max(region.rows) - 1) * region.step;

        for layer in layers {
            let [frequency, _, octave, _] = numbers[layer.row];
            let cells = (((far + 3) as f32 * frequency.abs()) as usize).saturating_add(2);
            // Two numbers for every part of a line, for the corners below and above.
            let count = (cells + 1).saturating_mul(cells.div_ceil(PART) * 2);

            if cells > WINDOW_CELLS {
                whole.push(octave as usize);
                continue;
            }

            numbers[layer.row][3] = (at * 64 + cells) as f32;
            windows.push(Window { octave: octave as usize, at, cells, is_column: layer.is_column, frequency, shift: layer.shift });
            at += (WINDOW_HEAD + count).next_multiple_of(4);
        }

        whole.sort_unstable();
        whole.dedup();
        windows.sort_by_key(|window| window.octave);

        for row in others.iter().copied().chain(layers.iter().map(|layer| layer.row)) {
            numbers[row][2] = whole.binary_search(&(numbers[row][2] as usize)).map_or(-1.0, |place| place as f32);
        }

        // The smallest layers first, because their corners are read the most.
        let mut small: Vec<(usize, usize)> = layers.iter().filter(|layer| numbers[layer.row][3] >= 0.0).map(|layer| (numbers[layer.row][3] as usize % 64, layer.row)).filter(|layer| layer.0 > 0).collect();
        small.sort_unstable();
        // A look only needs about a quarter of its columns.
        let reads = (region.columns * region.rows) as usize;
        let mut corners: Vec<[f32; 2]> = Vec::new();
        let mut heads: Vec<[f32; 2]> = Vec::new();

        if small.len() < CORNER_LAYERS {
            small.clear();
        }

        for (cells, row) in small {
            let count = (cells + 1) * (cells + 1);

            if count * CORNER_READS > reads || (corners.len() + count) * 4 > corner_memory {
                break;
            }

            let first = numbers[row][3] as usize / 128;
            let parts = cells.div_ceil(PART);
            numbers[row][2] = corners.len() as f32;
            // Where the layer starts is needed for every height, so all of those are in the fast memory, too.
            numbers[row][3] = (heads.len() * 128 + 64 + cells) as f32;
            heads.push([(first + 1) as f32, 0.0]);
            corners.extend((0..count).map(|i| {
                let (x, z) = (i / (cells + 1), i % (cells + 1));
                let part = (z / PART).min(parts - 1);
                [((first + 2 + x * parts + part) * 8 + z - part * PART) as f32, (first + 1) as f32]
            }));
        }

        corners.resize(if corners.is_empty() { 0 } else { rounded(corners.len()) }, [8.0, 0.0]);
        let head_rows = numbers.len();
        numbers.extend(heads.iter().map(|head| [head[0] - 1.0, 0.0, 0.0, 0.0]));
        let corner_rows = numbers.len();
        numbers.extend(corners.chunks(2).map(|two| [two[0][0], two[0][1], two[1][0], two[1][1]]));

        let size = if has_solid { SOLID_SIZE } else { FLAT_SIZE };
        let window_words = rounded(at);
        Self { words: window_words + whole.len() * size, windows, window_words, whole, size, corners: corners.len(), corner_rows, heads: heads.len(), head_rows }
    }
}

/// What is written down of a table that is needed as a whole. Expects `byte_at`, a number of the table.
pub const WHOLE_TABLES: &str = "uint four(uint index) { return table[own + index * 32u]; }
uint two_ways(uint i) {
    uint word = four(i) & 0x0f0f0f0fu;
    return word | (word >> 8 | four(i + 1u & 63u) << 24 & 0x0f000000u) << 4;
}
uint two_pairs(uint i) {
    int a = byte_at(int(i)) + up, b = byte_at(int(i) + 1) + up;
    return uint(byte_at(a) | byte_at(a + 1) << 8 | byte_at(b) << 16 | byte_at(b + 1) << 24);
}
";

/// The same with the numbers that noise at other heights needs.
const SOLID_TABLE: &str = "        for (uint i = 0u; i < 64u; i += 4u) result[start_of + FLATu + (i >> 2)] = uvec4(four(i), four(i + 1u), four(i + 2u), four(i + 3u));
        result[start_of + FLATu + 16u] = uvec4(floatBitsToUint(offset.y), 0u, 0u, 0u);
";

/// Code that writes down the whole table of an octave if something needs it. `words` is how many numbers a seed has.
fn whole_table(words: usize, solid: &str) -> String {
    format!("    if (own_planes.z != 0xffffffffu) {{
        uint start_of = seed * {}u + own_planes.z;
        // The last lookup only decides between 16 directions, so those of two neighbours fit in one byte.
        for (uint i = 0u; i < 64u; i += 4u) result[start_of + (i >> 2)] = uvec4(two_ways(i), two_ways(i + 1u), two_ways(i + 2u), two_ways(i + 3u));
        // Most noise is read at height 0 only, where the first two of three lookups are always the same ones.
        for (uint i = 0u; i < 256u; i += 8u) result[start_of + 16u + (i >> 3)] = uvec4(two_pairs(i), two_pairs(i + 2u), two_pairs(i + 4u), two_pairs(i + 6u));
        result[start_of + 48u] = floatBitsToUint(vec4(offset.x, height, offset.z, blend));
{}    }}
", words / 4, solid.replace("FLAT", &(FLAT_SIZE / 4).to_string()))
}

/// Shuffles the octaves for the seeds that get a real look.
fn shuffle(program: &Program, tables: &Tables, region: &Region) -> (String, Vec<u32>) {
    let words = |name: &Name| name.words();
    let mut names: Vec<[u32; 4]> = Vec::new();

    for noise in &program.noises {
        let octaves = noise.octave_names();

        for half in 0..2 {
            for octave in &octaves {
                names.extend([words(noise.name()), words(octave), [half, 0, 0, 0]]);
            }
        }
    }

    let octaves = names.len() / 3;

    // Which windows an octave has, and where its whole table is.
    for octave in 0..octaves {
        let first = tables.windows.partition_point(|window| window.octave < octave);
        let end = tables.windows.partition_point(|window| window.octave <= octave);
        names.push([first as u32, end as u32, tables.place_of(octave), 0]);
    }

    names.push([region.origin[0] as u32, region.origin[1] as u32, region.columns as u32, region.rows as u32]);
    names.push([region.step as u32, 0, 0, 0]);
    let first_window = names.len();
    names.extend(tables.windows.iter().flat_map(|window| [
        [(window.at / 4) as u32, window.cells as u32, u32::from(window.is_column), 0],
        [window.frequency.to_bits(), window.shift[0].to_bits(), window.shift[1].to_bits(), 0],
    ]));
    let solid = if tables.size == SOLID_SIZE { SOLID_TABLE } else { "" };
    let whole = if tables.whole.is_empty() { String::new() } else { whole_table(tables.words, solid) };
    let code = format!("#version 430 core
layout(local_size_x = {SHUFFLE_THREADS}) in;
// Written four at a time, because every single write is a lot of work for the memory.
layout(std430, binding = 1) writeonly buffer Tables {{ uvec4 result[]; }};
layout(std140, binding = 0) uniform Names {{ uvec4 names[{names}]; }};
layout(location = 0) uniform uint count;
{}// All threads work on the same place of their own table at the same time. The numbers of different threads are next to each
// other, because a card can only read numbers together that are.
shared uint table[{SHUFFLE_THREADS} * 64];
{SEEDS}{POSITIONS}{RANDOM}
uint own;
int up;
int byte_at(int index) {{ return int(table[own + uint(index >> 2 & 63) * {SHUFFLE_THREADS}u] >> ((index & 3) << 3) & 255u); }}
{WHOLE_TABLES}ivec2 above(int x) {{ int at = byte_at(x) + up; return ivec2(byte_at(at), byte_at(at + 1)); }}
// The directions of up to 8 corners behind each other, with 4 bits for each. Those are next to each other in the table.
uint line(int from, int count) {{
    uint all = 0u;
    int shift = (from & 3) << 3;
    uint word = four(uint(from >> 2 & 63));
    for (int i = 0; i < count; i += 4) {{
        uint after = four(uint((from + i + 4) >> 2 & 63));
        uint some = (shift == 0 ? word : word >> shift | after << (32 - shift)) & 0x0f0f0f0fu;
        some = (some | some >> 4) & 0x00ff00ffu;
        all |= ((some | some >> 8) & 0xffffu) << (i << 2);
        word = after;
    }}
    return all;
}}
uvec4 ready;
uint ready_count, ready_place;
void put(uint word) {{
    ready = uvec4(ready.yzw, word);
    ready_count++;
    if ((ready_count & 3u) == 0u) result[ready_place++] = ready;
}}
void main() {{
    uint octave = gl_WorkGroupID.x;
    own = gl_LocalInvocationID.x;
    uint seed = gl_WorkGroupID.y * {SHUFFLE_THREADS}u + own;
    if (seed >= {seeds}) return;
    state = names[octave * 3u] ^ positions({seed});
    if (names[octave * 3u + 2u].x == 1u) {{ next(); next(); }}
    uvec2 low = next();
    uvec2 high = next();
    state = names[octave * 3u + 1u] ^ uvec4(low, high);
    vec3 offset = vec3(next_offset(), 0.0, 0.0);
    offset.y = next_offset();
    offset.z = next_offset();
    up = int(offset.y);
    float height = fract(offset.y), blend = height * height * height * (height * (height * 6.0 - 15.0) + 10.0);
    for (uint i = 0u; i < 64u; i++) table[own + i * {SHUFFLE_THREADS}u] = i * 0x04040404u + 0x03020100u;
    for (uint i = 0u; i < 256u; i++) {{
        uint other = i + next_below(256u - i);
        uint first = own + (i >> 2) * {SHUFFLE_THREADS}u, second = own + (other >> 2) * {SHUFFLE_THREADS}u;
        uint a = table[first] >> ((i & 3u) << 3) & 255u;
        uint b = table[second] >> ((other & 3u) << 3) & 255u;
        table[first] ^= (a ^ b) << ((i & 3u) << 3);
        table[second] ^= (a ^ b) << ((other & 3u) << 3);
    }}
    uvec4 own_planes = names[{octaves}u * 3u + octave];
    ivec4 region = ivec4(names[{octaves}u * 4u]);
    int step_size = int(names[{octaves}u * 4u + 1u].x);
    for (uint layer = own_planes.x; layer < own_planes.y; layer++) {{
        uvec4 what = names[{first_window}u + layer * 2u];
        vec3 layout_of = uintBitsToFloat(names[{first_window}u + layer * 2u + 1u].xyz);
        uint start = seed * {words}u + what.x;
        int cells = int(what.y);
        ivec2 clear = what.z == 1u ? ivec2(~3) : ivec2(~0);
        ready_count = 0u;
        ready_place = start + 1u;
        vec2 place = vec2((layout_of.x < 0.0 ? region.xy + (region.zw - 1) * step_size : region.xy) & clear) + layout_of.yz;
        vec2 cell = floor(place * layout_of.x + offset.xz);
        ivec2 base = ivec2(cell);
        result[start] = floatBitsToUint(vec4(offset.xz - cell, height, blend));
        for (int x = 0; x <= cells; x++) {{
            ivec2 at = above(base.x + x) + base.y;
            for (int z = 0; z < cells; z += {PART}) {{
                int count = min(cells - z, {PART}) + 1;
                put(line(at.x + z, count));
                put(line(at.y + z, count));
            }}
        }}
        while ((ready_count & 3u) != 0u) put(0u);
    }}
{whole}}}
", LEFT, names = names.len(), seeds = "seed_count()", seed = "seed_at(seed)", words = tables.words / 4);
    (code, names.concat())
}

/// Everything that estimates need, as code.
struct Writer<'a> {
    program: &'a Program,
    sea_level: i32,
    /// The noises that only depend on the place. One loop reads all of them, because every copy of the code for noise
    /// takes a driver seconds to compile, and a card has to fetch it over and over. Those at the corners of columns come first.
    plain: Vec<Plain>,
    /// Those that are read again nearby, so their slope is needed, too.
    sloped: Vec<Plain>,
    /// What follows from the slope of another noise: the step, which of the sloped noises, and how many blocks further.
    nearby: Vec<(usize, usize, [f32; 2])>,
    solid: Cell<bool>,
    /// Whether something else already calculated the plain noises.
    is_lattice: bool,
    /// Whether this is for places that others are moved to, which can be at any height.
    is_elsewhere: bool,
    /// The octaves that are only read at the columns of the region, and the rows of all others.
    layers: Vec<Layer>,
    others: RefCell<Vec<usize>>,
}

#[derive(Clone)]
struct Plain {
    id: usize,
    spot: Spot,
    /// Where its octaves start and end in the numbers, and how many blocks it is moved.
    what: [f32; 4],
}

impl Writer<'_> {
    /// Code that reads a noise. The numbers get the frequency, the weight and the table of every octave.
    fn noise(&self, index: usize, mask: u32, scale: f64, flat: bool, place: &str, numbers: &mut Vec<[f32; 4]>) -> String {
        let (first, start, half) = (numbers.len(), self.program.spaces[index], self.program.noises[index].len() / 2);

        for (i, (frequency, stretched, weight)) in self.program.noises[index].layers().enumerate().filter(|(i, _)| mask >> i & 1 == 1) {
            numbers.push([(f64::from(frequency) * scale) as f32, weight, (start + i) as f32, -1.0]);
            numbers.push([(f64::from(stretched) * scale) as f32, weight, (start + half + i) as f32, -1.0]);
        }

        self.others.borrow_mut().extend(first..numbers.len());

        let count = numbers.len() - first;
        if count == 0 {
            "0.0".into()
        } else if flat {
            format!("flat_noise({first}, {}, {place})", numbers.len())
        } else {
            self.solid.set(true);
            format!("noise({first}, {count}, {place})")
        }
    }

    /// Finds the plain noises, and puts their octaves in the numbers.
    fn collect(&mut self, needed: &[bool], numbers: &mut Vec<[f32; 4]>) {
        let program = self.program;
        let known = |id: Option<Id>| match id.map(|id| &program.nodes[id as usize].step) {
            None => Some(0.0),
            Some(&Step::Constant(value)) => Some(f64::from(value)),
            _ => None,
        };

        let mut found = Vec::new();

        for wanted in [Spot::Column, Spot::Here] {
            for (id, node) in program.nodes.iter().enumerate().filter(|(id, _)| needed[*id]) {
                let Step::Noise { noise, scale_xz, scale_y: 0.0, shift: [x, None, z], spot, mask } = node.step else { continue };
                let (Some(x), Some(z)) = (known(x), known(z)) else { continue };

                if spot == wanted && scale_xz != 0.0 {
                    // The frequencies have the scale in them, so what is added to the place must not.
                    found.push((id, (noise, scale_xz, spot, mask), [(x / scale_xz) as f32, (z / scale_xz) as f32]));
                }
            }
        }

        // Generators read some noises three times to know how steep they are, but one reading already tells that.
        let mut taken = vec![false; found.len()];

        for i in 0..found.len() {
            let (id, same, [x, z]) = found[i];

            if taken[i] {
                continue;
            }

            let (noise, scale_xz, spot, mask) = same;
            let highest = program.noises[noise].layers().enumerate().filter(|(octave, _)| mask >> octave & 1 == 1)
                .map(|(_, (frequency, stretched, _))| (f64::from(frequency.max(stretched)) * scale_xz.abs()) as f32).fold(0.0, f32::max);
            let near: Vec<usize> = (i + 1..found.len()).filter(|&other| {
                let (_, key, [other_x, other_z]) = found[other];
                !taken[other] && key == same && (other_x - x).hypot(other_z - z) * highest <= NEAR
            }).collect();
            let first = numbers.len();
            self.noise(noise, mask, scale_xz, true, "", numbers);

            if !self.is_elsewhere {
                self.others.borrow_mut().retain(|&row| row < first);
                self.layers.extend((first..numbers.len()).map(|row| Layer { row, is_column: spot == Spot::Column, shift: [x, z] }));
            }

            let plain = Plain { id, spot, what: [first as f32, numbers.len() as f32, x, z] };

            if near.is_empty() {
                self.plain.push(plain);
                continue;
            }

            for other in near {
                taken[other] = true;
                self.nearby.push((found[other].0, self.sloped.len(), [found[other].2[0] - x, found[other].2[1] - z]));
            }

            self.sloped.push(plain);
        }
    }

    /// Reads all plain noises, and says where the result of each step is.
    fn read_plain(&self, code: &mut String, numbers: &mut Vec<[f32; 4]>) -> HashMap<usize, String> {
        let mut places = HashMap::new();

        if self.is_lattice {
            *code += PLANES;
            places.extend(self.plain.iter().enumerate().map(|(i, plain)| (plain.id, format!("sum_{i}"))));
            places.extend(self.sloped.iter().enumerate().map(|(i, plain)| (plain.id, format!("slope_{i}.x"))));
            places.extend(self.nearby.iter().map(|&(id, from, [x, z])| (id, format!("slope_{from}.x + slope_{from}.y * {} + slope_{from}.z * {}", float(x), float(z)))));
            return places;
        }

        for (list, result, kind, function) in [(&self.plain, "sums", "float", "flat_noise"), (&self.sloped, "slopes", "vec3", "sloped_noise")] {
            if list.is_empty() {
                continue;
            }

            let first = numbers.len();
            numbers.extend(list.iter().map(|plain| plain.what));
            let columns = list.iter().filter(|plain| plain.spot == Spot::Column).count();
            let _ = writeln!(code, "    {kind} {result}[{0}];
    for (int n = 0; n < {0}; n++) {{
        vec4 what = numbers[{first} + n];
        {result}[n] = {function}(int(what.x), int(what.y), (n < {columns} ? column : here).xz + what.zw);
    }}", list.len());
            places.extend(list.iter().enumerate().map(|(i, plain)| (plain.id, if kind == "vec3" { format!("{result}[{i}].x") } else { format!("{result}[{i}]") })));
        }

        places.extend(self.nearby.iter().map(|&(id, from, [x, z])| (id, format!("slopes[{from}].x + slopes[{from}].y * {} + slopes[{from}].z * {}", float(x), float(z)))));
        places
    }

    fn place(&self, spot: Spot) -> &'static str {
        if spot == Spot::Column { "column" } else { "here" }
    }

    /// Has every spline within this one only once, because the compiler copies them to wherever they are used.
    ///
    /// Between two points, a spline is a polynomial. Finding the right one with a few comparisons and reading four numbers is
    /// a lot faster than going through a list of points.
    fn spline(&self, index: usize, numbers: &mut Vec<[f32; 4]>) -> String {
        let spline = &self.program.splines[index];
        let (first, x, slopes) = (numbers.len(), &spline.locations, &spline.slopes);
        let last = x.len() - 1;
        let mut code = format!("float spline_{index}() {{\n    float at = v{}, from = {};\n    int i = 0;\n", spline.coordinate, float(x[0]));

        for (k, &place) in x.iter().enumerate() {
            let _ = writeln!(code, "    if (at >= {0}) {{ i = {1}; from = {0}; }}", float(place), k + 1);
        }

        let constants: Option<Vec<f32>> = spline.values.iter().map(|value| if let SplineValue::Constant(value) = value { Some(*value) } else { None }).collect();

        if let Some(values) = constants {
            numbers.push([values[0], slopes[0], 0.0, 0.0]);
            numbers.extend((0..last).map(|k| {
                let width = x[k + 1] - x[k];
                if width <= 0.0 { return [values[k], slopes[k], 0.0, 0.0]; }
                let rise = (values[k + 1] - values[k]) / width;
                [values[k], slopes[k], (3.0 * rise - 2.0 * slopes[k] - slopes[k + 1]) / width, (slopes[k] + slopes[k + 1] - 2.0 * rise) / (width * width)]
            }));
            numbers.push([values[last], slopes[last], 0.0, 0.0]);
            let _ = writeln!(code, "    vec4 parts = numbers[{first} + i];\n    float t = at - from;\n    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;\n}}");
            return code;
        }

        // One over the width, the slopes of both ends times the width, and the slope outside of all points.
        numbers.push([0.0, 0.0, 0.0, slopes[0]]);
        numbers.extend((0..last).map(|k| {
            let width = x[k + 1] - x[k];
            if width <= 0.0 { [0.0, 0.0, 0.0, slopes[k]] } else { [1.0 / width, slopes[k] * width, slopes[k + 1] * width, 0.0] }
        }));
        numbers.push([0.0, 0.0, 0.0, slopes[last]]);
        let _ = writeln!(code, "    int low = max(i - 1, 0), high = min(i, {last});\n    vec2 ends = vec2(0.0);");

        for (k, &value) in spline.values.iter().enumerate() {
            let _ = match value {
                SplineValue::Constant(value) => writeln!(code, "    if (low == {k}) ends.x = {0};\n    if (high == {k}) ends.y = {0};", float(value)),
                SplineValue::Spline(inner) => writeln!(code, "    if (low == {k} || high == {k}) {{ float value = spline_{inner}(); if (low == {k}) ends.x = value; if (high == {k}) ends.y = value; }}"),
            };
        }

        let _ = writeln!(code, "    vec4 parts = numbers[{first} + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;\n}}");
        code
    }

    fn step(&self, step: &Step, numbers: &mut Vec<[f32; 4]>) -> Result<String, String> {
        let v = |id: Id| format!("v{id}");
        Ok(match *step {
            Step::Constant(value) => float(value),
            Step::Add(a, b) => format!("v{a} + v{b}"),
            Step::Multiply(a, b) => format!("v{a} * v{b}"),
            Step::Least(a, b) => format!("min(v{a}, v{b})"),
            Step::Most(a, b) => format!("max(v{a}, v{b})"),
            Step::Linear(a, factor, extra) => format!("v{a} * {} + {}", float(factor), float(extra)),
            Step::Absolute(a) => format!("abs(v{a})"),
            Step::Square(a) => format!("v{a} * v{a}"),
            Step::Cube(a) => format!("v{a} * v{a} * v{a}"),
            Step::ShrinkNegative(a, factor) => format!("v{a} > 0.0 ? v{a} : v{a} * {}", float(factor)),
            Step::Squeeze(a) => format!("clamp(v{a}, -1.0, 1.0) * (0.5 - clamp(v{a}, -1.0, 1.0) * clamp(v{a}, -1.0, 1.0) / 24.0)"),
            Step::Clamp(a, low, high) => format!("min(max(v{a}, {}), {})", float(low), float(high)),
            Step::Root(a) => format!("sign(v{a}) * sqrt(abs(v{a}))"),
            Step::Inverse(a) => format!("1.0 / v{a}"),
            Step::Mix(t, a, b) => format!("mix(v{a}, v{b}, clamp(v{t}, 0.0, 1.0))"),
            Step::Sine(a) => format!("sin(v{a})"),
            Step::Cosine(a) => format!("cos(v{a})"),
            Step::Floor(a) => format!("floor(v{a})"),
            Step::Ceiling(a) => format!("ceil(v{a})"),
            Step::Coordinate { axis, spot } => format!("{}.{}", self.place(spot), ["x", "y", "z"][axis as usize]),
            Step::Gradient { from_y, to_y, from, to } if self.is_elsewhere => {
                format!("mix({}, {}, clamp((here.y - {}) * {}, 0.0, 1.0))", float(from as f32), float(to as f32), float(from_y as f32), float((1.0 / (to_y - from_y)) as f32))
            }
            Step::Gradient { from_y, to_y, from, to } => {
                let t = ((f64::from(self.sea_level) - from_y) / (to_y - from_y)).clamp(0.0, 1.0);
                float((from + t * (to - from)) as f32)
            }
            Step::Noise { noise, scale_xz, scale_y, shift, spot, mask } => {
                let [x, y, z] = shift.map(|id| id.map_or("0.0".into(), v));
                let xz = float(scale_xz as f32);

                if scale_y == 0.0 && shift[1].is_none() {
                    self.noise(noise, mask, 1.0, true, &format!("{}.xz * {xz} + vec2({x}, {z})", self.place(spot)), numbers)
                } else {
                    self.noise(noise, mask, 1.0, false, &format!("{} * vec3({xz}, {}, {xz}) + vec3({x}, {y}, {z})", self.place(spot), float(scale_y as f32)), numbers)
                }
            }
            Step::Shift { noise, order, spot } => {
                let axes = order.map(|axis| axis.map_or("0.0".into(), |axis| format!("{}.{} * 0.25", self.place(spot), ["x", "y", "z"][axis as usize])));
                format!("{} * 4.0", self.noise(noise, u32::MAX, 1.0, false, &format!("vec3({})", axes.join(", ")), numbers))
            }
            Step::Rarity { noise, input, wide, spot } => {
                format!("rarity(v{input}, {wide}) * abs({})", self.noise(noise, u32::MAX, 1.0, false, &format!("{} / rarity(v{input}, {wide})", self.place(spot)), numbers))
            }
            Step::Range { input, low, high, inside, outside } => format!("v{input} >= {} && v{input} < {} ? v{inside} : v{outside}", float(low), float(high)),
            Step::Spline { spline } => format!("spline_{spline}()"),
            Step::Blended { .. } => return Err("the oldest noise is only for the processor".into()),
            Step::Cells { cells, wanted, otherwise } => {
                let n = format!("n{cells}");
                let value = match wanted {
                    Wanted::Value => format!("{n}.value"),
                    Wanted::First => format!("{n}.first"),
                    Wanted::Second => format!("{n}.second"),
                    Wanted::Sum => format!("({n}.second + {n}.first) * 0.5"),
                    Wanted::Difference => format!("{n}.second - {n}.first"),
                    Wanted::Product => format!("{n}.second * {n}.first * 0.5"),
                    Wanted::Quotient => format!("{n}.first / {n}.second"),
                };
                match self.program.cells[cells].condition {
                    Some((id, low, high)) => {
                        let points = [(wanted.needs_first(), "one"), (wanted.needs_second(), "two")];
                        let tests: Vec<String> = points.iter().filter(|point| point.0)
                            .map(|(_, point)| format!("is_within(at_{id}(vec3({n}.{point}.x, 0.0, {n}.{point}.y)), {}, {})", float(low), float(high))).collect();
                        format!("{} ? {value} : {}", tests.join(" && "), float(otherwise))
                    }
                    None => value,
                }
            }
            Step::Fast { noise, scale_xz, scale_y, shift, spot, mask } => {
                let [x, y, z] = shift.map(|id| id.map_or("0.0".into(), v));
                let (xz, up) = (float(scale_xz as f32), float(scale_y as f32));
                let mask = mask & (1 << self.program.fast[noise].octaves) - 1;
                format!("fast_{noise}_{mask}({} * vec3({xz}, {up}, {xz}) + vec3({x}, {y}, {z}))", self.place(spot))
            }
            Step::Moved { input, by: [x, y, z], spot } => format!("at_{input}({} + trunc(vec3(v{x}, v{y}, v{z})))", self.place(spot)),
        })
    }
}

/// What a program needs to know the seeds, and what it does with the number of one.
fn world_of(program: &Program, seed: &str) -> (String, String) {
    let has_fast = program.nodes.iter().any(|node| matches!(node.step, Step::Fast { .. }));
    if program.cells.is_empty() && !has_fast { (String::new(), String::new()) } else { (SEEDS.to_owned() + WORLD, format!("find_world({seed});")) }
}

/// Gives all variables and splines of a function names of their own.
fn renamed(code: &str, prefix: &str) -> String {
    let mut result = String::with_capacity(code.len() + code.len() / 4);
    let bytes = code.as_bytes();

    for (i, letter) in code.char_indices() {
        let starts = i == 0 || !(bytes[i - 1].is_ascii_alphanumeric() || bytes[i - 1] == b'_' || bytes[i - 1] == b'.');
        let is_variable = matches!(letter, 'v' | 'n') && bytes.get(i + 1).is_some_and(u8::is_ascii_digit);

        if starts && (is_variable || code[i..].starts_with("spline_")) {
            result += prefix;
        }

        result.push(letter);
    }

    result
}

/// Where the code that reads finished noise belongs.
const PLANES: &str = "    // All plain noise.\n";

/// Everything that is needed to write one formula after another.
struct Functions<'a> {
    is_lattice: bool,
    sums: Vec<Sum>,
    /// Which height a depth usually means, and what becomes a picture.
    steps: &'a [(f32, f32)],
    kernel: Option<&'a Kernel>,
    tables: Vec<Table>,
    program: &'a Program,
    sea_level: i32,
    code: String,
    known: Vec<Id>,
    has_solid: bool,
    layers: Vec<Layer>,
    others: Vec<usize>,
}

impl Functions<'_> {
    /// Writes a function for one formula: at any place, or for estimates.
    fn write(&mut self, root: Id, is_elsewhere: bool, numbers: &mut Vec<[f32; 4]>) -> Result<(), String> {
        let program = self.program;
        let needed = program.needed_here(root);

        // Functions only know the ones before them.
        for (_, node) in program.nodes.iter().enumerate().filter(|(id, _)| needed[*id]) {
            let inner = match node.step {
                Step::Moved { input, .. } => Some(input),
                Step::Cells { cells, .. } => program.cells[cells].condition.map(|condition| condition.0),
                _ => None,
            };

            if let Some(inner) = inner.filter(|inner| !self.known.contains(inner)) {
                self.known.push(inner);
                self.write(inner, true, numbers)?;
            }
        }

        let mut writer = Writer { program, sea_level: self.sea_level, plain: Vec::new(), sloped: Vec::new(), nearby: Vec::new(), solid: Cell::new(false), is_lattice: self.is_lattice && !is_elsewhere, is_elsewhere, layers: Vec::new(), others: RefCell::default() };
        let mut code = String::new();
        let used: Vec<String> = needed.iter().enumerate().filter(|(_, needed)| **needed).map(|(id, _)| format!("v{id}")).collect();

        // Splines read their coordinates from here.
        if !writer.is_lattice {
            let _ = writeln!(code, "float {};", used.join(", "));
        }

        let mut splines = vec![false; program.splines.len()];

        for (_, node) in program.nodes.iter().enumerate().filter(|(id, _)| needed[*id]) {
            if let Step::Spline { spline } = node.step {
                program.mark_splines(spline, &mut splines);
            }
        }

        if !writer.is_lattice {
            for index in (0..program.splines.len()).filter(|&index| splines[index]) {
                code += &writer.spline(index, numbers);
            }
        }

        writer.collect(&needed, numbers);

        if is_elsewhere {
            let _ = writeln!(code, "float at_{root}(vec3 here) {{\n    vec3 column = vec3(floor(here.x * 0.25) * 4.0, 0.0, floor(here.z * 0.25) * 4.0);");
        } else {
            let name = if writer.is_lattice { "vec4 rates_at" } else { "float depth" };
            let _ = writeln!(code, "{name}(ivec2 place) {{\n    vec3 here = vec3(place.x, {}, place.y), column = vec3(place.x & ~3, 0, place.y & ~3);", self.sea_level);
        }

        let places = writer.read_plain(&mut code, numbers);
        let mut cells_known = vec![false; program.cells.len()];

        if let Some(kernel) = self.kernel.filter(|_| writer.is_lattice) {
            for (_, node) in program.nodes.iter().enumerate().filter(|(id, _)| needed[*id]) {
                if let Step::Cells { cells, .. } = node.step && !std::mem::replace(&mut cells_known[cells], true) {
                    let _ = writeln!(code, "    Nearest n{cells} = {};", nearest(&program.cells[cells])?);
                }
            }

            let empty: Vec<usize> = writer.plain.iter().filter(|plain| plain.what[0] == plain.what[1]).map(|plain| plain.id).collect();
            let constant = |id: Id| match program.nodes[id as usize].step {
                Step::Constant(value) => Some(value),
                Step::Gradient { from_y, to_y, from, to } => Some((from + ((f64::from(self.sea_level) - from_y) / (to_y - from_y)).clamp(0.0, 1.0) * (to - from)) as f32),
                _ if empty.contains(&(id as usize)) => Some(0.0),
                _ => None,
            };
            let graph = Graph::new(program, root, self.steps, kernel, &constant, &|id| !Graph::is_math(&program.nodes[id as usize].step));
            let mut named = vec![false; program.nodes.len()];
            let (formula, tables) = graph.write(&examples(program, self.sea_level, &graph.reads()), &mut |id| {
                let step = &program.nodes[id as usize].step;
                let mut before = Vec::new();

                if !matches!(step, Step::Cells { .. }) {
                    program.uses(step, &mut |other| before.push(other));
                }

                before.retain(|&other| !std::mem::replace(&mut named[other as usize], true));
                let value = match places.get(&(id as usize)) {
                    Some(place) => place.clone(),
                    None => writer.step(step, numbers)?,
                };
                Ok((before, value))
            })?;
            code += &formula;
            self.tables = tables;
        }

        for (id, node) in program.nodes.iter().enumerate().filter(|(id, _)| needed[*id] && !writer.is_lattice) {
            if let Step::Cells { cells, .. } = node.step && !std::mem::replace(&mut cells_known[cells], true) {
                let _ = writeln!(code, "    Nearest n{cells} = {};", nearest(&program.cells[cells])?);
            }

            let value = match places.get(&id) {
                Some(place) => place.clone(),
                None => writer.step(&node.step, numbers)?,
            };
            let _ = writeln!(code, "    v{id} = {value};");
        }

        code += &if writer.is_lattice { "}\n".to_owned() } else { format!("    return v{root};\n}}\n") };
        self.has_solid |= writer.solid.get();

        if writer.is_lattice {
            let layers = std::mem::take(&mut writer.layers);

            for (list, name, is_sloped) in [(&writer.plain, "sum", false), (&writer.sloped, "slope", true)] {
                self.sums.extend(list.iter().enumerate().map(|(i, plain)| Sum {
                    name: format!("{name}_{i}"),
                    is_sloped,
                    planes: layers.iter().filter(|layer| (plain.what[0] as usize..plain.what[1] as usize).contains(&layer.row)).map(|layer| {
                        let [frequency, weight, octave, _] = numbers[layer.row];
                        Plane { octave: octave as usize, at: 0, frequency, weight, shift: layer.shift, is_column: layer.is_column, is_sloped }
                    }).collect(),
                }));
            }
        }

        self.layers.append(&mut writer.layers);
        self.others.append(writer.others.get_mut());
        self.code += &if is_elsewhere { renamed(&code, &format!("p{root}_")) } else { code };
        Ok(())
    }
}

/// What some steps are at places of different seeds. Every one has the numbers of all these steps.
fn examples(program: &Program, sea_level: i32, steps: &[Id]) -> Vec<Vec<f32>> {
    let mut world = World::new(program);
    let mut found = Vec::new();

    for seed in 0..EXAMPLE_SEEDS {
        world.open(seed * 131 + 11);

        for group in 0..EXAMPLES_PER_SEED {
            world.go_to(&std::array::from_fn(|lane| (group * 8 + lane as i32) * 3571 % 20011), sea_level, &std::array::from_fn(|lane| (group * 8 + lane as i32) * 7331 % 20023));
            let all: Vec<_> = steps.iter().map(|&id| world.get(id)).collect();
            found.extend((0..LANES).map(|lane| all.iter().map(|values| values[lane]).collect()));
        }
    }

    found
}

/// Code that finds the closest points of a grid.
fn nearest(shape: &CellShape) -> Result<String, String> {
    if shape.height != 0 {
        return Err("cells that are different at every height are only for the processor".into());
    }

    let place = if shape.spot == Spot::Column { "column" } else { "here" };
    let metric = match shape.metric {
        Metric::Straight => 0,
        Metric::Squared => 1,
        Metric::Manhattan => 2,
        Metric::Chebyshev => 3,
    };
    Ok(format!("nearest(ivec2({place}.xz), {}, {}, {metric}, {})", shape.width, shape.reach(shape.width), halves(i64::from(shape.salt))))
}

fn halves(number: i64) -> String {
    format!("uvec2({}u, {}u)", number as u32, (number as u64 >> 32) as u32)
}

/// What only programs for a lattice have: finished noise, pictures, and how the places are split.
struct Lattices {
    sums: Vec<Sum>,
    pictures: Vec<Table>,
    places: Option<Places>,
}

/// How a program knows its pictures.
fn describe(pictures: &[Table]) -> String {
    pictures.iter().enumerate().map(|(i, table)| format!("layout(binding = {i}) uniform {} table_{i};\n", match table.kind {
        Kind::Lines => "sampler2D",
        Kind::Layers => "sampler2DArray",
        Kind::Solid => "sampler3D",
    })).collect()
}

/// Code that estimates the height of the ground, how many numbers it needs for each octave, and the noise that has to be
/// finished before for a lattice.
fn ground(generator: &Generator, program: &Program, region: &Region, corner_memory: usize, numbers: &mut Vec<[f32; 4]>) -> Result<(String, Tables, Lattices), String> {
    let mut functions = Functions { is_lattice: region.places.is_some(), sums: Vec::new(), steps: &generator.steps, kernel: region.kernel, tables: Vec::new(), program, sea_level: generator.sea_level, code: String::new(), known: Vec::new(), has_solid: false, layers: Vec::new(), others: Vec::new() };
    functions.write(generator.depth, false, numbers)?;
    let Functions { mut code, has_solid, layers, others, mut sums, tables: pictures, .. } = functions;
    let mut tables = Tables::new(&layers, &others, has_solid, region, corner_memory, numbers);

    let mut places = region.places;

    if let Some(places) = &mut places {
        *places = places.split_for(&sums).ok_or("there is not enough fast memory")?;

        for sum in &mut sums {
            for plane in &mut sum.planes {
                plane.at = tables.window_words;
                tables.window_words += places.plane_words() * if sum.is_sloped { 3 } else { 1 };
            }
        }

        tables.words += tables.window_words;
        code = code.replacen(PLANES, &sift::read(&sums, places), 1);
    }

    let fast = fast_functions(program, &program.needed(generator.depth), numbers);
    let cells = fast + &if program.cells.is_empty() {
        String::new()
    } else {
        CELLS.replace("FACTOR_LOW", &format!("{}u", JavaRandom::FACTOR as u32)).replace("FACTOR_HIGH", &format!("{}u", (JavaRandom::FACTOR >> 32) as u32))
            .replace("X_STEP", &halves(X_STEP)).replace("Z_STEP", &halves(Z_STEP))
            + "bool is_within(float value, float low, float high) { return value >= low && value <= high; }\n"
    };
    let steps = generator.steps.len();
    let first_step = numbers.len();

    if region.places.is_none() {
        numbers.extend(generator.steps.iter().map(|step| [step.0, step.1, 0.0, 0.0]));
    }

    let Tables { window_words, size, .. } = tables;
    let whole = tables.whole.len();
    // Which of the two ways there are to read a layer.
    let layer = |window: &str, table: &str| match (tables.windows.is_empty(), whole == 0) {
        (false, true) => format!("{window}(int(layer.w), int(layer.z), p * layer.x)"),
        (true, _) => format!("{table}(int(layer.z), p * layer.x)"),
        _ => format!("(layer.w >= 0.0 ? {window}(int(layer.w), int(layer.z), p * layer.x) : {table}(int(layer.z), p * layer.x))"),
    };
    // What no layer needs is not in the program at all.
    let has = |kind: &dyn Fn(usize) -> bool| layers.iter().any(|layer| numbers[layer.row][3] >= 0.0 && kind(numbers[layer.row][3] as usize)).to_string();
    let (before, after) = NOISE.split_once("// The octaves of a noise").unwrap_or((NOISE, ""));
    let noise = [before, WINDOWS, "// The octaves of a noise", after].concat().replace("WAYS", &ways()).replace("PART", &PART.to_string())
        .replace("HAS_LINES", &has(&|code| code & 64 == 0)).replace("HAS_CORNERS", &has(&|code| code & 64 != 0))
        .replace("HEADS", &tables.heads.to_string()).replace("HEAD_ROWS", &tables.head_rows.to_string()).replace("CORNERS", &tables.corners.to_string()).replace("CORNER_ROWS", &tables.corner_rows.to_string()).replace("THREADS", &THREADS.to_string())
        .replace("FLAT_LAYER", &layer("window_perlin", "flat_perlin")).replace("SLOPED_LAYER", &layer("sloped_window", "sloped_perlin")) + &if has_solid { SOLID_NOISE.replace("FLAT_SIZE", &FLAT_SIZE.to_string()) } else { String::new() };
    let unpack = if tables.corners == 0 { "" } else { "    unpack_corners(thread);\n" };
    let estimate = if region.places.is_some() { String::new() } else { format!("int estimate(ivec2 place) {{
    float at = depth(place);
    int low = 0, high = {steps};
    while (low < high) {{
        int middle = (low + high) / 2;
        if (numbers[{first_step} + middle].x <= at) low = middle + 1; else high = middle;
    }}
    vec2 from = numbers[{first_step} + max(low - 1, 0)].xy;
    if (low == 0 || low == {steps}) return int(from.y);
    vec2 to = numbers[{first_step} + low].xy;
    return int(mix(from.y, to.y, (at - from.x) / (to.x - from.x)));
}}
") };
    let code = format!("// Whole tables stay where they are. A copy in the fast memory would leave less of it for other seeds.
uint four(int octave, int index) {{ return shuffled[start + {window_words}u + uint(octave * {size} + index)]; }}
// Where each of them starts is needed every time, and is only a few numbers.
shared vec4 offsets[{0}];
shared uint corners[{1}];
shared vec2 heads[{2}];
uvec2 window(int at) {{ return uvec2(shuffled[start + uint(at * 2)], shuffled[start + uint(at * 2 + 1)]); }}
void unpack_corners(uint thread);
void fetch(uint thread) {{
    for (uint i = thread; i < {0}u; i += {THREADS}u) {{
        uint at = start + {window_words}u + i * {size}u + 192u;
        offsets[i] = uintBitsToFloat(uvec4(shuffled[at], shuffled[at + 1u], shuffled[at + 2u], shuffled[at + 3u]));
    }}
{unpack}}}
vec4 offset(int octave) {{ return offsets[octave]; }}
int ends(int octave, int index) {{
    index &= 255;
    return int(four(octave, index >> 2) >> ((index & 3) << 3) & 255u);
}}
int pairs(int octave, int index) {{ return int(four(octave, 64 + (index >> 1)) >> ((index & 1) << 4) & 65535u); }}
{noise}
{cells}{pictures}{code}
{estimate}", whole.max(1), tables.corners.max(1), tables.heads.max(1), pictures = describe(&pictures));
    Ok((code, tables, Lattices { sums, pictures, places }))
}

fn look(generator: &Generator, region: &Region, sketch: &Sketch) -> Result<(String, Vec<f32>, Tables), String> {
    let mut numbers = Vec::new();
    let across = RANGE + 1;
    let moves = across * across;
    let cells = ((sketch.columns * sketch.rows) as usize).div_ceil(CELL_STEPS) * CELL_STEPS;
    let used = moves as usize * 8 + 20 + QUEUE * 4 + cells * 2 + generator.glimpse.octaves * 24;

    if used > FAST_MEMORY {
        return Err("the drawing is so large that only the processor can search".into());
    }

    let (ground, tables, ..) = ground(generator, &generator.glimpse, region, CORNER_MEMORY.min(FAST_MEMORY - used), &mut numbers)?;

    let (world, find) = world_of(&generator.glimpse, "seed_at(slot)");
    let look = format!("#version 430 core
layout(local_size_x = {THREADS}) in;
struct Probe {{ ivec4 what; ivec4 cells; ivec4 weight_depth; }};
layout(std430, binding = 1) readonly buffer Tables {{ uint shuffled[]; }};
layout(std430, binding = 2) readonly buffer Probes {{ Probe probes[]; }};
layout(std430, binding = 3) buffer Results {{ uint found; uint passed; uint space[2]; uvec4 results[]; }};
layout(location = 0) uniform uint count;
{world}layout(location = 1) uniform int probe_count;
layout(location = 2) uniform int step_size;
layout(location = 3) uniform float needed;
layout(location = 4) uniform bool lenient;
layout(location = 5) uniform uint most_results;
layout(std140, binding = 0) uniform Numbers {{ vec4 numbers[{}]; }};
layout(location = 6) uniform ivec2 origin;
layout(location = 7) uniform int columns;
{LEFT}// The ground at the cells of the grid, two in one number. The highest bit of each half says that it is known, or that it
// is in the queue.
shared uint heights[{}];
shared uint queue[{QUEUE}];
shared uint queued;
shared bool is_full;
// The number of a move in the lowest 8 bits, and its score in the others.
shared uint moves[2][{moves}];
uint pack_move(int number, float score) {{ return uint(number) | uint(round(score * 8388608.0)) << 8; }}
int number_of(uint move) {{ return int(move & 255u); }}
float score_of(uint move) {{ return float(move >> 8) / 8388608.0; }}
shared uint left;
shared uint best;
const int SEA = {};
uint start;
{ground}
int ground(int cell) {{ return int(heights[cell >> 1] >> ((cell & 1) << 4) & 32767u) - 8192; }}
int sides_of(Probe probe) {{ return probe.what.x == 5 ? 0 : probe.cells.w == 0 && (probe.what.x == 3 || probe.what.x == 4) ? 3 : 1; }}
int cell_of(int number) {{ return (number / {across} * 2 - {RANGE}) * columns + number % {across} * 2 - {RANGE}; }}
void take(int number) {{
    if (most_close != 0u && (close[list + 1u + uint(number >> 5)] >> (number & 31) & 1u) == 0u) return;
    uint slot = atomicAdd(left, 1u);
    moves[0][slot] = pack_move(number, 0.0);
}}
// Puts the cells that a probe needs and nobody knows in the queue, until it is full.
void ask(Probe probe, int now, uint thread, uint alive, uint full) {{
    int sides = sides_of(probe);
    for (uint i = thread; i < alive; i += {THREADS}u) {{
        int move = cell_of(number_of(moves[now][i]));
        for (int side = 0; side < sides; side++) {{
            int cell = move + probe.cells[side];
            uint bit = 32768u << ((cell & 1) << 4);
            if ((heights[cell >> 1] & bit) != 0u || (atomicOr(heights[cell >> 1], bit) & bit) != 0u) continue;
            uint slot = atomicAdd(queued, 1u);
            if (slot < full) queue[slot] = uint(cell);
            else {{
                atomicAnd(heights[cell >> 1], ~bit);
                is_full = true;
            }}
        }}
    }}
}}
bool fits(int kind, int height, int wanted, int off) {{
    switch (kind) {{
        case 2: return height >= wanted - off - 25 && height <= wanted + off;
        case 4: return height <= SEA + 25;
        case 1: return height <= SEA + 5 && abs(height - wanted) <= off;
        default: return abs(height - wanted) <= off;
    }}
}}
float rate(int kind, int height, int sides, int wanted, int off, float depth) {{
    float alike = clamp(1.0 - float(abs(height - wanted) - off) / 50.0, 0.0, 1.0);
    if (kind == 4) return height < SEA - 1 ? (sides >= SEA ? 1.0 : 0.4) : clamp(1.0 - float(height - SEA) / 40.0, 0.0, 0.7);
    if (kind == 3) return alike * clamp(float(sides - height) / max(1.0, depth * 0.7), 0.0, 1.0);
    return alike;
}}
void main() {{
    uint thread = gl_LocalInvocationID.x;
    uint slot = gl_WorkGroupID.x;
    if (slot >= seed_count()) return;
    list = slot * 9u;
    start = slot * {}u;
    {find}
    fetch(thread);
    for (uint i = thread; i < {}u; i += {THREADS}u) heights[i] = 0u;
    float possible = 1.0;
    if (thread == 0u) {{ left = 0u; best = 0u; queued = 0u; }}
    barrier();
    for (int i = int(thread); i < {moves}; i += {THREADS}) take(i);
    barrier();
    uint alive = left;
    barrier();
    if (thread == 0u) left = 0u;
    barrier();
    int now = 0;
    // The heights for all probes before this one are known, for every move that is left.
    int ready = 0;
    for (int p = 0; p < probe_count; p++) {{
        Probe probe = probes[p];
        if (p >= ready) {{
            // Calculating a height is nearly all of the work, and takes the same time for one thread as for all of them.
            // So the missing ones are collected first, and what the next probes need fills up the last turn.
            ready = p + 1;
            bool again = true;
            while (again) {{
                if (thread == 0u) is_full = false;
                barrier();
                ask(probe, now, thread, alive, {QUEUE}u);
                barrier();
                uint asked = queued;
                again = is_full;
                barrier();
                if (asked == 0u) break;
                uint full = min((asked + {THREADS}u - 1u) / {THREADS}u * {THREADS}u, {QUEUE}u);
                for (int more = 0; !again && more < {AHEAD} && ready < probe_count && asked < full; more++) {{
                    ask(probes[ready], now, thread, alive, full);
                    barrier();
                    asked = queued;
                    barrier();
                    if (asked <= full) ready++;
                }}
                asked = min(asked, full);
                for (uint i = thread; i < asked; i += {THREADS}u) {{
                    int cell = int(queue[i]);
                    int height = estimate(origin + ivec2(cell % columns, cell / columns) * step_size);
                    atomicOr(heights[cell >> 1], uint(clamp(height, -8000, 8000) + 8192) << ((cell & 1) << 4));
                }}
                barrier();
                if (thread == 0u) queued = 0u;
                barrier();
            }}
        }}
        int kind = probe.what.x;
        float weight = intBitsToFloat(probe.weight_depth.x);
        possible -= weight;
        // A move that is far behind never gets enough from what is left, even if that is not impossible yet.
        float hope = possible * mix(needed, 1.0, 0.5);
        for (uint i = thread; i < alive; i += {THREADS}u) {{
            int number = number_of(moves[now][i]);
            float score = score_of(moves[now][i]);
            if (kind == 5) {{
                score += weight;
            }} else {{
                int move = cell_of(number);
                int height = ground(move + probe.cells.x), sides = -100000;
                if (probe.what.w != 0 && !lenient && !fits(kind, height, probe.what.y, probe.what.z)) continue;
                if (sides_of(probe) == 3) sides = max(ground(move + probe.cells.y), ground(move + probe.cells.z));
                score += weight * rate(kind, height, sides, probe.what.y, probe.what.z, intBitsToFloat(probe.weight_depth.y));
            }}
            if (score + hope > needed) {{
                uint slot = atomicAdd(left, 1u);
                moves[1 - now][slot] = pack_move(number, score);
            }}
        }}
        barrier();
        alive = left;
        barrier();
        if (alive == 0u) return;
        if (thread == 0u) left = 0u;
        now = 1 - now;
        barrier();
    }}
    // The score comes first and the number of the move after it, so the largest one belongs to the best move.
    for (uint i = thread; i < alive; i += {THREADS}u) atomicMax(best, uint(clamp(score_of(moves[now][i]), 0.0, 1.0) * 1048575.0) << 8 | moves[now][i] & 255u);
    barrier();
    if (thread == 0u) {{
        uint place = atomicAdd(found, 1u);
        if (place < most_results) results[place] = uvec4(seed_at(slot), best & 255u, best >> 8, score_at(slot) << 16 | (most_close == 0u ? 0u : close[list] >> 16));
    }}
}}
", numbers.len(), cells / 2, generator.sea_level, tables.words, cells / 2);
    Ok((look, numbers.concat(), tables))
}
