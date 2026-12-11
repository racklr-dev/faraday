;; faraday.deps-test — the declared-dependency contract. faraday's code calls
;; glimmer-tui's terminal-protocol surface (render.clj's OSC 52 copy-yank, the
;; TUI's notify/detect wiring, the alternate-screen markers glimmer-tui.curses
;; emits on start!/stop! since Phase 1.1, and — since Phase 1.2 — the
;; pointer-selection state machine the console's :on-mouse drives), so the
;; glimmer-tui pin must name a commit that HAS that surface: 097499f (2026-11-25)
;; added terminal.clj (copy!/notify!/detect!/emit!), 6c08ed5 the alternate-screen
;; lifecycle, beb0065 the selection region, 0c2b93d the frame lane, 5035b1b the
;; mouse-tracking fold, 5d758c6 the jolt 0.8.34 min-version floor, 553446c the
;; frame-lines :lines-thunk fix (pointer selection counted the uncalled :lines
;; fn on a mouse click otherwise), fe9b0c8 control-at? (a pointer-selection
;; handler must not claim a plain press over a control or fold-header clicks
;; die) plus the terminal tab-title work. bad5225 predates terminal.clj: the copy path
;; only resolved through a stale ~/.jolt/aot-cache entry, and a clean classpath
;; would fail. Red-first: this fails until the pin is bumped.
;; Bump discipline: when a pin bump is deliberate (new fork components), update
;; the expected sha in the SAME commit, and extend the surface checks with
;; whatever the new components expose.
;; Run: cd harness && jolt run test/faraday/deps_test.clj
(ns faraday.deps-test)

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

;; The surface checks resolve against the PINNED glimmer-tui on the classpath,
;; not against a local checkout: a pin that names a commit without the surface
;; fails here even if an older AOT cache would paper over it.
(require 'glimmer-tui.terminal)
(require 'glimmer-tui.selection)
(require 'glimmer-tui.core)

(let [deps (read-string (slurp "deps.edn"))
      sha (get-in deps [:deps 'racklr-dev/glimmer-tui :git/sha])]
  (check "the glimmer-tui pin carries the terminal-protocol surface"
         "fe9b0c8bf77ec72678e84528f281e4296050e725"
         sha)
  ;; Phase 1.1: the console lifecycle no longer prints ?1049 by hand — the fork
  ;; owns entering and leaving the alternate screen — so the pin must carry the
  ;; markers curses/start! and curses/stop! emit.
  (check "the pinned glimmer-tui exposes the alternate-screen surface"
         true
         (boolean (resolve 'glimmer-tui.terminal/alt-screen-on)))
  ;; Phase 1.2: the pointer-selection state machine — press/drag/release, the
  ;; text a copy reads, the spans an overlay wash paints.
  (check "the pinned glimmer-tui exposes the selection surface"
         true
         (every? boolean
                 (map resolve
                      ['glimmer-tui.selection/press
                       'glimmer-tui.selection/drag-to
                       'glimmer-tui.selection/release
                       'glimmer-tui.selection/selected-text
                       'glimmer-tui.selection/mark-spans])))
  ;; Phase 1.2: the frame lane — a terminal screen whose writes are mirrored into
  ;; a buffer-screen shadow, so the composed frame can be read back for selection.
  (check "the pinned glimmer-tui exposes the frame-lane surface"
         true
         (boolean (resolve 'glimmer-tui.core/frame-lines)))
  ;; Phase 2: control-at? -- the hit-test a pointer-selection handler needs so a
  ;; claim does not swallow clicks on controls (fold headers, buttons).
  (check "the pinned glimmer-tui exposes the control-at? surface"
         true
         (boolean (resolve 'glimmer-tui.core/control-at?)))
  ;; Phase 1.2: the runtime mouse-tracking fold — the native-copy escape hatch.
  (check "the pinned glimmer-tui exposes the mouse-tracking fold"
         true
         (boolean (resolve 'glimmer-tui.terminal/set-mouse-tracking!))))

(println "ALL PASS deps_test")
