;; faraday.deps-test — the declared-dependency contract. faraday's code calls
;; glimmer-tui's terminal-protocol surface (render.clj's OSC 52 copy-yank, the
;; TUI's notify/detect wiring, and — since Phase 1.1 — the alternate-screen
;; markers glimmer-tui.curses emits on start!/stop!), so the glimmer-tui pin
;; must name a commit that HAS that surface: 097499f (2026-11-25) added
;; terminal.clj (copy!/notify!/detect!/emit!), and the fork HEAD b95589f
;; carries it. bad5225 predates it: the copy path only resolved through a stale
;; ~/.jolt/aot-cache entry, and a clean classpath would fail. Red-first: this
;; fails until the pin is bumped.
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

(let [deps (read-string (slurp "deps.edn"))
      sha (get-in deps [:deps 'racklr-dev/glimmer-tui :git/sha])]
  (check "the glimmer-tui pin carries the terminal-protocol surface"
         "6c08ed5929b6bf6ff91207c5bbdbfe1343c20b6e"
         sha)
  ;; Phase 1.1: the console lifecycle no longer prints ?1049 by hand — the fork
  ;; owns entering and leaving the alternate screen — so the pin must carry the
  ;; markers curses/start! and curses/stop! emit.
  (check "the pinned glimmer-tui exposes the alternate-screen surface"
         true
         (boolean (resolve 'glimmer-tui.terminal/alt-screen-on))))

(println "ALL PASS deps_test")
