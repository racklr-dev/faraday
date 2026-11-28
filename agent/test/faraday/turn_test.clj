;; faraday-agent turn interpreter test: the shared action -> transition
;; decision all three execution strategies (blocking run!, parked yield,
;; chat run-turn!) dispatch through. Pins the full action vocabulary,
;; including the chat's richer surface (:tool-calls batch, :repair, :fault).
;; Run: cd agent && jolt run test/faraday/turn_test.clj
(ns jolt.test.agent-turn
  (:require [faraday.agent.turn :as turn]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

(defn check-true [label got] (check label true got))

(def base {:turns 0 :max-turns 32 :nudges 0 :max-nudges 8})

;; -- shared agent vocabulary -------------------------------------------------

(let [t (turn/interpret base {:nudge {:reason "3 TODOs left"}})]
  (check "nudge transition" :nudge (:t t))
  (check "nudge carries the reason entry" {:role :user :content "3 TODOs left"} (:entry t))
  (check "nudge bumps the count" 1 (:nudges t)))

(let [t (turn/interpret (assoc base :nudges 7) {:nudge {:reason "again"}})]
  (check "nudge at the limit stops" :nudge-limit (:t t))
  (check "nudge-limit count is 8" 8 (:nudges t)))

(let [t (turn/interpret base {:done "done now"})]
  (check "done transition" :done (:t t))
  (check "done carries the answer" "done now" (:done t))
  (check "done entry is assistant content" {:role :assistant :content "done now"} (:entry t)))

(let [t (turn/interpret base {:tool-call {:name "read_file" :args {:path "a.clj"} :display-as "read a.clj"}})]
  (check "tool-call transition" :tool-call (:t t))
  (check "tool-call carries the call" {:name "read_file" :args {:path "a.clj"} :display-as "read a.clj"} (:call t))
  (check "tool-call entry is tool-call" :tool-call (:role (:entry t))))

(let [t (turn/interpret (assoc base :turns 32) {:tool-call {:name "read_file" :args {}}})]
  (check "tool-call at the budget stops" :max-turns (:t t)))

(let [t (turn/interpret base {:spawn {:children [{:task "do a"} {:task "do b"}]}})]
  (check "spawn transition" :spawn (:t t))
  (check "spawn carries the children" [{:task "do a"} {:task "do b"}] (:children t)))

(let [t (turn/interpret base {:spawn {:children []}})]
  (check "empty spawn is invalid" :spawn-invalid (:t t)))

(let [t (turn/interpret base {:step-error (ex-info "boom" {})})]
  (check "step-error transition" :step-error (:t t))
  (check "step-error carries the message" "boom" (:error t)))

(let [t (turn/interpret base {:garbage true})]
  (check "unknown action is invalid" :invalid (:t t))
  (check "invalid keeps the raw action" {:garbage true} (:raw t)))

;; -- the chat's richer surface (run-turn! dispatches here too) --------------

(let [t (turn/interpret base {:tool-calls [{:name "board" :args {}} {:name "task_list" :args {}}]})]
  (check "batch tool-calls transition" :tool-calls (:t t))
  (check "batch carries the calls" [{:name "board" :args {}} {:name "task_list" :args {}}] (:calls t)))

(let [t (turn/interpret base {:tool-calls []})]
  (check "empty batch is invalid" :invalid (:t t)))

(let [t (turn/interpret base {:tool-calls [{:args {}}]})]
  (check "batch with a nameless call is invalid" :invalid (:t t)))

(let [t (turn/interpret base {:repair {:raw "{:tool_calls {...}}"}})]
  (check "repair transition" :repair (:t t))
  (check "repair carries the raw text" "{:tool_calls {...}}" (:raw t)))

(let [t (turn/interpret base {:fault "model returned an empty response"})]
  (check "fault transition" :fault (:t t))
  (check "fault carries the message" "model returned an empty response" (:fault t)))

(println "ALL TURN TESTS PASSED")
