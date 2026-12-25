SCORE Design 3: AI-first (doc + bind sidecar + per-site overlay, PC harness first) 8.2 - (a) Correctness 9/10. Its renderer claims hold in the code: lineIdx is a local IntArray (PlanetRenderer.kt:204); instance rows are 28 B with the scale in iPos.w (PlanetRenderer.kt:333-334, 1977), so setting scale to 0 hides a row; the per-kind `order` sort is local (PlanetRenderer.kt:322), so an inverse map is needed, as it says; LIFT_CLOSED gives a ride of -1 (PlanetRenderer.kt:259); B3 is at relative line 25, A1 at 29/34, A3 at 1/4 and B10 Förderband Viderböden at 19 (checked against the at_20k header). One gap: check_doc only requires every liftn/runn index to be bound. That misses 3 unnamed zip lines and 74 run/link lines that have no runn entry. (b) Beauty and 90 fps 9/10: baked objects are never regenerated, there is no extra draw when no edits exist, and the overlay adds only 2 to 4 draws. (c) Foundation 7/10: state-scored eval, anchors and qualitative amounts, batches, provenance, and an L2 slot that reuses EditConsensus. But ids are ref-based, nav and ride ignore moved lifts until the bake reads the doc, and there are two validators (Python and Kotlin) kept in step only by golden files. (d) Time to first result 9/10: live props on the phone at step 3, and adb reverse to a PC harness gives an AI edit on the phone without touching the server. (e) Data safety 9/10: a file op log first, later DOCOP rows with an explicit filter in the viewer reload. It is the only design that noticed the 5 s allActive reload (Daos.kt:182).
SCORE Design 1: Incremental (doc + links sidecar + in-place slot patches + pre-baked spare line slots) 7.6 - (a) 8/10. The T0/T1 patch paths are real: lineTint is read every frame (PlanetRenderer.kt:1402), ribbonVerts/ribbonIdx stay as CPU buffers after upload (PlanetRenderer.kt:75-76, 641-647), and ribbon() can write any line at any offset (PlanetRenderer.kt:484). But it treats the per-line index offsets as available when they are a local (PlanetRenderer.kt:204). Its 96-point spare slot is smaller than Ischgl's longest baked line, 159 points (measured). (b) 9/10, the lowest pixel risk. (c) 6.5/10. The document stays renderer-neutral and the strict --check (every baked line maps to exactly one id; all 526 hardware rows have an owner) is the best of the three. But spare slots tie geometry editing to a re-bake budget and to a new LINE_SPARE value that every index consumer must learn. (d) 8.5/10: the first visible result (an ops file recolours and renames A3) comes at step 2 with no renderer change. (e) 9.5/10: no Room change at all, the pack ids are stored as aliases, and orphans are listed rather than dropped.
SCORE Design 2: Doc-first clean architecture (:mapdoc pure-Kotlin module, tail-slab splice, phone rebuilds Ischgl lines from the doc) 6.4 - (a) 6.5/10. It treats piste_area polygons as a lines layer, but the bake skips area pistes entirely ('already white ground', build_planet.py `if poly: continue`, about :1274). It calls Ischgl's 1,754 real-outline meshes 'photo-faced', but only 139 houses have photo facades. The tail slab moves Ischgl lines to new global point indices, and the ribbon seed byte is `first*37` (PlanetRenderer.kt:522), so even unedited Ischgl lines would change their look. Its top risk, a frame mismatch, does not exist: I verified that hand lat/lon run through Planet.place reproduces the baked place directions to 5 decimals. (b) 5/10: it regenerates all Ischgl geometry through Kotlin ports of flowing, simplify3 and guessed_pylons, and that is exactly where visual drift against the owner's bar would come from. (c) 9/10, the best long-term foundation: one validator, ready for KMP, pylons stored as fractions along the lift, anchors that keep both intent and the resolved at_m, server-side acceptance by id for crowd trust, and a read-time legacy adapter. (d) 5/10: a new Gradle module, a JSON-library decision and a CLI come before the harness; first visible at step 4. (e) 7/10: no schema change, but OP rows sync to everyone at once and it never filters them out of the viewer's 5 s reload of every active row.

CORRECTIONS
 - Design 1 (T1 remove) says a line's index range can be zeroed in 'the CPU copy of ribbonIdx (a field, PlanetRenderer.kt:76)'. ribbonIdx is a field, but the per-line offsets into it (lineIdx) are a local IntArray in the init block (PlanetRenderer.kt:204). The same goes for the per-kind instance sort `order` (PlanetRenderer.kt:322). Both must become fields before any patch can find its slice. Design 3 states this correctly.
 - Design 1's spare slots are 96 points. The longest baked line in the Ischgl range has 159 points (measured from at_20k.planet with the scratch judge_lines.py), so some run reshapes cannot fit any slot. The longest lift has 27 points, so lifts fit.
 - Designs 3 and 1, coverage of the site range: Ischgl's 350 lines are 49 lift lines (cls 4/7) plus 286 run/link lines plus 15 rivers. Three lift lines (relative 332-334, kind 9 = LIFT_ZIP, from extra_lifts) have no liftn entry, and 74 run/link lines have no runn entry. Design 3's check ('every liftn and runn index bound', '44 lift objects from 46 lines') would pass while leaving 77 lines without an id. Design 1's rule that every baked line maps to exactly one id is the right one.
 - Design 2 puts 'piste_area polygon outlines' into the lines layer. The bake emits no line for area pistes (build_planet.py, the `if poly: continue` in the line loop near :1274: 'an area piste is already white ground'). Drawing them as ribbons would add new geometry that is not on today's map.
 - Design 2's main risk, a frame mismatch between the doc frame and the bake frame, is ruled out. Mapping the tools/reality/ischgl.json lat/lon of 8 Ischgl places with the Planet.place formula (PlanetData.kt:240-249, using site ll, c and e from the header) reproduces the baked place unit vectors to 5 decimals (scratch judge_frame.py). Site-local metres around `ll` are therefore an exact frame for the document.
 - Design 2's tail slab: the ribbon seed byte is computed from the global first-point index (`first * 37 and 0xff`, PlanetRenderer.kt:522). Moving Ischgl's lines to the end of the arrays changes that seed and so the look of unedited lines. Planet.lineAt is also a lazy val computed once (PlanetData.kt:225-229), and PlanetSite.line0 is a constructor val, so a splice could only happen inside load, never after an edit without rebuilding those structures.
 - 'Lift colour = lineTint' (all three designs) only recolours the moving cabins (PlanetRenderer.kt:1402). The label's colour stripe is computed once in PlanetLabels.setPlanet (PlanetLabels.kt:97-101), and station colours are baked per-row instance tints (tint_<model>, PlanetRenderer.kt:331-334). A full 'make it red' needs a one-site label rebuild and an instance-tint patch through the bind rows.
 - Lifts marked 'removed' in the hand file are never emitted by the bake (build_planet.py: `if cls == 4 and (info.get(k) or {}).get('removed'): continue`). 'restore' of such a lift therefore has no baked line to unhide and needs overlay geometry. Designs 1 and 3 treat restore as always cheap.
 - Design 2 says Ischgl has '1,754 photo-faced' buildings. 1,754 is the number of real-outline town_mesh buildings (Ischgl is a REAL site). Only 139 houses have photo facades (tools/reality/ischgl_houses.json).
 - Design 3's brief says 'lift:b3 ... bubble 8'. tools/reality/ischgl.json b3 has only he, bubble, colour and station, with no seats or kind. The 8 must come from OpenSkiMap occupancy or line_seats, and the generator has to record which source it used.
 - Design 2 (step 7) stores ops as map_edits 'OP' rows but does not filter them from Viewer3DActivity's reload. That reload runs SELECT * WHERE deleted=0 on every 5 s tick (Daos.kt:182-183), so the rows would be re-read and compared each time. A new filtered @Query is safe because a DAO query is not part of the entity schema, but it must be added.
 - Verified in support of the overlay and hide approach: the instance vertex shader scales each model by iPos.w (PlanetRenderer.kt:1977), so writing 0 into a row's 4th float hides a pylon or station. SiteNet is cached per site.id in an LRU of 3 (NavController.kt:376-384), so invalidating one site after an edit is a one-line remove. The renderer is built off the GL thread right after Planet.load (PlanetActivity.kt:140-145), so a doc step fits between them.

##### summary
Verified facts: the Ischgl site is 3e67d6a45d39 with l0=9780, ln=350 and origin ll [46.967565, 10.34288]. Its 350 lines are 49 lift lines, 286 run/link lines and 15 rivers. lineTint is read every frame (PlanetRenderer.kt:1402). Ribbon CPU buffers are kept after upload (PlanetRenderer.kt:75-76, 641-647). Instance scale is iPos.w (PlanetRenderer.kt:1977). The site-local metre frame equals Planet.place exactly (checked to 5 decimals). Those facts make it possible to make Ischgl's semantics data without touching the baked look.

Recommendation:
(1) A per-site JSON document (sitedoc/1) is the source of truth for lifts, runs, places, props and crowds. Ids are readable kind:slug ids; OSM ids are provenance only.
(2) The bake (and, until the bake changes, a PC generator) writes a bind sidecar: doc id to baked line indices, place index and instance rows, guarded by the planet header sha1.
(3) On the phone, a pure fold of base doc, crowd ops (later) and personal ops gives a diff by id. The renderer applies it in tiers:
- live props (tint, ride, labels; 0 bytes uploaded);
- in-place ribbon rewrite for grade (same point count);
- hide by degenerate indices plus instance scale 0;
- a small per-site overlay (ribbon block plus instance block, PlanetForest-style fixed buffers) for moved or added things.
The baked global buffers are never rebuilt and the planet file format does not change.
(4) The AI only maps language to ids, anchors and qualitative amounts, using structured outputs. Code does all geometry, validation and application.
(5) The fastest path to the milestone: doc on the PC, then ops core plus golden fixtures, then the phone doc layer with a paste box, then a phone text box talking to the PC harness over adb reverse on the free test phone. AI text changes Ischgl on the phone at step 5, before any server change. The full 60-case eval then freezes the format.

'About 1 s' means from ops received to the frame that shows them (budget ≤150 ms, expected <100 ms). The LLM round trip takes seconds; it is shown as 'understood' plus a preview with Keep/Undo.

##### document_format
FILES
- app/src/main/assets/sitedoc/3e67d6a45d39.doc.json: base, generated, never hand-edited, sorted keys, deterministic bytes.
- app/src/main/assets/sitedoc/3e67d6a45d39.bind.json: renderer-specific, written by the generator now and by build_planet.py later.
- data-sources/sitedocs/ids/3e67d6a45d39.ids.json: persisted source-key → id map, kept in git, never recomputed (Design 2).
- filesDir/sitedoc/3e67d6a45d39.ops.jsonl: the phone's personal op log, append-only.

FRAME
- Integer metres [e, n] east/north of site.ll:
  - e = (lon - lon0) * 111320 * cos(lat0)
  - n = (lat - lat0) * 111200
- Verified to equal Planet.place (PlanetData.kt:240-249) and the bake's exp_map (5-decimal match on 8 Ischgl places).
- No stored heights: everything is draped on the baked ground (Planet.heightKm, PlanetData.kt:191-201, or the drawn verts).

IDS
- Lifts: lift:<lowercase ref> (lift:b3). Without a ref: lift:<slug(name)>. Hand zip lines: lift:zip-<n>.
- Runs: run:<ref> for the logical run, owning all its segments (run:1 = 27 segments). Unnamed pieces: seg:osm-w<way> once groups_extract keeps ids; until then seg:<sha1 of rounded endpoints>[:8] with unstable:true, reachable only through the finger.
- Places: place:<slug> (hand) or place:osm-n<id> (OSM).
- Props and crowds: prop:<slug>, crowd:<slug>.
- User or AI created: u:<uuid>, minted by the phone from the batch's tmp names.
- Children: <id>/sec.1, <id>/st.top.
- src[] holds provenance (osm:way/22995191, hand:reality/ischgl.json#lifts.b3). aliases maps old ids, the pack's 'osm-'+sha1 editIds and differently written refs to current ids. gone:true is a tombstone that stops regeneration from bringing an object back. r is the rev of the object's last change.

EXAMPLE (Ischgl, trimmed)
- Names, refs, colours, place and prop coordinates are real (header, hand file, computed with the frame formula).
- Lift line coordinates are from the scratch prototype (±5 m), marked illustrative.

{
 "doc": "sitedoc/1", "site": "3e67d6a45d39", "key": "ischgl", "rev": 1,
 "site_aliases": [],
 "title": {"en": "Ischgl – Samnaun (Silvretta Arena)", "he": "אישגל – סמנאון"},
 "frame": {"origin_ll": [46.967565, 10.34288], "unit": "m", "proj": "eqr:111320:111200 (=Planet.place)"},
 "base": {"planet": "at_20k", "src": ["openskimap 2026-12-12", "osm ischgl 2026-07-24", "tools/reality/ischgl.json"]},
 "objects": {
  "lift:b3": {"kind": "lift", "r": 1, "ref": "B3", "name": "Idjochbahn", "he": "אידיוך", "aliases": ["Idjoch"],
    "props": {"lift_kind": "bubble", "seats": 8, "colour": "#69727b", "state": "open", "station": {"model": "stationHood", "colour": "#f2f2f0"}},
    "sections": [{"id": "lift:b3/sec.1", "line": [[-2013, 1513], [-1146, 1198], [-373, 914]], "pylons": "baked"}],
    "src": ["osm:way/22995110", "hand:reality/ischgl.json#lifts.b3"], "prov": {"seats": "openskimap.occupancy"}},
  "lift:a1": {"kind": "lift", "r": 1, "ref": "A1", "name": "Silvrettabahn", "he": "סילברטה-באן",
    "props": {"lift_kind": "big", "seats": 24, "colour": "#17181b", "state": "open"},
    "sections": [{"id": "lift:a1/sec.1", "line": ["…"]}, {"id": "lift:a1/sec.2", "line": ["…", [-1970, 1659]]}]},
  "lift:b10": {"kind": "lift", "r": 1, "ref": "B10", "name": "Förderband Viderböden", "props": {"lift_kind": "carpet", "state": "open"}, "sections": ["…"]},
  "run:1": {"kind": "run", "r": 1, "ref": "1", "props": {"grade": "<from line_cls>", "state": "open"}, "segs": [{"id": "run:1/s01", "line": ["…"]}, "… 27"]},
  "place:st-nikolaus": {"kind": "place", "r": 1, "name": "St. Nikolaus", "he": "כנסיית ניקולאוס הקדוש", "props": {"place_kind": "landmark"}, "at": [-3916, 4896]},
  "place:idalp": {"kind": "place", "r": 1, "name": "Idalp", "props": {"place_kind": "village"}, "at": [-1875, 1672]},
  "place:alpenhaus": {"kind": "place", "r": 1, "name": "Alpenhaus", "props": {"place_kind": "food"}, "at": [-2043, 1613]},
  "place:restaurant-idalp": {"kind": "place", "r": 1, "name": "Restaurant Idalp", "props": {"place_kind": "food"}, "at": [-1910, 1648]},
  "place:snowpark": {"kind": "place", "r": 1, "name": "Snowpark", "props": {"place_kind": "landmark"}, "at": [-793, 2153]},
  "prop:djtower-idalp": {"kind": "prop", "r": 1, "props": {"model": "djTower", "scale_m": 11, "heading": 28}, "at": [-3827, 419]},
  "crowd:idalp-party": {"kind": "crowd", "r": 1, "props": {"n": 130, "w_m": 13, "d_m": 13, "heading": 207, "party": true}, "at": [-3817, 432]}
 },
 "aliases": {"lift:B3": "lift:b3", "osm-<sha1 node/…>": "place:osm-n…"}
}

BIND (renderer-only)
{"bind": "sitedoc-bind/1", "site": "3e67d6a45d39", "planet": "at_20k", "header_sha1": "…", "l0": 9780, "ln": 350,
 "lines": {"lift:b3": [25], "lift:a1": [29, 34], "lift:a3": [1, 4], "lift:b10": [19], "lift:zip-1": [332], "run:1": ["27 rel idx"]},
 "baked_only": {"river": ["15 rel idx"]},
 "places": {"place:st-nikolaus": 0, "place:idalp": 8, "place:alpenhaus": 19, "place:restaurant-idalp": 20},
 "inst": {"lift:b3": [["liftPylon", 10412], ["stationHood", 377]]}, "inst_method": "distance|bake"}
- Line indices are relative to l0, like liftn/runn (build_planet.py:1387).
- On a sha mismatch the doc layer for the site turns off (baked-only plus a log line). It never applies ops by guessed index.

SIZE
The semantic layer is about 100 KB raw / 17-20 KB gzipped. Run segment lines add about 40-50 KB gzipped (reader prototype, doc_est.py).

NOT IN V1
Rivers, streets, plain houses, town meshes, forest, terrain. They stay baked and the format can absorb them later.

##### ops_language
RESPONSE (output_config.format; no forced tool_choice)
{"ops": [Op], "reply_he": str, "ask": null | {"question_he": str, "options": [id]}, "focus": [id]}
When ask is set, ops must be [].

BATCH ENVELOPE (stored, synced, replayed)
{"v": 1, "batch": "<uuid>", "site": "3e67d6a45d39", "base_rev": 1, "device": "<id>", "seq": 17, "t": 1798000000000, "via": "ai:claude-haiku-5-5" | "hand", "req": "<id>", "because": "<user words>", "ops": [...]}
- One batch per user action or AI reply.
- A batch applies all-or-nothing and can be undone or voted on as a unit.
- Order within one device is seq, not the wall clock.

ANCHOR
{"ref": id | "finger" | "me" | "focus_point", "where": "point" | "bottom" | "top" | "along" | "beside" | "between", "t": 0..1, "side": "left" | "right", "to": id, "offset": {"dir": "north|south|east|west|uphill|downhill|screen_left|screen_right|toward:<id>|away:<id>", "amount": "bit" | "some" | "lot" | {"m": n}}}
- The phone resolves the anchor and stores both the intent and "at_m": [e, n], so replay is deterministic (Design 2).
- bit = clamp(0.03 × camera span_m, 5, 40) m; some = 3 × bit; lot = 8 × bit.

CLOSED V1 LIST
1. set: {"op": "set", "id": "lift:b3", "props": {"name": "X", "colour": "red", "seats": 10}}
2. add: {"op": "add", "tmp": "n1", "kind": "place", "props": {"place_kind": "food", "name": "מסעדה"}, "at": {"ref": "lift:b3", "where": "along", "t": 0.43}}
3. move: {"op": "move", "id": "place:alpenhaus", "to": {"ref": "place:restaurant-idalp", "where": "point", "offset": {"dir": "west", "amount": {"m": 40}}}}
4. nudge: {"op": "nudge", "id": "u:3f2a91c0", "dir": "uphill", "amount": "bit"}
5. reshape_lift: {"op": "reshape_lift", "id": "lift:b3", "end": "top", "to": {"ref": "finger", "where": "point"}}. Pylons are regenerated.
6. delete: {"op": "delete", "id": "lift:b10"}. A reversible tombstone; on base objects it hides.
7. restore: {"op": "restore", "id": "lift:b10"}
8. revert: {"op": "revert", "batch": "prev"}
9. note: {"op": "note", "at": {"ref": "lift:a2", "where": "bottom"}, "text": "ticket office"}
Reserved and validated but returned as not_yet on the phone in v1: terrain {"op": "terrain", "mode": "raise|lower|smooth", "at": {"ref": "place:snowpark"}, "radius_m": 200, "delta_m": 6}, and clear_trees.
Human drawing UI only, never from the LLM: reshape of a run segment.

OWNER'S SENTENCE (finger on the B3 line at about 43%)
{"ops": [{"op": "set", "id": "lift:b3", "props": {"name": "X", "colour": "red", "seats": 10}, "because": "נקרא X, אדום ולא צהוב, יותר גדול"},
         {"op": "add", "tmp": "n1", "kind": "place", "props": {"place_kind": "food"}, "at": {"ref": "lift:b3", "where": "along", "t": 0.43}, "because": "יש מסעדה מתחתיו"}],
 "reply_he": "שיניתי את B3 ל-X, אדום, 10 מושבים, והוספתי מסעדה מתחת לקו.", "ask": null, "focus": ["lift:b3", "n1"]}

VALIDATION (code, shared tools/sitedoc/rules.json; Python reference and Kotlin phone copy, both run tools/sitedoc/golden/*.json)
Referential
- id exists after alias resolution, or is a tmp declared earlier in the batch. unstable seg ids only if they were in this turn's finger candidates.
- The kind allows the op: lifts take set/move-end/reshape_lift/delete/restore; places and props take set/move/nudge/delete/restore; runs take set/delete/restore; crowds take set/move/delete. Rivers, streets and buildings are read-only in v1.
Props per kind
- lift: name/he ≤60 chars with no control characters; ref ≤6; lift_kind ∈ chair|bubble|gondola|big|tram|double|drag|carpet|zip (maps to LIFT_* in PlanetRenderer.kt:1748-1758); seats 1-200 (line_seats is a byte); colour is a palette name or #RRGGBB; state ∈ open|closed|removed, where closed maps to lineKind LIFT_CLOSED=10, which the renderer and SiteNet already honour; station.model ∈ stationBox|stationHood|stationShell|liftStation|stationGondola|stationTram|dragStation.
- run: grade ∈ green|blue|red|black|other (cls 0/1/2/3, plus greenRun), state, name, ref.
- place: place_kind ∈ peak|food|village|landmark (PlanetPlace.kind 0-3), name, he, model ∈ the models.bin names, heading 0-360.
- prop: model ∈ models.bin, scale_m 1-60, heading.
Spatial
- Every resolved point is inside site r (10.12 km) + 1 km (EDGE_KM, PlanetData.kt:274).
- Warn when more than 1.5 km outside real ground (CORE/RIM).
- move ≤300 m for points and ≤150 m for lift ends; otherwise ask to confirm.
- offset ≤500 m.
- A lift length changes by ≤30%; lift ends are ≥80 m apart.
- terrain: |delta| ≤50, radius 150-800 (ground edges are about 115 m).
Batch
- ≤10 ops, ≤1 revert, no set after a delete of the same id.
Errors
- Coded: UNKNOWN_ID, KIND_OP, PROP, RANGE, OUTSIDE_SITE, TOO_FAR, AMBIGUOUS, NOT_YET.
- An error goes back to the model once; a second failure becomes an ask.
- The phone always re-validates.
Author rule
- Ops on base or others' objects are personal (L3) until the server accepts them (L2).

##### layers_and_composition
STAYS BAKED (unchanged .planet and .relief)
- Ground verts 29.6 MB, hgrid, relief 21 MB, snow and water bytes, the wood raster 8.1 MB.
- Plain houses 10.6 MB, town meshes, planet roads, site streets, rivers, traffic.
- The planet layout (site c/e; it depends on piste extent, build_planet.py:500-598).
- Baked Ischgl lines, places and hardware stay as the render cache of doc rev N.

LAYERS
- L0: baked planet plus bind.
- L1: base doc rev N. It is generated from the same inputs as L0, so L1 through the bind reproduces L0; step 1's check enforces this.
- L2: crowd ops that the server accepted by object id under trust and votes, listed in the next rev; pending ones are drawn ghosted and never folded (Design 2). Empty in the prototype.
- L3: personal ops from the file log, applied last. A new batch is a preview until Keep, or auto-kept after about 8 s; Undo appends a revert.

COMPOSITION
- effective = fold(L1, L2 accepted by server seq, L3 by device seq); a pure function.
- diff(prev, new) by per-object content hash gives changed ids classified PROPS_LIVE / PROPS_REBUILD / HIDE / GEOM / NEW / TERRAIN. The renderer consumes only this diff.

VERSIONS
- doc rev: integer, per site, bumped by the generator or later the server. Each object carries r.
- Batch base_rev. When base_rev < rev, the batch is rebased by id. Ops whose target is gone or missing become orphans, listed in the UI, never silently dropped.
- Bind header_sha1 ties L0 to a planet bake.
- schema v1: readers skip unknown kinds and fields, the same rule as EditConsensusTest SOMETHING_NEW.
- Site ids are sha1 of OpenSkiMap area ids with no persisted aliases (build_resort_groups.py:218-219, 86, 116). Write the alias table on every grouping run and fail loudly on 'unknown site id'.

READERS
- Now: planet renderer, PlanetLabels, SiteNet (hiddenLines, nameOverrides, closed through lineKind), the harness.
- Next: server, PlanetRide.
- Later: build_planet.py reads the doc instead of tools/reality/ischgl.json; the web viewer and iOS read the same JSON plus rules.json.
- The Kotlin core (model, fold, validator, anchors) lives in app/.../planet/doc with no android.* imports, so it can be lifted into a KMP :mapdoc module when iOS or web start.

##### runtime_rebuild
PER CHANGE CLASS (code paths verified; costs inferred until measured with the renderer's own mark() and stat counters, PlanetRenderer.kt:955-968)

PROPS_LIVE
- Colour: write planet.lineTint[l] for each bound line, read every frame for cabins (PlanetRenderer.kt:1402). Patch the station rows' tint int in instBuf (one glBufferSubData of 4 B per row).
- Name/he: a one-site rebuild of the PlanetLabels details. Split setPlanet (PlanetLabels.kt:64-118) per site and add an id to Detail (PlanetLabels.kt:56); about 337 labels, <5 ms off the GL thread.
- SiteNet: drop that site from the LRU (NavController.kt:376-384) so it rebuilds lazily.

PROPS_REBUILD
- kind/seats/closed: pull ride() out of the init loop (PlanetRenderer.kt:243-266) into a method and recompute lineRide[l]; closed gives -1.
- grade: re-run ribbon() for the object's lines into a scratch buffer at the same vtx0 = lineStart[l]*2 and glBufferSubData at that offset. Mirror the write into ribbonVerts so a GL context loss re-uploads the edited state. Run 1 is about 32-51 KB.

HIDE
- Keep lineIdx (local today, PlanetRenderer.kt:204) and the per-kind `order` inverse (PlanetRenderer.kt:322) as fields.
- Zero the index slice [lineIdx[l], lineIdx[l+1]), which is (m-1)×24 B. Degenerate triangles produce no fragments, and the merged per-site draw ranges (PlanetRenderer.kt:812-826) stay valid.
- Set iPos.w = 0 for the bound instance rows (4 B each).
- Also set lineRide = -1, add the lines to hiddenLines for SiteNet, and drop the label.

GEOM / NEW
- One per-site overlay with fixed capacity, like PlanetForest's slots (PlanetForest.kt:74-128, 208-210):
  - ribbon block of 16k points (about 1 MB VBO plus IBO), drawn right after the site lines with progRibbon;
  - instance block of 2,048 rows × 28 B = 57 KB, built by the same model/patch sort.
- It is rebuilt whole on a worker thread and swapped on the GL thread.
- Lift geometry in Kotlin: densify at 45 m; drape with Planet.heightKm; cable height CABLE_M × 0.36 for true scale (build_planet.py:1287); a port of guessed_pylons; the station table (build_planet.py:1246-1248).
- The baked original is hidden as above. Cabins on overlay lines come as a sub-step.

COST AGAINST THE A16 BUDGET (11.1 ms/frame; GPU already 9-11 ms)
- No edits: one branch, zero extra draws, zero GPU change.
- With edits: +2 ribbon draws plus 1 instanced draw per model present (≤12). Triangle count changes by a few thousand at the same uRibMin widths and instance LOD.
- Hidden triangles are degenerate. No new pixel-sized geometry and no extra passes.
- Rule: overlay lines use the bake's densify (45 m) and simplify tolerances, so they are never denser than baked lines.
- Uploads: 0 B for colour/name; ≤60 KB for grade or hide; ≤1 MB for an overlay swap once per edit. If an overlay swap ever drops a frame, split it into 256 KB per frame.
- Ops→frame: parse plus validate <5 ms; fold plus diff <5 ms; label/ride rebuild <10 ms; overlay build ≤30 ms worst case; total target ≤150 ms (about 6× headroom under 1 s).
- Acceptance: with 20 live edits on Ischgl, the frame counters change by <0.2 ms.

NOT CHEAP, DEFERRED
- Terrain: patch ground vertices plus normals plus hgrid for 150-200 vertices, then re-drape.
- Tree clearing: a PlanetWood mask plus re-plant through the forest slots.
- Town-mesh edits: a town_mesh.py port; until then a plain-house fallback.

##### migration_of_existing
PLANET FILES
- at_20k.planet/.relief are untouched and stay byte-identical; planets are APK assets, so app and planet always ship together.
- New assets: sitedoc/<site>.doc.json and .bind.json.
- Until the bake writes the bind:
  - line binding comes from matching the baked Ischgl range to the raw OpenSkiMap features (endpoint rules of site_reality.py:263-284, 341-359) plus liftn/runn;
  - hardware rows are assigned to the nearest lift polyline, with a strict check: every row in the site circle has exactly one owner or is listed as non-lift, and A1/B3 rows at Idalp are flagged for review.
- Later, build_planet.py emits the exact bind from its own loop (liftn/runn at :1300-1302, 1339-1340, 1385-1387; hardware at :1263-1343) and groups_extract.py keeps source ids, name, ref and stations (:116-129).

VIEWER CSV PACK (assets/packs/ischgl_map.csv: 269 M rows, pseudo-author osm-ischgl-0001)
- Unchanged and still imported by Viewer3DActivity (ContentPacks.kt:8-41).
- POI editIds ('osm-'+sha1(type/id)[:20], build_ischgl_edits.py:141) become aliases of place:osm-n<id>.
- Positional lift ids (build_ischgl_edits.py:112) are matched to lift:<ref> by name/ref when the viewer adopts the doc.
- Retiring the pack later uses a tombstone pack (the +60 s pattern), never deletion.

map_edits ROWS ON FIELD PHONES (including RF8Y80NPLZW with live recordings)
- Room stays at version 1, never migrated, and no row is rewritten (CLAUDE.md; Entities.kt:106-133).
- Prototype: ops live only in filesDir/sitedoc/*.ops.jsonl and are not synced.
- Sync step: each batch becomes one row with kind "DOCOP":
  - editId = batch uuid;
  - lat/lon = first resolved point (keeps the 150 km scoping);
  - geometry = batch JSON (precedent: BUILDING JSON in geometry, EditData.kt:29);
  - note = '~t=<siteId>~r=<model/req>'.
- Unknown kinds are ignored by merge on old and new builds (EditConsensusTest.kt:105-121), and the M line plus server LWW carry the row unchanged (CsvFormat.kt:9-26; server.js:321-337).
- Add a DAO query that excludes DOCOP for the viewer's 5 s reload (Daos.kt:182-183; EditController.kt:2479-2504). A new @Query does not change the entity schema.
- Legacy LIFT/POI/PISTE/BUILDING/VOTE rows are projected at read time into ghosted L2 suggestions by a pure LegacyEdits adapter, never written back.
- First count the real rows on the phones and the server (unknown today).

NAV / RIDE / LABEL INDEX DEPENDENCIES
- Nothing changes keys in v1. Live patches act on the same global line indices, so PlanetRenderer arrays, PlanetLabels (s.line0+q.line), PlanetRide (MeRide.line), SiteNet (NetLine.id) and Planet.place keep working.
- The doc layer exports hiddenLines, nameOverrides and closed (through lineKind) to SiteNet when it rebuilds (SiteNet.kt:107-147).
- Overlay (moved or new) lifts are not routable or ride-detectable until the bake reads the doc. That is accepted for v1 and fixed in the consumers-to-ids step (NetLine.objId, Detail.id with hit-testing, MeRide by (site, id)).

HAND FILES
- tools/reality/ischgl.json and ischgl_houses.json seed rev 1.
- After the flip step the doc is Ischgl's hand truth; the generator is the only writer until then.

##### ai_prototype
PC FIRST (no phone risk, nothing on the server)
- Needs `pip install anthropic`, then `ant auth login` (or set ANTHROPIC_API_KEY). Owner: if Claude Code warns that its own /login is expiring, run /login first.

FILES
- tools/sitedoc/ops_schema.json: response schema; enums, anyOf, $ref only, no ranges.
- tools/sitedoc/rules.json: whitelists and ranges.
- tools/sitedoc/ops.py: aliases, anchors, validator, fold, diff.
- tools/sitedoc/golden/: about 30 batches with expected diffs, shared with the Kotlin JVM test.
- tools/sitedoc/preview.py: top-down before/after PNG.
- tools/ai/brief.py: one line per named object, built by code. Example: lift:b3 | B3 Idjochbahn | אידיוך | bubble 8 | #69727b | open | len 1750 m ESE | bottom at place:idalp. About 200 objects, 6-8k tokens.
- tools/ai/context.py: per-turn fixture context with the phone's ranking: selected > riding > finger within 26 dp, or within 80 m of a line > on screen > GPS (NavController.kt:307-340).
- tools/ai/edit_harness.py: `run` and `serve`.
- data-sources/ai/ischgl_eval_v1.jsonl.

REQUEST
- Frozen system prompt, then the brief with cache_control (a stable prefix per doc rev), then the volatile tail:
  - camera heading_deg and span_m;
  - finger candidates with d_m and where;
  - selected, riding;
  - visible ids (≤60);
  - the last 3 turns with focus and created ids;
  - the request text.
- Positions go out only as site-relative metres and ids, never raw GPS.

API SETTINGS (checked against the claude-api skill)
- Structured outputs via output_config.format. Never forced tool_choice: it returns 400 on claude-opus-5-5 and claude-sonnet-5-5. No prefill.
- Adaptive thinking with an explicit effort sweep. Opus 5.5's thinking cannot be disabled and its effort defaults to medium.
- Check stop_reason == "refusal" before parsing.
- Opus and Sonnet 5.5 calls carry betas ["server-side-fallback-2026-07-01"] with fallbacks: "default". Haiku 5.5 has no server-side fallback.
- Models: claude-haiku-5-5 is the production candidate, because choosing ids from pre-ranked candidates is a selection task; claude-sonnet-5-5; claude-opus-5-5 as the quality reference.

EVAL v1 (about 60 cases, Hebrew first plus English, German and typos)
- set: 10
- add relative to a lift, run or place: 8
- move/nudge with metres: 6
- delete/restore: 4
- multi-turn follow-ups ('קצת יותר למעלה', 'יותר שמאלה', 'לא, השני', undo): 10
- the owner's compound sentence and variants: 4
- must-ask: 8. Examples: 'the lift here' at Idalp, where the B3 bottom and the A1 top are about 150 m apart; Idalp vs Restaurant Idalp vs run Idalpe; the two A3 sections; 'the lower part of run 1'.
- aliases and collisions: 4
- must-reject (outside the site, absurd values, a river or street edit): 4
- terrain (harness only): 2

SCORING (deterministic, on the document diff with tolerances, not on exact ops)
- Bars: ≥85% first try, ≥95% within one validator retry, ≥80% ask recall, ≤10% asks on clear cases, 0 invalid-applied.
- Also reported: p50/p95 latency, cache_read_input_tokens, $ per 100 requests.
- When a bar fails, change the format first (brief lines vs JSON, ref vs osm ids, pre-ranking on or off, qualitative vs metres), then re-score.

THIN PHONE PATH
- A dev text box on the planet screen sends {site, base_rev, context, say}.
- Transport A (prototype, free phone only): edit_harness.py serve on the PC plus `adb -s RF8Y91HJA4H reverse tcp:8787 tcp:8787`; cleartext to localhost is already allowed (CONTRACTS.md:271).
- Transport B (later): POST /ai/edit on server/server.js with the key as a fly secret and @anthropic-ai/sdk. Raise HttpBackend's 15 s read timeout (HttpBackend.kt:156) for that route only.
- The phone re-validates, applies as a preview, shows reply_he or ask chips with Keep/Undo, pulses the touched objects, and logs the LLM time and the ops→frame time separately.

##### STEPS

1. 1. Ischgl document, ids map and bind, with a strict re-runnable check (PC)
   tools/sitedoc/make_doc.py reads:
- the at_20k header (l0=9780, ln=350, liftn, runn, places, ll, c, e);
- line_pts/line_cls/line_kind/line_seats/line_tint for the range;
- tools/reality/ischgl.json;
- the raw OpenSkiMap lifts and runs for Ischgl (scratch extract ischgl_osm_skimap.json).
It inverse-maps the baked lines to site metres (log_map, as SiteNet.Known.local), groups multi-section lifts (A1 29/34, A3 1/4) and multi-segment runs, mints ids into the ids map, stores the pack aliases, and writes the doc and the bind (lines plus places plus header_sha1).
tools/sitedoc/check_doc.py:
- every one of the 350 lines is bound exactly once or listed baked_only: 49 lift lines (including 3 zip lines at rel 332-334), 286 run/link lines (212 runn plus 74 seg ids), 15 rivers baked_only;
- 79 places, 11 props, 3 crowds;
- re-projected ends within 5 m of line_pts;
- ids unique and matching ^(lift|run|seg|place|prop|crowd|u):[a-z0-9-]+$;
- lists hand refs that did not match;
- prints raw and gzip sizes.
   files: tools/sitedoc/make_doc.py, tools/sitedoc/check_doc.py, app/src/main/assets/sitedoc/3e67d6a45d39.doc.json, app/src/main/assets/sitedoc/3e67d6a45d39.bind.json, data-sources/sitedocs/ids/3e67d6a45d39.ids.json
   done: `python tools/sitedoc/check_doc.py 3e67d6a45d39` exits 0 with those counts. Running make_doc.py twice gives byte-identical files.
   owner: Claude acts. The owner only approves committing the new assets when asked.

2. 2. Ops core in Python: schema, rules, anchors, validator, fold, diff, golden batches, preview PNG
   tools/sitedoc/ops_schema.json, rules.json and ops.py. Anchors store intent plus at_m. About 30 golden batches with expected diffs, covering tmp ids, aliases, ranges, out-of-site, revert and orphans. preview.py draws lifts, runs and places with the changed ids highlighted.
   files: tools/sitedoc/ops_schema.json, tools/sitedoc/rules.json, tools/sitedoc/ops.py, tools/sitedoc/golden/, tools/sitedoc/test_ops.py, tools/sitedoc/preview.py
   done: `python tools/sitedoc/test_ops.py` passes all golden cases, and preview.py writes a PNG with B3 red, renamed X, and a food place at t=0.43 along B3.
   owner: Claude

3. 3. Harness v0: brief, context, a 10-case smoke set and serve mode (PC)
   tools/ai/brief.py, context.py and edit_harness.py (run and serve on :8787) against the doc and ops.py. Haiku, Sonnet and Opus 5.5 with structured outputs and a cached brief. Cases: rename/recolour, the compound sentence, add under a lift, delete, one must-ask, one must-reject.
   files: tools/ai/brief.py, tools/ai/context.py, tools/ai/edit_harness.py, data-sources/ai/ischgl_smoke.jsonl
   done: `python tools/ai/edit_harness.py run --set smoke` prints per-model pass/fail, latency and tokens, and every applied batch passes ops.py validation. `serve` answers a curl with a valid batch.
   owner: The owner runs `ant auth login` (or sets ANTHROPIC_API_KEY) on the PC and approves a small spend. If Claude Code warns that its own /login is expiring, run /login first.

4. 4. Phone doc layer: live props from the doc, paste box, op log (first visible result)
   planet/doc/SiteDoc.kt parses the doc and bind and checks the sha; on a mismatch it falls back to baked. DocOps.kt is the Kotlin fold, diff and validator with no android imports, plus a JVM test on the same golden files. DocLayer.kt applies PROPS_LIVE/PROPS_REBUILD.
PlanetRenderer:
- keep lineIdx and the `order` inverse as fields;
- ride() becomes a method;
- patchLineCls rewrites the ribbon in place and mirrors into ribbonVerts;
- station tint patch.
PlanetLabels: Detail gets an id, plus a per-site rebuild.
SiteNet LRU invalidation per site.
A dev-only paste box on PlanetActivity (long-press on the build id) writes filesDir/sitedoc/…ops.jsonl, which is replayed when the planet opens. The hook goes between Planet.load and PlanetRenderer (PlanetActivity.kt:140-145).
   files: app/src/main/java/app/skiin/planet/doc/SiteDoc.kt, app/src/main/java/app/skiin/planet/doc/DocOps.kt, app/src/main/java/app/skiin/planet/doc/DocLayer.kt, app/src/main/java/app/skiin/planet/PlanetRenderer.kt, app/src/main/java/app/skiin/planet/PlanetLabels.kt, app/src/main/java/app/skiin/planet/PlanetActivity.kt, app/src/main/java/app/skiin/nav/NavController.kt, app/src/test/java/app/skiin/planet/doc/DocOpsGoldenTest.kt
   done: On RF8Y91HJA4H:
- pasting set lift:b3 {colour red, name X, seats 10} gives red chair10 cabins and an 'X' label within a frame or two (logged ops→frame ≤150 ms);
- set run:1 grade black recolours all 27 segments;
- set lift:a1 state closed stops its cabins and nav no longer uses it;
- all of it survives a restart;
- with an empty log, a screenshot at the same camera matches the current build and frame time is within 0.2 ms;
- `gradlew testDebugUnitTest` passes, including DocOpsGoldenTest and the existing EditConsensusTest.
   owner: The owner OKs a dev build installed by Claude on RF8Y91HJA4H only, with `adb -s RF8Y91HJA4H install -r`, and looks at it.

5. 5. MILESTONE: an AI text edit changes Ischgl on the phone
   AiEditClient.kt plus EditContext.kt build the context:
- finger from PlanetCamera.pick (PlanetCamera.kt:396-447), then Known.local made public (SiteNet.kt:251-260);
- camera heading from PlanetView.up against site north/east;
- candidates from NavController.choose (NavController.kt:307-340) generalised to a ranked list;
- visible ids from the labels' placed set.
It POSTs to http://localhost:8787 (transport A: harness serve plus adb reverse). It re-validates, applies as a preview, and shows reply_he or ask with Keep/Undo.
   files: app/src/main/java/app/skiin/planet/doc/AiEditClient.kt, app/src/main/java/app/skiin/planet/doc/EditContext.kt, app/src/main/java/app/skiin/nav/NavController.kt, app/src/main/java/app/skiin/nav/SiteNet.kt
   done: Typing 'הרכבל הזה נקרא X, הוא אדום ולא צהוב, יותר גדול' with a finger on the B3 line renames and recolours B3 on the phone. The log shows the LLM time and an ops→frame time ≤150 ms (and in any case under 1 s). Undo restores it.
   owner: The owner OKs transport A (the PC harness serve plus `adb -s RF8Y91HJA4H reverse tcp:8787 tcp:8787`) and installing on RF8Y91HJA4H.

6. 6. Full Ischgl eval v1 (about 60 cases) and freezing the format
   Expand to the full mix (multi-turn, must-ask, aliases). Run the format experiments and the model × effort sweep, then freeze ops_schema.json, rules.json and brief.py as v1. The report goes in data-sources/ai/runs/<date>/report.md with PNGs of the failures.
   files: data-sources/ai/ischgl_eval_v1.jsonl, tools/ai/edit_harness.py, tools/sitedoc/ops_schema.json
   done: At least one model meets ≥85% first try, ≥95% within one retry, ≥80% ask recall and 0 invalid-applied, and a re-run reproduces the table within the model's own variance.
   owner: The owner approves the eval budget (expected well under $5 per full sweep, to be measured) and confirms the thresholds.

7. 7. Delete/restore of lifts and runs with their hardware
   Bind instance rows: nearest-lift assignment with the strict uniqueness check and the Idalp junction flagged; replaced later by exact rows from the bake. Renderer: hideLine zeroes the index slice; instance rows get scale 0; lineRide is set to -1. DocLayer exports hiddenLines to SiteNet.
   files: tools/sitedoc/make_doc.py, app/src/main/assets/sitedoc/3e67d6a45d39.bind.json, app/src/main/java/app/skiin/planet/PlanetRenderer.kt, app/src/main/java/app/skiin/nav/SiteNet.kt
   done: 'תמחק את המסוע בוידרבודן' (lift:b10) removes its ribbon, stations and label, and undo restores them. The router never uses it while it is hidden. check_doc confirms every hardware row in the site circle has exactly one owner or is listed non-lift.
   owner: Claude

8. 8. Add and move places and props: overlay instance block plus labels
   DocOverlay.kt adds a per-site 2,048-row instance block drawn by the existing per-model/patch path; place labels with ids; the Kotlin anchor resolver on the golden files; a default model per place_kind. Follow-up session state (focus, tmp→u: mapping, nudge in camera frame, revert) comes in the same step.
   files: app/src/main/java/app/skiin/planet/doc/DocOverlay.kt, app/src/main/java/app/skiin/planet/doc/EditSession.kt, app/src/main/java/app/skiin/planet/PlanetRenderer.kt, app/src/main/java/app/skiin/planet/PlanetLabels.kt
   done: 'יש מסעדה מתחת ל-B3' puts a hut and label halfway along B3. 'קצת יותר למעלה' moves it 5-40 m uphill. 'תזיז את אלפנהאוס 40 מטר מערבה' moves its label. Each shows ≤150 ms after the reply. Frame time with 20 edits is within 0.2 ms.
   owner: Claude, then the owner looks on the phone.

9. 9. Lift geometry: reshape, move, add and restore removed lifts (overlay ribbon block)
   LiftGeom.kt holds densify at 45 m, draping on the ground, the true-scale cable factor, a guessed_pylons port and the station table. Regenerated lifts store pylons as fractions along the lift. A golden test compares regenerated Ischgl lifts with the baked ones (ends ≤5 m, pylon count ±10%, same station model). Cabins on overlay lines come as a sub-step.
   files: app/src/main/java/app/skiin/planet/doc/LiftGeom.kt, app/src/main/java/app/skiin/planet/doc/DocOverlay.kt, app/src/test/java/app/skiin/planet/doc/LiftGeomGoldenTest.kt, tools/sitedoc/dump_golden.py
   done: 'תזיז את התחנה העליונה של B3 לכאן' redraws the cable, pylons and station ≤150 ms after the reply. A side-by-side screenshot of an unedited regenerated lift against the baked one is accepted by the owner.
   owner: The owner judges the visual parity screenshot.

10. 10. Server route POST /ai/edit (transport B)
   Uses the frozen prompt, schema and rules files. The Anthropic key is a fly secret and never goes into the APK. Per-device rate limit. Server-side validation. The phone switches from localhost to the server for non-dev builds; HttpBackend's read timeout is raised for this route only.
   files: server/server.js, server/package.json, app/src/main/java/app/skiin/sync/HttpBackend.kt, app/src/main/java/app/skiin/planet/doc/AiEditClient.kt
   done: The milestone sentence works on the phone over mobile data with no PC. A request without a valid device token is rejected, and the rate limit returns 429.
   owner: The owner adds the fly secret, accepts the first server dependency (@anthropic-ai/sdk), and decides on per-device tokens before any external tester.

11. 11. Persist and sync as DOCOP rows; viewer filter
   Batches become map_edits rows of kind DOCOP (geometry = batch JSON), with no schema change. A new DAO query excludes DOCOP from the viewer's reload. L3 is loaded from rows plus the file log. Pulled DOCOP rows from others show as ghosted L2 suggestions.
   files: app/src/main/java/app/skiin/data/Daos.kt, app/src/main/java/app/skiin/viewer/EditController.kt, app/src/main/java/app/skiin/planet/doc/DocSync.kt
   done: An edit on RF8Y91HJA4H appears as a suggestion on a second test phone after sync. EditConsensusTest and IschglPackTest still pass. The viewer reload ignores DOCOP rows. Room's schema identity hash is unchanged.
   owner: The owner decides whether edits are shared before any trust layer exists, and which second phone to use. RF8Y80NPLZW is not used for testing; it only receives normal releases.

12. 12. Fold-back: the bake reads the doc; exact bind from the bake
   groups_extract.py keeps source ids, name, ref and stations. build_planet.py takes Ischgl's lift looks, names, places and props from the doc plus committed ops instead of tools/reality/ischgl.json, and writes the exact bind (lines plus hardware rows), so baked side effects follow: wood cleared on pistes, station-suppressed houses. make_doc --fold writes rev+1 while keeping ids and aliases.
   files: tools/groups_extract.py, tools/build_planet.py, tools/site_reality.py, tools/sitedoc/make_doc.py
   done: After re-baking at_20k, check_doc passes in both directions, the phone shows the edited B3 with an empty overlay, and old ops either rebase or appear in the orphans list.
   owner: The owner approves a full at_20k re-bake (about 920 s per the bake log).

13. 13. Consumers move to ids; legacy adapter; second site
   NetLine.objId, PlanetLabels.Detail.id with hit-testing, MeRide stored by (site, id), and overlay lifts made routable and ride-detectable. LegacyEdits read-time adapter. Site alias table written by build_resort_groups.py, failing loudly. make_doc for Gudauri (fd890b34b239).
   files: app/src/main/java/app/skiin/nav/SkiNet.kt, app/src/main/java/app/skiin/nav/SiteNet.kt, app/src/main/java/app/skiin/planet/PlanetLabels.kt, app/src/main/java/app/skiin/planet/PlanetRide.kt, tools/build_resort_groups.py
   done: A grep finds no cross-edit use of line indices outside the renderer, a moved lift is routable, and Gudauri loads its doc on the phone.
   owner: Claude

14. 14. Terrain and clear_trees ops on the planet
   Patch the ground vertex heights, normals and hgrid for the touched rows (radius 150-800 m) with glBufferSubData, then re-drape lines and instances in the radius. A per-site clear/plant mask over PlanetWood re-plants through the forest slots.
   files: app/src/main/java/app/skiin/planet/doc/TerrainPatch.kt, app/src/main/java/app/skiin/planet/PlanetRenderer.kt, app/src/main/java/app/skiin/planet/PlanetData.kt, app/src/main/java/app/skiin/planet/PlanetForest.kt
   done: 'תגביה את הסנופארק ב-6 מטר' visibly raises the ground, nearby ribbons stay on the ground, and frame time is unchanged.
   owner: Claude

##### RISKS
 ! 'About 1 s' read as end-to-end. The LLM round trip alone takes seconds; only ops→frame is ≤150 ms. Mitigation: acknowledge at once, show a preview or ask, and log both numbers.
 ! Wrong object resolved, for example 'the lift here' at Idalp where the B3 bottom and A1 top are about 150 m apart. Mitigation: candidates ranked by the phone, an ask policy, must-ask eval cases, a pulse highlight, one-tap undo.
 ! Bind drift. Any re-bake shifts line indices (Ischgl l0=9780). The sha guard turns the layer off safely, but edits disappear from view until a fresh bind ships, and that stays true until step 12.
 ! Hardware ownership before step 12 is assigned by distance. Mitigation: a strict uniqueness check and a review list at the Idalp junction.
 ! Visual drift of regenerated lifts (step 9): Kotlin draping and pylon guessing against the Python bake. Mitigation: a golden test plus an owner screenshot gate; unedited objects are never regenerated.
 ! Baked side effects do not follow runtime edits: trees on a new piste, a clearing left by a deleted one, houses still suppressed near removed stations. Fixed by fold-back (step 12) or the forest mask (step 14).
 ! Nav and ride stay index-based for overlay lifts until step 13. A moved lift cannot be routed or detected as ridden.
 ! Ids: refs can be renumbered, some lifts have no ref (P3, carpets, 3 zip lines), groups_extract drops OSM ids today, and site ids have no persisted alias table. Mitigation: the ids map in git, aliases, and the step-13 site alias table.
 ! Two validators (Python and Kotlin) can drift. Mitigation: shared rules.json plus golden fixtures run in both, and a later move to a KMP :mapdoc module.
 ! Cost and abuse: the shared API key in the APK guards an endpoint billed to Anthropic (server.js:543-549). Per-device tokens and rate limits are needed before any external tester; transport A keeps the key on the PC.
 ! The overlay ribbon block (16k points) and instance block (2,048 rows) are finite. Heavy editing between bakes needs fold-back, and the validator returns needs_rebake when the overlay is full.
 ! Two sources of truth (the hand file and the doc) until step 12. The generator must be the only writer.

##### DECISIONS
 ? What '~1 s' means. Recommendation: from the AI reply arriving to the map changing (target ≤150 ms). The UI shows 'understood' plus a preview at once, because the AI call itself takes seconds.
 ? First screen for AI editing. Recommendation: the planet screen, where the beauty is, rather than Viewer3DActivity.
 ? Apply-then-undo or confirm-first. Recommendation: apply immediately as a preview, auto-keep after about 8 s, one-tap Undo, one undo per AI request.
 ? Id policy. Recommendation: readable site-scoped ids (lift:b3, run:1, place:alpenhaus, u:<uuid>) with OSM ids only as provenance, plus a persisted ids map and aliases in git.
 ? Edit granularity in v1. Recommendation: one object per logical lift or run (A1 = 2 sections, run 1 = 27 segments); 'the lower part of run 1' deferred.
 ? v1 op scope. Recommendation: set/add/move/nudge/reshape_lift/delete/restore/revert/note. Terrain and clear_trees validated in the harness only until step 14.
 ? Prototype transport. Recommendation: the PC harness plus adb reverse on RF8Y91HJA4H only (no server change, key stays on the PC), then /ai/edit on fly at step 10.
 ? Model and budget. Recommendation: let the eval decide, with Haiku 5.5 as the production candidate and Opus 5.5 as the quality reference. Approve under $5 per full sweep and the thresholds ≥85% first try, ≥95% after one retry, ≥80% ask recall.
 ? Server. Recommendation: accept @anthropic-ai/sdk as the server's first dependency and the key as a fly secret, and require per-device tokens and rate limits before anyone outside the owner uses it.
 ? Privacy. Recommendation: send the cloud model only site-relative metres and object ids, never raw GPS lat/lon.
 ? Sharing. Recommendation: AI and user edits stay personal (L3) and show to others only as ghosted suggestions until server-side trust and votes accept them by id.
 ? Edits stay inside the site circle + 1 km on the existing baked ground; anything needing new terrain waits for an offline re-bake. Recommendation: yes.
 ? When the bake switches to the doc as Ischgl's hand truth, which retires editing tools/reality/ischgl.json by hand. Recommendation: at step 12, after the phone path is proven, with one approved at_20k re-bake.
 ? Shared core packaging. Recommendation: keep the Kotlin core Android-free inside the app for now, and extract a KMP :mapdoc module (kotlinx-serialization) when web or iOS work starts.
