;; faraday.harness.shutdown — the pure clean-exit invariant. The console's
;; terminal client (chat TUI) must stop every resource it starts before it
;; exits, or a non-daemon thread keeps the process alive after "bye" (the
;; "not a clean exit" bug). The web gateway is now a SEPARATE process, so the
;; chat owns only the sampler; this fn names any started resource that was not
;; stopped. Pure, so writ can check it.
(ns faraday.harness.shutdown)

(defn leaked
  "The `started` resources absent from `stopped`: a resource that was started
  but never stopped, which would keep the process alive on exit. Empty means a
  clean exit."
  [started stopped]
  (remove (set stopped) started))

(defn leaked-count
  "How many started resources were never stopped (0 = clean exit)."
  [started stopped]
  (count (leaked started stopped)))
