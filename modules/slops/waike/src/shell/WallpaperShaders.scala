package waike.shell

import waike.config.Transition

private[shell] object WallpaperShaders {
  import Transition.*

  def apply(style: Transition): String = programs(style)

  // The seed stays fixed over one run. Only the procedural field is mirrored, never the image.
  private val header = """
    uniform shader outgoing;
    uniform shader incoming;
    uniform float4 dimensions;
    uniform float2 animation;
    half4 a(float2 uv) { return outgoing.eval(uv * dimensions.zw); }
    half4 b(float2 uv) { return incoming.eval(uv * dimensions.zw); }
    float luma(half4 c) { return dot(float3(c.rgb), float3(.245, .65, .105)); }
    half4 light(half4 c, float3 hue, float amount) {
      return c + half4((c.a - c.rgb) * half3(hue) * half(amount), 0);
    }
    float hash(float2 v) {
      float3 p = fract(float3(v.xyx) * float3(0.1031, 0.1030, 0.0973));
      p += dot(p, p.yzx + 33.33);
      return fract((p.x + p.y) * p.z);
    }
    float noise(float2 p) {
      float2 i = floor(p), f = fract(p);
      f = f * f * (3.0 - 2.0 * f);
      float lo = mix(hash(i), hash(i + float2(1, 0)), f.x);
      float hi = mix(hash(i + float2(0, 1)), hash(i + 1.0), f.x);
      return mix(lo, hi, f.y) - .5;
    }
    float2 octave(float2 p) {
      return float2(1.62 * p.x + 1.29 * p.y, 1.62 * p.y - 1.29 * p.x) + 7.32;
    }
    float cloud(float2 p) {
      float2 q = octave(p);
      return noise(p) * .57 + noise(q) * .29 + noise(octave(q)) * .14;
    }
    float bell(float d) { return 1.0 / (1.0 + d * d); }
    half4 main(float2 xy) {
      float2 uv = xy / dimensions.xy;
      float2 aspect = dimensions.xy / length(dimensions.xy);
      float t = animation.x;
      float seed = animation.y;
      float phase = seed * 6.2831853;
      float flip = seed < .5 ? -1.0 : 1.0;
      float2 axis = float2(flip, 1.0);
      float2 p = (uv - .5) * 2.0 * axis;
      float2 q = p * aspect;
      float e = t + (.15 - .265 * t) * 4.0 * t * (1.0 - t);
      float pulse = 4.0 * e * (1.0 - e);
      float2 soften = 1.0 - p * p;
  """

  private def fragment(style: Transition): String = style match {
    case Ink => """
      float2 r = q * 2.24 + float2(phase, 4.71);
      float2 eddy = float2(noise(r), noise(r + 5.13));
      float ink = cloud(r + eddy * .83 + float2(0.0, e * .14));
      float tooth = cloud(r * 10.2 + eddy * 2.);
      float field = .29 * p.x + .13 * p.y + .43 * ink + .094 * tooth + .014 * noise(xy * .38);
      float d = (e - .5) * 1.14 - field * (.68 + .32 * pulse);
      float front = smoothstep(-.022, .015, d);
      float wash =
          .27 * smoothstep(-.093, .012, d) + .42 * front + .31 * smoothstep(.009, .064, d);
      float wet = bell((d - .008) * 109.) + .38 * bell((d + .044 + tooth * .035) * 154.);
      half4 col = mix(a(uv), b(uv), wash);
      col.rgb *= half(1. - .19 * wet * pulse);
      return light(col, float3(.94, .81, .65), .11 * bell((d + .052) * 22.) * pulse);
    """
    case Glass => """
      float y = p.y;
      float arc = 1.86 * y + phase * .55 - e * 1.35;
      float skew = .225 * sin(arc) + .073 * sin(2. * arc + .4) - .068;
      float d = 1.59 * (e - .5) - (.61 * p.x + pulse * skew);
      float turn = (.57 - .19 * y) * pulse;
      float bend = bell((d - .012) * 7.5) * turn;
      float2 normal = float2(flip, .68 * cos(arc) + .38 * cos(2. * arc + .4));
      float2 delta = normal * soften * bend;
      float bevel = smoothstep(-.093, .037, d);
      float core = smoothstep(-.006, .006, d);
      half4 col = mix(a(uv + delta * .112), b(uv - delta * .127), .47 * bevel + .53 * core);
      float echo = d - .068 - .049 * cos(arc * 2.2);
      float inner = bell(echo * 87.) * turn;
      col = mix(col, a(uv - delta * .16), inner * .49);
      float caustic = .51 * bell(d * 380.) + .12 * bell((d + .009) * 80.) + .13 * inner;
      col.rgb *= half(1. - .16 * bell((d - .018) * 56.) * pulse);
      return light(col, float3(.81, .95, 1.), pulse * caustic);
    """
    case Eclipse => """
      float angle = .27 * phase + .36 * e - .95;
      float2 n = float2(cos(angle), sin(angle));
      float2 v = float2(dot(q, n), dot(q, float2(-n.y, n.x)));
      float d1 = length(v + float2(1.12, .49)) - 1.30;
      float d2 = length(v - float2(1.23, .29)) - 1.32;
      float sweep = 2.72 * e - 1.33;
      float left = sweep - d1;
      float right = sweep - d2 - .14;
      float pen = smoothstep(-.22, .22, left) + smoothstep(-.21, .21, right);
      float layers = smoothstep(-.006, .006, left) + smoothstep(-.006, .006, right);
      float mixin = .36 * pen + .14 * layers;
      float2 shift = soften * axis * n * pulse * .013;
      half4 col = mix(a(uv + shift), b(uv - shift), mixin);
      float line = bell(left * 455.) + bell(right * 455.);
      float star = bell(left * 32.) * bell(right * 32.);
      float arcs = bell((left - .018) * 21.) + bell((right - .018) * 21.);
      col.rgb *= half(1. - .14 * pulse * arcs);
      return light(col, float3(1., .85, .57), pulse * (.51 * line + .64 * star + .06 * arcs));
    """
    case Zephyr => """
      float arc = p.y + .21 * sin(p.x * 2.5 + phase * .67) + .13 * p.x * p.x + .07 * e * p.x;
      float2 fiber = float2(.7 * p.x - .46 * e + phase, arc * 9.0);
      float gust = noise(fiber) * .375 + noise(fiber * float2(1.54, 4.2)) * .16;
      float silk = noise(fiber * float2(1.7, 11.2));
      float d = (e - .5) * 1.22 - .42 * p.x + .045 * arc - (gust + silk * .067) * pulse;
      float v = smoothstep(-.092, .092, d);
      float blade = bell((d + .08) * 58.) * pulse;
      float2 shift = axis * soften * float2(.019, -.005) * pulse * bell(d * 5.);
      half4 col = mix(a(uv + shift), b(uv - shift), v);
      col = mix(col, b(uv + shift), .27 * blade);
      float strand = bell(d * 150.) + .45 * bell((d - .052) * 208.);
      return light(col, float3(.98, .88, .7), (.23 * strand + .05 * blade) * pulse);
    """
    case Fireflies => """
      float2 r = q * 3.2 + phase;
      float air = cloud(r + float2(-.56, .33) * e);
      half4 old = a(uv), fresh = b(uv);
      float d = (e - .5) * 1.48 + .18 * p.y + air * .54 * pulse + .12 * (luma(fresh) - .45);
      float v = smoothstep(-.255, .245, d);
      half4 col = mix(old, fresh, v);
      float dusk = bell(7. * d) * pulse;
      col.rgb *= half(1. - .105 * dusk);
      float sparks = 0.;
      for (int i = 0; i < 3; ++i) {
        float layer = float(i);
        float2 wind =
            float2(.043, -.091) * e * (layer + 1.) + float2(.025 * sin(3. * t + layer), 0.);
        float2 grid = (q - wind) * (7. + 5. * layer) + phase + layer * 5.54;
        float2 cell = floor(grid);
        float rnd = hash(cell + 18.77);
        float2 dotUV = fract(grid) - .23 - .54 * float2(hash(cell), hash(cell + 12.61));
        float rad2 = dot(dotUV, dotUV);
        float age = 1. - smoothstep(0., .31, abs(t - (.28 + .44 * rnd)));
        float star = 1. / (1. + rad2 * 4300.) + .12 / (1. + rad2 * 78.);
        float ray = bell(dotUV.x * 185.) * bell(dotUV.y * 14.) +
                    bell(dotUV.y * 210.) * bell(dotUV.x * 12.);
        sparks += age * smoothstep(.65, .98, hash(cell + 6.15)) * (star + .43 * ray) *
                  (1. - smoothstep(.13, .23, rad2));
      }
      return light(col, float3(1., .85, .51),
                   min(1., sparks * 1.36) * (.24 * pulse + .76 * dusk));
    """
    case Relief => """
      float x = p.x * 1.72 + phase;
      float crest = .16 * sin(x + .23 * e) + .105 * sin(x * 2.42 - 1.4);
      float d = (e - .5) * 1.73 + .54 * p.y;
      float width = pulse * (.10 + .045 * sin(2.4 * x));
      float s0 = d + pulse * crest + width * 1.62;
      float s1 = d + pulse * (crest * .65 + .065 * sin(4. * x + 1.75)) + width * .43;
      float s2 = d + pulse * (crest * .38 + .072 * cos(2.76 * x)) - width * .62;
      float s3 = d + pulse * (.10 * sin(1.25 * x - .55)) - .225 * pulse;
      float edge = .0025;
      float v = .19 * smoothstep(-edge, edge, s0) + .31 * smoothstep(-edge, edge, s1) +
                .32 * smoothstep(-edge, edge, s2) + .18 * smoothstep(-edge, edge, s3);
      float shadow = bell((s0 + .009) * 51.) + bell((s1 + .009) * 51.) +
                     bell((s2 + .009) * 51.) + bell((s3 + .009) * 51.);
      float rim = bell((s0 - .002) * 342.) + bell((s1 - .002) * 342.) +
                  bell((s2 - .002) * 342.) + bell((s3 - .002) * 342.);
      float2 shift = float2(0., .054 * v * (1. - v) * soften.y) * pulse;
      half4 col = mix(a(uv - shift), b(uv + shift), v);
      col.rgb *= half(1. - .18 * pulse * shadow);
      return light(col, float3(1., .93, .84), .24 * rim * pulse);
    """
    case Silver => """
      float2 offset = max(1. / dimensions.zw, float2(.0015) / aspect);
      half4 old = a(uv), fresh = b(uv);
      float bronze = luma(old);
      float plate = luma(fresh);
      float2 norm = float2(plate - luma(b(uv + float2(offset.x, 0.))),
                           plate - luma(b(uv + float2(0., offset.y))));
      float2 prev = float2(bronze - luma(a(uv - float2(offset.x, 0.))),
                           bronze - luma(a(uv - float2(0., offset.y))));
      float grain = hash(floor(xy)) - .5;
      float bath = cloud(q * 1.6 + phase + float2(0., .26 * e));
      float d = (e - .5) * 1.56 + .24 * (plate - .46) + .27 * bath - .15 * p.x + .06 * p.y;
      float exposure = smoothstep(-.20, .20, d + .009 * grain);
      float foil = smoothstep(.015, .23, length(norm)) * bell((d + .12) * 6.6) +
                   smoothstep(.015, .25, length(prev)) * bell((d - .11) * 7.8);
      half4 col = mix(old, fresh, exposure);
      float paper = bell(d * 5.5) * pulse;
      col.rgb = mix(col.rgb, half3(.14, .18, .24) * col.a, half(.25 * paper));
      col.rgb += half3(grain * .038 * paper);
      return light(col, float3(1., .81, .54), min(.83, .73 * foil * pulse));
    """
    case Opal => """
      float2 x = q * 2.9 + phase;
      float2 current = float2(cos(x.y + .75 * e) + .44 * sin(1.74 * x.x + e),
                              sin(x.x - .8 * e) + .42 * cos(1.91 * x.y - .6 * e));
      float2 y = x + current;
      float2 field = float2(sin(1.58 * y.y + current.x), cos(1.47 * y.x - current.y));
      float depth = .13 * (field.x + field.y) + .08 * current.y + .24 * p.y;
      float d = (e - .5) * 1.14 + depth * pulse;
      float glow = bell(d * 18.);
      float2 warp = soften * axis * (current + .68 * field) * pulse * .015;
      float v = smoothstep(-.097, .097, d);
      half4 col = mix(a(uv + warp * (.29 + glow)), b(uv - warp * (.31 + glow)), v);
      float3 tint = .71 + .29 * cos(float3(1., 3., 5.) + d * 115. + 2. * current.x);
      float skin = .34 * bell(d * 148.) + .16 * bell((d + .037) * 120.) + .083 * glow;
      col.rgb *= half(1. - .15 * bell((d - .022) * 54.) * pulse);
      return light(col, tint, skin * pulse);
    """
    case Silk => """
      float h = .51 * p.x + .125 * p.y + .22 * pulse * sin(p.y * 2. + phase * .7 - 1.12 * e);
      float bias = .15 * p.x * p.y + .064 * p.y * p.y;
      float loom = h + bias * pulse;
      float d = 1.71 * (e - .5) - loom;
      float satin = bell(d * 3.6) * pulse;
      float crease =
          12.45 * loom - 2. * e + 1.2 * cos(3. * p.y + phase * .5) + .33 * sin(9. * loom);
      float shade = sin(crease) + .46 * sin(2.21 * crease - .83);
      float line = bell((cos(1.11 * crease) + .89) * 7.);
      float2 shift = soften * axis * float2(.024 * shade, .012 * sin(crease + .84)) * satin;
      float v = smoothstep(-.20, .20, d + .097 * shade * pulse);
      half4 col = mix(a(uv + shift), b(uv - shift), v);
      col.rgb *= half(1. - .18 * max(0., shade) * satin);
      return light(col, float3(.89, .89, 1.), satin * (.19 * max(0., -shade) + .07 * line));
    """
    case Mist => """
      float2 x = q * float2(1.95, 4.4) + float2(phase - .71 * e, .33 * e);
      float2 draft = float2(noise(x * .79 + 7.2), noise(x * .64 + 2.31));
      float wisp = cloud(x + draft * 1.67);
      float detail = cloud(x * 2.84 + draft * 2.93 + .79 * wisp);
      float bank = wisp + .35 * detail;
      half4 old = a(uv), fresh = b(uv);
      float depth = (luma(old) + luma(fresh) - 1.) * .10;
      float d = (e - .5) * 1.35 - .19 * p.x - .14 * p.y + (.55 * bank + depth) * pulse;
      float v = smoothstep(-.18, .17, d);
      float haze = bell(d * 7.3) * pulse;
      float2 blur = float2(.018, .006) * haze;
      half4 mist = mix(a(uv + blur), b(uv - blur), v);
      half4 col = mix(mix(old, fresh, v), mist, .27 * haze);
      return light(col, float3(.86, .925, 1.),
                   haze * clamp(.19 + .49 * bank + .28 * detail, .015, .47));
    """
  }

  private lazy val programs =
    Transition.values.iterator.map(style => style -> (header + fragment(style) + "}")).toMap
}
