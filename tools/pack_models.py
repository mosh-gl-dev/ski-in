#!/usr/bin/env python3
"""Turns the three.js model libraries (data-sources/universe/planet/models_*.js) into the mesh file
the app draws: app/src/main/assets/planets/models.bin

    "SKMD" | uint32 length of the JSON | JSON {name: {off, n, kind, he, en}} | padding | vertices

A vertex is 20 bytes: position float32 x 3 (the model is one unit big, +Y up, front +Z, base on
y = 0), normal int8 x 3 + pad, colour uint8 x 3 + how much of an instance's tint this vertex takes. Triangles are not indexed. The libraries are run
in a headless Edge; the page writes everything into the DOM and Edge prints the DOM.

    python -I tools/pack_models.py
"""
import base64
import glob
import json
import os
import re
import struct
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, 'data-sources', 'universe', 'planet')
DST = os.path.join(ROOT, 'app', 'src', 'main', 'assets', 'planets')
EDGE = r'C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe'

PAGE = r"""<!DOCTYPE html><html><head><meta charset="utf-8"></head><body>
<script src="https://cdnjs.cloudflare.com/ajax/libs/three.js/r128/three.min.js"></script>
%s
<script>
(function () {
  var out = {}, errors = [];
  function b64(buf) { var b = new Uint8Array(buf), s = ''; for (var i = 0; i < b.length; i += 8192) s += String.fromCharCode.apply(null, b.subarray(i, i + 8192)); return btoa(s); }
  function meshes(o) {
    if (o && o.geometry && !o.isObject3D) return [{ g: o.geometry, m: null, w: null }];
    var list = [];
    o.updateMatrixWorld(true);
    o.traverse(function (c) { if (c.isMesh && c.visible !== false) list.push({ g: c.geometry, m: c.material, w: c.matrixWorld }); });
    return list;
  }
  Object.keys(window.SKI_MODELS || {}).forEach(function (name) {
    try {
      var f = window.SKI_MODELS[name], o = f(THREE), pos = [], nor = [], col = [];
      meshes(o).forEach(function (e) {
        var src = e.g, g = src.index ? src.toNonIndexed() : src.clone();
        if (e.w) g.applyMatrix4(e.w);
        g.computeVertexNormals();
        var P = g.attributes.position, N = g.attributes.normal, C = g.attributes.color;
        var mats = Array.isArray(e.m) ? e.m : [e.m], which = new Int32Array(P.count);
        if (Array.isArray(e.m) && src.index == null) (g.groups || []).forEach(function (gr) { for (var k = gr.start; k < gr.start + gr.count && k < P.count; k++) which[k] = gr.materialIndex || 0; });
        if (Array.isArray(e.m) && src.index != null) (src.groups || []).forEach(function (gr) { for (var k = gr.start; k < gr.start + gr.count && k < P.count; k++) which[k] = gr.materialIndex || 0; });
        for (var k = 0; k < P.count; k++) {
          var m = mats[which[k]] || mats[0], r = 1, gg = 1, b = 1;
          if (m && m.color) { r = m.color.r; gg = m.color.g; b = m.color.b; }
          if (C && (!m || m.vertexColors)) { r *= C.getX(k); gg *= C.getY(k); b *= C.getZ(k); }
          if (m && m.emissive && (m.emissive.r + m.emissive.g + m.emissive.b) > 0) { r = Math.min(1, r + m.emissive.r); gg = Math.min(1, gg + m.emissive.g); b = Math.min(1, b + m.emissive.b); }
          pos.push(P.getX(k), P.getY(k), P.getZ(k)); nor.push(N.getX(k), N.getY(k), N.getZ(k)); col.push(r, gg, b);
        }
      });
      // the colours an instance may repaint: their vertices get 255 in the fourth colour byte, the rest 0
      // (a model without such colours is repainted as a whole, as before)
      var tints = (f.meta && f.meta.tint) ? f.meta.tint.map(function (h) { var c = new THREE.Color(h); return (Math.round(c.r * 255) << 16) | (Math.round(c.g * 255) << 8) | Math.round(c.b * 255); }) : null;
      var n = pos.length / 3, buf = new ArrayBuffer(n * 20), dv = new DataView(buf);
      for (var i = 0; i < n; i++) {
        for (var a = 0; a < 3; a++) {
          dv.setFloat32(i * 20 + a * 4, pos[i * 3 + a], true);
          dv.setInt8(i * 20 + 12 + a, Math.max(-127, Math.min(127, Math.round(nor[i * 3 + a] * 127))));
          dv.setUint8(i * 20 + 16 + a, Math.max(0, Math.min(255, Math.round(col[i * 3 + a] * 255))));
        }
        var paint = 255;
        if (tints) {
          var key = (Math.round(col[i * 3] * 255) << 16) | (Math.round(col[i * 3 + 1] * 255) << 8) | Math.round(col[i * 3 + 2] * 255);
          paint = tints.indexOf(key) >= 0 ? 255 : 0;
        }
        dv.setUint8(i * 20 + 19, paint);
      }
      var meta = f.meta || {};
      out[name] = { n: n, kind: meta.kind || '', he: meta.he || '', en: meta.en || '', hub: meta.hub || null, hub2: meta.hub2 || null, data: b64(buf) };
    } catch (err) { errors.push(name + ': ' + err.message); }
  });
  var pre = document.createElement('pre'); pre.id = 'out'; pre.textContent = 'SKMD_' + 'BEGIN' + JSON.stringify({ models: out, errors: errors }) + 'SKMD_' + 'END';
  document.body.appendChild(pre);
})();
</script></body></html>
"""


def main():
    libs = sorted(glob.glob(os.path.join(SRC, 'models_*.js')))
    page = os.path.join(SRC, 'tmp_pack_models.html')
    with open(page, 'w', encoding='utf-8') as fh:
        fh.write(PAGE % '\n'.join('<script src="%s"></script>' % os.path.basename(p) for p in libs))
    res = subprocess.run([EDGE, '--headless=new', '--disable-gpu', '--virtual-time-budget=20000', '--dump-dom',
                          'file:///' + page.replace('\\', '/')], capture_output=True, timeout=180)
    dom = res.stdout.decode('utf-8', 'replace')
    m = re.search(r'SKMD_BEGIN(.*)SKMD_END', dom, re.S)
    if not m:
        sys.exit('the page gave nothing back:\n' + dom[:600] + res.stderr.decode('utf-8', 'replace')[-600:])
    import html
    got = json.loads(html.unescape(m.group(1)))
    for e in got['errors']:
        print('ERROR', e)
    index = {}; blobs = []; off = 0
    for name, e in sorted(got['models'].items()):
        if not e['n']:
            print('EMPTY', name); continue
        b = base64.b64decode(e['data'])
        assert len(b) == e['n'] * 20
        index[name] = {'off': off, 'n': e['n'], 'kind': e['kind'], 'he': e['he'], 'en': e['en']}
        for hk in ('hub', 'hub2'):
            if e.get(hk):
                index[name][hk] = [round(float(x), 5) for x in e[hk]]
        blobs.append(b); off += e['n']
    js = json.dumps(index, ensure_ascii=False, separators=(',', ':')).encode('utf-8')
    js += b' ' * (-len(js) % 4)
    os.makedirs(DST, exist_ok=True)
    path = os.path.join(DST, 'models.bin')
    with open(path, 'wb') as fh:
        fh.write(b'SKMD'); fh.write(struct.pack('<I', len(js))); fh.write(js)
        for b in blobs:
            fh.write(b)
    os.remove(page)
    print('%d models from %d libraries, %d triangles, %.2f MB' % (len(index), len(libs), off // 3, os.path.getsize(path) / 1e6))
    print(' '.join('%s:%d' % (k, v['n'] // 3) for k, v in index.items()))


if __name__ == '__main__':
    main()
