;; faraday.calculus property suite: the loop calculus pinned as quantified
;; invariants over generated transcripts, not fixed vectors. budget = the
;; learned window (estimate->decision); prune = march M2's one-line fold with
;; an only-raise floor; summary = march M3/M4's seven sections + clamp.
;; Run: cd calculus && jolt run test/faraday/calculus/props_test.clj
(ns faraday.calculus.props-test
  (:require [faraday.calculus.budget :as b]
            [faraday.calculus.prune :as p]
            [faraday.calculus.summary :as s]
            [clojure.data.json :as json]
            [clojure.string :as str]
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

(def pos-int (gen/choose 1 100000))
(def nonneg-int (gen/choose 0 100000))

(defn msg-gen []
  (gen/let [role (gen/elements ["system" "user" "assistant"])
            content (gen/fmap #(str "c" %) gen/nat)]
    {:role role :content content}))

;; -- budget -------------------------------------------------------------------

(check-prop "estimate-json-tokens is chars/4 ceil, never negative" 200
            (prop/for-all [x (gen/one-of [gen/int gen/string gen/boolean
                                          (gen/vector gen/int)
                                          (gen/map gen/string gen/int)])]
              (= (b/estimate-json-tokens x)
                 (max 0 (long (Math/ceil (/ (count (json/write-str x)) 4.0)))))))

(check-prop "context-estimate-ratio defaults 1.0 and observes measured/estimated" 200
            (prop/for-all [est pos-int meas pos-int]
              (let [st (atom {})]
                (b/observe-context-estimate! st "p" "m" est meas)
                (and (= 1.0 (b/context-estimate-ratio (atom {}) "p" "m"))
                     (= (/ (double meas) est) (b/context-estimate-ratio st "p" "m"))))))

(check-prop "context-window-floor only raises (monotone max)" 200
            (prop/for-all [a pos-int b pos-int]
              (let [st (atom {})]
                (b/observe-context-floor! st "p" "m" a)
                (b/observe-context-floor! st "p" "m" b)
                (= (b/context-window-floor st "p" "m") (max a b)))))

(check-prop "context-window-ceiling only lowers (monotone min)" 200
            (prop/for-all [a pos-int b pos-int]
              (let [st (atom {})]
                (b/observe-context-ceiling! st "p" "m" a)
                (b/observe-context-ceiling! st "p" "m" b)
                (= (min a b) (get-in @st ["p/m" :ceiling])))))

(defn belief-expected [prior floor ceiling]
  (cond
    (nil? prior) (max floor ceiling)
    :else (max floor (min (max prior floor) ceiling))))

(check-prop "context-window-belief: floor raises, ceiling caps, floor wins" 300
            (prop/for-all [prior (gen/one-of [(gen/return nil) pos-int])
                           floor pos-int
                           ceiling pos-int]
              (let [st (atom {"p/m" {:floor floor :ceiling ceiling}})]
                (= (belief-expected prior floor ceiling)
                   (b/context-window-belief st "p" "m" prior false)))))

(check-prop "context-window-belief returns the operator prior verbatim" 200
            (prop/for-all [prior (gen/one-of [(gen/return nil) pos-int])]
              (= prior (b/context-window-belief (atom {"p/m" {:floor 5 :ceiling 10}})
                                                "p" "m" prior true))))

(check-prop "context-pressure-decision classifies against the 0.85 trigger" 200
            (prop/for-all [estimated (gen/one-of [(gen/return nil) nonneg-int])
                           budget (gen/one-of [(gen/return nil) pos-int])]
              (let [r (b/context-pressure-decision estimated budget)
                    e (max 0 (or estimated 0))]
                (and (= e (:estimated r))
                     (= budget (:budget r))
                     (if (and (number? budget) (pos? budget))
                       (and (= (* budget b/trigger-ratio) (:trigger r))
                            (= (:status r)
                               (if (> e (* budget b/trigger-ratio)) :pressure :ok)))
                       (and (= :unknown (:status r))
                            (nil? (:trigger r))))))))

(check-prop "context-estimate partitions standing/history and scales by ratio" 200
            (prop/for-all [messages (gen/vector (msg-gen))]
              (let [cal (atom {})]
                (b/observe-context-estimate! cal "p" "m" 100 250)
                (let [standing (vec (filter #(= "system" (:role %)) messages))
                      history (vec (remove #(= "system" (:role %)) messages))
                      raw (b/estimate-messages-tokens messages)
                      ratio 2.5
                      e (b/context-estimate cal (atom {}) {:provider "p" :model "m"} messages)]
                  (and (= raw (:raw e))
                       (= (long (Math/round (* ratio raw))) (:estimated e))
                       (= {:messages raw
                           :standing (long (Math/round (* ratio (b/estimate-json-tokens standing))))
                           :history (long (Math/round (* ratio (b/estimate-json-tokens history))))}
                          (:parts e)))))))

;; -- prune --------------------------------------------------------------------

(defn long-multiline [n]
  (apply str (interpose "\n" (repeat n "aaaaaaaaaaaaaaaaa"))))

(check-prop "prune returns content unchanged at or under the 500-char floor" 200
            (prop/for-all [n (gen/choose 0 500)]
              (let [content (apply str (repeat n "x"))]
                (and (= content (p/prune-tool-output "grep" content))
                     (= content (p/prune-tool-output "grep" content :threshold 1))))))

(check-prop "prune folds content over the floor to one line, shorter" 200
            (prop/for-all [n (gen/choose 60 150)]
              (let [content (long-multiline n)
                    folded (p/prune-tool-output "read_file" content)]
                (and (not= content folded)
                     (not (str/includes? folded "\n"))
                     (< (count folded) (count content))))))

(check-prop "prune tool-specific summaries name their tool" 200
            (prop/for-all [n (gen/choose 60 150)
                           tool (gen/elements ["grep" "find" "read_file" "run_shell" "unknown-tool"])]
              (let [folded (p/prune-tool-output tool (long-multiline n))]
                (cond
                  (= tool "grep") (str/starts-with? folded "[grep]")
                  (= tool "find") (str/starts-with? folded "[find]")
                  (= tool "read_file") (str/starts-with? folded "[read]")
                  (= tool "run_shell") (str/starts-with? folded "[bash]")
                  :else (str/ends-with? folded " chars)")))))

;; -- summary ------------------------------------------------------------------

(check-prop "summary-budget clamps 0.3x tokens into [200, 2000]" 200
            (prop/for-all [tokens (gen/one-of [gen/int nonneg-int])]
              (let [b (s/summary-budget tokens)]
                (and (integer? b)
                     (<= 200 b 2000)
                     (= b (long (max 200 (min 2000 (* 0.3 (or tokens 0))))))))))

(defn section-order? [text]
  (let [idx (map #(.indexOf text %) s/compression-sections)]
    (and (every? #(>= % 0) idx)
         (apply < idx))))

(check-prop "summary prompt names the seven sections in order" 200
            (prop/for-all [turns (gen/fmap #(apply str (repeat % "line\n")) (gen/choose 0 50))
                           budget (gen/one-of [(gen/return nil) pos-int])
                           focus (gen/one-of [(gen/return nil) (gen/fmap #(str "task" %) gen/nat)])]
              (let [prompt (s/build-summary-prompt turns budget focus)]
                (and (section-order? prompt)
                     (if budget (str/includes? prompt (str "Budget: " budget " tokens")) true)
                     (if focus (str/includes? prompt (str "Focus: " focus)) true)
                     (str/ends-with? prompt turns)))))

(println "ALL CALCULUS PROPERTY TESTS PASSED")