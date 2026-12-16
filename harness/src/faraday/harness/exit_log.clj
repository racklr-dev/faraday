;; faraday.harness.exit-log — why a faraday process ended.
;;
;; A session that died silently left no trace at all: no crash dump, no stderr
;; line, nothing after the ledger's last span. This records the reason every
;; time the process reaches teardown. The shutdown hook covers every teardown
;; the runtime performs for itself — normal exit, System/exit, SIGTERM, SIGINT.
;; The sun.misc.Signal handlers cover the signals that do not reliably run
;; hooks (SIGHUP on a dropped terminal, SIGQUIT), logging before the process
;; goes down and then exiting the way the signal intended. The line lands in
;; ~/.cache/faraday/exit.log, next to otel.log and error.log.
;;
;; A SIGKILL still leaves nothing — that is the kernel's doing and nobody can
;; record it — so the last otel span before the gap is the evidence.
;;
;; Everything here is best-effort: exit hygiene must never be able to break the
;; exit itself, so every entry point swallows its own failures.
(ns faraday.harness.exit-log
  (:require [clojure.string :as str]))

(def exit-log-path
  "Where exit reasons accumulate: ~/.cache/faraday/exit.log — the same
  directory otel.log and error.log live in, so a death that leaves no other
  trace still leaves this line."
  (str (System/getProperty "user.home") "/.cache/faraday/exit.log"))

(defn process-id
  "The pid this process sees itself as, or nil where the runtime does not
  expose one. ProcessHandle.current().pid() is the Java 9+ source; the
  ManagementFactory MXBean form is not reachable on every runtime, so this
  falls back to nil rather than throwing."
  []
  (try (.pid (.current java.lang.ProcessHandle))
       (catch Throwable _ nil)))

(defn exit-line
  "One exit-log line: epoch millis, pid, command, reason — space-separated,
  with fields the runtime will not tell us printing as ?. Pure; the spec pins
  the shape."
  ([reason] (exit-line nil nil reason))
  ([cmd reason] (exit-line nil cmd reason))
  ([pid cmd reason]
   (format "%d %s %s %s%n"
           (System/currentTimeMillis)
           (or pid "?")
           (or cmd "?")
           (or reason "unknown"))))

(defn log-exit!
  "Append the exit reason to the log (default: exit-log-path), stamping the
  current pid so a death is attributable to a process. Never throws: an exit
  log that breaks the exit is worse than no exit log at all."
  ([reason] (log-exit! nil nil reason))
  ([cmd reason] (log-exit! nil cmd reason))
  ([path cmd reason]
   (try (let [p (or path exit-log-path)]
          (.mkdirs (java.io.File. (.getParent (java.io.File. p))))
          (spit p (exit-line (process-id) cmd reason) :append true))
        (catch Throwable _ nil))))

(defn- signal-number
  "The signal's number via reflection (Signal#getNumber), 0 when unknown."
  [sig]
  (try (let [m (.getMethod (class sig) "getNumber")]
         (int (.invoke m sig (into-array Object []))))
       (catch Throwable _ 0)))

(defn- install-signal!
  "Log the signal NAME (e.g. \"HUP\") before the process goes down, then exit
  the way the signal intended (128 + signum) — which also runs the shutdown
  hook's own line. Pure reflection, so this namespace loads even on a host
  where sun.misc.Signal is not reachable at compile time; a failure here is
  not fatal — the shutdown hook still covers exit/SIGTERM/SIGINT.

  Only the signals the shutdown hook does not reliably cover are handled:
  TERM/INT keep the runtime's own handling, so their exit codes stay exactly
  as supervisors expect. The handler is a dynamic proxy for SignalHandler
  whose invoke logs and exits; Object methods (toString, hashCode, equals)
  are answered without throwing so the proxy never breaks the runtime."
  [path name]
  (try
    (let [sig-clz (Class/forName "sun.misc.Signal")
          sh-clz (Class/forName "sun.misc.SignalHandler")
          sig (.newInstance (.getConstructor sig-clz (into-array Class [String]))
                            (into-array Object [name]))
          handle-m (.getMethod sig-clz "handle" (into-array Class [sig-clz sh-clz]))
          handler (java.lang.reflect.Proxy/newProxyInstance
                   (.getClassLoader sh-clz)
                   (into-array Class [sh-clz])
                   (fn [_proxy m args]
                     (let [mn (.getName ^java.lang.reflect.Method m)]
                       (cond
                         (= mn "handle")
                         (do (log-exit! path nil (str "signal " name))
                             ;; the signal still kills the process: exit the way
                             ;; the convention wants, which runs the hook too
                             (System/exit (+ 128 (signal-number (when (seq args) (first args)))))
                             nil)
                         (= mn "toString") "faraday-exit-log"
                         (= mn "hashCode") 0
                         (= mn "equals") false
                         :else nil))))]
      (.invoke handle-m nil (into-array Object [sig handler]))
      true)
    (catch Throwable _ false)))

(defn install!
  "Register the exit-reason record for this process: the shutdown hook and the
  signal handlers for the signals that do not reliably run hooks. CMD names
  the command (\"chat\", \"run\", …) so a line can be attributed to an entry
  point. Returns the hook (or nil where the runtime has none). Never throws."
  ([cmd] (install! exit-log-path cmd))
  ([path cmd]
   (let [hook (try (let [rt (Runtime/getRuntime)
                         hook (Thread. (fn [] (log-exit! path cmd "teardown (exit/SIGTERM/SIGINT)"))
                                        "faraday-exit-log")]
                     (.addShutdownHook rt hook)
                     hook)
                   (catch Throwable _ nil))]
     (doseq [name ["HUP" "QUIT"]]
       (install-signal! path name))
     hook)))
