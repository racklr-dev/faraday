;; extracted from faraday.bdd.steps (category split under the
;; module-limit-500-lines epic). Joins steps.clj defs via reduce-into
;; before any-kw widening.
(ns faraday.bdd.sandboxops-steps
  (:require [tbd :as g]
            [faraday.bdd.fakes :refer [ctx install-fake-sandbox! fake-egress boot-boom?]]
            [faraday.bdd.support :refer [parse-long!]]
            [faraday.ensemble :as ensemble]
            [faraday.harness.image :as image]
            [faraday.memo :as memo]
            [jolt.sandbox.status :as sstatus]))

(def assert! g/assert!)

(def defs
  [
   ;; ---- image: snapshot / restore round-trip ----
   [#"^When I snapshot the value (.+)$"
    (fn [v]
      (let [dir (str (System/getProperty "java.io.tmpdir") "/faraday-bdd-snap-" (System/nanoTime))
            val (read-string v)
            path (image/snapshot! dir val)]
        (swap! ctx assoc :snap-path path :snap-val val)
        true))]
   [#"^Then restoring it returns the same value$"
    (fn [] (assert! (= (:snap-val @ctx) (image/restore! (:snap-path @ctx)))
                    "snapshot/restore round-trip changed the value"))]
   ;; ---- ensemble pool lifecycle (fake sandbox, no VM boot) ----
   [#"^Given a fake sandbox pool with max-warm (.+)$"
    (fn [mw] (install-fake-sandbox!)
        (swap! ctx assoc :pool (ensemble/start-pool {:image "alpine:3.20" :max-warm (parse-long! mw)}))
        true)]
   [#"^Given a fake sandbox pool with egress (.+) on ports (.+) and (.+)$"
    (fn [domain p1 p2]
      (install-fake-sandbox!)
      (reset! fake-egress [])
      (swap! ctx assoc :pool (ensemble/start-pool {:image "alpine:3.20"
                                                   :egress {:allow-domains [domain]
                                                            :allow-ports [(parse-long! p1) (parse-long! p2)]}}))
      true)]
   [#"^When I warm the pool$"
    (fn []
      (let [pid (ensemble/acquire (:pool @ctx) {:cache-dir "/c"})]
        (ensemble/warm pid)
        (swap! ctx assoc :worker pid))
      true)]
   [#"^Then the sandbox applied egress (.+) on ports (.+) and (.+)$"
    (fn [domain p1 p2]
      (let [want (set [{:domain domain :port (parse-long! p1)}
                       {:domain domain :port (parse-long! p2)}])
            got (set @fake-egress)]
        (assert! (= want got) (str "egress calls: " (pr-str got)))))]
   ;; ---- sandbox status: warm status surfaces the egress allow-list ----
   [#"^When I build the status map for a warm VM with egress (.+) on ports (.+) and (.+)$"
    (fn [domain p1 p2]
      (swap! ctx assoc :status
             (sstatus/status-map true
                                 {:ip "10.0.0.1" :tap "jolt1"
                                  :egress {:allow-domains [domain]
                                           :allow-ports [(parse-long! p1) (parse-long! p2)]}}))
      true)]
   [#"^Then the status includes the egress allow-list (.+) on ports (.+) and (.+)$"
    (fn [domain p1 p2]
      (assert! (= {:allow-domains [domain] :allow-ports [(parse-long! p1) (parse-long! p2)]}
                  (:egress (:status @ctx)))
               "status did not surface the egress allow-list"))]
   [#"^When I acquire a worker$"
    (fn [] (swap! ctx assoc :worker (ensemble/acquire (:pool @ctx) {:cache-dir "/c"})) true)]
   [#"^When I acquire the pool with the resolved boot options$"
    (fn [] (swap! ctx assoc :worker (ensemble/acquire (:pool @ctx) (:boot @ctx))) true)]
   [#"^When I acquire another worker$"
    (fn [] (swap! ctx assoc :worker2 (ensemble/acquire (:pool @ctx) {:cache-dir "/c"})) true)]
   [#"^Then the workers are distinct$"
    (fn [] (assert! (not= (:worker @ctx) (:worker2 @ctx)) "two acquires returned the same pid"))]
   [#"^Then the pool stats are (.+) busy and (.+) warm$"
    (fn [b w] (assert! (= {:warm (parse-long! w) :total (+ (parse-long! b) (parse-long! w))}
                          (ensemble/stats (:pool @ctx)))
                       (str "stats: " (pr-str (ensemble/stats (:pool @ctx))))))]
   [#"^When I release the worker$"
    (fn [] (ensemble/release (:pool @ctx) (:worker @ctx)) true)]
   [#"^When I re-acquire a worker$"
    (fn [] (swap! ctx assoc :worker3 (ensemble/acquire (:pool @ctx) {:cache-dir "/c"})) true)]
   [#"^Then the re-acquired worker reuses the warm one$"
    (fn [] (assert! (= (:worker @ctx) (:worker3 @ctx)) "did not reuse the warm worker"))]
   [#"^When I exec on the worker$"
    (fn [] (swap! ctx assoc :exec-result (ensemble/exec (:worker @ctx) "echo hi")) true)]
   [#"^Then the exec returns the command output$"
    (fn [] (assert! (= "ran echo hi" (:stdout (:exec-result @ctx)))
                    (str "exec: " (pr-str (:exec-result @ctx)))))]
   [#"^When I make the next boot crash$"
    (fn [] (reset! boot-boom? true) true)]
   [#"^When I make the next boot succeed$"
    (fn [] (reset! boot-boom? false) true)]
   [#"^When I exec on the worker and it crashes$"
    (fn [] (swap! ctx assoc :exec-crashed (try (ensemble/exec (:worker @ctx) "x") false (catch Throwable _ true))) true)]
   [#"^Then the exec crashed$"
    (fn [] (assert! (:exec-crashed @ctx) "exec did not crash the worker"))]
   [#"^Then the fresh worker runs$"
    (fn [] (let [r (ensemble/exec (:worker2 @ctx) "x")]
             (assert! (= "ran x" (:stdout r)) (str "fresh worker: " (pr-str r)))))]
   ;; ---- memo: content-addressed store ----
   [#"^Given a memo at a temporary path$"
    (fn [] (swap! ctx assoc :memo (memo/new-memo {:path (str (System/getProperty "java.io.tmpdir") "/faraday-bdd-memo-" (System/nanoTime))})) true)]
   [#"^When I store the value (.+)$"
    (fn [v] (swap! ctx assoc :memo-val (read-string v)
                          :memo-key (memo/put! (:memo @ctx) (read-string v)))
      true)]
   [#"^When I store it again$"
    (fn [] (swap! ctx assoc :memo-key2 (memo/put! (:memo @ctx) (:memo-val @ctx))) true)]
   [#"^Then storing it again returns the same key$"
    (fn [] (assert! (= (:memo-key @ctx) (:memo-key2 @ctx)) "idempotent put! returned a different key"))]
   [#"^Then the memo holds the value (.+)$"
    (fn [v] (assert! (= (read-string v) (memo/get (:memo @ctx) (:memo-key @ctx)))
                     (str "memo holds " (pr-str (memo/get (:memo @ctx) (:memo-key @ctx))))))]
   [#"^Then the memo contains the key$"
    (fn [] (assert! (memo/contains? (:memo @ctx) (:memo-key @ctx)) "key absent"))]
  ])
