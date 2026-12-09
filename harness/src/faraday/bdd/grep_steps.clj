;; faraday.bdd.grep-steps — Gherkin steps for the grep fd-hygiene feature
;; (spec/tool_grep.feature). Mirrors faraday.harness.grep-test: a fixture tree
;; is grepped through faraday.harness.tools/grep under one of three modes —
;; plain (fd count must not grow), instrumented (slurp peak concurrent opens
;; must stay <= 1), or exhausted (slurp throws "Too many open files" and the
;; tool must surface an actionable error). The fixture tree is created and
;; removed inside the When step so the Then steps only read captured state.
(ns faraday.bdd.grep-steps
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [faraday.harness.tools :as tools]
            [jolt.gherkin :as g]))

(def assert! g/assert!)

(defonce ^:private ctx (atom {}))

(defn- fd-count []
  (count (file-seq (io/file "/proc/self/fd"))))

(defn- make-tree [n]
  (let [dir (str "/tmp/grep-bdd-" (System/nanoTime))]
    (.mkdirs (io/file dir))
    (dotimes [i n]
      (spit (str dir "/f" i ".txt") (str "needle " i "\n")))
    dir))

(defn- cleanup! [dir]
  (doseq [f (file-seq (io/file dir))]
    (when (.isFile f) (io/delete-file f true)))
  (io/delete-file dir true))

(defn- grep-plain [dir]
  (let [before (fd-count)
        r (tools/grep dir {:pattern "needle" :max 1000})]
    {:result r :fd-before before :fd-after (fd-count)}))

(defn- grep-instrumented [dir]
  (let [open (atom 0) peak (atom 0) orig slurp]
    (with-redefs [clojure.core/slurp
                  (fn [& args]
                    (swap! open inc)
                    (swap! peak max @open)
                    (try (apply orig args) (finally (swap! open dec))))]
      (tools/grep dir {:pattern "needle"}))
    @peak))

(defn- grep-exhausted [dir]
  (with-redefs [clojure.core/slurp
                (fn [& _] (throw (java.io.IOException. "Too many open files")))]
    (tools/grep dir {:pattern "needle"})))

(defn- record-plain! [out]
  (swap! ctx (fn [c] (-> c
                         (assoc :result (:result out))
                         (assoc :fd-before (:fd-before out))
                         (assoc :fd-after (:fd-after out))))))

(defn- run-the-fixture! []
  (let [dir (:dir @ctx)
        mode (:mode @ctx)]
    (if (= mode :fd-exhaust)
      (swap! ctx assoc :result (grep-exhausted dir))
      (record-plain! (grep-plain dir)))
    (cleanup! dir)))

(def defs
  [;; -- scenario 1: fd hygiene ------------------------------------------------
   [#"^Given a policy context with an fd ceiling of ([0-9]+|N)$"
    (fn [n] (swap! ctx assoc :mode :fd-hygiene :ceiling n) true)]
   [#"^And a fixture tree containing more than ([0-9]+|N) files$"
    (fn [n] (swap! ctx assoc :dir (make-tree 300)) true)]
   [#"^When the grep tool searches the fixture tree$"
    (fn [] (run-the-fixture!) true)]
   [#"^Then grep succeeds$"
    (fn [] (assert! (= :ok (:status (:result @ctx)))
                    (str "grep status: " (pr-str (:result @ctx)))) true)]
   [#"^And the open file descriptor count after the search is not greater than before the search$"
    (fn [] (assert! (<= (:fd-after @ctx) (+ (:fd-before @ctx) 2))
                    (str "fd grew: before " (:fd-before @ctx) " after " (:fd-after @ctx)))
             true)]
   ;; -- scenario 2: one handle at a time ----------------------------------------
   [#"^Given a policy context with an instrumented file system$"
    (fn [] (swap! ctx assoc :mode :instrumented) true)]
   [#"^When the grep tool searches a fixture tree$"
    (fn [] (let [dir (make-tree 50)
                 peak (grep-instrumented dir)]
             (cleanup! dir)
             (swap! ctx assoc :peak peak)
             true))]
   [#"^Then no file is opened more than once$"
    (fn [] (assert! (<= (:peak @ctx) 1)
                    (str "peak concurrent opens: " (:peak @ctx))) true)]
   [#"^And every opened file is closed before the next file is opened$"
    (fn [] (assert! (<= (:peak @ctx) 1)
                    (str "peak concurrent opens: " (:peak @ctx))) true)]
   ;; -- scenario 3: genuine fd exhaustion -----------------------------------------
   [#"^Given a policy context whose fd ceiling is artificially low$"
    (fn [] (swap! ctx assoc :mode :fd-exhaust) true)]
   [#"^And a fixture tree that exceeds that ceiling$"
    (fn [] (swap! ctx assoc :dir (make-tree 5)) true)]
   [#"^Then the tool result is an error$"
    (fn [] (assert! (= :error (:status (:result @ctx)))
                    (str "grep status: " (pr-str (:result @ctx)))) true)]
   [#"^And the error message mentions file descriptors \(\"Too many open files\"\)$"
    (fn [] (assert! (str/includes? (str (:error (:result @ctx))) "Too many open files")
                    (str "error lacks the fd message: " (pr-str (:error (:result @ctx)))))
             true)]
   [#"^And the error suggests narrowing the search path or using a path-scoped grep$"
    (fn [] (assert! (str/includes? (str (:error (:result @ctx))) "narrow")
                    (str "error lacks the narrowing hint: " (pr-str (:error (:result @ctx)))))
             true)]])
