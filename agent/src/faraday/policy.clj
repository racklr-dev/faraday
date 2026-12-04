;; faraday.policy — the execution-policy seam (ext/eBPF model, P1).
;;
;; Decisions live here as data + named fns over NARROW, TYPED hook state;
;; mechanisms (token counting, folding, rendering, output storage) stay in the
;; harness. This is the protection boundary the ext paper argues for: the agent
;; (or operator, or verifier in P3) supplies a policy, and the harness invokes
;; its decisions, but the harness still owns the invariant-enforcing machinery.
;;
;; The DEFAULT policy reproduces today's hardcoded behavior bit-for-bit, so
;; swapping the hardcoded ifs for policy calls changes nothing until an override
;; is supplied. resolve-policy merges an override over the default; a nil value
;; removes a key (back to the mechanism's own fallback).
(ns faraday.policy
  "Typed execution-policy hooks over the harness's compaction/effort/output seams.")

(defn- default-should-compact
  "Today's wrap-compress trigger: fold once the transcript passes :trigger of
  the resolved window, and only when there is a middle to fold (n > 2)."
  [{:keys [tokens window n]} trigger]
  (and (number? window)
       (pos? window)
       (> n 2)
       (> tokens (* trigger window))))

(defn- default-compact-action
  "Today's prune-entry condition: only tool results longer than the prune floor
  fold to a one-line summary; every other entry is kept verbatim."
  [{:keys [role text-len]} threshold]
  (if (and (= :tool-result role) (> text-len threshold))
    :prune
    :keep))

(defn- default-should-truncate
  "Today's truncate-tool-out condition: shape a tool output once it exceeds the
  line or char floor, so a whole-file dump cannot flood the context."
  [{:keys [line-count char-count]} max-lines max-chars]
  (or (> line-count max-lines) (> char-count max-chars)))

(defn default-policy
  "The policy faraday runs when no override is supplied — exactly today's
  hardcoded behavior, expressed as the typed hook fns + constants."
  []
  {:compaction/trigger 0.75
   :compaction/prune-bytes 500
   :compaction/should-compact default-should-compact
   :compaction/compact-action default-compact-action
   :output/max-lines 80
   :output/max-chars 10000
   :output/should-truncate default-should-truncate})

(defn resolve-policy
  "The effective policy: override merged over the default. A missing key keeps
  the default; a nil value removes it (the mechanism then applies its own
  fallback). This is the single seam P3's verifier and P5's agent-authored
  policies write through."
  ([] (default-policy))
  ([override]
   (into {} (remove (comp nil? val))
         (merge (default-policy) (or override {})))))
