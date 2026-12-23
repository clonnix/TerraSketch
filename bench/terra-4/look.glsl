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
layout(std140, binding = 0) uniform Numbers { vec4 numbers[397]; };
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
shared vec4 offsets[18];
void fetch_offsets(uint thread) {
    for (uint i = thread; i < 18u; i += 128u) {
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

float v0, v1, v2, v3, v4, v5, v6, v7, v8, v9, v10, v11, v12, v13;
float spline_0() {
    float at = v6;
    int i = -1;
    while (i < 3 && numbers[0 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 3);
    vec4 from = numbers[0 + low], to = numbers[0 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_1() {
    float at = v6;
    int i = -1;
    while (i < 2 && numbers[4 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[4 + low], to = numbers[4 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_2() {
    float at = v5;
    int i = -1;
    while (i < 17 && numbers[7 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 17);
    vec4 from = numbers[7 + low], to = numbers[7 + high];
    if (low == 11 || high == 11) { float value = spline_0(); if (low == 11) from.z = value; if (high == 11) to.z = value; }
    if (low == 12 || high == 12) { float value = spline_1(); if (low == 12) from.z = value; if (high == 12) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_3() {
    float at = v6;
    int i = -1;
    while (i < 2 && numbers[25 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[25 + low], to = numbers[25 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_4() {
    float at = v6;
    int i = -1;
    while (i < 2 && numbers[28 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[28 + low], to = numbers[28 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_5() {
    float at = v6;
    int i = -1;
    while (i < 2 && numbers[31 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[31 + low], to = numbers[31 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_6() {
    float at = v10;
    int i = -1;
    while (i < 1 && numbers[34 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[34 + low], to = numbers[34 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_7() {
    float at = v10;
    int i = -1;
    while (i < 1 && numbers[36 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[36 + low], to = numbers[36 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_8() {
    float at = v10;
    int i = -1;
    while (i < 5 && numbers[38 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 5);
    vec4 from = numbers[38 + low], to = numbers[38 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_9() {
    float at = v10;
    int i = -1;
    while (i < 4 && numbers[44 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 4);
    vec4 from = numbers[44 + low], to = numbers[44 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_10() {
    float at = v10;
    int i = -1;
    while (i < 4 && numbers[49 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 4);
    vec4 from = numbers[49 + low], to = numbers[49 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_11() {
    float at = v10;
    int i = -1;
    while (i < 4 && numbers[54 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 4);
    vec4 from = numbers[54 + low], to = numbers[54 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_12() {
    float at = v10;
    int i = -1;
    while (i < 4 && numbers[59 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 4);
    vec4 from = numbers[59 + low], to = numbers[59 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_13() {
    float at = v5;
    int i = -1;
    while (i < 6 && numbers[64 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 6);
    vec4 from = numbers[64 + low], to = numbers[64 + high];
    if (low == 0 || high == 0) { float value = spline_6(); if (low == 0) from.z = value; if (high == 0) to.z = value; }
    if (low == 1 || high == 1) { float value = spline_7(); if (low == 1) from.z = value; if (high == 1) to.z = value; }
    if (low == 2 || high == 2) { float value = spline_8(); if (low == 2) from.z = value; if (high == 2) to.z = value; }
    if (low == 3 || high == 3) { float value = spline_9(); if (low == 3) from.z = value; if (high == 3) to.z = value; }
    if (low == 4 || high == 4) { float value = spline_10(); if (low == 4) from.z = value; if (high == 4) to.z = value; }
    if (low == 5 || high == 5) { float value = spline_11(); if (low == 5) from.z = value; if (high == 5) to.z = value; }
    if (low == 6 || high == 6) { float value = spline_12(); if (low == 6) from.z = value; if (high == 6) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_14() {
    float at = v10;
    int i = -1;
    while (i < 4 && numbers[71 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 4);
    vec4 from = numbers[71 + low], to = numbers[71 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_15() {
    float at = v10;
    int i = -1;
    while (i < 4 && numbers[76 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 4);
    vec4 from = numbers[76 + low], to = numbers[76 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_16() {
    float at = v10;
    int i = -1;
    while (i < 4 && numbers[81 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 4);
    vec4 from = numbers[81 + low], to = numbers[81 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_17() {
    float at = v10;
    int i = -1;
    while (i < 4 && numbers[86 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 4);
    vec4 from = numbers[86 + low], to = numbers[86 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_18() {
    float at = v5;
    int i = -1;
    while (i < 6 && numbers[91 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 6);
    vec4 from = numbers[91 + low], to = numbers[91 + high];
    if (low == 0 || high == 0) { float value = spline_6(); if (low == 0) from.z = value; if (high == 0) to.z = value; }
    if (low == 1 || high == 1) { float value = spline_7(); if (low == 1) from.z = value; if (high == 1) to.z = value; }
    if (low == 2 || high == 2) { float value = spline_8(); if (low == 2) from.z = value; if (high == 2) to.z = value; }
    if (low == 3 || high == 3) { float value = spline_14(); if (low == 3) from.z = value; if (high == 3) to.z = value; }
    if (low == 4 || high == 4) { float value = spline_15(); if (low == 4) from.z = value; if (high == 4) to.z = value; }
    if (low == 5 || high == 5) { float value = spline_16(); if (low == 5) from.z = value; if (high == 5) to.z = value; }
    if (low == 6 || high == 6) { float value = spline_17(); if (low == 6) from.z = value; if (high == 6) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_19() {
    float at = v10;
    int i = -1;
    while (i < 2 && numbers[98 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[98 + low], to = numbers[98 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_20() {
    float at = v10;
    int i = -1;
    while (i < 2 && numbers[101 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[101 + low], to = numbers[101 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_21() {
    float at = v10;
    int i = -1;
    while (i < 2 && numbers[104 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[104 + low], to = numbers[104 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_22() {
    float at = v10;
    int i = -1;
    while (i < 4 && numbers[107 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 4);
    vec4 from = numbers[107 + low], to = numbers[107 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_23() {
    float at = v10;
    int i = -1;
    while (i < 4 && numbers[112 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 4);
    vec4 from = numbers[112 + low], to = numbers[112 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_24() {
    float at = v5;
    int i = -1;
    while (i < 2 && numbers[117 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[117 + low], to = numbers[117 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_25() {
    float at = v1;
    int i = -1;
    while (i < 2 && numbers[120 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[120 + low], to = numbers[120 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_26() {
    float at = v1;
    int i = -1;
    while (i < 2 && numbers[123 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[123 + low], to = numbers[123 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_27() {
    float at = v1;
    int i = -1;
    while (i < 2 && numbers[126 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[126 + low], to = numbers[126 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_28() {
    float at = v1;
    int i = -1;
    while (i < 2 && numbers[129 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[129 + low], to = numbers[129 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_29() {
    float at = v1;
    int i = -1;
    while (i < 2 && numbers[132 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[132 + low], to = numbers[132 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_30() {
    float at = v1;
    int i = -1;
    while (i < 2 && numbers[135 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[135 + low], to = numbers[135 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_31() {
    float at = v5;
    int i = -1;
    while (i < 2 && numbers[138 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[138 + low], to = numbers[138 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_32() {
    float at = v6;
    int i = -1;
    while (i < 14 && numbers[141 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 14);
    vec4 from = numbers[141 + low], to = numbers[141 + high];
    if (low == 0 || high == 0) { float value = spline_24(); if (low == 0) from.z = value; if (high == 0) to.z = value; }
    if (low == 1 || high == 1) { float value = spline_25(); if (low == 1) from.z = value; if (high == 1) to.z = value; }
    if (low == 2 || high == 2) { float value = spline_25(); if (low == 2) from.z = value; if (high == 2) to.z = value; }
    if (low == 3 || high == 3) { float value = spline_26(); if (low == 3) from.z = value; if (high == 3) to.z = value; }
    if (low == 4 || high == 4) { float value = spline_27(); if (low == 4) from.z = value; if (high == 4) to.z = value; }
    if (low == 10 || high == 10) { float value = spline_28(); if (low == 10) from.z = value; if (high == 10) to.z = value; }
    if (low == 11 || high == 11) { float value = spline_29(); if (low == 11) from.z = value; if (high == 11) to.z = value; }
    if (low == 12 || high == 12) { float value = spline_30(); if (low == 12) from.z = value; if (high == 12) to.z = value; }
    if (low == 13 || high == 13) { float value = spline_30(); if (low == 13) from.z = value; if (high == 13) to.z = value; }
    if (low == 14 || high == 14) { float value = spline_31(); if (low == 14) from.z = value; if (high == 14) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_33() {
    float at = v6;
    int i = -1;
    while (i < 3 && numbers[156 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 3);
    vec4 from = numbers[156 + low], to = numbers[156 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_34() {
    float at = v5;
    int i = -1;
    while (i < 7 && numbers[160 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 7);
    vec4 from = numbers[160 + low], to = numbers[160 + high];
    if (low == 0 || high == 0) { float value = spline_19(); if (low == 0) from.z = value; if (high == 0) to.z = value; }
    if (low == 1 || high == 1) { float value = spline_20(); if (low == 1) from.z = value; if (high == 1) to.z = value; }
    if (low == 2 || high == 2) { float value = spline_21(); if (low == 2) from.z = value; if (high == 2) to.z = value; }
    if (low == 3 || high == 3) { float value = spline_22(); if (low == 3) from.z = value; if (high == 3) to.z = value; }
    if (low == 4 || high == 4) { float value = spline_23(); if (low == 4) from.z = value; if (high == 4) to.z = value; }
    if (low == 5 || high == 5) { float value = spline_16(); if (low == 5) from.z = value; if (high == 5) to.z = value; }
    if (low == 6 || high == 6) { float value = spline_32(); if (low == 6) from.z = value; if (high == 6) to.z = value; }
    if (low == 7 || high == 7) { float value = spline_33(); if (low == 7) from.z = value; if (high == 7) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_35() {
    float at = v10;
    int i = -1;
    while (i < 2 && numbers[168 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[168 + low], to = numbers[168 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_36() {
    float at = v10;
    int i = -1;
    while (i < 2 && numbers[171 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[171 + low], to = numbers[171 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_37() {
    float at = v10;
    int i = -1;
    while (i < 4 && numbers[174 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 4);
    vec4 from = numbers[174 + low], to = numbers[174 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_38() {
    float at = v6;
    int i = -1;
    while (i < 19 && numbers[179 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 19);
    vec4 from = numbers[179 + low], to = numbers[179 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_39() {
    float at = v6;
    int i = -1;
    while (i < 18 && numbers[199 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 18);
    vec4 from = numbers[199 + low], to = numbers[199 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_40() {
    float at = v6;
    int i = -1;
    while (i < 4 && numbers[218 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 4);
    vec4 from = numbers[218 + low], to = numbers[218 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_41() {
    float at = v6;
    int i = -1;
    while (i < 10 && numbers[223 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 10);
    vec4 from = numbers[223 + low], to = numbers[223 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_42() {
    float at = v10;
    int i = -1;
    while (i < 4 && numbers[234 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 4);
    vec4 from = numbers[234 + low], to = numbers[234 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_43() {
    float at = v10;
    int i = -1;
    while (i < 2 && numbers[239 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[239 + low], to = numbers[239 + high];
    if (low == 1 || high == 1) { float value = spline_42(); if (low == 1) from.z = value; if (high == 1) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_44() {
    float at = v6;
    int i = -1;
    while (i < 11 && numbers[242 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 11);
    vec4 from = numbers[242 + low], to = numbers[242 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_45() {
    float at = v6;
    int i = -1;
    while (i < 3 && numbers[254 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 3);
    vec4 from = numbers[254 + low], to = numbers[254 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_46() {
    float at = v5;
    int i = -1;
    while (i < 11 && numbers[258 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 11);
    vec4 from = numbers[258 + low], to = numbers[258 + high];
    if (low == 0 || high == 0) { float value = spline_35(); if (low == 0) from.z = value; if (high == 0) to.z = value; }
    if (low == 1 || high == 1) { float value = spline_36(); if (low == 1) from.z = value; if (high == 1) to.z = value; }
    if (low == 2 || high == 2) { float value = spline_36(); if (low == 2) from.z = value; if (high == 2) to.z = value; }
    if (low == 3 || high == 3) { float value = spline_37(); if (low == 3) from.z = value; if (high == 3) to.z = value; }
    if (low == 4 || high == 4) { float value = spline_37(); if (low == 4) from.z = value; if (high == 4) to.z = value; }
    if (low == 5 || high == 5) { float value = spline_38(); if (low == 5) from.z = value; if (high == 5) to.z = value; }
    if (low == 6 || high == 6) { float value = spline_39(); if (low == 6) from.z = value; if (high == 6) to.z = value; }
    if (low == 7 || high == 7) { float value = spline_40(); if (low == 7) from.z = value; if (high == 7) to.z = value; }
    if (low == 8 || high == 8) { float value = spline_41(); if (low == 8) from.z = value; if (high == 8) to.z = value; }
    if (low == 9 || high == 9) { float value = spline_43(); if (low == 9) from.z = value; if (high == 9) to.z = value; }
    if (low == 10 || high == 10) { float value = spline_44(); if (low == 10) from.z = value; if (high == 10) to.z = value; }
    if (low == 11 || high == 11) { float value = spline_45(); if (low == 11) from.z = value; if (high == 11) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_47() {
    float at = v1;
    int i = -1;
    while (i < 11 && numbers[270 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 11);
    vec4 from = numbers[270 + low], to = numbers[270 + high];
    if (low == 0 || high == 0) { float value = spline_2(); if (low == 0) from.z = value; if (high == 0) to.z = value; }
    if (low == 1 || high == 1) { float value = spline_3(); if (low == 1) from.z = value; if (high == 1) to.z = value; }
    if (low == 2 || high == 2) { float value = spline_4(); if (low == 2) from.z = value; if (high == 2) to.z = value; }
    if (low == 3 || high == 3) { float value = spline_5(); if (low == 3) from.z = value; if (high == 3) to.z = value; }
    if (low == 7 || high == 7) { float value = spline_13(); if (low == 7) from.z = value; if (high == 7) to.z = value; }
    if (low == 8 || high == 8) { float value = spline_13(); if (low == 8) from.z = value; if (high == 8) to.z = value; }
    if (low == 9 || high == 9) { float value = spline_18(); if (low == 9) from.z = value; if (high == 9) to.z = value; }
    if (low == 10 || high == 10) { float value = spline_34(); if (low == 10) from.z = value; if (high == 10) to.z = value; }
    if (low == 11 || high == 11) { float value = spline_46(); if (low == 11) from.z = value; if (high == 11) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float depth(ivec2 place) {
    vec3 here = vec3(place.x, 63, place.y), column = vec3(place.x & ~3, 0, place.y & ~3);
    float sums[3];
    for (int n = 0; n < 3; n++) {
        vec4 what = numbers[300 + n];
        sums[n] = flat_noise(int(what.x), int(what.y), (n < 3 ? column : here).xz + what.zw);
    }
    v0 = 0.5078125;
    v1 = sums[0];
    v2 = sums[1];
    v3 = v2 * 1.485 + -0.19400004;
    v4 = v2 >= 0.4 && v2 < 1000000.0 ? v3 : v2;
    v5 = v1 >= -1000000.0 && v1 < -0.8 ? v4 : v2;
    v6 = sums[2];
    v7 = abs(v6);
    v8 = v7 * 1.0 + -0.6666667;
    v9 = abs(v8);
    v10 = v9 * -3.0 + 1.0;
    v11 = spline_47();
    v12 = v11 * 1.0 + -0.50375;
    v13 = v0 + v12;
    return v13;
}

int estimate(ivec2 place) {
    float at = depth(place);
    int low = 0, high = 94;
    while (low < high) {
        int middle = (low + high) / 2;
        if (numbers[303 + middle].x <= at) low = middle + 1; else high = middle;
    }
    vec2 from = numbers[303 + max(low - 1, 0)].xy;
    if (low == 0 || low == 94) return int(from.y);
    vec2 to = numbers[303 + low].xy;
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
    start = seed * 18u * 196u;
    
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
