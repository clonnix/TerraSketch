#version 330
#extension GL_ARB_separate_shader_objects : require

layout(std140) uniform View {
    mat4 Transform;
    vec4 FogColor;
    vec4 FogRange;
};

uniform sampler2D Blocks;
uniform sampler2D Mask;

layout(location = 0) in vec3 blockPos;
layout(location = 1) in vec3 normal;
layout(location = 2) in vec3 tint;
layout(location = 3) in float eyeDistance;
layout(location = 4) flat in vec2 spriteStart;
layout(location = 5) flat in vec2 spriteSize;
layout(location = 6) flat in vec2 maskOffset;

layout(location = 0) out vec4 fragColor;

void main() {
    // Leave out places where real chunks are drawn.
    ivec2 chunk = ivec2(floor((blockPos.xz - normal.xz * 0.05 + maskOffset) / 16.0));
    ivec2 maskSize = textureSize(Mask, 0);

    if (all(greaterThanEqual(chunk, ivec2(0))) && all(lessThan(chunk, maskSize)) && texelFetch(Mask, chunk, 0).r > 0.5) {
        discard;
    }

    // Repeat the texture for every block, no matter how large the face is.
    vec2 uv = abs(normal.y) > 0.5 ? blockPos.xz : vec2(abs(normal.x) > 0.5 ? blockPos.z : blockPos.x, -blockPos.y);
    vec4 color = textureGrad(Blocks, spriteStart + fract(uv) * spriteSize, dFdx(uv) * spriteSize, dFdy(uv) * spriteSize);

    // Holes between leaves show the shade inside of the tree.
    vec3 lit = mix(vec3(0.16), color.rgb, color.a) * tint;
    float fog = smoothstep(FogRange.x, FogRange.y, eyeDistance);
    fragColor = vec4(mix(lit, FogColor.rgb, fog), 1.0);
}
