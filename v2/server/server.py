"""The Ski-In 2 server. Python 3.12 standard library only (the edit service adds the anthropic package).

    python -I -X utf8 v2/server/server.py [--port 8080] [--data DIR] [--edit api|dry|off]
    python -I -X utf8 v2/server/server.py admin-setup

Settings come from the environment: PORT, HOST, DATA_DIR, SITES_BIN, SKIIN_ROOT (the repo root, for tools/ai and
the site maps), SKIIN_EDIT, SKIIN_EDIT_MODEL, ANTHROPIC_API_KEY, ADMIN_PASSWORD_HASH, ADMIN_TOTP_SECRET,
SKIIN_WEATHER_REFRESH (off: the server does not refresh the weather by itself), ALERT_MAIL_TO, ALERT_SMTP_HOST.
See v2/server/README.md."""
import argparse
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

from skiin import admin as admin_mod  # noqa: E402


def build(data_dir, sites_bin, edit_mode=None, admin=None, clock=None, log=print):
    from skiin.edit import EditService
    from skiin.hub import Hub
    from skiin.sites import Catalog
    from skiin.store import Store, now_ms
    from skiin.web import App
    os.makedirs(data_dir, exist_ok=True)
    clock = clock or now_ms
    st = Store(os.path.join(data_dir, 'skiin2.db'), Catalog.read(sites_bin), clock)
    return App(st, Hub(), EditService(edit_mode, clock=clock), admin or admin_mod.Admin(clock=clock), log)


def main():
    if sys.argv[1:2] == ['admin-setup']:
        return admin_mod.setup()
    ap = argparse.ArgumentParser()
    ap.add_argument('--host', default=os.environ.get('HOST', '0.0.0.0'))
    ap.add_argument('--port', type=int, default=int(os.environ.get('PORT', '8080')))
    ap.add_argument('--data', default=os.environ.get('DATA_DIR', os.path.join(HERE, 'data')))
    ap.add_argument('--sites', default=os.environ.get('SITES_BIN') or os.path.join(
        os.path.dirname(HERE), 'app', 'src', 'main', 'assets', 'sites', 'sites.bin'))
    ap.add_argument('--edit', choices=['api', 'dry', 'off'], default=None)
    a = ap.parse_args()
    from skiin.web import serve
    app = build(a.data, a.sites, a.edit, log=lambda s: print(s, flush=True))
    # only the running server refreshes the weather by itself: build() alone (the tests) never calls out
    app.weather.auto = os.environ.get('SKIIN_WEATHER_REFRESH', 'on') != 'off'
    srv = serve(app, a.host, a.port)
    print('Ski-In 2 server on http://%s:%d  (%d sites, edit %s, admin %s)' % (
        a.host, a.port, len(app.st.cat.sites), app.edit.mode, 'on' if app.admin.configured else 'not set up'),
        flush=True)
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == '__main__':
    main()
