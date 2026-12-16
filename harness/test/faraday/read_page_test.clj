;; faraday-harness read_page test: the chat tool dispatch for the active
;; context projection. All four read_page forms go through tools/dispatch
;; against the ephemeral pages + memo; the ledger is never touched.
;; Hermetic: temp memo, no network. Run: cd harness && jolt run test/faraday/read_page_test.clj
(ns faraday.read-page-test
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

(def root (str (System/getProperty "java.io.tmpdir") "/faraday-read-page-" (System/nanoTime)))
(.mkdirs (java.io.File. root))
(def hd (tools/open root))
(def p (h/project-add! hd {:root-path root :name "t" :default-manifest "default"}))
(defn call [name & [args]] (tools/dispatch hd root nil name (or args {})))

(def m (memo/new-memo {:path (str root "/memo")}))
(def doc (str "# Architecture\n\n"
               "Faraday is a control-plane harness.\n\n"
               "## Security\n\nEgress is default-deny.\n\n"
               "## Ops\n\nThe ledger is append-only."))

;; -- without an active projection: a structured error, never a nil-deref --------
(let [r (call "read_page" {:page 0})]
  (check "no projection -> error status" :error (:status r))
  (check-true "the error says why"
              (str/includes? (:stderr r) "no active projection")))

;; -- with an active projection: all four forms ------------------------------------
(proj/index-doc! {:memo m :doc doc})
(proj/activate! (assoc (proj/project {:doc doc :memo m :task {:label "t"}})
                       :id "t:read-page-test"))

(check-true "page 0 returns the TOC"
            (str/includes? (:stdout (call "read_page" {:page 0})) "contents"))
(check-true "page 1 returns content"
            (str/includes? (:stdout (call "read_page" {:page 1})) "Architecture"))
(check-true "a batch reports the explicit next page"
            (str/includes? (:stdout (call "read_page" {:page 1 :batch 2})) "next-page:"))
(check "a section jump lands on the heading"
       "## Security"
       (first (str/split-lines (:stdout (call "read_page" {:section "Security"})))))
(let [key (memo/key-of m doc)]
  (check-true "the memo form returns raw ledger bytes"
              (str/includes? (:stdout (call "read_page" {:memo key :offset 0 :len 14}))
                              "Architecture")))
(check "a bad page is a structured error"
       :error
       (:status (call "read_page" {:page 99})))

;; -- the tool is in the catalog (list_tools/tool-prompt advertise it) --------------
(check-true "read_page rides the tool catalog"
            (some #(= "read_page" (:name %)) tools/tool-specs))

(proj/deactivate!)
(check-true "deactivate drops the projection"
            (nil? (proj/current)))

(println "read_page_test: all green")
