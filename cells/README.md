# faraday/cells — the cell registry and marketplace

A **cell** is a folder of Clojure — tools, commands, hooks, routes, settings —
that travels as a git repo pinned at a commit, or as a tarball, and declares
itself through `:faraday/cell` in its `deps.edn`:

```edn
{:paths ["src"]
 :faraday/cell {:name "my-cell"
                :version "0.1.0"
                :description "what it does"
                :license "EPL-2.0"
                :min-runtime "0.8.32"
                :provides {:tools ["my-cell/hello"]
                           :commands ["/hello"]}}}
```

## Use

```clojure
;; deps.edn
racklr-dev/faraday-cells {:local/root "../cells"}
```

```clojure
(require '[faraday.cells :as cells]
         '[faraday.cells.install :as install]
         '[faraday.cells.hub :as hub])

(install/install! {:git "https://github.com/racklr-dev/my-cell"
                   :commit "<full sha>" :name "my-cell"})
(cells/list-cells)          ;; installed cells with pins and provides
(cells/disable! "my-cell")  ;; .off marker, folder stays
(hub/add-source! "https://raw.githubusercontent.com/racklr-dev/faraday-marketplace/main/cells.edn")
(hub/browse)                ;; marketplace entries
(hub/install-from-index! (first (hub/browse)))
```

CLI (from this dir): `jolt run -m faraday.cells.cli list`.

## The marketplace

An index is nodecode's hub shape — `{:format 1 :cells [{:name :git :commit
:path? :description :license ...}]}` — served as EDN from a git repo
(`cells.edn` at its root), an https URL, or a local path. Sources register
under `~/.faraday/hub/sources.edn`; every fetch is cached for offline browse.
Install verifies the pinned commit and refuses symlinks, hooks, and
submodules before anything lands.

## Namespaces

- `faraday.cells` — the store: manifest, markers, list, enable/disable
- `faraday.cells.install` — clone-at-pin, checks, update, remove
- `faraday.cells.hub` — index sources, browse, install-from-index, check-update
- `faraday.cells.bundle` — tarball export/import with sha256
- `faraday.cells.cli` — the command line
