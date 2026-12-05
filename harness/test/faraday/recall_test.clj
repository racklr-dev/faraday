;; session_recall regression + behavior test (hermetic; a fixed entry vector).
(ns faraday.recall-test
  (:require [faraday.harness.recall :as recall]
            [clojure.string :as str]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

(def entries
  [{:role :user :content "clone jonquil into the sandbox"}
   {:role :assistant :content "running git clone https://github.com/b12n-oss/jonquil.git"}
   {:role :user :content "the pool did not warm up"}
   {:role :assistant :content "the sandbox VM boots lazily; call sandbox_status"}
   {:role :user :content "why does egress fail?"}
   {:role :assistant :content "egress is default-deny; /allow github.com:443 opens it"}])

;; -- :ref expansion -----------------------------------------------------------
(check "ref expands an entry"
       "[3] user: the pool did not warm up"
       (recall/session-recall entries {:ref "#3"}))

(check "a bad ref says so, not throws"
       "#99 — no such entry (history has 6)"
       (recall/session-recall entries {:ref "#99"}))

(check "a malformed ref is guided"
       true
       (str/starts-with? (recall/session-recall entries {:ref "junk"})
                         "bad ref"))

;; -- :query search ------------------------------------------------------------
(let [out (recall/session-recall entries {:query "egress"})]
  (check "query finds the egress entries" true
         (and (str/includes? out "egress is default-deny")
              (str/includes? out "why does egress fail?")))
  (check "query does not return non-matches" false
         (str/includes? out "clone jonquil")))

(check "a no-match query reports zero" true
       (str/starts-with? (recall/session-recall entries {:query "zzzz"})
                         "matches 0"))

;; -- :recent (default) --------------------------------------------------------
(check "no args returns the recent tail with indices"
       "[6] assistant: egress is default-deny; /allow github.com:443 opens it"
       (last (str/split-lines (recall/session-recall entries {}))))

;; -- never throws, output capped ------------------------------------------------
(check "a huge entry is clipped, not thrown" true
       (let [big (conj entries {:role :user :content (apply str (repeat 100000 "x"))})
             out (recall/session-recall big {})]
         (and (string? out) (<= (count out) 51200))))

(println "ALL RECALL TESTS PASSED")

