#version 330
#extension GL_ARB_separate_shader_objects : require

uniform sampler2D Blocks;

layout(location = 0) in vec4 color;
layout(location = 1) in vec2 uv;

layout(location = 0) out vec4 fragColor;

void main() {
    vec4 found = texture(Blocks, uv) * color;

#ifndef TRANSLUCENT
    if (found.a < 0.5) {
        discard;
    }

    found.a = 1.0;
#endif

    fragColor = found;
}
