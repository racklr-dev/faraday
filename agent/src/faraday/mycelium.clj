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
  (:require [faraday.policy :as policy]))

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
  (let [kw (fn [v]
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
          edges))
