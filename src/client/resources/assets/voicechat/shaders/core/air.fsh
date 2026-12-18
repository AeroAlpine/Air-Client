#version 330
#ifdef OIL
uniform sampler2D Sampler0;
#endif
#ifdef FROST
uniform sampler2D Sampler0;
uniform sampler2D Sampler1;
#endif
in vec2 point;
flat in vec2 extent;
flat in float radius;
flat in int kind;
flat in vec4 ink;
out vec4 fragColor;

void main() {
    vec2 q = abs(point) - extent + radius;
    float d = length(max(q,0.0)) + min(max(q.x,q.y),0.0) - radius;
    float pixel = max(length(vec2(dFdx(point.x),dFdy(point.x))),0.001);
    float aa = max(fwidth(d),pixel) * .55;
    float alpha = 1.0 - smoothstep(-aa,aa,d);
    vec3 rgb = ink.rgb;
    vec2 uv = .5 + .5 * point / extent;
    if (kind == 1) alpha *= smoothstep(-1.25*pixel-aa,-1.25*pixel+aa,d);
    if (kind == 2 || kind == 6) {
        // Opaque matte surface with a fine ink keyline. No scene sampling or refraction.
        float edge = 1.0-smoothstep(0.0,1.25*pixel,abs(d+.5*pixel));
        rgb += vec3(.016,.023,.034) * (1.-uv.y);
#ifdef OIL
        // Preserve the paint's scale on wide and narrow panels, with a quiet value range behind type.
        float aspect = (extent.x/extent.y) * (9./16.);
        vec2 cover = min(vec2(1.),vec2(aspect,1./aspect));
        vec3 paint = texture(Sampler0,.5+(uv-.5)*cover).rgb;
        rgb = mix(rgb, paint,.82);
        rgb += edge*vec3(.09,.13,.22);
#else
        rgb += edge * vec3(.078,.106,.145);
#endif
    }
    if (kind == 3) {
        vec2 dots = mod(point+6.,12.)-6.;
        rgb += vec3(.05,.13,.19) * (1.-smoothstep(0.,1.2,length(dots)));
        rgb += vec3(.025,.075,.105) * exp(-length(point)*.018);
        rgb += vec3(.025,.055,.075) * (1.-smoothstep(0.,pixel,min(abs(point.x),abs(point.y))));
    }
    if (kind == 4) {
        vec3 hue = clamp(abs(fract(uv.x + vec3(0.,.66667,.33333))*6.-3.)-1.,0.,1.);
        rgb = mix(vec3(1.),hue,min(1.,uv.y*2.)) * min(1.,2.-uv.y*2.);
    }
    if (kind == 5) alpha = .78 * exp(-max(d,0.)*.16) * smoothstep(-2.,0.,d);
    if (kind >= 7) {
        rgb += vec3(.067,.093,.145) * pow(clamp(1.0 - uv.y,0.,1.),2.);
#ifdef FROST
        vec2 st = gl_FragCoord.xy / vec2(textureSize(Sampler0,0));
        rgb = mix(texture(Sampler1,st).rgb,rgb,float(kind-8)*.01);
#endif
        float bevel = 1. - smoothstep(0.,3.5*pixel,abs(d));
        rgb += bevel * vec3(.11,.15,.22) * (1.-.7*uv.y);
    }
    fragColor = vec4(rgb,alpha*ink.a);
}
