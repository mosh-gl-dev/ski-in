# tools/ai: the PC AI edit harness (step 3 of docs/MAPDOC-PLAN.md)

A sentence (Hebrew first) plus the phone's context goes to Claude. The answer is a batch of ops in the closed ops
language of `tools/sitedoc/`. The batch is validated and applied by `tools/sitedoc/ops.py`, and it is scored on the
resulting document. Nothing here changes the baked planet or the doc files.

## Files

| Path | What |
|---|---|
| `tools/ai/brief.py` | The site brief: one line per named object, built by code from the doc (`lift:b3 \| B3 Idjochbahn \| אידיוך \| bubble 8 \| #69727b \| open \| len 1746 m ESE \| bottom [-2012,1513] near place:alpenhaus \| top [-371,914]`). Ischgl: 226 lines, about 6.2k tokens. It is the cached prefix of every request. |
| `tools/ai/context.py` | The per-turn tail, built from a fixture: camera `heading_deg` / `span_m`, finger candidates with `d_m` and where (`along t=0.43`, `bottom`, `on h=0.24`, `beside`), selected, riding, visible ids (60 at most), focus point and the last 3 turns. Positions are site metres and ids only. `*_ll` GPS fields in a fixture are converted to metres and dropped. |
| `tools/ai/edit_harness.py` | `run` (a case set, per model) and `serve` (HTTP on :8787 for the phone). |
| `data-sources/ai/ischgl_smoke.jsonl` | 12 smoke cases (10 Hebrew, 2 English): rename and recolour B3, the owner's compound sentence with the finger on B3, a food place under A1, the follow-up 'קצת יותר למעלה', delete B10, closing A1, moving Alpenhaus 40 m west, a food place at the top of B3, one must-ask (the lift "here" at Idalp: B3 bottom, A1 top and A3 top are all close) and one must-reject (deleting a river). |
| `data-sources/ai/dry_responses.jsonl` | Hand-written model outputs per case for `--dry`. They include two bad first tries: a Hebrew colour word and a river delete. These test the validator retry. |
| `data-sources/ai/runs/` | The JSON report of every run. |

## Run

From the repo root, with the project's Python:

    data-sources/pyenv/Scripts/python.exe -I -X utf8 tools/ai/brief.py 3e67d6a45d39 > brief.txt
    data-sources/pyenv/Scripts/python.exe -I -X utf8 tools/ai/context.py 3e67d6a45d39 "{\"finger\": [-1308, 1259], \"span_m\": 600}"
    data-sources/pyenv/Scripts/python.exe -I -X utf8 tools/ai/edit_harness.py run --set smoke --dry [-v]
    data-sources/pyenv/Scripts/python.exe -I -X utf8 tools/ai/edit_harness.py run --set smoke [--models haiku,sonnet,opus] [--effort low]
    data-sources/pyenv/Scripts/python.exe -I -X utf8 tools/ai/edit_harness.py serve [--port 8787] [--model haiku] [--dry]

`run` prints one line per case: PASS/FAIL, the outcome (applied / ask / noop / refused), the number of tries,
latency and tokens (input, output, `cache_read_input_tokens`). Then a summary per model: pass count, first-try count,
p50/p95 latency, total tokens and the estimated cost. The exit code is 0 only when every case passes.
`--dry` takes the answers from `dry_responses.jsonl`, so it needs no API, no key and no `anthropic` package. Its token
numbers are estimates.

Serve, for transport A (the free test phone: `adb -s RF8Y91HJA4H reverse tcp:8787 tcp:8787`):

    curl -s -X POST http://127.0.0.1:8787/edit -H "Content-Type: application/json" --data-binary @req.json
    # req.json: {"site": "3e67d6a45d39", "base_rev": 1, "context": {"finger": [-1308, 1259], "span_m": 600}, "say": "..."}

The answer is `{ok, kind, reply_he, ask, focus, batch (resolved, with res), diff, errors, attempts, ms, usage}`.
The server keeps each site's history in memory, so follow-ups work. `POST /reset {"site"}` clears it and `GET /health`
reports the mode. In `--dry` mode the server only knows the sentences in `dry_responses.jsonl`. Any other sentence
gets an ask.

## How a turn works

1. The system prompt is frozen (`SYSTEM` in `edit_harness.py`). The brief comes next, with `cache_control`, which
   gives a stable prefix per doc rev. Then comes the volatile tail: the context and `REQUEST: <say>`.
2. Structured outputs through `output_config.format` with `ops.model_schema()`. There is no forced `tool_choice`
   (Opus and Sonnet 5.5 return 400 for it) and no prefill. Thinking is adaptive, and `--effort` sets the effort
   (default `low`). Opus and Sonnet calls carry `server-side-fallback-2026-07-01` with `fallbacks: "default"`. Haiku 5.5
   has no server-side fallback.
3. `stop_reason == "refusal"` is checked before anything is parsed.
4. `ops.batch_from_response`, then `ops.propose` (the validator plus a fold), decide whether the batch applies. On an
   error the coded errors go back once as a `VALIDATOR:` message, together with the model's full previous content. A
   second failure becomes an ask. `TOO_FAR` becomes an ask at once.
5. Scoring uses the effective document (`ops.fold` / `ops.diff`), not the exact ops. It checks the expected props,
   deletions, new objects (kind, props, distance and `t` along a line), moves (distance and direction, uphill by ground
   height) and that nothing else changed. Every applied batch is validated again on its own (the gate is 0
   invalid-applied).

## Real mode: what the owner does

1. Install the SDK into the project's Python only: `data-sources/pyenv/Scripts/python.exe -m pip install anthropic`.
   It is not installed yet, and the import is guarded, so `--dry` works without it.
2. Credentials: `ant auth login` (a browser sign-in to a Claude Console account, no key to copy), or set the
   environment variable `ANTHROPIC_API_KEY`. If Claude Code warns that its own `/login` is expiring, run `/login`
   first.
3. Run `edit_harness.py run --set smoke --models haiku` first (the cheapest), then add sonnet and opus.

## Cost notes

Prices per million tokens (input / output / cache read): Haiku 5.5 $0.10 / $0.50 / $0.01, Sonnet 5.5 $2 / $10 / $0.10,
Opus 5.5 $4 / $20 / $0.20. A cache write costs 1.25 x input. A turn sends about 7k cached tokens (the system prompt
and the brief), about 150-450 fresh tokens and gets back a few hundred, plus thinking. The full smoke set (12 cases,
about 14 calls) costs roughly $0.01 on Haiku, $0.05-0.10 on Sonnet and $0.10-0.20 on Opus. Higher effort means more
thinking tokens. The cache lives 5 minutes, so run a set in one go. If `cache_read_input_tokens` stays 0 on repeated
calls, something in the prefix changes between calls.
