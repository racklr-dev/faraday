(ns faraday.harness.settings-updates
  "Update-layer factory for the settings dialog group.
   chat-app builds these handlers over an explicit context (the settings + cfg
   atoms, the dialog atom, the CLI opts, and the flash! toast fn) instead of
   closing over the whole chat-app environment, so the update layer can be
   lifted out of the component one group at a time."
  (:require [clojure.string :as str]
            [faraday.harness.config :as config]
            [faraday.harness.llm :as llm]
            [faraday.harness.settings :as settings]))

(defn make-settings-handlers
  "Build the settings update group over an explicit context map.
   Keys: :settings-cfg (resolved settings atom), :cfg (live chat cfg atom),
   :dialog (settings dialog atom), :opts (CLI/opts map), :flash! (toast fn).
   Returns {:save-settings! :apply-settings! :commit-edit! :cancel-edit!}."
  [{:keys [settings-cfg cfg dialog opts flash!]}]
  (let [
        save-settings!
        ;; Persist the edited leaf to the layer that should own it (project file
        ;; when in a real project, else the user file), so /settings, /models and
        ;; /think changes take effect under project > user precedence without
        ;; baking the rest of the resolved map into that file. Then re-resolve the
        ;; live chat cfg (CLI/opts overrides still win in resolve-chat).
        (fn [m p]
          (reset! settings-cfg m)
          (try
            (let [{:keys [path project?]} (settings/edit-target-file opts)]
              (settings/write-leaf! path p (get-in m p))
              (flash! (if project? "saved settings (project)" "saved settings")))
            (catch Exception e
              (flash! (str "save failed: " (.getMessage e)))))
          (try
            (reset! cfg (llm/ensure-model (config/resolve-chat m opts)))
            (catch Exception e
              (flash! (str "model discovery failed: " (.getMessage e))))))
        apply-settings!
        ;; Persist a new settings map and refresh the dialog's rows in place.
        (fn [m p]
          (save-settings! m p)
          (swap! dialog assoc :items (settings/rows-for-map m)))
        commit-edit!
        ;; Enter in the value editor: apply the typed string at the row's path,
        ;; coercing by its type, then return to the list.
        (fn []
          (when-let [ed (:editor @dialog)]
            (apply-settings! (settings/set-value-at-path @settings-cfg
                                                          (:path ed)
                                                          (:value ed)
                                                          (:type ed))
                             (:path ed))
            (swap! dialog dissoc :editor)))
        cancel-edit!
        ;; Esc in the value editor: drop the draft, back to the list.
        (fn [] (swap! dialog dissoc :editor))
      ]
    {:save-settings! save-settings!
     :apply-settings! apply-settings!
     :commit-edit! commit-edit!
     :cancel-edit! cancel-edit!}))
