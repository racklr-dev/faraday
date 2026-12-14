# dsh-superagent — share / export / cluster inventory (Fork D)

Scope: what is shareable or exportable in dsh-superagent, how its instances cluster
(podman-compose + Forgejo), and what faraday/console should borrow for its own
cell import/export, marketplace, and cross-VM instance story. Companion to
`02-dsh-superagent-web.md` (which inventories the app itself); this doc only covers
the share/cluster/deploy axis.

Two checkouts exist:

- `/home/jm/projects/jolt/dsh-superagent-prototype` — clean upstream clone
  (`deepseek-ai/dsh-superagent-prototype`, one commit `8c32a9d`), no `deploy/`.
- `/home/jm/projects/js/dsh-superagent-prototype` — the working copy where the local
  cluster was built; `deploy/` lives there (partly gitignored: `.gitignore` excludes
  `deploy/forgejo-data/`, `deploy/config/`, `deploy/e2e/.env`, screenshots, etc.).

---

## 1. What is shareable / exportable

### 1.1 The bundle is the unit of sharing — a declarative manifest + content files

`package.json` (jolt checkout):

- `files` (:22) — what a published bundle carries: `lib`, `cordis.patch.yml`,
  `locale/*.json`, `README.md`, `prompts`, `skills`. Build output (`lib/`) is
  included; source is not.
- `dsh` block (:30-45) — the manifest: `bundle.patch: ./cordis.patch.yml`,
  `client.platform: web` with six injected `@deepseek-ai/dsh-client-ui-*` packages,
  `manifestVersion: 1`. This is the machine-readable "what this cell is" record.
- `engines.dsh` (:55) — runtime floor, analogous to jolt's `:jolt/min-version`.

`cordis.patch.yml` (193 lines) is the declarative instance shape: a list of `- insert:`
rows with `id`/`name`/`config`/`disabled` and `!!js` conditionals. It inserts the three
plugins and defines two agent presets (`dsh-superagent-worker`, `dsh-superagent-router`)
as nested plugin rows with 5 s foreground-command caps. `examples/profile.cordis.patch.yml`
is the minimal profile-level counterpart: webserver host/port + `dsh-superagent.stateDir`.

**Take for faraday:** a faraday "cell" should be exactly this shape — a declarative
manifest (deps, presets, config rows, min-version) plus content files (prompts/skills/
locale), packagable and installable by reference. The `files` + `dsh.bundle.patch` pair
is the jolt analogue of a published jolt library (`:git/url` + `:git/sha` pins,
`:jolt/provides`, see `publish-jolt-library` memory).

### 1.2 Content units are plain validated text files

- `prompts/` — 13 `.md` files (orchestrator, worker, admission, dispatch, handoff×3,
  replies, shared, subscriptions, team, work, cli), written one sentence per line
  "for readable diffs" (`src/app/skill-files.ts:26-30` docstring; `promptFile` joins
  lines within paragraphs).
- `skills/` — two `SKILL.md` files with YAML frontmatter `name`/`description`;
  `src/app/skill-files.ts:18-24` `load()` parses the frontmatter by regex and throws on
  missing/empty files ("cannot load without it"). Bundled skills: feishu, github.
- `locale/` — `en.json`, `zh.json`; panel copy via `ctx.locale.register(NS, {zh, en})`.

**Take:** prompts and skills are the portable "agent definition"; they ship as text,
validate at load, and diff cleanly. A faraday cell export should carry its prompts and
skills the same way.

### 1.3 Config is versioned snapshots — but there is NO export/import route

- Settings and Prompts are stored as numbered snapshots with a revision pointer in the
  SQLite KV table: `src/app/versions.ts:10-30` (`Versions<V>` class: `revision()`,
  `current()`, `get(revision)`, `save()`, `keep()`). Used for settings history and
  versioned prompt config.
- `src/app/settings-history.ts` computes structured diffs across revisions
  (`SettingsChangeCode` union: ruleAdded/…/blockedCommands, ~20 codes) for panel display.
- API surface (`src/app/api.ts:21-45`): `GET policy/history`, `PUT settings/:block`
  (with `revision` for optimistic concurrency), `PUT prompts` (with `baseRevision`,
  `409 PromptConflict`), `POST prompts/preview`. **No download/export/archive route
  exists** — grep for download/archive/tarball/exportConfig across `src/` finds nothing
  config-shaped.
- Upgrade merge story (`docs/005-panel.md`, Settings/Prompts section): an upgrade that
  changes an overridden default marks it **Default updated**, shows old-vs-new above the
  team's text, and offers **Keep my text** / **Use the new default**. Removed-part
  overrides are dropped on next save.

**Take:** this is the evolution/share primitive worth copying — versioned config with
revision pointers, structured diffs, optimistic-concurrency saves, and an
old-default-vs-local-text merge prompt. A faraday marketplace cell update needs exactly
this: "new default arrived, you changed it, keep mine or take theirs."

### 1.4 State is one SQLite file + work trees — export = copy the volume

- `<stateDir>/orchestrator.sqlite` via `node:sqlite` `DatabaseSync`
  (`src/app/store.ts:2,52,60`), directory-locked with `proper-lockfile`; tables:
  `trigger`, `disposition`, `trigger_thread`, `thread`, `ticket`, `decision`, `effect`,
  `outbox`, `kv`. `SCHEMA_VERSION` only increases; a newer DB refuses to start;
  `src/app/migration.ts` (616 lines) upgrades 10→11 once at start.
- In the container (`deploy/entrypoint.sh`): `/data/state` (orchestrator DB) and
  `/data/work/tickets`, `/data/work/clones` (per-ticket worktrees off a base clone),
  on named volumes `superagent-data` and `superagent-home:/dsh`.
- So "export a whole instance" is: tar the two volumes + the profile patch YAML. There
  is no in-app archive feature (contrast nodecode's profile `export`/`export --whole`
  tar.gz).

### 1.5 Auth and the sharing boundary

- Management API is loopback-only, hard-enforced: `src/app/http.ts:231` throws if
  `ctx.webServer.host !== '127.0.0.1'`; registered as prefix `/orchestrator`
  (:230-247). Same-origin + `x-orchestrator-request: 1` marker header is the whole auth
  story (`sameOrigin`, :77). No tokens/cookies in the orchestrator API itself.
- The DSH web panel in front of it uses a per-launch token URL (30-day cookie); token
  rotates every restart and is read from `podman logs superagent`
  (memory `dsh-superagent-container-facts`, `dsh-web-dashboard-token` skill).
- Cross-machine access is documented as SSH port-forwarding only
  (`deploy/ACCESS.md`: `ssh -L 3000:… -L 3082:… -L 2222:… trixie`). No multi-user or
  cross-instance sharing UI exists.

---

## 2. How instances cluster (podman-compose + Forgejo)

All under `/home/jm/projects/js/dsh-superagent-prototype/deploy/`:

### 2.1 `compose.yaml` — three services on a bridge network (10.17.0.0/24)

- **forgejo** — `codeberg.org/forgejo/forgejo:13`, container `superagent-forgejo`,
  loopback-only ports `127.0.0.1:3000` (web+API, api base `/api/v1`) and
  `127.0.0.1:2222` (ssh). Declarative first-run install via env
  (`FORGEJO__security__INSTALL_LOCK=true`, `SECRET_KEY`, `ROOT_URL`, registration
  disabled); admin/users created by CLI. Data in `./forgejo-data:/data`.
- **superagent** — built from `deploy/Containerfile`, `depends_on: forgejo`, volumes
  `superagent-home:/dsh`, `superagent-data:/data`, plus read-only config mounts
  (`config/forgejo-gh.json` → `/opt/forgejo-gh/config.json`,
  `config/credentials.yaml`, `config/anonymous-user-id`). Port mapping
  `127.0.0.1:3082:4180` — host → socat forwarder → loopback dsh.
  Env split is the key pattern: `DSH_SUPERAGENT_GITHUB_WEB_BASE=http://localhost:3000`
  (human-facing links) vs `DSH_SUPERAGENT_GITHUB_GIT_BASE=http://forgejo:3000`
  (in-cluster git transport).
- **oauth2-proxy** (optional, `profiles: ["sso"]`, port 4180) — SSO front door for the
  panel; panel still keeps its own URL token.

### 2.2 `Containerfile` — two-stage bake of runtime + bundle + profile

- Build stage: `node:22-bookworm-slim` (node 22 only — "dsh's native module loader does
  not support node 24"), `npm install -g @deepseek-ai/dsh@0.2.1-rc.3`; bundle copied to
  `/opt/dsh-superagent` with its own `node_modules` (`pnpm install --frozen-lockfile`);
  profile baked declaratively: `dsh superagent --from-default-profile web --dump-config`
  then `dsh plugin --profile superagent add "link:/opt/dsh-superagent"` + absolute
  symlink + profile patch copy.
- Runtime stage: node 22 slim + `git jq git-lfs socat`; re-links the dsh bin (COPY
  dereferences symlinks and breaks module resolution); copies forgejo-gh wrapper and
  entrypoint. `EXPOSE 3082`.

### 2.3 `entrypoint.sh` — first-boot seeding

Seeds `/dsh/profiles` from the baked `/opt/dsh-home` if absent; re-points the bundle
symlink absolute (pnpm writes relative links that break on copy); mkdirs
`/data/state /data/work/tickets /data/work/clones`; clones the base repo through the gh
credential wrapper; starts `socat TCP-LISTEN:4180 → 127.0.0.1:3082` (:26) because the
management API insists on loopback; `exec dsh --profile superagent --no-open --host
127.0.0.1 --port 3082` (:28).

### 2.4 Forgejo compatibility — the `gh` wrapper

`deploy/forgejo-gh/` (+ `package.json`) is a gh-shaped wrapper translating GitHub API
calls to Forgejo `/api/v1`; `config.local.json` = `{api, token, login}`. Verified
divergences (memory `dsh-superagent-forgejo-compat`): api base `/api/v1` not `/api/v3`;
pagination via `X-Total-Count` + page/limit with NO Link header; no check-runs endpoint
(commit statuses only); issue/comment/user/repo JSON shapes match the source's zod
schemas.

### 2.5 Service wrapper + health model

`scripts/dsh-superagent` (python3, 250 lines, tmux/ps/dsh): `status`/`start`/`restart`
exit **0** healthy, **1** stopped/duplicated/unreachable/runtime-error (restart may
fix), **2** running but a component (e.g. a Source) reports an error, **3** running and
waiting for setup (:4-6). Health fetched from the management API (:82). Control state
lives in `.artifacts/control/profiles/<profile>/` (e.g. `manually-stopped` marker).

### 2.6 E2E cluster tests

`deploy/e2e/` — Playwright, serial, headless, deterministic screenshots
(`playwright.config.ts`: workers 1, retries 0, 120 s timeout). Specs:
`forgejo.spec.ts` (login, repo, issues, pulls), `panel.spec.ts`, `ticket-flow.spec.ts`
(mention → acknowledge → PR → comment delivery; 12-min timeout; re-runnable via
uniquely-titled issues). Panel token read fresh from `podman logs superagent`
(memory `dsh-superagent-e2e-cluster`).

---

## 3. Import/export or sharing UI worth borrowing — verdict

**There is no export/import UI, no catalog, no cross-instance sync in dsh-superagent.**
The DSH host has a plugin manager + market (the worker preset comment in
`cordis.patch.yml` lists "the plugin manager and market" among omitted presets; the
bundle injects its config view into `plugins.row.config`, `src/client/index.tsx:56`),
but that surface is host-side, not this bundle's.

Borrow these five patterns for faraday console:

1. **Bundle-as-cell packaging** (§1.1): manifest + `files` + declarative patch YAML +
   min-version engine floor. Map onto jolt library conventions (`:git/url`+`:git/sha`,
   `:jolt/provides`, awesome-jolt listing) for the marketplace index.
2. **Versioned config with merge-on-upgrade** (§1.3): `Versions` snapshots + revision
   pointer + structured diff codes + "Default updated: keep mine / take theirs". This is
   the cell-evolution story a marketplace needs.
3. **Volume-as-instance export** (§1.4 + §2.1): stateDir SQLite + work trees + profile
   patch = one tarball = a whole instance; SCHEMA_VERSION guard + migration on import.
   Pair with faraday's existing `.jimg` world dump/restore (memory
   `faraday-jolt-image-wiring`) for live-process migration instead of volume copies.
4. **Declarative cluster compose** (§2): forgejo + agent + optional SSO on one bridge
   network, loopback-only exposure, socat forward for loopback-bound APIs, env split for
   web-vs-git bases. A faraday VM-instance template can follow the same shape (this is
   the bridge to Fork C's ensemble/vm-pool work).
5. **Exit-code health contract** (§2.5): 0/1/2/3 service states, one script, one control
   dir — a clean model for console instance health and for "imported instance needs
   setup" gating (`POST setup/check`, `SetupError` problems list, `src/app/setup.ts`).

Also worth noting for navigation (parent task asked): `src/client/route.ts` — typed
`Route` union over `TABS = [overview source trigger eval execution settings]` (:7),
`SETTINGS_GROUPS` (:9), `sessionStorage` route memory with `parseRoute` validation and
HOME fallback; panel registers via three slot injections (`src/client/index.tsx:53-56`:
`main`, `sidebar.panellist`, `plugins.row.config`). `docs/005-panel.md` closes with six
navigation principles (focus, precise definitions, one place per concept, domain
structure, honest state, quiet by default) — a good checklist for console's nav design.
