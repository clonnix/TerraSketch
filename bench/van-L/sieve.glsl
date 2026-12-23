#version 430 core
layout(local_size_x = 128) in;
struct Probe { ivec4 what; vec4 part; };
layout(std430, binding = 1) readonly buffer Tables { uint shuffled[]; };
layout(std430, binding = 5) buffer Chosen { uint kept; uint shuffles[3]; uint looks[3]; uint padding; uint counts[1024]; uint chosen[]; };
layout(std430, binding = 6) readonly buffer Probes { Probe probes[]; };
layout(location = 0) uniform uint count;
layout(location = 1) uniform int probe_count;
layout(location = 2) uniform uint needed;
// The columns and rows of the lattice.
layout(location = 3) uniform ivec2 size;
layout(location = 4) uniform ivec2 origin;
layout(location = 5) uniform int step_size;
layout(location = 6) uniform uint most;
layout(location = 7) uniform uint octaves;
// Moves that are this much worse than the best one still get a look.
layout(location = 8) uniform float margin;
layout(std140, binding = 0) uniform Numbers { vec4 numbers[252]; };
shared float heights[512];
shared float parts[128];
shared uint best;
shared uint close[2];
const float SEA = 63.0;
uint start;
// The tables stay where they are. A copy in the fast memory would leave less of it for other seeds.
uint four(int octave, int index) { return shuffled[start + uint(octave * 196 + index)]; }
// Where each of them starts is needed every time, and is only a few numbers.
shared vec4 offsets[8];
void fetch_offsets(uint thread) {
    for (uint i = thread; i < 8u; i += 128u) {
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

float v0, v1, v2, v3, v4, v5, v6, v7, v8, v9, v10;
float spline_0() {
    float at = v7;
    int i = -1;
    while (i < 1 && numbers[0 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[0 + low], to = numbers[0 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_1() {
    float at = v7;
    int i = -1;
    while (i < 1 && numbers[2 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[2 + low], to = numbers[2 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_2() {
    float at = v7;
    int i = -1;
    while (i < 5 && numbers[4 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 5);
    vec4 from = numbers[4 + low], to = numbers[4 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_3() {
    float at = v7;
    int i = -1;
    while (i < 4 && numbers[10 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 4);
    vec4 from = numbers[10 + low], to = numbers[10 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_4() {
    float at = v7;
    int i = -1;
    while (i < 4 && numbers[15 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 4);
    vec4 from = numbers[15 + low], to = numbers[15 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_5() {
    float at = v7;
    int i = -1;
    while (i < 4 && numbers[20 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 4);
    vec4 from = numbers[20 + low], to = numbers[20 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_6() {
    float at = v7;
    int i = -1;
    while (i < 4 && numbers[25 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 4);
    vec4 from = numbers[25 + low], to = numbers[25 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_7() {
    float at = v2;
    int i = -1;
    while (i < 6 && numbers[30 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 6);
    vec4 from = numbers[30 + low], to = numbers[30 + high];
    if (low == 0 || high == 0) { float value = spline_0(); if (low == 0) from.z = value; if (high == 0) to.z = value; }
    if (low == 1 || high == 1) { float value = spline_1(); if (low == 1) from.z = value; if (high == 1) to.z = value; }
    if (low == 2 || high == 2) { float value = spline_2(); if (low == 2) from.z = value; if (high == 2) to.z = value; }
    if (low == 3 || high == 3) { float value = spline_3(); if (low == 3) from.z = value; if (high == 3) to.z = value; }
    if (low == 4 || high == 4) { float value = spline_4(); if (low == 4) from.z = value; if (high == 4) to.z = value; }
    if (low == 5 || high == 5) { float value = spline_5(); if (low == 5) from.z = value; if (high == 5) to.z = value; }
    if (low == 6 || high == 6) { float value = spline_6(); if (low == 6) from.z = value; if (high == 6) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_8() {
    float at = v7;
    int i = -1;
    while (i < 4 && numbers[37 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 4);
    vec4 from = numbers[37 + low], to = numbers[37 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_9() {
    float at = v7;
    int i = -1;
    while (i < 4 && numbers[42 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 4);
    vec4 from = numbers[42 + low], to = numbers[42 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_10() {
    float at = v7;
    int i = -1;
    while (i < 4 && numbers[47 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 4);
    vec4 from = numbers[47 + low], to = numbers[47 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_11() {
    float at = v7;
    int i = -1;
    while (i < 4 && numbers[52 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 4);
    vec4 from = numbers[52 + low], to = numbers[52 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_12() {
    float at = v2;
    int i = -1;
    while (i < 6 && numbers[57 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 6);
    vec4 from = numbers[57 + low], to = numbers[57 + high];
    if (low == 0 || high == 0) { float value = spline_0(); if (low == 0) from.z = value; if (high == 0) to.z = value; }
    if (low == 1 || high == 1) { float value = spline_1(); if (low == 1) from.z = value; if (high == 1) to.z = value; }
    if (low == 2 || high == 2) { float value = spline_2(); if (low == 2) from.z = value; if (high == 2) to.z = value; }
    if (low == 3 || high == 3) { float value = spline_8(); if (low == 3) from.z = value; if (high == 3) to.z = value; }
    if (low == 4 || high == 4) { float value = spline_9(); if (low == 4) from.z = value; if (high == 4) to.z = value; }
    if (low == 5 || high == 5) { float value = spline_10(); if (low == 5) from.z = value; if (high == 5) to.z = value; }
    if (low == 6 || high == 6) { float value = spline_11(); if (low == 6) from.z = value; if (high == 6) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_13() {
    float at = v7;
    int i = -1;
    while (i < 2 && numbers[64 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[64 + low], to = numbers[64 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_14() {
    float at = v7;
    int i = -1;
    while (i < 2 && numbers[67 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[67 + low], to = numbers[67 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_15() {
    float at = v7;
    int i = -1;
    while (i < 2 && numbers[70 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[70 + low], to = numbers[70 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_16() {
    float at = v7;
    int i = -1;
    while (i < 4 && numbers[73 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 4);
    vec4 from = numbers[73 + low], to = numbers[73 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_17() {
    float at = v7;
    int i = -1;
    while (i < 4 && numbers[78 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 4);
    vec4 from = numbers[78 + low], to = numbers[78 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_18() {
    float at = v7;
    int i = -1;
    while (i < 2 && numbers[83 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[83 + low], to = numbers[83 + high];
    if (low == 1 || high == 1) { float value = spline_10(); if (low == 1) from.z = value; if (high == 1) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_19() {
    float at = v2;
    int i = -1;
    while (i < 10 && numbers[86 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 10);
    vec4 from = numbers[86 + low], to = numbers[86 + high];
    if (low == 0 || high == 0) { float value = spline_13(); if (low == 0) from.z = value; if (high == 0) to.z = value; }
    if (low == 1 || high == 1) { float value = spline_14(); if (low == 1) from.z = value; if (high == 1) to.z = value; }
    if (low == 2 || high == 2) { float value = spline_15(); if (low == 2) from.z = value; if (high == 2) to.z = value; }
    if (low == 3 || high == 3) { float value = spline_16(); if (low == 3) from.z = value; if (high == 3) to.z = value; }
    if (low == 4 || high == 4) { float value = spline_17(); if (low == 4) from.z = value; if (high == 4) to.z = value; }
    if (low == 5 || high == 5) { float value = spline_10(); if (low == 5) from.z = value; if (high == 5) to.z = value; }
    if (low == 6 || high == 6) { float value = spline_10(); if (low == 6) from.z = value; if (high == 6) to.z = value; }
    if (low == 7 || high == 7) { float value = spline_18(); if (low == 7) from.z = value; if (high == 7) to.z = value; }
    if (low == 8 || high == 8) { float value = spline_18(); if (low == 8) from.z = value; if (high == 8) to.z = value; }
    if (low == 9 || high == 9) { float value = spline_10(); if (low == 9) from.z = value; if (high == 9) to.z = value; }
    if (low == 10 || high == 10) { float value = spline_11(); if (low == 10) from.z = value; if (high == 10) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_20() {
    float at = v7;
    int i = -1;
    while (i < 2 && numbers[97 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[97 + low], to = numbers[97 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_21() {
    float at = v7;
    int i = -1;
    while (i < 2 && numbers[100 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[100 + low], to = numbers[100 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_22() {
    float at = v7;
    int i = -1;
    while (i < 4 && numbers[103 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 4);
    vec4 from = numbers[103 + low], to = numbers[103 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_23() {
    float at = v7;
    int i = -1;
    while (i < 4 && numbers[108 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 4);
    vec4 from = numbers[108 + low], to = numbers[108 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_24() {
    float at = v7;
    int i = -1;
    while (i < 4 && numbers[113 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 4);
    vec4 from = numbers[113 + low], to = numbers[113 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_25() {
    float at = v7;
    int i = -1;
    while (i < 2 && numbers[118 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[118 + low], to = numbers[118 + high];
    if (low == 1 || high == 1) { float value = spline_24(); if (low == 1) from.z = value; if (high == 1) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_26() {
    float at = v7;
    int i = -1;
    while (i < 4 && numbers[121 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 4);
    vec4 from = numbers[121 + low], to = numbers[121 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_27() {
    float at = v2;
    int i = -1;
    while (i < 10 && numbers[126 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 10);
    vec4 from = numbers[126 + low], to = numbers[126 + high];
    if (low == 0 || high == 0) { float value = spline_20(); if (low == 0) from.z = value; if (high == 0) to.z = value; }
    if (low == 1 || high == 1) { float value = spline_21(); if (low == 1) from.z = value; if (high == 1) to.z = value; }
    if (low == 2 || high == 2) { float value = spline_21(); if (low == 2) from.z = value; if (high == 2) to.z = value; }
    if (low == 3 || high == 3) { float value = spline_22(); if (low == 3) from.z = value; if (high == 3) to.z = value; }
    if (low == 4 || high == 4) { float value = spline_23(); if (low == 4) from.z = value; if (high == 4) to.z = value; }
    if (low == 5 || high == 5) { float value = spline_24(); if (low == 5) from.z = value; if (high == 5) to.z = value; }
    if (low == 6 || high == 6) { float value = spline_24(); if (low == 6) from.z = value; if (high == 6) to.z = value; }
    if (low == 7 || high == 7) { float value = spline_25(); if (low == 7) from.z = value; if (high == 7) to.z = value; }
    if (low == 8 || high == 8) { float value = spline_25(); if (low == 8) from.z = value; if (high == 8) to.z = value; }
    if (low == 9 || high == 9) { float value = spline_24(); if (low == 9) from.z = value; if (high == 9) to.z = value; }
    if (low == 10 || high == 10) { float value = spline_26(); if (low == 10) from.z = value; if (high == 10) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_28() {
    float at = v1;
    int i = -1;
    while (i < 9 && numbers[137 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 9);
    vec4 from = numbers[137 + low], to = numbers[137 + high];
    if (low == 5 || high == 5) { float value = spline_7(); if (low == 5) from.z = value; if (high == 5) to.z = value; }
    if (low == 6 || high == 6) { float value = spline_7(); if (low == 6) from.z = value; if (high == 6) to.z = value; }
    if (low == 7 || high == 7) { float value = spline_12(); if (low == 7) from.z = value; if (high == 7) to.z = value; }
    if (low == 8 || high == 8) { float value = spline_19(); if (low == 8) from.z = value; if (high == 8) to.z = value; }
    if (low == 9 || high == 9) { float value = spline_27(); if (low == 9) from.z = value; if (high == 9) to.z = value; }
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float depth(ivec2 place) {
    vec3 here = vec3(place.x, 63, place.y), column = vec3(place.x & ~3, 0, place.y & ~3);
    float sums[3];
    for (int n = 0; n < 3; n++) {
        vec4 what = numbers[155 + n];
        sums[n] = flat_noise(int(what.x), int(what.y), (n < 3 ? column : here).xz + what.zw);
    }
    v0 = 0.5078125;
    v1 = sums[0];
    v2 = sums[1];
    v3 = sums[2];
    v4 = abs(v3);
    v5 = v4 * 1.0 + -0.6666667;
    v6 = abs(v5);
    v7 = v6 * -3.0 + 1.0;
    v8 = spline_28();
    v9 = v8 * 1.0 + -0.50375;
    v10 = v0 + v9;
    return v10;
}

int estimate(ivec2 place) {
    float at = depth(place);
    int low = 0, high = 94;
    while (low < high) {
        int middle = (low + high) / 2;
        if (numbers[158 + middle].x <= at) low = middle + 1; else high = middle;
    }
    vec2 from = numbers[158 + max(low - 1, 0)].xy;
    if (low == 0 || low == 94) return int(from.y);
    vec2 to = numbers[158 + low].xy;
    return int(mix(from.y, to.y, (at - from.x) / (to.x - from.x)));
}

// How much a height between four others is like the drawing. Much more forgiving than the real look, because the height can
// be a few hundred blocks away from where it should be.
float rate(int kind, float height, float wanted, float off) {
    if (kind == 4) return height < SEA - 1.0 ? 1.0 : clamp(1.0 - (height - SEA) / 96.0, 0.0, 0.7);
    return clamp(1.0 - (abs(height - wanted) - off) / 120.0, 0.0, 1.0);
}
void main() {
    uint thread = gl_LocalInvocationID.x;
    uint seed = gl_WorkGroupID.x;
    if (seed >= count) return;
    start = seed * 8u * 196u;
    
    fetch_offsets(thread);
    barrier();
    for (int i = int(thread); i < size.x * size.y; i += 128) heights[i] = float(estimate(origin + ivec2(i % size.x, i / size.x) * step_size));
    if (thread == 0u) { best = 0u; close[0] = 0u; close[1] = 0u; }
    barrier();
    // Half of the threads take the even probes, and the others take the odd ones.
    int move = int(thread) % 64;
    int shift = move / 8 * size.x + move % 8;
    float score = 0.0;
    for (int p = int(thread) / 64; p < probe_count; p += 2) {
        Probe probe = probes[p];
        int cell = probe.what.w + shift;
        float height = mix(mix(heights[cell], heights[cell + 1], probe.part.x), mix(heights[cell + size.x], heights[cell + size.x + 1], probe.part.x), probe.part.y);
        score += probe.part.z * rate(probe.what.x, height, float(probe.what.y), float(probe.what.z));
    }
    parts[thread] = score;
    barrier();
    uint own = 0u;
    if (thread < 64u) {
        for (uint i = thread + 64u; i < 128u; i += 64u) score += parts[i];
        own = uint(clamp(score, 0.0, 1.0) * 65535.0);
        atomicMax(best, own);
    }
    barrier();
    if (thread < 64u && float(own) >= float(best) - margin * 65535.0) atomicOr(close[thread >> 5], 1u << (thread & 31u));
    barrier();
    if (thread == 0u) {
        // How many seeds have which score tells what the next ones need.
        atomicAdd(counts[best * 1024u >> 16], 1u);
        if (best < needed) return;
        uint slot = atomicAdd(kept, 1u);
        if (slot >= most) return;
        chosen[slot * 3u] = seed | best << 16;
        chosen[slot * 3u + 1u] = close[0];
        chosen[slot * 3u + 2u] = close[1];
        atomicMax(shuffles[0], ((slot + 1u) * octaves + 64u - 1u) / 64u);
        atomicMax(looks[0], slot + 1u);
    }
}
