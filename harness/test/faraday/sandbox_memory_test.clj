;; faraday-harness sandbox-memory: the agent's knob for the guest's RAM. Hermetic:
;; a fake factory records the reconfigure instead of booting a VM, and the bounds
;; come from a settings file, so nothing here needs KVM or libkrun.
;; Run: cd harness && jolt run test/faraday/sandbox_memory_test.clj
(ns faraday.sandbox-memory-test
  (:require [faraday.harness.sandbox-memory :as sm]
            [faraday.harness.config :as config]
            [clojure.data.json :as json]
            [clojure.string :as str]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

(def nf "/nonexistent-faraday-settings")

(defn loadc [m]
  (let [f (str (System/getProperty "java.io.tmpdir") "/sm-" (System/nanoTime) ".json")]
    (spit f (json/write-str m))
    (config/load-config {:settings-file f :auth-file nf})))

;; -- what the agent is told ---------------------------------------------------
(check "with nothing configured the stack default is stated"
       true (str/includes? (sm/describe {}) "512"))
(check "the description names the tool that changes it"
       true (str/includes? (sm/describe {:memory-mib 2048}) "sandbox_memory"))
(check "a configured allocation is named with its knob"
       true (str/includes? (sm/describe {:memory-mib 2048}) "2048"))

;; -- the fake factory ---------------------------------------------------------
(defn fake-factory
  "A factory whose :reconfigure! records what it was asked for instead of
  booting a VM. {:asked atom, :factory map}."
  [& {:keys [fail?]}]
  (let [asked (atom [])]
    {:asked asked
     :factory {:reconfigure! (fn [opts]
                               (swap! asked conj opts)
                               (if fail?
                                 {:ok false
                                  :error "reconfigure failed, sandbox is cold: boot refused"}
                                 {:ok true :memory-mib (:memory-mib opts)
                                  :status {:warm? true}}))}}))

;; -- setting it ---------------------------------------------------------------
(let [cfg (loadc {:sandbox {}})
      ff (fake-factory)
      f (:factory ff)]
  (check "no memory-mib reports rather than re-boots"
         :ok (:status (sm/set! cfg f {})))
  (check "and reaches the pool for nothing" 0 (count @(:asked ff)))
  (let [r (sm/set! cfg f {:memory-mib 2048})]
    (check "a good ask re-boots" :ok (:status r))
    (check "the pool was asked for exactly that" [{:memory-mib 2048}] @(:asked ff))
    (check "the message says the new size" true (str/includes? (:stdout r) "2048"))
    (check "and the size it replaced" true (str/includes? (:stdout r) "512"))))

;; -- refusals -----------------------------------------------------------------
(let [cfg (loadc {:sandbox {}})
      ff (fake-factory)
      f (:factory ff)]
  (check "a number below the floor is refused"
         :error (:status (sm/set! cfg f {:memory-mib 64})))
  (check "the refusal names the setting"
         true (str/includes? (:error (sm/set! cfg f {:memory-mib 64})) "sandbox.memory_mib"))
  (check "a number over the ceiling is refused"
         :error (:status (sm/set! cfg f {:memory-mib 99999})))
  (check "and names the knob that raises it"
         true (str/includes? (:error (sm/set! cfg f {:memory-mib 99999})) "max_memory_mib"))
  (check "a non-integer is refused"
         :error (:status (sm/set! cfg f {:memory-mib "two gig"})))
  (check "a refused ask never reaches the pool" 0 (count @(:asked ff))))

;; -- a raised ceiling ---------------------------------------------------------
(let [cfg (loadc {:sandbox {:memory_mib 12000 :max_memory_mib 16384}})
      ff (fake-factory)]
  (check "an operator-raised ceiling admits a bigger guest"
         :ok (:status (sm/set! cfg (:factory ff) {:memory-mib 12000}))))

;; -- a failed re-boot ---------------------------------------------------------
(let [cfg (loadc {:sandbox {}})
      ff (fake-factory :fail? true)
      r (sm/set! cfg (:factory ff) {:memory-mib 4096})]
  (check "a failed re-boot is an error, not a silent downgrade" :error (:status r))
  (check "and says the sandbox is cold" true (str/includes? (:error r) "cold")))

(println "ALL SANDBOX-MEMORY TESTS PASSED")
