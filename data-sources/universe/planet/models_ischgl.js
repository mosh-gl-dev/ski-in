/* models_ischgl.js - the buildings of Ischgl that nobody would mistake for another resort, and the
 * three families of chair-lift stations (three.js r128; tools from models_decor.js: window.SKI_KIT).
 *
 * Same rules as models_decor.js: +Y up, base on y = 0, centred in x/z, largest dimension 1, front = +Z
 * (a station: the side the cable leaves from). Looks: data-sources/research/ischgl_look/*.json.
 */
(function () {
  'use strict';
  var K = window.SKI_KIT;
  if (!K) return;
  var def = K.def;
  var WHITE = 0xffffff, SNOW = 0xf4f8fc, SNOW_SH = 0xdbe6f0, CREAM = 0xefe9dc;
  var BLACK = 0x1c1e22, DARK = 0x2b3036, GLASS = 0x26384d, GLASS_B = 0x4f86c6, GLASS_L = 0x8fb4d6, GLOW = 0xffd66b;
  var WOOD = 0x8a5a35, WOOD_D = 0x5f3a22, WOOD_OLD = 0x7a4a2b, HONEY = 0xc9995f, STONE = 0x8d949b, STONE_B = 0x8a6f55;
  var STEEL = 0x596069, STEEL_L = 0x9aa3ad, RED = 0xd0121a, YELLOW = 0xffc93c, BLUE = 0x1f5fc0, GREEN = 0x3fbf3a, PV = 0x3b3f8f;
  var CONCRETE = 0xb5b8ba, ORANGE = 0xe88a2c;
  var HOOD = 0xf2f2f0, RIB = 0xaeb3b7, JACKET = 0xd9382c;         // repaintable

  function gable(b, w, d, h, x, y, z, col, front) {
    // a low gable roof along Z under a thick layer of snow
    b.prism([[-w / 2, 0], [w / 2, 0], [0, h]], d, function (nx, ny, nz) { return Math.abs(nz) > 0.9 ? (front || col) : col; }, x, y, z);
    var ang = Math.atan2(h, w / 2), L = Math.sqrt(h * h + w * w / 4) + 0.05;
    b.box(L, 0.045, d + 0.08, [SNOW_SH, SNOW], x + w / 4, y + h / 2 + 0.028, z, 0, 0, -ang);
    b.box(L, 0.045, d + 0.08, [SNOW_SH, SNOW], x - w / 4, y + h / 2 + 0.028, z, 0, 0, ang);
  }
  function bullWheel(b, y, z) { b.cyl(0.2, 0.2, 0.04, 8, RED, 0, y, z, 0, 0, 0, 3); }

  // ------------------------------------------------------------------ stations
  // the new black box on one round leg, red line along its edge (C1, C2, C3, D1, E4, F1, N2)
  def('stationBox', 'תחנה שחורה מודרנית', 'Black box station', function (b) {
    b.box(0.6, 0.05, 1.1, [CONCRETE, SNOW], 0, 0.025, 0);
    b.cyl(0.13, 0.11, 0.3, 8, CONCRETE, 0, 0.05, 0.1, 0, 0, 0, 0);
    b.taper(0.46, 1.0, 0.54, 1.16, 0.2, BLACK, 0, 0.34, 0.02, 0, 0, 0, true);
    b.box(0.5, 0.03, 1.08, [BLACK, SNOW], 0, 0.555, 0.02);
    for (var s = -1; s <= 1; s += 2) b.box(0.015, 0.025, 1.04, RED, s * 0.262, 0.4, 0.02);
    b.box(0.4, 0.11, 0.02, GLASS_L, 0, 0.45, 0.585);
    b.post(0.3, 0.3, 0.42, [DARK, SNOW], -0.34, 0.05, -0.3);                  // the operator's house
    b.box(0.02, 0.1, 0.3, GLOW, -0.495, 0.22, -0.3);
    bullWheel(b, 0.3, 0.36);
    return b;
  });

  // the rounded hood, white - or black with its red line - and a dark band of glass
  def('stationHood', 'תחנה עם חופה מעוגלת', 'Rounded hood station', function (b) {
    b.box(0.62, 0.05, 1.1, [CONCRETE, SNOW], 0, 0.025, 0);
    for (var s = -1; s <= 1; s += 2) { b.post(0.06, 0.3, 0.06, STEEL_L, s * 0.17, 0.05, 0.32); b.post(0.06, 0.3, 0.06, STEEL_L, s * 0.17, 0.05, -0.36); }
    var P = [[-0.25, 0], [0.25, 0], [0.31, 0.1], [0.27, 0.22], [0.14, 0.3], [-0.14, 0.3], [-0.27, 0.22], [-0.31, 0.1]];
    b.prism(P, 1.12, function (nx, ny, nz) { return Math.abs(nz) > 0.9 ? GLASS : HOOD; }, 0, 0.32, 0);
    for (s = -1; s <= 1; s += 2) { b.box(0.012, 0.075, 0.96, GLASS, s * 0.302, 0.46, 0, 0, 0, s * 0.3); b.box(0.012, 0.02, 1.0, RED, s * 0.288, 0.37, 0, 0, 0, -s * 0.5); }
    b.post(0.26, 0.26, 0.36, [WHITE, SNOW], 0.42, 0.05, -0.28);
    b.box(0.02, 0.09, 0.26, GLOW, 0.555, 0.2, -0.28);
    bullWheel(b, 0.28, 0.34);
    return b;
  }, [HOOD]);

  // the ribbed silver shell with hipped ends on blue legs (Samnaun: M1, N1, N4, O1, O4)
  def('stationShell', 'תחנת פח מצולע', 'Ribbed shell station', function (b) {
    b.box(0.6, 0.05, 1.06, [CONCRETE, SNOW], 0, 0.025, 0);
    for (var s = -1; s <= 1; s += 2) { b.post(0.06, 0.3, 0.06, BLUE, s * 0.18, 0.05, 0.3); b.post(0.06, 0.3, 0.06, BLUE, s * 0.18, 0.05, -0.34); }
    b.taper(0.54, 1.12, 0.54, 1.12, 0.12, RIB, 0, 0.34, 0, 0, 0, 0, true);
    b.taper(0.58, 1.16, 0.2, 0.72, 0.2, [RIB, SNOW], 0, 0.46, 0);
    for (var i = -4; i <= 4; i++) for (s = -1; s <= 1; s += 2) b.box(0.012, 0.12, 0.02, STEEL, s * 0.274, 0.4, i * 0.12);
    b.box(0.2, 0.09, 0.02, YELLOW, 0, 0.41, 0.568);                          // the yellow tag with the number of the lift
    bullWheel(b, 0.28, 0.32);
    return b;
  }, [RIB]);

  // ------------------------------------------------------------------ the party: Paznauner Taja
  // the old hut: sun-burnt timber, open truss in the gable, the long bar on the snow in front of it
  def('tajaHut', 'פצנאונר טאיה, הבקתה הישנה', 'Paznauner Taja, the old hut', function (b) {
    b.post(0.9, 0.34, 0.62, WOOD_OLD, 0, 0, -0.14);
    gable(b, 1.1, 0.86, 0.26, 0, 0.34, -0.08, 0x4a3f36, 0xb0713c);
    b.box(0.94, 0.06, 0.1, WOOD_D, 0, 0.2, 0.21);                             // the carved balcony
    b.box(0.94, 0.02, 0.11, HONEY, 0, 0.235, 0.21);
    b.box(0.03, 0.22, 0.02, WOOD_D, 0, 0.45, 0.355); b.box(0.5, 0.03, 0.02, WOOD_D, 0, 0.41, 0.355);
    b.box(0.07, 0.05, 0.03, WHITE, 0, 0.5, 0.36);                             // the antlers
    for (var i = -2; i <= 2; i++) { b.box(0.09, 0.08, 0.02, GLOW, i * 0.17, 0.1, 0.175); b.box(0.08, 0.06, 0.02, GLOW, i * 0.17, 0.29, 0.175); }
    b.box(0.8, 0.09, 0.07, WOOD_D, 0, 0.045, 0.4); b.box(0.84, 0.02, 0.1, HONEY, 0, 0.1, 0.4);         // the bar
    for (i = -3; i <= 3; i++) b.box(0.05, 0.035, 0.04, [BLUE, YELLOW, RED][(i + 3) % 3], i * 0.12, 0.018, 0.33);    // crates of beer
    b.post(0.08, 0.2, 0.08, WHITE, 0.2, 0.5, -0.3);
    return b;
  });

  // the big house with the roof terrace: glass screens, orange benches, parasols like white columns
  def('tajaTerrace', 'פצנאונר טאיה, מרפסת הגג', 'Paznauner Taja, the roof terrace', function (b) {
    b.post(0.5, 0.2, 0.5, [WHITE, SNOW], 0.25, 0, 0);
    b.box(0.51, 0.06, 0.51, HONEY, 0.25, 0.15, 0);
    b.post(0.48, 0.3, 0.5, WOOD, -0.25, 0, 0);
    gable(b, 0.58, 0.6, 0.18, -0.25, 0.3, 0, 0x3f3a36, WOOD_D);
    for (var i = 0; i < 3; i++) { b.box(0.08, 0.08, 0.02, GLOW, -0.4 + i * 0.15, 0.2, 0.255); b.box(0.08, 0.07, 0.02, GLASS, -0.4 + i * 0.15, 0.09, 0.255); b.box(0.1, 0.08, 0.02, GLASS, 0.1 + i * 0.15, 0.07, 0.255); }
    for (i = 0; i < 5; i++) { b.box(0.085, 0.07, 0.012, GLASS_L, 0.05 + i * 0.1, 0.24, 0.245); b.box(0.085, 0.07, 0.012, GLASS_L, 0.05 + i * 0.1, 0.24, -0.245); }
    for (i = 0; i < 4; i++) b.box(0.012, 0.07, 0.1, GLASS_L, 0.495, 0.24, -0.18 + i * 0.12);
    for (i = 0; i < 4; i++) for (var j = 0; j < 3; j++) b.box(0.07, 0.03, 0.05, ORANGE, 0.09 + i * 0.11, 0.225, -0.15 + j * 0.15);
    for (i = 0; i < 5; i++) { var x = 0.08 + i * 0.09, z = i % 2 ? 0.09 : -0.08; b.cyl(0.026, 0.014, 0.24, 6, WHITE, x, 0.2, z, 0, 0, 0, 0); b.cyl(0.018, 0.0, 0.03, 6, DARK, x, 0.44, z, 0, 0, 0, 0); }
    return b;
  });

  // the DJ's tower: a little wooden house on legs, two black columns of loudspeakers, a screen
  def('djTower', 'מגדל הדי-ג׳יי', 'DJ tower', function (b) {
    b.post(0.5, 0.42, 0.46, HONEY, 0, 0, 0);
    b.post(0.56, 0.34, 0.5, 0xd6a96f, 0, 0.42, 0);
    gable(b, 0.8, 0.7, 0.18, 0, 0.76, 0.02, 0x6b6660, HONEY);
    b.box(0.26, 0.17, 0.03, DARK, 0, 0.62, 0.255);                            // the window he stands in
    b.box(0.07, 0.1, 0.05, RED, 0, 0.59, 0.27); b.box(0.05, 0.05, 0.05, 0xf2c9a0, 0, 0.665, 0.27);
    b.box(0.46, 0.2, 0.03, 0x3fa9ff, 0, 0.36, 0.25); b.box(0.36, 0.05, 0.02, WHITE, 0, 0.39, 0.272); b.box(0.3, 0.035, 0.02, YELLOW, 0, 0.32, 0.272);
    for (var s = -1; s <= 1; s += 2) for (var i = 0; i < 5; i++) b.box(0.14, 0.085, 0.12, i % 2 ? 0x111214 : BLACK, s * 0.37, 0.34 + i * 0.09, 0.26 - Math.abs(i - 2) * 0.012, (2 - i) * 0.09);
    b.box(0.12, 0.05, 0.03, WHITE, 0, 0.87, 0.38);                            // the skull with its horns
    b.box(0.7, 0.04, 0.12, WOOD_D, 0, 0.44, -0.28);
    return b;
  });

  // five spruces standing close, as cheap as they come: a wood is thousands of them
  def('treeClump', 'חורש אשוחים', 'Spruce clump', function (b) {
    [[0, 0, 0.8, 0x1f5a36], [-0.3, 0.2, 0.62, 0x245f3a], [0.28, 0.24, 0.7, 0x1a4d2f], [0.22, -0.28, 0.58, 0x2a6a42], [-0.24, -0.26, 0.72, 0x1c5232]].forEach(function (t, k) {
      b.cyl(0.17, 0, t[2], 5, t[3], t[0], 0, t[1], 0, k, 0, 0);
    });
    return b;
  });

  // a guest of the party: ski boots, no skis, one arm in the air with a glass
  def('partyGuest', 'חוגג במסיבה', 'Party guest', function (b) {
    b.post(0.26, 0.36, 0.16, 0x25324c, 0, 0, 0);
    b.box(0.32, 0.32, 0.19, JACKET, 0, 0.52, 0);
    b.box(0.17, 0.16, 0.17, 0xf2c9a0, 0, 0.77, 0.01);
    b.box(0.19, 0.07, 0.19, DARK, 0, 0.87, 0);
    b.box(0.075, 0.36, 0.08, JACKET, 0.19, 0.8, 0.03, 0, 0, -0.18);
    b.box(0.075, 0.24, 0.08, JACKET, -0.2, 0.55, 0.06, -0.6, 0, 0);
    b.box(0.07, 0.07, 0.07, YELLOW, 0.225, 0.99, 0.03);
    return b;
  }, [JACKET]);

  // round standing tables like giant drink cans, and old barrels
  def('barTables', 'שולחנות עמידה', 'Standing tables', function (b) {
    var C = [[-0.36, -0.2, 0], [0.05, -0.34, 0], [0.38, -0.05, 1], [-0.08, 0.06, 0], [-0.4, 0.28, 1], [0.24, 0.34, 0]];
    C.forEach(function (q) {
      b.cyl(0.075, 0.075, 0.17, 8, q[2] ? WOOD_D : BLUE, q[0], 0, q[1], 0, 0, 0, 0);
      b.cyl(0.078, 0.078, 0.05, 8, q[2] ? HONEY : 0xd5dade, q[0], 0.06, q[1], 0, 0, 0, 0);
      b.cyl(0.1, 0.1, 0.02, 8, STEEL_L, q[0], 0.17, q[1]);
      b.box(0.03, 0.05, 0.03, YELLOW, q[0] + 0.03, 0.215, q[1]); b.box(0.03, 0.05, 0.03, YELLOW, q[0] - 0.04, 0.215, q[1] + 0.02);
    });
    return b;
  });

  // ------------------------------------------------------------------ Idalp
  // the house the two gondolas arrive in: mirror-blue glass, dark stone, a glass tower, the violet canopy
  def('idalpStation', 'תחנת אידאלפ', 'Idalp gondola station', function (b) {
    b.post(0.84, 0.12, 0.5, [WHITE, SNOW], 0, 0, 0.1);
    b.post(0.8, 0.2, 0.46, function (nx, ny) { return ny > 0.5 ? SNOW : GLASS_B; }, 0, 0.12, 0.1);
    for (var i = -2; i <= 2; i++) b.box(0.035, 0.2, 0.475, STONE_B, i * 0.19, 0.22, 0.1);
    b.box(0.86, 0.04, 0.52, [0xa9744a, SNOW], 0, 0.34, 0.1);                   // the shingle band
    b.box(0.2, 0.17, 0.03, BLACK, -0.22, 0.11, 0.35); b.box(0.2, 0.17, 0.03, BLACK, 0.22, 0.11, 0.35);       // where the cabins come in
    b.post(0.13, 0.44, 0.13, GLASS_L, 0.3, 0.12, -0.06); b.box(0.16, 0.025, 0.16, [DARK, SNOW], 0.3, 0.57, -0.06);
    for (i = 0; i < 7; i++) {                                                  // a quarter circle of solar panels on white columns
      var a = -0.95 + i * 0.32, x = Math.sin(a) * 0.46, z = 0.06 - Math.cos(a) * 0.44;
      b.box(0.17, 0.035, 0.16, [PV, SNOW], x, 0.22, z, 0, -a + Math.PI, 0);
      if (i % 2 === 0) b.cyl(0.014, 0.014, 0.2, 5, WHITE, x, 0, z, 0, 0, 0, 0);
    }
    return b;
  });

  // Restaurant Idalp: three floors, two rounded terraces with glass rails, a shingled pyramid on top
  def('idalpRestaurant', 'מסעדת אידאלפ', 'Restaurant Idalp', function (b) {
    b.post(1.0, 0.2, 0.36, [CREAM, SNOW], 0, 0, -0.08);
    b.post(0.96, 0.1, 0.34, [WOOD, SNOW], 0, 0.2, -0.08);
    b.box(1.02, 0.03, 0.4, [WOOD_D, SNOW], 0, 0.31, -0.08);
    for (var f = 0; f < 2; f++) for (var s = -1; s <= 1; s += 2) {
      b.cyl(0.2, 0.2, 0.03, 12, [CREAM, 0xc9b79a], s * 0.23, 0.08 + f * 0.1, 0.08);
      b.cyl(0.2, 0.2, 0.035, 12, GLASS_L, s * 0.23, 0.11 + f * 0.1, 0.08, 0, 0, 0, 0);
    }
    for (var i = 0; i < 9; i++) { b.box(0.07, 0.05, 0.02, GLASS, -0.44 + i * 0.11, 0.05, 0.105); b.box(0.07, 0.05, 0.02, i % 3 ? GLASS : GLOW, -0.44 + i * 0.11, 0.25, 0.095); }
    b.box(0.3, 0.035, 0.02, BLACK, 0, 0.185, 0.112);                           // RESTAURANT IDALP
    b.taper(0.24, 0.24, 0.02, 0.02, 0.16, 0x7d7a74, 0.14, 0.32, -0.08);
    b.post(0.22, 0.3, 0.4, WOOD, 0.4, 0, -0.06); gable(b, 0.3, 0.46, 0.1, 0.4, 0.3, -0.06, 0x7d7a74, WOOD_D);
    for (i = 0; i < 6; i++) { b.box(0.07, 0.03, 0.03, STEEL_L, -0.4 + i * 0.13, 0.04, 0.34); b.box(0.02, 0.06, 0.04, RED, -0.44 + i * 0.13, 0.035, 0.34); b.box(0.05, 0.09, 0.012, [BLUE, YELLOW, RED][i % 3], -0.4 + i * 0.13, 0.05, 0.32, -0.2); }
    return b;
  });

  // Alpenhaus: stone piers, glass, honey wood, one wide flat roof; red loungers on its terrace, long tables in the snow
  def('alpenhaus', 'אלפנהאוס', 'Alpenhaus', function (b) {
    b.post(0.94, 0.26, 0.28, GLASS, 0, 0, -0.14);
    for (var i = 0; i < 6; i++) b.post(0.06, 0.27, 0.32, STONE_B, -0.44 + i * 0.176, 0, -0.13);
    b.box(0.98, 0.05, 0.12, HONEY, 0, 0.14, 0.04);
    b.box(1.06, 0.035, 0.5, [WOOD, SNOW], 0, 0.285, -0.1);
    b.box(0.42, 0.055, 0.02, BLACK, 0, 0.225, 0.02);                           // the big letters
    for (i = 0; i < 9; i++) b.box(0.05, 0.02, 0.06, RED, -0.42 + i * 0.105, 0.175, 0.06, -0.3);
    for (i = 0; i < 5; i++) for (var j = 0; j < 3; j++) { b.box(0.13, 0.018, 0.035, 0xa8713f, -0.36 + i * 0.18, 0.05, 0.2 + j * 0.1); b.box(0.02, 0.045, 0.03, WOOD_D, -0.36 + i * 0.18, 0.022, 0.2 + j * 0.1); }
    return b;
  });

  // the ski school with the green crocodile in a red helmet on its roof
  def('skiSchoolCroc', 'בית ספר לסקי עם התנין', 'Ski school with the crocodile', function (b) {
    b.post(0.9, 0.3, 0.62, 0x3a2a20, 0, 0, -0.08);
    b.box(0.92, 0.1, 0.02, GLASS, 0, 0.22, 0.24);
    b.box(1.0, 0.05, 0.76, [0x4a3328, SNOW], 0, 0.32, -0.06);
    b.box(0.6, 0.05, 0.02, WHITE, 0, 0.12, 0.24);
    for (var k = 0; k < 3; k++) b.box(0.06, 0.16, 0.02, k === 1 ? WHITE : RED, 0.32 + k * 0.055, 0.2, 0.252, 0, 0, -0.35);
    b.ball(0.2, GREEN, 0, 0.54, -0.08, 0.95, 1.15, 0.8);                       // belly
    b.ball(0.15, 0xd9e87a, 0, 0.52, 0.02, 0.8, 1.1, 0.6);
    b.ball(0.13, GREEN, 0, 0.84, -0.05, 1, 0.9, 1);
    b.box(0.13, 0.05, 0.26, GREEN, 0, 0.8, 0.12); b.box(0.12, 0.02, 0.24, WHITE, 0, 0.772, 0.12);            // the long snout and its teeth
    b.ball(0.135, RED, 0, 0.92, -0.08, 1, 0.75, 1);
    for (var s = -1; s <= 1; s += 2) {
      b.ball(0.035, WHITE, s * 0.07, 0.885, 0.06); b.box(0.3, 0.08, 0.08, GREEN, s * 0.28, 0.62, -0.02, 0, 0, s * 0.45);
      b.box(0.1, 0.1, 0.18, GREEN, s * 0.12, 0.38, 0.06);
    }
    return b;
  });

  // the wall with the map of the pistes and their green and red lamps
  def('pisteBoard', 'לוח המסלולים', 'Piste map board', function (b) {
    b.post(0.04, 0.16, 0.04, STEEL, -0.38, 0, 0); b.post(0.04, 0.16, 0.04, STEEL, 0.38, 0, 0);
    b.box(1.0, 0.48, 0.05, BLACK, 0, 0.38, 0);
    b.box(0.62, 0.38, 0.02, 0xdcebf7, 0, 0.38, 0.03);
    b.prism([[-0.3, 0], [0.3, 0], [0.12, 0.2], [0, 0.12], [-0.14, 0.26]], 0.012, 0x7fa9cf, 0, 0.22, 0.042);
    b.box(0.3, 0.015, 0.01, RED, -0.05, 0.33, 0.052, 0, 0, 0.6); b.box(0.3, 0.015, 0.01, BLUE, 0.08, 0.3, 0.052, 0, 0, -0.4);
    for (var s = -1; s <= 1; s += 2) for (var i = 0; i < 6; i++) b.box(0.09, 0.03, 0.015, i % 4 === 3 ? RED : GREEN, s * 0.4, 0.22 + i * 0.065, 0.032);
    b.cyl(0.012, 0.012, 0.9, 4, WHITE, 0.56, 0, 0, 0, 0, 0, 0); b.box(0.2, 0.12, 0.012, RED, 0.67, 0.83, 0);
    return b;
  });

  // rows of deck chairs turned to the sun
  def('deckChairs', 'כיסאות נוח', 'Deck chairs', function (b) {
    for (var r = 0; r < 3; r++) for (var i = 0; i < 6; i++) {
      var x = -0.42 + i * 0.168, z = -0.28 + r * 0.28, c = [BLUE, WHITE, RED, BLUE, YELLOW, WHITE][(i + r * 2) % 6];
      b.box(0.1, 0.02, 0.13, c, x, 0.05, z + 0.04); b.box(0.1, 0.02, 0.13, c, x, 0.1, z - 0.06, 1.0); b.box(0.09, 0.04, 0.015, WOOD_D, x, 0.02, z + 0.06);
    }
    return b;
  });
})();
