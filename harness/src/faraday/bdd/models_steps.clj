;; faraday.bdd.models-steps — Gherkin steps for the local-endpoint + catalog
;; feature (spec/local_providers.feature): /models discovery of a running
;; vllm/llama.cpp server, loopback locality, the :local/:qwen built-in aliases,
;; and the models.dev catalog parse. Every step drives a pure fn or a stubbed
;; curl seam — no network, no VM. The raw defs join faraday.bdd.steps' raw-defs
;; before its any-kw widening, so Given/When/Then/And all match on the phrase.
(ns faraday.bdd.models-steps
  (:require [clojure.data.json :as json]
            [clojure.edn :as edn]
            [faraday.harness.config :as cfg]
            [faraday.harness.llm :as llm]
            [faraday.harness.models :as lm]
            [tbd :as g]))

(def assert! g/assert!)

(defonce ^:private ctx (atom {}))

(defn- edn-vec [s] (edn/read-string s))

(def defs
  [;; -- /models body parsing ----------------------------------------------------
   [#"^Given the /models body (.+)$"
    (fn [s] (swap! ctx assoc :models-body s) true)]
   [#"^When I read the served models$"
    (fn [] (swap! ctx assoc :served (lm/models-from-body (:models-body @ctx))) true)]
   [#"^Then the served models are (.+)$"
    (fn [s] (assert! (= (edn-vec s) (:served @ctx)) (str "served: " (pr-str (:served @ctx)))))]
   [#"^Given the served models (.+)$"
    (fn [s] (swap! ctx assoc :served (edn-vec s)) true)]
   ;; -- pick-model -----------------------------------------------------------------
   [#"^When I pick the model \"([^\"]+)\"$"
    (fn [s] (swap! ctx assoc :picked (lm/pick-model (:served @ctx) s)) true)]
   [#"^Then the picked model is \"([^\"]+)\"$"
    (fn [s] (assert! (= s (:picked @ctx)) (str "picked: " (pr-str (:picked @ctx)))))]
   [#"^Then no model is picked$"
    (fn [] (assert! (nil? (:picked @ctx)) (str "picked a model anyway: " (pr-str (:picked @ctx)))))]
   ;; -- built-in provider aliases ----------------------------------------------------
   [#"^Given the merged config$"
    (fn [] (swap! ctx assoc :cfg cfg/builtin-defaults) true)]
   [#"^When I resolve the built-in provider \"([^\"]+)\"$"
    (fn [s] (swap! ctx assoc :resolved (cfg/resolve-provider (:cfg @ctx) s {})) true)]
   [#"^Then the resolved base-url is \"([^\"]+)\"$"
    (fn [s] (assert! (= s (:base-url (:resolved @ctx))) (str "base-url: " (pr-str (:base-url (:resolved @ctx))))))]
   [#"^And the resolved provider has no model$"
    (fn [] (assert! (nil? (:model (:resolved @ctx))) (str "model leaked in: " (pr-str (:model (:resolved @ctx))))))]
   [#"^And the local provider entry declares no key$"
    (fn [] (let [e (get-in cfg/builtin-defaults [:providers :local])] (assert! (and (nil? (:api-key-env e)) (nil? (:api-key e))) (str "the :local entry declares a key: " (pr-str e)))))]
   [#"^And the resolved built-in model is \"([^\"]+)\"$"
    (fn [s] (assert! (= s (:model (:resolved @ctx))) (str "model: " (pr-str (:model (:resolved @ctx))))))]
   [#"^And the qwen provider entry reads its key from DASHSCOPE_API_KEY$"
    (fn [] (let [e (get-in cfg/builtin-defaults [:providers :qwen])] (assert! (= "DASHSCOPE_API_KEY" (:api-key-env e)) (str "qwen key env: " (pr-str (:api-key-env e))))))]
   ;; -- endpoint locality ---------------------------------------------------------------
   [#"^Given a local provider cfg with base-url \"([^\"]+)\"$"
    (fn [s] (swap! ctx assoc :cfg {:provider :local :base-url s}) true)]
   [#"^Given a remote provider cfg with base-url \"([^\"]+)\"$"
    (fn [s] (swap! ctx assoc :cfg {:provider :deepseek :base-url s}) true)]
   [#"^Then the endpoint is local$"
    (fn [] (assert! (lm/local-endpoint? (:cfg @ctx)) "the endpoint is not local"))]
   [#"^Then the endpoint is not local$"
    (fn [] (assert! (not (lm/local-endpoint? (:cfg @ctx))) "the endpoint is local"))]
   ;; -- models.dev catalog ---------------------------------------------------------------
   [#"^Given the models.dev provider entry (.+)$"
    (fn [s] (swap! ctx assoc :entry (json/read-str s)) true)]
   [#"^When I read the catalog rows$"
    (fn [] (swap! ctx assoc :rows (lm/catalog-rows (:entry @ctx))) true)]
   [#"^Then the catalog row is (.+)$"
    (fn [s] (assert! (= (edn-vec s) (first (:rows @ctx))) (str "row: " (pr-str (first (:rows @ctx))))))]
   [#"^Given a models.dev catalog (.+)$"
    (fn [s] (swap! ctx assoc :catalog (json/read-str s)) true)]
   [#"^When I search the catalog for \"([^\"]+)\"$"
    (fn [s] (swap! ctx assoc :found (lm/catalog-search (:catalog @ctx) s)) true)]
   [#"^Then the catalog search finds ([0-9]+) model: ([^ ]+) ([^ ]+)$"
    (fn [n provider id] (let [rows (:found @ctx)] (assert! (= (Integer/parseInt n) (count rows)) (str "found " (count rows) " rows: " (pr-str rows))) (assert! (= provider (:provider (first rows))) (str "provider: " (pr-str (:provider (first rows))))) (assert! (= id (:id (first rows))) (str "id: " (pr-str (:id (first rows)))))))]
   ;; -- live discovery (stubbed curl seam) ------------------------------------------------
   [#"^Given a stubbed /models fetch returning (.+)$"
    (fn [s] (swap! ctx assoc :stub-body s) true)]
   [#"^When I discover the local models$"
    (fn [] (let [c (:cfg @ctx) b (:stub-body @ctx)] (swap! ctx assoc :discovered (with-redefs [llm/curl-get-url (fn [_u & _h] b)] (llm/local-models c))) true))]
   [#"^Then the discovered models are (.+)$"
    (fn [s] (assert! (= (edn-vec s) (:discovered @ctx)) (str "discovered: " (pr-str (:discovered @ctx)))))]
   ;; -- the listing verdicts (nodecode's check-model-offered / check-model-id);
   ;; the served ids ride the feature's existing :served Given -------------------
   [#"^When I check the offered model \"([^\"]+)\"$"
    (fn [s] (swap! ctx assoc :verdict (lm/check-offered (:served @ctx) s)) true)]
   [#"^Then the offered check refuses naming \"([^\"]+)\"$"
    (fn [s] (let [v (:verdict @ctx)] (assert! (string? v) (str "the check passed; served=" (pr-str (:served @ctx)))) (assert! (.contains v s) (str "refusal: " v))))]
   [#"^Then the offered check passes$"
    (fn [] (assert! (nil? (:verdict @ctx)) (str "refusal: " (pr-str (:verdict @ctx)))))]
   [#"^Given the catalog names \"([^\"]+)\" for ([^ ]+) ([^ ]+)$"
    (fn [name pid id] (swap! ctx assoc :catalog {pid {"models" {id {"name" name}}}}) true)]
   [#"^When I check the model id \"([^\"]+)\"$"
    (fn [s] (swap! ctx assoc :mid (lm/check-model-id s nil (:catalog @ctx))) true)]
   [#"^Then the model-id check refuses naming \"([^\"]+)\"$"
    (fn [s] (let [v (:mid @ctx)] (assert! (string? v) "the check passed") (assert! (.contains v s) (str "refusal: " v))))]
   [#"^Given the settings provider ([^ ]+) at base-url \"([^\"]+)\"$"
    (fn [alias url] (swap! ctx assoc :settings {:providers {(keyword alias) {:base-url url :api-key-env "HALO_API_KEY"}}} :url url) true)]
   [#"^When I resolve the key for that url$"
    (fn [] (swap! ctx assoc :key (cfg/provider-key-for-url (:settings @ctx) {:api-keys {:halo {:key "halo-key"}}} (:url @ctx))) true)]
   [#"^Then the key is the halo key$"
    (fn [] (assert! (= "halo-key" (:key @ctx)) (str "key: " (pr-str (:key @ctx)))))]])
