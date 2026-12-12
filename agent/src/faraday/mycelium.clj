;; faraday.mycelium — the mycelium integration in faraday's own dependency
;; graph (the agent module). Distinct from the standalone mycelium/ submodule
;; (faraday.mycelium-gate), which only proves mycelium resolves + computes on
;; jolt; this namespace is the real seam (see spec/mycelium.feature, D4/D6/D7).
;;
;; A graph edge carries a dispatch predicate (one of {data, fasl, jimg},
;; dispatched by an explicit :mime and always content-hashed) and a result-key;
;; `route` folds over edges and returns the first result-key whose predicate
;; holds over the data. A :data predicate IS a faraday.policy EDN form —
;; statically rejected by check-form, interpreted by eval-form against the cell
;; data as its typed env — so there is no second predicate interpreter (D7).
;;
;; UC6 — policy-as-predicate: a dispatch predicate now speaks faraday's
;; guardrail VERDICT lattice {:pass :nudge :fail :block} (the faraday.agent.mw
;; seam), not a raw boolean. A :fasl predicate (a named fn) may return a
;; verdict map {:verdict :block :reason ..}; a :block is a hard deny that stops
;; the fold and routes to UC9's reassignment brief, distinct from a :fail
;; (silent no-match). The composition of verdicts (:and/:or/:not) is the pure
;; core (combine-verdicts).
;;
;; This namespace is PURE and TOTAL (no throw, no effect) so writ can check it:
;; a malformed edge or an un-evaluable predicate is a no-match, not an error.
;; The hard-error path for a malformed manifest lives at load time
;; (check-policy), not in the runtime fold.
(ns faraday.mycelium
  (:require [clojure.string :as str]
            [faraday.policy :as policy]))

(def mimes
  "The dispatch-predicate mimetype set, exactly {data, fasl, jimg} (D6).
  :data = a faraday.policy EDN form; :fasl = a named fn (jolt-watch-reloaded);
  :jimg = a jolt.image-dump!'d closure (stateful, reserved for UC8)."
  #{:data :fasl :jimg})

;; -- the guardrail verdict lattice (UC6) --------------------------------------
;; The same four values faraday.agent.mw's predicate hooks return, here inlined
;; so this namespace stays a leaf over faraday.policy (no agent.mw dep). The
;; dispatch context differs from the guardrail context at exactly ONE case: an
;; un-evaluable predicate. mw records it :skip (a hook that cannot run must
;; never block a step); a dispatch predicate records it :fail (a predicate that
;; cannot be evaluated cannot fire its edge). The mycelium_verdict_test proves
;; coerce-verdict agrees with mw/predicate-verdict everywhere else.

(def verdicts
  "The verdict lattice values: :pass (clean hold), :nudge (hold + warning),
  :fail (soft deny / no-match), :block (hard deny -> UC9 reassignment brief)."
  #{:pass :nudge :fail :block})

(def verdict-rank
  "Severity order for composition: pass < nudge < fail < block."
  {:pass 0 :nudge 1 :fail 2 :block 3})

(defn coerce-verdict
  "A predicate's return value -> {:verdict kw :reason s-or-nil} in the guardrail
  lattice. nil/false -> :fail; true or any truthy non-map -> :pass; a map
  {:verdict v :reason s} with v in `verdicts` -> that verdict + its reason; a
  map with an unknown/absent verdict -> :fail. Total."
  [ret]
  (cond
    (map? ret)
    (let [v (keyword (:verdict ret))]
      (if (contains? verdicts v)
        {:verdict v :reason (or (:reason ret) (:why ret))}
        {:verdict :fail :reason (str "unknown verdict " (pr-str (:verdict ret)))}))
    ret {:verdict :pass :reason nil}
    :else {:verdict :fail :reason nil}))

(defn verdict-holds?
  "A verdict (keyword or {:verdict kw}) -> boolean: :pass/:nudge hold (the edge
  fires), :fail/:block do not."
  [v]
  (contains? #{:pass :nudge} (if (map? v) (:verdict v) v)))

(defn verdict-not
  "Negate one verdict keyword: pass<->fail, nudge<->block — an involution over
  the hold axis that preserves the 'qualified' flag (nudge/block are the
  qualified hold/deny, pass/fail the neutral ones)."
  [v]
  (case v :pass :fail :fail :pass :nudge :block :block :nudge v))

(defn combine-verdicts
  "Compose predicate verdicts over the guardrail lattice. op :and -> all must
  hold, deny severity is the worst (block > fail); op :or -> any may hold, a
  clean hold wins over a warned hold, and a hard deny sticks over a soft one
  (fail-open is impossible: block > fail in the deny case). Empty :and ->
  :pass (vacuous true), empty :or -> :fail (vacuous false). Inputs are verdicts
  (a keyword in `verdicts`, or a {:verdict kw} map), normalized by `kw`. Total."
  [op xs]
  (let [xs (if (sequential? xs) xs [])
        kw (fn [v]
             (cond
               (keyword? v) (if (contains? verdicts v) v :fail)
               (map? v)     (let [k (keyword (:verdict v))]
                              (if (contains? verdicts k) k :fail))
               :else        (if v :pass :fail)))
        vs (mapv kw xs)
        any? (fn [v] (boolean (some #(= v %) vs)))]
    (case op
      :not {:verdict (verdict-not (kw (first xs))) :reason nil}
      :and (cond (any? :block) {:verdict :block :reason nil}
                 (any? :fail)  {:verdict :fail  :reason nil}
                 (any? :nudge) {:verdict :nudge :reason nil}
                 :else         {:verdict :pass  :reason nil})
      :or  (cond (any? :pass)  {:verdict :pass  :reason nil}
                 (any? :nudge) {:verdict :nudge :reason nil}
                 (any? :block) {:verdict :block :reason nil}
                 :else         {:verdict :fail  :reason nil})
      {:verdict :pass :reason nil})))

;; -- predicate evaluation ------------------------------------------------------

(defn eval-verdict
  "Evaluate one edge predicate to its verdict {:verdict kw :reason s}. Total:
  an un-evaluable predicate — unknown :mime, a missing/non-fn :f, a :jimg
  (reserved), a :data form check-form rejects against (keys data), or a
  type-mismatched form eval-form raises on — is :fail (a dispatch no-match).
  Manifest load validation (check-policy) is the hard-error path."
  [{:keys [mime form f]} data]
  (case mime
    :data (if (nil? (policy/check-form form (set (keys data))))
            (try (coerce-verdict (policy/eval-form form data))
                 (catch Throwable _ {:verdict :fail :reason "eval-form threw"}))
            {:verdict :fail :reason "check-form rejected"})
    :fasl (if (fn? f) (coerce-verdict (f data)) {:verdict :fail :reason "not a fn"})
    :jimg {:verdict :fail :reason "jimg reserved"}
    {:verdict :fail :reason (str "unknown mime " mime)}))

(defn eval-predicate
  "Evaluate one edge predicate to a boolean (does it hold?). A :fasl fn may
  return a verdict map {:verdict :block ...}; it does NOT hold then (the UC6
  fix: a hard deny is not a match). Total."
  [pred data]
  (verdict-holds? (eval-verdict pred data)))

(defn route
  "The dispatch bridge: fold over [pred result-key] edges, returning the
  result-key of the FIRST predicate that holds over data, or nil when none
  holds. Total: a non-pair edge is skipped. Every predicate carries its content
  hash (D4); the fold is deterministic and stops at the first match."
  [data edges]
  (reduce (fn [_ edge]
            (if (and (vector? edge) (= 2 (count edge)))
              (when (eval-predicate (nth edge 0) data)
                (reduced (nth edge 1)))
              nil))
          nil edges))

(defn route-verdict
  "The verdict-aware dispatch bridge: fold edges and return the first edge whose
  predicate holds (:pass/:nudge) as {:result-key k :verdict v :reason s}. A
  :block verdict stops the fold immediately with {:result-key nil :verdict
  :block :reason s} — a hard deny routes to UC9's reassignment brief, not a
  silent no-match — even if a later edge would pass. No edge holds ->
  {:result-key nil :verdict :fail :reason nil}. Total: a non-pair edge is
  skipped."
  [data edges]
  (reduce (fn [acc edge]
            (if (and (vector? edge) (= 2 (count edge)))
              (let [v (eval-verdict (nth edge 0) data)
                    verdict (:verdict v)]
                (cond
                  (= :block verdict)
                  (reduced {:result-key nil :verdict :block :reason (:reason v)})

                  (verdict-holds? verdict)
                  (reduced {:result-key (nth edge 1) :verdict verdict :reason (:reason v)})

                  :else acc))
              acc))
          {:result-key nil :verdict :fail :reason nil}
          (if (sequential? edges) edges [])))

;; -- per-cell resilience ladder (UC4) -----------------------------------------
;; Reuse faraday.agent.model's escalation ladder (repair -> escalate ->
;; circuit-break via a {:failures n :open? b} breaker atom) but over CELL
;; handler errors, not model actions. The PURE core is classify-error (an
;; error value -> a resilience type) + retryable-error? + step-breaker (one
;; pure transition of the breaker given a classified error). The impure
;; wrapper that composes them over a breaker atom (with-resilience) lives in
;; faraday.mycelium.resilience, off this writ-checked namespace.

(def resilience-types
  "The per-cell resilience error vocabulary (UC4). :timeout (a slow/flaky cell)
  and :step-invalid (a malformed cell result) are retryable -> the repair rung;
  :circuit-open is terminal (the breaker is already open -> UC9's reassignment
  brief, never a spin); :fatal is a thrown exception -> escalate then break;
  :unknown is anything unclassifiable."
  #{:timeout :step-invalid :circuit-open :fatal :unknown})

(defn classify-error
  "Classify a cell attempt's error into {:type kw :reason s-or-nil} over
  `resilience-types`. Total: nil/false and unknown shapes -> :unknown. Pure and
  JVM-free (a Throwable is classified by its message text, not its Java class),
  so it runs on jolt and writ can prove it. The shapes are faraday's own error
  vocabulary: model-agent's {:done {:error :circuit-open|:step-invalid}}, the
  scheduler/agent {:timeout true} / {:timeout? true}, a bare :timeout keyword,
  and a thrown Throwable (message matches /timeout/ -> :timeout, else :fatal)."
  [x]
  (let [kw->type (fn [k]
                   (let [n (name k)]
                     (cond
                       (re-find #"(?i)timeout" n) :timeout
                       (= "circuit-open" n)       :circuit-open
                       (= "step-invalid" n)       :step-invalid
                       (= "fatal" n)              :fatal
                       (= "unknown" n)            :unknown
                       :else                      :unknown)))
        ;; a Throwable's message (a string) for a Throwable, nil otherwise.
        ;; ex-message is total on jolt (nil for a non-Throwable) but throws on
        ;; the JVM, so the catch (not instance?, which Bend rejects) makes it
        ;; total on both. A message-less Throwable is indistinguishable from a
        ;; non-Throwable and classifies :unknown — acceptable.
        msg (try (ex-message x) (catch Throwable _ nil))]
    (cond
      (keyword? x) {:type (kw->type x) :reason (name x)}

      (map? x)
      (let [done-error (get-in x [:done :error])
            err        (:error x)
            timeout?   (or (:timeout x) (:timeout? x))
            t          (cond
                         done-error (kw->type done-error)
                         timeout?   :timeout
                         err        (kw->type err)
                         :else      :unknown)]
        {:type t
         :reason (case t
                   :timeout      "timed out"
                   :circuit-open "breaker open"
                   :step-invalid "invalid action"
                   (some-> done-error name))})

      ;; a Throwable with a message: its text decides :timeout vs :fatal
      (string? msg)
      {:type (if (re-find #"(?i)timed?\s*out|timeout" msg) :timeout :fatal)
       :reason msg}

      :else {:type :unknown :reason (when (some? x) (str x))})))

(defn retryable-error?
  "Whether a classified error type drives the repair rung (a retry). :timeout
  and :step-invalid retry; :fatal, :circuit-open and :unknown do not (they
  escalate or break)."
  [t]
  (contains? #{:timeout :step-invalid} t))

(defn step-breaker
  "One pure transition of the per-cell breaker (the {:failures n :open? b}
  shape model-agent's breaker atom holds), reusing its ladder semantics: an
  open circuit stays open -> :circuit-open; a retryable error with attempts
  left -> :retry (breaker unchanged, a transient error does not count toward
  the threshold); any other failure increments :failures and, at the threshold,
  opens the circuit -> :break (else :escalate, a recorded failure under the
  threshold). Returns {:action kw :breaker {:failures n :open? b}}."
  [{:keys [failures open?]} err-type remaining-attempts breaker-threshold]
  (let [num (fn [x] (if (number? x) x 0))
        failures (num failures)
        open? (boolean open?)
        attempts (num remaining-attempts)]
    (cond
      open? {:action :circuit-open :breaker {:failures failures :open? true}}

      (and (retryable-error? err-type) (pos? attempts))
      {:action :retry :breaker {:failures failures :open? false}}

      :else
      (let [n (inc failures)
            ;; a threshold that is not a number never opens the circuit: a
            ;; malformed ladder escalates rather than silently breaking the cell.
            open? (and (number? breaker-threshold) (>= n breaker-threshold))]
        {:action (if open? :break :escalate)
         :breaker {:failures n :open? open?}}))))

;; -- fork-join parallel merge (UC3) -------------------------------------------
;; N parallel cell results (a join node :strategy :parallel) fold into one
;; deterministic value. This is the PURE merge fn; the concurrency that
;; produces the outcomes is faraday.agent.scheduler's (gherkin), not here.

(defn merge-parallel
  "UC3 — the pure fork-join merge. Fold a vector of parallel member outcomes
  (each {:name k :result v :status :ok|:error, with :error msg on a failure —
  the join-node member shape, matching the standalone mycelium's outcome shape
  and the scheduler's folded :subagent-results) into one deterministic value
  {:results {k v} :errors [{:name k :error m}]}. Successes key into :results
  by member :name, so the merge is identical no matter which member finished
  first; failures collect into :errors sorted by :name. A member without
  :name keys by its position, a member without :status is a success, a
  non-map outcome is a bare success keyed by its position. Total and pure —
  a join node's members have distinct names (validated upstream), so the
  name-keyed fold is order-independent."
  [outcomes]
  (let [outcomes (if (sequential? outcomes) outcomes [])
        name-of   (fn [i o] (if (map? o) (or (:name o) i) i))
        status-of (fn [o] (if (and (map? o) (= :error (:status o))) :error :ok))
        value-of  (fn [o] (if (map? o) (:result o) o))
        error-of  (fn [o] (if (map? o) (:error o) nil))
        pairs (map-indexed (fn [i o]
                             [(name-of i o) (status-of o) (value-of o) (error-of o)])
                           outcomes)]
    {:results (reduce (fn [m [name status val _]]
                        (if (= :ok status) (assoc m name val) m))
                      {} pairs)
     :errors  (->> (keep (fn [[name status _ err]]
                           (when (= :error status)
                             {:name name
                              :error (or err (str "member " (pr-str name) " failed"))}))
                         pairs)
                   (sort-by (comp str :name)))}))

;; UC7 — cross-workflow compile: pure schema-conflict detection over a
;; route->manifest map (the compile-time honesty check, mirroring the upstream
;; mycelium.system/compile-system but total and JVM-free so writ can check it).
;; A manifest's :cells is {cell-name cell-def}; cell-def is
;; {:id cell-id :schema schema-form :requires [...]}. A cell used by 2+ routes
;; with 2+ DISTINCT schemas is a conflict.

(defn- manifest-map
  "Coerce arbitrary input to a {route manifest} map: a map passes through, a
  sequential keeps its pairwise entries (non-pair elements dropped), and
  anything else is empty. Total."
  [x]
  (cond
    (map? x) x
    (sequential? x) (into {} (keep (fn [e] (when (sequential? e) [(first e) (second e)])) x))
    :else {}))

(defn- manifest-cells
  "A manifest's :cells as a map: the :cells value when it is a map, else empty.
  A non-map manifest has no cells. Total."
  [manifest]
  (let [c (when (map? manifest) (:cells manifest))]
    (if (map? c) c {})))

(defn- manifest-requires
  "A cell-def's :requires as a collection: the value when it is a sequential,
  map or set, else empty. Total."
  [cell-def]
  (let [r (when (map? cell-def) (:requires cell-def))]
    (if (or (sequential? r) (map? r) (set? r)) r [])))

(defn schema-conflicts
  "UC7 — pure schema-conflict detection over a route->manifest map. Each
  manifest's :cells is {cell-name cell-def} where cell-def is {:id cell-id
  :schema schema-form}. Returns a vector of conflict maps {:cell-id k :routes
  [..] :schemas [..]}, one per cell used by 2+ routes with 2+ distinct schemas,
  sorted by cell-id (routes and schemas in sorted-route order, deterministic).
  Total: a cell-def without :id is skipped, a nil/absent :schema is a distinct
  schema value (a cell typed in one route and bare in another is a conflict),
  and empty/absent fields are empty."
  [route-manifest-map]
  (let [route-manifest-map (manifest-map route-manifest-map)
        entries (->> (for [[route manifest] route-manifest-map
                           [_ cell-def] (manifest-cells manifest)
                           :let [cid (:id cell-def)]
                           :when (some? cid)]
                       {:cell-id cid :route route :schema (:schema cell-def)})
                     (sort-by (juxt (comp str :cell-id) (comp str :route))))
        by-id (group-by :cell-id entries)]
    (vec
     (for [[cid es] by-id
           :let [distinct-schemas (vec (distinct (map :schema es)))]
           :when (and (> (count es) 1)
                      (> (count distinct-schemas) 1))]
       {:cell-id cid
        :routes  (mapv :route es)
        :schemas distinct-schemas}))))

(defn compile-system
  "UC7 — pure cross-workflow compile over a route->manifest map (the same shape
  schema-conflicts reads). Returns {:routes {route #{cell-id}} :shared-cells
  #{..} :resources-needed #{..} :schema-conflicts [..]}: shared cells are used
  by 2+ routes, resources-needed is the union of every cell's :requires, and
  schema-conflicts is (schema-conflicts route-manifest-map). Total: a cell-def
  without :id is skipped, a nil/absent :requires is empty."
  [route-manifest-map]
  (let [route-manifest-map (manifest-map route-manifest-map)
        routes (into {}
                     (for [[route manifest] route-manifest-map]
                       [route (set (keep :id (vals (manifest-cells manifest))))]))
        cell-routes (reduce (fn [acc [route cids]]
                              (reduce (fn [a cid] (update a cid (fnil conj #{}) route))
                                      acc cids))
                            {}
                            routes)
        shared-cells (set (keep (fn [[cid rs]]
                                  (when (> (count rs) 1) cid))
                                cell-routes))
        resources-needed (reduce (fn [acc [_ manifest]]
                                   (reduce (fn [a [_ cell-def]]
                                             (into a (manifest-requires cell-def)))
                                           acc
                                           (manifest-cells manifest)))
                                 #{}
                                 route-manifest-map)]
    {:routes           routes
     :shared-cells     shared-cells
     :resources-needed resources-needed
     :schema-conflicts (schema-conflicts route-manifest-map)}))

(defn system->dot
  "UC7 — pure DOT emission: the cross-workflow graph as a digraph string.
  Shared cells (used by 2+ routes) are filled nodes; each route is a cluster of
  its non-shared cells. Total and side-effect-free (clojure.string, no
  StringBuilder). The quote/newline chars are (char 34)/(char 10) so the
  emitter stays free of backslash escapes."
  [system]
  (let [nl (str (char 10))
        q  (fn [x] (str (char 34) x (char 34)))
        id (fn [x] (if (or (keyword? x) (symbol? x)) (name x) (str x)))
        shared (:shared-cells system)]
    (str "digraph system {" nl
         "  rankdir=LR;" nl
         "  compound=true;" nl
         "  node [shape=box];" nl nl
         (apply str
                (for [cid (sort-by str shared)]
                  (str "  " (q (id cid)) " [style=filled fillcolor=lightyellow];" nl)))
         nl
         (apply str
                (for [[route cells] (sort-by (comp str key) (:routes system))
                      :let [cluster (str/replace (id route) #"[^a-zA-Z0-9]" "_")
                            local (sort-by str (remove shared cells))]]
                  (str "  subgraph cluster_" cluster " {" nl
                       "    label=" (q (id route)) ";" nl
                       "    style=rounded;" nl
                       (apply str
                              (for [cid local]
                                (str "    " (q (str (id route) "/" (id cid)))
                                     " [label=" (q (id cid)) "];" nl)))
                       "  }" nl)))
         "}" nl)))

;; -- UC8: persist/resume (serialize/hydrate a halted workflow state) ----------
;; mycelium's store (halted workflow + resume) maps to faraday.agent.yield's
;; checkpoint!/restore-continuation/resume! + jolt.image/dump!: a waiting agent
;; is a checkpointed workflow, not a live future. The PURE core is the
;; serialize/hydrate of the workflow state map -- which fields survive a yield
;; (everything except the manifest and its derived fns, re-attached on resume).

(defn serialize-workflow-state
  "UC8 -- the pure serialize half. A halted workflow state map to its storable
   subset: the :manifest and any fn-valued derived fns (:step-fn, :goal-fn) are
   dropped -- the scheduler re-attaches them on resume, as faraday.agent.yield/
   resumable does -- and the rest (the live data: :session-id :data :breaker
   :transcript :status ...) survives unchanged. Total: nil/non-map -> {}."
  [state]
  (if (map? state)
    (into {} (remove (fn [[k v]] (or (= :manifest k) (fn? v))) state))
    {}))

(defn hydrate-workflow-state
  "UC8 -- the pure hydrate half. The storable subset + a manifest back to the
   live workflow state map (the manifest re-attached). Total: a nil stored map
   hydrates to just {:manifest manifest}."
  [stored manifest]
  (assoc (if (map? stored) stored {}) :manifest manifest))

;; -- UC10: the workflow as a first-class console observable ------------------
;; mycelium lands in the read-model the console already IS (one glimmer board
;; ratom + read adapters), not in a new UI. The PURE core is the projection:
;; a workflow manifest + its live loop state (the faraday.agent.yield loop map)
;; -> one :workflows board row the Workflows tab renders. The impure half
;; (sample! polling a live runtime, record-run! pushing a gate row) is the
;; console board's existing sampler/push seams, not here.

(defn workflow-state->board
  "UC10 -- the pure read-model projection: a workflow manifest + its live loop
   state -> one :workflows board row. :workflow-id is the state's :thread-id
   (the yield thread); :name the manifest's :name; :status the state's :status
   keyword; :cell the state's :pending-name (the cell currently executing, or
   nil when parked/done); :open-circuits the cells whose per-cell breaker
   :open? is true (from the state's :breaker map); :last-decision the state's
   :last-decision (the most recent route-verdict, carried through unchanged);
   :turns the state's :turns. Total: a nil/non-map manifest or state
   contributes whatever id/name it has, the rest nil/empty."
  [manifest state]
  (let [manifest (if (map? manifest) manifest {})
        state (if (map? state) state {})]
    {:workflow-id (or (:thread-id state) (:id manifest) "?")
     :name (or (:name manifest) (:name state) (:id manifest) "workflow")
     :status (:status state)
     :cell (:pending-name state)
     :open-circuits (vec (for [[cell br] (:breaker state) :when (:open? br)] cell))
     :last-decision (:last-decision state)
     :turns (:turns state)}))

;; -- UC9: reassignment briefs (base-brief + error-section merge) --------------
;; A failed cell (schema/breaker error) becomes a reassignment brief -- the
;; payload of the harness repair step / HITL egress gate -- instead of a bare
;; retryable error the model would thrash on. The PURE core is the assembly: a
;; base brief ({:cell .. :input .. :output ..}) merged with a classified error
;; section (a classify-error result {:type .. :reason ..}). The impure half
;; (feeding the brief to wrap-repair / the HITL gate) is faraday's existing
;; repair/egress seams, not here.

(defn reassignment-brief
  "UC9 -- assemble a reassignment brief: merge a base brief ({:cell .. :input ..
   :output ..}) with an error section (a classify-error result {:type kw
   :reason s-or-nil}). The error nests under :error so 'which cell failed'
   stays distinct from 'why it failed'; base keys are preserved; a nil/non-map
   error section degrades to {:type :unknown :reason nil} so the brief is
   always a complete map. Pure, total, JVM-free."
  [base error-section]
  (let [base (if (map? base) base {})
        err  (if (map? error-section) error-section {})]
    (merge base {:error {:type (or (:type err) :unknown)
                         :reason (:reason err)}})))

;; -- UC1: tool calls as cells (arg->request shaping) --------------------------
;; Today flat tool-specs + ad-hoc arg parsing in the exec dispatch
;; (faraday.harness.exec/host-exec + faraday.ensemble/sandbox-exec-factory);
;; UC1 makes every tool a cell whose input/output are contracts schemas, and
;; compile-time input validation replaces the ad-hoc (:argv args)/(:title args)
;; checks. The PURE core is the arg->request shaper: validate a sandbox-bound
;; tool cell's raw :args against the sandbox-request contract and emit the
;; canonical request map request->boot-opts + the exec layer consume.

(defn cell-input->sandbox-request
  "UC1 -- shape a sandbox-bound tool cell's raw :args into a canonical sandbox
  request (the map faraday.ensemble/request->boot-opts + the exec layer
  consume). Replaces the ad-hoc arg checks in the exec dispatch with
  contract-driven validation. Pure, total, JVM-free: returns
  {:ok true :request {:v 1 :argv [..] :image .. :cpu .. :mem-mb ..}} with :v
  pinned to 1 and :argv normalized to a non-empty vector of strings (the one
  invariant the exec path enforces today), or
  {:ok false :error {:type .. :got ..}} on the first failure: :non-map-args,
  :missing-argv, :non-vector-argv, :empty-argv, :non-string-argv (an argv
  element that is not a string), :bad-image (present but not a non-blank
  string). :image is optional here (the boot layer defaults a missing/blank
  one via request->boot-opts); the remaining optional contract fields (:cpu
  :mem-mb :env :mounts :repo :timeout-ms :egress :stdin) pass through
  unchanged for the boot layer to validate; :request-id is the impure caller's
  envelope, not shaped here."
  [args]
  (let [argv (:argv args)]
    (cond
      (not (map? args))
      {:ok false :error {:type :non-map-args}}

      (not (contains? args :argv))
      {:ok false :error {:type :missing-argv}}

      (not (vector? argv))
      {:ok false :error {:type :non-vector-argv :got argv}}

      (empty? argv)
      {:ok false :error {:type :empty-argv}}

      (not (every? string? argv))
      {:ok false :error {:type :non-string-argv :got argv}}

      (and (contains? args :image)
           (not (and (string? (:image args))
                     (not (str/blank? (:image args))))))
      {:ok false :error {:type :bad-image :got (:image args)}}

      :else
      {:ok true
       :request (merge {:v 1 :argv argv}
                       (select-keys args [:image :cpu :mem-mb :env :mounts
                                          :repo :timeout-ms :egress :stdin]))})))

;; -- UC1: validate-cell-input (the general compile-time input validation) -----
;; cell-input->sandbox-request validates ONE contract (the sandbox-request).
;; validate-cell-input is the GENERAL half of UC1: it checks a tool cell's raw
;; :args against its :parameters JSON schema (the {type object, properties
;; {field {type t}}, required [..]} shape every tool-specs entry already
;; carries), so the exec dispatch rejects a malformed call with a structured
;; error instead of a nil-deref on (:title args)/(:id args).

(defn- type-matches?
  "Whether a value matches a declared JSON-schema type name (string, boolean,
  integer, number, array, object, null). number accepts any number, integer
  only integers; an unknown type matches nothing. Pure, total, JVM-free."
  [t v]
  (case (keyword t)
    :string  (string? v)
    :boolean (boolean? v)
    :integer (integer? v)
    :number  (number? v)
    :array   (vector? v)
    :object  (map? v)
    :null    (nil? v)
    false))

(defn- check-value
  "Validate one value against a schema spec ({:type t, :items {:type t2}}).
  Returns nil when it matches, else {:type kw :got v :expected t :index i}.
  An array whose :items type rejects an element -> :bad-item with the index."
  [spec v]
  (let [t (:type spec)]
    (cond
      (not (type-matches? t v))
      {:type :type-mismatch :got v :expected t}

      (and (= :array (keyword t)) (vector? v) (some? (:items spec)))
      (let [it (get-in spec [:items :type])
            bad (first (keep-indexed (fn [i e]
                                       (when (not (type-matches? it e))
                                         {:index i :got e :expected it}))
                                     v))]
        (when bad {:type :bad-item :got (:got bad) :expected (:expected bad) :index (:index bad)}))

      :else nil)))

(defn validate-cell-input
  "UC1 -- validate a tool cell's raw :args against its :parameters JSON schema
  (the {type object, properties {field {type t}}, required [..]} shape
  tool-specs already carry). Returns {:ok true} or
  {:ok false :error {:type .. :field .. :got .. :expected .. :index ..}} on the
  FIRST failure: :non-map-args (an object schema with non-map args),
  :missing-required (:field), :type-mismatch (:field :got :expected), :bad-item
  (:field :index :got :expected -- an array element failing its :items type).
  Pure, total, JVM-free: a nil/malformed parameters (or a non-object schema)
  accepts anything ({:ok true}); only the first failure is reported, required
  checked before properties, properties iterated in sorted-key order."
  [parameters args]
  (if-not (and (map? parameters) (= :object (keyword (:type parameters))))
    {:ok true}
    (if-not (map? args)
      {:ok false :error {:type :non-map-args :got args}}
      (let [props (or (:properties parameters) {})
            reqs (or (:required parameters) [])
            fname (fn [f] (if (keyword? f) (name f) (str f)))
            present? (fn [f] (or (contains? args f)
                                 (contains? args (if (keyword? f) (name f) (keyword (str f))))))
            value (fn [f] (if (contains? args f) (get args f)
                              (get args (if (keyword? f) (name f) (keyword (str f))))))
            missing (first (for [f reqs :when (not (present? f))] f))]
        (cond
          missing
          {:ok false :error {:type :missing-required :field (fname missing)}}

          :else
          (or (some (fn [[f spec]]
                      (when (present? f)
                        (when-let [e (check-value spec (value f))]
                          {:ok false :error (assoc e :field (fname f))})))
                    (sort-by (comp str key) props))
              {:ok true}))))))

;; -- UC5: sandbox exec as a cell (request -> boot-opts shaping) --------------
;; The warm-VM pool (faraday.ensemble) is the :sandbox resource; its
;; request->boot-opts maps a shaped sandbox request ({:image :cpu :mem-mb
;; :mounts}) to the boot opts a pool acquires against. UC5 extracts that
;; mapping's PURE core here (cell-input->boot-opts), so writ can check it:
;; :cpu -> :cpus, :mem-mb -> :memory-mib, :image passes through (a blank/nil or
;; non-string image is dropped, the caller's pool default applies), :mounts
;; validate into [{:host :guest :tag :readonly?}]. The impure half (the
;; pool-opts merge, the default-image fallback, the System/env project-dir)
;; stays in faraday.ensemble.

(defn mount->boot
  "UC5 -- one sandbox-cell mount -> its boot shape {:host :guest :tag
  :readonly?} (the pure core of faraday.ensemble/req-mount->boot). Total: a
  non-map mount, or one without a non-empty :tag, is nil (the caller refuses it
  as a :bad-mount) -- never a throw. :host is the mount's :host-path, :guest
  defaults to /mnt/<tag>, :readonly? is the mount's :readonly (false when
  absent)."
  [mount]
  (when (and (map? mount) (seq (str (:tag mount))))
    {:host (:host-path mount)
     :guest (or (:guest mount) (str "/mnt/" (:tag mount)))
     :tag (:tag mount)
     :readonly? (boolean (:readonly mount))}))

(defn cell-input->boot-opts
  "UC5 -- map a sandbox cell's shaped request (cell-input->sandbox-request's
  :request) to the boot opts a pool acquires against (the pure core of
  faraday.ensemble/request->boot-opts). :cpu -> :cpus, :mem-mb -> :memory-mib,
  :image passes through (a blank/nil or non-string image is dropped, so the
  pool default applies), :mounts validate into [{:host :guest :tag
  :readonly?}]. Returns {:ok true :boot-opts {..}} or {:ok false :error {..}}
  on the first failure: :non-map-request, :non-vector-mounts, :bad-mount (with
  :index + :got for the mount missing a non-empty :tag). Pure, total, JVM-free:
  no System/env, no default-image fallback -- the caller merges pool-opts over
  the result."
  [request]
  (if-not (map? request)
    {:ok false :error {:type :non-map-request}}
    (let [mounts (:mounts request)]
      (if (and (some? mounts) (not (vector? mounts)))
        {:ok false :error {:type :non-vector-mounts :got mounts}}
        (let [booted (mapv mount->boot (or mounts []))
              bad (first (keep-indexed (fn [i m] (when (nil? m) i)) booted))]
          (if (some? bad)
            {:ok false :error {:type :bad-mount :index bad :got (nth mounts bad)}}
            (let [boot-opts (cond-> {}
                              (and (string? (:image request))
                                   (not (str/blank? (:image request))))
                              (assoc :image (:image request))

                              (some? (:cpu request))
                              (assoc :cpus (:cpu request))

                              (some? (:mem-mb request))
                              (assoc :memory-mib (:mem-mb request))

                              (seq booted)
                              (assoc :mounts booted))]
              {:ok true :boot-opts boot-opts})))))))

