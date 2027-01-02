"""Photos skiers add to a site (spec 07, "הוספת מידע", the kind "תמונה"; spec 12, "אישור תוכן"): one JPEG per item,
checked by its parts, stored without its notes, shown only once approved, deleted with the item. Synthetic files only:
the "pictures" here are built by hand and carry no real image.

    python -I -X utf8 -m unittest discover -s v2/server/tests -p test_photos.py
"""
import base64
import os
import struct
import unittest

import test_server as ts
from skiin import admin as admin_mod
from skiin import community as cm
from skiin.store import Err

ISCHGL = ts.ISCHGL


def seg(marker, body=b''):
    return b'\xff' + bytes([marker]) + struct.pack('>H', len(body) + 2) + body


def exif(gps=False, order='MM', in_sub=False):
    """An Exif part: IFD0 with an orientation, and a GPS folder pointer when asked."""
    e = '>' if order == 'MM' else '<'
    entries = [struct.pack(e + 'HHII', 0x0112, 3, 1, 1)]
    if gps and not in_sub:
        entries.append(struct.pack(e + 'HHII', 0x8825, 4, 1, 200))
    sub = b''
    if in_sub:                                             # the pointer hidden in the Exif folder
        at = 8 + 2 + 12 * (len(entries) + 1) + 4
        entries.append(struct.pack(e + 'HHII', 0x8769, 4, 1, at))
        sub = struct.pack(e + 'H', 1) + struct.pack(e + 'HHII', 0x8825, 4, 1, 200) + struct.pack(e + 'I', 0)
    tiff = order.encode() + struct.pack(e + 'HI', 42, 8) + struct.pack(e + 'H', len(entries)) + b''.join(entries)
    tiff += struct.pack(e + 'I', 0) + sub
    return seg(0xE1, b'Exif\x00\x00' + tiff)


JFIF = seg(0xE0, b'JFIF\x00\x01\x01\x00\x00\x01\x00\x01\x00\x00')
ADOBE = seg(0xEE, b'Adobe\x00d\x00\x00\x00\x00\x01')


def icc_profile(size=200):
    """A colour profile by its shape: its own length first, the profile mark at its place."""
    body = bytearray(size)
    body[:4] = struct.pack('>I', size)
    body[36:40] = b'acsp'
    return bytes(body)


def icc(profile=None, parts=1, only=None):
    """The ICC parts of a file: the profile cut into `parts` chunks, each with its number and the count. `only`:
    which of the chunks to give, by their place (a chunk missing, a chunk twice)."""
    profile = icc_profile() if profile is None else profile
    step = -(-len(profile) // parts)
    chunks = [seg(0xE2, b'ICC_PROFILE\x00' + bytes([k + 1, parts]) + profile[k * step:(k + 1) * step])
              for k in range(parts)]
    return b''.join(chunks[k] for k in (range(parts) if only is None else only))


def jpeg(w=1600, h=1200, extra=b'', pad=0, sof=0xC0, tail=b'', scan=None, app0=JFIF):
    """A file with the parts of a JPEG in their order. `extra` goes after the JFIF part; `pad` grows the scan, which
    is by itself as long as the fewest bytes a picture of this size can have."""
    if scan is None:
        scan = b'\x12\x34\xff\x00\x56\xff\xd0\x78' + b'\x55' * (max(0, cm._min_data(w, h) - 8) + pad)
    return (b'\xff\xd8' + app0 + extra +
            seg(0xDB, bytes(65)) + seg(sof, b'\x08' + struct.pack('>HH', h, w) + b'\x01\x01\x11\x00') +
            seg(0xC4, bytes(20)) + seg(0xDA, b'\x01\x01\x00\x00\x3f\x00') + scan + b'\xff\xd9' + tail)


def b64(data):
    return base64.b64encode(data).decode('ascii')


class ReadJpeg(unittest.TestCase):
    def refused(self, data, code):
        with self.assertRaises(Err) as e:
            cm.read_jpeg(data)
        self.assertEqual(e.exception.code, code)

    def test_size_from_the_frame_header(self):
        data = jpeg(1600, 900)
        out, w, h = cm.read_jpeg(data)
        self.assertEqual((w, h), (1600, 900))
        self.assertEqual(out, data)                        # nothing to cut: stored as it came
        self.assertEqual(cm.read_jpeg(jpeg(640, 480, sof=0xC2))[1:], (640, 480))   # progressive

    def test_not_a_jpeg(self):
        self.refused(b'\x89PNG\r\n\x1a\n' + bytes(200), 'bad_photo')
        self.refused(b'', 'bad_photo')
        self.refused(b'\xff\xd8\xff\xd9', 'bad_photo')
        self.refused(jpeg()[:-2], 'bad_photo')             # no end mark
        self.refused(jpeg()[:60] + bytes(40), 'bad_photo')
        self.refused(jpeg(tail=b'hidden after the end'), 'bad_photo')
        self.refused(jpeg().replace(seg(0xC0, b'\x08' + struct.pack('>HH', 1200, 1600) + b'\x01\x01\x11\x00'), b''),
                     'bad_photo')                          # no frame header: no size
        self.refused(jpeg(sof=0xC8), 'bad_photo')
        self.refused(jpeg(extra=seg(0xC0, b'\x08' + struct.pack('>HH', 10, 10) + b'\x01\x01\x11\x00')), 'bad_photo')
        self.refused(jpeg(extra=b'\xff\xe1\xff\xff'), 'bad_photo')                 # a length past the end
        self.refused(jpeg(8, 8), 'bad_photo')

    def test_limits(self):
        self.refused(jpeg(1601, 100), 'photo_big')
        self.refused(jpeg(100, 1601), 'photo_big')
        self.assertEqual(cm.read_jpeg(jpeg(1600, 1600))[1:], (1600, 1600))
        fits = jpeg(pad=0)
        fits = jpeg(pad=cm.PHOTO_MAX_BYTES - len(fits))
        self.assertEqual(len(fits), cm.PHOTO_MAX_BYTES)
        cm.read_jpeg(fits)
        self.refused(jpeg(pad=cm.PHOTO_MAX_BYTES), 'photo_big')

    def test_a_position_is_refused(self):
        for order in ('MM', 'II'):
            self.refused(jpeg(extra=exif(gps=True, order=order)), 'photo_gps')
            self.refused(jpeg(extra=exif(in_sub=True, order=order)), 'photo_gps')
        self.refused(jpeg(extra=seg(0xE1, b'Exif\x00\x00garbage that is no TIFF')), 'photo_gps')
        xmp = b'http://ns.adobe.com/xap/1.0/\x00<x exif:GPSLatitude="47,0.5N"/>'
        self.refused(jpeg(extra=seg(0xE1, xmp)), 'photo_gps')
        # a second Exif part after a clean one is read as well
        self.refused(jpeg(extra=exif() + exif(gps=True)), 'photo_gps')
        # and one that comes after the picture data
        self.refused(jpeg(scan=b'\x12\x34' + exif(gps=True) + seg(0xDA, b'\x01\x01\x00\x00\x3f\x00') + b'\x56'),
                     'photo_gps')

    def test_notes_are_cut_off(self):
        notes = (exif() + seg(0xE1, b'http://ns.adobe.com/xap/1.0/\x00<x tiff:Model="SM-A165F"/>') +
                 seg(0xED, b'Photoshop 3.0\x008BIM caption') + seg(0xFE, b'taken by somebody') +
                 seg(0xE2, b'MPF\x00MM') + seg(0xEC, b'Ducky'))
        colour = icc() + ADOBE
        out, w, h = cm.read_jpeg(jpeg(extra=notes + colour))
        self.assertEqual(out, jpeg(extra=colour))          # the colour parts stay, every note is gone
        for word in (b'Exif', b'SM-A165F', b'caption', b'somebody', b'MPF', b'Ducky'):
            self.assertNotIn(word, out)
        self.assertEqual(cm.read_jpeg(out)[0], out)

    def test_fill_bytes_and_restart_marks(self):
        data = jpeg(64, 64, scan=b'\x01\xff\x00\xff\xd7\x02\xff\xff\xff\x00\x03')
        self.assertEqual(cm.read_jpeg(data)[1:], (64, 64))

    def test_only_the_known_colour_parts_stay(self):
        plain = jpeg()
        # a JFXX part (a small picture of its own) and any other APP0 are cut off; so is a JFIF header that carries
        # a small picture, and an Adobe mark of another size
        for extra in (seg(0xE0, b'JFXX\x00\x13' + b'another picture' * 50), seg(0xE0, b'anything at all ' * 2000),
                      seg(0xEE, b'Adobe\x00' + b'hidden words' * 10), seg(0xEE, b'Other\x00d\x00\x00\x00\x00\x01')):
            out = cm.read_jpeg(jpeg(extra=extra))[0]
            self.assertEqual(out, plain, extra[:12])
        thumb = seg(0xE0, b'JFIF\x00\x01\x01\x00\x00\x01\x00\x01\x01\x01' + b'rgb')
        out = cm.read_jpeg(jpeg(app0=thumb))[0]
        self.assertEqual(out, jpeg(app0=b''))
        self.assertNotIn(b'rgb', out)
        self.assertEqual(cm.read_jpeg(jpeg(app0=b''))[0], jpeg(app0=b''))        # a file without a JFIF part is one

    def test_icc_profile_whole_or_cut_off(self):
        plain = jpeg()
        for parts in (1, 3):
            self.assertEqual(cm.read_jpeg(jpeg(extra=icc(parts=parts)))[0], jpeg(extra=icc(parts=parts)))
        self.assertEqual(cm.read_jpeg(jpeg(extra=icc(parts=3, only=(2, 0, 1))))[0],
                         jpeg(extra=icc(parts=3, only=(2, 0, 1))))               # in any order, each once
        big = icc_profile(cm.ICC_MAX_BYTES)
        self.assertEqual(cm.read_jpeg(jpeg(extra=icc(big, 2)))[0], jpeg(extra=icc(big, 2)))
        bad = (
            seg(0xE2, b'ICC_PROFILE\x00\x01\x01' + b'words that are no profile' * 8),   # no length, no mark
            icc(icc_profile(cm.ICC_MAX_BYTES + 1), 2),                                    # too large
            icc(parts=3, only=(0, 1)),                                                    # a chunk missing
            icc(parts=3, only=(0, 0, 0)),                                                 # the same chunk three times
            seg(0xE2, b'ICC_PROFILE\x00\x02\x01' + icc_profile()),                       # a number past the count
            seg(0xE2, b'ICC_PROFILE\x00'),                                                # no number at all
            icc() + icc(),                                                                # two profiles
        )
        for extra in bad:
            self.assertEqual(cm.read_jpeg(jpeg(extra=extra))[0], plain, extra[:20])

    def test_only_pictures_a_phone_can_show(self):
        for sof in (0xC0, 0xC1, 0xC2):
            self.assertEqual(cm.read_jpeg(jpeg(640, 480, sof=sof))[1:], (640, 480))
        for sof in (0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF):     # lossless, arithmetic
            self.refused(jpeg(sof=sof), 'bad_photo')
        head = lambda body: jpeg().replace(                                            # noqa: E731
            seg(0xC0, b'\x08' + struct.pack('>HH', 1200, 1600) + b'\x01\x01\x11\x00'), seg(0xC0, body))
        size = struct.pack('>HH', 1200, 1600)
        self.refused(head(b'\x0c' + size + b'\x01\x01\x11\x00'), 'bad_photo')         # 12 bits a sample
        self.refused(head(b'\x08' + size + b'\x04' + b'\x01\x11\x00' * 4), 'bad_photo')   # four colours
        self.refused(head(b'\x08' + size + b'\x03\x01\x11\x00'), 'bad_photo')         # three named, one given
        cm.read_jpeg(head(b'\x08' + size + b'\x03' + b'\x01\x22\x00\x02\x11\x01\x03\x11\x01'))

    def test_a_picture_without_its_data(self):
        self.refused(jpeg(1600, 1600, scan=b''), 'bad_photo')                         # an empty scan
        self.refused(jpeg(1600, 1600, scan=b'\x12\x34\x56'), 'bad_photo')
        need = cm._min_data(1600, 1200)
        self.assertEqual(need, 200 * 150 // 8)
        self.refused(jpeg(scan=b'\x55' * (need - 1)), 'bad_photo')                    # cut short
        cm.read_jpeg(jpeg(scan=b'\x55' * need))
        # the data of a progressive picture is counted over all its scans
        two = b'\x55' * (need // 2) + seg(0xDA, b'\x01\x01\x00\x00\x3f\x00') + b'\x55' * (need - need // 2)
        cm.read_jpeg(jpeg(sof=0xC2, scan=two))


class Photos(ts.Base):
    cookie = None

    def login(self):
        body = ('pw=correct+horse+1&code=%s' % admin_mod.totp(self.secret, self.clock.t / 1000)).encode()
        s, _, r = self.call('POST', '/admin/login', body,
                            headers={'Content-Type': 'application/x-www-form-urlencoded'}, raw=True)
        self.assertEqual(s, 303)
        type(self).cookie = r.getheader('Set-Cookie').split(';')[0]

    def adm(self, method, path, body=None, raw=False):
        if self.cookie is None:
            self.login()
        return self.call(method, path, body, headers={'Cookie': self.cookie}, raw=raw)

    def send(self, token, data=None, **kw):
        b = {'kind': 'photo', 'photo': b64(jpeg() if data is None else data)}
        b.update(kw)
        return self.call('POST', '/v1/sites/%s/items' % ISCHGL, b, token)

    def get(self, url, token=None):
        s, b, r = self.call('GET', url, token=token, raw=True)
        return s, b, r

    def files(self):
        return sorted(os.listdir(self.app.community.photo_dir))

    def mine(self, token):
        return self.call('GET', '/v1/me/items', token=token)[1]['items']

    def public(self):
        return [x for x in self.call('GET', '/v1/sites/%s/items' % ISCHGL)[1]['items'] if x['kind'] == 'photo']

    # ----

    def test_1_waits_then_public(self):
        aid, tok = self.new('Dana')
        _, other = self.new('Avi')
        before = self.files()
        picture = jpeg(1200, 1600, extra=exif() + seg(0xFE, b'a note'))
        s, b = self.send(tok, picture, name='The view from Idalp', batch='b1')
        self.assertEqual(s, 200, b)
        self.assertEqual((b['status'], b['points']), ('review', cm.POINTS))
        iid = b['item']
        new = [f for f in self.files() if f not in before]
        self.assertEqual(len(new), 1)
        self.assertRegex(new[0], r'^[0-9a-f]{32}\.jpg$')                       # a name nobody can guess
        self.assertNotIn(iid, new[0])
        with open(os.path.join(self.app.community.photo_dir, new[0]), 'rb') as f:
            stored = f.read()
        self.assertEqual(stored, jpeg(1200, 1600))                            # the notes were cut off
        me = [x for x in self.mine(tok) if x['id'] == iid][0]
        self.assertEqual((me['status'], me['w'], me['h'], me['batch']), ('review', 1200, 1600, 'b1'))
        url = me['photo']
        self.assertEqual(url, '/v1/photos/%s' % new[0])
        self.assertEqual(self.public(), [])
        # while it waits: its sender only
        s, body, r = self.get(url, tok)
        self.assertEqual((s, body, r.getheader('Content-Type'), r.getheader('Cache-Control')),
                         (200, stored, 'image/jpeg', 'no-store'))
        self.assertEqual(self.get(url)[0], 404)
        self.assertEqual(self.get(url, other)[0], 404)
        # the admin sees the picture, and no file name or account
        s, lst = self.adm('GET', '/admin/api/content?tab=review')
        row = [x for x in lst['items'] if x['id'] == iid][0]
        self.assertEqual((row['photo'], row['w'], row['h'], row['kind_he']), (True, 1200, 1600, 'תמונה'))
        self.assertNotIn(new[0][:-4], str(lst))
        self.assertNotIn(aid, str(lst))
        s, body, r = self.adm('GET', '/admin/api/content/%s/photo' % iid, raw=True)
        self.assertEqual((s, body, r.getheader('Cache-Control')), (200, stored, 'no-store'))
        self.assertEqual(self.get('/admin/api/content/%s/photo' % iid)[0], 401)
        # approved: everybody, with the credit
        s, b = self.adm('POST', '/admin/api/content/%s/approve' % iid, {})
        self.assertEqual(s, 200, b)
        shown = self.public()
        self.assertEqual([(x['id'], x['photo'], x['w'], x['h'], x['by'], x['name']) for x in shown],
                         [(iid, url, 1200, 1600, 'Dana', 'The view from Idalp')])
        s, body, r = self.get(url)
        self.assertEqual((s, body), (200, stored))
        self.assertEqual(r.getheader('X-Content-Type-Options'), 'nosniff')
        # taken off the page: the file goes
        s, b = self.adm('POST', '/admin/api/content/%s/remove' % iid, {})
        self.assertEqual(s, 200, b)
        self.assertEqual(self.get(url)[0], 404)
        self.assertEqual(self.get(url, tok)[0], 404)
        self.assertEqual(self.files(), before)
        self.assertEqual(self.public(), [])

    def test_2_refusals(self):
        _, tok = self.new('Noa')
        before = self.files()
        url = '/v1/sites/%s/items' % ISCHGL
        for body, status, code in (
                ({'kind': 'photo'}, 400, 'need_photo'),
                ({'kind': 'photo', 'photo': 'not base64 !!'}, 400, 'bad_photo'),
                ({'kind': 'photo', 'photo': b64(b'GIF89a' + bytes(100))}, 400, 'bad_photo'),
                ({'kind': 'photo', 'photo': b64(jpeg(extra=exif(gps=True)))}, 400, 'photo_gps'),
                ({'kind': 'photo', 'photo': b64(jpeg(2000, 1000))}, 413, 'photo_big'),
                ({'kind': 'photo', 'photo': b64(jpeg(pad=cm.PHOTO_MAX_BYTES))}, 413, 'photo_big'),
                ({'kind': 'photo', 'photo': b64(jpeg()), 'name': 'ab'}, 400, 'bad_title'),
                ({'kind': 'photo', 'photo': b64(jpeg()), 'detail': 'short'}, 400, 'bad_detail'),
                ({'kind': 'photo', 'photo': b64(jpeg()), 'lat': 10.0, 'lon': 10.0}, 400, 'outside_site')):
            s, b = self.call('POST', url, body, tok)
            self.assertEqual((s, b['error']), (status, code), str(body)[:80])
        self.assertTrue(self.call('POST', url, {'kind': 'photo', 'photo': b64(jpeg(extra=exif(gps=True)))},
                                  tok)[1]['he'])
        self.assertEqual(self.files(), before)                                 # nothing refused was stored
        self.assertEqual(self.mine(tok), [])
        # a title, a detail and a point are optional; a photo sent with another kind is not stored
        s, b = self.send(tok)
        self.assertEqual(s, 200, b)
        s, b = self.send(tok, name='Gondola line', detail='Ten minutes at nine', lat=self.lat, lon=self.lon)
        self.assertEqual(s, 200, b)
        n = len(self.files())
        s, b = self.call('POST', url, {'kind': 'tip', 'name': 'A tip', 'detail': 'Ten letters at least',
                                       'photo': b64(jpeg())}, tok)
        self.assertEqual(s, 200, b)
        self.assertEqual(len(self.files()), n)
        self.assertNotIn('photo', [x for x in self.mine(tok) if x['id'] == b['item']][0])

    def test_3_sent_twice_kept_once_and_the_daily_limit(self):
        _, tok = self.new('Gil')
        before = len(self.files())
        s, a = self.send(tok, cid='same0001')
        s, b = self.send(tok, cid='same0001')
        self.assertEqual(a['item'], b['item'])
        self.assertEqual(len(self.files()), before + 1)
        for k in range(cm.PHOTOS_PER_DAY - 1):
            self.assertEqual(self.send(tok)[0], 200)
        s, b = self.send(tok)
        self.assertEqual((s, b['error'], b['he']), (429, 'photos_full', cm.HE_PHOTOS_FULL))
        self.assertEqual(len(self.files()), before + cm.PHOTOS_PER_DAY)         # the refused one left no file
        # the same photo sent again is still answered as kept, and another kind still goes that day
        self.assertEqual(self.send(tok, cid='same0001')[1]['item'], a['item'])
        s, b = self.call('POST', '/v1/sites/%s/items' % ISCHGL,
                         {'kind': 'tip', 'name': 'A tip', 'detail': 'Ten letters at least'}, tok)
        self.assertEqual(s, 200, b)
        # the day's 20 items hold for photos and the rest together
        for k in range(cm.ITEMS_PER_DAY - cm.PHOTOS_PER_DAY - 1):
            self.call('POST', '/v1/sites/%s/items' % ISCHGL,
                      {'kind': 'tip', 'name': 'A tip', 'detail': 'Ten letters at least'}, tok)
        s, b = self.send(tok)
        self.assertEqual((s, b['error']), (429, 'items_full'))

    def test_4_withdraw_and_reject_delete_the_file(self):
        _, tok = self.new('Tal')
        before = self.files()
        s, a = self.send(tok)
        s, b = self.send(tok)
        urls = {x['id']: x['photo'] for x in self.mine(tok)}
        self.assertEqual(len(self.files()), len(before) + 2)
        s, r = self.call('DELETE', '/v1/me/items/%s' % a['item'], token=tok)
        self.assertEqual(s, 200, r)
        self.assertEqual(self.get(urls[a['item']], tok)[0], 404)
        self.assertEqual(len(self.files()), len(before) + 1)
        s, r = self.adm('POST', '/admin/api/content/%s/reject' % b['item'], {'reason': 'offensive'})
        self.assertEqual(s, 200, r)
        self.assertEqual(self.get(urls[b['item']], tok)[0], 404)
        self.assertEqual(self.files(), before)
        me = [x for x in self.mine(tok) if x['id'] == b['item']][0]            # still mine, with the reason, no file
        self.assertEqual((me['status'], me['photo']), ('rejected', None))
        self.assertEqual(self.adm('GET', '/admin/api/content/%s/photo' % b['item'])[0], 404)
        self.assertEqual(self.app.st.one('SELECT photo, batch FROM community_items WHERE id=?', a['item']),
                         (None, None))

    def test_5_account_deleted_takes_every_photo(self):
        aid, tok = self.new('Lee')
        before = self.files()
        s, a = self.send(tok)
        s, b = self.send(tok)
        s, t = self.call('POST', '/v1/sites/%s/items' % ISCHGL,
                         {'kind': 'tip', 'name': 'A tip', 'detail': 'Ten letters at least'}, tok)
        for x in (a, t):
            self.assertEqual(self.adm('POST', '/admin/api/content/%s/approve' % x['item'], {})[0], 200)
        url = [x['photo'] for x in self.public() if x['id'] == a['item']][0]
        self.assertEqual(self.get(url)[0], 200)
        s, r = self.call('DELETE', '/v1/me', token=tok)
        self.assertEqual(s, 200, r)
        self.assertEqual(self.files(), before)                                 # the approved photo too
        self.assertEqual(self.get(url)[0], 404)
        self.assertIsNone(self.app.st.one("SELECT 1 FROM community_items WHERE id IN (?, ?)", a['item'], b['item']))
        # the approved tip stays without the account, as before
        self.assertEqual(self.app.st.one('SELECT account, status FROM community_items WHERE id=?', t['item']),
                         (None, 'approved'))

    def test_6_files_without_an_item_are_swept(self):
        _, tok = self.new('Ron')
        s, a = self.send(tok)
        d = self.app.community.photo_dir
        kept = self.files()
        stray = os.path.join(d, 'f' * 32 + '.jpg')
        part = os.path.join(d, 'e' * 32 + '.part')
        for p in (stray, part):
            with open(p, 'wb') as f:
                f.write(b'x')
        self.assertEqual(self.app.community.sweep_orphans(), 0)                # too new: may be on its way in
        self.assertEqual(self.app.community.sweep_orphans(os.path.getmtime(stray) + 3601), 2)
        self.assertEqual(self.files(), kept)
        self.app.st.sweep()                                                    # the minute sweep keeps working
        self.assertEqual(self.files(), kept)

    def test_8_room_for_photos(self):
        """The photos share the volume of the database: each bound refuses before a file is written."""
        c, st = self.app.community, self.app.st
        before = self.files()
        keep = {k: getattr(cm, k) for k in ('PHOTOS_WAITING_ACCOUNT', 'PHOTOS_WAITING_SITE', 'PHOTOS_WAITING_ALL',
                                            'PHOTO_STORE_MAX_BYTES')}
        free = c.disk_free
        try:
            st.q("UPDATE community_items SET status='withdrawn', photo=NULL, photo_bytes=NULL WHERE photo IS NOT NULL")
            _, tok = self.new('Ziv')
            _, other = self.new('Ora')
            cm.PHOTOS_WAITING_ACCOUNT = 2
            self.assertEqual(self.send(tok)[0], 200)
            s, a = self.send(tok)
            self.assertEqual(s, 200, a)
            self.assertEqual(st.one('SELECT photo_bytes FROM community_items WHERE id=?', a['item'])[0], len(jpeg()))
            s, b = self.send(tok)                              # two of mine wait: a third does not
            self.assertEqual((s, b['error'], b['he']), (429, 'photos_waiting', cm.HE_PHOTOS_WAITING))
            self.assertEqual(self.send(other)[0], 200)         # somebody else still may
            # one decided (here: taken back) makes room again
            self.assertEqual(self.call('DELETE', '/v1/me/items/%s' % a['item'], token=tok)[0], 200)
            self.assertEqual(self.send(tok)[0], 200)
            cm.PHOTOS_WAITING_ACCOUNT = keep['PHOTOS_WAITING_ACCOUNT']
            # the site, then the whole server: 3 wait now
            cm.PHOTOS_WAITING_SITE = 3
            s, b = self.send(other)
            self.assertEqual((s, b['error'], b['he']), (429, 'photos_busy', cm.HE_PHOTOS_BUSY))
            cm.PHOTOS_WAITING_SITE, cm.PHOTOS_WAITING_ALL = keep['PHOTOS_WAITING_SITE'], 3
            self.assertEqual(self.send(other)[1]['error'], 'photos_busy')
            cm.PHOTOS_WAITING_ALL = keep['PHOTOS_WAITING_ALL']
            # the stored bytes: a row older than the size column counts as the largest photo
            st.q('UPDATE community_items SET photo_bytes=NULL WHERE photo IS NOT NULL')
            cm.PHOTO_STORE_MAX_BYTES = 4 * cm.PHOTO_MAX_BYTES - 1
            self.assertEqual(self.send(other)[1]['error'], 'photos_busy')
            cm.PHOTO_STORE_MAX_BYTES = 4 * cm.PHOTO_MAX_BYTES
            self.assertEqual(self.send(other)[0], 200)
            cm.PHOTO_STORE_MAX_BYTES = keep['PHOTO_STORE_MAX_BYTES']
            # the volume: the room kept for the database is never written into
            n = len(self.files())
            c.disk_free = lambda: cm.PHOTO_DISK_RESERVE + cm.PHOTO_MAX_BYTES - 1
            s, b = self.send(other)
            self.assertEqual((s, b['error']), (507, 'photo_store'))

            def broken():
                raise OSError('no volume')
            c.disk_free = broken
            self.assertEqual(self.send(other)[0], 507)
            self.assertEqual(len(self.files()), n)
            # the other kinds do not wait for room
            s, b = self.call('POST', '/v1/sites/%s/items' % ISCHGL,
                             {'kind': 'tip', 'name': 'A tip', 'detail': 'Ten letters at least'}, other)
            self.assertEqual(s, 200, b)
            c.disk_free = lambda: cm.PHOTO_DISK_RESERVE + cm.PHOTO_MAX_BYTES
            self.assertEqual(self.send(other)[0], 200)
        finally:
            for k, v in keep.items():
                setattr(cm, k, v)
            c.disk_free = free
        self.assertGreater(free(), 0)                          # the real volume answers
        # the bounds together stay far inside the 1 GB volume
        self.assertLessEqual(cm.PHOTOS_WAITING_ALL * cm.PHOTO_MAX_BYTES, cm.PHOTO_STORE_MAX_BYTES)
        self.assertLess(cm.PHOTOS_PER_DAY, cm.ITEMS_PER_DAY)
        self.assertGreaterEqual(len(self.files()), len(before))

    def test_7_admin_page_draws_the_picture(self):
        self.assertIn(cm.ADMIN_PHOTO_AT, admin_mod.CONTENT_HTML)               # where the line is put in
        s, html = self.adm('GET', '/admin/content')
        self.assertEqual(s, 200)
        html = html.decode('utf-8')
        self.assertEqual(html.count(cm.ADMIN_PHOTO_JS), 1)
        self.assertEqual(cm.content_html(html), html)


if __name__ == '__main__':
    unittest.main()
