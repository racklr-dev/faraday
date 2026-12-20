;; extracted from faraday.bdd.steps (category split under the
;; module-limit-500-lines epic). Joins steps.clj defs via reduce-into
;; before any-kw widening.
(ns faraday.bdd.coreops-steps
  (:require [tbd :as g]
            [faraday.bdd.fakes :refer [ctx]]
            [faraday.bdd.support :refer [parse-long!]]
            [faraday.contracts :as contracts]
            [faraday.harness.exec :as exec]
            [faraday.harness.guard :as guard]
            [faraday.harness :as h]
            [faraday.ledger :as ledger]
            [faraday.memo :as memo]
            [faraday.memory :as memory]
            [faraday.calculus.prune :as prune]
            [db.sqlite :as sql]
            [clojure.string :as str]
            [faraday.calculus.summary :as summary]))

(def assert! g/assert!)

(def defs
  [
   ;; ---- calculus: summary budget, compression schema, prune ----
   [#"^When I compute the summary budget for (.+) tokens$"
    (fn [t] (swap! ctx assoc :budget (summary/summary-budget (parse-long! t))) true)]
   [#"^Then the budget is (.+)$"
    (fn [b] (assert! (= (parse-long! b) (:budget @ctx))
                     (str "budget is " (:budget @ctx) " not " b)))]
   [#"^Then the compression schema has (.+) sections$"
    (fn [n] (assert! (= (parse-long! n) (count summary/compression-sections))
                     (str "schema has " (count summary/compression-sections) " sections")))]
   [#"^When I build the summary prompt$"
    (fn [] (swap! ctx assoc :prompt (summary/build-summary-prompt "turns" 100 "the focus")) true)]
   [#"^Then the prompt names the (.+) section$"
    (fn [s] (assert! (str/includes? (:prompt @ctx) s)
                     (str "prompt missing " s)))]
   [#"^When I prune a read of (.+) chars with threshold (.+)$"
    (fn [n thr]
      (swap! ctx assoc :pruned (prune/prune-tool-output "read_file" (apply str (repeat (parse-long! n) "x"))
                                                      :threshold (parse-long! thr)))
      true)]
   [#"^Then the pruned output is a one-line summary$"
    (fn [] (assert! (str/includes? (:pruned @ctx) "[read]")
                    (str "not summarized: " (:pruned @ctx))))]
   [#"^Then the pruned output is unchanged$"
    (fn [] (assert! (not (str/includes? (:pruned @ctx) "[read]"))
                    "short output was pruned"))]
   ;; ---- ledger: durable transcript (append / dedupe / history) ----
   [#"^Given a ledger at a temporary path$"
    (fn [] (swap! ctx assoc
                  :ledger (ledger/new-ledger {:path (str (System/getProperty "java.io.tmpdir")
                                                         "/faraday-bdd-ledger-" (System/nanoTime) ".db")})
                  :thread "t1" :msg-id "m1")
      true)]
   [#"^When I append a message$"
    (fn [] (swap! ctx assoc :append
                  (ledger/append! (:ledger @ctx)
                                  {:thread-id (:thread @ctx) :msg-id (:msg-id @ctx)
                                   :role :user :content "hello"}))
      true)]
   [#"^When I append the same message again$"
    (fn [] (swap! ctx assoc :reappend
                  (ledger/append! (:ledger @ctx)
                                  {:thread-id (:thread @ctx) :msg-id (:msg-id @ctx)
                                   :role :user :content "hello"}))
      true)]
   [#"^Then the message is assigned a sequence$"
    (fn [] (assert! (number? (:seq (:append @ctx))) "append returned no :seq"))]
   [#"^Then the second append is deduped$"
    (fn [] (assert! (:deduped? (:reappend @ctx)) "second append was not deduped"))]
   [#"^Then the history has (.+) entries$"
    (fn [n] (assert! (= (parse-long! n) (count (ledger/history (:ledger @ctx) (:thread @ctx))))
                     (str "history has " (count (ledger/history (:ledger @ctx) (:thread @ctx))) " entries")))]
   [#"^Then the history preserves the message content$"
    (fn [] (assert! (= "hello" (:content (first (ledger/history (:ledger @ctx) (:thread @ctx)))))
                    "content lost in round-trip"))]
   ;; ---- contracts: SPEC.md shapes decode/refuse ----
   [#"^Given a valid sandbox request$"
    (fn [] (swap! ctx assoc :req {:v 1 :request-id "r1" :image "alpine:3.20" :argv ["echo" "ok"]}) true)]
   [#"^Given a sandbox request missing its argv$"
    (fn [] (swap! ctx assoc :req {:v 1 :request-id "r1" :image "alpine:3.20"}) true)]
   [#"^Then the request is valid$"
    (fn [] (assert! (contracts/valid? :sandbox-request (:req @ctx)) "valid request rejected"))]
   [#"^Then the request is invalid$"
    (fn [] (assert! (not (contracts/valid? :sandbox-request (:req @ctx))) "invalid request accepted"))]
   [#"^When I decode the request$"
    (fn [] (swap! ctx assoc :decoded (contracts/decode :sandbox-request (:req @ctx))) true)]
   [#"^Then it is a refusal naming (.+)$"
    (fn [path]
      (assert! (and (contracts/refusal? (:decoded @ctx))
                    (= (read-string path) (:path (:decoded @ctx))))
               (str "refusal mismatch: " (pr-str (:decoded @ctx)))))]
   ;; ---- exec: dump-guard + mutating-shell classification ----
   [#"^When the host executes (.+)$"
    (fn [argv-str] (swap! ctx assoc :host (exec/host-exec "run_shell" {:argv (read-string argv-str)})) true)]
   [#"^Then it is refused with a whole-file warning$"
    (fn [] (assert! (str/includes? (str (:error (:host @ctx))) "floods the context")
                    (str "dump-guard did not fire: " (pr-str (:host @ctx)))))]
   [#"^Then the command (.+) is (read-only|mutating)$"
    (fn [argv-str kind]
      (let [want (= "mutating" kind)
            got (guard/mutating-shell? (read-string argv-str))]
        (assert! (= want got) (str "classification for " argv-str " is " (pr-str got)))))]
   ;; ---- memory: two-tier facts (cells) ----
   [#"^Given a memory at a temporary path$"
    (fn []
      (let [base (str (System/getProperty "java.io.tmpdir") "/faraday-bdd-mem-" (System/nanoTime))
            l (ledger/new-ledger {:path (str base "-ledger.db")})
            m (memo/new-memo {:path (str base "-memo")})
            mem (memory/new-memory {:path (str base "-idx.db") :ledger l :memo m})]
        (swap! ctx assoc :mem mem :mem-thread "t1")
        true))]
   [#"^When I note (.+) as (.+)$"
    (fn [value key] (memory/note! (:mem @ctx) (:mem-thread @ctx) (keyword key) value) true)]
   [#"^Then the salient facts include (.+) as (.+)$"
    (fn [key value]
      (assert! (= value (get (memory/salient (:mem @ctx) (:mem-thread @ctx)) (keyword key)))
               (str "salient facts: " (pr-str (memory/salient (:mem @ctx) (:mem-thread @ctx))))))]
   [#"^When I demote (.+)$"
    (fn [key] (memory/demote! (:mem @ctx) (:mem-thread @ctx) (keyword key)) true)]
   [#"^Then the salient facts no longer include (.+)$"
    (fn [key]
      (assert! (not (contains? (memory/salient (:mem @ctx) (:mem-thread @ctx)) (keyword key)))
               (str "still salient: " (pr-str (memory/salient (:mem @ctx) (:mem-thread @ctx))))))]
   [#"^When I promote (.+)$"
    (fn [key] (memory/promote! (:mem @ctx) (:mem-thread @ctx) (keyword key)) true)]
   ;; ---- taskboard (the chat's board tools) ----
   [#"^Given a taskboard at a temporary path$"
    (fn []
      (let [hd (h/new-harness {:path (str (System/getProperty "java.io.tmpdir") "/faraday-bdd-harness-" (System/nanoTime) ".db")})
            proj (h/project-add! hd {:root-path "/tmp/faraday-bdd-proj" :name "bdd" :default-manifest "{}"})]
        (swap! ctx assoc :hd hd :project-id (:id proj))
        true))]
   [#"^When I add a task titled (.+)$"
    (fn [title] (swap! ctx assoc :task (h/task-add! (:hd @ctx) {:project-id (:project-id @ctx) :title title})) true)]
   [#"^Then the board lists (.+) task$"
    (fn [n] (assert! (= (parse-long! n) (count (h/task-list (:hd @ctx) (:project-id @ctx))))
                     (str "board has " (count (h/task-list (:hd @ctx) (:project-id @ctx))) " tasks")))]
   [#"^When I mark the task (.+)$"
    (fn [status] (h/task-set-status! (:hd @ctx) (:id (:task @ctx)) status) true)]
   [#"^Then the task status is (.+)$"
    (fn [status] (assert! (= status (:status (h/task (:hd @ctx) (:id (:task @ctx)))))
                          (str "task status is " (:status (h/task (:hd @ctx) (:id (:task @ctx)))))))]
   [#"^When I age the task (\d+) days$"
    (fn [days]
      (let [old (-> (java.time.Instant/now) (.minus (java.time.Duration/ofDays (parse-long! days))) .toString)]
        (sql/query (get-in @ctx [:hd :conn]) "update tasks set updated_at = ? where id = ?" [old (:id (:task @ctx))])
        true))]
   [#"^When I migrate stale tasks$"
    (fn [] (h/migrate-stale-tasks! (:hd @ctx) (:project-id @ctx) 14) true)]
  ])
