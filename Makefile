JOLT ?= /home/jm/.local/bin/jolt
SPEC_DIR := spec

.PHONY: spec test ci deps clean

# Run the BDD spec (Gherkin feature files -> step definitions).
spec:
	cd harness && $(JOLT) run -m faraday.bdd.runner ../$(SPEC_DIR)

# The unit/integration tests (the hermetic core: policy, mw, turn, chat,
# recall, self). Run from each module so its own deps.edn resolves.
test:
	cd agent && $(JOLT) run test/faraday/policy_test.clj
	cd agent && $(JOLT) run test/faraday/mw_test.clj
	cd agent && $(JOLT) run test/faraday/turn_test.clj
	cd harness && $(JOLT) run test/faraday/chat_test.clj
	cd harness && $(JOLT) run test/faraday/recall_test.clj
	cd harness && $(JOLT) run test/faraday/self_test.clj

# Full gate: unit tests then the spec.
ci: test spec

deps:
	@echo "faraday deps are pinned per-module in */deps.edn (harness is the root of the dependency graph)"

clean:
	rm -rf target
