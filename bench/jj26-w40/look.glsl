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
layout(std140, binding = 0) uniform Numbers { vec4 numbers[1119]; };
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
uint four(int octave, int index) { return shuffled[start + 6144u + uint(octave * 196 + index)]; }
// Where each of them starts is needed every time, and is only a few numbers.
shared vec4 offsets[8];
shared uint corners[1536];
uvec2 window(int at) { return uvec2(shuffled[start + uint(at * 2)], shuffled[start + uint(at * 2 + 1)]); }
void unpack_corners(uint thread);
void fetch(uint thread) {
    for (uint i = thread; i < 8u; i += 128u) {
        uint at = start + 6144u + i * 196u + 192u;
        offsets[i] = uintBitsToFloat(uvec4(shuffled[at], shuffled[at + 1u], shuffled[at + 2u], shuffled[at + 3u]));
    }
    barrier();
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
    for (uint i = thread; i < 1536u; i += 128u) {
        vec4 two = numbers[257 + int(i >> 1)];
        ivec2 what = ivec2((i & 1u) == 0u ? two.xy : two.zw);
        ivec2 all = ivec2(window(what.x >> 3)) >> ((what.x & 7) << 2);
        vec2 height = uintBitsToFloat(window(what.y));
        corners[i] = pack_corner(way(all.x) * vec3(1.0, height.x, 1.0) * (1.0 - height.y) + way(all.y) * vec3(1.0, height.x - 1.0, 1.0) * height.y);
    }
}
Window window_of(int code, int corners_at, vec2 place) {
    int first = code >> 7, cells = code & 63;
    place += uintBitsToFloat(window(first));
    vec2 cell = floor(place);
    if (!false || cells != 0) cell = clamp(cell, 0.0, float(cells - 1));
    ivec2 c = ivec2(cell);
    if (true && (!true || (code & 64) != 0)) {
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
        sum += layer.y * (layer.w >= 0.0 ? window_perlin(int(layer.w), int(layer.z), p * layer.x) : flat_perlin(int(layer.z), p * layer.x));
    }
    return sum;
}
vec3 sloped_noise(int first, int end, vec2 p) {
    vec3 sum = vec3(0.0);
    for (int i = first; i < end; i++) {
        vec4 layer = numbers[i];
        sum += layer.y * vec3(1.0, layer.xx) * (layer.w >= 0.0 ? sloped_window(int(layer.w), int(layer.z), p * layer.x) : sloped_perlin(int(layer.z), p * layer.x));
    }
    return sum;
}
float rarity(float value, bool wide) {
    return wide ? (value < -0.75 ? 0.5 : value < -0.5 ? 0.75 : value < 0.5 ? 1.0 : value < 0.75 ? 2.0 : 3.0)
        : (value < -0.5 ? 0.75 : value < 0.0 ? 1.0 : value < 0.5 ? 1.5 : 2.0);
}

float v0, v1, v2, v3, v4, v5, v6, v7, v8, v9, v10, v11, v12, v13, v14, v15, v16, v17, v18, v19, v20, v21, v22, v23, v24, v25, v26, v27, v28, v29, v30, v31, v32, v33, v34, v35, v36, v37, v38, v39, v40, v41, v42, v43, v44, v45, v46, v47, v48, v49, v50, v51, v52, v53, v54, v55, v56, v57, v58, v59, v60, v61, v62, v63, v64, v65, v66, v67, v68, v69, v70, v71, v72, v73, v74, v75, v76, v77, v78, v79, v80, v81, v82, v83, v84, v85, v86;
float spline_0() {
    float at = v29, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    if (at >= 0.1) { i = 2; from = 0.1; }
    if (at >= 0.2) { i = 3; from = 0.2; }
    if (at >= 0.3) { i = 4; from = 0.3; }
    if (at >= 0.4) { i = 5; from = 0.4; }
    if (at >= 0.5) { i = 6; from = 0.5; }
    if (at >= 0.6) { i = 7; from = 0.6; }
    if (at >= 0.7) { i = 8; from = 0.7; }
    if (at >= 0.8) { i = 9; from = 0.8; }
    if (at >= 0.9) { i = 10; from = 0.9; }
    if (at >= 1.0) { i = 11; from = 1.0; }
    if (at >= 2.0) { i = 12; from = 2.0; }
    if (at >= 3.0) { i = 13; from = 3.0; }
    if (at >= 4.0) { i = 14; from = 4.0; }
    if (at >= 5.0) { i = 15; from = 5.0; }
    if (at >= 6.0) { i = 16; from = 6.0; }
    if (at >= 7.0) { i = 17; from = 7.0; }
    if (at >= 8.0) { i = 18; from = 8.0; }
    if (at >= 9.0) { i = 19; from = 9.0; }
    if (at >= 10.0) { i = 20; from = 10.0; }
    vec4 parts = numbers[0 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_1() {
    float at = v31, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    if (at >= 0.05) { i = 2; from = 0.05; }
    if (at >= 0.1) { i = 3; from = 0.1; }
    if (at >= 0.2) { i = 4; from = 0.2; }
    if (at >= 0.3) { i = 5; from = 0.3; }
    if (at >= 0.4) { i = 6; from = 0.4; }
    if (at >= 0.5) { i = 7; from = 0.5; }
    if (at >= 0.6) { i = 8; from = 0.6; }
    if (at >= 0.7) { i = 9; from = 0.7; }
    if (at >= 0.8) { i = 10; from = 0.8; }
    if (at >= 0.9) { i = 11; from = 0.9; }
    if (at >= 1.0) { i = 12; from = 1.0; }
    if (at >= 1.1) { i = 13; from = 1.1; }
    if (at >= 1.2) { i = 14; from = 1.2; }
    if (at >= 1.3) { i = 15; from = 1.3; }
    if (at >= 1.4) { i = 16; from = 1.4; }
    if (at >= 1.5) { i = 17; from = 1.5; }
    vec4 parts = numbers[21 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_2() {
    float at = v19, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    vec4 parts = numbers[39 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_3() {
    float at = v34, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    vec4 parts = numbers[41 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_4() {
    float at = v19, from = -0.2;
    int i = 0;
    if (at >= -0.2) { i = 1; from = -0.2; }
    if (at >= 0.2) { i = 2; from = 0.2; }
    int low = max(i - 1, 0), high = min(i, 1);
    vec2 ends = vec2(0.0);
    if (low == 0 || high == 0) { float value = spline_2(); if (low == 0) ends.x = value; if (high == 0) ends.y = value; }
    if (low == 1 || high == 1) { float value = spline_3(); if (low == 1) ends.x = value; if (high == 1) ends.y = value; }
    vec4 parts = numbers[43 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_5() {
    float at = v38, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    vec4 parts = numbers[46 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_6() {
    float at = v38, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    vec4 parts = numbers[48 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_7() {
    float at = v37, from = -0.3;
    int i = 0;
    if (at >= -0.3) { i = 1; from = -0.3; }
    if (at >= 0.3) { i = 2; from = 0.3; }
    int low = max(i - 1, 0), high = min(i, 1);
    vec2 ends = vec2(0.0);
    if (low == 0 || high == 0) { float value = spline_5(); if (low == 0) ends.x = value; if (high == 0) ends.y = value; }
    if (low == 1 || high == 1) { float value = spline_6(); if (low == 1) ends.x = value; if (high == 1) ends.y = value; }
    vec4 parts = numbers[50 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_8() {
    float at = v44, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    vec4 parts = numbers[53 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_9() {
    float at = v44, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    vec4 parts = numbers[55 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_10() {
    float at = v19, from = -0.3;
    int i = 0;
    if (at >= -0.3) { i = 1; from = -0.3; }
    if (at >= 0.3) { i = 2; from = 0.3; }
    int low = max(i - 1, 0), high = min(i, 1);
    vec2 ends = vec2(0.0);
    if (low == 0 || high == 0) { float value = spline_8(); if (low == 0) ends.x = value; if (high == 0) ends.y = value; }
    if (low == 1 || high == 1) { float value = spline_9(); if (low == 1) ends.x = value; if (high == 1) ends.y = value; }
    vec4 parts = numbers[57 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_11() {
    float at = v59, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    if (at >= 0.05) { i = 2; from = 0.05; }
    if (at >= 0.1) { i = 3; from = 0.1; }
    if (at >= 0.2) { i = 4; from = 0.2; }
    if (at >= 0.3) { i = 5; from = 0.3; }
    if (at >= 0.4) { i = 6; from = 0.4; }
    if (at >= 0.5) { i = 7; from = 0.5; }
    if (at >= 0.6) { i = 8; from = 0.6; }
    if (at >= 0.7) { i = 9; from = 0.7; }
    if (at >= 0.8) { i = 10; from = 0.8; }
    if (at >= 0.9) { i = 11; from = 0.9; }
    if (at >= 1.0) { i = 12; from = 1.0; }
    if (at >= 1.1) { i = 13; from = 1.1; }
    if (at >= 1.2) { i = 14; from = 1.2; }
    if (at >= 1.3) { i = 15; from = 1.3; }
    if (at >= 1.4) { i = 16; from = 1.4; }
    if (at >= 1.5) { i = 17; from = 1.5; }
    vec4 parts = numbers[60 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_12() {
    float at = v63, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    vec4 parts = numbers[78 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_13() {
    float at = v63, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    vec4 parts = numbers[80 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_14() {
    float at = v50, from = -0.3;
    int i = 0;
    if (at >= -0.3) { i = 1; from = -0.3; }
    if (at >= 0.3) { i = 2; from = 0.3; }
    int low = max(i - 1, 0), high = min(i, 1);
    vec2 ends = vec2(0.0);
    if (low == 0 || high == 0) { float value = spline_12(); if (low == 0) ends.x = value; if (high == 0) ends.y = value; }
    if (low == 1 || high == 1) { float value = spline_13(); if (low == 1) ends.x = value; if (high == 1) ends.y = value; }
    vec4 parts = numbers[82 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_15() {
    float at = v78, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    if (at >= 0.05) { i = 2; from = 0.05; }
    if (at >= 0.1) { i = 3; from = 0.1; }
    if (at >= 0.2) { i = 4; from = 0.2; }
    if (at >= 0.3) { i = 5; from = 0.3; }
    if (at >= 0.4) { i = 6; from = 0.4; }
    if (at >= 0.5) { i = 7; from = 0.5; }
    if (at >= 0.6) { i = 8; from = 0.6; }
    if (at >= 0.7) { i = 9; from = 0.7; }
    if (at >= 0.8) { i = 10; from = 0.8; }
    if (at >= 0.9) { i = 11; from = 0.9; }
    if (at >= 1.0) { i = 12; from = 1.0; }
    if (at >= 1.1) { i = 13; from = 1.1; }
    if (at >= 1.2) { i = 14; from = 1.2; }
    if (at >= 1.3) { i = 15; from = 1.3; }
    if (at >= 1.4) { i = 16; from = 1.4; }
    if (at >= 1.5) { i = 17; from = 1.5; }
    vec4 parts = numbers[85 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_16() {
    float at = v82, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    vec4 parts = numbers[103 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_17() {
    float at = v82, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    vec4 parts = numbers[105 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_18() {
    float at = v69, from = -0.3;
    int i = 0;
    if (at >= -0.3) { i = 1; from = -0.3; }
    if (at >= 0.3) { i = 2; from = 0.3; }
    int low = max(i - 1, 0), high = min(i, 1);
    vec2 ends = vec2(0.0);
    if (low == 0 || high == 0) { float value = spline_16(); if (low == 0) ends.x = value; if (high == 0) ends.y = value; }
    if (low == 1 || high == 1) { float value = spline_17(); if (low == 1) ends.x = value; if (high == 1) ends.y = value; }
    vec4 parts = numbers[107 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_19() {
    float at = v11, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    vec4 parts = numbers[110 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_20() {
    float at = v3, from = 0.25;
    int i = 0;
    if (at >= 0.25) { i = 1; from = 0.25; }
    if (at >= 0.3) { i = 2; from = 0.3; }
    int low = max(i - 1, 0), high = min(i, 1);
    vec2 ends = vec2(0.0);
    if (low == 0) ends.x = -0.9;
    if (high == 0) ends.y = -0.9;
    if (low == 1 || high == 1) { float value = spline_19(); if (low == 1) ends.x = value; if (high == 1) ends.y = value; }
    vec4 parts = numbers[112 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_21() {
    float at = v16, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    vec4 parts = numbers[115 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_22() {
    float at = v3, from = 0.25;
    int i = 0;
    if (at >= 0.25) { i = 1; from = 0.25; }
    if (at >= 0.3) { i = 2; from = 0.3; }
    int low = max(i - 1, 0), high = min(i, 1);
    vec2 ends = vec2(0.0);
    if (low == 0 || high == 0) { float value = spline_21(); if (low == 0) ends.x = value; if (high == 0) ends.y = value; }
    if (low == 1 || high == 1) { float value = spline_19(); if (low == 1) ends.x = value; if (high == 1) ends.y = value; }
    vec4 parts = numbers[117 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_23() {
    float at = v41, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    vec4 parts = numbers[120 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_24() {
    float at = v3, from = 0.2;
    int i = 0;
    if (at >= 0.2) { i = 1; from = 0.2; }
    if (at >= 0.25) { i = 2; from = 0.25; }
    if (at >= 0.3) { i = 3; from = 0.3; }
    int low = max(i - 1, 0), high = min(i, 2);
    vec2 ends = vec2(0.0);
    if (low == 0 || high == 0) { float value = spline_23(); if (low == 0) ends.x = value; if (high == 0) ends.y = value; }
    if (low == 1 || high == 1) { float value = spline_21(); if (low == 1) ends.x = value; if (high == 1) ends.y = value; }
    if (low == 2 || high == 2) { float value = spline_19(); if (low == 2) ends.x = value; if (high == 2) ends.y = value; }
    vec4 parts = numbers[122 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_25() {
    float at = v47, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    vec4 parts = numbers[126 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_26() {
    float at = v3, from = 0.15;
    int i = 0;
    if (at >= 0.15) { i = 1; from = 0.15; }
    if (at >= 0.2) { i = 2; from = 0.2; }
    if (at >= 0.25) { i = 3; from = 0.25; }
    if (at >= 0.3) { i = 4; from = 0.3; }
    int low = max(i - 1, 0), high = min(i, 3);
    vec2 ends = vec2(0.0);
    if (low == 0 || high == 0) { float value = spline_25(); if (low == 0) ends.x = value; if (high == 0) ends.y = value; }
    if (low == 1 || high == 1) { float value = spline_23(); if (low == 1) ends.x = value; if (high == 1) ends.y = value; }
    if (low == 2 || high == 2) { float value = spline_21(); if (low == 2) ends.x = value; if (high == 2) ends.y = value; }
    if (low == 3 || high == 3) { float value = spline_19(); if (low == 3) ends.x = value; if (high == 3) ends.y = value; }
    vec4 parts = numbers[128 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_27() {
    float at = v66, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    vec4 parts = numbers[133 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_28() {
    float at = v3, from = 0.1;
    int i = 0;
    if (at >= 0.1) { i = 1; from = 0.1; }
    if (at >= 0.15) { i = 2; from = 0.15; }
    if (at >= 0.2) { i = 3; from = 0.2; }
    if (at >= 0.25) { i = 4; from = 0.25; }
    if (at >= 0.3) { i = 5; from = 0.3; }
    int low = max(i - 1, 0), high = min(i, 4);
    vec2 ends = vec2(0.0);
    if (low == 0 || high == 0) { float value = spline_27(); if (low == 0) ends.x = value; if (high == 0) ends.y = value; }
    if (low == 1 || high == 1) { float value = spline_25(); if (low == 1) ends.x = value; if (high == 1) ends.y = value; }
    if (low == 2 || high == 2) { float value = spline_23(); if (low == 2) ends.x = value; if (high == 2) ends.y = value; }
    if (low == 3 || high == 3) { float value = spline_21(); if (low == 3) ends.x = value; if (high == 3) ends.y = value; }
    if (low == 4 || high == 4) { float value = spline_19(); if (low == 4) ends.x = value; if (high == 4) ends.y = value; }
    vec4 parts = numbers[135 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_29() {
    float at = v85, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    vec4 parts = numbers[141 + i];
    float t = at - from;
    return ((parts.w * t + parts.z) * t + parts.y) * t + parts.x;
}
float spline_30() {
    float at = v3, from = 0.05;
    int i = 0;
    if (at >= 0.05) { i = 1; from = 0.05; }
    if (at >= 0.1) { i = 2; from = 0.1; }
    if (at >= 0.15) { i = 3; from = 0.15; }
    if (at >= 0.2) { i = 4; from = 0.2; }
    if (at >= 0.25) { i = 5; from = 0.25; }
    if (at >= 0.3) { i = 6; from = 0.3; }
    int low = max(i - 1, 0), high = min(i, 5);
    vec2 ends = vec2(0.0);
    if (low == 0 || high == 0) { float value = spline_29(); if (low == 0) ends.x = value; if (high == 0) ends.y = value; }
    if (low == 1 || high == 1) { float value = spline_27(); if (low == 1) ends.x = value; if (high == 1) ends.y = value; }
    if (low == 2 || high == 2) { float value = spline_25(); if (low == 2) ends.x = value; if (high == 2) ends.y = value; }
    if (low == 3 || high == 3) { float value = spline_23(); if (low == 3) ends.x = value; if (high == 3) ends.y = value; }
    if (low == 4 || high == 4) { float value = spline_21(); if (low == 4) ends.x = value; if (high == 4) ends.y = value; }
    if (low == 5 || high == 5) { float value = spline_19(); if (low == 5) ends.x = value; if (high == 5) ends.y = value; }
    vec4 parts = numbers[143 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float spline_31() {
    float at = v1, from = 0.0;
    int i = 0;
    if (at >= 0.0) { i = 1; from = 0.0; }
    if (at >= 0.1) { i = 2; from = 0.1; }
    if (at >= 0.15) { i = 3; from = 0.15; }
    if (at >= 0.2) { i = 4; from = 0.2; }
    if (at >= 0.25) { i = 5; from = 0.25; }
    if (at >= 0.3) { i = 6; from = 0.3; }
    int low = max(i - 1, 0), high = min(i, 5);
    vec2 ends = vec2(0.0);
    if (low == 0 || high == 0) { float value = spline_20(); if (low == 0) ends.x = value; if (high == 0) ends.y = value; }
    if (low == 1 || high == 1) { float value = spline_22(); if (low == 1) ends.x = value; if (high == 1) ends.y = value; }
    if (low == 2 || high == 2) { float value = spline_24(); if (low == 2) ends.x = value; if (high == 2) ends.y = value; }
    if (low == 3 || high == 3) { float value = spline_26(); if (low == 3) ends.x = value; if (high == 3) ends.y = value; }
    if (low == 4 || high == 4) { float value = spline_28(); if (low == 4) ends.x = value; if (high == 4) ends.y = value; }
    if (low == 5 || high == 5) { float value = spline_30(); if (low == 5) ends.x = value; if (high == 5) ends.y = value; }
    vec4 parts = numbers[150 + i];
    float far = at - from, t = far * parts.x;
    return mix(ends.x, ends.y, t * t * (3.0 - 2.0 * t)) + t * (1.0 - t) * ((1.0 - t) * parts.y - t * parts.z) + far * parts.w;
}
float depth(ivec2 place) {
    vec3 here = vec3(place.x, 63, place.y), column = vec3(place.x & ~3, 0, place.y & ~3);
    float sums[15];
    for (int n = 0; n < 15; n++) {
        vec4 what = numbers[239 + n];
        sums[n] = flat_noise(int(what.x), int(what.y), (n < 15 ? column : here).xz + what.zw);
    }
    vec3 slopes[3];
    for (int n = 0; n < 3; n++) {
        vec4 what = numbers[254 + n];
        slopes[n] = sloped_noise(int(what.x), int(what.y), (n < 3 ? column : here).xz + what.zw);
    }
    v0 = sums[0];
    v1 = abs(v0);
    v2 = sums[1];
    v3 = abs(v2);
    v4 = sums[2];
    v5 = v4 * 0.09 + -0.93;
    v6 = sums[3];
    v7 = v6 * 0.05 + 0.0;
    v8 = sums[4];
    v9 = v8 * 0.015 + 0.0;
    v10 = v7 + v9;
    v11 = v5 + v10;
    v12 = sums[5];
    v13 = v12 * 0.1 + -0.8;
    v14 = sums[6];
    v15 = v14 * 0.015 + 0.0;
    v16 = v13 + v15;
    v17 = sums[7];
    v18 = v17 * 0.25 + -0.5;
    v19 = slopes[0].x;
    v20 = 1.0;
    v21 = slopes[0].x + slopes[0].y * 4.0 + slopes[0].z * 0.0;
    v22 = v19 * -1.0 + 0.0;
    v23 = v21 + v22;
    v24 = v23 * v23;
    v25 = slopes[0].x + slopes[0].y * 0.0 + slopes[0].z * 4.0;
    v26 = v25 + v22;
    v27 = v26 * v26;
    v28 = v24 + v27;
    v29 = v28 * 10000.0 + 0.0;
    v30 = spline_0();
    v31 = v30 * 0.8 + 0.0;
    v32 = spline_1();
    v33 = v32 * 0.3 + 0.0;
    v34 = v19 * v33;
    v35 = spline_4();
    v36 = v35 * 0.2 + 0.0;
    v37 = sums[8];
    v38 = sums[9];
    v39 = spline_7();
    v40 = v36 + v39;
    v41 = v18 + v40;
    v42 = v4 * 0.4 + -0.2;
    v43 = v35 * 0.3 + 0.0;
    v44 = sums[10];
    v45 = spline_10();
    v46 = v43 + v45;
    v47 = v42 + v46;
    v48 = sums[11];
    v49 = v48 * 0.2 + 0.0;
    v50 = slopes[1].x;
    v51 = slopes[1].x + slopes[1].y * 9.090909 + slopes[1].z * 0.0;
    v52 = v50 * -1.0 + 0.0;
    v53 = v51 + v52;
    v54 = v53 * v53;
    v55 = slopes[1].x + slopes[1].y * 0.0 + slopes[1].z * 9.090909;
    v56 = v55 + v52;
    v57 = v56 * v56;
    v58 = v54 + v57;
    v59 = v58 * 1000.0 + 0.0;
    v60 = spline_11();
    v61 = v50 * v60;
    v62 = v61 * 0.7 + 0.0;
    v63 = sums[12];
    v64 = spline_14();
    v65 = v62 + v64;
    v66 = v49 + v65;
    v67 = sums[13];
    v68 = v67 * 0.2 + 0.2;
    v69 = slopes[2].x;
    v70 = slopes[2].x + slopes[2].y * 8.333333 + slopes[2].z * 0.0;
    v71 = v69 * -1.0 + 0.0;
    v72 = v70 + v71;
    v73 = v72 * v72;
    v74 = slopes[2].x + slopes[2].y * 0.0 + slopes[2].z * 8.333333;
    v75 = v74 + v71;
    v76 = v75 * v75;
    v77 = v73 + v76;
    v78 = v77 * 1000.0 + 0.0;
    v79 = spline_15();
    v80 = v69 * v79;
    v81 = v80 * 0.9 + 0.0;
    v82 = sums[14];
    v83 = spline_18();
    v84 = v81 + v83;
    v85 = v68 + v84;
    v86 = spline_31();
    return v86;
}

int estimate(ivec2 place) {
    float at = depth(place);
    int low = 0, high = 94;
    while (low < high) {
        int middle = (low + high) / 2;
        if (numbers[1025 + middle].x <= at) low = middle + 1; else high = middle;
    }
    vec2 from = numbers[1025 + max(low - 1, 0)].xy;
    if (low == 0 || low == 94) return int(from.y);
    vec2 to = numbers[1025 + low].xy;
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
    start = seed * 7712u;
    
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
