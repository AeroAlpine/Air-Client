#version 330
#moj_import <minecraft:dynamictransforms.glsl>
#moj_import <minecraft:projection.glsl>

in vec3 Position;
in vec2 UV0;
in vec4 Color;
out vec2 point;
flat out vec2 extent;
flat out float radius;
flat out int kind;
flat out vec4 ink;

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
    vec2 data = abs(UV0);
    extent = mod(data,32768.0) * 0.125;
    radius = min(min(extent.x,extent.y),floor(data.x/32768.0)*0.25);
    kind = int(floor(data.y/32768.0));
    point = sign(UV0) * (extent + (kind == 5 ? 24.0 : 1.0));
    ink = Color * ColorModulator;
}
