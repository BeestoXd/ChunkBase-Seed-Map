#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:dynamictransforms.glsl>

uniform sampler2D Sampler0;

layout(location = 0) in vec2 texCoord0;
layout(location = 1) in vec4 vertexColor;
layout(location = 2) in vec3 fromEye;

layout(location = 0) out vec4 fragColor;

// Textures with holes carry this alpha in their vertices.
const float CUTOUT_MARK = 0.998;

void main() {
    vec4 color = texture(Sampler0, texCoord0);
    if (vertexColor.a < CUTOUT_MARK) {
        // The smaller versions of leaves and plants mix in the black of their holes. Averaging a few spots of the
        // full texture instead keeps their color from any distance.
        vec2 across = dFdx(texCoord0) * 0.25;
        vec2 down = dFdy(texCoord0) * 0.25;
        vec4 sum = vec4(0.0);
        for (int i = 0; i < 4; i++) {
            vec2 spot = texCoord0 + across * ((i & 1) == 0 ? -1.0 : 1.0) + down * (i < 2 ? -1.0 : 1.0);
            vec4 texel = textureLod(Sampler0, spot, 0.0);
            sum += vec4(texel.rgb * texel.a, texel.a);
        }
        color = vec4(sum.rgb / max(sum.a, 0.001), sum.a * 0.25);
    }
    if (color.a < ALPHA_CUTOUT) {
        discard;
    }
    color.rgb *= vertexColor.rgb;
    // ColorModulator holds the color of the sky, TextureMat the distances over which the ground fades into it.
    float haze = clamp((length(fromEye) - TextureMat[0][0]) / (TextureMat[1][1] - TextureMat[0][0]), 0.0, 1.0);
    fragColor = vec4(mix(color.rgb, ColorModulator.rgb, haze * haze), color.a);
}
