;; faraday.harness.crashlog — arm a native crashdump before anything can die.
;;
;; A glibc abort (double free / heap corruption) or a SIGSEGV kills the process
;; with no shutdown hook and no backtrace, so ~/.cache/faraday keeps no record of
;; the death itself (nc-B076). exit-log records the REASON at teardown; this arms
;; the native half: libfaraday_crashlog.so installs sigaction handlers for the
;; fatal signals that write a pid/tid/signal header plus a native backtrace to
;; ~/.cache/faraday/crash.log, and sets mallopt(M_CHECK_ACTION,3) so glibc
;; aborts at the point of heap corruption. See native/crashlog.c.
;;
;; Best-effort by design, matching exit-log: if the shim is not built or not
;; found, install! returns false and boot carries on — crash logging must never
;; be able to break the process it is meant to protect.
(ns faraday.harness.crashlog
  (:require [jolt.ffi :as ffi])
  (:import [java.io File]))

(def crash-log-path
  "Where crash dumps accumulate: ~/.cache/faraday/crash.log — the same directory
  exit.log, otel.log and tui-error.log live in."
  (str (System/getProperty "user.home") "/.cache/faraday/crash.log"))

(def ^:private so-name "libfaraday_crashlog.so")

(def ^:private load-time-file *file*)

(defn- find-so
  "Walk up from `d` looking for <ancestor>/native/libfaraday_crashlog.so. Depth
  independent, so it finds the shim whether *file* is absolute or relative."
  [^File d]
  (loop [d d]
    (when d
      (let [cand (File. d (str "native/" so-name))]
        (or (when (.exists cand) (.getPath cand))
            (recur (.getParentFile d)))))))

(defn resolve-so
  "Find libfaraday_crashlog.so: FARADAY_CRASHLOG_SO, then system installs, then
  by walking up from this source file and from the working directory. Returns an
  existing path or nil."
  []
  (some (fn [p] (when (and p (seq p) (.exists (File. p))) p))
        (list (System/getenv "FARADAY_CRASHLOG_SO")
              (str "/usr/local/lib/" so-name)
              (str "/usr/lib/" so-name)
              (find-so (when load-time-file (.getAbsoluteFile (File. load-time-file))))
              (find-so (File. (System/getProperty "user.dir")))
              so-name)))


(ffi/defcfn crashlog-install "faraday_crashlog_install" [:string] :int)

(defn install!
  "Load the crashlog shim and arm it for `path` (default crash-log-path). Returns
  true when the handlers are armed, false otherwise. Never throws."
  ([] (install! crash-log-path))
  ([path]
   (try
     (when-let [p (resolve-so)]
       (ffi/load-library p)
       (pos? (crashlog-install path)))
     (catch Throwable _ false))))
