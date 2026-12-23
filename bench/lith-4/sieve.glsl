#version 430 core
layout(local_size_x = 128) in;
struct Probe { ivec4 what; vec4 part; };
layout(std430, binding = 1) readonly buffer Tables { uint shuffled[]; };
layout(std430, binding = 5) buffer Chosen { uint kept; uint shuffles[3]; uint looks[3]; uint padding; uint counts[1024]; uint chosen[]; };
layout(std430, binding = 6) readonly buffer Probes { Probe probes[]; };
layout(location = 0) uniform uint count;
layout(std430, binding = 0) readonly buffer Seeds { uvec4 seeds[]; };
uvec2 world;
void find_world(uint seed) { uvec4 two = seeds[count + (seed >> 1)]; world = (seed & 1u) == 0u ? two.xy : two.zw; }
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
layout(std140, binding = 0) uniform Numbers { vec4 numbers[409]; };
shared float heights[512];
shared float parts[128];
shared uint best;
shared uint close[2];
const float SEA = 63.0;
uint start;
// The tables stay where they are. A copy in the fast memory would leave less of it for other seeds.
uint four(int octave, int index) { return shuffled[start + uint(octave * 196 + index)]; }
// Where each of them starts is needed every time, and is only a few numbers.
shared vec4 offsets[34];
void fetch_offsets(uint thread) {
    for (uint i = thread; i < 34u; i += 128u) {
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
float fast_1_15(vec3 place) {
    int seed = int(world.x) + 64209406;
    place *= 0.0014;
    place = dot(place, vec3(2.0 / 3.0)) - place;
    float sum = 0.0, weight = 0.27105558;
    for (int i = 0; i < 4; i++) {
        if ((15u >> i & 1u) != 0u) { float noise = fast_simplex(seed, place); sum += (1.0 - 2.0 * abs(noise)) * weight; }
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
float fast_3_0(vec3 place) {
    int seed = int(world.x) + 2663424;
    place *= 0.00325;
    place = dot(place, vec3(2.0 / 3.0)) - place;
    float sum = 0.0, weight = 0.4040721;
    for (int i = 0; i < 0; i++) {
        if ((0u >> i & 1u) != 0u) { float noise = fast_simplex(seed, place); sum += (1.0 - 2.0 * abs(noise)) * weight; }
        seed++;
        place *= 1.6;
        weight *= 0.6;
    }
    return sum;
}
float fast_4_0(vec3 place) {
    int seed = int(world.x) + 7264782;
    place *= 0.00325;
    place = dot(place, vec3(2.0 / 3.0)) - place;
    float sum = 0.0, weight = 0.4040721;
    for (int i = 0; i < 0; i++) {
        if ((0u >> i & 1u) != 0u) { float noise = fast_simplex(seed, place); sum += (1.0 - 2.0 * abs(noise)) * weight; }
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
float v0, v1, v2, v3, v4, v5, v6, v7, v8, v9, v10, v11, v12, v13, v14, v15, v16, v17, v18, v19, v20, v21, v22, v23, v24, v25, v26, v27, v28, v29, v30, v31, v32, v33, v34, v35, v36, v37, v38, v39, v40, v41, v42, v43, v44, v45, v46, v47, v48, v49, v50, v51, v52, v53, v54, v55, v56, v57, v58, v59, v60, v61, v62, v63, v64, v65, v66, v67, v68, v69, v70, v71, v72, v73, v74, v75, v77, v84, v85, v86, v87, v88, v89, v90, v91, v92, v93, v94, v95, v96, v97, v98, v99, v100, v101, v102, v103, v104, v105, v106, v107, v108, v109, v110, v111, v112, v113, v114, v115, v116, v117, v118, v119, v120, v121, v122, v123, v124, v125, v126, v127, v128, v129, v130, v131, v132, v133, v134, v135, v136, v137, v138, v139, v140, v141, v142, v143, v144, v145, v146, v147, v148, v149, v150, v151, v152, v153, v154, v155, v156, v157, v158, v159, v160, v161, v162, v163, v164, v165, v166, v167, v168, v169, v170, v171, v172, v173, v174, v175, v176, v177, v178, v179, v180, v181, v182, v183, v184, v185, v186, v187, v188, v189, v190, v191, v192, v193, v194, v195, v196, v197, v198, v199, v200, v201, v202, v203, v204, v205, v206, v207, v208, v209, v210, v211, v212, v213, v214, v215, v216, v217, v218, v219, v220, v221, v222, v223, v224, v225, v226, v227, v228, v229, v230, v231, v232, v233, v234, v235, v236, v237, v238, v239, v240, v241, v242, v243, v244, v245, v246, v247, v248, v249, v250, v251, v252, v253, v254, v255, v256, v257, v258, v259, v260, v261, v262, v263, v264, v265, v266, v267, v268, v269, v270, v271, v272, v273, v274, v275, v276, v277, v278, v279, v280, v281, v282, v283, v284, v285, v286, v287, v288, v289, v290, v291, v292, v293, v294, v295, v296, v297, v298, v299, v300, v301, v302, v303, v304, v305, v306, v307, v308, v309, v310, v311, v312, v313, v314, v315, v316, v317, v318, v319, v320, v321, v322, v323, v324, v325, v326, v327, v328, v329, v330, v331, v332, v333, v334, v335, v336, v337, v338, v339, v340, v341, v342;
float spline_0() {
    float at = v0;
    int i = -1;
    while (i < 2 && numbers[0 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[0 + low], to = numbers[0 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_1() {
    float at = v4;
    int i = -1;
    while (i < 2 && numbers[3 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[3 + low], to = numbers[3 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_2() {
    float at = v5;
    int i = -1;
    while (i < 1 && numbers[6 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[6 + low], to = numbers[6 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_3() {
    float at = v7;
    int i = -1;
    while (i < 1 && numbers[8 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[8 + low], to = numbers[8 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_4() {
    float at = v21;
    int i = -1;
    while (i < 1 && numbers[10 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[10 + low], to = numbers[10 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_5() {
    float at = v27;
    int i = -1;
    while (i < 4 && numbers[12 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 4);
    vec4 from = numbers[12 + low], to = numbers[12 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_6() {
    float at = v29;
    int i = -1;
    while (i < 1 && numbers[17 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[17 + low], to = numbers[17 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_7() {
    float at = v34;
    int i = -1;
    while (i < 1 && numbers[19 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[19 + low], to = numbers[19 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_8() {
    float at = v37;
    int i = -1;
    while (i < 5 && numbers[21 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 5);
    vec4 from = numbers[21 + low], to = numbers[21 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_9() {
    float at = v50;
    int i = -1;
    while (i < 4 && numbers[27 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 4);
    vec4 from = numbers[27 + low], to = numbers[27 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_10() {
    float at = v52;
    int i = -1;
    while (i < 1 && numbers[32 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[32 + low], to = numbers[32 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_11() {
    float at = v53;
    int i = -1;
    while (i < 4 && numbers[34 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 4);
    vec4 from = numbers[34 + low], to = numbers[34 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_12() {
    float at = v4;
    int i = -1;
    while (i < 2 && numbers[39 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[39 + low], to = numbers[39 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_13() {
    float at = v58;
    int i = -1;
    while (i < 4 && numbers[42 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 4);
    vec4 from = numbers[42 + low], to = numbers[42 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_14() {
    float at = v5;
    int i = -1;
    while (i < 1 && numbers[47 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[47 + low], to = numbers[47 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_15() {
    float at = v86;
    int i = -1;
    while (i < 1 && numbers[49 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[49 + low], to = numbers[49 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_16() {
    float at = v90;
    int i = -1;
    while (i < 3 && numbers[51 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 3);
    vec4 from = numbers[51 + low], to = numbers[51 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_17() {
    float at = v95;
    int i = -1;
    while (i < 1 && numbers[55 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[55 + low], to = numbers[55 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_18() {
    float at = v4;
    int i = -1;
    while (i < 3 && numbers[57 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 3);
    vec4 from = numbers[57 + low], to = numbers[57 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_19() {
    float at = v113;
    int i = -1;
    while (i < 13 && numbers[61 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 13);
    vec4 from = numbers[61 + low], to = numbers[61 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_20() {
    float at = v125;
    int i = -1;
    while (i < 5 && numbers[75 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 5);
    vec4 from = numbers[75 + low], to = numbers[75 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_21() {
    float at = v95;
    int i = -1;
    while (i < 3 && numbers[81 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 3);
    vec4 from = numbers[81 + low], to = numbers[81 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_22() {
    float at = v113;
    int i = -1;
    while (i < 7 && numbers[85 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 7);
    vec4 from = numbers[85 + low], to = numbers[85 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_23() {
    float at = v95;
    int i = -1;
    while (i < 1 && numbers[93 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[93 + low], to = numbers[93 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_24() {
    float at = v4;
    int i = -1;
    while (i < 1 && numbers[95 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[95 + low], to = numbers[95 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_25() {
    float at = v142;
    int i = -1;
    while (i < 2 && numbers[97 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[97 + low], to = numbers[97 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_26() {
    float at = v137;
    int i = -1;
    while (i < 1 && numbers[100 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[100 + low], to = numbers[100 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_27() {
    float at = v146;
    int i = -1;
    while (i < 2 && numbers[102 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[102 + low], to = numbers[102 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_28() {
    float at = v151;
    int i = -1;
    while (i < 5 && numbers[105 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 5);
    vec4 from = numbers[105 + low], to = numbers[105 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_29() {
    float at = v154;
    int i = -1;
    while (i < 1 && numbers[111 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[111 + low], to = numbers[111 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_30() {
    float at = v159;
    int i = -1;
    while (i < 7 && numbers[113 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 7);
    vec4 from = numbers[113 + low], to = numbers[113 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_31() {
    float at = v154;
    int i = -1;
    while (i < 1 && numbers[121 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[121 + low], to = numbers[121 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_32() {
    float at = v28;
    int i = -1;
    while (i < 1 && numbers[123 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[123 + low], to = numbers[123 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_33() {
    float at = v53;
    int i = -1;
    while (i < 2 && numbers[125 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[125 + low], to = numbers[125 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_34() {
    float at = v177;
    int i = -1;
    while (i < 2 && numbers[128 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[128 + low], to = numbers[128 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_35() {
    float at = v181;
    int i = -1;
    while (i < 2 && numbers[131 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[131 + low], to = numbers[131 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_36() {
    float at = v184;
    int i = -1;
    while (i < 2 && numbers[134 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[134 + low], to = numbers[134 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_37() {
    float at = v185;
    int i = -1;
    while (i < 1 && numbers[137 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[137 + low], to = numbers[137 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_38() {
    float at = v188;
    int i = -1;
    while (i < 10 && numbers[139 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 10);
    vec4 from = numbers[139 + low], to = numbers[139 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_39() {
    float at = v194;
    int i = -1;
    while (i < 4 && numbers[150 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 4);
    vec4 from = numbers[150 + low], to = numbers[150 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_40() {
    float at = v53;
    int i = -1;
    while (i < 2 && numbers[155 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[155 + low], to = numbers[155 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_41() {
    float at = v206;
    int i = -1;
    while (i < 3 && numbers[158 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 3);
    vec4 from = numbers[158 + low], to = numbers[158 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_42() {
    float at = v215;
    int i = -1;
    while (i < 2 && numbers[162 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[162 + low], to = numbers[162 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_43() {
    float at = v217;
    int i = -1;
    while (i < 3 && numbers[165 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 3);
    vec4 from = numbers[165 + low], to = numbers[165 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_44() {
    float at = v224;
    int i = -1;
    while (i < 1 && numbers[169 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[169 + low], to = numbers[169 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_45() {
    float at = v206;
    int i = -1;
    while (i < 4 && numbers[171 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 4);
    vec4 from = numbers[171 + low], to = numbers[171 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_46() {
    float at = v232;
    int i = -1;
    while (i < 3 && numbers[176 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 3);
    vec4 from = numbers[176 + low], to = numbers[176 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_47() {
    float at = v248;
    int i = -1;
    while (i < 1 && numbers[180 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[180 + low], to = numbers[180 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_48() {
    float at = v53;
    int i = -1;
    while (i < 1 && numbers[182 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[182 + low], to = numbers[182 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_49() {
    float at = v28;
    int i = -1;
    while (i < 1 && numbers[184 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[184 + low], to = numbers[184 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_50() {
    float at = v259;
    int i = -1;
    while (i < 4 && numbers[186 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 4);
    vec4 from = numbers[186 + low], to = numbers[186 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_51() {
    float at = v4;
    int i = -1;
    while (i < 2 && numbers[191 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[191 + low], to = numbers[191 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_52() {
    float at = v269;
    int i = -1;
    while (i < 3 && numbers[194 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 3);
    vec4 from = numbers[194 + low], to = numbers[194 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_53() {
    float at = v4;
    int i = -1;
    while (i < 2 && numbers[198 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[198 + low], to = numbers[198 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_54() {
    float at = v53;
    int i = -1;
    while (i < 1 && numbers[201 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[201 + low], to = numbers[201 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_55() {
    float at = v280;
    int i = -1;
    while (i < 2 && numbers[203 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[203 + low], to = numbers[203 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_56() {
    float at = v28;
    int i = -1;
    while (i < 2 && numbers[206 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[206 + low], to = numbers[206 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_57() {
    float at = v286;
    int i = -1;
    while (i < 2 && numbers[209 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[209 + low], to = numbers[209 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_58() {
    float at = v7;
    int i = -1;
    while (i < 1 && numbers[212 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[212 + low], to = numbers[212 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_59() {
    float at = v53;
    int i = -1;
    while (i < 1 && numbers[214 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[214 + low], to = numbers[214 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_60() {
    float at = v59;
    int i = -1;
    while (i < 2 && numbers[216 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[216 + low], to = numbers[216 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_61() {
    float at = v300;
    int i = -1;
    while (i < 3 && numbers[219 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 3);
    vec4 from = numbers[219 + low], to = numbers[219 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_62() {
    float at = v304;
    int i = -1;
    while (i < 3 && numbers[223 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 3);
    vec4 from = numbers[223 + low], to = numbers[223 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_63() {
    float at = v309;
    int i = -1;
    while (i < 3 && numbers[227 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 3);
    vec4 from = numbers[227 + low], to = numbers[227 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_64() {
    float at = v321;
    int i = -1;
    while (i < 1 && numbers[231 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[231 + low], to = numbers[231 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_65() {
    float at = v327;
    int i = -1;
    while (i < 1 && numbers[233 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 1);
    vec4 from = numbers[233 + low], to = numbers[233 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_66() {
    float at = v331;
    int i = -1;
    while (i < 2 && numbers[235 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[235 + low], to = numbers[235 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float spline_67() {
    float at = v341;
    int i = -1;
    while (i < 2 && numbers[238 + i + 1].x <= at) i++;
    int low = max(i, 0), high = min(i + 1, 2);
    vec4 from = numbers[238 + low], to = numbers[238 + high];
    if (low == high || i < 0) return from.z + from.y * (at - from.x);
    return bend(at, from.x, to.x, from.z, to.z, from.y, to.y);
}
float depth(ivec2 place) {
    vec3 here = vec3(place.x, 63, place.y), column = vec3(place.x & ~3, 0, place.y & ~3);
    float sums[40];
    for (int n = 0; n < 40; n++) {
        vec4 what = numbers[275 + n];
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
    v84 = 4000.0;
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
    v199 = fast_1_15(column * vec3(0.35, 0.0, 0.35) + vec3(v198, 0.0, 0.0));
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
    v220 = fast_3_0(column * vec3(0.35, 0.0, 0.35) + vec3(v219, 0.0, 0.0));
    v221 = fast_4_0(column * vec3(0.35, 0.0, 0.35) + vec3(0.0, 0.0, v219));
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
        if (numbers[315 + middle].x <= at) low = middle + 1; else high = middle;
    }
    vec2 from = numbers[315 + max(low - 1, 0)].xy;
    if (low == 0 || low == 94) return int(from.y);
    vec2 to = numbers[315 + low].xy;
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
    start = seed * 34u * 196u;
    find_world(seed);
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
