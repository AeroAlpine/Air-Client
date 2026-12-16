#version 330
uniform sampler2D Sampler0;
in vec2 localUV;
in vec4 pigment;
out vec4 fragColor;

void main() {
    // Integrate the footprint in premultiplied space to preserve thin strokes.
    vec2 dx = dFdx(localUV);
    vec2 dy = dFdy(localUV);
    vec4 ink = vec4(0.0);
    vec2 center = localUV;
#ifdef BRISTLE
    // Keep fine strokes readable at small sizes. Pigment varies along the stroke, never over time.
    vec2 p = localUV * vec2(textureSize(Sampler0,0));
    float tooth = sin(.6*p.x+1.23*p.y) + .5*sin(2.44*p.x-.83*p.y);
    center += (.13*tooth)*dy;
#endif
    for (int i=0; i<4; ++i) for (int j=0; j<4; ++j) {
        vec2 uv = center + (float(i)-1.5)*.25*dx + (float(j)-1.5)*.25*dy;
        vec4 tap = texture(Sampler0,uv);
        ink += vec4(tap.rgb * tap.a,tap.a);
    }
    fragColor = vec4(ink.rgb / max(.0001,ink.a), ink.a/16.) * pigment;
#ifdef BRISTLE
    fragColor.rgb *= vec3(.96,.97,1.) + tooth*.105;
#endif
}
