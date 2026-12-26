"""The owner's view of the server (spec 12, "תצוגת המנהל: מבט חי"): one admin, a password and a one-time code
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
main{display:grid;grid-template-columns:420px 1fr;gap:16px;padding:16px 20px}
input{font:inherit;padding:8px;border-radius:8px;border:1px solid #2c4560;background:#0d1b2a;color:inherit;width:100%;box-sizing:border-box}
table{width:100%;border-collapse:collapse;margin-top:8px}td,th{padding:6px;text-align:right;border-bottom:1px solid #22384f}
tr.s{cursor:pointer}tr.s:hover,tr.on{background:#1d3450}
#map{background:#16283b;border-radius:12px;min-height:520px;position:relative}
svg{width:100%;height:520px}.empty{position:absolute;inset:0;display:grid;place-items:center;color:#9fb3c8}
#bub{position:absolute;background:#0d1b2a;border:1px solid #2c4560;padding:6px 10px;border-radius:8px;display:none}
.bars{display:flex;gap:3px;align-items:flex-end;height:80px;padding:10px}.bars div{background:#3d8bfd;flex:1;position:relative}
</style></head><body>
<header><b>סקי-אין · מבט חי</b><span class="sp"></span><a href="/admin/logout">יציאה</a></header>
<div class="sum"><div>אתרים פעילים<span id="s1">–</span></div><div>גולשים עכשיו<span id="s2">–</span></div>
<div>קבוצות פעילות<span id="s3">–</span></div><div>חשבונות<span id="s4">–</span></div></div>
<div id="upd">טוען…</div>
<main><section><input id="q" maxlength="40" placeholder="חיפוש אתר"><table><thead><tr><th>אתר</th><th>מדינה</th>
<th>עכשיו</th><th>נקודות</th></tr></thead><tbody id="rows"></tbody></table></section>
<section><div id="map"><div class="empty" id="empty">בחרו אתר מהרשימה</div><svg id="svg"></svg><div id="bub"></div></div>
<div class="bars" id="bars"></div></section></main>
<script>
const W={lift:'ברכבל',ski:'גולש',stand:'עומד',walk:'הולך',eat:'במסעדה',unknown:'לא ידוע'};
let live=null,sel=null,last=0;
const $=id=>document.getElementById(id);
function esc(s){return String(s).replace(/[&<>"]/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c]))}
async function get(u){const r=await fetch(u,{credentials:'same-origin'});if(r.status==401){location.href='/admin';throw 0}return r.json()}
function rows(){const q=$('q').value.trim().toLowerCase();$('rows').innerHTML=(live?live.sites:[]).filter(s=>!q||
 (s.name+' '+(s.name_he||'')).toLowerCase().includes(q)).map(s=>`<tr class="s${s.id==sel?' on':''}" data-id="${s.id}">
 <td>${esc(s.name_he||s.name)}</td><td>${esc(s.country)}</td><td>${s.now}</td><td>${s.points}</td></tr>`).join('')||
 '<tr><td colspan=4>אין גולשים עכשיו</td></tr>';document.querySelectorAll('tr.s').forEach(r=>r.onclick=()=>{sel=r.dataset.id;rows();site()})}
async function tick(){try{live=await get('/admin/api/live');last=Date.now();const m=live.summary;
 $('s1').textContent=m.sites;$('s2').textContent=m.skiers;$('s3').textContent=m.groups;$('s4').textContent=m.accounts;rows();
 if(sel)site()}catch(e){}}
async function site(){const d=await get('/admin/api/site/'+sel);const svg=$('svg');let xs=[],ys=[];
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
$('q').oninput=rows;tick();setInterval(tick,30000);
</script></body></html>"""
