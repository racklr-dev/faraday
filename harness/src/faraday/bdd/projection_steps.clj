;; faraday.bdd.projection-steps — Gherkin steps for spec/projection.feature.
;; Drives the pure projection pipeline: mdmin compress/chunk and
;; faraday.agent.projection/project. Hermetic: a tmp memo, no ledger writes,
;; no network. Joins steps.clj raw-defs via reduce-into before any-kw
;; widening.
(ns faraday.bdd.projection-steps
  (:require [clojure.string :as str]
            [faraday.calculus.mdmin :as mdmin]
            [faraday.agent.projection :as proj]
            [faraday.memo :as memo]
            [tbd :as g]))

(def assert! g/assert!)

(defonce ^:private ctx (atom {}))

(defn- fresh-memo []
  (memo/new-memo {:path (str (System/getProperty "java.io.tmpdir")
                             "/faraday-bdd-proj-" (System/nanoTime))}))

(def sectioned-doc
  (str "# Architecture\n\nfaraday is a control plane.\n\n"
       "## Security\n\nEgress is default-deny."))

(def defs
  [;; -- mdmin compress ---------------------------------------------------------
   [#"^When I compress a filler-laden doc at the aggressive strategy$"
    (fn [] (swap! ctx assoc :compressed
                  (mdmin/compress {:text "It should be noted that faraday is a control plane."
                                   :strategy :aggressive})))]
   [#"^Then the compressed doc drops the filler phrase$"
    (fn [] (assert! (not (re-find #"(?i)it should be noted that" (:compressed @ctx)))
                    "the filler phrase survived compression"))]
   [#"^When I compress the same doc twice$"
    (fn [] (let [t "# A\n\nsome text"]
             (swap! ctx assoc :twice [(mdmin/compress {:text t :strategy :aggressive})
                                      (mdmin/compress {:text t :strategy :aggressive})])))]
   [#"^Then both projections are identical$"
    (fn [] (assert! (apply = (:twice @ctx))
                    "compression is not deterministic"))]
   ;; -- mdmin chunk --------------------------------------------------------------
   [#"^When I chunk a two-section doc$"
    (fn [] (swap! ctx assoc :pages
                  (mdmin/chunk {:text "# A\n\nalpha\n\n# B\n\nbeta"
                                :max-tokens 600})))]
   [#"^Then there are (\d+) pages$"
    (fn [n] (assert! (= (parse-long n) (count (:pages @ctx)))
                     (str "expected " n " pages, got " (count (:pages @ctx)))))]
   ;; -- projection ---------------------------------------------------------------
   [#"^When I project a sectioned doc$"
    (fn [] (let [m (fresh-memo)]
             (proj/index-doc! {:memo m :doc sectioned-doc})
             (swap! ctx assoc :proj (proj/project {:doc sectioned-doc
                                                   :memo m
                                                   :task {:label "bdd"}})
                    :memo m)))]
   [#"^Then page 0 lists the sections$"
    (fn [] (let [p0 (:content (nth (:messages (:proj @ctx)) 2))]
             (assert! (and (str/includes? p0 "contents")
                           (str/includes? p0 "Security"))
                      "page 0 is not a section-listing TOC")))]
   [#"^Then page 1 carries a memo handle that resolves$"
    (fn [] (let [p (:proj @ctx)
                 h (:handler p)
                 key (get-in p [:provenance :memo-key])
                 footer (:content (h {:page 1}))]
             (assert! (re-find #"memo:sha256:" footer)
                      "the page footer carries no memo handle")
             (assert! (str/includes? (memo/get (:memo @ctx) key) "control plane")
                      "the memo handle does not resolve to the raw doc")))]])
