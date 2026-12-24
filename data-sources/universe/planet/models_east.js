/* models_east.js - the houses of prayer of the Caucasus, Turkey and the Levant (three.js r128; tools from
 * models_decor.js: window.SKI_KIT).
 *
 * Same rules as models_italy.js: +Y up, base on y = 0, centred in x/z, largest dimension 1, front = +Z.
 * Real sizes are in the comments: that is the scale (km) STEEPLE of tools/build_planet.py gives a place.
 */
(function () {
  'use strict';
  var K = window.SKI_KIT;
  if (!K) return;
  var def = K.def, PI = Math.PI;
  var SNOW = 0xf4f8fc, STONE = 0xcbb994, STONE_D = 0xa8966f, ROOF = 0x8d7f6a, TUFF = 0xc48a6c, TUFF_D = 0xa06c54, WHITE = 0xf2efe8, LEAD = 0x8a949c, GLASS = 0x2b3442, GOLD = 0xe0b040;

  // Georgia and Armenia: a cross of four short arms, over its middle a drum with slits and a steep cone (18 m)
  function crossDome(b, wall, dark, roof) {
    var i, c, s;
    b.post(13.6, 0.5, 13.6, dark, 0, 0, 0);
    b.post(5.4, 8, 12.6, wall, 0, 0, 0); b.post(12.6, 8, 5.4, wall, 0, 0, 0);
    b.prism([[-3, 0], [3, 0], [0, 2.1]], 13, [roof, SNOW], 0, 8, 0); b.prism([[-3, 0], [3, 0], [0, 2.1]], 13, [roof, SNOW], 0, 8, 0, 0, PI / 2, 0);
    for (i = 0; i < 4; i++) { c = Math.cos(i * PI / 2); s = Math.sin(i * PI / 2); b.post(3.6, 5.6, 3.6, wall, (c - s) * 4.4, 0, (c + s) * 4.4); b.taper(3.9, 3.9, 0.4, 0.4, 1.3, [roof, SNOW], (c - s) * 4.4, 5.6, (c + s) * 4.4); b.box(0.7, 2.4, 0.14, GLASS, s * 6.34, 4.6, c * 6.34, 0, i * PI / 2, 0); }
    b.cyl(2.5, 2.5, 5.2, 12, wall, 0, 8.6, 0); b.cyl(2.75, 2.75, 0.4, 12, dark, 0, 13.6, 0);
    for (i = 0; i < 8; i++) { c = (i + 0.5) * PI / 4; b.box(0.5, 2.8, 0.14, GLASS, Math.sin(c) * 2.48, 11.6, Math.cos(c) * 2.48, 0, c, 0); }
    b.cyl(2.85, 0.1, 4.2, 12, function (nx, ny, nz, x) { return x < 0 ? SNOW : roof; }, 0, 14, 0); b.box(0.12, 1.3, 0.12, GOLD, 0, 18.7, 0); b.box(0.8, 0.12, 0.12, GOLD, 0, 18.8, 0);
    return b;
  }
  def('churchGeorgian', 'כנסייה גאורגית', 'Georgian church', function (b) { return crossDome(b, STONE, STONE_D, ROOF); });
  def('churchArmenian', 'כנסייה ארמנית', 'Armenian church of tuff', function (b) { return crossDome(b, TUFF, TUFF_D, 0xb07a5e); });

  // a mosque of a Turkish town: a cube with a dome of lead, a porch of three small ones, one slender minaret (28 m)
  def('mosque', 'מסגד', 'Mosque', function (b) {
    var i;
    b.post(13, 7.4, 13, WHITE, 0, 0, 0); b.box(13.4, 0.4, 13.4, [0xd9d4c8, SNOW], 0, 7.5, 0); b.cyl(5.9, 5.9, 1.7, 8, WHITE, 0, 7.6, 0, 0, PI / 8, 0);
    b.lathe([[5.9, 9.3], [5.5, 11.3], [4.3, 13.2], [2.4, 14.5], [0, 15]], 16, function (nx, ny) { return ny > 0.72 ? SNOW : LEAD; }, 0, 0, 0); b.cyl(0.14, 0.05, 1.7, 5, GOLD, 0, 14.9, 0);
    for (i = -1; i <= 1; i++) { b.post(4.2, 4.4, 3.6, WHITE, i * 4.3, 0, 8.2); b.box(2.5, 3.1, 0.2, GLASS, i * 4.3, 1.7, 10.0); b.lathe([[1.9, 4.4], [1.6, 5.4], [0.8, 6.1], [0, 6.3]], 10, function (nx, ny) { return ny > 0.72 ? SNOW : LEAD; }, i * 4.3, 0, 8.2); }
    for (i = -1; i <= 1; i++) for (var s = -1; s <= 1; s += 2) b.box(0.14, 2.6, 1.2, GLASS, s * 6.52, 4, i * 3.8);
    b.post(2.8, 7, 2.8, WHITE, 8, 0, 5); b.cyl(1.05, 0.95, 12, 10, WHITE, 8, 7, 5); b.cyl(1.0, 1.6, 0.7, 10, WHITE, 8, 18.4, 5); b.cyl(1.65, 1.65, 0.8, 10, [0xd9d4c8, SNOW], 8, 19.1, 5); b.cyl(0.85, 0.8, 3.4, 10, WHITE, 8, 19.9, 5);
    b.cyl(1.1, 0.06, 4.6, 10, LEAD, 8, 23.3, 5); b.cyl(0.08, 0.04, 1.2, 4, GOLD, 8, 27.8, 5);
    return b;
  });

  // a small white church of the Russian side with one blue onion and a tent over its porch (20 m)
  def('churchRussian', 'כנסייה רוסית', 'Russian church', function (b) {
    var TIN = 0x3f7f78, BLUE = 0x2f5fa8, i;
    b.post(9, 6.6, 9, WHITE, 0, 0, -1.5); b.taper(9.6, 9.6, 3, 3, 2.6, [TIN, SNOW], 0, 6.6, -1.5); b.post(5.4, 4.4, 5, WHITE, 0, 0, 5.2); b.prism([[-3, 0], [3, 0], [0, 2]], 5.3, [TIN, SNOW], 0, 4.4, 5.2);
    b.cyl(1.5, 1.5, 3.4, 10, WHITE, 0, 8.8, -1.5); b.lathe([[1.3, 12.1], [2.1, 13.2], [2.2, 14.1], [1.6, 15.3], [0.6, 16.5], [0, 17.6]], 12, BLUE, 0, 0, -1.5); b.box(0.12, 2, 0.12, GOLD, 0, 18.4, -1.5); b.box(1, 0.12, 0.12, GOLD, 0, 18.6, -1.5);
    b.cyl(1.9, 0.1, 5.2, 8, [TIN, SNOW], 0, 6.2, 5.2); b.ball(0.45, GOLD, 0, 11.5, 5.2);
    for (i = -1; i <= 1; i++) for (var s = -1; s <= 1; s += 2) b.box(0.14, 2.4, 0.9, GLASS, s * 4.53, 3.6, -1.5 + i * 2.8);
    b.box(1.5, 2.6, 0.14, 0x5b3b26, 0, 1.3, 7.75);
    return b;
  });
})();
