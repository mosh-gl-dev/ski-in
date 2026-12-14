/* models_landmarks_world.js
 * Procedural low-poly landmark models for the ski "tiny planets" (groups outside Europe).
 * three.js r128, global THREE. No imports, no textures, no addons.
 *
 * Every entry:  SKI_MODELS.<name> = function (THREE) -> THREE.Group
 *   +Y up, base on y = 0, centred in x/z, largest dimension exactly 1, front = +Z.
 *   Optional animation: group.userData.tick(t)   (t in seconds)
 *   SKI_MODELS.<name>.meta = { he, en, kind: 'landmark' }
 */
(function () {
  'use strict';
  var root = (typeof window !== 'undefined') ? window : this;
  var SKI = root.SKI_MODELS = root.SKI_MODELS || {};
  var PI = Math.PI;

  // shared palette
  var WHITE = 0xf5f2ea, SNOW = 0xffffff, STONE = 0xbcb09a, DARK = 0x2b2f36, GOLD = 0xf0b429,
      RED = 0xd0342c, GRASS = 0x5fa84a, GRASS2 = 0x6fb558, WATER = 0x3d95d6;

  function hash(a, b, c, s) {
    var v = Math.sin(a * 127.1 + b * 311.7 + c * 74.7 + s * 19.19) * 43758.5453;
    return v - Math.floor(v);
  }
  function rng(seed) {
    var s = seed || 1;
    return function () { s = (s * 16807) % 2147483647; return (s - 1) / 2147483646; };
  }
  // rotate a local (x, z) offset by ry = a
  function R(x, z, a) { return [x * Math.cos(a) + z * Math.sin(a), -x * Math.sin(a) + z * Math.cos(a)]; }

  /* ------------------------------------------------------------------ kit */
  function Kit(THREE) {
    var k = {}, buckets = {}, order = [], live = [], mats = {}, glow = {}, alpha = {};
    var V = THREE.Vector3;
    var _m = new THREE.Matrix4(), _q = new THREE.Quaternion(), _e = new THREE.Euler();

    function bucket(c) { if (!buckets[c]) { buckets[c] = []; order.push(c); } return buckets[c]; }
    function pushGeo(c, geo) {
      var p = geo.attributes.position.array, b = bucket(c), i;
      for (i = 0; i < p.length; i++) b.push(p[i]);
    }
    // make triangles face outwards (signed volume against a point at the bottom centre)
    function fixWinding(p) {
      var i, n = p.length, minx = Infinity, maxx = -Infinity, miny = Infinity, minz = Infinity, maxz = -Infinity;
      for (i = 0; i < n; i += 3) {
        if (p[i] < minx) minx = p[i]; if (p[i] > maxx) maxx = p[i];
        if (p[i + 1] < miny) miny = p[i + 1];
        if (p[i + 2] < minz) minz = p[i + 2]; if (p[i + 2] > maxz) maxz = p[i + 2];
      }
      var rx = (minx + maxx) / 2, ry = miny, rz = (minz + maxz) / 2, vol = 0;
      for (i = 0; i < n; i += 9) {
        var ax = p[i] - rx, ay = p[i + 1] - ry, az = p[i + 2] - rz,
            bx = p[i + 3] - rx, by = p[i + 4] - ry, bz = p[i + 5] - rz,
            cx = p[i + 6] - rx, cy = p[i + 7] - ry, cz = p[i + 8] - rz;
        vol += ax * (by * cz - bz * cy) + ay * (bz * cx - bx * cz) + az * (bx * cy - by * cx);
      }
      if (vol < 0) {
        for (i = 0; i < n; i += 9) {
          for (var j = 0; j < 3; j++) { var t = p[i + 3 + j]; p[i + 3 + j] = p[i + 6 + j]; p[i + 6 + j] = t; }
        }
      }
    }
    function compose(x, y, z, rx, ry, rz, sx, sy, sz) {
      _e.set(rx || 0, ry || 0, rz || 0); _q.setFromEuler(_e);
      _m.compose(new V(x || 0, y || 0, z || 0), _q,
        new V(sx == null ? 1 : sx, sy == null ? 1 : sy, sz == null ? 1 : sz));
      return _m;
    }

    k.glow = function (c, i) { glow[c] = (i == null ? 0.5 : i); return k; };
    k.alpha = function (c, a) { alpha[c] = a; return k; };
    k.mat = function (c) {
      if (!mats[c]) {
        var o = { color: c };
        if (glow[c] != null) { o.emissive = c; o.emissiveIntensity = glow[c]; }
        if (alpha[c] != null) { o.transparent = true; o.opacity = alpha[c]; }
        mats[c] = new THREE.MeshLambertMaterial(o);
        mats[c].flatShading = true;   // as a property: r128 warns on the constructor key, newer versions honour it
      }
      return mats[c];
    };
    k.mesh = function (c, geo) { return new THREE.Mesh(geo, k.mat(c)); };
    k.live = function (obj) { live.push(obj); return obj; };

    // generic: scale, rotate (Euler XYZ), translate
    k.add = function (c, geo, x, y, z, rx, ry, rz, sx, sy, sz) {
      if (geo.index) geo = geo.toNonIndexed();
      geo.applyMatrix4(compose(x, y, z, rx, ry, rz, sx, sy, sz));
      pushGeo(c, geo);
      return k;
    };
    // base-anchored primitives (x, y, z = centre of the base)
    k.box = function (c, w, h, d, x, y, z, ry, rx, rz) {
      var g = new THREE.BoxGeometry(w, h, d); g.translate(0, h / 2, 0);
      return k.add(c, g, x, y, z, rx, ry, rz);
    };
    k.cyl = function (c, rt, rb, h, x, y, z, seg, rx, ry, rz) {
      var g = new THREE.CylinderGeometry(rt, rb, h, seg || 8); g.translate(0, h / 2, 0);
      return k.add(c, g, x, y, z, rx, ry, rz);
    };
    k.cone = function (c, r, h, x, y, z, seg, rx, ry, rz) { return k.cyl(c, 0, r, h, x, y, z, seg, rx, ry, rz); };
    k.sph = function (c, r, x, y, z, sx, sy, sz, ws, hs) {
      return k.add(c, new THREE.SphereGeometry(r, ws || 8, hs || 6), x, y, z, 0, 0, 0, sx, sy, sz);
    };
    k.ico = function (c, r, x, y, z, sx, sy, sz, det, ry) {
      return k.add(c, new THREE.IcosahedronGeometry(r, det || 0), x, y, z, 0, ry || 0, 0, sx, sy, sz);
    };
    k.dome = function (c, r, x, y, z, sy, ws, hs) {
      return k.add(c, new THREE.SphereGeometry(r, ws || 8, hs || 4, 0, 2 * PI, 0, PI / 2), x, y, z, 0, 0, 0, 1, sy == null ? 1 : sy, 1);
    };
    // rectangular frustum / pyramid; top = ratio of the top to the base (0 = pyramid)
    k.pyr = function (c, w, d, h, x, y, z, top, ry) {
      var g = new THREE.CylinderGeometry((top || 0) * 0.70711, 0.70711, 1, 4);
      g.rotateY(PI / 4); g.translate(0, 0.5, 0); g.scale(w, h, d);
      return k.add(c, g, x, y, z, 0, ry || 0, 0);
    };
    // extrude a 2D outline (XY) along Z, centred in Z
    k.ext = function (c, pts, depth, x, y, z, rx, ry, rz) {
      var s = new THREE.Shape(pts.map(function (p) { return new THREE.Vector2(p[0], p[1]); }));
      var g = new THREE.ExtrudeGeometry(s, { depth: depth, bevelEnabled: false });
      g.translate(0, 0, -depth / 2);
      return k.add(c, g, x, y, z, rx, ry, rz);
    };
    // gable roof, ridge along Z (ry = PI/2 -> ridge along X)
    k.prism = function (c, w, h, d, x, y, z, ry) {
      return k.ext(c, [[-w / 2, 0], [w / 2, 0], [0, h]], d, x, y, z, 0, ry || 0, 0);
    };
    // pointed arch plate facing +Z (ry rotates it)
    k.arch = function (c, w, h, d, x, y, z, ry) {
      var a = w / 2;
      return k.ext(c, [[-a, 0], [a, 0], [a, h * 0.6], [a * 0.6, h * 0.85], [0, h], [-a * 0.6, h * 0.85], [-a, h * 0.6]], d, x, y, z, 0, ry || 0, 0);
    };
    // round arch plate
    k.rarch = function (c, w, h, d, x, y, z, ry) {
      var a = w / 2, pts = [[-a, 0], [a, 0]], i;
      for (i = 0; i <= 6; i++) { var t = i / 6 * PI; pts.push([a * Math.cos(t), h - a + a * Math.sin(t)]); }
      return k.ext(c, pts, d, x, y, z, 0, ry || 0, 0);
    };
    // round bar between two points (r1 at a, r2 at b)
    k.tube = function (c, r1, r2, a, b, seg) {
      var A = new V(a[0], a[1], a[2]), d = new V(b[0], b[1], b[2]).sub(A), L = d.length();
      var g = new THREE.CylinderGeometry(r2, r1, L, seg || 6); g.translate(0, L / 2, 0);
      g = g.toNonIndexed();
      _q.setFromUnitVectors(new V(0, 1, 0), d.normalize());
      _m.compose(A, _q, new V(1, 1, 1)); g.applyMatrix4(_m); pushGeo(c, g);
      return k;
    };
    // square bar between two points (w = sideways, h = up)
    k.beam = function (c, w, h, a, b) {
      var A = new V(a[0], a[1], a[2]), d = new V(b[0], b[1], b[2]).sub(A), L = d.length();
      var g = new THREE.BoxGeometry(w, h, L); g.translate(0, 0, L / 2);
      g = g.toNonIndexed();
      _q.setFromUnitVectors(new V(0, 0, 1), d.normalize());
      _m.compose(A, _q, new V(1, 1, 1)); g.applyMatrix4(_m); pushGeo(c, g);
      return k;
    };
    // surface of revolution. c = colour or function (x, y, z, triIndex) -> colour (local coords)
    // o = { jit, seed, sx, sy, sz, ry }
    k.lathe = function (c, pts, x, y, z, seg, o) {
      o = o || {};
      var g = new THREE.LatheGeometry(pts.map(function (p) { return new THREE.Vector2(p[0], p[1]); }), seg || 8);
      var P = g.attributes.position, jit = o.jit || 0, seed = o.seed || 1, i;
      if (jit) {
        var minY = Infinity, maxR = 0;
        for (i = 0; i < pts.length; i++) { if (pts[i][1] < minY) minY = pts[i][1]; if (pts[i][0] > maxR) maxR = pts[i][0]; }
        for (i = 0; i < P.count; i++) {
          var px = P.getX(i), py = P.getY(i), pz = P.getZ(i), r = Math.sqrt(px * px + pz * pz);
          if (r < 1e-4) continue;
          var a = Math.round(px * 40), b = Math.round(py * 40), cc = Math.round(pz * 40);
          var f = 1 + jit * (hash(a, b, cc, seed) * 2 - 1);
          var dy = py > minY + 1e-4 ? jit * maxR * 0.35 * (hash(a, b, cc, seed + 7) * 2 - 1) : 0;
          P.setXYZ(i, px * f, py + dy, pz * f);
        }
      }
      g = g.toNonIndexed();
      fixWinding(g.attributes.position.array);
      var loc = Array.prototype.slice.call(g.attributes.position.array);
      g.applyMatrix4(compose(x, y, z, 0, o.ry, 0, o.sx, o.sy, o.sz));
      if (typeof c !== 'function') { pushGeo(c, g); return k; }
      var w = g.attributes.position.array;
      for (i = 0; i < w.length; i += 9) {
        var col = c((loc[i] + loc[i + 3] + loc[i + 6]) / 3, (loc[i + 1] + loc[i + 4] + loc[i + 7]) / 3,
                    (loc[i + 2] + loc[i + 5] + loc[i + 8]) / 3, i / 9);
        var bk = bucket(col);
        for (var j = 0; j < 9; j++) bk.push(w[i + j]);
      }
      return k;
    };
    // one triangle, always facing up
    k.triUp = function (c, a, b, d) {
      var ux = b[0] - a[0], uz = b[2] - a[2], vx = d[0] - a[0], vz = d[2] - a[2];
      var ny = uz * vx - ux * vz, bk = bucket(c);
      if (ny < 0) { var t = b; b = d; d = t; }
      bk.push(a[0], a[1], a[2], b[0], b[1], b[2], d[0], d[1], d[2]);
      return k;
    };

    // normalise (largest dimension = 1, base on y = 0, centred) and build the group
    k.done = function (tick) {
      var bb = new THREE.Box3(), i, tris = 0, p = new V();
      order.forEach(function (c) {
        var a = buckets[c];
        for (i = 0; i < a.length; i += 3) bb.expandByPoint(p.set(a[i], a[i + 1], a[i + 2]));
      });
      live.forEach(function (o) { o.updateMatrixWorld(true); bb.union(new THREE.Box3().setFromObject(o)); });
      var size = bb.getSize(new V()), s = 1 / Math.max(size.x, size.y, size.z);
      var ox = -(bb.min.x + bb.max.x) / 2, oy = -bb.min.y, oz = -(bb.min.z + bb.max.z) / 2;
      var g = new THREE.Group();
      order.forEach(function (c) {
        var a = buckets[c], f = new Float32Array(a.length);
        for (i = 0; i < a.length; i += 3) {
          f[i] = (a[i] + ox) * s; f[i + 1] = (a[i + 1] + oy) * s; f[i + 2] = (a[i + 2] + oz) * s;
        }
        var geo = new THREE.BufferGeometry();
        geo.setAttribute('position', new THREE.BufferAttribute(f, 3));
        geo.computeVertexNormals();
        g.add(new THREE.Mesh(geo, k.mat(c)));
        tris += a.length / 9;
      });
      if (live.length) {
        var lg = new THREE.Group();
        lg.scale.setScalar(s); lg.position.set(ox * s, oy * s, oz * s);
        live.forEach(function (o) {
          lg.add(o);
          o.traverse(function (m) { if (m.geometry) tris += (m.geometry.index ? m.geometry.index.count : m.geometry.attributes.position.count) / 3; });
        });
        g.add(lg);
      }
      if (tick) g.userData.tick = tick;
      g.userData.triangles = Math.round(tris);
      return g;
    };
    return k;
  }

  function def(name, he, en, build) {
    SKI[name] = function (THREE) {
      THREE = THREE || root.THREE;
      var g = build(Kit(THREE), THREE);
      g.name = name;
      return g;
    };
    SKI[name].meta = { he: he, en: en, kind: 'landmark' };
  }

  // onion dome with vertical stripes; base radius 0.55 * s, height 2 * s
  function onion(k, c1, c2, s, x, y, z, seg) {
    seg = seg || 8;
    var P = [[0.55, 0], [0.95, 0.35], [1.0, 0.75], [0.7, 1.2], [0.3, 1.6], [0, 2.0]].map(function (p) { return [p[0] * s, p[1] * s]; });
    k.lathe(function (px, py, pz) {
      var a = (Math.atan2(pz, px) + 2 * PI) % (2 * PI);
      return (Math.floor(a / (2 * PI / seg)) % 2) ? c2 : c1;
    }, P, x, y, z, seg);
    k.cyl(GOLD, 0.03 * s, 0.05 * s, 0.5 * s, x, y + 1.95 * s, z, 4);
  }

  /* ============================================================ Caucasus, Turkey & Middle East */

  def('hagiaSophia', 'איה סופיה', 'Hagia Sophia', function (k) {
    var body = 0xd98f6c, body2 = 0xc97b5a, lead = 0x8499a8, mn = 0xf1ebe0, sx, sz;
    k.box(body, 8, 2.6, 8.4, 0, 0, 0);
    k.box(body2, 5.2, 1.6, 5.2, 0, 2.6, 0);
    k.cyl(body, 2.7, 2.7, 0.7, 0, 4.2, 0, 12);
    k.dome(lead, 2.75, 0, 4.9, 0, 0.75, 12, 4);
    k.cyl(GOLD, 0, 0.14, 1.0, 0, 6.9, 0, 5);
    k.dome(lead, 1.75, 0, 2.6, 2.4, 0.85, 10, 3);
    k.dome(lead, 1.75, 0, 2.6, -2.4, 0.85, 10, 3);
    for (sx = -1; sx <= 1; sx += 2) for (sz = -1; sz <= 1; sz += 2) {
      k.dome(lead, 0.75, sx * 3.1, 2.6, sz * 3.3, 0.8, 8, 3);
      k.box(body2, 1.0, 3.4, 1.5, sx * 4.2, 0, sz * 1.5);
      k.cyl(mn, 0.3, 0.42, 7, sx * 4.5, 0, sz * 4.7, 8);
      k.cyl(mn, 0.58, 0.5, 0.25, sx * 4.5, 5.0, sz * 4.7, 8);
      k.cone(lead, 0.44, 1.9, sx * 4.5, 7, sz * 4.7, 8);
    }
    k.arch(DARK, 1.1, 1.6, 0.1, 0, 0, 4.21);
    k.box(0x5a4a48, 0.5, 0.8, 0.1, -2.2, 1.1, 4.21).box(0x5a4a48, 0.5, 0.8, 0.1, 2.2, 1.1, 4.21);
    return k.done();
  });

  def('gergetiChurch', 'כנסיית גרגטי', 'Gergeti Trinity Church', function (k) {
    var stone = 0xd2be97, roof = 0xa9573a;
    k.lathe(function (x, y, z, i) { return i % 3 ? GRASS : 0x4f9740; },
      [[4.2, 0], [3.6, 0.9], [2.7, 1.8], [1.8, 2.2], [0, 2.3]], 0, 0, 0, 10, { jit: 0.08, seed: 2 });
    var y0 = 2.1;
    k.box(stone, 1.3, 1.8, 2.6, 0, y0, 0);
    k.prism(roof, 1.6, 0.7, 2.8, 0, y0 + 1.8, 0);
    k.box(stone, 2.4, 1.6, 1.2, 0, y0, 0);
    k.prism(roof, 1.5, 0.6, 2.6, 0, y0 + 1.6, 0, PI / 2);
    k.cyl(stone, 0.55, 0.55, 1.5, 0, y0 + 1.9, 0, 8);
    k.cone(roof, 0.78, 1.4, 0, y0 + 3.4, 0, 8);
    k.box(GOLD, 0.07, 0.45, 0.07, 0, y0 + 4.75, 0).box(GOLD, 0.28, 0.07, 0.07, 0, y0 + 4.95, 0);
    k.arch(DARK, 0.45, 0.8, 0.08, 0, y0, 1.3);
    // bell tower
    k.box(stone, 0.85, 2.3, 0.85, 1.55, 1.85, 0.85);
    k.box(DARK, 0.4, 0.4, 0.88, 1.55, 3.55, 0.85).box(DARK, 0.88, 0.4, 0.4, 1.55, 3.55, 0.85);
    k.pyr(roof, 1.1, 1.1, 0.9, 1.55, 4.15, 0.85, 0);
    return k.done();
  });

  def('maidenTower', 'מגדל העלמה', 'Maiden Tower (Baku)', function (k) {
    var sand = 0xcfae7c, dk = 0xa98a5c, y;
    k.cyl(sand, 2.0, 2.1, 7, 0, 0, 0, 14);
    for (y = 2.4; y < 6.8; y += 0.62) k.cyl(dk, 2.07, 2.08, 0.2, 0, y, 0, 14);
    k.box(sand, 2.6, 6, 1.4, 2.7, 0, 0);
    k.cyl(sand, 0.7, 0.7, 6, 4.0, 0, 0, 8);
    k.cyl(dk, 2.18, 2.18, 0.4, 0, 7, 0, 14);
    k.arch(DARK, 0.7, 1.2, 0.15, 0, 0, 2.06);
    k.box(DARK, 0.25, 0.5, 0.1, 0, 4.2, 2.0);
    k.cyl(DARK, 0.05, 0.05, 1.7, 0, 7.4, 0, 4);
    k.box(0x00b5e2, 1.0, 0.22, 0.05, 0.52, 8.66, 0).box(0xef3340, 1.0, 0.22, 0.05, 0.52, 8.44, 0).box(0x509e2f, 1.0, 0.22, 0.05, 0.52, 8.22, 0);
    return k.done();
  });

  def('pyramids', 'הפירמידות', 'Pyramids of Giza', function (k) {
    var sand = 0xe3bf72, sand2 = 0xd9b162, i;
    k.cyl(0xeed9a2, 6.1, 6.4, 0.15, 0.5, 0, 0.9, 14);
    k.pyr(sand, 5.2, 5.2, 3.5, -2.7, 0.15, -1.7, 0);
    k.pyr(sand2, 4.6, 4.6, 3.2, 1.7, 0.15, 0.4, 0);
    k.pyr(0xf8efd8, 1.15, 1.15, 0.8, 1.7, 0.15 + 3.2 - 0.79, 0.4, 0);
    k.pyr(sand, 2.6, 2.6, 1.8, 4.7, 0.15, 2.9, 0);
    for (i = 0; i < 3; i++) k.pyr(sand2, 0.9, 0.9, 0.65, 1.6 + i * 1.05, 0.15, 4.9, 0);
    // palm
    k.tube(0x8a6a3a, 0.16, 0.1, [-4.4, 0.15, 3.4], [-4.1, 1.9, 3.4], 5);
    for (i = 0; i < 6; i++) {
      var a = i / 6 * 2 * PI;
      k.beam(0x3f9a4a, 0.34, 0.07, [-4.1, 1.9, 3.4], [-4.1 + Math.cos(a) * 0.95, 1.6, 3.4 + Math.sin(a) * 0.95]);
    }
    return k.done();
  });

  def('domeOfRock', 'כיפת הסלע', 'Dome of the Rock', function (k) {
    var i, a, p, blue = 0x2a7fc4, navy = 0x1d3557;
    k.glow(GOLD, 0.25);
    k.cyl(0xd8ceb8, 4.6, 4.8, 0.4, 0, 0, 0, 8, 0, PI / 8);
    k.cyl(0xece6d6, 3.5, 3.5, 1.3, 0, 0.4, 0, 8, 0, PI / 8);
    k.cyl(blue, 3.5, 3.5, 1.3, 0, 1.7, 0, 8, 0, PI / 8);
    k.cyl(0xe9c46a, 3.56, 3.56, 0.2, 0, 2.9, 0, 8, 0, PI / 8);
    k.cyl(0xb9b4a6, 2.1, 3.5, 0.35, 0, 3.1, 0, 8, 0, PI / 8);
    k.cyl(0x2a9d8f, 2.0, 2.0, 1.2, 0, 3.4, 0, 16);
    k.cyl(0xe9c46a, 2.06, 2.06, 0.16, 0, 4.5, 0, 16);
    k.sph(GOLD, 2.05, 0, 4.9, 0, 1, 1.05, 1, 12, 8);
    k.cyl(GOLD, 0.05, 0.05, 0.7, 0, 7.0, 0, 4).sph(GOLD, 0.15, 0, 7.75, 0);
    for (i = 0; i < 8; i++) {
      a = i * PI / 4; p = R(0, 3.25, a);
      k.arch(0xf5ead0, 0.75, 0.9, 0.1, p[0], 1.9, p[1], a);
      if (i % 2 === 0) k.arch(navy, 0.95, 1.2, 0.12, p[0], 0.4, p[1], a);
    }
    return k.done();
  });

  def('ararat', 'הר אררט', 'Mount Ararat', function (k) {
    function col(snowY) {
      return function (x, y, z, i) {
        if (y > snowY + 0.3 * Math.sin(Math.atan2(z, x) * 4)) return SNOW;
        if (y > 1.0) return i % 2 ? 0x8d7a5e : 0x9a876a;
        return i % 2 ? 0x7fa35a : 0x74994f;
      };
    }
    k.lathe(col(2.0), [[6.5, 0], [4.8, 0.8], [3.2, 1.9], [1.8, 3.0], [0.8, 3.8], [0, 4.1]], 0, 0, 0, 14, { jit: 0.09, seed: 3, sz: 0.8 });
    k.lathe(col(1.45), [[3.4, 0], [2.3, 0.8], [1.2, 1.8], [0.4, 2.5], [0, 2.65]], 6.3, 0, 0.5, 10, { jit: 0.09, seed: 5, sz: 0.85 });
    return k.done();
  });

  /* ============================================================ Russia & Belarus */

  def('stBasil', 'קתדרלת בזיל הקדוש', "St Basil's Cathedral", function (k) {
    var brick = 0xb5452f, brick2 = 0xc8553d, i, a, p;
    k.box(brick, 6.4, 1.0, 6.4, 0, 0, 0);
    k.box(WHITE, 6.6, 0.16, 6.6, 0, 1.0, 0);
    k.cyl(brick, 1.0, 1.0, 4.2, 0, 1.15, 0, 8);
    k.cyl(WHITE, 1.1, 1.1, 0.18, 0, 5.2, 0, 8);
    k.cone(brick2, 1.08, 2.9, 0, 5.38, 0, 8);
    k.cyl(0x3fa34d, 0.62, 0.9, 0.5, 0, 5.9, 0, 8);
    onion(k, GOLD, 0xf7c948, 0.42, 0, 8.1, 0);
    var big = [[0x2a6fd6, WHITE], [0x3fa34d, 0xf2c230], [0xd9382e, WHITE], [0xf28c28, 0x2e8b57]];
    var small = [[0xf2c230, 0x2e8b57], [0xd9382e, 0x2a6fd6], [0x1aa39a, WHITE], [0xd9382e, 0xf2c230]];
    for (i = 0; i < 4; i++) {
      a = i * PI / 2; p = R(0, 2.15, a);
      k.cyl(brick, 0.7, 0.7, 2.6, p[0], 1.15, p[1], 8);
      k.cyl(WHITE, 0.78, 0.78, 0.15, p[0], 3.7, p[1], 8);
      onion(k, big[i][0], big[i][1], 0.85, p[0], 3.85, p[1]);
      p = R(0, 2.55, a + PI / 4);
      k.cyl(brick2, 0.5, 0.5, 1.6, p[0], 1.15, p[1], 8);
      onion(k, small[i][0], small[i][1], 0.62, p[0], 2.75, p[1]);
    }
    k.arch(DARK, 0.8, 0.8, 0.1, 0, 0.1, 3.21);
    return k.done();
  });

  def('kremlinTower', 'מגדל הקרמלין', 'Kremlin Spasskaya Tower', function (k) {
    var brick = 0xa63a2a, green = 0x2f7d5b, star = 0xe81c1c, s, i, sx, sz;
    k.glow(star, 0.6);
    for (s = -1; s <= 1; s += 2) {
      k.box(brick, 2.2, 2.0, 1.0, s * 2.35, 0, 0);
      k.box(WHITE, 2.2, 0.12, 1.05, s * 2.35, 1.65, 0);
      for (i = 0; i < 3; i++) k.box(brick, 0.42, 0.5, 1.0, s * (1.6 + i * 0.75), 2.0, 0);
    }
    k.box(brick, 2.6, 4.2, 2.6, 0, 0, 0);
    k.arch(DARK, 1.0, 1.8, 0.1, 0, 0, 1.31);
    k.box(WHITE, 2.8, 0.22, 2.8, 0, 4.2, 0);
    for (sx = -1; sx <= 1; sx += 2) for (sz = -1; sz <= 1; sz += 2) {
      k.box(WHITE, 0.32, 0.8, 0.32, sx * 1.2, 4.42, sz * 1.2);
      k.pyr(green, 0.4, 0.4, 0.5, sx * 1.2, 5.22, sz * 1.2, 0);
    }
    k.box(brick, 1.9, 1.9, 1.9, 0, 4.42, 0);
    k.cyl(DARK, 0.64, 0.64, 0.08, 0, 5.4, 0.95, 12, PI / 2).cyl(GOLD, 0.12, 0.12, 0.05, 0, 5.4, 1.02, 6, PI / 2);
    k.cyl(DARK, 0.64, 0.64, 0.08, 0, 5.4, -0.95, 12, -PI / 2);
    k.cyl(DARK, 0.64, 0.64, 0.08, 0.95, 5.4, 0, 12, 0, 0, -PI / 2);
    k.cyl(DARK, 0.64, 0.64, 0.08, -0.95, 5.4, 0, 12, 0, 0, PI / 2);
    k.box(GOLD, 0.06, 0.45, 0.04, 0, 5.4, 1.03).box(GOLD, 0.35, 0.06, 0.04, 0.15, 5.37, 1.03);
    k.box(WHITE, 2.08, 0.16, 2.08, 0, 6.32, 0);
    k.cyl(brick, 0.75, 0.86, 1.2, 0, 6.48, 0, 8);
    k.cyl(WHITE, 0.92, 0.92, 0.13, 0, 7.68, 0, 8);
    k.cone(green, 0.86, 3.0, 0, 7.81, 0, 8);
    var pts = [];
    for (i = 0; i < 10; i++) { var r = i % 2 ? 0.24 : 0.6, a = PI / 2 + i * PI / 5; pts.push([Math.cos(a) * r, Math.sin(a) * r]); }
    k.ext(star, pts, 0.16, 0, 11.25, 0);
    return k.done();
  });

  def('matryoshka', 'מטריושקה', 'Matryoshka doll', function (k) {
    var red = 0xd62828, yel = 0xf4c430, skin = 0xffe0c2, i, s;
    k.lathe(function (x, y) { return y < 0.3 ? 0x8a1c1c : (y > 2.75 ? yel : red); },
      [[1.15, 0], [1.5, 0.5], [1.62, 1.2], [1.45, 2.0], [1.05, 2.65], [1.0, 2.9], [1.12, 3.4], [1.0, 3.95], [0.6, 4.35], [0, 4.5]], 0, 0, 0, 12);
    k.sph(skin, 0.72, 0, 3.45, 1.0, 1, 1, 0.3, 10, 6);
    k.sph(0x3a2416, 0.6, 0, 3.87, 1.0, 1.15, 0.6, 0.42, 8, 5);
    for (s = -1; s <= 1; s += 2) {
      k.ico(DARK, 0.085, s * 0.25, 3.42, 1.2);
      k.ico(0xff8fa3, 0.13, s * 0.43, 3.2, 1.14, 1, 1, 0.5);
      k.ico(yel, 0.2, s * 0.18, 2.72, 1.12);
      k.ico(0x3fa34d, 0.16, s * 0.5, 1.0, 1.58, 1.3, 1, 0.6);
    }
    k.ico(RED, 0.08, 0, 3.1, 1.2, 1.5, 0.7, 0.6);
    k.sph(0xfff3d6, 1.0, 0, 1.35, 1.2, 1, 1.15, 0.5, 10, 6);
    k.ico(yel, 0.17, 0, 1.45, 1.72);
    for (i = 0; i < 5; i++) k.ico(red, 0.18, Math.cos(i * 1.2566 + 1.57) * 0.32, 1.45 + Math.sin(i * 1.2566 + 1.57) * 0.32, 1.66);
    return k.done();
  });

  /* ============================================================ Central Asia & Himalaya */

  def('yurt', 'יורטה', 'Yurt', function (k) {
    var felt = 0xf2ecdc, felt2 = 0xe6dcc6, orange = 0xd9482b, blue = 0x2a6fd6, i, a;
    k.cyl(felt, 3.0, 3.0, 1.8, 0, 0, 0, 16);
    k.cyl(blue, 3.04, 3.04, 0.28, 0, 0.1, 0, 16);
    k.cyl(orange, 3.06, 3.06, 0.3, 0, 1.5, 0, 16);
    k.cyl(felt2, 0.6, 3.25, 1.5, 0, 1.8, 0, 16);
    k.cyl(orange, 0.68, 0.68, 0.22, 0, 3.28, 0, 12);
    for (i = 0; i < 8; i++) {
      a = i * PI / 4 + PI / 8;
      k.tube(orange, 0.07, 0.06, [Math.cos(a) * 3.27, 1.83, Math.sin(a) * 3.27], [Math.cos(a) * 0.62, 3.35, Math.sin(a) * 0.62], 4);
    }
    k.box(blue, 1.4, 1.75, 0.2, 0, 0, 2.93);
    k.box(orange, 1.05, 1.5, 0.2, 0, 0, 2.98);
    k.box(GOLD, 0.5, 0.5, 0.05, 0, 0.6, 3.08, 0, 0, PI / 4);
    k.cyl(DARK, 0.1, 0.1, 0.9, 0.35, 3.3, 0, 5);
    return k.done();
  });

  def('registan', 'רגיסטאן', 'Registan madrasa', function (k) {
    var sand = 0xdcb97c, blue = 0x1f78c8, turq = 0x1fb5b0, navy = 0x15406e, s, i, j;
    k.box(sand, 4, 6.2, 2.2, 0, 0, 0);
    k.box(blue, 4.08, 0.55, 2.28, 0, 5.65, 0);
    k.box(blue, 0.36, 5.65, 0.1, -1.8, 0, 1.11).box(blue, 0.36, 5.65, 0.1, 1.8, 0, 1.11);
    k.arch(navy, 2.6, 4.7, 0.12, 0, 0, 1.11);
    k.arch(0xf2e6c4, 1.0, 1.7, 0.1, 0, 0, 1.18);
    for (s = -1; s <= 1; s += 2) {
      k.box(sand, 3.4, 3.2, 1.8, s * 3.65, 0, 0);
      k.box(blue, 3.42, 0.28, 1.86, s * 3.65, 2.92, 0);
      for (i = 0; i < 2; i++) for (j = 0; j < 2; j++) k.arch(navy, 0.95, 1.1, 0.1, s * (2.85 + i * 1.5), 0.2 + j * 1.45, 0.91);
      k.cyl(sand, 0.95, 0.95, 1.0, s * 3.65, 3.2, -0.1, 10);
      k.cyl(blue, 0.99, 0.99, 0.25, s * 3.65, 3.9, -0.1, 10);
      k.sph(turq, 1.12, s * 3.65, 4.9, -0.1, 1, 1.15, 1, 10, 6);
      k.cyl(sand, 0.42, 0.56, 7.2, s * 5.95, 0, 0.5, 10);
      k.cyl(blue, 0.52, 0.54, 0.32, s * 5.95, 2.4, 0.5, 10).cyl(blue, 0.48, 0.5, 0.32, s * 5.95, 4.9, 0.5, 10);
      k.cyl(blue, 0.64, 0.45, 0.4, s * 5.95, 7.2, 0.5, 10);
      k.dome(turq, 0.48, s * 5.95, 7.6, 0.5, 1.1, 8, 3);
    }
    return k.done();
  });

  def('stupa', 'סטופה', 'Nepali stupa', function (k) {
    var i, j, a, p, q, flagC = [0x2563eb, 0xffffff, 0xdc2626, 0x16a34a, 0xfacc15];
    k.box(0xe9e4d8, 8, 0.5, 8, 0, 0, 0).box(WHITE, 6.8, 0.45, 6.8, 0, 0.5, 0).box(0xe9e4d8, 5.8, 0.4, 5.8, 0, 0.95, 0);
    k.dome(SNOW, 2.8, 0, 1.35, 0, 0.78, 14, 4);
    k.box(GOLD, 1.4, 1.3, 1.4, 0, 3.4, 0);
    for (i = 0; i < 4; i++) {
      a = i * PI / 2;
      for (j = -1; j <= 1; j += 2) {
        p = R(j * 0.34, 0.71, a); k.box(SNOW, 0.44, 0.22, 0.04, p[0], 4.05, p[1], a);
        p = R(j * 0.34, 0.73, a); k.box(0x1d4ed8, 0.2, 0.22, 0.04, p[0], 4.05, p[1], a);
      }
      p = R(0, 0.72, a); k.box(RED, 0.12, 0.12, 0.04, p[0], 4.4, p[1], a).box(0x9a3412, 0.1, 0.4, 0.04, p[0], 3.55, p[1], a);
    }
    for (i = 0; i < 5; i++) k.box(i % 2 ? 0xd99a1e : GOLD, 1.25 - i * 0.2, 0.36, 1.25 - i * 0.2, 0, 4.7 + i * 0.36, 0);
    k.cyl(GOLD, 0.2, 0.62, 0.3, 0, 6.5, 0, 8).cone(GOLD, 0.13, 0.75, 0, 6.8, 0, 6);
    // prayer flags to the four corners
    for (i = 0; i < 4; i++) {
      a = PI / 4 + i * PI / 2;
      var prev = null;
      for (j = 0; j <= 9; j++) {
        var t = j / 9, d = t * 5.5;
        q = [Math.sin(a) * d, 6.7 - t * 6.2 - Math.sin(t * PI) * 0.7, Math.cos(a) * d];
        if (prev) k.tube(DARK, 0.02, 0.02, prev, q, 3);
        if (j > 0 && j < 9) k.box(flagC[(j + i) % 5], 0.42, 0.36, 0.04, q[0], q[1] - 0.38, q[2], a + PI / 2);
        prev = q;
      }
    }
    return k.done();
  });

  def('tajMahal', "טאג' מהאל", 'Taj Mahal', function (k) {
    var W = 0xf8f5ee, shade = 0xe3dccb, ar = 0x7d8fb3, i, a, p, sx, sz;
    k.box(shade, 10, 0.7, 10, 0, 0, 0);
    k.ext(W, [[-1.6, -2.4], [1.6, -2.4], [2.4, -1.6], [2.4, 1.6], [1.6, 2.4], [-1.6, 2.4], [-2.4, 1.6], [-2.4, -1.6]], 3.4, 0, 0.7 + 1.7, 0, -PI / 2);
    for (i = 0; i < 4; i++) {
      a = i * PI / 2;
      p = R(0, 2.32, a); k.box(W, 2.3, 3.9, 0.3, p[0], 0.7, p[1], a);
      p = R(0, 2.48, a); k.arch(ar, 1.5, 2.8, 0.1, p[0], 0.9, p[1], a);
      p = R(0, 2.84, a + PI / 4);
      k.arch(ar, 0.62, 0.95, 0.1, p[0], 1.0, p[1], a + PI / 4).arch(ar, 0.62, 0.95, 0.1, p[0], 2.5, p[1], a + PI / 4);
    }
    k.cyl(W, 1.45, 1.45, 0.9, 0, 4.1, 0, 12);
    k.lathe(0xfdfbf5, [[1.45, 0], [1.85, 0.5], [1.9, 1.1], [1.6, 1.8], [0.9, 2.4], [0.25, 2.8], [0, 3.0]], 0, 5.0, 0, 12);
    k.cyl(GOLD, 0.04, 0.07, 0.8, 0, 7.95, 0, 4).sph(GOLD, 0.13, 0, 8.3, 0);
    for (sx = -1; sx <= 1; sx += 2) for (sz = -1; sz <= 1; sz += 2) {
      k.cyl(shade, 0.42, 0.42, 0.5, sx * 1.65, 4.1, sz * 1.65, 6);
      k.dome(W, 0.56, sx * 1.65, 4.6, sz * 1.65, 1.1, 6, 2);
      k.cyl(W, 0.28, 0.42, 5.6, sx * 4.5, 0.7, sz * 4.5, 6);
      k.cyl(shade, 0.5, 0.45, 0.18, sx * 4.5, 3.4, sz * 4.5, 6);
      k.cyl(shade, 0.48, 0.3, 0.18, sx * 4.5, 6.3, sz * 4.5, 6);
      k.dome(W, 0.36, sx * 4.5, 6.48, sz * 4.5, 1.3, 6, 2);
    }
    return k.done();
  });

  /* ============================================================ China, Korea & Mongolia */

  def('greatWall', 'החומה הסינית', 'Great Wall of China', function (k) {
    var stone = 0xbcab8b, stone2 = 0xa8977a, light = 0xd4c7a8, N = 16, P = [], i, j, t;
    function H(u) { return 0.5 + 1.5 * Math.exp(-Math.pow((u - 0.27) / 0.15, 2)) + 2.4 * Math.exp(-Math.pow((u - 0.76) / 0.16, 2)); }
    for (i = 0; i <= N; i++) { t = i / N; P.push([-7 + 14 * t, H(t), 1.5 * Math.sin(t * PI * 2)]); }
    // ridge
    var T = [[-8.0, 0, P[0][2]]].concat(P, [[8.0, 0, P[N][2]]]), rows = [];
    for (i = 0; i < T.length; i++) {
      var a = T[Math.max(i - 1, 0)], b = T[Math.min(i + 1, T.length - 1)], dx = b[0] - a[0], dz = b[2] - a[2],
          L = Math.sqrt(dx * dx + dz * dz), nx = -dz / L, nz = dx / L, p = T[i], h = p[1], w = h > 0 ? 1 : 0.35;
      rows.push([[p[0] - nx * 3.3 * w, 0, p[2] - nz * 3.3 * w], [p[0] - nx * 1.1 * w, h, p[2] - nz * 1.1 * w],
                 [p[0] + nx * 1.1 * w, h, p[2] + nz * 1.1 * w], [p[0] + nx * 3.3 * w, 0, p[2] + nz * 3.3 * w]]);
    }
    for (i = 0; i < rows.length - 1; i++) for (j = 0; j < 3; j++) {
      var c = (i + j) % 2 ? GRASS : GRASS2;
      k.triUp(c, rows[i][j], rows[i + 1][j], rows[i + 1][j + 1]);
      k.triUp(c, rows[i][j], rows[i + 1][j + 1], rows[i][j + 1]);
    }
    // wall
    for (i = 0; i < N; i++) {
      var A = P[i], B = P[i + 1], ex = (B[0] - A[0]) * 0.04, ez = (B[2] - A[2]) * 0.04;
      k.beam(stone, 0.95, 1.3, [A[0] - ex, A[1] + 0.35, A[2] - ez], [B[0] + ex, B[1] + 0.35, B[2] + ez]);
      var ddx = B[0] - A[0], ddz = B[2] - A[2], LL = Math.sqrt(ddx * ddx + ddz * ddz), mx = -ddz / LL, mz = ddx / LL,
          yaw = Math.atan2(ddx, ddz), cx = (A[0] + B[0]) / 2, cy = (A[1] + B[1]) / 2, cz = (A[2] + B[2]) / 2;
      for (j = -1; j <= 1; j += 2) k.box(light, 0.24, 0.34, 0.5, cx + mx * 0.36 * j, cy + 0.98, cz + mz * 0.36 * j, yaw);
      if (i === 4 || i === 12) {
        var x = A[0], y = A[1] - 0.3, z = A[2];
        k.box(stone2, 1.8, 2.7, 1.8, x, y, z, yaw);
        k.box(DARK, 1.84, 0.6, 0.4, x, y + 1.6, z, yaw).box(DARK, 0.4, 0.6, 1.84, x, y + 1.6, z, yaw);
        k.box(stone, 2.05, 0.28, 2.05, x, y + 2.7, z, yaw);
        for (var sx = -1; sx <= 1; sx += 2) for (var sz = -1; sz <= 1; sz += 2) {
          var q = R(sx * 0.78, sz * 0.78, yaw);
          k.box(light, 0.48, 0.42, 0.48, x + q[0], y + 2.98, z + q[1], yaw);
        }
        k.cyl(DARK, 0.04, 0.04, 1.0, x, y + 2.98, z, 4).box(RED, 0.6, 0.36, 0.04, x + 0.32, y + 3.6, z);
      }
    }
    return k.done();
  });

  def('pagoda', 'פגודה', 'Pagoda', function (k) {
    var red = 0xc23b22, roof = 0x35525c, W = [3.0, 2.6, 2.2, 1.8, 1.4], y = 0.5, i, sx, sz;
    k.box(STONE, 4.4, 0.5, 4.4, 0, 0, 0);
    for (i = 0; i < 5; i++) {
      var w = W[i], rw = w + 1.25;
      k.box(red, w, 1.15, w, 0, y, 0);
      k.box(0xf6e7c1, w * 0.35, 0.55, w + 0.06, 0, y + 0.3, 0).box(0xf6e7c1, w + 0.06, 0.55, w * 0.35, 0, y + 0.3, 0);
      k.box(GOLD, rw - 0.5, 0.1, rw - 0.5, 0, y + 1.1, 0);
      if (i < 4) k.pyr(roof, rw, rw, 0.45, 0, y + 1.2, 0, (W[i + 1] + 0.1) / rw);
      else k.pyr(roof, rw, rw, 1.3, 0, y + 1.2, 0, 0);
      for (sx = -1; sx <= 1; sx += 2) for (sz = -1; sz <= 1; sz += 2)
        k.tube(roof, 0.13, 0.04, [sx * (rw / 2 - 0.25), y + 1.25, sz * (rw / 2 - 0.25)], [sx * (rw / 2 + 0.2), y + 1.6, sz * (rw / 2 + 0.2)], 4);
      y += 1.65;
    }
    k.cyl(GOLD, 0.05, 0.1, 1.5, 0, y + 0.8, 0, 5);
    k.sph(GOLD, 0.2, 0, y + 1.15, 0).sph(GOLD, 0.15, 0, y + 1.55, 0).sph(GOLD, 0.1, 0, y + 1.9, 0);
    return k.done();
  });

  def('templeOfHeaven', 'מקדש השמיים', 'Temple of Heaven', function (k) {
    var red = 0xb8322a, blue = 0x1f4fa8, i;
    k.cyl(WHITE, 5.0, 5.1, 0.4, 0, 0, 0, 16).cyl(0xe6e1d4, 4.3, 4.4, 0.4, 0, 0.4, 0, 16).cyl(WHITE, 3.6, 3.7, 0.4, 0, 0.8, 0, 16);
    for (i = 0; i < 3; i++) k.box(0xd9d3c4, 1.3, 0.4, 0.9, 0, i * 0.4, 5.3 - i * 0.7);
    k.cyl(red, 2.4, 2.4, 1.5, 0, 1.2, 0, 16);
    k.cyl(GOLD, 2.46, 2.46, 0.2, 0, 2.5, 0, 16);
    k.cyl(blue, 2.0, 3.0, 0.7, 0, 2.7, 0, 16);
    k.cyl(red, 1.95, 1.95, 1.0, 0, 3.4, 0, 16);
    k.cyl(GOLD, 2.0, 2.0, 0.18, 0, 4.22, 0, 16);
    k.cyl(blue, 1.55, 2.45, 0.7, 0, 4.4, 0, 16);
    k.cyl(red, 1.5, 1.5, 0.9, 0, 5.1, 0, 16);
    k.cyl(GOLD, 1.55, 1.55, 0.16, 0, 5.84, 0, 16);
    k.cone(blue, 2.0, 1.6, 0, 6.0, 0, 16);
    k.sph(GOLD, 0.3, 0, 7.7, 0, 1, 1.2, 1);
    k.box(DARK, 0.85, 1.1, 0.1, 0, 1.2, 2.38);
    return k.done();
  });

  def('koreanGate', 'שער קוריאני', 'Korean palace gate', function (k) {
    var stone = 0xc1bbaa, teal = 0x2f8a78, pil = 0xb03030, roof = 0x3c4350, i, sx, sz, s;
    k.box(stone, 8.4, 2.6, 3.4, 0, 0, 0);
    k.box(0xa9a391, 8.5, 0.35, 3.5, 0, 2.6, 0);
    k.rarch(DARK, 1.9, 2.0, 0.1, 0, 0, 1.71).rarch(DARK, 1.9, 2.0, 0.1, 0, 0, -1.71);
    k.box(teal, 6.4, 1.0, 2.0, 0, 2.95, 0);
    for (i = 0; i < 7; i++) for (s = -1; s <= 1; s += 2) k.box(pil, 0.24, 1.0, 0.14, -3.1 + i * 1.033, 2.95, s * 1.02);
    k.pyr(roof, 8.8, 4.3, 0.8, 0, 3.95, 0, 0.6);
    k.box(teal, 4.6, 0.8, 1.5, 0, 4.75, 0);
    for (i = 0; i < 5; i++) for (s = -1; s <= 1; s += 2) k.box(pil, 0.22, 0.8, 0.12, -2.2 + i * 1.1, 4.75, s * 0.77);
    k.box(0x1d3557, 0.9, 0.45, 0.1, 0, 4.95, 0.86);
    k.pyr(roof, 7.2, 3.5, 1.0, 0, 5.55, 0, 0.45);
    k.prism(roof, 1.58, 0.55, 3.24, 0, 6.55, 0, PI / 2);
    k.box(0x262a31, 3.5, 0.22, 0.3, 0, 7.05, 0);
    for (sx = -1; sx <= 1; sx += 2) for (sz = -1; sz <= 1; sz += 2) {
      k.tube(roof, 0.16, 0.05, [sx * 4.1, 4.0, sz * 1.95], [sx * 4.75, 4.45, sz * 2.4], 4);
      k.tube(roof, 0.15, 0.05, [sx * 3.3, 5.6, sz * 1.55], [sx * 3.95, 6.05, sz * 2.0], 4);
    }
    return k.done();
  });

  /* ============================================================ Japan */

  def('torii', 'שער טורי', 'Torii gate', function (k) {
    var red = 0xd9301f, blk = 0x1f1f24, s, i;
    for (s = -1; s <= 1; s += 2) {
      k.tube(red, 0.36, 0.3, [s * 2.65, 0, 0], [s * 2.35, 5.7, 0], 8);
      k.cyl(blk, 0.46, 0.52, 0.55, s * 2.65, 0, 0, 8);
    }
    k.box(red, 6.8, 0.44, 0.32, 0, 4.0, 0);
    k.box(blk, 0.55, 0.9, 0.22, 0, 4.44, 0).box(GOLD, 0.32, 0.66, 0.26, 0, 4.56, 0);
    var X = [-4.6, -3.1, -1.55, 0, 1.55, 3.1, 4.6];
    function Y(x) { return 5.85 + 0.04 * x * x; }
    for (i = 0; i < 6; i++) {
      var e = 0.03 * (X[i + 1] - X[i]);
      k.beam(red, 0.6, 0.46, [X[i] - e, Y(X[i]), 0], [X[i + 1] + e, Y(X[i + 1]), 0]);
      k.beam(blk, 0.78, 0.2, [X[i] - e, Y(X[i]) + 0.33, 0], [X[i + 1] + e, Y(X[i + 1]) + 0.33, 0]);
    }
    return k.done();
  });

  def('japaneseCastle', 'טירה יפנית', 'Japanese castle', function (k) {
    var stone = 0x8f8b80, W = 0xf5f3ee, roof = 0x4d5a66, win = 0x39424e, s,
        T = [[4.8, 4.0, 1.3], [3.8, 3.1, 1.2], [2.9, 2.3, 1.1], [2.0, 1.6, 1.1]], y = 2.0, i;
    k.pyr(stone, 6.4, 5.4, 2.0, 0, 0, 0, 0.8);
    for (i = 0; i < 4; i++) {
      var w = T[i][0], d = T[i][1], h = T[i][2];
      k.box(W, w, h, d, 0, y, 0);
      k.box(win, w * 0.7, 0.2, d + 0.05, 0, y + h * 0.45, 0).box(win, w + 0.05, 0.2, d * 0.7, 0, y + h * 0.45, 0);
      if (i < 3) {
        k.pyr(roof, w + 0.9, d + 0.9, 0.5, 0, y + h, 0, (T[i + 1][0] + 0.1) / (w + 0.9));
        for (s = -1; s <= 1; s += 2) {
          if (i === 0) {
            k.prism(roof, 1.9, 0.95, 0.6, 0, y + h + 0.02, s * (d / 2 + 0.25));
            k.prism(W, 1.3, 0.62, 0.64, 0, y + h + 0.08, s * (d / 2 + 0.25));
          } else if (i === 1) {
            k.prism(roof, 1.5, 0.8, 0.6, s * (w / 2 + 0.25), y + h + 0.02, 0, PI / 2);
            k.prism(W, 1.0, 0.52, 0.64, s * (w / 2 + 0.25), y + h + 0.08, 0, PI / 2);
          }
        }
        y += h + 0.4;
      } else {
        k.prism(roof, d + 0.9, 1.0, w + 0.8, 0, y + h, 0, PI / 2);
        k.prism(W, d * 0.6, 0.5, w + 0.84, 0, y + h + 0.1, 0, PI / 2);
        for (s = -1; s <= 1; s += 2) k.box(GOLD, 0.16, 0.45, 0.16, s * (w / 2 + 0.3), y + h + 0.95, 0);
      }
    }
    // side turret
    k.pyr(stone, 2.3, 2.3, 1.4, -4.1, 0, 0.9, 0.8);
    k.box(W, 1.55, 0.85, 1.55, -4.1, 1.4, 0.9);
    k.box(win, 1.6, 0.2, 0.9, -4.1, 1.75, 0.9).box(win, 0.9, 0.2, 1.6, -4.1, 1.75, 0.9);
    k.pyr(roof, 2.4, 2.4, 0.8, -4.1, 2.25, 0.9, 0);
    return k.done();
  });

  def('fuji', "הר פוג'י", 'Mount Fuji', function (k) {
    k.lathe(function (x, y, z, i) {
      if (y > 2.75) return SNOW;
      if (y < 0.5) return i % 2 ? 0x5a9a4a : 0x66a653;
      return y > 1.55 ? 0x6f86bd : 0x5670ad;
    }, [[7, 0], [5.2, 0.45], [3.7, 1.2], [2.5, 2.2], [1.55, 3.3], [0.95, 4.15], [0.7, 4.3], [0.4, 4.05], [0, 4.0]], 0, 0, 0, 18, { jit: 0.035, seed: 4 });
    return k.done();
  });

  def('sakuraTree', 'עץ דובדבן פורח', 'Cherry blossom tree', function (k) {
    var bark = 0x5b3a29, p1 = 0xf9b4cc, p2 = 0xf48fb1, p3 = 0xfcd0de, rnd = rng(7), i;
    k.tube(bark, 0.5, 0.32, [0, 0, 0], [0.2, 2.2, 0], 7);
    k.tube(bark, 0.28, 0.14, [0.2, 2.1, 0], [1.9, 3.6, 0.4], 5);
    k.tube(bark, 0.28, 0.14, [0.2, 2.1, 0], [-1.8, 3.5, -0.3], 5);
    k.tube(bark, 0.24, 0.12, [0.2, 2.1, 0], [0.1, 3.8, 1.3], 5);
    k.tube(bark, 0.24, 0.12, [0.2, 2.1, 0], [0, 3.6, -1.4], 5);
    var B = [[2.1, 4.0, 0.5, 1.5, p1], [-2.0, 3.9, -0.4, 1.6, p2], [0.1, 4.4, 1.6, 1.4, p1], [0, 4.2, -1.7, 1.4, p3],
             [0.1, 5.2, 0, 1.7, p2], [-1.1, 4.9, 1.0, 1.1, p3], [1.1, 5.0, -0.9, 1.1, p1]];
    for (i = 0; i < B.length; i++) k.ico(B[i][4], B[i][3], B[i][0], B[i][1], B[i][2], 1, 0.72, 1, 1, i);
    for (i = 0; i < 9; i++) {
      var a = rnd() * 2 * PI, r = 1 + rnd() * 2.3;
      k.cyl(i % 2 ? p1 : p2, 0.18, 0.18, 0.04, Math.cos(a) * r, 0, Math.sin(a) * r, 5);
    }
    return k.done();
  });

  def('bulletTrain', 'רכבת שינקנסן', 'Shinkansen bullet train', function (k) {
    var W = 0xf4f6f8, blue = 0x1f5fbf, win = 0x26323f, under = 0x4a5058, s;
    var nose = [[0, 0.45], [0, 1.6], [0.72, 1.55], [1.36, 1.15], [1.84, 0.75], [2.08, 0.5], [2.08, 0.45]];
    k.box(0x9a9085, 2.0, 0.12, 11.8, 0, 0, 0);
    k.box(0x55585e, 0.09, 0.08, 11.8, -0.5, 0.12, 0).box(0x55585e, 0.09, 0.08, 11.8, 0.5, 0.12, 0);
    function car(zc, L) {
      k.box(W, 1.3, 1.15, L, 0, 0.45, zc);
      k.box(W, 1.0, 0.12, L, 0, 1.6, zc);
      k.box(under, 1.2, 0.3, L - 0.3, 0, 0.2, zc);
      k.box(blue, 1.35, 0.16, L, 0, 0.72, zc);
      k.box(win, 1.34, 0.3, L - 0.5, 0, 1.12, zc);
    }
    car(0, 3.0);
    for (s = -1; s <= 1; s += 2) {
      car(s * 2.65, 1.9);
      k.box(win, 1.1, 1.0, 0.25, 0, 0.5, s * 1.6);
      k.ext(W, nose, 1.3, 0, 0, s * 3.6, 0, -s * PI / 2);
      k.ext(blue, [[0, 0.72], [0, 0.88], [1.5, 0.88], [1.88, 0.72]], 1.36, 0, 0, s * 3.6, 0, -s * PI / 2);
      k.box(under, 1.2, 0.3, 1.7, 0, 0.2, s * 4.5);
      k.box(win, 0.95, 0.1, 0.7, 0, 1.33, s * 4.66, 0, s * 0.56);
    }
    return k.done();
  });

  /* ============================================================ USA */

  def('statueOfLiberty', 'פסל החירות', 'Statue of Liberty', function (k) {
    var green = 0x5dbb9f, green2 = 0x4aa58b, ped = 0xcdbb99, flame = 0xf7c531, pts = [], i, a;
    k.glow(flame, 0.6);
    for (i = 0; i < 22; i++) { var r = i % 2 ? 1.9 : 2.7; a = i * PI / 11; pts.push([Math.cos(a) * r, Math.sin(a) * r]); }
    k.ext(0xa9a08c, pts, 0.8, 0, 0.4, 0, -PI / 2);
    k.pyr(ped, 2.6, 2.6, 0.8, 0, 0.8, 0, 0.85);
    k.pyr(ped, 1.9, 1.9, 2.6, 0, 1.6, 0, 0.8);
    k.box(ped, 1.8, 0.3, 1.8, 0, 4.2, 0);
    k.cyl(green, 0.42, 0.82, 3.2, 0, 4.5, 0, 8);
    k.sph(green, 0.55, 0, 7.5, 0, 1.15, 0.7, 0.8);
    k.sph(green, 0.37, 0, 8.25, 0.05);
    k.cyl(green2, 0.4, 0.4, 0.13, 0, 8.42, 0.05, 8);
    for (i = 0; i < 7; i++) {
      a = (20 + i * 140 / 6) * PI / 180;
      var dx = Math.cos(a), dy = Math.sin(a) * 0.9 + 0.2;
      k.tube(green, 0.08, 0.01, [dx * 0.3, 8.42 + dy * 0.25, 0], [dx * 1.0, 8.42 + dy * 0.95, -0.1], 4);
    }
    k.tube(green, 0.2, 0.15, [-0.5, 7.5, 0], [-0.95, 9.25, 0.1], 6);
    k.cyl(green2, 0.26, 0.1, 0.4, -0.95, 9.2, 0.1, 6);
    k.ico(flame, 0.3, -0.95, 9.85, 0.1, 0.8, 1.4, 0.8);
    k.tube(green, 0.2, 0.16, [0.5, 7.4, 0], [0.65, 6.5, 0.45], 6);
    k.box(green2, 0.55, 0.8, 0.16, 0.62, 6.3, 0.55, 0.3, -0.2);
    return k.done();
  });

  def('goldenGate', 'גשר שער הזהב', 'Golden Gate Bridge', function (k) {
    var red = 0xd8452b, red2 = 0xb93a24, s, sz, i, y;
    k.box(WATER, 15, 0.12, 4.4, 0, 0, 0);
    k.box(red2, 14.6, 0.28, 1.2, 0, 1.95, 0);
    k.box(red, 14.6, 0.35, 1.55, 0, 2.2, 0);
    k.box(0x4a4a50, 14.6, 0.06, 1.1, 0, 2.55, 0);
    for (s = -1; s <= 1; s += 2) {
      k.box(0xcfc8b8, 1.3, 0.6, 2.5, s * 4, 0, 0);
      for (sz = -1; sz <= 1; sz += 2) k.box(red, 0.44, 6.9, 0.44, s * 4, 0.6, sz * 0.66);
      for (y = 3.6; y < 7.4; y += 1.2) k.box(red, 0.32, 0.36, 1.3, s * 4, y, 0);
    }
    function Y(x) { var ax = Math.abs(x); return ax <= 4 ? 2.95 + 4.55 * (x / 4) * (x / 4) : 7.5 - 4.85 * Math.pow((ax - 4) / 3.3, 0.9); }
    var X = [-7.3, -6.2, -5.1, -4, -3, -2, -1, 0, 1, 2, 3, 4, 5.1, 6.2, 7.3];
    for (sz = -1; sz <= 1; sz += 2) {
      for (i = 0; i < X.length - 1; i++) k.beam(red, 0.13, 0.13, [X[i], Y(X[i]), sz * 0.66], [X[i + 1], Y(X[i + 1]), sz * 0.66]);
      for (i = 1; i < X.length - 1; i++) if (Math.abs(X[i]) !== 4 && Y(X[i]) > 2.9) k.beam(red, 0.05, 0.05, [X[i], 2.5, sz * 0.66], [X[i], Y(X[i]), sz * 0.66]);
    }
    return k.done();
  });

  def('redBarnSilo', 'אסם אדום וסילו', 'Red barn and silo', function (k) {
    var red = 0xb5281e, roof = 0x5c6168, y;
    k.box(red, 4, 2.4, 5.2, 0, 0, 0);
    k.ext(red, [[-2, 0], [2, 0], [1.38, 1.1], [0, 1.75], [-1.38, 1.1]], 5.3, 0, 2.4, 0);
    k.ext(roof, [[-2.3, -0.08], [-1.6, 1.2], [0, 1.95], [1.6, 1.2], [2.3, -0.08], [2.05, -0.08], [1.4, 1.05], [0, 1.72], [-1.4, 1.05], [-2.05, -0.08]], 5.6, 0, 2.4, 0);
    k.box(WHITE, 1.6, 1.75, 0.08, 0, 0, 2.62);
    k.box(red, 1.36, 1.6, 0.1, 0, 0, 2.63);
    k.beam(WHITE, 0.12, 0.05, [-0.66, 0.05, 2.7], [0.66, 1.55, 2.7]).beam(WHITE, 0.12, 0.05, [0.66, 0.05, 2.7], [-0.66, 1.55, 2.7]);
    k.box(WHITE, 0.7, 0.7, 0.08, 0, 2.6, 2.63).box(DARK, 0.46, 0.46, 0.1, 0, 2.72, 2.64);
    k.box(WHITE, 0.12, 2.4, 0.12, -2.0, 0, 2.6).box(WHITE, 0.12, 2.4, 0.12, 2.0, 0, 2.6);
    k.cyl(0xd9dde1, 1.0, 1.0, 5.2, 3.3, 0, -0.8, 12);
    for (y = 1.3; y < 5; y += 1.3) k.cyl(0xa3abb3, 1.04, 1.04, 0.12, 3.3, y, -0.8, 12);
    k.dome(0x8f98a1, 1.06, 3.3, 5.2, -0.8, 0.8, 12, 3);
    k.cyl(0xe8c85a, 0.48, 0.48, 0.75, -2.5, 0.48, 1.9, 8, 0, 0, PI / 2);
    k.cyl(0xe8c85a, 0.48, 0.48, 0.75, -2.5, 0.48, 0.6, 8, 0, 0, PI / 2);
    return k.done();
  });

  def('mesaButte', 'צוק מסה', 'Monument Valley butte', function (k) {
    // steep talus apron, then a tall sheer banded shaft with a flat top; a thin spire beside it
    function col(base, h) {
      return function (x, y, z, i) {
        if (y < base) return i % 2 ? 0xe09a5a : 0xd68a4c;
        if (y > h - 0.12) return 0xd9743f;
        return Math.floor((y - base) / 0.75) % 2 ? 0x9c3d1c : 0xbf5229;
      };
    }
    k.cyl(0xe8b06c, 4.6, 4.9, 0.12, 0.9, 0, 0.2, 12);
    k.lathe(col(1.7, 6.2), [[3.2, 0.1], [2.7, 0.7], [2.15, 1.5], [2.1, 1.7], [1.85, 1.75], [1.85, 2.5], [1.8, 3.25], [1.8, 4.0], [1.75, 4.75], [1.75, 5.5], [1.7, 6.05], [1.45, 6.2], [0, 6.2]],
      0, 0, 0, 8, { jit: 0.07, seed: 6, sx: 1.3, sz: 0.95 });
    k.lathe(col(1.2, 5.0), [[1.35, 0.1], [0.85, 0.8], [0.5, 1.2], [0.48, 2.1], [0.46, 3.0], [0.44, 3.9], [0.4, 4.8], [0.3, 5.0], [0, 5.0]],
      4.3, 0, 0.7, 6, { jit: 0.07, seed: 9 });
    return k.done();
  });

  def('saguaro', 'קקטוס סגוארו', 'Saguaro cactus', function (k) {
    var g = 0x3f8f4a, g2 = 0x367f41, fl = 0xfff6e0;
    k.dome(0xe3c58a, 1.7, 0, 0, 0, 0.18, 10, 2);
    k.ico(0xb08a6a, 0.36, 1.05, 0.2, 0.6).ico(0x9a7658, 0.26, -0.9, 0.15, 0.8);
    k.cyl(g, 0.55, 0.6, 5.5, 0, 0.1, 0, 7);
    k.sph(g, 0.55, 0, 5.6, 0, 1, 1, 1, 7, 4);
    k.tube(g2, 0.38, 0.38, [0.3, 2.6, 0], [1.75, 2.6, 0], 7);
    k.sph(g2, 0.42, 1.75, 2.6, 0, 1, 1, 1, 7, 4);
    k.cyl(g2, 0.36, 0.38, 2.1, 1.75, 2.6, 0, 7);
    k.sph(g2, 0.36, 1.75, 4.7, 0, 1, 1, 1, 7, 4);
    k.tube(g2, 0.34, 0.34, [-0.3, 3.5, 0], [-1.55, 3.5, 0], 7);
    k.sph(g2, 0.38, -1.55, 3.5, 0, 1, 1, 1, 7, 4);
    k.cyl(g2, 0.32, 0.34, 1.5, -1.55, 3.5, 0, 7);
    k.sph(g2, 0.32, -1.55, 5.0, 0, 1, 1, 1, 7, 4);
    k.sph(fl, 0.2, 0.1, 6.18, 0.15, 1, 0.6, 1).sph(GOLD, 0.09, 0.1, 6.28, 0.15);
    k.sph(fl, 0.17, 1.75, 5.08, 0, 1, 0.6, 1).sph(GOLD, 0.08, 1.75, 5.16, 0);
    k.sph(0xe84a6f, 0.15, -1.55, 5.36, 0);
    return k.done();
  });

  def('oldFaithful', "גייזר אולד פיית'פול", 'Old Faithful geyser', function (k, THREE) {
    var waterC = 0xc4e6fb, i, NP = 7;
    k.glow(waterC, 0.35);

    k.lathe(function (x, y, z, n) { return y < 0.2 ? 0xe2a653 : (n % 2 ? 0xdcd6c6 : 0xcfc8b6); },
      [[3.4, 0], [2.6, 0.2], [1.6, 0.55], [0.9, 1.0], [0.5, 1.3], [0.3, 1.3], [0.15, 1.0], [0, 1.0]], 0, 0, 0, 12, { jit: 0.07, seed: 8 });
    k.cyl(0x4fc3e8, 0.6, 0.7, 0.24, 2.3, 0.05, 1.3, 8).cyl(0x4fc3e8, 0.4, 0.5, 0.2, -2.5, 0.05, -0.9, 7);
    // water jet: a spray cone that widens upwards
    var cg = new THREE.CylinderGeometry(0.62, 0.26, 1, 8); cg.translate(0, 0.5, 0);
    var col = k.live(k.mesh(waterC, cg)); col.position.y = 1.15;
    // steam: puffs spread along the upper part of the jet, growing and drifting downwind (+x)
    var puffs = [];
    for (i = 0; i < NP; i++) puffs.push(k.live(k.mesh(SNOW, new THREE.IcosahedronGeometry(1, 1))));
    function tick(t) {
      var e = 0.25 + 0.75 * (0.5 - 0.5 * Math.cos(2 * PI * (t + 2) / 8)), H = 4.6 * e;
      col.scale.set(0.6 + 0.4 * e, H, 0.6 + 0.4 * e);
      for (var j = 0; j < NP; j++) {
        var u = j / (NP - 1), w = 0.06 * Math.sin(t * 2.3 + j * 1.9);
        puffs[j].position.set((0.1 + 1.5 * u * u) * e * Math.cos(j * 2.4) * (j % 3 ? 1 : 0.4) + (0.9 * u * u) * e + w, 1.15 + H * (0.62 + 0.42 * u) + w, 0.55 * Math.sin(j * 2.4) * e + w);
        puffs[j].scale.setScalar((0.5 + 0.16 * Math.sin(j * 1.3)) * (0.45 + 0.55 * e));
        puffs[j].rotation.y = t * 0.5 + j;
      }
    }
    tick(2);              // full height while measuring
    var g = k.done(tick);
    tick(0);
    return g;
  });

  def('spaceNeedle', 'מחט החלל', 'Space Needle', function (k) {
    var W = 0xf1f1ec, org = 0xe8862e, win = 0x2b3a4a, tip = 0xe81c1c, i, a, c, s;
    k.glow(tip, 0.6);
    k.cyl(0xa9aeb2, 1.9, 2.0, 0.2, 0, 0, 0, 12);
    for (i = 0; i < 3; i++) {
      a = PI / 2 + i * 2 * PI / 3; c = Math.cos(a); s = Math.sin(a);
      k.tube(W, 0.24, 0.15, [c * 1.55, 0, s * 1.55], [c * 0.42, 4.6, s * 0.42], 5);
      k.tube(W, 0.15, 0.13, [c * 0.42, 4.6, s * 0.42], [c * 1.05, 7.25, s * 1.05], 5);
    }
    k.cyl(W, 0.22, 0.22, 7.3, 0, 0, 0, 6);
    k.cyl(W, 1.3, 1.3, 0.14, 0, 1.2, 0, 10).cyl(W, 0.55, 0.55, 0.16, 0, 4.5, 0, 8);
    k.lathe(function (x, y) { return y < 7.72 ? W : (y < 7.95 ? win : (y < 8.52 ? org : W)); },
      [[0.9, 7.1], [1.9, 7.5], [2.2, 7.75], [2.15, 7.95], [1.5, 8.2], [0.8, 8.5], [0.3, 8.6], [0, 8.6]], 0, 0, 0, 14);
    k.cyl(W, 0.03, 0.12, 2.0, 0, 8.6, 0, 5).sph(tip, 0.1, 0, 10.65, 0);
    return k.done();
  });

  def('capitolDome', 'כיפת הקפיטול', 'US Capitol', function (k) {
    var W = 0xf3f0e7, dm = 0xdfe3e8, base = 0xd9d4c7, win = 0x7b8794, i, s, a;
    k.box(base, 10, 0.6, 3.6, 0, 0, 0);
    k.box(base, 3.3, 0.6, 0.9, 0, 0, 2.0).box(base, 2.7, 0.3, 0.6, 0, 0, 2.6);
    k.box(W, 9.4, 1.6, 3.0, 0, 0.6, 0);
    k.box(base, 9.5, 0.14, 3.1, 0, 2.2, 0);
    k.box(W, 3.6, 2.0, 3.4, 0, 0.6, 0);
    for (i = 0; i < 6; i++) k.cyl(W, 0.11, 0.11, 1.5, -1.25 + i * 0.5, 0.6, 2.05, 6);
    k.box(W, 3.0, 0.2, 0.6, 0, 2.1, 1.95);
    k.prism(W, 3.0, 0.65, 0.6, 0, 2.3, 1.95);
    k.box(win, 0.5, 0.9, 0.06, 0, 0.6, 1.71);
    for (s = -1; s <= 1; s += 2) for (i = 0; i < 3; i++) k.box(win, 0.32, 0.75, 0.06, s * (2.4 + i * 0.85), 1.05, 1.51);
    k.cyl(W, 1.5, 1.5, 0.7, 0, 2.6, 0, 12);
    k.cyl(dm, 1.15, 1.15, 1.0, 0, 3.3, 0, 12);
    for (i = 0; i < 12; i++) { a = i * PI / 6; k.cyl(W, 0.08, 0.08, 1.0, Math.cos(a) * 1.38, 3.3, Math.sin(a) * 1.38, 5); }
    k.cyl(W, 1.5, 1.5, 0.15, 0, 4.3, 0, 12);
    k.cyl(W, 1.2, 1.2, 0.5, 0, 4.45, 0, 12);
    k.dome(dm, 1.2, 0, 4.95, 0, 1.25, 12, 4);
    k.cyl(W, 0.25, 0.25, 0.6, 0, 6.4, 0, 8);
    k.dome(dm, 0.27, 0, 7.0, 0, 1, 8, 2);
    k.cyl(0x7a7458, 0.05, 0.1, 0.55, 0, 7.22, 0, 4);
    return k.done();
  });

  def('coveredBridge', 'גשר מקורה', 'New England covered bridge', function (k) {
    var red = 0xa82a22, roof = 0x4a4f57, stone = 0x9a958c, s, x;
    k.box(WATER, 3.8, 0.1, 5.2, 0, 0, 0);
    k.box(0x6b4a33, 6.6, 0.25, 2.0, 0, 1.3, 0);
    k.box(0x2a211c, 6.2, 1.7, 1.7, 0, 1.55, 0);
    for (s = -1; s <= 1; s += 2) {
      k.box(stone, 1.6, 1.3, 2.6, s * 3.2, 0, 0);
      k.ext(0xb8a98f, [[0, 0], [s * 2.6, 0], [0, 1.42]], 2.0, s * 4.0, 0, 0);
      k.box(red, 6.4, 0.8, 0.12, 0, 1.55, s * 0.95);
      k.box(red, 6.4, 0.35, 0.12, 0, 2.95, s * 0.95);
      for (x = -3; x <= 3; x += 1) k.box(red, 0.16, 0.6, 0.12, x, 2.35, s * 0.95);
      k.box(red, 0.12, 1.75, 0.36, s * 3.2, 1.55, 0.83).box(red, 0.12, 1.75, 0.36, s * 3.2, 1.55, -0.83);
      k.box(red, 0.12, 0.3, 2.02, s * 3.2, 3.0, 0);
      k.prism(red, 2.0, 0.75, 0.06, s * 3.53, 3.3, 0, PI / 2);
      k.box(WHITE, 0.08, 0.12, 2.0, s * 3.56, 3.2, 0);
    }
    k.prism(roof, 2.5, 0.95, 7.0, 0, 3.3, 0, PI / 2);
    return k.done();
  });

  def('lighthouseNE', 'מגדלור', 'New England lighthouse', function (k, THREE) {
    var lamp = 0xffe680, hroof = 0xb5332a, y0 = 0.9;
    k.glow(lamp, 0.8);
    k.lathe(function (x, y, z, i) { return i % 3 === 0 ? 0x7d7d7a : 0x8f8f8b; },
      [[3.6, 0], [3.1, 0.5], [2.4, 0.9], [0, 1.0]], 0, 0, 0, 9, { jit: 0.1, seed: 11, sx: 1.2 });
    k.cyl(WHITE, 0.62, 0.98, 5, -1.3, y0, 0, 10);
    k.cyl(DARK, 0.92, 0.8, 0.16, -1.3, y0 + 5, 0, 10);
    k.cyl(lamp, 0.45, 0.45, 0.75, -1.3, y0 + 5.16, 0, 8);
    k.cone(DARK, 0.62, 0.65, -1.3, y0 + 5.91, 0, 8);
    k.sph(DARK, 0.09, -1.3, y0 + 6.6, 0);
    k.box(DARK, 0.4, 0.75, 0.1, -1.3, y0, 0.95).box(DARK, 0.18, 0.4, 0.1, -1.3, y0 + 2.2, 0.82).box(DARK, 0.18, 0.4, 0.1, -1.3, y0 + 3.7, 0.72);
    k.box(WHITE, 2.6, 1.4, 2.0, 1.5, y0, 0);
    k.prism(hroof, 2.3, 0.95, 2.9, 1.5, y0 + 1.4, 0, PI / 2);
    k.box(0x8a3b30, 0.32, 0.85, 0.32, 2.2, y0 + 1.75, -0.3);
    k.box(0x3a5a8a, 0.42, 0.85, 0.06, 1.5, y0, 1.01);
    k.box(0x39424e, 0.4, 0.42, 0.06, 0.7, y0 + 0.6, 1.01).box(0x39424e, 0.4, 0.42, 0.06, 2.3, y0 + 0.6, 1.01);
    k.box(WHITE, 1.0, 0.95, 1.0, -0.2, y0, 0);
    k.prism(hroof, 1.2, 0.4, 1.0, -0.2, y0 + 0.95, 0, PI / 2);
    var beam = k.live(k.mesh(SNOW, new THREE.BoxGeometry(0.22, 0.5, 1.0)));
    beam.position.set(-1.3, y0 + 5.55, 0);
    return k.done(function (t) { beam.rotation.y = t * 2; });
  });

  def('grizzlyBear', 'דוב גריזלי', 'Grizzly bear', function (k) {
    var br = 0x7a4a2a, br2 = 0x6a3e22, lt = 0xb8854f, s;
    k.lathe(0x8c8c88, [[1.9, 0], [1.6, 0.4], [0, 0.5]], 0, 0, 0, 7, { jit: 0.1, seed: 12 });
    for (s = -1; s <= 1; s += 2) {
      k.cyl(br2, 0.5, 0.56, 1.6, s * 0.6, 0.4, 0, 7);
      k.sph(br2, 0.45, s * 0.62, 0.62, 0.5, 1, 0.6, 1.3);
      k.tube(br2, 0.44, 0.32, [s * 0.95, 4.0, 0.2], [s * 1.7, 4.9, 1.05], 6);
      k.ico(br2, 0.4, s * 1.75, 5.0, 1.15);
      k.sph(br, 0.26, s * 0.56, 5.78, 0.2);
      k.sph(DARK, 0.085, s * 0.3, 5.32, 1.06);
    }
    k.ico(br, 1.25, 0, 3.0, 0, 1, 1.45, 0.95, 1);
    k.ico(lt, 0.9, 0, 2.8, 0.75, 0.9, 1.3, 0.6, 1);
    k.ico(br, 0.8, 0, 5.1, 0.35, 1, 0.95, 1, 1);
    k.cyl(lt, 0.28, 0.4, 0.6, 0, 4.95, 0.95, 7, PI / 2);
    k.sph(DARK, 0.15, 0, 5.08, 1.56);
    k.box(0x8a1c1c, 0.3, 0.12, 0.1, 0, 4.74, 1.46);
    k.sph(br2, 0.26, 0, 1.6, -1.15);
    return k.done();
  });

  /* ============================================================ Canada */

  def('cnTower', 'מגדל סי-אן', 'CN Tower', function (k) {
    var grey = 0xbfc4c9, W = 0xf4f6f8, win = 0x2b3a4a, tip = 0xe81c1c;
    k.glow(tip, 0.6);
    k.cyl(0x8f98a1, 1.6, 1.7, 0.3, 0, 0, 0, 10);
    k.cyl(grey, 0.3, 1.0, 7.4, 0, 0.3, 0, 3);
    k.cyl(0xaab0b6, 0.27, 0.5, 7.4, 0, 0.3, 0, 6);
    k.lathe(function (x, y) { return y < 7.72 ? W : (y < 8.0 ? win : (y < 8.28 ? RED : grey)); },
      [[0.3, 7.2], [1.05, 7.5], [1.2, 7.75], [1.15, 8.05], [0.8, 8.3], [0.55, 8.4], [0.5, 8.9], [0.3, 9.0]], 0, 0, 0, 12);
    k.cyl(grey, 0.22, 0.3, 1.6, 0, 9.0, 0, 6);
    k.cyl(W, 0.38, 0.38, 0.35, 0, 10.0, 0, 8);
    k.cyl(W, 0.04, 0.16, 3.6, 0, 10.6, 0, 5);
    k.sph(tip, 0.09, 0, 14.25, 0);
    return k.done();
  });

  def('totemPole', 'עמוד טוטם', 'Totem pole', function (k) {
    var cedar = 0x9a5a2e, red = 0xc9302a, teal = 0x1e8f8a, blk = 0x1f1f24, yel = 0xf2c230, s, i,
        C = [cedar, teal, red, blk], Hh = 1.9;
    for (i = 0; i < 4; i++) {
      var y = i * Hh;
      k.cyl(C[i], 0.75, 0.75, Hh, 0, y, 0, 10);
      k.cyl(i === 3 ? red : blk, 0.82, 0.82, 0.12, 0, y, 0, 10);
      for (s = -1; s <= 1; s += 2) {
        k.cyl(WHITE, 0.24, 0.24, 0.1, s * 0.32, y + 1.25, 0.69, 8, PI / 2);
        k.cyl(i === 3 ? red : blk, 0.11, 0.11, 0.06, s * 0.32, y + 1.25, 0.78, 6, PI / 2);
      }
      k.box(i === 0 ? blk : (i === 3 ? red : blk), 1.15, 0.13, 0.2, 0, y + 1.55, 0.66);
    }
    // bear: teeth and nose
    k.box(red, 0.95, 0.34, 0.18, 0, 0.38, 0.68).box(WHITE, 0.75, 0.12, 0.2, 0, 0.5, 0.69);
    k.box(blk, 0.3, 0.3, 0.3, 0, 0.85, 0.72);
    // raven: long beak
    k.cone(blk, 0.3, 1.0, 0, 1.9 + 0.95, 0.6, 5, PI / 2 + 0.5);
    k.box(yel, 0.9, 0.16, 0.14, 0, 1.9 + 0.3, 0.7);
    // face
    k.box(WHITE, 0.9, 0.3, 0.16, 0, 3.8 + 0.4, 0.68).box(blk, 0.7, 0.08, 0.18, 0, 3.8 + 0.4, 0.69);
    k.box(yel, 0.3, 0.34, 0.26, 0, 3.8 + 0.82, 0.72);
    // thunderbird
    k.cone(yel, 0.28, 0.85, 0, 5.7 + 0.95, 0.62, 5, PI / 2 + 0.6);
    for (s = -1; s <= 1; s += 2) {
      k.ext(red, [[0, 0], [s * 2.0, 0.45], [s * 2.25, 1.45], [0, 1.15]], 0.2, s * 0.6, 5.85, 0);
      k.ext(teal, [[s * 0.7, 0.12], [s * 1.0, 0.18], [s * 1.0, 1.32], [s * 0.7, 1.28]], 0.26, s * 0.6, 5.85, 0);
      k.ext(WHITE, [[s * 1.4, 0.26], [s * 1.65, 0.31], [s * 1.75, 1.42], [s * 1.45, 1.38]], 0.26, s * 0.6, 5.85, 0);
      k.cone(blk, 0.2, 0.55, s * 0.4, 7.6, 0, 5);
    }
    k.cyl(red, 0.82, 0.82, 0.12, 0, 7.55, 0, 10);
    return k.done();
  });

  def('inukshuk', 'אינוקשוק', 'Inukshuk', function (k) {
    var g1 = 0x8f9499, g2 = 0xa6abb0, g3 = 0x777c82, sn = 0xf6f9fb;
    k.dome(sn, 2.6, 0, 0, 0, 0.1, 10, 2);
    k.box(g1, 0.9, 1.7, 0.9, -0.85, 0.15, 0, 0.1);
    k.box(g2, 0.95, 1.6, 0.85, 0.85, 0.15, 0, -0.15);
    k.box(g3, 3.0, 0.5, 1.1, 0, 1.8, 0, 0.05);
    k.box(g1, 1.5, 1.0, 0.95, 0, 2.3, 0, -0.1);
    k.box(g2, 4.4, 0.45, 1.0, 0, 3.3, 0, 0.04, 0, 0.02);
    k.box(g3, 0.9, 0.45, 0.8, 0, 3.75, 0, 0.2);
    k.box(g1, 1.25, 0.7, 0.9, 0, 4.2, 0, -0.1);
    k.box(sn, 1.0, 0.09, 0.8, -1.6, 3.75, 0, 0.04).box(sn, 1.0, 0.09, 0.8, 1.6, 3.78, 0, 0.04).box(sn, 1.0, 0.09, 0.75, 0, 4.9, 0, -0.1);
    return k.done();
  });

  def('mapleTree', 'עץ מייפל', 'Red maple tree', function (k) {
    var bark = 0x5a3a26, r1 = 0xd4281c, r2 = 0xb81d13, o1 = 0xe85d1f, o2 = 0xf07a1a, yl = 0xf2b01e, rnd = rng(3), i;
    k.tube(bark, 0.55, 0.35, [0, 0, 0], [0, 2.8, 0], 7);
    k.tube(bark, 0.2, 0.1, [0, 1.9, 0], [1.3, 3.0, 0.3], 5).tube(bark, 0.2, 0.1, [0, 2.0, 0], [-1.3, 3.1, -0.2], 5);
    var B = [[0, 4.6, 0, 2.1, r1], [1.6, 3.9, 0.4, 1.5, o1], [-1.6, 4.0, -0.3, 1.5, r2], [0.2, 4.0, 1.5, 1.4, o2],
             [-0.2, 4.1, -1.5, 1.4, r1], [0, 6.0, 0, 1.5, o1], [1.0, 5.4, -0.9, 1.2, yl]];
    for (i = 0; i < B.length; i++) k.ico(B[i][4], B[i][3], B[i][0], B[i][1], B[i][2], 1, 1, 1, 1, i * 0.7);
    for (i = 0; i < 9; i++) {
      var a = rnd() * 2 * PI, r = 1 + rnd() * 2;
      k.cyl(i % 3 ? r1 : o2, 0.2, 0.2, 0.04, Math.cos(a) * r, 0, Math.sin(a) * r, 5);
    }
    return k.done();
  });

  def('logCabinCanoe', 'בקתת עץ וקאנו', 'Log cabin with canoe', function (k, THREE) {
    var log = 0x9a6638, logd = 0x7a4c28, roof = 0x3e5c76, lampC = 0xffe08a, canoe = 0xd0302a, j, s;
    k.glow(lampC, 0.6);
    k.box(logd, 4.0, 2.3, 2.8, 0, 0, 0);
    for (j = 0; j < 5; j++) for (s = -1; s <= 1; s += 2) {
      k.tube(log, 0.22, 0.22, [-2.45, 0.22 + j * 0.44, s * 1.5], [2.45, 0.22 + j * 0.44, s * 1.5], 6);
      k.tube(j % 2 ? log : logd, 0.22, 0.22, [s * 2.1, 0.44 + j * 0.44, -1.85], [s * 2.1, 0.44 + j * 0.44, 1.85], 6);
    }
    k.prism(roof, 4.1, 1.7, 5.1, 0, 2.3, 0, PI / 2);
    for (s = -1; s <= 1; s += 2) k.prism(log, 3.2, 1.3, 0.1, s * 2.57, 2.38, 0, PI / 2);
    k.box(0x9a958c, 0.65, 1.9, 0.65, 1.3, 2.5, -0.8).box(0x7d7872, 0.75, 0.15, 0.75, 1.3, 4.4, -0.8);
    k.box(0x4a2f1c, 0.85, 1.55, 0.1, -0.7, 0, 1.74);
    k.box(WHITE, 0.95, 0.85, 0.08, 1.0, 0.8, 1.73).box(lampC, 0.75, 0.65, 0.1, 1.0, 0.9, 1.74);
    // canoe
    k.add(canoe, new THREE.SphereGeometry(1, 8, 3, 0, 2 * PI, PI / 2, PI / 2), 0.5, 0.48, 3.1, 0, 0.22, 0, 2.3, 0.48, 0.52);
    var deck = new THREE.CylinderGeometry(1, 1, 0.04, 8);
    k.add(0xe8c58a, deck, 0.5, 0.45, 3.1, 0, 0.22, 0, 1.85, 1, 0.34);
    var p1 = R(-0.8, 0, 0.22), p2 = R(0.8, 0, 0.22);
    k.box(0x7a4c28, 0.18, 0.08, 0.85, 0.5 + p1[0], 0.44, 3.1 + p1[1], 0.22).box(0x7a4c28, 0.18, 0.08, 0.85, 0.5 + p2[0], 0.44, 3.1 + p2[1], 0.22);
    k.beam(0xe8c58a, 0.1, 0.05, [-1.2, 0.56, 3.5], [1.1, 0.6, 2.75]);
    return k.done();
  });

  /* ============================================================ South America */

  def('christRedeemer', 'ישו הגואל', 'Christ the Redeemer', function (k) {
    var c = 0xece8dc, s;
    k.lathe(function (x, y, z, i) { return y > 3.2 ? 0x8d8a80 : (i % 2 ? 0x3f8a4f : 0x357a45); },
      [[3.0, 0], [2.5, 1.2], [1.7, 2.4], [1.0, 3.3], [0.6, 3.7], [0, 3.8]], 0, 0, 0, 9, { jit: 0.1, seed: 13 });
    k.box(0xa9a598, 1.0, 1.0, 1.0, 0, 3.5, 0);
    k.cyl(c, 0.36, 0.56, 3.0, 0, 4.5, 0, 8);
    k.sph(c, 0.4, 0, 7.3, 0, 1.3, 0.6, 0.8);
    for (s = -1; s <= 1; s += 2) {
      k.box(c, 2.1, 0.46, 0.42, s * 1.3, 6.85, 0);
      k.box(c, 1.3, 0.4, 0.3, s * 1.2, 6.5, 0);
      k.box(c, 0.36, 0.2, 0.3, s * 2.5, 7.0, 0);
    }
    k.sph(c, 0.34, 0, 7.9, 0.05);
    return k.done();
  });

  def('moai', 'מואי', 'Moai', function (k) {
    var st = 0x837d72, st2 = 0x6f695f, dk = 0x3f3b35, red = 0xa8462f, s;
    k.box(0x5f5a52, 3.4, 0.4, 2.4, 0, 0, 0);
    k.pyr(st, 2.4, 1.6, 2.0, 0, 0.4, 0, 0.85);
    k.box(st, 1.75, 2.8, 1.6, 0, 2.3, 0);
    k.box(st2, 1.9, 0.42, 0.5, 0, 4.2, 0.7);
    k.box(st, 0.44, 1.3, 0.5, 0, 3.0, 0.85).box(st, 0.66, 0.34, 0.5, 0, 3.0, 0.92);
    k.box(st2, 0.95, 0.2, 0.28, 0, 2.6, 0.75);
    k.box(st, 1.2, 0.3, 0.3, 0, 2.3, 0.72);
    for (s = -1; s <= 1; s += 2) {
      k.box(dk, 0.52, 0.36, 0.1, s * 0.5, 3.86, 0.78);
      k.box(st2, 0.22, 1.5, 0.5, s * 0.98, 3.0, 0);
      k.box(st2, 0.3, 1.4, 0.5, s * 1.12, 0.8, 0.25);
    }
    k.cyl(red, 0.82, 0.88, 0.8, 0, 5.1, 0, 8).cyl(red, 0.4, 0.46, 0.3, 0, 5.9, 0, 8);
    return k.done();
  });

  def('llama', 'למה', 'Llama', function (k, THREE) {
    var wool = 0xf3ead8, face = 0xd9c3a0, dark = 0x6b4a33, pink = 0xff5fa2, sx, sz, i,
        bands = [[0xd62839, 1.5, 0], [0xf6c02c, 0.22, -0.42], [0x1aa39a, 0.22, 0.42], [0xff5fa2, 0.14, 0]];
    for (sx = -1; sx <= 1; sx += 2) {
      for (sz = -1; sz <= 1; sz += 2) {
        k.cyl(wool, 0.22, 0.26, 1.8, sx * 0.45, 0, sz * 0.9, 6);
        k.cyl(dark, 0.27, 0.27, 0.2, sx * 0.45, 0, sz * 0.9, 6);
      }
      k.cone(wool, 0.14, 0.65, sx * 0.25, 5.15, 1.5, 5);
      k.sph(pink, 0.13, sx * 0.42, 5.2, 1.5);
      k.sph(DARK, 0.075, sx * 0.34, 4.95, 2.0);
    }
    k.ico(wool, 1, 0, 2.4, 0, 0.95, 0.9, 1.6, 1);
    k.tube(wool, 0.52, 0.38, [0, 2.6, 1.1], [0, 4.6, 1.6], 7);
    k.ico(wool, 0.5, 0, 4.8, 1.7, 1, 1, 1.1, 1);
    k.cyl(face, 0.2, 0.27, 0.55, 0, 4.65, 2.1, 6, PI / 2);
    k.box(dark, 0.18, 0.09, 0.06, 0, 4.72, 2.64);
    k.ico(wool, 0.32, 0, 2.8, -1.65);
    for (i = 0; i < bands.length; i++) {
      var g = new THREE.CylinderGeometry(1, 1, bands[i][1], 10); g.rotateX(PI / 2);
      var grow = i === 0 ? 0 : (i === 3 ? 0.05 : 0.03);
      k.add(bands[i][0], g, 0, 2.42, bands[i][2], 0, 0, 0, 0.95 + grow, 0.9 + grow, 1);
    }
    return k.done();
  });

  def('machuPicchu', "מאצ'ו פיצ'ו", 'Machu Picchu', function (k) {
    var stone = 0xb3aa95, hs = 0x9a917c, th = 0xc79a4b, i,
        peak = function (x, y, z, n) { return y > 4.9 ? 0x8d8a80 : (n % 2 ? 0x3f8a4f : 0x347a43); },
        peak2 = function (x, y, z, n) { return n % 2 ? 0x3f8a4f : 0x347a43; };
    k.lathe(peak, [[2.7, 0], [2.3, 1.5], [1.7, 3.2], [1.0, 4.8], [0.45, 5.7], [0, 6.0]], 0.6, 0, -3.0, 8, { jit: 0.12, seed: 14 });
    k.lathe(peak2, [[1.9, 0], [1.4, 1.3], [0.7, 2.8], [0, 3.5]], -2.9, 0, -2.6, 7, { jit: 0.12, seed: 15 });
    k.box(stone, 6.6, 2.7, 2.2, 0, 0, -1.6).box(GRASS2, 6.5, 0.1, 2.1, 0, 2.7, -1.6);
    var Hh = [2.2, 1.7, 1.2, 0.7], Ww = [7.0, 7.6, 8.2, 8.8];
    for (i = 0; i < 4; i++) {
      k.box(i % 2 ? 0xa59c87 : stone, Ww[i], Hh[i], 1.2, 0, 0, -0.1 + i * 1.2);
      k.box(i % 2 ? GRASS : GRASS2, Ww[i] - 0.12, 0.1, 1.1, 0, Hh[i], -0.1 + i * 1.2);
    }
    function hut(x, y, z) {
      k.box(hs, 0.9, 0.55, 0.7, x, y, z);
      k.prism(th, 0.85, 0.5, 1.05, x, y + 0.55, z, PI / 2);
      k.box(DARK, 0.22, 0.34, 0.05, x, y, z + 0.35);
    }
    hut(-2.1, 2.8, -1.3); hut(-0.5, 2.8, -1.0); hut(2.2, 2.8, -1.2);
    hut(-2.6, 2.3, -0.05); hut(2.8, 2.3, -0.05); hut(0.6, 1.8, 1.15); hut(-1.8, 1.3, 2.35);
    return k.done();
  });

  /* ============================================================ Australia, New Zealand & Southern Africa */

  def('sydneyOpera', 'בית האופרה של סידני', 'Sydney Opera House', function (k, THREE) {
    var W = 0xfbf8f0, glass = 0x5b4636;
    k.box(0xd8c7ad, 9.8, 0.5, 5.2, -0.2, 0, 0);
    k.box(0xc9b89e, 2.2, 0.25, 5.8, -4.2, 0, 0);
    // pointed (ogive) half shell: quarter sphere with the radius re-profiled
    function ogive(g) {
      var P = g.attributes.position, i;
      for (i = 0; i < P.count; i++) {
        var y = P.getY(i), r = Math.sqrt(Math.max(1 - y * y, 1e-6)), f = y > 0.999 ? 0 : Math.pow(1 - y, 0.62) / r;
        P.setXYZ(i, P.getX(i) * f, y, P.getZ(i) * f);
      }
      return g;
    }
    // dir = +1: opens towards +X
    function shell(r, x, z, dir) {
      var g = ogive(new THREE.SphereGeometry(1, 6, 4, 0, PI, 0, PI / 2));
      g.scale(0.56 * r, 1.55 * r, 1.05 * r); g.rotateX(-0.24);
      k.add(W, g, x, 0.5 - r * 0.22, z, 0, dir > 0 ? -PI / 2 : PI / 2, 0);
      var c = new THREE.BufferGeometry(), a = [], i, Y = [0, 0.3827, 0.7071, 0.9239, 1];
      for (i = 0; i < 4; i++) {          // glass wall following the same profile, facing -Z
        var w0 = Math.pow(1 - Y[i], 0.62) * 0.53 * r, w1 = Math.pow(1 - Y[i + 1], 0.62) * 0.53 * r, y0 = Y[i] * 1.5 * r, y1 = Y[i + 1] * 1.5 * r;
        a.push(-w0, y0, 0.03, -w1, y1, 0.03, w1, y1, 0.03, -w0, y0, 0.03, w1, y1, 0.03, w0, y0, 0.03);
      }
      c.setAttribute('position', new THREE.BufferAttribute(new Float32Array(a), 3));
      c.rotateX(-0.24);
      k.add(glass, c, x, 0.5 - r * 0.22, z, 0, dir > 0 ? -PI / 2 : PI / 2, 0);
    }
    function hall(z, s, dx) {
      shell(1.5 * s, 3.9 + dx, z, 1);
      shell(2.4 * s, 2.5 + dx, z, 1);
      shell(1.8 * s, 0.2 + dx, z, 1);
      shell(1.6 * s, -3.4 + dx, z, -1);
    }
    hall(1.25, 1, 0);
    hall(-1.3, 0.86, -0.4);
    shell(0.9, -4.9, 0, -1);
    shell(0.9, -3.0, 0, 1);
    return k.done();
  });

  def('uluru', 'אולורו', 'Uluru', function (k) {
    var i, a;
    k.lathe(function (x, y, z, n) {
      if (y > 1.9) return 0xd0673d;
      var h = hash(n, 3, 7, 1);
      return h < 0.33 ? 0xb04524 : (h < 0.66 ? 0xc1502e : 0xcb5c36);
    }, [[6, 0], [5.6, 0.6], [5.2, 1.3], [4.4, 1.75], [2.6, 1.98], [0, 2.05]], 0, 0, 0, 14, { jit: 0.07, seed: 16, sz: 0.58 });
    for (i = 0; i < 7; i++) {
      a = i * 0.9 + 0.3;
      k.ico(i % 2 ? 0x7f9a4a : 0x93a856, 0.28, Math.cos(a) * 6.5, 0.12, Math.sin(a) * 3.9, 1, 0.7, 1);
    }
    return k.done();
  });

  def('kiwiBird', 'ציפור קיווי', 'Kiwi bird', function (k) {
    var br = 0x7a5638, br2 = 0x8a6644, beak = 0xeedcb0, leg = 0xc9a070, s, d;
    k.ico(br, 1.5, 0, 2.3, 0, 1, 1, 1.25, 1);
    k.ico(br2, 1.15, 0, 1.85, 0.35, 1, 0.9, 1.2, 1);
    k.ico(br, 0.72, 0, 3.3, 1.7, 1, 1, 1, 1);
    k.tube(beak, 0.14, 0.03, [0, 3.2, 2.2], [0, 1.5, 3.7], 5);
    for (s = -1; s <= 1; s += 2) {
      k.sph(DARK, 0.1, s * 0.47, 3.5, 2.15);
      k.cyl(leg, 0.17, 0.19, 1.1, s * 0.55, 0, 0.1, 6);
      for (d = -1; d <= 1; d++) k.tube(leg, 0.1, 0.05, [s * 0.55, 0.09, 0.1], [s * 0.55 + d * 0.38, 0.06, 0.95], 4);
    }
    return k.done();
  });

  def('kangaroo', 'קנגורו', 'Kangaroo', function (k, THREE) {
    var c = 0xc8834a, c2 = 0xb57440, lt = 0xf0d9b5, dk = 0x3a2a1e, s, g;
    k.tube(c2, 0.42, 0.1, [0, 1.3, -0.7], [0, 0.15, -3.2], 6);
    for (s = -1; s <= 1; s += 2) {
      k.box(c2, 0.36, 0.24, 1.7, s * 0.62, 0, 0.35);
      k.tube(c2, 0.2, 0.26, [s * 0.62, 0.2, -0.3], [s * 0.66, 1.15, 0.3], 6);
      k.ico(c2, 0.62, s * 0.7, 1.5, -0.1, 0.7, 1.1, 1.15, 1);
      k.tube(c2, 0.15, 0.1, [s * 0.58, 3.5, 0.7], [s * 0.45, 2.95, 1.45], 5);
      k.cone(c, 0.16, 0.8, s * 0.26, 4.85, 0.8, 5, 0, 0, -s * 0.25);
      k.sph(dk, 0.075, s * 0.31, 4.7, 1.3);
      k.cone(c, 0.07, 0.3, s * 0.13, 2.52, 1.15, 4);
    }
    g = new THREE.IcosahedronGeometry(1, 1); g.scale(0.85, 1.6, 0.95); g.rotateX(0.35);
    k.add(c, g, 0, 2.6, 0.1);
    g = new THREE.IcosahedronGeometry(1, 1); g.scale(0.6, 1.2, 0.6); g.rotateX(0.35);
    k.add(lt, g, 0, 2.5, 0.52);
    k.ico(c, 0.48, 0, 4.55, 1.0, 0.85, 0.9, 1.2, 1);
    k.cyl(c, 0.17, 0.26, 0.5, 0, 4.45, 1.45, 6, PI / 2);
    k.sph(dk, 0.11, 0, 4.5, 1.97);
    k.sph(c, 0.26, 0, 2.35, 1.15);
    return k.done();
  });

  def('tableMountain', 'הר השולחן', 'Table Mountain', function (k, THREE) {
    // long flat-topped massif: green skirt, tall sheer striped sandstone cliff, level pale top;
    // pointed Devil's Peak on the left, red cable car running up the front
    var car = 0xe02d2d, TOP = 4.7, a = [2.6, 0.75, 4.6], b = [1.0, TOP + 0.45, 2.35], i;
    var cl1 = 0xc9b79a, cl2 = 0xa8977c, g1 = 0x5fa052, g2 = 0x4f8f47, topC = 0xdcd3b4;
    k.lathe(function (x, y, z, n) {
      if (y < 1.55) return n % 2 ? g1 : g2;
      if (y > TOP - 0.2) return topC;
      return (Math.floor((Math.atan2(z, x) + PI) / (2 * PI / 16)) % 2) ? cl1 : cl2;
    }, [[6, 0], [5.6, 0.6], [5.15, 1.5], [5.0, 1.6], [4.95, 2.6], [4.9, 3.6], [4.85, TOP - 0.1], [4.6, TOP], [0, TOP]],
      0, 0, 0, 16, { jit: 0.035, seed: 17, sx: 1.12, sz: 0.62 });
    // fynbos patches on the plateau
    for (i = 0; i < 5; i++) k.cyl(0x8fae62, 0.5 + 0.2 * (i % 2), 0.6 + 0.2 * (i % 2), 0.08, -3.6 + i * 1.75, TOP + 0.02, (i % 2 ? -0.8 : 0.6), 6);
    // Devil's Peak
    k.lathe(function (x, y, z, n) { return y > 1.9 ? (n % 2 ? cl1 : cl2) : (n % 2 ? g1 : g2); },
      [[2.3, 0], [1.6, 1.1], [0.95, 2.2], [0.4, 3.2], [0, 3.7]], -6.9, 0, 0.5, 8, { jit: 0.08, seed: 18 });
    // cable car stations, cable and cabin
    k.box(WHITE, 1.1, 0.75, 1.0, a[0], 0, a[2]).box(RED, 1.25, 0.16, 1.15, a[0], 0.75, a[2]);
    k.box(WHITE, 1.1, 0.6, 0.9, 1.0, TOP, 1.9).box(RED, 1.25, 0.16, 1.05, 1.0, TOP + 0.6, 1.9);
    k.tube(DARK, 0.05, 0.05, a, b, 4);
    var cab = k.live(k.mesh(car, new THREE.CylinderGeometry(0.42, 0.42, 0.6, 8)));
    function tick(t) {
      var u = 0.5 + 0.36 * Math.sin(t * 0.4 + 0.6);
      cab.position.set(a[0] + (b[0] - a[0]) * u, a[1] + (b[1] - a[1]) * u - 0.36, a[2] + (b[2] - a[2]) * u);
    }
    tick(0);
    return k.done(tick);
  });
})();
