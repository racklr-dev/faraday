;; faraday.harness.console — the operator console's terminal client. The chat
;; surface is the terminal client of the spine; the web dashboard is served by
;; a SEPARATE process (`faraday serve`, systemd-managed) so the terminal client
;; owns no server lifecycle and exits cleanly. Terminal and web are two clients
;; of one spine (board + chat tools/session).
(ns faraday.harness.console
  (:refer-clojure :exclude [run!])
  (:require [glimmer.core :as ui]
            [glimmer-tui.core]
            [glimmer-tui.terminal :as term]
            [faraday.console.board :as board]
            [faraday.console.runtime :as crt]
            [faraday.harness.app :as app]
            [faraday.harness.mouse :as mouse]
            [clojure.string :as str]))

(defn app
  "The terminal surface: the chat component. The dashboard is served by the
  standalone web gateway, not this process."
  [chat-opts]
  (app/chat-app chat-opts))

(defn run!
  "Open the console stack (board + sampler) and render the chat in the terminal.
  The chat's pool tools see the same pool handle via `pool-ref`. The web
  gateway is a separate process, so this client owns only the board sampler,
  which it stops on exit (the clean-exit invariant: no resource is left running)."
  [{:keys [chat-opts pool-ref]}]
  (let [runtime (crt/open-runtime! {:on-run board/record-run!})]
    (when pool-ref (reset! pool-ref (:pool runtime)))
    (board/seed-config! runtime)
    (board/sample! runtime)
    (let [stop-sampler (board/start-sampler! runtime 500)]
      ;; glimmer-tui owns the terminal's alternate screen (Phase 1.1): the
      ;; transcript stays off the shell's scrollback and, on ctrl-c, the
      ;; operator's shell is restored as it was instead of leaving the
      ;; transcript on screen. The sampler stops here because this client owns
      ;; it (the clean-exit invariant: no resource is left running).
      (try
        (ui/run (app/chat-app chat-opts) :title "faraday" :mouse? true
                :on-mouse (mouse/selection-handler))
        (finally
          ;; release the tab title back to the shell's own, the way dirge does:
          ;; nothing the TUI set is left behind on exit
          (term/reset-title!)
          (stop-sampler))))))
