# faraday/console — port plan: web app + control plane + portability, marketplace, fleet

Status: **plan, not started.** Inventories it rests on are in
`docs/port-inventory/01-nodecode-web-gateway.md`, `02-dsh-superagent-web.md`,
`03-faraday-console-current.md` (each read from source, with file paths).

Goal: keep nodecode's multi-chat web UI nearly whole, drop its plugin/cell
surface, and hang it on faraday's control plane — expanded so that a chat's tool
calls land in a real KVM microVM instead of on the host.

---

## 0. Where things stand (checked in this repo, not inferred)

| fact | evidence |
|---|---|
| console is 728 lines of src, 6 files, no chat | `wc -l console/src/faraday/**/*.clj` → 728 total |
| console routes are exactly `/`, `/assets/datastar.js`, `/dry-run`, `/cancel`, `/run`, `/thread` | `console/src/faraday/console/handler.clj:98-151` |
| no chat/message API, no conversation store | same file; `board.clj` holds one `:thread-detail` |
| the chat loop already exists headless | `harness/src/faraday/harness/app.clj:275` `chat-session`, `:393` `chat-app` |
| **dep cycle is real and is the only hard blocker** | `harness/deps.edn:84-85` → `racklr-dev/faraday-console {:local/root "../console"}`; `harness/src/faraday/harness/console.clj:11-12` requires `faraday.console.board` + `faraday.console.runtime` |
| console tests are not in the gate | `Makefile:32-44` `test:` runs agent/harness/mycelium only; `console` appears only in `MODULES` (`Makefile:4`) |
| per-tab identity + CSRF already ship in Datastar | `glimmer-datastar/src/jolt/datastar/core.clj:154-158, 264-280` (`:jolt.datastar/tab-id`, `x-csrf-token`) — console seeds neither |
| nodecode's page is 15,948 lines of dependency-free JS/CSS | `nodecode/src/cells/web/page/` (`app.js` 5409, `app.css` 2824, `observe.js` 1818, `control.js` 1723, `zh.js` 1274) |
| a conversation-list API already exists | `memory/src/faraday/memory.clj:226` `list-threads`; `harness/session` `resolve-thread`/`short-thread-id` |

---

## 1. Feature inventory

### 1.1 nodecode — the web app and gateway (keep nearly all of it)

One process, one port, one app: `make-sync-app` (`src/gateway/gateway.lisp:4584`)
is the entire HTTP + WebSocket surface.

**Door and auth.** `Host` must be loopback (else `403 host_refused`); a WS
upgrade whose `Origin` ≠ `http://<host>` is refused; `/healthz` is unauthenticated
liveness; unknown routes 404 uniformly (no catch-all banner — "both a service
fingerprint and a namespace oracle"). Auth is one `Authorization: Bearer` token;
the page gets it in the URL **fragment** (`#t=…`, never sent to a server), keeps
it in `sessionStorage`, strips it from the address bar.

**Handshake.** `gateway_connect_challenge` → `gateway_connect` (client id/version/
mode, scopes `sync.read`/`sync.write`) → `gateway_connect_ack`. Commands before
the handshake get `connect_required`; after it a refusal is a recoverable
`sync_protocol_error`.

**Frames.** `{sequence, session_id, cursor, durable, payload}`. `cursor` is a log
position — the resume handle.

**Commands** (client→server): `set_session_subscriptions`, `start_turn`,
`steer_turn`, `withdraw_prompt`, `cancel_turn`, `navigate_checkpoint`,
`interrupt_exec`, `answer_question`, `get_state`. A `start_turn` on a running turn
**queues**; a begun session takes only its own pinned provider/model/effort.

**Server-side transcript fold — the key idea.** A subscription with `"rows": true`
gets the fold done *server-side* by the same reducer a shell uses
(`src/gateway/rows.lisp`, 513 lines; `tool-summary.lisp`, 996). The gateway
attaches an in-process loopback peer, folds every frame, and sends `session_rows`:
changed rows, gone ids, order moves, turn state, execs, context — coalesced to at
most 1/30 s apart. Retention is live-only: re-attach gets a full `reset`.

**Replay/resume.** `session_stream_resumed`, chunked (`replay_chunk_index`,
`replay_chunk_final`, `resumed_after`, `replay_tail`, `admission_state`). A cursor
past the log forces a whole replay; a moved head sends `session_resync_required`.

**Streaming.** `item_delta` with delta types `text | reasoning | tool_call |
stream_reset | fallback`; `stream_reset` carries a `retry` object `{attempt, limit,
delay_seconds, continuation, status, provider, reason}`.

**HTTP routes** (all Bearer-gated, registered by a `define-gateway-route` macro at
`gateway.lisp:2616`): service (`/service`, `/restart`, `/stop`, `/logs`); sessions
(list/create/get/delete/import/prune/search + subroutes `export`, `history`,
`header`, `model`, `effort`, `title`, `checkpoints`, `images/*`, `evict`); models
(`/models`, `/models/frequent`, `/model`, `/auxiliary-model`, `/decider-model`,
`/failover`, `/target`, `/slash`); generations; observe (`timeline`, `request`,
`usage`, `activity`); organism (`identity`, `keys`, `health`, `doctor`, `lanes`,
`config`, `profiles`, `index`); cells; files. The route macro is a real seam: auth
first, `(:on ARM…)` condition→status arms, a KEY that is not a path is a *session*
subroute, uniform error mapping, 64 KiB bodies that **must declare
`application/json`**.

**The multi-chat model — what we keep:**

- List from `GET /api/gateway/sessions?limit=300`, re-read every 30 s and debounced
  400 ms on `organism.activity`. Sessions minted but not yet spoken in are
  "standing by" — held client-side, not listed, not durable until first block.
- Row shape: `id, relation, source, title, prompt, semantic_summary, created_at,
  updated_at, working_directory, parent_id, message_count, depth, lanes[], fork,
  waits{why,question}`.
- **A tree, not a flat list** (`session-tree-order`): a child follows its parent one
  lane deeper; the same `depth/lanes/fork` triple drives the `/tree` and
  `/sessions` pickers with one glyph renderer.
- **Switching is a replace, not a fan-out**: `set_session_subscriptions` with
  exactly one `{session_id, rows:true}`. Only the current session streams; the rest
  arrive as activity + a polled list. This is why the UI stays cheap.
- Per-session client state: `rows/order/turn/execs/context`, `kids`, `branches`,
  `rooms`, `drafts` (unsent text left by a switch), `seen` (unread marks in
  localStorage), `running`, `redo`/`undone`, `images`/`files`, `target`/`aim`.
- Persistence: SQLite; the `events` log is truth and `session_directory`
  (`store/events.lisp:668`) is a **materialized list kept by triggers on the log**.
- Export/import as JSON Lines with a `nodecode.sessions` header; a fork's composed
  ancestors come along; positions are **remapped** so forks/floors/rewinds fold as
  they did. Import bound 128 MiB, read as octets.
- Prune by age/source with `dry_run`; refuses while a turn runs (`409`).
- Checkpoints: `navigate_checkpoint` moves the head to a turn/checkpoint or one step
  `undo`/`redo`, `restore_files`; every attached client gets `session_resync_required`;
  a rewind puts the prompt **and its pictures back in the composer**.
- Conversation search across sessions.

**UI.** Hash-address routing (`#s=ID&v=run&turn=N&call=K&tab=T`, `#v=dashboard&range=R`,
`#v=control&tab=NAME`) — push for a new place, replace for a filter, so Back/Forward
walk places. Panes `chat | run | files` per session plus `dashboard` and `control`.
Transcript drawn by `foldRows` applying `session_rows` deltas into a per-session Map,
`turnsOf` grouping rows into turns, rAF-batched. Tool display: `toolAct`,
`toolArguments`, `toolDiff` (unified diff, 12-line collapse, hunk counts),
`readBody`, `execTail`, `drawWork/drawEnd/drawAsk`, `liveThought` (420 ms fade),
`proseOf/duotone/glint`, `figureOf` + lightbox, `callTicks`, `attemptNote`.
Composer: per-session drafts, Up/Down prompt history, attachments riding the next
prompt, model/effort chip, slash menu, steer-while-running, cancel with retract,
withdraw a queued prompt, queue snapshot, "needs you" badge from `waits`.
Reconnect: 5 quick tries then one every 15 s, plus on `online`/visibility/"Reconnect
now", with `traceLine()` naming where the line broke.

### 1.2 dsh-superagent — the domain layer (keep the ideas, not the transport)

It is **not** a web app: a plugin bundle for DeepSeek Harness whose panel is React
injected into DSH's own UI, polling a loopback JSON API every 5 s. Chats live in DSH
Sessions. Worth taking:

- **One route table shared by both sides** (`src/app/api.ts`, 52 lines) — a type-only
  `Api` keyed by route strings (`'GET tickets/:id/retry'`); server implements it,
  client imports only types. Zero drift.
- **Loopback + same-origin + marker header + body cap** as the whole auth story
  (`src/app/http.ts:231-247`, 128 KiB cap).
- **Store-first-then-do durable effect queue** (`src/app/effects.ts`, 161): enqueue
  inside the transaction, run after commit, one row per `(kind,key)`, per-kind
  concurrency, ordered kinds, exponential backoff, `Later` to defer without counting
  a failure, health per kind.
- **Stable derived chat ids** — `worker-<ticketId>` ⇄ `ticketOfSession`, and
  `Sessions.ensure(id, cwd, title, role)` that resolves-or-creates and decorates
  (prompt section, skill scope, role tool set, permissions).
- **Delivery modes `queue | steer | inject(label)`** with per-`requestId` dedupe and
  a `holds()` check.
- **Restart detection** in the client (poll at 1 s until the server answers, bump a
  counter, refetch dependents) and stale-response dropping.
- **Generated columns + indexes for working sets**, monotonic `SCHEMA_VERSION`,
  refuse-on-newer, one-shot migration module, typed KV key families.
- **Stage table as a pure function** (`src/core/stage.ts`) — exhaustive, first match
  wins — plus `marks.ts` as the single state→(dot, icon, tone, label) map, and panel
  labels that say *whom a row waits for*.
- **Overview discipline**: problems first, then person-actionable, then load, then
  flow; "a number appears only when it changes what the supervisor does"; "a count
  equals the length of the list it links to"; healthy states take no space.
- **Worker slots with +1 for human messages and wake priority** — new work cannot
  prevent a person from continuing an existing ticket.
- **Health board with claimed entries** (`src/infra/health.ts`) — each part claims a
  named entry, duplicate claims refused, error only after 3 consecutive failures.
- **Gap-free timeline pagination** (`around`/`before` on an `<at>|<id>` cursor with
  hole detection) and folding automated runs.
- **Settings with per-block revision + 409 + save bar + save history**; versioned
  prompt configs with defaults-changed detection.
- **Docs-as-spec gates**: `tests/docs.spec.ts` asserts the architecture doc lists
  every module and test; `model-surface.spec.ts` checks the model-facing surface
  against tool schemas within a per-role size budget.

### 1.3 faraday/console today — the base

728 lines. `ring-chez.adapter/run-server` on `127.0.0.1:8787`, `:strategy :fibers`,
under `gzip/wrap-gzip`, under `ds/wrap-datastar {:tick-ms 15}` with HTML/EDN content
negotiation (`handler/wants-edn?`). `board/start-sampler!` polls every 500 ms over
`runtime` read adapters and `swap!`s one ratom; `wrap-datastar`'s per-connection
watcher re-renders only streams that dereffed a changed cell, and
`:component-patches true` sends only changed components by id. One view table
(`views/glimmer.clj:134`) feeds both the TUI and the browser, pinned by a lockstep
canary in `test/faraday/tabs_test.clj`. Views: overview, runs, agents, threads,
workflows, vms, policy, egress, bench. `runtime/open-runtime!` composes ledger →
fanout → ensemble pool → plane → runner → rap in-process with a real KVM boundary.

**Callable control-plane mechanics today:**

- `faraday.core`: `new-plane`, `authorize`, `decide`, `admit`, `release`, `gate`,
  `stats`, `close!`; `new-runner`, `run-sandbox!` →
  `{:status :ok|:error|:denied :request-id :thread-id :report :exit :stdout :stderr}`
  (never throws on deny), `run-all!`, `close-runner!`; `shell-quote`, `argv->command`,
  `->cedar-egress`.
- `faraday.rap`: `new-server` (`:run-hook` or `:vm-pool`, optional `:policy-hook`),
  `invoke`, `cancel`, `close` (by call-id or thread-id), `subscribe`, `on-result`.
- `faraday.ledger`: `append!`, `history`, `processed?`, `last-seq`, pointers. **No
  `list-threads`** (`ux-plan.md` §5 flags this).
- `faraday.fanout`: `emit`, `spawn`, `inherit`, `report`, `yield`.
- `faraday.thread`: `new-store`, `sandbox`, `exec!`, `yield!`, `resume!`, `stats`,
  and **`rap-hook`** — the `:run-hook` seam that execs against a thread's *warm*
  sandbox. This is the natural exec path for chat tool calls.
- `faraday.ensemble` (the pool; `pool/` is empty and the root README still says
  `faraday.pool` — doc drift): `start-pool`, `acquire`, `release`, `destroy`,
  `hibernate`, `restore`, `stats`, `exec`, `warm`, `status`, `add-egress`,
  `start-sandbox`, `request->boot-opts`, `application-spec`, `install-report-handler!`.
- `faraday.mycelium/workflow-state->board`, `faraday.agent` (turn/interpret, mw,
  scheduler, yield, loop, harness, model, policy).
- Chat seed: `faraday.harness.app/chat-session` (headless, tui-free, returns
  `{:state :send! :interrupt!}`, `:thread-id` may be an **atom** — conversation
  switching is already modeled), `faraday.harness.stream` (`fold`, `fold-event`,
  `delta-events`, `live-tail`), `faraday.harness.session` (`open`, `persist!`,
  `checkpoint!`, `resume`, `rotate!`, `parent-of`, `history`, `salient`),
  `faraday.harness.turn/run-turn!`, `faraday.harness.tools`, `faraday.harness.exec`
  (`host-exec`, `kvm-preflight`, `sandbox-preflight!`), `faraday.harness.headless`,
  and `faraday.harness.gateway/cmd-gateway` (already manages a systemd user unit,
  explicitly modeled on nodecode).

---

## 2. Keep / drop / expand

### Drop — nodecode's plugin and cell surface

None of these come over. The cell DSL, the hub index, per-cell git folders and the
off-refusal seam all stay behind.

| dropped | why |
|---|---|
| `channels` (≈14k lines: discord/telegram/slack/voicelap) | biggest plugin by far; a web console needs no chat rooms |
| `link` (relay + phone proxy) | remote-access plumbing; console is loopback-only |
| `chrome` (extension bridge, 3.5k) | drives the operator's real browser |
| `mcp`, `prs`, `qa`, `cyber-security`, `template` | unrelated surfaces |
| `board`, `team` | multi-*agent* coordination; faraday's plane already is that |
| `websearch`, `experience`, `guard`, `goal`, `cron` | not as cells — but three ideas survive below |
| `context` cell | keep the seam, not the cell |
| dsh's `sources/` (github/feishu, 2,059), `skills/`, the two agent presets, `locale/` i18n | plugin-shaped; collapse to one language |

Three ideas survive as faraday mechanics rather than plugins: **`guard`'s deny-rule
shape** folds into the existing Cedar policy set; **`goal`'s check-after-each-turn**
folds into `faraday.core/gate`; **`cron`'s "a job *is* a durable session"** is the
cheapest way to get scheduled runs into a multi-chat console (a job mints a session
whose transcript is its run ledger — no executions table).

### Keep — nodecode's multi-chat and UI, nearly whole

The session directory + tree ordering, one-subscription-at-a-time switching,
server-side fold with delta rows, cursor resume, `item_delta` with `stream_reset`
and retry metadata, hash routing, per-session drafts and unread marks, checkpoints
with head navigation and composer put-back, export/import with position remapping,
prune with dry-run, conversation search, the composer's steer/withdraw/queue
vocabulary, and the reconnect ladder. Plus dsh's shared route table, effect queue,
stable derived chat ids, delivery modes, stage/marks tables, overview discipline,
health board, and gap-free timeline pagination.

**One implementation decision:** do *not* port nodecode's 15,948-line vanilla-JS
page. faraday already has a working push transport (Datastar SSE with component
patching and an EDN chain) and a lockstep-tested view table. Port nodecode's
*contracts* — the frame shapes, the fold, the resume rules, the composer
vocabulary — and re-express the rendering as glimmer hiccup sections. The
`session_rows` row Map is exactly the set of id-part patch targets Datastar wants.

### Expand — faraday's control plane

This is the part nodecode cannot do and faraday must:

1. **Chat tool calls execute in a microVM.** Wire `chat-session`'s `:exec` seam to
   `faraday.thread/rap-hook` (warm sandbox per thread) instead of `host-exec`. Every
   chat run then boots or reuses a KVM microVM, and the Cedar gate stays
   authoritative over it.
2. **Egress per conversation.** `plane/->cedar-egress` + `ensemble/add-egress` become
   per-chat facts, so the Egress view shows *which conversation* asked for what.
3. **A durable effect queue for run dispatch** (dsh's `effects.ts` shape) so a
   restart recovers in-flight runs instead of dropping them.
4. **A health board** where plane, pool, fanout, ledger and rap each claim a named
   entry, rendered as one list in the Overview.
5. **Worker slots with human-message priority** applied to `ensemble` concurrency.
6. **`list-threads` on the ledger** (the gap `ux-plan.md` §5 already names) so the
   conversation list is a query over facts, not a poll.

---

## 3. Shape of the port

```text
Browser (Datastar SSE — existing transport, no second channel)
  ├─ sessions view: tree list, drafts, unread marks, "needs you" badges
  ├─ chat view:     transcript (folded rows), thinking line, live tool output, composer
  ├─ run view:      per-call timeline + raw request inspector   (exists, keep)
  └─ board views:   overview / vms / policy / egress / bench     (exist, keep)
        ▲ SSE: patch-elements + patch-signals + component-patches
        │
faraday/console
  ├─ sessions.clj (NEW):  directory, tree order, search, export/import, prune
  ├─ chat.clj (NEW):      controller per conversation; owns the fold ratom
  ├─ handler.clj:         + route table (shared, dsh-style), /chat, /chat/interrupt,
  │                        /sessions…, door checks (loopback Host + Origin + cap)
  ├─ board.clj:           + :conversations, :chat (the SSE stream re-renders it)
  └─ views/glimmer.clj:   + sessions, chat sections in the existing table
        │
        ▼ reuse, do not reimplement
  faraday.harness.app/chat-session · stream · session · turn · tools · exec
  faraday.agent.turn/interpret · agent/mw
  faraday.thread/rap-hook · faraday.core/run-sandbox! · faraday.rap · ledger · fanout
```

Conversation identity: **`:jolt.datastar/tab-id`**, already seeded per tab and lifted
onto every request including SSE and `@get` actions
(`glimmer-datastar/src/jolt/datastar/core.clj:154-158, 264-280`) — the console seeds
neither today. A tab is a conversation; `faraday.harness.session` stores sit behind
it; `chat-session`'s `:thread-id` atom is the switch.

---

## 4. Staged plan

| stage | work | gate |
|---|---|---|
| **M0** | Break the `harness → console` cycle: split `faraday.harness.console/run!` out of harness so console may depend on harness. This is the only hard blocker. | `make test` green both ways |
| **M1** | Put console tests in `make test` (`handler_test`, `tabs_test`, `edn_chain_test`); add the door checks (loopback Host, Origin, body cap, declared content type) and the CSRF/tab-id seeding. | one command, repo rule |
| **M2** | Shared route table (dsh `api.ts` shape) + `sessions.clj`: directory, tree order, list/get/create/delete, search. Backed by `faraday.memory/list-threads` + `harness/session`. | `spec/console.feature` |
| **M3** | `chat.clj`: drive `chat-session` per conversation on a future, fold `:state` into the board ratom, add the `chat` section to the view table (the lockstep canary makes a new tab nearly free). Streaming arrives with no second transport. | `spec/console.feature` transcript case |
| **M4** | Composer vocabulary: send/queue/steer/interrupt/withdraw, per-tab drafts, unread marks, model+effort chip. | handler tests |
| **M5** | Control-plane expansion: `:exec` → `faraday.thread/rap-hook`, per-conversation egress, durable effect queue for dispatch, health board, `ledger/list-threads`. | `kvm_proof` + harness matrix |
| **M6** | Checkpoints (head navigation + resync + composer put-back), export/import with position remapping, prune with dry-run, run view's raw-request inspector. | export round-trip test |

Each stage stays under the repo's 500-lines-of-code rule; `chat.clj` and
`sessions.clj` are new namespaces precisely so neither handler nor board grows past it.

---

## 5. Open decisions

1. **Storage.** nodecode keeps one SQLite log with a trigger-maintained directory.
   faraday has ledger + memo + memory already. Do we add a directory table to the
   ledger, or materialize from `memory/list-threads`? (M2 decides.)
2. **Transport for the transcript.** Datastar SSE is built and tested; nodecode uses
   WebSocket because it needs bidirectional steer/cancel at high rate. SSE + `@post`
   actions covers steer/cancel fine — confirm before M3.
3. **How much of nodecode's page to lift literally.** `app.css` (2,824 lines) and the
   tool-diff/thinking/composer renderers are good and framework-free; porting them as
   CSS + a few JS modules alongside glimmer hiccup may beat re-drawing them.
4. **i18n.** nodecode carries `zh.js` (1,274). Drop for now, or keep the key-map seam?
5. **`cron`-as-session.** Worth taking early — it is the cheapest way to make
   scheduled plane runs visible as conversations.

---

# Part II — navigation, cells, marketplace, instances across VMs

Operator ask (this iteration): navigate; easy import/export of what nodecode calls
cells and jolt calls jimgs/fasls; run instances across VMs; a marketplace of faraday
cells the operator can share.

Source inventories (this session, file:line pointers throughout):
- `04-nodecode-marketplace-cells.md` — git hub, pinned clones, profile export/import
- `05-jolt-jimg-fasl-artifacts.md` — the three artifact formats, git-sha distribution
- `06-faraday-vm-instances.md` — ensemble pool, thread migration seam, fleet gaps
- `07-dsh-share-cluster.md` — bundle shape, Default-updated flow, health contract, nav

## 6. Three export units — keep them distinct

| unit | what travels | format | seam that already exists |
|---|---|---|---|
| cell (code) | tools, commands, hooks, routes, settings | git repo at a pinned sha, or tarball | jolt lib conventions: deps.edn {:git/url + :git/sha}, :jolt/provides |
| instance (state) | a live faraday world and its VM | .jimg world dump + rootfs snapshot archive + boot opts | harness.image dump-world!/restore-world!; thread yield!/resume! |
| home (backup) | settings + cells (+ optionally store and keys) | tar.gz | nodecode profile export/import model |

- fasl is not a distribution format: SBCL per-arch compile cache (nodecode justfile
  108-139). Never ship it.
- .jimg travels the value graph, not execution; pinned to runtime version, not arch;
  anonymous fns recompile on restore. An image is executable code: keep it 0700 and
  run redact-cfg before it leaves a machine.
- nodecode's "evolutions" (generation rollback, /snapshot heaps) never leave the
  machine; the faraday equivalent that travels is the .jimg tier.

## 7. A faraday cell, concretely

A cell is a git repo folder, jolt-lib shaped, plus a cell manifest in deps.edn:

    :faraday/cell {:name "my-cell" :version "0.1.0"
                   :provides {:tools [...] :commands [...] :hooks {...}
                              :routes [...] :settings {...}}
                   :min-runtime "0.8.32" :license "EPL-2.0"}

- install: clone at the pinned sha, run nodecode's checks (04) — HEAD == sha, deps
  present, no symlinks, no git hooks, no submodules — then write a .hub marker.
- enable/disable: folder present is on; off = .off marker or config "enabled": false.
- export: git push to share, or tarball at sha offline. import: the same clone+checks
  from any URL.
- update: dsh's "Default updated" flow (07) — old default vs local text compare,
  Keep mine / Take new.

## 8. The marketplace

No server to start: a flat index (EDN or JSON) in a git repo the operator owns
(racklr-dev/faraday-marketplace), fetched and diffed like any git content. One entry
per cell, shaped like a deps.edn record plus metadata (05):

    {:name ... :repo ... :sha ... :root? ... :min-runtime ...
     :provides ... :native ... :guest-deps ... :license ... :depends-on ... :description}

Console surface: browse → install (pinned) → enable/disable → update with the compare
flow. Community entries (nodecode's community.json model, 04) come later; start with
the operator's own index. Keep out: any nodecode.ai dependency, QA telemetry, the
worlds/takeover migration machinery.

## 9. Instances across VMs

Today (06): one host; libkrun microVMs via the ensemble pool (LRU warm reuse,
hibernate/restore rootfs snapshots); deploy/ ships one systemd unit; no remote story.
faraday.thread already parks a VM as a snapshot-ref and restores it on any pool holding
that snapshot — that is the migration seam.

Build order:
- M-a route the pool: /sandboxes list/stats/hibernate/restore/destroy. The backend fns
  exist (runtime/list-sandboxes, pool-stats, plane-stats) but are unrouted.
- M-b instance bundle: one action that exports .jimg + rootfs snapshot archive + boot
  opts, and one that restores on a target pool, verifying the runtime-version pin.
- M-c host registry: every host runs the same gateway service; the console aggregates N
  hosts (fan-out queries, mirrored HTTP/SSE). Admission and egress stay per-host.
- M-d fleet view: the console's vms board becomes hosts → sandboxes → threads.

## 10. Navigation

dsh's model (07): a typed Route union over the tabs plus sessionStorage route memory;
its 005-panel.md six nav principles are the checklist. Tabs: chats · runs · sandboxes ·
cells · board · settings. This folds into M2's shared route table — one typed route
table, tab bar rendered from it, deep links restorable.

## 11. Revised stage table

| stage | work | gate |
|---|---|---|
| M2+ | route table gains the typed Route union + tab bar | handler tests |
| M5+ | route the pool (/sandboxes endpoints) | kvm_proof |
| M7 | cell registry: manifest schema, install with checks, enable/disable, export | cell round-trip test |
| M8 | marketplace: index fetch, browse, install, update with compare flow | index fixture test |
| M9 | instance bundle: .jimg + snapshot + boot opts, export and restore as one action | cross-pool restore test |
| M10 | host registry + fleet view | multi-gateway functional test |

## 12. Decisions taken this iteration (override anytime)

1. M0 board runtime: move faraday.console.board into a leaf module both harness and
   console depend on — less invasive than flipping the dependency direction.
2. Session shape: flat multi-chat first (the nodecode model); dsh's session-tree and
   project grouping land later if wanted.
3. Marketplace hosting: the operator's own git-repo index first; no registry server
   until community cells exist.
