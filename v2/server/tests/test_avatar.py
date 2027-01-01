""""הדמות שלי" over HTTP (spec 05, "נתונים ושרת"): the nine values with the time of the save, the later save wins,
and the group sees the figure. Synthetic values only.
"""
import os
import sys
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

from test_server import Base  # noqa: E402

# who, age, skin, helmet, lens, jacket, gloves, pants, skis (the order of spec 05's rows)
WOMAN_VIOLET = [1, 0, 1, 0, 0, 3, 4, 0, 0]
MAN_RED = [0, 0, 1, 0, 0, 1, 4, 0, 0]


class AvatarTest(Base):
    def fresh(self):
        s, b = self.call('POST', '/v1/account', {'lang': 'he', 'app': '2.0'})
        self.assertEqual(s, 200)
        return b['account'], b['token']

    def test_a_save_comes_back_with_its_time(self):
        _, tok = self.fresh()
        s, me = self.call('GET', '/v1/me', token=tok)
        self.assertEqual((me['avatar'], me['avatar_t']), (None, None))
        t = self.clock.t - 5_000
        s, r = self.call('PUT', '/v1/me', {'name': 'Dana', 'avatar': WOMAN_VIOLET, 'avatar_t': t}, tok)
        self.assertEqual((s, r), (200, {'ok': True}))
        me = self.call('GET', '/v1/me', token=tok)[1]
        self.assertEqual((me['name'], me['avatar'], me['avatar_t']), ('Dana', WOMAN_VIOLET, t))

    def test_the_later_save_wins(self):
        _, tok = self.fresh()
        t = self.clock.t - 10_000
        self.call('PUT', '/v1/me', {'avatar': WOMAN_VIOLET, 'avatar_t': t}, tok)
        # a save made earlier on another phone, sent after it (it waited for signal): refused, the kept one comes back
        s, r = self.call('PUT', '/v1/me', {'avatar': MAN_RED, 'avatar_t': t - 60_000}, tok)
        self.assertEqual((s, r['ok'], r['avatar'], r['avatar_t']), (200, True, WOMAN_VIOLET, t))
        self.assertEqual(self.call('GET', '/v1/me', token=tok)[1]['avatar'], WOMAN_VIOLET)
        # a later one replaces it
        s, r = self.call('PUT', '/v1/me', {'avatar': MAN_RED, 'avatar_t': t + 1_000}, tok)
        self.assertEqual(r, {'ok': True})
        self.assertEqual(self.call('GET', '/v1/me', token=tok)[1]['avatar'], MAN_RED)

    def test_a_phone_clock_ahead_does_not_win_for_ever(self):
        _, tok = self.fresh()
        self.call('PUT', '/v1/me', {'avatar': WOMAN_VIOLET, 'avatar_t': self.clock.t + 86_400_000}, tok)
        me = self.call('GET', '/v1/me', token=tok)[1]
        self.assertEqual(me['avatar_t'], self.clock.t)             # no save is later than the server's now
        self.clock.t += 1_000
        self.call('PUT', '/v1/me', {'avatar': MAN_RED, 'avatar_t': self.clock.t}, tok)
        self.assertEqual(self.call('GET', '/v1/me', token=tok)[1]['avatar'], MAN_RED)

    def test_a_save_without_a_time_is_now(self):
        _, tok = self.fresh()
        self.call('PUT', '/v1/me', {'avatar': WOMAN_VIOLET}, tok)
        self.assertEqual(self.call('GET', '/v1/me', token=tok)[1]['avatar_t'], self.clock.t)

    def test_rows_added_later_fit_and_bad_values_do_not(self):
        _, tok = self.fresh()
        longer = WOMAN_VIOLET + [2, 5]                                # a snowboard row of a later app
        self.assertEqual(self.call('PUT', '/v1/me', {'avatar': longer}, tok)[1], {'ok': True})
        self.assertEqual(self.call('GET', '/v1/me', token=tok)[1]['avatar'], longer)
        for bad in ([1] * 8, [1] * 17, [1, 2, 3, 4, 5, 6, 7, 8, 64], [1, 2, 3, 4, 5, 6, 7, 8, -1],
                    [True] * 9, 'abc', [1.5] * 9):
            s, r = self.call('PUT', '/v1/me', {'avatar': bad}, tok)
            self.assertEqual((s, r['error']), (400, 'bad_avatar'), bad)
        s, r = self.call('PUT', '/v1/me', {'avatar': WOMAN_VIOLET, 'avatar_t': 'soon'}, tok)
        self.assertEqual((s, r['error']), (400, 'bad_avatar'))
        # a refused save changed nothing, the name of the same call included
        s, r = self.call('PUT', '/v1/me', {'name': 'Noa', 'avatar': [1], 'avatar_t': 5}, tok)
        self.assertEqual(s, 400)
        me = self.call('GET', '/v1/me', token=tok)[1]
        self.assertEqual((me['name'], me['avatar']), (None, longer))

    def test_the_display_name_is_letters_digits_space_and_hyphen(self):
        _, tok = self.fresh()
        for good in ('Dana', 'דנה כהן', 'Yoav-2', 'Zoë 7', "ג'ו", 'צ\u05f3רלי', '  Noa  '):
            s, r = self.call('PUT', '/v1/me', {'name': good}, tok)
            self.assertEqual((s, r), (200, {'ok': True}), good)
            self.assertEqual(self.call('GET', '/v1/me', token=tok)[1]['name'], good.strip())
        for bad in ('<b>x</b>', 'Dana!', 'a.b', 'Dan\u2620', 'Da\u0000na', 'Da\u200fna', 'Dan_a', 'x', 'a' * 17):
            s, r = self.call('PUT', '/v1/me', {'name': bad}, tok)
            self.assertEqual((s, r['error']), (400, 'bad_name'), repr(bad))
        # a refused name changed nothing
        self.assertEqual(self.call('GET', '/v1/me', token=tok)[1]['name'], 'Noa')
        # the rule is the display name's only: a group's name keeps its own (spec 05: 2 to 24 characters)
        self.call('PUT', '/v1/me', {'name': 'Anna'}, tok)
        s, g = self.call('POST', '/v1/groups', {'name': 'החבר׳ה באישגל!'}, tok)
        self.assertEqual(s, 200)

    def test_the_group_sees_the_figure(self):
        a, ta = self.new('Anna')
        b, tb = self.new('Ben')
        g = self.call('POST', '/v1/groups', {'name': 'Synthetic 1'}, ta)[1]
        self.call('POST', '/v1/join', {'code': g['invite']['code']}, tb)
        self.call('PUT', '/v1/me', {'avatar': WOMAN_VIOLET, 'avatar_t': self.clock.t}, ta)
        view = self.call('GET', '/v1/group', token=tb)[1]['group']
        anna = next(m for m in view['members'] if m['id'] == a)
        self.assertEqual(anna['avatar'], WOMAN_VIOLET)
        # the time of the save stays with the owner: friends get the figure only
        self.assertNotIn('avatar_t', anna)


if __name__ == '__main__':
    unittest.main()
