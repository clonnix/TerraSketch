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
layout(location = 2) in vec2 UV0;

layout(location = 0) out vec4 color;
layout(location = 1) out vec2 uv;

void main() {
    gl_Position = Transform * vec4(Position + Offset.xyz, 1.0);
    color = Color;
    uv = UV0;
}
