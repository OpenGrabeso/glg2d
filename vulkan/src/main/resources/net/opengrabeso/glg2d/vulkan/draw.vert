#version 450

layout(location = 0) in vec2 position;
layout(location = 1) in vec2 sourcePosition;
layout(location = 0) out vec2 uv;

layout(push_constant) uniform Draw {
    vec2 extent;
    uint color;
    float alpha;
    int offset;
    int width;
    int height;
    int interpolation;
} draw;

void main() {
    gl_Position = vec4(position / draw.extent * 2.0 - 1.0, 0.0, 1.0);
    uv = sourcePosition;
}
