#version 430 core
layout(local_size_x = 64) in;
layout(std430, binding = 0) readonly buffer Seeds { uvec4 seeds[]; };
layout(std430, binding = 1) writeonly buffer Tables { uint result[]; };
layout(std140, binding = 0) uniform Names { uvec4 names[192]; };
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

void main() {
    uint work = gl_WorkGroupID.x * 64u + gl_LocalInvocationID.x;
    uint seed = work / 64u;
    uint octave = work % 64u;
    if (seed >= seed_count()) return;
    state = names[octave * 3u] ^ seeds[seed_at(seed)];
    if (names[octave * 3u + 2u].x == 1u) { next(); next(); }
    uvec2 low = next();
    uvec2 high = next();
    state = names[octave * 3u + 1u] ^ uvec4(low, high);
    uint start = work * 196u;
    vec3 offset = vec3(next_offset(), 0.0, 0.0);
    offset.y = next_offset();
    offset.z = next_offset();
    float height = fract(offset.y);
    result[start + 192u] = floatBitsToUint(offset.x);
    result[start + 193u] = floatBitsToUint(height);
    result[start + 194u] = floatBitsToUint(offset.z);
    result[start + 195u] = floatBitsToUint(height * height * height * (height * (height * 6.0 - 15.0) + 10.0));
    uint own = gl_LocalInvocationID.x;
    for (uint i = 0u; i < 64u; i++) table[own + i * 64u] = i * 0x04040404u + 0x03020100u;
    for (uint i = 0u; i < 256u; i++) {
        uint other = i + next_below(256u - i);
        uint first = own + (i >> 2) * 64u, second = own + (other >> 2) * 64u;
        uint a = table[first] >> ((i & 3u) << 3) & 255u;
        uint b = table[second] >> ((other & 3u) << 3) & 255u;
        table[first] ^= (a ^ b) << ((i & 3u) << 3);
        table[second] ^= (a ^ b) << ((other & 3u) << 3);
    }
    // The last lookup only decides between 16 directions, so those of two neighbours fit in one byte.
    for (uint i = 0u; i < 64u; i++) {
        uint word = table[own + i * 64u] & 0x0f0f0f0fu;
        uint after = table[own + (i + 1u & 63u) * 64u] & 15u;
        result[start + i] = word | (word >> 8 | after << 24) << 4;
    }
    // Most noise is read at height 0 only, where the first two of three lookups are always the same ones.
    uint up = uint(offset.y);
    for (uint i = 0u; i < 256u; i += 2u) {
        uint pairs = 0u;
        for (uint side = 0u; side < 4u; side++) {
            uint cell = i + (side >> 1);
            uint below = (table[own + (cell >> 2) * 64u] >> ((cell & 3u) << 3) & 255u) + up + (side & 1u) & 255u;
            pairs |= (table[own + (below >> 2) * 64u] >> ((below & 3u) << 3) & 255u) << (side << 3);
        }
        result[start + 64u + (i >> 1)] = pairs;
    }
}
