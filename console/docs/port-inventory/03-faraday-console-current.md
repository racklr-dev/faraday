## faraday/console + plane inventory

**Bottom line:** the console is a 1452-line, 6-file, single-conversation *observability* dashboard — no chat, no session store, no message API. But almost everything a multi-chat web app needs already exists elsewhere in the monorepo and is simply not wired in: the chat loop is headless and tui-free (`faraday.harness.app/chat-session`), the wire contracts for streaming are declared with `faraday-console` as a named consumer, the conversation-list/resume API exists in `faraday.memory`/`faraday.harness.session`, and glimmer-datastar already ships **per-tab identity + CSRF** that the console handler ignores. The one real blocker is a dependency cycle (`harness → console`), already scoped as M0 in `console/docs/chat-plan.md`.

---

### 1. What the console does today

`console/deps.edn`: glimmer-datastar (`../../glimmer-datastar`), glimmer-datastar-client, ring-chez-adapter (git-pinned), `faraday-core` (`../core`), `faraday-agent` (`../agent`), glimmer-tui. **No harness dep.**

| file | lines | role |
|---|---|---|
| `console/src/faraday/console/handler.clj` | 151 | ring handler: routes, content negotiation, inline CSS |
| `console/src/faraday/console/board.clj` | 130 | the single glimmer ratom = whole UI model |
| `console/src/faraday/console/runtime.clj` | 171 | opens the plane stack in-process + read adapters + actions |
| `console/src/faraday/console/main.clj` | 63 | `-main`, demo driver, server bind |
| `console/src/faraday/console/views/glimmer.clj` | 185 | **one view table, two surfaces** |
| `console/src/faraday/console/tui.clj` | 25 | terminal half (glimmer-tui, no server) |
| `console/assets/datastar.js` | — | vendored Datastar v1.0.5 |

**Transport.** `ring-chez.adapter/run-server` on `127.0.0.1:8787`, `:strategy :fibers`, under `gzip/wrap-gzip`, under `ds/wrap-datastar {:tick-ms 15 :namespace (fn [req] …)}` (`main.clj:56-60`).

**Routes** (`handler.clj:93-151`): `/` full page; `/assets/datastar.js`; SSE branch on `:jolt.datastar/sse-request`; actions `/dry-run`, `/cancel`, `/run`, `/thread` — all return `204` for `@get`.

**Content negotiation.** `wants-edn?` (`handler.clj:85`): `Accept: application/edn` or `?namespace=edn` → EDN hiccup via `jolt.datastar.edn/hiccup->edn` for a native glimmer client; else HTML. Pinned by `test/faraday/edn_chain_test.clj` decoding through `jolt.datastar.client.codec`.

**Data flow.** `board/start-sampler!` (a `future` loop, 500 ms) calls `board/sample!`, which reads `rt/plane-stats`, `rt/pool-stats`, `rt/list-sandboxes`, `rt/list-calls`, `rt/list-workflows`, `read-bench!` (from `/tmp/jolt-bench-results.edn`) and `swap!`s the board. `wrap-datastar`'s per-connection ratom watcher re-renders only streams that dereffed a changed cell; `:component-patches true` sends only changed components by id. Run results arrive asynchronously via `rt/open-runtime!`'s `:on-run`/`:on-fault` hooks → `board/record-run!` / `record-fault!`.

**Views** — one table `views/glimmer.clj:134` (`views`, then `nav-items`, `sections`): `overview, runs, agents, threads, workflows, vms, policy, egress, bench`. `app` (TUI: `:view` ratom, tab buttons, `alt+n`/`alt+p` via `cycle-view`) and `live-region` (browser: `$view` signal, each section gated by `data-show` in `with-meta`). A lockstep canary in `test/faraday/tabs_test.clj` pins that the three surfaces can't drift.

**"Threads" today is not chat.** `threads-section` groups RAP calls by `:thread-id` and shows one `:thread-detail` slot (ledger history of the last-clicked thread). Plane threads, overwritten by the next `/thread` click.

**Runtime.** `rt/open-runtime!` (`runtime.clj:49`) composes, in one process: `ledger/new-ledger` → `fanout/new-runtime` → `fe/start-pool` (faraday.**ensemble**, image `alpine:3.20`, cache `~/.cache/jolt-microvm`, max-warm 4) → `plane/new-plane` (budget cpu 4 / mem 4096, 3 hardcoded Cedar policies, 3 hardcoded egress refs) → `plane/new-runner` → `rap/new-server` with a `:run-hook` that calls `plane/run-sandbox!`. Real KVM boundary. One global plane/pool/rap per process (`handler/runtime` is a `defonce` atom).

**Demo.** `main/scenarios` — 5 rotating scenarios every 2500 ms through the real run-hook.

---

### 2. Control-plane mechanics callable today

- **`faraday.core`** (`core/src/faraday/core.clj`, 258): `new-plane` (`:budget :weights :policy-set{:policies :schema :entities} :cedar-lib`), `authorize`, `decide`→`:allow|:deny|:error`, `admit`, `release`, `gate`, `stats`, `close!`; `new-runner` (`:plane :pool :fanout :exec-hook :egress`), `run-sandbox!` → `{:status :ok|:error|:denied :request-id :thread-id :report :exit :stdout :stderr}` (never throws on deny), `run-all!`, `close-runner!`. Plus `faraday.core/request`: `shell-quote`, `argv->command`, `->cedar-egress`.
- **`faraday.rap`** (287): `new-server` (`:fanout` + `:vm-pool` **or** `:run-hook`, optional `:policy-hook`), `invoke` (contract-validates `:tool-invocation`, requires non-empty `:argv`, runs async, returns call-id), `cancel`, `close` (by call-id **or thread-id**), `subscribe` (per-frame), `on-result` (terminal once), `close!`. State: `(:state srv)` = `{:calls :pending :sub-seq}`.
- **`faraday.ledger`** (249): `new-ledger`, `append!`, `history`, `processed?`, `last-seq`, `put-pointer!`, `pointer`, `delete-pointer!`, `pointers`, `close!`. **No `list-threads`** — `ux-plan.md` §5 already flags this gap.
- **`faraday.fanout`** (144): `new-runtime`, `emit`, `spawn`, `inherit`, `report`, `yield`, `close!`.
- **`faraday.thread`** (230): `new-store`, `sandbox`, `exec!`, `yield!`, `resume!`, `close-thread!`, `stats`, **`rap-hook`** (the `:run-hook` seam that execs against a thread's *warm* sandbox — the natural exec path for chat tool calls), `close!`.
- **`faraday.ensemble`** (515 + `ensemble/egress.clj` 32) — this is the pool. **`pool/` is empty** (only `.jolt/`); `faraday.pool` is gone, renamed to ensemble, and the root `README.md` still lists `pool/ | faraday.pool` (doc drift). API: `start-pool`, `acquire`, `release`, `destroy`, `hibernate`, `restore`, `stats`, `close!`, `exec`, `warm`, `status`, `add-egress`, `start-sandbox`, `sandbox-exec-factory`, `request->boot-opts`, `application-spec`, `install-report-handler!`, `language-runners`, `run-code-tool?`, `run-code-argv`, `req-mount->boot`.
- **`faraday.mycelium`** (`agent/src/faraday/mycelium.clj`, 670): `workflow-state->board` — the UC10 Workflows-tab projection the console already uses; `faraday.mycelium_gate` (48).
- **`faraday.agent`** (3165): `agent/turn/interpret`, `agent/mw` (654, the middleware spine), `agent/scheduler` (292), `agent/yield` (208), `agent/loop` (205), `agent/harness` (189), `agent/model` (157), `policy` (365).

---

### 3. What's missing for a multi-chat web app

`console/docs/chat-plan.md` (125 lines, commit `bc7e25f`) already specifies this. Ground-truth deltas:

1. **The dep cycle is still open and is the only hard blocker.** `harness/deps.edn` carries `racklr-dev/faraday-console {:local/root "../console"}`, and `harness/src/faraday/harness/console.clj` requires `faraday.console.board` + `faraday.console.runtime`. `console/deps.edn` has no harness dep. console→harness (for the loop) closes the cycle. M0 = split `faraday.harness.console/run!`. (The chat-plan's STATUS note is accurate that `start-gateway!`/`handler` are gone, but board+runtime are still required — the exact 130+171 lines it names.)
2. **No conversation store.** Board holds one `:thread-detail`; nothing persists a conversation list.
3. **No message API.** No `/chat`, no `/chat/interrupt`. Only `/run /cancel /dry-run /thread`.
4. **No model streaming to the browser** — but the seam is declared: `contracts/SPEC.md` §7 Stream Event and §8 Transcript Entry, and the contract map names **faraday-console** as a consumer of both, MVP = yes. `faraday.harness.stream` (152) is the pure waist: `fold`/`fold-event`/`fold-entry`/`delta-events` into `{:messages :thinking :answer :eval :error}`.
5. **No thread picker** — but `faraday.memory/list-threads` exists (`memory/src/faraday/memory.clj:226`, `select thread_id from checkpoints order by thread_id`), and `faraday.harness.session/resolve-thread` + `short-thread-id` already resolve full / short / `#`-prefixed ids with an ambiguity error. That *is* the conversation-list API.
6. **Persistence unwired in console.** `session/open` (ledger + memo + memory under `<root>/.faraday/session/`), `persist!`, `checkpoint!`, `resume`, `rotate!`, `parent-of`, `history`, `salient`, `close!` — all exist, none called from the console.
7. **Per-tab routing unused — the biggest built-but-unclaimed find.** glimmer-datastar's `init-opts` seeds a per-tab UUID (`jolt.datastar.tab-id`), and `merge-signals` lifts it to `:jolt.datastar/tab-id` on *every* request including SSE and `@get` actions, plus `:anti-forgery-token` bridged to an `x-csrf-token` header (`glimmer-datastar/src/jolt/datastar/core.clj:150-165, 259-283`). The console seeds only `{:signals {:view "overview"}}` and never reads tab-id. **tab-id is the conversation key, already delivered.** `ds/patch-signals` + `wrap-signals` are also available for signal-only patches.
8. **Console tests are not in `make test`.** The Makefile `test` target runs agent + harness + mycelium only; `handler_test`, `tabs_test`, `edn_chain_test`, `kvm_proof` are run by hand. Any chat work needs them in the gate (repo rule: one command).
9. **No auth/CSRF enforcement** in the handler despite middleware support; posture is "127.0.0.1 bind only".

---

### 4. Existing chat/thread code that is the seed

- **`faraday.harness.app/chat-session`** (`harness/src/faraday/harness/app.clj:275-368`) — *the* seed. Headless, tui-free, returns `{:state (ratom …) :send! :interrupt!}`; binds `turn/*on-event*` → `(swap! state stream/fold item)`, `*on-delta*` → `stream/delta-events`, `*on-eval*` → text-chunk. Opts `{:call :rescue-call :exec :system :max-turns :max-stall :stores :thread-id :classify :cfg :memory :hooks :summarize :reflect}`. Its docstring: *"the web console can render and drive the same :state, so both clients see one conversation."* `:thread-id` may be an **atom** (switched on `/fork`) — conversation switching is already modeled.
- `faraday.harness.app/chat-app` (`:393`) — the TUI component to *replace*; alongside it the pure/reusable bits: `model-step`, `with-circuit-breaker`, `system-with-context`, `task-done-goal`, `last-user-index`, `undo-turn`, `history-undo`, `history-redo`.
- `faraday.harness.stream` — event constructors + pure folds; `live-tail` caps live text at 80 lines / 4000 chars.
- `faraday.harness.session` — the durable layer (item 3.6 above).
- `faraday.harness.turn/run-turn!` (`turn.clj:324`, file 706) — the loop; dynamics `*interrupt* *on-event* *on-delta* *on-eval* *fault-debug?*`.
- `faraday.harness.exec` — `host-exec`, `kvm-preflight`, `sandbox-preflight!`, `oversized-argv-guard` (the two exec modes).
- `faraday.harness.tools` (599) — `dispatch`, `all-tool-specs`, `openai-tools`, `list-tools`, `tool-prompt`, `skill-tool-specs`, `load-skill-tool`, `skills-tool`; file tools `read-file/edit-file/write-file/grep/outline`, `run-workflow`, task + loop-rule tools.
- `faraday.harness.config` (`load-config`, `resolve-chat`, `resolve-role`), `faraday.harness.llm/ensure-model`, `faraday.harness.llm_anthropic`.
- `faraday.harness.chat/setup-chat` + `cmd-chat` (356) — flag parsing → opts map; the controller to replace.
- `faraday.harness.headless` — `run-agent!`, `route-tool`, `exec-router`, `task-prompt`, `final-answer`: a non-TUI driver already.
- **Plane-side exec seed:** `faraday.thread/rap-hook` — chat tool calls executing in the thread's warm sandbox.
- **Lifecycle already solved:** `faraday.harness.gateway/cmd-gateway` writes and manages `~/.config/systemd/user/faraday-gateway.service` (`ExecStart=<root>/bin/faraday serve`, `Restart=always`, nix env baked in), explicitly modeled on nodecode. A multi-chat console inherits that service.
- **Specs:** `spec/console.feature` (chat surface shows transcript `@covered-by faraday.harness.app/chat-app`; dashboard shows the board `@covered-by faraday.console.views.glimmer/app`) and `spec/gateway.feature` (clean-exit / no leaked resource, via `faraday.harness.shutdown`).

**Suggested shape for the port**, given all of the above: add `:chat` to the existing `views` table (the lockstep canary makes a new tab nearly free), key conversations by `:jolt.datastar/tab-id` with `faraday.harness.session` stores behind them, drive `chat-session` per conversation on a future, and fold its `:state` ratom straight into the board so the existing SSE/tick/component-patch loop streams thinking and tool output with no second transport. The only prerequisite is M0 (break `harness → console`).