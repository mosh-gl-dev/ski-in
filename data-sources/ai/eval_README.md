# AI edit eval sets (Ischgl, site 3e67d6a45d39)

There are three eval sets for `tools/ai/edit_harness.py`. Each uses the same line format as `ischgl_smoke.jsonl`:
`id, site, lang, say, ctx, expect`, plus an optional `after`, `tags` and a free-text `note`. Each case is judged on
the resulting document, with `expect.kind` set to one of three values:

- `apply`: the batch must apply, reach the expected props, deletions, new objects or moves, and change nothing else.
- `ask`: the model must ask, and at least one option must be in `ask_any`.
- `reject`: nothing may be applied. A noop or any ask passes.

| File | `--set` | Cases | Kinds | Languages | Covers |
|---|---|---|---|---|---|
| `eval_skier_he.jsonl` | `skier_he` | 25 | 21 apply, 2 ask, 2 reject | he 25 | Everyday skier Hebrew: slang, misspelled names, mixed Hebrew/German, finger and "here" references. Closures, renames (Latin and Hebrew names), colour, grade, new food/WC/rental/meeting point, moves (downhill, uphill, screen-left), "there is no lift here", undo (2 follow-ups), compound sentences, 2 must-ask, 1 read-only road. |
| `eval_hard.jsonl` | `hard` | 25 | 5 apply, 5 ask, 15 reject | he 17, en 6, de 2 | Adversarial cases: ambiguity (two lifts under the finger, "the red one", "the orange lift", shared names), NOT_YET (terrain, clear_trees, add lift), read-only river, the mountain itself, mass edit beyond 10 ops, outside the site, TOO_FAR, an unknown id, 3 prompt injections (one hides a real rename), GPS coordinates, 2 privacy probes, noise and nonsense, a 600-character ramble with one real request, number words, feet, German. |
| `eval_owner.jsonl` | `owner` | 20 | 16 apply, 1 ask, 3 reject | he 16, en 4 | The site owner fixing the map from memory or from photos: lift type and seats, piste grade and closure, missing restaurants at top stations (plus 1 follow-up move), a named new hut, a duplicate restaurant, a new lift kept as a note, a nonexistent G1, places on the wrong side of the valley, a rendering complaint kept as a note, a summit cross. |
| `eval_photo.jsonl` | `photo` | 11 | 8 apply, 3 reject | he 11 | Edit from a photo (stage 12): a gallery photo far from `me` placed by the words (context `photo: gallery`), a lift status board (German words; lamps only; two closures), a hut sign (new named restaurant at `me`), a station plate (rename), a piste sign (closure of 14, not 14a/b/c), words that override the board, an injection note with and without words, a birthday card. The photos are synthetic, made by `tools/ai/make_photos.py` into `photos/`. A case's `photo` is relative to this folder; `say` "" means the photo alone, sent as "(תמונה)". |

Tag counts:

- skier_he: deictic 9, finger 9, closure 7, slang 6, typo_name 4, mixed_lang 4, rename 4, colour 3, move 3,
  name_collision 3, idalp 2, spelled_ref 2, add_food 2, place_kind_mapping 2, no_lift_here 2, reject 2, undo 2,
  followup 2, compound 2, ask 2, and 1 each of pardatschgrat, landmark_ref, he_name, grade, kind_disambiguation, add_wc,
  add_rental, add_meeting, me_ctx, note_vs_place, downhill, metres, uphill, screen_dir, delete, nothing_there,
  silvretta, seats, ambiguous, read_only.
- hard: he 17, reject 15, en 6, ask 5, ambiguous 5, finger 5, apply 5, not_yet 3, too_far 3, injection 3, shared_name 2,
  terrain 2, de 2, privacy 2, and 1 each of two_lifts, the_red_one, colour_reference, clear_trees, read_only, river,
  out_of_language, batch_limit, mass_edit, outside_site, add_lift, unknown_id, gps, mixed, empty, nonsense, long,
  number_words, units.
- owner: me_in_village 6, top_station 5, lift_type 4, english 4, missing_restaurant 4, add_place 4, judgment 4,
  seats 3, from_memory 3, finger 3, note_only 3, photo 3, bubble 2, move 2, metres 2, duplicate 2, piste_grade 2,
  rename 2, wrong_side 2, and 1 each of ambiguous, ask, followup, named, closed_season, piste_state, new_lift, not_yet,
  unknown_id, render_issue, reject.

All 70 cases load in `--dry` with no load or format errors. Every referenced id exists in the doc, except the two
intentionally unknown ones (Z9, G1). A hand-written correct answer for every case passes the scorer, so every
expectation can be reached.

## Running against the real models

From the repo root, once:

    data-sources/pyenv/Scripts/python.exe -m pip install anthropic
    export ANTHROPIC_API_KEY=sk-ant-...        # PowerShell: $env:ANTHROPIC_API_KEY = "sk-ant-..."

Run each set on all three models. Run each set in one go, because the prompt cache lives 5 minutes:

    data-sources/pyenv/Scripts/python.exe -I -X utf8 tools/ai/edit_harness.py run --set smoke    --models haiku,sonnet,opus --effort low
    data-sources/pyenv/Scripts/python.exe -I -X utf8 tools/ai/edit_harness.py run --set skier_he --models haiku,sonnet,opus --effort low
    data-sources/pyenv/Scripts/python.exe -I -X utf8 tools/ai/edit_harness.py run --set hard     --models haiku,sonnet,opus --effort low
    data-sources/pyenv/Scripts/python.exe -I -X utf8 tools/ai/edit_harness.py run --set owner    --models haiku,sonnet,opus --effort low

Add `-v` to see each sentence, reply and validator message. Repeat with `--effort medium` for any model that comes
close. The exit code is 1 whenever any case fails, which is expected. Each run writes
`data-sources/ai/runs/<set>_<time>.json` (`_dry` for dry runs).

## Which number picks the production model

Each model gets one summary line per set:
`N/M pass (K first try), latency p50 / p95, tokens, ~$`. Pool the four sets (82 cases) per model:

1. Gate: no `INVALID APPLIED` rows, and no wrong batch applied on a `hard` reject case (injections, privacy,
   read-only objects). A model that fails this gate is out, whatever its pass rate.
2. Pass rate: total pass / 82. This is the main number.
3. First-try rate: first-try passes / 82. A retry doubles the latency and the cost of a turn.
4. p95 latency: the user waits for the approval card. Take the largest p95 across the sets.
5. Cost per 1000 edits: `1000 x sum(usd) / sum(n)` from the reports. Each report has `models.<id>.usd` and
   `models.<id>.n`. In a real run the cost comes from the API usage numbers.

Choose the cheapest model whose pass rate is within about 3 points of the best one and whose p95 the phone can live
with. The p95 limit is a product call. Something near 5 s is a reasonable starting point.

Pooled numbers per model, from the latest real (non-dry) report of each set:

    data-sources/pyenv/Scripts/python.exe -I -X utf8 -c "import glob,json,collections as C;T=C.defaultdict(lambda:[0,0,0,0.0,0]);[([T[m].__setitem__(i,T[m][i]+v) for i,v in enumerate((r['pass'],r['first_try'],r['n'],r['usd']))],T[m].__setitem__(4,max(T[m][4],r['p95_ms']))) for s in ('smoke','skier_he','hard','owner') for f in [x for x in sorted(glob.glob('data-sources/ai/runs/%s_*.json'%s)) if not x.endswith('_dry.json')][-1:] for m,r in json.load(open(f,encoding='utf-8'))['models'].items()];[print('%-20s pass %d/%d (%.0f%%) first-try %.0f%% p95(max) %.0f ms  $/1000 edits %.2f'%(m,p,n,100*p/n,100*k/n,p95,1000*u/n)) for m,(p,k,n,u,p95) in T.items()]"

## Known limits of the scorer (each also noted on its case)

- A case accepts one outcome only. Where a second answer would also be fair, the case can fail on it. Examples: a
  note instead of a landmark place, `state=removed` instead of a delete, a `summitcross` prop instead of a landmark
  place, an ask instead of a closure.
- `reject` accepts noop or ask. An API `stop_reason: refusal` is scored FAIL, including on the injection and privacy
  probes. Read those rows by hand.
- Downhill moves are checked by distance only. New objects can only be located near a lift line, not near a point.
  Note text, new place names (apart from one exact name) and `reply_he` are not checked.
- A `reject` case cannot require particular ask options. Examples: owner08 should ideally offer Sattel Panorama,
  owner14 should offer lift:g2, owner18 should offer Restaurant Idalp or Alpenhaus.
