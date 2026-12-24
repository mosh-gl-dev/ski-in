/* models_italy.js - the church towers of the Italian mountains and what stands on them and nowhere else
 * (three.js r128; tools from models_decor.js: window.SKI_KIT).
 *
 * Same rules as models_france.js: +Y up, base on y = 0, centred in x/z, largest dimension 1, front = +Z.
 * Real sizes are in the comments: that is the scale (km) tools/reality/<space>.json gives a place.
 */
(function () {
  'use strict';
  var K = window.SKI_KIT;
  if (!K) return;
  var def = K.def, PI = Math.PI;
  var WHITE = 0xffffff, SNOW = 0xf4f8fc, SNOW_SH = 0xdbe6f0, PLASTER = 0xf5efe3, CREAM = 0xefe0c2;
  var GLASS = 0x26384d, GLASS_L = 0x5f86a6, DARK = 0x2b3036, STEEL = 0x8a929b, TIN = 0xb9c0c6, CONC = 0xb9b6af;
  var STONE = 0xa79f92, STONE_L = 0xcdc3b2, STONE_D = 0x7d766c, COPPER = 0x7fa893, GOLD = 0xe0b040, TILE = 0xa05c44, TILE_D = 0x874a37;
  var LARCH = 0x6b4a32, SHINGLE = 0x6a5a4e, REDSPIRE = 0x9c3f34;

  function nave(b, w, h, d, rise, wall, roof, z) {          // a nave along Z with its roof, snow on it
    b.post(w, h, d, wall, 0, 0, z);
    b.prism([[-w / 2, 0], [w / 2, 0], [0, rise]], d, function (nx, ny, nz) { return Math.abs(nz) > 0.9 ? wall : roof; }, 0, h, z);
    var a = Math.atan2(rise, w / 2), L = Math.sqrt(rise * rise + w * w / 4) + 0.4;
    for (var s = -1; s <= 1; s += 2) b.box(L, 0.16, d + 0.6, [roof, SNOW], s * w / 4, h + rise / 2 + 0.1, z, 0, 0, -s * a);
    for (s = -1; s <= 1; s += 2) for (var k = -1; k <= 1; k++) b.box(0.08, h * 0.42, w * 0.1, GLASS, s * (w / 2 + 0.02), h * 0.55, z + k * d * 0.27);
  }
  function four(f) { for (var i = 0; i < 4; i++) f(Math.cos(i * PI / 2), Math.sin(i * PI / 2), i * PI / 2); }
  // openings on all four sides of a tower of half width r at (x, z): n side by side
  function openings(b, x, z, r, y, w, h, n, col) {
    four(function (c, s, a) { for (var k = 0; k < n; k++) { var o = (k - (n - 1) / 2) * w * 1.5; b.box(w, h, 0.12, col || DARK, x + s * r + c * o, y, z + c * r - s * o, 0, a, 0); } });
  }
  function clock(b, x, z, r, y, q) { four(function (c, s, a) { b.cyl(q, q, 0.14, 10, WHITE, x + s * r, y, z + c * r, PI / 2 * c, 0, -PI / 2 * s, 3); b.box(q * 0.14, q * 0.8, 0.1, DARK, x + s * (r + 0.16), y + q * 0.3, z + c * (r + 0.16), 0, a, 0); }); }
  function cross(b, x, y, z, h) { b.box(0.12, h, 0.12, GOLD, x, y + h / 2, z); b.box(h * 0.55, 0.12, 0.12, GOLD, x, y + h * 0.68, z); }

  // ------------------------------------------------------------------ churches
  // South Tyrol: white walls, a slim tower and a needle of red shingles on four sharp gables (38 m)
  def('churchTirol', 'כנסייה דרום־טירולית', 'Church of South Tyrol with its red needle', function (b) {
    nave(b, 8.4, 7, 17, 6.4, PLASTER, 0x6d4a3a, -4);
    b.post(5.0, 19.5, 5.0, PLASTER, 0, 0, 6);
    b.box(5.3, 0.3, 5.3, STONE_L, 0, 8.5, 6); b.box(5.3, 0.3, 5.3, STONE_L, 0, 14, 6);
    openings(b, 0, 6, 2.5, 16.4, 0.8, 2.6, 2); clock(b, 0, 6, 2.5, 12, 1.15);
    four(function (c, s, a) { b.prism([[-2.6, 0], [2.6, 0], [0, 4.4]], 0.5, PLASTER, s * 2.3, 19.4, 6 + c * 2.3, 0, a, 0); });
    b.add(K.frustumTris(2.95, 0, 0, 17.5, 8, false, false, PI / 8), function (nx, ny, nz, x, y) { return ((y * 1.1) | 0) % 2 ? REDSPIRE : 0xa94b3e; }, b.mat(0, 20.6, 6));
    b.box(1.8, 3.2, 0.2, LARCH, 0, 1.6, 8.6); b.ball(0.42, GOLD, 0, 38.2, 6); cross(b, 0, 38.3, 6, 1.9);
    return b;
  });
  // Cadore, Trentino, Lombardy: the campanile stands beside its church: stone, a belfry of white stone, a pyramid on top (34 m)
  def('churchCampanile', 'כנסייה עם קמפנילה', 'Church with a campanile beside it', function (b) {
    nave(b, 9, 7.4, 18, 3.6, CREAM, TILE_D, -1);
    b.box(9.4, 0.5, 0.5, STONE_L, 0, 7.5, 8.2); b.cyl(1.15, 1.15, 0.14, 12, GLASS, 0, 6.2, 8.0, PI / 2, 0, 0, 3); b.box(1.9, 3.4, 0.2, LARCH, 0, 1.7, 8.1);
    for (var s = -1; s <= 1; s += 2) b.post(0.7, 7.4, 0.4, STONE_L, s * 3.9, 0, 8.1);
    b.cyl(3.4, 3.4, 6.2, 8, [CREAM, SNOW], 0, 0, -10); b.cyl(3.6, 0, 1.7, 8, TILE_D, 0, 6.2, -10);
    var x = 7.6, z = 3.4;
    b.post(4.8, 20, 4.8, STONE, x, 0, z);
    for (var y = 5; y <= 15; y += 5) { b.box(5.1, 0.28, 5.1, STONE_L, x, y, z); openings(b, x, z, 2.4, y - 2, 0.35, 1.3, 1); }
    b.box(5.5, 0.6, 5.5, STONE_L, x, 20.2, z); b.post(4.5, 4.6, 4.5, 0xe6ddcc, x, 20.5, z); openings(b, x, z, 2.25, 22.8, 0.95, 3.1, 2);
    b.box(5.3, 0.55, 5.3, STONE_L, x, 25.3, z); clock(b, x, z, 2.4, 17.6, 1.1);
    b.taper(4.6, 4.6, 0.15, 0.15, 7.6, SHINGLE, x, 25.5, z); b.ball(0.36, GOLD, x, 33.2, z); cross(b, x, 33.3, z, 1.6);
    return b;
  });
  // Apennines, Etna: a plain front with a gable and a round window, a square tower under a flat roof of tiles (20 m)
  def('churchApennine', 'כנסייה של האפנינים', 'Church of the Apennines', function (b) {
    nave(b, 9.4, 8, 17, 2.4, CREAM, TILE, -1);
    b.prism([[-5.2, 0], [5.2, 0], [5.2, 8.4], [0, 11.6], [-5.2, 8.4]], 0.7, 0xe4d2b0, 0, 0, 7.7);
    b.cyl(1.3, 1.3, 0.14, 12, GLASS, 0, 7.2, 8.05, PI / 2, 0, 0, 3); b.box(2.1, 3.6, 0.2, LARCH, 0, 1.8, 8.12); b.box(2.9, 0.4, 0.3, STONE_L, 0, 3.8, 8.15);
    var x = -6.9, z = 3.6;
    b.post(4.6, 15.4, 4.6, STONE_L, x, 0, z); b.box(5.0, 0.35, 5.0, STONE_L, x, 10.6, z); openings(b, x, z, 2.3, 13.1, 1.3, 2.9, 1); b.box(5.1, 0.4, 5.1, STONE_L, x, 15.5, z);
    b.taper(5.3, 5.3, 0.2, 0.2, 2.3, [TILE, 0xb87a62], x, 15.6, z); cross(b, x, 17.8, z, 1.5);
    return b;
  });

  // ------------------------------------------------------------------ rocks of the Dolomites
  // One tower of dolomite: rings of an uneven outline from y0 up to y1, steep, stepped by ledges, its north side (-Z) nearly upright.
  // broad: a block with a head of rock instead of a needle.
  function tower(b, cx, cz, rx, rz, y0, y1, seed, n, broad) {
    var rnd = function (k) { var v = Math.sin(seed * 127.1 + k * 311.7) * 43758.5453; return v - Math.floor(v); };
    n = n || 9; var L = [[0, 1.12], [0.16, 1.0], [0.18, 0.95], [0.40, 0.88], [0.42, 0.82], [0.64, 0.74], [0.66, 0.66], [0.86, 0.5], [0.88, 0.42], [0.985, 0.2]], R = [], i, k, t = [];
    if (broad) L = [[-0.2, 1.22], [0, 1.2], [0.2, 1.06], [0.22, 1.02], [0.42, 0.98], [0.44, 0.93], [0.62, 0.89], [0.64, 0.84], [0.8, 0.78], [0.82, 0.71], [0.93, 0.6], [0.965, 0.4]];
    var jit = []; for (i = 0; i < n; i++) jit.push(0.8 + 0.36 * rnd(i));
    for (k = 0; k < L.length; k++) { var ring = [], f = L[k][1]; for (i = 0; i < n; i++) { var a = (i + 0.5 * rnd(i + 40)) * 2 * PI / n, q = jit[i] * (0.94 + 0.12 * rnd(k * 17 + i));
      var z = Math.sin(a) * rz * f * q; ring.push([cx + Math.cos(a) * rx * f * q, y0 + (y1 - y0) * (L[k][0] + 0.02 * (rnd(k * 31 + i) - 0.5) * (k ? 1 : 0)), cz + z - rz * (1 - f) * 0.8]); } R.push(ring); }
    var top = [cx + rx * 0.06 * (rnd(90) - 0.5), y1, cz - rz * 0.74];
    for (k = 0; k + 1 < R.length; k++) for (i = 0; i < n; i++) { var j = (i + 1) % n, A = R[k][i], B = R[k][j], C = R[k + 1][j], D = R[k + 1][i]; t.push([A, D, C], [A, C, B]); }
    for (i = 0; i < n; i++) t.push([R[R.length - 1][i], top, R[R.length - 1][(i + 1) % n]]);
    t.forEach(function (q) { b.addOut(q, cx, cz); });
  }
  // the fan of scree and snow at the foot of a tower: from the rock at y1 down and out, 36 degrees steep, into the mountain at y0
  function scree(b, cx, cz, rx, rz, y0, y1, seed) {
    var n = 14, out = (y1 - y0) * 1.1, R = [[], [], []], rnd = function (k) { var v = Math.sin(seed * 91.7 + k * 47.3) * 43758.5453; return v - Math.floor(v); };
    for (var k = 0; k < 3; k++) for (var i = 0; i < n; i++) {
      var a = i * 2 * PI / n, f = k / 2, up = k ? 0 : (rnd(i) - 0.35) * 0.45 * (y1 - y0), o = out * f * (0.86 + 0.28 * rnd(i + 20 * k));
      R[k].push([cx + Math.cos(a) * (rx * 0.94 + o), y1 + up - (y1 - y0) * f * (k === 1 ? 1.12 : 1), cz + Math.sin(a) * (rz * 0.94 + o)]);
    }
    for (k = 0; k < 2; k++) for (i = 0; i < n; i++) { var j = (i + 1) % n, A = R[k][i], B = R[k][j], C = R[k + 1][j], D = R[k + 1][i];
      var hex = rnd(i * 3 + k + 60) > 0.86 ? 0xd9d0c6 : rnd(i * 5 + k + 90) > 0.6 ? 0xebf1f7 : 0xffffff; b.addOut([A, D, C], cx, cz, hex); b.addOut([A, C, B], cx, cz, hex); }
  }
  // a triangle that faces away from the axis of its tower
  K.Builder.prototype.addOut = function (q, cx, cz, dye) {
    var a = q[0], c = q[1], d = q[2], ux = c[0] - a[0], uy = c[1] - a[1], uz = c[2] - a[2], vx = d[0] - a[0], vy = d[1] - a[1], vz = d[2] - a[2];
    var nx = uy * vz - uz * vy, ny = uz * vx - ux * vz, nz = ux * vy - uy * vx, l = Math.sqrt(nx * nx + ny * ny + nz * nz); if (l < 1e-9) return;
    var mx = (a[0] + c[0] + d[0]) / 3 - cx, mz = (a[2] + c[2] + d[2]) / 3 - cz; if (nx * mx + nz * mz + ny * l * 1e-3 < 0 && ny < 0.2 * l || ny < -0.5 * l) { var s = c; c = d; d = s; nx = -nx; ny = -ny; nz = -nz; }
    nx /= l; ny /= l; nz /= l; var y = (a[1] + c[1] + d[1]) / 3, band = Math.sin(y * 0.055) * 0.5 + 0.5, warm = Math.sin(y * 0.021 + mx * 0.02) * 0.5 + 0.5;
    var hex = dye !== undefined ? dye : ny > 0.6 ? SNOW : band > 0.72 ? 0xc4ad97 : warm > 0.5 ? 0xedd6b6 : 0xdccab4; this._col.setHex(hex);
    [a, c, d].forEach(function (p) { this.p.push(p[0], p[1], p[2]); this.n.push(nx, ny, nz); this.c.push(this._col.r, this._col.g, this._col.b); }, this);
  };
  // a triangle that looks up
  K.Builder.prototype.addUp = function (q, hex) {
    var a = q[0], c = q[1], d = q[2], ux = c[0] - a[0], uy = c[1] - a[1], uz = c[2] - a[2], vx = d[0] - a[0], vy = d[1] - a[1], vz = d[2] - a[2];
    var nx = uy * vz - uz * vy, ny = uz * vx - ux * vz, nz = ux * vy - uy * vx, l = Math.sqrt(nx * nx + ny * ny + nz * nz); if (l < 1e-9) return; if (ny < 0) { var s = c; c = d; d = s; l = -l; }
    this._col.setHex(hex); [a, c, d].forEach(function (p) { this.p.push(p[0], p[1], p[2]); this.n.push(nx / l, ny / l, nz / l); this.c.push(this._col.r, this._col.g, this._col.b); }, this);
  };
  // Tre Cime di Lavaredo, 2,999 m: the three towers and the small ones beside them, where they stand (+Z south, +X east). The foot is
  // 2,270 m above the sea, inside the mountain (1.3 km from end to end)
  def('treCime', 'שלוש הפסגות של לבארדו', 'Tre Cime di Lavaredo', function (b) {
    tower(b, 150, 60, 200, 190, -130, 599, 3, 13, 1); tower(b, 190, 215, 120, 95, -130, 415, 5, 9, 1);                                 // Cima Grande, its south shoulder
    tower(b, -255, 120, 190, 185, -130, 573, 8, 13, 1); tower(b, -285, 270, 120, 95, -130, 455, 11, 9, 1); tower(b, -420, 235, 80, 85, -130, 420, 13); tower(b, -455, 170, 50, 60, -130, 350, 14);  // Cima Ovest, Croda degli Alpini...
    tower(b, 424, 60, 92, 105, -130, 457, 17, 11, 1); tower(b, 492, 110, 60, 65, -130, 415, 19); tower(b, 552, -40, 76, 85, -130, 389, 23, 9, 1); tower(b, 608, -90, 48, 55, -130, 299, 29);       // Cima Piccola, Punta di Frida, the smallest
    scree(b, 160, 80, 215, 205, -150, 130, 1); scree(b, -275, 160, 210, 215, -150, 120, 2); scree(b, 490, 20, 150, 150, -150, 110, 3);
    return b;
  });
  // a tower that stands alone: Vajolet, Cinque Torri (as high as 1)
  def('rockTower', 'מגדל סלע', 'Rock tower of the Dolomites', function (b) { tower(b, 0, 20, 34, 34, -18, 150, 41, 9); tower(b, 20, 34, 20, 20, -18, 104, 43, 7); return b; });

  // a crater of Etna: a cone of black ash with snow blown into its grooves, a bowl in its head (as wide as 1, 0.2 high)
  def('etnaCrater', 'לוע האטנה', 'Crater of Etna', function (b) {
    var n = 18, R = [], prof = [[500, -20], [400, 50], [310, 108], [228, 165], [210, 168], [150, 95], [70, 60]], k, i, rnd = function (q) { var v = Math.sin(q * 91.7 + 7) * 43758.5453; return v - Math.floor(v); };
    for (k = 0; k < prof.length; k++) { R.push([]); for (i = 0; i < n; i++) { var a = i * 2 * PI / n, g = 1 + (k < 5 ? 0.1 : 0.05) * (rnd(i + 3) - 0.5) + 0.05 * (rnd(i + k * 23) - 0.5); R[k].push([Math.cos(a) * prof[k][0] * g, prof[k][1] + (k === 3 || k === 4 ? 46 * (rnd(i + 50) - 0.5) : 0), Math.sin(a) * prof[k][0] * g]); } }
    for (k = 0; k + 1 < R.length; k++) for (i = 0; i < n; i++) { var j = (i + 1) % n, A = R[k][i], B = R[k][j], C = R[k + 1][j], D = R[k + 1][i], s = rnd(i * 7) * 0.72 + rnd(i * 5 + k * 13) * 0.28, hex = k > 4 ? (k > 5 ? 0x3a3335 : 0x554b4a) : k === 0 ? 0xf6f9fc : k === 1 ? (s > 0.35 ? 0xf2f6fa : 0x8d8583) : s > 0.55 ? 0xe6edf3 : s > 0.3 ? 0x7a7270 : 0x635b5a;
      if (k < 4) { b.addOut([A, D, C], 0, 0, hex); b.addOut([A, C, B], 0, 0, hex); } else [[A, D, C], [A, C, B]].forEach(function (q) { b.addUp(q, hex); }); }
    for (i = 0; i < n; i++) b.addUp([R[6][i], [0, 50, 0], R[6][(i + 1) % n]], 0x6b2f22);
    return b;
  });

  // ------------------------------------------------------------------ places
  // Sestriere: the round white hotel towers of the thirties, a ribbon of windows climbing round them (0.044 km)
  def('roundTower', 'המגדל העגול של ססטרייר', 'Round tower of Sestriere', function (b) {
    b.cyl(9.6, 9.6, 3.6, 20, [0xd9d4c8, SNOW], 0, 0, 0); b.cyl(7.6, 7.6, 38, 20, 0xf4f1ea, 0, 3.6, 0);
    for (var f = 0; f < 14; f++) b.add(K.frustumTris(7.66, 7.66, 0, 1.25, 20, false, false), function (nx, ny, nz, x, y, z) { return ((Math.atan2(x, z) / PI * 20 + 40.25) | 0) % 2 ? 0xd9dde0 : GLASS; }, b.mat(0, 5.4 + f * 2.5, 0));
    b.cyl(8.0, 8.0, 0.7, 20, [0xd9d4c8, SNOW], 0, 41.6, 0); b.cyl(3.2, 3.2, 1.7, 12, [0xf4f1ea, SNOW], 0, 42.3, 0);
    return b;
  });
  // Curon / Graun on the Reschensee: the tower of a drowned village, 14th century, alone in the lake (0.027 km)
  def('lakeCampanile', 'מגדל הפעמונים שבאגם', 'The bell tower in the Reschen lake', function (b) {
    b.post(5.2, 15.8, 5.2, function (nx, ny, nz, x, y) { return y < 1 ? 0x8f887b : ((y * 0.9 + x * 0.4) | 0) % 2 ? 0xb9ae9b : 0xb0a592; }, 0, 0, 0);
    for (var y = 5; y <= 15; y += 5) b.box(5.5, 0.28, 5.5, STONE_L, 0, y, 0);
    openings(b, 0, 0, 2.6, 13, 0.9, 2.5, 2); openings(b, 0, 0, 2.6, 8.2, 0.7, 1.9, 2); openings(b, 0, 0, 2.6, 3.2, 0.4, 1.4, 1);
    four(function (c, s, a) { b.prism([[-2.3, 0], [2.3, 0], [0, 4.2]], 0.5, 0xb9ae9b, s * 2.4, 15.7, c * 2.4, 0, a, 0); b.box(0.6, 1.4, 0.1, DARK, s * 2.7, 17.1, c * 2.7, 0, a, 0); });
    b.add(K.frustumTris(3.0, 0, 0, 10.2, 8, false, false, PI / 8), 0x7b4a3c, b.mat(0, 16.4, 0)); cross(b, 0, 26.4, 0, 1.4);
    return b;
  });
  // Skyway Monte Bianco, Punta Helbronner, 3,466 m: a crystal of glass and steel with a round terrace on its head (0.046 km)
  def('skywayTop', 'תחנת הסקייוויי', 'Skyway station at Punta Helbronner', function (b) {
    b.taper(26, 18, 22, 15, 9, function (nx, ny, nz) { return ny > 0.6 ? SNOW : nx > 0.3 ? 0x8d7f74 : 0x75695f; }, 0, 0, 0);
    b.taper(16, 12, 24, 17, 10, function (nx, ny, nz, x, y) { return ((x * 0.45 + 40) | 0) % 2 ? GLASS_L : 0x41607c; }, 0, 8, 1, 0, 0.12, 0, true);
    b.box(25, 1.1, 18, [TIN, SNOW], 0, 18.4, 1, 0, 0.12, 0); b.post(9, 13, 8, function (nx, ny, nz, x, y) { return ((y * 0.5) | 0) % 2 ? TIN : GLASS_L; }, -4, 18.6, 0);
    b.cyl(7.4, 8.2, 1.1, 18, [TIN, 0x9c7b58], -4, 31.4, 0, 0, 0, 0, 3); b.cyl(8.25, 8.25, 1.1, 18, GLASS_L, -4, 32.5, 0, 0, 0, 0, 0);
    b.cyl(0.35, 0.12, 9, 5, STEEL, -4, 32.4, 0); b.box(8, 5.5, 7, [GLASS_L, SNOW], 10, 20.4, 2);
    return b;
  });
  // Messner Mountain Museum on the Kronplatz: bays of pale concrete that look out of the mountain (0.045 km)
  def('coronesMuseum', 'מוזיאון ההר קורונס', 'Messner Mountain Museum Corones', function (b) {
    b.taper(40, 24, 24, 10, 5.4, [SNOW_SH, SNOW], 0, 0, -3);
    [[-11, -0.45, 1], [2, 0.08, 1.15], [14, 0.6, 0.95]].forEach(function (q) {
      var c = Math.cos(q[1]), s = Math.sin(q[1]), w = 8 * q[2], h = 5.2 * q[2];
      b.box(w, h, 13, [CONC, SNOW], q[0] + s * 4, h / 2 + 1.4, c * 4, -0.1, q[1], 0); b.box(w * 0.8, h * 0.7, 0.3, GLASS_L, q[0] + s * 10.6, h / 2 + 2.1, c * 10.6, -0.1, q[1], 0);
    });
    return b;
  });
  // Concordia 2000, the peace bell of the Kronplatz: eighteen tons of bronze under a steel bow on a round platform (0.018 km)
  def('peaceBell', 'פעמון השלום', 'Peace bell Concordia 2000', function (b) {
    b.cyl(8.6, 8.6, 1.1, 18, [STONE_L, SNOW], 0, 0, 0);
    for (var s = -1; s <= 1; s += 2) { b.box(0.6, 8.6, 0.9, STEEL, s * 3.3, 5, 0, 0, 0, s * 0.22); b.box(0.5, 8.2, 0.6, STEEL, s * 3.3, 4.8, 2.1, -0.4, 0, s * 0.16); }
    b.box(5.6, 0.7, 0.9, STEEL, 0, 9.2, 0); b.lathe([[1.75, 4.2], [1.5, 4.9], [1.15, 6.2], [1.0, 7.5], [0.6, 8.3], [0, 8.5]], 12, 0x8a6a34, 0, 0, 0); b.ball(0.32, DARK, 0, 4.1, 0);
    return b;
  });
  // Kulmhotel Gornergrat, 3,100 m: a castle of stone with a silver dome on each of its two towers (0.052 km)
  def('gornergrat', 'המלון על הגורנרגראט', 'Kulmhotel Gornergrat', function (b) {
    var W = 0xb9aa94; b.post(34, 11, 12, W, 0, 0, 0); b.prism([[-6.4, 0], [6.4, 0], [0, 4.4]], 34, [0x5b5f66, SNOW], 0, 11, 0, 0, PI / 2, 0);
    for (var f = 0; f < 3; f++) for (var i = -6; i <= 6; i++) for (var s = -1; s <= 1; s += 2) b.box(1.1, 1.7, 0.12, GLASS, i * 2.4, 2.4 + f * 3.3, s * 6.05);
    for (s = -1; s <= 1; s += 2) {
      b.post(8.4, 16, 12.8, 0xc4b6a0, s * 19, 0, 0); for (f = 0; f < 4; f++) for (i = -1; i <= 1; i++) b.box(1.1, 1.7, 0.12, GLASS, s * 19 + i * 2.4, 2.4 + f * 3.4, 6.45);
      b.box(8.9, 0.5, 13.2, [STONE_L, SNOW], s * 19, 16.2, 0); b.cyl(3.9, 3.9, 2.4, 14, 0xdfe3e6, s * 19, 16.4, 0);
      b.lathe([[4.1, 18.8], [3.95, 20.2], [3.3, 21.8], [2.0, 23], [0, 23.4]], 14, 0xe9edf0, s * 19, 0, 0); b.box(0.9, 4.2, 0.4, DARK, s * 19, 21.2, 3.2, -0.75, 0, 0);
    }
    b.box(40, 0.8, 9, [0x9c7b58, SNOW], 0, 0.4, 10.5);
    return b;
  });
  // Capanna Regina Margherita on the Signalkuppe, 4,554 m, the highest house of Europe: a box in copper on a rock (0.034 km)
  def('margherita', 'בקתת מרגריטה', 'Capanna Regina Margherita', function (b) {
    b.taper(34, 20, 21, 9, 10, function (nx, ny) { return ny > 0.5 ? SNOW : nx > 0.2 ? 0x8d7f74 : 0x75695f; }, 0, 0, 0);
    b.post(20, 7.2, 8.4, 0x7a5240, 0, 9.6, 0); b.prism([[-4.6, 0], [4.6, 0], [4.6, 0.5], [0, 2.2], [-4.6, 0.5]], 20.6, [0x6b4536, SNOW], 0, 16.8, 0, 0, PI / 2, 0);
    for (var f = 0; f < 2; f++) for (var i = -4; i <= 4; i++) for (var s = -1; s <= 1; s += 2) b.box(0.95, 1.2, 0.12, GLASS, i * 2.1, 11.6 + f * 3, s * 4.25);
    b.post(2.6, 3.4, 3, [0x7a5240, SNOW], 6, 18.2, 0); b.cyl(0.14, 0.08, 4.5, 5, STEEL, -7, 18.2, 0); b.box(22, 0.4, 1.6, [0x9c7b58, SNOW], 0, 9.8, 4.9);
    return b;
  });
  // Albergo di Campo Imperatore, 2,130 m: the red half-round hotel of the Gran Sasso (0.056 km)
  def('campoImperatore', 'המלון של קמפו אימפראטורה', 'Hotel of Campo Imperatore', function (b) {
    var RED = 0x9c4a3c, n = 9, R = 17;
    for (var i = 0; i < n; i++) { var a = -PI / 2 + (i + 0.5) * PI / n, x = Math.sin(a) * R, z = Math.cos(a) * R - 8; b.post(6.4, 12.5, 12, [RED, SNOW], x, 0, z, 0, a, 0);
      for (var f = 0; f < 4; f++) for (var k = -1; k <= 1; k += 2) b.box(1.3, 1.5, 0.12, GLASS, x + Math.sin(a) * 6.05 + Math.cos(a) * k * 1.5, 2.2 + f * 3, z + Math.cos(a) * 6.05 - Math.sin(a) * k * 1.5, 0, a, 0); }
    b.post(46, 12.5, 11, [RED, SNOW], 0, 0, -13); for (f = 0; f < 4; f++) for (i = -8; i <= 8; i++) b.box(1.3, 1.5, 0.12, GLASS, i * 2.6, 2.2 + f * 3, -18.56);
    return b;
  });
  // an Olympic ski jump: the tower of the start, the run that curls down, its table (0.12 km; the hill below is the mountain's own)
  def('skiJump', 'מקפצת סקי', 'Ski jump', function (b) {
    var P = [[-50, 46], [-34, 34.5], [-18, 23.5], [-4, 15], [10, 9.4], [24, 6.6], [34, 5.6]];
    for (var i = 0; i + 1 < P.length; i++) { var p = P[i], q = P[i + 1], L = Math.hypot(q[0] - p[0], q[1] - p[1]), a = Math.atan2(q[1] - p[1], q[0] - p[0]);
      b.box(6, 1.3, L + 0.5, [CONC, SNOW], 0, (p[1] + q[1]) / 2, (p[0] + q[0]) / 2, -a, 0, 0); for (var s = -1; s <= 1; s += 2) b.box(0.4, 1.3, L + 0.5, 0x3a6ea5, s * 3.1, (p[1] + q[1]) / 2 + 1.1, (p[0] + q[0]) / 2, -a, 0, 0);
      if (i < 5) b.post(3.2, (p[1] + q[1]) / 2 - 0.6, 1.4, CONC, 0, 0, (p[0] + q[0]) / 2); }
    b.post(8, 49, 7, [0xd6d3cc, SNOW], 0, 0, -54); b.box(9, 4, 8, [GLASS_L, SNOW], 0, 51, -54); b.post(6, 6, 5, [0xd6d3cc, SNOW], 9, 0, 27); b.box(6.4, 2.2, 5.4, [GLASS_L, SNOW], 9, 7, 27);
    return b;
  });
  // ------------------------------------------------------------------ monuments
  // Sacrario del Leiten above Asiago: the square arch of white marble over the fallen of the plateau, on its terrace (0.084 km)
  def('leitenArch', 'אתר הזיכרון לייטן', 'Sacrario Militare del Leiten', function (b) {
    var M = 0xf1ede4, MD = 0xdcd5c6;
    b.post(84, 5, 84, [0xd8d2c6, SNOW], 0, 0, 0); b.post(46, 3, 46, [M, SNOW], 0, 5, 0);
    for (var x = -1; x <= 1; x += 2) for (var z = -1; z <= 1; z += 2) { b.post(9.5, 27, 9.5, M, x * 10, 8, z * 10); b.box(10.3, 0.9, 10.3, MD, x * 10, 24, z * 10); }
    four(function (c, sn, a) {                             // the arch between two pillars, in steps
      for (var k = 0; k < 4; k++) for (var q = -1; q <= 1; q += 2) b.box(1.7, 1.5 + k * 1.5, 9.4, M, sn * 10 + c * q * (1.2 + k * 1.1 - 0.2), 34.6 - (1.5 + k * 1.5) / 2, c * 10 - sn * q * (1.2 + k * 1.1 - 0.2), 0, a, 0);
    });
    b.post(31, 9.5, 31, [M, SNOW], 0, 34.4, 0); b.box(33, 1.2, 33, [MD, SNOW], 0, 44.2, 0); b.post(23, 3, 23, [M, SNOW], 0, 44.6, 0);
    return b;
  });
  // Nostra Signora d'Europa above Motta di Madesimo: 13 m of gilded copper, stars round her head (0.016 km); the same at the Monte Moro pass
  def('goldMadonna', 'המדונה המוזהבת', 'Golden Madonna', function (b) {
    b.cyl(3.4, 3.0, 2.4, 10, [STONE, SNOW], 0, 0, 0);
    b.lathe([[1.9, 2.4], [1.75, 4.5], [1.35, 7.5], [1.15, 10], [1.3, 11.2], [0.75, 12.3], [0.35, 12.6]], 12, GOLD, 0, 0, 0); b.ball(0.85, 0xf0c65a, 0, 13.4, 0); b.lathe([[0.95, 12.5], [1.0, 13.6], [0.5, 14.5], [0, 14.6]], 12, 0xc9952f, 0, 0, -0.22);
    b.box(0.5, 3.2, 0.5, GOLD, -1.7, 10.4, 0.9, -0.5, 0, 0.75); b.box(0.5, 3.0, 0.5, GOLD, 1.7, 10.2, 0.9, -0.9, 0, -0.6);
    for (var i = 0; i < 12; i++) { var a = i * PI / 6; b.ball(0.2, 0xffe28a, Math.cos(a) * 1.9, 13.7 + Math.sin(a) * 1.9, -0.3); }
    return b;
  });
  // Abtei Marienberg over Burgeis, the highest abbey of Europe: white walls that stand in the forest slope, grey roofs, a black onion (0.092 km)
  def('marienberg', 'מנזר מריאנברג', 'Marienberg Abbey', function (b) {
    var W = 0xf7f4ec, R = 0x6d7177;
    function wing(w, h, d, x, y, z, ry, rise, n, out) {
      b.post(w, h, d, W, x, y, z, 0, ry, 0); var c = Math.cos(ry), sn = Math.sin(ry);
      b.prism([[-d / 2 - 0.5, 0], [d / 2 + 0.5, 0], [0, rise]], w + 1, [R, SNOW], x, y + h, z, 0, ry + PI / 2, 0);
      for (var f = 0; f * 3.5 + 5 < h; f++) for (var i = 0; i < n; i++) { var o = (i - (n - 1) / 2) * (w - 4) / (n - 1), u = out * (d / 2 + 0.05); b.box(1.3, 1.5, 0.14, GLASS, x + c * o + sn * u, y + 4 + f * 3.5, z - sn * o + c * u, 0, ry, 0); }
    }
    wing(60, 24, 14, 0, 0, 12, 0, 8, 12, 1); wing(34, 20, 12, -27, 3, -6, PI / 2, 7, 7, -1); wing(30, 18, 12, 24, 5, -5, PI / 2, 7, 6, 1); wing(42, 14, 11, 0, 9, -22, 0, 6.5, 8, -1);
    for (var i = -2; i <= 2; i++) b.box(2, 12, 4.4, W, i * 13, 5.4, 19.6, -0.2, 0, 0);
    b.post(6.4, 40, 6.4, W, 12, 3, -14); openings(b, 12, -14, 3.2, 37.5, 1.1, 2.9, 2); clock(b, 12, -14, 3.2, 31.5, 1.5); b.box(7.1, 0.6, 7.1, STONE_L, 12, 43.1, -14);
    b.lathe([[3.6, 43.3], [4.1, 45.2], [3.5, 47.2], [1.5, 48.9], [1.35, 50.6], [1.7, 51.6], [1.1, 53], [0.2, 55.4], [0, 57.5]], 12, 0x34383d, 12, 0, -14); cross(b, 12, 57.2, -14, 1.8);
    return b;
  });
  // Santuario di Lourdes on the Nevegal: a fan of copper that rises to one side, stone pillars with glass between them (0.066 km)
  def('nevegalFan', 'המקדש של נבגאל', 'Sanctuary of Nevegal', function (b) {
    var n = 9, P = [], i; for (i = 0; i <= n; i++) { var a = -1.15 + 2.3 * i / n; P.push([Math.sin(a) * 33, 9 + 9 * Math.pow(i / n, 1.5), Math.cos(a) * 36 - 16]); }
    for (i = 0; i < n; i++) { var A = P[i], B = P[i + 1], T = [-4, 5.2, -20]; b.addUp([A, B, T], i % 2 ? 0x6f5341 : 0x7b5d49);
      var mx = (A[0] + B[0]) / 2, mz = (A[2] + B[2]) / 2, w = Math.hypot(B[0] - A[0], B[2] - A[2]), ry = Math.atan2(mx, mz + 16), h = (A[1] + B[1]) / 2 - 1.4;
      b.box(w * 0.92, h, 0.5, GLASS_L, mx * 0.9, h / 2, (mz + 16) * 0.9 - 16, 0, ry, 0); }
    for (i = 0; i <= n; i++) b.post(1.8, P[i][1] - 0.6, 3.6, 0x9a6b55, P[i][0] * 0.92, 0, (P[i][2] + 16) * 0.92 - 16, 0, Math.atan2(P[i][0], P[i][2] + 16), 0);
    b.post(10, 6, 5, 0x9a6b55, -4, 0, -21);
    return b;
  });
  // Sacrario ai Caduti senza Croce on Monte Zurrone, 1,568 m above Roccaraso: a pyramid of pale stone, its cross seen from every piste (0.03 km)
  def('zurrone', 'אנדרטת מונטה זורונה', 'Memorial on Monte Zurrone', function (b) {
    b.cyl(15, 15, 1.2, 20, [0x9b7f66, SNOW], 0, 0, 0); b.taper(15, 15, 2.6, 2.6, 13, function (nx, ny, nz, x, y) { return ((y * 0.8) | 0) % 2 ? STONE_L : 0xd9d0c0; }, 0, 1.2, 0);
    b.box(3.6, 6.4, 2.2, STONE_L, 0, 4.4, 6.1); b.box(2.2, 5, 0.3, DARK, 0, 3.7, 7.3);
    b.box(0.7, 8, 0.7, 0xb9b1a4, 0, 18, 0); b.box(4.2, 0.7, 0.7, 0xb9b1a4, 0, 19.4, 0);
    return b;
  });
  // the glass pyramid on the piazza of Campitello Matese (0.026 km)
  def('glassPyramid', 'פירמידת הזכוכית', 'Glass pyramid of Campitello', function (b) {
    b.post(26, 1, 26, [CONC, SNOW], 0, 0, 0); b.taper(24, 24, 0.4, 0.4, 8, function (nx, ny, nz, x, y) { return (((x + y * 1.5) * 0.55 + 40) | 0) % 2 ? GLASS : GLASS_L; }, 0, 1, 0);
    return b;
  });
  // Tibethuette over the Stelvio, 2,800 m: a round tower of rough stone under a pointed roof (0.018 km)
  def('tibetHut', 'הבקתה הטיבטית', 'Tibet hut at the Stelvio', function (b) {
    b.cyl(8.6, 8.6, 3.1, 16, function (nx, ny) { return ny > 0.5 ? SNOW : GLASS_L; }, 0, 1.0, 0); b.cyl(8.9, 8.9, 1.2, 16, STONE, 0, 0, 0); b.cyl(9.3, 5.6, 1.6, 16, [0x4c4038, SNOW], 0, 4.0, 0);
    b.cyl(5.6, 5.3, 9, 14, function (nx, ny, nz, x, y) { return ((y * 1.3 + x) | 0) % 2 ? STONE : STONE_D; }, 0, 4, 0);
    for (var f = 0; f < 2; f++) for (var i = 0; i < 8; i++) { var a = i * PI / 4; b.box(1.1, 1.4, 0.2, 0xd08040, Math.sin(a) * 5.5, 7 + f * 3.1, Math.cos(a) * 5.5, 0, a, 0); b.box(0.8, 1.1, 0.22, GLASS, Math.sin(a) * 5.55, 7 + f * 3.1, Math.cos(a) * 5.55, 0, a, 0); }
    b.cyl(6.6, 0, 5.4, 8, [0x3f3732, 0x4a413b], 0, 13, 0); b.cyl(0.15, 0.1, 2, 5, GOLD, 0, 18.2, 0);
    return b;
  });
  // the summit of the Paganella, 2,125 m: a wood of red and white masts, seen from the whole valley of the Adige (0.07 km)
  def('tvMasts', 'תורני השידור', 'Transmitter masts', function (b) {
    [[-24, -6, 34, 1], [-8, 5, 44, 1.2], [10, -4, 38, 1], [26, 4, 26, 0.8]].forEach(function (q) { for (var k = 0; k < 8; k++) { var r0 = (2.1 - k * 0.24) * q[3], r1 = (2.1 - (k + 1) * 0.24) * q[3]; b.cyl(r0, r1, q[2] / 8, 4, k % 2 ? WHITE : 0xc8372d, q[0], k * q[2] / 8, q[1], 0, PI / 4, 0); }
      b.cyl(0.14, 0.08, q[2] * 0.18, 5, STEEL, q[0], q[2], q[1]); for (k = 0; k < 4; k++) b.cyl(1.1, 1.1, 0.4, 8, TIN, q[0] + (k % 2 ? 1.6 : -1.6), q[2] * (0.45 + k * 0.1), q[1] + 1, PI / 2, 0, 0, 3); });
    b.post(16, 4, 9, [CONC, SNOW], -14, 0, 0); b.post(13, 5, 8, [0xd9d4c8, SNOW], 16, 0, 1);
    return b;
  });
  // the stepped hotels of Kurzras at the foot of the Schnals glacier, seven floors of brown balconies (0.07 km)
  def('stepHotel', 'מלון מדורג', 'Stepped hotel of Kurzras', function (b) {
    for (var f = 0; f < 7; f++) { var w = 66 - f * 7.6, d = 26 - f * 1.6, y = f * 3.1; b.post(w, 3.1, d, [0x8d7a68, SNOW], 0, y, -f * 0.8); b.box(w - 1.2, 1.5, 0.3, GLASS, 0, y + 1.9, d / 2 - f * 0.8); b.box(w + 0.4, 1.0, 1.5, LARCH, 0, y + 0.6, d / 2 - f * 0.8 + 0.6); }
    b.post(8, 4, 8, [0x8d7a68, SNOW], 0, 21.7, -6);
    return b;
  });
  // a round hotel under a wide pointed roof: Terminillo, Passo San Leonardo (0.03 km)
  [['roundHotel', 0x8f4636, 0x9c5040, 0xf1ece0], ['roundHotelDark', 0x4a4038, 0x564a41, 0xe9e2d2]].forEach(function (q) { def(q[0], 'המלון העגול', 'Round hotel of the Apennines', function (b) {
    b.cyl(11.4, 11.4, 16.4, 20, q[3], 0, 0, 0);
    for (var f = 0; f < 5; f++) { b.cyl(12.6, 12.6, 0.9, 20, [0x8a6a50, SNOW], 0, 2.9 + f * 2.9, 0); b.add(K.frustumTris(11.5, 11.5, 0, 1.4, 20, false, false), function (nx, ny, nz, x, y, z) { return ((Math.atan2(x, z) / PI * 10 + 20.25) | 0) % 2 ? q[3] : GLASS; }, b.mat(0, 1.1 + f * 2.9, 0)); }
    b.cyl(14, 4.4, 6, 12, [q[1], q[2]], 0, 16.4, 0); b.cyl(4, 4, 2, 12, q[3], 0, 22.2, 0); b.cyl(4.8, 0, 3, 12, q[1], 0, 24.2, 0);
    return b;
  }); });
})();
