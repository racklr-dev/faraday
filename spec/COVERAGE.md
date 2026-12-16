# Spec ↔ test coverage map

The spec (`spec/*.feature`, run by `make spec`) is the canonical behavioral
contract; unit tests (`*/test/*_test.clj`, run by `make test`) are the
implementation proofs. Every scenario carries `@covered-by <ns/fn>` naming the
code it exercises. This file is the alignment ledger: which test file proves
which feature, and which test files still lack a feature (the gap backlog).

## Features and their proving tests

| feature | proving test(s) |
|---|---|
| policy.feature | agent/test/faraday/policy_test.clj, agent/test/faraday/mw_test.clj |
| guard.feature | harness/test/faraday/chat_test.clj (guard section) |
| recall.feature | harness/test/faraday/recall_test.clj |
| self.feature | harness/test/faraday/self_test.clj |
| ensemble.feature | harness/test/faraday/ensemble_test.clj |
| turn.feature | agent/test/faraday/turn_test.clj, harness/test/faraday/chat_test.clj |
| exit_hygiene.feature | harness/test/faraday/exit_log_test.clj, harness/test/faraday/batching_test.clj |
| calculus.feature | calculus/test/faraday/calculus/{budget,summary,prune}_test.clj |
| ledger.feature | ledger/test/faraday/ledger_test.clj |
| contracts.feature | contracts/test/faraday/contracts_test.clj |
| exec.feature | harness/test/faraday/tools_test.clj (mutating-shell) |
| memory.feature | memory/test/faraday/memory_test.clj |
| memo.feature | memo/test/faraday/memo_test.clj |
| thread.feature | thread/test/faraday/thread_test.clj |
| taskboard.feature | harness/test/faraday/harness_test.clj (task section) |
| image.feature | harness/test/faraday/image_test.clj |
| console.feature | harness/test/faraday/tui_*_test.clj (pending — no headless TUI assert yet) |
| llm_providers.feature | harness/test/faraday/llm_anthropic_test.clj, harness/test/faraday/llm_test.clj, harness/test/faraday/llm_stream_real_test.clj |
| local_providers.feature | harness/test/faraday/models_test.clj |
| convergence.feature | harness/test/faraday/convergence_test.clj |
| status.feature | harness/test/faraday/status_test.clj |
| thought.feature | harness/test/faraday/thought_test.clj |
| sandbox_memory.feature | harness/test/faraday/sandbox_memory_test.clj |
| batching.feature | harness/test/faraday/batching_test.clj |
| headless.feature | harness/test/faraday/headless_test.clj |
| console_m0_board_leaf.feature | harness/test/faraday/harness/cycle_test.clj |
| console_m1_test_harness.feature | console/test/faraday/handler_test.clj (door section), console/test/faraday/session_test.clj, harness/test/faraday/harness/console_session_test.clj |
| console_m2_navigation.feature | console/test/faraday/tabs_test.clj (route-table lockstep), console/test/faraday/handler_test.clj (deep-link $view seeding), harness/test/faraday/harness/console_routes_test.clj |
| console_m3_chat_sessions.feature | harness/test/faraday/harness/console_chat_test.clj (fold lockstep canary + round-trip), console/test/faraday/chat_test.clj (handler round-trip), harness/test/faraday/console_chat_spec.clj (writ) |
| console_m4_composer.feature | harness/test/faraday/harness/console_composer_test.clj (composer state proofs), console/test/faraday/composer_test.clj (handler round-trip), harness/test/faraday/console_composer_spec.clj (writ) |
| console_m5_control_plane.feature | harness/test/faraday/harness/console_control_plane_test.clj (surface proofs), console/test/faraday/control_plane_test.clj (handler reads), harness/test/faraday/console_control_plane_spec.clj (writ) |
| console_m6_checkpoints_export.feature | harness/test/faraday/harness/console_export_test.clj (bundle/checkpoint proofs), console/test/faraday/export_test.clj (handler round-trip), harness/test/faraday/console_export_spec.clj (writ) |
| cells_m7b_registry.feature | harness/test/faraday/harness/cells_registry_test.clj (pure-seam proofs), cells/test/faraday/cells_test.clj (impure registry round-trips), harness/test/faraday/cells_registry_spec.clj (writ) |
| cells_loader_provides.feature | cells/test/faraday/cells_step_test.clj (loader boot proofs), harness/test/faraday/cells_loader_spec.clj (writ) |
| cells_marketplace_index.feature | harness/test/faraday/cells_marketplace_spec.clj (writ: the pure seed), cells/test/faraday/cells_marketplace_step_test.clj (seed index, hub browse/check-update, install round-trip proofs) |
| cells_first_shareable.feature | harness/test/faraday/cells_shareable_spec.clj (writ: the pure seam), cells/test/faraday/cells_shareable_step_test.clj (hermetic build -> install -> load proofs) |
| cells_m8_marketplace_surface.feature | harness/test/faraday/cells_surface_spec.clj (writ: the pure seam), cells/test/faraday/cells_surface_step_test.clj (compare-flow and round-trip proofs) |

## Gap backlog (test files with no feature yet)

Grouped by subsystem, in rough value order. Each is a candidate `spec/<name>.feature`.

### Control plane (highest value)
- core/test/faraday/plane_test.clj, plane_wiring_test.clj, plane_e2e_test.clj —
  the Cedar gate/plane (authorization + admission).
- fanout/test/faraday/fanout_test.clj, fanout_integration_test.clj — the
  report/stream runtime.
- rap/test/faraday/rap_test.clj — the tool server (MCP/streaming).

### Agent loop (the loop-as-data spine)
- agent/test/faraday/{agent,loop,model,scheduler,scheduler_fanout,harness}_test.clj —
  the manifest→middleware loop, routed model step, and scheduler.

### Chat / model transport
- harness/test/faraday/llm{,_stream_real,_stream_scenari,_unit}_test.clj,
  llm_test.clj, stream_test.clj — the curl/SSE transport + stream fold.
- harness/test/faraday/model_proposer_test.clj, config_test.clj,
  settings_test.clj — provider/model resolution.

### Session / memory wiring
- harness/test/faraday/session_test.clj, cells_loop_test.clj,
  supervisor_test.clj, stall_test.clj, gates_test.clj, functional_test.clj.

### Tool dispatch
- harness/test/faraday/commands_test.clj, tools_test.clj,
  sandbox_functional_test.clj.

### Console / TUI (cosmetic — console.feature is already @stub)
- console/test/faraday/{handler,session}_test.clj — proven by
  console_m1_test_harness.feature (the door; wired into make test).
- console/test/faraday/{tabs,edn_chain}_test.clj — proven by console.feature
  (the dashboard/board scenarios; wired into make test).
- harness/test/faraday/{console,dialog,footer,themes}_test.clj,
  tui_{commands,dialog,fold_copy,polish,run_spawn_fork,scroll_follow,settings,sheets}_test.clj.

## Convention

Adding a new behavior: (1) write the `Given/When/Then` in a `spec/*.feature` with
`@covered-by <ns/fn>` on the scenario; (2) write/point the unit test at it; (3)
`make ci` runs both. A red spec names the exact scenario; a red unit test names
the exact fn.

### The three coverage tags (the traceability ladder)

A scenario can carry any mix of three tags, each naming one rung:

- `@covered-by ns/fn` — names the code the Gherkin step drives (the behavior).
- `@covered-by-writ ns` — names a property law `make check` proves (the
  invariant).
- `@covered-by-test ns/var` — names a `clojure.test` `deftest` var `make check`
  runs (the implementation proof). The test ns must be `require`-able from the
  harness (`make check`'s classpath), and the ns name must map to its file path
  (`faraday.thread-test` -> `thread_test.clj`); add the module's `test/` dir to
  `harness/deps.edn` `:paths` to expose it.
