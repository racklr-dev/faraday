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
            [faraday.board.chat :as chat]
            [faraday.board.composer :as composer]
            [faraday.board.control-plane :as cp]
            [faraday.board.export :as export]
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
        (assert! (= #{:chats :runs :sandboxes :cells :workflows :board :settings} pages)
                 (str "the route table does not cover the seven tabs: " (pr-str pages)))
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
        true))]

   ;; ---- M3: the chat handler port (nc-D613) --------------------------------
   ;; the flat multi-chat session leaf (faraday.board.chat): the steps drive
   ;; the pure store the way the console adapter does - send, steer, stream -
   ;; so the scenario holds on the harness classpath without faraday.console.
   [#"^Given a flat multi-chat session$"
    (fn []
      (reset! ctx {:store (-> (chat/new-store)
                              (chat/add-chat "chat-a")
                              (chat/add-chat "chat-b"))})
      true)]

   [#"^When a message is sent and streamed over SSE$"
    (fn []
      (let [s (chat/send-message (:store @ctx) "chat-a" "hello")
            s (chat/steer s "chat-a" "steer mid-turn")
            s (chat/apply-event s "chat-a" {:v 1 :kind "thinking-chunk" :text "thinking"})
            s (chat/apply-event s "chat-a" {:v 1 :kind "completion" :text "hi there"})]
        (swap! ctx assoc :store s)
        true))]

   [#"^Then the chat round-trips with steered updates$"
    (fn []
      (let [c (chat/chat (:store @ctx) "chat-a")]
        (assert! (= [{:role :user :content "hello"}
                     {:role :assistant :content "hi there" :thinking "thinking"}]
                    (:messages c))
                 (str "the transcript did not round-trip: " (pr-str (:messages c))))
        (assert! (= ["steer mid-turn"] (:steered c))
                 "the steered update did not queue")
        (assert! (= :done (:turn c))
                 (str "the turn did not complete: " (pr-str (:turn c))))
        true))]

   [#"^When a steer arrives while the turn is running$"
    (fn []
      (let [s (chat/send-message (:store @ctx) "chat-b" "question")
            s (chat/steer s "chat-b" "and also this")]
        (swap! ctx assoc :store s)
        true))]

   [#"^Then the steer queues and a steer off a finished turn is a no-op$"
    (fn []
      (let [s (chat/apply-event (:store @ctx) "chat-b" {:v 1 :kind "completion" :text "done"})
            s (chat/steer s "chat-b" "too late")
            c (chat/chat s "chat-b")]
        (assert! (= ["and also this"] (:steered c))
                 (str "the steer did not queue into the running turn: " (pr-str (:steered c))))
        (assert! (= :done (:turn c))
                 (str "the completion did not end the turn: " (pr-str (:turn c))))
        true))]

   ;; ---- M4: the composer port (nc-BD41) -----------------------------------------
   ;; the composer leaf (faraday.board.composer): the steps drive the pure
   ;; store the way the console adapter does - draft, attach, request - so the
   ;; scenario holds on the harness classpath without faraday.console.
   [#"^Given a composer holding a draft$"
    (fn []
      (reset! ctx {:composer (-> (composer/new-store)
                                 (composer/set-draft "chat-a" "draft text")
                                 (composer/attach "chat-a" :context "notes.md"))})
      true)]

   [#"^When a tool approval is requested$"
    (fn []
      (swap! ctx assoc :composer
             (composer/request-approval (:composer @ctx) "chat-a"
                                        {:tool "run_shell" :args {:argv ["ls"]}}))
      true)]

   [#"^Then the composer state surfaces the approval and the attached context$"
    (fn []
      (let [c (composer/composer (:composer @ctx) "chat-a")]
        (assert! (= {:tool "run_shell" :args {:argv ["ls"]} :status :pending}
                    (:approval c))
                 (str "the approval did not surface: " (pr-str (:approval c))))
        (assert! (= "draft text" (:draft c))
                 "the approval request did not keep the draft")
        (assert! (= [{:kind :context :path "notes.md"}] (:attachments c))
                 (str "the attached context did not ride: " (pr-str (:attachments c))))
        true))]

   [#"^When a tool approval is requested and approved$"
    (fn []
      (let [s (composer/request-approval (:composer @ctx) "chat-a" {:tool "run_shell"})
            s (composer/resolve-approval s "chat-a" :approved)]
        (swap! ctx assoc :composer s)
        true))]

   [#"^Then the approval settles with the verdict and the draft is untouched$"
    (fn []
      (let [c (composer/composer (:composer @ctx) "chat-a")]
        (assert! (= :approved (get-in c [:approval :status]))
                 (str "the approval did not settle: " (pr-str (:approval c))))
        (assert! (= "draft text" (:draft c))
                 "settling the approval did not keep the draft")
        true))]

   ;; ---- M5: the control-plane expansion (nc-6973) ------------------------------
   ;; the control-plane leaf (faraday.board.control-plane): the steps shape the
   ;; three read surfaces off a board-shaped map, the way the console adapter
   ;; does - runs, sandboxes, settings - so the scenario holds on the harness
   ;; classpath without faraday.console.
   [#"^Given the control-plane surface$"
    (fn []
      (reset! ctx {:board {:runs [{:agent "alice" :tool "run_shell" :argv "ls" :status "ok"}]
                           :pool {:warm 1 :total 2 :snapshots 0
                                  :sandboxes [{:id "sb1" :state "warm"}]}
                           :image "alpine:3.20"
                           :egress [{:egress-id "egr_clean" :default true}
                                    {:egress-id "egr_bad"}]
                           :notice nil}})
      true)]

   [#"^When the runs sandboxes and settings endpoints are read$"
    (fn []
      (swap! ctx assoc :surface (cp/surface (:board @ctx)))
      true)]

   [#"^Then each returns the harness data the web app needs$"
    (fn []
      (let [{:keys [surface]} @ctx]
        (assert! (= {:count 1 :runs [{:agent "alice" :tool "run_shell" :argv "ls" :status "ok"}]}
                    (:runs surface))
                 (str "the runs surface did not shape: " (pr-str (:runs surface))))
        (assert! (= {:warm 1 :total 2 :snapshots 0 :sandboxes [{:id "sb1" :state "warm"}]}
                    (:sandboxes surface))
                 (str "the sandboxes surface did not shape: " (pr-str (:sandboxes surface))))
        (assert! (= {:image "alpine:3.20" :egress "egr_clean" :notice nil}
                    (:settings surface))
                 (str "the settings surface did not shape: " (pr-str (:settings surface))))
        true))]

   ;; ---- M6: checkpoints + export from the console (nc-C407) ------------------------
   ;; the export leaf (faraday.board.export): the steps bundle the open session
   ;; off the chat store the way the console adapter does, then re-import the
   ;; bundle - the round-trip the acceptance pins - so the scenario holds on the
   ;; harness classpath without faraday.console.
   [#"^Given a session open in the console$"
    (fn []
      (reset! ctx {:store (-> (chat/new-store)
                              (chat/add-chat "chat-a")
                              (chat/send-message "chat-a" "hello world"))})
      true)]

   [#"^When an export action is triggered$"
    (fn []
      (swap! ctx assoc :bundle
             (export/session-bundle (chat/chat (:store @ctx) "chat-a")))
      true)]

   [#"^Then a bundle is returned that the tests can re-import$"
    (fn []
      (let [{:keys [bundle]} @ctx
            session (export/re-import bundle)]
        (assert! (= "chat-a" (:id session))
                 (str "the re-imported session lost its identity: " (pr-str session)))
        (assert! (= [{:role :user :content "hello world"}] (:messages session))
                 (str "the re-imported session lost the transcript: " (pr-str session)))
        true))]])

(def defs raw-defs)
