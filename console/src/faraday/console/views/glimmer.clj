;; faraday.console.views.glimmer — the dashboard in glimmer-widget vocabulary
;; for the terminal client. One section per browser tab; two entry points share
;; them: app (direct glimmer-tui, :view ratom) and live-region (datastar EDN,
;; $view-gated).
(ns faraday.console.views.glimmer
  (:require [clojure.string :as str]
            [glimmer-tui.keys :as keys]))

(defn- run-line [r]
  (str "  " (:agent r) "  " (:tool r) "  "
       (subs (str (:argv r)) 0 (min 52 (count (str (:argv r)))))
       "  → " (:status r)))

(defn overview-section [b]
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

(defn runs-section [b]
  (let [runs (:runs b)]
    [:frame {:label " runs " :border :rounded :vexpand true :margin [0 1]}
     [:scroll {:orientation :vertical :vexpand true}
      (into [:vbox {:spacing 0}]
            (if (empty? runs)
              [[:label {:label "(no runs yet)" :dim true}]]
              (mapv (fn [r] [:label {:label (run-line r)}]) runs)))]]))

(defn agents-section [b]
  (let [agents (set (map :owner (:runs b)))]
    [:vbox {:spacing 0}
     (into [:vbox {:spacing 0}]
           (if (empty? agents)
             [[:label {:label "(no agents yet)" :dim true}]]
             (mapv (fn [a] [:label {:label (str "  " a) :bold true}]) agents)))]))

(defn threads-section [b]
  (let [calls (:calls b)
        grouped (group-by :thread-id calls)
        detail (:thread-detail b)
        msg-line (fn [m]
                   (let [p (pr-str (or (:payload m) ""))]
                     (str "  " (or (:kind m) "") " " (subs p 0 (min 60 (count p))))))]
    [:vbox {:spacing 0}
     (into [:vbox {:spacing 0}]
           (if (empty? grouped)
             [[:label {:label "(no threads yet)" :dim true}]]
             (mapv (fn [[tid rs]]
                     [:label {:label (str "  " tid "  (" (count rs) ")  " (:agent (first rs)))}])
                   grouped)))
     (when detail
       [:frame {:label (str " thread " (:thread-id detail) " ") :border :rounded :vexpand true :margin [0 1]}
        [:scroll {:orientation :vertical :vexpand true}
         (into [:vbox {:spacing 0}]
               (mapv (fn [m] [:label {:label (msg-line m)}]) (:msgs detail)))]])]))

(defn- workflow-line [w]
  (str "  " (:name w)
       "  [" (:workflow-id w) "]"
       "  " (name (or (:status w) :unknown))
       (when (:cell w) (str "  cell=" (name (:cell w))))
       "  turns=" (or (:turns w) 0)
       (when-let [cs (seq (:open-circuits w))]
         (str "  open=" (str/join "," (map name cs))))
       (when-let [d (:last-decision w)]
         (str "  " (name (or (:verdict d) :fail)) "@" (name (or (:cell d) :?))))))

(defn workflows-section [b]
  (let [ws (:workflows b)]
    [:frame {:label " workflows " :border :rounded :vexpand true :margin [0 1]}
     [:scroll {:orientation :vertical :vexpand true}
      (into [:vbox {:spacing 0}]
            (if (empty? ws)
              [[:label {:label "(no workflows yet)" :dim true}]]
              (mapv (fn [w] [:label {:label (workflow-line w)}]) ws)))]]))

(defn vms-section [b]
  (let [pool (:pool b)]
    [:vbox {:spacing 0}
     [:label {:label (str " pool: warm " (:warm pool) " / total " (:total pool)
                          "   snapshots " (:snapshots pool))}]
     (into [:vbox {:spacing 0}]
           (if (empty? (:sandboxes pool))
             [[:label {:label "(no sandboxes)" :dim true}]]
             (mapv (fn [s] [:label {:label (str "  " (:id s) "  " (:state s))}]) (:sandboxes pool))))]))

(defn gate-section [b]
  (let [gate (:gate b)]
    [:frame {:label " gate decisions " :border :rounded :vexpand true :margin [0 1]}
     [:scroll {:orientation :vertical :vexpand true}
      (into [:vbox {:spacing 0}]
            (if (empty? gate)
              [[:label {:label "(no decisions yet)" :dim true}]]
              (mapv (fn [g] [:label {:label (str "  " (:principal g) "  " (:action g)
                                                 "  " (:resource g) "  → " (:decision g))}])
                    gate)))]]))

(defn policy-section [b]
  (let [ps (:policies b)]
    [:frame {:label " cedar policies " :border :rounded :vexpand true :margin [0 1]}
     [:scroll {:orientation :vertical :vexpand true}
      (into [:vbox {:spacing 0}]
            (if (empty? ps)
              [[:label {:label "(no policies)" :dim true}]]
              (mapv (fn [p] [:label {:label (str "  " (subs p 0 (min 64 (count p))))}]) ps)))]]))

(defn egress-section [b]
  (let [es (:egress b)]
    [:vbox {:spacing 0}
     (into [:vbox {:spacing 0}]
           (if (empty? es)
             [[:label {:label "(no egress configs)" :dim true}]]
             (mapv (fn [e] [:label {:label (str "  " (:egress-id e) "  (default " (or (:default e) "deny") ")")}]) es)))]))

(defn bench-section [b]
  (let [bench (:bench b)]
    [:vbox {:spacing 0}
     (if bench
       [:label {:label (str "  benchmark updated " (:updated-ms bench)
                            "  — " (count (or (:waves bench) [])) " waves")}]
       [:label {:label "(no benchmark results yet)" :dim true}])]))

;; ---- the single view table: key + nav label + section fn -------------------
;; One source of truth for every tab surface. nav-items (the tab buttons +
;; cycle-view), app's dispatch, and live-region's dispatch all derive from it,
;; so the three can never drift — a view listed here that lacks a section fn
;; won't compile, and the lockstep canary (tabs_test.clj) pins the key set.
(def views
  [["overview" "Overview" overview-section]
   ["runs" "Runs" runs-section]
   ["agents" "Agents" agents-section]
   ["threads" "Threads" threads-section]
   ["workflows" "Workflows" workflows-section]
   ["vms" "VMs" vms-section]
   ["policy" "Policy" policy-section]
   ["egress" "Egress" egress-section]
   ["bench" "Bench" bench-section]])

(def nav-items (mapv (fn [[k label _]] [k label]) views))
(def ^:private sections (into {} (map (fn [[k _ f]] [k f]) views)))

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
   (if-let [f (get sections @view)]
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
     (with-meta ((get sections k) b) {:data-show (str "$view == '" k "'")}))])
