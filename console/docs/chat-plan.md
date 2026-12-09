# faraday-console — chat-in-dashboard plan (the agent loop as a web view)

Status: **plan**. Bring the harness agent-loop chat into the browser dashboard by
reusing the client-agnostic loop and replacing only the terminal surface.

## 1. The answer: what carries over

Faraday chat splits cleanly into a **loop** and a **surface**:

- **Loop — client-agnostic, carries over verbatim.**
  - `faraday.harness.turn/run-turn!` — the model→tool→result turn loop, generic
    over the `:call` (model) and `:exec` (tool) seams. No widgets, no host shell,
    no board: it emits every item through the `*on-event*` dynamic var.
  - `faraday.harness.stream` — the StreamEvent* narrow waist (thinking-chunk,
    text-chunk, completion, tool-call, error) plus the pure `fold` reducer. Its
    docstring already names the peer: "the TUI, the web console and the
    summarizer share" one emission channel.
  - `faraday.agent.turn/interpret` — the shared turn decision (nudge/done/
    tool-call(s)/repair/fault/spawn), pure over (loop-state, action).
  - `faraday.agent.mw` — the middleware spine (wrap-compress, wrap-memory,
    wrap-goal, hooks).
  - `faraday.harness.llm` — model call + EDN action parsing + repair detection.
  - `faraday.harness.tools` / `cells` / `loop` — tool dispatch, context cells,
    loop-as-data rules.
  - `faraday.harness.session` — persist/resume/rotate/checkpoint (M5 chain).
  - `faraday.harness.exec` / `guard` / `bootstrap` / `config` — sandbox-or-host
    exec, per-call verdict/classify, boot context, chat config + API key.
- **Surface — terminal-only, replaced by a Datastar equivalent.**
  - `faraday.harness.app/chat-app` + `render.clj` + `dialog.clj` (glimmer-tui
    widgets) → a `chat-panel` Hiccup view + a POST action in the console.
  - `faraday.harness.chat/setup-chat` (flag parsing) → a console chat controller
    that builds the same opts map programmatically.

`faraday.harness.app/chat-session` is already the headless half of this: it owns
the transcript ratom, drives `run-turn!` on a worker future, binds `*on-event*`
to `(swap! state stream/fold item)`, and returns `{:state :send! :interrupt!}`.
Its docstring is explicit: "the web console can render and drive the same
:state, so both clients see one conversation." That is the reuse seam.

## 2. Architecture

```text
Browser (thin — Datastar SSE, existing)
  ├─ chat view: message list + thinking line + live tool output + input box
  └─ POST /chat (input) · POST /chat/interrupt
        ▲  SSE: datastar-patch-elements / patch-signals (existing wrap-datastar)
        ▼
faraday-console (existing repo)
  ├─ chat.clj (NEW): controller — owns :chat state ratom, runs chat-session's
  │    run-turn! on a future, binds *on-event* → stream/fold
  ├─ views.clj: + chat-panel (NEW section, data-show "$view == 'chat'")
  ├─ handler.clj: + /chat, /chat/interrupt action endpoints
  └─ board.clj: + :chat key (the conversation the SSE stream re-renders)
        │
        ▼  (reuse, not reimplement)
  faraday.harness.turn/stream/llm/tools/session/cells/exec/guard/bootstrap/config
  faraday.agent.turn · faraday.agent.mw
```

The loop folds into a `:chat` ratom exactly as the TUI does; `wrap-datastar`
(tick-ms 15) re-renders the dirty `chat-panel` fragment and streams the diff, so
streamed thinking and live tool stdout appear in the browser without a second
transport. The existing plane views are untouched — chat is one more view on the
same board.

## 3. The one structural obstacle: a dependency cycle

> STATUS (ground-truth, 2026-12): much of M0's premise is already done.
> `harness/console.clj` no longer requires `handler` and no longer calls
> `start-gateway!` — the gateway is already a separate `faraday serve` process
> (the docstring says so), and `faraday.harness.app/chat-session` is already
> tui-free ("the web console can render and drive the same :state"). The ONE
> remaining edge is `harness -> console` via `faraday.console.board` +
> `faraday.console.runtime` (130 + 171 lines, the shared read-model the terminal
> chat uses for its plane views). Breaking it = extract board+runtime into a
> shared module below both, then `console` gains a dep on `harness` (the loop)
> with no cycle. `console/deps.edn` already deps on `faraday-agent` (UC10) +
> `faraday-core`, never `harness`.

Today `faraday.harness` depends on `faraday.console` (`harness/console.clj`
requires `faraday.console.board/handler/runtime` to start the web gateway inside
`faraday chat`). Reusing the loop means `console` must require the loop in
`harness` — a cycle. Break it in M0:

- **Recommended (small):** split `faraday.harness.console/run!`. Let
  `faraday chat` be TUI-only (drop the `start-gateway!` call + the three
  `faraday.console.*` requires from harness), and let `faraday serve`
  (`console.main`) be gateway-only, gaining the chat view. Then `console` adds a
  dep on `harness` (or on a slim loop module) with no cycle.
- **Alternative (cleaner, bigger):** extract the loop into a new `faraday-chat`
  module (turn/stream/llm/tools/session/cells/exec/guard/bootstrap/config +
  a tui-free `chat-session`), below both harness and console. Same result, more
  churn; do it only if the harness dep weight in the console matters.

Note: the current combined `run!` shares one runtime (pool handle via
`pool-ref`) between the TUI chat and the gateway. Splitting gives the web chat
its own runtime — correct, but a behavior change to confirm.

## 4. Milestones

| # | slice | proof |
|---|---|---|
| M0 | Break the dep cycle + extract `chat-session` tui-free | `jolt -M:serve` still serves; a console test requires the loop namespaces with no glimmer-tui in the stack |
| M1 | Read-only chat view | headless handler test: `chat/send!` with a fake `:call`/`:exec`; messages/thinking/eval appear in the SSE-rendered `chat-panel` |
| M2 | Input + live turn | browser POST `/chat` streams thinking → tool-call → completion; `/chat/interrupt` stops a long tool |
| M3 | Real model + tools + persistence | wire `llm` + `tools`/`exec` + `session`; dashboard chat reads a file and edits it, transcript lands in the ledger |
| M4 | Parity + polish | compaction (M1–M5) visible, resume a thread, per-tab conversation, rate-limit thinking to the tick |

## 5. Open decisions

- **Model/key config for the web** — reuse `config/resolve-chat` +
  `FARADAY_LLM_API_KEY`/nodecode auth; decide whether the dashboard prompts for
  a key or fails closed like `faraday chat`.
- **Exec mode** — `:exec sandbox` (real KVM boundary, as the TUI defaults) vs
  `:exec shell` (host). The plane views already boot real VMs, so sandbox is
  consistent; but a chat turn then runs many short VMs — confirm that cost is
  acceptable, or default the chat view to host exec until asked.
- **Conversation topology** — one shared conversation vs one per browser tab vs
  a thread picker over `session` threads. Start with one conversation, reuse
  `session` thread ids for resume.
- **Thinking tick** — the TUI streams per delta; the web gets up to one diff per
  `tick-ms 15`. Good enough; add a coarse (e.g. 60–100ms) rate-limit if the
  diff load shows up in the sampler.
- **Auth** — keep the existing 127.0.0.1 bind; chat is a local operator surface,
  never a public endpoint (same posture as the plane actions).
