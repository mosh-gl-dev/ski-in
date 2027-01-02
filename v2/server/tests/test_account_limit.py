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
        self.assertIsNone(refused(s, '2001:db8:1:3::1'))
        s.take('198.51.100.4')
        s.take('::ffff:198.51.100.4')
        self.assertEqual(refused(s, '198.51.100.4').code, 'too_many')

    def test_all_networks_together(self):
        s = su.Signup(self.clock, all_hour=5)
        for i in range(5):
            s.take('198.51.100.%d' % i)
        e = refused(s, '198.51.100.200')
        self.assertEqual((e.status, e.code, e.he), (429, 'busy', su.HE_BUSY))
        self.clock.t += HOUR
        self.assertIsNone(refused(s, '198.51.100.200'))

    def test_a_blocked_network_is_told_so_even_when_all_are_full(self):
        s = su.Signup(self.clock, net_hour=1, all_hour=1)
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
        with s.lock:
            s.nets.clear()
            s.all[:] = [0, 0]
        self.keep = (s.net_hour, s.net_day, s.all_hour)

    def tearDown(self):
        s = self.app.signup
        s.net_hour, s.net_day, s.all_hour = self.keep
        self.clock.t = T0

    def make(self, ip):
        return self.call('POST', '/v1/account', {'lang': 'he', 'app': '2.0'}, headers={'Fly-Client-IP': ip})

    def test_the_server_uses_the_numbers_of_the_module(self):
        s = self.app.signup
        self.assertEqual((s.net_hour, s.net_day, s.all_hour), (su.NET_HOUR, su.NET_DAY, su.ALL_HOUR))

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

    def test_busy_for_everybody_at_the_ceiling(self):
        self.app.signup.all_hour = 2
        self.assertEqual(self.make('203.0.113.60')[0], 200)
        self.assertEqual(self.make('203.0.113.61')[0], 200)
        s, b = self.make('203.0.113.62')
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
