;; faraday.harness.graph-render — render faraday's workflow graphs so an
;; operator can SEE what they do (the "final step" of the work-scheduler plan).
;;
;; One graph source, two surfaces, via graph-viz:
;;   - mermaid (web): a flowchart drawn by the vendored mermaid.min.js
;;   - terminal ASCII (glimmer-tui/cui): an indented flow tree
;;
;; It writes docs/work-scheduler-writ-graph/ :
;;   index.html          — every graph drawn with mermaid (open in a browser)
;;   mermaid.min.js      — the vendored renderer, copied next to the page
;;   <name>.mmd          — each graph's mermaid source
;;   <name>.txt          — each graph's terminal rendering
;;
;; Run: cd harness && jolt -m faraday.harness.graph-render [root]
(ns faraday.harness.graph-render
  (:require [graph-viz.core :as gv]
            [faraday.harness.workflow-tools :as wt]
            [clojure.string :as str]
            [clojure.java.io :as io]))

(defn graphs
  "All renderable graphs as {name behaviour-graph}. Add the scheduler's own
  behaviour graphs here as they are specified."
  []
  {"taskboard-drain" wt/graph})

(defn- html-escape [s]
  (-> s (str/replace "&" "&amp;") (str/replace "<" "&lt;") (str/replace ">" "&gt;")))

(defn- graph-block
  "One graph as an HTML section: its mermaid source in a <pre class=mermaid>
  and its terminal rendering in a <pre>."
  [name graph]
  (let [g (gv/from-behaviour graph)
        mermaid (gv/to-mermaid g)
        terminal (gv/to-terminal g)]
    (str "<section class=\"graph\">\n"
         "  <h2>" name "</h2>\n"
         "  <h3>mermaid (web)</h3>\n"
         "  <pre class=\"mermaid\">\n" (html-escape mermaid) "</pre>\n"
         "  <h3>terminal (glimmer-tui / cui)</h3>\n"
         "  <pre class=\"terminal\">\n" (html-escape terminal) "</pre>\n"
         "</section>\n")))

(defn- index-html [sections]
  (str "<!DOCTYPE html>\n<html>\n<head>\n"
       "  <meta charset=\"utf-8\">\n"
       "  <title>work-scheduler writ graphs</title>\n"
       "  <script src=\"mermaid.min.js\"></script>\n"
       "  <script>mermaid.initialize({ startOnLoad: true, theme: 'default' });</script>\n"
       "  <style>\n"
       "    body { font-family: system-ui, sans-serif; margin: 2rem; background:#0d1117; color:#e6edf3; }\n"
       "    h1 { border-bottom:1px solid #30363d; padding-bottom:.5rem; }\n"
       "    .graph { margin:2rem 0; }\n"
       "    pre.mermaid { background:#ffffff; padding:1rem; border-radius:6px; }\n"
       "    pre.terminal { background:#161b22; padding:1rem; border-radius:6px; "
       "font-family:ui-monospace,monospace; white-space:pre; }\n"
       "  </style>\n"
       "</head>\n<body>\n"
       "  <h1>work-scheduler writ graphs</h1>\n"
       "  <p>One graph source, two surfaces: mermaid (web) and terminal "
       "(glimmer-tui / cui). Rendered by graph-viz from the same behaviour graph.</p>\n"
       sections
       "</body>\n</html>\n"))

(defn render!
  "Write docs/work-scheduler-writ-graph/ under root (default the faraday repo).
  Returns the output directory."
  ([] (render! nil))
  ([root]
   (let [root (or root (System/getProperty "user.dir"))
         out (io/file root "docs" "work-scheduler-writ-graph")]
     (.mkdirs out)
     ;; copy the vendored mermaid renderer (console/assets) next to the page
     (let [src (io/file root "console" "assets" "mermaid.min.js")]
       (when (.exists src) (io/copy src (io/file out "mermaid.min.js"))))
     (doseq [[name graph] (graphs)]
       (let [g (gv/from-behaviour graph)]
         (spit (io/file out (str name ".mmd")) (gv/to-mermaid g))
         (spit (io/file out (str name ".txt")) (gv/to-terminal g))))
     (spit (io/file out "index.html") (index-html (apply str (map (fn [[n g]] (graph-block n g)) (graphs)))))
     (.getPath out))))

(defn -main [& args]
  (println "wrote" (apply render! args)))
