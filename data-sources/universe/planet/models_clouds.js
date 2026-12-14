/* models_clouds.js - puffy low-poly clouds for the ski planets (three.js r128, global THREE).
 *
 * Same contract as the other libraries: SKI_MODELS.<name> = function (THREE) { return { geometry }; }
 * one non-indexed geometry with 'position', 'normal' and 'color', +Y up, base on y = 0, centred in
 * x/z, largest dimension exactly 1 unit. Normals are smooth (a cloud has no facets), the underside
 * is flat and a little grey.
 */
(function () {
  'use strict';
  window.SKI_MODELS = window.SKI_MODELS || {};
  var SKI = window.SKI_MODELS;

  // puffs: [x, y, z, radius]
  function cloud(T, puffs) {
    var pos = [], nor = [], col = [], i, k;
    for (k = 0; k < puffs.length; k++) {
      var P = puffs[k], g = new T.IcosahedronGeometry(1, 2).toNonIndexed(), a = g.getAttribute('position');
      for (i = 0; i < a.count; i++) {
        var nx = a.getX(i), ny = a.getY(i), nz = a.getZ(i), l = Math.sqrt(nx * nx + ny * ny + nz * nz);
        nx /= l; ny /= l; nz /= l;
        var x = P[0] + nx * P[3], y = P[1] + ny * P[3] * 0.72, z = P[2] + nz * P[3];
        if (y < 0) { y = 0; nx *= 0.3; nz *= 0.3; ny = -1; }           // the flat underside
        l = Math.sqrt(nx * nx + ny * ny + nz * nz);
        pos.push(x, y, z); nor.push(nx / l, ny / l, nz / l);
        var t = Math.max(0, Math.min(1, y / 0.5));
        col.push(0.80 + 0.20 * t, 0.84 + 0.16 * t, 0.92 + 0.08 * t);
      }
    }
    var x0 = 1e9, x1 = -1e9, y1 = -1e9, z0 = 1e9, z1 = -1e9;
    for (i = 0; i < pos.length; i += 3) {
      x0 = Math.min(x0, pos[i]); x1 = Math.max(x1, pos[i]); y1 = Math.max(y1, pos[i + 1]);
      z0 = Math.min(z0, pos[i + 2]); z1 = Math.max(z1, pos[i + 2]);
    }
    var s = 1 / Math.max(x1 - x0, y1, z1 - z0), ox = (x0 + x1) / 2, oz = (z0 + z1) / 2;
    for (i = 0; i < pos.length; i += 3) { pos[i] = (pos[i] - ox) * s; pos[i + 1] *= s; pos[i + 2] = (pos[i + 2] - oz) * s; }
    var geo = new T.BufferGeometry();
    geo.setAttribute('position', new T.BufferAttribute(new Float32Array(pos), 3));
    geo.setAttribute('normal', new T.BufferAttribute(new Float32Array(nor), 3));
    geo.setAttribute('color', new T.BufferAttribute(new Float32Array(col), 3));
    geo.computeBoundingBox(); geo.computeBoundingSphere();
    return { geometry: geo };
  }
  function def(name, he, en, puffs) {
    var f = function (THREE) { return cloud(THREE, puffs); };
    f.meta = { he: he, en: en, kind: 'decor' };
    SKI[name] = f;
  }

  def('cloud', 'ענן', 'Cloud',
    [[0, 0.1, 0, 0.34], [0.36, 0.05, 0.14, 0.26], [-0.38, 0.04, -0.12, 0.25], [0.1, 0.16, -0.3, 0.25], [-0.14, 0.12, 0.3, 0.24], [0.5, 0.0, -0.22, 0.17], [-0.5, 0.0, 0.26, 0.17], [0.3, 0.0, 0.4, 0.15]]);
  def('cloud2', 'ענן ארוך', 'Long cloud',
    [[-0.1, 0.08, 0, 0.28], [0.28, 0.1, 0.12, 0.3], [0.6, 0.03, -0.08, 0.21], [-0.46, 0.04, -0.14, 0.23], [-0.72, 0.0, 0.1, 0.16], [0.1, 0.12, -0.3, 0.2], [-0.2, 0.03, 0.3, 0.19], [0.5, 0.0, 0.32, 0.15]]);
  def('cloud3', 'ענן קטן', 'Small cloud',
    [[0, 0.1, 0, 0.3], [0.3, 0.03, 0.1, 0.21], [-0.28, 0.04, -0.1, 0.22], [0.02, 0.05, 0.28, 0.19], [0.06, 0.03, -0.27, 0.17]]);
})();
