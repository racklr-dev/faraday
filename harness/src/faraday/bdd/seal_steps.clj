;; faraday.bdd.seal-steps — Gherkin steps for the seal policy, the overseer,
;; the bus, and the generation chain. Each fn drives the real functions;
;; scenario state rides this ns's atom.
(ns faraday.bdd.seal-steps
  (:require [clojure.string :as str]
            [faraday.harness.seal-core :as sc]
            [faraday.harness.self :as self]
            [faraday.bus :as bus]))

(def st (atom {}))

(defn- nnum [s] (Double/parseDouble s))
(defn- intn [s] (Integer/parseInt s))

(def defs
  [["Given a run with (\\d+) tool-calls and (\\d+) tokens"
    (fn [calls toks]
      (swap! st assoc :metrics
             (sc/run-metrics {:transcript (vec (repeat (intn calls) {:role :tool-call}))
                              :usage {:total_tokens (intn toks)}}))
      true)]
   ["Then it measures (\\d+) tokens per call"
    (fn [tpc] (== (nnum tpc) (get-in @st [:metrics :tokens-per-call])))]
   ["Given a baseline of (\\d+) tokens per call"
    (fn [tpc] (swap! st assoc :baseline {:tokens-per-call (nnum tpc)}) true)]
   ["When the new run measures (\\d+) tokens per call"
    (fn [tpc] (swap! st assoc :m {:tokens-per-call (nnum tpc)}) true)]
   ["Then it is a regression"
    (fn [] (true? (sc/regressed? (:baseline @st) (:m @st))))]
   ["Then it is not a regression"
    (fn [] (false? (sc/regressed? (:baseline @st) (:m @st))))]
   ["Given sealed generations with tokens-per-call (.+)"
    (fn [s] (swap! st assoc :gens
                   (mapv (fn [i t] {:n (inc i) :metrics {:tokens-per-call t}})
                         (range) (map nnum (str/split s #","))))
    true)]
   ["Then the overseer rewards generation (\\d+) by (\\d+)"
    (fn [n q] (== (nnum q) (get-in (sc/judge-chain (:gens @st) []) [:rewards (intn n)])))]
   ["Then the overseer quashes generation (\\d+)"
    (fn [n] (contains? (:quashes (sc/judge-chain (:gens @st) [])) (intn n)))]
   ["Given the bus is empty"
    (fn [] (bus/clear!) true)]
   ["When I publish (.*) on the bus"
    (fn [topic] (bus/publish! (keyword topic) {:probe true}) true)]
   ["Then a subscriber on (.*) receives it"
    (fn [topic]
      (let [got (atom false)]
        (bus/subscribe! (keyword topic) (fn [_] (reset! got true)) :bdd-probe)
        (bus/publish! (keyword topic) {:probe true})
        @got))]
   ["When I seal a generation in (.*) with note (.*)"
    (fn [dir note] (swap! st assoc :dir dir :man (self/seal-generation! dir note)) true)]
   ["Then the chain has (\\d+) generations"
    (fn [n] (= (intn n) (count (self/generations (:dir @st))))) ]
   ["When I roll back to generation (\\d+)"
    (fn [n] (swap! st assoc :rb (self/rollback-generation! (:dir @st) (intn n))) true)]
   ["Then world.jimg is restored"
    (fn [] (.isFile (java.io.File. (str (:dir @st) "/world.jimg"))))]])
