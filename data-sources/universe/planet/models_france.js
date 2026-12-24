/* models_france.js - what stands on the French mountains and nowhere else, and the church towers of its
 * valleys (three.js r128; tools from models_decor.js: window.SKI_KIT).
 *
 * Same rules as models_decor.js: +Y up, base on y = 0, centred in x/z, largest dimension 1, front = +Z.
 * Real sizes are in the comments: that is the scale (km) tools/reality/<space>.json gives a place.
 */
(function () {
  'use strict';
  var K = window.SKI_KIT;
  if (!K) return;
  var def = K.def, PI = Math.PI;
  var WHITE = 0xffffff, SNOW = 0xf4f8fc, SNOW_SH = 0xdbe6f0, CREAM = 0xf0e7d6, PLASTER = 0xf2ece0;
  var GLASS = 0x26384d, DARK = 0x2b3036, STEEL = 0x8a929b, TIN = 0xb9c0c6, RED = 0xc8202a, CONC = 0xb5b2ab;
  var STONE = 0xa79f92, STONE_L = 0xc9bfae, STONE_D = 0x7d766c, SLATE = 0x474c54, COPPER = 0x8fae9c, ZINC = 0x9aa4ab, GOLD = 0xe0b040;
  var ROCK = function (nx, ny) { return ny > 0.62 ? SNOW : ny > 0.35 ? SNOW_SH : (nx > 0.2 ? 0x8d7f74 : 0x75695f); };

  function nave(b, w, h, d, rise, wall, roof, z) {          // a nave along Z with a steep roof, snow on it
    b.post(w, h, d, wall, 0, 0, z);
    b.prism([[-w / 2, 0], [w / 2, 0], [0, rise]], d, function (nx, ny, nz) { return Math.abs(nz) > 0.9 ? wall : roof; }, 0, h, z);
    var a = Math.atan2(rise, w / 2), L = Math.sqrt(rise * rise + w * w / 4) + 0.35;
    for (var s = -1; s <= 1; s += 2) b.box(L, 0.16, d + 0.5, [roof, SNOW], s * w / 4, h + rise / 2 + 0.1, z, 0, 0, -s * a);
    for (s = -1; s <= 1; s += 2) for (var k = -1; k <= 1; k++) b.box(0.08, h * 0.42, w * 0.11, GLASS, s * (w / 2 + 0.02), h * 0.55, z + k * d * 0.27);
  }
  function bells(b, w, y, z, h, col) {                      // the openings of the bells on all four sides
    for (var i = 0; i < 4; i++) { var c = Math.cos(i * PI / 2), s = Math.sin(i * PI / 2); b.box(w * 0.34, h, 0.12, col || DARK, s * (w / 2), y, z + c * (w / 2), 0, i * PI / 2, 0); }
  }
  function cross(b, y, z, h) { b.box(0.1, h, 0.1, GOLD, 0, y + h / 2, z); b.box(h * 0.6, 0.1, 0.1, GOLD, 0, y + h * 0.68, z); }

  // ------------------------------------------------------------------ churches
  // Savoie, Mont Blanc: a white baroque church, the tower ends in an onion of tin, a lantern and a second small onion (30 m)
  def('churchSavoie', 'כנסייה סבואיארדית', 'Church of Savoy with its onion tower', function (b) {
    nave(b, 7, 5, 13, 3.4, PLASTER, ZINC, -3.5);
    b.post(4.2, 12.5, 4.2, PLASTER, 0, 0, 5);
    b.box(4.7, 0.4, 4.7, STONE_L, 0, 8.3, 5); b.box(4.9, 0.5, 4.9, STONE_L, 0, 12.6, 5);
    bells(b, 4.2, 10.4, 5, 2.3);
    b.cyl(0.9, 0.9, 0.12, 10, GOLD, 0, 7, 7.1, PI / 2, 0, 0, 3); b.cyl(0.75, 0.75, 0.14, 10, WHITE, 0, 7, 7.12, PI / 2, 0, 0, 3);
    b.box(1.5, 2.6, 0.2, 0x5f3a22, 0, 1.3, 7.15);
    b.lathe([[2.5, 12.8], [2.75, 13.6], [2.5, 14.6], [1.6, 15.6], [0.95, 16.2], [0.95, 17.8], [1.35, 18.2], [1.1, 19.0], [0.5, 19.7], [0.16, 21.2], [0, 22]], 8, TIN, 0, 0, 5);
    cross(b, 21.8, 5, 1.8);
    return b;
  });
  // Southern Alps, Queyras, Embrunais: a stone tower with twin openings, a pyramid of stone and four small ones round it (28 m)
  def('churchSouth', 'כנסיית אבן של האלפים הדרומיים', 'Stone church of the southern Alps', function (b) {
    nave(b, 7.4, 5.2, 14, 2.9, STONE_L, STONE_D, -3.5);
    b.post(4.4, 12, 4.4, STONE, 0, 0, 5.4);
    for (var y = 4; y <= 12; y += 4) b.box(4.8, 0.3, 4.8, STONE_L, 0, y, 5.4);
    for (var i = 0; i < 4; i++) for (var s = -1; s <= 1; s += 2) for (y = 6; y < 12; y += 4) {
      var c = Math.cos(i * PI / 2), n = Math.sin(i * PI / 2);
      b.box(0.75, 1.9, 0.12, DARK, n * 2.2 + c * s * 0.65, y, 5.4 + c * 2.2 - n * s * 0.65, 0, i * PI / 2, 0);
    }
    b.taper(4.0, 4.0, 0.1, 0.1, 9, STONE, 0, 12.1, 5.4);
    for (i = -1; i <= 1; i += 2) for (s = -1; s <= 1; s += 2) b.taper(1.05, 1.05, 0.05, 0.05, 2.6, STONE_L, i * 1.8, 12.1, 5.4 + s * 1.8);
    cross(b, 20.9, 5.4, 1.5);
    b.cyl(1.0, 1.0, 0.12, 10, GLASS, 0, 5.4, 3.55 - 14 / 2 + 7.0, PI / 2, 0, 0, 3);
    return b;
  });
  // Jura, Vosges: the tower wears a wide bell-shaped dome of tiles (30 m)
  def('churchComtois', 'כנסייה עם כיפת ז\'ורה', 'Church of the Jura with its bell dome', function (b) {
    nave(b, 8, 5.6, 14, 4.6, PLASTER, 0x7a4a3c, -3.5);
    b.post(4.8, 13, 4.8, PLASTER, 0, 0, 5.2);
    b.box(5.3, 0.4, 5.3, STONE_L, 0, 8.6, 5.2); b.box(5.5, 0.5, 5.5, STONE_L, 0, 13.1, 5.2);
    bells(b, 4.8, 10.9, 5.2, 2.5);
    b.box(1.6, 2.8, 0.2, 0x5f3a22, 0, 1.4, 7.65);
    var P = [[2.8, 13.3], [2.75, 14.6], [2.45, 16.0], [1.5, 17.2], [0.85, 18.2], [0.6, 19.4], [0, 20.4]];
    b.add(K.latheTris(P.map(function (q) { return [q[0] * 1.38, q[1]]; }), 4), function (nx, ny, nz, x, y) { return ((y * 2.3) | 0) % 2 ? 0x8a4a38 : 0xa86a4a; }, b.mat(0, 0, 5.2, 0, PI / 4, 0));
    cross(b, 20.2, 5.2, 1.7);
    return b;
  });
  // Pyrenees, Auvergne: grey stone, a sharp eight-sided spire of slate (30 m)
  def('churchSlate', 'כנסיית אבן עם צריח צפחה', 'Stone church with a slate spire', function (b) {
    nave(b, 7.4, 4.6, 13, 4.4, STONE, SLATE, -3.5);
    b.post(4.4, 10.5, 4.4, STONE, 0, 0, 4.8);
    b.box(4.8, 0.35, 4.8, STONE_L, 0, 7.2, 4.8); bells(b, 4.4, 8.9, 4.8, 1.9);
    b.box(5.0, 0.35, 5.0, SLATE, 0, 10.6, 4.8);
    b.cyl(2.9, 1.5, 2.2, 8, SLATE, 0, 10.7, 4.8, 0, PI / 8); b.cyl(1.5, 0, 8.2, 8, SLATE, 0, 12.9, 4.8, 0, PI / 8);
    b.box(1.4, 2.4, 0.2, 0x5f3a22, 0, 1.2, 7.05);
    cross(b, 20.9, 4.8, 1.5);
    return b;
  });

  // ------------------------------------------------------------------ the mountains
  // Aiguille du Midi, 3842 m: the needle of granite, the station in its middle, the terraces and the mast like a rocket (0.26 km)
  def('aiguilleDuMidi', 'אגוי דו מידי', 'Aiguille du Midi', function (b) {
    b.cyl(70, 36, 70, 7, ROCK, 0, 0, 0, 0, 0.3, 0); b.cyl(36, 17, 62, 6, ROCK, 6, 66, 0, 0, 0.7, 0); b.cyl(17, 8, 24, 5, ROCK, 8, 126, 0, 0, 0.2, 0);
    b.cyl(34, 13, 62, 6, ROCK, -34, 42, 8, 0, 0.1, 0); b.cyl(22, 7, 40, 5, ROCK, 40, 40, -14, 0, 0.5, 0);
    b.post(16, 10, 13, [0xa89f94, SNOW], -34, 101, 8); b.post(12, 7, 11, [GLASS, SNOW], -33, 111, 8); b.box(22, 1.2, 18, [STEEL, SNOW], -34, 106, 8);
    b.box(34, 2, 3, [STEEL, SNOW], -12, 108, 5);                                                                  // the footbridge
    b.post(13, 12, 12, [0xa89f94, SNOW], 8, 116, 8); b.post(11, 7, 10, [GLASS, SNOW], 8, 134, 3); b.box(18, 1.2, 16, [STEEL, SNOW], 8, 141, 1); b.box(5, 4, 4, 0x8fb4d6, 17, 144, 2);
    b.cyl(4.5, 4.2, 9, 8, TIN, 8, 141, 0); b.cyl(3.4, 3, 12, 8, WHITE, 8, 150, 0); b.cyl(3.1, 3, 5, 8, RED, 8, 157, 0); b.cyl(2.4, 1.8, 11, 8, WHITE, 8, 162, 0); b.cyl(1.4, 0.2, 14, 6, RED, 8, 173, 0);
    return b;
  });
  // Pic du Midi de Bigorre, 2877 m: a ship of buildings on the ridge, white domes, the tall mast (0.24 km)
  def('picDuMidi', 'מצפה פיק דו מידי', 'Pic du Midi observatory', function (b) {
    b.taper(230, 90, 170, 34, 34, ROCK, 0, 0, 0);
    b.post(150, 9, 17, [0xa59d92, SNOW], -4, 32, 0); b.post(64, 8, 15, [0xc4bdb1, SNOW], 22, 41, -1); b.post(30, 8, 19, [0xa59d92, SNOW], -58, 41, 0); b.box(120, 1.6, 26, [STEEL, SNOW], -4, 33, 4);
    for (var i = 0; i < 12; i++) b.box(5, 3, 0.6, GLASS, -70 + i * 11.6, 37, 8.7);
    function dome(x, y, z, r, h) { b.cyl(r, r, h, 10, 0xe9ebec, x, y, z); b.lathe([[r * 1.04, y + h], [r * 0.96, y + h + r * 0.42], [r * 0.68, y + h + r * 0.8], [r * 0.3, y + h + r], [0, y + h + r * 1.05]], 10, WHITE, x, 0, z); b.box(r * 0.3, r * 1.0, 0.8, DARK, x, y + h + r * 0.5, z + r * 0.78, -0.75); }
    dome(-92, 30, 0, 11, 22); dome(-62, 49, 0, 5.5, 5); dome(-36, 41, 0, 6, 5); dome(-12, 41, 2, 4.2, 4); dome(62, 41, 0, 5, 5); dome(80, 34, 0, 7.5, 9);
    b.post(18, 22, 16, [0xb9b1a5, SNOW], 43, 41, 0); b.cyl(5, 4, 22, 8, WHITE, 43, 62, 0); b.cyl(3.6, 3.2, 20, 8, RED, 43, 84, 0); b.cyl(3, 2.4, 20, 8, WHITE, 43, 104, 0); b.cyl(2, 0.4, 24, 6, RED, 43, 124, 0);
    return b;
  });
  // Mont Ventoux, 1910 m: the white tower with its red and white rocket (0.065 km)
  def('ventouxTower', 'מגדל מון ונטו', 'Mont Ventoux tower', function (b) {
    b.post(24, 4, 17, [0xd9d4c8, SNOW], 1, 0, 0); b.post(13, 7, 12, [0xe8e4da, SNOW], 2, 4, 0);
    for (var i = 0; i < 4; i++) b.box(9, 0.9, 0.4, GLASS, 2, 5.5 + i * 1.5, 6.1);
    b.post(7.4, 17, 7.4, [0xf1eee6, SNOW], 0, 10, 0); b.box(10, 1.2, 10, [0xe4e0d6, SNOW], 0, 27, 0); b.box(9, 1, 9, [0xe4e0d6, SNOW], 0, 22.5, 0);
    b.cyl(2.6, 2.4, 5, 8, WHITE, 0, 27.5, 0); b.cyl(2.3, 2.1, 5, 8, RED, 0, 32.5, 0); b.cyl(2, 1.7, 5, 8, WHITE, 0, 37.5, 0); b.cyl(1.6, 1.1, 5, 8, RED, 0, 42.5, 0); b.cyl(0.8, 0.1, 8, 6, WHITE, 0, 47.5, 0);
    b.cyl(2, 2, 0.6, 10, WHITE, 3.8, 24.8, 0, 0, 0, -PI / 2, 3);
    return b;
  });
  // Odeillo: the great solar furnace, a wall of mirrors bent like a shell (0.054 km)
  def('solarFurnace', 'תנור השמש באודיו', 'Solar furnace of Odeillo', function (b) {
    b.post(50, 38, 12, [0x9c9488, SNOW], 0, 0, -10);
    for (var i = 0; i < 9; i++) for (var j = 0; j < 7; j++) {
      var x = (i - 4) * 6.0, y = 3.2 + j * 5.6, r = (x * x + (y - 18) * (y - 18)) / 72;
      b.box(6.02, 5.6, 0.7, ((i + j) % 3) ? 0x9cc4e6 : 0xc6def2, x, y, -3.5 + r, -Math.atan((y - 18) / 36), -Math.atan(x / 36), 0);
    }
    b.post(7, 18, 5, [0xd9d2c4, SNOW], 0, 0, 18); b.box(5, 4, 4, DARK, 0, 19, 17.5);
    return b;
  });
  // Refuge du Gouter, 3835 m: the egg of steel over the precipice (0.022 km)
  def('gouterHut', 'בקתת גוטה', 'Refuge du Gouter', function (b) {
    b.lathe([[6, 0], [8.6, 2.4], [9.6, 5.5], [9.2, 8.6], [7.2, 11.4], [4, 12.8], [0, 13.2]], 12, function (nx, ny) { return ny > 0.75 ? SNOW : 0xc3c9ce; }, 0, 0, 0);
    for (var i = 0; i < 12; i++) for (var k = 0; k < 3; k++) { var a = (i + 0.5) * PI / 6, r = [9.15, 9.35, 8.2][k]; b.box(1.5, 0.9, 0.3, GLASS, Math.sin(a) * r, 3.9 + k * 2.6, Math.cos(a) * r, 0, a, 0); }
    return b;
  });
  // Grand Ballon, 1424 m: the white ball of the radar on its tower (0.024 km)
  def('radarBall', 'כדור הרדאר', 'Radar of the Grand Ballon', function (b) {
    b.cyl(7, 6.4, 8, 10, [0x8f8a82, SNOW], 0, 0, 0); b.cyl(7.6, 7.6, 1, 10, [TIN, SNOW], 0, 8, 0);
    b.lathe([[4.4, 9], [6.2, 11.2], [6.9, 14], [6.2, 17.2], [4.4, 19.4], [2, 20.6], [0, 20.9]], 12, WHITE, 0, 0, 0);
    return b;
  });
  // Barrage du Chevril (Tignes): a thin wall of concrete bent against the lake, 180 m high, 300 m along its crest (0.30 km)
  def('archDam', 'סכר קשת', 'Arch dam', function (b) {
    var R = 170, n = 12, a0 = 1.0, col = function (nx, ny, nz, x, y) { return ny > 0.6 ? SNOW : ((x * 0.11 + 50) | 0) % 3 ? 0xc3c2bb : 0xa8a79f; };
    for (var i = 0; i < n; i++) for (var j = 0; j < 4; j++) {
      var t = -a0 + (i + 0.5) * 2 * a0 / n, y = j * 45, deep = 1 - (3 - j) * 0.17;                                  // (the valley is narrower at its foot)
      if (Math.abs(t) > a0 * (deep + 0.06)) continue;
      var th = 44 - j * 10; b.post(2 * a0 * R / n + 2, 45.4, th, col, Math.sin(t) * R, y, Math.cos(t) * R - R * 0.7 - th / 2, 0, t, 0);
    }
    for (i = 0; i < n; i++) { t = -a0 + (i + 0.5) * 2 * a0 / n; b.box(2 * a0 * R / n + 1, 1.6, 12, [0x6d7178, 0x55585e], Math.sin(t) * R, 181, Math.cos(t) * R - R * 0.7 - 6, 0, t, 0); }
    return b;
  });
  // Aiguille Percee, 2748 m: a window in the rock of the ridge (0.06 km)
  def('aiguillePercee', 'אגוי פרסה', 'Aiguille Percee', function (b) {
    b.cyl(11, 7, 24, 5, ROCK, -13, 0, 0, 0, 0.3, 0.06); b.cyl(7, 5, 14, 5, ROCK, -11, 22, 0, 0, 0.8, -0.35); b.cyl(6, 3, 14, 5, ROCK, -5, 33, 0, 0, 0.2, -1.1);
    b.cyl(10, 6, 22, 5, ROCK, 12, 0, 0, 0, 0.9, -0.05); b.cyl(6, 4.5, 15, 5, ROCK, 11, 20, 0, 0, 0.4, 0.4); b.cyl(6, 4, 13, 5, ROCK, 6, 32, 0, 0, 0.1, 1.1);
    b.cyl(9, 1.5, 40, 5, ROCK, 30, 0, 3, 0, 0.5, 0.04); b.cyl(7, 1, 28, 5, ROCK, -31, 0, -2, 0, 0.2, 0); b.taper(84, 26, 60, 12, 8, ROCK, 0, -3, 0);
    return b;
  });
  // the little red train of the Montenvers, the blue one of the Tramway du Mont-Blanc: one body, painted (0.036 km)
  def('rackTrain', 'רכבת שיניים', 'Rack train', function (b) {
    for (var s = -1; s <= 1; s += 2) {
      b.box(2.7, 2.6, 17, function (nx, ny, nz) { return ny > 0.6 ? SNOW : RED; }, 0, 2.3, s * 8.8); b.box(2.76, 0.95, 15.6, GLASS, 0, 2.75, s * 8.8); b.box(2.78, 0.24, 17.02, WHITE, 0, 1.95, s * 8.8); b.box(2.3, 0.8, 15, DARK, 0, 0.6, s * 8.8);
      b.box(1.9, 0.95, 0.1, GLASS, 0, 2.8, s * 17.34);
    }
    return b;
  }, [RED]);
  // the clock towers of the resorts of the seventies: three legs of wood and concrete, bells between them (0.03 km)
  def('belfry70', 'מגדל פעמונים של תחנת סקי', 'Belfry of a resort of the seventies', function (b) {
    b.taper(4.4, 4.4, 2.6, 2.6, 22, 0x8a6a4c, 0, 0, 0); for (var s = -1; s <= 1; s += 2) b.taper(1.2, 5.4, 0.6, 3, 27, 0x6b4e38, s * 2.6, 0, 0);
    b.box(6.6, 0.7, 4.4, [0x6b4e38, SNOW], 0, 22.4, 0); for (var i = -1; i <= 1; i++) b.cyl(0.75, 0.4, 1.2, 8, GOLD, i * 1.7, 19.6 - Math.abs(i), 1.8);
    b.cyl(1.4, 1.4, 0.2, 12, WHITE, 0, 16.4, 1.75, PI / 2, 0, 0, 3); b.prism([[-4, 0], [4, 0], [0.8, 5]], 5, [0x5b4636, SNOW], 0, 26.4, 0);
    return b;
  });
  // a giant statue of Christ or of the Virgin on its pedestal (0.025 km)
  def('statueMount', 'פסל על ההר', 'Statue above the valley', function (b) {
    b.post(7, 5, 7, [STONE, SNOW], 0, 0, 0); b.post(4.6, 3, 4.6, [STONE_L, SNOW], 0, 5, 0);
    b.cyl(2, 1.35, 9, 8, 0xd8d3c6, 0, 8, 0); b.cyl(1.9, 1.1, 4.6, 8, 0xe2ddd0, 0, 15.5, 0); b.ball(1.05, 0xe2ddd0, 0, 21.2, 0); b.cyl(0.5, 0.36, 4.6, 6, 0xe2ddd0, 1.3, 18.8, 0, 0, 0, -0.5); b.cyl(0.5, 0.4, 3.6, 6, 0xe2ddd0, -1.3, 19, 0.3, 0.5, 0, 2.7);
    return b;
  });

  // ------------------------------------------------------------------ Val Thorens (measured on the aerial photo of the IGN, looks from photographs)
  function beam(b, ax, ay, az, bx, by, bz, w, col) {          // a straight steel member from one point to another
    var dx = bx - ax, dy = by - ay, dz = bz - az, L = Math.sqrt(dx * dx + dy * dy + dz * dz);
    b.box(w, L, w, col, (ax + bx) / 2, (ay + by) / 2, (az + bz) / 2, Math.atan2(dz, dy), 0, -Math.asin(dx / L));
  }
  // Caron 3200: a cube of pale metal on a narrow dark foot, two floors of glass to the valley, a terrace with a glass rail on its roof (21 m)
  def('caron3200', 'קארון 3200', 'Caron 3200', function (b) {
    b.post(16, 9, 15, 0x3a3d40, 0, -5, 0);
    b.post(21, 11, 20, [0xc9cdd0, 0x8a8175], 0, 4, 0);
    b.box(19.4, 7.4, 0.3, 0x2c4456, 0, 9.4, 10.05); b.box(0.3, 7.4, 13, 0x2c4456, -10.55, 9.4, 3);
    for (var i = -4; i <= 4; i++) b.box(0.22, 7.4, 0.2, 0xdfe3e6, i * 2.2, 9.4, 10.25);
    b.box(19.4, 0.4, 0.4, 0xdfe3e6, 0, 9.4, 10.2);
    b.box(21.2, 1.0, 0.12, 0x9fc0d2, 0, 15.5, 10); b.box(21.2, 1.0, 0.12, 0x9fc0d2, 0, 15.5, -10); b.box(0.12, 1.0, 20, 0x9fc0d2, 10.5, 15.5, 0); b.box(0.12, 1.0, 20, 0x9fc0d2, -10.5, 15.5, 0);
    b.post(9, 3.2, 8, [0xb3b8bc, SNOW], 3.5, 15, -5);
    for (i = 0; i < 5; i++) { b.cyl(1.1, 0.1, 0.5, 6, i % 2 ? 0x2f3336 : 0x8b2f2a, -7.5 + i * 3.6, 17.2, 5.5); b.box(0.1, 2.2, 0.1, DARK, -7.5 + i * 3.6, 16.1, 5.5); }
    return b;
  });
  // the top of the cable car of Cime Caron: two leaning lattice towers of dark steel, 36 m from one to the other, the cables between their heads (44 m)
  def('caronTowers', 'רכבל סים קארון', 'Top station of the Cime Caron cable car', function (b) {
    var C = 0x43494d;
    b.post(11, 3, 12, [0x9b968d, SNOW], 0, -1, -14); b.post(10, 8, 26, [0x8d8a84, SNOW], 0, -2, 0); b.post(11, 5, 11, [0x6d6a64, SNOW], 0, 4, 4);
    function tower(z0, z1, top) {
      for (var s = -1; s <= 1; s += 2) for (var t = -1; t <= 1; t += 2) beam(b, s * 4.6, 0, z0 + t * 3.2, s * 3.4, top, z1 + t * 1.5, 0.55, C);
      for (var k = 0; k < 5; k++) {
        var u = k / 5, v = (k + 1) / 5, zu = z0 + (z1 - z0) * u, zv = z0 + (z1 - z0) * v, wu = 4.6 - 1.2 * u, wv = 4.6 - 1.2 * v, du = 3.2 - 1.7 * u, dv = 3.2 - 1.7 * v;
        for (s = -1; s <= 1; s += 2) { beam(b, s * wu, top * u, zu + du, s * wv, top * v, zv - dv, 0.28, C); beam(b, s * wu, top * u, zu - du, s * wv, top * v, zv + dv, 0.28, C); beam(b, -s * wu, top * u, zu + s * du, s * wv, top * v, zv + s * dv, 0.28, C); }
        b.box(wv * 2, 0.3, 0.3, C, 0, top * v, zv + dv); b.box(wv * 2, 0.3, 0.3, C, 0, top * v, zv - dv);
      }
      b.box(9.6, 1.1, 4.4, [C, SNOW], 0, top + 0.4, z1);
    }
    tower(17, 21.5, 19); tower(-15, -20, 21);
    for (var s = -1; s <= 1; s += 2) beam(b, s * 3, 19.8, 21.5, s * 3, 21.8, -20, 0.2, DARK);
    return b;
  });
  // the walk of glass on Cime Caron: one straight piece of the tube on its legs (as long as its scale), and the round room where the pieces meet
  def('glassWalk', 'המעבר הפנורמי', 'Panoramic walkway', function (b) {
    b.cyl(1.7, 1.7, 36, 8, function (nx, ny) { return ny > 0.8 ? 0xe9eef2 : ny < -0.2 ? 0x9aa2a8 : 0x9fc2d6; }, 0, 5, -18, PI / 2, 0, 0);
    for (var i = 0; i <= 12; i++) b.cyl(1.82, 1.82, 0.3, 8, 0xe4e8ea, 0, 5, -18 + i * 2.97, PI / 2, 0, 0);
    for (i = -1; i <= 1; i++) for (var s = -1; s <= 1; s += 2) beam(b, 0, 3.6, i * 13, s * 1.8, -6, i * 13, 0.4, 0xc3c8cb);
    return b;
  });
  def('glassRound', 'חדר התצפית', 'Round room of the walkway', function (b) {
    b.cyl(4.6, 4.6, 0.6, 12, [0xb7bdc1, SNOW], 0, 3, 0); b.cyl(4.4, 4.4, 2.6, 12, 0x9fc2d6, 0, 3.6, 0); b.cyl(4.8, 0.2, 1.5, 12, 0xe6ebee, 0, 6.2, 0);
    for (var i = 0; i < 12; i++) b.box(0.22, 2.6, 0.22, 0xe4e8ea, Math.sin(i * PI / 6) * 4.5, 4.9, Math.cos(i * PI / 6) * 4.5);
    for (i = 0; i < 4; i++) b.box(0.4, 10, 0.4, 0xc3c8cb, i < 2 ? -2.6 : 2.6, -2, i % 2 ? 2.6 : -2.6);
    return b;
  });
  // Funitel Peclet, the foot: the long hall of green-grey metal on slanting stilts, white triangles along its side, two houses of six corners
  // with white walls and a pyramid of glass, the garage of the cabins (84 m; +X = east, +Z = south when it looks south)
  def('pecletBase', 'פוניטל פקלה', 'Funitel Peclet', function (b) {
    var G = 0x4c5a56, ROOF = [0x3c4643, SNOW];
    b.box(43, 7, 17, function (nx, ny) { return ny > 0.6 ? SNOW : G; }, 14, 8.5, 8, 0, -0.1, 0);
    b.box(3, 5.4, 12, DARK, 35.4, 8.2, 10.2, 0, -0.1, 0);
    for (var i = 0; i < 9; i++) for (var s = -1; s <= 1; s += 2) {
      var x = -5 + i * 4.6, z = 8 + (x - 14) * 0.1 + s * 8.6;
      b.prism([[-1.7, 0], [1.7, 0], [0, 2.6]], 0.2, WHITE, x, 8.6, z, 0, -0.1, 0);
    }
    for (i = 0; i < 6; i++) for (s = -1; s <= 1; s += 2) { x = 0 + i * 6; beam(b, x, 5.2, 8 + (x - 14) * 0.1 + s * 7, x + 2.4, -3, 8 + (x - 14) * 0.1 + s * 5, 0.5, 0x6d7672); }
    b.box(34, 6.5, 19, function (nx, ny) { return ny > 0.6 ? SNOW : 0x6a7076; }, -31, 3.2, 17, 0, 0.57, 0); b.post(8, 6.5, 14, [G, SNOW], -10.5, 0, 9);
    function hexa(x, z, r, h) { b.cyl(r, r, h, 6, [WHITE, SNOW], x, 0, z, 0, 0.5, 0); b.cyl(r * 1.04, r * 1.04, 0.7, 6, [0xd8dcde, SNOW], x, h, z, 0, 0.5, 0); for (var k = 0; k < 6; k++) { var a = 0.5 + (k + 0.5) * PI / 3; b.prism([[-r * 0.34, 0], [r * 0.34, 0], [0, h * 0.8]], 0.2, 0x8c2f2c, x + Math.sin(a) * r * 0.88, 0.2, z + Math.cos(a) * r * 0.88, 0, a, 0); } }
    hexa(-3, -17, 12.5, 5); hexa(14, -25, 8.8, 4.4);
    b.cyl(3.6, 0, 9.5, 4, function (nx, ny, nz) { return nx + nz > 0 ? 0x9cc4dc : 0xdfeaf2; }, 14, 4.8, -25, 0, 0.4, 0);
    b.box(13, 2.0, 0.5, RED, 14, 3.6, -33.6);
    b.cyl(1.9, 1.9, 13, 8, 0xcfe0ea, -1.5, 2.6, -8, PI / 2, 0, 0);
    return b;
  });
  // Funitel Peclet, the top at 2940 m: a white box, its valley end in the air on a white steel frame (52 m, the cables leave along +Z)
  def('pecletTop', 'פסגת הפוניטל', 'Top of the Funitel Peclet', function (b) {
    b.box(17, 9, 45, function (nx, ny) { return ny > 0.6 ? SNOW : 0xe8ebec; }, 0, 9, -4); b.post(16, 6, 24, [0xb9b5ac, SNOW], 0, -2, -14); b.box(13, 6, 0.4, DARK, 0, 8.6, 18.6);
    b.box(17.1, 1.2, 44, 0x5f7f9a, 0, 11.6, -4);
    for (var s = -1; s <= 1; s += 2) {
      beam(b, s * 7.6, 13, 18, s * 7.6, 13, 26, 0.5, WHITE); beam(b, s * 7.6, 5, 18, s * 7.6, 5, 26, 0.5, WHITE); beam(b, s * 7.6, 5, 26, s * 7.6, 13, 26, 0.5, WHITE); beam(b, s * 7.6, 5, 18, s * 7.6, 13, 26, 0.4, WHITE);
      for (var k = 0; k < 3; k++) { beam(b, s * 7.6, 4.6, 2 + k * 8, s * 7.6, -9, 2 + k * 8, 0.7, WHITE); beam(b, s * 7.6, 4.6, 2 + k * 8, s * 7.6, -9, -4 + k * 8, 0.4, WHITE); }
    }
    b.box(16, 0.5, 0.5, WHITE, 0, 13, 26); b.box(16, 0.5, 0.5, WHITE, 0, 5, 26);
    return b;
  });
  // the gondola Face Nord, the top at 2996 m: a tall dark hall with a slanting front on a foot of concrete (30 m, the cable leaves along +Z)
  def('faceNordTop', 'פסגת פאס נור', 'Top of the Face Nord gondola', function (b) {
    var C = 0x3b3633;
    b.post(13, 7, 16, [0x8c8983, SNOW], 0, -4, -5);
    b.add(K.prismTris([[-13, 0], [9, 0], [15, 9], [12, 15.5], [-13, 13]], 15), function (nx, ny, nz) { return ny > 0.75 ? SNOW : Math.abs(nz) > 0.8 ? 0x443e3a : C; }, b.mat(0, 3, 0, 0, -PI / 2, 0));
    b.box(11, 6, 0.6, 0x15181b, 0, 10.5, 12.4, 0.5); b.box(15.2, 1.3, 18, 0x6f8494, 0, 12.6, -3);
    for (var s = -1; s <= 1; s += 2) { beam(b, s * 5.5, 3.2, 8, s * 5.5, -6, 1, 0.7, 0x70757a); beam(b, s * 5.5, 3.2, 2, s * 5.5, -6, 1, 0.7, 0x70757a); }
    return b;
  });
  // the gondola Deux Lacs, the top at 2512 m: a long hood of black glass over a wall of grey glass (42 m, the cable leaves along +Z)
  def('deuxLacsTop', 'פסגת דה לאק', 'Top of the Deux Lacs gondola', function (b) {
    b.post(13.5, 5.4, 38, [0x75838b, SNOW], 0, 0, -1);
    for (var i = -7; i <= 7; i++) for (var s = -1; s <= 1; s += 2) b.box(0.12, 5.2, 0.3, 0xd5dadd, s * 6.8, 2.7, i * 2.6 - 1);
    b.add(K.prismTris([[-5.6, 0], [5.6, 0], [6.4, 2.2], [5.2, 4.8], [-5.2, 4.8], [-6.4, 2.2]], 41), function (nx, ny) { return ny > 0.8 ? SNOW : 0x17191c; }, b.mat(0, 5.6, 0, 0, 0, 0));
    for (i = -6; i <= 6; i++) for (s = -1; s <= 1; s += 2) b.box(0.1, 2.4, 0.35, 0x6b747b, s * 6.1, 8.6, i * 3.1, 0, 0, s * 0.42);
    b.box(9.5, 3.6, 0.3, 0x2a3138, 0, 8, 20.6);
    return b;
  });
  // where the zip line La Bee starts: half a barrel of grey tin, wood below it, everything yellow (12 m)
  def('beeHut', 'לה בי', 'La Bee zip line', function (b) {
    b.cyl(4.2, 4.2, 10, 14, function (nx, ny) { return ny > 0.7 ? SNOW : TIN; }, 0, 0, -5, PI / 2, 0, 0, 3); b.box(11, 3.2, 3, 0x7a5236, 3, 1.6, 6); b.box(11.6, 0.5, 4, [0x6b4e38, SNOW], 3, 3.5, 6);
    for (var i = 0; i < 4; i++) b.box(1.9, 2.2, 0.15, 0xf6c51c, -1 + i * 2.6, 1.8, 7.6);
    b.box(1.7, 6.4, 0.5, 0xf6c51c, -4.6, 3.2, 8); b.box(0.5, 7.4, 0.6, 0x7b8085, -3.5, 3.7, 8); b.box(1.8, 1.8, 0.2, 0x1e1f20, -4.6, 4.6, 8.3);
    b.box(4, 0.4, 6, 0x8e959b, 7, 1.2, -3); return b;
  });
})();
