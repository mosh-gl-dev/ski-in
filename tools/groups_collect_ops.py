"""One-off: fold the researched corrections (data-sources/openskimap/out/review/ops_<batch>.json,
written by the research + verification agents; a batch without a verified file falls back to its
draft) into tools/resort_groups_overrides.json, which tools/build_resort_groups.py applies.
The overrides file is the one to edit by hand afterwards; running this again overwrites it.

Run:  python -I tools/groups_collect_ops.py
"""
import glob, json, os, sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
REV = os.path.join(ROOT, 'data-sources', 'openskimap', 'out', 'review')


def main():
    sys.stdout.reconfigure(encoding='utf-8')
    files = {}
    for p in sorted(glob.glob(os.path.join(REV, 'ops_*.json'))):
        name = os.path.basename(p)[4:-5]
        draft = name.endswith('_draft')
        key = name[:-6] if draft else name
        if draft and key in files and not files[key][1]:
            continue
        if not draft or key not in files:
            files[key] = (p, draft)
    out = {'_doc': 'Hand corrections of the automatic ski sites. site / sites / members are site ids (or exact titles). '
                   'See tools/build_resort_groups.py.', 'split': [], 'merge': [], 'rename': [], 'destinations': []}
    for key, (p, draft) in sorted(files.items()):
        try:
            o = json.load(open(p, encoding='utf-8'))
        except ValueError as e:
            print('  cannot read', p, e)
            continue
        for s in o.get('splits') or []:
            out['split'].append({'site': s['id'], 'parts': s['parts'], 'why': s.get('reason'), 'src': key})
        for m in o.get('merges') or []:
            out['merge'].append({'sites': m['ids'], 'title': m['title'], 'he': m.get('he'), 'why': m.get('reason'), 'src': key})
        for r in o.get('renames') or []:
            out['rename'].append({'site': r['id'], 'title': r.get('title'), 'he': r.get('he'), 'alias': r.get('alias') or [], 'src': key})
        for d in o.get('destinations') or []:
            out['destinations'].append({'title': d['title'], 'he': d.get('he'), 'members': d['members'], 'why': d.get('reason'), 'src': key})
        print('%-10s %-8s dest %3d merge %2d split %2d rename %3d' % (key, 'DRAFT' if draft else 'verified', len(o.get('destinations') or []),
              len(o.get('merges') or []), len(o.get('splits') or []), len(o.get('renames') or [])))
    with open(os.path.join(ROOT, 'tools', 'resort_groups_overrides.json'), 'w', encoding='utf-8') as fh:
        json.dump(out, fh, ensure_ascii=False, indent=1)
    print('destinations', len(out['destinations']), 'merges', len(out['merge']), 'splits', len(out['split']), 'renames', len(out['rename']))


if __name__ == '__main__':
    main()
