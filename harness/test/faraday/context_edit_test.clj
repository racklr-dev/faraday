;; faraday-harness context_edit test: nodecode-style context editing over the
;; active paginated projection. drop/keep/recall/list through tools/dispatch;
;; drops are lossless (recall verbatim), the ledger is never touched, and a
;; dropped page reads as a structured error pointing at recall.
;; Hermetic: temp memo, no network. Run: cd harness && jolt run test/faraday/context_edit_test.clj
(ns faraday.context-edit-test
  (:require [faraday.harness.tools :as tools]
            [faraday.harness :as h]
            [faraday.agent.projection :as proj]
            [faraday.memo :as memo]
            [clojure.string :as str]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

(defn check-true [label got] (check label true (boolean got)))

(def root (str (System/getProperty "java.io.tmpdir") "/faraday-context-edit-" (System/nanoTime)))
(.mkdirs (java.io.File. root))
(def hd (tools/open root))
(h/project-add! hd {:root-path root :name "t" :default-manifest "default"})
(defn call [name & [args]] (tools/dispatch hd root nil name (or args {})))

(def m (memo/new-memo {:path (str root "/memo")}))
(def doc (str "# Architecture\n\n"
               "Faraday is a control-plane harness.\n\n"
               "## Security\n\nEgress is default-deny.\n\n"
               "## Ops\n\nThe ledger is append-only."))

;; -- without an active projection: a structured error, never a nil-deref ------
(let [r (call "context_edit" {:op "list"})]
  (check "no projection -> error status" :error (:status r))
  (check-true "the error says why"
              (str/includes? (:stderr r) "no active projection")))

;; -- with an active projection --------------------------------------------------
(proj/index-doc! {:memo m :doc doc})
(proj/activate! (assoc (proj/project {:doc doc :memo m :task {:label "t"}})
                       :id "t:context-edit-test"))

(check-true "list shows the active pages"
            (let [out (:stdout (call "context_edit" {:op "list"}))]
              (and (str/includes? out "active pages:")
                   (str/includes? out "dropped pages: (none)"))))

;; -- drop: read_page points at recall; recall is verbatim -----------------------
(let [before (:stdout (call "read_page" {:page 2}))]
  (check-true "drop page 2 reports the recall form"
              (let [r (call "context_edit" {:op "drop" :pages [2]})]
                (and (= :ok (:status r))
                     (str/includes? (:stdout r) "dropped 1 page(s): 2"))))
  (check "the dropped page reads as a structured error pointing at recall"
        :error
        (:status (call "read_page" {:page 2})))
  (check-true "the error names context_edit recall"
              (str/includes? (:stderr (call "read_page" {:page 2})) "context_edit"))
  (check "recall returns the page verbatim — drop is lossless"
        (subs before 0 (max 0 (- (count before) 14)))
        (:stdout (call "context_edit" {:op "recall" :pages [2]})))
  (check-true "list reflects the drop"
              (let [out (:stdout (call "context_edit" {:op "list"}))]
                (and (str/includes? out "dropped pages: 2")
                     (not (re-find #"active pages: 0, 1, 2, 3" out)))))
  ;; a batch skips the dropped page
  (check-true "a batch skips dropped pages"
              (let [out (:stdout (call "read_page" {:page 1 :batch 3}))]
                (and (str/includes? out "Architecture")
                     (not (str/includes? out "Security"))))))

;; -- keep: only the named pages survive ------------------------------------------
(call "context_edit" {:op "drop" :pages [2]})   ; idempotent re-drop is fine
(check-true "keep drops everything not listed"
            (let [out (:stdout (call "context_edit" {:op "keep" :pages [0 1]}))]
              (and (str/includes? out "kept page(s): 0, 1")
                   (str/includes? out "dropped 2 page(s): 2, 3"))))
(check "a kept page still reads"
       :ok
       (:status (call "read_page" {:page 1})))
(check "a dropped page still errors"
       :error
       (:status (call "read_page" {:page 3})))
(check "recall of a kept (active) page is refused"
       :error
       (:status (call "context_edit" {:op "recall" :pages [1]})))

;; -- error shapes ------------------------------------------------------------------
(check "out-of-range page is a structured error"
       :error
       (:status (call "context_edit" {:op "drop" :pages [99]})))
(check "unknown op is a structured error"
       :error
       (:status (call "context_edit" {:op "nuke"})))
(check "drop without pages is a structured error"
       :error
       (:status (call "context_edit" {:op "drop"})))
(check "single :page form works"
       :ok
       (:status (call "context_edit" {:op "drop" :page 0})))

;; -- the ledger and the memo are untouched ------------------------------------------
(check "the raw doc is still fully addressable through the memo"
       doc
       (memo/get m (memo/key-of m doc)))

(println "context_edit_test: all checks passed")
