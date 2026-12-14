/* models_decor_land.js - procedural low-poly LAND decor models for the ski planets (three.js r128, global THREE).
 *
 * Every entry:  SKI_MODELS.<name> = function (THREE) { return { geometry: THREE.BufferGeometry }; }
 *   - one merged NON-indexed geometry with 'position', 'normal' and 'color' attributes
 *   - meant for MeshLambertMaterial({ vertexColors: true, flatShading: true }) + InstancedMesh
 *   - +Y up, base on y = 0, centred on the origin in x/z, largest dimension exactly 1 unit
 *   - front / direction of travel = +Z   (bridges: 1 unit long along Z)
 *   - SKI_MODELS.<name>.meta = { he, en, kind: 'decor' }
 * Same house style and helper set as models_decor.js (helpers are private copies). No imports, no textures, no addons.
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
  Builder.prototype.add = function (tris, color, m, opt) {   // opt: true = part faces inwards, [x, y, z] = reference point instead of the centroid
    var T = this.T, v = new T.Vector3(), P = [], i, cx = 0, cy = 0, cz = 0, nv = tris.length / 3;
    for (i = 0; i < nv; i++) {
      v.set(tris[i * 3], tris[i * 3 + 1], tris[i * 3 + 2]);
      if (m) v.applyMatrix4(m);
      P.push(v.x, v.y, v.z); cx += v.x; cy += v.y; cz += v.z;
    }
    cx /= nv; cy /= nv; cz /= nv;
    if (opt instanceof Array) { cx = opt[0]; cy = opt[1]; cz = opt[2]; }
    for (i = 0; i < P.length; i += 9) {
      var ax = P[i], ay = P[i + 1], az = P[i + 2], bx = P[i + 3], by = P[i + 4], bz = P[i + 5], qx = P[i + 6], qy = P[i + 7], qz = P[i + 8];
      var e1x = bx - ax, e1y = by - ay, e1z = bz - az, e2x = qx - ax, e2y = qy - ay, e2z = qz - az;
      var nx = e1y * e2z - e1z * e2y, ny = e1z * e2x - e1x * e2z, nz = e1x * e2y - e1y * e2x;
      var len = Math.sqrt(nx * nx + ny * ny + nz * nz);
      if (len < 1e-10) continue;                       // degenerate
      nx /= len; ny /= len; nz /= len;
      var tx = (ax + bx + qx) / 3, ty = (ay + by + qy) / 3, tz = (az + bz + qz) / 3;
      if ((nx * (tx - cx) + ny * (ty - cy) + nz * (tz - cz) < 0) !== (opt === true)) {   // flip to face outwards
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

  function def(name, he, en, fn) {
    var f = function (THREE) { return fn(new Builder(THREE)).done(); };
    f.meta = { he: he, en: en, kind: 'decor' };
    SKI[name] = f;
  }

  // ------------------------------------------------------------------ palette
  var WHITE = 0xffffff, SNOW = 0xf4f8fc, SNOW_SH = 0xdbe6f0, CREAM = 0xf3ead6;
  var DARK = 0x23272e, GLASS = 0x26384d, TYRE = 0x25262b, HUB = 0xaab1b8;
  var BARK = 0x7a4e2b, BARK_D = 0x5b3a20, WOOD = 0x8f5c32, WOOD_D = 0x6b4323;
  var RED = 0xd9382c, YELLOW = 0xffc93c, BLUE = 0x2d6cc0, ORANGE = 0xf08a2c;
  var STONE = 0x8d949b, STONE_L = 0xb4bac0;

  // ------------------------------------------------------------------ extra helpers / palette (land library)
  var STEEL = 0x596069, STEEL_L = 0x9aa3ab, IRON = 0x2a3038, SKIN = 0xf2c9a0, WATER = 0x4fb3e8;
  var WOOD_L = 0xb98a55, FUR_W = 0xfbf6ea, PANTS = 0x3a4252, GREEN = 0x4caf50, TEAL = 0x1f9aa5, TEAL_L = 0x4cc0c8;

  // round / square bar between two points (n = 4 gives a square beam); caps: 0 none, 1 start, 2 end, 3 both (default)
  Builder.prototype.rod = function (a, c, r0, r1, n, col, caps, phase) {
    var T = this.T, A = new T.Vector3(a[0], a[1], a[2]), d = new T.Vector3(c[0] - a[0], c[1] - a[1], c[2] - a[2]);
    var len = d.length(); d.normalize();
    var m = new T.Matrix4().compose(A, new T.Quaternion().setFromUnitVectors(new T.Vector3(0, 1, 0), d), new T.Vector3(1, 1, 1));
    if (caps == null) caps = 3;
    return this.add(frustumTris(r0, r1, 0, len, n, !!(caps & 1), !!(caps & 2), phase == null ? Math.PI / n : phase), col, m);
  };
  // convex polygon given as [z, y] points, extruded along X (width w), centred on x
  Builder.prototype.prismX = function (pts, w, col, x, y, z) {
    return this.add(prismTris(pts, w), col, this.mat(x || 0, y || 0, z || 0, 0, -Math.PI / 2, 0));
  };
  var BELOW = [0, -50, 0];     // reference point for flat, upward facing parts

  // ------------------------------------------------------------------ resort machinery
  def('snowGroomer', 'מפלסת שלג', 'Snow groomer', function (b) {
    var TR = 0x2b2e35, TR_L = 0x4a4f58;
    var prof = [[-0.46, 0.07], [-0.38, 0], [0.38, 0], [0.48, 0.09], [0.4, 0.2], [-0.4, 0.2]];
    b.prismX(prof, 0.22, [TR, TR_L], 0.31, 0, 0);
    b.prismX(prof, 0.22, [TR, TR_L], -0.31, 0, 0);
    b.box(0.56, 0.16, 0.84, RED, 0, 0.26, 0);                       // hull
    b.box(0.5, 0.2, 0.36, GLASS, 0, 0.44, 0.2);                     // cab glass
    b.box(0.56, 0.05, 0.42, [RED, 0xe8574c], 0, 0.565, 0.19);       // cab roof
    b.box(0.5, 0.1, 0.42, [0x3a3f47, STEEL], 0, 0.39, -0.2);        // rear deck
    b.octa(0.05, ORANGE, 0.17, 0.63, 0.1, 1, 1.2, 1);               // beacon
    b.box(0.22, 0.06, 0.2, STEEL, 0, 0.14, 0.52);                   // blade arm
    b.prismX([[0.6, 0], [0.67, 0], [0.76, 0.34], [0.7, 0.34]], 1.04, [YELLOW, 0xffe27a], 0, 0, 0);   // front blade
    b.box(0.22, 0.06, 0.2, STEEL, 0, 0.16, -0.52);                  // tiller arm
    b.box(1.0, 0.12, 0.2, [RED, 0xe8574c], 0, 0.1, -0.68);          // tiller housing
    b.box(1.0, 0.03, 0.14, 0x2d6cc0, 0, 0.02, -0.84);               // finisher flap
    return b;
  });

  def('liftPylon', 'עמוד רכבל', 'Lift pylon', function (b) {
    b.post(0.17, 0.05, 0.17, [STONE, STONE_L], 0, 0, 0);
    b.cyl(0.05, 0.034, 0.86, 6, STEEL_L, 0, 0.05, 0, 0, 0, 0, 0);
    b.box(0.5, 0.045, 0.06, [STEEL_L, 0xc3cad1], 0, 0.9, 0);        // cross-arm
    for (var s = -1; s <= 1; s += 2) {
      b.box(0.03, 0.05, 0.32, STEEL, s * 0.21, 0.94, 0);            // sheave beam
      for (var k = -1; k <= 1; k++) b.wheel(0.048, 0.03, 6, TYRE, YELLOW, s * 0.24, 0.952, k * 0.11);
    }
    return b;
  });

  def('liftStation', 'תחנת רכבל', 'Lift station', function (b) {
    b.box(0.78, 0.04, 1.2, [STONE, STONE_L], 0, 0.02, 0);           // slab
    for (var s = -1; s <= 1; s += 2) {
      b.box(0.05, 0.14, 0.85, WOOD, s * 0.33, 0.11, -0.16);
      b.box(0.04, 0.2, 0.85, GLASS, s * 0.33, 0.28, -0.16);
      b.post(0.05, 0.36, 0.05, STEEL_L, s * 0.33, 0.04, 0.5);       // portal columns at the open end
    }
    b.box(0.7, 0.34, 0.05, WOOD, 0, 0.21, -0.57);                   // back wall
    var roof = [[-0.44, 0.38], [0.44, 0.38], [0.42, 0.48], [0.31, 0.58], [0.12, 0.64], [-0.12, 0.64], [-0.31, 0.58], [-0.42, 0.48]];
    b.prism(roof, 1.3, function (nx, ny, nz) { return Math.abs(nz) > 0.9 ? CREAM : (ny > 0.6 ? TEAL_L : TEAL); }, 0, 0, 0);
    b.cyl(0.04, 0.04, 0.2, 4, STEEL, 0, 0.04, 0.3, 0, 0, 0, 0);     // bull wheel
    b.cyl(0.23, 0.23, 0.045, 7, YELLOW, 0, 0.22, 0.3, 0, 0, 0, 3);
    return b;
  });

  // ------------------------------------------------------------------ buildings / camp
  def('alpineHut', 'בקתת הרים', 'Alpine hut', function (b) {
    var SLATE = 0x4d5560;
    b.post(0.7, 0.26, 0.56, [0x9aa0a6, STONE_L], 0, 0, -0.12);      // stone storey
    b.post(0.72, 0.2, 0.58, WOOD, 0, 0.26, -0.12);                  // timber storey
    b.prism([[-0.48, 0.42], [0.48, 0.42], [0.48, 0.47], [0, 0.82], [-0.48, 0.47]], 0.72,
      function (nx, ny, nz) { return Math.abs(nz) > 0.9 ? WOOD_D : SLATE; }, 0, 0, -0.12);
    b.box(0.14, 0.2, 0.03, WOOD_D, 0.16, 0.1, 0.165);               // door
    b.box(0.28, 0.11, 0.02, RED, -0.1, 0.36, 0.175);                // shutters
    b.box(0.12, 0.11, 0.03, GLASS, -0.1, 0.36, 0.178);
    b.box(0.86, 0.06, 0.36, [WOOD, WOOD_L], 0, 0.03, 0.34);         // terrace
    b.box(0.86, 0.03, 0.03, WOOD_D, 0, 0.21, 0.5);
    b.post(0.035, 0.2, 0.035, WOOD_D, 0.41, 0.06, 0.5);
    b.post(0.035, 0.2, 0.035, WOOD_D, 0, 0.06, 0.5);
    b.post(0.1, 0.22, 0.1, STONE, 0.22, 0.56, -0.3);                // chimney
    b.cyl(0.016, 0.016, 1.0, 3, HUB, -0.41, 0.06, 0.5, 0, 0, 0, 2); // flag pole
    b.box(0.26, 0.18, 0.016, RED, -0.27, 0.96, 0.5);
    b.box(0.09, 0.09, 0.022, WHITE, -0.27, 0.96, 0.5);
    return b;
  });

  def('tent', 'אוהל', 'Tent', function (b) {
    var O2 = 0xdb6d1c;
    var colf = function (nx, ny, nz, cx, cy, cz) {
      if (cy > 0.36) return YELLOW;
      var a = Math.atan2(cz, cx) - Math.PI / 8; if (a < 0) a += 2 * Math.PI;
      return Math.floor(a / (Math.PI / 4)) % 2 ? O2 : ORANGE;
    };
    b.add(latheTris([[0.5, 0], [0.46, 0.2], [0.3, 0.38], [0, 0.46]], 8), colf, b.mat(0, 0, 0, 0, Math.PI / 8, 0));
    b.prism([[-0.17, 0], [0.17, 0], [0, 0.3]], 0.24, function (nx, ny, nz) { return nz > 0.9 ? 0x3a2a20 : YELLOW; }, 0, 0, 0.43);
    b.cyl(0.014, 0.014, 0.3, 3, HUB, 0, 0.44, 0, 0, 0, 0, 2);
    b.prism([[0, 0.6], [0, 0.74], [0.22, 0.67]], 0.014, RED, 0, 0, 0);
    return b;
  });

  def('campfire', 'מדורה', 'Campfire', function (b) {
    var i, a;
    for (i = 0; i < 7; i++) {
      a = i * 2 * Math.PI / 7;
      b.octa(0.12, i % 2 ? [0x7b828a, 0xa3aab1] : [STONE, STONE_L], 0.4 * Math.cos(a), 0.06, 0.4 * Math.sin(a), 1.15, 0.8, 1, i * 0.9);
    }
    for (i = 0; i < 3; i++) {
      a = 0.5 + i * 2 * Math.PI / 3;
      b.rod([0.3 * Math.cos(a), 0.03, 0.3 * Math.sin(a)], [-0.06 * Math.cos(a), 0.3, -0.06 * Math.sin(a)], 0.06, 0.05, 4, BARK_D);
    }
    b.octa(0.18, ORANGE, 0, 0.34, 0, 1, 1.8, 1, 0.4);
    b.octa(0.11, RED, -0.12, 0.26, -0.06, 1, 1.7, 1, 1.0);
    b.octa(0.11, RED, 0.1, 0.24, 0.1, 1, 1.6, 1, 0.2);
    b.octa(0.1, YELLOW, 0.01, 0.52, 0.01, 1, 2.2, 1, 0.9);
    return b;
  });

  def('picnicTable', 'שולחן פיקניק', 'Picnic table', function (b) {
    var s, k;
    b.box(1.0, 0.05, 0.5, [WOOD, WOOD_L], 0, 0.5, 0);
    for (k = -1; k <= 1; k++) b.box(0.2, 0.06, 0.54, k ? RED : WHITE, k * 0.2, 0.502, 0);   // cloth
    for (s = -1; s <= 1; s += 2) {
      b.box(1.0, 0.04, 0.16, [WOOD, WOOD_L], 0, 0.28, s * 0.42);                             // benches
      b.box(0.06, 0.05, 0.98, WOOD_D, s * 0.36, 0.235, 0);
      b.rod([s * 0.36, 0, 0.4], [s * 0.36, 0.48, 0.12], 0.04, 0.04, 4, WOOD_D, 0);
      b.rod([s * 0.36, 0, -0.4], [s * 0.36, 0.48, -0.12], 0.04, 0.04, 4, WOOD_D, 0);
    }
    return b;
  });

  // ------------------------------------------------------------------ people (moving towards +Z)
  function hiker(b, x, z, jacket, pack, hat, ph) {
    b.rod([x + 0.065, 0.38, z], [x + 0.065, 0, z + 0.13 * ph], 0.06, 0.06, 4, PANTS, 2);
    b.rod([x - 0.065, 0.38, z], [x - 0.065, 0, z - 0.13 * ph], 0.06, 0.06, 4, PANTS, 2);
    b.box(0.3, 0.3, 0.17, jacket, x, 0.52, z);
    b.box(0.24, 0.34, 0.14, pack, x, 0.57, z - 0.15);
    b.box(0.17, 0.17, 0.17, SKIN, x, 0.755, z + 0.01);
    b.taper(0.26, 0.26, 0.14, 0.14, 0.08, hat, x, 0.83, z + 0.01);
    b.rod([x + 0.17, 0.5, z + 0.06], [x + 0.2, 0, z + 0.26 * -ph + 0.06], 0.013, 0.013, 3, DARK, 0);
    b.rod([x - 0.17, 0.5, z + 0.06], [x - 0.2, 0, z + 0.26 * ph + 0.06], 0.013, 0.013, 3, DARK, 0);
  }
  def('hikers', 'מטיילים', 'Hikers', function (b) {
    hiker(b, -0.2, 0.2, RED, YELLOW, 0x2d6cc0, 1);
    hiker(b, 0.2, -0.2, BLUE, ORANGE, RED, -1);
    return b;
  });

  def('cyclist', 'רוכב אופניים', 'Cyclist', function (b) {
    var FR = BLUE, J = YELLOW, r = 0.018;
    b.wheel(0.23, 0.04, 8, TYRE, HUB, 0, 0.23, 0.34);
    b.wheel(0.23, 0.04, 8, TYRE, HUB, 0, 0.23, -0.34);
    b.rod([0, 0.24, -0.02], [0, 0.62, -0.15], r, r, 3, FR, 0);       // seat tube
    b.rod([0, 0.57, -0.13], [0, 0.6, 0.24], r, r, 3, FR, 0);         // top tube
    b.rod([0, 0.24, -0.02], [0, 0.56, 0.24], r, r, 3, FR, 0);        // down tube
    b.rod([0, 0.64, 0.23], [0, 0.23, 0.34], r, r, 3, FR, 0);         // fork
    b.rod([0, 0.24, -0.02], [0, 0.23, -0.34], r, r, 3, FR, 0);       // chain stay
    b.box(0.3, 0.03, 0.03, DARK, 0, 0.65, 0.25);                     // handlebar
    b.rod([0, 0.64, -0.16], [0, 0.9, 0.12], 0.11, 0.1, 4, J);        // torso
    b.box(0.15, 0.15, 0.15, SKIN, 0, 0.97, 0.19);
    b.octa(0.11, RED, 0, 1.04, 0.18, 1, 0.6, 1.3);                   // helmet
    b.rod([0.1, 0.86, 0.1], [0.12, 0.66, 0.25], 0.03, 0.03, 3, SKIN, 0);
    b.rod([-0.1, 0.86, 0.1], [-0.12, 0.66, 0.25], 0.03, 0.03, 3, SKIN, 0);
    b.rod([0.07, 0.64, -0.14], [0.07, 0.16, 0.0], 0.05, 0.04, 4, DARK, 0);
    b.rod([-0.07, 0.64, -0.14], [-0.07, 0.56, 0.12], 0.05, 0.045, 4, DARK, 0);
    b.rod([-0.07, 0.56, 0.12], [-0.07, 0.33, 0.04], 0.045, 0.04, 4, SKIN, 0);
    return b;
  });

  def('truck', 'משאית', 'Truck', function (b) {
    var BX = 0x2a9d8f, BX_L = 0x5cc4b6, s;
    b.box(0.5, 0.08, 1.48, DARK, 0, 0.2, 0);
    b.box(0.54, 0.42, 0.36, [ORANGE, 0xf7a54e], 0, 0.45, 0.55);      // cab
    b.box(0.55, 0.15, 0.22, GLASS, 0, 0.53, 0.63);
    b.box(0.6, 0.58, 0.98, [BX, BX_L], 0, 0.53, -0.25);              // cargo box
    b.box(0.54, 0.06, 0.04, HUB, 0, 0.22, 0.75);
    for (s = -1; s <= 1; s += 2) {
      b.wheel(0.13, 0.1, 6, TYRE, HUB, s * 0.25, 0.13, 0.52);
      b.wheel(0.13, 0.1, 6, TYRE, HUB, s * 0.25, 0.13, -0.3);
      b.wheel(0.13, 0.1, 6, TYRE, HUB, s * 0.25, 0.13, -0.57);
    }
    return b;
  });

  // ------------------------------------------------------------------ animals (facing +Z)
  def('ibex', 'יעל', 'Alpine ibex', function (b) {
    var C = 0x9a7650, C_L = 0xb08a60, D = 0x5e4630, H = 0x3b3029, s;
    b.box(0.28, 0.3, 0.62, [C, C_L], 0, 0.56, 0);
    b.rod([0, 0.6, 0.22], [0, 0.88, 0.4], 0.11, 0.09, 4, C);
    b.box(0.17, 0.17, 0.28, [C, C_L], 0, 0.92, 0.47);
    b.rod([0, 0.84, 0.52], [0, 0.68, 0.5], 0.04, 0, 3, D, 0);        // beard
    b.box(0.07, 0.1, 0.05, D, 0, 0.66, -0.32);                       // tail
    for (s = -1; s <= 1; s += 2) {
      b.post(0.085, 0.42, 0.085, D, s * 0.09, 0, 0.22);
      b.post(0.085, 0.42, 0.085, D, s * 0.09, 0, -0.22);
      b.octa(0.05, D, s * 0.12, 0.96, 0.36, 1.4, 0.7, 0.7);          // ears
      var P = [[s * 0.05, 0.98, 0.44], [s * 0.1, 1.26, 0.36], [s * 0.15, 1.4, 0.12], [s * 0.2, 1.3, -0.14]];
      b.rod(P[0], P[1], 0.055, 0.045, 3, H, 0);
      b.rod(P[1], P[2], 0.045, 0.033, 3, H, 0);
      b.rod(P[2], P[3], 0.033, 0.008, 3, H, 0);
    }
    return b;
  });

  def('marmot', 'מרמיטה', 'Marmot', function (b) {
    var C = 0x9a6b3c, C_L = 0xb9854c, BELLY = 0xe9c98f, s;
    b.ball(0.3, [C, C_L], 0, 0.36, 0, 1, 1.25, 0.95, 0.3);
    b.octa(0.22, BELLY, 0, 0.36, 0.17, 0.9, 1.35, 0.6);
    b.ball(0.2, [C, C_L], 0, 0.82, 0.04, 1, 0.9, 1.05, 0.9);
    b.box(0.14, 0.1, 0.1, BELLY, 0, 0.77, 0.22);
    b.octa(0.04, DARK, 0, 0.82, 0.28);
    b.rod([0, 0.1, -0.2], [0, 0.04, -0.5], 0.08, 0.04, 4, BARK_D);
    for (s = -1; s <= 1; s += 2) {
      b.octa(0.055, BARK_D, s * 0.15, 0.96, 0);
      b.octa(0.03, DARK, s * 0.12, 0.87, 0.2);
      b.rod([s * 0.25, 0.54, 0.04], [s * 0.11, 0.42, 0.29], 0.05, 0.045, 4, BARK_D, 2);
      b.box(0.14, 0.07, 0.22, BARK_D, s * 0.14, 0.035, 0.1);
    }
    return b;
  });

  def('stBernard', 'סן ברנרד', 'St. Bernard', function (b) {
    var BR = 0xa8552a, BR_L = 0xbf6a35, EAR = 0x5b2f17, s;
    b.box(0.34, 0.34, 0.7, [BR, BR_L], 0, 0.5, -0.06);
    b.box(0.36, 0.36, 0.2, FUR_W, 0, 0.5, 0.24);                     // white chest
    b.box(0.3, 0.28, 0.26, [BR, BR_L], 0, 0.84, 0.42);               // head
    b.box(0.38, 0.2, 0.1, EAR, 0, 0.82, 0.36);                       // ears
    b.box(0.17, 0.15, 0.2, FUR_W, 0, 0.78, 0.6);                     // muzzle
    b.octa(0.05, DARK, 0, 0.82, 0.7);
    b.box(0.31, 0.045, 0.27, RED, 0, 0.69, 0.42);                    // collar
    b.rod([-0.1, 0.58, 0.5], [0.1, 0.58, 0.5], 0.085, 0.085, 6,
      function (nx) { return Math.abs(nx) > 0.9 ? 0xecc98f : WOOD; });   // barrel
    b.rod([0, 0.6, -0.4], [0, 0.74, -0.64], 0.055, 0.03, 4, FUR_W);
    for (s = -1; s <= 1; s += 2) {
      b.post(0.11, 0.34, 0.11, FUR_W, s * 0.1, 0, 0.2);
      b.post(0.11, 0.34, 0.11, FUR_W, s * 0.1, 0, -0.32);
    }
    return b;
  });

  def('fox', 'שועל', 'Fox', function (b) {
    var F = 0xe0702a, F_L = 0xf08a3c, SOCK = 0x3b2a20, s;
    b.box(0.2, 0.2, 0.56, [F, F_L], 0, 0.37, 0);
    b.box(0.16, 0.14, 0.1, FUR_W, 0, 0.32, 0.26);
    b.add(taperTris(0.26, 0.21, 0.08, 0.07, 0, 0.3, true, true), [F, F_L], b.mat(0, 0.52, 0.2, Math.PI / 2, 0, 0));   // head
    b.box(0.1, 0.05, 0.16, FUR_W, 0, 0.465, 0.42);
    b.octa(0.04, DARK, 0, 0.52, 0.51);
    for (s = -1; s <= 1; s += 2) {
      b.cyl(0.065, 0, 0.19, 4, SOCK, s * 0.085, 0.6, 0.25);
      b.post(0.06, 0.28, 0.06, SOCK, s * 0.07, 0, 0.2);
      b.post(0.06, 0.28, 0.06, SOCK, s * 0.07, 0, -0.2);
    }
    b.octa(0.15, [F, F_L], 0, 0.42, -0.5, 0.85, 0.85, 2.1);          // bushy tail
    b.octa(0.11, WHITE, 0, 0.45, -0.8, 0.9, 0.9, 1.3);
    return b;
  });

  def('hare', 'ארנב שלג', 'Snow hare', function (b) {
    var W = [0xcfdcea, WHITE], s;
    b.ball(0.26, W, 0, 0.26, -0.05, 0.85, 0.95, 1.3, 0.3);
    b.ball(0.17, W, 0, 0.56, 0.2, 1, 1, 1, 0.8);
    b.octa(0.09, WHITE, 0, 0.24, -0.4);
    b.octa(0.035, 0xf08aa0, 0, 0.54, 0.37);
    for (s = -1; s <= 1; s += 2) {
      b.box(0.065, 0.36, 0.045, W, s * 0.075, 0.86, 0.13, -0.22, 0, s * -0.12);
      b.octa(0.045, DARK, s * 0.095, 1.03, 0.09);
      b.box(0.1, 0.08, 0.3, 0xcfdcea, s * 0.17, 0.04, 0);
      b.post(0.06, 0.2, 0.06, W, s * 0.07, 0, 0.24);
      b.octa(0.032, DARK, s * 0.13, 0.6, 0.27);
    }
    return b;
  });

  // ------------------------------------------------------------------ farm / village
  function bale(b, a, c) {
    var dx = c[0] - a[0], dy = c[1] - a[1], dz = c[2] - a[2], l = Math.sqrt(dx * dx + dy * dy + dz * dz);
    dx /= l; dy /= l; dz /= l;
    b.rod(a, c, 0.3, 0.3, 8, function (nx, ny, nz) {
      return Math.abs(nx * dx + ny * dy + nz * dz) > 0.9 ? 0xf6e2a0 : (ny > 0.45 ? 0xeec453 : 0xd9a93a);
    });
  }
  def('hayBales', 'חבילות חציר', 'Hay bales', function (b) {
    bale(b, [-0.52, 0.3, 0.06], [-0.1, 0.3, 0.1]);
    bale(b, [0.1, 0.3, 0.08], [0.52, 0.3, 0.0]);
    bale(b, [-0.2, 0.83, 0.06], [0.22, 0.83, 0.06]);
    return b;
  });

  def('beehives', 'כוורות', 'Beehives', function (b) {
    var C = [YELLOW, BLUE, RED, GREEN];
    b.post(1.44, 0.1, 0.3, WOOD_D, 0, 0, 0);
    for (var i = 0; i < 4; i++) {
      var x = (i - 1.5) * 0.36;
      b.post(0.28, 0.34, 0.3, C[i], x, 0.1, 0);
      b.box(0.32, 0.05, 0.36, [STONE_L, WHITE], x, 0.465, 0);
      b.box(0.14, 0.035, 0.02, DARK, x, 0.17, 0.155);
    }
    return b;
  });

  def('roadSign', 'תמרור עיקול', 'Curve chevron sign', function (b) {
    b.post(0.05, 0.62, 0.05, STEEL_L, 0, 0, -0.035);
    b.box(0.66, 0.4, 0.03, function (nx, ny, nz) { return nz < -0.9 ? HUB : YELLOW; }, 0, 0.8, 0);
    for (var k = 0; k < 3; k++) {
      var x = -0.2 + k * 0.19;
      b.box(0.2, 0.06, 0.02, DARK, x, 0.875, 0.02, 0, 0, -0.983);
      b.box(0.2, 0.06, 0.02, DARK, x, 0.725, 0.02, 0, 0, 0.983);
    }
    return b;
  });

  def('streetLamp', 'פנס רחוב', 'Street lamp', function (b) {
    b.taper(0.16, 0.16, 0.08, 0.08, 0.1, IRON, 0, 0, 0);
    b.cyl(0.032, 0.026, 0.6, 5, IRON, 0, 0.1, 0, 0, 0, 0, 0);
    b.box(0.13, 0.03, 0.13, IRON, 0, 0.71, 0);
    b.taper(0.11, 0.11, 0.21, 0.21, 0.19, 0xffe27a, 0, 0.725, 0);    // glowing lantern
    b.cyl(0.19, 0, 0.11, 4, IRON, 0, 0.915, 0, 0, Math.PI / 4, 0, 1);
    b.octa(0.03, IRON, 0, 1.04, 0);
    return b;
  });

  def('fountain', 'מזרקה', 'Village fountain', function (b) {
    var FOAM = 0xc9ecfb, i, a;
    b.add(latheTris([[0.5, 0], [0.5, 0.22]], 8), [STONE, STONE_L]);
    b.add(latheTris([[0.5, 0.22], [0.4, 0.22]], 8), STONE_L, null, BELOW);       // rim
    b.add(latheTris([[0.4, 0.13], [0.4, 0.22]], 8), 0x7b828a, null, true);       // inner wall (faces the axis)
    b.add(latheTris([[0, 0.14], [0.4, 0.14]], 8), WATER, null, BELOW);           // water
    b.cyl(0.07, 0.06, 0.4, 5, STONE_L, 0, 0.14, 0, 0, 0, 0, 0);
    b.cyl(0.05, 0.22, 0.09, 6, [STONE, STONE_L], 0, 0.52, 0, 0, 0, 0, 0);        // upper bowl
    b.add(latheTris([[0, 0.6], [0.22, 0.61]], 6), WATER, null, BELOW);
    b.octa(0.06, FOAM, 0, 0.7, 0, 1, 1.9, 1);                                    // jet
    for (i = 0; i < 4; i++) {
      a = Math.PI / 4 + i * Math.PI / 2;
      b.rod([0.21 * Math.cos(a), 0.6, 0.21 * Math.sin(a)], [0.27 * Math.cos(a), 0.14, 0.27 * Math.sin(a)], 0.02, 0.03, 3, FOAM, 0);
    }
    return b;
  });

  def('scarecrow', 'דחליל', 'Scarecrow', function (b) {
    var HAT = 0x6b4a2a, s;
    b.post(0.05, 0.9, 0.05, BARK, 0, 0, 0);
    b.box(0.92, 0.05, 0.05, BARK, 0, 0.68, 0);
    b.box(0.3, 0.34, 0.16, RED, 0, 0.6, 0);
    b.box(0.68, 0.12, 0.12, RED, 0, 0.68, 0);                        // sleeves
    b.box(0.26, 0.2, 0.14, BLUE, 0, 0.34, 0);
    b.octa(0.11, YELLOW, 0, 0.21, 0, 1.2, 0.8, 1);                   // straw
    b.ball(0.15, 0xe9d3a1, 0, 0.9, 0, 1, 1, 1, 0.3);
    b.cyl(0.26, 0.26, 0.025, 6, HAT, 0, 0.98, 0, 0, 0, 0, 3);
    b.cyl(0.14, 0, 0.22, 6, HAT, 0, 1.0, 0);
    b.octa(0.035, ORANGE, 0, 0.88, 0.16, 1, 1, 1.6);
    for (s = -1; s <= 1; s += 2) {
      b.octa(0.075, YELLOW, s * 0.43, 0.68, 0, 1.4, 1, 1);
      b.octa(0.028, DARK, s * 0.06, 0.93, 0.135);
    }
    return b;
  });

  // ------------------------------------------------------------------ bridges (1 unit long along Z)
  def('woodenBridge', 'גשר עץ', 'Wooden bridge', function (b) {
    var s, k;
    for (k = 0; k < 4; k++) b.box(0.36, 0.02, 0.25, k % 2 ? [WOOD, 0xa87a48] : [WOOD_D, WOOD_L], 0, 0.11, -0.375 + k * 0.25);
    for (s = -1; s <= 1; s += 2) {
      b.box(0.05, 0.05, 1.0, WOOD_D, s * 0.12, 0.075, 0);
      b.box(0.035, 0.035, 1.0, WOOD, s * 0.18, 0.3, 0);
      for (k = -1; k <= 1; k++) b.post(0.04, 0.31, 0.04, WOOD_D, s * 0.18, 0, k * 0.47);
    }
    return b;
  });

  def('stoneArchBridge', 'גשר אבן', 'Stone arch bridge', function (b) {
    var S = [0xa9a59c, 0xc8c4ba], SD = [0x96928a, 0xc8c4ba], r = 0.2, cy = 0.04, top = 0.3, w = 0.34, s, k;
    for (s = -1; s <= 1; s += 2) {
      for (k = 0; k < 4; k++) {
        var a0 = k * Math.PI / 4, a1 = (k + 1) * Math.PI / 4;
        var z0 = s * 0.24 + r * Math.cos(a0), z1 = s * 0.24 + r * Math.cos(a1);
        b.prismX([[z0, cy + r * Math.sin(a0)], [z1, cy + r * Math.sin(a1)], [z1, top], [z0, top]], w, k % 3 ? S : SD);
      }
      b.post(0.38, top, 0.06, SD, 0, 0, s * 0.47);                  // abutments
      b.box(0.035, 0.07, 1.0, S, s * 0.165, top + 0.035, 0);         // parapets
    }
    b.post(0.42, top, 0.08, SD, 0, 0, 0);                            // middle pier
    b.box(0.3, 0.012, 1.0, 0xdccfae, 0, top + 0.004, 0);             // road deck
    return b;
  });

  // ------------------------------------------------------------------ mountain / snow fun
  def('wayCross', 'צלב פסגה', 'Summit cross', function (b) {
    b.ball(0.3, [STONE, STONE_L], 0, 0.14, 0, 1.3, 0.75, 1.1, 0.4, 0.2);
    b.ball(0.2, [0x7b828a, 0xa3aab1], 0.26, 0.1, 0.14, 1.1, 0.8, 1.1, 1.4, 0.5);
    b.ball(0.17, [STONE, STONE_L], -0.24, 0.08, -0.12, 1.2, 0.8, 1, 2.3, 0.2);
    b.post(0.075, 0.86, 0.075, [WOOD, WOOD_L], 0, 0.2, 0);
    b.box(0.52, 0.075, 0.075, [WOOD, WOOD_L], 0, 0.8, 0);
    b.octa(0.075, YELLOW, 0, 0.8, 0.045, 1, 1, 0.4);
    b.box(0.13, 0.1, 0.07, HUB, 0, 0.44, 0.06);                      // summit book box
    return b;
  });

  function kid(b, z, jacket, hat, legW) {
    b.box(0.24, 0.26, 0.18, jacket, 0, 0.27, z);
    b.box(0.17, 0.17, 0.17, SKIN, 0, 0.485, z + 0.01);
    b.taper(0.2, 0.2, 0.08, 0.08, 0.13, hat, 0, 0.57, z + 0.01);
    b.box(legW, 0.09, 0.28, PANTS, 0, 0.185, z + 0.2);
  }
  def('sledders', 'ילדים על מזחלת', 'Kids on a sled', function (b) {
    for (var s = -1; s <= 1; s += 2) {
      b.box(0.04, 0.04, 0.9, WOOD_D, s * 0.15, 0.02, 0);
      b.rod([s * 0.15, 0.02, 0.44], [s * 0.15, 0.2, 0.6], 0.025, 0.025, 4, WOOD_D);
    }
    b.box(0.36, 0.1, 0.8, [WOOD, WOOD_L], 0, 0.09, -0.03);
    kid(b, 0.1, RED, YELLOW, 0.22);
    kid(b, -0.24, BLUE, GREEN, 0.32);
    return b;
  });

  def('snowFort', 'איגלו', 'Igloo', function (b) {
    var SH = 0xcbd9e8;
    var colf = function (nx, ny, nz, cx, cy, cz) {
      var a = Math.atan2(cz, cx); if (a < 0) a += 2 * Math.PI;
      var ring = cy < 0.14 ? 0 : cy < 0.27 ? 1 : cy < 0.37 ? 2 : 3;
      return (Math.floor(a / (Math.PI / 5)) + ring) % 2 ? SH : SNOW;
    };
    b.add(latheTris([[0.42, 0], [0.4, 0.14], [0.32, 0.27], [0.18, 0.37], [0, 0.41]], 10), colf);
    b.prism([[-0.15, 0], [0.15, 0], [0.15, 0.15], [0.07, 0.23], [-0.07, 0.23], [-0.15, 0.15]], 0.32, [SH, SNOW], 0, 0, 0.47);
    b.prism([[-0.085, 0], [0.085, 0], [0.085, 0.1], [0.04, 0.16], [-0.04, 0.16], [-0.085, 0.1]], 0.02, 0x22324a, 0, 0, 0.63);
    return b;
  });

  def('skiRack', 'מתקן מגלשיים', 'Ski rack', function (b) {
    var S = [[-0.4, RED], [-0.31, RED], [-0.16, YELLOW], [-0.07, YELLOW], [0.08, BLUE], [0.17, BLUE]], i;
    for (var s = -1; s <= 1; s += 2) {
      b.post(0.05, 0.52, 0.05, WOOD_D, s * 0.5, 0, 0);
      b.box(0.05, 0.04, 0.4, WOOD_D, s * 0.5, 0.02, 0.04);
    }
    b.box(1.0, 0.05, 0.05, WOOD, 0, 0.5, 0);
    b.box(1.0, 0.04, 0.04, WOOD, 0, 0.14, 0);
    for (i = 0; i < S.length; i++) b.box(0.07, 0.96, 0.02, S[i][1], S[i][0], 0.475, 0.115, -0.17, 0, 0);
    b.box(0.17, 0.8, 0.022, 0x9b4fd0, 0.36, 0.395, 0.1, -0.17, 0, 0);     // snowboard
    return b;
  });

  def('flagPole', 'תורן דגל', 'Flag pole', function (b) {
    var th = 0.3, c = Math.cos(th), sn = Math.sin(th), C = [RED, WHITE, RED], k;
    b.taper(0.13, 0.13, 0.07, 0.07, 0.08, [STONE, STONE_L], 0, 0, 0);
    b.cyl(0.024, 0.018, 1.46, 5, WHITE, 0, 0.08, 0, 0, 0, 0, 0);
    b.octa(0.04, YELLOW, 0, 1.57, 0);
    for (k = 0; k < 3; k++) {
      var y = 1.45 - k * 0.13;
      b.box(0.3, 0.13, 0.016, C[k], 0.02 + 0.15 * c, y, -0.15 * sn, 0, th, 0);
      b.box(0.3, 0.13, 0.016, C[k], 0.02 + 0.45 * c, y, -0.15 * sn, 0, -th, 0);
    }
    return b;
  });

  def('windmillSmall', 'משאבת רוח', 'Wind pump', function (b) {
    var sx, sz, k;
    for (sx = -1; sx <= 1; sx += 2) for (sz = -1; sz <= 1; sz += 2)
      b.rod([sx * 0.22, 0, sz * 0.22], [sx * 0.05, 0.96, sz * 0.05], 0.03, 0.025, 4, WOOD, 0);
    b.box(0.34, 0.035, 0.34, WOOD_D, 0, 0.32, 0);
    b.box(0.22, 0.035, 0.22, WOOD_D, 0, 0.66, 0);
    b.box(0.16, 0.05, 0.22, WOOD_D, 0, 0.97, 0);
    b.rod([0, 1.02, 0], [0, 1.02, 0.17], 0.045, 0.045, 5, STEEL, 2);
    for (k = 0; k < 6; k++)
      b.add(taperTris(0.05, 0.02, 0.2, 0.02, 0.05, 0.4, false, true), k % 2 ? RED : CREAM, b.mat(0, 1.02, 0.15, 0, 0, k * Math.PI / 3));
    b.rod([0, 1.02, 0], [0, 1.02, -0.36], 0.016, 0.016, 3, STEEL, 0);
    b.box(0.016, 0.22, 0.24, RED, 0, 1.02, -0.44);
    return b;
  });
})();
