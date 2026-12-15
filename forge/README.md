# faraday/forge — the toolsmith rail, made durable

The toolsmith idea — agents stop writing throwaway helper scripts and instead
build, catalog, and reuse durable tools — ported onto faraday's own rails. A
forge tools repo holds catalogued CLI tools; `faraday forge` is the one
plumbing that writes to it; `faraday forge tend` stands up X agents that work
the taskboard through the same honest spine the CLI runs.

## Why a rail, not a script

toolsmith shipped its plumbing as a bash script (`toolsmith-repo`) an agent
calls. Here it is a library (`faraday.forge.repo`) and a CLI (`faraday.forge.main`),
so the same stage/install/catalog/lock/rollback discipline is testable Clojure
and every faraday agent reaches it the same way. Tools are the durable unit:
a script that would otherwise vanish becomes a `bin/` tool with a `forge-v1:`
header and a catalog line.

## The repo

Fixed location `~/.local/share/faraday/tools` (override `FARADAY_FORGE_REPO`,
or symlink the path to move it). Global tools in `bin/`; project tools in
`projects/<key>/`, each with its own generated `CATALOG.md`. Every write goes
through a pid lock with stale-break and snapshot/rollback, so a half-install
never strands the repo.

## Commands

```sh
jolt -M:forge -- locate                      # paths, no creation
jolt -M:forge -- init                        # create + initialise the repo
jolt -M:forge -- catalog                     # regenerate CATALOG.md
jolt -M:forge -- stage <name>                # -> staged=<path> base=<rev>
jolt -M:forge -- install <staged> <name> --base <rev> -m <msg>
jolt -M:forge -- move <name> global|project
jolt -M:forge -- tend <project-root> [--agents N] [--once]
```

A tool is done when it runs and its help is right; it must carry a
`# forge-v1: <purpose>` header in its first five lines (install refuses
without it), and mutating tools take `--dry-run`.

## Tending the forest

`forge tend` is the X-agents loop: N tenders pull open tasks off the board
(`faraday.harness` tasks table), claim them (status + assignee), and run each
through `faraday.harness.run/run-task!` — the same middleware spine, hooks,
`hook_runs` rows, and expected-subset-ran invariant as `faraday run`. green?
closes the task done, else blocked. Events are the runs themselves: every
tendered task lands hook_runs rows and a ledger thread, so the board, the
hooks, and the events stay on one rail.

## Tests

`cd forge && jolt run test/faraday/forge/repo_test.clj` — hermetic: init,
stage/install round trip, header gate, base-mismatch, move, lock timeout. The
repo dir is always a throwaway temp dir.
