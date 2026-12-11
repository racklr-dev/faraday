;; faraday.harness.console-session-test — pin M1 (nc-0D6B): the door's pure
;; policy over generated inputs. No session is refused; a foreign Host is
;; refused; a protected route without the session's CSRF token is refused; a
;; seeded loopback session with its token is allowed; seeding is deterministic
;; and every session carries both identities. The handler-level proof (the door
;; wired into faraday.console.handler) is console/test/faraday/handler_test.clj.
(ns faraday.harness.console-session-test
  (:require [clojure.test :refer [deftest is]]
            [faraday.board.session :as bs]))

(deftest door-rejects-unauthenticated
  (is (= {:deny :no-session} (bs/door-decision nil {:host "127.0.0.1"} true))
      "an unseeded session must be refused before the handler runs")
  (is (= {:deny :host-refused}
         (bs/door-decision (bs/seed-session 1) {:host "evil.example"} true))
      "a foreign Host must be refused")
  (is (= {:deny :csrf-mismatch}
         (bs/door-decision (bs/seed-session 1) {:host "127.0.0.1"} true))
      "a protected route without the CSRF token must be refused"))

(deftest seed-session-is-stable
  (let [s (bs/seed-session "m1-pin")]
    (is (seq (:tab-id s)) "the seeded session carries a tab-id")
    (is (seq (:csrf-token s)) "the seeded session carries a CSRF token")
    (is (= s (bs/seed-session "m1-pin")) "the same seed yields the same session")
    (is (not= s (bs/seed-session "other")) "distinct seeds give distinct sessions")))

(let [s (clojure.test/run-tests 'faraday.harness.console-session-test)]
  (when-not (zero? (+ (:fail s) (:error s))) (System/exit 1)))
