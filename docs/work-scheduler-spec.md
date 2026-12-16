# Work Scheduler — the base loop as data, waking over the bus

Status: SPEC (no code yet beyond the seams cited). Grounded in the code that
already exists; every concept names the file that owns it. Vocabulary is plain:
standard computer-science / architecture terms, and faraday's own words (bus,
loop, workflow, cell, board, task, gate, overseer, generation). No invented
jargon — a "watch" is just a scheduled trigger, a "router" is just a message
router, a "feedback loop" is just reward/quash reinforcement.

## Goal, plainly

Faraday should run like a work scheduler: a base loop that is *data*, that wakes
on triggers, works down task queues, and can take on *evolved* loops of itself —
with the event bus as the inbox/outbox so a small model can route IO to other
workflows. The capstone is **live observability**: seeing the system run in the
console and TUI — data types flowing, things moving, functions calling.

## What already exists (the seams)

| Seam | File | What it gives us |
|---|---|---|
| The bus | `agent/src/faraday/bus.clj` | One event seam: `publish!`/`subscribe!`/`events`/`replay!`/`pause!`/`resume!`, a 500-event ring buffer. Workflows already emit `:workflow/run-started`, `:workflow/run-finished`. |
| Loop as data | `harness/src/faraday/harness/loop.clj` | `.faraday/loop.edn` = `{:rules [...] :turn-budget N}`, editable via `loop_get`/`loop_set`. |
| Loop evolution gate | `agent/src/faraday/agent/loop.clj` | `promote-loop!`: validate → `soak!` N runs → re-point the ledger pointer, rollback on failure. "The agent rewrites the loop by returning data, never by calling code." |
| Supervisor | `harness/src/faraday/harness/supervisor.clj` | Observes a loop run, *proposes* a rewrite, gates it through soak/rollback, records every attempt in `supervisor_runs`. |
| Feedback loop | `harness/src/faraday/harness/overseer.clj`, `seal_core.clj` | `judge-chain` is a *pure* reward/quash judgment over sealed generations; `watch!` installs the live subscriber. |
| Generations | `harness/src/faraday/harness/self.clj` | `seal-generation!` dumps the world + seals it with `:metrics`; `rollback-generation!` restores. |
| Workflows | `harness/src/faraday/harness/workflows.clj`, `workflow_tools.clj` | mycelium manifests run bounded (`run-bounded`, `:timeout-ms`), taskboard-drain boilerplate, writ-graph gate. |

## The trigger/watch concept, in faraday's language

A "watch" (what dirge called a vigil) is not a new runtime — it is a manifest +
a bus subscription + a gate:

| concept | faraday equivalent |
|---|---|
| trigger (timer / file / socket) | a **timer cell** (mycelium) publishing `:watch/fired`, or a bus subscription |
| queue (bounded) | the **taskboard** (durable task queue) + the **inbox** table (durable message queue) |
| reap (drain into coalesced batches) | the **drain workflow** (`workflow_drain`: poll → work → settle) |
| gate (precondition check) | a **guard verdict** / a **writ check** / a shell check via `run_shell` |
| observe (one run) | one **bounded** workflow run or chat turn (`run-bounded`) |
| chain (link to the next) | an **outbox message** addressed to another watch/workflow |

## Architecture

### 1. Inbox / outbox over the bus

The bus is the *live* seam (ephemeral, 500-event ring). Durability lives in the
harness DB, bridged to the bus:

- **Inbox** — `harness.db` table `inbox (id, ts, to_kind, to_name, kind,
  payload_edn, status, cause_id)`, `status` ∈ `:pending | :drained | :coalesced`.
  A bus subscriber bridges `:inbox/enqueue` → table insert. Cap + coalesce by
  `[:to :kind :payload-key]` (bounded-queue backpressure).
- **Outbox** — `:outbox/message` is published whenever a message is emitted (by
  the router, by a watch's chain, by an agent). The router *reads* the outbox
  (`:workflow/run-finished`, `:watch/observed`, `:feedback/rewarded`) and
  decides what to enqueue next.
- **Message** (the one shape both sides speak):

```edn
{:id n :ts ms
 :from :router | :watch/<name> | :agent
 :to   :workflow/<name> | :watch/<name> | :chat
 :kind :directive | :wake | :report
 :payload {...}
 :cause {:topic :workflow/run-finished :id n}}   ; traceable to the otel span
```

New topics: `:inbox/enqueue`, `:inbox/drained`, `:outbox/message`,
`:watch/fired`, `:watch/gated`, `:watch/observed`. Existing topics reused.

A workflow or watch **wakes** by draining the inbox: before a run, pull
`:pending` messages addressed to it, mark `:drained`, fold them into the run's
`:input`. `bus/pause!` already gates fan-out; inbox drains queue-while-paused and
drain-on-resume, so a pause never loses a message.

### 2. The router (small model routes IO)

The router is *itself a workflow* (bounded, gated, resumable), not a privileged
thread:

```edn
{:name "router"
 :workflow {:cells {:start :router/observe :decide :router/decide
                    :enqueue :router/enqueue}
            :pipeline [:start :decide :enqueue]}
 :model :cheap}
```

- `:router/observe` — collect the outbox messages since the last tick.
- `:router/decide` — **rule-first**: deterministic routing fires before the
  model (a `:retry` outcome re-arms the same workflow; a `:done` with
  `:allow-more` enqueues a follow-up). The cheap model only fills the gaps —
  keeps it off the critical path and the router honest.
- `:router/enqueue` — validate each message against the shape (a writ law) and
  `publish! :inbox/enqueue`. A malformed message is refused, never enqueued.

This is "a smaller model routes IO to other workflows": the big model does the
work, the small model routes the *reports*.

### 3. Base loop as data, taking on evolved loops

Two loop manifests already exist; the spec unifies them under one base. Extend
`loop.edn`:

```edn
{:rules [...]
 :turn-budget 96
 :queues    ["faraday" "jolt-ui-test"]     ; taskboard scopes the drain works
 :watches   ["ci-watch" "nightly-soak"]    ; watch names this loop engages
 :outbox    {:emit true :to :router}       ; emit run-finished as messages
 :budgets   {:max-rounds 8 :max-retries 2}}
```

"Learning to take on task queues" is the **supervisor's proposer seam** evolving
these: it proposes a rewrite (add a `:queues` entry, raise a budget, add a
watch), `promote-loop!` validates + soaks it (N runs over a fresh server,
harness predicate) and promotes or rolls back via the ledger pointer
`loop/active`. Every attempt lands in `supervisor_runs`. The soak harness
predicate extends to count **tasks-completed** (queue work), not just `:done`.

### 4. Watches (waking)

A watch is a manifest under `.faraday/watches/<name>.edn`:

```edn
{:name "ci-watch"
 :trigger   {:type :timer :interval-secs 300}   ; or {:type :bus :topic :file/changed}
 :queue     {:capacity 256 :coalesce-key [:to :kind]}
 :batch     {:interval-secs 30}
 :gate      {:cmd "make -q spec"}              ; or {:writ faraday.feedback-spec}
 :observe   {:workflow "taskboard-drain"}      ; or {:prompt "..."} for one chat turn
 :chain     [{:to "nightly-soak" :on :observed}]}
```

The wake path, in plain language:

1. a **timer cell** (mycelium) publishes `:watch/fired {:name ...}` on cadence;
2. the watch's **gate** runs (shell check via `run_shell`, or a writ check); a
   failure publishes `:watch/gated` and sleeps — no turn is spent;
3. on pass, **observe**: one bounded run (`run-bounded`) of the named workflow
   (or one chat turn for `:prompt`), publishing `:watch/observed`;
4. **chain**: if `:on :observed` matches, enqueue a message to the next watch's
   inbox.

Sleep is the default: no trigger, no turn. Wake is a bus event + a gate.

### 5. Feedback loop via writ and tbd

The reward/quash loop is already half-built and *pure* — `judge-chain` is a
function, `watch!` is the live subscriber, `overseer.edn` is a workflow. What's
missing is that it is not yet **specified**. Spec it the faraday way:

- **writ spec** `faraday.feedback-spec` over `judge-chain`. State the laws
  *unconditionally* (a hypothesis the generator can't reach is vacuous):
  - reward-iff-improved: a generation is rewarded exactly when its
    tokens-per-call improved on its predecessor, by the delta;
  - quash-iff-regressed: a generation is quashed exactly when it regressed, or
    was rolled back (quashed by 1);
  - no-double-count: a generation is never both rewarded and quashed.
- **tbd triangulation**: `spec/feedback.feature` — *Given a sealed generation
  that improved / When the feedback loop judges / Then it is rewarded by the
  delta* — tagged `@covered-by-writ` + `@covered-by-test`. The graph gate checks
  structure, writ checks behavior, the deftest pins the run.
- **react** emits `:feedback/rewarded` / `:feedback/quashed`; the router reads
  those, so a rewarded generation's loop traits are preferred in the next
  proposal. The loop closes: seal → judge → reward → propose → soak → promote.

Generalize the metric from tokens-per-call to a **vector**
`{:tokens-per-call :tasks-completed-per-turn :queue-depth-delta}`; judge on a
weighted sum so the loop rewards work that *finishes*, not just talks less.

### 6. Live workflow observability (the capstone)

The end goal: **see the system run live** in the console and TUI — data types
flowing, things moving, functions calling. The bus is already the event seam and
otel already emits `tool.*` spans; the work is a *live projection*:

- **Event stream projection** — subscribe to the bus (`:all`, or the workflow /
  watch / feedback topics) and project events + otel spans into a live view
  model. This is the observability seam both surfaces render.
- **Console (web) live view** — runs arriving, cells lighting up, data types
  flowing between cells. `faraday serve` / console already has a `:workflows`
  row via `track-workflow!`; extend it to a live stream.
- **TUI live widget** — render the same stream in the terminal (glimmer-tui),
  so `faraday chat` shows workflows moving as they run.
- **Function-call view** — tool/cell invocations as they happen, from otel spans
  (`tool.*`) + bus `:cell/invoked`.
- **Data-type flow view** — payload schemas moving between cells, from manifest
  `:schema` + the run trace.
- **Wire the scheduler in** — show waking (`:watch/fired`), routing
  (`:outbox/message`), and reward (`:feedback/rewarded`) events live, so the
  whole system is visible, not just workflows.

## Triangulation plan (tbd + writ + deftest)

| Piece | writ spec | tbd feature | deftest |
|---|---|---|---|
| judge-chain (feedback) | `faraday.feedback-spec` | `spec/feedback.feature` | `seal_core_test` |
| message shape | `faraday.message-spec` | `spec/inbox.feature` | `inbox_test` |
| drain decisions | (already: `workflow_tools.feature`) | — | `workflow_tools_test` |
| message routing | `faraday.router-spec` | `spec/router.feature` | `router_test` |
| watch gate/observe | `faraday.watch-spec` | `spec/watch.feature` | `watch_test` |
| live projection | `faraday.observability-spec` | `spec/observability.feature` | `observability_test` |

Each row is a machine-checkable triangle: the graph gate refuses a malformed
manifest, the writ law refuses a wrong judgment, the deftest pins the run.

## Implementation slices (smallest first)

1. **Durable inbox + outbox topics.** `inbox` table, `:inbox/enqueue` bridge,
   `:outbox/message`, message shape + writ law. `workflow_run` drains the inbox
   before a run (the wake path). Bounded, bus-bridged, no new runtime.
2. **Watches + timer cell.** `.faraday/watches/*.edn`, a mycelium timer cell
   publishing `:watch/fired`, gate, observe (`run-bounded`), chain as outbox
   message.
3. **Router workflow.** the cheap-model workflow above, rule-first, writ-gated
   enqueue. This is where "a smaller model routes IO" lands.
4. **Loop schema + supervisor evolution.** extend `loop.edn`
   (`:queues`/`:watches`/`:outbox`), point the supervisor's proposer at them,
   extend the soak harness to count tasks-completed.
5. **Feedback loop via writ/tbd.** `faraday.feedback-spec` over `judge-chain`,
   `spec/feedback.feature`, metrics vector, router reads rewards.
6. **Live observability.** the event-stream projection, console + TUI live
   views, function-call and data-type flow views. The capstone.

## Open questions / improvements

- **Metric weighting.** tokens-per-call vs tasks-completed vs queue-depth —
  weighted sum (simple) or Pareto (honest, harder to reward). Start weighted.
- **Router cost.** rule-first keeps the cheap model off the critical path;
  consider a *tiny* model (or even a lookup) before any chat model.
- **Gate as writ spec.** a watch gate can be a writ behaviour spec — and writ
  already returns `:ok false "no implementation yet"` for a spec whose code
  doesn't exist, so "gate written, gate not wired" is machine-checkable.
- **Backpressure policy.** coalesce-by-key is the default; a `:drop-oldest`
  escape hatch for high-frequency triggers.
- **Trace binding.** the message's `:cause` links it to the otel span of the run
  that produced it — every wake is explainable.
- **Pause semantics.** `bus/pause!` gates live fan-out; inbox drains should
  queue-while-paused and drain-on-resume, so a pause never loses a message.
