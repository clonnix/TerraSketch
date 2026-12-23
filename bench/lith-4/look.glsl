#version 430 core
layout(local_size_x = 128) in;
struct Probe { ivec4 what; ivec4 cells; ivec4 weight_depth; };
layout(std430, binding = 1) readonly buffer Tables { uint shuffled[]; };
layout(std430, binding = 2) readonly buffer Probes { Probe probes[]; };
layout(std430, binding = 3) buffer Results { uint found; uint passed; uint space[2]; uvec4 results[]; };
layout(location = 0) uniform uint count;
layout(std430, binding = 0) readonly buffer Seeds { uvec4 seeds[]; };
uvec2 world;
void find_world(uint seed) { uvec4 two = seeds[count + (seed >> 1)]; world = (seed & 1u) == 0u ? two.xy : two.zw; }
layout(location = 1) uniform int probe_count;
layout(location = 2) uniform int step_size;
layout(location = 3) uniform float needed;
layout(location = 4) uniform bool lenient;
layout(location = 5) uniform uint most_results;
layout(std140, binding = 0) uniform Numbers { vec4 numbers[578]; };
layout(location = 6) uniform ivec2 origin;
layout(location = 7) uniform int columns;
// The coarse probes come first, and only seeds with more than this go on to the others.
layout(location = 8) uniform float coarse_needed;
// Which seeds are left if there was a sieve, with the score that they had there.
layout(std430, binding = 5) readonly buffer Chosen { uint kept; uint shuffles[3]; uint looks[3]; uint padding; uint counts[1024]; uint chosen[]; };
layout(location = 10) uniform uint most_chosen;
uint seed_count() { return most_chosen == 0u ? count : min(kept, most_chosen); }
uint seed_at(uint slot) { return most_chosen == 0u ? slot : chosen[slot * 3u] & 65535u; }
uint score_at(uint slot) { return most_chosen == 0u ? 0u : chosen[slot * 3u] >> 16; }
// The moves of the sieve that are worth a look, one bit for each.
uvec2 close_at(uint slot) { return most_chosen == 0u ? uvec2(~0u) : uvec2(chosen[slot * 3u + 1u], chosen[slot * 3u + 2u]); }
// The ground at the cells of the grid, two in one number. The highest bit of each half says that it is known, or that it
// is in the queue.
shared uint heights[1024];
shared uint queue[768];
shared uint queued;
shared int moves[2][225];
shared float scores[2][225];
shared uint left;
shared uint best;
const int SEA = 63;
uint start;
// Whole tables stay where they are. A copy in the fast memory would leave less of it for other seeds.
uint four(int octave, int index) { return shuffled[start + 2048u + uint(octave * 196 + index)]; }
// Where each of them starts is needed every time, and is only a few numbers.
shared vec4 offsets[42];
shared uint near_words[2048];
uint window(int at) { return near_words[at]; }
void fetch(uint thread) {
    for (uint i = thread; i < 2048u; i += 128u) near_words[i] = shuffled[start + i];
    for (uint i = thread; i < 42u; i += 128u) {
        uint at = start + 2048u + i * 196u + 192u;
        offsets[i] = uintBitsToFloat(uvec4(shuffled[at], shuffled[at + 1u], shuffled[at + 2u], shuffled[at + 3u]));
    }
}
vec4 offset(int octave) { return offsets[octave]; }
int ends(int octave, int index) {
    index &= 255;
    return int(four(octave, index >> 2) >> ((index & 3) << 3) & 255u);
}
int pairs(int octave, int index) { return int(four(octave, 64 + (index >> 1)) >> ((index & 1) << 4) & 65535u); }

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
vec3 way(int hash) { return vec3(bitfieldExtract(ivec3(822140381, -572718859, -990513920), (hash & 15) << 1, 2)); }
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

// Which cell of the lattice this is, for layers that have one number for each of those.
int lattice;
struct Window { vec2 at; vec3 corner, east, south, both; };
Window window_of(int code, vec2 place) {
    int first = code >> 6, cells = code & 63;
    place += uintBitsToFloat(uvec2(window(first), window(first + 1)));
    vec2 cell = floor(place);
    if (cells != 0) cell = clamp(cell, 0.0, float(cells - 1));
    ivec2 c = ivec2(cell);
    int all = int(window(first + 4 + (cells == 0 ? lattice : c.y * cells + c.x)));
    vec2 height = uintBitsToFloat(uvec2(window(first + 2), window(first + 3)));
    vec3 under = vec3(1.0, height.x, 1.0) * (1.0 - height.y), over = vec3(1.0, height.x - 1.0, 1.0) * height.y;
    return Window(place - cell, way(all) * under + way(all >> 4) * over, way(all >> 8) * under + way(all >> 12) * over,
        way(all >> 16) * under + way(all >> 20) * over, way(all >> 24) * under + way(all >> 28) * over);
}
vec4 ends_of(Window w) {
    return vec4(dot(w.corner.xz, w.at) + w.corner.y, dot(w.east.xz, w.at - vec2(1.0, 0.0)) + w.east.y,
        dot(w.south.xz, w.at - vec2(0.0, 1.0)) + w.south.y, dot(w.both.xz, w.at - 1.0) + w.both.y);
}
float window_perlin(int code, vec2 place) {
    Window w = window_of(code, place);
    vec2 s = w.at * w.at * w.at * (w.at * (w.at * 6.0 - 15.0) + 10.0);
    vec4 all = ends_of(w);
    return mix(mix(all.x, all.y, s.x), mix(all.z, all.w, s.x), s.y);
}
vec3 sloped_window(int code, vec2 place) {
    Window w = window_of(code, place);
    vec2 s = w.at * w.at * w.at * (w.at * (w.at * 6.0 - 15.0) + 10.0);
    vec2 change = 30.0 * w.at * w.at * (w.at * (w.at - 2.0) + 1.0);
    vec4 all = ends_of(w);
    float near = mix(all.x, all.y, s.x), far = mix(all.z, all.w, s.x);
    vec2 slopes = mix(mix(w.corner.xz, w.east.xz, s.x), mix(w.south.xz, w.both.xz, s.x), s.y);
    return vec3(mix(near, far, s.y), slopes + change * vec2(mix(all.y - all.x, all.w - all.z, s.y), far - near));
}
// The octaves of a noise: the frequency and the weight of each, and where its table is.
float flat_noise(int first, int end, vec2 p) {
    float sum = 0.0;
    for (int i = first; i < end; i++) {
        vec4 layer = numbers[i];
        sum += layer.y * (layer.w >= 0.0 ? window_perlin(int(layer.w), p * layer.x) : flat_perlin(int(layer.z), p * layer.x));
    }
    return sum;
}
vec3 sloped_noise(int first, int end, vec2 p) {
    vec3 sum = vec3(0.0);
    for (int i = first; i < end; i++) {
        vec4 layer = numbers[i];
        sum += layer.y * vec3(1.0, layer.xx) * (layer.w >= 0.0 ? sloped_window(int(layer.w), p * layer.x) : sloped_perlin(int(layer.z), p * layer.x));
    }
    return sum;
}
float rarity(float value, bool wide) {
    return wide ? (value < -0.75 ? 0.5 : value < -0.5 ? 0.75 : value < 0.5 ? 1.0 : value < 0.75 ? 2.0 : 3.0)
        : (value < -0.5 ? 0.75 : value < 0.0 ? 1.0 : value < 0.5 ? 1.5 : 2.0);
}


int fast_hash(int seed, ivec3 corner) { return (seed ^ corner.x ^ corner.y ^ corner.z) * 668265261; }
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
    ivec3 low = ivec3(cell) * ivec3(501125321, 1136930381, 1720413743), high = low + ivec3(501125321, 1136930381, 1720413743);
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
    ivec3 low = ivec3(cell) * ivec3(501125321, 1136930381, 1720413743);
    bvec3 is_far = greaterThanEqual(at, vec3(0.5));
    ivec3 far = -ivec3(is_far);
    vec3 near = at + vec3(far), side = mix(vec3(1.0), vec3(-1.0), is_far);
    float a0 = 0.75 - dot(near, near), a1 = 0.75 - dot(halfway, halfway);
    vec3 flip = 2.0 * side * halfway, other = -flip - 1.0;
    ivec3 one = low + (far & ivec3(501125321, 1136930381, 1720413743)), one_far = low + (~far & ivec3(501125321, 1136930381, 1720413743)), two = low + ivec3(501125321, 1136930381, 1720413743), two_far = low + (far & ivec3(501125321, 1136930381, 1720413743) * 2);
    int second = seed + 1293373;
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
float fast_0_0(vec3 place) {
    int seed = int(world.x) + 356849252;
    place *= 0.0035;
    place = dot(place, vec3(2.0 / 3.0)) - place;
    float sum = 0.0, weight = 0.4195757;
    for (int i = 0; i < 0; i++) {
        if ((0u >> i & 1u) != 0u) { float noise = fast_simplex(seed, place); sum += (1.0 - 2.0 * abs(noise)) * weight; }
        seed++;
        place *= 1.75;
        weight *= 0.6;
    }
    return sum;
}
float fast_1_63(vec3 place) {
    int seed = int(world.x) + 64209406;
    place *= 0.0014;
    place = dot(place, vec3(2.0 / 3.0)) - place;
    float sum = 0.0, weight = 0.27105558;
    for (int i = 0; i < 6; i++) {
        if ((63u >> i & 1u) != 0u) { float noise = fast_simplex(seed, place); sum += (1.0 - 2.0 * abs(noise)) * weight; }
        seed++;
        place *= 1.2;
        weight *= 0.8;
    }
    return sum;
}
float fast_2_0(vec3 place) {
    int seed = int(world.x) + 45678930;
    place *= 0.0014;
    place = dot(place, vec3(2.0 / 3.0)) - place;
    float sum = 0.0, weight = 0.27105558;
    for (int i = 0; i < 0; i++) {
        if ((0u >> i & 1u) != 0u) { float noise = fast_simplex(seed, place); sum += (1.0 - 2.0 * abs(noise)) * weight; }
        seed++;
        place *= 1.2;
        weight *= 0.8;
    }
    return sum;
}
float fast_3_3(vec3 place) {
    int seed = int(world.x) + 2663424;
    place *= 0.00325;
    place = dot(place, vec3(2.0 / 3.0)) - place;
    float sum = 0.0, weight = 0.4040721;
    for (int i = 0; i < 2; i++) {
        if ((3u >> i & 1u) != 0u) { float noise = fast_simplex(seed, place); sum += (1.0 - 2.0 * abs(noise)) * weight; }
        seed++;
        place *= 1.6;
        weight *= 0.6;
    }
    return sum;
}
float fast_4_1(vec3 place) {
    int seed = int(world.x) + 7264782;
    place *= 0.00325;
    place = dot(place, vec3(2.0 / 3.0)) - place;
    float sum = 0.0, weight = 0.4040721;
    for (int i = 0; i < 1; i++) {
        if ((1u >> i & 1u) != 0u) { float noise = fast_simplex(seed, place); sum += (1.0 - 2.0 * abs(noise)) * weight; }
        seed++;
        place *= 1.6;
        weight *= 0.6;
    }
    return sum;
}
float fast_5_0(vec3 place) {
    int seed = int(world.x) + 64209406;
    place *= 0.0005;
    place = dot(place, vec3(2.0 / 3.0)) - place;
    float sum = 0.0, weight = 0.503937;
    for (int i = 0; i < 0; i++) {
        if ((0u >> i & 1u) != 0u) { float noise = fast_simplex(seed, place); sum += (1.0 - 2.0 * abs(noise)) * weight; }
        seed++;
        place *= 1.8;
        weight *= 0.5;
    }
    return sum;
}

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
    umulExtended(java_state.x, 3740067437u, high, low);
    java_state = plus(uvec2(low, high + java_state.x * 5u + java_state.y * 3740067437u), uvec2(11u, 0u));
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
        uvec2 seed = plus(plus(plus(times(at.x, uvec2(2570712328u, 79u)), times(at.y, uvec2(4048968661u, 30u))), world), salt);
        java_state = uvec2(seed.x ^ 3740067437u, (seed.y ^ 5u) & 65535u);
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
bool is_within(float value, float low, float high) { return value >= low && value <= high; }
float p83_v2, p83_v3, p83_v4, p83_v18, p83_v19, p83_v20, p83_v21, p83_v22, p83_v23, p83_v24, p83_v25, p83_v26, p83_v27, p83_v28, p83_v31, p83_v32, p83_v33, p83_v34, p83_v35, p83_v36, p83_v37, p83_v38, p83_v39, p83_v40, p83_v41, p83_v42, p83_v43, p83_v44, p83_v45, p83_v46, p83_v47, p83_v48, p83_v49, p83_v50, p83_v51, p83_v52, p83_v53, p83_v76, p83_v78, p83_v79, p83_v80, p83_v81, p83_v82, p83_v83;
float p83_spline_4() {
    float at = p83_v21, from = -1.0;
    int i = 0;
    if (at >= -1.0) { i = 1; from = -1.0; }
    if (at >= 1.999999) { i = 2; from = 1.999999; }
    vec4 parts = numbers[0 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float p83_spline_5() {
    float at = p83_v27, from = -1.55;
    int i = 0;
    if (at >= -1.55) { i = 1; from = -1.55; }
    if (at >= 0.0) { i = 2; from = 0.0; }
    if (at >= 1.25) { i = 3; from = 1.25; }
    if (at >= 2.5) { i = 4; from = 2.5; }
    if (at >= 4.5) { i = 5; from = 4.5; }
    vec4 parts = numbers[3 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float p83_spline_7() {
    float at = p83_v34, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    if (at >= 1.0) { i = 2; from = 1.0; }
    vec4 parts = numbers[9 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float p83_spline_8() {
    float at = p83_v37, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    if (at >= 0.2) { i = 2; from = 0.2; }
    if (at >= 0.201) { i = 3; from = 0.201; }
    if (at >= 0.35) { i = 4; from = 0.35; }
    if (at >= 1.1) { i = 5; from = 1.1; }
    if (at >= 10.0) { i = 6; from = 10.0; }
    vec4 parts = numbers[12 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float p83_spline_9() {
    float at = p83_v50, from = -0.1;
    int i = 0;
    if (at >= -0.1) { i = 1; from = -0.1; }
    if (at >= -0.07) { i = 2; from = -0.07; }
    if (at >= 0.05) { i = 3; from = 0.05; }
    if (at >= 0.3) { i = 4; from = 0.3; }
    if (at >= 1.0) { i = 5; from = 1.0; }
    vec4 parts = numbers[19 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float p83_spline_10() {
    float at = p83_v52, from = -1.0;
    int i = 0;
    if (at >= -1.0) { i = 1; from = -1.0; }
    if (at >= 1.0) { i = 2; from = 1.0; }
    vec4 parts = numbers[25 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float at_83(vec3 here) {
    vec3 column = vec3(floor(here.x * 0.25) * 4.0, 0.0, floor(here.z * 0.25) * 4.0);
    float sums[9];
    for (int n = 0; n < 9; n++) {
        vec4 what = numbers[66 + n];
        sums[n] = flat_noise(int(what.x), int(what.y), (n < 9 ? column : here).xz + what.zw);
    }
    p83_v2 = sums[0];
    p83_v3 = abs(p83_v2);
    p83_v4 = p83_v3 * 1.5 + 0.0;
    p83_v18 = sums[1];
    p83_v19 = p83_v18 * 0.9 + 0.0;
    p83_v20 = abs(p83_v19);
    p83_v21 = p83_v20 * 3.0 + -0.3;
    p83_v22 = p83_spline_4();
    p83_v23 = sums[2];
    p83_v24 = abs(p83_v23);
    p83_v25 = p83_v24 * 0.45 + -0.65250003;
    p83_v26 = p83_v22 + p83_v25;
    p83_v27 = p83_v26 * 3.3 + 0.1;
    p83_v28 = p83_spline_5();
    p83_v31 = sums[3];
    p83_v32 = sums[4];
    p83_v33 = p83_v32 * 0.75 + 0.0;
    p83_v34 = abs(p83_v33);
    p83_v35 = p83_spline_7();
    p83_v36 = p83_v31 * p83_v35;
    p83_v37 = p83_v36 * 1.0 + -0.01;
    p83_v38 = p83_spline_8();
    p83_v39 = sums[5];
    p83_v40 = abs(p83_v39);
    p83_v41 = sums[6];
    p83_v42 = abs(p83_v41);
    p83_v43 = min(p83_v40, p83_v42);
    p83_v44 = p83_v43 * 0.7 + 0.0;
    p83_v45 = sums[7];
    p83_v46 = abs(p83_v45);
    p83_v47 = p83_v46 * -0.2 + 0.0;
    p83_v48 = p83_v44 + p83_v47;
    p83_v49 = p83_v48 * 1.0 + -0.1;
    p83_v50 = p83_v38 + p83_v49;
    p83_v51 = p83_spline_9();
    p83_v52 = p83_v51 * 1.75 + -0.75;
    p83_v53 = p83_spline_10();
    p83_v76 = 1.0;
    p83_v78 = sums[8];
    p83_v79 = 0.0;
    p83_v80 = p83_v78 >= 0.1 && p83_v78 < 1000.0 ? p83_v76 : p83_v79;
    p83_v81 = p83_v53 >= -0.35 && p83_v53 < 1000.0 ? p83_v80 : p83_v79;
    p83_v82 = p83_v28 >= 1.9 && p83_v28 < 1000.0 ? p83_v81 : p83_v79;
    p83_v83 = p83_v4 >= 1.4 && p83_v4 < 1000.0 ? p83_v82 : p83_v79;
    return p83_v83;
}
float v0, v1, v2, v3, v4, v5, v6, v7, v8, v9, v10, v11, v12, v13, v14, v15, v16, v17, v18, v19, v20, v21, v22, v23, v24, v25, v26, v27, v28, v29, v30, v31, v32, v33, v34, v35, v36, v37, v38, v39, v40, v41, v42, v43, v44, v45, v46, v47, v48, v49, v50, v51, v52, v53, v54, v55, v56, v57, v58, v59, v60, v61, v62, v63, v64, v65, v66, v67, v68, v69, v70, v71, v72, v73, v74, v75, v77, v84, v85, v86, v87, v88, v89, v90, v91, v92, v93, v94, v95, v96, v97, v98, v99, v100, v101, v102, v103, v104, v105, v106, v107, v108, v109, v110, v111, v112, v113, v114, v115, v116, v117, v118, v119, v120, v121, v122, v123, v124, v125, v126, v127, v128, v129, v130, v131, v132, v133, v134, v135, v136, v137, v138, v139, v140, v141, v142, v143, v144, v145, v146, v147, v148, v149, v150, v151, v152, v153, v154, v155, v156, v157, v158, v159, v160, v161, v162, v163, v164, v165, v166, v167, v168, v169, v170, v171, v172, v173, v174, v175, v176, v177, v178, v179, v180, v181, v182, v183, v184, v185, v186, v187, v188, v189, v190, v191, v192, v193, v194, v195, v196, v197, v198, v199, v200, v201, v202, v203, v204, v205, v206, v207, v208, v209, v210, v211, v212, v213, v214, v215, v216, v217, v218, v219, v220, v221, v222, v223, v224, v225, v226, v227, v228, v229, v230, v231, v232, v233, v234, v235, v236, v237, v238, v239, v240, v241, v242, v243, v244, v245, v246, v247, v248, v249, v250, v251, v252, v253, v254, v255, v256, v257, v258, v259, v260, v261, v262, v263, v264, v265, v266, v267, v268, v269, v270, v271, v272, v273, v274, v275, v276, v277, v278, v279, v280, v281, v282, v283, v284, v285, v286, v287, v288, v289, v290, v291, v292, v293, v294, v295, v296, v297, v298, v299, v300, v301, v302, v303, v304, v305, v306, v307, v308, v309, v310, v311, v312, v313, v314, v315, v316, v317, v318, v319, v320, v321, v322, v323, v324, v325, v326, v327, v328, v329, v330, v331, v332, v333, v334, v335, v336, v337, v338, v339, v340, v341, v342;
float spline_0() {
    float at = v0, from = -0.001;
    int i = 0;
    if (at >= -0.001) { i = 1; from = -0.001; }
    if (at >= 0.001) { i = 2; from = 0.001; }
    if (at >= 1.0) { i = 3; from = 1.0; }
    vec4 parts = numbers[75 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_1() {
    float at = v4, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    if (at >= 0.01) { i = 2; from = 0.01; }
    if (at >= 0.1) { i = 3; from = 0.1; }
    vec4 parts = numbers[79 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_2() {
    float at = v5, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    if (at >= 0.9965217) { i = 2; from = 0.9965217; }
    vec4 parts = numbers[83 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_3() {
    float at = v7, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    if (at >= 0.5) { i = 2; from = 0.5; }
    vec4 parts = numbers[86 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_4() {
    float at = v21, from = -1.0;
    int i = 0;
    if (at >= -1.0) { i = 1; from = -1.0; }
    if (at >= 1.999999) { i = 2; from = 1.999999; }
    vec4 parts = numbers[89 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_5() {
    float at = v27, from = -1.55;
    int i = 0;
    if (at >= -1.55) { i = 1; from = -1.55; }
    if (at >= 0.0) { i = 2; from = 0.0; }
    if (at >= 1.25) { i = 3; from = 1.25; }
    if (at >= 2.5) { i = 4; from = 2.5; }
    if (at >= 4.5) { i = 5; from = 4.5; }
    vec4 parts = numbers[92 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_6() {
    float at = v29, from = 0.75;
    int i = 0;
    if (at >= 0.75) { i = 1; from = 0.75; }
    if (at >= 2.0) { i = 2; from = 2.0; }
    vec4 parts = numbers[98 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_7() {
    float at = v34, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    if (at >= 1.0) { i = 2; from = 1.0; }
    vec4 parts = numbers[101 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_8() {
    float at = v37, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    if (at >= 0.2) { i = 2; from = 0.2; }
    if (at >= 0.201) { i = 3; from = 0.201; }
    if (at >= 0.35) { i = 4; from = 0.35; }
    if (at >= 1.1) { i = 5; from = 1.1; }
    if (at >= 10.0) { i = 6; from = 10.0; }
    vec4 parts = numbers[104 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_9() {
    float at = v50, from = -0.1;
    int i = 0;
    if (at >= -0.1) { i = 1; from = -0.1; }
    if (at >= -0.07) { i = 2; from = -0.07; }
    if (at >= 0.05) { i = 3; from = 0.05; }
    if (at >= 0.3) { i = 4; from = 0.3; }
    if (at >= 1.0) { i = 5; from = 1.0; }
    vec4 parts = numbers[111 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_10() {
    float at = v52, from = -1.0;
    int i = 0;
    if (at >= -1.0) { i = 1; from = -1.0; }
    if (at >= 1.0) { i = 2; from = 1.0; }
    vec4 parts = numbers[117 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_11() {
    float at = v53, from = -0.3;
    int i = 0;
    if (at >= -0.3) { i = 1; from = -0.3; }
    if (at >= -0.05) { i = 2; from = -0.05; }
    if (at >= -0.049) { i = 3; from = -0.049; }
    if (at >= 3.0) { i = 4; from = 3.0; }
    if (at >= 3.001) { i = 5; from = 3.001; }
    vec4 parts = numbers[120 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_12() {
    float at = v4, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    if (at >= 1.0) { i = 2; from = 1.0; }
    if (at >= 2.0) { i = 3; from = 2.0; }
    vec4 parts = numbers[126 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_13() {
    float at = v58, from = -0.2;
    int i = 0;
    if (at >= -0.2) { i = 1; from = -0.2; }
    if (at >= 0.1) { i = 2; from = 0.1; }
    if (at >= 0.15) { i = 3; from = 0.15; }
    if (at >= 0.1505) { i = 4; from = 0.1505; }
    if (at >= 0.2) { i = 5; from = 0.2; }
    vec4 parts = numbers[130 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_14() {
    float at = v5, from = 0.005;
    int i = 0;
    if (at >= 0.005) { i = 1; from = 0.005; }
    if (at >= 1.0) { i = 2; from = 1.0; }
    vec4 parts = numbers[136 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_15() {
    float at = v86, from = -0.2;
    int i = 0;
    if (at >= -0.2) { i = 1; from = -0.2; }
    if (at >= 1.6) { i = 2; from = 1.6; }
    vec4 parts = numbers[139 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_16() {
    float at = v90, from = -0.6;
    int i = 0;
    if (at >= -0.6) { i = 1; from = -0.6; }
    if (at >= 0.09) { i = 2; from = 0.09; }
    if (at >= 0.091) { i = 3; from = 0.091; }
    if (at >= 2.0) { i = 4; from = 2.0; }
    vec4 parts = numbers[142 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_17() {
    float at = v95, from = -0.2;
    int i = 0;
    if (at >= -0.2) { i = 1; from = -0.2; }
    if (at >= -0.1) { i = 2; from = -0.1; }
    vec4 parts = numbers[147 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_18() {
    float at = v4, from = 0.001053706;
    int i = 0;
    if (at >= 0.001053706) { i = 1; from = 0.001053706; }
    if (at >= 0.029203935) { i = 2; from = 0.029203935; }
    if (at >= 0.05765819) { i = 3; from = 0.05765819; }
    if (at >= 0.14971651) { i = 4; from = 0.14971651; }
    vec4 parts = numbers[150 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_19() {
    float at = v113, from = 0.0021507132;
    int i = 0;
    if (at >= 0.0021507132) { i = 1; from = 0.0021507132; }
    if (at >= 0.0455643) { i = 2; from = 0.0455643; }
    if (at >= 0.078961864) { i = 3; from = 0.078961864; }
    if (at >= 0.10079873) { i = 4; from = 0.10079873; }
    if (at >= 0.13676535) { i = 5; from = 0.13676535; }
    if (at >= 0.17273195) { i = 6; from = 0.17273195; }
    if (at >= 0.23438898) { i = 7; from = 0.23438898; }
    if (at >= 0.26650202) { i = 8; from = 0.26650202; }
    if (at >= 0.34) { i = 9; from = 0.34; }
    if (at >= 0.4) { i = 10; from = 0.4; }
    if (at >= 0.63202226) { i = 11; from = 0.63202226; }
    if (at >= 0.9535572) { i = 12; from = 0.9535572; }
    if (at >= 1.2366369) { i = 13; from = 1.2366369; }
    if (at >= 1.2744253) { i = 14; from = 1.2744253; }
    vec4 parts = numbers[155 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_20() {
    float at = v125, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    if (at >= 0.06) { i = 2; from = 0.06; }
    if (at >= 0.2) { i = 3; from = 0.2; }
    if (at >= 0.64) { i = 4; from = 0.64; }
    if (at >= 0.9) { i = 5; from = 0.9; }
    if (at >= 1.0) { i = 6; from = 1.0; }
    vec4 parts = numbers[170 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_21() {
    float at = v95, from = -0.2;
    int i = 0;
    if (at >= -0.2) { i = 1; from = -0.2; }
    if (at >= -0.1) { i = 2; from = -0.1; }
    if (at >= 0.3) { i = 3; from = 0.3; }
    if (at >= 0.4) { i = 4; from = 0.4; }
    vec4 parts = numbers[177 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_22() {
    float at = v113, from = 0.0021507132;
    int i = 0;
    if (at >= 0.0021507132) { i = 1; from = 0.0021507132; }
    if (at >= 0.0455643) { i = 2; from = 0.0455643; }
    if (at >= 0.11683002) { i = 3; from = 0.11683002; }
    if (at >= 0.16803221) { i = 4; from = 0.16803221; }
    if (at >= 0.44402242) { i = 5; from = 0.44402242; }
    if (at >= 0.68145597) { i = 6; from = 0.68145597; }
    if (at >= 0.9642525) { i = 7; from = 0.9642525; }
    if (at >= 1.0118377) { i = 8; from = 1.0118377; }
    vec4 parts = numbers[182 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_23() {
    float at = v95, from = 0.3;
    int i = 0;
    if (at >= 0.3) { i = 1; from = 0.3; }
    if (at >= 0.4) { i = 2; from = 0.4; }
    vec4 parts = numbers[191 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_24() {
    float at = v4, from = 0.7;
    int i = 0;
    if (at >= 0.7) { i = 1; from = 0.7; }
    if (at >= 1.3) { i = 2; from = 1.3; }
    vec4 parts = numbers[194 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_25() {
    float at = v142, from = 0.6;
    int i = 0;
    if (at >= 0.6) { i = 1; from = 0.6; }
    if (at >= 0.6001) { i = 2; from = 0.6001; }
    if (at >= 2.0) { i = 3; from = 2.0; }
    vec4 parts = numbers[197 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_26() {
    float at = v137, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    if (at >= 3.0) { i = 2; from = 3.0; }
    vec4 parts = numbers[201 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_27() {
    float at = v146, from = -0.5;
    int i = 0;
    if (at >= -0.5) { i = 1; from = -0.5; }
    if (at >= 0.0) { i = 2; from = 0.0; }
    if (at >= 0.5) { i = 3; from = 0.5; }
    vec4 parts = numbers[204 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_28() {
    float at = v151, from = -0.7;
    int i = 0;
    if (at >= -0.7) { i = 1; from = -0.7; }
    if (at >= -0.4) { i = 2; from = -0.4; }
    if (at >= -0.185) { i = 3; from = -0.185; }
    if (at >= -0.18) { i = 4; from = -0.18; }
    if (at >= -0.075) { i = 5; from = -0.075; }
    if (at >= 0.3) { i = 6; from = 0.3; }
    vec4 parts = numbers[208 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_29() {
    float at = v154, from = -0.1;
    int i = 0;
    if (at >= -0.1) { i = 1; from = -0.1; }
    if (at >= 0.0) { i = 2; from = 0.0; }
    vec4 parts = numbers[215 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_30() {
    float at = v159, from = -0.7;
    int i = 0;
    if (at >= -0.7) { i = 1; from = -0.7; }
    if (at >= -0.4) { i = 2; from = -0.4; }
    if (at >= -0.25) { i = 3; from = -0.25; }
    if (at >= -0.249) { i = 4; from = -0.249; }
    if (at >= -0.175) { i = 5; from = -0.175; }
    if (at >= -0.13) { i = 6; from = -0.13; }
    if (at >= -0.1) { i = 7; from = -0.1; }
    if (at >= 0.3) { i = 8; from = 0.3; }
    vec4 parts = numbers[218 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_31() {
    float at = v154, from = -0.1;
    int i = 0;
    if (at >= -0.1) { i = 1; from = -0.1; }
    if (at >= 0.0) { i = 2; from = 0.0; }
    vec4 parts = numbers[227 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_32() {
    float at = v28, from = 0.6;
    int i = 0;
    if (at >= 0.6) { i = 1; from = 0.6; }
    if (at >= 2.0) { i = 2; from = 2.0; }
    vec4 parts = numbers[230 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_33() {
    float at = v53, from = -1.0;
    int i = 0;
    if (at >= -1.0) { i = 1; from = -1.0; }
    if (at >= -0.8) { i = 2; from = -0.8; }
    if (at >= -0.2) { i = 3; from = -0.2; }
    vec4 parts = numbers[233 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_34() {
    float at = v177, from = -0.7;
    int i = 0;
    if (at >= -0.7) { i = 1; from = -0.7; }
    if (at >= 0.5) { i = 2; from = 0.5; }
    if (at >= 0.75) { i = 3; from = 0.75; }
    vec4 parts = numbers[237 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_35() {
    float at = v181, from = -0.1;
    int i = 0;
    if (at >= -0.1) { i = 1; from = -0.1; }
    if (at >= 0.5) { i = 2; from = 0.5; }
    if (at >= 0.8) { i = 3; from = 0.8; }
    vec4 parts = numbers[241 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_36() {
    float at = v184, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    if (at >= 0.37) { i = 2; from = 0.37; }
    if (at >= 0.72) { i = 3; from = 0.72; }
    vec4 parts = numbers[245 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_37() {
    float at = v185, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    if (at >= 0.95) { i = 2; from = 0.95; }
    vec4 parts = numbers[249 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_38() {
    float at = v188, from = -1.213;
    int i = 0;
    if (at >= -1.213) { i = 1; from = -1.213; }
    if (at >= -0.762) { i = 2; from = -0.762; }
    if (at >= -0.487) { i = 3; from = -0.487; }
    if (at >= -0.397) { i = 4; from = -0.397; }
    if (at >= -0.1) { i = 5; from = -0.1; }
    if (at >= 0.06) { i = 6; from = 0.06; }
    if (at >= 0.139) { i = 7; from = 0.139; }
    if (at >= 0.14) { i = 8; from = 0.14; }
    if (at >= 0.2) { i = 9; from = 0.2; }
    if (at >= 0.576) { i = 10; from = 0.576; }
    if (at >= 2.9) { i = 11; from = 2.9; }
    vec4 parts = numbers[252 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_39() {
    float at = v194, from = -0.5;
    int i = 0;
    if (at >= -0.5) { i = 1; from = -0.5; }
    if (at >= -0.164) { i = 2; from = -0.164; }
    if (at >= -0.01) { i = 3; from = -0.01; }
    if (at >= 0.55) { i = 4; from = 0.55; }
    if (at >= 1.5) { i = 5; from = 1.5; }
    vec4 parts = numbers[264 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_40() {
    float at = v53, from = -0.7;
    int i = 0;
    if (at >= -0.7) { i = 1; from = -0.7; }
    if (at >= 0.0) { i = 2; from = 0.0; }
    if (at >= 2.0) { i = 3; from = 2.0; }
    vec4 parts = numbers[270 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_41() {
    float at = v206, from = -0.1;
    int i = 0;
    if (at >= -0.1) { i = 1; from = -0.1; }
    if (at >= 0.7) { i = 2; from = 0.7; }
    if (at >= 1.3) { i = 3; from = 1.3; }
    if (at >= 1.6) { i = 4; from = 1.6; }
    vec4 parts = numbers[274 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_42() {
    float at = v215, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    if (at >= 1.75) { i = 2; from = 1.75; }
    if (at >= 2.75) { i = 3; from = 2.75; }
    vec4 parts = numbers[279 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_43() {
    float at = v217, from = -0.501;
    int i = 0;
    if (at >= -0.501) { i = 1; from = -0.501; }
    if (at >= -0.5) { i = 2; from = -0.5; }
    if (at >= 0.4) { i = 3; from = 0.4; }
    if (at >= 0.8) { i = 4; from = 0.8; }
    vec4 parts = numbers[283 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_44() {
    float at = v224, from = -0.5;
    int i = 0;
    if (at >= -0.5) { i = 1; from = -0.5; }
    if (at >= 1.0) { i = 2; from = 1.0; }
    vec4 parts = numbers[288 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_45() {
    float at = v206, from = -0.1;
    int i = 0;
    if (at >= -0.1) { i = 1; from = -0.1; }
    if (at >= 0.9) { i = 2; from = 0.9; }
    if (at >= 1.3) { i = 3; from = 1.3; }
    if (at >= 1.6) { i = 4; from = 1.6; }
    if (at >= 2.25) { i = 5; from = 2.25; }
    vec4 parts = numbers[291 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_46() {
    float at = v232, from = -2.0;
    int i = 0;
    if (at >= -2.0) { i = 1; from = -2.0; }
    if (at >= -0.77) { i = 2; from = -0.77; }
    if (at >= 0.4) { i = 3; from = 0.4; }
    if (at >= 5.0) { i = 4; from = 5.0; }
    vec4 parts = numbers[297 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_47() {
    float at = v248, from = -0.3;
    int i = 0;
    if (at >= -0.3) { i = 1; from = -0.3; }
    if (at >= 0.4) { i = 2; from = 0.4; }
    vec4 parts = numbers[302 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_48() {
    float at = v53, from = -0.3;
    int i = 0;
    if (at >= -0.3) { i = 1; from = -0.3; }
    if (at >= 1.0) { i = 2; from = 1.0; }
    vec4 parts = numbers[305 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_49() {
    float at = v28, from = 1.0;
    int i = 0;
    if (at >= 1.0) { i = 1; from = 1.0; }
    if (at >= 3.0) { i = 2; from = 3.0; }
    vec4 parts = numbers[308 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_50() {
    float at = v259, from = -0.8;
    int i = 0;
    if (at >= -0.8) { i = 1; from = -0.8; }
    if (at >= -0.5) { i = 2; from = -0.5; }
    if (at >= -0.32) { i = 3; from = -0.32; }
    if (at >= 0.6) { i = 4; from = 0.6; }
    if (at >= 0.7) { i = 5; from = 0.7; }
    vec4 parts = numbers[311 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_51() {
    float at = v4, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    if (at >= 0.3) { i = 2; from = 0.3; }
    if (at >= 1.1) { i = 3; from = 1.1; }
    vec4 parts = numbers[317 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_52() {
    float at = v269, from = -1.1;
    int i = 0;
    if (at >= -1.1) { i = 1; from = -1.1; }
    if (at >= -0.75) { i = 2; from = -0.75; }
    if (at >= -0.3) { i = 3; from = -0.3; }
    if (at >= 0.0) { i = 4; from = 0.0; }
    vec4 parts = numbers[321 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_53() {
    float at = v4, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    if (at >= 3.0) { i = 2; from = 3.0; }
    if (at >= 3.001) { i = 3; from = 3.001; }
    vec4 parts = numbers[326 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_54() {
    float at = v53, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    if (at >= 0.3) { i = 2; from = 0.3; }
    vec4 parts = numbers[330 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_55() {
    float at = v280, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    if (at >= 0.05) { i = 2; from = 0.05; }
    if (at >= 1.0) { i = 3; from = 1.0; }
    vec4 parts = numbers[333 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_56() {
    float at = v28, from = 1.0;
    int i = 0;
    if (at >= 1.0) { i = 1; from = 1.0; }
    if (at >= 2.0) { i = 2; from = 2.0; }
    if (at >= 2.0001) { i = 3; from = 2.0001; }
    vec4 parts = numbers[337 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_57() {
    float at = v286, from = -1.75;
    int i = 0;
    if (at >= -1.75) { i = 1; from = -1.75; }
    if (at >= 0.75) { i = 2; from = 0.75; }
    if (at >= 1.2) { i = 3; from = 1.2; }
    vec4 parts = numbers[341 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_58() {
    float at = v7, from = -1.1;
    int i = 0;
    if (at >= -1.1) { i = 1; from = -1.1; }
    if (at >= 0.7) { i = 2; from = 0.7; }
    vec4 parts = numbers[345 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_59() {
    float at = v53, from = -1.4;
    int i = 0;
    if (at >= -1.4) { i = 1; from = -1.4; }
    if (at >= 0.7) { i = 2; from = 0.7; }
    vec4 parts = numbers[348 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_60() {
    float at = v59, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    if (at >= 0.75) { i = 2; from = 0.75; }
    if (at >= 1.0) { i = 3; from = 1.0; }
    vec4 parts = numbers[351 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_61() {
    float at = v300, from = -0.15;
    int i = 0;
    if (at >= -0.15) { i = 1; from = -0.15; }
    if (at >= 0.05) { i = 2; from = 0.05; }
    if (at >= 0.12) { i = 3; from = 0.12; }
    if (at >= 0.32) { i = 4; from = 0.32; }
    vec4 parts = numbers[355 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_62() {
    float at = v304, from = -0.16;
    int i = 0;
    if (at >= -0.16) { i = 1; from = -0.16; }
    if (at >= 0.05) { i = 2; from = 0.05; }
    if (at >= 0.1) { i = 3; from = 0.1; }
    if (at >= 0.3) { i = 4; from = 0.3; }
    vec4 parts = numbers[360 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_63() {
    float at = v309, from = -0.16330434;
    int i = 0;
    if (at >= -0.16330434) { i = 1; from = -0.16330434; }
    if (at >= 0.050260868) { i = 2; from = 0.050260868; }
    if (at >= 0.104347825) { i = 3; from = 0.104347825; }
    if (at >= 0.30086955) { i = 4; from = 0.30086955; }
    vec4 parts = numbers[365 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_64() {
    float at = v321, from = 0.5;
    int i = 0;
    if (at >= 0.5) { i = 1; from = 0.5; }
    if (at >= 1.0) { i = 2; from = 1.0; }
    vec4 parts = numbers[370 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_65() {
    float at = v327, from = 0.55;
    int i = 0;
    if (at >= 0.55) { i = 1; from = 0.55; }
    if (at >= 1.5) { i = 2; from = 1.5; }
    vec4 parts = numbers[373 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_66() {
    float at = v331, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    if (at >= 1.5) { i = 2; from = 1.5; }
    if (at >= 4.0) { i = 3; from = 4.0; }
    vec4 parts = numbers[376 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_67() {
    float at = v341, from = -0.001;
    int i = 0;
    if (at >= -0.001) { i = 1; from = -0.001; }
    if (at >= 0.001) { i = 2; from = 0.001; }
    if (at >= 2.0) { i = 3; from = 2.0; }
    vec4 parts = numbers[380 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float depth(ivec2 place) {
    vec3 here = vec3(place.x, 63, place.y), column = vec3(place.x & ~3, 0, place.y & ~3);
    float sums[40];
    for (int n = 0; n < 40; n++) {
        vec4 what = numbers[444 + n];
        sums[n] = flat_noise(int(what.x), int(what.y), (n < 40 ? column : here).xz + what.zw);
    }
    v0 = 0.64600694;
    v1 = spline_0();
    v2 = sums[0];
    v3 = abs(v2);
    v4 = v3 * 1.5 + 0.0;
    v5 = spline_1();
    v6 = spline_2();
    v7 = sums[1];
    v8 = spline_3();
    v9 = sums[2];
    v10 = abs(v9);
    v11 = v10 * 1.0 + -0.14;
    v12 = sums[3];
    v13 = v12 * 0.1 + 0.0;
    v14 = abs(v13);
    v15 = v11 + v14;
    v16 = v8 + v15;
    v17 = v14 * 3.0 + 0.0;
    v18 = sums[4];
    v19 = v18 * 0.9 + 0.0;
    v20 = abs(v19);
    v21 = v20 * 3.0 + -0.3;
    v22 = spline_4();
    v23 = sums[5];
    v24 = abs(v23);
    v25 = v24 * 0.45 + -0.65250003;
    v26 = v22 + v25;
    v27 = v26 * 3.3 + 0.1;
    v28 = spline_5();
    v29 = v17 + v28;
    v30 = spline_6();
    v31 = sums[6];
    v32 = sums[7];
    v33 = v32 * 0.75 + 0.0;
    v34 = abs(v33);
    v35 = spline_7();
    v36 = v31 * v35;
    v37 = v36 * 1.0 + -0.01;
    v38 = spline_8();
    v39 = sums[8];
    v40 = abs(v39);
    v41 = sums[9];
    v42 = abs(v41);
    v43 = min(v40, v42);
    v44 = v43 * 0.7 + 0.0;
    v45 = sums[10];
    v46 = abs(v45);
    v47 = v46 * -0.2 + 0.0;
    v48 = v44 + v47;
    v49 = v48 * 1.0 + -0.1;
    v50 = v38 + v49;
    v51 = spline_9();
    v52 = v51 * 1.75 + -0.75;
    v53 = spline_10();
    v54 = spline_11();
    v55 = v30 + v54;
    v56 = spline_12();
    v57 = v55 + v56;
    v58 = v16 + v57;
    v59 = spline_13();
    v60 = v6 * v59;
    v61 = sums[11];
    v62 = abs(v61);
    v63 = v62 * 0.06 + 0.0;
    v64 = sums[12];
    v65 = v64 * 0.005 + 0.0;
    v66 = v63 + v65;
    v67 = v66 * 1.0 + -0.525;
    v68 = v60 * v67;
    v69 = spline_14();
    v70 = v59 * v69;
    v71 = v70 * -1.0 + 1.0;
    v72 = sums[13];
    v73 = v72 * 0.4 + 1.35;
    v74 = fast_0_0(column * vec3(0.8, 0.0, 0.8) + vec3(0.0, 0.0, 0.0));
    v75 = v74 * -0.6 + -0.3;
    v77 = v72 * -0.05 + 1.0;
    Nearest n0 = nearest(ivec2(column.xz), 1900, 1330, 0, uvec2(23784927u, 0u));
    v84 = is_within(at_83(vec3(n0.one.x, 0.0, n0.one.y)), 0.5, 2.0) ? n0.first : 4000.0;
    v85 = v84 * 0.003 + 0.0;
    v86 = v77 * v85;
    v87 = spline_15();
    v88 = v75 * v87;
    v89 = v88 * 0.35 + 0.0;
    v90 = v89 + v86;
    v91 = spline_16();
    v92 = v73 * v91;
    v93 = v5 * v92;
    v94 = v93 * 1.5 + 0.0;
    v95 = sums[14];
    v96 = spline_17();
    v97 = sums[15];
    v98 = v97 * 0.1 + 0.0;
    v99 = abs(v98);
    v100 = spline_18();
    v101 = v99 * v100;
    v102 = v5 * -0.8 + 1.0;
    v103 = min(max(v102, 0.0), 1.0);
    v104 = abs(v12);
    v105 = sums[16];
    v106 = abs(v105);
    v107 = v106 * 0.5 + 0.0;
    v108 = v104 + v107;
    v109 = v108 * 1.0 + 0.1;
    v110 = v103 + v109;
    v111 = min(max(v110, 0.1), 1.0);
    v112 = v4 * v111;
    v113 = v101 + v112;
    v114 = spline_19();
    v115 = v114 * 1.0 + -0.555;
    v116 = v96 * v115;
    v117 = v5 * -1.0 + 1.0;
    v118 = min(max(v117, 0.0), 1.0);
    v119 = v3 * 1.6500001 + 0.0;
    v120 = v104 + v119;
    v121 = v120 * 1.0 + 0.1;
    v122 = v118 + v121;
    v123 = min(max(v122, 0.0), 1.0);
    v124 = v4 * v123;
    v125 = v101 + v124;
    v126 = spline_20();
    v127 = v126 * 1.0 + -0.555;
    v128 = spline_21();
    v129 = v127 * v128;
    v130 = v116 + v129;
    v131 = spline_22();
    v132 = v131 * 1.0 + -0.555;
    v133 = spline_23();
    v134 = v132 * v133;
    v135 = v130 + v134;
    v136 = spline_24();
    v137 = v135 + v136;
    v138 = 1000.0;
    v139 = -2000.0;
    v140 = fast_0_0(column * vec3(0.5, 0.0, 0.5) + vec3(v138, 0.0, v139));
    v141 = v140 * 0.4 + 0.0;
    v142 = v86 + v141;
    v143 = spline_25();
    v144 = spline_26();
    v145 = sums[17];
    v146 = v99 + v145;
    v147 = spline_27();
    v148 = sums[18];
    v149 = v148 * 0.1 + 0.0;
    v150 = v53 + v149;
    v151 = v150 * 0.5 + -0.175;
    v152 = spline_28();
    v153 = v152 * 0.6 + 0.0;
    v154 = sums[19];
    v155 = spline_29();
    v156 = v153 * v155;
    v157 = v148 * 0.07 + 0.0;
    v158 = v53 + v157;
    v159 = v158 * 0.5 + -0.1375;
    v160 = spline_30();
    v161 = v160 * 0.6 + 0.0;
    v162 = spline_31();
    v163 = v161 * v162;
    v164 = v156 + v163;
    v165 = v147 * v164;
    v166 = sums[20];
    v167 = v99 * 0.3 + 0.0;
    v168 = v166 + v167;
    v169 = v168 * 1.0 + 0.3;
    v170 = min(max(v169, 0.0), 1.0);
    v171 = spline_32();
    v172 = v170 * v171;
    v173 = v165 * v172;
    v174 = v144 * v173;
    v175 = v143 * v174;
    v176 = spline_33();
    v177 = sums[21];
    v178 = spline_34();
    v179 = sums[22];
    v180 = v179 * 2.5 + 0.0;
    v181 = abs(v180);
    v182 = spline_35();
    v183 = v178 * v182;
    v184 = v176 * v183;
    v185 = spline_36();
    v186 = spline_37();
    v187 = v186 + v53;
    v188 = v187 + v99;
    v189 = spline_38();
    v190 = v189 * 0.6 + 0.0;
    v191 = sums[23];
    v192 = v191 * 0.2 + 0.0;
    v193 = v192 + v53;
    v194 = v193 * 1.0 + -0.05;
    v195 = spline_39();
    v196 = v99 + v28;
    v197 = spline_40();
    v198 = 10000.0;
    v199 = fast_1_63(column * vec3(0.35, 0.0, 0.35) + vec3(v198, 0.0, 0.0));
    v200 = fast_2_0(column * vec3(0.35, 0.0, 0.35) + vec3(0.0, 0.0, v198));
    v201 = v200 * 0.6 + 0.0;
    v202 = max(v199, v201);
    v203 = v143 * v202;
    v204 = v203 * 2.5 + 0.0;
    v205 = v197 * v203;
    v206 = v28 * 0.5 + 0.0;
    v207 = spline_41();
    v208 = v205 * v207;
    v209 = sums[24];
    v210 = abs(v209);
    v211 = sums[25];
    v212 = abs(v211);
    v213 = v210 + v212;
    v214 = v213 * 0.3 + 0.0;
    v215 = v4 + v214;
    v216 = spline_42();
    v217 = v208 * v216;
    v218 = spline_43();
    v219 = -10000.0;
    v220 = fast_3_3(column * vec3(0.35, 0.0, 0.35) + vec3(v219, 0.0, 0.0));
    v221 = fast_4_1(column * vec3(0.35, 0.0, 0.35) + vec3(0.0, 0.0, v219));
    v222 = v221 * 0.8 + 0.0;
    v223 = max(v220, v222);
    v224 = v218 * v223;
    v225 = spline_44();
    v226 = v225 * 1.3 + 0.0;
    v227 = v204 + v226;
    v228 = v227 * 2.0 + 0.0;
    v229 = v197 * v228;
    v230 = spline_45();
    v231 = v229 * v230;
    v232 = v231 * 1.8000001 + 0.120000005;
    v233 = spline_46();
    v234 = v233 * v216;
    v235 = v234 * v28;
    v236 = v196 * v235;
    v237 = v236 * 0.04 + 0.0;
    v238 = v28 * 0.01 + 0.0;
    v239 = v237 + v238;
    v240 = v195 * v239;
    v241 = v190 + v240;
    v242 = v175 + v241;
    v243 = sums[26];
    v244 = sums[27];
    v245 = abs(v244);
    v246 = v245 * -0.06 + 0.264;
    v247 = v243 + v246;
    v248 = v247 * 1.0 + -0.4;
    v249 = spline_47();
    v250 = -30000.0;
    v251 = fast_5_0(column * vec3(1.0, 0.0, 1.0) + vec3(v250, 0.0, v198));
    v252 = v251 * 0.35 + -0.14;
    v253 = v249 + v252;
    v254 = spline_48();
    v255 = v254 * 2.0 + 0.0;
    v256 = spline_49();
    v257 = max(v255, v256);
    v258 = v253 + v257;
    v259 = v258 * 1.0 + 0.5;
    v260 = spline_50();
    v261 = v242 * v260;
    v262 = spline_51();
    v263 = sums[28];
    v264 = abs(v263);
    v265 = v264 * 1.0 + -1.1;
    v266 = sums[29];
    v267 = abs(v266);
    v268 = v265 + v267;
    v269 = v262 + v268;
    v270 = spline_52();
    v271 = sums[30];
    v272 = v271 * 0.25 + 0.0;
    v273 = sums[31];
    v274 = abs(v273);
    v275 = spline_53();
    v276 = spline_54();
    v277 = v275 * v276;
    v278 = v274 * v277;
    v279 = v272 + v278;
    v280 = v279 * 4.0 + 0.0;
    v281 = spline_55();
    v282 = v270 * v281;
    v283 = v282 * 1.0 + 1.0;
    v284 = spline_56();
    v285 = sums[32];
    v286 = v285 * 1.2 + 0.0;
    v287 = spline_57();
    v288 = v284 * v287;
    v289 = v143 * v288;
    v290 = v283 * v289;
    v291 = v290 * 0.3 + 0.0;
    v292 = sums[33];
    v293 = spline_58();
    v294 = spline_59();
    v295 = spline_60();
    v296 = v294 + v295;
    v297 = v293 + v296;
    v298 = sums[34];
    v299 = v297 + v298;
    v300 = v292 + v299;
    v301 = spline_61();
    v302 = sums[35];
    v303 = v297 + v302;
    v304 = v303 * 0.6666667 + 0.0;
    v305 = spline_62();
    v306 = v301 + v305;
    v307 = sums[36];
    v308 = v307 + v297;
    v309 = v308 * 1.0 + -0.1;
    v310 = spline_63();
    v311 = v310 * 0.7 + 0.0;
    v312 = v306 + v311;
    v313 = v291 * v312;
    v314 = v261 + v313;
    v315 = v260 * -1.0 + 1.0;
    v316 = sums[37];
    v317 = v316 * 1.0 + -0.2;
    v318 = sums[38];
    v319 = abs(v318);
    v320 = v319 * 0.5 + -0.2;
    v321 = v317 + v320;
    v322 = spline_64();
    v323 = v322 * 1.0 + -0.3;
    v324 = v315 * v323;
    v325 = v314 + v324;
    v326 = v148 * 0.2 + 0.0;
    v327 = v326 + v186;
    v328 = spline_65();
    v329 = sums[39];
    v330 = abs(v329);
    v331 = v330 * 1.2 + 0.0;
    v332 = spline_66();
    v333 = v332 * 0.5 + 0.0;
    v334 = v328 * v333;
    v335 = v325 + v334;
    v336 = min(v137, v335);
    v337 = v94 + v336;
    v338 = v71 * v337;
    v339 = v68 + v338;
    v340 = v1 + v339;
    v341 = v340 * 1.0 + -0.1;
    v342 = spline_67();
    return v342;
}

int estimate(ivec2 place) {
    float at = depth(place);
    int low = 0, high = 94;
    while (low < high) {
        int middle = (low + high) / 2;
        if (numbers[484 + middle].x <= at) low = middle + 1; else high = middle;
    }
    vec2 from = numbers[484 + max(low - 1, 0)].xy;
    if (low == 0 || low == 94) return int(from.y);
    vec2 to = numbers[484 + low].xy;
    return int(mix(from.y, to.y, (at - from.x) / (to.x - from.x)));
}

int ground(int cell) { return int(heights[cell >> 1] >> ((cell & 1) << 4) & 32767u) - 8192; }
int sides_of(Probe probe) { return probe.what.x == 5 ? 0 : probe.cells.w == 0 && (probe.what.x == 3 || probe.what.x == 4) ? 3 : 1; }
int cell_of(int number) { return (number / 15 * 2 - 14) * columns + number % 15 * 2 - 14; }
// Every move of the sieve stands for the ones around it. It only tried every second one of these in each direction.
bool is_close(int number, uvec2 close) {
    ivec2 at = ivec2(number % 15, number / 15);
    for (int i = 0; i < 4; i++) {
        ivec2 other = at + ivec2(i & 1, i >> 1) >> 1;
        int move = other.y * 8 + other.x;
        if ((close[move >> 5] >> (move & 31) & 1u) != 0u) return true;
    }
    return false;
}
void take(int number, int now, uvec2 close) {
    if (!is_close(number, close)) return;
    uint slot = atomicAdd(left, 1u);
    moves[now][slot] = number;
    scores[now][slot] = 0.0;
}
// Puts the cells that a probe needs and nobody knows in the queue, until it is full.
void ask(Probe probe, int now, uint thread, uint alive, uint full) {
    int sides = sides_of(probe);
    for (uint i = thread; i < alive; i += 128u) {
        int move = cell_of(moves[now][i]);
        for (int side = 0; side < sides; side++) {
            int cell = move + probe.cells[side];
            uint bit = 32768u << ((cell & 1) << 4);
            if ((heights[cell >> 1] & bit) != 0u || (atomicOr(heights[cell >> 1], bit) & bit) != 0u) continue;
            uint slot = atomicAdd(queued, 1u);
            if (slot < full) queue[slot] = uint(cell); else atomicAnd(heights[cell >> 1], ~bit);
        }
    }
}
bool fits(int kind, int height, int wanted, int off) {
    switch (kind) {
        case 2: return height >= wanted - off - 25 && height <= wanted + off;
        case 4: return height <= SEA + 25;
        case 1: return height <= SEA + 5 && abs(height - wanted) <= off;
        default: return abs(height - wanted) <= off;
    }
}
float rate(int kind, int height, int sides, int wanted, int off, float depth) {
    float alike = clamp(1.0 - float(abs(height - wanted) - off) / 50.0, 0.0, 1.0);
    if (kind == 4) return height < SEA - 1 ? (sides >= SEA ? 1.0 : 0.4) : clamp(1.0 - float(height - SEA) / 40.0, 0.0, 0.7);
    if (kind == 3) return alike * clamp(float(sides - height) / max(1.0, depth * 0.7), 0.0, 1.0);
    return alike;
}
void main() {
    uint thread = gl_LocalInvocationID.x;
    uint seed = gl_WorkGroupID.x;
    if (seed >= seed_count()) return;
    start = seed * 10280u;
    find_world(seed_at(seed));
    uvec2 close = close_at(seed);
    fetch(thread);
    for (uint i = thread; i < 1024u; i += 128u) heights[i] = 0u;
    float possible = 1.0;
    if (thread == 0u) { left = 0u; best = 0u; queued = 0u; }
    barrier();
    for (int i = int(thread); i < 225; i += 128) take(i, 0, close);
    barrier();
    uint alive = left;
    barrier();
    if (thread == 0u) left = 0u;
    barrier();
    int now = 0;
    // The heights for all probes before this one are known, for every move that is left.
    int ready = 0;
    bool coarse = probes[0].weight_depth.z == 1;
    for (int p = 0; p < probe_count; p++) {
        Probe probe = probes[p];
        if (coarse && probe.weight_depth.z == 0) {
            // Starts again with all moves, and what the coarse probes asked for is still known.
            coarse = false;
            for (int i = int(thread); i < 225; i += 128) take(i, now, close);
            barrier();
            alive = left;
            barrier();
            if (thread == 0u) left = 0u;
            possible = 1.0;
            ready = p;
            if (thread == 0u) atomicAdd(passed, 1u);
            barrier();
        }
        if (p >= ready) {
            // Calculating a height is nearly all of the work, and takes the same time for one thread as for all of them.
            // So the missing ones are collected first, and what the next probes need fills up the last turn.
            ready = p + 1;
            ask(probe, now, thread, alive, 768u);
            barrier();
            uint asked = queued;
            barrier();
            if (asked > 0u) {
                uint full = (asked + 128u - 1u) / 128u * 128u;
                for (int more = 0; more < 12 && ready < probe_count && asked < full && (probes[ready].weight_depth.z == 1) == coarse; more++) {
                    ask(probes[ready], now, thread, alive, full);
                    barrier();
                    asked = queued;
                    barrier();
                    if (asked <= full) ready++;
                }
                asked = min(asked, full);
                for (uint i = thread; i < asked; i += 128u) {
                    int cell = int(queue[i]);
                    int height = estimate(origin + ivec2(cell % columns, cell / columns) * step_size);
                    atomicOr(heights[cell >> 1], uint(clamp(height, -8000, 8000) + 8192) << ((cell & 1) << 4));
                }
                barrier();
                if (thread == 0u) queued = 0u;
                barrier();
            }
        }
        int kind = probe.what.x;
        float weight = intBitsToFloat(probe.weight_depth.x);
        possible -= weight;
        // A move that is far behind never gets enough from what is left, even if that is not impossible yet.
        float limit = coarse ? coarse_needed : needed;
        float hope = possible * mix(limit, 1.0, 0.5);
        for (uint i = thread; i < alive; i += 128u) {
            int number = moves[now][i];
            float score = scores[now][i];
            if (kind == 5) {
                score += weight;
            } else {
                int move = cell_of(number);
                int height = ground(move + probe.cells.x), sides = -100000;
                if (probe.what.w != 0 && !lenient && !fits(kind, height, probe.what.y, probe.what.z)) continue;
                if (sides_of(probe) == 3) sides = max(ground(move + probe.cells.y), ground(move + probe.cells.z));
                score += weight * rate(kind, height, sides, probe.what.y, probe.what.z, intBitsToFloat(probe.weight_depth.y));
            }
            if (score + hope > limit) {
                uint slot = atomicAdd(left, 1u);
                moves[1 - now][slot] = number;
                scores[1 - now][slot] = score;
            }
        }
        barrier();
        alive = left;
        barrier();
        if (alive == 0u) return;
        if (thread == 0u) left = 0u;
        now = 1 - now;
        barrier();
    }
    // The score comes first and the number of the move after it, so the largest one belongs to the best move.
    for (uint i = thread; i < alive; i += 128u) atomicMax(best, uint(clamp(scores[now][i], 0.0, 1.0) * 1048575.0) << 8 | uint(moves[now][i]));
    barrier();
    if (thread == 0u) {
        uint slot = atomicAdd(found, 1u);
        if (slot < most_results) results[slot] = uvec4(seed_at(seed), best & 255u, best >> 8, score_at(seed));
    }
}
