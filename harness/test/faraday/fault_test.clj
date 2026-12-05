;; Regression: a turn fault (e.g. an llm 402 stream failure) must NOT write
;; raw stderr while the TUI owns the terminal — the old fault branch printed
;; TURN FAULT + a full stack trace over the live glimmer-tui screen and
;; garbled the rendering. Raw stderr is opt-in via *fault-debug?* only.
(ns faraday.fault-test
  (:require [faraday.harness.turn :as turn]
            [clojure.string :as str]))

(do (require (quote jolt.host)) (jolt.host/agent-threads-daemon!))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

(defmacro err-captured [& body]
  `(let [sw# (java.io.StringWriter.)]
     (binding [*err* sw#] ~@body)
     (str sw#)))

;; default (no FARADAY_DEBUG): the fault path must write NOTHING to stderr,
;; even with a real throwable and a crash path in hand
(check "default: print-fault! writes nothing to stderr" ""
       (binding [turn/*fault-debug?* false]
         (err-captured
          (turn/print-fault! "llm chat/completions stream failed (HTTP 402)"
                             "/tmp/crash-1.jimg"
                             (ex-info "402" {:status 402})))))

;; opt-in: the debug report is present
(check "debug: print-fault! reports to stderr" true
       (let [out (binding [turn/*fault-debug?* true]
                   (err-captured
                    (turn/print-fault! "faulted" nil (ex-info "boom" {}))))]
         (boolean (str/includes? out "TURN FAULT: faulted"))))

;; source-level contract: the only printStackTrace in turn.clj is inside
;; print-fault! (the gated fn) — a second one anywhere else would write raw
;; stderr from the fault path again
(check "turn.clj's only printStackTrace lives in print-fault!" 1
       (count (filter #(str/includes? % "printStackTrace")
                     (str/split-lines
                      (slurp "src/faraday/harness/turn.clj")))))

(println "ALL FAULT TESTS PASSED")
