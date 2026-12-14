(ns faraday.harness.turn-stream
  "Stream-layer factory for a turn's event bindings.
   chat-app builds these over the chat state atom instead of closing over
   the whole chat-session environment, so the layer can be lifted out of
   the component one group at a time."
  (:require [faraday.harness.stream :as stream]
            [faraday.harness.terminal :as term]
            [faraday.harness.turn :as turn]))

(defn make-turn-stream
  "Build the turn's event handlers over an explicit context map.
   Keys: :state (the chat state atom).
   Returns {:on-event :on-delta :on-eval} for the binding form. on-delta
   re-routes through turn/*on-event*, so it must be called inside the
   binding, not before it."
  [{:keys [state]}]
  {:on-event
   ;; One glance at the end of a turn: the answer or the fault notifies the
   ;; desktop; chunks and tool calls stay silent (and the seam is a no-op off
   ;; a tty, so headless and web never notify).
   (fn [item]
     (swap! state stream/fold item)
     (term/notify-event! item))
   :on-delta
   (fn [d]
     (doseq [e (stream/delta-events d)]
       (turn/*on-event* e)))
   :on-eval
   (fn [line]
     (when line
       (turn/*on-event* (stream/text-chunk line))))})
