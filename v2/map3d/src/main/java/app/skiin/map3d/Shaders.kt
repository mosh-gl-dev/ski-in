package app.skiin.map3d

/**
 * The GLSL ES 3.00 programs of the 3D map, as text. Kept free of Android so that the PC can hand the very same
 * sources to a WebGL2 browser, which compiles them without a phone.
 */
object Shaders {
    private const val HEAD = "#version 300 es\nprecision highp float;\n"

    /** The backdrop at height v of the screen (0 bottom, 1 top). The ground dissolves into the same colour. */
    private val SKY_FN = """
vec3 skyAt(float v) {
  return mix(vec3(${MapColors.glsl(MapColors.SKY_LOW)}), vec3(${MapColors.glsl(MapColors.SKY_TOP)}), smoothstep(0.0, 1.0, v));
}
"""

    // ---- sky: one triangle over the whole screen
    val SKY_VS = HEAD + """
out vec2 vUv;
void main() {
  vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
  vUv = p;
  gl_Position = vec4(p * 2.0 - 1.0, 1.0, 1.0);
}
"""
    val SKY_FS = HEAD + SKY_FN + """
in vec2 vUv;
uniform vec2 uViewport;
out vec4 oColor;
void main() {
  vec3 c = skyAt(vUv.y);
  // a few still stars in the upper part
  vec2 cell = floor(gl_FragCoord.xy / (uViewport.y / 220.0));
  float h = fract(sin(dot(cell, vec2(127.1, 311.7))) * 43758.5453);
  c += vec3(0.55, 0.62, 0.80) * step(0.9972, h) * smoothstep(0.35, 0.9, vUv.y);
  oColor = vec4(c, 1.0);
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
    val TERRAIN_FS = HEAD + SKY_FN + """
in vec3 vWorld;
in vec2 vUv;
uniform sampler2D uGround;             // dz/dx, dz/dy, rock noise, hollow
uniform vec3 uEye;
uniform vec3 uSun;
uniform vec4 uEdge;                    // centre x, y and half size x, y of the ground that is shown
uniform vec4 uFade;                    // edge fade metres, haze start metres, haze range metres, viewport height
uniform vec2 uHeights;                 // lowest ground, 1 / (highest - lowest)
out vec4 oColor;
float hash(vec2 p) {
  p = fract(p * vec2(0.1031, 0.1030));
  p += dot(p, p.yx + 33.33);
  return fract((p.x + p.y) * p.y);
}
float noise(vec2 p) {
  vec2 i = floor(p);
  vec2 f = fract(p);
  f = f * f * (3.0 - 2.0 * f);
  return mix(mix(hash(i), hash(i + vec2(1.0, 0.0)), f.x), mix(hash(i + vec2(0.0, 1.0)), hash(i + vec2(1.0, 1.0)), f.x), f.y);
}
void main() {
  vec4 g = texture(uGround, vUv);
  vec3 n = normalize(vec3(-g.x, -g.y, 1.0));
  float steep = 1.0 - n.z;
  float dist = distance(vWorld, uEye);
  // rock where it is steep. Its edge is ragged: coarse from the texture, fine from noise that is only made
  // where it is big enough on screen to be seen
  float fine = (noise(vWorld.xy / 23.0) - 0.5) * clamp(2.0 - dist / 4000.0, 0.0, 1.0);
  float rock = smoothstep(0.215, 0.265, steep + (g.b - 0.5) * 0.14 + fine * 0.11 - 0.03 * g.a);
  float high = clamp((vWorld.z - uHeights.x) * uHeights.y, 0.0, 1.0);
  vec3 snow = mix(vec3(${MapColors.glsl(MapColors.VALLEY_TINT)}), vec3(1.0), smoothstep(0.0, 0.7, high));
  vec3 stone = vec3(${MapColors.glsl(MapColors.ROCK)}) * (0.80 + 0.30 * g.b + 0.25 * fine);
  vec3 albedo = mix(snow, stone, rock * 0.9);
  // sun with a soft wrap, sky light from above, hollows a little darker and bluer
  float lam = max(dot(n, uSun) * 0.8 + 0.2, 0.0);
  vec3 light = vec3(${MapColors.glsl(MapColors.SNOW_SHADE)}) * (0.84 + 0.16 * n.z) + vec3(${MapColors.glsl(MapColors.SNOW_SUN)}) * lam;
  float hollow = clamp(g.a, -1.0, 1.0);
  light *= vec3(1.0) - vec3(0.13, 0.10, 0.04) * max(hollow, 0.0) - 0.05 * min(hollow, 0.0);
  vec3 c = albedo * light;
  // haze with distance, then the edge of the map dissolves into the sky behind it
  vec3 sky = skyAt(gl_FragCoord.y / uFade.w);
  float haze = clamp((dist - uFade.y) / uFade.z, 0.0, 1.0) * ${Map3dRules.HAZE_MAX};
  c = mix(c, mix(sky, vec3(0.55, 0.64, 0.86), 0.35), haze);
  vec2 inside = uEdge.zw - abs(vWorld.xy - uEdge.xy);
  float edge = smoothstep(0.0, uFade.x, min(inside.x, inside.y));
  oColor = vec4(mix(sky, c, edge), 1.0);
}
"""

    // ---- runs: ribbons on the ground
    val RIBBON_VS = HEAD + """
layout(location = 0) in vec3 aCentre;
layout(location = 1) in vec3 aSide;    // what one metre of half width adds; zero for the centre vertex
layout(location = 2) in vec4 aParam;   // across (-1..1), metres along, half width m, smallest half width dp
layout(location = 3) in vec4 aColor;   // r, g, b, style
uniform mat4 uVP;
uniform vec3 uEye;
uniform vec4 uView;                    // pixels per dp, metres per pixel at depth 1, depth bias, 0
out vec4 vColor;
out vec4 vT;                           // across, metres along, half width in pixels, metres per pixel
void main() {
  float w = max((uVP * vec4(aCentre, 1.0)).w, 1.0);
  float mpp = w * uView.y;
  float half_m = max(aParam.z, aParam.w * uView.x * mpp);
  vec3 p = aCentre + aSide * half_m;
  // towards the eye along the line of sight: same pixel, a little nearer than the ground under it
  gl_Position = uVP * vec4(mix(p, uEye, uView.z), 1.0);
  vColor = aColor;
  vT = vec4(aParam.x, aParam.y, half_m / mpp, mpp);
}
"""
    val RIBBON_FS = HEAD + """
in vec4 vColor;
in vec4 vT;
out vec4 oColor;
void main() {
  float a = abs(vT.x);
  float px = max(vT.z, 0.5);
  float alpha = clamp((1.0 - a) * px + 0.5, 0.0, 1.0);
  vec3 c = vColor.rgb;
  float style = vColor.a;
  if (style > 0.5 && style < 1.5) {
    // red: a white hairline down the middle once there is room for it
    float line = 1.0 - smoothstep(0.13, 0.13 + 1.0 / px, a);
    c = mix(c, vec3(1.0), line * smoothstep(6.5, 9.0, px));
  } else if (style > 1.5 && style < 2.5) {
    // black: dark core, near-white outline at least a pixel and a half wide
    float rim = max(0.26, 1.5 / px);
    c = mix(c, vec3(${MapColors.glsl(MapColors.PISTE_BLACK_EDGE)}), smoothstep(1.0 - rim - 0.5 / px, 1.0 - rim + 0.5 / px, a));
  } else if (style > 2.5 && style < 3.5) {
    // closed: dashes, which melt into an even half tone when they would be too small to see
    float dash = step(fract(vT.y / ${Map3dRules.CLOSED_DASH_M}), 0.55);
    alpha *= mix(dash, 0.5, smoothstep(0.08, 0.2, vT.w / ${Map3dRules.CLOSED_DASH_M})) * 0.8;
  } else if (style > 3.5) {
    alpha *= 0.6;
  }
  oColor = vec4(c, alpha);
}
"""

    // ---- cables and pylons: segments that face the screen
    val CABLE_VS = HEAD + """
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aOther;   // the other end of the segment
layout(location = 2) in vec3 aParam;   // side (-1, 1; -2, 2 at the far end), half width m, smallest half width dp (0: may vanish)
layout(location = 3) in vec3 aColor;
uniform mat4 uVP;
uniform vec3 uEye;
uniform vec4 uView;                    // pixels per dp, metres per pixel at depth 1, depth bias, 0
uniform vec2 uViewport;
out vec3 vColor;
out vec3 vT;                           // pixels from the middle (signed), half width of the colour, width of the rim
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
  float core = max(aParam.y / mpp, aParam.z * uView.x);
  // only a line that keeps a smallest width (a cable, not a pylon) gets the dark rim
  float rim = aParam.z > 0.0 ? ${Map3dRules.CABLE_RIM_DP} * uView.x : 0.0;
  float half_px = core + rim + 1.0;    // one more pixel for the soft edge
  float side = sign(aParam.x);
  float turn = abs(aParam.x) > 1.5 ? -1.0 : 1.0;   // the far end sees the direction reversed
  vec2 off = vec2(-d.y, d.x) * side * turn * half_px;
  gl_Position = a + vec4(off * 2.0 / uViewport * a.w, 0.0, 0.0);
  vColor = aColor;
  vT = vec3(side * half_px, core, rim);
}
"""
    val CABLE_FS = HEAD + """
in vec3 vColor;
in vec3 vT;
out vec4 oColor;
void main() {
  float a = abs(vT.x);
  float inCore = clamp(vT.y + 0.5 - a, 0.0, 1.0);
  float inAll = clamp(vT.y + vT.z + 0.5 - a, 0.0, 1.0);
  // a line thinner than a pixel fades instead of flickering
  float thin = clamp(vT.y * 2.0, 0.0, 1.0);
  vec3 c = mix(vec3(${MapColors.glsl(MapColors.BG)}), vColor, inCore);
  oColor = vec4(c, mix(inAll * 0.55, 1.0, inCore) * inAll * thin);
}
"""

    // ---- stations: small lit boxes that never get smaller than a few pixels
    val SOLID_VS = HEAD + """
layout(location = 0) in vec3 aCentre;
layout(location = 1) in vec3 aLocal;   // metres from the centre
layout(location = 2) in vec3 aNormal;
layout(location = 3) in vec3 aColor;
uniform mat4 uVP;
uniform vec3 uEye;
uniform vec4 uView;                    // pixels per dp, metres per pixel at depth 1, depth bias, smallest size dp / size m
uniform vec3 uSun;
out vec3 vColor;
void main() {
  float w = max((uVP * vec4(aCentre, 1.0)).w, 1.0);
  float grow = max(1.0, uView.w * uView.x * w * uView.y);
  vec3 p = aCentre + aLocal * grow;
  gl_Position = uVP * vec4(mix(p, uEye, uView.z), 1.0);
  float lam = max(dot(aNormal, uSun), 0.0);
  vColor = aColor * (0.62 + 0.46 * lam);
}
"""
    val SOLID_FS = HEAD + """
in vec3 vColor;
out vec4 oColor;
void main() {
  oColor = vec4(vColor, 1.0);
}
"""

    /** Every program by name: vertex source, fragment source. The WebGL compile check walks this list. */
    val ALL: List<Triple<String, String, String>> = listOf(
        Triple("sky", SKY_VS, SKY_FS),
        Triple("terrain", TERRAIN_VS, TERRAIN_FS),
        Triple("ribbon", RIBBON_VS, RIBBON_FS),
        Triple("cable", CABLE_VS, CABLE_FS),
        Triple("solid", SOLID_VS, SOLID_FS),
    )
}
