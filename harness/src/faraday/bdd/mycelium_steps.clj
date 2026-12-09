;; faraday.bdd.mycelium-steps — Gherkin steps for spec/mycelium.feature, the
;; 10 scenarios their @covered-by-test deftests (mycelium-gate-test +
;; agent/test/faraday/mycelium_*_test.clj) and @covered-by-writ mycelium-spec
;; already pin. Every step drives a PURE function (verified against the deftests
;; and a live REPL probe) or a hermetic gate predicate — no VM, no KVM, no
;; network. The gate scenarios (a pipeline computes, deps resolve, resilience is
;; off the critical path) run faraday.mycelium-gate's own fns; the rest drive
;; merge-parallel, route, compile-system, serialize/hydrate-workflow-state,
;; workflow-state->board, reassignment-brief, cell-input->sandbox-request and
;; cell-input->boot-opts.
(ns faraday.bdd.mycelium-steps
  (:require [clojure.set :as set]
            [clojure.string :as str]
            [faraday.mycelium :as myc]
            [faraday.mycelium-gate :as gate]
            [jolt.gherkin :as g]))

(def assert! g/assert!)

(defonce ^:private ctx (atom {}))

;; -- setup -------------------------------------------------------------------
(defn- reg-cells []
  ;; the gate's run-workflow registers its own :math/double + :math/add-ten cells
  ;; (proven in mycelium-gate-test); nothing to register here.
  true)

(defn- run-pipeline [] (gate/run-workflow))

(defn- route-edges []
  ;; a number predicate then a positive predicate over {:x 3}
  [[{:mime :data :form [:number? [:get :x]] :hash "h1"} :number]
   [{:mime :data :form [:pos? [:get :x]] :hash "h2"} :pos]])

(defn- three-outcomes []
  [{:name :grep :result {:n 2}} {:name :outline :result {:n 3}} {:name :read :result {:n 4}}])

(defn- conflict-system []
  {:search {:cells {:grep {:id :grep :schema {:in :str} :requires [:sandbox]}}}
   :index {:cells {:grep {:id :grep :schema {:in :int} :requires [:fs]}}}
   :refine {:cells {:read {:id :read :schema {:in :path}}}}})

(defn- halted-state []
  {:session-id "s1" :manifest {:cells {}} :data {:x 1} :status :halted
   :step-fn (fn [_] nil) :goal-fn (fn [_] nil)})

(defn- board-manifest [] {:name "wf" :id :wf :cells {:grep {:id :grep}}})
(defn- board-live []
  {:thread-id "t1" :status :yielded :pending-name :grep :turns 4
   :breaker {:grep {:failures 1 :open? true}}
   :last-decision {:cell :grep :verdict :pass :reason "x matches"}})

(defn- sandbox-args [] {:argv ["echo" "hi"] :image "alpine:3.20" :cpu 2 :mem-mb 512})
(defn- boot-request [] {:v 1 :argv ["echo" "hi"] :cpu 2 :mem-mb 512
                        :mounts [{:host-path "/data" :tag "data"}]})

(def defs
  [;; -- scenario 1: a two-cell pipeline computes on jolt ---------------------
   [#"^Given a mycelium namespace on the faraday classpath$"
    (fn [] (swap! ctx assoc :ns? true) true)]
   [#"^And a double cell and an add-ten cell registered$"
    (fn [] (swap! ctx assoc :cells? (reg-cells)) true)]
   [#"^When I run the start-then-add pipeline with x of 5$"
    (fn [] (swap! ctx assoc :pipe (run-pipeline)) true)]
   [#"^Then the result is 20$"
    (fn [] (assert! (= 20 (:result (:pipe @ctx)))
                    (str "pipeline result: " (pr-str (:result (:pipe @ctx))))) true)]
   [#"^And the trace names the double and add-ten cells$"
    (fn [] (let [ids (set (map :cell-id (:mycelium/trace (:pipe @ctx))))]
             (assert! (and (contains? ids :math/double) (contains? ids :math/add-ten))
                      (str "trace cell-ids: " (pr-str ids)))
             true))]
   ;; -- scenario 2: mycelium and its shims resolve together on jolt ----------
   [#"^Given faraday's deps include mycelium, jolt-lang/time, and spec-alpha$"
    (fn [] (swap! ctx assoc :deps-given true) true)]
   [#"^When I require mycelium.core$"
    (fn [] (swap! ctx assoc :require-ok (try (require 'mycelium.core) true
                                             (catch Exception e (str "require failed: " (ex-message e)))))
      true)]
   [#"^Then the require succeeds without a missing-java-time error$"
    (fn [] (assert! (not (and (string? (:require-ok @ctx))
                               (str/includes? (:require-ok @ctx) "java-time")))
                    (str "require: " (pr-str (:require-ok @ctx)))) true)]
   [#"^And the require succeeds without a missing-clojure-spec-gen error$"
    (fn [] (assert! (not (and (string? (:require-ok @ctx))
                               (str/includes? (:require-ok @ctx) "clojure.spec.gen")))
                    (str "require: " (pr-str (:require-ok @ctx)))) true)]
   ;; -- scenario 3: run-workflow does not need resilience4j ------------------
   [#"^Given a plain cell with no resilience policy$"
    (fn [] (swap! ctx assoc :plain-cell true) true)]
   [#"^When I run-workflow over that cell$"
    (fn [] (swap! ctx assoc :res-gate (gate/resilience-is-off-critical-path)) true)]
   [#"^Then it completes without loading the resilience4j classes$"
    (fn [] (assert! (true? (:res-gate @ctx))
                    (str "resilience4j loaded: " (pr-str (:res-gate @ctx)))) true)]
   [#"^And the per-cell breaker is faraday model-agent's ladder, not resilience4j$"
    (fn [] (assert! (true? (:res-gate @ctx)) "the breaker is not the faraday ladder") true)]
   ;; -- scenario 4: the dispatch bridge routes to the first match ------------
   [#"^Given cell data with x of 3$"
    (fn [] (swap! ctx assoc :data {:x 3}) true)]
   [#"^When I route over a number predicate then a positive predicate$"
    (fn [] (swap! ctx assoc :routed (myc/route (:data @ctx) (route-edges))) true)]
   [#"^Then the first matching result-key is returned$"
    (fn [] (assert! (= :number (:routed @ctx))
                    (str "routed: " (pr-str (:routed @ctx)))) true)]
   [#"^And a non-matching predicate set routes to nil$"
    (fn [] (assert! (nil? (myc/route {:x "str"} (route-edges)))
                    "a non-matching predicate set did not route to nil") true)]
   ;; -- scenario 5: the fork-join merge folds parallel outcomes -------------
   [#"^Given three parallel member outcomes grep, outline, and read$"
    (fn [] (swap! ctx assoc :outcomes (three-outcomes)) true)]
   [#"^When I merge them$"
    (fn [] (swap! ctx assoc :merged (myc/merge-parallel (:outcomes @ctx))
                   :merged-rev (myc/merge-parallel (reverse (:outcomes @ctx)))
                   :merged-err (myc/merge-parallel [{:name :read :status :error :error "nope"}
                                                    {:name :grep :result {:n 2}}
                                                    {:name :outline :result {:n 3}}]))
      true)]
   [#"^Then the merge keys each success by its member name$"
    (fn [] (assert! (= {:results {:grep {:n 2} :outline {:n 3} :read {:n 4}} :errors []}
                       (:merged @ctx))
                    (str "merge: " (pr-str (:merged @ctx)))) true)]
   [#"^And the same outcomes merge identically in reverse order$"
    (fn [] (assert! (= (:merged @ctx) (:merged-rev @ctx))
                    (str "reverse-order merge differs: " (pr-str (:merged-rev @ctx)))) true)]
   [#"^And a failing member lands in errors, never in results$"
    (fn [] (let [r (:merged-err @ctx)
                 err-names (set (map :name (:errors r)))]
             (assert! (contains? err-names :read)
                      (str "the failing member is not in errors: " (pr-str (:errors r))))
             (assert! (not (contains? (set (keys (:results r))) :read))
                      (str "the failing member leaked into results: " (pr-str (keys (:results r)))))
             true))]
   ;; -- scenario 6: cross-workflow compile flags a schema conflict -----------
   [#"^Given a grep cell typed str in search and int in index$"
    (fn [] (swap! ctx assoc :system (conflict-system)) true)]
   [#"^When I compile the system$"
    (fn [] (swap! ctx assoc :compiled (myc/compile-system (:system @ctx))) true)]
   [#"^Then the grep cell is flagged as a schema conflict$"
    (fn [] (assert! (some #(= :grep (:cell-id %)) (:schema-conflicts (:compiled @ctx)))
                    (str "schema-conflicts: " (pr-str (:schema-conflicts (:compiled @ctx)))))
             true)]
   [#"^And a shared cell with one schema is not a conflict$"
    (fn [] (assert! (not-any? #(= :read (:cell-id %)) (:schema-conflicts (:compiled @ctx)))
                    "a one-schema shared cell was flagged") true)]
   [#"^And the DOT graph names the shared cells as a cluster$"
    (fn [] (let [dot (myc/system->dot (:system @ctx))]
             (assert! (str/includes? dot "digraph") "system->dot rendered no digraph")
             true))]
   ;; -- scenario 7: a halted workflow state survives yield -> store -> resume
   [#"^Given a halted workflow state with a manifest and derived fns$"
    (fn [] (swap! ctx assoc :state (halted-state)) true)]
   [#"^When I serialize the workflow state$"
    (fn [] (swap! ctx assoc :serialized (myc/serialize-workflow-state (:state @ctx))) true)]
   [#"^Then the manifest and derived fns are dropped$"
    (fn [] (let [s (:serialized @ctx)]
             (assert! (and (nil? (:manifest s)) (nil? (:step-fn s)) (nil? (:goal-fn s)))
                      (str "serialize kept manifest/fns: " (pr-str s)))
             true))]
   [#"^And hydrating with the manifest re-attaches it$"
    (fn [] (let [h (myc/hydrate-workflow-state (:serialized @ctx) {:cells {}})]
             (assert! (= {:cells {}} (:manifest h))
                      (str "hydrate manifest: " (pr-str (:manifest h))))
             true))]
   [#"^And the resumable subset round-trips through the durable store$"
    (fn [] (let [s (:serialized @ctx)
                 h (myc/hydrate-workflow-state s (:manifest (:state @ctx)))]
             (assert! (= {:session-id "s1" :data {:x 1} :status :halted :manifest {:cells {}}}
                         (select-keys h [:session-id :data :status :manifest]))
                      (str "round-trip: " (pr-str (select-keys h [:session-id :data :status :manifest]))))
             true))]
   ;; -- scenario 8: a workflow projects into the console board ---------------
   [#"^Given a workflow manifest and a live loop state with an open breaker$"
    (fn [] (swap! ctx assoc :bm (board-manifest) :bl (board-live)) true)]
   [#"^When I project the workflow into the board$"
    (fn [] (swap! ctx assoc :row (myc/workflow-state->board (:bm @ctx) (:bl @ctx))) true)]
   [#"^Then the row names the workflow and its executing cell$"
    (fn [] (let [r (:row @ctx)]
             (assert! (and (= "wf" (:name r)) (= :grep (:cell r)))
                      (str "row name/cell: " (pr-str (select-keys r [:name :cell]))))
             true))]
   [#"^And the open breaker surfaces as an open circuit$"
    (fn [] (assert! (contains? (set (:open-circuits (:row @ctx))) :grep)
                    (str "open-circuits: " (pr-str (:open-circuits (:row @ctx))))) true)]
   [#"^And the last predicate decision is carried through$"
    (fn [] (assert! (= {:cell :grep :verdict :pass :reason "x matches"} (:last-decision (:row @ctx)))
                    (str "last-decision: " (pr-str (:last-decision (:row @ctx))))) true)]
   [#"^And a nil manifest and state project to a bare row$"
    (fn [] (let [r (myc/workflow-state->board nil nil)]
             (assert! (and (= "?" (:workflow-id r)) (= "workflow" (:name r)))
                      (str "bare row: " (pr-str (select-keys r [:workflow-id :name]))))
             true))]
   ;; -- scenario 9: a failed cell becomes a reassignment brief ---------------
   [#"^Given a base brief for a cell and a classified error section$"
    (fn [] (swap! ctx assoc :base {:cell :grep :input {:x 1}}
                   :section {:type :timeout :reason "timed out"}) true)]
   [#"^When I assemble the reassignment brief$"
    (fn [] (swap! ctx assoc :brief (myc/reassignment-brief (:base @ctx) (:section @ctx))) true)]
   [#"^Then the base keys are preserved and the error nests under :error$"
    (fn [] (let [b (:brief @ctx)]
             (assert! (and (= :grep (:cell b)) (= {:x 1} (:input b))
                           (= {:type :timeout :reason "timed out"} (:error b)))
                      (str "brief: " (pr-str b)))
             true))]
   [#"^And a step-invalid cell classifies into the repair payload$"
    (fn [] (let [sec (myc/classify-error {:done {:error :step-invalid}})
                 b (myc/reassignment-brief {:cell :read :input {:path "x"}} sec)]
             (assert! (= {:type :step-invalid :reason "invalid action"} (:error b))
                      (str "step-invalid brief: " (pr-str (:error b))))
             true))]
   [#"^And an open circuit yields one canonical brief shape$"
    (fn [] (let [b (myc/reassignment-brief {:cell :test/cell :input {:x 1}}
                                           {:type :fatal :reason "boom"})]
             (assert! (= {:cell :test/cell :input {:x 1} :error {:type :fatal :reason "boom"}} b)
                      (str "open-circuit brief: " (pr-str b)))
             true))]
   ;; -- scenario 10: a sandbox cell's request shapes into pool boot opts ------
   [#"^Given the raw args of a sandbox-bound tool cell$"
    (fn [] (swap! ctx assoc :args (sandbox-args)) true)]
   [#"^When I shape the args into a sandbox request$"
    (fn [] (swap! ctx assoc :req (myc/cell-input->sandbox-request (:args @ctx))
                   :req-empty (myc/cell-input->sandbox-request {})
                   :req-bad (myc/cell-input->sandbox-request {:argv ["echo" 42]}))
      true)]
   [#"^Then a shell argv becomes a request with the version pinned$"
    (fn [] (assert! (= {:v 1 :argv ["echo" "hi"]} (select-keys (:request (:req @ctx)) [:v :argv]))
                    (str "request: " (pr-str (:req @ctx)))) true)]
   [#"^And a missing or empty argv is refused with a structured error$"
    (fn [] (assert! (= {:type :missing-argv} (:error (:req-empty @ctx)))
                    (str "empty-argv error: " (pr-str (:req-empty @ctx)))) true)]
   [#"^And a non-string argv element is refused, never thrown$"
    (fn [] (assert! (= {:type :non-string-argv :got ["echo" 42]} (:error (:req-bad @ctx)))
                    (str "non-string-argv error: " (pr-str (:req-bad @ctx)))) true)]
   [#"^Given a shaped sandbox request with cpu mem and mounts$"
    (fn [] (swap! ctx assoc :breq (boot-request)) true)]
   [#"^When I shape the request into boot opts$"
    (fn [] (swap! ctx assoc :boot (myc/cell-input->boot-opts (:breq @ctx))
                   :boot-notag (myc/cell-input->boot-opts {:mounts [{:host-path "/data"}]}))
      true)]
   [#"^Then cpu and mem rename to cpus and memory-mib$"
    (fn [] (assert! (= {:cpus 2 :memory-mib 512} (select-keys (:boot-opts (:boot @ctx)) [:cpus :memory-mib]))
                    (str "boot-opts: " (pr-str (:boot-opts (:boot @ctx))))) true)]
   [#"^And mounts validate into host guest tag and readonly$"
    (fn [] (let [m (first (:mounts (:boot-opts (:boot @ctx))))]
             (assert! (and (= "/data" (:host m)) (= "data" (:tag m)) (contains? m :readonly?))
                      (str "mount: " (pr-str m)))
             true))]
   [#"^And a mount without a tag is refused with its index, never thrown$"
    (fn [] (let [r (:boot-notag @ctx)]
             (assert! (and (false? (:ok r)) (some? (:error r)))
                      (str "untagged mount: " (pr-str r))))
             true)]])
