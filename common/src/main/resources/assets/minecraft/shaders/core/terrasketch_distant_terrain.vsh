#version 150

in vec3 Position;
in vec4 Color;
in ivec2 UV2;
in vec3 Normal;

uniform mat4 ModelViewMat;
uniform mat4 ProjMat;
uniform vec3 ChunkOffset;

out vec3 blockPos;
out vec3 normal;
out vec3 tint;
out float eyeDistance;
flat out vec2 spriteStart;
flat out vec2 spriteSize;

void main() {
    vec3 pos = Position + ChunkOffset;
    gl_Position = ProjMat * ModelViewMat * vec4(pos, 1.0);
    blockPos = Position;
    normal = Normal;
    tint = Color.rgb;
    eyeDistance = length(pos);

    // The alpha channel holds the size of the sprite as two powers of two.
    int size = int(Color.a * 255.0 + 0.5);
    spriteStart = vec2(UV2) / 32768.0;
    spriteSize = exp2(vec2(float(size / 16), float(size % 16))) / 32768.0;
}
