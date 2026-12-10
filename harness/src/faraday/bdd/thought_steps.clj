;; faraday.bdd.thought-steps - Gherkin steps for the thinking card
;; (spec/thought.feature). Drives the pure faraday.harness.thought model and the
;; stream fold that feeds it: the header, the folded tail, the carry of a
;; finished thought onto the answer it produced, and the two channels a
;; transport delta splits into. Hermetic: no TUI, no model. Joins steps.clj
;; raw-defs via reduce-into before any-kw widening.
(ns faraday.bdd.thought-steps
  (:require [clojure.string :as str]
            [faraday.harness.stream :as s]
            [faraday.harness.thought :as th]
            [jolt.gherkin :as g]))

(def assert! g/assert!)

(defonce ^:private ctx (atom {}))

(defn- lines
  "A scenario's `a|b|c` cell as the thought text it stands for."
  [s]
  (str/join "\n" (str/split s #"\|")))

(def defs
  [;; -- the card -------------------------------------------------------------
   [#"^Given a thought still arriving with the lines \"([^\"]+)\"$"
    (fn [s] (swap! ctx assoc :text (lines s) :live? true) true)]
   [#"^Given a settled thought with the lines \"([^\"]+)\"$"
    (fn [s] (swap! ctx assoc :text (lines s) :live? false) true)]
   [#"^When I render the thought card$"
    (fn [] (swap! ctx assoc :segments
                            (vec (th/segments {:text (:text @ctx)
                                               :live? (:live? @ctx)
                                               :cols 40}))) true)]
   [#"^Then the card header is \"([^\"]+)\"$"
    (fn [s] (let [head (first (:segments @ctx))]
              (assert! (= s (:text head)) (str "header: " (pr-str (:text head)))) true))]
   [#"^Then the card rows are \"([^\"]+)\"$"
    (fn [s] (let [rows (mapv :text (rest (:segments @ctx)))]
              (assert! (= (str/split s #"\|") rows) (str "rows: " (pr-str rows))) true))]
   ;; -- the carry onto the answer --------------------------------------------
   [#"^Given an assistant answer \"([^\"]+)\" carrying the thought \"([^\"]+)\"$"
    (fn [answer thought]
      (swap! ctx assoc :seated (th/expand [{:role :assistant
                                            :content answer
                                            :thinking thought}])) true)]
   [#"^When I seat the transcript$"
    (fn [] true)]
   [#"^Then the first entry is a thinking card$"
    (fn [] (assert! (= :thinking (:role (first (:seated @ctx))))
                    (str "first: " (pr-str (first (:seated @ctx))))) true)]
   ;; -- the two channels a delta splits into ----------------------------------
   [#"^Given a transport delta with reasoning \"([^\"]+)\" and (?:answer|content) \"([^\"]+)\"$"
    (fn [r c] (swap! ctx assoc :events (s/delta-events {:reasoning r :content c})) true)]
   [#"^Given an empty transport delta$"
    (fn [] (swap! ctx assoc :events (s/delta-events nil)) true)]
   [#"^When I split the delta into stream events$"
    (fn [] true)]
   [#"^Then the event kinds are \"([^\"]+)\"$"
    (fn [s] (let [kinds (mapv :kind (:events @ctx))]
              (assert! (= (str/split s #",") kinds) (str "kinds: " (pr-str kinds))) true))]
   [#"^Then both live regions clear$"
    (fn [] (assert! (= ["" ""] (mapv :text (:events @ctx)))
                    (str "events: " (pr-str (:events @ctx)))) true)]])
