#version 150

uniform sampler2D Sampler0;
uniform sampler2D Sampler3;

uniform vec2 MaskOffset;
uniform float FogStart;
uniform float FogEnd;
uniform vec4 FogColor;

in vec3 blockPos;
in vec3 normal;
in vec3 tint;
in float eyeDistance;
flat in vec2 spriteStart;
flat in vec2 spriteSize;

out vec4 fragColor;

void main() {
    // Leave out places where real chunks are drawn.
    ivec2 chunk = ivec2(floor((blockPos.xz - normal.xz * 0.05 + MaskOffset) / 16.0));
    ivec2 maskSize = textureSize(Sampler3, 0);

    if (all(greaterThanEqual(chunk, ivec2(0))) && all(lessThan(chunk, maskSize)) && texelFetch(Sampler3, chunk, 0).r > 0.5) {
        discard;
    }

    // Repeat the texture for every block, no matter how large the face is.
    vec2 uv = abs(normal.y) > 0.5 ? blockPos.xz : vec2(abs(normal.x) > 0.5 ? blockPos.z : blockPos.x, -blockPos.y);
    vec4 color = textureGrad(Sampler0, spriteStart + fract(uv) * spriteSize, dFdx(uv) * spriteSize, dFdy(uv) * spriteSize);

    // Holes between leaves show the shade inside of the tree.
    vec3 lit = mix(vec3(0.16), color.rgb, color.a) * tint;
    float fog = smoothstep(FogStart, FogEnd, eyeDistance);
    fragColor = vec4(mix(lit, FogColor.rgb, fog), 1.0);
}
