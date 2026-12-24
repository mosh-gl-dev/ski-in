#!/usr/bin/env python3
"""Looks at a packed planet on the PC, through the app's own shaders (taken out of the Kotlin files), without a
phone: a headless Edge draws the picture, this script saves it. The ground, ribbons, houses, things and woods
are drawn as PlanetRenderer draws them; what moves (skiers, cabins, cars, clouds) is left out.

    python -I -X utf8 tools/planet_view.py <planet> <out folder> <shot> [<shot> ...] [--size 1000x1400]

A shot is name=place,km[,heading[,tilt]]
  place   a site (its key in tools/reality/keys.json, or part of its name) or lat/lon (45.92/6.87)
  km      how far the camera is from the place (as the app: 3 is close, 12 a whole valley)
  heading where the camera looks, degrees from the north of the site (0)
  tilt    degrees from straight down (as the app leans at that distance when left out)
"""
import functools
import http.server
import json
import os
import re
import socketserver
import struct
import subprocess
import sys
import tempfile
import threading

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
KT = os.path.join(ROOT, 'app', 'src', 'main', 'java', 'app', 'skiin', 'planet')
PLANETS = os.path.join(ROOT, 'app', 'src', 'main', 'assets', 'planets')
EDGE = r'C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe'


def shaders():
    a = open(os.path.join(KT, 'PlanetRenderer.kt'), encoding='utf-8').read()
    b = open(os.path.join(KT, 'PlanetHouses.kt'), encoding='utf-8').read()
    out = {k: v for k, v in re.findall(r'const val (\w+) = """(.*?)"""', a, re.S)}
    out['HOUSE_VS'] = re.search(r'const val VS = """(.*?)"""', b, re.S).group(1)
    return out


PAGE = r"""<!DOCTYPE html><html><body><canvas id="c"></canvas><script>
const S = (a, b, x) => { const t = Math.min(1, Math.max(0, (x - a) / (b - a))); return t * t * (3 - 2 * t); };
const norm = v => { const l = Math.hypot(v[0], v[1], v[2]) || 1; return [v[0] / l, v[1] / l, v[2] / l]; };
const dot = (a, b) => a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
const cross = (a, b) => [a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]];
const say = t => fetch('/log', { method: 'POST', body: String(t) });
window.onerror = (m, u, l) => { say('ERROR ' + m + ' line ' + l).then(() => fetch('/done', { method: 'POST', body: '' })); };
async function bin(u) { const b = await (await fetch(u)).arrayBuffer(); const n = new DataView(b).getUint32(4, true); return [JSON.parse(new TextDecoder().decode(new Uint8Array(b, 8, n))), b, 8 + n]; }
(async () => { try {
  const job = await (await fetch('/job')).json(), SH = await (await fetch('/shaders')).json();
  const [M, buf, base] = await bin('/planet'), [MM, mbuf, mbase] = await bin('/models');
  const cv = document.getElementById('c'); cv.width = job.w; cv.height = job.h;
  const gl = cv.getContext('webgl2', { antialias: true, preserveDrawingBuffer: true, alpha: false });
  if (!gl) throw new Error('no WebGL2');
  const T = { float32: Float32Array, int32: Int32Array, uint32: Uint32Array, uint16: Uint16Array, int16: Int16Array, uint8: Uint8Array, int8: Int8Array };
  const sec = k => { const e = M.bin[k]; if (!e) return null; const C = T[e.type] || Uint8Array; return new C(buf, base + e.off, e.n); };
  const prog = (v, f) => { const p = gl.createProgram(); [[gl.VERTEX_SHADER, v], [gl.FRAGMENT_SHADER, f]].forEach(([t, s]) => { const o = gl.createShader(t); gl.shaderSource(o, s); gl.compileShader(o); if (!gl.getShaderParameter(o, gl.COMPILE_STATUS)) throw new Error(gl.getShaderInfoLog(o)); gl.attachShader(p, o); }); gl.linkProgram(p); if (!gl.getProgramParameter(p, gl.LINK_STATUS)) throw new Error(gl.getProgramInfoLog(p)); const c = {}; p.u = n => c[n] || (c[n] = gl.getUniformLocation(p, n)); return p; };
  const abuf = (d, t) => { const b = gl.createBuffer(); gl.bindBuffer(t || gl.ARRAY_BUFFER, b); gl.bufferData(t || gl.ARRAY_BUFFER, d, gl.STATIC_DRAW); return b; };
  const at = (i, n, t, nn, st, o) => { gl.enableVertexAttribArray(i); gl.vertexAttribPointer(i, n, t, nn, st, o); };
  const R = M.R, n = M.n, side = n + 1, per2 = side * side, highest = (M.highest || 3000) / 1000;
  const hg = sec('hgrid'), V = new DataView(buf, base + M.bin.verts.off, M.bin.verts.n * 20);

  // ---- where a direction falls on the grid (Planet.locate)
  const inv = [];
  const solve = (a, b, c) => { const d = dot(a, cross(b, c)); return [cross(b, c), cross(c, a), cross(a, b)].map(q => q.map(x => x / d)); };
  M.rhombi.forEach(r => { inv.push(solve(r[0], r[1], r[2])); inv.push(solve(r[3], r[2], r[1])); });
  const locate = u => { let best = 0, bm = -1e9, w = null; for (let t = 0; t < 20; t++) { const q = inv[t].map(r => dot(r, u)), s = q[0] + q[1] + q[2]; if (s <= 0) continue; const m = Math.min(q[0], q[1], q[2]) / s; if (m > bm) { bm = m; best = t; w = q.map(x => x / s); if (m >= 0) break; } } w = w.map(x => Math.max(0, x)); const s = w[0] + w[1] + w[2]; w = w.map(x => x / s); return best & 1 ? [best >> 1, (1 - w[1]) * n, (1 - w[2]) * n] : [best >> 1, w[1] * n, w[2] * n]; };
  const height = u => { const [r, a, b] = locate(u), i = Math.min(n - 1, Math.floor(a)), j = Math.min(n - 1, Math.floor(b)), fx = a - i, fy = b - j, o = r * per2 + j * side + i; const h00 = hg[o], h10 = hg[o + 1], h01 = hg[o + side], h11 = hg[o + side + 1]; return (fx + fy <= 1 ? h00 + fx * (h10 - h00) + fy * (h01 - h00) : h11 + (1 - fx) * (h01 - h11) + (1 - fy) * (h10 - h11)) / 1000; };
  const nearest = u => { const [r, a, b] = locate(u); return r * per2 + Math.min(n, Math.floor(b + .5)) * side + Math.min(n, Math.floor(a + .5)); };

  // ---- ground: one index buffer per rhombus, whole
  const gidx = new Uint32Array(n * n * 6); { let k = 0; for (let j = 0; j < n; j++) for (let i = 0; i < n; i++) { const a = j * side + i; gidx[k++] = a; gidx[k++] = a + 1; gidx[k++] = a + side; gidx[k++] = a + 1; gidx[k++] = a + side + 1; gidx[k++] = a + side; } }
  const vGround = abuf(new Uint8Array(buf, base + M.bin.verts.off, M.bin.verts.n * 20)), iGround = abuf(gidx, gl.ELEMENT_ARRAY_BUFFER);

  // ---- ribbons
  const lp = sec('line_pts'), lc = sec('line_cnt'), lcls = sec('line_cls'), lkind = sec('line_kind'), rp = sec('road_pts'), rc = sec('road_cnt'), rw = sec('road_w'), rs = sec('road_snow');
  function ribbons(pts, cnt, cls, wide) {
    const total = pts.length / 3, vb = new ArrayBuffer(total * 64), f = new Float32Array(vb), u8 = new Uint8Array(vb); const idx = [], starts = new Int32Array(cnt.length + 1); let a0 = 0, ii = 0; const ib = new Uint32Array(Math.max(0, total - cnt.length) * 6 + 6);
    for (let l = 0; l < cnt.length; l++) { starts[l] = ii; const m = cnt[l], c = cls(l); let along = 0;
      if (m >= 2) for (let i = 0; i < m; i++) { const o = (a0 + i) * 3, a = (a0 + Math.max(0, i - 1)) * 3, b = (a0 + Math.min(m - 1, i + 1)) * 3; const p = [pts[o], pts[o + 1], pts[o + 2]], d = norm([pts[b] - pts[a], pts[b + 1] - pts[a + 1], pts[b + 2] - pts[a + 2]]), up = norm(p); if (i) along += Math.hypot(pts[o] - pts[o - 3], pts[o + 1] - pts[o - 2], pts[o + 2] - pts[o - 1]);
        let nn = up; if (c != 4) { const q = nearest(up) * 20 + 12; nn = [V.getInt8(q), V.getInt8(q + 1), V.getInt8(q + 2)]; } let s = cross(d, nn); if (dot(s, s) < 1e-6) s = cross(d, up); s = norm(s);
        for (let e = 0; e < 2; e++) { const k = ((a0 + i) * 2 + e) * 8; f.set(p, k); f.set(s, k + 3); f[k + 6] = along; u8[k * 4 + 28] = c; u8[k * 4 + 29] = e * 255; u8[k * 4 + 30] = c == 6 ? (rs ? rs[a0 + i] : 0) : (a0 * 37) & 255; u8[k * 4 + 31] = wide(l, a0 + i); }
        if (i < m - 1) { const q = (a0 + i) * 2; ib[ii++] = q; ib[ii++] = q + 1; ib[ii++] = q + 2; ib[ii++] = q + 1; ib[ii++] = q + 3; ib[ii++] = q + 2; } }
      a0 += m; }
    starts[cnt.length] = ii; return { v: abuf(vb), i: abuf(ib.subarray(0, ii), gl.ELEMENT_ARRAY_BUFFER), starts, n: ii };
  }
  const lines = ribbons(lp, lc, l => lcls[l], l => lkind && (lcls[l] == 8 && lkind[l] == 1 || lkind[l] == 12 || lcls[l] == 0 && lkind[l] == 1) ? 100 : 255), roads = rc && rc.length ? ribbons(rp, rc, () => 6, (l, i) => rw ? rw[i] : 255) : null;

  // ---- things that stand
  const vModels = abuf(new Uint8Array(mbuf, mbase)), kinds = [];
  const rowsBuf = (rows, tint) => { const c = rows.length / 6, b = new ArrayBuffer(c * 28), f = new Float32Array(b), q = new Int32Array(b); let sc = 0; for (let i = 0; i < c; i++) { const o = i * 6, r = R + rows[o + 3]; f[i * 7] = rows[o] * r; f[i * 7 + 1] = rows[o + 1] * r; f[i * 7 + 2] = rows[o + 2] * r; f[i * 7 + 3] = rows[o + 5]; f[i * 7 + 4] = Math.cos(rows[o + 4]); f[i * 7 + 5] = Math.sin(rows[o + 4]); q[i * 7 + 6] = tint && i < tint.length ? tint[i] : 0; sc += rows[o + 5]; } return [abuf(b), c, sc / Math.max(1, c)]; };
  const rowsOf = {}; Object.keys(M.bin).filter(k => k.startsWith('inst_')).forEach(k => { rowsOf[k.slice(5)] = Array.from(sec(k)); });
  (M.landmarks || []).forEach(m => { (rowsOf[m.k] = rowsOf[m.k] || []).push(m.p[0], m.p[1], m.p[2], m.h, m.hd, m.s); });
  Object.keys(rowsOf).forEach(k => { if (!MM[k] || !rowsOf[k].length) return; const t = M.bin['tint_' + k] ? sec('tint_' + k) : null; const [b, c, s] = rowsBuf(rowsOf[k], t); kinds.push({ k, b, c, s, first: MM[k].off, n: MM[k].n }); });

  // ---- houses: the same little house as PlanetHouses
  const hv = [], hi = []; const face = (nn, sd, part, ...c) => { const b = hv.length / 8; c.forEach(q => hv.push(q[0], q[1], q[2], q[3], nn, sd, part, q[4] || 0)); for (let k = 1; k < c.length - 1; k++) hi.push(b, b + k, b + k + 1); };
  for (const s of [1, -1]) { face(0, s, 0, [s, -s, 0, 0, 0], [s, s, 0, 0, 1], [s, s, 0, 1, 1], [s, -s, 0, 1, 0]); face(1, s, 0, [s, s, 0, 0, 0], [-s, s, 0, 0, 1], [-s, s, 0, 1, 1], [s, s, 0, 1, 0]); face(0, s, 3, [s, -s, 0, 1, 0], [s, s, 0, 1, 1], [s, 0, 0, 5, 2]); face(2, s, 1, [s, s, 1, 3], [-s, s, 1, 3], [-s, 0, 1, 4], [s, 0, 1, 4]); face(1, s, 2, [s, s, 1, 2], [-s, s, 1, 2], [-s, s, 1, 3], [s, s, 1, 3]); face(0, s, 2, [s, -s, 1, 2], [s, 0, 1, 6], [s, 0, 1, 4], [s, -s, 1, 3]); face(0, s, 2, [s, 0, 1, 6], [s, s, 1, 2], [s, s, 1, 3], [s, 0, 1, 4]); }
  const vH = abuf(new Int8Array(hv)), iH = abuf(new Uint16Array(hi), gl.ELEMENT_ARRAY_BUFFER); const raw = k => { const e = M.bin[k]; return new Uint8Array(buf, base + e.off, e.n * 4); };
  const vHouse = M.bin.house && M.quarters ? abuf(raw('house')) : null, tv = M.town && M.bin.town_v ? [abuf(raw('town_v')), abuf(raw('town_i'), gl.ELEMENT_ARRAY_BUFFER)] : null;

  // ---- noise (another random than Java's, the same recipe)
  const N = 64, px = new Uint8Array(N * N * N * 4); let seed = 12345; const rnd = () => (seed = (seed * 1664525 + 1013904223) >>> 0) / 4294967296;
  for (let ch = 0; ch < 4; ch++) { const acc = new Float32Array(N * N * N); let amp = .5; for (const C of [8, 16, 32]) { const lat = new Float32Array(C * C * C).map(rnd), st = N / C, w = Array.from({ length: st }, (_, i) => S(0, 1, i / st)); let i = 0; for (let z = 0; z < N; z++) { const z0 = z / st | 0, z1 = (z0 + 1) % C, fz = w[z % st]; for (let y = 0; y < N; y++) { const y0 = y / st | 0, y1 = (y0 + 1) % C, fy = w[y % st]; for (let x = 0; x < N; x++) { const x0 = x / st | 0, x1 = (x0 + 1) % C, fx = w[x % st], g = (Z, Y) => { const a = lat[(Z * C + Y) * C + x0]; return a + (lat[(Z * C + Y) * C + x1] - a) * fx; }; const a = g(z0, y0), b = g(z0, y1), c = g(z1, y0), d = g(z1, y1), ab = a + (b - a) * fy, cd = c + (d - c) * fy; acc[i++] += (ab + (cd - ab) * fz - .5) * amp; } } } amp *= .5; } for (let i = 0; i < acc.length; i++) px[i * 4 + ch] = Math.max(0, Math.min(255, 127.5 + acc[i] * 2.3 * 127)); }
  gl.bindTexture(gl.TEXTURE_3D, gl.createTexture()); gl.texImage3D(gl.TEXTURE_3D, 0, gl.RGBA8, N, N, N, 0, gl.RGBA, gl.UNSIGNED_BYTE, px); gl.generateMipmap(gl.TEXTURE_3D); gl.texParameteri(gl.TEXTURE_3D, gl.TEXTURE_MIN_FILTER, gl.LINEAR_MIPMAP_NEAREST);
  const rel = await (await fetch('/relief')).arrayBuffer(), RT = new DataView(rel).getUint32(4, true); gl.activeTexture(gl.TEXTURE1); gl.bindTexture(gl.TEXTURE_2D_ARRAY, gl.createTexture()); gl.pixelStorei(gl.UNPACK_ALIGNMENT, 1); gl.texImage3D(gl.TEXTURE_2D_ARRAY, 0, gl.RG8, RT, RT, 10, 0, gl.RG, gl.UNSIGNED_BYTE, new Uint8Array(rel, 8)); gl.pixelStorei(gl.UNPACK_ALIGNMENT, 4); gl.generateMipmap(gl.TEXTURE_2D_ARRAY); gl.texParameteri(gl.TEXTURE_2D_ARRAY, gl.TEXTURE_MIN_FILTER, gl.LINEAR_MIPMAP_LINEAR); gl.texParameteri(gl.TEXTURE_2D_ARRAY, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE); gl.texParameteri(gl.TEXTURE_2D_ARRAY, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE); gl.activeTexture(gl.TEXTURE0);
  const pG = prog(SH.GROUND_VS, SH.GROUND_FS), pR = prog(SH.RIBBON_VS, SH.RIBBON_FS), pT = prog(SH.THING_VS, SH.THING_FS), pH = prog(SH.HOUSE_VS, SH.TOWN_FS), pW = prog(SH.TOWN_VS, SH.TOWN_FS), pS = prog(SH.SKY_VS, SH.SKY_FS);
  const wood = sec('wood'), hash = (a, b, c) => { let h = (Math.imul(a, 374761393) + Math.imul(b, 668265263) + Math.imul(c, 1274126177)) | 0; h = Math.imul(h ^ (h >>> 13), 1274126177); return h ^ (h >>> 16); };
  const onSite = (s, x, y) => { const d = Math.hypot(x, y), a = d / R, k = d > 1e-6 ? Math.sin(a) / d : 1 / R, nn = cross(s.c, s.e); return norm([0, 1, 2].map(i => s.c[i] * Math.cos(a) + (s.e[i] * x + nn[i] * y) * k)); };
  const err = gl.getError(); await say('ready n ' + n + ' R ' + R.toFixed(1) + ' sites ' + M.sites.length + ' gl ' + err);

  for (const q of job.shots) {
    const s = M.sites[q.site]; const u = onSite(s, q.x, q.y); const TH = Math.tan(Math.PI / 12), mn = Math.min(job.w, job.h), tanX = TH * job.w / mn, tanY = TH * job.h / mn, d = q.km;
    // the frame of the camera: north of the site carried to the place, then turned
    let nn = cross(s.c, s.e); nn = norm([0, 1, 2].map(i => nn[i] - u[i] * dot(nn, u))); let ee = cross(nn, u); const g = q.head * Math.PI / 180, cg = Math.cos(g), sg = Math.sin(g); const no = [0, 1, 2].map(i => nn[i] * cg + ee[i] * sg), ea = cross(no, u);
    const hf = height(u), xx = Math.min(1, Math.max(0, (Math.log(d / R) - Math.log(job.near)) / (Math.log(job.far) - Math.log(job.near)))); let tau = q.tilt == null ? 58 * Math.PI / 180 * Math.pow(1 - xx, 1.3) : q.tilt * Math.PI / 180, eye;
    for (let k = 0; k < 9; k++) { eye = [0, 1, 2].map(a => u[a] * (R + hf) + d * (Math.cos(tau) * u[a] - Math.sin(tau) * no[a])); const l = Math.hypot(...eye); if (l >= R + height(norm(eye)) + .1 + .14 * d) break; tau *= .8; }
    const c = Math.cos(tau), sn = Math.sin(tau), el = Math.hypot(...eye), near = Math.max(.02, .08 * d), far = (Math.sqrt(Math.max(0, el * el - R * R)) + Math.sqrt((R + highest + 1) ** 2 - R * R)) * 1.05 + 1, A = -(far + near) / (far - near), B = -2 * far * near / (far - near);
    const up = [0, 1, 2].map(a => no[a] * c + u[a] * sn), bk = [0, 1, 2].map(a => u[a] * c - no[a] * sn), m = new Float32Array(16); for (let a = 0; a < 3; a++) { m[a * 4] = ea[a] / tanX; m[a * 4 + 1] = up[a] / tanY; m[a * 4 + 2] = A * bk[a]; m[a * 4 + 3] = -bk[a]; } m[12] = -dot(ea, eye) / tanX; m[13] = -dot(up, eye) / tanY; m[14] = -A * dot(bk, eye) + B; m[15] = dot(bk, eye);
    const kmPx = 2 * d * TH / mn * (job.dense || 1), uf = dot(up, u), L0 = norm([0, 1, 2].map(a => up[a] - u[a] * uf)), light = norm([0, 1, 2].map(a => u[a] * .5 - ea[a] * .62 + L0[a] * .5)); const reach = p => Math.hypot(p[0] - eye[0], p[1] - eye[1], p[2] - eye[2]);
    gl.viewport(0, 0, job.w, job.h); gl.depthMask(true); gl.clearColor(.04, .07, .16, 1); gl.clear(gl.COLOR_BUFFER_BIT | gl.DEPTH_BUFFER_BIT);
    const V0 = gl.createVertexArray(); gl.bindVertexArray(V0); gl.disable(gl.DEPTH_TEST); gl.disable(gl.CULL_FACE); gl.disable(gl.BLEND); gl.depthMask(false); gl.useProgram(pS); gl.uniform3fv(pS.u('uRight'), ea); gl.uniform3fv(pS.u('uUp'), up); gl.uniform3fv(pS.u('uBack'), bk); gl.uniform3fv(pS.u('uEye'), eye); gl.uniform2f(pS.u('uTan'), tanX, tanY); gl.uniform1f(pS.u('uR'), R); gl.drawArrays(gl.TRIANGLES, 0, 3);
    gl.depthMask(true); gl.enable(gl.DEPTH_TEST); gl.depthFunc(gl.LEQUAL); gl.enable(gl.CULL_FACE); gl.useProgram(pG); gl.uniformMatrix4fv(pG.u('uMvp'), false, m); gl.uniform3fv(pG.u('uLight'), light); gl.uniform3fv(pG.u('uEye'), eye); gl.uniform3f(pG.u('uFog'), d * .9, far, .2 + .45 * tau / (58 * Math.PI / 180)); gl.uniform1f(pG.u('uTime'), 10); gl.uniform1i(pG.u('uNoise'), 0); gl.uniform1i(pG.u('uRelief'), 1); { const pale = new Float32Array(24).map((_, i) => i % 4 == 3 ? 1 : 0); (M.pale || []).slice(0, 6).forEach((q, k) => pale.set(q, k * 4)); gl.uniform4fv(pG.u('uPale'), pale); } gl.uniform2f(pG.u('uGrid'), side, RT); gl.uniformMatrix3fv(pG.u('uCloudRot'), false, [1, 0, 0, 0, 1, 0, 0, 0, 1]); gl.uniform1f(pG.u('uCloudRad'), 0); gl.uniform2f(pG.u('uDetail'), 1 - S(.02, .032, kmPx), 1 - S(.0042, .0062, kmPx)); gl.uniform1f(pG.u('uWave'), 1 - S(.004, .011, kmPx)); gl.uniform1f(pG.u('uWood'), .35 + .4 * S(.003, .009, kmPx));
    for (let r = 0; r < 10; r++) { gl.uniform4f(pG.u('uPatch'), 0, 0, r, 0); gl.bindBuffer(gl.ARRAY_BUFFER, vGround); const o = r * per2 * 20; at(0, 3, gl.FLOAT, false, 20, o); at(1, 4, gl.BYTE, true, 20, o + 12); at(2, 4, gl.UNSIGNED_BYTE, true, 20, o + 16); gl.bindBuffer(gl.ELEMENT_ARRAY_BUFFER, iGround); gl.drawElements(gl.TRIANGLES, n * n * 6, gl.UNSIGNED_INT, 0); }
    // ribbons
    gl.disable(gl.CULL_FACE); gl.enable(gl.BLEND); gl.blendFunc(gl.SRC_ALPHA, gl.ONE_MINUS_SRC_ALPHA); gl.depthMask(false); gl.enable(gl.POLYGON_OFFSET_FILL); gl.polygonOffset(-2, -6); const lift = Math.max(.0028, 1.6 * kmPx); gl.useProgram(pR); gl.uniformMatrix4fv(pR.u('uMvp'), false, m); gl.uniform4f(pR.u('uWidth'), Math.max(.017, 1.25 * kmPx), Math.max(.0011, .6 * kmPx), .03, lift); gl.uniform1f(pR.u('uMin'), .9 * kmPx); gl.uniform1f(pR.u('uAnim'), 1 - S(.0078, .013, kmPx));
    const rib = (b, a, z) => { if (z <= a) return; gl.bindBuffer(gl.ARRAY_BUFFER, b.v); at(0, 3, gl.FLOAT, false, 32, 0); at(1, 3, gl.FLOAT, false, 32, 12); at(2, 1, gl.FLOAT, false, 32, 24); at(3, 4, gl.UNSIGNED_BYTE, false, 32, 28); gl.bindBuffer(gl.ELEMENT_ARRAY_BUFFER, b.i); gl.drawElements(gl.TRIANGLES, z - a, gl.UNSIGNED_INT, a * 4); };
    if (roads) { const st = Math.min(...M.sites.filter(x => x.rn > 0).map(x => x.r0), rc.length), z = roads.starts[st]; const ra = 1 - S(.04, .062, kmPx), sa = 1 - S(.009, .014, kmPx); gl.uniform1f(pR.u('uAlpha'), ra); if (ra > .02) rib(roads, 0, z); gl.uniform1f(pR.u('uAlpha'), sa); if (sa > .02) rib(roads, z, roads.n); }
    gl.uniform1f(pR.u('uAlpha'), 1 - .2 * S(.02, .06, kmPx)); rib(lines, 0, lines.n); gl.disable(gl.POLYGON_OFFSET_FILL); gl.disable(gl.BLEND); gl.depthMask(true);
    const fade = 1 - S(.0022, .0045, kmPx); let hn = 0, tn = 0, wn = 0;
    if (tv && kmPx < .02) { gl.useProgram(pW); gl.uniformMatrix4fv(pW.u('uMvp'), false, m); gl.uniform3fv(pW.u('uLight'), light); gl.uniform1f(pW.u('uFade'), fade); gl.bindBuffer(gl.ARRAY_BUFFER, tv[0]); at(0, 3, gl.FLOAT, false, 24, 0); at(1, 4, gl.BYTE, false, 24, 12); at(2, 4, gl.UNSIGNED_BYTE, true, 24, 16); at(3, 2, gl.SHORT, false, 24, 20); gl.bindBuffer(gl.ELEMENT_ARRAY_BUFFER, tv[1]); M.town.forEach(e => { if (reach(e) < 25 + d * 2) gl.drawElements(gl.TRIANGLES, e[5], gl.UNSIGNED_INT, e[4] * 4); }); }
    const free = () => { gl.deleteVertexArray(gl.getParameter(gl.VERTEX_ARRAY_BINDING)); gl.bindVertexArray(gl.createVertexArray()); };
    if (vHouse && kmPx <= .0095) { free(); gl.useProgram(pH); gl.uniformMatrix4fv(pH.u('uMvp'), false, m); gl.uniform3fv(pH.u('uLight'), light); gl.uniform1f(pH.u('uFade'), fade); gl.bindBuffer(gl.ARRAY_BUFFER, vH); at(0, 4, gl.BYTE, false, 8, 0); at(1, 4, gl.BYTE, false, 8, 4); gl.bindBuffer(gl.ELEMENT_ARRAY_BUFFER, iH); gl.bindBuffer(gl.ARRAY_BUFFER, vHouse); for (let a = 2; a < 7; a++) gl.vertexAttribDivisor(a, 1); for (let k = 0; k < M.quarters.length; k += 6) { if (reach(M.quarters.slice(k, k + 3)) > 25 + d * 2) continue; const o = M.quarters[k + 4] * 32; at(2, 3, gl.FLOAT, false, 32, o); at(3, 2, gl.SHORT, true, 32, o + 12); at(4, 4, gl.UNSIGNED_SHORT, false, 32, o + 16); at(5, 4, gl.UNSIGNED_BYTE, true, 32, o + 24); at(6, 4, gl.UNSIGNED_BYTE, true, 32, o + 28); gl.drawElementsInstanced(gl.TRIANGLES, hi.length, gl.UNSIGNED_SHORT, 0, M.quarters[k + 5]); hn += M.quarters[k + 5]; } }
    free(); gl.useProgram(pT); gl.uniformMatrix4fv(pT.u('uMvp'), false, m); gl.uniform3fv(pT.u('uLight'), light); gl.bindBuffer(gl.ARRAY_BUFFER, vModels); at(0, 3, gl.FLOAT, false, 20, 0); at(1, 3, gl.BYTE, true, 20, 12); at(2, 4, gl.UNSIGNED_BYTE, true, 20, 16); for (let a = 3; a < 6; a++) gl.vertexAttribDivisor(a, 1);
    const inst = (b, first, cnt, o, c) => { if (c <= 0) return; gl.bindBuffer(gl.ARRAY_BUFFER, b); at(3, 4, gl.FLOAT, false, 28, o); at(4, 2, gl.FLOAT, false, 28, o + 16); at(5, 4, gl.UNSIGNED_BYTE, true, 28, o + 24); gl.drawArraysInstanced(gl.TRIANGLES, first, cnt, c); };
    kinds.forEach(k => { const p = k.s / kmPx; if (p < 5) return; gl.uniform1f(pT.u('uGrow'), S(5, 9, p)); inst(k.b, k.first, k.n, 0, k.c); tn += k.c; });
    if (wood && kmPx <= .0075) { // the woods as PlanetForest plants them; far trees thinned to every fourth clump
      const big = [], mid = [], one = []; const gd = { treeClump: [big, .047], conifer: [one, .027] };
      M.sites.forEach((t, ti) => { if (!t.wood || reach(t.c.map(x => x * R)) > t.r + 30 + d) return; const [x0, y0, cell, nx, ny, off] = t.wood; for (let j = 0; j < ny; j++) for (let i = 0; i < nx; i++) { const v = wood[off + j * nx + i]; if (v < 40) continue; const x = x0 + (i + .5) * cell, y = y0 + (j + .5) * cell; let p = onSite(t, x, y); const there = Math.max(.05, reach(p.map(a => a * (R + hf))) - .5) * kmPx / d; if (there > .0075) continue; const pl = (xx, yy, size, h) => { const w = onSite(t, xx, yy), r = R + height(w) - .0006, a = (h >>> 8 & 255) / 255 * 6.283; return [w[0] * r, w[1] * r, w[2] * r, size * (.78 + .46 * (h >>> 16 & 255) / 255), Math.cos(a), Math.sin(a), 0]; };
        if (v >= 190) { const turn = ((i & 1) | (j & 1) << 1) ^ (hash(i >> 1, j >> 1, ti + 3) & 3), even = turn == 0, odd = turn == 3; if (there > .0015 ? !even : there > .0008 ? !(even || odd) : false) continue; const h = hash(i, j, ti); big.push(...pl(x0 + (i + .5 + ((h & 15) - 7.5) * .046) * cell, y0 + (j + .5 + ((h >>> 4 & 15) - 7.5) * .046) * cell, .047 * (there > .0015 ? 1.75 : there > .0008 ? 1.3 : 1), h)); }
        else if (there < .0015) for (let k = 0; k < 4; k++) { const h = hash(i * 4 + k, j, ti + 7); if ((h & 255) > v) continue; one.push(...pl(x0 + (i + (h >>> 4 & 63) / 64) * cell, y0 + (j + (h >>> 10 & 63) / 64) * cell, .027, Math.imul(h, 31))); } } });
      gl.uniform1f(pT.u('uGrow'), 1 - S(.006, .0075, kmPx)); [['treeClump', big], ['conifer', one]].forEach(([k, a]) => { if (!a.length || !MM[k]) return; const b = abuf(new Float32Array(a)); inst(b, MM[k].off, MM[k].n, 0, a.length / 7); wn += a.length / 7; gl.deleteBuffer(b); }); }
    gl.finish(); const e2 = gl.getError(); const blob = await new Promise(r => cv.toBlob(r, 'image/jpeg', .92)); await fetch('/shot?' + encodeURIComponent(q.name), { method: 'POST', body: blob }); await say(q.name + ': ' + s.t + '  ' + (hf * 1000).toFixed(0) + ' m  km/px ' + kmPx.toFixed(4) + '  houses ' + hn + ' things ' + tn + ' trees ' + wn + (e2 ? '  GL ERROR ' + e2 : '')); free();
  }
} catch (e) { await say('ERROR ' + e.message + ' ' + (e.stack || '').split('\n')[1]); } fetch('/done', { method: 'POST', body: '' }); })();
</script></body></html>"""


def head(path):
    with open(path, 'rb') as fh:
        fh.read(4); n = struct.unpack('<I', fh.read(4))[0]
        return json.loads(fh.read(n).decode('utf-8'))


def parse(spec, meta, keys):
    name, rest = spec.split('=', 1)
    a = rest.split(',')
    place = a[0]
    import math
    q = {'name': name, 'km': float(a[1]), 'head': float(a[2]) if len(a) > 2 and a[2] else 0.0, 'tilt': float(a[3]) if len(a) > 3 else None}
    m = re.fullmatch(r'(-?[\d.]+)/(-?[\d.]+)', place)
    if m:
        la, lo = float(m.group(1)), float(m.group(2))
        best = None
        for i, s in enumerate(meta['sites']):
            if 'll' not in s:
                continue
            x = (lo - s['ll'][1]) * 111.32 * math.cos(math.radians(s['ll'][0])); y = (la - s['ll'][0]) * 111.2
            d = math.hypot(x, y) - s['r']
            if best is None or d < best[0]:
                best = (d, i, x, y)
        assert best and best[0] < 2, '%s is in no site' % place
        q.update(site=best[1], x=best[2], y=best[3])
    else:
        ids = {v: k for k, v in keys.items()}
        i = next((i for i, s in enumerate(meta['sites']) if s['id'] == ids.get(place)), None)
        if i is None:
            i = next(i for i, s in enumerate(meta['sites']) if place.lower() in (s['t'] + ' ' + (s.get('h') or '')).lower())
        # as the app does: to the place where most of the skiing is
        s = meta['sites'][i]; x = y = 0.0
        if 'v' in s:
            c, e, v = s['c'], s['e'], s['v']
            n = [c[1] * e[2] - c[2] * e[1], c[2] * e[0] - c[0] * e[2], c[0] * e[1] - c[1] * e[0]]
            vx, vy, vz = (sum(a * b for a, b in zip(v, k)) for k in (e, n, c))
            k = meta['R'] * math.atan2(math.hypot(vx, vy), vz) / max(1e-9, math.hypot(vx, vy)); x, y = vx * k, vy * k
        q.update(site=i, x=x, y=y)
    return q


def view(planet, folder, specs, w=1000, h=1400, dense=1.0):
    path = planet if os.path.exists(planet) else os.path.join(PLANETS, planet + '.planet')
    meta = head(path)
    keys = json.load(open(os.path.join(ROOT, 'tools', 'reality', 'keys.json'), encoding='utf-8'))
    cam = open(os.path.join(KT, 'PlanetCamera.kt'), encoding='utf-8').read()
    const = lambda k: float(re.search(r'%s = ([\d.]+)' % k, cam).group(1))
    job = {'w': w, 'h': h, 'dense': dense, 'near': const('TILT_NEAR'), 'far': const('TILT_FAR'), 'shots': [parse(s, meta, keys) for s in specs]}
    os.makedirs(folder, exist_ok=True)
    done = threading.Event(); files = []

    class H(http.server.BaseHTTPRequestHandler):
        def log_message(self, *a):
            pass

        def send(self, body, kind='application/octet-stream'):
            self.send_response(200); self.send_header('Content-Type', kind); self.send_header('Content-Length', str(len(body))); self.end_headers()
            self.wfile.write(body)

        def do_GET(self):
            p = self.path
            if p == '/':
                self.send(PAGE.encode('utf-8'), 'text/html; charset=utf-8')
            elif p == '/job':
                self.send(json.dumps(job).encode())
            elif p == '/shaders':
                self.send(json.dumps(shaders()).encode())
            elif p == '/planet':
                self.send(open(path, 'rb').read())
            elif p == '/relief':
                f = os.path.splitext(path)[0] + '.relief'
                self.send(open(f, 'rb').read() if os.path.exists(f) else b'SKRL' + struct.pack('<I', 1) + bytes([127]) * 20)
            elif p == '/models':
                self.send(open(os.path.join(PLANETS, 'models.bin'), 'rb').read())
            else:
                self.send_error(404)

        def do_POST(self):
            b = self.rfile.read(int(self.headers.get('Content-Length', 0)))
            if self.path == '/log':
                print(b.decode('utf-8', 'replace'), flush=True)
            elif self.path.startswith('/shot?'):
                from urllib.parse import unquote
                f = os.path.join(folder, re.sub(r'[^\w.-]', '_', unquote(self.path[6:])) + '.jpg')
                open(f, 'wb').write(b); files.append(f)
            elif self.path == '/done':
                done.set()
            self.send(b'ok')

    class Srv(socketserver.ThreadingMixIn, http.server.HTTPServer):
        daemon_threads = True

    srv = Srv(('127.0.0.1', 0), H)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    with tempfile.TemporaryDirectory(ignore_cleanup_errors=True) as prof:
        p = subprocess.Popen([EDGE, '--headless=new', '--no-first-run', '--disable-extensions', '--ignore-gpu-blocklist', '--user-data-dir=' + prof,
                              '--remote-debugging-port=0', 'http://127.0.0.1:%d/' % srv.server_address[1]], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        ok = done.wait(120 + 40 * len(specs))
        p.terminate()
        try:
            p.wait(10)
        except subprocess.TimeoutExpired:
            p.kill()
    srv.shutdown()
    if not ok:
        print('TIMEOUT')
    return files


if __name__ == '__main__':
    a = sys.argv[1:]
    w, h = 1000, 1400
    if '--size' in a:
        k = a.index('--size'); w, h = (int(x) for x in a[k + 1].split('x')); del a[k:k + 2]
    for f in view(a[0], a[1], a[2:], w, h):
        print(f)
