# Faraday tools

Auto-generated from the live tool registry (`tools/all-tool-specs`). Regenerate with `make docs`.

## run_shell

run a shell command in the sandbox (cwd = this project dir)

Args: `{:argv ["cmd" "arg" ...]}`

Parameters:

```json
{:type "object", :properties {:argv {:type "array", :items {:type "string"}}}, :required ["argv"]}
```

## run_jolt

evaluate jolt (Clojure) code in the sandbox; returns what it prints

Args: `{:code "(println (range 5))"}`

Parameters:

```json
{:type "object", :properties {:code {:type "string"}}, :required ["code"]}
```

## read_file

read a file, or a line range, from the project — use for targeted reads instead of sed -n

Args: `{:path rel/or/abs :start 10 :end 30}`

Parameters:

```json
{:type "object", :properties {:path {:type "string"}, :start {:type "integer"}, :end {:type "integer"}}, :required ["path"]}
```

## edit_file

replace one exact string in a file with another — errors unless :old matches exactly once (prefer this over sed -i)

Args: `{:path ... :old exact-existing-text :new replacement}`

Parameters:

```json
{:type "object", :properties {:path {:type "string"}, :old {:type "string"}, :new {:type "string"}}, :required ["path" "old" "new"]}
```

## write_file

write the whole file at :path with :content (creates parent dirs, overwrites)

Args: `{:path ... :content ...}`

Parameters:

```json
{:type "object", :properties {:path {:type "string"}, :content {:type "string"}}, :required ["path" "content"]}
```

## grep

regex-search the project (or :path) for :pattern, returning path:line: text — prefer over run_shell grep

Args: `{:pattern regex :path rel/or/abs :glob "*.clj" :context 2 :ignore-case true :max 200}`

Parameters:

```json
{:type "object", :properties {:pattern {:type "string"}, :path {:type "string"}, :glob {:type "string"}, :context {:type "integer"}, :ignore-case {:type "boolean"}, :max {:type "integer"}}, :required ["pattern"]}
```

## outline

map a file's top-level forms to line ranges (L..R head name) — read this before read_file of a specific range

Args: `{:path rel/or/abs}`

Parameters:

```json
{:type "object", :properties {:path {:type "string"}}, :required ["path"]}
```

## webfetch

fetch a URL over http/https — runs in the sandbox under the egress allow-list; use instead of curl/wget in run_shell

Args: `{:url "https://..."}`

Parameters:

```json
{:type "object", :properties {:url {:type "string"}}, :required ["url"]}
```

## list_tools

list every available tool with its args shape

Args: `{}`

Parameters:

```json
{:type "object", :properties {}}
```

## cells

list the standing Context cells (note lines) that ride every request

Args: `{}`

Parameters:

```json
{:type "object", :properties {}}
```

## cell_add

add a standing Context cell: a one-line :note + the full :body text (survives restarts)

Args: `{:note one-line-summary :body full-text}`

Parameters:

```json
{:type "object", :properties {:note {:type "string"}, :body {:type "string"}}, :required ["note"]}
```

## cell_show

show one Context cell's full body by seq

Args: `{:id 3}`

Parameters:

```json
{:type "object", :properties {:id {:type "integer"}}, :required ["id"]}
```

## cell_drop

drop Context cells by seq (keep the rest)

Args: `{:ids [2 3]}`

Parameters:

```json
{:type "object", :properties {:ids {:type "array", :items {:type "integer"}}}, :required ["ids"]}
```

## cell_keep

keep only these Context cells by seq (drop the rest)

Args: `{:ids [1 2]}`

Parameters:

```json
{:type "object", :properties {:ids {:type "array", :items {:type "integer"}}}, :required ["ids"]}
```

## loop_get

show the loop manifest (the editable working rules + turn budget)

Args: `{}`

Parameters:

```json
{:type "object", :properties {}}
```

## loop_set

rewrite the editable loop surface: :rules [strings] and/or :turn-budget int

Args: `{:rules ["..."] :turn-budget 96}`

Parameters:

```json
{:type "object", :properties {:rules {:type "array", :items {:type "string"}}, :turn-budget {:type "integer"}}}
```

## sandbox_status

the sandbox microVM state: warm/cold, ip, and the egress allow-list (the tools actually run in this VM, so this — not pool_stats/vm_start — is the right thing to check)

Args: `{}`

Parameters:

```json
{:type "object", :properties {}}
```

## sandbox_memory

the sandbox guest's memory. {:memory-mib N} re-boots it at N MiB: libkrun sets RAM at boot and cannot resize, so the current guest is terminated and a new one boots, losing its in-VM state. Bounds 256..8192 MiB by default, or sandbox.max_memory_mib if the operator raised it. Omit :memory-mib to report the current allocation instead of changing anything.

Args: `{:memory-mib 2048}`

Parameters:

```json
{:type "object", :properties {:memory-mib {:type "integer"}}}
```

## eval_self

evaluate a Clojure form in the running faraday harness itself — redefine faraday's own functions (hot-reload). Use it to fix the harness's behavior; use fully-qualified names like (defn faraday.harness.tools/foo ...).

Args: `{:code "(defn ...)"}`

Parameters:

```json
{:type "object", :properties {:code {:type "string"}}, :required ["code"]}
```

## improvements

list the harness's learned improvement notes (summary + the commands/examples/reasons) — check these before re-deriving a past fix

Args: `{}`

Parameters:

```json
{:type "object", :properties {}}
```

## improvement_show

show one improvement note in full: summary, problem, reason, pathway, commands, examples

Args: `{:id "..."}`

Parameters:

```json
{:type "object", :properties {:id {:type "string"}}, :required ["id"]}
```

## session_recall

search the full session history (INCLUDING entries dropped by compaction), or expand a #N summary ref — the ledger keeps every turn, so recall can re-open what was folded away

Args: `{:query "egress dhcp"} | {:ref "#12"} | {:recent 25}`

Parameters:

```json
{:type "object", :properties {:query {:type "string"}, :ref {:type "string"}, :page {:type "integer"}, :recent {:type "integer"}}}
```

## board

kanban board grouped by status

Args: `{}`

Parameters:

```json
{:type "object", :properties {}}
```

## task_list

list tasks, optionally filtered by status

Args: `{:status "open"}`

Parameters:

```json
{:type "object", :properties {:status {:type "string"}}}
```

## task_add

add a task to the board

Args: `{:title "..." :scope "rel/path" :body "..." :priority "normal|high|low"}`

Parameters:

```json
{:type "object", :properties {:title {:type "string"}, :scope {:type "string"}, :body {:type "string"}, :priority {:type "string"}}, :required ["title"]}
```

## task_show

show one task by id

Args: `{:id "faraday-..."}`

Parameters:

```json
{:type "object", :properties {:id {:type "string"}}, :required ["id"]}
```

## task_set_status

move a task (open|in_progress|blocked|backlog|done|cancelled)

Args: `{:id "..." :status "in_progress"}`

Parameters:

```json
{:type "object", :properties {:id {:type "string"}, :status {:type "string"}}, :required ["id" "status"]}
```

## task_set_body

rewrite a task's body text in place (e.g. clear a stale blocker note)

Args: `{:id "..." :body "..."}`

Parameters:

```json
{:type "object", :properties {:id {:type "string"}, :body {:type "string"}}, :required ["id" "body"]}
```

## scope_list

list the project's folder scopes

Args: `{}`

Parameters:

```json
{:type "object", :properties {}}
```

## hook_list

list guardrail hooks

Args: `{}`

Parameters:

```json
{:type "object", :properties {}}
```

## hooks_for

resolve the hooks a scope path injects

Args: `{:rel-path "src/db"}`

Parameters:

```json
{:type "object", :properties {:rel-path {:type "string"}}}
```

## snapshot

save this session's transcript + facts as a portable jolt image (.jimg)

Args: `{}`

Parameters:

```json
{:type "object", :properties {}}
```

## restore

load a jolt image (.jimg) back into this session's transcript

Args: `{:path ".faraday/session/snapshot.jimg"}`

Parameters:

```json
{:type "object", :properties {:path {:type "string"}}, :required ["path"]}
```

## skills

list the loaded skills (scoped tools/*.clj bundles: tools + guidance + hooks)

Args: `{}`

Parameters:

```json
{:type "object", :properties {}}
```

## load_skill

load a tools/*.clj file, registering its tools + hooks as new tools

Args: `{:path "tools/git-ops.clj"}`

Parameters:

```json
{:type "object", :properties {:path {:type "string"}}, :required ["path"]}
```

## run_workflow

run a mycelium workflow: an EDN manifest {:cells {ref cell-id} :pipeline [ref..]} over :input data, invoking each cell's handler in pipeline order (first ref must be :start)

Args: `{:manifest {:cells {:start :some/cell} :pipeline [:start]} :input {:x 1}}`

Parameters:

```json
{:type "object", :properties {:manifest {:type "object"}, :input {:type "object"}}, :required ["manifest"]}
```

## read_page

read one page of the active context projection (page 0 = TOC) — works only while a :projection :paginate run is active

Args: `{:page 3} | {:page 3 :batch 3} | {:section "Security"} | {:memo "<key>" :offset 0 :len 512}`

Parameters:

```json
{:type "object", :properties {:page {:type "integer"}, :batch {:type "integer"}, :section {:type "string"}, :memo {:type "string"}, :offset {:type "integer"}, :len {:type "integer"}}}
```

## context_edit

edit the active context projection's working set (needs :projection :paginate): {:op "drop" :pages [2 3]} removes settled pages, {:op "keep" :pages [...] } keeps only the listed pages, {:op "recall" :pages [...] } returns dropped pages verbatim, {:op "list"} shows active vs dropped

Args: `{"op": "drop", "pages": [2,3]} | {:op "keep" :pages [0 1]} | {:op "recall" :pages [2]} | {:op "list"}`

Parameters:

```json
{:type "object", :properties {:op {:type "string"}, :page {:type "integer"}, :pages {:type "array", :items {:type "integer"}}}}
```

## workflow_list

list the workflow manifests in .faraday/workflows

Args: `{}`

Parameters:

```json
{:type "object", :properties {}}
```

## workflow_show

show one workflow manifest by name

Args: `{:name "taskboard-drain"}`

Parameters:

```json
{:type "object", :properties {:name {:type "string"}}, :required ["name"]}
```

## workflow_run

run a workflow manifest (inline :manifest or :name from .faraday/workflows) bounded by :timeout-ms — never hangs the turn

Args: `{:manifest {:cells {:start :some/cell} :pipeline [:start]} :input {:x 1} :timeout-ms 120000} | {:name "taskboard-drain"}`

Parameters:

```json
{:type "object", :properties {:manifest {:type "object"}, :name {:type "string"}, :input {:type "object"}, :timeout-ms {:type "integer"}}}
```

## workflow_drain

work down the taskboard: poll -> work -> settle with a bounded retry loop; DRY by default, :apply true moves the board

Args: `{:apply true :max-rounds 8 :max-retries 2 :allow-more true}`

Parameters:

```json
{:type "object", :properties {:apply {:type "boolean"}, :max-rounds {:type "integer"}, :max-retries {:type "integer"}, :allow-more {:type "boolean"}}}
```

## cell_register

register a mycelium workflow cell (not a Context cell) so a workflow manifest's :cells can resolve it: :body is {:command "sh -c ..."} | {:script "path"} | {:value {...}} — a command/script cell runs the process (cwd = project root, data-blind) and its stdout rides the workflow data; registered live + persisted to .faraday/mycelium-cells for boot reload

Args: `{:cell "halo-health/probe" :doc "probe the box" :body {:script "scripts/halo-health.sh"} :timeout-ms 30000}`

Parameters:

```json
{:type "object", :properties {:cell {:type "string"}, :doc {:type "string"}, :body {:type "object"}, :timeout-ms {:type "integer"}}, :required ["cell" "body"]}
```

## cell_unregister

remove a mycelium workflow cell from the live registry and .faraday/mycelium-cells

Args: `{:cell "halo-health/probe"}`

Parameters:

```json
{:type "object", :properties {:cell {:type "string"}}, :required ["cell"]}
```

## cell_registry

list the live mycelium workflow cells (ids + which are persisted) — the ids a manifest's :cells resolve against

Args: `{}`

Parameters:

```json
{:type "object", :properties {}}
```
