;; faraday.policy — the execution-policy seam (ext/eBPF model, P1) + the
;; loop-free policy DSL + static checker (P2).
;;
;; Decisions live here as data + named fns over NARROW, TYPED hook state;
;; mechanisms (token counting, folding, rendering, output storage) stay in the
;; harness. The DEFAULT policy reproduces today's hardcoded behavior bit-for-bit.
;;
;; P2 adds the authoring surface: an agent writes a policy as a loop-free EDN
;; form over a fixed op vocabulary. check-form rejects anything outside the
;; subset (the eBPF "restricted bytecode, no unbounded loops" half), eval-form
;; interprets the checked form against typed state, and compile-hook turns a
;; checked form into a fn the harness hooks call. This is the narrow interface
;; P3's verifier proves properties over (by bounded enumeration over the typed
;; state) and P5's agent-authored policies write through.
(ns faraday.policy
  "Typed execution-policy hooks + a loop-free policy DSL with a static checker."
  (:require [clojure.string :as str]))

;; -- defaults (today's hardcoded behavior) -----------------------------------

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

;; -- the loop-free policy DSL (P2) -------------------------------------------
;; A policy decision is EDN over a fixed, loop-free op vocabulary. Keywords not
;; in `ops` are typed-state reads; there is no loop, no def, no I/O, no mutation
;; — so the token-accounting bug the ext paper describes cannot be expressed,
;; and P3 can prove rules over the bounded state by enumeration.

(def ops
  "The allowed op vocabulary: op keyword -> minimum arity. A keyword in a
  policy form that is NOT an op is a read of the typed hook state."
  {:if 3
   :and 0 :or 0 :not 1
   :< 2 :<= 2 :> 2 :>= 2 := 2 :not= 2
   :+ 2 :- 2 :* 2 :/ 2 :min 2 :max 2 :abs 1
   :nil? 1 :number? 1 :pos? 1 :neg? 1 :zero? 1
   :get 1})

(defn check-form
  "Static-check one policy form. allowed-keys is the set of state keys this hook
  may read. Returns nil on success, or a rejection string (what P3 feeds back
  to the authoring model as its repair signal)."
  [form allowed-keys]
  (cond
    (or (number? form) (string? form) (boolean? form) (nil? form)) nil

    (keyword? form) nil   ; a bare keyword is a literal (return value / enum)

    (and (vector? form) (seq form) (keyword? (first form)))
    (if-let [min-arity (ops (first form))]
      (if (>= (count (rest form)) min-arity)
        (if (= :get (first form))
          (let [[k] (rest form)]
            (if (and (keyword? k) (contains? allowed-keys k))
              nil
              (str "unknown state key " (pr-str k))))
          (some #(check-form % allowed-keys) (rest form)))
        (str "op " (pr-str (first form)) " needs >= " min-arity " args, got " (count (rest form))))
      (str "unknown op " (pr-str (first form))))

    :else
    (str "disallowed form " (pr-str form))))

(defn eval-form
  "Interpret a CHECKED policy form against env (a map of typed-state keys to
  values). Assumes check-form passed; an unknown op throws (a bug, not a policy
  error). Public (was defn-) as the D7 seam: mycelium's :data dispatch
  predicates run through this ONE interpreter, not a second one."
  [form env]
  (cond
    (vector? form)
    (let [[op & args] form]
      (case op
        :if    (if (eval-form (nth args 0) env) (eval-form (nth args 1) env) (eval-form (nth args 2) env))
        :and   (every? #(eval-form % env) args)
        :or    (boolean (some #(eval-form % env) args))
        :not   (not (eval-form (nth args 0) env))
        :<     (< (eval-form (nth args 0) env) (eval-form (nth args 1) env))
        :<=    (<= (eval-form (nth args 0) env) (eval-form (nth args 1) env))
        :>     (> (eval-form (nth args 0) env) (eval-form (nth args 1) env))
        :>=    (>= (eval-form (nth args 0) env) (eval-form (nth args 1) env))
        :=     (= (eval-form (nth args 0) env) (eval-form (nth args 1) env))
        :not=  (not= (eval-form (nth args 0) env) (eval-form (nth args 1) env))
        :+     (reduce + (map #(eval-form % env) args))
        :-     (reduce - (map #(eval-form % env) args))
        :*     (reduce * (map #(eval-form % env) args))
        :/     (reduce / (map #(eval-form % env) args))
        :min   (min (eval-form (nth args 0) env) (eval-form (nth args 1) env))
        :max   (max (eval-form (nth args 0) env) (eval-form (nth args 1) env))
        :abs   (abs (eval-form (nth args 0) env))
        :nil?   (nil? (eval-form (nth args 0) env))
        :number? (number? (eval-form (nth args 0) env))
        :pos?   (pos? (eval-form (nth args 0) env))
        :neg?   (neg? (eval-form (nth args 0) env))
        :zero?  (zero? (eval-form (nth args 0) env))
        :get    (get env (nth args 0))
        (throw (ex-info "unknown op" {:op op}))))

    :else form))

(def hook-specs
  "The typed interface of each hook: state keys the policy may read, and the
  positional parameter keys the harness passes alongside the state. This is the
  schema P3's verifier and Cedar (P3) bind to."
  {:compaction/should-compact {:state [:tokens :window :n] :params [:trigger]}
   :compaction/compact-action {:state [:role :text-len] :params [:threshold]}
   :output/should-truncate    {:state [:line-count :char-count] :params [:max-lines :max-chars]}})

(defn compile-hook
  "Static-check an EDN hook form and return (fn [state & params] -> value).
  Throws ex-info with the rejection string on a static-check failure."
  [hook form]
  (let [{:keys [state params]} (get hook-specs hook)
        allowed (set (concat state params))
        _ (when-not state
            (throw (ex-info "unknown hook" {:hook hook})))
        _ (when-let [err (check-form form allowed)]
            (throw (ex-info "policy hook rejected" {:hook hook :form form :error err})))]
    (fn [st & p]
      (eval-form form (merge st (zipmap params p))))))

(defn check-policy
  "Static-check a whole EDN policy (hook keyword -> form). Returns nil when
  every hook passes, else {:hook k :error msg :form form} for the first reject."
  [edn-policy]
  (some (fn [[hook form]]
          (when (and (some? form) (contains? hook-specs hook))
            (when-let [err (check-form form (set (concat (get-in hook-specs [hook :state])
                                                         (get-in hook-specs [hook :params]))))]
              {:hook hook :form form :error err})))
        edn-policy))

(defn realize-policy
  "Static-check + compile an EDN policy into a fn-valued policy map (the same
  shape resolve-policy produces), so wrap-compress / truncate-tool-out consume
  agent-authored EDN policies identically to the default. Throws on any reject."
  [edn-policy]
  (reduce-kv (fn [acc hook form]
               (if (and (some? form) (contains? hook-specs hook))
                 (assoc acc hook (compile-hook hook form))
                 acc))
             {}
             edn-policy))

;; -- the verifier (P3): bounded enumeration over the typed state -------------
;; A policy is loop-free EDN over bounded typed state, so instead of an SMT
;; solver we PROVE each rule by enumerating the hook's domain (a small set of
;; representative values, including the boundaries that flip a decision) and
;; checking the rule's predicate at every point. A violation is a concrete
;; counterexample the authoring model repairs against. jolt-cedar enters later
;; for operator-authored project rules; the default invariants are plain
;; predicates over the same typed state.

(def hook-domains
  "The bounded verification domain per hook: state+param key -> a set of
  representative values. The loop-free DSL means these boundary values are
  where a rule can break, so a small domain is honest (and cheap)."
  {:compaction/should-compact {:tokens  #{0 40 55 74 75 76 95 100 200}
                               :window  #{nil 100 200}
                               :n       #{0 1 2 3 10}
                               :trigger #{0.5 0.75 0.95}}
   :compaction/compact-action {:role      #{:tool-result :assistant :user}
                               :text-len  #{0 499 500 501 1000}
                               :threshold #{500}}
   :output/should-truncate    {:line-count #{0 79 80 81}
                               :char-count #{0 9999 10000 10001}
                               :max-lines  #{80}
                               :max-chars  #{10000}}})

(def default-rules
  "The invariants every policy must satisfy regardless of what it chooses —
  the paper's 'baseline rules'. Each is {:id sym :hook k :predicate (fn [env
  decision] -> bool)}; a false predicate on a reachable env is a violation."
  [{:id :compact-before-overflow
    :hook :compaction/should-compact
    :predicate (fn [env decision]
                 ;; once the transcript is at 95% of the window (with a middle
                 ;; to fold), the policy MUST compact — no overflow.
                 (or (not (and (pos? (or (:window env) 0))
                               (>= (:tokens env) (* 0.95 (:window env)))
                               (> (:n env) 2)))
                     (true? decision)))}
   {:id :no-premature-compact
    :hook :compaction/should-compact
    :predicate (fn [env decision]
                 ;; below 20% of the window there is nothing worth folding;
                 ;; the policy MUST NOT compact (a guard against thrashing on
                 ;; near-empty context).
                 (or (not (and (pos? (or (:window env) 0))
                               (< (:tokens env) (* 0.2 (:window env)))
                               (> (:n env) 2)))
                     (not decision)))}
   {:id :never-prune-non-tool
    :hook :compaction/compact-action
    :predicate (fn [env decision]
                 ;; only tool results may fold to a summary; non-tool entries
                 ;; (assistant/user prose) must be kept verbatim.
                 (or (= :tool-result (:role env)) (= :keep decision)))}])

(defn- enumerate-envs
  "The cartesian product of a domain map (key -> set of values), as a lazy seq
  of env maps."
  [domain]
  (reduce (fn [envs [k values]]
            (for [e envs v values] (assoc e k v)))
          [{}]
          domain))

(defn verify-hook
  "Static-check + verify an EDN hook form against a seq of rules by enumerating
  the hook's domain. Returns nil when every rule holds at every point, else the
  first violation {:rule id :hook hook :env {...} :decision d} — the concrete
  counterexample the authoring model repairs against. Throws ex-info on a
  static-check rejection (a malformed policy is rejected before any rule runs)."
  [hook form rules]
  (let [{:keys [state params]} (get hook-specs hook)
        _ (when-not state (throw (ex-info "unknown hook" {:hook hook})))
        _ (when-let [err (check-form form (set (concat state params)))]
            (throw (ex-info "policy hook rejected" {:hook hook :form form :error err})))]
    (some (fn [{:keys [id predicate]}]
            (some (fn [env]
                    (let [decision (try (eval-form form env)
                                        (catch Throwable e
                                          (throw (ex-info "policy hook throws at a reachable input"
                                                          {:hook hook :rule id :env env
                                                           :cause (ex-message e)}))))]
                      (when-not (predicate env decision)
                        {:rule id :hook hook :env env :decision decision})))
                  (enumerate-envs (hook-domains hook))))
          rules)))

(defn verify-policy
  "Verify every hook in an EDN policy against the default rules (plus any
  extra project rules). Returns nil on success, else the first violation
  {:rule .. :hook .. :env .. :decision ..}. Throws on a static-check reject."
  [edn-policy & [extra-rules]]
  (let [rules (concat default-rules extra-rules)]
    (some (fn [[hook form]]
            (when (and (some? form) (contains? hook-specs hook))
              (verify-hook hook form (filter #(= hook (:hook %)) rules))))
          edn-policy)))

;; -- safe fallback (P4): load a policy or revert to the default --------------
;; sched_ext's watchdog. The agent proposes an EDN policy; load-policy is the
;; ONLY install path, and it either returns a realized policy that passed both
;; the static checker and the verifier, or the DEFAULT policy with the concrete
;; rejection attached (so the reflection loop records it as an improvement note
;; and the run keeps going on the known-good default).

(defn load-policy
  "Static-check, verify, and realize an EDN policy. Returns
    {:ok true  :policy <fn-valued policy>}
  on success, or
    {:ok false :policy <default-policy> :error <rejection>}
  where :error is a static-check reject ({:hook :form :error}) or a rule
  violation ({:rule :hook :env :decision}). Never throws: a policy that throws
  at load/verify is a runtime failure -> the default policy, with the message
  as :error."
  [edn-policy & [extra-rules]]
  (try
    (if-let [err (check-policy edn-policy)]
      {:ok false :policy (default-policy) :error err}
      (if-let [violation (verify-policy edn-policy extra-rules)]
        {:ok false :policy (default-policy) :error violation}
        {:ok true :policy (realize-policy edn-policy)}))
    (catch Throwable e
      {:ok false :policy (default-policy)
       :error {:message (or (ex-message e) (str e))}})))

(defn violation->note
  "Format a policy rejection (the :error load-policy returns) as a one-line
  improvement note: the lesson the reflection loop stores so the authoring
  model repairs instead of re-issuing the same failing policy."
  [{:keys [rule hook env decision error message]}]
  (cond
    rule    (str "policy " (name hook) " violated " (name rule)
                 " at " (pr-str env) " -> " (pr-str decision))
    error   (str "policy " (name hook) " rejected: " error)
    message (str "policy load failed: " message)
    :else   "policy rejected for an unknown reason"))

;; -- the three timescales (P5): author, repair, revise -----------------------
;; The mechanism is already here (load-policy verifies before installing). P5
;; wires the LOOP: the authoring model proposes an EDN policy, the verifier's
;; counterexample is the repair signal, and a bounded number of rounds either
;; lands a passing policy or gives up (falling back to the default via the
;; load-policy seam).

(defn policy-prompt
  "The authoring surface, rendered for the model: the hook vocabulary and the
  DSL. The model writes an EDN policy against this; check-policy/verify-policy
  are the only things that accept it."
  []
  (str
   "Write an execution policy as EDN, one form per hook (omit a hook to keep "
   "the default). Available hooks and their read-only typed state (params are "
   "passed alongside):\n"
   (str/join "\n" (for [[hook {:keys [state params]}] hook-specs]
                     (str "  " (name hook) " : reads " (pr-str (vec state))
                          " + params " (pr-str (vec params)))))
   "\nState reads are [:get :key]; a bare keyword is a literal (a return value "
   "or enum like :keep/:prune). Ops: "
   (str/join " " (sort (map name (keys ops))))
   ". No loops, no I/O, no mutation — a rejected form gets a counterexample "
   "back to repair against."))

(defn author-policy
  "Drive the authoring model through the check -> verify -> repair loop. propose
  is (fn [feedback] -> EDN policy), called with nil the first time and with a
  violation->note string on each repair round. Returns {:ok true :policy ..} on
  the first passing proposal, or {:ok false :attempts n :error last-note} after
  max-attempts rounds. This is the before-run timescale; load-policy (P4) is the
  same seam a mid-run revision must pass through."
  [propose & {:keys [max-attempts extra-rules] :or {max-attempts 4}}]
  (loop [attempt 1 feedback nil]
    (if (> attempt max-attempts)
      {:ok false :attempts (dec attempt) :error feedback}
      (let [proposal (propose feedback)
            r (load-policy proposal extra-rules)]
        (if (:ok r)
          r
          (recur (inc attempt) (violation->note (:error r))))))))
