/* models_village.js - the houses and the furniture of a real ski village and its mountain
 * (three.js r128, global THREE; the tools come from models_decor.js through window.SKI_KIT).
 *
 * Same rules as models_decor.js: +Y up, base on y = 0, centred in x/z, largest dimension 1,
 * front = +Z. The walls of the houses are repaintable (last argument of def()): the bake gives
 * every house of a village its own plaster.
 */
(function () {
  'use strict';
  var K = window.SKI_KIT;
  if (!K) return;
  var def = K.def;

  var WHITE = 0xffffff, SNOW = 0xf4f8fc, SNOW_SH = 0xdbe6f0, CREAM = 0xf3ead6;
  var DARK = 0x23272e, GLASS = 0x26384d, GLASS_L = 0x5f86a8, GLOW = 0xffd66b;
  var WOOD = 0x8f5c32, WOOD_D = 0x6b4323, WOOD_L = 0xb9824c, STONE = 0x8d949b, STONE_L = 0xb4bac0;
  var STEEL = 0x596069, STEEL_L = 0x9aa3ad, RED = 0xd9382c, YELLOW = 0xffc93c, BLUE = 0x2d6cc0, GREEN = 0x3c8f4f;
  var CONCRETE = 0xb9bdc1, SLATE = 0x4d5560, TIN = 0x9c4a3a, COPPER = 0x5f9a86;
  // repaintable
  var WALL = 0xf1e7d2, WALL2 = 0xe9dcc4, BLOCK = 0xd8d2c8, PLASTER = 0xf3f0e9;
  var TERRA = 0xd9763c, UMBER = 0x3b2b24;

  function snowGable(b, w, d, h, y, z, roofCol) {
    // a gable roof along Z with its two slabs of snow
    b.prism([[-w / 2, 0], [w / 2, 0], [0, h]], d, roofCol, 0, y, z || 0);
    var ang = Math.atan2(h, w / 2), L = Math.sqrt(h * h + w * w / 4) + 0.04;
    b.box(L, 0.05, d + 0.08, [SNOW_SH, SNOW], w / 4, y + h / 2 + 0.03, z || 0, 0, 0, -ang);
    b.box(L, 0.05, d + 0.08, [SNOW_SH, SNOW], -w / 4, y + h / 2 + 0.03, z || 0, 0, 0, ang);
  }
  function windows(b, w, y, z, n, col, ww, wh) {
    for (var i = 0; i < n; i++) b.box(ww || 0.07, wh || 0.07, 0.02, col, (i - (n - 1) / 2) * (w / n), y, z);
  }

  // ---------------------------------------------------------------- Tyrol
  // a house of the village: plastered, a wooden gable, flower balconies, a big roof
  def('houseAlpine', 'בית כפר אלפיני', 'Alpine village house', function (b) {
    b.post(0.78, 0.42, 0.9, WALL, 0, 0, 0);
    b.prism([[-0.39, 0], [0.39, 0], [0, 0.3]], 0.9, function (nx, ny, nz) { return Math.abs(nz) > 0.9 ? WOOD : WOOD_D; }, 0, 0.42, 0);
    snowGable(b, 0.92, 1.0, 0.36, 0.42, 0, WOOD_D);
    b.box(0.8, 0.05, 0.1, WOOD_D, 0, 0.24, 0.48);                            // balcony
    b.box(0.8, 0.03, 0.02, RED, 0, 0.28, 0.535);                             // geraniums (even in winter, it is a toy)
    windows(b, 0.7, 0.13, 0.455, 3, GLOW);
    windows(b, 0.7, 0.34, 0.455, 3, GLASS);
    b.box(0.1, 0.16, 0.02, WOOD_D, 0.27, 0.08, 0.455);
    b.post(0.09, 0.22, 0.09, STONE, -0.2, 0.55, -0.2);
    return b;
  }, [WALL]);

  // a hotel of the valley: four floors of balconies under one wide roof
  def('hotelAlpine', 'מלון אלפיני', 'Alpine hotel', function (b) {
    var f;
    b.post(1.0, 0.16, 0.62, STONE_L, 0, 0, 0);                               // ground floor: stone, big windows
    windows(b, 0.9, 0.08, 0.315, 5, GLOW, 0.11, 0.09);
    b.box(0.16, 0.13, 0.03, WOOD_D, 0, 0.065, 0.32);
    b.post(1.0, 0.42, 0.62, WALL, 0, 0.16, 0);
    for (f = 0; f < 3; f++) {
      b.box(1.04, 0.035, 0.08, WOOD, 0, 0.19 + f * 0.14, 0.345);             // balcony rails
      windows(b, 0.94, 0.25 + f * 0.14, 0.315, 6, f === 1 ? GLOW : GLASS, 0.07, 0.065);
      b.box(0.02, 0.07, 0.5, GLASS, 0.505, 0.25 + f * 0.14, 0);
      b.box(0.02, 0.07, 0.5, GLASS, -0.505, 0.25 + f * 0.14, 0);
    }
    // the roof runs along the long side; a wooden gable in the middle
    b.prism([[-0.36, 0], [0.36, 0], [0, 0.2]], 1.0, WOOD_D, 0, 0.58, 0, 0, Math.PI / 2, 0);
    var ang = Math.atan2(0.2, 0.36);
    b.box(1.1, 0.05, 0.45, [SNOW_SH, SNOW], 0, 0.69, 0.19, ang, 0, 0);
    b.box(1.1, 0.05, 0.45, [SNOW_SH, SNOW], 0, 0.69, -0.19, -ang, 0, 0);
    b.prism([[-0.2, 0], [0.2, 0], [0, 0.16]], 0.3, function (nx, ny, nz) { return nz > 0.9 ? WOOD : WOOD_D; }, 0, 0.58, 0.25);
    b.box(0.26, 0.04, 0.3, [SNOW_SH, SNOW], 0.1, 0.67, 0.25, 0, 0, -0.67);
    b.box(0.26, 0.04, 0.3, [SNOW_SH, SNOW], -0.1, 0.67, 0.25, 0, 0, 0.67);
    b.post(0.07, 0.14, 0.07, STONE, 0.3, 0.66, -0.1);
    return b;
  }, [WALL]);

  // a grand hotel: two wings and a tower with a pointed hat
  def('hotelGrand', 'מלון גדול', 'Grand hotel', function (b) {
    var f, s;
    b.post(1.0, 0.14, 0.5, STONE_L, 0, 0, 0);
    windows(b, 0.92, 0.07, 0.255, 7, GLOW, 0.08, 0.08);
    b.post(1.0, 0.44, 0.5, WALL2, 0, 0.14, 0);
    for (f = 0; f < 4; f++) {
      windows(b, 0.94, 0.2 + f * 0.105, 0.255, 8, (f + 1) % 2 ? GLASS : GLOW, 0.055, 0.055);
      if (f < 3) b.box(1.03, 0.025, 0.06, WOOD_D, 0, 0.155 + f * 0.105, 0.275);
    }
    b.prism([[-0.3, 0], [0.3, 0], [0, 0.17]], 1.0, SLATE, 0, 0.58, 0, 0, Math.PI / 2, 0);
    var ang = Math.atan2(0.17, 0.3);
    b.box(1.06, 0.045, 0.36, [SNOW_SH, SNOW], 0, 0.675, 0.155, ang, 0, 0);
    b.box(1.06, 0.045, 0.36, [SNOW_SH, SNOW], 0, 0.675, -0.155, -ang, 0, 0);
    for (s = -1; s <= 1; s += 2) {                                           // corner towers
      b.post(0.2, 0.72, 0.2, WALL2, s * 0.42, 0, 0.2);
      b.taper(0.24, 0.24, 0, 0, 0.26, SLATE, s * 0.42, 0.72, 0.2, 0, 0, 0, true);
      b.box(0.08, 0.08, 0.02, GLOW, s * 0.42, 0.6, 0.305);
    }
    b.box(0.3, 0.06, 0.16, RED, 0, 0.17, 0.3);                               // the canopy over the door
    return b;
  }, [WALL2]);

  // the parish church of a Tyrolean village: white, tall narrow windows, a slim pointed spire
  def('churchSpire', 'כנסיית הכפר', 'Parish church', function (b) {
    var ROOF = 0x5a4334;
    b.post(0.34, 0.34, 0.6, WHITE, 0, 0, -0.1);                              // nave
    b.prism([[-0.2, 0], [0.2, 0], [0, 0.2]], 0.62, function (nx, ny, nz) { return Math.abs(nz) > 0.9 ? WHITE : ROOF; }, 0, 0.34, -0.1);
    b.box(0.25, 0.04, 0.64, [SNOW_SH, SNOW], 0.1, 0.45, -0.1, 0, 0, -0.78);
    b.box(0.25, 0.04, 0.64, [SNOW_SH, SNOW], -0.1, 0.45, -0.1, 0, 0, 0.78);
    b.cyl(0.15, 0.15, 0.3, 6, WHITE, 0, 0, -0.42, 0, 0, 0, 0);               // choir
    b.cyl(0.17, 0, 0.14, 6, ROOF, 0, 0.3, -0.42, 0, 0, 0, 0);
    b.post(0.2, 0.62, 0.2, WHITE, 0, 0, 0.28);                               // tower
    b.box(0.21, 0.09, 0.07, GLASS, 0, 0.52, 0.28); b.box(0.07, 0.09, 0.21, GLASS, 0, 0.52, 0.28);
    b.box(0.09, 0.09, 0.02, 0x2d4f8a, 0, 0.4, 0.385);                        // clock
    b.taper(0.24, 0.24, 0.1, 0.1, 0.07, ROOF, 0, 0.62, 0.28, 0, 0, 0, true);
    b.cyl(0.07, 0, 0.3, 8, ROOF, 0, 0.69, 0.28, 0, 0, 0, 0);                 // the needle
    b.box(0.012, 0.06, 0.012, YELLOW, 0, 1.0, 0.28); b.box(0.04, 0.012, 0.012, YELLOW, 0, 1.01, 0.28);
    for (var s = -1; s <= 1; s += 2) for (var k = 0; k < 3; k++) b.box(0.02, 0.14, 0.05, GLASS, s * 0.171, 0.19, -0.28 + k * 0.17);
    b.box(0.08, 0.13, 0.02, WOOD_D, 0, 0.065, 0.385);
    return b;
  });

  def('chapel', 'קפלה', 'Chapel', function (b) {
    b.post(0.5, 0.44, 0.8, WHITE, 0, 0, 0);
    b.prism([[-0.3, 0], [0.3, 0], [0, 0.3]], 0.84, function (nx, ny, nz) { return Math.abs(nz) > 0.9 ? WHITE : WOOD_D; }, 0, 0.44, 0);
    b.box(0.38, 0.05, 0.9, [SNOW_SH, SNOW], 0.15, 0.61, 0, 0, 0, -0.78);
    b.box(0.38, 0.05, 0.9, [SNOW_SH, SNOW], -0.15, 0.61, 0, 0, 0, 0.78);
    b.post(0.14, 0.2, 0.14, WOOD_D, 0, 0.7, 0.26);                           // bell turret
    b.cyl(0.11, 0, 0.2, 4, WOOD_D, 0, 0.9, 0.26, 0, Math.PI / 4, 0, 0);
    b.box(0.12, 0.2, 0.02, WOOD_D, 0, 0.1, 0.405);
    return b;
  });

  // ---------------------------------------------------------------- Caucasus
  // an apartment block of a new resort quarter: six floors, flat roof, a grid of balconies
  def('apartmentBlock', 'בניין דירות נופש', 'Resort apartment block', function (b) {
    var f;
    b.post(0.62, 0.1, 0.42, DARK, 0, 0, 0);                                  // glass ground floor: shops, rentals
    windows(b, 0.56, 0.05, 0.215, 4, GLOW, 0.1, 0.06);
    b.post(0.62, 0.78, 0.42, BLOCK, 0, 0.1, 0);
    for (f = 0; f < 6; f++) {
      b.box(0.5, 0.025, 0.07, WOOD_L, 0, 0.14 + f * 0.125, 0.235);           // balcony slabs with timber fronts
      windows(b, 0.5, 0.2 + f * 0.125, 0.212, 4, f % 3 === 1 ? GLOW : GLASS, 0.075, 0.07);
      b.box(0.02, 0.07, 0.3, GLASS, 0.312, 0.2 + f * 0.125, 0); b.box(0.02, 0.07, 0.3, GLASS, -0.312, 0.2 + f * 0.125, 0);
    }
    b.post(0.12, 0.82, 0.02, DARK, 0.25, 0.1, 0.215);                        // the dark stair tower
    b.box(0.66, 0.05, 0.46, [SNOW_SH, SNOW], 0, 0.905, 0);
    b.post(0.14, 0.06, 0.14, STEEL, -0.15, 0.93, -0.05);
    return b;
  }, [BLOCK]);

  // ---- Gudauri, from photographs (Wikimedia Commons, "Gudauri (4)", "(6)", "(10)", "(11)"):
  // long and low, never a tower. See docs/SOURCES.md.

  // a block of the old resort: a long slab, white plaster with bays of terracotta balconies,
  // the two top floors dark brown and overhanging, a taller corner tower, thick snow on the flat roof
  def('blockGudauri', 'בלוק דירות גודאורי', 'Gudauri apartment slab', function (b) {
    var f, k, BAYS = [-0.2, 0.1, 0.38];
    b.post(1.0, 0.06, 0.3, STONE, 0, 0, 0);
    windows(b, 0.9, 0.032, 0.152, 6, GLOW, 0.08, 0.035);
    b.post(1.0, 0.24, 0.3, PLASTER, 0, 0.06, 0);
    b.post(1.03, 0.1, 0.33, UMBER, 0, 0.3, 0);
    windows(b, 0.86, 0.35, 0.167, 6, GLASS_L, 0.06, 0.04);
    b.box(0.9, 0.035, 0.01, GLASS_L, 0, 0.35, -0.167);
    for (k = 0; k < 3; k++) {
      b.box(0.15, 0.24, 0.02, TERRA, BAYS[k], 0.18, 0.155);
      if (k !== 1) b.box(0.15, 0.24, 0.02, TERRA, BAYS[k] - 0.12, 0.18, -0.155);
      for (f = 0; f < 4; f++) b.box(0.16, 0.012, 0.05, STEEL_L, BAYS[k], 0.068 + f * 0.06, 0.18);
    }
    for (f = 0; f < 4; f++) {
      b.box(0.05, 0.035, 0.01, GLASS, -0.05, 0.095 + f * 0.06, 0.152);
      b.box(0.05, 0.035, 0.01, f === 2 ? GLOW : GLASS, 0.24, 0.095 + f * 0.06, 0.152);
      b.box(0.07, 0.035, 0.01, f === 1 ? GLOW : GLASS, -0.14, 0.095 + f * 0.06, -0.152);
      b.box(0.07, 0.035, 0.01, GLASS, 0.24, 0.095 + f * 0.06, -0.152);
    }
    b.post(0.17, 0.44, 0.33, PLASTER, -0.42, 0, 0.012);                     // the corner tower
    b.box(0.1, 0.3, 0.01, GLASS_L, -0.42, 0.24, 0.18);
    b.post(0.2, 0.05, 0.36, UMBER, -0.42, 0.44, 0.012);
    b.box(0.22, 0.035, 0.38, [SNOW_SH, SNOW], -0.42, 0.507, 0.012);
    b.box(1.05, 0.04, 0.35, [SNOW_SH, SNOW], 0.01, 0.42, 0);
    b.post(0.05, 0.05, 0.05, STEEL, 0.25, 0.44, -0.05);
    return b;
  }, [PLASTER]);

  // a block of New Gudauri: chalet style - a stone ground floor, pale plaster, a wooden balcony
  // along every floor, one long pitched roof with two gables to the front
  def('blockChalet', 'בלוק שאלה ניו גודאורי', 'New Gudauri chalet block', function (b) {
    var f, i, s, ang = Math.atan2(0.13, 0.21);
    b.post(1.0, 0.08, 0.36, STONE_L, 0, 0, 0);
    windows(b, 0.92, 0.04, 0.182, 6, GLOW, 0.09, 0.045);
    b.post(1.0, 0.3, 0.36, PLASTER, 0, 0.08, 0);
    for (f = 0; f < 5; f++) {
      b.box(0.9, 0.032, 0.01, f % 2 ? GLASS : GLASS_L, 0, 0.115 + f * 0.06, 0.182);
      b.box(0.9, 0.032, 0.01, GLASS, 0, 0.115 + f * 0.06, -0.182);
      if (f) { b.box(1.02, 0.022, 0.05, WOOD_D, 0, 0.082 + f * 0.06, 0.2); b.box(1.02, 0.022, 0.05, WOOD_D, 0, 0.082 + f * 0.06, -0.2); }
    }
    for (i = -2; i <= 2; i++) b.post(0.018, 0.3, 0.018, WOOD, i * 0.24, 0.08, 0.215);
    b.prism([[-0.21, 0], [0.21, 0], [0, 0.13]], 1.02, function (nx) { return Math.abs(nx) > 0.9 ? WOOD : UMBER; }, 0, 0.38, 0, 0, Math.PI / 2, 0);
    b.box(1.08, 0.04, 0.27, [SNOW_SH, SNOW], 0, 0.455, 0.115, ang, 0, 0);
    b.box(1.08, 0.04, 0.27, [SNOW_SH, SNOW], 0, 0.455, -0.115, -ang, 0, 0);
    for (s = -1; s <= 1; s += 2) {                                           // the gables to the front
      b.prism([[-0.11, 0], [0.11, 0], [0, 0.1]], 0.2, function (nx, ny, nz) { return nz > 0.9 ? WOOD : UMBER; }, s * 0.27, 0.38, 0.13);
      b.box(0.14, 0.03, 0.22, [SNOW_SH, SNOW], s * 0.27 + 0.058, 0.44, 0.13, 0, 0, -0.74);
      b.box(0.14, 0.03, 0.22, [SNOW_SH, SNOW], s * 0.27 - 0.058, 0.44, 0.13, 0, 0, 0.74);
    }
    return b;
  }, [PLASTER]);

  // the Marco Polo, the big old hotel on the piste: four floors of deep dark-wood balconies
  // between plaster piers on a stone base, and beside it the low round stone hall under its cap of snow
  def('hotelMarcoPolo', 'מלון מרקו פולו', 'Hotel Marco Polo', function (b) {
    var f, i;
    b.post(0.68, 0.08, 0.28, STONE, -0.16, 0, 0);
    b.post(0.68, 0.27, 0.26, CREAM, -0.16, 0.08, -0.01);
    for (f = 0; f < 3; f++) {
      b.box(0.66, 0.05, 0.01, GLASS, -0.16, 0.135 + f * 0.088, 0.122);
      b.box(0.68, 0.035, 0.06, WOOD_D, -0.16, 0.095 + f * 0.088, 0.15);
      b.box(0.62, 0.045, 0.01, f === 1 ? GLOW : GLASS, -0.16, 0.135 + f * 0.088, -0.142);
    }
    for (i = 0; i < 6; i++) b.post(0.022, 0.27, 0.07, CREAM, -0.49 + i * 0.132, 0.08, 0.145);
    b.box(0.72, 0.055, 0.34, [SNOW_SH, SNOW], -0.16, 0.378, 0.01);
    b.post(0.05, 0.07, 0.05, CREAM, -0.38, 0.39, -0.06); b.post(0.05, 0.07, 0.05, CREAM, 0.02, 0.39, -0.06);
    b.post(0.2, 0.07, 0.2, WOOD_D, 0.2, 0, 0.1);                             // the link, timber and glass
    b.box(0.16, 0.04, 0.01, GLOW, 0.2, 0.035, 0.202);
    b.box(0.23, 0.03, 0.23, [SNOW_SH, SNOW], 0.2, 0.085, 0.1);
    b.cyl(0.2, 0.2, 0.1, 10, STONE, 0.34, 0, 0.12, 0, 0, 0, 1);              // the round hall
    b.cyl(0.203, 0.203, 0.03, 10, GLASS, 0.34, 0.035, 0.12, 0, 0, 0, 0);
    b.cyl(0.23, 0.16, 0.05, 10, [SNOW_SH, SNOW], 0.34, 0.1, 0.12);
    b.cyl(0.16, 0.04, 0.035, 10, SNOW, 0.34, 0.15, 0.12);
    return b;
  });

  // a house of a Georgian mountain village: stone below, a wooden gallery above, a tin roof
  def('houseCaucasus', 'בית כפר קווקזי', 'Caucasus village house', function (b) {
    b.post(0.9, 0.26, 0.62, STONE_L, 0, 0, 0);
    b.post(0.9, 0.26, 0.5, WALL, 0, 0.26, -0.06);
    b.box(0.92, 0.03, 0.16, WOOD, 0, 0.275, 0.26);                           // the gallery
    for (var i = -2; i <= 2; i++) b.post(0.025, 0.24, 0.025, WOOD_D, i * 0.21, 0.28, 0.32);
    b.taper(1.0, 0.76, 0.5, 0.1, 0.24, TIN, 0, 0.52, 0, 0, 0, 0, true);      // hipped tin roof, the snow slid off one side
    b.box(0.74, 0.04, 0.36, [SNOW_SH, SNOW], 0, 0.67, -0.17, -0.62);
    windows(b, 0.8, 0.39, 0.195, 3, GLASS, 0.09, 0.1);
    b.box(0.12, 0.18, 0.02, WOOD_D, -0.25, 0.09, 0.315);
    windows(b, 0.4, 0.14, 0.315, 2, GLOW, 0.08, 0.08);
    return b;
  }, [WALL]);

  // ---------------------------------------------------------------- on the mountain
  // a mountain restaurant: a long house with a sun terrace, parasols and deck chairs
  def('mountainRestaurant', 'מסעדת הרים', 'Mountain restaurant', function (b) {
    b.post(0.9, 0.1, 0.5, STONE_L, 0, 0, -0.2);
    b.post(0.9, 0.2, 0.5, WOOD, 0, 0.1, -0.2);
    b.box(0.8, 0.1, 0.02, GLASS_L, 0, 0.2, 0.055);                           // the panorama window
    snowGable(b, 1.0, 0.56, 0.2, 0.3, -0.2, WOOD_D);
    b.box(1.0, 0.03, 0.42, WOOD_L, 0, 0.045, 0.27);                          // terrace deck
    b.box(1.0, 0.05, 0.015, WOOD_D, 0, 0.09, 0.475);
    var cols = [RED, YELLOW, 0xf08a2c, RED];
    for (var i = 0; i < 4; i++) {
      var x = (i - 1.5) * 0.23;
      b.cyl(0.008, 0.008, 0.16, 3, STEEL, x, 0.06, 0.3, 0, 0, 0, 0);
      b.cyl(0.085, 0, 0.05, 6, cols[i], x, 0.2, 0.3, 0, 0, 0, 0);            // parasols
      b.box(0.06, 0.015, 0.1, i % 2 ? BLUE : WHITE, x + 0.09, 0.075, 0.4, -0.3);   // deck chairs
    }
    b.post(0.07, 0.16, 0.07, STONE, 0.3, 0.4, -0.3);
    return b;
  });

  // a modern summit restaurant: a glass drum under a flat disc of a roof
  def('restaurantGlass', 'מסעדת פנורמה', 'Panorama restaurant', function (b) {
    b.cyl(0.46, 0.46, 0.08, 10, CONCRETE, 0, 0, 0, 0, 0, 0, 2);
    b.cyl(0.4, 0.42, 0.26, 10, GLASS_L, 0, 0.08, 0, 0, 0, 0, 0);
    for (var i = 0; i < 10; i++) {
      var a = i * Math.PI / 5;
      b.post(0.025, 0.26, 0.025, STEEL, 0.415 * Math.cos(a), 0.08, 0.415 * Math.sin(a));
    }
    b.cyl(0.5, 0.5, 0.05, 10, [STEEL, SNOW], 0, 0.34, 0, 0, 0, 0, 3);
    b.cyl(0.2, 0.2, 0.1, 8, [STEEL_L, SNOW], 0, 0.39, 0, 0, 0, 0, 2);
    return b;
  });

  // the open-air stage of the mountain concerts
  def('concertStage', 'במת הופעות', 'Concert stage', function (b) {
    b.box(1.0, 0.12, 0.5, DARK, 0, 0.06, 0);
    for (var s = -1; s <= 1; s += 2) {
      b.post(0.05, 0.56, 0.05, STEEL_L, s * 0.46, 0.12, 0.2); b.post(0.05, 0.56, 0.05, STEEL_L, s * 0.46, 0.12, -0.2);
      b.post(0.12, 0.34, 0.1, DARK, s * 0.4, 0.12, 0.26);                    // speaker stacks
    }
    b.prism([[-0.5, 0], [0.5, 0], [0.4, 0.1], [0, 0.16], [-0.4, 0.1]], 0.52, function (nx, ny) { return ny > 0.3 ? SNOW : STEEL; }, 0, 0.68, 0);
    b.box(0.9, 0.5, 0.02, 0x7a2bd0, 0, 0.4, -0.22);                          // the backdrop
    b.box(0.5, 0.12, 0.02, YELLOW, 0, 0.5, -0.205);
    for (var i = -3; i <= 3; i++) b.box(0.03, 0.03, 0.03, i % 2 ? 0xff4fa3 : 0x4fd8ff, i * 0.12, 0.67, 0.22);   // lights
    return b;
  });

  // a snow gun on its tower
  def('snowCannon', 'תותח שלג', 'Snow cannon', function (b) {
    b.cyl(0.05, 0.035, 0.6, 5, STEEL_L, 0, 0, 0, 0, 0, 0, 0);
    b.cyl(0.2, 0.17, 0.34, 8, YELLOW, 0, 0.72, -0.1, 1.15, 0, 0, 3);         // the fan barrel, pointing up the slope
    b.cyl(0.21, 0.21, 0.03, 8, DARK, 0, 0.86, 0.2, 1.15, 0, 0, 3);
    b.box(0.2, 0.16, 0.2, STEEL, 0, 0.56, -0.02);
    return b;
  });

  // steel snow bridges against avalanches: three rows across a steep slope
  def('avalancheFence', 'גדרות מפולות', 'Avalanche barriers', function (b) {
    for (var r = 0; r < 3; r++) {
      var z = (r - 1) * 0.36, y = r * 0.16;
      b.box(1.0, 0.2, 0.02, STEEL, 0, y + 0.12, z, -0.5);
      for (var i = -2; i <= 2; i++) b.box(0.02, 0.26, 0.02, STEEL_L, i * 0.24, y + 0.1, z - 0.08, 0.55);
      b.box(1.0, 0.03, 0.1, [SNOW_SH, SNOW], 0, y + 0.22, z + 0.07);
    }
    return b;
  });

  // the cross on a summit
  def('summitCross', 'צלב פסגה', 'Summit cross', function (b) {
    b.cyl(0.2, 0.1, 0.12, 6, STONE, 0, 0, 0, 0, 0, 0, 0);
    b.post(0.06, 0.88, 0.06, WOOD_D, 0, 0.12, 0);
    b.box(0.5, 0.06, 0.06, WOOD_D, 0, 0.74, 0);
    b.box(0.54, 0.02, 0.08, SNOW, 0, 0.78, 0);
    return b;
  });

  // a border hut with its barrier (the customs between two countries on one piste)
  def('customsHut', 'ביתן מכס', 'Customs hut', function (b) {
    b.post(0.4, 0.3, 0.4, WALL, -0.25, 0, 0);
    b.box(0.5, 0.05, 0.5, [SNOW_SH, SNOW], -0.25, 0.33, 0);
    b.box(0.2, 0.12, 0.02, GLASS, -0.25, 0.2, 0.205);
    b.post(0.04, 0.24, 0.04, WHITE, 0.05, 0, 0.1);
    for (var i = 0; i < 5; i++) b.box(0.09, 0.03, 0.03, i % 2 ? WHITE : RED, 0.1 + i * 0.09, 0.22, 0.1);   // the barrier
    b.post(0.02, 0.6, 0.02, STEEL_L, -0.42, 0.35, -0.15);
    b.box(0.2, 0.13, 0.01, RED, -0.31, 0.86, -0.15);                         // a flag
    return b;
  }, [WALL]);

  // ---------------------------------------------------------------- monuments
  // a half-round wall of arches with a bright mosaic inside, on the edge of a gorge
  // (the Friendship Monument above Gudauri)
  def('mosaicArc', 'אנדרטת הפסיפס', 'Mosaic panorama monument', function (b) {
    var n = 9, R = 0.5, i, a, x, z;
    var MOS = [0xd9482c, 0xf0b429, 0x2d6cc0, 0x3c9f6a, 0xe86f9a, 0xf08a2c, 0x38b8c8, 0xc23a5a, 0xf5d547];
    for (i = 0; i < n; i++) {
      a = Math.PI * (i + 0.5) / n; x = R * Math.cos(a); z = -R * Math.sin(a) + 0.25;
      b.box(0.185, 0.14, 0.05, STONE_L, x, 0.07, z, 0, a - Math.PI / 2, 0);              // arcade
      b.box(0.07, 0.1, 0.055, DARK, x, 0.05, z, 0, a - Math.PI / 2, 0);                  // its openings
      b.box(0.185, 0.26, 0.05, STONE_L, x, 0.27, z, 0, a - Math.PI / 2, 0);              // the wall above
      b.box(0.175, 0.22, 0.02, MOS[i], x * 0.955, 0.27, (z - 0.25) * 0.955 + 0.25, 0, a - Math.PI / 2, 0);     // mosaic, facing in
      b.box(0.08, 0.1, 0.022, MOS[(i + 4) % n], x * 0.95, 0.3, (z - 0.25) * 0.95 + 0.25, 0, a - Math.PI / 2, 0);
    }
    b.cyl(0.52, 0.52, 0.02, 12, [STONE, STONE_L], 0, 0, 0.25, 0, 0, 0, 2);                // the viewing floor
    return b;
  });

  def('crossMonument', 'צלב המעבר', 'Pass cross', function (b) {
    b.taper(0.5, 0.5, 0.3, 0.3, 0.18, STONE, 0, 0, 0, 0, 0, 0, true);
    b.post(0.09, 0.8, 0.09, STONE_L, 0, 0.18, 0);
    b.box(0.46, 0.09, 0.09, STONE_L, 0, 0.74, 0);
    return b;
  });

  // a fuel station on the highway
  def('fuelStation', 'תחנת דלק', 'Fuel station', function (b) {
    b.box(1.0, 0.05, 0.5, [RED, SNOW], 0, 0.42, 0.1);
    b.post(0.05, 0.4, 0.05, STEEL_L, 0.4, 0, 0.1); b.post(0.05, 0.4, 0.05, STEEL_L, -0.4, 0, 0.1);
    b.post(0.08, 0.16, 0.05, WHITE, 0.15, 0, 0.1); b.post(0.08, 0.16, 0.05, WHITE, -0.15, 0, 0.1);
    b.post(0.5, 0.26, 0.24, WALL, 0, 0, -0.3);
    b.box(0.4, 0.12, 0.02, GLOW, 0, 0.14, -0.175);
    return b;
  }, [WALL]);
})();
