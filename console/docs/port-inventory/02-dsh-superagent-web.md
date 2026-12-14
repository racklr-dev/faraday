## dsh-superagent-prototype — web app / server inventory

**Headline: it is not a web app or a server. It is a plugin bundle for DeepSeek Harness (DSH), and its "web app" is a React panel injected into DSH's own Web UI through a slot system.** There is no standalone HTTP server, no WebSocket, no SSE — the panel polls a loopback JSON API every 5 s, and the *chats* live in DSH Sessions that the panel links into. Everything worth porting to `faraday/console` is the **domain layer, the route table, the durable effect queue, and the panel's information discipline** — not the transport.

Repo: `/home/jm/projects/jolt/dsh-superagent-prototype`. 15,587 lines in `src/` (111 files), 14,960 in `tests/` (65 files), plus `prompts/` 438, `skills/` 26, `scripts/dsh-superagent` 250.

---

### (a) Server / transport shape

**Packaging = declarative YAML plugin patch.** `package.json` declares `"dsh": { bundle: { patch: "./cordis.patch.yml" }, client: { platform: "web", inject: [6 dsh-client-ui-* packages] } }`. `cordis.patch.yml` (193 lines) is a list of `- insert:` rows with `id`/`name`/`config`/`disabled` and `!!js` expressions for platform conditionals. It inserts three plugins (`dsh-superagent`, `…/github-watch`, `…/feishu-watch` disabled) **and defines two agent presets as plugin rows** — `dsh-superagent-worker` and `dsh-superagent-router`, each a nested `plugins:` list of shell/fs/jobs/compaction/delegation/todo/web entries with 5 s foreground-command caps. `examples/profile.cordis.patch.yml` is the profile-level counterpart.

**Server entry:** `src/index.ts` — `export const name`, `export const inject = ['agents','sessionController','sessionPersistence','workspaceRegistry','permissionPresets','tools','systemPrompt','skills','webServer','llm','subprocess']`, `apply(ctx, config)`. It builds a `Runtime`, disables DSH's auto settings page, and exposes a `restart()` callback.

**HTTP surface:** `src/app/http.ts:231-247` — `ctx.webServer.register({ kind: 'prefix', path: '/orchestrator', handler })`. Hard gate: `if (ctx.webServer.host !== '127.0.0.1') throw`. Only `/orchestrator/api/*` is served.

**Auth = same-origin + marker header, nothing else.** `sameOrigin(req, port)` requires `host ∈ {127.0.0.1:port, localhost:port}`, `x-orchestrator-request: '1'`, and `origin` undefined-or-equal; else 403. No tokens, cookies, or session store — the panel is same-origin with the host webserver, so that *is* the whole security story. Body cap 128 KiB (`readBody`), prompts route gets `4 * promptMaxChars + 4096`.

**The route table is typed and shared — the best idea here.** `src/app/api.ts` (52 lines) is a *type-only* `Api` interface keyed by route strings: `'GET state'`, `'PUT settings/:block'`, `'POST tickets/:id/retry'`, each `{ query?, body?, response }`, with `RouteParams<K>`/`Path<K>` extracting `:params` at the type level. The server implements `type Routes = { [K in keyof Api]: (input: Input<K>) => ApiResponse<K> | Promise<…> }`; the client imports only types and `caller()` rebuilds the path from the same key string. One table, two sides, zero runtime divergence. Routing is a hand-rolled matcher (`match(table, method, segments)`, `:name` segments, `decodeURIComponent` → 400 on bad escape).

**Errors → status + structured payload.** `failure(error)`: zod → 400 with `issues[]`; `SetupError` → 400 + `problem`; `UserError` → 400/404 with `code`+`values`; `SettingsConflict`/`PromptConflict` → 409; else 500. The client localizes by `code` and distinguishes *record missing* from *host unreachable* (an empty 404 means routes were unmounted during a restart).

**No push. Polling with discipline.** `usePoll` (`src/client/api.ts`) — 5 s default (`PanelProvider interval = 5000`, `src/client/provider.tsx`), ×6 backoff while `document.hidden`, requests serialized on a promise queue, `setState` skipped when the JSON is unchanged, stale responses dropped when deps change, and **restart detection**: poll at 1 s until the server goes down and answers again (30 s timeout), then bump a `restarts` counter so dependent views refetch.

**Persistence:** one SQLite file `<stateDir>/orchestrator.sqlite` via `node:sqlite` `DatabaseSync` (`src/app/store.ts:2,52,60`), directory-locked with `proper-lockfile` so a second process cannot migrate or write. Tables: `trigger`, `disposition`, `trigger_thread`, `thread`, `ticket`, `decision`, `effect`, `outbox`, `kv`. **Generated columns + indexes** for the working sets (`thread.active`, `thread.subscribed`, `ticket.open`, `ticket.active`) so a pass reads only active work. `SCHEMA_VERSION` only increases; a newer DB refuses to start; `src/app/migration.ts` (616 lines) upgrades schema 10→11 once at start. Typed KV keys in `src/kv.ts` (`record`, `family`) so every key is spelled once, grouped by owning component.

**Store-first-then-do durable effect queue** (`src/app/effects.ts`, 161 lines). A command calls `enqueue(kind, key, payload)` *inside* its transaction; execution begins only after commit (`afterCommit`). One row per kind/key; re-enqueue replaces the payload and makes it due immediately without changing queue order. Per-kind handlers with concurrency limits, ordered kinds, exponential backoff, `Later` to defer without counting a failure, `drain` on shutdown preserving pending rows, health per kind. Kinds: `assessment` (4), `launch` (free worker slots), `delivery` (4), `relay` (1, ordered), `notice` (1, ordered), `reply` (1, ordered). `src/app/passes.ts` runs one pass at a time every 2 s and on demand: due effects, then `Engine.evaluateDue`.

**Composition root:** `src/app/runtime.ts` (254 lines) — lock dir, open Store, build parts, register routes, run Setup; on ready: install Session/Executor hooks, ensure the main Session, start Policy syncs, resume interrupted Assignments, start passes and effects. `stop()` cancels turns, waits for passes/effects/agents, restores the process env, closes the Store, releases the lock. Service wrapper: `scripts/dsh-superagent` (250 lines, python3, tmux/ps/dsh); `docs/006-deployment.md` describes a dedicated DSH profile serving the panel on 127.0.0.1.

---

### (b) Client / web app

**Registration, not a page.** `src/client/index.tsx:48-58` — `inject = ['slots','locale','sessions','uiWorkspace']`; `ctx.slots.inject('main', …)` for the panel, `'sidebar.panellist'` for a sidebar icon, `'plugins.row.config'` for the Plugin Manager config view. Copy via `ctx.locale.register(NS, {zh, en})` + `ctx.locale.bind(NS)` → `t`.

**The multi-chat model — this is the part to port.** There is no chat UI of its own; chats are **DSH Sessions**, and the app owns the mapping:

- one **main Session** (`masterId`, KV `master-id`) — the router/orchestrator;
- one **Executor Session per Ticket**, id `worker-<ticketId>`, with `ticketOfSession` as the inverse (`src/executor/dsh.ts:24-26`), each with its own workspace directory under the execution root;
- `Sessions.ensure(id, cwd, title, role)` (`src/app/sessions.ts`) resolves-or-creates: workspace, role preset, role model, then **decorates** — a system-prompt section (with the composed prompt revision + mandate instructions), a skills scope rebound per prompt revision, the role's tool set via `restrict`/`guard`, `danger-full-access` permissions, and a rename to the title;
- the panel **navigates into a chat**: `openSession(id)` → `openKnownSession(ctx.sessions, id, uiWorkspace.openSession, signal)` (`src/navigation.ts`) — refresh the catalog if not ready/listed, then open it in the host workspace. Entry points: "Open master" in the header, and `SessionButton` on a Ticket and on each past Assignment (`src/client/ticket.tsx`);
- **message delivery into a chat** is `Sessions.prompt(sessionId, requestId, text, mode)` with modes `'queue' | 'steer' | { inject: label }`, deduplicated per `requestId` by `AgentDelivery` (`src/app/delivery.ts`), plus `holds()` (is it already in the Session?) and `promptedId()` (DSH's inbox message id). Relays and notices go through the durable `relay`/`notice` effects, so delivery survives a restart.

So: **multi chat = many Sessions, one per work item, stable derived ids, and a panel that links to each.** Live transcript streaming to the browser is *not* implemented — the panel shows derived state and hands you off to the host UI for the transcript.

**Views.** `src/client/route.ts`: `TABS = overview, source, trigger, eval, execution, settings`; settings groups `source, eval, execution, prompts, deployment`. Routes are a typed union `{page, id?, query?}`; `parseRoute` validates/normalizes stored routes and drops removed tabs; route + back-stack (capped at 20) + last settings group persist in `sessionStorage` under `dsh-superagent/route`. Navigation is in-memory state, not the URL bar. Pages: `overview.tsx`, `source.tsx`, `trigger.tsx` + `thread.tsx`, `eval.tsx`, `execution.tsx` + `ticket.tsx`, `settings.tsx` + `prompts.tsx` + `deployment.tsx`. Shared kits: `controls.tsx` (250 — local copies of host controls, since the bundle may not import `dsh-client-ui-primitives`), `widgets.tsx` (147 — PageHead, Section, LoadState, When, KeyValues, ClampText, MarkdownLite, SessionButton, ConfirmButton, Hint), `rows.tsx` (140 — TicketLine, ThreadLine, DecisionLine, `automatedRuns` folding), `marks.ts` (state → dot/icon/tone/label), `text.ts` (copy by key + domain-value wording), `markdown.ts`, `locales.ts` (770 — en+zh + glossary).

**Thread timeline = the closest thing to a transcript** (`src/client/thread.tsx`, 176 lines): newest-first Triggers with actor, time, clamped text, disposition tags, hand-back hints; deep-link `target` with highlight + `scrollIntoView`; `around`/`before` pagination on a `<at>|<id>` cursor; and **gap-free merging** — `gapBetween`/`mergeTimeline` detect a hole between the polled latest page and loaded older pages and fetch until contiguous. `automatedRuns` folds consecutive bot/CI messages from one sender, never folding a deep-linked target.

**Settings UX.** `draft.tsx` `draftReducer` + `useBlockDraft`, optimistic concurrency by per-block `revision` with 409 on conflict, a save bar visible only while changes exist / saving / failed, and a **save history** per block (`settings-history.ts`, `GET policy/history`). Prompts are versioned configs saved with `baseRevision`, with `preview`, defaults-changed detection ("Default updated" → *keep my text* / *use the new default*), and per-Session prompt-version binding recorded durably (`KV.sessions.prompts`, `mayRead` gates which revisions a worker may inspect).

**Overview read model** (`src/app/views/overview.ts`, 80 lines): `problems` (setup, no-source, no-allowed, source-error, executor-paused, runtime-error, eval-overdue, eval-unavailable, outgoing), `person` (tickets in a `person` stage), `executor` load + idle, `flow` (24 h received/filtered/triggers/judged/accepted/evaluating/dropped), `policyVersion`. Search (`GET search?q=`) finds Triggers by text/id/message-id/link, Threads by `#12` or a GitHub URL, Tickets by title — highlighted, capped, with a "capped" note.

**Authorization gates** (`docs/002-authorization.md`, `src/policy.ts` 242, `src/admission.ts`): `settingsPolicy(settings, scope)` returns a fresh stateless `Policy` — `version`, `paused`, `evalTimeoutMs`, `gate(trigger, thread, tickets)` → strength + basis, `revalidate(mandate)`, `admitsInferred(rules)`; plus `assessmentOutcome`, `policyEffects`, `policyVersion` (hash of rules + accept mode + Source policy parts). Strength is `explicit | inferred | not admitted`; a Mandate records policy version, scope, strength, matched rules, sender and `via ∈ {addressed, followup, admission, bot}`; revalidation runs before an ended Ticket resumes. The admission table is rows = receiving scopes × cells = listed-unaddressed / unlisted-addressed / unlisted-unaddressed. Accept mode `off | observe | auto`. `MasterAssessor` (`src/app/assessment.ts`, 282) gives the model a *bounded* context — trigger text ≤4,000 chars, ≤8 related tickets, a thread window of first-5 + 5-either-side at 400/1,200 chars, expandable stubs via `orchestrator_eval_read` — and `assessmentOutcome` demands a judgement for every enabled rule, settled direction, a matching rule and evidence of intent. `Engine` (`src/core/engine.ts`, 270) is the only writer: all methods synchronous, one transaction per command, ports enqueue external work inside the transaction and adapters perform it after commit, and callers see only a role `Pick` — `EngineForSources`, `EngineForMainSession`, `EngineForPeople`, `EngineForSettings`, `EngineForExecutor`.

Model-facing surface: 14 main-Session tools + 6 Executor tools (`src/app/tools/main.ts` 301, `executor.ts`, `tool.ts`), paged read resources (`src/app/resources.ts` 308) with 4,000/8,000-char pages and 20/50-item lists, and two agent presets. Panel-only actions with no tool equivalent: dismiss an unavailable Decision, rerun setup, refresh source labels, send an Executor-owned follow-up to Eval.

---

### (c) Plugin-shaped — droppable

| Drop | What | Lines |
|---|---|---|
| **Sources** | `src/sources/github*.ts` (5 files), `feishu*.ts` (6), `poll.ts`, `registry.ts`, `kind.ts`, `host.ts`, `admission-context.ts` — exported as `./github-watch` / `./feishu-watch`, inserted by the patch | 2,059 |
| **skills/** | `dsh-superagent-github/SKILL.md`, `dsh-superagent-feishu/SKILL.md`, registered at runtime into the agent's skill scope | 26 |
| **The two agent presets** | ~120 lines of `cordis.patch.yml` listing shell/fs/jobs/compaction/delegation/todo/web plugin rows — the biggest "plugin usage" surface | — |
| **prompts/** | 13 markdown files + `prompts/team/*`; keep the *versioned-config* idea, drop the GitHub/Feishu text | 438 |
| **i18n** | `locale/*.json`, `src/client/locales.ts`, and `Localized {zh,en}` threaded through every `SourceKind` field — collapse to one language for faraday | 782 |

The registry already tolerates removal: a stored instance whose kind is not installed shows as `orphaned` with its config kept, and `src/sources` imports nothing from `src/app`. **The reusable core is `src/core/*` (2,088) + `src/app/*` (5,292) + `src/policy.ts` + `src/admission.ts` + `src/kv.ts` + `src/limits.ts` + `src/infra/*` (347).** Note `src/client/` (4,419) is React-specific and would be re-expressed as Datastar/hiccup, not ported.

---

### (d) Worth stealing for a Clojure/Datastar control-plane console

1. **One route table shared by both sides** — a single map of `["GET tickets/:id" handler + schema]`; Datastar views and fetch calls both derive from it. This kills the server/client drift that a hand-written JS/CLJ split invites.
2. **Loopback + same-origin + marker header + body cap** as the entire auth story. `faraday/console` already binds `127.0.0.1:8787`; adding an `x-faraday-request` header check, an Origin check and a byte cap is cheap and needs no session store.
3. **Durable effect queue** (`effects.ts`) — enqueue in the transaction, run after commit, one row per `(kind,key)`, per-kind concurrency, ordered kinds, exponential backoff, `Later` for "no slot now", health per kind after 3 failures. Maps directly onto faraday run/sandbox dispatch and buys a real cross-restart recovery story.
4. **Stable derived chat ids** (`worker-<ticketId>` ⇄ `ticketOfSession`) so a work item and its conversation are one identity, plus an `ensure-chat!` shaped like `Sessions.ensure(id, cwd, title, role)`.
5. **Delivery modes `queue | steer | inject(label)`** with per-request-id dedupe and a `holds()` check — exactly the vocabulary a multi-chat console needs.
6. **Restart detection in the client** (poll at 1 s until the server answers, bump a counter, refetch dependents) and **stale-response dropping** — even though faraday has SSE, which beats their 5 s polling.
7. **Role-scoped API picks** (`EngineForPeople` etc.) — in Clojure, small protocols per role instead of one fat namespace.
8. **Generated columns + indexes for working sets**, monotonic `SCHEMA_VERSION`, refuse-on-newer, one-shot migration module, typed KV key families.
9. **Stage table as a pure function** (`src/core/stage.ts`) — exhaustive, mutually exclusive, "read top to bottom, first match wins" — with panel labels that say *whom a row waits for*, never an internal code; and `marks.ts` as the single state→(dot, icon, tone, label) map.
10. **Overview discipline**: problems first, then person-actionable, then load, then flow; "a number appears only when it changes what the supervisor does"; "a count equals the length of the list it links to"; "one place per concept"; healthy states take no space.
11. **Worker slots with +1 for human messages and wake priority** — "new work cannot prevent a person from continuing an existing Ticket." Directly applicable to faraday's vm-pool concurrency.
12. **Health board with claimed entries** (`src/infra/health.ts`) — each part claims a named entry, duplicate claims and reserved prefixes refused, error only after 3 consecutive failures, cleared by its own next success. Gate/pool/fanout/ledger could each claim one and the console renders a single list.
13. **Gap-free timeline pagination** (`around`/`before` on an `<at>|<id>` cursor with hole detection and a fill loop) and **folding automated runs** — both apply straight to a faraday chat transcript.
14. **Settings with per-block revision + 409 + save bar + save history**, and **versioned prompt configs with defaults-changed detection**.
15. **Docs-as-spec gates**: `tests/docs.spec.ts` asserts 007's tables list *every* module and *every* test, numbered docs link only backwards, and no merge markers; `tests/class-docs.spec.ts` asserts every class has a JSDoc; `tests/model-surface.spec.ts` checks the model-facing surface against tool schemas within a per-role size budget. Cheap, high-value for faraday.

One caution: the largest `src` files are `client/locales.ts` (770) and `executor/dsh.ts` (673), and `app/migration.ts` is 616 — all over faraday's 500-line rule, so anything lifted from them needs splitting.