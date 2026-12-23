#version 430 core
layout(local_size_x = 64) in;
layout(std430, binding = 0) readonly buffer Seeds { uvec4 seeds[]; };
// Written four at a time, because every single write is a lot of work for the memory.
layout(std430, binding = 1) writeonly buffer Tables { uvec4 result[]; };
layout(std140, binding = 0) uniform Names { uvec4 names[238]; };
layout(location = 0) uniform uint count;
// Which seeds are left if there was a sieve, with the score that they had there.
layout(std430, binding = 5) readonly buffer Chosen { uint kept; uint shuffles[3]; uint looks[3]; uint padding; uint counts[1024]; uint chosen[]; };
layout(location = 10) uniform uint most_chosen;
uint seed_count() { return most_chosen == 0u ? count : min(kept, most_chosen); }
uint seed_at(uint slot) { return most_chosen == 0u ? slot : chosen[slot * 3u] & 65535u; }
uint score_at(uint slot) { return most_chosen == 0u ? 0u : chosen[slot * 3u] >> 16; }
// The moves of the sieve that are worth a look, one bit for each.
uvec2 close_at(uint slot) { return most_chosen == 0u ? uvec2(~0u) : uvec2(chosen[slot * 3u + 1u], chosen[slot * 3u + 2u]); }
// All threads work on the same place of their own table at the same time. The numbers of different threads are next to each
// other, because a card can only read numbers together that are.
shared uint table[64 * 64];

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

uint own;
int up;
uint four(uint index) { return table[own + index * 64u]; }
int entry(int index) { index &= 255; return int(four(uint(index >> 2)) >> ((index & 3) << 3) & 255u); }
uint two_ways(uint i) {
    uint word = four(i) & 0x0f0f0f0fu;
    return word | (word >> 8 | four(i + 1u & 63u) << 24 & 0x0f000000u) << 4;
}
uint two_pairs(uint i) {
    int a = entry(int(i)) + up, b = entry(int(i) + 1) + up;
    return uint(entry(a) | entry(a + 1) << 8 | entry(b) << 16 | entry(b + 1) << 24);
}
ivec2 above(int x) { int at = entry(x) + up; return ivec2(entry(at), entry(at + 1)); }
// The directions of 16 corners behind each other, with 4 bits for each. Those are next to each other in the table.
uvec2 line(int from, int count) {
    uvec2 all = uvec2(0u);
    int shift = (from & 3) << 3;
    uint word = four(uint(from >> 2 & 63));
    for (int i = 0; i < count; i += 4) {
        uint after = four(uint((from + i + 4) >> 2 & 63));
        uint some = (shift == 0 ? word : word >> shift | after << (32 - shift)) & 0x0f0f0f0fu;
        some = (some | some >> 4) & 0x00ff00ffu;
        some = (some | some >> 8) & 0xffffu;
        if (i < 8) all.x |= some << (i << 2); else all.y |= some << (i - 8 << 2);
        word = after;
    }
    return all;
}
// Two of them that are next to each other.
uint two_of(uvec2 line, int at) { return (at < 7 ? line.x >> (at << 2) : at == 7 ? line.x >> 28 | line.y << 4 : line.y >> (at - 8 << 2)) & 255u; }
uint two_at(int at) { return uint(entry(at) & 15 | (entry(at + 1) & 15) << 4); }
uvec4 ready;
uint ready_count, ready_place;
void put(uint word) {
    ready = uvec4(ready.yzw, word);
    ready_count++;
    if ((ready_count & 3u) == 0u) result[ready_place++] = ready;
}
void main() {
    uint octave = gl_WorkGroupID.y;
    own = gl_LocalInvocationID.x;
    uint seed = gl_WorkGroupID.x * 64u + own;
    if (seed >= seed_count()) return;
    state = names[octave * 3u] ^ seeds[seed_at(seed)];
    if (names[octave * 3u + 2u].x == 1u) { next(); next(); }
    uvec2 low = next();
    uvec2 high = next();
    state = names[octave * 3u + 1u] ^ uvec4(low, high);
    vec3 offset = vec3(next_offset(), 0.0, 0.0);
    offset.y = next_offset();
    offset.z = next_offset();
    up = int(offset.y);
    float height = fract(offset.y), blend = height * height * height * (height * (height * 6.0 - 15.0) + 10.0);
    for (uint i = 0u; i < 64u; i++) table[own + i * 64u] = i * 0x04040404u + 0x03020100u;
    for (uint i = 0u; i < 256u; i++) {
        uint other = i + next_below(256u - i);
        uint first = own + (i >> 2) * 64u, second = own + (other >> 2) * 64u;
        uint a = table[first] >> ((i & 3u) << 3) & 255u;
        uint b = table[second] >> ((other & 3u) << 3) & 255u;
        table[first] ^= (a ^ b) << ((i & 3u) << 3);
        table[second] ^= (a ^ b) << ((other & 3u) << 3);
    }
    uvec4 own_layers = names[28u * 3u + octave];
    ivec4 region = ivec4(names[28u * 4u]);
    int step_size = int(names[28u * 4u + 1u].x);
    for (uint layer = own_layers.x; layer < own_layers.y; layer++) {
        uvec4 what = names[114u + layer * 2u];
        vec3 layout_of = uintBitsToFloat(names[114u + layer * 2u + 1u].xyz);
        uint start = seed * 1514u + what.x;
        int cells = int(what.y);
        ivec2 clear = what.z == 1u ? ivec2(~3) : ivec2(~0);
        ready_count = 0u;
        ready_place = start + 1u;
        if (cells == 0) {
            // One cell for each place of the lattice.
            result[start] = floatBitsToUint(vec4(offset.xz, height, blend));
            for (int column = 0; column < region.z; column++) {
                int x = int(floor((float(region.x + column * step_size & clear.x) + layout_of.y) * layout_of.x + offset.x));
                ivec2 west = above(x), east = above(x + 1);
                for (int row = 0; row < region.w; row++) {
                    int z = int(floor((float(region.y + row * step_size & clear.y) + layout_of.z) * layout_of.x + offset.z));
                    put(two_at(west.x + z) | two_at(west.y + z) << 8 | two_at(east.x + z) << 16 | two_at(east.y + z) << 24);
                }
            }
            while ((ready_count & 3u) != 0u) put(0u);
            continue;
        }
        vec2 place = vec2((layout_of.x < 0.0 ? region.xy + (region.zw - 1) * step_size : region.xy) & clear) + layout_of.yz;
        vec2 cell = floor(place * layout_of.x + offset.xz);
        ivec2 base = ivec2(cell);
        result[start] = floatBitsToUint(vec4(offset.xz - cell, height, blend));
        ivec2 at = above(base.x) + base.y;
        uvec2 west_low = line(at.x, cells + 1), west_high = line(at.y, cells + 1);
        for (int x = 1; x <= cells; x++) {
            at = above(base.x + x) + base.y;
            uvec2 east_low = line(at.x, cells + 1), east_high = line(at.y, cells + 1);
            for (int z = 0; z < cells; z++) put(two_of(west_low, z) | two_of(west_high, z) << 8 | two_of(east_low, z) << 16 | two_of(east_high, z) << 24);
            west_low = east_low;
            west_high = east_high;
        }
        while ((ready_count & 3u) != 0u) put(0u);
    }
    if (own_layers.z != 0xffffffffu) {
        uint start = seed * 1514u + own_layers.z;
        // The last lookup only decides between 16 directions, so those of two neighbours fit in one byte.
        for (uint i = 0u; i < 64u; i += 4u) result[start + (i >> 2)] = uvec4(two_ways(i), two_ways(i + 1u), two_ways(i + 2u), two_ways(i + 3u));
        // Most noise is read at height 0 only, where the first two of three lookups are always the same ones.
        for (uint i = 0u; i < 256u; i += 8u) result[start + 16u + (i >> 3)] = uvec4(two_pairs(i), two_pairs(i + 2u), two_pairs(i + 4u), two_pairs(i + 6u));
        result[start + 48u] = floatBitsToUint(vec4(offset.x, height, offset.z, blend));
    }
}
