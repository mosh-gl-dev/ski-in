"""The numbers of the pistes (and their names) of every site of a group, out of the OpenSkiMap dump.

Output: data-sources/osm/runs_<group>.json = [[lon a, lat a, lon b, lat b, number, name], ...] for the runs that have one.
Run:  python -I -X utf8 tools/fetch_runs.py at
"""
import json, os, sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import build_planet as bp  # noqa: E402
import groups_extract as ge  # noqa: E402


def main():
    group = sys.argv[1]
    _, _, sites = bp.load_sites(group)
    want = {(e[0], e[1]) for s in sites for *_, e in s.lines}
    out = []
    for f in ge.features(os.path.join(ge.SRC, 'runs.geojson')):
        p = f['properties']
        if not (p.get('ref') or p.get('name')):
            continue
        for pts, _poly in ge.lines_of(f['geometry']):
            a = (round(pts[0][0], 5), round(pts[0][1], 5)); b = (round(pts[-1][0], 5), round(pts[-1][1], 5))
            if (a, b) in want or (b, a) in want:
                out.append([*a, *b, (p.get('ref') or '').strip(), (p.get('name') or '').strip()])
    path = os.path.join(bp.ROOT, 'data-sources', 'osm', 'runs_%s.json' % group)
    json.dump(out, open(path, 'w', encoding='utf-8'), ensure_ascii=False)
    print('%d of %d lines have a number or a name; %d numbers' % (len(out), len(want), sum(1 for r in out if r[4])))


if __name__ == '__main__':
    main()
