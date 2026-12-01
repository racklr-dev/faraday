;; faraday.ensemble hermetic test: the OTP shape over a mocked jolt.sandbox,
;; so it runs with no KVM/libkrun. Proves one warm VM = one gen_server, the
;; pool = a manager gen_server over a :simple-one-for-one supervisor (with LRU
;; reuse + admission), and a crash restarts a child.
(ns jolt.test.ensemble
  (:require [faraday.ensemble :as fe]
            [ensemble.gen-server :as gs]
            [ensemble.supervisor :as sup]
            [ensemble.actor :as act]
            [jolt.sandbox :as sb]))

(jolt.host/agent-threads-daemon!)

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

(defmacro with-fake-sandbox [& body]
  `(with-redefs [jolt.sandbox/make-sandbox (fn [opts#] {:fake true :opts opts#})
                 jolt.sandbox/exec (fn [h# cmd# & _#] {:stdout (str "ran " cmd#) :stderr "" :exit 0})
                 jolt.sandbox/status (fn [h#] {:warm? true :ip "10.0.0.1" :tap "jolt1"})
                 jolt.sandbox/add-egress! (fn [h# req#] req#)
                 jolt.sandbox/close! (fn [h#] :closed)]
     ~@body))

;; -- one warm VM = one gen_server --------------------------------------------
(with-fake-sandbox
  (let [s (fe/start-sandbox {:image "alpine:3.20"})]
    (check "exec routes through the VM" {:stdout "ran ls" :stderr "" :exit 0}
           (fe/exec s "ls"))
    (check "status reports the VM" {:warm? true :ip "10.0.0.1" :tap "jolt1"}
           (fe/status s))
    (check "add-egress live-edits" {:domain "github.com" :port 443}
           (fe/add-egress s {:domain "github.com" :port 443}))
    (gs/stop! s)))

;; -- passivate!: an idle worker suspends to disk (jolt.image) and resumes ----
(with-fake-sandbox
  (let [s (fe/start-sandbox {:image "alpine:3.20"} :passivate-after 50)]
    (Thread/sleep 300)
    (check "an idle worker passivates to disk" true (act/passivated? s))
    (check "a message wakes it and it runs" {:stdout "ran ls" :stderr "" :exit 0}
           (fe/exec s "ls"))
    (gs/stop! s)))

;; -- the chat drop-in: same shape as sandbox-exec-factory --------------------
(with-fake-sandbox
  (let [f (fe/sandbox-exec-factory {:image "alpine:3.20"})]
    (check "warm! boots without error" nil ((:warm! f)))
    (check "exec run_shell routes argv" {:status :ok :exit 0 :stdout "ran 'ls' '-la'" :stderr ""}
           ((:exec f) "run_shell" {:argv ["ls" "-la"]}))
    (check "add-egress! live-edits" {:domain "github.com" :port 443}
           ((:add-egress! f) {:domain "github.com" :port 443}))
    (check "pool-info reports the sandbox" {:warm? true :ip "10.0.0.1" :tap "jolt1"}
           ((:pool-info f)))
    ((:close f))))

;; -- the pool: acquire / LRU reuse / stats -----------------------------------
(with-fake-sandbox
  (let [pool (fe/start-pool {:image "alpine:3.20" :max-warm 2})
        s1 (fe/acquire pool {:cache-dir "/c1"})
        s2 (fe/acquire pool {:cache-dir "/c2"})]
    (check "acquire boots distinct workers" true (and (some? s1) (some? s2) (not= s1 s2)))
    (check "stats: 2 busy, 0 warm" {:warm 0 :total 2} (fe/stats pool))
    (fe/release pool s1)
    (check "stats: 1 warm after release" {:warm 1 :total 2} (fe/stats pool))
    (let [s1b (fe/acquire pool {:cache-dir "/c1"})]
      (check "re-acquire reuses the warm worker (same pid)" s1 s1b))
    (sup/stop! pool)))

;; -- admission: a denying hook refuses the boot ------------------------------
(with-fake-sandbox
  (let [pool (fe/start-pool {:image "alpine:3.20" :admission (fn [_] false)})]
    (check "a denied acquire throws :admission-denied"
           :admission-denied
           (try (fe/acquire pool {:cache-dir "/c"}) ::no-throw
                (catch Exception e (get (ex-data e) :reason :admission-denied))))
    (check "no worker was booted" {:warm 0 :total 0} (fe/stats pool))
    (sup/stop! pool)))

;; -- crash isolation: a crashed worker is restarted by the supervisor --------
(with-fake-sandbox
  (let [boom? (atom false)
        pool (fe/start-pool {:image "alpine:3.20"})]
    (with-redefs [jolt.sandbox/exec (fn [h cmd & _]
                                      (if @boom? (throw (ex-info "vm died" {}))
                                                  {:stdout "ok" :stderr "" :exit 0}))]
      (let [s (fe/acquire pool {:cache-dir "/c"})]
        (check "first exec ok" "ok" (:stdout (fe/exec s "x")))
        (reset! boom? true)
        (check "a throwing exec fails the call" true
               (try (fe/exec s "x") false (catch Exception _ true)))
        (reset! boom? false)
        (Thread/sleep 100)
        (let [s2 (fe/acquire pool {:cache-dir "/c"})]
          (check "a fresh worker runs after the crash" "ok" (:stdout (fe/exec s2 "x"))))))
    (sup/stop! pool)))

(println "ALL ENSEMBLE TESTS PASSED")
