;; faraday console control-plane handler test (M5, nc-6973): the control-plane
;; read endpoints are handler-tested against the board's live model. Hermetic -
;; no KVM, no server, no model: the handler and the board ratom seeded with a
;; run row, a pool, and the settings. Proves the door still guards the reads (no
;; session -> 403), a seeded session reads them open without a CSRF token (the
;; CSRF token only guards mutations), each /api/ endpoint returns 200 with its
;; EDN surface, the surfaces carry the harness data, and an unknown /api/ path is
;; a 404 while the tab paths still render the page.
(ns faraday.control-plane-test
  (:require [faraday.console.handler :as handler]
            [faraday.board :as board]
            [faraday.board.session :as bs]
            [clojure.edn :as edn]
            [clojure.string :as str]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))
(defn check-true [label got] (check label true (boolean got)))

;; -- seed the board's live model and a session ---------------------------------------------
(swap! board/board assoc
       :runs [{:agent "alice" :tool "run_shell" :argv "ls" :status "ok"
               :egress "egr_clean" :request-id "r1" :thread-id "t1"}]
       :pool {:warm 1 :total 2 :snapshots 0 :sandboxes [{:id "sb1" :state "warm"}]}
       :image "alpine:3.20"
       :egress [{:egress-id "egr_bad"} {:egress-id "egr_clean" :default true}]
       :notice nil)

(def session (bs/seed-session "m5-control-plane-test"))
(reset! handler/session-atom session)

;; -- the door still guards the reads: no session denies every route ------------------------
(reset! handler/session-atom nil)
(check "/api/runs with no session -> 403" 403
       (:status (handler/handler {:uri "/api/runs" :headers {"host" "127.0.0.1"}})))
(reset! handler/session-atom session)

;; -- reads are open with a session, no CSRF: the token only guards mutations --------------
(def host {"host" "127.0.0.1"})
(check "/api/runs with a session -> 200" 200
       (:status (handler/handler {:uri "/api/runs" :headers host})))
(check "/api/sandboxes with a session -> 200" 200
       (:status (handler/handler {:uri "/api/sandboxes" :headers host})))
(check "/api/settings with a session -> 200" 200
       (:status (handler/handler {:uri "/api/settings" :headers host})))

;; -- each endpoint returns its EDN surface ---------------------------------------------------
(let [r (handler/handler {:uri "/api/runs" :headers host})]
  (check "/api/runs content-type" "application/edn; charset=utf-8"
         (get-in r [:headers "Content-Type"]))
  (let [surface (edn/read-string (:body r))]
    (check "the runs surface counts the row" 1 (:count surface))
    (check "the runs surface carries the run row"
           {:agent "alice" :tool "run_shell" :argv "ls" :status "ok"
            :egress "egr_clean" :request-id "r1" :thread-id "t1"}
           (first (:runs surface)))))

(let [r (handler/handler {:uri "/api/sandboxes" :headers host})
      surface (edn/read-string (:body r))]
  (check "the sandboxes surface carries the pool counts"
         {:warm 1 :total 2 :snapshots 0} (select-keys surface [:warm :total :snapshots]))
  (check "the sandboxes surface carries the sandbox row"
         [{:id "sb1" :state "warm"}] (:sandboxes surface)))

(let [r (handler/handler {:uri "/api/settings" :headers host})
      surface (edn/read-string (:body r))]
  (check "the settings surface carries the image" "alpine:3.20" (:image surface))
  (check "the settings surface carries the default egress" "egr_clean" (:egress surface)))

;; -- an unknown /api/ path is a 404 -----------------------------------------------------------
(check "unknown /api/ path -> 404" 404
       (:status (handler/handler {:uri "/api/nope" :headers host})))

;; -- the tab paths still render the page (not the read API) -----------------------------------
(check "/runs tab path -> 200 page" 200
       (:status (handler/handler {:uri "/runs" :headers host})))
(check-true "the /runs page carries the run row"
            (str/includes? (:body (handler/handler {:uri "/runs" :headers host}))
                           "alice"))

(println "ALL CONTROL-PLANE HANDLER TESTS PASSED")
