"""The HTTP side: routing, sign-in by token, the anonymous rule, the event line, the admin pages.

Plain http.server with a thread per request. TLS is the job of the host in front (Fly.io terminates it)."""
import json
import re
import sys
import threading
import time
import urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from . import admin as admin_mod
from .mapfacts import MapFacts
from .mapqueue import MapQueue
from .maps import Maps
from .hours import Hours
from .community import Community
from .weather import Weather
from .mydata import MyData
from .handover import Handover
from .plans import Plans
from .termsdoc import TermsDoc
from .signup import Signup
from .alert import Mail
from .hub import frame
from .store import Err
from . import token as tok_mod
from .token import DayToken, utc_day

MAX_BODY = 1_100_000
PING_S = 20                 # a ping on the event line (keeps it open through the network); a phone in a pocket holds
                            # it open all day at a site, so not more often than this. A member who left is told at once


class App:
    def __init__(self, store, hub, edit, admin, log=print):
        self.st, self.hub, self.edit, self.admin, self.log = store, hub, edit, admin, log
        self.mf = MapFacts(store, log)                 # segments, questions, run and lift states (spec 12)
        self.mq = MapQueue(store, self.mf, admin, log)  # map versions, publishing, the admin queue (spec 12)
        self.tok = DayToken(store)                     # the anonymous daily token and the edit flow's daily limit
        if edit is not None and hasattr(edit, 'shared'):   # map edits in words work on the published map
            edit.shared.source = lambda site: self.mq.v.current(site)[1]
            self.mq.on_map_change.append(edit.shared.forget)
        self.routes = []
        self.started = time.time()
        self.stats = {'req': 0, 'err': 0}
        r = self.route
        r('GET', r'/health', self.health, auth=None)
        r('POST', r'/v1/account', self.account, auth=None)
        r('GET', r'/v1/me', self.get_me)
        r('PUT', r'/v1/me', self.put_me)
        r('DELETE', r'/v1/me', self.del_me)
        r('POST', r'/v1/push-token', self.push_token)
        r('POST', r'/v1/groups', self.new_group)
        r('GET', r'/v1/group', self.get_group)
        r('POST', r'/v1/group/invite', self.invite)
        r('POST', r'/v1/group/leave', self.leave)
        r('POST', r'/v1/group/rename', self.rename)
        r('POST', r'/v1/group/remove', self.remove)
        r('GET', r'/v1/group/stream', self.stream)
        r('POST', r'/v1/group/floor', self.floor)
        r('DELETE', r'/v1/group/floor', self.release_floor)
        r('POST', r'/v1/group/voice', self.put_voice)
        r('GET', r'/v1/group/voice', self.get_voice)
        r('GET', r'/v1/invite/(?P<code>[A-Za-z0-9]{6})', self.preview)
        r('POST', r'/v1/join', self.join)
        r('POST', r'/v1/live', self.live)
        r('POST', r'/v1/hide', self.hide)
        r('POST', r'/v1/presence', self.presence, auth='anon')
        r('GET', r'/v1/token/key', self.token_key, auth='anon')    # no account: the key is the same for every phone
        r('POST', r'/v1/token', self.token_sign)
        r('GET', r'/v1/counts', self.counts, auth=None)
        r('POST', r'/v1/edit', self.do_edit)
        r('POST', r'/v1/edit/submit', self.submit_edit)
        r('POST', r'/v1/segments', self.segment, auth='anon')
        r('POST', r'/v1/answers', self.answer, auth='anon')
        r('GET', r'/v1/site/(?P<site>[0-9a-f]{12})/state', self.site_state, auth='quiet')
        r('GET', r'/v1/site/(?P<site>[0-9a-f]{12})/stream', self.site_stream, auth='quiet')
        r('GET', r'/admin', self.admin_page, auth=None)
        r('POST', r'/admin/login', self.admin_login, auth=None)
        r('GET', r'/admin/logout', self.admin_logout, auth=None)
        r('GET', r'/admin/api/live', self.admin_live, auth='admin')
        r('GET', r'/admin/api/site/(?P<site>[0-9a-f]{12})', self.admin_site, auth='admin')
        self.mq.install(self)                          # /v1/site/<site>/map and the queue pages
        self.maps = Maps(self.mq.v, log=log)           # /v1/maps: the map packs per country
        self.maps.install(self)
        self.hours = Hours(store, self.mf, self.maps, admin, log)   # lift closing times in the site state
        self.hours.install(self)                       # /admin/hours
        self.community = Community(store, log)         # what skiers add to a site, and /admin/content
        self.community.install(self)
        self.weather = Weather(store, log=log)         # /v1/sites/<site>/weather: Open-Meteo through this server
        self.weather.install(self)
        self.mail = Mail(log=log)                      # the admin's alert; sends only when set up (skiin/alert.py)
        self.weather.notify = self.mail.send
        self.mydata = MyData(store)                    # /v1/backup and /v1/me/stored: the user's own data (spec 11)
        self.mydata.install(self)
        self.handover = Handover(store, hub, log)      # /v1/move: the account goes to another phone (spec 11)
        self.handover.install(self)
        self.plans = Plans(store, self.mydata)         # /v1/me/terms, /v1/me/plans and the shared page /p/<link>
        self.plans.install(self)
        self.termsdoc = TermsDoc(log=log)              # GET /v1/terms: the terms document in force (spec 11)
        self.termsdoc.install(self)
        self.signup = Signup(store.clock)              # how many new accounts a network, and all of them, may make
        store.sweep_hooks.append(self.signup.sweep)
        self.daily_day = None                          # the UTC day whose daily pass is done
        store.sweep_hooks.append(self.daily)

    def route(self, method, pattern, fn, auth='account'):
        self.routes.append((method, re.compile(pattern + '$'), fn, auth))

    # ------------------------------------------------------------------ handlers: return (status, body[, headers])

    def health(self, rq):
        return 200, {'ok': True, 'edit': self.edit.mode, 'listeners': self.hub.listeners(),
                     'up_s': int(time.time() - self.started)}

    def account(self, rq):
        b = rq.json()
        self.signup.take(rq.ip)                        # 429 too_many or busy (skiin/signup.py)
        aid, token = self.st.create_account(b.get('lang', 'he'), b.get('app', ''))
        return 200, {'account': aid, 'token': token}

    def get_me(self, rq):
        me = self.st.me(rq.aid)
        if me['group']:
            me['group'] = self.st.group_view(me['group'])
        return 200, me

    def put_me(self, rq):
        b = rq.json()
        newer = self.st.set_profile(rq.aid, b.get('name'), b.get('avatar'), b.get('walkie'), b.get('avatar_t'))
        g = self.st.group_of(rq.aid)
        if g:
            self.hub.send(g, 'members', self.st.group_view(g))
        # an avatar older than the kept one changed nothing: the newer one goes back to the phone (spec 05)
        return 200, dict({'ok': True}, **(newer or {}))

    def del_me(self, rq):
        self.delete_account(rq.aid)
        return 200, {'ok': True}

    def delete_account(self, aid):
        """Everything "מחק הכול" deletes (spec 11, spec 12 "מחיקה"). One place, so an account deleted for being
        dormant loses exactly what one deleted by its user does."""
        # one step under the store's lock (an RLock): no write of the account (a backup part, see MyData.put) can
        # land between the backup's deletion and the account row's, and stay behind under a dead id
        with self.st.lock:
            self.tok.forget_account(aid)
            self.mydata.forget(aid)                    # the backup of ski days goes with the account (spec 12)
            g = self.st.delete_account(aid)
        if g:
            self._group_changed(g, gone=aid)

    def daily(self):
        """Once a UTC day, on the minute sweep (and at the first sweep after a start): the dormant accounts go (spec
        12: 24 months without activity, and no backup, group or points), and the write-ahead file is emptied.
        Returns the number of accounts deleted, or None when today's pass is done already."""
        day = utc_day(self.st.clock())
        if day == self.daily_day:
            return None
        self.daily_day = day
        n = 0
        for aid in self.st.dormant_accounts():
            # looked at again one by one: a call of the account may have come in since the list was made. The
            # store's lock is held over the look and the deletion, and Store.account_of takes it too: a call that
            # came first is seen here and the account stays, one that comes after finds no account (401). Without
            # it a call could get the id in between and store a backup under an account that is gone.
            with self.st.lock:
                if self.mydata.has_backup(aid) or not self.st.dormant_accounts(only=aid):
                    continue
                self.delete_account(aid)
            n += 1
        if n:
            self.log('dormant accounts deleted: %d' % n)       # the number only, never an id
        self.st.compact()
        return n

    def push_token(self, rq):
        b = rq.json()
        # without "token" only the kinds change (the notification switches), and the stored address stays
        self.st.set_push(rq.aid, b['token'] if 'token' in b else None, b.get('kinds'))
        return 200, {'ok': True}

    def new_group(self, rq):
        g = self.st.create_group(rq.aid, rq.json().get('name'))
        return 200, self.st.group_view(g)

    def get_group(self, rq):
        me = self.st.me(rq.aid)
        out = {'group': self.st.group_view(me['group']) if me['group'] else None, 'removed_from': me['removed_from']}
        if me['removed_from']:
            self.st.seen_removed(rq.aid)                       # "רואה בפתיחה הבאה": shown once
        return 200, out

    def invite(self, rq):
        return 200, self.st.invite(rq.aid)

    def preview(self, rq, code):
        return 200, self.st.preview(rq.aid, code)

    def join(self, rq):
        gid, left = self.st.join(rq.aid, rq.json().get('code'))
        if left:
            self._group_changed(left, gone=rq.aid)
        self._group_changed(gid)
        return 200, self.st.group_view(gid)

    def leave(self, rq):
        gid = self.st.leave(rq.aid)
        self._group_changed(gid, gone=rq.aid)
        return 200, {'ok': True}

    def rename(self, rq):
        self._group_changed(self.st.rename(rq.aid, rq.json().get('name')))
        return 200, {'ok': True}

    def remove(self, rq):
        who = str(rq.json().get('account') or '')
        self._group_changed(self.st.remove(rq.aid, who), gone=who)
        return 200, {'ok': True}

    def _group_changed(self, gid, gone=None):
        if gone:
            self.hub.kick(gid, gone)
            self.hub.send(gid, 'gone', {'member': gone})
        v = self.st.group_view(gid)
        if v:
            self.hub.send(gid, 'members', v)
        else:
            self.hub.kick_all(gid)

    def live(self, rq):
        b = rq.json()
        with self.st.lock:                                   # a move to another phone changes the token under this lock
            if not self.handover.current(rq.aid, rq.bearer()):
                raise Err(401, 'no_account')
            gid, p = self.st.put_live(rq.aid, b.get('lat'), b.get('lon'), b.get('alt'), b.get('t', self.st.clock()),
                                      b.get('doing'), b.get('site'))
        self.hub.send(gid, 'pos', p, skip=rq.aid)
        return 200, {'ok': True, 'site': p['site']}

    def hide(self, rq):
        on = bool(rq.json().get('on'))
        g = self.st.set_hidden(rq.aid, on)
        if g:
            if on:
                self.hub.send(g, 'gone', {'member': rq.aid})
            self.hub.send(g, 'members', self.st.group_view(g))
        return 200, {'ok': True, 'hidden': on}

    def floor(self, rq):
        gid, out = self.st.take_floor(rq.aid)
        if out['granted']:
            self.hub.send(gid, 'floor', {'speaker': rq.aid, 'until': out['until']}, skip=rq.aid)
        return 200, out

    def release_floor(self, rq):
        gid, held = self.st.release_floor(rq.aid)
        if held:
            self.hub.send(gid, 'floor', {'speaker': None, 'until': 0}, skip=rq.aid)
        return 200, {'ok': True}

    def put_voice(self, rq):
        gid, v = self.st.put_voice(rq.aid, rq.body, rq.headers.get('X-Duration-Ms'),
                                   rq.headers.get('Content-Type'))
        t0 = time.monotonic()
        try:
            self.hub.send(gid, 'voice', v, skip={rq.aid} | self.st.walkie_off(gid))
        except Exception:
            self.weather.system.voice_sent(0, ok=False)
            raise
        self.weather.system.voice_sent((time.monotonic() - t0) * 1000)
        return 200, {'ok': True, 'id': v['id']}

    def get_voice(self, rq):
        v = self.st.get_voice(rq.aid)
        if not v:
            return 204, b''
        return 200, bytes(v['data']), {'Content-Type': v['mime'], 'X-Voice-Id': v['id'], 'X-From': v['from'],
                                       'X-T': str(v['t']), 'X-Duration-Ms': str(v['ms'])}

    def presence(self, rq):
        b = rq.json()
        ticket = self.tok.take(rq, 'ping')
        try:
            self.st.presence(b.get('site'), b.get('pid'))
        except Err:
            self.tok.refund(ticket)
            raise
        return 200, {'ok': True}

    def token_key(self, rq):
        return 200, self.tok.public()

    def token_sign(self, rq):
        return 200, self.tok.issue(rq.aid, rq.json())

    def counts(self, rq):
        ids = [x for x in (rq.query.get('site') or '').split(',') if x][:200]
        cc = (rq.query.get('country') or '').upper()
        if cc:
            ids += [s.id for s in self.st.cat.sites if cc in s.cc]
        return 200, {'counts': self.st.counts(ids)}

    def do_edit(self, rq):
        return self.edit.edit(rq.aid, rq.json())

    def submit_edit(self, rq):
        b = rq.json()
        bid = str(b.get('batch') or '')
        p = self.edit.peek(rq.aid, bid)
        if not p:
            return 410, {'ok': False, 'error': 'expired', 'he': 'עברו יותר מ-10 דקות. אמור את הבקשה שוב'}
        # spec 10, rule 21: 20 proposals a day per user, by the site's day. A batch of state reports only is answers
        # (rule 21: "נספר כתשובה"), not a proposal: it neither counts nor is stopped
        s = self.st.cat.by_id.get(p[1])
        day = s.local_day(self.st.clock())[0] if s else utc_day(self.st.clock())
        if self.tok.submit_full(rq.aid, day) and not self.mf.only_reports(p[1], p[3]):
            return 429, {'ok': False, 'error': 'proposals_full', 'he': tok_mod.HE_PROPOSALS_FULL}
        p = self.edit.take(rq.aid, bid)
        if not p:
            return 410, {'ok': False, 'error': 'expired', 'he': 'עברו יותר מ-10 דקות. אמור את הבקשה שוב'}
        aid, site, say, batch, _ = p
        ctx = {'reports': b.get('reports') if isinstance(b.get('reports'), dict) else {}}
        pid = self.st.add_proposal(aid, site, say, batch, b.get('weight'), ctx)
        if pid:
            self.tok.count_submit(rq.aid, day)
        # state reports ("סגור עכשיו" / "פתוח עכשיו") are answers: "counted" when at least one was counted, "noted"
        # when none was (a question already decided, the element locked, already in that state, a report from far)
        status = 'review' if pid else 'counted' if ctx.get('counted') else 'noted'
        return 200, {'ok': True, 'proposal': pid, 'status': status}

    # ------------------------------------------------------------------ map facts (anonymous) and the site channel

    def segment(self, rq):
        b = rq.json()
        ticket = self.tok.take(rq, 'seg')                # spec 12: 200 segments a token; a re-send is not counted
        try:
            out = self.mf.add_segment(b, len(rq.body))
        except Err:
            self.tok.refund(ticket)
            raise
        if out.get('dup'):
            self.tok.refund(ticket)
        return 200, out

    def answer(self, rq):
        self.tok.take(rq, None)                          # a valid token when it is required; no quota of its own
        return 200, self.mf.answer(rq.json())

    def site_state(self, rq, site):
        return 200, self.mf.state(site)

    def site_stream(self, rq, site):
        """The site channel: "state" first, then again on every change; ": ping" every 20 s. No account."""
        self.mf.site(site)                              # 404 no_site before the line opens
        lis = self.mf.hub.listen(site, None)            # listening before the first state: no change falls between
        h = rq.handler
        try:
            first = self.mf.state(site)
            h.send_response(200)
            h.send_header('Content-Type', 'text/event-stream; charset=utf-8')
            h.send_header('Cache-Control', 'no-cache')
            h.send_header('X-Accel-Buffering', 'no')
            h.end_headers()
            h.wfile.write(frame('state', first))
            h.wfile.flush()
            while not lis.closed:
                try:
                    ev, data = lis.q.get(timeout=PING_S)
                except Exception:
                    h.wfile.write(b': ping\n\n')
                    h.wfile.flush()
                    continue
                h.wfile.write(frame(ev, data))
                h.wfile.flush()
        except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError, OSError):
            pass
        finally:
            self.mf.hub.drop(site, lis)
        return None

    # ------------------------------------------------------------------ admin

    def admin_page(self, rq):
        if self.admin.check(rq.cookie('adm')):
            return 200, admin_mod.LIVE_HTML.encode('utf-8'), {'Content-Type': 'text/html; charset=utf-8'}
        return 200, admin_mod.LOGIN_HTML.replace('%ERR%', '').encode('utf-8'), {'Content-Type': 'text/html; charset=utf-8'}

    def admin_login(self, rq):
        f = urllib.parse.parse_qs(rq.body.decode('utf-8', 'replace'))
        c, err = self.admin.login((f.get('pw') or [''])[0], (f.get('code') or [''])[0])
        self.st.admin_log(rq.ip, 'login ok' if c else 'login failed')
        if not c:
            return 401, admin_mod.LOGIN_HTML.replace('%ERR%', err).encode('utf-8'), {'Content-Type': 'text/html; charset=utf-8'}
        return 303, b'', {'Location': '/admin',
                          'Set-Cookie': 'adm=%s; Path=/admin; HttpOnly; Secure; SameSite=Strict' % c}

    def admin_logout(self, rq):
        self.admin.logout(rq.cookie('adm'))
        return 303, b'', {'Location': '/admin', 'Set-Cookie': 'adm=; Path=/admin; Max-Age=0'}

    def admin_live(self, rq):
        # with the weather now of each site and the weather line of the health panel (spec 12, "מבט חי")
        return 200, self.weather.admin(self.st.admin_live())

    def admin_site(self, rq, site):
        return 200, self.st.admin_points(site)

    # ------------------------------------------------------------------ the event line

    def stream(self, rq):
        """Opens with the whole picture, then pos / gone / members / floor / voice, and bye when the member is out."""
        gid = self.st.group_of(rq.aid)
        if not gid:
            raise Err(409, 'no_group')
        lis = self.hub.listen(gid, rq.aid)
        if not self.handover.current(rq.aid, rq.bearer()):   # the account moved to another phone meanwhile
            self.hub.drop(gid, lis)
            raise Err(401, 'no_account')
        h = rq.handler
        try:
            h.send_response(200)
            h.send_header('Content-Type', 'text/event-stream; charset=utf-8')
            h.send_header('Cache-Control', 'no-cache')
            h.send_header('X-Accel-Buffering', 'no')
            h.end_headers()
            h.wfile.write(frame('snapshot', {'group': self.st.group_view(gid), 'points': self.st.group_points(gid),
                                             'voice': _voice_head(self.st.get_voice(rq.aid))}))
            h.wfile.flush()
            while not lis.closed:
                try:
                    ev, data = lis.q.get(timeout=PING_S)
                except Exception:
                    if self.st.group_of(rq.aid) != gid or not self.handover.current(rq.aid, rq.bearer()):
                        ev, data = 'bye', {}
                    else:
                        h.wfile.write(b': ping\n\n')
                        h.wfile.flush()
                        continue
                h.wfile.write(frame(ev, data))
                h.wfile.flush()
                if ev == 'bye':
                    break
        except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError, OSError):
            pass
        finally:
            self.hub.drop(gid, lis)
        return None


def _voice_head(v):
    return None if not v else {k: v[k] for k in ('id', 'from', 't', 'ms')}


def log_path(raw):
    """The path of a request as the log may have it: no query string, and every address of a shared plan page as
    "/p", since what follows is the link that opens the page (skiin/plans.py; also a link that a character was
    added to, or that came with a method or a body the page does not take)."""
    raw = raw or ''
    try:
        path = urllib.parse.urlsplit(raw).path or '-'
    except ValueError:                                 # not an address at all
        return '-'
    for p in (path, raw):                              # raw: "//p/<link>" is read as a host "p" and a path "/<link>"
        p = '/' + urllib.parse.unquote(p).lstrip('/').lower()
        if p == '/p' or p.startswith('/p/'):
            return '/p'
    return path


class Request:
    def __init__(self, handler, method):
        self.handler, self.method = handler, method
        u = urllib.parse.urlsplit(handler.path)
        self.path = u.path.rstrip('/') or '/'
        self.query = {k: v[0] for k, v in urllib.parse.parse_qs(u.query).items()}
        self.headers = handler.headers
        n = int(handler.headers.get('Content-Length') or 0)
        if n > MAX_BODY:
            raise Err(413, 'too_big')
        self.body = handler.rfile.read(n) if n else b''
        self.ip = handler.headers.get('Fly-Client-IP') or handler.client_address[0]
        self.aid = None

    def json(self):
        if not self.body:
            return {}
        try:
            v = json.loads(self.body.decode('utf-8'))
        except (UnicodeDecodeError, ValueError):
            raise Err(400, 'bad_json')
        if not isinstance(v, dict):
            raise Err(400, 'bad_json')
        return v

    def bearer(self):
        a = self.headers.get('Authorization') or ''
        return a[7:].strip() if a.startswith('Bearer ') else None

    def cookie(self, name):
        for part in (self.headers.get('Cookie') or '').split(';'):
            k, _, v = part.strip().partition('=')
            if k == name:
                return v
        return None


def make_handler(app):
    class Handler(BaseHTTPRequestHandler):
        server_version = 'SkiIn/2'
        sys_version = ''
        anon = False

        def _go(self, method):
            app.stats['req'] += 1
            t0 = time.monotonic()
            # decided before the body is read, so that a refused anonymous call (too big, a bad length) is still
            # logged without its address (spec 12, "יומני מערכת")
            path = urllib.parse.urlsplit(self.path).path.rstrip('/') or '/'
            self.anon = any(m == method and auth in ('anon', 'quiet') and rx.match(path)
                            for m, rx, fn, auth in app.routes)
            try:
                rq = Request(self, method)
                for m, rx, fn, auth in app.routes:
                    mt = rx.match(rq.path)
                    if not mt or m != method:
                        continue
                    if auth == 'anon':
                        self.anon = True
                        if rq.bearer() or rq.headers.get('Authorization') or rq.headers.get('Cookie'):
                            raise Err(400, 'not_anonymous')    # spec 12: an anonymous call never carries an id
                    elif auth == 'quiet':
                        self.anon = True                       # public site data: logged like an anonymous call
                    elif auth == 'account':
                        rq.aid = app.st.account_of(rq.bearer())
                        if not rq.aid:
                            raise Err(401, 'no_account')
                    elif auth == 'admin' and not app.admin.check(rq.cookie('adm')):
                        raise Err(401, 'no_admin')
                    out = fn(rq, **mt.groupdict())
                    if out is not None:
                        self._send(*out)
                        app.weather.system.took((time.monotonic() - t0) * 1000)
                    return
                raise Err(404, 'no_route')
            except Err as e:
                if e.status >= 500:
                    app.stats['err'] += 1
                self._send(e.status, {'ok': False, 'error': e.code, 'he': e.he})
            except Exception as e:                             # keep serving; report the failure
                app.stats['err'] += 1
                # an anonymous call's failure is logged without its text, which may quote the body
                app.log('%s error %s %s: %s%s' % (time.strftime('%Y-%m-%d %H:00', time.gmtime()), method,
                                                  log_path(self.path), type(e).__name__,
                                                  '' if self.anon else ': %s' % e))
                try:
                    self._send(500, {'ok': False, 'error': 'server'})
                except OSError:
                    pass

        def _send(self, status, body, headers=None):
            if isinstance(body, (dict, list)):
                body = json.dumps(body, ensure_ascii=False, separators=(',', ':')).encode('utf-8')
                headers = dict(headers or {}, **{'Content-Type': 'application/json; charset=utf-8'})
            self.send_response(status)
            for k, v in (headers or {}).items():
                self.send_header(k, v)
            self.send_header('Content-Length', str(len(body)))
            self.end_headers()
            if body and self.command != 'HEAD':
                self.wfile.write(body)

        def do_GET(self):
            self._go('GET')

        def do_HEAD(self):
            # a link previewer or a mail scanner asks for the head of a shared plan page: the GET without its body
            # (_send). The other calls are the app's, which never sends HEAD; some of them stream
            if log_path(self.path) == '/p':
                self._go('GET')
            else:
                self._send(405, b'', {'Allow': 'GET, POST, PUT, DELETE'})

        def do_POST(self):
            self._go('POST')

        def do_PUT(self):
            self._go('PUT')

        def do_DELETE(self):
            self._go('DELETE')

        def log_request(self, code='-', size='-'):
            # spec 12, "יומני מערכת": the hour, the kind of call and the result. No network address on any line
            # (an account call next to an address would say where a member is), no query string, and only the
            # whole hour, so that a line cannot be matched to an anonymous segment, beacon, answer or report
            hour = time.strftime('%Y-%m-%d %H:00', time.gmtime())
            # a refused request line (too long, malformed) is answered before http.server sets self.path
            path = log_path(getattr(self, 'path', ''))
            if self.anon:
                app.log('%s anon %s' % (hour, path))         # nor the method and result: the same line for every call
            else:
                app.log('%s %s %s %s' % (hour, getattr(self, 'command', None) or '-', path,
                                         getattr(code, 'value', code)))

        def log_message(self, fmt, *args):
            # http.server's own notes (a bad request line, a timeout): the hour and the note only, never the address
            # or the request line, which may hold an anonymous call's path
            vals = tuple(str(a) if isinstance(a, int) else '?' for a in args)
            try:
                note = str(fmt).replace('%d', '%s').replace('%r', '%s') % vals
            except (TypeError, ValueError):
                note = str(fmt)
            app.log('%s server: %s' % (time.strftime('%Y-%m-%d %H:00', time.gmtime()), note))

    return Handler


class _Server(ThreadingHTTPServer):
    def handle_error(self, request, client_address):
        # socketserver prints the client's address and a traceback to stderr; spec 12 ("יומני מערכת") allows no
        # address on any line, so only the kind of failure is logged
        self.app.log('%s server: %s' % (time.strftime('%Y-%m-%d %H:00', time.gmtime()), sys.exc_info()[0].__name__))


WEATHER_TICK_S = 60         # spec 12: the weather refresh and its alert look once a minute


def weather_pass(app):
    """One minute of the weather thread: the refresh, then the alert. Each in its own try: the alert only reads,
    so it must run (and its mail go out) exactly when the refresh cannot work, for example when the volume is full
    and every write of a copy raises."""
    try:
        app.weather.refresh()
    except Exception as e:                                     # noqa: BLE001 - keep the loop alive
        app.log('weather refresh: %s' % type(e).__name__)
    try:
        app.weather.watch()
    except Exception as e:                                     # noqa: BLE001 - keep the loop alive
        app.log('weather watch: %s' % type(e).__name__)


def tick_wait(took_s, tick_s=WEATHER_TICK_S):
    """The sleep until the next pass, so passes start a minute apart whatever a pass took (a slow weather service
    makes one take minutes): sleeping a full minute after each would make the period a minute plus the pass, and
    the alert of spec 12 ("אחרי 3 שעות ו-6 דקות") late by the sum. A pass longer than the tick starts the next at
    once, after a second's breath."""
    return max(1.0, tick_s - took_s)


def serve(app, host, port):
    srv = _Server((host, port), make_handler(app))
    srv.app = app
    srv.daemon_threads = True

    def sweeper():
        while True:
            time.sleep(60)
            try:
                for gid, members in app.st.sweep().items():
                    for m in members:
                        app.hub.send(gid, 'gone', {'member': m})
            except Exception as e:
                app.log('sweep: %s' % e)

    def weather_loop():
        # the server's own weather refresh (spec 12) and its alert. A thread of its own: a slow weather service must
        # not hold back the minute sweep (the live points' midnight). Off unless `auto` is set (server.py sets it)
        took = 0.0
        while True:
            time.sleep(tick_wait(took))
            took = 0.0
            if not app.weather.auto:
                continue
            t0 = time.monotonic()
            weather_pass(app)
            took = time.monotonic() - t0

    threading.Thread(target=sweeper, daemon=True).start()
    threading.Thread(target=weather_loop, daemon=True).start()
    return srv
