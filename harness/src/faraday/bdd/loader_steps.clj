;; faraday.bdd.loader-steps — Gherkin step defs for
;; spec/cells_loader_provides.feature (nc-50F9): the cell loader. The steps
;; build temp stores by hand (the .hub marker, the deps.edn manifest, the src
;; file), boot the loader against them, and assert through
;; faraday.harness.tools — the real catalog list_tools renders. A failing cell
;; degrades inside boot-load! (logged + skipped, boot returns), so the steps
;; capture the log and assert the tool never reaches the catalog.
(ns faraday.bdd.loader-steps
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [faraday.cells :as cells]
            [faraday.cells.loader :as loader]
            [faraday.harness.tools :as tools]
            [tbd :as g])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(def assert! g/assert!)

(defonce ^:private ctx (atom {}))

(defn- tmpdir
  "A fresh temp dir."
  [prefix]
  (.toFile (Files/createTempDirectory prefix (make-array FileAttribute 0))))

(defn- build-cell!
  "Write one cell into a store by hand: the .hub marker, the deps.edn manifest
  (provides demo/hello), and the src file — src defaults to a working demo
  cell, or the given throwing source. Returns the cell dir."
  [store name src]
  (let [d (cells/cell-dir store name)]
    (.mkdirs (io/file d "src"))
    (cells/write-marker! d {:name name})
    (spit (io/file d "deps.edn")
          (pr-str {:paths ["src"]
                   :faraday/cell {:name name :version "0.1.0"
                                  :description "test cell"
                                  :license "EPL-2.0" :min-runtime "0.8.32"
                                  :provides {:tools ["demo/hello"]}}}))
    (spit (io/file d "src" "demo.clj") src)
    d))

(def good-src "(ns demo)\n(defn hello [] \"hi\")\n")

(def boom-src "(ns demo)\n(throw (ex-info \"boom\" {}))\n")

(def raw-defs
  [[#"^Given an installed and enabled demo cell$"
    (fn []
      (let [store (tmpdir "faraday-loader-spec-")]
        (build-cell! store "demo-cell" good-src)
        (swap! ctx assoc :store store)
        true))]

   [#"^When the harness boots and loads cells$"
    (fn []
      (let [logs (atom [])
            r (loader/boot-load! (:store @ctx) #(swap! logs conj %))]
        (swap! ctx assoc :boot r :logs logs)
        true))]

   [#"^Then the cell's tool appears in list_tools$"
    (fn []
      (let [{:keys [boot logs]} @ctx
            out (:stdout (tools/list-tools))]
        (assert! (= ["demo-cell"] (:loaded boot))
                 (str "the demo cell did not load: " (pr-str boot)))
        (assert! (str/includes? out "demo/hello")
                 "demo/hello did not appear in list_tools")
        (assert! (empty? @logs)
                 (str "the boot logged a degradation: " @logs))
        true))]

   [#"^Given a cell that is installed but disabled$"
    (fn []
      (let [store (tmpdir "faraday-loader-off-")]
        (build-cell! store "demo-cell" good-src)
        (cells/disable! store "demo-cell")
        (swap! ctx assoc :store store)
        true))]

   [#"^When the harness boots$"
    (fn []
      (let [logs (atom [])
            r (loader/boot-load! (:store @ctx) #(swap! logs conj %))]
        (swap! ctx assoc :boot r :logs logs)
        true))]

   [#"^Then the disabled cell's tool is absent from list_tools$"
    (fn []
      (let [{:keys [boot]} @ctx
            out (:stdout (tools/list-tools))]
        (assert! (= [{:name "demo-cell" :reason :off}] (:skipped boot))
                 (str "the disabled cell did not skip :off: " (pr-str boot)))
        (assert! (not (str/includes? out "demo/hello"))
                 "the disabled cell's tool appeared in list_tools")
        true))]

   [#"^Given a cell whose provides throw at load$"
    (fn []
      (let [store (tmpdir "faraday-loader-boom-")]
        (build-cell! store "boom-cell" boom-src)
        (swap! ctx assoc :store store)
        true))]

   [#"^Then boot logs and skips the cell and does not crash$"
    (fn []
      (let [{:keys [boot logs]} @ctx
            out (:stdout (tools/list-tools))]
        (assert! (some? boot) "boot-load! did not return — boot crashed")
        (assert! (= ["boom-cell"] (map :name (:errors boot)))
                 (str "the failing cell did not degrade into :errors: "
                      (pr-str boot)))
        (assert! (= 1 (count @logs))
                 (str "the degradation was not logged: " @logs))
        (assert! (str/includes? (first @logs) "boom-cell")
                 (str "the log line did not name the cell: " @logs))
        (assert! (not (str/includes? out "demo/hello"))
                 "the failing cell's tool appeared in list_tools")
        true))]])

(def defs raw-defs)
