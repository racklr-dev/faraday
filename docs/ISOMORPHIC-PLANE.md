# One plane, many renderers

The web console and the terminal chat are two disconnected applications that
happen to share a repo. The console renders a rotating demo; the TUI drives the
real harness. This plan fixes that — and the fix is mostly *finishing what the
repo already declared*, not inventing new architecture.

## 0. What the repo already intends

Read together, README.md, PLAN.md, docs/UX-PLAN.md, console/README.md and
`harness/src/faraday/harness/commands.clj` already describe the target:

- README: *"shows the whole plane live in a browser, a tui, or in a shared
  ledger"* — three renderers over one plane, stated as the product.
- console/README: the console *"serves a live SSE board (plane stats, gate
  decisions, runs, calls, threads, sandboxes) with reactive, id-part-diffed
  Datastar views"*, built on glimmer-datastar, and *"the dashboard is a peer of
  the plane, not a client, so the budget/policy gate stays authoritative."*
  That is the SSE answer, already chosen.
- commands.clj: *"A command is data... Keeping the registry data (no closures)
  means the matcher, resolver and picker are pure and testable"*, and
  `:headless?` commands *"also answer outside the terminal shell (web console,
  chat room, eval) — the same contract nodecode keeps for its built-ins."*
  The verb table already names the web console as a consumer.
- headless.clj: *"It is the SAME loop the terminal uses... minus the terminal,
  so a work order can be run as data."*
- UX-PLAN Phase 3.2: *"Headless parity: every command answers outside the
  terminal"* — the isomorphism requirement, already written down.
- PLAN.md L1: the loop is an EDN manifest, content-addressed and
  contract-validated. Loop-as-data is a lemma, not an aspiration.

So the work is not a new architecture. It is removing the two things standing
between faraday and its own stated design: the demo in `console/main.clj`, and
the second loop PLAN.md §3 calls out.

## 1. The principle: data, then a transform

Everything in jolt is data, so the backend never knows which UI is watching.

```
        commands (verbs, data)          projections (view models, data)
             |                                    |
   +---------+---------+                  +-------+-------+
   |         |         |                  |       |       |
 glimmer   datastar    cli             glimmer  datastar   json
  -tui      + SSE     (headless)        -tui     + SSE     (contracts)
```

- A **command** is data in, data out: (state, intent) -> new state + events.
- A **projection** is a pure function of the event log -> a view model.
- A **renderer adapter** is a pure function of the view model -> that library's
  widget vocabulary: glimmer-tui hiccup for the terminal, Datastar's
  id-part-diffed attributes for the browser, plain maps for the CLI and the
  contracts schema.

Swapping a UI library is then swapping an adapter — a module that imports the
projections and emits that library's shapes. Nothing on the data side changes,
because nothing on the data side knows a UI exists. This is the same discipline
commands.clj already applies to slash commands: keep the registry data, let the
shell map ids to behaviour.

The contract for an adapter is one function, total over the view model:

```clojure
(ann render [View -> Widgets])   ; glimmer hiccup
(ann render [View -> Parts])     ; datastar id/attr patches
(ann render [View -> Edn])       ; cli / contracts
```

## 2. The single verb table

`harness/src/faraday/harness/commands.clj` already is it. It carries `:kind`
(:action / :dialog / :input), `:action-id` / `:sheet-id`, and `:headless?`. The
plan does not add a second registry; it:

1. extends the registry until every capability the plane has is a command —
   policy, workloads, sessions, sandbox pool, budget;
2. makes `:headless?` a *checked* property, not a comment: a command whose
   action-id has no headless implementation fails the gate, so a capability can
   never exist in the terminal only;
3. keeps one id -> behaviour map per surface, each a thin table over the same
   ids. The TUI's map and the console's map are data too, and a test can assert
   they cover the same ids.

## 3. The depth: the loops are already unified (verified 2026-12-12)

PLAN.md §3 says faraday has two loops and both are half a loop. That is stale.
Verified against the tree:

- `agent/src/faraday/agent/turn.clj` is the one interpreter — *"the one loop
  skeleton: a pure decision over (loop-state, action) that returns a transition
  map"* — and its own docstring names `run-turn!` as *"the third consumer the
  refactor is moving toward"*.
- `harness/src/faraday/harness/turn.clj` **already requires it and calls
  `turn/interpret`** (line 505), and builds a `{v 2, loop-id "chat-turn"}`
  manifest — so §9 Loop Manifest v2 is in use, not aspirational.
- §7 Stream Event is implemented as `faraday.harness.stream` (`event`,
  `thinking-chunk`, `answer-chunk`, `text-chunk`, `completion`,
  `tool-call-event`, `error-event`, `delta-events`, `fold-event`, `fold-entry`),
  and the contract map already lists `faraday-console` as a consumer.

So W1 is not "unify the loops". What was missing is the contract layer the
surfaces render — now declared as §10 Board View (`board`, `plane-view`,
`sandbox-view`, `call-view`, `workflow-view`), each mirroring a projection
faraday already has. The remaining work is the adapters and the surfaces on top.

What PLAN.md §3 got right still stands: the two loops differ in *budgeting* —
`agent/` folds by entry count while the token math sits in
`calculus/budget.clj` feeding only the footer. That is a calibration gap, not a
structural split, and it does not block the surfaces.

## 3b. The parts, and where each belongs

The surfaces are the gap, not the loop. Each part below already exists; what is
missing is a surface that can reach it.

Any surface work built on top of two loops inherits the split: the browser would
show one loop's events and the terminal another's. So the spine work is not only
"extract a plane module" — it is **one loop**, compiled from the manifest, with
the terminal and the browser both rendering its events. That is what makes the
projections identical rather than merely similar.

The parts, and where each belongs:

| part | module | surface work |
|---|---|---|
| budget admission, Cedar authorization, sandbox runs | `core/` | one gate decision point (L7) with a why trace, rendered on both |
| the loop | `agent/` + `harness/run-turn!` | unify (above) |
| the ledger | `ledger/` | the event log both projections read |
| sessions, yield, memory | `thread/`, `memory/` | chat on the web: history, send, steer, interrupt, fork |
| warm sandbox pool | `pool/` | pool view + start/stop, both surfaces |
| workloads / automations | `agent/mycelium`, `board/runtime` | `list-workflows`/`track-workflow!` exist; add start/stop/retry/schedule and a run view |
| policy | `core/`, `agent/policy` | one surface among many — list/set/delete, validated by `jolt.cedar` before committing |
| hooks / gate lattice | harness DB | L8 verdicts recorded, shown on both |

## 4. Workstreams

### W1 — one loop, one event log (the spine)
Unify the two loops behind the manifest compiler. Every turn appends to the
ledger; every surface projects from it. Nothing else can be isomorphic until
this is true, because today the two surfaces would be describing different
events.

### W2 — the renderer adapters
`faraday.render.glimmer` and `faraday.render.datastar`: view model -> widget
vocabulary, pure and total. The console's demo (`scenarios`, `start-demo!`) is
deleted and replaced by a real board over `board/runtime`, streamed over the SSE
the console README already describes.

### W3 — chat on the web
The largest capability gap. Session commands over the same ids the TUI uses,
with the turn's events streaming over SSE. A terminal turn appears in the
browser because both read the ledger, not because one told the other.

### W4 — workloads and automations
The mycelium entry point: manifests are DAGs, runs are instances, steps are
nodes with verdicts. Start/stop/retry/schedule as commands, one run view on both
surfaces. This is the Airflow/Prefect-shaped gap.

### W5 — policy, budget, pool (one piece each)
Cedar policy editing is one command family, not the project: list/set/delete,
validated before commit. Budget and pool views follow the same shape. Each is
small once W1-W2 exist.

## 5. Why the pipelines cannot desynchronise

- **One writer.** Only commands append to the ledger. A surface mutating state
  directly is a bug by construction.
- **Idempotent commands.** Content-hashed ids, the way `hook-add!` already is,
  so a double submit from two surfaces is one event.
- **Projections, not caches.** A surface holds no derived state; it re-projects
  from the log. Desync becomes impossible rather than merely unlikely.
- **One test that proves it.** Issue a command through surface A, assert the
  projection surface B renders. That test *is* the promise.
- **One test that proves the adapters are swappable.** The same view model
  rendered by two adapters must agree on content, differing only in shape.

## 6. Verification

Every workstream lands with the gates the repo already runs: a `.feature` in
`spec/`, a writ spec over the decision cores and the adapters, deftests, and
`make kondo spec check triangulate test` green before the next starts. The
500-line module rule applies to the new namespaces; the adapters are small by
construction because they only transform.

## 7. Settled, and what is still open

Settled by this pass:
- **Web rendering stays Datastar over SSE** — the console README's design, not a
  new choice.
- **Cedar is one piece**, not the focus.
- **The verb table is commands.clj**, extended and checked, not a new registry.

Settled by the operator (2026-12-12):
- **The console stays in-process** — "a peer of the gate, not a client" — so it
  can be managed by systemd or anything else that supervises a process, the way
  nodecode's gateway is. No separate web tier, no RPC hop between the plane and
  its dashboard.
- **Contracts before surfaces.** Nail the data contracts, then build the pieces.
  Done for the board: §10 Board View is declared, with an example and gate
  coverage.

Open:
1. Headless parity per command: enforce it in the gate (a command with no
   headless implementation fails), or report it as a coverage gap first?
2. W2's first adapter: glimmer-tui or Datastar? Both render §10; doing one first
   proves the adapter shape before the second is written.
