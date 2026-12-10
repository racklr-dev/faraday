# faraday UX plan — operator-surface parity with nodecode

**Status: planned 2026-12-10, not started.** faraday is an operator-focused agent
harness, and its terminal surface has been the bottleneck: nodecode's menu system
(39 built-in slash commands, 29 with in-catalog help detail, keybinds on every
command, headless parity on 31, live-preview pickers, themes, mouse, sheets) is
what the operator actually drives. This plan pulls that hard-won UX into faraday
via the glimmer-tui fork.

---

## 0. Findings (2026-12-10 recon)

- **The fork already exists**: `racklr-dev/glimmer-tui` mirrors `jolt-lang/glimmer-tui`
  (same history, HEAD `b95589f`). faraday already depends on the fork
  (`harness/deps.edn`), pinned at `bad5225` — **two commits behind**.
- **New components HAVE landed upstream**: the terminal-protocol surface
  (`097499f`, 2026-11-25): `copy-sequence`/`copy!` (OSC 52 — fixes mouse-breaks-copy),
  `notify-sequence`/`notify!` (agent-completion visibility), `detect!`/`capabilities`
  (terminal capability detection), `emit!` (sync output). Plus entry kill-ring,
  scroll-burst coalescing, render clipping/caching, and a jolt floor bump to 0.8.32
  (installed here: v0.8.32 — satisfied).
- **What has NOT landed**: the operator-surface widgets — picker dialog engine,
  sheet framework, theme engine + live preview, mouse selection/copy semantics,
  alternate screen, transcript cards, composer lanes. That is nodecode's territory
  (measured: dialog 1,925L, theme 1,602L, mouse 1,724L, frame 1,444L, model 1,131L,
  composer 981L, commands/dispatch 1,915L + 11 command files, transcript/ 7 files,
  sheet.lisp + 4 sheets). faraday today: render 727L, dialog 317L, commands 217L
  (31 commands, 10 sheets, pure-data registry that already mirrors nodecode's contract).
- **Decision**: no new fork needed — the fork exists and is in sync. Pin faraday to
  fork HEAD, adopt the terminal surface, then build the operator-surface components
  in the fork (project convention: no upstream contributions).

---

## 1. Phase 0 — adopt what landed (today, ~1h)

1. Bump `harness/deps.edn` pin `bad5225…` → `b95589ff1db6e6fce23fca6472232ae7a221909b`
   (full SHA — git deps require it).
2. Wire the terminal surface into faraday's TUI:
   - `copy!` (OSC 52) for selection/copy — retires the mouse-reporting-breaks-copy
     workaround (mouseoff fold) where the terminal supports it.
   - `notify!` on agent completion/fault — long turns become visible without watching.
   - `detect!`/`capabilities` — gate features on what the terminal actually supports.
3. Gates: kondo, make spec, make test, one live TUI soak (copy, notify, detect).

## 2. Phase 1 — fork substrate (~1–2 days, all in racklr-dev/glimmer-tui)

1. **Alternate screen** — glimmer-tui lacks it (known gap); screen save/restore on
   enter/exit so the operator's shell scrollback survives faraday.
2. **Mouse semantics** (nodecode mouse.lisp model, reduced): selection tracking,
   click-to-copy via OSC 52, hover states, mouse-off fold during copy.
3. **Theme substrate** — palette abstraction through render/screen (nodecode theme.lisp
   catalog + preview model, reduced to what faraday needs); named themes, persisted.

## 3. Phase 2 — operator-surface components (~2–3 weeks, value order)

Each component = fork widget/namespace + faraday sheet/wiring + BDD feature + tests.
All components respect the 500-line module rule (split namespaces), build on the
widget vocabulary (check it before building — don't fight the library), and keep
raw stderr out of the live screen (faults via FARADAY_DEBUG only).

| # | Component | nodecode model | What it buys faraday |
|---|---|---|---|
| 1 | Picker dialog engine | dialog.lisp (1,925L) | lists w/ tabs, preview pane, confirm, exact Esc restore — the menu-system core |
| 2 | Slash catalog v2 | slash.lisp metadata | `:help-detail`, `:keybind` on every command, `:headless` parity — commands.clj's data model already extends |
| 3 | Sheet framework v2 | sheet.lisp + settings/models sheets | section nav, per-row value stepping, search, secret masking |
| 4 | Theme picker | theme.lisp (1,602L) | live preview + Esc-exact restore |
| 5 | Status/exec band | status.lisp + /execs | live exec output, interrupt (Ctrl+X), ended-exec list |
| 6 | Session tree | tree.lisp | continue-from-turn, rewind, fork — the branch UX |
| 7 | Context visualization | /context grid + chart | occupancy split, per-round prompt chart, evict from a turn |
| 8 | Transcript cards | transcript/ (7 files) | cards, groups, markdown, reduce — readable agent turns |
| 9 | Composer lanes | composer-lanes.lisp | multi-part input (prompt + attachments + context picks) |

## 4. Phase 3 — integration (~1 week)

1. Wire components into chat-app/console (faraday renders glimmer-tui directly —
   keep that; no nodecode-style term layer rebuild).
2. Headless parity: every command answers outside the terminal (faraday.harness.headless
   already exists; extend per command).
3. Keyboard-first audit: every sheet reachable and operable without the mouse.

## 5. Phase 4 — triangulation + soak (ongoing)

1. BDD feature per component (jolt-gherkin, `make spec`); pure fns get unit tests
   (the convergence/rescue pattern: spec + deftest + application path).
2. Operator soak: daily driving; every UX flaw found gets a feature before a fix.
3. Failure injection: TUI faults never garble the live screen (the 402-stack-trace
   lesson); faults surface as notices, like nodecode's `with-slash-notice`.

---

## Constraints (carried from project memory)

- Git deps: full SHA only; floor bumps need the CI yml check.
- No upstream jolt contributions — all component work lands in the fork.
- 500-line module rule — components split into small namespaces.
- Check widget vocabulary before building (the datastar lesson).
- jolt floor 0.8.32 satisfied (installed v0.8.32).

## Effort summary

| Phase | Scope | Estimate |
|---|---|---|
| 0 | pin bump + terminal surface | ~1h |
| 1 | alternate screen, mouse, theme substrate | 1–2 days |
| 2 | 9 operator-surface components | 2–3 weeks |
| 3 | integration + headless parity | ~1 week |
| 4 | triangulation + soak | ongoing |
