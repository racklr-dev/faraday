;; faraday.cells-loader-spec — the writ spec for the cell loader (nc-50F9):
;; the pure planning seams of faraday.cells.loader-plan, split out of the
;; impure loader so writ can check them. provides-tools yields a manifest's
;; :tools vector exactly when it is a vector of strings, else nil. cell-plan is
;; the boot decision, total on any input: an enabled cell with well-formed
;; :provides loads with its tool names, an absent :provides loads with none, a
;; non-map or stray :provides skips :bad-provides, a cell that is not enabled
;; skips :off, a stray entry skips :bad-entry — order preserved, no entry both
;; loaded and skipped. tool-spec-for renders one tool as the catalog's shape;
;; tool-specs-for maps a loading cell's tools, order preserved. The impure side
;; (faraday.cells.loader's boot-load!) is proved by the tagged deftests and the
;; BDD steps: a failing cell degrades (log + skip), never crashing boot.
(ns faraday.cells-loader-spec
  (:require [faraday.cells.loader-plan :as loader]
            [writ.spec :refer [spec ann law]]))

(spec faraday.cells.loader-plan {:require :tested})

(ann provides-tools [Any -> Any])
(ann cell-plan [Any -> Any])
(ann tool-spec-for [Any Any -> Any])
(ann tool-specs-for [Any -> Any])

;; ---- provides-tools ------------------------------------------------------------------

;; a :tools vector of strings comes back as a vector
(law tools-vector-of-strings-is-the-tools
  (= ["demo/hello" "demo/world"] (loader/provides-tools {:tools ["demo/hello" "demo/world"]})))

;; the empty tools vector comes back empty
(law empty-tools-vector-is-empty
  (= [] (loader/provides-tools {:tools []})))

;; no :provides, no :tools, and strays all give nil
(law nil-provides-gives-nil
  (= nil (loader/provides-tools nil)))

(law empty-provides-gives-nil
  (= nil (loader/provides-tools {})))

(law non-vector-tools-gives-nil
  (= nil (loader/provides-tools {:tools "demo/hello"})))

(law non-string-tools-gives-nil
  (= nil (loader/provides-tools {:tools [:demo/hello]})))

(law stray-provides-gives-nil
  (= nil (loader/provides-tools 42)))

;; ---- cell-plan ------------------------------------------------------------------------

;; no entries, no decision
(law empty-store-plans-nothing
  (= {:load [] :skip []} (loader/cell-plan [])))

;; an enabled cell with well-formed :provides loads with its tools
(law enabled-cell-with-tools-loads
  (= {:load [{:name "demo-cell" :tools ["demo/hello"]}] :skip []}
     (loader/cell-plan [{:name "demo-cell" :enabled? true
                         :provides {:tools ["demo/hello"]}}])))

;; an absent :provides loads with no tools — an empty cell still loads
(law enabled-cell-without-provides-loads-empty
  (= {:load [{:name "demo-cell" :tools []}] :skip []}
     (loader/cell-plan [{:name "demo-cell" :enabled? true}])))

;; a cell that is not enabled skips :off even when its provides are fine
(law disabled-cell-skips-off
  (= {:load [] :skip [{:name "demo-cell" :reason :off}]}
     (loader/cell-plan [{:name "demo-cell" :enabled? false
                         :provides {:tools ["demo/hello"]}}])))

;; a missing :enabled? is not enabled — it skips :off
(law absent-enabled-is-off
  (= {:load [] :skip [{:name "demo-cell" :reason :off}]}
     (loader/cell-plan [{:name "demo-cell" :provides {:tools ["demo/hello"]}}])))

;; a non-map :provides skips :bad-provides
(law non-map-provides-skips-bad
  (= {:load [] :skip [{:name "demo-cell" :reason :bad-provides}]}
     (loader/cell-plan [{:name "demo-cell" :enabled? true :provides 42}])))

;; a map :provides whose :tools is not a vector of strings skips :bad-provides
(law stray-tools-skips-bad
  (= {:load [] :skip [{:name "demo-cell" :reason :bad-provides}]}
     (loader/cell-plan [{:name "demo-cell" :enabled? true :provides {:tools "demo/hello"}}])))

;; a stray entry skips :bad-entry without crashing the plan
(law stray-entry-skips-bad-entry
  (= {:load [] :skip [{:name nil :reason :bad-entry}]}
     (loader/cell-plan [42])))

;; a mixed store keeps order: loads and skips split, each entry decided once
(law mixed-store-splits-in-order
  (= {:load [{:name "a" :tools ["x/y"]} {:name "d" :tools []}]
      :skip [{:name "b" :reason :off}
             {:name "c" :reason :bad-provides}]}
     (loader/cell-plan [{:name "a" :enabled? true :provides {:tools ["x/y"]}}
                        {:name "b" :enabled? false :provides {:tools ["x/y"]}}
                        {:name "c" :enabled? true :provides 42}
                        {:name "d" :enabled? true}])))

;; ---- tool specs -------------------------------------------------------------------------

;; a tool renders as the catalog's shape, the desc naming the cell
(law tool-spec-is-the-catalog-shape
  (= {:name "demo/hello"
      :desc "cell demo-cell provides demo/hello"
      :args "{}"
      :parameters {:type "object" :properties {}}}
     (loader/tool-spec-for "demo-cell" "demo/hello")))

;; a cell's tools render in :tools order
(law tool-specs-follow-tools-order
  (= [{:name "x/y" :desc "cell c provides x/y" :args "{}"
       :parameters {:type "object" :properties {}}}
      {:name "x/z" :desc "cell c provides x/z" :args "{}"
       :parameters {:type "object" :properties {}}}]
     (loader/tool-specs-for {:name "c" :tools ["x/y" "x/z"]})))

;; a cell with no tools renders no specs
(law no-tools-renders-no-specs
  (= [] (loader/tool-specs-for {:name "c"})))
