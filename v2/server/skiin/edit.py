"""Map editing in words (spec 12, "פענוח דיבור אל המפה"), on top of the PC edit pipeline in tools/ai.

The pipeline (system prompt, site brief, ops validator, the one retry) is used exactly as tools/ai/edit_harness.py
has it; this module only gives every account its own conversation, keeps the Anthropic key on the server, and
holds an applied batch for 10 minutes until the phone says "אשר".

The phone turns speech into text itself (Android's recogniser), so no recording reaches the server: the spec's
"the recording is deleted within 60 seconds" is met by never receiving one."""
import os
import sys
import copy
import threading
import time

ROOT = os.environ.get('SKIIN_ROOT') or os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(
    os.path.abspath(__file__)))))
sys.path.insert(0, os.path.join(ROOT, 'tools', 'ai'))

import edit_harness as eh  # noqa: E402

SAY_MIN, SAY_MAX = 2, 300
PENDING_MS = 10 * 60_000            # "פירוש שלא אושר ב'אשר' נמחק אחרי 10 דקות"
IDLE_MS = 30 * 60_000               # a conversation nobody used for this long is forgotten


class _Shared:
    def __init__(self):
        self.lock = threading.Lock()
        self.docs = {}
        # the published map of a site (map versions, spec 12), or None for the shipped doc; set by the app
        self.source = None

    def get(self, site):
        with self.lock:
            if site not in self.docs:
                pub = self.source(site) if self.source else None
                base = copy.deepcopy(pub) if pub is not None else eh.ops.load_doc(site)
                self.docs[site] = (base, eh.brief_mod.build_brief(site, base))
            return self.docs[site]

    def forget(self, site):
        """A new map version was published: the next new conversation reads it."""
        with self.lock:
            self.docs.pop(site, None)


class _AccountSession(eh.Session):
    def __init__(self, responder, model, shared):
        super().__init__(responder, model)
        self.shared, self.used, self.lock = shared, 0, threading.Lock()

    def site(self, site):
        if site not in self.state:
            base, brief = self.shared.get(site)
            self.state[site] = {'base': base, 'brief': brief, 'hist': [], 'turns': []}
        return self.state[site]


PHOTO_SAY = '(תמונה)'                  # the words of a request that is only a photo
PHOTO_MAX = 700_000                   # base64 characters; the phone caps the photo there
PHOTO_TYPES = ('image/jpeg', 'image/png', 'image/webp')


def _photo_ok(p):
    return (isinstance(p, dict) and p.get('media_type') in PHOTO_TYPES and isinstance(p.get('data'), str)
            and 0 < len(p['data']) <= PHOTO_MAX)


class EditService:
    def __init__(self, mode=None, model=None, effort='low', clock=None):
        """mode: 'api' (needs the anthropic package and ANTHROPIC_API_KEY), 'dry' (recorded answers, for tests),
        or None to pick api when it can work and otherwise stay off."""
        mode = mode or os.environ.get('SKIIN_EDIT') or ('api' if eh.anthropic and os.environ.get('ANTHROPIC_API_KEY')
                                                        else 'off')
        self.mode = mode
        self.model = eh.MODELS.get(model or os.environ.get('SKIIN_EDIT_MODEL') or 'haiku',
                                   model or os.environ.get('SKIIN_EDIT_MODEL') or 'haiku')
        self.responder = eh.DryResponder() if mode == 'dry' else eh.ApiResponder(effort) if mode == 'api' else None
        self.shared = _Shared()
        self.sessions = {}
        self.pending = {}               # batch id -> (account, site, say, batch, t)
        self.lock = threading.Lock()
        self.clock = clock or (lambda: int(time.time() * 1000))

    @property
    def on(self):
        return self.responder is not None

    def _session(self, aid):
        now = self.clock()
        with self.lock:
            for k in [k for k, s in self.sessions.items() if now - s.used > IDLE_MS]:
                del self.sessions[k]
            for k in [k for k, p in self.pending.items() if now - p[4] > PENDING_MS]:
                del self.pending[k]
            s = self.sessions.get(aid)
            if s is None:
                s = self.sessions[aid] = _AccountSession(self.responder, self.model, self.shared)
            s.used = now
            return s

    def edit(self, aid, req):
        """req as the PC harness takes it: {site, base_rev, context, say, batch?, personal?}. Returns (status, body)."""
        if not self.on:
            return 503, {'ok': False, 'error': 'edit_off', 'he': 'עריכת המפה לא זמינה כרגע. נסה שוב מאוחר יותר'}
        photo = req.get('photo')
        if photo is not None and not _photo_ok(photo):
            return 400, {'ok': False, 'error': 'bad_photo', 'he': 'התמונה לא תקינה או גדולה מדי'}
        say = ' '.join(str(req.get('say') or '').split())
        if not (0 if photo is not None else SAY_MIN) <= len(say) <= SAY_MAX:
            return 400, {'ok': False, 'error': 'bad_say', 'he': 'הבקשה קצרה או ארוכה מדי. אפשר עד 300 תווים'}
        if photo is not None and not say:
            say = PHOTO_SAY
        site = str(req.get('site') or '')
        try:
            self.shared.get(site)
        except (OSError, ValueError, KeyError):
            return 404, {'ok': False, 'error': 'no_map', 'he': 'למפה של האתר הזה עוד אין עריכה'}
        # the photo goes to the model with this one turn and is kept nowhere: not in pending, proposals or logs
        body = {k: req[k] for k in ('base_rev', 'context', 'batch', 'personal', 'photo') if k in req}
        body.update(site=site, say=say)
        body.pop('model', None)                                 # the server picks the model, not the phone
        s = self._session(aid)
        with s.lock:
            code, out = s.edit(body)
        b = out.get('batch') if isinstance(out, dict) else None
        if code == 200 and out.get('kind') == 'applied' and isinstance(b, dict) and b.get('batch'):
            with self.lock:
                self.pending[b['batch']] = (aid, site, say, b, self.clock())
        for k in ('usage', 'model'):
            out.pop(k, None) if isinstance(out, dict) else None
        return code, out

    def peek(self, aid, batch_id):
        """As take, without taking it: the daily limit is checked first, on the site of the batch."""
        with self.lock:
            p = self.pending.get(batch_id)
            if not p or p[0] != aid or self.clock() - p[4] > PENDING_MS:
                return None
            return p

    def take(self, aid, batch_id):
        """The batch the account was shown, if it is still waiting for "אשר"."""
        with self.lock:
            p = self.pending.get(batch_id)
            if not p or p[0] != aid or self.clock() - p[4] > PENDING_MS:
                return None
            del self.pending[batch_id]
            return p
