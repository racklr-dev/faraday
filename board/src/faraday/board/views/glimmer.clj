;; faraday.board.views.glimmer — the dashboard in glimmer-widget vocabulary
;; for the terminal client. One section per console tab; two entry points share
;; them: app (direct glimmer-tui, :view ratom) and live-region (datastar EDN,
;; $view-gated).
;;
;; M2 (nc-2859): the navigation is the typed route table (faraday.board.routes)
;; — one table, both surfaces. nav-items, app's dispatch, and live-region's
;; dispatch all derive from routes/routes, so the browser tab bar and the
;; terminal nav can never drift. The seven tabs carry the sections the console
;; had: the nine former views fold into them (board subsumes the control-plane
;; dashboard; chats is the conversation surface; runs/sandboxes/cells keep their
;; sections; workflows is the workloads surface over §10's workflow-view; settings
;; is new), so the lockstep canary pins route pages == view keys == sections.
(ns faraday.board.views.glimmer
  (:require [clojure.string :as str]
            [glimmer-tui.keys :as keys]
            [faraday.board.routes :as routes]
            [faraday.mycelium.graph :as mg]
            [faraday.mycelium.layout :as ml]
            [graph-viz.core :as gv]))

(defn- run-line [r]
  (str "  " (:agent r) "  " (:tool r) "  "
       (subs (str (:argv r)) 0 (min 52 (count (str (:argv r)))))
       "  → " (:status r)))

;; ---- section builders (the console's content, unchanged in substance) --------

(defn- overview-block [b]
  (let [{:keys [plane pool runs gate faults]} b]
    [:vbox {:spacing 0}
     [:label {:label (str " plane   cpu " (get-in plane [:used :cpu]) "/" (get-in plane [:budget :cpu])
                          "   mem " (get-in plane [:used :mem-mb]) "/" (get-in plane [:budget :mem-mb])
                          "   granted " (:granted plane) "   waiting " (:waiting plane))}]
     [:label {:label (str " pool    warm " (:warm pool) "/" (:total pool)
                          "   snapshots " (:snapshots pool))}]
     [:label {:label (str " gate    " (count gate) " decisions   runs " (count runs))}]
     (when-let [f (first faults)]
       [:label {:label (str " fault   " (:agent f) "  " (:error f)) :color :bright-red}])]))

(defn- agents-block [b]
  (let [agents (set (map :owner (:runs b)))]
    (into [:vbox {:spacing 0}]
          (if (empty? agents)
            [[:label {:label "(no agents yet)" :dim true}]]
            (mapv (fn [a] [:label {:label (str "  " a) :bold true}]) agents)))))

(defn- gate-block [b]
  (let [gate (:gate b)]
    [:frame {:label " gate decisions " :border :rounded :vexpand true :margin [0 1]}
     [:scroll {:orientation :vertical :vexpand true}
      (into [:vbox {:spacing 0}]
            (if (empty? gate)
              [[:label {:label "(no decisions yet)" :dim true}]]
              (mapv (fn [g] [:label {:label (str "  " (:principal g) "  " (:action g)
                                                 "  " (:resource g) "  → " (:decision g))}])
                    gate)))]]))

(defn- policy-block [b]
  (let [ps (:policies b)]
    [:frame {:label " cedar policies " :border :rounded :vexpand true :margin [0 1]}
     [:scroll {:orientation :vertical :vexpand true}
      (into [:vbox {:spacing 0}]
            (if (empty? ps)
              [[:label {:label "(no policies)" :dim true}]]
              (mapv (fn [p] [:label {:label (str "  " (subs p 0 (min 64 (count p))))}]) ps)))]]))

(defn- egress-block [b]
  (let [es (:egress b)]
    (into [:vbox {:spacing 0}]
          (if (empty? es)
            [[:label {:label "(no egress configs)" :dim true}]]
            (mapv (fn [e] [:label {:label (str "  " (:egress-id e) "  (default " (or (:default e) "deny") ")")}]) es)))))

(defn- bench-block [b]
  (let [bench (:bench b)]
    [:vbox {:spacing 0}
     (if bench
       [:label {:label (str "  benchmark updated " (:updated-ms bench)
                            "  — " (count (or (:waves bench) [])) " waves")}]
       [:label {:label "(no benchmark results yet)" :dim true}])]))

;; ---- the six tab sections ----------------------------------------------------

(defn- chat-message-line [m]
  (let [role (name (or (:role m) "?"))
        body (cond
               (:content m) (str (:content m))
               (:name m) (str (:name m) " " (pr-str (:args m)))
               :else "")]
    (str "  " role "  " (subs body 0 (min 80 (count body))))))

(defn- composer-line
  "The composer's surface under a chat's transcript (M4, nc-BD41): the pending
  tool approval and the attachments riding the next prompt, on one dim line.
  The composer store is separate from the chat store (keyed by chat id), so a
  chat with no composer yet draws no line."
  [comp]
  (when (map? comp)
    (let [a (:approval comp)
          approval (when (and (map? a) (= :pending (:status a)))
                     (str "approval " (or (:tool a) "tool") " - pending"))
          attached (when (seq (:attachments comp))
                     (str "attached " (str/join ", " (map (comp str :path) (:attachments comp)))))]
      (when (or approval attached)
        [:label {:label (str "  " (str/join "  |  " (remove nil? [approval attached])))
                 :dim true}]))))

(defn- chat-frame [c comp]
  [:frame {:label (str " " (:id c) "  " (name (or (:turn c) :idle)) " ")
           :border :rounded :margin [0 1]}
   [:scroll {:orientation :vertical}
    [:vbox {:spacing 0}
     (mapv (fn [m] [:label {:label (chat-message-line m)}]) (or (:messages c) []))
     (when-let [t (:thinking c)] [:label {:label (str "  thinking  " t) :dim true}])
     (when-let [a (:answer c)] [:label {:label (str "  answer  " a)}])
     (when-let [e (:eval c)] [:label {:label (str "  eval  " e) :dim true}])
     (when-let [s (seq (:steered c))]
       [:label {:label (str "  steered  " (str/join ", " s)) :dim true}])
     (composer-line comp)]]])

(defn chats-section
  "The conversation surface (M3, nc-D613): the flat multi-chat store - one frame
  per chat with its transcript, the live thinking/answer/eval regions, and the
  composer's pending approval and attachments (M4, nc-BD41). The console's chat
  handler (faraday.console.chat) drives these through the board's
  chat mutators; the store rides the board ratom, so wrap-datastar streams every
  fold to the open tabs."
  [b]
  (let [chat-map (or (get-in b [:chats :chats]) {})
        comp-map (or (get-in b [:composer :composers]) {})
        chats (sort-by :id (or (vals chat-map) []))]
    [:vbox {:spacing 0}
     (if (empty? chats)
       [[:label {:label "(no chats yet)" :dim true}]]
       (mapv (fn [c] (chat-frame c (get comp-map (:id c)))) chats))]))

(defn runs-section
  "The run timeline: one line per recorded run."
  [b]
  (let [runs (:runs b)]
    [:frame {:label " runs " :border :rounded :vexpand true :margin [0 1]}
     [:scroll {:orientation :vertical :vexpand true}
      (into [:vbox {:spacing 0}]
            (if (empty? runs)
              [[:label {:label "(no runs yet)" :dim true}]]
              (mapv (fn [r] [:label {:label (run-line r)}]) runs)))]]))

(defn sandboxes-section
  "The sandbox pool: warm/total/snapshot counts and each sandbox's state."
  [b]
  (let [pool (:pool b)]
    [:vbox {:spacing 0}
     [:label {:label (str " pool: warm " (:warm pool) " / total " (:total pool)
                          "   snapshots " (:snapshots pool))}]
     (into [:vbox {:spacing 0}]
           (if (empty? (:sandboxes pool))
             [[:label {:label "(no sandboxes)" :dim true}]]
             (mapv (fn [s] [:label {:label (str "  " (:id s) "  " (:state s))}]) (:sandboxes pool))))]))

(defn graph-lines
  "A workflow's graph as one line per edge: `from --label--> to`, the label
  omitted for an unconditional edge. faraday.mycelium.graph reads the manifest in
  either form mycelium accepts — the :pipeline shorthand or :edges + :dispatches
  — expanding a pipeline the way mycelium does, so this is the graph mycelium
  runs and not a description of it."
  [w]
  (mapv (fn [{:keys [from label to]}]
          (str "  " (name from) (if label (str " --" (name label) "--> ") (str " --> "))
               (name to)))
        (:edges (mg/graph (:workflow (:manifest w))))))

(defn- edge-path
  "One edge as a cubic curve from the source's right edge to the target's left
  edge. The control points sit half the gap apart, so a short edge still reads as
  a curve rather than a straight line and a long one does not loop."
  [{:keys [x1 y1 x2 y2]}]
  (let [dx (max 40 (/ (- x2 x1) 2))]
    (str "M " x1 " " y1 " C " (+ x1 dx) " " y1 ", " (- x2 dx) " " y2 ", " x2 " " y2)))

(defn node-class
  "A cell's state class given the run it belongs to. The graph then answers
  \"what is happening\" at a glance instead of the operator reading a status
  column: the cell a run is on is where the eye goes, a finished run is green
  through, a failed one red, and a halted one amber exactly where it stopped —
  which is also where a resume would pick up."
  [n run]
  (cond
    (nil? run) ""
    (= :running (:status run)) (if (= (:name n) (:cell run)) "wf-current" "")
    (= :halted  (:status run)) (if (= (:name n) (:cell run)) "wf-stopped" "")
    (= :error   (:status run)) "wf-failed"
    (= :ok      (:status run)) "wf-done"
    :else ""))

(defn workflow-graph
  "A workflow drawn: one card per cell, placed by rank by
  faraday.mycelium.layout, with the dispatch labels on the edges that carry them
  and the entry mycelium roots at marked. This is the graph mycelium runs — the
  same edges faraday.mycelium.graph reads out of the manifest — so what an
  operator sees is what will execute, not an illustration of it."
  ([w] (workflow-graph w nil))
  ([w run]
  (let [l (ml/layout (mg/graph (:workflow (:manifest w))))]
    [:svg {:viewBox (str "0 0 " (:width l) " " (:height l))
           ;; the drawing's own size, so a two-cell workflow is not stretched to
           ;; the width of the page; max-width lets a wide one scale down
           :width (:width l) :height (:height l)
           :class "wf-graph"
           :preserveAspectRatio "xMinYMin meet"}
     ;; the label is a sibling of the path, not its child: <text> inside <path>
     ;; is not valid SVG and a browser will not draw it. Two dispatch labels
     ;; leaving one cell would land on top of each other, so a label steps down
     ;; by its position among the edges leaving the same cell.
     (mapv (fn [[i e]]
            (let [peers (keep-indexed (fn [k x] (when (= (:from x) (:from e)) k)) (:edges l))
                  step (* 11 (.indexOf peers i))]
              [:g {}
               [:path {:d (edge-path e) :fill "none" :class "wf-edge"}]
               (when (:label e)
                 [:text {:x (/ (+ (:x1 e) (:x2 e)) 2)
                         :y (+ (max 12 (- (:y1 e) 8)) step)
                         :text-anchor "middle"
                         :class "wf-label"}
                  (name (:label e))])]))
           (map-indexed vector (:edges l)))
     (mapv (fn [n]
            [:g {}
             [:rect {:x (:x n) :y (:y n) :width ml/cell-w :height ml/cell-h
                     :rx 8
                     :class (str "wf-node " (node-class n run)
                                 (when (:start? n) " wf-start"))}]
             [:text {:x (+ (:x n) 12) :y (+ (:y n) 27) :class "wf-name"}
              (name (:name n))]])
           (:nodes l))])))

(defn workflow-panel
  "One managed workflow: its id, whether it is paused, whether it will actually
  run, its DAG, and the runs recorded against it. This is the Workflows view's
  unit — the list Airflow shows, with the graph attached, so an operator can see
  what a workflow does without opening a second screen."
  [w runs]
  (let [id (:id w)
        mine (filter #(= id (:workflow-id %)) runs)
        last (peek (vec mine))]
    [:frame {:label (str " " (:name w) " ") :border :rounded :margin [0 1]}
     [:vbox {:spacing 0}
      [:label {:label (str "  id " id
                           (when (:paused? w) "   PAUSED")
                           (when (= :none (:form w)) "   (no graph declared)"))}]
      ;; driving it. Datastar's JavaScript expressions call a helper with an @
      ;; prefix — @post('/save') — which is NOT the (POST "/save") list form the
      ;; Clojure client writes; the v1.0.5 parser reads a bare list-call as a
      ;; malformed expression and fails the click with "Unexpected string". The
      ;; run lands in the board through track-workflow!, so the graph above
      ;; colours itself on the next frame without the view knowing a click
      ;; happened.
      [:hbox {:spacing 1}
       [:button {:label "run"
                 :data-on:click (str "@post('/workflows/run?id=" id "')")}]
       [:button {:label (if (:paused? w) "resume" "pause")
                 :data-on:click (str "@post('/workflows/pause?id=" id "')")}]]
      ;; the graph, rendered two ways by graph-viz from one source (mg/graph):
      ;; the run-state SVG (browser, coloured by the last run), a mermaid diagram
      ;; (browser — mermaid.js draws <pre class=mermaid>), and a terminal flow
      ;; tree (glimmer-tui/cui — the :pre is skipped there, and the flow-tree
      ;; labels are hidden in the browser by the tui-only class).
      (let [g (mg/graph (:workflow (:manifest w)))]
        (when (seq (:nodes g))
          [:vbox {:spacing 0}
           (workflow-graph w last)
           [:pre {:class "mermaid"} (gv/to-mermaid g)]
           (mapv (fn [l] [:label {:class "tui-only" :label l}])
                 (str/split-lines (gv/to-terminal g)))]))
      (if (empty? mine)
        [:label {:label "  (no runs)" :dim true}]
        [:label {:label (str "  runs " (count mine)
                              (when last
                                (str "   last " (name (or (:status last) :unknown))
                                     " on " (or (:cell last) "?")
                                     "  turns " (:turns last))))}])]]))

(defn workflows-section
  "The workloads view: every workflow in the store, its graph, and its runs —
  the management surface, not a log. Definitions come from the workflow store
  (faraday.harness.workflow-store) and runs from §10's workflow-view, projected
  by faraday.mycelium/workflow-state->board, so both surfaces render the same
  declared shapes."
  [b]
  (let [defs (:workflow-defs b)
        runs (vec (:workflows b))]
    [:frame {:label " workflows " :border :rounded :vexpand true :margin [0 1]}
     [:scroll {:orientation :vertical :vexpand true}
      (into [:vbox {:spacing 0}]
            (if (empty? defs)
              [[:label {:label "(no workflows in the store — faraday workflow save <id> adds one)" :dim true}]]
              (mapv (fn [w] (workflow-panel w runs)) defs)))]]))

(defn cells-section
  "The cells surface: the installed cells and what they provide. Workflows moved
  to their own tab — they are workloads, not cells — so this is the marketplace's
  seat, and M8 brings browse/install/enable over faraday.cells."
  [b]
  (let [cs (:cells b)]
    [:frame {:label " cells " :border :rounded :vexpand true :margin [0 1]}
     [:scroll {:orientation :vertical :vexpand true}
      (into [:vbox {:spacing 0}]
            (if (empty? cs)
              [[:label {:label "(no cells installed — faraday cells install <name>)" :dim true}]]
              (mapv (fn [c]
                      [:label {:label (str "  " (:name c) "  " (or (:version c) ""))}])
                    cs)))]]))

(defn board-section
  "The control-plane board: the overview dashboard folded with the gate, policy,
  egress, bench and agents the console used to keep as separate tabs — one
  scrollable board, problems first."
  [b]
  [:frame {:label " board " :border :rounded :vexpand true :margin [0 1]}
   [:scroll {:orientation :vertical :vexpand true}
    [:vbox {:spacing 0}
     (overview-block b)
     (agents-block b)
     (gate-block b)
     (policy-block b)
     (egress-block b)
     (bench-block b)]]])

(defn settings-section
  "The console's settings: the runtime image, the default egress, and the last
  board notice. Read-only today; M4/M5 grow the editable composer + control
  plane here."
  [b]
  [:vbox {:spacing 0}
   [:label {:label (str " image      " (or (:image b) "(none)"))}]
   [:label {:label (str " egress     " (let [d (first (filter :default (:egress b)))]
                                          (or (:egress-id d) "(deny by default)")))}]
   [:label {:label (str " notice     " (or (:notice b) "(none)"))}]])

;; ---- the single view table: derived from the typed route table ---------------
;; One source of truth for every tab surface. The sections map keys each route
;; page to its section fn; views/nav-items derive from routes/routes, so the tab
;; bar renders from the route table and the three surfaces cannot drift.
(def sections
  {:chats     chats-section
   :runs      runs-section
   :sandboxes sandboxes-section
   :cells     cells-section
   :workflows workflows-section
   :board     board-section
   :settings  settings-section})

(def views
  "The view table: [view-key nav-label section-fn] per route tab, in nav order.
  The view key is the route page's name; the label is the route's tab caption."
  (mapv (fn [r]
          [(name (:page r)) (:label r) (get sections (:page r))])
        routes/routes))

(def nav-items (mapv (fn [[k label _]] [k label]) views))
(def ^:private section-fns (into {} (map (fn [[k _ f]] [k f]) views)))

(defn cycle-view
  "The view one step `dir` (+1 next, -1 prev) from `current`, cycling the nav.
  An unknown `current` starts from the first view."
  [current dir]
  (let [ks (mapv first nav-items)
        i (max 0 (.indexOf ks current))]
    (nth ks (mod (+ i dir) (count ks)))))

(defn app
  "The direct glimmer-tui console: a :view ratom, tab buttons with :on-click,
  and the active section only."
  [b view]
  [:vbox {:spacing 0
          ;; alt+n / alt+p cycle the views, emacs-style: the focused widget
          ;; declines them, so they bubble to this root box's :on-key.
          :on-key (fn [event]
                    (cond
                      (keys/match? event "alt+n") (do (swap! view cycle-view 1) true)
                      (keys/match? event "alt+p") (do (swap! view cycle-view -1) true)
                      :else nil))}
   [:label {:label " faraday console " :bold true :color :bright-cyan}]
   [:hbox {:spacing 1 :margin [0 1]}
    (for [[k label] nav-items]
      [:button {:label label :on-click #(reset! view k)}])]
   (if-let [f (get section-fns @view)]
     (f b)
     [:label {:label "unknown view"}])])

(defn live-region
  "The datastar EDN hiccup (all sections, gated by client-side $view)."
  [b]
  [:vbox {:id "app" :spacing 0}
   [:label {:label " faraday console " :bold true :color :bright-cyan}]
   [:hbox {:spacing 1 :margin [0 1]}
    (for [[k label] nav-items]
      [:button {:label label :data-on:click (str "$view = '" k "'")}])]
   (for [[k _] nav-items]
     (with-meta ((get section-fns k) b) {:data-show (str "$view == '" k "'")}))])
