;; faraday.deps-test — the declared-dependency contract. faraday's code calls
;; glimmer-tui's terminal-protocol surface (render.clj's OSC 52 copy-yank, the
;; TUI's notify/detect wiring), so the glimmer-tui pin must name a commit that
;; HAS that surface: 097499f (2026-11-25) added terminal.clj (copy!/notify!/
;; detect!/emit!), and the fork HEAD b95589f carries it. bad5225 predates it:
;; the copy path only resolved through a stale ~/.jolt/aot-cache entry, and a
;; clean classpath would fail. Red-first: this fails until the pin is bumped.
;; Bump discipline: when a pin bump is deliberate (new fork components), update
;; the expected sha in the SAME commit.
;; Run: cd harness && jolt run test/faraday/deps_test.clj
(ns faraday.deps-test)

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

(let [deps (read-string (slurp "deps.edn"))
      sha (get-in deps [:deps 'racklr-dev/glimmer-tui :git/sha])]
  (check "the glimmer-tui pin carries the terminal-protocol surface"
         "b95589ff1db6e6fce23fca6472232ae7a221909b"
         sha))

(println "ALL PASS deps_test")
