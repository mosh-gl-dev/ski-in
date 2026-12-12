"""Pack the OpenSkiMap extracts (see build_resort_data.py) into the two binary assets of the app.

Input : data-sources/openskimap/out/areas_world.json.gz, europe_resorts.zip
Output: app/src/main/assets/resorts_world.skibin   gzip of the world index (read by resorts/ResortIndex.kt)
        app/src/main/assets/resorts_europe.skibin  random-access pack, one deflated blob per area
                                                   (read by resorts/ResortDetail.kt)
All numbers big-endian (java.io.DataInputStream). Strings: u16 byte length + UTF-8.

Run:  python -I tools/pack_resorts.py
"""
import gzip, json, os, struct, sys, zipfile, zlib

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, 'data-sources', 'openskimap', 'out')
OUT = os.path.join(ROOT, 'app', 'src', 'main', 'assets')

STATUS = {'operating': 0, 'abandoned': 1, 'proposed': 2, 'never_opened': 3, 'disused': 4}
SRCS = {'osm': 0, 'hull': 1, 'point': 2}
DIFFS = ['novice', 'easy', 'intermediate', 'advanced', 'expert', 'freeride', 'extreme', 'other']
DIFF_CODE = {d: i + 1 for i, d in enumerate(DIFFS)}          # 0 = unknown
USES = {'downhill': 1, 'snow_park': 2, 'sled': 4, 'connection': 8, 'skitour': 16, 'hike': 32, 'nordic': 64}
LIFTS = ['chair_lift', 'gondola', 'cable_car', 't-bar', 'platter', 'drag_lift', 'magic_carpet', 'rope_tow',
         'funicular', 'j-bar', 'mixed_lift', 'rack_railway', 'zip_line', 'railway']
LIFT_CODE = {t: i + 1 for i, t in enumerate(LIFTS)}          # 0 = other
STATUS.update({'construction': 2, 'planned': 2})


def utf(s):
    b = (s or '').encode('utf-8')[:60000]
    return struct.pack('>H', len(b)) + b


def e5(v):
    return int(round(v * 1e5))


def el(v):
    return -32768 if v is None else max(-32767, min(32767, int(round(v))))


def geos(list_):
    out = [struct.pack('>B', min(255, len(list_)))]
    for g in list_[:255]:
        c = g['c']
        n = min(len(c) // 3, 65535)
        out.append(struct.pack('>BH', 1 if g.get('p') else 0, n))
        for i in range(n):
            ele = c[i * 3 + 2]
            out.append(struct.pack('>iih', e5(c[i * 3]), e5(c[i * 3 + 1]), -32768 if ele == -9999 else el(ele)))
    return b''.join(out)


def main():
    os.makedirs(OUT, exist_ok=True)
    world = json.load(gzip.open(os.path.join(SRC, 'areas_world.json.gz'), 'rt', encoding='utf-8'))['areas']
    buf = [b'SKIR', struct.pack('>Bi', 1, len(world))]
    for a in world:
        for k in ('id', 'n', 'cc', 'reg', 'loc', 'country', 'web'):
            buf.append(utf(a.get(k)))
        act = a.get('act') or []
        flags = (1 if a.get('det') else 0) | (SRCS[a['src']] << 1) | (8 if 'downhill' in act else 0) | (16 if 'nordic' in act else 0)
        buf.append(struct.pack('>BBfH', STATUS.get(a.get('st'), 5), flags, float(a.get('km') or 0), min(65535, a.get('lifts') or 0)))
        d = a.get('diff') or {}
        buf.append(struct.pack('>8H', *[min(65535, d.get(k, 0)) for k in DIFFS]))
        buf.append(struct.pack('>hh', el(a.get('minEl')), el(a.get('maxEl'))))
        buf.append(struct.pack('>6i', e5(a['lat']), e5(a['lon']), *[e5(v) for v in a['bbox']]))
        rings = a.get('poly') or []
        buf.append(struct.pack('>B', min(255, len(rings))))
        for r in rings[:255]:
            n = min(len(r) // 2, 65535)
            buf.append(struct.pack('>H', n))
            buf.append(struct.pack('>%di' % (n * 2), *[e5(v) for v in r[:n * 2]]))
    raw = b''.join(buf)
    with open(os.path.join(OUT, 'resorts_world.skibin'), 'wb') as fh:
        fh.write(gzip.compress(raw, 9, mtime=0))
    print('world', len(world), 'areas', len(raw), 'bytes raw')

    z = zipfile.ZipFile(os.path.join(SRC, 'europe_resorts.zip'))
    entries = []
    for name in z.namelist():
        j = json.loads(z.read(name))
        b = [struct.pack('>H', min(65535, len(j['runs'])))]
        for r in j['runs'][:65535]:
            uses = 0
            for u in r.get('u') or []:
                uses |= USES.get(u, 0)
            fl = (1 if r.get('lit') else 0) | (2 if r.get('ow') else 0) | (4 if r.get('g') in ('classic', 'skating', 'classic+skating') else 0)
            b.append(struct.pack('>BBB', DIFF_CODE.get(r.get('d'), 0), uses, fl))
            b.append(utf(r.get('n'))); b.append(utf(r.get('ref')))
            b.append(geos(r['geo']))
        b.append(struct.pack('>H', min(65535, len(j['lifts']))))
        for l in j['lifts'][:65535]:
            dur = l.get('dur') or 0
            occ = l.get('occ') or 0
            b.append(struct.pack('>BBBH', LIFT_CODE.get(l.get('t'), 0), STATUS.get(l.get('st'), 5),
                                 min(255, int(occ)) if isinstance(occ, (int, float)) else 0,
                                 min(65535, int(dur)) if isinstance(dur, (int, float)) else 0))
            b.append(utf(l.get('n'))); b.append(utf(l.get('ref')))
            b.append(geos(l['geo']))
        entries.append((j['id'], zlib.compress(b''.join(b), 9)))
    entries.sort(key=lambda e: e[0])
    with open(os.path.join(OUT, 'resorts_europe.skibin'), 'wb') as fh:
        fh.write(b'SKIP' + struct.pack('>Bi', 1, len(entries)))
        off = 0
        for i, blob in entries:
            fh.write(utf(i) + struct.pack('>ii', off, len(blob)))
            off += len(blob)
        for _, blob in entries:
            fh.write(blob)
    print('europe', len(entries), 'areas')
    for fn in sorted(os.listdir(OUT)):
        print(fn, os.path.getsize(os.path.join(OUT, fn)))


if __name__ == '__main__':
    main()
