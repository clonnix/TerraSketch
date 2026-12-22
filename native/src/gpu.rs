//! Writes the first look at a seed as programs for the graphics card, out of the same formulas.

use crate::program::{Id, Program, SplineValue, Spot, Step};
use crate::random::Name;
use crate::search::{RANGE, Sketch};
use crate::terrain::Generator;
use std::fmt::Write;

/// Numbers per octave: the shuffled table with four in one, the first two lookups for height 0 with two pairs in one, and
/// the offset.
pub const OCTAVE_SIZE: usize = 196;
/// Every graphics card offers this much fast memory for a group of threads.
const FAST_MEMORY: usize = 32 * 1024;
/// Drawings with about as many cells share a program, because compiling one takes a while.
const CELL_STEPS: usize = 512;
const THREADS: usize = 64;
/// How many of the next probes can fill up the threads that have nothing to do for the current one.
const AHEAD: usize = 12;

/// The two programs: one shuffles all octaves of all seeds, the other looks at the seeds.
pub struct Shaders {
    pub shuffle: String,
    pub look: String,
    pub octaves: usize,
    /// What both programs read, four numbers at a time. Written into the programs, some drivers would copy all of them
    /// for every thread.
    pub names: Vec<u32>,
    pub numbers: Vec<f32>,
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
float perlin(int octave, vec3 place) {
    place += offset(octave);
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
float bend(float at, float from, float to, float a, float b, float slope_a, float slope_b) {
    float width = to - from;
    float t = (at - from) / width;
    return mix(a, b, t) + t * (1.0 - t) * mix(slope_a * width - (b - a), (b - a) - slope_b * width, t);
}
// The same at height 0, which needs less because of the prepared pairs.
float flat_perlin(int octave, vec2 place) {
    vec3 start = offset(octave);
    place += start.xz;
    vec2 cell = floor(place);
    vec2 at = place - cell;
    float height = fract(start.y);
    ivec2 c = ivec2(cell);
    int low = pairs(octave, c.x & 255), high = pairs(octave, c.x + 1 & 255);
    int c00 = (low & 255) + c.y, c01 = (low >> 8) + c.y, c10 = (high & 255) + c.y, c11 = (high >> 8) + c.y;
    vec3 s = vec3(at.x, height, at.y);
    s = s * s * s * (s * (s * 6.0 - 15.0) + 10.0);
    vec4 below = vec4(slope(entry(octave, c00), at.x, height, at.y), slope(entry(octave, c10), at.x - 1.0, height, at.y),
        slope(entry(octave, c00 + 1), at.x, height, at.y - 1.0), slope(entry(octave, c10 + 1), at.x - 1.0, height, at.y - 1.0));
    vec4 above = vec4(slope(entry(octave, c01), at.x, height - 1.0, at.y), slope(entry(octave, c11), at.x - 1.0, height - 1.0, at.y),
        slope(entry(octave, c01 + 1), at.x, height - 1.0, at.y - 1.0), slope(entry(octave, c11 + 1), at.x - 1.0, height - 1.0, at.y - 1.0));
    vec4 all = mix(below, above, s.y);
    return mix(mix(all.x, all.y, s.x), mix(all.z, all.w, s.x), s.z);
}
// The octaves of a noise: the frequency and the weight of each, and where its table is.
float noise(int first, int count, vec3 p) {
    float sum = 0.0;
    for (int i = first; i < first + count; i++) {
        vec3 layer = numbers[i].xyz;
        sum += layer.y * perlin(int(layer.z), p * layer.x);
    }
    return sum;
}
float flat_noise(int first, int end, vec2 p) {
    float sum = 0.0;
    for (int i = first; i < end; i++) {
        vec3 layer = numbers[i].xyz;
        sum += layer.y * flat_perlin(int(layer.z), p * layer.x);
    }
    return sum;
}
float rarity(float value, bool wide) {
    return wide ? (value < -0.75 ? 0.5 : value < -0.5 ? 0.75 : value < 0.5 ? 1.0 : value < 0.75 ? 2.0 : 3.0)
        : (value < -0.5 ? 0.75 : value < 0.0 ? 1.0 : value < 0.5 ? 1.5 : 2.0);
}
";

/// A number that the shader language reads as one with a fraction.
fn float(value: f32) -> String {
    if value.is_finite() { format!("{value:?}") } else if value > 0.0 { "1e30".into() } else { "-1e30".into() }
}

pub fn write(generator: &Generator, sketch: &Sketch) -> Result<Shaders, String> {
    let program = &generator.glimpse;

    if !generator.can_estimate() {
        return Err("there are no estimates".into());
    }

    let (shuffle, names) = shuffle(program);
    let (look, numbers) = look(generator, (sketch.columns * sketch.rows) as usize)?;
    Ok(Shaders { shuffle, look, octaves: program.octaves, names, numbers })
}

fn shuffle(program: &Program) -> (String, Vec<u32>) {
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
    let code = format!("#version 430 core
layout(local_size_x = {THREADS}) in;
layout(std430, binding = 0) readonly buffer Seeds {{ uvec4 seeds[]; }};
layout(std430, binding = 1) writeonly buffer Tables {{ uint result[]; }};
layout(std140, binding = 0) uniform Names {{ uvec4 names[{}]; }};
layout(location = 0) uniform uint count;
shared uint table[{THREADS} * 64];
{RANDOM}
void main() {{
    uint work = gl_WorkGroupID.x * {THREADS}u + gl_LocalInvocationID.x;
    uint seed = work / {octaves}u;
    uint octave = work % {octaves}u;
    if (seed >= count) return;
    state = names[octave * 3u] ^ seeds[seed];
    if (names[octave * 3u + 2u].x == 1u) {{ next(); next(); }}
    uvec2 low = next();
    uvec2 high = next();
    state = names[octave * 3u + 1u] ^ uvec4(low, high);
    uint start = work * {OCTAVE_SIZE}u;
    vec3 offset = vec3(next_offset(), 0.0, 0.0);
    offset.y = next_offset();
    offset.z = next_offset();
    for (uint i = 0u; i < 3u; i++) result[start + 192u + i] = floatBitsToUint(offset[i]);
    uint own = gl_LocalInvocationID.x * 64u;
    for (uint i = 0u; i < 64u; i++) table[own + i] = i * 0x04040404u + 0x03020100u;
    for (uint i = 0u; i < 256u; i++) {{
        uint other = i + next_below(256u - i);
        uint first = own + (i >> 2), second = own + (other >> 2);
        uint a = table[first] >> ((i & 3u) << 3) & 255u;
        uint b = table[second] >> ((other & 3u) << 3) & 255u;
        table[first] ^= (a ^ b) << ((i & 3u) << 3);
        table[second] ^= (a ^ b) << ((other & 3u) << 3);
    }}
    for (uint i = 0u; i < 64u; i++) result[start + i] = table[own + i];
    // Most noise is read at height 0 only, where the first two of three lookups are always the same ones.
    uint height = uint(offset.y);
    for (uint i = 0u; i < 256u; i += 2u) {{
        uint pairs = 0u;
        for (uint side = 0u; side < 4u; side++) {{
            uint cell = i + (side >> 1);
            uint below = (table[own + (cell >> 2)] >> ((cell & 3u) << 3) & 255u) + height + (side & 1u) & 255u;
            pairs |= (table[own + (below >> 2)] >> ((below & 3u) << 3) & 255u) << (side << 3);
        }}
        result[start + 64u + (i >> 1)] = pairs;
    }}
}}
", names.len());
    (code, names.concat())
}

/// Everything that estimates need, as code.
struct Writer<'a> {
    program: &'a Program,
    sea_level: i32,
    /// The noises that only depend on the place. One loop reads all of them, because every copy of the code for noise
    /// takes a driver seconds to compile, and a card has to fetch it over and over. Those at the corners of columns come first.
    plain: Vec<Plain>,
}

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
            numbers.push([(f64::from(frequency) * scale) as f32, weight, (start + i) as f32, 0.0]);
            numbers.push([(f64::from(stretched) * scale) as f32, weight, (start + half + i) as f32, 0.0]);
        }

        let count = numbers.len() - first;
        if count == 0 {
            "0.0".into()
        } else if flat {
            format!("flat_noise({first}, {}, {place})", numbers.len())
        } else {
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

        for wanted in [Spot::Column, Spot::Here] {
            for (id, node) in program.nodes.iter().enumerate().filter(|(id, _)| needed[*id]) {
                let Step::Noise { noise, scale_xz, scale_y: 0.0, shift: [x, None, z], spot, mask } = node.step else { continue };
                let (Some(x), Some(z)) = (known(x), known(z)) else { continue };

                if spot == wanted && scale_xz != 0.0 {
                    let first = numbers.len();
                    // The frequencies have the scale in them, so what is added to the place must not.
                    self.noise(noise, mask, scale_xz, true, "", numbers);
                    self.plain.push(Plain { id, spot, what: [first as f32, numbers.len() as f32, (x / scale_xz) as f32, (z / scale_xz) as f32] });
                }
            }
        }
    }

    fn place(&self, spot: Spot) -> &'static str {
        if spot == Spot::Column { "column" } else { "here" }
    }

    /// Has every spline within this one only once, because the compiler copies them to wherever they are used.
    fn spline(&self, index: usize, numbers: &mut Vec<[f32; 4]>) -> String {
        let spline = &self.program.splines[index];
        let (first, last) = (numbers.len(), spline.locations.len() - 1);
        let mut code = format!("float spline_{index}() {{
    float at = v{};
    int i = -1;
    while (i < {last} && numbers[{first} + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, {last});
    vec4 from = numbers[{first} + low], to = numbers[{first} + high];\n", spline.coordinate);

        for (k, &value) in spline.values.iter().enumerate() {
            let mut constant = 0.0;

            match value {
                SplineValue::Constant(value) => constant = value,
                SplineValue::Spline(inner) => {
                    let _ = writeln!(code, "    if (low == {k} || high == {k}) {{ float value = spline_{inner}(); if (low == {k}) from.z = value; if (high == {k}) to.z = value; }}");
                }
            }

            numbers.push([spline.locations[k], spline.slopes[k], constant, 0.0]);
        }

        code += "    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);\n}\n";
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
        })
    }
}

fn look(generator: &Generator, cells: usize) -> Result<(String, Vec<f32>), String> {
    let program = &generator.glimpse;
    let mut writer = Writer { program, sea_level: generator.sea_level, plain: Vec::new() };
    let mut code = String::new();
    let mut numbers = Vec::new();
    let needed = program.needed(generator.depth);

    // Splines read their coordinates from here.
    let _ = writeln!(code, "vec3 here, column;\nfloat {};", (0..program.nodes.len()).map(|id| format!("v{id}")).collect::<Vec<_>>().join(", "));

    for index in 0..program.splines.len() {
        code += &writer.spline(index, &mut numbers);
    }

    writer.collect(&needed, &mut numbers);
    let _ = writeln!(code, "float depth(ivec2 place) {{\n    here = vec3(place.x, {}, place.y);\n    column = vec3(place.x & ~3, 0, place.y & ~3);", generator.sea_level);
    let first_plain = numbers.len();
    numbers.extend(writer.plain.iter().map(|plain| plain.what));

    if !writer.plain.is_empty() {
        let columns = writer.plain.iter().filter(|plain| plain.spot == Spot::Column).count();
        let _ = writeln!(code, "    float sums[{0}];
    for (int n = 0; n < {0}; n++) {{
        vec4 what = numbers[{first_plain} + n];
        sums[n] = flat_noise(int(what.x), int(what.y), (n < {columns} ? column : here).xz + what.zw);
    }}", writer.plain.len());
    }

    for (id, node) in program.nodes.iter().enumerate().filter(|(id, _)| needed[*id]) {
        let value = match writer.plain.iter().position(|plain| plain.id == id) {
            Some(place) => format!("sums[{place}]"),
            None => writer.step(&node.step, &mut numbers)?,
        };
        let _ = writeln!(code, "    v{id} = {value};");
    }

    let _ = writeln!(code, "    return v{};\n}}", generator.depth);
    let octaves = program.octaves;
    let steps = generator.steps.len();
    let first_step = numbers.len();
    numbers.extend(generator.steps.iter().map(|step| [step.0, step.1, 0.0, 0.0]));
    let across = RANGE + 1;
    let moves = across * across;
    let cells = cells.div_ceil(CELL_STEPS) * CELL_STEPS;
    // A probe asks for three cells for every move, and the others only fill up the last turn.
    let queue = (moves as usize * 3).div_ceil(THREADS) * THREADS;
    let used = moves as usize * 16 + 16 + queue * 4 + cells * 2;

    if used > FAST_MEMORY {
        return Err("the drawing is so large that only the processor can search".into());
    }

    // Where the shuffled tables are read from while looking. Terrain with many octaves reads them from slower memory.
    let (memory, load) = if octaves * (256 + 512 + 16) + used <= FAST_MEMORY {
        (format!("shared uint tables[{octaves} * 192];
shared vec3 offsets[{octaves}];
uint four(int octave, int index) {{ return tables[octave * 192 + index]; }}
vec3 offset(int octave) {{ return offsets[octave]; }}
"), format!("    for (uint i = thread; i < {octaves}u * 192u; i += {THREADS}u) tables[i] = shuffled[start + i / 192u * {OCTAVE_SIZE}u + i % 192u];
    for (uint i = thread; i < {octaves}u; i += {THREADS}u) {{
        uint at = start + i * {OCTAVE_SIZE}u + 192u;
        offsets[i] = vec3(uintBitsToFloat(shuffled[at]), uintBitsToFloat(shuffled[at + 1u]), uintBitsToFloat(shuffled[at + 2u]));
    }}
"))
    } else {
        (format!("uint four(int octave, int index) {{ return shuffled[start + uint(octave * {OCTAVE_SIZE} + index)]; }}
vec3 offset(int octave) {{
    uint at = start + uint(octave * {OCTAVE_SIZE} + 192);
    return vec3(uintBitsToFloat(shuffled[at]), uintBitsToFloat(shuffled[at + 1u]), uintBitsToFloat(shuffled[at + 2u]));
}}
"), String::new())
    };
    let look = format!("#version 430 core
layout(local_size_x = {THREADS}) in;
struct Probe {{ ivec4 what; ivec4 cells; ivec4 weight_depth; }};
layout(std430, binding = 1) readonly buffer Tables {{ uint shuffled[]; }};
layout(std430, binding = 2) readonly buffer Probes {{ Probe probes[]; }};
layout(std430, binding = 3) buffer Results {{ uint found; uint passed; uint space[2]; uvec4 results[]; }};
layout(location = 0) uniform uint count;
layout(location = 1) uniform int probe_count;
layout(location = 2) uniform int step_size;
layout(location = 3) uniform float needed;
layout(location = 4) uniform bool lenient;
layout(location = 5) uniform uint most_results;
layout(std140, binding = 0) uniform Numbers {{ vec4 numbers[{}]; }};
layout(location = 6) uniform ivec2 origin;
layout(location = 7) uniform int columns;
// The coarse probes come first, and only seeds with more than this go on to the others.
layout(location = 8) uniform float coarse_needed;
// The ground at the cells of the grid, two in one number. The highest bit of each half says that it is known, or that it
// is in the queue.
shared uint heights[{}];
shared uint queue[{queue}];
shared uint queued;
shared int moves[2][{moves}];
shared float scores[2][{moves}];
shared uint left;
shared uint best;
const int SEA = {};
uint start;
{memory}int entry(int octave, int index) {{
    index &= 255;
    return int(four(octave, index >> 2) >> ((index & 3) << 3) & 255u);
}}
int pairs(int octave, int index) {{ return int(four(octave, 64 + (index >> 1)) >> ((index & 1) << 4) & 65535u); }}
{NOISE}
{code}
int estimate(ivec2 place) {{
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
int ground(int cell) {{ return int(heights[cell >> 1] >> ((cell & 1) << 4) & 32767u) - 8192; }}
int sides_of(Probe probe) {{ return probe.what.x == 5 ? 0 : probe.cells.w == 0 && (probe.what.x == 3 || probe.what.x == 4) ? 3 : 1; }}
int cell_of(int number) {{ return (number / {across} * 2 - {RANGE}) * columns + number % {across} * 2 - {RANGE}; }}
// Puts the cells that a probe needs and nobody knows in the queue, until it is full.
void ask(Probe probe, int now, uint thread, uint alive, uint full) {{
    int sides = sides_of(probe);
    for (uint i = thread; i < alive; i += {THREADS}u) {{
        int move = cell_of(moves[now][i]);
        for (int side = 0; side < sides; side++) {{
            int cell = move + probe.cells[side];
            uint bit = 32768u << ((cell & 1) << 4);
            if ((heights[cell >> 1] & bit) != 0u || (atomicOr(heights[cell >> 1], bit) & bit) != 0u) continue;
            uint slot = atomicAdd(queued, 1u);
            if (slot < full) queue[slot] = uint(cell); else atomicAnd(heights[cell >> 1], ~bit);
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
    uint seed = gl_WorkGroupID.x;
    if (seed >= count) return;
    start = seed * {octaves}u * {OCTAVE_SIZE}u;
{load}    for (int i = int(thread); i < {moves}; i += {THREADS}) {{ moves[0][i] = i; scores[0][i] = 0.0; }}
    for (uint i = thread; i < {}u; i += {THREADS}u) heights[i] = 0u;
    uint alive = {moves}u;
    float possible = 1.0;
    if (thread == 0u) {{ left = 0u; best = 0u; queued = 0u; }}
    barrier();
    int now = 0;
    // The heights for all probes before this one are known, for every move that is left.
    int ready = 0;
    bool coarse = probes[0].weight_depth.z == 1;
    for (int p = 0; p < probe_count; p++) {{
        Probe probe = probes[p];
        if (coarse && probe.weight_depth.z == 0) {{
            // Starts again with all moves, and what the coarse probes asked for is still known.
            coarse = false;
            for (int i = int(thread); i < {moves}; i += {THREADS}) {{ moves[now][i] = i; scores[now][i] = 0.0; }}
            alive = {moves}u;
            possible = 1.0;
            ready = p;
            if (thread == 0u) atomicAdd(passed, 1u);
            barrier();
        }}
        if (p >= ready) {{
            // Calculating a height is nearly all of the work, and takes the same time for one thread as for all of them.
            // So the missing ones are collected first, and what the next probes need fills up the last turn.
            ready = p + 1;
            ask(probe, now, thread, alive, {queue}u);
            barrier();
            uint asked = queued;
            barrier();
            if (asked > 0u) {{
                uint full = (asked + {THREADS}u - 1u) / {THREADS}u * {THREADS}u;
                for (int more = 0; more < {AHEAD} && ready < probe_count && asked < full && (probes[ready].weight_depth.z == 1) == coarse; more++) {{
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
        for (uint i = thread; i < alive; i += {THREADS}u) {{
            int number = moves[now][i];
            float score = scores[now][i];
            if (kind == 5) {{
                score += weight;
            }} else {{
                int move = cell_of(number);
                int height = ground(move + probe.cells.x), sides = -100000;
                if (probe.what.w != 0 && !lenient && !fits(kind, height, probe.what.y, probe.what.z)) continue;
                if (sides_of(probe) == 3) sides = max(ground(move + probe.cells.y), ground(move + probe.cells.z));
                score += weight * rate(kind, height, sides, probe.what.y, probe.what.z, intBitsToFloat(probe.weight_depth.y));
            }}
            if (score + possible > (coarse ? coarse_needed : needed)) {{
                uint slot = atomicAdd(left, 1u);
                moves[1 - now][slot] = number;
                scores[1 - now][slot] = score;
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
    for (uint i = thread; i < alive; i += {THREADS}u) atomicMax(best, uint(clamp(scores[now][i], 0.0, 1.0) * 1048575.0) << 8 | uint(moves[now][i]));
    barrier();
    if (thread == 0u) {{
        uint slot = atomicAdd(found, 1u);
        if (slot < most_results) results[slot] = uvec4(seed, best & 255u, best >> 8, 0u);
    }}
}}
", numbers.len(), cells / 2, generator.sea_level, cells / 2);
    Ok((look, numbers.concat()))
}
