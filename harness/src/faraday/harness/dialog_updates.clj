(ns faraday.harness.dialog-updates
  "Update-layer factory for the dialog cursor/navigation group.
   chat-app builds these handlers over an explicit context (the dialog atom,
   the resolved settings atom, and the settings apply-settings! handler)
   instead of closing over the whole chat-app environment, so the update layer
   can be lifted out of the component one group at a time."
  (:require [faraday.harness.dialog :as dialog]
            [faraday.harness.settings :as settings]))

(defn make-dialog-handlers
  "Build the dialog navigation update group over an explicit context map.
   Keys: :dialog (dialog atom), :settings-cfg (resolved settings atom),
   :apply-settings! (settings persist+apply handler).
   Returns {:close-dialog! :selected-dialog-item! :toggle-settings-row! :step-settings-row!}."
  [{:keys [dialog settings-cfg apply-settings!]}]
  (let [
        close-dialog!
        (fn [] (reset! dialog nil))
        selected-dialog-item!
        ;; The item under the dialog's cursor, in the filtered list the view
        ;; renders, so :activate and :toggle act on exactly what is on screen.
        (fn []
          (let [items (dialog/filter-items (:items @dialog) (:filter @dialog))]
            (nth items (:selected @dialog) nil)))
        toggle-settings-row!
        ;; Space on a /settings toggle row flips it by :path (the filtered index
        ;; does not match the source map, so index-based toggle would hit the
        ;; wrong row), then persists — the same path edit enter performs.
        (fn []
          (when-let [it (selected-dialog-item!)]
            (when (= :toggle (:kind it))
              (apply-settings! (settings/toggle-at-path @settings-cfg (:path it))
                               (:path it)))))
        step-settings-row!
        ;; Left/right on a /settings integer row steps its value by :path and
        ;; persists — the same apply-settings! path toggles and edits use.
        ;; Float and string rows are left to the value editor.
        (fn [delta]
          (when-let [it (selected-dialog-item!)]
            (when (and (= :value (:kind it)) (:path it)
                       (integer? (get-in @settings-cfg (:path it))))
              (apply-settings! (settings/step-at-path @settings-cfg (:path it) delta)
                               (:path it)))))
      ]
    {:close-dialog! close-dialog!
     :selected-dialog-item! selected-dialog-item!
     :toggle-settings-row! toggle-settings-row!
     :step-settings-row! step-settings-row!}))
