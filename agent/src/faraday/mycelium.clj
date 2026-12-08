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

(defn eval-predicate
  "Evaluate one edge predicate against data, returning its truthiness. Total:
  an un-evaluable predicate — unknown :mime, a missing/non-fn :f, a :jimg
  (reserved), a :data form check-form rejects against (keys data), or a
  type-mismatched form eval-form raises on — is a no-match (false). Manifest
  load validation (check-policy) is the hard-error path."
  [{:keys [mime form f]} data]
  (case mime
    :data (if (nil? (policy/check-form form (set (keys data))))
            (try (policy/eval-form form data)
                 (catch Throwable _ false))
            false)
    :fasl (if (fn? f) (f data) false)
    :jimg false
    false))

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
