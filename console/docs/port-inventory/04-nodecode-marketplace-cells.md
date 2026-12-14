;;;; 04 — nodecode marketplace, cells, and import/export inventory
;;;; Fork A of the faraday/console port survey, 2026-12-10. All paths under
;;;; /home/jm/projects/jolt/nodecode unless stated. Read-only survey.

## The question answered

What nodecode has that makes its cells shareable, enable-able, and
installable across user instances — and what of it faraday/console should
carry when the operator wants "a marketplace of faraday cells I can share".

## 1. What a cell is (the shareable unit)

docs/cells-reference.mdx:9-27 — a cell is a folder under ~/.nodecode/cells/
carrying an .asd file. Kinds:

| Kind | What it is |
| --- | --- |
| Layer | the agent's kept definitions, one file each, under git |
| Made | agent-built: <you>-NAME/, cell.lisp + NAME.lisp, its own git repo |
| Peripheral | any other cell; exports start-cell the gateway calls |
| Library | a folder with no start-cell; loads, starts nothing |
| Knowledge | memories/skills, <name>-memory/, listed never loaded |

Rules (cells-reference.mdx:11-17):
- A folder that is present is on. Every process loads it at boot.
- Remove the folder to remove the cell.
- No config key names cells (`addons` ignored with a warning).
- Full authority over the host.
- Each profile has its own cells/ folder.

The cell's declaration (src/engine/turn.lisp:122-139, docs/cell-api.mdx):
one (define-cell NAME ...) in cell.lisp with clauses (:command, :tool NAME
SCHEMA FN, :help TOPIC, :hook POINT FN, :route PATH FN, :start, :section
settings). new-cell makes the folder as a git repository of its own; each
write is one commit; :source links a user's own folder instead.

## 2. Sharing model: git, not a registry

docs/cells-reference.mdx:49 — "The cell is a git repository of its own:
push it anywhere to share it, and Install from git takes it in elsewhere."
docs/cells.mdx:23 — "A cell is a git repository. Push it anywhere to share
it." docs/cell-api.mdx:571-575 "Test and share | git push the folder to any
remote."

Install from git (cells-reference.mdx:164-171):
    git clone <url> ~/.nodecode/cells/<name>
loads at the next launch. That is the whole mechanism — no registry required.

## 3. The Hub: nodecode's actual marketplace

cells-reference.mdx:131-162. Cells outside the release are listed in two
JSON indexes fetched from the hosted site:

| Index | URL | Override |
| --- | --- | --- |
| Nodecode's own | https://nodecode.ai/dl/cells/index.json | $NODECODE_HUB_INDEX |
| Community | https://nodecode.ai/cells/community.json | $NODECODE_COMMUNITY_INDEX |

Entry fields: name, git (HTTPS only), commit (full id, pinned),
description (from the .asd), license, depends_on (from the .asd),
platforms (linux/macos/windows), path (folder inside the repo).

Install checks (cells-reference.mdx:148-158):
- HEAD is the pinned commit.
- The primary system has the entry's name, description and depends_on.
- The clone holds no symbolic link.
- Every dependency is found.
- No git hook runs. No submodule is fetched.

A hub cell gets a .hub marker file and is never moved from its pinned
commit (cells-reference.mdx:160-162). The marketplace repo itself
(nodecode-marketplace) is a separate hosted web app — only its QA collector
routes are referenced from this repo (src/cells/qa/README.md:81-84); there
is no checkout under ~/projects. So the client side is all that ships here.

## 4. Enable / disable / update

Turn one on (cells-reference.mdx:81-103):
- Shell /cells + Space; Web Settings > Cells tab; CLI `nodecode add nc://NAME [--yes]`.
- Hub cell: repo, pinned commit and contents shown first, installs on yes.
- Running: on at once in every attached shell; stopped: loads next launch.
- Shipped cells install as symlinks into the build's folder.

Turn one off (cells-reference.mdx:110-129):
- Symlink/copy/hub-clone: folder removed, cell stops.
- Refused when another installed cell depends on it.
- Own/agent-made folders: kept, a .off marker put in, boot skips it; Space
  toggles back on. Web Cells tab has no switch for those.
- Config alternative: "NAME": { "enabled": false } in the cell's section,
  then (restart-cells) / (restart-cells "NAME").
- Code stays loaded until restart after turning off.

Updates (cells-reference.mdx:188-200):
- Shipped cells follow the binary (symlink re-pointed, copy remade, stale
  removed with a boot line).
- Hub cells stay at their pinned commit.
- Own + hub cells compile to ~/.cache/nodecode/peripherals/<build stamp>/
  <folder>/<content key>/ — content key digests folder location, visible
  files, dependency keys and system identities (cell-content-key). Unreadable
  ancillary file fails the load, no stale cache served.

Loading order (cells-reference.mdx:202-208): folders registered; deps
first; alphabetical; layers after every peripheral.

Backend routes (src/gateway/control.lisp:362-571):
- cells-json (:487) lists installed + offers for the web Cells tab.
- cell-row (:424-444) marks source: "hub" | "shipped" | "own" | "gone",
  and which index offers it.
- Hub index read on a route of its own (:371); hub-offers-for (:557) merges
  hub entries; refuses install when "the hub moved ... since it was read"
  (:562); hub-clone-behind / move-hub-clone re-pin an older clone (:567-571).

## 5. Profile export / import — whole instances as archives

docs/profiles.mdx (verbs table ~:60-75, src/organism/profile.lisp):

| Verb | Does |
| --- | --- |
| export NAME PATH [--whole] | Writes NAME's home to a tar.gz |
| import PATH [--name NAME] | Makes a profile from an exported archive |
| install URL [--name NAME] | Makes a profile from a git repository |
| update NAME | Pulls an installed profile's repository |

What the archives hold (docs/files.mdx:89-104, :565-585):
- Plain export ("Export its home… settings and cells, without its store
  and keys"): config.jsonc (may carry the setup-time api_key), layer cells,
  memory cells (linked or cloned), NO history.db, NO operator-token.
- --whole ("Export it whole… its keys and a copy of its store with it"):
  adds auth.json and a copy of history.db. docs/files.mdx:574-578 warns:
  sending a --whole backup "holds auth.json and every session you had" —
  use plain export to share a setup.
- Import brings either back as a profile; `profile install URL` is the git
  variant — an entire nodecode home as a repository. This is nodecode's
  answer to "running instances across VMs": clone the profile repo onto
  another box, update pulls it.

TUI flows (src/tui/commands/dispatch.lisp:1025-1161): "Bring a profile in"
opens an archive picker (nlk:profile-command (list "import" path)); "Export
its home…" and "Export it whole…" write tar.gz paths via profile-command.

## 6. /import and POST /api/import — migrating foreign agent homes

This subsystem (src/import/, 5,281 lines) is NOT the marketplace: it is the
first-run wizard that takes over other coding agents' homes.

- worlds.lisp:1-60,~60-140 — *agent-worlds*: a DATA table of harnesses an
  operator may arrive from (claude, gemini, qwen, pi, crush, cline,
  windsurf, kiro, dotagents, openclaw, commandcode, nodecode's retired
  memory/+skills/). Each row: name, label, roots, evidence, last-used,
  skip/enter, retire, tally, takeover-unit. detect-agent-worlds is one
  PROBE-FILE per evidence path — safe on the first frame, before any folder
  loads.
- shape.lisp:1-8 — readers per SHAPE not per world: the ecosystem's small
  set of artifact shapes (settings json, JSONL transcripts, ledgers...).
- home.lisp:1-8, :440 — which files are worth opening; the trail skips
  "skills" "plugins" "marketplaces" "agents" folders (other agents' own
  marketplaces are left alone).
- plan.lisp (1,582 lines) — what maps, through which seam, and the report;
  plan-json answers the wizard.
- seams.lisp:1-8 — an import never writes a destination itself; every piece
  lands through the seam that owns it (NLE:CONFIG-SET, auth writer, folder
  verbs), so imported facts are indistinguishable from operator-set ones.
- tally.lisp — which models a home ran and how much; picks the default.
- transcripts.lisp — foreign conversations as exchanges with their clock.
- takeover.lisp:1-30 — stops a foreign harness's running gateway (its bot
  would fight ours); the watch turns held bot sections back on once the
  foreign gateway is gone for two looks.
- catalog.lisp — credential vocabulary from models.dev (model ids/keys).
- api.lisp:296-333 — POST /api/import {method, source, only, without,
  overwrite, keep_running, stream}: methods plan / apply / scan / verify.
  stream true answers as SSE events (stream-import :213-250, item + result
  events, 10 s pings). verify = one small request to the default target,
  secrets redacted. sources-dialog answers --sources/--remove: repositories
  held, each with its skills and MCP servers.
- api.lisp entry: stop-watch stops the bounded watch worker.

## 7. "Evolutions" — what nodecode actually calls them

The word "evolution" appears nowhere in the repo. The operator's "evolutions"
maps onto three real mechanisms:
- generation.lisp:1-14 — a GENERATION is a numbered manifest of the whole
  self: binary version + one row per folder (layer commit, shipped links,
  hub pins). Sealed, nameable, listable, (rollback N) restores. The binary
  is generation 0.
- images.lisp:1-18 — /snapshot saves a heap (~/.nodecode/snapshots/NAME/:
  executable + manifest.json). Held wherever the organism stood, secrets
  included, 0700/0600, NEVER leaves the machine. This is nodecode's .jimg
  equivalent — and the contrast matters: jolt's jimg images are portable,
  nodecode's snapshots are deliberately not.
- The layer's git history (one commit per keep) plus evolve.lisp's floor
  lock (kernel package owned, mutation refusals recorded).

## 8. What faraday/console should carry

1. Cell-as-unit: a faraday "cell" = a folder with a manifest (faraday's
   analog of cell.lisp/.asd: tool/command/route clauses or a Clojure
   ns+deps), under git, present-on/removed-off, its own repo.
2. Hub index: one JSON index (name, git, commit, description, license,
   depends_on, platforms, path) served by the operator's own marketplace
   service; client fetches, shows, and installs pinned clones with the same
   five install checks. .hub marker; never auto-move a pin.
3. Enable surface: console route + web toggle (nodecode's Cells tab pattern,
   control.lisp:362-571), plus .off marker and "enabled": false analog.
4. Instance portability: profile export/import (tar.gz, --whole split) and
   profile install-from-git map directly onto "running instances across
   VMs": export a faraday home (config + cells + threads), install URL on
   another VM, update pulls. faraday's .jimg world dump (harness image.clj,
   tier 3) is the portable-state piece nodecode refuses to make portable —
   combine: git for the cells/config, jimg for the live world.
5. Import wizard: faraday needs none of the foreign-agent worlds table; keep
   only the shape/seams discipline (import writes through owning seams, plan
   before apply, SSE streaming, verify method) for its own archive import.
6. Keep OUT: the hub's dependency on nodecode.ai, the QA telemetry collector,
   the worlds/takeover machinery, composer sigils.

## Pointer index

- docs/cells-reference.mdx:9,28,49,68,81,110,131,164,188,202
- docs/cells.mdx:23; docs/cell-api.mdx:59,69,571-575
- docs/profiles.mdx verbs table; docs/files.mdx:89-104,565-585
- src/import/: api.lisp:186-343, worlds.lisp:1-198, plan.lisp, seams.lisp,
  shape.lisp, home.lisp:440, source.lisp, takeover.lisp, tally.lisp,
  transcripts.lisp, catalog.lisp
- src/organism/: cells.lisp, generation.lisp:1-14, images.lisp:1-18,
  evolve.lisp:1-33, made-cells.lisp, profile.lisp
- src/gateway/control.lisp:362-571
- src/cells/web/cell.lisp:1-30,74; src/cells/qa/README.md:81-84;
  src/cells/link/cell.lisp:1-20 (phone relay /link, wss://uplink.nodecode.ai)
- src/tui/commands/dispatch.lisp:1025-1161
- src/engine/turn.lisp:122-139 (define-cell contract)
