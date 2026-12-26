"""Live updates to the open group screens, as server-sent events (one HTTP response that never ends).

Server-sent events rather than WebSocket: the phone only listens on this line and sends with plain POSTs, and the
format is a few lines of text that needs no library on either side. Each listener is one queue."""
import json
import queue
import threading


class Listener:
    def __init__(self, account):
        self.account = account
        self.q = queue.Queue(maxsize=200)
        self.closed = False

    def put(self, ev, data):
        try:
            self.q.put_nowait((ev, data))
        except queue.Full:                       # a phone that stopped reading: drop it, it reconnects
            self.closed = True


class Hub:
    def __init__(self):
        self.lock = threading.Lock()
        self.groups = {}                         # group id -> set of Listener

    def listen(self, gid, account):
        lis = Listener(account)
        with self.lock:
            self.groups.setdefault(gid, set()).add(lis)
        return lis

    def drop(self, gid, lis):
        with self.lock:
            s = self.groups.get(gid)
            if s:
                s.discard(lis)
                if not s:
                    del self.groups[gid]

    def send(self, gid, ev, data, skip=None):
        """[skip]: one account, or several (the sender, and those who switched the walkie-talkie off)."""
        skips = {skip} if isinstance(skip, str) else set(skip or ())
        with self.lock:
            targets = list(self.groups.get(gid, ()))
        for lis in targets:
            if lis.account not in skips:
                lis.put(ev, data)

    def kick(self, gid, account):
        """The member left or was removed: their open line ends (spec: within 10 seconds)."""
        with self.lock:
            targets = [x for x in self.groups.get(gid, ()) if x.account == account]
        for lis in targets:
            lis.put('bye', {})

    def kick_all(self, gid):
        with self.lock:
            targets = list(self.groups.get(gid, ()))
        for lis in targets:
            lis.put('bye', {})

    def listeners(self):
        with self.lock:
            return sum(len(s) for s in self.groups.values())


def frame(ev, data):
    return ('event: %s\ndata: %s\n\n' % (ev, json.dumps(data, ensure_ascii=False, separators=(',', ':')))).encode('utf-8')
