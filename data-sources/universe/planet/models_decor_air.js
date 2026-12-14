/* models_decor_air.js - procedural low-poly AIR and WATER decor models for the ski planets (three.js r128, global THREE).
 *
 * Every entry:  SKI_MODELS.<name> = function (THREE) { return { geometry: THREE.BufferGeometry }; }
 *   - one merged NON-indexed geometry with 'position', 'normal' and 'color' attributes
 *   - meant for MeshLambertMaterial({ vertexColors: true, flatShading: true }) + InstancedMesh
 *   - +Y up, base on y = 0, centred on the origin in x/z, largest dimension exactly 1 unit
 *   - front / direction of travel = +Z
 *   - SKI_MODELS.<name>.meta = { he, en, kind: 'decor' }
 *
 * PARTS (animated separately by the app): helicopterRotor, helicopterTailRotor.
 *   A part is modelled in the unit space of its normalised body, with its rotation axis on the Y axis
 *   through the origin and its hub at y = 0. Where the hub sits on the body is in the BODY's meta:
 *   SKI_MODELS.helicopter.meta.hub = [x, y, z] (main rotor), .meta.hub2 = [x, y, z] (tail rotor).
 *   The part's own meta carries  part: true, body: 'helicopter', hubKey: 'hub' | 'hub2'.
 *
 * Water models (swan, ducks, boats, pier, boathouse, buoyRed, lakeIsland, waterLilies): y = 0 is the water line.
 * No imports, no textures, no addons. Same house style as models_decor.js (helpers are private copies).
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
  // convex polygon given as [z, y] points in the ZY plane, extruded along X from -d/2 to d/2
  function prismZTris(pts, d) {
    var t = prismTris(pts, d), s;
    for (var i = 0; i < t.length; i += 3) { s = t[i]; t[i] = t[i + 2]; t[i + 2] = s; }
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

  // elliptical ring of n points in the plane z = const (for lofted fuselages / hulls along Z)
  function ring(z, rx, ry, yc, n, phase) {
    var r = [], i, a;
    for (i = 0; i < n; i++) { a = (phase || 0) + i * 2 * Math.PI / n; r.push([rx * Math.cos(a), yc + ry * Math.sin(a), z]); }
    return r;
  }
  // loft through rings of equal point count
  function ringsTris(rings, capA, capB) {
    var t = [], k, i, n = rings[0].length;
    for (k = 0; k < rings.length - 1; k++) for (i = 0; i < n; i++) {
      var j = (i + 1) % n;
      quad(t, rings[k][i], rings[k + 1][i], rings[k + 1][j], rings[k][j]);
    }
    var A = rings[0], B = rings[rings.length - 1];
    if (capA) for (i = 1; i < n - 1; i++) tri(t, A[0], A[i], A[i + 1]);
    if (capB) for (i = 1; i < n - 1; i++) tri(t, B[0], B[i], B[i + 1]);
    return t;
  }

  // n-sided tube from point p to point q (radius r1 at p, r2 at q)
  function tubeTris(p, q, r1, r2, n, capA, capB) {
    var dx = q[0] - p[0], dy = q[1] - p[1], dz = q[2] - p[2], l = Math.sqrt(dx * dx + dy * dy + dz * dz);
    dx /= l; dy /= l; dz /= l;
    var ax = Math.abs(dy) < 0.9 ? [0, 1, 0] : [1, 0, 0];
    var ux = dy * ax[2] - dz * ax[1], uy = dz * ax[0] - dx * ax[2], uz = dx * ax[1] - dy * ax[0];
    l = Math.sqrt(ux * ux + uy * uy + uz * uz); ux /= l; uy /= l; uz /= l;
    var vx = dy * uz - dz * uy, vy = dz * ux - dx * uz, vz = dx * uy - dy * ux;
    var A = [], B = [], i, a, c, s;
    for (i = 0; i < n; i++) {
      a = i * 2 * Math.PI / n; c = Math.cos(a); s = Math.sin(a);
      A.push([p[0] + r1 * (ux * c + vx * s), p[1] + r1 * (uy * c + vy * s), p[2] + r1 * (uz * c + vz * s)]);
      B.push([q[0] + r2 * (ux * c + vx * s), q[1] + r2 * (uy * c + vy * s), q[2] + r2 * (uz * c + vz * s)]);
    }
    return ringsTris([A, B], capA && r1 > 0, capB && r2 > 0);
  }

  // thin plate: convex polygon of 3D points, extruded by the offset vector
  function slabTris(pts, off) {
    var t = [], n = pts.length, i, K = [];
    for (i = 0; i < n; i++) K.push([pts[i][0] + off[0], pts[i][1] + off[1], pts[i][2] + off[2]]);
    for (i = 0; i < n; i++) { var j = (i + 1) % n; quad(t, pts[i], pts[j], K[j], K[i]); }
    for (i = 1; i < n - 1; i++) { tri(t, pts[0], pts[i], pts[i + 1]); tri(t, K[0], K[i], K[i + 1]); }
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
  // polygon of [z, y] points, thickness d along X
  Builder.prototype.prismZ = function (pts, d, col, x, y, z, m) {
    return this.add(prismZTris(pts, d), col, m || this.mat(x, y, z));
  };
  // wheel with its axle along X, centred on (x, y, z)
  Builder.prototype.wheel = function (r, w, n, tyre, hub, x, y, z, bothCaps) {
    var out = x >= 0 ? 1 : -1;
    var colf = function (nx) { return Math.abs(nx) > 0.9 ? hub : tyre; };
    return this.add(frustumTris(r, r, -w / 2, w / 2, n, !!bothCaps, true, Math.PI / n), colf,
      this.mat(x, y, z, 0, 0, -out * Math.PI / 2));
  };
  Builder.prototype.lathe = function (profile, n, col, x, y, z) {
    return this.add(latheTris(profile, n), col, this.mat(x, y, z));
  };
  Builder.prototype.loft = function (rings, col, capA, capB, m) {
    return this.add(ringsTris(rings, capA, capB), col, m);
  };
  // thin rod / tube between two points; caps: 0 none (default), 1 start, 2 end, 3 both
  Builder.prototype.tube = function (p, q, r, col, n, r2, caps) {
    return this.add(tubeTris(p, q, r, r2 == null ? r : r2, n || 3, !!(caps & 1), !!(caps & 2)), col);
  };
  Builder.prototype.slab = function (pts, off, col, m) {
    return this.add(slabTris(pts, off), col, m);
  };

  // normalisation of this model: scale + offsets (base on y = 0, centred in x/z, largest dimension 1)
  Builder.prototype.norm = function () {
    var p = this.p, i, mn = [Infinity, Infinity, Infinity], mx = [-Infinity, -Infinity, -Infinity];
    for (i = 0; i < p.length; i += 3) for (var k = 0; k < 3; k++) {
      if (p[i + k] < mn[k]) mn[k] = p[i + k];
      if (p[i + k] > mx[k]) mx[k] = p[i + k];
    }
    return { s: 1 / Math.max(mx[0] - mn[0], mx[1] - mn[1], mx[2] - mn[2]), ox: (mn[0] + mx[0]) / 2, oy: mn[1], oz: (mn[2] + mx[2]) / 2 };
  };
  // build the BufferGeometry. Default: normalised. PART: pass the BODY's norm and the raw hub point -
  // the part keeps the body's scale and is moved so that the hub is the origin.
  Builder.prototype.done = function (norm, pivot) {
    var T = this.T, p = this.p, i, nm = norm || this.norm();
    var s = nm.s, ox = pivot ? pivot[0] : nm.ox, oy = pivot ? pivot[1] : nm.oy, oz = pivot ? pivot[2] : nm.oz;
    var pos = new Float32Array(p.length);
    for (i = 0; i < p.length; i += 3) {
      pos[i] = (p[i] - ox) * s; pos[i + 1] = (p[i + 1] - oy) * s; pos[i + 2] = (p[i + 2] - oz) * s;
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
    return f;
  }
  function r4(v) { return Math.round(v * 10000) / 10000; }
  // raw point on a body -> point on the normalised body
  function hubOf(T, bodyFn, raw) {
    var nm = bodyFn(new Builder(T)).norm();
    return [r4((raw[0] - nm.ox) * nm.s), r4((raw[1] - nm.oy) * nm.s), r4((raw[2] - nm.oz) * nm.s)];
  }
  // PART: same unit space as the body, hub at the origin, rotation axis = Y
  function defPart(name, he, en, fn, bodyName, bodyFn, hubRaw, hubKey) {
    var f = function (THREE) {
      return fn(new Builder(THREE)).done(bodyFn(new Builder(THREE)).norm(), hubRaw);
    };
    f.meta = { he: he, en: en, kind: 'decor', part: true, body: bodyName, hubKey: hubKey };
    SKI[name] = f;
    return f;
  }

  // ------------------------------------------------------------------ palette (same as models_decor.js)
  var WHITE = 0xffffff, CREAM = 0xf3ead6;
  var DARK = 0x23272e, GLASS = 0x26384d;
  var BARK = 0x7a4e2b, WOOD = 0x8f5c32, WOOD_D = 0x6b4323, WOOD_L = 0xb8854f;
  var RED = 0xd9382c, YELLOW = 0xffc93c, BLUE = 0x2d6cc0, ORANGE = 0xf08a2c, PINK = 0xe8457a, GREEN = 0x3fae49, PURPLE = 0x8e4fc6;
  var STONE = 0x8d949b, STONE_L = 0xb4bac0, STEEL = 0x9aa1a8;
  var SKIN = 0xf2c9a0, NAVY = 0x25324c;

  // ================================================================== AIR

  // ------------------------------------------------------------------ helicopter (+ rotor parts)
  var HELI_HUB = [0, 0.8, -0.05], HELI_HUB2 = [0, 0.8, -1.12];

  function heliBody(b) {
    // fuselage: red, glass nose and side windows, white lower flanks (the stripe)
    b.loft([ring(0.5, 0.08, 0.08, 0.31, 6), ring(0.36, 0.2, 0.2, 0.37, 6), ring(0.08, 0.27, 0.28, 0.4, 6),
      ring(-0.2, 0.25, 0.26, 0.42, 6), ring(-0.44, 0.1, 0.1, 0.5, 6)],
      function (nx, ny, nz, x, y, z) {
        if (z > 0.49 || z < -0.43) return RED;                               // end caps
        if (z > 0.36) return y > 0.3 ? GLASS : RED;                          // windscreen
        if (z > 0.08 && ny > 0.2 && ny < 0.9) return GLASS;                  // side windows
        if (ny < -0.2 && ny > -0.9) return WHITE;                            // white stripe along the flanks
        return RED;
      }, true, true);
    b.loft([ring(-0.38, 0.085, 0.085, 0.5, 4, Math.PI / 4), ring(-1.12, 0.045, 0.045, 0.56, 4, Math.PI / 4)], RED, false, true);   // tail boom
    b.box(0.1, 0.1, 0.16, WHITE, 0, 0.535, -0.72);                           // white band on the boom
    b.prismZ([[-0.9, 0.5], [-1.1, 0.5], [-1.2, 0.8], [-1.04, 0.8]], 0.045, RED);       // tail fin
    b.box(0.34, 0.025, 0.12, WHITE, 0, 0.58, -1.0);                          // stabiliser
    b.cyl(0.06, 0.045, 0.16, 5, 0x4a4f57, 0, 0.64, -0.05, 0, 0, 0, 0);       // rotor mast
    for (var s = -1; s <= 1; s += 2) {                                       // skids
      b.box(0.045, 0.035, 0.86, DARK, s * 0.23, 0.0175, 0.04);
      b.tube([s * 0.14, 0.2, 0.22], [s * 0.23, 0.03, 0.24], 0.018, DARK);
      b.tube([s * 0.14, 0.2, -0.16], [s * 0.23, 0.03, -0.18], 0.018, DARK);
    }
    return b;
  }

  // blades in the horizontal plane around the Y axis, bottom of the hub at y = y0
  function rotor(b, x0, y0, z0, blades, R, chord, thick, hubR, hubH, tipFrom) {
    var T = b.T, sec = [[-chord / 2, 0], [chord / 2, 0], [0, thick]];
    b.cyl(hubR, hubR * 0.8, hubH, 6, 0x3b3f47, x0, y0, z0);
    for (var i = 0; i < blades; i++) {
      var rot = new T.Matrix4().makeRotationY(i * 2 * Math.PI / blades + 0.3);
      var mIn = new T.Matrix4().makeTranslation(x0, y0 + hubH * 0.35, z0).multiply(rot).multiply(b.mat(0, 0, (hubR * 0.6 + R * tipFrom) / 2));
      var mTip = new T.Matrix4().makeTranslation(x0, y0 + hubH * 0.35, z0).multiply(rot).multiply(b.mat(0, 0, R * (1 + tipFrom) / 2));
      b.add(prismTris(sec, R * tipFrom - hubR * 0.6), 0x3b3f47, mIn);
      b.add(prismTris(sec, R * (1 - tipFrom)), YELLOW, mTip);
    }
    return b;
  }

  var heli = def('helicopter', 'מסוק חילוץ', 'Rescue helicopter', heliBody);
  function heliMeta(T) {
    heli.meta.hub = hubOf(T, heliBody, HELI_HUB);
    heli.meta.hub2 = hubOf(T, heliBody, HELI_HUB2);
  }
  if (window.THREE) heliMeta(window.THREE);                                  // meta.hub / meta.hub2 are ready at load time
  SKI.helicopter = (function (inner) {
    var f = function (THREE) { heliMeta(THREE); return inner(THREE); };
    f.meta = inner.meta;
    return f;
  })(heli);

  // main rotor: 4 blades, 0.9 body-units across (the body is 1.7 raw units long)
  defPart('helicopterRotor', 'רוטור ראשי של מסוק', 'Helicopter main rotor', function (b) {
    return rotor(b, HELI_HUB[0], HELI_HUB[1], HELI_HUB[2], 4, 0.765, 0.1, 0.03, 0.07, 0.05, 0.78);
  }, 'helicopter', heliBody, HELI_HUB, 'hub');
  // tail rotor: small horizontal disc of 3 short blades on top of the fin
  defPart('helicopterTailRotor', 'רוטור זנב של מסוק', 'Helicopter tail rotor', function (b) {
    return rotor(b, HELI_HUB2[0], HELI_HUB2[1], HELI_HUB2[2], 3, 0.17, 0.06, 0.02, 0.035, 0.035, 0.7);
  }, 'helicopter', heliBody, HELI_HUB2, 'hub2');

  // ------------------------------------------------------------------ paraglider (y = 0 is the pilot's feet)
  def('paraglider', 'מצנח רחיפה', 'Paraglider', function (b) {
    var R = 0.85, YC = 0.5, TH = 0.07, A = 55 * Math.PI / 180, N = 6, COL = [BLUE, YELLOW, RED, RED, YELLOW, BLUE];
    function sec(a) {                                   // wing cross-section at arc angle a
      var ch = 0.46 - 0.2 * Math.pow(Math.abs(a) / A, 2), sx = Math.sin(a), cy = Math.cos(a);
      return [[R * sx, YC + R * cy, ch / 2 + 0.03], [R * sx, YC + R * cy, -ch / 2], [(R - TH) * sx, YC + (R - TH) * cy, -ch / 2], [(R - TH) * sx, YC + (R - TH) * cy, ch / 2 + 0.03]];
    }
    for (var i = 0; i < N; i++) {
      var a0 = -A + i * 2 * A / N, a1 = a0 + 2 * A / N;
      b.loft([sec(a0), sec(a1)], COL[i], i === 0, i === N - 1);
    }
    var L = [-0.82, -0.33, 0.33, 0.82];                 // lines
    for (i = 0; i < 4; i++) {
      b.tube([(R - TH) * Math.sin(L[i]), YC + (R - TH) * Math.cos(L[i]), 0.02], [L[i] < 0 ? -0.08 : 0.08, 0.5, 0], 0.011, DARK);
    }
    b.box(0.2, 0.12, 0.22, DARK, 0, 0.27, -0.03);                            // harness
    b.box(0.17, 0.24, 0.12, PINK, 0, 0.41, -0.02, -0.15);                    // pilot
    b.box(0.12, 0.12, 0.13, WHITE, 0, 0.6, -0.03);                           // helmet
    b.post(0.065, 0.28, 0.07, NAVY, 0.06, 0, 0.13, -0.5);                    // legs
    b.post(0.065, 0.28, 0.07, NAVY, -0.06, 0, 0.13, -0.5);
    return b;
  });

  // ------------------------------------------------------------------ hang glider
  def('hangGlider', 'גלשון', 'Hang glider', function (b) {
    var off = [0, -0.028, 0], nose = [0, 0.46, 0.44], tail = [0, 0.46, -0.2];
    for (var s = -1; s <= 1; s += 2) {
      var mid = [s * 0.37, 0.435, -0.3], tip = [s * 0.74, 0.41, -0.4];
      b.slab([nose, tail, mid], off, YELLOW);
      b.slab([nose, mid, tip], off, RED);
      b.tube([s * 0.21, 0.06, 0.12], [0, 0.44, 0.08], 0.013, STEEL);           // A-frame
      b.tube([s * 0.05, 0.2, 0.1], [s * 0.15, 0.07, 0.12], 0.02, BLUE);      // arms
    }
    b.tube(nose, [0, 0.47, -0.32], 0.016, DARK, 3, 0.016, 2);                // keel
    b.tube([-0.22, 0.06, 0.12], [0.22, 0.06, 0.12], 0.013, STEEL);           // control bar
    b.tube([0, 0.44, -0.03], [0, 0.26, -0.05], 0.01, DARK);                  // hang strap
    b.box(0.14, 0.11, 0.46, BLUE, 0, 0.2, -0.12);                            // pilot in a prone harness
    b.box(0.11, 0.11, 0.12, WHITE, 0, 0.22, 0.17);                           // helmet
    return b;
  });

  // ------------------------------------------------------------------ eagle (soaring)
  def('eagle', 'עיט', 'Eagle', function (b) {
    var BR = [0x5a3a20, 0x7a5230], BR_D = [0x3f2816, 0x5a3a20], TIP = 0x2c1c12, off = [0, -0.025, 0];
    b.ball(0.1, BR, 0, 0.1, 0, 1, 0.8, 3, 0);                                // body
    b.box(0.11, 0.1, 0.14, WHITE, 0, 0.125, 0.31);                           // white head
    b.tube([0, 0.125, 0.37], [0, 0.085, 0.48], 0.035, YELLOW, 4, 0);         // beak
    b.slab([[-0.05, 0.11, -0.22], [0.05, 0.11, -0.22], [0.15, 0.11, -0.5], [-0.15, 0.11, -0.5]], off, WHITE);   // tail fan
    for (var s = -1; s <= 1; s += 2) {
      b.slab([[s * 0.05, 0.13, 0.16], [s * 0.05, 0.13, -0.13], [s * 0.42, 0.17, -0.17], [s * 0.42, 0.17, 0.2]], off, BR);
      b.slab([[s * 0.42, 0.17, 0.2], [s * 0.42, 0.17, -0.17], [s * 0.74, 0.2, -0.18], [s * 0.74, 0.2, 0.12]], off, BR_D);
      var F = [[0.12, 0.03, 0.95], [0.02, -0.07, 0.98], [-0.08, -0.18, 0.93]];   // "finger" feathers
      for (var i = 0; i < 3; i++) {
        b.slab([[s * 0.74, 0.2, F[i][0]], [s * 0.74, 0.2, F[i][1]], [s * F[i][2], 0.22, (F[i][0] + F[i][1]) / 2 - 0.05]], off, TIP);
      }
    }
    return b;
  });

  // ------------------------------------------------------------------ flock of birds (flat V formation)
  def('birdFlock', 'להקת ציפורים', 'Flock of birds', function (b) {
    var P = [[0, 0.42], [-0.15, 0.27], [0.15, 0.27], [-0.3, 0.12], [0.3, 0.12], [-0.45, -0.03], [0.45, -0.03]];
    var off = [0, -0.014, 0], w = 0.095;
    for (var i = 0; i < P.length; i++) {
      var x = P[i][0], z = P[i][1], col = [0x23272e, 0x3d4450];
      for (var s = -1; s <= 1; s += 2) {
        b.slab([[x, 0.02, z + 0.055], [x, 0.02, z - 0.012], [x + s * w, 0.034, z - 0.05]], off, col);
      }
    }
    return b;
  });

  // ------------------------------------------------------------------ small high-wing propeller plane
  def('smallPlane', 'מטוס קל', 'Light aircraft', function (b) {
    b.loft([ring(0.46, 0.07, 0.07, 0.22, 6), ring(0.3, 0.12, 0.13, 0.23, 6), ring(0, 0.12, 0.14, 0.24, 6), ring(-0.5, 0.03, 0.045, 0.3, 6)],
      function (nx, ny, nz, x, y, z) {
        if (z > 0.3) return ny > 0.2 ? GLASS : WHITE;                        // windscreen
        if (z > 0 && ny > 0.2 && ny < 0.9) return GLASS;                     // cabin windows
        if (ny < -0.2 && ny > -0.9) return RED;                              // red stripe
        return WHITE;
      }, true, false);
    b.box(1.02, 0.04, 0.25, WHITE, 0, 0.385, 0.13);                          // high wing
    b.box(0.16, 0.046, 0.256, RED, 0.59, 0.385, 0.13);
    b.box(0.16, 0.046, 0.256, RED, -0.59, 0.385, 0.13);
    b.box(0.42, 0.022, 0.13, WHITE, 0, 0.31, -0.43);                         // tail plane
    b.prismZ([[-0.5, 0.3], [-0.32, 0.3], [-0.44, 0.52], [-0.53, 0.52]], 0.028, RED);   // fin
    b.tube([0, 0.22, 0.46], [0, 0.22, 0.54], 0.05, RED, 5, 0);               // spinner
    b.box(0.38, 0.04, 0.012, DARK, 0, 0.22, 0.5, 0, 0, 0.6);                 // propeller
    for (var s = -1; s <= 1; s += 2) {
      b.tube([s * 0.43, 0.37, 0.13], [s * 0.1, 0.17, 0.12], 0.012, STEEL);   // wing strut
      b.tube([s * 0.08, 0.14, 0.2], [s * 0.18, 0.06, 0.2], 0.014, STEEL);    // gear leg
      b.octa(0.06, DARK, s * 0.18, 0.06, 0.2, 0.5, 1, 1);                    // wheel
    }
    return b;
  });

  // ------------------------------------------------------------------ zeppelin (y = 0 is the bottom of the gondola)
  def('zeppelin', 'ספינת אוויר', 'Zeppelin', function (b) {
    var YC = 0.42, STR = [BLUE, RED, YELLOW, RED, YELLOW, BLUE], Z = [-0.42, -0.22, 0, 0.22, 0.42];
    b.add(latheTris([[0, -0.5], [0.15, -0.42], [0.22, -0.22], [0.24, 0], [0.22, 0.22], [0.14, 0.42], [0, 0.5]], 8),
      function (nx, ny, nz, x, y, z) {
        var k = 0; while (k < 5 && z > Z[k]) k++;
        return STR[k];
      }, b.mat(0, YC, 0, Math.PI / 2, 0, 0));
    var fin = prismZTris([[-0.28, 0.14], [-0.54, 0.1], [-0.54, 0.36]], 0.03);
    for (var i = 0; i < 4; i++) b.add(fin, BLUE, b.mat(0, YC, 0, 0, 0, i * Math.PI / 2));
    b.taper(0.1, 0.3, 0.15, 0.38, 0.13, [WHITE, WHITE], 0, 0, 0.04, 0, 0, 0, true);   // gondola
    b.box(0.152, 0.045, 0.34, GLASS, 0, 0.085, 0.04);
    b.box(0.09, 0.08, 0.22, RED, 0, 0.16, 0.04);
    return b;
  });

  // ------------------------------------------------------------------ hot-air balloon 2: diagonal rainbow panels
  def('hotAirBalloon2', 'כדור פורח קשת', 'Rainbow hot-air balloon', function (b) {
    var N = 10, RB = [RED, ORANGE, YELLOW, GREEN, BLUE];
    var PR = [[0.14, 0.5], [0.36, 0.8], [0.56, 1.18], [0.57, 1.5], [0.38, 1.82], [0, 1.96]];
    b.cyl(0.11, 0.135, 0.17, 6, [WOOD, WOOD_D], 0, 0, 0, 0, 0, 0, 3);       // round basket
    for (var i = 0; i < 4; i++) {
      var a = Math.PI / 4 + i * Math.PI / 2;
      b.tube([0.12 * Math.cos(a), 0.17, 0.12 * Math.sin(a)], [0.14 * Math.cos(a), 0.5, 0.14 * Math.sin(a)], 0.011, DARK);
    }
    b.octa(0.06, ORANGE, 0, 0.4, 0, 0.8, 1.6, 0.8);                          // burner flame
    b.lathe(PR, N, function (nx, ny, nz, x, y, z) {
      var k = 0; while (k < PR.length - 2 && y > PR[k + 1][1]) k++;
      var a = Math.atan2(z, x); if (a < 0) a += 2 * Math.PI;
      var sct = Math.min(N - 1, Math.floor(a / (2 * Math.PI / N)));
      if (k === 0) return PURPLE;                                            // skirt
      return RB[(sct + k) % RB.length];                                      // panels shift one step per ring: a spiral
    }, 0, 0, 0);
    return b;
  });

  // ------------------------------------------------------------------ kite (y = 0 is the end of the tail)
  def('kite', 'עפיפון', 'Kite', function (b) {
    var T = b.T, m = b.mat(0, 0.78, 0, 0.95, 0, 0), off = [0, 0, -0.025];
    var C = [0, 0.08, 0], TP = [0, 0.46, 0], R = [0.31, 0.08, 0], L = [-0.31, 0.08, 0], B = [0, -0.5, 0];
    b.slab([C, TP, R], off, RED, m); b.slab([C, R, B], off, YELLOW, m);
    b.slab([C, B, L], off, RED, m); b.slab([C, L, TP], off, YELLOW, m);
    var v = new T.Vector3(0, -0.5, 0).applyMatrix4(m), P = [[v.x, v.y, v.z], [0.07, 0.3, v.z - 0.1], [-0.06, 0.16, v.z - 0.17], [0.04, 0.02, v.z - 0.27]];
    for (var i = 0; i < 3; i++) {
      b.tube(P[i], P[i + 1], 0.01, DARK);
      b.octa(0.07, BLUE, P[i + 1][0], P[i + 1][1], P[i + 1][2], 1.1, 0.5, 0.35, 0.5);   // bows
    }
    return b;
  });

  // ================================================================== WATER (y = 0 is the water line)

  // ------------------------------------------------------------------ swan
  def('swan', 'ברבור', 'Swan', function (b) {
    var W = [0xe3ebf2, WHITE], k = 0.866;
    b.loft([ring(-0.42, 0.03, 0.03, 0.2, 6), ring(-0.22, 0.17, 0.14, 0.14 * k, 6), ring(0.08, 0.19, 0.14, 0.14 * k, 6), ring(0.3, 0.1, 0.1, 0.1 * k, 6)],
      W, true, true);
    b.ball(0.13, W, 0.13, 0.2, -0.1, 0.55, 0.95, 1.9, 0, -0.2);              // folded wings
    b.ball(0.13, W, -0.13, 0.2, -0.1, 0.55, 0.95, 1.9, 0, -0.2);
    b.tube([0, 0.1, 0.25], [0, 0.4, 0.4], 0.055, WHITE, 4, 0.045);           // S-shaped neck
    b.tube([0, 0.4, 0.4], [0, 0.64, 0.33], 0.045, WHITE, 4, 0.042);
    b.tube([0, 0.64, 0.33], [0, 0.63, 0.5], 0.05, WHITE, 4, 0.035, 3);       // head
    b.tube([0, 0.63, 0.5], [0, 0.59, 0.62], 0.032, ORANGE, 4, 0);            // beak
    b.box(0.05, 0.04, 0.04, DARK, 0, 0.655, 0.5);                            // knob
    return b;
  });

  // ------------------------------------------------------------------ mother duck with 3 ducklings
  def('ducks', 'ברווזה וברווזונים', 'Duck with ducklings', function (b) {
    function duck(x, z, s, body, head, big) {
      b.taper(0.16 * s, 0.3 * s, 0.23 * s, 0.4 * s, 0.13 * s, body, x, 0, z);
      b.box(0.13 * s, 0.22 * s, 0.14 * s, head, x, 0.21 * s, z + 0.14 * s);
      if (big) {
        b.prismZ([[-0.2, 0.13], [-0.08, 0.13], [-0.27, 0.23]], 0.12, body[0], x, 0, z);        // tail
        b.box(0.24, 0.04, 0.16, BLUE, x, 0.12, z - 0.04);                                      // wing patch
        b.box(0.09, 0.035, 0.1, ORANGE, x, 0.22, z + 0.25);                                    // bill
      } else {
        b.tube([x, 0.23 * s, z + 0.2 * s], [x, 0.21 * s, z + 0.32 * s], 0.045 * s, ORANGE, 3, 0, 1);
      }
    }
    duck(0, 0.32, 1, [0x8a5a2b, 0xa9743a], 0x6b4323, true);
    duck(0.03, -0.03, 0.6, [0xf2c21a, 0xffdd4a], 0xffdd4a, false);
    duck(-0.03, -0.27, 0.6, [0xf2c21a, 0xffdd4a], 0xffdd4a, false);
    duck(0.03, -0.51, 0.6, [0xf2c21a, 0xffdd4a], 0xffdd4a, false);
    return b;
  });

  // ------------------------------------------------------------------ rowing boat
  def('rowBoat', 'סירת משוטים', 'Rowing boat', function (b) {
    var hull = [[-0.16, -0.5], [0.16, -0.5], [0.24, -0.05], [0, 0.55], [-0.24, -0.05]];
    var inner = [[-0.12, -0.45], [0.12, -0.45], [0.19, -0.05], [0, 0.43], [-0.19, -0.05]];
    b.prism(hull, 0.16, [WOOD, WOOD_L], 0, 0.08, 0, Math.PI / 2);
    b.prism(inner, 0.02, WOOD_D, 0, 0.165, 0, Math.PI / 2);                  // dark inside
    b.box(0.4, 0.03, 0.09, WOOD_L, 0, 0.185, -0.14);                         // thwart
    b.box(0.17, 0.24, 0.11, RED, 0, 0.32, -0.14);                            // rower
    b.box(0.11, 0.11, 0.11, SKIN, 0, 0.495, -0.14);
    b.cyl(0.11, 0.07, 0.05, 6, YELLOW, 0, 0.55, -0.14);                      // straw hat
    for (var s = -1; s <= 1; s += 2) {
      b.tube([s * 0.09, 0.4, -0.14], [s * 0.13, 0.27, 0.02], 0.025, RED);    // arms
      b.tube([s * 0.11, 0.28, 0.02], [s * 0.5, 0.07, 0.08], 0.014, WOOD_L);  // oars
      b.box(0.14, 0.02, 0.07, WOOD_L, s * 0.53, 0.055, 0.085, 0, 0, -s * 0.5);
    }
    return b;
  });

  // ------------------------------------------------------------------ yacht with two white sails
  def('sailboat2', 'יאכטה', 'Yacht', function (b) {
    var hull = [[-0.1, -0.5], [0.1, -0.5], [0.17, -0.1], [0, 0.55], [-0.17, -0.1]];
    var deck = [[-0.08, -0.47], [0.08, -0.47], [0.14, -0.1], [0, 0.46], [-0.14, -0.1]];
    var keel = [[-0.105, -0.505], [0.105, -0.505], [0.177, -0.1], [0, 0.565], [-0.177, -0.1]];
    b.prism(keel, 0.045, RED, 0, 0.0225, 0, Math.PI / 2);                    // red water line
    b.prism(hull, 0.13, BLUE, 0, 0.105, 0, Math.PI / 2);
    b.prism(deck, 0.02, CREAM, 0, 0.18, 0, Math.PI / 2);
    b.box(0.15, 0.07, 0.24, WHITE, 0, 0.22, -0.2);                           // cabin
    b.box(0.155, 0.03, 0.2, GLASS, 0, 0.225, -0.2);
    b.tube([0, 0.18, 0.06], [0, 1.2, 0.06], 0.016, WOOD_D, 3, 0.012, 2);     // mast
    var yaw = 0.38, sx = Math.sin(yaw), cz = Math.cos(yaw);
    b.slab([[0, 0.3, 0.04], [0, 1.14, 0.04], [0.47 * sx, 0.3, 0.04 - 0.47 * cz]], [0.035 * cz, 0, 0.035 * sx], WHITE);   // main sail
    b.slab([[0, 1.05, 0.085], [0, 0.22, 0.52], [0.36 * sx, 0.26, 0.5 - 0.36 * cz]], [0.035 * cz, 0, 0.035 * sx], WHITE);  // jib
    b.slab([[0, 1.2, 0.06], [0, 1.12, 0.06], [0.05, 1.16, -0.08]], [0.015, 0, 0], RED);   // pennant
    return b;
  });

  // ------------------------------------------------------------------ pedal boat
  def('pedalo', 'סירת פדלים', 'Pedal boat', function (b) {
    var pont = [[-0.46, 0], [0.34, 0], [0.5, 0.11], [0.5, 0.15], [-0.46, 0.15]];
    b.prismZ(pont, 0.17, YELLOW, 0.2, 0, 0); b.prismZ(pont, 0.17, YELLOW, -0.2, 0, 0);
    b.box(0.5, 0.035, 0.72, 0xffe38a, 0, 0.16, -0.06);                       // deck
    b.box(0.46, 0.05, 0.2, WHITE, 0, 0.2, -0.1);                             // bench
    b.box(0.19, 0.22, 0.05, BLUE, 0.125, 0.3, -0.22, -0.2);                  // seat backs
    b.box(0.19, 0.22, 0.05, RED, -0.125, 0.3, -0.22, -0.2);
    b.wheel(0.13, 0.2, 6, RED, WHITE, 0, 0.19, -0.42, true);                 // paddle wheel housing
    b.box(0.3, 0.06, 0.1, YELLOW, 0, 0.2, 0.26);                             // pedal console
    return b;
  });

  // ------------------------------------------------------------------ pier (1 unit along Z)
  def('pier', 'מזח', 'Pier', function (b) {
    var i, N = 8;
    for (i = 0; i < N; i++) {
      b.post(0.3, 0.03, 1 / N, i % 2 ? [0x9c6c3c, 0xa67443] : [0x9c6c3c, 0xc4925a], 0, 0.1, -0.5 + (i + 0.5) / N);
    }
    for (i = 0; i < 3; i++) {
      var z = -0.43 + i * 0.43;
      b.cyl(0.03, 0.03, 0.2, 4, [WOOD_D, 0x8a5a2f], 0.165, 0, z, 0, Math.PI / 4, 0);
      b.cyl(0.03, 0.03, 0.2, 4, [WOOD_D, 0x8a5a2f], -0.165, 0, z, 0, Math.PI / 4, 0);
    }
    return b;
  });

  // ------------------------------------------------------------------ boathouse on stilts
  def('boathouse', 'בית סירות', 'Boathouse', function (b) {
    var i, s, RF = [0xb82e24, RED];
    for (i = 0; i < 3; i++) for (s = -1; s <= 1; s += 2) {
      b.cyl(0.03, 0.03, 0.15, 4, WOOD_D, s * 0.27, 0, -0.38 + i * 0.4, 0, Math.PI / 4, 0, 0);
    }
    b.box(0.68, 0.035, 1.04, [0x9c6c3c, 0xc4925a], 0, 0.165, 0.04);         // platform / dock
    b.prism([[-0.28, 0.18], [0.28, 0.18], [0.28, 0.46], [0, 0.69], [-0.28, 0.46]], 0.72, 0x9a6a3c, 0, 0, -0.08);
    for (s = -1; s <= 1; s += 2) {
      b.slab([[0, 0.71, 0.33], [0, 0.71, -0.49], [s * 0.37, 0.405, -0.49], [s * 0.37, 0.405, 0.33]], [0, 0.045, 0], RF);   // roof
      b.box(0.02, 0.11, 0.16, GLASS, s * 0.285, 0.33, -0.1);                 // side windows
    }
    b.box(0.36, 0.22, 0.02, 0x2e2118, 0, 0.29, 0.285);                       // boat door
    b.box(0.1, 0.1, 0.02, CREAM, 0, 0.55, 0.285);                            // gable hatch
    return b;
  });

  // ------------------------------------------------------------------ fisherman on a stool
  def('fisherman', 'דייג', 'Fisherman', function (b) {
    b.taper(0.13, 0.13, 0.19, 0.19, 0.17, WOOD, 0, 0, -0.05);                // stool
    b.box(0.21, 0.08, 0.24, NAVY, 0, 0.21, 0.04);                            // thighs
    b.box(0.21, 0.2, 0.08, NAVY, 0, 0.1, 0.15);                              // shins
    b.box(0.21, 0.05, 0.13, DARK, 0, 0.025, 0.19);                           // boots
    b.box(0.23, 0.28, 0.14, BLUE, 0, 0.38, -0.03, 0.15);                     // jacket
    b.box(0.13, 0.13, 0.13, SKIN, 0, 0.585, 0.02);                           // head
    b.cyl(0.15, 0.07, 0.1, 6, YELLOW, 0, 0.63, 0.02);                        // rain hat
    b.tube([0.12, 0.46, 0], [0.03, 0.33, 0.2], 0.03, BLUE);                  // arms
    b.tube([-0.12, 0.46, 0], [-0.03, 0.33, 0.2], 0.03, BLUE);
    b.tube([0, 0.3, 0.14], [0, 0.9, 0.9], 0.016, WOOD_D, 3, 0.008);          // rod
    b.tube([0, 0.9, 0.9], [0, 0.03, 0.98], 0.006, WHITE);                    // line
    b.octa(0.04, RED, 0, 0.035, 0.98);                                       // float
    b.cyl(0.06, 0.08, 0.11, 5, [STEEL, 0x5aa0d8], 0.23, 0, 0.08);            // bucket
    return b;
  });

  // ------------------------------------------------------------------ red channel buoy
  def('buoyRed', 'מצוף אדום', 'Red buoy', function (b) {
    b.lathe([[0.27, 0], [0.34, 0.07], [0.34, 0.17], [0.17, 0.27], [0.145, 0.42], [0.125, 0.54], [0.105, 0.68], [0, 0.68]], 7,
      function (nx, ny, nz, x, y, z) {
        if (y > 0.42 && y < 0.54) return WHITE;
        if (y > 0.17 && y < 0.27) return 0xb82e24;
        return RED;
      }, 0, 0, 0);
    b.cyl(0.05, 0.05, 0.08, 5, DARK, 0, 0.68, 0, 0, 0, 0, 0);                // lantern
    b.octa(0.075, YELLOW, 0, 0.82, 0);
    return b;
  });

  // ------------------------------------------------------------------ tiny islet with a tree and a rock
  def('lakeIsland', 'אי קטן באגם', 'Lake islet', function (b) {
    b.add(latheTris([[0.5, 0], [0.46, 0.05], [0.38, 0.11], [0.2, 0.17], [0, 0.19]], 8),
      function (nx, ny, nz, x, y, z) { return y < 0.05 ? 0xe6d3a0 : (y < 0.11 ? 0x5aa845 : 0x7cc653); },
      b.mat(0, 0, 0, 0, 0.3, 0, 1, 1, 0.82));
    b.cyl(0.045, 0.032, 0.36, 5, BARK, -0.1, 0.15, -0.02, 0, 0, 0, 0);       // tree
    b.ball(0.22, [0x3f9a3c, 0x6cc04a], -0.1, 0.62, -0.02, 1, 0.95, 1, 0.3);
    b.ball(0.14, [0x358a35, 0x5cb244], 0.05, 0.47, 0.07, 1, 0.9, 1, 1.1);
    b.ball(0.11, [STONE, STONE_L], 0.24, 0.15, 0.1, 1.2, 0.8, 1, 0.5, 0.3);  // rock
    var RD = [[0.3, -0.2], [0.36, -0.13]];                                   // reeds
    for (var i = 0; i < 2; i++) {
      b.tube([RD[i][0], 0.04, RD[i][1]], [RD[i][0] + 0.02, 0.26 + i * 0.05, RD[i][1]], 0.009, 0x4f8a2f);
      b.tube([RD[i][0] + 0.02, 0.26 + i * 0.05, RD[i][1]], [RD[i][0] + 0.025, 0.35 + i * 0.05, RD[i][1]], 0.02, WOOD_D);
    }
    return b;
  });

  // ------------------------------------------------------------------ water lilies (flat)
  def('waterLilies', 'חבצלות מים', 'Water lilies', function (b) {
    // [x, z, radius, notch direction, colour, flower?]
    var PADS = [[0, 0, 0.2, 0.4, 0x3f9a3c, 1], [0.3, 0.12, 0.17, 2.2, 0x4fae45, 0], [-0.29, 0.14, 0.16, 5.0, 0x358a35, 1],
      [0.12, -0.3, 0.17, 1.0, 0x4fae45, 1], [-0.2, -0.24, 0.15, 3.4, 0x3f9a3c, 0], [0.02, 0.34, 0.13, 4.2, 0x5cb84c, 0]];
    for (var i = 0; i < PADS.length; i++) {
      var P = PADS[i], x = P[0], z = P[1], r = P[2], t = [], rim = [], low = [], k, a, H = 0.022;
      for (k = 0; k < 6; k++) {                          // round leaf with a wedge cut out
        a = P[3] + 0.45 + k * (2 * Math.PI - 0.9) / 5;
        rim.push([x + r * Math.cos(a), H, z + r * Math.sin(a)]);
        low.push([x + r * 0.86 * Math.cos(a), 0, z + r * 0.86 * Math.sin(a)]);
      }
      for (k = 0; k < 5; k++) { tri(t, [x, H, z], rim[k], rim[k + 1]); quad(t, rim[k], rim[k + 1], low[k + 1], low[k]); }
      b.add(t, function (nx, ny) { return Math.abs(ny) > 0.6 ? P[4] : 0x2a7d38; }, null);
      if (P[5]) {
        var fx = x + r * 0.25 * Math.cos(P[3] + Math.PI), fz = z + r * 0.25 * Math.sin(P[3] + Math.PI);
        b.cyl(0.035, 0.115, 0.07, 5, 0xffa3cc, fx, H, fz, 0, i, 0, 0);       // outer petals
        b.cyl(0.02, 0.07, 0.11, 4, [PINK, YELLOW], fx, H, fz, 0, i + 0.6, 0, 2);   // inner petals, yellow heart
      }
    }
    return b;
  });
})();
