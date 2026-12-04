#version 450

layout(location = 0) in vec2 uv;
layout(location = 0) out vec4 color;

layout(set = 0, binding = 0, std430) readonly buffer Pixels {
    uint rgba[];
};

layout(push_constant) uniform Draw {
    vec2 extent;
    uint color;
    float alpha;
    int offset;
    int width;
    int height;
    int interpolation;
} draw;

vec4 texel(ivec2 location) {
    ivec2 pixel = clamp(location, ivec2(0), ivec2(draw.width - 1, draw.height - 1));
    return unpackUnorm4x8(rgba[draw.offset + pixel.y * draw.width + pixel.x]);
}

vec4 cubicWeights(float t) {
    float t2 = t * t;
    float t3 = t2 * t;
    return vec4(-0.5 * t + t2 - 0.5 * t3,
                 1.0 - 2.5 * t2 + 1.5 * t3,
                 0.5 * t + 2.0 * t2 - 1.5 * t3,
                -0.5 * t2 + 0.5 * t3);
}

vec4 sampledColor() {
    if (draw.interpolation == 0) return texel(ivec2(floor(uv)));

    vec2 location = uv - 0.5;
    ivec2 base = ivec2(floor(location));
    vec2 f = fract(location);
    if (draw.interpolation == 1) {
        return mix(mix(texel(base), texel(base + ivec2(1, 0)), f.x),
                   mix(texel(base + ivec2(0, 1)), texel(base + ivec2(1, 1)), f.x), f.y);
    }

    vec4 xWeights = cubicWeights(f.x);
    vec4 yWeights = cubicWeights(f.y);
    vec4 result = vec4(0.0);
    for (int y = 0; y < 4; ++y) {
        for (int x = 0; x < 4; ++x) {
            result += xWeights[x] * yWeights[y] * texel(base + ivec2(x - 1, y - 1));
        }
    }
    result.a = clamp(result.a, 0.0, 1.0);
    result.rgb = clamp(result.rgb, 0.0, result.a);
    return result;
}

void main() {
    color = (draw.width == 0 ? unpackUnorm4x8(draw.color) : sampledColor()) * draw.alpha;
}
