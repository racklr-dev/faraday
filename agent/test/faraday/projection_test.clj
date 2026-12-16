;; faraday.agent.projection test: the paginated mdmin view over an untouched
;; ledger. project is pure (same inputs -> identical projection), projecting
;; never writes the ledger, page 0 is the TOC, every breadcrumb carries a
;; memo: handle that resolves through faraday.memo, and read_page answers all
;; four forms. Run: cd agent && jolt run test/faraday/projection_test.clj
(ns faraday.projection-test
  (:require [faraday.agent.projection :as proj]
            [faraday.memo :as memo]
            [faraday.ledger :as ledger]
            [clojure.string :as str]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

(defn check-true [label got] (check label true (boolean got)))

(def tmp (str (System/getProperty "java.io.tmpdir") "/faraday-proj-test-" (System/nanoTime)))
(.mkdirs (java.io.File. tmp))
(def m (memo/new-memo {:path (str tmp "/memo")}))
(def doc (str "# Architecture\n\n"
               "Faraday is a control-plane harness that runs tasks in microVMs.\n\n"
               "## Security\n\nEgress is default-deny; the sandbox has no outbound.\n\n"
               "## Ops\n\nThe ledger is append-only and canonical.\n\n"
               "It should be noted that projection is read-only."))

;; -- purity: same inputs -> identical projection -------------------------------
(let [p1 (proj/project {:doc doc :memo m :task {:label "demo"}})
      p2 (proj/project {:doc doc :memo m :task {:label "demo"}})]
  (check "project is deterministic"
         (select-keys p1 [:messages :tools :provenance])
         (select-keys p2 [:messages :tools :provenance])))

;; -- ledger safety: projecting never writes the ledger -------------------------
(let [l (ledger/new-ledger {:path (str tmp "/ledger.db")})
      tid "thr_projection_test"
      _ (ledger/append! l {:thread-id tid :msg-id "msg_proj_test" :role :user :content doc})
      before (ledger/history l tid)
      _ (proj/project {:transcript before :memo m :task {:label "demo"}})
      _ (proj/index-doc! {:memo m :doc doc})
      after (ledger/history l tid)]
  (check "the ledger is untouched by projecting" before after))

;; -- projection shape -----------------------------------------------------------
(let [p (proj/project {:doc doc :memo m :task {:label "demo"}})
      msgs (:messages p)
      prov (:provenance p)]
  (check-true "messages carry system + task + page 0" (>= (count msgs) 3))
  (check-true "page 0 is the table of contents"
              (re-find #"(?i)contents" (:content (nth msgs 2))))
  (check-true "page 0 lists the sections"
              (re-find #"(?i)Security" (:content (nth msgs 2))))
  (check-true "provenance names the memo key" (seq (:memo-key prov)))
  (check "provenance starts at page 0" 0 (:page-shown prov))
  (check-true "more than one page was projected" (> (:pages prov) 1))
  (check "the tool rides the projection" "read_page" (:name (first (:tools p)))))

;; -- breadcrumbs + memo recovery ------------------------------------------------
(let [p (proj/project {:doc doc :memo m :task {:label "demo"}})
      h (:handler p)
      key (:memo-key (:provenance p))]
  (check-true "a page footer carries the memo handle"
              (boolean (re-find #"memo:sha256:" (:content (h {:page 1})))))
  (check-true "the memo handle resolves through faraday.memo"
              (str/includes? (memo/get m key) "control-plane")))

;; -- read_page: the four forms ----------------------------------------------------
(let [p (proj/project {:doc doc :memo m :task {:label "demo" :text "work"}})
      h (:handler p)
      key (:memo-key (:provenance p))]
  (let [r (h {:page 0})]
    (check-true "read_page 0 returns the TOC" (re-find #"(?i)contents" (:content r)))
    (check "read_page 0 points at page 1" 1 (:next-page r)))
  (let [r (h {:page 1 :batch 2})]
    (check-true "batch returns several pages"
                (>= (:pages-batched r) 2))
    (check-true "batch reports the explicit next page"
                (integer? (:next-page r))))
  (let [r (h {:section "Security"})]
    (check-true "section jumps to the heading"
                (str/starts-with? (:content r) "## Security")))
  (let [r (h {:memo key :offset 0 :len 20})]
    (check "memo span returns raw ledger bytes" (count (:content r)) 20))
  (check-true "an unknown section throws"
              (try (h {:section "nope"}) false (catch Exception _ true)))
  (check-true "an out-of-range page throws"
              (try (h {:page 99}) false (catch Exception _ true)))
  (check-true "a missing memo throws"
              (try (h {:memo "deadbeef" :offset 0 :len 10}) false (catch Exception _ true))))

;; -- project-request!: the pre-call seam ------------------------------------------
(let [req {:role :default :context [{:role :user :content doc}]}
      r (proj/project-request! {:memo m :request req :label "demo" :batch 2})]
  (check-true "the seam attaches projected messages" (some? (:messages r)))
  (check-true "the seam attaches wire-shaped tools"
              (= "function" (:type (first (:tools r)))))
  (check-true "the seam records provenance on the request"
              (seq (:projection-provenance r)))
  (check-true "the seam activates the handler for tools/dispatch"
              (some? (:handler (proj/current)))))

;; a ctx-less request passes through verbatim (nothing to project)
(let [req {:role :default}
      r (proj/project-request! {:memo m :request req})]
  (check "no doc -> request unchanged" req r))

;; no memo -> verbatim (the recovery index is what makes projection safe)
(let [req {:role :default :context [{:role :user :content doc}]}
      r (proj/project-request! {:request req})]
  (check "no memo -> request unchanged" req r))

;; -- activate / deactivate (rollback) ----------------------------------------------
(proj/deactivate!)
(check "deactivate drops the active projection" nil (proj/current))

(println "projection_test: all green")
