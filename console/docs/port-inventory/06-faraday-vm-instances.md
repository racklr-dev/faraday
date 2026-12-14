# 06 — Faraday VM / instance mechanics inventory

Fork C, 2026-12-10. Scope: how a faraday instance runs on a VM today, what
`faraday.ensemble` does, what `deploy/` ships, and what a console would need to
list/start/stop/migrate instances across VMs. All pointers verified against the
working tree this date.

## 1. The stack, bottom-up

| layer | repo | role |
|---|---|---|
| libkrun / libkrunfw | containers/libkrun | the microVM runtime (2.0) |
| jolt-libkrun | racklr-dev/jolt-libkrun | krun_* FFI bindings |
| jolt-oci | racklr-dev/jolt-oci | image pull + unpack |
| jolt-microvm | racklr-dev/jolt-microvm v1.11.6 (c1cc7f8) | OCI-image-backed libkrun microVMs over SSH |
| jolt-sandbox | racklr-dev/jolt-sandbox (pinned 375668d7 in ensemble/deps.edn) | distroless wrapper over microvm |
| jlt-commons/ensemble | (pinned 40376c6c) | Erlang/OTP-style actors on jolt fibers |
| faraday.ensemble | faraday/ensemble/ | faraday's pool as OTP |
| faraday.thread | faraday/thread/ | ThreadId -> sandbox + repo, hibernate/resume |
| faraday.core | faraday/core/ | budget admission + Cedar + sandbox runs |

### jolt-microvm (`~/projects/jolt/jolt-microvm/`)

- 24 namespaces under `src/jolt/microvm/`: facade `microvm.clj` plus
  preflight, teardown, input, spawn, spawn_cmd, nofile, cli, exec, rootfs,
  nix_paths, nix, keys, net, daemon, deps, guest_env, snapshot, mounts,
  desktop, runner, host, ssh, seed.
- Two boot modes (README.md:1-6, :130-138):
  - `start!` / `with-vm` — SSH session mode; alpine-based images, sshd seeded,
    exec via SSH. The mode faraday uses.
  - `run-image!` — one-shot direct-exec for distroless/shell-less images, no SSH.
- Lifecycle API (README.md API table, :150-175): `check!`, `start!`, `exec`,
  `exec!`, `x11-exec`, `alive?`, `info`, `copy-to!`, `copy-from!`,
  `install-image!`, `install!`, `run-image!`, `start-daemon!`/`daemon-exec`/
  `daemon-run`/`stop-daemon!` (jolt-exec daemon, no SSH), `attach!`,
  `save-snapshot!`, `list-snapshots`, `restore-snapshot!`, `delete-snapshot!`,
  `reboot!`, `stop!`, `with-vm`.
- Boot opts: `:image :packages :mounts :workspace :cache-dir :project-dir
  :writable-home? :nix-flake :arch :memory-mib :cpus :egress`. Mounts are
  virtio-fs, ro/rw per mount (:85-89). `:nix-flake` layers a devShell into the
  VM (:92-107).
- Snapshots are rootfs snapshots (`snapshot.clj`); a VM stays booted until
  `stop!` so an agent keeps one warm and execs many commands (:177-179).
- Desktops: alpine X11/Wayland over VNC (`desktop.clj`, :110-128).
- Host requirements: writable `/dev/kvm` (user in kvm group; stale shells need
  `sudo -u jm --preserve-env`, never `sg kvm` — jolt-sandbox-runbook memory),
  ssh/ssh-keygen, libkrun.so on LD_LIBRARY_PATH.

### jolt-sandbox (`~/projects/jolt/jolt-sandbox/src/jolt/sandbox.clj`)

API: `register-lang!`, `langs`, `run`, `lang`, `session-exec!`, `make-sandbox`,
`exec`, `exec!`, `close!`, `add-egress!`, `warm!`, `status`,
`save-snapshot!`, `list-snapshots`, `restore-snapshot!`, `delete-snapshot!`
(lines 30-192). This is the handle set `faraday.ensemble`'s Sandbox worker
wraps.

## 2. What faraday.ensemble does (`faraday/ensemble/`)

`src/faraday/ensemble.clj` (515 lines) + `src/faraday/ensemble/egress.clj` +
`test/faraday/ensemble_test.clj` (egress-pairs only). Re-expresses faraday's
sandboxing as Erlang/OTP on jolt fibers (ns docstring :1-15).

- **One warm sandbox VM = one `Sandbox` gen_server** (:110-168). Lazy boot on
  first `:exec`; `:warm` boots eagerly so boot failures surface at init.
  `:admission` fn gates init -> `[:stop :admission-denied]` (fail-closed).
  `:exec` runs SSH exec on a plain Java thread and `gs/reply!` later so it never
  parks the fiber (:135-147). `:hibernate` snapshots rootfs + closes the VM,
  keeping only the name (:157-162).
- **`SandboxPool` gen_server over a `:simple-one-for-one` supervisor**
  (:187-296):
  - `:acquire` — reuses the warm sandbox keyed by boot-opts, evicts LRU past
    `:max-warm` (default 4), prunes dead pids, returns `:pool-full` /
    `:admission-denied` as maps (:203-240).
  - `:release` — moves the slot to warm with an LRU stamp (:242-252).
  - `:destroy` — terminates the child, stopping the VM and freeing RAM; needed
    because libkrun sets RAM at boot with no resize/hotplug/balloon (:254-268).
  - `:hibernate` — snapshot-ref `snap-<ms>`, busy->snapshots map (:270-279).
  - `:restore` — starts a child and restores the snapshot (:281-289).
  - `:stats` — `{:warm n :total n}` (:291-292).
- **Public API** (:308-367): `start-sandbox`, `start-pool`, `acquire`, `release`,
  `destroy`, `hibernate`, `restore`, `stats`, `close!`, `exec`, `warm`,
  `status`, `add-egress`, `application-spec`, `start!` (loads the
  `:faraday.sandbox` application). `boot-timeout` is 180000ms because a real
  boot (image seed + krun + DHCP + SSH) is 30s+ (:300-306).
- **`sandbox-exec-factory`** (:426-515) — drop-in for
  `faraday.harness.exec/sandbox-exec-factory`, shape
  `{:exec :warm! :close :pool-info :sandbox-status :add-egress! :reconfigure!}`.
  Guards: argv must be a non-empty vector of strings (UC1 local shadow of the
  mycelium validator, :455-459); 128 KiB argv ceiling with E2BIG guidance
  (:377-390); dump-guard refuses whole-file cat/head (:369-375); egress-denied
  results tagged with domain/port (:470-473). `:reconfigure!` destroys + re-
  acquires with new boot opts and warms — a memory change is a new VM, and a
  failed re-boot leaves the sandbox cold with the reason, never a silent host
  exec (:487-514).
- **egress.clj**: `egress-pairs` (settings.json egress block -> domain/port
  pairs), `egress-denied?` (detects denied egress in exec stderr) (:8, :27).
- Consumers: `harness/chat.clj:141` (chat's single warm VM, sandbox exec-mode),
  `harness/tools.clj:11`, `harness/run.clj:18`, `console/runtime.clj:56,94`,
  `agent/mycelium.clj:479,488,611` (warm-VM pool as the `:sandbox` exec).
- The old `pool/` dir is now empty (only `.jolt/`); the Makefile MODULES list
  (:4) names `ensemble`, and the kondo target gates on stale `faraday.pool`
  references (Makefile:8-13).

## 3. What deploy/ ships

One file: `deploy/faraday-gateway.service` — systemd unit running
`bin/faraday serve` (http://127.0.0.1:8787), `User=jm`,
`SupplementaryGroups=kvm`, `Restart=on-failure`. That is the whole deploy story:
a single-host gateway. `bin/faraday` resolves the repo root and injects
`:harness` / `:serve` aliases via `-Sdeps` with absolute local/roots, exporting
`FARADAY_HARNESS_DIR` and `FARADAY_CONSOLE_DIR`.

## 4. faraday.thread — thread-keyed instances (the migration seam)

`faraday/thread/src/faraday/thread.clj` (~230 lines). A ThreadId keys an agent's
sandbox and repo worktree:

- `new-store` (:82) — thread store over a pool.
- `sandbox` (:122-141) — restore the thread's snapshot if hibernated, else reuse
  the warm handle, else acquire a fresh one with the repo mounted at `/mnt/repo`.
- `exec!` (:143-152) — run argv in the thread's sandbox, repo as cwd.
- `yield!` (:154-166) — hibernate the live sandbox to a snapshot-ref; the VM
  parks as data.
- `resume!` (:168-180) — restore the snapshot-ref into a live sandbox.
- `close-thread!` (:182-192), `stats` (:194-200) — `{:threads :live
  :hibernated}`.
- `rap-hook` (:202-220) — the faraday-rap `:run-hook` seam; request must carry
  `:thread-id`; executes against the thread's sandbox, leaving it warm.
- `close!` (:222-230) — releases every live sandbox; snapshot refs are
  pool-owned and dropped at pool close.

This is the existing "instance as portable unit" primitive: yield parks a thread
as a rootfs snapshot, resume brings it back — on any pool that holds the
snapshot.

## 5. faraday.core — the plane gate

`faraday/core/src/faraday/core.clj`: `new-plane` (:27, budget `{:cpu :mem-mb}`
+ weights + Cedar policy-set), `authorize` (:56), `decide` (:67), `admit` (:76),
`release` (:87), `gate` (:93), `stats` (:105), `close!` (:112); `new-runner`
(:177), `run-sandbox!` (:192, default exec-hook runs argv in-guest over SSH via
microvm/exec), `run-all!` (:240), `close-runner!` (:251).

`console/runtime.clj` `open-runtime!` (:50-90) composes the whole stack
in-process: ledger + fanout + `fe/start-pool` (hardcoded image, cache-dir
`~/.cache/jolt-microvm`, max-warm 4) + `plane/new-plane` + `plane/new-runner` +
`rap/new-server` with a run-hook, `:on-run`/`:on-fault` callbacks, and a
`workflows` atom for live mycelium graphs. `list-sandboxes` (:96+) projects the
pool's warm+busy handles with `:st` — **defined but unrouted and unconsumed**;
`pool-stats`/`plane-stats` likewise (:92-94). The console handler exposes no
sandbox endpoints today (only `/ /dry-run /cancel /run /thread`).

## 6. What a console needs to manage instances across VMs

Verified gaps:

1. **No remote-host story anywhere.** grep for remote/fleet/multi-host across
   ensemble/core/thread src finds nothing (only `thread.clj:57` `:host-path` for
   git clones). Every pool is in-process, single-host, libkrun on this machine.
2. **No sandbox routes.** `list-sandboxes`, `pool-stats`, `plane-stats` exist in
   `console/runtime.clj` but nothing calls them; the handler has no
   list/start/stop/hibernate/restore endpoints.
3. **Migration pieces exist, orchestration does not:**
   - rootfs snapshots: `fe/hibernate`/`fe/restore` (pool-local names),
     `jolt.microvm` `save-snapshot!`/`restore-snapshot!`/`copy-to!`/`copy-from!`.
   - process-world migration: `faraday.harness.image` `.jimg` — Tier 1 crash
     dumps, Tier 2 `/snapshot` `/restore` commands + tools, Tier 3
     `faraday world scan|dump|restore|stubs` (faraday-jolt-image-wiring skill;
     47 namespaces dump clean, restore rebinds 86 vars).
   - nothing ties snapshot + jimg + transfer + remote restore into one action.

What to build, in order:

- **M-a: route the pool** — `/sandboxes` (list via `runtime/list-sandboxes`),
  `/sandboxes/stats`, and per-instance `hibernate` / `restore` / `destroy` over
  `fe/`. All the backend fns already exist; this is handler + page work.
- **M-b: host registry** — a console that aggregates N gateways. Each host runs
  the same `faraday-gateway.service`; the console keeps a list of gateway URLs
  and fans `/sandboxes` queries out. `ensemble/application-spec` already boots a
  pool as an OTP application, so a remote gateway needs no new daemon shape —
  only an RPC surface (the existing HTTP/SSE handlers, mirrored).
- **M-c: instance export/import** — one action producing a portable bundle:
  `.jimg` world dump (process state) + rootfs snapshot archive + the boot opts
  (image, mounts, memory). Import on another host = restore jimg + restore
  snapshot + acquire with the recorded boot opts. This is the seam the cell/
  marketplace work (Forks A/B) plugs into: a faraday "cell" instance is
  exportable exactly this way.
- **M-d: admission + egress carry over unchanged** — fail-closed admission and
  the egress allow-list already live in ensemble and core; a multi-host console
  must show them per host, not bypass them.

## 7. Test/verification surface

- `ensemble/test/faraday/ensemble_test.clj` covers only `egress-pairs`
  (:1-6). The pool's acquire/release/hibernate/restore paths are proven by the
  BDD specs (`harness/src/faraday/bdd/ensemble_steps.clj`, `steps.clj:93+`
  thread fakes redefine `faraday.ensemble` per scenario) and by
  `sandbox_functional_test` (needs real KVM; PLAN.md:252).
- Makefile targets: `kondo spec check triangulate test ci deps clean`
  (Makefile:8-60). Console tests are not in `make test` (known from inventory
  03).
