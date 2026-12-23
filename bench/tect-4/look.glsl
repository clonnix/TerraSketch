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
layout(std140, binding = 0) uniform Numbers { vec4 numbers[431]; };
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
// The tables stay where they are. A copy in the fast memory would leave less of it for other seeds.
uint four(int octave, int index) { return shuffled[start + uint(octave * 196 + index)]; }
// Where each of them starts is needed every time, and is only a few numbers.
shared vec4 offsets[20];
void fetch_offsets(uint thread) {
    for (uint i = thread; i < 20u; i += 128u) {
        uint at = start + i * 196u + 192u;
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
float bend(float at, float from, float to, float a, float b, float slope_a, float slope_b) {
    float width = to - from;
    float t = (at - from) / width;
    return mix(a, b, t) + t * (1.0 - t) * mix(slope_a * width - (b - a), (b - a) - slope_b * width, t);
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
// The octaves of a noise: the frequency and the weight of each, and where its table is.
float flat_noise(int first, int end, vec2 p) {
    float sum = 0.0;
    for (int i = first; i < end; i++) {
        vec3 layer = numbers[i].xyz;
        sum += layer.y * flat_perlin(int(layer.z), p * layer.x);
    }
    return sum;
}
vec3 sloped_noise(int first, int end, vec2 p) {
    vec3 sum = vec3(0.0);
    for (int i = first; i < end; i++) {
        vec3 layer = numbers[i].xyz;
        sum += layer.y * vec3(1.0, layer.xx) * sloped_perlin(int(layer.z), p * layer.x);
    }
    return sum;
}
float rarity(float value, bool wide) {
    return wide ? (value < -0.75 ? 0.5 : value < -0.5 ? 0.75 : value < 0.5 ? 1.0 : value < 0.75 ? 2.0 : 3.0)
        : (value < -0.5 ? 0.75 : value < 0.0 ? 1.0 : value < 0.5 ? 1.5 : 2.0);
}

float v0, v1, v2, v3, v4, v5, v6, v7, v8, v9, v10, v11, v12, v13, v14, v15, v16, v17, v18, v19, v20, v21, v22, v23, v24, v25, v26, v27, v28, v29, v30, v31, v32, v33, v34, v35, v36, v37, v38, v39, v40, v41, v42, v43, v44, v45, v46, v47, v48, v49, v50, v51, v52, v53, v54, v55, v56, v57, v58, v59, v60, v61, v62, v63, v64, v65, v66, v67, v68, v69, v70, v71, v72, v73, v74, v75, v76, v77, v78, v79, v80, v81, v82, v83, v84, v85, v86, v87;
float spline_0() {
    float at = v2;
    int i = -1;
    while (i < 3 && numbers[0 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 3);
    vec4 from = numbers[0 + low], to = numbers[0 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_1() {
    float at = v9;
    int i = -1;
    while (i < 3 && numbers[4 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 3);
    vec4 from = numbers[4 + low], to = numbers[4 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_2() {
    float at = v12;
    int i = -1;
    while (i < 3 && numbers[8 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 3);
    vec4 from = numbers[8 + low], to = numbers[8 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_3() {
    float at = v23;
    int i = -1;
    while (i < 3 && numbers[12 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 3);
    vec4 from = numbers[12 + low], to = numbers[12 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_4() {
    float at = v21;
    int i = -1;
    while (i < 0 && numbers[16 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 0);
    vec4 from = numbers[16 + low], to = numbers[16 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_5() {
    float at = v22;
    int i = -1;
    while (i < 0 && numbers[17 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 0);
    vec4 from = numbers[17 + low], to = numbers[17 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_6() {
    float at = v36;
    int i = -1;
    while (i < 1 && numbers[18 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[18 + low], to = numbers[18 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_7() {
    float at = v36;
    int i = -1;
    while (i < 5 && numbers[20 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 5);
    vec4 from = numbers[20 + low], to = numbers[20 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_8() {
    float at = v26;
    int i = -1;
    while (i < 1 && numbers[26 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[26 + low], to = numbers[26 + high];
    if (low == 0 || high == 0) { float value = spline_6(); if (low == 0) from.z = value; if (high == 0) to.z = value; }
    if (low == 1 || high == 1) { float value = spline_7(); if (low == 1) from.z = value; if (high == 1) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_9() {
    float at = v36;
    int i = -1;
    while (i < 2 && numbers[28 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[28 + low], to = numbers[28 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_10() {
    float at = v36;
    int i = -1;
    while (i < 2 && numbers[31 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[31 + low], to = numbers[31 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_11() {
    float at = v26;
    int i = -1;
    while (i < 1 && numbers[34 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[34 + low], to = numbers[34 + high];
    if (low == 0 || high == 0) { float value = spline_9(); if (low == 0) from.z = value; if (high == 0) to.z = value; }
    if (low == 1 || high == 1) { float value = spline_10(); if (low == 1) from.z = value; if (high == 1) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_12() {
    float at = v36;
    int i = -1;
    while (i < 2 && numbers[36 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[36 + low], to = numbers[36 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_13() {
    float at = v26;
    int i = -1;
    while (i < 1 && numbers[39 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[39 + low], to = numbers[39 + high];
    if (low == 0 || high == 0) { float value = spline_12(); if (low == 0) from.z = value; if (high == 0) to.z = value; }
    if (low == 1 || high == 1) { float value = spline_12(); if (low == 1) from.z = value; if (high == 1) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_14() {
    float at = v20;
    int i = -1;
    while (i < 9 && numbers[41 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 9);
    vec4 from = numbers[41 + low], to = numbers[41 + high];
    if (low == 1 || high == 1) { float value = spline_4(); if (low == 1) from.z = value; if (high == 1) to.z = value; }
    if (low == 2 || high == 2) { float value = spline_4(); if (low == 2) from.z = value; if (high == 2) to.z = value; }
    if (low == 3 || high == 3) { float value = spline_5(); if (low == 3) from.z = value; if (high == 3) to.z = value; }
    if (low == 5 || high == 5) { float value = spline_8(); if (low == 5) from.z = value; if (high == 5) to.z = value; }
    if (low == 6 || high == 6) { float value = spline_8(); if (low == 6) from.z = value; if (high == 6) to.z = value; }
    if (low == 7 || high == 7) { float value = spline_8(); if (low == 7) from.z = value; if (high == 7) to.z = value; }
    if (low == 8 || high == 8) { float value = spline_11(); if (low == 8) from.z = value; if (high == 8) to.z = value; }
    if (low == 9 || high == 9) { float value = spline_13(); if (low == 9) from.z = value; if (high == 9) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_15() {
    float at = v45;
    int i = -1;
    while (i < 7 && numbers[51 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 7);
    vec4 from = numbers[51 + low], to = numbers[51 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_16() {
    float at = v48;
    int i = -1;
    while (i < 1 && numbers[59 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[59 + low], to = numbers[59 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_17() {
    float at = v48;
    int i = -1;
    while (i < 1 && numbers[61 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[61 + low], to = numbers[61 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_18() {
    float at = v41;
    int i = -1;
    while (i < 9 && numbers[63 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 9);
    vec4 from = numbers[63 + low], to = numbers[63 + high];
    if (low == 1 || high == 1) { float value = spline_16(); if (low == 1) from.z = value; if (high == 1) to.z = value; }
    if (low == 8 || high == 8) { float value = spline_17(); if (low == 8) from.z = value; if (high == 8) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_19() {
    float at = v50;
    int i = -1;
    while (i < 7 && numbers[73 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 7);
    vec4 from = numbers[73 + low], to = numbers[73 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_20() {
    float at = v41;
    int i = -1;
    while (i < 10 && numbers[81 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 10);
    vec4 from = numbers[81 + low], to = numbers[81 + high];
    if (low == 1 || high == 1) { float value = spline_16(); if (low == 1) from.z = value; if (high == 1) to.z = value; }
    if (low == 8 || high == 8) { float value = spline_17(); if (low == 8) from.z = value; if (high == 8) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_21() {
    float at = v41;
    int i = -1;
    while (i < 11 && numbers[92 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 11);
    vec4 from = numbers[92 + low], to = numbers[92 + high];
    if (low == 2 || high == 2) { float value = spline_16(); if (low == 2) from.z = value; if (high == 2) to.z = value; }
    if (low == 9 || high == 9) { float value = spline_17(); if (low == 9) from.z = value; if (high == 9) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_22() {
    float at = v49;
    int i = -1;
    while (i < 0 && numbers[104 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 0);
    vec4 from = numbers[104 + low], to = numbers[104 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_23() {
    float at = v52;
    int i = -1;
    while (i < 0 && numbers[105 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 0);
    vec4 from = numbers[105 + low], to = numbers[105 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_24() {
    float at = v51;
    int i = -1;
    while (i < 1 && numbers[106 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[106 + low], to = numbers[106 + high];
    if (low == 0 || high == 0) { float value = spline_23(); if (low == 0) from.z = value; if (high == 0) to.z = value; }
    if (low == 1 || high == 1) { float value = spline_22(); if (low == 1) from.z = value; if (high == 1) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_25() {
    float at = v53;
    int i = -1;
    while (i < 0 && numbers[108 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 0);
    vec4 from = numbers[108 + low], to = numbers[108 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_26() {
    float at = v51;
    int i = -1;
    while (i < 3 && numbers[109 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 3);
    vec4 from = numbers[109 + low], to = numbers[109 + high];
    if (low == 0 || high == 0) { float value = spline_23(); if (low == 0) from.z = value; if (high == 0) to.z = value; }
    if (low == 1 || high == 1) { float value = spline_22(); if (low == 1) from.z = value; if (high == 1) to.z = value; }
    if (low == 2 || high == 2) { float value = spline_22(); if (low == 2) from.z = value; if (high == 2) to.z = value; }
    if (low == 3 || high == 3) { float value = spline_25(); if (low == 3) from.z = value; if (high == 3) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_27() {
    float at = v55;
    int i = -1;
    while (i < 2 && numbers[113 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[113 + low], to = numbers[113 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_28() {
    float at = v55;
    int i = -1;
    while (i < 2 && numbers[116 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[116 + low], to = numbers[116 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_29() {
    float at = v42;
    int i = -1;
    while (i < 3 && numbers[119 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 3);
    vec4 from = numbers[119 + low], to = numbers[119 + high];
    if (low == 2 || high == 2) { float value = spline_27(); if (low == 2) from.z = value; if (high == 2) to.z = value; }
    if (low == 3 || high == 3) { float value = spline_28(); if (low == 3) from.z = value; if (high == 3) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_30() {
    float at = v46;
    int i = -1;
    while (i < 4 && numbers[123 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 4);
    vec4 from = numbers[123 + low], to = numbers[123 + high];
    if (low == 0 || high == 0) { float value = spline_22(); if (low == 0) from.z = value; if (high == 0) to.z = value; }
    if (low == 1 || high == 1) { float value = spline_24(); if (low == 1) from.z = value; if (high == 1) to.z = value; }
    if (low == 2 || high == 2) { float value = spline_26(); if (low == 2) from.z = value; if (high == 2) to.z = value; }
    if (low == 3 || high == 3) { float value = spline_22(); if (low == 3) from.z = value; if (high == 3) to.z = value; }
    if (low == 4 || high == 4) { float value = spline_29(); if (low == 4) from.z = value; if (high == 4) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_31() {
    float at = v58;
    int i = -1;
    while (i < 0 && numbers[128 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 0);
    vec4 from = numbers[128 + low], to = numbers[128 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_32() {
    float at = v42;
    int i = -1;
    while (i < 2 && numbers[129 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[129 + low], to = numbers[129 + high];
    if (low == 2 || high == 2) { float value = spline_31(); if (low == 2) from.z = value; if (high == 2) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_33() {
    float at = v42;
    int i = -1;
    while (i < 1 && numbers[132 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[132 + low], to = numbers[132 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_34() {
    float at = v51;
    int i = -1;
    while (i < 1 && numbers[134 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[134 + low], to = numbers[134 + high];
    if (low == 0 || high == 0) { float value = spline_32(); if (low == 0) from.z = value; if (high == 0) to.z = value; }
    if (low == 1 || high == 1) { float value = spline_33(); if (low == 1) from.z = value; if (high == 1) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_35() {
    float at = v41;
    int i = -1;
    while (i < 5 && numbers[136 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 5);
    vec4 from = numbers[136 + low], to = numbers[136 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_36() {
    float at = v42;
    int i = -1;
    while (i < 4 && numbers[142 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 4);
    vec4 from = numbers[142 + low], to = numbers[142 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_37() {
    float at = v51;
    int i = -1;
    while (i < 2 && numbers[147 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[147 + low], to = numbers[147 + high];
    if (low == 0 || high == 0) { float value = spline_33(); if (low == 0) from.z = value; if (high == 0) to.z = value; }
    if (low == 1 || high == 1) { float value = spline_35(); if (low == 1) from.z = value; if (high == 1) to.z = value; }
    if (low == 2 || high == 2) { float value = spline_36(); if (low == 2) from.z = value; if (high == 2) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_38() {
    float at = v42;
    int i = -1;
    while (i < 1 && numbers[150 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[150 + low], to = numbers[150 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_39() {
    float at = v46;
    int i = -1;
    while (i < 2 && numbers[152 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[152 + low], to = numbers[152 + high];
    if (low == 0 || high == 0) { float value = spline_34(); if (low == 0) from.z = value; if (high == 0) to.z = value; }
    if (low == 1 || high == 1) { float value = spline_37(); if (low == 1) from.z = value; if (high == 1) to.z = value; }
    if (low == 2 || high == 2) { float value = spline_38(); if (low == 2) from.z = value; if (high == 2) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_40() {
    float at = v61;
    int i = -1;
    while (i < 1 && numbers[155 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[155 + low], to = numbers[155 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_41() {
    float at = v42;
    int i = -1;
    while (i < 6 && numbers[157 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 6);
    vec4 from = numbers[157 + low], to = numbers[157 + high];
    if (low == 3 || high == 3) { float value = spline_16(); if (low == 3) from.z = value; if (high == 3) to.z = value; }
    if (low == 5 || high == 5) { float value = spline_40(); if (low == 5) from.z = value; if (high == 5) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_42() {
    float at = v42;
    int i = -1;
    while (i < 9 && numbers[164 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 9);
    vec4 from = numbers[164 + low], to = numbers[164 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_43() {
    float at = v46;
    int i = -1;
    while (i < 1 && numbers[174 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[174 + low], to = numbers[174 + high];
    if (low == 0 || high == 0) { float value = spline_41(); if (low == 0) from.z = value; if (high == 0) to.z = value; }
    if (low == 1 || high == 1) { float value = spline_42(); if (low == 1) from.z = value; if (high == 1) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_44() {
    float at = v63;
    int i = -1;
    while (i < 3 && numbers[176 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 3);
    vec4 from = numbers[176 + low], to = numbers[176 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_45() {
    float at = v42;
    int i = -1;
    while (i < 2 && numbers[180 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[180 + low], to = numbers[180 + high];
    if (low == 2 || high == 2) { float value = spline_44(); if (low == 2) from.z = value; if (high == 2) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_46() {
    float at = v51;
    int i = -1;
    while (i < 1 && numbers[183 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[183 + low], to = numbers[183 + high];
    if (low == 0 || high == 0) { float value = spline_33(); if (low == 0) from.z = value; if (high == 0) to.z = value; }
    if (low == 1 || high == 1) { float value = spline_45(); if (low == 1) from.z = value; if (high == 1) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_47() {
    float at = v46;
    int i = -1;
    while (i < 1 && numbers[185 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[185 + low], to = numbers[185 + high];
    if (low == 0 || high == 0) { float value = spline_46(); if (low == 0) from.z = value; if (high == 0) to.z = value; }
    if (low == 1 || high == 1) { float value = spline_38(); if (low == 1) from.z = value; if (high == 1) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_48() {
    float at = v56;
    int i = -1;
    while (i < 0 && numbers[187 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 0);
    vec4 from = numbers[187 + low], to = numbers[187 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_49() {
    float at = v59;
    int i = -1;
    while (i < 0 && numbers[188 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 0);
    vec4 from = numbers[188 + low], to = numbers[188 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_50() {
    float at = v44;
    int i = -1;
    while (i < 1 && numbers[189 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[189 + low], to = numbers[189 + high];
    if (low == 0 || high == 0) { float value = spline_48(); if (low == 0) from.z = value; if (high == 0) to.z = value; }
    if (low == 1 || high == 1) { float value = spline_49(); if (low == 1) from.z = value; if (high == 1) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_51() {
    float at = v62;
    int i = -1;
    while (i < 0 && numbers[191 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 0);
    vec4 from = numbers[191 + low], to = numbers[191 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_52() {
    float at = v64;
    int i = -1;
    while (i < 0 && numbers[192 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 0);
    vec4 from = numbers[192 + low], to = numbers[192 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_53() {
    float at = v44;
    int i = -1;
    while (i < 1 && numbers[193 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[193 + low], to = numbers[193 + high];
    if (low == 0 || high == 0) { float value = spline_51(); if (low == 0) from.z = value; if (high == 0) to.z = value; }
    if (low == 1 || high == 1) { float value = spline_52(); if (low == 1) from.z = value; if (high == 1) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_54() {
    float at = v24;
    int i = -1;
    while (i < 1 && numbers[195 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[195 + low], to = numbers[195 + high];
    if (low == 0 || high == 0) { float value = spline_50(); if (low == 0) from.z = value; if (high == 0) to.z = value; }
    if (low == 1 || high == 1) { float value = spline_53(); if (low == 1) from.z = value; if (high == 1) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_55() {
    float at = v48;
    int i = -1;
    while (i < 1 && numbers[197 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[197 + low], to = numbers[197 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_56() {
    float at = v48;
    int i = -1;
    while (i < 1 && numbers[199 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[199 + low], to = numbers[199 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_57() {
    float at = v41;
    int i = -1;
    while (i < 9 && numbers[201 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 9);
    vec4 from = numbers[201 + low], to = numbers[201 + high];
    if (low == 1 || high == 1) { float value = spline_55(); if (low == 1) from.z = value; if (high == 1) to.z = value; }
    if (low == 8 || high == 8) { float value = spline_56(); if (low == 8) from.z = value; if (high == 8) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_58() {
    float at = v46;
    int i = -1;
    while (i < 1 && numbers[211 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[211 + low], to = numbers[211 + high];
    if (low == 0 || high == 0) { float value = spline_57(); if (low == 0) from.z = value; if (high == 0) to.z = value; }
    if (low == 1 || high == 1) { float value = spline_29(); if (low == 1) from.z = value; if (high == 1) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_59() {
    float at = v42;
    int i = -1;
    while (i < 4 && numbers[213 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 4);
    vec4 from = numbers[213 + low], to = numbers[213 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_60() {
    float at = v42;
    int i = -1;
    while (i < 9 && numbers[218 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 9);
    vec4 from = numbers[218 + low], to = numbers[218 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_61() {
    float at = v46;
    int i = -1;
    while (i < 1 && numbers[228 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[228 + low], to = numbers[228 + high];
    if (low == 0 || high == 0) { float value = spline_59(); if (low == 0) from.z = value; if (high == 0) to.z = value; }
    if (low == 1 || high == 1) { float value = spline_60(); if (low == 1) from.z = value; if (high == 1) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_62() {
    float at = v69;
    int i = -1;
    while (i < 0 && numbers[230 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 0);
    vec4 from = numbers[230 + low], to = numbers[230 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_63() {
    float at = v44;
    int i = -1;
    while (i < 2 && numbers[231 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[231 + low], to = numbers[231 + high];
    if (low == 0 || high == 0) { float value = spline_48(); if (low == 0) from.z = value; if (high == 0) to.z = value; }
    if (low == 1 || high == 1) { float value = spline_62(); if (low == 1) from.z = value; if (high == 1) to.z = value; }
    if (low == 2 || high == 2) { float value = spline_49(); if (low == 2) from.z = value; if (high == 2) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_64() {
    float at = v70;
    int i = -1;
    while (i < 0 && numbers[234 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 0);
    vec4 from = numbers[234 + low], to = numbers[234 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_65() {
    float at = v44;
    int i = -1;
    while (i < 2 && numbers[235 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[235 + low], to = numbers[235 + high];
    if (low == 0 || high == 0) { float value = spline_51(); if (low == 0) from.z = value; if (high == 0) to.z = value; }
    if (low == 1 || high == 1) { float value = spline_64(); if (low == 1) from.z = value; if (high == 1) to.z = value; }
    if (low == 2 || high == 2) { float value = spline_52(); if (low == 2) from.z = value; if (high == 2) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_66() {
    float at = v24;
    int i = -1;
    while (i < 1 && numbers[238 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[238 + low], to = numbers[238 + high];
    if (low == 0 || high == 0) { float value = spline_63(); if (low == 0) from.z = value; if (high == 0) to.z = value; }
    if (low == 1 || high == 1) { float value = spline_65(); if (low == 1) from.z = value; if (high == 1) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_67() {
    float at = v42;
    int i = -1;
    while (i < 2 && numbers[240 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[240 + low], to = numbers[240 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_68() {
    float at = v42;
    int i = -1;
    while (i < 1 && numbers[243 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[243 + low], to = numbers[243 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_69() {
    float at = v40;
    int i = -1;
    while (i < 1 && numbers[245 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[245 + low], to = numbers[245 + high];
    if (low == 0 || high == 0) { float value = spline_67(); if (low == 0) from.z = value; if (high == 0) to.z = value; }
    if (low == 1 || high == 1) { float value = spline_68(); if (low == 1) from.z = value; if (high == 1) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_70() {
    float at = v42;
    int i = -1;
    while (i < 2 && numbers[247 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[247 + low], to = numbers[247 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_71() {
    float at = v42;
    int i = -1;
    while (i < 1 && numbers[250 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[250 + low], to = numbers[250 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_72() {
    float at = v42;
    int i = -1;
    while (i < 1 && numbers[252 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[252 + low], to = numbers[252 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_73() {
    float at = v40;
    int i = -1;
    while (i < 6 && numbers[254 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 6);
    vec4 from = numbers[254 + low], to = numbers[254 + high];
    if (low == 3 || high == 3) { float value = spline_70(); if (low == 3) from.z = value; if (high == 3) to.z = value; }
    if (low == 4 || high == 4) { float value = spline_71(); if (low == 4) from.z = value; if (high == 4) to.z = value; }
    if (low == 5 || high == 5) { float value = spline_71(); if (low == 5) from.z = value; if (high == 5) to.z = value; }
    if (low == 6 || high == 6) { float value = spline_72(); if (low == 6) from.z = value; if (high == 6) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_74() {
    float at = v42;
    int i = -1;
    while (i < 3 && numbers[261 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 3);
    vec4 from = numbers[261 + low], to = numbers[261 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_75() {
    float at = v65;
    int i = -1;
    while (i < 0 && numbers[265 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 0);
    vec4 from = numbers[265 + low], to = numbers[265 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_76() {
    float at = v72;
    int i = -1;
    while (i < 0 && numbers[266 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 0);
    vec4 from = numbers[266 + low], to = numbers[266 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_77() {
    float at = v42;
    int i = -1;
    while (i < 2 && numbers[267 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[267 + low], to = numbers[267 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_78() {
    float at = v40;
    int i = -1;
    while (i < 9 && numbers[270 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 9);
    vec4 from = numbers[270 + low], to = numbers[270 + high];
    if (low == 3 || high == 3) { float value = spline_74(); if (low == 3) from.z = value; if (high == 3) to.z = value; }
    if (low == 4 || high == 4) { float value = spline_75(); if (low == 4) from.z = value; if (high == 4) to.z = value; }
    if (low == 5 || high == 5) { float value = spline_76(); if (low == 5) from.z = value; if (high == 5) to.z = value; }
    if (low == 6 || high == 6) { float value = spline_76(); if (low == 6) from.z = value; if (high == 6) to.z = value; }
    if (low == 7 || high == 7) { float value = spline_77(); if (low == 7) from.z = value; if (high == 7) to.z = value; }
    if (low == 8 || high == 8) { float value = spline_77(); if (low == 8) from.z = value; if (high == 8) to.z = value; }
    if (low == 9 || high == 9) { float value = spline_72(); if (low == 9) from.z = value; if (high == 9) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_79() {
    float at = v42;
    int i = -1;
    while (i < 3 && numbers[280 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 3);
    vec4 from = numbers[280 + low], to = numbers[280 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_80() {
    float at = v40;
    int i = -1;
    while (i < 9 && numbers[284 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 9);
    vec4 from = numbers[284 + low], to = numbers[284 + high];
    if (low == 3 || high == 3) { float value = spline_79(); if (low == 3) from.z = value; if (high == 3) to.z = value; }
    if (low == 4 || high == 4) { float value = spline_75(); if (low == 4) from.z = value; if (high == 4) to.z = value; }
    if (low == 5 || high == 5) { float value = spline_76(); if (low == 5) from.z = value; if (high == 5) to.z = value; }
    if (low == 6 || high == 6) { float value = spline_76(); if (low == 6) from.z = value; if (high == 6) to.z = value; }
    if (low == 7 || high == 7) { float value = spline_77(); if (low == 7) from.z = value; if (high == 7) to.z = value; }
    if (low == 8 || high == 8) { float value = spline_77(); if (low == 8) from.z = value; if (high == 8) to.z = value; }
    if (low == 9 || high == 9) { float value = spline_72(); if (low == 9) from.z = value; if (high == 9) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_81() {
    float at = v12;
    int i = -1;
    while (i < 6 && numbers[294 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 6);
    vec4 from = numbers[294 + low], to = numbers[294 + high];
    if (low == 0 || high == 0) { float value = spline_4(); if (low == 0) from.z = value; if (high == 0) to.z = value; }
    if (low == 1 || high == 1) { float value = spline_5(); if (low == 1) from.z = value; if (high == 1) to.z = value; }
    if (low == 3 || high == 3) { float value = spline_69(); if (low == 3) from.z = value; if (high == 3) to.z = value; }
    if (low == 4 || high == 4) { float value = spline_73(); if (low == 4) from.z = value; if (high == 4) to.z = value; }
    if (low == 5 || high == 5) { float value = spline_78(); if (low == 5) from.z = value; if (high == 5) to.z = value; }
    if (low == 6 || high == 6) { float value = spline_80(); if (low == 6) from.z = value; if (high == 6) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float depth(ivec2 place) {
    vec3 here = vec3(place.x, 63, place.y), column = vec3(place.x & ~3, 0, place.y & ~3);
    float sums[16];
    for (int n = 0; n < 16; n++) {
        vec4 what = numbers[321 + n];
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
    v12 = min(max(v11, -1.0), 2.0);
    v13 = v12 >= -1.0 && v12 < -0.5 ? v2 : v1;
    v14 = sums[2];
    v15 = sums[3];
    v16 = max(v14, v15);
    v17 = v16 * 1.0 + 0.05;
    v18 = spline_2();
    v19 = v17 * v18;
    v20 = v19 * 1.0 + -0.7;
    v21 = -0.45;
    v22 = -0.22;
    v23 = sums[4];
    v24 = spline_3();
    v25 = -0.55;
    v26 = v20 >= -64.0 && v20 < -0.4 ? v24 : v25;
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
    v37 = spline_14();
    v38 = v13 * v37;
    v39 = v13 * -1.0 + 1.0;
    v40 = abs(v24);
    v41 = sums[6];
    v42 = abs(v41);
    v43 = sums[7];
    v44 = v43 * 1.0 + 0.1;
    v45 = sums[8];
    v46 = spline_15();
    v47 = sums[9];
    v48 = abs(v47);
    v49 = spline_18();
    v50 = sums[10];
    v51 = spline_19();
    v52 = spline_20();
    v53 = spline_21();
    v54 = sums[11];
    v55 = abs(v54);
    v56 = spline_30();
    v57 = sums[12];
    v58 = abs(v57);
    v59 = spline_39();
    v60 = sums[13];
    v61 = abs(v60);
    v62 = spline_43();
    v63 = sums[14];
    v64 = spline_47();
    v65 = spline_54();
    v66 = sums[15];
    v67 = v66 * 0.4 + 1.2;
    v68 = min(max(v67, 0.8), 1.6);
    v69 = spline_58();
    v70 = spline_61();
    v71 = spline_66();
    v72 = v68 * v71;
    v73 = spline_81();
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
        if (numbers[337 + middle].x <= at) low = middle + 1; else high = middle;
    }
    vec2 from = numbers[337 + max(low - 1, 0)].xy;
    if (low == 0 || low == 94) return int(from.y);
    vec2 to = numbers[337 + low].xy;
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
    start = seed * 20u * 196u;
    
    uvec2 close = close_at(seed);
    fetch_offsets(thread);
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
