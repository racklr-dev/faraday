;; faraday-contracts: the narrow waist for jolt control-plane wire shapes.
;; Each wire shape is declared ONCE with define-contract; the decoder, encoder
;; and JSON-Schema projection are derived from that declaration, never
;; restated. contracts/SPEC.md is the prose authority; these declarations are
;; its executable form. decode reads a JSON object (string keys) or an
;; in-process keyword map and materializes the validated keyword map; encode
;; is its inverse, producing the string-keyed wire object. A field that fails
;; yields a refusal map, not a throw; decode!/encode! throw on refusal.
(ns faraday.contracts
  "Declared data contracts for a jolt-based control plane.

  One declaration per wire shape. define-contract states the members, their
  types and invariants ONCE; the decoder, encoder and JSON-Schema projection
  are derived from it, never restated. contracts/SPEC.md is the prose
  authority; these declarations are its executable form."
  )

(def ^:private registry (atom {}))

(defn- text? [v] (and (string? v) (seq v)))

(def ^:private type-table
  {:any     {:json-type nil       :check (constantly true) :doc "a value"}
   :string  {:json-type "string"  :check string?            :doc "a string"}
   :text    {:json-type "string"  :check text?              :doc "a non-empty string"}
   :integer {:json-type "integer" :check integer?           :doc "an integer"}
   :number  {:json-type "number"  :check number?            :doc "a number"}
   :boolean {:json-type "boolean" :check boolean?           :doc "a boolean"}
   :object  {:json-type "object"  :check map?               :doc "an object"}
   :array   {:json-type "array"   :check vector?            :doc "an array"}})

(defn- assoc-if [m k opts]
  (if (contains? opts k) (assoc m k (get opts k)) m))

(defn field
  "Build one member of a contract declaration: a literal wire key and its
  type, plus the options :required, :default, :enum, :of, :nullable, :check
  and :doc."
  [key type opts]
  (when-not (contains? type-table type)
    (throw (ex-info (str "unknown contract field type: " type) {:key key :type type})))
  (-> {:key key :wire (name key) :type type
       :required (if (contains? opts :required) (:required opts) true)
       :doc (:doc opts)}
      (assoc-if :default opts)
      (assoc-if :enum opts)
      (assoc-if :of opts)
      (assoc-if :nullable opts)
      (assoc-if :check opts)))

(defn register!
  "Put a contract declaration on the registry under cname, replacing a
  declaration of the same name in place. opts: :version (the envelope v this
  contract pins; decode/encode reject any other) and :check (a predicate over
  the whole decoded record, for cross-field invariants)."
  [cname fields & {:keys [version check]}]
  (let [c (cond-> {:name cname :fields (vec fields)}
            version (assoc :version version)
            check (assoc :check check))]
    (swap! registry assoc cname c)
    c))

(defn contract
  "The contract declaration for name (a keyword or a descriptor map)."
  [name]
  (let [cname (if (map? name) (:name name) name)
        c (get @registry cname)]
    (when-not c
      (throw (ex-info (str "unknown contract: " cname) {:contract cname})))
    c))

(defn contracts
  "All registered contracts, keyed by name."
  []
  @registry)

(defn refusal
  "A refusal map naming the first member that did not satisfy the declaration."
  [c path expected received]
  {:faraday.contracts/refusal true
   :contract (:name c)
   :path (vec path)
   :expected expected
   :received received})

(defn refusal?
  "True when x is a refusal (a decode or encode that failed the contract)."
  [x]
  (and (map? x) (:faraday.contracts/refusal x)))

(defn- refuse! [r]
  (throw (ex-info (str "contract " (name (:contract r)) " refused at "
                       (pr-str (:path r)) ": expected " (:expected r)
                       ", received " (pr-str (:received r)))
                  {:faraday.contracts/refusal r})))

(declare decode encode schema)

(defn- read-field [obj f]
  (let [w (:wire f) k (:key f)]
    (cond (contains? obj w) [:present (get obj w)]
          (contains? obj k) [:present (get obj k)]
          :else [:absent])))

(defn- type-refusal? [c f v path]
  (let [chk (get-in type-table [(:type f) :check])]
    (when (and chk (not (chk v)))
      (refusal c path (str "a " (name (:type f))) v))))

(defn- enum-refusal? [c f v path]
  (let [enum (:enum f)]
    (when (and enum (not (contains? enum v)))
      (refusal c path (str "one of " (pr-str enum)) v))))

(defn- custom-refusal? [c f v path]
  (let [chk (:check f)]
    (when (and chk (not (chk v)))
      (refusal c path "field invariant failed" v))))

(defn- decode-element [c of v path]
  (if (contains? type-table of)
    (let [chk (get-in type-table [of :check])]
      (if (and chk (not (chk v)))
        (refusal c path (str "a " (name of)) v)
        v))
    (decode (contract of) v path)))

(defn- decode-nested [c f v path]
  (if (= :array (:type f))
    (loop [vs (seq v) i 0 acc []]
      (if vs
        (let [d (decode-element c (:of f) (first vs) (conj path i))]
          (if (refusal? d)
            d
            (recur (next vs) (inc i) (conj acc d))))
        (vec acc)))
    (decode-element c (:of f) v path)))

(defn- decode-value [c f v path]
  ;; v is non-nil. Returns [:ok decoded] or [:refusal r].
  (let [p (conj path (:wire f))]
    (or (when-let [r (type-refusal? c f v p)] [:refusal r])
        (when-let [r (enum-refusal? c f v p)] [:refusal r])
        (let [d (if (:of f) (decode-nested c f v p) v)]
          (if (refusal? d)
            [:refusal d]
            (if-let [r (custom-refusal? c f v p)]
              [:refusal r]
              [:ok d]))))))

(defn decode
  "Materialize obj (a decoded JSON object, string-keyed, or an in-process
  keyword map) as the record contract declares: every member typed, defaulted
  and checked before the boundary owner sees it. Returns the validated keyword
  map, or a refusal naming the first member that failed."
  ([contract-name obj] (decode contract-name obj []))
  ([contract-name obj path]
   (let [c (contract contract-name)]
     (if-not (map? obj)
       (refusal c path "an object" obj)
       (let [r (loop [fields (:fields c) acc {}]
                 (if-let [f (first fields)]
                   (let [[presence v] (read-field obj f)]
                     (if (= presence :present)
                       (if (nil? v)
                         (if (:nullable f)
                           (recur (rest fields) (assoc acc (:key f) nil))
                           (refusal c (conj path (:wire f)) (str "a " (name (:type f)) ", not null") v))
                         (let [r (decode-value c f v path)]
                           (if (= :refusal (first r))
                             (second r)
                             (recur (rest fields) (assoc acc (:key f) (second r))))))
                       (if (:required f)
                         (if (contains? f :default)
                           (recur (rest fields) (assoc acc (:key f) (:default f)))
                           (refusal c (conj path (:wire f)) "present (required)" ::missing))
                         (if (contains? f :default)
                           (recur (rest fields) (assoc acc (:key f) (:default f)))
                           (recur (rest fields) acc)))))
                   acc))]
         (if (refusal? r)
           r
           (cond
             (and (:version c) (contains? r :v) (not= (:version c) (:v r)))
             (refusal c ["v"] (str "version " (:version c)) (:v r))

             (and (:check c) (not ((:check c) r)))
             (refusal c path "contract invariant" r)

             :else r)))))))

(defn- encode-element [c of v path]
  (if (contains? type-table of)
    (let [chk (get-in type-table [of :check])]
      (if (and chk (not (chk v)))
        (refusal c path (str "a " (name of)) v)
        v))
    (encode (contract of) v path)))

(defn- encode-nested [c f v path]
  (if (= :array (:type f))
    (loop [vs (seq v) i 0 acc []]
      (if vs
        (let [d (encode-element c (:of f) (first vs) (conj path i))]
          (if (refusal? d)
            d
            (recur (next vs) (inc i) (conj acc d))))
        (vec acc)))
    (encode-element c (:of f) v path)))

(defn- encode-value [c f v path]
  ;; v is non-nil. Returns [:ok encoded] or [:refusal r].
  (let [p (conj path (:wire f))]
    (or (when-let [r (type-refusal? c f v p)] [:refusal r])
        (when-let [r (enum-refusal? c f v p)] [:refusal r])
        (let [d (if (:of f) (encode-nested c f v p) v)]
          (if (refusal? d)
            [:refusal d]
            (if-let [r (custom-refusal? c f v p)]
              [:refusal r]
              [:ok d]))))))

(defn encode
  "Encode record (the keyword-keyed map decode materialized) back to the
  string-keyed wire object it came from, so a producer in this image builds
  the payload the consumer decodes through the same declaration. Returns the
  wire object, or a refusal naming the first member that failed."
  ([contract-name record] (encode contract-name record []))
  ([contract-name record path]
   (let [c (contract contract-name)]
     (cond
       (not (map? record))
       (refusal c path "a record (map)" record)

       (and (:version c) (contains? record :v) (not= (:version c) (:v record)))
       (refusal c ["v"] (str "version " (:version c)) (:v record))

       (and (:check c) (not ((:check c) record)))
       (refusal c path "contract invariant" record)

       :else
       (loop [fields (:fields c) acc {}]
         (if-let [f (first fields)]
           (if (contains? record (:key f))
             (let [v (get record (:key f))]
               (if (nil? v)
                 (if (:nullable f)
                   (recur (rest fields) (assoc acc (:wire f) nil))
                   (refusal c (conj path (:wire f)) (str "a " (name (:type f)) ", not null") v))
                 (let [r (encode-value c f v path)]
                   (if (= :refusal (first r))
                     (second r)
                     (recur (rest fields) (assoc acc (:wire f) (second r)))))))
             (if (:required f)
               (if (contains? f :default)
                 (recur (rest fields) (assoc acc (:wire f) (:default f)))
                 (refusal c (conj path (:wire f)) "present (required)" ::missing))
               (if (contains? f :default)
                 (recur (rest fields) (assoc acc (:wire f) (:default f)))
                 (recur (rest fields) acc))))
           acc))))))

(defn decode!
  "Materialize obj as the record contract declares; throw on refusal."
  [contract-name obj]
  (let [r (decode contract-name obj)]
    (if (refusal? r) (refuse! r) r)))

(defn encode!
  "Encode record to the wire object contract declares; throw on refusal."
  [contract-name record]
  (let [r (encode contract-name record)]
    (if (refusal? r) (refuse! r) r)))

(defn valid?
  "True when obj satisfies the contract declaration."
  [contract-name obj]
  (not (refusal? (decode contract-name obj))))

(defn- field-schema [f]
  (let [t (:type f)
        base (if-let [jt (get-in type-table [t :json-type])] {:type jt} {})
        base (if (and (= :array t) (:of f))
               (assoc base :items
                      (if (contains? type-table (:of f))
                        (or (get-in type-table [(:of f) :json-type]) {})
                        (schema (:of f))))
               base)
        base (if (and (= :object t) (:of f) (not (contains? type-table (:of f))))
               (assoc base :$ref (str "#/definitions/" (name (:of f))))
               base)
        base (if (:enum f) (assoc base :enum (vec (:enum f))) base)
        base (if (:doc f) (assoc base :description (:doc f)) base)]
    base))

(defn schema
  "Contract as the JSON-Schema object a catalog advertises: one property per
  declared member with its type, enum and line of documentation, and the
  required list."
  [contract-name]
  (let [c (contract contract-name)
        props (reduce (fn [m f] (assoc m (:wire f) (field-schema f))) {} (:fields c))
        req (mapv :wire (filter :required (:fields c)))]
    {:type "object" :properties props :required req}))

(defmacro define-contract
  "Declare the boundary payload cname-sym: its members with their literal wire
  keys and their types, and -- derived from that, never restated -- the record
  it materializes as, the decoder that materializes it, the encoder that is the
  decoder inverse, and the JSON-Schema projection a catalog advertises.

  Leading clauses may pin contract-level options before the first member:
  :version N (the envelope v this contract emits; decode/encode reject any
  other) and :check pred (a predicate over the whole decoded record, for
  cross-field invariants)."
  [cname-sym & clauses]
  (let [cname (keyword (clojure.core/name cname-sym))
        [opts field-clauses]
        (loop [cs clauses opts []]
          (cond
            (empty? cs) [opts nil]
            (= :version (first cs)) (recur (drop 2 cs) (conj opts [:version (second cs)]))
            (= :check (first cs)) (recur (drop 2 cs) (conj opts [:check (second cs)]))
            :else [opts cs]))
        fields (map (fn [[k t & kvs]] `(field ~k ~t (hash-map ~@kvs))) field-clauses)
        opt-args (mapcat identity opts)]
    `(do (def ~cname-sym (register! ~cname [~@fields] ~@opt-args)) ~cname)))

;; -- shared nested shapes ----------------------------------------------------

(define-contract display-segment
  (:type :string :required true :enum #{"text" "file" "json"}
   :doc "first type the client supports")
  (:content :any :required true
   :check (fn [v] (or (string? v) (map? v)))
   :doc "string or object")
  (:path :string :required false :doc "file path when type is file")
  (:mime :string :required false :doc "MIME type when type is file"))

(define-contract mount
  (:host-path :string :required true :doc "host directory to share")
  (:tag :string :required true :doc "virtiofs tag, unique within the request")
  (:readonly :boolean :required false :default false :doc "read-only mount"))

(define-contract tool-error
  (:message :string :required true :doc "human error message")
  (:code :string :required false :doc "stable machine error code"))

(define-contract cost
  (:cpu :integer :required true :doc "vCPUs charged")
  (:mem-mb :integer :required true :doc "memory charged in MiB"))

;; -- the six SPEC.md shapes --------------------------------------------------

(define-contract thread-message
  :version 1
  :check (fn [r] (not= (:thread-id r) (:parent-id r)))
  (:v :integer :required true :doc "always 1")
  (:thread-id :string :required true :doc "root thread this message belongs to")
  (:parent-id :string :required true :nullable true
   :doc "parent thread, null at the root")
  (:msg-id :string :required true :doc "global idempotency key")
  (:seq :integer :required false
   :doc "per-thread monotonic sequence, assigned by the ledger")
  (:kind :string :required true
   :enum #{"spawn" "inherit" "report" "yield" "user-input" "system"}
   :doc "message kind")
  (:ts :string :required true :doc "RFC 3339 UTC timestamp")
  (:payload :object :required true :doc "kind-specific payload"))

(define-contract repo-state
  (:mode :string :required true :enum #{"git" "jj" "direct"}
   :doc "how the worktree is materialized")
  (:url :string :required false :doc "remote URL for :git/:jj")
  (:ref :string :required false :doc "branch or commit to check out")
  (:host-path :string :required false :doc "existing host worktree for :direct"))

(define-contract sandbox-request
  :version 1
  :check (fn [r] (let [tags (map :tag (:mounts r))]
                 (= (count tags) (count (set tags)))))
  (:v :integer :required true :doc "always 1")
  (:request-id :string :required true :doc "idempotency key for this boot")
  (:image :string :required true :doc "OCI ref or local path")
  (:argv :array :required true :of :string
   :check (fn [v] (seq v))
   :doc "argv[0] is the program; no shell wrapping")
  (:env :object :required false :doc "environment passed to the guest")
  (:mounts :array :required false :of :mount :doc "virtiofs mounts")
  (:repo :object :required false :of :repo-state
   :doc "persistent worktree keyed to the owning thread")
  (:cpu :integer :required false :default 1 :doc "vCPU count")
  (:mem-mb :integer :required false :doc "memory limit in MiB")
  (:timeout-ms :integer :required false :doc "hard kill after this long")
  (:egress :object :required false
   :check (fn [v] (or (contains? v "ref") (contains? v :ref)
                      (contains? v "egress-id") (contains? v :egress-id)))
   :doc "egress ref or inline Egress Contract")
  (:stdin :string :required false :nullable true
   :doc "full stdin; null or absent means closed"))

(define-contract egress-contract
  :version 1
  (:v :integer :required true :doc "always 1")
  (:egress-id :string :required true :doc "identity of this policy")
  (:dns :array :required true :of :string :doc "upstream DNS servers the guest may query")
  (:allow-cidrs :array :required true :of :string :doc "outbound CIDRs permitted")
  (:deny-cidrs :array :required false :of :string :doc "outbound CIDRs dropped")
  (:host-gateway :boolean :required true :doc "allow the TAP host gateway")
  (:default :string :required true :enum #{"deny"}
   :doc "deny (only deny in v1)"))

(define-contract tool-invocation
  :version 1
  (:v :integer :required true :doc "always 1")
  (:call-id :string :required true :doc "idempotency key for this invocation")
  (:thread-id :string :required true :doc "owning thread")
  (:name :string :required true
   :check (fn [v] (not (re-find #"\s" v)))
   :doc "tool name, no whitespace")
  (:args :object :required true :doc "tool arguments (tool-defined schema)")
  (:display-as :string :required false :doc "human summary shown by UIs"))

(define-contract tool-result
  :version 1
  (:v :integer :required true :doc "always 1")
  (:call-id :string :required true :doc "idempotency key for this invocation")
  (:status :string :required true :enum #{"ok" "error" "cancelled"}
   :doc "terminal status")
  (:segments :array :required true :of :display-segment
   :doc "may be empty")
  (:exit-code :integer :required false :nullable true
   :doc "process exit code when applicable")
  (:error :object :required false :nullable true :of :tool-error
   :doc "present on error"))

(define-contract budget-permit
  :version 1
  (:v :integer :required true :doc "always 1")
  (:permit-id :string :required true :doc "idempotency key")
  (:owner :string :required true :doc "thread holding the permit")
  (:cost :object :required true :of :cost :doc "cpu and mem-mb charged")
  (:priority :integer :required false :doc "higher wins under contention")
  (:timeout-ms :integer :required false :doc "0 blocks forever")
  (:status :string :required true :enum #{"granted" "queued" "denied" "released"}
   :doc "permit status"))

(define-contract policy-set
  :version 1
  (:v :integer :required true :doc "always 1")
  (:policies :array :required true :of :string :doc "Cedar policy source texts")
  (:schema :string :required false :doc "Cedar schema JSON")
  (:entities :array :required false :of :object :doc "Cedar entity JSON array")
  (:context :object :required false :doc "Cedar request context"))

;; -- agent-loop v2 shapes (Edit 0: the narrow waist) -------------------------

(define-contract stream-event
  :version 1
  :check (fn [{:keys [kind text tool-call error]}]
           (case kind
             "tool-call" (and (some? tool-call) (nil? text) (nil? error))
             "error" (and (some? error) (nil? text) (nil? tool-call))
             (and (some? text) (nil? tool-call) (nil? error))))
  (:v :integer :required true :doc "always 1")
  (:kind :string :required true
   :enum #{"text-chunk" "thinking-chunk" "answer-chunk" "completion" "tool-call" "error"}
   :doc "event variant")
  (:text :string :required false
   :doc "text for text-chunk/thinking-chunk/answer-chunk/completion")
  (:tool-call :object :required false :nullable true
   :doc "tool call for kind tool-call; call-id/thread-id assigned at dispatch")
  (:error :object :required false :nullable true :of :tool-error
   :doc "error for kind error"))

(define-contract transcript-entry
  (:role :string :required true
   :enum #{"user" "assistant" "tool-call" "tool-result" "subagent-results"}
   :doc "entry role")
  (:content :string :required false :doc "prose for user/assistant")
  (:thinking :string :required false
   :doc "the reasoning an assistant turn was drawn from: kept, never replayed")
  (:name :string :required false :doc "tool name for tool-call/tool-result")
  (:args :object :required false :doc "tool args for tool-call")
  (:status :string :required false :enum #{"ok" "error" "cancelled"}
   :doc "tool-result terminal status")
  (:text :string :required false :doc "tool-result output text")
  (:error :object :required false :nullable true :of :tool-error
   :doc "tool-result error")
  (:exit :integer :required false :nullable true :doc "tool-result exit code")
  (:fatal? :boolean :required false :doc "tool-result fatal flag")
  (:interrupted? :boolean :required false :doc "tool-result interrupted flag")
  (:children :array :required false :of :object
   :doc "subagent-results child outcomes"))

(define-contract budget-calc
  (:window :string :required true :enum #{"learned" "fixed"}
   :doc "window source: learned belief or fixed prior")
  (:trigger :number :required false :default 0.75
   :doc "compress trigger as a share of the window")
  (:prune-bytes :integer :required false :default 500
   :doc "tool-result prune floor in chars")
  (:summary-budget :string :required false
   :doc "summary budget formula as EDN, e.g. (clamp (* 0.3 tokens) 200 2000)"))

(define-contract loop-manifest-v2
  :version 2
  (:v :integer :required true :doc "always 2")
  (:loop-id :string :required true :doc "stable loop identity")
  (:name :string :required true :doc "human-readable loop name")
  (:agent :object :required true :doc "agent spec (script|model)")
  (:task :string :required false :doc "initial user task")
  (:thread-id :string :required false :doc "owning thread id")
  (:max-turns :integer :required false :default 32
   :doc "cap on tool-calls per run")
  (:timeout-ms :integer :required false :default 120000
   :doc "per-invocation terminal wait")
  (:cells :object :required false :doc "cell lattice: cell -> spec")
  (:budget :object :required false :of :budget-calc
   :doc "context budget calculus")
  (:gates :object :required false :doc "finalization gates: name -> gate spec")
  (:hooks :object :required false
   :doc "per-cell hook lattice: cell -> position -> hooks")
  (:goal :object :required false :doc "stop condition as data (predicate spec)")
  (:soak :object :required false :doc "soak gate: {:n runs}"))

;; -- the board projections ---------------------------------------------------
;;
;; What every surface renders. The narrow waist for a live turn is stream-event
;; and for the persistent record transcript-entry; these are the shapes of the
;; BOARD — the standing state a console, a TUI and a CLI all read. Declaring
;; them is what makes two surfaces isomorphic rather than merely similar: they
;; transform the same declared shapes, so a capability cannot exist in one
;; surface and not the other. Each contract mirrors a projection faraday already
;; has (faraday.core/stats, board/runtime's list-sandboxes and list-calls, and
;; the writ-proven faraday.mycelium/workflow-state->board), so nothing here
;; invents a field.

(define-contract plane-view
  (:budget :any :required true :doc "the plane's resource budget")
  (:used :any :required false :doc "spent against the budget")
  (:granted :integer :required false :doc "permits granted")
  (:waiting :integer :required false :doc "runs queued for admission"))

(define-contract sandbox-view
  (:id :string :required true :doc "the sandbox's id")
  (:image :string :required false :doc "the OCI image it runs")
  (:state :string :required true :enum #{"warm" "busy"}
   :doc "where it sits in the pool"))

(define-contract call-view
  (:call-id :string :required true :doc "the invocation's id")
  (:thread-id :string :required false :doc "the thread that invoked it")
  (:name :string :required false :doc "the tool's name")
  (:display-as :string :required false :doc "how a surface names it")
  (:status :string :required true :doc "running, ok, error or cancelled")
  (:exit-code :integer :required false :nullable true :doc "the tool's exit code")
  (:error :object :required false :nullable true :of :tool-error
   :doc "failure, when it failed")
  (:segments :array :required false :of :display-segment :doc "what the tool drew"))

(define-contract workflow-view
  (:workflow-id :string :required true :doc "the yield thread's id")
  (:name :string :required true :doc "the manifest's name")
  (:status :any :required false :nullable true :doc "the loop state's status")
  (:cell :string :required false :nullable true
   :doc "the cell executing, nil when parked")
  (:open-circuits :array :required false :of :string
   :doc "cells whose per-cell breaker is open")
  (:last-decision :any :required false :nullable true
   :doc "the most recent route verdict")
  (:turns :integer :required false :doc "turns taken"))

(define-contract board
  :version 1
  (:v :integer :required true :doc "always 1")
  (:plane :object :required true :of :plane-view :doc "budget admission state")
  (:sandboxes :array :required true :of :sandbox-view :doc "the warm pool")
  (:calls :array :required true :of :call-view :doc "recent invocations")
  (:workflows :array :required true :of :workflow-view :doc "tracked workflows"))
