/* models_lifts.js - what rides on the lifts of the ski planets, one model per kind of lift
 * (three.js r128, global THREE; the tools come from models_decor.js through window.SKI_KIT).
 *
 * Same rules as models_decor.js: +Y up, base on y = 0, centred in x/z, largest dimension 1, the
 * cable runs along Z and the thing travels towards +Z. What hangs is hung from its top centre.
 * The colour named in the last argument of def() is the one an instance may repaint: the body of a
 * cabin, the bubble of a chair - every lift of a real resort has its own.
 */
(function () {
  'use strict';
  var K = window.SKI_KIT;
  if (!K) return;
  var def = K.def;

  var STEEL = 0x596069, STEEL_L = 0x9aa3ad, STEEL_D = 0x3a4048, GLASS = 0x26384d, GLASS_L = 0x5f86a8;
  var SEAT = 0x2b2f36, SKIN = 0xf2c9a0, WHITE = 0xffffff, CONCRETE = 0xb9bdc1, CONCRETE_D = 0x9a9fa5;
  var SNOW = 0xf4f8fc, SNOW_SH = 0xdbe6f0, WOOD = 0x8f5c32, WOOD_D = 0x6b4323, YELLOW = 0xffc93c, DARK = 0x23272e;
  var JACKETS = [0xd9382c, 0x2d6cc0, 0xffc93c, 0x3cb86a, 0xf08a2c, 0x8a4fc9, 0x2ec8d8, 0xe0e4ea];
  // the repaintable colours (their own value is what a lift without a known colour gets)
  var BUBBLE = 0x4f7fb5, BODY = 0xd9382c, BODY_BIG = 0xc8ccd2;

  // ---------------------------------------------------------------- chairs
  // n seats in a row across the cable; with a bubble the riders sit under a tinted hood
  function chair(n, bubble) {
    return function (b) {
      var w = 0.21 * n + 0.08, i;
      b.box(w, 0.05, 0.36, SEAT, 0, 0.30, 0);                         // seat
      b.box(w, 0.4, 0.05, SEAT, 0, 0.5, -0.19, -0.16);                // back rest
      b.box(w, 0.03, 0.03, STEEL_L, 0, 0.1, 0.26);                    // foot rest
      b.box(0.03, 0.22, 0.03, STEEL_L, w * 0.3, 0.2, 0.24, 0.35);
      b.box(0.03, 0.22, 0.03, STEEL_L, -w * 0.3, 0.2, 0.24, 0.35);
      for (i = 0; i < n; i++) {                                       // riders (not on every seat)
        if ((i * 7 + n) % 5 === 3) continue;
        var x = (i - (n - 1) / 2) * 0.21;
        b.box(0.15, 0.3, 0.16, JACKETS[(i * 3 + n) % JACKETS.length], x, 0.48, -0.04);
        b.box(0.11, 0.11, 0.12, SKIN, x, 0.69, -0.03);
        b.box(0.125, 0.06, 0.13, JACKETS[(i * 5 + 1) % JACKETS.length], x, 0.76, -0.03);
        b.box(0.11, 0.07, 0.3, 0x25324c, x, 0.33, 0.14);              // legs
        b.box(0.05, 0.02, 0.46, 0x2d6cc0, x, 0.07, 0.3, -0.5);        // skis
      }
      if (bubble) {
        // the hood: a shell from behind the heads, over them and down to the knees
        // (profile in z/y, pushed out across the whole chair)
        var prof = [[0.28, 0.52], [0.25, 0.86], [0.06, 1.0], [-0.14, 0.96], [-0.3, 0.42]];
        b.prism(prof, w + 0.07, BUBBLE, 0, 0, 0, 0, Math.PI / 2, 0);
        b.box(w + 0.09, 0.035, 0.05, STEEL_L, 0, 0.43, 0.3);
      } else {
        b.box(w + 0.04, 0.03, 0.03, STEEL_L, 0, 0.56, 0.22);          // safety bar
        b.box(0.03, 0.03, 0.42, STEEL_L, w / 2, 0.74, 0.02, 0.9);
        b.box(0.03, 0.03, 0.42, STEEL_L, -w / 2, 0.74, 0.02, 0.9);
      }
      b.box(0.055, 0.62, 0.055, STEEL, 0, 1.19, -0.2);                // hanger
      b.box(0.055, 0.055, 0.26, STEEL, 0, 1.5, -0.08);
      b.box(0.1, 0.09, 0.34, STEEL_D, 0, 1.56, 0.02);                 // grip
      return b;
    };
  }
  def('chair2', 'כיסא זוגי', '2-seat chair', chair(2, false));
  def('chair4', 'כיסא לארבעה', '4-seat chair', chair(4, false));
  def('chair6', 'כיסא לשישה', '6-seat chair', chair(6, false));
  def('chair8', 'כיסא לשמונה', '8-seat chair', chair(8, false));
  def('chair4b', 'כיסא לארבעה עם בועה', '4-seat bubble chair', chair(4, true), [BUBBLE]);
  def('chair6b', 'כיסא לשישה עם בועה', '6-seat bubble chair', chair(6, true), [BUBBLE]);
  def('chair8b', 'כיסא לשמונה עם בועה', '8-seat bubble chair', chair(8, true), [BUBBLE]);

  // ---------------------------------------------------------------- gondolas
  // the small cabin of a monocable gondola (8 or 10 seats): a rounded box, glass all round,
  // skis in the racks on the doors
  def('gondolaCabin', 'קרונית גונדולה', 'Gondola cabin', function (b) {
    b.taper(0.42, 0.52, 0.52, 0.62, 0.16, BODY, 0, 0, 0, 0, 0, 0, true);     // floor pan
    b.box(0.53, 0.035, 0.63, WHITE, 0, 0.165, 0);
    b.box(0.5, 0.26, 0.6, GLASS, 0, 0.31, 0);                                // windows
    for (var s = -1; s <= 1; s += 2) {
      b.box(0.03, 0.26, 0.03, BODY, s * 0.25, 0.31, 0.3);                    // corner posts
      b.box(0.03, 0.26, 0.03, BODY, s * 0.25, 0.31, -0.3);
      b.box(0.025, 0.3, 0.02, 0x2d6cc0, s * 0.275, 0.26, 0.08);              // skis in the rack
      b.box(0.025, 0.3, 0.02, 0xffc93c, s * 0.275, 0.26, 0.0);
      b.box(0.025, 0.3, 0.02, 0xd9382c, s * 0.275, 0.26, -0.08);
    }
    b.taper(0.53, 0.63, 0.34, 0.42, 0.11, BODY, 0, 0.44, 0);                 // roof
    b.post(0.055, 0.34, 0.055, STEEL, 0, 0.55, 0);                           // hanger
    b.box(0.3, 0.04, 0.05, STEEL, 0, 0.6, 0);                                // its spring bar
    b.box(0.09, 0.08, 0.34, STEEL_D, 0, 0.92, 0);                            // grip
    return b;
  }, [BODY]);

  // a big cabin on two or three cables (3S, Funitel: 24 to 30 people): long, tall windows, a
  // carriage of many small wheels on top
  def('cabinBig', 'קרון רכבל גדול', 'Tricable gondola cabin', function (b) {
    b.taper(0.5, 0.78, 0.58, 0.9, 0.12, BODY_BIG, 0, 0, 0, 0, 0, 0, true);
    b.box(0.6, 0.05, 0.92, STEEL_D, 0, 0.13, 0);
    b.box(0.57, 0.3, 0.89, GLASS, 0, 0.3, 0);
    for (var z = -1; z <= 1; z++) b.box(0.585, 0.3, 0.035, BODY_BIG, 0, 0.3, z * 0.3);     // door frames
    b.taper(0.6, 0.92, 0.42, 0.7, 0.1, BODY_BIG, 0, 0.45, 0);
    b.post(0.07, 0.26, 0.12, STEEL, 0, 0.55, 0);                             // hanger
    b.box(0.5, 0.05, 0.08, STEEL, 0, 0.8, 0);                                // cross head
    for (var s = -1; s <= 1; s += 2) {
      b.box(0.05, 0.06, 0.72, STEEL_D, s * 0.24, 0.84, 0);                   // one carriage on each track rope
      for (var k = -2; k <= 2; k++) b.wheel(0.04, 0.03, 6, DARK, YELLOW, s * 0.265, 0.9, k * 0.15);
    }
    return b;
  }, [BODY_BIG]);

  // the cabin of an aerial tramway: one big room for a hundred people under a long arm
  function tram(decks) {
    return function (b) {
      var y = 0, d;
      for (d = 0; d < decks; d++) {
        b.taper(0.5, 0.8, 0.56, 0.9, 0.08, BODY_BIG, 0, y, 0, 0, 0, 0, true);
        b.box(0.57, 0.1, 0.91, BODY_BIG, 0, y + 0.13, 0);
        b.box(0.55, 0.2, 0.89, GLASS, 0, y + 0.28, 0);
        b.box(0.57, 0.035, 0.91, BODY_BIG, 0, y + 0.395, 0);
        b.box(0.575, 0.2, 0.04, BODY_BIG, 0, y + 0.28, 0.22);
        b.box(0.575, 0.2, 0.04, BODY_BIG, 0, y + 0.28, -0.22);
        y += 0.41;
      }
      b.taper(0.57, 0.91, 0.4, 0.66, 0.07, BODY_BIG, 0, y, 0);
      // the arm: an A-frame up to the carriage
      b.box(0.05, 0.5, 0.05, STEEL_D, 0, y + 0.3, 0.14, 0.5);
      b.box(0.05, 0.5, 0.05, STEEL_D, 0, y + 0.3, -0.14, -0.5);
      b.box(0.1, 0.07, 0.95, STEEL_D, 0, y + 0.55, 0);                       // carriage
      for (var k = -4; k <= 4; k++) if (k) b.wheel(0.04, 0.035, 6, DARK, YELLOW, 0.06, y + 0.61, k * 0.105, true);
      return b;
    };
  }
  def('tramCabin', 'קרון רכבל תלוי', 'Aerial tramway cabin', tram(1), [BODY_BIG]);
  def('tramDouble', 'קרון רכבל דו-קומתי', 'Double-deck tramway cabin', tram(2), [BODY_BIG]);

  // ---------------------------------------------------------------- drag lifts
  // the hanger of a T-bar: a spring box on the cable, a rope down to the bar behind the skier.
  // One unit high: the app makes it as tall as the cable is above the snow.
  def('tbarHanger', 'מוט גרירה', 'T-bar hanger', function (b) {
    b.box(0.05, 0.035, 0.09, STEEL_D, 0, 0.982, 0);
    b.box(0.03, 0.18, 0.03, YELLOW, 0, 0.9, -0.01, 0.12);                    // the spring box
    b.box(0.012, 0.7, 0.012, STEEL_L, 0, 0.5, -0.1, 0.22);                   // rope
    b.box(0.012, 0.14, 0.012, WOOD, 0, 0.12, -0.19, 0.3);
    b.box(0.2, 0.018, 0.018, WOOD, 0, 0.05, -0.21);                          // the T
    return b;
  });

  // someone flying down a zip line, face first under the trolley
  def('zipRider', 'גולש אומגה', 'Zip line rider', function (b) {
    b.box(0.1, 0.06, 0.24, STEEL_D, 0, 0.97, 0);
    b.wheel(0.04, 0.03, 6, DARK, YELLOW, 0.03, 0.96, 0.08, true);
    b.wheel(0.04, 0.03, 6, DARK, YELLOW, 0.03, 0.96, -0.08, true);
    b.box(0.012, 0.42, 0.012, STEEL_L, 0, 0.74, 0.1, 0.12);
    b.box(0.012, 0.42, 0.012, STEEL_L, 0, 0.74, -0.14, -0.12);
    b.box(0.26, 0.14, 0.62, 0xd9382c, 0, 0.5, -0.02);                        // the rider lies in a harness
    b.box(0.15, 0.14, 0.15, SKIN, 0, 0.5, 0.38);
    b.box(0.17, 0.1, 0.16, YELLOW, 0, 0.56, 0.38);
    b.box(0.22, 0.1, 0.4, 0x25324c, 0, 0.48, -0.5);
    return b;
  });

  // ---------------------------------------------------------------- towers and stations
  // the lattice tower of a tramway or a 3S: four legs leaning together, a saddle on top
  def('tramPylon', 'מגדל רכבל', 'Tramway tower', function (b) {
    var i, s, t;
    for (s = -1; s <= 1; s += 2) for (t = -1; t <= 1; t += 2) {
      b.cyl(0.03, 0.02, 0.92, 4, STEEL_L, s * 0.2, 0, t * 0.2, t * -0.16, 0, s * 0.16, 0);
    }
    for (i = 1; i <= 4; i++) {
      var y = i * 0.18, r = 0.2 - 0.145 * (y / 0.9);
      b.box(2 * r + 0.03, 0.02, 0.02, STEEL, 0, y, r); b.box(2 * r + 0.03, 0.02, 0.02, STEEL, 0, y, -r);
      b.box(0.02, 0.02, 2 * r + 0.03, STEEL, r, y, 0); b.box(0.02, 0.02, 2 * r + 0.03, STEEL, -r, y, 0);
    }
    b.box(0.2, 0.06, 0.2, STEEL, 0, 0.9, 0);
    b.box(0.62, 0.05, 0.1, STEEL, 0, 0.95, 0);                               // saddle beam
    for (s = -1; s <= 1; s += 2) b.box(0.05, 0.05, 0.44, STEEL_D, s * 0.28, 0.985, 0);
    return b;
  }, [STEEL, STEEL_L]);

  def('dragPylon', 'עמוד מעלית גרר', 'Drag lift pylon', function (b) {
    b.cyl(0.035, 0.025, 0.93, 5, STEEL_L, 0, 0, 0, 0, 0, 0, 0);
    b.box(0.5, 0.04, 0.05, STEEL_L, 0, 0.95, 0);
    for (var s = -1; s <= 1; s += 2) b.wheel(0.05, 0.03, 6, DARK, YELLOW, s * 0.24, 0.975, 0, true);
    return b;
  });

  def('dragStation', 'תחנת מעלית גרר', 'Drag lift station', function (b) {
    b.post(0.36, 0.3, 0.36, WOOD, -0.3, 0, -0.1);                            // the hut of the liftie
    b.box(0.44, 0.05, 0.44, [SNOW_SH, SNOW], -0.3, 0.33, -0.1);
    b.box(0.2, 0.12, 0.02, GLASS_L, -0.3, 0.2, 0.085);
    b.cyl(0.05, 0.04, 0.62, 5, STEEL_L, 0.12, 0, 0, 0, 0, 0, 0);             // the return wheel on its post
    b.cyl(0.3, 0.3, 0.04, 8, YELLOW, 0.12, 0.62, 0, 0, 0, 0, 3);
    b.box(0.06, 0.05, 0.5, STEEL, 0.12, 0.6, -0.25);
    return b;
  });

  // the valley or summit station of a gondola: a hall the cabins drive into, glass at the front
  def('stationGondola', 'תחנת גונדולה', 'Gondola station', function (b) {
    b.box(0.74, 0.05, 1.0, [CONCRETE_D, CONCRETE], 0, 0.025, 0);
    b.post(0.7, 0.2, 0.62, CONCRETE, 0, 0.05, -0.17);                        // the machine floor
    b.box(0.7, 0.2, 0.03, GLASS, 0, 0.35, -0.47);
    for (var s = -1; s <= 1; s += 2) {
      b.box(0.03, 0.22, 0.9, GLASS, s * 0.335, 0.35, 0);
      b.post(0.05, 0.42, 0.05, STEEL_L, s * 0.33, 0.05, 0.45);
    }
    var roof = [[-0.4, 0.45], [0.4, 0.45], [0.4, 0.5], [0.28, 0.6], [0.1, 0.65], [-0.1, 0.65], [-0.28, 0.6], [-0.4, 0.5]];
    b.prism(roof, 1.04, function (nx, ny, nz) { return Math.abs(nz) > 0.9 ? STEEL_D : (ny > 0.5 ? SNOW : STEEL_L); }, 0, 0, 0);
    b.box(0.3, 0.1, 0.02, 0xd9382c, 0, 0.55, 0.525);                         // the name board
    b.cyl(0.2, 0.2, 0.04, 8, YELLOW, 0, 0.3, 0.2, 0, 0, 0, 3);               // bull wheel
    return b;
  });

  // the station of an aerial tramway: a tall block of concrete with the mouth the cabin docks in
  def('stationTram', 'תחנת רכבל תלוי', 'Tramway station', function (b) {
    b.post(0.8, 0.5, 0.7, CONCRETE, 0, 0, -0.15);
    b.box(0.5, 0.34, 0.3, DARK, 0, 0.3, 0.22);                               // the dock
    b.post(0.14, 0.5, 0.34, CONCRETE_D, 0.33, 0, 0.3);
    b.post(0.14, 0.5, 0.34, CONCRETE_D, -0.33, 0, 0.3);
    b.box(0.86, 0.07, 1.0, [STEEL_D, SNOW], 0, 0.54, 0, 0.12);               // a roof that leans out over the dock
    b.box(0.6, 0.12, 0.02, GLASS_L, 0, 0.3, -0.505);
    b.box(0.82, 0.12, 0.3, GLASS_L, 0, 0.36, -0.2);
    return b;
  });
})();
