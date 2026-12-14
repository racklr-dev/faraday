(ns faraday.harness.history-updates
  "Update-layer factory for the composer history-recall group.
   chat-app builds these handlers over an explicit context (the transcript atom
   and the three composer atoms recall navigates) instead of closing over the
   whole chat-app environment, so the update layer can be lifted out of the
   component one group at a time."
  (:require [faraday.harness.model :as model]))

(defn make-history-handlers
  "Build the history-recall update group over an explicit context map.
   Keys: :state (transcript atom), :picker (command-picker atom),
   :hist-idx (history cursor atom), :draft (composer draft atom).
   Returns {:user-texts :recall!}."
  [{:keys [state picker hist-idx draft]}]
  (let [
        user-texts
        ;; The operator's words, in order — the list both the /history dialog
        ;; rows and recall! navigate, so the group owns it.
        (fn [] (model/user-texts (:messages @state)))
        recall!
        ;; Up/down through the operator's own past messages. :prev wraps to the
        ;; newest when the cursor is unset and stops at the oldest; :next walks
        ;; forward and clears both the cursor and the draft past the newest, so
        ;; ctrl+n twice returns to an empty composer. Closing the picker first
        ;; keeps a recalled line from also firing a command row.
        (fn [dir]
          (let [texts (user-texts)
                n (count texts)]
            (when (pos? n)
              (swap! picker assoc :open? false)
              (case dir
                :prev (let [i (if (nil? @hist-idx) (dec n) (max 0 (dec @hist-idx)))]
                        (reset! hist-idx i)
                        (reset! draft (get texts i)))
                :next (when (some? @hist-idx)
                        (let [i (inc @hist-idx)]
                          (if (>= i n)
                            (do (reset! hist-idx nil) (reset! draft ""))
                            (do (reset! hist-idx i) (reset! draft (get texts i))))))))))
      ]
    {:user-texts user-texts
     :recall! recall!}))
