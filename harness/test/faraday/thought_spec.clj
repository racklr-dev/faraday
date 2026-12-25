;; faraday.harness.thought — the pure thought-card folding/segmentation.
(ns faraday.thought-spec
  (:require [faraday.harness.thought :as t]))

(ann header [Any -> Any])
(ann rows [Any Any -> Any])
(ann expand [Any -> Any])

(spec faraday.harness.thought {:require :tested})

(law header-live-says-arriving
  (= "Thinking…" (t/header true)))

(law header-settled-is-record
  (= "Thought" (t/header false)))

(law rows-drops-blank-rows
  (= ["a" "b"] (t/rows "a\n\nb" 40)))

(law rows-wraps-long-lines
  (every? #(<= (count %) 5) (t/rows "aaaa bbbb" 5)))

(law expand-seats-thought-card-ahead-of-answer
  (= [:thinking :assistant]
     (map :role (t/expand [{:role :assistant :thinking "t" :content "c"}]))))

(law expand-passes-through-plain-messages
  (= [:user] (map :role (t/expand [{:role :user :content "hi"}]))))
