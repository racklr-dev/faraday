;; extracted from faraday.bdd.steps (category split under the
;; module-limit-500-lines epic). Joins steps.clj defs via reduce-into
;; before any-kw widening.
(ns faraday.bdd.thread-steps
  (:require [tbd :as g]
            [faraday.bdd.fakes :refer [ctx with-thread-fakes thr-acquires thr-handles thr-hibernates thr-restores thr-execs thr-next-id]]
            [faraday.bdd.support :refer [parse-long!]]
            [clojure.string :as str]
            [faraday.thread :as thread]))

(def assert! g/assert!)

(def defs
  [
   ;; ---- thread: thread-keyed sandbox + repo store (faked ensemble) ----
   [#"^Given a thread store over a fake pool$"
    (fn []
      (reset! thr-acquires []) (reset! thr-handles {}) (reset! thr-hibernates {})
      (reset! thr-restores []) (reset! thr-execs []) (reset! thr-next-id 0)
      (swap! ctx assoc
             :store (thread/new-store {:pool ::pool
                                       :pool-opts {:image "img" :cache-dir "/tmp/cache"}
                                       :repo-root (str (System/getProperty "java.io.tmpdir") "/faraday-bdd-thr-" (System/nanoTime))})
             :req {:v 1 :request-id "r1" :image "img" :argv ["echo" "hi"]
                   :repo {:mode "direct" :host-path "/srv/repos/demo"}})
      true)]
   [#"^When thread (.+) execs$"
    (fn [tid]
      (with-thread-fakes #(swap! ctx assoc :exec-result (thread/exec! (:store @ctx) tid (:req @ctx))))
      true)]
   [#"^When thread (.+) execs without a repo$"
    (fn [tid]
      (with-thread-fakes #(swap! ctx assoc :exec-result (thread/exec! (:store @ctx) tid (assoc (:req @ctx) :repo nil))))
      true)]
   [#"^Then the exec returns exit (.+)$"
    (fn [n] (assert! (= (parse-long! n) (:exit (:exec-result @ctx))) "exec exit mismatch"))]
   [#"^Then the pool acquired (.+) sandbox(?:es)?$"
    (fn [n] (assert! (= (parse-long! n) (count @thr-acquires)) (str "acquired " (count @thr-acquires))))]
   [#"^Then the repo mounts at (.+) under tag (.+)$"
    (fn [path tag]
      (assert! (and (= path (get-in (last @thr-acquires) [:mounts 0 :host]))
                    (= tag (get-in (last @thr-acquires) [:mounts 0 :tag])))
               "mount host/tag mismatch"))]
   [#"^Then the last sandbox has no repo mount$"
    (fn [] (assert! (nil? (get-in (last @thr-acquires) [:mounts 0 :host])) "unexpected repo mount"))]
   [#"^Then the exec ran in the repo working directory$"
    (fn [] (assert! (str/starts-with? (last @thr-execs) "cd /mnt/repo && ") "exec not in repo cwd"))]
   [#"^When thread (.+) yields$"
    (fn [tid] (with-thread-fakes #(swap! ctx assoc :snap (thread/yield! (:store @ctx) tid))) true)]
   [#"^Then the yield returned a snapshot reference$"
    (fn [] (assert! (str/starts-with? (:snap @ctx) "snap_") "yield did not return a snap_ ref"))]
   [#"^When thread (.+) resumes$"
    (fn [tid] (with-thread-fakes #(swap! ctx assoc :resume (thread/resume! (:store @ctx) tid))) true)]
   [#"^Then the store has (.+) live and (.+) hibernated$"
    (fn [live hib]
      (let [s (thread/stats (:store @ctx))]
        (assert! (= (parse-long! live) (:live s)) (str "live: " (pr-str s)))
        (assert! (= (parse-long! hib) (:hibernated s)) (str "hibernated: " (pr-str s)))))]
   [#"^When the rap hook runs for thread (.+)$"
    (fn [tid]
      (with-thread-fakes #(swap! ctx assoc :rap ((thread/rap-hook (:store @ctx)) {:thread-id tid :v 1 :request-id "r4" :image "img" :argv ["true"]})))
      true)]
   [#"^Then the rap hook reports (.+)$"
    (fn [status] (assert! (= (keyword status) (:status (:rap @ctx))) (str "rap status: " (pr-str (:rap @ctx)))))]
   [#"^When thread (.+) is closed$"
    (fn [tid] (with-thread-fakes #(thread/close-thread! (:store @ctx) tid)) true)]
   [#"^Then thread (.+) is forgotten$"
    (fn [tid] (assert! (nil? (get-in @(:state (:store @ctx)) [:threads tid])) (str tid " still held")))]
   [#"^Then thread (.+) is still held$"
    (fn [tid] (assert! (some? (get-in @(:state (:store @ctx)) [:threads tid])) (str tid " was forgotten")))]
  ])
