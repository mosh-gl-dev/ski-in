"""The owner's view of the server (spec 12, "תצוגת המנהל: מבט חי", and the map changes queue page, "תור שינויי
מפה", whose data and decisions are in skiin/mapqueue.py): one admin, a password and a one-time code
from an authenticator app (TOTP, RFC 6238), 12 hours idle before a new sign-in, 15 minutes of block after 5 failures.

    python -I -X utf8 v2/server/server.py admin-setup      prints ADMIN_PASSWORD_HASH and ADMIN_TOTP_SECRET
"""
import base64
import hashlib
import hmac
import os
import secrets
import struct
import threading
import time

IDLE_MS = 12 * 3600_000
TRIES = 5
BLOCK_MS = 15 * 60_000
PBKDF2_ITER = 200_000


def hash_password(pw, salt=None, it=PBKDF2_ITER):
    salt = salt or secrets.token_hex(16)
    h = hashlib.pbkdf2_hmac('sha256', pw.encode('utf-8'), salt.encode('ascii'), it).hex()
    return 'pbkdf2$%d$%s$%s' % (it, salt, h)


def check_password(pw, stored):
    try:
        kind, it, salt, h = stored.split('$')
    except (AttributeError, ValueError):
        return False
    return kind == 'pbkdf2' and hmac.compare_digest(hash_password(pw, salt, int(it)).split('$')[3], h)


def totp(secret_b32, t=None, step=30, digits=6):
    key = base64.b32decode(secret_b32.upper() + '=' * (-len(secret_b32) % 8))
    c = int((time.time() if t is None else t) // step)
    d = hmac.new(key, struct.pack('>Q', c), hashlib.sha1).digest()
    o = d[-1] & 15
    return '%0*d' % (digits, (struct.unpack('>I', d[o:o + 4])[0] & 0x7FFFFFFF) % 10 ** digits)


def check_totp(secret_b32, code, t=None):
    t = time.time() if t is None else t
    code = str(code or '').strip()
    return any(hmac.compare_digest(totp(secret_b32, t + k * 30), code) for k in (-1, 0, 1))


class Admin:
    def __init__(self, pw_hash=None, totp_secret=None, clock=None):
        self.pw_hash = pw_hash if pw_hash is not None else os.environ.get('ADMIN_PASSWORD_HASH', '')
        self.secret = totp_secret if totp_secret is not None else os.environ.get('ADMIN_TOTP_SECRET', '')
        self.clock = clock or (lambda: int(time.time() * 1000))
        self.sessions = {}            # cookie -> last use
        self.fails, self.blocked_until = 0, 0
        self.lock = threading.Lock()

    @property
    def configured(self):
        return bool(self.pw_hash and self.secret)

    def login(self, pw, code):
        """-> (cookie or None, Hebrew error or None)."""
        now = self.clock()
        with self.lock:
            if not self.configured:
                return None, 'תצוגת המנהל לא הוגדרה בשרת'
            if now < self.blocked_until:
                return None, 'יותר מדי ניסיונות. נסה שוב בעוד 15 דקות'
            if check_password(pw or '', self.pw_hash) and check_totp(self.secret, code, now / 1000):
                self.fails = 0
                c = secrets.token_urlsafe(32)
                self.sessions[c] = now
                return c, None
            self.fails += 1
            if self.fails >= TRIES:
                self.fails, self.blocked_until = 0, now + BLOCK_MS
                return None, 'יותר מדי ניסיונות. נסה שוב בעוד 15 דקות'
            return None, 'הסיסמה או הקוד שגויים'

    def check(self, cookie):
        now = self.clock()
        with self.lock:
            t = self.sessions.get(cookie or '')
            if t is None or now - t > IDLE_MS:
                self.sessions.pop(cookie or '', None)
                return False
            self.sessions[cookie] = now
            return True

    def logout(self, cookie):
        with self.lock:
            self.sessions.pop(cookie or '', None)


def setup():
    import getpass
    pw = getpass.getpass('admin password: ')
    if len(pw) < 10:
        raise SystemExit('at least 10 characters')
    secret = base64.b32encode(secrets.token_bytes(20)).decode('ascii').rstrip('=')
    print('ADMIN_PASSWORD_HASH=%s' % hash_password(pw))
    print('ADMIN_TOTP_SECRET=%s' % secret)
    print('authenticator app: otpauth://totp/Ski-In%%20admin?secret=%s&issuer=Ski-In' % secret)


LOGIN_HTML = """<!doctype html><html lang="he" dir="rtl"><head><meta charset="utf-8"><title>סקי-אין · מנהל</title>
<meta name="robots" content="noindex"><style>
body{font:16px system-ui,sans-serif;background:#0d1b2a;color:#e8eef5;display:grid;place-items:center;height:100vh;margin:0}
form{background:#16283b;padding:28px;border-radius:14px;width:300px;display:grid;gap:12px}
input,button{font:inherit;padding:10px;border-radius:8px;border:1px solid #2c4560;background:#0d1b2a;color:inherit}
button{background:#3d8bfd;border:0;font-weight:600;cursor:pointer}.e{color:#ff8a80;min-height:1.2em}
</style></head><body><form method="post" action="/admin/login"><h2>סקי-אין · מנהל</h2>
<input name="pw" type="password" placeholder="סיסמה" autocomplete="current-password" required>
<input name="code" inputmode="numeric" placeholder="קוד חד-פעמי" autocomplete="one-time-code" required>
<div class="e">%ERR%</div><button>כניסה</button></form></body></html>"""

LIVE_HTML = """<!doctype html><html lang="he" dir="rtl"><head><meta charset="utf-8"><title>סקי-אין · מבט חי</title>
<meta name="robots" content="noindex"><style>
body{font:15px system-ui,sans-serif;background:#0d1b2a;color:#e8eef5;margin:0}
header{display:flex;gap:18px;align-items:center;padding:12px 20px;background:#16283b}
header b{font-size:18px}header a{color:#9fc3ff}header .sp{flex:1}
.sum{display:flex;gap:12px;padding:14px 20px}.sum div{background:#16283b;border-radius:10px;padding:10px 16px}
.sum span{display:block;font-size:24px;font-weight:700}
#upd{padding:0 20px;color:#9fb3c8}#upd.warn{color:#ffb74d}
#bar{display:none;background:#b3261e;color:#fff;padding:8px 20px;cursor:pointer;font-weight:600}
#health{padding:0 20px 24px;max-width:640px}.tag{padding:2px 10px;border-radius:8px}
.tag.ok{background:#1b5e20}.tag.slow{background:#8d6e00}.tag.fault{background:#b3261e}
main{display:grid;grid-template-columns:420px 1fr;gap:16px;padding:16px 20px}
input{font:inherit;padding:8px;border-radius:8px;border:1px solid #2c4560;background:#0d1b2a;color:inherit;width:100%;box-sizing:border-box}
table{width:100%;border-collapse:collapse;margin-top:8px}td,th{padding:6px;text-align:right;border-bottom:1px solid #22384f}
tr.s{cursor:pointer}tr.s:hover,tr.on{background:#1d3450}
#map{background:#16283b;border-radius:12px;min-height:520px;position:relative}
svg{width:100%;height:520px}.empty{position:absolute;inset:0;display:grid;place-items:center;color:#9fb3c8}
#bub{position:absolute;background:#0d1b2a;border:1px solid #2c4560;padding:6px 10px;border-radius:8px;display:none}
.bars{display:flex;gap:3px;align-items:flex-end;height:80px;padding:10px}.bars div{background:#3d8bfd;flex:1;position:relative}
</style></head><body>
<header><b>סקי-אין · מבט חי</b><a href="/admin/queue" id="qmenu">שינויי מפה</a><a href="/admin/hours">שעות סגירה</a><a href="/admin/content">תוכן מגולשים</a><span class="sp"></span><a href="/admin/logout">יציאה</a></header>
<div id="bar"></div>
<div class="sum"><div>אתרים פעילים<span id="s1">–</span></div><div>גולשים עכשיו<span id="s2">–</span></div>
<div>קבוצות פעילות<span id="s3">–</span></div><div>חשבונות<span id="s4">–</span></div></div>
<div id="upd">טוען…</div>
<main><section><input id="q" maxlength="40" placeholder="חיפוש אתר"><table><thead><tr><th>אתר</th><th>מדינה</th>
<th>עכשיו</th><th>נקודות</th><th>מזג האוויר עכשיו</th></tr></thead><tbody id="rows"></tbody></table></section>
<section><div id="map"><div class="empty" id="empty">בחרו אתר מהרשימה</div><svg id="svg"></svg><div id="bub"></div></div>
<div class="bars" id="bars"></div><a id="qlink" style="display:none;color:#9fc3ff">שינויים ממתינים באתר הזה</a> <a id="hlink" style="display:none;color:#9fc3ff">שעות סגירה באתר הזה</a></section></main>
<section id="health"><b>בריאות המערכת</b><table><tbody id="hrows"></tbody></table></section>
<script>
const W={lift:'ברכבל',ski:'גולש',stand:'עומד',walk:'הולך',eat:'במסעדה',unknown:'לא ידוע'};
let live=null,sel=null,last=0;
const $=id=>document.getElementById(id);
function esc(s){return String(s).replace(/[&<>"]/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c]))}
async function get(u){const r=await fetch(u,{credentials:'same-origin'});if(r.status==401){location.href='/admin';throw 0}return r.json()}
function sky(c){return c==null?'':c==0?'בהיר':c<=2?'מעונן חלקית':c==3?'מעונן':c<=48?'ערפל':c<=67?'גשם':c<=77?'שלג':
 c<=82?'ממטרים':c<=86?'שלג':'סופת רעמים'}
function wx(w){if(!w||(w.temp_c==null&&w.code==null))return '–';const old=live.t-w.t>108e5;
 return `<span${old?' style="opacity:.45"':''}>${w.temp_c==null?'':'<span dir="ltr">'+Number(w.temp_c)+'°</span> '}${sky(w.code)}</span>`}
function hm(t){const d=new Date(t);return String(d.getHours()).padStart(2,'0')+':'+String(d.getMinutes()).padStart(2,'0')}
function health(){const h=live.health||[];$('hrows').innerHTML=h.map(m=>`<tr><td>${esc(m.name)}</td>
 <td><span class="tag ${esc(m.state)}">${esc(m.label)}</span></td>
 <td>${m.last?'הבאה אחרונה '+hm(m.last):''}${m.note?' · '+esc(m.note):''}</td></tr>`).join('');
 const f=h.filter(m=>m.state=='fault'),b=$('bar');b.style.display=f.length?'block':'none';
 b.textContent=f.map(m=>`תקלה: ${m.name} מאז ${hm(m.since)}`).join(' · ')}
function rows(){const q=$('q').value.trim().toLowerCase();$('rows').innerHTML=(live?live.sites:[]).filter(s=>!q||
 (s.name+' '+(s.name_he||'')).toLowerCase().includes(q)).map(s=>`<tr class="s${s.id==sel?' on':''}" data-id="${s.id}">
 <td>${esc(s.name_he||s.name)}</td><td>${esc(s.country)}</td><td>${s.now}</td><td>${s.points}</td><td>${wx(s.weather)}</td></tr>`).join('')||
 '<tr><td colspan=5>אין גולשים עכשיו</td></tr>';document.querySelectorAll('tr.s').forEach(r=>r.onclick=()=>{sel=r.dataset.id;rows();site()})}
async function tick(){try{live=await get('/admin/api/live');last=Date.now();const m=live.summary;
 $('s1').textContent=m.sites;$('s2').textContent=m.skiers;$('s3').textContent=m.groups;$('s4').textContent=m.accounts;rows();health();
 if(sel)site()}catch(e){}
 try{const q=await get('/admin/api/queue?tab=pending');$('qmenu').textContent='שינויי מפה ('+q.counts.pending+')'}catch(e){}}
async function site(){const ql=$('qlink');ql.href='/admin/queue?site='+sel;$('hlink').href='/admin/hours?site='+sel;$('hlink').style.display='inline';
 get('/admin/api/queue?tab=pending&site='+sel).then(q=>{const n=q.counts.pending;ql.textContent=`${n} שינויים ממתינים באתר הזה`;
  ql.style.display=n?'inline':'none'}).catch(()=>{});
 const d=await get('/admin/api/site/'+sel);const svg=$('svg');let xs=[],ys=[];
 d.outline.forEach(p=>p.forEach(([x,y])=>{xs.push(x);ys.push(y)}));d.points.forEach(p=>{xs.push(p.e);ys.push(p.n)});
 if(!xs.length){xs=[-1000,1000];ys=[-1000,1000]}
 const x0=Math.min(...xs)-300,x1=Math.max(...xs)+300,y0=Math.min(...ys)-300,y1=Math.max(...ys)+300;
 svg.setAttribute('viewBox',`${x0} ${-y1} ${x1-x0} ${y1-y0}`);const r=(x1-x0)/140;
 svg.innerHTML=d.outline.map(p=>`<polygon points="${p.map(([x,y])=>x+','+(-y)).join(' ')}" fill="#1d3450" stroke="#3d6a99" stroke-width="${r/3}"/>`).join('')+
 d.points.map((p,i)=>`<circle cx="${p.e}" cy="${-p.n}" r="${r}" fill="#ffd54f" opacity="${p.age_s>120?.35:1}" data-i="${i}"/>`).join('');
 $('empty').style.display=d.points.length?'none':'grid';
 $('empty').textContent=d.now?`${d.now} גולשים באתר, אין נקודות להצגה`:'אין גולשים עכשיו';
 svg.querySelectorAll('circle').forEach(c=>c.onclick=ev=>{const p=d.points[c.dataset.i];const b=$('bub');
  b.textContent=`${W[p.doing]||''} · לפני ${p.age_s} שניות`;b.style.display='block';b.style.left=ev.offsetX+'px';b.style.top=ev.offsetY+'px'});
 let h='';for(let k=0;k<24;k++){const n=d.hours[k]||0;h+=`<div title="${k}:00 · ${n}" style="height:${4+n*4}px"></div>`}$('bars').innerHTML=h}
setInterval(()=>{const s=Math.round((Date.now()-last)/1000);$('upd').textContent=last?(s>90?'הנתונים אינם מתעדכנים':
 `עודכן לפני ${s} שניות`):'טוען…';$('upd').className=s>90&&last?'warn':''},1000);
$('q').oninput=rows;$('bar').onclick=()=>$('health').scrollIntoView();tick();setInterval(tick,30000);
</script></body></html>"""

# The map changes queue (spec 12, "תצוגת המנהל: תור שינויי מפה"); its data and decisions are in skiin/mapqueue.py.
QUEUE_HTML = """<!doctype html><html lang="he" dir="rtl"><head><meta charset="utf-8"><title>סקי-אין · שינויי מפה</title>
<meta name="robots" content="noindex"><style>
body{font:15px system-ui,sans-serif;background:#0d1b2a;color:#e8eef5;margin:0}
header{display:flex;gap:18px;align-items:center;padding:12px 20px;background:#16283b}
header b{font-size:18px}header a{color:#9fc3ff}header a.on{color:#fff;font-weight:700;text-decoration:none}header .sp{flex:1}
.bar{display:flex;gap:10px;align-items:center;padding:12px 20px;flex-wrap:wrap}
.tab{background:#16283b;border:1px solid #2c4560;color:inherit;border-radius:8px;padding:7px 14px;cursor:pointer;font:inherit}
.tab.on{background:#3d8bfd;border-color:#3d8bfd}
select,input,textarea{font:inherit;padding:7px;border-radius:8px;border:1px solid #2c4560;background:#0d1b2a;color:inherit}
main{display:grid;grid-template-columns:minmax(380px,40%) 1fr;gap:16px;padding:0 20px 20px}
.row{background:#16283b;border-radius:10px;padding:10px 12px;margin-bottom:8px;cursor:pointer;display:grid;gap:3px}
.row:hover,.row.on{background:#1d3450}.row .t{display:flex;gap:8px;align-items:center;flex-wrap:wrap}
.muted{color:#9fb3c8;font-size:13px}.skel{height:54px;background:#16283b;border-radius:10px;margin-bottom:8px;opacity:.6}
.tag{border-radius:6px;padding:1px 8px;font-size:13px;background:#2c4560}.tag.ok{background:#1f6f43}.tag.warn{background:#8a5a00}
.tag.pub{background:#2d5d9f}.tag.rej{background:#6b2b2b}.tag.wait{background:#3a4a5c}.tag.lock{background:#4a3a6b}
#det{background:#16283b;border-radius:12px;padding:16px;min-height:300px}
.card{background:#0f2133;border-radius:10px;padding:10px 12px;margin-top:10px}.card h4{margin:0 0 6px}
svg{width:100%;height:440px;background:#0f2133;border-radius:10px}
.bars{display:flex;gap:3px;align-items:flex-end;height:70px}.bars div{background:#ffd54f;flex:1;min-width:6px}
button{font:inherit;padding:7px 14px;border-radius:8px;border:1px solid #2c4560;background:#22384f;color:inherit;cursor:pointer}
button.main{background:#3d8bfd;border-color:#3d8bfd;font-weight:600}button:disabled{opacity:.4;cursor:default}
.acts{display:flex;gap:8px;flex-wrap:wrap;align-items:center;margin-top:12px}.box{border:1px solid #2c4560;border-radius:10px;padding:10px;margin-top:8px;display:grid;gap:8px}
#msg{color:#ff8a80;min-height:1.2em;margin-top:8px}#newev{display:none;background:#8a5a00;border-radius:8px;padding:6px 10px;margin-bottom:8px}
.cb{display:inline-flex;gap:4px;align-items:center}.col{border:2px solid transparent}.col.sug{border-color:#ffd54f}.col.on{background:#3d8bfd}
#bub{position:fixed;background:#0d1b2a;border:1px solid #2c4560;padding:4px 8px;border-radius:8px;display:none}
</style></head><body>
<header><b>סקי-אין · שינויי מפה</b><a href="/admin">מבט חי</a><a class="on" href="/admin/queue">שינויי מפה</a><a href="/admin/hours">שעות סגירה</a><a href="/admin/content">תוכן מגולשים</a><span class="sp"></span><a href="/admin/logout">יציאה</a></header>
<div class="bar"><button class="tab" data-t="pending">ממתינים <span id="c_pending"></span></button>
<button class="tab" data-t="published">פורסמו <span id="c_published"></span></button>
<button class="tab" data-t="rejected">נדחו <span id="c_rejected"></span></button>
<select id="fsite"><option value="">כל האתרים</option></select><select id="fkind"><option value="">כל הסוגים</option></select></div>
<main><section id="list"></section><section><div id="newev">התקבלו ראיות חדשות <button id="refresh">רענן</button></div><div id="det" style="display:none"></div></section></main>
<div id="bub"></div>
<script>
const $=id=>document.getElementById(id);const P=new URLSearchParams(location.search);
let tab='pending',site=P.get('site')||'',kind='',list=null,sel=null,selUpd=null,det=null,view='after',showSeg=true,colour=null,armed='';
function esc(s){return String(s==null?'':s).replace(/[&<>"]/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c]))}
async function api(u,body){const o=body?{method:'POST',credentials:'same-origin',headers:{'Content-Type':'application/json'},
 body:JSON.stringify(body)}:{credentials:'same-origin'};const r=await fetch(u,o);if(r.status==401){location.href='/admin';throw 0}
 const j=await r.json();if(!r.ok)throw j;return j}
function age(h){return h<24?`לפני ${h} שעות`:`לפני ${Math.floor(h/24)} ימים`}
function dt(ms){const d=new Date(ms);return d.toLocaleDateString('he-IL')}
async function loadList(keep){let done=false;if(!list)$('list').innerHTML='<div class="skel"></div>'.repeat(5);
 const to=setTimeout(()=>{if(!done)$('list').innerHTML='<p>לא הצלחנו לטעון</p><button onclick="loadList()">נסה שוב</button>'},3000);
 try{list=await api(`/admin/api/queue?tab=${tab}&site=${site}&kind=${kind}`);done=true;clearTimeout(to)}catch(e){done=true;clearTimeout(to);
  $('list').innerHTML='<p>לא הצלחנו לטעון</p><button onclick="loadList()">נסה שוב</button>';return}
 for(const t of ['pending','published','rejected'])$('c_'+t).textContent=list.counts[t];
 document.querySelectorAll('.tab').forEach(b=>b.classList.toggle('on',b.dataset.t==tab));
 if($('fsite').options.length<2){list.sites.forEach(s=>$('fsite').add(new Option(s.he,s.id)));$('fsite').value=site;
  list.filters.forEach(f=>$('fkind').add(new Option(f.he,f.key)))}
 const it=list.items;if(!it.length){$('list').innerHTML=tab=='pending'?'<p>אין שינויים שממתינים</p>':'<p>אין פריטים</p>';$('det').style.display='none';return}
 $('list').innerHTML=it.map(r=>`<div class="row${r.id==sel?' on':''}" data-id="${r.id}"><div class="t"><b>${esc(r.kind_he)}</b>
  <span>${esc(r.element)}</span><span class="tag ${r.tag_class}">${esc(r.tag)}</span>${r.locked_until?`<span class="tag lock">נעול עד ${dt(r.locked_until)}</span>`:''}</div>
  <div class="muted">${esc(r.site_he)} · ${esc(r.summary)} · ${age(r.age_h)}</div></div>`).join('');
 document.querySelectorAll('.row').forEach(e=>e.onclick=()=>{sel=e.dataset.id;loadDetail()});
 const cur=it.find(r=>r.id==sel);if(cur&&selUpd&&cur.updated!=selUpd)$('newev').style.display='block';
 if(keep===true&&!cur&&it.length){sel=it[0].id;loadDetail()}}
async function loadDetail(){$('newev').style.display='none';$('msg')&&($('msg').textContent='');armed='';colour=null;
 document.querySelectorAll('.row').forEach(e=>e.classList.toggle('on',e.dataset.id==sel));
 try{det=await api('/admin/api/queue/'+sel)}catch(e){return}selUpd=det.updated;render()}
function line(p){return p.map(([x,y])=>x+','+(-y)).join(' ')}
function drawMap(){const g=det.geo;if(!g)return '<p class="muted">אין מפה לאתר</p>';let xs=[],ys=[];
 g.outline.forEach(p=>p.forEach(([x,y])=>{xs.push(x);ys.push(y)}));const el=view=='before'?g.before:g.after;
 [g.before,g.after].forEach(o=>{o.lines.forEach(l=>l.forEach(([x,y])=>{xs.push(x);ys.push(y)}));o.points.forEach(([x,y])=>{xs.push(x);ys.push(y)})});
 if(!xs.length){xs=[-2000,2000];ys=[-2000,2000]}const x0=Math.min(...xs)-200,x1=Math.max(...xs)+200,y0=Math.min(...ys)-200,y1=Math.max(...ys)+200;
 const w=(x1-x0)/400;let s=`<svg viewBox="${x0} ${-y1} ${x1-x0} ${y1-y0}">`;
 s+=g.outline.map(p=>`<polygon points="${line(p)}" fill="#16283b" stroke="#3d6a99" stroke-width="${w}"/>`).join('');
 s+=g.runs.map(l=>`<polyline points="${line(l)}" fill="none" stroke="#5b6f86" stroke-width="${w}"/>`).join('');
 s+=g.lifts.map(l=>`<polyline points="${line(l)}" fill="none" stroke="#9fb3c8" stroke-width="${w*1.4}"/>`).join('');
 if(showSeg)s+=det.segments.map((sg,i)=>`<polyline class="sg" data-i="${i}" points="${line(sg.p)}" fill="none" stroke="#ffd54f" stroke-opacity=".7" stroke-width="${w*2}"/>`).join('');
 const gone=view=='after'&&!el.lines.length&&!el.points.length;const o=gone?g.before:el;const c=gone?'#ff5252':(view=='before'?'#3d8bfd':'#ff9100');
 s+=o.lines.map(l=>`<polyline points="${line(l)}" fill="none" stroke="${c}" stroke-width="${w*4}"${gone?` stroke-dasharray="${w*8}"`:''}/>`).join('');
 s+=o.points.map(([x,y])=>`<circle cx="${x}" cy="${-y}" r="${w*8}" fill="${c}"/>`).join('');return s+'</svg>'}
function render(){const d=det;$('det').style.display='block';const c=d.can;let h=`<h3>${esc(d.kind_he)} · ${esc(d.element)}</h3>
 <div class="t"><span class="tag ${d.tag_class}">${esc(d.tag)}</span> <span class="muted">${esc(d.site_he)} · ${age(d.age_h)}</span>
 ${d.locked_until?` <span class="tag lock">נעול עד ${dt(d.locked_until)}</span>`:''}</div>
 <p><b>למה זה כאן:</b> ${esc(d.why)}</p>`;
 if(d.others.length)h+=`<p>יש עוד פריט על הרכיב הזה: ${d.others.map(o=>`<a href="#" data-go="${o.id}" style="color:#9fc3ff">${esc(o.kind_he)}</a>`).join(', ')}</p>`;
 if(d.status=='published'&&d.by=='rules'&&d.decided_local)h+=`<p>השינוי פורסם לבד בשעה ${d.decided_local.slice(11)}</p>`;
 if(d.reason)h+=`<p class="muted">סיבה: ${esc(d.reason)}</p>`;
 if(d.state)h+=`<p class="muted">מצב: ${esc({open:'פתוח',closed_today:'סגור היום',closed:'סגור'}[d.state.state]||d.state.state)}${d.state.by=='admin'?' (ידני)':''}</p>`;
 h+=`<div class="acts"><span class="cb"><input type="radio" name="v" id="vb"${view=='before'?' checked':''}><label for="vb">לפני</label></span>
 <span class="cb"><input type="radio" name="v" id="va"${view=='after'?' checked':''}><label for="va">אחרי</label></span>
 ${d.segments.length?`<span class="cb"><input type="checkbox" id="vs"${showSeg?' checked':''}><label for="vs">מקטעים</label></span>`:''}</div>${drawMap()}`;
 const days=Object.keys(d.per_day);if(days.length||d.segments.length){const mx=Math.max(1,...Object.values(d.per_day));
  h+=`<div class="card"><h4>מקטעים</h4>${d.evidence.segments!=null?d.evidence.segments:d.segments.length} מקטעים ב-${days.length} ימים
  <div class="bars">${days.map(k=>`<div title="${k} · ${d.per_day[k]}" style="height:${4+60*d.per_day[k]/mx}px"></div>`).join('')}</div></div>`}
 if(d.answers.length)h+=`<div class="card"><h4>תשובות</h4>${d.answers.map(q=>`<p>${esc(q.text)} <span class="muted">${esc(q.day)}</span><br>
  ${q.answers.map(a=>`${esc(a.he)}: ${a.count} (משקל ${a.weight})`).join(' · ')||'אין תשובות'}<br>משקל כולל ${q.total}, ${q.pct}%</p>`).join('')}</div>`;
 if(d.proposals.length)h+=`<div class="card"><h4>הצעות של גולשים</h4>${d.proposals.map(p=>`<p><b>${esc(p.who)}</b> <span class="muted">${esc(p.date)}</span><br>${esc(p.say)}</p>`).join('')}</div>`;
 h+='<div class="acts">';
 if(d.kind=='new_run'&&c.includes('approve'))h+=`<span>צבע:</span>${['blue','red','black'].map(k=>`<button class="col${k==d.suggested_color?' sug':''}" data-col="${k}">${{blue:'כחול',red:'אדום',black:'שחור'}[k]}</button>`).join('')}${d.suggested_color?'<span class="muted">מסומן: הצעה לפי שיפוע</span>':''}<br>`;
 if(c.includes('approve'))h+=`<span class="cb"><input type="checkbox" id="now"><label for="now">פרסם עכשיו</label></span><button id="b_approve" class="${d.status=='ready'?'main':''}">אשר</button>`;
 if(c.includes('fix'))h+=`<button id="b_fix">אשר עם תיקון</button>`;if(c.includes('unapprove'))h+=`<button id="b_unapprove">בטל אישור</button>`;
 if(c.includes('reject'))h+=`<select id="reason"><option value="">סיבה…</option>${list.reasons.map(r=>`<option value="${r.key}">${esc(r.he)}</option>`).join('')}</select>
  <input id="rtext" maxlength="200" placeholder="פירוט" style="display:none"><button id="b_reject">דחה</button>`;
 if(c.includes('ask'))h+=`<button id="b_ask">שאל גולשים</button>`;
 if(c.includes('lock'))h+=`<button id="b_lock">${d.locked_until?'שחרר נעילה':'נעל ל-90 ימים'}</button>`;
 if(c.includes('undo'))h+=`<span class="cb"><input type="checkbox" id="unow"><label for="unow">פרסם עכשיו</label></span><button id="b_undo">בטל שינוי</button>`;
 if(c.includes('reopen'))h+=`<button id="b_reopen">פתח מחדש</button>`;h+='</div>';
 if(c.includes('state'))h+=`<div class="box"><b>קבע מצב</b><div class="acts"><select id="st"><option value="open">פתוח</option><option value="closed_today">סגור היום</option>
  <option value="closed" selected>סגור</option></select><label>עד (שעון האתר) <input type="datetime-local" id="until" value="${d.state_default_local}" min="${d.now_local}"></label><button id="b_state">קבע מצב</button></div></div>`;
 if(c.includes('fix'))h+=`<div class="box" id="fixbox" style="display:none">${['name','new_run'].includes(d.kind)?'<label>שם <input id="fname" maxlength="40"></label>':''}
  ${['color','new_run'].includes(d.kind)?'<label>צבע <select id="fcol"><option value="">ללא שינוי</option><option value="blue">כחול</option><option value="red">אדום</option><option value="black">שחור</option></select></label>':''}
  ${['new_run','line','move'].includes(d.kind)?`<label>קו (שורה לכל נקודה: lat, lon)<textarea id="fline" rows="4">${esc((d.line||[]).map(p=>p.join(', ')).join('\\n'))}</textarea></label>`:''}<button id="b_fixsave" class="main">שמור ואשר</button></div>`;
 h+='<div id="msg"></div>';if(d.log.length)h+=`<div class="card"><h4>רישום</h4>${d.log.map(l=>`<div class="muted">${esc(l.t_local.replace('T',' '))} · ${esc(l.action)} · ${l.by=='admin'?'מנהל':'כללים'}</div>`).join('')}</div>`;
 $('det').innerHTML=h;wire()}
function wire(){const d=det,on=(id,f)=>{const e=$(id);if(e)e.onclick=f};
 $('vb').onchange=()=>{view='before';render()};$('va').onchange=()=>{view='after';render()};if($('vs'))$('vs').onchange=e=>{showSeg=e.target.checked;render()};
 document.querySelectorAll('[data-go]').forEach(a=>a.onclick=e=>{e.preventDefault();sel=a.dataset.go;loadDetail()});
 document.querySelectorAll('.sg').forEach(p=>p.onclick=ev=>{const b=$('bub');b.textContent=d.segments[p.dataset.i].d;b.style.display='block';
  b.style.left=ev.clientX+'px';b.style.top=ev.clientY+'px';setTimeout(()=>b.style.display='none',2500)});
 if($('b_approve')&&d.kind=='new_run')$('b_approve').disabled=!colour;
 document.querySelectorAll('[data-col]').forEach(b=>{b.classList.toggle('on',b.dataset.col==colour);b.onclick=()=>{colour=b.dataset.col;
  document.querySelectorAll('[data-col]').forEach(x=>x.classList.toggle('on',x.dataset.col==colour));$('b_approve').disabled=false}});
 if($('reason'))$('reason').onchange=()=>{$('rtext').style.display=$('reason').value=='other'?'inline':'none'};
 on('b_approve',()=>{if(d.status=='waiting'&&!confirm('הראיות חלקיות. לאשר בכל זאת?'))return;
  act('approve',{now:$('now').checked,fix:d.kind=='new_run'?{color:colour}:{}})});
 on('b_fix',()=>{$('fixbox').style.display='grid'});
 on('b_fixsave',()=>{const f={};if($('fname')&&$('fname').value.trim())f.name=$('fname').value.trim();if($('fcol')&&$('fcol').value)f.color=$('fcol').value;
  if(d.kind=='new_run'&&!f.color&&colour)f.color=colour;if($('fline')&&$('fline').value.trim())f.line=$('fline').value;
  if(d.status=='waiting'&&!confirm('הראיות חלקיות. לאשר בכל זאת?'))return;act('approve',{now:$('now')&&$('now').checked,fix:f})});
 on('b_unapprove',()=>act('unapprove',{}));on('b_ask',()=>act('ask',{}));on('b_reopen',()=>act('reopen',{}));
 on('b_reject',()=>{const r=$('reason').value;if(!r){$('msg').textContent='בחרו סיבה';return}
  if(d.status=='ready'&&armed!='reject'){armed='reject';$('msg').textContent='לחצו שוב על "דחה" לאישור';return}act('reject',{reason:r,text:$('rtext').value})});
 on('b_undo',()=>{if(armed!='undo'){armed='undo';$('msg').textContent='לחצו שוב על "בטל שינוי" לאישור';return}act('undo',{now:$('unow').checked})});
 on('b_lock',async()=>{try{await api('/admin/api/lock',{site:d.site,ref:d.ref,item:d.id});await loadList();loadDetail()}catch(e){$('msg').textContent='ההכרעה לא נשמרה. נסה שוב'}});
 on('b_state',async()=>{try{await api('/admin/api/state',{site:d.site,ref:d.ref,state:$('st').value,until_local:$('until').value,item:d.id});
  await loadList();loadDetail()}catch(e){$('msg').textContent=(e&&e.he)||'ההכרעה לא נשמרה. נסה שוב'}})}
async function act(a,body){body.shown=det.evidence;const ids=(list?list.items:[]).map(r=>r.id),i=ids.indexOf(sel);
 try{await api(`/admin/api/queue/${sel}/${a}`,body)}catch(e){$('msg').textContent=(e&&e.he)||'ההכרעה לא נשמרה. נסה שוב';return}
 await loadList();const nx=list.items;if(a=='ask'||a=='unapprove'||(a=='approve'&&tab=='pending'&&!body.now)){loadDetail();return}
 if(!nx.length){$('det').style.display='none';return}sel=(nx.find(r=>r.id==ids[i+1])||nx[Math.min(i,nx.length-1)]||nx[0]).id;loadDetail()}
document.querySelectorAll('.tab').forEach(b=>b.onclick=()=>{tab=b.dataset.t;sel=null;$('det').style.display='none';loadList(true)});
$('fsite').onchange=()=>{site=$('fsite').value;sel=null;loadList(true)};$('fkind').onchange=()=>{kind=$('fkind').value;sel=null;loadList(true)};
$('refresh').onclick=()=>loadDetail();loadList(true);setInterval(()=>loadList(),60000);
</script></body></html>"""

# Lift closing times per site (spec 04, decision 113); data and checks in skiin/hours.py. An empty field = unknown.
HOURS_HTML = """<!doctype html><html lang="he" dir="rtl"><head><meta charset="utf-8"><title>סקי-אין · שעות סגירה</title>
<meta name="robots" content="noindex"><style>
body{font:15px system-ui,sans-serif;background:#0d1b2a;color:#e8eef5;margin:0}
header{display:flex;gap:18px;align-items:center;padding:12px 20px;background:#16283b}
header b{font-size:18px}header a{color:#9fc3ff}header a.on{color:#fff;font-weight:700;text-decoration:none}header .sp{flex:1}
main{display:grid;grid-template-columns:380px 1fr;gap:16px;padding:16px 20px}
input,button{font:inherit;padding:7px;border-radius:8px;border:1px solid #2c4560;background:#0d1b2a;color:inherit}
#q{width:100%;box-sizing:border-box}button{background:#22384f;cursor:pointer;padding:7px 14px}button.main{background:#3d8bfd;border-color:#3d8bfd;font-weight:600}
table{width:100%;border-collapse:collapse;margin-top:8px}td,th{padding:6px;text-align:right;border-bottom:1px solid #22384f}
tr.s{cursor:pointer}tr.s:hover,tr.on{background:#1d3450}.muted{color:#9fb3c8;font-size:13px}
#det{background:#16283b;border-radius:12px;padding:16px;min-height:200px}#msg{min-height:1.2em;margin-top:8px}#msg.e{color:#ff8a80}
</style></head><body>
<header><b>סקי-אין · שעות סגירה</b><a href="/admin">מבט חי</a><a href="/admin/queue">שינויי מפה</a><a class="on" href="/admin/hours">שעות סגירה</a><a href="/admin/content">תוכן מגולשים</a><span class="sp"></span><a href="/admin/logout">יציאה</a></header>
<main><section><input id="q" maxlength="40" placeholder="חיפוש אתר"><table><thead><tr><th>אתר</th><th>מדינה</th><th>שעות</th></tr></thead>
<tbody id="rows"></tbody></table></section><section><div id="det"><p class="muted">בחרו אתר מהרשימה</p></div></section></main>
<script>
const $=id=>document.getElementById(id);let sites=[],sel=new URLSearchParams(location.search).get('site')||'',det=null;if(!/^[0-9a-f]{12}$/.test(sel))sel='';
function esc(s){return String(s==null?'':s).replace(/[&<>"]/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c]))}
async function api(u,body){const o=body?{method:'POST',credentials:'same-origin',headers:{'Content-Type':'application/json'},
 body:JSON.stringify(body)}:{credentials:'same-origin'};const r=await fetch(u,o);if(r.status==401){location.href='/admin';throw 0}
 const j=await r.json();if(!r.ok)throw j;return j}
function rows(){const q=$('q').value.trim().toLowerCase();$('rows').innerHTML=sites.filter(s=>!q||(s.he+' '+s.en).toLowerCase().includes(q))
 .map(s=>`<tr class="s${s.id==sel?' on':''}" data-id="${s.id}"><td>${esc(s.he)}</td><td>${esc(s.country)}</td><td>${s.n||''}</td></tr>`).join('')||
 '<tr><td colspan=3>אין אתרים</td></tr>';document.querySelectorAll('tr.s').forEach(r=>r.onclick=()=>{sel=r.dataset.id;rows();load()})}
async function load(){try{det=await api('/admin/api/hours/'+sel)}catch(e){$('det').innerHTML='<p>לא הצלחנו לטעון</p>';return}
 const h=det.hours;let s=`<h3>${esc(det.he)}</h3><p class="muted">שעת הנסיעה האחרונה, בשעון האתר. שדה ריק: לא ידוע (הטלפון לא מזהיר על סגירה).</p>
 <label>כל הרכבלים <input type="time" id="def" value="${esc(h['*']||'')}"></label>`;
 if(det.lifts.length)s+=`<table><thead><tr><th>רכבל</th><th>שעה משלו</th></tr></thead><tbody>${det.lifts.map(l=>
  `<tr><td>${esc(l.name)}</td><td><input type="time" data-ref="${esc(l.ref)}" value="${esc(h[l.ref]||'')}"></td></tr>`).join('')}</tbody></table>`;
 else s+='<p class="muted">אין מפה לאתר הזה: אפשר לקבוע רק שעה לכל הרכבלים</p>';
 s+='<p><button class="main" id="save">שמור</button></p><div id="msg"></div>';$('det').innerHTML=s;$('save').onclick=save}
async function save(){const out={'*':$('def').value};document.querySelectorAll('[data-ref]').forEach(i=>{if(i.value)out[i.dataset.ref]=i.value});
 try{await api('/admin/api/hours/'+sel,{hours:out});$('msg').className='';$('msg').textContent='נשמר. הטלפונים באתר יקבלו את השעות מיד';
  const x=sites.find(s=>s.id==sel);if(x){x.n=Object.values(out).filter(v=>v).length;rows()}}
 catch(e){$('msg').className='e';$('msg').textContent=(e&&e.he)||'לא נשמר. נסה שוב'}}
$('q').oninput=rows;api('/admin/api/hours').then(d=>{sites=d.sites;rows();if(sel)load()}).catch(()=>{$('rows').innerHTML='<tr><td>לא הצלחנו לטעון</td></tr>'});
</script></body></html>"""

# What skiers added to sites (spec 12, "אישור תוכן"; spec 07, "הוספת מידע") and the ski-pass prices ("מחירי סקי-פס");
# data and decisions in skiin/community.py. No name, account or phone of the sender is shown here.
CONTENT_HTML = """<!doctype html><html lang="he" dir="rtl"><head><meta charset="utf-8"><title>סקי-אין · תוכן מגולשים</title>
<meta name="robots" content="noindex"><style>
body{font:15px system-ui,sans-serif;background:#0d1b2a;color:#e8eef5;margin:0}
header{display:flex;gap:18px;align-items:center;padding:12px 20px;background:#16283b}
header b{font-size:18px}header a{color:#9fc3ff}header a.on{color:#fff;font-weight:700;text-decoration:none}header .sp{flex:1}
.bar{display:flex;gap:10px;align-items:center;padding:12px 20px;flex-wrap:wrap}
.tab{background:#16283b;border:1px solid #2c4560;color:inherit;border-radius:8px;padding:7px 14px;cursor:pointer;font:inherit}
.tab.on{background:#3d8bfd;border-color:#3d8bfd}
select,input{font:inherit;padding:7px;border-radius:8px;border:1px solid #2c4560;background:#0d1b2a;color:inherit}
main{display:grid;grid-template-columns:minmax(380px,40%) 1fr;gap:16px;padding:0 20px 20px}
.row{background:#16283b;border-radius:10px;padding:10px 12px;margin-bottom:8px;cursor:pointer;display:grid;gap:3px}
.row:hover,.row.on{background:#1d3450}.muted{color:#9fb3c8;font-size:13px}
.tag{border-radius:6px;padding:1px 8px;font-size:13px;background:#2c4560}.tag.warn{background:#8a5a00}
#det{background:#16283b;border-radius:12px;padding:16px;min-height:200px}.card{background:#0f2133;border-radius:10px;padding:10px 12px;margin-top:10px}
button{font:inherit;padding:7px 14px;border-radius:8px;border:1px solid #2c4560;background:#22384f;color:inherit;cursor:pointer}
button.main{background:#3d8bfd;border-color:#3d8bfd;font-weight:600}.acts{display:flex;gap:8px;flex-wrap:wrap;align-items:center;margin-top:12px}
#msg{color:#ff8a80;min-height:1.2em;margin-top:8px}p.pre{white-space:pre-wrap}
</style></head><body>
<header><b>סקי-אין · תוכן מגולשים</b><a href="/admin">מבט חי</a><a href="/admin/queue">שינויי מפה</a><a href="/admin/hours">שעות סגירה</a><a class="on" href="/admin/content">תוכן מגולשים</a><span class="sp"></span><a href="/admin/logout">יציאה</a></header>
<div class="bar"><button class="tab" data-t="review">ממתינים <span id="c_review"></span></button>
<button class="tab" data-t="approved">אושרו <span id="c_approved"></span></button>
<button class="tab" data-t="rejected">נדחו והוסרו <span id="c_rejected"></span></button>
<select id="fsite"><option value="">כל האתרים</option></select><span class="muted">יעד: הכרעה בתוך 48 שעות מהשליחה</span></div>
<main><section id="list"></section><section><div id="det"><p class="muted">בחרו פריט מהרשימה</p></div><div id="prices"></div></section></main>
<script>
const $=id=>document.getElementById(id);let tab='review',site=new URLSearchParams(location.search).get('site')||'',list=null,sel=null;
if(!/^[0-9a-f]{12}$/.test(site))site='';
function esc(s){return String(s==null?'':s).replace(/[&<>"]/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c]))}
async function api(u,body){const o=body?{method:'POST',credentials:'same-origin',headers:{'Content-Type':'application/json'},
 body:JSON.stringify(body)}:{credentials:'same-origin'};const r=await fetch(u,o);if(r.status==401){location.href='/admin';throw 0}
 const j=await r.json();if(!r.ok)throw j;return j}
function age(h){return h<24?`לפני ${h} שעות`:`לפני ${Math.floor(h/24)} ימים`}
async function load(){try{list=await api(`/admin/api/content?tab=${tab}&site=${site}`)}catch(e){$('list').innerHTML='<p>לא הצלחנו לטעון</p>';return}
 for(const t of ['review','approved','rejected'])$('c_'+t).textContent=list.counts[t];
 document.querySelectorAll('.tab').forEach(b=>b.classList.toggle('on',b.dataset.t==tab));
 if($('fsite').options.length<2){list.sites.forEach(s=>$('fsite').add(new Option(s.he,s.id)));$('fsite').value=site}
 $('list').innerHTML=list.items.map(r=>`<div class="row${r.id==sel?' on':''}" data-id="${r.id}"><div><b>${esc(r.kind_he)}</b> · ${esc(r.name)}
  ${r.dup_of?'<span class="tag warn">אולי כפילות</span>':''}${r.updates?'<span class="tag">עדכון לפריט קיים</span>':''}</div>
  <div class="muted">${esc(r.site_he)} · ${age(r.age_h)}${r.reason?' · '+esc(r.reason):''}</div></div>`).join('')||'<p>אין פריטים</p>';
 document.querySelectorAll('.row').forEach(e=>e.onclick=()=>{sel=e.dataset.id;show()});if(sel)show();prices()}
function show(){const d=(list.items||[]).find(r=>r.id==sel);document.querySelectorAll('.row').forEach(e=>e.classList.toggle('on',e.dataset.id==sel));
 if(!d){$('det').innerHTML='<p class="muted">בחרו פריט מהרשימה</p>';return}
 let h=`<h3>${esc(d.kind_he)} · ${esc(d.name)}</h3><p class="muted">${esc(d.site_he)} · ${age(d.age_h)}</p>`;
 if(d.detail)h+=`<div class="card"><p class="pre">${esc(d.detail)}</p></div>`;
 const f=[];if(d.price!=null)f.push(`מחיר: ${d.price} ${esc(d.currency||'')}`);if(d.rating!=null)f.push(`דירוג: ${d.rating} מתוך 5`);
 if(d.lat!=null)f.push(`נקודה: ${d.lat.toFixed(5)}, ${d.lon.toFixed(5)}`);if(f.length)h+=`<p>${f.join(' · ')}</p>`;
 if(d.dup_of)h+=`<p class="tag warn">קיים כבר פריט מאושר בשם דומה עד 150 מ׳: ${esc(d.dup_of.name)}</p>`;
 if(d.updates)h+=`<p>מעדכן את: ${esc(d.updates.name)}. באישור הוא יחליף אותו.</p>`;
 h+='<div class="acts">';
 if(d.status=='review')h+=`<button class="main" id="b_ok">אשר</button><select id="reason"><option value="">סיבה…</option>${list.reasons.map(r=>`<option value="${r.key}">${esc(r.he)}</option>`).join('')}</select>
  <input id="rtext" maxlength="200" placeholder="פירוט" style="display:none"><button id="b_no">דחה</button>`;
 if(d.status=='approved')h+=`<button id="b_rm">הסר מהדף</button>`;h+='</div><div id="msg"></div>';$('det').innerHTML=h;
 if($('reason'))$('reason').onchange=()=>{$('rtext').style.display=$('reason').value=='other'?'inline':'none'};
 if($('b_ok'))$('b_ok').onclick=()=>act('approve',{});
 if($('b_no'))$('b_no').onclick=()=>{const r=$('reason').value;if(!r){$('msg').textContent='בחרו סיבה';return}act('reject',{reason:r,text:$('rtext').value})};
 if($('b_rm'))$('b_rm').onclick=()=>{if(confirm('להסיר את הפריט מדף האתר?'))act('remove',{})}}
async function act(a,body){try{await api(`/admin/api/content/${sel}/${a}`,body)}catch(e){$('msg').textContent=(e&&e.he)||'ההכרעה לא נשמרה. נסה שוב';return}
 const ids=list.items.map(r=>r.id),i=ids.indexOf(sel);sel=ids[i+1]||ids[i-1]||null;load()}
async function prices(){if(!site){$('prices').innerHTML='';return}let p;try{p=await api('/admin/api/prices/'+site)}catch(e){return}
 $('prices').innerHTML=`<div class="card"><h4>מחירי סקי-פס · ${esc(p.he)}</h4><p class="muted">מחיר יומי במטבע המקומי (${esc(p.currency||'לא ידוע')}). ריק: אין מחיר, והתקציב בתכנון הטיול אומר "אין מחיר עדיין".</p>
 <div class="acts"><label>מבוגר <input id="pa" type="number" min="1" value="${p.adult??''}"></label><label>ילד <input id="pc" type="number" min="1" value="${p.child??''}"></label>
 <label>עונה <input id="ps" maxlength="20" value="${esc(p.season)}" placeholder="2026/27"></label><button class="main" id="psave">שמור</button></div><div id="pmsg" class="muted"></div></div>`;
 $('psave').onclick=async()=>{const n=v=>v===''?null:parseInt(v,10);try{await api('/admin/api/prices/'+site,{adult:n($('pa').value),child:n($('pc').value),season:$('ps').value});
  $('pmsg').textContent='נשמר'}catch(e){$('pmsg').textContent=(e&&e.he)||'לא נשמר'}}}
document.querySelectorAll('.tab').forEach(b=>b.onclick=()=>{tab=b.dataset.t;sel=null;$('det').innerHTML='<p class="muted">בחרו פריט מהרשימה</p>';load()});
$('fsite').onchange=()=>{site=$('fsite').value;sel=null;load()};load();setInterval(load,60000);
</script></body></html>"""
