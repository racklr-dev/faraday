;; faraday.terminal-test — the notification decision is pure: which stream
;; events earn a desktop notification and with what text. The host IO seam is
;; injected, so this drives the decision without a terminal. Events are built
;; with the real stream constructors (contract-validated shapes).
;; Red-first: faraday.harness.terminal does not exist yet.
;; Run: cd harness && jolt run test/faraday/terminal_test.clj
(ns faraday.terminal-test
  (:require [clojure.string :as str]
            [faraday.harness.stream :as stream]
            [faraday.harness.terminal :as term]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

;; -- notify-text -----------------------------------------------------------------
(check "a completion notifies with the answer"
       "the fix is in file.clj"
       (term/notify-text (stream/completion "the fix is in file.clj")))
(check "a completion body is clipped to the limit"
       term/notify-body-limit
       (count (term/notify-text (stream/completion (apply str (repeat 300 "x"))))))
(check "an error notifies naming the fault"
       "turn stopped: sandbox refused"
       (term/notify-text (stream/error-event "turn stopped: sandbox refused")))
(check "a text delta never notifies" nil (term/notify-text (stream/text-chunk "partial")))
(check "a thinking delta never notifies" nil (term/notify-text (stream/thinking-chunk "hmm")))
(check "a tool call never notifies" nil
       (term/notify-text (stream/tool-call-event "run_shell" {:argv ["ls"]})))
(check "an empty completion stays silent" nil (term/notify-text (stream/completion "")))

;; -- notify-title -----------------------------------------------------------------
(check "the completion title distinguishes the answer"
       "faraday: answer ready"
       (term/notify-title (stream/completion "x")))
(check "the error title distinguishes the fault"
       "faraday: turn failed"
       (term/notify-title (stream/error-event "boom")))

;; -- notify-event! (the seam) -------------------------------------------------------
(let [seen (atom [])
      fake (fn [title body] (swap! seen conj [title body]))]
  (term/notify-event! (stream/completion "the fix is in") fake)
  (term/notify-event! (stream/text-chunk "delta") fake)
  (term/notify-event! (stream/error-event "boom") fake)
  (check "the seam fires only for events that earn one"
         [["faraday: answer ready" "the fix is in"] ["faraday: turn failed" "boom"]]
         @seen))

;; -- set-tab-title! (the emit-on-change seam) ----------------------------------
(let [seen (atom [])
      fake (fn [t] (swap! seen conj t))]
  (check "the first title is emitted" "● faraday"
         (term/set-tab-title! nil "● faraday" fake))
  (check "an unchanged title is not re-emitted" "● faraday"
         (term/set-tab-title! "● faraday" "● faraday" fake))
  (check "a changed title is emitted" "◌ faraday: working"
         (term/set-tab-title! "● faraday" "◌ faraday: working" fake))
  (check "only the changes reached the seam" ["● faraday" "◌ faraday: working"] @seen))

(println "ALL PASS terminal_test")
