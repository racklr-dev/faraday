# 05 — jolt jimg/fasl artifacts and library distribution

Fork B inventory, 2026-12-10. Question: what artifact formats exist for shipping
code and state in this stack (jimg, fasl, git deps), which is the right exportable
unit for a faraday "cell", and what a marketplace index would need to point at.

## 1. `.jimg` — the jolt state image (RFC 0009)

Source of truth: `jolt-lang/stdlib/jolt/image.clj` (188 lines) and
`faraday/harness/src/faraday/harness/image.clj` (145 lines).

A `.jimg` is a **state image, not a process image**: the value graph travels,
execution does not — no thread stacks, no continuations. Key properties
(`jolt-lang/stdlib/jolt/image.clj:1-29` docstring):

- **Functions travel as data.** A fn that is a var's root is written as the var's
  NAME and re-resolved on restore; an anonymous closure travels as its source
  (fn* form + captures) and is recompiled into its defining namespace on restore.
- **Therefore an image is code**: restoring one *evaluates* the fn sources it
  carries. "Only load images you trust" — same rule as loading any code.
- **Pinned to a runtime version**, not architecture: `read-image` refuses a file
  whose recorded version differs (`image.clj:79 runtime-version`; CHANGELOG.md:375
  notes format 15 with older images still readable).
- Open resources (ports, threads) either travel via registered handlers
  (`register-handler!`, `image.clj:68`) or as **stubs** that must be resolved
  after restore (`stubs` `:175`, `resolve-stub!` `:183`).
- Lazy sequences stay lazy after restore.

API surface (`jolt-lang/stdlib/jolt/image.clj`):

| fn | line | what |
|---|---|---|
| `dump!` | 31 | write a value to a `.jimg`; `{:unwritable :stub}` to placeholder |
| `read-image` | 45 | read a value image back |
| `scan` / `dumpable?` | 54/63 | dry run: what would a strict dump refuse |
| `register-handler!` | 68 | teach the encoder a resource |
| `runtime-version` | 79 | identity images are pinned to |
| `dump-world!` | 96 | every **data** var in given namespaces; fns skipped (restoring build has the code) |
| `restore-world!` | 119 | rebind every var, run after-restore hooks |
| `scan-world` | 127 | what a world dump would refuse/stub, per var |
| `add-before-dump-hook!` / `add-after-restore-hook!` | 135/141 | quiesce / rebuild seams |
| `register-stub-describer!` / `register-stub-resolver!` | 157/165 | stub plumbing |

### faraday's three tiers (`faraday/harness/src/faraday/harness/image.clj`)

Header comment `:1-9` states the design; shipped 2026-11-30 as commit 182cbb6
(47 namespaces dump clean, world restore rebinds 86 vars, image_test 18/18).

| tier | fn | line | what it moves |
|---|---|---|---|
| 1 post-mortem | `dump-crash!` | 53 | a turn fault's payload → `crash-<thread>-<ms>.jimg` (`crash-path` :33); never throws |
| 2 snapshot | `snapshot!` / `restore!` | 68/80 | the live session (transcript + derived state) in one portable `.jimg` (`snapshot-path` :38) |
| 3 world | `world-dump!` / `world-restore!` / `world-scan` | 113/124/131 | the whole live faraday process, scoped to `faraday.*` namespaces (`faraday-namespaces` :101) |

Supporting pieces: `redact-cfg` (:19) strips api-key/token/authorization values
before an image may leave the machine; `install-world-hooks!` (:90) idempotent
before-dump (quiesce) / after-restore (reopen stores that travelled as stubs)
seams; `stubs`/`resolve-stub!` (:137/142).

**Verdict**: `.jimg` is faraday's *instance/state* migration unit — already
built, already portable across machines and arches, already secret-redacted.
It is not a code-distribution unit: code does not travel in world dumps, and
carrying fn sources in value dumps makes the file executable-on-restore (trust
boundary, and no version story across runtimes).

## 2. nodecode's `src/fasl/` — compiled cells, a launch-warm cache

What they are: SBCL compiled-file artifacts of the **shipped cell folders**,
produced at release time. Evidence:

- `nodecode/justfile:108-137` (`release` target): after dumping `./nodecode`,
  unless building a tarball, `rm -rf fasl` then
  `tools/build/compile-cells.sh ./nodecode cells fasl`, then `./nodecode warm`
  "so the next launch skips both" (compile + warm launch image).
- `nodecode/tools/build/compile-cells.sh` (90 lines): links every shipped cell
  folder (except `template`) into a scratch home, runs the binary's `trial`
  verb there — "the trial's load IS the compile" — and gates on the trial score;
  a folder that fails to load is named on stderr, exit 1. `FASL_DIR` existence
  is what routes ASDF's output there (`SHIPPED-FASL-DIRECTORY`, cells.lisp).
- `nodecode/src/fasl/` holds one subdir per cell (`web/cell.fasl`,
  `experience/reflect.fasl`, `channels/kit/package.fasl`, …) — compiled sources,
  not archives of cells.
- CI mirrors it: `tools/ci/ci-nightly.sh:72-74`, `tools/ci/windows-suite.lisp:44-131`
  (per-test fasls for the Windows shard).

**Verdict**: fasl is **per-architecture, per-build** ("SBCL cannot
cross-compile", justfile tarball comment :139-140) and pinned to one runtime
build. It is a *local warm-start* artifact, never a distribution format, and it
carries no state. Do not port it as an export unit; at most keep the idea of a
warm-launch cache for faraday's own console/harness binaries later.

## 3. What a nodecode *cell* is, as a shareable unit

Folder shape (example `nodecode/src/cells/template/`): `cell.lisp` (package),
`<name>.lisp` (code), `nodecode-template.asd` (ASDF system), optional
`config.example.jsonc`, `README.md`. Cells load from `~/.nodecode/cells/<name>/`
via ASDF; the kernel tracks cell state (`cell-name`, `cell-state`,
`cell-failures` — see compile-cells.sh's trial form). The image's own cell verbs
(`new-cell`, `move-to-cell`, `fold-cell`) produce exactly this shape and commit
each cell as its own git repo — so **a cell is already a git repo**, which is
the seam the marketplace uses (Fork A's doc covers the marketplace side:
`nodecode-marketplace` repo, `src/import/` worlds/catalog, profile export
`tar.gz` with/without `--whole`).

## 4. jolt library distribution conventions (the git way)

From `~/.nodecode/cells/jm-memory/publish-jolt-library.lisp` (verified verbatim
against eight jolt-lang repos) and real local examples
(`jolt-microvm/deps.edn`, `jolt-exec/deps.edn`):

1. `deps.edn` `{"paths" ["src"]}`; every dep is
   `{:git/url "https://github.com/org/repo" :git/sha "<full sha>"}` — pinned SHA,
   `:deps/root` selects a monorepo subdir. **No Clojars, no Maven**; jolt
   resolves git deps itself, cached at `~/.jolt/gitlibs`
   (awesome-jolt README, "deps.edn Internals" link).
2. `:jolt/provides {install-ns ["fully.qualified.Class" ...]}` — host-class
   shims autoloaded when a dep references a class before any require.
3. `:jolt/native [{:name n :linux [...] :darwin [...] :windows [...]}]` — C
   shared objects to dlopen before the ns's foreign bindings.
4. `:jolt/min-version "0.8.34"` — runtime floor (jolt-microvm/deps.edn:4).
5. `:jolt/guest-deps {:shared-libs [...]}` — guest-side shared libs
   (jolt-exec/deps.edn:5; the composable-jolt-libraries memory: libraries
   *declare what they need* rather than burying concerns).
6. `:tasks {test "jolt -M:test"}`; list the library in `awesome-jolt`; consumers
   copy the `:git/url` + `:git/sha` pair verbatim.
7. Push ordering: a lib depending on another lib cannot pin a sha until the
   dependency is pushed (publish-jolt-library memory, step wrinkle).

`awesome-jolt/README.md` is the human index: sections (Official Libraries, by
category; Community Projects; …), one `- [name](repo-url) - description` line
per library. `awesome-jolt/CONTRIBUTING.md` + `bb.edn`/`scripts/` carry the
list-checking machinery.

## 5. Comparison — the three formats

| format | carries | portable across | trust | distribution role |
|---|---|---|---|---|
| `.jimg` (value) | one value graph incl. fn sources | machine + arch, **not** runtime upgrade | executable on restore | instance snapshot/migration (faraday tier 2) |
| `.jimg` (world) | all data vars of chosen namespaces; **no code** | same | data-only, safer | whole-process state migration (faraday tier 3) |
| `fasl` | compiled code of one build | one arch + one build | code | local warm-start cache only |
| git repo + sha pin | full source + deps.edn metadata | anything with the repo | source review | **code distribution** — the jolt way |
| folder tar.gz (nodecode profile export) | settings + cells (, keys + store with `--whole`) | anything | mixed | home/profile backup, not code reuse |

## 6. Recommendation for faraday "cells" and the marketplace

**A faraday cell = a git repo folder** following the jolt-lib scaffold recipe
(`jolt-lib-scaffold-recipe` memory: own repo under racklr-dev, deps.edn with sha
pinned deps, src ns with docstring contracts, hand-rolled test, EPL-2.0,
README with a Use section). It inherits the whole existing toolchain: jolt
resolves it as a dep, `:jolt/provides`/`:jolt/native`/`:jolt/guest-deps` declare
what it needs, awesome-jolt lists it.

**Three export units, three roles** — do not conflate them:

1. **Cell export (code)**: the cell repo at a sha, or a `git bundle`/tarball of
   the folder for offline sharing. The marketplace entry is a catalog record
   pointing at `{git url, sha, :deps/root?}` plus metadata.
2. **Instance export (state)**: the existing `.jimg` tier 2/3 (`snapshot!`,
   `world-dump!`, with `redact-cfg` first). This is what "running instances
   across VMs" rides on — dump on one host, restore on another, resolve stubs.
3. **Profile/home export (backup)**: nodecode-style tar.gz of settings + cells
   (+ `--whole` keys/store) — keep as the admin/backup path, not the sharing path.

**What a marketplace index needs to point at** (minimum record, shaped like
what deps.edn + awesome-jolt already carry):

- `name`, `description`, `license`, `repo` (git url), `sha` (pinned),
  `root?` (monorepo subdir), `min-runtime` (`:jolt/min-version`),
  `provides` (namespaces / tools / commands the cell registers),
  `native`/`guest-deps` requirements, `author`, `tags`, and for instances a
  separate `jimg` artifact pointer with its `runtime-version` pin (an image only
  restores on a matching runtime — index it alongside the cell's sha).

That record is exactly a deps.edn entry + awesome-jolt line + a version pin, so
the index can be a flat EDN/JSON file in a git repo (the `nodecode-marketplace`
pattern from Fork A's doc, minus its web app) — no server needed to start; the
console can fetch and diff index files like it fetches anything over git.

## Cross-references

- Fork A: `04-nodecode-marketplace-cells.md` — the marketplace repo, `src/import/`
  worlds/catalog, profile export/import, cell enable/disable.
- Fork C: `06-faraday-vm-instances.md` — ensemble/deploy, what instance
  migration across VMs needs on the faraday side.
- faraday image wiring skill: `~/.nodecode/cells/james-munsch-memory/faraday-jolt-image-wiring.lisp`.
- Publishing convention: `~/.nodecode/cells/jm-memory/publish-jolt-library.lisp`;
  scaffold: `~/.nodecode/cells/jm-memory/jolt-lib-scaffold-recipe.lisp`.
