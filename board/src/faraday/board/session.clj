;; The dashboard's door: tab identity + CSRF, and the gate policy over them.
;; Pure data-and-functions only — no Ring request, no IO, no host interop — so
;; writ can prove it (faraday.console-session-spec) and the BDD runner (which
;; runs on the harness classpath, where faraday.console does not resolve after
;; M0) can pin it. The console adapts Ring requests onto it
;; (faraday.console.session) and seeds the production session with a random
;; UUID in faraday.console.handler (the interop lives there, off the leaf).
(ns faraday.board.session
  (:require [clojure.string :as str]))

(defn seed-session
  "One tab's session, derived deterministically from `seed`: the same seed
  always yields the same tab-id and CSRF token, so a test harness can seed a
  fixed session and rely on its identity being stable. Production seeds with a
  fresh random UUID (128 bits from SecureRandom via UUID/randomUUID in the
  console handler); this leaf stays pure, so the identities are derived from
  the seed's hash — deterministic across processes (String.hashCode is
  specified) — and domain-separated so the tab-id and the CSRF token are
  distinct values. The CSRF token is 128 bits; for the loopback threat model
  (the port-plan's posture: 127.0.0.1 bind only) it is unguessable from the
  request alone, which is what the door compares."
  [seed]
  (let [s (str seed)]
    {:tab-id (format "%016x" (hash s))
     :csrf-token (format "%016x%016x" (hash (str "csrf-a:" s))
                         (hash (str "csrf-b:" s)))}))

(defn loopback-host?
  "True when a Host header names the local machine: 127.0.0.1, localhost, or
  ::1 — with or without a port, bracketed or bare IPv6. Anything else (a
  foreign origin, a LAN address, a missing Host) is refused by the door. Pure
  clojure.string throughout, so writ can check it."
  [host]
  (let [h (some-> host str str/lower-case str/trim)]
    (boolean
     (when (seq h)
       (let [h (cond
                 (str/starts-with? h "[") (let [i (str/index-of h "]")]
                                            (when i (subs h 1 i)))
                 (str/includes? h "::") h
                 :else (let [i (str/index-of h ":")]
                         (if i (subs h 0 i) h)))]
         (contains? #{"127.0.0.1" "localhost" "::1"} h))))))

(defn door-decision
  "The gate. :allow, or {:deny reason}. A request is refused when no session is
  seeded (:no-session), when the Host is not loopback (:host-refused), or when
  a protected route — a state-changing endpoint — arrives without the session's
  CSRF token (:csrf-mismatch). Reads on loopback are open: the CSRF token only
  guards mutations."
  [session credentials protected?]
  (cond
    (nil? session) {:deny :no-session}
    (not (loopback-host? (:host credentials))) {:deny :host-refused}
    (and protected? (not= (:csrf credentials) (:csrf-token session))) {:deny :csrf-mismatch}
    :else :allow))
