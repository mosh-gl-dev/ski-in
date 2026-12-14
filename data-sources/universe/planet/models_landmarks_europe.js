/* SKI_MODELS - European landmark library (three.js r128, global THREE, no addons).
 * Every entry: SKI_MODELS.<name>(THREE) -> THREE.Group, +Y up, base on y = 0, centred in x/z,
 * largest dimension exactly 1 (measured in the rest pose), front = +Z.
 * Moving models expose group.userData.tick(tSeconds).
 * Lambert in r128 shades per vertex, so the flat look comes from non-indexed geometry with face normals. */
(function () {
  'use strict';
  var SM = window.SKI_MODELS = window.SKI_MODELS || {};
  var PI = Math.PI;

  var C = {
    white: 0xf5f2ea, cream: 0xf1e0b5, stone: 0xdbcca8, stone2: 0xcbbf9f, stone3: 0xb9a988,
    sand: 0xc9a45c, sandD: 0x9c7a3a, sandL: 0xe6d7a8, marble: 0xf3eee0, marble2: 0xe0d5bb,
    grey: 0xa3a39c, grey2: 0x8b8d8a, dgrey: 0x5a5f68, slate: 0x46505e, slateB: 0x4a6390,
    red: 0xd4352b, dred: 0x9a2d26, roof: 0xc4532f, brick: 0xb5553c, falu: 0xb5372d, maroon: 0x8b3a32,
    green: 0x4f9d4b, dgreen: 0x2f6e3c, grass: 0x86c25c, mgreen: 0x4f7f66, copper: 0x58b394,
    gold: { c: 0xeda71c, e: 0x3a2400 }, wood: 0x9a6436, wood2: 0xb98450, dwood: 0x5e3d24, tar: 0x4a3020,
    blue: 0x2f6fc0, sky: 0x7ec0ea, bblue: 0x3c8fd0, water: { c: 0x3fa9dc, o: 0.9 }, turq: { c: 0x3fc1b0, o: 0.9 },
    black: 0x26262b, yellow: 0xf6d743, glass: { c: 0xffe680, e: 0x705000 }, pink: 0xee7fa2,
    steel: { c: 0xcdd8e2, e: 0x1a2026 }, iron: 0x8b6b4a, iron2: 0x5f4a36, shadow: 0x4a4038, shadowB: 0x3d4a5c,
    gothic: 0x6f675d, lead: 0x66777a, ochre: 0xb98a52, spray: 0xe8f6fc, thatch: 0x5e4630
  };

  /* ---------- tiny builder: collects transformed geometries per colour and merges them ---------- */
  function K(T, mats) {
    mats = mats || {};
    var bins = {}, k;
    var M = new T.Matrix4(), Q = new T.Quaternion(), E = new T.Euler(), P = new T.Vector3(), S = new T.Vector3();
    var UP = new T.Vector3(0, 1, 0);

    function push(c, g) {
      var key = typeof c === 'number' ? 'n' + c : JSON.stringify(c);
      (bins[key] || (bins[key] = { c: c, a: [] })).a.push(g.attributes.position.array);
      return k;
    }
    function add(c, g, x, y, z, ry, rx, rz, sx, sy, sz) {
      if (g.index) g = g.toNonIndexed();
      E.set(rx || 0, ry || 0, rz || 0, 'YXZ');
      M.compose(P.set(x || 0, y || 0, z || 0), Q.setFromEuler(E), S.set(sx || 1, sy || 1, sz || 1));
      g.applyMatrix4(M);
      return push(c, g);
    }
    function mat(key, c) {
      if (mats[key]) return mats[key];
      var m = new T.MeshLambertMaterial({ color: typeof c === 'number' ? c : c.c });
      m.flatShading = true; /* set after construction: r128 Lambert warns about the constructor parameter */
      if (c.e) m.emissive.setHex(c.e);
      if (c.o) { m.transparent = true; m.opacity = c.o; }
      return (mats[key] = m);
    }
    function poly(pts) {
      var s = new T.Shape();
      s.moveTo(pts[0][0], pts[0][1]);
      for (var i = 1; i < pts.length; i++) s.lineTo(pts[i][0], pts[i][1]);
      s.closePath();
      return s;
    }

    k = {
      add: add,
      sub: function () { return K(T, mats); },
      group: function () {
        var g = new T.Group();
        for (var key in bins) {
          var a = bins[key].a, n = 0, i, o = 0;
          for (i = 0; i < a.length; i++) n += a[i].length;
          var arr = new Float32Array(n);
          for (i = 0; i < a.length; i++) { arr.set(a[i], o); o += a[i].length; }
          var geo = new T.BufferGeometry();
          geo.setAttribute('position', new T.BufferAttribute(arr, 3));
          geo.computeVertexNormals();
          g.add(new T.Mesh(geo, mat(key, bins[key].c)));
        }
        return g;
      },
      box: function (c, w, h, d, x, y, z, ry, rx, rz) {
        return add(c, new T.BoxGeometry(w, h, d).translate(0, h / 2, 0), x, y, z, ry, rx, rz);
      },
      cyl: function (c, rt, rb, h, n, x, y, z, ry, rx, rz) {
        return add(c, new T.CylinderGeometry(rt, rb, h, n).translate(0, h / 2, 0), x, y, z, ry, rx, rz);
      },
      cone: function (c, r, h, n, x, y, z, ry) {
        return add(c, new T.ConeGeometry(r, h, n).translate(0, h / 2, 0), x, y, z, ry);
      },
      pyr: function (c, w, h, d, x, y, z, ry) {
        return add(c, new T.ConeGeometry(Math.SQRT1_2, h, 4).rotateY(PI / 4).translate(0, h / 2, 0), x, y, z, ry, 0, 0, w, 1, d);
      },
      /* triangular prism, ridge along Z (ry = PI/2 -> ridge along X, then w spans Z and d spans X) */
      gable: function (c, w, h, d, x, y, z, ry) {
        var a = w / 2, b = d / 2;
        var A = [-a, 0, -b], B = [a, 0, -b], Cc = [0, h, -b], D = [-a, 0, b], Ee = [a, 0, b], F = [0, h, b];
        var tri = [D, Ee, F, B, A, Cc, A, D, F, A, F, Cc, Ee, B, Cc, Ee, Cc, F, A, B, Ee, A, Ee, D];
        var arr = new Float32Array(tri.length * 3);
        for (var i = 0; i < tri.length; i++) arr.set(tri[i], i * 3);
        var g = new T.BufferGeometry();
        g.setAttribute('position', new T.BufferAttribute(arr, 3));
        return add(c, g, x, y, z, ry);
      },
      /* two roof slabs over a gable of width w / height h, ridge along Z before ry */
      roof2: function (c, w, h, d, x, y, z, ry, th, ov) {
        th = th || 0.12; ov = ov === undefined ? 0.2 : ov; ry = ry || 0;
        var a = Math.atan2(h, w / 2), L = Math.sqrt(w * w / 4 + h * h) + ov;
        for (var s = -1; s <= 1; s += 2) {
          var mx = s * (w / 4 + Math.cos(a) * ov / 2 + Math.sin(a) * th / 2);
          var my = h / 2 - Math.sin(a) * ov / 2 + Math.cos(a) * th / 2;
          add(c, new T.BoxGeometry(L, th, d), x + mx * Math.cos(ry), y + my, z - mx * Math.sin(ry), ry, 0, s < 0 ? a : -a);
        }
        return k;
      },
      sph: function (c, r, x, y, z, det) {
        return add(c, new T.IcosahedronGeometry(r, det || 0), x, y, z);
      },
      dome: function (c, r, h, n, x, y, z, ry) {
        return add(c, new T.SphereGeometry(r, n, 3, 0, 2 * PI, 0, PI / 2), x, y, z, ry, 0, 0, 1, h / r, 1);
      },
      /* profile [[r, y], ...] going upwards gives outward faces */
      lathe: function (c, pts, n, x, y, z, ry, p0, pl) {
        var v = [];
        for (var i = 0; i < pts.length; i++) v.push(new T.Vector2(pts[i][0], pts[i][1]));
        return add(c, new T.LatheGeometry(v, n, p0 || 0, pl === undefined ? 2 * PI : pl), x, y, z, ry);
      },
      onion: function (c, r, x, y, z, n) {
        var p = [[0.55, 0], [0.95, 0.35], [1.0, 0.7], [0.8, 1.1], [0.45, 1.45], [0.18, 1.75], [0.08, 2.1], [0.001, 2.5]];
        for (var i = 0; i < p.length; i++) p[i] = [p[i][0] * r, p[i][1] * r];
        return k.lathe(c, p, n || 8, x, y, z);
      },
      torus: function (c, R, r, rs, ts, x, y, z, ry, rx, rz) {
        return add(c, new T.TorusGeometry(R, r, rs, ts), x, y, z, ry, rx, rz);
      },
      /* polygon in x/y extruded along z (centred) */
      extr: function (c, pts, d, x, y, z, ry, rx, rz) {
        var g = new T.ExtrudeGeometry(poly(pts), { depth: d, bevelEnabled: false, curveSegments: 1 });
        return add(c, g.translate(0, 0, -d / 2), x, y, z, ry, rx, rz);
      },
      /* wall w x h, thickness d, with a centred opening aw wide, ah high; spring = height where the curve starts */
      arch: function (c, w, h, d, aw, ah, x, y, z, ry, spring) {
        var sp = spring === undefined ? ah - aw / 2 : spring, n = 6, pts = [[-w / 2, 0], [-aw / 2, 0]];
        for (var i = 0; i <= n; i++) {
          var a = PI - PI * i / n;
          pts.push([Math.cos(a) * aw / 2, sp + Math.sin(a) * (ah - sp)]);
        }
        pts.push([aw / 2, 0], [w / 2, 0], [w / 2, h], [-w / 2, h]);
        return k.extr(c, pts, d, x, y, z, ry);
      },
      /* flat panel facing +Z (window / door), optional round top */
      win: function (c, w, h, x, y, z, ry, round) {
        var a = w / 2, pts;
        if (round) {
          var s = h - a, q = a * 0.7071;
          pts = [[-a, 0], [a, 0], [a, s], [q, s + q], [0, h], [-q, s + q], [-a, s]];
        } else pts = [[-a, 0], [a, 0], [a, h], [-a, h]];
        return add(c, new T.ShapeGeometry(poly(pts), 1), x, y, z, ry);
      },
      beam: function (c, t, x1, y1, z1, x2, y2, z2) {
        var d = new T.Vector3(x2 - x1, y2 - y1, z2 - z1), len = d.length();
        var g = new T.BoxGeometry(t, len, t).toNonIndexed();
        Q.setFromUnitVectors(UP, d.normalize());
        g.applyMatrix4(M.compose(P.set((x1 + x2) / 2, (y1 + y2) / 2, (z1 + z2) / 2), Q, S.set(1, 1, 1)));
        return push(c, g);
      },
      cross: function (c, s, x, y, z) {
        k.box(c, s * 0.13, s, s * 0.13, x, y, z);
        return k.box(c, s * 0.6, s * 0.13, s * 0.13, x, y + s * 0.58, z);
      }
    };
    return k;
  }

  /* normalise: exact vertex bounds -> largest dimension 1, base on y = 0, centred in x/z */
  function fin(T, root, tick, ext) {
    root.updateMatrixWorld(true);
    var mn = [1e9, 1e9, 1e9], mx = [-1e9, -1e9, -1e9], v = new T.Vector3();
    root.traverse(function (o) {
      if (!o.isMesh) return;
      var p = o.geometry.attributes.position;
      for (var i = 0; i < p.count; i++) {
        v.fromBufferAttribute(p, i).applyMatrix4(o.matrixWorld);
        if (v.x < mn[0]) mn[0] = v.x; if (v.y < mn[1]) mn[1] = v.y; if (v.z < mn[2]) mn[2] = v.z;
        if (v.x > mx[0]) mx[0] = v.x; if (v.y > mx[1]) mx[1] = v.y; if (v.z > mx[2]) mx[2] = v.z;
      }
    });
    for (var e = 0; ext && e < ext.length; e++) {
      for (var c = 0; c < 3; c++) { if (ext[e][c] < mn[c]) mn[c] = ext[e][c]; if (ext[e][c] > mx[c]) mx[c] = ext[e][c]; }
    }
    var s = 1 / Math.max(mx[0] - mn[0], mx[1] - mn[1], mx[2] - mn[2]);
    var hold = new T.Group(), out = new T.Group();
    hold.add(root);
    hold.scale.setScalar(s);
    hold.position.set(-(mn[0] + mx[0]) / 2 * s, -mn[1] * s, -(mn[2] + mx[2]) / 2 * s);
    out.add(hold);
    if (tick) out.userData.tick = tick;
    return out;
  }

  function def(name, he, en, fn) {
    var f = function (THREE) { return fn(THREE || window.THREE); };
    f.meta = { he: he, en: en, kind: 'landmark' };
    SM[name] = f;
  }

  /* windmill sails: 4 arms in the XY plane around the origin, facing +Z */
  function sails(k, len, cs, cp, pw) {
    var s = k.sub();
    for (var i = 0; i < 4; i++) {
      var a = i * PI / 2, ca = Math.cos(a), sa = Math.sin(a);
      var at = function (ox, oy) { return [ox * ca - oy * sa, ox * sa + oy * ca]; };
      s.box(cs, 0.1, len, 0.07, 0, 0, 0, 0, 0, a);
      var p = at(pw / 2 + 0.05, len * 0.26);
      s.box(cp, pw, len * 0.74, 0.03, p[0], p[1], 0, 0, 0, a);
      for (var j = 0; j < 4; j++) {
        p = at(pw / 2 + 0.05, len * (0.26 + 0.74 * j / 3) - (j === 3 ? 0.05 : 0));
        s.box(cs, pw, 0.05, 0.05, p[0], p[1], 0, 0, 0, a);
      }
      p = at(pw + 0.05, len * 0.26);
      s.box(cs, 0.05, len * 0.74, 0.05, p[0], p[1], 0, 0, 0, a);
    }
    s.cyl(cs, 0.14, 0.14, 0.12, 6, 0, 0, 0, 0, PI / 2);
    return s.group();
  }

  /* ============================== AUSTRIA ============================== */

  def('ferrisWheel', 'הגלגל הענק של וינה', 'Vienna Riesenrad', function (T) {
    var k = K(T), R = 4.8, H = 6.9, i;
    k.box(C.grey, 7.4, 0.25, 3, 0, 0, 0);
    k.box(C.cream, 3, 0.7, 1.5, 0, 0.25, 0);
    k.gable(C.dred, 1.8, 0.45, 3.3, 0, 0.95, 0, PI / 2);
    for (var s = -1; s <= 1; s += 2) {
      k.beam(C.dgrey, 0.24, -3.2, 0.25, s * 1.25, 0, H, s * 0.75);
      k.beam(C.dgrey, 0.24, 3.2, 0.25, s * 1.25, 0, H, s * 0.75);
      k.beam(C.dgrey, 0.14, -1.6, H / 2, s * 1.0, 1.6, H / 2, s * 1.0);
    }
    k.cyl(C.dgrey, 0.32, 0.32, 1.8, 8, 0, H, -0.9, 0, PI / 2);
    var root = k.group();
    var w = k.sub();
    w.torus(C.slate, R, 0.11, 4, 20, 0, 0, 0.36);
    w.torus(C.slate, R, 0.11, 4, 20, 0, 0, -0.36);
    w.torus(C.slate, R * 0.55, 0.07, 4, 16, 0, 0, 0);
    for (i = 0; i < 10; i++) {
      var a = i * PI / 5;
      w.beam(C.slate, 0.08, 0, 0, 0, Math.cos(a) * R, Math.sin(a) * R, 0);
    }
    var wheel = w.group();
    wheel.position.set(0, H, 0);
    var cb = k.sub();
    cb.box(C.red, 1.0, 0.8, 0.62, 0, -0.45, 0);
    cb.box(C.cream, 1.02, 0.26, 0.64, 0, -0.05, 0);
    cb.box(C.white, 1.12, 0.1, 0.72, 0, 0.35, 0);
    var proto = cb.group(), cabins = [];
    for (i = 0; i < 10; i++) {
      var c = proto.clone(), b = i * PI / 5 + PI / 10;
      c.position.set(Math.cos(b) * R, Math.sin(b) * R, 0);
      wheel.add(c); cabins.push(c);
    }
    root.add(wheel);
    return fin(T, root, function (t) {
      var r = t * 0.25;
      wheel.rotation.z = -r;
      for (var j = 0; j < cabins.length; j++) cabins[j].rotation.z = r;
    });
  });

  def('hohensalzburg', 'מבצר הוהנזלצבורג', 'Hohensalzburg Fortress', function (T) {
    var k = K(T), i;
    k.cyl(C.green, 5.0, 5.8, 0.8, 9, 0, 0, 0);
    k.cyl(C.grey, 3.7, 4.7, 1.6, 7, 0, 0.8, 0, 0.3);
    k.box(C.white, 6.2, 0.9, 3.2, 0, 2.4, 0);
    k.box(C.white, 3.2, 1.9, 1.5, -0.6, 3.3, -0.4);
    k.gable(C.roof, 1.7, 0.9, 3.4, -0.6, 5.2, -0.4, PI / 2);
    k.box(C.white, 0.9, 3.0, 0.9, 1.7, 3.3, -0.8);
    k.pyr(C.roof, 1.1, 1.1, 1.1, 1.7, 6.3, -0.8);
    k.box(C.white, 2.0, 1.0, 1.1, 1.7, 3.3, 0.8);
    k.gable(C.roof, 1.3, 0.6, 2.2, 1.7, 4.3, 0.8, PI / 2);
    k.cyl(C.white, 0.55, 0.6, 2.0, 8, 2.9, 2.4, 1.4);
    k.cone(C.roof, 0.72, 0.9, 8, 2.9, 4.4, 1.4);
    k.cyl(C.white, 0.55, 0.6, 1.7, 8, -2.9, 2.4, 1.4);
    k.cone(C.roof, 0.72, 0.9, 8, -2.9, 4.1, 1.4);
    k.cyl(C.white, 0.45, 0.5, 2.4, 8, -2.7, 2.4, -1.3);
    k.cone(C.roof, 0.6, 0.8, 8, -2.7, 4.8, -1.3);
    for (i = 0; i < 5; i++) k.win(C.shadow, 0.24, 0.42, -1.8 + i * 0.6, 4.2, 0.37);
    for (i = 0; i < 7; i++) k.win(C.shadow, 0.2, 0.3, -2.1 + i * 0.5, 2.8, 1.62);
    return fin(T, k.group());
  });

  def('onionChurch', 'כנסיית בצל בארוקית', 'Baroque onion-dome church', function (T) {
    var k = K(T), i;
    k.box(C.white, 2.2, 2.2, 3.6, 0, 0, -1.1);
    k.gable(C.roof, 2.5, 1.3, 3.8, 0, 2.2, -1.1);
    k.cyl(C.white, 1.1, 1.1, 2.2, 8, 0, 0, -2.9);
    k.cone(C.roof, 1.25, 1.1, 8, 0, 2.2, -2.9);
    k.box(C.white, 1.4, 4.6, 1.4, 0, 0, 1.3);
    k.box(C.cream, 1.62, 0.16, 1.62, 0, 4.6, 1.3);
    k.cyl(C.gold, 0.4, 0.4, 0.06, 10, 0, 3.95, 2.0, 0, PI / 2);
    k.cyl(C.white, 0.3, 0.3, 0.04, 10, 0, 3.95, 2.05, 0, PI / 2);
    k.win(C.shadow, 0.42, 0.75, 0, 2.6, 2.02, 0, true);
    k.win(C.shadow, 0.42, 0.75, 0.72, 2.6, 1.3, PI / 2, true);
    k.win(C.shadow, 0.42, 0.75, -0.72, 2.6, 1.3, -PI / 2, true);
    k.win(C.dwood, 0.62, 1.05, 0, 0, 2.02, 0, true);
    k.cyl(C.white, 0.58, 0.7, 0.4, 8, 0, 4.76, 1.3);
    k.onion(C.copper, 0.9, 0, 5.16, 1.3, 8);
    k.sph(C.gold, 0.15, 0, 7.42, 1.3);
    k.cross(C.gold, 0.55, 0, 7.5, 1.3);
    for (i = 0; i < 3; i++) {
      k.win(C.shadow, 0.36, 0.95, 1.12, 0.8, -2.2 + i * 1.0, PI / 2, true);
      k.win(C.shadow, 0.36, 0.95, -1.12, 0.8, -2.2 + i * 1.0, -PI / 2, true);
    }
    return fin(T, k.group());
  });

  def('goldenRoof', 'גג הזהב באינסברוק', 'Innsbruck Golden Roof', function (T) {
    var k = K(T), i, s;
    k.box(C.cream, 3.6, 4.4, 2.2, 0, 0, 0);
    k.gable(C.roof, 2.4, 1.7, 3.8, 0, 4.4, 0, PI / 2);
    k.box(C.stone, 1.7, 2.4, 0.8, 0, 1.2, 1.5);
    k.box(C.brick, 1.8, 0.42, 0.9, 0, 1.2, 1.5);
    k.box(C.white, 1.8, 0.4, 0.9, 0, 2.4, 1.5);
    for (s = -1; s <= 1; s += 2) {
      k.box(C.stone, 0.26, 1.2, 0.26, s * 0.65, 0, 1.72);
      k.win(C.dwood, 0.62, 1.05, s * 1.25, 0, 1.12, 0, true);
      k.win(C.shadowB, 0.46, 0.7, s * 1.3, 1.7, 1.12);
      k.win(C.shadowB, 0.46, 0.7, s * 1.3, 3.0, 1.12);
      k.win(C.red, 0.12, 0.7, s * 1.3 - 0.31, 1.7, 1.12);
      k.win(C.red, 0.12, 0.7, s * 1.3 + 0.31, 1.7, 1.12);
    }
    for (i = -1; i <= 1; i++) {
      k.win(C.shadowB, 0.34, 0.6, i * 0.5, 1.72, 1.92, 0, true);
      k.win(C.shadowB, 0.34, 0.6, i * 0.5, 2.9, 1.92, 0, true);
    }
    k.win(C.shadow, 0.6, 1.0, 0, 0, 1.12, 0, true);
    /* the golden roof: a steep lean-to against the facade, with a dark eave line */
    k.extr(C.gold, [[-1.05, 3.6], [-2.3, 3.6], [-1.05, 4.85]], 2.1, 0, 0, 0, PI / 2);
    k.box(C.sandD, 2.2, 0.1, 0.12, 0, 3.52, 2.24);
    for (s = -1; s <= 1; s += 2) {
      for (i = 0; i < 2; i++) {
        k.win(C.shadowB, 0.46, 0.7, s * 0.9, 1.7 + i * 1.3, -1.12, PI);
        k.win(C.shadowB, 0.46, 0.7, s * 1.82, 1.7 + i * 1.3, 0, s * PI / 2);
      }
    }
    return fin(T, k.group());
  });

  /* ============================== SWITZERLAND ============================== */

  def('chapelBridge', 'גשר הקפלה בלוצרן', 'Lucerne Chapel Bridge', function (T) {
    var k = K(T);
    k.box(C.water, 10.4, 0.12, 5.6, 0, 0, 0);
    function seg(x1, z1, x2, z2) {
      var dx = x2 - x1, dz = z2 - z1, len = Math.sqrt(dx * dx + dz * dz), mx = (x1 + x2) / 2, mz = (z1 + z2) / 2;
      var ry = Math.atan2(-dz, dx), rr = Math.atan2(dx, dz);
      k.box(C.wood, len, 0.15, 0.8, mx, 0.8, mz, ry);
      k.box(C.dwood, len, 0.42, 0.86, mx, 0.95, mz, ry);
      k.box(C.red, len * 0.97, 0.16, 1.06, mx, 1.3, mz, ry);
      k.box(C.pink, len * 0.5, 0.17, 1.08, mx, 1.3, mz, ry);
      k.gable(C.brick, 1.25, 0.55, len + 0.15, mx, 1.98, mz, rr);
      for (var i = 0; i <= 5; i++) {
        var f = i / 5, px = x1 + dx * f, pz = z1 + dz * f;
        k.box(C.dwood, 0.1, 0.62, 0.82, px, 1.37, pz, ry);
        k.box(C.dwood, 0.16, 0.82, 0.55, px, 0, pz, ry);
      }
    }
    seg(-4.7, 1.5, -0.4, -0.1);
    seg(-0.4, -0.1, 4.7, 1.2);
    k.cyl(C.stone, 1.0, 1.05, 3.3, 8, 0.7, 0, -1.55, PI / 8);
    k.cone(C.brick, 1.28, 1.8, 8, 0.7, 3.3, -1.55, PI / 8);
    k.win(C.shadow, 0.22, 0.4, 0.7, 2.3, -0.56);
    k.box(C.stone2, 0.9, 1.0, 2.2, -4.75, 0, 1.5);
    k.box(C.stone2, 0.9, 1.0, 2.2, 4.75, 0, 1.2);
    return fin(T, k.group());
  });

  def('swissChalet', 'בקתה שוויצרית עם דגל', 'Swiss chalet with flag', function (T) {
    var k = K(T), s;
    k.box(C.white, 3.6, 1.1, 2.8, 0, 0, 0);
    k.box(C.wood, 3.8, 1.75, 3.0, 0, 1.1, 0);
    k.gable(C.wood, 3.8, 0.95, 3.0, 0, 2.85, 0);
    k.roof2(C.tar, 5.2, 1.3, 4.2, 0, 2.5, 0, 0, 0.2, 0.1);
    k.box(C.dwood, 4.0, 0.36, 0.5, 0, 1.15, 1.7);
    k.box(C.red, 3.9, 0.16, 0.58, 0, 1.5, 1.7);
    k.box(C.grey, 0.45, 0.9, 0.45, 1.3, 3.0, -0.9);
    for (s = -1; s <= 1; s += 2) {
      k.win(C.shadowB, 0.5, 0.55, s * 1.0, 1.95, 1.52);
      k.win(C.green, 0.2, 0.55, s * 1.0 - 0.37, 1.95, 1.52);
      k.win(C.green, 0.2, 0.55, s * 1.0 + 0.37, 1.95, 1.52);
      k.win(C.shadowB, 0.5, 0.5, s * 1.15, 0.35, 1.42);
    }
    k.win(C.shadowB, 0.4, 0.4, 0, 2.95, 1.52);
    k.win(C.dwood, 0.6, 0.95, 0, 0, 1.42);
    k.cyl(C.grey, 0.05, 0.06, 5.0, 5, 3.1, 0, 1.3);
    k.sph(C.gold, 0.1, 3.1, 5.05, 1.3);
    var root = k.group(), f = k.sub();
    f.box(C.red, 1.5, 1.4, 0.05, 0.8, 0, 0);
    f.box(C.white, 0.9, 0.28, 0.09, 0.8, 0.56, 0);
    f.box(C.white, 0.28, 0.9, 0.09, 0.8, 0.25, 0);
    var flag = f.group();
    flag.position.set(3.1, 3.5, 1.3);
    root.add(flag);
    return fin(T, root, function (t) { flag.rotation.y = Math.sin(t * 2.2) * 0.3; });
  });

  def('clockTower', 'מגדל השעון בברן', 'Bern Zytglogge clock tower', function (T) {
    var k = K(T), s;
    k.box(C.stone, 2.2, 4.3, 2.2, 0, 0, 0);
    k.win(C.shadow, 1.05, 1.5, 0, 0, 1.12, 0, true);
    k.win(C.shadow, 1.05, 1.5, 0, 0, -1.12, PI, true);
    k.cyl(C.gold, 0.9, 0.9, 0.06, 16, 0, 3.0, 1.1, 0, PI / 2);
    k.cyl(C.black, 0.76, 0.76, 0.05, 16, 0, 3.0, 1.16, 0, PI / 2);
    k.box(C.gold, 0.08, 0.62, 0.04, 0, 3.0, 1.23, 0, 0, 0.5);
    k.box(C.gold, 0.1, 0.42, 0.04, 0, 3.0, 1.23, 0, 0, -1.2);
    k.cyl(C.blue, 0.36, 0.36, 0.06, 10, 0, 1.78, 1.1, 0, PI / 2);
    k.cyl(C.gold, 0.14, 0.14, 0.04, 8, 0, 1.78, 1.16, 0, PI / 2);
    for (s = -1; s <= 1; s += 2) {
      k.cyl(C.gold, 0.62, 0.62, 0.06, 12, s * 1.1, 3.0, 0, s * PI / 2, PI / 2);
      k.cyl(C.black, 0.5, 0.5, 0.05, 12, s * 1.16, 3.0, 0, s * PI / 2, PI / 2);
    }
    k.box(C.maroon, 2.5, 0.2, 2.5, 0, 4.3, 0);
    k.pyr(C.brick, 2.5, 2.3, 2.5, 0, 4.5, 0);
    k.box(C.copper, 0.55, 0.6, 0.55, 0, 6.2, 0);
    k.cone(C.copper, 0.42, 1.4, 4, 0, 6.8, 0, PI / 4);
    k.sph(C.gold, 0.14, 0, 8.25, 0);
    return fin(T, k.group());
  });

  /* ============================== FRANCE ============================== */

  def('eiffelTower', 'מגדל אייפל', 'Eiffel Tower', function (T) {
    var k = K(T), prof = [[0, 3.2], [3, 1.85], [6, 1.0], [9.5, 0.5]], th = [0.62, 0.48, 0.36], f, i;
    function hw(y) {
      for (var j = 0; j < prof.length - 1; j++) {
        if (y <= prof[j + 1][0]) {
          var u = (y - prof[j][0]) / (prof[j + 1][0] - prof[j][0]);
          return prof[j][1] + (prof[j + 1][1] - prof[j][1]) * u;
        }
      }
      return 0.5;
    }
    function bm(t, f, x1, y1, z1, x2, y2, z2) {
      var c = Math.cos(f * PI / 2), s = Math.sin(f * PI / 2);
      k.beam(C.iron, t, x1 * c + z1 * s, y1, -x1 * s + z1 * c, x2 * c + z2 * s, y2, -x2 * s + z2 * c);
    }
    for (f = 0; f < 4; f++) {
      for (i = 0; i < 3; i++) bm(th[i], f, prof[i][1], prof[i][0], prof[i][1], prof[i + 1][1], prof[i + 1][0], prof[i + 1][1]);
      for (i = 0; i < 6; i++) {
        var u1 = i / 6, u2 = (i + 1) / 6;
        var y1 = 0.9 + 1.95 * Math.sin(PI * u1), y2 = 0.9 + 1.95 * Math.sin(PI * u2);
        bm(0.2, f, -2.75 * Math.cos(PI * u1), y1, hw(y1), -2.75 * Math.cos(PI * u2), y2, hw(y2));
      }
      bm(0.16, f, -1.85, 3.2, 1.85, 1.0, 6, 1.0);
      bm(0.16, f, 1.85, 3.2, 1.85, -1.0, 6, 1.0);
      bm(0.12, f, -1.0, 6.2, 1.0, 0.5, 9.5, 0.5);
      bm(0.12, f, 1.0, 6.2, 1.0, -0.5, 9.5, 0.5);
    }
    k.box(C.iron2, 4.3, 0.35, 4.3, 0, 2.9, 0);
    k.box(C.iron2, 2.5, 0.3, 2.5, 0, 5.9, 0);
    k.cyl(C.iron, 0.2, 0.78, 4.4, 4, 0, 9.4, 0, PI / 4);
    k.box(C.iron2, 0.75, 0.35, 0.75, 0, 13.5, 0);
    k.cyl(C.iron, 0.05, 0.12, 1.5, 4, 0, 13.85, 0);
    return fin(T, k.group());
  });

  def('arcDeTriomphe', 'שער הניצחון', 'Arc de Triomphe', function (T) {
    var k = K(T), W = 4.4, H = 4.6, D = 2.6, s, t;
    for (s = -1; s <= 1; s += 2) {
      k.arch(C.stone, W, H, 0.5, 1.6, 3.4, 0, 0, s * (D / 2 - 0.25));
      k.arch(C.stone, D, H, 0.5, 0.8, 2.0, s * (W / 2 - 0.25), 0, 0, PI / 2);
      k.box(C.stone2, 0.9, 1.4, 0.8, s * 1.25, 2.0, 0);
      for (t = -1; t <= 1; t += 2) {
        k.box(C.stone2, 0.9, 3.4, 0.4, s * 1.25, 0, t * 0.6);
        k.box(C.cream, 0.75, 1.3, 0.16, s * 1.5, 0.45, t * (D / 2 + 0.04));
        k.box(C.cream, 0.85, 0.5, 0.1, s * 1.5, 2.6, t * (D / 2 + 0.02));
      }
    }
    k.box(C.stone2, W - 0.9, H - 3.4, D - 0.9, 0, 3.4, 0);
    k.box(C.sand, W + 0.06, 0.3, D + 0.06, 0, 3.85, 0);
    k.box(C.cream, W + 0.36, 0.2, D + 0.36, 0, H, 0);
    k.box(C.stone, W, 0.9, D, 0, H + 0.2, 0);
    k.box(C.cream, W + 0.24, 0.14, D + 0.24, 0, H + 1.1, 0);
    k.box(C.blue, 0.3, 1.5, 0.05, -0.3, 1.75, 0);
    k.box(C.white, 0.3, 1.5, 0.05, 0, 1.75, 0);
    k.box(C.red, 0.3, 1.5, 0.05, 0.3, 1.75, 0);
    return fin(T, k.group());
  });

  def('moulinRouge', 'מולן רוז\'', 'Moulin Rouge', function (T) {
    var k = K(T), i;
    k.box(C.red, 4.8, 1.9, 2.6, 0, 0, 0);
    k.box(C.dred, 5.0, 0.16, 2.8, 0, 1.9, 0);
    k.box(C.white, 3.6, 0.6, 0.1, 0, 1.12, 1.32);
    k.box(C.glass, 3.8, 0.09, 0.14, 0, 1.74, 1.32);
    k.box(C.glass, 3.8, 0.09, 0.14, 0, 1.01, 1.32);
    for (i = 0; i < 7; i++) k.box(C.red, 0.3, 0.34, 0.04, -1.38 + i * 0.46, 1.25, 1.37);
    k.win(C.black, 0.7, 0.85, -1.5, 0, 1.31);
    k.win(C.black, 0.7, 0.85, 1.5, 0, 1.31);
    k.win(C.glass, 0.8, 0.9, 0, 0, 1.31, 0, true);
    k.cyl(C.red, 0.75, 1.08, 2.4, 8, 0, 2.06, -0.1, PI / 8);
    k.cyl(C.white, 1.18, 1.18, 0.1, 8, 0, 2.7, -0.1, PI / 8);
    k.cone(C.dred, 0.98, 1.0, 8, 0, 4.46, -0.1, PI / 8);
    k.cyl(C.dgrey, 0.1, 0.1, 0.6, 6, 0, 4.25, 0.5, 0, PI / 2);
    var root = k.group(), sl = sails(k, 2.1, C.red, C.glass, 0.5);
    sl.position.set(0, 4.25, 1.12);
    sl.rotation.z = 0.4;
    root.add(sl);
    return fin(T, root, function (t) { sl.rotation.z = 0.4 - t * 0.6; }, [[-2.18, 4.25, 1.1], [2.18, 6.43, 1.1]]);
  });

  def('montSaintMichel', 'מון סן מישל', 'Mont-Saint-Michel', function (T) {
    var k = K(T), i, a;
    k.cyl(C.sandL, 6.2, 6.4, 0.12, 14, 0, 0, 0);
    k.cyl(C.stone, 4.7, 4.9, 0.9, 12, 0, 0.12, 0);
    for (i = 0; i < 6; i++) {
      a = -1.5 + i * 0.6;
      k.cyl(C.stone, 0.45, 0.48, 1.25, 6, Math.sin(a) * 4.75, 0.12, Math.cos(a) * 4.75);
      k.cone(C.slate, 0.56, 0.55, 6, Math.sin(a) * 4.75, 1.37, Math.cos(a) * 4.75);
    }
    k.cyl(C.green, 3.3, 4.6, 1.2, 10, 0, 1.0, 0);
    for (i = 0; i < 9; i++) {
      a = -2.2 + i * 0.55;
      var x = Math.sin(a) * 3.85, z = Math.cos(a) * 3.85, hh = 0.75 + (i % 3) * 0.15;
      k.box(C.cream, 0.75, hh, 0.65, x, 1.3, z, a);
      k.gable(C.slate, 0.85, 0.45, 0.75, x, 1.3 + hh, z, a + PI / 2);
    }
    k.cyl(C.grey, 2.3, 3.2, 1.5, 8, 0, 2.2, 0, 0.4);
    k.box(C.stone, 3.4, 1.0, 2.6, 0, 3.5, 0);
    k.box(C.stone, 2.5, 1.5, 0.8, 0, 3.3, 1.25);
    for (i = 0; i < 5; i++) k.win(C.shadow, 0.2, 0.7, -0.9 + i * 0.45, 3.8, 1.67, 0, true);
    k.box(C.stone, 3.2, 1.3, 1.3, 0, 4.5, -0.2);
    k.gable(C.slate, 1.5, 0.8, 3.4, 0, 5.8, -0.2, PI / 2);
    k.box(C.stone, 0.95, 2.3, 0.95, 0, 4.5, -0.2);
    k.cone(C.slate, 0.62, 2.7, 4, 0, 6.8, -0.2, PI / 4);
    k.sph(C.gold, 0.14, 0, 9.5, -0.2);
    return fin(T, k.group());
  });

  /* ============================== ITALY ============================== */

  def('colosseum', 'הקולוסיאום', 'Colosseum', function (T) {
    var k = K(T), N = 24, i, j, D2 = PI / 180;
    k.cyl(C.sandL, 2.35, 2.35, 0.3, N, 0, 0, 0);
    k.lathe(C.stone, [[4.3, 0], [4.3, 2.3], [3.8, 2.3], [2.3, 0.35], [2.3, 0]], N, 0, 0, 0);
    k.lathe(C.stone2, [[4.9, 0], [4.9, 3.6], [4.35, 3.6], [4.35, 2.25]], N, 0, 0, 0, 0, 60 * D2, 210 * D2);
    var ends = [60 * D2, 270 * D2];
    for (i = 0; i < 2; i++) {
      k.box(C.stone2, 0.14, 3.6, 0.58, Math.sin(ends[i]) * 4.62, 0, Math.cos(ends[i]) * 4.62, ends[i]);
      var e2 = ends[i] + (i ? 1 : -1) * 9 * D2;
      k.box(C.stone2, 0.5, 2.9 - i * 0.6, 0.5, Math.sin(e2) * 4.6, 0, Math.cos(e2) * 4.6, e2);
    }
    for (i = 0; i < N; i++) {
      var a = (i + 0.5) * 2 * PI / N, high = i >= 4 && i <= 17;
      var R = (high ? 4.9 : 4.3) * 0.9914 + 0.03, tiers = high ? 3 : 2;
      for (j = 0; j < tiers; j++) k.win(C.shadow, 0.62, 0.82, Math.sin(a) * R, 0.15 + j * 1.1, Math.cos(a) * R, a, true);
      if (high) k.win(C.shadow, 0.3, 0.26, Math.sin(a) * R, 3.25, Math.cos(a) * R, a);
    }
    var root = k.group();
    root.scale.x = 1.18;
    return fin(T, root);
  });

  def('pisaTower', 'מגדל פיזה', 'Leaning Tower of Pisa', function (T) {
    var k = K(T), i, j, a, N = 12, fd = 0.966;
    k.cyl(C.grass, 2.6, 2.7, 0.1, 14, 0, 0, 0);
    k.cyl(C.stone, 1.5, 1.55, 0.36, N, 0.1, 0, 0);
    var root = k.group(), t = k.sub();
    t.cyl(C.white, 1.05, 1.05, 1.35, N, 0, 0, 0);
    for (j = 0; j < N; j++) {
      a = (j + 0.5) * 2 * PI / N;
      t.win(C.grey, 0.34, 0.95, Math.sin(a) * (1.05 * fd + 0.02), 0.2, Math.cos(a) * (1.05 * fd + 0.02), a, true);
    }
    for (i = 0; i < 6; i++) {
      var y0 = 1.35 + i * 0.85;
      t.cyl(C.white, 1.1, 1.1, 0.13, N, 0, y0, 0);
      t.cyl(C.marble2, 0.9, 0.9, 0.72, N, 0, y0 + 0.13, 0);
      for (j = 0; j < N; j++) {
        a = (j + 0.5) * 2 * PI / N;
        t.win(C.shadow, 0.3, 0.56, Math.sin(a) * (0.9 * fd + 0.02), y0 + 0.16, Math.cos(a) * (0.9 * fd + 0.02), a, true);
      }
    }
    t.cyl(C.white, 1.1, 1.1, 0.13, N, 0, 6.45, 0);
    t.cyl(C.white, 0.72, 0.72, 0.95, N, 0, 6.58, 0);
    for (j = 0; j < 6; j++) {
      a = (j + 0.5) * PI / 3;
      t.win(C.shadow, 0.3, 0.6, Math.sin(a) * 0.72, 6.75, Math.cos(a) * 0.72, a, true);
    }
    t.cyl(C.white, 0.8, 0.8, 0.12, N, 0, 7.53, 0);
    t.cyl(C.grey, 0.03, 0.03, 0.9, 4, 0, 7.65, 0);
    t.box(C.red, 0.5, 0.3, 0.04, 0.26, 8.2, 0);
    var tw = t.group();
    tw.position.set(0, 0.16, 0);
    tw.rotation.z = -0.2;
    root.add(tw);
    return fin(T, root);
  });

  def('veniceRialto', 'גשר ריאלטו בוונציה', 'Venice Rialto Bridge', function (T) {
    var k = K(T), i, s, yc = -1.025, r = 2.925, pts = [[-4.2, 1.0], [-4.2, 0], [-2.7, 0.1]];
    k.box(C.water, 9.4, 0.12, 5.2, 0, 0, 0);
    for (i = 1; i < 8; i++) { var x = -2.7 + 5.4 * i / 8; pts.push([x, yc + Math.sqrt(r * r - x * x)]); }
    pts.push([2.7, 0.1], [4.2, 0], [4.2, 1.0], [0.95, 2.9], [-0.95, 2.9]);
    k.extr(C.marble, pts, 2.5, 0, 0, 0);
    for (s = -1; s <= 1; s += 2) {
      k.box(C.stone2, 1.3, 0.75, 5.2, s * 4.05, 0, 0);
      for (i = 0; i < 3; i++) {
        var bx = s * (1.75 + i * 0.9), by = 1.0 + (4.2 - Math.abs(bx)) * (1.9 / 3.25) - 0.25;
        k.box(C.white, 0.86, 1.15, 1.7, bx, by, 0);
        k.box(C.lead, 0.96, 0.16, 1.86, bx, by + 1.15, 0);
        k.win(C.shadow, 0.46, 0.72, bx, by + 0.3, 0.86, 0, true);
        k.win(C.shadow, 0.46, 0.72, bx, by + 0.3, -0.86, PI, true);
      }
      k.arch(C.white, 1.9, 1.7, 0.3, 0.95, 1.3, 0, 2.9, s * 0.8);
      k.box(C.white, 0.45, 1.7, 1.3, s * 0.72, 2.9, 0);
      k.beam(C.white, 0.13, s * 4.2, 1.2, 1.18, s * 0.95, 3.1, 1.18);
      k.beam(C.white, 0.13, s * 4.2, 1.2, -1.18, s * 0.95, 3.1, -1.18);
    }
    k.gable(C.lead, 2.1, 0.55, 2.0, 0, 4.6, 0);
    /* gondola + striped mooring poles */
    k.box(C.black, 1.7, 0.2, 0.36, 1.0, 0.12, 2.05);
    k.beam(C.black, 0.13, 1.8, 0.2, 2.05, 2.25, 0.7, 2.05);
    k.beam(C.black, 0.13, 0.2, 0.2, 2.05, -0.2, 0.6, 2.05);
    k.box(C.red, 0.16, 0.24, 0.16, 0.5, 0.32, 2.05);
    k.box(C.white, 0.16, 0.26, 0.16, 0.5, 0.56, 2.05);
    k.cyl(C.yellow, 0.16, 0.16, 0.05, 6, 0.5, 0.82, 2.05);
    for (i = 0; i < 4; i++) {
      k.cyl(i % 2 ? C.white : C.red, 0.07, 0.07, 0.3, 5, -2.3, 0.12 + i * 0.3, 2.2);
      k.cyl(i % 2 ? C.white : C.red, 0.07, 0.07, 0.3, 5, -1.6, 0.12 + i * 0.3, 2.35);
    }
    return fin(T, k.group());
  });

  def('duomoFlorence', 'הדואומו של פירנצה', 'Florence Duomo', function (T) {
    var k = K(T), i, j, a, zc = -2;
    k.box(C.white, 4.0, 1.6, 4.8, 0, 0, 1.8);
    k.box(C.white, 2.6, 2.6, 5.0, 0, 0, 1.8);
    k.gable(C.roof, 2.8, 0.8, 5.0, 0, 2.6, 1.8);
    k.box(C.roof, 0.8, 0.1, 4.8, 1.65, 1.6, 1.8);
    k.box(C.roof, 0.8, 0.1, 4.8, -1.65, 1.6, 1.8);
    k.box(C.mgreen, 4.04, 0.1, 4.84, 0, 0.5, 1.8);
    k.box(C.mgreen, 4.04, 0.1, 4.84, 0, 1.1, 1.8);
    k.box(C.mgreen, 2.64, 0.1, 5.04, 0, 2.1, 1.8);
    k.box(C.white, 4.1, 1.7, 0.2, 0, 0, 4.3);
    k.box(C.white, 2.7, 3.2, 0.2, 0, 0, 4.3);
    k.gable(C.white, 2.7, 0.7, 0.2, 0, 3.2, 4.3);
    k.box(C.mgreen, 4.14, 0.08, 0.24, 0, 1.25, 4.3);
    k.box(C.pink, 2.74, 0.08, 0.24, 0, 1.9, 4.3);
    k.cyl(C.blue, 0.4, 0.4, 0.05, 10, 0, 2.55, 4.4, 0, PI / 2);
    k.win(C.dwood, 0.6, 1.0, 0, 0, 4.42, 0, true);
    k.win(C.dwood, 0.45, 0.8, 1.4, 0, 4.42, 0, true);
    k.win(C.dwood, 0.45, 0.8, -1.4, 0, 4.42, 0, true);
    k.cyl(C.white, 2.3, 2.3, 3.4, 8, 0, 0, zc, PI / 8);
    k.cyl(C.mgreen, 2.34, 2.34, 0.12, 8, 0, 2.6, zc, PI / 8);
    var ap = [[2.3, 0], [-2.3, 0], [0, -2.3]];
    for (i = 0; i < 3; i++) {
      k.cyl(C.white, 1.15, 1.15, 1.6, 8, ap[i][0], 0, zc + ap[i][1]);
      k.dome(C.roof, 1.15, 0.9, 8, ap[i][0], 1.6, zc + ap[i][1]);
    }
    var dp = [[2.25, 0], [2.1, 0.9], [1.7, 1.8], [1.1, 2.55], [0.42, 3.05]];
    k.lathe(C.roof, dp, 8, 0, 3.4, zc, PI / 8);
    for (i = 0; i < 8; i++) {
      a = PI / 8 + i * PI / 4;
      for (j = 0; j < 4; j++) {
        k.beam(C.white, 0.15, Math.sin(a) * dp[j][0] * 1.02, 3.4 + dp[j][1], zc + Math.cos(a) * dp[j][0] * 1.02,
          Math.sin(a) * dp[j + 1][0] * 1.02, 3.4 + dp[j + 1][1], zc + Math.cos(a) * dp[j + 1][0] * 1.02);
      }
    }
    k.cyl(C.white, 0.42, 0.48, 0.8, 8, 0, 6.4, zc);
    k.cone(C.white, 0.5, 0.6, 8, 0, 7.2, zc);
    k.sph(C.gold, 0.16, 0, 7.85, zc);
    k.box(C.white, 1.1, 6.2, 1.1, 2.9, 0, 3.9);
    for (i = 1; i < 4; i++) k.box(C.mgreen, 1.14, 0.1, 1.14, 2.9, i * 1.5, 3.9);
    k.box(C.white, 1.3, 0.16, 1.3, 2.9, 6.2, 3.9);
    for (i = 0; i < 4; i++) {
      a = i * PI / 2;
      k.win(C.shadow, 0.34, 0.95, 2.9 + Math.sin(a) * 0.56, 4.9, 3.9 + Math.cos(a) * 0.56, a, true);
      k.win(C.shadow, 0.26, 0.6, 2.9 + Math.sin(a) * 0.56, 3.5, 3.9 + Math.cos(a) * 0.56, a, true);
    }
    return fin(T, k.group());
  });

  /* ============================== GERMANY & BENELUX ============================== */

  def('brandenburgGate', 'שער ברנדנבורג', 'Brandenburg Gate', function (T) {
    var k = K(T), i, s, x;
    for (i = 0; i < 6; i++) {
      x = -3.25 + i * 1.3;
      k.box(C.stone, 0.46, 3.2, 1.3, x, 0, 0);
      k.cyl(C.cream, 0.2, 0.24, 3.2, 8, x, 0, 0.85);
      k.cyl(C.cream, 0.2, 0.24, 3.2, 8, x, 0, -0.85);
    }
    k.box(C.stone, 7.6, 0.5, 2.3, 0, 3.2, 0);
    k.box(C.cream, 7.9, 0.13, 2.5, 0, 3.7, 0);
    k.box(C.stone, 5.2, 0.7, 1.9, 0, 3.83, 0);
    k.box(C.stone2, 2.6, 0.3, 1.5, 0, 4.53, 0);
    var q = C.copper, y = 4.83, k0 = k;
    k = k0.sub(); /* quadriga in its own group so it can be enlarged */
    k.box(q, 0.7, 0.55, 0.55, 0, y, -0.4);
    k.box(q, 0.24, 1.0, 0.24, 0, y + 0.55, -0.4);
    k.cyl(q, 0.03, 0.03, 1.3, 4, 0.2, y + 0.45, -0.3);
    k.sph(q, 0.14, 0.2, y + 1.8, -0.3);
    for (i = 0; i < 4; i++) {
      x = -0.78 + i * 0.52;
      k.box(q, 0.24, 0.3, 0.62, x, y + 0.32, 0.3);
      k.box(q, 0.2, 0.32, 0.1, x, y, 0.52);
      k.box(q, 0.2, 0.32, 0.1, x, y, 0.08);
      k.beam(q, 0.16, x, y + 0.5, 0.52, x, y + 0.92, 0.72);
      k.box(q, 0.13, 0.15, 0.3, x, y + 0.85, 0.82);
    }
    var quad = k.group();
    quad.scale.setScalar(1.55);
    quad.position.y = y * (1 - 1.55);
    k = k0;
    for (s = -1; s <= 1; s += 2) {
      k.box(C.stone, 1.7, 2.0, 1.9, s * 4.85, 0, 0);
      k.gable(C.stone2, 1.9, 0.5, 2.3, s * 4.85, 2.0, 0);
      k.cyl(C.cream, 0.15, 0.17, 2.0, 6, s * 4.4, 0, 1.05);
      k.cyl(C.cream, 0.15, 0.17, 2.0, 6, s * 5.3, 0, 1.05);
      k.win(C.shadow, 0.45, 1.0, s * 4.85, 0, 0.97, 0, true);
    }
    var root = k.group();
    root.add(quad);
    return fin(T, root);
  });

  def('neuschwanstein', 'טירת נוישוונשטיין', 'Neuschwanstein Castle', function (T) {
    var k = K(T), i, j, by = 2.4;
    k.cyl(C.green, 4.4, 5.2, 0.9, 9, 0, 0, 0);
    k.cyl(C.grey, 3.6, 4.1, 1.5, 7, 0, 0.9, 0, 0.5);
    for (i = 0; i < 6; i++) {
      var a = 0.6 + i * 1.05;
      k.cone(C.dgreen, 0.42, 1.1, 6, Math.sin(a) * 4.5, 0.6, Math.cos(a) * 4.5);
    }
    k.box(C.white, 3.4, 2.8, 1.5, -1.0, by, -0.2);
    k.gable(C.slateB, 1.6, 1.0, 3.5, -1.0, by + 2.8, -0.2, PI / 2);
    k.cyl(C.white, 0.42, 0.46, 5.0, 8, -2.9, by, -0.7);
    k.cyl(C.white, 0.56, 0.56, 0.16, 8, -2.9, by + 5.0, -0.7);
    k.cone(C.slateB, 0.52, 1.6, 8, -2.9, by + 5.16, -0.7);
    k.cyl(C.white, 0.28, 0.28, 3.7, 6, -2.72, by, 0.58);
    k.cone(C.slateB, 0.38, 1.0, 6, -2.72, by + 3.7, 0.58);
    k.cyl(C.white, 0.28, 0.28, 3.7, 6, 0.72, by, 0.58);
    k.cone(C.slateB, 0.38, 1.0, 6, 0.72, by + 3.7, 0.58);
    k.box(C.white, 0.9, 3.5, 0.9, 1.15, by, -0.4);
    k.pyr(C.slateB, 1.06, 1.2, 1.06, 1.15, by + 3.5, -0.4);
    k.box(C.white, 1.7, 1.5, 1.2, 1.6, by, 0.1);
    k.gable(C.slateB, 1.3, 0.6, 1.8, 1.6, by + 1.5, 0.1, PI / 2);
    k.box(C.brick, 1.3, 1.5, 1.6, 2.8, by, 0.1);
    k.gable(C.slateB, 1.4, 0.6, 1.7, 2.8, by + 1.5, 0.1);
    k.cyl(C.brick, 0.26, 0.26, 2.0, 6, 3.4, by, 0.88);
    k.cone(C.slateB, 0.34, 0.8, 6, 3.4, by + 2.0, 0.88);
    k.cyl(C.brick, 0.26, 0.26, 2.0, 6, 3.4, by, -0.68);
    k.cone(C.slateB, 0.34, 0.8, 6, 3.4, by + 2.0, -0.68);
    k.win(C.shadow, 0.5, 0.8, 2.8, by, 0.92, 0, true);
    for (i = 0; i < 5; i++) for (j = 0; j < 2; j++) k.win(C.shadowB, 0.22, 0.5, -2.2 + i * 0.6, by + 0.8 + j * 1.0, 0.57, 0, true);
    return fin(T, k.group());
  });

  def('dutchWindmill', 'טחנת רוח הולנדית', 'Dutch windmill', function (T) {
    var k = K(T), r8 = PI / 8;
    k.cyl(C.brick, 1.5, 1.7, 1.6, 8, 0, 0, 0, r8);
    k.cyl(C.white, 1.9, 1.9, 0.13, 8, 0, 1.6, 0, r8);
    k.cyl(C.thatch, 0.85, 1.45, 2.8, 8, 0, 1.73, 0, r8);
    k.cyl(C.white, 0.92, 0.92, 0.12, 8, 0, 4.5, 0, r8);
    k.cyl(C.slate, 0.5, 0.98, 0.75, 8, 0, 4.62, 0, r8);
    k.cyl(C.slate, 0.01, 0.5, 0.25, 8, 0, 5.37, 0, r8);
    k.win(C.green, 0.52, 0.95, 0, 0, 1.6);
    k.win(C.white, 0.34, 0.4, 0, 2.7, 1.2);
    k.win(C.white, 0.3, 0.34, 0, 3.7, 1.0);
    k.cyl(C.dwood, 0.1, 0.1, 0.7, 6, 0, 4.85, 0.6, 0, PI / 2);
    k.box(C.red, 3.8, 0.2, 0.3, 0, 0, 2.5);
    k.box(C.yellow, 3.8, 0.2, 0.3, 0, 0, 2.9);
    k.box(C.pink, 3.8, 0.2, 0.3, 0, 0, 3.3);
    k.box(C.green, 4.0, 0.08, 1.3, 0, 0, 2.9);
    var root = k.group(), sl = sails(k, 3.0, C.dwood, C.cream, 0.6);
    sl.position.set(0, 4.85, 1.32);
    root.add(sl);
    return fin(T, root, function (t) { sl.rotation.z = -t * 0.5; }, [[-3.08, 1.77, 1.3], [3.08, 7.93, 1.3]]);
  });

  def('atomium', 'האטומיום בבריסל', 'Brussels Atomium', function (T) {
    var k = K(T), a = 1.6, r = 0.85, cy = a * Math.sqrt(3) + r + 0.2, vs = [], i, j;
    var q = new T.Quaternion().setFromUnitVectors(new T.Vector3(1, 1, 1).normalize(), new T.Vector3(0, 1, 0));
    for (i = 0; i < 8; i++) {
      var s = [i & 1 ? 1 : -1, i & 2 ? 1 : -1, i & 4 ? 1 : -1];
      var p = new T.Vector3(s[0] * a, s[1] * a, s[2] * a).applyQuaternion(q);
      p.y += cy;
      vs.push({ p: p, s: s });
    }
    k.cyl(C.grey, 1.3, 1.4, 0.25, 10, 0, 0, 0);
    k.sph(C.steel, r, 0, cy, 0, 1);
    for (i = 0; i < 8; i++) {
      var v = vs[i].p;
      k.sph(C.steel, r, v.x, v.y, v.z, 1);
      k.beam(C.grey2, 0.24, 0, cy, 0, v.x, v.y, v.z);
      for (j = i + 1; j < 8; j++) {
        var d = 0;
        for (var c = 0; c < 3; c++) if (vs[i].s[c] !== vs[j].s[c]) d++;
        if (d === 1) k.beam(C.grey2, 0.24, v.x, v.y, v.z, vs[j].p.x, vs[j].p.y, vs[j].p.z);
      }
      if (v.y < cy - 0.2 && v.y > cy - a * 1.2) k.beam(C.dgrey, 0.16, v.x, v.y, v.z, v.x * 1.3, 0, v.z * 1.3);
    }
    return fin(T, k.group());
  });

  /* ============================== SPAIN / PORTUGAL ============================== */

  def('sagradaFamilia', 'סגרדה פמיליה', 'Sagrada Familia', function (T) {
    var k = K(T), tips = [C.red, C.yellow, C.green, C.white], n = 0, s, i;
    function spire(x, z, h, r, big) {
      k.lathe(C.sand, [[r, 0], [r * 0.92, h * 0.45], [r * 0.62, h * 0.8], [r * 0.24, h]], 6, x, 0, z);
      k.win(C.sandD, r * 0.5, h * 0.3, x, h * 0.42, z + r * 0.84, 0, true);
      if (!big) k.sph(tips[n++ % 4], r * 0.45, x, h + r * 0.25, z);
    }
    k.box(C.stone3, 3.0, 2.6, 5.0, 0, 0, 0);
    k.gable(C.stone, 3.1, 0.9, 5.0, 0, 2.6, 0);
    k.box(C.stone3, 4.8, 2.4, 1.7, 0, 0, -0.4);
    for (s = -1; s <= 1; s += 2) {
      var hs = [6.0, 7.4, 7.4, 6.0];
      for (i = 0; i < 4; i++) spire(-1.2 + i * 0.8, s * 2.6, hs[i], 0.44);
      spire(s * 1.0, 0.5, 8.0, 0.52);
      spire(s * 1.0, -1.3, 8.0, 0.52);
    }
    spire(0, -2.0, 8.8, 0.58, true);
    k.sph(C.glass, 0.4, 0, 9.0, -2.0, 1);
    spire(0, -0.4, 10.6, 0.8, true);
    k.box(C.glass, 0.16, 1.1, 0.16, 0, 10.5, -0.4);
    k.box(C.glass, 0.8, 0.16, 0.16, 0, 11.1, -0.4);
    k.box(C.glass, 0.16, 0.16, 0.8, 0, 11.1, -0.4);
    k.box(C.sand, 2.4, 1.5, 0.5, 0, 0, 3.0);
    k.gable(C.sand, 2.4, 1.3, 0.5, 0, 1.5, 3.0);
    k.win(C.shadow, 0.7, 1.3, 0, 0, 3.27, 0, true);
    k.win(C.shadow, 0.45, 0.9, 0.78, 0, 3.27, 0, true);
    k.win(C.shadow, 0.45, 0.9, -0.78, 0, 3.27, 0, true);
    return fin(T, k.group());
  });

  def('torreBelem', 'מגדל בלם בליסבון', 'Lisbon Belem Tower', function (T) {
    var k = K(T), i, a, s, t;
    k.cyl(C.water, 4.3, 4.3, 0.1, 16, 0, 0, 0);
    k.cyl(C.stone, 2.25, 2.35, 1.5, 6, 0, 0.1, 1.2);
    k.cyl(C.cream, 2.38, 2.38, 0.28, 6, 0, 1.6, 1.2);
    for (i = -2; i <= 2; i++) {
      a = i * PI / 3;
      var bx = Math.sin(a) * 2.3, bz = 1.2 + Math.cos(a) * 2.3;
      k.cyl(C.cream, 0.3, 0.3, 0.8, 6, bx, 1.5, bz);
      k.dome(C.stone2, 0.34, 0.4, 6, bx, 2.3, bz);
    }
    k.box(C.stone, 2.1, 4.6, 2.1, 0, 0.1, -1.2);
    k.box(C.cream, 1.9, 0.5, 0.45, 0, 2.6, -0.05);
    k.box(C.stone2, 2.0, 0.1, 0.55, 0, 3.75, -0.05);
    for (i = -1; i <= 1; i++) k.win(C.shadow, 0.36, 0.6, i * 0.55, 3.12, -0.13, 0, true);
    k.win(C.shadow, 0.5, 0.8, 0, 1.75, -0.13, 0, true);
    k.box(C.cream, 2.4, 0.3, 2.4, 0, 4.7, -1.2);
    for (s = -1; s <= 1; s += 2) {
      for (i = -1; i <= 1; i++) {
        k.box(C.cream, 0.34, 0.32, 0.16, i * 0.7, 5.0, -1.2 + s * 1.12);
        k.box(C.cream, 0.16, 0.32, 0.34, s * 1.12, 5.0, -1.2 + i * 0.7);
      }
      for (t = -1; t <= 1; t += 2) {
        k.cyl(C.cream, 0.28, 0.28, 0.9, 6, s * 1.15, 4.3, -1.2 + t * 1.15);
        k.dome(C.stone2, 0.32, 0.4, 6, s * 1.15, 5.2, -1.2 + t * 1.15);
      }
    }
    k.box(C.stone, 1.5, 1.2, 1.5, 0, 5.0, -1.2);
    k.box(C.cream, 1.7, 0.2, 1.7, 0, 6.2, -1.2);
    k.pyr(C.stone2, 1.3, 0.5, 1.3, 0, 6.4, -1.2);
    k.cyl(C.grey, 0.03, 0.03, 1.3, 4, 0, 6.8, -1.2);
    k.box(C.green, 0.3, 0.45, 0.04, 0.17, 7.6, -1.2);
    k.box(C.red, 0.5, 0.45, 0.04, 0.57, 7.6, -1.2);
    return fin(T, k.group());
  });

  def('spanishWindmill', 'טחנת רוח לבנה של לה מנצ\'ה', 'La Mancha white windmill', function (T) {
    var k = K(T), r = PI / 10;
    k.cyl(C.white, 1.25, 1.42, 3.0, 10, 0, 0, 0, r);
    k.cone(C.tar, 1.5, 1.5, 10, 0, 3.0, 0, r);
    k.win(C.blue, 0.52, 0.95, 0, 0, 1.38);
    k.win(C.black, 0.24, 0.26, 0.5, 2.3, 1.2);
    k.win(C.black, 0.24, 0.26, -0.5, 2.3, 1.2);
    k.win(C.black, 0.24, 0.26, 1.3, 1.6, 0, PI / 2);
    k.cyl(C.dwood, 0.1, 0.1, 1.1, 6, 0, 3.35, 0.5, 0, PI / 2);
    k.beam(C.dwood, 0.1, 0, 3.7, -0.8, 0, 0, -3.0);
    var root = k.group(), sl = sails(k, 2.8, C.dwood, C.wood2, 0.5);
    sl.position.set(0, 3.35, 1.62);
    sl.rotation.z = 0.5;
    root.add(sl);
    return fin(T, root, function (t) { sl.rotation.z = 0.5 - t * 0.4; }, [[-2.86, 0.49, 1.6], [2.86, 6.21, 1.6]]);
  });

  /* ============================== UK / IRELAND / ICELAND ============================== */

  def('bigBen', 'ביג בן', 'Big Ben', function (T) {
    var k = K(T), f, i, a, sx, cz;
    k.box(C.sand, 1.9, 0.5, 1.9, 0, 0, 0);
    k.box(C.sand, 1.5, 6.2, 1.5, 0, 0, 0);
    k.box(C.sand, 1.85, 1.75, 1.85, 0, 6.2, 0);
    k.box(C.gold, 1.95, 0.1, 1.95, 0, 6.15, 0);
    k.box(C.gold, 1.95, 0.1, 1.95, 0, 7.95, 0);
    for (f = 0; f < 4; f++) {
      a = f * PI / 2; sx = Math.sin(a); cz = Math.cos(a);
      for (i = -1; i <= 1; i++) k.win(C.sandD, 0.14, 5.3, sx * 0.76 + cz * i * 0.42, 0.65, cz * 0.76 - sx * i * 0.42, a);
      k.cyl(C.gold, 0.8, 0.8, 0.05, 14, sx * 0.925, 7.08, cz * 0.925, a, PI / 2);
      k.cyl(C.white, 0.68, 0.68, 0.05, 14, sx * 0.97, 7.08, cz * 0.97, a, PI / 2);
      k.box(C.black, 0.07, 0.56, 0.03, sx * 1.03, 7.08, cz * 1.03, a, 0, 0.6);
      k.box(C.black, 0.09, 0.38, 0.03, sx * 1.03, 7.08, cz * 1.03, a, 0, -1.1);
    }
    k.box(C.sand, 1.6, 0.5, 1.6, 0, 8.05, 0);
    k.pyr(C.slate, 1.9, 1.35, 1.9, 0, 8.55, 0);
    k.box(C.gold, 0.72, 0.6, 0.72, 0, 9.3, 0);
    k.pyr(C.slate, 0.85, 1.7, 0.85, 0, 9.9, 0);
    k.cyl(C.gold, 0.03, 0.05, 0.6, 4, 0, 11.5, 0);
    k.sph(C.gold, 0.1, 0, 12.1, 0);
    return fin(T, k.group());
  });

  def('stonehenge', 'סטונהנג\'', 'Stonehenge', function (T) {
    var k = K(T), N = 12, R = 3.9, i, a, miss = { 4: 1, 9: 1 };
    k.cyl(C.grass, 5.2, 5.3, 0.15, 20, 0, 0, 0);
    for (i = 0; i < N; i++) {
      a = i * 2 * PI / N + 0.26;
      if (!miss[i]) k.box(i % 2 ? C.grey : C.grey2, 0.75, 1.9 - (i % 3) * 0.08, 0.48, Math.sin(a) * R, 0.15, Math.cos(a) * R, a);
      if (!miss[i] && !miss[(i + 1) % N] && i !== 0 && i !== 6) {
        var m = a + PI / N;
        k.box(C.grey2, 2.1, 0.4, 0.52, Math.sin(m) * R * 0.966, 2.0, Math.cos(m) * R * 0.966, m);
      }
    }
    var tri = [PI, PI * 0.58, PI * 1.42];
    for (i = 0; i < 3; i++) {
      a = tri[i];
      var cx = Math.sin(a) * 1.9, cz = Math.cos(a) * 1.9, tx = Math.cos(a), tz = -Math.sin(a);
      k.box(C.grey, 0.7, 2.8, 0.5, cx + tx * 0.6, 0.15, cz + tz * 0.6, a);
      k.box(C.grey, 0.7, 2.8, 0.5, cx - tx * 0.6, 0.15, cz - tz * 0.6, a);
      k.box(C.grey2, 2.1, 0.45, 0.56, cx, 2.95, cz, a);
    }
    k.box(C.grey, 0.6, 0.4, 1.7, 1.4, 0.15, 2.0, 0.6);
    k.box(C.grey2, 0.5, 0.3, 1.3, -0.2, 0.15, 0.3, 1.2);
    k.box(C.grey, 0.6, 0.9, 0.45, -3.0, 0.15, 3.6, 0.5);
    return fin(T, k.group());
  });

  def('towerBridge', 'גשר המצודה בלונדון', 'London Tower Bridge', function (T) {
    var k = K(T), s, t, i;
    k.box(C.water, 13, 0.12, 4.2, 0, 0, 0);
    for (s = -1; s <= 1; s += 2) {
      var x = s * 1.95;
      k.box(C.stone3, 1.8, 1.25, 2.7, x, 0, 0);
      k.box(C.stone2, 1.3, 4.0, 1.5, x, 1.2, 0);
      for (t = -1; t <= 1; t += 2) {
        k.box(C.stone2, 0.32, 4.6, 0.32, x - 0.58, 1.2, t * 0.68);
        k.box(C.stone2, 0.32, 4.6, 0.32, x + 0.58, 1.2, t * 0.68);
        k.pyr(C.slateB, 0.4, 0.7, 0.4, x - 0.58, 5.8, t * 0.68);
        k.pyr(C.slateB, 0.4, 0.7, 0.4, x + 0.58, 5.8, t * 0.68);
        k.win(C.shadow, 0.8, 1.05, x + t * 0.66, 1.33, 0, t * PI / 2, true);
        k.box(C.bblue, 2.7, 0.32, 0.3, 0, 4.35, t * 0.48);
        /* suspension chain */
        var ch = [[2.6, 4.5], [3.5, 2.9], [4.5, 2.1], [5.4, 1.9], [6.0, 2.3]];
        for (i = 0; i < 4; i++) k.beam(C.bblue, 0.15, s * ch[i][0], ch[i][1], t * 0.72, s * ch[i + 1][0], ch[i + 1][1], t * 0.72);
        for (i = 1; i < 4; i++) k.beam(C.white, 0.05, s * ch[i][0], ch[i][1], t * 0.72, s * ch[i][0], 1.3, t * 0.72);
        k.box(C.bblue, 3.6, 0.14, 0.07, s * 4.4, 1.33, t * 0.72);
      }
      for (i = 0; i < 3; i++) {
        k.win(C.shadowB, 0.3, 0.5, x, 2.6 + i * 0.85, 0.76, 0, true);
        k.win(C.shadowB, 0.3, 0.5, x, 2.6 + i * 0.85, -0.76, PI, true);
      }
      k.pyr(C.slateB, 1.2, 1.5, 1.4, x, 5.2, 0);
      k.sph(C.gold, 0.1, x, 6.75, 0);
      k.box(C.dgrey, 3.6, 0.18, 1.4, s * 4.4, 1.15, 0);
      k.box(C.stone2, 0.8, 2.4, 1.8, s * 6.3, 0, 0);
      k.pyr(C.slateB, 0.9, 0.6, 1.9, s * 6.3, 2.4, 0);
    }
    var root = k.group(), basc = [];
    for (s = -1; s <= 1; s += 2) {
      var b = k.sub();
      b.box(C.dgrey, 1.3, 0.14, 1.3, -s * 0.65, -0.07, 0);
      b.box(C.bblue, 1.3, 0.16, 0.07, -s * 0.65, 0.07, 0.68);
      b.box(C.bblue, 1.3, 0.16, 0.07, -s * 0.65, 0.07, -0.68);
      var g = b.group();
      g.position.set(s * 1.3, 1.3, 0);
      g.userData.s = s;
      root.add(g); basc.push(g);
    }
    return fin(T, root, function (t) {
      var a = Math.max(0, Math.sin(t * 0.4)) * 0.7;
      for (var j = 0; j < 2; j++) basc[j].rotation.z = -basc[j].userData.s * a;
    });
  });

  def('geyser', 'גייזר איסלנדי', 'Iceland geyser', function (T) {
    var k = K(T), i, a;
    k.cyl(C.ochre, 3.2, 3.6, 0.3, 10, 0, 0, 0);
    k.cyl(C.sandL, 1.7, 2.5, 0.38, 9, 0, 0.3, 0);
    k.cyl({ c: 0x39c5c9, e: 0x06282a }, 1.35, 1.35, 0.06, 10, 0, 0.66, 0);
    for (i = 0; i < 5; i++) {
      a = i * 1.3 + 0.4;
      k.cyl(i % 2 ? C.yellow : C.green, 0.4, 0.45, 0.06, 6, Math.sin(a) * 2.8, 0.3, Math.cos(a) * 2.8);
    }
    k.box(C.dgrey, 0.7, 0.5, 0.6, -2.5, 0.25, 1.3, 0.5);
    k.box(C.dgrey, 0.5, 0.35, 0.5, 2.6, 0.25, -1.0, 1.1);
    k.box(C.slate, 0.6, 0.4, 0.5, 1.9, 0.25, 2.2, 0.2);
    var root = k.group(), c = k.sub();
    c.cyl(C.spray, 0.3, 0.55, 4.6, 7, 0, 0, 0);
    c.cyl(C.white, 0.55, 0.9, 0.5, 7, 0, 0, 0);
    c.sph(C.white, 0.7, 0, 4.7, 0);
    c.sph(C.spray, 0.5, 0.5, 4.1, 0.2);
    c.sph(C.spray, 0.45, -0.45, 3.8, -0.2);
    c.sph(C.white, 0.42, 0.1, 5.4, 0.1);
    c.sph(C.spray, 0.35, -0.3, 2.6, 0.3);
    var col = c.group();
    col.position.set(0, 0.7, 0);
    root.add(col);
    return fin(T, root, function (t) {
      var cy = t % 6, e = cy < 3.6 ? Math.sin(PI * cy / 3.6) : 0, h = 0.06 + 0.94 * Math.pow(e, 0.6);
      col.scale.set(0.55 + 0.45 * h, h, 0.55 + 0.45 * h);
    });
  });

  /* ============================== NORWAY ============================== */

  def('staveChurch', 'כנסיית עץ נורווגית', 'Norwegian stave church', function (T) {
    var k = K(T), W = 0x8a4f2a, Rf = C.tar, s;
    k.box(W, 3.4, 1.0, 4.6, 0, 0, 0);
    k.gable(Rf, 3.9, 1.0, 5.1, 0, 1.0, 0);
    k.box(W, 2.2, 1.5, 3.4, 0, 1.5, 0);
    k.gable(Rf, 2.8, 1.6, 3.9, 0, 3.0, 0);
    k.box(W, 1.2, 1.2, 1.8, 0, 4.0, 0);
    k.gable(Rf, 1.7, 1.4, 2.3, 0, 5.2, 0);
    k.box(W, 0.55, 0.8, 0.55, 0, 6.1, 0);
    k.pyr(Rf, 0.9, 1.9, 0.9, 0, 6.9, 0);
    k.cross(C.gold, 0.5, 0, 8.75, 0);
    for (s = -1; s <= 1; s += 2) {
      k.beam(C.gold, 0.12, 0, 4.5, s * 1.9, 0, 5.1, s * 2.5);
      k.beam(C.gold, 0.1, 0, 6.5, s * 1.1, 0, 7.0, s * 1.55);
      k.beam(C.gold, 0.1, 0, 1.95, s * 2.5, 0, 2.35, s * 2.95);
      k.win(C.shadow, 0.2, 0.5, 0.6, 2.0, s * 1.71, s > 0 ? 0 : PI, true);
      k.win(C.shadow, 0.2, 0.5, -0.6, 2.0, s * 1.71, s > 0 ? 0 : PI, true);
    }
    k.box(W, 1.2, 1.3, 0.8, 0, 0, 2.6);
    k.gable(Rf, 1.7, 0.9, 1.1, 0, 1.3, 2.65);
    k.win(C.red, 0.5, 0.95, 0, 0, 3.02, 0, true);
    k.cyl(W, 0.9, 0.9, 1.4, 8, 0, 0, -2.5);
    k.cone(Rf, 1.15, 1.3, 8, 0, 1.4, -2.5);
    return fin(T, k.group());
  });

  def('vikingShip', 'ספינת ויקינגים', 'Viking longship', function (T) {
    var k = K(T), i, s, cols = [C.red, C.yellow, C.blue, C.white, C.red];
    k.add(C.water, new T.CylinderGeometry(1, 1, 0.1, 14).translate(0, 0.05, 0), 0, 0, 0, 0, 0, 0, 3.7, 1, 1.9);
    k.extr(C.wood, [[-2.6, 1.15], [-2.0, 0.45], [-1.0, 0.18], [1.0, 0.18], [2.0, 0.45], [2.6, 1.15], [1.9, 0.98], [1.0, 0.9], [-1.0, 0.9], [-1.9, 0.98]], 0.8, 0, 0, 0);
    k.extr(C.wood, [[-1.5, 0.28], [1.5, 0.28], [1.8, 0.92], [-1.8, 0.92]], 1.4, 0, 0, 0);
    k.box(C.dwood, 3.6, 0.09, 1.46, 0, 0.9, 0);
    k.beam(C.dwood, 0.24, 2.3, 0.8, 0, 2.9, 1.8, 0);
    k.beam(C.dwood, 0.22, 2.9, 1.75, 0, 2.95, 2.6, 0);
    k.box(C.gold, 0.6, 0.28, 0.24, 3.1, 2.5, 0);
    k.box(C.red, 0.2, 0.1, 0.26, 3.32, 2.46, 0);
    k.beam(C.dwood, 0.24, -2.3, 0.8, 0, -2.9, 1.8, 0);
    k.beam(C.dwood, 0.22, -2.9, 1.75, 0, -2.8, 2.5, 0);
    k.box(C.gold, 0.36, 0.22, 0.22, -2.62, 2.45, 0);
    for (s = -1; s <= 1; s += 2) {
      for (i = 0; i < 5; i++) {
        k.cyl(cols[i], 0.28, 0.28, 0.07, 8, -1.3 + i * 0.65, 0.78, s * 0.71, 0, s * PI / 2);
        if (i < 4) k.beam(C.wood2, 0.06, -0.95 + i * 0.65, 0.85, s * 0.7, -1.3 + i * 0.65, 0.1, s * 1.65);
      }
    }
    k.cyl(C.dwood, 0.07, 0.1, 3.7, 6, 0, 0.6, 0);
    k.box(C.dwood, 0.11, 0.11, 2.8, 0.05, 4.0, 0);
    k.box(C.white, 0.08, 2.1, 2.6, 0.05, 1.9, 0);
    for (i = 0; i < 4; i++) k.box(C.red, 0.11, 2.1, 0.371, 0.05, 1.9, -1.114 + i * 0.743);
    var root = k.group();
    root.rotation.y = -0.7; /* three-quarter view: bow towards front-right, so hull and sail both read */
    return fin(T, root);
  });

  /* ============================== SWEDEN & DENMARK ============================== */

  def('dalaHorse', 'סוס דאלה שוודי', 'Swedish Dala horse', function (T) {
    var k = K(T), d = 1.07;
    var hd = 0.66;
    /* body and legs: thick slab; neck and head: narrower, with ear and down-turned muzzle */
    k.extr(C.red, [[-1.55, 0], [-0.75, 0], [-0.7, 1.25], [0.45, 1.25], [0.4, 0], [1.2, 0], [1.3, 1.7], [1.45, 2.5], [0.9, 3.0],
      [0.2, 2.8], [-0.6, 2.65], [-1.4, 2.7], [-1.75, 2.3], [-1.7, 1.2]], 1.0, 0, 0, 0);
    k.extr(C.red, [[0.3, 2.5], [1.4, 1.9], [1.55, 2.5], [1.8, 2.85], [2.3, 2.4], [2.7, 2.55], [2.66, 3.0], [2.15, 3.65], [2.05, 4.25],
      [1.7, 3.85], [1.2, 3.75], [0.6, 3.3]], hd, 0, 0, 0);
    k.box(C.blue, 0.95, 0.8, d, -0.15, 1.95, 0);
    k.box(C.white, 1.1, 0.12, d + 0.03, -0.15, 1.88, 0);
    k.box(C.yellow, 0.5, 0.32, d + 0.05, -0.15, 2.2, 0);
    k.box(C.white, 0.16, 0.72, d, 1.02, 1.3, 0, 0, 0, 0.3);
    k.box(C.green, 0.16, 0.72, d, 0.78, 1.32, 0, 0, 0, 0.3);
    k.box(C.white, 0.16, 0.7, d, -1.2, 1.6, 0, 0, 0, -0.2);
    k.box(C.green, 0.16, 0.7, d, -0.97, 1.6, 0, 0, 0, -0.2);
    k.beam(C.white, 0.26, 0.55, 3.2, 0, 1.6, 3.8, 0);
    k.beam(C.blue, 0.18, 0.7, 3.4, 0, 1.5, 3.87, 0);
    k.box(C.blue, 0.13, 0.62, hd + 0.07, 2.12, 2.78, 0, 0, 0, 0.45);
    k.box(C.yellow, 0.62, 0.11, hd + 0.07, 1.85, 3.38, 0, 0, 0, -0.85);
    k.box(C.black, 0.15, 0.15, hd + 0.05, 2.2, 3.2, 0);
    k.box(C.white, 0.86, 0.15, d, -1.1, 0.25, 0);
    k.box(C.white, 0.86, 0.15, d, 0.9, 0.25, 0);
    k.box(C.yellow, 0.86, 0.1, d, -1.1, 0.48, 0);
    k.box(C.yellow, 0.86, 0.1, d, 0.9, 0.48, 0);
    var root = k.group();
    root.rotation.y = -0.3; /* shown in profile (head to the right, slightly towards the viewer) */
    return fin(T, root);
  });

  def('swedishRedCottage', 'בקתה שוודית אדומה עם דגל', 'Swedish red cottage with flagpole', function (T) {
    var k = K(T), s, t;
    k.box(C.grey, 4.1, 0.15, 2.7, 0, 0, 0);
    k.box(C.falu, 4.0, 1.8, 2.6, 0, 0, 0);
    k.gable(C.falu, 2.6, 1.3, 4.0, 0, 1.8, 0, PI / 2);
    k.roof2(C.slate, 2.6, 1.3, 4.5, 0, 1.8, 0, PI / 2, 0.16, 0.3);
    k.box(C.brick, 0.45, 0.8, 0.45, 0.9, 2.7, 0);
    for (s = -1; s <= 1; s += 2) {
      for (t = -1; t <= 1; t += 2) k.box(C.white, 0.16, 1.8, 0.16, s * 2.0, 0, t * 1.3);
      k.win(C.white, 0.7, 0.8, s * 1.25, 0.65, 1.31);
      k.win(C.shadowB, 0.5, 0.6, s * 1.25, 0.75, 1.33);
      k.box(C.white, 0.06, 0.6, 0.04, s * 1.25, 0.75, 1.33);
      k.win(C.white, 0.6, 0.6, s * 2.01, 2.05, 0, s * PI / 2);
    }
    k.win(C.white, 0.7, 1.25, 0, 0, 1.31);
    k.win(C.dgreen, 0.5, 1.12, 0, 0, 1.33);
    k.box(C.white, 1.1, 0.08, 0.5, 0, 1.3, 1.5);
    k.cyl(C.white, 0.05, 0.07, 5.2, 6, -3.0, 0, 1.5);
    k.sph(C.gold, 0.11, -3.0, 5.25, 1.5);
    var root = k.group(), f = k.sub();
    f.box(C.blue, 1.7, 1.06, 0.05, 0.9, 0, 0);
    f.box(C.yellow, 1.7, 0.22, 0.09, 0.9, 0.42, 0);
    f.box(C.yellow, 0.22, 1.06, 0.09, 0.6, 0, 0);
    var flag = f.group();
    flag.position.set(-3.0, 4.0, 1.5);
    root.add(flag);
    return fin(T, root, function (t) { flag.rotation.y = Math.sin(t * 2.2) * 0.3; });
  });

  /* ============================== FINLAND & BALTICS ============================== */

  def('lighthouse', 'מגדלור אדום-לבן', 'Red and white lighthouse', function (T) {
    var k = K(T), i;
    k.cyl(C.grey, 2.4, 3.0, 0.7, 7, 0, 0, 0, 0.3);
    k.cyl(C.grey2, 1.5, 2.0, 0.5, 6, 0.1, 0.7, 0);
    for (i = 0; i < 5; i++) k.cyl(i % 2 ? C.white : C.red, 1.0 - (i + 1) * 0.08, 1.0 - i * 0.08, 1.0, 10, 0.1, 1.2 + i, 0, PI / 10);
    k.cyl(C.black, 0.95, 0.95, 0.13, 10, 0.1, 6.2, 0);
    k.cyl(C.glass, 0.5, 0.5, 0.75, 8, 0.1, 6.33, 0);
    k.cone(C.red, 0.72, 0.65, 8, 0.1, 7.08, 0);
    k.sph(C.black, 0.1, 0.1, 7.78, 0);
    k.win(C.shadowB, 0.42, 0.75, 0.1, 1.2, 0.98, 0, true);
    k.win(C.shadowB, 0.24, 0.34, 0.1, 3.6, 0.8);
    k.box(C.white, 1.3, 0.8, 1.0, -1.6, 0.7, 0.5);
    k.gable(C.red, 1.2, 0.5, 1.45, -1.6, 1.5, 0.5, PI / 2);
    k.win(C.shadowB, 0.3, 0.3, -1.6, 0.95, 1.01);
    return fin(T, k.group());
  });

  def('saunaCabin', 'בקתת סאונה פינית', 'Finnish sauna cabin', function (T) {
    var k = K(T), i, s, t;
    k.box(C.wood, 3.0, 1.6, 2.4, 0, 0, 0);
    for (i = 1; i < 4; i++) k.box(C.dwood, 3.04, 0.05, 2.44, 0, i * 0.4, 0);
    for (s = -1; s <= 1; s += 2) for (t = -1; t <= 1; t += 2) k.box(C.dwood, 0.22, 1.6, 0.22, s * 1.55, 0, t * 1.25);
    k.gable(C.wood, 3.0, 1.1, 2.4, 0, 1.6, 0);
    k.roof2(C.slate, 3.0, 1.1, 3.9, 0, 1.6, 0.55, 0, 0.16, 0.4);
    k.box(C.wood2, 3.0, 0.15, 1.2, 0, 0, 1.8);
    k.box(C.dwood, 0.13, 1.45, 0.13, 1.38, 0.15, 2.3);
    k.box(C.dwood, 0.13, 1.45, 0.13, -1.38, 0.15, 2.3);
    k.win(C.dwood, 0.62, 1.2, -0.6, 0.15, 1.21);
    k.win(C.glass, 0.55, 0.5, 0.7, 0.7, 1.21);
    k.cyl(C.dgrey, 0.13, 0.13, 1.1, 6, 0.8, 2.1, -0.6);
    k.cyl(C.dgrey, 0.2, 0.2, 0.08, 6, 0.8, 3.2, -0.6);
    k.cyl(C.wood2, 0.42, 0.36, 0.55, 8, 2.2, 0, 1.6);
    k.cyl(C.water, 0.36, 0.36, 0.04, 8, 2.2, 0.53, 1.6);
    k.box(C.dwood, 0.9, 0.55, 0.45, -2.1, 0, 0.2);
    k.box(C.wood2, 0.92, 0.12, 0.47, -2.1, 0.2, 0.2);
    var root = k.group(), puffs = [], pm = new T.MeshLambertMaterial({ color: 0xf2f2f2 });
    pm.flatShading = true;
    var pg = new T.IcosahedronGeometry(1, 0);
    pg.computeVertexNormals();
    for (i = 0; i < 3; i++) { var p = new T.Mesh(pg, pm); root.add(p); puffs.push(p); }
    function tick(t) {
      for (var j = 0; j < 3; j++) {
        var u = (t * 0.22 + j / 3) % 1;
        puffs[j].position.set(0.8 + u * 0.6, 3.4 + u * 1.9, -0.6);
        puffs[j].scale.setScalar(0.22 + 0.4 * Math.sin(u * PI) + u * 0.12);
      }
    }
    tick(0);
    return fin(T, root, tick, [[0.8, 5.6, -0.6]]); /* bounds include the whole smoke path */
  });

  /* ============================== CZECHIA / POLAND / SLOVAKIA / HUNGARY ============================== */

  def('pragueCastle', 'מצודת פראג', 'Prague Castle', function (T) {
    var k = K(T), G = C.gothic, i;
    k.box(C.green, 9.8, 0.4, 4.6, 0, 0, -0.2);
    var y = 0.4;
    k.box(C.cream, 9.0, 1.5, 1.3, 0, y, 1.2);
    k.gable(C.roof, 1.5, 0.7, 9.1, 0, y + 1.5, 1.2, PI / 2);
    for (i = 0; i < 15; i++) k.win(C.shadow, 0.22, 0.4, -4.06 + i * 0.58, y + 0.7, 1.86);
    k.box(C.cream, 9.0, 1.9, 1.0, 0, y, -1.8);
    k.gable(C.roof, 1.2, 0.6, 9.1, 0, y + 1.9, -1.8, PI / 2);
    k.box(C.white, 1.2, 2.0, 1.5, -4.0, y, 1.2);
    k.pyr(C.roof, 1.35, 0.9, 1.65, -4.0, y + 2.0, 1.2);
    k.box(C.white, 1.2, 2.0, 1.5, 4.0, y, 1.2);
    k.pyr(C.roof, 1.35, 0.9, 1.65, 4.0, y + 2.0, 1.2);
    k.box(G, 4.2, 3.0, 1.2, 0.3, y, -0.3);
    k.gable(C.copper, 1.3, 1.1, 4.2, 0.3, y + 3.0, -0.3, PI / 2);
    k.box(G, 0.56, 4.3, 0.56, -2.0, y, -0.62);
    k.pyr(G, 0.62, 2.3, 0.62, -2.0, y + 4.3, -0.62);
    k.box(G, 0.56, 4.3, 0.56, -2.0, y, 0.02);
    k.pyr(G, 0.62, 2.3, 0.62, -2.0, y + 4.3, 0.02);
    k.box(G, 0.95, 4.7, 0.95, 0.4, y, 0.25);
    k.cyl(C.copper, 0.32, 0.6, 0.45, 8, 0.4, y + 4.7, 0.25);
    k.onion(C.copper, 0.46, 0.4, y + 5.1, 0.25, 8);
    k.sph(C.gold, 0.11, 0.4, y + 6.3, 0.25);
    k.cyl(C.gold, 0.3, 0.3, 0.05, 8, 0.4, y + 3.9, 0.73, 0, PI / 2);
    k.cyl(G, 0.6, 0.6, 3.0, 8, 2.4, y, -0.3);
    k.cone(C.copper, 0.72, 1.1, 8, 2.4, y + 3.0, -0.3);
    for (i = 0; i < 5; i++) {
      var x = -1.4 + i * 0.75;
      if (Math.abs(x - 0.4) > 0.5) k.pyr(G, 0.17, 0.75, 0.17, x, y + 3.0, 0.3);
      k.win(C.shadowB, 0.2, 1.1, x + 0.37, y + 1.5, 0.31, 0, true);
    }
    return fin(T, k.group());
  });

  def('charlesBridgeTower', 'מגדל גשר קארל בפראג', 'Charles Bridge Tower', function (T) {
    var k = K(T), G = C.gothic, s, t, i, zt = -1.2, y = 1.3;
    k.box(C.water, 4.8, 0.1, 8.2, 0, 0, 1.5);
    k.arch(C.stone3, 2.6, y, 2.0, 1.8, 0.95, 0, 0, 1.3, PI / 2);
    k.arch(C.stone3, 2.6, y, 2.0, 1.8, 0.95, 0, 0, 3.9, PI / 2);
    k.box(C.stone3, 2.5, y, 2.5, 0, 0, zt);
    k.cyl(C.stone3, 0.5, 0.6, 1.0, 3, 1.2, 0, 2.6, PI / 2);
    k.cyl(C.stone3, 0.5, 0.6, 1.0, 3, -1.2, 0, 2.6, -PI / 2);
    for (s = -1; s <= 1; s += 2) {
      k.box(C.stone2, 0.16, 0.32, 5.2, s * 0.92, y, 2.6);
      for (i = 0; i < 3; i++) {
        var z = 0.6 + i * 2.0;
        k.box(C.stone2, 0.28, 0.4, 0.28, s * 0.98, y, z);
        k.box(C.dgrey, 0.17, 0.55, 0.17, s * 0.98, y + 0.4, z);
        k.sph(C.gold, 0.09, s * 0.98, y + 1.05, z);
      }
      k.arch(G, 2.2, 2.6, 0.5, 1.05, 1.95, 0, y, zt + s * 0.85, 0, 1.05);
      k.box(G, 0.58, 2.6, 1.2, s * 0.81, y, zt);
      k.cyl(C.gold, 0.02, 0.05, 0.6, 4, s * 0.8, y + 7.7, zt);
      k.sph(C.gold, 0.09, s * 0.8, y + 8.3, zt);
      for (t = -1; t <= 1; t += 2) {
        k.cyl(G, 0.2, 0.2, 1.0, 6, s * 1.05, y + 4.5, zt + t * 1.05);
        k.cone(C.slate, 0.27, 1.1, 6, s * 1.05, y + 5.5, zt + t * 1.05);
        k.sph(C.gold, 0.08, s * 1.05, y + 6.65, zt + t * 1.05);
      }
    }
    k.box(G, 2.2, 2.5, 2.2, 0, y + 2.6, zt);
    k.box(C.stone3, 2.4, 0.2, 2.4, 0, y + 5.1, zt);
    k.box(C.gold, 1.7, 0.1, 0.06, 0, y + 2.75, zt + 1.1);
    for (i = 0; i < 4; i++) k.box(i % 2 ? C.white : C.red, 0.22, 0.28, 0.05, -0.6 + i * 0.4, y + 2.95, zt + 1.11);
    for (i = -1; i <= 1; i++) k.win(C.shadow, 0.34, 0.8, i * 0.6, y + 3.7, zt + 1.12, 0, true);
    k.gable(C.slate, 2.3, 2.6, 2.3, 0, y + 5.3, zt, PI / 2);
    return fin(T, k.group());
  });

  def('budapestParliament', 'הפרלמנט של בודפשט', 'Budapest Parliament', function (T) {
    var k = K(T), W = 0xefe6d2, Mr = C.maroon, s, i, a;
    k.box(C.water, 10.8, 0.08, 1.6, 0, 0, 2.3);
    k.box(C.stone2, 10.6, 0.25, 0.5, 0, 0, 1.55);
    k.box(W, 10, 1.7, 2.2, 0, 0, 0);
    k.gable(Mr, 2.2, 0.8, 10, 0, 1.7, 0, PI / 2);
    k.box(W, 2.6, 2.6, 3.0, 0, 0, 0);
    k.cyl(W, 1.12, 1.16, 1.0, 12, 0, 2.6, 0);
    k.lathe(Mr, [[1.16, 0], [1.1, 0.7], [0.85, 1.4], [0.45, 1.9], [0.14, 2.15]], 12, 0, 3.6, 0);
    k.cone(Mr, 0.17, 1.7, 6, 0, 5.7, 0);
    k.sph(C.gold, 0.1, 0, 7.45, 0);
    for (i = 0; i < 8; i++) {
      a = i * PI / 4 + PI / 8;
      k.cone(W, 0.13, 1.0, 4, Math.sin(a) * 1.18, 2.6, Math.cos(a) * 1.18);
    }
    for (s = -1; s <= 1; s += 2) {
      k.box(W, 0.46, 3.4, 0.46, s * 1.0, 0, 1.5);
      k.pyr(Mr, 0.52, 1.6, 0.52, s * 1.0, 3.4, 1.5);
      k.box(W, 1.5, 2.1, 2.6, s * 4.4, 0, 0);
      k.pyr(Mr, 1.6, 1.1, 2.7, s * 4.4, 2.1, 0);
      k.box(W, 1.6, 2.1, 2.5, s * 2.5, 0, 0);
      k.pyr(Mr, 1.7, 1.0, 2.6, s * 2.5, 2.1, 0);
      for (i = -1; i <= 1; i += 2) {
        k.pyr(W, 0.2, 0.95, 0.2, s * 4.4 + i * 0.68, 2.1, 1.22);
        k.pyr(W, 0.2, 0.95, 0.2, s * 2.5 + i * 0.72, 2.1, 1.17);
      }
      k.pyr(W, 0.18, 0.8, 0.18, s * 3.45, 1.7, 1.05);
      k.pyr(W, 0.18, 0.8, 0.18, s * 1.5, 1.7, 1.05);
      for (i = 0; i < 3; i++) {
        k.win(C.shadow, 0.26, 0.55, s * 4.4 + (i - 1) * 0.45, 0.2, 1.32, 0, true);
        k.win(C.shadow, 0.26, 0.55, s * 4.4 + (i - 1) * 0.45, 1.05, 1.32, 0, true);
        k.win(C.shadow, 0.26, 0.55, s * 2.5 + (i - 1) * 0.45, 0.2, 1.27, 0, true);
        k.win(C.shadow, 0.26, 0.55, s * 2.5 + (i - 1) * 0.45, 1.05, 1.27, 0, true);
      }
      for (i = 0; i < 2; i++) {
        k.win(C.shadow, 0.24, 0.5, s * (3.25 + i * 0.4), 0.2, 1.12, 0, true);
        k.win(C.shadow, 0.24, 0.5, s * (3.25 + i * 0.4), 1.0, 1.12, 0, true);
      }
    }
    k.win(C.shadow, 0.5, 1.2, 0, 0.25, 1.52, 0, true);
    k.win(C.shadow, 0.3, 0.8, 0.55, 1.2, 1.52, 0, true);
    k.win(C.shadow, 0.3, 0.8, -0.55, 1.2, 1.52, 0, true);
    return fin(T, k.group());
  });

  /* ============================== WESTERN BALKANS ============================== */

  def('mostarBridge', 'הגשר הישן במוסטר', 'Mostar Old Bridge', function (T) {
    var k = K(T), yc = 0.623, r = 2.627, pts = [[-3.8, 2.5], [-3.8, 1.0], [-2.6, 1.0]], i, s, L = 0xe8dfc9, Rk = 0xb9ab94;
    k.box(C.turq, 12.2, 0.12, 4.6, 0, 0, 0);
    for (i = 1; i < 10; i++) { var x = -2.6 + 5.2 * i / 10; pts.push([x, yc + Math.sqrt(r * r - x * x)]); }
    pts.push([2.6, 1.0], [3.8, 1.0], [3.8, 2.5], [0, 3.7]);
    k.extr(L, pts, 1.1, 0, 0, 0);
    for (s = -1; s <= 1; s += 2) {
      k.cyl(Rk, 1.9, 2.4, 2.4, 6, s * 4.4, 0, 0, 0.3);
      k.cyl(C.green, 1.7, 1.9, 0.14, 6, s * 4.4, 2.4, 0, 0.3);
      k.box(Rk, 1.2, 1.3, 1.4, s * 2.9, 0, 0.2, 0.3);
      k.beam(C.white, 0.11, s * 3.8, 2.62, 0.5, 0, 3.82, 0.5);
      k.beam(C.white, 0.11, s * 3.8, 2.62, -0.5, 0, 3.82, -0.5);
    }
    k.box(C.stone2, 1.1, 2.2, 1.2, -4.5, 2.4, -0.3);
    k.pyr(C.dgrey, 1.3, 0.7, 1.4, -4.5, 4.6, -0.3);
    k.win(C.shadow, 0.2, 0.4, -4.5, 3.7, 0.31);
    k.cyl(C.stone2, 0.72, 0.72, 1.9, 8, 4.5, 2.4, 0);
    k.cone(C.dgrey, 0.88, 0.7, 8, 4.5, 4.3, 0);
    k.box(C.white, 0.8, 0.65, 0.7, -4.7, 2.4, 1.0);
    k.gable(C.roof, 0.8, 0.4, 0.9, -4.7, 3.05, 1.0, PI / 2);
    k.box(C.white, 0.8, 0.65, 0.7, 4.8, 2.4, -1.0);
    k.gable(C.roof, 0.8, 0.4, 0.9, 4.8, 3.05, -1.0, PI / 2);
    return fin(T, k.group());
  });

  def('bledIslandChurch', 'כנסיית האי באגם בלד', 'Lake Bled island church', function (T) {
    var k = K(T), i, a;
    k.cyl(C.water, 5.2, 5.2, 0.1, 20, 0, 0, 0);
    k.cyl(C.stone2, 3.55, 3.65, 0.3, 10, 0, 0.1, 0);
    k.cyl(C.green, 3.0, 3.5, 0.8, 10, 0, 0.1, 0);
    for (i = 0; i < 10; i++) {
      a = 1.15 + i * 0.44;
      var rr = 2.3 + (i % 2) * 0.35;
      k.cone(i % 3 ? C.dgreen : C.green, 0.55, 1.3 + (i % 3) * 0.25, 6, Math.sin(a) * rr, 0.85, Math.cos(a) * rr);
    }
    k.box(C.white, 1.3, 1.4, 2.3, -0.4, 0.9, -0.4);
    k.gable(C.roof, 1.5, 0.8, 2.5, -0.4, 2.3, -0.4);
    k.win(C.shadow, 0.3, 0.7, -0.4, 1.3, 0.76, 0, true);
    k.box(C.white, 0.78, 3.3, 0.78, 0.95, 0.9, 0.4);
    k.win(C.shadow, 0.26, 0.5, 0.95, 3.4, 0.8, 0, true);
    k.win(C.shadow, 0.26, 0.5, 1.35, 3.4, 0.4, PI / 2, true);
    k.cyl(C.gold, 0.2, 0.2, 0.04, 8, 0.95, 2.7, 0.79, 0, PI / 2);
    k.pyr(C.slate, 0.95, 0.5, 0.95, 0.95, 4.2, 0.4);
    k.cone(C.slate, 0.3, 1.7, 6, 0.95, 4.55, 0.4);
    k.sph(C.gold, 0.1, 0.95, 6.3, 0.4);
    k.box(C.marble, 1.0, 0.14, 1.9, 0, 0.42, 2.55, 0, 0.5);
    k.box(C.cream, 1.3, 0.8, 0.9, -1.7, 0.9, 1.1);
    k.gable(C.roof, 1.1, 0.5, 1.5, -1.7, 1.7, 1.1, PI / 2);
    /* pletna boat */
    k.box(C.wood, 0.5, 0.2, 1.4, 2.6, 0.1, 3.4, 0.7);
    k.box(C.red, 0.56, 0.07, 0.9, 2.6, 0.72, 3.4, 0.7);
    k.box(C.white, 0.58, 0.08, 0.3, 2.6, 0.72, 3.4, 0.7);
    k.box(C.dwood, 0.06, 0.45, 0.06, 2.6, 0.28, 3.4);
    return fin(T, k.group());
  });

  /* ============================== ROMANIA / BULGARIA / GREECE / UKRAINE ============================== */

  def('parthenon', 'הפרתנון', 'Parthenon', function (T) {
    var k = K(T), Mb = C.marble, i, s;
    k.box(C.marble2, 6.5, 0.25, 5.9, 0, 0, 0);
    k.box(Mb, 6.2, 0.25, 5.6, 0, 0.25, 0);
    k.box(Mb, 5.9, 0.25, 5.3, 0, 0.5, 0);
    for (s = -1; s <= 1; s += 2) {
      for (i = 0; i < 8; i++) k.cyl(Mb, 0.17, 0.21, 2.4, 6, -2.6 + i * 0.743, 0.75, s * 2.3);
      for (i = 1; i < 6; i++) k.cyl(Mb, 0.17, 0.21, 2.4, 6, s * 2.6, 0.75, -2.3 + i * 0.767);
    }
    k.box(C.marble2, 4.2, 2.4, 3.6, 0, 0.75, 0);
    k.win(C.shadow, 0.7, 1.5, 0, 0.75, 1.81);
    k.box(Mb, 5.75, 0.45, 5.15, 0, 3.15, 0);
    k.box(C.sky, 5.78, 0.13, 5.18, 0, 3.32, 0);
    k.gable(Mb, 5.9, 1.0, 5.2, 0, 3.6, 0);
    k.roof2(C.stone, 5.9, 1.0, 5.4, 0, 3.6, 0, 0, 0.09, 0.12);
    k.box(C.gold, 0.2, 0.3, 0.1, 0, 4.62, 2.7);
    return fin(T, k.group());
  });

  def('branCastle', 'טירת בראן (דרקולה)', 'Bran Castle (Dracula)', function (T) {
    var k = K(T), i, a, by = 2.8;
    k.cyl(C.green, 2.9, 3.6, 0.8, 9, 0, 0, 0);
    k.cyl(C.grey, 2.2, 2.8, 2.0, 6, 0, 0.8, 0, 0.4);
    for (i = 0; i < 5; i++) {
      a = 0.9 + i * 1.2;
      k.cone(C.dgreen, 0.4, 1.2, 6, Math.sin(a) * 3.0, 0.5, Math.cos(a) * 3.0);
    }
    k.box(C.cream, 2.4, 2.2, 2.0, 0, by, 0);
    k.gable(C.roof, 2.2, 1.5, 2.6, 0, by + 2.2, 0, PI / 2);
    k.box(C.cream, 1.0, 3.8, 1.0, -1.3, by, -0.4);
    k.pyr(C.roof, 1.25, 1.8, 1.25, -1.3, by + 3.8, -0.4);
    k.cyl(C.gold, 0.02, 0.04, 0.5, 4, -1.3, by + 5.6, -0.4);
    k.cyl(C.cream, 0.6, 0.66, 3.0, 8, 1.4, by, 0.6);
    k.cone(C.roof, 0.82, 1.5, 8, 1.4, by + 3.0, 0.6);
    k.box(C.white, 0.72, 2.9, 0.72, -0.5, by, 1.0);
    k.pyr(C.roof, 0.92, 1.2, 0.92, -0.5, by + 2.9, 1.0);
    k.box(C.dwood, 1.0, 0.45, 0.36, 0.42, by + 1.4, 1.08);
    k.box(C.roof, 1.1, 0.1, 0.46, 0.42, by + 1.95, 1.08);
    k.win(C.shadow, 0.22, 0.42, -0.5, by + 2.1, 1.37, 0, true);
    k.win(C.shadow, 0.22, 0.42, -0.5, by + 0.9, 1.37, 0, true);
    k.win(C.shadow, 0.22, 0.42, -1.3, by + 3.0, 0.11, 0, true);
    k.win(C.shadow, 0.22, 0.4, 0.3, by + 0.5, 1.01, 0, true);
    k.win(C.shadow, 0.22, 0.4, 0.7, by + 0.5, 1.01, 0, true);
    return fin(T, k.group());
  });

  def('rilaMonastery', 'מנזר רילה', 'Rila Monastery', function (T) {
    var k = K(T), i, j, s, cx = -0.6, cz = 0.4;
    k.box(0xe6dcc4, 9.6, 0.08, 6.4, 0, 0, -0.2);
    /* residential wings with striped arcades */
    k.box(C.white, 9.0, 2.6, 1.0, 0, 0, -2.8);
    k.gable(C.roof, 1.3, 0.6, 9.2, 0, 2.6, -2.8, PI / 2);
    k.box(C.white, 1.0, 2.6, 4.6, 4.0, 0, -0.5);
    k.gable(C.roof, 1.3, 0.6, 4.8, 4.0, 2.6, -0.5);
    for (j = 0; j < 3; j++) {
      k.box(C.brick, 9.02, 0.1, 1.02, 0, 0.72 + j * 0.85, -2.8);
      k.box(C.brick, 1.02, 0.1, 4.62, 4.0, 0.72 + j * 0.85, -0.5);
      for (i = 0; i < 10; i++) k.win(C.shadow, 0.42, 0.55, -3.9 + i * 0.75, 0.12 + j * 0.85, -2.28, 0, true);
      for (i = 0; i < 5; i++) k.win(C.shadow, 0.42, 0.55, 3.48, 0.12 + j * 0.85, -2.2 + i * 0.75, -PI / 2, true);
    }
    /* striped church */
    for (i = 0; i < 6; i++) k.box(i % 2 ? C.brick : C.white, 3.0, 0.35, 2.6, cx, i * 0.35, cz);
    k.box(C.roof, 3.2, 0.12, 2.8, cx, 2.1, cz);
    for (i = -1; i <= 1; i++) {
      k.arch(C.white, 1.0, 1.5, 0.3, 0.68, 1.2, cx + i, 0, cz + 1.75);
      k.dome(C.lead, 0.32, 0.28, 6, cx + i, 1.6, cz + 1.6);
    }
    for (i = -2; i <= 1; i++) for (j = 0; j < 2; j++) k.box(j % 2 ? C.white : C.black, 0.16, 0.48, 0.34, cx + i + 0.5, j * 0.48, cz + 1.75);
    k.box(C.roof, 3.2, 0.12, 0.9, cx, 1.5, cz + 1.6);
    var dm = [[0, 0, 0.7, 1.0], [-1.05, 0, 0.46, 0.6], [1.05, 0, 0.46, 0.6]];
    for (i = 0; i < 3; i++) {
      var dx = cx + dm[i][0], dz = cz + dm[i][1], r = dm[i][2], h = dm[i][3];
      k.cyl(C.white, r, r, h / 3, 8, dx, 2.2, dz);
      k.cyl(C.brick, r, r, h / 3, 8, dx, 2.2 + h / 3, dz);
      k.cyl(C.white, r, r, h / 3, 8, dx, 2.2 + 2 * h / 3, dz);
      k.dome(C.lead, r * 1.12, r * 1.0, 8, dx, 2.2 + h, dz);
      k.cross(C.gold, 0.4, dx, 2.2 + h + r, dz);
    }
    /* Hrelyo tower */
    k.box(C.stone3, 1.2, 3.8, 1.2, -3.5, 0, -0.9);
    k.box(C.stone2, 1.4, 0.3, 1.4, -3.5, 3.8, -0.9);
    for (s = -1; s <= 1; s += 2) for (j = -1; j <= 1; j += 2) k.box(C.stone2, 0.32, 0.3, 0.32, -3.5 + s * 0.54, 4.1, -0.9 + j * 0.54);
    k.pyr(C.brick, 1.1, 0.5, 1.1, -3.5, 4.1, -0.9);
    k.win(C.shadow, 0.26, 0.6, -3.5, 2.6, -0.29, 0, true);
    k.win(C.shadow, 0.4, 0.7, -3.5, 0, -0.29, 0, true);
    return fin(T, k.group());
  });

  def('kievDomes', 'כיפות הזהב של קייב', 'Kyiv golden domes', function (T) {
    var k = K(T), B = C.sky, s, t, i;
    k.box(B, 3.4, 2.4, 3.4, 0, 0, 0);
    k.box(C.white, 3.6, 0.16, 3.6, 0, 2.4, 0);
    k.box(C.copper, 3.5, 0.12, 3.5, 0, 2.56, 0);
    k.box(C.white, 1.3, 1.7, 0.3, 0, 0, 1.75);
    k.gable(C.white, 1.5, 0.55, 0.4, 0, 1.7, 1.75);
    k.win(C.dwood, 0.6, 1.15, 0, 0, 1.91, 0, true);
    k.cyl(C.white, 0.75, 0.75, 1.3, 8, 0, 2.6, 0, PI / 8);
    k.onion(C.gold, 0.98, 0, 3.9, 0, 8);
    k.cross(C.gold, 0.6, 0, 6.3, 0);
    for (s = -1; s <= 1; s += 2) {
      for (t = -1; t <= 1; t += 2) {
        k.box(C.white, 0.22, 2.4, 0.22, s * 1.7, 0, t * 1.7);
        k.cyl(C.white, 0.45, 0.45, 0.75, 8, s * 1.08, 2.6, t * 1.08, PI / 8);
        k.onion(C.gold, 0.6, s * 1.08, 3.35, t * 1.08, 8);
        k.cross(C.gold, 0.4, s * 1.08, 4.8, t * 1.08);
      }
      k.win(C.white, 0.44, 1.0, s * 1.1, 0.75, 1.71, 0, true);
      k.win(C.shadowB, 0.28, 0.8, s * 1.1, 0.82, 1.73, 0, true);
      k.win(C.white, 0.44, 1.0, s * 1.71, 0.75, 0, s * PI / 2, true);
      k.win(C.shadowB, 0.28, 0.8, s * 1.73, 0.82, 0, s * PI / 2, true);
    }
    /* bell tower */
    var bx = -3.3, bz = 0.9, tiers = [[1.3, 2.1], [1.0, 1.7], [0.76, 1.2]], y = 0;
    for (i = 0; i < 3; i++) {
      var w = tiers[i][0], h = tiers[i][1];
      k.box(B, w, h, w, bx, y, bz);
      k.box(C.white, w + 0.16, 0.14, w + 0.16, bx, y + h, bz);
      k.win(C.white, w * 0.46, h * 0.62, bx, y + h * 0.2, bz + w / 2 + 0.01, 0, true);
      k.win(C.shadowB, w * 0.32, h * 0.52, bx, y + h * 0.25, bz + w / 2 + 0.03, 0, true);
      y += h + 0.14;
    }
    k.onion(C.gold, 0.6, bx, y, bz, 8);
    k.cross(C.gold, 0.45, bx, y + 1.45, bz);
    return fin(T, k.group());
  });
})();
