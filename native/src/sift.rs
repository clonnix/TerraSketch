//! Writes the programs that sort out seeds, which only have to know roughly how high the ground is at a few hundred places.
//!
//! Whatever shuffles the table of an octave also calculates its noise at all of those places. So the table never leaves the
//! fast memory, and the program after it only has to add up bytes.

use crate::gpu::{FAST_MEMORY, POSITIONS, SEEDS, THREADS, WHOLE_TABLES, float};
use crate::kernel::Kernel;
use crate::program::Program;
use crate::search::RANGE;
use std::collections::BTreeSet;
use std::fmt::Write;

/// Threads that shuffle at the same time. Each one has a table of its own in the fast memory.
pub const SHUFFLE_THREADS: usize = 32;
/// Teams of so many threads that read the same tables and share the noise that is made from them. One team mostly waits for
/// what it reads, and more of them hardly need more memory.
const TEAMS: usize = 4;
/// That only helps when there is enough to share: so many columns of noise for every table.
const SHARED_COLUMNS: usize = 35;
/// How many cells there is room for then, and the most memory of a group in bytes. With more, a card has room for too few.
const TEAM_CELLS: usize = 7;
const TEAM_MEMORY: usize = 24 << 10;
/// Numbers in the fast memory for each of them, for the places where the last lookups of every column start. Then the table
/// itself is not needed anymore, and the directions can take its place.
const MOST_BASES: usize = 16;
/// Long waves have the same corners for many places, so what those add to a column is calculated first. This many cells
/// in one direction are possible, as long as that saves some work.
const MOST_CELLS: usize = 15;
/// About how many steps four corners of a column are, and how many more four places need without them.
const CORNER_WORK: usize = 150;
const PLACE_WORK: usize = 340;
/// How many rows are calculated at once.
const MOST_ROWS: usize = 16;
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
#[derive(Clone, Copy, Default)]
pub struct Places {
    pub origin: [i32; 2],
    pub columns: usize,
    pub rows: usize,
    pub step: i32,
    /// How many rows are calculated at once.
    pub strip: usize,
}

/// What has to be in the fast memory for every thread that shuffles. A card has about 100 KB of that for each of its units, so
/// how many seeds those work on at once only depends on this. With too few, they mostly wait for their own results.
struct Room {
    teams: usize,
    extra: Extra,
    /// How many cells there is room for.
    cells: usize,
}

/// What else is in there, so less has to be calculated for every lookup.
#[derive(Clone, Copy, PartialEq)]
enum Extra {
    Nothing,
    /// The places where the last lookups of every column start. The table itself is not needed after that.
    Bases,
    /// A second table with the directions.
    Ways,
}

impl Places {
    /// Splits the rows into strips. Each of those is calculated on its own, so it needs less memory.
    pub fn split_for(mut self, sums: &[Sum]) -> Option<Self> {
        self.strip = self.rows.div_ceil(self.rows.div_ceil(MOST_ROWS)).next_multiple_of(4);
        self.room(sums).map(|_| self)
    }

    fn room(&self, sums: &[Sum]) -> Option<Room> {
        let planes = || sums.iter().flat_map(|sum| &sum.planes);
        let of_octave = |octave: usize| planes().filter(move |plane| plane.octave == octave);
        let most_planes = planes().map(|plane| of_octave(plane.octave).count()).max().unwrap_or(0);
        let octaves = planes().map(|plane| plane.octave).collect::<BTreeSet<_>>().len().max(1);
        // Slopes are about as much work as the noise itself.
        let columns = planes().map(|plane| if plane.is_sloped { 2 } else { 1 }).sum::<usize>() * self.columns * self.rows.div_ceil(self.strip);
        let (teams, cells) = if columns / octaves < SHARED_COLUMNS { (1, MOST_CELLS) } else { (TEAMS, TEAM_CELLS) };
        let kinds = if planes().any(|plane| plane.is_sloped) { 2 } else { 1 };
        let bases = most_planes * self.columns;
        let size = |extra: usize| (64 + extra + teams * kinds * (cells + 1)) * SHUFFLE_THREADS * 4;
        let extra = if teams == 1 {
            // Only places that need all their lookups gain more from those than they cost.
            let alone = planes().filter(|plane| self.corners(plane, cells) == 0).count();
            if bases <= MOST_BASES && alone * 3 >= planes().count() { Extra::Bases } else { Extra::Nothing }
        } else if size(bases) <= TEAM_MEMORY {
            Extra::Bases
        } else if size(64) <= TEAM_MEMORY {
            Extra::Ways
        } else {
            Extra::Nothing
        };
        let used = size(match extra { Extra::Nothing => 0, Extra::Bases => bases, Extra::Ways => 64 });
        (used <= FAST_MEMORY).then_some(Room { teams, extra, cells })
    }

    /// The rows of a column fill whole numbers, with four of them in each.
    fn column_words(&self) -> usize {
        self.strip / 4
    }

    fn strip_words(&self) -> usize {
        (self.columns * self.column_words()).next_multiple_of(4)
    }

    pub fn plane_words(&self) -> usize {
        self.strip_words() * self.rows.div_ceil(self.strip)
    }

    /// How many corners a column has at most, if that is less work than calculating those of every place, and if there is
    /// memory for so many cells.
    fn corners(&self, plane: &Plane, most_cells: usize) -> usize {
        let cells = (((self.strip - 1) as i32 * self.step + 3) as f32 * plane.frequency.abs()) as usize + 2;
        if cells <= most_cells && (cells + 1).div_ceil(4) * CORNER_WORK < self.column_words() * PLACE_WORK { cells + 1 } else { 0 }
    }
}

/// Reads all noise of a place.
pub fn read(sums: &[Sum], places: &Places) -> String {
    let mut code = String::new();

    if sums.is_empty() {
        return code;
    }

    let (row, strip) = if places.strip < places.rows { (format!("lattice.y % {}", places.strip), format!("lattice.y / {} * {} + ", places.strip, places.strip_words())) } else { ("lattice.y".into(), String::new()) };
    let _ = writeln!(code, "    int row = {row};\n    first_word = start + uint({strip}lattice.x * {} + (row >> 2));\n    turn = (row & 3) << 3;", places.column_words());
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
    uint other = place + next_below(256u - place), at = own | other << 3 & 0x7e0u;
    int other_turn = int(other << 3 & 31u);
    uint word = table[at], value = word >> other_turn;
    table[at] = word ^ ((value ^ table[word_at] >> turn) & 255u) << other_turn;
    return (value & 255u) << turn;
}
";

const NOISE: &str = "
int entry(int index) { return int(table[own | uint(index) << 3 & 0x7e0u] >> (index << 3 & 31) & 255u); }
int up;
ivec2 above(int x) { int at = entry(x) + up; return ivec2(entry(at), entry(at + 1)); }
// The directions for four numbers of the table at once. The three parts of a direction have two bits each: 0, 1 or 2 for
// -1, 0 or 1. The digits of a number say which two parts are not zero, and which way.
uint directions_of(uint a) {
    uint b = a >> 1, c = a >> 2, d = a >> 3;
    uint east = ~d | c & ~a, up = d | ~c, south = (d | c) & ~(d & c & ~a);
    uint west = d & b | ~d & a, down = d & a | ~d & b;
    return ~east & 0x01010101u | (east & ~west) << 1 & 0x02020202u | ~up << 2 & 0x04040404u | (up & ~down) << 3 & 0x08080808u
        | ~south << 4 & 0x10101010u | (south & ~b) << 5 & 0x20202020u;
}
// Those for four corners that are next to each other.
uint directions(int index) {
    uint at = uint(index) << 3;
#ifdef KEEPS_WAYS
    return after(ways_of[own | at + 32u & 0x7e0u], ways_of[own | at & 0x7e0u], index << 3 & 31);
#endif
    uint four = after(table[own | at + 32u & 0x7e0u], table[own | at & 0x7e0u], index << 3 & 31);
#ifdef KEEPS_BASES
    return four;
#else
    return directions_of(four);
#endif
}
void find_directions(uint team) {
    for (uint i = team; i < 64u; i += TEAMSu) WAYS_TABLE[own | i << 5] = directions_of(table[own | i << 5]);
}
// A whole number in the lowest digits of one with a fraction, which is a lot faster than the usual way.
const float WHOLE = 12582912.0;
int whole(float value) { return floatBitsToInt(value + WHOLE) - 0x4b400000; }
ivec4 whole(vec4 value) { return floatBitsToInt(value + WHOLE) - 0x4b400000; }
// The cell of a place, and how far it is from the middle of that.
int split(float place, out float middle) {
    // Adding a large number and taking it away again would be a bit faster, but compilers of NVIDIA leave both out, even when they
    // must not. Then every place is in the middle of its cell, and no score means anything.
    float cell = roundEven(place);
    middle = place - cell;
    return int(cell);
}
// How much the end of a cell counts, and how fast that changes.
float blend_of(float middle) { return middle * (middle * middle * (middle * middle * 6.0 - 5.0) + 1.875) + 0.5; }
float change_of(float middle) { return middle * middle * (middle * middle * 30.0 - 15.0) + 1.875; }

vec4 layer;
vec3 start;
// Which row this strip starts with.
int first_row;
// How much the corners below and above count, and how far those are from height 0.
vec2 level, rise;
// How much a step of a direction counts, to the east, up, and to the south. The four are the corners in the west below and
// above, and the same in the east.
ivec4 to_east, to_up, to_south, slope_east, slope_up, slope_south, bias;
int cell_of_column(int x, out float middle) { return split((float(x) + layer.y) * layer.x + start.x, middle); }
void go_to_column(float middle, bool is_sloped) {
    float blend = blend_of(middle);
    vec4 far = vec4(middle + 0.5, middle + 0.5, middle - 0.5, middle - 0.5);
    vec4 both = vec4((1.0 - blend) * level, blend * level) * VALUE_SCALE;
    to_east = whole(both * far);
    // The digits of these are further to the left.
    to_up = whole(both * rise.xyxy * 0.25);
    to_south = whole(both * 0.0625);
    bias = ivec4(to_east.x + to_east.y + to_east.z + to_east.w + (to_up.x + to_up.y + to_up.z + to_up.w << 2), to_south.x + to_south.y + to_south.z + to_south.w << 4, 0, 0);
    if (is_sloped) {
        vec4 change = vec4(-level, level) * (change_of(middle) * SLOPE_SCALE), more = both * (SLOPE_SCALE / VALUE_SCALE);
        slope_east = whole(change * far + more);
        slope_up = whole(change * rise.xyxy * 0.25);
        slope_south = whole(change * 0.0625);
        bias.z = slope_east.x + slope_east.y + slope_east.z + slope_east.w + (slope_up.x + slope_up.y + slope_up.z + slope_up.w << 2);
        bias.w = slope_south.x + slope_south.y + slope_south.z + slope_south.w << 4;
    }
    bias *= -65537;
}
// What the corners of a column add in two rows: at that row, and for every step from it to the south. Both rows are in one
// number, so one step is enough for them.
void add_corners(uint ways, int i, bool is_sloped, inout ivec4 sum) {
    int east = int(ways & 0x00030003u), high = int(ways & 0x000c000cu), south = int(ways & 0x00300030u);
    sum.x += east * to_east[i] + high * to_up[i];
    sum.y += south * to_south[i];
    if (is_sloped) {
        sum.z += east * slope_east[i] + high * slope_up[i];
        sum.w += south * slope_south[i];
    }
}
ivec4 corners(uvec4 ways, bool is_sloped) {
    ivec4 sum = bias;
    add_corners(ways.x, 0, is_sloped, sum);
    add_corners(ways.y, 1, is_sloped, sum);
    add_corners(ways.z, 2, is_sloped, sum);
    add_corners(ways.w, 3, is_sloped, sum);
    return sum;
}
// What is the same for a row in all columns: the cell it is in, and how much the noise and the slope at the start and the end of
// that count. These are parts of 4096. The ones after that are for how fast the noise changes to the south.
struct Row { int cell, rest, blend, after_start, before_end, change, start_change, end_change; };
Row row_at(int row, ivec2 clear, int lowest, bool is_sloped) {
    float middle;
    Row result;
    result.cell = split((float(origin.y + (first_row + row) * step_size & clear.y) + layer.z) * layer.x + start.z, middle) - lowest;
    int blend = whole(blend_of(middle) * 4095.0), behind = whole((middle + 0.5) * 4095.0), rest = 4096 - blend;
    result.rest = rest;
    result.blend = blend;
    result.after_start = rest * behind >> 12;
    result.before_end = blend * (behind - 4096) >> 12;
    if (is_sloped) {
        // How fast the end starts to count more.
        int square = (behind - 2048) * (behind - 2048) >> 12, change = (square * (square * 30 - 61440) >> 12) + 7680;
        result.change = change * SLOPE_PART >> 12;
        result.start_change = (rest - (change * behind >> 12)) * SLOPE_PART >> 12;
        result.end_change = (blend + (change * (behind - 4096) >> 12)) * SLOPE_PART >> 12;
    }
    return result;
}
// A corner is two numbers with 16 bits in one.
ivec2 corner_of(uint both) { return ivec2(int(both) << 16 >> 16, int(both) >> 16); }
uvec4 ready[3];
void put(int part, uint at, uint four) {
    ready[part] = uvec4(ready[part].yzw, four);
    if ((at & 3u) == 3u) result[at >> 2] = ready[part];
}
// A number between -1 and 1 as the highest byte.
uint top_byte(int value) { return uint(value << 5 ^ 0x80000000) & 0xff000000u; }
uint value, east, south;
void add_row(Row row, ivec4 base, bool has_corners, bool is_sloped) {
    ivec4 low, high;
    if (has_corners) {
        uint at = mine | uint(row.cell) << SHIFTu;
        low.xy = corner_of(edges[at]);
        high.xy = corner_of(edges[at + LINEu]);
        if (is_sloped) { low.zw = corner_of(slope_edges[at]); high.zw = corner_of(slope_edges[at + LINEu]); }
    } else if (HAS_PLACES) {
        uvec4 ways = uvec4(directions(base.x + row.cell), directions(base.y + row.cell), directions(base.z + row.cell), directions(base.w + row.cell));
        ivec4 sum = corners(ways & 0xffu | ways << 8 & 0xff0000u, is_sloped);
        low = sum << 16 >> 16;
        high = sum + 32768 >> 16;
    }
    value = value >> 8 | top_byte(low.x * row.rest + high.x * row.blend + low.y * row.after_start + high.y * row.before_end);
    if (is_sloped) {
        east = east >> 8 | top_byte(low.z * row.rest + high.z * row.blend + low.w * row.after_start + high.w * row.before_end);
        south = south >> 8 | top_byte((high.x - low.x) * row.change + low.y * row.start_change + high.y * row.end_change);
    }
}
void put_row(uint at, bool is_sloped) {
    put(0, at, value);
    if (is_sloped) { put(1, at + PLANE_WORDSu, east); put(2, at + PLANE_WORDSu * 2u, south); }
}
// `first_base` is where the last lookups start, for every column.
void write_plane(uint first, uint first_base, int most_corners, ivec2 clear, bool is_sloped) {
    int lowest = 0;
    if (HAS_CORNERS && most_corners > 0) {
        float unused;
        int z = origin.y + (layer.x < 0.0 ? first_row + ROWS - 1 : first_row) * step_size & clear.y;
        lowest = split((float(z) + layer.z) * layer.x + start.z, unused);
    }
    bool has_corners = HAS_CORNERS && most_corners > 0;
    FIND_THEM
    for (int column = 0; column < COLUMNS; column++) {
        float middle;
        int column_cell = cell_of_column(origin.x + column * step_size & clear.x, middle);
#ifdef KEEPS_BASES
        uint four = bases[own | first_base + uint(column) << 5];
        ivec4 base = ivec4(four & 255u, four >> 8 & 255u, four >> 16 & 255u, four >> 24) + lowest;
#else
        ivec4 base = ivec4(above(column_cell), above(column_cell + 1)) + lowest;
#endif
        go_to_column(middle, is_sloped);
        if (HAS_CORNERS && most_corners > 0) {
            for (int i = 0; i < most_corners; i += 4) {
                uvec4 ways = uvec4(directions(base.x + i), directions(base.y + i), directions(base.z + i), directions(base.w + i));
                ivec4 even = corners(ways, is_sloped), odd = corners(ways >> 8, is_sloped);
                uint at = mine | uint(i) << SHIFTu;
                edges[at] = uint(even.x & 0xffff | even.y << 16);
                edges[at + LINEu] = uint(odd.x & 0xffff | odd.y << 16);
                edges[at + LINEu * 2u] = uint(even.x + 32768) >> 16 | uint(even.y + 32768) & 0xffff0000u;
                edges[at + LINEu * 3u] = uint(odd.x + 32768) >> 16 | uint(odd.y + 32768) & 0xffff0000u;
                if (is_sloped) {
                    slope_edges[at] = uint(even.z & 0xffff | even.w << 16);
                    slope_edges[at + LINEu] = uint(odd.z & 0xffff | odd.w << 16);
                    slope_edges[at + LINEu * 2u] = uint(even.z + 32768) >> 16 | uint(even.w + 32768) & 0xffff0000u;
                    slope_edges[at + LINEu * 3u] = uint(odd.z + 32768) >> 16 | uint(odd.w + 32768) & 0xffff0000u;
                }
            }
        }
        uint at = first + uint(column * COLUMN_WORDS);
        ADD_THEM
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

impl Shuffle<'_> {
    /// The program and the numbers that it reads, if there is enough fast memory for it.
    pub fn write(&self) -> Option<(String, Vec<u32>)> {
        let mut names: Vec<[u32; 4]> = Vec::new();

        for noise in &self.program.noises {
            let octaves = noise.octave_names();

            for half in 0..2 {
                for octave in &octaves {
                    names.extend([noise.name().words(), octave.words(), [half, 0, 0, 0]]);
                }
            }
        }

        let places = &self.places;
        let room = places.room(self.sums)?;
        let octaves = names.len() / 3;
        let mut planes: Vec<&Plane> = self.sums.iter().flat_map(|sum| &sum.planes).collect();
        // Those with corners and those with slopes are always together, so the threads take the same way.
        planes.sort_by_key(|plane| plane.octave);

        let strips = places.rows.div_ceil(places.strip);

        for octave in 0..octaves {
            let first = planes.partition_point(|plane| plane.octave < octave) * strips;
            let end = planes.partition_point(|plane| plane.octave <= octave) * strips;
            names.push([first as u32, end as u32, (self.whole)(octave), 0]);
        }

        let first_plane = names.len();
        let corners: Vec<usize> = planes.iter().map(|plane| places.corners(plane, room.cells)).collect();
        let mut most_planes = 0;

        for (i, (plane, &corners)) in planes.iter().zip(&corners).enumerate() {
            let number = i - planes.partition_point(|other| other.octave < plane.octave);
            most_planes = most_planes.max(number + 1);
            names.extend((0..strips).flat_map(|strip| [
                [plane.frequency.to_bits(), plane.shift[0].to_bits(), plane.shift[1].to_bits(), (plane.at + strip * places.strip_words()) as u32],
                [corners as u32, if plane.is_column { !3 } else { !0 }, u32::from(plane.is_sloped), (number | (strip * places.strip) << 16) as u32],
            ]));
        }

        let most_corners = corners.iter().copied().max().unwrap_or(0);
        let Room { teams, extra, .. } = room;
        let memory = |name: &str, kind: &str, count: usize| if count == 0 { format!("{kind} {name}[1];\n") } else { format!("shared {kind} {name}[{}];\n", SHUFFLE_THREADS * count) };
        let (line, shift) = (SHUFFLE_THREADS * teams, 5 + teams.ilog2());
        let (keeps_bases, keeps_ways) = (extra == Extra::Bases, extra == Extra::Ways);
        let has_slopes = planes.iter().any(|plane| plane.is_sloped);
        let rows = places.strip;
        let edges = most_corners.next_multiple_of(4);
        let shared = memory("table", "uint", 64) + &memory("ways_of", "uint", if keeps_ways { 64 } else { 0 }) + &memory("bases", "uint", if keeps_bases { most_planes * places.columns } else { 0 })
            + &memory("edges", "uint", edges * teams) + &memory("slope_edges", "uint", if has_slopes { edges * teams } else { 0 });
        let noise = NOISE.replace("SLOPE_PART", &((4096.0 * SLOPE_GAIN / VALUE_GAIN) as i32).to_string()).replace("VALUE_SCALE", &float(VALUE_GAIN * 128.0)).replace("SLOPE_SCALE", &float(SLOPE_GAIN * 128.0))
            .replace("HAS_CORNERS", &(most_corners > 0).to_string()).replace("HAS_PLACES", &corners.contains(&0).to_string())
            .replace("COLUMN_WORDS", &places.column_words().to_string()).replace("PLANE_WORDS", &places.plane_words().to_string())
            .replace("COLUMNS", &places.columns.to_string()).replace("ROWS", &rows.to_string())
            .replace("step_size", &places.step.to_string()).replace("SHIFTu", &format!("{shift}u")).replace("WAYS_TABLE", if keeps_ways { "ways_of" } else { "table" }).replace("TEAMSu", &format!("{teams}u")).replace("LINEu", &format!("{line}u"));
        // Every row has its own variables, because an array could end up in slow memory.
        let noise = noise.replace("FIND_THEM", &(0..rows).map(|row| format!("Row row{row} = row_at({row}, clear, lowest, is_sloped);")).collect::<Vec<_>>().join("\n    "))
            .replace("ADD_THEM", &(0..rows).map(|row| format!("add_row(row{row}, base, has_corners, is_sloped);{}", if row % 4 == 3 { format!(" put_row(at + {}u, is_sloped);", row / 4) } else { String::new() })).collect::<Vec<_>>().join("\n        "));
        let find_bases = if keeps_bases { format!("    for (uint i = own_planes.x + team * {strips}u, many = team * {}u; i < own_planes.y && works; i += {strips}u * {teams}u, many += {}u) {{
        layer = vec4(uintBitsToFloat(names[{first_plane}u + i * 2u].xyz), 0.0);
        int clear = int(names[{first_plane}u + i * 2u + 1u].y);
        for (int column = 0; column < {}; column++, many++) {{
            float middle;
            int cell = cell_of_column(origin.x + column * {} & clear, middle);
            ivec2 west = above(cell), east = above(cell + 1);
            bases[own | many << 5] = uint(west.x | west.y << 8 | east.x << 16 | east.y << 24);
        }}
    }}
    barrier();
    if (works) find_directions(team);
    barrier();
", places.columns, places.columns * (teams - 1), places.columns, places.step) } else if keeps_ways { "    if (works) find_directions(team);\n    barrier();\n".to_string() } else { String::new() };
        let head = format!("{HEAD}{}", if keeps_bases { "#define KEEPS_BASES\n" } else if keeps_ways { "#define KEEPS_WAYS\n" } else { "" });
        let sloped = if has_slopes { "what.z == 1u" } else { "false" };
        let Self { chosen, count, seed, whole_code, .. } = self;
        let code = format!("{head}layout(local_size_x = {line}) in;
// Written four at a time, because every single write is a lot of work for the memory.
layout(std430, binding = 1) writeonly buffer Tables {{ uvec4 result[]; }};
layout(std140, binding = 0) uniform Names {{ uvec4 names[{names}]; }};
layout(location = 0) uniform uint count;
layout(location = 4) uniform ivec2 origin;
{chosen}// All threads work on the same place of their own table at the same time. The numbers of different threads are next to each
// other, because a card can only read numbers together that are.
{shared}// Which seed a thread works on, and its own place in what only its team uses.
uint own, mine;
{SEEDS}{POSITIONS}{RANDOM}{noise}{whole_functions}
void main() {{
    uint octave = gl_WorkGroupID.x;
    mine = gl_LocalInvocationID.x;
    own = mine & 31u;
    uint team = mine >> 5;
    uint seed = gl_WorkGroupID.y * {SHUFFLE_THREADS}u + own;
    bool works = seed < {count};
    if (works) {{
    uvec4 state = names[octave * 3u] ^ positions({seed});
    a_low = state.x; a_high = state.y; b_low = state.z; b_high = state.w;
    if (names[octave * 3u + 2u].x == 1u) {{ next(); next(); }}
    uvec2 low = next_two();
    uvec2 high = next_two();
    state = names[octave * 3u + 1u] ^ uvec4(low, high);
    a_low = state.x; a_high = state.y; b_low = state.z; b_high = state.w;
    }}
    vec3 offset;
    offset.x = next_offset();
    offset.y = next_offset();
    offset.z = next_offset();
    up = int(offset.y);
    float height = fract(offset.y), blend = height * height * height * (height * (height * 6.0 - 15.0) + 10.0);
    if (works && team == 0u) {{
    for (uint i = 0u; i < 64u; i++) table[own | i << 5] = i * 0x04040404u + 0x03020100u;
    for (uint i = 0u; i < 256u; i += 4u) {{
        uint at = own | i << 3;
        uint word = take(i, at, 0);
        word |= take(i + 1u, at, 8);
        word |= take(i + 2u, at, 16);
        word |= take(i + 3u, at, 24);
        table[at] = word;
    }}
    }}
    barrier();
    uvec4 own_planes = names[{octaves}u * 3u + octave];
    // Cells are found by rounding to the closest whole number, so everything moves by half of one.
    start = offset - 0.5;
    level = vec2(1.0 - blend, blend);
    rise = vec2(height, height - 1.0);
{whole_code}{find_bases}
    for (uint i = own_planes.x + team; i < own_planes.y && works; i += {teams}u) {{
        uvec4 one = names[{first_plane}u + i * 2u], what = names[{first_plane}u + i * 2u + 1u];
        layer = vec4(uintBitsToFloat(one.xyz), 0.0);
        first_row = int(what.w >> 16);
        write_plane(seed * {words}u + one.w, (what.w & 65535u) * {columns}u, int(what.x), ivec2(what.y), {sloped});
    }}
}}
", whole_code = if whole_code.is_empty() { String::new() } else { format!("    if (works && team == 0u) {{\n{whole_code}    }}\n") }, whole_functions = if whole_code.is_empty() { String::new() } else { format!("int byte_at(int index) {{ return entry(index); }}\n{WHOLE_TABLES}") }, names = names.len(), words = self.words, columns = places.columns);
        Some((code, names.concat()))
    }
}

/// What a program that sorts out seeds does besides that: the buffers that it reads and writes, how it finds the seed, and
/// what happens with it after that.
pub struct Sift<'a> {
    /// The code that knows how much a place is like the drawing, and how many numbers that reads.
    pub ground: &'a str,
    pub numbers: usize,
    pub places: Places,
    pub kernel: &'a Kernel,
    /// How many places of the lattice there are between two moves, and what every move gets anyway.
    pub stride: usize,
    pub certain: f32,
    pub buffers: &'a str,
    pub begin: &'a str,
    pub end: &'a str,
}

impl Sift<'_> {
    /// A program that looks at all places of a lattice, and tries the drawing at every second cell of the grid.
    pub fn write(&self) -> String {
        let Self { ground, numbers, places, kernel, stride, certain, buffers, begin, end } = self;
        let across = (RANGE + 1) as usize;
        let columns = places.columns;
        let sum = |group: usize| kernel.groups[group].iter().map(|([x, z], shares)| {
            format!("            + dot(rates[first + {}], vec4({}))\n", *z as usize * columns + *x as usize, shares.map(float).join(", "))
        }).collect::<String>();
        let moves = if kernel.groups.len() == 2 {
            // Every second one is like the black fields of a chess board, which is enough for a rough look: at places of the
            // lattice, or in the middle of four of them. All threads that work together do the same.
            let (even, odd) = (across.div_ceil(2), across / 2);
            format!("    int first;
    float score = 0.0;
    if (thread < {0}u) {{
        first = int(thread) / {even} * {columns} + int(thread) % {even};
        score = 0.0
{1};
    }} else if (thread < {2}u) {{
        first = int(thread - {0}u) / {odd} * {columns} + int(thread - {0}u) % {odd};
        score = 0.0
{3};
    }}
    atomicMax(best, uint(clamp(score, 0.0, 1.0) * 65535.0));
", even * even, sum(0), even * even + odd * odd, sum(1))
        } else {
            format!("    for (int move = int(thread); move < {0}; move += {THREADS}) {{
        int first = move / {across} * {row} + move % {across} * {stride};
        float score = {certain}
{1};
        scores[move] = uint(clamp(score, 0.0, 1.0) * 65535.0);
        atomicMax(best, scores[move]);
    }}
", across * across, sum(0), row = columns * stride, certain = float(*certain))
        };
        format!("{HEAD}layout(local_size_x = {THREADS}) in;
layout(std430, binding = 1) readonly buffer Tables {{ uint shuffled[]; }};
layout(std140, binding = 0) uniform Numbers {{ vec4 numbers[{numbers}]; }};
{buffers}layout(location = 2) uniform uint needed;
layout(location = 4) uniform ivec2 origin;
// What every place could add to the score, as the parts of a few basic curves.
shared vec4 rates[{cells}];
shared uint scores[{moves_memory}];
shared uint best;
uint start;
{READ}
{ground}
void main() {{
    uint thread = gl_LocalInvocationID.x;
{begin}    fetch(thread);
    barrier();
    for (int i = int(thread); i < {cells}; i += {THREADS}) {{
        lattice = ivec2(i % {columns}, i / {columns});
        rates[i] = rates_at(origin + lattice * {step});
    }}
    if (thread == 0u) best = 0u;
    barrier();
{moves}    barrier();
{end}}}
", moves_memory = if kernel.groups.len() == 2 { 1 } else { across * across }, cells = places.columns * places.rows, step = places.step)
    }
}
