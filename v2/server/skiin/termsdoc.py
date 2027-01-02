"""The terms document itself (spec 11, "מסכי המשנה של ההגדרות": "מהשרת: גרסה חדשה של מסמך התנאים"; spec 02: "מהשרת
מגיע רק מסמך התנאים והפרטיות המעודכן").

    GET /v1/terms[?have=N]      the document in force: its version, its date, whether it changed materially, its text

The app ships a copy of the document (version Rules.TERMS_VERSION). A newer one is a file the operator puts on the
server: skiin/terms.json, or the file SKIIN_TERMS_FILE names:

    {"version": 2, "updated": "2027-02-01", "material": 2,
     "sections": [{"h": "heading", "p": "paragraph"}, ...]}

`material` is the last version that changed what the user agreed to: a phone that accepted an older one shows
"עדכנו את התנאים" (spec 11). A version that only fixes wording keeps the `material` of the one before it, and
phones replace the text without asking. In a paragraph `{km}` stands for the recording range, which the phone
writes in its own units (spec 11: "100 ק״מ" is shown as "62 מייל (100 ק״מ)").

Without the file, or with one that does not pass the checks, the answer is version 0: nothing newer than the copy
in the app. The file is read again when it changes, so a new version needs no restart.

The call is public: no account is read and it is logged like an anonymous call (the hour and the path only). Who
accepted which version is another matter: PUT /v1/me/terms in skiin/plans.py."""
import json
import os
import re
import threading

FORMAT = 'skiin-terms/1'
TERMS_FILE = os.path.join(os.path.dirname(os.path.abspath(__file__)), 'terms.json')
DATE_RE = re.compile(r'\d{4}-\d{2}-\d{2}$')
# not in the spec: what a document may hold. The app checks the same (TermsDocRules in the app).
MAX_VERSION = 1_000_000
MAX_SECTIONS = 40
MAX_HEADING = 200
MAX_PARAGRAPH = 20_000
MAX_FILE = 1_000_000
CACHE = 'no-cache'           # not in the spec: the phone asks once a day and keeps the answer itself

NONE = {'terms': FORMAT, 'version': 0, 'material': 0, 'updated': None}


def _int(v, top):
    return isinstance(v, int) and not isinstance(v, bool) and 1 <= v <= top


def check(doc):
    """The document as it is served (without the wrapper), or raises ValueError with what is wrong."""
    if not isinstance(doc, dict):
        raise ValueError('not an object')
    version, material, updated, sections = (doc.get(k) for k in ('version', 'material', 'updated', 'sections'))
    if not _int(version, MAX_VERSION):
        raise ValueError('version')
    if material is None:
        material = version                 # said nothing: the careful reading, the phone asks
    if not _int(material, version):
        raise ValueError('material')
    if not isinstance(updated, str) or not DATE_RE.match(updated):
        raise ValueError('updated')
    if not isinstance(sections, list) or not 1 <= len(sections) <= MAX_SECTIONS:
        raise ValueError('sections')
    out = []
    for s in sections:
        h, p = (s.get('h'), s.get('p')) if isinstance(s, dict) else (None, None)
        if not isinstance(h, str) or not h.strip() or len(h) > MAX_HEADING:
            raise ValueError('heading')
        if not isinstance(p, str) or not p.strip() or len(p) > MAX_PARAGRAPH:
            raise ValueError('paragraph')
        out.append({'h': h.strip(), 'p': p.strip()})
    return {'version': version, 'material': material, 'updated': updated, 'sections': out}


class TermsDoc:
    def __init__(self, path=None, log=print):
        self.path = path or os.environ.get('SKIIN_TERMS_FILE') or TERMS_FILE
        self.log = log
        self.lock = threading.Lock()
        self._seen = None                  # (mtime ns, size) of the file the kept document was read from
        self._doc = None

    def doc(self):
        """The document of the file, or None when there is none that can be served."""
        try:
            st = os.stat(self.path)
            seen = (st.st_mtime_ns, st.st_size)
        except OSError:
            seen = None
        with self.lock:
            if seen == self._seen:
                return self._doc
            doc = None
            if seen is not None:
                try:
                    if seen[1] > MAX_FILE:
                        raise ValueError('too big')
                    with open(self.path, encoding='utf-8') as fh:
                        doc = check(json.load(fh))
                    self.log('terms: version %d of %s is served' % (doc['version'], doc['updated']))
                except (OSError, ValueError) as e:
                    self.log('terms: %s is not served (%s)' % (os.path.basename(self.path), e))
            self._seen, self._doc = seen, doc
            return doc

    def answer(self, have=0):
        """What GET /v1/terms says to a phone that holds version `have`: the text goes only when it is newer."""
        doc = self.doc()
        if doc is None:
            return dict(NONE)
        out = {'terms': FORMAT, 'version': doc['version'], 'material': doc['material'], 'updated': doc['updated']}
        if doc['version'] > have:
            out['sections'] = doc['sections']
        return out

    # ------------------------------------------------------------------ HTTP

    def install(self, app):
        app.route('GET', r'/v1/terms', self.h_get, auth='quiet')

    def h_get(self, rq):
        have = rq.query.get('have', '0')
        # a number that is not one asks for the whole document, as a call without it does
        have = int(have) if have.isascii() and have.isdigit() and len(have) <= 7 else 0
        body = json.dumps(self.answer(have), ensure_ascii=False, separators=(',', ':')).encode('utf-8')
        return 200, body, {'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': CACHE}
