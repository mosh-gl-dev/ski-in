# The Ski-In 2 server

Groups and live positions, the walkie-talkie, the anonymous "skiers here now" counter, map editing in words, and
the owner's live view. Built from [spec 12](../../docs/product/spec/12-server-admin.md). The first app's server in
`../../server` is a different program and keeps running for the first app.

Python 3.12 standard library only; the edit service adds the `anthropic` package. One SQLite file, one process,
a thread per request. TLS comes from the host in front (Fly.io).

## Run and test

```
python -I -X utf8 v2/server/server.py --edit dry          # http://localhost:8080, recorded edit answers
python -I -X utf8 -m unittest discover -s v2/server/tests -v
```

With a phone on USB: `adb -s <serial> reverse tcp:8080 tcp:8080`, then the app talks to `http://127.0.0.1:8080`
(debug builds allow plain HTTP to the phone's own loopback only).

| Setting (environment) | Default | What |
|---|---|---|
| `PORT`, `HOST` | `8080`, `0.0.0.0` | where it listens |
| `DATA_DIR` | `v2/server/data` | the SQLite file `skiin2.db` |
| `SITES_BIN` | `v2/app/src/main/assets/sites/sites.bin` | the site catalogue, the same file the app ships |
| `SKIIN_ROOT` | the repo root | where `tools/ai`, `tools/sitedoc` and the site maps are |
| `SKIIN_EDIT` | `api` when the key is set, else `off` | `api`, `dry` (recorded answers) or `off` |
| `SKIIN_EDIT_MODEL` | `haiku` | `haiku`, `sonnet`, `opus` or a model id |
| `ANTHROPIC_API_KEY` | none | **only here**, never in the app or the repo |
| `ADMIN_PASSWORD_HASH`, `ADMIN_TOTP_SECRET` | none | from `server.py admin-setup`; without them `/admin` stays closed |

## The contract

JSON both ways. An account call carries `Authorization: Bearer <token>`. A refusal is
`{ok: false, error: <code>, he: <the spec's Hebrew text, when it has one>}` with the HTTP status below.

### Account

| Call | Body | Answer |
|---|---|---|
| `POST /v1/account` (no token) | `{lang, app}` | `{account, token}`. The token is shown once; the server keeps only its hash |
| `GET /v1/me` | | `{account, name, avatar, hidden, walkie, group: <group view> or null, removed_from}` |
| `PUT /v1/me` | any of `{name (2-16), avatar (9 numbers 0-63), walkie}` | `{ok}`; the group sees the change |
| `DELETE /v1/me` | | `{ok}`. The live point, the voice message, the group membership and the proposals go at once |
| `POST /v1/push-token` | `{token, kinds}` | `{ok}` (sending pushes is not built yet) |

### Group (one group per account, 12 members at most)

Group view: `{id, name, admin, members: [{id, name, avatar, hidden}], invite: {code, expires}}`.

| Call | Body | Answer |
|---|---|---|
| `POST /v1/groups` | `{name (2-24)}` | group view. `409 in_group` when already in one |
| `GET /v1/group` | | `{group, removed_from}`. `removed_from` (the group's name) is given once after a removal |
| `POST /v1/group/invite` | | `{code, expires}`: a new 6-character code for 7 days; the old one stops working |
| `GET /v1/invite/<code>` | | the group view without the invite, plus `full` and `leaves` (the name of the group the account would leave) |
| `POST /v1/join` | `{code}`: the 6 characters or the whole link | group view. `404 not_found`, `410 expired`, `409 full`, `429 blocked` (5 wrong codes in a row: 15 minutes) |
| `POST /v1/group/leave` | | `{ok}`. The admin's role passes to the oldest member; the last one out deletes the group |
| `POST /v1/group/rename` | `{name}` | admin only, `403 not_admin` |
| `POST /v1/group/remove` | `{account}` | admin only. The removed member sees `removed_from` once; the invite code changes |

### Live position and hiding

| Call | Body | Answer |
|---|---|---|
| `POST /v1/live` | `{lat, lon, alt, t, doing, site}`; `doing` is `lift`, `ski`, `stand`, `walk`, `eat` or `unknown` | `{ok, site}`. `422 outside_site` outside every site area (outline + 2 km), `403 hidden`, `409 no_group`, `400 old_point` (older than 10 minutes: old points are not sent late) |
| `POST /v1/hide` | `{on}` | `{ok, hidden}`. On: the point is deleted at once and the group gets `gone` |

The phone sends every 10 s while moving and every 60 s standing, only at a site, in a group and not hidden. The
server keeps the last point of each member only, never a speed, and deletes it at midnight of the site's clock.

### The group's event line

`GET /v1/group/stream` answers `text/event-stream` and stays open. Events:

| Event | Data |
|---|---|
| `snapshot` | `{group, points: [point], voice: {id, from, t, ms} or null}`, first |
| `pos` | `{member, lat, lon, alt, t, doing, site}` |
| `gone` | `{member}`: hidden, left, removed, or midnight |
| `members` | the group view, after any change of members, names, avatars or hiding |
| `floor` | `{speaker, until}`: someone holds the talk button; `{speaker: null, until: 0}`: they gave it back |
| `voice` | `{id, from, t, ms}`: a new message; fetch it with `GET /v1/group/voice` |
| `bye` | the account is no longer in this group; the line ends |

A comment line `: ping` comes every 20 seconds (the phone gives up on a silent line after 50). A dropped line is opened again by the phone; `snapshot` brings it
up to date.

### Walkie-talkie

| Call | Body | Answer |
|---|---|---|
| `POST /v1/group/floor` | | `{granted: true, until}` for 35 s, or `{granted: false, speaker, speaker_name, until}` |
| `DELETE /v1/group/floor` | | `{ok}`. Gives my floor back (a cancelled or too short message); nothing when I don't hold it |
| `POST /v1/group/voice` | the audio bytes, `Content-Type` its type, `X-Duration-Ms` up to 30,000 | `{ok, id}`; the floor ends. `409 no_floor` without it. Not sent to members whose `walkie` is off |
| `GET /v1/group/voice` | | the last message of the group from the last 24 hours, with `X-Voice-Id`, `X-From`, `X-T`, `X-Duration-Ms`; `204` when none |

### Anonymous counter

| Call | Body | Answer |
|---|---|---|
| `POST /v1/presence` (no token, no cookie: else `400 not_anonymous`) | `{site, pid}`: `pid` is the phone's random id of the day and site | `{ok}`. Every 5 minutes while recording at a site, hidden or not |
| `GET /v1/counts?site=a,b` or `?country=AT` | | `{counts: {site: skiers in the last 10 minutes}}` |

The day's ids of a site are deleted at its midnight; only the hourly and daily counts stay. The daily anonymous
token of spec 12 (after the Play Integrity check) is not built yet.

### Map editing in words

| Call | Body | Answer |
|---|---|---|
| `POST /v1/edit` | as `tools/ai/edit_harness.py serve` takes it: `{site, base_rev, context, say (2-300), batch?, personal?}` | the harness's answer without the token counts: `{ok, kind, reply_he, ask, focus, batch, diff, errors, attempts, ms}`. `503 edit_off`, `404 no_map` |
| `POST /v1/edit/submit` | `{batch: <batch.batch of the answer>, weight: 2 or 1}` | `{ok, proposal, status: "review"}`; `410 expired` after 10 minutes, for another account, or the second time |

Each account has its own conversation, so "קצת יותר למעלה" follows that account's last turn. The phone turns speech
into text itself, so no recording reaches the server.

### Admin

`/admin` in a desktop browser: password and a one-time code from an authenticator app. 5 failures block sign-in for
15 minutes; 12 hours idle ends the session. The live view shows per site the skiers now and the points on the map,
rounded to 10 m, with what the skier does and the age of the point. It has no names, accounts, groups, tracks or
speeds, and the points come in a new random order on every refresh.

## Not built yet

Sending pushes (FCM), the daily anonymous token, anonymous segments and the map decision rules, questions to
skiers, the map update channel and country packs, weather, site pages and content, the planner, the partner
programme, backup, share pages, leaderboards, the group summary, the map changes queue in the admin view.
