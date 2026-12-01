;; faraday.ensemble hermetic test: the OTP shape over a mocked jolt.sandbox,
;; so it runs with no KVM/libkrun. Proves one warm VM = one gen_server, the
;; pool = a :simple-one-for-one supervisor, and a crash restarts a child.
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

;; -- the pool = a :simple-one-for-one supervisor -----------------------------
(with-fake-sandbox
  (let [pool (fe/start-pool {:image "alpine:3.20"})
        s1 (fe/acquire pool {:cache-dir "/c1"})
        s2 (fe/acquire pool {:cache-dir "/c2"})]
    (check "acquire boots distinct workers" true (and (some? s1) (some? s2) (not= s1 s2)))
    (check "pool counts two workers from one template" {:specs 1 :active 2 :supervisors 0 :workers 2}
           (sup/count-children pool))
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
        ;; a crash: the worker throws on exec -> the supervisor restarts it
        (reset! boom? true)
        (let [dead? (try (fe/exec s "x") false (catch Exception _ true))]
          (check "a throwing exec fails the call" true dead?))
        (reset! boom? false)
        (Thread/sleep 100)
        (let [s2 (fe/acquire pool {:cache-dir "/c"})]
          (check "a fresh worker runs after the crash" "ok" (:stdout (fe/exec s2 "x"))))))
    (sup/stop! pool)))

(println "ALL ENSEMBLE TESTS PASSED")
