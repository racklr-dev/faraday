;; faraday-harness prompt test: the composed agentic system prompt. SP1 wire
;; invariants — the composer is the single source (agentic-system =
;; (system-prompt)), the tool catalog comes from the live registry, every
;; registered tool is dispatchable (SP3), and the composed prompt rides every
;; provider path (turn build-messages prepends it; anthropic hoists it).
;; Hermetic: temp dirs, no network. Run: cd harness && jolt run test/faraday/prompt_test.clj
(ns faraday.prompt-test
  (:require [faraday.harness.prompt :as prompt]
            [faraday.harness.tools :as tools]
            [faraday.harness.turn :as turn]
            [faraday.harness.llm-anthropic :as la]
            [clojure.string :as str]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

(defn check-true [label got] (check label true (boolean got)))

;; -- the composer is the single source ---------------------------------------
(check "agentic-system is (system-prompt)"
       (prompt/system-prompt) prompt/agentic-system)

(check-true "identity section"
            (str/includes? prompt/agentic-system "You are faraday, the terminal work agent"))

(check-true "execution discipline rides along"
            (str/includes? prompt/agentic-system "A turn must END with the work DONE"))

(check-true "context-editing rules ride along"
            (str/includes? prompt/agentic-system "context_edit edits the working set"))

;; -- session bindings render only when present --------------------------------
(check-true "root/branch/scope render in the Session section"
            (let [s (prompt/system-prompt {:root "/proj" :branch "main" :scope "src"})]
              (and (str/includes? s "- project root: /proj")
                   (str/includes? s "- git branch: main")
                   (str/includes? s "- scope: src"))))
(check-true "no Session section without ctx"
            (not (str/includes? prompt/agentic-system "Session:")))
(check-true "root-only composition renders Session with no branch line (headless wiring)"
            (let [s (prompt/system-prompt {:root "/proj"})]
              (and (str/includes? s "Session:")
                   (str/includes? s "- project root: /proj")
                   (not (str/includes? s "- git branch:")))))
(check-true "root+branch composition renders both (app wiring)"
            (let [s (prompt/system-prompt {:root "/proj" :branch "main"})]
              (and (str/includes? s "- project root: /proj")
                   (str/includes? s "- git branch: main")
                   (not (str/includes? s "- scope:")))))

;; -- catalog comes from the live registry -------------------------------------
(doseq [{:keys [name]} (tools/all-tool-specs)]
  (check-true (str "catalog lists " name)
              (str/includes? prompt/agentic-system name)))
(check-true "context_edit is registered and toured"
            (and (some #(= "context_edit" (:name %)) (tools/all-tool-specs))
                 (str/includes? prompt/agentic-system "context_edit")))
(check-true "code-evaluation guidance rides along"
            (str/includes? prompt/agentic-system "run_jolt evaluates jolt"))

;; -- SP3 invariant: every advertised tool is dispatchable ----------------------
;; (validate-tool-args rejects empty args before any tool body runs, so this
;; never executes a real command — it proves the catalog and dispatch agree.)
;; Only tools handled by tools/dispatch are checked; chat.clj routes the rest
;; (cells, loop_*, list_tools, sandbox_*, eval_self, improvements, session_recall,
;; snapshot, restore, skills, load_skill, run_workflow, read_file, edit_file,
;; write_file, grep, outline, webfetch, cell_*).
(let [dispatch-handled #{"board" "task_list" "task_add" "task_show" "task_set_status" "task_set_body" "scope_list" "hook_list" "hooks_for" "read_page" "context_edit" "run_shell" "run_jolt" "cell_registry"}
      root (str (System/getProperty "java.io.tmpdir") "/faraday-prompt-" (System/nanoTime))]
  (.mkdirs (java.io.File. root))
  (let [hd (tools/open root)]
    (doseq [{:keys [name]} (tools/all-tool-specs)
            :when (contains? dispatch-handled name)]
      (let [r (tools/dispatch hd root nil name {})]
        (check-true (str name " is dispatchable (not unknown-tool)")
                    (not (re-find #"unknown tool" (str (:stdout r) (:stderr r)))))))))

;; -- the system turn rides the wire paths -------------------------------------
(let [msgs (turn/build-messages prompt/agentic-system [{:role :user :content "hi"}])]
  (check "turn build-messages prepends the composed system turn"
        {:role "system" :content prompt/agentic-system}
        (first msgs)))

(let [anth {:provider-type "anthropic"
            :base-url "https://api.anthropic.com/v1"
            :model "claude-sonnet-5"
            :api-key "test-key"}
      body (la/request-body anth [{:role "system" :content prompt/agentic-system}
                                  {:role "user" :content "hi"}])]
  (check "anthropic hoists the composed prompt to :system"
        prompt/agentic-system (:system body)))

(println "prompt_test: all checks passed")
