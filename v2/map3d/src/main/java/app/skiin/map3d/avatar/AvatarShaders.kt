package app.skiin.map3d.avatar

import app.skiin.map3d.avatar.SkierPaint.Companion.FACE
import app.skiin.map3d.avatar.SkierPaint.Companion.FRAME
import app.skiin.map3d.avatar.SkierPaint.Companion.LENS
import app.skiin.map3d.avatar.SkierPaint.Companion.SHINE
import app.skiin.map3d.avatar.SkierPaint.Companion.CHEEK_L
import app.skiin.map3d.avatar.SkierPaint.Companion.CHEEK_R
import java.util.Locale

/**
 * The two GLSL ES 3.00 programs of the turning figure: the backdrop (sky and snow, one triangle over the view) and the
 * figure itself. The face and the goggles are painted on the head per fragment from [SkierPaint]'s patches, so their
 * edges stay sharp on a low-poly head.
 */
internal object AvatarShaders {
    private fun f(x: Float) = String.format(Locale.ROOT, "%.4f", x)

    val BACK_VS = """
        #version 300 es
        out vec2 vUv;
        void main() {
            // one triangle that covers the view: no buffer needed
            vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
            vUv = p;
            gl_Position = vec4(p * 2.0 - 1.0, 0.999, 1.0);
        }
    """.trimIndent()

    val BACK_FS = """
        #version 300 es
        precision mediump float;
        in vec2 vUv;
        uniform vec3 uSkyTop;
        uniform vec3 uSkyLow;
        uniform vec3 uSnowFar;
        uniform vec3 uSnowNear;
        uniform float uSnowLine;
        out vec4 frag;
        void main() {
            float y = vUv.y;
            vec3 sky = mix(uSkyLow, uSkyTop, smoothstep(uSnowLine, 1.0, y));
            vec3 snow = mix(uSnowNear, uSnowFar, smoothstep(0.0, uSnowLine, y));
            float edge = fwidth(y) * 1.5;
            frag = vec4(mix(snow, sky, smoothstep(uSnowLine - edge, uSnowLine + edge, y)), 1.0);
        }
    """.trimIndent()

    val FIG_VS = """
        #version 300 es
        layout(location = 0) in vec3 aPos;
        layout(location = 1) in vec3 aNormal;
        layout(location = 2) in float aSlot;
        uniform mat4 uMvp;
        uniform mat4 uModel;
        out vec3 vPos;
        out vec3 vN;
        flat out int vSlot;
        void main() {
            vPos = aPos;
            vN = mat3(uModel) * aNormal;
            vSlot = int(aSlot + 0.5);
            gl_Position = uMvp * vec4(aPos, 1.0);
        }
    """.trimIndent()

    val FIG_FS = """
        #version 300 es
        precision mediump float;
        in vec3 vPos;
        in vec3 vN;
        flat in int vSlot;
        uniform vec3 uSlot[${Slot.COUNT}];
        uniform vec3 uHeadC;
        uniform vec3 uHeadR;
        uniform vec3 uSkin;
        uniform vec3 uLens;
        uniform vec3 uFrame;
        uniform vec3 uMouth;
        uniform vec3 uCheek;
        uniform vec3 uLight;
        uniform vec3 uShadowC;
        uniform vec3 uShadowR;
        out vec4 frag;

        float patchD(vec2 q, vec2 c, vec2 h, float r) {
            vec2 d = abs(q - c) - h + r;
            return length(max(d, 0.0)) + min(max(d.x, d.y), 0.0) - r;
        }

        // 1 inside the patch whose distance is d, 0 outside, with an edge one pixel soft
        float inside(float d) {
            float w = max(fwidth(d), 1e-4);
            return 1.0 - smoothstep(-w, w, d);
        }

        vec3 head(vec3 p) {
            vec3 d = normalize((p - uHeadC) / uHeadR);
            float f = degrees(atan(d.x, d.y));
            float t = d.z;
            vec2 q = vec2(f / ${f(SkierPaint.DEG_PER_UNIT)}, t);
            vec3 c = uSlot[${Slot.HEAD}];
            vec3 skin = uSkin;
            skin = mix(skin, mix(skin, uCheek, ${f(app.skiin.core.avatar.AvatarRules.CHEEK_ALPHA)}), inside(min(${CHEEK_L.glsl()}, ${CHEEK_R.glsl()})));
            float s = f / ${f(SkierPaint.SMILE_HALF_DEG)};
            float smile = abs(t - (${f(SkierPaint.SMILE_T)} + ${f(SkierPaint.SMILE_DIP)} * s * s)) - ${f(SkierPaint.SMILE_W)};
            smile = max(smile, abs(s) - 1.0);
            skin = mix(skin, uMouth, inside(smile));
            c = mix(c, skin, inside(${FACE.glsl()}));
            float strap = max(${f(SkierPaint.STRAP_T0)} - t, t - ${f(SkierPaint.STRAP_T1)});
            c = mix(c, uFrame, inside(min(strap, ${FRAME.glsl()})));
            vec3 lens = uLens * (t < ${f(SkierPaint.LENS_LOW_T)} ? 0.8 : 1.0);
            lens = mix(lens, vec3(1.0), 0.85 * inside(${SHINE.glsl()}));
            return mix(c, lens, inside(${LENS.glsl()}));
        }

        void main() {
            if (vSlot == ${Slot.SHADOW}) {
                vec2 e = (vPos.xy - uShadowC.xy) / uShadowR.xy;
                float a = ${f(AvatarViewRules.SHADOW_ALPHA)} * clamp(1.0 - dot(e, e), 0.0, 1.0);
                frag = vec4(0.0, 0.0, 0.0, a);
                return;
            }
            vec3 base = vSlot == ${Slot.HEAD} ? head(vPos) : uSlot[vSlot];
            vec3 n = normalize(vN);
            float diff = max(dot(n, normalize(uLight)), 0.0);
            // a sky that lights from above a little more than from below
            float amb = ${f(AvatarViewRules.AMBIENT)} * (0.85 + 0.15 * n.z);
            frag = vec4(base * (amb + ${f(AvatarViewRules.DIFFUSE)} * diff), 1.0);
        }
    """.trimIndent()

    /** Name, vertex and fragment source: for the browser check of the shaders (see the test that writes them). */
    val ALL get() = listOf(Triple("avatarBack", BACK_VS, BACK_FS), Triple("avatarFigure", FIG_VS, FIG_FS))
}
