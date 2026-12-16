;; faraday-console entrypoint: open the real plane stack (real KVM boundary), sample it
;; into the board ratom, and serve the Datastar UI over ring-chez-adapter.
;;
;; The console shows the plane as it is. It used to drive a rotating demo through
;; the RAP run-hook so every view had live data to render; that made the whole
;; dashboard theatre — the gate decisions and runs on screen were invented, not
;; observed. Real data arrives from real runs (the chat/agent stack submitting
;; through RAP) and from the workflow store; until then the views say so.
(ns faraday.console.main
  (:require [jolt.datastar.core :as ds]
            [faraday.board :as board]
            [faraday.console.handler :as handler]
            [faraday.board.runtime :as rt]
            [faraday.console.tui :as tui]
            [faraday.harness.overseer] ;; register the :overseer/* cells for /workflows/run
            [ring-chez.adapter :as adapter]
            [ring-chez.middleware.gzip :as gzip]))

(defn -main [& args]
  (if (some #{"tui" "--tui"} args)
    (tui/run!)
    (let [runtime (rt/open-runtime! {:on-run board/record-run!
                                     :on-fault board/record-fault!})]
    (reset! handler/runtime runtime)
    (handler/seed-session!)
    (board/seed-config! runtime)
    (board/sample! runtime)
    (board/start-sampler! runtime 500)
    (let [app (-> handler/handler
                  (ds/wrap-datastar {:tick-ms 15
                                     :namespace (fn [req] (if (handler/wants-edn? req) "edn" "html"))})
                  gzip/wrap-gzip)
          _server (adapter/run-server app {:port 8787 :strategy :fibers})]
      (println "jolt dashboard: http://127.0.0.1:8787")
      (println "plane stats:" (pr-str (rt/plane-stats runtime)))
      @(promise)))))
