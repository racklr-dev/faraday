(ns faraday.harness.turn-persist
  "Persistence-layer factory for what a turn leaves behind.
   chat-app builds this over the chat state atom, the session-store seam and
   the reflect seam instead of closing over the whole chat-session
   environment, so the layer can be lifted out of the component one group
   at a time."
  (:require [faraday.harness.session :as session]))

(defn make-turn-persist
  "Build the post-turn effects over an explicit context map.
   Keys: :state (chat state atom), :stores (session store), :thread-ref
   (thread id or atom), :reflect (fn [entries] or nil), :deref-thread
   (fn [thread-id] -> id, app.clj's seam for a plain id or an atom).
   Returns {:after-turn! (fn [from compressed?] ...)}."
  [{:keys [state stores thread-ref reflect deref-thread]}]
  {:after-turn!
   (fn [from compressed?]
     (swap! state assoc :thinking nil :answer nil :eval nil)
     ;; learn-from-hangup: a faulted/stalled turn distills one lesson (with the
     ;; operator's guidance in the transcript) into a standing cell, so the
     ;; wall is paid for once.
     (when (and reflect (:error @state))
       (reflect (take-last 8 (:messages @state))))
     (when (and stores @thread-ref)
       (try
         (let [tid (deref-thread thread-ref)
               msgs (:messages @state)]
           ;; append only this turn's entries to the current thread's ledger,
           ;; then checkpoint the full transcript (the checkpoint wins on resume)
           (session/persist! stores tid msgs
                            :from from
                            :parent-id (session/parent-of stores tid))
           ;; M5: compaction fired -> rotate the thread id and record the parent
           ;; chain as a ledger event
           (when @compressed?
             (let [new-id (session/rotate! stores tid)]
               (when (instance? clojure.lang.IDeref thread-ref)
                 (reset! thread-ref new-id))
               (session/checkpoint! stores new-id msgs))))
         (catch Exception _ nil))))})
