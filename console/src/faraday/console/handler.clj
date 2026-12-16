;; Ring handler: the full page on GET /, the live fragment on the SSE request
;; wrap-datastar opens, the vendored Datastar client, and the action endpoints
;; (dry-run, cancel, run, thread) that return fragments/204 for @get actions.
(ns faraday.console.handler
  (:require [clojure.string :as str]
            [clojure.java.io :as io]
            [jolt.datastar.core :as ds]
            [jolt.datastar.edn :as de]
            [jolt.datastar.html :as h]
            [faraday.board :as board]
            [faraday.board.runtime :as rt]
            [faraday.board.views.glimmer :as views.glimmer]
            [faraday.board.session :as bs]
            [faraday.console.session :as sess]
            [faraday.console.routes :as cr]
            [faraday.console.chat :as chat]
            [faraday.console.composer :as composer]
            [faraday.console.control-plane :as cp]
            [faraday.console.export :as ex]
            [faraday.mycelium.store :as ws]
            [faraday.bus :as bus]
            [mycelium.core :as myc]))

(defonce runtime (atom nil))
(defonce session-atom (atom nil))
(defonce datastar-js (delay (slurp (io/resource "datastar.js"))))
(defonce mermaid-js (delay (slurp (io/resource "mermaid.min.js"))))

(defn seed-session!
  "Seed the console's session: a fresh random UUID flows into the tab-id and
  the CSRF token. main calls this at startup; the hermetic handler tests reset
  session-atom directly to a deterministic session."
  []
  (reset! session-atom (bs/seed-session (java.util.UUID/randomUUID))))

(defn- query-params [req]
  (let [qs (or (:query-string req) "")]
    (if (str/blank? qs)
      {}
      (into {}
        (for [kv (str/split qs #"&")]
          (let [[k v] (str/split kv #"=" 2)]
            [(keyword k)
             (try (java.net.URLDecoder/decode (or v "") "UTF-8")
                  (catch Exception _ (or v "")))]))))))

(def css
  "body{font-family:ui-monospace,SFMono-Regular,monospace;margin:0;background:#0d1117;color:#c9d1d9;font-size:14px}
#topbar{display:flex;gap:16px;align-items:center;padding:8px 16px;background:#161b22;border-bottom:1px solid #30363d;font-size:13px}
.brand{font-weight:700;color:#58a6ff}
#nav{display:flex;gap:4px;padding:8px 16px;background:#161b22;border-bottom:1px solid #30363d;flex-wrap:wrap}
#nav button{background:#21262d;color:#c9d1d9;border:1px solid #30363d;padding:6px 12px;border-radius:6px;cursor:pointer}
#nav button:hover{background:#30363d}
.view{padding:16px}
h2{margin-top:0}
.card{background:#161b22;border:1px solid #30363d;border-radius:8px;padding:12px;margin-bottom:12px}
.grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(280px,1fr));gap:12px}
.gauge{display:flex;align-items:center;gap:8px;margin:6px 0}
.gauge-label{width:40px;font-size:12px}
.gauge-bar{flex:1;height:10px;background:#21262d;border-radius:5px;overflow:hidden}
.gauge-fill{height:100%;background:#58a6ff}
.gauge-num{width:110px;text-align:right;font-size:12px}
table.data{border-collapse:collapse;width:100%;font-size:12px}
table.data th,table.data td{border:1px solid #30363d;padding:4px 8px;text-align:left;max-width:420px;overflow:hidden}
table.data th{background:#21262d}
code,pre.cedar{font-size:12px;color:#79c0ff}
pre.cedar{background:#0d1117;border:1px solid #30363d;border-radius:6px;padding:8px;overflow-x:auto}
.notice{background:#5c1a1a;color:#ff7b72;padding:2px 8px;border-radius:4px}
.d.allow,.d.ok{color:#3fb950}
.d.deny,.d.denied,.d.error{color:#f85149}
.d.running{color:#d29922}
.decision{font-size:18px;font-weight:700}
.decision.allow{color:#3fb950}
.decision.deny,.decision.error{color:#f85149}
.row{display:flex;gap:8px;flex-wrap:wrap}
.row button,.card button{background:#21262d;color:#c9d1d9;border:1px solid #30363d;padding:4px 10px;border-radius:6px;cursor:pointer}
.row button:hover,.card button:hover{background:#30363d}
footer{padding:8px 16px;font-size:11px;color:#8b949e}
/* widget vocabulary (glimmer) — the single view tree, one vocabulary two surfaces */
.vbox,.hbox,.box{display:flex}
.vbox{flex-direction:column}
.hbox{flex-direction:row;align-items:center;gap:8px}
.label{color:#c9d1d9;white-space:pre-wrap}
.frame{border:1px solid #30363d;border-radius:8px;padding:8px 12px;margin-bottom:12px;background:#161b22}
.frame>legend{color:#58a6ff;font-size:13px;font-weight:700;padding:0 4px}
.scroll{overflow:auto;max-height:60vh}
.button{background:#21262d;color:#c9d1d9;border:1px solid #30363d;padding:6px 12px;border-radius:6px;cursor:pointer;font-size:13px}
.button:hover{background:#30363d}
.color-bright-cyan{color:#79c0ff}
.color-bright-red{color:#f85149}
.wf-graph{max-width:100%;height:auto;display:block;margin:8px 0}
.wf-node{fill:#161b22;stroke:#30363d;stroke-width:1.5}
.wf-start{stroke:#3fb950;stroke-width:2}
.wf-name{fill:#c9d1d9;font-size:13px;font-family:ui-monospace,SFMono-Regular,monospace}
.wf-edge{stroke:#58a6ff;stroke-width:1.5;opacity:.7}
.wf-label{fill:#8b949e;font-size:11px;font-family:ui-monospace,SFMono-Regular,monospace}
.wf-panel{border:1px solid #30363d;border-radius:8px;padding:8px 12px;margin:8px 16px;background:#0d1117}
.wf-current{fill:#1f6feb;stroke:#79c0ff;stroke-width:2.5;animation:wf-pulse 1.3s ease-in-out infinite}
.wf-stopped{fill:#7d4e00;stroke:#d29922;stroke-width:2.5}
.wf-failed{fill:#58151c;stroke:#f85149;stroke-width:2}
.wf-done{fill:#0f2d1c;stroke:#3fb950;stroke-width:1.5}
@keyframes wf-pulse{0%,100%{opacity:1}50%{opacity:.5}}
.tui-only{display:none}
pre.mermaid{background:transparent;margin:8px 0;display:flex;justify-content:center;white-space:normal}
pre.mermaid svg{max-width:100%;height:auto}")

(defn- page [b view]
  (h/html
   [:html
    [:head
     [:meta {:charset "utf-8"}]
     [:meta {:name "viewport" :content "width=device-width, initial-scale=1"}]
     [:title "jolt dashboard"]
     [:style css]
     [:script {:src "/assets/datastar.js" :type "module"}]
     [:script {:src "/assets/mermaid.min.js"}]
     [:script (h/raw "mermaid.initialize({ startOnLoad: true, theme: 'dark' });")]]
    [:body (ds/init-opts {:signals {:view view}
                          :anti-forgery-token (:csrf-token @session-atom)})
     (views.glimmer/live-region b)]]))

(defn wants-edn?
  "True when this request wants the elements as EDN hiccup (a native glimmer
  client) rather than HTML (the browser): Accept: application/edn, or
  ?namespace=edn."
  [req]
  (or (str/includes? (str (get-in req [:headers "accept"])) "application/edn")
      (= "edn" (get (query-params req) :namespace))))

(defn- workflow-entry
  "A stored workflow by id, or nil."
  [id]
  (some (fn [w] (when (= (str id) (:id w)) w)) (ws/list-workflows)))

(defn- run-workflow!
  "Run a stored workflow and record it on the board, so the Workflows graph
  colours itself from the run instead of waiting for someone else to notice.

  The run is mycelium's — run-workflow-async over the manifest, which IS the
  workflow — and what the console adds is only the recording: the run lands in
  the board through the same track-workflow! the read adapters project from, so
  the view needs no new plumbing to show it. A workflow the store cannot run is
  left alone rather than started and failed."
  [req]
  (let [id (get (query-params req) :id)
        ;; a store entry's :manifest is the FILE, which carries the workflow's
        ;; metadata around the manifest itself — the manifest is under :workflow,
        ;; not at the entry's top level
        entry (workflow-entry id)
        manifest (when entry (:workflow (:manifest entry)))]
    (when (and manifest (ws/manifest? manifest))
      ;; the run is keyed by the WORKFLOW, not a fresh thread id: the board row's
      ;; :workflow-id comes from the state's :thread-id, and the view matches a
      ;; run to its workflow by that id. A re-run replaces the row, so the panel
      ;; shows the workflow's current run — run history per workflow is a
      ;; separate structure and not this route's job.
      (rt/track-workflow! @runtime manifest (ws/run->state manifest nil id))
      (bus/publish! :workflow/run-started {:id id :manifest manifest})
      (future
        (let [r (try @(myc/run-workflow-async manifest {} {})
                     (catch Throwable t {:error (ex-message t)}))]
          (rt/track-workflow! @runtime manifest (ws/run->state manifest r id))
          (bus/publish! :workflow/run-finished
                        {:id id
                         :status (cond (:error r) :error
                                       (:mycelium/halt r) :halted
                                       :else :ok)
                         :result r}))))))

(defn- toggle-pause!
  "Pause or resume a stored workflow — the .off marker the store already uses."
  [req]
  (let [id (get (query-params req) :id)
        w (workflow-entry id)]
    (when w
      (let [now? (not (:paused? w))]
        (ws/set-paused! id now?)
        (bus/publish! :workflow/paused {:id id :paused? now?})))))

(defn handler [req]
  (let [door (sess/door-check @session-atom req)]
    (if-not (= :allow door)
      {:status 403
       :headers {"Content-Type" "text/plain; charset=utf-8"}
       :body (str "denied " (name (:deny door)))}
      (if (:jolt.datastar/sse-request req)
    {:status 200 :body (if (wants-edn? req)
                         (de/hiccup->edn (views.glimmer/live-region @board/board))
                         (h/html (views.glimmer/live-region @board/board)))}
    (case (cr/dispatch-uri req)
      "/"
      {:status 200
       :headers {"Content-Type" (if (wants-edn? req) "application/edn; charset=utf-8" "text/html; charset=utf-8")}
       :body (if (wants-edn? req)
               (de/hiccup->edn (views.glimmer/live-region @board/board))
               (page @board/board (cr/initial-view req)))}

      "/assets/datastar.js"
      {:status 200
       :headers {"Content-Type" "text/javascript; charset=utf-8"
                 "Cache-Control" "public, max-age=86400"}
       :body @datastar-js}

      "/assets/mermaid.min.js"
      {:status 200
       :headers {"Content-Type" "text/javascript; charset=utf-8"
                 "Cache-Control" "public, max-age=86400"}
       :body @mermaid-js}

      "/dry-run"
      (let [q (query-params req)
            d (rt/dry-run @runtime
                          (or (:principal q) "alice")
                          "RunSandbox"
                          (:image @runtime)
                          (or (:egress q) "egr_clean"))]
        (board/show-dry-result! d)
        {:status 204})

      "/cancel"
      (do (when-let [cid (:call-id (query-params req))]
            (try (rt/cancel! @runtime cid) (catch Exception _ nil)))
          {:status 204})

      "/run"
      (let [q (query-params req)
            agent (or (:agent q) "alice")
            argv (str/split (or (:argv q) "echo hi") #"\s+")
            call {:v 1
                  :call-id (str "call_" (System/nanoTime))
                  :thread-id (str "agent-" agent)
                  :name "run_shell"
                  :display-as (str/join " " argv)
                  :owner agent
                  :args {:argv argv :cpu 1 :mem-mb 512
                         :egress {:ref (or (:egress q) "egr_clean")}}}]
        (try (rt/submit-run! @runtime call) (catch Exception _ nil))
        {:status 204})

      "/thread"
      (let [q (query-params req)
            tid (:thread-id q)
            msgs (if tid (rt/history @runtime tid) [])]
        (board/show-thread! (or tid "") msgs)
        {:status 204})

      "/chat"
      (do (chat/send! req) {:status 204})

      "/chat/steer"
      (do (chat/steer! req) {:status 204})

      "/composer/draft"
      (do (composer/set-draft! req) {:status 204})

      "/composer/attach"
      (do (composer/attach! req) {:status 204})

      "/composer/approve"
      (do (composer/approve! req) {:status 204})

      "/workflows/run"
      (do (run-workflow! req) {:status 204})

      "/workflows/pause"
      (do (toggle-pause! req) {:status 204})

      "/api/runs"
      (merge {:status 200} (cp/respond (cp/read-surface "/api/runs")))

      "/api/sandboxes"
      (merge {:status 200} (cp/respond (cp/read-surface "/api/sandboxes")))

      "/api/settings"
      (merge {:status 200} (cp/respond (cp/read-surface "/api/settings")))

      "/api/export/session"
      (merge {:status 200} (ex/respond (ex/bundle "/api/export/session" req)))

      "/api/export/checkpoint"
      (merge {:status 200} (ex/respond (ex/bundle "/api/export/checkpoint" req)))

      {:status 404
       :headers {"Content-Type" "text/plain; charset=utf-8"}
       :body "not found"}
        )
      )
    )
  )
)
