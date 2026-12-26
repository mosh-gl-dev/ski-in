package app.skiin.map3d

/**
 * The GLSL ES 3.00 programs of the 3D map, as text. Kept free of Android so that the PC can hand the very same
 * sources to a WebGL2 browser, which compiles them without a phone.
 */
object Shaders {
    private const val HEAD = "#version 300 es\nprecision highp float;\n"

    /**
     * The backdrop along a line of sight that points [z] up (the sine of its height over the horizon). The far
     * ground and the edge of the map dissolve into the same colours, so there is no line where the map ends.
     */
    private val SKY_FN = """
vec3 skyAt(float z) {
  float halo = exp(-max(z, 0.0) * 9.0);
  vec3 above = mix(vec3(${MapColors.glsl(MapColors.SKY_TOP)}), mix(vec3(${MapColors.glsl(MapColors.SKY_BLUE)}), vec3(${MapColors.glsl(MapColors.HAZE)}), halo * halo), halo);
  return mix(above, vec3(${MapColors.glsl(MapColors.HAZE_LOW)}), smoothstep(0.0, 0.55, -z));
}
"""

    /** The ground fog at a point of the world: the colour of the sky behind it and how much of that it takes. */
    private val FOG_FN = SKY_FN + """
uniform vec3 uEye;
uniform vec4 uFog;                     // start metres, 1 / range metres, strength, 0
vec4 fogAt(vec3 p) {
  vec3 d = p - uEye;
  float dist = max(length(d), 1.0);
  float f = clamp((dist - uFog.x) * uFog.y, 0.0, 1.0);
  return vec4(skyAt(d.z / dist), f * f * uFog.z);
}
"""

    /** The light on snow whose normal is n: blue sky light everywhere, warm sun on the side that faces it. */
    private val LIGHT_FN = """
uniform vec3 uSun;
vec3 snowLight(vec3 n) {
  float lam = max(dot(n, uSun) * 0.8 + 0.2, 0.0);
  return vec3(${MapColors.glsl(MapColors.SNOW_SHADE)}) * (0.84 + 0.16 * n.z) + vec3(${MapColors.glsl(MapColors.SNOW_SUN)}) * lam;
}
"""

    // ---- sky: one triangle over the whole screen
    val SKY_VS = HEAD + """
uniform vec3 uRight;
uniform vec3 uUp;
uniform vec3 uForward;
uniform vec2 uTan;                     // tangent of half the field of view: across, up
out vec3 vDir;
void main() {
  vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2)) * 2.0 - 1.0;
  vDir = uForward + uRight * (p.x * uTan.x) + uUp * (p.y * uTan.y);
  gl_Position = vec4(p, 1.0, 1.0);
}
"""
    val SKY_FS = HEAD + SKY_FN + """
in vec3 vDir;
out vec4 oColor;
void main() {
  oColor = vec4(skyAt(normalize(vDir).z), 1.0);
}
"""

    // ---- terrain
    val TERRAIN_VS = HEAD + """
layout(location = 0) in vec3 aGrid;   // i, j inside the chunk in fine quads; 1 for a skirt vertex
layout(location = 1) in float aZ;
uniform mat4 uVP;
uniform vec4 uChunk;                   // x, y of the chunk's south-west corner, fine step, skirt depth
uniform vec4 uRegion;                  // maps world x, y to the ground texture: offset x, y, scale x, y
out vec3 vWorld;
out vec2 vUv;
void main() {
  vec2 xy = uChunk.xy + aGrid.xy * uChunk.z;
  vWorld = vec3(xy, aZ);
  vUv = (xy - uRegion.xy) * uRegion.zw;
  gl_Position = uVP * vec4(xy, aZ - aGrid.z * uChunk.w, 1.0);
}
"""
    val TERRAIN_FS = HEAD + FOG_FN + LIGHT_FN + """
in vec3 vWorld;
in vec2 vUv;
uniform sampler2D uGround;             // dz/dx, dz/dy, rock noise, hollow
uniform sampler2D uNoise;              // four fields of repeating noise
uniform vec4 uEdge;                    // centre x, y and half size x, y of the ground that is shown
uniform vec4 uDetail;                  // mid detail 0..1, fine detail 0..1, edge fade metres, edge raggedness metres
uniform vec2 uHeights;                 // lowest ground, 1 / (highest - lowest)
out vec4 oColor;
void main() {
  vec4 g = texture(uGround, vUv);
  // what the mesh is too coarse for comes from noise at three sizes; the finer two only from where they can be told apart
  vec4 n1 = texture(uNoise, vWorld.xy / ${Map3dRules.NOISE_COARSE_M});
  vec4 n2 = texture(uNoise, vWorld.xy / ${Map3dRules.NOISE_MID_M});
  vec4 n3 = texture(uNoise, vWorld.xy / ${Map3dRules.NOISE_FINE_M});
  float mid = (n2.r - 0.5) * uDetail.x;
  float fine = (n3.r - 0.5) * uDetail.y;
  float det = (n1.r - 0.5) + 0.6 * mid + 0.35 * fine;
  vec3 n0 = normalize(vec3(-g.x, -g.y, 1.0));
  float steep = 1.0 - n0.z;
  // rock where it is steep, with a ragged edge
  float rock = smoothstep(0.205, 0.265, steep + (g.b - 0.5) * 0.14 + det * 0.10 - 0.03 * g.a);
  float high = clamp((vWorld.z - uHeights.x) * uHeights.y, 0.0, 1.0);
  vec3 snow = mix(vec3(${MapColors.glsl(MapColors.VALLEY_TINT)}), vec3(1.0), smoothstep(0.0, 0.7, high)) * (1.0 + 0.05 * det);
  vec3 stone = vec3(${MapColors.glsl(MapColors.ROCK)}) * (0.82 + 0.30 * g.b + 0.45 * mid + 0.5 * fine);
  vec3 albedo = mix(snow, stone, rock * 0.92);
  // the small roughness of the ground: wind-packed snow is nearly smooth, rock is not
  vec2 rough = (n2.gb - 0.5) * uDetail.x * 0.5 + (n3.gb - 0.5) * uDetail.y * 0.45;
  vec3 n = normalize(n0 + vec3(rough * (0.16 + 0.5 * rock), 0.0));
  vec3 light = snowLight(n);
  // hollows a little darker and bluer
  float hollow = clamp(g.a, -1.0, 1.0);
  light *= vec3(1.0) - vec3(0.13, 0.10, 0.04) * max(hollow, 0.0) - 0.05 * min(hollow, 0.0);
  vec3 c = albedo * light;
  // fog with distance, then the edge of the map dissolves into the same haze, raggedly and round at the corners
  vec4 fog = fogAt(vWorld);
  c = mix(c, fog.rgb, fog.a);
  vec2 inside = uEdge.zw - abs(vWorld.xy - uEdge.xy);
  vec2 q = vec2(${Map3dRules.EDGE_ROUND_M}) - inside;
  float d = (q.x > 0.0 && q.y > 0.0) ? ${Map3dRules.EDGE_ROUND_M} - length(q) : min(inside.x, inside.y);
  float edge = smoothstep(0.0, uDetail.z, d - n1.g * uDetail.w);
  oColor = vec4(mix(fog.rgb, c, edge), 1.0);
}
"""

    // ---- runs: ribbons on the ground
    val RIBBON_VS = HEAD + FOG_FN + LIGHT_FN + """
layout(location = 0) in vec3 aCentre;
layout(location = 1) in vec3 aSide;    // what one metre of half width adds; zero for the centre vertex
layout(location = 2) in vec4 aParam;   // across (-1..1), metres along, half width m, smallest half width dp
layout(location = 3) in vec4 aColor;   // r, g, b, style
layout(location = 4) in vec2 aSlope;   // dz/dx, dz/dy of the ground under the centre
uniform mat4 uVP;
uniform vec4 uView;                    // pixels per dp, metres per pixel at depth 1, depth bias, how far towards white
out vec4 vColor;
out vec4 vT;                           // across, metres along, half width in pixels, metres per pixel
out vec3 vLight;
out vec4 vFog;
void main() {
  float w = max((uVP * vec4(aCentre, 1.0)).w, 1.0);
  float mpp = w * uView.y;
  float half_m = max(aParam.z, aParam.w * uView.x * mpp);
  vec3 p = aCentre + aSide * half_m;
  // from far the ribbon floats a pixel or two over the ground, so the coarse terrain drawn out there never cuts it
  p.z += max(${Map3dRules.RIBBON_LIFT_PX} * mpp - ${Map3dRules.RIBBON_LIFT_M}, 0.0);
  // and a little towards the eye along the line of sight: same pixel, nearer than the ground under it
  gl_Position = uVP * vec4(mix(p, uEye, uView.z), 1.0);
  vLight = snowLight(normalize(vec3(-aSlope, 1.0)));
  vFog = fogAt(p);
  vColor = aColor;
  vT = vec4(aParam.x, aParam.y, half_m / mpp, mpp);
}
"""
    val RIBBON_FS = HEAD + """
in vec4 vColor;
in vec4 vT;
in vec3 vLight;
in vec4 vFog;
uniform vec4 uView;
out vec4 oColor;
void main() {
  float a = abs(vT.x);
  float px = max(vT.z, 0.5);
  // a soft edge: the run melts into the snow beside it
  float soft = min(max(${Map3dRules.RIBBON_EDGE_SHARE}, ${Map3dRules.RIBBON_EDGE_PX} / px), 1.0);
  float alpha = (1.0 - smoothstep(1.0 - soft, 1.0, a)) * ${Map3dRules.RUN_ALPHA};
  float style = vColor.a;
  // seen from near the colour goes towards white: a groomed band on the snow, not a painted road
  vec3 c = mix(vColor.rgb, vec3(1.0), uView.w);
  if (style > 0.5 && style < 1.5) {
    // red: a white hairline down the middle once there is room for it
    float line = 1.0 - smoothstep(0.5, 1.0, a * px / ${Map3dRules.RED_HAIRLINE_PX} * 2.0);
    c = mix(c, vec3(1.0), line * smoothstep(5.0, 8.0, px));
  } else if (style > 1.5 && style < 2.5) {
    // black: dark core, near-white outline at least a pixel and a half wide
    float rim = max(0.2, 1.5 / px);
    c = mix(c, vec3(${MapColors.glsl(MapColors.PISTE_BLACK_EDGE)}), smoothstep(1.0 - rim - soft - 0.5 / px, 1.0 - rim - soft + 0.5 / px, a) * step(3.0, px));
  } else if (style > 2.5 && style < 3.5) {
    // closed: dashes, which melt into an even half tone when they would be too small to see
    float dash = step(fract(vT.y / ${Map3dRules.CLOSED_DASH_M}), 0.55);
    alpha *= mix(dash, 0.5, smoothstep(0.08, 0.2, vT.w / ${Map3dRules.CLOSED_DASH_M})) * 0.8;
  } else if (style > 3.5) {
    alpha *= ${Map3dRules.FAINT_ALPHA};
  }
  c *= mix(vec3(1.0), vLight, ${Map3dRules.RIBBON_SHADE});
  oColor = vec4(mix(c, vFog.rgb, vFog.a), alpha);
}
"""

    // ---- cables and pylons: segments that face the screen
    val CABLE_VS = HEAD + FOG_FN + """
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aOther;   // the other end of the segment
layout(location = 2) in vec3 aParam;   // side (-1, 1; -2, 2 at the far end), half width m, smallest half width dp (0: may vanish)
layout(location = 3) in vec3 aColor;
uniform mat4 uVP;
uniform vec4 uView;                    // pixels per dp, metres per pixel at depth 1, depth bias, 0
uniform vec2 uViewport;
out vec3 vColor;
out vec3 vT;                           // pixels from the middle (signed), half width of the colour, width of the rim
out vec4 vFog;
void main() {
  vec4 a = uVP * vec4(mix(aPos, uEye, uView.z), 1.0);
  vec4 b = uVP * vec4(mix(aOther, uEye, uView.z), 1.0);
  // an end behind the eye is brought in front of it, or the direction on screen would turn round
  if (b.w < 0.5) b = mix(a, b, clamp((a.w - 0.5) / max(a.w - b.w, 0.0001), 0.0, 1.0));
  float wa = max(a.w, 0.5);
  vec2 d = (b.xy / max(b.w, 0.5) - a.xy / wa) * uViewport;
  float len = length(d);
  d = len > 0.0001 ? d / len : vec2(1.0, 0.0);
  float mpp = wa * uView.y;
  // from far a cable is a line of the map and keeps a width; from near it is a thin rope
  float keep = mix(${Map3dRules.CABLE_NEAR_SHARE}, 1.0, smoothstep(${Map3dRules.CABLE_NEAR_MPP}, ${Map3dRules.CABLE_FAR_MPP}, mpp));
  float core = max(aParam.y / mpp, aParam.z * uView.x * keep);
  // only a line that keeps a smallest width (a cable, not a pylon) gets the dark rim
  float rim = aParam.z > 0.0 ? ${Map3dRules.CABLE_RIM_DP} * uView.x * keep : 0.0;
  float half_px = core + rim + 1.0;    // one more pixel for the soft edge
  float side = sign(aParam.x);
  float turn = abs(aParam.x) > 1.5 ? -1.0 : 1.0;   // the far end sees the direction reversed
  vec2 off = vec2(-d.y, d.x) * side * turn * half_px;
  gl_Position = a + vec4(off * 2.0 / uViewport * a.w, 0.0, 0.0);
  vColor = aColor;
  vT = vec3(side * half_px, core, rim);
  vFog = fogAt(aPos);
}
"""
    val CABLE_FS = HEAD + """
in vec3 vColor;
in vec3 vT;
in vec4 vFog;
out vec4 oColor;
void main() {
  float a = abs(vT.x);
  float inCore = clamp(vT.y + 0.5 - a, 0.0, 1.0);
  float inAll = clamp(vT.y + vT.z + 0.5 - a, 0.0, 1.0);
  // a line thinner than a pixel fades instead of flickering
  float thin = clamp(vT.y * 2.0, 0.0, 1.0);
  vec3 c = mix(vec3(${MapColors.glsl(MapColors.BG)}), vColor, inCore);
  oColor = vec4(mix(c, vFog.rgb, vFog.a), mix(inAll * 0.55, 1.0, inCore) * inAll * thin);
}
"""

    // ---- stations: small lit boxes that never get smaller than a few pixels
    val SOLID_VS = HEAD + FOG_FN + """
layout(location = 0) in vec3 aCentre;
layout(location = 1) in vec3 aLocal;   // metres from the centre
layout(location = 2) in vec3 aNormal;
layout(location = 3) in vec3 aColor;
uniform mat4 uVP;
uniform vec4 uView;                    // pixels per dp, metres per pixel at depth 1, depth bias, smallest size dp / size m
uniform vec3 uSun;
out vec3 vColor;
void main() {
  float w = max((uVP * vec4(aCentre, 1.0)).w, 1.0);
  float grow = max(1.0, uView.w * uView.x * w * uView.y);
  vec3 p = aCentre + aLocal * grow;
  gl_Position = uVP * vec4(mix(p, uEye, uView.z), 1.0);
  float lam = max(dot(aNormal, uSun), 0.0);
  vec4 fog = fogAt(aCentre);
  vColor = mix(aColor * (0.62 + 0.46 * lam), fog.rgb, fog.a);
}
"""
    val SOLID_FS = HEAD + """
in vec3 vColor;
out vec4 oColor;
void main() {
  oColor = vec4(vColor, 1.0);
}
"""

    // ---- what rides the lifts: one small model drawn many times
    val RIDE_VS = HEAD + FOG_FN + """
layout(location = 0) in vec3 aLocal;   // metres: along the direction of travel, to its left, up
layout(location = 1) in vec3 aNormal;
layout(location = 2) in vec3 aColor;
layout(location = 3) in vec4 aPlace;   // per rider: where its grip (or its feet) is in the world, and its size
layout(location = 4) in vec2 aDir;     // per rider: the direction of travel on the map, unit length
uniform mat4 uVP;
uniform vec3 uSun;
out vec3 vColor;
void main() {
  vec2 left = vec2(-aDir.y, aDir.x);
  vec3 p = aPlace.xyz + vec3(aDir * aLocal.x + left * aLocal.y, aLocal.z) * aPlace.w;
  vec3 n = vec3(aDir * aNormal.x + left * aNormal.y, aNormal.z);
  gl_Position = uVP * vec4(p, 1.0);
  vec4 fog = fogAt(aPlace.xyz);
  vColor = mix(aColor * (0.58 + 0.10 * n.z + 0.48 * max(dot(n, uSun), 0.0)), fog.rgb, fog.a);
}
"""

    /** Every program by name: vertex source, fragment source. The WebGL compile check walks this list. */
    val ALL: List<Triple<String, String, String>> = listOf(
        Triple("sky", SKY_VS, SKY_FS),
        Triple("terrain", TERRAIN_VS, TERRAIN_FS),
        Triple("ribbon", RIBBON_VS, RIBBON_FS),
        Triple("cable", CABLE_VS, CABLE_FS),
        Triple("solid", SOLID_VS, SOLID_FS),
        Triple("ride", RIDE_VS, SOLID_FS),
    )
}
