;; faraday.console.control-plane - the console's control-plane adapter: the
;; read endpoints the web app needs beyond chat - /api/runs, /api/sandboxes,
;; /api/settings - shaped by the board leaf (faraday.board.control-plane) off
;; the board ratom. The paths sit under /api/ so they never collide with the
;; tab paths (/runs /sandboxes /settings are deep-link targets the handler
;; folds to the page). Reads are open on loopback (the Host door still guards
;; them, like the page and the SSE stream), and each returns 200 with the
;; surface as EDN: a native glimmer client decodes it directly, no SSE tick
;; required.
(ns faraday.console.control-plane
  (:require [faraday.board :as board]
            [faraday.board.control-plane :as cp]))

(def surfaces
  "The read surface per endpoint path: the fn that shapes it off the board."
  {"/api/runs" cp/runs-surface
   "/api/sandboxes" cp/sandboxes-surface
   "/api/settings" cp/settings-surface})

(defn surface-for
  "The surface a path names, or nil for a path that is not a read endpoint."
  [uri]
  (get surfaces uri))

(defn read-surface
  "The EDN body the request's path reads: the surface the board leaf shapes
  off the board ratom. A path that is not a read endpoint reads nothing."
  [uri]
  (when-let [f (surface-for uri)]
    (pr-str (f @board/board))))

(defn respond
  "The Ring response a read endpoint returns: the EDN surface under an
  application/edn content type (the handler layers :status 200 on it)."
  [body]
  {:headers {"Content-Type" "application/edn; charset=utf-8"}
   :body body})
