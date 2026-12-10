;; faraday-harness stream: the StreamEvent* narrow waist (contracts/SPEC.md
;; section 7). Each stream-event builder pins against contracts/stream-event;
;; fold-event/fold-entry/fold reduce the emitted items into the client render
;; state {messages thinking eval error}. Hermetic.
(ns faraday.stream-test
  (:require [faraday.harness.stream :as s]
            [faraday.harness.turn :as turn]
            [faraday.contracts :as c]
            [clojure.string :as str]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

(defn check-true [label got]
  (check label true got))

;; -- builders pin the declared narrow waist ----------------------------------
(check "thinking-chunk is a valid stream-event"
       {:v 1 :kind "thinking-chunk" :text "hmm"}
       (s/thinking-chunk "hmm"))
(check "thinking-chunk empty text is a valid clear"
       {:v 1 :kind "thinking-chunk" :text ""}
       (s/thinking-chunk ""))
(check "answer-chunk is a valid stream-event"
       {:v 1 :kind "answer-chunk" :text "Hi"}
       (s/answer-chunk "Hi"))
(check "text-chunk is a valid stream-event"
       {:v 1 :kind "text-chunk" :text "total 4"}
       (s/text-chunk "total 4"))
(check "completion is a valid stream-event"
       {:v 1 :kind "completion" :text "done"}
       (s/completion "done"))
(check "tool-call event carries name+args"
       {:v 1 :kind "tool-call" :tool-call {:name "read_file" :args {:path "a"}}}
       (s/tool-call-event "read_file" {:path "a"}))
(check "error event carries message"
       {:v 1 :kind "error" :error {:message "boom"}}
       (s/error-event "boom"))

(check-true "a built event decodes as the declared contract"
            (not (c/refusal? (c/decode :stream-event (s/completion "x")))))
(check-true "a malformed kind is refused at the producer"
            (try (s/event "bogus" :text "x") false (catch Exception _ true)))

;; -- fold-event maps each variant -------------------------------------------
(check "thinking-chunk sets live thinking"
       {:messages [] :thinking "hmm"}
       (s/fold-event {:messages []} (s/thinking-chunk "hmm")))
(check "empty thinking-chunk clears live thinking"
       {:messages [] :thinking nil}
       (s/fold-event {:messages [] :thinking "hmm"} (s/thinking-chunk "")))
(check "text-chunk appends to live eval"
       {:messages [] :eval "a\nb\n"}
       (-> {:messages []}
           (s/fold-event (s/text-chunk "a"))
           (s/fold-event (s/text-chunk "b"))))
(check "completion appends the answer, carries its thought, and clears the live regions"
       {:messages [{:role :assistant :content "done" :thinking "hmm"}] :thinking nil :answer nil}
       (s/fold-event {:messages [] :thinking "hmm" :answer "Hi"} (s/completion "done")))
(check "answer-chunk sets the live answer"
       {:messages [] :answer "Hi"}
       (s/fold-event {:messages []} (s/answer-chunk "Hi")))
(check "empty answer-chunk clears the live answer"
       {:messages [] :answer nil}
       (s/fold-event {:messages [] :answer "Hi"} (s/answer-chunk "")))
(check "delta-events splits the two channels"
       [{:v 1 :kind "thinking-chunk" :text "hm"} {:v 1 :kind "answer-chunk" :text "Hi"}]
       (s/delta-events {:reasoning "hm" :content "Hi"}))
(check "a reasoning-only delta emits no answer event"
       [{:v 1 :kind "thinking-chunk" :text "hm"}]
       (s/delta-events {:reasoning "hm" :content ""}))
(check "an empty delta clears both live regions"
       [{:v 1 :kind "thinking-chunk" :text ""} {:v 1 :kind "answer-chunk" :text ""}]
       (s/delta-events nil))
(check "tool-call event appends the tool-call entry and clears the live regions"
       {:messages [{:role :tool-call :name "read_file" :args {:path "a"}}] :thinking nil :answer nil}
       (s/fold-event {:messages [] :thinking "hmm"}
                     (s/tool-call-event "read_file" {:path "a"})))
(check "error event appends the answer and sets the banner"
       {:messages [{:role :assistant :content "boom"}] :error "boom" :thinking nil :answer nil}
       (s/fold-event {:messages [] :thinking "hmm"} (s/error-event "boom")))
(check "unknown kind is ignored"
       {:messages []}
       (s/fold-event {:messages []} {:v 1 :kind "future-kind" :text "x"}))

;; -- fold-entry handles the persistent transcript ---------------------------
(check "tool-result appends and clears live eval"
       {:messages [{:role :tool-result :status :ok :text "done"}] :eval nil}
       (s/fold-entry {:messages [] :eval "live"}
                     {:role :tool-result :status :ok :text "done"}))
(check "a prose entry appends without touching eval"
       {:messages [{:role :user :content "hi"}] :eval "live"}
       (s/fold-entry {:messages [] :eval "live"} {:role :user :content "hi"}))

;; -- fold dispatches on :kind vs :role --------------------------------------
(check "fold routes a stream-event"
       {:messages [] :thinking "x"}
       (s/fold {:messages []} (s/thinking-chunk "x")))
(check "fold routes a transcript-entry"
       {:messages [{:role :user :content "hi"}]}
       (s/fold {:messages []} {:role :user :content "hi"}))

;; -- live-tail bounding ------------------------------------------------------
(check-true "thinking is capped to 80 lines"
            (let [long (str/join "\n" (repeat 200 "line"))
                  folded (s/fold-event {:messages []} (s/thinking-chunk long))]
              (<= (count (str/split-lines (:thinking folded))) 80)))
(check-true "eval is capped to 4000 chars"
            (let [folded (s/fold-event {:messages []} (s/text-chunk (apply str (repeat 9000 "x"))))]
              (<= (count (:eval folded)) 4000)))

;; -- the loop emits through *on-event* (the narrow waist is wired) -----------
(let [state (atom {:messages []})
      events (atom [])
      calls (atom 0)
      fake-call (fn [_]
                  (case (swap! calls inc)
                    1 "{:tool-call {:name \"read_file\" :args {:path \"a.clj\"}}}"
                    "{:done \"ok\"}"))
      fake-exec (fn [_ _] {:status :ok :exit 0 :stdout "file"})]
  (binding [turn/*on-event* (fn [item] (swap! events conj item))]
    (turn/run-turn! {:call fake-call :exec fake-exec :system "S" :max-turns 8}
                    state [{:role :user :content "go"}]))
  (let [kinds (keep :kind @events)
        roles (keep :role @events)]
    (check-true "loop emits a tool-call stream-event" (boolean (some #{"tool-call"} kinds)))
    (check-true "loop emits a completion stream-event" (boolean (some #{"completion"} kinds)))
    (check-true "tool-result flows as a transcript-entry through the same channel"
                (boolean (some #{:tool-result} roles)))
    (check "loop emits through *on-event*, not the state ratom"
           [] (:messages @state))))

(println "ALL STREAM TESTS PASSED")
(shutdown-agents)
