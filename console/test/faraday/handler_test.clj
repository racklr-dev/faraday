;; faraday-console handler test: content negotiation between the browser
;; (HTML) and a native glimmer client (EDN hiccup), plus the M1 door (nc-0D6B):
;; every request passes the session gate before the handler runs. Hermetic —
;; no KVM, no server, no browser: just the handler, the board ratom, and a
;; seeded session.
(ns faraday.handler-test
  (:require [faraday.console.handler :as handler]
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

;; -- content negotiation (pure, no request) -----------------------------------
(check-true "wants-edn? via accept header"
            (handler/wants-edn? {:headers {"accept" "application/edn"}}))
(check-true "wants-edn? via query param"
            (handler/wants-edn? {:query-string "namespace=edn"}))
(check "wants-edn? false by default" false
       (handler/wants-edn? {:headers {"accept" "text/html"}}))

;; -- the door: a deterministic session the tests can rely on -------------------
(def session (bs/seed-session "m1-handler-test"))
(def csrf (:csrf-token session))
(def host {"host" "127.0.0.1"})

;; an unauthenticated request is rejected before the handler runs
(reset! handler/session-atom nil)
(let [r (handler/handler {:uri "/run" :headers host})]
  (check "no session -> 403" 403 (:status r))
  (check-true "no session -> the body names the reason"
              (str/includes? (:body r) "no-session")))

(reset! handler/session-atom session)

;; a foreign Host is refused even with a session
(let [r (handler/handler {:uri "/run" :headers {"host" "evil.example"}})]
  (check "foreign host -> 403" 403 (:status r))
  (check-true "foreign host -> host_refused"
              (str/includes? (:body r) "host-refused")))

;; a protected route without the session's CSRF token is refused
(let [r (handler/handler {:uri "/run" :headers host})]
  (check "protected without csrf -> 403" 403 (:status r))
  (check-true "protected without csrf -> csrf_mismatch"
              (str/includes? (:body r) "csrf-mismatch")))

;; a read on loopback is open (no CSRF needed)
(let [r (handler/handler {:uri "/" :headers host})]
  (check "open read on loopback -> 200" 200 (:status r)))

;; a protected route carrying the session's CSRF token is admitted
(let [r (handler/handler {:uri "/run"
                          :headers (assoc host "x-csrf-token" csrf)})]
  (check "protected with csrf -> 204" 204 (:status r)))

;; -- negotiation still works behind the door ----------------------------------
(let [r (handler/handler {:jolt.datastar/sse-request true
                          :headers (assoc host "accept" "application/edn")
                          :query-string ""})]
  (check "sse edn status" 200 (:status r))
  (check-true "sse edn body reads as EDN"
              (try (edn/read-string (:body r)) true (catch Exception _ false))))

(let [r (handler/handler {:jolt.datastar/sse-request true
                          :headers (assoc host "accept" "text/html")
                          :query-string ""})]
  (check "sse html status" 200 (:status r))
  (check-true "sse html body has a div" (str/includes? (:body r) "<div")))

;; -- the page seeds the CSRF token so the tab can carry it --------------------
(let [r (handler/handler {:uri "/" :headers host})]
  (check-true "page seeds the anti-forgery token"
              (str/includes? (:body r) csrf)))

;; -- M2 (nc-2859): a deep link seeds the page's $view signal ------------------
;; the page seeds :view from the deep-linked tab, so the browser tab opens on
;; the linked tab; a bare load lands on the default (board); ?view= also works.
(let [r (handler/handler {:uri "/chats" :headers host})]
  (check "deep link /chats -> 200" 200 (:status r))
  (check-true "deep link seeds the chats view"
              (str/includes? (:body r) "&quot;view&quot;: &quot;chats&quot;")))

(let [r (handler/handler {:uri "/" :headers host})]
  (check "bare load -> 200" 200 (:status r))
  (check-true "bare load seeds the default board view"
              (str/includes? (:body r) "&quot;view&quot;: &quot;board&quot;")))

(let [r (handler/handler {:uri "/" :headers host :query-string "view=runs"})]
  (check "?view=runs -> 200" 200 (:status r))
  (check-true "?view= runs seeds the runs view"
              (str/includes? (:body r) "&quot;view&quot;: &quot;runs&quot;")))

(println "ALL CONSOLE HANDLER TESTS PASSED")
