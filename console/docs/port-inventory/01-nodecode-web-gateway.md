## nodecode web app / server / gateway — feature inventory

Repo: `/home/jm/projects/jolt/nodecode`. Core stack ≈ 55k lines (`src/gateway` 12.6k, `src/engine` 21.4k, `src/client` 6.1k, `src/session` 4.5k, `src/store` 4.4k); the web page ≈ 15k lines, **no build step, no framework, no dependencies** — plain ES modules + DOM.

---

### (a) Gateway / server surface

**One process, one port, one app.** `make-sync-app` (`src/gateway/gateway.lisp:4584`) is the entire HTTP + WebSocket application: it dispatches on the request URI, serves declared routes, and upgrades `/gateway` to a WS.

**Door hardening** (`gateway.lisp:4609-4640`)
- `Host` must be `127.0.0.1`/`localhost` → else `403 host_refused` (DNS-rebinding defense).
- A WS upgrade whose `Origin` ≠ `http://<host>` → `403 origin_refused`. A shell's socket says nothing and passes.
- `/healthz` is unauthenticated liveness (Zig-compatible body `{ok, component:"gateway"}`).
- Unknown routes `404` uniformly — explicitly *not* a catch-all banner, "both a service fingerprint and a namespace oracle".

**Auth.** `*gateway-operator-token*`; `gateway-http-authorized-p` (`gateway.lisp:2595`) compares `Authorization: Bearer <token>`. On a WS upgrade the same Bearer marks "the operator at the door". The page receives the token in the URL **fragment** (`#t=…`, never sent to a server), keeps it in `sessionStorage`, strips it from the address bar, and hands it in the handshake.

**WS handshake** (`protocol.schema.json`, `gateway.lisp:4640-4690`)
1. server → `gateway_connect_challenge` `{challenge_nonce, protocol_min, protocol_max}`
2. client → `gateway_connect` `{challenge_nonce, client:{id,version,mode,platform,instance_id}, auth?:{operator_token}, requested_scopes:["sync.read","sync.write"], transport:{}}`
3. server → `gateway_connect_ack` `{protocol_version:1, accepted_scopes, version}` or `gateway_connect_rejected`
4. Commands before the handshake → `connect_required`. Past it, a refusal is a recoverable `sync_protocol_error`; before, it is a permanent reject.

**Frames.** `{sequence, session_id, cursor, durable, payload}`. `sequence` dense per client+session; `0` = unsequenced (command result, refusal, organism's own). `cursor` is a **log position** — the resume handle.

**Commands** (client→server, `+GATEWAY-COMMAND-KINDS+`): `set_session_subscriptions`, `start_turn`, `steer_turn`, `withdraw_prompt`, `cancel_turn`, `navigate_checkpoint`, `interrupt_exec`, `answer_question`, `get_state`. Every one but the first carries `command_id` + `correlation_id`; results return as `gateway_turn_command_result`. A `start_turn` on a running turn **queues** it (status `queued`); a begun session takes only its own pinned provider/model/effort (else `session_pinned`).

**Server-side transcript fold — the key idea for a browser.** `src/gateway/rows.lisp` (513 lines): a subscription entry carrying `"rows": true` gets the fold done *server-side* by the same reducer a shell uses (because "the fold is Lisp, and a tool card's words come from reading the snippet it ran" — `tool-summary.lisp`, 996 lines). The gateway attaches an in-process loopback peer that subscribes in the client's place, folds every frame, and sends the client `session_rows` frames: **changed rows, gone ids, order when it moved, turn state, execs, context** — coalesced to at most 1/30 s apart (`*rows-flush-seconds*`) so a slow reader doesn't pile up. Retention is **live-only**: re-attach gets a full `reset`.

**Replay / resume.** Every subscription earns `session_stream_resumed`, chunked: `replay_chunk_index`, `replay_chunk_final`, `resumed_after` (facts past a cursor only), `replay_tail` (a long session's first pass = its newest turns, which the whole replay follows), `title`, `admission_state: ready|active`. A cursor past the log, or a head that moved since, forces the whole replay. After a head move every attached client gets `session_resync_required` and re-subscribes.

**Live streaming.** `item_delta` (live-only) with delta types `text | reasoning | tool_call | stream_reset | fallback`: text/reasoning append, tool_call upserts by index, `stream_reset` voids what the client buffered of the round (a retry or a resume) and carries a `retry` object `{attempt, limit, delay_seconds, continuation, status, provider, reason}`, `fallback` says the round moved to another model.

**HTTP routes** (all Bearer-gated; registered in `*gateway-routes*` by the `define-gateway-route` macro, `gateway.lisp:2616`):

| family | routes |
|---|---|
| service | `GET /api/gateway/service`, `POST /restart`, `POST /stop`, `GET /logs` |
| sessions | `GET /api/gateway/sessions` (list, `?limit`), `GET/DELETE /api/gateway/sessions/<id>` (`?dry_run=1`), `POST /api/gateway/sessions` (create), `POST /import`, `POST /prune`, `POST /search`, and subroutes `export` (`?format=jsonl\|markdown`), `history`, `header`, `model`, `effort`, `title`, `checkpoints`, `checkpoints/*/files`, `images/*`, `evict` |
| models | `/api/gateway/models`, `/models/frequent`, `/model`, `/auxiliary-model`, `/decider-model`, `/failover`, `/failover/test`, `/provider-models/refresh`, `/target`, `/slash` |
| generations | `/api/gateway/generations`, `/plan`, `/edits`, `/rollback` |
| observe | session `timeline`, session `request` (raw body of a call), `/api/gateway/usage`, `/api/gateway/activity` |
| organism | `/api/gateway/identity`, `/api/gateway/keys`, `/api/gateway/health`, `POST /api/gateway/doctor`, `/api/gateway/lanes`, `/api/gateway/config`, `/config/probe`, `/config/raw`, `/api/gateway/profiles` (+`/use`, `/soul`, `/export`), `/api/gateway/index` |
| cells | `GET/POST /api/gateway/cells` (on/off/restart), `GET /api/gateway/cells/hub` |
| files | session `files`, `GET /api/gateway/folder` (cwd check) |
| unauthenticated | `/healthz` |
| cell-owned | `/web/`, `/web` (web), `/api/cron/jobs` (cron), `/api/link` (link), `/api/mcp` + catalog (mcp), `/api/channels` (channels kit) |

The route macro is a real seam worth copying: one entry contract for every route — auth first; `(:on ARM…)` extra `handler-case` arms mapping conditions to status/code; `(:route VERB KEY NOUN …)` registering the address, where a **KEY that is not a path is a session subroute** (404 `unknown_session` unless the session exists) and a non-nil VERB is a 405; uniform error mapping (`protocol-error`→400/413/415, `contract-refusal`→400 `contract_refused`, `provider-error`→400 `unknown_provider`, `error`→400 `invalid_request`), 401 `operator_auth_failed`. Bodies: 64 KiB bound, **must be declared `application/json`** ("parsing whatever bytes arrive … is a request-smuggling and CSRF-adjacent hole"), UTF-8 decoded from octets.

**Also server-side:** `background.lisp` (1410) — the organism served headless by systemd user unit / LaunchAgent, taking the store over the moment no shell owns it; `sandbox.lisp` (562) — `nodecode --sandbox` jails the organism (Anthropic sandbox-runtime: bubblewrap + seccomp + domain-allowlist proxy) with the shell outside on the host; `questions.lisp` (147) — `ASK-OPERATOR`: a turn asks the person watching a session and blocks; only surfaces that subscribed with `"answers": true` receive it, else `:NOBODY` (never waits on an empty room) or `:TIMEOUT`; plus `notify`, `secrets`, `settings`, `activity`, `invocation`, `lanes`.

---

### (b) Web UI

**Serving.** `src/cells/web/cell.lisp` is **79 lines**: `GET /web/NAME` answers files in `page/` and nothing else (name must be one path segment of its own alphabet, no dotfile, no traversal), with a strict CSP (`default-src 'self'; connect-src 'self'; img-src 'self' data: blob:; frame-ancestors 'none'`), `nosniff`, `no-referrer`, `no-cache`. It advises `nle::cell-off-refusal` so the page cannot switch its own cell off.

**Files.** `app.js` 5409 · `app.css` 2824 · `observe.js` 1818 · `control.js` 1723 · `zh.js` 1274 (Simplified Chinese) · `access.js` 471 · `files.js` 432 · `settings.js` 350 · `profiles.js` 321 · `index.html` 330 · `theme.js`.

**Panes.** `state.pane` ∈ `chat | run | files` (per session) plus two boards that name no session: `dashboard` (every session) and `control` (the organism).

**Address = hash routing** (`app.js:121-280`): `#s=ID` · `#s=ID&v=run&turn=N&call=K&tab=T` · `#s=ID&v=files&path=REL` · `#v=dashboard&range=R` · `#v=control&tab=NAME`. Pushes for a new place, replaces for a filter change, so Back/Forward walk places.

**The multi-chat model — the part to keep:**

- **List.** `GET /api/gateway/sessions?limit=300`, re-read every 30 s (`loadSessions`) and debounced 400 ms (`loadSessionsSoon`) whenever `organism.activity` reports a session starting or stopping. Sessions minted but not yet spoken in are "standing by" (`standby.lisp`) — held in the client map, not listed, not durable until their first block.
- **Row shape** (`gateway-session-entry-json`, `gateway.lisp:3785`): `id, relation (inherited|detached), source (shell|web|channel|cron), title, prompt (first meaningful line), semantic_summary, created_at, updated_at, working_directory, parent_id, message_count, depth, lanes[], fork, waits {why:"asked"|"failed", question}`.
- **Tree, not a flat list.** The listing comes in **session fork tree order** (`session-tree-order`): a child follows its parent one lane deeper, each row saying which lanes it sits inside and whether it opens one — the *same* `depth/lanes/fork` triple the checkpoint listing sends, so one glyph renderer draws the `/tree` picker and the `/sessions` picker alike. `LIMIT` cuts before the tree is laid out, so an orphaned child lists as a root.
- **Switching.** `subscribe()` sends `set_session_subscriptions` with **exactly one** entry `{session_id, rows:true}`, replacing the previous set. The server replays that session and then streams its frames. Only the current session is subscribed; everything else arrives as `organism.activity` + the polled list. This is why the multi-chat UI stays cheap.
- **Per-session client state** (`state.views`: Map id → `{rows:Map, order, turn, execs, context}`), plus `kids`, `branches`, `rooms` (a channel's chat threads and asks nested under its sessions), `drafts` (unsent text/images/files left by a switch, keyed by session id, `""` for the opener), `seen` (unread marks in localStorage), `running`, `redo`/`undone`, `images`/`files` (composer attachments riding the next prompt as paths), `target`/`aim` (provider/model/effort).
- **Persistence.** SQLite. The log (`events`) is the truth; `session_directory` (`store/events.lisp:668`) is a **materialized list kept by triggers on the log**: `session_id PK, created_at, cwd, parent, anchor_turn_id, title, prompt, updated_at, message_count, source, turn_id, turn_kind, waits, waits_turn`. A session's rows are every row whose `session_id` names it across `+session-tables+` = `events, open_turns, session_directory, gateway_sequences, session_state_events, session_state`. Children hang off a parent by the parent its `created` fact wrote and go where the parent goes.
- **Export/import.** JSON Lines, header `nodecode.sessions`: a header naming its sessions, then rows as each table holds them (a log row as its portable envelope + the position it had), KV rows with their ids. A fork's **composed ancestors come along** so a fork reads back whole. Files run together read as one: every header taken, rows already held dropped, positions **remapped** so forks, floors and rewinds fold as they did. Import bound 128 MiB, read as octets (a long session is megabytes, past the 64 KiB JSON bound). Markdown export for reading.
- **Prune.** Delete sessions untouched for N days, picked by source or by having nothing said in them; `dry_run` reports `{sessions, count, turns, titles, kept}`; refuses while a turn runs (`409 turn_running`).
- **Checkpoints / rewind.** `navigate_checkpoint` moves the session's head to a turn or a checkpoint id, or one step `undo`/`redo`, `boundary: turn|user_message`, `restore_files`. Every attached client then gets `session_resync_required`. The History sheet lists checkpoints (`GET …/checkpoints`); a rewind puts the prompt **and its pictures back in the composer** (`putBackPictures`), and `redo` is offered until a turn starts.
- **Conversation search** across sessions: `POST /api/gateway/sessions/search`.

**Transcript rendering.** `foldRows` applies `session_rows` (`reset` / rows with `append` deltas / `gone` / `order` / `turn` / `execs` / `context`) into a per-session Map; `turnsOf` groups rows into turns — a turn opens on the operator's text row and holds everything to the next; a turn nobody typed (an exit wake) opens on its first unseen `turn_id` with no line of its own; a late `tool_call` goes back to the turn that made it; rows before the first turn stand alone. Drawing is rAF-batched (`schedule`).

**Tool-call display** (all in `app.js`): `toolAct`, `toolArguments`, `toolDiff` (unified diff, 12-line collapse, hunk counts), `readBody` (file read), `countsOf`/`hunksOf`, `execTail`/`drawClosedExec(s)` for background evals, `drawWork`/`drawEnd`/`drawAsk`, `liveThought` with a 420 ms fade, `proseOf`/`duotone`/`glint` for streaming text, `figureOf`/`pictureHeld` (images fetched via `GET …/images/*`, cached as object URLs) + a lightbox, `callTicks` for parallel calls, `noteRow`, `drawWoke`, `proseAct`, `thinking`, `attemptNote` (retry budget), `stopWords`/`stoppedBody`.

**Run view** (`observe.js`): one session's turns on their own clock — each model call and step with the flags worth a look — plus an inspector with tabs `Summary | Tokens | What was sent (raw request body) | Raw`, a zoom window over a turn's clock span, and an "every finding" toggle. Fed by `GET <session>/timeline` and `GET <session>/request`.

**Dashboard** (`observe.js`): usage across every session over a range (`7d` default, `SHEETS` units, a phone sheet rising from the foot), activity, health, identity. `GET /api/gateway/usage`, `/activity`, `/api/gateway/health`. Everything is a **projection over facts already recorded** (`turn.usage`, `turn.provider_request`, `turn.tool_result`, retries, model switches, evictions) — "a number no fact carries is absent from the answer: NIL is not zero."

**Control pane** (`control.js:25`): tabs `Gateway | Logs | Config | Cells | Index | MCP | Profiles | Channels | Link | Scheduled jobs`.

**Composer:** per-session drafts; Up/Down walks the session's prompt history; images and files ride the next prompt; a model/effort chip (`GET /api/gateway/target`, `POST …/model`, `…/effort`); slash menu (`GET/POST /api/gateway/slash`); steer while running; cancel (with `retract`); withdraw a queued prompt; queue snapshot (`session_input_queue_snapshot_updated`); a "needs you" badge from `waits`; a running band from `session_background_process_updated`. Header acts: Chat/Run, Redo, Context (evict), History, Files, Markdown.

**Reconnect:** retry ladder — 5 quick tries (0.4 s doubling to 5 s, ~11 s total) under the link bar alone, then one every 15 s, plus one at once on `online`, on the tab returning to view, and on "Reconnect now". `traceLine()` names *where* the line broke by probing `/healthz` and reading `x-uplink-machine` (device / off / silent / socket).

**UI extension points:** the session strip's views come from `sessionViews()` plus "any a module puts there"; `TABS` is a flat list a cell's tab can join; reactive frames `organism.loaded / .upgraded / .cells / .note / .notice(s) / .activity / .questions`, `model_changed`, `commands_changed`, `session_titled`, `session_fork_progress`, `session_rows`, `session_stream_resumed`, `session_resync_required`, `session_checkpoint_undo_applied`, `gateway_turn_command_result`, `item_delta`, `sync_protocol_error`.

---

### (c) Cell / plugin system

One DSL: `nle:define-cell NAME` in `src/organism/cell-dsl.lisp` (clauses at :192-306). The loader finds `START-CELL` as the exported symbol of package `<SYSTEM-NAME>`; a cell is a folder with its own `.asd` and **its own git repository** under `*cells-directory*`.

| clause | what it adds |
|---|---|
| `(:section (PATH…) …)` | **required.** typed config declaration (`:default :min :max :choice :options :doc`); a wrong shape refuses at start → REFUSED record + one standing notice |
| `(:guide "…")` | the setup panel's line for that section |
| `(:settings fn)` | custom reader for nested/derived settings |
| `(:tool NAME SCHEMA FN)` | `register-tool`, unregistered on stop |
| `(:command NAME RUN &key description label …)` | a slash command |
| `(:help TOPIC SUMMARY TEXT)` | a manual topic; every request's help section names the cell |
| `(:hook POINT FN)` | points `:tool :frame :round :credential`, or a kernel seam (`nle:turn-budget`, `nle:name-session`, `nle::read-harness-sections`, `nle::cell-off-refusal`, `nlk:record-definitions`) |
| `(:route PATH FN &key public)` | an HTTP route on the gateway's port |
| `(:start fn)` | a worker; `(on-stop thunk)` for its undo |

Lifecycle verbs: `switch-cell-on/off`, `restart-cells`, `reload-cell`, `cell-drift` (reports `:live-only` vs `:not-live`), `park-cell`, `uninstall-cell`, `cell-off-refusal` (a cell can veto its own removal — `web` does). A hub index (`nlk:hub-cells`, `*hub-index-url*`) offers community folders pinned by commit; a folder's `.asd` may `:serve` a provider so the `/models` picker offers to install it.

**Every cell, with a port verdict:**

*Load-bearing for chat:*
- **web** — serves the page (79-line cell + `page/`). This *is* the thing being ported.
- **channels** (kit 4074 host + discord/telegram/slack + voicelap 1690, ≈14k lines) — chat rooms on Discord/Slack/Telegram, rooms as sessions, operator routing, a slash menu published to the platform, digest, voice, admission, outbound/delivery. **Drop for a web console** — the multi-chat UI doesn't need it. Biggest plugin by far.
- **board** (398) — sessions join a board name; a post is a `board.posted` fact on the board's aggregate; an @mention wakes an idle session; `hops` caps wakes. Multi-*agent* coordination, not chat UI. Drop as a cell; the idea maps onto faraday's plane.
- **context** — one standing skill string advised into the harness sections. Trivial; keep the seam, not the cell.

*Optional plugins (drop candidates):*
- **websearch** (542 + 346) — keyless DuckDuckGo/Firecrawl/Exa floor, `web:search`/`web:fetch`, reader chain, `max_results`, per-provider keys.
- **prs** (384) — GitHub PR watch/rank/review; repos list; token by env var or file, never written.
- **qa** (314) — one weekly anonymous page to nodecode.ai; `share: weekly|never`; an `issue-report` tool.
- **cyber-security** (578 scan + 1667 `advisories.json`) — advisory feed refresh worker, `(security:report)`, `/security`.
- **team** (778) — N identical sessions on one task from one shared directory; the directory *is* the protocol (atomic `mkdir` slot claim, `LOG` publish, `./verify` score); `nodes` 1-5, token/second budgets.
- **goal** (999) — a goal fact + a check after each turn (a command exiting 0, or a judge fork answering MET), `--k N` tries, `turns`/`check_seconds`/`judge_seconds` caps.
- **cron** (443 + jobs/ticker/schedule) — scheduled prompts; **a job *is* a durable session `cron-<id>`**, its transcript the run ledger, so there is no executions table; `/api/cron/jobs`.
- **mcp** (377 registry + `catalog.json`) — MCP server registry, one connect thread per server, `/api/mcp` + catalog routes, `/mcp`.
- **experience** (528) — a fork reflects on each tool-running turn; sightings rank the index; keeps memories and skills as definitions; hooks `:frame :tool`, `turn-budget`, `name-session`.
- **guard** (301) — pre-tool-call deny/allow rules (`{id, pattern, reason, gated}`), one `:tool` hook, the denial journaled as an ordinary `turn.tool_result` fact. The catalogue example of the hook seam.
- **chrome** (407 bridge + 2884/677 extension JS) — the operator's real signed-in Chrome: extension long-polls `GET /next`, POSTs `/result`; mono-tool `CALL-ACTION` chokepoint; snapshot/click/type/navigate.
- **link** (250 cell + 359 proxy) — a relay so a phone can reach this machine; `/link on|off`, `/api/link`, code-compare panel, `x-uplink-machine` headers. Remote-access plumbing — drop if the console is LAN/local only.
- **template** — the scaffold/example folder. Drop.

---

### Biggest files

`gateway.lisp` 6076 · `engine/provider.lisp` 6063 · `engine/turn.lisp` 5282 · `engine/exec.lisp` 3177 · `engine/context.lisp` 2428 · `client/client-session.lisp` 2324 · `store/events.lisp` 2276 · `engine/image/webp.lisp` 1780 · `client/client.lisp` 1547 · `session/lifecycle.lisp` 1541 · `session/snapshot.lisp` 1440 · `gateway/observe.lisp` 1433 · `gateway/background.lisp` 1410 · `gateway/control.lisp` 1191 · `client/client-boot.lisp` 1145 · `client/client-update.lisp` 1087 · `engine/tool-summary.lisp` 996 · `store/store.lisp` 853 · `session/checkpoint.lisp` 761 · `gateway/protocol.lisp` 628 + `protocol.schema.json` 609 · `gateway/sandbox.lisp` 562 · `gateway/rows.lisp` 513 · `store/sessions.lisp` 471 · `store/state.lisp` 460.

Providers: `anthropic.lisp` 778, `openai-responses.lisp` 403, `openai-completions.lisp` 255, `google.lisp` 247, behind `provider.lisp`'s `STREAM-PART` waist, plus `provider-websocket.lisp` 517. Core tools: the image registers **`eval`** (`exec.lisp:3019`) over `turn.lisp`'s eval snippet, with the background-exec substrate; `exec.lisp:373` accepts `snippet|run|bash|shell|sh|exec_command|eval` as the shell families. `register-tool`/`unregister-tool`/`find-tool` are the public seam (`package.lisp:397`).

---

### What this means for the port

The pieces that carry the multi-chat UX and are worth reproducing in `faraday/console`:

1. **A session directory table maintained by triggers over the log** (`session_directory`) — one materialized list, not a query over facts. Plus `depth/lanes/fork` tree ordering so forks nest.
2. **Server-side fold, `rows:true` subscriptions** — the browser never folds; it applies `session_rows` deltas (`reset`/`append`/`gone`/`order`). This maps cleanly onto Datastar's id-part diffing: the row Map *is* the patch target set.
3. **One subscription at a time, list polled separately** — switching a chat is a `set_session_subscriptions` replace, not a fan-out.
4. **Cursor-based resume** (`cursor` = log position, `resumed_after`, `replay_tail`) so a dropped SSE/WS reconnects without re-sending a long transcript.
5. **`item_delta` with `stream_reset` + retry metadata** — the honest way to show a streaming round that got retried or fell back to another model.
6. **Hash-address routing with per-session drafts and unread marks** in localStorage.
7. **Checkpoints with head navigation + resync**, and export/import as JSON Lines with position remapping.
8. **The route macro's contract** (auth first, condition→status table, 64 KiB + declared-content-type bodies) and the **Origin/Host/loopback** door checks.

Drop wholesale: `channels`, `link`, `chrome`, `mcp`, `qa`, `cyber-security`, `prs`, `board`, `template`, and probably `team`/`goal`/`cron`/`experience`/`guard`/`websearch` as *cells* — but `guard`'s deny-rule shape and `goal`'s check-after-each-turn are the two ideas closest to faraday's existing gate/run mechanics, and `cron`'s "a job is a durable session" is the cheapest way to get scheduled runs into a multi-chat console.