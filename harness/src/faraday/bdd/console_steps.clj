;; faraday.bdd.console-steps — Gherkin step defs for
;; spec/console_m1_test_harness.feature (M1, nc-0D6B): the console's hermetic
;; test harness, door checks, and tab-id/CSRF seeding.
;;
;; The runner runs on the harness classpath, where faraday.console does not
;; resolve (M0 broke harness->console), so the steps drive the PURE gate policy
;; in faraday.board.session — the same fns faraday.console.session/door-check
;; adapts Ring requests onto and faraday.console.handler enforces. The
;; handler-level proof (the door wired into the real handler) is
;; console/test/faraday/handler_test.clj (make test); the pure policy is
;; writ-proven by faraday.console-session-spec.
(ns faraday.bdd.console-steps
  (:require [faraday.board.session :as bs]
            [tbd :as g]))

(def assert! g/assert!)

(defonce ^:private ctx (atom {}))

(def raw-defs
  [[#"^Given a console handler with no session seeded$"
    (fn [] (reset! ctx {:session nil}) true)]

   [#"^When a request arrives at a protected route$"
    (fn [] (swap! ctx assoc :req {:uri "/run" :host "127.0.0.1"}) true)]

   [#"^Then the door check rejects it before the handler runs$"
    (fn []
      (let [{:keys [session req]} @ctx
            decision (bs/door-decision session {:host (:host req)} true)]
        (assert! (= {:deny :no-session} decision)
                 (str "the door did not refuse the unauthenticated request: "
                      (pr-str decision)))
        true))]

   [#"^Given a fresh console session$"
    (fn [] (reset! ctx {}) true)]

   [#"^When the test harness seeds the session$"
    (fn [] (swap! ctx assoc :session (bs/seed-session "m1-bdd")) true)]

   [#"^Then a tab-id and a CSRF token are present and stable$"
    (fn []
      (let [{:keys [session]} @ctx]
        (assert! (seq (:tab-id session)) "the seeded session has no tab-id")
        (assert! (seq (:csrf-token session)) "the seeded session has no CSRF token")
        (assert! (= session (bs/seed-session "m1-bdd"))
                 "re-seeding the same seed did not yield the same session")
        true))]])

(def defs raw-defs)
