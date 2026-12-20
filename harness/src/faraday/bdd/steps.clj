;; faraday.bdd.steps — Gherkin step definitions (regex -> fn), mirroring
;; hyperjay's jolt.hyperjay.bdd.steps. Each fn's args are the regex capture
;; groups (strings). Return truthy to pass, throw {:pending true} via pending!
;; to mark not-yet-implemented, or throw otherwise to fail.
;;
;; Setup steps drive the subsystems' pure functions directly (policy, guard,
;; recall, quench — no VM boot; the real boot is covered by the sandbox e2e
;; tests). Scenario state rides a shared atom, like hyperjay's loom/warp atom.
(ns faraday.bdd.steps
  (:require [clojure.string :as str]
            [faraday.policy :as policy]
            [faraday.ensemble :as ensemble]
            [faraday.ensemble.egress :as egress]
            [faraday.harness.guard :as guard]
            [faraday.harness.recall :as recall]
            [faraday.harness.turn :as turn]
            [faraday.harness.self :as self]
            [faraday.calculus.delimiter :as delimiter]
            [faraday.agent.failure :as failure]
            [faraday.bdd.seal-steps :as seal-steps]
            [faraday.bdd.ui-steps :as ui-steps]
            [faraday.bdd.projection-steps :as projection-steps]
            [faraday.bdd.clamp-steps :as clamp-steps]
            [faraday.harness.boot-heal :as boot-heal]
            [faraday.harness.scan :as scan]
            [tbd :as g]
            [faraday.bdd.support :refer [parse-long! good-should-compact]]
            [faraday.bdd.quit-steps :as quit_steps]
            [faraday.bdd.chatinit-steps :as chatinit_steps]
            [faraday.bdd.coreops-steps :as coreops_steps]
            [faraday.bdd.sandboxops-steps :as sandboxops_steps]
            [faraday.bdd.thread-steps :as thread_steps]
            [faraday.bdd.plane-steps :as plane_steps]
            [faraday.bdd.consoleops-steps :as consoleops_steps]
            [faraday.bdd.fakes :as fakes :refer [ctx]]
            [faraday.bdd.llm-steps :as llm-steps]
            [faraday.bdd.models-steps :as models-steps]
            [faraday.bdd.guard-steps :as guard-steps]
            [faraday.bdd.webfetch-steps :as webfetch-steps]
            [faraday.bdd.grep-steps :as grep-steps]
            [faraday.bdd.ensemble-steps :as ensemble-steps]
            [faraday.bdd.tui-steps :as tui-steps]
            [faraday.bdd.mycelium-steps :as mycelium-steps]
            [faraday.bdd.workflow-tools-steps :as workflow-tools-steps]
            [faraday.bdd.scheduler-steps :as scheduler-steps]
            [faraday.bdd.tuiview-steps :as tuiview-steps]
            [faraday.bdd.convergence-steps :as convergence-steps]
            [faraday.bdd.terminal-steps :as terminal-steps]
            [faraday.bdd.status-steps :as status-steps]
            [faraday.bdd.thought-steps :as thought-steps]
            [faraday.bdd.batching-steps :as batching-steps]
            [faraday.bdd.headless-steps :as headless-steps]
            [faraday.bdd.sandbox-steps :as sandbox-steps]
            [faraday.bdd.fanout-steps :as fanout-steps]
            [faraday.bdd.harness-steps :as harness-steps]
            [faraday.bdd.cycle-steps :as cycle-steps]
            [faraday.bdd.console-steps :as console-steps]
            [faraday.bdd.cells-steps :as cells-steps]
            [faraday.bdd.loader-steps :as loader-steps]
            [faraday.bdd.flake-steps :as flake-steps]
            [faraday.bdd.worlds-steps :as worlds-steps]
            [faraday.bdd.marketplace-steps :as marketplace-steps]
            [faraday.bdd.shareable-steps :as shareable-steps]
            [faraday.bdd.surface-steps :as surface-steps]
            [faraday.bdd.roadmap-steps :as roadmap-steps]))

(def pending! g/pending!)
(def assert! g/assert!)


(def ^:private raw-defs
  [;; ---- scenario state reset ----
   [#"^Given a fresh policy context$"
    (fn [] (reset! ctx {}) true)]
   ;; ---- failure reflection (dirge failure_tracker) ----
   [#"^Given three errored tool results$"
    (fn []
      (swap! ctx assoc :entries
             [{:role :tool-call :name "run_shell"}
              {:role :tool-result :status :error}
              {:role :tool-call :name "run_shell"}
              {:role :tool-result :status :error}
              {:role :tool-call :name "run_shell"}
              {:role :tool-result :status :error}])
      true)]
   [#"^Given two errors then a success then one error$"
    (fn []
      (swap! ctx assoc :entries
             [{:role :tool-result :status :error}
              {:role :tool-result :status :error}
              {:role :tool-result :status :ok}
              {:role :tool-result :status :error}])
      true)]
   [#"^When I compute the failure streak$"
    (fn [] (swap! ctx assoc :streak (failure/failure-streak (:entries @ctx))) true)]
   [#"^Then the streak is (.+)$"
    (fn [n] (assert! (= (parse-long! n) (:streak @ctx)) "wrong streak"))]
   [#"^Then the loop should reflect$"
    (fn [] (assert! (failure/should-reflect? (:streak @ctx) 3) "should have reflected"))]
   [#"^Then the loop should not reflect$"
    (fn [] (assert! (not (failure/should-reflect? (:streak @ctx) 3)) "should not have reflected"))]
   ;; ---- delimiter safety (march delimiter_safety) ----
   [#"^When I wrap (.+) as reference material$"
    (fn [m] (swap! ctx assoc :wrapped (delimiter/wrap-reference m)) true)]
   [#"^Then it is fenced with the OPEN and CLOSE markers$"
    (fn []
      (assert! (and (str/starts-with? (:wrapped @ctx) delimiter/open-delimiter)
                    (str/ends-with? (:wrapped @ctx) delimiter/close-delimiter))
               "reference material was not fenced"))]
   ;; ---- scan: outline + grep (file-scoping tools) ----
   [#"^Given the source (.+)$"
    (fn [s] (swap! ctx assoc :src (str/replace s "\\n" "\n")) true)]
   [#"^When I outline the source$"
    (fn [] (swap! ctx assoc :outline (scan/outline-forms (:src @ctx))) true)]
   [#"^Then the outline has (.+) forms$"
    (fn [n] (assert! (= (parse-long! n) (count (:outline @ctx))) "wrong form count"))]
   [#"^Then the first form is (.+) (.+)$"
    (fn [head name]
      (assert! (= {:head head :name name :start 1 :end 1} (first (:outline @ctx)))
               "first form mismatch"))]
   [#"^Then the second form is (.+) (.+) on line (.+)$"
    (fn [head name ln]
      (assert! (= {:head head :name name :start (parse-long! ln) :end (parse-long! ln)}
                  (second (:outline @ctx)))
               "second form mismatch"))]
   [#"^When I grep the source for (.+)$"
    (fn [pat] (swap! ctx assoc :grep (scan/grep-lines (:src @ctx) pat)) true)]
   [#"^Then the match is on line (.+)$"
    (fn [ln]
      (assert! (= [{:line (parse-long! ln) :text "the middle"}] (:grep @ctx))
               "grep mismatch"))]
   ;; ---- boot-heal: self-healing boot environment ----
   [#"^Given a boot-log path whose directory is removed$"
    (fn []
      (swap! ctx assoc :boot-log
             (str (System/getProperty "java.io.tmpdir") "/faraday-boot-heal-"
                  (random-uuid) "/nested/boot.log"))
      true)]
   [#"^When faraday heals the boot environment$"
    (fn [] (swap! ctx assoc :healed (boot-heal/ensure-boot-log-dir! (:boot-log @ctx))) true)]
   [#"^Then the boot-log directory exists$"
    (fn []
      (assert! (.isDirectory (.getParentFile (java.io.File. (:boot-log @ctx))))
               "boot-log directory was not recreated"))]
   [#"^Given a boot log containing a prlimit error$"
    (fn []
      (let [p (str (System/getProperty "java.io.tmpdir") "/faraday-boot-heal-" (random-uuid) ".log")]
        (spit p "  boot  seed …\n  boot  rootfs …\nprlimit: failed to set the NOFILE resource limit: Operation not permitted\n")
        (swap! ctx assoc :boot-log p))
      true)]
   [#"^When faraday tails the boot log$"
    (fn [] (swap! ctx assoc :tail (boot-heal/boot-log-tail (:boot-log @ctx) 40)) true)]
   [#"^Then the tail names the prlimit failure$"
    (fn [] (assert! (str/includes? (:tail @ctx) "prlimit") "tail omitted the prlimit error"))]
   [#"^Given a boot-log path that does not exist$"
    (fn []
      (swap! ctx assoc :boot-log
             (str (System/getProperty "java.io.tmpdir") "/faraday-boot-heal-" (random-uuid) ".log"))
      true)]
   [#"^Then the boot-log tail is empty$"
    (fn [] (assert! (nil? (:tail @ctx)) "tail of a missing boot log should be nil"))]
   ;; ---- ensemble: static egress allow-list -> (domain, port) pairs ----
   [#"^Given a static egress config allowing (.+) and (.+) on ports (.+) and (.+)$"
    (fn [d1 d2 p1 p2]
      (swap! ctx assoc :egress {:allow-domains [d1 d2]
                                :allow-ports [(parse-long! p1) (parse-long! p2)]})
      true)]
   [#"^When I compute the egress pairs$"
    (fn [] (swap! ctx assoc :egress-pairs (egress/egress-pairs (:egress @ctx))) true)]
   [#"^Then the allow pairs cover each domain on each port$"
    (fn []
      (let [eg (:egress @ctx)]
        (assert! (= (set (for [d (:allow-domains eg) p (:allow-ports eg)]
                           {:domain d :port p}))
                    (set (:egress-pairs @ctx)))
                 "egress pairs did not cover the domain x port cross-product")))]
   ;; ---- policy: authoring, verifying, loading ----
   [#"^Given a policy that never compacts$"
    (fn [] (swap! ctx assoc :policy {:compaction/should-compact false}) true)]
   [#"^Given a policy that always compacts$"
    (fn [] (swap! ctx assoc :policy {:compaction/should-compact true}) true)]
   [#"^Given a policy that prunes everything$"
    (fn [] (swap! ctx assoc :policy {:compaction/compact-action :prune}) true)]
   [#"^Given a policy that compacts at the trigger$"
    (fn [] (swap! ctx assoc :policy {:compaction/should-compact (good-should-compact)}) true)]

   [#"^When the policy is loaded$"
    (fn [] (swap! ctx assoc :result (policy/load-policy (:policy @ctx))) true)]
   [#"^When the policy is loaded with the default rules$"
    (fn [] (swap! ctx assoc :result (policy/verify-policy (:policy @ctx))) true)]

   [#"^Then the policy is accepted$"
    (fn [] (assert! (:ok (:result @ctx)) "policy was rejected"))]
   [#"^Then the policy is rejected$"
    (fn [] (assert! (not (:ok (:result @ctx))) "policy was accepted"))]
   [#"^Then the policy is rejected for the (.+) rule$"
    (fn [rule] (assert! (= (keyword rule) (get-in @ctx [:result :error :rule]))
                        (str "wrong rule: " (pr-str (get-in @ctx [:result :error])))))]
   [#"^Then the default policy is used$"
    (fn [] (assert! (ifn? (get-in @ctx [:result :policy :compaction/should-compact]))
                    "fallback is not the fn-valued default policy"))]
   [#"^Then the counterexample names the (.+) rule and the (.+) value$"
    (fn [rule val]
      (let [cx (get-in @ctx [:result :error])]
        (assert! (and (= (keyword rule) (:rule cx))
                      (= val (str (:decision cx))))
                 (str "counterexample mismatch: " (pr-str cx)))))]

   [#"^Given a transcript of (.+) entries and (.+) tokens at window (.+) and trigger (.+)$"
    (fn [n tokens window trigger]
      (swap! ctx assoc
             :n (parse-long! n) :tokens (parse-long! tokens)
             :window (parse-long! window) :trigger (Double/parseDouble trigger))
      true)]
   [#"^Then compaction (should|should not) trigger$"
    (fn [yn]
      (let [f (policy/compile-hook :compaction/should-compact (good-should-compact))
            d (f {:tokens (:tokens @ctx) :window (:window @ctx) :n (:n @ctx)} (:trigger @ctx))]
        (assert! (= (if (= "should" yn) true false) d)
                 (str "should-compact returned " (pr-str d)))))]
   ;; ---- guard: claim-before-work ----
   [#"^Given no task is claimed$"
    (fn [] (swap! ctx assoc :entries []) true)]
   [#"^Given a task is claimed$"
    (fn [] (swap! ctx assoc :entries [{:role :tool-call :name "task_set_status" :args {:id "t" :status "in_progress"}}
                                      {:role :tool-result :name "task_set_status" :status :ok :exit 0 :text ""}])
      true)]
   [#"^When the agent calls (.+)$"
    (fn [call]
      (let [[name & argstr] (str/split call #" ")
            args (if (seq argstr)
                   (try (read-string (str/join " " argstr)) (catch Exception _ (str/join " " argstr)))
                   {})]
        (swap! ctx assoc :refusal (guard/verdict {:name name :args args} (:entries @ctx)))
        true))]
   [#"^Then the call is refused with (.+)$"
    (fn [needle] (assert! (str/includes? (str (:refusal @ctx)) needle)
                          (str "refusal did not mention " needle ": " (pr-str (:refusal @ctx)))))]
   [#"^Then the call is allowed$"
    (fn [] (assert! (nil? (:refusal @ctx)) (str "unexpectedly refused: " (pr-str (:refusal @ctx)))))]
   ;; ---- recall: session_recall over the ledger ----
   [#"^Given a session with the entries$"
    (fn [] (reset! ctx {}) (swap! ctx assoc :entries [{:role :user :content "clone jonquil"}
                                                      {:role :assistant :content "egress is default-deny"}
                                                      {:role :user :content "why does egress fail?"}]) true)]
   [#"^When I recall (.+)$"
    (fn [q] (swap! ctx assoc :recall (recall/session-recall (:entries @ctx) {:query q})) true)]
   [#"^Then the recall matches the (.+) entry$"
    (fn [needle] (assert! (str/includes? (:recall @ctx) needle)
                          (str "recall missed " needle ": " (:recall @ctx))))]
   [#"^When I expand reference #(.+)$"
    (fn [n] (swap! ctx assoc :recall (recall/session-recall (:entries @ctx) {:ref (str "#" n)})) true)]
   [#"^Then the entry (.+) is returned$"
    (fn [needle] (assert! (str/includes? (:recall @ctx) needle)
                          (str "ref expansion missed " needle ": " (:recall @ctx))))]
   ;; ---- self: quench (negative reward -> disable) ----
   [#"^Given an improvement note (.+)$"
    (fn [summary]
      (let [root (str (System/getProperty "java.io.tmpdir") "/faraday-bdd-" (System/nanoTime))
            note (self/add-improvement! root {:summary summary :pathway "bdd"})]
        (swap! ctx assoc :root root :note note)
        true))]
   [#"^When the operator quenches it (.+) times$"
    (fn [times]
      (dotimes [_ (parse-long! times)]
        (self/quench-improvement! (:root @ctx) (get-in @ctx [:note :id]) "operator overrode"))
      true)]
   [#"^Then the note is disabled$"
    (fn [] (assert! (= :disabled (:status (self/show-improvement (:root @ctx) (get-in @ctx [:note :id]))))
                    "note is not disabled"))]
   [#"^Then the note no longer rides the request$"
    (fn [] (assert! (not-any? #(str/includes? % (get-in @ctx [:note :summary]))
                              (self/improvement-summaries (:root @ctx)))
                    "disabled note still rides the request"))]
   ;; ---- ensemble: sandbox-pool boot-opt defaults (pure) ----
   [#"^When I resolve boot options with no image$"
    (fn [] (swap! ctx assoc :boot (ensemble/request->boot-opts {} {})) true)]
   [#"^When I resolve boot options with pool image (.+) and a blank request image$"
    (fn [img] (swap! ctx assoc :boot (ensemble/request->boot-opts {:image img} {:image ""})) true)]
   [#"^When I resolve boot options with pool image (.+) and request image (.+)$"
    (fn [pool-img req-img]
      (swap! ctx assoc :boot (ensemble/request->boot-opts {:image pool-img} {:image req-img})) true)]
   [#"^Then the image is (.+)$"
    (fn [img] (assert! (= img (str (:image (:boot @ctx))))
                       (str "boot image is " (pr-str (:image (:boot @ctx))) " not " img)))]
   [#"^Then the project directory defaults to the harness directory$"
    (fn [] (assert! (some? (:project-dir (:boot @ctx))) "no project-dir resolved"))]
   ;; UC5 impure seam: request->boot-opts maps a sandbox cell's mounts + resource
   ;; keys (the THROWING req-mount->boot, not the pure total mount->boot).
   [#"^When I resolve boot options from a request with a mount at (.+) under tag (.+)$"
    (fn [path tag]
      (swap! ctx assoc :boot
             (ensemble/request->boot-opts
              {} {:cpu 2 :mem-mb 512 :mounts [{:host-path path :tag tag}]}))
      true)]
   [#"^Then the boot opts carry mount host (.+) guest (.+) tag (.+)$"
    (fn [host guest tag]
      (let [m (get-in (:boot @ctx) [:mounts 0])]
        (assert! (= {:host host :guest guest :tag tag :readonly? false}
                    (select-keys m [:host :guest :tag :readonly?]))
                 (str "mount boot opts: " (pr-str m)))))]
   [#"^Then the boot opts carry cpu (.+) as cpus and mem-mb (.+) as memory-mib$"
    (fn [cpu mem]
      (assert! (= {:cpus (parse-long! cpu) :memory-mib (parse-long! mem)}
                  (select-keys (:boot @ctx) [:cpus :memory-mib]))
               (str "resource-key rename: " (pr-str (:boot @ctx)))))]
   ;; ---- turn: build-messages fold + action parsing ----
   [#"^Given a transcript of (.+) entries$"
    (fn [n]
      (swap! ctx assoc :transcript
             (into [{:role :user :content "go"}]
                   (for [i (range (parse-long! n))]
                     {:role :tool-result :name "read" :status :ok :exit 0 :text (str "chunk " i)})))
      true)]
   [#"^When I build messages with a context budget of (.+)$"
    (fn [budget]
      (swap! ctx assoc :messages (turn/build-messages "S" (:transcript @ctx)
                                                     :context-budget (parse-long! budget)))
      true)]
   [#"^Then the folded summary names the dropped entry count$"
    (fn [] (assert! (str/includes? (str (:messages @ctx)) "so far")
                    "no fold summary in the built messages"))]
   [#"^Given the model content is the JSON tool-call (.+)$"
    (fn [content] (swap! ctx assoc :content content) true)]
   [#"^Given the model content (.+)$"
    (fn [content] (swap! ctx assoc :content (read-string content)) true)]
   [#"^When I parse the action$"
    (fn [] (swap! ctx assoc :action (turn/parse-action (:content @ctx))) true)]
   [#"^Then the action is (.+)$"
    (fn [expected] (assert! (= (read-string expected) (:action @ctx))
                             (str "action is " (pr-str (:action @ctx)))))]
   ;; ---- turn loop: the fault path (model reply that is not a turn) ----
   [#"^Given a turn loop whose model returns an empty reply$"
    (fn [] (swap! ctx assoc :state (atom {:messages []}) :call (fn [_] "")) true)]
   [#"^Given a turn loop whose model throws$"
    (fn [] (swap! ctx assoc :state (atom {:messages []})
                  :call (fn [_] (throw (ex-info "transport down" {}))))
      true)]
   [#"^When I run the turn$"
    (fn []
      (turn/run-turn! {:call (:call @ctx) :exec (fn [_ _] {:status :ok :exit 0 :stdout "x"})
                       :system "S" :max-turns 8}
                      (:state @ctx) [{:role :user :content "go"}])
      true)]
   [#"^Then the turn faults with (.+)$"
    (fn [msg] (assert! (= msg (:error @(:state @ctx)))
                       (str "turn error: " (pr-str (:error @(:state @ctx))))))]
   [#"^Then the turn is no longer busy$"
    (fn [] (assert! (false? (:busy? @(:state @ctx))) "turn still busy"))]
])

;; Gherkin's And inherits the prior keyword, but tbd keeps the keyword
;; literal in the step text — so each step-def regex is widened to accept any
;; keyword (Given/When/Then/And) and match on the phrase alone.
(defn- any-kw [s]
  (str/replace s #"^\^(Given|When|Then) " "^(?:Given|When|Then|And) "))

(def defs
  (mapv (fn [[pat f]] [(re-pattern (any-kw (str pat))) f]) (reduce into raw-defs [quit_steps/defs chatinit_steps/defs coreops_steps/defs sandboxops_steps/defs thread_steps/defs plane_steps/defs consoleops_steps/defs llm-steps/defs models-steps/defs guard-steps/defs webfetch-steps/defs grep-steps/defs ensemble-steps/defs tui-steps/defs mycelium-steps/defs convergence-steps/defs status-steps/defs thought-steps/defs batching-steps/defs headless-steps/defs sandbox-steps/defs terminal-steps/defs fanout-steps/defs harness-steps/defs cycle-steps/defs console-steps/defs cells-steps/defs loader-steps/defs marketplace-steps/defs shareable-steps/defs surface-steps/defs roadmap-steps/defs flake-steps/defs worlds-steps/defs seal-steps/defs projection-steps/defs clamp-steps/defs ui-steps/defs workflow-tools-steps/defs scheduler-steps/defs tuiview-steps/defs])))
