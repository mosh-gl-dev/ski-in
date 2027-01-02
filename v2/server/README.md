# The Ski-In 2 server

Groups and live positions, the walkie-talkie, the anonymous "skiers here now" counter, map editing in words,
anonymous segments with the run and lift state rules and questions to skiers, map versions with publishing and the
admin's map changes queue, and the owner's live view. Built from [spec 12](../../docs/product/spec/12-server-admin.md). The first app's server in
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
| `SKIIN_TOKEN_REQUIRED` | off | `on`: anonymous calls without a valid daily token are refused (below). Off until every build in use sends tokens |
| `SKIIN_WEATHER_REFRESH` | `on` | `off`: the server does not refresh the weather by itself (a local run then calls the weather service only when a phone asks) |
| `ALERT_MAIL_TO`, `ALERT_SMTP_HOST` | none | the admin's alert by mail (`skiin/alert.py`; also `ALERT_MAIL_FROM`, `ALERT_SMTP_PORT` 587, `ALERT_SMTP_USER`, `ALERT_SMTP_PASSWORD`). Without them an alert is a log line and the red bar of the admin view |
| `SKIIN_INTEGRITY` | `off` | the Play Integrity check of `POST /v1/token`. `off` accepts every verdict (no Play console yet); any other value refuses with `503 integrity_unavailable` until the check is written |

## The contract

JSON both ways. An account call carries `Authorization: Bearer <token>`. A refusal is
`{ok: false, error: <code>, he: <the spec's Hebrew text, when it has one>}` with the HTTP status below.

### Account

| Call | Body | Answer |
|---|---|---|
| `POST /v1/account` (no token) | `{lang, app}` | `{account, token}`. The token is shown once; the server keeps only its hash. `429 too_many` ("נפתחו יותר מדי חשבונות חדשים מהרשת הזאת. נסה שוב מאוחר יותר") and `429 busy` ("השרת עמוס כרגע. נסה שוב בעוד כמה דקות"): the limit below |
| `GET /v1/me` | | `{account, name, avatar, avatar_t, hidden, walkie, group: <group view> or null, removed_from}` |
| `PUT /v1/me` | any of `{name (2-16), avatar (9 to 16 numbers 0-63), avatar_t, walkie}` | `{ok}`; the group sees the change. `avatar_t` is when the phone saved the figure (ms; never later than the server's now; without it, now): a figure older than the kept one changes nothing and the answer is `{ok, avatar, avatar_t}` of the kept one (spec 05: the later save wins). `400 bad_avatar`, `bad_name`: nothing of the call is kept |
| `DELETE /v1/me` | | `{ok}`. The live point, the voice message, the group membership and the proposals go at once |
| `POST /v1/push-token` | `{token, kinds}`; without `token` only `kinds` (the notification switches that are on) change and the stored address stays | `{ok}` (sending pushes is not built yet) |

**The limit on new accounts** (`skiin/signup.py`; not in the spec). The app makes one account a phone, by itself,
at its first start with reception. One network (an IPv4 address, or the /64 of an IPv6 address, as in the move
codes) may make 600 accounts an hour and 2,000 in 24 hours: a resort's Wi-Fi or a mobile operator puts hundreds of
real phones behind one address, and that many first starts in an hour is more than a holiday morning brings, while
a script on one address stops at 2,000 a day. The /48 of an IPv6 address is counted as well, with the same 600 and
2,000 (a home line or a rented server often has a /56 or a /48, hundreds of /64s). All networks together may make
10,000 in any 60 minutes (a sliding count by the minute, so it does not empty at once at the start of an hour);
above it a network that made 5 accounts or more in its hour (an IPv4 address, an IPv6 /48) gets `429 busy` and the
app tries again later, while a network that made fewer is still let in, so a flood from a few networks does not
stop a new phone at home. At 20,000 in 60 minutes every new phone gets `429 busy`: that bounds what a flood from
many addresses can write (reaching it takes 2,000 networks in an hour). A refused call is not counted, so a block
of one network ends when its window does. Calls of an account that exists are never limited by this. The counts
are in memory only (one small entry a network, 50,000 entries at most, gone after 24 hours and on a restart), and
no address is written anywhere.

**Dormant accounts** (spec 12, the account row; spec 10: 24 months). Once a UTC day, as a step of the minute sweep
(`App.daily`), an account without any call for 24 calendar months that has no backup, is in no group and has no
points is deleted, with everything `DELETE /v1/me` deletes (one function, `App.delete_account`). An account with a
backup, a group or points stays with all its data. The pass holds the store's lock over its last look at an account
and the deletion, and `Store.account_of` takes the same lock: a call that came first keeps the account, one that
comes after gets 401. A backup part for an account that is gone is refused (401) in the write's own transaction.
The recovery phone number and the partner registration are not
built; when they are, they must keep an account too (`Store.dormant_accounts`).

**Deleted means gone from the files** (spec 12, "מחיקה": within 30 days, "כולל מעותקי גיבוי של השרת"). The
database runs with `secure_delete`, so a deleted row is overwritten, and the daily pass empties the write-ahead file.
The server makes no backup copies of its own; the host's daily copies of the volume are kept 5 days
(`snapshot_retention` in `fly.toml`, never more than 30), so a deleted account is in no copy after 5 days.

### Group (one group per account, 12 members at most)

Group view: `{id, name, admin, members: [{id, name, avatar, hidden}], invite: {code, expires}}`.

`avatar` ("הדמות שלי", spec 05) is null until the member saves one, else the codes of the spec's rows in its order:
who (0 man, 1 woman), age (0 adult, 1 teen, 2 child), skin, helmet, lens (5 is the clear one), jacket, gloves, pants,
skis; each a fixed code of `app.skiin.core.avatar.Avatar`, never a colour. Values after the ninth are rows of a later
app and are kept as they are. Friends get the figure only, never `avatar_t`.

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

The day's ids of a site are deleted at its midnight; only the hourly and daily counts stay. The exact time of a
beacon is kept 10 minutes (spec 12, "האות עצמו: 10 דקות"); after that the row keeps its hour only. The beacon
carries the daily token (below): 300 a token.

### The anonymous daily token

`skiin/token.py`; the phone's side is `core/.../token/BlindRsa.kt` and `app/.../net/DayTokens.kt`. Spec 12 wants a
token a day per phone, after the Play Integrity check, that the server cannot link to an account or a device. It
is an RSA blind signature: the server signs a number that hides the token, so it never sees the token it signed.

| Call | Body | Answer |
|---|---|---|
| `GET /v1/token/key` (anonymous: no account, no cookie) | | `{alg: "rsa-fdh-day-v1", kid, n (hex), day (UTC "YYYY-MM-DD"), e (hex)}` |
| `POST /v1/token` (account) | `{kid, day, blinded (hex), integrity (the Play Integrity verdict; "" until the app has one)}` | `{day, sig (hex)}`. `409 new_key` (fetch the key again), `409 wrong_day` (UTC midnight passed), `400 bad_token`, `403 integrity_failed`, `503 integrity_unavailable`, `429 token_taken` (2 a UTC day per account) |

An anonymous call (`/v1/segments`, `/v1/presence`, `/v1/answers`) carries the header
`X-Day-Token: <day>.<token: 32 bytes, hex>.<sig hex>`. Refusals: `403 no_token` (only when required),
`403 bad_token`, `403 token_expired`, and `429 quota_full` "המכסה היומית מלאה" after 200 segments or 300 beacons on
one token. A segment sent twice, or refused, is not counted.

- The math: `m = fdh(t)`: SHA-256 of `"skiin-day-token-v1" || counter (4 bytes, big end) || t`, blocks joined up
  to the length of n plus 16 bytes, read big end, mod n. `e` of a day: the first 8 bytes of
  SHA-256(`"skiin-day-token-e-v1" || day`), shifted right 2, with bits 61 and 0 set, then the first prime from
  there in steps of 2 (Miller-Rabin with the bases 2 to 37, exact at this size). The phone sends
  `b = m * r^e mod n`, gets `b^d mod n` and divides by r. The server checks `sig^e == fdh(t) mod n` with the
  exponent of the token's day. One modulus, one exponent a day, as in the IETF partially blind RSA draft; the phone
  derives e itself and refuses a day other than its own UTC day (one day of slack), so the server cannot vary the
  exponent per phone. It could still serve one phone a modulus of its own (the key call has no account, but it has
  the network address); the phone does not pin the modulus yet (see "Not built yet").
- Valid: on the token's day and the next UTC day, and 24 hours from its first use (kept to the hour). A token of
  another day does not verify.
- Kept: `token_issued(account, day, n)` (no token, no blinded value, no time) and `token_use(h = sha256(t), day,
  first (the hour), seg, ping)`, both dropped 2 days after their day. No table holds a token next to a segment, a
  beacon, an answer or an account. The key is `token_key.txt` next to the database (made at the first need, about
  a second of pure Python; keep it with the database and out of backups that leave the host).
- `SKIIN_TOKEN_REQUIRED` off (the default): a call without a token, or with one that does not verify, goes on
  uncounted; a valid token is counted and its quota holds. On: every anonymous call needs a valid token.
- The phone asks for a token 20 hours after the last one, first uses a new one 2 to 10 minutes after it came (so
  the token call and the first anonymous call cannot be paired by time), and holds back its queue of segments while
  its token is full.

### Privacy of the logs and the edit limit

- Log lines carry no network address and no query string, and the whole hour only (UTC): `<hour> anon <path>` for
  an anonymous or public call, `<hour> <method> <path> <status>` for an account call, so no line can be matched to
  a segment, beacon, answer or state report. A failure of an anonymous call is logged without its text, and a
  failure inside http.server itself (a refused request line, a broken connection) only by its kind, never with the
  client's address that socketserver would print. The admin's own sign-in log (`admin_log`) keeps the admin's
  address for 7 days (spec 12, "יומני מערכת").
- 20 proposals a site day per account (`submit_day`: an HMAC of the account and the day with a key in memory only,
  as `report_marks`; a restart forgets the day's count). A submit counts when it stores a proposal row; a batch of
  state reports only is answers (rule 21: "נספר כתשובה"): it neither counts nor is refused when the 20 are used.

### Map editing in words

| Call | Body | Answer |
|---|---|---|
| `POST /v1/edit` | as `tools/ai/edit_harness.py serve` takes it: `{site, base_rev, context, say (2-300), batch?, personal?}` | the harness's answer without the token counts: `{ok, kind, reply_he, ask, focus, batch, diff, errors, attempts, ms}`. `503 edit_off`, `404 no_map` |
| `POST /v1/edit/submit` | `{batch: <batch.batch of the answer>, weight: 2 or 1, reports?: {doc id: 0, 1 or 2}}`: `reports` is the weight of each state report on its own (rule 18; 0 = not near, not counted), `weight` the lowest, at least 1, for the rest | `429 proposals_full` "שלחת היום 20 הצעות. אפשר להמשיך מחר" on the 21st "אשר" of the account's site day (spec 10, rule 21; a batch of state reports only is not counted nor refused; the batch stays waiting). `{ok, proposal, status}`: `"review"` while a proposal row was stored; when the batch held only state reports (below) `proposal` is `null` and `status` is `"counted"` if at least one report was counted as an answer, else `"noted"` (a question already answered by this account, the element locked or set by the admin, already in that state, every report 0). `410 expired` after 10 minutes, for another account, or the second time |
| `GET /v1/me/proposals` (account) | | `{proposals: [{id, site, say, created, status, decided, reason}]}`: the caller's own proposals of the last 90 days, newest first, 200 at most ("ההצעות שלי"; the phone takes the "ממתין לאישור" marking down when `status` is no longer `review`). `id` is the `proposal` of the submit, `say` the words that were said, `created` and `decided` in ms (`decided` null while in review). `status` is made per change of the proposal (`skiin/mapqueue.py` `my_proposals`; the stored batch is read again, so a proposal of two changes is final only when both are decided, also when one of them has no item yet). A change is decided by the queue item of that change: the item that names the proposal, or, when none names it, the item of the same change decided after the proposal was made (a proposal that came in between two scans; a colour item names only the first proposal of each account). A change with an open item (waiting, ready, or approved and not yet published) or with no item yet is in review. Without an item a change is also decided when the map has the proposed value already (approved), when its object left the published map (rejected, "האובייקט כבר לא במפה"), and when the 90-day lock rule holds it: the latest decision on the same change was a rejection before the proposal and the lock outlives the 30 days the proposal counts (rejected with the reason of that rejection, `decided` = `created`; if six accounts bring the change back, the new item names the proposal and it is `review` again). `review` while any change is in review; `approved` when all were published; `rejected` when all were rejected, or undone after publishing; `partial` when some were published and some rejected. `reason`: a short Hebrew text for `rejected` and for the rejected part of `partial` when there is one (the reason the admin chose: "לא מסלול מסומן", "ראיות לא מספיקות", "כפילות", "שגוי"; the written words for "אחר"; "השינוי בוטל אחרי הפרסום" for an undo; "האובייקט כבר לא במפה"), else null. Cost: the caller's rows through the index `proposals_account`, and per site only the queue items touched since 90 days before the caller's oldest proposal there; the rules' lock is held for these reads only. No account, admin or other proposer is in the answer. Nothing new is stored: the list goes with the `proposals` rows on `DELETE /v1/me` |

Each account has its own conversation, so "קצת יותר למעלה" follows that account's last turn. The phone turns speech
into text itself, so no recording reaches the server.

**State reports ("סגור עכשיו", "פתוח עכשיו").** Spec 12 has open and closed as temporary states only (a permanent
removal is a `delete`, or a lift's `state: removed`), so in a submitted batch every `set` of `state` to `open` or
`closed` (any case, props as a dict or as `[{k, v}]`) on a run or lift of the site's map is a report, not a proposal.
The phone sends nothing new: the op the model writes (`{op: "set", id: "lift:a1", props: [{k: "state", v:
"closed"}]}`, the object resolved by `res[i].id` or else the op's `id`) and the submit's `weight`, which the phone
reckons by spec 10, rule 18 (`core/.../edit/EditWeight.kt`: 2 when the last 30 measured minutes rode the lift, skied
the run or passed within 50 m of its anchor, else 1; anything but the number 2 counts 1). On submit
(`Store.proposal_hooks`, `MapFacts.take_reports`):

- the report is one answer to the element's closure question of the site day: `closed` is `yes`, `open` is `no`. With
  a question open or waiting it joins it (a waiting one is asked at once); with none it makes one, with the report as
  its first answer, opened at once (no waiting for 11:00), within the 5-open rule: without a free place it waits like
  any question and keeps its answers. A second question on the same day is round 2 (undecided, it becomes the
  `unresolved` item). After two undecided rounds a report asks nothing more that day (spec 12: no third question;
  the admin has the item). Reports alone can decide a question, open or waiting (weight 5, 70%).
- one report per account per question (a second, even the opposite, is ignored);
- nothing is asked when there is nothing to decide: `closed` on an element already closed, `open` on one already
  open; nor on a locked element or one with an admin's state;
- a "no" decision on an element the rules closed opens it again (as three segments would), and a waiting closure
  question on such an element is kept when it holds a "no" (it is what an `open` report is for); a "yes" decision
  never turns `closed` into `closed_today`; the second round of an undecided "open" question is asked too (the "no"
  of the first round keeps it), so it can end as `unresolved`;
- the report leaves the batch; the rest (a rename in the same sentence, a state on a run piece or a place, a lift's
  `removed`) is stored as the proposal. A batch of reports only stores no proposal row, so a report never becomes a
  queue item and earns no partner points (spec 10, rule 21).

The answer row is the anonymous one of `POST /v1/answers` (random `rid`, the hour). To count one report per account
the server keeps `report_marks(question, k)`, `k` an HMAC of the question and the account (never the account) with a
key that lives only in the server process, so the database alone cannot test an account id against a mark. The row
has no answer, weight or time and is deleted by the sweeper as soon as the question is no longer open or waiting. A
restart forgets the key: an account may then report once more on a question that was open across the restart.

### Map facts: segments, questions, answers, the state of runs and lifts

Built from spec 12, "איך השרת מחליט על שינוי במפה" (`skiin/mapfacts.py`, the map geometry in `skiin/sitegeo.py`).

**Refs.** A run is `piste:<id>` and a lift `lift:<id>`, where `<id>` is the site doc's own id, as the contract
says and as the app sends it (`core/segments/SegmentCutter.kt`, `SegRef`): the doc's `run:12a` is `piste:run:12a`,
`lift:b3` is `lift:lift:b3`, an element an edit added (`u:<uuid>`) is `piste:u:<uuid>` / `lift:u:<uuid>`; `off` is a
way that is not on the map. The server also reads the short spelling (`piste:12a`, `lift:b3`) and the bare doc id
(`run:12a`) as the same element, and always answers in the full spelling: compare `status` keys, question refs and
`lift_leads` with it. Unnamed run pieces (`seg:...`) are `piste:seg:...`: stored, never asked about.

| Call | Body | Answer |
|---|---|---|
| `POST /v1/segments` (anonymous: no token, no cookie, else `400 not_anonymous`) | `{id: 16 hex characters, random, site, ref, kind: "run" or "lift", map_version, date: "YYYY-MM-DD" (site day), part: "am" (before 11:00), "mid" (11:00-14:00) or "pm", line: [[lat, lon, alt], ...] (2 points or more)}`, at most 20 KB | `{ok}`; `{ok, dup: true}` for an id already received (recorded once); `400 bad_segment` (a field, kind and ref that do not match, a date more than 15 days old or after tomorrow, over 20 KB); `400 outside_site` when a point is outside the site area (outline + 2 km); `429 quota_full` "המכסה היומית מלאה" |
| `POST /v1/answers` (anonymous) | `{question, answer: a key of the question, weight: 1 or 2}` | `{ok}`; `409 closed` "השאלה נסגרה" after the question closed (also after a decision); `400 bad_answer` for an unknown question, key or weight. `unknown` is accepted and never counts. New-run and colour answers always count 2 (only skiers of the way or run itself see them). While the daily token is not required a question keeps at most 1,000 answers; more are answered `{ok}` and not kept |
| `GET /v1/site/<site>/state` (public) | | `{site, version, status, questions, t, hours?}`, below (`hours`: "Lift closing times"). `404 no_site` |
| `GET /v1/site/<site>/stream` (public) | | `text/event-stream`: `state` with the object of `/state` first, then `state` again after every change of a status or of the open questions; `: ping` every 20 s |

The two public calls are logged like anonymous ones (no address, the hour only), since a phone holds the site
channel all day at the site. They do not refuse a token; they just do not read it. Whether a call is anonymous is
decided from its route before the body is read, so a refused anonymous call (`413 too_big`) is logged the same way.

`status` lists only the runs and lifts that are not open: `{ref: {state: "closed_today" | "closed", until: ms or
null, by: "rules" | "admin"}}`. "closed_today" ends at the site's midnight; "closed" has no end; an admin's state
has the end the admin gave it.

`questions` are the open ones: `{id, kind: "closed" | "new_run" | "color", ref ("off" for new_run), line:
[[lat, lon], ...] (new_run only), text_he, answers: [{key, he}], closes: ms, condition: {window_min: 30, ran_on,
near_m: 300, entry_m: 50, lift_leads: [lift refs], weight2, weight1}}`. The texts are the four of spec 10, rule 18;
a text with a Latin name starts with U+200F.

| kind | answers (key: he) | condition |
|---|---|---|
| `closed`, run | `yes`: כן, `no`: לא, `unknown`: לא יודע | `ran_on: false`, `lift_leads`: the lifts whose top station is within 300 m of the run's entry point, `weight2: "entry_50"`, `weight1: "near_300"` (the leading lifts also give 1) |
| `closed`, lift | as above | `ran_on: false`, `lift_leads: []`, `weight2: "station_50"`, `weight1: "near_300"` (from the bottom station) |
| `new_run` | `yes`: כן, מסלול מסומן, `no`: לא, מחוץ למסלולים, `unknown` | `ran_on: true`, `weight2: "ran_on"`, `weight1: null` |
| `color` | `blue`: כחול, `red`: אדום, `black`: שחור, `unknown` | `ran_on: true`, `weight2: "ran_on"`, `weight1: null` |

`version` is the published map version (`skiin/mapversions.py`): the highest `v` in `map_versions`, or 1 (the doc the
app ships) while nothing was published; 0 for a site without a map.

**What the rules do** (constants at the top of `mapfacts.py`, each with its spec line):

- A decision needs total weight 5 and 70% of it for one answer. A closure "yes" makes the element "closed_today"
  (an element already "closed" stays so); "no" changes nothing and the element is not asked about again that day by
  the suspicion check, except that on an element the rules closed it opens it again (state reports, below). Three segments dated today on an element
  the rules closed open it again at once. An admin's state is never changed by the rules until its end, and a
  locked element is never changed or asked about.
- Closure suspicion, every 15 minutes from 11:00 to 15:00 site time: an active run (median of the last 14 active
  days >= 10 segments a day; an active day has >= 50 different presence ids) with no segment today, at a site with
  >= 30 different presence ids today, whose leading lifts got >= 10 segments today together; for a lift, the same
  without the leading lifts. Asked the first time it holds on a day.
- A question is open 60 minutes, or until decided. At most 5 are open per site; closure questions go first. An
  undecided closure question is asked once more 60 minutes after it closed (not when that falls after the site's
  midnight); undecided again, it becomes an `unresolved` queue item and is not asked a third time.
- Once a day after the site's midnight: 7 consecutive active days without a segment (a segment on a day that was
  not active also ends the streak) on an element that was active on the last day it had one (runs: also >= 30 segments on the other runs of the same lifts, and no "open" answer in
  those days) make it "closed"; 21 such days (runs: >= 100 on the other runs) make a `remove_run` / `remove_lift`
  item, but not while one is `waiting`, `ready`, `approved` or `published`, nor for 90 days after a `rejected` one. Off-map segments of the last 30 days are grouped by "same way" (80% of each line within 25 m of the other);
  a group with >= 20 segments and >= 3 days of >= 4 becomes a `new_run` item with the suggested colour by slope.
- New-run and colour items are asked once per active day (the question opens at a 15-minute check when the site
  has >= 50 different ids today) for 14 days; the weight adds up over the days. After 14 days without a decision
  they stop, with the note `not_enough_answers`.
- Three different accounts proposing the same colour for a run within 30 days (an account with 3 rejected
  proposals in 30 days is not counted) make a `color` item and its question. After a `published` colour item only
  proposals made after it count; for 90 days after a `rejected` one it comes back only with 6 accounts proposing
  after the rejection, tagged `returns`.
- New-run groups that match a `published` new-run item are not proposed again.
- Each step of the sweep runs on its own: a failure (a broken site doc, for one) is logged and the other steps and
  sites go on; a site doc that cannot be read counts as no map. The docs are read once and kept:
  `app.mf.geos.drop(site)` makes the next read load the site's doc again (part 2 calls it after publishing).

**Tables** (in the same SQLite file, created by `mapfacts.py`):

| Table | Holds | Kept |
|---|---|---|
| `segments` | `id` (the phone's random id), `site`, `ref`, `kind`, `map_version`, `day`, `part`, `line` (JSON `[[lat, lon, alt]]`). Nothing else: no account, device, time per point, duration or time of arrival. `WITHOUT ROWID`, so not even the storage order is kept | 24 months |
| `seg_day` | `site, ref, day, n`: segments per ref and day | always |
| `seg_quota` | `site, day, n`: segments received per site and day (the cap until the daily token) | 3 days |
| `answers` | `question, rid` (random), `answer`, `weight`, `t` (rounded to the hour). No account | 12 months |
| `questions` | `id, site, kind, ref, cand` (its queue item, new_run and color), `day, round` (closure: 1 or 2), `prio` (0 closure, 1 other), `created, not_before, opened, closes`, `status` (`waiting`, `open`, `decided`, `expired`, `dropped`), `outcome` (the deciding key), `text_he, cond, line` | 12 months |
| `ref_state` | `site, ref, state` (`closed_today`, `closed`, or `open` for an admin's "open"), `until` (ms or null), `by` (`rules` / `admin`), `since`, `seen, seen_day` (segments today since the closure). No row = open | while it holds |
| `ref_state_log` | `site, ref, state, by, t, why` (`answers`, `segments`, `no_segments_7`, `expired`), `evidence` (JSON) for every change the rules make | 24 months |
| `map_locks` | `site, ref, until`: written by part 2 ("נעל ל-90 ימים"); the rules skip a locked element | until `until` |
| `mf_marks` | `k, v`: what the sweeper already did (daily step per site, 15-minute slot, proposals read) | |
| `report_marks` | `question, k`: an HMAC (key in memory only) of the question and the account of a state report, for "one report per account per question". No answer, weight or time | while the question is open or waiting |

**`map_queue`: the admin queue that part 2 reads and decides.** One row per item:

| Column | Meaning |
|---|---|
| `id` | random |
| `site` | the site |
| `kind` | `new_run`, `remove_run`, `remove_lift`, `color`, `unresolved` |
| `ref` | the element (`off` for new_run) |
| `status` | written by the rules: `waiting` (ממתין: evidence or answers missing), `ready` (מוכן לאישור), `offpiste` (a new run answered "no": "גלישת שטח", locked 90 days from `decided`), `unresolved` (חשד שלא הוכרע). Part 2 adds `approved`, `published`, `rejected`; the rules read `rejected` with `decided` for the 90-day lock of new runs, colours and removals, `published` (with `decided`) so as not to propose the same change again, and do not open a second item on an element whose item is `waiting`, `ready` or `approved` |
| `tag` | `unresolved`, or `returns` (חוזר אחרי דחייה: twice the threshold of new evidence came after a "no" or a rejection: 40 segments for a new run, 6 accounts for a colour; it never publishes by itself) |
| `created`, `updated`, `decided` | ms; `decided` is set by the rules for `offpiste`, and by part 2 on its decisions |
| `ask_until` | a day: questions are still asked before it (new_run and color); null when asking ended |
| `note` | `not_enough_answers` (אין מספיק תשובות) after 14 days without a decision |
| `line` | new_run: the way, JSON `[[lat, lon], ...]` |
| `color` | new_run: the colour suggested by the slope (up to 25% blue, up to 40% red, above black); color: the proposed colour, then the answered colour once `ready` |
| `evidence` | JSON. new_run: `{segments, days, busy_days, per_day: {day: n}, suggested_color, answers: {key: weight}, weight, segments_after_decision?}`. remove_*: `{active_days_without, last_segment_day, median_before, other_runs_7?, other_runs_21?}`. color: `{proposals: [proposal ids], accounts, proposed, answers, weight, accounts_after_decision?}`. unresolved: `{questions: [{id, weights, total}]}`. No account ids |

The state changes the rules publish by themselves ("מצב זמני") are not queue rows: they are in `ref_state_log`,
and the admin can override them by writing a `ref_state` row with `by = 'admin'` and an end time.

A state report of the edit flow ("סגור עכשיו") is an answer: see "State reports" under map editing.

Segments, beacons and answers carry the daily token (below); while it is not required a per-site cap of 100,000
segments a day stays as a backstop.

### Map versions and the map call

`skiin/mapversions.py`. Version 1 of a site is the doc the app ships (`v2/app/src/main/assets/maps/<site>.doc.json`,
else the doc `tools/sitedoc` reads). Every published change makes the next version; the doc of every version is kept
(zlib, without a time limit), so the whole doc of the current version is always at hand and an undo is always possible.

| Call | Answer |
|---|---|
| `GET /v1/site/<site>/map?version=N` (public, logged like an anonymous call) | `{site, version, same: true}` when N is the current version; `{site, version, changes: [{v, batch, base_rev, ops, res}], count}` with the changes after N; `{site, version, full: <the whole doc>}` when N is unknown (missing, not a number, < 1, > current), when more than 50 changes came after it (`MAP_CHANGES_MAX`), when a change after N is not an edit op (a new run, an undo), or when N is 1 and the doc the app ships now is not the one this server's version 1 was (sha1 kept in the v 1 row; an app release changed it after the first publish). `404 no_site`, `404 no_map`. Packed with gzip above 4 KB when the request says `Accept-Encoding: gzip` |

A change is a stored batch of the map-edit flow (`tools/sitedoc/batch_schema.json`): `ops` as `tools/sitedoc/ops.py`
and `core/sitedoc/ops/DocOps.kt` take them (`set`, `delete`, `move`, `reshape_lift`, `add`, `restore`), and `res` with
the resolved point (`at_m`) and the minted `u:` id. **Apply them as crowd batches**: `DocOps.fold(doc, crowd =
changes, ...)`, i.e. `applyBatch(live = false)`, which reads `res` and so gives exactly the server's next version
(the tests fold a published change with `tools/sitedoc` and compare). A new run cannot be written with the edit ops
(`rules.json`: `add_not_yet` lift, run), so it is written into the doc directly as a `u:` run with one piece and
`src: ["queue:<item>"]`; an undo rebuilds the doc from version 1 without the change. Both are answered with `full`.
The phone keeps the version number next to its doc (the doc's own `rev` is not changed).

The site channel sends `state` again after every publish, with the new `version`: that is how a phone at the site
learns it within seconds (spec 12: within 5 minutes after "פרסם עכשיו").

### Publishing and the queue

`skiin/mapqueue.py`, constants at its top with their spec lines. Proposals of the edit flow (`proposals`) become
queue items, one per "same change" (spec 12, "אותו שינוי"):

| Item kind | From an op | Size |
|---|---|---|
| `name` | `set` of `name`, `he` or `ref`; the same after dropping spaces, capitals and punctuation ("Idalp Bahn" = "idalp-bahn" = "IDALP BAHN", not "Idalpbahn 2") | small |
| `move` | `move` / `nudge` of a place, prop or note; targets within 15 m | small |
| `line` | `reshape_lift`, the same end within 15 m | small up to 30 m, else large |
| `remove_run`, `remove_lift`, `remove` | `delete` (a lift's `state: removed` too); joins part 1's removal item of the same element | large |
| `restore`, `state`, `props`, `add` | `restore`; `set` of `state` (only where it is not a state report: open / closed of a run or lift never reaches the proposals); any other prop; `add` of a place or prop within 15 m | large |

Colours (`set` of `grade`) stay with part 1 (its `color` item and question). Notes, `terrain`, `clear_trees` and
`revert` are not changes of the map for everyone and make no item. Nor does a `set` of the value the published map
already has, or an op on an object the published map has deleted (except `restore`). After an item of the same change
was published, rejected or undone, only the proposals made after that decision count and are named on the next item
(a rejected proposal never earns the points of a later item).

- Enough evidence: 3 different accounts in 30 days; for a `line` also 1 account and 10 lift segments of the last 14
  days that are "the same way" as the moved lift **and nearer to it than to the lift on the map** (a move under 25 m
  leaves the old line "the same way" too). An account counts once per change; an account with 3 rejected proposals
  within 30 days is not counted for the 30 days after the third.
- A small item with enough evidence is `ready` and its 48-hour clock starts (`queue_extra.ready_at`). At the end of
  the 48 hours the rules approve it (`approved`, by `rules`, `decided` = the end of the 48 hours); it is published at
  the next 03:00 site time. No clock for an item tagged `returns`, on a locked element, or once the admin cancelled its
  approval; an item the rules approved is not published while its element is locked. Lift segments for a line count
  from today and the 13 days before.
- 03:00 is site time with the offset in force at that hour (the nights the summer time starts and ends included).
- A nightly publish that fails (the change no longer applies, e.g. its lift was removed) is not tried again: the item
  goes back to its state before the approval, without a clock, with the note `publish_failed` ("הפרסום נכשל"), and one
  `publish_failed` row is logged. A failed nightly undo leaves the change published and can be asked for again.
- Publishing a removal deletes the element's state (`ref_state`) and drops open questions about it.
- A large item is `ready` with 3 accounts (part 1 makes its own items ready) and is published only by the admin.
- After a rejection the same change makes no item for 90 days, unless 6 accounts propose it after the rejection: then
  a new item tagged `returns`, ready, without a clock. "פתח מחדש" ends the lock.
- Approved items (by the admin or by the clock) are published at the first 03:00 site time after their approval, one
  version each; "פרסם עכשיו" publishes at once. A publish sets the proposals to `published`, writes a `partner_points`
  row (30, `todo`) for every proposer, drops the rules' copy of the map (`mf.geos`) and sends the new state on the
  site channel. The rules read the published doc from then on (a published new run is a run, a removed one is gone).
- An undo ("בטל שינוי") rebuilds the doc without the change at once, or at the next 03:00; the item goes to `rejected`
  (so the 90-day lock holds) and shows "בוטל אחרי פרסום". A later change that no longer applies without it is left
  out too, named in the version's evidence, marked `undone_by` the same version (a later rebuild does not bring it
  back) and its item is closed the same way.
- Decided proposals are deleted 24 months after the decision (spec 12, "הצעת עריכת מפה"), once a day.

| Admin call (`/admin`, signed in) | Body | What |
|---|---|---|
| `GET /admin/queue` | | the queue page (Hebrew, RTL): tabs ממתינים / פורסמו / נדחו with counts, filters by site and kind, the item with its before/after map, segments, answers, proposals and "למה זה כאן", the actions |
| `GET /admin/api/queue?tab=&site=&kind=` | | `{counts, items: [{id, kind, kind_he, site, site_he, element, summary, age_h, status, tag, tag_class, locked_until, updated}], sites, filters, reasons}`; ready before waiting, oldest first |
| `GET /admin/api/queue/<id>` | | the item: `why`, `evidence`, `proposals: [{who: "גולש א׳", say, date}]`, `answers: [{text, answers: [{he, count, weight}], total, pct}]`, `segments: [{d, p}]` (site metres, date only, random order), `per_day`, `geo` (outline, runs, lifts, `before`, `after`), `others` on the same element, `can` (the actions now), `log` |
| `POST /admin/api/queue/<id>/approve` | `{now, fix: {name, color, line}, shown}` | `400 need_color` (a new run), `bad_name` (1-40), `bad_color`, `line_outside` "הקו יוצא מגבול האתר"; `409 publish_failed` when the change no longer applies (the item stays as it was) |
| `POST .../unapprove` | | back to `ready` (or `waiting`), no clock again |
| `POST .../reject` | `{reason: not_marked, not_enough, duplicate, wrong or other, text (other: 3-200)}` | `400 need_reason` "בחרו סיבה" |
| `POST .../reopen`, `.../undo {now}`, `.../ask` | | `ask`: the question of the kind (new run, colour, or the closure question of the run or lift for a removal, a permanent state or an undecided suspicion), opened at once when fewer than 5 are open; `409 asked`; `409 no_question` for a kind with no question (name, line, point) or an item no longer pending |
| `POST /admin/api/lock` | `{site, ref}` | 90 days; the second call frees it; `400 bad_ref` |
| `POST /admin/api/state` | `{site, ref, state: open, closed_today or closed, until (ms) or until_local ("YYYY-MM-DDTHH:MM", site time), item?}` | an admin's state until its end (from now up to 30 days; closed today: up to the site's midnight). From an `unresolved` item it closes the item |

No admin answer carries an account id or a display name; the letters "גולש א׳" are given anew in every item.

| Table | Holds | Kept |
|---|---|---|
| `map_versions` | `site, v, t, kind` (`base`, `ops`, `insert`, `undo`), `item, by` (`base`, `rules`, `admin`), `change` (the batch or the inserted object), `doc` (zlib; v 1 keeps the shipped doc as it was at the first publish, and an undo rebuilds from it), `sha1` (of the shipped doc, v 1), `undoes, undone_by, evidence` | without a limit (spec 12) |
| `queue_extra` | per item: the change key, `size`, the `op` and `res` to publish, `ready_at` (the clock), `no_clock`, `prev_status`, `by`, `reason`, `fix`, `version`, `undo_at`, `undone` | with the item |
| `queue_log` | `t, site, item, action` (`create`, `ready`, `approve`, `publish`, `unapprove`, `reject`, `reopen`, `undo`, `undo_at_night`, `ask`, `lock`, `unlock`, `state`, `publish_failed`), `by`, `detail`, `evidence` (as it was, with what the admin was shown) | never deleted |
| `prop_decisions` | `proposal, status` (`rejected`, `published`), `t`: for the "3 rejections in 30 days" rule (one rejection of an item counts once per account, however many times it proposed the change) | while the proposal exists (24 months after the decision) |
| `partner_points` (in `store.py`) | `account, item, site, points, status` (`todo`), `t` | deleted with the account |

### Map packs per country

`skiin/maps.py`. The packs are built by `v2/tools/build_map_packs.py` into `v2/server/data/maps/` (committed: public,
OSM-derived): per site `<site>.doc.json.gz` and `<site>.heights.json.gz` (the files of `tools/sitedoc` as they are,
gzip -9, mtime 0, so the same input gives the same bytes) and `index.json`. Every site that has a home-planet doc and
heights has a pack (323 sites, 14 countries, 29.7 MB). The image carries them (`Dockerfile`). All three calls are
public site data: no account is read, and they are logged like an anonymous call (the hour and the path).

| Call | Answer |
|---|---|
| `GET /v1/maps/index` | `{maps: "skiin-maps/1", sites: <count>, bytes: <total>, countries: [{country, sites, bytes, maps: [{id, name_en, name_he?, version, bytes, map_version}]}]}`, countries sorted by ISO code, maps by id. `bytes` = both `.gz` files (what the phone downloads). `ETag`; `If-None-Match` with it answers `304`. Packed with gzip when the request says `Accept-Encoding: gzip` (~50 KB of JSON) |
| `GET /v1/maps/<site>/doc` | the doc, `Content-Encoding: gzip`, `Content-Type: application/json`, `ETag: "<version>"`, `X-Map-Version: <N>`; `304` on `If-None-Match`. `404 no_map` for a site without a pack; an id that is not 12 lowercase hex digits is `404 no_route` |
| `GET /v1/maps/<site>/heights` | the heights (`sitedoc-heights/1`), the same way; its `ETag` is the sha1 of the packed file (12 hex digits) |
| `GET /v1/maps/<site>/heights-light` | the heights of the detail level "קלה": every second node of the same grid (step 200 m), made from the packed heights on the first request; its own `ETag`; resume as `/heights` |

`version` = the first 12 hex digits of the sha1 of the doc bytes the call sends. `map_version` / `X-Map-Version` = the
number `GET /v1/site/<site>/map?version=N` continues from: 1 for the packed doc (it is version 1 of that site), N when
a version was published (decision 97: the server's map wins). Then `/doc` sends the published doc (packed once per
version) and the index entry names its version and size, so the index `ETag` changes with every publish.
`Cache-Control: no-cache`: the phone keeps the files and asks again with `If-None-Match`. A client must accept
gzip (OkHttp does it by itself).

Resume (spec 12, "a download that was cut continues from where it stopped"): `/doc` and `/heights` send
`Accept-Ranges: bytes` and answer `Range: bytes=N-` (or `bytes=N-M`, one range) with `206` and
`Content-Range: bytes N-M/<total>` over the stored gzip bytes. Send `If-Range: <the ETag of the first part>`: when the
file changed meanwhile the answer is `200` with the whole new file, never a mixed one. A start past the end is `416`
with `Content-Range: bytes */<total>`; another range form is answered with the whole file. With a `Range` OkHttp does
not unpack by itself: the client keeps the raw gzip bytes and unpacks the whole file when it is complete.

### Lift closing times

`skiin/hours.py`. Per site a default last ride (`*`) and per-lift times, set by the admin on `/admin/hours` and sent
in the site state (`GET /v1/site/<site>/state` and every `state` on the site channel):

    "hours": {"*": "16:30", "lift:lift:a1": "16:00"}

Refs as decision 94 (`lift:` + the doc id), times `HH:MM` on the site's clock (the zone and summer rules of
`skiin/sites.py`, decision 71). A lift without its own time closes at `*`. `hours` is left out when nothing is known
for the site, and a lift is unknown when neither it nor `*` has a time: the phone then shows no closing warning.
Only lifts of the current (published) map are sent. A change goes out on the site channel at once. One time per lift
for every day (not in the spec). Not in `/v1/maps/index`.

Seed: what OSM has (`v2/tools/build_map_packs.py --scan-hours`, then by hand into `SEED`): only Ischgl, Silvrettabahn
A1 16:00 (bottom station, node 247908090). Its other stations' times are marked as summer 2018 hours and are left out.
A seed is written once per site; the admin may change or delete it and it does not come back.

| Admin call | Body | Answer |
|---|---|---|
| `GET /admin/api/hours` | | `{sites: [{id, he, en, country, n}]}`: the sites with a pack, and any other with hours |
| `GET /admin/api/hours/<site>` | | `{site, he, hours: {ref: "HH:MM"} as stored, lifts: [{ref, name}]}` |
| `POST /admin/api/hours/<site>` | `{hours: {"*": "16:30", "<lift ref>": "HH:MM", ...}}`, the whole set; `""` or `null` drops a ref | `{ok, hours}` as the site state sends them. `400 bad_hours` (not an object, over 400 refs), `400 bad_ref` (not a lift of the map; a site without a map takes only `*`), `400 bad_time` (not `HH:MM`, 00:00-23:59), `404 no_site` |

| Table | What | Kept |
|---|---|---|
| `site_hours` | `site, ref, hhmm, by` (`admin`, `osm`), `t` | until changed |
| `site_hours_seeded` | `site, t`: the seed was written (or the admin set the site) | always |
| `site_hours_log` | `site, t, by, hours` (the whole set after the change) | without a limit |

### What skiers add to a site

`skiin/community.py` (spec 07, "הוספת מידע" and "מידע על אתר"; spec 12, "אישור תוכן"). Kinds: `food` (מסעדה),
`rent` (השכרת ציוד), `tip` (טיפ), `parking` (חניה והגעה, the sixth kind spec 07 recommends) and `fix` (תיקון במפה,
a report in words with a point: shown to the admin, never on the site page). Photos are not taken yet.

| Call | Body | Answer |
|---|---|---|
| `GET /v1/sites/<site>/items` (public, logged like an anonymous call) | | `{site, currency, rev, points, pass, items: [{id, kind, name, detail, price, rating, lat, lon, by, female}]}`: the approved `food`, `rent`, `tip`, `parking` items, in the page's order (spec 07: food and rent by rating then the newer, tips and parking the newer first). `by` is the display name of the sender ("גולש סקי-אין" after the account was deleted), `female` from the first avatar choice ("מי אני", 1 = woman). `currency` is the site's (ISO, null when unknown); `price` is the typical price (food) or the price a day (rent). `rev` changes with the approved items (the planner's "יש מידע חדש"). `pass`: `{adult, child, season, currency}` a day, or null. No time leaves the server. `404 no_site` |
| `POST /v1/sites/<site>/items` (account) | `{cid, kind, name, detail, price, rating, lat, lon, updates?}`: `name` is the restaurant's name (food, 2-60, a letter in it) or the short title (3-80); `detail` is "מה כדאי להזמין" for food (up to 500), else "פירוט" (10-500; required for tip, parking and fix, optional for rent); `price` 1-999 (food, rent; optional); `rating` 1-5 (food, required); the point is required for food, rent and fix, optional otherwise, and must be in the site's area (outline + 2 km). `updates`: the id of an approved item of the same kind this one is to replace ("לעדכן אותו במקום להוסיף"). `cid`: the phone's random id, so an item its queue sends twice is kept once | `{ok, item, status: "review", points}`. `400 bad_kind`, `bad_name`, `bad_title`, `bad_detail`, `bad_order`, `bad_price`, `bad_rating`, `need_point`, `bad_point`, `outside_site` "הנקודה מחוץ לשטח האתר"; `404 no_site`, `404 no_item` (`updates`); `409 no_name` (no display name yet, spec 10 rule 2); `429 items_full` "הגעת למספר ההוספות להיום" (20 a site day per account); a `fix` also counts in the 20 proposals of the edit flow: `429 proposals_full` |
| `POST /v1/sites/<site>/items/check` (account) | `{kind, name, lat, lon}` | `{dup: {id, name} or null}`: an approved food or rent item of the same name (spaces, capitals and punctuation dropped) within 150 m. An item sent anyway (from the phone's queue) is stored and the admin sees "אולי כפילות" |
| `POST /v1/sites/<site>/items/<item>/report` (account) | `{reason}`: `wrong` ("מידע שגוי"), `old` ("לא מעודכן"), `closed` ("המקום נסגר") or `offensive` ("תוכן פוגעני"); nothing else is read, no text and no position | `{ok}`, and `{ok, again: true}` when this account already reported the item (nothing changes, the first reason stays). "דווח על פריט שגוי" of the site page (spec 07, open question). Only an item that is on the page of that site now: `404 no_item` for any other (in review, rejected, removed, replaced, a `fix`, an item of another site), `404 no_site`; `400 bad_reason`; `429 reports_full` "הגעת למספר הדיווחים להיום" (20 new reports per account in 24 hours). The item stays on the page: the admin sees the number of reports and their reasons on `/admin/content` and removes it there |
| `GET /v1/me/items[?site=]` (account) | | `{items: [{id, site, kind, name, detail, price, rating, lat, lon, status: review, approved or rejected, points (0 until approved), expect (the points an item in review will bring, else 0), reason (a Hebrew sentence for a rejected item, else null), date (the site day it was sent)}]}`, newest first ("התרומות שלי"; the site page shows the `review` ones as "בבדיקה") |
| `DELETE /v1/me/items/<id>` (account) | | `{ok}` while it is `review`; `404 no_item` otherwise. Its content is emptied at once; the empty row still counts in that day's 20 and goes after 2 days |

Approving writes a `partner_points` row (20, `todo`, item `c:<id>`; the value is not in the spec). The admin page
`/admin/content` (tabs ממתינים / אושרו / נדחו והוסרו, a filter by site) shows the item without any name, account or
phone; `POST /admin/api/content/<id>/approve`, `.../reject {reason: wrong, duplicate, offensive, ad or other, text}`
(`400 need_reason`), `.../remove` (an approved item off the page); `409 decided`. With a site chosen it also sets the
site's ski-pass prices: `GET|POST /admin/api/prices/<site>` `{adult, child, season}` (whole numbers in the site's
currency; both empty deletes them). In the tab אושרו the items skiers reported as wrong come first, the most
reported at the top: each item of `GET /admin/api/content` carries `reports` (how many accounts), `report_reasons`
(`[{key, he, n}]`) and `reports_he`, never an account or a time, and `counts.reported` is the number of reported
items. The page shows "דיווחים: N" on the row and the reasons over the details, beside "הסר מהדף".

| Table | What | Kept |
|---|---|---|
| `community_items` | `id, site, kind, account, cid, name, detail, price, rating, lat, lon, status` (`review`, `approved`, `rejected`, `replaced`, `removed`), `updates, dup_of, day, created, decided, reason, points` | approved: until replaced or removed; the rest 12 months after the decision. On account deletion the pending and rejected items go and the approved ones lose the account |
| `community_reports` | `item, account, reason, t`; one row per account per item | while the item is on its page: the rows go when it is removed or replaced, when its row is deleted, and with the account that reported |
| `community_log` | `t, item, action, detail`: the admin's decisions, no account | 12 months |
| `site_prices` | `site, adult, child, season, t` | until changed |

### Weather

`skiin/weather.py` (spec 12, "מזג אוויר"). The phone asks this server by site; the server asks Open-Meteo
(`api.open-meteo.com`, free, no key, CC BY 4.0: the app names "Open-Meteo.com" as the source) for the site's centre
from the catalogue, so no weather service ever sees a phone or its position. An answer is kept 30 minutes per site;
after a failed fetch the service is asked again for that site only a minute later (the last copy, or 503, meanwhile).

**The server refreshes by itself** (`Weather.refresh`, one pass a minute in a thread of its own): a site with skiers
(a presence beacon in the last 10 minutes) when its copy is 28 minutes old (2 minutes early, `ACTIVE_EARLY_MS`, so
a slow pass or a queue never leaves it older than the 31 minutes of spec 12's check; a phone's own call still fetches
at 30), the rest the oldest copy first. The passes start a minute apart whatever one took (`web.tick_wait`), and the
alert runs also when the refresh raised (`web.weather_pass`). Every
call out, a phone's or the server's, is taken from one budget: 60 a minute, 600 an hour, 5,000 a UTC day; over it
nothing goes out. All 3,452 sites every 3 hours would be 27,616 calls a day, so the interval of a site without
skiers is stretched to what fits 3,500 calls a day (`IDLE_DAY_CALLS`): 23.7 hours with today's catalogue
(`Weather.slow_ms`; logged once). The other 1,500 are for sites with skiers (52 a day each when busy all day) and
for phones. The 3,500 are a ceiling: a site without skiers is not fetched while the day's window has no more left
than the sites with skiers now still need until 00:00 UTC (`Weather.reserve`: one call per 28 minutes each), so when
a day is short of calls the sites without skiers give way first (one not fetched for 48 hours loses a day of its
history), and the total stays inside the 5,000. Each fetch brings the 2 days before today too, so the daily history has a closed row for every day as
long as a site is fetched once in 48 hours. When one of the site's last 7 days has no row, or only a row written
before that day was over (a forecast of it), the fetch asks for the days back to it, up to 7 (`Weather.past_days`,
`PAST_MAX`): a new site gets its last week at once, and days the server was down or the budget was short are closed
by the first fetch after them. It is the same one call: Open-Meteo counts a request of up to 2 weeks as one call,
and 7 days back with 7 ahead are 2 weeks. A hole older than 7 days stays (closing it needs the archive service:
more calls). The request has 11 variables, and Open-Meteo counts more than 10 as a fraction more than one call
(about 1.1), so 5,000 of ours are about 5,500 of its 10,000 a day. A pass makes at most 30 calls and stops after 3 failures; a site without
skiers that failed is tried again after 30 minutes.

| Call | Answer |
|---|---|
| `GET /v1/sites/<site>/weather` (public, logged like an anonymous call) | `{site, t (ms of the fetch), source: "open-meteo", stale, today (the site's date), now: {temp_c, code, wind_kmh, snow_depth_cm}, new_snow_24h_cm, days: [{date, code, tmin_c, tmax_c, snow_cm, wind_kmh}] (today and 6 more)}`. `code` is the WMO weather code; numbers are whole except snow (one decimal); a missing value is null. `stale: true` when the service failed and this is the last copy (see `t`). `503 weather_unavailable` when there is no copy at all, `404 no_site` |
| `GET /v1/sites/<site>/weather/history?from=YYYY-MM-DD&to=YYYY-MM-DD` (public) | `{site, source, sky_from: 7, sky_to: 18, missing: [dates], days: [...]}`: `days` as above, for the days up to today that a fetch saw (the first 120 days of the range), each with `sky`: the 12 weather codes of 07:00 to 18:00 by the site's clock (`sky[0]` is 07:00; null for an hour or a day without them), and `final`: true when the row was written after the day was over at the site (false: a forecast of the rest of that day, as today's always is). `missing`: the days of the range, up to the site's today, that have no row. `400 bad_range` (also for a date that does not exist) |

| Table | What | Kept |
|---|---|---|
| `weather_cache` | `site, t, body` (the answer above without site and time) | replaced on each fetch |
| `weather_day` | `site, day, code, tmin, tmax, snow_cm, wind_kmh, t, sky` (JSON: 12 hourly codes) | without a limit (spec 12) |

### The user's own data: backup of ski days

`skiin/mydata.py` (spec 11, "החשבון שלי" and "ייצוא, ייבוא, גיבוי ושחזור"; spec 12). A backed-up day is the phone's
recording file of that date (the lines of `core/rec/RecFormat.kt` without the install's id), gzip, opaque to the
server. It belongs to the account, is shown to nobody else and never in the admin view. The body limit is 1.1 MB, so
a day goes up in parts of at most 900 KB; a new copy replaces the old one only when its last part is in.

| Call (account) | Body | Answer |
|---|---|---|
| `GET /v1/me/stored` | | `{name, avatar, group, push, terms}` (1 or 0), `{backup_days, backup_bytes, proposals, points, plans, plan_links}` (counts; `plan_links` is the plans that have a live shared page): "מה שמור עליי בשרת" |
| `GET /v1/backup` | | `{days: [{date, site, rec_ms, bytes, parts, t}], bytes}`, oldest first, complete copies only |
| `PUT` or `POST /v1/backup/<date>/<part>` | the part's raw bytes (`application/gzip`); headers `X-Parts` (1-64), `X-Version` (`[A-Za-z0-9._:\|-]{1,64}`, the same for every part of one copy), `X-Site` (the site key or empty, up to 64), `X-Rec-Ms` (the day's recording time) | `{ok, complete}`. `400 bad_part`, `bad_version`, `empty`, `bad_day`; `413 backup_full` (1 GB packed per account, not in the spec) |
| `GET /v1/backup/<date>/<part>` | | the part's bytes, headers `X-Parts`, `X-Site`, `X-Rec-Ms`, `X-Version`; `404 no_day` |
| `DELETE /v1/backup/<date>` | | `{ok}`: a day deleted on the phone |
| `DELETE /v1/backup` | | `{ok, days}`: "מחק מהשרת" |

`DELETE /v1/me` deletes the backup with the account.

| Table | What | Kept |
|---|---|---|
| `backup_days` | `account, date, version, site, rec_ms, parts, bytes, t`: the complete copy of each day | until the user deletes it or the account |
| `backup_parts` | `account, date, version, part, parts, site, rec_ms, data` | the parts of the complete copy and of one coming up |

### The terms, the saved trip plans and the shared plan page

`skiin/plans.py` (spec 12, the row "אישור תנאים"; spec 07, "תכנון טיול": "בשמירה, התוכנית עצמה לגיבוי", "עד 10
תוכניות שמורות", "'שתף את התוכנית' יוצר קישור לדף התוכנית, לקריאה בלבד").

| Call (account) | Body | Answer |
|---|---|---|
| `PUT /v1/me/terms` | `{version, t}`: the version of the document (`[A-Za-z0-9._-]{1,32}`) and when the user accepted it on the phone (ms; without it, or later than the server's now: now) | `{ok, version, t, accepted}` as the GET. A version sent again keeps its first time. `400 bad_version`, `bad_time` |
| `GET /v1/me/terms` | | `{version, t, accepted: [{version, t}]}`: the last acceptance (both null when there is none) and every version accepted, the last first (20 at most, not in the spec). "Last" is by when the server heard of it, not by `t`, so a phone clock that is behind does not hide a newer version |
| `PUT /v1/me/plans/<id>` | the plan: a JSON object, at most 32,768 bytes and 8 levels deep (not in the spec). `<id>` is the phone's key of the plan (`[A-Za-z0-9_-]{1,64}`; the app's is `<site>_<first day>`) | `{ok, id, t}`. The same id again replaces the plan. `409 plans_full` at an eleventh plan ("אפשר לשמור עד 10 תוכניות. מחק תוכנית ונסה שוב"); `413 plan_too_big` ("התוכנית גדולה מדי לשמירה"); `400 bad_plan` (not a JSON object, too deep, `NaN`, a number too large to be one such as `1e999`, half a character) |
| `GET /v1/me/plans` | | `{plans: [{id, t, plan, share}], max: 10}`, the last saved first; `share` is the link of the plan's page or null |
| `GET /v1/me/plans/<id>` | | `{id, t, plan, share}`; `404 no_plan` |
| `DELETE /v1/me/plans/<id>` | | `{ok}`; its shared page goes with it |
| `GET /v1/terms[?have=N]` | public, no account | `{terms:'skiin-terms/1', version, material, updated, sections?: [{h, p}]}`: the terms document in force, from `skiin/terms.json` or `SKIIN_TERMS_FILE`; `sections` only when `version > have`; `version: 0` when the server has no document. `material` is the last version that changed what the user agreed to; `{km}` in a paragraph is the recording range |
| `POST /v1/me/plans/<id>/share` | | `{ok, link, path: "/p/<link>", t, expires}`. `link` is 22 characters (128 random bits); the page's address is the server's address and `path`. A plan that is shared already gets the same link. `404 no_plan` |
| `DELETE /v1/me/plans/<id>/share` | | `{ok}`: the page is removed at once; sharing again makes a new link |

`GET /p/<link>` (no token, a browser): the plan's page, Hebrew, right to left, read only; `404` with the page "הדף
הוסר" for a link that was ended, is older than 12 months (spec 12) or never was, and for any other address under
`/p/` (a link pasted with a character after it). `HEAD /p/<link>` (a link previewer) is the same answer without
its body; `HEAD` of any other address is `405`. The page is one HTML file with its
own style and nothing else: no script, picture, form or link, under a `Content-Security-Policy` of `default-src
'none'`. It is not cached (`no-store`) and not for search engines (`X-Robots-Tag: noindex` and the same in the page).
It shows the plan as it is kept now, so a plan saved again is what its link shows.

The server does not read a plan when it is saved. The page reads these fields only, each checked for its kind and
escaped, and shows nothing else of the plan and nothing of the account (no name, id or time):

| Field of the plan | On the page |
|---|---|
| `site` | the site id; the name is the server's catalogue's. `site_name` is shown when the id is not in the catalogue |
| `country` | beside the name |
| `from`, `to` | `YYYY-MM-DD`, shown as `DD.MM.YYYY` |
| `days`, `adults`, `children` | whole numbers: "ימי גלישה", "מבוגרים", "ילדים" |
| `level` | `beginner`, `intermediate`, `advanced` (`Level.key` in `core/planner/Trip.kt`) |
| `cards: [{date, morning, lunch, afternoon}]` | a card a day, 21 at most: the names of the areas and of the restaurant (80 characters each). A missing area is "כל ההר", a missing lunch "עוד אין המלצה מגולשים" |
| `gear: {shop, price}` | the shop's name and its price a day |
| `budget: {pass, rent, food, total, partial, currency}` | whole numbers; a missing row is "אין מחיר עדיין"; `total` with "(חלקי)" when `partial` is true; `currency` up to 8 characters |

- Everything is kept by the account: a move to another phone keeps the terms, the plans and the links, and
  `DELETE /v1/me` and the dormant pass delete them (a step of `Store.delete_account`). They do not keep a dormant
  account: spec 12 lists what does. A write for an account that is gone is refused (401) in its own transaction.
- A link is never in the log: the log line of the page is `anon /p`, and every other line has `/p` for any address
  under `/p/` (`web.log_path`), whatever the method, the result or the failure: a link with a character after
  it is `anon /p`, a `POST` is `POST /p 404`, a refused body `anon /p`, a failure `error GET /p: <its kind>`.

| Table | What | Kept |
|---|---|---|
| `terms` | `account, version, t, recv`: a row a version the account accepted; `t` by the phone, `recv` by the server | until the account is deleted (spec 12) |
| `plans` | `account, id, body, t`: the plan as JSON text | until the user deletes it or the account; 10 an account |
| `plan_links` | `link, account, plan, t`: one live link a plan | until sharing stops, the plan or the account is deleted, or 12 months (spec 12) |

### Moving the account to another phone

`skiin/handover.py` (spec 11, "החשבון שלי": "העברה לטלפון חדש", "העברה מטלפון ישן"; spec 10, rules 1 and 4). The old
phone asks for a transfer code and shows it as 8 digits and as a QR of `skiin://move?code=<8 digits>`; the QR is the
same code, so the server has nothing more for it. The new phone sends the code to see whose account it is, and again
to take it. The server keeps only the hash of a token, so the new phone gets a fresh token and the old one stops
working at once: the old phone is signed out (rule 1: one phone at a time).

| Call | Body | Answer |
|---|---|---|
| `POST /v1/move/code` (account, the old phone) | | `{code: "12345678", expires (ms), valid_s: 600, uri: "skiin://move?code=12345678"}`. One live code per account: a new one ends the one before. `429 too_many` after 10 codes in 10 minutes (not in the spec); `429 busy` after 10,000 codes of all accounts in 10 minutes; `401 no_account` when the token was ended by a move while the call was on its way |
| `POST /v1/move/find` (no token, the new phone) | `{code}` | `{name, days}`: the display name (or null) and the number of backed-up days, for "נמצא החשבון של [שם]. N ימי גלישה". The code stays live |
| `POST /v1/move/claim` (no token, the new phone) | `{code, secret}`, and optionally `{lang, app}` of the new phone. `secret`: 16 to 128 printable ASCII characters without spaces that the new phone made at random for this move and keeps until it has the answer (`400 bad_secret` otherwise) | `{account, token}`, the shape of `POST /v1/account`. The code is used up. Sent again with the same `code` and `secret` within 10 minutes of the first time, it answers the same `{account, token}` and changes nothing |
| `GET /v1/move/state` (no account; `Authorization: Bearer <a token that got 401>`) | | `{moved}`: true when that token was ended by a move, for "החשבון עבר לטלפון אחר" on the old phone; false for any other token or none |

- `code` is 8 digits; spaces and hyphens between them are dropped. Anything else is `400 bad_code` and is not
  counted as a guess.
- `410 expired` ("הקוד פג. צור קוד חדש"): the code ran out (10 minutes), was used once, or was replaced by a newer
  one. `404 not_found` ("הקוד לא נמצא. בדוק את הספרות ונסה שוב", not in the spec): no such code in the last 20 minutes.
- `429 blocked` ("יותר מדי ניסיונות. נסה שוב בעוד 10 דקות", not in the spec): 5 wrong or ended codes from one network
  address within 10 minutes, on `find` and `claim` together; the right code is refused too until the oldest of the
  five is 10 minutes old. An IPv6 address counts as its /64 (one line or one server has all of it); an IPv4 address
  counts as itself, so phones behind one shared address share the five.
- `429 busy` ("השרת עמוס כרגע. נסה שוב בעוד כמה דקות", not in the spec): 60 wrong or ended codes within a minute from
  all addresses together close `find` and `claim` for everybody until the minute passes (a refused call is not
  counted). With that, blind guessing gets at most 86,400 tries a day against 10^8 codes, whatever the number of
  addresses; the price is that a flood of wrong codes can hold moves up while it lasts. When the memory of wrong
  guesses is full (50,000 networks) its oldest network is dropped, never all of them.
- **A lost answer.** The new token is only in the answer of the claim. A claim that came with a `secret` can be sent
  again, with the same code and secret, for 10 minutes after the first time: it gets the same token and account,
  signs nobody out and is not counted as a guess. Another secret, or none, gets `410 expired` like any ended code,
  and so does a repeat after the account moved on to a third phone. The token of such a claim is derived from the
  code, the secret and a key made when the server starts; only a hash of the secret is kept, in memory. A claim
  without `secret` (an older app) works once and cannot be repeated. A restart of the server inside those 10
  minutes ends the repeat too.
- Codes are held by a keyed hash of the code (the key is made at start): a code is found in one step however many
  codes there are, and the time of the look says nothing about the digits. What ran out is dropped from a heap in
  time order. The handover's lock is held for a few dictionary steps; a guess never takes the store's lock.
- On a claim: the old token answers `401 no_account` on every call, the stored push address is cleared, the old
  phone's live point is deleted and the group gets `gone`, and its open event line gets `bye`. A code the old phone
  asked for while the claim was running ends with the claim. `Handover.current(account, token)` says whether a
  token is still the account's, for calls that checked it just before the move. The account keeps its
  name, figure, group membership, points, proposals and backup; the new phone reads them with the usual calls
  (`GET /v1/me`, `GET /v1/backup`).
- Codes, the count of codes per account and the addresses of wrong guesses are in memory only, for 10 to 20 minutes:
  a restart ends every live code. A code is never logged (it travels in the body; the log has the hour, the path and
  the result).
- Identifying the account by the recovery phone number (an SMS code) is not built: it needs an outside provider.

| Table | What | Kept |
|---|---|---|
| `moved_tokens` | `token_hash, account, t`: the hash of a token ended by a move; it only answers `/v1/move/state` | 90 days (not in the spec), or until the account is deleted |

### Admin

`/admin` in a desktop browser: password and a one-time code from an authenticator app. 5 failures block sign-in for
15 minutes; 12 hours idle ends the session. The live view shows per site the skiers now and the points on the map,
rounded to 10 m, with what the skier does and the age of the point. It has no names, accounts, groups, tracks or
speeds, and the points come in a new random order on every refresh.

`GET /admin/api/live` also gives each site `weather: {t, temp_c, code}` (the kept copy; the view never calls the
weather service; dimmed when older than 3 hours) and `health: [{key: "weather", name, state (ok, slow, fault), label,
last, since, note}]`: the time of the last fetch that worked for a site with skiers (for any site when none has
skiers): under an hour "תקין", under 3 hours "איטי", over them "תקלה" and the red bar "תקלה: מזג אוויר מאז HH:MM".
A fault that lasts 5 minutes sends one mail (when mail is set up), and not more than one an hour. When the line is
not "תקין" and the server's own budget of calls out is used up, `note` says so ("מכסת הקריאות היוצאות נוצלה",
`budget: true`) and so does the mail: the cause is then our budget, not the weather service.

**The health panel** (`admin.Health`, spec 12 "מדדי בריאות"; installed by `Weather.install`, its minute runs from
`Weather.watch`). `health` has a line for each metric of the spec's table, in its order, each
`{key, name, state (ok, slow, fault, none), label, last, since, note, value, unit, text}`:

| `key` | Measured from | תקין / איטי / תקלה |
|---|---|---|
| `up` | not measured here: only a check from outside can see that the server is down. Always `none` ("לא נמדד") | |
| `latency` | `Health.took(ms)`, which the HTTP side does not call yet: `none` until it does | median of 5 minutes: to 500 ms / to 2 s / over |
| `live` | the live points that came in the last 5 minutes: arrival here minus the fix's time on the phone (the point goes on to the group in the same call). Only the median leaves the function | to 5 s / to 15 s / over |
| `voice` | `Health.voice_sent(ms, ok)`, not called yet: `none` until it is | median of 5 minutes: to 1 s / to 10 s / over, or more than 5% not sent in half an hour |
| `weather` | `Weather.health` (above) | under 1 h / under 3 h / over |
| `nightly` | the queue: `publish_failed` in `queue_log` in the last 24 hours is a fault; an approved change or an undo still waiting more than an hour after its 03:00 is a delay | |
| `errors` | the server's counters (`App.stats`: every request, and those answered 5xx), a minute apart, over 5 minutes | to 1% / to 5% / over |
| `disk` | the volume of the database file | over 30% free / 10% to 30% / under 10% |

A line with no call of its kind in the last 5 minutes is "תקין" with the note "אין תעבורה"; a line that cannot be
read is `none` with the kind of failure as its note, and the others go on. A line in "תקלה" for 5 minutes without a
break sends one mail, and not more than one an hour for that line (the weather line's mail is the weather's own).
`GET /admin/api/health/<key>` (admin) is the line's last 24 hours:
`{key, name, unit, from, to, samples: [[t, state, value], ...]}`, a point a minute; a click on a line of the panel
draws it. The points are kept in memory (the panel must work when the volume is full), so a restart starts the
graphs again, and they are taken only while the server's own weather refresh is on (`SKIIN_WEATHER_REFRESH`).

`GET /admin/api/live` also gives each site of the list `questions` (open questions) and `pending` (map changes in
the queue's tab "ממתינים"), and `summary.questions` (open questions at all sites).

## Not built yet

Sending pushes (FCM), the Play Integrity check of the daily token, pinning the token key on the phone, photos of sites, three lines of the admin's health panel (the availability needs a check from outside; the response time and the voice relay wait for the HTTP side to report them: `Health.took`, `Health.voice_sent`), building plans on the server (the phone builds them; saving and the shared page exist), the
partner programme (published changes leave `todo` rows), the recovery phone number (an SMS code; transfer codes exist), share pages of a holiday (the plan's page exists), leaderboards, the group summary, the
"דיווח בטקסט" queue item (no text-report call exists yet).
