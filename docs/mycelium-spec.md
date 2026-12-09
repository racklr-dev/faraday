# mycelium → faraday: feature spec (draft v4)

Goal: let the agent harness express **tool-call graphs** declaratively as
mycelium workflows — schema'd cells wired by dispatch predicates, with typed
fork-join, a resilience ladder, and compile-time cross-workflow checks — by
*composing faraday's existing seams into a graph*, not by building a parallel
substrate.

mycelium is pure Clojure and **runs on jolt directly** — consumed as a git dep
(like faraday's own fanout/ledger/contracts submodules), no sidecar. VALIDATED
2026-12-07: `run-workflow` computed a two-cell pipeline on jolt v0.8.28 with
only two shims added — `jolt-lang/time` (provides `java.time` via `:jolt/provides`,
RFC 0014) and the vendored `clojure.spec.gen.alpha` + `org.clojure/test.check`.
The ONE JVM-only dependency (resilience4j) lives solely in `mycelium/resilience.clj`,
off the `run-workflow` critical path, so per-cell resilience is realized against
faraday's own `model-agent` ladder instead. Proven in faraday's own project:
the Band-A acceptance gate (`spec/mycelium.feature`, landed 4e04401) and the
dispatch bridge `faraday.mycelium/route` (D4/D6/D7, landed 6574af4, writ-proven
in `mycelium_spec.clj`).

## The one-line thesis

Mycelium gives faraday the *data/workflow* graph; faraday already has the
*process/supervision* graph (warm KVM microVMs, scheduler fanout, the
escalation ladder, an append-only ledger, and a self-modification safety
loop). They compose at one seam: faraday's substrate is exposed to mycelium
as **resources** (injected, never acquired).

## Faraday substrate map (what mycelium composes — not rebuilds)

| concern | faraday's real seam | what mycelium adds |
|---|---|---|
| typed schemas | `contracts/src/faraday/contracts.clj` (`field`, `schema`, `register!`, `decode`/`encode`) | cell input/output *are* contracts |
| policy / the loop-free DSL | `agent/src/faraday/policy.clj` — `ops` (op vocabulary) + `check-form` (static checker) + `eval-form` (pure interpreter) + `hook-specs`/`check-policy`/`compile-hook` + `default-rules`/`author-policy` | policy as a dispatch predicate *on an edge* — and it is **already** the predicate interpreter |
| tool surface | `harness/src/faraday/harness/tools.clj` (`tool-specs`), `.../exec.clj` (`host-exec`, `sandbox-preflight!`) | each tool is a schema'd cell |
| turn loop | `agent/src/faraday/agent/turn.clj` (`interpret` — already a *pure* transition fn over `(loop-state, action)`) | a `:run-workflow` tool the loop invokes; later, the manifest *is* the loop |
| model / ladder | `agent/src/faraday/agent/model.clj` (`model-agent`, `default-escalation-ladder`, `valid-action?`) | per-cell retry/breaker reusing the ladder |
| fanout | `agent/src/faraday/agent/scheduler.clj` (`new-scheduler`, `launch!`, `deliver!`, `observe` — already threads a `manifest` + `spec`) | typed fork-join over the same snapshot |
| yield / resume | `agent/src/faraday/agent/yield.clj` (`checkpoint!`, `restore-continuation`, `start!`, `step!`, `resume!`, `resume-children!`; `hibernate-sandbox!` is private) | a parked workflow *is* a checkpoint |
| ledger | `ledger/src/faraday/ledger.clj` (`new-ledger`, `append!`, `pointer`, `put-pointer!`) | every predicate edge carries its content hash for the honesty invariant |
| console (read-model) | `console/src/faraday/console/board.clj` (one glimmer ratom, `sample!` poll + `record-run!`/`record-fault!` push) over `runtime.clj` read adapters; two renderers (`views.clj` Datastar/HTML, `views/glimmer.clj` glimmer-tui) sharing one `nav-items` vocabulary | a workflow is a first-class observable in that model (UC10) |
| self-modification | `eval_self` *tool* (`harness/tools.clj`) guarded by `harness/src/faraday/harness/self.clj` (`validate-harness!`, `checkpoint!`, `list-epochs`, improvement notes, `quench-note`) | mycelium narrows *what* is redefined to the manifest |

Note the four canary invariants `self.clj` already guards —
`(count tool-specs)`, `(count commands)`, `(resolve host-exec)`,
`(resolve 'faraday.agent.mw/compile-step-fn)` — these are exactly the seams mycelium touches,
so a mycelium change that breaks faraday trips the existing canary.

## Scope

**Full ladder** — all eleven use cases are in scope, landed in three bands.

## Decisions

D1. **Scope** — full ladder (UC1–UC11); keystone pair UC2+UC5 first.
D2. **Graph representation** — an **EDN manifest**, dumped from the live loop,
    compiled on the fly with `jolt watch` / `jolt.reload` (jolt 0.8.34). A
    manifest or cell-def edit reloads that namespace (+ dependents) while the
    program keeps running; a failed reload is reported and old code carries on.
D3. **Turn ⇄ workflow — land as a tool, not as a rewrite.** Band A adds a
    `:run-workflow` tool behind the *existing* `:tool-call` transition in
    `interpret`: no change to `interpret` or `model-agent`. The end-state
    ("the workflow *is* the turn") is the same D2 manifest evaluated as the
    loop's transition graph — gated behind Band A proving the seam. A cell may
    be (or spawn) a sub-workflow, so the graph is recursive either way.
D4. **Dispatch predicate serialization** — a predicate is one of **fasl /
    jimg / data**, dispatched by an explicit **mimetype**; every predicate
    carries a content hash regardless of mime. The "typed narrow waist" is two
    seams already in-tree, not one: faraday's `contracts` (`field`/`schema`/
    `decode`/`encode`) type the edge *payload* (a cell's input/output), and
    faraday's `policy` DSL (`ops` + `check-form`) types the edge *predicate* —
    so a `data` edge is a contract-typed value gated by an `ops`-typed form.
D5. **Manifest shape — reference by symbol, validated by self.clj.** Cells are
    `defmethod cell/cell-spec :id` in ordinary namespaces; the EDN manifest
    wires them by `:id` keyword. Evolving = rewiring the manifest (stable
    data), while `jolt watch` reloads handler defs (code). The safety loop is
    faraday's existing `self.clj` — `validate-harness!` (canary), `checkpoint!`
    (epoch rollback), improvement notes + `quench-note` (learning) — extended
    with one workflow canary. mycelium's contribution is *narrowing* the
    redefinable surface from "any function" (raw `eval_self`) to "the manifest
    + cell specs."
D6. **Mimetype set — exactly `{data, fasl, jimg}`.** No fourth: a
    content-addressed ref is a *property* of every predicate, not another
    representation.
D7. **Predicate interpreter — already in-tree; reuse, don't rebuild.**
    `data` predicates run through `faraday.policy`'s existing loop-free DSL:
    `ops` is the fixed op vocabulary, `check-form` statically rejects any form
    outside it, `eval-form` interprets a checked form against a typed env.
    mycelium's `data` mime *is* this DSL (extended only if an edge needs an op
    the vocabulary lacks); there is no second interpreter, so the dispatch
    bridge stays fully writ-checkable against the one evaluator faraday already
    proves policies over.
D8. **One widget vocabulary, two surfaces (the TUI/console meld).** The
    terminal (`console/tui.clj` → `views/glimmer.clj`) renders glimmer widgets
    (`:vbox`/`:hbox`/`:label`/`:frame`/`:scroll`/`:button`/`:entry`); the
    browser (`console/handler.clj` → `views.clj`) renders HTML tags
    (`:div`/`:table`/`:pre`/`:span`/`:h2`). They already share one board ratom
    + read adapters; only the render vocabulary diverges. mycelium converges
    them by making glimmer widgets the single vocabulary and extending
    `glimmer-datastar`'s HTML renderer to map those widgets to HTML for the
    browser — one view tree, two targets, so a workflow display lands in both
    at once. (Interaction stays backend-native: `:on-click` closure in TUI,
    `:data-on:click` string + SSE `@get` in browser.)

## Cut order (two parallel tracks)

The work is **two tracks** that meet in the console board, not one ladder:

**Track 1 — the graph** (UC1–UC10), three bands:

| band | use cases | why now |
|---|---|---|
| A — land the seam | UC2 (workflow as a tool) + UC5 (sandbox cell) | proves resource→cell→graph end-to-end behind the existing `:tool-call` seam |
| B — make it safe to rewrite itself | UC6 (policy-as-predicate) → UC4 (ladder on cells) → UC3 (fork-join) | UC6 routes faraday's existing `policy` loop-free DSL through predicate edges; UC4 reuses `model-agent`'s ladder; UC3 reuses `scheduler` fanout (which already threads `manifest`+`spec`) |
| C — breadth + harden | UC1 (tools→cells, incremental) → UC7 (compile) → UC8 (persist/resume) → UC9 (reassignment briefs) → UC10 (console observable) | UC1 is the biggest surface, done as each UC needs its cells, then a sweep; UC7–9 harden the now-proven graph; UC10 lands once the cells/graph exist to observe |

**Track 2 — the TUI/console meld** (UC11), independent of Track 1's bands:

| step | what | why now |
|---|---|---|
| M1 | glimmer widget→HTML mapping in `glimmer-datastar` (pure fn, writ-checkable) | the only new surface; does not depend on mycelium at all |
| M2 | `views.glimmer.clj` becomes *the* view tree; `views.clj` shrinks to nothing | one section written once, rendered by TUI + browser |
| M3 | emacs-style view switching in the TUI (separate views, instant switch) | terminal is display-bounded, not 80-col; views are buffers, not a fluid grid |

Track 2 starts now, in parallel with Track 1 Band A: the widget→HTML mapping is
pure and provable in isolation, and the meld pays for itself the moment the
first workflow display (UC10) needs to land in two surfaces.

## Predicate algebra (D4/D7, the `data` mime) — reuses faraday.policy

A `data` predicate is a `faraday.policy` form: an EDN tree over the fixed
`ops` vocabulary, statically rejected by `check-form`, interpreted by
`eval-form`. The existing op set already covers routing/policy/egress:

```
ops  := :if :and :or :not
      | :< :<= :> :>= := :not=
      | :+ :- :* :/ :min :max :abs
      | :nil? :number? :pos? :neg? :zero?
      | :get          ; a read of one typed hook-state key

form := literal | keyword | [op form ...]   ; a bare keyword is a literal
```

A keyword not in `ops` is a read of typed state (checked against the
`hook-specs` state-key set); there is no loop, def, I/O, or mutation — which
is exactly why `faraday.policy` can already *prove* rules over it (P3).
mycelium extends the vocabulary only if an edge predicate needs an op that is
not there (e.g. `:match` for a regex gate), and every such extension is itself
a `check-form`-rejected `ops` entry — so the "typed narrow waist" and the
predicate evaluator are one and the same seam, not two.

`fasl` predicates are named fns (a var, `jolt watch`-reloaded); `jimg`
predicates are `jolt.image/dump!`-serialized closures (portable, stateful).

## Use cases

### UC1 — Tool calls as cells
Today: flat `tool-specs` (`harness/src/faraday/harness/tools.clj`) + ad-hoc arg
parsing in the exec dispatch (`.../exec.clj`). Each tool has a loose
`:parameters` JSON schema.
Mycelium: every tool (grep, outline, read_file, host-exec, sandbox-exec)
becomes a cell whose input/output are `contracts` schemas; the exec dispatch
becomes the handler. Compile-time input validation replaces ad-hoc arg checks.
- writ: arg→request *shaping* is pure (`cell-input->sandbox-request`) —
  **LANDED**: `faraday.mycelium/cell-input->sandbox-request` validates a
  sandbox-bound tool cell's raw `:args` against the sandbox-request contract
  and emits the canonical request `{:v 1 :argv [..] :image .. :cpu .. :mem-mb
  ..}` (the map `request->boot-opts` + the exec layer consume), with `:v`
  pinned to 1 and `:argv` normalized to a non-empty vector of strings — the
  one invariant the exec path enforces today. A malformed input yields a
  structured `{:ok false :error {:type ..}}` (never a throw): `:non-map-args`,
  `:missing-argv`, `:non-vector-argv`, `:empty-argv`, `:non-string-argv`,
  `:bad-image`. Pure, total, JVM-free — writ-proven in `mycelium_spec.clj`
  (8 new laws, 59 → 67).
- writ: the **general** validator is pure — **LANDED**: `faraday.mycelium/
  validate-cell-input` checks a tool cell's raw `:args` against its `:parameters`
  JSON schema (the `{type object, properties {field {type t}}, required [..]}`
  shape every `tool-specs` entry already carries), returning `{:ok true}` or a
  structured `{:ok false :error {:type ..}}` on the first failure: `:non-map-args`,
  `:missing-required`, `:type-mismatch`, `:bad-item` (an array element failing
  its `:items` type); field names normalize across keyword/string key forms and
  `:field` is emitted as a string. Pure, total, JVM-free — writ-proven in
  `mycelium_spec.clj` (8 new laws); wired into the exec `dispatch` so the DB
  tools (board/task_*/scope/hook) reject a malformed call with a structured
  error instead of a nil-deref on `(:title args)`/`(:id args)` (deftested in
  `tools_test.clj`).
- gherkin/deftest: the real seam — **LANDED**: `faraday.harness.exec/host-exec`
  now delegates its inline `(vector? argv)` check to the shaper (its error
  message carries the structured `:type`); the existing `sandbox_functional_test`
  host-exec section (echo/nonzero/unknown-tool/empty-argv) still passes, and
  `mycelium_sandbox_test.clj` (registered in the Makefile test target) proves the
  pure shaper's shape + refusal + totality on the JVM. The `tools→cells` *sweep*
  is also **LANDED**: `faraday.harness.tools/validate-tool-args` (the per-tool
  schema lookup → `validate-cell-input` gate) refactored out of `dispatch`; the
  chat exec router gates read_file/edit_file/write_file/grep/outline through it
  (a malformed file-tool call now errors structured instead of nil-derefing);
  and `sandbox-exec-factory` mirrors the argv invariant inline (a leaf module,
  so it cannot require the agent's mycelium ns) — proven in `tools_test.clj`.

### UC2 — A turn as a workflow (landed as a tool)
Band A: a `:run-workflow` tool — `{:name :run-workflow :args {:manifest m
:input x}}` — runs a mycelium graph through the existing `:tool-call`
transition in `interpret` (no change to the turn loop or `model-agent`).
Handlers compute data, the graph decides where it goes. End-state (post-A):
the manifest *is* the loop, evaluated where `interpret`'s cond now lives.
- writ: the **dispatch bridge** `(route data [pred result-key]...) ->
  result-key` — single-arity fold over a typed (Vec Any) of [pred result]
  pairs — plus the `faraday.policy` interpreter (`check-form`/`eval-form`,
  D7). Both structural descent → writ-checkable.
- gherkin: a real turn drives the `:run-workflow` tool against a fake model +
  fake sandbox.

### UC3 — Fork-join parallel tool calls
grep + outline + read_file (and N sandbox execs) run concurrently on the same
input snapshot via a join node `:strategy :parallel`, results merged
deterministically. Reuses `faraday.agent.scheduler` (which already threads a
`manifest` + `spec` per thread); gives it typed fork-join + the
same-input-snapshot guarantee.
- writ: the **merge fn** (N results → one, deterministic) is pure —
  **LANDED**: `faraday.mycelium/merge-parallel` folds a vector of parallel
  member outcomes (each `{:name k :result v :status :ok|:error}` — the
  join-node member shape) into `{:results {k v} :errors [{:name k :error m}]}`,
  keying successes by member `:name` and sorting errors by name, so the merge is
  identical no matter which member finished first; writ-proven in
  `mycelium_spec.clj` (37 laws).
- gherkin/deftest: the concurrency itself (scheduler) is impure → gherkin against
  fakes — **LANDED**: the scheduler fanout tree is proven separately in
  `scheduler_fanout_test.clj` (warm VM pool); `mycelium_fork_join_test.clj`
  (registered in the Makefile test target) proves the same-input-snapshot
  guarantee (three step-fn lanes each read the same `:x` snapshot) and that
  `merge-parallel` folds the parent's `:subagent-results` into one name-keyed map.

### UC4 — Resilience ladder on tool calls
Per-cell retry / circuit-breaker / timeout, reusing `model-agent`'s
escalation ladder (`default-escalation-ladder`, repair→escalate→
circuit-break via the `breaker` atom). A flaky cell (e.g. sandbox VM crash)
is retried, then circuit-broken; the open circuit yields a reassignment brief
instead of spinning the loop.
- writ: the **error classifier** (error → {:type :timeout|:circuit-open|...}) is pure —
  **LANDED**: `faraday.mycelium/classify-error` (+ `retryable-error?` + the pure
  `step-breaker` transition) classify faraday's own error shapes (model-agent's
  `{:done {:error :circuit-open|:step-invalid}}`, the scheduler/agent timeout
  maps/keywords, a thrown Throwable by message text) into `resilience-types`
  `#{:timeout :step-invalid :circuit-open :fatal :unknown}`; writ-proven in
  `mycelium_spec.clj` (31 laws).
- gherkin: the retry/breaker state machine → deftest + feature — **LANDED**: the
  impure wrapper `faraday.mycelium.resilience/with-resilience` reuses model-agent's
  repair→escalate→circuit-break shape over a `{:failures n :open? b}` breaker atom
  (default `:max-attempts` = the repair rung's `:attempts` in
  `default-escalation-ladder`); a retryable error retries, a fatal error breaks the
  circuit at `:breaker-threshold`, and an open circuit returns a reassignment brief
  `{:error :circuit-open :brief ..}` (UC9) instead of spinning. Deftest
  `mycelium_resilience_test.clj` (registered in the Makefile test target) proves
  retry-to-success, fatal→escalate→break, and the open-circuit brief.

### UC5 — Sandbox exec as a cell
The warm-VM pool (ensemble) exposed as a `:sandbox` resource; `host-exec` /
`sandbox-preflight!` become cells. Schema'd input (argv/code/image), schema'd
output (exit-code/stdout/stderr). Supervisor recycle = outer safety net;
breaker = inner policy.
- writ: `cell-input->boot-opts` (generalizing the existing request→boot-opts
  shaper) is pure — **LANDED**: `faraday.mycelium/cell-input->boot-opts` maps a
  sandbox cell's shaped request (`cell-input->sandbox-request`'s `:request`) to
  the boot opts a pool acquires against (the pure core of
  `faraday.ensemble/request->boot-opts`): `:cpu`→`:cpus`, `:mem-mb`→`:memory-mib`,
  `:image` passes through (a blank/nil/non-string image is dropped, the pool
  default applies), `:mounts` validate into `{:host :guest :tag :readonly?}` via
  the pure `mount->boot` (the total generalization of `req-mount->boot`: a mount
  without a non-empty `:tag` is refused as `:bad-mount` with its `:index`, never
  thrown). Returns `{:ok true :boot-opts {..}}` or a structured
  `{:ok false :error {:type ..}}` (`:non-map-request`, `:non-vector-mounts`,
  `:bad-mount`). Pure, total, JVM-free (no `System`/env, no default-image
  fallback — the caller merges pool-opts over the result); writ-proven in
  `mycelium_spec.clj` (6 new laws), deftested in `mycelium_sandbox_test.clj`
  (7 new checks).
- gherkin: workflow → cell → pool acquire → exec → report, against the fake pool.

### UC6 — Policy/egress as dispatch predicates
faraday has **three** policy seams, and this UC names them apart (the v4 draft
conflated them):

1. `faraday.policy` — the loop-free EDN DSL (`ops`/`check-form`/`eval-form`/
   `hook-specs`/`check-policy`) that self-tunes **compaction/output-truncation**
   (P2/P3). This is the *vocabulary* mycelium's `data` predicate borrows (D7).
2. `faraday.core` **Cedar** (`decide`/`authorize`/`gate`) — the **sandbox
   admission/egress gate**, the one the console's Policy/Gate/Egress tabs and
   `dry-run` actually render.
3. `faraday.agent.mw` — `wrap-permission`/`rule-decide` (one `:allow?`/`:why`
   decision point per action) + `predicate-verdict`/`command-verdict`/
   `make-fire!` (the hook verdict lattice `{:verdict :pass|:fail|:nudge|:block}`).

mycelium's dispatch predicate on a graph edge is #3 (the verdict lattice) with
#1 (the `ops` DSL) as its `data` vocabulary; #2 (Cedar) stays the *terminal*
gate on the sandbox cell — a workflow edge that wants to gate a sandbox run
delegates to Cedar, it does not replace it.
- writ: predicate *composition* (`:and`/`:or`/`:not` over `predicate-verdict`
  results) is pure — **LANDED**: `faraday.mycelium` now carries the verdict
  lattice (`coerce-verdict`/`verdict-holds?`/`verdict-not`/`combine-verdicts`)
  + a verdict-aware `eval-verdict`/`route-verdict`, writ-proven in
  `mycelium_spec.clj` (20 laws). A `:fasl` predicate returning
  `{:verdict :block}` no longer fires its edge; `route-verdict` distinguishes a
  hard deny (`:block` → UC9's reassignment brief) from a silent no-match (`:fail`).
- gherkin: a real verdict on a real edge crossing, against fakes — **LANDED**
  (deftest `mycelium_verdict_test.clj` proves `coerce-verdict` agrees with
  `faraday.agent.mw/predicate-verdict` on the lattice, differing only at the
  un-evaluable case: guardrail `:skip` vs dispatch `:fail`).

### UC7 — Cross-workflow compile (system.clj)
Across many workflows/turns, mycelium's `compile-system` detects shared cells,
schema conflicts, resources-needed, and emits a DOT graph — a compile-time
version of faraday's honesty invariant (`./SCHEMA.md`).
- writ: schema-conflict detection over a typed manifest map is pure —
  **LANDED**: `faraday.mycelium/schema-conflicts` + the pure `compile-system`
  (structured `{:routes :shared-cells :resources-needed :schema-conflicts}`,
  total and JVM-free, mirroring the upstream `mycelium.system/compile-system`)
  + `system->dot` (digraph string). A cell used by 2+ routes with 2+ distinct
  schemas is a conflict; shared cells + the resource union are aggregated;
  keywords render as bare names (`:search` → `search`) in the DOT. Writ-proven
  in `mycelium_spec.clj` (8 new laws).
- gherkin: compile-system on a real multi-route manifest — **LANDED**: deftest
  `mycelium_compile_test.clj` (registered in the Makefile test target) drives a
  three-route system (a shared grep cell typed :str in :search but :int in
  :index → the one conflict; a shared read cell with one schema → no conflict),
  asserts shared-cells/resource-union, and checks the DOT names the shared cell
  + a cluster.

### UC8 — Persist/resume ↔ yield/passivate
mycelium's store (halted workflow + resume) maps to `faraday.agent.yield`
(`checkpoint!` / `restore-continuation` / `resume!`) + `jolt.image/dump!`. A
waiting agent is a checkpointed workflow, not a live future.
- writ: serialize/hydrate a workflow state map is pure — **LANDED**:
  `faraday.mycelium/serialize-workflow-state` (drop the `:manifest` + fn-valued
  derived fns, keep the live data) + `hydrate-workflow-state` (re-attach the
  manifest), both total and JVM-free, writ-proven in `mycelium_spec.clj` (6 new
  laws).
- gherkin: yield → store → resume drives the real yield seam — **LANDED**:
  `mycelium_persist_test.clj` (registered in the Makefile test target)
  checkpoints a parked loop's resumable subset through
  `faraday.agent.yield/checkpoint!` → `faraday.memory` (durable SQLite) →
  `restore-continuation`, and proves `resumable` is exactly serialize's output
  over the resumable keys.

### UC9 — Reassignment briefs ↔ repair/reassign + HITL egress
mycelium's `reassignment-brief` (error + input + output) feeds the harness
repair step when a cell fails schema — the payload of the HITL egress gate
(`mw/wrap-repair`, `faraday-hitl-egress-gate`).
- writ: brief *assembly* (base-brief + error-section merge) is pure —
  **LANDED**: `faraday.mycelium/reassignment-brief` merges a base brief
  (`{:cell .. :input .. :output ..}`) with a classified error section
  (a `classify-error` result `{:type .. :reason ..}`) into one canonical
  `{:cell .. :input .. :error {:type .. :reason ..}}` shape; the error nests
  under `:error` so which cell failed stays distinct from why, and a nil/non-map
  error section degrades to `{:type :unknown :reason nil}`. Writ-proven in
  `mycelium_spec.clj` (4 new laws).
- gherkin: a failed cell → brief → HITL gate, against fakes — **LANDED**:
  `with-resilience` now delegates its brief to `reassignment-brief` (one
  canonical shape, no ad-hoc variants); `mycelium_brief_test.clj` (registered
  in the Makefile test target) proves a step-invalid cell classifies into the
  repair payload and an open circuit yields the same canonical brief.

### UC10 — Workflow as a first-class console observable
Land mycelium into the *read-model* the console already is, not into a new UI.
The console is one glimmer ratom (`faraday.console.board/board`) sampled by
`sample!` (read adapters `plane-stats`/`pool-stats`/`list-calls`/`list-sandboxes`/
`history` in `console/runtime.clj`) and pushed by `record-run!`/`record-fault!`
(run-hook callbacks); two renderers share one view vocabulary over it
(`views.clj` = Datastar/HTML, `views/glimmer.clj` = glimmer-tui; same `nav-items`
+ one section per tab). A workflow joins that model the same way a run does:
- a `list-workflows` read adapter + a `:workflows` board field;
- a **Workflows** tab = `nav-items` entry + one section in *both* renderers;
- the manifest's live state (which cell is executing, per-cell breaker
  `:open?`, the last predicate decision) sampled into the board each tick;
- every predicate crossing is already the shape of a `record-run!` gate row
  (`{:request-id :principal :decision}`), and a cell is already the shape of a
  `list-calls` call row (`{:call-id :name :display-as :status :exit-code}`) —
  so workflow events ride the existing gate/runs channels, not a new pipe.
- writ: `workflow-state->board` (manifest + live state → board field) is pure —
  **LANDED**: `faraday.mycelium/workflow-state->board` projects a manifest +
  live loop state into one `:workflows` board row (`:workflow-id`/`:name`/
  `:status`/`:cell`/`:open-circuits`/`:last-decision`/`:turns`), total and
  JVM-free, writ-proven in `mycelium_spec.clj` (4 new laws).
- gherkin/deftest: `sample!` against a fake runtime renders the tab — **LANDED**:
  `mycelium_board_test.clj` (registered in the Makefile test target) proves the
  projection with concrete exact-equality; the console read-model is wired
  (`list-workflows` + `track-workflow!` in `runtime.clj`, a `:workflows` board
  field sampled in `sample!`, a Workflows tab in `views/glimmer.clj` rendered
  by BOTH the glimmer-tui `app` and the Datastar `live-region`), so the console
  now reaches `faraday.mycelium` via a `faraday-agent` dependency (mycelium is
  a leaf over `faraday.policy`, so no heavy transitive surface).

## Console / TUI bridge (how each backend change surfaces)

The console is already a **read-model over the control plane**, not a
side-effectful renderer: one board ratom, a poll sampler, run-hook pushes,
and two renderers (terminal `tui.clj` + browser `handler.clj`) over the same
view vocabulary. The bridge principle is therefore: *mycelium surfaces by
writing into that model, never by owning a second UI.*

| backend change | console seam it writes through | what the operator sees |
|---|---|---|
| UC2 `:run-workflow` tool | `record-run!` (a workflow is a run row) + `:display-as` on the call | the workflow as one named run in Runs/Overview, not a raw manifest |
| UC3 fork-join | `list-calls` already returns `:thread-id`; the scheduler's `:children`/`:parent` tree | parallel cells as sibling calls under one thread in Agents/Threads |
| UC4 breaker | a `:workflows`/`:calls` field carrying per-cell `:breaker` `{:failures n :open? b}` | a circuit-open badge on a flaky cell instead of a silent spin |
| UC6 predicate decisions | `record-run!`'s `:gate` row (`:decision` already `allow`/`deny`/`error`) | each edge crossing as a gate decision, same as a sandbox admit today |
| UC5 sandbox cell | `:calls`/`:gate` (the sandbox cell *is* the run the console already shows) | no change — the cell renders exactly like today's `run_shell` |
| UC7 `compile-system` DOT | a new `:workflows` field (the DOT string) | the graph as a tab, or the DOT emitted next to `SCHEMA.md` |
| UC8 persist/resume | a `:workflows` `:parked`/`:hibernated` status (mirrors scheduler `stats` `:parked`/`:awaiting`) | which workflows are parked vs live |
| UC9 reassignment brief | `record-fault!`'s `:faults`/`:notice` (the brief *is* a fault row with a body) | the brief in the Faults card + topbar notice |
| UC10 (itself) | the new tab + read adapter | the manifest as a live graph/tree, first-class |
| UC11 (meld) | glimmer widgets as the one vocabulary + widget→HTML in `glimmer-datastar` | one section written once, rendered by TUI and browser |

Two renderers, one vocabulary: every mycelium board field must get a section in
*both* `views.clj` and `views/glimmer.clj` (the `nav-items` + section pattern),
so the terminal and browser consoles stay in lockstep — a canary-style check
(e.g. `(= (count faraday.console.views/nav-items) (count faraday.console.views.glimmer/nav-items))`)
can guard the pair the way `self.clj`'s existing canary-forms guard the harness.

## TUI/console meld (UC11) — one widget vocabulary, two surfaces

The convergence target is **not** to keep two trees in lockstep forever; it is
to collapse them to one, so a new display is written once. The two renderers
already share the board ratom + read adapters (the hard 80%); what diverges is
the *render vocabulary* and *interaction model*.

**Same functionality, not same pixels.** The terminal is display-bounded (a
full-width 1920×N cell, not an 80-column tty) and the browser is a fluid grid;
neither is the target. The invariant is *functional sameness*: the same tabs
and the same actions in both, each laid out to its own medium.

**Tabs in the TUI are separate views, not a strip.** Model them on how emacs
switches windows/buffers instantly (a keybound `switch-to-buffer`/window
split), not on browser-tab chrome: each view is a full terminal buffer that a
keystroke swaps in/out, with the same keybindings the browser expresses as
clicks. The `:view` ratom in `tui.clj` already *is* this — `M-n`/`M-p` (or a
`switch-view` command) reset it, and `(case @view …)` renders one section.

| | terminal (`tui.clj` → `views/glimmer.clj`) | browser (`handler.clj` → `views.clj`) |

| | terminal (`tui.clj` → `views/glimmer.clj`) | browser (`handler.clj` → `views.clj`) |
|---|---|---|
| widgets | glimmer (`:vbox` `:hbox` `:label` `:frame` `:scroll` `:button` `:entry`) | HTML (`:div` `:table` `:pre` `:span` `:h2`) |
| interaction | `:on-click` closure + local `:view` ratom | `:data-on:click` string + Datastar `$view` signal + SSE `@get` |
| delivery | in-process `ui/run` | SSE stream of HTML patches |

glimmer is already multi-backend (`glimmer-tui` terminal, `glimmer-gtk` native,
`glimmer-bui` Blender, `glimmer-cui` immediate-mode, `glimmer-datastar` HTML/SSE,
`glimmer-datastar-client` thin native client) — one component model, one
reconciler, pluggable widget sets. So the meld is:

1. **glimmer widgets become the single view vocabulary** (they already are the
   portable half; `views.clj`'s HTML tags are the outlier).
2. **extend `glimmer-datastar`'s HTML renderer** to map those widgets to HTML
   for the browser (`:vbox`→`div`, `:label`→`span`, `:frame`→`fieldset`,
   `:button`→`button`, `:scroll`→`div` w/ overflow, `:entry`→`input`) — one
   pure mapping fn, writ-checkable, the only genuinely new surface.
3. **`views.clj` shrinks to nothing** — `views/glimmer.clj` becomes *the* view
   tree, rendered by `glimmer-tui` in the terminal and by the extended
   `glimmer-datastar` in the browser.
4. **interaction stays backend-native** (a widget's `:on-click` closure in TUI
   is the same `section` fn given `:data-on:click` in the browser) — so the
   `section` functions are shared; only the click binding differs per target.

The payoff: a mycelium display (workflow tree, breaker badge, predicate
decision, reassignment brief) is written once as a glimmer `section` and lands
in both surfaces the same day. Ensemble is the *supervision* substrate mycelium
composes (UC5's sandbox cell rides `faraday.ensemble`/`fe/start-pool`); mycelium
is the *graph* the console shows — the two are orthogonal seams that meet in
the board, which is why the meld and the graph land together rather than as two
independent projects.

## Self-evolution (how this makes faraday evolve itself more easily)

faraday already self-modifies — `eval_self` redefines its own functions live,
guarded by `validate-harness!` (canary) + `checkpoint!` (epoch rollback), and
it learns via structured improvement notes that accumulate negative reward
(`quench-note`) until a bad belief is disabled. That machinery is powerful
but *broad*: the agent can redefine any function, and only the canary holds
it to account.

mycelium's contribution is **narrowing the redefinable surface** while keeping
faraday's safety loop:

- *what* evolves is the **manifest** (EDN wiring) and **cell specs** —
  linted, writ-checked, deftested — not arbitrary code;
- *how* it is validated is unchanged: a self-edit only persists when
  `validate-harness!` passes (one workflow canary added);
- *how* it is rolled back is unchanged: `checkpoint!` epoch images;
- *how* it learns is unchanged: improvement notes + quench.

So the agent's improvement loop becomes: rewrite the manifest → reload →
canary → checkpoint → observe (improvement note / quench). That is the same
loop faraday runs today, but with the blast radius of an edit shrunk from
"any function" to "the graph."

## Triangulation summary (which leg pins what)

| pure core (writ) | impure seam (deftest + gherkin) |
|---|---|
| dispatch bridge (`route`) | turn loop driving `:run-workflow` |
| `faraday.policy` `data` interpreter (`check-form`/`eval-form`, D7) | — (it is the pure core) |
| `cell-input->boot-opts` / sandbox-request shaper | VM boot + exec |
| fork-join merge | scheduler concurrency |
| error classifier | retry/breaker state machine (`model-agent` ladder) |
| policy predicate composition (`:and`/`:or`/`:not`) | `check-policy`/`compile-hook` on a real crossing |
| schema-conflict detection | `compile-system` on real manifest |
| workflow serialize/hydrate | yield → store → resume |
| reassignment-brief assembly | failed cell → HITL gate |
| `workflow-state->board` (UC10) | `sample!` + `record-run!` against a fake runtime |
| mimetype dispatch (D4/D6) | `jolt watch` reload (D2) + image dump/restore (UC8) |

## Status

**All bands and Track 2 are complete; no mycelium spec work is queued.**
Band A's three deliverables are landed in faraday's own project:

1. **acceptance gate** — `spec/mycelium.feature` → `faraday.mycelium-gate`
   (4e04401): `mycelium.core/run-workflow` computes inside faraday's `deps.edn`;
2. **dispatch bridge** — `faraday.mycelium/route` (6574af4): `[pred result-key]`
   edges fold through `faraday.policy`'s `check-form`/`eval-form` (D7, no second
   interpreter), writ-proven in `mycelium_spec.clj`;
3. **`:run-workflow` tool** — behind `interpret`'s existing `:tool-call`
   transition (D3, no change to `interpret`/`model-agent`): `mycelium` added as a
   harness dep (`racklr-dev/faraday-mycelium` `:local/root "../mycelium"`),
   `run_workflow` registered in `tool-specs` (args `{:manifest m :input x}`), and
   the chat exec dispatch invokes `tools/run-workflow` → `myc/run-workflow` on the
   manifest. Deftested in `run_workflow_test.clj` (a two-cell pipeline computes,
   a malformed manifest errors in the run_shell shape).

Band A surfaces through `record-run!`/`record-fault!` with no new UI; UC10/UC11
land in Band C. **Band B is complete** — UC6 (verdict lattice, 7b2b542), UC4
(ladder on cells, 8303ff7), UC3 (`merge-parallel` fork-join, writ-proven +
scheduler-seam `mycelium_fork_join_test.clj`). **Band C is complete** — UC7
(cross-workflow compile) is landed: `schema-conflicts` + pure `compile-system` +
`system->dot` writ-proven (8 laws) + `mycelium_compile_test.clj`; UC8
(persist/resume) is landed: `serialize-workflow-state`/`hydrate-workflow-state`
writ-proven (6 laws) + `mycelium_persist_test.clj` driving the real yield seam;
UC10 (console observable) is landed: `workflow-state->board` writ-proven (4 laws)
+ `mycelium_board_test.clj` + the Workflows tab in both renderers.
UC9 (reassignment briefs) is landed: `reassignment-brief` writ-proven (4 laws) +
`mycelium_brief_test.clj` + `with-resilience` now emits the one canonical brief.
UC1 is landed: `cell-input->sandbox-request` (arg→request shaping, writ-proven,
8 laws) + `validate-cell-input` (the general JSON-schema validator, writ-proven,
8 laws) + `host-exec` delegation + the dispatch wiring (DB tools reject malformed
args) + the `tools→cells` sweep: `faraday.harness.tools/validate-tool-args` (the
per-tool schema lookup → `validate-cell-input` gate) refactored out of
`dispatch`, and the chat exec router gates read_file/edit_file/write_file/grep/
outline through it (a malformed file-tool call now errors structured instead of
nil-derefing); `sandbox-exec-factory` mirrors the argv invariant inline (leaf
module, cannot require the agent's mycelium ns). Proven in
`mycelium_sandbox_test.clj` + `tools_test.clj`.
UC5 is landed: the writ core (`cell-input->boot-opts` + `mount->boot`, 6 laws,
`mycelium_sandbox_test.clj` 7 checks) + the gherkin impure seam — an
`ensemble.feature` scenario maps a sandbox cell's mounts + resource keys through
`request->boot-opts` (the THROWING `req-mount->boot`, now normalized so a missing
`:readonly` is `false` like the pure `mount->boot`), then acquires the fake pool
and execs. Track 2's widget→HTML mapping is landed in `glimmer-datastar`
(`widget.clj` + `html.clj`, the one-vocabulary meld).

Track 2 M2/M3 is landed: `views.glimmer.clj` is the one view tree — a single
`views` table of `[key label section-fn]` triples drives `nav-items`, `app`'s
dispatch, and `live-region`'s dispatch, so the two surfaces can never drift
(`views.clj` is gone); emacs-style view switching (alt+n/alt+p `cycle-view`) is
in. The lockstep canary is `console/test/faraday/tabs_test.clj` (nav-items ==
views keys, every view renders a real section in `app` + a `$view` gate in
`live-region`).

Band A/B/C and Track 2 are complete; no mycelium spec work is queued.
