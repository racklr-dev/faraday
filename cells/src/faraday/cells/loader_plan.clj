;; faraday.cells.loader-plan — the cell loader's PURE planning seams (nc-50F9),
;; split out of faraday.cells.loader so writ can check them: the boot decision
;; and the catalog rendering, total on any input. cell-plan decides which store
;; cells load (enabled, :provides well-formed) and which skip (:off,
;; :bad-provides, or a stray entry); tool-spec-for/tool-specs-for render a
;; cell's tools as the tool-spec maps faraday.harness.tools catalogs. The
;; impure side — faraday.cells.loader's registry and boot-load! — leans on
;; these; the impure side's proofs are cells/test/faraday/cells_step_test.clj
;; and the BDD steps over spec/cells_loader_provides.feature.
(ns faraday.cells.loader-plan
  {:author "racklr"})

(defn provides-tools
  "A manifest :provides' tool names: the :tools vector when it is a vector of
  strings, else nil. Total — nil, a non-map, or a stray :tools all give nil."
  [provides]
  (let [ts (:tools provides)]
    (when (and (vector? ts) (every? string? ts))
      (vec ts))))

(defn- classify-entry
  "One store entry as [:load {:name :tools [names]}] or [:skip {:name :reason}].
  A stray entry (not a map) skips :bad-entry with its :name (nil for a
  non-map); a cell that is not enabled skips :off; a nil :provides loads with
  no tools; a map :provides with a well-formed :tools loads with them; a
  stray :provides skips :bad-provides. Total on any input."
  [e]
  (if-not (map? e)
    [:skip {:name (:name e) :reason :bad-entry}]
    (let [{:keys [name enabled? provides]} e]
      (cond
        (not (string? name)) [:skip {:name name :reason :bad-entry}]
        (not enabled?)       [:skip {:name name :reason :off}]
        (nil? provides)      [:load {:name name :tools []}]
        (map? provides)      (if-let [tools (provides-tools provides)]
                               [:load {:name name :tools tools}]
                               [:skip {:name name :reason :bad-provides}])
        :else                [:skip {:name name :reason :bad-provides}]))))

(defn cell-plan
  "The boot decision over store entries — each {:name :enabled? :provides}, the
  shape faraday.cells list-cells returns. classify-entry decides each one;
  the loads keep their order, then the skips. Returns
  {:load [{:name :tools [names]}] :skip [{:name :reason}]}. Total on any
  input."
  [entries]
  (let [decided (mapv classify-entry (if (coll? entries) (vec entries) []))]
    {:load (mapv second (filter #(= :load (first %)) decided))
     :skip (mapv second (filter #(= :skip (first %)) decided))}))

(defn tool-spec-for
  "One cell tool as a tool-spec map (the shape faraday.harness.tools renders):
  the tool's namespaced name, a desc naming the cell that provides it, and an
  empty object parameters schema. Total."
  [cell-name tool-name]
  {:name tool-name
   :desc (str "cell " cell-name " provides " tool-name)
   :args "{}"
   :parameters {:type "object" :properties {}}})

(defn tool-specs-for
  "A loading cell's tools as tool-spec maps, in :tools order. Total."
  [{:keys [name tools]}]
  (mapv #(tool-spec-for name %) tools))
