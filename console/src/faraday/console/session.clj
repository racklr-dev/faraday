;; The console's door adapter: lift the credentials off a Ring request and run
;; the board's pure gate policy (faraday.board.session). This is the only place
;; in the console that knows a request is a Ring map with :headers; the board
;; fn sees plain data, so the BDD runner can pin the policy without the console
;; on its classpath (M0 broke harness->console).
(ns faraday.console.session
  (:require [faraday.board.session :as bs]))

(defn credentials
  "The door's inputs off a request: the Host header, and the x-csrf-token
  header. glimmer-datastar's merge-signals (run by wrap-datastar on every
  request, SSE included) bridges the anti-forgery-token signal the page seeds
  onto that header, so a browser tab carries its CSRF token automatically."
  [req]
  {:host (get-in req [:headers "host"])
   :csrf (get-in req [:headers "x-csrf-token"])})

(def protected-routes
  "The state-changing endpoints: a mutation must carry the session's CSRF
  token. Reads — the page, the vendored client, the SSE stream — are open on
  loopback (the Host door still guards them)."
  #{"/dry-run" "/cancel" "/run" "/thread" "/chat" "/chat/steer"
    "/composer/draft" "/composer/attach" "/composer/approve"
    "/workflows/run" "/workflows/pause"})

(defn protected-route?
  [req]
  (contains? protected-routes (:uri req)))

(defn door-check
  "Run the board's gate over a Ring request: :allow, or {:deny reason}."
  [session req]
  (bs/door-decision session (credentials req) (protected-route? req)))
