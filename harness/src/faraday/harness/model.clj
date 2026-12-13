(ns faraday.harness.model
  "The state model of the harness chat TUI.

  This is the model half of the model/view/update split the TUI is moving
  onto: faraday.harness.views is the view, and faraday.harness.app holds the
  update handlers. What lives here is the UI-side state - the atoms the
  composer, picker, dialogs and status row read and write - plus the pure
  reads over the transcript. Keeping the state shape in one named place lets
  the update handlers be expressed against the model rather than reaching into
  a closure, and lets the pure reads be tested without a terminal."
  (:require [glimmer.ratom :as r]))

(defn make-ui-state
  "The UI-side state atoms of the chat TUI, as one map. `full-cfg` seeds the
  settings editor (:settings-cfg); every other atom starts idle. The turn
  model itself (messages, busy?, error, ...) is faraday.harness.app's
  chat-session and is deliberately NOT repeated here - these are only the
  atoms the chrome and the composer own."
  [full-cfg]
  {:pending?      (r/atom false)   ; a draft is staged, waiting for the next step boundary
   :follow?       (r/atom true)    ; the transcript tail-locks until the operator scrolls up
   :draft         (r/atom "")      ; the composer's text
   :picker        (r/atom {:open? false :selected 0}) ; the command picker
   :toast         (r/atom nil)     ; the transient status-line message
   :dialog        (r/atom nil)     ; the open sheet / picker / confirm, or nil
   :settings-cfg  (r/atom full-cfg) ; the live settings the editor mutates
   :hist-idx      (r/atom nil)     ; recall cursor into the user turns, or nil
   :tick          (r/atom 0)       ; spinner animation frame
   :splash-t0     (atom nil)       ; splash wall-clock origin
   :splash-ms     (r/atom 0)       ; splash elapsed milliseconds
   :expanded      (r/atom #{})     ; ids of expanded transcript entries
   :copied        (r/atom nil)})   ; the last copy confirmation, or nil

(defn user-texts
  "The user turns of a transcript, in order, as plain strings. Pure: the
  transcript in, the operator's words out - no atom, no terminal."
  [messages]
  (vec (keep (fn [e]
              (when (= :user (:role e))
                (or (:content e) (:text e))))
           messages)))


(defn model-rows
  "One row per provider alias for the /models dialog; the active chat provider
  is checked. Pure: the settings map in, the rows out."
  [settings]
  (let [providers (:providers settings)
        active (or (get-in settings [:chat :provider]) :deepseek)]
    (mapv (fn [[alias p]]
            {:label (str (if (= alias active) "✓ " "  ") (name alias))
             :value (str (or (:model p) "") " @ " (or (:base-url p) ""))
             :id alias})
          (sort-by key providers))))

(defn effort-rows
  "The reasoning rungs the /think dialog offers (low/high/max), the active one
  checked. Pure: the chat cfg in, the rows out."
  [cfg]
  (let [active (or (:reasoning cfg) "high")]
    (mapv (fn [r]
            {:label (str (if (= r active) "✓ " "  ") r)
             :value (case r
                      "low" "quick, fewer tokens"
                      "high" "provider default"
                      "max" "deepest reasoning")
             :id r})
          ["low" "high" "max"])))
