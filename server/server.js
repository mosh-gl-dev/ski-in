'use strict';
/*
 * SkiIn sync server - single file, zero npm dependencies.
 * Requires Node.js >= 22.13 (built-in node:sqlite). Run:  node server.js
 *
 * Endpoints (all except /health need the shared key: header "X-Api-Key" or query "?key="):
 *   POST /batch                gzip (or plain) CSV in the app's export line format (H/D/P/E/M records)
 *   GET  /latest               JSON array: latest position + nickname + avatar of every device
 *   GET  /points?sinceId=&limit=&exclude=<deviceId>   CSV 'P' lines, headers X-Next-Id / X-More
 *   GET  /edits?sinceId=&limit=                       CSV 'M' lines (map edit suggestions), same headers
 *   GET  /export               everything as one .csv.gz (importable by the app)
 *   GET  /config               Firebase client config for the app { projectId, applicationId, apiKey, senderId }
 *   POST /token                JSON { deviceId, token } - FCM registration token of a device
 *   POST /wake                 JSON { deviceId } (or {} = all devices) - send the wake push now
 *   GET  /health               "ok"
 *   GET  /                     HTML status page
 *
 * Configuration: environment variables, or the same names in config.json next to this file.
 *   PORT=8080  HOST=0.0.0.0  DATA_DIR=./data  API_KEY=<shared secret>
 *   FCM_SERVICE_ACCOUNT=<path>      default: DATA_DIR/service-account.json (enables the wake push)
 *   FCM_PROJECT_ID / FCM_APP_ID / FCM_API_KEY / FCM_SENDER_ID   or DATA_DIR/google-services.json
 *   WAKE_STALE_MIN=25   TZ_OFFSET_MIN=<minutes east of UTC at the resort; default: server local zone>
 */

const http = require('node:http');
const zlib = require('node:zlib');
const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');

// node:sqlite still prints an ExperimentalWarning on some Node versions; keep the log clean.
const origEmitWarning = process.emitWarning;
process.emitWarning = function (warning, ...args) {
  const text = typeof warning === 'string' ? warning : (warning && warning.message) || '';
  if (/SQLite/i.test(text)) return;
  return origEmitWarning.call(process, warning, ...args);
};
let DatabaseSync;
try {
  ({ DatabaseSync } = require('node:sqlite'));
} catch (e) {
  console.error('This server needs Node.js >= 22.13 (built-in node:sqlite). Found ' + process.version);
  process.exit(1);
}

// ------------------------------------------------------------------ config

function loadFileConfig() {
  try {
    return JSON.parse(fs.readFileSync(path.join(__dirname, 'config.json'), 'utf8'));
  } catch (_) {
    return {};
  }
}
const fileCfg = loadFileConfig();
function cfg(name, def) {
  const v = process.env[name] !== undefined ? process.env[name] : fileCfg[name];
  return v === undefined || v === null || v === '' ? def : String(v);
}

const PORT = parseInt(cfg('PORT', '8080'), 10);
const HOST = cfg('HOST', '0.0.0.0');
const DATA_DIR = path.resolve(__dirname, cfg('DATA_DIR', 'data'));
const API_KEY = cfg('API_KEY', '');
const MAX_BODY = parseInt(cfg('MAX_BODY_MB', '64'), 10) * 1024 * 1024;
const MAX_INFLATED = parseInt(cfg('MAX_INFLATED_MB', '400'), 10) * 1024 * 1024;
const WAKE_STALE_MS = parseFloat(cfg('WAKE_STALE_MIN', '25')) * 60000;
const WAKE_FAST_REPEATS = 6; // first pushes every WAKE_STALE_MS, afterwards every 30 min
const WAKE_SLOW_MS = 30 * 60000;
const TZ_OFFSET_MIN = cfg('TZ_OFFSET_MIN', null) === null ? null : parseInt(cfg('TZ_OFFSET_MIN', '0'), 10);
const FORMAT_VERSION = 1;
const FCM_ENDPOINT = cfg('FCM_ENDPOINT', 'https://fcm.googleapis.com'); // overridable for local tests

fs.mkdirSync(DATA_DIR, { recursive: true });

// ------------------------------------------------------------------ database

const db = new DatabaseSync(path.join(DATA_DIR, 'skiin-server.db'));
db.exec(`
  PRAGMA journal_mode = WAL;
  PRAGMA synchronous = NORMAL;
  CREATE TABLE IF NOT EXISTS points (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    deviceId TEXT NOT NULL, timeMs INTEGER NOT NULL, elapsedRealtimeNs TEXT NOT NULL DEFAULT '0',
    lat REAL NOT NULL, lon REAL NOT NULL, alt REAL, mslAlt REAL, hAcc REAL, vAcc REAL,
    speed REAL, speedAcc REAL, bearing REAL, provider TEXT NOT NULL DEFAULT '',
    pressureHpa REAL, battery INTEGER, isMock INTEGER NOT NULL DEFAULT 0,
    UNIQUE (deviceId, timeMs)
  );
  CREATE TABLE IF NOT EXISTS events (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    deviceId TEXT NOT NULL, timeMs INTEGER NOT NULL, type TEXT NOT NULL, detail TEXT NOT NULL DEFAULT '',
    UNIQUE (deviceId, timeMs, type)
  );
  CREATE TABLE IF NOT EXISTS map_edits (
    seq INTEGER PRIMARY KEY AUTOINCREMENT,
    editId TEXT NOT NULL UNIQUE, deviceId TEXT NOT NULL, timeMs INTEGER NOT NULL, kind TEXT NOT NULL,
    lat REAL NOT NULL, lon REAL NOT NULL, radiusM REAL, heightDeltaM REAL,
    geometry TEXT NOT NULL DEFAULT '', note TEXT NOT NULL DEFAULT '', deleted INTEGER NOT NULL DEFAULT 0
  );
  CREATE TABLE IF NOT EXISTS devices (
    deviceId TEXT PRIMARY KEY,
    nickname TEXT NOT NULL DEFAULT '', avatarJson TEXT NOT NULL DEFAULT '', updatedMs INTEGER NOT NULL DEFAULT 0,
    fcmToken TEXT NOT NULL DEFAULT '', tokenMs INTEGER NOT NULL DEFAULT 0,
    lastSeenMs INTEGER NOT NULL DEFAULT 0, lastWakeMs INTEGER NOT NULL DEFAULT 0, wakeCount INTEGER NOT NULL DEFAULT 0,
    lastWakeResult TEXT NOT NULL DEFAULT '',
    lastTimeMs INTEGER NOT NULL DEFAULT 0, lat REAL, lon REAL, alt REAL, bearing REAL, hAcc REAL, speed REAL,
    battery INTEGER, pointCount INTEGER NOT NULL DEFAULT 0
  );
`);

// Random id of THIS database. The app resets its upload cursors when it changes (database recreated
// behind the same address), so earlier days are uploaded again instead of silently missing.
db.exec('CREATE TABLE IF NOT EXISTS meta (k TEXT PRIMARY KEY, v TEXT NOT NULL)');
let INSTANCE_ID = (db.prepare('SELECT v FROM meta WHERE k = ?').get('instance') || {}).v;
if (!INSTANCE_ID) {
  INSTANCE_ID = crypto.randomBytes(12).toString('hex');
  db.prepare('INSERT OR REPLACE INTO meta (k, v) VALUES (?, ?)').run('instance', INSTANCE_ID);
}

const q = {
  insPoint: db.prepare(`INSERT OR IGNORE INTO points
    (deviceId,timeMs,elapsedRealtimeNs,lat,lon,alt,mslAlt,hAcc,vAcc,speed,speedAcc,bearing,provider,pressureHpa,battery,isMock)
    VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)`),
  insEvent: db.prepare('INSERT OR IGNORE INTO events (deviceId,timeMs,type,detail) VALUES (?,?,?,?)'),
  getEdit: db.prepare('SELECT timeMs FROM map_edits WHERE editId = ?'),
  delEdit: db.prepare('DELETE FROM map_edits WHERE editId = ?'),
  insEdit: db.prepare(`INSERT INTO map_edits
    (editId,deviceId,timeMs,kind,lat,lon,radiusM,heightDeltaM,geometry,note,deleted) VALUES (?,?,?,?,?,?,?,?,?,?,?)`),
  ensureDevice: db.prepare('INSERT OR IGNORE INTO devices (deviceId) VALUES (?)'),
  getDevice: db.prepare('SELECT * FROM devices WHERE deviceId = ?'),
  allDevices: db.prepare('SELECT * FROM devices ORDER BY nickname, deviceId'),
  setIdentity: db.prepare('UPDATE devices SET nickname = ?, avatarJson = ?, updatedMs = ? WHERE deviceId = ?'),
  setSeen: db.prepare('UPDATE devices SET lastSeenMs = ? WHERE deviceId = ?'),
  setToken: db.prepare('UPDATE devices SET fcmToken = ?, tokenMs = ? WHERE deviceId = ?'),
  setWake: db.prepare('UPDATE devices SET lastWakeMs = ?, wakeCount = wakeCount + 1, lastWakeResult = ? WHERE deviceId = ?'),
  addCount: db.prepare('UPDATE devices SET pointCount = pointCount + ? WHERE deviceId = ?'),
  setLatest: db.prepare(`UPDATE devices SET lastTimeMs = ?, lat = ?, lon = ?, alt = ?, bearing = COALESCE(?, bearing),
    hAcc = ?, speed = ?, battery = COALESCE(?, battery), wakeCount = 0 WHERE deviceId = ? AND lastTimeMs < ?`),
  maxPointId: db.prepare('SELECT COALESCE(MAX(id), 0) AS m FROM points'),
  maxEditSeq: db.prepare('SELECT COALESCE(MAX(seq), 0) AS m FROM map_edits'),
  pointsAfter: db.prepare('SELECT * FROM points WHERE id > ? ORDER BY id ASC LIMIT ?'),
  pointsAfterEx: db.prepare('SELECT * FROM points WHERE id > ? AND deviceId <> ? ORDER BY id ASC LIMIT ?'),
  eventsAfter: db.prepare('SELECT * FROM events WHERE id > ? ORDER BY id ASC LIMIT ?'),
  editsAfter: db.prepare('SELECT * FROM map_edits WHERE seq > ? ORDER BY seq ASC LIMIT ?'),
  counts: db.prepare(`SELECT (SELECT COUNT(*) FROM points) AS points, (SELECT COUNT(*) FROM events) AS events,
    (SELECT COUNT(*) FROM map_edits WHERE deleted = 0) AS edits`),
};

// ------------------------------------------------------------------ CSV (same format as app data.CsvFormat)

/** Splits one CSV line into fields, honouring RFC-4180 quotes (port of CsvFormat.split). */
function splitCsv(line) {
  const out = [];
  const n = line.length;
  let i = 0;
  for (;;) {
    if (i < n && line.charCodeAt(i) === 34) {
      let s = '';
      i++;
      while (i < n) {
        const c = line[i];
        if (c === '"') {
          if (i + 1 < n && line[i + 1] === '"') { s += '"'; i += 2; } else { i++; break; }
        } else { s += c; i++; }
      }
      while (i < n && line[i] !== ',') { s += line[i]; i++; }
      out.push(s);
    } else {
      const start = i;
      while (i < n && line[i] !== ',') i++;
      out.push(line.substring(start, i));
    }
    if (i >= n) break;
    i++;
    if (i === n) { out.push(''); break; }
  }
  return out;
}

function csvText(s) {
  if (s === null || s === undefined || s === '') return '';
  s = String(s);
  if (!/[",\r\n]/.test(s)) return s;
  return '"' + s.replace(/"/g, '""').replace(/[\r\n]/g, ' ') + '"';
}
function csvNum(v, decimals) {
  if (v === null || v === undefined || !Number.isFinite(v)) return '';
  return String(Number(v.toFixed(decimals === undefined ? 3 : decimals)));
}
function csvCoord(v) { return v.toFixed(7); }

function numOrNull(s) {
  if (s === undefined || s === '') return null;
  const v = Number(s);
  return Number.isFinite(v) ? v : null;
}
function intOrNull(s) {
  if (s === undefined || s === '' || !/^-?\d+$/.test(s)) return null;
  const v = Number(s);
  return Number.isSafeInteger(v) ? v : null;
}
function str(f, i) { return i < f.length ? f[i] : ''; }
function bool01(s) { return s === '1' || (typeof s === 'string' && s.toLowerCase() === 'true') ? 1 : 0; }
function validCoord(lat, lon) {
  return lat !== null && lon !== null && lat >= -90 && lat <= 90 && lon >= -180 && lon <= 180;
}

function pointLine(r) {
  return 'P,' + csvText(r.deviceId) + ',' + r.timeMs + ',' + (r.elapsedRealtimeNs || '0') + ',' +
    csvCoord(r.lat) + ',' + csvCoord(r.lon) + ',' + csvNum(r.alt) + ',' + csvNum(r.mslAlt) + ',' + csvNum(r.hAcc) + ',' +
    csvNum(r.vAcc) + ',' + csvNum(r.speed) + ',' + csvNum(r.speedAcc) + ',' + csvNum(r.bearing) + ',' +
    csvText(r.provider) + ',' + csvNum(r.pressureHpa) + ',' + (r.battery === null ? '' : r.battery) + ',' + (r.isMock ? '1' : '0');
}
function eventLine(r) {
  return 'E,' + csvText(r.deviceId) + ',' + r.timeMs + ',' + csvText(r.type) + ',' + csvText(r.detail);
}
function editLine(r) {
  return 'M,' + csvText(r.editId) + ',' + csvText(r.deviceId) + ',' + r.timeMs + ',' + csvText(r.kind) + ',' +
    csvCoord(r.lat) + ',' + csvCoord(r.lon) + ',' + csvNum(r.radiusM) + ',' + csvNum(r.heightDeltaM) + ',' +
    csvText(r.geometry) + ',' + csvText(r.note) + ',' + (r.deleted ? '1' : '0');
}
function deviceLine(r) {
  return 'D,' + csvText(r.deviceId) + ',' + csvText(r.nickname) + ',' + csvText(r.avatarJson) + ',' + r.updatedMs;
}

// ------------------------------------------------------------------ ingest

/**
 * Stores one decoded batch (Buffer of UTF-8 CSV lines) in a single transaction. Fully synchronous, so no
 * other request can interleave with the open transaction.
 */
function ingest(buf, now) {
  const st = { points: 0, dupPoints: 0, events: 0, dupEvents: 0, edits: 0, devices: 0, bad: 0, lines: 0, uploader: '' };
  const latest = new Map(); // deviceId -> newest point of this batch
  const inserted = new Map(); // deviceId -> inserted count
  const known = new Set();
  const ensure = (id) => { if (!known.has(id)) { q.ensureDevice.run(id); known.add(id); } };
  const maxTime = now + 86400000; // ignore absurd future timestamps for "latest"

  db.exec('BEGIN IMMEDIATE');
  try {
    let pos = 0;
    const n = buf.length;
    if (n >= 3 && buf[0] === 0xef && buf[1] === 0xbb && buf[2] === 0xbf) pos = 3; // BOM
    while (pos < n) {
      let end = buf.indexOf(10, pos);
      if (end < 0) end = n;
      let lineEnd = end;
      while (lineEnd > pos && (buf[lineEnd - 1] === 13 || buf[lineEnd - 1] === 32)) lineEnd--;
      const first = lineEnd > pos ? buf[pos] : 0;
      if (first !== 0 && first !== 35 /* # */) {
        st.lines++;
        const f = splitCsv(buf.toString('utf8', pos, lineEnd));
        switch (f[0]) {
          case 'P': {
            const deviceId = str(f, 1);
            const timeMs = intOrNull(f[2]);
            const lat = numOrNull(f[4]);
            const lon = numOrNull(f[5]);
            if (!deviceId || deviceId.length > 100 || timeMs === null || timeMs <= 0 || !validCoord(lat, lon)) { st.bad++; break; }
            const p = {
              deviceId, timeMs, lat, lon,
              elapsed: /^\d{1,19}$/.test(str(f, 3)) ? f[3] : '0',
              alt: numOrNull(f[6]), mslAlt: numOrNull(f[7]), hAcc: numOrNull(f[8]), vAcc: numOrNull(f[9]),
              speed: numOrNull(f[10]), speedAcc: numOrNull(f[11]), bearing: numOrNull(f[12]),
              provider: str(f, 13).slice(0, 40), pressureHpa: numOrNull(f[14]), battery: intOrNull(f[15]),
              isMock: bool01(f[16]),
            };
            const r = q.insPoint.run(p.deviceId, p.timeMs, p.elapsed, p.lat, p.lon, p.alt, p.mslAlt, p.hAcc, p.vAcc,
              p.speed, p.speedAcc, p.bearing, p.provider, p.pressureHpa, p.battery, p.isMock);
            if (Number(r.changes) > 0) {
              st.points++;
              inserted.set(deviceId, (inserted.get(deviceId) || 0) + 1);
            } else {
              st.dupPoints++;
            }
            if (timeMs <= maxTime) {
              const best = latest.get(deviceId);
              if (!best || timeMs > best.timeMs) {
                // keep the heading of the previous fix when the newest one has none (standing still)
                if (p.bearing === null && best && best.bearing !== null) p.lastBearing = best.bearing;
                else p.lastBearing = p.bearing;
                latest.set(deviceId, p);
              }
            }
            break;
          }
          case 'E': {
            const deviceId = str(f, 1);
            const timeMs = intOrNull(f[2]);
            const type = str(f, 3);
            if (!deviceId || deviceId.length > 100 || timeMs === null || timeMs <= 0 || !type) { st.bad++; break; }
            const r = q.insEvent.run(deviceId, timeMs, type.slice(0, 60), str(f, 4).slice(0, 4000));
            if (Number(r.changes) > 0) st.events++; else st.dupEvents++;
            break;
          }
          case 'D': {
            const deviceId = str(f, 1);
            if (!deviceId || deviceId.length > 100) { st.bad++; break; }
            ensure(deviceId);
            const old = q.getDevice.get(deviceId);
            const updatedMs = intOrNull(f[4]) || 0;
            if (updatedMs >= old.updatedMs) {
              q.setIdentity.run(str(f, 2).slice(0, 100) || old.nickname, str(f, 3).slice(0, 4000) || old.avatarJson, updatedMs, deviceId);
            }
            st.devices++;
            break;
          }
          case 'H': {
            if (intOrNull(f[1]) === null) { st.bad++; break; }
            const deviceId = str(f, 2);
            if (deviceId && deviceId.length <= 100) {
              st.uploader = deviceId;
              ensure(deviceId);
              const old = q.getDevice.get(deviceId);
              if (!old.nickname && str(f, 3)) q.setIdentity.run(str(f, 3).slice(0, 100), old.avatarJson, old.updatedMs, deviceId);
            }
            break;
          }
          case 'M': {
            const editId = str(f, 1);
            const deviceId = str(f, 2);
            const timeMs = intOrNull(f[3]);
            const kind = str(f, 4);
            const lat = numOrNull(f[5]);
            const lon = numOrNull(f[6]);
            if (!editId || editId.length > 100 || !deviceId || !kind || timeMs === null || !validCoord(lat, lon)) { st.bad++; break; }
            // One row per suggestion (editId); a newer version from its author replaces it and gets a new seq
            // so every device pulls it again. Suggestions of different authors never overwrite each other.
            const old = q.getEdit.get(editId);
            if (!old || timeMs > old.timeMs) {
              if (old) q.delEdit.run(editId);
              q.insEdit.run(editId, deviceId, timeMs, kind.slice(0, 40), lat, lon, numOrNull(f[7]), numOrNull(f[8]),
                str(f, 9).slice(0, 200000), str(f, 10).slice(0, 4000), bool01(f[11]));
              st.edits++;
            }
            break;
          }
          default:
            // unknown record type: forward compatible -> skip; garbage -> bad line
            if (!/^[A-Za-z0-9]{1,4}$/.test(f[0])) st.bad++;
        }
      }
      pos = end + 1;
    }
    for (const [deviceId, count] of inserted) { ensure(deviceId); q.addCount.run(count, deviceId); }
    for (const [deviceId, p] of latest) {
      ensure(deviceId);
      q.setLatest.run(p.timeMs, p.lat, p.lon, p.mslAlt !== null ? p.mslAlt : p.alt, p.lastBearing, p.hAcc, p.speed, p.battery, deviceId, p.timeMs);
    }
    if (st.uploader) q.setSeen.run(now, st.uploader);
    db.exec('COMMIT');
  } catch (e) {
    try { db.exec('ROLLBACK'); } catch (_) { /* ignore */ }
    throw e;
  }
  return st;
}

// ------------------------------------------------------------------ Firebase (optional)

/** Firebase CLIENT config handed to the apps through GET /config. */
function clientConfig() {
  const c = {
    projectId: cfg('FCM_PROJECT_ID', ''),
    applicationId: cfg('FCM_APP_ID', ''),
    apiKey: cfg('FCM_API_KEY', ''),
    senderId: cfg('FCM_SENDER_ID', ''),
  };
  if (c.projectId && c.applicationId && c.apiKey) return c;
  try {
    const gs = JSON.parse(fs.readFileSync(path.join(DATA_DIR, 'google-services.json'), 'utf8'));
    const clients = Array.isArray(gs.client) ? gs.client : [];
    const pkg = cfg('ANDROID_PACKAGE', 'app.skiin');
    const cl = clients.find((x) => x && x.client_info && x.client_info.android_client_info &&
      x.client_info.android_client_info.package_name === pkg) || clients[0];
    if (cl) {
      c.projectId = c.projectId || (gs.project_info && gs.project_info.project_id) || '';
      c.senderId = c.senderId || (gs.project_info && gs.project_info.project_number) || '';
      c.applicationId = c.applicationId || (cl.client_info && cl.client_info.mobilesdk_app_id) || '';
      c.apiKey = c.apiKey || (cl.api_key && cl.api_key[0] && cl.api_key[0].current_key) || '';
    }
  } catch (_) { /* no file: push simply stays off */ }
  return c;
}

let saCache = { file: '', mtimeMs: 0, sa: null };
/** Service-account JSON (server side credential for sending pushes); re-read when the file changes. */
function serviceAccount() {
  const file = path.resolve(__dirname, cfg('FCM_SERVICE_ACCOUNT', path.join(DATA_DIR, 'service-account.json')));
  try {
    const st = fs.statSync(file);
    if (saCache.file === file && saCache.mtimeMs === st.mtimeMs) return saCache.sa;
    const sa = JSON.parse(fs.readFileSync(file, 'utf8'));
    if (!sa.client_email || !sa.private_key || !sa.project_id) throw new Error('not a service-account file');
    saCache = { file, mtimeMs: st.mtimeMs, sa };
    console.log(`[fcm] service account loaded: ${sa.client_email}`);
    return sa;
  } catch (e) {
    if (e.code !== 'ENOENT') console.error('[fcm] service account unusable: ' + e.message);
    saCache = { file: '', mtimeMs: 0, sa: null };
    return null;
  }
}

let accessToken = { value: '', expMs: 0, email: '' };
const b64url = (x) => Buffer.from(x).toString('base64url');

/** OAuth2 access token for the FCM HTTP v1 API (signed JWT grant; no SDK needed). */
async function fcmAccessToken(sa) {
  const now = Date.now();
  if (accessToken.value && accessToken.email === sa.client_email && accessToken.expMs - 60000 > now) return accessToken.value;
  const tokenUri = sa.token_uri || 'https://oauth2.googleapis.com/token';
  const iat = Math.floor(now / 1000);
  const unsigned = b64url(JSON.stringify({ alg: 'RS256', typ: 'JWT' })) + '.' + b64url(JSON.stringify({
    iss: sa.client_email, scope: 'https://www.googleapis.com/auth/firebase.messaging', aud: tokenUri, iat, exp: iat + 3600,
  }));
  const signature = crypto.createSign('RSA-SHA256').update(unsigned).sign(sa.private_key).toString('base64url');
  const res = await fetch(tokenUri, {
    method: 'POST',
    headers: { 'content-type': 'application/x-www-form-urlencoded' },
    body: 'grant_type=' + encodeURIComponent('urn:ietf:params:oauth:grant-type:jwt-bearer') + '&assertion=' + unsigned + '.' + signature,
    signal: AbortSignal.timeout(15000),
  });
  const json = await res.json().catch(() => ({}));
  if (!res.ok || !json.access_token) throw new Error('oauth ' + res.status + ' ' + JSON.stringify(json).slice(0, 200));
  accessToken = { value: json.access_token, expMs: now + (json.expires_in || 3600) * 1000, email: sa.client_email };
  return accessToken.value;
}

/** Sends the high-priority data message {"cmd":"wake"} to one device. Returns a short result text. */
async function sendWake(device, now) {
  const sa = serviceAccount();
  if (!sa) return 'no-service-account';
  if (!device.fcmToken) return 'no-token';
  let result;
  try {
    const token = await fcmAccessToken(sa);
    const res = await fetch(`${FCM_ENDPOINT}/v1/projects/${encodeURIComponent(sa.project_id)}/messages:send`, {
      method: 'POST',
      headers: { authorization: 'Bearer ' + token, 'content-type': 'application/json' },
      body: JSON.stringify({
        message: { token: device.fcmToken, data: { cmd: 'wake', t: String(now) }, android: { priority: 'HIGH', ttl: '180s' } },
      }),
      signal: AbortSignal.timeout(15000),
    });
    if (res.ok) {
      result = 'sent';
    } else {
      const body = await res.text().catch(() => '');
      result = 'error ' + res.status + ' ' + body.replace(/\s+/g, ' ').slice(0, 160);
      if (res.status === 404 || /UNREGISTERED/.test(body)) {
        q.setToken.run('', now, device.deviceId); // token is dead; the app uploads a fresh one on its next sync
        result = 'token-unregistered';
      }
    }
  } catch (e) {
    result = 'error ' + (e && e.message ? e.message : String(e)).slice(0, 160);
  }
  try { q.setWake.run(now, result, device.deviceId); } catch (_) { /* ignore */ }
  console.log(`[wake] ${device.nickname || device.deviceId.slice(0, 8)}: ${result}`);
  return result;
}

function localDay(ms) {
  const off = TZ_OFFSET_MIN === null ? -new Date(ms).getTimezoneOffset() : TZ_OFFSET_MIN;
  return Math.floor((ms + off * 60000) / 86400000);
}

/** Every minute: push devices whose last fix is stale although they were active earlier today. */
async function wakeCheck() {
  if (!serviceAccount()) return;
  const now = Date.now();
  for (const d of q.allDevices.all()) {
    if (!d.fcmToken || !d.lastTimeMs) continue;
    const age = now - d.lastTimeMs;
    if (age < WAKE_STALE_MS || localDay(d.lastTimeMs) !== localDay(now)) continue;
    const every = d.wakeCount < WAKE_FAST_REPEATS ? WAKE_STALE_MS : WAKE_SLOW_MS;
    if (now - d.lastWakeMs < every) continue;
    await sendWake(d, now);
  }
}
let wakeBusy = false;
setInterval(() => {
  if (wakeBusy) return;
  wakeBusy = true;
  wakeCheck().catch((e) => console.error('[wake] check failed: ' + e.message)).finally(() => { wakeBusy = false; });
}, 60000).unref();

// ------------------------------------------------------------------ http helpers

function send(res, code, body, headers) {
  const buf = Buffer.isBuffer(body) ? body : Buffer.from(String(body), 'utf8');
  res.writeHead(code, Object.assign({ 'content-type': 'text/plain; charset=utf-8', 'content-length': buf.length, 'cache-control': 'no-store' }, headers || {}));
  res.end(buf);
}
function sendJson(res, code, obj) {
  send(res, code, JSON.stringify(obj), { 'content-type': 'application/json; charset=utf-8' });
}
function sendMaybeGzip(req, res, code, text, headers) {
  const h = Object.assign({ 'content-type': 'text/csv; charset=utf-8' }, headers || {});
  const buf = Buffer.from(text, 'utf8');
  if (buf.length > 1024 && /\bgzip\b/.test(String(req.headers['accept-encoding'] || ''))) {
    h['content-encoding'] = 'gzip';
    return send(res, code, zlib.gzipSync(buf, { level: 6 }), h);
  }
  send(res, code, buf, h);
}

function readBody(req, limit) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let size = 0;
    let failed = false;
    req.on('data', (c) => {
      if (failed) return;
      size += c.length;
      if (size > limit) {
        failed = true;
        reject(Object.assign(new Error('body too large'), { status: 413 }));
        return;
      }
      chunks.push(c);
    });
    req.on('end', () => { if (!failed) resolve(Buffer.concat(chunks)); });
    req.on('error', (e) => { if (!failed) { failed = true; reject(e); } });
    req.on('aborted', () => { if (!failed) { failed = true; reject(new Error('aborted')); } });
  });
}

function gunzipIfNeeded(buf) {
  if (buf.length >= 2 && buf[0] === 0x1f && buf[1] === 0x8b) {
    try {
      return zlib.gunzipSync(buf, { maxOutputLength: MAX_INFLATED });
    } catch (e) {
      throw Object.assign(new Error('bad gzip: ' + e.message), { status: 400 });
    }
  }
  return buf;
}

function authorized(req, url) {
  if (!API_KEY) return true;
  const given = String(req.headers['x-api-key'] || url.searchParams.get('key') || '');
  const a = crypto.createHash('sha256').update(given).digest();
  const b = crypto.createHash('sha256').update(API_KEY).digest();
  return crypto.timingSafeEqual(a, b);
}

function clampInt(v, def, min, max) {
  const n = parseInt(v, 10);
  if (!Number.isFinite(n)) return def;
  return Math.min(max, Math.max(min, n));
}

function esc(s) {
  return String(s === null || s === undefined ? '' : s).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
}
function ageText(ms, now) {
  if (!ms) return '—';
  const s = Math.max(0, Math.round((now - ms) / 1000));
  if (s < 90) return s + ' שנ׳';
  if (s < 5400) return Math.round(s / 60) + ' דק׳';
  if (s < 172800) return (s / 3600).toFixed(1) + ' שע׳';
  return Math.round(s / 86400) + ' ימים';
}

function latestList() {
  return q.allDevices.all().filter((d) => d.lastTimeMs > 0 && d.lat !== null && d.lon !== null).map((d) => ({
    deviceId: d.deviceId, nickname: d.nickname, avatarJson: d.avatarJson, updatedMs: d.updatedMs,
    lat: d.lat, lon: d.lon, alt: d.alt, bearing: d.bearing, timeMs: d.lastTimeMs,
    hAcc: d.hAcc, speed: d.speed, battery: d.battery, lastSeenMs: d.lastSeenMs,
  }));
}

function statusPage(url) {
  const now = Date.now();
  const c = q.counts.get();
  const keyQs = url.searchParams.get('key') ? '?key=' + encodeURIComponent(url.searchParams.get('key')) : '';
  const rows = q.allDevices.all().map((d) => {
    const age = d.lastTimeMs ? now - d.lastTimeMs : Infinity;
    const cls = age < 2 * 60000 ? 'ok' : age < 10 * 60000 ? 'warn' : 'bad';
    const pos = d.lat !== null && d.lon !== null
      ? `<a href="https://www.google.com/maps?q=${d.lat.toFixed(6)},${d.lon.toFixed(6)}" target="_blank" rel="noopener">${d.lat.toFixed(5)}, ${d.lon.toFixed(5)}</a>` : '—';
    return `<tr>
      <td><b>${esc(d.nickname || '(ללא כינוי)')}</b><br><small>${esc(d.deviceId.slice(0, 8))}</small></td>
      <td class="${cls}">${ageText(d.lastTimeMs, now)}</td>
      <td>${ageText(d.lastSeenMs, now)}</td>
      <td>${d.pointCount.toLocaleString('en-US')}</td>
      <td>${d.battery === null ? '—' : d.battery + '%'}</td>
      <td>${d.hAcc === null ? '—' : Math.round(d.hAcc) + ' מ׳'}</td>
      <td dir="ltr">${pos}${d.alt === null ? '' : '<br><small>' + Math.round(d.alt) + ' m</small>'}</td>
      <td>${d.fcmToken ? 'יש' : 'אין'}${d.lastWakeMs ? `<br><small>${ageText(d.lastWakeMs, now)}: ${esc(d.lastWakeResult)}</small>` : ''}</td>
      <td>${d.fcmToken ? `<button data-id="${esc(d.deviceId)}" onclick="wake(this.dataset.id)">הער</button>` : ''}</td>
    </tr>`;
  }).join('\n');
  return `<!doctype html>
<html lang="he" dir="rtl"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta http-equiv="refresh" content="30">
<title>SkiIn – מצב מכשירים</title>
<style>
  body { background:#0b1220; color:#e8eef9; font-family:system-ui,Segoe UI,Arial,sans-serif; margin:16px; }
  h1 { font-size:22px; margin:0 0 4px; } .dim { color:#9aa8c0; font-size:14px; margin-bottom:14px; }
  table { border-collapse:collapse; width:100%; background:#141d2f; border-radius:10px; overflow:hidden; }
  th, td { padding:10px 12px; text-align:start; border-bottom:1px solid #1d2942; vertical-align:top; }
  th { color:#9aa8c0; font-weight:600; font-size:13px; } small { color:#9aa8c0; }
  .ok { color:#4ade80; font-weight:700; } .warn { color:#fbbf24; font-weight:700; } .bad { color:#f87171; font-weight:700; }
  a { color:#4fc3f7; } button { background:#4fc3f7; color:#00263a; border:0; border-radius:8px; padding:6px 12px; font-weight:700; cursor:pointer; }
  .wrap { overflow-x:auto; }
</style></head><body>
<h1>SkiIn – מצב מכשירים</h1>
<div class="dim">${c.points.toLocaleString('en-US')} נקודות · ${c.events.toLocaleString('en-US')} אירועים · ${c.edits} הצעות עריכת מפה ·
  דחיפת התעוררות: ${serviceAccount() ? 'פעילה' : 'כבויה (אין service-account.json)'} · מתרענן כל 30 שניות ·
  <a href="/export${keyQs}">הורדת כל הנתונים (csv.gz)</a></div>
<div class="wrap"><table>
<tr><th>מכשיר</th><th>נקודה אחרונה</th><th>העלאה אחרונה</th><th>נקודות</th><th>סוללה</th><th>דיוק</th><th>מיקום</th><th>Push</th><th></th></tr>
${rows || '<tr><td colspan="9">עדיין לא התקבלו נתונים.</td></tr>'}
</table></div>
<script>
function wake(id) {
  fetch('/wake${keyQs}', { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ deviceId: id }) })
    .then(function (r) { return r.text(); }).then(function (t) { alert(t); location.reload(); })
    .catch(function (e) { alert(e); });
}
</script>
</body></html>`;
}

/** Streams the whole database as one gzip CSV file in the app's export format. */
async function exportAll(res) {
  const stamp = new Date().toISOString().replace(/[-:]/g, '').replace('T', '_').slice(0, 13);
  res.writeHead(200, {
    'content-type': 'application/gzip',
    'content-disposition': `attachment; filename="skiin_server_${stamp}.csv.gz"`,
    'cache-control': 'no-store',
  });
  const gz = zlib.createGzip({ level: 6 });
  gz.pipe(res);
  const write = (text) => new Promise((resolve) => { if (gz.write(text)) resolve(); else gz.once('drain', resolve); });
  await write(`H,${FORMAT_VERSION},,server,${Date.now()},server\n`);
  await write(q.allDevices.all().map(deviceLine).join('\n') + '\n');
  const page = async (stmt, idField, toLine) => {
    let after = 0;
    for (;;) {
      if (res.destroyed) return;
      const rows = stmt.all(after, 20000);
      if (rows.length === 0) return;
      after = rows[rows.length - 1][idField];
      await write(rows.map(toLine).join('\n') + '\n');
    }
  };
  await page(q.pointsAfter, 'id', pointLine);
  await page(q.eventsAfter, 'id', eventLine);
  await page(q.editsAfter, 'seq', editLine);
  gz.end();
}

// ------------------------------------------------------------------ routes

async function handle(req, res) {
  const url = new URL(req.url, 'http://localhost');
  const route = req.method + ' ' + (url.pathname.replace(/\/+$/, '') || '/');
  const now = Date.now();

  if (route === 'GET /health' || route === 'HEAD /health') return send(res, 200, 'ok');
  if (route === 'GET /favicon.ico') return send(res, 204, '');
  if (!authorized(req, url)) {
    if (route === 'GET /') return send(res, 401, 'SkiIn server. Add ?key=<API key> to the address.');
    return sendJson(res, 401, { ok: false, error: 'bad api key' });
  }

  // Any authenticated request of a device counts as "seen".
  const callerRaw = String(req.headers['x-device-id'] || '');
  const caller = /^[A-Za-z0-9_.:-]{1,100}$/.test(callerRaw) ? callerRaw : '';
  if (caller) { q.ensureDevice.run(caller); q.setSeen.run(now, caller); }

  switch (route) {
    case 'POST /batch': {
      const raw = await readBody(req, MAX_BODY);
      const st = ingest(gunzipIfNeeded(raw), now);
      if (st.lines > 0 && st.bad === st.lines) return sendJson(res, 400, Object.assign({ ok: false, error: 'no valid lines' }, st));
      console.log(`[batch] ${st.uploader.slice(0, 8) || '?'} +${st.points} points (${st.dupPoints} dup) +${st.events} events +${st.edits} edits bad=${st.bad} ${raw.length} bytes`);
      return sendJson(res, 200, Object.assign({ ok: true, instance: INSTANCE_ID }, st));
    }
    case 'GET /latest':
      return send(res, 200, JSON.stringify(latestList()), { 'content-type': 'application/json; charset=utf-8', 'x-server-time': String(now) });
    case 'GET /points': {
      const sinceId = clampInt(url.searchParams.get('sinceId'), 0, 0, Number.MAX_SAFE_INTEGER);
      const limit = clampInt(url.searchParams.get('limit'), 5000, 1, 20000);
      const exclude = url.searchParams.get('exclude') || '';
      const maxId = q.maxPointId.get().m;
      const rows = exclude ? q.pointsAfterEx.all(sinceId, exclude, limit) : q.pointsAfter.all(sinceId, limit);
      const more = rows.length === limit;
      const nextId = more ? rows[rows.length - 1].id : Math.max(sinceId, maxId);
      return sendMaybeGzip(req, res, 200, rows.length ? rows.map(pointLine).join('\n') + '\n' : '',
        { 'x-next-id': String(nextId), 'x-more': more ? '1' : '0', 'x-count': String(rows.length) });
    }
    case 'GET /edits': {
      const sinceId = clampInt(url.searchParams.get('sinceId'), 0, 0, Number.MAX_SAFE_INTEGER);
      const limit = clampInt(url.searchParams.get('limit'), 2000, 1, 20000);
      const maxSeq = q.maxEditSeq.get().m;
      const rows = q.editsAfter.all(sinceId, limit);
      const more = rows.length === limit;
      const nextId = more ? rows[rows.length - 1].seq : Math.max(sinceId, maxSeq);
      return sendMaybeGzip(req, res, 200, rows.length ? rows.map(editLine).join('\n') + '\n' : '',
        { 'x-next-id': String(nextId), 'x-more': more ? '1' : '0', 'x-count': String(rows.length) });
    }
    case 'GET /export':
      return exportAll(res);
    case 'GET /config':
      return sendJson(res, 200, Object.assign(clientConfig(), { wakeEnabled: !!serviceAccount() }));
    case 'POST /token': {
      let body;
      try { body = JSON.parse((await readBody(req, 65536)).toString('utf8')); } catch (_) { body = null; }
      const deviceId = body && typeof body.deviceId === 'string' ? body.deviceId.slice(0, 100) : '';
      const token = body && typeof body.token === 'string' ? body.token.slice(0, 4096) : '';
      if (!deviceId) return sendJson(res, 400, { ok: false, error: 'deviceId required' });
      q.ensureDevice.run(deviceId);
      q.setToken.run(token, now, deviceId);
      q.setSeen.run(now, deviceId);
      if (body && typeof body.nickname === 'string' && body.nickname) {
        const d = q.getDevice.get(deviceId);
        if (!d.nickname) q.setIdentity.run(body.nickname.slice(0, 100), d.avatarJson, d.updatedMs, deviceId);
      }
      console.log(`[token] ${deviceId.slice(0, 8)} ${token ? 'registered' : 'cleared'}`);
      return sendJson(res, 200, { ok: true });
    }
    case 'POST /wake': {
      let body;
      try { body = JSON.parse((await readBody(req, 65536)).toString('utf8') || '{}'); } catch (_) { body = {}; }
      if (!serviceAccount()) return sendJson(res, 503, { ok: false, error: 'no service account configured' });
      const targets = q.allDevices.all().filter((d) => d.fcmToken && (!body.deviceId || d.deviceId === body.deviceId));
      const results = {};
      for (const d of targets) results[d.nickname || d.deviceId.slice(0, 8)] = await sendWake(d, now);
      return sendJson(res, 200, { ok: true, results });
    }
    case 'GET /':
      return send(res, 200, statusPage(url), { 'content-type': 'text/html; charset=utf-8' });
    default:
      return sendJson(res, 404, { ok: false, error: 'not found' });
  }
}

const server = http.createServer((req, res) => {
  handle(req, res).catch((e) => {
    const status = e && e.status ? e.status : 500;
    if (status === 500) console.error(`[error] ${req.method} ${req.url}: ${e && e.stack ? e.stack : e}`);
    try {
      if (!res.headersSent) sendJson(res, status, { ok: false, error: String(e && e.message ? e.message : e) });
      else res.destroy();
    } catch (_) { /* ignore */ }
  });
});
server.requestTimeout = 120000;
server.headersTimeout = 30000;
server.keepAliveTimeout = 60000;

server.listen(PORT, HOST, () => {
  console.log(`SkiIn server listening on http://${HOST}:${PORT}  data: ${DATA_DIR}  node ${process.version}`);
  if (!API_KEY) console.log('WARNING: API_KEY is empty - the server accepts requests from anybody.');
  const c = clientConfig();
  console.log(`[fcm] client config: ${c.projectId && c.applicationId && c.apiKey ? 'present (' + c.projectId + ')' : 'absent'}; wake push: ${serviceAccount() ? 'enabled' : 'disabled'}`);
});

function shutdown() {
  console.log('shutting down');
  server.close(() => { try { db.close(); } catch (_) { /* ignore */ } process.exit(0); });
  setTimeout(() => process.exit(0), 3000).unref();
}
process.on('SIGINT', shutdown);
process.on('SIGTERM', shutdown);
process.on('uncaughtException', (e) => console.error('[uncaught] ' + (e && e.stack ? e.stack : e)));
process.on('unhandledRejection', (e) => console.error('[unhandled] ' + (e && e.stack ? e.stack : e)));
