(ns faraday.harness.models
  "Which models exist, where, and at what cost. Three shapes of answer live
  here, and all of the parsing is pure (the one impure seam, the curl GET of a
  server's /models, lives in faraday.harness.llm/curl-get-url and is stubbed in
  tests):

  - local discovery: a running OpenAI-compatible server (vllm, llama.cpp,
    strata — e.g. qwen4-35b-a3b on ROCm at http://localhost:8000/v1) answers
    GET /models with {\"data\": [{\"id\": ...}]} (OpenAI/vllm) or
    {\"models\": [...]} (llama.cpp); models-from-body reads either, and
    pick-model chooses between the served ids.
  - endpoint locality: local-endpoint? says whether a cfg points at a loopback
    server, so chat can run keyless (no Bearer header, no missing-key error).
  - the models.dev catalog (https://models.dev/api.json): catalog-rows turns a
    provider entry into {:id :name :context :input-cost :output-cost :tool-call}
    rows, and catalog-search finds models across providers by id or name."
  {:owner "allen-munsch" :license "EPL-2.0"}
  (:require [clojure.data.json :as json]
            [clojure.string :as str]))

(def local-hosts
  "The host names a local inference server counts as loopback."
  #{"localhost" "127.0.0.1" "0.0.0.0" "::1" "[::1]"})

(defn local-host?
  "The host part of a base URL (scheme stripped, path and port cut) is loopback."
  [base-url]
  (let [s (str base-url)
        s (str/replace s #"^[a-zA-Z][a-zA-Z0-9+.-]*://" "")
        s (first (str/split s #"/"))
        host (if (str/starts-with? s "[")
               (first (str/split (subs s 1) #"\]"))
               (first (str/split s #":")))]
    (contains? local-hosts (str host))))

(defn local-endpoint?
  "A cfg points at a local server: its provider alias is :local, or its
  base-url host is loopback. Local servers (vllm, llama.cpp) usually run
  keyless, so chat must not demand an API key for them."
  [cfg]
  (or (= :local (:provider cfg))
      (local-host? (:base-url cfg))))

(defn models-from-body
  "The served model ids from a /models body: OpenAI/vllm {\"data\": [{\"id\"}]},
  llama.cpp {\"models\": [{\"name\"}]}, a bare list of ids, or EDN with keyword
  keys. Garbage yields [] — discovery must never throw at boot. Sorted and
  deduplicated."
  [body]
  (let [m (if (string? body)
            (try (json/read-str body) (catch Exception _ nil))
            body)
        rows (cond
               (sequential? m) m
               (map? m) (or (get m "data") (:data m)
                            (get m "models") (:models m))
               :else nil)
        ids (keep (fn [r]
                    (cond
                      (string? r) r
                      (map? r) (or (get r "id") (:id r)
                                   (get r "name") (:name r))
                      :else nil))
                  rows)]
    (vec (sort (distinct (remove str/blank? ids))))))

(defn pick-model
  "Choose between served ids: an exact (case-insensitive) match wins, then a
  prefix, then a substring; nil when nothing matches. ids is the sorted
  discovery order, so the first id in each tier is the shortest/most canonical."
  [ids wanted]
  (let [w (str/lower-case (str wanted))
        pairs (mapv (fn [id] [id (str/lower-case (str id))]) ids)]
    (or (some (fn [[id l]] (when (= l w) id)) pairs)
        (some (fn [[id l]] (when (str/starts-with? l w) id)) pairs)
        (some (fn [[id l]] (when (str/includes? l w) id)) pairs)
        nil)))

(defn catalog-rows
  "One models.dev provider entry (string keys, as api.json parses) becomes
  sorted {:id :name :context :input-cost :output-cost :tool-call} rows — the
  cost/limit/tool-call shape faraday routes on."
  [entry]
  (let [models (or (get entry "models") (:models entry) {})]
    (vec (sort-by :id
                  (keep (fn [[id m]]
                          (when (map? m)
                            {:id id
                             :name (or (get m "name") (:name m))
                             :context (get-in m ["limit" "context"])
                             :input-cost (get-in m ["cost" "input"])
                             :output-cost (get-in m ["cost" "output"])
                             :tool-call (boolean (get m "tool_call" false))}))
                        models)))))

(defn catalog-search
  "Search a whole models.dev catalog (provider-id -> entry) for models whose id
  or name contains the pattern (case-insensitive); rows gain their :provider."
  [catalog pattern]
  (let [p (str/lower-case (str pattern))]
    (vec (sort-by (juxt :provider :id)
                  (mapcat (fn [[pid entry]]
                            (keep (fn [row]
                                    (when (or (str/includes? (str/lower-case (str (:id row))) p)
                                              (str/includes? (str/lower-case (str (:name row))) p))
                                      (assoc row :provider pid)))
                                  (catalog-rows entry)))
                          catalog)))))

;; -- the listing verdicts (ported from nodecode's check-model-offered /
;; check-model-id: a pick is where an id is committed, and a session pinned to
;; one its lane does not serve spends every later turn on the provider's 404) --

(defn listable?
  "A cfg can be asked for its listing: it names a base-url to GET /models from.
  A provider with no address is not a failure, it simply has no verdict."
  [cfg]
  (boolean (seq (:base-url cfg))))

(defn check-offered
  "The verdict on a picked model against the ids a provider's own listing
  offers: nil when the id is offered, when it is declared under the provider's
  own :models, or when the listing offered nothing at all — a failed or empty
  listing is no verdict, never a refusal. Else the refusal naming the ids the
  listing does offer, the first 12 sorted and the rest counted."
  [ids model & [declared]]
  (let [ids (vec ids)
        shown (sort ids)]
    (when (and (seq ids)
               (not (contains? (set ids) model))
               (not (contains? (set (vec declared)) model)))
      (str "the server lists no model " (pr-str model)
           "; pick one it lists: " (str/join ", " (take 12 shown))
           (when (> (count shown) 12) (str " and " (- (count shown) 12) " more"))))))

(defn display-name-candidates
  "The ids whose display name IS the given string, from a server's listing rows
  and from the models.dev catalog. A name is never translated into an id: a
  reseller can use another namespace and one name can describe several ids, so
  the refusal names the candidates and lets the operator pick."
  [rows catalog model]
  (let [m (str model)
        from-rows (keep (fn [r]
                          (when (= m (str (or (:name r) (get r "name"))))
                            (:id r)))
                        rows)
        from-catalog (keep (fn [[_pid entry]]
                             (keep (fn [[id row]]
                                     (when (= m (str (or (get row "name") (:name row))))
                                       id))
                                   (get entry "models")))
                           catalog)]
    (vec (sort (distinct (concat from-rows from-catalog))))))

(defn check-model-id
  "A picked model id, or the refusal when it is not one: an empty id, or a
  string some listing row or catalog entry names as a display name. An unlisted
  private id stays legal — nothing here invents a verdict."
  [model rows catalog]
  (or (when (str/blank? (str model))
        "the model id must be a non-empty string")
      (when-let [cands (seq (display-name-candidates rows catalog model))]
        (str (pr-str model) " is a display name, not a model id;"
             " pick an explicit id: " (str/join ", " cands)))))
