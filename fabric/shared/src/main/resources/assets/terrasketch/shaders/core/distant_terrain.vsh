#version 330
#extension GL_ARB_separate_shader_objects : require

layout(std140) uniform View {
    mat4 Transform;
    vec4 FogColor;
    vec4 FogRange;
};

layout(std140) uniform Place {
    vec4 Offset;
    vec4 MaskOffset;
};

layout(location = 0) in vec3 Position;
layout(location = 1) in vec4 Color;
layout(location = 2) in uvec2 Sprite;
layout(location = 3) in vec4 Normal;

layout(location = 0) out vec3 blockPos;
layout(location = 1) out vec3 normal;
layout(location = 2) out vec3 tint;
layout(location = 3) out float eyeDistance;
layout(location = 4) flat out vec2 spriteStart;
layout(location = 5) flat out vec2 spriteSize;
layout(location = 6) flat out vec2 maskOffset;

void main() {
    vec3 pos = Position + Offset.xyz;
    gl_Position = Transform * vec4(pos, 1.0);

    blockPos = Position;
    normal = Normal.xyz;
    tint = Color.rgb;
    eyeDistance = length(pos);
    maskOffset = MaskOffset.xy;

    // The alpha channel holds the size of the sprite as two powers of two.
    int size = int(Color.a * 255.0 + 0.5);
    spriteStart = vec2(Sprite) / 32768.0;
    spriteSize = exp2(vec2(float(size / 16), float(size % 16))) / 32768.0;
}
