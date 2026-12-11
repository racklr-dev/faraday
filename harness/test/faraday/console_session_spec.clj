;; faraday.console-session-spec — the writ spec for the M1 door's pure core:
;; seed-session derives a stable tab-id + CSRF token from a seed (deterministic,
;; distinct seeds distinct), loopback-host? admits only local Host headers, and
;; door-decision refuses an unseeded session, a foreign Host, and a protected
;; route without the session's CSRF token — while an open read on loopback is
;; allowed. The console only adapts Ring requests onto this (faraday.console.session).
(ns faraday.console-session-spec
  (:require [faraday.board.session :as bs]
            [writ.spec :refer [spec ann law graph refine]]))

(spec faraday.board.session {:require :tested})

(ann seed-session [Any -> Any])
(ann loopback-host? [Any -> Bool])
(ann door-decision [Any Any Any -> Any])

(refine Session [m Any] (map? m))
(refine Creds [m Any] (map? m))

(graph seed-session {})

;; a session always carries exactly a tab-id and a CSRF token, and the two
;; are distinct values (domain separation): a law that pins what the code does,
;; not the reflexivity `(= (f a) (f a))` norm proves without looking
(law seeding-derives-a-tab-id-and-a-distinct-csrf-token
  (let [s (bs/seed-session "tab-42")]
    (and (= #{:tab-id :csrf-token} (set (keys s)))
         (not= (:tab-id s) (:csrf-token s)))))

;; a session always carries a tab-id and a CSRF token
(law seeding-yields-both-identities
  (let [s (bs/seed-session "tab-7")]
    (and (seq (:tab-id s)) (seq (:csrf-token s)))))

;; distinct seeds give distinct sessions (no collapse onto one identity)
(law distinct-seeds-distinct-sessions
  (not= (bs/seed-session "a") (bs/seed-session "b")))

;; loopback Host headers are admitted; everything else refused
(law loopback-admits-local-hosts
  (every? (fn [h] (bs/loopback-host? h))
          ["127.0.0.1" "localhost" "::1" "127.0.0.1:8787" "localhost:8787" "[::1]"]))

(law loopback-refuses-foreign-hosts
  (every? (fn [h] (not (bs/loopback-host? h)))
          ["evil.example" "10.0.0.5" "192.168.1.2" "" nil "[unclosed"]))

;; the gate: no session, foreign Host, or a protected route without the CSRF
;; token is refused; a seeded loopback session on a protected route with its
;; token is allowed; an open read on loopback is allowed
(law door-refuses-unseeded-session
  (= {:deny :no-session} (bs/door-decision nil {:host "127.0.0.1"} true)))

(law door-refuses-foreign-host
  (= {:deny :host-refused} (bs/door-decision (bs/seed-session 1) {:host "evil.example"} true)))

(law door-refuses-protected-without-csrf
  (= {:deny :csrf-mismatch} (bs/door-decision (bs/seed-session 1) {:host "127.0.0.1"} true)))

(law door-allows-seeded-loopback-protected-with-csrf
  (let [s (bs/seed-session 1)]
    (= :allow (bs/door-decision s {:host "127.0.0.1" :csrf (:csrf-token s)} true))))

(law door-allows-open-read-on-loopback
  (= :allow (bs/door-decision (bs/seed-session 1) {:host "127.0.0.1"} false)))
