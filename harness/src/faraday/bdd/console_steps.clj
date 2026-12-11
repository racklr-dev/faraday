;; faraday.bdd.console-steps — Gherkin step defs for
;; spec/console_m1_test_harness.feature (M1, nc-0D6B): the console's hermetic
;; test harness, door checks, and tab-id/CSRF seeding, plus
;; spec/console_m2_navigation.feature (M2, nc-2859): the typed route table, tab
;; bar, and deep links.
;;
;; The runner runs on the harness classpath, where faraday.console does not
;; resolve (M0 broke harness->console), so the steps drive the PURE policy in
;; faraday.board.session and faraday.board.routes — the same fns
;; faraday.console.session/door-check and faraday.console.routes adapt Ring
;; requests onto and faraday.console.handler enforces. The handler-level proofs
;; are console/test/faraday/{handler,tabs}_test.clj (make test); the pure policy
;; is writ-proven by faraday.console-session-spec and
;; faraday.console-routes-spec.
(ns faraday.bdd.console-steps
  (:require [faraday.board.session :as bs]
            [faraday.board.routes :as br]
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
        true))]

   ;; ---- M2: navigation (nc-2859) ------------------------------------------
   [#"^Given the typed route table$"
    (fn [] (reset! ctx {}) true)]

   [#"^When a route string is resolved$"
    (fn [] (swap! ctx assoc :resolved (br/resolve-route "chats")) true)]

   [#"^Then it maps to a typed entry covering chats runs sandboxes cells board and settings$"
    (fn []
      (let [{:keys [resolved]} @ctx
            pages (set (map :page br/routes))]
        (assert! (some? resolved) "a route string resolved to no entry")
        (assert! (= :chats (:page resolved))
                 (str "the resolved entry is not the chats tab: " (pr-str resolved)))
        (assert! (= #{:chats :runs :sandboxes :cells :board :settings} pages)
                 (str "the route table does not cover the six tabs: " (pr-str pages)))
        true))]

   [#"^Given a sessionStorage route memory$"
    (fn [] (swap! ctx assoc :memory {:page :chats}) true)]

   [#"^When a deep link for a tab is opened$"
    (fn [] (swap! ctx assoc :restored (br/deep-link (:memory @ctx) "/settings")) true)]

   [#"^Then the matching tab is restored and active$"
    (fn []
      (let [{:keys [restored memory]} @ctx]
        (assert! (= :settings (:page restored))
                 (str "the deep link did not restore the settings tab: " (pr-str restored)))
        (assert! (some? (:page memory)) "the route memory lost its page")
        true))]])

(def defs raw-defs)
