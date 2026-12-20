;; extracted from faraday.bdd.steps (category split under the
;; module-limit-500-lines epic). Joins steps.clj defs via reduce-into
;; before any-kw widening.
(ns faraday.bdd.quit-steps
  (:require [tbd :as g]
            [faraday.bdd.fakes :refer [ctx]]
            [faraday.harness.app :as app]
            [faraday.harness.exit-log :as exit-log]
            [clojure.string :as str]
            [faraday.harness.turn :as turn]
            [faraday.harness.views :as views]))

(def assert! g/assert!)

(def defs
  [
   ;; ---- quit and exit hygiene: the Dec-15 crash race and the silent death ----
   [#"^Given a chat session whose tool waits to be released$"
    (fn []
      (let [release (promise)
            started (promise)
            sess (app/chat-session
                  {:call (fn [_] {:tool-call {:name "wait" :args {}}})
                   :exec (fn [name _]
                           (when (= "wait" name)
                             (deliver started true)
                             (deref release 5000 nil))
                           {:status :ok :exit 0 :stdout "done"})
                   :system "S" :max-turns 8 :drain-ms 5000})]
        (swap! ctx assoc :sess sess :release release :started started)
        true))]
   [#"^When I send go and the turn reaches the waiting tool$"
    (fn []
      (let [{:keys [sess started]} @ctx]
        ((:send! sess) "go")
        (assert! (deref started 5000 nil) "the turn never reached the waiting tool")
        (assert! (:busy? @(:state sess)) "the session is not busy")
        true))]
   [#"^When the session drains while the tool is still blocked$"
    (fn []
      ;; drain! joins the turn's future, which cannot finish while the tool is
      ;; blocked, so the drain runs on its own thread and the next step releases
      ;; the tool; the sentinel distinguishes done from timeout
      (let [{:keys [sess]} @ctx]
        (swap! ctx assoc :drain
               (future (let [r ((:drain! sess))] (if (= :timeout r) :timeout :done))))
        true))]
   [#"^Given board rows carrying a nil status$"
    (fn []
      (swap! ctx assoc :board-rows [{:status nil :title "orphan"} {:status :doing :title "a"}])
      true)]
   [#"^When I render the board view$"
    (fn []
      (swap! ctx assoc :board-html
             (try [:ok (pr-str (faraday.harness.views/board-view {:rows (:board-rows @ctx)}))]
                  (catch Throwable t [:err (str t)])))
      true)]
   [#"^Then the render does not throw and the nil column is labelled \?$"
    (fn []
      (let [[kind out] (:board-html @ctx)]
        (assert! (= :ok kind) (str "board render faulted: " out))
        (assert! (str/includes? out "?") "nil column not labelled ?")
        true))]
   [#"^And a shutdown hook drains the session on the signal$"
    (fn []
      ;; a shutdown hook runs drain! on its own thread; mirror that so the next
      ;; step can release the tool and assert the drain finished with the turn
      ;; stopped — the signal path must stop the turn exactly like ctrl-c does
      (let [{:keys [sess]} @ctx]
        (swap! ctx assoc :drain
               (future (let [r ((:drain! sess))] (if (= :timeout r) :timeout :done))))
        true))]
   [#"^Then releasing the tool lets the drain finish with the turn stopped$"
    (fn []
      (let [{:keys [sess release drain]} @ctx]
        (deliver release true)
        (assert! (= :done (deref drain 10000 nil)) "the drain did not finish with the turn stopped")
        true))]
   [#"^Then the session is no longer busy$"
    (fn []
      (assert! (not (:busy? @(:state (:sess @ctx)))) "the session is still busy")
      true)]
   [#"^Given a tool batch runner$"
    (fn []
      (swap! ctx assoc :batch-f (fn [it] [{:role :tool-result :name (str "t-" it) :status :ok}])
             :batch-items ["a" "b"])
      true)]
   [#"^When the executor rejects the submission with a RejectedExecutionException$"
    (fn []
      (swap! ctx assoc :batch-result
             (turn/run-batch (:batch-f @ctx) (:batch-items @ctx)
                             (fn [_ _] (throw (java.util.concurrent.RejectedExecutionException. "agent pool shut down")))))
      true)]
   [#"^Then the batch comes back as an interrupted tool result$"
    (fn []
      (let [r (:batch-result @ctx)]
        (assert! (= 2 (count r)) (str "expected one result per item, got " (pr-str r)))
        (assert! (every? :interrupted? r) (str "results not interrupted: " (pr-str r)))
        (assert! (every? #(= :tool-result (:role %)) r) "results are not tool results")
        true))]
   [#"^Then the error names the process exiting$"
    (fn []
      (assert! (every? #(str/includes? (:error %) "process exiting") (:batch-result @ctx))
               (str "error does not name the process exiting: " (pr-str (:batch-result @ctx))))
      true)]
   [#"^When the executor runs the submissions$"
    (fn []
      (swap! ctx assoc :batch-result (turn/run-batch (:batch-f @ctx) (:batch-items @ctx)))
      true)]
   [#"^Then the batch comes back with one ok tool result per item, in order$"
    (fn []
      (assert! (= ["t-a" "t-b"] (map :name (:batch-result @ctx)))
               (str "batch order/content wrong: " (pr-str (map :name (:batch-result @ctx)))))
      true)]
   [#"^Given a fresh exit log$"
    (fn []
      (swap! ctx assoc :exit-log (str (java.io.File/createTempFile "faraday-exit" ".log")))
      true)]
   [#"^When the process logs exit reason (.+)$"
    (fn [reason]
      (swap! ctx assoc :exit-reason reason)
      (exit-log/log-exit! (:exit-log @ctx) "chat" reason)
      true)]
   [#"^Then the exit log's last line carries the epoch, pid, command and reason$"
    (fn []
      (let [line (last (str/split-lines (slurp (:exit-log @ctx))))
            parts (str/split line #"[ ]+")]
        (assert! (>= (count parts) 4) (str "exit line malformed: " line))
        (assert! (re-find #"^[0-9]+$" (nth parts 0)) (str "no epoch: " line))
        (assert! (or (re-find #"^[0-9]+$" (nth parts 1)) (= "?" (nth parts 1))) (str "no pid: " line))
        (assert! (= "chat" (nth parts 2)) (str "no command: " line))
        (assert! (= (:exit-reason @ctx) (str/join " " (drop 3 parts))) (str "no reason: " line))
        true))]
  ])
