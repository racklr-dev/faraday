;; faraday.harness.llm stream-fold property suite: the streaming reassembly is
;; pinned as a quantified invariant over generated frame sequences, not just the
;; fixed SSE fixture. fold-stream-chunk must concatenate every delta.content and
;; delta.reasoning_content in arrival order no matter where finish_reason / usage
;; land in the frame stream (the bug: a final frame carrying both content and
;; finish_reason dropped its content, surfacing as an empty model response), and
;; the last non-nil usage and finish_reason must win. Run:
;; cd harness && jolt run test/faraday/llm_stream_props.clj
(ns jolt.test.llm-stream-props
  (:require [faraday.harness.llm :as llm]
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

(def empty-acc {:content "" :reasoning "" :tool-calls {} :usage nil :finish_reason nil})

(defn frame-gen []
  (gen/let [content (gen/fmap #(str "tok" % " ") gen/nat)
            reasoning (gen/fmap #(str "think" % " ") gen/nat)
            has-delta gen/boolean
            fr (gen/one-of [(gen/return nil) (gen/return "stop") (gen/return "length")])
            usage (gen/one-of [(gen/return nil)
                               (gen/fmap #(hash-map :total_tokens %) gen/nat)])]
    (cond-> {:choices [{:index 0 :finish_reason fr}]}
      has-delta (assoc-in [:choices 0 :delta] {:content content :reasoning_content reasoning})
      usage (assoc :usage usage))))

;; -- the reassembly invariants ------------------------------------------------

(check-prop "folded content is the concatenation of every delta.content" 300
  (prop/for-all [frames (gen/vector (frame-gen))]
    (let [acc (reduce llm/fold-stream-chunk empty-acc frames)
          expected (apply str (keep #(get-in % [:choices 0 :delta :content]) frames))]
      (= expected (:content acc)))))

(check-prop "folded reasoning is the concatenation of every delta.reasoning_content" 300
  (prop/for-all [frames (gen/vector (frame-gen))]
    (let [acc (reduce llm/fold-stream-chunk empty-acc frames)
          expected (apply str (keep #(get-in % [:choices 0 :delta :reasoning_content]) frames))]
      (= expected (:reasoning acc)))))

(check-prop "finish_reason is the last non-nil frame value" 300
  (prop/for-all [frames (gen/vector (frame-gen))]
    (= (last (keep #(get-in % [:choices 0 :finish_reason]) frames))
       (:finish_reason (reduce llm/fold-stream-chunk empty-acc frames)))))

(check-prop "usage is the last non-nil frame value" 300
  (prop/for-all [frames (gen/vector (frame-gen))]
    (= (last (keep :usage frames))
       (:usage (reduce llm/fold-stream-chunk empty-acc frames)))))

(defn tool-call-frame-gen []
  (gen/let [i gen/nat
            name (gen/one-of [(gen/return nil) (gen/return "read_file") (gen/return "board")])
            args (gen/one-of [(gen/return nil) (gen/return "{}") (gen/return "p=a")])]
    {:choices [{:index 0 :delta {:tool_calls [{:index i :function
                                              (cond-> {}
                                                name (assoc :name name)
                                                args (assoc :arguments args))}]}}]}))

(check-prop "tool_calls merge by index: name keeps first-seen, arguments concatenate" 300
  (prop/for-all [frames (gen/vector (tool-call-frame-gen))]
    (let [acc (reduce llm/fold-stream-chunk empty-acc frames)]
      ;; every index seen maps to the concatenation of that index's argument deltas,
      ;; and its name is the first non-nil name seen for that index.
      (every?
       (fn [[i tc]]
         (let [deltas (mapcat (fn [f]
                                (filter #(= i (:index %))
                                        (get-in f [:choices 0 :delta :tool_calls])))
                              frames)
               exp-name (or (first (keep #(get-in % [:function :name]) deltas)) "")
               exp-args (apply str (keep #(get-in % [:function :arguments]) deltas))]
           (and (= exp-name (:name tc))
                (= exp-args (:arguments tc)))))
       (:tool-calls acc)))))

(check-prop "fold + stream-acc->response round-trips content, usage and finish_reason" 300
  (prop/for-all [frames (gen/vector (frame-gen))]
    (let [acc (reduce llm/fold-stream-chunk empty-acc frames)
          resp (llm/stream-acc->response acc)]
      (and (= (:content acc) (get-in resp [:choices 0 :message :content]))
           (= (:reasoning acc) (get-in resp [:choices 0 :message :reasoning_content]))
           (= (:finish_reason acc) (get-in resp [:choices 0 :finish_reason]))
           (= (:usage acc) (:usage resp))))))

;; -- the regression the property suite exists for -----------------------------

(check-true "a final frame carrying content and finish_reason keeps its content"
            (= "tok0 tok1"
               (:content
                (reduce llm/fold-stream-chunk empty-acc
                        [{:choices [{:index 0 :delta {:content "tok0 "} :finish_reason nil}]}
                         {:choices [{:index 0 :delta {:content "tok1"} :finish_reason "stop"}]}]))))

(check-true "tool_calls merge by index: name first-seen, arguments concatenated"
            (= {0 {:name "read_file" :arguments "p=a;s=1"}}
               (:tool-calls
                (reduce llm/fold-stream-chunk empty-acc
                        [{:choices [{:index 0 :delta {:tool_calls [{:index 0 :function {:name "read_file" :arguments "p=a"}}]}}]}
                         {:choices [{:index 0 :delta {:tool_calls [{:index 0 :function {:arguments ";s=1"}}]}}]}]))))

(println "ALL LLM STREAM PROP TESTS PASSED")
