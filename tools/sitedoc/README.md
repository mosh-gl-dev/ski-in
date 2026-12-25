# tools/sitedoc: the map as data

Steps 1 and 2 of `docs/MAPDOC-PLAN.md`. For one site, an editable JSON map document with stable ids, plus a
bind sidecar that ties every doc id to what is baked in the planet. The baked planet is never changed.
The phone will later apply edits on top of it through the bind.

## Files

| Path | What |
|---|---|
| `tools/sitedoc/planet_io.py` | Reads a `.planet` file: the header, sites, per-line arrays, places and instance rows. Also holds `Frame`, the site-local metre frame, which is exactly `Planet.place`. |
| `tools/sitedoc/extract_skimap.py` | Cuts the site's OpenSkiMap lifts and runs, with their ids, out of the git-ignored dumps. |
| `tools/sitedoc/make_doc.py` | Generates the doc, the bind and the ids map. |
| `tools/sitedoc/check_doc.py` | Strict check of the doc and bind against the current planet. |
| `tools/sitedoc/sitedoc_common.py` | Paths, slugs, deterministic JSON, the persisted ids map. |
| `app/src/main/assets/sitedoc/<site>.doc.json` | `sitedoc/1`: lifts (with sections), runs (with segments), unnamed pieces (`seg:`), places, props, crowds, aliases. Generated only, never edited by hand. |
| `app/src/main/assets/sitedoc/<site>.bind.json` | `sitedoc-bind/1`: id to relative line indices (in child order), place index, crowd index and instance rows, plus baked-only lines (rivers). It is guarded by `header_sha1`, `file_sha1` and `lines_sha1`. |
| `data-sources/sitedocs/ids/<site>.ids.json` | id to source keys and a geometry signature. An id is never recomputed: a run reuses ids by source key first (OSM way, ref, hand entry), then by geometry, and only then mints a new one. Keys shared by several objects (a route relation over several piste ways) count less than unique ones, and pairs are taken best first, so the order of the baked lines never decides who keeps an id. Entries are never removed. |
| `data-sources/sitedocs/src/<site>.skimap.json` | The OpenSkiMap extract (ids, refs, names, OSM sources, geometry). |
| `tools/sitedoc/ops_schema.json` | Step 2. The model's response `{ops, reply_he, ask, focus}`; send `ops.model_schema()` (the file without `$schema`/`$id`) as `output_config.format`. 0 optional properties, 2 unions, no numeric ranges. |
| `tools/sitedoc/batch_schema.json` | Step 2. The stored batch envelope and its `res[i]`. Never sent to the model (it has optional fields and a free-form `ops` item). |
| `tools/sitedoc/rules.json` | Step 2. What the schema cannot say: ops per kind, props per kind, enums, ranges, spatial and batch limits, diff classes, error codes. Shared with the Kotlin DocOps. |
| `tools/sitedoc/ops.py` | Step 2. Normalise ops, aliases, anchors, validator, `fold`, `diff`, `propose`, revert, orphans. |
| `tools/sitedoc/make_heights.py` | Writes `data-sources/sitedocs/heights/<site>.heights.json`: `Planet.heightKm` (a numpy port of `locate` + the hgrid triangles) on a 100 m grid of site metres. Used for uphill/downhill, the bottom/top of runs, and which end of a lift is its bottom. |
| `tools/sitedoc/golden/*.json` | Step 2. 77 cases with expected diff classes or error codes, plain JSON for the Kotlin JVM test too. |
| `tools/sitedoc/test_ops.py` | Runs the golden cases (exit 1 on any failure). |
| `tools/sitedoc/preview.py` | Top-down before/after PNG of a batch, changed ids highlighted. |

Frame: integer metres `[e, n]` around `site.ll`, with
`e = (lon - lon0) * 111320 * cos(lat0)` and `n = (lat - lat0) * 111200`, which is the same as
`Planet.place` (PlanetData.kt). No heights are stored: everything is draped on the baked ground.
The doc geometry is the baked line itself, mapped back to metres, so an unedited doc reproduces the bake.

Ids follow `^(lift|run|seg|place|prop|crowd|u):[a-z0-9-]+(/[a-z0-9.-]+)?$`:

- `lift:<ref>`, or `lift:<slug(name)>` when there is no ref, or `lift:zip-<n>`;
- `run:<runn text>` owns its segments `run:1/s01...`;
- `seg:osm-w<way>` for pieces without a run number (`seg:<sha8>` with `unstable: true` when there is no source id);
- `place:<slug>` for hand places and `place:osm-n<id>` / `place:osm-w<id>` for OSM ones;
- `prop:<model>-<near place>` and `crowd:<near place>[-party]`; a baked crowd that no hand entry owns becomes a crowd
  object read from the planet header (`src: planet:<name>#crowds[k]`, key `baked-crowd:<e>,<n>` rounded to 10 m), named
  after the nearest hand place within 400 m, else the nearest place within 2 km;
- children are `<id>/sec.<k>` (lift sections) and `<id>/sNN` (run segments).

Slugs transliterate Russian Cyrillic (BGN/PCGN-like, no diacritics) and Georgian (national romanization, no ejective
apostrophes): `Красная Поляна` -> `krasnaya-polyana`, `გუდაური` -> `gudauri`. Latin is unchanged; other scripts (Hebrew,
Persian) still give an empty slug and the `osm-w<way>` / sha fallbacks. An ids-map entry that is not a well-formed id
(left by an early trial run) is dropped on load.

A site baked into two planets (Via Lattea `14b19251268d`, La Rosiere `fade02c3f18b`: fr_22k and it_22k) has one doc and
bind per planet. Its home planet (`planet_of`: `SITE_PLANET`, the override, else the first of `PLANET_NAMES` that has
it) keeps `<site>.doc.json` / `<site>.bind.json`; the other planet writes `<site>.<planet>.doc.json` / `.bind.json`
(and `logs/<site>.<planet>.log`). The ids map is shared, so an object has one id in both; its geometry signatures come from the home planet (the other planet keeps a stored sig, since its bake differs by a metre), so the map does not depend on run order. `check_doc.py <site> --planet it_22k`
checks the secondary pair; every bind records its planet.

The viewer pack's editIds (`osm-` + sha1, see `tools/build_ischgl_edits.py`) and refs as written (`lift:B3`)
are aliases.

## Commands

Run from the repo root with the project's Python (`data-sources/pyenv/Scripts/python.exe`):

    python -I -X utf8 tools/sitedoc/extract_skimap.py 3e67d6a45d39   # only when the OpenSkiMap dumps change
    python -I -X utf8 tools/sitedoc/make_doc.py 3e67d6a45d39 [--planet at_20k]
    python -I -X utf8 tools/sitedoc/check_doc.py 3e67d6a45d39       # exit 0 ok, 1 failures, 2 planet re-baked

`check_doc.py` also fails when a bind entry names an unknown object, when a doc lift, run, piece or place has nothing baked, and when a line other than a river or a rail is listed as baked-only.

After every re-bake of the planet, re-run `make_doc.py`. The ids stay the same and only the bind changes.
`make_doc.py` is deterministic: running it twice gives byte-identical files.

Inputs that `make_doc.py` reads: the planet header and line/instance sections, the skimap extract,
`data-sources/osm/<key>.json` (zip lines, OSM places), `tools/reality/<key>.json` (lift looks, places,
props, crowds) and `app/src/main/assets/packs/<key>_map.csv` (pack aliases). The site to key map is
`SITE_KEY` in `sitedoc_common.py`.

## Ops core (step 2)

    python -I -X utf8 tools/sitedoc/make_heights.py 3e67d6a45d39   # after a re-bake (the uphill direction)
    python -I -X utf8 tools/sitedoc/test_ops.py [-v] [name ...]     # exit 0 = all golden cases pass
    python -I -X utf8 tools/sitedoc/preview.py 3e67d6a45d39 --golden tools/sitedoc/golden/05_owner_compound_response.json --out p.png
    python -I -X utf8 tools/sitedoc/preview.py 3e67d6a45d39 --batch history.json --batch new.json --out p.png

Two op shapes, both accepted: the dense shape the model returns under `ops_schema.json`, and the sparse
hand shape of the plan. The dense shape keeps the schema inside the structured-output limits of the 5.5
models (every property required, two unions in all): unused fields are `'none'` / `''` / `0`, props are
`[{k, v}]` with string values (`"10"`), and an offset is `{dir, amount, m}` (`amount: "m"` + `m` instead of
`{"m": n}`). `ops.norm_op` makes both canonical. Enum values compare case-insensitively (the 5.5 models may
change capitals) and are stored in the spelling of `rules.json`.

A stored batch is `{v, batch, site, base_rev, device, seq, t, via, req, because, ops, res}`: ops as received,
and `res[i]` = what was resolved for op i (`id` after aliases, `u` minted for a tmp name, `at_m` the point in
site metres, `target` of a revert). Replay uses `res` and never re-resolves, so a fold is deterministic.

- **fold(base, crowd, personal, ctx)** is pure. Crowd batches (L2) in server order, then personal ones (L3) in
  device order. Reverted batches are skipped; a stored batch that no longer validates is skipped and reported.
  An op whose target is missing (gone in a newer doc rev, or created by a reverted batch) is an orphan; the
  rest of its batch still applies. On replay a `STATE` error (a crowd delete under an older personal edit) is
  an orphan too. A new batch is all or nothing. A batch id is used once (it names revert targets and mints ids).
- **diff(prev, new)** gives ids per class: `PROPS_LIVE` (name, he, ref, colour, station colour, text),
  `PROPS_REBUILD` (kind, seats, state, grade, models, sizes), `HIDE` (delete/restore of a baked object, an
  overlay object that goes away), `GEOM` (at, lines), `NEW` (an overlay object appears or is restored),
  `TERRAIN`.
- **revert** `prev` = the latest earlier batch of the same layer that is neither reverted nor itself a revert,
  so undo, undo walks back. A revert goes alone in its batch, cannot be reverted (v1), and a batch that is
  reverted already cannot be reverted again (`STATE`).
- **tmp names** become `u:<uuid v3 of 'skiin:<batch>:<tmp>'>`, the same as Java's `UUID.nameUUIDFromBytes`.
  A tmp must not contain `:`, be a context word (`finger`, `me`, `focus_point`, `prev`) or an existing id or
  alias (it would hijack later ops on that id). An empty tmp defaults to `add<i>` / `note<i>` (i = op index).
- **anchors**: `t` runs from the bottom (0) to the top (1). The bottom of a lift is its lower end by ground
  height (the zip line runs downhill). On a run, `t` is a height fraction between its lowest and highest
  point. `beside` is a bit (18 m at a 600 m span) to the left/right of a line looking uphill, or screen
  left/right of a point (`heading_deg` = compass bearing of screen-up). `bit = clamp(0.03 x span_m, 5, 40)`,
  `some = 3 bit`, `lot = 8 bit`, each capped at 300 m (the move limit). Points are rounded half up. An anchor
  on, `between` to, or `toward:`/`away:` a deleted object is `STATE`. `Toward:` prefixes compare case-insensitively.
- **TOO_FAR** (move > 300 m, lift end > 150 m) is only checked for a new batch; the harness turns it into an ask.
- **profiles**: `phone` returns `NOT_YET` for terrain and clear_trees after validating them; `harness` applies
  them to the effective doc's `terrain` list.
- The doc frame carries `r_km` (site radius) for the `OUTSIDE_SITE` check (`make_doc.py` writes it).
- **text props** reject C0/C1 controls, U+2028/9, bidi embeddings/overrides/isolates (U+202A-E, U+2066-9) and
  lone surrogates; LRM/RLM are allowed. Only ASCII spaces are trimmed; lengths count code points. Numbers must
  be finite.

Kotlin port, details that must match: rounding half up (`Math.round`), a 10 m sampling step on runs, a 50 m slope
step, case-insensitive enums, text length by `codePointCount` (not `length`), trim of ASCII spaces only.

`TOO_FAR` has no confirm flag yet, and the 'more than 1.5 km outside real ground' warning is not implemented.
