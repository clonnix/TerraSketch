#version 430 core
layout(local_size_x = 128) in;
struct Probe { ivec4 what; ivec4 cells; ivec4 weight_depth; };
layout(std430, binding = 1) readonly buffer Tables { uint shuffled[]; };
layout(std430, binding = 2) readonly buffer Probes { Probe probes[]; };
layout(std430, binding = 3) buffer Results { uint found; uint passed; uint space[2]; uvec4 results[]; };
layout(location = 0) uniform uint count;
layout(location = 1) uniform int probe_count;
layout(location = 2) uniform int step_size;
layout(location = 3) uniform float needed;
layout(location = 4) uniform bool lenient;
layout(location = 5) uniform uint most_results;
layout(std140, binding = 0) uniform Numbers { vec4 numbers[1335]; };
layout(location = 6) uniform ivec2 origin;
layout(location = 7) uniform int columns;
// Which seeds are left if there was a sieve, with the score that they had there.
layout(std430, binding = 5) readonly buffer Chosen { uint kept; uint shuffles[3]; uint looks[3]; uint padding; uint counts[1024]; uint chosen[]; };
layout(location = 10) uniform uint most_chosen;
uint seed_count() { return most_chosen == 0u ? count : min(kept, most_chosen); }
uint seed_at(uint slot) { return most_chosen == 0u ? slot : chosen[slot] & 65535u; }
uint score_at(uint slot) { return most_chosen == 0u ? 0u : chosen[slot] >> 16; }
// Which seeds are left after the fine sieve with the score that they had there, and one bit for every move that is worth a look.
layout(std430, binding = 7) readonly buffer Close { uint left_seeds; uint groups[3]; uint both[16384]; uint close[]; };
layout(location = 11) uniform uint most_close;
uint list;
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
uint four(int octave, int index) { return shuffled[start + 768u + uint(octave * 196 + index)]; }
// Where each of them starts is needed every time, and is only a few numbers.
shared vec4 offsets[1];
shared uint corners[1536];
shared vec2 heads[22];
uvec2 window(int at) { return uvec2(shuffled[start + uint(at * 2)], shuffled[start + uint(at * 2 + 1)]); }
void unpack_corners(uint thread);
void fetch(uint thread) {
    for (uint i = thread; i < 1u; i += 128u) {
        uint at = start + 768u + i * 196u + 192u;
        offsets[i] = uintBitsToFloat(uvec4(shuffled[at], shuffled[at + 1u], shuffled[at + 2u], shuffled[at + 3u]));
    }
    unpack_corners(thread);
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

// Which place of the lattice this is, for layers that have one number for each of those.
int lattice;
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
    for (uint i = thread; i < 22u; i += 128u) heads[i] = uintBitsToFloat(window(int(numbers[451 + int(i)].x)));
    for (uint i = thread; i < 1536u; i += 128u) {
        vec4 two = numbers[473 + int(i >> 1)];
        ivec2 what = ivec2((i & 1u) == 0u ? two.xy : two.zw);
        ivec2 all = ivec2(window(what.x >> 3)) >> ((what.x & 7) << 2);
        vec2 height = uintBitsToFloat(window(what.y));
        corners[i] = pack_corner(way(all.x) * vec3(1.0, height.x, 1.0) * (1.0 - height.y) + way(all.y) * vec3(1.0, height.x - 1.0, 1.0) * height.y);
    }
}
Window window_of(int code, int corners_at, vec2 place) {
    int first = code >> 7, cells = code & 63;
    bool is_unpacked = true && (!false || (code & 64) != 0);
    place += is_unpacked ? heads[first] : uintBitsToFloat(window(first));
    vec2 cell = floor(place);
    if (!false || cells != 0) cell = clamp(cell, 0.0, float(cells - 1));
    ivec2 c = ivec2(cell);
    if (is_unpacked) {
        int at = corners_at + c.x * (cells + 1) + c.y;
        return Window(place - cell, unpack_corner(corners[at]), unpack_corner(corners[at + cells + 1]), unpack_corner(corners[at + 1]), unpack_corner(corners[at + cells + 2]));
    }
    vec2 height = uintBitsToFloat(window(first + 1));
    ivec4 all;
    if (false && cells == 0) {
        all = ivec4(window(first + 2 + (lattice >> 1))[lattice & 1]) >> ivec4(0, 8, 16, 24);
    } else {
        int part = c.y / 7, parts = (cells + 7 - 1) / 7;
        int line = first + 2 + c.x * parts + part;
        all = ivec4(window(line), window(line + parts)) >> (c.y - part * 7 << 2);
    }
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
// The octaves of a noise: the frequency and the weight of each, and where its table is.
float flat_noise(int first, int end, vec2 p) {
    float sum = 0.0;
    for (int i = first; i < end; i++) {
        vec4 layer = numbers[i];
        sum += layer.y * window_perlin(int(layer.w), int(layer.z), p * layer.x);
    }
    return sum;
}
vec3 sloped_noise(int first, int end, vec2 p) {
    vec3 sum = vec3(0.0);
    for (int i = first; i < end; i++) {
        vec4 layer = numbers[i];
        sum += layer.y * vec3(1.0, layer.xx) * sloped_window(int(layer.w), int(layer.z), p * layer.x);
    }
    return sum;
}
float rarity(float value, bool wide) {
    return wide ? (value < -0.75 ? 0.5 : value < -0.5 ? 0.75 : value < 0.5 ? 1.0 : value < 0.75 ? 2.0 : 3.0)
        : (value < -0.5 ? 0.75 : value < 0.0 ? 1.0 : value < 0.5 ? 1.5 : 2.0);
}

float v0, v1, v2, v3, v4, v5, v6, v7, v8, v9, v10, v11, v12, v13, v14, v15, v16, v17, v18, v19, v20, v21, v22, v23, v24, v25, v26, v27, v28, v29, v30, v31, v32, v33, v34, v35, v36, v37, v38, v39, v40, v41, v42, v43, v44, v45, v46, v47, v48, v49, v50, v51, v52, v53, v54, v55, v56, v57, v58, v59, v60, v61, v62, v63, v64, v65, v66, v67, v68, v69, v70, v71, v72, v73, v74, v75, v76, v77, v78, v79, v80, v81, v82, v83, v84, v85, v86, v87;
float spline_0() {
    float at = v2, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    if (at >= 0.5) { i = 2; from = 0.5; }
    if (at >= 0.5) { i = 3; from = 0.5; }
    if (at >= 1.0) { i = 4; from = 1.0; }
    vec4 parts = numbers[0 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_1() {
    float at = v9, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    if (at >= 0.4) { i = 2; from = 0.4; }
    if (at >= 0.48) { i = 3; from = 0.48; }
    vec4 parts = numbers[5 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_2() {
    float at = v12, from = -0.8;
    int i = 0;
    if (at >= -0.8) { i = 1; from = -0.8; }
    if (at >= -0.8) { i = 2; from = -0.8; }
    if (at >= -0.5) { i = 3; from = -0.5; }
    if (at >= -0.5) { i = 4; from = -0.5; }
    vec4 parts = numbers[9 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_3() {
    float at = v21, from = -0.35;
    int i = 0;
    if (at >= -0.35) { i = 1; from = -0.35; }
    if (at >= -0.14) { i = 2; from = -0.14; }
    if (at >= 0.14) { i = 3; from = 0.14; }
    if (at >= 0.35) { i = 4; from = 0.35; }
    vec4 parts = numbers[14 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_4() {
    float at = v23, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    vec4 parts = numbers[19 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_5() {
    float at = v22, from = -0.8;
    int i = 0;
    if (at >= -0.8) { i = 1; from = -0.8; }
    if (at >= -0.75) { i = 2; from = -0.75; }
    if (at >= -0.25) { i = 3; from = -0.25; }
    if (at >= -0.2) { i = 4; from = -0.2; }
    if (at >= 0.025) { i = 5; from = 0.025; }
    if (at >= 0.075) { i = 6; from = 0.075; }
    if (at >= 0.375) { i = 7; from = 0.375; }
    if (at >= 0.425) { i = 8; from = 0.425; }
    if (at >= 0.44) { i = 9; from = 0.44; }
    if (at >= 0.59) { i = 10; from = 0.59; }
    int low = max(i - 1, 0), high = min(i, 9);
    vec2 ends = vec2(0.0);
    if (low == 0 || high == 0) { float value = spline_4(); if (low == 0) ends.x = value; if (high == 0) ends.y = value; }
    if (low == 1) ends.x = 0.04;
    if (high == 1) ends.y = 0.04;
    if (low == 2) ends.x = 0.04;
    if (high == 2) ends.y = 0.04;
    if (low == 3 || high == 3) { float value = spline_4(); if (low == 3) ends.x = value; if (high == 3) ends.y = value; }
    if (low == 4 || high == 4) { float value = spline_4(); if (low == 4) ends.x = value; if (high == 4) ends.y = value; }
    if (low == 5) ends.x = 0.04;
    if (high == 5) ends.y = 0.04;
    if (low == 6) ends.x = 0.04;
    if (high == 6) ends.y = 0.04;
    if (low == 7 || high == 7) { float value = spline_4(); if (low == 7) ends.x = value; if (high == 7) ends.y = value; }
    if (low == 8 || high == 8) { float value = spline_4(); if (low == 8) ends.x = value; if (high == 8) ends.y = value; }
    if (low == 9) ends.x = 0.04;
    if (high == 9) ends.y = 0.04;
    vec4 parts = numbers[21 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_6() {
    float at = v24, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    vec4 parts = numbers[32 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_7() {
    float at = v36, from = -1.0;
    int i = 0;
    if (at >= -1.0) { i = 1; from = -1.0; }
    if (at >= 1.0) { i = 2; from = 1.0; }
    vec4 parts = numbers[34 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_8() {
    float at = v36, from = -1.0;
    int i = 0;
    if (at >= -1.0) { i = 1; from = -1.0; }
    if (at >= -0.75) { i = 2; from = -0.75; }
    if (at >= -0.65) { i = 3; from = -0.65; }
    if (at >= 0.5954547) { i = 4; from = 0.5954547; }
    if (at >= 0.6054547) { i = 5; from = 0.6054547; }
    if (at >= 1.0) { i = 6; from = 1.0; }
    vec4 parts = numbers[37 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_9() {
    float at = v26, from = -0.7;
    int i = 0;
    if (at >= -0.7) { i = 1; from = -0.7; }
    if (at >= -0.4) { i = 2; from = -0.4; }
    int low = max(i - 1, 0), high = min(i, 1);
    vec2 ends = vec2(0.0);
    if (low == 0 || high == 0) { float value = spline_7(); if (low == 0) ends.x = value; if (high == 0) ends.y = value; }
    if (low == 1 || high == 1) { float value = spline_8(); if (low == 1) ends.x = value; if (high == 1) ends.y = value; }
    vec4 parts = numbers[44 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_10() {
    float at = v36, from = -1.0;
    int i = 0;
    if (at >= -1.0) { i = 1; from = -1.0; }
    if (at >= 0.0) { i = 2; from = 0.0; }
    if (at >= 1.0) { i = 3; from = 1.0; }
    vec4 parts = numbers[47 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_11() {
    float at = v36, from = -1.0;
    int i = 0;
    if (at >= -1.0) { i = 1; from = -1.0; }
    if (at >= 0.0) { i = 2; from = 0.0; }
    if (at >= 1.0) { i = 3; from = 1.0; }
    vec4 parts = numbers[51 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_12() {
    float at = v26, from = -0.7;
    int i = 0;
    if (at >= -0.7) { i = 1; from = -0.7; }
    if (at >= -0.4) { i = 2; from = -0.4; }
    int low = max(i - 1, 0), high = min(i, 1);
    vec2 ends = vec2(0.0);
    if (low == 0 || high == 0) { float value = spline_10(); if (low == 0) ends.x = value; if (high == 0) ends.y = value; }
    if (low == 1 || high == 1) { float value = spline_11(); if (low == 1) ends.x = value; if (high == 1) ends.y = value; }
    vec4 parts = numbers[55 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_13() {
    float at = v36, from = -1.0;
    int i = 0;
    if (at >= -1.0) { i = 1; from = -1.0; }
    if (at >= 0.0) { i = 2; from = 0.0; }
    if (at >= 1.0) { i = 3; from = 1.0; }
    vec4 parts = numbers[58 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_14() {
    float at = v26, from = -0.7;
    int i = 0;
    if (at >= -0.7) { i = 1; from = -0.7; }
    if (at >= -0.4) { i = 2; from = -0.4; }
    int low = max(i - 1, 0), high = min(i, 1);
    vec2 ends = vec2(0.0);
    if (low == 0 || high == 0) { float value = spline_13(); if (low == 0) ends.x = value; if (high == 0) ends.y = value; }
    if (low == 1 || high == 1) { float value = spline_13(); if (low == 1) ends.x = value; if (high == 1) ends.y = value; }
    vec4 parts = numbers[62 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_15() {
    float at = v20, from = -1.07;
    int i = 0;
    if (at >= -1.07) { i = 1; from = -1.07; }
    if (at >= -1.02) { i = 2; from = -1.02; }
    if (at >= -0.5) { i = 3; from = -0.5; }
    if (at >= -0.4) { i = 4; from = -0.4; }
    if (at >= -0.18) { i = 5; from = -0.18; }
    if (at >= -0.15) { i = 6; from = -0.15; }
    if (at >= -0.13) { i = 7; from = -0.13; }
    if (at >= -0.06) { i = 8; from = -0.06; }
    if (at >= 0.25) { i = 9; from = 0.25; }
    if (at >= 1.0) { i = 10; from = 1.0; }
    int low = max(i - 1, 0), high = min(i, 9);
    vec2 ends = vec2(0.0);
    if (low == 0 || high == 0) { float value = spline_5(); if (low == 0) ends.x = value; if (high == 0) ends.y = value; }
    if (low == 1 || high == 1) { float value = spline_4(); if (low == 1) ends.x = value; if (high == 1) ends.y = value; }
    if (low == 2 || high == 2) { float value = spline_4(); if (low == 2) ends.x = value; if (high == 2) ends.y = value; }
    if (low == 3 || high == 3) { float value = spline_6(); if (low == 3) ends.x = value; if (high == 3) ends.y = value; }
    if (low == 4) ends.x = -0.12;
    if (high == 4) ends.y = -0.12;
    if (low == 5 || high == 5) { float value = spline_9(); if (low == 5) ends.x = value; if (high == 5) ends.y = value; }
    if (low == 6 || high == 6) { float value = spline_9(); if (low == 6) ends.x = value; if (high == 6) ends.y = value; }
    if (low == 7 || high == 7) { float value = spline_9(); if (low == 7) ends.x = value; if (high == 7) ends.y = value; }
    if (low == 8 || high == 8) { float value = spline_12(); if (low == 8) ends.x = value; if (high == 8) ends.y = value; }
    if (low == 9 || high == 9) { float value = spline_14(); if (low == 9) ends.x = value; if (high == 9) ends.y = value; }
    vec4 parts = numbers[65 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_16() {
    float at = v45, from = -0.48;
    int i = 0;
    if (at >= -0.48) { i = 1; from = -0.48; }
    if (at >= -0.42) { i = 2; from = -0.42; }
    if (at >= -0.18) { i = 3; from = -0.18; }
    if (at >= -0.12) { i = 4; from = -0.12; }
    if (at >= 0.17) { i = 5; from = 0.17; }
    if (at >= 0.23) { i = 6; from = 0.23; }
    if (at >= 0.52) { i = 7; from = 0.52; }
    if (at >= 0.58) { i = 8; from = 0.58; }
    vec4 parts = numbers[76 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_17() {
    float at = v48, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    if (at >= 0.15) { i = 2; from = 0.15; }
    vec4 parts = numbers[85 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_18() {
    float at = v48, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    if (at >= 0.15) { i = 2; from = 0.15; }
    vec4 parts = numbers[88 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_19() {
    float at = v41, from = -0.5;
    int i = 0;
    if (at >= -0.5) { i = 1; from = -0.5; }
    if (at >= -0.4) { i = 2; from = -0.4; }
    if (at >= -0.3) { i = 3; from = -0.3; }
    if (at >= -0.1) { i = 4; from = -0.1; }
    if (at >= -0.03) { i = 5; from = -0.03; }
    if (at >= 0.03) { i = 6; from = 0.03; }
    if (at >= 0.1) { i = 7; from = 0.1; }
    if (at >= 0.3) { i = 8; from = 0.3; }
    if (at >= 0.4) { i = 9; from = 0.4; }
    if (at >= 0.5) { i = 10; from = 0.5; }
    int low = max(i - 1, 0), high = min(i, 9);
    vec2 ends = vec2(0.0);
    if (low == 0) ends.x = 0.25;
    if (high == 0) ends.y = 0.25;
    if (low == 1 || high == 1) { float value = spline_17(); if (low == 1) ends.x = value; if (high == 1) ends.y = value; }
    if (low == 2) ends.x = 0.05;
    if (high == 2) ends.y = 0.05;
    if (low == 3) ends.x = 0.01;
    if (high == 3) ends.y = 0.01;
    if (low == 4) ends.x = -0.06;
    if (high == 4) ends.y = -0.06;
    if (low == 5) ends.x = -0.06;
    if (high == 5) ends.y = -0.06;
    if (low == 6) ends.x = 0.01;
    if (high == 6) ends.y = 0.01;
    if (low == 7) ends.x = 0.05;
    if (high == 7) ends.y = 0.05;
    if (low == 8 || high == 8) { float value = spline_18(); if (low == 8) ends.x = value; if (high == 8) ends.y = value; }
    if (low == 9) ends.x = 0.35;
    if (high == 9) ends.y = 0.35;
    vec4 parts = numbers[91 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_20() {
    float at = v50, from = -0.38;
    int i = 0;
    if (at >= -0.38) { i = 1; from = -0.38; }
    if (at >= -0.32) { i = 2; from = -0.32; }
    if (at >= -0.13) { i = 3; from = -0.13; }
    if (at >= -0.07) { i = 4; from = -0.07; }
    if (at >= 0.07) { i = 5; from = 0.07; }
    if (at >= 0.13) { i = 6; from = 0.13; }
    if (at >= 0.27) { i = 7; from = 0.27; }
    if (at >= 0.33) { i = 8; from = 0.33; }
    vec4 parts = numbers[102 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_21() {
    float at = v41, from = -0.5;
    int i = 0;
    if (at >= -0.5) { i = 1; from = -0.5; }
    if (at >= -0.4) { i = 2; from = -0.4; }
    if (at >= -0.3) { i = 3; from = -0.3; }
    if (at >= -0.1) { i = 4; from = -0.1; }
    if (at >= -0.03) { i = 5; from = -0.03; }
    if (at >= 0.03) { i = 6; from = 0.03; }
    if (at >= 0.075) { i = 7; from = 0.075; }
    if (at >= 0.14) { i = 8; from = 0.14; }
    if (at >= 0.2) { i = 9; from = 0.2; }
    if (at >= 0.3) { i = 10; from = 0.3; }
    if (at >= 0.45) { i = 11; from = 0.45; }
    int low = max(i - 1, 0), high = min(i, 10);
    vec2 ends = vec2(0.0);
    if (low == 0) ends.x = 0.25;
    if (high == 0) ends.y = 0.25;
    if (low == 1 || high == 1) { float value = spline_17(); if (low == 1) ends.x = value; if (high == 1) ends.y = value; }
    if (low == 2) ends.x = 0.05;
    if (high == 2) ends.y = 0.05;
    if (low == 3) ends.x = 0.01;
    if (high == 3) ends.y = 0.01;
    if (low == 4) ends.x = -0.06;
    if (high == 4) ends.y = -0.06;
    if (low == 5) ends.x = -0.06;
    if (high == 5) ends.y = -0.06;
    if (low == 6) ends.x = 0.01;
    if (high == 6) ends.y = 0.01;
    if (low == 7) ends.x = 0.05;
    if (high == 7) ends.y = 0.05;
    if (low == 8 || high == 8) { float value = spline_18(); if (low == 8) ends.x = value; if (high == 8) ends.y = value; }
    if (low == 9) ends.x = 0.35;
    if (high == 9) ends.y = 0.35;
    if (low == 10) ends.x = 0.03;
    if (high == 10) ends.y = 0.03;
    vec4 parts = numbers[111 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_22() {
    float at = v41, from = -0.45;
    int i = 0;
    if (at >= -0.45) { i = 1; from = -0.45; }
    if (at >= -0.3) { i = 2; from = -0.3; }
    if (at >= -0.2) { i = 3; from = -0.2; }
    if (at >= -0.125) { i = 4; from = -0.125; }
    if (at >= -0.075) { i = 5; from = -0.075; }
    if (at >= -0.03) { i = 6; from = -0.03; }
    if (at >= 0.03) { i = 7; from = 0.03; }
    if (at >= 0.075) { i = 8; from = 0.075; }
    if (at >= 0.125) { i = 9; from = 0.125; }
    if (at >= 0.2) { i = 10; from = 0.2; }
    if (at >= 0.3) { i = 11; from = 0.3; }
    if (at >= 0.45) { i = 12; from = 0.45; }
    int low = max(i - 1, 0), high = min(i, 11);
    vec2 ends = vec2(0.0);
    if (low == 0) ends.x = 0.03;
    if (high == 0) ends.y = 0.03;
    if (low == 1) ends.x = 0.25;
    if (high == 1) ends.y = 0.25;
    if (low == 2 || high == 2) { float value = spline_17(); if (low == 2) ends.x = value; if (high == 2) ends.y = value; }
    if (low == 3) ends.x = 0.05;
    if (high == 3) ends.y = 0.05;
    if (low == 4) ends.x = 0.01;
    if (high == 4) ends.y = 0.01;
    if (low == 5) ends.x = -0.06;
    if (high == 5) ends.y = -0.06;
    if (low == 6) ends.x = -0.06;
    if (high == 6) ends.y = -0.06;
    if (low == 7) ends.x = 0.01;
    if (high == 7) ends.y = 0.01;
    if (low == 8) ends.x = 0.05;
    if (high == 8) ends.y = 0.05;
    if (low == 9 || high == 9) { float value = spline_18(); if (low == 9) ends.x = value; if (high == 9) ends.y = value; }
    if (low == 10) ends.x = 0.35;
    if (high == 10) ends.y = 0.35;
    if (low == 11) ends.x = 0.03;
    if (high == 11) ends.y = 0.03;
    vec4 parts = numbers[123 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_23() {
    float at = v49, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    vec4 parts = numbers[136 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_24() {
    float at = v52, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    vec4 parts = numbers[138 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_25() {
    float at = v51, from = 1.0;
    int i = 0;
    if (at >= 1.0) { i = 1; from = 1.0; }
    if (at >= 2.0) { i = 2; from = 2.0; }
    int low = max(i - 1, 0), high = min(i, 1);
    vec2 ends = vec2(0.0);
    if (low == 0 || high == 0) { float value = spline_24(); if (low == 0) ends.x = value; if (high == 0) ends.y = value; }
    if (low == 1 || high == 1) { float value = spline_23(); if (low == 1) ends.x = value; if (high == 1) ends.y = value; }
    vec4 parts = numbers[140 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_26() {
    float at = v53, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    vec4 parts = numbers[143 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_27() {
    float at = v51, from = 2.0;
    int i = 0;
    if (at >= 2.0) { i = 1; from = 2.0; }
    if (at >= 3.0) { i = 2; from = 3.0; }
    if (at >= 4.0) { i = 3; from = 4.0; }
    if (at >= 5.0) { i = 4; from = 5.0; }
    int low = max(i - 1, 0), high = min(i, 3);
    vec2 ends = vec2(0.0);
    if (low == 0 || high == 0) { float value = spline_24(); if (low == 0) ends.x = value; if (high == 0) ends.y = value; }
    if (low == 1 || high == 1) { float value = spline_23(); if (low == 1) ends.x = value; if (high == 1) ends.y = value; }
    if (low == 2 || high == 2) { float value = spline_23(); if (low == 2) ends.x = value; if (high == 2) ends.y = value; }
    if (low == 3 || high == 3) { float value = spline_26(); if (low == 3) ends.x = value; if (high == 3) ends.y = value; }
    vec4 parts = numbers[145 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_28() {
    float at = v55, from = 0.45;
    int i = 0;
    if (at >= 0.45) { i = 1; from = 0.45; }
    if (at >= 0.6) { i = 2; from = 0.6; }
    if (at >= 0.63) { i = 3; from = 0.63; }
    vec4 parts = numbers[150 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_29() {
    float at = v55, from = 0.45;
    int i = 0;
    if (at >= 0.45) { i = 1; from = 0.45; }
    if (at >= 0.6) { i = 2; from = 0.6; }
    if (at >= 0.63) { i = 3; from = 0.63; }
    vec4 parts = numbers[154 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_30() {
    float at = v42, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    if (at >= 0.1) { i = 2; from = 0.1; }
    if (at >= 0.2) { i = 3; from = 0.2; }
    if (at >= 0.3) { i = 4; from = 0.3; }
    int low = max(i - 1, 0), high = min(i, 3);
    vec2 ends = vec2(0.0);
    if (low == 0) ends.x = -0.15;
    if (high == 0) ends.y = -0.15;
    if (low == 1) ends.x = 0.04;
    if (high == 1) ends.y = 0.04;
    if (low == 2 || high == 2) { float value = spline_28(); if (low == 2) ends.x = value; if (high == 2) ends.y = value; }
    if (low == 3 || high == 3) { float value = spline_29(); if (low == 3) ends.x = value; if (high == 3) ends.y = value; }
    vec4 parts = numbers[158 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_31() {
    float at = v46, from = 1.0;
    int i = 0;
    if (at >= 1.0) { i = 1; from = 1.0; }
    if (at >= 2.0) { i = 2; from = 2.0; }
    if (at >= 3.0) { i = 3; from = 3.0; }
    if (at >= 4.0) { i = 4; from = 4.0; }
    if (at >= 5.0) { i = 5; from = 5.0; }
    int low = max(i - 1, 0), high = min(i, 4);
    vec2 ends = vec2(0.0);
    if (low == 0 || high == 0) { float value = spline_23(); if (low == 0) ends.x = value; if (high == 0) ends.y = value; }
    if (low == 1 || high == 1) { float value = spline_25(); if (low == 1) ends.x = value; if (high == 1) ends.y = value; }
    if (low == 2 || high == 2) { float value = spline_27(); if (low == 2) ends.x = value; if (high == 2) ends.y = value; }
    if (low == 3 || high == 3) { float value = spline_23(); if (low == 3) ends.x = value; if (high == 3) ends.y = value; }
    if (low == 4 || high == 4) { float value = spline_30(); if (low == 4) ends.x = value; if (high == 4) ends.y = value; }
    vec4 parts = numbers[163 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_32() {
    float at = v58, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    vec4 parts = numbers[169 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_33() {
    float at = v42, from = 0.03;
    int i = 0;
    if (at >= 0.03) { i = 1; from = 0.03; }
    if (at >= 0.1) { i = 2; from = 0.1; }
    if (at >= 0.2) { i = 3; from = 0.2; }
    int low = max(i - 1, 0), high = min(i, 2);
    vec2 ends = vec2(0.0);
    if (low == 0) ends.x = -0.06;
    if (high == 0) ends.y = -0.06;
    if (low == 1) ends.x = 0.01;
    if (high == 1) ends.y = 0.01;
    if (low == 2 || high == 2) { float value = spline_32(); if (low == 2) ends.x = value; if (high == 2) ends.y = value; }
    vec4 parts = numbers[171 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_34() {
    float at = v42, from = 0.03;
    int i = 0;
    if (at >= 0.03) { i = 1; from = 0.03; }
    if (at >= 0.1) { i = 2; from = 0.1; }
    vec4 parts = numbers[175 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_35() {
    float at = v51, from = 2.0;
    int i = 0;
    if (at >= 2.0) { i = 1; from = 2.0; }
    if (at >= 3.0) { i = 2; from = 3.0; }
    int low = max(i - 1, 0), high = min(i, 1);
    vec2 ends = vec2(0.0);
    if (low == 0 || high == 0) { float value = spline_33(); if (low == 0) ends.x = value; if (high == 0) ends.y = value; }
    if (low == 1 || high == 1) { float value = spline_34(); if (low == 1) ends.x = value; if (high == 1) ends.y = value; }
    vec4 parts = numbers[178 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_36() {
    float at = v41, from = -0.75;
    int i = 0;
    if (at >= -0.75) { i = 1; from = -0.75; }
    if (at >= -0.175) { i = 2; from = -0.175; }
    if (at >= -0.125) { i = 3; from = -0.125; }
    if (at >= -0.04) { i = 4; from = -0.04; }
    if (at >= 0.04) { i = 5; from = 0.04; }
    if (at >= 0.125) { i = 6; from = 0.125; }
    vec4 parts = numbers[181 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_37() {
    float at = v42, from = 0.04;
    int i = 0;
    if (at >= 0.04) { i = 1; from = 0.04; }
    if (at >= 0.125) { i = 2; from = 0.125; }
    if (at >= 0.175) { i = 3; from = 0.175; }
    if (at >= 0.75) { i = 4; from = 0.75; }
    if (at >= 0.8) { i = 5; from = 0.8; }
    vec4 parts = numbers[188 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_38() {
    float at = v51, from = 3.0;
    int i = 0;
    if (at >= 3.0) { i = 1; from = 3.0; }
    if (at >= 4.0) { i = 2; from = 4.0; }
    if (at >= 5.0) { i = 3; from = 5.0; }
    int low = max(i - 1, 0), high = min(i, 2);
    vec2 ends = vec2(0.0);
    if (low == 0 || high == 0) { float value = spline_34(); if (low == 0) ends.x = value; if (high == 0) ends.y = value; }
    if (low == 1 || high == 1) { float value = spline_36(); if (low == 1) ends.x = value; if (high == 1) ends.y = value; }
    if (low == 2 || high == 2) { float value = spline_37(); if (low == 2) ends.x = value; if (high == 2) ends.y = value; }
    vec4 parts = numbers[194 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_39() {
    float at = v42, from = 0.03;
    int i = 0;
    if (at >= 0.03) { i = 1; from = 0.03; }
    if (at >= 0.1) { i = 2; from = 0.1; }
    vec4 parts = numbers[198 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_40() {
    float at = v46, from = 3.0;
    int i = 0;
    if (at >= 3.0) { i = 1; from = 3.0; }
    if (at >= 4.0) { i = 2; from = 4.0; }
    if (at >= 5.0) { i = 3; from = 5.0; }
    int low = max(i - 1, 0), high = min(i, 2);
    vec2 ends = vec2(0.0);
    if (low == 0 || high == 0) { float value = spline_35(); if (low == 0) ends.x = value; if (high == 0) ends.y = value; }
    if (low == 1 || high == 1) { float value = spline_38(); if (low == 1) ends.x = value; if (high == 1) ends.y = value; }
    if (low == 2 || high == 2) { float value = spline_39(); if (low == 2) ends.x = value; if (high == 2) ends.y = value; }
    vec4 parts = numbers[201 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_41() {
    float at = v61, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    if (at >= 0.15) { i = 2; from = 0.15; }
    vec4 parts = numbers[205 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_42() {
    float at = v42, from = 0.03;
    int i = 0;
    if (at >= 0.03) { i = 1; from = 0.03; }
    if (at >= 0.1) { i = 2; from = 0.1; }
    if (at >= 0.3) { i = 3; from = 0.3; }
    if (at >= 0.4) { i = 4; from = 0.4; }
    if (at >= 0.55) { i = 5; from = 0.55; }
    if (at >= 0.6) { i = 6; from = 0.6; }
    if (at >= 0.64) { i = 7; from = 0.64; }
    int low = max(i - 1, 0), high = min(i, 6);
    vec2 ends = vec2(0.0);
    if (low == 0) ends.x = -0.06;
    if (high == 0) ends.y = -0.06;
    if (low == 1) ends.x = 0.01;
    if (high == 1) ends.y = 0.01;
    if (low == 2) ends.x = 0.05;
    if (high == 2) ends.y = 0.05;
    if (low == 3 || high == 3) { float value = spline_17(); if (low == 3) ends.x = value; if (high == 3) ends.y = value; }
    if (low == 4) ends.x = 0.25;
    if (high == 4) ends.y = 0.25;
    if (low == 5 || high == 5) { float value = spline_41(); if (low == 5) ends.x = value; if (high == 5) ends.y = value; }
    if (low == 6) ends.x = 0.5;
    if (high == 6) ends.y = 0.5;
    vec4 parts = numbers[208 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_43() {
    float at = v42, from = 0.025;
    int i = 0;
    if (at >= 0.025) { i = 1; from = 0.025; }
    if (at >= 0.1) { i = 2; from = 0.1; }
    if (at >= 0.175) { i = 3; from = 0.175; }
    if (at >= 0.2) { i = 4; from = 0.2; }
    if (at >= 0.4) { i = 5; from = 0.4; }
    if (at >= 0.4) { i = 6; from = 0.4; }
    if (at >= 0.8) { i = 7; from = 0.8; }
    if (at >= 0.85) { i = 8; from = 0.85; }
    if (at >= 1.0) { i = 9; from = 1.0; }
    if (at >= 1.05) { i = 10; from = 1.05; }
    vec4 parts = numbers[216 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_44() {
    float at = v46, from = 4.0;
    int i = 0;
    if (at >= 4.0) { i = 1; from = 4.0; }
    if (at >= 5.0) { i = 2; from = 5.0; }
    int low = max(i - 1, 0), high = min(i, 1);
    vec2 ends = vec2(0.0);
    if (low == 0 || high == 0) { float value = spline_42(); if (low == 0) ends.x = value; if (high == 0) ends.y = value; }
    if (low == 1 || high == 1) { float value = spline_43(); if (low == 1) ends.x = value; if (high == 1) ends.y = value; }
    vec4 parts = numbers[227 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_45() {
    float at = v63, from = -0.45;
    int i = 0;
    if (at >= -0.45) { i = 1; from = -0.45; }
    if (at >= -0.3) { i = 2; from = -0.3; }
    if (at >= 0.3) { i = 3; from = 0.3; }
    if (at >= 0.45) { i = 4; from = 0.45; }
    vec4 parts = numbers[230 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_46() {
    float at = v42, from = 0.03;
    int i = 0;
    if (at >= 0.03) { i = 1; from = 0.03; }
    if (at >= 0.1) { i = 2; from = 0.1; }
    if (at >= 0.15) { i = 3; from = 0.15; }
    int low = max(i - 1, 0), high = min(i, 2);
    vec2 ends = vec2(0.0);
    if (low == 0) ends.x = -0.06;
    if (high == 0) ends.y = -0.06;
    if (low == 1) ends.x = 0.01;
    if (high == 1) ends.y = 0.01;
    if (low == 2 || high == 2) { float value = spline_45(); if (low == 2) ends.x = value; if (high == 2) ends.y = value; }
    vec4 parts = numbers[235 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_47() {
    float at = v51, from = 2.0;
    int i = 0;
    if (at >= 2.0) { i = 1; from = 2.0; }
    if (at >= 3.0) { i = 2; from = 3.0; }
    int low = max(i - 1, 0), high = min(i, 1);
    vec2 ends = vec2(0.0);
    if (low == 0 || high == 0) { float value = spline_34(); if (low == 0) ends.x = value; if (high == 0) ends.y = value; }
    if (low == 1 || high == 1) { float value = spline_46(); if (low == 1) ends.x = value; if (high == 1) ends.y = value; }
    vec4 parts = numbers[239 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_48() {
    float at = v46, from = 4.0;
    int i = 0;
    if (at >= 4.0) { i = 1; from = 4.0; }
    if (at >= 5.0) { i = 2; from = 5.0; }
    int low = max(i - 1, 0), high = min(i, 1);
    vec2 ends = vec2(0.0);
    if (low == 0 || high == 0) { float value = spline_47(); if (low == 0) ends.x = value; if (high == 0) ends.y = value; }
    if (low == 1 || high == 1) { float value = spline_39(); if (low == 1) ends.x = value; if (high == 1) ends.y = value; }
    vec4 parts = numbers[242 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_49() {
    float at = v56, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    vec4 parts = numbers[245 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_50() {
    float at = v59, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    vec4 parts = numbers[247 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_51() {
    float at = v44, from = -0.04;
    int i = 0;
    if (at >= -0.04) { i = 1; from = -0.04; }
    if (at >= 0.04) { i = 2; from = 0.04; }
    int low = max(i - 1, 0), high = min(i, 1);
    vec2 ends = vec2(0.0);
    if (low == 0 || high == 0) { float value = spline_49(); if (low == 0) ends.x = value; if (high == 0) ends.y = value; }
    if (low == 1 || high == 1) { float value = spline_50(); if (low == 1) ends.x = value; if (high == 1) ends.y = value; }
    vec4 parts = numbers[249 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_52() {
    float at = v62, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    vec4 parts = numbers[252 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_53() {
    float at = v64, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    vec4 parts = numbers[254 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_54() {
    float at = v44, from = -0.02;
    int i = 0;
    if (at >= -0.02) { i = 1; from = -0.02; }
    if (at >= 0.04) { i = 2; from = 0.04; }
    int low = max(i - 1, 0), high = min(i, 1);
    vec2 ends = vec2(0.0);
    if (low == 0 || high == 0) { float value = spline_52(); if (low == 0) ends.x = value; if (high == 0) ends.y = value; }
    if (low == 1 || high == 1) { float value = spline_53(); if (low == 1) ends.x = value; if (high == 1) ends.y = value; }
    vec4 parts = numbers[256 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_55() {
    float at = v22, from = -0.02;
    int i = 0;
    if (at >= -0.02) { i = 1; from = -0.02; }
    if (at >= 0.04) { i = 2; from = 0.04; }
    int low = max(i - 1, 0), high = min(i, 1);
    vec2 ends = vec2(0.0);
    if (low == 0 || high == 0) { float value = spline_51(); if (low == 0) ends.x = value; if (high == 0) ends.y = value; }
    if (low == 1 || high == 1) { float value = spline_54(); if (low == 1) ends.x = value; if (high == 1) ends.y = value; }
    vec4 parts = numbers[259 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_56() {
    float at = v48, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    if (at >= 0.15) { i = 2; from = 0.15; }
    vec4 parts = numbers[262 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_57() {
    float at = v48, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    if (at >= 0.15) { i = 2; from = 0.15; }
    vec4 parts = numbers[265 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_58() {
    float at = v41, from = -0.5;
    int i = 0;
    if (at >= -0.5) { i = 1; from = -0.5; }
    if (at >= -0.4) { i = 2; from = -0.4; }
    if (at >= -0.3) { i = 3; from = -0.3; }
    if (at >= -0.1) { i = 4; from = -0.1; }
    if (at >= -0.03) { i = 5; from = -0.03; }
    if (at >= 0.03) { i = 6; from = 0.03; }
    if (at >= 0.1) { i = 7; from = 0.1; }
    if (at >= 0.3) { i = 8; from = 0.3; }
    if (at >= 0.4) { i = 9; from = 0.4; }
    if (at >= 0.5) { i = 10; from = 0.5; }
    int low = max(i - 1, 0), high = min(i, 9);
    vec2 ends = vec2(0.0);
    if (low == 0) ends.x = 0.13;
    if (high == 0) ends.y = 0.13;
    if (low == 1 || high == 1) { float value = spline_56(); if (low == 1) ends.x = value; if (high == 1) ends.y = value; }
    if (low == 2) ends.x = 0.05;
    if (high == 2) ends.y = 0.05;
    if (low == 3) ends.x = 0.01;
    if (high == 3) ends.y = 0.01;
    if (low == 4) ends.x = -0.06;
    if (high == 4) ends.y = -0.06;
    if (low == 5) ends.x = -0.06;
    if (high == 5) ends.y = -0.06;
    if (low == 6) ends.x = 0.01;
    if (high == 6) ends.y = 0.01;
    if (low == 7) ends.x = 0.05;
    if (high == 7) ends.y = 0.05;
    if (low == 8 || high == 8) { float value = spline_57(); if (low == 8) ends.x = value; if (high == 8) ends.y = value; }
    if (low == 9) ends.x = 0.17;
    if (high == 9) ends.y = 0.17;
    vec4 parts = numbers[268 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_59() {
    float at = v46, from = 4.0;
    int i = 0;
    if (at >= 4.0) { i = 1; from = 4.0; }
    if (at >= 5.0) { i = 2; from = 5.0; }
    int low = max(i - 1, 0), high = min(i, 1);
    vec2 ends = vec2(0.0);
    if (low == 0 || high == 0) { float value = spline_58(); if (low == 0) ends.x = value; if (high == 0) ends.y = value; }
    if (low == 1 || high == 1) { float value = spline_30(); if (low == 1) ends.x = value; if (high == 1) ends.y = value; }
    vec4 parts = numbers[279 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_60() {
    float at = v42, from = 0.03;
    int i = 0;
    if (at >= 0.03) { i = 1; from = 0.03; }
    if (at >= 0.1) { i = 2; from = 0.1; }
    if (at >= 0.3) { i = 3; from = 0.3; }
    if (at >= 0.4) { i = 4; from = 0.4; }
    if (at >= 0.55) { i = 5; from = 0.55; }
    vec4 parts = numbers[282 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_61() {
    float at = v42, from = 0.025;
    int i = 0;
    if (at >= 0.025) { i = 1; from = 0.025; }
    if (at >= 0.1) { i = 2; from = 0.1; }
    if (at >= 0.175) { i = 3; from = 0.175; }
    if (at >= 0.2) { i = 4; from = 0.2; }
    if (at >= 0.4) { i = 5; from = 0.4; }
    if (at >= 0.4) { i = 6; from = 0.4; }
    if (at >= 0.8) { i = 7; from = 0.8; }
    if (at >= 0.85) { i = 8; from = 0.85; }
    if (at >= 1.0) { i = 9; from = 1.0; }
    if (at >= 1.05) { i = 10; from = 1.05; }
    vec4 parts = numbers[288 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_62() {
    float at = v46, from = 4.0;
    int i = 0;
    if (at >= 4.0) { i = 1; from = 4.0; }
    if (at >= 5.0) { i = 2; from = 5.0; }
    int low = max(i - 1, 0), high = min(i, 1);
    vec2 ends = vec2(0.0);
    if (low == 0 || high == 0) { float value = spline_60(); if (low == 0) ends.x = value; if (high == 0) ends.y = value; }
    if (low == 1 || high == 1) { float value = spline_61(); if (low == 1) ends.x = value; if (high == 1) ends.y = value; }
    vec4 parts = numbers[299 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_63() {
    float at = v69, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    vec4 parts = numbers[302 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_64() {
    float at = v44, from = -0.1;
    int i = 0;
    if (at >= -0.1) { i = 1; from = -0.1; }
    if (at >= 0.0) { i = 2; from = 0.0; }
    if (at >= 0.1) { i = 3; from = 0.1; }
    int low = max(i - 1, 0), high = min(i, 2);
    vec2 ends = vec2(0.0);
    if (low == 0 || high == 0) { float value = spline_49(); if (low == 0) ends.x = value; if (high == 0) ends.y = value; }
    if (low == 1 || high == 1) { float value = spline_63(); if (low == 1) ends.x = value; if (high == 1) ends.y = value; }
    if (low == 2 || high == 2) { float value = spline_50(); if (low == 2) ends.x = value; if (high == 2) ends.y = value; }
    vec4 parts = numbers[304 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_65() {
    float at = v70, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    vec4 parts = numbers[308 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_66() {
    float at = v44, from = -0.1;
    int i = 0;
    if (at >= -0.1) { i = 1; from = -0.1; }
    if (at >= 0.0) { i = 2; from = 0.0; }
    if (at >= 0.1) { i = 3; from = 0.1; }
    int low = max(i - 1, 0), high = min(i, 2);
    vec2 ends = vec2(0.0);
    if (low == 0 || high == 0) { float value = spline_52(); if (low == 0) ends.x = value; if (high == 0) ends.y = value; }
    if (low == 1 || high == 1) { float value = spline_65(); if (low == 1) ends.x = value; if (high == 1) ends.y = value; }
    if (low == 2 || high == 2) { float value = spline_53(); if (low == 2) ends.x = value; if (high == 2) ends.y = value; }
    vec4 parts = numbers[310 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_67() {
    float at = v22, from = -0.02;
    int i = 0;
    if (at >= -0.02) { i = 1; from = -0.02; }
    if (at >= 0.04) { i = 2; from = 0.04; }
    int low = max(i - 1, 0), high = min(i, 1);
    vec2 ends = vec2(0.0);
    if (low == 0 || high == 0) { float value = spline_64(); if (low == 0) ends.x = value; if (high == 0) ends.y = value; }
    if (low == 1 || high == 1) { float value = spline_66(); if (low == 1) ends.x = value; if (high == 1) ends.y = value; }
    vec4 parts = numbers[314 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_68() {
    float at = v42, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    if (at >= 0.15) { i = 2; from = 0.15; }
    if (at >= 0.25) { i = 3; from = 0.25; }
    vec4 parts = numbers[317 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_69() {
    float at = v42, from = 0.03;
    int i = 0;
    if (at >= 0.03) { i = 1; from = 0.03; }
    if (at >= 0.1) { i = 2; from = 0.1; }
    vec4 parts = numbers[321 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_70() {
    float at = v40, from = 0.2;
    int i = 0;
    if (at >= 0.2) { i = 1; from = 0.2; }
    if (at >= 0.3) { i = 2; from = 0.3; }
    int low = max(i - 1, 0), high = min(i, 1);
    vec2 ends = vec2(0.0);
    if (low == 0 || high == 0) { float value = spline_68(); if (low == 0) ends.x = value; if (high == 0) ends.y = value; }
    if (low == 1 || high == 1) { float value = spline_69(); if (low == 1) ends.x = value; if (high == 1) ends.y = value; }
    vec4 parts = numbers[324 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_71() {
    float at = v42, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    if (at >= 0.15) { i = 2; from = 0.15; }
    if (at >= 0.3) { i = 3; from = 0.3; }
    vec4 parts = numbers[327 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_72() {
    float at = v42, from = 0.03;
    int i = 0;
    if (at >= 0.03) { i = 1; from = 0.03; }
    if (at >= 0.1) { i = 2; from = 0.1; }
    vec4 parts = numbers[331 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_73() {
    float at = v42, from = 0.38;
    int i = 0;
    if (at >= 0.38) { i = 1; from = 0.38; }
    if (at >= 0.45) { i = 2; from = 0.45; }
    vec4 parts = numbers[334 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_74() {
    float at = v40, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    if (at >= 0.15) { i = 2; from = 0.15; }
    if (at >= 0.3) { i = 3; from = 0.3; }
    if (at >= 0.375) { i = 4; from = 0.375; }
    if (at >= 0.4) { i = 5; from = 0.4; }
    if (at >= 0.95) { i = 6; from = 0.95; }
    if (at >= 1.075) { i = 7; from = 1.075; }
    int low = max(i - 1, 0), high = min(i, 6);
    vec2 ends = vec2(0.0);
    if (low == 0) ends.x = 0.65;
    if (high == 0) ends.y = 0.65;
    if (low == 1) ends.x = 0.425;
    if (high == 1) ends.y = 0.425;
    if (low == 2) ends.x = 0.33;
    if (high == 2) ends.y = 0.33;
    if (low == 3 || high == 3) { float value = spline_71(); if (low == 3) ends.x = value; if (high == 3) ends.y = value; }
    if (low == 4 || high == 4) { float value = spline_72(); if (low == 4) ends.x = value; if (high == 4) ends.y = value; }
    if (low == 5 || high == 5) { float value = spline_72(); if (low == 5) ends.x = value; if (high == 5) ends.y = value; }
    if (low == 6 || high == 6) { float value = spline_73(); if (low == 6) ends.x = value; if (high == 6) ends.y = value; }
    vec4 parts = numbers[337 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_75() {
    float at = v42, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    if (at >= 0.1) { i = 2; from = 0.1; }
    if (at >= 0.1667) { i = 3; from = 0.1667; }
    if (at >= 0.3) { i = 4; from = 0.3; }
    vec4 parts = numbers[345 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_76() {
    float at = v65, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    vec4 parts = numbers[350 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_77() {
    float at = v72, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    vec4 parts = numbers[352 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_78() {
    float at = v41, from = -0.65;
    int i = 0;
    if (at >= -0.65) { i = 1; from = -0.65; }
    if (at >= -0.6) { i = 2; from = -0.6; }
    if (at >= -0.4) { i = 3; from = -0.4; }
    if (at >= -0.32) { i = 4; from = -0.32; }
    if (at >= -0.2) { i = 5; from = -0.2; }
    if (at >= -0.13) { i = 6; from = -0.13; }
    if (at >= -0.07) { i = 7; from = -0.07; }
    if (at >= 0.0) { i = 8; from = 0.0; }
    if (at >= 0.07) { i = 9; from = 0.07; }
    if (at >= 0.13) { i = 10; from = 0.13; }
    if (at >= 0.2) { i = 11; from = 0.2; }
    if (at >= 0.32) { i = 12; from = 0.32; }
    if (at >= 0.4) { i = 13; from = 0.4; }
    if (at >= 0.6) { i = 14; from = 0.6; }
    if (at >= 0.65) { i = 15; from = 0.65; }
    vec4 parts = numbers[354 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_79() {
    float at = v41, from = -0.1;
    int i = 0;
    if (at >= -0.1) { i = 1; from = -0.1; }
    if (at >= 0.0) { i = 2; from = 0.0; }
    if (at >= 0.1) { i = 3; from = 0.1; }
    if (at >= 1.0) { i = 4; from = 1.0; }
    vec4 parts = numbers[370 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_80() {
    float at = v40, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    if (at >= 0.175) { i = 2; from = 0.175; }
    if (at >= 0.3) { i = 3; from = 0.3; }
    if (at >= 0.375) { i = 4; from = 0.375; }
    if (at >= 0.425) { i = 5; from = 0.425; }
    if (at >= 0.5) { i = 6; from = 0.5; }
    if (at >= 0.8) { i = 7; from = 0.8; }
    if (at >= 0.9) { i = 8; from = 0.9; }
    if (at >= 1.025) { i = 9; from = 1.025; }
    int low = max(i - 1, 0), high = min(i, 8);
    vec2 ends = vec2(0.0);
    if (low == 0) ends.x = 0.95;
    if (high == 0) ends.y = 0.95;
    if (low == 1) ends.x = 0.55;
    if (high == 1) ends.y = 0.55;
    if (low == 2) ends.x = 0.36;
    if (high == 2) ends.y = 0.36;
    if (low == 3 || high == 3) { float value = spline_75(); if (low == 3) ends.x = value; if (high == 3) ends.y = value; }
    if (low == 4 || high == 4) { float value = spline_76(); if (low == 4) ends.x = value; if (high == 4) ends.y = value; }
    if (low == 5 || high == 5) { float value = spline_77(); if (low == 5) ends.x = value; if (high == 5) ends.y = value; }
    if (low == 6 || high == 6) { float value = spline_77(); if (low == 6) ends.x = value; if (high == 6) ends.y = value; }
    if (low == 7 || high == 7) { float value = spline_78(); if (low == 7) ends.x = value; if (high == 7) ends.y = value; }
    if (low == 8 || high == 8) { float value = spline_79(); if (low == 8) ends.x = value; if (high == 8) ends.y = value; }
    vec4 parts = numbers[375 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_81() {
    float at = v42, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    if (at >= 0.1) { i = 2; from = 0.1; }
    if (at >= 0.1667) { i = 3; from = 0.1667; }
    if (at >= 0.3) { i = 4; from = 0.3; }
    vec4 parts = numbers[385 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_82() {
    float at = v41, from = -0.1;
    int i = 0;
    if (at >= -0.1) { i = 1; from = -0.1; }
    if (at >= 0.0) { i = 2; from = 0.0; }
    if (at >= 0.1) { i = 3; from = 0.1; }
    if (at >= 0.5) { i = 4; from = 0.5; }
    vec4 parts = numbers[390 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_83() {
    float at = v40, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    if (at >= 0.175) { i = 2; from = 0.175; }
    if (at >= 0.3) { i = 3; from = 0.3; }
    if (at >= 0.375) { i = 4; from = 0.375; }
    if (at >= 0.425) { i = 5; from = 0.425; }
    if (at >= 0.5) { i = 6; from = 0.5; }
    if (at >= 0.8) { i = 7; from = 0.8; }
    if (at >= 0.9) { i = 8; from = 0.9; }
    if (at >= 1.025) { i = 9; from = 1.025; }
    int low = max(i - 1, 0), high = min(i, 8);
    vec2 ends = vec2(0.0);
    if (low == 0) ends.x = 1.1;
    if (high == 0) ends.y = 1.1;
    if (low == 1) ends.x = 0.65;
    if (high == 1) ends.y = 0.65;
    if (low == 2) ends.x = 0.38;
    if (high == 2) ends.y = 0.38;
    if (low == 3 || high == 3) { float value = spline_81(); if (low == 3) ends.x = value; if (high == 3) ends.y = value; }
    if (low == 4 || high == 4) { float value = spline_76(); if (low == 4) ends.x = value; if (high == 4) ends.y = value; }
    if (low == 5 || high == 5) { float value = spline_77(); if (low == 5) ends.x = value; if (high == 5) ends.y = value; }
    if (low == 6 || high == 6) { float value = spline_77(); if (low == 6) ends.x = value; if (high == 6) ends.y = value; }
    if (low == 7 || high == 7) { float value = spline_78(); if (low == 7) ends.x = value; if (high == 7) ends.y = value; }
    if (low == 8 || high == 8) { float value = spline_82(); if (low == 8) ends.x = value; if (high == 8) ends.y = value; }
    vec4 parts = numbers[395 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_84() {
    float at = v12, from = -0.45;
    int i = 0;
    if (at >= -0.45) { i = 1; from = -0.45; }
    if (at >= -0.35) { i = 2; from = -0.35; }
    if (at >= -0.195) { i = 3; from = -0.195; }
    if (at >= -0.155) { i = 4; from = -0.155; }
    if (at >= 0.0) { i = 5; from = 0.0; }
    if (at >= 0.1) { i = 6; from = 0.1; }
    if (at >= 0.8) { i = 7; from = 0.8; }
    int low = max(i - 1, 0), high = min(i, 6);
    vec2 ends = vec2(0.0);
    if (low == 0 || high == 0) { float value = spline_4(); if (low == 0) ends.x = value; if (high == 0) ends.y = value; }
    if (low == 1 || high == 1) { float value = spline_6(); if (low == 1) ends.x = value; if (high == 1) ends.y = value; }
    if (low == 2) ends.x = -0.14;
    if (high == 2) ends.y = -0.14;
    if (low == 3 || high == 3) { float value = spline_70(); if (low == 3) ends.x = value; if (high == 3) ends.y = value; }
    if (low == 4 || high == 4) { float value = spline_74(); if (low == 4) ends.x = value; if (high == 4) ends.y = value; }
    if (low == 5 || high == 5) { float value = spline_80(); if (low == 5) ends.x = value; if (high == 5) ends.y = value; }
    if (low == 6 || high == 6) { float value = spline_83(); if (low == 6) ends.x = value; if (high == 6) ends.y = value; }
    vec4 parts = numbers[405 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float depth(ivec2 place) {
    vec3 here = vec3(place.x, 63, place.y), column = vec3(place.x & ~3, 0, place.y & ~3);
    float sums[16];
    for (int n = 0; n < 16; n++) {
        vec4 what = numbers[435 + n];
        sums[n] = flat_noise(int(what.x), int(what.y), (n < 16 ? column : here).xz + what.zw);
    }
    v0 = 0.5078125;
    v1 = 0.0;
    v2 = 1.0;
    v3 = spline_0();
    v4 = sums[0];
    v5 = v3 * v4;
    v6 = v5 * 1.0 + 1.0;
    v7 = min(max(v6, 0.0), 1.0);
    v8 = sums[1];
    v9 = abs(v8);
    v10 = spline_1();
    v11 = v10 * 1.0 + -0.8;
    v12 = min(max(v11, -64.0), 0.4);
    v13 = v12 >= -1.0 && v12 < -0.5 ? v2 : v1;
    v14 = sums[2];
    v15 = sums[3];
    v16 = max(v14, v15);
    v17 = v16 * 1.0 + 0.05;
    v18 = spline_2();
    v19 = v17 * v18;
    v20 = v19 * 1.0 + -0.7;
    v21 = sums[4];
    v22 = spline_3();
    v23 = -0.45;
    v24 = -0.22;
    v25 = -0.55;
    v26 = v20 >= -64.0 && v20 < -0.4 ? v22 : v25;
    v27 = sums[5];
    v28 = v27 * 1.2 + 0.0;
    v29 = min(max(v28, -0.95), 0.95);
    v30 = v29 * v29 * v29;
    v31 = v30 * 0.3 + 0.0;
    v32 = v29 + v31;
    v33 = abs(v32);
    v34 = v33 * 1.0 + -0.666;
    v35 = abs(v34);
    v36 = v35 * -3.0 + 0.999;
    v37 = spline_15();
    v38 = v13 * v37;
    v39 = v13 * -1.0 + 1.0;
    v40 = abs(v22);
    v41 = sums[6];
    v42 = abs(v41);
    v43 = sums[7];
    v44 = v43 * 1.0 + 0.1;
    v45 = sums[8];
    v46 = spline_16();
    v47 = sums[9];
    v48 = abs(v47);
    v49 = spline_19();
    v50 = sums[10];
    v51 = spline_20();
    v52 = spline_21();
    v53 = spline_22();
    v54 = sums[11];
    v55 = abs(v54);
    v56 = spline_31();
    v57 = sums[12];
    v58 = abs(v57);
    v59 = spline_40();
    v60 = sums[13];
    v61 = abs(v60);
    v62 = spline_44();
    v63 = sums[14];
    v64 = spline_48();
    v65 = spline_55();
    v66 = sums[15];
    v67 = v66 * 0.4 + 1.2;
    v68 = min(max(v67, 0.8), 1.6);
    v69 = spline_59();
    v70 = spline_62();
    v71 = spline_67();
    v72 = v68 * v71;
    v73 = spline_84();
    v74 = 1.125;
    v75 = v73 >= 0.0 && v73 < 64.0 ? v74 : v2;
    v76 = v75 * v73;
    v77 = v39 * v76;
    v78 = v38 + v77;
    v79 = min(max(v78, -0.6942), 1.872);
    v80 = v79 * 1.0 + -0.50375;
    v81 = v80 * v7;
    v82 = v0 + v81;
    v83 = 63.0;
    v84 = 0.8;
    v85 = 1.3;
    v86 = v83 >= 32.0 && v83 < 2048.0 ? v84 : v85;
    v87 = min(v82, v86);
    return v87;
}

int estimate(ivec2 place) {
    float at = depth(place);
    int low = 0, high = 94;
    while (low < high) {
        int middle = (low + high) / 2;
        if (numbers[1241 + middle].x <= at) low = middle + 1; else high = middle;
    }
    vec2 from = numbers[1241 + max(low - 1, 0)].xy;
    if (low == 0 || low == 94) return int(from.y);
    vec2 to = numbers[1241 + low].xy;
    return int(mix(from.y, to.y, (at - from.x) / (to.x - from.x)));
}

int ground(int cell) { return int(heights[cell >> 1] >> ((cell & 1) << 4) & 32767u) - 8192; }
int sides_of(Probe probe) { return probe.what.x == 5 ? 0 : probe.cells.w == 0 && (probe.what.x == 3 || probe.what.x == 4) ? 3 : 1; }
int cell_of(int number) { return (number / 15 * 2 - 14) * columns + number % 15 * 2 - 14; }
void take(int number) {
    if (most_close != 0u && (close[list + 1u + uint(number >> 5)] >> (number & 31) & 1u) == 0u) return;
    uint slot = atomicAdd(left, 1u);
    moves[0][slot] = number;
    scores[0][slot] = 0.0;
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
    if (most_close != 0u) {
        // Only for what the fine sieve left.
        list = seed * 9u;
        if (seed >= min(left_seeds, most_close)) return;
        seed = close[list] & 65535u;
    }
    if (seed >= seed_count()) return;
    start = seed * 768u;
    
    fetch(thread);
    for (uint i = thread; i < 1024u; i += 128u) heights[i] = 0u;
    float possible = 1.0;
    if (thread == 0u) { left = 0u; best = 0u; queued = 0u; }
    barrier();
    for (int i = int(thread); i < 225; i += 128) take(i);
    barrier();
    uint alive = left;
    barrier();
    if (thread == 0u) left = 0u;
    barrier();
    int now = 0;
    // The heights for all probes before this one are known, for every move that is left.
    int ready = 0;
    for (int p = 0; p < probe_count; p++) {
        Probe probe = probes[p];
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
                for (int more = 0; more < 12 && ready < probe_count && asked < full; more++) {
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
        float hope = possible * mix(needed, 1.0, 0.5);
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
            if (score + hope > needed) {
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
        if (slot < most_results) results[slot] = uvec4(seed_at(seed), best & 255u, best >> 8, score_at(seed) << 16 | (most_close == 0u ? 0u : close[list] >> 16));
    }
}
