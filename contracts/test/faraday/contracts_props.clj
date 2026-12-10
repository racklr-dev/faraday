;; faraday.contracts property suite: SPEC.md pinned to executable form.
;; Each contract's generator produces only spec-valid records; the properties
;; then pin (a) round-trip decode/encode is a bijection between the record and
;; its canonical wire form, (b) every required member refuses at its own path
;; when dropped, (c) wrong types and bad enums refuse at their path, (d) the
;; version gate rejects any unknown v, (e) unknown keys are ignored, and (f)
;; the cross-field invariants (parent-id != thread-id, unique mount tags,
;; stream variant exclusivity) actually reject violations.
;; Run: cd contracts && jolt run test/faraday/contracts_props.clj
(ns faraday.contracts-props
  (:require [faraday.contracts :as c]
            [clojure.test.check :as tc]
            [clojure.test.check.generators :as gen]
            [clojure.test.check.properties :as prop]))

(defn check-true [label got]
  (if got
    (println (str "PASS " label))
    (do (println (str "FAIL " label)) (System/exit 1))))

(defn check-prop [label n p]
  (let [r (tc/quick-check n p)]
    (if (:pass? r)
      (println (str "PASS " label " (" (:num-tests r) " tests)"))
      (do
        (println (str "FAIL " label))
        (println (str "  seed " (:seed r)))
        (println (str "  shrunk-smallest " (pr-str (get-in r [:shrunk :smallest]))))
        (System/exit 1)))))

;; -- generator helpers --------------------------------------------------------

(defn nonempty-str [prefix]
  (gen/fmap (fn [n] (str prefix n)) gen/nat))

(defn non-empty-vec [g fallback]
  (gen/fmap (fn [v] (if (seq v) v fallback)) (gen/vector g)))

;; -- nested shapes ------------------------------------------------------------

(def segment-gen
  (gen/fmap
   (fn [[t s]]
     (case t
       "text" {:type t :content s}
       "file" {:type t :content s :path "/tmp/x" :mime "text/plain"}
       "json" {:type t :content {"k" s}}))
   (gen/tuple (gen/elements ["text" "file" "json"]) (nonempty-str "c"))))

(def mounts-gen
  (gen/fmap
   (fn [n]
     (vec (for [i (range (max 0 n))]
            {:host-path (str "/mnt/" i) :tag (str "tag" i) :readonly (even? i)})))
   (gen/choose 0 4)))

(def cost-gen
  (gen/let [cpu gen/nat mem gen/nat]
    {:cpu cpu :mem-mb mem}))

(def budget-calc-gen
  (gen/let [win (gen/elements ["learned" "fixed"])
            trig (gen/fmap #(/ % 100.0) (gen/choose 0 100))
            pb gen/nat
            sb (nonempty-str "(clamp")]
    {:window win :trigger trig :prune-bytes pb :summary-budget sb}))

;; -- the ten records ----------------------------------------------------------

(def thread-message-gen
  (gen/let [tid (nonempty-str "thr_")
            pid (gen/one-of [(gen/return nil)
                             (gen/such-that #(not= tid %) (nonempty-str "thr_"))])
            mid (nonempty-str "msg_")
            seq-n gen/nat
            kind (gen/elements ["spawn" "inherit" "report" "yield" "user-input" "system"])
            ts (nonempty-str "2026-11-22T07:24:19.")]
    {:v 1 :thread-id tid :parent-id pid :msg-id mid :seq seq-n :kind kind :ts ts :payload {}}))

(def sandbox-request-gen
  (gen/let [rid (nonempty-str "req_")
            image (nonempty-str "oci://ghcr.io/jolt-lang/base@sha256:")
            argv (non-empty-vec (nonempty-str "a") ["sh" "-c" "true"])
            mounts mounts-gen
            cpu gen/nat
            mem gen/nat
            timeout gen/nat
            stdin (gen/one-of [(gen/return nil) (nonempty-str "in")])]
    {:v 1 :request-id rid :image image :argv argv :mounts mounts
     :cpu cpu :mem-mb mem :timeout-ms timeout :stdin stdin}))

(def tool-invocation-gen
  (gen/let [cid (nonempty-str "call_")
            tid (nonempty-str "thr_")
            name (nonempty-str "tool")
            args (gen/return {})]
    {:v 1 :call-id cid :thread-id tid :name name :args args}))

(def tool-result-gen
  (gen/let [cid (nonempty-str "call_")
            status (gen/elements ["ok" "error" "cancelled"])
            segments (gen/vector segment-gen)
            exit-code (gen/one-of [(gen/return nil) gen/int])]
    {:v 1 :call-id cid :status status :segments segments :exit-code exit-code}))

(def egress-contract-gen
  (gen/let [eid (nonempty-str "egr_")
            dns (gen/vector (nonempty-str "1.1.1."))
            allow (gen/vector (nonempty-str "10.0.0."))
            deny (gen/vector (nonempty-str "8.8.8."))
            hg gen/boolean]
    {:v 1 :egress-id eid :dns dns :allow-cidrs allow :deny-cidrs deny
     :host-gateway hg :default "deny"}))

(def budget-permit-gen
  (gen/let [pid (nonempty-str "perm_")
            owner (nonempty-str "thr_")
            cost cost-gen
            prio gen/int
            status (gen/elements ["granted" "queued" "denied" "released"])]
    {:v 1 :permit-id pid :owner owner :cost cost :priority prio :status status}))

(def policy-set-gen
  (gen/let [policies (gen/vector (nonempty-str "permit("))
            entities (gen/vector (gen/return {}))
            ctx (gen/return {})]
    {:v 1 :policies policies :entities entities :context ctx}))

(def stream-event-gen
  (gen/let [kind (gen/elements ["text-chunk" "thinking-chunk" "answer-chunk" "completion" "tool-call" "error"])]
    (case kind
      ("text-chunk" "thinking-chunk" "answer-chunk" "completion")
      (gen/fmap #(hash-map :v 1 :kind kind :text %) (nonempty-str "txt"))
      "tool-call"
      (gen/fmap #(hash-map :v 1 :kind kind :tool-call %) (gen/return {:name "tool" :args {}}))
      "error"
      (gen/fmap #(hash-map :v 1 :kind kind :error %) (gen/return {:message "boom"})))))

(def transcript-entry-gen
  (gen/let [role (gen/elements ["user" "assistant" "tool-call" "tool-result" "subagent-results"])]
    (case role
      ("user" "assistant")
      (gen/fmap #(hash-map :role role :content %) (nonempty-str "hi"))
      "tool-call"
      (gen/fmap #(hash-map :role role :name % :args {}) (nonempty-str "tool"))
      "tool-result"
      (gen/fmap #(hash-map :role role :status % :text "done")
                (gen/elements ["ok" "error" "cancelled"]))
      "subagent-results"
      (gen/fmap #(hash-map :role role :children %)
                (gen/vector (gen/return {:outcome "ok"}))))))

(def loop-manifest-v2-gen
  (gen/let [lid (nonempty-str "loop_")
            name (nonempty-str "loop ")
            agent (gen/fmap #(hash-map :kind %) (gen/elements ["script" "model"]))
            max-turns (gen/choose 0 100)
            timeout (gen/choose 0 600000)
            budget budget-calc-gen]
    {:v 2 :loop-id lid :name name :agent agent
     :max-turns max-turns :timeout-ms timeout :budget budget}))

(def contract-gens
  {:thread-message thread-message-gen
   :sandbox-request sandbox-request-gen
   :tool-invocation tool-invocation-gen
   :tool-result tool-result-gen
   :egress-contract egress-contract-gen
   :budget-permit budget-permit-gen
   :policy-set policy-set-gen
   :stream-event stream-event-gen
   :transcript-entry transcript-entry-gen
   :loop-manifest-v2 loop-manifest-v2-gen})

;; -- properties ---------------------------------------------------------------

(defn round-trip-prop [cname g]
  (prop/for-all [rec g]
    (let [wire (c/encode cname rec)]
      (and (not (c/refusal? wire))
           (= rec (c/decode cname wire))
           (= wire (c/encode cname (c/decode cname wire)))))))

(defn required-refusal-prop [cname g]
  (prop/for-all [rec g]
    (let [wire (c/encode cname rec)
          reqs (->> (:fields (c/contract cname))
                    (filter :required)
                    (filter #(not (contains? % :default))))]
      (every? (fn [f]
                (let [r (c/decode cname (dissoc wire (:wire f)))]
                  (and (c/refusal? r)
                       (= [(:wire f)] (:path r)))))
              reqs))))

(defn enum-refusal-prop [cname g]
  (prop/for-all [rec g]
    (let [wire (c/encode cname rec)
          enums (->> (:fields (c/contract cname)) (filter :enum))]
      (every? (fn [f]
                (let [r (c/decode cname (assoc wire (:wire f) "__not-in-enum__"))]
                  (and (c/refusal? r)
                       (= [(:wire f)] (:path r)))))
              enums))))

(defn wrong-type [f]
  (case (:type f)
    :string 42
    :text 42
    :integer "not-int"
    :number "not-num"
    :boolean "not-bool"
    :object [1 2]
    :array "not-vec"
    nil))

(defn type-refusal-prop [cname g]
  (prop/for-all [rec g]
    (let [wire (c/encode cname rec)
          fields (->> (:fields (c/contract cname))
                      (keep (fn [f] (when-let [bad (wrong-type f)] [f bad]))))]
      (every? (fn [[f bad]]
                (let [r (c/decode cname (assoc wire (:wire f) bad))]
                  (and (c/refusal? r)
                       (= [(:wire f)] (:path r)))))
              fields))))

(defn version-gate-prop [cname g]
  (prop/for-all [rec g]
    (let [wire (c/encode cname rec)
          bad (assoc wire "v" (inc (get wire "v")))]
      (and (c/refusal? (c/decode cname bad))
           (c/refusal? (c/decode cname (assoc wire "v" 99)))))))

(defn unknown-key-prop [cname g]
  (prop/for-all [rec g]
    (let [wire (c/encode cname rec)]
      (= (c/decode cname wire)
         (c/decode cname (assoc wire "__future_key__" {"x" 1}))))))

(def n 200)

(doseq [[cname g] contract-gens]
  (check-prop (str (name cname) " round-trip") n (round-trip-prop cname g))
  (check-prop (str (name cname) " required-field refusal") n (required-refusal-prop cname g))
  (check-prop (str (name cname) " enum refusal") n (enum-refusal-prop cname g))
  (check-prop (str (name cname) " wrong-type refusal") n (type-refusal-prop cname g))
  (check-prop (str (name cname) " unknown keys ignored") n (unknown-key-prop cname g))
  (when (:version (c/contract cname))
    (check-prop (str (name cname) " version gate") n (version-gate-prop cname g))))

;; -- cross-field invariants actually reject violations ------------------------

(check-true "thread-message refuses parent-id == thread-id"
            (let [wire (c/encode :thread-message
                                 {:v 1 :thread-id "thr" :parent-id "thr" :msg-id "m"
                                  :seq 0 :kind "spawn" :ts "now" :payload {}})]
              (c/refusal? (c/decode :thread-message wire))))

(check-true "sandbox-request refuses duplicate mount tags"
            (let [wire (c/encode :sandbox-request
                                 {:v 1 :request-id "r" :image "img" :argv ["a"]
                                  :mounts [{:host-path "/a" :tag "same" :readonly false}
                                           {:host-path "/b" :tag "same" :readonly false}]})]
              (c/refusal? (c/decode :sandbox-request wire))))

(check-true "stream-event refuses tool-call on a text-chunk"
            (let [wire (c/encode :stream-event {:v 1 :kind "text-chunk" :text "hi"})]
              (c/refusal? (c/decode :stream-event (assoc wire "tool-call" {:name "t" :args {}})))))

(check-true "stream-event requires text for a completion"
            (let [wire (c/encode :stream-event {:v 1 :kind "completion" :text "done"})]
              (c/refusal? (c/decode :stream-event (dissoc wire "text")))))

(check-true "encode refuses an out-of-version record"
            (c/refusal? (c/encode :thread-message
                                  {:v 2 :thread-id "t" :parent-id nil :msg-id "m"
                                   :seq 0 :kind "spawn" :ts "now" :payload {}})))

(check-true "loop-manifest-v2 pins version 2"
            (c/refusal? (c/decode :loop-manifest-v2
                                  {:v 1 :loop-id "l" :name "n" :agent {:kind "script"}})))

(println "ALL CONTRACTS PROPERTY TESTS PASSED")