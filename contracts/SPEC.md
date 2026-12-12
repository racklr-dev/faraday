# faraday data contracts — canonical wire spec

Version 1.0. This document is the single pin for every data shape that crosses a
component boundary in a jolt-based control plane. Each library owns its logic; this
file owns the bytes between libraries.

## Conventions

- **Wire encoding is JSON.** Every contract below is a JSON object. A Clojure
  implementation may hold the equivalent EDN/map in-process, but anything that
  crosses a process, pipe, socket, or FFI boundary MUST serialize to the shape
  shown here, with exactly these keys and no surprises.
- **Every envelope carries `"v": 1`.** Version first, always. A reader that
  sees an unknown `v` MUST reject, never guess.
- **IDs are opaque strings** (ULID, UUID, or `<prefix>_<random>`). Readers must
  not parse structure out of an id; they treat it as a byte-string key.
- **Unknown keys are ignored** by readers (forward compatibility); **missing
  required keys are an error**. Optional keys are marked `?` in the tables.
- **Timestamps are RFC 3339 UTC**, e.g. `"2026-11-22T07:24:19.907Z"`.
- **`null` vs absent**: absent means “not supplied”; `null` means “explicitly
  none”. Readers must preserve the distinction where the table calls for it.
- Canonical examples live in `examples/` and are the test vectors every
  library's tests consume.

## Contract map

| contract | produced by | consumed by | MVP? |
|---|---|---|---|
| 1. Thread Message | faraday-fanout | faraday-ledger, faraday-fanout, faraday-rap | yes |
| 2. Sandbox Request | faraday-fanout | faraday-pool | yes |
| 3. Tool Invocation | faraday-rap | faraday-fanout, faraday-rap | yes |
| 4. Egress Contract | operator/config | faraday-pool, jolt-tapmasq | yes |
| 5. Budget Permit | jolt-admission | faraday-pool, faraday-fanout | deferred |
| 6. Policy Set | operator/config | jolt-cedar | deferred |
| 7. Stream Event | faraday-agent, faraday-harness | faraday-console, faraday-agent, faraday-harness | yes |
| 8. Transcript Entry | faraday-agent, faraday-harness | faraday-agent, faraday-harness, faraday-calculus | yes |
| 9. Loop Manifest v2 | faraday-agent | faraday-harness, faraday-agent | yes |
| 10. Board View | faraday-core, faraday-board | faraday-console, faraday-harness (tui), faraday CLI | yes |

Deferred contracts are the optional security seams: they are pinned now so the
MVP libraries can accept them as hooks later, but nothing in the MVP path is
blocked on them.

---

## 1. Thread Message

The unit of state and control flow. faraday-fanout emits these; faraday-ledger stores
them, assigns the sequence number, and dedups on `msg-id`. One logical thread is
one tree of messages rooted at a `thread-id`.

```json
{
  "v": 1,
  "thread-id": "thr_01J8VK2Q",
  "parent-id": null,
  "msg-id": "msg_01J8VK2Q",
  "seq": 0,
  "kind": "spawn",
  "ts": "2026-11-22T07:24:19.907Z",
  "payload": {}
}
```

| field | type | req | meaning |
|---|---|---|---|
| `v` | int | yes | always 1 |
| `thread-id` | string | yes | root thread this message belongs to |
| `parent-id` | string? | yes (may be null) | parent thread, null at the root |
| `msg-id` | string | yes | global idempotency key; ledger rejects a repeat |
| `seq` | int | yes | per-`thread-id` monotonic sequence, assigned by the ledger |
| `kind` | string | yes | one of `spawn` `inherit` `report` `yield` `user-input` `system` |
| `ts` | string | yes | RFC 3339 UTC |
| `payload` | object | yes | kind-specific, see below |

Invariants: `seq` strictly increases per `thread-id`; `msg-id` is unique across
the whole ledger (redelivery of the same `msg-id` is an idempotent no-op, not an
error); `parent-id` never equals `thread-id`.

Kind payloads (all objects; a reader of an unknown `kind` rejects):

- `spawn`: `{ "spec": <SandboxRequest or tool spec>, "memo-key": string? }`
- `inherit`: `{ "from-thread-id": string, "snapshot-ref": string }`
- `report`: `{ "status": "ok|error|cancelled", "result": object?,
  "segments": [ <DisplaySegment> ]? }`
- `yield`: `{ "state-hash": string, "snapshot-ref": string }` — hibernate-to-data
- `user-input`: `{ "text": string }`
- `system`: `{ "event": string, "data": object? }`

`DisplaySegment` (shared with Tool Invocation):
`{ "type": "text|file|json", "content": string|object,
  "path": string?, "mime": string? }` — clients use the first type they support.

---

## 2. Sandbox Request

Boot-and-run spec handed to faraday-pool. Immutable once issued; a request id
must not be reissued. The pool returns a sandbox handle, not the guest output
(streamed output follows the Tool Invocation contract via faraday-rap).

```json
{
  "v": 1,
  "request-id": "req_01J8VK2Q",
  "image": "oci://ghcr.io/jolt-lang/distroless-base@sha256:abc...",
  "argv": ["/bin/sh", "-c", "echo ok"],
  "env": { "PATH": "/usr/bin" },
  "mounts": [ { "host-path": "/data", "tag": "data", "readonly": false } ],
  "cpu": 1,
  "mem-mb": 512,
  "timeout-ms": 30000,
  "egress": { "ref": "egr_01J8VK2Q" },
  "stdin": null
}
```

| field | type | req | meaning |
|---|---|---|---|
| `v` | int | yes | always 1 |
| `request-id` | string | yes | idempotency key for this boot |
| `image` | string | yes | OCI ref or local path; `@sha256:` digest preferred |
| `argv` | [string] | yes | `argv[0]` is the program; no shell wrapping |
| `env` | object | ? | environment passed to the guest |
| `mounts` | [object] | ? | virtiofs mounts: `host-path`, `tag`, `readonly` |
| `repo` | object | ? | persistent worktree keyed to the owning thread: `mode` (`git`/`jj`/`direct`), `url`, `ref`, `host-path` |
| `cpu` | int | ? | vCPU count (default 1) |
| `mem-mb` | int | ? | memory limit in MiB |
| `timeout-ms` | int | ? | hard kill after this long; absent = pool default |
| `egress` | object | ? | `{ "ref": id }` or an inline Egress Contract |
| `stdin` | string? | ? | full stdin; `null`/absent = closed |

Invariants: `argv` is non-empty; `image` must pin a digest for reproducible
snapshots; a `mounts[].tag` must be a valid virtiofs tag and unique within the
request.

---

## 3. Tool Invocation

The RAP/MCP tool call, streamed. The `call-id` ties the request to its stream of
results. Exactly one terminal result per `call-id`.

```json
{
  "v": 1,
  "call-id": "call_01J8VK2Q",
  "thread-id": "thr_01J8VK2Q",
  "name": "run_shell",
  "args": { "argv": ["ls", "-la"] },
  "display-as": "ls -la"
}
```

| field | type | req | meaning |
|---|---|---|---|
| `v` | int | yes | always 1 |
| `call-id` | string | yes | idempotency key for this invocation |
| `thread-id` | string | yes | owning thread |
| `name` | string | yes | tool name, no whitespace |
| `args` | object | yes | tool arguments (tool-defined schema) |
| `display-as` | string | ? | human summary shown by UIs |

Terminal result (one per `call-id`, sent by the tool server when the call
finishes, is cancelled, or errors):

```json
{
  "v": 1,
  "call-id": "call_01J8VK2Q",
  "status": "ok",
  "segments": [ { "type": "text", "content": "total 4\n" } ],
  "exit-code": 0,
  "error": null
}
```

| field | type | req | meaning |
|---|---|---|---|
| `status` | string | yes | `ok` `error` `cancelled` |
| `segments` | [DisplaySegment] | yes | may be empty |
| `exit-code` | int? | ? | process exit code when applicable |
| `error` | object? | ? | `{ "message": string, "code": string? }` on error |

Control messages share this envelope: `invoke`, `cancel`, `close` carry
`call-id` (+ `thread-id` for `close`) and no `args`; `subscribe` carries a
`subscription-id` and no `args`. Streaming is intermediate `segments` frames,
not a terminal result.

---

## 4. Egress Contract

What a guest is allowed to reach. This is the proven tapmasq shape: DHCP and the
host gateway are always permitted, DNS is fixed at the named upstream, and
outbound traffic is allow/deny-listed by CIDR with a default deny. Inline or
referenced by `id` from a Sandbox Request.

```json
{
  "v": 1,
  "egress-id": "egr_01J8VK2Q",
  "dns": ["1.1.1.1"],
  "allow-cidrs": ["1.1.1.1/32"],
  "deny-cidrs": ["8.8.8.8/32"],
  "host-gateway": true,
  "default": "deny"
}
```

| field | type | req | meaning |
|---|---|---|---|
| `v` | int | yes | always 1 |
| `egress-id` | string | yes | identity of this policy |
| `dns` | [string] | yes | upstream DNS servers the guest may query |
| `allow-cidrs` | [string] | yes | outbound CIDRs permitted (NAT masquerade) |
| `deny-cidrs` | [string] | ? | outbound CIDRs dropped, wins over allow |
| `host-gateway` | bool | yes | allow the TAP host gateway (`192.168.44.1`) |
| `default` | string | yes | `deny` (only `deny` in v1) |

Invariants: DHCP is always permitted and never listed; `deny-cidrs` takes
precedence over `allow-cidrs`; `default` is `deny`, so an empty `allow-cidrs`
means outbound-only-DNS-and-host.

---

## 5. Budget Permit — DEFERRED (jolt-admission)

Optional admission seam. Not required for MVP; pinned now so vm-pool and fanout
can accept an admission hook later without a contract change.

```json
{
  "v": 1,
  "permit-id": "perm_01J8VK2Q",
  "owner": "thr_01J8VK2Q",
  "cost": { "cpu": 1, "mem-mb": 512 },
  "priority": 0,
  "timeout-ms": 30000,
  "status": "granted"
}
```

| field | type | req | meaning |
|---|---|---|---|
| `permit-id` | string | yes | idempotency key |
| `owner` | string | yes | thread holding the permit |
| `cost` | object | yes | `{ "cpu": int, "mem-mb": int }` |
| `priority` | int | ? | higher wins under contention (default 0) |
| `timeout-ms` | int | ? | `0` = block forever; absent = default |
| `status` | string | yes | `granted` `queued` `denied` `released` |

---

## 6. Policy Set — DEFERRED (jolt-cedar)

Optional authorization seam. Maps one-to-one onto `cedar_policy::ffi`
`*_json_str` entry points: `is_authorized_json_str`, `validate_json_str`,
`preparse_policy_set`. Not required for MVP.

```json
{
  "v": 1,
  "policies": ["permit(principal, action, resource) when { true };"],
  "schema": "{}",
  "entities": [],
  "context": {}
}
```

| field | type | req | meaning |
|---|---|---|---|
| `policies` | [string] | yes | Cedar policy source texts |
| `schema` | string | ? | Cedar schema JSON |
| `entities` | [object] | ? | Cedar entity JSON array |
| `context` | object | ? | Cedar request context |

---

---

## 7. Stream Event

The typed event stream the agent loop emits (march's `StreamEvent*`). One turn
is a stream of these; clients render the variants they understand and ignore
variants they don't. This is the narrow waist the TUI, the web console, the
ledger reporter and the summarizer all consume.

```json
{
  "v": 1,
  "kind": "text-chunk",
  "text": "thinking…",
  "tool-call": null,
  "error": null
}
```

| field | type | req | meaning |
|---|---|---|---|
| `v` | int | yes | always 1 |
| `kind` | string | yes | `text-chunk` `thinking-chunk` `completion` `tool-call` `error` |
| `text` | string | ? | text for `text-chunk`/`thinking-chunk`/`completion` |
| `tool-call` | object | ? | tool call for kind `tool-call`; `call-id`/`thread-id` are assigned at dispatch |
| `error` | object? | ? | `{ "message": string, "code": string? }` for kind `error` |

Invariants: exactly the fields the `kind` names are meaningful; other variant
fields are absent or null. A `completion` carries the final message text in
`text`.

---

## 8. Transcript Entry

The unified conversation entry — the ONE schema both loops read and write. It
replaces the two divergent in-image shapes (`agent`'s `:role/:content` and
`run-turn!`'s `:role/:text`): agent's `:role` names win, prose uses `content`,
and tool results keep run-turn!'s richer payload.

```json
{
  "role": "tool-result",
  "name": "run_shell",
  "status": "ok",
  "text": "total 4",
  "exit": 0
}
```

| field | type | req | meaning |
|---|---|---|---|
| `role` | string | yes | `user` `assistant` `tool-call` `tool-result` `subagent-results` |
| `content` | string | ? | prose for `user`/`assistant` |
| `name` | string | ? | tool name for `tool-call`/`tool-result` |
| `args` | object | ? | tool args for `tool-call` |
| `status` | string | ? | `ok` `error` `cancelled` for `tool-result` |
| `text` | string | ? | tool-result output text |
| `error` | object? | ? | tool-result error |
| `exit` | int? | ? | tool-result exit code |
| `fatal?` | bool | ? | tool-result fatal flag |
| `interrupted?` | bool | ? | tool-result interrupted flag |
| `children` | [object] | ? | `subagent-results` child outcomes |

---

## 9. Loop Manifest v2

The loop as data, v2: the v1 manifest (validated, soak-gated, ledger-rolled-
back) plus the cell lattice, the context budget calculus, and the finalization
gates. `budget` is a `budget-calc`; `cells`, `gates` and `hooks` are opaque
objects at the wire layer — the mw spine interprets them as data.

```json
{
  "v": 2,
  "loop-id": "loop_demo",
  "name": "echo loop v2",
  "agent": { "kind": "script", "script": [ { "done": "ok" } ] },
  "max-turns": 8,
  "timeout-ms": 120000,
  "cells": { "orient": {}, "step": {}, "invoke": {}, "compress": {}, "judge": {}, "finalize": {} },
  "budget": { "window": "learned", "trigger": 0.75, "prune-bytes": 500, "summary-budget": "(clamp (* 0.3 tokens) 200 2000)" },
  "gates": { "critic": { "cell": "finalize", "position": "pre", "verdict": ["pass", "fail", "nudge"], "gate": "advisory" } },
  "hooks": {}
}
```

| field | type | req | meaning |
|---|---|---|---|
| `v` | int | yes | always 2 |
| `loop-id` | string | yes | stable loop identity |
| `name` | string | yes | human-readable loop name |
| `agent` | object | yes | agent spec (`script`/`model`) |
| `task` | string | ? | initial user task |
| `thread-id` | string | ? | owning thread id |
| `max-turns` | int | ? | cap on tool-calls per run (default 32) |
| `timeout-ms` | int | ? | per-invocation terminal wait (default 120000) |
| `cells` | object | ? | cell lattice: `cell -> spec` |
| `budget` | object | ? | `budget-calc`: window, trigger, prune-bytes, summary-budget |
| `gates` | object | ? | finalization gates: `name -> gate spec` |
| `hooks` | object | ? | per-cell hook lattice: `cell -> position -> hooks` |
| `goal` | object | ? | stop condition as data (predicate spec) |
| `soak` | object | ? | soak gate: `{ "n": runs }` |

`budget-calc` members: `window` (`learned`/`fixed`, required), `trigger`
(number, default 0.75), `prune-bytes` (int, default 500), `summary-budget`
(EDN string). The in-image compiled form (`:nrepl/middleware`) is not on the
wire; it is derived from the manifest by the mw spine.

`gates` maps a gate name to a gate spec. A gate is a finalization hook (a row
in `hooks` with `cell=finalize`), audited like every other hook via
`hook_runs`; the name (`critic`/`todo`/`open-issues`) is a policy label, not a
separate code path. Gate-spec members:

| field | type | req | meaning |
|---|---|---|---|
| `cell` | string | yes | `finalize` (critic/todo/open-issues) |
| `position` | string | yes | `pre` |
| `verdict` | [string] | yes | the verdicts the check can produce: `pass` `fail` `nudge` `block` |
| `gate` | string | ? | enforcement: `advisory` (default) or `blocking`; the operator's per-scope choice |

Verdicts come from the hook's run: a command hook's exit gives `pass`/`fail`
(`timeout` on timeout); a predicate hook's return value gives `pass`/`fail`/`nudge`/`block`.
Enforcement is uniform: a `blocking` gate vetoes the step on `fail`/`timeout`/`block`
and re-enters the loop on `nudge` (the reason is fed back as a transcript entry,
bounded by `max-nudges`); an `advisory` gate records every verdict but never
changes control flow. `block` is a strong `fail` — informational unless the
gate is `blocking`. So `todo` (verdicts `pass nudge`) is registered `blocking`
to make `nudge` → re-enter, `open-issues` (`pass nudge block`) `blocking` to
make `block` → hard stop, and `critic` (`pass fail nudge`) defaults to
`advisory` unless the operator opts a concrete check into `blocking`.

---

## 10. Board View

The standing state every surface renders: a console over SSE, a TUI, and the
CLI all read the same declared shapes, so a capability cannot exist in one
surface and not another. The narrow waist for a *live turn* is §7 Stream Event
and for the *persistent record* §8 Transcript Entry; this is the board — the
state that is true right now, projected from the plane.

Each member mirrors a projection faraday already has: `faraday.core/stats` for
the plane, `faraday.board.runtime`'s `list-sandboxes` and `list-calls`, and the
writ-proven `faraday.mycelium/workflow-state->board`. Nothing here invents a
field.

```json
{
  "v": 1,
  "plane": { "budget": {"cpu": 8}, "used": {"cpu": 2}, "granted": 3, "waiting": 1 },
  "sandboxes": [ { "id": "sbx_1", "image": "alpine:3.20", "state": "warm" } ],
  "calls": [ { "call-id": "call_1", "thread-id": "thr_1", "name": "run_shell",
              "display-as": "echo hi", "status": "ok", "exit-code": 0,
              "segments": [ { "type": "text", "content": "hi" } ] } ],
  "workflows": [ { "workflow-id": "thr_2", "name": "nightly-soak",
                  "status": "running", "cell": "step", "open-circuits": [],
                  "last-decision": null, "turns": 4 } ]
}
```

| member | type | req | meaning |
|---|---|---|---|
| `v` | int | yes | always 1 |
| `plane` | object | yes | `plane-view`: budget admission state |
| `sandboxes` | [object] | yes | `sandbox-view`: the warm pool |
| `calls` | [object] | yes | `call-view`: recent invocations |
| `workflows` | [object] | yes | `workflow-view`: tracked workflows |

`call-view.segments` is the declared `display-segment`, so a tool's output renders the same
way on every surface. `workflow-view` is one row per tracked workflow: the
manifest is the DAG, the run is the instance, and `open-circuits` names the
cells whose breaker is open.

Invariants: a surface renders this and nothing else — no surface derives its own
shape from the plane. A field a surface needs but this does not carry is a
ccontract change, not a local workaround.

---

## Change rules

- Add a key: bump nothing, document it here first, readers ignore it until they
  learn it.
- Change the meaning of a key: new contract version, never in place.
- Remove a required key: new contract version.
- Every change lands in this file and its `examples/` fixture in the same commit.
