;; faraday.bdd.support — the shared step helpers for the BDD step namespaces.
;; The headless TUI mount, the widget search, the gate request shape, and the
;; small parsers that several category files need. The fake machinery and the
;; shared scenario state live in faraday.bdd.fakes; the check helpers for the
;; unit-test matrix live in faraday.test-harness.
(ns faraday.bdd.support
  (:require [glimmer.core :as ui]
            [glimmer.backend :as gb]
            [glimmer-tui.core :as tui]
            [glimmer-tui.screen :as scr]
            [glimmer-tui.widget :as w]))

(def p-q (str (char 34)))

(defn plane-req
  "A gate request in the shape faraday.core/gate reads directly (:principal
  :action :resource :context :owner :cost :priority :timeout-ms)."
  [who cpu]
  {:request-id (str "req_" who)
   :principal {:type "Agent" :id who}
   :action {:type "Action" :id "exec"}
   :resource {:type "Image" :id "oci://example/distroless@sha256:abc"}
   :context {:egress {:dns ["1.1.1.1"] :allow-cidrs ["1.1.1.1/32"]
                      :host-gateway true :default "deny"}}
   :owner (str "thr_" who)
   :cost {:cpu cpu :mem-mb 512}
   :priority 0
   :timeout-ms 0})

(defn parse-long! [s] (Long/parseLong s))

(defn find-tag
  "Depth-first search for the first widget node with `tag`."
  [tag node]
  (when node
    (if (= tag (:tag node))
      node
      (some #(find-tag tag %) (:children node)))))

(defn mount-tui!
  "Mount a glimmer-tui component on an in-memory buffer screen and return the
  reconciled widget tree. Headless: no terminal, no ncurses."
  [component]
  (let [screen (scr/buffer-screen 80 24)
        root (w/node :window {})]
    (tui/attach! root screen)
    (ui/mount root :window [component])
    (reset! @#'ui/live-root {:inst root})
    (reset! @#'gb/loop-running? true)
    (tui/frame!)
    (tui/tree)))

(defn good-should-compact
  "A policy that satisfies every default rule: compact at >= trigger*window,
  only once there is a middle (n > 2) and a known positive window."
  []
  [:and [:number? [:get :window]] [:> [:get :window] 0] [:> [:get :n] 2]
   [:>= [:get :tokens] [:* [:get :trigger] [:get :window]]]])
