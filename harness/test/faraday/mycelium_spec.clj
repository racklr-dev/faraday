;; faraday.mycelium-spec — the writ spec for faraday.mycelium's dispatch
;; bridge (D4/D6/D7): `route` folds over [pred result-key] edges and returns
;; the first result-key whose predicate holds over the data; a :data predicate
;; IS a faraday.policy EDN form (check-form rejects, eval-form interprets),
;; so there is no second predicate interpreter. Pins first-match-wins, the
;; nil/no-match case, the policy-DSL dispatch, and the rejected-form no-match.
;;
;; UC6 adds the guardrail VERDICT lattice: coerce-verdict/verdict-holds?/
;; verdict-not/combine-verdicts compose pass/nudge/fail/block, eval-verdict/
;; route-verdict make the dispatch decision a verdict (block = hard deny,
;; distinct from fail = silent no-match).
(ns faraday.mycelium-spec
  (:require [clojure.string :as str]
            [faraday.mycelium :as myc]
            [writ.spec :refer [spec ann refine law graph]]))

(spec faraday.mycelium {:require :tested})

(ann route [(Map Any Any) (Vec Any) -> Any])
(ann eval-predicate [Any Any -> Any])
(ann eval-verdict [Any Any -> Any])
(ann coerce-verdict [Any -> Any])
(ann verdict-holds? [Any -> Any])
(ann verdict-not [Any -> Any])
(ann combine-verdicts [Any Any -> Any])
(ann route-verdict [Any Any -> Any])
(ann classify-error [Any -> Any])
(ann retryable-error? [Any -> Any])
(ann step-breaker [Any Any Any Any -> Any])
(ann merge-parallel [Any -> Any])
(ann schema-conflicts [Any -> Any])
(ann compile-system [Any -> Any])
(ann system->dot [Any -> Any])
(ann serialize-workflow-state [Any -> Any])
(ann hydrate-workflow-state [Any Any -> Any])
(ann workflow-state->board [Any Any -> Any])
(ann reassignment-brief [Any Any -> Any])
(ann cell-input->sandbox-request [Any -> Any])
(ann validate-cell-input [Any Any -> Any])
(ann mount->boot [Any -> Any])
(ann cell-input->boot-opts [Any -> Any])

(refine ResultKey [k Any] (or (keyword? k) (nil? k)))

;; route takes (data, edges) to a result-key (keyword or nil).
(graph route
  {:states {:data (Map Any Any), :result-key ResultKey}
   :edges  {:data {[route (Vec Any)] #{:result-key}}}})

;; first-match wins: x=3 matches BOTH number? and pos?, so a first-vs-last
;; mutation is caught (returns :first, not :second).
(law first-match-wins
  (= :first
     (myc/route {:x 3}
                [[{:mime :data :form [:number? [:get :x]] :hash "h1"} :first]
                 [{:mime :data :form [:pos?    [:get :x]] :hash "h2"} :second]])))

;; a non-matching predicate set routes to nil (no edge fires)
(law no-match-is-nil
  (nil? (myc/route {:x -1}
                   [[{:mime :data :form [:pos? [:get :x]] :hash "h1"} :pos]])))

;; no edges -> nil
(law empty-edges-is-nil
  (nil? (myc/route {:x 1} [])))

;; a :data predicate is interpreted by faraday.policy's eval-form (D7):
;; [:> [:get :x] 10] reads the :x key and compares
(law data-predicate-uses-policy-dsl
  (and (= :big
          (myc/route {:x 20}
                     [[{:mime :data :form [:> [:get :x] 10] :hash "h"} :big]]))
       (nil? (myc/route {:x 5}
                        [[{:mime :data :form [:> [:get :x] 10] :hash "h"} :big]]))))

;; a :fasl predicate calls its :f fn over the data
(law fasl-predicate-dispatches
  (= :even
     (myc/route {:x 4}
                [[{:mime :fasl :f (fn [d] (even? (:x d))) :hash "h"} :even]
                 [{:mime :data :form [:pos? [:get :x]] :hash "h2"} :pos]])))

;; a :data form reading a key the data lacks is rejected by check-form -> no-match
(law rejected-data-form-is-no-match
  (nil? (myc/route {:x 1}
                   [[{:mime :data :form [:get :missing-key] :hash "h"} :k]])))

;; -- UC6: the guardrail verdict lattice --------------------------------------

;; coerce-verdict maps the guardrail return shapes to the lattice
(law coerce-maps-truthiness
  (and (= :pass (:verdict (myc/coerce-verdict true)))
       (= :pass (:verdict (myc/coerce-verdict 42)))
       (= :fail (:verdict (myc/coerce-verdict nil)))
       (= :fail (:verdict (myc/coerce-verdict false)))))

;; a verdict map passes through with its verdict + reason
(law coerce-passes-verdict-map
  (= {:verdict :block :reason "no"}
     (myc/coerce-verdict {:verdict :block :reason "no"})))

;; an unknown verdict is a fail (dispatch no-match), never a block
(law coerce-unknown-verdict-is-fail
  (= :fail (:verdict (myc/coerce-verdict {:verdict :huh :reason "?"}))))

;; verdict-holds?: pass/nudge hold, fail/block do not
(law holds-is-the-hold-axis
  (and (myc/verdict-holds? :pass)
       (myc/verdict-holds? :nudge)
       (not (myc/verdict-holds? :fail))
       (not (myc/verdict-holds? :block))))

;; verdict-not is an involution: pass<->fail, nudge<->block
(law not-is-an-involution
  (and (= :fail (myc/verdict-not :pass))
       (= :pass (myc/verdict-not :fail))
       (= :block (myc/verdict-not :nudge))
       (= :nudge (myc/verdict-not :block))
       (= :pass (myc/verdict-not (myc/verdict-not :pass)))
       (= :nudge (myc/verdict-not (myc/verdict-not :nudge)))))

;; :and takes the most severe verdict (block sticky, fail over nudge over pass)
(law and-is-most-severe
  (and (= :block (:verdict (myc/combine-verdicts :and [:pass :block])))
       (= :fail  (:verdict (myc/combine-verdicts :and [:pass :fail])))
       (= :nudge (:verdict (myc/combine-verdicts :and [:pass :nudge])))
       (= :pass  (:verdict (myc/combine-verdicts :and [:pass :pass])))))

;; :or holds on any pass, and a hard deny sticks over a soft one (no fail-open)
(law or-holds-and-block-sticks
  (and (= :pass  (:verdict (myc/combine-verdicts :or [:pass :fail])))
       (= :nudge (:verdict (myc/combine-verdicts :or [:nudge :fail])))
       (= :block (:verdict (myc/combine-verdicts :or [:block :fail])))
       (= :fail  (:verdict (myc/combine-verdicts :or [:fail :fail])))))

;; empty composition: vacuous truth for :and, vacuous false for :or
(law empty-composition-is-vacuous
  (and (= :pass (:verdict (myc/combine-verdicts :and [])))
       (= :fail (:verdict (myc/combine-verdicts :or [])))))

;; combine-verdicts :not negates the single verdict (the :not path)
(law combine-not-negates
  (and (= :fail  (:verdict (myc/combine-verdicts :not [:pass])))
       (= :block (:verdict (myc/combine-verdicts :not [:nudge])))))

;; a :fasl predicate returning a :block verdict does NOT fire route (the UC6 fix)
(law fasl-block-does-not-route
  (nil? (myc/route {:x 1}
                   [[{:mime :fasl :f (fn [_] {:verdict :block :reason "no"}) :hash "h"} :k]])))

;; route-verdict distinguishes a hard deny from a silent no-match
(law route-verdict-reports-block
  (and (= {:result-key nil :verdict :block :reason "no"}
          (myc/route-verdict {:x 1}
                             [[{:mime :fasl :f (fn [_] {:verdict :block :reason "no"}) :hash "h"} :k]]))
       (= :fail (:verdict (myc/route-verdict {:x -1}
                                             [[{:mime :data :form [:pos? [:get :x]] :hash "h"} :pos]])))))

;; route-verdict returns the held result-key + verdict for a pass
(law route-verdict-returns-held-key
  (= {:result-key :big :verdict :pass :reason nil}
     (myc/route-verdict {:x 20}
                        [[{:mime :data :form [:> [:get :x] 10] :hash "h"} :big]])))

;; -- UC4: the per-cell resilience ladder --------------------------------------

;; classify-error maps model-agent's breaker-open result to :circuit-open
(law classify-circuit-open
  (= {:type :circuit-open :reason "breaker open"}
     (myc/classify-error {:done {:error :circuit-open}})))

;; classify-error maps model-agent's invalid-action result to :step-invalid
(law classify-step-invalid
  (= {:type :step-invalid :reason "invalid action"}
     (myc/classify-error {:done {:error :step-invalid :failures 2}})))

;; a bare :timeout keyword is :timeout
(law classify-timeout-keyword
  (= {:type :timeout :reason "timeout"}
     (myc/classify-error :timeout)))

;; the scheduler/agent timeout map shapes are :timeout
(law classify-timeout-maps
  (and (= :timeout (:type (myc/classify-error {:timeout true})))
       (= :timeout (:type (myc/classify-error {:timeout? true})))))

;; a non-error is :unknown (total: classify-error never throws)
(law classify-non-error-is-unknown
  (and (= :unknown (:type (myc/classify-error nil)))
       (= :unknown (:type (myc/classify-error 42)))
       (= :unknown (:type (myc/classify-error "just a string")))))

;; a Throwable is :timeout or :fatal by its message text (JVM-free, jolt-safe)
(law classify-throwable-by-message
  (and (= :timeout (:type (myc/classify-error (ex-info "flaky cell timed out" {}))))
       (= :fatal   (:type (myc/classify-error (ex-info "boom" {}))))))

;; retryable-error? is the repair-rung axis: timeout/step-invalid retry, others do not
(law retryable-is-the-repair-axis
  (and (myc/retryable-error? :timeout)
       (myc/retryable-error? :step-invalid)
       (not (myc/retryable-error? :fatal))
       (not (myc/retryable-error? :circuit-open))
       (not (myc/retryable-error? :unknown))))

;; step-breaker: a retryable error with budget left retries (breaker unchanged)
(law step-retry-keeps-breaker
  (= {:action :retry :breaker {:failures 0 :open? false}}
     (myc/step-breaker {:failures 0 :open? false} :timeout 2 3)))

;; step-breaker: a non-retryable failure counts toward the threshold (:escalate)
(law step-fatal-counts-toward-threshold
  (= {:action :escalate :breaker {:failures 1 :open? false}}
     (myc/step-breaker {:failures 0 :open? false} :fatal 0 3)))

;; step-breaker: at the threshold the circuit opens -> :break
(law step-opens-circuit-at-threshold
  (= {:action :break :breaker {:failures 3 :open? true}}
     (myc/step-breaker {:failures 2 :open? false} :fatal 0 3)))

;; step-breaker: an already-open circuit stays open -> :circuit-open
(law step-open-stays-open
  (= {:action :circuit-open :breaker {:failures 3 :open? true}}
     (myc/step-breaker {:failures 3 :open? true} :timeout 5 3)))

;; -- UC3: the fork-join parallel merge ----------------------------------------

;; merge-parallel keys successes by member :name into :results
(law merge-keys-by-name
  (= {:results {:grep {:n 2} :outline {:n 3}}
      :errors []}
     (myc/merge-parallel [{:name :grep :result {:n 2}}
                          {:name :outline :result {:n 3}}])))

;; the merge is order-independent: the same multiset of outcomes merges
;; identically no matter which member finished first
(law merge-is-order-independent
  (let [a [{:name :grep :result {:n 2}}
           {:name :outline :result {:n 3}}
           {:name :read :result {:n 4}}]
        b (reverse a)]
    (= (myc/merge-parallel a)
       (myc/merge-parallel b))))

;; a failure (status :error) partitions into :errors, sorted by name, never :results
(law merge-partitions-errors
  (= {:results {:grep {:n 2}}
      :errors [{:name :outline :error "boom"}]}
     (myc/merge-parallel [{:name :grep :result {:n 2}}
                          {:name :outline :status :error :error "boom"}])))

;; errors sort by name, so their order is deterministic too
(law merge-errors-sort-by-name
  (= [:a :b :c]
     (mapv :name
           (:errors
            (myc/merge-parallel [{:name :c :status :error :error "c"}
                                 {:name :a :status :error :error "a"}
                                 {:name :b :status :error :error "b"}])))))

;; a member without :status is a success; empty input is empty
(law merge-empty-and-default-status
  (and (= {:results {} :errors []} (myc/merge-parallel []))
       (= {:results {:x 1} :errors []}
          (myc/merge-parallel [{:name :x :result 1}]))))

;; a bare value keys by its position (total: merge-parallel never throws)
(law merge-bare-value-keys-by-position
  (= {:results {0 :a 1 :b} :errors []}
     (myc/merge-parallel [:a :b])))

;; -- UC7: cross-workflow compile (schema-conflict detection) -----------------

;; a cell used by 2 routes with 2 distinct schemas is a conflict
(law schema-conflict-detected
  (= [{:cell-id :grep :routes [:a :b] :schemas [{:in :str} {:in :int}]}]
     (myc/schema-conflicts
      {:a {:cells {:g {:id :grep :schema {:in :str}}}}
       :b {:cells {:g {:id :grep :schema {:in :int}}}}})))

;; the same schema across routes is NOT a conflict (no false positive)
(law schema-conflict-same-schema-not-conflict
  (= []
     (myc/schema-conflicts
      {:a {:cells {:g {:id :grep :schema {:in :str}}}}
       :b {:cells {:g {:id :grep :schema {:in :str}}}}})))

;; a cell used by only one route is never a conflict
(law schema-conflict-single-route-not-conflict
  (= []
     (myc/schema-conflicts
      {:a {:cells {:g {:id :grep :schema {:in :str}}}}})))

;; conflicts sort by cell-id (deterministic output)
(law schema-conflict-sorts-by-cell-id
  (= [:a :z]
     (mapv :cell-id
           (myc/schema-conflicts
            {:r1 {:cells {:z {:id :z :schema 1} :a {:id :a :schema 1}}}
             :r2 {:cells {:z {:id :z :schema 2} :a {:id :a :schema 2}}}}))))

;; a nil schema vs a typed schema is a conflict (bare-in-one-route counts)
(law schema-conflict-bare-vs-typed-is-conflict
  (= [{:cell-id :grep :routes [:a :b] :schemas [nil {:in :str}]}]
     (myc/schema-conflicts
      {:a {:cells {:g {:id :grep}}}
       :b {:cells {:g {:id :grep :schema {:in :str}}}}})))

;; empty/absent input is empty (total: schema-conflicts never throws)
(law schema-conflict-empty-is-empty
  (and (= [] (myc/schema-conflicts {}))
       (= [] (myc/schema-conflicts {:a {:cells {}}}))))

;; compile-system aggregates shared cells, the resource union, and conflicts
(law compile-system-aggregates
  (= {:routes {:a #{:grep :read} :b #{:grep}}
      :shared-cells #{:grep}
      :resources-needed #{:sandbox :fs}
      :schema-conflicts [{:cell-id :grep :routes [:a :b]
                          :schemas [{:in :str} {:in :int}]}]}
     (myc/compile-system
      {:a {:cells {:g {:id :grep :schema {:in :str} :requires [:sandbox]}
                   :r {:id :read :schema {:in :path}}}}
       :b {:cells {:g {:id :grep :schema {:in :int} :requires [:fs]}}}})))

;; system->dot emits a digraph naming the shared cell + a route cluster
(law system->dot-emits-digraph
  (let [dot (myc/system->dot
             (myc/compile-system
              {:a {:cells {:g {:id :grep :schema {:in :str}}}}
               :b {:cells {:g {:id :grep :schema {:in :int}}}}}))]
    (and (str/starts-with? dot "digraph system")
         (str/includes? dot "fillcolor=lightyellow")
         (str/includes? dot "cluster_"))))

;; -- UC8: persist/resume (serialize/hydrate a halted workflow state) ---------

;; serialize drops the manifest + fn-valued derived fns (re-attached on resume)
(law serialize-drops-manifest-and-fns
  (= {:session-id "s1" :data {:x 1} :status :halted}
     (myc/serialize-workflow-state
      {:session-id "s1" :manifest {:cells {}} :data {:x 1} :status :halted
       :step-fn (fn [_] nil) :goal-fn (fn [_] nil)})))

;; the live data (breaker, transcript, nested maps) survives unchanged
(law serialize-keeps-live-data
  (= {:breaker {:grep {:failures 1 :open? false}}
      :transcript [{:role :tool-result :status "ok"}]}
     (myc/serialize-workflow-state
      {:breaker {:grep {:failures 1 :open? false}}
       :transcript [{:role :tool-result :status "ok"}]
       :manifest {:cells {}}})))

;; serialize is total: nil, a non-map, a fn-only map, and empty input -> {}
(law serialize-is-total
  (and (= {} (myc/serialize-workflow-state nil))
       (= {} (myc/serialize-workflow-state 42))
       (= {} (myc/serialize-workflow-state {}))
       (= {} (myc/serialize-workflow-state {:step-fn (fn [])}))))

;; hydrate re-attaches the manifest to the stored subset
(law hydrate-reattaches-manifest
  (= {:data {:x 1} :manifest {:cells {:g {:id :grep}}}}
     (myc/hydrate-workflow-state {:data {:x 1}} {:cells {:g {:id :grep}}})))

;; hydrate is total: a nil stored map hydrates to just the manifest
(law hydrate-is-total
  (= {:manifest {:cells {}}} (myc/hydrate-workflow-state nil {:cells {}})))

;; the round-trip is lossless for the data subset (manifest + fns re-attached)
(law serialize-hydrate-round-trips
  (let [state {:session-id "s1" :manifest {:cells {:g {:id :grep}}}
               :data {:x 1} :current-cell :grep
               :breaker {:grep {:failures 1 :open? false}}
               :transcript [{:role :cell-result :cell :grep}] :status :halted}
        m (:manifest state)]
    (= (dissoc state :manifest)
       (dissoc (myc/hydrate-workflow-state
                (myc/serialize-workflow-state state) m)
               :manifest))))

;; -- UC10: the workflow as a console observable (the pure read-model projection)

;; the projection reads name from the manifest, id/status/cell/turns from state
(law workflow-board-projects-name-and-state
  (= {:workflow-id "thr_w" :name "grep-then-summarize" :status :yielded
      :cell :grep :open-circuits [] :last-decision nil :turns 3}
     (myc/workflow-state->board
      {:name "grep-then-summarize" :id :wf}
      {:thread-id "thr_w" :status :yielded :pending-name :grep :turns 3})))

;; an open per-cell breaker surfaces as an open circuit; closed/absent do not
(law workflow-board-open-circuits
  (= [:grep]
     (:open-circuits
      (myc/workflow-state->board
       {:name "wf"}
       {:thread-id "t" :breaker {:grep {:failures 3 :open? true}
                                 :read {:failures 0 :open? false}}}))))

;; the most recent predicate decision is carried through unchanged
(law workflow-board-carries-last-decision
  (= {:cell :grep :verdict :pass :reason "x matches"}
     (:last-decision
      (myc/workflow-state->board
       {:name "wf"}
       {:thread-id "t"
        :last-decision {:cell :grep :verdict :pass :reason "x matches"}}))))

;; total: nil manifest + nil state -> a bare row (no throw, no effect)
(law workflow-board-is-total
  (and (= {:workflow-id "?" :name "workflow" :status nil :cell nil
           :open-circuits [] :last-decision nil :turns nil}
          (myc/workflow-state->board nil nil))
       (= {:workflow-id "?" :name "workflow" :status nil :cell nil
           :open-circuits [] :last-decision nil :turns nil}
          (myc/workflow-state->board 42 "not-a-map"))))

;; -- UC9: reassignment briefs (base-brief + error-section merge) --------------

;; base keys are preserved, the classified error nests under :error
(law brief-merges-base-and-error
  (= {:cell :grep :input {:x 1} :error {:type :timeout :reason "timed out"}}
     (myc/reassignment-brief {:cell :grep :input {:x 1}}
                             {:type :timeout :reason "timed out"})))

;; an :output carried in the base brief survives the merge unchanged
(law brief-carries-output
  (= {:cell :grep :input {:x 1} :output {:r 2}
      :error {:type :fatal :reason "boom"}}
     (myc/reassignment-brief {:cell :grep :input {:x 1} :output {:r 2}}
                             {:type :fatal :reason "boom"})))

;; a classify-error result is exactly the error section (the real repair seam)
(law brief-accepts-classified-error
  (= {:cell :grep :input {} :error {:type :circuit-open :reason "breaker open"}}
     (myc/reassignment-brief {:cell :grep :input {}}
                             (myc/classify-error {:done {:error :circuit-open}}))))

;; total: nil base / non-map error section degrade to a bare but complete brief
(law brief-is-total
  (and (= {:error {:type :unknown :reason nil}}
          (myc/reassignment-brief nil nil))
       (= {:error {:type :unknown :reason nil}}
          (myc/reassignment-brief 42 "not-a-map"))
       (= {:cell :c :error {:type :unknown :reason nil}}
          (myc/reassignment-brief {:cell :c} nil))))

;; -- UC1: tool calls as cells (arg->request shaping) --------------------------

;; a shell argv shapes into a request with :v pinned and :argv normalized
(law sandbox-request-shapes-argv
  (= {:ok true :request {:v 1 :argv ["echo" "hi"]}}
     (myc/cell-input->sandbox-request {:argv ["echo" "hi"]})))

;; a non-empty vector of strings is the one invariant the exec path enforces
(law sandbox-request-keeps-vector-of-strings
  (= {:ok true :request {:v 1 :argv ["sh" "-c" "true"]}}
     (myc/cell-input->sandbox-request {:argv ["sh" "-c" "true"]})))

;; a missing argv is a structured error, not a throw
(law sandbox-request-missing-argv
  (= {:ok false :error {:type :missing-argv}}
     (myc/cell-input->sandbox-request {})))

;; an empty argv is refused (the E2BIG/empty-command failure mode)
(law sandbox-request-empty-argv
  (= {:ok false :error {:type :empty-argv}}
     (myc/cell-input->sandbox-request {:argv []})))

;; a non-vector argv is refused
(law sandbox-request-non-vector-argv
  (= {:ok false :error {:type :non-vector-argv :got "echo hi"}}
     (myc/cell-input->sandbox-request {:argv "echo hi"})))

;; a non-string argv element is refused
(law sandbox-request-non-string-argv
  (= {:ok false :error {:type :non-string-argv :got ["echo" 42]}}
     (myc/cell-input->sandbox-request {:argv ["echo" 42]})))

;; a present image must be a non-blank string; optional fields pass through
(law sandbox-request-image-and-optionals
  (and (= {:ok true :request {:v 1 :argv ["true"] :image "alpine:3.20"
                              :cpu 2 :mem-mb 512}}
          (myc/cell-input->sandbox-request
           {:argv ["true"] :image "alpine:3.20" :cpu 2 :mem-mb 512}))
       (= {:ok false :error {:type :bad-image :got ""}}
          (myc/cell-input->sandbox-request {:argv ["true"] :image ""}))))

;; total: a non-map args degrades to a structured error, never a throw
(law sandbox-request-is-total
  (and (= {:ok false :error {:type :non-map-args}}
          (myc/cell-input->sandbox-request nil))
       (= {:ok false :error {:type :non-map-args}}
          (myc/cell-input->sandbox-request "argv"))))

;; -- UC1: validate-cell-input (the general compile-time input validation) ----

;; a valid call against a matching schema passes
(law cell-input-valid-passes
  (:ok (myc/validate-cell-input
        {:type "object" :properties {:title {:type "string"}} :required ["title"]}
        {:title "fix the leak"})))

;; a nil or non-object schema accepts anything (no schema -> no rejection)
(law cell-input-no-schema-accepts
  (and (:ok (myc/validate-cell-input nil {:anything 1}))
       (:ok (myc/validate-cell-input {:type "array"} {:anything 1}))))

;; a non-map args against an object schema -> :non-map-args
(law cell-input-non-map-args
  (= {:ok false :error {:type :non-map-args :got "title"}}
     (myc/validate-cell-input {:type "object" :properties {}} "title")))

;; a missing required field -> :missing-required
(law cell-input-missing-required
  (= {:ok false :error {:type :missing-required :field "title"}}
     (myc/validate-cell-input
      {:type "object" :properties {:title {:type "string"}} :required ["title"]}
      {})))

;; a present field with the wrong type -> :type-mismatch
(law cell-input-type-mismatch
  (= {:ok false :error {:type :type-mismatch :field "start" :got "10" :expected "integer"}}
     (myc/validate-cell-input
      {:type "object" :properties {:start {:type "integer"}} :required ["start"]}
      {:start "10"})))

;; an array whose :items type rejects an element -> :bad-item with the index
(law cell-input-bad-array-item
  (= {:ok false :error {:type :bad-item :field "argv" :index 1 :got 7 :expected "string"}}
     (myc/validate-cell-input
      {:type "object" :properties {:argv {:type "array" :items {:type "string"}}}
       :required ["argv"]}
      {:argv ["ls" 7]})))

;; required is checked before properties (a missing field beats a type mismatch)
(law cell-input-missing-beats-mismatch
  (= {:ok false :error {:type :missing-required :field "id"}}
     (myc/validate-cell-input
      {:type "object" :properties {:id {:type "string"}} :required ["id"]}
      {})))

;; extra fields beyond the schema are tolerated (no additionalProperties:false)
(law cell-input-extra-fields-tolerated
  (:ok (myc/validate-cell-input
        {:type "object" :properties {:title {:type "string"}} :required ["title"]}
        {:title "x" :unexpected 42})))

;; -- UC5: sandbox exec as a cell (request -> boot-opts shaping) --------------

;; :cpu -> :cpus and :mem-mb -> :memory-mib (the key renames the pool reads)
(law boot-opts-renames-resource-keys
  (= {:ok true :boot-opts {:cpus 2 :memory-mib 512}}
     (myc/cell-input->boot-opts {:cpu 2 :mem-mb 512})))

;; a non-blank image passes through; a blank/nil image is dropped (pool default)
(law boot-opts-passes-image-through
  (and (= {:ok true :boot-opts {:image "alpine:3.20"}}
          (myc/cell-input->boot-opts {:image "alpine:3.20"}))
       (= {:ok true :boot-opts {}}
          (myc/cell-input->boot-opts {:image ""}))
       (= {:ok true :boot-opts {}}
          (myc/cell-input->boot-opts {:image nil}))))

;; a mount validates into {:host :guest :tag :readonly?} (host-path->host,
;; readonly->readonly?, guest defaults to /mnt/<tag>)
(law boot-opts-maps-mounts
  (= {:ok true :boot-opts {:mounts [{:host "/data" :guest "/mnt/data"
                                     :tag "data" :readonly? false}
                                    {:host "/code" :guest "/mnt/code"
                                     :tag "code" :readonly? true}]}}
     (myc/cell-input->boot-opts
      {:mounts [{:host-path "/data" :tag "data"}
                {:host-path "/code" :tag "code" :readonly true}]})))

;; a mount without a non-empty :tag is refused with its index, never thrown
(law boot-opts-refuses-bad-mount
  (= {:ok false :error {:type :bad-mount :index 1 :got {:host-path "/x" :tag ""}}}
     (myc/cell-input->boot-opts
      {:mounts [{:host-path "/ok" :tag "ok"}
                {:host-path "/x" :tag ""}]})))

;; the boot-opts mapping is total: non-map request and non-vector mounts refuse
(law boot-opts-is-total
  (and (= {:ok false :error {:type :non-map-request}}
          (myc/cell-input->boot-opts nil))
       (= {:ok false :error {:type :non-map-request}}
          (myc/cell-input->boot-opts "not-a-map"))
       (= {:ok false :error {:type :non-vector-mounts :got {:tag "x"}}}
          (myc/cell-input->boot-opts {:mounts {:tag "x"}}))))

;; an empty request shapes into an empty boot-opts map (the caller merges defaults)
(law boot-opts-empty-request-is-empty
  (= {:ok true :boot-opts {}}
     (myc/cell-input->boot-opts {})))
