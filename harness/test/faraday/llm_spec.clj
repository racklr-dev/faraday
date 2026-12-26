;; faraday.harness.llm — the pure request/streaming seam, under writ.
(ns faraday.llm-spec
  (:require [writ.spec :as writ]
            [faraday.harness.llm :as llm]))

(ann request-body [Any Any -> Any])
(ann fold-stream-chunk [Any Any -> Any])

(spec faraday.harness.llm {:require :tested}

  (law request-body-carries-model-and-messages
    (= (:model (request-body {:model "m" :temperature 0} [{:role "user" :content "hi"}]))
       "m"))

  (law request-body-reasoning-becomes-effort
    (= :high (:effort (request-body {:model "m" :reasoning :high} []))))

  (law fold-appends-content-in-order
    (= "ab" (:content (fold-stream-chunk {:content ""}
          {:choices [{:delta {:content "a"}}]})))
    ;; second chunk appended below in a combined fold
    )

  (law fold-content-order
    (= "ab" (:content (fold-stream-chunk
                        (fold-stream-chunk {:content ""} {:choices [{:delta {:content "a"}}]})
                        {:choices [{:delta {:content "b"}}]}))))

  (law fold-tool-calls-merge-by-index
    (= {:name "f" :arguments "ab"}
       (get (fold-stream-chunk
              (fold-stream-chunk {:tool-calls {}}
                {:choices [{:delta {:tool_calls [{:index 0 :function {:name "f" :arguments "a"}}]}}]})
              {:choices [{:delta {:tool_calls [{:index 0 :function {:arguments "b"}}]}}]})
            0))))
