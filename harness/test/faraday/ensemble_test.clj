;; faraday.ensemble hermetic test: the OTP shape over a mocked jolt.sandbox,
;; so it runs with no KVM/libkrun. Proves one warm VM = one gen_server, the
;; pool = a manager gen_server over a :simple-one-for-one supervisor (with LRU
;; reuse + admission), and a crash restarts a child.
(ns faraday.ensemble-test
  (:require [faraday.ensemble :as fe]
            [ensemble.gen-server :as gs]
            [ensemble.supervisor :as sup]
            [ensemble.actor :as act]
            [ensemble.logger :as logger]
            [jolt.sandbox :as sb]
            [clojure.string :as str]))

(do (require (quote jolt.host)) (jolt.host/agent-threads-daemon!))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

(defmacro with-fake-sandbox [& body]
  `(with-redefs [jolt.sandbox/make-sandbox (fn [opts#] {:fake true :opts opts#})
                 jolt.sandbox/warm! (fn [h#] :warm)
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
    ;; warm! must actually boot the VM (handle non-nil), not just acquire the
    ;; lazy worker — so pool-info reads warm immediately, before any exec
    (check "warm! leaves the sandbox warm, not cold" {:warm? true :ip "10.0.0.1" :tap "jolt1"}
           ((:pool-info f)))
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
;; (triggered via a throwing lazy boot in :exec, which runs on the worker's
;; fiber and is not isolated)
(with-fake-sandbox
  (let [boom? (atom false)
        pool (fe/start-pool {:image "alpine:3.20"})]
    (with-redefs [jolt.sandbox/make-sandbox (fn [opts] (if @boom? (throw (ex-info "boot died" {})) {:fake true :opts opts}))]
      (let [s (fe/acquire pool {:cache-dir "/c"})]
        (reset! boom? true)
        (check "a throwing boot crashes the worker" true
               (try (fe/exec s "x") false (catch Exception _ true)))
        (reset! boom? false)
        (Thread/sleep 100)
        (let [s2 (fe/acquire pool {:cache-dir "/c"})]
          (check "a fresh worker runs after the crash" true (some? s2)))))
    (sup/stop! pool)))

;; -- exec error is isolated (returned as exit 1 + stderr), not a crash -------
(with-fake-sandbox
  (let [boom? (atom false)
        pool (fe/start-pool {:image "alpine:3.20"})]
    (with-redefs [jolt.sandbox/exec (fn [h cmd & _]
                                      (if @boom? (throw (ex-info "vm died" {}))
                                                  {:stdout "ok" :stderr "" :exit 0}))]
      (let [s (fe/acquire pool {:cache-dir "/c"})]
        (check "first exec ok" "ok" (:stdout (fe/exec s "x")))
        (reset! boom? true)
        (check "a throwing exec is isolated (exit 1 + stderr)" {:exit 1 :stdout "" :stderr "vm died"}
               (fe/exec s "x"))
        (reset! boom? false)
        (check "the same worker still serves after an exec error" "ok" (:stdout (fe/exec s "x")))))
    (sup/stop! pool)))

;; -- regression: the image a boot actually gets -------------------------------
;; The chat drop-in wires sandbox-exec-factory with NO :image; the boot used
;; to reach the registry as /v2/library//manifests/latest (an empty ref parses
;; to repo "library/"), failing as an opaque 401 "registry GET failed" that
;; killed the worker mid-turn.

(check "no image anywhere falls back to the default"
       "alpine:3.20" (:image (fe/request->boot-opts {} {})))
(check "a blank request image does NOT override the pool image"
       "alpine:3.21"
       (:image (fe/request->boot-opts {:image "alpine:3.21"} {:image ""})))
(check "a real request image wins over the pool image"
       "alpine:3.22"
       (:image (fe/request->boot-opts {:image "alpine:3.21"} {:image "alpine:3.22"})))

(with-fake-sandbox
  (let [opts* (atom nil)]
    (with-redefs [jolt.sandbox/make-sandbox (fn [opts] (reset! opts* opts) {:fake true :opts opts})]
      (let [f (fe/sandbox-exec-factory {:workspace "/w"})]
        (check "the chat drop-in (no :image) execs fine"
               :ok (:status ((:exec f) "run_shell" {:argv ["ls"]})))
        (check "the chat drop-in (no :image) boots the default image"
               "alpine:3.20" (:image @opts*))
        (check "the chat drop-in (no :project-dir) defaults it to cwd"
               (System/getProperty "user.dir") (:project-dir @opts*))
        ((:close f)))))
  (let [f (fe/sandbox-exec-factory {:image ""})]
    (check "a blank-string pool image still boots the default"
           nil ((:warm! f)))
    ((:close f))))

;; -- regression: a crashed worker's dead pid must not leak a busy slot -------
;; The supervisor restarts a crashed worker under a NEW pid; the old pid sat
;; in the pool's :busy forever, so a max-warm-1 pool went pool-full after one
;; crash and never served again.

(with-fake-sandbox
  (let [boom? (atom false)
        pool (fe/start-pool {:image "alpine:3.20" :max-warm 1})]
    (with-redefs [jolt.sandbox/make-sandbox (fn [opts] (if @boom? (throw (ex-info "boot died" {})) {:fake true :opts opts}))]
      (let [s (fe/acquire pool {:cache-dir "/c"})]
        (reset! boom? true)
        (check "a throwing boot crashes the worker" true
               (try (fe/exec s "x") false (catch Exception _ true)))
        (reset! boom? false)
        (Thread/sleep 100)
        (let [s2 (fe/acquire pool {:cache-dir "/c"})]
          (check "a dead busy pid is pruned — the pool still acquires"
                 true (some? s2)))))
    (sup/stop! pool)))

;; -- runtime reports go to a log file, not stderr ---------------------------
(let [p (str (System/getProperty "java.io.tmpdir") "/ens-report-" (System/nanoTime) ".log")]
  (fe/install-report-handler! p)
  (logger/report! {:level :error :kind :gen-server-terminate :server :s :reason "boom"})
  (check "a runtime report lands in the log file" true
         (and (.exists (java.io.File. p))
              (str/includes? (slurp p) "gen-server-terminate")
              (str/includes? (slurp p) "boom")))
  (check "the handler returns its path" p (fe/install-report-handler! p)))

;; -- :reconfigure!: a new allocation means a new VM, and the old one is stopped --
;; libkrun sets RAM at boot and has no resize, so reconfigure terminates the held
;; sandbox (release would only warm it, leaving the guest holding its RAM) and
;; acquires against the pool with the new boot opts.
(let [closed (atom [])]
  (with-redefs [jolt.sandbox/make-sandbox (fn [opts] {:fake true :opts opts})
                jolt.sandbox/warm! (fn [h] :warm)
                jolt.sandbox/exec (fn [h cmd & _] {:stdout "" :stderr "" :exit 0})
                jolt.sandbox/status (fn [h] {:warm? true
                                             :memory-mib (get-in h [:opts :memory-mib])})
                jolt.sandbox/add-egress! (fn [h req] req)
                jolt.sandbox/close! (fn [h] (swap! closed conj h) :closed)]
    (let [f (fe/sandbox-exec-factory {:image "alpine:3.20"})]
      ((:warm! f))
      (check "the first sandbox carries no memory of its own"
             nil (:memory-mib ((:sandbox-status f))))
      (check "a non-integer memory ask is refused, and boots nothing"
             false (:ok ((:reconfigure! f) {:memory-mib "two gig"})))
      (let [r ((:reconfigure! f) {:memory-mib 2048})]
        (check "a reconfigure reports success" true (:ok r))
        (check "the new VM boots at the asked-for size" 2048 (get-in r [:status :memory-mib]))
        (check "the old sandbox was stopped, not merely released" 1 (count @closed))
        (check "a later exec rides the new sandbox"
               "" (:stdout ((:exec f) "run_shell" {:argv ["true"]}))))
      (let [r ((:reconfigure! f) {:memory-mib 4096})]
        (check "a second reconfigure stacks on the first" 4096 (get-in r [:status :memory-mib]))
        (check "and stops the previous one too" 2 (count @closed)))))
  ;; the pool is left running by the factory's close only when the caller closes it
  )

(println "ALL ENSEMBLE TESTS PASSED")
