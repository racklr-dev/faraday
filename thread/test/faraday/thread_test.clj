;; faraday-thread spec proof: thread-keyed sandbox + repo store, driven as
;; clojure.test deftests over a faked faraday.ensemble (no KVM/libkrun). The
;; vars are named by spec/thread.feature via @covered-by-test.
;; Run: cd faraday-thread && jolt run test/faraday/thread_test.clj
(ns faraday.thread-test
  (:require [faraday.thread :as thread]
            [faraday.ensemble :as fe]
            [clojure.string :as str]
            [clojure.test :refer [deftest is use-fixtures]]))

(def acquires (atom []))
(def handles (atom {}))
(def hibernates (atom {}))
(def restores (atom []))
(def execs (atom []))
(def next-id (atom 0))

(defn- fake-acquire [_ boot-opts]
  (let [id (str "h" (swap! next-id inc))]
    (swap! acquires conj boot-opts)
    (swap! handles assoc id id)
    id))

(defn- fake-release [_ pid] :released)

(defn- fake-hibernate [_ pid]
  (let [snap (str "snap_" pid)]
    (swap! hibernates assoc snap pid)
    snap))

(defn- fake-restore [_ snap]
  (swap! restores conj snap)
  (get @hibernates snap))

(defn- fake-exec [_ cmd & _]
  (swap! execs conj cmd)
  {:exit 0 :stdout "ok" :stderr ""})

(defn- fresh-store []
  (thread/new-store {:pool ::pool
                     :pool-opts {:image "img" :cache-dir "/tmp/cache"}
                     :repo-root (str (System/getProperty "java.io.tmpdir")
                                     "/thr-test-" (System/nanoTime))}))

(use-fixtures :each
  (fn [f]
    (reset! acquires []) (reset! handles {}) (reset! hibernates {})
    (reset! restores []) (reset! execs []) (reset! next-id 0)
    (with-redefs [fe/acquire fake-acquire
                  fe/release fake-release
                  fe/hibernate fake-hibernate
                  fe/restore fake-restore
                  fe/exec fake-exec]
      (f))))

(def req
  {:v 1 :request-id "r1" :image "img" :argv ["echo" "hi"]
   :repo {:mode "direct" :host-path "/srv/repos/demo"}})

(deftest new-store-requires-pool-and-root
  (is (thrown-with-msg? Exception #"new-store requires a :pool"
        (thread/new-store {:repo-root "/tmp/x"})))
  (is (thrown-with-msg? Exception #"repo-root must be a non-empty string"
        (thread/new-store {:pool ::pool :repo-root ""}))))

(deftest exec-runs-argv-in-repo-cwd
  (let [store (fresh-store)
        r (thread/exec! store "thr-a" req)]
    (is (= 0 (:exit r)))
    (is (= 1 (count @acquires)))
    (is (= "/srv/repos/demo" (get-in (last @acquires) [:mounts 0 :host])))
    (is (= "repo" (get-in (last @acquires) [:mounts 0 :tag])))
    (is (str/starts-with? (last @execs) "cd /mnt/repo && "))))

(deftest same-thread-reuses-sandbox
  (let [store (fresh-store)]
    (thread/exec! store "thr-a" req)
    (thread/exec! store "thr-a" (assoc req :request-id "r2"))
    (is (= 1 (count @acquires)))))

(deftest different-thread-acquires-fresh
  (let [store (fresh-store)]
    (thread/exec! store "thr-a" req)
    (thread/exec! store "thr-b" (assoc req :request-id "r3" :repo nil))
    (is (= 2 (count @acquires)))
    (is (nil? (get-in (last @acquires) [:mounts 0 :host])))))

(deftest yield-and-resume-round-trip
  (let [store (fresh-store)]
    (thread/exec! store "thr-a" req)
    (let [snap (thread/yield! store "thr-a")]
      (is (str/starts-with? snap "snap_"))
      (is (= 1 (:hibernated (thread/stats store))))
      (let [h (thread/resume! store "thr-a")]
        (is (= "h1" h))
        (is (= 1 (:live (thread/stats store))))
        (is (= 0 (:hibernated (thread/stats store))))))))

(deftest rap-hook-executes-on-thread
  (let [store (fresh-store)]
    (thread/exec! store "thr-a" req)
    (let [out ((thread/rap-hook store)
               {:thread-id "thr-a" :v 1 :request-id "r4" :image "img" :argv ["true"]})]
      (is (= :ok (:status out)))
      (is (= "ok" (:stdout out))))))

(deftest close-thread-forgets-entry
  (let [store (fresh-store)]
    (thread/exec! store "thr-a" req)
    (thread/exec! store "thr-b" (assoc req :request-id "r3" :repo nil))
    (thread/close-thread! store "thr-a")
    (is (nil? (get-in @(:state store) [:threads "thr-a"])))
    (is (= 1 (count (get-in @(:state store) [:threads]))))))
