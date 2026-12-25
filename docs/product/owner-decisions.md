# Ski-In: product decisions and requirements (owner's words, 25 Dec 2026)

Read together with BRIEF.md (visual language and product facts). This file is the source for per-screen specs.

## Working method
Design -> per-screen spec -> architecture document -> rebuild the app in a clean project (porting the proven
engines: 3D map/globe renderer, background recording service, day reader). Nothing is developed without an
approved design and spec.

## Decisions
- Recording/privacy: no tracking outside ski resorts. Farther than 100 km from any resort the app does nothing.
  Within range a light background check only detects arrival. After arriving and opening the app once, recording
  continues by itself (screen off, phone in pocket) while within 100 km of the resort; stops by itself beyond it.
  The user can stop recording any time. All of this is shown at first run before permissions.
  (Open: owner said "100 or 150 km"; recommendation is one number, 100.)
- Permissions: precise location, location "all the time", notifications, unrestricted battery. Continuing without
  completing is allowed with an explanation of what will not work.
- Home: big "to the mountain map" button only when the device was in a resort within the last 24 h; otherwise the
  globe is the main entry. Group strip first when the user is in a group. "Today on the mountain" only on a day
  with at least one run. Bottom bar: בית, חופשות, סטטיסטיקות, שותפים, עוד.
- Auto-open: default ON: when the user is skiing and unlocks the phone, the map shows directly (Android cannot
  auto-launch after unlock; practical route is a persistent lock-screen notification that opens the map, or the
  "display over other apps" permission; open question). Also "start the app automatically at a resort".
- Map: my position, group avatars, navigation entry, floating microphone for voice/AI map edits. Weather from a
  meteorological service changes the map look (cloud, snowfall, sun) clearly but never hides the map; a constant
  weather label; a weather screen with forecast forward and history backward. (Weather screens are design round 2.)
- Navigation: current one is not good enough; rebuild. Entry from the map. Destinations: group member, restaurant,
  lift, back to hotel, a point on the map. Level filter: blue only / up to red / all. Several route options with
  time, distance, lifts, warnings. Guidance readable at a glance with gloves; off-route recalculation.
- Group: default visible to the group; one-tap "hide me now" with a clear warn state; walkie-talkie
  (press-and-hold talks to the whole group); member list with what each is doing, show on map, navigate to.
  Group summary at the end of a holiday (round 2).
- Avatar: man/woman; adult/youth/child; skin colour; helmet; goggles (clear, lens colour); jacket; gloves (new);
  trousers; skis; "surprise me"; 3D preview like the app's existing one.
- History: holidays list, holiday page (numbers, records, day by day, fast replay on the map), day timeline
  (every lift, run, rest by time). Weather of each ski day shown (round 2). Share a holiday: the app creates a
  recap page on our server and the user sends the link by WhatsApp; he chooses what to expose; link can be
  revoked (round 2).
- Statistics: all-time km skied, vertical metres, runs, lift rides, km on lifts, highest point, ski hours, longest
  run, personal records, by season, by piste colour; weather records (coldest, hardest weather) in round 2.
- Speed: no instantaneous top speed anywhere. The speed record is "the fastest run": average speed over a whole
  run from point to point (proposed: at least 800 m or 90 s; a stop over 20 s splits a run). No speed ranking
  during a holiday, not even in the group; group comparison only in the end-of-holiday summary; general
  leaderboards have no speed (km, vertical, runs, longest run), opt-in with a nickname (round 2).
  NOTE: the round-1 artboards still say "מהירות שיא"/"מהירות מרבית"; the spec must define the new metric.
- Resorts: list with search; resort page with facts, "Ski-In skiers at the resort now" (only users with the app
  active, worded honestly), where to eat, cheap ski rental, tips; every missing piece invites adding it.
- Trip planning: where, when, who, day-by-day plan and budget, built from what skiers added.
- Content: users add restaurant, rental, tip, map fix, photo; the server approves; contributors earn partner points.
- Partner programme: permanent bottom-bar tab + a settings row. Pitch; signup (personal details, identity check
  with passport or ID, signed agreement, payment details); dashboard always showing my share, estimated worth per
  exit scenario ("estimate only, not a promise"), what to add now. (Open: real equity vs points; lawyer needed.)
- Settings: language; open straight to the map when skiing; auto-start at a resort; recording (status, stop, full
  sampling everywhere, checklist/permissions); group & privacy (hide me, who sees me, walkie-talkie); units;
  notifications; maps & storage; backup, export, import, sync; partner signup; about, terms, version number.
- App size: small install file (app + globe only, no resort maps). First run asks where you mostly ski; per-country
  downloads (Austria, France; not a continent) each with its size in MB shown before download; opening a region
  not downloaded asks with the size; two detail levels (light: terrain, pistes, lifts; full: also decorations such
  as cows, helicopter, balloons, cars); "maps & storage" screen in settings. Wi-Fi by default. (Screens: round 2.)
- Server: the app works through a server (positions, walkie-talkie, maps download, map edits incl. AI/voice
  edits, community content, weather, share pages, partner data). Users have only the app; the owner has an admin
  view. Admin sees skiers without personal identifiers. The server decides map changes from: user edits, the
  tracks actually skied (new path many ski -> add; marked piste nobody skis -> remove), and answers to questions
  sent to skiers nearby ("you were at piste 7, is it closed?").
- Offline: the mountain has poor reception; recording, the downloaded map, today's numbers and history must work
  with no network; group positions show the last known state with its age.

## Navigation: the whole route at once (owner, 2026-12-25)
- Navigation shows the WHOLE route at once, not turn-by-turn only: skiers do not look at the phone while skiing.
- The skier must see in one glance the full sequence: which pistes to ski, where to ride up (which lifts), in order, to the destination.
- Typical use: look once before setting off and again at each stop (lift queue, on the lift), then put the phone away.
- Approved by owner: a short voice prompt in the earphone before each junction or change of leg (for example "at the end of the piste, lift B2"); it can be switched off.
- The voice prompt plays through the earphone when one is connected, otherwise through the phone speaker (owner).

## Recording reliability (owner, 2026-12-25)
- Finding from the real Ischgl recordings (15-17 Dec, one phone, power saving on), measured: GPS is fine with the screen off while the phone is awake (about 95% of points accurate), but in deep sleep (deviceIdle, about 5 of 7.75 hours of each ski day) accurate points drop to about 1-3 per minute.
- Owner decision: we will verify this on real phones and do whatever is needed so recording keeps receiving positions; server pushes will be used to help (the server notices a phone in a resort that stopped sending good positions and sends a high-priority push that wakes the app to restore positioning).
