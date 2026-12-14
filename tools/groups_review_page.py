"""A browsable page of the grouping (for people to check it): groups -> destinations -> sites.

Input : data-sources/openskimap/out/resort_groups.json  (tools/build_resort_groups.py)
Output: data-sources/openskimap/out/page/index.html + data.json

Run:  python -I tools/groups_review_page.py
"""
import json, os, sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUTD = os.path.join(ROOT, 'data-sources', 'openskimap', 'out')

HTML = r'''<!DOCTYPE html>
<html lang="he" dir="rtl">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>קבוצות אתרי הסקי</title>
<meta name="claude:search" content="רשימת אתרי הסקי בעולם מחולקת לקבוצות גאוגרפיות, יעדים ואתרים מאוחדים. בוחרים קבוצה, מחפשים לפי שם אתר, כפר או סקי-פס, ופותחים יעד כדי לראות את האתרים שבו. A browsable directory of the world's ski sites grouped into geographic regions and destinations, with search.">
<link rel="preconnect" href="https://fonts.googleapis.com">
<link href="https://fonts.googleapis.com/css2?family=Heebo:wght@400;500;700&family=Suez+One&display=swap" rel="stylesheet">
<style>
:root {
  /* layout: one column, sticky search + group chips on top, group cards, then the rows of the chosen group */
  --snow: #f3f6f8; --card: #ffffff; --ink: #14242f; --dim: #5a6b77; --line: #d9e1e7;
  --piste: #c8102e; --glacier: #1f6f9c; --chip: #e6edf2;
  --display: "Suez One", "Heebo", "Arial Hebrew", sans-serif; --body: "Heebo", "Arial Hebrew", Arial, sans-serif;
}
@media (prefers-color-scheme: dark) { :root:not([data-theme="light"]) {
  --snow: #0e1920; --card: #16252f; --ink: #e9f0f4; --dim: #94a7b3; --line: #263945; --piste: #ff5a6f; --glacier: #6bbde6; --chip: #1e313d; color-scheme: dark; } }
:root[data-theme="dark"] {
  --snow: #0e1920; --card: #16252f; --ink: #e9f0f4; --dim: #94a7b3; --line: #263945; --piste: #ff5a6f; --glacier: #6bbde6; --chip: #1e313d; color-scheme: dark; }
* { box-sizing: border-box; }
html, body { margin: 0; }
body { background: var(--snow); color: var(--ink); font-family: var(--body); font-size: 16px; line-height: 1.45; }
main { max-width: 860px; margin: 0 auto; padding: 20px 16px 60px; display: flex; flex-direction: column; gap: 18px; }
h1 { font-family: var(--display); font-weight: 400; font-size: 30px; margin: 0; text-wrap: balance; }
.lede { color: var(--dim); margin: 0; max-width: 62ch; }
.nums { display: flex; flex-wrap: wrap; gap: 8px 22px; font-variant-numeric: tabular-nums; }
.nums b { font-family: var(--display); font-weight: 400; font-size: 22px; color: var(--glacier); margin-inline-end: 6px; }
.bar { position: sticky; top: 0; z-index: 2; background: var(--snow); padding: 10px 0; display: flex; flex-direction: column; gap: 10px; border-bottom: 1px solid var(--line); }
#q { width: 100%; font: inherit; padding: 11px 14px; border-radius: 10px; border: 1px solid var(--line); background: var(--card); color: var(--ink); }
#q:focus-visible, button:focus-visible, summary:focus-visible { outline: 2px solid var(--glacier); outline-offset: 2px; }
.chips { display: flex; gap: 8px; overflow-x: auto; padding-bottom: 4px; }
.chips button { flex: none; font: inherit; font-size: 14px; padding: 7px 13px; border-radius: 999px; border: 0; background: var(--chip); color: var(--ink); cursor: pointer; }
.chips button[aria-pressed="true"] { background: var(--glacier); color: #fff; }
.groups { display: grid; grid-template-columns: repeat(auto-fill, minmax(250px, 1fr)); gap: 10px; }
.g { text-align: start; font: inherit; color: inherit; background: var(--card); border: 1px solid var(--line); border-radius: 12px; padding: 12px 14px; cursor: pointer; display: flex; flex-direction: column; gap: 4px; }
.g:hover { border-color: var(--glacier); }
.g h2 { font-size: 17px; margin: 0; font-weight: 700; }
.g .c { font-size: 13.5px; color: var(--dim); font-variant-numeric: tabular-nums; }
.g .t { font-size: 13.5px; direction: ltr; text-align: right; color: var(--dim); overflow-wrap: anywhere; }
.head { display: flex; align-items: baseline; justify-content: space-between; gap: 12px; flex-wrap: wrap; }
.head h2 { font-family: var(--display); font-weight: 400; font-size: 22px; margin: 0; }
.head span { color: var(--dim); font-size: 14px; font-variant-numeric: tabular-nums; }
.rows { display: flex; flex-direction: column; gap: 8px; }
.row, details.row > summary { display: grid; grid-template-columns: 1fr auto; gap: 4px 14px; align-items: start; }
.row { background: var(--card); border: 1px solid var(--line); border-radius: 12px; padding: 11px 14px; }
details.row { display: block; border-inline-start: 4px solid var(--piste); }
details.row > summary { cursor: pointer; list-style: none; }
details.row > summary::-webkit-details-marker { display: none; }
.name { font-weight: 700; overflow-wrap: anywhere; }
.name .lat { font-weight: 400; color: var(--dim); direction: ltr; unicode-bidi: isolate; margin-inline-start: 8px; font-size: 14.5px; }
.badge { font-size: 12px; font-weight: 500; background: var(--piste); color: #fff; border-radius: 999px; padding: 1px 8px; margin-inline-start: 8px; white-space: nowrap; }
.two { font-size: 12px; background: var(--chip); border-radius: 999px; padding: 1px 8px; margin-inline-start: 6px; white-space: nowrap; }
.sub { grid-column: 1 / -1; font-size: 13.5px; color: var(--dim); direction: ltr; text-align: right; unicode-bidi: plaintext; overflow-wrap: anywhere; }
.km { font-variant-numeric: tabular-nums; text-align: end; white-space: nowrap; color: var(--glacier); font-weight: 700; }
.km small { display: block; font-weight: 400; color: var(--dim); font-size: 12.5px; }
.kids { display: flex; flex-direction: column; gap: 6px; margin-top: 10px; padding-inline-start: 10px; }
.kids .row { background: var(--snow); padding: 8px 12px; }
.more { font: inherit; padding: 10px; border-radius: 10px; border: 1px dashed var(--line); background: none; color: var(--glacier); cursor: pointer; }
.empty { color: var(--dim); padding: 30px 0; text-align: center; }
label.tiny { font-size: 14px; color: var(--dim); display: flex; gap: 6px; align-items: center; }
</style>
</head>
<body>
<main>
  <header style="display:flex;flex-direction:column;gap:10px">
    <h1>קבוצות אתרי הסקי</h1>
    <p class="lede">כל אתרי הגלישה בעולם, מאורגנים בשלוש רמות: קבוצה גאוגרפית (יקום), יעד (אתר גדול והקטנים ששייכים אליו), ואתר (כל מה שמחובר ברכבלים ובמסלולים הוא אתר אחד).</p>
    <div class="nums" id="nums"></div>
  </header>
  <div class="bar">
    <input id="q" type="search" placeholder="חיפוש: Courchevel, גלטור, Dolomiti Superski…" autocomplete="off">
    <div class="chips" id="chips"></div>
    <label class="tiny"><input type="checkbox" id="tiny"> להציג גם מעליות כפר קטנות (פחות מ-1 ק״מ)</label>
  </div>
  <section id="view"><p class="empty">טוען…</p></section>
</main>
<script>
const $ = s => document.querySelector(s);
const esc = s => String(s).replace(/[&<>"]/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c]));
const fold = s => s.toLowerCase().normalize('NFD').replace(/[̀-ͯ]/g, '').replace(/ß/g, 'ss').replace(/ø/g, 'o').replace(/æ/g, 'ae').replace(/ł/g, 'l');
let G = [], S = new Map(), ROWS = [], META = {}, group = '', shown = 150;

function rowOf(d, s) {
  const mem = d ? d.m.map(i => S.get(i)).filter(Boolean) : [s];
  const km = mem.reduce((a, m) => a + m.k, 0), lifts = mem.reduce((a, m) => a + m.n, 0);
  const names = [];
  for (const m of mem) names.push(m.t, m.h || '', ...(m.a || []), ...(m.l || []), ...(m.p || []));
  const groups = d ? d.g : s.g;
  return { d, s: mem[0], mem, km, lifts, groups, t: d ? d.t : s.t, h: (d ? d.h : s.h) || '', key: fold([d ? d.t : '', d ? d.h || '' : '', ...names].join(' ')) };
}
function subOf(r, words) {
  let n = [];
  if (r.d) { n = r.mem.map(m => m.t); for (const m of r.mem) n.push(...(m.a || [])); }
  else n = [...(r.s.a || []), ...(r.s.l || []), ...(r.s.p || [])];
  n = [...new Set(n.filter(x => x && x !== r.t))];
  if (words.length) { const hit = n.filter(x => words.some(w => fold(x).includes(w))); n = [...new Set([...hit, ...n])]; }
  return n.slice(0, 8).join(', ');
}
function siteHtml(m, words) {
  const r = rowOf(null, m);
  return `<div class="row"><div class="name">${esc(m.h || m.t)}${m.h ? `<span class="lat">${esc(m.t)}</span>` : ''}${m.g.length > 1 ? `<span class="two">${m.g.map(g => esc((G.find(x => x.id === g) || {}).he || g)).join(' + ')}</span>` : ''}</div>
  <div class="km">${m.k >= 0.5 ? Math.round(m.k) + ' ק״מ' : '—'}<small>${m.n ? m.n + ' רכבלים' : ''}</small></div><div class="sub">${esc(subOf(r, words))}</div></div>`;
}
function rowHtml(r, words) {
  if (!r.d) return siteHtml(r.s, words);
  return `<details class="row"><summary><div class="name">${esc(r.h || r.t)}${r.h ? `<span class="lat">${esc(r.t)}</span>` : ''}<span class="badge">יעד · ${r.mem.length} אתרים</span></div>
  <div class="km">${Math.round(r.km)} ק״מ<small>${r.lifts} רכבלים</small></div><div class="sub">${esc(subOf(r, words))}</div></summary>
  <div class="kids">${r.mem.map(m => siteHtml(m, words)).join('')}</div></details>`;
}
function render() {
  const q = $('#q').value.trim(), words = fold(q).split(/[\s,\/-]+/).filter(Boolean), tiny = $('#tiny').checked;
  document.querySelectorAll('#chips button').forEach(b => b.setAttribute('aria-pressed', b.dataset.g === group));
  const v = $('#view');
  if (!group && !words.length) {
    v.innerHTML = `<div class="groups">${G.map(g => `<button class="g" data-g="${g.id}"><h2>${esc(g.he)}</h2>
      <div class="c">${g.rows20 + g.rows5} יעדים ואתרים של 5 ק״מ ומעלה · ${g.small} קטנים</div><div class="t">${esc(g.top.join(' · '))}</div></button>`).join('')}</div>`;
    v.querySelectorAll('.g').forEach(b => b.onclick = () => go(b.dataset.g));
    return;
  }
  let list = ROWS.filter(r => (!group || r.groups.includes(group)) && words.every(w => r.key.includes(w)));
  if (!words.length && !tiny) list = list.filter(r => r.km >= 1 || r.lifts >= 2);
  const g = G.find(x => x.id === group);
  v.innerHTML = `<div class="head"><h2>${esc(g ? g.he : 'כל העולם')}</h2><span>${list.length.toLocaleString()} שורות · הגדולים קודם</span></div>
    <div class="rows" style="margin-top:12px">${list.slice(0, shown).map(r => rowHtml(r, words)).join('') || '<p class="empty">לא נמצא אתר כזה.</p>'}
    ${list.length > shown ? `<button class="more" id="more">להציג עוד ${Math.min(150, list.length - shown)}</button>` : ''}</div>`;
  const more = $('#more'); if (more) more.onclick = () => { shown += 150; render(); };
}
function go(g) { group = g; shown = 150; try { history.replaceState(null, '', '#' + (g || 'all')); } catch (e) { location.hash = g || 'all'; } render(); window.scrollTo(0, 0); }
fetch('data.json').then(r => r.json()).then(data => {
  const D = [];
  for (const x of data) { if (x.y === 'g') G.push(x); else if (x.y === 's') S.set(x.i, x); else if (x.y === 'd') D.push(x); else META = x; }
  const inDest = new Set();
  for (const d of D) { const r = rowOf(d, null); if (r.mem.length > 1) { ROWS.push(r); r.mem.forEach(m => inDest.add(m.i)); } }
  for (const s of S.values()) if (!inDest.has(s.i)) ROWS.push(rowOf(null, s));
  ROWS.sort((a, b) => b.km - a.km);
  for (const g of G) { const mine = ROWS.filter(r => r.groups.includes(g.id)); g.rows20 = mine.filter(r => r.km >= 20).length; g.rows5 = mine.filter(r => r.km >= 5 && r.km < 20).length; g.small = mine.filter(r => r.km < 5).length; g.top = mine.slice(0, 5).map(r => r.t); }
  $('#nums').innerHTML = `<span><b>${META.raw.toLocaleString()}</b>רשומות גולמיות</span><span><b>${S.size.toLocaleString()}</b>אתרים מאוחדים</span><span><b>${D.length}</b>יעדים</span><span><b>${ROWS.filter(r => r.km >= 5).length.toLocaleString()}</b>שורות של 5 ק״מ ומעלה</span><span><b>${G.length}</b>קבוצות</span>`;
  $('#chips').innerHTML = `<button data-g="">כל הקבוצות</button>` + G.map(g => `<button data-g="${g.id}">${esc(g.he)}</button>`).join('');
  document.querySelectorAll('#chips button').forEach(b => b.onclick = () => go(b.dataset.g));
  const h = location.hash.slice(1); if (G.some(g => g.id === h)) group = h;
  render();
}).catch(e => { $('#view').innerHTML = '<p class="empty">הנתונים לא נטענו: ' + esc(e.message) + '</p>'; });
$('#q').addEventListener('input', () => { shown = 150; render(); });
$('#tiny').addEventListener('change', render);
window.addEventListener('hashchange', () => { const h = location.hash.slice(1); group = G.some(g => g.id === h) ? h : ''; render(); });
</script>
</body>
</html>
'''


def main():
    d = json.load(open(os.path.join(OUTD, 'resort_groups.json'), encoding='utf-8'))
    out = os.path.join(OUTD, 'page')
    os.makedirs(out, exist_ok=True)
    recs = [{'y': 'm', 'raw': 12359}]
    for g in d['groups']:
        recs.append({'y': 'g', 'id': g['id'], 'he': g['he'], 'en': g['en']})
    for x in d['dests']:
        recs.append({'y': 'd', 'i': x['id'], 't': x['title'], 'h': x.get('he') or '', 'm': x['members'], 'g': x['groups']})
    for r in d['sites']:
        s = {'y': 's', 'i': r['id'], 't': r['title'], 'k': r['km'], 'n': r['lifts'], 'g': r['groups']}
        if r.get('he'): s['h'] = r['he']
        if r['alias']: s['a'] = r['alias'][:10]
        if r['locs']: s['l'] = r['locs'][:4]
        if r['passes']: s['p'] = r['passes']
        recs.append(s)
    with open(os.path.join(out, 'data.json'), 'w', encoding='utf-8') as fh:
        fh.write('[\n' + ',\n'.join(json.dumps(r, ensure_ascii=False, separators=(',', ':')) for r in recs) + '\n]\n')
    with open(os.path.join(out, 'index.html'), 'w', encoding='utf-8') as fh:
        fh.write(HTML)
    print('page', out, os.path.getsize(os.path.join(out, 'data.json')), 'bytes of data')


if __name__ == '__main__':
    main()
