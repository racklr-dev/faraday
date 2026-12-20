(ns faraday.harness.views
  "Composable view components for the harness TUI.

  Each public function is a pure view of one region of the window: it takes the
  state that region needs as a props map and returns the hiccup widget for that
  region. faraday.harness.app dereferences its atoms once and composes these
  into the full window, so a region can be restyled or re-arranged here without
  reaching into the rest of the tree - the view layer of the model/view/update
  split the harness TUI is being moved onto."
  (:require [faraday.harness.render :as render]
            [faraday.harness.thought :as thought]
            [faraday.board.routes :as br]
            [faraday.harness.splash :as splash]
            [faraday.harness.status :as status]
            [faraday.themes :as themes]))

(defn reasoning-pane
  "The dedicated live reasoning pane: a slab above the transcript showing the
  thought as it streams - markdown-styled, the last `thought/pane-rows` rows -
  so the operator can follow the reasoning while it arrives. nil when there is
  no live thought."
  [{:keys [thinking wrap]}]
  (when (seq thinking)
    [:box {:bg (themes/color :code-slab) :hexpand true}
     [:vbox {:spacing 0 :padding [0 1 0 1]}
      (map render/segment-hiccup
           (thought/pane-segments {:text thinking :cols wrap}))]]))

(defn transcript-area
  "The scrolling transcript region. With no messages yet it shows the splash;
  otherwise the cached transcript view. Props: messages thinking answer eval
  expanded wrap splash-frame cols rows."
  [{:keys [messages thinking answer eval expanded wrap splash-frame cols rows]}]
  [:vbox {:spacing 0 :vexpand true}
   (when (seq thinking)
     (reasoning-pane {:thinking thinking :wrap wrap}))
   [:scroll {:orientation :vertical :vexpand true}
    (if (empty? messages)
      [:splash {:frame splash-frame
                :welcome? true
                ;; the full terminal width: the widget centres the strike in
                ;; whatever rect it is given, so a narrower request would put
                ;; the word left of the screen's own centre
                :width-request (or cols 92)
                :height-request (max splash/ch (- (or rows 24) 6))}]
      (render/transcript-view-cached messages thinking answer eval expanded wrap))]])

(defn status-bar
  "The status row above the composer: a spinner while a turn runs, or the boot
  indicator while the sandbox warms, then the model readout and the hint/toast
  label. Props: busy? tick messages thinking answer boot model hist-idx
  user-count pending? follow? toast copied."
  [{:keys [busy? tick messages thinking answer boot model hist-idx user-count
           pending? follow? toast copied]}]
  [:hbox {:spacing 2 :margin [1 0 0 0]}
   (if busy?
     [:spinner {:tick tick
                :label (status/status-phase {:messages messages
                                             :thinking thinking
                                             :answer answer})
                :color (themes/color :tool)}]
     ;; the boot sequence renders here, not on the terminal: while the sandbox
     ;; warms the indicator cycles the boot stage, and only once the guest is up
     ;; does it settle to ready.
     (cond
       (and boot (not (:done? boot)))
       [:spinner {:tick tick
                  :label (if-let [e (:error boot)]
                           (str "○ boot failed — " e)
                           (str "○ boot " (or (:stage boot) "starting") "…"))
                  :color (themes/color (if (:error boot) :danger :tool))}]
       :else
       [:label {:label "● ready" :color (themes/color :assistant) :bold true}]))
   [:label {:label (str "model " (or model "faraday"))
            :color (themes/color :muted) :dim true}]
   (let [recall-hint (when (some? hist-idx)
                       (str "recall " (inc hist-idx) "/" user-count
                            " · ctrl+n newer · ctrl+p older"))
         pending-hint (when pending? "staged — edit or clear to cancel")
         follow-hint (when-not follow? "scrolled up — Home top · End/pgdn re-follow")
         active (or toast copied recall-hint pending-hint follow-hint)]
     [:label {:label (or active
                         "ctrl+c quit · / command · ctrl+x copy · ctrl+p/n recall · ↑/↓ scroll")
              :color (if active (themes/color :assistant) (themes/color :muted))
              :dim (not active)
              :halign :end :hexpand true}])])

(defn composer-row
  "The input row: prompt glyph, the entry, and the busy dot. Props: draft busy?
  cols follow? on-change on-activate."
  [{:keys [draft busy? cols follow? on-change on-activate]}]
  [:hbox {:bg (themes/color :composer) :hexpand true :spacing 1
          :margin [1 0 1 0] :padding [0 1]}
   [:label {:label "›" :color (themes/color :accent) :bold true}]
   ;; The entry is always focused and a focused glimmer-tui entry paints reverse
   ;; video, so pre-invert its colours: reverse then resolves back to
   ;; light-on-composer instead of a white input bar. :composer wraps and grows
   ;; to five rows, then follows its tail; :entry is a single-line field that
   ;; scrolls the beginning off the left. glimmer-tui measures bottom-up and
   ;; never tells a widget the width it was given, so the row count is computed
   ;; from this width request - the live terminal less the prompt glyph and the
   ;; status dot.
   [:composer {:text draft
               :placeholder (if busy? "Type to steer" "Ready")
               :width-request (max 20 (- (or cols 92) 4))
               :hexpand true :autofocus true
               :color (themes/color :composer) :bg (themes/color :body)
               :on-change on-change
               ;; ctrl+arrow travels a whole word, the way every terminal does.
               ;; glimmer-tui binds word motion to alt+b/alt+f alone, and a
               ;; ctrl-modified arrow matches nothing there: match-one? asks that
               ;; the event's mods be exactly the spec's, so right never takes
               ;; ctrl+right and the field just declines the key. Bind it here.
               ;; merge-bindings REPLACES an action's spec rather than adding to
               ;; it, so alt+b/alt+f stay listed alongside.
               :keys (merge {:backward-word ["alt+b" "ctrl+left"]
                             :forward-word  ["alt+f" "ctrl+right"]}
                            (when-not follow?
                              {:cursor-start ["ctrl+a"] :cursor-end ["ctrl+e"]}))
               :on-activate on-activate}]
   [:label {:label (if busy? "●" "○")
            :color (if busy? (themes/color :tool) (themes/color :muted))
            :bold true}]])

(defn footer-bar
  "The bottom chrome bar: the single-line readout of branch, thread, cwd, usage,
  context and model. Props: branch thread-id cwd usage ctx model."
  [{:keys [branch thread-id cwd usage ctx model]}]
  [:hbox {:bg (themes/color :chrome-bar) :hexpand true :spacing 2 :padding [0 1]}
   [:label {:label (render/footer-readout {:branch branch
                                           :thread-id thread-id
                                           :cwd cwd
                                           :usage usage
                                           :ctx ctx
                                           :model model})
            :color (themes/color :chrome) :hexpand true}]])

(defn tab-bar
  "The tab bar across the top of the TUI: one clickable button per route in the
  shared board route table — the same table the console's tab bar renders, so
  the two surfaces cannot drift. The active tab is highlighted. Props: view
  on-select (fn [page-key])."
  [{:keys [view on-select] :or {on-select identity}}]
  [:hbox {:bg (themes/color :chrome-bar) :spacing 1}
   (for [r br/routes]
     ^{:key (:page r)}
     [:button {:label (str (when (= (:page r) view) "▸ ") (:label r))
               :on-click (fn [& _] (on-select (:page r)))
               :bold (= (:page r) view)
               :dim (not (= (:page r) view))
               :color (themes/color (if (= (:page r) view) :accent :muted))}])])

(defn list-view
  "A read-only list for the non-chat tabs: a title line, one line per item,
  and an optional footer hint. Props: title items (strings) footer sel — the
  selected row index, marked with ▸ when given."
  [{:keys [title items footer sel]}]
  [:vbox {:vexpand true :spacing 0 :padding [0 0 0 1]}
   [:label {:label (str title) :color (themes/color :accent) :bold true}]
   (for [^int i (range (count items))]
     ^{:key i}
     [:label {:label (str (when (= sel i) "▸ ") "  " (nth items i))
              :color (themes/color (if (= sel i) :accent :chrome))
              :bold (= sel i)}])
   (when footer
     ^{:key :footer}
     [:label {:label (str "  " footer) :color (themes/color :muted) :dim true}])])

(defn board-view
  "The board tab as kanban columns: one vbox per status, header + its task rows,
  side by side — the TUI library's own boxes, not a flat list. Props: rows
  (task-row maps), sel."
  [{:keys [rows]}]
  (let [cols (group-by :status rows)]
    [:hbox {:vexpand true :spacing 2 :padding [0 0 0 1]}
     (for [[status ^int ci] (map vector (keys cols) (range))]
       ^{:key status}
       [:vbox {:spacing 0}
        [:label {:label (str (name (or status :?))) :color (themes/color :accent) :bold true}]
        (for [^int i (range (count (get cols status)))]
          ^{:key i}
          [:label {:label (str "  " (:title (nth (get cols status) i)))
                   :color (themes/color :chrome)}])])]))