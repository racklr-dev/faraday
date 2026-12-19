;; faraday.console.tui — the terminal console: renders the board DIRECTLY via
;; glimmer-tui (no server, no SSE, no datastar-client). Tabs are a local :view
;; ratom and :on-click buttons, so switching is instant and headlessly testable
;; with glimmer-tui's buffer-screen. The browser console (jolt -M:serve) remains
;; the Datastar/HTML server; this is the in-process terminal half.
(ns faraday.console.tui
  ;; run! is this ns's own entry; without the exclude, requiring glimmer.core
  ;; (which brings clojure.core's run!) prints a shadowing WARNING on every
  ;; cold resolve — noise the console should not emit at all.
  (:refer-clojure :exclude [run!])
  (:require [glimmer.core :as ui]
            [glimmer.ratom :as r]
            [glimmer-tui.core]
            [faraday.board :as board]
            [faraday.board.runtime :as rt]
            [faraday.board.views.glimmer :as gv]
            [faraday.board.routes :as br]
            [clojure.stacktrace :as st]))

(defn run!
  "Open the console stack (KVM-lazy) and draw the board in the terminal."
  [& _]
  ;; the :overseer/* cells register lazily: console must not require a harness
  ;; ns (the dependency rule), so resolve it at run time
  (requiring-resolve 'faraday.harness.overseer)
  (let [runtime (rt/open-runtime! {:on-run board/record-run!})]
    (board/seed-config! runtime)
    (board/sample! runtime)
    (board/start-sampler! runtime 500)
    (let [view (r/atom (name br/default-page))]
      ;; The console lives on the terminal's alternate screen — glimmer-tui owns
      ;; the save/restore (Phase 1.1) — and leaves mouse reporting off so native
      ;; selection/clipboard work.
      ;; :on-error keeps a faulted handler from ending the loop raw (half-
      ;; painted frame + trace over it): the throwable goes to the same
      ;; tui-error.log the chat console uses, and the frame stays coherent.
      (ui/run (fn [] (gv/app @board/board view)) :title "faraday console" :mouse? false
              :on-error (fn [t phase]
                          (try
                            (spit (str (System/getProperty "user.home")
                                       "/.cache/faraday/tui-error.log")
                                  (str (System/currentTimeMillis) " " phase " "
                                       (pr-str (str t)) "\n"
                                       (with-out-str (st/print-stack-trace t 14)))
                                  :append true)
                            (catch Exception _ nil)))))))
