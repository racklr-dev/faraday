;; faraday.harness.writ-mycelium — run a writ behaviour spec's graph as a
;; mycelium workflow.
;;
;; writ's behaviour graph maps each step to {outcome next-step-or-outcome};
;; mycelium's manifest maps each cell to {label target} edges with dispatch
;; predicates over the accumulating data map. The two are the same state
;; machine in two notations, so this turns one into the other: one cell per
;; step, the handler calling the step fn and stashing [outcome value] as
;; :outcome/:value, dispatches picking the edge by :outcome. A target that is
;; not a step name is an outcome of the spec: the edge goes to :end.
;;
;; The laws stay in writ — they check the step fns, which stay pure. Mycelium
;; supplies the runtime: routing, the trace, resource injection, the malli
;; boundary. Neither side mentions the other: the cells never require writ,
;; and the spec never names a cell.
(ns faraday.harness.writ-mycelium
  (:require [mycelium.cell :as cell]))

;; The cell name a step runs under. The entry step is :start (mycelium's
;; entry cell); the rest are namespaced by their step name.
(defn cell-name [step] (keyword "writ-step" (name step)))

;; A dispatch entry: [label pred], first match wins, the label being the
;; outcome keyword the step returned.
(defn- dispatch-pair [outcome]
  [outcome (fn [d] (= outcome (:outcome d)))])

;; One step as a mycelium cell spec. The step fn takes the data map (or, with
;; :args, the values those keys name, pulled from the data map) and returns
;; [outcome value]; the cell stashes both, so dispatch routes on :outcome and
;; later steps read :value. Mycelium resolves cells through the registry, so
;; each step is registered under its cell name by register! below.
(defn- step-cell [cell-id step-def]
  {:id      cell-id
   :handler (fn [_resources data]
              (let [[outcome value] (if-let [args (:args step-def)]
                                      (apply (:fn step-def) (map args data))
                                      ((:fn step-def) data))]
                (assoc (cond-> data (map? value) (merge value))
                  :outcome outcome :value value)))
   :schema  {:input [:map] :output [:map]}})

;; Register every step's cell under its cell name, so the manifest's keyword
;; cell-refs resolve. Re-registering a step replaces its spec (defmethod on
;; the same dispatch value), which is what a spec edit wants.
(defn register! [steps]
  (doseq [[step step-def] steps]
    (defmethod cell/cell-spec (cell-name step) [_] (step-cell (cell-name step) step-def)))
  nil)

;; The manifest for a writ behaviour graph. `graph` is the ordered pairs the
;; graph macro registers — [[step {outcome target} ...] ...] — `steps` maps
;; each step to {:fn step-fn :args [data-keys]}, `entry` is the first step.
;; Targets that name a step become edges to that cell; any other target is an
;; outcome of the spec and ends the run at :end.
(defn manifest [graph steps entry]
  (let [step-names (set (keys steps))
        name-of (fn [step] (if (= step entry) :start (cell-name step)))
        cells (into {:start (cell-name entry)}
                    (map (fn [[step _]] [(name-of step) (cell-name step)])
                         (rest graph)))
        edges (into {}
                    (map (fn [[step outs]]
                           [(name-of step)
                            (into {} (map (fn [[o t]] [o (if (step-names t) (name-of t) :end)])
                                          outs))])
                         graph))
        dispatches (into {}
                         (map (fn [[step outs]] [(name-of step) (mapv dispatch-pair (keys outs))])
                              graph))]
    {:cells cells :edges edges :dispatches dispatches}))
