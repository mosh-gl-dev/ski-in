"""The limit on new accounts (skiin/signup.py; POST /v1/account).

    cd v2/server && python -I -X utf8 -m unittest discover -s tests -p test_account_limit.py
"""
import os
import sys
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

from test_server import Base, Clock, T0  # noqa: E402
from skiin import signup as su  # noqa: E402
from skiin.store import Err  # noqa: E402

HOUR = 3_600_000


def refused(s, ip):
    try:
        s.take(ip)
    except Err as e:
        return e
    return None


class SignupRules(unittest.TestCase):
    def setUp(self):
        self.clock = Clock(T0)

    def test_the_numbers_leave_room_for_a_resort_wifi_and_stop_a_script(self):
        self.assertGreaterEqual(su.NET_HOUR, 500)          # hundreds of real first starts behind one address
        self.assertLessEqual(su.NET_DAY, 5_000)            # a script on one address: not "thousands" a day
        self.assertGreater(su.ALL_HOUR, su.NET_HOUR * 10)  # one network never closes the door for everybody
        self.assertGreaterEqual(su.FEW_HOUR, 2)            # a home with two new phones is let in during a flood
        self.assertGreaterEqual(su.ALL_HARD, su.ALL_HOUR * 2)
        # the ceiling needs this many wide networks in an hour, not 17
        self.assertGreaterEqual((su.ALL_HARD - su.ALL_HOUR) // su.FEW_HOUR, 1_000)

    def test_a_full_hour_of_one_network_is_let_in_and_the_next_is_refused(self):
        s = su.Signup(self.clock)
        for _ in range(su.NET_HOUR):
            s.take('203.0.113.7')
        e = refused(s, '203.0.113.7')
        self.assertEqual((e.status, e.code, e.he), (429, 'too_many', su.HE_MANY))
        self.assertIsNone(refused(s, '203.0.113.8'))       # the address beside it is another network

    def test_the_hour_ends_whatever_is_sent_meanwhile(self):
        s = su.Signup(self.clock, net_hour=3)
        for _ in range(3):
            s.take('203.0.113.7')
        self.clock.t += HOUR - 1
        for _ in range(50):                                # refused calls are not counted and move nothing
            self.assertIsNotNone(refused(s, '203.0.113.7'))
        self.clock.t += 1
        self.assertIsNone(refused(s, '203.0.113.7'))

    def test_the_24_hours_of_one_network(self):
        s = su.Signup(self.clock, net_hour=3, net_day=7)
        for _ in range(2):                                 # 3 an hour, twice: 6
            for _ in range(3):
                s.take('203.0.113.7')
            self.clock.t += HOUR
        s.take('203.0.113.7')                              # the seventh
        self.clock.t += HOUR
        self.assertEqual(refused(s, '203.0.113.7').code, 'too_many')
        self.clock.t = T0 + 24 * HOUR
        self.assertIsNone(refused(s, '203.0.113.7'))

    def test_an_ipv6_network_is_its_64_and_a_mapped_address_is_the_ipv4(self):
        s = su.Signup(self.clock, net_hour=2)
        s.take('2001:db8:1:2::1')
        s.take('2001:db8:1:2:aaaa:bbbb:cccc:dddd')
        self.assertEqual(refused(s, '2001:db8:1:2::99').code, 'too_many')
        s = su.Signup(self.clock, net_hour=2, net_day=100)
        s.take('2001:db8:1:2::1')
        s.take('2001:db8:2:2::1')                          # the same /64 number in another /48: another network
        self.assertIsNone(refused(s, '2001:db8:3:2::1'))
        s.take('198.51.100.4')
        s.take('::ffff:198.51.100.4')
        self.assertEqual(refused(s, '198.51.100.4').code, 'too_many')

    def test_the_48_of_ipv6_is_counted_beside_its_64s(self):
        self.assertEqual(su.nets_of('2001:db8:1:2:aaaa::1'), ('2001:db8:1:2::/64', '2001:db8:1::/48'))
        self.assertEqual(su.nets_of('198.51.100.4'), ('198.51.100.4', '198.51.100.4'))
        self.assertEqual(su.nets_of('::ffff:198.51.100.4'), ('198.51.100.4', '198.51.100.4'))
        self.assertEqual(su.nets_of(None), ('', ''))
        s = su.Signup(self.clock, net_hour=4, net_day=6)
        for i in range(4):                                 # four /64s of one /56: one line, one wide network
            s.take('2001:db8:1:%x::1' % i)
        self.assertEqual(refused(s, '2001:db8:1:ff00::1').code, 'too_many')
        self.assertIsNone(refused(s, '2001:db8:2::1'))     # the /48 beside it
        self.clock.t += HOUR
        s.take('2001:db8:1:10::1')
        s.take('2001:db8:1:11::1')                         # the sixth of the /48 in 24 hours
        self.clock.t += HOUR
        self.assertEqual(refused(s, '2001:db8:1:12::1').code, 'too_many')
        # an IPv4 address is counted once, not as a network and again as its wide network
        s = su.Signup(self.clock, net_hour=4)
        for _ in range(4):
            s.take('198.51.100.9')
        self.assertEqual(refused(s, '198.51.100.9').code, 'too_many')

    def test_a_flood_of_a_few_networks_does_not_close_the_door(self):
        # 17 /64s, each under its own limit, filled the count of all networks (and 17 IPv4 addresses do the same)
        s = su.Signup(self.clock)
        made = 0
        for i in range(40):
            for _ in range(su.NET_HOUR):
                if refused(s, '2001:db8:%x:1::1' % i) is None:
                    made += 1
        self.assertEqual(made, su.ALL_HOUR + (40 - 17) * su.FEW_HOUR)   # 16 full /48s, 400 of the 17th, then 5 each
        self.assertEqual(refused(s, '2001:db8:3:1::1').code, 'too_many')    # a full one
        self.assertEqual(refused(s, '2001:db8:20:1::1').code, 'busy')       # one that made its few
        for i in range(su.FEW_HOUR):                       # a new phone at home and the ones beside it
            self.assertIsNone(refused(s, '203.0.113.7'), i)
        self.assertEqual(refused(s, '203.0.113.7').code, 'busy')
        self.assertIsNone(refused(s, '2a00:1:2:3::1'))
        # the /64s of one /48 are one network here: its few are not one each
        for i in range(su.FEW_HOUR - 1):
            self.assertIsNone(refused(s, '2a00:1:2:%x::1' % (i + 4)))
        self.assertEqual(refused(s, '2a00:1:2:99::1').code, 'busy')

    def test_the_ceiling_is_for_everybody(self):
        s = su.Signup(self.clock, all_hour=3, few=2, all_hard=6)
        for i in range(6):
            self.assertIsNone(refused(s, '198.51.100.%d' % i))
        e = refused(s, '198.51.100.200')
        self.assertEqual((e.status, e.code, e.he), (429, 'busy', su.HE_BUSY))
        self.assertEqual(s.total, 6)                       # a refused call is not counted

    def test_the_60_minutes_of_all_networks_slide(self):
        s = su.Signup(self.clock, all_hour=4, few=0)
        s.take('198.51.100.1')
        s.take('198.51.100.2')
        self.clock.t += 40 * 60_000
        s.take('198.51.100.3')
        s.take('198.51.100.4')
        self.assertEqual(refused(s, '198.51.100.5').code, 'busy')
        self.clock.t += 20 * 60_000                        # an hour after the first two: room for two, not for four
        self.assertIsNone(refused(s, '198.51.100.5'))
        self.assertIsNone(refused(s, '198.51.100.6'))
        self.assertEqual(refused(s, '198.51.100.7').code, 'busy')
        self.clock.t += 40 * 60_000
        self.assertIsNone(refused(s, '198.51.100.7'))
        self.assertEqual(s.total, sum(n for _, n in s.mins))
        self.clock.t -= 10 * HOUR                          # a clock that went back blocks nobody
        self.assertIsNone(refused(s, '198.51.100.8'))
        self.assertEqual((s.total, len(s.mins)), (1, 1))

    def test_all_networks_together(self):
        s = su.Signup(self.clock, all_hour=5, few=0)
        for i in range(5):
            s.take('198.51.100.%d' % i)
        e = refused(s, '198.51.100.200')
        self.assertEqual((e.status, e.code, e.he), (429, 'busy', su.HE_BUSY))
        self.clock.t += HOUR
        self.assertIsNone(refused(s, '198.51.100.200'))

    def test_a_blocked_network_is_told_so_even_when_all_are_full(self):
        s = su.Signup(self.clock, net_hour=1, all_hour=1, few=0)
        s.take('198.51.100.1')
        self.assertEqual(refused(s, '198.51.100.1').code, 'too_many')
        self.assertEqual(refused(s, '198.51.100.2').code, 'busy')

    def test_the_memory_is_bounded_and_emptied(self):
        s = su.Signup(self.clock, nets_max=100)
        for i in range(1000):
            s.take('10.1.%d.%d' % (i // 256, i % 256))
        self.assertEqual(len(s.nets), 100)
        self.assertIn('10.1.3.231', s.nets)                # the last ones stay
        self.clock.t += 24 * HOUR - 1
        s.sweep()
        self.assertEqual(len(s.nets), 100)
        self.clock.t += 1
        s.sweep()
        self.assertEqual(len(s.nets), 0)
        self.assertEqual((s.total, len(s.mins)), (0, 0))   # the minutes of all networks leave too
        s = su.Signup(self.clock, nets_max=100)
        for i in range(1000):                              # a /64 and its /48 are two entries
            s.take('2001:db8:%x:1::1' % i)
        self.assertEqual(len(s.nets), 100)

    def test_a_clock_that_went_back_blocks_nobody_for_ever(self):
        s = su.Signup(self.clock, net_hour=1)
        s.take('198.51.100.1')
        self.clock.t -= 10 * HOUR
        self.assertIsNone(refused(s, '198.51.100.1'))

    def test_an_address_that_is_no_address(self):
        s = su.Signup(self.clock, net_hour=1)
        s.take(None)
        self.assertEqual(refused(s, '').code, 'too_many')  # both are "no address": one network


class SignupOverHttp(Base):
    def setUp(self):
        self.clock.t = T0
        s = self.app.signup
        s.reset()
        self.keep = (s.net_hour, s.net_day, s.all_hour, s.few, s.all_hard)

    def tearDown(self):
        s = self.app.signup
        s.net_hour, s.net_day, s.all_hour, s.few, s.all_hard = self.keep
        s.reset()
        self.clock.t = T0

    def make(self, ip):
        return self.call('POST', '/v1/account', {'lang': 'he', 'app': '2.0'}, headers={'Fly-Client-IP': ip})

    def test_the_server_uses_the_numbers_of_the_module(self):
        s = self.app.signup
        self.assertEqual((s.net_hour, s.net_day, s.all_hour), (su.NET_HOUR, su.NET_DAY, su.ALL_HOUR))
        self.assertEqual((s.few, s.all_hard), (su.FEW_HOUR, su.ALL_HARD))

    def test_429_in_the_usual_shape_and_no_account_is_made(self):
        self.app.signup.net_hour = 3
        for _ in range(3):
            s, b = self.make('203.0.113.50')
            self.assertEqual(s, 200)
            self.assertEqual(self.call('GET', '/v1/me', token=b['token'])[0], 200)
        n = self.app.st.one('SELECT COUNT(*) FROM accounts')[0]
        s, b = self.make('203.0.113.50')
        self.assertEqual(s, 429)
        self.assertEqual(b, {'ok': False, 'error': 'too_many', 'he': su.HE_MANY})
        self.assertEqual(self.app.st.one('SELECT COUNT(*) FROM accounts')[0], n)
        self.assertEqual(self.make('203.0.113.51')[0], 200)            # another network is not touched
        self.clock.t += HOUR
        self.assertEqual(self.make('203.0.113.50')[0], 200)

    def test_busy_for_a_busy_network_and_at_the_ceiling_for_everybody(self):
        g = self.app.signup
        g.all_hour, g.few, g.all_hard = 2, 1, 4
        self.assertEqual(self.make('203.0.113.60')[0], 200)
        self.assertEqual(self.make('203.0.113.61')[0], 200)
        s, b = self.make('203.0.113.60')                               # it made one already: busy
        self.assertEqual((s, b), (429, {'ok': False, 'error': 'busy', 'he': su.HE_BUSY}))
        self.assertEqual(self.make('203.0.113.62')[0], 200)            # a network that made none is let in
        self.assertEqual(self.make('203.0.113.63')[0], 200)
        s, b = self.make('203.0.113.64')                               # the ceiling
        self.assertEqual((s, b), (429, {'ok': False, 'error': 'busy', 'he': su.HE_BUSY}))

    def test_an_account_that_exists_is_never_refused(self):
        s, b = self.make('203.0.113.70')
        self.app.signup.net_hour = 1
        self.assertEqual(self.make('203.0.113.70')[0], 429)
        h = {'Fly-Client-IP': '203.0.113.70'}
        self.assertEqual(self.call('GET', '/v1/me', token=b['token'], headers=h)[0], 200)
        self.assertEqual(self.call('POST', '/v1/move/code', {}, b['token'], h)[0], 200)

    def test_the_sweep_empties_the_memory(self):
        self.make('203.0.113.80')
        self.assertEqual(len(self.app.signup.nets), 1)
        self.clock.t += 24 * HOUR
        self.app.st.sweep()
        self.assertEqual(len(self.app.signup.nets), 0)


if __name__ == '__main__':
    unittest.main()
