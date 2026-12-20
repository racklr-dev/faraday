JOLT ?= /home/jm/.local/bin/jolt
CARGO ?= $(or $(shell command -v cargo 2>/dev/null),$(shell getent passwd "$${SUDO_USER:-$$USER}" 2>/dev/null | cut -d: -f6)/.cargo/bin/cargo)
RUSTUP_TOOLCHAIN ?= stable
KONDO ?= /home/jm/.local/bin/clj-kondo
SPEC_DIR := spec
MODULES := core rap agent ensemble fanout ledger memo memory thread harness console calculus contracts board cells forge

# Where `make install` puts the faraday CLI. Override with e.g. make install PREFIX=/usr/local.
PREFIX ?= $(HOME)/.local
BINDIR := $(PREFIX)/bin
# libkrun/libkrunfw land here (no root needed); the runner finds them via
# JOLT_LIBKRUN_DIR / LD_LIBRARY_PATH. /usr/local/lib is the system fallback.
LIBDIR ?= $(HOME)/.local/lib

# Cedar policy shim (libcedar_policy.so): built from the jolt-cedar Rust crate
# and vendored at native/ so `faraday` works outside the nix devShell.
JOLT_CEDAR_DIR ?= $(HOME)/projects/jolt/jolt-cedar
CEDAR_SO := native/libcedar_policy.so

.PHONY: all cedar crashlog libkrun libkrun-fork sudoers install uninstall spec check triangulate test ci deps clean kondo docs

# Default: nothing to build (faraday is source-run via jolt), so `make` just
# verifies the CLI launcher is in place and shows the targets.
all:
	@test -x bin/faraday || { echo "bin/faraday missing or not executable"; exit 1; }
	@echo "faraday: nothing to build (Clojure on jolt, run from source)."
	@echo "targets: install, uninstall, kondo, spec, check, triangulate, test, ci, deps, clean"

# Build the Cedar shim if it isn't vendored yet (cargo, ~1min first time).
cedar:
	@if [ -f $(CEDAR_SO) ]; then echo "$(CEDAR_SO) already vendored"; else \
	  command -v cargo >/dev/null 2>&1 || { echo "cargo not found — build $(JOLT_CEDAR_DIR)/native and copy the .so to $(CEDAR_SO)"; exit 1; }; \
	  cd $(JOLT_CEDAR_DIR)/native && cargo build --release && \
	  cp target/release/libcedar_policy.so $(CURDIR)/$(CEDAR_SO); fi

# Build the crashdump shim (native/crashlog.c -> native/libfaraday_crashlog.so).
# It arms sigaction handlers that write a backtrace to ~/.cache/faraday/crash.log
# on SIGSEGV/SIGABRT/SIGBUS/SIGFPE/SIGILL/SIGQUIT, and mallopt(M_CHECK_ACTION,3)
# so glibc aborts at the point of heap corruption. faraday.harness.crashlog loads
# it at boot; if it is absent, crash logging is simply not armed.
crashlog:
	@cc -shared -fPIC -O2 -g -o native/libfaraday_crashlog.so native/crashlog.c \
	  && echo "native/libfaraday_crashlog.so built"

# One password prompt: grant NOPASSWD for the microVM rootfs seeding commands
# so `faraday chat` boots its sandbox silently. Remove: sudo rm /etc/sudoers.d/faraday-microvm
sudoers:
	@if [ "$$(id -u)" = 0 ]; then \
	  install -m 0440 deploy/faraday-sudoers /etc/sudoers.d/faraday-microvm; \
	  echo "NOPASSWD granted for microvm rootfs seeding"; \
	else echo "sudoers: not root, skipping (userns seeding needs no sudo)"; fi

# Install the libkrun 2.0 + matching libkrunfw pair into /usr/local/lib so the
# microVM runner resolves ONE consistent libkrun (idempotent), then sanity-check
# the builder symbol and run a quick library load. Override the store glob with
# LIBKRUN_GLOB=... if the pinned libkrun moves.
LIBKRUN_GLOB ?= /nix/store/*-libkrun-2.0.0-net/lib
libkrun:
	@mkdir -p $(LIBDIR); \
	L=$$(ls -d $(LIBKRUN_GLOB) 2>/dev/null | head -1); \
	if [ -z "$$L" ]; then echo "libkrun 2.0.0-net not found in nix store"; exit 1; fi; \
	install -m 0755 "$$L/libkrun.so.2.0.0" "$$L/libkrunfw.so.5.5.0" $(LIBDIR)/; \
	ln -sf libkrun.so.2.0.0 $(LIBDIR)/libkrun.so.2; \
	ln -sf libkrun.so.2 $(LIBDIR)/libkrun.so; \
	ln -sf libkrunfw.so.5.5.0 $(LIBDIR)/libkrunfw.so.5; \
	ln -sf libkrunfw.so.5 $(LIBDIR)/libkrunfw.so; \
	nm -D $(LIBDIR)/libkrun.so | grep -q krun_vmm_builder_new \
	  && echo "libkrun: krun_vmm_builder_new present in $(LIBDIR)" \
	  || { echo "libkrun: builder symbol MISSING"; exit 1; }; \
	T=/tmp/faraday-libkrun.$$.clj; printf '(require (quote [jolt.libkrun :as lk])) (println :libkrun-load-ok)\n' > $$T; \
	LD_LIBRARY_PATH=$(LIBDIR) $(JOLT) run $$T >/dev/null 2>&1 && echo "libkrun: load test ok" || echo "libkrun: load test FAILED"; rm -f $$T

# Build libkrun from the forked ../libkrun with cargo (ffi feature) and install
# it as the system libkrun.so.2, so the runner uses the fork's own build rather
# than a nix-pinned one. Idempotent; the fw (libkrunfw) is installed by libkrun.
LIBKRUN_FORK ?= $(CURDIR)/../libkrun
libkrun-fork:
	@if command -v $(CARGO) >/dev/null 2>&1; then \
	  cd $(LIBKRUN_FORK) && RUSTUP_TOOLCHAIN=$(RUSTUP_TOOLCHAIN) $(CARGO) build --release -p libkrun --features ffi && \
	  sudo install -m 0755 $(LIBKRUN_FORK)/target/release/libkrun.so /usr/local/lib/libkrun.so.2 && \
	  sudo ln -sf libkrun.so.2 /usr/local/lib/libkrun.so; \
	else echo "cargo not found (try: make install CARGO=/path/to/cargo); skipping libkrun-fork"; fi
	@nm -D /usr/local/lib/libkrun.so | grep -q krun_vmm_builder_new \
	  && echo "libkrun-fork: krun_vmm_builder_new present" \
	  || echo "libkrun-fork: builder symbol not in installed libkrun.so"

# Install the CLI: symlink into $(BINDIR) so the launcher's own symlink-
# resolution finds the repo root and `git pull` updates take effect at once.
install: cedar libkrun sudoers
	@mkdir -p $(BINDIR)
	@ln -sf $(CURDIR)/bin/faraday $(BINDIR)/faraday
	@echo "installed $(BINDIR)/faraday -> $(CURDIR)/bin/faraday"
	@if [ ! -f /etc/sudoers.d/faraday-microvm ]; then \
	  echo "tip: run 'make sudoers' once so the microVM sandbox boots without a sudo prompt"; fi

uninstall:
	@rm -f $(BINDIR)/faraday
	@echo "removed $(BINDIR)/faraday"

# Nix-based install: build the flake's faraday wrapper (nix jolt + cedar shim +
# native libs on its env, no host jolt or vendored .so needed) and symlink it
# into $(BINDIR). `nix run .#faraday` runs it without installing.
nix-install:
	@nix build .#faraday
	@mkdir -p $(BINDIR)
	@ln -sf $(CURDIR)/result/bin/faraday $(BINDIR)/faraday
	@echo "installed $(BINDIR)/faraday -> nix build .#faraday"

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

# Real-UI gate: drive the live TUI and console web app through jolt-ui-test
# (pty screen model + Playwright), including golden/pixel-match comparisons
# against spec/goldens/. Run after `make install` or with FARADAY_BIN set.
ui:
	cd harness && $(JOLT) run -m faraday.bdd.ui-run ../$(SPEC_DIR)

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
	cd memory && $(JOLT) run test/faraday/memory_test.clj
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
	cd calculus && $(JOLT) run test/faraday/calculus/mdmin_test.clj
	cd calculus && $(JOLT) run test/faraday/calculus/clamp_test.clj
	cd calculus && $(JOLT) run test/faraday/calculus/budget_test.clj
	cd calculus && $(JOLT) run test/faraday/calculus/summary_test.clj
	cd calculus && $(JOLT) run test/faraday/calculus/delimiter_test.clj
	cd agent && $(JOLT) run test/faraday/projection_test.clj
	cd harness && $(JOLT) run test/faraday/chat_test.clj
	cd harness && $(JOLT) run test/faraday/stream_test.clj
	cd harness && $(JOLT) run test/faraday/thought_test.clj
	cd harness && $(JOLT) run test/faraday/turn_batch_test.clj
	cd harness && $(JOLT) run test/faraday/skill_test.clj
	cd harness && $(JOLT) run test/faraday/recall_test.clj
	cd harness && $(JOLT) run test/faraday/self_test.clj
	cd harness && $(JOLT) run test/faraday/run_workflow_test.clj
	cd harness && $(JOLT) run test/faraday/tools_test.clj
	cd harness && $(JOLT) run test/faraday/read_page_test.clj
	cd harness && $(JOLT) run test/faraday/llm_test.clj
	cd harness && $(JOLT) run test/faraday/llm_unit_test.clj
	cd harness && $(JOLT) run test/faraday/llm_anthropic_test.clj
	cd harness && $(JOLT) run test/faraday/models_test.clj
	cd harness && $(JOLT) run test/faraday/convergence_test.clj
	cd harness && $(JOLT) run test/faraday/status_test.clj
	cd harness && $(JOLT) run test/faraday/terminal_test.clj
	cd harness && $(JOLT) run test/faraday/batching_test.clj
	cd harness && $(JOLT) run test/faraday/exit_log_test.clj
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

# Generate docs/behaviours.md (one mermaid behaviour flowchart per
# @covered-by-writ Gherkin feature) and docs/tools.md (the tool catalog from
# the live registry). Automatic — rerun whenever features or tools change.
docs:
	cd harness && $(JOLT) run -m faraday.harness.behaviour-docs

# Full gate: lint, then unit tests, then the spec, then the writ laws, then the
# module-size rule (no source file over 500 lines of code).
ci: test spec check module-size

module-size:
	./bin/check-module-size

deps:
	@echo "faraday deps are pinned per-module in */deps.edn (harness is the root of the dependency graph)"

clean:
	rm -rf target
