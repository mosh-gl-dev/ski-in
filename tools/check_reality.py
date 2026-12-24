"""Checks the hand files of a site (tools/reality/<key>.json, <key>_houses.json) against its dossier:
   python -I -X utf8 tools/check_reality.py <key> [...]       prints OK or what is wrong."""
import json, math, os, re, sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
HAND = os.path.join(ROOT, 'tools', 'reality')
RESEARCH = os.path.join(ROOT, 'data-sources', 'research')
KINDS = {'chair', 'bubble', 'gondola', 'big', 'tram', 'double', 'drag', 'carpet', 'zip'}
HEX = re.compile(r'^#[0-9a-fA-F]{6}$')
HE = re.compile('[֐-׿]')


def folder(key):
    """The group this site was researched in: where its evidence is, else where its dossier is (Italy before France)."""
    for what in ('out', 'in'):
        for g in ('it', 'fr'):
            if os.path.exists(os.path.join(RESEARCH, g, what, key + '.json')):
                return os.path.join(RESEARCH, g)
    return os.path.join(RESEARCH, 'it')


def check(key):
    bad, note = [], []
    RES = folder(key)

    def load(p, must=True):
        if not os.path.exists(p):
            if must:
                bad.append('missing ' + os.path.relpath(p, ROOT))
            return None
        try:
            return json.load(open(p, encoding='utf-8'))
        except ValueError as e:
            bad.append('%s is not JSON: %s' % (os.path.basename(p), e))
    d = load(os.path.join(RES, 'in', key + '.json'))
    h = load(os.path.join(HAND, key + '.json'))
    q = load(os.path.join(HAND, key + '_houses.json'), False)
    ev = load(os.path.join(RES, 'out', key + '.json'))
    if not d or not h:
        return bad, note
    b = d['box']

    def spot(o, what, far=3.0):
        la, lo = o.get('lat'), o.get('lon')
        if not isinstance(la, (int, float)) or not isinstance(lo, (int, float)):
            bad.append('%s: no coordinates' % what); return
        kx = 111.32 * math.cos(math.radians(la))
        out = max((b['south'] - la) * 111.2, (la - b['north']) * 111.2, (b['west'] - lo) * kx, (lo - b['east']) * kx)
        if out > far:
            bad.append('%s: %.1f km outside the space (%.5f, %.5f)' % (what, out, la, lo))

    def colour(v, what):
        if v is not None and not (isinstance(v, str) and HEX.match(v)):
            bad.append('%s: colour %r is not #rrggbb' % (what, v))

    def hebrew(v, what):
        if not v or not HE.search(v):
            bad.append('%s: no Hebrew name' % what)
        elif re.search('[A-Za-z]', v) or re.search('[֑-ׇ]', v):
            bad.append('%s: Latin letters or vowel points in %r' % (what, v))
    names = {(l['name'] or '').lower() for l in d['lifts']} | {(l['ref'] or '').lower() for l in d['lifts']} - {''}
    for n, v in (h.get('lifts') or {}).items():
        if n.lower() not in names:
            bad.append('lift %r is not in the dossier' % n)
        hebrew(v.get('he'), 'lift ' + n)
        colour(v.get('colour'), 'lift ' + n)
        if v.get('kind') and v['kind'] not in KINDS:
            bad.append('lift %s: kind %r' % (n, v['kind']))
        if v.get('state') not in (None, 'closed', 'removed'):
            bad.append('lift %s: state %r' % (n, v['state']))
        if v.get('seats') is not None and not (isinstance(v['seats'], int) and 1 <= v['seats'] <= 220):
            bad.append('lift %s: seats %r' % (n, v['seats']))
        st = v.get('station')
        if st is not None and not (isinstance(st, list) and len(st) == 2 and st[0] in ('stationBox', 'stationHood', 'stationShell') and HEX.match(st[1] or '')):
            bad.append('lift %s: station %r' % (n, st))
    big = {l['name'] for l in d['lifts'] if l['name'] and l['type'] in ('gondola', 'cable_car', 'funicular', 'chair_lift', 'mixed_lift')}
    miss = sorted(n for n in big if n.lower() not in {x.lower() for x in h.get('lifts') or {}})
    if miss:
        bad.append('%d chairs / gondolas without a Hebrew name: %s' % (len(miss), ', '.join(miss[:30])))
    for k in ('walls', 'roofs'):
        if len(h.get(k) or []) < 3:
            bad.append('%s: at least 3 colours' % k)
        for c in h.get(k) or []:
            colour(c, k)
    for p in h.get('palettes') or []:
        spot(p, 'palette %s' % p.get('name'))
        if p.get('style') not in ('render', 'balcony', 'timber', 'glass') or not p.get('walls') or not 0 < (p.get('km') or 0) <= 3:
            bad.append('palette %s: style / walls / km' % p.get('name'))
        for c in (p.get('walls') or []) + (p.get('roofs') or []):
            colour(c, 'palette')
    seen = set()
    for p in h.get('places') or []:
        w = 'place %s' % p.get('name'); spot(p, w); hebrew(p.get('he'), w)
        if p.get('kind') not in ('peak', 'food', 'village', 'landmark'):
            bad.append('%s: kind %r' % (w, p.get('kind')))
        if p.get('name') in seen:
            bad.append('%s: twice' % w)
        seen.add(p.get('name'))
    for p in h.get('parts') or []:
        w = 'part %s' % p.get('name'); spot(p, w); hebrew(p.get('he'), w)
        if not 1 <= (p.get('km') or 0) <= 25:
            bad.append('%s: km of the view 1..25' % w)
    for n, v in (h.get('he') or {}).items():
        hebrew(v, 'village ' + n)
    for c in h.get('crowds') or []:
        spot(c, 'crowd')
        if not (0 < c.get('w', 0) <= 0.05 and 0 < c.get('d', 0) <= 0.05 and 5 <= c.get('n', 0) <= 120):
            bad.append('crowd: w / d in km (half sizes), n 5..120')
    for v in h.get('new_lifts') or []:
        w = 'new lift %s' % v.get('name'); hebrew(v.get('he'), w); colour(v.get('colour'), w)
        if v.get('kind') not in KINDS:
            bad.append('%s: kind %r' % (w, v.get('kind')))
        for e in ('a', 'b'):
            spot(dict(zip(('lat', 'lon'), v.get(e) or ())), w + ' ' + e)
    for o in (q or {}).get('houses') or []:
        if o.get('church'):
            w = 'church %s' % o.get('name'); spot(o, w); colour(o.get('wall') or '', w); colour(o.get('roofc'), w)
            for t in o.get('towers') or []:
                spot(t, w + ' tower'); colour(t.get('capc'), w)
                if t.get('cap') not in ('onion', 'double', 'spire', 'pyramid', 'flat') or not 2 <= (t.get('w') or 0) <= 14 or not 5 <= (t.get('h') or 0) <= 60:
                    bad.append('%s: tower cap / w / h' % w)
            continue
        w = 'house %s' % o.get('name'); spot(o, w); colour(o.get('wall') or '', w); colour(o.get('roofc'), w)
        if o.get('roof') not in ('gable', 'hip', 'flat') or o.get('style') not in ('balcony', 'timber', 'glass', 'render') or not 1 <= (o.get('floors') or 0) <= 30:
            bad.append('%s: roof / style / floors' % w)
    if ev:
        if ev.get('status') not in ('open', 'closed', 'partly'):
            bad.append('evidence: status %r' % ev.get('status'))
        for f in ev.get('facts') or []:
            if not str(f.get('url') or '').startswith('http'):
                bad.append('fact without url: %s' % f.get('about'))
        about = ' | '.join(str(f.get('about')) for f in ev.get('facts') or []).lower()
        for n, v in (h.get('lifts') or {}).items():
            if (v.get('colour') or v.get('state')) and n.lower() not in about:
                bad.append('lift %s: colour / state without a fact' % n)
    note.append('%d lifts (%d coloured), %d palettes, %d places, %d houses, %d crowds, %d facts' % (
        len(h.get('lifts') or {}), sum(1 for v in (h.get('lifts') or {}).values() if v.get('colour')), len(h.get('palettes') or []), len(h.get('places') or []),
        len((q or {}).get('houses') or []), len(h.get('crowds') or []), len((ev or {}).get('facts') or [])))
    return bad, note


if __name__ == '__main__':
    sys.stdout.reconfigure(encoding='utf-8')
    for k in sys.argv[1:]:
        bad, note = check(k)
        print('%s: %s  %s' % (k, 'OK' if not bad else '%d PROBLEMS' % len(bad), ' '.join(note)))
        for x in bad[:60]:
            print('   -', x)
