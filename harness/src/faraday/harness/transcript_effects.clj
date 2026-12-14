(ns faraday.harness.transcript-effects
  "Effect-layer factory for the transcript's outward effects.
   chat-app builds these over an explicit context (the transcript atom, the two
   self-clearing signal atoms, and the session-store seam) instead of closing
   over the whole chat-app environment, so the layer can be lifted out of the
   component one group at a time."
  (:require [faraday.harness.render :as render]
            [faraday.harness.session :as session]
            [glimmer-tui.core :as tui]))

(defn make-transcript-effects
  "Build the transcript effect group over an explicit context map.
   Keys: :state (transcript atom), :copied (clipboard-confirmation atom),
   :toast (toast atom), :stores (session store), :thread-ref (thread atom).
   Returns {:copy-last-answer! :flash! :persist-transcript!}."
  [{:keys [state copied toast stores thread-ref]}]
  (let [
        copy-last-answer!
        ;; ctrl+x: the last assistant answer onto the clipboard, falling back to
        ;; the last operator turn before any answer exists. The confirmation
        ;; names the char count and self-clears, so a copy never leaves a stale
        ;; badge on the status bar.
        (fn []
          (let [text (or (last (keep (fn [e] (when (= :assistant (:role e)) (or (:content e) (:text e)))) (:messages @state)))
                         (last (keep (fn [e] (when (= :user (:role e)) (or (:content e) (:text e)))) (:messages @state)))
                         "")]
            (render/emit-clipboard! text)
            (reset! copied (str "copied " (count text) " chars"))
            (tui/after! 1500 #(reset! copied nil))))
        flash!
        ;; The toast: one line of status the keymap and the commands raise,
        ;; cleared after 2.5 s so it never outruns what it reports.
        (fn [msg]
          (reset! toast msg)
          (tui/after! 2500 #(reset! toast nil)))
        persist-transcript!
        ;; Persist the current transcript to the session stores (the checkpoint
        ;; wins on resume, so /undo and /redo stick across restarts).
        (fn []
          (when (and stores @thread-ref)
            (try (session/persist! stores @thread-ref (:messages @state))
                 (catch Exception _ nil))))
      ]
    {:copy-last-answer! copy-last-answer!
     :flash! flash!
     :persist-transcript! persist-transcript!}))
