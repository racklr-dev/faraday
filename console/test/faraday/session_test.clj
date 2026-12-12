;; faraday console session test: the M1 door's pure pieces (nc-0D6B) —
;; board/session's deterministic seeding, the loopback Host predicate, and the
;; gate policy; and console/session's Ring adapter (credentials, protected
;; routes, door-check). Hermetic — no server, no browser.
(ns faraday.session-test
  (:require [faraday.board.session :as bs]
            [faraday.console.session :as sess]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))
(defn check-true [label got] (check label true (boolean got)))

;; -- seeding: deterministic, present, distinct --------------------------------
(check "seeding is deterministic" (bs/seed-session 42) (bs/seed-session 42))
(let [s (bs/seed-session "tab-a")]
  (check-true "tab-id is a non-empty string"
              (and (string? (:tab-id s)) (seq (:tab-id s))))
  (check-true "csrf token is a non-empty string"
              (and (string? (:csrf-token s)) (seq (:csrf-token s)))))
(check-true "distinct seeds give distinct sessions"
            (not= (bs/seed-session "a") (bs/seed-session "b")))
(check-true "a uuid seed is deterministic (production path)"
            (let [u (java.util.UUID/randomUUID)]
              (= (bs/seed-session u) (bs/seed-session u))))

;; -- the loopback Host door ----------------------------------------------------
(doseq [h ["127.0.0.1" "localhost" "::1" "127.0.0.1:8787" "localhost:8787"
           "[::1]" "[::1]:8787" "LOCALHOST"]]
  (check-true (str "loopback admits " h) (bs/loopback-host? h)))
(doseq [h ["evil.example" "10.0.0.5" "192.168.1.2" "" nil]]
  (check-true (str "loopback refuses " (pr-str h)) (not (bs/loopback-host? h))))

;; -- the gate policy -----------------------------------------------------------
(let [s (bs/seed-session 1)
      creds {:host "127.0.0.1" :csrf (:csrf-token s)}]
  (check "no session is refused" {:deny :no-session}
         (bs/door-decision nil creds true))
  (check "a foreign host is refused" {:deny :host-refused}
         (bs/door-decision s {:host "evil.example"} true))
  (check "a protected route without csrf is refused" {:deny :csrf-mismatch}
         (bs/door-decision s {:host "127.0.0.1"} true))
  (check "a protected route with the wrong csrf is refused" {:deny :csrf-mismatch}
         (bs/door-decision s {:host "127.0.0.1" :csrf "wrong"} true))
  (check "a protected route with the session csrf is allowed" :allow
         (bs/door-decision s creds true))
  (check "an open read on loopback is allowed" :allow
         (bs/door-decision s {:host "127.0.0.1"} false)))

;; -- the Ring adapter ----------------------------------------------------------
(check "credentials lift host + csrf off a request"
       {:host "127.0.0.1" :csrf "tok"}
       (sess/credentials {:uri "/run"
                          :headers {"host" "127.0.0.1" "x-csrf-token" "tok"}}))
(check-true "the action endpoints are protected"
            (every? #(sess/protected-route? {:uri %})
                    ["/dry-run" "/cancel" "/run" "/thread" "/chat" "/chat/steer"
             "/composer/draft" "/composer/attach" "/composer/approve"]))
(check-true "reads are not protected"
            (not (sess/protected-route? {:uri "/"})))
(let [s (bs/seed-session "adapter")]
  (check "door-check runs the gate over a request" :allow
         (sess/door-check s {:uri "/run"
                             :headers {"host" "127.0.0.1"
                                       "x-csrf-token" (:csrf-token s)}}))
  (check "door-check refuses an unseeded session" {:deny :no-session}
         (sess/door-check nil {:uri "/run" :headers {"host" "127.0.0.1"}})))

(println "ALL CONSOLE SESSION TESTS PASSED")
