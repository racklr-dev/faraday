JOLT ?= /home/jm/.local/bin/jolt
KONDO ?= /home/jm/.local/bin/clj-kondo
SPEC_DIR := spec
MODULES := core rap agent ensemble fanout ledger memo memory thread harness console calculus contracts board cells forge

.PHONY: spec check triangulate test ci deps clean kondo

# Lint every module's source + test tree with clj-kondo (the "ruff" step).
# Gates on :unresolved-namespace — an obsolete reference like the old
# faraday.pool (renamed faraday.ensemble) — and on a stale namespace name that
# no longer matches its file. Run before anything else so obsolete references
# never re-enter the tree.
kondo:
	$(KONDO) --lint $(MODULES) --config .clj-kondo/config.edn --fail-level error

# Run the BDD spec (Gherkin feature files -> step definitions).
spec: kondo
	cd harness && $(JOLT) run -m faraday.bdd.run ../$(SPEC_DIR)

# Run writ over every spec namespace a .feature names with @covered-by-writ.
check: kondo
	cd harness && $(JOLT) run -m faraday.bdd.check ../$(SPEC_DIR)

# Triangulation only: every @covered-by-test/@covered-by-writ tag must resolve
# and no test var may be orphaned. Fails fast (exit 3) with file:line before
# any law or test runs — the coverage-integrity gate.
triangulate: kondo
	cd harness && $(JOLT) run -m tbd.triangulate ../$(SPEC_DIR)

# The unit/integration tests (the hermetic core: policy, mw, turn, chat,
# recall, self). Run from each module so its own deps.edn resolves.
test: kondo
	cd forge && $(JOLT) run test/faraday/forge/repo_test.clj
	cd forge && $(JOLT) run test/faraday/forge/grow_test.clj
	cd agent && $(JOLT) run test/faraday/policy_test.clj
	cd cells && $(JOLT) run test/faraday/cells_test.clj
	cd cells && $(JOLT) run test/faraday/cells_step_test.clj
	cd cells && $(JOLT) run test/faraday/cells_marketplace_step_test.clj
	cd cells && $(JOLT) run test/faraday/cells_shareable_step_test.clj
	cd cells && $(JOLT) run test/faraday/cells_surface_step_test.clj
	cd harness && $(JOLT) run test/faraday/harness/cells_registry_test.clj
	cd harness && $(JOLT) run test/faraday/flake_test.clj
	cd harness && $(JOLT) run test/faraday/workflows_test.clj
	cd agent && $(JOLT) run test/faraday/mw_test.clj
	cd agent && $(JOLT) run test/faraday/turn_test.clj
	cd agent && $(JOLT) run test/faraday/scheduler_test.clj
	cd agent && $(JOLT) run test/faraday/mycelium_graph_test.clj
	cd agent && $(JOLT) run test/faraday/mycelium_layout_test.clj
	cd agent && $(JOLT) run test/faraday/failure_test.clj
	cd agent && $(JOLT) run test/faraday/mycelium_verdict_test.clj
	cd agent && $(JOLT) run test/faraday/mycelium_resilience_test.clj
	cd agent && $(JOLT) run test/faraday/mycelium_fork_join_test.clj
	cd agent && $(JOLT) run test/faraday/mycelium_compile_test.clj
	cd agent && $(JOLT) run test/faraday/mycelium_persist_test.clj
	cd agent && $(JOLT) run test/faraday/mycelium_board_test.clj
	cd agent && $(JOLT) run test/faraday/mycelium_brief_test.clj
	cd agent && $(JOLT) run test/faraday/mycelium_sandbox_test.clj
	cd harness && $(JOLT) run test/faraday/chat_test.clj
	cd harness && $(JOLT) run test/faraday/stream_test.clj
	cd harness && $(JOLT) run test/faraday/thought_test.clj
	cd harness && $(JOLT) run test/faraday/turn_batch_test.clj
	cd harness && $(JOLT) run test/faraday/skill_test.clj
	cd harness && $(JOLT) run test/faraday/recall_test.clj
	cd harness && $(JOLT) run test/faraday/self_test.clj
	cd harness && $(JOLT) run test/faraday/run_workflow_test.clj
	cd harness && $(JOLT) run test/faraday/tools_test.clj
	cd harness && $(JOLT) run test/faraday/llm_test.clj
	cd harness && $(JOLT) run test/faraday/llm_unit_test.clj
	cd harness && $(JOLT) run test/faraday/llm_anthropic_test.clj
	cd harness && $(JOLT) run test/faraday/models_test.clj
	cd harness && $(JOLT) run test/faraday/convergence_test.clj
	cd harness && $(JOLT) run test/faraday/status_test.clj
	cd harness && $(JOLT) run test/faraday/terminal_test.clj
	cd harness && $(JOLT) run test/faraday/batching_test.clj
	cd harness && $(JOLT) run test/faraday/headless_test.clj
	cd harness && $(JOLT) run test/faraday/llm_stream_real_test.clj
	cd harness && $(JOLT) run test/faraday/config_test.clj
	cd harness && $(JOLT) run test/faraday/ensemble_test.clj
	cd harness && $(JOLT) run test/faraday/sandbox_memory_test.clj
	cd harness && $(JOLT) run test/faraday/deps_test.clj
	cd harness && $(JOLT) run test/faraday/harness/cycle_test.clj
	cd harness && $(JOLT) run test/faraday/console_test.clj
	cd console && $(JOLT) run test/faraday/tabs_test.clj
	cd console && $(JOLT) run test/faraday/handler_test.clj
	cd console && $(JOLT) run test/faraday/chat_test.clj
	cd console && $(JOLT) run test/faraday/session_test.clj
	cd harness && $(JOLT) run test/faraday/harness/console_session_test.clj
	cd harness && $(JOLT) run test/faraday/harness/console_routes_test.clj
	cd harness && $(JOLT) run test/faraday/harness/console_chat_test.clj
	cd console && $(JOLT) run test/faraday/composer_test.clj
	cd harness && $(JOLT) run test/faraday/harness/console_composer_test.clj
	cd console && $(JOLT) run test/faraday/control_plane_test.clj
	cd harness && $(JOLT) run test/faraday/harness/console_control_plane_test.clj
	cd console && $(JOLT) run test/faraday/export_test.clj
	cd harness && $(JOLT) run test/faraday/harness/console_export_test.clj
	cd console && $(JOLT) run test/faraday/edn_chain_test.clj
	cd harness && $(JOLT) run test/faraday/mouse_test.clj
	cd harness && $(JOLT) run test/faraday/mouse_integration_test.clj
	cd harness && $(JOLT) run test/faraday/themes_test.clj
	cd harness && $(JOLT) run test/faraday/dialog_test.clj
	cd harness && $(JOLT) run test/faraday/theme_picker_test.clj
	cd harness && $(JOLT) run test/faraday/theme_picker_integration_test.clj
	cd mycelium && $(JOLT) run test/faraday/mycelium_gate_test.clj

# Full gate: lint, then unit tests, then the spec, then the writ laws.
ci: test spec check

deps:
	@echo "faraday deps are pinned per-module in */deps.edn (harness is the root of the dependency graph)"

clean:
	rm -rf target
