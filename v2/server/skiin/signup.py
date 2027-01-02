"""How many new accounts may be made (POST /v1/account, which needs no token; not in the spec).

An account is made by the app alone, at its first start with reception (spec 12: "חשבון אנונימי נוצר לבד בפתיחה
הראשונה שיש בה קליטה"), once a phone. So the numbers are far above what real phones do and far below what a script
does:

- one network: 600 an hour and 2,000 in 24 hours. A resort's Wi-Fi, a hotel or a mobile operator puts hundreds of
  phones behind one address, and on a holiday morning many of them open the app for the first time; 600 first starts
  in one hour from one address is more than a full gondola queue installing together. A script on one address stops
  at 2,000 accounts a day. A network is an IPv4 address, or the /64 of an IPv6 address (handover.net_of).
- all networks together: 10,000 an hour. It bounds what a flood from many addresses can write to the database
  (an account row is about 200 bytes); while it holds, a real new phone gets "השרת עמוס" and the app tries again.

A refused call is not counted, so a block ends an hour (or 24 hours) after the window began, whatever is sent
meanwhile. Everything is in memory, written nowhere, and gone on a restart. The memory is bounded: one small entry
a network, 50,000 networks at most (the one unused for the longest goes first), and an entry leaves when its 24
hours are over.
"""
import collections
import threading

from .handover import net_of
from .store import Err

HOUR_MS = 3_600_000
DAY_MS = 24 * HOUR_MS
NET_HOUR = 600                  # not in the spec: new accounts of one network in an hour
NET_DAY = 2_000                 # not in the spec: new accounts of one network in 24 hours
ALL_HOUR = 10_000               # not in the spec: new accounts of all networks together in an hour
NETS_MAX = 50_000               # the memory never grows past this many networks

HE_MANY = 'נפתחו יותר מדי חשבונות חדשים מהרשת הזאת. נסה שוב מאוחר יותר'
HE_BUSY = 'השרת עמוס כרגע. נסה שוב בעוד כמה דקות'              # the text of handover.HE_BUSY


class Signup:
    def __init__(self, clock, net_hour=NET_HOUR, net_day=NET_DAY, all_hour=ALL_HOUR, nets_max=NETS_MAX):
        self.clock = clock
        self.net_hour, self.net_day, self.all_hour, self.nets_max = net_hour, net_day, all_hour, nets_max
        self.lock = threading.Lock()                   # held for a few dictionary steps; nothing is called inside
        # network -> [the hour began, made in it, the 24 hours began, made in them]; the longest unused first
        self.nets = collections.OrderedDict()
        self.all = [0, 0]                              # the hour of all networks began, made in it

    def take(self, ip):
        """One new account from `ip` is about to be made: counted, or 429 `too_many` (this network) or `busy`
        (all of them) and nothing is counted."""
        now = self.clock()
        net = net_of(ip)
        with self.lock:
            e = self.nets.get(net) or [now, 0, now, 0]
            if not 0 <= now - e[0] < HOUR_MS:          # over, or the clock went back
                e[0], e[1] = now, 0
            if not 0 <= now - e[2] < DAY_MS:
                e[2], e[3] = now, 0
            if e[1] >= self.net_hour or e[3] >= self.net_day:
                raise Err(429, 'too_many', HE_MANY)
            a = self.all
            if not 0 <= now - a[0] < HOUR_MS:
                a[0], a[1] = now, 0
            if a[1] >= self.all_hour:
                raise Err(429, 'busy', HE_BUSY)
            e[1] += 1
            e[3] += 1
            a[1] += 1
            self.nets[net] = e
            self.nets.move_to_end(net)
            while len(self.nets) > self.nets_max:
                self.nets.popitem(last=False)

    def sweep(self):
        """A step of the minute sweep: networks whose 24 hours are over leave the memory."""
        now = self.clock()
        with self.lock:
            for net in [n for n, e in self.nets.items() if not 0 <= now - e[2] < DAY_MS]:
                del self.nets[net]
