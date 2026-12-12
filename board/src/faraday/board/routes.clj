;; faraday.board.routes — the console's typed route table: the dsh model of one
;; table shared by both surfaces, zero drift. Pure data-and-functions only — no
;; Ring request, no IO, no host interop — so writ can prove it (the
;; faraday.console-routes-spec) and the BDD runner (which runs on the harness
;; classpath, where faraday.console does not resolve after M0) can pin it. The
;; console adapts Ring requests onto it (faraday.console.routes) and renders the
;; tab bar from this table (faraday.board.views.glimmer).
;;
;; A route is the typed union {page id? query?} over the console's tabs; the
;; table below keys each tab by its page, in nav order. dsh's parseRoute
;; validates/normalizes stored routes and *drops removed tabs* — a stale
;; sessionStorage entry never resurrects a deleted tab — which is the behaviour
;; `resolve-route`/`parse-route`/`deep-link` reproduce here.
(ns faraday.board.routes
  (:require [clojure.string :as str]))

(def routes
  "The typed route table: one entry per console tab, in nav order. Each entry
  {:page :label :path} — :page is the typed union's key, :label the tab-bar
  caption, :path the deep-link target. One table, both surfaces: the browser
  tab bar and the terminal nav derive from it, so they cannot drift."
  [{:page :chats     :label "Chats"     :path "/chats"}
   {:page :runs      :label "Runs"      :path "/runs"}
   {:page :sandboxes :label "Sandboxes" :path "/sandboxes"}
   {:page :cells     :label "Cells"     :path "/cells"}
   {:page :workflows :label "Workflows" :path "/workflows"}
   {:page :board     :label "Board"     :path "/board"}
   {:page :settings  :label "Settings"  :path "/settings"}])

(def default-page
  "The tab a fresh console lands on. The board dashboard — today's content; the
  chats tab's transcript arrives with M3, so a fresh tab opens on the board
  rather than an empty chat."
  :board)

(defn resolve-route
  "Resolve a route string to its typed entry, or nil. Accepts a page keyword or
  name (:chats, \"chats\"), a path (\"/chats\"), or a deep-link fragment
  (\"#/chats\", \"#chats\", \"?page=chats\"). A string naming no known tab — a
  removed tab, a typo, empty — resolves to nil: dsh's parseRoute drops removed
  tabs rather than guessing, so a stale memory never resurrects a deleted tab."
  [s]
  (when-let [s (some-> s str str/trim str/lower-case)]
    (when-not (str/blank? s)
      (let [s (cond
               (str/starts-with? s "?page=") (subs s 6)
               (str/starts-with? s "page=")  (subs s 5)
               :else s)
            s (str/replace-first s #"^[#/]+" "")
            s (str/replace-first s #"^:" "")
            s (str/replace-first s #"[#?&].*$" "")]
        (when-not (str/blank? s)
          (let [k (keyword s)]
            (first (filter #(= (:page %) k) routes))))))))

(defn parse-route
  "Normalize a stored route — the sessionStorage shape, a map with :page and
  optional :id/:query, or a bare route string — into the typed route union
  {:page ...}. A stored route naming a tab the table no longer knows resolves to
  nil: dsh's parseRoute drops removed tabs, so a stale memory entry never
  resurrects a deleted tab."
  [r]
  (when-let [entry (resolve-route (if (map? r) (:page r) r))]
    (cond-> {:page (:page entry)}
      (and (map? r) (:id r))    (assoc :id (:id r))
      (and (map? r) (:query r)) (assoc :query (:query r)))))

(defn remember
  "The route memory after visiting `entry`: the visited page becomes the
  remembered route — the single page a tab persists under its sessionStorage
  route key. (The back-stack dsh keeps grows from this fold in a later
  milestone; M2 remembers the current page.)"
  [entry]
  {:page (:page entry)})

(defn deep-link
  "The tab a deep link restores: the deep link wins; failing that, the
  sessionStorage route memory restores the last-visited tab; failing that, the
  default page. Always resolves to a typed entry — an unknown link, or a stale
  memory entry naming a removed tab, falls through to the default rather than
  resurrecting a deleted tab."
  [memory link]
  (or (resolve-route link)
      (resolve-route (when (map? memory) (:page memory)))
      (resolve-route default-page)
      (first routes)))
