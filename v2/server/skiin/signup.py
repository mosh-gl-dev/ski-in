"""How many new accounts may be made (POST /v1/account, which needs no token; not in the spec).

An account is made by the app alone, at its first start with reception (spec 12: "חשבון אנונימי נוצר לבד בפתיחה
הראשונה שיש בה קליטה"), once a phone. So the numbers are far above what real phones do and far below what a script
does:

- one network: 600 an hour and 2,000 in 24 hours. A resort's Wi-Fi, a hotel or a mobile operator puts hundreds of
  phones behind one address, and on a holiday morning many of them open the app for the first time; 600 first starts
  in one hour from one address is more than a full gondola queue installing together. A script on one address stops
  at 2,000 accounts a day. A network is an IPv4 address, or the /64 of an IPv6 address (handover.net_of).
- one wide network, the /48 of an IPv6 address: the same 600 and 2,000, counted beside its /64s. A home line or a
  rented server often has a /56 or a /48, which is hundreds or thousands of /64s; without this level each of them
  would be a network of its own. An IPv4 address is its own wide network (counted once).
- all networks together: 10,000 in any 60 minutes. Above it, a wide network that made 5 accounts or more in its
  hour gets "השרת עמוס" and the app tries again; one that made fewer is still let in, so a flood from a few networks
  does not close the door for a new phone at home or on its own mobile address.
- the ceiling: 20,000 in any 60 minutes, for everybody. It bounds what a flood from many addresses can write to the
  database (an account row is about 200 bytes). To reach it a flood needs 2,000 wide networks in an hour.

The 60 minutes of all networks slide (counted by the minute), so a full count does not empty at once at the start
of an hour. A refused call is not counted, so a block of one network ends an hour (or 24 hours) after its window
began, whatever is sent meanwhile. Everything is in memory, written nowhere, and gone on a restart. The memory is
bounded: one small entry a network, 50,000 entries at most (the one unused for the longest goes first), and an
entry leaves when its 24 hours are over.
"""
import collections
import ipaddress
import threading

from .handover import net_of
from .store import Err

MINUTE_MS = 60_000
HOUR_MS = 3_600_000
DAY_MS = 24 * HOUR_MS
NET_HOUR = 600                  # not in the spec: new accounts of one network in an hour
NET_DAY = 2_000                 # not in the spec: new accounts of one network in 24 hours
ALL_HOUR = 10_000               # not in the spec: new accounts of all networks in 60 minutes, for a busy network
FEW_HOUR = 5                    # not in the spec: a wide network that made fewer in its hour is let in above ALL_HOUR
ALL_HARD = 20_000               # not in the spec: new accounts of all networks in 60 minutes, for everybody
NETS_MAX = 50_000               # the memory never grows past this many entries
WIDE_BITS = 48                  # the wide network of an IPv6 address

HE_MANY = 'נפתחו יותר מדי חשבונות חדשים מהרשת הזאת. נסה שוב מאוחר יותר'
HE_BUSY = 'השרת עמוס כרגע. נסה שוב בעוד כמה דקות'              # the text of handover.HE_BUSY


def nets_of(ip):
    """The networks an address is counted by: (its network, its wide network). The two are the same for an IPv4
    address and for what is no address."""
    net = net_of(ip)
    if net.endswith('/64'):
        try:
            a = int(ipaddress.IPv6Address(net[:-3]))
        except ValueError:
            return net, net
        shift = 128 - WIDE_BITS
        return net, '%s/%d' % (ipaddress.IPv6Address(a >> shift << shift), WIDE_BITS)
    return net, net


class Signup:
    def __init__(self, clock, net_hour=NET_HOUR, net_day=NET_DAY, all_hour=ALL_HOUR, nets_max=NETS_MAX,
                 few=FEW_HOUR, all_hard=ALL_HARD):
        self.clock = clock
        self.net_hour, self.net_day, self.all_hour, self.nets_max = net_hour, net_day, all_hour, nets_max
        self.few, self.all_hard = few, all_hard
        self.lock = threading.Lock()                   # held for a few dictionary steps; nothing is called inside
        # network (or wide network) -> [the hour began, made in it, the 24 hours began, made in them]; the longest
        # unused first
        self.nets = collections.OrderedDict()
        self.mins = collections.deque()                # [minute, made in it] of all networks, the last 60 minutes
        self.total = 0                                 # the sum of `mins`

    def _entry(self, key, now):
        e = self.nets.get(key) or [now, 0, now, 0]
        if not 0 <= now - e[0] < HOUR_MS:              # over, or the clock went back
            e[0], e[1] = now, 0
        if not 0 <= now - e[2] < DAY_MS:
            e[2], e[3] = now, 0
        return e

    def _made(self, minute):
        """How many all networks made in the 60 minutes that end with `minute`."""
        m = self.mins
        while m and m[0][0] <= minute - 60:
            self.total -= m.popleft()[1]
        while m and m[-1][0] > minute:                 # the clock went back
            self.total -= m.pop()[1]
        return self.total

    def reset(self):
        """Forgets every count (the tests)."""
        with self.lock:
            self.nets.clear()
            self.mins.clear()
            self.total = 0

    def take(self, ip):
        """One new account from `ip` is about to be made: counted, or 429 `too_many` (this network or its wide
        network) or `busy` (all of them) and nothing is counted."""
        now = self.clock()
        net, wide = nets_of(ip)
        with self.lock:
            es = [self._entry(k, now) for k in ((net,) if wide == net else (net, wide))]
            if any(e[1] >= self.net_hour or e[3] >= self.net_day for e in es):
                raise Err(429, 'too_many', HE_MANY)
            minute = now // MINUTE_MS
            made = self._made(minute)
            if made >= self.all_hard or (made >= self.all_hour and es[-1][1] >= self.few):
                raise Err(429, 'busy', HE_BUSY)
            for k, e in zip((net, wide), es):
                e[1] += 1
                e[3] += 1
                self.nets[k] = e
                self.nets.move_to_end(k)
            if self.mins and self.mins[-1][0] == minute:
                self.mins[-1][1] += 1
            else:
                self.mins.append([minute, 1])
            self.total += 1
            while len(self.nets) > self.nets_max:
                self.nets.popitem(last=False)

    def sweep(self):
        """A step of the minute sweep: networks whose 24 hours are over leave the memory."""
        now = self.clock()
        with self.lock:
            for net in [n for n, e in self.nets.items() if not 0 <= now - e[2] < DAY_MS]:
                del self.nets[net]
            self._made(now // MINUTE_MS)
