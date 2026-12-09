;; faraday.bdd.webfetch-steps — Gherkin steps for the webfetch URL/argv feature
;; (spec/webfetch.feature). Drives the pure faraday.webfetch core: valid-url?
;; and build-argv (http(s) -> curl argv with a timeout; non-http -> refusal).
;; Hermetic: no network. The guard-refusal scenarios in the same feature ride
;; faraday.bdd.guard-steps.
(ns faraday.bdd.webfetch-steps
  (:require [clojure.string :as str]
            [faraday.webfetch :as wf]
            [jolt.gherkin :as g]))

(def assert! g/assert!)

(defonce ^:private ctx (atom {}))

(defn- scheme-of [url]
  (when-let [[_ s] (re-find #"^([A-Za-z][A-Za-z0-9+.-]*):" (str url))] s))

(defn- refusal? [r scheme]
  (and (string? r) (str/includes? r (str scheme))))

(def defs
  [[#"^Given a webfetch url \"([^\"]+)\"$"
    (fn [u] (swap! ctx assoc :url u) true)]
   [#"^When I build the webfetch argv$"
    (fn [] (swap! ctx assoc :result (wf/build-argv (:url @ctx))) true)]
   [#"^Then the argv is a curl command with a timeout$"
    (fn [] (let [argv (:argv (:result @ctx))]
             (assert! (and (vector? argv)
                           (= "curl" (first argv))
                           (contains? (set argv) "--max-time"))
                      (str "argv is not a curl-with-timeout: " (pr-str argv)))
             true))]
   [#"^And the argv ends with the url$"
    (fn [] (assert! (= (:url @ctx) (last (:argv (:result @ctx))))
                    (str "argv does not end with the url: " (pr-str (:argv (:result @ctx)))))
             true)]
   [#"^Then the result is a refusal naming the scheme$"
    (fn [] (assert! (refusal? (:refusal (:result @ctx)) (scheme-of (:url @ctx)))
                    (str "refusal does not name the scheme: " (pr-str (:result @ctx))))
             true)]])
