/* models_decor.js - procedural low-poly DECOR models for the ski planets (three.js r128, global THREE).
 *
 * Every entry:  SKI_MODELS.<name> = function (THREE) { return { geometry: THREE.BufferGeometry }; }
 *   - one merged NON-indexed geometry with 'position', 'normal' and 'color' attributes
 *   - meant for MeshLambertMaterial({ vertexColors: true, flatShading: true }) + InstancedMesh
 *   - +Y up, base on y = 0, centred on the origin in x/z, largest dimension exactly 1 unit
 *   - front / direction of travel = +Z
 *   - SKI_MODELS.<name>.meta = { he, en, kind: 'decor' }
 * No imports, no textures, no addons.
 */
(function () {
  'use strict';
  window.SKI_MODELS = window.SKI_MODELS || {};
  var SKI = window.SKI_MODELS;

  // ------------------------------------------------------------------ raw triangle generators
  // All generators return a flat array of numbers (9 per triangle). Winding does not matter:
  // Builder.add() orients every triangle away from the centroid of its (convex) part.

  function quad(t, a, b, c, d) {
    t.push(a[0], a[1], a[2], b[0], b[1], b[2], c[0], c[1], c[2]);
    t.push(a[0], a[1], a[2], c[0], c[1], c[2], d[0], d[1], d[2]);
  }
  function tri(t, a, b, c) {
    t.push(a[0], a[1], a[2], b[0], b[1], b[2], c[0], c[1], c[2]);
  }

  // rectangular frustum: bottom rectangle wb x db at y0, top rectangle wt x dt at y1
  function taperTris(wb, db, wt, dt, y0, y1, capB, capT) {
    var t = [], x0 = wb / 2, z0 = db / 2, x1 = wt / 2, z1 = dt / 2;
    var b = [[-x0, y0, -z0], [x0, y0, -z0], [x0, y0, z0], [-x0, y0, z0]];
    var u = [[-x1, y1, -z1], [x1, y1, -z1], [x1, y1, z1], [-x1, y1, z1]];
    for (var i = 0; i < 4; i++) { var j = (i + 1) % 4; quad(t, b[i], u[i], u[j], b[j]); }
    if (capB) quad(t, b[0], b[1], b[2], b[3]);
    if (capT) quad(t, u[0], u[1], u[2], u[3]);
    return t;
  }

  // round frustum around the Y axis
  function frustumTris(rb, rt, y0, y1, n, capB, capT, phase) {
    var t = [], B = [], U = [], i, a;
    phase = phase || 0;
    for (i = 0; i < n; i++) {
      a = phase + i * 2 * Math.PI / n;
      B.push([rb * Math.cos(a), y0, rb * Math.sin(a)]);
      U.push([rt * Math.cos(a), y1, rt * Math.sin(a)]);
    }
    for (i = 0; i < n; i++) {
      var j = (i + 1) % n;
      if (rt > 0) tri(t, B[i], U[i], U[j]);
      if (rb > 0) tri(t, B[i], U[j], B[j]);
    }
    if (capB && rb > 0) for (i = 1; i < n - 1; i++) tri(t, B[0], B[i], B[i + 1]);
    if (capT && rt > 0) for (i = 1; i < n - 1; i++) tri(t, U[0], U[i], U[i + 1]);
    return t;
  }

  // convex polygon in the XY plane, extruded along Z from -d/2 to d/2
  function prismTris(pts, d) {
    var t = [], n = pts.length, i, F = [], K = [];
    for (i = 0; i < n; i++) { F.push([pts[i][0], pts[i][1], d / 2]); K.push([pts[i][0], pts[i][1], -d / 2]); }
    for (i = 0; i < n; i++) { var j = (i + 1) % n; quad(t, F[i], F[j], K[j], K[i]); }
    for (i = 1; i < n - 1; i++) { tri(t, F[0], F[i], F[i + 1]); tri(t, K[0], K[i], K[i + 1]); }
    return t;
  }

  // lathe: profile = [[r, y], ...] bottom to top, n segments
  function latheTris(profile, n) {
    var t = [], k, i, a0, a1;
    for (k = 0; k < profile.length - 1; k++) {
      var r0 = profile[k][0], y0 = profile[k][1], r1 = profile[k + 1][0], y1 = profile[k + 1][1];
      for (i = 0; i < n; i++) {
        a0 = i * 2 * Math.PI / n; a1 = (i + 1) * 2 * Math.PI / n;
        var b0 = [r0 * Math.cos(a0), y0, r0 * Math.sin(a0)], b1 = [r0 * Math.cos(a1), y0, r0 * Math.sin(a1)];
        var u0 = [r1 * Math.cos(a0), y1, r1 * Math.sin(a0)], u1 = [r1 * Math.cos(a1), y1, r1 * Math.sin(a1)];
        if (r1 > 0) tri(t, b0, u0, u1);
        if (r0 > 0) tri(t, b0, u1, b1);
      }
    }
    return t;
  }

  function geomTris(g) {
    var gg = g.index ? g.toNonIndexed() : g;
    var arr = Array.prototype.slice.call(gg.attributes.position.array);
    if (gg !== g) gg.dispose();
    g.dispose();
    return arr;
  }

  // ------------------------------------------------------------------ builder
  function Builder(T) { this.T = T; this.p = []; this.n = []; this.c = []; this._col = new T.Color(); }

  Builder.prototype.mat = function (x, y, z, rx, ry, rz, sx, sy, sz) {
    var T = this.T, m = new T.Matrix4();
    m.compose(
      new T.Vector3(x || 0, y || 0, z || 0),
      new T.Quaternion().setFromEuler(new T.Euler(rx || 0, ry || 0, rz || 0, 'XYZ')),
      new T.Vector3(sx == null ? 1 : sx, sy == null ? 1 : sy, sz == null ? 1 : sz));
    return m;
  };

  // color: hex number | [sideHex, topHex] | function (nx, ny, nz, cx, cy, cz) -> hex
  Builder.prototype.add = function (tris, color, m) {
    var T = this.T, v = new T.Vector3(), P = [], i, cx = 0, cy = 0, cz = 0, nv = tris.length / 3;
    for (i = 0; i < nv; i++) {
      v.set(tris[i * 3], tris[i * 3 + 1], tris[i * 3 + 2]);
      if (m) v.applyMatrix4(m);
      P.push(v.x, v.y, v.z); cx += v.x; cy += v.y; cz += v.z;
    }
    cx /= nv; cy /= nv; cz /= nv;
    for (i = 0; i < P.length; i += 9) {
      var ax = P[i], ay = P[i + 1], az = P[i + 2], bx = P[i + 3], by = P[i + 4], bz = P[i + 5], qx = P[i + 6], qy = P[i + 7], qz = P[i + 8];
      var e1x = bx - ax, e1y = by - ay, e1z = bz - az, e2x = qx - ax, e2y = qy - ay, e2z = qz - az;
      var nx = e1y * e2z - e1z * e2y, ny = e1z * e2x - e1x * e2z, nz = e1x * e2y - e1y * e2x;
      var len = Math.sqrt(nx * nx + ny * ny + nz * nz);
      if (len < 1e-10) continue;                       // degenerate
      nx /= len; ny /= len; nz /= len;
      var tx = (ax + bx + qx) / 3, ty = (ay + by + qy) / 3, tz = (az + bz + qz) / 3;
      if (nx * (tx - cx) + ny * (ty - cy) + nz * (tz - cz) < 0) {   // flip to face outwards
        var s;
        s = bx; bx = qx; qx = s; s = by; by = qy; qy = s; s = bz; bz = qz; qz = s;
        nx = -nx; ny = -ny; nz = -nz;
      }
      var hex = typeof color === 'function' ? color(nx, ny, nz, tx, ty, tz)
        : (color instanceof Array ? (ny > 0.45 ? color[1] : color[0]) : color);
      this._col.setHex(hex);
      this.p.push(ax, ay, az, bx, by, bz, qx, qy, qz);
      for (var k = 0; k < 3; k++) { this.n.push(nx, ny, nz); this.c.push(this._col.r, this._col.g, this._col.b); }
    }
    return this;
  };

  // box centred on (x, y, z)
  Builder.prototype.box = function (w, h, d, col, x, y, z, rx, ry, rz) {
    return this.add(taperTris(w, d, w, d, -h / 2, h / 2, true, true), col, this.mat(x, y, z, rx, ry, rz));
  };
  // box standing on (x, y, z), no bottom face
  Builder.prototype.post = function (w, h, d, col, x, y, z, rx, ry, rz) {
    return this.add(taperTris(w, d, w, d, 0, h, false, true), col, this.mat(x, y, z, rx, ry, rz));
  };
  // rectangular frustum standing on (x, y, z)
  Builder.prototype.taper = function (wb, db, wt, dt, h, col, x, y, z, rx, ry, rz, capB) {
    return this.add(taperTris(wb, db, wt, dt, 0, h, !!capB, true), col, this.mat(x, y, z, rx, ry, rz));
  };
  // round frustum standing on (x, y, z); caps: 0 none, 1 bottom, 2 top (default), 3 both
  Builder.prototype.cyl = function (rb, rt, h, n, col, x, y, z, rx, ry, rz, caps) {
    if (caps == null) caps = 2;
    return this.add(frustumTris(rb, rt, 0, h, n, !!(caps & 1), !!(caps & 2)), col, this.mat(x, y, z, rx, ry, rz));
  };
  // icosahedron blob centred on (x, y, z)
  Builder.prototype.ball = function (r, col, x, y, z, sx, sy, sz, ry, rx) {
    var T = this.T;
    return this.add(geomTris(new T.IcosahedronGeometry(1, 0)), col,
      this.mat(x, y, z, rx || 0, ry || 0, 0, r * (sx == null ? 1 : sx), r * (sy == null ? 1 : sy), r * (sz == null ? 1 : sz)));
  };
  Builder.prototype.octa = function (r, col, x, y, z, sx, sy, sz, ry) {
    var T = this.T;
    return this.add(geomTris(new T.OctahedronGeometry(1, 0)), col,
      this.mat(x, y, z, 0, ry || 0, 0, r * (sx == null ? 1 : sx), r * (sy == null ? 1 : sy), r * (sz == null ? 1 : sz)));
  };
  Builder.prototype.prism = function (pts, d, col, x, y, z, rx, ry, rz) {
    return this.add(prismTris(pts, d), col, this.mat(x, y, z, rx, ry, rz));
  };
  // wheel with its axle along X, centred on (x, y, z); only the outer face is capped
  Builder.prototype.wheel = function (r, w, n, tyre, hub, x, y, z, bothCaps) {
    var out = x >= 0 ? 1 : -1;
    var colf = function (nx) { return Math.abs(nx) > 0.9 ? hub : tyre; };
    return this.add(frustumTris(r, r, -w / 2, w / 2, n, !!bothCaps, true, Math.PI / n), colf,
      this.mat(x, y, z, 0, 0, -out * Math.PI / 2));
  };
  Builder.prototype.lathe = function (profile, n, col, x, y, z) {
    return this.add(latheTris(profile, n), col, this.mat(x, y, z));
  };

  // normalise (base on y = 0, centred in x/z, largest dimension 1) and build the BufferGeometry
  Builder.prototype.done = function () {
    var T = this.T, p = this.p, i, mn = [Infinity, Infinity, Infinity], mx = [-Infinity, -Infinity, -Infinity];
    for (i = 0; i < p.length; i += 3) for (var k = 0; k < 3; k++) {
      if (p[i + k] < mn[k]) mn[k] = p[i + k];
      if (p[i + k] > mx[k]) mx[k] = p[i + k];
    }
    var s = 1 / Math.max(mx[0] - mn[0], mx[1] - mn[1], mx[2] - mn[2]);
    var ox = (mn[0] + mx[0]) / 2, oz = (mn[2] + mx[2]) / 2;
    var pos = new Float32Array(p.length);
    for (i = 0; i < p.length; i += 3) {
      pos[i] = (p[i] - ox) * s; pos[i + 1] = (p[i + 1] - mn[1]) * s; pos[i + 2] = (p[i + 2] - oz) * s;
    }
    var g = new T.BufferGeometry();
    g.setAttribute('position', new T.BufferAttribute(pos, 3));
    g.setAttribute('normal', new T.BufferAttribute(new Float32Array(this.n), 3));
    g.setAttribute('color', new T.BufferAttribute(new Float32Array(this.c), 3));
    g.computeBoundingBox();
    g.computeBoundingSphere();
    return { geometry: g };
  };

  // tint: the colours of the model that an instance may repaint (a cabin's body, a house's walls);
  // tools/pack_models.py marks their vertices, the app's shader mixes the instance's tint in there only
  function def(name, he, en, fn, tint) {
    var f = function (THREE) { return fn(new Builder(THREE)).done(); };
    f.meta = { he: he, en: en, kind: 'decor' };
    if (tint) f.meta.tint = tint;
    SKI[name] = f;
  }
  // the same tools for the libraries that come after this one (models_lifts.js, models_village.js)
  window.SKI_KIT = { Builder: Builder, def: def, frustumTris: frustumTris, taperTris: taperTris, prismTris: prismTris, latheTris: latheTris };

  // ------------------------------------------------------------------ palette
  var WHITE = 0xffffff, SNOW = 0xf4f8fc, SNOW_SH = 0xdbe6f0, CREAM = 0xf3ead6;
  var DARK = 0x23272e, GLASS = 0x26384d, TYRE = 0x25262b, HUB = 0xaab1b8;
  var BARK = 0x7a4e2b, BARK_D = 0x5b3a20, WOOD = 0x8f5c32, WOOD_D = 0x6b4323;
  var RED = 0xd9382c, YELLOW = 0xffc93c, BLUE = 0x2d6cc0, ORANGE = 0xf08a2c;
  var STONE = 0x8d949b, STONE_L = 0xb4bac0;

  // ------------------------------------------------------------------ trees
  function conifer(b, P) {
    b.cyl(0.085, 0.065, 0.36, 5, P.trunk, 0, 0, 0, 0, 0, 0, 0);
    for (var i = 0; i < P.tiers.length; i++) {
      var t = P.tiers[i];                       // [radius, height, y, colour]
      b.cyl(t[0], 0, t[1], P.n, t[3], 0, t[2], 0, 0, i * 0.5, 0, 0);
    }
    return b;
  }
  def('conifer', 'אשוח', 'Spruce', function (b) {
    return conifer(b, { trunk: BARK, n: 7, tiers: [[0.44, 0.56, 0.24, 0x1f6b3a], [0.34, 0.5, 0.55, 0x2a8446], [0.23, 0.46, 0.86, 0x39a055]] });
  });
  def('conifer2', 'אשוח כחלחל', 'Blue spruce', function (b) {
    return conifer(b, { trunk: BARK_D, n: 6, tiers: [[0.36, 0.6, 0.22, 0x1d5a52], [0.28, 0.56, 0.6, 0x24706a], [0.19, 0.52, 0.98, 0x2f8a80]] });
  });

  function coniferSnowy(b, P) {
    b.cyl(0.08, 0.06, 0.36, 3, P.trunk, 0, 0, 0, 0, 0, 0, 0);
    for (var i = 0; i < P.tiers.length; i++) {
      var t = P.tiers[i], r = t[0], h = t[1], y = t[2], f = P.snowFrom;   // snow covers the upper (1 - f) of the cone
      b.cyl(r, r * (1 - f), h * f, P.n, t[3], 0, y, 0, 0, i * 0.5, 0, 0);
      b.cyl(r * (1 - f) + 0.035, 0, h * (1 - f) + 0.03, P.n, SNOW, 0, y + h * f, 0, 0, i * 0.5, 0, 1);
    }
    return b;
  }
  def('coniferSnowy', 'אשוח מושלג', 'Snowy spruce', function (b) {
    return coniferSnowy(b, { trunk: BARK, n: 5, snowFrom: 0.42, tiers: [[0.44, 0.56, 0.24, 0x1f6b3a], [0.34, 0.5, 0.55, 0x2a8446], [0.23, 0.46, 0.86, 0x2f9150]] });
  });
  def('coniferSnowy2', 'אשוח כחלחל מושלג', 'Snowy blue spruce', function (b) {
    return coniferSnowy(b, { trunk: BARK_D, n: 5, snowFrom: 0.3, tiers: [[0.36, 0.6, 0.22, 0x1d5a52], [0.28, 0.56, 0.6, 0x24706a], [0.19, 0.52, 0.98, 0x2a7d74]] });
  });

  def('broadleaf', 'עץ רחב-עלים', 'Broadleaf tree', function (b) {
    b.cyl(0.085, 0.06, 0.5, 5, BARK, 0, 0, 0, 0, 0, 0, 0);
    b.ball(0.42, [0x3f9a3c, 0x6cc04a], 0, 0.84, 0, 1, 0.92, 1, 0.3);
    b.ball(0.27, [0x358a35, 0x5cb244], 0.27, 0.6, 0.12, 1, 0.9, 1, 1.1);
    return b;
  });
  def('broadleaf2', 'עץ סתווי', 'Autumn tree', function (b) {
    b.cyl(0.08, 0.055, 0.5, 5, BARK_D, 0, 0, 0, 0, 0, 0, 0);
    b.ball(0.36, [0xe0892a, 0xf6b93b], 0, 0.9, 0, 1, 1.25, 1, 0.9);
    b.ball(0.24, [0xcf6a24, 0xeb9a30], -0.22, 0.62, -0.1, 1, 1, 1, 0.2);
    return b;
  });

  def('bush', 'שיח', 'Bush', function (b) {
    b.ball(0.34, [0x2f8a3c, 0x55b04a], 0, 0.22, 0, 1.1, 0.8, 1, 0.4);
    b.ball(0.24, [0x2a7d38, 0x4aa344], 0.3, 0.16, 0.1, 1, 0.8, 1, 1.3);
    b.ball(0.2, [0x338f3e, 0x5fba50], -0.28, 0.14, -0.08, 1, 0.8, 1, 2.2);
    b.octa(0.05, 0xe8457a, 0.08, 0.46, 0.14);
    b.octa(0.045, 0xe8457a, -0.14, 0.38, 0.2);
    b.octa(0.045, 0xe8457a, 0.34, 0.31, 0.2);
    return b;
  });

  def('flowerPatch', 'ערוגת פרחים', 'Flower patch', function (b) {
    b.cyl(0.5, 0.42, 0.07, 7, [0x4c9f3e, 0x6dbd4c], 0, 0, 0);
    var F = [[0.0, 0.02, 0.3, RED], [0.27, 0.12, 0.22, YELLOW], [-0.26, 0.14, 0.24, 0x9b4fd0], [0.1, -0.26, 0.26, WHITE],
      [-0.12, -0.2, 0.2, YELLOW], [-0.05, 0.3, 0.19, 0xff6fa8], [0.3, -0.14, 0.18, RED], [-0.32, -0.08, 0.17, WHITE]];
    for (var i = 0; i < F.length; i++) {
      var f = F[i];
      b.cyl(0.016, 0.016, f[2], 3, 0x2f7d32, f[0], 0.05, f[1], 0, 0, 0, 0);
      b.octa(0.085, f[3], f[0], 0.05 + f[2], f[1], 1, 0.6, 1, i * 0.7);
    }
    return b;
  });

  def('rock', 'סלע', 'Rock', function (b) {
    b.ball(0.42, [STONE, STONE_L], 0, 0.2, 0, 1.25, 0.75, 1, 0.5, 0.3);
    b.ball(0.26, [0x7b828a, 0xa3aab1], 0.44, 0.1, 0.14, 1.1, 0.8, 1.2, 1.4, 0.5);
    b.ball(0.16, [STONE, STONE_L], -0.4, 0.05, 0.26, 1.2, 0.8, 1, 2.3, 0.2);
    return b;
  });

  // ------------------------------------------------------------------ animals (walking towards +Z)
  def('cow', 'פרה', 'Cow', function (b) {
    var BR = 0x8a4f27, BR_D = 0x6b3a1c, W = 0xfbf6ea, PINK = 0xf0a6a0;
    b.box(0.42, 0.38, 0.8, BR, 0, 0.5, 0);
    b.box(0.44, 0.3, 0.24, W, 0, 0.555, 0.06);             // white saddle band, visible from above
    b.box(0.26, 0.1, 0.2, W, 0.09, 0.65, -0.3);            // rump patch
    b.box(0.25, 0.25, 0.26, BR, 0, 0.66, 0.5);             // head
    b.box(0.1, 0.06, 0.22, W, 0, 0.77, 0.52);              // blaze
    b.box(0.21, 0.13, 0.1, PINK, 0, 0.6, 0.66);            // muzzle
    b.cyl(0.035, 0, 0.17, 3, CREAM, 0.1, 0.76, 0.44, 0, 0, -0.9, 0);
    b.cyl(0.035, 0, 0.17, 3, CREAM, -0.1, 0.76, 0.44, 0, 0, 0.9, 0);
    var L = [[0.14, 0.29], [-0.14, 0.29], [0.14, -0.29], [-0.14, -0.29]];
    for (var i = 0; i < 4; i++) b.post(0.1, 0.33, 0.1, i < 2 ? W : BR_D, L[i][0], 0, L[i][1]);
    b.box(0.17, 0.08, 0.17, PINK, 0, 0.28, -0.16);         // udder
    b.box(0.045, 0.3, 0.045, BR_D, 0, 0.52, -0.42);        // tail
    return b;
  });

  def('sheep', 'כבשה', 'Sheep', function (b) {
    var WL = [0xe9e2d0, 0xfffdf5], BLK = 0x2f2a2a;
    b.ball(0.3, WL, 0, 0.43, 0, 0.95, 0.85, 1.35, 0.3);
    b.ball(0.2, WL, 0, 0.6, -0.04, 1.15, 0.7, 1.4, 1.2);
    b.box(0.17, 0.18, 0.2, BLK, 0, 0.52, 0.42);
    b.box(0.32, 0.045, 0.07, BLK, 0, 0.58, 0.37);          // ears
    var L = [[0.13, 0.2], [-0.13, 0.2], [0.13, -0.2], [-0.13, -0.2]];
    for (var i = 0; i < 4; i++) b.post(0.065, 0.26, 0.065, BLK, L[i][0], 0, L[i][1]);
    return b;
  });

  def('deer', 'אייל', 'Deer', function (b) {
    var TAN = 0xb9773a, TAN_D = 0x8c5626, ANT = 0xf1e3c2;
    b.box(0.23, 0.26, 0.62, TAN, 0, 0.62, 0);
    b.box(0.2, 0.16, 0.05, WHITE, 0, 0.64, -0.31);                 // white rump
    b.box(0.13, 0.4, 0.15, TAN, 0, 0.86, 0.32, 0.45);              // neck
    b.box(0.14, 0.14, 0.24, TAN, 0, 1.06, 0.47);                   // head
    b.box(0.09, 0.08, 0.06, DARK, 0, 1.03, 0.61);                  // nose
    b.box(0.34, 0.04, 0.07, TAN_D, 0, 1.11, 0.39);                 // ears
    for (var s = -1; s <= 1; s += 2) {                             // antlers: exaggerated spikes
      b.cyl(0.035, 0, 0.36, 3, ANT, s * 0.05, 1.11, 0.42, -0.35, 0, -s * 0.55, 0);
      b.cyl(0.03, 0, 0.2, 3, ANT, s * 0.13, 1.24, 0.38, 0.7, 0, -s * 0.2, 0);
      b.cyl(0.03, 0, 0.18, 3, ANT, s * 0.19, 1.34, 0.34, -0.2, 0, -s * 1.0, 0);
    }
    var L = [[0.08, 0.24], [-0.08, 0.24], [0.08, -0.24], [-0.08, -0.24]];
    for (var i = 0; i < 4; i++) b.post(0.055, 0.5, 0.055, TAN_D, L[i][0], 0, L[i][1]);
    return b;
  });

  def('horse', 'סוס', 'Horse', function (b) {
    var CH = 0x9a4f24, CH_D = 0x74381a, MANE = 0x241812;
    b.box(0.27, 0.3, 0.72, CH, 0, 0.7, 0);
    b.box(0.15, 0.46, 0.21, CH, 0, 1.0, 0.38, 0.6);                // neck
    b.box(0.13, 0.15, 0.32, CH, 0, 1.17, 0.6, 0.45);               // head
    b.box(0.05, 0.03, 0.14, WHITE, 0, 1.2, 0.69, 0.45);            // blaze
    b.box(0.055, 0.44, 0.09, MANE, 0, 1.06, 0.28, 0.6);            // mane
    b.box(0.08, 0.42, 0.08, MANE, 0, 0.6, -0.42, 0.3);             // tail
    var L = [[0.09, 0.28], [-0.09, 0.28], [0.09, -0.28], [-0.09, -0.28]];
    for (var i = 0; i < 4; i++) b.post(0.075, 0.56, 0.075, CH_D, L[i][0], 0, L[i][1]);
    return b;
  });

  // ------------------------------------------------------------------ vehicles (driving towards +Z)
  function wheels4(b, r, w, n, x, zf, zr, hub) {
    b.wheel(r, w, n, TYRE, hub, x, r, zf); b.wheel(r, w, n, TYRE, hub, -x, r, zf);
    b.wheel(r, w, n, TYRE, hub, x, r, zr); b.wheel(r, w, n, TYRE, hub, -x, r, zr);
  }

  // body stays pure white so the instance colour tints it; windows / tyres stay dark
  def('car', 'מכונית', 'Car', function (b) {
    wheels4(b, 0.095, 0.08, 6, 0.2, 0.3, -0.3, HUB);
    b.box(0.44, 0.15, 0.98, WHITE, 0, 0.165, 0);
    b.taper(0.41, 0.62, 0.35, 0.4, 0.15, GLASS, 0, 0.24, -0.06);
    b.box(0.36, 0.025, 0.41, WHITE, 0, 0.4, -0.06);
    b.box(0.38, 0.045, 0.02, 0xfff2a8, 0, 0.19, 0.49);     // head lights
    b.box(0.38, 0.045, 0.02, 0xe0352b, 0, 0.19, -0.49);    // tail lights
    return b;
  });

  def('bus', 'אוטובוס', 'Bus', function (b) {
    var Y = 0xffc21a;
    wheels4(b, 0.07, 0.06, 6, 0.135, 0.3, -0.3, HUB);
    b.box(0.3, 0.16, 1.0, Y, 0, 0.13, 0);
    b.box(0.31, 0.035, 1.005, RED, 0, 0.16, 0);            // post-bus stripe
    b.box(0.305, 0.11, 1.004, GLASS, 0, 0.265, 0);         // window band
    b.box(0.3, 0.04, 1.0, WHITE, 0, 0.34, 0);              // roof
    b.box(0.26, 0.035, 0.02, 0xfff2a8, 0, 0.1, 0.5);
    return b;
  });

  def('motorcycle', 'אופנוע', 'Motorcycle', function (b) {
    var JACKET = 0x2d6cc0, BIKE = RED;
    b.wheel(0.2, 0.08, 6, TYRE, 0x3b3f47, 0, 0.2, 0.34, true);
    b.wheel(0.2, 0.08, 6, TYRE, 0x3b3f47, 0, 0.2, -0.34, true);
    b.box(0.12, 0.17, 0.44, 0x4a4f57, 0, 0.3, 0);                  // engine / frame
    b.box(0.16, 0.11, 0.26, BIKE, 0, 0.44, 0.1);                   // tank
    b.cyl(0.03, 0.03, 0.36, 3, 0x8a9098, 0, 0.22, 0.36, -0.4, 0, 0, 0);   // fork
    b.box(0.4, 0.035, 0.035, DARK, 0, 0.57, 0.24);                 // handlebar
    b.box(0.1, 0.08, 0.03, 0xfff2a8, 0, 0.47, 0.27);               // head light
    b.box(0.24, 0.34, 0.16, JACKET, 0, 0.66, -0.1, 0.5);           // rider torso, leaning forward
    b.box(0.17, 0.17, 0.18, WHITE, 0, 0.9, 0.06);                  // helmet
    b.cyl(0.035, 0.035, 0.3, 3, JACKET, 0.14, 0.72, 0.0, 1.9, 0, 0, 0);   // arms
    b.cyl(0.035, 0.035, 0.3, 3, JACKET, -0.14, 0.72, 0.0, 1.9, 0, 0, 0);
    b.cyl(0.055, 0.045, 0.28, 4, DARK, 0.12, 0.5, -0.14, 2.6, 0, 0, 0);   // legs
    b.cyl(0.055, 0.045, 0.28, 4, DARK, -0.12, 0.5, -0.14, 2.6, 0, 0, 0);
    return b;
  });

  def('tractor', 'טרקטור', 'Tractor', function (b) {
    var BODY = 0xd9382c, HUBY = 0xffc93c;
    b.wheel(0.25, 0.15, 8, TYRE, HUBY, 0.25, 0.25, -0.22, true); b.wheel(0.25, 0.15, 8, TYRE, HUBY, -0.25, 0.25, -0.22, true);
    b.wheel(0.13, 0.1, 6, TYRE, HUBY, 0.2, 0.13, 0.36, true); b.wheel(0.13, 0.1, 6, TYRE, HUBY, -0.2, 0.13, 0.36, true);
    b.post(0.22, 0.2, 0.56, BODY, 0, 0.26, 0.2);                   // hood (no bottom face)
    b.box(0.3, 0.14, 0.34, BODY, 0, 0.36, -0.24);                  // cab base
    b.box(0.29, 0.22, 0.3, GLASS, 0, 0.54, -0.24);                 // cab glass
    b.box(0.36, 0.045, 0.4, BODY, 0, 0.67, -0.24);                 // roof
    b.cyl(0.03, 0.03, 0.26, 3, DARK, 0.07, 0.46, 0.3);           // exhaust
    return b;
  });

  def('camperVan', 'קרוואן', 'Camper van', function (b) {
    var LOW = 0xf0812c;
    wheels4(b, 0.09, 0.07, 6, 0.18, 0.3, -0.3, 0xf3ead6);
    b.box(0.4, 0.17, 1.0, LOW, 0, 0.175, 0);                       // lower body
    b.box(0.4, 0.15, 0.98, CREAM, 0, 0.335, -0.01);                // upper body
    b.box(0.405, 0.09, 0.66, GLASS, 0, 0.34, -0.05);               // side windows
    b.box(0.34, 0.1, 0.02, GLASS, 0, 0.34, 0.482);                 // windscreen
    b.box(0.38, 0.03, 0.96, CREAM, 0, 0.425, -0.01);               // roof
    b.taper(0.3, 0.52, 0.26, 0.46, 0.08, WHITE, 0, 0.44, -0.12);   // pop-top
    b.box(0.3, 0.045, 0.02, 0xfff2a8, 0, 0.2, 0.5);                // head lights
    return b;
  });

  // ------------------------------------------------------------------ buildings (front = +Z)
  def('chalet', 'בקתה אלפינית', 'Alpine chalet', function (b) {
    var GLOW = 0xffd66b;
    b.post(0.8, 0.26, 0.7, CREAM, 0, 0, 0);                        // plastered ground floor
    b.post(0.86, 0.26, 0.76, WOOD, 0, 0.26, 0);                    // wooden upper floor
    b.prism([[-0.52, 0], [0.52, 0], [0, 0.38]], 0.86, WOOD_D, 0, 0.52, 0);   // gable roof body
    var ang = Math.atan2(0.38, 0.52);
    b.box(0.7, 0.08, 0.98, [SNOW_SH, SNOW], 0.27, 0.74, 0, 0, 0, -ang);      // snow slabs
    b.box(0.7, 0.08, 0.98, [SNOW_SH, SNOW], -0.27, 0.74, 0, 0, 0, ang);
    b.post(0.11, 0.3, 0.11, STONE, 0.24, 0.62, -0.18);             // chimney
    b.box(0.15, 0.05, 0.15, SNOW, 0.24, 0.94, -0.18);
    b.box(0.9, 0.08, 0.1, WOOD_D, 0, 0.3, 0.42);                   // balcony
    b.box(0.15, 0.2, 0.03, WOOD_D, 0, 0.1, 0.355);                 // door
    b.box(0.15, 0.1, 0.03, GLOW, 0.25, 0.15, 0.355);               // lit windows
    b.box(0.15, 0.1, 0.03, GLOW, -0.25, 0.15, 0.355);
    b.box(0.14, 0.1, 0.03, GLOW, 0.2, 0.43, 0.385);
    b.box(0.14, 0.1, 0.03, GLOW, -0.2, 0.43, 0.385);
    return b;
  });

  def('barn', 'אסם', 'Barn', function (b) {
    var BRED = 0xb5382c, ROOF = 0x4f5964;
    b.post(0.7, 0.36, 1.0, BRED, 0, 0, 0);
    b.prism([[-0.39, 0], [0.39, 0], [0.27, 0.22], [0, 0.34], [-0.27, 0.22]], 1.0,
      function (nx, ny, nz) { return Math.abs(nz) > 0.9 ? BRED : ROOF; }, 0, 0.36, 0);     // gambrel roof, red gable ends
    b.box(0.34, 0.32, 0.02, WHITE, 0, 0.16, 0.5);                  // door frame
    b.box(0.27, 0.27, 0.03, WOOD_D, 0, 0.135, 0.5);                // door
    b.box(0.12, 0.12, 0.02, WHITE, 0, 0.48, 0.5);                  // loft hatch
    b.box(0.71, 0.1, 0.16, WHITE, 0, 0.2, 0.2);                    // side windows
    b.box(0.71, 0.1, 0.16, WHITE, 0, 0.2, -0.25);
    b.cyl(0.15, 0.15, 0.66, 7, [0xcfd5da, 0xe6eaed], 0.52, 0, -0.22, 0, 0, 0, 0);          // silo
    b.cyl(0.15, 0, 0.13, 7, 0x8d99a5, 0.52, 0.66, -0.22, 0, 0, 0, 0);
    return b;
  });

  def('churchSmall', 'כנסיית כפר', 'Village church', function (b) {
    var WALL = 0xf6f1e4, ROOF = 0xb8402e, GOLD = 0xf2c230;
    b.post(0.4, 0.36, 0.7, WALL, 0, 0, -0.12);                     // nave
    b.prism([[-0.24, 0], [0.24, 0], [0, 0.26]], 0.72,
      function (nx, ny, nz) { return Math.abs(nz) > 0.9 ? WALL : ROOF; }, 0, 0.36, -0.12);
    b.cyl(0.17, 0.17, 0.3, 6, WALL, 0, 0, -0.47, 0, 0, 0, 0);      // apse
    b.cyl(0.19, 0, 0.16, 6, ROOF, 0, 0.3, -0.47, 0, 0, 0, 0);
    b.post(0.27, 0.78, 0.27, WALL, 0, 0, 0.34);                    // tower
    b.taper(0.32, 0.32, 0, 0, 0.62, ROOF, 0, 0.78, 0.34, 0, 0, 0, true);   // spire
    b.octa(0.045, GOLD, 0, 1.42, 0.34);
    b.box(0.28, 0.13, 0.1, GLASS, 0, 0.62, 0.34);                  // belfry openings
    b.box(0.1, 0.13, 0.28, GLASS, 0, 0.62, 0.34);
    b.box(0.11, 0.18, 0.03, WOOD_D, 0, 0.09, 0.475);               // door
    b.box(0.1, 0.1, 0.03, 0x2d4f8a, 0, 0.42, 0.475);               // clock
    b.box(0.41, 0.15, 0.08, GLASS, 0, 0.2, -0.02);                 // nave windows
    b.box(0.41, 0.15, 0.08, GLASS, 0, 0.2, -0.26);
    return b;
  });

  // ------------------------------------------------------------------ lake / sky / field / snow
  def('boat', 'סירת מפרש', 'Sailing boat', function (b) {
    var HULL = 0xd9382c;
    var hull = [[-0.13, -0.5], [0.13, -0.5], [0.18, -0.05], [0, 0.5], [-0.18, -0.05]];
    var deck = [[-0.1, -0.46], [0.1, -0.46], [0.14, -0.05], [0, 0.4], [-0.14, -0.05]];
    b.prism(hull, 0.15, [HULL, 0xf3ead6], 0, 0.075, 0, Math.PI / 2);
    b.prism(deck, 0.03, 0xd8b98a, 0, 0.15, 0, Math.PI / 2);
    b.box(0.16, 0.07, 0.2, WHITE, 0, 0.19, -0.2);                  // cabin
    b.cyl(0.014, 0.014, 0.9, 3, WOOD_D, 0, 0.15, 0.06, 0, 0, 0, 0);          // mast
    b.prism([[0, 0], [0.46, 0], [0, 0.74]], 0.035, WHITE, 0.0, 0.25, 0.03, 0, Math.PI / 2 + 0.22);   // main sail
    b.prism([[0, 0], [-0.36, 0], [0, 0.6]], 0.035, 0xffc93c, 0.0, 0.22, 0.09, 0, Math.PI / 2 + 0.22); // jib
    return b;
  });

  // base y = 0 is the bottom of the basket
  def('hotAirBalloon', 'כדור פורח', 'Hot-air balloon', function (b) {
    var N = 10, STR = [RED, YELLOW];
    b.taper(0.2, 0.2, 0.25, 0.25, 0.18, 0x9a6b3a, 0, 0, 0, 0, 0, 0, true);
    b.box(0.27, 0.03, 0.27, 0x6b4323, 0, 0.18, 0);
    var c = 0.105;
    b.cyl(0.012, 0.012, 0.4, 3, 0x5b3a20, c, 0.18, c, 0, 0, 0, 0); b.cyl(0.012, 0.012, 0.4, 3, 0x5b3a20, -c, 0.18, c, 0, 0, 0, 0);
    b.cyl(0.012, 0.012, 0.4, 3, 0x5b3a20, c, 0.18, -c, 0, 0, 0, 0); b.cyl(0.012, 0.012, 0.4, 3, 0x5b3a20, -c, 0.18, -c, 0, 0, 0, 0);
    b.lathe([[0.17, 0.52], [0.43, 0.88], [0.58, 1.28], [0.52, 1.62], [0.3, 1.88], [0, 1.98]], N,
      function (nx, ny, nz, x, y, z) {
        if (y < 0.72) return BLUE;                                  // skirt
        if (y > 1.9) return BLUE;                                   // crown
        var a = Math.atan2(z, x); if (a < 0) a += 2 * Math.PI;
        return STR[Math.floor(a / (2 * Math.PI / N)) % 2];
      }, 0, 0, 0);
    return b;
  });

  def('haystack', 'ערימת חציר', 'Haystack', function (b) {
    var H1 = 0xd9a93a, H2 = 0xf0c95a;
    // tall beehive stack built on a pole (alpine "Heumandl"): straw skirt, two lighter tiers, pole and cross-bar
    b.cyl(0.4, 0.4, 0.34, 7, 0xc9972f, 0, 0, 0, 0, 0, 0, 0);           // straight darker base
    b.cyl(0.45, 0.27, 0.32, 7, H2, 0, 0.3, 0, 0, 0.45, 0, 0);          // overhanging thatch tier
    b.cyl(0.3, 0.07, 0.3, 7, H1, 0, 0.58, 0, 0, 0.9, 0, 0);            // pointed top
    b.cyl(0.028, 0.028, 0.22, 3, WOOD_D, 0, 0.84, 0);                   // pole sticking out
    b.box(0.3, 0.035, 0.035, WOOD_D, 0, 0.99, 0, 0, 0.5);                      // cross-bar
    return b;
  });

  // skis along +Z
  def('skier', 'גולש סקי', 'Skier', function (b) {
    var JACKET = RED, PANTS = 0x25324c, SKIN = 0xf2c9a0;
    b.box(0.07, 0.022, 0.96, BLUE, 0.1, 0.011, 0.04); b.box(0.07, 0.022, 0.96, BLUE, -0.1, 0.011, 0.04);
    b.post(0.09, 0.4, 0.1, PANTS, 0.1, 0.02, 0); b.post(0.09, 0.4, 0.1, PANTS, -0.1, 0.02, 0);
    b.box(0.3, 0.34, 0.17, JACKET, 0, 0.58, 0.03, 0.25);
    b.box(0.16, 0.15, 0.16, SKIN, 0, 0.84, 0.09);
    b.box(0.18, 0.09, 0.18, YELLOW, 0, 0.93, 0.08);                // helmet
    b.box(0.165, 0.05, 0.03, DARK, 0, 0.87, 0.17);                 // goggles
    b.cyl(0.04, 0.04, 0.3, 3, JACKET, 0.19, 0.7, 0.05, 2.2, 0, 0, 0); b.cyl(0.04, 0.04, 0.3, 3, JACKET, -0.19, 0.7, 0.05, 2.2, 0, 0, 0);
    b.cyl(0.014, 0.014, 0.62, 3, 0x9aa1a8, 0.19, 0.53, 0.3, -2.58, 0, 0, 0); b.cyl(0.014, 0.014, 0.62, 3, 0x9aa1a8, -0.19, 0.53, 0.3, -2.58, 0, 0, 0);
    return b;
  });

  // board along +Z (the way it goes), the rider standing across it and looking ahead
  def('snowboarder', 'גולש סנובורד', 'Snowboarder', function (b) {
    var JACKET = RED, PANTS = 0x25324c, SKIN = 0xf2c9a0;
    b.box(0.25, 0.026, 0.92, 0x9b4fd0, 0, 0.013, 0);
    b.box(0.25, 0.026, 0.1, 0x9b4fd0, 0, 0.03, 0.47, -0.35); b.box(0.25, 0.026, 0.1, 0x9b4fd0, 0, 0.03, -0.47, 0.35);   // raised tips
    b.post(0.1, 0.38, 0.1, PANTS, 0, 0.026, 0.19); b.post(0.1, 0.38, 0.1, PANTS, 0, 0.026, -0.19);
    b.box(0.18, 0.34, 0.34, JACKET, 0.02, 0.57, 0);
    b.box(0.08, 0.08, 0.26, JACKET, 0.03, 0.66, 0.29); b.box(0.08, 0.08, 0.26, JACKET, 0.03, 0.66, -0.29);   // arms out for balance
    b.box(0.16, 0.15, 0.16, SKIN, 0.02, 0.83, 0.03);
    b.box(0.18, 0.09, 0.18, YELLOW, 0.02, 0.92, 0.03);             // helmet
    b.box(0.165, 0.05, 0.03, DARK, 0.02, 0.86, 0.115);             // goggles
    return b;
  });

  def('snowman', 'איש שלג', 'Snowman', function (b) {
    var S = [SNOW_SH, WHITE];
    b.ball(0.31, S, 0, 0.27, 0, 1, 0.92, 1, 0.2);
    b.ball(0.23, S, 0, 0.68, 0, 1, 0.95, 1, 0.9);
    b.ball(0.165, S, 0, 0.98, 0, 1, 1, 1, 0.4);
    b.cyl(0.17, 0.17, 0.025, 6, DARK, 0, 1.1, 0);                  // hat
    b.cyl(0.11, 0.11, 0.15, 6, DARK, 0, 1.12, 0);
    b.cyl(0.04, 0, 0.17, 4, ORANGE, 0, 0.98, 0.13, Math.PI / 2, 0, 0, 0);    // carrot
    b.cyl(0.15, 0.18, 0.07, 6, RED, 0, 0.82, 0, 0, 0, 0, 0);       // scarf
    b.cyl(0.018, 0.018, 0.34, 3, BARK_D, 0.17, 0.7, 0, 0, 0, -1.0, 0);       // arms
    b.cyl(0.018, 0.018, 0.34, 3, BARK_D, -0.17, 0.7, 0, 0, 0, 1.0, 0);
    b.octa(0.028, DARK, 0.065, 1.03, 0.135); b.octa(0.028, DARK, -0.065, 1.03, 0.135);
    b.octa(0.03, DARK, 0, 0.7, 0.215);
    return b;
  });

  function logPile(b) {
    var END = 0xecc98f, r = 0.14, dy = r * 1.74;
    var colf = function (nx, ny, nz) { return Math.abs(nz) > 0.9 ? END : BARK; };
    var L = [[-0.285, 0, 0.0], [0, 0, 0.03], [0.285, 0, -0.02], [-0.143, 1, 0.02], [0.143, 1, -0.03], [0, 2, 0.01]];
    for (var i = 0; i < L.length; i++)
      b.add(frustumTris(r, r, -0.5, 0.5, 6, true, true, Math.PI / 6), colf, b.mat(L[i][0], r + L[i][1] * dy, L[i][2], Math.PI / 2, 0, 0));
    return b;
  }
  def('pineLogPile', 'ערימת בולי עץ', 'Pine log pile', logPile);
  def('pineLog', 'ערימת בולי עץ', 'Pine log pile', logPile);   // alias of pineLogPile

  // hang point = top centre (x = z = 0, y = 1 after normalisation); cable runs along Z
  def('cableCarCabin', 'קרונית רכבל', 'Gondola cabin', function (b) {
    var BODY = RED, STEEL = 0x596069;
    b.taper(0.4, 0.5, 0.5, 0.6, 0.18, BODY, 0, 0, 0, 0, 0, 0, true);
    b.box(0.51, 0.04, 0.61, WHITE, 0, 0.17, 0);
    b.box(0.49, 0.2, 0.59, GLASS, 0, 0.29, 0);
    b.taper(0.52, 0.62, 0.36, 0.44, 0.1, BODY, 0, 0.39, 0);
    b.post(0.06, 0.44, 0.06, STEEL, 0, 0.49, 0);
    b.box(0.09, 0.08, 0.32, STEEL, 0, 0.96, 0);
    return b;
  });
})();
