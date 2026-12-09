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
